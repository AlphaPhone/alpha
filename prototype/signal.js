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

const QUICK_EMOJIS = ["❤️", "👍", "😂", "😮", "🔥", "✅"];
const MORE_EMOJIS = ["🎉", "🙏", "💯", "👀", "🚀", "🤔", "👏", "😢", "⚡", "🫡", "🫶", "🥳"];
const AUDIO_WAVE_HEIGHTS = [32, 62, 46, 84, 96, 54, 74, 40, 88, 66, 92, 48, 70, 56, 82, 42, 64, 38];

const DEFAULT_SIGNAL_CONTACTS = [
  { id: "ct1", name: "Daniel Park", initials: "DP", phones: ["+1 (415) 555-0194"] },
  { id: "ct2", name: "Elena Rostova", initials: "ER", phones: ["+1 (415) 555-0148"] },
  { id: "ct3", name: "Marcus Vance", initials: "MV", phones: ["+1 (650) 555-0122"] },
  { id: "ct4", name: "Maya Chen", initials: "MC", phones: ["+1 (415) 555-0183"] },
];

function createInitialSignalState() {
  return {
    stage: "authenticated", // onboarding | register | link-secondary | migrate | authenticated
    linkOnly: false,
    accountMode: P.nativeSuite ? "linked" : "primary",
    screenVisit: 0,
    syncPending: false,
    syncAfter: 0, // primary | linked
    profile: {
      name: "Alex Rivera",
      about: "Hardware & systems",
      initials: "AR",
      phone: "+1 (415) 555-0199",
      username: "alex.42",
      deviceId: P.nativeSuite ? 2 : 1,
    },
    profileDraft: null, // { name, about, username }
    pinDraft: { pin: "", error: null },
    reg: {
      step: 1, // 1 phone, 2 captcha, 3 code, 4 profile+pin
      phone: "+1 415 555 0199",
      transport: "sms", // sms | voice
      requireCaptcha: false,
      captchaToken: "",
      code: "",
      resendSec: 42,
      displayName: "Alex Rivera",
      pin: "",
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
      phone: "+1 415 555 0199",
      pin: "",
      pinTriesLeft: 10,
      pinError: null,
      pinLocked: false,
      transferStep: "qr", // qr | code
      verifyCode: "482 917",
      transferUri: "sgnl://transfer?session=tr-9941&code=482917",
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
    inChatMatchIdx: 0,
    composerMode: "chat", // chat | alpha
    composerText: "",
    voiceRecording: null,
    pendingAttachment: null,
    playingAudioId: null,
    playingAudioSec: 0,
    imagePreview: null, // { name, size, caption }
    replyToMsgId: null,
    editingMsgId: null,
    stagedDraft: null, // { chatId, text, proposalId }
    actionMsgId: null,
    emojiMoreOpen: false,
    forwardMsgId: null,
    forwardQuery: "",
    infoMsgId: null,
    deleteConfirm: null, // { chatId, msgId, forEveryone }
    clearChatConfirm: false,
    deleteChatConfirm: false,
    groupDescEditing: false,
    groupDescDraft: "",
    addMemberOpen: false,
    addMemberQuery: "",
    sheet: null, // new-chat | new-group | chat-info | safety-number | linked-devices | settings | attach | disappearing | default-timer | forward | msg-info | profile-edit | pin-lock
    alphaPanelOpen: false,
    alphaDraft: "",
    alphaMessages: P.nativeSuite ? [] : [
      {
        id: "sa-1",
        role: "assistant",
        text: "You have 3 unread messages and 1 message request. I drafted a reply to Maya Chen for your review.",
        proposalId: "sp-1",
      },
    ],
    proposals: P.nativeSuite ? [] : [
      {
        id: "sp-1",
        conversationId: "conv-1",
        revision: 1,
        kind: "send",
        chatId: "sig-maya",
        chatTitle: "Maya Chen",
        title: "Reply to Maya Chen",
        text: "Thursday 2:00 PM in Studio B works — I'll bring unit #14.",
        status: "pending", // pending | approved | declined
      },
    ],
    devices: P.nativeSuite ? [
      { id: 1, name: "Primary phone", kind: "primary", lastSeen: "Active now", created: "Nov 12, 2026" },
      { id: 2, name: "Alpha Phone", kind: "linked", lastSeen: "Active now", created: "Nov 18, 2026" },
    ] : [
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
      description: "",
      members: ["Maya Chen", "Elena Rostova"],
      timer: 86400,
    },
    settings: {
      readReceipts: true,
      typingIndicators: true,
      sealedSender: true,
      defaultTimer: 0,
      pinEnabled: true,
      pinReminders: true,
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
        unreadBanner: 0,
        typing: false,
        lastTime: "8:05 AM",
        lastMessageAt: 1765958700000,
        messages: [
          {
            id: "sn-1", from: "me", senderName: "You",
            text: "Flight UA 524 confirmation: H8K2LM · Gate F14",
            time: "Yesterday", sentAt: "Dec 10, 6:18 PM", deliveredAt: "Dec 10, 6:18 PM", readAt: "Dec 10, 6:18 PM",
            status: "read", reactions: ["✈️"],
          },
          {
            id: "sn-2", from: "me", senderName: "You",
            text: "Bring 65W charger + thermal probe to Studio B",
            time: "8:05 AM", sentAt: "Today, 8:05 AM", deliveredAt: "Today, 8:05 AM", readAt: "Today, 8:05 AM",
            status: "read",
            attachment: { type: "file", name: "studio-b-checklist.pdf", size: "420 KB" },
          },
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
        unreadBanner: 2,
        typing: true,
        lastTime: "9:46 AM",
        lastMessageAt: 1765964760000,
        messages: [
          {
            id: "sm-1", from: "them", senderName: "Maya Chen",
            text: "Morning! Pilot units cleared thermal soak overnight.",
            time: "9:38 AM", sentAt: "Today, 9:38 AM", deliveredAt: "Today, 9:38 AM", readAt: "Today, 9:39 AM",
            status: "read",
          },
          {
            id: "sm-2", from: "me", senderName: "You",
            text: "Awesome — did unit #14 hold under 39°C?",
            time: "9:40 AM", sentAt: "Today, 9:40 AM", deliveredAt: "Today, 9:40 AM", readAt: "Today, 9:41 AM",
            status: "read", edited: true,
          },
          {
            id: "sm-3", from: "them", senderName: "Maya Chen",
            text: "Peaked at 37.8°C. Here's the thermal shot from the bench.",
            time: "9:44 AM", sentAt: "Today, 9:44 AM", deliveredAt: "Today, 9:44 AM", readAt: "Today, 9:44 AM",
            status: "read",
            quote: { sender: "You", text: "Awesome — did unit #14 hold under 39°C?" },
            attachment: { type: "image", name: "studio-b-unit14.jpg", size: "1.8 MB", caption: "Unit #14 · 37.8°C peak" },
            reactions: ["🔥", "👍"],
          },
          {
            id: "sm-4", from: "them", senderName: "Maya Chen",
            text: "",
            time: "9:45 AM", sentAt: "Today, 9:45 AM", deliveredAt: "Today, 9:45 AM", readAt: "Today, 9:46 AM",
            status: "read",
            attachment: { type: "audio", name: "Voice note", durationSec: 14 },
          },
          {
            id: "sm-5", from: "them", senderName: "Maya Chen",
            text: "Can we lock Thursday 2:00 PM in Studio B for the hardware demo?",
            time: "9:46 AM", sentAt: "Today, 9:46 AM", deliveredAt: "Today, 9:46 AM", readAt: "Today, 9:46 AM",
            status: "read",
          },
        ],
      },
      {
        id: "sig-group-hw",
        kind: "group",
        title: "Alpha Hardware Pilot",
        initials: "AH",
        description: "PVT hardware testing, thermal soak, and carrier sign-off.",
        inviteLinkEnabled: true,
        inviteLink: "https://signal.group/#CjQKIH9s2pL8xV4mN7qR1wT5yB0cE3fG",
        adminOnly: false,
        members: [
          { name: "Alex Rivera", role: "Admin", isSelf: true },
          { name: "Maya Chen", role: "Admin", isSelf: false },
          { name: "Elena Rostova", role: "Member", isSelf: false },
          { name: "Marcus Vance", role: "Member", isSelf: false },
          { name: "Daniel Park", role: "Member", isSelf: false },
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
        unreadBanner: 1,
        typing: false,
        lastTime: "9:22 AM",
        lastMessageAt: 1765963320000,
        messages: [
          {
            id: "sg-1", from: "them", senderName: "Marcus Vance",
            text: "Build 412 OTA signature verified on PVT handset.",
            time: "9:10 AM", sentAt: "Today, 9:10 AM", deliveredAt: "Today, 9:10 AM", readAt: "Today, 9:12 AM",
            status: "read", reactions: ["✅"],
          },
          {
            id: "sg-2", from: "me", senderName: "You",
            text: "Shipping carrier bundle checklist right after Design Review.",
            time: "9:15 AM", sentAt: "Today, 9:15 AM", deliveredAt: "Today, 9:15 AM",
            status: "delivered",
          },
          {
            id: "sg-3", from: "them", senderName: "Elena Rostova",
            text: "FYI I switched to my new test handset — safety number reset.",
            time: "9:22 AM", sentAt: "Today, 9:22 AM", deliveredAt: "Today, 9:22 AM",
            status: "read",
          },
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
        unreadBanner: 0,
        typing: false,
        lastTime: "8:54 AM",
        lastMessageAt: 1765961640000,
        messages: [
          {
            id: "se-1", from: "them", senderName: "Elena Rostova",
            text: "Just moved Signal over to PVT handset #09.",
            time: "8:52 AM", sentAt: "Today, 8:52 AM", deliveredAt: "Today, 8:52 AM", readAt: "Today, 8:53 AM",
            status: "read",
          },
          {
            id: "se-2", from: "them", senderName: "Elena Rostova",
            text: "Let me know once you verify my new safety number.",
            time: "8:54 AM", sentAt: "Today, 8:54 AM", deliveredAt: "Today, 8:54 AM", readAt: "Today, 8:54 AM",
            status: "read",
          },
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
        unreadBanner: 0,
        typing: false,
        lastTime: "Yesterday",
        lastMessageAt: 1765890000000,
        messages: [
          {
            id: "sd-0", from: "them", senderName: "Daniel Park",
            text: "",
            deleted: true,
            time: "Yesterday", sentAt: "Dec 10, 4:02 PM", deliveredAt: "Dec 10, 4:02 PM", readAt: "Dec 10, 4:05 PM",
            status: "read",
          },
          {
            id: "sd-1", from: "them", senderName: "Daniel Park",
            text: "Denton display optical metrics look clean at 150% scale.",
            time: "Yesterday", sentAt: "Dec 10, 4:10 PM", deliveredAt: "Dec 10, 4:10 PM", readAt: "Dec 10, 4:12 PM",
            status: "read",
          },
          {
            id: "sd-2", from: "me", senderName: "You",
            text: "Perfect, pulling them into the build today.",
            time: "Yesterday", sentAt: "Dec 10, 4:14 PM",
            status: "sent",
          },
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
        unreadBanner: 1,
        typing: false,
        lastTime: "9:12 AM",
        lastMessageAt: 1765962720000,
        messages: [
          {
            id: "sr-1", from: "them", senderName: "Samira Patel",
            text: "Hi Alex — Elena shared your Signal for the Shenzhen CNC pilot quote. Mind if I send the revised tolerances?",
            time: "9:12 AM", sentAt: "Today, 9:12 AM", deliveredAt: "Today, 9:12 AM",
            status: "delivered",
          },
        ],
      },
      {
        id: "sig-archived-ops",
        kind: "group",
        title: "Carrier Certification",
        initials: "CC",
        description: "PTCRB and carrier lab certification tracker.",
        inviteLinkEnabled: false,
        inviteLink: "https://signal.group/#CjQKIL4t8nR2mQ9xW1vP6bK3yD7hA0sF",
        adminOnly: true,
        members: [
          { name: "Alex Rivera", role: "Admin", isSelf: true },
          { name: "Marcus Vance", role: "Member", isSelf: false },
          { name: "Priya Nair", role: "Member", isSelf: false },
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
        unreadBanner: 0,
        typing: false,
        lastTime: "Nov 28",
        lastMessageAt: 1764300000000,
        messages: [
          {
            id: "sa-arch-1", from: "them", senderName: "Priya Nair",
            text: "PTCRB lab sign-off completed and archived.",
            time: "Nov 28", sentAt: "Nov 28, 3:40 PM", deliveredAt: "Nov 28, 3:40 PM", readAt: "Nov 28, 3:44 PM",
            status: "read",
          },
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

function fmtTimerLabel(sec) {
  return (TIMER_OPTIONS.find(([s]) => s === Number(sec)) || [0, "Off"])[1];
}

function fmtCountdown(sec) {
  const s = Math.max(0, Number(sec) || 0);
  const m = Math.floor(s / 60);
  const r = s % 60;
  return `${m}:${String(r).padStart(2, "0")}`;
}

function initialsOf(name) {
  return String(name || "?")
    .trim()
    .split(/\s+/)
    .map((w) => w[0] || "")
    .join("")
    .slice(0, 2)
    .toUpperCase() || "?";
}

function getActiveChat(sig) {
  return sig.activeChatId ? sig.chats.find((c) => c.id === sig.activeChatId) || null : null;
}

function isSignalSensitive(sig) {
  return (
    sig.stage !== "authenticated" ||
    sig.sheet === "safety-number" ||
    sig.sheet === "pin-lock" ||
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

function messageSnippet(msg) {
  if (!msg) return "No messages yet";
  if (msg.deleted) return msg.from === "me" ? "You deleted this message." : "This message was deleted.";
  if (msg.attachment) {
    if (msg.attachment.type === "audio") return `Voice message (${fmtCountdown(msg.attachment.durationSec || 12)})`;
    if (msg.attachment.type === "image") return msg.text ? `Photo · ${msg.text}` : `Photo · ${msg.attachment.name}`;
    return msg.text || msg.attachment.name;
  }
  return msg.text || "";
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

function renderPhotoPreviewSvg(caption) {
  return `<svg role="img" aria-label="${esc(caption || "Photo attachment")}" viewBox="0 0 240 132" width="240" height="132" style="background:var(--secondary)">
    <defs>
      <linearGradient id="sig-img-grad" x1="0" y1="0" x2="1" y2="1">
        <stop offset="0%" stop-color="var(--alpha)" stop-opacity="0.28"/>
        <stop offset="100%" stop-color="var(--primary)" stop-opacity="0.08"/>
      </linearGradient>
    </defs>
    <rect width="240" height="132" fill="url(#sig-img-grad)"/>
    <rect x="26" y="24" width="118" height="84" rx="10" fill="var(--card)" stroke="var(--border)" stroke-width="1.5"/>
    <rect x="38" y="36" width="94" height="44" rx="6" fill="var(--alpha)" fill-opacity="0.22"/>
    <path d="M44 74 L68 52 L92 66 L112 46 L128 74 Z" fill="var(--primary)" fill-opacity="0.55"/>
    <circle cx="182" cy="48" r="22" fill="var(--warn)" fill-opacity="0.32" stroke="var(--warn)" stroke-width="1.5"/>
    <rect x="160" y="80" width="52" height="8" rx="4" fill="var(--muted-foreground)" fill-opacity="0.35"/>
    <rect x="160" y="94" width="36" height="8" rx="4" fill="var(--muted-foreground)" fill-opacity="0.22"/>
  </svg>`;
}

function highlightSearch(text, query, isFocusedMatch) {
  const safe = esc(text);
  const q = String(query || "").trim();
  if (!q) return safe;
  const escapedQuery = q.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const re = new RegExp(`(${escapedQuery})`, "gi");
  return safe.replace(re, `<mark class="sig-search-mark${isFocusedMatch ? " active" : ""}">$1</mark>`);
}

function renderProposalCard(proposal, opts = {}) {
  const compact = Boolean(opts.compact);
  const settled = proposal.status !== "pending";
  const actionLabel =
    proposal.kind === "timer"
      ? "Apply"
      : proposal.kind === "link-device"
        ? "Review"
        : proposal.kind === "screen-draft" ? "Approve" : "Send";
  return `<div class="sig-proposal-card" data-proto-id="${esc(opts.protoId || `signal-proposal-${proposal.id}`)}" style="${compact ? "margin:8px 0 0" : ""}">
    <div class="sig-proposal-eyebrow">
      <span style="display:inline-flex;align-items:center;gap:5px">${icon("sparkles", "ico-sm")} Alpha · ${esc(proposal.title)}</span>
      ${settled ? `<span class="sig-badge-pill ${proposal.status === "approved" ? "ok" : ""}">${esc(proposal.status === "approved" ? "Approved" : "Declined")}</span>` : ""}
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
function renderOnboarding(S) {
  const linkOnly = S.signal.linkOnly;
  return `<div class="sig-shell" data-proto-id="signal-onboarding" data-alpha-sensitive="true">
    <header class="sig-header sig-header-bare">
      <button type="button" class="icon-btn" data-act="back" aria-label="Back to Home" data-proto-id="signal-onboarding-back">${icon("chevronLeft")}</button>
    </header>
    <div class="sig-onboard-wrap">
      <div style="display:flex;flex-direction:column;gap:14px;padding-top:28px">
        <span class="sig-mark-hero" aria-hidden="true">${icon("signal", "ico-lg")}</span>
        <h1 class="display-font" style="margin:0;font-size:2.35rem;line-height:1.06">Signal</h1>
      </div>
      <div style="display:flex;flex-direction:column;gap:10px">
        ${linkOnly ? '<p class="muted">Link this device from Signal on your primary phone. Creating or transferring an account is unavailable here.</p>' : ""}
        <button type="button" class="btn btn-primary btn-full" data-act="sig-start-register" ${linkOnly ? "disabled" : ""} data-proto-id="signal-onboarding-create">${icon("smartphone", "ico-sm")} Create new account</button>
        <button type="button" class="btn btn-secondary btn-full" data-act="sig-start-link" data-proto-id="signal-onboarding-link">${icon("qrCode", "ico-sm")} Link existing account</button>
        <button type="button" class="btn btn-outline btn-full" data-act="sig-start-migrate" ${linkOnly ? "disabled" : ""} data-proto-id="signal-onboarding-migrate">${icon("transfer", "ico-sm")} Transfer or restore account</button>
      </div>
    </div>
  </div>`;
}

// ── 2. Create New Account Wizard ─────────────────────────────────────────────
function renderRegister(S) {
  const reg = S.signal.reg;
  const totalSteps = reg.requireCaptcha ? 4 : 3;
  const displayStep = !reg.requireCaptcha && reg.step >= 3 ? reg.step - 1 : reg.step;
  let stepBody = "";

  if (reg.step === 1) {
    stepBody = `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-register-step-phone">
      <h2 class="display-font" style="margin:0;font-size:1.75rem">Phone number</h2>
      <input class="field mono" type="tel" placeholder="+1 415 555 0199" value="${esc(reg.phone)}" data-input="sig-reg-phone" data-proto-id="signal-reg-phone-input" aria-label="Phone number" />
      <div class="tabs-list" role="tablist" aria-label="Verification method" data-proto-id="signal-reg-transport">
        <button type="button" class="tab-trigger ${reg.transport === "sms" ? "active" : ""}" data-act="sig-reg-transport" data-val="sms">SMS code</button>
        <button type="button" class="tab-trigger ${reg.transport === "voice" ? "active" : ""}" data-act="sig-reg-transport" data-val="voice">Voice call</button>
      </div>
      ${reg.error ? `<div class="sig-banner destructive">${esc(reg.error)}</div>` : ""}
      <button type="button" class="btn btn-primary btn-full" data-act="sig-reg-next-1" data-proto-id="signal-reg-phone-submit">Continue</button>
    </div>`;
  } else if (reg.step === 2) {
    stepBody = `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-register-step-captcha">
      <h2 class="display-font" style="margin:0;font-size:1.75rem">Complete CAPTCHA</h2>
      <p style="margin:0;font-size:14px;line-height:1.45;color:var(--muted-foreground)">Complete the CAPTCHA in your browser, then paste the link below.</p>
      <button type="button" class="btn btn-secondary btn-full" data-act="sig-reg-open-captcha" data-proto-id="signal-reg-open-captcha">${icon("external", "ico-sm")} Open CAPTCHA</button>
      <input class="field mono" placeholder="Paste CAPTCHA link" value="${esc(reg.captchaToken)}" data-input="sig-reg-captcha" data-proto-id="signal-reg-captcha-input" aria-label="CAPTCHA link" />
      ${reg.error ? `<div class="sig-banner destructive">${esc(reg.error)}</div>` : ""}
      <button type="button" class="btn btn-primary btn-full" data-act="sig-reg-next-2" data-proto-id="signal-reg-captcha-submit">Continue</button>
    </div>`;
  } else if (reg.step === 3) {
    stepBody = `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-register-step-verify">
      <h2 class="display-font" style="margin:0;font-size:1.75rem">Verification code</h2>
      <div style="font-size:14px;color:var(--muted-foreground)">Sent via ${reg.transport === "voice" ? "voice call" : "SMS"} to <span class="mono">${esc(reg.phone)}</span></div>
      <input class="field sig-otp-input" maxlength="6" inputmode="numeric" placeholder="000000" value="${esc(reg.code)}" data-input="sig-reg-code" data-proto-id="signal-reg-code-input" aria-label="6-digit verification code" />
      <div style="display:flex;justify-content:space-between;align-items:center;gap:8px">
        <button type="button" class="btn btn-ghost" ${reg.resendSec > 0 ? "disabled" : ""} data-act="sig-reg-resend" data-proto-id="signal-reg-resend">${reg.resendSec > 0 ? `Resend in ${reg.resendSec}s` : "Resend code"}</button>
        <button type="button" class="btn btn-secondary" data-act="sig-reg-call-fallback" data-proto-id="signal-reg-voice-fallback">${icon("phone", "ico-sm")} Call me instead</button>
      </div>
      ${reg.error ? `<div class="sig-banner destructive">${esc(reg.error)}</div>` : ""}
      <button type="button" class="btn btn-primary btn-full" data-act="sig-reg-next-3" data-proto-id="signal-reg-verify-submit">Verify code</button>
    </div>`;
  } else {
    const initials = initialsOf(reg.displayName || "AR");
    stepBody = `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-register-step-profile">
      <h2 class="display-font" style="margin:0;font-size:1.75rem">Profile &amp; PIN</h2>
      <div style="display:flex;align-items:center;gap:14px">
        <span class="sig-avatar sig-avatar-lg note">${esc(initials)}</span>
        <div style="flex:1;min-width:0;display:flex;flex-direction:column;gap:6px">
          <input class="field" placeholder="Display name" value="${esc(reg.displayName)}" data-input="sig-reg-name" data-proto-id="signal-reg-name-input" aria-label="Display name" />
        </div>
      </div>
      <input class="field mono" type="password" placeholder="Signal PIN (at least 4 characters)" value="${esc(reg.pin)}" data-input="sig-reg-pin" data-proto-id="signal-reg-pin-input" aria-label="Signal PIN" />
      <div class="list-group">
        <div class="list-row">
          <span class="list-row-body"><span class="list-row-title">Registration Lock</span><span class="list-row-sub">Require PIN to register this number again</span></span>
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
      <span style="flex:1;font-size:13px;font-weight:600;color:var(--muted-foreground)">Step ${displayStep} of ${totalSteps}</span>
    </header>
    <div class="sig-step-dots" aria-hidden="true">
      ${Array.from({ length: totalSteps }, (_, i) => `<span class="sig-step-dot ${i + 1 <= displayStep ? "done" : ""}"></span>`).join("")}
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
    </header>
    <div class="screen-scroll no-dock-pad" style="padding:10px 20px 28px;display:flex;flex-direction:column;gap:14px">
      ${ls.substep === "qr"
        ? `<div class="sig-qr-frame" data-proto-id="signal-link-qr-card">
            <div style="display:flex;align-items:center;justify-content:space-between;width:100%">
              <span style="font-size:13px;font-weight:600">Scan from your primary phone</span>
              <span class="sig-badge-pill ${expired ? "warn" : "ok"} tabular" data-proto-id="signal-link-expiry">${expired ? "Expired" : fmtCountdown(ls.expiresSec)}</span>
            </div>
            <div style="opacity:${expired ? "0.28" : "1"};padding:6px">${signalQrSvg(ls.uri, 192)}</div>
            <p style="margin:0;text-align:center;font-size:12px;color:var(--muted-foreground)">Linking syncs your contacts and new messages. Earlier chat history stays on your primary phone.</p>
            <div style="display:flex;gap:8px;width:100%">
              <button type="button" class="btn btn-secondary" style="flex:1" data-act="sig-link-refresh" data-proto-id="signal-link-refresh">${icon("refresh", "ico-sm")} Refresh QR</button>
              <button type="button" class="btn btn-secondary" style="flex:1" data-act="sig-link-copy" data-proto-id="signal-link-copy">${icon("copy", "ico-sm")} Copy link</button>
            </div>
          </div>`
        : `<div class="card" style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-link-naming">
            <span class="sig-badge-pill ok" style="align-self:flex-start">${icon("check", "ico-sm")} Device linked</span>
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
        <strong style="font-size:15px">Signal PIN</strong>
        <span class="sig-badge-pill ${m.pinTriesLeft <= 3 ? "warn" : ""}" data-proto-id="signal-migrate-pin-tries">${m.pinTriesLeft} attempts left</span>
      </div>
      <input class="field mono" type="tel" value="${esc(m.phone)}" placeholder="+1 415 555 0199" data-input="sig-mig-phone" data-proto-id="signal-migrate-phone-input" aria-label="Phone number" />
      <input class="field mono" type="password" placeholder="Enter Signal PIN" value="${esc(m.pin)}" ${m.pinLocked ? "disabled" : ""} data-input="sig-mig-pin" data-proto-id="signal-migrate-pin-input" aria-label="Signal PIN" />
      ${m.pinError ? `<div class="sig-banner ${m.pinLocked ? "destructive" : "warn"}" data-proto-id="signal-migrate-pin-error">${esc(m.pinError)}</div>` : ""}
      <button type="button" class="btn btn-primary btn-full" ${m.pinLocked ? "disabled" : ""} data-act="sig-mig-pin-submit" data-proto-id="signal-migrate-pin-submit">Restore account</button>
    </div>`;
  } else if (m.tab === "transfer") {
    body = m.transferStep === "qr"
      ? `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-migrate-transfer">
          <div class="sig-qr-frame">
            <span style="font-size:13px;font-weight:600">Scan from your previous phone</span>
            ${signalQrSvg(m.transferUri, 188)}
          </div>
          ${m.transferError ? `<div class="sig-banner warn">${esc(m.transferError)}</div>` : ""}
        </div>`
      : `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-migrate-transfer-code">
          <div class="sig-sas-card">
            <span class="sig-badge-pill">${icon("shieldCheck", "ico-sm")} Verify code</span>
            <div class="sig-sas-digits" data-proto-id="signal-migrate-verify-code">${/^\d{3} ?\d{3}$/.test(m.verifyCode) ? esc(m.verifyCode) : "Waiting for a code"}</div>
            <span style="font-size:13px;color:var(--muted-foreground)">Confirm both devices display this code.</span>
          </div>
          <div style="display:flex;gap:8px">
            <button type="button" class="btn btn-secondary" style="flex:1" data-act="sig-mig-code-cancel" data-proto-id="signal-migrate-code-cancel">Cancel</button>
            <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-mig-code-match" data-proto-id="signal-migrate-code-match" data-code="${esc(m.verifyCode)}" ${/^\d{3} ?\d{3}$/.test(m.verifyCode) ? "" : "disabled"}>Codes match</button>
          </div>
        </div>`;
  } else {
    body = `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-migrate-backup">
      <div class="list-group">
        <div class="list-row">
          <span class="list-row-icon">${icon("fileText", "ico-sm")}</span>
          <span class="list-row-body"><span class="list-row-title">${esc(m.backupFile)}</span><span class="list-row-sub">${esc(m.backupSize)}</span></span>
          <span class="sig-badge-pill ok">Ready</span>
        </div>
      </div>
      <textarea class="field mono" rows="3" placeholder="30-digit backup passphrase (6 groups of 5)" data-input="sig-mig-backup-pass" data-proto-id="signal-migrate-backup-input" aria-label="30-digit backup passphrase">${esc(m.backupPassphrase)}</textarea>
      ${m.backupError ? `<div class="sig-banner destructive">${esc(m.backupError)}</div>` : ""}
      <button type="button" class="btn btn-primary btn-full" data-act="sig-mig-backup-import" data-proto-id="signal-migrate-backup-import">${icon("upload", "ico-sm")} Import backup</button>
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
function signalCredential(value) {
  return /(?:sgnl:\/\/(?:linkdevice|transfer)\?|signalcaptcha:\/\/|tg:\/\/login\?)/i.test(value || "")
    || (/(?:code|verification|verify|otp|passcode|2fa|one[- ]time|sign-in|auth)/i.test(value || "")
      && /(?<!\p{Nd})(?:\p{Nd}{3}[-\p{Zs}]\p{Nd}{3}|\p{Nd}{4,8})(?!\p{Nd})/u.test(value));
}

function nativeSignalScreen(S, chat) {
  const sig = S.signal;
  if (!P.nativeSuite || !signalScreenAvailable(sig) || sig.overflowOpen || sig.alphaPanelOpen || sig.syncPending ||
      sig.clearChatConfirm || sig.deleteChatConfirm || sig.unlinkConfirmId != null || sig.stagedDraft ||
      sig.composerMode !== "chat" || S.scenario === "signed-out" || S.scenario === "offline") return false;
  if (!chat) {
    return !sig.activeChatId && !signalCredential(sig.searchQuery) && (S.scenario === "empty" ||
      !sig.chats.some(c => signalCredential(c.title) || signalCredential(messageSnippet(c.messages.at(-1)))));
  }
  return canComposeSignal(sig, chat) && !signalCredential(chat.title) && !signalCredential(sig.composerText)
    && !signalCredential(sig.pendingAttachment?.name) && !signalCredential(sig.inChatSearchQuery)
    && !chat.messages.some(msg => signalCredential(msg.text) || signalCredential(msg.attachment?.name));
}

function signalControl(sig, label, review = false) {
  if (!P.nativeSuite || !label) return "";
  return ` data-native-control="${esc(label)}" data-native-visit="${sig.screenVisit}"${review ? ' data-native-review="true"' : ""}`;
}

function signalClearSearch(available, value) {
  if (!P.nativeSuite || !value) return "";
  return ui.iconBtn({ icon: "x", ariaLabel: "Clear search", act: "sig-clear-search", id: "signal-clear-search",
    attrs: ui.native(available && "Clear search") });
}

function listedSignalChats(S) {
  const sig = S.signal;
  const q = sig.searchQuery.trim().toLowerCase();

  return (S.scenario === "empty" ? [] : sig.chats).filter((c) => {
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
      c.messages.some((m) => messageSnippet(m).toLowerCase().includes(q))
    );
  }).sort((a, b) => {
    const pinDiff = Number(b.pinned && !b.archived) - Number(a.pinned && !a.archived);
    if (pinDiff !== 0) return pinDiff;
    return (b.lastMessageAt || 0) - (a.lastMessageAt || 0);
  });
}

function renderChatsList(S) {
  const sig = S.signal;
  const controls = nativeSignalScreen(S);
  const reqCount = P.nativeSuite && S.scenario === "empty" ? 0 : sig.chats.filter((c) => c.requestState === "pending").length;
  const unreadTotal = sig.chats.filter((c) => !c.archived && c.requestState === "accepted").reduce((sum, c) => sum + c.unread, 0);
  const filtered = listedSignalChats(S);

  const pendingProposal = S.scenario === "empty" ? null : sig.proposals.find((p) => p.status === "pending");
  const filterTabs = [
    ["all", "All", 0],
    ["unread", "Unread", P.nativeSuite && S.scenario === "empty" ? 0 : unreadTotal],
    ["groups", "Groups", 0],
    ...(!P.nativeSuite || reqCount ? [["requests", "Requests", reqCount]] : []),
    ...(P.nativeSuite ? [] : [["archived", "Archived", 0]]),
  ];

  const rowsHtml = filtered.length === 0
    ? `<div class="empty-state" data-proto-id="signal-chats-empty">${icon("signal", "ico-xl")}<strong style="color:var(--foreground)">No conversations</strong></div>`
    : filtered.map((c) => {
        const last = c.messages[c.messages.length - 1];
        const previewPrefix = last && last.from === "me" ? "" : c.kind === "group" && last && !last.deleted ? `${last.senderName.split(" ")[0]}: ` : "";
        const snippetText = c.typing ? "Typing…" : last ? `${previewPrefix}${messageSnippet(last)}` : "No messages yet";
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
                ${last && last.from === "me" && !c.typing && !last.deleted ? renderTick(last.status) : ""}
                <span style="overflow:hidden;text-overflow:ellipsis">${esc(snippetText)}</span>
              </span>
              <span class="sig-chat-row-meta">
                ${c.disappearingSec ? `<span style="display:inline-flex;align-items:center" aria-label="Disappearing ${fmtTimerShort(c.disappearingSec)}">${icon("timer", "ico-sm")}</span>` : ""}
                ${c.pinned && !c.archived ? `<span aria-label="Pinned">${icon("pin", "ico-sm")}</span>` : ""}
                ${c.unread > 0 ? `<span class="sig-count-pill" aria-label="${c.unread} unread">${c.unread}</span>` : ""}
              </span>
            </span>
          </span>
        </button>`;
      }).join("");

  return `<div class="sig-shell" data-proto-id="signal-chats"${controls ? ' data-native-title="Signal chats"' : ""}>
    <header class="sig-header" data-proto-id="signal-chats-header">
      <button type="button" class="sig-avatar-btn" data-act="sig-open-sheet" data-sheet="settings" aria-label="Signal settings" data-proto-id="signal-owner-avatar">
        <span class="sig-avatar note">${esc(sig.profile.initials)}</span>
      </button>
      <h1 class="sig-header-title">Signal</h1>
${P.nativeSuite ? "" : `      <button type="button" class="icon-btn" data-act="sig-toggle-search" aria-label="Search Signal" data-proto-id="signal-search-toggle">${icon("search")}</button>`}
      <button type="button" class="icon-btn" data-act="sig-toggle-overflow" aria-label="More options" data-proto-id="signal-overflow-btn">${icon("more")}</button>
      ${sig.overflowOpen ? `<div class="sig-overflow-menu" role="menu" data-proto-id="signal-overflow-menu">
        ${P.nativeSuite ? `
          ${sig.accountMode === "linked" ? `<button type="button" class="sig-overflow-item" role="menuitem" data-act="sig-phone-sync" data-proto-id="signal-menu-sync"${sig.syncPending ? " disabled" : ""}>${icon("refresh", "ico-sm")} ${sig.syncPending ? "Syncing…" : "Sync from phone"}</button>` : ""}
          <button type="button" class="sig-overflow-item" role="menuitem" data-act="sig-filter" data-filter="${sig.filter === "archived" ? "all" : "archived"}" data-proto-id="signal-menu-archive">${icon("archive", "ico-sm")} ${sig.filter === "archived" ? "All chats" : "Archived"}</button>` : ""}
        <button type="button" class="sig-overflow-item" role="menuitem" data-act="sig-open-sheet" data-sheet="new-group" data-proto-id="signal-menu-new-group">${icon("users", "ico-sm")} New group</button>
        <button type="button" class="sig-overflow-item" role="menuitem" data-act="sig-open-sheet" data-sheet="linked-devices" data-proto-id="signal-menu-linked-devices">${icon("laptop", "ico-sm")} Linked devices</button>
        <button type="button" class="sig-overflow-item" role="menuitem" data-act="sig-mark-listed-read" data-proto-id="signal-menu-mark-read">${icon("checkCheck", "ico-sm")} Mark listed chats read</button>
        <button type="button" class="sig-overflow-item" role="menuitem" data-act="sig-open-sheet" data-sheet="settings" data-proto-id="signal-menu-settings">${icon("settings", "ico-sm")} Settings</button>
      </div>` : ""}
    </header>

    ${P.nativeSuite || sig.searchOpen ? `<div class="search-wrap" style="margin:8px 14px 4px"><span class="search-ico" aria-hidden="true">${icon("search", "ico-sm")}</span><input class="search-input" type="search" placeholder="Search Signal" aria-label="Search Signal" value="${esc(sig.searchQuery)}" data-input="sig-search" data-proto-id="signal-search-input"${signalControl(sig, controls && "Search Signal")} />${signalClearSearch(controls, sig.searchQuery)}</div>` : ""}

    <div class="sig-filter-bar" role="tablist" aria-label="Filter Signal chats" data-proto-id="signal-filter-tabs">
      ${filterTabs.map(([k, label, count]) => `<button type="button" class="sig-filter-tab ${sig.filter === k ? "active" : ""}" role="tab" aria-selected="${sig.filter === k}" data-act="sig-filter" data-filter="${k}" data-proto-id="signal-filter-${k}"${signalControl(sig, controls && sig.filter !== k && label)}>
        ${esc(label)}${count > 0 ? `<span class="sig-count-pill">${count}</span>` : ""}
      </button>`).join("")}
    </div>

    ${S.scenario === "offline" ? `<div style="padding:4px 14px"><div class="sig-banner warn"><span>Offline · Showing saved messages</span></div></div>` : ""}
    ${P.nativeSuite && (sig.syncPending || sig.syncNotice) ? `<div class="sig-banner" role="status" data-proto-id="signal-sync-status"><span>${esc(sig.syncPending ? "Syncing…" : sig.syncNotice)}</span>${!sig.syncPending ? ui.iconBtn({ icon: "x", ariaLabel: "Dismiss", act: "sig-dismiss-sync", id: "signal-dismiss-sync" }) : ""}</div>` : ""}
    ${pendingProposal ? renderProposalCard(pendingProposal, { protoId: "signal-chats-proposal" }) : ""}

    <div class="sig-chat-list" data-proto-id="signal-chat-list">${rowsHtml}</div>

    <button type="button" class="sig-fab" data-act="sig-open-sheet" data-sheet="new-chat" aria-label="New chat" data-proto-id="signal-compose-fab">${icon("squarePen")}</button>
  </div>`;
}

// ── 6. Signal Conversation Thread ────────────────────────────────────────────
function canComposeSignal(sig, chat) {
  return sig.stage === "authenticated" && chat?.requestState === "accepted" && chat.safetyState !== "changed";
}

function startSignalVoice(sig) {
  const chat = getActiveChat(sig);
  if (!canComposeSignal(sig, chat) || sig.editingMsgId || sig.replyToMsgId || sig.pendingAttachment || sig.voiceRecording) return;
  sig.sheet = null;
  sig.composerMode = "chat";
  sig.voiceRecording = { chatId: chat.id, sec: 0, reviewing: false, playback: 0 };
}

function resetSignalComposer(sig) {
  sig.screenVisit++;
  sig.syncPending = false;
  sig.syncNotice = "";
  sig.voiceRecording = null;
  sig.pendingAttachment = null;
  sig.composerText = "";
  sig.composerMode = "chat";
  sig.replyToMsgId = null;
  sig.editingMsgId = null;
}

function signalVoiceBar(rec) {
  return `<div class="sig-voice-rec-bar" data-proto-id="signal-voice-recorder">
    <span class="tabular" data-proto-id="signal-voice-rec-timer">${fmtCountdown(rec.playback || rec.sec)}</span>
    <button type="button" class="icon-btn" data-act="sig-voice-cancel" aria-label="Cancel voice note" data-proto-id="signal-voice-cancel">${icon("trash", "ico-sm")}</button>
    ${rec.reviewing
      ? `<button type="button" class="btn btn-secondary" data-act="sig-voice-play" data-proto-id="signal-voice-play">${rec.playback ? "Stop preview" : "Play preview"}</button>
        <button type="button" class="btn btn-primary" data-act="sig-voice-attach" data-proto-id="signal-voice-attach" ${rec.playback ? "disabled" : ""}>Attach</button>`
      : `<span class="sig-rec-dot" aria-hidden="true"></span><span>Recording</span>
        <button type="button" class="btn btn-primary" data-act="sig-voice-stop" data-proto-id="signal-voice-stop">Stop</button>`}
  </div>`;
}

function signalComposerLabel(sig, chat) {
  return sig.pendingAttachment?.chatId === chat.id ? "Add a caption to send" : "Signal message";
}

function renderThread(S, chat) {
  const pending = S.signal.pendingAttachment;
  const attaching = pending?.chatId === chat.id;
  const controls = nativeSignalScreen(S, chat);
  const sig = S.signal;
  const q = sig.inChatSearchQuery.trim();
  const qLower = q.toLowerCase();
  const matchIds = qLower
    ? chat.messages.filter((m) => !m.deleted && (m.text || "").toLowerCase().includes(qLower)).map((m) => m.id)
    : [];
  const activeMatchIdx = matchIds.length ? ((sig.inChatMatchIdx % matchIds.length) + matchIds.length) % matchIds.length : 0;
  const activeMatchId = matchIds[activeMatchIdx] || null;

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
  else if (chat.kind === "note") subParts.push("Message yourself");
  else if (chat.typing) subParts.push("Typing…");
  if (chat.disappearingSec) subParts.push(fmtTimerShort(chat.disappearingSec));
  const subtitleText = subParts.join(" · ");

  const unreadBanner = chat.unreadBanner > 0 ? Math.min(chat.unreadBanner, chat.messages.length) : 0;
  const firstUnreadIdx = unreadBanner > 0 ? chat.messages.length - unreadBanner : -1;

  const msgsHtml = chat.messages.map((m, idx) => {
    const prev = chat.messages[idx - 1];
    const next = chat.messages[idx + 1];
    const samePrev = prev && prev.from === m.from && prev.senderName === m.senderName && idx !== firstUnreadIdx;
    const sameNext = next && next.from === m.from && next.senderName === m.senderName && idx + 1 !== firstUnreadIdx;
    const posClass = !sameNext ? "tail" : samePrev ? "mid" : "";
    const isFocusedMatch = activeMatchId === m.id;

    const deletedCopy = m.from === "me" ? "You deleted this message." : "This message was deleted.";
    const att = !m.deleted ? m.attachment : null;

    let attachHtml = "";
    if (att && att.type === "image") {
      attachHtml = `<button type="button" class="sig-img-thumb" data-act="sig-img-preview" data-id="${esc(m.id)}" aria-label="View photo ${esc(att.name)}" data-proto-id="signal-img-${esc(m.id)}">
        ${renderPhotoPreviewSvg(att.caption || att.name)}
        <span class="sig-img-caption"><span class="truncate">${esc(att.caption || att.name)}</span><span>${esc(att.size || "")}</span></span>
      </button>`;
    } else if (att && att.type === "audio") {
      const dur = att.durationSec || 12;
      const isPlaying = sig.playingAudioId === m.id;
      const elapsed = isPlaying ? Math.min(dur, sig.playingAudioSec) : 0;
      const playedBars = isPlaying ? Math.max(1, Math.round((elapsed / dur) * AUDIO_WAVE_HEIGHTS.length)) : 0;
      attachHtml = `<div class="sig-audio-player" data-proto-id="signal-audio-${esc(m.id)}">
        <button type="button" class="sig-audio-play" data-act="sig-audio-toggle" data-id="${esc(m.id)}" aria-label="${isPlaying ? "Pause voice note" : "Play voice note"}" data-proto-id="signal-audio-play-${esc(m.id)}">
          ${icon(isPlaying ? "pause" : "play", "ico-sm")}
        </button>
        <div class="sig-audio-bars" aria-hidden="true">
          ${AUDIO_WAVE_HEIGHTS.map((h, i) => `<span class="sig-audio-bar${i < playedBars ? " played" : ""}" style="height:${Math.round((h / 100) * 24)}px"></span>`).join("")}
        </div>
        <span class="sig-audio-time">${fmtCountdown(isPlaying ? elapsed : dur)}</span>
      </div>`;
    } else if (att) {
      attachHtml = `<div class="sig-attach-card">${icon("fileText", "ico-sm")}<span style="min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap"><strong>${esc(att.name)}</strong>${att.size ? ` · ${esc(att.size)}` : ""}</span></div>`;
    }

    const bodyHtml = m.deleted
      ? `<div>${esc(deletedCopy)}</div>`
      : m.text
        ? `<div>${highlightSearch(m.text, q, isFocusedMatch)}</div>`
        : "";

    const unreadDividerHtml = idx === firstUnreadIdx
      ? `<div class="sig-unread-divider" data-proto-id="signal-unread-divider"><span class="sig-unread-divider-pill">${unreadBanner} unread message${unreadBanner > 1 ? "s" : ""}</span></div>`
      : "";

    return `${unreadDividerHtml}<div class="sig-msg-wrap ${m.from} ${!samePrev ? "group-start" : ""}${isFocusedMatch ? " search-focus" : ""}" data-proto-id="signal-msg-${esc(m.id)}">
      ${chat.kind === "group" && m.from === "them" && !samePrev ? `<span class="sig-msg-sender">${esc(m.senderName)}</span>` : ""}
      <div class="sig-bubble ${m.from} ${posClass} ${m.deleted ? "deleted" : ""}" role="button" tabindex="0" data-act="sig-msg-actions" data-id="${esc(m.id)}" aria-label="Message options">
        ${m.forwarded && !m.deleted ? `<div class="sig-forwarded-eyebrow">${icon("forward", "ico-xs")} Forwarded</div>` : ""}
        ${m.quote && !m.deleted ? `<div class="sig-quote"><div class="sig-quote-sender">${esc(m.quote.sender)}</div><div class="sig-quote-text">${esc(m.quote.text)}</div></div>` : ""}
        ${attachHtml}
        ${bodyHtml}
        <span class="sig-bubble-meta">
          ${m.edited && !m.deleted ? `<span>Edited</span>` : ""}
          <span>${esc(m.time)}</span>
          ${m.from === "me" && !m.deleted ? renderTick(m.status) : ""}
        </span>
      </div>
      ${m.reactions && m.reactions.length && !m.deleted ? `<div class="sig-reactions">${m.reactions.map((em) => `<button type="button" class="sig-reaction-pill" data-act="sig-toggle-react" data-id="${esc(m.id)}" data-emoji="${esc(em)}" aria-label="Toggle ${esc(em)}"><span class="sig-reaction-chip">${esc(em)}</span></button>`).join("")}</div>` : ""}
    </div>`;
  }).join("");

  return `<div class="sig-shell" data-proto-id="signal-thread"${controls ? ' data-native-title="Signal conversation"' : ""}>
    <header class="sig-header" data-proto-id="signal-thread-header">
      <button type="button" class="icon-btn" data-act="sig-close-chat" aria-label="Back to chats" data-proto-id="signal-thread-back"${signalControl(sig, controls && !pending && !sig.composerText && "Back to chats", true)}>${icon("chevronLeft")}</button>
      <button type="button" class="sig-thread-head-info" data-act="sig-open-sheet" data-sheet="chat-info" data-proto-id="signal-thread-info-trigger">
        <span class="sig-avatar ${chat.kind === "note" ? "note" : chat.kind === "group" ? "group" : ""}">${chat.kind === "note" ? icon("pencil", "ico-sm") : esc(chat.initials)}</span>
        <span style="min-width:0;display:flex;flex-direction:column">
          <span class="sig-thread-title" style="display:inline-flex;align-items:center;gap:5px">
            <span class="truncate">${esc(chat.title)}</span>
            ${chat.safetyState === "verified" ? `<span class="sig-glyph-ok" aria-label="Verified">${icon("shieldCheck", "ico-sm")}</span>` : ""}
            ${chat.safetyState === "changed" ? `<span class="sig-glyph-warn" aria-label="Safety number changed">${icon("shieldAlert", "ico-sm")}</span>` : ""}
          </span>
          ${subtitleText || chat.disappearingSec ? `<span class="sig-thread-sub">
            ${chat.disappearingSec ? icon("timer", "ico-sm") : ""}
            <span>${esc(subtitleText)}</span>
          </span>` : ""}
        </span>
      </button>
      <button type="button" class="icon-btn" data-act="sig-thread-search-toggle" aria-label="Search in chat" data-proto-id="signal-thread-search-btn"${signalControl(sig, controls && "Search in chat")}>${icon("search", "ico-sm")}</button>
    </header>

    ${sig.inChatSearchOpen ? `<div class="sig-inchat-search" data-proto-id="signal-inchat-search-bar">
      <div class="search-wrap" style="flex:1;margin:0"><span class="search-ico" aria-hidden="true">${icon("search", "ico-sm")}</span><input class="search-input" type="search" placeholder="Search messages in chat" aria-label="Search messages in chat" value="${esc(sig.inChatSearchQuery)}" data-input="sig-inchat-search" data-proto-id="signal-inchat-search-input"${signalControl(sig, controls && "Search messages in chat")} />${signalClearSearch(controls, sig.inChatSearchQuery)}</div>
      ${q ? `<span class="tabular" style="font-size:12px;color:var(--muted-foreground);padding:0 4px" data-proto-id="signal-inchat-match-count">${matchIds.length ? `${activeMatchIdx + 1}/${matchIds.length}` : "0"}</span>` : ""}
      <button type="button" class="icon-btn" ${matchIds.length < 2 ? "disabled" : ""} data-act="sig-inchat-prev" aria-label="Previous match" data-proto-id="signal-inchat-prev">${icon("chevronUp", "ico-sm")}</button>
      <button type="button" class="icon-btn" ${matchIds.length < 2 ? "disabled" : ""} data-act="sig-inchat-next" aria-label="Next match" data-proto-id="signal-inchat-next">${icon("chevronDown", "ico-sm")}</button>
      <button type="button" class="icon-btn" data-act="sig-thread-search-toggle" aria-label="Close search">${icon("x", "ico-sm")}</button>
    </div>` : ""}

    ${chat.requestState === "pending" ? `<div class="sig-context-banner" data-proto-id="signal-request-banner">
      <div class="sig-context-banner-row">
        <span>${icon("shield", "ico-sm")}</span>
        <div><strong>${esc(chat.title)}</strong> wants to message you.</div>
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
        <div><strong>Safety number changed</strong> with ${esc(chat.title)}. Verify before sending.</div>
      </div>
      <div style="display:flex;gap:8px">
        <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-open-sheet" data-sheet="safety-number" data-proto-id="signal-safety-verify-cta">Verify safety number</button>
      </div>
    </div>` : ""}

    ${pendingProp && !sig.alphaPanelOpen ? renderProposalCard(pendingProp, { protoId: "signal-thread-proposal" }) : ""}

    <div class="sig-thread-scroll" data-proto-id="signal-thread-timeline">
      <div class="sig-date-divider">Today</div>
      ${msgsHtml || `<div class="empty-state" style="padding-top:32px"><strong style="color:var(--foreground)">No messages yet</strong></div>`}
      ${chat.typing && chat.requestState === "accepted" ? `<div class="sig-typing-bubble" aria-label="${esc(chat.title)} is typing" data-proto-id="signal-typing-indicator"><span></span><span></span><span></span></div>` : ""}
    </div>

    <div class="sig-composer-wrap" data-proto-id="signal-composer">
      ${composerLockedReason === "request"
        ? `<div class="sig-composer-locked" data-proto-id="signal-composer-locked-request"><span>Accept this message request to reply.</span></div>`
        : composerLockedReason === "blocked"
          ? `<div class="sig-composer-locked" data-proto-id="signal-composer-locked-blocked"><span>Contact blocked</span><button type="button" class="btn btn-secondary" data-act="sig-unblock-chat">Unblock</button></div>`
          : composerLockedReason === "safety"
            ? `<div class="sig-composer-locked" data-proto-id="signal-composer-locked-safety"><span>Verify safety number to send.</span><button type="button" class="btn btn-primary" data-act="sig-open-sheet" data-sheet="safety-number">Verify</button></div>`
            : `${staged ? `<div class="sig-staged-bar" data-proto-id="signal-staged-draft">
                <div class="sig-proposal-eyebrow"><span>${icon("sparkles", "ico-sm")} Alpha draft</span></div>
                <div style="font-size:13.5px;line-height:1.4">${esc(staged.text)}</div>
                <div style="display:flex;gap:6px">
                  <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-staged-send" data-proto-id="signal-staged-send">Send</button>
                  <button type="button" class="btn btn-secondary" data-act="sig-staged-load" data-proto-id="signal-staged-edit">Edit</button>
                  <button type="button" class="btn btn-ghost" data-act="sig-staged-dismiss" data-proto-id="signal-staged-dismiss">Dismiss</button>
                </div>
              </div>` : ""}
              ${replyTarget ? `<div class="sig-composer-strip" data-proto-id="signal-reply-strip">
                <div style="min-width:0;overflow:hidden"><div style="font-weight:600;color:var(--primary)">Replying to ${esc(replyTarget.senderName)}</div><div style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--muted-foreground)">${esc(messageSnippet(replyTarget))}</div></div>
                <button type="button" class="icon-btn" data-act="sig-clear-compose-ctx" aria-label="Cancel reply">${icon("x", "ico-sm")}</button>
              </div>` : ""}
              ${editTarget ? `<div class="sig-composer-strip" data-proto-id="signal-edit-strip">
                <div style="min-width:0;overflow:hidden"><div style="font-weight:600;color:var(--primary)">Editing message</div><div style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--muted-foreground)">${esc(editTarget.text)}</div></div>
                <button type="button" class="icon-btn" data-act="sig-clear-compose-ctx" aria-label="Cancel edit">${icon("x", "ico-sm")}</button>
              </div>` : ""}
              ${attaching ? `<div class="sig-composer-strip" data-proto-id="signal-attachment-pending">
                <span>${esc(pending.media.name)} · Add a caption to send</span>
                <button class="icon-btn" data-act="sig-discard-media" aria-label="Remove attachment">${icon("x", "ico-sm")}</button>
              </div>` : ""}
              ${sig.voiceRecording
                ? signalVoiceBar(sig.voiceRecording)
                : `<div class="sig-composer-bar ${sig.composerMode === "alpha" ? "alpha-mode" : ""}">
${P.nativeSuite ? "" : `                    <button type="button" ${attaching ? "disabled" : ""} class="sig-mode-toggle ${sig.composerMode === "alpha" ? "alpha" : ""}" data-act="sig-composer-swap" aria-label="Switch composer between Signal and Ask Alpha" data-proto-id="signal-composer-mode">
                      ${sig.composerMode === "alpha"
                        ? `<span style="width:18px;height:18px;display:inline-flex">${alphaMark()}</span><span>Alpha</span>`
                        : `${icon("messages", "ico-sm")}<span>Chat</span>`}
                    </button>`}
                    ${sig.composerMode === "chat" && !attaching && !editTarget && !replyTarget ? `<button type="button" class="icon-btn" data-act="sig-open-sheet" data-sheet="attach" aria-label="Attach media" data-proto-id="signal-composer-attach">${icon("plus")}</button>` : ""}
                    <input class="sig-composer-input" maxlength="4096" placeholder="${sig.composerMode === "alpha" ? `Ask Alpha about ${chat.title}…` : signalComposerLabel(sig, chat)}" value="${esc(sig.composerText)}" data-input="sig-composer" data-enter="sig-composer-send" data-proto-id="signal-composer-input"${signalControl(sig, controls && signalComposerLabel(sig, chat), true)} />
                    ${sig.composerText.trim()
                      ? `<button type="button" class="icon-btn primary" data-act="sig-composer-send" aria-label="${sig.composerMode === "alpha" ? "Ask Alpha" : "Send"}" data-proto-id="signal-composer-send">${icon("arrowUp")}</button>`
                      : attaching || editTarget || replyTarget || sig.composerMode !== "chat" ? "" : `<button type="button" class="icon-btn" data-act="sig-voice-start" aria-label="Record voice message" data-proto-id="signal-composer-mic">${icon("mic")}</button>`}
                  </div>`}`}
    </div>
  </div>`;
}

// ── 7. Signal Sheets & Dialogs ───────────────────────────────────────────────
function renderSignalSheets(S) {
  const sig = S.signal;
  const chat = getActiveChat(sig);
  const parts = [];

  // Image preview lightbox
  if (sig.imagePreview) {
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-img-preview" data-proto-id="signal-img-lightbox-scrim">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-img-lightbox">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <strong class="truncate" style="font-size:15px">${esc(sig.imagePreview.name)}</strong>
          <button type="button" class="icon-btn" data-act="sig-close-img-preview" aria-label="Close photo">${icon("x")}</button>
        </div>
        <div style="border-radius:var(--radius-option);overflow:hidden;border:1px solid var(--border)">
          ${renderPhotoPreviewSvg(sig.imagePreview.caption || sig.imagePreview.name)}
        </div>
        <div style="display:flex;align-items:center;justify-content:space-between;font-size:13px;color:var(--muted-foreground)">
          <span>${esc(sig.imagePreview.caption || "")}</span>
          <span>${esc(sig.imagePreview.size || "")}</span>
        </div>
      </div>
    </div>`);
  }

  // Message actions sheet (with custom + emoji picker, Forward, Message info, Delete for me / everyone)
  if (sig.actionMsgId && chat) {
    const msg = chat.messages.find((m) => m.id === sig.actionMsgId);
    if (msg) {
      parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-msg-actions" data-proto-id="signal-msg-actions-scrim">
        <div class="modal-sheet" data-stop="1" data-proto-id="signal-msg-actions">
          ${!msg.deleted ? `<div class="sig-emoji-bar" data-proto-id="signal-emoji-picker">
            ${QUICK_EMOJIS.map((em) => `<button type="button" class="sig-emoji-btn" data-act="sig-react-msg" data-id="${esc(msg.id)}" data-emoji="${em}">${em}</button>`).join("")}
            <button type="button" class="sig-emoji-btn" data-act="sig-emoji-more-toggle" aria-label="More reactions" aria-expanded="${sig.emojiMoreOpen}" data-proto-id="signal-emoji-more">${icon(sig.emojiMoreOpen ? "x" : "plus", "ico-sm")}</button>
          </div>` : ""}
          ${!msg.deleted && sig.emojiMoreOpen ? `<div class="sig-emoji-grid" data-proto-id="signal-emoji-grid">
            ${MORE_EMOJIS.map((em) => `<button type="button" class="sig-emoji-btn" data-act="sig-react-msg" data-id="${esc(msg.id)}" data-emoji="${em}">${em}</button>`).join("")}
          </div>` : ""}
          <div class="list-group">
            ${!msg.deleted ? `<button type="button" class="list-row pressable" data-act="sig-reply-msg" data-id="${esc(msg.id)}" data-proto-id="signal-action-reply"><span class="list-row-icon">${icon("reply", "ico-sm")}</span><span class="list-row-title">Reply</span></button>` : ""}
            ${!msg.deleted ? `<button type="button" class="list-row pressable" data-act="sig-open-forward" data-id="${esc(msg.id)}" data-proto-id="signal-action-forward"><span class="list-row-icon">${icon("forward", "ico-sm")}</span><span class="list-row-title">Forward</span></button>` : ""}
            ${!msg.deleted && msg.text ? `<button type="button" class="list-row pressable" data-act="sig-copy-msg" data-id="${esc(msg.id)}" data-proto-id="signal-action-copy"><span class="list-row-icon">${icon("copy", "ico-sm")}</span><span class="list-row-title">Copy text</span></button>` : ""}
            <button type="button" class="list-row pressable" data-act="sig-open-msg-info" data-id="${esc(msg.id)}" data-proto-id="signal-action-info"><span class="list-row-icon">${icon("info", "ico-sm")}</span><span class="list-row-title">Message info</span></button>
            ${msg.from === "me" && !msg.deleted && msg.text ? `<button type="button" class="list-row pressable" data-act="sig-edit-msg" data-id="${esc(msg.id)}" data-proto-id="signal-action-edit"><span class="list-row-icon">${icon("pencil", "ico-sm")}</span><span class="list-row-title">Edit message</span></button>` : ""}
            <button type="button" class="list-row pressable" data-act="sig-del-me" data-id="${esc(msg.id)}" data-proto-id="signal-action-del-me"><span class="list-row-icon">${icon("trash", "ico-sm")}</span><span class="list-row-title">Delete for me</span></button>
            ${msg.from === "me" && !msg.deleted ? `<button type="button" class="list-row pressable" data-act="sig-ask-del-all" data-id="${esc(msg.id)}" data-proto-id="signal-action-del-all"><span class="list-row-icon" style="color:var(--destructive)">${icon("trash", "ico-sm")}</span><span class="list-row-title" style="color:var(--destructive)">Delete for everyone</span></button>` : ""}
          </div>
        </div>
      </div>`);
    }
  }

  // Forward message picker sheet
  if (sig.sheet === "forward" && chat && sig.forwardMsgId) {
    const fq = sig.forwardQuery.trim().toLowerCase();
    const targets = sig.chats
      .filter((c) => c.requestState === "accepted" && !c.archived)
      .filter((c) => !fq || c.title.toLowerCase().includes(fq));
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-forward-sheet">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Forward to</h2>
          <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
        </div>
        <div class="search-wrap" style="margin:0"><span class="search-ico" aria-hidden="true">${icon("search", "ico-sm")}</span><input class="search-input" type="search" placeholder="Search chats" value="${esc(sig.forwardQuery)}" data-input="sig-forward-query" data-proto-id="signal-forward-search" /></div>
        <div class="list-group">
          ${targets.map((c) => `<button type="button" class="list-row pressable" data-act="sig-forward-send" data-target="${esc(c.id)}" data-proto-id="signal-forward-target-${esc(c.id)}">
            <span class="sig-avatar ${c.kind === "note" ? "note" : c.kind === "group" ? "group" : ""}">${c.kind === "note" ? icon("pencil", "ico-sm") : esc(c.initials)}</span>
            <span class="list-row-body"><span class="list-row-title">${esc(c.title)}</span></span>
            <span class="list-row-end">${icon("forward", "ico-sm")}</span>
          </button>`).join("")}
        </div>
      </div>
    </div>`);
  }

  // Message info / details sheet
  if (sig.sheet === "msg-info" && chat && sig.infoMsgId) {
    const msg = chat.messages.find((m) => m.id === sig.infoMsgId);
    if (msg) {
      const statusText = msg.from === "me"
        ? (msg.status === "read" ? "Read" : msg.status === "delivered" ? "Delivered" : "Sent")
        : "Received";
      parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
        <div class="modal-sheet" data-stop="1" data-proto-id="signal-msg-info-sheet">
          <div style="display:flex;align-items:center;justify-content:space-between">
            <h2 class="display-font" style="margin:0;font-size:1.5rem">Message info</h2>
            <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
          </div>
          <div class="card" style="font-size:14px;line-height:1.45">${esc(messageSnippet(msg))}</div>
          <div class="list-group">
            <div class="list-row"><span class="list-row-body"><span class="list-row-title">From</span><span class="list-row-sub">${esc(msg.from === "me" ? "You" : msg.senderName)}</span></span></div>
            <div class="list-row"><span class="list-row-body"><span class="list-row-title">Sent</span><span class="list-row-sub">${esc(msg.sentAt || msg.time)}</span></span></div>
            ${msg.deliveredAt || msg.status === "delivered" || msg.status === "read"
              ? `<div class="list-row"><span class="list-row-body"><span class="list-row-title">Delivered</span><span class="list-row-sub">${esc(msg.deliveredAt || msg.time)}</span></span></div>`
              : ""}
            ${msg.readAt || msg.status === "read"
              ? `<div class="list-row"><span class="list-row-body"><span class="list-row-title">Read</span><span class="list-row-sub">${esc(msg.readAt || msg.time)}</span></span></div>`
              : ""}
            <div class="list-row"><span class="list-row-body"><span class="list-row-title">Status</span><span class="list-row-sub">${esc(statusText)}${msg.edited ? " · Edited" : ""}</span></span></div>
          </div>
        </div>
      </div>`);
    }
  }

  // Delete for everyone confirm dialog
  if (sig.deleteConfirm) {
    parts.push(`<div class="dialog-scrim" data-proto-id="signal-delete-confirm-dialog">
      <div class="dialog-box">
        <strong style="font-size:17px">Delete for everyone?</strong>
        <span style="font-size:14px;color:var(--muted-foreground)">Removes this message for all participants in this chat.</span>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-secondary" data-act="sig-cancel-del-all">Cancel</button>
          <button type="button" class="btn btn-destructive" data-act="sig-confirm-del-all" data-proto-id="signal-confirm-del-all">Delete</button>
        </div>
      </div>
    </div>`);
  }

  // Clear chat confirm dialog
  if (sig.clearChatConfirm && chat) {
    parts.push(`<div class="dialog-scrim" data-proto-id="signal-clear-chat-dialog">
      <div class="dialog-box">
        <strong style="font-size:17px">Clear chat history?</strong>
        <span style="font-size:14px;color:var(--muted-foreground)">Deletes all messages in ${esc(chat.title)} on this device.</span>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-secondary" data-act="sig-cancel-clear-chat">Cancel</button>
          <button type="button" class="btn btn-destructive" data-act="sig-confirm-clear-chat" data-proto-id="signal-confirm-clear-chat">Clear</button>
        </div>
      </div>
    </div>`);
  }

  // Delete chat confirm dialog
  if (sig.deleteChatConfirm && chat) {
    parts.push(`<div class="dialog-scrim" data-proto-id="signal-delete-chat-dialog">
      <div class="dialog-box">
        <strong style="font-size:17px">Delete conversation?</strong>
        <span style="font-size:14px;color:var(--muted-foreground)">Removes ${esc(chat.title)} and its messages from this device.</span>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-secondary" data-act="sig-cancel-delete-chat">Cancel</button>
          <button type="button" class="btn btn-destructive" data-act="sig-confirm-delete-chat" data-proto-id="signal-confirm-delete-chat">Delete</button>
        </div>
      </div>
    </div>`);
  }

  // Attach media sheet
  if (sig.sheet === "attach" && chat) {
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-attach-sheet">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Send attachment</h2>
          <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
        </div>
        <div class="list-group">
          <button type="button" class="list-row pressable" data-act="sig-send-attach" data-kind="image" data-name="alpha-pvt-photo.jpg" data-size="3.1 MB" data-proto-id="signal-attach-photo"><span class="list-row-icon">${icon("photos", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Photo</span><span class="list-row-sub">alpha-pvt-photo.jpg · 3.1 MB</span></span></button>
          <button type="button" class="list-row pressable" data-act="sig-send-attach" data-kind="file" data-name="thermal-bench-v4.pdf" data-size="2.4 MB" data-proto-id="signal-attach-file"><span class="list-row-icon">${icon("fileText", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">File</span><span class="list-row-sub">thermal-bench-v4.pdf · 2.4 MB</span></span></button>
          <button type="button" class="list-row pressable" data-act="sig-voice-start-from-sheet" data-proto-id="signal-attach-voice"><span class="list-row-icon">${icon("mic", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Voice note</span><span class="list-row-sub">Record audio message</span></span></button>
        </div>
      </div>
    </div>`);
  }

  // New chat sheet
  if (sig.sheet === "new-chat") {
    const q = sig.newChatQuery.trim().toLowerCase();
    const rawContacts = (S.comms && Array.isArray(S.comms.contacts) && S.comms.contacts.length)
      ? S.comms.contacts.map((c) => ({
          id: c.id,
          name: c.name,
          initials: c.initials || initialsOf(c.name),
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
        <div class="search-wrap" style="margin:0"><span class="search-ico" aria-hidden="true">${icon("search", "ico-sm")}</span><input class="search-input" type="search" placeholder="Name, phone, or username" value="${esc(sig.newChatQuery)}" data-input="sig-newchat-query" data-proto-id="signal-new-chat-search" /></div>
        <div class="list-group">
          <button type="button" class="list-row pressable" data-act="sig-open-sheet" data-sheet="new-group" data-proto-id="signal-new-chat-group-btn"><span class="list-row-icon">${icon("users", "ico-sm")}</span><span class="list-row-title">New group</span><span class="list-row-end">${icon("chevronRight", "ico-sm")}</span></button>
          <button type="button" class="list-row pressable" data-act="sig-open-chat" data-id="sig-note" data-proto-id="signal-new-chat-note"><span class="list-row-icon" style="background:var(--alpha);color:var(--alpha-foreground)">${icon("pencil", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Note to Self</span><span class="list-row-sub">Message yourself</span></span></button>
        </div>
        <div class="list-group">
          ${contacts.map((c) => `<button type="button" class="list-row pressable" data-act="sig-start-contact-chat" data-name="${esc(c.name)}" data-phone="${esc(c.phones[0] || "")}" data-initials="${esc(c.initials)}">
            <span class="sig-avatar">${esc(c.initials)}</span>
            <span class="list-row-body"><span class="list-row-title">${esc(c.name)}</span><span class="list-row-sub">${esc(c.phones[0] || "")}</span></span>
          </button>`).join("")}
          ${q && contacts.length === 0 ? `<button type="button" class="list-row pressable" data-act="sig-start-contact-chat" data-name="${esc(sig.newChatQuery.trim())}" data-phone="${esc(sig.newChatQuery.trim())}" data-initials="${esc(initialsOf(sig.newChatQuery.trim()))}">
            <span class="list-row-icon">${icon("userPlus", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">Message ${esc(sig.newChatQuery.trim())}</span></span>
          </button>` : ""}
        </div>
      </div>
    </div>`);
  }

  // New group sheet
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
        <input class="field" placeholder="Description (optional)" value="${esc(g.description)}" data-input="sig-newgroup-desc" data-proto-id="signal-new-group-desc" />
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

  // Chat info / Group info sheet
  if (sig.sheet === "chat-info" && chat) {
    const timerLabel = fmtTimerLabel(chat.disappearingSec);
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
          ${chat.kind === "group" && chat.description && !sig.groupDescEditing ? `<span style="font-size:13.5px;color:var(--muted-foreground);max-width:290px">${esc(chat.description)}</span>` : ""}
          ${chat.safetyState === "verified" ? `<span class="sig-badge-pill ok">${icon("shieldCheck", "ico-sm")} Safety number verified</span>` : ""}
          ${chat.safetyState === "changed" ? `<span class="sig-badge-pill warn">${icon("shieldAlert", "ico-sm")} Safety number changed</span>` : ""}
        </div>

        ${chat.kind === "group" ? `<div class="card" style="display:flex;flex-direction:column;gap:10px" data-proto-id="signal-group-details">
          ${sig.groupDescEditing
            ? `<div style="display:flex;flex-direction:column;gap:8px">
                <input class="field" placeholder="Add group description" value="${esc(sig.groupDescDraft)}" data-input="sig-group-desc" data-proto-id="signal-group-desc-input" aria-label="Group description" />
                <div style="display:flex;gap:8px">
                  <button type="button" class="btn btn-secondary" style="flex:1" data-act="sig-group-desc-cancel">Cancel</button>
                  <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-group-desc-save" data-proto-id="signal-group-desc-save">Save</button>
                </div>
              </div>`
            : `<button type="button" class="list-row pressable" style="padding:0" data-act="sig-group-desc-edit" data-proto-id="signal-group-desc-edit">
                <span class="list-row-icon">${icon("pencil", "ico-sm")}</span>
                <span class="list-row-body"><span class="list-row-title">Group description</span><span class="list-row-sub">${esc(chat.description || "Add description")}</span></span>
              </button>`}
          <div class="list-row" style="padding:0">
            <span class="list-row-icon">${icon("link", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">Group invite link</span><span class="list-row-sub">${chat.inviteLinkEnabled ? "On" : "Off"}</span></span>
            <button type="button" class="sig-switch" role="switch" aria-checked="${Boolean(chat.inviteLinkEnabled)}" aria-label="Group invite link" data-act="sig-group-toggle-link" data-proto-id="signal-group-link-toggle"></button>
          </div>
          ${chat.inviteLinkEnabled ? `<div style="display:flex;flex-direction:column;gap:8px" data-proto-id="signal-group-invite-link">
            <div class="sig-invite-box">${esc(chat.inviteLink || "https://signal.group/#CjQKIH9s2pL8xV4mN7qR1")}</div>
            <div style="display:flex;gap:8px">
              <button type="button" class="btn btn-secondary" style="flex:1" data-act="sig-group-copy-link" data-proto-id="signal-group-copy-link">${icon("copy", "ico-sm")} Copy link</button>
              <button type="button" class="btn btn-ghost" style="flex:1" data-act="sig-group-reset-link" data-proto-id="signal-group-reset-link">${icon("refresh", "ico-sm")} Reset link</button>
            </div>
          </div>` : ""}
          ${chat.isAdmin ? `<div class="list-row" style="padding:0">
            <span class="list-row-icon">${icon("lock", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">Only admins can edit group</span></span>
            <button type="button" class="sig-switch" role="switch" aria-checked="${Boolean(chat.adminOnly)}" aria-label="Only admins can edit group" data-act="sig-group-toggle-admin-only" data-proto-id="signal-group-admin-only"></button>
          </div>` : ""}
        </div>` : ""}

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
            <span class="list-row-body"><span class="list-row-title">View safety number</span></span>
            <span class="list-row-end">${icon("chevronRight", "ico-sm")}</span>
          </button>
          <button type="button" class="list-row pressable" data-act="sig-chat-archive" data-proto-id="signal-info-archive-row">
            <span class="list-row-icon">${icon("archive", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">${chat.archived ? "Unarchive chat" : "Archive chat"}</span></span>
          </button>
          <button type="button" class="list-row pressable" data-act="sig-ask-clear-chat" data-proto-id="signal-info-clear-row">
            <span class="list-row-icon">${icon("trash", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">Clear chat</span></span>
          </button>
          ${chat.kind !== "note" ? `<button type="button" class="list-row pressable" data-act="sig-ask-delete-chat" data-proto-id="signal-info-delete-row">
            <span class="list-row-icon" style="color:var(--destructive)">${icon("trash", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title" style="color:var(--destructive)">Delete chat</span></span>
          </button>` : ""}
        </div>

        ${chat.kind === "group" && chat.members ? `<div class="list-group" data-proto-id="signal-group-members">
          ${chat.members.map((mem, idx) => `<div class="list-row">
            <span class="list-row-body"><span class="list-row-title">${esc(mem.name)}${mem.isSelf ? " (You)" : ""}</span><span class="list-row-sub">${esc(mem.role)}</span></span>
            ${chat.isAdmin && !mem.isSelf ? `<div style="display:flex;gap:4px">
              <button type="button" class="btn btn-ghost" style="padding:0 10px;font-size:12.5px" data-act="sig-group-toggle-role" data-idx="${idx}" data-proto-id="signal-member-role-${idx}">${mem.role === "Admin" ? "Demote" : "Make admin"}</button>
              <button type="button" class="btn btn-ghost" style="padding:0 10px;font-size:12.5px;color:var(--destructive)" data-act="sig-group-remove-member" data-idx="${idx}" data-proto-id="signal-member-remove-${idx}">Remove</button>
            </div>` : ""}
          </div>`).join("")}
        </div>` : ""}

        ${chat.kind === "direct" ? `<button type="button" class="btn btn-outline btn-full" style="color:var(--destructive);border-color:var(--destructive)" data-act="sig-block-toggle" data-proto-id="signal-info-block-btn">${icon("ban", "ico-sm")} ${chat.requestState === "blocked" ? "Unblock contact" : "Block contact"}</button>` : ""}
      </div>
    </div>`);
  }

  // Disappearing timer sheet (per chat)
  if (sig.sheet === "disappearing" && chat) {
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-open-sheet" data-sheet="chat-info">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-disappearing-sheet">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Disappearing messages</h2>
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

  // Default disappearing timer sheet (settings)
  if (sig.sheet === "default-timer") {
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-open-sheet" data-sheet="settings">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-default-timer-sheet">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Default timer for new chats</h2>
          <button type="button" class="icon-btn" data-act="sig-open-sheet" data-sheet="settings" aria-label="Back">${icon("x")}</button>
        </div>
        <div class="list-group">
          ${TIMER_OPTIONS.map(([sec, label]) => `<button type="button" class="list-row pressable" data-act="sig-set-default-timer" data-sec="${sec}" data-proto-id="signal-default-timer-opt-${sec}">
            <span class="list-row-title">${esc(label)}</span>
            <span class="list-row-end">${sig.settings.defaultTimer === sec ? `<span style="color:var(--primary)">${icon("check", "ico-sm")}</span>` : ""}</span>
          </button>`).join("")}
        </div>
      </div>
    </div>`);
  }

  // Safety number sheet
  if (sig.sheet === "safety-number" && chat) {
    const groups = chat.safetyNumber.split(" ");
    const verified = chat.safetyState === "verified";
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-safety-number" data-alpha-sensitive="true">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Safety number</h2>
          <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
        </div>
        <div style="font-size:14px;font-weight:600">${esc(chat.title)}</div>
        ${chat.safetyState === "changed" ? `<div class="sig-banner warn"><span>Safety number changed. Compare numbers before marking verified.</span></div>` : ""}
        <p>Compare all 60 digits with your contact before marking verified.</p>
        <div class="sig-safety-grid" aria-label="Safety number" data-proto-id="signal-safety-digits">
          ${groups.map((g) => `<span>${esc(g)}</span>`).join("")}
        </div>
        <button type="button" class="btn ${verified ? "btn-secondary" : "btn-primary"} btn-full" data-act="sig-toggle-verify" data-proto-id="signal-safety-verify-btn" data-chat="${esc(chat.id)}" data-number="${esc(chat.safetyNumber)}" ${verified || !/^\d{60}$/.test(groups.join("")) ? "disabled" : ""}>
          ${icon("shieldCheck", "ico-sm")} ${verified ? "Verified" : "Mark as verified"}
        </button>
      </div>
    </div>`);
  }

  // Linked devices sheet
  if (sig.sheet === "linked-devices") {
    const isPrimary = sig.accountMode === "primary";
    const cl = sig.companionLink;
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-linked-devices">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Linked devices</h2>
          <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
        </div>
        <div class="list-group" data-proto-id="signal-devices-list">
          ${sig.devices.map((d) => `<div class="list-row">
            <span class="list-row-icon">${icon(d.kind === "primary" ? "smartphone" : "laptop", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">${esc(d.name)}</span><span class="list-row-sub">${esc(d.lastSeen)}</span></span>
            ${d.kind === "linked" && isPrimary ? `<button type="button" class="btn btn-ghost" style="color:var(--destructive)" data-act="sig-ask-unlink" data-id="${d.id}" data-proto-id="signal-unlink-btn-${d.id}">Unlink</button>` : ""}
          </div>`).join("")}
        </div>
        ${isPrimary
          ? cl.reviewOpen
            ? `<div class="card" style="display:flex;flex-direction:column;gap:10px;border-color:var(--alpha)" data-proto-id="signal-companion-review" data-alpha-sensitive="true">
                <strong style="font-size:14px">Verify device</strong>
                <div class="sig-uri-box">${esc(cl.fingerprint)}</div>
                <div style="display:flex;gap:8px">
                  <button type="button" class="btn btn-secondary" style="flex:1" data-act="sig-companion-cancel">Cancel</button>
                  <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-companion-confirm" data-proto-id="signal-companion-confirm">Approve link</button>
                </div>
              </div>`
            : `<div class="card" style="display:flex;flex-direction:column;gap:10px" data-proto-id="signal-link-companion-box">
                <strong style="font-size:14px">Link new device</strong>
                <input class="field mono" placeholder="Paste link code" value="${esc(cl.uri)}" data-input="sig-companion-uri" data-proto-id="signal-companion-uri-input" aria-label="Device link code" />
                ${cl.error ? `<div class="sig-banner destructive">${esc(cl.error)}</div>` : ""}
                <button type="button" class="btn btn-primary btn-full" data-act="sig-companion-stage" data-proto-id="signal-companion-stage">Link device</button>
              </div>`
          : `<div class="sig-banner info" data-proto-id="signal-linked-restriction"><span>Linking new devices requires your primary Signal phone.</span></div>`}
      </div>
    </div>`);
  }

  // Unlink confirm dialog
  if (sig.unlinkConfirmId != null) {
    const dev = sig.devices.find((d) => d.id === sig.unlinkConfirmId);
    parts.push(`<div class="dialog-scrim" data-proto-id="signal-unlink-dialog">
      <div class="dialog-box">
        <strong style="font-size:17px">Unlink ${esc(dev ? dev.name : "device")}?</strong>
        <span style="font-size:14px;color:var(--muted-foreground)">This device will no longer send or receive Signal messages.</span>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-secondary" data-act="sig-cancel-unlink">Cancel</button>
          <button type="button" class="btn btn-destructive" data-act="sig-confirm-unlink" data-proto-id="signal-confirm-unlink">Unlink</button>
        </div>
      </div>
    </div>`);
  }

  // Profile & @username editor sheet
  if (sig.sheet === "profile-edit") {
    const pd = sig.profileDraft || sig.profile;
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-open-sheet" data-sheet="settings">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-profile-edit">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Profile</h2>
          <button type="button" class="icon-btn" data-act="sig-open-sheet" data-sheet="settings" aria-label="Back">${icon("x")}</button>
        </div>
        <div style="display:flex;justify-content:center;padding:4px 0">
          <span class="sig-avatar sig-avatar-lg note">${esc(initialsOf(pd.name || sig.profile.name))}</span>
        </div>
        <div style="display:flex;flex-direction:column;gap:10px">
          <label style="font-size:12.5px;color:var(--muted-foreground)">Display name
            <input class="field" style="margin-top:4px" placeholder="Display name" value="${esc(pd.name)}" data-input="sig-profile-name" data-proto-id="signal-profile-name-input" />
          </label>
          <label style="font-size:12.5px;color:var(--muted-foreground)">About
            <input class="field" style="margin-top:4px" placeholder="About" value="${esc(pd.about || "")}" data-input="sig-profile-about" data-proto-id="signal-profile-about-input" />
          </label>
          <label style="font-size:12.5px;color:var(--muted-foreground)">Username
            <input class="field mono" style="margin-top:4px" placeholder="username.01" value="${esc(pd.username || "")}" data-input="sig-profile-username" data-proto-id="signal-profile-username-input" />
          </label>
        </div>
        <button type="button" class="btn btn-primary btn-full" data-act="sig-profile-save" data-proto-id="signal-profile-save">Save profile</button>
      </div>
    </div>`);
  }

  // PIN & Registration Lock sheet
  if (sig.sheet === "pin-lock") {
    const st = sig.settings;
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-open-sheet" data-sheet="settings">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-pin-lock-sheet" data-alpha-sensitive="true">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Signal PIN</h2>
          <button type="button" class="icon-btn" data-act="sig-open-sheet" data-sheet="settings" aria-label="Back">${icon("x")}</button>
        </div>
        <div class="list-group">
          <div class="list-row">
            <span class="list-row-body"><span class="list-row-title">Registration Lock</span><span class="list-row-sub">Require PIN to register this number again</span></span>
            <button type="button" class="sig-switch" role="switch" aria-checked="${st.regLock}" aria-label="Registration Lock" data-act="sig-setting-toggle" data-key="regLock" data-proto-id="signal-pin-reglock-toggle"></button>
          </div>
          <div class="list-row">
            <span class="list-row-body"><span class="list-row-title">PIN reminders</span><span class="list-row-sub">Occasional prompts to confirm your PIN</span></span>
            <button type="button" class="sig-switch" role="switch" aria-checked="${st.pinReminders}" aria-label="PIN reminders" data-act="sig-setting-toggle" data-key="pinReminders" data-proto-id="signal-pin-reminders-toggle"></button>
          </div>
        </div>
        <div class="card" style="display:flex;flex-direction:column;gap:10px">
          <strong style="font-size:14px">Change Signal PIN</strong>
          <input class="field mono" type="password" placeholder="New PIN (at least 4 characters)" value="${esc(sig.pinDraft.pin)}" data-input="sig-change-pin" data-proto-id="signal-change-pin-input" aria-label="New Signal PIN" />
          ${sig.pinDraft.error ? `<div class="sig-banner destructive">${esc(sig.pinDraft.error)}</div>` : ""}
          <button type="button" class="btn btn-primary btn-full" data-act="sig-save-pin" data-proto-id="signal-save-pin-btn">Save PIN</button>
        </div>
      </div>
    </div>`);
  }

  // Settings sheet
  if (sig.sheet === "settings") {
    const st = sig.settings;
    const acceptedChats = sig.chats.filter((c) => c.requestState === "accepted" && !c.archived);
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-settings">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Signal settings</h2>
          <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
        </div>
        <button type="button" class="card" style="display:flex;align-items:center;gap:12px;text-align:left;width:100%" data-act="sig-open-profile-edit" data-proto-id="signal-settings-profile-card">
          <span class="sig-avatar sig-avatar-md note">${esc(sig.profile.initials)}</span>
          <div style="flex:1;min-width:0">
            <div style="font-weight:600;font-size:15px">${esc(sig.profile.name)}</div>
            <div class="mono truncate" style="font-size:12.5px;color:var(--muted-foreground)">${esc(sig.profile.phone)}${sig.profile.username ? ` · @${esc(sig.profile.username)}` : ""}</div>
            ${sig.profile.about ? `<div class="truncate" style="font-size:12.5px;color:var(--muted-foreground);margin-top:1px">${esc(sig.profile.about)}</div>` : ""}
          </div>
          <span style="color:var(--muted-foreground)">${icon("chevronRight", "ico-sm")}</span>
        </button>

        <div class="card" style="display:flex;flex-direction:column;gap:10px" data-proto-id="signal-settings-agent">
          <strong style="font-size:14px;display:inline-flex;align-items:center;gap:6px">${icon("sliders", "ico-sm")} Ask Alpha</strong>
          <div class="tabs-list" data-proto-id="signal-agent-policy-tabs">
            <button type="button" class="tab-trigger ${st.agentPolicy === "proposal-only" ? "active" : ""}" data-act="sig-set-policy" data-policy="proposal-only" data-proto-id="signal-policy-proposal">Ask before sending</button>
            <button type="button" class="tab-trigger ${st.agentPolicy === "auto-allowlist" ? "active" : ""}" data-act="sig-set-policy" data-policy="auto-allowlist" data-proto-id="signal-policy-allowlist">Auto-reply</button>
          </div>
          ${st.agentPolicy === "auto-allowlist" ? `<div class="list-group" data-proto-id="signal-allowlist-chats">
            ${acceptedChats.map((c) => {
              const allowed = st.autoChats.includes(c.id);
              return `<div class="list-row">
                <span class="list-row-body"><span class="list-row-title">${esc(c.title)}</span><span class="list-row-sub">${allowed ? "Auto-reply" : "Ask first"}</span></span>
                <button type="button" class="sig-switch" role="switch" aria-checked="${allowed}" aria-label="Allow auto-reply in ${esc(c.title)}" data-act="sig-toggle-autochat" data-id="${esc(c.id)}"></button>
              </div>`;
            }).join("")}
          </div>
          <div style="display:flex;align-items:center;justify-content:space-between;gap:8px">
            <span style="font-size:13px;color:var(--muted-foreground)">Undo window</span>
            <div style="display:flex;gap:6px">
              ${[5, 10, 30].map((sec) => `<button type="button" class="sig-filter-tab ${st.undoWindowSec === sec ? "active" : ""}" style="min-width:44px;min-height:44px;padding:0 12px" data-act="sig-set-undo" data-sec="${sec}">${sec}s</button>`).join("")}
            </div>
          </div>` : ""}
        </div>

        <div class="list-group">
          <button type="button" class="list-row pressable" data-act="sig-open-sheet" data-sheet="pin-lock" data-proto-id="signal-settings-pin-row">
            <span class="list-row-icon">${icon("key", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">Signal PIN &amp; Registration Lock</span><span class="list-row-sub">${st.regLock ? "Registration Lock on" : "PIN enabled"}</span></span>
            <span class="list-row-end">${icon("chevronRight", "ico-sm")}</span>
          </button>
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Read receipts</span></span><button type="button" class="sig-switch" role="switch" aria-checked="${st.readReceipts}" aria-label="Read receipts" data-act="sig-setting-toggle" data-key="readReceipts" data-proto-id="signal-setting-read-receipts"></button></div>
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Typing indicators</span></span><button type="button" class="sig-switch" role="switch" aria-checked="${st.typingIndicators}" aria-label="Typing indicators" data-act="sig-setting-toggle" data-key="typingIndicators" data-proto-id="signal-setting-typing"></button></div>
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Sealed sender</span></span><button type="button" class="sig-switch" role="switch" aria-checked="${st.sealedSender}" aria-label="Sealed sender" data-act="sig-setting-toggle" data-key="sealedSender" data-proto-id="signal-setting-sealed"></button></div>
          <button type="button" class="list-row pressable" data-act="sig-open-sheet" data-sheet="default-timer" data-proto-id="signal-settings-default-timer">
            <span class="list-row-icon">${icon("timer", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">Default disappearing timer</span><span class="list-row-sub">${esc(fmtTimerLabel(st.defaultTimer))}</span></span>
            <span class="list-row-end">${icon("chevronRight", "ico-sm")}</span>
          </button>
          <button type="button" class="list-row pressable" data-act="sig-open-sheet" data-sheet="linked-devices"><span class="list-row-icon">${icon("laptop", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Linked devices</span><span class="list-row-sub">${sig.devices.length} devices</span></span><span class="list-row-end">${icon("chevronRight", "ico-sm")}</span></button>
          <button type="button" class="list-row pressable" data-act="sig-start-migrate" ${sig.linkOnly ? "disabled" : ""}><span class="list-row-icon">${icon("transfer", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Transfer or restore account</span></span><span class="list-row-end">${icon("chevronRight", "ico-sm")}</span></button>
        </div>
        <button type="button" class="btn btn-destructive btn-full" data-act="sig-ask-signout" data-proto-id="signal-settings-signout">${icon("logOut", "ico-sm")} ${sig.accountMode === "linked" ? "Unlink device" : "Sign out"}</button>
      </div>
    </div>`);
  }

  // Sign out confirm dialog
  if (sig.signOutConfirm) {
    parts.push(`<div class="dialog-scrim" data-proto-id="signal-signout-dialog">
      <div class="dialog-box">
        <strong style="font-size:17px">${sig.accountMode === "linked" ? "Unlink this device?" : "Sign out of Signal?"}</strong>
        <span style="font-size:14px;color:var(--muted-foreground)">Clears Signal messages and keys from this device.</span>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-secondary" data-act="sig-cancel-signout">Cancel</button>
          <button type="button" class="btn btn-destructive" data-act="sig-confirm-signout" data-proto-id="signal-confirm-signout">${sig.accountMode === "linked" ? "Unlink" : "Sign out"}</button>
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
    ? "Private"
    : chat
      ? `Signal · ${chat.title}`
      : "Signal · Chats";

  const quickChips = [
    ["Describe screen", "Describe the screen"],
    ["Summarize unread", "Summarize unread Signal messages"],
    ["Draft reply", chat ? `Draft reply to ${chat.title}` : "Draft reply to Maya Chen"],
    ["Search messages", "Search Signal for Studio B"],
    ["Set 24h timer", chat ? `Set 24h disappearing timer in ${chat.title}` : "Set 24h timer for Alpha Hardware Pilot"],
  ];
  if (sig.accountMode === "primary") {
    quickChips.push(["Link device", "Link a device"]);
  }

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
        <input class="sig-composer-input" maxlength="4096" placeholder="Ask Alpha…" value="${esc(sig.alphaDraft)}" data-input="sig-alpha-draft" data-enter="sig-alpha-send" data-proto-id="signal-alpha-input" />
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

// ── Home Card, Assistant Slot & Outer Prototype Toolbar Slot ─────────────────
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
    return { title: c.title, detail: messageSnippet(last) };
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
  if (S.scenario === "empty" || S.scenario === "signed-out" || S.signal.stage !== "authenticated" || S.view === "Signal") return "";
  const pending = S.signal.proposals.find((p) => p.status === "pending" && p.conversationId === S.assistant.conversationId);
  if (!pending) return "";
  return `<div style="margin-top:0.5rem" data-proto-id="assistant-signal-draft">${renderProposalCard(pending, { compact: true, protoId: `asst-signal-proposal-${pending.id}` })}</div>`;
}

function renderSignalToolbarSlot(S) {
  if (S.view !== "Signal") return "";
  const sig = S.signal;
  const sigFlowOptions = [
    ["chats", "Signal: Chats"],
    ["thread-maya", "Signal: Thread (Maya)"],
    ["thread-group", "Signal: Group"],
    ["thread-daniel", "Signal: Deleted Msg"],
    ["thread-safety", "Signal: Safety Changed"],
    ["thread-request", "Signal: Request"],
    ["onboarding", "Signal: Onboarding"],
    ["onboarding-local", "Signal: Android device linking"],
    ["register", "Signal: Register"],
    ["register-captcha", "Signal: Register (CAPTCHA)"],
    ["link-secondary", "Signal: Link QR"],
    ["link-naming", "Signal: Link Naming"],
    ["migrate-pin", "Signal: Migrate (PIN)"],
    ["migrate-transfer", "Signal: Migrate (Transfer)"],
    ["migrate-backup", "Signal: Migrate (Backup)"],
    ["devices", "Signal: Linked Devices"],
    ["settings", "Signal: Settings"],
    ["alpha", "Signal: Ask Alpha"],
  ];
  const current = sig.alphaPanelOpen ? "alpha"
    : sig.sheet === "linked-devices" ? "devices"
    : sig.sheet === "settings" || sig.sheet === "profile-edit" || sig.sheet === "pin-lock" || sig.sheet === "default-timer" ? "settings"
    : sig.stage === "onboarding" ? (sig.linkOnly ? "onboarding-local" : "onboarding")
    : sig.stage === "register" ? (sig.reg.step === 2 ? "register-captcha" : "register")
    : sig.stage === "link-secondary" ? (sig.linkSecondary.substep === "naming" ? "link-naming" : "link-secondary")
    : sig.stage === "migrate" ? `migrate-${sig.migrate.tab}`
    : sig.activeChatId === "sig-group-hw" ? "thread-group"
    : sig.activeChatId === "sig-daniel" ? "thread-daniel"
    : sig.activeChatId === "sig-elena" ? "thread-safety"
    : sig.activeChatId === "sig-req-sam" ? "thread-request"
    : sig.activeChatId ? "thread-maya"
    : "chats";

  // Contextual prototype scenario helper buttons live strictly in the outer toolbar, NEVER inside phone UI
  const helpers = [];
  if (sig.stage === "onboarding") {
    helpers.push(`<button type="button" class="proto-pill" data-act="sig-proto-open-chats" data-proto-id="proto-sig-open-chats">Open chats</button>`);
  } else if (sig.stage === "register" && sig.reg.step === 1) {
    helpers.push(`<button type="button" class="proto-pill${sig.reg.requireCaptcha ? " active" : ""}" data-act="sig-reg-toggle-captcha" data-proto-id="proto-sig-captcha-toggle">CAPTCHA: ${sig.reg.requireCaptcha ? "On" : "Off"}</button>`);
  } else if (sig.stage === "register" && sig.reg.step === 2) {
    helpers.push(`<button type="button" class="proto-pill" data-act="sig-reg-fill-captcha" data-proto-id="proto-sig-fill-captcha">Fill CAPTCHA</button>`);
  } else if (sig.stage === "register" && sig.reg.step === 3) {
    helpers.push(`<button type="button" class="proto-pill" data-act="sig-reg-fill-code" data-proto-id="proto-sig-fill-code">Fill 482910</button>`);
  } else if (sig.stage === "link-secondary" && sig.linkSecondary.substep === "qr") {
    helpers.push(`<button type="button" class="proto-pill" data-act="sig-link-simulate-scan" data-proto-id="proto-sig-sim-scan">Simulate scan</button>`);
  } else if (sig.stage === "migrate" && sig.migrate.tab === "pin") {
    helpers.push(`<button type="button" class="proto-pill" data-act="sig-mig-pin-wrong" data-proto-id="proto-sig-wrong-pin">Wrong PIN</button>`);
    helpers.push(`<button type="button" class="proto-pill" data-act="sig-mig-pin-demo" data-proto-id="proto-sig-restore-pin">Restore PIN</button>`);
  } else if (sig.stage === "migrate" && sig.migrate.tab === "transfer" && sig.migrate.transferStep === "qr") {
    helpers.push(`<button type="button" class="proto-pill" data-act="sig-mig-transfer-connect" data-proto-id="proto-sig-sim-peer">Simulate peer</button>`);
  } else if (sig.stage === "migrate" && sig.migrate.tab === "backup") {
    helpers.push(`<button type="button" class="proto-pill" data-act="sig-mig-backup-fill" data-proto-id="proto-sig-fill-backup">Fill 30 digits</button>`);
  } else if (sig.sheet === "linked-devices" && sig.accountMode === "primary" && !sig.companionLink.reviewOpen) {
    helpers.push(`<button type="button" class="proto-pill" data-act="sig-companion-sample" data-proto-id="proto-sig-sample-link">Fill sample link</button>`);
  }

  return `<label class="sr-only" for="proto-signal-flow">Signal screen</label>
    <select id="proto-signal-flow" class="proto-select" data-change="jump-signal-flow" data-proto-id="signal-flow-select" aria-label="Signal screen">
      ${sigFlowOptions.map(([k, label]) => `<option value="${k}"${current === k ? " selected" : ""}>${esc(label)}</option>`).join("")}
    </select>${helpers.join("")}`;
}

// ── Signal Agentic Prompt Helper ─────────────────────────────────────────────
function signalScreenAvailable(sig, reviewId) {
  return !isSignalSensitive(sig) && !sig.sheet && !sig.actionMsgId && !sig.deleteConfirm && !sig.signOutConfirm
    && !sig.voiceRecording && !sig.imagePreview && !sig.replyToMsgId && !sig.editingMsgId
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
  const conversation = canComposeSignal(sig, chat);
  const draftLabel = conversation && sig.composerMode === "chat" ? signalComposerLabel(sig, chat) : null;
  const canGoBack = conversation && !sig.pendingAttachment && !sig.composerText.trim();
  const labels = conversation
    ? [...(canGoBack ? ["Back to chats"] : []), "Search in chat", ...(sig.inChatSearchOpen ? ["Search messages in chat"] : []),
      ...(draftLabel ? [draftLabel] : [])]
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
  } else if ((field && name === draftLabel?.toLowerCase() && value.length <= 4096) ||
      (button && canGoBack && name === "back to chats")) {
    const id = `screen-${sig.alphaMessages.length}`;
    const back = Boolean(button);
    sig.proposals.unshift({
      id, kind: "screen-draft", chatId: chat.id, originalDraft: sig.composerText, back,
      attachment: sig.pendingAttachment,
      title: back ? "Return to chats" : `Fill ${draftLabel}`,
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
      ? unread.map((c) => `${c.title} (${c.unread}): ${messageSnippet(c.messages[c.messages.length - 1])}`).join(" · ")
      : "No unread chats.";
    sig.alphaMessages.push({
      id: `saa-${Date.now() + 1}`,
      role: "assistant",
      text: `${summary}${reqs ? ` Plus ${reqs} message request.` : ""}`,
    });
    return;
  }

  if (lower.includes("search")) {
    const term = prompt.replace(/^search(?:\s+signal)?(?:\s+for)?\s*/i, "").trim() || "Studio B";
    const hits = [];
    for (const c of sig.chats) {
      for (const m of c.messages) {
        if (!m.deleted && m.text && m.text.toLowerCase().includes(term.toLowerCase())) {
          hits.push(`${c.title}: “${m.text}”`);
        }
      }
    }
    sig.alphaMessages.push({
      id: `saa-${Date.now() + 1}`,
      role: "assistant",
      text: hits.length ? `Found ${hits.length} match(es) for “${term}”: ${hits.slice(0, 2).join(" · ")}` : `No messages matched “${term}”.`,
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
      text: `Set disappearing messages to 24 hours for ${target.title}.`,
      status: "pending",
    });
    sig.alphaMessages.push({
      id: `saa-${Date.now() + 1}`,
      role: "assistant",
      text: `Ready to set a 24-hour timer for ${target.title}.`,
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
      title: "Link device",
      text: "Open Linked Devices to verify and approve a new device.",
      status: "pending",
    });
    sig.alphaMessages.push({
      id: `saa-${Date.now() + 1}`,
      role: "assistant",
      text: "Open Linked Devices to verify and approve a new device.",
      proposalId: pid,
    });
    return;
  }

  const target = chat && chat.requestState === "accepted" && chat.safetyState !== "changed"
    ? chat
    : sig.chats.find((c) => c.id === "sig-maya") || sig.chats[0];

  const draftText = lower.includes("draft") || lower.includes("reply")
    ? "Sounds good — let's meet in Studio B at 2:00 PM Thursday. Bringing the thermal logs."
    : prompt.replace(/^(send|tell|message|reply)\s+/i, "");

  if (sig.settings.agentPolicy === "auto-allowlist" && sig.settings.autoChats.includes(target.id) && target.safetyState !== "changed") {
    const newMsg = {
      id: `sm-${Date.now()}`, from: "me", senderName: "You", text: draftText,
      time: "Just now", sentAt: "Just now", status: "sent",
    };
    target.messages.push(newMsg);
    target.lastTime = "Just now";
    target.lastMessageAt = Date.now();
    sig.alphaMessages.push({
      id: `saa-${Date.now() + 1}`,
      role: "assistant",
      text: `Sent to ${target.title}: “${draftText}”`,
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
    text: `Drafted a reply to ${target.title}.`,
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
    "sig-proto-open-chats": (S) => {
      S.signal.stage = "authenticated";
      S.signal.activeChatId = null;
      syncSignalBadge(S);
    },
    "sig-start-register": (S) => {
      if (S.signal.linkOnly) return;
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
      if (S.signal.linkOnly) return;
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
        reg.error = "Enter a phone number with country code (e.g. +1 415 555 0199).";
      } else {
        reg.error = null;
        reg.step = reg.requireCaptcha ? 2 : 3;
        reg.resendSec = 42;
      }
    },
    "sig-reg-open-captcha": (_S, _el, ctx) => { ctx.showToast("Opened CAPTCHA in browser"); return false; },
    "sig-reg-fill-captcha": (S) => {
      S.signal.reg.captchaToken = "signalcaptcha://signal-hcaptcha.5fad97ac.verified-9f31";
      S.signal.reg.error = null;
    },
    "sig-reg-next-2": (S) => {
      const reg = S.signal.reg;
      if (!reg.captchaToken.trim().startsWith("signalcaptcha://")) {
        reg.error = "Complete the CAPTCHA in your browser and paste the link.";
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
      if (sig.reg.pin.trim() && sig.reg.pin.trim().length < 4) {
        sig.reg.error = "PIN must be at least 4 characters.";
        return;
      }
      sig.profile.name = sig.reg.displayName.trim();
      sig.profile.initials = initialsOf(sig.profile.name);
      sig.profile.phone = sig.reg.phone.trim();
      sig.settings.regLock = sig.reg.regLock;
      sig.accountMode = "primary";
      sig.stage = "authenticated";
      sig.activeChatId = null;
      syncSignalBadge(S);
      ctx.showToast("Signal account ready");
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
    "sig-link-copy": (_S, _el, ctx) => { ctx.showToast("Link copied"); return false; },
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
          m.pinError = "Too many attempts. Wait 7 days or use transfer or backup.";
        } else {
          m.pinError = `Incorrect Signal PIN. ${m.pinTriesLeft} attempts left.`;
        }
      }
    },
    "sig-mig-pin-submit": (S, _el, ctx) => {
      const m = S.signal.migrate;
      if (m.pin.trim().length >= 4) {
        m.pinError = null;
        S.signal.stage = "authenticated";
        S.signal.accountMode = "primary";
        S.signal.activeChatId = null;
        syncSignalBadge(S);
        ctx.showToast("Account restored");
      } else {
        m.pinTriesLeft = Math.max(0, m.pinTriesLeft - 1);
        m.pinLocked = m.pinTriesLeft === 0;
        m.pinError = m.pinLocked ? "Too many attempts." : "Enter your Signal PIN (at least 4 characters).";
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
      ctx.showToast("Account restored");
    },
    "sig-mig-transfer-connect": (S) => { S.signal.migrate.transferStep = "code"; S.signal.migrate.transferError = null; },
    "sig-mig-code-cancel": (S) => {
      S.signal.migrate.transferStep = "qr";
      S.signal.migrate.transferError = "Codes didn't match. Transfer cancelled.";
    },
    "sig-mig-code-match": (S, el, ctx) => {
      const sig = S.signal;
      if (sig.linkOnly || sig.stage !== "migrate" || sig.migrate.tab !== "transfer" || sig.migrate.transferStep !== "code") return;
      if (!/^\d{3} ?\d{3}$/.test(sig.migrate.verifyCode) || el.dataset.code !== sig.migrate.verifyCode) return;
      S.signal.migrate.transferStep = "qr";
      S.signal.stage = "authenticated";
      S.signal.accountMode = "primary";
      S.signal.activeChatId = null;
      syncSignalBadge(S);
      ctx.showToast("Device transfer complete");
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
        ctx.showToast("Backup restored");
      }
    },

    // Chats list & thread navigation
    "sig-filter": (S, el) => { S.signal.filter = el.dataset.filter; S.signal.overflowOpen = false; },
    "sig-clear-search": (S) => {
      const sig = S.signal;
      if (sig.activeChatId) {
        sig.inChatSearchQuery = "";
        sig.inChatMatchIdx = 0;
      } else sig.searchQuery = "";
    },
    "sig-phone-sync": (S, _el, ctx) => {
      const sig = S.signal;
      if (!P.nativeSuite || !sig.overflowOpen || sig.stage !== "authenticated" || sig.activeChatId ||
          sig.accountMode !== "linked" || sig.sheet || sig.syncPending) return;
      sig.overflowOpen = false;
      const now = Date.now();
      if (S.scenario === "offline") return ctx.showToast("Signal is reconnecting. Try again when connected.");
      if (now < sig.syncAfter) return ctx.showToast("Wait a moment before requesting another sync.");
      sig.syncAfter = now + 15_000;
      sig.syncPending = true;
    },
    "sig-dismiss-sync": (S) => { S.signal.syncNotice = ""; },
    "sig-toggle-search": (S) => {
      S.signal.searchOpen = !S.signal.searchOpen;
      if (!S.signal.searchOpen) S.signal.searchQuery = "";
      S.signal.overflowOpen = false;
    },
    "sig-toggle-overflow": (S) => { S.signal.overflowOpen = !S.signal.overflowOpen; },
    "sig-mark-listed-read": (S, _el, ctx) => {
      let failed = false;
      for (const chat of listedSignalChats(S)) {
        if (chat.requestState !== "accepted" || chat.unread === 0) continue;
        if (!chat.messages.length || S.scenario === "offline") {
          failed = true;
          continue;
        }
        chat.unread = 0;
        chat.unreadBanner = 0;
      }
      S.signal.overflowOpen = false;
      syncSignalBadge(S);
      ctx.showToast(failed ? "Couldn't mark some listed chats as read." : "Listed chats marked read");
    },
    "sig-open-chat": (S, el) => {
      const targetChat = S.signal.chats.find((c) => c.id === el.dataset.id);
      if (!targetChat) return;
      S.signal.activeChatId = targetChat.id;
      if (targetChat.requestState === "accepted") {
        if (targetChat.unread > 0) targetChat.unreadBanner = targetChat.unread;
        targetChat.unread = 0;
      }
      S.signal.overflowOpen = false;
      S.signal.sheet = null;
      S.signal.inChatSearchOpen = false;
      S.signal.inChatSearchQuery = "";
      S.signal.inChatMatchIdx = 0;
      resetSignalComposer(S.signal);
      S.signal.playingAudioId = null;
      S.signal.playingAudioSec = 0;
      S.signal.groupDescEditing = false;
      syncSignalBadge(S);
    },
    "sig-close-chat": (S) => {
      const active = getActiveChat(S.signal);
      if (active) active.unreadBanner = 0;
      S.signal.activeChatId = null;
      S.signal.inChatSearchOpen = false;
      S.signal.inChatSearchQuery = "";
      S.signal.inChatMatchIdx = 0;
      resetSignalComposer(S.signal);
      S.signal.playingAudioId = null;
      S.signal.playingAudioSec = 0;
      S.signal.groupDescEditing = false;
    },
    "sig-thread-search-toggle": (S) => {
      S.signal.inChatSearchOpen = !S.signal.inChatSearchOpen;
      if (!S.signal.inChatSearchOpen) {
        S.signal.inChatSearchQuery = "";
        S.signal.inChatMatchIdx = 0;
      }
    },
    "sig-inchat-prev": (S) => { S.signal.inChatMatchIdx -= 1; },
    "sig-inchat-next": (S) => { S.signal.inChatMatchIdx += 1; },

    // Inline media & voice note playback/recording
    "sig-img-preview": (S, el) => {
      const chat = getActiveChat(S.signal);
      const msg = chat && chat.messages.find((m) => m.id === el.dataset.id);
      if (msg && msg.attachment) {
        S.signal.imagePreview = {
          name: msg.attachment.name,
          size: msg.attachment.size || "",
          caption: msg.attachment.caption || msg.text || "",
        };
      }
    },
    "sig-close-img-preview": (S) => { S.signal.imagePreview = null; },
    "sig-audio-toggle": (S, el) => {
      const id = el.dataset.id;
      if (S.signal.playingAudioId === id) {
        S.signal.playingAudioId = null;
      } else {
        S.signal.playingAudioId = id;
        S.signal.playingAudioSec = 0;
      }
    },
    "sig-voice-start": (S) => startSignalVoice(S.signal),
    "sig-voice-start-from-sheet": (S) => startSignalVoice(S.signal),
    "sig-voice-cancel": (S) => { S.signal.voiceRecording = null; },
    "sig-voice-stop": (S) => {
      const rec = S.signal.voiceRecording;
      if (!rec || rec.reviewing) return;
      rec.sec = Math.max(1, rec.sec);
      rec.reviewing = true;
    },
    "sig-voice-play": (S) => {
      const rec = S.signal.voiceRecording;
      if (rec?.reviewing) rec.playback = rec.playback ? 0 : rec.sec;
    },
    "sig-voice-attach": (S) => {
      const sig = S.signal;
      const rec = sig.voiceRecording;
      if (!rec?.reviewing || rec.playback || rec.chatId !== sig.activeChatId || !canComposeSignal(sig, getActiveChat(sig))) return;
      sig.pendingAttachment = { chatId: rec.chatId, media: { type: "audio", name: "Voice note", durationSec: rec.sec } };
      sig.voiceRecording = null;
    },
    "sig-discard-media": (S) => { S.signal.pendingAttachment = null; },

    // Requests & Safety
    "sig-req-accept": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      chat.requestState = "accepted";
      chat.unread = 0;
      chat.unreadBanner = 0;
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
    "sig-toggle-verify": (S, el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (S.signal.stage !== "authenticated" || S.signal.sheet !== "safety-number" || !chat || chat.safetyState === "verified") return;
      if (el.dataset.chat !== chat.id || el.dataset.number !== chat.safetyNumber || !/^\d{60}$/.test(chat.safetyNumber.replace(/ /g, ""))) return;
      chat.safetyState = "verified";
      ctx.showToast(`Verified ${chat.title}`);
    },

    // Composer & Message Actions
    "sig-composer-swap": (S) => {
      if (!S.signal.pendingAttachment) S.signal.composerMode = S.signal.composerMode === "chat" ? "alpha" : "chat";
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
      if (!text || text.length > 4096 || !canComposeSignal(sig, chat) || sig.voiceRecording) return;
      if (sig.pendingAttachment && (sig.pendingAttachment.chatId !== chat.id || sig.composerMode !== "chat" || sig.editingMsgId || sig.replyToMsgId)) return;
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
          sentAt: "Just now",
          deliveredAt: "Just now",
          status: "delivered",
          attachment: sig.pendingAttachment?.media,
          quote: replyMsg ? { sender: replyMsg.senderName, text: messageSnippet(replyMsg) } : undefined,
        });
        sig.pendingAttachment = null;
        chat.lastTime = "Just now";
        chat.lastMessageAt = Date.now();
        chat.unreadBanner = 0;
        sig.replyToMsgId = null;
        sig.composerText = "";
      }
    },
    "sig-send-attach": (S, el) => {
      const sig = S.signal;
      const chat = getActiveChat(sig);
      if (!canComposeSignal(sig, chat) || sig.editingMsgId || sig.replyToMsgId || sig.pendingAttachment || sig.voiceRecording) return;
      sig.pendingAttachment = { chatId: chat.id, media: { type: el.dataset.kind, name: el.dataset.name, size: el.dataset.size } };
      sig.sheet = null;
    },
    "sig-msg-actions": (S, el) => {
      S.signal.actionMsgId = el.dataset.id;
      S.signal.emojiMoreOpen = false;
    },
    "sig-close-msg-actions": (S) => {
      S.signal.actionMsgId = null;
      S.signal.emojiMoreOpen = false;
    },
    "sig-emoji-more-toggle": (S) => {
      S.signal.emojiMoreOpen = !S.signal.emojiMoreOpen;
    },
    "sig-react-msg": (S, el) => {
      const chat = getActiveChat(S.signal);
      const msg = chat && chat.messages.find((m) => m.id === el.dataset.id);
      const em = el.dataset.emoji;
      if (msg && em) {
        msg.reactions = msg.reactions || [];
        msg.reactions = msg.reactions.includes(em) ? msg.reactions.filter((x) => x !== em) : [...msg.reactions, em];
      }
      S.signal.actionMsgId = null;
      S.signal.emojiMoreOpen = false;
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
    "sig-open-forward": (S, el) => {
      S.signal.forwardMsgId = el.dataset.id;
      S.signal.forwardQuery = "";
      S.signal.actionMsgId = null;
      S.signal.sheet = "forward";
    },
    "sig-forward-send": (S, el, ctx) => {
      const fromChat = getActiveChat(S.signal);
      const msg = fromChat && fromChat.messages.find((m) => m.id === S.signal.forwardMsgId);
      const destChat = S.signal.chats.find((c) => c.id === el.dataset.target);
      if (msg && destChat) {
        destChat.messages.push({
          id: `sm-${Date.now()}`,
          from: "me",
          senderName: "You",
          text: msg.text,
          attachment: msg.attachment ? { ...msg.attachment } : undefined,
          forwarded: true,
          time: "Just now",
          sentAt: "Just now",
          deliveredAt: "Just now",
          status: "delivered",
        });
        destChat.lastTime = "Just now";
        destChat.lastMessageAt = Date.now();
        S.signal.sheet = null;
        S.signal.forwardMsgId = null;
        S.signal.activeChatId = destChat.id;
        ctx.showToast(`Forwarded to ${destChat.title}`);
      }
    },
    "sig-open-msg-info": (S, el) => {
      S.signal.infoMsgId = el.dataset.id;
      S.signal.actionMsgId = null;
      S.signal.sheet = "msg-info";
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
        if (msg) {
          msg.deleted = true;
          msg.reactions = [];
          msg.attachment = undefined;
        }
        S.signal.deleteConfirm = null;
        ctx.showToast("Deleted for everyone");
      }
    },

    // Clear / Delete chat
    "sig-ask-clear-chat": (S) => { S.signal.clearChatConfirm = true; },
    "sig-cancel-clear-chat": (S) => { S.signal.clearChatConfirm = false; },
    "sig-confirm-clear-chat": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (chat) {
        chat.messages = [];
        chat.unread = 0;
        chat.unreadBanner = 0;
      }
      S.signal.clearChatConfirm = false;
      S.signal.sheet = null;
      syncSignalBadge(S);
      ctx.showToast("Chat cleared");
    },
    "sig-ask-delete-chat": (S) => { S.signal.deleteChatConfirm = true; },
    "sig-cancel-delete-chat": (S) => { S.signal.deleteChatConfirm = false; },
    "sig-confirm-delete-chat": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (chat) {
        S.signal.chats = S.signal.chats.filter((c) => c.id !== chat.id);
        S.signal.activeChatId = null;
      }
      S.signal.deleteChatConfirm = false;
      S.signal.sheet = null;
      syncSignalBadge(S);
      ctx.showToast("Conversation deleted");
    },

    // Group description, invite link & member management
    "sig-group-desc-edit": (S) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      S.signal.groupDescDraft = chat.description || "";
      S.signal.groupDescEditing = true;
    },
    "sig-group-desc-cancel": (S) => { S.signal.groupDescEditing = false; },
    "sig-group-desc-save": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      chat.description = S.signal.groupDescDraft.trim();
      S.signal.groupDescEditing = false;
      ctx.showToast("Group description updated");
    },
    "sig-group-toggle-link": (S) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      chat.inviteLinkEnabled = !chat.inviteLinkEnabled;
      if (chat.inviteLinkEnabled && !chat.inviteLink) {
        chat.inviteLink = `https://signal.group/#CjQK${Math.random().toString(36).slice(2, 14).toUpperCase()}`;
      }
    },
    "sig-group-copy-link": (_S, _el, ctx) => { ctx.showToast("Group link copied"); return false; },
    "sig-group-reset-link": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      chat.inviteLink = `https://signal.group/#CjQK${Date.now().toString(36).toUpperCase()}X7M2`;
      ctx.showToast("Group link reset");
    },
    "sig-group-toggle-admin-only": (S) => {
      const chat = getActiveChat(S.signal);
      if (chat) chat.adminOnly = !chat.adminOnly;
    },
    "sig-group-toggle-role": (S, el, ctx) => {
      const chat = getActiveChat(S.signal);
      const idx = Number(el.dataset.idx);
      const mem = chat && chat.members && chat.members[idx];
      if (!mem || mem.isSelf) return;
      mem.role = mem.role === "Admin" ? "Member" : "Admin";
      ctx.showToast(`${mem.name} is now ${mem.role}`);
    },
    "sig-group-remove-member": (S, el, ctx) => {
      const chat = getActiveChat(S.signal);
      const idx = Number(el.dataset.idx);
      const mem = chat && chat.members && chat.members[idx];
      if (!mem || mem.isSelf) return;
      chat.members = chat.members.filter((_, i) => i !== idx);
      ctx.showToast(`Removed ${mem.name}`);
    },

    // Proposals & Staged Drafts
    "sig-proposal-approve": (S, el, ctx) => {
      const sig = S.signal;
      const prop = sig.proposals.find((p) => p.id === el.dataset.id);
      if (sig.stage !== "authenticated" || !prop || prop.status !== "pending") return;
      if (prop.kind !== "link-device" && !sig.chats.some(c => c.id === prop.chatId)) return;
      if (prop.kind === "send" && !prop.text?.trim()) return;
      if (prop.kind === "screen-draft") {
        const chat = getActiveChat(sig);
        if (S.view !== "Signal" || !sig.alphaPanelOpen || !signalScreenAvailable(sig, prop.id)
            || chat?.id !== prop.chatId || !canComposeSignal(sig, chat)
            || sig.composerMode !== "chat" || sig.composerText !== prop.originalDraft
            || sig.pendingAttachment !== prop.attachment || (prop.back && (sig.pendingAttachment || sig.composerText.trim()))) {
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
      if (sig.stagedDraft?.proposalId === prop.id) sig.stagedDraft = null;
      if (prop.kind === "send") {
        const tc = sig.chats.find((c) => c.id === prop.chatId);
        if (tc) {
          const newMsg = {
            id: `sm-${Date.now()}`, from: "me", senderName: "You", text: prop.text,
            time: "Just now", sentAt: "Just now", deliveredAt: "Just now", status: "delivered",
          };
          tc.messages.push(newMsg);
          tc.lastTime = "Just now";
          tc.lastMessageAt = Date.now();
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
      if (S.signal.stage === "authenticated" && prop?.status === "pending" && prop.kind === "send" && prop.chatId) {
        S.signal.activeChatId = prop.chatId;
        S.signal.stagedDraft = { chatId: prop.chatId, text: prop.text, proposalId: prop.id };
        S.signal.alphaPanelOpen = false;
      }
    },
    "sig-proposal-decline": (S, el, ctx) => {
      const prop = S.signal.proposals.find((p) => p.id === el.dataset.id);
      if (S.signal.stage !== "authenticated" || prop?.status !== "pending") return;
      prop.status = "declined";
      if (S.signal.stagedDraft?.proposalId === prop.id) S.signal.stagedDraft = null;
      ctx.showToast("Draft declined");
    },
    "sig-staged-send": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      const sd = S.signal.stagedDraft;
      if (!sd || !chat || S.signal.stage !== "authenticated" || sd.chatId !== chat.id || !sd.text.trim()) return;
      const prop = S.signal.proposals.find((p) => p.id === sd.proposalId);
      if (!prop || prop.kind !== "send" || prop.status !== "pending" || prop.chatId !== chat.id) return;
      prop.status = "approved";
      chat.messages.push({
        id: `sm-${Date.now()}`, from: "me", senderName: "You", text: sd.text,
        time: "Just now", sentAt: "Just now", deliveredAt: "Just now", status: "delivered",
      });
      chat.lastTime = "Just now";
      chat.lastMessageAt = Date.now();
      S.signal.stagedDraft = null;
      ctx.showToast(`Sent to ${chat.title}`);
    },
    "sig-staged-load": (S) => {
      const sig = S.signal;
      const draft = sig.stagedDraft;
      if (!draft || sig.stage !== "authenticated" || draft.chatId !== getActiveChat(sig)?.id) return;
      const pending = sig.proposals.find((p) => p.id === draft.proposalId);
      if (!pending || pending.kind !== "send" || pending.status !== "pending" || pending.chatId !== draft.chatId) return;
      sig.composerMode = "chat";
      sig.composerText = draft.text;
      S.signal.stagedDraft = null;
    },
    "sig-staged-dismiss": (S) => { S.signal.stagedDraft = null; },

    // Sheets
    "sig-open-sheet": (S, el) => {
      S.signal.sheet = el.dataset.sheet;
      S.signal.overflowOpen = false;
      S.signal.groupDescEditing = false;
      S.signal.pinDraft.error = null;
    },
    "sig-close-sheet": (S) => {
      S.signal.sheet = null;
      S.signal.groupDescEditing = false;
    },
    "sig-open-profile-edit": (S) => {
      S.signal.profileDraft = {
        name: S.signal.profile.name,
        about: S.signal.profile.about || "",
        username: S.signal.profile.username || "",
      };
      S.signal.sheet = "profile-edit";
    },
    "sig-profile-save": (S, _el, ctx) => {
      const pd = S.signal.profileDraft;
      if (!pd) return;
      const nextName = pd.name.trim() || S.signal.profile.name;
      S.signal.profile.name = nextName;
      S.signal.profile.initials = initialsOf(nextName);
      S.signal.profile.about = pd.about.trim();
      S.signal.profile.username = pd.username.trim().replace(/^@/, "");
      S.signal.profileDraft = null;
      S.signal.sheet = "settings";
      ctx.showToast("Profile updated");
    },
    "sig-save-pin": (S, _el, ctx) => {
      const pin = S.signal.pinDraft.pin.trim();
      if (pin.length < 4) {
        S.signal.pinDraft.error = "PIN must be at least 4 characters.";
        return;
      }
      S.signal.pinDraft = { pin: "", error: null };
      S.signal.settings.pinEnabled = true;
      S.signal.sheet = "settings";
      ctx.showToast("Signal PIN updated");
    },
    "sig-set-default-timer": (S, el, ctx) => {
      S.signal.settings.defaultTimer = Number(el.dataset.sec) || 0;
      S.signal.sheet = "settings";
      ctx.showToast(`Default timer: ${fmtTimerLabel(S.signal.settings.defaultTimer)}`);
    },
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
          initials: el.dataset.initials || initialsOf(name),
          phone: el.dataset.phone || "",
          pinned: false,
          muted: false,
          archived: false,
          requestState: "accepted",
          safetyState: "unverified",
          safetyNumber: "10293 84756 56473 82910 29384 75610 48576 92013 64758 19203 84756 10293",
          disappearingSec: sig.settings.defaultTimer,
          unread: 0,
          unreadBanner: 0,
          typing: false,
          lastTime: "Now",
          lastMessageAt: Date.now(),
          messages: [],
        });
        sig.activeChatId = cid;
      }
      sig.newChatQuery = "";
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
      const name = sig.newGroupDraft.name.trim() || "New Group";
      const desc = sig.newGroupDraft.description.trim();
      const cid = `sig-grp-${Date.now()}`;
      sig.chats.unshift({
        id: cid,
        kind: "group",
        title: name,
        initials: initialsOf(name),
        description: desc,
        inviteLinkEnabled: false,
        inviteLink: `https://signal.group/#CjQK${Date.now().toString(36).toUpperCase()}`,
        adminOnly: false,
        members: [
          { name: sig.profile.name, role: "Admin", isSelf: true },
          ...sig.newGroupDraft.members.map((m) => ({ name: m, role: "Member", isSelf: false })),
        ],
        isAdmin: true,
        pinned: false,
        muted: false,
        archived: false,
        requestState: "accepted",
        safetyState: "verified",
        safetyNumber: "71829 30495 61728 39405 18273 64590 29384 75612 90817 26354 48596 10293",
        disappearingSec: sig.newGroupDraft.timer,
        unread: 0,
        unreadBanner: 0,
        typing: false,
        lastTime: "Just now",
        lastMessageAt: Date.now(),
        messages: [{
          id: `sm-${Date.now()}`, from: "me", senderName: "You",
          text: `Created group “${name}”.`, time: "Just now", sentAt: "Just now", deliveredAt: "Just now", status: "delivered",
        }],
      });
      sig.newGroupDraft.name = "";
      sig.newGroupDraft.description = "";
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
        cl.error = "Enter a valid device link.";
      } else {
        cl.error = null;
        cl.fingerprint = "8F2A 91D4 C3E2 A701 · BMK4 P9RW";
        cl.reviewOpen = true;
      }
    },
    "sig-companion-cancel": (S) => { S.signal.companionLink.reviewOpen = false; },
    "sig-companion-confirm": (S, _el, ctx) => {
      const nextId = Math.max(1, ...S.signal.devices.map((d) => d.id)) + 1;
      S.signal.devices.push({ id: nextId, name: `Desktop #${nextId}`, kind: "linked", lastSeen: "Just now", created: "Today" });
      S.signal.companionLink = { uri: "", fingerprint: null, reviewOpen: false, error: null };
      ctx.showToast("Device linked");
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
      resetSignalComposer(S.signal);
      if (P.nativeSuite) {
        S.signal.syncAfter = 0;
        S.signal.proposals = [];
        S.signal.stagedDraft = null;
        S.signal.searchQuery = "";
        S.signal.inChatSearchQuery = "";
        S.signal.inChatSearchOpen = false;
      }
      S.signal.signOutConfirm = false;
      S.signal.sheet = null;
      S.signal.activeChatId = null;
      S.signal.alphaPanelOpen = false;
      S.signal.stage = "onboarding";
      syncSignalBadge(S);
      ctx.showToast("Signed out of Signal");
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
    "sig-inchat-search": (S, el) => { S.signal.inChatSearchQuery = el.value; S.signal.inChatMatchIdx = 0; return true; },
    "sig-composer": (S, el) => { S.signal.composerText = el.value; return true; },
    "sig-newchat-query": (S, el) => { S.signal.newChatQuery = el.value; return true; },
    "sig-newgroup-name": (S, el) => { S.signal.newGroupDraft.name = el.value; return false; },
    "sig-newgroup-desc": (S, el) => { S.signal.newGroupDraft.description = el.value; return false; },
    "sig-group-desc": (S, el) => { S.signal.groupDescDraft = el.value; return false; },
    "sig-forward-query": (S, el) => { S.signal.forwardQuery = el.value; return true; },
    "sig-companion-uri": (S, el) => { S.signal.companionLink.uri = el.value; return false; },
    "sig-alpha-draft": (S, el) => { S.signal.alphaDraft = el.value; return false; },
    "sig-profile-name": (S, el) => {
      if (S.signal.profileDraft) S.signal.profileDraft.name = el.value;
      return true;
    },
    "sig-profile-about": (S, el) => {
      if (S.signal.profileDraft) S.signal.profileDraft.about = el.value;
      return false;
    },
    "sig-profile-username": (S, el) => {
      if (S.signal.profileDraft) S.signal.profileDraft.username = el.value;
      return false;
    },
    "sig-change-pin": (S, el) => { S.signal.pinDraft.pin = el.value; return false; },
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
      S.signal.imagePreview = null;
      resetSignalComposer(S.signal);
      S.signal.linkOnly = f === "onboarding-local";
      if (f === "onboarding" || S.signal.linkOnly) {
        S.signal.stage = "onboarding";
        S.signal.activeChatId = null;
      } else if (f === "register") {
        S.signal.stage = "register";
        S.signal.reg.requireCaptcha = false;
        S.signal.reg.step = 1;
        S.signal.reg.error = null;
        S.signal.activeChatId = null;
      } else if (f === "register-captcha") {
        S.signal.stage = "register";
        S.signal.reg.requireCaptcha = true;
        S.signal.reg.step = 2;
        S.signal.reg.error = null;
        S.signal.activeChatId = null;
      } else if (f === "link-secondary") {
        S.signal.stage = "link-secondary";
        S.signal.linkSecondary.substep = "qr";
        S.signal.activeChatId = null;
      } else if (f === "link-naming") {
        S.signal.stage = "link-secondary";
        S.signal.linkSecondary.substep = "naming";
        S.signal.activeChatId = null;
      } else if (f.startsWith("migrate-")) {
        S.signal.stage = "migrate";
        S.signal.migrate.tab = f.replace("migrate-", "");
        S.signal.activeChatId = null;
      } else {
        S.signal.stage = "authenticated";
        if (f === "chats") { S.signal.activeChatId = null; S.signal.filter = "all"; }
        else if (f === "thread-maya") S.signal.activeChatId = "sig-maya";
        else if (f === "thread-group") S.signal.activeChatId = "sig-group-hw";
        else if (f === "thread-daniel") S.signal.activeChatId = "sig-daniel";
        else if (f === "thread-safety") S.signal.activeChatId = "sig-elena";
        else if (f === "thread-request") S.signal.activeChatId = "sig-req-sam";
        else if (f === "devices") { S.signal.activeChatId = null; S.signal.sheet = "linked-devices"; }
        else if (f === "settings") { S.signal.activeChatId = null; S.signal.sheet = "settings"; }
        else if (f === "alpha") {
          if (P.nativeSuite) S.assistantDetent = "Typing";
          else S.signal.alphaPanelOpen = true;
        }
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
      sig.imagePreview = null;
      resetSignalComposer(sig);
      sig.linkOnly = false;
      if (name === "signed-out") {
        sig.stagedDraft = null;
        sig.proposals = [];
        sig.stage = "onboarding";
        sig.activeChatId = null;
      } else {
        sig.stage = "authenticated";
      }
      syncSignalBadge(S);
    },
  },

  onNavigate: (S, view, opts) => {
    if (view !== "Signal") {
      S.signal.voiceRecording = null;
      S.signal.syncPending = false;
      S.signal.screenVisit++;
    }
    if (view === "Signal" && opts && opts.signalStage) {
      resetSignalComposer(S.signal);
      S.signal.stage = opts.signalStage;
      S.signal.sheet = opts.signalSheet || null;
      S.signal.alphaPanelOpen = !P.nativeSuite && Boolean(opts.signalAlpha);
      if (P.nativeSuite && opts.signalAlpha) S.assistantDetent = "Typing";
      if ("signalChat" in opts) S.signal.activeChatId = opts.signalChat;
      syncSignalBadge(S);
    }
  },

  onBack: (S) => {
    if (S.view !== "Signal") return false;
    const sig = S.signal;
    if (sig.voiceRecording) { sig.voiceRecording = null; return true; }
    if (sig.signOutConfirm) { sig.signOutConfirm = false; return true; }
    if (sig.unlinkConfirmId != null) { sig.unlinkConfirmId = null; return true; }
    if (sig.clearChatConfirm) { sig.clearChatConfirm = false; return true; }
    if (sig.deleteChatConfirm) { sig.deleteChatConfirm = false; return true; }
    if (sig.deleteConfirm) { sig.deleteConfirm = null; return true; }
    if (sig.imagePreview) { sig.imagePreview = null; return true; }
    if (sig.actionMsgId) { sig.actionMsgId = null; sig.emojiMoreOpen = false; return true; }
    if (sig.alphaPanelOpen) { sig.alphaPanelOpen = false; return true; }
    if (sig.sheet === "disappearing") { sig.sheet = "chat-info"; return true; }
    if (sig.sheet === "default-timer" || sig.sheet === "profile-edit" || sig.sheet === "pin-lock") { sig.sheet = "settings"; return true; }
    if (sig.sheet) { sig.sheet = null; return true; }
    if (sig.overflowOpen) { sig.overflowOpen = false; return true; }
    if (sig.stage === "authenticated" && sig.activeChatId) { resetSignalComposer(sig); sig.activeChatId = null; return true; }
    if (sig.stage !== "authenticated" && sig.stage !== "onboarding") { sig.stage = "onboarding"; return true; }
    return false;
  },

  tick: (S) => {
    if (S.view !== "Signal") return false;
    const sig = S.signal;
    let dirty = false;
    if (sig.syncPending) {
      sig.syncPending = false;
      if (sig.stage === "authenticated" && sig.accountMode === "linked" && !sig.activeChatId) {
        sig.syncNotice = S.scenario === "error"
          ? "Signal did not confirm the sync request." : "Sync requested from your phone.";
      }
      dirty = true;
    }
    if (sig.stage === "link-secondary" && sig.linkSecondary.substep === "qr" && sig.linkSecondary.expiresSec > 0) {
      sig.linkSecondary.expiresSec -= 1;
      dirty = true;
    }
    if (sig.stage === "register" && sig.reg.step === 3 && sig.reg.resendSec > 0) {
      sig.reg.resendSec -= 1;
      dirty = true;
    }
    const rec = sig.voiceRecording;
    if (rec && (rec.chatId !== sig.activeChatId || !canComposeSignal(sig, getActiveChat(sig)))) {
      sig.voiceRecording = null;
      dirty = true;
    } else if (rec && !rec.reviewing) {
      rec.sec += 1;
      rec.reviewing = rec.sec >= 90;
      dirty = true;
    } else if (rec?.playback) {
      rec.playback -= 1;
      dirty = true;
    }
    if (sig.playingAudioId) {
      const chat = getActiveChat(sig);
      const msg = chat && chat.messages.find((m) => m.id === sig.playingAudioId);
      const dur = msg && msg.attachment ? (msg.attachment.durationSec || 12) : 12;
      sig.playingAudioSec += 1;
      if (sig.playingAudioSec > dur) {
        sig.playingAudioId = null;
        sig.playingAudioSec = 0;
      }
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
        conversationId: S.assistant.conversationId,
        revision: 1,
        kind: "send",
        chatId: "sig-maya",
        chatTitle: "Maya Chen",
        title: "Send to Maya Chen",
        text: body,
        status: "pending",
      });
      return "Drafted a Signal message to Maya Chen for your approval below.";
    }
    return undefined;
  },
});

P.isSignalSensitive = isSignalSensitive;
})();
