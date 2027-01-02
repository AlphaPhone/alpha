(() => {
const P = (window.AlphaProto = window.AlphaProto || {});
const { ui, icon, alphaMark, svgAvatar } = P;
const { esc } = ui;

const MAX_DIAL_DIGITS = 40;
const KEYPAD_KEYS = [
  ["1", ""], ["2", "ABC"], ["3", "DEF"],
  ["4", "GHI"], ["5", "JKL"], ["6", "MNO"],
  ["7", "PQRS"], ["8", "TUV"], ["9", "WXYZ"],
  ["*", ""], ["0", "+"], ["#", ""],
];

function keypadDigits(number) {
  const digits = (number || "").replace(/[\s().–‑-]/g, "");
  return digits.length <= MAX_DIAL_DIGITS && !/[^\d+*#]|\d\+|\+.*\+/.test(digits) ? digits : "";
}

function initialsOf(name) {
  return String(name || "?").trim().split(/\s+/).map((w) => w[0] || "").join("").slice(0, 2).toUpperCase() || "?";
}

function fmtClock(sec) {
  const n = Math.max(0, Math.floor(sec || 0));
  const m = Math.floor(n / 60);
  const s = String(n % 60).padStart(2, "0");
  return `${m}:${s}`;
}

function syncCommsBadges(S) {
  if (!S.badges) return;
  const unheard = S.comms.voicemailReady && S.comms.voicemails.some((v) => !v.heard);
  const unreadThreads = (S.comms.smsThreads || []).filter((t) => t.unread).length;
  S.badges.Phone = unheard ? { dot: true } : null;
  S.badges.Messages = unreadThreads > 0 ? { count: unreadThreads } : null;
}

function createCommsState() {
  return {
    comms: {
      // Phone
      phoneTab: "Recents", // "Recents" | "Keypad" | "Voicemail"
      phoneFilter: "AllCalls", // "AllCalls" | "MissedCalls"
      phoneQuery: "",
      phoneLogAccess: "granted",
      phoneLogFailed: false,
      phoneCarrier: "ready", // "ready" | "emergency-only"
      phoneNumber: "",
      phoneDialBanner: null, // null | "failed" | "unconfirmed"
      voicemailReady: true,
      openVoicemailId: null,
      voicemailPlaying: false,
      voicemailPos: 0,
      voicemailConfirmDelete: false,
      voicemailBanner: null, // null | "queued" | "kept" | "unconfirmed" | "not-deleted"
      recents: [
        { id: "rc1", name: "Daniel Park", number: "+1 (415) 555-0194", type: "missed", time: "9:18 AM", hue: 210 },
        { id: "rc2", name: "Maya Chen", number: "+1 (415) 555-0183", type: "outgoing", time: "Yesterday", hue: 264 },
        { id: "rc3", name: "Elena Rostova", number: "+1 (415) 555-0148", type: "incoming", time: "Nov 30", hue: 150 },
        { id: "rc4", name: "Marcus Vance", number: "+1 (650) 555-0122", type: "missed", time: "Nov 29", hue: 30 },
      ],
      voicemails: [
        {
          id: "vm1", name: "Daniel Park", number: "+1 (415) 555-0194", time: "9:19 AM",
          duration: 24, heard: false, hue: 210,
          transcript: "Hey, uploaded the revised Denton optical size metrics for 150% text scale. Call me when you take a look.",
          transcriptState: "loaded", // "loaded" | "transcribing" | "failed" | "unavailable"
          audioState: "loaded", // "loaded" | "loading" | "failed"
        },
        {
          id: "vm2", name: "Studio B Desk", number: "+1 (415) 555-0109", time: "Yesterday",
          duration: 18, heard: true, hue: 290,
          transcript: "Your Shenzhen prototype parcel arrived at receiving. Ready for pickup anytime today.",
          transcriptState: "loaded",
          audioState: "loaded",
        },
      ],
      // Live call (CallStrip & stage controls)
      call: null, // { id, name, number, phase: "Dialing"|"Incoming"|"Active"|"Held"|"Ended", seconds, muted, speaker, expanded, emergency }
      // Settings -> Phone details
      phoneDetails: {
        access: "granted", // "granted" | "ask" | "settings"
        simState: "listed", // "listed" | "none" | "failed"
        phoneAlpha: true,
        smsAlpha: true,
        voicemailSetup: "VoicemailOn", // "VoicemailOn" | "VoicemailNotSetUp" | "VoicemailNotOffered"
        lines: [
          { slot: 0, simName: "Primary eSIM", carrier: "Alpha Mobile", number: "+1 (415) 555-0100", network: "5G", roaming: false, signal: 4, embedded: true, imei: "" },
        ],
      },

      // Messages (SMS/MMS)
      smsPane: "Threads", // "Threads" | "Conversation" | "New"
      smsAccess: "granted", // "granted" | "ask" | "settings"
      smsSendAccess: "granted", // "granted" | "ask" | "settings"
      smsSearchOpen: false,
      smsQuery: "",
      smsFilter: "AllThreads", // "AllThreads" | "UnreadThreads"
      smsOpenThreadId: null,
      smsSelectedMsgId: null,
      smsPeopleSheetOpen: false,
      smsDrafts: { s1: "" },
      smsAttachments: [],
      smsDictating: false,
      smsSelectedSim: "SIM 1",
      smsMultiSim: false,
      smsDraftConflict: false,
      smsSendStatus: null, // null | "sending" | "unconfirmed" | "failed" | "sent"
      smsAlphaDraft: {
        threadId: "s1",
        text: "On my way down in five minutes — bringing the rev C enclosure.",
      },
      smsNewTo: [],
      smsNewQuery: "",
      smsNewBody: "",
      smsThreads: [
        {
          id: "s1", ...(P.nativeSuite ? { systemThread: true } : {}), name: "Maya Chen", addresses: ["+1 (415) 555-0183"], group: false, hue: 264,
          time: "9:35 AM", unread: true,
          messages: [
            { id: "sm1", dir: "in", sender: "Maya Chen", body: "Prototype batch cleared customs and landed at Studio B.", time: "9:22 AM", date: "Today", status: "sent" },
            { id: "sm2", dir: "out", sender: "You", body: "Amazing news. Are thermal logs in Drive?", time: "9:28 AM", date: "Today", status: "delivered" },
            { id: "sm3", dir: "in", sender: "Maya Chen", body: "At the coffee bar downstairs whenever you're ready.", time: "9:35 AM", date: "Today", status: "sent" },
          ],
        },
        {
          id: "s2", ...(P.nativeSuite ? { systemThread: true } : {}), name: "Elena Rostova", addresses: ["+1 (415) 555-0148"], group: false, hue: 150,
          time: "8:50 AM", unread: true,
          messages: [
            { id: "sm4", dir: "in", sender: "Elena Rostova", body: "Pilot carrier SIM activated cleanly on build 412.", time: "8:50 AM", date: "Today", status: "sent", attachments: 1 },
          ],
        },
        {
          id: "s3", ...(P.nativeSuite ? { systemThread: true } : {}), name: "Hardware Pilot", addresses: ["+1 (415) 555-0183", "+1 (650) 555-0122"], group: true, hue: 30,
          time: "Yesterday", unread: false,
          messages: [
            { id: "sm5", dir: "in", sender: "Marcus Vance", body: "OTA signature verified on both Pixel test units.", time: "4:12 PM", date: "Yesterday", status: "sent" },
            { id: "sm6", dir: "in", sender: "Maya Chen", body: "Great — locking build 412 for Thursday demo.", time: "4:15 PM", date: "Yesterday", status: "sent" },
            { id: "sm7", dir: "out", sender: "You", body: "Confirmed, let's keep notifications quiet overnight.", time: "4:20 PM", date: "Yesterday", status: "delivered" },
          ],
        },
      ],

      // Contacts
      contactsAccess: "granted", // "granted" | "ask" | "settings"
      contactsFromPhone: false,
      contactsFilter: "",
      contactsOpenId: null,
      contactsConfirmDelete: false,
      contactsEditor: null, // null | { mode: "Adding"|"Changing", id?, givenName, familyName, phones:[], emails:[], notes, notable: true, problem: null }
      contactsList: [
        { id: "ct1", ...(P.nativeSuite ? { favorite: true } : {}), givenName: "Daniel", familyName: "Park", name: "Daniel Park", hue: 210, phones: [{ number: "+1 (415) 555-0194", type: "Mobile" }], emails: [{ address: "daniel@forma.studio", type: "Work" }], notes: "Design partner at Forma Studio" },
        { id: "ct2", givenName: "Elena", familyName: "Rostova", name: "Elena Rostova", hue: 150, phones: [{ number: "+1 (415) 555-0148", type: "Mobile" }], emails: [{ address: "elena@alphacompute.ai", type: "Work" }], notes: "Hardware & RF lead" },
        { id: "ct3", givenName: "Marcus", familyName: "Vance", name: "Marcus Vance", hue: 30, phones: [{ number: "+1 (650) 555-0122", type: "Work" }], emails: [{ address: "marcus@alphacompute.ai", type: "Work" }], notes: "Kernel & OTA releases" },
        { id: "ct4", givenName: "Maya", familyName: "Chen", name: "Maya Chen", hue: 264, phones: [{ number: "+1 (415) 555-0183", type: "Mobile" }, { number: "+1 (415) 555-0199", type: "Work" }], emails: [{ address: "maya@alphacompute.ai", type: "Work" }], notes: "Product lead" },
      ],
      // Agent contact/comms review (assistant/contacts inline & contacts/requestCard overlay)
      contactRequest: null,
      // Example shape: { id, ask: "ChangeContact"|"DeleteContact"|"Dial"|"Text", stage: "Choosing"|"Shown", contactId, name, number, text, changedOnPhone, emergencyBlocked, choices:[], diffLines:[] }
      dockQuery: "",
    },
  };
}

function buildSampleContactRequest(kind = "ChangeContact") {
  if (kind === "Choosing") {
    return {
      id: "cr-choose",
      ask: "Dial",
      stage: "Choosing",
      changedOnPhone: false,
      choices: [
        { contactId: "ct4", name: "Maya Chen", number: "+1 (415) 555-0183", detail: "Mobile" },
        { contactId: "ct4", name: "Maya Chen", number: "+1 (415) 555-0199", detail: "Work" },
      ],
    };
  }
  if (kind === "Text") {
    return {
      id: "cr-text",
      ask: "Text",
      stage: "Shown",
      contactId: "ct4",
      name: "Maya Chen",
      number: "+1 (415) 555-0183",
      text: "Running 5 minutes behind — I have the thermal bench logs and both Pixel pilot units ready for the 2:00 PM Studio B hardware demo. See you at the coffee bar shortly!",
      linkedSegments: 2,
      changedOnPhone: false,
    };
  }
  return {
    id: "cr-change",
    ask: "ChangeContact",
    stage: "Shown",
    contactId: "ct1",
    name: "Daniel Park",
    number: "+1 (415) 555-0194",
    changedOnPhone: false,
    diffLines: [
      { kind: "keep", text: "Keep +1 (415) 555-0194" },
      { kind: "remove", text: "Remove daniel@forma.studio" },
      { kind: "add", text: "Add daniel.park@forma.design" },
      { kind: "add", text: "Add +1 (415) 555-0177" },
    ],
  };
}

function callBarWords(call) {
  if (!call) return "";
  if (call.phase === "Dialing") return "Calling…";
  if (call.phase === "Incoming") return "Incoming call";
  if (call.phase === "Held") return "On hold";
  if (call.phase === "Ended") return "Call ended";
  return `On call · ${fmtClock(call.seconds)}`;
}

function standaloneCall(S) {
  const call = S.comms.call;
  return P.nativeSuite && S.view === "Phone" && S.assistantDetent === "Bar" &&
    S.comms.phoneDetails.phoneAlpha && call?.phase !== "Ended" ? call : null;
}

function shownCall(S, el) {
  const call = S.comms.call;
  if (!call || call.phase === "Ended" || (el.dataset.id && call.id !== el.dataset.id)) return null;
  if (el.dataset.phase && (!standaloneCall(S)?.expanded || call.phase !== el.dataset.phase)) return null;
  return call;
}

function currentRing(S, el) {
  const call = shownCall(S, el);
  return (standaloneCall(S)?.expanded || (S.assistantDetent === "Sheet" && P.COMMS_VIEWS.has(S.view))) &&
    call?.phase === "Incoming" && call.emergency === false && call.id === el.dataset.id;
}

function renderStandaloneCall(S, call) {
  const incoming = call.phase === "Incoming";
  const held = call.phase === "Held";
  const attrs = { "data-id": call.id, "data-phase": call.phase };
  const control = (label, glyph, act, pressed) => ui.button({
    label, icon: glyph, act, id: act, variant: "secondary",
    attrs: { ...attrs, "aria-pressed": pressed === undefined ? undefined : String(pressed) },
  });
  return `<div class="view-layer phone-call-view" data-proto-id="view-phone" data-screen-withheld>
    <section class="phone-live" data-proto-id="phone-call-controls" aria-label="${incoming ? "Incoming call" : "Ongoing call"}">
      <div class="phone-live-caller" data-keep-scroll data-proto-id="phone-caller">
        ${svgAvatar(initialsOf(call.name), 210, "avatar avatar-lg")}
        <span class="tabular">${esc(callBarWords(call))}</span>
        <h1>${esc(call.name)}</h1>
        ${call.name !== call.number ? `<span>${esc(call.number)}</span>` : ""}
      </div>
      <div class="phone-live-actions">
        ${incoming ? "" : `<div class="phone-live-tools">
          ${control("Mute", call.muted ? "micOff" : "mic", "call-toggle-mute", call.muted)}
          ${control("Speaker", "volume", "call-toggle-speaker", call.speaker)}
          ${control("Notes", "notes", "call-notes")}
        </div>`}
        <div class="phone-live-buttons">
          ${incoming || held ? ui.iconBtn({ icon: "phone", variant: "dial", ariaLabel: held ? "Resume call" : "Answer call",
            act: held ? "call-resume" : "call-answer", attrs, id: held ? "call-resume-btn" : "call-answer-btn" }) : ""}
          ${ui.iconBtn({ icon: "phoneOff", variant: "danger", ariaLabel: incoming ? "Decline call" : "End call",
            act: incoming ? "call-decline" : "call-end", attrs, id: incoming ? "call-decline-btn" : "call-stage-hangup" })}
        </div>
      </div>
    </section>
    ${renderCommsBar(S, { value: S.comms.phoneAsk || "", inputKey: "phone-ask", enterAct: "phone-ask" })}
  </div>`;
}

function renderCallStrip(S, stage = false) {
  const call = S.comms.call;
  if (!call) return "";
  const isComms = P.COMMS_VIEWS.has(S.view);
  if (stage && !isComms) return "";
  if (!stage && isComms) return "";
  if (standaloneCall(S)) {
    if (call.expanded) return "";
    return `<div class="call-strip-stage" data-screen-withheld>
      <div class="call-strip">
        <button type="button" class="call-strip-main" data-act="call-toggle-stage" data-id="${esc(call.id)}"
          aria-label="Return to call" data-proto-id="phone-stage-return">
          ${icon("phone", "ico-sm")}<span class="truncate">${esc(call.name)} · ${esc(callBarWords(call))}</span>
          <span>Return</span>
        </button>
      </div>
    </div>`;
  }
  if (call.phase === "Incoming") {
    if (!stage || S.assistantDetent !== "Sheet" || call.emergency !== false) return "";
    const attrs = {
      "data-id": call.id,
      "data-story": 'spec/app/phone/comms.md, "Story: Answer or decline a call while I talk to Alpha"',
      "data-quint": "ringChosen",
    };
    return `<div class="call-stage-card" role="group" aria-label="Incoming call" data-screen-withheld>
      <span>Incoming call</span>
      ${ui.button({ label: "Decline", variant: "outline", act: "call-decline", id: "call-decline-btn", attrs })}
      ${ui.button({ label: "Answer", variant: "primary", act: "call-answer", id: "call-answer-btn", attrs })}
    </div>`;
  }
  const ended = call.phase === "Ended";
  const held = call.phase === "Held";
  const words = callBarWords(call);
  const stripHtml = `<div class="call-strip${ended ? " ended" : held ? " held" : ""}" role="region" aria-label="Ongoing call" data-proto-id="${stage ? "phone-stage-strip" : "phone-overlay-strip"}">
    <button type="button" class="call-strip-main" data-act="call-toggle-stage" ${ended ? "disabled" : ""} aria-label="${esc(ended ? words : `Return to call, ${words}`)}" data-proto-id="${stage ? "phone-stage-return" : "phone-overlay-return"}">
      ${icon("phone", "ico-sm")}
      <span class="truncate tabular">${esc(call.name)} · ${esc(words)}</span>
    </button>
    ${ended ? "" : `<button type="button" class="call-strip-end" data-act="call-end" aria-label="End call" data-proto-id="${stage ? "phone-stage-end" : "phone-overlay-end"}">${icon("phoneOff", "ico-sm")}</button>`}
  </div>`;

  if (!stage) return stripHtml;

  const controls = !ended && call.expanded ? `<div class="call-stage-card" data-proto-id="phone-call-controls">
    <div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem">
      <div style="min-width:0">
        <div style="font-weight:600;font-size:var(--text-md)" class="truncate">${esc(call.name)}</div>
        <div style="font-size:var(--text-caption);color:var(--muted-foreground)" class="tabular">${esc(call.number)} · ${esc(words)}</div>
      </div>
      ${ui.statusDot({ status: held ? "warn" : "ok", label: held ? "Held" : "Connected" })}
    </div>
    <div class="call-stage-controls">
      <button type="button" class="call-ctrl-btn${call.muted ? " active" : ""}" data-act="call-toggle-mute" aria-pressed="${call.muted}" data-proto-id="call-mute-btn">
        ${icon(call.muted ? "micOff" : "mic", "ico-sm")}<span>${call.muted ? "Muted" : "Mute"}</span>
      </button>
      <button type="button" class="call-ctrl-btn${call.speaker ? " active" : ""}" data-act="call-toggle-speaker" aria-pressed="${call.speaker}" data-proto-id="call-speaker-btn">
        ${icon("volume", "ico-sm")}<span>Speaker</span>
      </button>
      <button type="button" class="call-ctrl-btn${held ? " active" : ""}" data-act="call-toggle-hold" aria-pressed="${held}" data-proto-id="call-hold-btn">
        ${icon(held ? "play" : "pause", "ico-sm")}<span>${held ? "Resume" : "Hold"}</span>
      </button>
      <button type="button" class="call-ctrl-btn danger" data-act="call-end" data-proto-id="call-stage-hangup">
        ${icon("phoneOff", "ico-sm")}<span>End</span>
      </button>
    </div>
  </div>` : "";

  return `<div class="call-strip-stage" data-proto-id="phone-stage">${stripHtml}${controls}</div>`;
}

function nativeCommsSearch(label, value, input, clear, offered) {
  return `<div class="prod-wrap" style="padding:0 1rem 0.5rem">
    <input class="field" style="flex:1;min-width:0" type="search" aria-label="${esc(label)}" placeholder="${esc(label)}" value="${esc(value)}"
      data-input="${input}" data-proto-id="${input}-search"${offered ? ` data-native-control="${esc(label)}"` : ""} />
    ${value ? ui.iconBtn({ icon: "x", ariaLabel: "Clear search", act: clear, attrs: ui.native(offered && "Clear search"), id: clear }) : ""}
  </div>`;
}

function nativeCommsField(label, key, value, type = "text", attrs = "", offered = true) {
  const props = `class="field" id="${key}" data-input="${key}" data-proto-id="${key}"${offered ? ` data-native-control="${label}"` : ""}${attrs}`;
  return `<label class="prod-field-group" for="${key}">
    <span class="prod-field-label">${label}</span>
    ${type === "multiline" ? `<textarea ${props} rows="3">${esc(value)}</textarea>` : `<input ${props} type="${type}" value="${esc(value)}">`}
  </label>`;
}

function nativePhoneContacts(C, offered, empty) {
  const q = C.phoneQuery.trim().toLowerCase();
  const contacts = C.contactsAccess !== "granted" || empty ? [] : C.contactsList
    .filter(c => c.name.toLowerCase().includes(q) || c.phones.some(p => p.number.includes(q)))
    .sort((a, b) => a.name.localeCompare(b.name));
  const section = (rows, favorite) => rows.length ? ui.listGroup({
    heading: favorite ? "Favorites" : "Contacts",
    rows: rows.map((c, i) => ui.listRow({
      title: esc(c.name), leading: svgAvatar(initialsOf(c.name), c.hue), act: "phone-contact-details",
      attrs: { "data-id": c.id, ...ui.native(offered && `Open ${favorite ? "favorite " : ""}contact in position ${i + 1}`) },
      id: `phone-${favorite ? "favorite" : "contact"}-${i + 1}`,
    })),
  }) : "";
  return `<div class="screen-pad">
    ${ui.button({ label: "New contact", icon: "plus", act: "phone-new-contact", attrs: ui.native(offered && "New contact"), id: "phone-contact-add" })}
    ${!q ? section(contacts.filter(c => c.favorite), true) : ""}
    ${section(contacts, false) || ui.emptyState({ icon: "contacts", title: C.contactsAccess === "granted" ? "No contacts" : "Contacts off" })}
  </div>`;
}

function nativePhoneModal(C) {
  const draft = C.phoneContactDraft;
  const field = (label, key, value, type) => nativeCommsField(label, key, value, type, "", !C.call);
  if (draft) return ui.dialog({
    title: "New contact", id: "phone-new-contact", scrimAct: "phone-close-contact",
    body: `<div class="screen-pad"${C.call ? "" : ' data-native-title="New contact"'}>
      ${field("Name", "phone-contact-name", draft.name)}
      ${field("Phone", "phone-contact-phone", draft.phone, "tel")}
      ${field("Label (optional)", "phone-contact-label", draft.label)}
    </div>`,
    actions: ui.button({ label: "Cancel", act: "phone-close-contact", attrs: ui.native(!C.call && "Cancel"), variant: "outline" }) +
      ui.button({ label: "Save", act: "phone-save-contact", disabled: !draft.name.trim() || !draft.phone.trim() }),
  });
  const contact = C.contactsAccess === "granted" && C.contactsList.find(c => c.id === C.phoneContactId);
  if (!contact) return "";
  return ui.sheet({
    title: "Contact details", id: "phone-contact-details", scrimAct: "phone-close-contact",
    closeAct: "phone-close-contact", closeAttrs: ui.native(!C.call && "Close contact details"),
    body: `<div class="screen-pad"${C.call ? "" : ' data-native-title="Contact details"'}>
      <strong>${esc(contact.name)}</strong>
      ${contact.phones.map(p => ui.listRow({ title: esc(p.number), detail: esc(p.type) })).join("")}
    </div>`,
  });
}

function nativeRecentActions(C, row, offered) {
  const contact = C.contactsAccess === "granted" && C.contactsList.find(c =>
    c.phones.some(p => p.number.replace(/\D/g, "") === row.number.replace(/\D/g, "")));
  return `<div class="prod-wrap" style="padding:0 1rem 0.5rem">
    ${ui.button({ label: "Call", icon: "phone", act: "phone-dial-recent", attrs: { "data-id": row.id } })}
    ${contact ? ui.button({ label: "Contact", act: "phone-contact-details",
      attrs: { "data-id": contact.id, ...ui.native(offered && "Contact") } }) :
      row.number.trim() ? ui.button({ label: "Save", act: "phone-new-contact",
        attrs: { "data-id": row.id, ...ui.native(offered && "Save") } }) : ""}
  </div>`;
}

function renderPhoneTabs(S, activeTab, rightActions = "", offered = false) {
  const C = S.comms;
  const unheard = C.voicemails.some((v) => !v.heard);
  const items = [
    { id: "Recents", label: "Recents", ico: "history" },
    { id: "Keypad", label: "Keypad", ico: "grid" },
    ...(C.voicemailReady ? [{ id: "Voicemail", label: "Voicemail", ico: "voicemail", dot: unheard }] : []),
    { id: "Contacts", label: "Contacts", ico: "contacts" },
  ];
  return `<header class="phone-tabs-header" data-proto-id="phone-tabs-header">
    <div class="phone-tabs-start"></div>
    <div class="phone-tabs-center">
      <h1 class="sr-only">${esc(activeTab)}</h1>
      <div class="phone-icon-tabs" role="tablist" aria-label="Phone" data-proto-id="phone-tabs-list">
        ${items.map((t) => `<button type="button" class="phone-icon-tab${activeTab === t.id ? " active" : ""}" role="tab" aria-selected="${activeTab === t.id}" aria-label="${esc(t.label)}" data-act="phone-pick-tab" data-tab="${esc(t.id)}"${offered ? ` data-native-control="${t.label}"` : ""} data-proto-id="phone-tab-${esc(t.id.toLowerCase())}">
          ${icon(t.ico, "ico")}
          ${t.dot ? `<span class="phone-icon-tab-dot" aria-label="Unheard voicemail"></span>` : ""}
        </button>`).join("")}
      </div>
    </div>
    <div class="phone-tabs-end">${rightActions}</div>
  </header>`;
}

function renderCommsBar(S, opts = {}) {
  if (!opts.keepComposer && S.assistantDetent !== "Bar") return "";
  const { placeholder = "Ask Alpha", value = "", inputKey = "comms-dock-query", enterAct = "comms-dock-ask", person = null, customInner = "" } = opts;
  const inner = customInner || `
    <input class="comms-dock-input" type="text" placeholder="${esc(placeholder)}" aria-label="${esc(placeholder)}" value="${esc(value)}" data-input="${esc(inputKey)}" data-enter="${esc(enterAct)}" data-proto-id="comms-dock-input" />
    ${value.trim()
      ? ui.iconBtn({ icon: "arrowUp", ariaLabel: "Ask Alpha", act: enterAct, variant: "primary", id: "comms-dock-send" })
      : ui.iconBtn({ icon: "mic", ariaLabel: "Talk", act: "comms-dock-talk", id: "comms-dock-mic" })}
  `;
  return `<div class="comms-dock-wrap" data-proto-id="comms-dock-wrap">
    <div class="comms-dock${person ? " person-ring" : ""}" data-proto-id="comms-dock">
      <button type="button" class="alpha-mark-pill" data-act="comms-open-alpha" aria-label="Open Alpha" data-proto-id="comms-dock-alpha">${alphaMark()}</button>
      ${inner}
    </div>
  </div>`;
}

function renderPhone(S) {
  const C = S.comms;
  const call = standaloneCall(S);
  if (call?.expanded) return renderStandaloneCall(S, call);
  const isEmpty = S.scenario === "empty";
  const isLoading = S.scenario === "loading";
  const isOffline = S.scenario === "offline" || C.phoneLogFailed;
  const tab = C.phoneTab;
  const available = P.nativeSuite && (!C.call || call) && !C.contactRequest && !C.voicemailConfirmDelete;
  const permission = tab === "Recents" && C.phoneLogAccess === "prompt";
  const modal = permission ? ui.dialog({
    id: "phone-log-dialog", title: "Allow Phone to access your phone call logs?", scrimAct: "phone-deny-log",
    actions: ui.button({ label: "Don’t allow", variant: "outline", act: "phone-deny-log" }) +
      ui.button({ label: "Allow", act: "phone-grant-log" }),
  }) : available && nativePhoneModal(C);
  const offered = available && !C.call && !modal;
  const title = { Recents: "Recent calls", Contacts: "Phone contacts", Keypad: "Keypad", Voicemail: "Voicemail" }[tab];

  let body = "";
  if (tab === "Recents") {
    const q = C.phoneQuery.trim().toLowerCase();
    const list = isEmpty || isLoading || isOffline || C.phoneLogAccess !== "granted" ? [] : C.recents.filter((r) => {
      if (C.phoneFilter === "MissedCalls" && r.type !== "missed") return false;
      if (q && !r.name.toLowerCase().includes(q) && !r.number.toLowerCase().includes(q)) return false;
      return true;
    });

    const filterChip = (label, value, id) => {
      const active = C.phoneFilter === value;
      return ui.chip({ label, active, act: "phone-filter", id,
        attrs: { "data-filter": value, "aria-disabled": active ? "true" : undefined,
          "data-story": 'spec/app/phone/index.md, "Story: See my recent calls"', "data-quint": "pickChip",
          ...ui.native(offered && label) } });
    };
    const filtersHtml = `<div class="chip-row" data-proto-id="phone-recents-filters">
      ${filterChip("All calls", "AllCalls", "phone-filter-all")}
      ${filterChip("Missed", "MissedCalls", "phone-filter-missed")}
      ${q ? ui.chip({ label: `Filter: ${q}`, clearAct: "phone-clear-query", id: "phone-query-chip" }) : ""}
    </div>`;

    if (C.phoneLogAccess !== "granted") {
      const ask = C.phoneLogAccess === "ask";
      body = ui.emptyState({
        icon: "history",
        title: "Allow Call Log access to show recent calls",
        action: permission ? "" : ui.button({
          label: ask ? "Allow" : "Open Settings",
          variant: ask ? "solid" : "outline",
          act: ask ? "phone-allow-log" : "nav",
          attrs: { "data-story": 'spec/app/phone/index.md, "Story: Give Alpha the call log"',
            "data-quint": ask ? "allow" : "goToSettings", ...(!ask && { "data-view": "Settings" }) },
          id: "phone-allow-log-btn",
        }),
        id: "phone-log-permission",
      });
    } else if (isLoading) {
      body = ui.loadingSkeleton({ rows: 4, id: "phone-recents-loading" });
    } else if (isOffline) {
      body = ui.emptyState({
        icon: "history",
        title: "Couldn’t load calls",
        action: ui.button({ label: "Retry call history", variant: "outline", act: "phone-retry-log",
          attrs: { "data-story": 'spec/app/phone/index.md, "Story: See my recent calls"', "data-quint": "retry" }, id: "phone-retry-btn" }),
        id: "phone-recents-failed",
      });
    } else if (list.length === 0) {
      body = filtersHtml + ui.emptyState({
        icon: "history",
        title: q ? "No matching calls" : C.phoneFilter === "MissedCalls" ? "No missed calls" : "No recent calls",
        id: "phone-recents-empty",
      });
    } else {
      body = filtersHtml + `<div role="group" aria-label="Recent calls" data-proto-id="phone-recents-list">
        ${list.map((r, i) => `<button type="button" class="phone-row" data-act="${P.nativeSuite ? "phone-expand-recent" : "phone-dial-recent"}"${P.nativeSuite ? ` aria-expanded="${r.id === C.phoneExpanded}"` : ""}${offered ? ` data-native-control="${r.id === C.phoneExpanded ? "Collapse" : "Expand"} recent call in position ${i + 1}"` : ""} data-id="${esc(r.id)}" data-proto-id="phone-recent-${esc(r.id)}">
          ${svgAvatar(initialsOf(r.name), r.hue)}
          <span style="flex:1;min-width:0;display:flex;flex-direction:column;gap:0.125rem">
            <span class="phone-row-title truncate${r.type === "missed" ? " missed" : ""}">${esc(r.name)}</span>
            <span class="phone-row-meta">${icon(r.type === "outgoing" ? "phoneOutgoing" : r.type === "missed" ? "phoneMissed" : "phoneIncoming", "ico-xs")}<span>${esc(r.time)}</span></span>
          </span>
          ${icon(P.nativeSuite ? (r.id === C.phoneExpanded ? "chevronUp" : "chevronDown") : "phone", "ico-sm")}
        </button>${P.nativeSuite && r.id === C.phoneExpanded ? nativeRecentActions(C, r, offered) : ""}`).join("")}
      </div>`;
    }
  } else if (P.nativeSuite && tab === "Contacts") {
    body = nativePhoneContacts(C, offered, isEmpty);
  } else if (tab === "Keypad") {
    const num = C.phoneNumber;
    const digitsOnly = num.replace(/\D/g, "");
    const matched = P.nativeSuite
      ? C.contactsAccess === "granted" && digitsOnly && C.contactsList.find(c =>
          c.phones.some(p => p.number.replace(/\D/g, "").includes(digitsOnly)) ||
          c.name.toUpperCase().split("").map(letter => KEYPAD_KEYS.find(([, chars]) => chars.includes(letter))?.[0] || "").join("").includes(digitsOnly))
      : digitsOnly.length >= 3 && C.contactsList.find(c => c.phones.some(p => p.number.replace(/\D/g, "").includes(digitsOnly)));
    const dialable = num.trim().length > 0;
    const isEmergency = digitsOnly === "911" || digitsOnly === "112";
    body = `<div class="keypad-wrap" data-proto-id="phone-keypad">
      <div class="keypad-display">
        <input class="keypad-input" type="tel" aria-label="Phone number" placeholder=" " value="${esc(num)}" data-input="phone-number" data-proto-id="phone-number-input" />
        ${matched ? `<button type="button" class="keypad-match-pill" data-act="phone-dial-matched" data-number="${esc(matched.phones[0].number)}" data-name="${esc(matched.name)}" data-proto-id="phone-keypad-match">
          <strong>${esc(matched.name)}</strong><span style="color:var(--muted-foreground)" class="tabular">${esc(matched.phones[0].number)}</span>
        </button>` : ""}
        ${P.nativeSuite && dialable && !matched && !isEmergency ? ui.button({ label: "Add to contacts", act: "phone-new-contact",
          attrs: ui.native(offered && "Add to contacts"), variant: "outline", size: "sm", id: "phone-keypad-add" }) : ""}
        ${C.phoneCarrier === "emergency-only" && !isEmergency ? `<p role="status" style="margin:0;font-size:var(--text-sm);color:var(--muted-foreground)" data-proto-id="phone-emergency-only">Emergency calls only</p>` : ""}
        ${isEmergency ? `<p role="status" style="margin:0;font-size:var(--text-sm);color:var(--destructive)" data-proto-id="phone-emergency-hint">Emergency number · owner dials directly</p>` : ""}
      </div>
      <div class="keypad-grid" role="group" aria-label="Keypad">
        ${KEYPAD_KEYS.map(([d, letters]) => `<button type="button" class="keypad-key" data-act="phone-digit" data-digit="${esc(d)}"${num.length >= MAX_DIAL_DIGITS ? " disabled" : offered ? ` data-native-control="${d}"` : ""} aria-label="${esc(d)}" data-proto-id="keypad-key-${d === "*" ? "star" : d === "#" ? "hash" : d}">
          <span class="keypad-digit">${esc(d)}</span>
          <span class="keypad-letters">${esc(letters)}</span>
        </button>`).join("")}
      </div>
      <div class="keypad-foot">
        <button type="button" class="keypad-dial-btn" data-act="phone-dial-typed" aria-label="Call" ${!dialable ? "disabled" : ""} data-proto-id="phone-dial-btn">${icon("phone", "ico-md")}</button>
        ${num ? ui.iconBtn({ icon: "x", ariaLabel: "Delete digit", act: "phone-bksp", attrs: ui.native(offered && "Backspace"), id: "phone-bksp-btn", cls: "keypad-bksp-btn" }) : ""}
      </div>
    </div>`;
  } else {
    // Voicemail tab
    const vms = isEmpty ? [] : C.voicemails.filter(v => !P.nativeSuite ||
      [v.name, v.number, v.transcript].some(text => text?.toLowerCase().includes(C.phoneQuery.trim().toLowerCase())));
    const vmBannerHtml = C.voicemailBanner ? `<div style="padding:0 1rem 0.5rem">${ui.banner({
      variant: C.voicemailBanner === "not-deleted" ? "destructive" : C.voicemailBanner === "unconfirmed" ? "warn" : "info",
      text: C.voicemailBanner === "queued" ? "Deletion queued" : C.voicemailBanner === "kept" ? "Voicemail kept" : C.voicemailBanner === "unconfirmed" ? "Deletion unconfirmed" : "Not deleted",
      action: C.voicemailBanner === "queued" ? ui.button({ label: "Undo", size: "sm", variant: "secondary", act: "vm-undo-delete", id: "vm-undo-btn" }) : "",
      id: "vm-status-banner",
    })}</div>` : "";

    if (isLoading) {
      body = ui.loadingSkeleton({ rows: 3, id: "vm-loading" });
    } else if (isOffline) {
      body = `<div class="screen-pad">${ui.banner({ variant: "destructive", text: "Couldn’t load voicemail", id: "vm-failed-banner" })}</div>`;
    } else if (vms.length === 0) {
      body = vmBannerHtml + ui.emptyState({ icon: "voicemail", title: "No voicemails", id: "vm-empty" });
    } else {
      const liveCall = C.call && C.call.phase !== "Ended";
      body = vmBannerHtml + `<div data-proto-id="vm-list">${vms.map((vm) => {
        const open = C.openVoicemailId === vm.id;
        if (!open) {
          return `<button type="button" class="phone-row" data-act="vm-open" data-id="${esc(vm.id)}" aria-expanded="false" data-proto-id="vm-row-${esc(vm.id)}">
            ${svgAvatar(initialsOf(vm.name), vm.hue)}
            <span style="flex:1;min-width:0;display:flex;flex-direction:column;gap:0.125rem">
              <span style="display:flex;align-items:center;gap:0.375rem">
                ${!vm.heard ? `<span class="mail-unread-dot" style="margin-top:0" aria-label="New"></span>` : ""}
                <span class="phone-row-title truncate">${esc(vm.name)}</span>
                <span style="margin-left:auto;font-size:var(--text-xs);color:var(--muted-foreground)">${esc(vm.time)}</span>
              </span>
              <span class="truncate" style="font-size:var(--text-sm);color:var(--muted-foreground)">${esc(vm.transcript)}</span>
            </span>
            <span style="font-size:var(--text-caption);color:var(--muted-foreground)" class="tabular">${fmtClock(vm.duration)}</span>
          </button>`;
        }
        return `<section class="voicemail-card" aria-label="Open voicemail" data-proto-id="vm-open-${esc(vm.id)}">
          <button type="button" style="display:flex;align-items:center;gap:0.75rem;text-align:left;min-height:2.75rem" data-act="vm-close" aria-expanded="true" data-proto-id="vm-close-btn">
            ${svgAvatar(initialsOf(vm.name), vm.hue)}
            <span style="flex:1;min-width:0;font-weight:700" class="truncate">${esc(vm.name)}</span>
            <span style="font-size:var(--text-sm);color:var(--muted-foreground)">${esc(vm.time)}</span>
          </button>
          <p class="voicemail-transcript" data-proto-id="vm-transcript">${esc(
            vm.transcriptState === "failed" ? "No words detected"
              : vm.transcriptState === "unavailable" ? "Transcript unavailable"
                : vm.transcript
          )}</p>
          <div class="voicemail-player">
            ${vm.audioState === "failed"
              ? ui.iconBtn({ icon: "refresh", ariaLabel: "Try again", act: "vm-retry-audio", variant: "secondary", id: "vm-retry-audio" })
              : ui.iconBtn({ icon: C.voicemailPlaying ? "pause" : "play", ariaLabel: C.voicemailPlaying ? "Pause" : "Play", act: "vm-toggle-play", variant: "solid", disabled: Boolean(liveCall), id: "vm-play-btn" })}
            <input type="range" class="voicemail-slider" aria-label="Position" min="0" max="${vm.duration}" value="${Math.min(C.voicemailPos, vm.duration)}" data-input="vm-seek" data-proto-id="vm-seek-slider" />
            <span style="font-size:var(--text-sm);color:var(--muted-foreground)" class="tabular">${fmtClock(C.voicemailPos)} / ${fmtClock(vm.duration)}</span>
          </div>
          ${liveCall ? `<p role="status" style="margin:0;font-size:var(--text-sm);color:var(--muted-foreground)">Paused during call</p>` : ""}
          ${C.voicemailConfirmDelete ? `<div class="voicemail-actions" role="group" aria-label="Delete voicemail" data-proto-id="vm-delete-confirm">
            ${ui.button({ label: "Keep", variant: "outline", size: "sm", act: "vm-cancel-delete", id: "vm-keep-btn" })}
            ${ui.button({ label: "Delete", variant: "destructive", size: "sm", act: "vm-confirm-delete", id: "vm-confirm-del-btn" })}
          </div>` : `<div class="voicemail-actions">
            ${ui.button({ label: "Call back", icon: "phone", variant: "outline", size: "sm", act: "vm-callback", attrs: { "data-number": vm.number }, id: "vm-callback-btn" })}
            ${ui.button({ label: "Message", icon: "messages", variant: "outline", size: "sm", act: "vm-message", attrs: { "data-number": vm.number, "data-name": vm.name }, id: "vm-message-btn" })}
            ${ui.iconBtn({ icon: "trash", ariaLabel: "Delete", act: "vm-ask-delete", variant: "secondary", id: "vm-delete-btn" })}
          </div>`}
        </section>`;
      }).join("")}</div>`;
    }
  }

  return `<div class="view-layer" data-proto-id="view-phone"${offered && title ? ` data-native-title="${title}"` : ""}>
    ${renderPhoneTabs(S, tab, "", offered)}
    ${P.nativeSuite && tab !== "Keypad" ? nativeCommsSearch("Search contacts & places", C.phoneQuery, "phone-bar-query", "phone-clear-query", offered) : ""}
    ${C.phoneDialBanner ? `<div style="padding:0 1rem 0.5rem">${ui.banner({ variant: C.phoneDialBanner === "failed" ? "destructive" : "warn", text: C.phoneDialBanner === "failed" ? "Couldn’t open dialer" : "Call status unconfirmed", id: "phone-dial-banner" })}</div>` : ""}
    <div class="screen-scroll no-dock-pad">${body}</div>
    ${P.nativeSuite ? renderCommsBar(S, { value: C.phoneAsk || "", inputKey: "phone-ask", enterAct: "phone-ask" }) : renderCommsBar(S, {
      placeholder: "Call or ask",
      value: C.phoneQuery,
      inputKey: "phone-bar-query",
      enterAct: "phone-bar-ask",
    })}
    ${modal || ""}
  </div>`;
}

function renderPhoneDetails(S) {
  const D = S.comms.phoneDetails;
  const isLoading = S.scenario === "loading";
  const isOffline = S.scenario === "offline";

  if (isLoading) return ui.loadingSkeleton({ rows: 4, id: "settings-phone-loading" });
  return `<section aria-label="Phone details" style="display:flex;flex-direction:column;gap:0.75rem" data-proto-id="settings-phone-details">
    ${isOffline || D.simState === "failed" ? ui.banner({
      variant: "destructive",
      text: "Couldn’t load details",
      action: ui.button({ label: "Retry", size: "sm", variant: "outline", act: "set-scenario", attrs: { "data-scenario": "happy" }, id: "phone-details-retry" }),
      id: "phone-details-failed",
    }) : ""}
    ${D.access !== "granted" ? ui.banner({
      variant: "warn",
      text: D.access === "ask" ? "Phone access needed" : "Allow phone access in Settings",
      action: ui.button({ label: D.access === "ask" ? "Allow" : "Open Settings", size: "sm", variant: "secondary", act: "phone-details-allow", id: "phone-details-allow" }),
      id: "phone-details-access",
    }) : ""}
    ${D.simState === "none" ? ui.listGroup({ rows: ui.listRow({ title: "No SIM", id: "phone-details-nosim" }), id: "phone-details-sim-empty" }) : D.lines.map((line) => ui.listGroup({
      heading: line.simName || line.carrier || `SIM ${line.slot + 1}`,
      id: `phone-details-sim-${line.slot}`,
      rows: [
        ui.listRow({ title: "Carrier", trailing: esc(line.carrier), id: `sim-${line.slot}-carrier` }),
        ui.listRow({ title: "Number", trailing: esc(line.number || "Not shown"), id: `sim-${line.slot}-number` }),
        ui.listRow({ title: "Network", trailing: esc(`${line.network}${line.roaming ? " · Roaming" : ""}`), id: `sim-${line.slot}-network` }),
        ui.listRow({ title: "Signal", trailing: esc(line.signal < 0 ? "Unknown" : `${line.signal} of 4`), id: `sim-${line.slot}-signal` }),
        line.embedded ? ui.listRow({ title: "SIM type", trailing: "eSIM", id: `sim-${line.slot}-type` }) : "",
      ],
    })).join("")}
    ${ui.listGroup({
      heading: "Apps",
      id: "phone-details-apps",
      rows: [
        ui.listRow({ title: "Calls", trailing: D.phoneAlpha ? "Alpha" : "System Phone", id: "phone-role-calls" }),
        !D.phoneAlpha ? ui.listRow({ title: "Set as default phone app", trailing: icon("chevronRight", "ico-sm"), act: "phone-set-role", attrs: { "data-role": "phone", "data-story": 'spec/app/phone/details.md, "Story: Keep Alpha as my phone and SMS app"', "data-quint": "roleAsked" }, id: "phone-role-set-phone" }) : "",
        ui.listRow({ title: "Texts", trailing: D.smsAlpha ? "Alpha" : "Google Messages", id: "phone-role-texts" }),
        !D.smsAlpha ? ui.listRow({ title: "Set as default SMS app", trailing: icon("chevronRight", "ico-sm"), act: "phone-set-role", attrs: { "data-role": "sms", "data-story": 'spec/app/phone/details.md, "Story: Keep Alpha as my phone and SMS app"', "data-quint": "roleAsked" }, id: "phone-role-set-sms" }) : "",
        ui.listRow({ title: "Voicemail", trailing: D.voicemailSetup === "VoicemailOn" ? "Set up" : D.voicemailSetup === "VoicemailNotSetUp" ? "Not set up" : "Not offered", id: "phone-role-vm" }),
        ui.listRow({ title: "IMEI", trailing: "In Android settings", id: "phone-details-imei" }),
      ],
    })}
    ${ui.listGroup({
      id: "phone-details-ext",
      rows: [
        ui.listRow({ title: D.voicemailSetup === "VoicemailNotSetUp" ? "Set up voicemail" : "Voicemail settings", trailing: icon("external", "ico-sm"), act: "toast-msg", attrs: { "data-text": "Opens carrier voicemail settings in Android" }, id: "phone-ext-vm" }),
        ui.listRow({ title: "Mobile network", trailing: icon("external", "ico-sm"), act: "toast-msg", attrs: { "data-text": "Opens Mobile network in Android settings" }, id: "phone-ext-net" }),
      ],
    })}
  </section>`;
}

let smsVisit = 0;

function ordinarySmsThread(t) {
  if (!t?.id || t.isVerificationOtp || !Array.isArray(t.messages) || !t.addresses?.length) return false;
  const short = t.addresses.some(a => /^\d{3,6}$/.test(a.replace(/\D/g, "")));
  const credential = /(?:one[- ]?time|verification|passcode|password|secret|security code|sign[- ]?in|login code|reset link|\botp\b|\bpin\b|\b2fa\b|sgnl:\/\/|signalcaptcha:\/\/|tg:\/\/login|[?&](?:token|code|key)=)/i;
  const code = /(?<!\p{Nd})(?:\p{Nd}{3}[-\p{Zs}]\p{Nd}{3}|\p{Nd}{4,8})(?!\p{Nd})/u;
  return [t.name, t.notificationDigestHint, ...t.messages.flatMap(m => [m.sender, m.body])].every(text =>
    !text || (!credential.test(text) && !(code.test(text) && (short || /code|verify|auth/i.test(text)))));
}

function nativeSmsAddresses(C) {
  const value = C.smsNewNumber?.trim() || C.smsNewQuery.trim();
  const numbers = value.replace(/[\s().-]/g, "").split(/[,;]/);
  return value.length <= 512 && numbers.length <= 10 && new Set(numbers).size === numbers.length &&
    numbers.every(n => /^\+?\d{3,15}$/.test(n)) ? numbers : [];
}

function nativeNewChat(C) {
  return ui.dialog({
    id: "sms-new-conversation", title: "New conversation", scrimAct: "sms-close-sub",
    body: `<div class="screen-pad" data-native-title="New conversation">
      ${nativeCommsField("Recipient", "sms-new-query", C.smsNewQuery)}
      ${nativeCommsField("Phone number", "sms-new-number", C.smsNewNumber || "", "tel")}
      ${nativeCommsField("Message (optional)", "sms-new-body", C.smsNewBody, "multiline",
        ` data-native-review="true" data-native-visit="${C.smsVisit}"`)}
    </div>`,
    actions: ui.button({ label: "Cancel", act: "sms-close-sub", attrs: ui.native("Cancel"), variant: "outline" }) +
      ui.button({ label: "Start", act: "sms-start-draft", disabled: !nativeSmsAddresses(C).length, id: "sms-start-draft" }),
  });
}

function closeSmsPane(C) {
  if (P.nativeSuite) {
    C.smsVisit = ++smsVisit;
    C.smsOptions = false;
    C.smsNewQuery = C.smsNewNumber = C.smsNewBody = "";
    if (C.smsPane === "Conversation" && C.smsOpenThreadId) {
      C.smsSavedAttachments ??= {};
      C.smsSavedAttachments[C.smsOpenThreadId] = C.smsAttachments;
      C.smsAttachments = [];
    }
    C.smsOpenThreadId = null;
    C.smsSendStatus = null;
  }
  C.smsPane = "Threads";
  C.smsPeopleSheetOpen = false;
  C.smsSelectedMsgId = null;
  C.smsDictating = false;
}

function openSmsThread(S, thread) {
  const C = S.comms;
  if (P.nativeSuite) {
    closeSmsPane(C);
    C.smsAttachments = C.smsSavedAttachments?.[thread.id] || [];
  }
  thread.unread = false;
  C.smsPane = "Conversation";
  C.smsOpenThreadId = thread.id;
  C.smsSelectedMsgId = null;
  syncCommsBadges(S);
}

function openAddressedSms(S, el, ctx) {
  const C = S.comms;
  const num = el.dataset.number || "";
  const existing = C.smsThreads.find(t => !t.group && t.addresses[0] === num);
  if (P.nativeSuite) {
    if (C.smsPane === "New" && C.smsNewBody) {
      ctx.showToast("Finish or cancel your unsent draft first.");
    } else if (existing) {
      openSmsThread(S, existing);
    } else {
      closeSmsPane(C);
      C.smsPane = "New";
      C.smsNewQuery = el.dataset.name || "";
      C.smsNewNumber = num;
    }
  } else if (existing) {
    C.smsPane = "Conversation";
    C.smsOpenThreadId = existing.id;
  } else {
    C.smsPane = "New";
    C.smsNewTo = [{ label: el.dataset.name || num, number: num }];
  }
  ctx.navTo("Messages");
  return false;
}

function renderMessages(S) {
  const C = S.comms;
  const isEmpty = S.scenario === "empty";
  const isLoading = S.scenario === "loading";
  const isOffline = S.scenario === "offline";

  const available = P.nativeSuite && !C.call && !C.contactRequest;
  const newChat = P.nativeSuite && C.smsPane === "New";
  const listOffered = available && C.smsPane === "Threads";

  if (!P.nativeSuite && C.smsPane === "New") {
    const q = C.smsNewQuery.trim().toLowerCase();
    const matches = C.contactsList.filter((c) => !q || c.name.toLowerCase().includes(q) || c.phones.some((p) => p.number.toLowerCase().includes(q)));
    const typedDigits = C.smsNewQuery.trim();
    const canSend = C.smsNewTo.length > 0 && (C.smsNewBody.trim().length > 0 || C.smsAttachments.length > 0);
    return `<div class="view-layer" data-proto-id="view-messages-new">
      ${ui.header({ title: "New message", detail: true, back: true, backAct: "sms-close-sub", backLabel: "Back to messages", id: "sms-new-header" })}
      <div style="padding:0 1rem 0.5rem">
        <div class="recipient-chips" data-proto-id="sms-new-to-field">
          <span style="font-size:var(--text-sm);color:var(--muted-foreground)">To</span>
          ${C.smsNewTo.map((r, i) => `<span class="recipient-chip" data-proto-id="sms-to-tag-${i}">
            <span>${esc(r.label)}</span>
            <button type="button" data-act="sms-new-rm-to" data-idx="${i}" aria-label="Remove ${esc(r.label)}" data-proto-id="sms-to-rm-${i}">${icon("x", "ico-xs")}</button>
          </span>`).join("")}
          <input class="recipient-inline-input" type="text" aria-label="To" placeholder="${C.smsNewTo.length ? "Add another" : "Name or phone number"}" value="${esc(C.smsNewQuery)}" data-input="sms-new-query" data-enter="sms-new-add-typed" data-proto-id="sms-new-to-input" />
        </div>
      </div>
      <div class="screen-scroll no-dock-pad">
        ${typedDigits && /\d{3,}/.test(typedDigits) ? `<div style="padding:0.25rem 1rem 0.5rem">${ui.button({ label: `Text ${typedDigits}`, variant: "outline", size: "sm", act: "sms-new-add-typed", id: "sms-new-text-typed" })}</div>` : ""}
        <div class="screen-pad">
          ${ui.listGroup({
            heading: "Contacts",
            id: "sms-new-contacts",
            rows: matches.map((c) => ui.listRow({
              title: esc(c.name),
              detail: esc(c.phones[0]?.number || ""),
              leading: svgAvatar(initialsOf(c.name), c.hue),
              act: "sms-new-pick-contact",
              attrs: { "data-id": c.id },
              id: `sms-new-pick-${c.id}`,
            })),
          })}
        </div>
      </div>
      ${renderCommsBar(S, {
        customInner: `<input class="comms-dock-input" type="text" aria-label="Text message" placeholder="${C.smsNewTo.length ? `Message ${C.smsNewTo.map((x) => x.label).join(", ")}` : "Write message"}" value="${esc(C.smsNewBody)}" data-input="sms-new-body" data-enter="sms-new-send" data-proto-id="sms-new-body-input" />
          ${ui.iconBtn({ icon: "arrowUp", ariaLabel: "Send", act: "sms-new-send", variant: "primary", disabled: !canSend, id: "sms-new-send-btn" })}`,
      })}
    </div>`;
  }

  if (C.smsPane === "Conversation") {
    const thread = C.smsThreads.find(t => t.id === C.smsOpenThreadId) || (!P.nativeSuite && C.smsThreads[0]);
    if (!thread) return "";
    const draftText = C.smsDrafts[thread.id] || "";
    const ordinary = available && C.smsAccess === "granted" && !thread.unread && !C.smsDictating &&
      !C.smsPeopleSheetOpen && !C.smsSelectedMsgId && !C.smsDraftConflict && ordinarySmsThread(thread);
    const offered = ordinary && !C.smsOptions;
    const composerLabel = thread.transport === "RCS" ? "RCS message" : "Text message";
    const options = P.nativeSuite && C.smsOptions ? ui.sheet({
      id: "sms-attachment-options", title: "Attachments", closeAct: "sms-close-options", scrimAct: "sms-close-options",
      closeAttrs: ui.native(ordinary && "Close attachments"),
      body: `<div class="screen-pad"${ordinary ? ' data-native-title="Attachments"' : ""}>
        ${ui.button({ label: "Choose a picture", icon: "photos", act: "sms-attach-pic", disabled: C.smsAttachments.length >= 5 })}
      </div>`,
    }) : "";
    const alphaDraft = C.smsAlphaDraft && C.smsAlphaDraft.threadId === thread.id ? C.smsAlphaDraft : null;
    const canSend = (draftText.trim().length > 0 || C.smsAttachments.length > 0) && C.smsSendAccess === "granted";
    let lastDate = "";
    const timelineHtml = thread.messages.map((m) => {
      const divider = m.date && m.date !== lastDate ? `<span class="chat-date-divider">${esc(m.date)}</span>` : "";
      lastDate = m.date || lastDate;
      const selected = C.smsSelectedMsgId === m.id;
      const statusTxt = m.dir === "out" ? (m.status === "failed" ? "Not sent" : m.status === "pending" ? "Sending…" : m.status === "delivered" ? "Delivered" : "Sent") : "";
      return `${divider}
        <div class="msg-wrap ${m.dir}" data-proto-id="sms-msg-${esc(m.id)}">
          ${thread.group && m.dir === "in" ? `<span class="msg-sender">${esc(m.sender)}</span>` : ""}
          <button type="button" class="msg-bubble-btn" data-act="sms-select-msg" data-id="${esc(m.id)}" aria-expanded="${selected}" data-proto-id="sms-bubble-${esc(m.id)}">
            ${m.attachments ? `<div style="display:flex;align-items:center;gap:0.375rem;margin-bottom:0.25rem;font-size:var(--text-xs);opacity:0.8">${icon("photos", "ico-xs")}<span>${m.attachments === 1 ? "Picture" : `${m.attachments} pictures`}</span></div>` : ""}
            ${esc(m.body)}
          </button>
          <span class="msg-meta${m.status === "failed" ? " failed" : ""}">${esc([m.time, statusTxt].filter(Boolean).join(" · "))}${m.status === "failed" ? icon("alertCircle", "ico-xs") : ""}</span>
          ${selected ? `<div class="msg-action-bar" role="menu" aria-label="Message actions" data-proto-id="sms-msg-actions-${esc(m.id)}">
            <button type="button" class="msg-action-item" role="menuitem" data-act="sms-copy-msg" data-id="${esc(m.id)}" data-proto-id="sms-copy-${esc(m.id)}">${icon("copy", "ico-xs")} Copy</button>
            ${m.status === "failed" ? `<button type="button" class="msg-action-item" role="menuitem" data-act="sms-retry-msg" data-id="${esc(m.id)}" data-proto-id="sms-retry-${esc(m.id)}">${icon("refresh", "ico-xs")} Retry</button>` : ""}
            <button type="button" class="msg-action-item danger" role="menuitem" data-act="sms-ask-del-msg" data-id="${esc(m.id)}" data-proto-id="sms-del-${esc(m.id)}">${icon("trash", "ico-xs")} Delete</button>
          </div>` : ""}
        </div>`;
    }).join("");

    const peopleSheet = C.smsPeopleSheetOpen ? ui.sheet({
      id: "sms-people-sheet",
      title: thread.name,
      description: `${thread.addresses.length} ${thread.addresses.length === 1 ? "person" : "people"}`,
      closeAct: "sms-close-people",
      scrimAct: "sms-close-people",
      body: ui.listGroup({
        rows: thread.addresses.map((addr, i) => {
          const found = C.contactsList.find((ct) => ct.phones.some((p) => p.number === addr));
          return ui.listRow({
            title: esc(found ? found.name : addr),
            detail: esc(found ? addr : "Add contact"),
            leading: svgAvatar(initialsOf(found ? found.name : "#"), found ? found.hue : 220),
            trailing: icon("chevronRight", "ico-sm"),
            act: "sms-open-person",
            attrs: { "data-addr": addr, "data-contact": found ? found.id : "" },
            id: `sms-person-${i}`,
          });
        }),
      }),
    }) : "";

    const msgComposer = C.smsDictating ? `<div style="display:flex;flex:1;align-items:center;gap:0.5rem" role="group" aria-label="Message dictation" data-proto-id="sms-dictation-bar">
      <span style="flex:1;font-size:var(--text-sm);color:var(--primary);display:inline-flex;align-items:center;gap:0.375rem">${icon("audioLines", "ico-sm")} Recording…</span>
      ${ui.iconBtn({ icon: "x", ariaLabel: "Discard transcription", act: "sms-dictate-cancel", id: "sms-dictate-cancel" })}
      ${ui.iconBtn({ icon: "square", ariaLabel: "Stop recording", act: "sms-dictate-stop", variant: "primary", id: "sms-dictate-stop" })}
    </div>` : `
      ${ui.iconBtn({ icon: "photos", ariaLabel: P.nativeSuite ? "Attach" : "Attach a picture",
        act: P.nativeSuite ? "sms-open-options" : "sms-attach-pic", attrs: ui.native(offered && "Attach"), id: "sms-attach-btn" })}
      ${P.nativeSuite ? `<textarea class="comms-dock-input" rows="1" aria-label="${composerLabel}" placeholder="${composerLabel}" data-input="sms-draft"
        data-proto-id="sms-composer-input"${offered ? ` data-native-control="${composerLabel}" data-native-review="true" data-native-visit="${C.smsVisit}"` : ""}>${esc(draftText)}</textarea>`
        : `<input class="comms-dock-input" type="text" aria-label="Message ${esc(thread.name)}" placeholder="Message ${esc(thread.name)}" value="${esc(draftText)}" data-input="sms-draft" data-enter="sms-send" data-proto-id="sms-composer-input" />`}
      ${canSend
        ? ui.iconBtn({ icon: C.smsSendStatus === "unconfirmed" ? "refresh" : "arrowUp", ariaLabel: C.smsSendStatus === "unconfirmed" ? "Check send status" : "Send", act: "sms-send", variant: "primary", id: "sms-send-btn" })
        : ui.iconBtn({ icon: "mic", ariaLabel: `Dictate a text to ${thread.name}`, act: "sms-dictate-start", id: "sms-dictate-btn" })}
    `;

    return `<div class="view-layer" data-proto-id="view-messages-conversation"${offered ? ' data-native-title="Conversation"' : ""}>
      ${ui.header({
        title: thread.name,
        detail: true,
        back: true,
        backAct: "sms-close-sub",
        backLabel: "Back to messages",
        backAttrs: offered ? { ...ui.native("Back", true), "data-native-visit": C.smsVisit } : {},
        titleControl: `<button type="button" style="display:flex;align-items:center;gap:0.5rem;min-height:2.75rem;text-align:left;max-width:100%" data-act="sms-open-people" data-proto-id="sms-conv-title">
          ${thread.group ? `<span class="faces-stack"><span class="face-a">${svgAvatar("MC", 264, "avatar")}</span><span class="face-b">${svgAvatar("MV", 30, "avatar")}</span></span>` : svgAvatar(initialsOf(thread.name), thread.hue)}
          <span class="truncate" style="font-weight:600;font-size:var(--text-md)">${esc(thread.name)}</span>
        </button>`,
        actions: !thread.group ? ui.iconBtn({ icon: "phone", ariaLabel: `Call ${thread.name}`, act: "sms-call-thread", attrs: { "data-number": thread.addresses[0] }, id: "sms-conv-call" }) : "",
        id: "sms-conv-header",
      })}
      <div class="screen-scroll no-dock-pad" data-proto-id="sms-timeline-scroll">
        <div class="chat-timeline" role="log" aria-label="Messages" data-proto-id="sms-timeline">
          ${timelineHtml}
        </div>
        ${alphaDraft ? `<div class="alpha-draft-bubble" role="group" aria-label="Message draft to ${esc(thread.name)}" data-proto-id="sms-alpha-draft">
          <span class="alpha-draft-head"><span class="alpha-draft-mark">${alphaMark()}</span><span>To ${esc(thread.name)} · Alpha draft</span></span>
          <p style="margin:0;font-size:var(--text-body);line-height:var(--leading-detail)">${esc(alphaDraft.text)}</p>
          <div style="display:flex;justify-content:flex-end;gap:0.5rem">
            ${ui.button({ label: "Don’t send", variant: "ghost", size: "sm", act: "sms-alpha-draft-discard", id: "sms-alpha-draft-discard" })}
            ${ui.button({ label: "Edit", variant: "outline", size: "sm", act: "sms-alpha-draft-edit", id: "sms-alpha-draft-edit" })}
            ${ui.button({ label: "Send", variant: "primary", size: "sm", act: "sms-alpha-draft-send", id: "sms-alpha-draft-send" })}
          </div>
        </div>` : ""}
      </div>
      <div class="msg-accessories" data-proto-id="sms-accessories">
        ${C.smsDraftConflict ? ui.banner({
          variant: "warn",
          text: "Draft conflict",
          action: `<div style="display:flex;gap:0.375rem">${ui.button({ label: "Keep mine", size: "sm", act: "sms-resolve-conflict", id: "sms-keep-mine" })}${ui.button({ label: "Use saved", size: "sm", variant: "outline", act: "sms-resolve-conflict", id: "sms-use-saved" })}</div>`,
          id: "sms-conflict-banner",
        }) : ""}
        ${C.smsSendStatus === "unconfirmed" ? `<span role="status">Send status unconfirmed</span>` : ""}
        ${C.smsSendStatus === "failed" ? `<span role="status" style="color:var(--hangup)">Not sent</span>` : ""}
        ${C.smsAttachments.map((pic, i) => ui.chip({ label: pic, icon: "photos", clearAct: "sms-rm-pic", clearAttrs: { "data-idx": i }, id: `sms-pic-chip-${i}` })).join("")}
        ${C.smsMultiSim ? `<div style="display:flex;gap:0.375rem" role="group" aria-label="SIM">
          ${["SIM 1", "SIM 2"].map((sim) => ui.chip({ label: sim, active: C.smsSelectedSim === sim, act: "sms-pick-sim", attrs: { "data-sim": sim }, id: `sms-sim-${sim.replace(/\s+/g, "").toLowerCase()}` })).join("")}
        </div>` : ""}
      </div>
      ${renderCommsBar(S, { person: { label: thread.name }, customInner: msgComposer, keepComposer: P.nativeSuite })}
      ${peopleSheet}
      ${options}
    </div>`;
  }

  // Threads list pane
  const q = C.smsQuery.trim().toLowerCase();
  const threads = isEmpty ? [] : C.smsThreads.filter((t) => {
    if (C.smsFilter === "UnreadThreads" && !t.unread) return false;
    const last = t.messages[t.messages.length - 1];
    if (q && !t.name.toLowerCase().includes(q) && !(last && last.body.toLowerCase().includes(q))) return false;
    return true;
  });

  const headerHtml = P.nativeSuite
    ? ui.header({ title: "Messages", view: "Messages", id: "sms-header",
        actions: ui.button({ label: "Start chat", icon: "pencil", size: "sm", act: "sms-open-new",
          attrs: ui.native(listOffered && "Start chat"), id: "sms-new-btn" }) }) +
      nativeCommsSearch("Search messages", C.smsQuery, "sms-query", "sms-clear-query", listOffered)
    : C.smsSearchOpen
    ? `<header class="inbox-search-header" data-proto-id="sms-search-header">
        ${ui.iconBtn({ icon: "chevronLeft", ariaLabel: "Back to messages", act: "sms-close-search", id: "sms-search-back" })}
        <div class="search-wrap" style="flex:1;margin:0">
          <span class="search-ico">${icon("search", "ico-sm")}</span>
          <input class="search-input" type="search" aria-label="Search conversations" placeholder="Search conversations" value="${esc(C.smsQuery)}" data-input="sms-query" data-proto-id="sms-search-input" />
        </div>
        ${C.smsQuery ? ui.iconBtn({ icon: "x", ariaLabel: "Clear search", act: "sms-clear-query", id: "sms-search-clear" }) : ""}
      </header>`
    : ui.header({
        title: "Messages",
        view: "Messages",
        actions: [
          ui.iconBtn({ icon: "search", ariaLabel: "Search messages", act: "sms-open-search", id: "sms-search-btn" }),
          ui.iconBtn({ icon: "pencil", ariaLabel: "New message", act: "sms-open-new", id: "sms-new-btn" }),
        ].join(""),
        id: "sms-header",
      });

  let body = "";
  if (C.smsAccess !== "granted") {
    body = ui.emptyState({
      icon: "messages",
      title: "SMS access",
      action: ui.button({ label: C.smsAccess === "ask" ? "Allow SMS read access" : "Open Settings for SMS access", variant: "solid", act: "sms-allow-access", id: "sms-allow-btn" }),
      id: "sms-access-empty",
    });
  } else if (isLoading) {
    body = ui.loadingSkeleton({ rows: 4, id: "sms-loading" });
  } else if (isOffline) {
    body = `<div class="screen-pad">${ui.banner({
      variant: "destructive",
      text: "Couldn’t load conversations",
      action: ui.button({ label: "Retry", size: "sm", variant: "outline", act: "set-scenario", attrs: { "data-scenario": "happy" }, id: "sms-retry-btn" }),
      id: "sms-failed-banner",
    })}</div>`;
  } else {
    const chips = `<div class="chip-row" role="group" aria-label="Filter conversations" data-proto-id="sms-filter-chips">
      ${ui.chip({ label: "All", active: C.smsFilter === "AllThreads", act: "sms-filter", attrs: { "data-filter": "AllThreads" }, id: "sms-filter-all" })}
      ${ui.chip({ label: "Unread", active: C.smsFilter === "UnreadThreads", act: "sms-filter", attrs: { "data-filter": "UnreadThreads" }, id: "sms-filter-unread" })}
      ${!C.smsSearchOpen && q ? ui.chip({ label: q, clearAct: "sms-clear-query", id: "sms-query-chip" }) : ""}
    </div>`;
    if (threads.length === 0) {
      body = chips + ui.emptyState({ icon: "messages", title: q ? "No matches" : "No conversations", id: "sms-empty" });
    } else {
      body = chips + `<div role="list" aria-label="Conversations" data-proto-id="sms-thread-list">
        ${threads.map((t, i) => {
          const last = t.messages[t.messages.length - 1];
          const eligible = listOffered && t.systemThread && !t.unread && ordinarySmsThread(t);
          return `<button type="button" class="phone-row" data-act="sms-open-thread" data-id="${esc(t.id)}"${eligible ? ` data-native-control="Open conversation in position ${i + 1}"` : ""} data-proto-id="sms-thread-${esc(t.id)}">
            ${t.group ? `<span class="faces-stack"><span class="face-a">${svgAvatar("MC", 264, "avatar")}</span><span class="face-b">${svgAvatar("MV", 30, "avatar")}</span></span>` : svgAvatar(initialsOf(t.name), t.hue)}
            <span style="flex:1;min-width:0;display:flex;flex-direction:column;gap:0.125rem">
              <span style="display:flex;align-items:center;gap:0.375rem">
                ${t.unread ? `<span class="mail-unread-dot" style="margin-top:0" aria-label="Unread"></span>` : ""}
                <span class="phone-row-title truncate" style="${t.unread ? "font-weight:700" : ""}">${esc(t.name)}</span>
                <span style="margin-left:auto;font-size:var(--text-xs);color:var(--muted-foreground)" class="tabular">${esc(t.time)}</span>
              </span>
              <span class="truncate" style="font-size:var(--text-sm);color:${t.unread ? "var(--foreground)" : "var(--muted-foreground)"}">${esc(last ? last.body : "")}</span>
            </span>
          </button>`;
        }).join("")}
      </div>`;
    }
  }

  return `<div class="view-layer" data-proto-id="view-messages"${listOffered ? ' data-native-title="Messages"' : ""}>
    ${headerHtml}
    <div class="screen-scroll no-dock-pad">${body}</div>
    ${P.nativeSuite ? renderCommsBar(S, { value: C.smsAsk || "", inputKey: "sms-ask", enterAct: "sms-ask" }) : renderCommsBar(S, {
      placeholder: "Search or ask",
      value: C.smsQuery,
      inputKey: "sms-query",
      enterAct: "sms-bar-ask",
    })}
    ${newChat && available ? nativeNewChat(C) : ""}
  </div>`;
}

function nativeContactFields(ed) {
  const fields = [
    ["givenName", "Name"], ["phones", "Phone", 0], ["phones", "Second phone (optional)", 1],
    ["emails", "Email", 0], ["company", "Company"], ["jobTitle", "Job title"],
    ["address", "Address"], ["notes", "Notes"],
  ];
  return fields.map(([field, label, slot]) => {
    const id = `ct-draft-${field}${slot ?? ""}`;
    const value = esc((slot == null ? ed[field] : ed[field][slot]) || "");
    const type = field === "phones" ? "tel" : field === "emails" ? "email" : "text";
    const attrs = `class="field" id="${id}" data-input="ct-draft" data-field="${field}"${slot == null ? "" : ` data-slot="${slot}"`} data-native-control="${label}" data-proto-id="${id}"`;
    const kind = label === "Phone" ? "phoneKind" : label === "Email" ? "emailKind" : null;
    const choices = kind === "phoneKind" ? ["Mobile", "Home", "Work", "Other"] : ["Personal", "Work", "Other"];
    return `<label class="prod-field-group" for="${id}">
      <span class="prod-field-label">${label}</span>
      ${field === "notes" ? `<textarea ${attrs} rows="3">${value}</textarea>` : `<input ${attrs} type="${type}" value="${value}">`}
    </label>
    ${kind ? `<div class="prod-wrap" role="group" aria-label="${label} type">${choices.map(option =>
      ui.chip({ label: option, active: (ed[kind] || choices[0]) === option,
        act: "ct-choose-kind", attrs: { "data-kind": kind, "data-val": option } })).join("")}</div>` : ""}`;
  }).join("") + ui.button({
    label: ed.favorite ? "Remove from favorites" : "Add to favorites",
    act: "ct-draft-favorite", variant: "secondary", icon: "star",
  });
}

function renderContactEditor(S) {
  const ed = S.comms.contactsEditor;
  if (!ed) return "";
  const title = ed.mode === "Changing" ? "Edit contact" : "New contact";
  return `<div class="full-overlay-pane" role="dialog" aria-modal="true" aria-label="${esc(title)}" data-proto-id="ct-editor-screen"${P.nativeSuite ? ` data-native-title="${title}"` : ""}>
    ${ui.header({
      title,
      detail: true,
      leading: ui.iconBtn({ icon: "x", ariaLabel: "Cancel", act: "ct-close-editor", attrs: ui.native("Cancel", true), id: "ct-editor-cancel" }),
      actions: ui.button({ label: "Save", icon: "check", size: "sm", variant: "primary", act: "ct-save", id: "ct-editor-save" }),
      id: "ct-editor-header",
    })}
    <div class="screen-scroll no-dock-pad">
      <div class="screen-pad">
        ${ed.problem ? ui.alert({ variant: "destructive", text: esc(ed.problem), id: "ct-editor-problem" }) : ""}
        ${P.nativeSuite ? nativeContactFields(ed) : `<input class="field" aria-label="First name" placeholder="First name" value="${esc(ed.givenName)}" data-input="ct-draft" data-field="givenName" data-proto-id="ct-draft-first" />
        <input class="field" aria-label="Last name" placeholder="Last name" value="${esc(ed.familyName)}" data-input="ct-draft" data-field="familyName" data-proto-id="ct-draft-last" />
        ${ed.phones.map((val, i) => `<div style="display:flex;gap:0.375rem;align-items:center">
          <input class="field" type="tel" aria-label="${i === 0 ? "Phone" : `Phone ${i + 1}`}" placeholder="${i === 0 ? "Phone" : `Phone ${i + 1}`}" value="${esc(val)}" data-input="ct-draft" data-field="phones" data-slot="${i}" data-proto-id="ct-draft-phone-${i}" />
          ${(val || ed.phones.length > 1) ? ui.iconBtn({ icon: "minus", ariaLabel: `Remove phone ${i + 1}`, act: "ct-rm-field", attrs: { "data-field": "phones", "data-slot": i }, id: `ct-rm-phone-${i}` }) : ""}
        </div>`).join("")}
        ${ed.emails.map((val, i) => `<div style="display:flex;gap:0.375rem;align-items:center">
          <input class="field" type="email" aria-label="${i === 0 ? "Email" : `Email ${i + 1}`}" placeholder="${i === 0 ? "Email" : `Email ${i + 1}`}" value="${esc(val)}" data-input="ct-draft" data-field="emails" data-slot="${i}" data-proto-id="ct-draft-email-${i}" />
          ${(val || ed.emails.length > 1) ? ui.iconBtn({ icon: "minus", ariaLabel: `Remove email ${i + 1}`, act: "ct-rm-field", attrs: { "data-field": "emails", "data-slot": i }, id: `ct-rm-email-${i}` }) : ""}
        </div>`).join("")}
        ${ed.notable
          ? `<textarea class="field" rows="3" aria-label="Notes" placeholder="Notes" data-input="ct-draft" data-field="notes" data-proto-id="ct-draft-notes">${esc(ed.notes)}</textarea>`
          : `<p class="card-quiet" style="margin:0;color:var(--muted-foreground)" data-proto-id="ct-notes-readonly">Notes are read-only here.</p>`}
        <div style="display:flex;gap:0.5rem">
          ${ed.phones.length < 32 ? ui.button({ label: "Add phone", variant: "ghost", size: "sm", act: "ct-add-field", attrs: { "data-field": "phones" }, id: "ct-add-phone" }) : ""}
          ${ed.emails.length < 32 ? ui.button({ label: "Add email", variant: "ghost", size: "sm", act: "ct-add-field", attrs: { "data-field": "emails" }, id: "ct-add-email" }) : ""}
        </div>`}
      </div>
    </div>
  </div>`;
}

function contactDirectory(C, q) {
  const directory = P.nativeSuite && C.favoritesOnly ? C.contactsList.filter(c => c.favorite) : C.contactsList;
  return directory.filter(c => !q || c.name.toLowerCase().includes(q) || c.phones.some(p => p.number.toLowerCase().includes(q)) ||
    c.emails.some(e => e.address.toLowerCase().includes(q)));
}

P.captureContact = (S, el, visible) => {
  const C = S.comms;
  const { contactsList, contactsFilter, favoritesOnly } = C;
  const { id, nativeControl } = el.dataset;
  const index = Number(nativeControl.match(/^Open contact in position (\d+)$/)?.[1]) - 1;
  let contact;
  const live = () => P.nativeSuite && S.view === "Contacts" && S.comms === C && C.contactsAccess === "granted" &&
    !C.contactsEditor && !C.contactsConfirmDelete && C.contactsList === contactsList && C.contactsFilter === contactsFilter &&
    C.favoritesOnly === favoritesOnly && contact?.id === id && contactsList.find(c => c.id === id) === contact;
  return {
    current() {
      if (!visible() || el.dataset.id !== id || C.contactsOpenId ||
          el.closest('[data-proto-id="ct-list"]')?.querySelectorAll('[data-act="ct-open"]')[index] !== el) return false;
      const row = contactDirectory(C, contactsFilter.trim().toLowerCase())[index];
      contact ??= row;
      return !!row && row === contact && live();
    },
    arrived: after => live() && !el.isConnected && C.contactsOpenId === id && after?.title === "Contact details" &&
      after.controls.some(c => !c.disabled && c.el.dataset.act === "ct-edit-open" && c.el.dataset.id === id),
  };
};

function renderContacts(S) {
  const C = S.comms;
  const isEmpty = S.scenario === "empty";
  const isLoading = S.scenario === "loading";
  const isOffline = S.scenario === "offline";
  const open = C.contactsOpenId ? C.contactsList.find((c) => c.id === C.contactsOpenId) : null;

  if (open) {
    const compact = S.assistantDetent === "Sheet";
    return `<div class="view-layer" data-proto-id="view-contact-detail"${P.nativeSuite && !C.contactsConfirmDelete ? ' data-native-title="Contact details"' : ""}>
      ${ui.header({
        title: compact ? open.name : "",
        detail: true,
        back: true,
        backAct: "ct-close",
        backLabel: "Back to contacts",
        backAttrs: !C.contactsConfirmDelete && ui.native("Back to contacts"),
        actions: [
          ui.iconBtn({ icon: "pencil", ariaLabel: "Edit contact", act: "ct-edit-open", attrs: { "data-id": open.id, ...(!C.contactsConfirmDelete && ui.native("Edit contact")) }, id: "ct-edit-btn" }),
          ui.iconBtn({ icon: "trash", ariaLabel: "Delete contact", act: "ct-ask-delete", id: "ct-del-btn" }),
        ].join(""),
        id: "ct-detail-header",
      })}
      ${C.contactsConfirmDelete ? `<div class="contact-confirm-bar" role="group" aria-label="Delete contact" data-proto-id="ct-delete-confirm">
        ${ui.button({ label: "Keep", variant: "secondary", size: "sm", act: "ct-cancel-delete", id: "ct-keep-btn", cls: "btn-keep" })}
        ${ui.button({ label: "Delete", variant: "destructive", size: "sm", act: "ct-confirm-delete", attrs: { "data-id": open.id }, id: "ct-confirm-del-btn", cls: "btn-del" })}
      </div>` : ""}
      <div class="screen-scroll no-dock-pad">
        ${!compact ? `<div class="contact-hero">
          ${svgAvatar(initialsOf(open.name), open.hue, "avatar avatar-lg")}
          <h2 class="display-font" style="margin:0;font-size:var(--text-contact-name)">${esc(open.name)}</h2>
          ${open.phones.length ? `<div class="contact-actions-row" role="group" aria-label="Contact actions">
            <button type="button" class="contact-action-circle" data-act="ct-reach-call" data-number="${esc(open.phones[0].number)}" aria-label="Call ${esc(open.phones[0].number)}" data-proto-id="ct-call-btn">${icon("phone")}</button>
            <button type="button" class="contact-action-circle" data-act="ct-reach-message" data-number="${esc(open.phones[0].number)}" data-name="${esc(open.name)}" aria-label="Message ${esc(open.phones[0].number)}" data-proto-id="ct-msg-btn">${icon("messages")}</button>
            ${open.emails[0] ? `<button type="button" class="contact-action-circle" data-act="ct-reach-email" data-email="${esc(open.emails[0].address)}" aria-label="Email ${esc(open.emails[0].address)}" data-proto-id="ct-email-btn">${icon("inbox")}</button>` : ""}
          </div>` : ""}
        </div>` : ""}
        <div class="screen-pad">
          ${ui.listGroup({
            id: "ct-detail-fields",
            rows: [
              ...open.phones.map((p, i) => ui.listRow({ title: esc(p.number), detail: esc(p.type), leading: icon("phone", "ico-sm"), act: "ct-reach-call", attrs: { "data-number": p.number }, id: `ct-phone-row-${i}` })),
              ...open.emails.map((e, i) => ui.listRow({ title: esc(e.address), detail: esc(e.type), leading: icon("inbox", "ico-sm"), act: "ct-reach-email", attrs: { "data-email": e.address }, id: `ct-email-row-${i}` })),
              ...(P.nativeSuite ? [["Company", open.company], ["Job title", open.jobTitle], ["Address", open.address]]
                .filter(([, value]) => value).map(([label, value]) => ui.listRow({ title: esc(value), detail: label })) : []),
              open.notes ? ui.listRow({ title: esc(open.notes), detail: "Notes", leading: icon("fileText", "ico-sm"), id: "ct-notes-row" }) : "",
            ],
          })}
        </div>
      </div>
      ${renderCommsBar(S, {
        placeholder: `Ask about ${open.givenName || open.name.split(" ")[0]}`,
        value: C.dockQuery,
        inputKey: "ct-bar-query",
        enterAct: "ct-bar-ask",
        person: { label: open.name },
      })}
      ${renderContactEditor(S)}
    </div>`;
  }

  const q = C.contactsFilter.trim().toLowerCase();
  const showFilters = C.favoritesOnly || !isEmpty && !isLoading && !isOffline && C.contactsList.some(c => c.favorite);
  const list = isEmpty ? [] : contactDirectory(C, q);
  const addAction = ui.iconBtn({ icon: "plus", ariaLabel: "New contact", act: "ct-new-open", attrs: C.contactsAccess === "granted" && ui.native("New contact"), id: "ct-add-btn" });
  const headerHtml = C.contactsFromPhone
    ? renderPhoneTabs(S, "Contacts", addAction)
    : ui.header({ title: "Contacts", view: "Contacts", actions: addAction, id: "ct-header" });

  let body = "";
  if (C.contactsAccess !== "granted") {
    body = ui.emptyState({
      icon: "users",
      title: P.nativeSuite ? "Contacts off" : "Contacts access",
      action: ui.button({ label: C.contactsAccess === "ask" ? "Allow" : "Open Settings", variant: "solid", act: "ct-allow-access", id: "ct-allow-btn" }),
      id: "ct-access-empty",
    });
  } else if (isLoading) {
    body = ui.loadingSkeleton({ rows: 5, id: "ct-loading" });
  } else if (isOffline) {
    body = `<div class="screen-pad">${ui.banner({
      variant: "destructive",
      text: "Couldn’t load contacts",
      action: ui.button({ label: "Retry", size: "sm", variant: "outline", act: "set-scenario", attrs: { "data-scenario": "happy" }, id: "ct-retry-btn" }),
      id: "ct-failed-banner",
    })}</div>`;
  } else if (list.length === 0) {
    body = ui.emptyState({ icon: "users", title: q ? "No matches" : "No contacts", id: "ct-empty" });
  } else {
    body = `<div class="screen-pad">
      ${!P.nativeSuite && q ? `<div>${ui.chip({ label: `${q} · ${list.length}`, clearAct: "ct-clear-filter", id: "ct-filter-chip" })}</div>` : ""}
      ${ui.listGroup({
        plain: true,
        id: "ct-list",
        rows: list.map((c, index) => ui.listRow({
          title: `<strong>${esc(c.name)}</strong>`,
          leading: svgAvatar(initialsOf(c.name), c.hue),
          act: "ct-open",
          attrs: { "data-id": c.id, ...ui.native(`Open contact in position ${index + 1}`) },
          id: `ct-row-${c.id}`,
        })),
      })}
    </div>`;
  }

  return `<div class="view-layer" data-proto-id="view-contacts"${P.nativeSuite ? ` data-native-title="${C.contactsAccess === "granted" ? "Contacts" : "Contacts off"}"` : ""}>
    ${headerHtml}
    ${P.nativeSuite && C.contactsAccess === "granted" ? `<div class="screen-pad">
      <div class="prod-row">
        <input class="field" aria-label="Search contacts" placeholder="Search contacts" data-native-control="Search contacts" data-input="ct-filter-query" value="${esc(C.contactsFilter)}" data-proto-id="ct-directory-search">
        ${C.contactsFilter ? ui.iconBtn({ icon: "x", ariaLabel: "Clear search", act: "ct-clear-filter", attrs: ui.native("Clear search") }) : ""}
      </div>
      ${showFilters ? ui.tabs({
        items: ["All", "Favorites"].map(label => [label, label, "", ui.native(label)]),
        active: C.favoritesOnly ? "Favorites" : "All", act: "ct-directory-tab", ariaLabel: "Contact list", id: "ct-directory-tabs",
      }) : ""}
    </div>` : ""}
    <div class="screen-scroll no-dock-pad">${body}</div>
    ${P.nativeSuite ? "" : renderCommsBar(S, {
      placeholder: "Search or ask",
      value: C.contactsFilter,
      inputKey: "ct-filter-query",
      enterAct: "ct-bar-ask",
    })}
    ${renderContactEditor(S)}
  </div>`;
}

function renderContactReview(S, placement) {
  const req = S.comms.contactRequest;
  const assistantOpen = S.assistantDetent === "Sheet" || S.assistantDetent === "Full";
  if (!req) return "";
  if (placement === "inline" && !assistantOpen) return "";
  if (placement === "overlay" && assistantOpen) return "";

  const asks = { Dial: "Call", Text: "Text", ChangeContact: "Change contact", DeleteContact: "Delete contact" };
  const title = req.stage === "Shown" && (req.ask === "Dial" || req.ask === "Text")
    ? `${asks[req.ask]} ${req.name || req.number}`
    : asks[req.ask];
  const emergencyBlocked = Boolean(S.comms.call && S.comms.call.emergency && S.comms.call.phase !== "Ended");
  const canApprove = !req.changedOnPhone && !emergencyBlocked;

  const body = `<div style="display:flex;flex-direction:column;gap:0.625rem">
    ${req.stage === "Shown" && req.ask === "Text" ? `<div class="card-quiet" style="background:var(--background);border:1px solid var(--border)">${esc(req.text)}</div>
      ${req.linkedSegments > 1 ? `<p style="margin:0;font-size:var(--text-sm);color:var(--muted-foreground)">It likely goes as ${req.linkedSegments} linked texts</p>` : ""}` : ""}
    ${req.stage === "Choosing" ? `<div style="display:flex;flex-direction:column;gap:0.5rem" role="group" aria-label="Which number" data-proto-id="ct-review-choices-${placement}">
      ${(req.choices || []).map((ch, i) => `<button type="button" class="choice-row-btn" data-act="ct-review-choose" data-idx="${i}" data-proto-id="ct-review-choice-${placement}-${i}">
        ${svgAvatar(initialsOf(ch.name), 264, "avatar")}
        <span style="flex:1;min-width:0;display:flex;flex-direction:column">
          <strong class="truncate">${esc(ch.name)}</strong>
          <span style="font-size:var(--text-xs);color:var(--muted-foreground)" class="tabular">${esc(ch.number)} · ${esc(ch.detail || "")}</span>
        </span>
        ${icon("chevronRight", "ico-sm")}
      </button>`).join("")}
    </div>` : ""}
    ${req.stage === "Shown" && (req.ask === "ChangeContact" || req.ask === "DeleteContact") ? `<div class="contact-diff-card" data-proto-id="ct-review-diff-${placement}">
      ${svgAvatar(initialsOf(req.name), 210, "avatar")}
      <div style="flex:1;min-width:0;display:flex;flex-direction:column;gap:0.1875rem">
        <strong class="truncate">${esc(req.name)}</strong>
        ${(req.diffLines || []).map((ln) => `<span class="diff-line ${ln.kind === "remove" ? "removed" : ln.kind === "add" ? "added" : ""}">${esc(ln.text)}</span>`).join("")}
      </div>
    </div>` : ""}
    ${req.changedOnPhone ? ui.banner({
      variant: "warn",
      text: "Changed on phone",
      action: ui.button({ label: "Show again", size: "sm", act: "ct-review-show-again", id: `ct-review-again-${placement}` }),
      id: `ct-review-changed-${placement}`,
    }) : ""}
    ${emergencyBlocked ? ui.banner({ variant: "warn", text: "Unavailable during emergency call", id: `ct-review-emg-${placement}` }) : ""}
  </div>`;

  const primaryLabel = req.ask === "DeleteContact" ? "Delete" : req.ask === "ChangeContact" ? "Save" : req.ask === "Text" ? "Send" : "Call";
  const actions = [
    ui.button({ label: "Decline", variant: "secondary", size: placement === "inline" ? "sm" : "md", act: "ct-review-decline", id: `ct-review-decline-${placement}` }),
    req.stage === "Shown" ? ui.button({
      label: primaryLabel,
      variant: req.ask === "DeleteContact" ? "destructive" : "primary",
      size: placement === "inline" ? "sm" : "md",
      act: "ct-review-approve",
      disabled: !canApprove,
      id: `ct-review-approve-${placement}`,
    }) : "",
  ].join("");

  if (placement === "inline") {
    return `<section class="decision-card" role="region" aria-label="${esc(asks[req.ask])}" data-proto-id="assistant-contacts-card">
      <div class="decision-body">
        <div class="decision-title">${esc(title)}</div>
        ${req.stage === "Shown" && (req.ask === "Dial" || req.ask === "Text") ? `<div class="decision-detail tabular">${esc(req.number)}</div>` : ""}
        <div style="margin-top:0.5rem">${body}</div>
      </div>
      <div class="decision-footer">${actions}</div>
    </section>`;
  }

  return ui.sheet({
    id: "contacts-request-card",
    title,
    description: req.stage === "Shown" && (req.ask === "Dial" || req.ask === "Text") ? req.number : "Review what Alpha asked of Contacts",
    body,
    actions,
    closeAct: "ct-review-decline",
    scrimAct: "ct-review-decline",
  });
}

function renderPhoneHomeCard(S) {
  if (S.scenario === "empty") return "";
  const C = S.comms;
  const missed = C.phoneLogAccess === "granted" && !C.phoneLogFailed ? C.recents.filter((r) => r.type === "missed") : [];
  const unheard = C.voicemailReady ? C.voicemails.filter((v) => !v.heard) : [];
  const count = unheard.length + missed.length;
  if (count === 0) return "";
  const rows = [
    ...unheard.slice(0, 1).map((v) => ({ title: v.name, detail: `Voicemail · ${fmtClock(v.duration)}`, time: v.time })),
    ...missed.slice(0, 1).map((r) => ({ title: r.name, detail: "Missed", time: r.time })),
  ];
  const meta = rows[0] && rows[0].time ? { text: rows[0].time, tone: "quiet" } : null;
  return ui.homeCard({
    iconLabel: `Phone, ${count} waiting`,
    iconHtml: icon("phone", "home-card-ico"),
    count,
    act: "home-open-phone",
    id: "home-card-phone",
    body: ui.homeCardLines({ lines: rows, meta }),
  });
}

function renderMessagesHomeCard(S) {
  if (S.scenario === "empty") return "";
  const unread = S.comms.smsThreads.filter((t) => t.unread);
  if (unread.length === 0) return "";
  const lines = unread.slice(0, 2).map((t) => {
    const last = t.messages[t.messages.length - 1];
    return { title: t.name, detail: last ? last.body : "" };
  });
  const meta = unread[0] && unread[0].time ? { text: unread[0].time, tone: "quiet" } : null;
  return ui.homeCard({
    iconLabel: `Messages, ${unread.length} unread`,
    iconHtml: icon("messages", "home-card-ico"),
    count: unread.length,
    act: "home-open-messages",
    id: "home-card-messages",
    body: ui.homeCardLines({ lines, meta }),
  });
}

P.registerDomain("comms", {
  state: createCommsState,

  views: {
    Phone: (S) => { syncCommsBadges(S); return renderPhone(S); },
    Messages: (S) => { syncCommsBadges(S); return renderMessages(S); },
    Contacts: (S) => { syncCommsBadges(S); return renderContacts(S); },
  },

  slots: {
    "phone/stage": (S) => renderCallStrip(S, true),
    "settings/phone": (S) => renderPhoneDetails(S),
    "assistant/contacts": (S) => renderContactReview(S, "inline"),
    "home/card:PhoneCard": (S) => renderPhoneHomeCard(S),
    "home/card:MessagesCard": (S) => renderMessagesHomeCard(S),
  },

  overlays: (S) => ({
    top: renderCallStrip(S, false),
    modal: renderContactReview(S, "overlay"),
  }),

  actions: {
    "home-open-phone": (S, el, ctx) => {
      S.comms.phoneTab = S.comms.voicemailReady && S.comms.voicemails.some((v) => !v.heard) ? "Voicemail" : "Recents";
      ctx.navTo("Phone");
      return false;
    },
    "home-open-messages": (S, el, ctx) => {
      const unread = S.comms.smsThreads.filter((t) => t.unread);
      if (unread.length === 1) {
        openSmsThread(S, unread[0]);
      } else {
        if (P.nativeSuite) closeSmsPane(S.comms);
        S.comms.smsPane = "Threads";
        S.comms.smsFilter = "UnreadThreads";
      }
      syncCommsBadges(S);
      ctx.navTo("Messages");
      return false;
    },
    "comms-open-alpha": (S) => { S.assistantDetent = "Sheet"; },
    "comms-dock-talk": (S, el, ctx) => { ctx.applyScenario("voice"); },
    "phone-pick-tab": (S, el, ctx) => {
      const tab = el.dataset.tab;
      if (P.nativeSuite) S.comms.phoneExpanded = null;
      if (!P.nativeSuite && tab === "Contacts") {
        S.comms.contactsFromPhone = true;
        ctx.navTo("Contacts");
        return false;
      }
      S.comms.phoneTab = tab;
      S.comms.contactsFromPhone = false;
      if (S.view !== "Phone") {
        ctx.navTo("Phone");
        return false;
      }
    },
    "phone-filter": (S, el) => {
      if (S.comms.phoneFilter === el.dataset.filter || S.comms.phoneLogAccess !== "granted") return;
      S.comms.phoneFilter = el.dataset.filter;
      if (P.nativeSuite) S.comms.phoneExpanded = null;
    },
    "phone-clear-query": (S) => {
      S.comms.phoneQuery = "";
      if (P.nativeSuite) S.comms.phoneExpanded = null;
    },
    "phone-expand-recent": (S, el) => {
      const C = S.comms;
      if (C.phoneLogAccess !== "granted" || C.call) return;
      C.phoneExpanded = C.phoneExpanded === el.dataset.id ? null : el.dataset.id;
    },
    "phone-contact-details": (S, el) => {
      if (S.comms.contactsAccess === "granted" && !S.comms.call) S.comms.phoneContactId = el.dataset.id;
    },
    "phone-new-contact": (S, el) => {
      const C = S.comms;
      if (C.call || C.phoneContactDraft || C.phoneContactId) return;
      let phone = "";
      if (C.phoneTab === "Keypad") phone = C.phoneNumber;
      if (C.phoneTab === "Recents") {
        if (C.phoneLogAccess !== "granted" || C.phoneExpanded !== el.dataset.id) return;
        phone = C.recents.find(r => r.id === C.phoneExpanded)?.number;
        if (!phone) return;
      }
      C.phoneExpanded = null;
      C.phoneTab = "Contacts";
      C.phoneContactDraft = { name: "", phone, label: "" };
    },
    "phone-close-contact": (S) => {
      S.comms.phoneContactId = null;
      S.comms.phoneContactDraft = null;
    },
    "phone-save-contact": (S, el, ctx) => {
      const C = S.comms, draft = C.phoneContactDraft;
      if (!draft?.name.trim() || !draft.phone.trim()) return;
      if (C.contactsAccess !== "granted") { ctx.showToast("Contacts access needed"); return; }
      C.contactsList.push({ id: `ct${Date.now()}`, name: draft.name.trim(), givenName: draft.name.trim(), familyName: "",
        hue: 210, phones: [{ number: draft.phone.trim(), type: draft.label.trim() || "Mobile" }], emails: [], notes: "" });
      C.phoneContactDraft = null;
      ctx.showToast("Contact saved");
    },
    "phone-ask": (S) => {
      S.assistantDraft = S.comms.phoneAsk || "";
      S.comms.phoneAsk = "";
      S.assistantDetent = "Sheet";
    },
    "phone-allow-log": (S) => {
      if (S.comms.phoneLogAccess === "ask") S.comms.phoneLogAccess = "prompt";
    },
    "phone-deny-log": (S) => {
      if (S.comms.phoneLogAccess === "prompt") S.comms.phoneLogAccess = "settings";
    },
    "phone-grant-log": (S) => {
      if (S.comms.phoneLogAccess === "prompt") S.comms.phoneLogAccess = "granted";
    },
    "phone-retry-log": (S) => {
      S.comms.phoneLogFailed = false;
      if (S.scenario === "offline") S.scenario = "happy";
    },
    "phone-digit": (S, el) => {
      if (S.comms.phoneNumber.length < MAX_DIAL_DIGITS) S.comms.phoneNumber += el.dataset.digit || "";
    },
    "phone-bksp": (S) => { S.comms.phoneNumber = S.comms.phoneNumber.slice(0, -1); },
    "phone-dial-recent": (S, el) => {
      const row = S.comms.recents.find((r) => r.id === el.dataset.id);
      if (!row) return;
      S.comms.call = { id: `c${Date.now()}`, name: row.name, number: row.number, phase: "Active", seconds: 1, muted: false, speaker: false, expanded: true, emergency: false };
    },
    "phone-dial-matched": (S, el) => {
      S.comms.call = { id: `c${Date.now()}`, name: el.dataset.name, number: el.dataset.number, phase: "Dialing", seconds: 0, muted: false, speaker: false, expanded: true, emergency: false };
    },
    "phone-dial-typed": (S, el, ctx) => {
      const num = S.comms.phoneNumber.trim();
      if (!num) return;
      const digits = num.replace(/\D/g, "");
      if (digits === "911" || digits === "112") {
        ctx.openConfirm({
          id: "phone-emergency-dialog",
          title: "Emergency call",
          description: `Dial ${digits} directly through Android Telecom? Alpha never dials emergency numbers automatically.`,
          confirmLabel: `Dial ${digits}`,
          danger: true,
          onConfirm: () => {
            S.comms.call = { id: `c${Date.now()}`, name: `Emergency ${digits}`, number: digits, phase: "Dialing", seconds: 0, muted: false, speaker: false, expanded: true, emergency: true };
          },
        });
        return false;
      }
      const match = S.comms.contactsList.find((c) => c.phones.some((p) => p.number.replace(/\D/g, "") === digits));
      S.comms.call = { id: `c${Date.now()}`, name: match ? match.name : num, number: num, phase: "Dialing", seconds: 0, muted: false, speaker: false, expanded: true, emergency: false };
    },
    "phone-bar-ask": (S) => {
      const q = S.comms.phoneQuery.trim();
      S.comms.phoneQuery = "";
      S.assistantDetent = "Sheet";
      if (q && typeof S.assistantDraft === "string") S.assistantDraft = q;
    },
    "call-demo-incoming": (S) => {
      S.comms.call = { id: `c${Date.now()}`, name: "Maya Chen", number: "+1 (415) 555-0183", phase: "Incoming", seconds: 0, muted: false, speaker: false, expanded: true, emergency: false };
    },
    "call-answer": (S, el) => {
      if (!currentRing(S, el)) return;
      S.comms.call.phase = "Active";
      S.comms.call.seconds = 0;
    },
    "call-decline": (S, el) => {
      if (currentRing(S, el)) S.comms.call = null;
    },
    "call-toggle-stage": (S, el, ctx) => {
      if (!shownCall(S, el)) return;
      if (!P.COMMS_VIEWS.has(S.view)) {
        S.comms.call.expanded = true;
        ctx.navTo("Phone");
        return false;
      }
      S.comms.call.expanded = !S.comms.call.expanded;
    },
    "call-toggle-mute": (S, el) => {
      const call = shownCall(S, el);
      if (call) call.muted = !call.muted;
    },
    "call-toggle-speaker": (S, el) => {
      const call = shownCall(S, el);
      if (call) call.speaker = !call.speaker;
    },
    "call-notes": (S, el, ctx) => {
      const call = shownCall(S, el);
      if (!call || call.phase === "Incoming") return;
      call.expanded = false;
      ctx.navTo("Notes", { newNoteTitle: `Call with ${call.name}` });
      return false;
    },
    "call-resume": (S, el) => {
      const call = shownCall(S, el);
      if (call?.phase === "Held") call.phase = "Active";
    },
    "call-toggle-hold": (S) => {
      if (!S.comms.call) return;
      S.comms.call.phase = S.comms.call.phase === "Held" ? "Active" : "Held";
    },
    "call-end": (S, el, ctx) => {
      const call = shownCall(S, el);
      if (!call || call.phase === "Incoming") return;
      if (P.nativeSuite) S.comms.call = null;
      else {
        call.phase = "Ended";
        call.expanded = false;
      }
      ctx.showToast("Call ended");
    },
    "vm-open": (S, el) => {
      const vm = S.comms.voicemails.find((v) => v.id === el.dataset.id);
      if (!vm) return;
      vm.heard = true;
      S.comms.openVoicemailId = vm.id;
      S.comms.voicemailPlaying = false;
      S.comms.voicemailPos = 0;
      S.comms.voicemailConfirmDelete = false;
      syncCommsBadges(S);
    },
    "vm-close": (S) => {
      S.comms.openVoicemailId = null;
      S.comms.voicemailPlaying = false;
      S.comms.voicemailConfirmDelete = false;
    },
    "vm-toggle-play": (S) => { S.comms.voicemailPlaying = !S.comms.voicemailPlaying; },
    "vm-retry-audio": (S) => {
      const vm = S.comms.voicemails.find((v) => v.id === S.comms.openVoicemailId);
      if (vm) vm.audioState = "loaded";
    },
    "vm-callback": (S, el) => {
      S.comms.phoneNumber = keypadDigits(el.dataset.number);
      S.comms.phoneTab = "Keypad";
    },
    "vm-message": openAddressedSms,
    "vm-ask-delete": (S) => { S.comms.voicemailPlaying = false; S.comms.voicemailConfirmDelete = true; },
    "vm-cancel-delete": (S) => { S.comms.voicemailConfirmDelete = false; },
    "vm-confirm-delete": (S, el, ctx) => {
      const idx = S.comms.voicemails.findIndex((v) => v.id === S.comms.openVoicemailId);
      if (idx < 0) return;
      const [removed] = S.comms.voicemails.splice(idx, 1);
      S.comms._deletedVm = { idx, item: removed };
      S.comms.openVoicemailId = null;
      S.comms.voicemailConfirmDelete = false;
      S.comms.voicemailBanner = "queued";
      syncCommsBadges(S);
      ctx.showToast("Voicemail deletion queued", "Undo", () => {
        if (S.comms._deletedVm) {
          S.comms.voicemails.splice(S.comms._deletedVm.idx, 0, S.comms._deletedVm.item);
          S.comms._deletedVm = null;
          S.comms.voicemailBanner = "kept";
          syncCommsBadges(S);
        }
      });
    },
    "vm-undo-delete": (S) => {
      if (S.comms._deletedVm) {
        S.comms.voicemails.splice(S.comms._deletedVm.idx, 0, S.comms._deletedVm.item);
        S.comms._deletedVm = null;
        S.comms.voicemailBanner = "kept";
        syncCommsBadges(S);
      }
    },
    "phone-details-allow": (S, el, ctx) => { S.comms.phoneDetails.access = "granted"; ctx.showToast("Phone state access allowed"); },
    "phone-set-role": (S, el, ctx) => {
      if (el.dataset.role === "phone") S.comms.phoneDetails.phoneAlpha = true;
      else S.comms.phoneDetails.smsAlpha = true;
      ctx.showToast("Set Alpha as default app");
    },

    // Messages actions
    "sms-allow-access": (S, el, ctx) => { S.comms.smsAccess = "granted"; ctx.showToast("SMS access allowed"); },
    "sms-open-search": (S) => { S.comms.smsSearchOpen = true; },
    "sms-close-search": (S) => { S.comms.smsSearchOpen = false; S.comms.smsQuery = ""; },
    "sms-clear-query": (S) => { S.comms.smsQuery = ""; },
    "sms-filter": (S, el) => { S.comms.smsFilter = el.dataset.filter; },
    "sms-ask": (S) => {
      S.assistantDraft = S.comms.smsAsk || "";
      S.comms.smsAsk = "";
      S.assistantDetent = "Sheet";
    },
    "sms-open-new": (S) => {
      const C = S.comms;
      if (P.nativeSuite) closeSmsPane(C);
      C.smsPane = "New";
      C.smsNewTo = [];
      C.smsNewQuery = C.smsNewBody = "";
    },
    "sms-start-draft": (S, el, ctx) => {
      const C = S.comms;
      const numbers = nativeSmsAddresses(C);
      if (!P.nativeSuite || C.smsPane !== "New" || !numbers.length) return;
      const body = C.smsNewBody;
      let thread = C.smsThreads.find(t => t.addresses.length === numbers.length &&
        t.addresses.every(a => numbers.includes(a.replace(/[\s().-]/g, ""))));
      if (thread && body && C.smsDrafts[thread.id] && C.smsDrafts[thread.id] !== body) {
        ctx.showToast("This conversation already has an unsent draft.");
        return;
      }
      if (!thread) {
        thread = { id: `local-${C.smsVisit}`, name: C.smsNewQuery.trim() || numbers.join(", "), addresses: numbers,
          group: numbers.length > 1, hue: 240, time: "Now", unread: false, messages: [] };
        C.smsThreads.unshift(thread);
      }
      openSmsThread(S, thread);
      if (body) C.smsDrafts[thread.id] = body;
    },
    "sms-open-thread": (S, el) => {
      const t = S.comms.smsThreads.find(x => x.id === el.dataset.id);
      if (t) openSmsThread(S, t);
    },
    "sms-close-sub": (S) => { closeSmsPane(S.comms); },
    "sms-open-people": (S) => { S.comms.smsPeopleSheetOpen = true; },
    "sms-close-people": (S) => { S.comms.smsPeopleSheetOpen = false; },
    "sms-open-person": (S, el, ctx) => {
      S.comms.smsPeopleSheetOpen = false;
      if (el.dataset.contact) {
        S.comms.contactsOpenId = el.dataset.contact;
        S.comms.contactsEditor = null;
      } else {
        S.comms.contactsOpenId = null;
        S.comms.contactsEditor = { mode: "Adding", givenName: "", familyName: "", phones: [el.dataset.addr || ""], emails: [""], notes: "", notable: true, problem: null };
      }
      ctx.navTo("Contacts");
      return false;
    },
    "sms-call-thread": (S, el, ctx) => {
      S.comms.phoneNumber = keypadDigits(el.dataset.number);
      S.comms.phoneTab = "Keypad";
      ctx.navTo("Phone");
      return false;
    },
    "sms-select-msg": (S, el) => {
      S.comms.smsSelectedMsgId = S.comms.smsSelectedMsgId === el.dataset.id ? null : el.dataset.id;
    },
    "sms-copy-msg": (S, el, ctx) => { S.comms.smsSelectedMsgId = null; ctx.showToast("Copied!"); },
    "sms-retry-msg": (S, el, ctx) => {
      const t = S.comms.smsThreads.find((x) => x.id === S.comms.smsOpenThreadId);
      const m = t && t.messages.find((x) => x.id === el.dataset.id);
      if (m) m.status = "delivered";
      S.comms.smsSelectedMsgId = null;
      ctx.showToast("Message sent");
    },
    "sms-ask-del-msg": (S, el, ctx) => {
      const msgId = el.dataset.id;
      ctx.openConfirm({
        id: "sms-delete-dialog",
        title: "Delete message?",
        description: "This removes the message from this conversation.",
        confirmLabel: "Delete",
        danger: true,
        onConfirm: () => {
          const t = S.comms.smsThreads.find((x) => x.id === S.comms.smsOpenThreadId);
          if (t) t.messages = t.messages.filter((m) => m.id !== msgId);
          S.comms.smsSelectedMsgId = null;
          ctx.showToast("Message deleted");
        },
      });
      return false;
    },
    "sms-open-options": (S) => { S.comms.smsOptions = true; },
    "sms-close-options": (S) => { S.comms.smsOptions = false; },
    "sms-attach-pic": (S, el, ctx) => {
      if (P.nativeSuite) S.comms.smsOptions = false;
      if (S.comms.smsAttachments.length >= 5) { ctx.showToast("Up to 5 pictures per message"); return; }
      S.comms.smsAttachments.push(`photo-${S.comms.smsAttachments.length + 1}.jpg`);
    },
    "sms-rm-pic": (S, el) => { S.comms.smsAttachments.splice(Number(el.dataset.idx), 1); },
    "sms-pick-sim": (S, el) => { S.comms.smsSelectedSim = el.dataset.sim; },
    "sms-resolve-conflict": (S) => { S.comms.smsDraftConflict = false; },
    "sms-dictate-start": (S) => { S.comms.smsDictating = true; },
    "sms-dictate-cancel": (S) => { S.comms.smsDictating = false; },
    "sms-dictate-stop": (S) => {
      S.comms.smsDictating = false;
      const tid = S.comms.smsOpenThreadId;
      if (tid) S.comms.smsDrafts[tid] = ((S.comms.smsDrafts[tid] || "") + " Heading downstairs now.").trim();
    },
    "sms-send": (S, el, ctx) => {
      const t = S.comms.smsThreads.find((x) => x.id === S.comms.smsOpenThreadId);
      if (!t) return;
      const body = (S.comms.smsDrafts[t.id] || "").trim();
      const pics = S.comms.smsAttachments.length;
      if (!body && pics === 0) return;
      const offline = S.scenario === "offline";
      t.messages.push({ id: `sm${Date.now()}`, dir: "out", sender: "You", body: body || "Picture", attachments: pics || undefined, time: "Just now", date: "Today", status: offline ? "failed" : "delivered" });
      t.time = "Just now";
      S.comms.smsDrafts[t.id] = "";
      S.comms.smsAttachments = [];
      S.comms.smsSendStatus = offline ? "failed" : "sent";
      ctx.showToast(offline ? "Not sent" : `Delivered to ${t.name}`);
    },
    "sms-alpha-draft-discard": (S, el, ctx) => { S.comms.smsAlphaDraft = null; ctx.showToast("Draft discarded"); },
    "sms-alpha-draft-edit": (S) => {
      if (!S.comms.smsAlphaDraft) return;
      S.comms.smsDrafts[S.comms.smsAlphaDraft.threadId] = S.comms.smsAlphaDraft.text;
      S.comms.smsAlphaDraft = null;
    },
    "sms-alpha-draft-send": (S, el, ctx) => {
      if (!S.comms.smsAlphaDraft) return;
      const t = S.comms.smsThreads.find((x) => x.id === S.comms.smsAlphaDraft.threadId);
      if (t) {
        t.messages.push({ id: `sm${Date.now()}`, dir: "out", sender: "You", body: S.comms.smsAlphaDraft.text, time: "Just now", date: "Today", status: "delivered" });
        t.time = "Just now";
      }
      S.comms.smsAlphaDraft = null;
      ctx.showToast("Sent");
    },
    "sms-bar-ask": (S) => {
      const q = S.comms.smsQuery.trim();
      S.comms.smsQuery = "";
      S.assistantDetent = "Sheet";
      if (q && typeof S.assistantDraft === "string") S.assistantDraft = q;
    },
    "sms-new-pick-contact": (S, el) => {
      const ct = S.comms.contactsList.find((c) => c.id === el.dataset.id);
      if (!ct || !ct.phones[0]) return;
      if (!S.comms.smsNewTo.some((r) => r.number === ct.phones[0].number)) {
        S.comms.smsNewTo.push({ label: ct.name, number: ct.phones[0].number });
      }
      S.comms.smsNewQuery = "";
    },
    "sms-new-add-typed": (S) => {
      const v = S.comms.smsNewQuery.trim();
      if (!v) return;
      S.comms.smsNewTo.push({ label: v, number: v });
      S.comms.smsNewQuery = "";
    },
    "sms-new-rm-to": (S, el) => { S.comms.smsNewTo.splice(Number(el.dataset.idx), 1); },
    "sms-new-send": (S, el, ctx) => {
      if (S.comms.smsNewTo.length === 0 || !S.comms.smsNewBody.trim()) return;
      const name = S.comms.smsNewTo.map((r) => r.label).join(", ");
      const id = `s${Date.now()}`;
      S.comms.smsThreads.unshift({
        id, name, addresses: S.comms.smsNewTo.map((r) => r.number), group: S.comms.smsNewTo.length > 1, hue: 240,
        time: "Just now", unread: false,
        messages: [{ id: `sm${Date.now()}`, dir: "out", sender: "You", body: S.comms.smsNewBody.trim(), time: "Just now", date: "Today", status: "delivered" }],
      });
      S.comms.smsPane = "Conversation";
      S.comms.smsOpenThreadId = id;
      S.comms.smsNewTo = [];
      S.comms.smsNewBody = "";
      ctx.showToast(`Sent to ${name}`);
    },

    // Contacts actions
    "ct-allow-access": (S, el, ctx) => { S.comms.contactsAccess = "granted"; ctx.showToast("Contacts access allowed"); },
    "ct-directory-tab": (S, el) => { S.comms.favoritesOnly = el.dataset.tab === "Favorites"; },
    "ct-clear-filter": (S) => { S.comms.contactsFilter = ""; },
    "ct-open": (S, el) => { S.comms.contactsOpenId = el.dataset.id; S.comms.contactsConfirmDelete = false; },
    "ct-close": (S) => { S.comms.contactsOpenId = null; S.comms.contactsConfirmDelete = false; },
    "ct-reach-call": (S, el, ctx) => {
      // Spec: Call opens Phone with number filled in, and does nothing else (never auto-dials)
      S.comms.phoneNumber = keypadDigits(el.dataset.number);
      S.comms.phoneTab = "Keypad";
      ctx.navTo("Phone");
      return false;
    },
    "ct-reach-message": openAddressedSms,
    "ct-reach-email": (S, el, ctx) => {
      if (S.inbox) {
        S.inbox.composeOpen = true;
        S.inbox.draft.to = el.dataset.email ? [el.dataset.email] : [];
      }
      ctx.navTo("Inbox");
      return false;
    },
    "ct-ask-delete": (S) => { S.comms.contactsConfirmDelete = true; },
    "ct-cancel-delete": (S) => { S.comms.contactsConfirmDelete = false; },
    "ct-confirm-delete": (S, el, ctx) => {
      S.comms.contactsList = S.comms.contactsList.filter((c) => c.id !== el.dataset.id);
      S.comms.contactsOpenId = null;
      S.comms.contactsConfirmDelete = false;
      ctx.showToast("Contact deleted");
    },
    "ct-new-open": (S) => {
      S.comms.contactsEditor = { mode: "Adding", givenName: "", familyName: "", phones: [""], emails: [""], notes: "", notable: true, problem: null };
    },
    "ct-edit-open": (S, el) => {
      const ct = S.comms.contactsList.find((c) => c.id === el.dataset.id);
      if (!ct) return;
      S.comms.contactsEditor = {
        mode: "Changing", id: ct.id, givenName: P.nativeSuite ? ct.name : ct.givenName, familyName: P.nativeSuite ? "" : ct.familyName,
        ...(P.nativeSuite ? {
          company: ct.company, jobTitle: ct.jobTitle, address: ct.address, favorite: ct.favorite,
          phoneKind: ct.phones[0]?.type, emailKind: ct.emails[0]?.type,
        } : {}),
        phones: ct.phones.length ? ct.phones.map((p) => p.number) : [""],
        emails: ct.emails.length ? ct.emails.map((e) => e.address) : [""],
        notes: ct.notes || "", notable: true, problem: null,
      };
    },
    "ct-draft-favorite": (S) => {
      const ed = S.comms.contactsEditor;
      if (P.nativeSuite && ed) ed.favorite = !ed.favorite;
    },
    "ct-choose-kind": (S, el) => {
      const ed = S.comms.contactsEditor;
      const { kind, val } = el.dataset;
      if (P.nativeSuite && ed && (kind === "phoneKind" || kind === "emailKind")) ed[kind] = val;
    },
    "ct-close-editor": (S) => { S.comms.contactsEditor = null; },
    "ct-add-field": (S, el) => {
      const ed = S.comms.contactsEditor;
      const f = el.dataset.field;
      if (ed && (f === "phones" || f === "emails") && ed[f].length < 32) ed[f].push("");
    },
    "ct-rm-field": (S, el) => {
      const ed = S.comms.contactsEditor;
      const f = el.dataset.field;
      if (!ed || (f !== "phones" && f !== "emails")) return;
      ed[f].splice(Number(el.dataset.slot), 1);
      if (ed[f].length === 0) ed[f].push("");
    },
    "ct-save": (S, el, ctx) => {
      const ed = S.comms.contactsEditor;
      if (!ed) return;
      const original = P.nativeSuite ? S.comms.contactsList.find(c => c.id === ed.id) : null;
      const phones = ed.phones.map((v, index) => ({
        number: v.trim(), type: (index === 0 ? ed.phoneKind : original?.phones[index]?.type) || "Mobile",
      })).filter(p => p.number);
      const emails = ed.emails.map((v, index) => ({
        address: v.trim(), type: (index === 0 ? ed.emailKind : original?.emails[index]?.type) || (P.nativeSuite ? "Personal" : "Home"),
      })).filter(e => e.address);
      const name = `${ed.givenName.trim()} ${ed.familyName.trim()}`.trim() || phones[0]?.number || emails[0]?.address || "";
      if (!name) { ed.problem = "Add a name, number, or email."; return; }
      const extra = P.nativeSuite ? {
        company: ed.company?.trim(), jobTitle: ed.jobTitle?.trim(), address: ed.address?.trim(), favorite: ed.favorite,
      } : {};
      if (ed.mode === "Changing" && ed.id) {
        const ct = S.comms.contactsList.find((c) => c.id === ed.id);
        if (ct) {
          ct.givenName = ed.givenName.trim();
          ct.familyName = ed.familyName.trim();
          ct.name = name;
          Object.assign(ct, extra);
          ct.phones = phones;
          ct.emails = emails;
          ct.notes = ed.notes.trim();
        }
      } else {
        S.comms.contactsList.push({ id: `ct${Date.now()}`, givenName: ed.givenName.trim(), familyName: ed.familyName.trim(), name, hue: 200, phones, emails, notes: ed.notes.trim(), ...extra });
      }
      S.comms.contactsEditor = null;
      ctx.showToast("Contact saved");
    },
    "ct-bar-ask": (S) => {
      const q = (S.comms.contactsOpenId ? S.comms.dockQuery : S.comms.contactsFilter).trim();
      S.comms.dockQuery = "";
      S.assistantDetent = "Sheet";
      if (q && typeof S.assistantDraft === "string") S.assistantDraft = q;
    },

    // Agent contact review actions
    "ct-review-choose": (S, el) => {
      const req = S.comms.contactRequest;
      if (!req || !req.choices) return;
      const picked = req.choices[Number(el.dataset.idx)];
      if (!picked) return;
      req.stage = "Shown";
      req.contactId = picked.contactId;
      req.name = picked.name;
      req.number = picked.number;
    },
    "ct-review-show-again": (S) => {
      if (S.comms.contactRequest) S.comms.contactRequest.changedOnPhone = false;
    },
    "ct-review-decline": (S, el, ctx) => {
      S.comms.contactRequest = null;
      ctx.showToast("Declined");
    },
    "ct-review-approve": (S, el, ctx) => {
      const req = S.comms.contactRequest;
      if (!req) return;
      if (req.ask === "ChangeContact") {
        const ct = S.comms.contactsList.find((c) => c.id === req.contactId);
        if (ct) ct.emails = [{ address: "daniel.park@forma.design", type: "Work" }];
        ctx.showToast(`Saved changes to ${req.name}`);
      } else if (req.ask === "Text") {
        ctx.showToast(`Sent text to ${req.name}`);
      } else if (req.ask === "Dial") {
        S.comms.call = { id: `c${Date.now()}`, name: req.name, number: req.number, phase: "Dialing", seconds: 0, muted: false, speaker: false, expanded: true, emergency: false };
      } else {
        ctx.showToast("Approved");
      }
      S.comms.contactRequest = null;
    },
  },

  inputs: {
    "phone-bar-query": (S, el) => {
      S.comms.phoneQuery = el.value;
      if (P.nativeSuite) S.comms.phoneExpanded = null;
    },
    "phone-ask": (S, el) => { S.comms.phoneAsk = el.value; },
    "phone-contact-name": (S, el) => { if (S.comms.phoneContactDraft) S.comms.phoneContactDraft.name = el.value; },
    "phone-contact-phone": (S, el) => { if (S.comms.phoneContactDraft) S.comms.phoneContactDraft.phone = el.value; },
    "phone-contact-label": (S, el) => { if (S.comms.phoneContactDraft) S.comms.phoneContactDraft.label = el.value; },
    "phone-number": (S, el, ctx, event) => {
      const digits = keypadDigits(el.value);
      if (!digits && el.value && event?.data?.length === 1) return;
      S.comms.phoneNumber = digits;
    },
    "vm-seek": (S, el) => { S.comms.voicemailPos = Number(el.value) || 0; },
    "sms-query": (S, el) => { S.comms.smsQuery = el.value; },
    "sms-ask": (S, el) => { S.comms.smsAsk = el.value; },
    "sms-new-number": (S, el) => { S.comms.smsNewNumber = el.value; },
    "sms-draft": (S, el) => { if (S.comms.smsOpenThreadId) S.comms.smsDrafts[S.comms.smsOpenThreadId] = el.value; },
    "sms-new-query": (S, el) => { S.comms.smsNewQuery = el.value; },
    "sms-new-body": (S, el) => { S.comms.smsNewBody = el.value; },
    "ct-filter-query": (S, el) => { S.comms.contactsFilter = el.value; },
    "ct-bar-query": (S, el) => { S.comms.dockQuery = el.value; },
    "ct-draft": (S, el) => {
      const ed = S.comms.contactsEditor;
      if (!ed) return false;
      const f = el.dataset.field;
      if (f === "phones" || f === "emails") ed[f][Number(el.dataset.slot)] = el.value;
      else if (f === "givenName" || f === "familyName" || f === "notes" ||
          (P.nativeSuite && ["company", "jobTitle", "address"].includes(f))) ed[f] = el.value;
      ed.problem = null;
      return false;
    },
  },

  scenarios: {
    "phone-roles": (S) => {
      S.view = "Settings";
      S.sys.page = "Phone";
    },
    "incoming-call": (S) => {
      S.comms.call = {
        id: `call-in-${Date.now()}`,
        name: "Daniel Park",
        number: "+1 (415) 555-0194",
        phase: "Incoming",
        seconds: 0,
        muted: false,
        speaker: false,
        expanded: true,
        emergency: false,
      };
      S.view = "Phone";
      S.assistantDetent = P.nativeSuite ? "Bar" : "Sheet";
    },
    "contact-request": (S) => {
      S.comms.contactRequest = buildSampleContactRequest("ChangeContact");
    },
    "emergency": (S) => {
      S.comms.contactRequest = null;
      S.comms.phoneNumber = "911";
    },
    "*": (S, scenario) => {
      S.comms.phoneLogAccess = scenario === "phone-log" ? "ask" : scenario === "phone-denied" ? "settings" : "granted";
      S.comms.phoneLogFailed = scenario === "phone-error";
      S.comms.voicemailReady = scenario !== "phone-no-voicemail";
      if (["phone-log", "phone-denied", "phone-error", "phone-no-voicemail"].includes(scenario)) {
        S.view = "Phone";
        S.comms.phoneTab = "Recents";
        S.comms.phoneExpanded = null;
        S.comms.phoneQuery = "";
        S.comms.phoneFilter = "AllCalls";
      }
      S.comms.phoneDetails.phoneAlpha = scenario !== "phone-roles";
      S.comms.phoneDetails.smsAlpha = scenario !== "phone-roles";
      S.comms.call = null;
      S.comms.contactRequest = null;
      S.comms.phoneDialBanner = null;
      S.comms.voicemailBanner = null;
      syncCommsBadges(S);
    },
  },

  tick: (S) => {
    let dirty = false;
    const call = S.comms.call;
    if (call) {
      if (call.phase === "Dialing") {
        call.seconds += 1;
        if (call.seconds >= 2) { call.phase = "Active"; call.seconds = 0; }
        dirty = true;
      } else if (call.phase === "Active") {
        call.seconds += 1;
        dirty = true;
      } else if (call.phase === "Ended") {
        call._endedTicks = (call._endedTicks || 0) + 1;
        if (call._endedTicks >= 3) S.comms.call = null;
        dirty = true;
      }
    }
    if (S.comms.voicemailPlaying && S.comms.openVoicemailId) {
      const vm = S.comms.voicemails.find((v) => v.id === S.comms.openVoicemailId);
      if (vm) {
        S.comms.voicemailPos += 1;
        if (S.comms.voicemailPos >= vm.duration) {
          S.comms.voicemailPos = 0;
          S.comms.voicemailPlaying = false;
        }
        dirty = true;
      }
    }
    return dirty;
  },

  onBack: (S) => {
    const call = standaloneCall(S);
    if (call?.expanded) {
      call.expanded = false;
      return true;
    }
    if (P.nativeSuite && S.view === "Phone" && S.comms.call && S.assistantDetent !== "Bar") return false;
    if (S.view === "Phone" && S.comms.phoneLogAccess === "prompt") {
      S.comms.phoneLogAccess = "settings";
      return true;
    }
    if (S.comms.contactRequest) { S.comms.contactRequest = null; return true; }
    if (S.view === "Contacts") {
      if (S.comms.contactsEditor) { S.comms.contactsEditor = null; return true; }
      if (S.comms.contactsConfirmDelete) { S.comms.contactsConfirmDelete = false; return true; }
      if (S.comms.contactsOpenId) { S.comms.contactsOpenId = null; return true; }
    }
    if (S.view === "Messages") {
      if (S.comms.smsPeopleSheetOpen) { S.comms.smsPeopleSheetOpen = false; return true; }
      if (P.nativeSuite && S.comms.smsOptions) { S.comms.smsOptions = false; return true; }
      if (S.comms.smsPane !== "Threads") {
        if (P.nativeSuite) closeSmsPane(S.comms);
        else { S.comms.smsPane = "Threads"; S.comms.smsSelectedMsgId = null; }
        return true;
      }
      if (S.comms.smsSearchOpen) { S.comms.smsSearchOpen = false; S.comms.smsQuery = ""; return true; }
    }
    if (P.nativeSuite && S.view === "Phone" && (S.comms.phoneContactDraft || S.comms.phoneContactId)) {
      S.comms.phoneContactDraft = null;
      S.comms.phoneContactId = null;
      return true;
    }
    if (S.view === "Phone" && S.comms.openVoicemailId) {
      S.comms.openVoicemailId = null;
      S.comms.voicemailPlaying = false;
      return true;
    }
    return false;
  },

  onNavigate: (S, nextView) => {
    if (nextView !== "Contacts") S.comms.contactsFromPhone = false;
  },

  reply: (S, text) => {
    const q = text.trim().toLowerCase();
    if (/^text maya\b/.test(q)) {
      S.comms.contactRequest = buildSampleContactRequest("Text");
      return "Prepared a text to Maya Chen for your review. Nothing is sent until you tap Send.";
    }
    if (/^call maya\b/.test(q)) {
      S.comms.contactRequest = buildSampleContactRequest("Choosing");
      return "Maya Chen has two numbers saved — choose which one to call.";
    }
    if (/^update daniel'?s? email\b/.test(q)) {
      S.comms.contactRequest = buildSampleContactRequest("ChangeContact");
      return "I prepared a contact update for Daniel Park. Review the line-by-line changes below.";
    }
    return undefined;
  },
});
})();
