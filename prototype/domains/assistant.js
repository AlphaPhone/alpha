(() => {
const P = window.AlphaProto;
const { ui } = P;
const { esc, fmtTime } = ui;

/** Inline SVG sample photos for AttachmentSources (zero base64) */
const SAMPLE_PHOTOS = [
  { id: "ph-1", label: "Whiteboard_Q2.jpg", date: "Today · 9:10 AM", hueA: 248, hueB: 208, shape: "grid" },
  { id: "ph-2", label: "Sightglass_menu.jpg", date: "Today · 8:42 AM", hueA: 34, hueB: 58, shape: "cup" },
  { id: "ph-3", label: "Receipt_airport.jpg", date: "Yesterday", hueA: 158, hueB: 190, shape: "doc" },
  { id: "ph-4", label: "Golden_Gate_fog.jpg", date: "May 14", hueA: 222, hueB: 265, shape: "hills" },
  { id: "ph-5", label: "Prototype_sketch.jpg", date: "May 12", hueA: 310, hueB: 264, shape: "grid" },
  { id: "ph-6", label: "Lisbon_tram.jpg", date: "May 08", hueA: 64, hueB: 24, shape: "hills" },
];

const SAMPLE_FILES = {
  "Internal storage": {
    Root: [
      { id: "f-dir-1", kind: "folder", name: "Documents", meta: "4 items" },
      { id: "f-dir-2", kind: "folder", name: "Recordings", meta: "2 items" },
      { id: "f-1", kind: "file", name: "Q2_Roadmap.pdf", meta: "412 KB · Today" },
      { id: "f-2", kind: "file", name: "Alpha_Spec_Checklist.md", meta: "18 KB · Yesterday" },
      { id: "f-3", kind: "file", name: "Expense_May.csv", meta: "9 KB · May 15" },
    ],
    Documents: [
      { id: "f-4", kind: "file", name: "Design_Review_Notes.md", meta: "12 KB · Today" },
      { id: "f-5", kind: "file", name: "Onboarding_Flow.pdf", meta: "1.2 MB · May 11" },
    ],
    Recordings: [
      { id: "f-6", kind: "file", name: "Weekly_Sync_14m.m4a", meta: "6.4 MB · Today" },
      { id: "f-7", kind: "file", name: "Voice_Note_Ideas.m4a", meta: "1.1 MB · Yesterday" },
    ],
  },
  "SD card": {
    Root: [
      { id: "f-sd-1", kind: "file", name: "Offline_Maps_CA.mbtiles", meta: "318 MB · May 04" },
      { id: "f-sd-2", kind: "file", name: "Backup_Notes.zip", meta: "4.8 MB · Apr 29" },
    ],
  },
};

function photoThumbSvg(photo) {
  const { hueA, hueB, shape } = photo;
  let fg = "";
  if (shape === "hills") {
    fg = `<path d="M0 72 Q26 42 54 64 T100 58 L100 100 L0 100 Z" fill="oklch(0.32 0.08 ${hueA} / 0.72)"/>
          <circle cx="74" cy="28" r="10" fill="oklch(0.92 0.09 ${hueB})"/>`;
  } else if (shape === "doc") {
    fg = `<rect x="24" y="16" width="52" height="68" rx="6" fill="oklch(0.98 0 0 / 0.9)"/>
          <line x1="34" y1="34" x2="66" y2="34" stroke="oklch(0.45 0.03 ${hueA})" stroke-width="4" stroke-linecap="round"/>
          <line x1="34" y1="48" x2="60" y2="48" stroke="oklch(0.6 0.02 ${hueA})" stroke-width="4" stroke-linecap="round"/>
          <line x1="34" y1="62" x2="54" y2="62" stroke="oklch(0.6 0.02 ${hueA})" stroke-width="4" stroke-linecap="round"/>`;
  } else if (shape === "cup") {
    fg = `<circle cx="50" cy="52" r="24" fill="oklch(0.96 0.02 ${hueB} / 0.9)"/>
          <circle cx="50" cy="52" r="15" fill="oklch(0.38 0.07 ${hueA})"/>`;
  } else {
    fg = `<rect x="16" y="20" width="68" height="60" rx="8" fill="oklch(0.97 0 0 / 0.85)"/>
          <rect x="24" y="30" width="22" height="16" rx="4" fill="oklch(0.55 0.16 ${hueA})"/>
          <rect x="52" y="30" width="24" height="16" rx="4" fill="oklch(0.68 0.12 ${hueB})"/>
          <rect x="24" y="52" width="52" height="18" rx="4" fill="oklch(0.84 0.04 ${hueA})"/>`;
  }
  return `<svg viewBox="0 0 100 100" class="attach-photo-svg" role="img" aria-label="${esc(photo.label)}">
    <defs><linearGradient id="g-${esc(photo.id)}" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0%" stop-color="oklch(0.68 0.12 ${hueA})"/>
      <stop offset="100%" stop-color="oklch(0.52 0.14 ${hueB})"/>
    </linearGradient></defs>
    <rect width="100" height="100" fill="url(#g-${esc(photo.id)})"/>
    ${fg}
  </svg>`;
}

/** Lightweight safe Markdown rendering (bold, inline code, bullet lists, paragraphs) */
function renderMarkdown(text) {
  const lines = String(text || "").split("\n");
  const out = [];
  let inList = false;

  const fmtInline = (line) => esc(line)
    .replace(/`([^`]+)`/g, '<code class="asst-code">$1</code>')
    .replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>");

  for (const raw of lines) {
    const trimmed = raw.trim();
    if (trimmed.startsWith("- ") || trimmed.startsWith("• ")) {
      if (!inList) { out.push('<ul class="asst-md-list">'); inList = true; }
      out.push(`<li>${fmtInline(trimmed.slice(2))}</li>`);
    } else {
      if (inList) { out.push("</ul>"); inList = false; }
      if (trimmed) out.push(`<p class="asst-md-p">${fmtInline(raw)}</p>`);
    }
  }
  if (inList) out.push("</ul>");
  return out.join("");
}

function defaultConversations() {
  return [
    {
      id: "conv-1",
      title: "Morning prep & drafts",
      updated: "9:42 AM",
      messages: [
        {
          id: "m-1",
          role: "user",
          text: "Summarize my morning and prep a follow-up to Maya on the prototype sign-off.",
          time: "9:40 AM",
        },
        {
          id: "m-2",
          role: "assistant",
          text: "Here is your morning snapshot:\n- **10:30 AM** Design review with Maya (`Meet link ready`)\n- **2 unread texts** from Jordan Patel and Liam\n- Drafted your email to Maya below for review before sending.",
          time: "9:40 AM",
          steps: [
            { label: "Checked today's calendar (3 events)", done: true },
            { label: "Drafted email to maya@studio.co", done: true },
          ],
        },
      ],
    },
    {
      id: "conv-2",
      title: "Q2 design review prep",
      updated: "Yesterday",
      messages: [
        {
          id: "m-201",
          role: "user",
          text: "Pull key points from the Q2 design notes.",
          time: "Yesterday",
        },
        {
          id: "m-202",
          role: "assistant",
          text: "Top 3 items from **Design_Review_Notes.md**:\n- Consistent tokens across all 6 theme packs\n- Inline voice controls with zero status labels\n- Single-source Home card order (`TimerCard` supersedes `AlarmCard`)\n\nWhich topic should we cover first?",
          question: {
            name: "review-topic",
            options: [
              { label: "Themes", reply: "Compare one screen across all six themes. Check contrast in both light and dark mode." },
              { label: "Voice", reply: "Start a conversation, switch apps and check that mute and stop stay within reach." },
              { label: "Home", reply: "Start a timer while an alarm is set. The timer card should come first." },
            ],
          },
          time: "Yesterday",
        },
      ],
    },
    {
      id: "conv-3",
      title: "Lisbon trip checklist",
      updated: "May 14",
      messages: [
        {
          id: "m-301",
          role: "user",
          text: "What flight and coffee spots did we save for Lisbon?",
          time: "May 14",
        },
        {
          id: "m-302",
          role: "assistant",
          text: "Saved **TP 236 (SFO → LIS)** boarding pass in Wallet and **Fabrica Coffee Roasters** in Maps.",
          time: "May 14",
        },
      ],
    },
  ];
}

function defaultAssistantState() {
  return {
    conversationId: "conv-1",
    conversations: defaultConversations(),
    answered: new Set(),
    forkedFrom: null,
    selectedMessageId: null,
    readingMessageId: null,
    quotedMessage: null,
    editingMessageId: null,
    draftText: "",
    localEdit: null,
    attachments: [],
    attachedPhoto: null,
    invocation: null,
    stepsExpanded: false,
    turnStatus: "idle", // "idle" | "sending" | "thinking" | "working" | "speaking" | "failed"
    replyFailure: null,
    untoldSteps: null,
    draftCard: null,
    mailShareDialog: null,
    composerMode: "ready", // "ready" | "away" | "sensitive"
    chatActionsOpen: false,
    commsReturnView: null,
    emailDraftReview: {
      id: "ed-1",
      conversationId: "conv-1",
      status: "pending", // "pending" | "opened" | "dismissed"
      to: "maya@studio.co",
      subject: "Prototype conformance sign-off",
      snippet: "Hi Maya — verified all 19 views, 11 Home cards, and overlay states.",
    },
    newContactReview: null,
    deviceReview: null,
    recordingSummaryReview: null,
    mapsCard: null,
    attachmentSheet: {
      open: false,
      tab: "Photos", // "Photos" | "Files"
      query: "",
      folder: "Root",
      volume: "Internal storage",
      selectedIds: [],
      permission: { Photos: "granted", Files: "granted" }, // "granted" | "ask" | "denied"
      status: "ready", // "ready" | "loading" | "error"
      truncated: false,
      previewPhotoId: null,
    },
    searchSheet: {
      open: false,
      query: "",
      status: "ready", // "ready" | "loading" | "failed"
      limit: 4,
    },
  };
}

function defaultVoiceState() {
  return {
    active: false,
    phase: "idle", // "idle" | "starting" | "listening" | "processing" | "speaking"
    speakerMuted: false,
    micMuted: false,
    interimUser: "",
    interimAlpha: "",
    cloudMode: "device", // "device" | "cloud" | "own-key"
    waveTick: 0,
    phaseTicks: 0,
    replyChat: null,
    preparedView: null,
    draftOnly: false,
    conversation: null,
  };
}

function defaultDictationState() {
  return {
    active: false,
    stage: "ready", // "ready" | "recording" | "transcribing" | "recorded" | "review"
    seconds: 0,
    text: "",
    playingAudio: false,
  };
}

function localChat(S) {
  S.assistant.conversations = [{ id: "local", title: "New conversation", messages: [], updated: "Now" }];
  S.assistant.conversationId = "local";
  S.assistant.attachments = [];
  S.assistant.attachedPhoto = null;
  S.assistant.emailDraftReview = null;
}

function activeConv(S) {
  const A = S.assistant;
  return A.conversations.find((c) => c.id === A.conversationId) || A.conversations[0];
}

const previewStory = 'spec/app/assistant/attachments.md, "Story: See what I sent"';

function previewButton(file, message = "") {
  if (file.kind !== "image" || !SAMPLE_PHOTOS.some((photo) => photo.id === file.id)) return "";
  return ui.iconBtn({
    icon: "eye",
    ariaLabel: `Preview ${file.label}`,
    act: "asst-preview-attached",
    attrs: { "data-story": previewStory, "data-quint": "preview", "data-photo-id": file.id, "data-msg-id": message },
  });
}

function attachedPhoto(S, target) {
  const conv = activeConv(S);
  if (!target || target.conversation !== conv?.id) return null;
  const row = target.message && conv.messages.find((m) => m.id === target.message && m.role === "user");
  const files = target.message ? (row && row.text !== "[Private information removed]" ? row.attachments : []) : S.assistant.attachments;
  if (!files?.some((file) => file.kind === "image" && file.id === target.photo)) return null;
  return SAMPLE_PHOTOS.find((photo) => photo.id === target.photo);
}

function renderAttachedPhoto(S) {
  const photo = attachedPhoto(S, S.assistant.attachedPhoto);
  if (!photo) return "";
  const close = ui.iconBtn({
    icon: "x", ariaLabel: "Close", act: "asst-close-attached",
    attrs: { "data-story": previewStory, "data-quint": "closePreview" },
  });
  return `<div class="attach-preview-overlay" data-screen-withheld role="dialog" aria-modal="true" aria-label="${esc(photo.label)}">
    <div class="attach-preview-head"><div class="attach-preview-meta"><strong>${esc(photo.label)}</strong></div>${close}</div>
    <div class="attach-preview-stage">${photoThumbSvg(photo)}</div>
  </div>`;
}

const readingStory = 'spec/app/voice/output.md, "Story: Listen to a message, a note or a page"';
const canReadMessage = (S) => !S.voice.active && !S.dictation.active;

function renderMessageBubble(S, msg) {
  const A = S.assistant;
  const isUser = msg.role === "user";
  const isSelected = A.selectedMessageId === msg.id;
  const isReading = A.readingMessageId === msg.id;

  const quoteHtml = msg.quote
    ? `<div class="asst-msg-quote"><span class="asst-msg-quote-author">${esc(msg.quote.author)}</span><span class="truncate">${esc(msg.quote.text)}</span></div>`
    : "";

  const attachHtml = msg.text !== "[Private information removed]" && msg.attachments && msg.attachments.length
    ? `<div class="asst-msg-attachments">${msg.attachments.map((a) => `<span class="asst-attach-tag">${ui.icon(a.kind === "image" ? "photos" : a.kind === "mail" ? "inbox" : a.kind === "page" ? "browser" : "paperclip", "ico-xs")}<span>${esc(a.label)}</span>${previewButton(a, msg.id)}</span>`).join("")}</div>`
    : "";

  const stepsHtml = !isUser && msg.steps && msg.steps.length
    ? `<div class="asst-steps-box" data-proto-id="asst-steps-${esc(msg.id)}">
        <button type="button" class="asst-steps-toggle" data-act="asst-toggle-steps" aria-expanded="${Boolean(A.stepsExpanded)}" data-proto-id="asst-steps-toggle-${esc(msg.id)}">
          ${ui.icon(A.stepsExpanded ? "chevronDown" : "chevronRight", "ico-xs")}
          <span>${msg.steps.length} steps</span>
        </button>
        ${A.stepsExpanded ? `<ul class="asst-steps-list">${msg.steps.map((st) => `<li>${ui.icon("check", "ico-xs")}<span>${esc(st.label)}</span></li>`).join("")}</ul>` : ""}
      </div>`
    : "";

  const actionsHtml = isSelected
    ? `<div class="asst-actions-row" role="toolbar" aria-label="Message actions" data-proto-id="asst-msg-actions-${esc(msg.id)}">
        <button type="button" class="asst-action-chip" data-act="asst-msg-copy" data-msg-id="${esc(msg.id)}" data-proto-id="asst-act-copy-${esc(msg.id)}">${ui.icon("copy", "ico-xs")}<span>Copy</span></button>
        <button type="button" class="asst-action-chip" data-act="asst-msg-quote" data-msg-id="${esc(msg.id)}" data-proto-id="asst-act-quote-${esc(msg.id)}">${ui.icon("reply", "ico-xs")}<span>Quote</span></button>
        ${isUser ? `<button type="button" class="asst-action-chip" data-act="asst-msg-edit" data-msg-id="${esc(msg.id)}" data-proto-id="asst-act-edit-${esc(msg.id)}">${ui.icon("pencil", "ico-xs")}<span>Edit again</span></button>` : ""}
        <button type="button" class="asst-action-chip" data-act="asst-msg-fork" data-msg-id="${esc(msg.id)}" data-proto-id="asst-act-fork-${esc(msg.id)}">${ui.icon("gitBranch", "ico-xs")}<span>Fork</span></button>
        ${!isUser ? `<button type="button" class="asst-action-chip" data-act="asst-msg-email" data-msg-id="${esc(msg.id)}" data-proto-id="asst-act-email-${esc(msg.id)}">${ui.icon("inbox", "ico-xs")}<span>Use in email</span></button>` : ""}
        <button type="button" class="asst-action-chip" data-story="${esc(readingStory)}" data-quint="${isReading ? "stop" : "read"}" ${canReadMessage(S) ? "" : "disabled"} data-act="${isReading ? "asst-msg-stop" : "asst-msg-read"}" data-msg-id="${esc(msg.id)}" data-proto-id="asst-act-read-${esc(msg.id)}">${ui.icon(isReading ? "volumeX" : "volume", "ico-xs")}<span>${isReading ? "Stop reading" : "Read aloud"}</span></button>
      </div>`
    : "";

  if (isUser) {
    return `<div class="asst-msg-wrap user" data-proto-id="asst-msg-${esc(msg.id)}">
      ${attachHtml}
      <button type="button" class="asst-bubble user${isSelected ? " selected" : ""}" data-act="asst-msg-select" data-msg-id="${esc(msg.id)}" data-proto-id="asst-bubble-${esc(msg.id)}">
        ${quoteHtml}
        <div class="asst-bubble-text">${esc(msg.text)}</div>
        ${msg.edited ? `<span class="asst-edited-tag">Edited</span>` : ""}
      </button>
      ${actionsHtml}
    </div>`;
  }

  return `<div class="asst-msg-wrap alpha" ${msg.screen ? "data-screen-reply" : ""} data-proto-id="asst-msg-${esc(msg.id)}">
    <div class="asst-alpha-row">
      <span class="asst-alpha-mark" aria-hidden="true">${ui.alphaMark()}</span>
      <div class="asst-alpha-col">
        ${stepsHtml}
        <button type="button" class="asst-bubble alpha${isSelected ? " selected" : ""}" data-act="asst-msg-select" data-msg-id="${esc(msg.id)}" data-proto-id="asst-bubble-${esc(msg.id)}">
          ${msg.screen ? esc(msg.text) : renderMarkdown(msg.text)}
        </button>
        ${isReading ? `<div class="asst-reading-bar" data-proto-id="asst-reading-${esc(msg.id)}">${ui.icon("volume", "ico-xs")}<span>Reading aloud</span><button type="button" class="asst-link-btn" data-story="${esc(readingStory)}" data-quint="stop" data-act="asst-msg-stop" data-msg-id="${esc(msg.id)}">Stop</button></div>` : ""}
      </div>
    </div>
    ${actionsHtml}
  </div>`;
}

function chatEmailDraft(A) {
  return A.emailDraftReview?.conversationId === A.conversationId ? A.emailDraftReview : null;
}

function renderEmailDraftReview(A) {
  const d = chatEmailDraft(A);
  if (!d) return "";
  const settled = d.status !== "pending";
  const statusText = d.status === "opened" ? "Opened in Inbox" : d.status === "dismissed" ? "Declined" : "";
  return `<div class="decision-card" data-proto-id="asst-email-draft-card">
    <div class="decision-body">
      <div class="decision-title${settled ? " settled" : ""}">Email draft · ${esc(d.subject)}</div>
      <div class="decision-detail">To: ${esc(d.to)}\n${esc(d.snippet)}${statusText ? `\n${statusText}` : ""}</div>
    </div>
    <div class="decision-footer">
      ${d.status === "pending" ? `
        <button type="button" class="decision-decline-btn" data-act="asst-email-draft-decline" data-proto-id="asst-email-draft-decline">Decline</button>
        ${ui.button({ label: "Open draft", variant: "primary", size: "sm", act: "asst-email-draft-open", id: "asst-email-draft-open" })}
      ` : d.status === "opened" ? `
        ${ui.button({ label: "Open Inbox", variant: "secondary", size: "sm", act: "nav", attrs: { "data-view": "Inbox" }, id: "asst-email-draft-inbox" })}
      ` : ""}
    </div>
  </div>`;
}

function renderNewContactReview(A) {
  const c = A.newContactReview;
  if (!c) return "";
  const settled = c.status !== "pending";
  return `<div class="decision-card" data-proto-id="asst-new-contact-card">
    <div class="decision-body">
      <div class="decision-title${settled ? " settled" : ""}">${c.status === "saved" ? "Contact saved" : c.status === "dismissed" ? "Contact declined" : "New contact"}</div>
      <div class="decision-detail">${esc(c.name)}\n${esc(c.phone)}${c.email ? ` · ${esc(c.email)}` : ""}</div>
    </div>
    ${!settled ? `<div class="decision-footer">
      <button type="button" class="decision-decline-btn" data-act="asst-contact-decline" data-proto-id="asst-contact-decline">Decline</button>
      ${ui.button({ label: "Edit", variant: "secondary", size: "sm", act: "asst-contact-edit", id: "asst-contact-edit" })}
      ${ui.button({ label: "Save", variant: "primary", size: "sm", act: "asst-contact-save", id: "asst-contact-save" })}
    </div>` : ""}
  </div>`;
}

function renderDeviceReview(A) {
  const r = A.deviceReview;
  if (!r) return "";

  if (r.kind === "disambiguation") {
    return `<div class="decision-card" data-proto-id="asst-device-disambig">
      <div class="decision-body">
        <div class="decision-title">Choose a number for ${esc(r.recipient)}</div>
        <div class="decision-detail">${esc(r.body)}</div>
      </div>
      <div class="asst-disambig-list">
        ${(r.candidates || []).map((c, i) => ui.listRow({
          title: esc(c.label),
          detail: esc(c.number),
          trailing: ui.icon("chevronRight", "ico-sm"),
          act: "asst-device-pick-number",
          attrs: { "data-number": c.number },
          id: `asst-device-num-${i}`,
        })).join("")}
      </div>
      <div class="decision-footer">
        <button type="button" class="decision-decline-btn" data-act="asst-device-decline" data-proto-id="asst-device-disambig-decline">Decline</button>
      </div>
    </div>`;
  }

  if (r.kind === "browser_navigate") {
    const settled = r.status !== "pending";
    return `<div class="decision-card" data-proto-id="asst-device-browser-card">
      <div class="decision-body">
        <div class="decision-title${settled ? " settled" : ""}">${r.status === "sent" ? "Opened page" : r.status === "dismissed" ? "Page declined" : "Open page in Browser"}</div>
        <div class="decision-detail mono">${esc(r.url)}</div>
      </div>
      ${!settled ? `<div class="decision-footer">
        <button type="button" class="decision-decline-btn" data-act="asst-device-decline" data-proto-id="asst-device-browser-decline">Decline</button>
        ${ui.button({ label: "Open", variant: "primary", size: "sm", act: "asst-device-approve", id: "asst-device-browser-open" })}
      </div>` : ""}
    </div>`;
  }

  const stateNote = r.status === "sent"
    ? "Sent"
    : r.status === "withdrawn"
      ? "Withdrawn before sending"
      : r.status === "unconfirmed"
        ? "Could not confirm delivery"
        : r.status === "dismissed"
          ? "Declined"
          : "";
  const settled = r.status !== "pending" && r.status !== "unconfirmed";

  return `<div class="decision-card" data-proto-id="asst-device-sms-card">
    <div class="decision-body">
      <div class="decision-title${settled ? " settled" : ""}">Send text to ${esc(r.recipient)}</div>
      <div class="decision-detail">${esc(r.phone)}\n${esc(r.body)}${stateNote ? `\n${stateNote}` : ""}</div>
    </div>
    ${r.status === "pending" ? `<div class="decision-footer">
      <button type="button" class="decision-decline-btn" data-act="asst-device-decline" data-proto-id="asst-device-sms-decline">Decline</button>
      ${ui.button({ label: "Send", variant: "primary", size: "sm", act: "asst-device-approve", id: "asst-device-sms-send" })}
    </div>` : r.status === "unconfirmed" ? `<div class="decision-footer">
      ${ui.button({ label: "Check Messages", variant: "secondary", size: "sm", act: "nav", attrs: { "data-view": "Messages" }, id: "asst-device-sms-check" })}
    </div>` : ""}
  </div>`;
}

function renderRecordingSummaryReview(A) {
  const rs = A.recordingSummaryReview;
  if (!rs) return "";
  const settled = rs.status !== "pending";
  return `<div class="decision-card" data-proto-id="asst-recording-summary-card">
    <div class="decision-body">
      <div class="decision-title${settled ? " settled" : ""}">${rs.status === "saved" ? "Recording summary saved" : rs.status === "dismissed" ? "Recording summary dismissed" : `Recording summary · ${esc(rs.title)}`}</div>
      <div class="decision-detail">${esc(rs.duration)} · ${esc(rs.summary)}</div>
    </div>
    ${!settled ? `<div class="decision-footer">
      <button type="button" class="decision-decline-btn" data-act="asst-rec-decline" data-proto-id="asst-rec-decline">Decline</button>
      ${ui.button({ label: "Review", variant: "primary", size: "sm", act: "asst-rec-open", id: "asst-rec-open" })}
    </div>` : ""}
  </div>`;
}

function renderMapsCard(A) {
  const mc = A.mapsCard;
  if (!mc) return "";
  return `<div class="decision-card asst-place-card" data-proto-id="asst-place-card">
    <div class="decision-body">
      <div class="decision-title">${esc(mc.name)}</div>
      <div class="decision-detail">${esc(mc.address)}\n${esc(mc.distance)} · ★ ${esc(mc.rating)}</div>
    </div>
    <div class="decision-footer">
      ${ui.button({ label: "Open in Maps", variant: "secondary", size: "sm", icon: "maps", act: "nav", attrs: { "data-view": "Maps" }, id: "asst-place-open-maps" })}
    </div>
  </div>`;
}

function renderReplyFailureAndDraftCard(A) {
  const parts = [];
  if (A.replyFailure) {
    const f = A.replyFailure;
    let text = "Alpha could not finish that reply.";
    let actionHtml = ui.button({ label: "Try again", variant: "secondary", size: "sm", act: "asst-retry-failure", id: "asst-failure-retry" });
    let variant = "warn";

    if (f.kind === "OutOfFunds") {
      text = "Alpha Cloud couldn’t authorize this reply.";
      actionHtml = ui.button({ label: "Manage plan", variant: "primary", size: "sm", act: "asst-open-billing", id: "asst-failure-billing" });
    } else if (f.kind === "LimitReached") {
      text = `Rate limit reached. Try again in ${f.waitSec || 30}s.`;
      actionHtml = ui.button({ label: "Try again", variant: "secondary", size: "sm", act: "asst-retry-failure", id: "asst-failure-retry-limit" });
    } else if (f.kind === "NoProvider") {
      text = "No language model provider is configured.";
      actionHtml = ui.button({ label: "Settings", variant: "primary", size: "sm", act: "asst-open-ai-settings", id: "asst-failure-settings" });
    } else if (f.kind === "CutOff") {
      text = "Reply was cut off before finishing.";
      actionHtml = ui.button({ label: "Continue", variant: "secondary", size: "sm", act: "asst-retry-failure", id: "asst-failure-continue" });
    } else if (f.kind === "Offline") {
      text = "Alpha is offline. Reconnect or switch to an on-device model.";
      variant = "destructive";
      actionHtml = ui.button({ label: "Try again", variant: "secondary", size: "sm", act: "asst-retry-failure", id: "asst-failure-offline-retry" });
    }

    parts.push(ui.banner({ variant, text: esc(text), action: actionHtml, id: "asst-reply-failure" }));
  }

  if (A.untoldSteps) {
    parts.push(ui.alert({
      variant: "info",
      text: `<strong>${A.untoldSteps.count} earlier steps not shown.</strong> ${esc(A.untoldSteps.summary)}`,
      id: "asst-untold-steps",
    }));
  }

  if (A.draftCard) {
    const dc = A.draftCard;
    let title = "Saved draft";
    let detail = dc.text || "";
    let actions = "";
    if (dc.kind === "Damaged") {
      title = "Draft could not be restored cleanly";
      actions = [
        ui.button({ label: "Discard", variant: "secondary", size: "sm", act: "asst-draftcard-discard", id: "asst-draft-discard" }),
        ui.button({ label: "Keep a copy", variant: "primary", size: "sm", act: "asst-draftcard-keep", id: "asst-draft-keep" }),
      ].join("");
    } else if (dc.kind === "Unchecked") {
      title = "We could not tell whether this message sent";
      actions = [
        ui.button({ label: "Check again", variant: "secondary", size: "sm", act: "asst-draftcard-check", id: "asst-draft-check" }),
        ui.button({ label: "It was sent", variant: "ghost", size: "sm", act: "asst-draftcard-discard", id: "asst-draft-sent" }),
        ui.button({ label: "Put back in the field", variant: "primary", size: "sm", act: "asst-draftcard-putback", id: "asst-draft-putback" }),
      ].join("");
    } else {
      title = dc.kind === "Unreadable" ? "Draft could not be read" : "Draft was not kept";
      actions = [
        ui.button({ label: "Dismiss", variant: "secondary", size: "sm", act: "asst-draftcard-discard", id: "asst-draft-dismiss" }),
        ui.button({ label: "Try again", variant: "primary", size: "sm", act: "asst-draftcard-putback", id: "asst-draft-try" }),
      ].join("");
    }
    parts.push(`<div class="decision-card" data-proto-id="asst-draft-recovery-card">
      <div class="decision-body">
        <div class="decision-title">${esc(title)}</div>
        ${detail ? `<div class="decision-detail">${esc(detail)}</div>` : ""}
      </div>
      <div class="decision-footer asst-draft-footer">${actions}</div>
    </div>`);
  }

  return parts.join("");
}

/**
 * Voice TalkControls (Matches apps/app/src/voice/TalkControls.tsx):
 * - ZERO visible status words (screen-reader only!)
 * - 18px spinner while phase === "starting", otherwise VoiceWaveform bars
 * - Speaker mute/unmute, Mic mute/unmute, outline Stop (pure cancel), primary Send (arrowUp while Starting/Listening/Transcribing)
 */
function renderVoiceWaveform(V) {
  if (V.phase === "starting") {
    return `<span class="voice-start-spinner" aria-hidden="true"></span>`;
  }
  const heights = [0.35, 0.72, 0.96, 0.55, 0.85, 0.44, 0.68];
  const shift = V.waveTick || 0;
  const paused = V.micMuted && V.phase !== "speaking";
  return `<span class="voice-waveform${paused ? " muted" : ""}${V.phase === "speaking" ? " speaking" : ""}" aria-hidden="true">
    ${heights.map((h, i) => {
      const val = paused ? 0.24 : heights[(i + shift) % heights.length];
      return `<span class="voice-wave-bar" style="transform:scaleY(${val});animation-delay:${i * 90}ms"></span>`;
    }).join("")}
  </span>`;
}

function nativeFill(text) {
  if (!P.nativeSuite) return;
  const command = text.trimStart();
  const prefix = /^(?:please[ ,]+|(?:can|could|would) you (?:please )?)?fill (?:message alpha(?: on the ask alpha sheet)?|((?:message alpha|voice prompt|search messages) in the assistant app)) with(?!\p{L})/iu.exec(command);
  if (!prefix) return;
  const end = prefix[0].length;
  return { app: Boolean(prefix[1]), literal: command[end] === " " ? command.slice(end + 1) : "" };
}

function composerEdit(S, text) {
  const owner = P.reviewOwner(S);
  const conversation = activeConv(S);
  const view = S.view;
  return () => owner?.() && S.view === view && conversation === activeConv(S) && conversation.id === S.assistant.conversationId &&
    S.assistant.draftText === text && S.assistantDetent !== "Bar" && !S.voice.active && !S.dictation.active;
}

function fillComposer(S, el, { app, literal }) {
  const A = S.assistant;
  const split = S.scenario === "split-sheet";
  const field = el.closest(".asst-composer-row")?.querySelector('[data-input="asst-draft"]');
  const edited = A.localEdit?.();
  if (split) A.localEdit = null;
  if (!edited || document.hidden || !field?.isConnected || field.disabled || field.value !== A.draftText ||
      !P.askAlphaDrawn(S) || S.shadeOpen || S.drawerOpen || S.sharePanel || S.confirmDialog ||
      S.account.sheetOpen || S.approvals?.open || S.approvals?.emergencyOpen || S.passwords?.open ||
      A.turnStatus !== "idle" || A.composerMode === "sensitive" ||
      A.deviceReview?.status === "pending" || A.newContactReview?.status === "pending" ||
      A.searchSheet.open || A.chatActionsOpen || A.attachmentSheet.open || A.attachedPhoto || A.mailShareDialog ||
      A.recordingSummaryReview?.sheetOpen || (split ? app : A.attachments.length > 0)) return false;
  const seeScreen = S.sys.privacy.seeScreen;
  if (!app && (!seeScreen || !literal.trim() || (split && (literal.length > 4000 || /[\p{Cc}\p{Zl}\p{Zp}]/u.test(literal))))) return false;
  const next = app ? "" : literal;
  field.value = next;
  if (field.value !== next) {
    field.value = A.draftText;
    return false;
  }
  A.localEdit = null;
  A.draftText = next;
  if (split) return;
  if (S.assistantDetent === "Typing") S.assistantDetent = "Sheet";
  const text = !app ? "Filled Message Alpha." : seeScreen
    ? "Open the Assistant app and ask from there to fill its draft."
    : "Turn on See screen to use the app’s controls.";
  activeConv(S).messages.push({ id: `fill-${Date.now()}`, role: "assistant", text, screen: true, time: "Now" });
}

function agentReady(S) {
  return S.account?.records.agentState === "Ready" && S.assistant.composerMode === "ready";
}

function turnBusy(A) {
  return ["sending", "thinking", "working", "speaking"].includes(A.turnStatus);
}

function stopTalk(S) {
  const { speakerMuted, cloudMode } = S.voice;
  S.voice = { ...defaultVoiceState(), speakerMuted, cloudMode };
}

function talkCurrent(S) {
  if (!S.voice.active) return false;
  if (agentReady(S) && S.voice.conversation === activeConv(S)) return true;
  stopTalk(S);
  return false;
}

function sendVoiceTurn(S) {
  const V = S.voice;
  if (!talkCurrent(S) || V.phase !== "listening" || V.micMuted || !V.interimUser.trim()) return false;
  const local = nativeFill(V.interimUser);
  if (V.draftOnly || (S.scenario === "split-sheet" && local && !local.app)) {
    stopTalk(S);
    if (!S.assistant.draftText && !S.assistant.attachments.length) {
      S.assistant.draftText = local ? V.interimUser : V.interimUser.trim();
      S.assistantDetent = "Sheet";
    }
    return;
  }
  if (S.scenario !== "split-sheet" && local) {
    V.interimUser = "";
    return;
  }
  const conv = activeConv(S);
  conv.messages.push({ id: `m-v-${Date.now()}`, role: "user", text: V.interimUser.trim(), time: "Now" });
  V.replyChat = conv.id;
  V.preparedView = S.scenario === "voice-open" && V.interimUser === "Open Messages" ? "Messages" : null;
  V.interimUser = "";
  V.phase = V.preparedView ? "speaking" : "processing";
  V.interimAlpha = V.preparedView ? "Sure." : "";
  V.phaseTicks = V.preparedView ? 1 : 0;
}

function advanceVoiceReply(S, ctx) {
  if (!talkCurrent(S)) return;
  const V = S.voice;
  const conv = activeConv(S);
  V.phaseTicks = 0;
  if (V.replyChat === conv.id && V.phase === "processing") {
    V.phase = "speaking";
    V.interimAlpha = "Your **Design review with Maya** starts at 10:30 AM. Want me to join 5 minutes early?";
    return;
  }
  const view = V.replyChat === conv.id && S.view === "Home" ? V.preparedView : null;
  if (V.replyChat === conv.id && V.interimAlpha) {
    const text = V.preparedView ? `Opening ${V.preparedView}.` : V.interimAlpha;
    conv.messages.push({ id: `m-va-${Date.now()}`, role: "assistant", text, time: "Now" });
  }
  V.interimAlpha = "";
  V.preparedView = null;
  V.replyChat = null;
  V.phase = "listening";
  if (view) ctx.navTo(view);
}

function renderTalkControls(S, compact = false) {
  const V = S.voice;
  const connecting = V.phase === "starting";
  const showSend = connecting || V.phase === "listening" || V.phase === "transcribing";
  const canSend = V.phase === "listening" && !V.micMuted;
  const canMute = !connecting && V.phase !== "stopping";
  const srStatus = connecting
    ? "Connecting to voice"
    : V.phase === "transcribing"
      ? "Transcribing"
      : V.phase === "speaking"
        ? "Speaking"
        : V.phase === "processing"
          ? "Thinking"
          : V.micMuted
            ? "Microphone muted"
            : "Listening";

  const micLabel = connecting
    ? "Microphone status unconfirmed"
    : V.micMuted
      ? "Unmute microphone"
      : "Mute microphone";

  const speakerBtn = (id) => `<button type="button" class="icon-btn${compact ? "" : " secondary"}" data-act="voice-toggle-speaker" data-story='spec/app/voice/index.md, "Story: Mute, interrupt and stop"' data-quint="setSpeakerMuted" aria-label="${V.speakerMuted ? "Unmute speaker" : "Mute speaker"}" aria-pressed="${V.speakerMuted}"${connecting ? " disabled" : ""} data-proto-id="${id}">
        ${ui.icon(V.speakerMuted ? "volumeX" : "volume")}
      </button>`;

  const micBtn = (id) => `<button type="button" class="icon-btn${compact ? "" : " secondary"}" data-act="voice-toggle-mic" data-story='spec/app/voice/index.md, "Story: Mute, interrupt and stop"' data-quint="${V.micMuted ? "unmute" : "mute"}" aria-label="${micLabel}" aria-pressed="${connecting ? "mixed" : V.micMuted}"${!canMute ? " disabled" : ""} data-proto-id="${id}">
        ${ui.icon(V.micMuted ? "micOff" : "mic")}
      </button>`;

  const stopBtn = (id) => `<button type="button" class="icon-btn outline voice-stop-btn" data-act="voice-stop" data-story='spec/app/voice/index.md, "Story: Mute, interrupt and stop"' data-quint="stop" aria-label="Stop voice conversation" data-proto-id="${id}">
        ${P.voiceStopIcon("ico")}
      </button>`;

  const voiceAction = V.draftOnly
    ? `data-story='spec/app/voice/index.md, "Story: Go where the conversation takes me"' data-quint="handoffDraftOnly" aria-label="Review voice draft"`
    : `data-story='spec/app/voice/index.md, "Story: Hold a spoken conversation"' data-quint="sendTurn" aria-label="Send voice message"`;
  const sendBtn = (id) => showSend
    ? `<button type="button" class="icon-btn primary voice-send-btn" data-act="voice-send" ${voiceAction}${!canSend ? " disabled" : ""} data-proto-id="${id}">
        ${ui.icon(V.draftOnly ? "pencil" : "arrowUp")}
      </button>`
    : "";

  if (compact) {
    return `<div class="voice-bar-pill" role="region" aria-label="Voice conversation" data-alpha-pill-voice="" data-proto-id="voice-compact-bar">
      <span class="sr-only" role="status" aria-live="polite">${esc(srStatus)}</span>
      <button type="button" class="voice-wave-hit" data-act="asst-open-sheet" aria-label="Open conversation" data-proto-id="voice-compact-expand">
        ${renderVoiceWaveform(V)}
      </button>
      ${speakerBtn("voice-compact-speaker")}
      ${micBtn("voice-compact-mic")}
      ${stopBtn("voice-compact-stop")}
      ${sendBtn("asst-voice-pill-send")}
    </div>`;
  }

  return `<div class="talk-controls" role="region" aria-label="Voice conversation" data-proto-id="voice-talk-controls">
    <span class="sr-only" role="status" aria-label="Voice conversation status" aria-live="polite">${esc(srStatus)}</span>
    <button type="button" class="voice-wave-slot" data-act="voice-simulate-turn" aria-label="Voice activity" data-proto-id="voice-wave-slot">
      ${renderVoiceWaveform(V)}
    </button>
    <div class="talk-controls-actions">
      ${speakerBtn("voice-speaker-btn")}
      ${micBtn("voice-mic-btn")}
      ${stopBtn("voice-stop-btn")}
      ${sendBtn("asst-voice-send")}
    </div>
  </div>`;
}

/** Inline DictationControls (Matches apps/app/src/voice/DictationControls.tsx) */
function renderDictationControls(S) {
  const D = S.dictation;
  if (D.stage === "review") {
    return `<div class="dictation-panel review" data-proto-id="dictation-review-panel">
      <div class="dictation-review-head">
        <span class="dictation-review-title">Review dictation</span>
        <button type="button" class="icon-btn" data-act="dictation-discard" aria-label="Discard transcription" data-proto-id="dictation-review-discard">${ui.icon("trash", "ico-sm")}</button>
      </div>
      <textarea class="field dictation-review-input" data-input="dictation-text" data-proto-id="dictation-review-textarea" aria-label="Transcribed text">${esc(D.text)}</textarea>
      <div class="dictation-review-actions">
        ${ui.button({
          label: D.playingAudio ? "Stop audio" : "Listen to transcript",
          variant: "secondary",
          size: "sm",
          icon: D.playingAudio ? "square" : "play",
          act: "dictation-toggle-audio",
          id: "dictation-listen-btn",
        })}
        ${ui.button({ label: "Record again", variant: "ghost", size: "sm", act: "dictation-restart", id: "dictation-again-btn" })}
        ${ui.button({ label: "Use in draft", variant: "primary", size: "sm", act: "dictation-use", id: "dictation-use-btn" })}
      </div>
    </div>`;
  }

  const isRec = D.stage === "recording";
  const isTrans = D.stage === "transcribing";
  // 44-bar activity strip matching DictationControls.tsx
  const bars = Array.from({ length: 44 }, (_, i) => {
    const h = isRec
      ? 22 + ((i * 37 + D.seconds * 19) % 72)
      : isTrans
        ? 30 + ((i * 17) % 34)
        : 18;
    return `<span class="dictation-bar${isRec ? " live" : ""}" style="height:${h}%"></span>`;
  }).join("");

  return `<div class="dictation-panel" data-proto-id="dictation-panel">
    <div class="dictation-top">
      <span class="dictation-clock tabular" data-proto-id="dictation-clock">${esc(fmtTime(D.seconds))}</span>
      <span class="dictation-stage-meta">${isTrans ? "Transcribing…" : isRec ? "Recording" : D.stage === "recorded" ? "Recorded" : "Ready"}</span>
      <div class="dictation-top-actions">
        <button type="button" class="icon-btn" data-act="dictation-switch-kb" aria-label="Switch to keyboard" data-proto-id="dictation-kb-btn">${ui.icon("keyboard", "ico-sm")}</button>
        <button type="button" class="icon-btn" data-act="dictation-discard" aria-label="Discard transcription" data-proto-id="dictation-discard-btn">${ui.icon("trash", "ico-sm")}</button>
      </div>
    </div>
    <div class="dictation-strip" aria-hidden="true" data-proto-id="dictation-strip">${bars}</div>
    <div class="dictation-bottom">
      <button type="button" class="dictation-type-btn" data-act="dictation-switch-kb" data-proto-id="dictation-type-fallback">Type</button>
      ${isRec ? `
        ${ui.button({ label: "Finish", variant: "primary", size: "sm", icon: "check", act: "dictation-finish", id: "dictation-finish-btn" })}
      ` : isTrans ? `
        <span class="spinner" aria-label="Transcribing"></span>
      ` : `
        ${ui.button({ label: "Start", variant: "primary", size: "sm", icon: "mic", act: "dictation-start-rec", id: "dictation-start-btn" })}
      `}
    </div>
  </div>`;
}

function renderComposerAction(S) {
  const A = S.assistant;
  const canSend = (A.draftText || "").trim().length > 0 || A.attachments.length > 0;
  const busy = turnBusy(A);
  const local = !busy && nativeFill(A.draftText)
    ? ` data-story='spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"' data-quint="nativeDraftFillAllowed"` : "";
  if (canSend || busy) return `
    <button type="button" class="icon-btn primary" data-act="${busy ? "asst-stop-turn" : "asst-send"}" aria-label="${busy ? "Stop reply" : "Send"}" data-proto-id="asst-send-btn"${local}${busy || agentReady(S) ? "" : " disabled"}>
      ${busy ? P.voiceStopIcon("ico-sm") : ui.icon("arrowUp")}
    </button>`;
  if (S.scenario === "dictation") return ui.iconBtn({
    icon: "mic", ariaLabel: "Dictate message", act: "dictation-open", id: "asst-dictation-btn",
    attrs: { "data-story": 'spec/app/voice/index.md, "Story: Dictate into a field"', "data-quint": "openRecorder" },
  });
  return ui.iconBtn({ icon: "mic", ariaLabel: "Talk to Alpha", act: "voice-start", id: "asst-talk-btn", disabled: !agentReady(S) });
}

function chatActionsButton() {
  return ui.iconBtn({ icon: "plus", ariaLabel: "Chat actions", act: "asst-actions-open", id: "asst-plus-btn" });
}

function renderComposerFooter(S) {
  const A = S.assistant;
  if (S.voice.active) return renderTalkControls(S, false);
  if (S.dictation.active) return renderDictationControls(S);

  const awayNotice = S.account?.records.agentState !== "Ready"
    ? `<div class="asst-composer-note" role="status" data-proto-id="asst-composer-unavailable">${ui.icon("wifiOff", "ico-xs")}<span>Alpha is unavailable. You can still edit your draft.</span></div>`
    : A.composerMode === "away"
    ? `<div class="asst-composer-note" data-proto-id="asst-composer-away">${ui.icon("wifiOff", "ico-xs")}<span>Assistant is away — replies resume when connected.</span></div>`
    : A.composerMode === "sensitive"
      ? `<div class="asst-composer-note" data-proto-id="asst-composer-sensitive">${ui.icon("lock", "ico-xs")}<span>Private screen — page content is not shared with Alpha.</span></div>`
      : "";

  const quoteBar = A.quotedMessage
    ? `<div class="asst-composer-context" data-proto-id="asst-quote-bar">
        <span class="asst-composer-context-text"><strong>Replying to ${esc(A.quotedMessage.author)}:</strong> ${esc(A.quotedMessage.text)}</span>
        <button type="button" class="icon-btn asst-ctx-close" data-act="asst-clear-quote" aria-label="Clear quote" data-proto-id="asst-quote-clear">${ui.icon("x", "ico-xs")}</button>
      </div>`
    : "";

  const editBar = A.editingMessageId
    ? `<div class="asst-composer-context" data-proto-id="asst-edit-bar">
        <span class="asst-composer-context-text"><strong>Editing message</strong></span>
        <button type="button" class="icon-btn asst-ctx-close" data-act="asst-cancel-edit" aria-label="Cancel edit" data-proto-id="asst-edit-cancel">${ui.icon("x", "ico-xs")}</button>
      </div>`
    : "";

  const attachStrip = A.attachments.length > 0
    ? `<div class="asst-attach-strip" data-proto-id="asst-attach-strip">
        ${A.attachments.map((att) => ui.chip({
          label: att.label,
          icon: att.kind === "image" ? "photos" : att.kind === "mail" ? "inbox" : att.kind === "transcript" ? "audioLines" : att.kind === "page" ? "browser" : att.kind === "shown" ? "eye" : "paperclip",
          clearAct: "asst-remove-attach",
          clearAttrs: { "data-attach-id": att.id },
          id: `asst-attach-${att.id}`,
        }) + previewButton(att)).join("")}
      </div>`
    : "";

  return `<div class="asst-composer-wrap" data-proto-id="asst-composer">
    ${awayNotice}
    ${quoteBar}
    ${editBar}
    ${attachStrip}
    <div class="asst-composer-row">
      ${chatActionsButton()}
      <input type="text" class="asst-composer-input" placeholder="${S.assistantDetent === "Typing" ? "Ask Alpha" : "Message Alpha"}" value="${esc(A.draftText || "")}" data-input="asst-draft" data-enter="asst-send" data-proto-id="asst-composer-input" aria-label="Ask Alpha" />
      ${renderComposerAction(S)}
    </div>
  </div>`;
}

function renderChatActionsSheet(S) {
  if (!S.assistant.chatActionsOpen) return "";
  const rows = [
    ui.listRow({
      title: "Attach media",
      detail: "Photos and files on this phone",
      leading: `<span class="list-row-icon">${ui.icon("paperclip")}</span>`,
      trailing: ui.icon("chevronRight", "ico-sm"),
      act: "asst-attach-open",
      id: "asst-act-attach-media",
    }),
    ui.listRow({
      title: "Search chat",
      detail: "Find messages across conversations",
      leading: `<span class="list-row-icon">${ui.icon("search")}</span>`,
      trailing: ui.icon("chevronRight", "ico-sm"),
      act: "asst-search-open",
      id: "asst-act-search-chat",
    }),
  ];

  return ui.sheet({
    id: "asst-chat-actions-sheet",
    title: "Chat actions",
    body: ui.listGroup({ rows, id: "asst-chat-actions-list" }),
    closeAct: "asst-actions-close",
    scrimAct: "asst-actions-close",
    aboveDock: false,
  });
}

function renderAttachmentSourcesSheet(S) {
  const AT = S.assistant.attachmentSheet;
  if (!AT.open) return "";

  const perm = AT.permission[AT.tab] || "granted";
  const q = (AT.query || "").trim().toLowerCase();
  const selected = new Set(AT.selectedIds);

  let contentHtml = "";
  if (perm !== "granted") {
    contentHtml = ui.emptyState({
      icon: AT.tab === "Photos" ? "photos" : "files",
      title: AT.tab === "Photos" ? "Photos access needed" : "Files access needed",
      detail: perm === "denied"
        ? `Allow ${AT.tab.toLowerCase()} in settings to attach items here.`
        : `Allow Alpha to browse your ${AT.tab.toLowerCase()} for this message.`,
      action: `<div class="asst-perm-actions">
        ${ui.button({
          label: perm === "denied" ? `Open ${AT.tab.toLowerCase()} settings` : `Allow ${AT.tab.toLowerCase()} access`,
          variant: "primary",
          size: "sm",
          act: "asst-attach-grant-perm",
          id: "asst-attach-perm-btn",
        })}
        ${ui.button({
          label: AT.tab === "Photos" ? "Choose photos" : "Choose files",
          variant: "secondary",
          size: "sm",
          act: "asst-attach-system-pick",
          id: "asst-attach-syspick-btn",
        })}
      </div>`,
      id: "asst-attach-perm-empty",
    });
  } else if (AT.status === "loading") {
    contentHtml = ui.loadingSkeleton({ rows: 4, id: "asst-attach-loading" });
  } else if (AT.status === "error") {
    contentHtml = ui.emptyState({
      icon: "alertCircle",
      title: `Could not read ${AT.tab.toLowerCase()}`,
      detail: "Try again or use the system picker.",
      action: ui.button({ label: "Try again", variant: "secondary", size: "sm", act: "asst-attach-retry", id: "asst-attach-retry" }),
      id: "asst-attach-error",
    });
  } else if (AT.tab === "Photos") {
    const photos = SAMPLE_PHOTOS.filter((p) => !q || p.label.toLowerCase().includes(q));
    if (photos.length === 0) {
      contentHtml = ui.emptyState({ icon: "photos", title: "No photos", detail: "Try another search.", id: "asst-photos-empty" });
    } else {
      contentHtml = `<div class="attach-photo-grid" data-proto-id="asst-attach-photo-grid">
        ${photos.map((p) => {
          const isSel = selected.has(p.id);
          return `<div class="attach-photo-tile${isSel ? " selected" : ""}" data-proto-id="attach-photo-${esc(p.id)}">
            <button type="button" class="attach-photo-select" data-act="asst-attach-toggle" data-item-id="${esc(p.id)}" aria-pressed="${isSel}" aria-label="${esc(p.label)}" data-proto-id="attach-photo-pick-${esc(p.id)}">
              ${photoThumbSvg(p)}
              <span class="attach-photo-check${isSel ? " on" : ""}" aria-hidden="true">${isSel ? ui.icon("check", "ico-xs") : ""}</span>
            </button>
            <button type="button" class="attach-photo-zoom" data-act="asst-attach-preview" data-photo-id="${esc(p.id)}" aria-label="Preview ${esc(p.label)}" data-proto-id="attach-photo-zoom-${esc(p.id)}">${ui.icon("eye", "ico-xs")}</button>
          </div>`;
        }).join("")}
      </div>
      ${AT.truncated ? `<div class="attach-more-row">${ui.button({ label: "More", variant: "secondary", size: "sm", act: "asst-attach-more", id: "asst-attach-more-btn" })}</div>` : ""}`;
    }
  } else {
    const vol = SAMPLE_FILES[AT.volume] || SAMPLE_FILES["Internal storage"];
    const entries = (vol[AT.folder] || []).filter((f) => !q || f.name.toLowerCase().includes(q));
    const navBar = `<div class="attach-files-nav" data-proto-id="asst-files-nav">
      <div class="attach-volumes">
        ${Object.keys(SAMPLE_FILES).map((vName) => ui.chip({
          label: vName,
          active: AT.volume === vName,
          act: "asst-attach-volume",
          attrs: { "data-volume": vName },
          id: `asst-vol-${vName.toLowerCase().replace(/\s+/g, "-")}`,
        })).join("")}
      </div>
      ${AT.folder !== "Root" ? `<button type="button" class="btn btn-sm btn-ghost" data-act="asst-attach-folder-up" data-proto-id="asst-files-up">${ui.icon("chevronLeft", "ico-xs")}Up from ${esc(AT.folder)}</button>` : ""}
    </div>`;

    if (entries.length === 0) {
      contentHtml = navBar + ui.emptyState({ icon: "files", title: "No files", detail: "Nothing in this folder.", id: "asst-files-empty" });
    } else {
      contentHtml = navBar + ui.listGroup({
        id: "asst-attach-files-list",
        rows: entries.map((f) => {
          const isSel = selected.has(f.id);
          return ui.listRow({
            title: esc(f.name),
            detail: esc(f.meta),
            leading: `<span class="list-row-icon">${ui.icon(f.kind === "folder" ? "files" : "fileText")}</span>`,
            trailing: f.kind === "folder"
              ? ui.icon("chevronRight", "ico-sm")
              : `<span class="attach-check-pill${isSel ? " on" : ""}">${isSel ? ui.icon("check", "ico-xs") : ""}</span>`,
            act: f.kind === "folder" ? "asst-attach-open-folder" : "asst-attach-toggle",
            attrs: f.kind === "folder" ? { "data-folder": f.name } : { "data-item-id": f.id },
            selected: isSel,
            id: `attach-file-${f.id}`,
          });
        }),
      });
    }
  }

  let previewHtml = "";
  if (AT.previewPhotoId) {
    const ph = SAMPLE_PHOTOS.find((p) => p.id === AT.previewPhotoId);
    if (ph) {
      const isSel = selected.has(ph.id);
      previewHtml = `<div class="attach-preview-overlay" role="dialog" aria-modal="true" aria-label="${esc(ph.label)}" data-proto-id="asst-photo-preview">
        <div class="attach-preview-head">
          ${ui.iconBtn({ icon: "chevronLeft", ariaLabel: "Back to photos", act: "asst-attach-preview-close", id: "asst-preview-back" })}
          <div class="attach-preview-meta">
            <strong>${esc(ph.label)}</strong>
            <span>${esc(ph.date)}</span>
          </div>
          ${ui.button({
            label: isSel ? "Selected" : "Select",
            variant: isSel ? "secondary" : "primary",
            size: "sm",
            act: "asst-attach-toggle",
            attrs: { "data-item-id": ph.id },
            id: "asst-preview-select",
          })}
        </div>
        <div class="attach-preview-stage">${photoThumbSvg(ph)}</div>
      </div>`;
    }
  }

  const count = AT.selectedIds.length;
  return ui.sheet({
    id: "asst-attachment-sources-sheet",
    title: "Attach media",
    body: `<div class="attach-sources-body">
      ${ui.tabs({
        items: [["Photos", "Photos", "photos"], ["Files", "Files", "files"]],
        active: AT.tab,
        act: "asst-attach-tab",
        id: "asst-attach-tabs",
      })}
      <div class="search-wrap attach-search">
        <span class="search-ico" aria-hidden="true">${ui.icon("search", "ico-sm")}</span>
        <input type="search" class="search-input" placeholder="Search ${esc(AT.tab.toLowerCase())}" value="${esc(AT.query)}" data-input="asst-attach-search" data-proto-id="asst-attach-search-input" aria-label="Search media" />
      </div>
      <div class="attach-scroll">${contentHtml}</div>
    </div>${previewHtml}`,
    actions: [
      count > 0
        ? ui.button({ label: "Clear", variant: "secondary", size: "sm", act: "asst-attach-clear", id: "asst-attach-clear-btn" })
        : ui.button({ label: AT.tab === "Photos" ? "Choose photos" : "Choose files", variant: "secondary", size: "sm", act: "asst-attach-system-pick", id: "asst-attach-choose-btn" }),
      ui.button({
        label: count > 0 ? `Attach (${count})` : "Attach",
        variant: "primary",
        size: "sm",
        act: "asst-attach-commit",
        disabled: count === 0,
        id: "asst-attach-commit-btn",
      }),
    ].join(""),
    closeAct: "asst-attach-close",
    scrimAct: "asst-attach-close",
    aboveDock: false,
  });
}

function renderSearchSheet(S) {
  const SS = S.assistant.searchSheet;
  if (!SS.open) return "";
  const busy = turnBusy(S.assistant);
  const q = (SS.query || "").trim().toLowerCase();

  let bodyInner = "";
  if (busy) {
    bodyInner = ui.alert({
      variant: "info",
      text: "Wait for Alpha to finish replying before switching conversations.",
      id: "asst-search-busy",
    });
  } else if (SS.status === "loading") {
    bodyInner = ui.loadingSkeleton({ rows: 3, id: "asst-search-loading" });
  } else if (SS.status === "failed") {
    bodyInner = ui.emptyState({
      icon: "alertCircle",
      title: "Could not search chats",
      detail: "Try again in a moment.",
      action: ui.button({ label: "Try again", variant: "secondary", size: "sm", act: "asst-search-retry", id: "asst-search-retry" }),
      id: "asst-search-error",
    });
  } else {
    const hits = [];
    for (const c of S.assistant.conversations) {
      for (const m of c.messages) {
        if (!q || c.title.toLowerCase().includes(q) || m.text.toLowerCase().includes(q)) {
          hits.push({ convId: c.id, convTitle: c.title, msgId: m.id, snippet: m.text.replace(/\n+/g, " "), time: m.time });
        }
      }
    }
    const visible = hits.slice(0, SS.limit);
    if (visible.length === 0) {
      bodyInner = ui.emptyState({ icon: "search", title: "No matches", detail: `Nothing matched "${SS.query}".`, id: "asst-search-empty" });
    } else {
      bodyInner = ui.listGroup({
        id: "asst-search-results",
        rows: visible.map((h, i) => ui.listRow({
          title: esc(h.convTitle),
          detail: esc(h.snippet),
          trailing: `<span class="asst-search-time">${esc(h.time)}</span>`,
          act: "asst-search-jump",
          attrs: { "data-conv-id": h.convId },
          id: `asst-search-hit-${i}`,
        })),
      }) + (hits.length > SS.limit
        ? `<div class="attach-more-row">${ui.button({ label: "Load more", variant: "secondary", size: "sm", act: "asst-search-more", id: "asst-search-more" })}</div>`
        : "");
    }
  }

  return ui.sheet({
    id: "asst-search-sheet",
    title: "Search chat",
    body: `<div class="asst-search-body">
      <div class="search-wrap attach-search">
        <span class="search-ico" aria-hidden="true">${ui.icon("search", "ico-sm")}</span>
        <input type="search" class="search-input" placeholder="Search conversations" value="${esc(SS.query)}" data-input="asst-search-query" data-proto-id="asst-search-input" aria-label="Search conversations" />
      </div>
      ${bodyInner}
    </div>`,
    closeAct: "asst-search-close",
    scrimAct: "asst-search-close",
    aboveDock: false,
  });
}

function renderRecordingSummarySheet(S) {
  const rs = S.assistant.recordingSummaryReview;
  if (!rs || !rs.sheetOpen) return "";
  return ui.sheet({
    id: "asst-rec-summary-sheet",
    title: "Review recording summary",
    description: `${rs.title} · ${rs.duration}`,
    body: `<div class="asst-rec-form">
      <label class="asst-field-label" for="rec-summary-input">Summary</label>
      <textarea id="rec-summary-input" class="field" data-input="asst-rec-summary" data-proto-id="asst-rec-summary-input">${esc(rs.summary)}</textarea>
      <label class="asst-field-label" for="rec-actions-input">Action items (one per line)</label>
      <textarea id="rec-actions-input" class="field" data-input="asst-rec-items" data-proto-id="asst-rec-items-input">${esc((rs.actionItems || []).join("\n"))}</textarea>
    </div>`,
    actions: [
      ui.button({ label: "Decline", variant: "secondary", act: "asst-rec-decline", id: "asst-rec-sheet-decline" }),
      ui.button({ label: "Save to Notes", variant: "primary", act: "asst-rec-save", id: "asst-rec-sheet-save" }),
    ].join(""),
    closeAct: "asst-rec-close",
    scrimAct: "asst-rec-close",
    aboveDock: false,
  });
}

function focusComposer(ctx) {
  ctx.render();
  document.querySelector('[data-input="asst-draft"]')?.focus();
  return false;
}

function offerMailReview(S, ctx, expectedId) {
  const mail = P.selectedInboxMail(S);
  if (!mail || (expectedId && mail.id !== expectedId)) {
    ctx.showToast("Open an email first");
    return;
  }
  S.assistant.mailShareDialog = mail;
  if (S.assistantDetent !== "Full") S.assistantDetent = "Sheet";
}

function mailStillOpen(S, reviewed) {
  const current = P.selectedInboxMail(S);
  return current && Object.keys(reviewed).every((key) => reviewed[key] === current[key]);
}

function renderMailShareDialog(S) {
  const m = S.assistant.mailShareDialog;
  if (!m) return "";
  return ui.dialog({
    id: "asst-mail-share-dialog",
    title: "Share this email with Alpha?",
    description: m.subject,
    body: `<div data-screen-withheld style="max-height:35vh;overflow:auto;white-space:pre-wrap;overflow-wrap:anywhere">${esc(m.sender)}\n${esc(m.to)}\n\n${esc(m.body)}</div>`,
    scrimAct: "asst-mail-share-cancel",
    actions: [
      ui.button({ label: "Don't share", variant: "secondary", act: "asst-mail-share-cancel", id: "asst-mail-share-no" }),
      ui.button({ label: "Add to chat", variant: "primary", act: "asst-mail-share-confirm", id: "asst-mail-share-yes" }),
    ].join(""),
  });
}

function inlineReviews(ctx) {
  return [
    ctx.slot("assistant/calendar"),
    ctx.slot("assistant/contacts"),
    ctx.slot("assistant/availability"),
    ctx.slot("assistant/messaging"),
  ].filter(Boolean).join("");
}

function offeredQuestion(S, reviews) {
  const A = S.assistant;
  const chat = activeConv(S);
  const last = chat?.messages.at(-1);
  if (!last?.question?.name || last.role !== "assistant" || chat.id !== A.conversationId ||
      A.answered.has(last.question.name) || chat.messages.at(-2)?.edited ||
      last.question.options.some(option => nativeFill(option.value ?? option.label)) ||
      !S.account.signedIn || S.account.profileStatus !== "ready" || S.account.records.agentState !== "Ready" ||
      S.account.signIn.step !== "Closed" || S.account.sheetOpen || S.shadeOpen || S.drawerOpen || S.sharePanel ||
      S.confirmDialog || S.approvals?.open || S.approvals?.emergencyOpen || S.passwords?.open ||
      !P.askAlphaDrawn(S) || !["Sheet", "Full"].includes(S.assistantDetent) ||
      A.composerMode !== "ready" || A.turnStatus !== "idle" || A.replyFailure || A.draftCard ||
      A.attachments.length || A.attachmentSheet.open || A.attachedPhoto || A.mailShareDialog ||
      A.searchSheet.open || A.chatActionsOpen || A.selectedMessageId || A.editingMessageId || A.quotedMessage ||
      S.voice.active || S.dictation.active || A.readingMessageId || reviews ||
      [chatEmailDraft(A), A.newContactReview, A.deviceReview, A.recordingSummaryReview].some(r => r?.status === "pending")) return;
  return last;
}

function renderQuestion(S, reviews) {
  const last = offeredQuestion(S, reviews);
  if (!last) return "";
  const buttons = last.question.options.map(({ label }, i) => ui.button({
    label, variant: i ? "outline" : "primary", act: "asst-answer-question", id: `asst-choice-${i}`,
    disabled: Boolean(S.assistant.draftText),
    attrs: {
      "data-story": `spec/app/assistant/chats.md, "Story: Act on Alpha's newest answer"`, "data-quint": "answerQuestion",
      "data-conv-id": S.assistant.conversationId, "data-msg-id": last.id, "data-option": i,
    },
  }));
  return `<div class="asst-actions-row" role="group" aria-label="Answer Alpha" data-screen-withheld data-proto-id="asst-choices">${buttons.join("")}</div>`;
}

function renderAssistantSlot(S, ctx) {
  if (S.voice.active) talkCurrent(S);
  const A = S.assistant;
  const V = S.voice;
  const detent = S.assistantDetent || "Bar";
  if (A.localEdit && !A.localEdit()) A.localEdit = null;

  // 1. Bar detent (collapsed): either Voice compact pill, Dock compact pill (in non-Home/Browser/Comms apps), or Full Ask Alpha dock bar
  if (detent === "Bar") {
    const overOwnBar = P.COMMS_VIEWS.has(S.view);
    if (V.active) {
      return `<div class="asst-dock-shell${overOwnBar ? " over-own-bar" : ""}" data-proto-id="asst-dock-voice">${renderTalkControls(S, true)}</div>`;
    }
    if (overOwnBar && !P.nativeSuite) return "";
    if (S.stow === "Stowed" || (overOwnBar && S.stow !== "Shown")) {
      return `<div class="asst-stowed-wrap${overOwnBar ? " over-own-bar" : ""}" data-swipe-up-act="asst-raise" data-proto-id="asst-stowed-pill">
        <button type="button" class="asst-stowed-pill" data-act="asst-show-pill" aria-label="Show Ask Alpha" data-proto-id="asst-stowed-show"></button>
      </div>`;
    }
    if (S.dockPill) {
      return `<div class="asst-dock-pill-wrap${overOwnBar ? " over-own-bar" : ""}" data-swipe-down-act="asst-stow" data-proto-id="asst-dock-pill">
        <div class="asst-dock-pill">
          <button type="button" class="asst-pill-mark" data-act="asst-open-sheet" aria-label="Open Ask Alpha" data-proto-id="asst-pill-open">${ui.alphaMark()}</button>
          <button type="button" class="asst-pill-type" data-act="asst-open-typing" data-proto-id="asst-pill-type">Type</button>
          <button type="button" class="icon-btn asst-pill-mic" data-act="voice-start" aria-label="Talk to Alpha" data-proto-id="asst-pill-mic"${agentReady(S) && !turnBusy(A) ? "" : " disabled"}>${ui.icon("mic", "ico-sm")}</button>
        </div>
      </div>`;
    }
    return `<div class="asst-dock-shell" data-swipe-down-act="asst-stow" data-proto-id="asst-dock-bar">
      <div class="asst-dock-bar">
        <button type="button" class="asst-dock-mark" data-act="asst-open-sheet" aria-label="Open Ask Alpha" data-proto-id="asst-dock-mark">${ui.alphaMark()}</button>
        ${chatActionsButton()}
        <button type="button" class="asst-dock-prompt" data-act="asst-open-typing" data-proto-id="asst-dock-prompt">Ask Alpha…</button>
        <button type="button" class="icon-btn asst-dock-talk" data-act="voice-start" aria-label="Talk to Alpha" data-proto-id="asst-dock-talk"${agentReady(S) && !turnBusy(A) ? "" : " disabled"}>${ui.icon("mic")}</button>
      </div>
    </div>`;
  }

  // 2. Typing detent (raised composer without full transcript sheet)
  if (detent === "Typing") {
    return `<div class="asst-typing-scrim" data-act="asst-minimize" data-proto-id="asst-typing-scrim">
      <div class="asst-typing-bar" data-stop="1" data-proto-id="asst-typing-bar">
        <div class="asst-typing-head">
          <button type="button" class="asst-chip-btn" data-act="asst-open-sheet" data-proto-id="asst-typing-expand">
            <span class="asst-mini-mark">${ui.alphaMark()}</span>
            <span>Open conversation</span>
          </button>
          ${ui.iconBtn({ icon: "chevronDown", ariaLabel: "Minimize Ask Alpha", act: "asst-minimize", id: "asst-typing-min" })}
        </div>
        ${renderComposerFooter(S)}
      </div>
    </div>
    ${renderChatActionsSheet(S)}
    ${renderAttachmentSourcesSheet(S)}
    ${renderSearchSheet(S)}
    ${renderMailShareDialog(S)}${renderAttachedPhoto(S)}`;
  }

  // 3. Sheet or Full detent
  const isFull = detent === "Full";
  const entry = isFull && A.invocation?.view === S.view ? A.invocation : null;
  const conv = activeConv(S);
  const contextLabel = A.composerMode === "sensitive" ? "Private" : (S.view === "Home" ? "Home" : S.view);
  const contextIcon = A.composerMode === "sensitive" ? "lock" : (P.VIEWS[S.view] ? P.VIEWS[S.view].icon : "");

  const peerSlots = inlineReviews(ctx);

  const voiceInterimHtml = V.active && (V.interimUser || V.interimAlpha || V.phase === "processing")
    ? `<div class="asst-voice-interim-group" data-proto-id="asst-voice-interim">
        ${V.interimUser ? `<div class="asst-msg-wrap user"><div class="asst-bubble user interim"><div class="asst-bubble-text">${esc(V.interimUser)}</div><span class="asst-interim-note">${V.draftOnly ? "First part unclear. Review before sending." : "Heard so far, not sent"}</span></div></div>` : ""}
        ${V.phase === "processing" ? `<div class="asst-msg-wrap alpha"><div class="asst-alpha-row"><span class="asst-alpha-mark" aria-hidden="true">${ui.alphaMark()}</span><div class="asst-working-dots" aria-label="Alpha is thinking"><span></span><span></span><span></span></div></div></div>` : ""}
        ${V.interimAlpha ? `<div class="asst-msg-wrap alpha"><div class="asst-alpha-row"><span class="asst-alpha-mark" aria-hidden="true">${ui.alphaMark()}</span><div class="asst-bubble alpha">${renderMarkdown(V.interimAlpha)}</div></div></div>` : ""}
      </div>`
    : "";

  const turnStripHtml = A.turnStatus !== "idle" && A.turnStatus !== "failed"
    ? `<div class="asst-turn-strip" role="status" data-proto-id="asst-turn-strip">
        <span class="spinner" aria-hidden="true"></span>
        <span>${A.turnStatus === "sending" ? "Sending…" : A.turnStatus === "working" ? "Working on phone…" : "Alpha is replying…"}</span>
      </div>`
    : "";

  return `<div class="asst-sheet-scrim${isFull ? " full" : ""}" data-act="asst-minimize" data-proto-id="asst-sheet-scrim">
    <section class="asst-sheet${isFull ? " full" : ""}" role="dialog" aria-modal="true" aria-label="Ask Alpha" data-stop="1" data-proto-id="asst-sheet">
      <div class="asst-sheet-grabber" aria-hidden="true"></div>
      <header class="asst-sheet-head" data-proto-id="asst-sheet-head">
        <button type="button" class="asst-head-mark" data-act="asst-home-reset" aria-label="Alpha Home" data-proto-id="asst-head-home">${ui.alphaMark()}</button>
        <div class="asst-head-context">
          <span class="asst-context-chip${A.composerMode === "sensitive" ? " sensitive" : ""}" data-proto-id="asst-context-chip">
            ${contextIcon ? ui.icon(contextIcon, "ico-xs") : ""}
            <span>${esc(contextLabel)}</span>
          </span>
          ${A.commsReturnView ? `<button type="button" class="asst-return-pill" data-act="asst-comms-return" data-proto-id="asst-comms-return">Return to ${esc(A.commsReturnView)}</button>` : ""}
        </div>
        <div class="asst-head-actions">
          ${entry ? ui.iconBtn({
            icon: "x",
            ariaLabel: entry.dedicated ? "Close" : "Close Ask Alpha",
            act: "asst-leave",
            id: entry.dedicated ? "asst-close-entry" : "asst-close-text-ask",
            attrs: entry.dedicated
              ? { "data-story": 'spec/app/startup/index.md, "Story: Be called up as the assistant"', "data-quint": "leave" }
              : { "data-story": 'spec/app/shell/index.md, "Story: Open text Ask Alpha from Android"', "data-quint": "closeTextAsk" },
          }) : ` ${ui.iconBtn({
            icon: isFull ? "minimize" : "maximize",
            ariaLabel: isFull ? "Shrink Ask Alpha" : "Expand Ask Alpha",
            act: "asst-toggle-full",
            id: "asst-expand-btn",
          })}
          ${ui.iconBtn({
            icon: "chevronDown",
            ariaLabel: "Minimize Ask Alpha",
            act: "asst-minimize",
            id: "asst-minimize-btn",
          })}`}
        </div>
      </header>

      ${A.forkedFrom ? `<div class="asst-fork-banner" data-proto-id="asst-fork-banner">
        <span>${ui.icon("gitBranch", "ico-xs")} Branched from ${esc(A.forkedFrom.title)}</span>
        <button type="button" class="asst-link-btn" data-act="asst-return-original" data-proto-id="asst-return-original">Return to original</button>
      </div>` : ""}

      <div class="assistant-transcript" data-proto-id="asst-transcript">
        ${conv.messages.length === 0
          ? ui.emptyState({
              icon: "sparkles",
              title: "Ask Alpha",
              detail: "Draft a message, check your calendar, or take action on this phone.",
              id: "asst-empty-transcript",
            })
          : conv.messages.map((m) => renderMessageBubble(S, m)).join("")}
        ${renderQuestion(S, peerSlots)}
        ${renderEmailDraftReview(A)}
        ${renderNewContactReview(A)}
        ${renderDeviceReview(A)}
        ${renderRecordingSummaryReview(A)}
        ${renderMapsCard(A)}
        ${peerSlots}
        ${voiceInterimHtml}
        ${renderReplyFailureAndDraftCard(A)}
        ${turnStripHtml}
      </div>

      ${renderComposerFooter(S)}
    </section>
  </div>
  ${renderChatActionsSheet(S)}
  ${renderAttachmentSourcesSheet(S)}
  ${renderSearchSheet(S)}
  ${renderRecordingSummarySheet(S)}
  ${renderMailShareDialog(S)}${renderAttachedPhoto(S)}`;
}

function builtInAssistantReply(S, text, ctx) {
  const low = text.toLowerCase();
  const A = S.assistant;

  // Check if user wants to open one of the 19 views
  for (const v of P.VIEW_ORDER) {
    if (low.includes(`open ${v.toLowerCase()}`) || low === v.toLowerCase()) {
      ctx.navTo(v);
      return { text: `Opened **${v}**.` };
    }
  }
  if (low.includes("email") || low.includes("draft")) {
    A.emailDraftReview = {
      id: `ed-${Date.now()}`,
      conversationId: A.conversationId,
      status: "pending",
      to: "maya@studio.co",
      subject: "Follow-up from Ask Alpha",
      snippet: text,
    };
    return { text: "I prepared an email draft below for your review." };
  }
  if (low.includes("contact") || low.includes("nadia")) {
    A.newContactReview = {
      id: `nc-${Date.now()}`,
      status: "pending",
      name: "Nadia Okafor",
      phone: "+1 (415) 555-0194",
      email: "nadia@northstar.io",
    };
    return { text: "Review the contact details below before saving." };
  }
  if (low.includes("text") || low.includes("sms")) {
    A.deviceReview = {
      id: `dr-${Date.now()}`,
      kind: low.includes("number") ? "disambiguation" : "sms",
      status: "pending",
      recipient: "Jordan Patel",
      phone: "+1 (415) 555-0138",
      body: "Running 10 minutes late — see you soon!",
      candidates: [
        { label: "Mobile", number: "+1 (415) 555-0138" },
        { label: "Work", number: "+1 (415) 555-0199" },
      ],
    };
    return { text: "Check the text message below before sending." };
  }
  if (low.includes("coffee") || low.includes("place") || low.includes("map")) {
    A.mapsCard = {
      id: "mc-1",
      name: "Sightglass Coffee",
      address: "270 7th St, San Francisco",
      distance: "0.6 mi · Open until 5 PM",
      rating: "4.6",
    };
    return { text: "**Sightglass Coffee** is 0.6 mi away and open until 5 PM." };
  }
  if (low.includes("recording") || low.includes("summary")) {
    A.recordingSummaryReview = {
      id: "rs-1",
      status: "pending",
      title: "Weekly sync recording",
      duration: "14:22",
      summary: "Aligned on shipping the prototype conformance pass and running full QA.",
      actionItems: ["Verify all 21 scenarios", "Audit data-proto-id coverage", "Sign off in Vibestack Studio"],
      sheetOpen: false,
    };
    return { text: "I summarized your latest recording below." };
  }
  if (low.includes("approval")) {
    if (S.approvals) S.approvals.open = true;
    return { text: "Opened the pending approval sheet for your decision." };
  }
  if (low.includes("password") || low.includes("vault")) {
    if (S.passwords) S.passwords.open = true;
    return { text: "Opened your password vault." };
  }
  if (low.includes("credit") || low.includes("funds")) {
    A.replyFailure = { kind: "OutOfFunds" };
    return null;
  }
  return {
    text: `Got it. I checked your **${S.view}** context and I am ready to help with "${text}".`,
  };
}

function renderSettingsVoiceSlot(S) {
  const mode = S.voice.cloudMode || "device";
  const detail = mode === "device"
    ? "On this phone"
    : mode === "own-key"
      ? "On this phone (direct speech unavailable)"
      : "Talk uses Alpha Cloud. Dictation stays on this phone.";

  return ui.listRow({
    title: "Voice",
    detail,
    leading: `<span class="list-row-icon">${ui.icon("audioLines")}</span>`,
    trailing: ui.icon("chevronRight", "ico-sm"),
    act: "voice-cycle-privacy",
    id: "settings-privacy-voice-row",
  });
}

function openInvocation(S, dedicated) {
  S.voice = defaultVoiceState();
  S.dictation = defaultDictationState();
  S.assistant.invocation = { view: S.view, dedicated };
  S.assistantDetent = "Full";
}

P.registerDomain("assistant", {
  state: () => ({
    assistant: defaultAssistantState(),
    voice: defaultVoiceState(),
    dictation: defaultDictationState(),
  }),

  slots: {
    assistant: (S, ctx) => renderAssistantSlot(S, ctx),
    "settings/voice": (S) => renderSettingsVoiceSlot(S),
  },

  actions: {
    "asst-open-sheet": (S) => {
      if (P.COMMS_VIEWS.has(S.view)) S.assistant.commsReturnView = S.view;
      S.assistantDetent = "Sheet";
    },
    "asst-open-typing": (S, _el, ctx) => {
      if (P.COMMS_VIEWS.has(S.view)) S.assistant.commsReturnView = S.view;
      S.assistantDetent = "Typing";
      return focusComposer(ctx);
    },
    "asst-toggle-full": (S) => {
      S.assistantDetent = S.assistantDetent === "Full" ? "Sheet" : "Full";
    },
    "asst-stow": (S) => {
      S.stow = "Stowed";
    },
    "asst-show-pill": (S) => {
      S.stow = "Shown";
    },
    "asst-raise": (S) => {
      if (P.COMMS_VIEWS.has(S.view)) S.assistant.commsReturnView = S.view;
      S.stow = "Resting";
      S.assistantDetent = "Sheet";
    },
    "asst-leave": (S) => {
      if (S.assistant.invocation?.view !== S.view || S.assistantDetent !== "Full") return;
      S.assistant.invocation = null;
      S.assistantDetent = "Bar";
      S.stow = "Resting";
    },
    "asst-minimize": (S) => {
      S.assistant.invocation = null;
      S.assistantDetent = "Bar";
      S.stow = "Resting";
      S.assistant.chatActionsOpen = false;
    },
    "asst-home-reset": (S, _el, ctx) => {
      S.assistantDetent = "Bar";
      ctx.goHome();
    },
    "asst-comms-return": (S, _el, ctx) => {
      const target = S.assistant.commsReturnView;
      S.assistant.commsReturnView = null;
      S.assistantDetent = "Bar";
      if (target) ctx.navTo(target);
    },
    "asst-answer-question": (S, el, ctx) => {
      const A = S.assistant;
      if (document.hidden || !el.isConnected || el.disabled || A.draftText || A.conversationId !== el.dataset.convId) return false;
      const last = offeredQuestion(S, inlineReviews(ctx));
      if (!last || last.id !== el.dataset.msgId) return false;
      const option = last.question.options[el.dataset.option];
      if (!option || option.label !== el.textContent) return false;
      A.answered.add(last.question.name);
      activeConv(S).messages.push(
        { id: `${last.id}-answer`, role: "user", text: option.label, time: "Now" },
        { id: `${last.id}-reply`, role: "assistant", text: option.reply, time: "Now" },
      );
      ctx.render();
      const transcript = document.querySelector(".assistant-transcript");
      if (transcript) transcript.scrollTop = transcript.scrollHeight;
      return false;
    },
    "asst-send": (S, el, ctx, event) => {
      if (!el.isConnected || event.repeat || event.isComposing) return false;
      const A = S.assistant;
      if (A.mailShareDialog || !agentReady(S) || turnBusy(A) || S.voice.active || S.dictation.active) return false;
      const fill = nativeFill(A.draftText);
      if (fill) return fillComposer(S, el, fill);
      const browser = P.nativeSuite && S.view === "Browser" ? P.browserDraft(A.draftText || "") : undefined;
      if (browser === null || browser && (A.attachments.length || A.quotedMessage || A.editingMessageId)) return false;
      const text = (A.draftText || "").trim();
      if (!text && A.attachments.length === 0) return false;
      const mail = A.attachments.find((a) => a.kind === "mail");
      if (mail && !mailStillOpen(S, mail.source)) {
        A.attachments = A.attachments.filter((a) => a !== mail);
        ctx.showToast("Review the email again");
        return;
      }
      if (!mail && !A.editingMessageId && S.view === "Inbox" &&
          /^(?:(?:can you|please) )?summari[sz]e this e-?mail[?.]?$/iu.test(text)) {
        return offerMailReview(S, ctx);
      }
      const conv = activeConv(S);

      if (A.editingMessageId) {
        const target = conv.messages.find((m) => m.id === A.editingMessageId);
        if (target) {
          target.text = text;
          target.edited = true;
        }
        A.editingMessageId = null;
        A.draftText = "";
        ctx.showToast("Message updated");
        return;
      }

      const userMsg = {
        id: `m-${Date.now()}`,
        role: "user",
        text: browser ? "Fill " + browser.label : text || "Shared attachments",
        time: "Now",
        quote: A.quotedMessage ? { ...A.quotedMessage } : undefined,
        attachments: A.attachments.length ? A.attachments.map(({ id, kind, label }) => ({ id, kind, label })) : undefined,
      };
      conv.messages.push(userMsg);
      A.draftText = "";
      A.quotedMessage = null;
      A.attachments = [];
      A.replyFailure = null;
      if (S.assistantDetent === "Typing") S.assistantDetent = "Sheet";

      // Ask peer domains first, then fall back to built-in assistant commands
      const peerRes = ctx.findReply(browser ? "Fill " + browser.label + " with " + browser.value : text);
      const replyObj = peerRes !== undefined
        ? (typeof peerRes === "string" ? { text: peerRes } : peerRes)
        : builtInAssistantReply(S, text, ctx);

      if (replyObj && replyObj.text) {
        conv.messages.push({
          id: `m-${Date.now() + 1}`,
          role: "assistant",
          text: replyObj.text,
          screen: replyObj.screen,
          time: "Now",
        });
      }
    },
    "asst-stop-turn": (S) => {
      S.assistant.turnStatus = "idle";
      S.assistant.replyFailure = { kind: "CutOff" };
    },
    "asst-toggle-steps": (S) => {
      S.assistant.stepsExpanded = !S.assistant.stepsExpanded;
    },
    "asst-msg-select": (S, el) => {
      const id = el.dataset.msgId;
      S.assistant.selectedMessageId = S.assistant.selectedMessageId === id ? null : id;
    },
    "asst-msg-copy": (S, el, ctx) => {
      const conv = activeConv(S);
      const m = conv.messages.find((x) => x.id === el.dataset.msgId);
      S.assistant.selectedMessageId = null;
      if (m) ctx.showToast("Copied message");
    },
    "asst-msg-quote": (S, el) => {
      const conv = activeConv(S);
      const m = conv.messages.find((x) => x.id === el.dataset.msgId);
      if (m) {
        S.assistant.quotedMessage = {
          id: m.id,
          author: m.role === "user" ? "You" : "Alpha",
          text: m.text.replace(/\n+/g, " ").slice(0, 90),
        };
      }
      S.assistant.selectedMessageId = null;
    },
    "asst-clear-quote": (S) => {
      S.assistant.quotedMessage = null;
    },
    "asst-msg-edit": (S, el) => {
      const conv = activeConv(S);
      const m = conv.messages.find((x) => x.id === el.dataset.msgId);
      if (m && m.role === "user") {
        S.assistant.editingMessageId = m.id;
        S.assistant.draftText = m.text;
      }
      S.assistant.selectedMessageId = null;
    },
    "asst-cancel-edit": (S) => {
      S.assistant.editingMessageId = null;
      S.assistant.draftText = "";
    },
    "asst-msg-fork": (S, el, ctx) => {
      const conv = activeConv(S);
      const idx = conv.messages.findIndex((x) => x.id === el.dataset.msgId);
      if (idx < 0) return;
      const newId = `conv-fork-${Date.now()}`;
      const forked = {
        id: newId,
        title: `${conv.title} (branch)`,
        updated: "Now",
        messages: conv.messages.slice(0, idx + 1).map((m) => ({ ...m })),
      };
      S.assistant.conversations.push(forked);
      S.assistant.forkedFrom = { convId: conv.id, title: conv.title };
      S.assistant.conversationId = newId;
      S.assistant.selectedMessageId = null;
      ctx.showToast("Branched conversation");
    },
    "asst-return-original": (S) => {
      if (S.assistant.forkedFrom) {
        S.assistant.conversationId = S.assistant.forkedFrom.convId;
        S.assistant.forkedFrom = null;
      }
    },
    "asst-msg-email": (S, el, ctx) => {
      const conv = activeConv(S);
      const m = conv.messages.find((x) => x.id === el.dataset.msgId);
      S.assistant.selectedMessageId = null;
      if (m) {
        S.assistant.emailDraftReview = {
          id: `ed-${Date.now()}`,
          conversationId: S.assistant.conversationId,
          status: "pending",
          to: "maya@studio.co",
          subject: "Shared from Ask Alpha",
          snippet: m.text.slice(0, 140),
        };
        ctx.showToast("Added to email draft");
      }
    },
    "asst-msg-stop": (S, el) => {
      if (S.assistant.readingMessageId !== el.dataset.msgId) return false;
      S.assistant.readingMessageId = null;
      S.assistant.selectedMessageId = null;
    },
    "asst-msg-read": (S, el) => {
      if (!canReadMessage(S)) return false;
      const id = el.dataset.msgId;
      S.assistant.readingMessageId = id;
      S.assistant.selectedMessageId = null;
    },
    "asst-remove-attach": (S, el) => {
      const id = el.dataset.attachId;
      S.assistant.attachments = S.assistant.attachments.filter((a) => a.id !== id);
    },

    /* Email draft, Contact, Device & Recording review cards */
    "asst-email-draft-open": (S, _el, ctx) => {
      if (S.assistant.emailDraftReview) S.assistant.emailDraftReview.status = "opened";
      ctx.navTo("Inbox");
      ctx.showToast("Opened draft in Inbox");
    },
    "asst-email-draft-decline": (S, _el, ctx) => {
      if (S.assistant.emailDraftReview) S.assistant.emailDraftReview.status = "dismissed";
      ctx.showToast("Email draft declined");
    },
    "asst-contact-save": (S, _el, ctx) => {
      if (S.assistant.newContactReview) S.assistant.newContactReview.status = "saved";
      ctx.showToast("Saved contact");
    },
    "asst-contact-edit": (S, _el, ctx) => {
      ctx.navTo("Contacts");
      ctx.showToast("Editing in Contacts");
    },
    "asst-contact-decline": (S, _el, ctx) => {
      if (S.assistant.newContactReview) S.assistant.newContactReview.status = "dismissed";
      ctx.showToast("Contact declined");
    },
    "asst-device-pick-number": (S, el) => {
      if (S.assistant.deviceReview) {
        S.assistant.deviceReview.kind = "sms";
        S.assistant.deviceReview.phone = el.dataset.number;
        S.assistant.deviceReview.status = "pending";
      }
    },
    "asst-device-approve": (S, _el, ctx) => {
      const r = S.assistant.deviceReview;
      if (!r) return;
      r.status = "sent";
      if (r.kind === "browser_navigate") {
        ctx.navTo("Browser");
        ctx.showToast("Opened page in Browser");
      } else {
        ctx.showToast(`Sent text to ${r.recipient}`);
      }
    },
    "asst-device-decline": (S, _el, ctx) => {
      if (S.assistant.deviceReview) S.assistant.deviceReview.status = "dismissed";
      ctx.showToast("Declined action");
    },
    "asst-rec-open": (S) => {
      if (S.assistant.recordingSummaryReview) S.assistant.recordingSummaryReview.sheetOpen = true;
    },
    "asst-rec-close": (S) => {
      if (S.assistant.recordingSummaryReview) S.assistant.recordingSummaryReview.sheetOpen = false;
    },
    "asst-rec-save": (S, _el, ctx) => {
      if (S.assistant.recordingSummaryReview) {
        S.assistant.recordingSummaryReview.sheetOpen = false;
        S.assistant.recordingSummaryReview.status = "saved";
      }
      ctx.showToast("Saved summary to Notes");
    },
    "asst-rec-decline": (S, _el, ctx) => {
      if (S.assistant.recordingSummaryReview) {
        S.assistant.recordingSummaryReview.sheetOpen = false;
        S.assistant.recordingSummaryReview.status = "dismissed";
      }
      ctx.showToast("Recording summary dismissed");
    },

    /* Failures & DraftCard recovery */
    "asst-retry-failure": (S, _el, ctx) => {
      S.assistant.replyFailure = null;
      ctx.showToast("Retried reply");
    },
    "asst-open-billing": (S, _el, ctx) => {
      S.assistantDetent = "Bar";
      ctx.navTo("Settings", { settingsPage: "Account", accountTab: "billing" });
    },
    "asst-open-ai-settings": (S, _el, ctx) => {
      S.assistantDetent = "Bar";
      ctx.navTo("Settings", { settingsPage: "Account", accountTab: "ai" });
    },
    "asst-draftcard-discard": (S) => {
      S.assistant.draftCard = null;
    },
    "asst-draftcard-keep": (S, _el, ctx) => {
      if (S.assistant.draftCard) {
        S.assistant.draftText = S.assistant.draftCard.text || "";
        S.assistant.draftCard = null;
        ctx.showToast("Kept a copy in composer");
      }
    },
    "asst-draftcard-putback": (S) => {
      if (S.assistant.draftCard) {
        S.assistant.draftText = S.assistant.draftCard.text || "";
        S.assistant.draftCard = null;
      }
    },
    "asst-draftcard-check": (S, _el, ctx) => {
      S.assistant.draftCard = null;
      ctx.showToast("Confirmed — message was delivered");
    },

    /* Chat Actions, AttachmentSources, SearchSheet, MailReviewDialogs */
    "asst-actions-open": (S) => {
      if (S.assistantDetent === "Bar" || !S.assistantDetent) S.assistantDetent = "Sheet";
      S.assistant.chatActionsOpen = true;
    },
    "asst-actions-close": (S) => {
      S.assistant.chatActionsOpen = false;
    },
    "asst-attach-open": (S) => {
      S.assistant.chatActionsOpen = false;
      S.assistant.attachmentSheet.open = true;
    },
    "asst-attach-close": (S) => {
      S.assistant.attachmentSheet.open = false;
      S.assistant.attachmentSheet.previewPhotoId = null;
    },
    "asst-attach-tab": (S, el) => {
      S.assistant.attachmentSheet.tab = el.dataset.tab || "Photos";
      S.assistant.attachmentSheet.query = "";
    },
    "asst-attach-toggle": (S, el) => {
      const id = el.dataset.itemId;
      const sel = S.assistant.attachmentSheet.selectedIds;
      S.assistant.attachmentSheet.selectedIds = sel.includes(id) ? sel.filter((x) => x !== id) : [...sel, id];
    },
    "asst-attach-clear": (S) => {
      S.assistant.attachmentSheet.selectedIds = [];
    },
    "asst-attach-commit": (S, _el, ctx) => {
      const AT = S.assistant.attachmentSheet;
      const allFiles = Object.values(SAMPLE_FILES).flatMap((v) => Object.values(v).flat());
      for (const id of AT.selectedIds) {
        if (S.assistant.attachments.some((a) => a.id === id)) continue;
        const ph = SAMPLE_PHOTOS.find((p) => p.id === id);
        if (ph) {
          S.assistant.attachments.push({ id: ph.id, kind: "image", label: ph.label });
          continue;
        }
        const f = allFiles.find((x) => x.id === id);
        if (f) S.assistant.attachments.push({ id: f.id, kind: "file", label: f.name });
      }
      AT.selectedIds = [];
      AT.open = false;
      AT.previewPhotoId = null;
      ctx.showToast("Attached to message");
    },
    "asst-attach-system-pick": (S, _el, ctx) => {
      const AT = S.assistant.attachmentSheet;
      const item = AT.tab === "Photos"
        ? { id: `pick-ph-${Date.now()}`, kind: "image", label: "Camera_Capture.jpg" }
        : { id: `pick-f-${Date.now()}`, kind: "file", label: "Briefing.pdf" };
      S.assistant.attachments.push(item);
      AT.open = false;
      ctx.showToast(`Attached ${item.label}`);
    },
    "asst-attach-grant-perm": (S) => {
      const tab = S.assistant.attachmentSheet.tab;
      S.assistant.attachmentSheet.permission[tab] = "granted";
    },
    "asst-attach-retry": (S) => {
      S.assistant.attachmentSheet.status = "ready";
    },
    "asst-attach-more": (S) => {
      S.assistant.attachmentSheet.truncated = false;
    },
    "asst-preview-attached": (S, el) => {
      const target = { conversation: activeConv(S)?.id, message: el.dataset.msgId, photo: el.dataset.photoId };
      if (attachedPhoto(S, target)) S.assistant.attachedPhoto = target;
    },
    "asst-close-attached": (S) => { S.assistant.attachedPhoto = null; },
    "asst-attach-preview": (S, el) => {
      S.assistant.attachmentSheet.previewPhotoId = el.dataset.photoId || null;
    },
    "asst-attach-preview-close": (S) => {
      S.assistant.attachmentSheet.previewPhotoId = null;
    },
    "asst-attach-volume": (S, el) => {
      S.assistant.attachmentSheet.volume = el.dataset.volume || "Internal storage";
      S.assistant.attachmentSheet.folder = "Root";
    },
    "asst-attach-open-folder": (S, el) => {
      S.assistant.attachmentSheet.folder = el.dataset.folder || "Root";
    },
    "asst-attach-folder-up": (S) => {
      S.assistant.attachmentSheet.folder = "Root";
    },
    "asst-search-open": (S) => {
      S.assistant.chatActionsOpen = false;
      S.assistant.searchSheet.open = true;
    },
    "asst-search-close": (S) => {
      S.assistant.searchSheet.open = false;
    },
    "asst-search-retry": (S) => {
      S.assistant.searchSheet.status = "ready";
    },
    "asst-search-more": (S) => {
      S.assistant.searchSheet.limit += 6;
    },
    "asst-search-jump": (S, el, ctx) => {
      const cid = el.dataset.convId;
      if (cid) S.assistant.conversationId = cid;
      S.assistant.selectedMessageId = null;
      S.assistant.searchSheet.open = false;
      S.assistant.forkedFrom = null;
      ctx.showToast("Jumped to conversation");
    },
    "inbox-ask-alpha": (S, el, ctx) => offerMailReview(S, ctx, el.dataset.id),
    "asst-mail-share-cancel": (S) => {
      S.assistant.mailShareDialog = null;
    },
    "asst-mail-share-confirm": (S, _el, ctx) => {
      const A = S.assistant;
      const source = A.mailShareDialog;
      if (!source) return false;
      A.mailShareDialog = null;
      if (!mailStillOpen(S, source)) {
        ctx.showToast("Review the email again");
        return;
      }
      A.attachments = A.attachments.filter((a) => a.kind !== "mail");
      A.attachments.push({ id: "mail", kind: "mail", label: source.subject, source });
      if (!A.draftText.trim()) A.draftText = "Summarize this email";
      return focusComposer(ctx);
    },

    /* Voice TalkControls actions */
    "voice-start": (S) => {
      if (!agentReady(S) || turnBusy(S.assistant) || S.voice.active) return false;
      S.assistant.readingMessageId = null;
      S.dictation.active = false;
      stopTalk(S);
      Object.assign(S.voice, { active: true, conversation: activeConv(S), phase: "starting" });
      if (S.assistantDetent === "Bar" || S.assistantDetent === "Typing") {
        S.assistantDetent = "Sheet";
      }
    },
    "voice-stop": stopTalk,
    "voice-send": sendVoiceTurn,
    "voice-toggle-mic": (S) => {
      const V = S.voice;
      if (!V.active || V.phase === "starting") return false;
      V.micMuted = !V.micMuted;
      if (V.micMuted) V.interimUser = "";
    },
    "voice-toggle-speaker": (S) => {
      S.voice.speakerMuted = !S.voice.speakerMuted;
    },
    "voice-simulate-turn": (S, _el, ctx) => {
      const V = S.voice;
      if (!talkCurrent(S)) return false;
      if (V.phase === "processing" || V.phase === "speaking") return advanceVoiceReply(S, ctx);
      if (V.micMuted) return false;
      if (V.interimUser) return sendVoiceTurn(S);
      V.phase = "listening";
      V.interimUser = "What is next on my schedule today?";
    },
    "voice-cycle-privacy": (S, _el, ctx) => {
      if (S.voice.cloudMode === "own-key") {
        ctx.openConfirm({
          id: "voice-provider-unavailable",
          title: "Use on-device speech?",
          description: "Direct speech with your provider key is unavailable. This phone can transcribe your speech and read replies. Your chat provider stays the same.",
          confirmLabel: "Use on-device speech",
          cancelLabel: "Cancel Talk",
          onConfirm: () => { S.voice.cloudMode = "device"; },
          onCancel: () => { S.voice.active = false; },
        });
        return;
      }
      const next = S.voice.cloudMode === "cloud" ? "device" : "cloud";
      if (next === "cloud") {
        ctx.openConfirm({
          id: "voice-cloud-consent-dialog",
          title: "Use cloud speech?",
          description: "Alpha Cloud receives microphone audio and reply text during Talk. The phone transcribes dictation clips locally.",
          confirmLabel: "Use cloud speech",
          cancelLabel: "Use on-device speech",
          onConfirm: () => { S.voice.cloudMode = "cloud"; ctx.showToast("Voice: Alpha Cloud"); },
          onCancel: () => { S.voice.cloudMode = "device"; },
        });
        return;
      }
      S.voice.cloudMode = next;
      ctx.showToast("Voice: On this phone");
    },

    /* DictationControls actions */
    "dictation-open": (S) => {
      S.assistant.readingMessageId = null;
      S.voice.active = false;
      S.dictation.active = true;
      S.dictation.stage = "recording";
      S.dictation.seconds = 0;
      S.dictation.playingAudio = false;
      if (S.assistantDetent === "Bar") S.assistantDetent = "Sheet";
    },
    "dictation-start-rec": (S) => {
      S.dictation.stage = "recording";
      S.dictation.seconds = 0;
    },
    "dictation-finish": (S) => {
      S.dictation.stage = "review";
      if (!S.dictation.text) {
        S.dictation.text = "Remind me to send the updated prototype notes to Maya before 2 PM.";
      }
    },
    "dictation-restart": (S) => {
      S.dictation.stage = "recording";
      S.dictation.seconds = 0;
      S.dictation.playingAudio = false;
    },
    "dictation-switch-kb": (S, _el, ctx) => {
      S.dictation = defaultDictationState();
      return focusComposer(ctx);
    },
    "dictation-discard": (S, _el, ctx) => {
      S.dictation.active = false;
      S.dictation.stage = "ready";
      S.dictation.text = "";
      S.dictation.seconds = 0;
      S.dictation.playingAudio = false;
      ctx.showToast("Discarded transcription");
    },
    "dictation-toggle-audio": (S) => {
      S.dictation.playingAudio = !S.dictation.playingAudio;
    },
    "dictation-use": (S, _el, ctx) => {
      const t = (S.dictation.text || "").trim();
      if (t) {
        S.assistant.draftText = S.assistant.draftText ? `${S.assistant.draftText} ${t}` : t;
      }
      S.dictation = defaultDictationState();
      return focusComposer(ctx);
    },
  },

  inputs: {
    "asst-draft": (S, el) => {
      if (el.value === S.assistant.draftText) return false;
      if (Boolean(S.assistant.draftText) !== Boolean(el.value)) {
        el.closest(".asst-sheet")?.querySelectorAll('[data-act="asst-answer-question"]').forEach(button => {
          button.disabled = Boolean(el.value);
        });
      }
      const wasEmpty = !(S.assistant.draftText || "").trim();
      const local = Boolean(nativeFill(S.assistant.draftText));
      S.assistant.draftText = el.value;
      const nextLocal = Boolean(nativeFill(el.value));
      S.assistant.localEdit = nextLocal ? composerEdit(S, el.value) : null;
      const isEmpty = !(S.assistant.draftText || "").trim();
      if (wasEmpty !== isEmpty || local !== nextLocal) {
        const action = el.parentElement.querySelector('[data-act="asst-send"],[data-act="voice-start"],[data-act="dictation-open"]');
        if (action) action.outerHTML = renderComposerAction(S);
      }
      return false;
    },
    "asst-attach-search": (S, el) => {
      S.assistant.attachmentSheet.query = el.value;
    },
    "asst-search-query": (S, el) => {
      S.assistant.searchSheet.query = el.value;
    },
    "asst-rec-summary": (S, el) => {
      if (S.assistant.recordingSummaryReview) S.assistant.recordingSummaryReview.summary = el.value;
      return false;
    },
    "asst-rec-items": (S, el) => {
      if (S.assistant.recordingSummaryReview) {
        S.assistant.recordingSummaryReview.actionItems = el.value.split("\n").filter(Boolean);
      }
      return false;
    },
    "dictation-text": (S, el) => {
      S.dictation.text = el.value;
      return false;
    },
  },

  tick: (S, ctx) => {
    let dirty = false;
    if (S.voice.active && !talkCurrent(S)) return true;
    if (S.voice.active) {
      S.voice.waveTick = (S.voice.waveTick + 1) % 7;
      if (S.voice.phase === "starting" && ++S.voice.phaseTicks >= 2) {
        S.voice.phaseTicks = 0;
        S.voice.phase = "listening";
        if (!S.voice.micMuted) S.voice.interimUser = "What's next on my calendar today?";
      } else if ((S.voice.phase === "processing" || S.voice.phase === "speaking") && ++S.voice.phaseTicks >= 2) {
        advanceVoiceReply(S, ctx);
      }
      dirty = true;
    }
    if (S.dictation.active && S.dictation.stage === "recording") {
      S.dictation.seconds += 1;
      dirty = true;
    }
    return dirty;
  },

  scenarios: {
    "split-sheet": (S) => { S.assistantDetent = "Sheet"; },
    "voice-open": (S) => {
      S.voice = { ...defaultVoiceState(), active: true, conversation: activeConv(S), phase: "listening", interimUser: "Open Messages" };
      S.assistantDetent = "Sheet";
    },
    "voice-handoff": (S) => {
      Object.assign(S.voice, {
        active: true, conversation: activeConv(S), phase: "listening", draftOnly: true,
        interimUser: "my calendar",
      });
      S.assistantDetent = "Sheet";
    },
    "spoken-fill": (S) => {
      S.voice = { ...defaultVoiceState(), active: true, conversation: activeConv(S), phase: "listening", interimUser: "Fill Message Alpha with my private note" };
      S.assistantDetent = "Sheet";
    },
    "assistant-only": (S) => { openInvocation(S, true); },
    "text-ask": (S) => { openInvocation(S, false); },
    voice: (S) => {
      S.assistant = defaultAssistantState();
      S.dictation = defaultDictationState();
      S.voice = {
        ...defaultVoiceState(),
        active: true,
        conversation: activeConv(S),
        phase: "listening",
        interimUser: "Move my 2 PM review to 3 PM and let Maya know",
        waveTick: 2,
      };
      S.assistantDetent = "Sheet";
    },
    dictation: (S) => {
      S.assistant = defaultAssistantState();
      S.voice = defaultVoiceState();
      S.dictation = {
        active: true,
        stage: "recording",
        seconds: 12,
        text: "Remind me to send the updated prototype notes to Maya before 2 PM.",
        playingAudio: false,
      };
      S.assistantDetent = "Sheet";
    },
    "contact-request": (S) => {
      S.assistant = defaultAssistantState();
      S.voice = defaultVoiceState();
      S.dictation = defaultDictationState();
      S.assistant.newContactReview = {
        id: "nc-1",
        status: "pending",
        name: "Nadia Okafor",
        phone: "+1 (415) 555-0194",
        email: "nadia@northstar.io",
      };
      S.assistantDetent = "Sheet";
    },
    availability: (S) => {
      S.assistant = defaultAssistantState();
      S.voice = defaultVoiceState();
      S.dictation = defaultDictationState();
      S.assistantDetent = "Sheet";
    },
    offline: (S) => {
      S.assistant = defaultAssistantState();
      S.voice = defaultVoiceState();
      S.dictation = defaultDictationState();
      S.assistant.composerMode = "away";
      S.assistant.replyFailure = { kind: "Offline" };
      S.assistant.draftCard = {
        kind: "Unchecked",
        text: "Send Jordan the revised agenda for 3 PM.",
      };
    },
    "signed-out": localChat,
    "signed-out-local": localChat,
    "agent-local": localChat,
    empty: (S) => {
      S.assistant = defaultAssistantState();
      S.assistant.conversations[0].messages = [];
      S.assistant.emailDraftReview = null;
      S.voice = defaultVoiceState();
      S.dictation = defaultDictationState();
    },
    loading: (S) => {
      S.assistant = defaultAssistantState();
      S.assistant.turnStatus = "thinking";
      S.voice = defaultVoiceState();
      S.dictation = defaultDictationState();
    },
    "*": (S) => {
      S.assistant = defaultAssistantState();
      S.voice = defaultVoiceState();
      S.dictation = defaultDictationState();
      S.assistantDetent = "Bar";
    },
  },

  onNavigate: (S, nextView) => {
    if (S.voice.preparedView) {
      S.voice.preparedView = null;
      S.voice.interimAlpha = "";
      S.voice.replyChat = null;
      S.voice.phase = "listening";
    }
    S.assistant.invocation = null;
    S.assistant.mailShareDialog = null;
    if (nextView !== "Inbox") S.assistant.attachments = S.assistant.attachments.filter((a) => a.kind !== "mail");
    S.assistant.attachedPhoto = null;
    if (P.COMMS_VIEWS.has(nextView)) {
      S.assistant.commsReturnView = nextView;
    } else if (nextView === "Home") {
      S.assistant.commsReturnView = null;
    }
  },

  onBack: (S) => {
    if (
      S.startupFailure || S.startupSignInOpen || S.startupAccessOpen ||
      (S.approvals && (S.approvals.open || S.approvals.emergencyOpen)) ||
      (S.passwords && S.passwords.open)
    ) {
      return false;
    }
    const A = S.assistant;
    if (A.attachedPhoto) { A.attachedPhoto = null; return true; }
    if (A.mailShareDialog) { A.mailShareDialog = null; return true; }
    if (A.recordingSummaryReview && A.recordingSummaryReview.sheetOpen) {
      A.recordingSummaryReview.sheetOpen = false;
      return true;
    }
    if (A.attachmentSheet.previewPhotoId) { A.attachmentSheet.previewPhotoId = null; return true; }
    if (A.attachmentSheet.open) { A.attachmentSheet.open = false; return true; }
    if (A.searchSheet.open) { A.searchSheet.open = false; return true; }
    if (A.chatActionsOpen) { A.chatActionsOpen = false; return true; }
    if (S.dictation.active) { S.dictation.active = false; return true; }
    if (A.invocation?.view === S.view && S.assistantDetent === "Full") {
      A.invocation = null;
      S.assistantDetent = "Bar";
      return true;
    }
    return false;
  },
});
})();
