(() => {
const P = (window.AlphaProto = window.AlphaProto || {});
const { ui, icon, svgAvatar } = P;
const { esc } = ui;

function initialsOf(name) {
  return String(name || "?").trim().split(/\s+/).map((w) => w[0] || "").join("").slice(0, 2).toUpperCase() || "?";
}

/** Deterministic crisp inline SVG QR code — zero base64. */
function svgQr(seed = "alpha-qr", label = "QR code") {
  const n = 21;
  let h = 2166136261;
  for (let i = 0; i < seed.length; i++) {
    h ^= seed.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  const rects = [];
  const finder = (ox, oy) => {
    rects.push(`<rect x="${ox}" y="${oy}" width="7" height="7" fill="currentColor"/>`);
    rects.push(`<rect x="${ox + 1}" y="${oy + 1}" width="5" height="5" fill="#fff"/>`);
    rects.push(`<rect x="${ox + 2}" y="${oy + 2}" width="3" height="3" fill="currentColor"/>`);
  };
  finder(1, 1);
  finder(n - 8, 1);
  finder(1, n - 8);
  const inFinder = (x, y) =>
    (x <= 8 && y <= 8) || (x >= n - 9 && y <= 8) || (x <= 8 && y >= n - 9);
  for (let y = 1; y < n - 1; y++) {
    for (let x = 1; x < n - 1; x++) {
      if (inFinder(x, y)) continue;
      h = Math.imul(h ^ (x * 31 + y * 17), 2246822519) >>> 0;
      if ((h & 3) === 0 || ((x + y) % 5 === 0 && (h & 1))) {
        rects.push(`<rect x="${x}" y="${y}" width="1" height="1" fill="currentColor"/>`);
      }
    }
  }
  return `<div class="qr-frame" role="img" aria-label="${esc(label)}">
    <svg viewBox="0 0 ${n} ${n}" width="168" height="168" shape-rendering="crispEdges" style="color:#111;display:block">
      <rect width="${n}" height="${n}" fill="#fff"/>
      ${rects.join("")}
    </svg>
  </div>`;
}

function currentSlackWs(S) {
  const sl = S.messaging.sl;
  return sl.workspaces.find((w) => w.id === sl.activeWsId) || sl.workspaces[0] || null;
}

function syncMessagingBadges(S) {
  if (!S.badges) return;
  const M = S.messaging;
  if (!M) return;

  if (M.tg.phase === "Ready" && S.scenario !== "empty" && S.scenario !== "signed-out") {
    const tgUnread = M.tg.chats.filter((c) => !c.archived && !c.muted).reduce((a, c) => a + (c.unread || 0), 0);
    S.badges.Telegram = tgUnread > 0 ? { count: tgUnread } : null;
  } else {
    S.badges.Telegram = null;
  }

  const ws = currentSlackWs(S);
  if (M.sl.phase === "Ready" && ws && S.scenario !== "empty" && S.scenario !== "signed-out") {
    const slUnread = ws.channels.filter((c) => !c.muted).reduce((a, c) => a + (c.unread || 0), 0);
    S.badges.Slack = slUnread > 0 ? { count: slUnread } : null;
  } else {
    S.badges.Slack = null;
  }
}

function createMessagingState() {
  return {
    messaging: {
      // ─── TELEGRAM ───
      tg: {
        phase: "Ready", // "loading"|"absent"|"unreachable"|"SignedOut"|"SessionExpired"|"CodePending"|"TwoFactorRequired"|"QrPending"|"Ready"
        countryCode: "+1",
        phoneInput: "",
        codeInput: "",
        passwordInput: "",
        qrToken: "tg-qr-1",
        authError: null,
        owner: { firstName: "Alex", lastName: "Rivera", username: "arivera", bio: "Building Alpha Phone", hue: 250 },
        filter: "All", // "All"|"Unread"|"Personal"|"Groups"|"Channels"|"Archived"
        query: "",
        openChatId: null,
        selectedMsgId: null,
        replyToId: null,
        editingMsgId: null,
        composerDrafts: {},
        inChatSearchOpen: false,
        inChatQuery: "",
        jumpHighlightId: null,
        showOlder: false,
        menuOpen: false,
        chatMenuOpen: false,
        sheet: null, // null|"profile"|"new-chat"|"peer"|"forward"|"attach"|"document"
        forwardMsgId: null,
        forwardHideSender: false,
        openDoc: null,
        newChatInput: "",
        editProfile: { firstName: "", lastName: "", bio: "", username: "" },
        proposal: {
          id: "tgp1",
          conversationId: "conv-1",
          chatId: "tgc1",
          chatTitle: "Maya Chen",
          text: "On my way to Studio B now — bringing both test devices.",
          outcome: null, // null|"Sent"|"NotDelivered"|"Unsure"
        },
        chats: [
          {
            id: "tgc-saved", title: "Saved Messages", kind: "saved", username: "arivera", hue: 250,
            pinned: true, muted: false, archived: false, unread: 0, mentions: 0, readOnly: false,
            bio: "Your cloud scratchpad", phone: "+1 (415) 555-0100", subtitle: "cloud storage",
            pinnedMsgId: null, commonGroups: [], members: [],
            messages: [
              { id: "tgm-s1", dir: "out", sender: "You", text: "Gate code for Studio B loading dock: 4819#", time: "Yesterday", date: "Yesterday", tsMin: 900, reactions: [] },
              { id: "tgm-s2", dir: "out", sender: "You", text: "Firmware checksum spec", time: "Yesterday", date: "Yesterday", tsMin: 902, doc: { name: "alpha-ota-412.pdf", size: "1.4 MB", type: "PDF Document" }, reactions: [] },
            ],
          },
          {
            id: "tgc1", title: "Maya Chen", kind: "personal", username: "mayachen", hue: 264,
            pinned: true, muted: false, archived: false, unread: 2, mentions: 0, readOnly: false,
            bio: "Product lead at Alpha Compute", phone: "+1 (415) 555-0183", subtitle: "online",
            pinnedMsgId: "tgm2", commonGroups: ["Alpha Hardware"], members: [],
            messages: [
              { id: "tgm1", dir: "in", sender: "Maya Chen", text: "Morning! Did the overnight thermal soak finish?", time: "9:10 AM", date: "Today", tsMin: 550, reactions: [] },
              { id: "tgm2", dir: "out", sender: "You", text: "Yep — peaked at 39.2 C under 60 min Gemma 4 inference.", time: "9:12 AM", date: "Today", tsMin: 552, reactions: ["👍"] },
              { id: "tgm3", dir: "in", sender: "Maya Chen", text: "Pinned that for the review deck.", replyTo: "tgm2", time: "9:14 AM", date: "Today", tsMin: 554, reactions: [] },
              { id: "tgm4", dir: "in", sender: "Maya Chen", text: "Can you drop by Studio B before 10:30?", time: "9:36 AM", date: "Today", tsMin: 576, reactions: [] },
            ],
          },
          {
            id: "tgc2", title: "Alpha Hardware", kind: "group", username: "alphahw", hue: 150,
            pinned: false, muted: false, archived: false, unread: 1, mentions: 1, readOnly: false,
            bio: "Enclosure, RF, and carrier certification", phone: "", subtitle: "4 members",
            pinnedMsgId: null, commonGroups: [],
            members: [
              { name: "Alex Rivera", handle: "arivera", role: "Owner", hue: 250 },
              { name: "Elena Rostova", handle: "erostova", role: "Admin", hue: 150 },
              { name: "Maya Chen", handle: "mayachen", role: "Member", hue: 264 },
              { name: "Marcus Vance", handle: "mvance", role: "Member", hue: 30 },
            ],
            messages: [
              { id: "tgm5", dir: "in", sender: "Elena Rostova", text: "RF chamber trace uploaded for band n77.", time: "8:40 AM", date: "Today", tsMin: 520, doc: { name: "n77-chamber-plot.pdf", size: "2.8 MB", type: "PDF Document" }, reactions: [] },
              { id: "tgm6", dir: "in", sender: "Marcus Vance", text: "@arivera ready for sign-off on rev C antenna tuning.", time: "8:44 AM", date: "Today", tsMin: 524, reactions: ["👍"] },
            ],
          },
          {
            id: "tgc3", title: "Alpha Release Feed", kind: "channel", username: "alphareleases", hue: 210,
            pinned: false, muted: false, archived: false, unread: 0, mentions: 0, readOnly: true,
            bio: "Official signed release announcements", phone: "", subtitle: "1.2K subscribers",
            pinnedMsgId: null, commonGroups: [], members: [],
            messages: [
              { id: "tgm7", dir: "in", sender: "Alpha Release Feed", text: "Build 412 (Vibestack 2.4) signed and staged for pilot phones.", time: "Yesterday", date: "Yesterday", tsMin: 780, reactions: ["👍"] },
            ],
          },
          {
            id: "tgc4", title: "Shenzhen Logistics", kind: "group", username: "", hue: 30,
            pinned: false, muted: true, archived: true, unread: 0, mentions: 0, readOnly: false,
            bio: "Customs & pilot shipments", phone: "", subtitle: "3 members",
            pinnedMsgId: null, commonGroups: [], members: [],
            messages: [
              { id: "tgm8", dir: "in", sender: "Lin Wei", text: "Batch #14 cleared SFO customs.", time: "Nov 28", date: "Nov 28", tsMin: 600, reactions: [] },
            ],
          },
        ],
      },

      // ─── SLACK ───
      sl: {
        phase: "Ready", // "loading"|"unreachable"|"Connect"|"WaitingOAuth"|"Ready"
        activeWsId: "ws1",
        tab: "All", // "All"|"Unread"|"Mentions"|"Channels"|"DMs"
        query: "",
        openChannelId: null,
        openThreadMsgId: null,
        selectedMsgId: null,
        editingMsgId: null,
        composerDrafts: {},
        threadDrafts: {},
        menuOpen: false,
        sheet: null, // null|"workspaces"|"new-dm"|"channel-info"|"profile"|"attach"
        profileUserId: null,
        newDmQuery: "",
        slashFeedback: null,
        editingDraftId: null,
        drafts: [
          {
            id: "sld1",
            conversationId: "conv-1",
            wsId: "ws1",
            channelId: "ch-release",
            channelLabel: "#release-pilot",
            text: "Build 412 passed thermal soak (39.2 C peak). Green-lighting Thursday pilot rollout.",
            outcome: null, // null|"Sent"|"NotDelivered"|"Unsure"
          },
        ],
        signedOut: [],
        workspaces: [
          {
            id: "ws1",
            teamName: "Alpha Compute",
            domain: "alphacompute.slack.com",
            ownerStatus: "In Studio B",
            directory: [
              { id: "u-alex", name: "Alex Rivera", handle: "alex", title: "Founder", status: "In Studio B", bot: false, hue: 250, presence: "online" },
              { id: "u-maya", name: "Maya Chen", handle: "maya", title: "Product Lead", status: "Reviewing build 412", bot: false, hue: 264, presence: "online" },
              { id: "u-elena", name: "Elena Rostova", handle: "elena", title: "Hardware & RF Lead", status: "RF Lab", bot: false, hue: 150, presence: "online" },
              { id: "u-marcus", name: "Marcus Vance", handle: "marcus", title: "Kernel & OTA", status: "Heads down", bot: false, hue: 30, presence: "away" },
              { id: "u-ci", name: "Release Bot", handle: "releasebot", title: "Automated CI", status: "Active", bot: true, hue: 210, presence: "online" },
            ],
            channels: [
              {
                id: "ch-release", name: "release-pilot", kind: "channel", isPrivate: false,
                topic: "Pilot build 412 verification & rollout", description: "Daily check-ins for the Alpha Phone pilot fleet.",
                muted: false, unread: 2, mentions: 1,
                members: ["u-alex", "u-maya", "u-elena", "u-marcus", "u-ci"],
                messages: [
                  {
                    id: "slm1", userId: "u-ci", dir: "in", time: "9:05 AM", date: "Today", tsMin: 545,
                    text: "Signed image alpha-412-rc2 published for @alex and @marcus.",
                    reactions: ["👍"],
                    replies: [
                      { id: "slr1", userId: "u-marcus", dir: "in", time: "9:08 AM", text: "Verified boot signature on Pixel 9 test device." },
                      { id: "slr2", userId: "u-maya", dir: "in", time: "9:11 AM", text: "Audio & camera cold start looking snappy." },
                    ],
                  },
                  {
                    id: "slm2", userId: "u-elena", dir: "in", time: "9:29 AM", date: "Today", tsMin: 569,
                    text: "@alex can we lock the carrier eSIM profile list before noon?",
                    reactions: [],
                    replies: [],
                  },
                ],
              },
              {
                id: "ch-security", name: "security-review", kind: "channel", isPrivate: true,
                topic: "Wallet custody & permission audits", description: "Private channel for security reviews and formal proof sign-offs.",
                muted: false, unread: 0, mentions: 0,
                members: ["u-alex", "u-marcus"],
                messages: [
                  {
                    id: "slm3", userId: "u-marcus", dir: "in", time: "Yesterday", date: "Yesterday", tsMin: 810,
                    text: "Confirmed: agent actions never bypass approval gates.",
                    reactions: ["👍"],
                    replies: [],
                  },
                ],
              },
              {
                id: "dm-maya", name: "Maya Chen", kind: "dm", userId: "u-maya", isPrivate: true,
                topic: "Direct message", description: "Direct messages with Maya Chen",
                muted: false, unread: 1, mentions: 0,
                members: ["u-alex", "u-maya"],
                messages: [
                  {
                    id: "slm4", userId: "u-maya", dir: "in", time: "9:31 AM", date: "Today", tsMin: 571,
                    text: "Sending over the updated Studio B demo run-of-show in a minute.",
                    reactions: [],
                    replies: [],
                  },
                ],
              },
              {
                id: "dm-elena", name: "Elena Rostova", kind: "dm", userId: "u-elena", isPrivate: true,
                topic: "Direct message", description: "Direct messages with Elena Rostova",
                muted: false, unread: 0, mentions: 0,
                members: ["u-alex", "u-elena"],
                messages: [
                  {
                    id: "slm5", userId: "u-elena", dir: "in", time: "Yesterday", date: "Yesterday", tsMin: 920,
                    text: "Thanks — carrier SIM activated cleanly.",
                    reactions: [],
                    replies: [],
                  },
                ],
              },
            ],
          },
          {
            id: "ws2",
            teamName: "Forma Design",
            domain: "formastudio.slack.com",
            ownerStatus: "",
            directory: [
              { id: "u-alex2", name: "Alex Rivera", handle: "alex", title: "Partner", status: "", bot: false, hue: 250, presence: "online" },
              { id: "u-daniel", name: "Daniel Park", handle: "daniel", title: "Type & UI", status: "Optical sizing", bot: false, hue: 210, presence: "online" },
            ],
            channels: [
              {
                id: "ch-type", name: "typography", kind: "channel", isPrivate: false,
                topic: "Denton & Söhne tokens", description: "Typography polish for Alpha Phone.",
                muted: false, unread: 1, mentions: 0,
                members: ["u-alex2", "u-daniel"],
                messages: [
                  {
                    id: "slm-f1", userId: "u-daniel", dir: "in", time: "8:55 AM", date: "Today", tsMin: 535,
                    text: "Uploaded optical size fixes for 150% text scale @alex.",
                    reactions: ["👍"],
                    replies: [],
                  },
                ],
              },
            ],
          },
        ],
      },

      // ─── SIGNAL ───
      sig: {
        phase: "linked", // "loading"|"absent"|"unreachable"|"linking"|"linked"
        qrToken: "signal-link-1",
        query: "",
        openChatId: null,
        selectedMsgId: null,
        composerDrafts: {},
        menuOpen: false,
        proposal: {
          id: "sigp1",
          chatId: "sigc1",
          recipient: "Elena Rostova",
          text: "Hardware key fingerprint verified — safe to upload build 412 symbols.",
          outcome: null, // null|"Sent"|"NotDelivered"
        },
        chats: [
          {
            id: "sigc1", name: "Elena Rostova", number: "+1 (415) 555-0148", hue: 150,
            unread: 1, time: "9:24 AM",
            messages: [
              { id: "sigm1", dir: "in", sender: "Elena Rostova", text: "Key ceremony complete. Ready for symbol upload once you confirm.", time: "9:24 AM", date: "Today", tsMin: 564, reactions: [] },
            ],
          },
          {
            id: "sigc2", name: "Security Ops", number: "3 members", hue: 210,
            unread: 0, time: "Yesterday",
            messages: [
              { id: "sigm2", dir: "in", sender: "Marcus Vance", text: "Rotated staging signing subkey cleanly.", time: "3:15 PM", date: "Yesterday", tsMin: 915, reactions: ["👍"] },
              { id: "sigm3", dir: "out", sender: "You", text: "Confirmed on hardware token.", time: "3:18 PM", date: "Yesterday", tsMin: 918, reactions: [] },
            ],
          },
        ],
      },
    },
  };
}

// ─── SHARED MESSAGING COMPONENTS ────────────────────────────────────────────

function renderAuthStepFrame({ id, platform, title, subtitle, body, footer }) {
  return `<div class="screen-scroll no-dock-pad">
    <div class="auth-step-frame" data-alpha-sensitive="true" data-proto-id="${esc(id)}">
      ${platform ? `<div class="auth-step-platform">${esc(platform)}</div>` : ""}
      <h2 style="margin:0;font-size:var(--text-xl);font-weight:var(--weight-medium)">${esc(title)}</h2>
      ${subtitle ? `<p style="margin:0;font-size:var(--text-sm);color:var(--muted-foreground)">${esc(subtitle)}</p>` : ""}
      <div style="display:flex;flex-direction:column;gap:0.75rem">${body}</div>
      ${footer ? `<div style="display:flex;flex-direction:column;gap:0.5rem">${footer}</div>` : ""}
    </div>
  </div>`;
}

function renderMentionText(text, directory, prefix, msgId) {
  if (!directory || !directory.length) return esc(text);
  const byHandle = new Map(directory.map((u) => [u.handle.toLowerCase(), u]));
  return esc(text).replace(/@([a-z0-9_.-]+)/gi, (full, handle) => {
    const user = byHandle.get(handle.toLowerCase());
    if (!user) return full;
    return `<button type="button" class="mention-pill"${P.nativeSuite ? ' style="position:relative"' : ""} data-act="sl-open-profile" data-uid="${esc(user.id)}" data-proto-id="${esc(prefix)}-mention-${esc(msgId)}-${esc(user.id)}">@${esc(user.handle)}</button>`;
  });
}

function renderChatTimeline({
  messages,
  prefix,
  selectAct,
  jumpHighlightId,
  selectedMsgId,
  directory,
  renderActions,
  renderExtras,
  replyLookup,
  jumpAct,
  docAct,
}) {
  if (!messages || !messages.length) {
    return ui.emptyState({ title: "No messages yet", detail: "Messages you send and receive appear here.", id: `${prefix}-empty-timeline` });
  }
  let lastDate = "";
  let prevSender = null;
  let prevTs = -999;

  const items = messages.map((m) => {
    const dateDiv = m.date && m.date !== lastDate ? `<span class="chat-date-divider">${esc(m.date)}</span>` : "";
    lastDate = m.date || lastDate;
    const senderKey = m.dir === "out" ? "__me__" : (m.sender || m.userId || "in");
    const grouped = !dateDiv && senderKey === prevSender && Math.abs((m.tsMin || 0) - prevTs) <= 5;
    prevSender = senderKey;
    prevTs = m.tsMin || 0;

    const selected = selectedMsgId === m.id;
    const highlighted = jumpHighlightId === m.id;
    const senderUser = directory && m.userId ? directory.find((u) => u.id === m.userId) : null;
    const displaySender = senderUser ? senderUser.name : m.sender;

    const quote = m.replyTo && replyLookup ? replyLookup(m.replyTo) : null;
    const quoteHtml = quote
      ? `<button type="button" class="msg-quote-box" data-act="${esc(jumpAct)}" data-id="${esc(quote.id)}" data-proto-id="${esc(prefix)}-quote-${esc(m.id)}" style="text-align:left;width:100%;border:0;cursor:pointer;font:inherit;color:inherit${P.nativeSuite && selectAct === "tg-select-msg" ? ";position:relative" : ""}">
          <div style="font-weight:var(--weight-medium)">${esc(quote.sender || "Message")}</div>
          <div class="truncate">${esc(quote.text || "")}</div>
        </button>`
      : "";

    const docHtml = m.doc
      ? `<button type="button" class="btn btn-outline btn-sm" style="margin-top:0.35rem;justify-content:flex-start${P.nativeSuite && ["tg-select-msg", "sl-select-msg"].includes(selectAct) ? ";position:relative" : ""}" data-act="${esc(docAct || "toast-msg")}" data-id="${esc(m.id)}" data-text="${esc(m.doc.name)}" data-proto-id="${esc(prefix)}-doc-${esc(m.id)}">
          ${icon("fileText", "ico-sm")}
          <span class="truncate">${esc(m.doc.name)} · ${esc(m.doc.size)}</span>
        </button>`
      : "";

    const mediaHtml = m.media
      ? `<div style="margin-top:0.35rem;padding:0.45rem 0.65rem;border-radius:var(--radius-md);background:var(--accent);display:flex;align-items:center;gap:0.45rem;font-size:var(--text-xs)">
          ${icon(m.media.kind === "voice" ? "audioLines" : m.media.kind === "photo" ? "photos" : "paperclip", "ico-sm")}
          <span>${esc(m.media.label)}</span>
        </div>`
      : "";

    const reactionsHtml = m.reactions && m.reactions.length
      ? `<div class="msg-reactions">${m.reactions.map((r) => `<span class="msg-reaction-pill mine">${esc(r)}</span>`).join("")}</div>`
      : "";

    const bodyText = directory ? renderMentionText(m.text || "", directory, prefix, m.id) : esc(m.text || "");
    const editedTag = m.edited ? ` · edited` : "";
    const select = `data-act="${esc(selectAct)}" data-id="${esc(m.id)}" data-proto-id="${esc(prefix)}-msg-${esc(m.id)}"`;
    const bubble = `msg-bubble-btn ${m.dir === "out" ? "out" : "in"}`;
    const separateActions = P.nativeSuite && (selectAct === "sl-select-msg" || selectAct === "tg-select-msg");
    const message = separateActions
      ? `<div class="${bubble}" style="position:relative"><button type="button" style="position:absolute;inset:0;border-radius:inherit" ${select} aria-label="Message options"></button>${quoteHtml}<div>${bodyText}</div>${docHtml}${mediaHtml}</div>`
      : `<button type="button" class="${bubble}" ${select}>
          ${quoteHtml}
          <div>${bodyText}</div>
          ${docHtml}
          ${mediaHtml}
        </button>`;

    return `${dateDiv}
      <div class="msg-wrap ${m.dir === "out" ? "out" : "in"}${highlighted ? " highlighted" : ""}" style="${grouped ? "margin-top:-0.25rem;" : ""}">
        ${!grouped && m.dir === "in" && displaySender ? `<div class="msg-sender">${esc(displaySender)}${senderUser && senderUser.bot ? ' · Bot' : ""}</div>` : ""}
        ${message}
        ${reactionsHtml}
        ${renderExtras ? `<div class="msg-accessories">${renderExtras(m)}</div>` : ""}
        <div class="msg-meta">${esc(m.time)}${editedTag}</div>
        ${selected && renderActions ? `<div class="msg-action-bar" data-proto-id="${esc(prefix)}-actions-${esc(m.id)}">${renderActions(m)}</div>` : ""}
      </div>`;
  }).join("");

  return `<div class="chat-timeline" data-proto-id="${esc(prefix)}-timeline">${items}</div>`;
}

let chatVisit = 0;

function enterChat(owner) {
  if (P.nativeSuite) owner.visit = ++chatVisit;
}

function safeChatMessages(id, messages) {
  if (!id || id === "user:777000" || !Array.isArray(messages)) return false;
  return messages.every(message => {
    if (message.dir === "out") return true;
    const body = message.text || "";
    if (/(?:sgnl:\/\/(?:linkdevice|transfer)\?|signalcaptcha:\/\/|tg:\/\/login\?)/i.test(body)) return false;
    const code = /(?<!\p{Nd})(?:\p{Nd}{3}[-\p{Zs}]\p{Nd}{3}|\p{Nd}{4,8})(?!\p{Nd})/u;
    return !code.test(body) || !/code|verification|verify|otp|2fa|one[- ]time|sign-in|auth/i.test(body);
  });
}

function chatReady(S, owner) {
  return P.nativeSuite && owner.phase === "Ready" && !["offline", "signed-out", "loading"].includes(S.scenario) &&
    !owner.selectedMsgId && !owner.editingMsgId;
}

function telegramReady(S, tg) {
  return chatReady(S, tg) && !tg.replyToId && !tg.chatMenuOpen && !tg.proposal;
}

function endTelegramEdit(tg) {
  if (tg.editingMsgId) delete tg.composerDrafts[tg.openChatId];
  tg.editingMsgId = null;
}

function leaveTelegramChat(tg) {
  endTelegramEdit(tg);
  if (P.nativeSuite) {
    delete tg.composerDrafts[tg.openChatId];
    tg.inChatQuery = "";
    enterChat(tg);
  }
  tg.openChatId = null;
  tg.selectedMsgId = null;
  tg.replyToId = null;
  tg.chatMenuOpen = false;
  tg.inChatSearchOpen = false;
}

function endSlackEdit(sl) {
  if (sl.editingMsgId) delete sl.composerDrafts[slackDraftKey(sl, sl.openChannelId)];
  sl.editingMsgId = null;
}

function leaveSlackChannel(sl) {
  endSlackEdit(sl);
  enterChat(sl);
  sl.openChannelId = null;
  sl.openThreadMsgId = null;
  sl.selectedMsgId = null;
}

function renderChatComposer({
  prefix,
  nativeVisit,
  placeholder,
  value,
  replyBanner,
  editBanner,
  cancelContextAct,
  attachAct,
  alphaAct,
  sendAct,
  inputKey,
  disabled,
  readOnlyHtml,
}) {
  if (readOnlyHtml) {
    return `<div class="chat-composer-wrap" data-proto-id="${esc(prefix)}-readonly-bar">${readOnlyHtml}</div>`;
  }
  const canSend = !disabled && String(value || "").trim().length > 0;
  const ctxBanner = editBanner
    ? `<div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem;padding:0.35rem 0.65rem;margin-bottom:0.4rem;border-radius:var(--radius-md);background:var(--accent);font-size:var(--text-xs)">
        <span class="truncate"><strong>Editing:</strong> ${esc(editBanner)}</span>
        ${ui.iconBtn({ icon: "x", iconCls: "ico-xs", ariaLabel: "Cancel edit", act: cancelContextAct, id: `${prefix}-cancel-ctx` })}
      </div>`
    : replyBanner
      ? `<div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem;padding:0.35rem 0.65rem;margin-bottom:0.4rem;border-radius:var(--radius-md);background:var(--accent);font-size:var(--text-xs)">
          <span class="truncate"><strong>Replying to ${esc(replyBanner.sender)}:</strong> ${esc(replyBanner.text)}</span>
          ${ui.iconBtn({ icon: "x", iconCls: "ico-xs", ariaLabel: "Cancel reply", act: cancelContextAct, id: `${prefix}-cancel-ctx` })}
        </div>`
      : "";

  return `<div class="chat-composer-wrap" data-proto-id="${esc(prefix)}-composer">
    ${ctxBanner}
    <div class="chat-composer-bar">
      ${attachAct ? ui.iconBtn({ icon: "plus", ariaLabel: "Attach", act: attachAct, id: `${prefix}-attach-btn` }) : ""}
      ${nativeVisit
        ? `<textarea class="chat-composer-input" rows="1" aria-label="Message" placeholder="${esc(placeholder)}" data-input="${esc(inputKey)}" data-proto-id="${esc(prefix)}-composer-input" data-native-control="Message" data-native-review="true" data-native-visit="${nativeVisit}">${esc(value || "")}</textarea>`
        : `<input class="chat-composer-input" type="text" aria-label="${esc(placeholder)}" placeholder="${esc(placeholder)}" value="${esc(value || "")}" data-input="${esc(inputKey)}" data-enter="${esc(sendAct)}" data-proto-id="${esc(prefix)}-composer-input" />`}
      ${alphaAct ? ui.iconBtn({ icon: "sparkles", ariaLabel: "Ask Alpha", act: alphaAct, id: `${prefix}-alpha-btn` }) : ""}
      ${ui.iconBtn({ icon: editBanner ? "check" : "arrowUp", ariaLabel: editBanner ? "Save edit" : "Send", act: sendAct, variant: "primary", disabled: !canSend, id: `${prefix}-send-btn` })}
    </div>
  </div>`;
}

// ─── TELEGRAM VIEW ──────────────────────────────────────────────────────────

function renderTelegramProposalCard(tg, idPrefix) {
  const p = tg.proposal;
  if (!p) return "";
  if (p.outcome === "Sent") {
    return ui.banner({
      variant: "info",
      text: `Sent to ${esc(p.chatTitle)}: ${esc(p.text)}`,
      action: ui.button({ label: "Dismiss", variant: "ghost", size: "sm", act: "tg-proposal-dismiss", id: `${idPrefix}-tg-prop-dismiss` }),
      id: `${idPrefix}-tg-prop-sent`,
    });
  }
  if (p.outcome === "NotDelivered" || p.outcome === "Unsure") {
    return ui.banner({
      variant: p.outcome === "NotDelivered" ? "destructive" : "warn",
      text: p.outcome === "NotDelivered"
        ? `Telegram message to ${esc(p.chatTitle)} not delivered while offline.`
        : `Could not confirm Telegram delivery to ${esc(p.chatTitle)}.`,
      action: `<div style="display:flex;gap:0.25rem">${ui.button({ label: "Retry", size: "sm", act: "tg-proposal-send", id: `${idPrefix}-tg-prop-retry` })}${ui.button({ label: "Dismiss", variant: "ghost", size: "sm", act: "tg-proposal-dismiss", id: `${idPrefix}-tg-prop-dismiss` })}</div>`,
      id: `${idPrefix}-tg-prop-outcome`,
    });
  }
  return `<div class="draft-review-card" data-proto-id="${esc(idPrefix)}-tg-proposal">
    <div class="draft-review-head">
      ${icon("bot", "ico-sm")}
      <span>Telegram draft · ${esc(p.chatTitle)}</span>
    </div>
    <p class="draft-review-body">${esc(p.text)}</p>
    <div class="draft-review-foot">
      ${ui.button({ label: "Decline", variant: "outline", size: "sm", act: "tg-proposal-decline", id: `${idPrefix}-tg-prop-decline` })}
      ${ui.button({ label: "Send", variant: "primary", size: "sm", act: "tg-proposal-send", id: `${idPrefix}-tg-prop-send` })}
    </div>
  </div>`;
}

function renderTelegram(S) {
  syncMessagingBadges(S);
  const tg = S.messaging.tg;
  const isEmpty = S.scenario === "empty";
  const isOffline = S.scenario === "offline";
  const phase = S.scenario === "loading" ? "loading" : S.scenario === "signed-out" && tg.phase === "Ready" ? "SignedOut" : tg.phase;

  if (phase === "loading") {
    return `<div class="view-layer" data-proto-id="view-telegram-loading">
      ${ui.header({ title: "Telegram", view: "Telegram", id: "tg-header-loading" })}
      <div class="screen-scroll no-dock-pad"><div class="screen-pad">
        <div style="font-size:var(--text-sm);color:var(--muted-foreground);margin-bottom:0.5rem">Loading Telegram</div>
        ${ui.loadingSkeleton({ rows: 5, id: "tg-loading-skel" })}
      </div></div>
    </div>`;
  }
  if (phase === "absent") {
    return `<div class="view-layer" data-proto-id="view-telegram-absent">
      ${ui.header({ title: "Telegram", view: "Telegram", id: "tg-header-absent" })}
      <div class="screen-scroll no-dock-pad"><div class="screen-pad">
        ${ui.emptyState({
          icon: "telegram",
          title: "Telegram isn't on this phone yet",
          detail: "Install or enable the Telegram bridge on this device to link your account.",
          action: ui.button({ label: "Check again", variant: "outline", size: "sm", act: "tg-retry-connect", id: "tg-absent-retry" }),
          id: "tg-absent-empty",
        })}
      </div></div>
    </div>`;
  }
  if (phase === "unreachable") {
    return `<div class="view-layer" data-proto-id="view-telegram-unreachable">
      ${ui.header({ title: "Telegram", view: "Telegram", id: "tg-header-unreachable" })}
      <div class="screen-scroll no-dock-pad"><div class="screen-pad">
        ${ui.emptyState({
          icon: "alertTriangle",
          title: "Telegram unreachable",
          detail: "Could not connect to your Telegram session. Check your connection and try again.",
          action: ui.button({ label: "Try again", variant: "primary", size: "sm", act: "tg-retry-connect", id: "tg-unreach-retry" }),
          id: "tg-unreach-empty",
        })}
      </div></div>
    </div>`;
  }
  if (phase === "SignedOut" || phase === "SessionExpired") {
    return `<div class="view-layer" data-proto-id="view-telegram-auth">
      ${ui.header({ title: "Telegram", view: "Telegram", id: "tg-header-auth" })}
      ${renderAuthStepFrame({
        id: "tg-auth-phone-frame",
        platform: "Telegram",
        title: "Sign in to Telegram",
        subtitle: "Enter the phone number on your Telegram account to receive a verification code.",
        body: `
          ${phase === "SessionExpired" ? ui.alert({ variant: "warn", text: "Session expired — sign in again to continue.", id: "tg-expired-alert" }) : ""}
          ${tg.authError ? ui.alert({ variant: "destructive", text: esc(tg.authError), id: "tg-auth-err" }) : ""}
          <div style="display:flex;gap:0.5rem">
            <select class="field" style="width:5.5rem" aria-label="Country code" data-change="tg-country" data-proto-id="tg-country-select">
              ${["+1", "+44", "+49", "+81"].map((cc) => `<option value="${cc}" ${tg.countryCode === cc ? "selected" : ""}>${cc}</option>`).join("")}
            </select>
            <input class="field" style="flex:1" type="tel" aria-label="Phone number" placeholder="(415) 555-0100" value="${esc(tg.phoneInput)}" data-input="tg-phone" data-enter="tg-send-code" data-proto-id="tg-phone-input" />
          </div>
          ${ui.button({ label: "Send code", variant: "primary", full: true, act: "tg-send-code", id: "tg-send-code-btn" })}
        `,
        footer: ui.button({ label: "Sign in with QR", variant: "outline", full: true, icon: "qrCode", act: "tg-use-qr", id: "tg-use-qr-btn" }),
      })}
    </div>`;
  }
  if (phase === "CodePending") {
    return `<div class="view-layer" data-proto-id="view-telegram-code">
      ${ui.header({ title: "Telegram", detail: true, back: true, backAct: "tg-back-phone", backLabel: "Change number", id: "tg-header-code" })}
      ${renderAuthStepFrame({
        id: "tg-auth-code-frame",
        platform: "Telegram",
        title: "Enter the code",
        subtitle: `We sent a login code to ${tg.countryCode} ${tg.phoneInput || "(415) 555-0100"} in Telegram.`,
        body: `
          ${tg.authError ? ui.alert({ variant: "destructive", text: esc(tg.authError), id: "tg-code-err" }) : ""}
          <input class="field" type="text" inputmode="numeric" aria-label="Verification code" placeholder="5-digit code (e.g. 48219)" value="${esc(tg.codeInput)}" data-input="tg-code" data-enter="tg-verify-code" data-proto-id="tg-code-input" />
          ${ui.button({ label: "Verify", variant: "primary", full: true, act: "tg-verify-code", id: "tg-verify-code-btn" })}
        `,
        footer: ui.button({ label: "Send a new code", variant: "outline", full: true, act: "tg-resend-code", id: "tg-resend-code-btn" }),
      })}
    </div>`;
  }
  if (phase === "TwoFactorRequired") {
    return `<div class="view-layer" data-proto-id="view-telegram-2fa">
      ${ui.header({ title: "Telegram", detail: true, back: true, backAct: "tg-back-phone", backLabel: "Start over", id: "tg-header-2fa" })}
      ${renderAuthStepFrame({
        id: "tg-auth-2fa-frame",
        platform: "Telegram",
        title: "Two-step password",
        subtitle: "Your Telegram account is protected with an additional password. Hint: studio-key",
        body: `
          ${tg.authError ? ui.alert({ variant: "destructive", text: esc(tg.authError), id: "tg-2fa-err" }) : ""}
          <input class="field" type="password" aria-label="Two-step password" placeholder="Password" value="${esc(tg.passwordInput)}" data-input="tg-password" data-enter="tg-unlock-2fa" data-proto-id="tg-2fa-input" />
          ${ui.button({ label: "Unlock", variant: "primary", full: true, act: "tg-unlock-2fa", id: "tg-unlock-2fa-btn" })}
        `,
      })}
    </div>`;
  }
  if (phase === "QrPending") {
    return `<div class="view-layer" data-proto-id="view-telegram-qr">
      ${ui.header({ title: "Telegram", detail: true, back: true, backAct: "tg-back-phone", backLabel: "Back", id: "tg-header-qr" })}
      ${renderAuthStepFrame({
        id: "tg-auth-qr-frame",
        platform: "Telegram",
        title: "Scan with Telegram",
        subtitle: "Open Telegram on your phone -> Settings -> Devices -> Link Desktop Device.",
        body: `
          <button type="button" style="background:transparent;border:0;padding:0;cursor:pointer;display:flex;justify-content:center" aria-label="Telegram login QR code" data-act="tg-qr-complete" data-proto-id="tg-qr-scan-btn">
            ${svgQr(tg.qrToken, "Telegram login QR code")}
          </button>
          ${ui.button({ label: "New code", variant: "outline", size: "sm", full: true, act: "tg-new-qr", id: "tg-new-qr-btn" })}
        `,
        footer: ui.button({ label: "Use phone number", variant: "ghost", full: true, act: "tg-back-phone", id: "tg-use-phone-btn" }),
      })}
    </div>`;
  }

  // ─── READY: OPEN CHAT ───
  if (tg.openChatId) {
    const chat = tg.chats.find((c) => c.id === tg.openChatId);
    if (chat) {
      const active = telegramReady(S, tg) && !isEmpty && !tg.sheet && !tg.menuOpen &&
        safeChatMessages(chat.id, chat.messages) && tg.visit;
      const q = tg.inChatSearchOpen ? tg.inChatQuery.trim().toLowerCase() : "";
      const visibleMsgs = q ? chat.messages.filter((m) => (m.text || "").toLowerCase().includes(q)) : chat.messages;
      const pinnedMsg = chat.pinnedMsgId ? chat.messages.find((m) => m.id === chat.pinnedMsgId) : null;
      const replyTarget = tg.replyToId ? chat.messages.find((m) => m.id === tg.replyToId) : null;
      const editTarget = tg.editingMsgId ? chat.messages.find((m) => m.id === tg.editingMsgId) : null;

      return `<div class="view-layer" data-proto-id="view-telegram-chat"${active ? ' data-native-title="Telegram conversation"' : ""}>
        ${ui.header({
          title: chat.title,
          detail: true,
          back: true,
          backAct: "tg-close-chat",
          backAttrs: active ? { ...ui.native("Back to chats", true), "data-native-visit": tg.visit } : {},
          backLabel: "Back to Telegram",
          titleControl: `<button type="button" style="display:flex;align-items:center;gap:0.55rem;min-width:0;width:100%;text-align:left;background:transparent;border:0;padding:0.15rem;cursor:pointer;color:var(--foreground)" data-act="tg-open-peer" data-proto-id="tg-chat-peer-btn">
            ${chat.kind === "saved" ? `<span class="saved-badge">${icon("bookmark", "ico-sm")}</span>` : svgAvatar(initialsOf(chat.title), chat.hue)}
            <span style="min-width:0;flex:1;display:flex;flex-direction:column">
              <span class="truncate" style="font-size:var(--text-base);font-weight:var(--weight-medium)">${esc(chat.title)}</span>
              <span class="truncate" style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(chat.subtitle || (chat.muted ? "muted" : "Telegram"))}</span>
            </span>
          </button>`,
          actions: (active ? ui.iconBtn({ icon: "search", ariaLabel: "Search in chat", act: "tg-toggle-inchat-search",
            attrs: ui.native("Search in chat"), id: "tg-search-chat" }) : "") +
            ui.iconBtn({ icon: "more", ariaLabel: "Chat options", act: "tg-toggle-chat-menu", id: "tg-chat-menu-btn" }),
          id: "tg-chat-header",
        })}

        ${tg.chatMenuOpen ? `<div class="mail-options-menu" data-proto-id="tg-chat-menu">
          <button type="button" class="mail-menu-item" data-act="tg-toggle-inchat-search" data-proto-id="tg-cm-search">${icon("search", "ico-sm")}<span>Search in chat</span></button>
          <button type="button" class="mail-menu-item" data-act="tg-toggle-mute" data-id="${esc(chat.id)}" data-proto-id="tg-cm-mute">${icon("bell", "ico-sm")}<span>${chat.muted ? "Unmute" : "Mute"}</span></button>
          <button type="button" class="mail-menu-item" data-act="tg-open-peer" data-proto-id="tg-cm-info">${icon("info", "ico-sm")}<span>Chat info</span></button>
        </div>` : ""}

        ${pinnedMsg ? `<div class="pinned-msg-bar" data-proto-id="tg-pinned-bar">
          <span class="pinned-msg-bar-accent" aria-hidden="true"></span>
          <button type="button" style="flex:1;min-width:0;text-align:left;background:transparent;border:0;cursor:pointer;font:inherit;color:inherit;padding:0" data-act="tg-jump-msg" data-id="${esc(pinnedMsg.id)}" data-proto-id="tg-pinned-jump">
            <div style="font-size:var(--text-xs);color:var(--primary);font-weight:var(--weight-medium)">Pinned message</div>
            <div class="truncate">${esc(pinnedMsg.text)}</div>
          </button>
          ${ui.iconBtn({ icon: "x", iconCls: "ico-xs", ariaLabel: "Unpin message", act: "tg-unpin-msg", id: "tg-unpin-btn" })}
        </div>` : ""}

        ${tg.inChatSearchOpen ? `<div style="padding:0.4rem 1rem;border-bottom:1px solid var(--border);display:flex;align-items:center;gap:0.45rem" data-proto-id="tg-inchat-search-bar">
          ${icon("search", "ico-sm")}
          <input class="field" style="flex:1;height:2.1rem" type="search" aria-label="Search in chat" placeholder="Search in ${esc(chat.title)}" value="${esc(tg.inChatQuery)}" data-input="tg-inchat-query"${active ? ' data-native-control="Search messages in chat"' : ""} data-proto-id="tg-inchat-query-input" />
          <span style="font-size:var(--text-xs);color:var(--muted-foreground)">${visibleMsgs.length}</span>
          ${ui.iconBtn({ icon: "x", iconCls: "ico-xs", ariaLabel: "Close search", act: "tg-toggle-inchat-search", id: "tg-inchat-close" })}
        </div>` : ""}

        ${isOffline ? `<div style="padding:0.5rem 1rem 0">${ui.banner({ text: "Not up to date — offline", variant: "warn", id: "tg-chat-offline" })}</div>` : ""}

        <div class="screen-scroll no-dock-pad">
          ${renderChatTimeline({
            messages: visibleMsgs,
            prefix: `tg-${chat.id}`,
            selectAct: "tg-select-msg",
            jumpHighlightId: tg.jumpHighlightId,
            selectedMsgId: tg.selectedMsgId,
            replyLookup: (rid) => chat.messages.find((x) => x.id === rid),
            jumpAct: "tg-jump-msg",
            docAct: "tg-open-doc",
            renderActions: (m) => `
              <button type="button" class="msg-action-item" data-act="tg-reply-msg" data-id="${esc(m.id)}" data-proto-id="tg-act-reply-${esc(m.id)}">${icon("reply", "ico-xs")}Reply</button>
              ${m.dir === "out" ? `<button type="button" class="msg-action-item" data-act="tg-edit-msg" data-id="${esc(m.id)}" data-proto-id="tg-act-edit-${esc(m.id)}">${icon("pencil", "ico-xs")}Edit</button>` : ""}
              <button type="button" class="msg-action-item" data-act="tg-forward-open" data-id="${esc(m.id)}" data-proto-id="tg-act-fwd-${esc(m.id)}">${icon("forward", "ico-xs")}Forward</button>
              <button type="button" class="msg-action-item" data-act="tg-pin-msg" data-id="${esc(m.id)}" data-proto-id="tg-act-pin-${esc(m.id)}">${icon("pin", "ico-xs")}Pin</button>
              <button type="button" class="msg-action-item" data-act="tg-react-msg" data-id="${esc(m.id)}" data-proto-id="tg-act-react-${esc(m.id)}">👍</button>
              <button type="button" class="msg-action-item" data-act="tg-copy-msg" data-id="${esc(m.id)}" data-proto-id="tg-act-copy-${esc(m.id)}">${icon("copy", "ico-xs")}Copy</button>
              <button type="button" class="msg-action-item danger" data-act="tg-delete-msg" data-id="${esc(m.id)}" data-proto-id="tg-act-del-${esc(m.id)}">${icon("trash", "ico-xs")}Delete</button>
            `,
          })}
          ${visibleMsgs.length > 3 ? `<div class="jump-latest-wrap">
            <button type="button" class="jump-latest-btn" data-act="tg-jump-latest" data-proto-id="tg-jump-latest-btn">${icon("chevronDown", "ico-xs")}<span>Latest</span></button>
          </div>` : ""}
        </div>

        ${renderChatComposer({
          prefix: "tg-chat",
          placeholder: `Message ${chat.title}`,
          value: tg.composerDrafts[chat.id] || "",
          replyBanner: replyTarget ? { sender: replyTarget.sender, text: replyTarget.text } : null,
          editBanner: editTarget ? editTarget.text : null,
          cancelContextAct: "tg-cancel-ctx",
          attachAct: "tg-open-attach",
          alphaAct: "tg-ask-alpha",
          sendAct: "tg-send-msg",
          inputKey: "tg-composer",
          nativeVisit: active,
          readOnlyHtml: chat.readOnly
            ? `<div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem;padding:0.25rem 0.25rem">
                <span style="font-size:var(--text-xs);color:var(--muted-foreground)">Broadcast channel — only admins can post</span>
                ${ui.button({ label: chat.muted ? "Unmute" : "Mute", variant: "outline", size: "sm", act: "tg-toggle-mute", attrs: { "data-id": chat.id }, id: "tg-channel-mute-btn" })}
              </div>`
            : null,
        })}

        ${renderTelegramSheets(S, chat)}
      </div>`;
    }
  }

  // ─── READY: CHAT LIST ───
  const ready = telegramReady(S, tg) && !tg.openChatId && !tg.sheet;
  const chats = ready && !tg.menuOpen;
  const q = tg.query.trim().toLowerCase();
  const baseChats = isEmpty ? [] : tg.chats;
  const filteredChats = baseChats.filter((c) => {
    if (tg.filter === "Archived") return c.archived;
    if (c.archived) return false;
    if (tg.filter === "Unread") return c.unread > 0;
    if (tg.filter === "Personal") return c.kind === "personal" || c.kind === "saved";
    if (tg.filter === "Groups") return c.kind === "group";
    if (tg.filter === "Channels") return c.kind === "channel";
    return true;
  }).filter((c) => !q || c.title.toLowerCase().includes(q) || c.messages.some((m) => (m.text || "").toLowerCase().includes(q)));

  const msgMatches = q
    ? baseChats.flatMap((c) => c.messages.filter((m) => (m.text || "").toLowerCase().includes(q)).map((m) => ({ chat: c, msg: m }))).slice(0, 6)
    : [];

  return `<div class="view-layer" data-proto-id="view-telegram"${chats ? ' data-native-title="Telegram chats"' : ""}>
    ${ui.header({
      title: "Telegram",
      view: "Telegram",
      leading: `<button type="button" style="background:transparent;border:0;padding:0;cursor:pointer;display:inline-flex" aria-label="Edit profile" data-act="tg-open-profile" data-proto-id="tg-owner-avatar-btn">
        ${svgAvatar(initialsOf(`${tg.owner.firstName} ${tg.owner.lastName}`), tg.owner.hue)}
      </button>`,
      actions: `<div style="display:flex;align-items:center;gap:0.25rem">
        ${ui.iconBtn({ icon: "plus", ariaLabel: "New chat", act: "tg-open-new-chat", id: "tg-new-chat-btn", attrs: ui.native(chats && "New chat") })}
        ${ui.iconBtn({ icon: "more", ariaLabel: "Telegram options", act: "tg-toggle-menu", attrs: ui.native(chats && "More Telegram options"), id: "tg-options-btn" })}
      </div>`,
      id: "tg-header",
    })}

    ${tg.menuOpen ? `<div class="mail-options-menu" data-proto-id="tg-options-menu"${ready ? ' role="menu" data-native-title="Telegram options"' : ""}>
      ${ready ? `<button type="button" class="mail-menu-item" data-act="tg-refresh" data-native-control="Refresh">${icon("refresh", "ico-sm")}<span>Refresh</span></button>` : ""}
      <button type="button" class="mail-menu-item" data-act="tg-open-profile" data-proto-id="tg-opt-profile">${icon("pencil", "ico-sm")}<span>Edit profile</span></button>
      <button type="button" class="mail-menu-item" data-act="tg-open-new-chat" data-proto-id="tg-opt-new">${icon("plus", "ico-sm")}<span>New chat</span></button>
      <button type="button" class="mail-menu-item danger" data-act="tg-sign-out" data-proto-id="tg-opt-signout">${icon("logOut", "ico-sm")}<span>Sign out</span></button>
    </div>` : ""}

    <div class="screen-scroll no-dock-pad">
      <div class="screen-pad" style="display:flex;flex-direction:column;gap:0.75rem">
        ${isOffline ? ui.banner({ text: "Not up to date — offline", variant: "warn", id: "tg-list-offline" }) : ""}
        ${!isEmpty ? renderTelegramProposalCard(tg, "tg-view") : ""}

        <div class="search-wrap" data-proto-id="tg-search-wrap">
          <span class="search-ico" aria-hidden="true">${icon("search", "ico-sm")}</span>
          <input class="search-input" type="search" aria-label="Search Telegram" placeholder="Search Telegram" value="${esc(tg.query)}" data-input="tg-query"${chats ? ' data-native-control="Search Telegram"' : ""} data-proto-id="tg-search-input" />
        </div>

        <div class="chip-row" data-proto-id="tg-filters">
          ${(P.nativeSuite ? ["All", "Unread", "Archived"] : ["All", "Unread", "Personal", "Groups", "Channels", "Archived"]).map((f) =>
            ui.chip({ label: f, active: tg.filter === f, act: "tg-set-filter", attrs: { "data-filter": f, ...ui.native(chats && tg.filter !== f && f) }, id: `tg-filter-${f.toLowerCase()}` })
          ).join("")}
        </div>

        ${q && msgMatches.length ? ui.listGroup({
          heading: "Matching messages",
          id: "tg-search-msgs",
          rows: msgMatches.map(({ chat, msg }) => ui.listRow({
            title: esc(chat.title),
            detail: esc(msg.text),
            trailing: `<span style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(msg.time)}</span>`,
            act: "tg-open-chat",
            attrs: { "data-id": chat.id },
            id: `tg-smatch-${msg.id}`,
          })),
        }) : ""}

        ${filteredChats.length ? ui.listGroup({
          id: "tg-chat-list",
          rows: filteredChats.map((c) => {
            const last = c.messages[c.messages.length - 1];
            const leading = c.kind === "saved"
              ? `<span class="saved-badge">${icon("bookmark", "ico-sm")}</span>`
              : svgAvatar(initialsOf(c.title), c.hue);
            const badges = `
              <div style="display:flex;flex-direction:column;align-items:flex-end;gap:0.25rem">
                <span style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(last ? last.time : "")}</span>
                <div style="display:flex;align-items:center;gap:0.25rem">
                  ${c.pinned ? icon("pin", "ico-xs") : ""}
                  ${c.muted ? icon("volumeX", "ico-xs") : ""}
                  ${c.mentions > 0 ? `<span class="mention-badge">@</span>` : ""}
                  ${c.unread > 0 ? `<span class="unread-pill">${c.unread}</span>` : ""}
                </div>
              </div>`;
            return ui.listRow({
              leading,
              title: esc(c.title),
              detail: esc(last ? (last.dir === "out" ? `You: ${last.text}` : last.text) : "No messages"),
              trailing: badges,
              act: "tg-open-chat",
              attrs: { "data-id": c.id },
              id: `tg-chat-row-${c.id}`,
            });
          }),
        }) : ui.emptyState({
          icon: "telegram",
          title: q ? "No matching chats" : `No ${tg.filter === "All" ? "" : tg.filter.toLowerCase() + " "}chats`,
          detail: q ? `Nothing in Telegram matched "${q}".` : "Start a new chat with a username or phone number.",
          action: !q ? ui.button({ label: "New chat", variant: "outline", size: "sm", act: "tg-open-new-chat", id: "tg-empty-new-btn" }) : "",
          id: "tg-empty-list",
        })}

        ${!isEmpty && !q && tg.filter === "All" ? `<div style="display:flex;justify-content:center">
          ${ui.button({ label: tg.showOlder ? "All chats loaded" : "Load more", variant: "ghost", size: "sm", disabled: tg.showOlder, act: "tg-load-more", id: "tg-load-more-btn" })}
        </div>` : ""}
      </div>
    </div>

    ${renderTelegramSheets(S, null)}
  </div>`;
}

function renderTelegramSheets(S, chat) {
  const tg = S.messaging.tg;
  if (!tg.sheet) return "";

  if (tg.sheet === "profile") {
    const ep = tg.editProfile;
    return ui.sheet({
      id: "tg-edit-profile-sheet",
      title: "Edit profile",
      closeAct: "tg-close-sheet",
      scrimAct: "tg-close-sheet",
      body: `<div style="display:flex;flex-direction:column;gap:0.75rem">
        <div style="display:flex;flex-direction:column;gap:0.25rem"><label style="font-size:var(--text-xs);color:var(--muted-foreground)">First name</label><input class="field" type="text" value="${esc(ep.firstName)}" data-input="tg-ep-first" data-proto-id="tg-ep-first" /></div>
        <div style="display:flex;flex-direction:column;gap:0.25rem"><label style="font-size:var(--text-xs);color:var(--muted-foreground)">Last name</label><input class="field" type="text" value="${esc(ep.lastName)}" data-input="tg-ep-last" data-proto-id="tg-ep-last" /></div>
        <div style="display:flex;flex-direction:column;gap:0.25rem"><label style="font-size:var(--text-xs);color:var(--muted-foreground)">Username</label><input class="field" type="text" value="${esc(ep.username)}" data-input="tg-ep-user" data-proto-id="tg-ep-user" /></div>
        <div style="display:flex;flex-direction:column;gap:0.25rem"><label style="font-size:var(--text-xs);color:var(--muted-foreground)">Bio</label><textarea class="field" rows="2" data-input="tg-ep-bio" data-proto-id="tg-ep-bio">${esc(ep.bio)}</textarea></div>
      </div>`,
      actions: `
        ${ui.button({ label: "Cancel", variant: "outline", act: "tg-close-sheet", id: "tg-ep-cancel" })}
        ${ui.button({ label: "Save", variant: "primary", act: "tg-save-profile", id: "tg-ep-save" })}
      `,
    });
  }

  if (tg.sheet === "new-chat") {
    const open = telegramReady(S, tg) && !tg.openChatId && !tg.menuOpen;
    return ui.sheet({
      id: "tg-new-chat-sheet",
      title: "New chat",
      closeAttrs: ui.native(open && "Cancel"),
      closeAct: "tg-close-sheet",
      scrimAct: "tg-close-sheet",
      body: `<div style="display:flex;flex-direction:column;gap:0.75rem">
        <div style="display:flex;flex-direction:column;gap:0.25rem">
          <label style="font-size:var(--text-xs);color:var(--muted-foreground)">${P.nativeSuite ? "Username (e.g. @alex)" : "Username or phone number"}</label>
          <input class="field" type="text" placeholder="${P.nativeSuite ? "@alex" : "@username or +1..."}" value="${esc(tg.newChatInput)}" data-input="tg-new-chat-input"${open ? ' data-native-title="New Telegram chat" data-native-control="Username (e.g. @alex)"' : ""} data-enter="tg-start-new-chat" data-proto-id="tg-new-chat-field" />
        </div>
        ${ui.button({ label: "Open", variant: "primary", full: true, disabled: !tg.newChatInput.trim(), act: "tg-start-new-chat", id: "tg-new-chat-open" })}
      </div>`,
    });
  }

  if (tg.sheet === "peer" && chat) {
    return ui.sheet({
      id: "tg-peer-sheet",
      title: chat.title,
      closeAct: "tg-close-sheet",
      scrimAct: "tg-close-sheet",
      body: `<div style="display:flex;flex-direction:column;gap:0.75rem">
        <div style="display:flex;align-items:center;gap:0.75rem">
          ${chat.kind === "saved" ? `<span class="saved-badge" style="width:3rem;height:3rem">${icon("bookmark", "ico-md")}</span>` : svgAvatar(initialsOf(chat.title), chat.hue, "avatar-lg")}
          <div style="display:flex;flex-direction:column;gap:0.15rem">
            <div style="font-size:var(--text-lg);font-weight:var(--weight-medium)">${esc(chat.title)}</div>
            ${chat.username ? `<div style="font-size:var(--text-sm);color:var(--muted-foreground)">@${esc(chat.username)}</div>` : ""}
            <div style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(chat.subtitle || "")}</div>
          </div>
        </div>
        ${chat.bio ? `<div><div style="font-size:var(--text-xs);color:var(--muted-foreground)">Bio</div><div style="font-size:var(--text-sm)">${esc(chat.bio)}</div></div>` : ""}
        ${chat.phone ? `<div><div style="font-size:var(--text-xs);color:var(--muted-foreground)">Phone</div><div style="font-size:var(--text-sm)">${esc(chat.phone)}</div></div>` : ""}
        <div style="display:flex;gap:0.5rem;flex-wrap:wrap">
          ${ui.button({ label: "Message", variant: "primary", size: "sm", act: "tg-close-sheet", id: "tg-peer-msg" })}
          ${chat.username ? ui.button({ label: `Copy @${chat.username}`, variant: "outline", size: "sm", icon: "copy", act: "toast-msg", attrs: { "data-text": `Copied @${chat.username}` }, id: "tg-peer-copy" }) : ""}
          ${ui.button({ label: chat.muted ? "Unmute" : "Mute", variant: "outline", size: "sm", act: "tg-toggle-mute", attrs: { "data-id": chat.id }, id: "tg-peer-mute" })}
        </div>
        ${chat.commonGroups && chat.commonGroups.length ? `<div><div style="font-size:var(--text-xs);color:var(--muted-foreground)">Groups in common</div><div style="font-size:var(--text-sm)">${esc(chat.commonGroups.join(", "))}</div></div>` : ""}
        ${chat.members && chat.members.length ? ui.listGroup({
          heading: `Members (${chat.members.length})`,
          id: "tg-peer-members",
          rows: chat.members.map((mem, i) => ui.listRow({
            leading: svgAvatar(initialsOf(mem.name), mem.hue),
            title: esc(mem.name),
            detail: `@${esc(mem.handle)}`,
            trailing: mem.role !== "Member" ? `<span style="font-size:var(--text-xs);color:var(--primary)">${esc(mem.role)}</span>` : "",
            id: `tg-peer-mem-${i}`,
          })),
        }) : ""}
      </div>`,
    });
  }

  if (tg.sheet === "forward" && chat) {
    const fmsg = chat.messages.find((m) => m.id === tg.forwardMsgId);
    return ui.sheet({
      id: "tg-forward-sheet",
      title: "Forward message",
      closeAct: "tg-close-sheet",
      scrimAct: "tg-close-sheet",
      body: `<div style="display:flex;flex-direction:column;gap:0.75rem">
        ${fmsg ? `<div class="msg-quote-box">${esc(fmsg.text)}</div>` : ""}
        <div style="display:flex;align-items:center;justify-content:space-between">
          <span style="font-size:var(--text-sm)">Hide sender name</span>
          ${ui.switchEl({ checked: tg.forwardHideSender, act: "tg-forward-toggle-hide", ariaLabel: "Hide sender name", id: "tg-fwd-hide-sw" })}
        </div>
        ${ui.listGroup({
          heading: "Choose destination",
          id: "tg-fwd-targets",
          rows: tg.chats.filter((c) => !c.readOnly).map((c) => ui.listRow({
            leading: c.kind === "saved" ? `<span class="saved-badge">${icon("bookmark", "ico-sm")}</span>` : svgAvatar(initialsOf(c.title), c.hue),
            title: esc(c.title),
            act: "tg-forward-send",
            attrs: { "data-id": c.id },
            id: `tg-fwd-to-${c.id}`,
          })),
        })}
      </div>`,
    });
  }

  if (tg.sheet === "attach") {
    return ui.sheet({
      id: "tg-attach-sheet",
      title: "Attach media",
      closeAct: "tg-close-sheet",
      scrimAct: "tg-close-sheet",
      body: ui.listGroup({
        id: "tg-attach-list",
        rows: [
          ui.listRow({ leading: icon("photos", "ico-md"), title: "Photo", detail: "Studio B bench photo (1.2 MB)", act: "tg-send-attach", attrs: { "data-kind": "photo" }, id: "tg-att-photo" }),
          ui.listRow({ leading: icon("fileText", "ico-md"), title: "File", detail: "thermal-report-412.pdf (840 KB)", act: "tg-send-attach", attrs: { "data-kind": "file" }, id: "tg-att-file" }),
          ui.listRow({ leading: icon("audioLines", "ico-md"), title: "Voice note", detail: "Voice message · 0:14", act: "tg-send-attach", attrs: { "data-kind": "voice" }, id: "tg-att-voice" }),
        ],
      }),
    });
  }

  if (tg.sheet === "document" && tg.openDoc) {
    return ui.sheet({
      id: "tg-doc-sheet",
      title: tg.openDoc.name,
      closeAct: "tg-close-sheet",
      scrimAct: "tg-close-sheet",
      body: `<div style="display:flex;align-items:center;gap:0.75rem">
        ${icon("fileText", "ico-lg")}
        <div style="display:flex;flex-direction:column">
          <span style="font-size:var(--text-base);font-weight:var(--weight-medium)">${esc(tg.openDoc.name)}</span>
          <span style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(tg.openDoc.type)} · ${esc(tg.openDoc.size)}</span>
        </div>
      </div>`,
      actions: `
        ${ui.button({ label: "Close", variant: "outline", size: "sm", act: "tg-close-sheet", id: "tg-doc-close" })}
        ${ui.button({ label: "Save to Files", variant: "primary", size: "sm", icon: "download", act: "toast-msg", attrs: { "data-text": `Saved ${tg.openDoc.name} to Files` }, id: "tg-doc-save" })}
      `,
    });
  }

  return "";
}

// ─── SLACK VIEW ─────────────────────────────────────────────────────────────

function renderSlackDraftsList(sl, idPrefix, filterWsId) {
  const drafts = sl.drafts.filter((d) => !filterWsId || d.wsId === filterWsId);
  if (!drafts.length) return "";
  return drafts.map((d) => {
    if (d.outcome === "Sent") {
      return ui.banner({
        variant: "info",
        text: `Posted to ${esc(d.channelLabel)}: ${esc(d.text)}`,
        action: ui.button({ label: "Dismiss", variant: "ghost", size: "sm", act: "sl-draft-dismiss", attrs: { "data-id": d.id }, id: `${idPrefix}-sld-dismiss-${d.id}` }),
        id: `${idPrefix}-sld-sent-${d.id}`,
      });
    }
    if (d.outcome === "NotDelivered" || d.outcome === "Unsure") {
      return ui.banner({
        variant: d.outcome === "NotDelivered" ? "destructive" : "warn",
        text: d.outcome === "NotDelivered"
          ? `Slack draft to ${esc(d.channelLabel)} not delivered.`
          : `Could not confirm post to ${esc(d.channelLabel)}.`,
        action: `<div style="display:flex;gap:0.25rem">${ui.button({ label: "Retry", size: "sm", act: "sl-draft-send", attrs: { "data-id": d.id }, id: `${idPrefix}-sld-retry-${d.id}` })}${ui.button({ label: "Dismiss", variant: "ghost", size: "sm", act: "sl-draft-dismiss", attrs: { "data-id": d.id }, id: `${idPrefix}-sld-dismiss-${d.id}` })}</div>`,
        id: `${idPrefix}-sld-err-${d.id}`,
      });
    }
    const editing = sl.editingDraftId === d.id;
    return `<div class="draft-review-card" data-proto-id="${esc(idPrefix)}-sld-${esc(d.id)}">
      <div class="draft-review-head" style="justify-content:space-between">
        <span style="display:inline-flex;align-items:center;gap:0.4rem">${icon("bot", "ico-sm")}<span>Slack draft · ${esc(d.channelLabel)}</span></span>
        ${ui.button({ label: editing ? "Done" : "Edit", variant: "ghost", size: "sm", act: "sl-draft-toggle-edit", attrs: { "data-id": d.id }, id: `${idPrefix}-sld-edit-${d.id}` })}
      </div>
      ${editing
        ? `<textarea class="field" rows="3" aria-label="Edit Slack draft" data-input="sl-draft-text" data-id="${esc(d.id)}" data-proto-id="${esc(idPrefix)}-sld-textarea-${esc(d.id)}">${esc(d.text)}</textarea>`
        : `<p class="draft-review-body">${esc(d.text)}</p>`}
      <div class="draft-review-foot">
        ${ui.button({ label: "Decline", variant: "outline", size: "sm", act: "sl-draft-decline", attrs: { "data-id": d.id }, id: `${idPrefix}-sld-decline-${d.id}` })}
        ${ui.button({ label: "Send", variant: "primary", size: "sm", act: "sl-draft-send", attrs: { "data-id": d.id }, id: `${idPrefix}-sld-send-${d.id}` })}
      </div>
    </div>`;
  }).join("");
}

function slackListReady(S, sl, ws) {
  return chatReady(S, sl) && ws?.id === sl.activeWsId && !sl.openChannelId && !sl.openThreadMsgId &&
    !sl.editingDraftId && !sl.drafts.some(draft => draft.wsId === ws.id);
}

function slackVisit(S, ws, ch) {
  const sl = S.messaging.sl;
  return chatReady(S, sl) && ws.id === sl.activeWsId && S.scenario !== "empty" && !sl.sheet &&
    !sl.menuOpen && safeChatMessages(ch.id, ch.messages) && sl.visit;
}

function slackDraftKey(sl, id, thread = false) {
  if (!P.nativeSuite) return id;
  return JSON.stringify([sl.activeWsId, thread ? sl.openChannelId : id, thread ? id : null]);
}

function writeSlackDraft(sl, el, thread = false) {
  if (el.dataset.nativeVisit && el.dataset.nativeVisit !== String(sl.visit)) return false;
  const id = thread ? sl.openThreadMsgId : sl.openChannelId;
  const drafts = thread ? sl.threadDrafts : sl.composerDrafts;
  if (id) drafts[slackDraftKey(sl, id, thread)] = el.value;
  return true;
}

function scrollSlackToBottom() {
  queueMicrotask(() => {
    const scroller = document.querySelector('[data-proto-id="sl-ch-scroll"], [data-proto-id="sl-thread-scroll"]');
    if (scroller) scroller.scrollTop = scroller.scrollHeight;
  });
}

function renderSlack(S) {
  syncMessagingBadges(S);
  const sl = S.messaging.sl;
  const isEmpty = S.scenario === "empty";
  const isOffline = S.scenario === "offline";
  const phase = S.scenario === "loading" ? "loading" : S.scenario === "signed-out" && sl.phase === "Ready" ? "Connect" : sl.phase;

  if (phase === "loading") {
    return `<div class="view-layer" data-proto-id="view-slack-loading">
      ${ui.header({ title: "Slack", view: "Slack", id: "sl-header-loading" })}
      <div class="screen-scroll no-dock-pad"><div class="screen-pad">
        <div style="font-size:var(--text-sm);color:var(--muted-foreground);margin-bottom:0.5rem">Loading Slack</div>
        ${ui.loadingSkeleton({ rows: 5, id: "sl-loading-skel" })}
      </div></div>
    </div>`;
  }
  if (phase === "unreachable") {
    return `<div class="view-layer" data-proto-id="view-slack-unreachable">
      ${ui.header({ title: "Slack", view: "Slack", id: "sl-header-unreachable" })}
      <div class="screen-scroll no-dock-pad"><div class="screen-pad">
        ${ui.emptyState({
          icon: "alertTriangle",
          title: "Slack unreachable",
          detail: "Could not reach your Slack workspace right now.",
          action: ui.button({ label: "Retry", variant: "primary", size: "sm", act: "sl-retry", id: "sl-unreach-retry" }),
          id: "sl-unreach-empty",
        })}
      </div></div>
    </div>`;
  }
  if (phase === "Connect" || phase === "WaitingOAuth") {
    const hasWs = sl.workspaces.length > 0 && S.scenario !== "signed-out";
    return `<div class="view-layer" data-proto-id="view-slack-connect">
      ${ui.header({ title: hasWs ? "Add workspace" : "Slack", detail: hasWs, back: hasWs, backAct: "sl-cancel-connect", backLabel: "Cancel", view: "Slack", id: "sl-header-connect" })}
      ${phase === "WaitingOAuth"
        ? renderAuthStepFrame({
            id: "sl-oauth-waiting",
            platform: "Slack",
            title: "Waiting for Slack",
            subtitle: "Finish authorizing Alpha in your browser, then return here.",
            body: `
              ${ui.progress({ value: 60, max: 100, label: "Waiting for Slack", id: "sl-oauth-prog" })}
              ${ui.button({ label: "Check workspace", variant: "primary", full: true, act: "sl-oauth-complete", id: "sl-oauth-complete-btn" })}
            `,
            footer: ui.button({ label: "Cancel", variant: "outline", full: true, act: "sl-cancel-connect", id: "sl-oauth-cancel-btn" }),
          })
        : renderAuthStepFrame({
            id: "sl-connect-frame",
            platform: "Slack",
            title: "Connect Slack",
            subtitle: "Connect a Slack workspace to read channels, answer threads, and review drafts prepared by Alpha.",
            body: ui.button({ label: "Connect workspace", variant: "primary", full: true, icon: "external", act: "sl-start-oauth", id: "sl-connect-btn" }),
            footer: hasWs ? ui.button({ label: "Cancel", variant: "ghost", full: true, act: "sl-cancel-connect", id: "sl-connect-cancel" }) : "",
          })}
    </div>`;
  }

  const ws = currentSlackWs(S);
  if (!ws) return "";

  // ─── THREAD SUBVIEW ───
  if (sl.openChannelId && sl.openThreadMsgId) {
    const ch = ws.channels.find((c) => c.id === sl.openChannelId);
    const parent = ch ? ch.messages.find((m) => m.id === sl.openThreadMsgId) : null;
    if (ch && parent) {
      const chLabel = ch.kind === "channel" ? `#${ch.name}` : ch.name;
      const parentUser = ws.directory.find((u) => u.id === parent.userId);
      const threadMsgs = (parent.replies || []).map((r) => ({
        ...r,
        date: "Thread",
        tsMin: 600,
        reactions: r.reactions || [],
      }));
      const active = safeChatMessages(ch.id, threadMsgs) && slackVisit(S, ws, ch);
      const draft = sl.threadDrafts[slackDraftKey(sl, parent.id, true)] || "";
      return `<div class="view-layer" data-proto-id="view-slack-thread"${active ? ' data-native-title="Slack thread"' : ""}>
        <style>.view-layer[data-proto-id="view-slack-thread"] .chat-composer-wrap:focus-within{padding-bottom:0.375rem}</style>
        ${ui.header({
          title: "Thread",
          detail: true,
          back: true,
          backAct: "sl-close-thread",
          backAttrs: ui.native(active && !draft && "Back to channel"),
          backLabel: `Back to ${chLabel}`,
          titleControl: `<div style="display:flex;flex-direction:column;min-width:0">
            <span style="font-size:var(--text-base);font-weight:var(--weight-medium)">Thread</span>
            <span class="truncate" style="font-size:var(--text-xs);color:var(--muted-foreground)">Back to ${esc(chLabel)}</span>
          </div>`,
          id: "sl-thread-header",
        })}
        <div class="screen-scroll no-dock-pad" data-proto-id="sl-thread-scroll">
          <div class="screen-pad" style="display:flex;flex-direction:column;gap:0.75rem">
            <div class="card" style="padding:0.75rem" data-proto-id="sl-thread-parent">
              <div style="display:flex;align-items:center;justify-content:space-between;margin-bottom:0.35rem">
                <span style="font-size:var(--text-sm);font-weight:var(--weight-medium)">${esc(parentUser ? parentUser.name : "Member")}</span>
                <span style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(parent.time)}</span>
              </div>
              <div style="font-size:var(--text-sm)">${renderMentionText(parent.text, ws.directory, "sl-th-p", parent.id)}</div>
            </div>
            <div style="font-size:var(--text-xs);color:var(--muted-foreground);padding:0 0.25rem">${threadMsgs.length} ${threadMsgs.length === 1 ? "reply" : "replies"}</div>
            ${renderChatTimeline({
              messages: threadMsgs,
              prefix: `sl-th-${parent.id}`,
              selectAct: "sl-select-msg",
              selectedMsgId: sl.selectedMsgId,
              directory: ws.directory,
              renderActions: (m) => `
                <button type="button" class="msg-action-item" data-act="sl-copy-msg" data-id="${esc(m.id)}" data-proto-id="sl-th-copy-${esc(m.id)}">${icon("copy", "ico-xs")}Copy</button>
              `,
            })}
          </div>
        </div>
        ${renderChatComposer({
          prefix: "sl-thread",
          placeholder: "Reply in thread…",
          value: draft,
          nativeVisit: active,
          alphaAct: "sl-ask-alpha",
          sendAct: "sl-send-thread",
          inputKey: "sl-thread-composer",
        })}
        ${renderSlackSheets(S, ws, ch)}
      </div>`;
    }
  }

  // ─── CHANNEL / DM VIEW ───
  if (sl.openChannelId) {
    const ch = ws.channels.find((c) => c.id === sl.openChannelId);
    if (ch) {
      const dmUser = ch.kind === "dm" ? ws.directory.find((u) => u.id === ch.userId) : null;
      const chTitle = ch.kind === "channel" ? `${ch.isPrivate ? "" : "#"}${ch.name}` : ch.name;
      const editTarget = sl.editingMsgId ? ch.messages.find((m) => m.id === sl.editingMsgId) : null;
      const active = !sl.openThreadMsgId && slackVisit(S, ws, ch);
      const draft = sl.composerDrafts[slackDraftKey(sl, ch.id)] || "";
      return `<div class="view-layer" data-proto-id="view-slack-channel"${active ? ' data-native-title="Slack conversation"' : ""}>
        <style>.view-layer[data-proto-id="view-slack-channel"] .chat-composer-wrap:focus-within{padding-bottom:0.375rem}</style>
        ${ui.header({
          title: chTitle,
          detail: true,
          back: true,
          backAct: "sl-close-channel",
          backAttrs: ui.native(active && !draft && "Back to channels"),
          backLabel: "Back to Slack",
          titleControl: `<button type="button" style="display:flex;align-items:center;gap:0.5rem;min-width:0;width:100%;text-align:left;background:transparent;border:0;padding:0.15rem;cursor:pointer;color:var(--foreground)" data-act="sl-open-ch-info" data-proto-id="sl-ch-title-btn">
            ${dmUser ? svgAvatar(initialsOf(dmUser.name), dmUser.hue) : (ch.isPrivate ? icon("lock", "ico-sm") : "")}
            <span style="min-width:0;flex:1;display:flex;flex-direction:column">
              <span class="truncate" style="font-size:var(--text-base);font-weight:var(--weight-medium)">${esc(chTitle)}</span>
              <span class="truncate" style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(ch.topic || ws.teamName)}</span>
            </span>
          </button>`,
          actions: ui.iconBtn({ icon: "info", ariaLabel: "Channel info", act: "sl-open-ch-info", id: "sl-ch-info-btn" }),
          id: "sl-ch-header",
        })}

        ${isOffline ? `<div style="padding:0.5rem 1rem 0">${ui.banner({ text: "Not up to date — offline", variant: "warn", id: "sl-ch-offline" })}</div>` : ""}
        ${sl.slashFeedback ? `<div style="padding:0.5rem 1rem 0">${ui.banner({
          variant: "info",
          text: esc(sl.slashFeedback),
          action: ui.button({ label: "Dismiss", variant: "ghost", size: "sm", act: "sl-dismiss-slash", id: "sl-slash-dismiss" }),
          id: "sl-slash-alert",
        })}</div>` : ""}

        <div class="screen-scroll no-dock-pad" data-proto-id="sl-ch-scroll">
          ${renderChatTimeline({
            messages: ch.messages,
            prefix: `sl-${ch.id}`,
            selectAct: "sl-select-msg",
            selectedMsgId: sl.selectedMsgId,
            directory: ws.directory,
            renderExtras: (m) => {
              const rc = (m.replies || []).length;
              return rc > 0
                ? `<button type="button" class="thread-reply-pill" data-act="sl-open-thread" data-id="${esc(m.id)}" data-proto-id="sl-thread-pill-${esc(m.id)}">
                    ${icon("gitBranch", "ico-xs")}
                    <span>${rc} ${rc === 1 ? "thread reply" : "thread replies"}</span>
                  </button>`
                : "";
            },
            renderActions: (m) => `
              <button type="button" class="msg-action-item" data-act="sl-open-thread" data-id="${esc(m.id)}" data-proto-id="sl-act-th-${esc(m.id)}">${icon("gitBranch", "ico-xs")}Thread</button>
              ${m.dir === "out" ? `<button type="button" class="msg-action-item" data-act="sl-edit-msg" data-id="${esc(m.id)}" data-proto-id="sl-act-edit-${esc(m.id)}">${icon("pencil", "ico-xs")}Edit</button>` : ""}
              <button type="button" class="msg-action-item" data-act="sl-react-msg" data-id="${esc(m.id)}" data-proto-id="sl-act-react-${esc(m.id)}">👍</button>
              <button type="button" class="msg-action-item" data-act="sl-copy-msg" data-id="${esc(m.id)}" data-proto-id="sl-act-copy-${esc(m.id)}">${icon("copy", "ico-xs")}Copy</button>
              <button type="button" class="msg-action-item danger" data-act="sl-delete-msg" data-id="${esc(m.id)}" data-proto-id="sl-act-del-${esc(m.id)}">${icon("trash", "ico-xs")}Delete</button>
            `,
          })}
        </div>

        ${renderChatComposer({
          prefix: "sl-ch",
          placeholder: `Message ${chTitle} (or /status …)`,
          value: draft,
          nativeVisit: active,
          editBanner: editTarget ? editTarget.text : null,
          cancelContextAct: "sl-cancel-edit",
          attachAct: "sl-open-attach",
          alphaAct: "sl-ask-alpha",
          sendAct: "sl-send-msg",
          inputKey: "sl-composer",
        })}

        ${renderSlackSheets(S, ws, ch)}
      </div>`;
    }
  }

  // ─── WORKSPACE LIST ───
  const ready = slackListReady(S, sl, ws) && !sl.sheet;
  const channels = ready && !sl.menuOpen;
  const q = sl.query.trim().toLowerCase();
  const allChannels = isEmpty ? [] : ws.channels;
  const matchesFilter = (c) => {
    if (sl.tab === "Unread" && c.unread <= 0) return false;
    if (sl.tab === "Mentions" && c.mentions <= 0) return false;
    if (sl.tab === "Channels" && c.kind !== "channel") return false;
    if (sl.tab === "DMs" && c.kind !== "dm") return false;
    if (!q) return true;
    return c.name.toLowerCase().includes(q) || c.messages.some((m) => (m.text || "").toLowerCase().includes(q));
  };
  const chRows = allChannels.filter((c) => c.kind === "channel" && matchesFilter(c));
  const dmRows = allChannels.filter((c) => c.kind === "dm" && matchesFilter(c));

  const renderChannelRow = (c) => {
    const last = c.messages[c.messages.length - 1];
    const dmUser = c.kind === "dm" ? ws.directory.find((u) => u.id === c.userId) : null;
    const leading = c.kind === "dm"
      ? svgAvatar(initialsOf(c.name), dmUser ? dmUser.hue : 220)
      : `<span style="width:2rem;height:2rem;border-radius:var(--radius-md);background:var(--secondary);display:inline-flex;align-items:center;justify-content:center;font-weight:var(--weight-medium)">${c.isPrivate ? icon("lock", "ico-sm") : "#"}</span>`;
    return ui.listRow({
      leading,
      title: esc(c.kind === "channel" ? (c.isPrivate ? c.name : `#${c.name}`) : c.name),
      detail: esc(last ? last.text : c.topic),
      trailing: `<div style="display:flex;align-items:center;gap:0.25rem">
        ${c.muted ? icon("volumeX", "ico-xs") : ""}
        ${c.mentions > 0 ? `<span class="mention-badge">@</span>` : ""}
        ${c.unread > 0 ? `<span class="unread-pill">${c.unread}</span>` : ""}
      </div>`,
      act: "sl-open-channel",
      attrs: { "data-id": c.id },
      id: `sl-row-${c.id}`,
    });
  };

  return `<div class="view-layer" data-proto-id="view-slack"${channels ? ' data-native-title="Slack conversations"' : ""}>
    ${ui.header({
      title: ws.teamName,
      view: "Slack",
      titleControl: `<button type="button" style="display:inline-flex;align-items:center;gap:0.35rem;background:transparent;border:0;padding:0;cursor:pointer;color:var(--foreground);font-size:var(--text-lg);font-weight:var(--weight-medium)" data-act="sl-open-workspaces" data-proto-id="sl-ws-switcher-btn">
        <span>${esc(ws.teamName)}</span>
        ${icon("chevronDown", "ico-sm")}
      </button>`,
      actions: `<div style="display:flex;align-items:center;gap:0.25rem">
        ${ui.iconBtn({ icon: "plus", ariaLabel: "New message", act: "sl-open-new-dm", id: "sl-new-dm-btn", attrs: ui.native(channels && "New message") })}
        ${ui.iconBtn({ icon: "more", ariaLabel: "Slack options", act: "sl-toggle-menu", attrs: ui.native(channels && "More Slack options"), id: "sl-options-btn" })}
      </div>`,
      id: "sl-header",
    })}

    ${sl.menuOpen ? `<div class="mail-options-menu" data-proto-id="sl-options-menu"${ready ? ' role="menu" data-native-title="Slack options"' : ""}>
      ${ready ? `<button type="button" class="mail-menu-item" data-act="sl-refresh" data-native-control="Refresh">${icon("refresh", "ico-sm")}<span>Refresh</span></button>` : ""}
      <button type="button" class="mail-menu-item" data-act="sl-open-new-dm" data-proto-id="sl-opt-new">${icon("plus", "ico-sm")}<span>New message</span></button>
      <button type="button" class="mail-menu-item" data-act="sl-open-workspaces" data-proto-id="sl-opt-ws">${icon("users", "ico-sm")}<span>Workspaces</span></button>
      <button type="button" class="mail-menu-item" data-act="sl-add-workspace" data-proto-id="sl-opt-addws">${icon("logIn", "ico-sm")}<span>Add workspace</span></button>
      <button type="button" class="mail-menu-item danger" data-act="sl-signout-ws" data-id="${esc(ws.id)}" data-proto-id="sl-opt-signout">${icon("logOut", "ico-sm")}<span>Sign out ${esc(ws.teamName)}</span></button>
    </div>` : ""}

    <div class="screen-scroll no-dock-pad">
      <div class="screen-pad" style="display:flex;flex-direction:column;gap:0.75rem">
        ${isOffline ? ui.banner({ text: "Not up to date — offline", variant: "warn", id: "sl-list-offline" }) : ""}
        ${!isEmpty ? renderSlackDraftsList(sl, "sl-view", ws.id) : ""}

        <div class="search-wrap" data-proto-id="sl-search-wrap">
          <span class="search-ico" aria-hidden="true">${icon("search", "ico-sm")}</span>
          <input class="search-input" type="search" aria-label="Search Slack" placeholder="Search Slack" value="${esc(sl.query)}" data-input="sl-query"${channels ? ' data-native-control="Search Slack"' : ""} data-proto-id="sl-search-input" />
          ${channels && sl.query ? ui.iconBtn({ icon: "x", ariaLabel: "Clear search", act: "sl-clear-search", attrs: ui.native("Clear search") }) : ""}
        </div>

        <div class="chip-row" data-proto-id="sl-tabs">
          ${["All", "Unread", "Mentions", "Channels", "DMs"].map(t => {
            const label = P.nativeSuite && t === "DMs" ? "Direct" : t;
            return ui.chip({ label, active: sl.tab === t, act: "sl-set-tab",
              attrs: { "data-tab": t, ...ui.native(channels && sl.tab !== t && label) }, id: `sl-tab-${t.toLowerCase()}` });
          }).join("")}
        </div>

        ${chRows.length ? ui.listGroup({ heading: "Channels", id: "sl-channels-list", rows: chRows.map(renderChannelRow) }) : ""}
        ${dmRows.length ? ui.listGroup({ heading: "Direct messages", id: "sl-dms-list", rows: dmRows.map(renderChannelRow) }) : ""}
        ${!chRows.length && !dmRows.length ? ui.emptyState({
          icon: "slack",
          title: q ? "No matching channels or messages" : `No ${sl.tab === "All" ? "" : sl.tab.toLowerCase() + " "}conversations`,
          detail: q ? `Nothing in ${ws.teamName} matched "${q}".` : "Start a direct message or switch workspace.",
          id: "sl-empty-list",
        }) : ""}
      </div>
    </div>

    ${renderSlackSheets(S, ws, null)}
  </div>`;
}

function renderSlackSheets(S, ws, ch) {
  const sl = S.messaging.sl;
  if (!sl.sheet) return "";

  if (sl.sheet === "workspaces") {
    return ui.sheet({
      id: "sl-workspaces-sheet",
      title: "Workspaces",
      closeAct: "sl-close-sheet",
      scrimAct: "sl-close-sheet",
      body: ui.listGroup({
        id: "sl-ws-list",
        rows: sl.workspaces.map((w) => {
          const u = w.channels.reduce((a, c) => a + (c.unread || 0), 0);
          return ui.listRow({
            leading: svgAvatar(initialsOf(w.teamName), w.id === "ws1" ? 264 : 210),
            title: esc(w.teamName),
            detail: esc(w.domain),
            trailing: `<div style="display:flex;align-items:center;gap:0.4rem">
              ${u > 0 ? `<span class="unread-pill">${u}</span>` : ""}
              ${w.id === ws.id ? icon("check", "ico-sm") : ""}
            </div>`,
            act: "sl-switch-ws",
            attrs: { "data-id": w.id },
            id: `sl-ws-pick-${w.id}`,
          });
        }),
      }),
      actions: `
        ${ui.button({ label: "Sign out", variant: "outline", size: "sm", act: "sl-signout-ws", attrs: { "data-id": ws.id }, id: "sl-ws-signout-btn" })}
        ${ui.button({ label: "Add workspace", variant: "primary", size: "sm", act: "sl-add-workspace", id: "sl-ws-add-btn" })}
      `,
    });
  }

  if (sl.sheet === "new-dm") {
    const open = slackListReady(S, sl, ws) && !sl.menuOpen;
    const q = sl.newDmQuery.trim().toLowerCase();
    const people = ws.directory.filter((u) => !u.bot && u.handle !== "alex" && (!q || u.name.toLowerCase().includes(q) || u.handle.toLowerCase().includes(q)));
    return ui.sheet({
      id: "sl-new-dm-sheet",
      title: "New message",
      closeAttrs: ui.native(open && "Close"),
      closeAct: "sl-close-sheet",
      scrimAct: "sl-close-sheet",
      body: `<div style="display:flex;flex-direction:column;gap:0.75rem">
        <input class="field" type="search" aria-label="Find a person" placeholder="Find a person" value="${esc(sl.newDmQuery)}" data-input="sl-new-dm-query"${open ? ' data-native-title="New direct message" data-native-control="Find a person"' : ""} data-proto-id="sl-new-dm-input" />
        ${ui.listGroup({
          id: "sl-new-dm-people",
          rows: people.map((u) => ui.listRow({
            leading: svgAvatar(initialsOf(u.name), u.hue),
            title: esc(u.name),
            detail: `@${esc(u.handle)} · ${esc(u.title)}`,
            act: "sl-start-dm",
            attrs: { "data-uid": u.id },
            id: `sl-dm-pick-${u.id}`,
          })),
        })}
      </div>`,
    });
  }

  if (sl.sheet === "channel-info" && ch) {
    const members = (ch.members || []).map((id) => ws.directory.find((u) => u.id === id)).filter(Boolean);
    return ui.sheet({
      id: "sl-ch-info-sheet",
      title: ch.kind === "channel" ? `#${ch.name}` : ch.name,
      closeAct: "sl-close-sheet",
      scrimAct: "sl-close-sheet",
      body: `<div style="display:flex;flex-direction:column;gap:0.75rem">
        ${ch.topic ? `<div><div style="font-size:var(--text-xs);color:var(--muted-foreground)">Topic</div><div style="font-size:var(--text-sm)">${esc(ch.topic)}</div></div>` : ""}
        ${ch.description ? `<div><div style="font-size:var(--text-xs);color:var(--muted-foreground)">Description</div><div style="font-size:var(--text-sm)">${esc(ch.description)}</div></div>` : ""}
        <div>
          ${ui.button({ label: ch.muted ? "Unmute" : "Mute", variant: "outline", size: "sm", icon: "bell", act: "sl-toggle-mute", attrs: { "data-id": ch.id }, id: "sl-chinfo-mute" })}
        </div>
        ${ui.listGroup({
          heading: `Members (${members.length})`,
          id: "sl-chinfo-members",
          rows: members.map((u) => ui.listRow({
            leading: svgAvatar(initialsOf(u.name), u.hue),
            title: `${esc(u.name)}${u.bot ? " · Bot" : ""}`,
            detail: `@${esc(u.handle)} · ${esc(u.title)}`,
            act: "sl-open-profile",
            attrs: { "data-uid": u.id },
            id: `sl-chinfo-u-${u.id}`,
          })),
        })}
      </div>`,
    });
  }

  if (sl.sheet === "profile" && sl.profileUserId) {
    const u = ws.directory.find((x) => x.id === sl.profileUserId);
    if (!u) return "";
    return ui.sheet({
      id: "sl-profile-sheet",
      title: "Profile",
      closeAct: "sl-close-sheet",
      scrimAct: "sl-close-sheet",
      body: `<div style="display:flex;flex-direction:column;gap:0.75rem">
        <div style="display:flex;align-items:center;gap:0.75rem">
          ${svgAvatar(initialsOf(u.name), u.hue, "avatar-lg")}
          <div style="display:flex;flex-direction:column;gap:0.15rem">
            <div style="font-size:var(--text-lg);font-weight:var(--weight-medium)">${esc(u.name)}${u.bot ? ' <span style="font-size:var(--text-xs);color:var(--primary)">· Bot</span>' : ""}</div>
            <div style="font-size:var(--text-sm);color:var(--muted-foreground)">@${esc(u.handle)}</div>
            <div style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(u.title)}${u.status ? ` · ${esc(u.status)}` : ""}</div>
          </div>
        </div>
      </div>`,
      actions: `
        ${ui.button({ label: `Copy @${u.handle}`, variant: "outline", size: "sm", icon: "copy", act: "toast-msg", attrs: { "data-text": `Copied @${u.handle}` }, id: "sl-prof-copy" })}
        ${!u.bot && u.handle !== "alex" ? ui.button({ label: "Message", variant: "primary", size: "sm", act: "sl-start-dm", attrs: { "data-uid": u.id }, id: "sl-prof-dm" }) : ""}
      `,
    });
  }

  if (sl.sheet === "attach") {
    return ui.sheet({
      id: "sl-attach-sheet",
      title: "Attach file",
      closeAct: "sl-close-sheet",
      scrimAct: "sl-close-sheet",
      body: ui.listGroup({
        id: "sl-attach-list",
        rows: [
          ui.listRow({ leading: icon("photos", "ico-md"), title: "Photo", detail: "bench-thermal-412.png (920 KB)", act: "sl-send-attach", attrs: { "data-kind": "photo" }, id: "sl-att-photo" }),
          ui.listRow({ leading: icon("fileText", "ico-md"), title: "File", detail: "pilot-checklist.pdf (410 KB)", act: "sl-send-attach", attrs: { "data-kind": "file" }, id: "sl-att-file" }),
        ],
      }),
    });
  }

  return "";
}

// ─── SIGNAL VIEW ────────────────────────────────────────────────────────────

function renderSignalProposalCard(sig, idPrefix) {
  const p = sig.proposal;
  if (!p) return "";
  if (p.outcome === "Sent") {
    return ui.banner({
      variant: "info",
      text: `Sent on Signal to ${esc(p.recipient)}: ${esc(p.text)}`,
      action: ui.button({ label: "Dismiss", variant: "ghost", size: "sm", act: "sig-prop-dismiss", id: `${idPrefix}-sigp-dismiss` }),
      id: `${idPrefix}-sigp-sent`,
    });
  }
  if (p.outcome === "NotDelivered") {
    return ui.banner({
      variant: "destructive",
      text: `Signal message to ${esc(p.recipient)} not delivered while offline.`,
      action: `<div style="display:flex;gap:0.25rem">${ui.button({ label: "Retry", size: "sm", act: "sig-prop-send", id: `${idPrefix}-sigp-retry` })}${ui.button({ label: "Dismiss", variant: "ghost", size: "sm", act: "sig-prop-dismiss", id: `${idPrefix}-sigp-dismiss` })}</div>`,
      id: `${idPrefix}-sigp-err`,
    });
  }
  return `<div class="draft-review-card" data-proto-id="${esc(idPrefix)}-sig-proposal">
    <div class="draft-review-head">
      ${icon("bot", "ico-sm")}
      <span>Signal draft · ${esc(p.recipient)}</span>
    </div>
    <p class="draft-review-body">${esc(p.text)}</p>
    <div class="draft-review-foot">
      ${ui.button({ label: "Decline", variant: "outline", size: "sm", act: "sig-prop-decline", id: `${idPrefix}-sigp-decline` })}
      ${ui.button({ label: "Send", variant: "primary", size: "sm", act: "sig-prop-send", id: `${idPrefix}-sigp-send` })}
    </div>
  </div>`;
}

function renderSignal(S) {
  syncMessagingBadges(S);
  const sig = S.messaging.sig;
  const isEmpty = S.scenario === "empty";
  const isOffline = S.scenario === "offline";
  const phase = S.scenario === "loading" ? "loading" : S.scenario === "signed-out" ? "linking" : sig.phase;

  if (phase === "loading") {
    return `<div class="view-layer" data-proto-id="view-signal-loading">
      ${ui.header({ title: "Signal", view: "Signal", id: "sig-header-loading" })}
      <div class="screen-scroll no-dock-pad"><div class="screen-pad">
        <div style="font-size:var(--text-sm);color:var(--muted-foreground);margin-bottom:0.5rem">Loading Signal</div>
        ${ui.loadingSkeleton({ rows: 4, id: "sig-loading-skel" })}
      </div></div>
    </div>`;
  }
  if (phase === "absent") {
    return `<div class="view-layer" data-proto-id="view-signal-absent">
      ${ui.header({ title: "Signal", view: "Signal", id: "sig-header-absent" })}
      <div class="screen-scroll no-dock-pad"><div class="screen-pad">
        ${ui.emptyState({
          icon: "signal",
          title: "Signal is not on this phone yet",
          detail: "Install or enable the Signal client on this device to link your account.",
          action: ui.button({ label: "Check again", variant: "outline", size: "sm", act: "sig-retry", id: "sig-absent-retry" }),
          id: "sig-absent-empty",
        })}
      </div></div>
    </div>`;
  }
  if (phase === "unreachable") {
    return `<div class="view-layer" data-proto-id="view-signal-unreachable">
      ${ui.header({ title: "Signal", view: "Signal", id: "sig-header-unreachable" })}
      <div class="screen-scroll no-dock-pad"><div class="screen-pad">
        ${ui.emptyState({
          icon: "alertTriangle",
          title: "Signal unreachable",
          detail: "Could not connect to Signal right now. Check your connection and try again.",
          action: ui.button({ label: "Try again", variant: "primary", size: "sm", act: "sig-retry", id: "sig-unreach-retry" }),
          id: "sig-unreach-empty",
        })}
      </div></div>
    </div>`;
  }
  if (phase === "linking") {
    return `<div class="view-layer" data-proto-id="view-signal-linking">
      ${ui.header({ title: "Signal", view: "Signal", id: "sig-header-linking" })}
      ${renderAuthStepFrame({
        id: "sig-link-frame",
        platform: "Signal",
        title: "Link Signal",
        subtitle: "Open Signal on your primary phone to link this device (Settings -> Linked Devices -> Link New Device).",
        body: `
          <button type="button" style="background:transparent;border:0;padding:0;cursor:pointer;display:flex;justify-content:center" aria-label="Signal device linking QR code" data-act="sig-complete-link" data-proto-id="sig-qr-link-btn">
            ${svgQr(sig.qrToken, "Signal device linking QR code")}
          </button>
          ${ui.button({ label: "New code", variant: "outline", size: "sm", full: true, act: "sig-new-qr", id: "sig-new-qr-btn" })}
        `,
      })}
    </div>`;
  }

  // ─── LINKED: OPEN CHAT ───
  if (sig.openChatId) {
    const chat = sig.chats.find((c) => c.id === sig.openChatId);
    if (chat) {
      return `<div class="view-layer" data-proto-id="view-signal-chat">
        ${ui.header({
          title: chat.name,
          detail: true,
          back: true,
          backAct: "sig-close-chat",
          backLabel: "Back to Signal",
          titleControl: `<div style="display:flex;align-items:center;gap:0.55rem;min-width:0">
            ${svgAvatar(initialsOf(chat.name), chat.hue)}
            <div style="display:flex;flex-direction:column;min-width:0">
              <span class="truncate" style="font-size:var(--text-base);font-weight:var(--weight-medium)">${esc(chat.name)}</span>
              <span class="truncate" style="font-size:var(--text-xs);color:var(--muted-foreground)">End-to-end encrypted</span>
            </div>
          </div>`,
          id: "sig-chat-header",
        })}
        ${isOffline ? `<div style="padding:0.5rem 1rem 0">${ui.banner({ text: "Not up to date — offline", variant: "warn", id: "sig-chat-offline" })}</div>` : ""}
        <div class="screen-scroll no-dock-pad">
          ${renderChatTimeline({
            messages: chat.messages,
            prefix: `sig-${chat.id}`,
            selectAct: "sig-select-msg",
            selectedMsgId: sig.selectedMsgId,
            renderActions: (m) => `
              <button type="button" class="msg-action-item" data-act="sig-react-msg" data-id="${esc(m.id)}" data-proto-id="sig-act-react-${esc(m.id)}">👍</button>
              <button type="button" class="msg-action-item" data-act="sig-copy-msg" data-id="${esc(m.id)}" data-proto-id="sig-act-copy-${esc(m.id)}">${icon("copy", "ico-xs")}Copy</button>
              <button type="button" class="msg-action-item danger" data-act="sig-delete-msg" data-id="${esc(m.id)}" data-proto-id="sig-act-del-${esc(m.id)}">${icon("trash", "ico-xs")}Delete</button>
            `,
          })}
        </div>
        ${renderChatComposer({
          prefix: "sig-chat",
          placeholder: `Signal ${chat.name}`,
          value: sig.composerDrafts[chat.id] || "",
          alphaAct: "sig-ask-alpha",
          sendAct: "sig-send-msg",
          inputKey: "sig-composer",
        })}
      </div>`;
    }
  }

  // ─── LINKED: CHAT LIST ───
  const q = sig.query.trim().toLowerCase();
  const chats = (isEmpty ? [] : sig.chats).filter((c) => !q || c.name.toLowerCase().includes(q) || c.messages.some((m) => (m.text || "").toLowerCase().includes(q)));

  return `<div class="view-layer" data-proto-id="view-signal">
    ${ui.header({
      title: "Signal",
      view: "Signal",
      actions: ui.iconBtn({ icon: "more", ariaLabel: "Signal options", act: "sig-toggle-menu", id: "sig-options-btn" }),
      id: "sig-header",
    })}

    ${sig.menuOpen ? `<div class="mail-options-menu" data-proto-id="sig-options-menu">
      <button type="button" class="mail-menu-item" data-act="sig-show-linking" data-proto-id="sig-opt-qr">${icon("qrCode", "ico-sm")}<span>Linking QR</span></button>
      <button type="button" class="mail-menu-item danger" data-act="sig-unlink" data-proto-id="sig-opt-unlink">${icon("logOut", "ico-sm")}<span>Unlink device</span></button>
    </div>` : ""}

    <div class="screen-scroll no-dock-pad">
      <div class="screen-pad" style="display:flex;flex-direction:column;gap:0.75rem">
        ${isOffline ? ui.banner({ text: "Not up to date — offline", variant: "warn", id: "sig-list-offline" }) : ""}
        ${!isEmpty ? renderSignalProposalCard(sig, "sig-view") : ""}

        <div class="search-wrap" data-proto-id="sig-search-wrap">
          <span class="search-ico" aria-hidden="true">${icon("search", "ico-sm")}</span>
          <input class="search-input" type="search" aria-label="Search Signal" placeholder="Search Signal" value="${esc(sig.query)}" data-input="sig-query" data-proto-id="sig-search-input" />
        </div>

        ${chats.length ? ui.listGroup({
          id: "sig-chat-list",
          rows: chats.map((c) => {
            const last = c.messages[c.messages.length - 1];
            return ui.listRow({
              leading: svgAvatar(initialsOf(c.name), c.hue),
              title: esc(c.name),
              detail: esc(last ? last.text : "End-to-end encrypted"),
              trailing: `<div style="display:flex;flex-direction:column;align-items:flex-end;gap:0.25rem">
                <span style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(last ? last.time : c.time)}</span>
                ${c.unread > 0 ? `<span class="unread-pill">${c.unread}</span>` : icon("lock", "ico-xs")}
              </div>`,
              act: "sig-open-chat",
              attrs: { "data-id": c.id },
              id: `sig-chat-row-${c.id}`,
            });
          }),
        }) : ui.emptyState({
          icon: "signal",
          title: q ? "No matching Signal chats" : "No Signal chats yet",
          detail: "Encrypted conversations appear here once linked.",
          id: "sig-empty-list",
        })}
      </div>
    </div>
  </div>`;
}

// ─── HOME CARDS & ASSISTANT SLOT ────────────────────────────────────────────

function renderHomeTelegramCard(S) {
  syncMessagingBadges(S);
  const tg = S.messaging.tg;
  if (S.scenario === "empty" || S.scenario === "signed-out" || tg.phase !== "Ready") return "";
  const activeChats = tg.chats.filter((c) => !c.archived && c.kind !== "saved");
  const unread = activeChats.filter((c) => !c.muted).reduce((a, c) => a + (c.unread || 0), 0);
  if (unread <= 0) return "";
  const mentions = activeChats.reduce((a, c) => a + (c.mentions || 0), 0);
  const top = activeChats.filter((c) => c.unread > 0 || c.mentions > 0).concat(activeChats.filter((c) => !c.unread && !c.mentions)).slice(0, 2);
  if (top.length === 0) return "";
  const lines = top.map((c) => {
    const last = c.messages[c.messages.length - 1];
    return { title: c.title, detail: last ? last.text : "" };
  });
  const meta = mentions > 0 ? { text: `${mentions} @`, tone: "mention" } : null;
  const foot = S.scenario === "offline" ? "Not up to date" : "";
  const label = mentions > 0 ? `Telegram, ${unread} unread, ${mentions} ${mentions === 1 ? "mention" : "mentions"}` : `Telegram, ${unread} unread`;
  return ui.homeCard({
    iconLabel: label,
    iconHtml: icon("telegram", "home-card-ico"),
    count: unread,
    act: "nav",
    attrs: { "data-view": "Telegram" },
    id: "home-card-telegram",
    body: ui.homeCardLines({ lines, meta }) + ui.homeCardFoot(foot),
  });
}

function renderHomeSlackCard(S) {
  syncMessagingBadges(S);
  const sl = S.messaging.sl;
  const ws = currentSlackWs(S);
  if (S.scenario === "empty" || S.scenario === "signed-out" || sl.phase !== "Ready" || !ws) return "";
  const unread = ws.channels.filter((c) => !c.muted).reduce((a, c) => a + (c.unread || 0), 0);
  if (unread <= 0) return "";
  const mentions = ws.channels.reduce((a, c) => a + (c.mentions || 0), 0);
  const top = ws.channels.filter((c) => c.unread > 0 || c.mentions > 0).concat(ws.channels.filter((c) => c.unread === 0)).slice(0, 2);
  if (top.length === 0) return "";
  const lines = top.map((c) => {
    const last = c.messages[c.messages.length - 1];
    return { title: c.kind === "channel" ? `#${c.name}` : c.name, detail: last ? last.text : "" };
  });
  const meta = mentions > 0 ? { text: `${mentions} @`, tone: "mention" } : null;
  const foot = S.scenario === "offline" ? "Not up to date" : "";
  const label = mentions > 0 ? `Slack, ${unread} unread, ${mentions} ${mentions === 1 ? "mention" : "mentions"}` : `Slack, ${unread} unread`;
  return ui.homeCard({
    iconLabel: label,
    iconHtml: icon("slack", "home-card-ico"),
    count: unread,
    act: "nav",
    attrs: { "data-view": "Slack" },
    id: "home-card-slack",
    body: ui.homeCardLines({ lines, meta }) + ui.homeCardFoot(foot),
  });
}

function renderHomeSignalCard(S) {
  syncMessagingBadges(S);
  const sig = S.messaging.sig;
  if (S.scenario === "empty" || S.scenario === "signed-out" || sig.phase !== "linked") return "";
  const unread = sig.chats.reduce((a, c) => a + (c.unread || 0), 0);
  if (unread <= 0) return "";
  const top = sig.chats.filter((c) => c.unread > 0).concat(sig.chats.filter((c) => !c.unread)).slice(0, 2);
  if (top.length === 0) return "";
  const lines = top.map((c) => {
    const last = c.messages[c.messages.length - 1];
    return { title: c.name, detail: last ? last.text : "" };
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

function renderAssistantMessagingSlot(S) {
  const M = S.messaging;
  if (S.scenario === "empty") return "";
  const here = draft => draft?.conversationId === S.assistant.conversationId;
  const cards = [
    here(M.tg.proposal) && renderTelegramProposalCard(M.tg, "asst"),
    renderSlackDraftsList({ ...M.sl, drafts: M.sl.drafts.filter(here) }, "asst", null),
  ].filter(Boolean);
  if (!cards.length) return "";
  return `<div style="display:flex;flex-direction:column;gap:0.5rem" data-proto-id="assistant-messaging-drafts">${cards.join("")}</div>`;
}

// ─── REGISTER DOMAIN ────────────────────────────────────────────────────────

P.registerDomain("messaging", {
  state: createMessagingState,

  views: {
    Telegram: renderTelegram,
    Slack: renderSlack,
  },

  slots: {
    "assistant/messaging": renderAssistantMessagingSlot,
    "home/card:TelegramCard": renderHomeTelegramCard,
    "home/card:SlackCard": renderHomeSlackCard,
  },

  actions: {
    // ── Telegram Auth ──
    "tg-retry-connect": (S) => { S.messaging.tg.phase = "Ready"; syncMessagingBadges(S); },
    "tg-send-code": (S) => {
      const tg = S.messaging.tg;
      if (!tg.phoneInput.trim()) { tg.authError = "Enter a phone number."; return; }
      tg.authError = null;
      tg.phase = "CodePending";
    },
    "tg-use-qr": (S) => { S.messaging.tg.authError = null; S.messaging.tg.phase = "QrPending"; },
    "tg-back-phone": (S) => { S.messaging.tg.authError = null; S.messaging.tg.phase = "SignedOut"; },
    "tg-resend-code": (S, el, ctx) => { ctx.showToast("Sent a new Telegram login code"); },
    "tg-demo-2fa": (S) => { S.messaging.tg.authError = null; S.messaging.tg.phase = "TwoFactorRequired"; },
    "tg-verify-code": (S) => {
      const tg = S.messaging.tg;
      const code = tg.codeInput.trim();
      if (!code) { tg.authError = "Enter the 5-digit code."; return; }
      tg.authError = null;
      if (code.toLowerCase() === "2fa") { tg.phase = "TwoFactorRequired"; return; }
      tg.phase = "Ready";
      S.scenario = S.scenario === "signed-out" ? "happy" : S.scenario;
      syncMessagingBadges(S);
    },
    "tg-unlock-2fa": (S) => {
      const tg = S.messaging.tg;
      if (!tg.passwordInput.trim()) { tg.authError = "Enter your two-step password."; return; }
      tg.authError = null;
      tg.phase = "Ready";
      S.scenario = S.scenario === "signed-out" ? "happy" : S.scenario;
      syncMessagingBadges(S);
    },
    "tg-new-qr": (S, el, ctx) => {
      S.messaging.tg.qrToken = `tg-qr-${Date.now()}`;
      ctx.showToast("Generated a fresh QR code");
    },
    "tg-qr-complete": (S) => {
      S.messaging.tg.phase = "Ready";
      S.scenario = S.scenario === "signed-out" ? "happy" : S.scenario;
      syncMessagingBadges(S);
    },

    // ── Telegram List & Options ──
    "tg-set-filter": (S, el) => { S.messaging.tg.filter = el.dataset.filter || "All"; },
    "tg-refresh": (S) => {
      S.messaging.tg.menuOpen = false;
      syncMessagingBadges(S);
    },
    "tg-toggle-menu": (S) => { S.messaging.tg.menuOpen = !S.messaging.tg.menuOpen; },
    "tg-toggle-chat-menu": (S) => { S.messaging.tg.chatMenuOpen = !S.messaging.tg.chatMenuOpen; },
    "tg-open-profile": (S) => {
      const tg = S.messaging.tg;
      tg.menuOpen = false;
      tg.editProfile = { ...tg.owner };
      tg.sheet = "profile";
    },
    "tg-save-profile": (S, el, ctx) => {
      const tg = S.messaging.tg;
      tg.owner = { ...tg.owner, ...tg.editProfile };
      tg.sheet = null;
      ctx.showToast("Telegram profile updated");
    },
    "tg-open-new-chat": (S) => {
      S.messaging.tg.menuOpen = false;
      S.messaging.tg.newChatInput = "";
      S.messaging.tg.sheet = "new-chat";
    },
    "tg-start-new-chat": (S) => {
      const tg = S.messaging.tg;
      const raw = tg.newChatInput.trim();
      if (!raw) return;
      const clean = raw.replace(/^@/, "");
      const number = /^[+\d\s().-]+$/.test(raw) ? raw.replace(/\D/g, "") : "";
      let chat = tg.chats.find((c) => c.username.toLowerCase() === clean.toLowerCase() || c.title.toLowerCase() === clean.toLowerCase()
        || (number && c.phone.replace(/\D/g, "") === number));
      if (!chat) {
        chat = {
          id: `tgc-${Date.now()}`, title: raw.startsWith("@") ? clean : raw, kind: "personal",
          username: raw.startsWith("@") ? clean : "", hue: 190,
          pinned: false, muted: false, archived: false, unread: 0, mentions: 0, readOnly: false,
          bio: "Telegram contact", phone: raw.startsWith("+") ? raw : "", subtitle: "last seen recently",
          pinnedMsgId: null, commonGroups: [], members: [], messages: [],
        };
        tg.chats.unshift(chat);
      }
      tg.sheet = null;
      tg.openChatId = chat.id;
      enterChat(tg);
    },
    "tg-demo-expired": (S) => { S.messaging.tg.menuOpen = false; S.messaging.tg.phase = "SessionExpired"; syncMessagingBadges(S); },
    "tg-demo-absent": (S) => { S.messaging.tg.menuOpen = false; S.messaging.tg.phase = "absent"; syncMessagingBadges(S); },
    "tg-sign-out": (S, el, ctx) => {
      S.messaging.tg.menuOpen = false;
      ctx.openConfirm({
        id: "tg-signout-confirm",
        title: "Sign out of Telegram?",
        description: "Alpha will disconnect from your Telegram session on this phone.",
        confirmLabel: "Sign out",
        danger: true,
        onConfirm: () => {
          S.messaging.tg.phase = "SignedOut";
          if (P.nativeSuite) {
            leaveTelegramChat(S.messaging.tg);
            S.messaging.tg.composerDrafts = {};
            S.messaging.tg.proposal = null;
            S.messaging.tg.query = "";
            S.messaging.tg.newChatInput = "";
          }
          S.messaging.tg.openChatId = null;
          syncMessagingBadges(S);
        },
      });
    },
    "tg-load-more": (S, el, ctx) => { S.messaging.tg.showOlder = true; ctx.showToast("Loaded older chats"); },
    "tg-open-chat": (S, el) => {
      const tg = S.messaging.tg;
      const chat = tg.chats.find((c) => c.id === el.dataset.id);
      if (!chat) return;
      chat.unread = 0;
      chat.mentions = 0;
      tg.openChatId = chat.id;
      enterChat(tg);
      tg.selectedMsgId = null;
      tg.inChatSearchOpen = false;
      tg.inChatQuery = "";
      syncMessagingBadges(S);
    },
    "tg-close-chat": (S) => { leaveTelegramChat(S.messaging.tg); },
    "tg-close-sheet": (S) => { S.messaging.tg.sheet = null; },

    // ── Telegram Chat Actions ──
    "tg-open-peer": (S) => { S.messaging.tg.chatMenuOpen = false; S.messaging.tg.sheet = "peer"; },
    "tg-toggle-inchat-search": (S) => {
      S.messaging.tg.chatMenuOpen = false;
      S.messaging.tg.inChatSearchOpen = !S.messaging.tg.inChatSearchOpen;
      if (!S.messaging.tg.inChatSearchOpen) S.messaging.tg.inChatQuery = "";
    },
    "tg-toggle-mute": (S, el, ctx) => {
      const chat = S.messaging.tg.chats.find((c) => c.id === el.dataset.id);
      if (!chat) return;
      chat.muted = !chat.muted;
      S.messaging.tg.chatMenuOpen = false;
      syncMessagingBadges(S);
      ctx.showToast(chat.muted ? `Muted ${chat.title}` : `Unmuted ${chat.title}`);
    },
    "tg-select-msg": (S, el) => {
      const id = el.dataset.id;
      S.messaging.tg.selectedMsgId = S.messaging.tg.selectedMsgId === id ? null : id;
    },
    "tg-reply-msg": (S, el) => {
      S.messaging.tg.replyToId = el.dataset.id;
      S.messaging.tg.editingMsgId = null;
      S.messaging.tg.selectedMsgId = null;
    },
    "tg-edit-msg": (S, el) => {
      const tg = S.messaging.tg;
      const chat = tg.chats.find((c) => c.id === tg.openChatId);
      const msg = chat && chat.messages.find((m) => m.id === el.dataset.id);
      if (!msg) return;
      tg.editingMsgId = msg.id;
      tg.replyToId = null;
      tg.composerDrafts[chat.id] = msg.text;
      tg.selectedMsgId = null;
    },
    "tg-cancel-ctx": (S) => {
      const tg = S.messaging.tg;
      endTelegramEdit(tg);
      tg.replyToId = null;
    },
    "tg-pin-msg": (S, el, ctx) => {
      const chat = S.messaging.tg.chats.find((c) => c.id === S.messaging.tg.openChatId);
      if (!chat) return;
      chat.pinnedMsgId = el.dataset.id;
      S.messaging.tg.selectedMsgId = null;
      ctx.showToast("Pinned message");
    },
    "tg-unpin-msg": (S, el, ctx) => {
      const chat = S.messaging.tg.chats.find((c) => c.id === S.messaging.tg.openChatId);
      if (chat) chat.pinnedMsgId = null;
      ctx.showToast("Unpinned message");
    },
    "tg-jump-msg": (S, el) => { S.messaging.tg.jumpHighlightId = el.dataset.id; },
    "tg-jump-latest": (S, el, ctx) => { S.messaging.tg.jumpHighlightId = null; ctx.showToast("Jumped to latest"); },
    "tg-react-msg": (S, el) => {
      const chat = S.messaging.tg.chats.find((c) => c.id === S.messaging.tg.openChatId);
      const msg = chat && chat.messages.find((m) => m.id === el.dataset.id);
      if (!msg) return;
      msg.reactions = msg.reactions.includes("👍") ? msg.reactions.filter((r) => r !== "👍") : [...msg.reactions, "👍"];
      S.messaging.tg.selectedMsgId = null;
    },
    "tg-copy-msg": (S, el, ctx) => {
      S.messaging.tg.selectedMsgId = null;
      ctx.showToast("Copied message");
    },
    "tg-delete-msg": (S, el, ctx) => {
      const tg = S.messaging.tg;
      const chat = tg.chats.find((c) => c.id === tg.openChatId);
      const msgId = el.dataset.id;
      if (!chat) return;
      ctx.openConfirm({
        id: "tg-del-msg-confirm",
        title: "Delete message?",
        description: "This removes the message from this Telegram chat.",
        confirmLabel: "Delete",
        danger: true,
        onConfirm: () => {
          chat.messages = chat.messages.filter((m) => m.id !== msgId);
          if (chat.pinnedMsgId === msgId) chat.pinnedMsgId = null;
          if (tg.editingMsgId === msgId) endTelegramEdit(tg);
          tg.selectedMsgId = null;
        },
      });
    },
    "tg-forward-open": (S, el) => {
      S.messaging.tg.forwardMsgId = el.dataset.id;
      S.messaging.tg.selectedMsgId = null;
      S.messaging.tg.sheet = "forward";
    },
    "tg-forward-toggle-hide": (S) => { S.messaging.tg.forwardHideSender = !S.messaging.tg.forwardHideSender; },
    "tg-forward-send": (S, el, ctx) => {
      const tg = S.messaging.tg;
      const src = tg.chats.find((c) => c.id === tg.openChatId);
      const dst = tg.chats.find((c) => c.id === el.dataset.id);
      const msg = src && src.messages.find((m) => m.id === tg.forwardMsgId);
      if (dst && msg) {
        dst.messages.push({
          id: `tgm-${Date.now()}`,
          dir: "out",
          sender: "You",
          text: tg.forwardHideSender ? msg.text : `Forwarded from ${msg.sender}: ${msg.text}`,
          time: "Now",
          date: "Today",
          tsMin: 580,
          reactions: [],
        });
      }
      tg.sheet = null;
      ctx.showToast(dst ? `Forwarded to ${dst.title}` : "Forwarded");
    },
    "tg-open-attach": (S) => { S.messaging.tg.sheet = "attach"; },
    "tg-send-attach": (S, el, ctx) => {
      const tg = S.messaging.tg;
      const chat = tg.chats.find((c) => c.id === tg.openChatId);
      if (!chat) return;
      const k = el.dataset.kind;
      const label = k === "photo" ? "Studio B bench photo" : k === "voice" ? "Voice note · 0:14" : "thermal-report-412.pdf";
      chat.messages.push({
        id: `tgm-${Date.now()}`,
        dir: "out",
        sender: "You",
        text: k === "file" ? "Attached thermal report" : "",
        media: k !== "file" ? { kind: k, label } : null,
        doc: k === "file" ? { name: "thermal-report-412.pdf", size: "840 KB", type: "PDF Document" } : null,
        time: "Now",
        date: "Today",
        tsMin: 580,
        reactions: [],
      });
      tg.sheet = null;
      ctx.showToast(`Sent ${k}`);
    },
    "tg-open-doc": (S, el) => {
      const chat = S.messaging.tg.chats.find((c) => c.id === S.messaging.tg.openChatId);
      const msg = chat && chat.messages.find((m) => m.id === el.dataset.id);
      if (msg && msg.doc) {
        S.messaging.tg.openDoc = msg.doc;
        S.messaging.tg.sheet = "document";
      }
    },
    "tg-ask-alpha": (S) => { S.assistantDetent = "Sheet"; },
    "tg-send-msg": (S) => {
      const tg = S.messaging.tg;
      const chat = tg.chats.find((c) => c.id === tg.openChatId);
      if (!chat) return;
      const text = (tg.composerDrafts[chat.id] || "").trim();
      if (!text) return;
      if (tg.editingMsgId) {
        const msg = chat.messages.find((m) => m.id === tg.editingMsgId);
        if (msg) { msg.text = text; msg.edited = true; }
        tg.editingMsgId = null;
      } else {
        chat.messages.push({
          id: `tgm-${Date.now()}`,
          dir: "out",
          sender: "You",
          text,
          replyTo: tg.replyToId || null,
          time: "Now",
          date: "Today",
          tsMin: 580,
          reactions: [],
        });
        tg.replyToId = null;
      }
      tg.composerDrafts[chat.id] = "";
    },
    "tg-proposal-send": (S, el, ctx) => {
      const tg = S.messaging.tg;
      if (!tg.proposal) return;
      if (S.scenario === "offline") {
        tg.proposal.outcome = "NotDelivered";
        return;
      }
      const chat = tg.chats.find((c) => c.id === tg.proposal.chatId);
      if (chat) {
        chat.messages.push({
          id: `tgm-${Date.now()}`, dir: "out", sender: "You",
          text: tg.proposal.text, time: "Now", date: "Today", tsMin: 580, reactions: [],
        });
      }
      tg.proposal.outcome = "Sent";
      ctx.showToast(`Sent to ${tg.proposal.chatTitle}`);
    },
    "tg-proposal-decline": (S, el, ctx) => { S.messaging.tg.proposal = null; ctx.showToast("Telegram draft declined"); },
    "tg-proposal-dismiss": (S) => { S.messaging.tg.proposal = null; },

    // ── Slack Auth & Workspace ──
    "sl-retry": (S) => { S.messaging.sl.phase = "Ready"; syncMessagingBadges(S); },
    "sl-start-oauth": (S) => { S.messaging.sl.phase = "WaitingOAuth"; },
    "sl-cancel-connect": (S) => {
      const sl = S.messaging.sl;
      sl.phase = sl.workspaces.length > 0 && S.scenario !== "signed-out" ? "Ready" : "Connect";
    },
    "sl-oauth-complete": (S, el, ctx) => {
      const sl = S.messaging.sl;
      const ws = sl.signedOut.pop();
      if (ws) {
        sl.workspaces.push(ws);
        sl.activeWsId = ws.id;
      }
      sl.phase = "Ready";
      S.scenario = S.scenario === "signed-out" ? "happy" : S.scenario;
      syncMessagingBadges(S);
      ctx.showToast("Slack workspace connected");
    },
    "sl-refresh": (S) => {
      S.messaging.sl.menuOpen = false;
      syncMessagingBadges(S);
    },
    "sl-clear-search": (S) => { S.messaging.sl.query = ""; },
    "sl-toggle-menu": (S) => { S.messaging.sl.menuOpen = !S.messaging.sl.menuOpen; },
    "sl-open-workspaces": (S) => { S.messaging.sl.menuOpen = false; S.messaging.sl.sheet = "workspaces"; },
    "sl-open-new-dm": (S) => { S.messaging.sl.menuOpen = false; S.messaging.sl.newDmQuery = ""; S.messaging.sl.sheet = "new-dm"; },
    "sl-add-workspace": (S) => { S.messaging.sl.menuOpen = false; S.messaging.sl.sheet = null; S.messaging.sl.phase = "Connect"; },
    "sl-switch-ws": (S, el) => {
      const sl = S.messaging.sl;
      if (P.nativeSuite) {
        if (!sl.workspaces.some(ws => ws.id === el.dataset.id)) return;
        enterChat(sl);
        sl.editingMsgId = null;
        sl.editingDraftId = null;
        sl.selectedMsgId = null;
        sl.newDmQuery = "";
        sl.query = "";
        sl.slashFeedback = null;
      }
      sl.activeWsId = el.dataset.id;
      sl.openChannelId = null;
      sl.openThreadMsgId = null;
      sl.sheet = null;
      syncMessagingBadges(S);
    },
    "sl-signout-ws": (S, el, ctx) => {
      const sl = S.messaging.sl;
      const ws = sl.workspaces.find((w) => w.id === el.dataset.id) || currentSlackWs(S);
      sl.menuOpen = false;
      if (!ws) return;
      ctx.openConfirm({
        id: "sl-signout-confirm",
        title: `Sign out of ${ws.teamName}?`,
        description: "You can reconnect this workspace anytime.",
        confirmLabel: "Sign out",
        danger: true,
        onConfirm: () => {
          leaveSlackChannel(sl);
          if (P.nativeSuite) {
            sl.composerDrafts = {};
            sl.threadDrafts = {};
            sl.editingDraftId = null;
            sl.newDmQuery = "";
            sl.query = "";
          }
          sl.drafts = sl.drafts.filter(draft => draft.wsId !== ws.id);
          sl.sheet = null;
          sl.workspaces = sl.workspaces.filter((w) => w.id !== ws.id);
          sl.signedOut.push(ws);
          if (sl.activeWsId === ws.id) sl.activeWsId = sl.workspaces[0]?.id ?? null;
          sl.phase = sl.workspaces.length ? "Ready" : "Connect";
          syncMessagingBadges(S);
        },
      });
    },
    "sl-set-tab": (S, el) => { S.messaging.sl.tab = el.dataset.tab || "All"; },
    "sl-open-channel": (S, el) => {
      const ws = currentSlackWs(S);
      const ch = ws && ws.channels.find((c) => c.id === el.dataset.id);
      if (!ch) return;
      ch.unread = 0;
      ch.mentions = 0;
      enterChat(S.messaging.sl);
      S.messaging.sl.openChannelId = ch.id;
      S.messaging.sl.openThreadMsgId = null;
      S.messaging.sl.selectedMsgId = null;
      syncMessagingBadges(S);
    },
    "sl-close-channel": (S) => { leaveSlackChannel(S.messaging.sl); },
    "sl-open-thread": (S, el) => {
      enterChat(S.messaging.sl);
      S.messaging.sl.openThreadMsgId = el.dataset.id;
      S.messaging.sl.selectedMsgId = null;
    },
    "sl-close-thread": (S) => { enterChat(S.messaging.sl); S.messaging.sl.openThreadMsgId = null; S.messaging.sl.selectedMsgId = null; },
    "sl-open-ch-info": (S) => { S.messaging.sl.sheet = "channel-info"; },
    "sl-open-profile": (S, el) => {
      S.messaging.sl.profileUserId = el.dataset.uid;
      S.messaging.sl.sheet = "profile";
    },
    "sl-start-dm": (S, el) => {
      const ws = currentSlackWs(S);
      const uid = el.dataset.uid;
      const u = ws && ws.directory.find((x) => x.id === uid);
      if (!ws || !u) return;
      let dm = ws.channels.find((c) => c.kind === "dm" && c.userId === uid);
      if (!dm) {
        dm = {
          id: `dm-${u.handle}`, name: u.name, kind: "dm", userId: u.id, isPrivate: true,
          topic: "Direct message", description: `Direct messages with ${u.name}`,
          muted: false, unread: 0, mentions: 0, members: ["u-alex", u.id], messages: [],
        };
        ws.channels.push(dm);
      }
      S.messaging.sl.sheet = null;
      leaveSlackChannel(S.messaging.sl);
      S.messaging.sl.openChannelId = dm.id;
    },
    "sl-close-sheet": (S) => { S.messaging.sl.sheet = null; },
    "sl-toggle-mute": (S, el, ctx) => {
      const ws = currentSlackWs(S);
      const ch = ws && ws.channels.find((c) => c.id === el.dataset.id);
      if (!ch) return;
      ch.muted = !ch.muted;
      syncMessagingBadges(S);
      ctx.showToast(ch.muted ? `Muted ${ch.name}` : `Unmuted ${ch.name}`);
    },
    "sl-select-msg": (S, el) => {
      const id = el.dataset.id;
      S.messaging.sl.selectedMsgId = S.messaging.sl.selectedMsgId === id ? null : id;
    },
    "sl-edit-msg": (S, el) => {
      const ws = currentSlackWs(S);
      const ch = ws && ws.channels.find((c) => c.id === S.messaging.sl.openChannelId);
      const msg = ch && ch.messages.find((m) => m.id === el.dataset.id);
      if (!msg) return;
      S.messaging.sl.editingMsgId = msg.id;
      S.messaging.sl.composerDrafts[slackDraftKey(S.messaging.sl, ch.id)] = msg.text;
      S.messaging.sl.selectedMsgId = null;
    },
    "sl-cancel-edit": (S) => { endSlackEdit(S.messaging.sl); },
    "sl-react-msg": (S, el) => {
      const ws = currentSlackWs(S);
      const ch = ws && ws.channels.find((c) => c.id === S.messaging.sl.openChannelId);
      const msg = ch && ch.messages.find((m) => m.id === el.dataset.id);
      if (!msg) return;
      msg.reactions = msg.reactions.includes("👍") ? msg.reactions.filter((r) => r !== "👍") : [...msg.reactions, "👍"];
      S.messaging.sl.selectedMsgId = null;
    },
    "sl-copy-msg": (S, el, ctx) => { S.messaging.sl.selectedMsgId = null; ctx.showToast("Copied message"); },
    "sl-delete-msg": (S, el, ctx) => {
      const ws = currentSlackWs(S);
      const ch = ws && ws.channels.find((c) => c.id === S.messaging.sl.openChannelId);
      const mid = el.dataset.id;
      if (!ch) return;
      ctx.openConfirm({
        id: "sl-del-msg-confirm",
        title: "Delete Slack message?",
        description: "This removes the message from the channel.",
        confirmLabel: "Delete",
        danger: true,
        onConfirm: () => {
          ch.messages = ch.messages.filter((m) => m.id !== mid);
          if (S.messaging.sl.editingMsgId === mid) endSlackEdit(S.messaging.sl);
          S.messaging.sl.selectedMsgId = null;
        },
      });
    },
    "sl-open-attach": (S) => { S.messaging.sl.sheet = "attach"; },
    "sl-send-attach": (S, el, ctx) => {
      const ws = currentSlackWs(S);
      const ch = ws && ws.channels.find((c) => c.id === S.messaging.sl.openChannelId);
      if (!ch) return;
      const k = el.dataset.kind;
      ch.messages.push({
        id: `slm-${Date.now()}`, userId: ws.directory[0].id, dir: "out", time: "Now", date: "Today", tsMin: 580,
        text: k === "photo" ? "Shared a bench photo" : "Shared pilot-checklist.pdf",
        media: { kind: k, label: k === "photo" ? "bench-thermal-412.png" : "pilot-checklist.pdf" },
        reactions: [], replies: [],
      });
      S.messaging.sl.sheet = null;
      ctx.showToast(`Uploaded ${k}`);
      scrollSlackToBottom();
    },
    "sl-ask-alpha": (S) => { S.assistantDetent = "Sheet"; },
    "sl-dismiss-slash": (S) => { S.messaging.sl.slashFeedback = null; },
    "sl-send-msg": (S) => {
      const sl = S.messaging.sl;
      const ws = currentSlackWs(S);
      const ch = ws && ws.channels.find((c) => c.id === sl.openChannelId);
      if (!ch) return;
      const text = (sl.composerDrafts[slackDraftKey(sl, ch.id)] || "").trim();
      if (!text) return;
      if (text.startsWith("/status")) {
        const nextStatus = text.replace(/^\/status\s*/i, "").trim() || "Cleared";
        ws.ownerStatus = nextStatus;
        if (ws.directory[0]) ws.directory[0].status = nextStatus === "Cleared" ? "" : nextStatus;
        sl.slashFeedback = `Slack status updated: ${nextStatus}`;
        sl.composerDrafts[slackDraftKey(sl, ch.id)] = "";
        return;
      }
      if (sl.editingMsgId) {
        const msg = ch.messages.find((m) => m.id === sl.editingMsgId);
        if (msg) { msg.text = text; msg.edited = true; }
        sl.editingMsgId = null;
      } else {
        ch.messages.push({
          id: `slm-${Date.now()}`, userId: ws.directory[0].id, dir: "out",
          time: "Now", date: "Today", tsMin: 580, text, reactions: [], replies: [],
        });
        scrollSlackToBottom();
      }
      sl.composerDrafts[slackDraftKey(sl, ch.id)] = "";
    },
    "sl-send-thread": (S) => {
      const sl = S.messaging.sl;
      const ws = currentSlackWs(S);
      const ch = ws && ws.channels.find((c) => c.id === sl.openChannelId);
      const parent = ch && ch.messages.find((m) => m.id === sl.openThreadMsgId);
      if (!parent) return;
      const text = (sl.threadDrafts[slackDraftKey(sl, parent.id, true)] || "").trim();
      if (!text) return;
      parent.replies = parent.replies || [];
      parent.replies.push({ id: `slr-${Date.now()}`, userId: ws.directory[0].id, dir: "out", time: "Now", text });
      sl.threadDrafts[slackDraftKey(sl, parent.id, true)] = "";
      scrollSlackToBottom();
    },
    "sl-draft-toggle-edit": (S, el) => {
      const id = el.dataset.id;
      S.messaging.sl.editingDraftId = S.messaging.sl.editingDraftId === id ? null : id;
    },
    "sl-draft-send": (S, el, ctx) => {
      const sl = S.messaging.sl;
      const d = sl.drafts.find((x) => x.id === el.dataset.id);
      if (!d) return;
      if (S.scenario === "offline") { d.outcome = "NotDelivered"; return; }
      const ws = sl.workspaces.find((w) => w.id === d.wsId) || currentSlackWs(S);
      const ch = ws && ws.channels.find((c) => c.id === d.channelId);
      if (ch) {
        ch.messages.push({
          id: `slm-${Date.now()}`, userId: ws.directory[0].id, dir: "out",
          time: "Now", date: "Today", tsMin: 580, text: d.text, reactions: [], replies: [],
        });
      }
      d.outcome = "Sent";
      sl.editingDraftId = null;
      ctx.showToast(`Posted to ${d.channelLabel}`);
    },
    "sl-draft-decline": (S, el, ctx) => {
      S.messaging.sl.drafts = S.messaging.sl.drafts.filter((d) => d.id !== el.dataset.id);
      ctx.showToast("Slack draft declined");
    },
    "sl-draft-dismiss": (S, el) => {
      S.messaging.sl.drafts = S.messaging.sl.drafts.filter((d) => d.id !== el.dataset.id);
    },
  },

  inputs: {
    "tg-phone": (S, el) => { S.messaging.tg.phoneInput = el.value; S.messaging.tg.authError = null; return false; },
    "tg-code": (S, el) => { S.messaging.tg.codeInput = el.value; S.messaging.tg.authError = null; return false; },
    "tg-password": (S, el) => { S.messaging.tg.passwordInput = el.value; S.messaging.tg.authError = null; return false; },
    "tg-query": (S, el) => { S.messaging.tg.query = el.value; return true; },
    "tg-inchat-query": (S, el) => { S.messaging.tg.inChatQuery = el.value; return true; },
    "tg-composer": (S, el) => {
      const tg = S.messaging.tg;
      if (el.dataset.nativeVisit && el.dataset.nativeVisit !== String(tg.visit)) return false;
      if (tg.openChatId) tg.composerDrafts[tg.openChatId] = el.value;
      return true;
    },
    "tg-new-chat-input": (S, el) => { S.messaging.tg.newChatInput = el.value; return true; },
    "tg-ep-first": (S, el) => { S.messaging.tg.editProfile.firstName = el.value; return false; },
    "tg-ep-last": (S, el) => { S.messaging.tg.editProfile.lastName = el.value; return false; },
    "tg-ep-user": (S, el) => { S.messaging.tg.editProfile.username = el.value; return false; },
    "tg-ep-bio": (S, el) => { S.messaging.tg.editProfile.bio = el.value; return false; },

    "sl-query": (S, el) => { S.messaging.sl.query = el.value; return true; },
    "sl-new-dm-query": (S, el) => { S.messaging.sl.newDmQuery = el.value; return true; },
    "sl-composer": (S, el) => writeSlackDraft(S.messaging.sl, el),
    "sl-thread-composer": (S, el) => writeSlackDraft(S.messaging.sl, el, true),
    "sl-draft-text": (S, el) => {
      const d = S.messaging.sl.drafts.find((x) => x.id === el.dataset.id);
      if (d) d.text = el.value;
      return false;
    },
  },

  changes: {
    "tg-country": (S, el) => { S.messaging.tg.countryCode = el.value; return false; },
  },

  scenarios: {
    "*": (S) => {
      const M = S.messaging;
      M.tg.menuOpen = false;
      M.tg.chatMenuOpen = false;
      M.tg.sheet = null;
      M.sl.menuOpen = false;
      M.sl.sheet = null;
      M.sig.menuOpen = false;
      if (P.nativeSuite) {
        enterChat(M.tg);
        enterChat(M.sl);
      }
      if (["happy", "offline", "signed-out"].includes(S.scenario)) {
        M.tg.phase = "Ready";
        M.sl.phase = "Ready";
        M.sl.workspaces.push(...M.sl.signedOut.splice(0));
        M.sl.activeWsId ??= M.sl.workspaces[0].id;
        M.sig.phase = "linked";
      }
      syncMessagingBadges(S);
    },
  },

  onBack: (S) => {
    if (S.assistantDetent !== "Bar") return false;
    const M = S.messaging;
    if (S.view === "Telegram") {
      if (M.tg.sheet) { M.tg.sheet = null; return true; }
      if (M.tg.menuOpen || M.tg.chatMenuOpen) { M.tg.menuOpen = false; M.tg.chatMenuOpen = false; return true; }
      if (M.tg.inChatSearchOpen) { M.tg.inChatSearchOpen = false; M.tg.inChatQuery = ""; return true; }
      if (M.tg.openChatId) { leaveTelegramChat(M.tg); return true; }
    }
    if (S.view === "Slack") {
      if (M.sl.sheet) { M.sl.sheet = null; return true; }
      if (M.sl.menuOpen) { M.sl.menuOpen = false; return true; }
      if (M.sl.openThreadMsgId) {
        enterChat(M.sl);
        M.sl.openThreadMsgId = null;
        M.sl.selectedMsgId = null;
        return true;
      }
      if (M.sl.openChannelId) { leaveSlackChannel(M.sl); return true; }
    }
    return false;
  },

  reply: (S, text) => {
    const q = text.trim();
    if (/^send telegram\b/i.test(q)) {
      const body = q.replace(/^send telegram\s*/i, "").trim() || "Heading down to Studio B now.";
      S.messaging.tg.proposal = { id: `tgp-${Date.now()}`, conversationId: S.assistant.conversationId, chatId: "tgc1", chatTitle: "Maya Chen", text: body, outcome: null };
      return "Prepared a Telegram message to Maya Chen for your approval below.";
    }
    if (/^draft slack\b/i.test(q)) {
      if (!S.messaging.sl.workspaces.some((w) => w.id === "ws1")) return "Connect the Alpha Compute workspace in Slack first.";
      const body = q.replace(/^draft slack\s*/i, "").trim() || "Build 412 passed all soak tests.";
      S.messaging.sl.drafts.unshift({ id: `sld-${Date.now()}`, conversationId: S.assistant.conversationId, wsId: "ws1", channelId: "ch-release", channelLabel: "#release-pilot", text: body, outcome: null });
      return "Drafted a Slack update for #release-pilot. You can edit or send it below.";
    }
    return undefined;
  },
});
})();
