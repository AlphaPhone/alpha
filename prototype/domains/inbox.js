(() => {
const P = (window.AlphaProto = window.AlphaProto || {});
const { ui, icon } = P;
const { esc } = ui;

const PRIMARY_FOLDERS = [
  ["Incoming", "Inbox"],
  ["Sent", "Sent"],
  ["Archived", "Archive"],
];
const MORE_FOLDERS = [
  ["Starred", "Starred"],
  ["AllMail", "All mail"],
  ["DraftsFolder", "Drafts"],
  ["Spam", "Spam"],
  ["Trashed", "Trash"],
];
const FOLDERS = [...PRIMARY_FOLDERS, ...MORE_FOLDERS];

const OP_LABELS = {
  Archive: "Archive",
  Trash: "Move to Trash",
  Unarchive: "Move to Inbox",
  Untrash: "Restore from Trash",
  Star: "Star",
  Unstar: "Remove star",
  MarkRead: "Mark read",
  MarkUnread: "Mark unread",
};

function validEmail(addr) {
  return /^[^\s@<>,;"]+@[^\s@<>,;"]+\.[^\s@<>,;"]+$/u.test(addr);
}

function senderName(from) {
  return String(from || "").replace(/<[^>]*>/g, "").replace(/"/g, "").trim() || String(from || "");
}

function senderAddress(from) {
  const m = /<([^>]+)>/.exec(String(from || ""));
  return (m ? m[1] : String(from || "")).trim();
}

function syncInboxBadge(S) {
  if (!S.badges) return;
  const I = S.inbox;
  if (!I || S.scenario === "signed-out") { S.badges.Inbox = null; return; }
  const unread = I.mails.filter((m) => m.account === I.selectedAccount && m.folder === "Incoming" && m.unread && !I.asideIds.includes(m.id)).length;
  S.badges.Inbox = unread > 0 ? { count: unread } : null;
}

function createInboxState() {
  return {
    inbox: {
      accounts: [
        { id: 1, email: "alex@alphacompute.ai", grant: { read: true, send: true, modify: true } },
        { id: 2, email: "alex.personal@gmail.com", grant: { read: true, send: false, modify: true } },
      ],
      selectedAccount: 1, // 0 = mustChoose
      folder: "Incoming",
      searchableSpamTrash: true,
      searchOpen: false,
      query: "",
      optionsOpen: false,
      foldersOpen: false,
      selecting: false,
      chosenIds: [],
      asideIds: [],
      hasMore: true,
      loadingMore: false,
      listNotice: null, // null | "reconnect" | "leaseNeeded" | "offline" | "unreachable" | "savedList" | "listOutOfDate" | "newerMailMissing"
      openId: null,
      threadPos: 0,
      imagesShownIds: [],
      messageFault: null, // null | "unreachable" | "changed" | "conversationChanged" | "tooLarge" | "fromPhone"
      linkReview: null, // { url, label, mismatch }
      attachmentReview: null, // { name, size, kind, page, pages, handling: "open"|"save", outcome: "review"|"done"|"unsupported" }
      changeReview: null, // { kind, ids, changed }
      earlierSend: null, // null | "sending" | "sent" | "unknown"
      // Composer & shelf
      composeOpen: false,
      nextDraft: 1,
      composeKind: "Fresh", // "Fresh" | "Reply" | "ReplyAll" | "Forward" | "Saved"
      contactsPickerOpen: false,
      discardConfirm: false,
      shelfDiscardOpen: false,
      shelfChosenIds: [],
      draftReview: null, // null | { op: "send"|"save"|"replace"|"deleteCopy", repeat, changed }
      sendOutcome: null, // null | "sending" | "sent" | "refused" | "stopped" | "unknown" | "foundSent" | "notSent"
      fileOffer: null, // null | { name, size, source: "Files"|"Photos" }
      suggestionOffer: null, // null | { text, from: "alpha"|"owner", source, tooLong }
      draft: {
        id: "d-active", revision: 0,
        account: 1,
        to: ["maya@alphacompute.ai"],
        toInput: "",
        cc: [],
        ccInput: "",
        bcc: [],
        bccInput: "",
        subject: "Re: Hardware demo timing",
        body: "Thursday at 2:00 PM works great. See you in Studio B.",
        attachments: [],
        keeping: "kept", // "kept" | "writing" | "notKept" | "full"
        gmailSync: "none", // "none" | "saving" | "saved" | "unsaved" | "clash"
        refusal: null, // null | "fileTooBig" | "fileUnreadable" | "noRoom"
      },
      shelf: [
        {
          id: "shelf-1",
          account: 1,
          to: ["pilot-team@alphacompute.ai"],
          subject: "Pilot release checklist",
          body: "1. Verify OTA signature\n2. Confirm Pixel carrier bundle\n3. Notify early testers",
          composeKind: "Saved", revision: 0,
          cc: [], bcc: [], toInput: "", ccInput: "", bccInput: "",
          attachments: [], keeping: "kept", gmailSync: "saved", refusal: null,
        },
      ],
      mails: [
        {
          id: "e1", account: 1, folder: "Incoming", from: "Maya Chen <maya@alphacompute.ai>",
          to: ["alex@alphacompute.ai", "elena@alphacompute.ai"], cc: ["marcus@alphacompute.ai"], replyTo: "",
          subject: "Hardware demo timing", snippet: "Can we move Thursday's hardware demo to Studio B at 2:00 PM?",
          body: "Hi,\n\nCan we move Thursday's hardware demo to Studio B at 2:00 PM? The prototype units arrived from Shenzhen and pass thermal checks.\n\nDetails: https://alphacompute.ai/demo/studio-b\n\nBest,\nMaya",
          time: "9:42 AM", fullDate: "Tuesday, December 2, 2026 at 9:42:10 AM EST",
          unread: true, starred: true, hasAttachments: true, hasRemoteImages: true,
          attachments: [
            { name: "thermal-bench-v4.pdf", size: "2.4 MB", kind: "pdf", pages: 4 },
            { name: "enclosure-cad.step", size: "14.2 MB", kind: "unsupported", pages: 0 },
          ],
          links: [
            { label: "alphacompute.ai/demo/studio-b", url: "https://alphacompute.ai/demo/studio-b", mismatch: false },
            { label: "https://drive.google.com/thermal-report", url: "https://tracking.example.net/redirect/thermal", mismatch: true },
          ],
          thread: [
            { sender: "Alex Rivera", time: "Yesterday", body: "Let me know once the Shenzhen units clear customs so we can lock Studio B." },
            { sender: "Maya Chen", time: "9:42 AM", body: "Hi,\n\nCan we move Thursday's hardware demo to Studio B at 2:00 PM? The prototype units arrived from Shenzhen and pass thermal checks.\n\nBest,\nMaya" },
          ],
        },
        {
          id: "e2", account: 1, folder: "Incoming", from: "United Airlines <receipts@united.com>",
          to: ["alex@alphacompute.ai"], cc: [], replyTo: "",
          subject: "Check-in open: SFO → JFK", snippet: "Flight UA 524 departs tomorrow at 7:15 AM. Boarding group 1.",
          body: "Your flight UA 524 from San Francisco (SFO) to New York (JFK) is open for check-in.\n\nSeat 4A · Confirmation H8K2LM.",
          time: "8:15 AM", fullDate: "Tuesday, December 2, 2026 at 8:15:00 AM EST",
          unread: true, starred: false, hasAttachments: true, hasRemoteImages: true,
          attachments: [{ name: "boarding-pass.pkpass", size: "84 KB", kind: "pdf", pages: 1 }],
          links: [{ label: "united.com/checkin", url: "https://www.united.com/checkin", mismatch: false }],
          thread: [{ sender: "United Airlines", time: "8:15 AM", body: "Your flight UA 524 from San Francisco (SFO) to New York (JFK) is open for check-in.\n\nSeat 4A · Confirmation H8K2LM." }],
        },
        {
          id: "e3", account: 1, folder: "Incoming", from: "Daniel Park <daniel@forma.studio>",
          to: ["alex@alphacompute.ai"], cc: [], replyTo: "studio@forma.studio",
          subject: "Denton optical size tweaks", snippet: "Uploaded updated font metrics for 150%+ text scale headers.",
          body: "Hey — uploaded the updated Denton optical size metrics for Android large text scaling. Let me know if the 3xl display headers look crisp.",
          time: "Yesterday", fullDate: "Monday, December 1, 2026 at 5:28:12 PM EST",
          unread: true, starred: false, hasAttachments: false, hasRemoteImages: false,
          attachments: [], links: [],
          thread: [{ sender: "Daniel Park", time: "Yesterday", body: "Hey — uploaded the updated Denton optical size metrics for Android large text scaling." }],
        },
        {
          id: "e4", account: 1, folder: "Incoming", from: "Alpha Cloud <noreply@alphacompute.ai>",
          to: ["alex@alphacompute.ai"], cc: [], replyTo: "",
          subject: "Monthly usage summary", snippet: "You used 42% of your included Cloud AI allowance.",
          body: "Your Alpha Pro plan is active and in good standing. 42% of monthly included credits used.",
          time: "Nov 30", fullDate: "Sunday, November 30, 2026 at 11:04:00 AM EST",
          unread: false, starred: false, hasAttachments: false, hasRemoteImages: false,
          attachments: [], links: [],
          thread: [{ sender: "Alpha Cloud", time: "Nov 30", body: "Your Alpha Pro plan is active and in good standing. 42% of monthly included credits used." }],
        },
        {
          id: "e5", account: 1, folder: "Sent", from: "Alex Rivera <alex@alphacompute.ai>",
          to: ["elena@alphacompute.ai"], cc: [], replyTo: "",
          subject: "Re: Enclosure tolerances", snippet: "Approved rev C CNC drawings for pilot batch.",
          body: "Approved rev C CNC drawings for the pilot batch. Please proceed.",
          time: "Nov 29", fullDate: "Saturday, November 29, 2026 at 2:14:00 PM EST",
          unread: false, starred: false, hasAttachments: false, hasRemoteImages: false,
          attachments: [], links: [],
          thread: [{ sender: "Alex Rivera", time: "Nov 29", body: "Approved rev C CNC drawings for the pilot batch. Please proceed." }],
        },
        {
          id: "e6", account: 1, folder: "Archived", from: "Pixel Carrier Lab <lab@carrier.example>",
          to: ["alex@alphacompute.ai"], cc: [], replyTo: "",
          subject: "VoLTE & visual voicemail certification", snippet: "Carrier bundle 412 passed regression checks.",
          body: "Carrier bundle 412 passed all VoLTE and visual voicemail regression checks.",
          time: "Nov 26", fullDate: "Wednesday, November 26, 2026 at 1:05:00 PM EST",
          unread: false, starred: false, hasAttachments: false, hasRemoteImages: false,
          attachments: [], links: [],
          thread: [{ sender: "Pixel Carrier Lab", time: "Nov 26", body: "Carrier bundle 412 passed all VoLTE and visual voicemail regression checks." }],
        },
        {
          id: "e7", account: 1, folder: "Spam", from: "Promo Alerts <deals@spam.example>",
          to: ["alex@alphacompute.ai"], cc: [], replyTo: "",
          subject: "Limited time extended warranty", snippet: "Act now to lock in your coverage...",
          body: "Automated promotional notice flagged as spam.",
          time: "Nov 25", fullDate: "Tuesday, November 25, 2026 at 4:10:00 PM EST",
          unread: false, starred: false, hasAttachments: false, hasRemoteImages: false,
          attachments: [], links: [],
          thread: [{ sender: "Promo Alerts", time: "Nov 25", body: "Automated promotional notice flagged as spam." }],
        },
        {
          id: "e8", account: 2, folder: "Incoming", from: "SF Botanical Garden <hello@sfbg.org>",
          to: ["alex.personal@gmail.com"], cc: [], replyTo: "",
          subject: "Winter solstice walk tickets", snippet: "Your member tickets are ready for Dec 21.",
          body: "Thank you for reserving member passes for the winter solstice walk.",
          time: "Yesterday", fullDate: "Monday, December 1, 2026 at 10:15:00 AM EST",
          unread: true, starred: false, hasAttachments: false, hasRemoteImages: false,
          attachments: [], links: [],
          thread: [{ sender: "SF Botanical Garden", time: "Yesterday", body: "Thank you for reserving member passes for the winter solstice walk." }],
        },
      ],
    },
  };
}

function activeAccount(S) {
  return S.inbox.accounts.find((a) => a.id === S.inbox.selectedAccount) || null;
}

const draftTitles = { Fresh: "New message", Reply: "Reply", ReplyAll: "Reply all", Forward: "Forward" };
const draftFields = new Map([["inbox-draft-subject", "Subject"], ["inbox-draft-body", "Message"]]);
const addressLines = new Map([["to", "To"], ["cc", "Cc"], ["bcc", "Bcc"]]);

function copiesInUse(draft) {
  return Boolean(draft.cc.length || draft.bcc.length || draft.ccInput || draft.bccInput);
}

function localDraft(I) {
  return {
    id: `d-${I.nextDraft++}`, account: I.selectedAccount || 1, revision: 0,
    to: [], toInput: "", cc: [], ccInput: "", bcc: [], bccInput: "",
    subject: "", body: "", attachments: [], keeping: "kept", gmailSync: "none", refusal: null,
  };
}

function untouchedDraft({ composeKind, draft }) {
  return composeKind === "Fresh" && !draft.subject && !draft.body && !draft.attachments.length
    && !draft.to.length && !draft.toInput && !copiesInUse(draft) && draft.gmailSync === "none";
}

function setAside(I, ctx) {
  if (!I.composeOpen) return;
  const keep = !untouchedDraft(I);
  if (keep && I.shelf.length >= 50) return ctx.showToast("Drafts is full.");
  if (keep && (I.draft.keeping !== "kept" || I.draft.gmailSync === "saving" || I.sendOutcome === "sending")) {
    return ctx.showToast("This draft isn’t ready to set aside.");
  }
  if (keep) I.shelf.unshift({ ...I.draft, composeKind: I.composeKind, sendOutcome: I.sendOutcome });
  I.composeOpen = false;
  I.contactsPickerOpen = false;
  I.sendOutcome = null;
  I.composeKind = "Fresh";
  I.draft = localDraft(I);
  if (keep) ctx.showToast("Draft set aside on phone");
}

function editDraftText(draft, field, value) {
  draft[field] = value;
  draft.keeping = "kept";
  draft.revision++;
}

P.captureInboxDraft = (S) => {
  const I = S.inbox;
  const { draft, composeKind } = I;
  if (!I.composeOpen || !Object.hasOwn(draftTitles, composeKind)) return;
  const owner = P.reviewOwner(S);
  const account = activeAccount(S);
  const revision = draft.revision;
  const title = draftTitles[composeKind];
  return {
    title,
    label: el => {
      if (el.dataset.act === "inbox-toggle-copies" && !copiesInUse(draft)) return "Cc and Bcc";
      if (el.dataset.input === "inbox-draft-rcpt") return addressLines.get(el.dataset.field);
      return draftFields.get(el.dataset.input);
    },
    accepts: ({ el, label }, value) => {
      if (typeof value !== "string" || value.length > 4000 ||
          /[\p{Cc}\p{Cs}\u2028\u2029]/u.test(label === "Message" ? value.replace(/[\n\t]/g, "") : value)) return false;
      if (el.dataset.input !== "inbox-draft-rcpt" || value === "") return true;
      if (!validEmail(value)) return false;
      const key = value.toLowerCase();
      const matches = address => address.trim().toLowerCase() === key;
      for (const line of addressLines.keys()) {
        if (draft[line].some(matches) || line !== el.dataset.field && matches(draft[line + "Input"])) return false;
      }
      return true;
    },
    current: (edits = 0) => owner?.() && S.account.signedIn && !S.account.sheetOpen && S.sys.privacy.seeScreen
      && S.view === "Inbox" && S.inbox === I && I.composeOpen && I.composeKind === composeKind
      && account?.grant.read && activeAccount(S) === account && draft.account === account.id
      && I.draft === draft && draft.revision === revision + edits && draft.keeping === "kept" && draft.gmailSync === "none"
      && !draft.attachments.length && !draft.refusal && !draft.sendPending && !I.sendOutcome
      && !I.contactsPickerOpen && !I.discardConfirm && !I.draftReview && !I.fileOffer && !I.suggestionOffer,
    review: ({ el, label }, value) => {
      if (el.dataset.input === "inbox-draft-rcpt") {
        return `Inbox · ${title}\n\n${value || "Leave the address blank."}\n\nThis edits the pending address. It won’t add a recipient or send the email.`;
      }
      const change = composeKind === "Forward" && label === "Message"
        ? "This replaces the entire message, including the forwarded text."
        : "This replaces the field in the open draft.";
      return `Inbox · ${title}\n\n${value}\n\n${change} It won’t send the email.`;
    },
  };
};

function renderComposer(S) {
  const I = S.inbox;
  const d = I.draft;
  const acc = I.accounts.find((a) => a.id === d.account) || I.accounts[0];
  const canSendGrant = Boolean(acc && acc.grant.send);
  const hasInvalid = [...d.to, ...d.cc, ...d.bcc].some((a) => !validEmail(a));
  const unfinished = !P.nativeSuite && Boolean(d.toInput || d.ccInput || d.bccInput);
  const canSubmit = d.to.length > 0 && !hasInvalid && !unfinished && canSendGrant;

  const untouched = untouchedDraft(I);
  const local = Object.hasOwn(draftTitles, I.composeKind);
  const webDraft = !P.nativeSuite && local;
  const response = webDraft && I.composeKind !== "Fresh";
  const copies = copiesInUse(d);
  const showCopies = !webDraft || copies || Boolean(d.showCopies);
  const replacement = response ? ' data-consequence="destructive"' : "";
  const nativeDraft = P.nativeSuite && local && !I.draftReview && !I.discardConfirm && !I.sendOutcome && !I.contactsPickerOpen;
  const chipField = (field, label = addressLines.get(field)) => P.nativeSuite && field !== "bcc"
    ? `<input class="field" aria-label="${label}" placeholder="${label}" value="${esc(d[field + "Input"] || d[field].join(", "))}" data-native-control="${label}" data-input="inbox-recipient" data-field="${field}" data-proto-id="compose-${field}-input" />`
    : `<div style="display:flex;flex-direction:column;gap:0.25rem">
    <div class="recipient-chips" data-proto-id="compose-field-${field}">
      <span style="font-size:var(--text-xs);color:var(--muted-foreground);min-width:2rem">${label}</span>
      ${d[field].map((addr, i) => `<span class="recipient-chip${validEmail(addr) ? "" : " invalid"}" data-proto-id="compose-${field}-chip-${i}">
        <span>${esc(addr)}</span>
        <button type="button" data-act="inbox-draft-rm-rcpt" data-field="${field}" data-idx="${i}" aria-label="Remove ${esc(addr)}" data-proto-id="compose-${field}-rm-${i}">${icon("x", "ico-xs")}</button>
      </span>`).join("")}
      <input class="recipient-inline-input" type="email" aria-label="${label}" placeholder="${d[field].length ? "Add" : `${label} address`}" value="${esc(d[`${field}Input`] || "")}" data-input="inbox-draft-rcpt" data-field="${field}" data-enter="inbox-draft-commit-rcpt" data-proto-id="compose-${field}-input"
        data-screen-value-withheld="" data-consequence="outward" data-story='spec/app/inbox/drafts.md, "Story: Write a message"' data-quint="write" />
      ${field === "to" ? ui.iconBtn({ icon: "users", ariaLabel: "Pick from Contacts", act: "inbox-toggle-contacts", id: "compose-contacts-btn" }) : ""}
      ${field === "to" && webDraft ? ui.iconBtn({ icon: "chevronDown", ariaLabel: "Cc and Bcc", act: "inbox-toggle-copies", id: "compose-copies",
        attrs: { "aria-expanded": String(showCopies) }, disabled: copies }) : ""}
    </div>
  </div>`;

  const contactsPicker = I.contactsPickerOpen ? `<div class="card-quiet" style="display:flex;flex-direction:column;gap:0.375rem" data-proto-id="compose-contacts-picker">
    <div style="display:flex;justify-content:space-between;align-items:center">
      <strong style="font-size:var(--text-sm)">Contacts</strong>
      ${ui.iconBtn({ icon: "x", ariaLabel: "Close contacts", act: "inbox-toggle-contacts", id: "compose-contacts-close" })}
    </div>
    ${((S.comms && S.comms.contactsList) || []).flatMap((ct) => ct.emails.map((em) => ui.listRow({
      title: esc(ct.name),
      detail: esc(em.address),
      act: "inbox-draft-pick-contact",
      attrs: { "data-email": em.address },
      id: `compose-ct-${ct.id}`,
    }))).join("")}
  </div>` : "";

  const outcomeHtml = I.sendOutcome ? ui.alert({
    variant: I.sendOutcome === "sent" || I.sendOutcome === "foundSent" ? "ok" : I.sendOutcome === "unknown" ? "warn" : I.sendOutcome === "refused" ? "destructive" : "info",
    text: `<div style="display:flex;flex-wrap:wrap;align-items:center;gap:0.5rem">
      <span style="flex:1">${esc(
        I.sendOutcome === "sending" ? "Sending…"
          : I.sendOutcome === "sent" ? "Sent"
            : I.sendOutcome === "foundSent" ? "Confirmed in Gmail Sent"
              : I.sendOutcome === "notSent" ? "Not found in Sent — safe to send again"
                : I.sendOutcome === "stopped" ? "Send stopped"
                  : I.sendOutcome === "refused" ? "Couldn’t send message"
                    : "Send status unconfirmed"
      )}</span>
      ${I.sendOutcome === "unknown" ? ui.button({ label: "Check if sent", size: "sm", variant: "secondary", act: "inbox-check-sent", id: "compose-check-sent" }) : ""}
      ${I.sendOutcome === "notSent" || I.sendOutcome === "refused" ? ui.button({ label: "Send again", size: "sm", variant: "primary", act: "inbox-prepare-send", id: "compose-send-again" }) : ""}
      ${ui.button({ label: "Dismiss", size: "sm", variant: "ghost", act: "inbox-dismiss-outcome", id: "compose-dismiss-outcome" })}
    </div>`,
    id: "compose-send-outcome",
  }) : "";

  const reviewSheet = I.draftReview ? ui.sheet({
    id: "inbox-draft-review",
    title: I.draftReview.op === "save" ? "Save draft to Gmail?" : I.draftReview.op === "replace" ? "Replace Gmail draft?" : I.draftReview.op === "deleteCopy" ? "Delete Gmail draft copy?" : "Review email before sending",
    description: `From ${acc ? acc.email : ""}`,
    closeAct: "inbox-draft-review-cancel",
    scrimAct: "inbox-draft-review-cancel",
    body: `<div style="display:flex;flex-direction:column;gap:0.5rem">
      ${I.draftReview.changed ? ui.banner({ variant: "warn", text: "Draft changed while reviewing.", action: ui.button({ label: "Review again", size: "sm", act: "inbox-prepare-send", id: "draft-review-again" }), id: "draft-review-changed" }) : ""}
      ${ui.listGroup({
        rows: [
          ui.listRow({ title: esc(d.to.join(", ") || "(No recipients)"), detail: "To", id: "draft-review-to" }),
          d.cc.length ? ui.listRow({ title: esc(d.cc.join(", ")), detail: "Cc", id: "draft-review-cc" }) : "",
          d.bcc.length ? ui.listRow({ title: esc(d.bcc.join(", ")), detail: "Bcc", id: "draft-review-bcc" }) : "",
          ui.listRow({ title: esc(d.subject || "(No subject)"), detail: "Subject", id: "draft-review-subject" }),
        ],
      })}
      <div class="card-quiet" style="white-space:pre-line;font-size:var(--text-sm)">${esc(d.body || "(Empty message)")}</div>
      ${d.attachments.length ? `<div style="font-size:var(--text-xs);color:var(--muted-foreground)">Attachments: ${esc(d.attachments.map((a) => a.name).join(", "))}</div>` : ""}
    </div>`,
    actions: [
      ui.button({ label: "Cancel", variant: "secondary", act: "inbox-draft-review-cancel", id: "draft-review-cancel" }),
      ui.button({
        label: I.draftReview.op === "deleteCopy" ? "Delete copy" : I.draftReview.op === "save" || I.draftReview.op === "replace" ? "Save to Gmail" : "Send",
        variant: I.draftReview.op === "deleteCopy" ? "destructive" : "primary",
        act: "inbox-draft-review-confirm",
        id: "draft-review-confirm",
      }),
    ].join(""),
  }) : "";

  const discardDialog = I.discardConfirm ? ui.dialog({
    id: "inbox-discard-dialog",
    title: "Discard this draft?",
    description: d.gmailSync === "saved" ? "This removes the draft on this phone. Your Gmail copy stays unless you delete it there." : "Unsent changes will be removed from Drafts.",
    scrimAct: "inbox-cancel-discard",
    actions: [
      ui.button({ label: "Keep editing", variant: "secondary", act: "inbox-cancel-discard", id: "inbox-keep-draft" }),
      ui.button({ label: "Discard", variant: "destructive", act: "inbox-confirm-discard", id: "inbox-confirm-discard" }),
    ].join(""),
  }) : "";

  return `<div class="full-overlay-pane" data-proto-id="inbox-composer"${local ? "" : " data-screen-withheld"}${nativeDraft ? ' data-native-title="Compose email"' : ""}${webDraft && S.confirmDialog?.id === "screen-review" ? " inert" : ""}>
    ${ui.header({
      title: draftTitles[I.composeKind] || "Draft",
      detail: true,
      leading: ui.iconBtn({ icon: "chevronLeft", ariaLabel: P.nativeSuite && untouched ? "Close compose" : "Set aside draft", act: "inbox-set-aside", attrs: ui.native(untouched && "Close compose", true), id: "compose-set-aside" }),
      actions: [
        ui.iconBtn({ icon: "paperclip", ariaLabel: "Attach file", act: "inbox-draft-attach", id: "compose-attach-btn" }),
        ui.iconBtn({ icon: "trash", ariaLabel: "Discard draft", act: "inbox-ask-discard", id: "compose-discard-btn" }),
        ui.button({ label: "Send", size: "sm", variant: "primary", act: "inbox-prepare-send", disabled: !canSubmit, id: "compose-send-btn" }),
      ].join(""),
      id: "compose-header",
    })}
    <div class="screen-scroll no-dock-pad">
      <div class="screen-pad">
        ${outcomeHtml}
        ${!canSendGrant ? ui.banner({
          variant: "warn",
          text: `${acc.email} doesn’t have permission to send mail yet.`,
          action: ui.button({ label: "Turn on sending", size: "sm", variant: "primary", act: "inbox-turn-on-sending", id: "compose-turn-on-send" }),
          id: "compose-no-send-grant",
        }) : ""}
        ${d.refusal ? ui.banner({
          variant: "warn",
          text: d.refusal === "fileTooBig" ? "That file is too large for Gmail." : d.refusal === "noRoom" ? "No room left for more attachments." : "Couldn’t read that file.",
          id: "compose-attach-refusal",
        }) : ""}
        ${d.gmailSync === "clash" ? ui.banner({
          variant: "warn",
          text: "Gmail draft changed elsewhere.",
          action: `<div style="display:flex;gap:0.375rem">${ui.button({ label: "Restore mine", size: "sm", act: "inbox-clash-mine", id: "compose-clash-mine" })}${ui.button({ label: "Use saved", size: "sm", variant: "outline", act: "inbox-clash-saved", id: "compose-clash-saved" })}</div>`,
          id: "compose-clash-banner",
        }) : ""}
        ${hasInvalid ? ui.alert({ variant: "destructive", text: "Fix invalid email addresses before sending.", id: "compose-invalid-rcpt" }) : ""}
        <div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem;padding:0 0.25rem">
          <label style="font-size:var(--text-xs);color:var(--muted-foreground)" for="compose-from-select">From</label>
          <select id="compose-from-select" class="proto-select" style="max-width:none;flex:1" data-change="inbox-draft-from" data-proto-id="compose-from-select">
            ${I.accounts.map((a) => `<option value="${a.id}"${a.id === d.account ? " selected" : ""}>${esc(a.email)}${a.grant.send ? "" : " (read-only)"}</option>`).join("")}
          </select>
          <span style="font-size:var(--text-xs);color:var(--muted-foreground)" data-proto-id="compose-keeping-status">${d.keeping === "kept" ? "Saved on phone" : d.keeping === "writing" ? "Saving…" : "Not saved"}</span>
        </div>
        ${chipField("to")}
        ${contactsPicker}
        ${showCopies ? chipField("cc") + chipField("bcc") : ""}
        <input class="field" aria-label="Subject" placeholder="Subject" value="${esc(d.subject)}" data-input="inbox-draft-subject"${P.nativeSuite ? ' data-native-control="Subject"' : replacement} data-proto-id="compose-subject" />
        <textarea class="field" rows="7" aria-label="${response ? draftFields.get("inbox-draft-body") : "Message body"}" placeholder="Write message" data-input="inbox-draft-body"${P.nativeSuite ? ' data-native-control="Write your message"' : replacement} data-proto-id="compose-body">${esc(d.body)}</textarea>
        ${d.attachments.length ? `<div style="display:flex;flex-wrap:wrap;gap:0.375rem" data-proto-id="compose-attachments">
          ${d.attachments.map((f, i) => ui.chip({ label: `${f.name} (${f.size})`, icon: "paperclip", clearAct: "inbox-draft-detach", clearAttrs: { "data-idx": i }, id: `compose-att-${i}` })).join("")}
        </div>` : ""}
        <div style="display:flex;flex-wrap:wrap;gap:0.5rem;padding-top:0.25rem">
          ${ui.button({ label: d.gmailSync === "saved" ? "Replace Gmail copy" : "Save to Gmail", size: "sm", variant: "secondary", act: "inbox-prepare-save-gmail", disabled: unfinished, id: "compose-save-gmail" })}
          ${d.gmailSync === "saved" ? ui.button({ label: "Delete Gmail copy", size: "sm", variant: "ghost", act: "inbox-prepare-del-gmail", id: "compose-del-gmail" }) : ""}
          ${ui.button({ label: "Set aside", size: "sm", variant: "ghost", act: "inbox-set-aside", id: "compose-aside-btn" })}
        </div>
      </div>
    </div>
    ${reviewSheet}
    ${discardDialog}
  </div>`;
}

function threadMessage(I, mail) {
  const thread = mail.thread || [{ sender: senderName(mail.from), time: mail.time, body: mail.body }];
  const pos = Math.min(Math.max(0, I.threadPos), thread.length - 1);
  return { thread, pos, current: thread[pos] };
}

P.selectedInboxMail = (S) => {
  const I = S.inbox;
  if (S.view !== "Inbox" || !S.account.signedIn || S.scenario === "signed-out" || S.account.sheetOpen ||
      I.composeOpen || !activeAccount(S)?.grant.read || (I.messageFault && I.messageFault !== "fromPhone")) return null;
  const mail = I.mails.find((m) => m.id === I.openId && m.account === I.selectedAccount);
  if (!mail) return null;
  const { pos, current } = threadMessage(I, mail);
  return { account: mail.account, id: mail.id, pos, subject: mail.subject || "(no subject)",
    sender: current.sender || senderName(mail.from), to: (mail.to || []).join(", "), body: current.body };
};

function renderMessageView(S, mail) {
  const I = S.inbox;
  const { thread, pos, current } = threadMessage(I, mail);
  const imagesShown = I.imagesShownIds.includes(mail.id);
  const replyAllCount = new Set([...(mail.to || []), ...(mail.cc || [])].map((x) => x.toLowerCase())).size;

  const linkSheet = I.linkReview ? ui.sheet({
    id: "inbox-link-review",
    title: "Open link?",
    description: I.linkReview.mismatch ? "Warning: The link destination does not match the displayed label." : "Review this destination before leaving Inbox.",
    closeAct: "inbox-close-link",
    scrimAct: "inbox-close-link",
    body: `<div style="display:flex;flex-direction:column;gap:0.5rem">
      ${I.linkReview.mismatch ? ui.alert({ variant: "warn", text: `Displayed as: ${esc(I.linkReview.label)}`, id: "inbox-link-mismatch" }) : ""}
      <div class="card-quiet mono" style="font-size:var(--text-xs);overflow-wrap:anywhere">${esc(I.linkReview.url)}</div>
    </div>`,
    actions: [
      ui.button({ label: "Cancel", variant: "secondary", act: "inbox-close-link", id: "inbox-link-cancel" }),
      ui.button({ label: "Open in Browser", variant: "primary", act: "inbox-open-link", id: "inbox-link-open" }),
    ].join(""),
  }) : "";

  const attSheet = I.attachmentReview ? ui.sheet({
    id: "inbox-attachment-review",
    title: I.attachmentReview.name,
    description: `${I.attachmentReview.size} · ${I.attachmentReview.kind === "unsupported" ? "Open in Gmail to view this file type" : "Attachment review"}`,
    closeAct: "inbox-close-att",
    scrimAct: "inbox-close-att",
    body: I.attachmentReview.kind === "unsupported"
      ? ui.alert({ variant: "info", text: "Alpha cannot preview or save CAD archives. Open this message in Gmail.", id: "inbox-att-unsupported" })
      : `<div style="display:flex;flex-direction:column;gap:0.625rem">
          <div class="card-quiet" style="text-align:center;padding:1.25rem" data-proto-id="inbox-att-preview">
            <div style="display:flex;justify-content:center;margin-bottom:0.5rem">${icon("fileText", "ico-lg")}</div>
            <strong>${esc(I.attachmentReview.name)}</strong>
            <div style="font-size:var(--text-xs);color:var(--muted-foreground);margin-top:0.25rem">Page ${I.attachmentReview.page} of ${I.attachmentReview.pages} · Thermal peak 38.4°C (Pass)</div>
          </div>
          ${I.attachmentReview.pages > 1 ? `<div style="display:flex;justify-content:space-between;align-items:center">
            ${ui.button({ label: "Previous", size: "sm", variant: "secondary", act: "inbox-att-page", attrs: { "data-dir": "-1" }, disabled: I.attachmentReview.page <= 1, id: "inbox-att-prev" })}
            <span style="font-size:var(--text-xs);color:var(--muted-foreground)" class="tabular">Page ${I.attachmentReview.page} / ${I.attachmentReview.pages}</span>
            ${ui.button({ label: "Next", size: "sm", variant: "secondary", act: "inbox-att-page", attrs: { "data-dir": "1" }, disabled: I.attachmentReview.page >= I.attachmentReview.pages, id: "inbox-att-next" })}
          </div>` : ""}
        </div>`,
    actions: I.attachmentReview.kind === "unsupported"
      ? [
          ui.button({ label: "Close", variant: "secondary", act: "inbox-close-att", id: "inbox-att-close-btn" }),
          ui.button({ label: "Open in Gmail", variant: "primary", act: "inbox-att-gmail", id: "inbox-att-gmail-btn" }),
        ].join("")
      : [
          ui.button({ label: "Close", variant: "secondary", act: "inbox-close-att", id: "inbox-att-close-btn" }),
          ui.button({ label: "Save to Files", variant: "primary", act: "inbox-att-save", id: "inbox-att-save-btn" }),
        ].join(""),
  }) : "";

  const faultBanner = I.messageFault ? ui.banner({
    variant: I.messageFault === "fromPhone" ? "info" : "warn",
    text: I.messageFault === "tooLarge" ? "This message is too large to display here."
      : I.messageFault === "changed" ? "This message changed in Gmail."
        : I.messageFault === "conversationChanged" ? "This conversation changed in Gmail."
          : I.messageFault === "fromPhone" ? "Showing copy saved on this phone."
            : "Couldn’t load message body.",
    action: ui.button({
      label: I.messageFault === "tooLarge" ? "Open in Gmail" : "Retry",
      size: "sm",
      variant: "outline",
      act: "inbox-clear-fault",
      id: "inbox-fault-action",
    }),
    id: "inbox-msg-fault",
  }) : "";

  // Note: Real InboxMessageScreen has NO Star button in the header (Archive, Trash, Mark read/unread, Ask Alpha, Reply, Reply All, Forward)
  return `<div class="view-layer" data-proto-id="view-inbox-message"${P.nativeSuite ? ' data-native-title="Email"' : ""}>
    ${ui.header({
      title: mail.subject || "(no subject)",
      detail: true,
      back: true,
      backAct: "inbox-close-msg", backAttrs: ui.native("Back"),
      backLabel: "Back to Inbox",
      actions: [
        ui.iconBtn({ icon: "archive", ariaLabel: "Archive", act: "inbox-review-change", attrs: { "data-kind": "Archive", "data-ids": mail.id }, id: "inbox-msg-archive" }),
        ui.iconBtn({ icon: "trash", ariaLabel: "Trash", act: "inbox-review-change", attrs: { "data-kind": "Trash", "data-ids": mail.id }, id: "inbox-msg-trash" }),
        ui.iconBtn({ icon: "mailOpen", ariaLabel: mail.unread ? "Mark read" : "Mark unread", act: "inbox-toggle-read", attrs: { "data-id": mail.id }, id: "inbox-msg-unread" }),
      ].join(""),
      id: "inbox-msg-header",
    })}
    <div class="screen-scroll">
      <div class="screen-pad">
        ${faultBanner}
        ${thread.length > 1 ? `<div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem" class="card-quiet" data-proto-id="inbox-thread-bar">
          <span style="font-size:var(--text-xs);color:var(--muted-foreground)" class="tabular">Message ${pos + 1} of ${thread.length}</span>
          <div style="display:flex;gap:0.375rem">
            ${ui.button({ label: "Older", size: "sm", variant: "outline", act: "inbox-thread-step", attrs: { "data-dir": "-1" }, disabled: pos <= 0, id: "inbox-thread-older" })}
            ${ui.button({ label: "Newer", size: "sm", variant: "outline", act: "inbox-thread-step", attrs: { "data-dir": "1" }, disabled: pos >= thread.length - 1, id: "inbox-thread-newer" })}
          </div>
        </div>` : ""}
        <div class="card-quiet" style="display:flex;flex-direction:column;gap:0.25rem" data-proto-id="inbox-msg-meta">
          <div style="font-weight:600;font-size:var(--text-md)">${esc(current.sender || senderName(mail.from))}</div>
          <div style="font-size:var(--text-xs);color:var(--muted-foreground)">From: ${esc(senderAddress(mail.from))}</div>
          <div style="font-size:var(--text-xs);color:var(--muted-foreground)">To: ${esc((mail.to || []).join(", "))}</div>
          ${mail.cc && mail.cc.length ? `<div style="font-size:var(--text-xs);color:var(--muted-foreground)">Cc: ${esc(mail.cc.join(", "))}</div>` : ""}
          ${mail.replyTo ? `<div style="font-size:var(--text-xs);color:var(--muted-foreground)">Reply-To: ${esc(mail.replyTo)}</div>` : ""}
          <div style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(mail.fullDate)}</div>
        </div>
        ${mail.hasRemoteImages && !imagesShown ? ui.banner({
          variant: "info",
          text: "Remote images hidden for privacy.",
          action: ui.button({ label: "Show images", size: "sm", variant: "secondary", act: "inbox-show-images", attrs: { "data-id": mail.id }, id: "inbox-show-images" }),
          id: "inbox-remote-images-banner",
        }) : ""}
        ${mail.attachments && mail.attachments.length ? `<div style="display:flex;flex-direction:column;gap:0.375rem" data-proto-id="inbox-msg-attachments">
          ${mail.attachments.map((att, i) => ui.listRow({
            title: esc(att.name),
            detail: esc(att.size),
            leading: icon("paperclip", "ico-sm"),
            trailing: ui.button({ label: att.kind === "unsupported" ? "Gmail" : "Review", size: "sm", variant: "secondary", act: "inbox-review-att", attrs: { "data-id": mail.id, "data-idx": i }, id: `inbox-att-btn-${i}` }),
            id: `inbox-att-row-${i}`,
          })).join("")}
        </div>` : ""}
        <div style="white-space:pre-line;font-size:var(--text-prose);line-height:var(--leading-message);padding:0.25rem 0.125rem" data-proto-id="inbox-msg-body" data-screen-withheld>${esc(current.body)}</div>
        ${mail.links && mail.links.length ? `<div style="display:flex;flex-direction:column;gap:0.25rem" data-proto-id="inbox-msg-links">
          <span class="list-heading" style="padding-left:0">Links (reviewed before opening)</span>
          ${mail.links.map((lk, i) => `<button type="button" class="list-row" style="border-radius:var(--radius-md);background:var(--secondary)" data-act="inbox-review-link" data-id="${esc(mail.id)}" data-idx="${i}" data-proto-id="inbox-link-${i}">
            ${icon("link", "ico-sm")}
            <span class="list-row-body"><span class="list-row-title" style="color:var(--primary)">${esc(lk.label)}</span>${lk.mismatch ? `<span class="list-row-sub" style="color:var(--warn)">Destination differs from label</span>` : ""}</span>
          </button>`).join("")}
        </div>` : ""}
        <div style="display:flex;flex-wrap:wrap;gap:0.5rem;padding-top:0.5rem" data-proto-id="inbox-msg-actions">
          ${ui.button({ label: "Reply", icon: "reply", variant: "primary", size: "sm", act: "inbox-compose-reply", attrs: { "data-id": mail.id, "data-kind": "Reply", ...ui.native("Reply") }, id: "inbox-reply-btn" })}
          ${replyAllCount > 1 ? ui.button({ label: "Reply all", icon: "reply", variant: "secondary", size: "sm", act: "inbox-compose-reply", attrs: { "data-id": mail.id, "data-kind": "ReplyAll", ...ui.native("Reply all") }, id: "inbox-reply-all-btn" }) : ""}
          ${ui.button({ label: "Forward", icon: "forward", variant: "secondary", size: "sm", act: "inbox-compose-reply", attrs: { "data-id": mail.id, "data-kind": "Forward", ...ui.native("Forward") }, id: "inbox-forward-btn" })}
          ${ui.button({ label: "Ask Alpha", icon: "sparkles", variant: "outline", size: "sm", act: "inbox-ask-alpha",
            attrs: { "data-id": mail.id, "data-story": 'spec/app/inbox/message.md, "Story: Ask Alpha about a message"', "data-quint": "askAlpha" },
            id: "inbox-ask-alpha-btn" })}
        </div>
      </div>
    </div>
    ${linkSheet}
    ${attSheet}
  </div>`;
}

function openInboxAccount(S) {
  S.account.tab = "overview";
  S.account.sheetOpen = true;
}

function renderInbox(S) {
  const I = S.inbox;
  const signedOut = !S.account.signedIn || S.scenario === "signed-out";
  if (!signedOut && I.composeOpen) return renderComposer(S);
  const openMail = !signedOut && I.openId ? I.mails.find((m) => m.id === I.openId) : null;
  if (openMail) return renderMessageView(S, openMail);

  const acc = activeAccount(S);
  const isLoading = S.scenario === "loading";
  const isOffline = S.scenario === "offline";
  const isEmpty = S.scenario === "empty";
  const draftsFolder = I.folder === "DraftsFolder";
  const spamOrTrashUnavailable = (I.folder === "Spam" || I.folder === "Trashed") && !I.searchableSpamTrash;

  const available = P.nativeSuite && !signedOut && !isLoading && !isOffline && Boolean(acc) && !I.selecting && I.selectedAccount !== 0;
  const native = (name) => ui.native(available && name);
  const folderAction = { "data-story": 'spec/app/inbox/index.md, "Story: See my mail"', "data-quint": "chooseFolder" };
  const selected = MORE_FOLDERS.find(([id]) => id === I.folder)?.[1];
  const folders = P.nativeSuite ? FOLDERS : PRIMARY_FOLDERS;
  const unreadAction = I.unreadOnly ? "Show all mail" : "Unread only";
  const q = (I.submittedQuery || "").trim().toLowerCase();
  const visibleMails = (isEmpty || signedOut || !acc || spamOrTrashUnavailable) ? [] : I.mails.filter((m) => {
    if (m.account !== acc.id || I.asideIds.includes(m.id)) return false;
    const folderOk = I.folder === "AllMail" ? m.folder !== "Trashed" && m.folder !== "Spam"
      : I.folder === "Starred" ? m.starred && m.folder !== "Trashed"
        : m.folder === I.folder;
    if (!folderOk || (P.nativeSuite && I.unreadOnly && !m.unread)) return false;
    if (q && !m.subject.toLowerCase().includes(q) && !m.from.toLowerCase().includes(q) && !m.snippet.toLowerCase().includes(q)) return false;
    return true;
  });

  const shelfRows = draftsFolder && acc && !signedOut && !isEmpty
    ? I.shelf.filter((s) => s.account === acc.id)
    : [];

  // In-place search header replaces title and hides folder chips (spec/app/inbox/index.md)
  const headerHtml = I.searchOpen
    ? `<header class="inbox-search-header" data-proto-id="inbox-search-header">
        ${ui.iconBtn({ icon: "chevronLeft", ariaLabel: "Back to inbox", act: "inbox-close-search", id: "inbox-search-back", attrs: native("Close search") })}
        <div class="search-wrap" style="flex:1;margin:0">
          <span class="search-ico">${icon("search", "ico-sm")}</span>
          <input class="search-input" type="search" aria-label="Search mail" placeholder="Search mail" value="${esc(I.query)}" data-input="inbox-query" data-enter="inbox-submit-query"${available ? ' data-native-control="Search mail"' : ""} data-proto-id="inbox-search-input" />
        </div>
        ${I.query ? ui.iconBtn({ icon: "x", ariaLabel: "Clear search", act: "inbox-clear-query", id: "inbox-search-clear", attrs: native("Clear search") }) : ""}
        ${I.query.trim() ? ui.iconBtn({ icon: "search", ariaLabel: "Search", act: "inbox-submit-query", attrs: available ? native("Search") : { "data-screen-withheld": "true" }, id: "inbox-submit-search" }) : ""}
      </header>`
    : ui.header({
        title: "Inbox",
        view: "Inbox",
        actions: [
          ui.iconBtn({ icon: "search", ariaLabel: "Search email", act: "inbox-open-search", id: "inbox-search-btn", attrs: native("Search mail") }),
          !signedOut ? ui.iconBtn({ icon: "pencil", ariaLabel: "Compose", act: "inbox-open-compose", variant: "primary", id: "inbox-compose-btn", attrs: native("New email") }) : "",
          !signedOut ? ui.iconBtn({ icon: "ellipsis", ariaLabel: "Mail options", act: "inbox-toggle-options", id: "inbox-options-btn", attrs: native("More mail options") }) : "",
        ].join(""),
        id: "inbox-header",
      });

  if (signedOut) {
    const landing = ui.emptyState({
      icon: "inbox",
      title: P.nativeSuite ? "Sign in to Alpha" : "Sign in to read mail",
      detail: "Gmail reaches Alpha through your Alpha account. Your language model can stay on this phone.",
      action: ui.button({ label: "Sign in", variant: "primary", act: "inbox-open-account", id: "inbox-signed-out-cta" }),
      id: "inbox-signed-out",
    });
    const title = P.nativeSuite && !I.searchOpen && !S.account.sheetOpen ? ' data-native-title="Sign in to Alpha"' : " data-screen-withheld";
    return `<div class="view-layer" data-proto-id="view-inbox"${title}>${headerHtml}<div class="screen-scroll">${landing}</div></div>`;
  }

  const optionsMenu = I.optionsOpen ? `<div class="mail-options-menu" role="menu" aria-label="Mail options" data-proto-id="inbox-options-menu"${available ? ' data-native-title="Mail options"' : ""}>
    ${available ? ui.button({ label: unreadAction, act: "inbox-unread", attrs: native(unreadAction), variant: "ghost", id: "inbox-opt-unread" }) : ""}
    <button type="button" class="mail-menu-item" role="menuitem" data-act="inbox-refresh"${available ? ' data-native-control="Refresh mail"' : ""} data-proto-id="inbox-opt-refresh">${icon("refresh", "ico-sm")}<span>Refresh</span></button>
    <button type="button" class="mail-menu-item" role="menuitem" data-act="inbox-toggle-select" data-proto-id="inbox-opt-select">${icon("checkCircle", "ico-sm")}<span>${I.selecting ? "Done selecting" : "Select messages"}</span></button>
    <div class="list-heading" style="padding:0.375rem 0.75rem 0.125rem">Accounts</div>
    ${I.accounts.map((a) => `<button type="button" class="mail-menu-item" role="menuitem" data-act="inbox-pick-account" data-id="${a.id}" data-proto-id="inbox-opt-acc-${a.id}">
      ${icon(a.id === I.selectedAccount ? "check" : "inbox", "ico-sm")}<span class="truncate">${esc(a.email)}</span>
    </button>`).join("")}
    <button type="button" class="mail-menu-item" role="menuitem" data-act="inbox-show-chooser" data-proto-id="inbox-opt-chooser">${icon("users", "ico-sm")}<span>Switch account card</span></button>
  </div>` : "";

  const selectBar = I.selecting && !draftsFolder ? `<div class="mail-select-bar" data-proto-id="inbox-select-bar">
    <strong style="font-size:var(--text-sm)">${I.chosenIds.length} selected</strong>
    ${ui.button({ label: "Select all", size: "sm", variant: "ghost", act: "inbox-select-all", id: "inbox-sel-all" })}
    ${I.chosenIds.length ? ui.button({ label: "Clear", size: "sm", variant: "ghost", act: "inbox-select-clear", id: "inbox-sel-clear" }) : ""}
    <span style="flex:1"></span>
    ${I.chosenIds.length ? [
      I.folder === "Archived" || I.folder === "Trashed"
        ? ui.button({ label: "Restore", size: "sm", variant: "secondary", act: "inbox-review-change", attrs: { "data-kind": I.folder === "Archived" ? "Unarchive" : "Untrash", "data-ids": I.chosenIds.join(",") }, id: "inbox-sel-restore" })
        : ui.button({ label: "Archive", size: "sm", variant: "secondary", act: "inbox-review-change", attrs: { "data-kind": "Archive", "data-ids": I.chosenIds.join(",") }, id: "inbox-sel-archive" }),
      I.folder !== "Trashed" ? ui.button({ label: "Trash", size: "sm", variant: "secondary", act: "inbox-review-change", attrs: { "data-kind": "Trash", "data-ids": I.chosenIds.join(",") }, id: "inbox-sel-trash" }) : "",
      ui.button({ label: I.folder === "Starred" ? "Unstar" : "Star", size: "sm", variant: "ghost", act: "inbox-review-change", attrs: { "data-kind": I.folder === "Starred" ? "Unstar" : "Star", "data-ids": I.chosenIds.join(",") }, id: "inbox-sel-star" }),
      ui.button({ label: "Mark read", size: "sm", variant: "ghost", act: "inbox-review-change", attrs: { "data-kind": "MarkRead", "data-ids": I.chosenIds.join(",") }, id: "inbox-sel-read" }),
    ].join("") : ""}
    ${ui.iconBtn({ icon: "x", ariaLabel: "Exit selection", act: "inbox-toggle-select", id: "inbox-sel-done" })}
  </div>` : I.selecting && draftsFolder ? `<div class="mail-select-bar" data-proto-id="inbox-shelf-select-bar">
    <strong style="font-size:var(--text-sm)">${I.shelfChosenIds.length} drafts</strong>
    <span style="flex:1"></span>
    ${I.shelfChosenIds.length ? ui.button({ label: "Delete drafts", size: "sm", variant: "destructive", act: "inbox-shelf-ask-discard", id: "inbox-shelf-del-btn" }) : ""}
    ${ui.iconBtn({ icon: "x", ariaLabel: "Done selecting drafts", act: "inbox-toggle-select", id: "inbox-shelf-sel-done" })}
  </div>` : "";

  let body = "";
  if (I.selectedAccount === 0) {
    body = `<div class="screen-pad" data-proto-id="inbox-account-chooser">
      ${ui.listGroup({
        heading: "Choose a Google account",
        rows: [
          ...I.accounts.map((a) => ui.listRow({
            title: esc(a.email),
            detail: a.grant.send ? "Read, send & organize" : "Read & organize only",
            leading: icon("inbox", "ico-sm"),
            trailing: icon("chevronRight", "ico-sm"),
            act: "inbox-pick-account",
            attrs: { "data-id": a.id },
            id: `inbox-chooser-acc-${a.id}`,
          })),
          ui.listRow({
            title: "Add Google account",
            leading: icon("plus", "ico-sm"),
            act: "toast-msg",
            attrs: { "data-text": "Opens Google OAuth authorization" },
            id: "inbox-chooser-add",
          }),
        ],
      })}
    </div>`;
  } else if (isLoading) {
    body = ui.loadingSkeleton({ rows: 5, id: "inbox-loading" });
  } else if (spamOrTrashUnavailable) {
    body = ui.emptyState({
      icon: "ban",
      title: `${I.folder === "Spam" ? "Spam" : "Trash"} unavailable`,
      detail: "Gmail did not allow searching this folder for the current connection.",
      action: ui.button({ label: "Enable search", size: "sm", variant: "secondary", act: "inbox-enable-spam-search", id: "inbox-enable-spam" }),
      id: "inbox-folder-unavailable",
    });
  } else {
    const banners = [];
    if (isOffline) {
      banners.push(ui.banner({
        variant: "warn",
        text: "Offline · showing saved list",
        action: ui.button({ label: "Retry", size: "sm", variant: "outline", act: "set-scenario", attrs: { "data-scenario": "happy" }, id: "inbox-offline-retry" }),
        id: "inbox-offline-banner",
      }));
    }
    if (I.earlierSend) {
      banners.push(ui.banner({
        variant: I.earlierSend === "unknown" ? "warn" : "info",
        text: I.earlierSend === "sending" ? "Finishing earlier send…" : I.earlierSend === "sent" ? "Earlier email sent." : "Earlier send status unknown.",
        action: ui.button({ label: "Dismiss", size: "sm", variant: "ghost", act: "inbox-dismiss-earlier", id: "inbox-earlier-dismiss" }),
        id: "inbox-earlier-send",
      }));
    }
    if (I.listNotice) {
      banners.push(ui.banner({
        variant: "warn",
        text: I.listNotice === "newerMailMissing" ? "Newer mail may be missing until Refresh." : I.listNotice === "listOutOfDate" ? "List may be out of date." : "Reconnect Gmail on this phone.",
        action: ui.button({ label: "Refresh", size: "sm", variant: "secondary", act: "inbox-refresh", id: "inbox-notice-refresh" }),
        id: "inbox-list-notice",
      }));
    }

    const totalRows = shelfRows.length + visibleMails.length;
    if (totalRows === 0) {
      body = (banners.length ? `<div class="screen-pad" style="padding-bottom:0.5rem">${banners.join("")}</div>` : "") + ui.emptyState({
        icon: "inbox",
        title: q ? "No matching mail" : "All caught up",
        detail: q ? "Try another sender or subject." : `Nothing waiting in ${FOLDERS.find(([k]) => k === I.folder)?.[1] || "this folder"}.`,
        id: "inbox-empty",
      });
    } else {
      const shelfHtml = shelfRows.map((d) => {
        const picked = I.shelfChosenIds.includes(d.id);
        const label = d.to.length ? `Draft to ${d.to.join(", ")}` : "Draft (no recipients)";
        return `<div class="mail-row-wrap" data-screen-withheld data-proto-id="inbox-shelf-row-${esc(d.id)}">
          <button type="button" class="mail-row${picked ? " selected" : ""}" data-act="${I.selecting ? "inbox-shelf-toggle-pick" : "inbox-resume-shelf"}" data-id="${esc(d.id)}" data-proto-id="inbox-shelf-open-${esc(d.id)}">
            <span>${I.selecting ? icon(picked ? "checkCircle" : "info", "ico-xs") : ""}</span>
            <span style="min-width:0;display:flex;flex-direction:column;gap:0.125rem">
              <span class="mail-sender">${esc(label)}</span>
              <span class="mail-subject">${esc(d.subject || "(No subject)")}</span>
              <span class="mail-snippet">${esc(d.body)}</span>
            </span>
            <span class="mail-row-meta"><span>Draft</span></span>
          </button>
        </div>`;
      }).join("");

      const mailsHtml = visibleMails.map((m, index) => {
        const picked = I.chosenIds.includes(m.id);
        const rowAction = I.selecting ? "data-screen-withheld" :
          `data-story='spec/app/inbox/message.md, "Story: Read a message"' data-quint="open" ` +
          (isLoading || isOffline || !acc?.grant.read ? "data-screen-withheld" : `data-screen-label="Open email in position ${index + 1}"`);
        const rowSender = I.folder === "Sent"
          ? `To: ${(m.to || []).join(", ") || "(no recipients)"}`
          : senderName(m.from);
        return `<div class="mail-row-wrap" data-proto-id="mail-row-${esc(m.id)}">
          <button type="button" class="mail-row${m.unread ? " unread" : ""}${picked ? " selected" : ""}" ${rowAction} data-act="${I.selecting ? "inbox-toggle-pick" : "inbox-open-msg"}" data-id="${esc(m.id)}" data-proto-id="mail-open-${esc(m.id)}">
            <span>${I.selecting ? icon(picked ? "checkCircle" : "info", "ico-xs") : m.unread ? `<span class="mail-unread-dot" aria-label="Unread"></span>` : ""}</span>
            <span style="min-width:0;display:flex;flex-direction:column;gap:0.125rem">
              <span class="mail-sender">${esc(rowSender)}</span>
              <span class="mail-subject">${esc(m.subject)}</span>
              <span class="mail-snippet">${esc(m.snippet)}</span>
            </span>
            <span class="mail-row-meta">
              <span>${esc(m.time)}</span>
              <span style="display:inline-flex;gap:0.25rem;align-items:center">
                ${m.hasAttachments ? icon("paperclip", "ico-xs") : ""}
                ${m.starred ? `<span style="color:var(--primary)">${icon("star", "ico-xs")}</span>` : ""}
              </span>
            </span>
          </button>
          ${!I.selecting && I.folder === "Incoming" ? ui.iconBtn({ icon: "archive", ariaLabel: `Archive ${m.subject}`, act: "inbox-review-change", attrs: { "data-kind": "Archive", "data-ids": m.id, "data-screen-withheld": "true" }, id: `mail-swipe-archive-${m.id}` }) : ""}
        </div>`;
      }).join("");

      body = `${banners.length ? `<div class="screen-pad" style="padding-bottom:0.5rem">${banners.join("")}</div>` : ""}
        <div role="list" aria-label="Email messages" data-proto-id="inbox-list">${shelfHtml}${mailsHtml}</div>
        ${I.hasMore && I.folder === "Incoming" && !q ? `<div style="display:flex;justify-content:center;padding:0.75rem">${ui.button({ label: "Load more", size: "sm", variant: "secondary", act: "inbox-load-more", id: "inbox-load-more", attrs: native("Load older messages") })}</div>` : ""}`;
    }
  }

  const changeReviewSheet = I.changeReview ? ui.sheet({
    id: "inbox-change-review",
    title: `${OP_LABELS[I.changeReview.kind] || I.changeReview.kind}?`,
    description: `${I.changeReview.ids.length} ${I.changeReview.ids.length === 1 ? "message" : "messages"} selected`,
    closeAct: "inbox-change-cancel",
    scrimAct: "inbox-change-cancel",
    body: ui.listGroup({
      rows: I.changeReview.ids.map((id) => {
        const m = I.mails.find((x) => x.id === id);
        return ui.listRow({ title: esc(m ? m.subject : id), detail: esc(m ? senderName(m.from) : ""), id: `inbox-rev-${id}` });
      }),
    }),
    actions: [
      ui.button({ label: "Cancel", variant: "secondary", act: "inbox-change-cancel", id: "inbox-change-cancel" }),
      ui.button({
        label: OP_LABELS[I.changeReview.kind] || "Confirm",
        variant: I.changeReview.kind === "Trash" ? "destructive" : "primary",
        act: "inbox-change-confirm",
        id: "inbox-change-confirm",
      }),
    ].join(""),
  }) : "";

  const shelfDiscardDialog = I.shelfDiscardOpen ? ui.dialog({
    id: "inbox-shelf-discard-dialog",
    title: `Discard ${I.shelfChosenIds.length} ${I.shelfChosenIds.length === 1 ? "draft" : "drafts"}?`,
    description: "Removed drafts cannot be recovered from this phone.",
    scrimAct: "inbox-shelf-cancel-discard",
    actions: [
      ui.button({ label: "Keep", variant: "secondary", act: "inbox-shelf-cancel-discard", id: "inbox-shelf-keep" }),
      ui.button({ label: "Discard", variant: "destructive", act: "inbox-shelf-confirm-discard", id: "inbox-shelf-confirm" }),
    ].join(""),
  }) : "";

  const fileOfferSheet = I.fileOffer ? ui.sheet({
    id: "inbox-file-offer",
    title: "Attach file to email?",
    description: `Handed over from ${I.fileOffer.source}`,
    closeAct: "inbox-file-leave",
    scrimAct: "inbox-file-leave",
    body: ui.listGroup({ rows: ui.listRow({ title: esc(I.fileOffer.name), detail: esc(I.fileOffer.size), leading: icon("paperclip", "ico-sm"), id: "inbox-file-offer-row" }) }),
    actions: [
      ui.button({ label: "Leave out", variant: "secondary", act: "inbox-file-leave", id: "inbox-file-leave" }),
      ui.button({ label: "Attach to draft", variant: "primary", act: "inbox-file-take", id: "inbox-file-take" }),
    ].join(""),
  }) : "";

  const suggestionSheet = I.suggestionOffer ? ui.sheet({
    id: "inbox-suggestion-sheet",
    title: "Alpha email suggestion",
    description: `For ${acc ? acc.email : ""} · Review before adding to your draft`,
    closeAct: "inbox-sug-dismiss",
    scrimAct: "inbox-sug-dismiss",
    body: `<div style="display:flex;flex-direction:column;gap:0.5rem">
      ${I.suggestionOffer.tooLong ? ui.alert({ variant: "warn", text: "Suggestion exceeds draft length limit.", id: "inbox-sug-toolong" }) : ""}
      <div class="card-quiet" style="white-space:pre-line;font-size:var(--text-sm)">${esc(I.suggestionOffer.text)}</div>
    </div>`,
    actions: [
      ui.button({ label: "Dismiss", variant: "secondary", act: "inbox-sug-dismiss", id: "inbox-sug-dismiss" }),
      ui.button({ label: "Add", variant: "outline", act: "inbox-sug-use", attrs: { "data-mode": "append" }, disabled: I.suggestionOffer.tooLong, id: "inbox-sug-add" }),
      ui.button({ label: "Replace", variant: "primary", act: "inbox-sug-use", attrs: { "data-mode": "replace" }, disabled: I.suggestionOffer.tooLong, id: "inbox-sug-replace" }),
    ].join(""),
  }) : "";

  return `<div class="view-layer" data-proto-id="view-inbox"${available ? ' data-native-title="' + (I.searchOpen ? "Search mail" : "Inbox") + '"' : ""}>
    ${headerHtml}
    ${optionsMenu}
    ${available && I.unreadOnly ? ui.button({ label: "Clear unread filter", act: "inbox-unread", attrs: native("Clear unread filter"), variant: "ghost" }) : ""}
    ${selectBar}
    ${!I.searchOpen && !signedOut && I.selectedAccount !== 0 ? `<div class="chip-row" data-proto-id="inbox-folder-bar">
      ${folders.map(([k, label]) => ui.chip({ label,
        active: I.folder === k, act: "inbox-folder", attrs: { "data-folder": k, ...folderAction, ...native(k !== "Spam" && label) },
        id: `inbox-folder-${k.toLowerCase()}` })).join("")}
      ${P.nativeSuite ? "" : ui.chip({ label: selected || "More", act: "inbox-more-folders", active: Boolean(selected), icon: "chevronDown",
        attrs: { "aria-label": selected ? selected + ", more folders" : "More folders", "aria-expanded": String(I.foldersOpen), "aria-haspopup": "menu" } })}
    </div>` : ""}
    ${I.foldersOpen ? `<div role="menu" aria-label="Mail folders" class="mail-options-menu" data-proto-id="inbox-folder-menu">
      ${MORE_FOLDERS.map(([id, label]) => `<button type="button" role="menuitemradio" aria-checked="${id === I.folder}" class="mail-menu-item"
        data-act="inbox-folder" data-folder="${id}" data-story='spec/app/inbox/index.md, "Story: See my mail"' data-quint="chooseFolder"
        ${id === I.folder ? "data-screen-withheld" : ""} ${!I.searchableSpamTrash && ["Spam","Trashed"].includes(id) ? "disabled" : ""}>${label}</button>`).join("")}
    </div>` : ""}
    <div class="screen-scroll">${body}</div>
    ${changeReviewSheet}
    ${shelfDiscardDialog}
    ${fileOfferSheet}
    ${suggestionSheet}
  </div>`;
}

function renderMailHomeCard(S) {
  if (S.scenario === "empty" || S.scenario === "signed-out") return "";
  const I = S.inbox;
  const unread = I.mails.filter((m) => m.account === I.selectedAccount && m.folder === "Incoming" && m.unread && !I.asideIds.includes(m.id));
  if (unread.length === 0) return "";
  const lines = unread.slice(0, 2).map((m) => ({ title: m.subject, detail: senderName(m.from) }));
  const meta = S.scenario === "loading"
    ? { text: "Updating…", tone: "quiet" }
    : S.scenario === "offline"
      ? null
      : { text: unread[0].time || "9:42 AM", tone: "quiet" };
  const foot = S.scenario === "offline" ? "Open to retry · last updated 9:42 AM" : "";
  return ui.homeCard({
    iconLabel: `Inbox, ${unread.length}${I.hasMore ? "+" : ""} unread`,
    iconHtml: icon("inbox", "home-card-ico"),
    count: unread.length,
    countMore: Boolean(I.hasMore),
    act: "nav",
    attrs: { "data-view": "Inbox" },
    id: "home-card-mail",
    body: ui.homeCardLines({ lines, meta }) + ui.homeCardFoot(foot),
  });
}

P.registerDomain("inbox", {
  state: () => {
    const base = createInboxState();
    return base;
  },

  views: {
    Inbox: (S) => { syncInboxBadge(S); return renderInbox(S); },
  },

  slots: {
    "home/card:MailCard": (S) => { syncInboxBadge(S); return renderMailHomeCard(S); },
  },

  actions: {
    "inbox-open-account": openInboxAccount,
    "inbox-more-folders": (S) => { S.inbox.optionsOpen = false; S.inbox.foldersOpen = !S.inbox.foldersOpen; },
    "inbox-folder": (S, el) => {
      S.inbox.foldersOpen = false;
      S.inbox.folder = el.dataset.folder;
      if (S.inbox.folder !== "Incoming") S.inbox.unreadOnly = false;
      S.inbox.selecting = false;
      S.inbox.chosenIds = [];
      S.inbox.shelfChosenIds = [];
      S.inbox.optionsOpen = false;
    },
    "inbox-open-search": (S) => { S.inbox.searchOpen = true; S.inbox.selecting = false; S.inbox.optionsOpen = false; S.inbox.foldersOpen = false; },
    "inbox-close-search": (S) => { S.inbox.searchOpen = false; S.inbox.query = ""; S.inbox.submittedQuery = ""; },
    "inbox-submit-query": (S) => {
      if (!S.inbox.query.trim()) return;
      if (!S.account.signedIn || S.scenario === "signed-out") return openInboxAccount(S);
      S.inbox.submittedQuery = S.inbox.query;
    },
    "inbox-unread": (S) => { S.inbox.unreadOnly = !S.inbox.unreadOnly; S.inbox.optionsOpen = false; },
    "inbox-clear-query": (S) => { S.inbox.query = ""; S.inbox.submittedQuery = ""; },
    "inbox-toggle-options": (S) => { S.inbox.foldersOpen = false; S.inbox.optionsOpen = !S.inbox.optionsOpen; },
    "inbox-refresh": (S, el, ctx) => {
      S.inbox.optionsOpen = false;
      S.inbox.listNotice = null;
      ctx.showToast("Inbox refreshed");
    },
    "inbox-toggle-select": (S) => {
      S.inbox.selecting = !S.inbox.selecting;
      S.inbox.chosenIds = [];
      S.inbox.shelfChosenIds = [];
      S.inbox.optionsOpen = false;
    },
    "inbox-pick-account": (S, el) => {
      S.inbox.selectedAccount = Number(el.dataset.id);
      if (P.nativeSuite) Object.assign(S.inbox, { query: "", submittedQuery: "", searchOpen: false, unreadOnly: false });
      S.inbox.folder = "Incoming";
      S.inbox.optionsOpen = false;
      S.inbox.selecting = false;
      S.inbox.chosenIds = [];
      syncInboxBadge(S);
    },
    "inbox-show-chooser": (S) => { S.inbox.selectedAccount = 0; S.inbox.optionsOpen = false; },
    "inbox-enable-spam-search": (S) => { S.inbox.searchableSpamTrash = true; },
    "inbox-load-more": (S, el, ctx) => {
      S.inbox.hasMore = false;
      S.inbox.mails.push({
        id: `e-old-${Date.now()}`, account: S.inbox.selectedAccount, folder: "Incoming",
        from: "Figma <notifications@figma.com>", to: ["alex@alphacompute.ai"], cc: [], replyTo: "",
        subject: "Comment on Home Card Grid", snippet: "Daniel resolved 2 comments on the launcher tile grid.",
        body: "Daniel resolved 2 comments on the launcher tile grid.", time: "Nov 28",
        fullDate: "Friday, November 28, 2026 at 3:12:00 PM EST",
        unread: false, starred: false, hasAttachments: false, hasRemoteImages: false,
        attachments: [], links: [], thread: [{ sender: "Figma", time: "Nov 28", body: "Daniel resolved 2 comments on the launcher tile grid." }],
      });
      ctx.showToast("Loaded earlier mail");
    },
    "inbox-toggle-pick": (S, el) => {
      const id = el.dataset.id;
      const idx = S.inbox.chosenIds.indexOf(id);
      if (idx >= 0) S.inbox.chosenIds.splice(idx, 1);
      else S.inbox.chosenIds.push(id);
    },
    "inbox-select-all": (S) => {
      S.inbox.chosenIds = S.inbox.mails
        .filter((m) => m.account === S.inbox.selectedAccount && (S.inbox.folder === "AllMail" ? m.folder !== "Trashed" : S.inbox.folder === "Starred" ? m.starred : m.folder === S.inbox.folder))
        .map((m) => m.id);
    },
    "inbox-select-clear": (S) => { S.inbox.chosenIds = []; },
    "inbox-open-msg": (S, el) => {
      const m = S.inbox.mails.find((x) => x.id === el.dataset.id);
      if (!m) return;
      m.unread = false;
      S.inbox.openId = m.id;
      S.inbox.threadPos = (m.thread ? m.thread.length : 1) - 1;
      S.inbox.messageFault = S.scenario === "offline" ? "fromPhone" : null;
      S.inbox.optionsOpen = false;
      syncInboxBadge(S);
    },
    "inbox-close-msg": (S) => { S.inbox.openId = null; S.inbox.linkReview = null; S.inbox.attachmentReview = null; },
    "inbox-thread-step": (S, el) => { S.inbox.threadPos += Number(el.dataset.dir) || 0; },
    "inbox-toggle-read": (S, el, ctx) => {
      const m = S.inbox.mails.find((x) => x.id === el.dataset.id);
      if (!m) return;
      m.unread = !m.unread;
      syncInboxBadge(S);
      ctx.showToast(m.unread ? "Marked unread" : "Marked read");
    },
    "inbox-show-images": (S, el) => {
      if (!S.inbox.imagesShownIds.includes(el.dataset.id)) S.inbox.imagesShownIds.push(el.dataset.id);
    },
    "inbox-clear-fault": (S) => { S.inbox.messageFault = null; },
    "inbox-review-link": (S, el) => {
      const m = S.inbox.mails.find((x) => x.id === el.dataset.id);
      const lk = m && m.links && m.links[Number(el.dataset.idx)];
      if (lk) S.inbox.linkReview = { ...lk };
    },
    "inbox-close-link": (S) => { S.inbox.linkReview = null; },
    "inbox-open-link": (S, el, ctx) => {
      const url = S.inbox.linkReview ? S.inbox.linkReview.url : "";
      S.inbox.linkReview = null;
      ctx.showToast(`Opened ${url} in Browser`);
    },
    "inbox-review-att": (S, el) => {
      const m = S.inbox.mails.find((x) => x.id === el.dataset.id);
      const att = m && m.attachments && m.attachments[Number(el.dataset.idx)];
      if (att) S.inbox.attachmentReview = { ...att, page: 1 };
    },
    "inbox-close-att": (S) => { S.inbox.attachmentReview = null; },
    "inbox-att-page": (S, el) => {
      const a = S.inbox.attachmentReview;
      if (a) a.page = Math.max(1, Math.min(a.pages, a.page + (Number(el.dataset.dir) || 0)));
    },
    "inbox-att-save": (S, el, ctx) => {
      const name = S.inbox.attachmentReview ? S.inbox.attachmentReview.name : "File";
      S.inbox.attachmentReview = null;
      ctx.showToast(`Saved ${name} to Files`);
    },
    "inbox-att-gmail": (S, el, ctx) => { S.inbox.attachmentReview = null; ctx.showToast("Opened attachment in Gmail"); },

    // Reviewed mailbox operations (Archive/Trash/Restore/Star/MarkRead) with Undo window
    "inbox-review-change": (S, el) => {
      const ids = String(el.dataset.ids || "").split(",").filter(Boolean);
      if (!ids.length) return;
      S.inbox.changeReview = { kind: el.dataset.kind, ids, changed: false };
    },
    "inbox-change-cancel": (S) => { S.inbox.changeReview = null; },
    "inbox-change-confirm": (S, el, ctx) => {
      const rev = S.inbox.changeReview;
      if (!rev) return;
      S.inbox.changeReview = null;
      const snap = rev.ids.map((id) => {
        const m = S.inbox.mails.find((x) => x.id === id);
        return m ? { id, folder: m.folder, starred: m.starred, unread: m.unread } : null;
      }).filter(Boolean);
      for (const s of snap) {
        const m = S.inbox.mails.find((x) => x.id === s.id);
        if (!m) continue;
        if (rev.kind === "Archive") m.folder = "Archived";
        else if (rev.kind === "Trash") m.folder = "Trashed";
        else if (rev.kind === "Unarchive" || rev.kind === "Untrash") m.folder = "Incoming";
        else if (rev.kind === "Star") m.starred = true;
        else if (rev.kind === "Unstar") m.starred = false;
        else if (rev.kind === "MarkRead") m.unread = false;
        else if (rev.kind === "MarkUnread") m.unread = true;
      }
      if (rev.kind === "Archive" || rev.kind === "Trash") S.inbox.openId = null;
      S.inbox.chosenIds = [];
      S.inbox.selecting = false;
      syncInboxBadge(S);
      const label = `${OP_LABELS[rev.kind] || rev.kind} (${snap.length})`;
      ctx.showToast(label, "Undo", () => {
        for (const s of snap) {
          const m = S.inbox.mails.find((x) => x.id === s.id);
          if (m) { m.folder = s.folder; m.starred = s.starred; m.unread = s.unread; }
        }
        syncInboxBadge(S);
      });
    },
    "inbox-dismiss-earlier": (S) => { S.inbox.earlierSend = null; },

    // Composer, Shelf & Handoffs
    "inbox-open-compose": (S) => {
      S.inbox.composeOpen = true;
      S.inbox.composeKind = "Fresh";
      S.inbox.optionsOpen = false;
      S.inbox.sendOutcome = null;
      S.inbox.draft = localDraft(S.inbox);
    },
    "inbox-compose-reply": (S, el, ctx) => {
      const I = S.inbox;
      const account = activeAccount(S);
      const m = I.mails.find(x => x.id === el.dataset.id && x.account === account?.id);
      if (!m || !account.grant.read || I.openId !== m.id) return;
      const kind = el.dataset.kind || "Reply";
      const toAddr = validEmail(m.replyTo) ? m.replyTo : senderAddress(m.from);
      if (kind !== "Forward" && !validEmail(toAddr)) return ctx.showToast("There’s no address to reply to.");
      const cc = [];
      if (kind === "ReplyAll") {
        const covered = new Set([toAddr.toLowerCase(), account.email.toLowerCase()]);
        for (const recipient of [...m.to, ...m.cc]) {
          const address = senderAddress(recipient);
          const key = address.toLowerCase();
          if (!validEmail(address) || covered.has(key)) continue;
          covered.add(key);
          cc.push(address);
        }
      }
      I.composeOpen = true;
      I.composeKind = kind;
      I.sendOutcome = null;
      I.draft = {
        ...localDraft(I), to: kind === "Forward" ? [] : [toAddr], cc,
        subject: kind === "Forward" ? `Fwd: ${m.subject}` : (m.subject.startsWith("Re:") ? m.subject : `Re: ${m.subject}`),
        body: kind === "Forward" ? `\n\n--- Forwarded message ---\n${m.body}` : "",
        attachments: kind === "Forward" ? (m.attachments ?? []).map(({ name, size }) => ({ name, size })) : [],
      };
    },
    "inbox-resume-shelf": (S, el) => {
      const I = S.inbox;
      const index = I.shelf.findIndex(d => d.id === el.dataset.id && d.account === I.selectedAccount);
      if (index < 0 || I.composeOpen || !activeAccount(S)?.grant.read) return;
      const { composeKind = "Saved", sendOutcome = null, ...draft } = I.shelf.splice(index, 1)[0];
      I.composeOpen = true;
      I.composeKind = composeKind;
      I.sendOutcome = sendOutcome;
      I.draft = { ...draft, revision: draft.revision + 1 };
    },
    "inbox-shelf-toggle-pick": (S, el) => {
      const id = el.dataset.id;
      const i = S.inbox.shelfChosenIds.indexOf(id);
      if (i >= 0) S.inbox.shelfChosenIds.splice(i, 1);
      else S.inbox.shelfChosenIds.push(id);
    },
    "inbox-shelf-ask-discard": (S) => { S.inbox.shelfDiscardOpen = true; },
    "inbox-shelf-cancel-discard": (S) => { S.inbox.shelfDiscardOpen = false; },
    "inbox-shelf-confirm-discard": (S, el, ctx) => {
      S.inbox.shelf = S.inbox.shelf.filter((x) => !S.inbox.shelfChosenIds.includes(x.id));
      S.inbox.shelfChosenIds = [];
      S.inbox.shelfDiscardOpen = false;
      S.inbox.selecting = false;
      ctx.showToast("Discarded selected drafts");
    },
    "inbox-set-aside": (S, el, ctx) => setAside(S.inbox, ctx),
    "inbox-ask-discard": (S) => { S.inbox.discardConfirm = true; },
    "inbox-cancel-discard": (S) => { S.inbox.discardConfirm = false; },
    "inbox-confirm-discard": (S, el, ctx) => {
      S.inbox.shelf = S.inbox.shelf.filter((x) => x.id !== S.inbox.draft.id);
      S.inbox.discardConfirm = false;
      S.inbox.composeOpen = false;
      ctx.showToast("Draft discarded");
    },
    "inbox-toggle-contacts": (S) => { S.inbox.contactsPickerOpen = !S.inbox.contactsPickerOpen; },
    "inbox-toggle-copies": (S) => {
      const draft = S.inbox.draft;
      if (!copiesInUse(draft)) draft.showCopies = !draft.showCopies;
    },
    "inbox-draft-pick-contact": (S, el) => {
      const em = el.dataset.email;
      if (em && !S.inbox.draft.to.includes(em)) S.inbox.draft.to.push(em);
      S.inbox.contactsPickerOpen = false;
    },
    "inbox-draft-commit-rcpt": (S, el) => {
      const field = el.dataset.field || "to";
      const val = (S.inbox.draft[`${field}Input`] || "").trim();
      if (val && !S.inbox.draft[field].includes(val)) S.inbox.draft[field].push(val);
      editDraftText(S.inbox.draft, `${field}Input`, "");
    },
    "inbox-draft-rm-rcpt": (S, el) => {
      const field = el.dataset.field;
      if (S.inbox.draft[field]) S.inbox.draft[field].splice(Number(el.dataset.idx), 1);
    },
    "inbox-draft-attach": (S) => {
      if (S.inbox.draft.attachments.length >= 3) { S.inbox.draft.refusal = "noRoom"; return; }
      S.inbox.draft.refusal = null;
      S.inbox.draft.attachments.push({ name: `attachment-${S.inbox.draft.attachments.length + 1}.pdf`, size: "1.1 MB" });
    },
    "inbox-draft-detach": (S, el) => { S.inbox.draft.attachments.splice(Number(el.dataset.idx), 1); S.inbox.draft.refusal = null; },
    "inbox-turn-on-sending": (S, el, ctx) => {
      const acc = S.inbox.accounts.find((a) => a.id === S.inbox.draft.account);
      if (acc) acc.grant.send = true;
      ctx.showToast("Sending enabled for this account");
    },
    "inbox-clash-mine": (S, el, ctx) => { S.inbox.draft.gmailSync = "unsaved"; ctx.showToast("Restored your edits"); },
    "inbox-clash-saved": (S, el, ctx) => { S.inbox.draft.gmailSync = "saved"; ctx.showToast("Loaded latest Gmail draft"); },
    "inbox-prepare-send": (S) => { S.inbox.draftReview = { op: "send", repeat: false, changed: false }; },
    "inbox-prepare-save-gmail": (S) => { S.inbox.draftReview = { op: S.inbox.draft.gmailSync === "saved" ? "replace" : "save", repeat: false, changed: false }; },
    "inbox-prepare-del-gmail": (S) => { S.inbox.draftReview = { op: "deleteCopy", repeat: false, changed: false }; },
    "inbox-draft-review-cancel": (S) => { S.inbox.draftReview = null; },
    "inbox-draft-review-confirm": (S, el, ctx) => {
      const rev = S.inbox.draftReview;
      if (!rev) return;
      S.inbox.draftReview = null;
      const d = S.inbox.draft;
      if (rev.op === "save" || rev.op === "replace") {
        d.gmailSync = "saved";
        ctx.showToast("Draft saved to Gmail");
        return;
      }
      if (rev.op === "deleteCopy") {
        d.gmailSync = "none";
        ctx.showToast("Deleted Gmail draft copy");
        return;
      }
      if (S.scenario === "offline") {
        S.inbox.sendOutcome = "unknown";
        return;
      }
      const acc = S.inbox.accounts.find((a) => a.id === d.account) || S.inbox.accounts[0];
      S.inbox.mails.unshift({
        id: `e${Date.now()}`, account: d.account, folder: "Sent",
        from: `Alex Rivera <${acc.email}>`, to: [...d.to], cc: [...d.cc], replyTo: "",
        subject: d.subject || "(No subject)", snippet: d.body.slice(0, 72), body: d.body,
        time: "Just now", fullDate: "Tuesday, December 2, 2026 at 9:48:00 AM EST",
        unread: false, starred: false, hasAttachments: d.attachments.length > 0, hasRemoteImages: false,
        attachments: d.attachments.map((a) => ({ ...a, kind: "pdf", pages: 1 })), links: [],
        thread: [{ sender: "Alex Rivera", time: "Just now", body: d.body }],
      });
      S.inbox.shelf = S.inbox.shelf.filter((x) => x.id !== d.id);
      S.inbox.composeOpen = false;
      ctx.showToast("Message sent");
    },
    "inbox-check-sent": (S) => { S.inbox.sendOutcome = "notSent"; },
    "inbox-dismiss-outcome": (S) => {
      const I = S.inbox;
      if (Object.hasOwn(draftTitles, I.composeKind)) I.draft.sendPending = ["unknown", "sending", "sent", "foundSent"].includes(I.sendOutcome);
      I.sendOutcome = null;
    },
    "inbox-demo-suggestion": (S) => {
      S.inbox.optionsOpen = false;
      S.inbox.suggestionOffer = {
        text: "Hi Maya,\n\nThursday at 2:00 PM in Studio B works well. I'll bring the rev C enclosure and thermal bench summary.\n\nBest,\nAlex",
        from: "alpha", source: "Ask Alpha", tooLong: false,
      };
    },
    "inbox-sug-dismiss": (S) => { S.inbox.suggestionOffer = null; },
    "inbox-sug-use": (S, el, ctx) => {
      const offer = S.inbox.suggestionOffer;
      if (!offer) return;
      const mode = el.dataset.mode;
      S.inbox.draft.body = mode === "append" && S.inbox.draft.body ? `${S.inbox.draft.body}\n\n${offer.text}` : offer.text;
      S.inbox.suggestionOffer = null;
      S.inbox.composeOpen = true;
      ctx.showToast(mode === "append" ? "Added suggestion to draft" : "Replaced draft text");
    },
    "inbox-demo-file-offer": (S) => {
      S.inbox.optionsOpen = false;
      S.inbox.fileOffer = { name: "alpha-v4-enclosure.png", size: "4.1 MB", source: "Photos" };
    },
    "inbox-file-leave": (S) => { S.inbox.fileOffer = null; },
    "inbox-file-take": (S, el, ctx) => {
      const f = S.inbox.fileOffer;
      if (f) S.inbox.draft.attachments.push({ name: f.name, size: f.size });
      S.inbox.fileOffer = null;
      S.inbox.composeOpen = true;
      ctx.showToast("Attached to draft");
    },
  },

  inputs: {
    "inbox-query": (S, el) => { S.inbox.query = el.value; },
    "inbox-recipient": (S, el) => {
      const field = el.dataset.field;
      S.inbox.draft[field + "Input"] = el.value;
      S.inbox.draft[field] = el.value.split(/[,;]/).map(value => value.trim()).filter(Boolean);
    },
    "inbox-draft-rcpt": (S, el) => editDraftText(S.inbox.draft, `${el.dataset.field}Input`, el.value),
    "inbox-draft-subject": (S, el) => editDraftText(S.inbox.draft, "subject", el.value),
    "inbox-draft-body": (S, el) => editDraftText(S.inbox.draft, "body", el.value),
  },

  changes: {
    "inbox-draft-from": (S, el) => editDraftText(S.inbox.draft, "account", Number(el.value)),
  },

  scenarios: {
    "signed-out": (S) => { S.inbox = createInboxState().inbox; syncInboxBadge(S); },
    "*": (S) => { S.inbox.optionsOpen = false; S.inbox.foldersOpen = false; syncInboxBadge(S); },
  },

  onBack: (S, ctx) => {
    if (S.view !== "Inbox" || S.account.sheetOpen) return false;
    const I = S.inbox;
    if (I.fileOffer) { I.fileOffer = null; return true; }
    if (I.suggestionOffer) { I.suggestionOffer = null; return true; }
    if (I.changeReview) { I.changeReview = null; return true; }
    if (I.draftReview) { I.draftReview = null; return true; }
    if (I.discardConfirm) { I.discardConfirm = false; return true; }
    if (I.shelfDiscardOpen) { I.shelfDiscardOpen = false; return true; }
    if (I.linkReview) { I.linkReview = null; return true; }
    if (I.attachmentReview) { I.attachmentReview = null; return true; }
    if (I.composeOpen && S.assistantDetent !== "Bar") return false;
    if (I.contactsPickerOpen) { I.contactsPickerOpen = false; return true; }
    if (I.composeOpen) { setAside(I, ctx); return true; }
    if (I.openId) { I.openId = null; return true; }
    if (I.optionsOpen) { I.optionsOpen = false; return true; }
    if (I.foldersOpen) { I.foldersOpen = false; return true; }
    if (I.searchOpen) { I.searchOpen = false; I.query = ""; I.submittedQuery = ""; return true; }
    if (I.selecting) { I.selecting = false; I.chosenIds = []; I.shelfChosenIds = []; return true; }
    return false;
  },
});
})();
