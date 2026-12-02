(() => {
const P = (window.AlphaProto = window.AlphaProto || {});
const BUILTIN_APPS = [
  { id: "Phone", label: "Phone", icon: "phone", onHome: true, waiting: "1 missed" },
  { id: "Messages", label: "Messages", icon: "messages", onHome: true, waiting: "2 unread" },
  { id: "Inbox", label: "Inbox", icon: "inbox", onHome: true, waiting: "3 unread" },
  { id: "Calendar", label: "Calendar", icon: "calendar", onHome: true },
  { id: "Browser", label: "Browser", icon: "browser", onHome: true },
  { id: "Camera", label: "Camera", icon: "camera", onHome: true },
  { id: "Photos", label: "Photos", icon: "photos", onHome: true },
  { id: "Notes", label: "Notes", icon: "notes", onHome: true },
  { id: "Clock", label: "Clock", icon: "clock", onHome: true },
  { id: "Reminders", label: "Reminders", icon: "reminders", onHome: true },
  { id: "Contacts", label: "Contacts", icon: "contacts", onHome: true },
  { id: "Files", label: "Files", icon: "files", onHome: true },
  { id: "Maps", label: "Maps", icon: "maps", onHome: true },
  { id: "Workflows", label: "Workflows", icon: "workflows", onHome: true },
  { id: "Wallet", label: "Wallet", icon: "wallet", onHome: true },
  { id: "Settings", label: "Settings", icon: "settings", onHome: true },
  { id: "Telegram", label: "Telegram", icon: "telegram", onHome: false },
  { id: "Slack", label: "Slack", icon: "slack", onHome: false },
];

const INSTALLED_APPS = [
  { id: "app:firefox", label: "Firefox", packageName: "org.mozilla.firefox", icon: "browser", pinned: false },
  { id: "app:spotify", label: "Spotify", packageName: "com.spotify.music", icon: "volume", pinned: false },
  { id: "app:signal", label: "Signal", packageName: "org.thoughtcrime.securesms", icon: "messages", pinned: false },
  { id: "app:protonpass", label: "Proton Pass", packageName: "proton.android.pass", icon: "key", pinned: false },
  { id: "app:obsidian", label: "Obsidian", packageName: "md.obsidian", icon: "notes", profile: "Work", pinned: false },
];

function createInitialState() {
  return {
    theme: "light",
    scenario: "happy",
    view: "Home",
    trail: [],
    homeTiles: BUILTIN_APPS.filter((a) => a.onHome).map((a) => `view:${a.id}`),
    homeEditing: false,
    addHomeOpen: false,
    drawerOpen: false,
    drawerQuery: "",
    drawerCatalog: "ready",
    drawerMenuApp: null,
    shadeOpen: false,
    startupStep: null,
    updateState: { available: false, version: "0.4.2", installing: false },

    // Ask Alpha Assistant
    assistantDetent: "bar", // "bar" | "sheet" | "full"
    assistantTab: "chat", // "chat" | "history" | "search"
    assistantDraft: "",
    assistantStreaming: false,
    assistantQuote: null,
    assistantAttachments: [],
    attachPickerOpen: false,
    assistantActionsOpen: false,
    activeChatId: "c1",
    chats: [
      { id: "c1", title: "Morning brief & flight check", updated: "Now" },
      { id: "c2", title: "Draft reply to Maya Chen", updated: "Yesterday" },
      { id: "c3", title: "Compare hardware quotes", updated: "Nov 29" },
    ],
    messages: [
      { id: "m1", role: "user", text: "What needs my attention before noon?" },
      {
        id: "m2",
        role: "assistant",
        text: "You have Design Review at 10:30 AM, 3 unread emails in Inbox, and one draft waiting for your approval before sending.",
        card: {
          kind: "decision",
          id: "prop-1",
          variant: "proposal",
          title: "Send reply to Maya Chen",
          detail: "Confirm Thursday 2:00 PM hardware demo in Studio B",
          action: "Review",
          settled: null,
        },
      },
    ],
    voice: { open: false, status: "listening", muted: false, transcript: "Remind me to pack the charger at 6 PM" },

    // Approvals & External Control
    approvals: [
      {
        id: "prop-1",
        operation: "Make",
        title: "Send email to Maya Chen",
        summary: "To: maya@alphacompute.ai — Confirming Thursday 2:00 PM hardware demo in Studio B.",
        actionLabel: "Send email",
        danger: false,
        available: true,
        showing: false,
      },
      {
        id: "prop-2",
        operation: "Delete",
        title: "Clear 14 expired draft calendars",
        summary: "Removes archived drafts from Alpha Calendar. Phone calendar stays untouched.",
        actionLabel: "Delete drafts",
        danger: true,
        available: true,
        showing: false,
      },
    ],
    forbiddenNotice: null, // { title, detail }
    controlLease: null, // { app: "Firefox", scope: "Read & tap checkout form", remaining: "4:12", protectedBlocked: false }

    // Inbox
    inboxFolder: "Incoming",
    inboxState: "happy", // happy | empty | noResults | checking | signedOut | notConnected | needsAccess | offline | failed | reconnect
    inboxSearchOpen: false,
    inboxQuery: "",
    inboxOpenId: null,
    inboxComposeOpen: false,
    inboxDiscardConfirm: false,
    inboxDraft: { to: "maya@alphacompute.ai", subject: "Re: Hardware demo timing", body: "Thursday at 2:00 PM works great. See you in Studio B." },
    mails: [
      { id: "e1", folder: "Incoming", from: "Maya Chen <maya@alphacompute.ai>", subject: "Hardware demo timing", snippet: "Can we move Thursday's hardware demo to Studio B at 2:00 PM?", body: "Hi,\n\nCan we move Thursday's hardware demo to Studio B at 2:00 PM? The prototype units arrived from Shenzhen and pass thermal checks.\n\nBest,\nMaya", time: "9:42 AM", fullDate: "Tuesday, December 2, 2026 at 9:42:10 AM EST", unread: true, starred: true, hasAttachment: true, attachmentName: "thermal-bench-v4.pdf" },
      { id: "e2", folder: "Incoming", from: "United Airlines <receipts@united.com>", subject: "Check-in open: SFO → JFK", snippet: "Flight UA 524 departs tomorrow at 7:15 AM. Boarding group 1.", body: "Your flight UA 524 from San Francisco (SFO) to New York (JFK) is open for check-in.\n\nSeat 4A · Confirmation H8K2LM.", time: "8:15 AM", fullDate: "Tuesday, December 2, 2026 at 8:15:00 AM EST", unread: true, starred: false, hasAttachment: true, attachmentName: "boarding-pass.pkpass" },
      { id: "e3", folder: "Incoming", from: "Daniel Park <daniel@forma.studio>", subject: "Denton optical size tweaks", snippet: "Uploaded updated font metrics for 150%+ text scale headers.", body: "Hey — uploaded the updated Denton optical size metrics for Android large text scaling. Let me know if the 3xl display headers look crisp.", time: "Yesterday", fullDate: "Monday, December 1, 2026 at 5:28:12 PM EST", unread: true, starred: false, hasAttachment: false },
      { id: "e4", folder: "Incoming", from: "Alpha Cloud <noreply@alphacompute.ai>", subject: "Monthly usage summary", snippet: "You used 42% of your included Cloud AI allowance.", body: "Your Alpha Pro plan is active and in good standing. 42% of monthly included credits used.", time: "Nov 30", fullDate: "Sunday, November 30, 2026 at 11:04:00 AM EST", unread: false, starred: false, hasAttachment: false },
      { id: "e5", folder: "Sent", from: "You <shaw@alphacompute.ai>", subject: "Re: Enclosure tolerances", snippet: "Approved rev C CNC drawings for pilot batch.", body: "Approved rev C CNC drawings for the pilot batch. Please proceed.", time: "Nov 29", fullDate: "Saturday, November 29, 2026 at 2:14:00 PM EST", unread: false, starred: false, hasAttachment: false },
      { id: "e6", folder: "DraftsFolder", from: "Draft", subject: "Pilot release checklist", snippet: "1. Verify OTA signature 2. Confirm Pixel carrier bundle...", body: "1. Verify OTA signature\n2. Confirm Pixel carrier bundle\n3. Notify early testers", time: "Draft", fullDate: "Saved today at 9:10 AM", unread: false, starred: false, hasAttachment: false },
    ],

    // Browser
    browserPrivate: false,
    browserTabsOpen: false,
    browserLibraryOpen: null, // null | "bookmarks" | "history"
    browserFindOpen: false,
    browserFindQuery: "",
    browserLoading: false,
    browserClearConfirm: false,
    browserAskOpen: false,
    browserTabs: [
      { id: "t1", title: "Vibestack Documentation", url: "https://vibestack.fun/docs", secure: true, sensitive: false, excerpt: "Build formally verified full-stack applications in English with Quint, Dafny, VibeLang, and React." },
      { id: "t2", title: "Alpha Compute — Portal", url: "https://account.alphacompute.ai/billing", secure: true, sensitive: true, excerpt: "Private billing session — page content is never sent to Ask Alpha." },
    ],
    browserActiveTab: "t1",
    bookmarks: [
      { title: "Vibestack Docs", url: "https://vibestack.fun/docs" },
      { title: "Alpha Hardware Spec", url: "https://alphacompute.ai/spec" },
      { title: "Weather — San Francisco", url: "https://weather.gov/mtr" },
    ],

    // Calendar
    calendarLayout: "Agenda", // "Agenda" | "Timeline"
    calendarDay: 2,
    calendarOpenEventId: null,
    calendarEditorOpen: false,
    calendarAgentReview: true,
    events: [
      { id: "ev1", day: 2, title: "Design Review", time: "10:30 AM – 11:15 AM", origin: "Calendar", location: "Studio A / Meet", notes: "Review Home card density and ask bar elevation.", rsvp: "Going" },
      { id: "ev2", day: 2, title: "Lunch with Maya", time: "12:30 PM – 1:30 PM", origin: "Alpha", location: "Tartine Manufactory", notes: "Walk through hardware demo runbook.", rsvp: "Maybe" },
      { id: "ev3", day: 2, title: "Pack travel charger", time: "Due 6:00 PM", origin: "Reminder", location: "", notes: "USB-C 65W + spare cable", rsvp: null },
      { id: "ev4", day: 3, title: "Flight UA 524 SFO → JFK", time: "7:15 AM – 3:45 PM", origin: "Calendar", location: "SFO Terminal 3", notes: "Seat 4A", rsvp: "Going" },
    ],

    // Camera
    cameraMode: "Photo", // "Photo" | "Video"
    cameraZoom: "1×",
    cameraFlash: "Off", // "Off" | "Auto" | "On"
    cameraTimer: "Off", // "Off" | "3s" | "10s"
    cameraLens: "Back",
    cameraRecording: false,
    cameraRecordSec: 0,
    cameraFocus: { x: 52, y: 44 },
    cameraPermission: "granted", // "granted" | "denied"
    cameraCapturedCount: 12,
    cameraAgentPrompt: false,

    // Clock
    clockTab: "Alarms", // "Alarms" | "Timers" | "Stopwatch" | "World"
    clockAlarmEditor: false,
    clockRinging: null, // null | { kind: "alarm" | "timer", label: "Wake up", time: "6:45 AM" }
    alarms: [
      { id: "a1", time: "6:45", meridiem: "AM", label: "Wake up", repeat: "Mon–Fri", enabled: true },
      { id: "a2", time: "8:15", meridiem: "AM", label: "Standup check-in", repeat: "Tue, Thu", enabled: false },
    ],
    timers: [
      { id: "tm1", label: "Pour-over coffee", remaining: 165, total: 240, running: true },
      { id: "tm2", label: "Laundry", remaining: 1800, total: 1800, running: false },
    ],
    stopwatch: { elapsedMs: 42310, running: false, laps: ["00:18.42", "00:23.89"] },
    worldClocks: [
      { city: "San Francisco", offset: "Local", time: "9:48 AM" },
      { city: "New York", offset: "+3 hrs", time: "12:48 PM" },
      { city: "London", offset: "+8 hrs", time: "5:48 PM" },
      { city: "Tokyo", offset: "+17 hrs", time: "2:48 AM" },
    ],

    // Contacts
    contactsQuery: "",
    contactsOpenId: null,
    contactsEditorOpen: false,
    contactsAccess: "granted", // "granted" | "needed"
    contactsAgentRequest: false,
    contacts: [
      { id: "ct1", name: "Daniel Park", initials: "DP", role: "Design Partner · Forma", phone: "+1 (415) 555-0194", email: "daniel@forma.studio", favorite: true },
      { id: "ct2", name: "Elena Rostova", initials: "ER", role: "Hardware Lead", phone: "+1 (415) 555-0148", email: "elena@alphacompute.ai", favorite: true },
      { id: "ct3", name: "Marcus Vance", initials: "MV", role: "Kernel & OTA", phone: "+1 (650) 555-0122", email: "marcus@alphacompute.ai", favorite: false },
      { id: "ct4", name: "Maya Chen", initials: "MC", role: "Product · Alpha Compute", phone: "+1 (415) 555-0183", email: "maya@alphacompute.ai", favorite: true },
    ],

    // Files
    filesFolder: "Storage",
    filesCategory: null,
    filesSort: "Name A–Z",
    filesSortOpen: false,
    filesQuery: "",
    filesSelected: [],
    filesPreviewId: null,
    filesTrashOpen: false,
    filesScanOpen: false,
    files: [
      { id: "f1", name: "Hardware Specs", kind: "Folder", size: "6 items", date: "Dec 2", parent: "Storage", trashed: false },
      { id: "f2", name: "Receipts", kind: "Folder", size: "14 items", date: "Nov 28", parent: "Storage", trashed: false },
      { id: "f3", name: "thermal-bench-v4.pdf", kind: "Pdf", size: "2.4 MB", date: "Dec 2", parent: "Storage", trashed: false },
      { id: "f4", name: "alpha-v4-enclosure.png", kind: "Image", size: "4.1 MB", date: "Dec 1", parent: "Storage", trashed: false },
      { id: "f5", name: "voice-memo-standup.m4a", kind: "Audio", size: "6.8 MB", date: "Nov 30", parent: "Storage", trashed: false },
      { id: "f6", name: "release-notes-draft.md", kind: "Document", size: "18 KB", date: "Nov 29", parent: "Storage", trashed: false },
      { id: "f7", name: "old-export.zip", kind: "Other", size: "12.4 MB", date: "Nov 15", parent: "Storage", trashed: true },
    ],

    // Settings & Account
    settingsPage: "Top", // "Top" | "Account" | "Display" | "Notifications" | "Privacy" | "Activity" | "Passwords" | "Updates" | "About"
    accountTab: "overview", // "overview" | "billing" | "provider" | "google"
    accountSignedIn: true,
    accountRenewSoon: false,
    accountNotice: null, // null | "SignedOut" | "Ended"
    accountTrouble: null,
    accountAiMode: "cloud", // "cloud" | "local"
    accountLocalModel: "Qwen-3 4B (On-Device)",
    accountPlan: "Alpha Pro · $20/mo",
    accountCreditsPct: 42,
    accountSignOutDialog: false,
    signInFlow: { step: "Closed", method: "Email", address: "shaw@alphacompute.ai", code: "", trouble: null }, // Closed | Choose | Code | TwoFactor
    googleAccounts: [
      { email: "shaw@alphacompute.ai", mailRead: true, mailDraft: true, calWrite: true, connected: true },
    ],
    prefs: { textSize: "100%", autoUpdate: true, haptics: true, remoteImages: false, wakeWord: true },

    // Other Built-in Apps
    phoneTab: "Recents", // Keypad | Recents | Voicemail
    phoneNumber: "",
    liveCall: null, // null | { name: "Maya Chen", duration: "01:14", muted: false }
    smsThreads: [
      { id: "s1", name: "Maya Chen", last: "At the coffee bar downstairs whenever you're ready.", time: "9:35 AM", unread: true },
      { id: "s2", name: "Elena Rostova", last: "Pilot carrier SIM activated cleanly on build 412.", time: "8:50 AM", unread: true },
    ],
    notes: [
      { id: "n1", title: "Alpha OS v0.4 polish", body: "Verify 44px touch targets, Denton serif optical sizes, and Ask Alpha half-sheet drag.", updated: "Today · 9:12 AM", voice: false },
      { id: "n2", title: "Standup voice memo", body: "Transcript: Prototype battery telemetry came in 14% under budget on idle screen.", updated: "Yesterday · 4:40 PM", voice: true },
    ],
    reminders: [
      { id: "r1", title: "Pack 65W USB-C charger", due: "Today · 6:00 PM", priority: "High", done: false },
      { id: "r2", title: "Sign off Pixel OTA bundle", due: "Tomorrow · 9:00 AM", priority: "Normal", done: false },
      { id: "r3", title: "Order extra SIM ejector pins", due: "Fri", priority: "Low", done: true },
    ],
    workflows: [
      { id: "w1", name: "Daily Morning Brief", schedule: "Every day · 7:30 AM", status: "Finished 7:30 AM", enabled: true },
      { id: "w2", name: "Triaged Inbox Summary", schedule: "Weekdays · 12:00 PM", status: "Scheduled", enabled: true },
      { id: "w3", name: "Expense Receipt Filing", schedule: "On demand · Requires approval", status: "1 pending review", enabled: true },
    ],
    wallet: { enabled: true, address: "0x71C...94A2", balance: "$1,420.50", eth: "0.42 ETH", pendingTx: { to: "forma.eth", amount: "$85.00", memo: "Typeface license" } },

    // Toast / Undo
    toast: null, // { text, undoLabel, onUndo }
  };
}
P.BUILTIN_APPS = BUILTIN_APPS;
P.INSTALLED_APPS = INSTALLED_APPS;
P.createInitialState = createInitialState;
})();
