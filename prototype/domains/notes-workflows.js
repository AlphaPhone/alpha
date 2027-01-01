(() => {
const P = window.AlphaProto;
const { ui } = P;
const { esc, fmtTime } = ui;

const screenStep = { "data-story": 'spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"', "data-quint": "screenStepAllowed" };

function listSearch({ label, input, clear, query, offered }) {
  const attrs = offered ? { "data-clear-input": input } : { "data-screen-withheld": true };
  return {
    field: `<div class="search-wrap prod-row" data-proto-id="${input}-wrap"${offered ? "" : " data-screen-withheld"}>
      <span class="search-ico">${ui.icon("search", "ico-sm")}</span>
      <input type="search" class="search-input" placeholder="${label}" aria-label="${label}" value="${esc(query)}" maxlength="4000"
        data-input="${input}" data-proto-id="${input}-input" data-list-search>
      ${query ? ui.iconBtn({ icon: "x", ariaLabel: "Clear search", act: clear, attrs }) : ""}
    </div>`,
    empty: query.trim() ? ui.button({ label: "Clear search", size: "sm", variant: "secondary", act: clear,
      attrs: { ...attrs, "data-screen-label": "Clear search (2)" } }) : "",
  };
}

const READ_OPS = ["Supplied text", "Selected notes", "Reminders", "Calendar"];
const STEP_OPS = [
  ...READ_OPS,
  "Check for text", "Compose text", "Draft with Alpha",
  "Save a note", "Notify me", "Read aloud",
];
const stepFields = new Map([
  ["Check for text", { label: "Text", limit: 1000 }],
  ["Draft with Alpha", { label: "Instructions", limit: 4000 }],
  ["Save a note", { label: "Note title", limit: 256 }],
  ["Notify me", { label: "Notification title", limit: 200 }],
]);
const rangeModes = ["Fixed dates", "From the run day"];

let folderVisit = 0;
function initialNotesState() {
  return {
    subview: "List", // "List" | "Trash" | "Previous" | "Recording"
    folder: "All",
    folders: ["Work", "Ideas", "Personal"],
    folderForm: null, // null | { mode: "add" | "rename", value }
    searchQuery: "",
    optionsOpen: false,
    selectMode: false,
    selectedIds: [],
    openNoteId: null,
    editorPanel: null,
    dictationCurrent: null,
    newItemText: "",
    unsavedDraft: null, // null | { title, body }
    transcriptReviewNoteId: null,
    voicePlaying: false,
    recorder: {
      status: "Recording", // "Recording" | "Paused" | "MicUnavailable"
      elapsedSec: 0,
      discardConfirm: false,
    },
    proposal: {
      id: "note-prop-1",
      noteId: "note-1",
      status: "Waiting", // "Waiting" | "Accepted" | "Declined"
      summary: "Append EVT2 thermal findings from Hardware Standup",
      removed: "Battery temp plateaued around 40C.",
      added: "Battery temp plateaued at 38.4C after firmware thermal table update.",
    },
    notes: [
      {
        id: "note-1",
        type: "text",
        title: "EVT2 Hardware Notes",
        body: "Camera ISP latency down to 18ms.\nBattery temp plateaued around 40C.\nNext: verify low-light auto-focus lock.",
        folder: "Work",
        pinned: true,
        updated: "Today · 9:15 AM",
        conflict: false,
      },
      {
        id: "note-2",
        type: "checklist",
        title: "Launch Readiness Checklist",
        items: [
          { id: "ci-1", text: "Verify offline local LLM fallback", done: true },
          { id: "ci-2", text: "Sign off calendar availability review", done: true },
          { id: "ci-3", text: "Run full QA on Digest schedules", done: false },
          { id: "ci-4", text: "Confirm Android 15 HOME role handoff", done: false },
        ],
        folder: "Work",
        pinned: true,
        updated: "Yesterday",
        conflict: false,
      },
      {
        id: "note-3",
        type: "voice",
        title: "Voice Memo · Product Walkthrough",
        durationSec: 84,
        transcriptState: "Ready", // "None" | "Review" | "Ready"
        transcript: "Make sure the morning digest card stays separate from the workflows card on Home, and keep one-tap Ask Alpha follow-ups.",
        folder: "Ideas",
        pinned: false,
        updated: "Dec 8 · 4:20 PM",
      },
      {
        id: "note-4",
        type: "link",
        title: "WebGPU On-Device Inference Notes",
        domain: "research.alpha.local",
        url: "research.alpha.local/webgpu-quant",
        excerpts: [
          "4-bit group quantization reduces peak resident memory by 61% with <0.4% perplexity delta.",
          "Pinned KV cache buffers cut first-token latency under 180ms.",
        ],
        folder: "Ideas",
        pinned: false,
        updated: "Dec 7",
      },
    ],
    trash: [
      {
        id: "tr-1",
        type: "text",
        title: "Sprint Scratchpad",
        body: "Replaced by Q4 checklist.",
        folder: "Work",
        deletedOn: "Deleted Dec 6",
        hasRecording: true,
        recordingNeedsReview: true,
      },
    ],
    previousNotes: [
      { id: "prev-1", title: "Alpha Architecture Notes", body: "Early architecture overview.", date: "Nov 22, 2026" },
      { id: "prev-2", title: "Tokyo Field Test Log", body: "GPS lock and offline maps validated in Shibuya.", date: "Nov 10, 2026" },
    ],
    openPrevId: null,
    loadError: false,
  };
}

function initialWorkflowsState() {
  return {
    screen: "List", // "List" | "Add" | "Builder" | "Detail" | "RunDetail" | "Digests" | "DigestResult" | "ClockHandoff"
    filterSheetOpen: false,
    filterDraft: null,
    searchQuery: "",
    nativeEditor: null,
    filterType: "All", // "All" | "Reminders" | "Prompts" | "Workflows" | "Schedules"
    filterStatus: "All", // "All" | "Active" | "Inactive" | "Removed"
    addMoreOpen: false,
    selectedId: null,
    selectedRunId: null,
    actionMenuOpen: false,
    renaming: false,
    renameInput: "",
    editingAutomation: false,
    confirmRunId: null,
    runDetailsExpanded: false,
    readingAloud: false,
    recapGranted: false,
    describeOpen: false,
    describeInput: "",
    describeDraftSteps: null,
    builder: null,
    builderPicker: null,
    keptDraft: null,
    clockDialog: { action: "Set alarm", time: "07:00", label: "Morning run", snoozeMin: "10", reviewing: false, receipt: "" },
    loadError: false,
    freshness: "UpToDate", // "UpToDate" | "NotCurrent" | "Stale" | "SomeUnavailable"
    items: [
      {
        id: "wf-1",
        version: 4,
        timing: { schedule: "Every day", time: "07:00" },
        kind: "Workflow", // "Workflow" | "Prompt" | "Reminder" | "Schedule"
        name: "Daily Morning Brief",
        description: "Collects calendar events, overdue reminders, and priority inbox threads at 7:00 AM.",
        schedule: "Every day · 7:00 AM",
        status: "Active", // "Active" | "Paused" | "Waiting for you" | "Removed"
        enabled: true,
        steps: [
          { op: "Calendar", detail: "From the run day (1 day)" },
          { op: "Reminders", detail: "Due & overdue today" },
          { op: "Draft with Alpha", detail: "Summarize schedule and top priorities" },
          { op: "Notify me", detail: "Deliver Morning Brief notification" },
        ],
        runs: [
          {
            id: "run-102",
            title: "Daily Morning Brief",
            status: "Waiting for approval",
            at: "Today · 7:02 AM",
            version: "v4",
            output: "Prepared summary of 4 meetings and 1 overdue reminder. Waiting to post summary to Notes.",
            logs: [
              { at: "7:00:01", text: "Run started" },
              { at: "7:00:03", text: "Step 1 finished · Calendar (4 events)" },
              { at: "7:00:04", text: "Step 2 finished · Reminders (1 overdue)" },
              { at: "7:01:40", text: "Step 3 finished · Draft with Alpha" },
              { at: "7:01:41", text: "Approval requested · Save in Notes" },
            ],
            approval: {
              status: "Pending", // "Pending" | "Approved" | "Denied"
              title: "Post morning brief to Slack #daily",
              summary: "Share today's 3-bullet status update in #daily.",
              meta: "Post message · #daily · alex@company.com",
            },
            deviceApproval: {
              status: "Pending", // "Pending" | "Approved" | "Denied"
              title: "Save in Notes",
              summary: "Save generated Morning Brief into Work folder.",
            },
          },
          {
            id: "run-101",
            title: "Daily Morning Brief",
            status: "Finished",
            at: "Yesterday · 7:01 AM",
            version: "v4",
            output: "3 meetings, zero overdue reminders. Hardware Standup moved to 10:00 AM.",
            logs: [
              { at: "7:00:00", text: "Run started" },
              { at: "7:01:12", text: "Run finished" },
            ],
            approval: null,
            deviceApproval: null,
          },
        ],
      },
      {
        id: "wf-2",
        kind: "Prompt",
        name: "Evening Inbox Triage",
        description: "Summarizes unread VIP emails and flags anything requiring a reply before tomorrow.",
        schedule: "Weekdays · 6:00 PM",
        status: "Active",
        enabled: true,
        instructions: "Review unread mail from engineering leads and draft short action items.",
        lastDispatch: "The agent ran it.",
        runs: [],
      },
      {
        id: "wf-3",
        version: 1,
        kind: "Workflow",
        name: "Receipt Note Archiver",
        description: "Extracts receipt totals from recent notes into a weekly expense log.",
        schedule: "Manual",
        status: "Paused",
        enabled: false,
        steps: [
          { op: "Selected notes", detail: "Work folder" },
          { op: "Compose text", detail: "Format weekly CSV rows" },
          { op: "Save a note", detail: "Weekly Expenses" },
        ],
        runs: [],
      },
      {
        id: "wf-4",
        kind: "Reminder",
        name: "Take blood pressure reading",
        description: "Agent reminder scheduled every morning.",
        schedule: "Every day · 8:30 AM",
        status: "Scheduled",
        enabled: true,
        instructions: "Remind owner and log result if replied.",
        lastDispatch: "",
        runs: [],
      },
      {
        id: "wf-5",
        kind: "Schedule",
        name: "Weekly Backup Check",
        description: "Checks encrypted device backup status every Sunday.",
        schedule: "Sundays · 9:00 PM",
        status: "Active",
        enabled: true,
        instructions: "Verify last backup timestamp.",
        lastDispatch: "",
        runs: [],
      },
    ],
    // Full Scheduled Digests (spec/app/digests/* & apps/app/src/workflows/Digests.tsx)
    digests: {
      backgroundChecks: true,
      notificationsEnabled: false,
      observedAt: "2026-12-11",
      selectedScheduleId: null,
      editor: null, // null | { template: "Morning" | "Evening", time: "07:00", sourceId: "src-1" }
      saveState: "Idle", // "Idle" | "Saving" | "Unconfirmed" | "NotSaved"
      missedRunState: "Idle", // "Idle" | "Running" | "Unconfirmed"
      selectedResultId: null,
      loadState: "Loaded", // "Loaded" | "Unavailable" | "Failed" | "Partial"
      schedules: [
        { id: "dig-1", template: "Morning", localTime: "7:30 AM", timeZone: "PST", sourceId: "src-1", sourceRevision: 1, status: "Active" },
        { id: "dig-2", template: "Evening", localTime: "6:30 PM", timeZone: "PST", sourceId: "src-2", sourceRevision: 1, status: "Paused" },
      ],
      sources: [
        { id: "src-1", revision: 1, label: "Calendar + Mail + Reminders", kind: "Phone & Agent", expiresAt: "2027-01-08", revoked: false },
        { id: "src-2", revision: 1, label: "Slack + Inbox", kind: "Connected accounts", expiresAt: "2027-01-15", revoked: false },
        { id: "src-3", revision: 1, label: "Archived Telegram Feed", kind: "Messaging", expiresAt: "", revoked: true },
      ],
      results: [
        {
          id: "dres-3", scheduleId: "dig-1",
          template: "Morning",
          outcome: "Missed",
          at: "Missed Today 7:30 AM",
          shortAt: "7:30 AM",
          summary: "The scheduled time was missed.",
          fullText: "The scheduled time was missed. No backlog was executed.",
        },
        {
          id: "dres-2", scheduleId: "dig-2",
          template: "Evening",
          outcome: "Finished",
          at: "Ran Yesterday 6:31 PM",
          shortAt: "Yesterday 6:31 PM",
          summary: "All PR checks green on prototype branch; zero urgent messages pending.",
          fullText: "Evening wrap-up.\n\nAll CI checks finished green. Two Slack threads mention tomorrow's EVT2 demo. No urgent emails left unanswered.",
        },
        {
          id: "dres-1", scheduleId: "dig-1",
          template: "Morning",
          outcome: "Finished",
          at: "Ran Yesterday 7:32 AM",
          shortAt: "Yesterday 7:32 AM",
          summary: "Four events today including Hardware Standup (10:00 AM) and Q1 Firmware Demo invitation (2:00 PM). One overdue reminder: Send EVT2 battery report.",
          fullText: "Good morning.\n\nSchedule: 4 meetings today. Design Review (10:15 AM) overlaps Hardware Standup (10:00 AM) — a reschedule proposal is waiting in Ask Alpha.\n\nReminders: 'Send EVT2 battery report' was due at 9:00 AM.\n\nInbox: 3 unread messages from Maya Lin and Release Bot.",
        },
      ],
    },
  };
}

/* ============================================================================
   Notes Rendering
   ============================================================================ */
function noteHasContent(note) {
  return note.title.trim() || note.body?.trim() || note.items?.some(it => it.text.trim()) || note.type === "voice";
}

function closeNote(nt) {
  if (P.nativeSuite) nt.notes = nt.notes.filter(note => note.id !== nt.openNoteId || noteHasContent(note));
  nt.openNoteId = null;
  closeNotePanel(nt);
  nt.voicePlaying = false;
}

function newTextNote(nt, title = "") {
  const id = `note-${Date.now()}`;
  const folder = nt.folder === "All" ? "Work" : nt.folder;
  nt.notes.unshift({ id, type: "text", title, body: "", folder, pinned: false, updated: "Just now", conflict: false });
  nt.openNoteId = id;
}

function closeNoteSearch(nt) {
  nt.searchOpen = false;
  nt.searchQuery = "";
}

const noteTints = {
  Default: "transparent",
  Sage: "rgba(91,154,105,0.16)",
  Sand: "rgba(194,161,90,0.16)",
  Mist: "rgba(97,148,191,0.16)",
  Terracotta: "rgba(181,92,73,0.16)",
};
let checklistSerial = 0;

function renderNoteDetail(nt, note, canDictate) {
  const editor = P.nativeSuite && !nt.editorPanel && !nt.transcriptReviewNoteId && !nt.loadError && !nt.voicePlaying;
  const title = editor || !P.nativeSuite ? ' data-native-title="Note editor"' : "";
  const folder = P.nativeSuite && nt.folders.includes(note.folder)
    ? ui.chip({ label: note.folder, icon: "files", act: "note-move-open", id: "note-editor-folder",
        attrs: { "aria-label": "Move to folder", ...ui.native(editor && "Move to folder") } })
    : `<span class="prod-pill">${esc(note.folder)}</span>`;
  const tint = note.tint || "Default";
  if (note.type === "voice") {
    return `<div class="view-layer" data-alpha-view="Notes" data-proto-id="view-note-voice"${title}>
      ${ui.header({
        title: note.title,
        detail: true,
        back: true,
        backAct: "note-close",
        backAttrs: ui.native(editor && "Back"),
        id: "note-voice-header",
        actions: ui.iconBtn({ icon: "more", ariaLabel: "Note options", act: "note-more-toggle", attrs: ui.native(editor && "More options"), id: "note-more-btn" }),
      })}
      <div class="screen-scroll">
        <div class="prod-stack">
          ${renderNoteMoreMenu(nt, note, canDictate)}
          <div class="note-voice-bar" data-proto-id="note-voice-player">
            <div class="prod-row-between">
              <div class="prod-row">
                ${ui.iconBtn({ icon: nt.voicePlaying ? "pause" : "play", variant: "primary", ariaLabel: nt.voicePlaying ? "Stop playback" : "Play recording", act: "note-voice-play", id: "note-voice-play-btn" })}
                <div>
                  <strong style="font-size:var(--text-sm)">Voice recording</strong>
                  <div class="prod-meta tabular">${esc(fmtTime(note.durationSec))} · ${esc(note.updated)}</div>
                </div>
              </div>
              ${folder}
            </div>
            ${ui.progress({ value: nt.voicePlaying ? 45 : 0, max: 100, label: "Playback progress", id: "note-voice-prog" })}
          </div>

          <div class="prod-wrap">
            ${ui.button({ label: note.transcriptState === "Ready" ? "Regenerate transcript" : "Generate transcript", size: "sm", variant: "secondary", icon: "audioLines", act: "note-gen-transcript", attrs: { "data-id": note.id }, id: "note-gen-tx-btn" })}
            ${note.transcript ? ui.button({ label: "Copy transcript", size: "sm", variant: "secondary", icon: "copy", act: "toast-msg", attrs: { "data-text": "Transcript copied" }, id: "note-copy-tx-btn" }) : ""}
            ${ui.button({ label: "Ask Alpha", size: "sm", variant: "secondary", icon: "sparkles", act: "note-ask-alpha", attrs: { "data-id": note.id }, id: "note-voice-ask-btn" })}
          </div>

          ${note.transcript ? ui.card({
            id: "note-voice-transcript",
            title: "Transcript",
            body: `<p style="margin:0;font-size:var(--text-prose);line-height:var(--leading-relaxed)">${esc(note.transcript)}</p>`,
          }) : ui.emptyState({ icon: "audioLines", title: "No transcript yet", detail: "Generate an on-device transcript to review and add.", id: "note-no-tx" })}
        </div>
      </div>
      ${nt.transcriptReviewNoteId === note.id ? ui.sheet({
        id: "note-tx-review-sheet",
        title: "Review transcript",
        description: "Check the generated transcript before adding it to this note.",
        closeAct: "note-tx-cancel",
        scrimAct: "note-tx-cancel",
        body: `<div class="prod-inline-panel"><p style="margin:0;font-size:var(--text-sm)">"Make sure the morning digest card stays separate from the workflows card on Home, and keep one-tap Ask Alpha follow-ups."</p></div>`,
        actions: [
          ui.button({ label: "Cancel", variant: "secondary", act: "note-tx-cancel", id: "note-tx-cancel" }),
          ui.button({ label: "Add to note", act: "note-tx-accept", attrs: { "data-id": note.id }, id: "note-tx-accept" }),
        ].join(""),
      }) : ""}
    </div>`;
  }

  if (note.type === "link") {
    return `<div class="view-layer" data-alpha-view="Notes" data-proto-id="view-note-link"${title}>
      ${ui.header({
        title: note.title,
        detail: true,
        back: true,
        backAct: "note-close",
        backAttrs: ui.native(editor && "Back"),
        id: "note-link-header",
        actions: ui.iconBtn({ icon: "more", ariaLabel: "Note options", act: "note-more-toggle", attrs: ui.native(editor && "More options"), id: "note-more-btn" }),
      })}
      <div class="screen-scroll">
        <div class="prod-stack">
          ${renderNoteMoreMenu(nt, note, canDictate)}
          ${ui.listGroup({
            id: "note-link-source",
            rows: [
              ui.listRow({
                id: "note-link-visit",
                title: esc(note.domain),
                detail: esc(note.url),
                leading: ui.icon("link", "ico-sm"),
                trailing: ui.button({ label: "Visit page", size: "sm", variant: "secondary", act: "note-visit-link", id: "note-visit-btn" }),
              }),
            ],
          })}
          ${ui.card({
            id: "note-link-excerpts",
            title: "Clipped excerpts",
            body: note.excerpts.map((ex) => `<p style="margin:0;font-size:var(--text-prose);line-height:var(--leading-relaxed);padding-left:0.75rem;border-left:2px solid var(--alpha)">${esc(ex)}</p>`).join(""),
          })}
          <div class="prod-row">
            ${ui.button({ label: "Remove source", size: "sm", variant: "secondary", act: "note-remove-source", attrs: { "data-id": note.id }, id: "note-rm-source" })}
            ${ui.button({ label: "Ask Alpha", size: "sm", variant: "secondary", icon: "sparkles", act: "note-ask-alpha", attrs: { "data-id": note.id }, id: "note-link-ask" })}
          </div>
        </div>
      </div>
    </div>`;
  }

  // Text or Checklist editor
  const prop = nt.proposal && nt.proposal.noteId === note.id && nt.proposal.status === "Waiting" ? nt.proposal : null;
  const editable = editor && !prop && !note.conflict;
  return `<div class="view-layer" data-alpha-view="Notes" data-proto-id="view-note-editor"${title}${P.nativeSuite && tint !== "Default" ? ` style="background:${noteTints[tint]}"` : ""}>
    ${ui.header({
      title: note.title || "Untitled note",
      detail: true,
      back: true,
      backAct: "note-close",
      backAttrs: ui.native(editor && "Back"),
      id: "note-ed-header",
      actions: [
        ui.iconBtn({ icon: "share", ariaLabel: "Share note", act: "note-share", attrs: { "data-id": note.id }, id: "note-ed-share" }),
        ui.iconBtn({ icon: "more", ariaLabel: "Note options", act: "note-more-toggle", attrs: ui.native(editor && "More options"), id: "note-more-btn" }),
      ].join(""),
    })}
    <div class="screen-scroll">
      <div class="prod-stack">
        ${renderNoteMoreMenu(nt, note, canDictate)}

        ${note.conflict ? ui.banner({
          id: "note-ed-conflict",
          variant: "warn",
          text: "Note changed on another device",
          action: `<div class="prod-row">
            ${ui.button({ label: "Keep mine", size: "sm", act: "note-resolve-conflict", attrs: { "data-id": note.id }, id: "note-keep-mine" })}
            ${ui.button({ label: "Use saved note", size: "sm", variant: "secondary", act: "note-resolve-conflict", attrs: { "data-id": note.id }, id: "note-use-saved" })}
          </div>`,
        }) : ""}

        ${prop ? `<div class="decision-card" data-proto-id="note-diff-proposal" data-screen-withheld>
          <div class="decision-body">
            <div class="prod-row-between">
              <span class="decision-title">Alpha proposed edit</span>
              ${ui.statusDot({ status: "warn", label: "Review diff" })}
            </div>
            <div class="decision-detail">${esc(prop.summary)}</div>
            <div class="note-diff-box" style="margin-top:0.375rem">
              <div class="note-diff-del">- ${esc(prop.removed)}</div>
              <div class="note-diff-add">+ ${esc(prop.added)}</div>
            </div>
          </div>
          <div class="decision-footer">
            <button type="button" class="decision-decline-btn" data-act="note-prop-decline" data-proto-id="note-prop-decline">Decline</button>
            ${ui.button({ label: "Accept", size: "sm", act: "note-prop-accept", id: "note-prop-accept" })}
          </div>
        </div>` : ""}

        <div class="prod-row-between">
          ${folder}
          <span class="prod-meta">Saved · ${esc(note.updated)}</span>
        </div>

        <input class="field" style="font-weight:var(--weight-semibold)" placeholder="Note title" value="${esc(note.title)}" data-input="note-title" data-id="${esc(note.id)}" data-proto-id="note-ed-title" data-screen-label="Title"${editable ? ' data-native-control="Title"' : ""} aria-label="Note title">

        ${note.type === "checklist" ? `<div class="prod-inline-panel" data-proto-id="note-checklist-box">
          ${note.items.map((it, index) => `<div class="note-check-item" data-proto-id="note-ci-${esc(it.id)}">
            <button type="button" class="note-checkbox${it.done ? " checked" : ""}" data-act="note-ci-toggle" data-note="${esc(note.id)}" data-item="${esc(it.id)}" aria-label="Toggle ${esc(it.text)}" data-proto-id="note-ci-chk-${esc(it.id)}"
              ${editable || !P.nativeSuite ? `${P.nativeSuite ? "data-native-control" : "data-screen-label"}="${it.done ? "Uncheck" : "Check"} item ${index + 1}"` : "data-screen-withheld"}>
              ${it.done ? ui.icon("check", "ico-xs") : ""}
            </button>
            ${P.nativeSuite
              ? `<textarea class="field${it.done ? " rem-row-done" : ""}" rows="1" data-input="note-ci-text" data-note="${esc(note.id)}" data-item="${esc(it.id)}" data-proto-id="note-ci-text-${esc(it.id)}" aria-label="Checklist item ${index + 1}"${editable ? ` data-native-control="Checklist item ${index + 1}"` : ""}>${esc(it.text)}</textarea>`
              : `<span style="flex:1;font-size:var(--text-sm)" class="${it.done ? "rem-row-done" : ""}">${esc(it.text)}</span>`}
            ${ui.iconBtn({ icon: "x", ariaLabel: `Remove ${it.text}`, act: "note-ci-rm", attrs: { "data-note": note.id, "data-item": it.id, "data-screen-withheld": true }, id: `note-ci-rm-${it.id}` })}
          </div>`).join("")}
          ${P.nativeSuite
            ? ui.button({ label: "List item", icon: "plus", size: "sm", variant: "secondary", act: "note-checklist-add",
                attrs: { "data-id": note.id, ...ui.native(editable && note.items.length && "List item") }, id: "note-ci-add" })
            : `<div class="prod-row" style="margin-top:0.25rem">
            <input class="field" placeholder="New item" value="${esc(nt.newItemText)}" data-input="note-new-item" data-enter="note-ci-add" data-note="${esc(note.id)}" data-proto-id="note-ci-input" aria-label="New checklist item">
            ${ui.button({ label: "Add", size: "sm", variant: "secondary", act: "note-ci-add", attrs: { "data-note": note.id }, id: "note-ci-add" })}
          </div>`}
        </div>` : `<textarea class="field" style="min-height:11rem" placeholder="Start writing…" data-input="note-body" data-id="${esc(note.id)}" data-proto-id="note-ed-body" data-screen-label="Note"${editable ? ' data-native-control="Note"' : ""} aria-label="Note body">${esc(note.body)}</textarea>`}

        <div class="prod-wrap">
          ${ui.button({
            label: P.nativeSuite ? "Add checklist" : note.type === "checklist" ? "Turn into text" : "Turn into checklist",
            size: "sm",
            variant: "secondary",
            act: P.nativeSuite ? "note-checklist-add" : "note-toggle-format",
            attrs: { "data-id": note.id, ...ui.native(editable && "Add checklist") },
            id: "note-format-btn",
          })}
          ${ui.button({ label: "Ask Alpha", size: "sm", variant: "secondary", icon: "sparkles", act: "note-ask-alpha", attrs: { "data-id": note.id }, id: "note-ed-ask" })}
          ${ui.button({ label: "Delete", size: "sm", variant: "destructive", icon: "trash", act: "note-delete", attrs: { "data-id": note.id }, id: "note-ed-delete" })}
        </div>
        ${P.nativeSuite ? `<div class="prod-wrap">${Object.keys(noteTints).map(name => ui.chip({
          label: name + " tint", active: name === tint, act: "note-tint",
          attrs: { "data-id": note.id, "data-tint": name, "data-native-visit": tint, ...ui.native(editable && name + " tint", name !== tint) },
        })).join("")}</div>` : ""}
      </div>
    </div>
  </div>`;
}

function noteDestinations(nt, note) {
  return nt.folders.filter(f => f !== note.folder).map(f => ui.listRow({
    title: esc(P.nativeSuite ? f : `Move to ${f}`),
    leading: ui.icon("files", "ico-sm"),
    act: "note-move-folder",
    attrs: { "data-id": note.id, "data-folder": f, "data-screen-withheld": true },
    id: `note-move-${f.toLowerCase()}`,
  })).join("");
}

// spec/app/voice/index.md, "Using the transcript fills the field dictation started in, and dictation never sends"
const sampleNoteWords = "Pick up the prints on Saturday morning.";

function closeNotePanel(nt) {
  nt.dictationCurrent = null;
  nt.editorPanel = null;
}

function noteDictationVisit(S, note) {
  const nt = S.nt;
  if (!P.nativeSuite || !note || note.id !== nt.openNoteId || note.type !== "text" || note.conflict ||
      (nt.proposal?.noteId === note.id && nt.proposal.status === "Waiting") ||
      nt.transcriptReviewNoteId || nt.loadError || nt.voicePlaying || S.account.records.agentState !== "Ready") return null;
  if (nt.editorPanel !== "options") return nt.dictationCurrent?.() ? nt.dictationCurrent : null;
  const owner = P.reviewOwner(S);
  const records = S.account.records;
  const body = note.body;
  return owner && (() => owner() && S.account.records === records && note.body === body &&
    nt.notes.find(n => n.id === nt.openNoteId) === note);
}

function renderNoteDictation(nt, note, canDictate) {
  if (!canDictate) return "";
  const step = {
    "dictate-ready": ["Start", "This phone transcribes your words. Review them before adding them to the end of this note."],
    "dictate-listening": ["Stop", "Listening…"],
    "dictate-review": ["Add to note", sampleNoteWords],
  }[nt.editorPanel];
  if (!step) return "";
  return ui.sheet({
    id: "note-dictation", title: nt.editorPanel === "dictate-review" ? "Review dictation" : "Dictate text",
    closeAct: "note-dictation-cancel", scrimAct: "note-dictation-cancel",
    body: `<div class="prod-inline-panel">${esc(step[1])}</div>`,
    actions: [
      ui.button({ label: "Cancel", variant: "secondary", act: "note-dictation-cancel", id: "note-dictation-cancel" }),
      ui.button({ label: step[0], act: "note-dictation-next", id: "note-dictation-next",
        attrs: { "data-id": note.id, "data-stage": nt.editorPanel } }),
    ].join(""),
  });
}

function renderNoteMoreMenu(nt, note, canDictate) {
  if (nt.editorPanel !== "options") return "";
  const pin = note.pinned ? "Unpin note" : "Pin note";
  const menu = P.nativeSuite && !nt.transcriptReviewNoteId && !nt.loadError && !nt.voicePlaying;
  return `<div class="prod-menu-box" data-proto-id="note-more-menu"${menu ? ' role="menu" data-native-title="Note options"' : ""}>
    ${menu ? ui.button({ label: "Close note options", act: "note-more-toggle", attrs: ui.native("Close note options"), variant: "ghost" }) : ""}
    ${ui.listRow({ title: P.nativeSuite ? pin : note.pinned ? "Unpin" : "Pin", leading: ui.icon("pin", "ico-sm"), act: "note-pin",
      attrs: { "data-id": note.id, ...ui.native(menu && !note.conflict && pin, true) }, id: "note-menu-pin" })}
    ${canDictate ? ui.listRow({ title: "Dictate text", leading: ui.icon("mic", "ico-sm"),
      act: "note-dictation-next", attrs: { "data-id": note.id, "data-stage": "options" }, id: "note-menu-dictate" }) : ""}
    ${ui.listRow({ title: "Share", leading: ui.icon("share", "ico-sm"), act: "note-share", attrs: { "data-id": note.id }, id: "note-menu-share" })}
    ${P.nativeSuite ? ui.listRow({ title: "Move to folder", leading: ui.icon("files", "ico-sm"),
      act: "note-move-open", attrs: ui.native(menu && "Move to folder"), id: "note-menu-move" }) : noteDestinations(nt, note)}
    ${ui.listRow({ title: "Delete", leading: ui.icon("trash", "ico-sm"), act: "note-delete", attrs: { "data-id": note.id }, id: "note-menu-delete" })}
  </div>`;
}

function renderNotesView(S) {
  const nt = S.nt;
  if (nt.openNoteId) {
    const note = nt.notes.find((n) => n.id === nt.openNoteId);
    const canDictate = !!noteDictationVisit(S, note);
    if (note) return renderNoteDetail(nt, note, canDictate) + renderNoteDictation(nt, note, canDictate) + (P.nativeSuite && nt.editorPanel === "move" ? ui.sheet({
      id: "note-move-sheet", title: "Move to folder", closeAct: "note-move-close", scrimAct: "note-move-close",
      closeAttrs: ui.native("Close move to folder"),
      body: `<div class="list-group" data-native-title="Move to folder">${noteDestinations(nt, note)}</div>`,
    }) : "");
  }

  if (nt.subview === "Recording") {
    const rec = nt.recorder;
    return `<div class="view-layer" data-alpha-view="Notes" data-proto-id="view-note-recording">
      ${ui.header({
        title: "Voice note",
        detail: true,
        back: true,
        backAct: "note-rec-ask-discard",
        id: "note-rec-header",
        actions: ui.button({ label: "Discard", size: "sm", variant: "ghost", act: "note-rec-ask-discard", id: "note-rec-discard-btn" }),
      })}
      <div class="screen-scroll">
        <div class="prod-stack">
          ${rec.discardConfirm ? ui.banner({
            id: "note-rec-discard-bar",
            variant: "warn",
            text: "Discard this voice recording?",
            action: `<div class="prod-row">
              ${ui.button({ label: "Keep", size: "sm", variant: "secondary", act: "note-rec-keep", id: "note-rec-keep" })}
              ${ui.button({ label: "Discard", size: "sm", variant: "destructive", act: "note-rec-discard", id: "note-rec-confirm-discard" })}
            </div>`,
          }) : ""}

          ${rec.status === "MicUnavailable" ? ui.emptyState({
            id: "note-mic-unavail",
            icon: "micOff",
            title: "Mic unavailable",
            detail: "Allow Microphone permission to record voice notes.",
            action: ui.button({ label: "Check again", size: "sm", act: "note-rec-resume", id: "note-mic-retry" }),
          }) : `<div class="note-voice-bar" style="align-items:center;padding:1.75rem 1rem" data-proto-id="note-rec-panel">
            <span class="prod-pill${rec.status === "Recording" ? " danger" : ""}">${rec.status === "Recording" ? "Recording…" : "Paused"}</span>
            <div class="clk-hero-time">${esc(fmtTime(rec.elapsedSec))}</div>
            <div class="note-wave" aria-hidden="true">
              ${[0, 120, 240, 80, 310, 160, 40, 280, 100].map((d) => `<span class="note-wave-bar${rec.status !== "Recording" ? " paused" : ""}" style="animation-delay:${d}ms"></span>`).join("")}
            </div>
            <div class="prod-row" style="width:100%">
              ${rec.status === "Recording"
                ? ui.button({ label: "Pause", variant: "secondary", icon: "pause", act: "note-rec-pause", id: "note-rec-pause", full: true })
                : ui.button({ label: "Resume", variant: "secondary", icon: "play", act: "note-rec-resume", id: "note-rec-resume", full: true })}
              ${ui.button({ label: "Save recording", variant: "primary", icon: "check", act: "note-rec-save", id: "note-rec-save", full: true })}
            </div>
          </div>`}
        </div>
      </div>
    </div>`;
  }

  if (nt.subview === "Trash") {
    const recReview = nt.trash.find((t) => t.recordingNeedsReview);
    return `<div class="view-layer" data-alpha-view="Notes" data-proto-id="view-notes-trash"${P.nativeSuite ? ' data-native-title="Recently deleted"' : ""}>
      ${ui.header({
        title: "Recently deleted",
        detail: true,
        back: true,
        backAct: "note-sub-list",
        backLabel: P.nativeSuite ? "Close recently deleted" : "Back",
        backAttrs: ui.native("Close recently deleted"),
        id: "note-trash-header",
        actions: nt.trash.length ? ui.button({ label: "Empty", size: "sm", variant: "destructive", act: "note-trash-empty", id: "note-trash-empty" }) : "",
      })}
      <div class="screen-scroll">
        <div class="prod-stack">
          ${recReview ? ui.banner({
            id: "note-trash-rec-review",
            variant: "warn",
            text: "Recording deletion needs review",
            action: `<div class="prod-row">
              ${ui.button({ label: "Keep recording", size: "sm", variant: "secondary", act: "note-trash-rec-decide", attrs: { "data-id": recReview.id, "data-op": "keep" }, id: "note-rec-keep-tr" })}
              ${ui.button({ label: "Delete recording", size: "sm", variant: "destructive", act: "note-trash-rec-decide", attrs: { "data-id": recReview.id, "data-op": "delete" }, id: "note-rec-del-tr" })}
            </div>`,
          }) : ""}
          ${nt.trash.length === 0 ? ui.emptyState({ icon: "trash", title: "No recently deleted notes", detail: "Deleted notes appear here before permanent removal.", id: "note-trash-empty-state" }) : ui.listGroup({
            id: "note-trash-list",
            rows: nt.trash.map((t) => ui.listRow({
              id: `note-tr-${t.id}`,
              title: esc(t.title),
              detail: `${t.deletedOn} · ${t.folder}`,
              trailing: `<div class="prod-row">
                ${ui.button({ label: "Recover", size: "sm", variant: "secondary", act: "note-trash-recover", attrs: { "data-id": t.id }, id: `note-tr-rec-${t.id}` })}
                ${ui.iconBtn({ icon: "trash", ariaLabel: "Delete permanently", act: "note-trash-purge", attrs: { "data-id": t.id }, id: `note-tr-del-${t.id}` })}
              </div>`,
            })),
          })}
        </div>
      </div>
    </div>`;
  }

  if (nt.subview === "Previous") {
    const prev = nt.openPrevId ? nt.previousNotes.find((p) => p.id === nt.openPrevId) : null;
    return `<div class="view-layer" data-alpha-view="Notes" data-proto-id="view-notes-previous">
      ${ui.header({ title: prev ? prev.title : "Previous notes", detail: true, back: true, backAct: prev ? "note-prev-back" : "note-sub-list", id: "note-prev-header" })}
      <div class="screen-scroll">
        <div class="prod-stack">
          ${prev ? ui.card({ id: "note-prev-detail", title: prev.date, body: `<p style="margin:0;font-size:var(--text-prose)">${esc(prev.body)}</p>` }) : ui.listGroup({
            id: "note-prev-list",
            heading: "Read-only archive",
            rows: nt.previousNotes.map((p) => ui.listRow({
              id: `note-prev-${p.id}`,
              title: esc(p.title),
              detail: p.date,
              trailing: ui.icon("chevronRight", "ico-sm"),
              act: "note-prev-open",
              attrs: { "data-id": p.id },
            })),
          })}
        </div>
      </div>
    </div>`;
  }

  // Main Notes List
  const q = nt.searchQuery.trim().toLowerCase();
  const filtered = nt.notes.filter((n) => {
    if (nt.folder !== "All" && n.folder !== nt.folder) return false;
    if (!q) return true;
    const text = `${n.title} ${n.body || ""} ${n.transcript || ""} ${(n.items || []).map((i) => i.text).join(" ")}`.toLowerCase();
    return text.includes(q);
  });
  const pinned = filtered.filter((n) => n.pinned);
  const others = filtered.filter((n) => !n.pinned);

  const ready = P.nativeSuite && S.scenario !== "loading" && !nt.loadError && !nt.unsavedDraft && !nt.openNoteId;
  const list = ready && !nt.optionsOpen && !nt.folderForm && !nt.selectMode;
  const selection = ready && nt.selectMode && !nt.selectedIds.length;
  const menu = ready && nt.optionsOpen && !nt.folderForm && !nt.selectMode;
  const folder = ready && nt.folderForm && !nt.optionsOpen && !nt.selectMode;
  const search = list && nt.searchOpen;
  const ordinary = !P.nativeSuite && P.reviewOwner(S) && !nt.loadError && !nt.unsavedDraft && !nt.optionsOpen && !nt.folderForm && !nt.selectMode;
  const toolbar = !P.nativeSuite && !nt.loadError ? listSearch({
    label: "Search notes", input: "note-search", clear: "note-search-clear", query: nt.searchQuery, offered: ordinary,
  }) : null;
  const filteredFolder = P.nativeSuite && nt.folder !== "All";
  const folders = P.nativeSuite ? nt.folders : ["All", ...nt.folders];
  const layout = nt.grid ? "List view" : "Grid view";
  let position = 0;
  const noteRow = (n) => {
    position++;
    const selected = nt.selectedIds.includes(n.id);
    const open = noteHasContent(n) && (list || ordinary && n.type !== "link") && `Open note in position ${position}`;
    const typeIco = n.type === "voice" ? "mic" : n.type === "checklist" ? "reminders" : n.type === "link" ? "link" : "fileText";
    const sub = n.type === "checklist"
      ? `${n.items.filter((i) => i.done).length}/${n.items.length} checked · ${n.updated}`
      : n.type === "voice"
        ? `Voice · ${fmtTime(n.durationSec)} · ${n.updated}`
        : n.type === "link"
          ? `${n.domain} · ${n.updated}`
          : `${n.body.split("\n")[0] || "Empty note"} · ${n.updated}`;
    return ui.listRow({
      id: `note-row-${n.id}`,
      title: esc(n.title || "Untitled note"),
      detail: esc(sub),
      leading: nt.selectMode
        ? `<span class="note-checkbox${selected ? " checked" : ""}">${selected ? ui.icon("check", "ico-xs") : ""}</span>`
        : `<span class="list-row-icon">${ui.icon(typeIco, "ico-sm")}</span>`,
      trailing: `<span class="prod-pill">${esc(n.folder)}</span>`,
      act: nt.selectMode ? "note-sel-toggle" : "note-open",
      attrs: { "data-id": n.id, ...ui.native(open), "data-screen-label": open, "data-screen-withheld": !open },
      selected,
    });
  };

  const group = (notes, heading, id) => {
    const rows = notes.map(noteRow);
    if (!P.nativeSuite || !nt.grid) return ui.listGroup({ id, heading, rows });
    return `<section class="list-section" data-proto-id="${id}">
      ${heading ? `<h2 class="list-heading">${heading}</h2>` : ""}
      <div class="list-group" style="display:grid;grid-template-columns:repeat(2,minmax(0,1fr))">${rows.join("")}</div>
    </section>`;
  };

  const unavailable = !P.nativeSuite && nt.loadError;
  const unknownOwner = unavailable && !S.retryOwner?.();
  const title = unavailable ? "Notes unavailable" : selection ? "Select notes" : list ? "Notes" : "";
  return `<div class="view-layer" data-alpha-view="Notes" data-proto-id="view-notes"${title ? ` data-native-title="${title}"` : ""}${unknownOwner ? " data-screen-withheld" : ""}>
    ${ui.header({
      title: nt.selectMode ? `${nt.selectedIds.length} selected` : "Notes",
      view: "Notes",
      id: "note-header",
      actions: nt.selectMode
        ? [
          ui.iconBtn({ icon: "trash", ariaLabel: "Delete selected notes", act: "note-sel-delete", disabled: nt.selectedIds.length === 0, id: "note-sel-del-btn" }),
          ui.button({ label: "Done", size: "sm", variant: "secondary", act: "note-sel-exit", attrs: ui.native(selection && "Done"), id: "note-sel-done" }),
        ].join("")
        : search ? ui.iconBtn({ icon: "x", ariaLabel: "Close search", act: "note-search-close", attrs: ui.native("Close search") })
        : [
          list && nt.notes.length ? ui.iconBtn({ icon: "search", ariaLabel: "Search notes", act: "note-search-open", attrs: ui.native("Search notes") }) : "",
          ui.iconBtn({ icon: "mic", ariaLabel: "Record voice note", act: "note-rec-start", id: "note-rec-btn" }),
          ui.iconBtn({ icon: "plus", ariaLabel: "New note", act: "note-new", id: "note-new-btn", attrs: { ...screenStep, ...ui.native(list && "New note") } }),
          ui.iconBtn({ icon: "more", ariaLabel: "Notes options", act: "note-options-toggle", attrs: ui.native(list && "Notes options"), id: "note-opt-btn" }),
        ].join(""),
    })}

    ${toolbar?.field ?? (search ? `<div class="search-wrap" data-proto-id="note-search-wrap">
      <span class="search-ico">${ui.icon("search", "ico-sm")}</span>
      <input class="search-input" placeholder="Search notes" value="${esc(nt.searchQuery)}" data-input="note-search" data-proto-id="note-search-input" aria-label="Search notes" data-native-control="Search your notes">
      ${nt.searchQuery ? ui.iconBtn({ icon: "x", ariaLabel: "Clear search", act: "note-search-clear", attrs: ui.native("Clear search") }) : ""}
    </div>` : "")}

    ${unavailable || P.nativeSuite && nt.selectMode ? "" : `<nav class="chip-row" aria-label="Note folders" data-proto-id="note-folders-nav">
      ${filteredFolder ? ui.chip({
        label: nt.folder, active: true, icon: "x", act: "note-set-folder", id: "note-folder-clear",
        attrs: { "data-folder": "All", "aria-label": "Clear folder filter", ...ui.native(list && "Clear folder filter") },
      }) : folders.map((f, index) => ui.chip({
        label: f,
        active: nt.folder === f,
        act: "note-set-folder",
        attrs: { "data-folder": f, ...ui.native(list && `Open folder in position ${index + 1}`),
          "data-screen-label": !P.nativeSuite && index > 0 && `Open folder in position ${index}` },
        id: `note-fld-${f.toLowerCase().replace(/\s+/g, "-")}`,
      })).join("")}
      ${P.nativeSuite ? "" : ui.chip({ label: `Trash (${nt.trash.length})`, icon: "trash", act: "note-sub-trash", id: "note-fld-trash" })}
    </nav>`}

    <div class="screen-scroll" data-proto-id="note-scroll">
      <div class="prod-stack">
        ${nt.optionsOpen ? `<div class="prod-menu-box" data-proto-id="note-options-menu"${menu ? ' role="menu" data-native-title="Notes options"' : ""}>
          ${menu && filtered.length ? ui.listRow({ title: layout, leading: ui.icon(nt.grid ? "list" : "grid", "ico-sm"), act: "note-layout-toggle", attrs: ui.native(layout) }) : ""}
          ${ui.listRow({ title: "Select", leading: ui.icon("checkCircle", "ico-sm"), act: "note-sel-enter", attrs: ui.native(menu && filtered.length && "Select"), id: "note-opt-select" })}
          ${ui.listRow({ title: "New folder", leading: ui.icon("folderPlus", "ico-sm"), act: "note-folder-add-open", attrs: ui.native(menu && nt.folders.length < 100 && "New folder"), id: "note-opt-new-fld" })}
          ${ui.listRow({ title: "Recently deleted", leading: ui.icon("trash", "ico-sm"), trailing: String(nt.trash.length), act: "note-sub-trash", id: "note-opt-trash", attrs: ui.native(menu && "Recently deleted") })}
          ${ui.listRow({ title: "Previous notes", leading: ui.icon("history", "ico-sm"), act: "note-sub-prev", id: "note-opt-prev" })}
        </div>` : ""}

        ${nt.folderForm ? `<div class="prod-inline-panel" data-proto-id="note-folder-form"${folder ? ' role="dialog" data-native-title="New folder"' : ""}>
          <input class="field" placeholder="Folder name" value="${esc(nt.folderForm.value)}" data-input="note-folder-name" data-enter="note-folder-save" data-proto-id="note-fld-input"${folder ? ` maxlength="48" data-native-control="Folder name" data-native-review="true" data-native-visit="${nt.folderForm.visit}"` : ""} aria-label="Folder name">
          <div class="prod-row">
            ${ui.button({ label: "Cancel", size: "sm", variant: "secondary", act: "note-folder-cancel", attrs: folder ? { ...ui.native("Cancel", true), "data-native-visit": nt.folderForm.visit } : {}, id: "note-fld-cancel" })}
            ${ui.button({ label: "Save", size: "sm", act: "note-folder-save", disabled: !nt.folderForm.value.trim(), id: "note-fld-save" })}
          </div>
        </div>` : ""}

        ${nt.loadError ? ui.banner({
          id: "note-load-err",
          variant: "destructive",
          text: "Notes unavailable",
          action: ui.button({ label: P.nativeSuite ? "Retry" : "Reconnect", size: "sm", variant: "secondary", act: "note-retry", id: "note-retry-btn",
            attrs: !P.nativeSuite && !unknownOwner && !nt.unsavedDraft && !nt.optionsOpen && !nt.folderForm && !nt.selectMode
              ? screenStep : { "data-screen-withheld": true } }),
        }) : ""}

        ${nt.unsavedDraft ? ui.banner({
          id: "note-unsaved-banner",
          variant: "info",
          text: `Unsaved "${esc(nt.unsavedDraft.title || "draft")}"`,
          action: `<div class="prod-row">
            ${ui.button({ label: "Reopen", size: "sm", act: "note-draft-reopen", id: "note-draft-reopen" })}
            ${ui.button({ label: "Discard", size: "sm", variant: "ghost", act: "note-draft-discard", id: "note-draft-discard" })}
          </div>`,
        }) : ""}

        ${S.scenario === "loading" ? ui.loadingSkeleton({ rows: 4, id: "note-loading" }) : ""}

        ${S.scenario !== "loading" && !nt.loadError && filtered.length === 0 ? ui.emptyState({
          id: "note-empty",
          icon: "notes",
          title: q ? "No matching notes" : filteredFolder ? "No notes in this folder" : "No notes yet",
          detail: filteredFolder || toolbar?.empty ? "" : "Write a text note, checklist, or voice recording.",
          action: toolbar?.empty || (filteredFolder && !q ? ui.button({
            label: "Show all notes", size: "sm", variant: "secondary", act: "note-set-folder", id: "note-show-all",
            attrs: { "data-folder": "All", ...ui.native(list && "Show all notes") },
          }) : `<div class="prod-row">
            ${ui.button({ label: "New note", size: "sm", icon: "plus", act: "note-new", id: "note-empty-new", attrs: screenStep })}
            ${ui.button({ label: "Record voice", size: "sm", variant: "secondary", icon: "mic", act: "note-rec-start", id: "note-empty-rec" })}
          </div>`),
        }) : ""}

        ${S.scenario !== "loading" && !nt.loadError && pinned.length > 0 ? group(pinned, "Pinned", "note-pinned-grp") : ""}
        ${S.scenario !== "loading" && !nt.loadError && others.length > 0 ? group(others, pinned.length ? "Others" : "", "note-others-grp") : ""}
      </div>
    </div>
  </div>`;
}

/* ============================================================================
   Workflows & Scheduled Digests Rendering
   ============================================================================ */
function kindIcon(kind) {
  if (kind === "Reminder") return "bell";
  if (kind === "Prompt") return "sparkles";
  if (kind === "Schedule") return "calendar";
  return "workflows";
}

function statusDotKind(status) {
  if (status === "Active" || status === "Finished" || status === "Approved") return "ok";
  if (status === "Waiting for you" || status === "Waiting for approval" || status === "Paused" || status === "Pending" || status === "Expired") return "warn";
  if (status === "Failed" || status === "Revoked" || status === "Denied") return "error";
  if (status === "Running") return "busy";
  return "idle";
}

function digestSource(dg, schedule) {
  return dg.sources.find((source) => source.id === schedule.sourceId && source.revision === schedule.sourceRevision);
}

// spec/app/digests/schedules.md, "Run now is offered for the newest missed morning occurrence of an active schedule whose source is current, while no newer result was kept"
function missedDigest(S, schedule) {
  const dg = S.wf.digests;
  if (S.confirmDialog || S.wf.screen !== "Digests" || !dg.schedules.includes(schedule)) return;
  if (dg.loadState !== "Loaded" || dg.editor || dg.saveState !== "Idle" || dg.missedRunState !== "Idle" || schedule.id !== dg.selectedScheduleId) return;
  if (schedule.template !== "Morning" || schedule.status !== "Active") return;
  const source = digestSource(dg, schedule);
  if (!source || source.revoked || source.expiresAt <= dg.observedAt) return;
  const latest = dg.results.find((result) => result.scheduleId === schedule.id);
  if (latest?.outcome === "Missed" && latest.id !== schedule.done) return latest;
}

function renderDigestsScreen(S) {
  const wf = S.wf;
  const dg = wf.digests;
  const selSched = dg.schedules.find((s) => s.id === dg.selectedScheduleId);

  if (wf.screen === "DigestResult" && dg.selectedResultId) {
    const res = dg.results.find((r) => r.id === dg.selectedResultId);
    if (res) {
      return `<div class="view-layer" data-alpha-view="Workflows" data-proto-id="view-digest-result">
        ${ui.header({ title: `${res.template} digest`, detail: true, back: true, backAct: "wf-dig-back", id: "wf-dres-header" })}
        <div class="screen-scroll">
          <div class="prod-stack">
            <div class="prod-row-between">
              ${ui.statusDot({ status: statusDotKind(res.outcome), label: res.outcome })}
              <span class="prod-meta">${esc(res.at)}</span>
            </div>
            <div class="wf-digest-summary" data-proto-id="wf-dres-body">${esc(res.fullText)}</div>
            ${ui.button({ label: "Ask Alpha", icon: "sparkles", act: "wf-dig-ask-alpha", attrs: { "data-id": res.id }, id: "wf-dres-ask", full: true })}
          </div>
        </div>
      </div>`;
    }
  }

  return `<div class="view-layer" data-alpha-view="Workflows" data-proto-id="view-wf-digests">
    ${ui.header({
      title: "Scheduled digests",
      detail: true,
      back: true,
      backAct: "wf-back-list",
      id: "wf-dig-header",
      actions: ui.iconBtn({ icon: "plus", ariaLabel: "Schedule digest", act: "wf-dig-new", id: "wf-dig-add-btn" }),
    })}
    <div class="screen-scroll" data-proto-id="wf-dig-scroll">
      <div class="prod-stack">
        ${dg.loadState === "Failed" ? ui.banner({
          id: "wf-dig-load-err",
          variant: "destructive",
          text: "Couldn't load digests",
          action: ui.button({ label: "Retry", size: "sm", variant: "secondary", act: "wf-dig-retry", id: "wf-dig-retry" }),
        }) : ""}
        ${dg.loadState === "Partial" ? ui.alert({ variant: "warn", text: "Partially loaded — some digest sources did not respond.", id: "wf-dig-partial" }) : ""}
        ${dg.loadState === "Unavailable" ? ui.alert({ variant: "info", text: "Digests unavailable while signed out.", id: "wf-dig-unavail" }) : ""}

        <div class="prod-inline-panel" data-proto-id="wf-dig-delivery">
          <div class="prod-row-between">
            <div>
              <div style="font-weight:var(--weight-medium)">${dg.backgroundChecks ? "Background checks" : "Live checks"}</div>
              <div class="prod-meta">${dg.backgroundChecks ? "Delivers digests automatically on schedule." : "Checks only while Alpha is open."}</div>
            </div>
            ${ui.switchEl({ checked: dg.backgroundChecks, ariaLabel: "Toggle background checks", act: "wf-dig-bg-toggle", id: "wf-dig-bg-sw" })}
          </div>
          ${!dg.notificationsEnabled ? ui.button({ label: "Enable digest notifications", size: "sm", variant: "secondary", icon: "bell", act: "wf-dig-enable-notif", id: "wf-dig-notif-btn" }) : `<div class="prod-meta prod-ok">Digest notifications enabled</div>`}
        </div>

        ${dg.saveState === "Unconfirmed" ? ui.banner({
          id: "wf-dig-unconfirmed",
          variant: "warn",
          text: "Change unconfirmed — Alpha did not receive a final receipt.",
          action: `<div class="prod-row">
            ${ui.button({ label: "Check change", size: "sm", act: "wf-dig-check-save", id: "wf-dig-check-save" })}
            ${ui.button({ label: "Discard", size: "sm", variant: "ghost", act: "wf-dig-discard-save", id: "wf-dig-discard-save" })}
          </div>`,
        }) : ""}

        ${dg.editor ? `<div class="card" data-proto-id="wf-dig-editor">
          <h3 class="card-title">Schedule digest</h3>
          <div class="prod-row">
            ${["Morning", "Evening"].map((tpl) => ui.chip({
              label: tpl,
              active: dg.editor.template === tpl,
              act: "wf-dig-ed-set",
              attrs: { "data-field": "template", "data-val": tpl },
              id: `wf-dig-tpl-${tpl.toLowerCase()}`,
            })).join("")}
          </div>
          <div class="prod-field-group">
            <label class="prod-field-label" for="wf-dig-time">Time in PST</label>
            <input id="wf-dig-time" type="time" class="field" value="${esc(dg.editor.time)}" data-change="wf-dig-ed" data-field="time" data-proto-id="wf-dig-time-input">
          </div>
          <div class="prod-field-group">
            <label class="prod-field-label" for="wf-dig-src">Source</label>
            <select id="wf-dig-src" class="field" data-change="wf-dig-ed" data-field="sourceId" data-proto-id="wf-dig-src-select">
              ${dg.sources.filter((s) => !s.revoked).map((s) => `<option value="${esc(s.id)}"${dg.editor.sourceId === s.id ? " selected" : ""}>${esc(s.label)}</option>`).join("")}
            </select>
          </div>
          <div class="prod-row">
            ${ui.button({ label: "Cancel", size: "sm", variant: "secondary", act: "wf-dig-ed-cancel", id: "wf-dig-ed-cancel", full: true })}
            ${ui.button({ label: "Review", size: "sm", act: "wf-dig-ed-review", id: "wf-dig-ed-review", full: true })}
          </div>
        </div>` : ""}

        ${ui.listGroup({
          id: "wf-dig-schedules",
          heading: "Digest schedules",
          rows: dg.schedules.length === 0
            ? [ui.listRow({ title: "No digest schedules", detail: "Tap + to schedule a Morning or Evening brief.", id: "wf-dig-sched-empty" })]
            : dg.schedules.map((s) => ui.listRow({
              id: `wf-dig-sch-${s.id}`,
              title: `${esc(s.template)} digest`,
              detail: `${s.localTime} · ${s.timeZone} · ${digestSource(dg, s)?.label || "Source unavailable"}`,
              leading: ui.icon(s.template === "Morning" ? "sun" : "moon", "ico-sm"),
              trailing: ui.statusDot({ status: statusDotKind(s.status), label: s.status }),
              selected: selSched && selSched.id === s.id,
              act: "wf-dig-select",
              attrs: { "data-id": s.id },
            })),
        })}

        ${selSched ? `<div class="prod-wrap" data-proto-id="wf-dig-sched-actions">
          ${selSched.status === "Active"
            ? ui.button({ label: "Pause", size: "sm", variant: "secondary", act: "wf-dig-sched-op", attrs: { "data-id": selSched.id, "data-op": "Pause" }, id: "wf-dig-pause-btn" })
            : ui.button({ label: "Resume", size: "sm", act: "wf-dig-sched-op", attrs: { "data-id": selSched.id, "data-op": "Resume" }, id: "wf-dig-resume-btn" })}
          ${missedDigest(S, selSched) ? ui.button({ label: "Run missed digest", size: "sm", act: "wf-dig-review-run-now", attrs: { "data-id": selSched.id }, id: "wf-dig-missed-btn" }) : ""}
          ${ui.button({ label: "Remove", size: "sm", variant: "destructive", act: "wf-dig-sched-op", attrs: { "data-id": selSched.id, "data-op": "Remove" }, id: "wf-dig-remove-btn" })}
        </div>` : ""}

        ${ui.listGroup({
          id: "wf-dig-sources",
          heading: "Digest sources",
          rows: dg.sources.map((src) => ui.listRow({
            id: `wf-dig-src-${src.id}`,
            title: esc(src.label),
            detail: `${src.kind}${src.expiresAt ? ` · Expires ${src.expiresAt}` : ""}`,
            trailing: src.revoked ? ui.statusDot({ status: "error", label: "Revoked" }) : ui.statusDot({ status: "ok", label: "Active" }),
          })),
        })}

        ${ui.listGroup({
          id: "wf-dig-results",
          heading: "Digest results",
          rows: dg.results.length === 0
            ? [ui.listRow({ title: "No digests yet", detail: "Delivered briefs will appear here.", id: "wf-dig-res-empty" })]
            : dg.results.map((r) => ui.listRow({
              id: `wf-dig-res-${r.id}`,
              title: `${esc(r.template)} brief`,
              detail: `${r.at} · ${r.summary}`,
              leading: ui.icon("fileText", "ico-sm"),
              trailing: ui.icon("chevronRight", "ico-sm"),
              act: "wf-dig-open-result",
              attrs: { "data-id": r.id },
            })),
        })}
      </div>
    </div>
  </div>`;
}

const builderPresets = ["Manual", "Every day", "Weekdays", "Weekends", "Custom"];
const builderDays = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];

function builderProblem(S, target) {
  const wf = S.wf;
  if (["signed-out", "offline", "loading"].includes(S.scenario) || wf.freshness !== "UpToDate" || wf.loadError) return "Options unavailable";
  if (!target) return "";
  const item = wf.items.find((row) => row.id === target.id);
  if (!item?.steps?.length || item.kind !== "Workflow" || item.status === "Removed" || wf.selectedId !== item.id) return "Options unavailable";
  if (item.version !== target.version) return "This workflow changed. Your draft is still on this phone.";
  return activeWorkflowRun(item) ? "Finish or stop the current run first." : "";
}

function canEditSteps(S, item) {
  const wf = S.wf;
  return item && wf.screen === "Detail" && !wf.renaming && !wf.actionMenuOpen && !wf.confirmRunId &&
    !wf.editingAutomation && !builderProblem(S, item);
}

function openBuilder(wf, item) {
  const kept = wf.keptDraft;
  if (kept && kept.target?.id !== item?.id) {
    wf.builder = { blocked: true, target: item && { id: item.id } };
  } else {
    wf.builder = kept ? { ...kept, revision: ++workflowRevision } : {
      revision: ++workflowRevision,
      target: item && { id: item.id, version: item.version },
      name: item?.name || "", steps: item?.steps.slice() || [], newOp: "Supplied text", newText: "",
      schedule: "Manual", time: "08:00", days: [], ...item?.timing,
    };
  }
  wf.screen = "Builder";
}

function leaveBuilder(wf) {
  wf.screen = wf.builder?.target ? "Detail" : "Add";
  wf.builder = null;
  wf.builderPicker = null;
  wf.describeOpen = false;
  wf.describeDraftSteps = null;
}

function updateBuilder(S, changes) {
  const wf = S.wf;
  const b = wf.builder;
  if (wf.screen !== "Builder" || !b || b.blocked || builderProblem(S, b.target)) return;
  wf.builder = { ...b, ...changes, discarding: false, revision: ++workflowRevision };
  if (changes.steps && !READ_OPS.includes(b.newOp) && !changes.steps.includes(b.input ?? b.steps.at(-1))) {
    delete wf.builder.input;
    wf.builder.newText = "";
    if (!changes.steps.length) wf.builder.newOp = "Supplied text";
  }
  wf.keptDraft = wf.builder;
}

function builderInput(S, el) {
  const field = el.dataset.field;
  const b = S.wf.builder;
  if (!b || (el.dataset.nativeVisit && el.dataset.nativeVisit !== String(b.revision))) return;
  if (b.range && ["calendar", "from", "until", "count"].includes(field)) {
    if (field !== "calendar" && !el.validity.valid) return;
    if (field === "count" && el.value !== "" && !/^[1-7]$/.test(el.value)) return;
    if ((field === "from" || field === "until") && el.value && !P.acceptWorkflowFill(workflowDateLabel, el.value)) return;
    updateBuilder(S, { range: { ...b.range, [field]: el.value } });
  } else if (["name", "newText", "time"].includes(field) && b[field] !== el.value) {
    const spec = stepFields.get(b.newOp);
    if (field === "newText" && spec && el.value.length > spec.limit) return;
    updateBuilder(S, { [field]: el.value });
  }
}

function builderChoices(b) {
  const options = b.steps.length ? STEP_OPS : READ_OPS;
  const editable = ["Supplied text", "Calendar", "Compose text"];
  const active = b.range && (b.range.calendar || b.range.from || b.range.until || b.range.mode !== rangeModes[0] || b.range.count !== "1");
  const allowed = !active && !b.newText && editable.includes(b.newOp) ? editable : [];
  const fields = [{ id: "wf-bld-op", title: "Step", value: b.newOp, options, allowed }];
  if (b.range) {
    fields.push({ id: "wf-bld-range", title: "Date range", value: b.range.mode, options: rangeModes, allowed: rangeModes });
  } else if (!READ_OPS.includes(b.newOp)) {
    const sources = b.steps.map((_, index) => `Step ${index + 1}`);
    fields.push({
      id: "wf-bld-source", title: "Input from", value: sources[b.steps.indexOf(b.input)] ?? sources.at(-1),
      options: sources, allowed: sources,
    });
  }
  return fields;
}

function chooseBuilderOption(S, el) {
  const wf = S.wf;
  const b = wf.builder;
  if (!b?.steps || wf.describeOpen || builderProblem(S, b.target) || (el.dataset.choiceReturn ?? null) !== wf.builderPicker) return;
  const field = builderChoices(b).find(({ id }) => id === (wf.builderPicker ?? el.dataset.protoId));
  const choice = field?.options.find(label => label.toLowerCase() === el.value.trim().toLowerCase());
  if (!choice || (!wf.builderPicker && !field.allowed.includes(choice))) return;
  wf.builderPicker = null;
  if (choice === field.value) return;
  if (field.id === "wf-bld-range") updateBuilder(S, { range: { ...b.range, mode: choice } });
  else if (field.id === "wf-bld-op") updateBuilder(S, { newOp: choice, input: undefined, newText: "", range: undefined });
  else updateBuilder(S, { input: b.steps[field.options.indexOf(choice)] });
}

function renderBuilderChoice({ id, title, value, allowed }, picker) {
  return ui.listRow({
    id, title, trailing: `${esc(value)} ${ui.icon("chevronDown", "ico-sm")}`, act: "wf-bld-open",
    attrs: {
      role: "combobox", "aria-label": title, "aria-expanded": String(picker === id), "aria-haspopup": "dialog",
      "data-screen-choice": id + "-picker", "data-change": "wf-bld-choice", value, "data-screen-observe-only": allowed.length < 2,
      ...screenStep,
    },
  });
}

function renderBuilderPicker({ id, title, value, options, allowed }) {
  return ui.sheet({
    id: id + "-picker", title, closeAct: "wf-bld-close", scrimAct: "wf-bld-close",
    body: `<div class="screen-scroll no-dock-pad" data-proto-id="${id}-options" role="listbox" aria-label="${title}" data-choice-options>
      ${options.map((label, index) => ui.listRow({
        id: `${id}-${index}`, title: esc(label), selected: label === value, act: "wf-bld-pick",
        attrs: { ...screenStep, role: "option", value: label, "aria-selected": String(label === value), "data-choice-return": id,
          "data-screen-observe-only": !allowed.includes(label) },
        trailing: label === value ? ui.icon("check", "ico-sm") : "",
      })).join("")}
    </div>`,
  });
}

function stepDetail(S, b) {
  if (b.newOp === "Calendar") {
    const r = b.range;
    if (!r || S.cal.accessDenied || S.cal.loadFailed || !S.cal.calendars.some(c => c.id === r.calendar)) return;
    if (r.mode === rangeModes[1]) return /^[1-7]$/.test(r.count) ? `${r.count} ${r.count === "1" ? "day" : "days"} from run day` : undefined;
    const days = (Date.parse(r.until) - Date.parse(r.from)) / 86400000;
    return days >= 1 && days <= 7 ? `${r.from} – ${r.until}` : undefined;
  }
  const field = stepFields.get(b.newOp);
  if (field && (!b.steps.length || !b.newText.trim() || b.newText.length > field.limit)) return;
  return b.newText.trim() || `Run ${b.newOp}`;
}

function renderStepInput(S, b) {
  const attrs = label => `aria-label="${label}" data-native-control="${label}" data-native-visit="${b.revision}" data-input="wf-bld"
    data-story="${esc(screenStep["data-story"])}" data-quint="${screenStep["data-quint"]}"`;
  const field = stepFields.get(b.newOp);
  if (field) return `<label class="prod-field-group"><span class="prod-field-label">${field.label}</span>
    <textarea class="field" rows="2" maxlength="${field.limit}" ${attrs(field.label)} data-field="newText"
      data-proto-id="wf-bld-step-text">\n${esc(b.newText)}</textarea></label>`;
  if (b.newOp !== "Calendar") return `<input class="field" placeholder="Step details or prompt" value="${esc(b.newText)}" data-input="wf-bld" data-field="newText" data-enter="wf-bld-add-step" data-proto-id="wf-bld-step-text" aria-label="Step details">`;
  if (S.cal.accessDenied || S.cal.loadFailed) return ui.alert({ variant: "warn", text: "Calendars unavailable", id: "wf-bld-unavailable" });
  const r = b.range;
  if (!r) return ui.button({ label: "Show calendars", act: "wf-bld-calendars", variant: "secondary", id: "wf-bld-calendars",
    attrs: { "data-screen-observe-only": true } });
  const date = (label, key, other) => {
    const start = key === "from";
    const min = Date.parse(start ? "0001-01-01" : "0001-01-02");
    const max = Date.parse(start ? "9999-12-30" : "9999-12-31");
    const bound = (fallback, offset) => new Date(other
      ? Math.max(min, Math.min(max, Date.parse(other) + offset * 86400000)) : fallback).toISOString().slice(0, 10);
    const limits = `min="${bound(min, start ? -7 : 1)}" max="${bound(max, start ? -1 : 7)}"`;
    return `<div class="prod-row"><label class="prod-field-group"><span class="prod-field-label">${label}</span>
      <input class="field" type="date" ${limits} ${attrs(label)} data-field="${key}" value="${esc(r[key])}" data-proto-id="wf-bld-${key}"></label>
      ${r[key] ? ui.iconBtn({ icon: "x", ariaLabel: "Clear " + label, act: "wf-bld-clear", id: "wf-bld-clear-" + key,
        attrs: { ...screenStep, ...ui.native("Clear " + label, true), "data-field": key, "data-native-visit": b.revision } }) : ""}</div>`;
  };
  return `<label class="prod-field-group"><span class="prod-field-label">Calendar</span>
    <select class="field" data-input="wf-bld" data-field="calendar" data-screen-withheld data-proto-id="wf-bld-calendar">
      <option value="">Choose calendar</option>
      ${S.cal.calendars.map(c => `<option value="${esc(c.id)}"${c.id === r.calendar ? " selected" : ""}>${esc(c.name)}</option>`).join("")}
    </select></label>
    ${r.mode === rangeModes[1] ? `<label class="prod-field-group"><span class="prod-field-label">Days</span>
      <input class="field" type="number" min="1" max="7" step="1" ${attrs("Days")} data-field="count" value="${esc(r.count)}" data-proto-id="wf-bld-count"></label>`
    : date("From", "from", r.until) + date("Until", "until", r.from)}`;
}

function canReviewBuilder(S, b) {
  return S.view === "Workflows" && S.wf.screen === "Builder" && b && b === S.wf.builder &&
    !b.blocked && !builderProblem(S, b.target) && b.name.trim() && b.name.length <= 80 && b.steps.length > 0 &&
    builderPresets.includes(b.schedule) && (b.schedule === "Manual" || workflowTime(b.time) !== null) &&
    (b.schedule !== "Custom" || b.days.length > 0);
}

function renderWorkflowBuilder(S) {
  const wf = S.wf;
  const b = wf.builder;
  const problem = b.blocked ? "Save or discard your other draft first." : builderProblem(S, b.target);
  const choices = problem ? [] : builderChoices(b);
  const picker = choices.find(({ id }) => id === wf.builderPicker);
  const discard = b.blocked ? "" : ui.button({
    label: b.discarding ? "Confirm discard" : "Discard draft", variant: "secondary",
    act: "wf-bld-discard", id: "wf-bld-discard", full: true,
  });
  return `<div class="view-layer" data-alpha-view="Workflows" data-proto-id="view-wf-builder">
    ${ui.header({
      title: b.target ? "Edit steps" : "New workflow",
      detail: true,
      back: true,
      backAct: "wf-builder-cancel",
      id: "wf-bld-header",
      actions: problem ? "" : ui.button({ label: "Describe to Alpha", size: "sm", variant: "secondary", icon: "sparkles", act: "wf-desc-open", id: "wf-bld-desc-btn" }),
    })}
    <div class="screen-scroll">
      <div class="prod-stack">
        ${problem ? `${ui.alert({ variant: "warn", text: problem, id: "wf-bld-problem" })}${discard}` : `
        <div class="prod-field-group">
          <label class="prod-field-label" for="wf-bld-name">Workflow name</label>
          <input id="wf-bld-name" maxlength="80" class="field" placeholder="e.g. Morning Standup Prep" value="${esc(b.name)}" data-input="wf-bld" data-field="name" data-proto-id="wf-bld-name">
        </div>

        <section class="list-section" data-proto-id="wf-bld-steps">
          <div class="prod-row-between">
            <h2 class="list-heading">Workflow steps (${b.steps.length})</h2>
            ${b.steps.length > 0 ? ui.button({ label: "Remove last step", size: "sm", variant: "ghost", act: "wf-bld-rm-step", id: "wf-bld-rm-step" }) : ""}
          </div>
          <div class="wf-steps-list">
            ${b.steps.length === 0 ? `<div class="prod-meta" style="padding:0.5rem">Add at least one step or tap Describe to Alpha.</div>` : b.steps.map((st, idx) => `<div class="wf-step-item" data-proto-id="wf-bld-step-${idx}">
              <span class="wf-step-num">${idx + 1}</span>
              <div>
                <div style="font-size:var(--text-sm);font-weight:var(--weight-semibold)">${esc(st.op)}</div>
                <div class="prod-meta" data-screen-withheld>${esc(st.detail)}</div>
              </div>
            </div>`).join("")}
          </div>
        </section>

        <div class="prod-inline-panel" data-proto-id="wf-bld-add-step">
          <div class="prod-field-group">
            ${choices.map(field => renderBuilderChoice(field, wf.builderPicker)).join("")}
          </div>
          ${renderStepInput(S, b)}
          ${ui.button({ label: "Add step", size: "sm", variant: "secondary", icon: "plus", act: "wf-bld-add-step", disabled: b.steps.length >= 32 || !stepDetail(S, b), id: "wf-bld-add-step-btn" })}
        </div>

        <div class="prod-field-group">
          <span class="prod-field-label">Schedule</span>
          <div class="prod-wrap" data-proto-id="wf-bld-sched">
            ${builderPresets.map((sc) => ui.chip({
              label: sc,
              active: b.schedule === sc,
              act: "wf-bld-sched",
              attrs: { "data-val": sc },
              id: `wf-bld-sc-${sc.toLowerCase().replace(/\s+/g, "-")}`,
            })).join("")}
          </div>
          ${b.schedule === "Custom" ? `<div class="prod-wrap">${builderDays.map((day) => ui.chip({
            label: day, active: b.days.includes(day), act: "wf-bld-day", attrs: { "data-day": day }, id: `wf-bld-day-${day}`,
          })).join("")}</div>` : ""}
          ${b.schedule !== "Manual" ? `<input type="time" class="field" value="${esc(b.time)}" data-change="wf-bld" data-field="time" data-proto-id="wf-bld-time" aria-label="Schedule time">` : ""}
        </div>

        <div class="prod-row">
          ${discard}
          ${ui.button({ label: "Review workflow", act: "wf-bld-review", disabled: !canReviewBuilder(S, b), id: "wf-bld-review", full: true })}
        </div>`}
      </div>
    </div>

    ${picker ? renderBuilderPicker(picker) : ""}
    ${wf.describeOpen ? ui.sheet({
      id: "wf-describe-sheet",
      title: "Describe to Alpha",
      description: "What should it do? Alpha drafts steps that start turned off.",
      closeAct: "wf-desc-close",
      scrimAct: "wf-desc-close",
      body: `<div class="prod-stack" style="padding:0">
        <textarea class="field" placeholder="e.g. Every weekday at 8 AM, check my calendar and save a prep note" data-input="wf-desc" data-proto-id="wf-desc-input" aria-label="Workflow description">${esc(wf.describeInput)}</textarea>
        ${wf.describeDraftSteps ? `<div class="wf-steps-list" data-proto-id="wf-desc-preview">
          ${wf.describeDraftSteps.map((s, i) => `<div class="wf-step-item"><span class="wf-step-num">${i + 1}</span><div><strong>${esc(s.op)}</strong><div class="prod-meta">${esc(s.detail)}</div></div></div>`).join("")}
        </div>` : ""}
      </div>`,
      actions: wf.describeDraftSteps
        ? [
          ui.button({ label: "Discard", variant: "secondary", act: "wf-desc-discard", id: "wf-desc-discard" }),
          ui.button({ label: "Use draft", act: "wf-desc-use", id: "wf-desc-use" }),
        ].join("")
        : ui.button({ label: "Draft workflow", act: "wf-desc-generate", disabled: !wf.describeInput.trim(), id: "wf-desc-gen" }),
    }) : ""}
  </div>`;
}

function renderRunDetail(wf, item, run) {
  return `<div class="view-layer" data-alpha-view="Workflows" data-proto-id="view-wf-run">
    ${ui.header({ title: run.title, detail: true, back: true, backAct: "wf-run-back", id: "wf-run-header" })}
    <div class="screen-scroll">
      <div class="prod-stack">
        <div class="prod-row-between">
          ${ui.statusDot({ status: statusDotKind(run.status), label: run.status })}
          <span class="prod-meta">${esc(run.at)} · ${esc(run.version)}</span>
        </div>

        ${run.approval ? `<div class="decision-card" data-proto-id="wf-run-approval">
          <div class="decision-body">
            <div class="prod-row-between">
              <span class="decision-title">${esc(run.approval.title)}</span>
              ${ui.statusDot({ status: statusDotKind(run.approval.status), label: run.approval.status })}
            </div>
            <div class="decision-detail">${esc(run.approval.summary)}
${esc(run.approval.meta)}</div>
          </div>
          ${run.approval.status === "Pending" ? `<div class="decision-footer">
            <button type="button" class="decision-decline-btn" data-act="wf-appr-decide" data-run="${esc(run.id)}" data-which="approval" data-val="Denied" data-proto-id="wf-appr-deny">Deny</button>
            ${ui.button({ label: "Approve", size: "sm", act: "wf-appr-decide", attrs: { "data-run": run.id, "data-which": "approval", "data-val": "Approved" }, id: "wf-appr-approve" })}
          </div>` : ""}
        </div>` : ""}

        ${run.deviceApproval ? `<div class="decision-card" data-proto-id="wf-run-dev-approval">
          <div class="decision-body">
            <div class="prod-row-between">
              <span class="decision-title">${esc(run.deviceApproval.title)}</span>
              ${ui.statusDot({ status: statusDotKind(run.deviceApproval.status), label: run.deviceApproval.status })}
            </div>
            <div class="decision-detail">${esc(run.deviceApproval.summary)}</div>
          </div>
          ${run.deviceApproval.status === "Pending" ? `<div class="decision-footer">
            <button type="button" class="decision-decline-btn" data-act="wf-appr-decide" data-run="${esc(run.id)}" data-which="deviceApproval" data-val="Denied" data-proto-id="wf-dev-deny">Deny</button>
            ${ui.button({ label: "Approve device action", size: "sm", act: "wf-appr-decide", attrs: { "data-run": run.id, "data-which": "deviceApproval", "data-val": "Approved" }, id: "wf-dev-approve" })}
          </div>` : ""}
        </div>` : ""}

        ${ui.card({
          id: "wf-run-output",
          title: "Hosted output",
          body: `<p style="margin:0;font-size:var(--text-sm);line-height:var(--leading-relaxed)">${esc(run.output || "No output")}</p>`,
        })}

        <div class="prod-inline-panel" data-proto-id="wf-run-details-box">
          <button type="button" class="prod-row-between" style="width:100%" data-act="wf-run-toggle-details" data-proto-id="wf-run-details-toggle">
            <strong style="font-size:var(--text-sm)">Details &amp; step log</strong>
            ${ui.icon(wf.runDetailsExpanded ? "chevronUp" : "chevronDown", "ico-sm")}
          </button>
          ${wf.runDetailsExpanded ? `<div class="wf-log-list" data-proto-id="wf-run-logs">
            ${run.logs.map((l) => `<div class="wf-log-row"><span>${esc(l.text)}</span><span class="prod-meta">${esc(l.at)}</span></div>`).join("")}
          </div>` : ""}
        </div>

        <div class="prod-row">
          ${ui.button({ label: "Ask Alpha", size: "sm", variant: "secondary", icon: "sparkles", act: "wf-run-ask", attrs: { "data-id": item.id }, id: "wf-run-ask", full: true })}
          ${ui.button({ label: wf.readingAloud ? "Stop reading" : "Read aloud", size: "sm", variant: "secondary", icon: "volume", act: "wf-run-read", id: "wf-run-read", full: true })}
        </div>
      </div>
    </div>
  </div>`;
}

function activeWorkflowRun(item) {
  return item?.runs?.find((run) => run.status === "Running" || run.status === "Waiting for approval");
}

function renderWorkflowDetail(S, item) {
  const wf = S.wf;
  const running = activeWorkflowRun(item);
  const isRoutine = item.kind === "Workflow";
  const detail = P.nativeSuite && !wf.renaming && !wf.actionMenuOpen && !wf.confirmRunId && !wf.editingAutomation;
  return `<div class="view-layer" data-alpha-view="Workflows" data-proto-id="view-wf-detail"${detail || !P.nativeSuite ? ' data-native-title="Workflow details"' : ""}>
    ${ui.header({
      title: item.name,
      detail: true,
      back: true,
      backAct: "wf-back-list",
      backAttrs: ui.native(detail && "Back"),
      id: "wf-det-header",
      actions: [
        (isRoutine || item.kind === "Prompt") && item.status !== "Removed"
          ? ui.switchEl({ checked: item.enabled, ariaLabel: `Toggle ${item.name}`, act: "wf-toggle-enable", attrs: { "data-id": item.id, "data-screen-withheld": true }, id: "wf-det-sw" })
          : "",
        ui.iconBtn({ icon: "more", ariaLabel: "Workflow actions", act: "wf-det-menu-toggle", id: "wf-det-menu-btn" }),
      ].join(""),
    })}
    <div class="screen-scroll">
      <div class="prod-stack">
        ${wf.actionMenuOpen ? `<div class="prod-menu-box" data-proto-id="wf-det-menu">
          ${ui.listRow({ title: isRoutine ? "Rename" : "Edit instructions", leading: ui.icon("pencil", "ico-sm"), act: "wf-det-rename-open", attrs: { "data-id": item.id }, id: "wf-menu-rename" })}
          ${item.status === "Removed"
            ? ui.listRow({ title: "Restore workflow", leading: ui.icon("undo", "ico-sm"), act: "wf-det-restore", attrs: { "data-id": item.id }, id: "wf-menu-restore" })
            : ui.listRow({ title: "Remove workflow", leading: ui.icon("trash", "ico-sm"), act: "wf-det-remove", attrs: { "data-id": item.id }, id: "wf-menu-remove" })}
        </div>` : ""}

        ${wf.renaming ? `<div class="prod-inline-panel" data-proto-id="wf-rename-box">
          <input class="field" value="${esc(wf.renameInput)}" data-input="wf-rename" data-enter="wf-rename-save" data-proto-id="wf-rename-input" aria-label="New workflow name">
          <div class="prod-row">
            ${ui.button({ label: "Cancel", size: "sm", variant: "secondary", act: "wf-rename-cancel", id: "wf-ren-cancel" })}
            ${ui.button({ label: "Review rename", size: "sm", act: "wf-rename-save", disabled: !wf.renameInput.trim(), id: "wf-ren-save" })}
          </div>
        </div>` : ""}

        <div class="prod-row-between">
          <span class="prod-pill">${esc(item.kind)} · ${esc(item.schedule)}</span>
          ${ui.statusDot({ status: statusDotKind(item.status), label: item.status })}
        </div>
        <p class="prod-muted" style="margin:0;color:var(--foreground)">${esc(item.description)}</p>

        ${item.status !== "Removed" ? `<div class="prod-row" data-proto-id="wf-run-controls">
          ${running
            ? ui.button({ label: "Stop run", size: "sm", variant: "secondary", act: "wf-stop-run", attrs: { "data-id": item.id, "data-run": running.id }, id: "wf-stop-run-btn", full: true })
            : wf.confirmRunId === item.id
            ? [
              ui.button({ label: "Cancel", size: "sm", variant: "secondary", act: "wf-run-cancel", id: "wf-run-cancel-btn", full: true }),
              ui.button({ label: "Confirm run", size: "sm", icon: "play", act: "wf-run-confirm", attrs: { "data-id": item.id }, id: "wf-run-confirm-btn", full: true }),
            ].join("")
            : ui.button({ label: "Run now", size: "sm", icon: "play", act: "wf-run-ask-confirm", attrs: { "data-id": item.id }, id: "wf-run-now-btn", full: true })}
        </div>` : ""}

        ${canEditSteps(S, item) ? ui.button({
          label: "Edit steps", variant: "secondary", act: "wf-edit-steps", id: "wf-edit-steps",
          attrs: { "data-id": item.id, "data-version": item.version }, full: true,
        }) : ""}
        ${item.lastDispatch ? ui.alert({ variant: "ok", text: esc(item.lastDispatch), id: "wf-dispatch-receipt" }) : ""}

        ${item.kind === "Prompt" ? `<div class="prod-inline-panel" data-proto-id="wf-recap-card">
          <div class="prod-row-between">
            <div>
              <strong style="font-size:var(--text-sm)">Phone Messages recap</strong>
              <div class="prod-meta">${wf.recapGranted ? "Allowed for 30 days" : "Not granted"}</div>
            </div>
            ${ui.button({
              label: wf.recapGranted ? "Stop Phone Messages" : "Allow Phone Messages",
              size: "sm",
              variant: wf.recapGranted ? "destructive" : "secondary",
              act: "wf-recap-toggle",
              id: "wf-recap-btn",
            })}
          </div>
        </div>` : ""}

        ${item.steps && item.steps.length ? `<section class="list-section" data-proto-id="wf-steps-section">
          <h2 class="list-heading">Steps</h2>
          <div class="wf-steps-list">
            ${item.steps.map((s, i) => `<div class="wf-step-item" data-proto-id="wf-step-${i}">
              <span class="wf-step-num">${i + 1}</span>
              <div>
                <div style="font-size:var(--text-sm);font-weight:var(--weight-semibold)">${esc(s.op)}</div>
                <div class="prod-meta" data-screen-withheld>${esc(s.detail)}</div>
              </div>
            </div>`).join("")}
          </div>
        </section>` : ""}

        ${item.runs && item.runs.length ? ui.listGroup({
          id: "wf-runs-list",
          heading: "Run history",
          rows: item.runs.map((r) => ui.listRow({
            id: `wf-run-row-${r.id}`,
            title: esc(r.at),
            detail: esc(r.output),
            trailing: `${ui.statusDot({ status: statusDotKind(r.status), label: r.status })}${ui.icon("chevronRight", "ico-sm")}`,
            act: "wf-open-run",
            attrs: { "data-id": item.id, "data-run": r.id },
          })),
        }) : ""}
      </div>
    </div>
  </div>`;
}

const WORKFLOW_FILTERS = {
  All: "All workflows", Workflows: "Workflows", Prompts: "Automations",
  Schedules: "Schedules", Approvals: "Approvals", History: "Run history",
};
const WORKFLOW_STATUS = ["All", "Active", "Paused"];
const showWorkflowStatus = type => type !== "Approvals" && type !== "History";
let workflowRevision = 0;

function renderNativeWorkflowFilters(wf) {
  const picks = wf.filterDraft;
  const same = picks.type === wf.filterType && picks.status === wf.filterStatus;
  const pick = (key, value, label) => {
    const selected = picks[key] === value;
    return ui.chip({
      label, active: selected, act: "wf-pick-filter", id: `wf-${key}-${value.toLowerCase()}`,
      attrs: { "data-which": key, "data-val": value, "aria-disabled": selected ? "true" : undefined, ...ui.native(label) },
    });
  };
  return ui.sheet({
    id: "wf-filter-sheet", title: "Workflow filters", closeAct: "wf-filter-close", scrimAct: "wf-filter-close",
    closeAttrs: ui.native(same && "Close filters"),
    body: `<div class="prod-stack" style="padding:0" data-native-title="Workflow filters">
      <div class="prod-row">
        <input type="search" class="field" value="${esc(wf.searchQuery)}" placeholder="Search routines" aria-label="Search routines"
          data-input="wf-search" data-proto-id="wf-search" maxlength="4000" data-native-control="Search routines" />
        ${wf.searchQuery ? ui.iconBtn({ icon: "x", ariaLabel: "Clear search", act: "wf-clear-search", attrs: ui.native("Clear search"), id: "wf-clear-search" }) : ""}
      </div>
      <div class="prod-field-label">Type</div>
      <div class="prod-wrap" data-proto-id="wf-filt-types">
        ${Object.entries(WORKFLOW_FILTERS).map(([value, label]) => pick("type", value, label)).join("")}
      </div>
      ${showWorkflowStatus(picks.type) ? `<div class="prod-field-label">Status</div>
        <div class="prod-wrap" data-proto-id="wf-filt-status">
          ${WORKFLOW_STATUS.map(value => pick("status", value, value)).join("")}
        </div>` : ""}
    </div>`,
    actions: ui.button({ label: "Done", act: "wf-apply-filters", attrs: ui.native("Done"), id: "wf-filt-done" }),
  });
}

function startNativeWorkflow(S, digest) {
  if (!P.nativeSuite || S.wf.screen !== "Add" || S.scenario === "signed-out") return;
  S.wf.nativeEditor = {
    name: digest ? "Daily digest" : "",
    instructions: digest ? "Summarize my schedule and important messages." : "",
    time: "09:00", date: "", preset: "Daily",
    timezone: Intl.DateTimeFormat().resolvedOptions().timeZone,
    revision: ++workflowRevision,
  };
  S.wf.screen = "NativeEditor";
}

const schedulePresets = ["Daily", "Weekdays", "Weekends", "Mondays", "One-time"];
const workflowDateLabel = "Date (YYYY-MM-DD)";
const workflowTimeLabel = "Time (e.g. 09:00 or 8:30 AM)";

P.workflowDraftReview = (label, value) => {
  const scope = "It won’t save, schedule or run it.";
  if (label === "Cancel") return "Workflows\n\nCancel discards the unsaved workflow.";
  if (label === "Close editor") return "Workflows\n\nClosing the editor discards the unsaved workflow.";
  if (schedulePresets.includes(label)) return `Workflows\n\nThis changes the schedule to “${label}” in the new draft. ${scope}`;
  if (value !== undefined && ["Name", "Instructions", workflowDateLabel, workflowTimeLabel].includes(label)) {
    return `${value}\n\nWorkflows\n\nThis edits the new draft. ${scope}`;
  }
};

function workflowDraftAt(S, el) {
  const draft = S.wf.nativeEditor;
  if (P.nativeSuite && S.view === "Workflows" && S.wf.screen === "NativeEditor" &&
      draft && el.dataset.nativeVisit === String(draft.revision)) return draft;
}

function workflowTime(value) {
  const parts = /^(\d{1,2})(?::([0-5]\d))? *(am|pm)?$/i.exec(value);
  if (!parts) return null;
  const hour = Number(parts[1]);
  if (parts[3] ? hour < 1 || hour > 12 : hour > 23) return null;
  const local = parts[3] ? hour % 12 + (parts[3].toLowerCase() === "pm" ? 12 : 0) : hour;
  return String(local).padStart(2, "0") + ":" + (parts[2] || "00");
}

P.acceptWorkflowFill = (label, value) => {
  if (label === workflowTimeLabel) return value.trim() === value && workflowTime(value) !== null;
  if (label !== workflowDateLabel) return true;
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value) || value.startsWith("0000")) return false;
  const date = new Date(value + "T00:00:00Z");
  return Number.isFinite(date.getTime()) && date.toISOString().startsWith(value);
};

function workflowTimingError(draft) {
  const time = workflowTime(draft.time.trim());
  if (!time) return "Enter a valid time, such as 09:00 or 8:30 PM";
  if (draft.preset !== "One-time") return "";
  if (!P.acceptWorkflowFill(workflowDateLabel, draft.date)) return "Enter a valid date";
  const local = new Date(draft.date + "T" + time);
  const clock = (instant) => [instant.getFullYear(), instant.getMonth(), instant.getDate(), instant.getHours(), instant.getMinutes()].join("/");
  const expected = new Date(draft.date + "T" + time + "Z").getTime();
  const offsets = [-1, 0, 1].map((day) => new Date(expected + day * 86400000).getTimezoneOffset());
  const matches = [...new Set(offsets)].filter((offset) => {
    const instant = new Date(expected + offset * 60000);
    return instant.getTimezoneOffset() === offset && clock(instant) === clock(local);
  });
  if (matches.length !== 1) return "Choose a time that occurs exactly once in this zone";
  return local.getTime() > Date.now() ? "" : "Choose a future date and time";
}

function workflowSchedule(draft) {
  return (draft.preset === "One-time" ? draft.date : draft.preset) + " at " + workflowTime(draft.time.trim()) + " (" + draft.timezone + ")";
}

function canReviewWorkflow(S) {
  const wf = S.wf;
  const draft = wf.nativeEditor;
  return P.nativeSuite && S.view === "Workflows" && wf.screen === "NativeEditor" &&
    !["signed-out", "offline", "loading"].includes(S.scenario) && wf.freshness === "UpToDate" && !wf.loadError &&
    draft && !!draft.name.trim() && !!draft.instructions.trim() && draft.instructions.length <= 2000 &&
    !workflowTimingError(draft);
}

function renderNativeWorkflowEditor(S) {
  const d = S.wf.nativeEditor;
  const ready = canReviewWorkflow(S);
  const control = (label, review = true) => ({ ...ui.native(label, review), "data-native-visit": d.revision });
  const scheduleChoice = (preset) => {
    const selected = d.preset === preset;
    return ui.chip({
      label: preset, active: selected, act: "wf-editor-preset", id: "wf-editor-preset-" + preset.toLowerCase(),
      attrs: { ...control(preset, !selected), "data-preset": preset, "aria-disabled": selected ? "true" : undefined },
    });
  };
  return `<div class="view-layer" data-alpha-view="Workflows" data-proto-id="wf-native-editor" data-native-title="New workflow">
    ${ui.header({
      title: "New workflow", detail: true, back: true, backLabel: "Close editor", backAct: "wf-close-editor",
      backAttrs: control("Close editor"), id: "wf-editor-header",
    })}
    <div class="screen-scroll">
      <div class="prod-stack">
        <label class="prod-field-group"><span class="prod-field-label">Name</span>
          <input class="field" value="${esc(d.name)}" maxlength="4000" data-input="wf-editor" data-field="name" data-proto-id="wf-editor-name"
            data-native-visit="${d.revision}" data-native-control="Name" data-native-review="true" />
        </label>
        <label class="prod-field-group"><span class="prod-field-label">Instructions</span>
          <textarea class="field" rows="4" maxlength="2000" data-input="wf-editor" data-field="instructions" data-proto-id="wf-editor-instructions"
            data-native-visit="${d.revision}" data-native-control="Instructions" data-native-review="true">${esc(d.instructions)}</textarea>
        </label>
        <div class="prod-field-label">Schedule</div>
        <div class="prod-wrap">${schedulePresets.map(scheduleChoice).join("")}</div>
        ${d.preset === "One-time" ? `<label class="prod-field-group"><span class="prod-field-label">${workflowDateLabel}</span>
          <input class="field" value="${esc(d.date)}" data-input="wf-editor" data-field="date" data-proto-id="wf-editor-date"
            data-native-visit="${d.revision}" data-native-control="${workflowDateLabel}" data-native-review="true" />
        </label>` : ""}
        <label class="prod-field-group"><span class="prod-field-label">${workflowTimeLabel}</span>
          <input class="field" value="${esc(d.time)}" data-input="wf-editor" data-field="time" data-proto-id="wf-editor-time"
            data-native-visit="${d.revision}" data-native-control="${workflowTimeLabel}" data-native-review="true" />
        </label>
        <div class="prod-meta">Time zone ${esc(d.timezone)}. New schedules start paused.</div>
        ${workflowTimingError(d) ? ui.alert({ variant: "warn", text: workflowTimingError(d), id: "wf-editor-error" }) : ""}
        <div class="prod-row">
          ${ui.button({ label: "Cancel", variant: "ghost", full: true, act: "wf-close-editor", attrs: control("Cancel"), id: "wf-editor-cancel" })}
          ${ui.button({ label: "Review", ariaLabel: "Review workflow", full: true, act: "wf-review", disabled: !ready, attrs: control(ready && "Review workflow", false), id: "wf-review" })}
        </div>
      </div>
    </div>
  </div>`;
}

function workflowListing(wf, query) {
  const showRuns = P.nativeSuite && !showWorkflowStatus(wf.filterType);
  const showRun = run => wf.filterType === "History" ||
    [run.approval, run.deviceApproval].some(approval => approval?.status === "Pending");
  const filtered = wf.items.filter((i) => {
    if (showRuns) return i.status !== "Removed" && i.runs?.some(showRun);
    if (query && ![i.name, i.description, i.instructions, i.schedule].some(text => text?.toLowerCase().includes(query))) return false;
    if (wf.filterType !== "All") {
      const map = { Reminders: "Reminder", Prompts: "Prompt", Workflows: "Workflow", Schedules: "Schedule" };
      if (i.kind !== map[wf.filterType]) return false;
    }
    if (P.nativeSuite && wf.filterStatus !== "All") return i.status !== "Removed" && i.enabled === (wf.filterStatus === "Active");
    if (wf.filterStatus === "Active") return i.status === "Active" || i.status === "Scheduled" || i.status === "Waiting for you";
    if (wf.filterStatus === "Inactive") return i.status === "Paused";
    if (wf.filterStatus === "Removed") return i.status === "Removed";
    return i.status !== "Removed";
  });
  return { filtered, showRun, showRuns };
}

P.captureRoutine = (S, el) => {
  const wf = S.wf;
  const owner = P.reviewOwner(S);
  const position = Number(el.dataset.routinePosition);
  const item = wf.items.find(entry => entry.id === el.dataset.id);
  if (!item || !owner || wf.items.some(entry => entry !== item && entry.id === item.id)) return;
  const version = item.version;
  const live = () => S.view === "Workflows" && P.nativeSuite && owner() && S.account.signedIn &&
    S.wf === wf && !wf.loadError && wf.freshness === "UpToDate" && item.status !== "Removed" &&
    item.version === version && wf.items.includes(item);
  const current = () => live() && wf.screen === "List" && !wf.filterSheetOpen && showWorkflowStatus(wf.filterType) &&
    el.isConnected && !el.disabled && el.dataset.nativeControl === "Open routine in position " + position &&
    workflowListing(wf, wf.searchQuery.trim().toLowerCase()).filtered[position - 1] === item;
  if (!current()) return;
  return {
    current,
    arrived: after => live() && wf.screen === "Detail" && wf.selectedId === item.id &&
      after?.title === "Workflow details" && after.controls.some(c => !c.disabled && c.label === "Back"),
  };
};

function renderWorkflowsView(S) {
  const wf = S.wf;
  const signedOut = S.scenario === "signed-out";
  const listing = wf.screen === "List" && !wf.filterSheetOpen;
  if (P.nativeSuite && wf.screen === "NativeEditor" && wf.nativeEditor) return renderNativeWorkflowEditor(S);

  if (wf.screen === "Digests" || wf.screen === "DigestResult") return renderDigestsScreen(S);
  if (wf.screen === "Builder" && wf.builder) return renderWorkflowBuilder(S);

  if (wf.screen === "Add") {
    return `<div class="view-layer" data-alpha-view="Workflows" data-proto-id="view-wf-add"${P.nativeSuite ? ' data-native-title="Add to Workflows"' : ""}>
      ${ui.header({ title: "Add to Workflows", detail: true, back: true, backAct: "wf-back-list", backAttrs: ui.native("Back"), id: "wf-add-header" })}
      <div class="screen-scroll">
        <div class="prod-stack">
          ${signedOut ? ui.alert({ variant: "warn", text: "Agent disconnected — sign in to add cloud automations or digests. Alarms and phone reminders stay available.", id: "wf-add-signedout" }) : ""}
          ${ui.listGroup({
            id: "wf-add-choices",
            rows: [
              ui.listRow({ title: "Automation", detail: "Prompt or scheduled routine", leading: ui.icon("sparkles", "ico-sm"), trailing: ui.icon("chevronRight", "ico-sm"), act: P.nativeSuite ? "wf-add-auto" : "wf-start-builder", attrs: ui.native(!signedOut && "Automation"), disabled: signedOut, id: "wf-add-auto" }),
              ui.listRow({ title: "Scheduled digest", detail: "Morning or evening summary brief", leading: ui.icon("sun", "ico-sm"), trailing: ui.icon("chevronRight", "ico-sm"), act: P.nativeSuite ? "wf-add-digest" : "wf-open-digests", attrs: ui.native(!signedOut && "Scheduled digest"), disabled: signedOut, id: "wf-add-digest" }),
              ui.listRow({ title: "Alarm", detail: "Clock alarms handoff", leading: ui.icon("alarm", "ico-sm"), trailing: ui.icon("chevronRight", "ico-sm"), act: "wf-open-clock-handoff", id: "wf-add-alarm" }),
              ...(wf.addMoreOpen ? [
                ui.listRow({ title: "Steps", detail: "Build a multi-step device workflow", leading: ui.icon("workflows", "ico-sm"), trailing: ui.icon("chevronRight", "ico-sm"), act: "wf-start-builder", disabled: signedOut, id: "wf-add-steps" }),
                ui.listRow({ title: "Phone reminder", detail: "Create a reminder on this phone", leading: ui.icon("bell", "ico-sm"), trailing: ui.icon("chevronRight", "ico-sm"), act: "nav", attrs: { "data-view": "Reminders" }, id: "wf-add-phone-rem" }),
              ] : []),
            ],
          })}
          ${ui.button({ label: wf.addMoreOpen ? "Fewer options" : "More options", variant: "ghost", size: "sm", act: "wf-add-more", attrs: ui.native(wf.addMoreOpen ? "Fewer options" : "More options"), id: "wf-add-more-btn" })}
        </div>
      </div>
    </div>`;
  }

  if (wf.screen === "ClockHandoff") {
    const cd = wf.clockDialog;
    return `<div class="view-layer" data-alpha-view="Workflows" data-proto-id="view-wf-clock">
      ${ui.header({ title: "Alarms", detail: true, back: true, backAct: "wf-back-list", id: "wf-clk-header" })}
      <div class="screen-scroll">
        <div class="prod-stack">
          <div class="prod-wrap" data-proto-id="wf-clk-modes">
            ${["Set alarm", "Show alarms", "Snooze", "Dismiss"].map((m) => ui.chip({
              label: m,
              active: cd.action === m,
              act: "wf-clk-mode",
              attrs: { "data-val": m },
              id: `wf-clk-m-${m.toLowerCase().replace(/\s+/g, "-")}`,
            })).join("")}
          </div>
          ${cd.action === "Set alarm" ? `<div class="prod-inline-panel">
            <input type="time" class="field" value="${esc(cd.time)}" data-change="wf-clk" data-field="time" data-proto-id="wf-clk-time" aria-label="Alarm time">
            <input class="field" placeholder="Label" value="${esc(cd.label)}" data-input="wf-clk" data-field="label" data-proto-id="wf-clk-label" aria-label="Alarm label">
          </div>` : ""}
          ${cd.reviewing ? `<div class="decision-card" data-proto-id="wf-clk-review">
            <div class="decision-body">
              <span class="decision-title">Clock review</span>
              <span class="decision-detail">${esc(cd.action)}${cd.action === "Set alarm" ? ` · ${cd.time} · ${cd.label}` : ""}</span>
            </div>
            <div class="decision-footer">
              <button type="button" class="decision-decline-btn" data-act="wf-clk-cancel" data-proto-id="wf-clk-cancel">Cancel</button>
              ${ui.button({ label: "Open Clock", size: "sm", act: "wf-clk-open", id: "wf-clk-open" })}
            </div>
          </div>` : ui.button({ label: "Review", act: "wf-clk-review", id: "wf-clk-review-btn" })}
          ${cd.receipt ? ui.alert({ variant: "ok", text: esc(cd.receipt), id: "wf-clk-receipt" }) : ""}
        </div>
      </div>
    </div>`;
  }

  if (wf.screen === "RunDetail" && wf.selectedId && wf.selectedRunId) {
    const item = wf.items.find((i) => i.id === wf.selectedId);
    const run = item && item.runs && item.runs.find((r) => r.id === wf.selectedRunId);
    if (item && run) return renderRunDetail(wf, item, run);
  }

  if (wf.screen === "Detail" && wf.selectedId) {
    const item = wf.items.find((i) => i.id === wf.selectedId);
    if (item) return renderWorkflowDetail(S, item);
  }

  // Main Workflows List
  const ordinary = listing && S.account.signedIn && !signedOut && P.reviewOwner(S) &&
    !wf.loadError && wf.freshness === "UpToDate";
  const toolbar = !P.nativeSuite && S.account.signedIn && !signedOut ? listSearch({
    label: "Search workflows", input: "wf-search", clear: "wf-clear-search", query: wf.searchQuery, offered: ordinary,
  }) : null;
  const query = P.nativeSuite || toolbar ? wf.searchQuery.trim().toLowerCase() : "";
  const { filtered, showRuns, showRun } = workflowListing(wf, query);
  const filterLabel = P.nativeSuite
    ? WORKFLOW_FILTERS[wf.filterType] + (showRuns || wf.filterStatus === "All" ? "" : " · " + wf.filterStatus)
    : wf.filterType === "All" && wf.filterStatus === "All"
    ? `All workflows (${filtered.length})`
    : `${wf.filterType} · ${wf.filterStatus} (${filtered.length})`;

  return `<div class="view-layer" data-alpha-view="Workflows" data-proto-id="view-workflows"${P.nativeSuite && listing ? ' data-native-title="Workflows"' : ""}>
    ${ui.header({
      title: "Workflows",
      view: "Workflows",
      id: "wf-header",
      actions: ui.iconBtn({ icon: "plus", ariaLabel: "Add to Workflows", act: "wf-open-add", attrs: ui.native(listing && "Add to Workflows"), id: "wf-add-btn" }),
    })}
    ${toolbar?.field ?? ""}
    <div class="screen-scroll" data-proto-id="wf-scroll">
      <div class="prod-stack">
        ${signedOut ? ui.alert({ variant: "warn", text: "Agent disconnected — sign in to manage cloud workflows.", id: "wf-signedout-alert" }) : ""}
        ${wf.loadError ? ui.banner({
          id: "wf-load-err",
          variant: "destructive",
          text: "Couldn't load workflows",
          action: ui.button({ label: "Retry", size: "sm", variant: "secondary", act: "wf-retry", id: "wf-retry-btn" }),
        }) : ""}

        <div class="prod-row-between">
          ${ui.chip({ label: filterLabel, icon: "filter", act: "wf-filter-open", attrs: { ...ui.native(listing && "Filter workflows"), "data-screen-label": "Filter workflows" }, id: "wf-filter-chip" })}
          ${ui.button({ label: "Digests", size: "sm", variant: "secondary", icon: "sun", act: "wf-open-digests", id: "wf-digests-entry" })}
        </div>

        ${S.scenario === "loading" ? ui.loadingSkeleton({ rows: 4, id: "wf-loading" }) : ""}

        ${S.scenario !== "loading" && !wf.loadError && filtered.length === 0 ? ui.emptyState({
          id: "wf-empty",
          icon: "workflows",
          title: toolbar?.empty ? "No matches" : wf.filterStatus === "Removed" ? "No removed workflows" : wf.items.length ? "No matches" : "No workflows",
          detail: toolbar?.empty ? "" : "Tap + to add an automation, scheduled digest, or multi-step workflow.",
          action: toolbar?.empty || ui.button({ label: "Add to Workflows", size: "sm", icon: "plus", act: "wf-open-add", id: "wf-empty-add" }),
        }) : ""}

        ${S.scenario !== "loading" && !wf.loadError && filtered.length > 0 ? ui.listGroup({
          id: "wf-items-list",
          rows: showRuns ? filtered.flatMap(item => item.runs.filter(showRun).map(run => ui.listRow({
            title: esc(run.title), detail: esc(run.status), act: "wf-open-run",
            attrs: { "data-id": item.id, "data-run": run.id }, id: `wf-open-run-${esc(run.id)}`,
          }))) : filtered.map((item, index) => {
            const hasPendingAppr = item.runs && item.runs.some((r) => (r.approval && r.approval.status === "Pending") || (r.deviceApproval && r.deviceApproval.status === "Pending"));
            const displayStatus = hasPendingAppr ? "Waiting for you" : item.status;
            // Spec rule: power switch ONLY on non-removed Routine (Workflow) and Prompt rows!
            const showSwitch = item.status !== "Removed" && (item.kind === "Workflow" || item.kind === "Prompt");
            const open = ordinary && item.status !== "Removed" && (P.nativeSuite || (item.kind === "Workflow" && !hasPendingAppr));
            const label = "Open routine in position " + (index + 1);
            return `<div class="list-row" data-proto-id="wf-row-${esc(item.id)}">
              <button type="button" class="prod-row" style="flex:1;min-width:0;text-align:left;gap:0.75rem" data-act="wf-open-detail" data-id="${esc(item.id)}" data-proto-id="wf-open-${esc(item.id)}"
                ${!open ? "data-screen-withheld" : P.nativeSuite
                  ? `data-native-control="${label}" data-routine-position="${index + 1}"`
                  : `data-screen-label="${label}"`}>
                <span class="list-row-icon">${ui.icon(kindIcon(item.kind), "ico-sm")}</span>
                <span class="list-row-body">
                  <span class="list-row-title">${esc(item.name)}</span>
                  <span class="list-row-sub">${esc(item.schedule)} · ${esc(displayStatus)}</span>
                </span>
              </button>
              <div class="list-row-end">
                ${showSwitch
                  ? ui.switchEl({ checked: item.enabled, ariaLabel: `Toggle ${item.name}`, act: "wf-toggle-enable", attrs: { "data-id": item.id, "data-screen-withheld": true }, id: `wf-sw-${item.id}` })
                  : ui.statusDot({ status: statusDotKind(displayStatus), label: displayStatus })}
              </div>
            </div>`;
          }),
        }) : ""}
      </div>
    </div>

    ${wf.filterSheetOpen && P.nativeSuite ? renderNativeWorkflowFilters(wf) : wf.filterSheetOpen ? ui.sheet({
      id: "wf-filter-sheet",
      title: "Filter workflows",
      closeAct: "wf-filter-close",
      scrimAct: "wf-filter-close",
      body: `<div class="prod-stack" style="padding:0">
        <div class="prod-field-label">Type</div>
        <div class="prod-wrap" data-proto-id="wf-filt-types">
          ${["All", "Reminders", "Prompts", "Workflows", "Schedules"].map((t) => ui.chip({
            label: t === "All" ? "All types" : t,
            active: wf.filterType === t,
            act: "wf-filt-set",
            attrs: { "data-which": "filterType", "data-val": t },
            id: `wf-ft-${t.toLowerCase()}`,
          })).join("")}
        </div>
        <div class="prod-field-label">Status</div>
        <div class="prod-wrap" data-proto-id="wf-filt-status">
          ${["All", "Active", "Inactive", "Removed"].map((st) => ui.chip({
            label: st,
            active: wf.filterStatus === st,
            act: "wf-filt-set",
            attrs: { "data-which": "filterStatus", "data-val": st },
            id: `wf-fs-${st.toLowerCase()}`,
          })).join("")}
        </div>
      </div>`,
      actions: [
        ui.button({ label: "Refresh list", variant: "secondary", icon: "refresh", act: "wf-refresh", id: "wf-filt-refresh" }),
        ui.button({ label: "Done", act: "wf-filter-close", id: "wf-filt-done" }),
      ].join(""),
    }) : ""}
  </div>`;
}

P.registerDomain("notes-workflows", {
  state: () => ({
    nt: initialNotesState(),
    wf: initialWorkflowsState(),
  }),

  views: {
    Notes: (S) => renderNotesView(S),
    Workflows: (S) => renderWorkflowsView(S),
  },

  slots: {
    "home/card:WorkflowsCard": (S) => {
      if (S.scenario === "empty") return "";
      const enabled = S.wf.items.filter((i) => i.enabled && i.status !== "Removed");
      if (enabled.length === 0) return "";
      const firstTwo = enabled.slice(0, 2);
      const more = Math.max(0, enabled.length - 2);
      const freshLabels = { NotCurrent: "Not current", Stale: "Stale", SomeUnavailable: "Some unavailable" };
      const fresh = freshLabels[S.wf.freshness];
      const meta = fresh
        ? { text: fresh, tone: "warn" }
        : more > 0
          ? { text: `+${more}`, tone: "quiet" }
          : null;
      return ui.homeCard({
        iconLabel: "Workflows",
        iconHtml: ui.icon("workflows", "home-card-ico"),
        act: "nav",
        attrs: { "data-view": "Workflows" },
        id: "home-card-workflows",
        body: ui.homeCardLines({ lines: firstTwo.map((w) => ({ title: w.name, detail: "" })), meta }),
      });
    },
    "home/card:BriefOfToday": (S) => {
      if (S.scenario === "empty") return "";
      const latest = S.wf.digests.results.find((row) => row.outcome !== "Missed");
      if (!latest) return "";
      const failed = latest.outcome === "RunFailed";
      const status = `${failed ? "Failed" : latest.outcome === "Missed" ? "Missed" : "Ran"} ${latest.shortAt}`;
      const body = ui.homeCardLines({
        lines: [{ title: "Latest brief", detail: "" }],
        meta: { text: status, tone: failed ? "strong" : "quiet" },
      }) + `<span class="home-card-text">
        <span class="home-brief-summary">${esc(latest.summary || "Didn't run")}</span>
      </span>`;
      return ui.homeCard({
        iconLabel: "Workflows",
        iconHtml: ui.icon("fileText", "home-card-ico"),
        cls: "brief",
        act: "wf-open-latest-brief",
        id: "home-card-brief",
        body,
      });
    },
  },

  actions: {
    /* Notes actions */
    "note-search-open": (S) => { S.nt.searchOpen = true; },
    "note-search-clear": (S) => { S.nt.searchQuery = ""; },
    "note-search-close": (S) => { closeNoteSearch(S.nt); },
    "note-layout-toggle": (S) => { S.nt.grid = !S.nt.grid; S.nt.optionsOpen = false; },
    "note-set-folder": (S, el) => { S.nt.folder = el.dataset.folder || "All"; },
    "note-options-toggle": (S) => { S.nt.optionsOpen = !S.nt.optionsOpen; },
    "note-sub-trash": (S) => { S.nt.subview = "Trash"; S.nt.optionsOpen = false; },
    "note-sub-prev": (S) => { S.nt.subview = "Previous"; S.nt.optionsOpen = false; S.nt.openPrevId = null; },
    "note-sub-list": (S) => { S.nt.subview = "List"; S.nt.openPrevId = null; },
    "note-prev-open": (S, el) => { S.nt.openPrevId = el.dataset.id; },
    "note-prev-back": (S) => { S.nt.openPrevId = null; },
    "note-folder-add-open": (S) => {
      if (P.nativeSuite && S.nt.folders.length >= 100) return;
      S.nt.folderForm = { mode: "add", value: "", ...(P.nativeSuite && { visit: ++folderVisit }) };
      S.nt.optionsOpen = false;
    },
    "note-folder-cancel": (S) => { S.nt.folderForm = null; },
    "note-folder-save": (S, _el, ctx) => {
      const draft = S.nt.folderForm && S.nt.folderForm.value.trim();
      const name = P.nativeSuite && draft ? draft.replace(/\s+/g, " ") : draft;
      if (!name) return;
      if (P.nativeSuite && (name.length > 40 || S.nt.folders.length >= 100 || name.includes("\0"))) {
        ctx.showToast("Use a folder name of 1–40 characters");
        return;
      }
      if (!S.nt.folders.includes(name)) S.nt.folders = [...S.nt.folders, name];
      S.nt.folder = name;
      S.nt.folderForm = null;
      ctx.showToast(`Created folder "${name}"`);
    },
    "note-sel-enter": (S) => { S.nt.selectMode = true; S.nt.selectedIds = []; S.nt.optionsOpen = false; },
    "note-sel-exit": (S) => { S.nt.selectMode = false; S.nt.selectedIds = []; },
    "note-sel-toggle": (S, el) => {
      const id = el.dataset.id;
      S.nt.selectedIds = S.nt.selectedIds.includes(id) ? S.nt.selectedIds.filter((x) => x !== id) : [...S.nt.selectedIds, id];
    },
    "note-sel-delete": (S, _el, ctx) => {
      const ids = [...S.nt.selectedIds];
      if (!ids.length) return;
      ctx.openConfirm({
        id: "note-bulk-del-confirm",
        title: ids.length === 1 ? "Delete this note?" : `Delete ${ids.length} notes?`,
        description: "Moved to Recently deleted.",
        confirmLabel: "Delete",
        danger: true,
        onConfirm: () => {
          const moved = S.nt.notes.filter((n) => ids.includes(n.id));
          S.nt.notes = S.nt.notes.filter((n) => !ids.includes(n.id));
          S.nt.trash = [...moved.map((m) => ({ ...m, deletedOn: "Deleted just now" })), ...S.nt.trash];
          S.nt.selectMode = false;
          S.nt.selectedIds = [];
          ctx.showToast(`Deleted ${moved.length} note(s)`);
        },
      });
      return false;
    },
    "note-new": (S) => newTextNote(S.nt),
    "note-open": (S, el) => { S.nt.openNoteId = el.dataset.id; S.nt.editorPanel = null; S.nt.voicePlaying = false; },
    "note-close": (S) => { closeNote(S.nt); },
    "note-more-toggle": (S) => { S.nt.editorPanel = S.nt.editorPanel ? null : "options"; },
    "note-dictation-cancel": (S) => closeNotePanel(S.nt),
    "note-dictation-next": (S, el) => {
      const nt = S.nt;
      if (S.view !== "Notes" || nt.editorPanel !== el.dataset.stage) return;
      const note = nt.notes.find(n => n.id === el.dataset.id);
      const current = noteDictationVisit(S, note);
      if (!current) return;
      if (nt.editorPanel === "dictate-review") {
        const separator = note.body && !note.body.endsWith("\n") ? "\n" : "";
        note.body = (note.body || "") + separator + sampleNoteWords;
        note.updated = "Just now";
        closeNotePanel(nt);
      } else {
        nt.dictationCurrent = current;
        nt.editorPanel = { options: "dictate-ready", "dictate-ready": "dictate-listening", "dictate-listening": "dictate-review" }[nt.editorPanel] ?? null;
      }
    },
    "note-move-open": (S) => { if (P.nativeSuite && S.nt.openNoteId) S.nt.editorPanel = "move"; },
    "note-move-close": (S) => { S.nt.editorPanel = null; },
    "note-pin": (S, el, ctx) => {
      const n = S.nt.notes.find((x) => x.id === el.dataset.id);
      if (n) {
        if (P.nativeSuite && !n.pinned && n.type === "text" && !n.title.trim() && !n.body.trim()) n.title = "New note";
        n.pinned = !n.pinned;
        ctx.showToast(n.pinned ? "Pinned note" : "Unpinned note");
      }
      S.nt.editorPanel = null;
    },
    "note-move-folder": (S, el, ctx) => {
      const n = S.nt.notes.find((x) => x.id === el.dataset.id);
      if (n) { n.folder = el.dataset.folder; ctx.showToast(`Moved to ${n.folder}`); }
      S.nt.editorPanel = null;
    },
    "note-share": (S, el, ctx) => {
      const n = S.nt.notes.find((x) => x.id === el.dataset.id);
      S.nt.editorPanel = null;
      ctx.openShare({
        title: "Share note",
        summary: n ? n.title : "Note",
        destinations: [
          { id: "inbox", label: "Email", icon: "inbox" },
          { id: "messages", label: "Share", icon: "share" },
          { id: "copy", label: "Copy text", icon: "copy" },
          { id: "files", label: "Save file", icon: "files" },
        ],
      });
      return false;
    },
    "note-checklist-add": (S, el) => {
      const n = S.nt.notes.find(note => note.id === el.dataset.id && note.id === S.nt.openNoteId);
      if (!n || !P.nativeSuite || !["text", "checklist"].includes(n.type)) return;
      const newItem = text => ({ id: `ci-native-${++checklistSerial}`, text, done: false });
      if (n.items?.length) n.items.push(newItem(""));
      else {
        const lines = (n.body || "").split(/\r?\n/).map(line => line.trim().replace(/^[-*•]+/, "").trim()).filter(Boolean);
        n.items = (lines.length ? lines : [""]).map(newItem);
        n.body = "";
        n.type = "checklist";
      }
      n.updated = "Just now";
    },
    "note-tint": (S, el) => {
      const n = S.nt.notes.find(note => note.id === el.dataset.id && note.id === S.nt.openNoteId);
      if (n && P.nativeSuite && Object.hasOwn(noteTints, el.dataset.tint)) n.tint = el.dataset.tint;
    },
    "note-toggle-format": (S, el) => {
      const n = S.nt.notes.find((x) => x.id === el.dataset.id);
      if (!n) return;
      if (n.type === "text") {
        n.type = "checklist";
        n.items = (n.body || "").split("\n").filter(Boolean).map((line, i) => ({ id: `ci-${Date.now()}-${i}`, text: line, done: false }));
      } else if (n.type === "checklist") {
        n.type = "text";
        n.body = n.items.map((i) => i.text).join("\n");
      }
    },
    "note-ci-toggle": (S, el) => {
      const n = S.nt.notes.find((x) => x.id === el.dataset.note);
      const it = n && n.items && n.items.find((i) => i.id === el.dataset.item);
      if (it) it.done = !it.done;
    },
    "note-ci-rm": (S, el) => {
      const n = S.nt.notes.find((x) => x.id === el.dataset.note);
      if (n && n.items) {
        n.items = n.items.filter((i) => i.id !== el.dataset.item);
        if (P.nativeSuite && !n.items.length) { n.type = "text"; n.body = n.body || ""; }
      }
    },
    "note-ci-add": (S, el) => {
      const text = S.nt.newItemText.trim();
      const n = S.nt.notes.find((x) => x.id === (el.dataset.note || S.nt.openNoteId));
      if (!text || !n || !n.items) return;
      n.items = [...n.items, { id: `ci-${Date.now()}`, text, done: false }];
      S.nt.newItemText = "";
    },
    "note-delete": (S, el, ctx) => {
      const snap = S.nt.notes.find((x) => x.id === el.dataset.id);
      if (!snap) return;
      S.nt.notes = S.nt.notes.filter((x) => x.id !== snap.id);
      S.nt.trash = [{ ...snap, deletedOn: "Deleted just now" }, ...S.nt.trash];
      S.nt.openNoteId = null;
      S.nt.editorPanel = null;
      ctx.showToast(`Moved "${snap.title || "Note"}" to Trash`, "Undo", () => {
        S.nt.trash = S.nt.trash.filter((x) => x.id !== snap.id);
        S.nt.notes = [snap, ...S.nt.notes];
      });
    },
    "note-ask-alpha": (S, el, ctx) => {
      const n = S.nt.notes.find((x) => x.id === el.dataset.id);
      S.assistantDetent = "Sheet";
      ctx.showToast(`Staged "${n ? n.title : "note"}" in Ask Alpha`);
    },
    "note-resolve-conflict": (S, el, ctx) => {
      const n = S.nt.notes.find((x) => x.id === el.dataset.id);
      if (n) n.conflict = false;
      ctx.showToast("Conflict resolved");
    },
    "note-prop-accept": (S, _el, ctx) => {
      const p = S.nt.proposal;
      const n = S.nt.notes.find((x) => x.id === p.noteId);
      if (n) n.body = n.body.replace(p.removed, p.added);
      p.status = "Accepted";
      ctx.showToast("Applied Alpha's edit");
    },
    "note-prop-decline": (S, _el, ctx) => { S.nt.proposal.status = "Declined"; ctx.showToast("Declined proposed edit"); },
    "note-voice-play": (S) => { S.nt.voicePlaying = !S.nt.voicePlaying; },
    "note-gen-transcript": (S, el) => { S.nt.transcriptReviewNoteId = el.dataset.id; },
    "note-tx-cancel": (S) => { S.nt.transcriptReviewNoteId = null; },
    "note-tx-accept": (S, el, ctx) => {
      const n = S.nt.notes.find((x) => x.id === el.dataset.id);
      if (n) {
        n.transcriptState = "Ready";
        n.transcript = "Make sure the morning digest card stays separate from the workflows card on Home, and keep one-tap Ask Alpha follow-ups.";
      }
      S.nt.transcriptReviewNoteId = null;
      ctx.showToast("Transcript added to note");
    },
    "note-visit-link": (_S, _el, ctx) => { ctx.navTo("Browser"); },
    "note-remove-source": (S, el, ctx) => {
      const n = S.nt.notes.find((x) => x.id === el.dataset.id);
      if (!n) return;
      ctx.openConfirm({
        id: "note-rm-src-confirm",
        title: "Remove web source?",
        description: "The clipped excerpts will stay as a regular text note.",
        confirmLabel: "Remove",
        danger: true,
        onConfirm: () => {
          n.type = "text";
          n.body = n.excerpts.join("\n\n");
          ctx.showToast("Web source removed");
        },
      });
      return false;
    },
    "note-rec-start": (S) => {
      S.nt.subview = "Recording";
      S.nt.recorder = { status: "Recording", elapsedSec: 0, discardConfirm: false };
    },
    "note-rec-pause": (S) => { S.nt.recorder.status = "Paused"; },
    "note-rec-resume": (S) => { S.nt.recorder.status = "Recording"; },
    "note-rec-ask-discard": (S) => { S.nt.recorder.discardConfirm = true; },
    "note-rec-keep": (S) => { S.nt.recorder.discardConfirm = false; },
    "note-rec-discard": (S, _el, ctx) => { S.nt.subview = "List"; ctx.showToast("Recording discarded"); },
    "note-rec-save": (S, _el, ctx) => {
      const id = `note-v-${Date.now()}`;
      S.nt.notes = [{
        id, type: "voice", title: "Voice Note · Dec 9", durationSec: Math.max(4, S.nt.recorder.elapsedSec),
        transcriptState: "None", transcript: "", folder: S.nt.folder === "All" ? "Ideas" : S.nt.folder, pinned: false, updated: "Just now",
      }, ...S.nt.notes];
      S.nt.subview = "List";
      S.nt.openNoteId = id;
      ctx.showToast("Saved voice note");
    },
    "note-trash-recover": (S, el, ctx) => {
      const t = S.nt.trash.find((x) => x.id === el.dataset.id);
      if (!t) return;
      S.nt.trash = S.nt.trash.filter((x) => x.id !== t.id);
      S.nt.notes = [{ ...t, updated: "Recovered" }, ...S.nt.notes];
      ctx.showToast(`Recovered "${t.title}"`);
    },
    "note-trash-purge": (S, el, ctx) => {
      S.nt.trash = S.nt.trash.filter((x) => x.id !== el.dataset.id);
      ctx.showToast("Deleted permanently");
    },
    "note-trash-empty": (S, _el, ctx) => {
      ctx.openConfirm({
        id: "note-trash-empty-confirm",
        title: "Delete all?",
        description: "Permanent. Notes in Recently deleted cannot be recovered.",
        confirmLabel: "Delete all",
        danger: true,
        onConfirm: () => { S.nt.trash = []; ctx.showToast("Emptied Recently deleted"); },
      });
      return false;
    },
    "note-trash-rec-decide": (S, el, ctx) => {
      const t = S.nt.trash.find((x) => x.id === el.dataset.id);
      if (t) t.recordingNeedsReview = false;
      ctx.showToast(el.dataset.op === "delete" ? "Recording deleted" : "Kept recording");
    },
    "note-draft-reopen": (S) => {
      const d = S.nt.unsavedDraft;
      if (!d) return;
      const id = `note-d-${Date.now()}`;
      S.nt.notes = [{ id, type: "text", title: d.title, body: d.body, folder: "Work", pinned: false, updated: "Draft", conflict: false }, ...S.nt.notes];
      S.nt.unsavedDraft = null;
      S.nt.openNoteId = id;
    },
    "note-draft-discard": (S, _el, ctx) => { S.nt.unsavedDraft = null; ctx.showToast("Draft discarded"); },
    "note-retry": (S, _el, ctx) => {
      if (!S.nt.loadError || S.scenario === "list-recovery" && !S.retryOwner?.()) return false;
      S.nt.loadError = false;
      ctx.showToast("Reloaded notes");
    },

    /* Workflows actions */
    "wf-back-list": (S) => { S.wf.screen = "List"; S.wf.selectedId = null; S.wf.selectedRunId = null; S.wf.actionMenuOpen = false; S.wf.renaming = false; S.wf.confirmRunId = null; },
    "wf-open-add": (S) => { S.wf.screen = "Add"; S.wf.addMoreOpen = false; },
    "wf-add-more": (S) => { S.wf.addMoreOpen = !S.wf.addMoreOpen; },
    "wf-filter-open": (S) => {
      if (P.nativeSuite) S.wf.filterDraft = { type: S.wf.filterType, status: S.wf.filterStatus };
      S.wf.filterSheetOpen = true;
    },
    "wf-filter-close": (S) => { S.wf.filterSheetOpen = false; S.wf.filterDraft = null; },
    "wf-clear-search": (S) => { S.wf.searchQuery = ""; },
    "wf-pick-filter": (S, el) => {
      const pick = S.wf.filterDraft;
      if (!pick || !S.wf.filterSheetOpen) return;
      const { which, val } = el.dataset;
      if (which === "type" && Object.hasOwn(WORKFLOW_FILTERS, val)) pick.type = val;
      if (which === "status" && showWorkflowStatus(pick.type) && WORKFLOW_STATUS.includes(val)) pick.status = val;
    },
    "wf-apply-filters": (S) => {
      const wf = S.wf;
      if (!wf.filterSheetOpen || !wf.filterDraft) return;
      wf.filterType = wf.filterDraft.type;
      wf.filterStatus = wf.filterDraft.status;
      wf.filterDraft = null;
      wf.filterSheetOpen = false;
    },
    "wf-add-auto": (S) => startNativeWorkflow(S, false),
    "wf-add-digest": (S) => startNativeWorkflow(S, true),
    "wf-close-editor": (S, el) => {
      if (!workflowDraftAt(S, el)) return;
      S.wf.nativeEditor = null;
      S.wf.screen = "List";
    },
    "wf-editor-preset": (S, el) => {
      const draft = workflowDraftAt(S, el);
      const preset = el.dataset.preset;
      if (!draft || draft.preset === preset || !schedulePresets.includes(preset)) return;
      S.wf.nativeEditor = { ...draft, preset, revision: ++workflowRevision };
    },
    "wf-review": (S, el, ctx) => {
      const draft = workflowDraftAt(S, el);
      if (!draft || !canReviewWorkflow(S) || S.confirmDialog) return;
      ctx.openConfirm({
        id: "wf-editor-review",
        title: "Save this workflow?",
        description: `${draft.name.trim()} · ${workflowSchedule(draft)} · Starts turned off. ${draft.instructions}`,
        confirmLabel: "Save",
        onConfirm: () => {
          if (S.wf.nativeEditor !== draft || !canReviewWorkflow(S)) {
            ctx.showToast("This draft changed. Review it again.");
            return;
          }
          S.wf.items.unshift({
            id: `wf-native-${draft.revision}`, kind: "Prompt", name: draft.name.trim(),
            description: draft.instructions, instructions: draft.instructions, schedule: workflowSchedule(draft),
            status: "Paused", enabled: false, steps: [], runs: [],
          });
          S.wf.nativeEditor = null;
          S.wf.screen = "List";
          ctx.showToast("Workflow saved. It’s turned off.");
        },
      });
      return false;
    },
    "wf-filt-set": (S, el) => { S.wf[el.dataset.which] = el.dataset.val; },
    "wf-refresh": (_S, _el, ctx) => { ctx.showToast("Workflows refreshed"); },
    "wf-retry": (S, _el, ctx) => { S.wf.loadError = false; ctx.showToast("Reloaded workflows"); },
    "wf-open-detail": (S, el) => { S.wf.selectedId = el.dataset.id; S.wf.screen = "Detail"; S.wf.actionMenuOpen = false; S.wf.renaming = false; S.wf.confirmRunId = null; },
    "wf-open-run": (S, el) => { S.wf.selectedId = el.dataset.id; S.wf.selectedRunId = el.dataset.run; S.wf.screen = "RunDetail"; S.wf.runDetailsExpanded = true; },
    "wf-run-back": (S) => { S.wf.screen = "Detail"; S.wf.selectedRunId = null; },
    "wf-toggle-enable": (S, el, ctx) => {
      const item = S.wf.items.find((i) => i.id === el.dataset.id);
      if (!item) return;
      // Turning a scheduled workflow ON requires review per spec!
      if (!item.enabled && item.schedule !== "Manual") {
        ctx.openConfirm({
          id: "wf-sched-on-confirm",
          title: `Turn on "${item.name}"?`,
          description: "Keep this phone on. Android may delay scheduled runs.",
          confirmLabel: "Turn on",
          onConfirm: () => { item.enabled = true; item.status = "Active"; if (item.kind === "Workflow") item.version++; ctx.showToast(`Turned on ${item.name}`); },
        });
        return false;
      }
      if (item.kind === "Workflow") item.version++;
      item.enabled = !item.enabled;
      item.status = item.enabled ? "Active" : "Paused";
      ctx.showToast(item.enabled ? `Turned on ${item.name}` : `Paused ${item.name}`);
    },
    "wf-det-menu-toggle": (S) => { S.wf.actionMenuOpen = !S.wf.actionMenuOpen; },
    "wf-det-rename-open": (S, el) => {
      const item = S.wf.items.find((i) => i.id === el.dataset.id);
      S.wf.renaming = true;
      S.wf.renameInput = item ? item.name : "";
      S.wf.actionMenuOpen = false;
    },
    "wf-rename-cancel": (S) => { S.wf.renaming = false; },
    "wf-rename-save": (S, _el, ctx) => {
      const item = S.wf.items.find((i) => i.id === S.wf.selectedId);
      const next = S.wf.renameInput.trim();
      if (!item || !next) return;
      ctx.openConfirm({
        id: "wf-rename-confirm",
        title: `Rename to "${next}"?`,
        description: "The workflow's history will be preserved.",
        confirmLabel: "Rename",
        onConfirm: () => { if (item.kind === "Workflow" && item.name !== next) item.version++; item.name = next; S.wf.renaming = false; ctx.showToast("Workflow renamed"); },
      });
      return false;
    },
    "wf-det-remove": (S, el, ctx) => {
      const item = S.wf.items.find((i) => i.id === el.dataset.id);
      S.wf.actionMenuOpen = false;
      if (!item) return;
      ctx.openConfirm({
        id: "wf-remove-confirm",
        title: `Remove "${item.name}"?`,
        description: "It will stop running and move to Removed workflows.",
        confirmLabel: "Remove",
        danger: true,
        onConfirm: () => { if (item.kind === "Workflow") item.version++; item.status = "Removed"; item.enabled = false; ctx.showToast("Workflow removed"); },
      });
      return false;
    },
    "wf-det-restore": (S, el, ctx) => {
      const item = S.wf.items.find((i) => i.id === el.dataset.id);
      S.wf.actionMenuOpen = false;
      if (item) { if (item.kind === "Workflow") item.version++; item.status = "Paused"; item.enabled = false; ctx.showToast("Workflow restored (turned off)"); }
    },
    "wf-stop-run": (S, el, ctx) => {
      const item = S.wf.items.find((row) => row.id === S.wf.selectedId);
      const run = activeWorkflowRun(item);
      if (!run || S.wf.screen !== "Detail" || item.id !== el.dataset.id || run.id !== el.dataset.run) return;
      if (S.scenario === "signed-out" || S.wf.freshness !== "UpToDate" || S.wf.loadError) {
        ctx.showToast("Stop unconfirmed. You can try again.");
        return;
      }
      run.status = "Stopped";
      for (const approval of [run.approval, run.deviceApproval]) {
        if (approval?.status === "Pending") approval.status = "Cancelled";
      }
      run.logs.push({ at: "Just now", text: "Run cancelled" });
      item.lastDispatch = "Run stopped";
      S.wf.confirmRunId = null;
    },
    "wf-run-ask-confirm": (S, el) => { S.wf.confirmRunId = el.dataset.id; },
    "wf-run-cancel": (S) => { S.wf.confirmRunId = null; },
    "wf-run-confirm": (S, el, ctx) => {
      const item = S.wf.items.find((i) => i.id === el.dataset.id);
      if (!item || S.wf.confirmRunId !== item.id || activeWorkflowRun(item)) return;
      S.wf.confirmRunId = null;
      const runId = `run-${Date.now()}`;
      item.runs = [{
        id: runId, title: item.name, status: "Finished", at: "Just now", version: `v${item.version ?? 5}`,
        output: `Completed ${item.name} cleanly with zero errors.`,
        logs: [{ at: "09:48:12", text: "Run started" }, { at: "09:48:14", text: "Run finished" }],
        approval: null, deviceApproval: null,
      }, ...(item.runs || [])];
      item.lastDispatch = "The agent ran it.";
      ctx.showToast(`Ran ${item.name}`);
    },
    "wf-recap-toggle": (S, _el, ctx) => {
      if (!S.wf.recapGranted) {
        ctx.openConfirm({
          id: "wf-recap-confirm",
          title: "Allow Phone Messages?",
          description: "Grant this automation read access to Phone Messages for 30 days.",
          confirmLabel: "Allow",
          onConfirm: () => { S.wf.recapGranted = true; ctx.showToast("Allowed Phone Messages for 30 days"); },
        });
        return false;
      }
      S.wf.recapGranted = false;
      ctx.showToast("Stopped Phone Messages recap");
    },
    "wf-appr-decide": (S, el, ctx) => {
      const item = S.wf.items.find((i) => i.id === S.wf.selectedId);
      const run = item && item.runs.find((r) => r.id === el.dataset.run);
      if (!run) return;
      const target = run[el.dataset.which];
      if (target?.status !== "Pending" || run.status === "Stopped") return;
      target.status = el.dataset.val;
      const stillPending = (run.approval && run.approval.status === "Pending") || (run.deviceApproval && run.deviceApproval.status === "Pending");
      if (!stillPending) run.status = el.dataset.val === "Approved" ? "Finished" : "Stopped";
      ctx.showToast(el.dataset.val === "Approved" ? "Approved workflow step" : "Denied workflow step");
    },
    "wf-run-toggle-details": (S) => { S.wf.runDetailsExpanded = !S.wf.runDetailsExpanded; },
    "wf-run-ask": (S, _el, ctx) => { S.assistantDetent = "Sheet"; ctx.showToast("Staged run output in Ask Alpha"); },
    "wf-run-read": (S, _el, ctx) => { S.wf.readingAloud = !S.wf.readingAloud; ctx.showToast(S.wf.readingAloud ? "Reading output aloud" : "Stopped reading"); },

    /* Workflow Builder */
    "wf-start-builder": (S) => {
      if (S.wf.screen === "Add" && !builderProblem(S)) openBuilder(S.wf);
    },
    "wf-edit-steps": (S, el) => {
      const item = S.wf.items.find((row) => row.id === el.dataset.id);
      if (canEditSteps(S, item) && String(item.version) === el.dataset.version) openBuilder(S.wf, item);
    },
    "wf-builder-cancel": (S) => leaveBuilder(S.wf),
    "wf-bld-open": (S, el) => { S.wf.builderPicker = el.dataset.protoId; },
    "wf-bld-close": (S) => { S.wf.builderPicker = null; },
    "wf-bld-pick": chooseBuilderOption,
    "wf-bld-discard": (S) => {
      const wf = S.wf;
      if (!wf.builder || wf.builder.blocked) return;
      if (!wf.builder.discarding) {
        wf.builder = { ...wf.builder, discarding: true };
        return;
      }
      wf.keptDraft = null;
      leaveBuilder(wf);
    },
    "wf-bld-calendars": (S) => {
      const b = S.wf.builder;
      if (b?.newOp === "Calendar" && !b.range && !S.cal.accessDenied && !S.cal.loadFailed) {
        updateBuilder(S, { range: { mode: rangeModes[0], count: "1", from: "", until: "", calendar: "" } });
      }
    },
    "wf-bld-clear": (S, el) => {
      const b = S.wf.builder;
      const key = el.dataset.field;
      if (b?.range?.mode === rangeModes[0] && el.dataset.nativeVisit === String(b.revision) && ["from", "until"].includes(key)) {
        updateBuilder(S, { range: { ...b.range, [key]: "" } });
      }
    },
    "wf-bld-add-step": (S) => {
      const b = S.wf.builder;
      if (!b?.steps || b.steps.length >= 32 || !STEP_OPS.includes(b.newOp)) return;
      const detail = stepDetail(S, b);
      if (!detail) return;
      const input = builderChoices(b).find(field => field.id === "wf-bld-source");
      const step = { op: b.newOp, detail: input ? `${input.value} · ${detail}` : detail };
      updateBuilder(S, { steps: [...b.steps, step], newText: "", range: undefined });
    },
    "wf-bld-rm-step": (S) => {
      if (S.wf.builder?.steps?.length) updateBuilder(S, { steps: S.wf.builder.steps.slice(0, -1) });
    },
    "wf-bld-sched": (S, el) => {
      if (builderPresets.includes(el.dataset.val)) updateBuilder(S, { schedule: el.dataset.val });
    },
    "wf-bld-day": (S, el) => {
      const b = S.wf.builder;
      const day = el.dataset.day;
      if (b?.schedule === "Custom" && builderDays.includes(day)) {
        updateBuilder(S, { days: builderDays.filter((d) => b.days.includes(d) !== (d === day)) });
      }
    },
    "wf-bld-review": (S, _el, ctx) => {
      const wf = S.wf;
      const b = wf.builder;
      if (!canReviewBuilder(S, b)) return;
      const name = b.name.trim();
      const preset = b.schedule === "Custom" ? b.days.join(", ") : b.schedule;
      const schedule = preset === "Manual" ? "Manual" : `${preset} · ${b.time}`;
      const notice = b.target ? "This updates the existing workflow. It will be off after saving." : "It starts turned off.";
      ctx.openConfirm({
        id: "wf-bld-save-confirm",
        title: `Save "${name}"?`,
        description: `${schedule === "Manual" ? "Runs only when you start it" : schedule}. ${notice}`,
        confirmLabel: b.target ? "Save workflow" : "Save",
        confirmId: "wf-bld-submit",
        onConfirm: () => {
          if (S.wf !== wf || !canReviewBuilder(S, b)) return;
          const fields = {
            name, schedule, timing: { schedule: b.schedule, time: b.time, days: b.days },
            status: "Paused", enabled: false, steps: b.steps,
          };
          if (b.target) {
            const item = wf.items.find((row) => row.id === b.target.id);
            Object.assign(item, fields, { version: item.version + 1 });
          } else {
            wf.items = [{
              id: `wf-${Date.now()}`, version: 1, kind: "Workflow", ...fields,
              description: `${b.steps.length}-step workflow created on device.`, runs: [],
            }, ...wf.items];
          }
          wf.keptDraft = null;
          leaveBuilder(wf);
          if (!b.target) wf.screen = "List";
          ctx.showToast("Saved workflow (turned off)");
        },
      });
      return false;
    },
    "wf-desc-open": (S) => { S.wf.describeOpen = true; S.wf.describeInput = ""; S.wf.describeDraftSteps = null; },
    "wf-desc-close": (S) => { S.wf.describeOpen = false; },
    "wf-desc-generate": (S) => {
      S.wf.describeDraftSteps = [
        { op: "Calendar", detail: "Read today's meetings" },
        { op: "Draft with Alpha", detail: S.wf.describeInput.trim() },
        { op: "Save a note", detail: "Save summary in Work folder" },
      ];
    },
    "wf-desc-discard": (S) => { S.wf.describeDraftSteps = null; },
    "wf-desc-use": (S, _el, ctx) => {
      if (S.wf.builder && S.wf.describeDraftSteps) {
        const name = S.wf.builder.name.trim() ? S.wf.builder.name : "Alpha Drafted Workflow";
        updateBuilder(S, { steps: [...S.wf.describeDraftSteps], name });
      }
      S.wf.describeOpen = false;
      S.wf.describeDraftSteps = null;
      ctx.showToast("Applied drafted steps");
    },

    /* Scheduled Digests */
    "wf-open-digests": (S) => { S.wf.screen = "Digests"; S.wf.digests.selectedResultId = null; },
    "wf-open-latest-brief": (S, _el, ctx) => {
      const latest = S.wf.digests.results.find((row) => row.outcome !== "Missed");
      S.wf.screen = latest ? "DigestResult" : "Digests";
      S.wf.digests.selectedResultId = latest ? latest.id : null;
      ctx.navTo("Workflows");
    },
    "wf-dig-back": (S) => { S.wf.screen = "Digests"; S.wf.digests.selectedResultId = null; },
    "wf-dig-bg-toggle": (S) => { S.wf.digests.backgroundChecks = !S.wf.digests.backgroundChecks; },
    "wf-dig-enable-notif": (S, _el, ctx) => { S.wf.digests.notificationsEnabled = true; ctx.showToast("Digest notifications enabled"); },
    "wf-dig-select": (S, el) => {
      const dg = S.wf.digests;
      if (dg.selectedScheduleId !== el.dataset.id) dg.editor = null;
      dg.selectedScheduleId = el.dataset.id;
    },
    "wf-dig-new": (S) => { S.wf.digests.editor = { template: "Morning", time: "07:30", sourceId: "src-1" }; },
    "wf-dig-ed-set": (S, el) => { if (S.wf.digests.editor) S.wf.digests.editor[el.dataset.field] = el.dataset.val; },
    "wf-dig-ed-cancel": (S) => { S.wf.digests.editor = null; },
    "wf-dig-ed-review": (S, _el, ctx) => {
      const ed = S.wf.digests.editor;
      if (!ed) return;
      const src = S.wf.digests.sources.find((x) => x.id === ed.sourceId) || S.wf.digests.sources[0];
      ctx.openConfirm({
        id: "wf-dig-save-confirm",
        title: "Schedule a digest?",
        description: `${ed.template} digest at ${ed.time} PST from ${src.label}.`,
        confirmLabel: "Schedule",
        onConfirm: () => {
          S.wf.digests.schedules = [...S.wf.digests.schedules, {
            id: `dig-${Date.now()}`, template: ed.template, localTime: ed.time, timeZone: "PST",
            sourceId: src.id, sourceRevision: src.revision, status: "Active",
          }];
          S.wf.digests.editor = null;
          ctx.showToast("Scheduled digest");
        },
      });
      return false;
    },
    "wf-dig-review-run-now": (S, el, ctx) => {
      const schedule = S.wf.digests.schedules.find((s) => s.id === el.dataset.id);
      const occurrence = schedule && missedDigest(S, schedule);
      if (!occurrence) return;
      ctx.openConfirm({
        id: "wf-dig-run-review",
        title: `Run missed “${schedule.template} digest” now?`,
        description: "Runs missed digest once.",
        cancelId: "wf-dig-missed-cancel",
        confirmId: "wf-dig-missed-confirm",
        confirmLabel: "Run now",
        onConfirm: () => {
          if (missedDigest(S, schedule)?.id !== occurrence.id) return;
          schedule.done = occurrence.id;
          ctx.showToast("Morning digest requested");
        },
      });
      return false;
    },
    "wf-dig-sched-op": (S, el, ctx) => {
      const s = S.wf.digests.schedules.find((x) => x.id === el.dataset.id);
      const op = el.dataset.op;
      if (!s || !["Pause", "Resume", "Remove"].includes(op)) return;
      ctx.openConfirm({
        id: "wf-dig-op-confirm",
        title: `${op} "${s.template} digest"?`,
        description: `${s.localTime} · ${s.timeZone} · ${digestSource(S.wf.digests, s)?.label || "Source unavailable"}`,
        confirmLabel: op,
        danger: op === "Remove",
        onConfirm: () => {
          if (op === "Pause") s.status = "Paused";
          else if (op === "Resume") s.status = "Active";
          else if (op === "Remove") S.wf.digests.schedules = S.wf.digests.schedules.filter((x) => x.id !== s.id);
          ctx.showToast(`${op} complete`);
        },
      });
      return false;
    },
    "wf-dig-open-result": (S, el) => { S.wf.digests.selectedResultId = el.dataset.id; S.wf.screen = "DigestResult"; },
    "wf-dig-ask-alpha": (S, _el, ctx) => { S.assistantDetent = "Sheet"; ctx.showToast("Staged digest excerpt in Ask Alpha"); },
    "wf-dig-retry": (S, _el, ctx) => { S.wf.digests.loadState = "Loaded"; ctx.showToast("Reloaded digests"); },
    "wf-dig-check-save": (S, _el, ctx) => { S.wf.digests.saveState = "Idle"; ctx.showToast("Schedule confirmed"); },
    "wf-dig-discard-save": (S, _el, ctx) => { S.wf.digests.saveState = "Idle"; ctx.showToast("Discarded unconfirmed change"); },

    /* Clock Handoff */
    "wf-open-clock-handoff": (S) => { S.wf.screen = "ClockHandoff"; S.wf.clockDialog.reviewing = false; S.wf.clockDialog.receipt = ""; },
    "wf-clk-mode": (S, el) => { S.wf.clockDialog.action = el.dataset.val; S.wf.clockDialog.reviewing = false; },
    "wf-clk-review": (S) => { S.wf.clockDialog.reviewing = true; },
    "wf-clk-cancel": (S) => { S.wf.clockDialog.reviewing = false; },
    "wf-clk-open": (S, _el, ctx) => { S.wf.clockDialog.reviewing = false; S.wf.clockDialog.receipt = "Opened in Clock"; ctx.navTo("Clock", { tab: "Alarms" }); },
  },

  inputs: {
    "note-search": (S, el) => { S.nt.searchQuery = el.value; },
    "note-folder-name": (S, el) => { if (S.nt.folderForm) S.nt.folderForm.value = el.value; },
    "note-title": (S, el) => {
      const n = S.nt.notes.find((x) => x.id === el.dataset.id);
      if (n) { n.title = el.value; n.updated = "Just now"; }
    },
    "note-body": (S, el) => {
      const n = S.nt.notes.find((x) => x.id === el.dataset.id);
      if (n) { n.body = el.value; n.updated = "Just now"; }
    },
    "note-ci-text": (S, el) => {
      const n = S.nt.notes.find(note => note.id === el.dataset.note && note.id === S.nt.openNoteId);
      const item = n?.items?.find(it => it.id === el.dataset.item);
      if (item && P.nativeSuite) { item.text = el.value; n.updated = "Just now"; }
    },
    "note-new-item": (S, el) => { S.nt.newItemText = el.value; },
    "wf-bld": builderInput,
    "wf-search": (S, el) => { if (P.nativeSuite ? S.wf.filterSheetOpen : S.wf.screen === "List" && !S.wf.filterSheetOpen) S.wf.searchQuery = el.value; },
    "wf-editor": (S, el) => {
      const draft = workflowDraftAt(S, el);
      const field = el.dataset.field;
      if (!draft || !["name", "instructions", "time", "date"].includes(field) || (field === "date" && draft.preset !== "One-time")) return;
      S.wf.nativeEditor = { ...draft, [field]: el.value, revision: ++workflowRevision };
    },
    "wf-desc": (S, el) => { S.wf.describeInput = el.value; },
    "wf-rename": (S, el) => { S.wf.renameInput = el.value; },
    "wf-clk": (S, el) => { S.wf.clockDialog[el.dataset.field] = el.value; },
  },

  changes: {
    "wf-bld": builderInput,
    "wf-bld-choice": chooseBuilderOption,
    "wf-dig-ed": (S, el) => { if (S.wf.digests.editor) S.wf.digests.editor[el.dataset.field] = el.value; },
    "wf-clk": (S, el) => { S.wf.clockDialog[el.dataset.field] = el.value; },
  },

  tick: (S) => {
    if (S.view === "Notes" && S.nt.subview === "Recording" && S.nt.recorder.status === "Recording") {
      S.nt.recorder.elapsedSec += 1;
      return true;
    }
    return false;
  },

  scenarios: {
    happy: (S) => { S.nt = initialNotesState(); S.wf = initialWorkflowsState(); },
    empty: (S) => {
      S.nt = initialNotesState();
      S.nt.notes = [];
      S.nt.trash = [];
      S.wf = initialWorkflowsState();
      S.wf.items = [];
      S.wf.digests.schedules = [];
      S.wf.digests.results = [];
    },
    offline: (S) => {
      S.wf = initialWorkflowsState();
      S.wf.freshness = "NotCurrent";
      S.wf.digests.loadState = "Partial";
    },
    "signed-out": (S) => {
      S.nt = initialNotesState();
      S.wf = initialWorkflowsState();
      S.wf.digests.loadState = "Unavailable";
    },
    "*": (S, name) => {
      if (name === "offline" || name === "list-recovery") {
        S.nt = initialNotesState();
        S.nt.loadError = true;
      } else S.nt.loadError = false;
      S.wf.loadError = false;
      S.wf.freshness = "UpToDate";
      S.wf.digests.loadState = "Loaded";
    },
  },

  onNavigate: (S, nextView, opts) => {
    if (nextView !== "Workflows") S.wf.builderPicker = null;
    if (S.nt.editorPanel?.startsWith("dictate-")) closeNotePanel(S.nt);
    if (P.nativeSuite && nextView === "Notes" && opts?.newNoteTitle && !S.nt.unsavedDraft && S.nt.subview === "List") {
      closeNote(S.nt);
      newTextNote(S.nt, opts.newNoteTitle);
    }
    if (nextView === "Notes" && opts && opts.openNoteId) {
      S.nt.openNoteId = opts.openNoteId;
      if (P.nativeSuite) S.nt.editorPanel = null;
    }
  },

  onBack: (S) => {
    if (S.view === "Notes") {
      if (S.nt.transcriptReviewNoteId) { S.nt.transcriptReviewNoteId = null; return true; }
      if (P.nativeSuite) {
        if (S.nt.editorPanel) { closeNotePanel(S.nt); return true; }
        if (S.nt.openNoteId) { closeNote(S.nt); return true; }
        if (S.nt.optionsOpen) { S.nt.optionsOpen = false; return true; }
        if (S.nt.folderForm) { S.nt.folderForm = null; return true; }
        if (S.nt.searchOpen && S.nt.subview === "List") { closeNoteSearch(S.nt); return true; }
      }
      if (S.nt.openNoteId) { S.nt.openNoteId = null; S.nt.editorPanel = null; return true; }
      if (S.nt.selectMode) { S.nt.selectMode = false; S.nt.selectedIds = []; return true; }
      if (S.nt.subview !== "List") { S.nt.subview = "List"; return true; }
    }
    if (S.view === "Workflows") {
      if (S.wf.filterSheetOpen) { S.wf.filterSheetOpen = false; S.wf.filterDraft = null; return true; }
      if (S.wf.screen === "NativeEditor") { S.wf.nativeEditor = null; S.wf.screen = "List"; return true; }
      if (S.wf.describeOpen) { S.wf.describeOpen = false; return true; }
      if (S.wf.builderPicker) { S.wf.builderPicker = null; return true; }
      if (S.wf.screen === "Builder") { leaveBuilder(S.wf); return true; }
      if (S.wf.screen === "DigestResult") { S.wf.screen = "Digests"; S.wf.digests.selectedResultId = null; return true; }
      if (S.wf.screen === "RunDetail") { S.wf.screen = "Detail"; S.wf.selectedRunId = null; return true; }
      if (S.wf.screen !== "List") { S.wf.screen = "List"; S.wf.selectedId = null; return true; }
    }
    return false;
  },
});
})();
