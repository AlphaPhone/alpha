(() => {
const P = window.AlphaProto;
const { ui, icon } = P;
const esc = ui.esc;
let _seq = 1;
const uid = (prefix) => `${prefix}-${_seq++}`;

/* ============================================================================
   Inline SVG Helpers (Zero base64 images — pure crisp vector scenes & icons)
   ============================================================================ */
function zapOffIcon(cls = "ico") {
  return `<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" class="${cls}"><path d="M10.513 4.856 13.12 2.17a.5.5 0 0 1 .86.46l-1.377 4.317"/><path d="M15.656 10H20a1 1 0 0 1 .78 1.63l-1.72 1.773"/><path d="M16.273 16.273 10.88 21.83a.5.5 0 0 1-.86-.46l1.92-6.02A1 1 0 0 0 11 14H4a1 1 0 0 1-.78-1.63l4.507-4.643"/><path d="m2 2 20 20"/></svg>`;
}

function heartIcon(filled = false, cls = "ico-sm") {
  return `<svg aria-hidden="true" viewBox="0 0 24 24" fill="${filled ? "currentColor" : "none"}" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" class="${cls}"><path d="M19 14c1.49-1.46 3-3.21 3-5.5A5.5 5.5 0 0 0 16.5 3c-1.76 0-3 .5-4.5 2-1.5-1.5-2.74-2-4.5-2A5.5 5.5 0 0 0 2 8.5c0 2.3 1.5 4.05 3 5.5l7 7Z"/></svg>`;
}

function renderPhotoScene(sceneId, cls = "mw-scene", slice = false) {
  const par = slice ? ' preserveAspectRatio="xMidYMid slice"' : "";
  const scenes = {
    sunset: `<svg viewBox="0 0 200 200"${par} class="${cls}" aria-hidden="true">
      <defs><linearGradient id="sg1" x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stop-color="oklch(0.45 0.14 275)"/><stop offset="55%" stop-color="oklch(0.72 0.16 42)"/><stop offset="100%" stop-color="oklch(0.84 0.14 78)"/></linearGradient></defs>
      <rect width="200" height="200" fill="url(#sg1)"/>
      <circle cx="142" cy="86" r="24" fill="oklch(0.95 0.12 88)"/>
      <path d="M0 142 Q55 112 110 132 T200 124 L200 200 L0 200 Z" fill="oklch(0.28 0.05 265)"/>
      <path d="M0 156 L200 156" stroke="oklch(0.62 0.16 32)" stroke-width="4"/>
      <line x1="62" y1="95" x2="62" y2="162" stroke="oklch(0.56 0.18 28)" stroke-width="6"/>
      <line x1="146" y1="108" x2="146" y2="162" stroke="oklch(0.56 0.18 28)" stroke-width="5"/>
      <path d="M0 150 Q62 110 62 96 Q104 142 146 110 Q174 138 200 148" fill="none" stroke="oklch(0.58 0.17 28)" stroke-width="2.5"/>
    </svg>`,
    coffee: `<svg viewBox="0 0 200 200" class="${cls}" aria-hidden="true">
      <rect width="200" height="200" fill="oklch(0.88 0.03 72)"/>
      <circle cx="100" cy="102" r="64" fill="oklch(0.98 0.005 80)"/>
      <circle cx="100" cy="102" r="50" fill="oklch(0.55 0.09 58)"/>
      <path d="M100 72 C84 88 86 114 100 128 C114 114 116 88 100 72 Z" fill="oklch(0.95 0.02 75)"/>
      <path d="M84 94 Q100 106 116 94 M88 108 Q100 118 112 108" fill="none" stroke="oklch(0.55 0.09 58)" stroke-width="3" stroke-linecap="round"/>
      <rect x="148" y="92" width="22" height="16" rx="8" fill="none" stroke="oklch(0.98 0.005 80)" stroke-width="7"/>
    </svg>`,
    receipt: `<svg viewBox="0 0 200 200" class="${cls}" aria-hidden="true">
      <rect width="200" height="200" fill="oklch(0.86 0.01 90)"/>
      <path d="M44 18 L156 18 L156 184 L144 176 L132 184 L120 176 L108 184 L96 176 L84 184 L72 176 L60 184 L44 176 Z" fill="oklch(0.99 0.003 90)"/>
      <rect x="64" y="36" width="72" height="8" rx="4" fill="oklch(0.25 0 0)"/>
      <rect x="58" y="58" width="54" height="5" rx="2.5" fill="oklch(0.55 0 0)"/>
      <rect x="122" y="58" width="20" height="5" rx="2.5" fill="oklch(0.35 0 0)"/>
      <rect x="58" y="74" width="60" height="5" rx="2.5" fill="oklch(0.55 0 0)"/>
      <rect x="122" y="74" width="20" height="5" rx="2.5" fill="oklch(0.35 0 0)"/>
      <rect x="58" y="90" width="48" height="5" rx="2.5" fill="oklch(0.55 0 0)"/>
      <rect x="122" y="90" width="20" height="5" rx="2.5" fill="oklch(0.35 0 0)"/>
      <line x1="56" y1="112" x2="144" y2="112" stroke="oklch(0.75 0 0)" stroke-dasharray="4 3"/>
      <rect x="58" y="126" width="38" height="7" rx="3.5" fill="oklch(0.22 0 0)"/>
      <rect x="114" y="126" width="28" height="7" rx="3.5" fill="oklch(0.45 0.2 264)"/>
    </svg>`,
    park: `<svg viewBox="0 0 200 200" class="${cls}" aria-hidden="true">
      <rect width="200" height="120" fill="oklch(0.82 0.08 232)"/>
      <rect y="110" width="200" height="90" fill="oklch(0.66 0.14 142)"/>
      <circle cx="52" cy="96" r="28" fill="oklch(0.52 0.14 146)"/>
      <circle cx="84" cy="86" r="32" fill="oklch(0.46 0.13 144)"/>
      <rect x="78" y="110" width="10" height="36" fill="oklch(0.42 0.06 58)"/>
      <circle cx="152" cy="48" r="16" fill="oklch(0.95 0.1 95)"/>
      <path d="M0 172 Q96 146 200 166 L200 200 L0 200 Z" fill="oklch(0.78 0.04 82)"/>
    </svg>`,
    ticket: `<svg viewBox="0 0 200 200" class="${cls}" aria-hidden="true">
      <rect width="200" height="200" fill="oklch(0.22 0.04 265)"/>
      <rect x="24" y="34" width="152" height="132" rx="16" fill="oklch(0.98 0.004 260)"/>
      <rect x="24" y="34" width="152" height="36" rx="16" fill="oklch(0.45 0.25 264)"/>
      <text x="40" y="57" fill="oklch(1 0 0)" font-size="13" font-weight="700">SFO → JFK</text>
      <text x="40" y="96" fill="oklch(0.22 0 0)" font-size="11" font-weight="600">GATE B14 · SEAT 12A</text>
      <text x="40" y="116" fill="oklch(0.48 0 0)" font-size="10">BOARDING 08:15 AM</text>
      <rect x="40" y="130" width="120" height="20" rx="3" fill="oklch(0.18 0 0)" opacity="0.85"/>
    </svg>`,
    whiteboard: `<svg viewBox="0 0 200 200" class="${cls}" aria-hidden="true">
      <rect width="200" height="200" fill="oklch(0.96 0.005 240)"/>
      <rect x="14" y="18" width="172" height="164" rx="8" fill="oklch(1 0 0)" stroke="oklch(0.84 0 0)" stroke-width="2"/>
      <rect x="30" y="38" width="52" height="32" rx="6" fill="oklch(0.9 0.08 264)" stroke="oklch(0.48 0.2 264)" stroke-width="2"/>
      <rect x="118" y="38" width="52" height="32" rx="6" fill="oklch(0.92 0.08 148)" stroke="oklch(0.5 0.14 148)" stroke-width="2"/>
      <path d="M82 54 L118 54" stroke="oklch(0.35 0 0)" stroke-width="2.5"/>
      <rect x="64" y="106" width="72" height="38" rx="6" fill="oklch(0.94 0.09 82)" stroke="oklch(0.6 0.14 78)" stroke-width="2"/>
      <path d="M56 70 L90 106 M144 70 L110 106" stroke="oklch(0.35 0 0)" stroke-width="2"/>
    </svg>`,
    night: `<svg viewBox="0 0 200 200" class="${cls}" aria-hidden="true">
      <rect width="200" height="200" fill="oklch(0.16 0.04 270)"/>
      <rect x="18" y="72" width="38" height="128" fill="oklch(0.24 0.04 268)"/>
      <rect x="64" y="42" width="48" height="158" fill="oklch(0.2 0.03 268)"/>
      <rect x="122" y="64" width="56" height="136" fill="oklch(0.26 0.04 265)"/>
      <rect x="74" y="56" width="8" height="10" fill="oklch(0.88 0.14 86)"/>
      <rect x="92" y="56" width="8" height="10" fill="oklch(0.88 0.14 86)"/>
      <rect x="74" y="80" width="8" height="10" fill="oklch(0.88 0.14 86)"/>
      <rect x="136" y="82" width="12" height="10" fill="oklch(0.75 0.15 240)"/>
      <rect x="154" y="102" width="12" height="10" fill="oklch(0.88 0.14 86)"/>
      <circle cx="164" cy="30" r="10" fill="oklch(0.94 0.04 95)"/>
    </svg>`,
    mountain: `<svg viewBox="0 0 200 200" class="${cls}" aria-hidden="true">
      <rect width="200" height="200" fill="oklch(0.84 0.06 230)"/>
      <polygon points="10,170 76,56 142,170" fill="oklch(0.45 0.06 250)"/>
      <polygon points="76,56 58,88 74,82 86,92 96,86" fill="oklch(0.98 0 0)"/>
      <polygon points="88,170 144,76 200,170" fill="oklch(0.38 0.06 255)"/>
      <rect y="160" width="200" height="40" fill="oklch(0.5 0.11 152)"/>
    </svg>`,
    camera: `<svg viewBox="0 0 200 200"${par} class="${cls}" aria-hidden="true">
      <defs><linearGradient id="cg1" x1="0" y1="0" x2="1" y2="1"><stop offset="0%" stop-color="oklch(0.34 0.06 255)"/><stop offset="100%" stop-color="oklch(0.58 0.1 200)"/></linearGradient></defs>
      <rect width="200" height="200" fill="url(#cg1)"/>
      <rect x="28" y="96" width="144" height="72" rx="10" fill="oklch(0.92 0.02 85)"/>
      <circle cx="100" cy="78" r="24" fill="oklch(0.82 0.12 72)"/>
      <path d="M28 156 L82 114 L126 144 L172 118 L172 168 L28 168 Z" fill="oklch(0.42 0.09 155)"/>
    </svg>`,
  };
  return scenes[sceneId] || scenes.sunset;
}

/* ============================================================================
   Initial State Factories (Camera, Photos, Files)
   ============================================================================ */
function makeInitialCameraState() {
  return {
    mode: "Photo", // "Video" | "Photo" (exact order in Camera.tsx)
    lens: "Back", // "Back" | "Front"
    flash: "FlashAuto", // "FlashOff" | "FlashAuto" | "FlashOn"
    ...(P.nativeSuite ? { timer: "Off" } : {}),
    zoom: 10, // tenths: 5 (.5), 10 (1×), 20 (2), 50 (5)
    recording: false,
    recordingSec: 0,
    recordingSilent: false,
    focusPt: null, // { x, y }
    flashPulse: false,
    status: "ready", // "ready" | "denied" | "mic-off" | "failed"
    said: "", // "", "Not saved", "Save unconfirmed", "Light unchanged"
    agentRequest: null, // null | { lens: "Back" | "Front" | null }
    lastCaptureId: "ph-1",
    captureCount: 0,
  };
}

function makeInitialPhotosState() {
  return {
    tab: "Library", // "Library" | "Albums" | "Memory"
    ...(P.nativeSuite ? { searchOpen: false, search: "" } : {}),
    density: 3, // 3 (Spacious), 4 (Regular), 5 (Compact)
    activeAlbumId: null, // null | "favorites" | "videos" | "camera" | "screenshots" | "trash" | custom id
    permission: "full", // "full" | "limited" | "denied" | "locked"
    loadState: "ready", // "ready" | "loading" | "error"
    toolsOpen: false,
    selecting: false,
    selectedIds: [],
    pageLimit: 9,
    viewerId: null,
    viewerChrome: true,
    viewerZoom: false,
    viewerFromCamera: false,
    viewerMenuOpen: false,
    viewerInfoOpen: false,
    viewerOcrOpen: false,
    videoPlaying: false,
    videoMuted: false,
    videoPos: 0,
    stillEdit: null, // null | { photoId, rotate, crop: "Free"|"Square"|"4:3"|"16:9", filter, replace }
    clipEdit: null, // null | { photoId, start, end, rotate, centerCrop, playing }
    albumDialog: null, // null | { mode: "new"|"rename"|"add", albumId?, nameDraft }
    agentReview: null, // null | { kind, title, detail }
    memory: {
      scope: "Screenshots", // "Screenshots" | "All photos"
      scanning: false,
      query: "",
      category: "All", // "All" | "Places" | "Deadlines" | "Receipts" | "Safari"
      askAnswer: "",
      detailId: null,
    },
    albums: [
      { id: "alb-trip", name: "SF Weekend", custom: true, photoIds: ["ph-1", "ph-4", "ph-8"] },
      { id: "alb-work", name: "Whiteboards", custom: true, photoIds: ["ph-6"] },
    ],
    items: [
      { id: "ph-1", title: "IMG_4092.JPG", scene: "sunset", day: "Today", dateStr: "Today · 5:42 PM", size: "3.4 MB", dims: "4032 × 3024", kind: "photo", favorite: true, album: "Camera", folder: "DCIM/Camera", ocr: "", trashed: false, daysLeft: 30, memCat: "Places", memNote: "Golden Gate Bridge overlook" },
      { id: "ph-2", title: "IMG_4091.JPG", scene: "coffee", day: "Today", dateStr: "Today · 2:18 PM", size: "2.1 MB", dims: "4032 × 3024", kind: "photo", favorite: false, album: "Camera", folder: "DCIM/Camera", ocr: "BLUE BOTTLE COFFEE\nMint Plaza · SF", trashed: false, daysLeft: 30, memCat: "Places", memNote: "Blue Bottle Coffee · 66 Mint St" },
      { id: "ph-3", title: "Screenshot_Receipt.PNG", scene: "receipt", day: "Today", dateStr: "Today · 11:05 AM", size: "640 KB", dims: "1179 × 2556", kind: "photo", favorite: false, album: "Screenshots", folder: "Pictures/Screenshots", ocr: "BI-RITE MARKET\nOat Milk $5.49\nSourdough $7.50\nTOTAL $48.20 · Return by Dec 22", trashed: false, daysLeft: 30, memCat: "Receipts", memNote: "$48.20 · Bi-Rite Market" },
      { id: "ph-4", title: "VID_4088.MP4", scene: "park", day: "Yesterday", dateStr: "Yesterday · 4:10 PM", size: "24.8 MB", dims: "1920 × 1080", length: "0:34", kind: "video", favorite: true, album: "Camera", folder: "DCIM/Camera", ocr: "", trashed: false, daysLeft: 30, memCat: "Places", memNote: "Dolores Park afternoon clip" },
      { id: "ph-5", title: "Screenshot_Flight.PNG", scene: "ticket", day: "Yesterday", dateStr: "Yesterday · 9:22 AM", size: "412 KB", dims: "1179 × 2556", kind: "photo", favorite: false, album: "Screenshots", folder: "Pictures/Screenshots", ocr: "SFO -> JFK\nGate B14 · Seat 12A\nBoarding 08:15 AM · Dec 14", trashed: false, daysLeft: 30, memCat: "Deadlines", memNote: "Flight SFO→JFK Dec 14 08:15 AM" },
      { id: "ph-6", title: "IMG_4079.JPG", scene: "whiteboard", day: "Dec 6", dateStr: "Dec 6 · 3:15 PM", size: "2.8 MB", dims: "4032 × 3024", kind: "photo", favorite: false, album: "Camera", folder: "DCIM/Camera", ocr: "Spec -> Quint -> Effect Shell -> React UI\nShip prototype conformance", trashed: false, daysLeft: 30, memCat: "Deadlines", memNote: "Architecture whiteboard notes" },
      { id: "ph-7", title: "IMG_4072.JPG", scene: "night", day: "Dec 6", dateStr: "Dec 6 · 8:50 PM", size: "3.9 MB", dims: "4032 × 3024", kind: "photo", favorite: true, album: "Camera", folder: "DCIM/Camera", ocr: "", trashed: false, daysLeft: 30, memCat: "Places", memNote: "Mission street lights" },
      { id: "ph-8", title: "IMG_4065.JPG", scene: "mountain", day: "Dec 4", dateStr: "Dec 4 · 1:12 PM", size: "4.2 MB", dims: "4032 × 3024", kind: "photo", favorite: false, album: "Camera", folder: "DCIM/Camera", ocr: "", trashed: false, daysLeft: 30, memCat: "Places", memNote: "Sierra ridge trailhead" },
      { id: "ph-9", title: "IMG_4051_Old.JPG", scene: "camera", day: "Dec 2", dateStr: "Dec 2 · 10:04 AM", size: "1.9 MB", dims: "3024 × 4032", kind: "photo", favorite: false, album: "Camera", folder: "DCIM/Camera", ocr: "", trashed: true, daysLeft: 27, memCat: "Safari", memNote: "Archived test shot" },
    ],
  };
}

function makeInitialFilesState() {
  return {
    location: { kind: "Home" }, // { kind: "Home" } | { kind: "Category", cat } | { kind: "Folder", path: ["Internal storage", ...] } | { kind: "Trash" }
    viewMode: "list", // "list" | "grid"
    sortBy: "ByName", // "ByName" | "ByDate" | "BySize"
    sortDesc: false,
    toolsOpen: false,
    filterOpen: false,
    filterDraft: { text: "", kind: "" },
    activeFilter: { text: "", kind: "" },
    permission: "granted", // "granted" | "denied"
    storageState: "ready", // "ready" | "loading" | "unavailable" | "unreadable" | "error"
    selecting: false,
    selectedIds: [],
    detailsId: null,
    renameDialog: null, // null | { id, draft }
    newFolderDialog: null, // null | { draft, inPicker: bool }
    destPicker: null, // null | { mode: "move"|"copy", path: ["Internal storage", ...] }
    conflictDialog: null, // null | { mode, targetName, destPath, itemIds }
    preview: null, // null | { id, editingTitle, titleDraft, menuOpen, pdfPage, mediaPlaying, mediaPos }
    trashSelecting: false,
    trashSelectedIds: [],
    trashItemCardId: null,
    scanner: null,
    savedScanDraft: null,
    recent: [
      { id: "f-pdf-1", name: "Q4-Release-Spec.pdf", lapsed: false, when: "10m ago" },
      { id: "f-txt-1", name: "release-checklist.txt", lapsed: false, when: "1h ago" },
      { id: "f-lapsed-1", name: "Tax-Form-2025.pdf", lapsed: true, when: "3d ago" },
    ],
    items: [
      { id: "dir-docs", name: "Documents", kind: "Folder", path: ["Internal storage"], bytes: 0, modified: 1733760000000, modifiedLabel: "Today, 2:10 PM" },
      { id: "dir-dl", name: "Downloads", kind: "Folder", path: ["Internal storage"], bytes: 0, modified: 1733750000000, modifiedLabel: "Today, 11:40 AM" },
      { id: "dir-scans", name: "Scans", kind: "Folder", path: ["Internal storage"], bytes: 0, modified: 1733700000000, modifiedLabel: "Yesterday" },
      { id: "dir-media", name: "Media", kind: "Folder", path: ["Internal storage"], bytes: 0, modified: 1733600000000, modifiedLabel: "Dec 6" },
      { id: "f-pdf-1", name: "Q4-Release-Spec.pdf", kind: "Pdf", category: "Document", path: ["Internal storage", "Documents"], bytes: 2457600, modified: 1733765000000, modifiedLabel: "Today, 3:12 PM", pdfPages: ["Page 1 — Executive Summary\n\nAlpha Phone ships with 19 built-in views governed by Quint state machines and Effect shells.", "Page 2 — Verification Matrix\n\nEvery screen is checked across happy, empty, loading, offline, and signed-out states.", "Page 3 — Sign-Off Checklist\n\nConfirm prototype conformance, accessibility labels, and zero hardcoded colors."], errorState: null },
      { id: "f-pdf-locked", name: "Bank-Statement-Locked.pdf", kind: "Pdf", category: "Document", path: ["Internal storage", "Documents"], bytes: 890120, modified: 1733650000000, modifiedLabel: "Dec 7", errorState: "locked" },
      { id: "f-txt-1", name: "release-checklist.txt", kind: "Document", category: "Document", path: ["Internal storage", "Documents"], bytes: 1842, modified: 1733762000000, modifiedLabel: "Today, 2:24 PM", textLines: [
        "1. Verify tokens.css matches packages/design-system/tokens.json",
        "2. Confirm zero base64 data URIs across prototype/",
        "3. Check Browser per-tab private isolation & reading review sheet",
        "4. Check Maps 5 modes (Browse, Search, Place, Directions, Navigating)",
        "5. Verify Camera uses --camera-panel and LastCapture -> Photos Viewer",
        "6. Verify Photos grid, albums, memory graph, viewer & editors",
        "7. Verify Files Home browse, 6 sorts, destination picker & scanner",
        "8. Run node --check on all prototype domain scripts",
        "9. Review accessibility labels and unique data-proto-id attributes",
        "10. Post @coordinator [done] with syntax verification summary",
      ] },
      { id: "f-img-1", name: "GoldenGate-Export.jpg", kind: "Image", category: "Image", path: ["Internal storage", "Media"], bytes: 3565158, modified: 1733758000000, modifiedLabel: "Today, 1:15 PM", scene: "sunset" },
      { id: "f-img-2", name: "Architecture-Board.png", kind: "Image", category: "Image", path: ["Internal storage", "Downloads"], bytes: 1245184, modified: 1733740000000, modifiedLabel: "Today, 9:05 AM", scene: "whiteboard" },
      { id: "f-aud-1", name: "Voice-Memo-Standup.m4a", kind: "Audio", category: "Audio", path: ["Internal storage", "Media"], bytes: 4820400, modified: 1733710000000, modifiedLabel: "Yesterday", duration: 94 },
      { id: "f-vid-1", name: "Dolores-Park-Clip.mp4", kind: "Video", category: "Video", path: ["Internal storage", "Media"], bytes: 26004684, modified: 1733702000000, modifiedLabel: "Yesterday", duration: 34, scene: "park" },
      { id: "f-dl-1", name: "alpha-build-notes.pdf", kind: "Download", category: "Download", path: ["Internal storage", "Downloads"], bytes: 512000, modified: 1733690000000, modifiedLabel: "Dec 7", pdfPages: ["Build Notes v2.4\n\nAll domains migrated to window.AlphaProto runtime."] },
      { id: "f-large-1", name: "Raw-Archive-Dump.bin", kind: "Other", category: "Download", path: ["Internal storage", "Downloads"], bytes: 943718400, modified: 1733620000000, modifiedLabel: "Dec 5", errorState: "too-large" },
    ],
    trash: [
      { id: "tr-1", name: "Q3-Draft.txt", kind: "Document", category: "Document", origPath: "Internal storage/Documents", bytes: 4210, daysLeft: 28, textLines: ["Draft moved to Trash."] },
      { id: "tr-2", name: "Duplicate-Receipt.jpg", kind: "Image", category: "Image", origPath: "Internal storage/Downloads", bytes: 982400, daysLeft: 19, scene: "receipt" },
    ],
  };
}

function fmtBytes(b) {
  if (!b) return "0 B";
  if (b < 1024) return `${b} B`;
  if (b < 1024 * 1024) return `${(b / 1024).toFixed(1)} KB`;
  if (b < 1024 * 1024 * 1024) return `${(b / (1024 * 1024)).toFixed(1)} MB`;
  return `${(b / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

/* ============================================================================
   Camera Renderer
   ============================================================================ */
let mediaVisit = 0;
const nextCameraTimer = { Off: "3s", "3s": "10s", "10s": "Off" };

function renderCamera(S, ctx) {
  const C = S.camera;
  const isVideo = C.mode === "Video";
  const hasFlash = C.lens === "Back";
  const lightNoun = isVideo ? "Light" : "Flash";
  const live = P.nativeSuite && C.status === "ready" && !C.recording && !C.flashPulse && !C.agentRequest && !C.said;
  const timerLabel = live ? "Timer: " + C.timer : "";
  const flashLabel = isVideo ? (C.flash === "FlashOn" ? "Light off" : "Light on") : "Flash: " + C.flash.slice(5);
  const nextFlash = C.flash === "FlashOn" ? "FlashOff" : isVideo || C.flash === "FlashAuto" ? "FlashOn" : "FlashAuto";
  const lastPhoto = S.photos.items.find((p) => p.id === C.lastCaptureId && !p.trashed) || S.photos.items.find((p) => !p.trashed);

  // Near-limit timer formatting: M:SS, switching to "4:05 · 0:55 left" within 1 min of 5:00 cap
  const capSec = 300;
  const remSec = Math.max(0, capSec - C.recordingSec);
  const timerText = remSec <= 60
    ? `${ui.fmtTime(C.recordingSec)} · ${ui.fmtTime(remSec)} left`
    : ui.fmtTime(C.recordingSec);

  const zoomStops = [
    { val: 5, label: ".5" },
    { val: 10, label: "1×" },
    { val: 20, label: "2" },
    { val: 50, label: "5" },
  ];

  // Access / Failure Panels
  let finderArea = "";
  if (C.status === "denied") {
    finderArea = `<div class="mw-camera-access-panel" data-proto-id="camera-denied-panel">
      ${icon("camera", "ico-xl")}
      <strong style="font-size:var(--text-xl)"${P.nativeSuite ? ' data-native-title="Allow camera access"' : ""}>${P.nativeSuite ? "Allow camera access" : "Camera off"}</strong>
      <span style="color:var(--mw-dark-muted);font-size:var(--text-sm)">Allow camera access to take photos and videos.</span>
      <div class="mw-inline-wrap" style="margin-top:0.5rem">
        ${ui.button({ label: "Allow", variant: "primary", size: "sm", act: "cam-grant", id: "cam-allow-btn" })}
        ${ui.button({ label: "Open Settings", variant: "secondary", size: "sm", act: "nav", attrs: { "data-view": "Settings" }, id: "cam-settings-btn" })}
      </div>
    </div>`;
  } else if (C.status === "mic-off") {
    finderArea = `<div class="mw-camera-access-panel" data-proto-id="camera-micoff-panel">
      ${icon("micOff", "ico-xl")}
      <strong style="font-size:var(--text-xl)">Mic off</strong>
      <span style="color:var(--mw-dark-muted);font-size:var(--text-sm)">Allow microphone to record video with audio, or record silently.</span>
      <div class="mw-inline-wrap" style="margin-top:0.5rem">
        ${ui.button({ label: "Allow", variant: "primary", size: "sm", act: "cam-grant", id: "cam-mic-allow-btn" })}
        ${ui.button({ label: "No sound", variant: "secondary", size: "sm", act: "cam-record-silent", id: "cam-mic-silent-btn" })}
      </div>
    </div>`;
  } else if (C.status === "failed") {
    finderArea = `<div class="mw-camera-access-panel" data-proto-id="camera-failed-panel">
      ${icon("alertTriangle", "ico-xl")}
      <strong style="font-size:var(--text-xl)">Can't start camera</strong>
      <span style="color:var(--mw-dark-muted);font-size:var(--text-sm)">Another app may be holding the camera hardware.</span>
      ${ui.button({ label: "Retry", variant: "primary", size: "sm", act: "cam-grant", id: "cam-failed-retry-btn" })}
    </div>`;
  } else {
    const scaleX = (C.lens === "Front" ? -1 : 1) * (C.zoom / 10);
    const scaleY = C.zoom / 10;
    finderArea = `<div class="mw-camera-finder-wrap" data-proto-id="camera-viewfinder-wrap">
      <button type="button" class="mw-camera-finder-btn" data-act="cam-focus" aria-label="Viewfinder. Tap to focus" data-proto-id="camera-viewfinder">
        <div class="mw-camera-finder-scene" style="transform:scale(${scaleX.toFixed(2)}, ${scaleY.toFixed(2)})">
          ${renderPhotoScene(C.lens === "Front" ? "camera" : "sunset", "mw-scene", true)}
        </div>
        ${C.focusPt ? `<span class="mw-camera-focus-box" style="left:${C.focusPt.x}%;top:${C.focusPt.y}%" role="status" aria-label="Camera focus applied" data-proto-id="camera-focus-box"></span>` : ""}
      </button>
      ${!C.recording && (!P.nativeSuite || hasFlash) ? `<div class="mw-camera-zoom-row" role="group" aria-label="Zoom" data-proto-id="camera-zoom-row">
        ${zoomStops.filter(z => !P.nativeSuite || z.val <= 20).map((z) => `<button type="button" class="mw-camera-zoom-btn${C.zoom === z.val ? " active" : ""}" data-act="cam-set-zoom" data-zoom="${z.val}" aria-pressed="${C.zoom === z.val}" data-proto-id="camera-zoom-${z.val}"${live ? ` data-native-control="${z.val / 10}x"` : ""}>${P.nativeSuite ? z.val / 10 + "x" : esc(z.label)}</button>`).join("")}
      </div>` : ""}
    </div>`;
  }

  // Agent capture request overlay ("Camera request" / "Take a photo for Alpha?")
  let agentOverlay = "";
  if (C.agentRequest) {
    const lensHint = C.agentRequest.lens === "Front" ? "Front camera" : C.agentRequest.lens === "Back" ? "Back camera" : "";
    agentOverlay = ui.dialog({
      id: "camera-agent-request",
      title: "Camera request",
      description: `Take a photo for Alpha?${lensHint ? ` (${lensHint})` : ""}`,
      scrimAct: "cam-agent-decline",
      actions: `${ui.button({ label: "Decline", variant: "secondary", act: "cam-agent-decline", id: "cam-agent-decline" })}
                ${ui.button({ label: "Take photo", variant: "primary", act: "cam-agent-approve", id: "cam-agent-take" })}`,
    });
  }

  return `<div class="view-layer" data-alpha-view="Camera" data-proto-id="view-camera"${live ? ` data-native-title="Camera ${isVideo ? "video" : "photo"} mode"` : ""}>
    <div class="mw-camera-root" data-proto-id="camera-root">
      <header class="mw-camera-header" data-proto-id="camera-header" style="display:grid;grid-template-columns:minmax(3rem,auto) 1fr minmax(3rem,auto);padding-bottom:0.5rem">
        <div style="display:flex;align-items:center;justify-content:flex-start;gap:0.25rem">
          <button type="button" class="mw-camera-hdr-btn" data-act="back" aria-label="Back" data-proto-id="camera-back">${icon("chevronLeft")}</button>
          ${live ? `<button type="button" class="mw-camera-hdr-btn" data-act="cam-cycle-timer" data-proto-id="camera-timer"
            data-story='spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"' data-quint="screenStepAllowed"
            aria-label="${esc(timerLabel)}" data-native-control="${esc(timerLabel)}">
            ${C.timer === "Off" ? icon("timer") : icon("timer", "ico-sm") + `<span style="font-size:var(--text-xs)">${esc(C.timer)}</span>`}
          </button>` : ""}
        </div>

        <div style="display:flex;align-items:center;justify-content:center;min-width:0">
          ${C.recording
            ? `<div class="mw-camera-rec-pill" role="status" data-proto-id="camera-rec-timer">
                <span class="mw-camera-rec-dot" aria-hidden="true"></span>
                <span>${esc(timerText)}</span>
                ${C.recordingSilent ? `<span style="opacity:0.75">(No sound)</span>` : ""}
              </div>`
            : hasFlash && P.nativeSuite
              ? ui.button({
                  label: flashLabel, size: "sm", variant: "secondary", act: "cam-set-flash", id: "camera-flash",
                  attrs: { "data-flash": nextFlash, ...(live && ui.native(flashLabel, flashLabel === "Light on")) },
                })
            : hasFlash
              ? `<div class="mw-camera-lights" role="radiogroup" aria-label="${lightNoun}" data-proto-id="camera-lights">
                  ${[
                    ["FlashOff", "off"],
                    ["FlashAuto", "auto"],
                    ["FlashOn", "on"],
                  ].map(([val, lbl]) => `<button type="button" role="radio" aria-checked="${C.flash === val}" aria-label="${lightNoun} ${lbl}" class="mw-camera-light-btn${C.flash === val ? " active" : ""}" data-act="cam-set-flash" data-flash="${val}" data-proto-id="camera-flash-${lbl}">
                    ${val === "FlashOff" ? zapOffIcon("ico-sm") : icon("zap", "ico-sm")}
                    ${val === "FlashAuto" ? `<span class="mw-camera-light-badge" aria-hidden="true">A</span>` : ""}
                  </button>`).join("")}
                </div>`
              : `<div class="mw-inline-row" style="font-size:var(--text-xs);color:var(--mw-dark-muted)" data-proto-id="camera-no-flash">
                  ${zapOffIcon("ico-xs")} <span>Front camera has no flash</span>
                </div>`}
        </div>

        <div style="display:flex;align-items:center;justify-content:flex-end">
          ${!C.recording
            ? `<button type="button" class="mw-camera-hdr-btn" data-act="cam-flip"${live ? ` data-native-control="Switch camera"${isVideo ? ' data-native-review="true"' : ""}` : ""} aria-label="${C.lens === "Back" ? "Switch to front camera" : "Switch to back camera"}" data-proto-id="camera-flip">${icon("switchCam")}</button>`
            : `<span style="width:3rem"></span>`}
        </div>
      </header>

      ${C.said ? `<button type="button" class="mw-camera-notice" data-act="cam-dismiss-said" data-proto-id="camera-said-notice">${esc(C.said)} · Tap to dismiss</button>` : ""}

      ${finderArea}

      <div class="mw-camera-controls" data-proto-id="camera-controls">
        ${!C.recording ? `<div class="mw-camera-modes" role="tablist" aria-label="Camera mode" data-proto-id="camera-modes">
          ${["Video", "Photo"].map((m) => `<button type="button" role="tab" aria-selected="${C.mode === m}" class="mw-camera-mode-btn${C.mode === m ? " active" : ""}" data-act="cam-set-mode" data-mode="${m}"${live && C.mode !== m ? ` data-native-control="${m}"${m === "Video" ? ' data-native-review="true"' : ""}` : ""} data-proto-id="camera-mode-${m.toLowerCase()}">
            <span>${m}</span>
            ${C.mode === m ? `<span class="mw-camera-mode-dot" aria-hidden="true"></span>` : `<span style="height:0.3125rem"></span>`}
          </button>`).join("")}
        </div>` : ""}

        <div class="mw-camera-capture-row" data-proto-id="camera-capture-row">
          ${lastPhoto
            ? `<button type="button" class="mw-camera-thumb" data-act="cam-open-last" aria-label="${lastPhoto.kind === "video" ? "Open last video" : "Open last photo"}" data-proto-id="camera-last-capture">
                ${renderPhotoScene(lastPhoto.scene, "mw-scene")}
              </button>`
            : `<span></span>`}

          <button type="button" class="mw-camera-shutter${isVideo ? " video" : ""}${C.recording ? " recording" : ""}" data-act="cam-shutter" aria-label="${C.recording ? "Stop recording" : isVideo ? "Start recording" : "Take photo"}"${C.status !== "ready" ? " disabled" : ""} data-proto-id="camera-shutter">
            <span class="mw-camera-shutter-core"></span>
          </button>

          <span></span>
        </div>
      </div>

      ${agentOverlay}
    </div>
  </div>`;
}

/* ============================================================================
   Photos Renderer (Library, Albums, Memory Graph, Viewer, Still & Clip Editors)
   ============================================================================ */
const photosAccessStory = 'spec/app/photos/index.md, "Story: Give Photos access"';
const photosBrowseStory = 'spec/app/photos/index.md, "Story: Browse the library"';

function showPhotosAccess(S, permission) {
  S.photos = { ...makeInitialPhotosState(), permission, items: [], albums: [] };
  S.view = "Photos";
  S.trail = ["Photos"];
  S.dockPill = true;
}

function photosReady(Ph) {
  return ["full", "limited"].includes(Ph.permission) && Ph.loadState === "ready" &&
    !Ph.selecting && !Ph.agentReview && !Ph.albumDialog && !Ph.stillEdit && !Ph.clipEdit &&
    !Ph.memory.detailId && ["Library", "Albums", "Videos"].includes(Ph.tab) &&
    Ph.activeAlbumId !== "trash" && !Ph.viewerFromCamera;
}

function visiblePhotosFor(Ph) {
  if (Ph.activeAlbumId === "trash") return Ph.items.filter((i) => i.trashed);
  const query = P.nativeSuite && Ph.searchOpen ? Ph.search.trim().toLowerCase() : "";
  const live = Ph.items.filter((i) => !i.trashed && (!query || i.title.toLowerCase().includes(query) ||
    i.album.toLowerCase().includes(query)));
  if (P.nativeSuite && Ph.tab === "Videos") return live.filter((i) => i.kind === "video");
  if (!Ph.activeAlbumId) return live;
  if (Ph.activeAlbumId === "favorites") return live.filter((i) => i.favorite);
  if (Ph.activeAlbumId === "videos") return live.filter((i) => i.kind === "video");
  if (Ph.activeAlbumId === "camera") return live.filter((i) => i.album === "Camera");
  if (Ph.activeAlbumId === "screenshots") return live.filter((i) => i.album === "Screenshots");
  const custom = Ph.albums.find((a) => a.id === Ph.activeAlbumId);
  return custom ? live.filter((i) => custom.photoIds.includes(i.id)) : live;
}

function photoDays(Ph, items) {
  const groups = [];
  for (const item of items.slice(0, Ph.pageLimit)) {
    let g = groups.find((x) => x.day === item.day);
    if (!g) { g = { day: item.day, items: [] }; groups.push(g); }
    g.items.push(item);
  }
  return groups;
}

P.capturePhotoGrid = (S, page) => {
  const Ph = S.photos;
  if (!photosReady(Ph) || Ph.viewerId || Ph.toolsOpen || Ph.selectedIds.length || !page.matches('[data-proto-id="view-photos"]')) return;
  const { tab, activeAlbumId, permission } = Ph;
  if (!(tab === "Library" && !activeAlbumId || tab === "Albums" && activeAlbumId)) return;
  const items = photoDays(Ph, visiblePhotosFor(Ph)).flatMap(group => group.items);
  const buttons = [...page.querySelectorAll(".mw-photo-tile")];
  if (buttons.length !== items.length || buttons.some((button, i) => button.dataset.id !== items[i].id)) return;
  return (el, bounds) => {
    const index = buttons.indexOf(el);
    const item = items[index];
    const heading = el.closest("section")?.querySelector(".mw-photos-day-heading");
    if (!item || el.dataset.act !== "ph-open-viewer" || !heading || heading.getBoundingClientRect().bottom > bounds.top) return;
    return {
      label: "Open media in position " + (index + 1),
      arrived: viewer => S.view === "Photos" && S.photos === Ph && photosReady(Ph) && Ph.permission === permission &&
        Ph.tab === tab && Ph.activeAlbumId === activeAlbumId && Ph.viewerId === item.id && !Ph.videoPlaying &&
        Ph.items.find(entry => entry.id === Ph.viewerId) === item && !item.trashed && !el.isConnected &&
        viewer?.dataset.protoId === "photos-viewer" && viewer.querySelector('[data-act="ph-viewer-tap"] svg')?.getClientRects().length > 0,
    };
  };
};

function renderPhotosGrid(Ph, items, isTrash) {
  if (items.length === 0) {
    const filtered = !isTrash && P.nativeSuite && Ph.searchOpen && Ph.search.trim();
    const limited = !isTrash && Ph.permission === "limited";
    return ui.emptyState({
      icon: isTrash ? "trash" : "photos",
      title: filtered ? "No matches" : limited ? "Only selected items are visible" : isTrash ? "Trash empty" :
        Ph.tab === "Videos" ? "No videos" : Ph.tab === "Albums" && !Ph.activeAlbumId ? "No albums" : "No photos",
      detail: filtered ? "Try a different search." : limited ? "" :
        isTrash ? "Deleted items stay here for 30 days." : "Photos and videos you capture appear here.",
      id: isTrash ? "photos-trash-empty" : "photos-grid-empty",
    });
  }
  const offerItems = P.nativeSuite && photosReady(Ph) && !Ph.viewerId && !Ph.toolsOpen;
  let position = 0;
  const groups = photoDays(Ph, items);
  const colsCls = Ph.density === 5 ? "cols-5" : Ph.density === 4 ? "cols-4" : "cols-3";
  return `${groups.map((g, gi) => `
    <section data-proto-id="photos-day-group-${gi}">
      <div class="mw-photos-day-heading">
        <span>${esc(g.day)}</span>
        <span style="font-size:var(--text-xs);color:var(--muted-foreground)">${g.items.length}</span>
      </div>
      <div class="mw-photos-grid ${colsCls}">
        ${g.items.map((item) => {
          const sel = Ph.selectedIds.includes(item.id);
          position++;
          return `<button type="button" class="mw-photo-tile${sel ? " selected" : ""}" data-act="${Ph.selecting ? "ph-toggle-select" : "ph-open-viewer"}" data-id="${esc(item.id)}" aria-label="${esc(item.title)}" data-proto-id="ph-tile-${esc(item.id)}"
            ${Ph.selecting ? "" : `data-story='spec/app/photos/viewer.md, "Story: Look at a photo or video"' data-quint="openItem"`}${offerItems ? ` data-native-control="Open item in position ${position}" data-native-review="true"` : ""}>
            ${renderPhotoScene(item.scene, "mw-scene")}
            ${item.favorite && !isTrash ? `<span class="mw-photo-badge-fav" aria-hidden="true">${heartIcon(true, "ico-xs")}</span>` : ""}
            ${item.kind === "video" ? `<span class="mw-photo-badge-vid">${icon("play", "ico-xs")} ${esc(item.length || "0:15")}</span>` : ""}
            ${Ph.selecting ? `<span class="mw-photo-check${sel ? " checked" : ""}" aria-hidden="true">${sel ? icon("check", "ico-xs") : ""}</span>` : ""}
          </button>`;
        }).join("")}
      </div>
    </section>
  `).join("")}
  ${items.length > Ph.pageLimit ? `<div class="screen-pad" style="padding-top:0.75rem">${ui.button({ label: "Show more", variant: "secondary", full: true, act: "ph-show-more", id: "photos-show-more" })}</div>` : ""}`;
}

function clipLength(item) {
  if (item?.kind !== "video") return 0;
  return item.length.split(":").reduce((seconds, part) => seconds * 60 + Number(part), 0);
}

function setVideoPosition(Ph, seconds) {
  const end = clipLength(Ph.items.find(item => item.id === Ph.viewerId));
  Ph.videoPos = Math.min(end, Math.max(0, seconds));
  if (Ph.videoPos === end) Ph.videoPlaying = false;
}

function openMedia(Ph, id, fromCamera) {
  if (P.nativeSuite) Ph.viewerVisit = ++mediaVisit;
  Ph.viewerId = id;
  Ph.viewerFromCamera = fromCamera;
  Ph.viewerChrome = true;
  Ph.viewerZoom = false;
  Ph.viewerMenuOpen = false;
  Ph.viewerInfoOpen = false;
  Ph.viewerOcrOpen = false;
  Ph.videoPlaying = false;
  Ph.videoMuted = false;
  Ph.videoPos = 0;
  Ph.memory.detailId = null;
}

function renderPhotosViewer(S, ctx) {
  const Ph = S.photos;
  const item = Ph.items.find((i) => i.id === Ph.viewerId);
  if (!item) return "";
  const preview = P.nativeSuite && Ph.viewerFromCamera;
  const list = preview ? [item] : visiblePhotosFor(Ph);
  const idx = list.findIndex((i) => i.id === item.id);
  const prevItem = idx > 0 ? list[idx - 1] : null;
  const nextItem = idx >= 0 && idx < list.length - 1 ? list[idx + 1] : null;

  // Still Photo Editor sub-screen
  if (Ph.stillEdit && Ph.stillEdit.photoId === item.id) {
    const ed = Ph.stillEdit;
    const filters = ["Original", "Vivid", "Warm", "Cool", "Mono", "Fade", "Noir"];
    const crops = ["Free", "Square", "4:3", "16:9"];
    const filterCls = ed.filter !== "Original" ? `mw-filter-${ed.filter.toLowerCase()}` : "";
    return `<div class="mw-full-overlay dark-surface" data-proto-id="photos-still-editor">
      <div class="mw-viewer-bar">
        ${ui.button({ label: "Cancel", variant: "ghost", size: "sm", act: "ph-still-cancel", id: "ph-edit-cancel" })}
        <strong>Edit photo</strong>
        ${ui.button({ label: ed.replace ? "Replace" : "Save copy", variant: "primary", size: "sm", act: "ph-still-save", id: "ph-edit-save" })}
      </div>
      <div class="mw-viewer-stage">
        <div class="mw-viewer-canvas ${filterCls}" style="transform:rotate(${ed.rotate}deg)">
          ${renderPhotoScene(item.scene, "mw-scene")}
          <div class="mw-crop-overlay" aria-label="Crop frame (${esc(ed.crop)})"></div>
        </div>
      </div>
      <div style="padding:0.75rem 1rem calc(var(--alpha-dock-overlap) + 0.5rem);display:flex;flex-direction:column;gap:0.625rem;background:var(--mw-dark-elevated)">
        <div class="mw-inline-row" style="justify-content:space-between">
          <div class="mw-inline-row">
            ${ui.button({ label: `Rotate (${ed.rotate}°)`, variant: "secondary", size: "sm", icon: "rotateCw", act: "ph-still-rotate", id: "ph-edit-rotate" })}
            ${ui.button({ label: "Reset", variant: "ghost", size: "sm", act: "ph-still-reset", id: "ph-edit-reset" })}
          </div>
          <label class="mw-inline-row" style="font-size:var(--text-xs)">
            <span>Replace</span>
            ${ui.switchEl({ checked: ed.replace, ariaLabel: "Replace original", act: "ph-still-toggle-replace", id: "ph-edit-replace" })}
          </label>
        </div>
        <div class="mw-inline-wrap" role="group" aria-label="Aspect ratio" data-proto-id="ph-edit-crops">
          ${crops.map((c) => ui.chip({ label: c, active: ed.crop === c, act: "ph-still-crop", attrs: { "data-crop": c }, id: `ph-crop-${c.replace(":", "-")}` })).join("")}
        </div>
        <div class="chip-row" style="padding:0" role="group" aria-label="Filters" data-proto-id="ph-edit-filters">
          ${filters.map((f) => ui.chip({ label: f, active: ed.filter === f, act: "ph-still-filter", attrs: { "data-filter": f }, id: `ph-filter-${f.toLowerCase()}` })).join("")}
        </div>
      </div>
    </div>`;
  }

  // Video Clip Editor sub-screen
  if (Ph.clipEdit && Ph.clipEdit.photoId === item.id) {
    const ce = Ph.clipEdit;
    return `<div class="mw-full-overlay dark-surface" data-proto-id="photos-clip-editor">
      <div class="mw-viewer-bar">
        ${ui.button({ label: "Close video editor", variant: "ghost", size: "sm", act: "ph-clip-cancel", id: "ph-clip-close" })}
        <strong>Edit video</strong>
        ${ui.button({ label: "Save video copy", variant: "primary", size: "sm", act: "ph-clip-save", id: "ph-clip-save" })}
      </div>
      <div class="mw-viewer-stage">
        <div class="mw-viewer-canvas" style="transform:rotate(${ce.rotate}deg)">
          ${renderPhotoScene(item.scene, "mw-scene")}
          ${ce.centerCrop ? `<div class="mw-crop-overlay"></div>` : ""}
        </div>
      </div>
      <div style="padding:0.75rem 1rem calc(var(--alpha-dock-overlap) + 0.5rem);display:flex;flex-direction:column;gap:0.625rem;background:var(--mw-dark-elevated)">
        <div class="mw-inline-row" style="justify-content:space-between">
          ${ui.button({ label: ce.playing ? "Pause" : "Play", variant: "secondary", size: "sm", icon: ce.playing ? "pause" : "play", act: "ph-clip-play", id: "ph-clip-play" })}
          <span class="tabular" style="font-size:var(--text-xs)">Trim: ${ui.fmtTime(ce.start)} – ${ui.fmtTime(ce.end)}</span>
        </div>
        <label style="font-size:var(--text-xs)">Start (${ui.fmtTime(ce.start)})
          <input type="range" class="mw-range" min="0" max="30" value="${ce.start}" data-input="ph-clip-start" data-proto-id="ph-clip-start-slider" aria-label="Trim start" />
        </label>
        <label style="font-size:var(--text-xs)">End (${ui.fmtTime(ce.end)})
          <input type="range" class="mw-range" min="4" max="34" value="${ce.end}" data-input="ph-clip-end" data-proto-id="ph-clip-end-slider" aria-label="Trim end" />
        </label>
        <div class="mw-inline-wrap">
          ${ui.button({ label: `Rotate (${ce.rotate}°)`, variant: "secondary", size: "sm", icon: "rotateCw", act: "ph-clip-rotate", id: "ph-clip-rotate" })}
          ${ui.chip({ label: "Center crop", active: ce.centerCrop, icon: "crop", act: "ph-clip-crop", id: "ph-clip-crop" })}
        </div>
      </div>
    </div>`;
  }

  const viewer = P.nativeSuite && photosReady(Ph) && idx >= 0 && !item.trashed && Ph.viewerChrome &&
    !Ph.viewerMenuOpen && !Ph.viewerOcrOpen && !Ph.toolsOpen;
  const viewing = viewer && !Ph.viewerInfoOpen;
  const mediaName = item.kind === "video" ? "Video" : "Photo";
  const infoLabel = mediaName + " info";
  return `<div class="mw-full-overlay dark-surface" data-proto-id="photos-viewer"${viewing || !P.nativeSuite ? ` role="dialog" aria-label="${mediaName} viewer" data-native-title="${mediaName} viewer"` : ""}>
    ${Ph.viewerChrome ? `<div class="mw-viewer-bar" data-proto-id="photos-viewer-header">
      ${ui.button({
        label: Ph.viewerFromCamera ? "Back to Camera" : "Back",
        variant: "ghost",
        size: "sm",
        icon: "chevronLeft",
        act: "ph-close-viewer",
        attrs: ui.native(viewing && "Close " + mediaName.toLowerCase()),
        id: "ph-viewer-back",
      })}
      <div style="text-align:center;flex:1;min-width:0">
        <div class="truncate" style="font-size:var(--text-sm);font-weight:var(--weight-semibold)">${esc(item.trashed ? `${item.daysLeft} days left` : item.dateStr)}</div>
      </div>
      ${preview ? "" : ui.iconBtn({ icon: "ellipsis", ariaLabel: "Photo actions", act: "ph-viewer-toggle-menu", id: "ph-viewer-menu-btn" })}
    </div>` : ""}

    <div class="mw-viewer-stage" data-proto-id="photos-viewer-stage">
      ${prevItem ? `<button type="button" class="mw-viewer-nav-btn prev" data-act="ph-open-viewer" data-id="${esc(prevItem.id)}" aria-label="Previous item" data-proto-id="ph-viewer-prev"${viewing ? ` data-native-control="Previous item" data-native-review="true" data-native-visit="${Ph.viewerVisit}"` : ""}>${icon("chevronLeft")}</button>` : ""}
      <button type="button" class="mw-viewer-canvas" style="${Ph.viewerZoom ? "transform:scale(1.35)" : ""}" data-act="ph-viewer-tap" aria-label="Toggle viewer controls" data-proto-id="ph-viewer-canvas">
        ${renderPhotoScene(item.scene, "mw-scene")}
      </button>
      ${nextItem ? `<button type="button" class="mw-viewer-nav-btn next" data-act="ph-open-viewer" data-id="${esc(nextItem.id)}" aria-label="Next item" data-proto-id="ph-viewer-next"${viewing ? ` data-native-control="Next item" data-native-review="true" data-native-visit="${Ph.viewerVisit}"` : ""}>${icon("chevronRight")}</button>` : ""}
    </div>

    ${item.kind === "video" && Ph.viewerChrome ? `<div style="padding:0.5rem 1rem;background:var(--mw-dark-elevated);display:flex;align-items:center;gap:0.625rem" data-proto-id="ph-video-controls">
      ${ui.iconBtn({ icon: Ph.videoPlaying ? "pause" : "play", ariaLabel: Ph.videoPlaying ? "Pause video" : "Play video", act: "ph-video-toggle-play", attrs: { ...ui.native(viewing && (Ph.videoPlaying ? "Pause" : "Play"), !Ph.videoPlaying), ...(viewing && { "data-native-visit": Ph.viewerVisit }) }, id: "ph-vid-play" })}
      <input type="range" class="mw-range" min="0" max="${clipLength(item)}" step="0.1" value="${Ph.videoPos}" data-input="ph-video-seek" data-proto-id="ph-vid-scrubber" aria-label="Video position"${viewing && !Ph.videoPlaying ? ' data-native-control="Video position"' : ""} />
      <span class="tabular" style="font-size:var(--text-xs)">${ui.fmtTime(Ph.videoPos)} / ${esc(item.length || "0:34")}</span>
      ${ui.iconBtn({ icon: Ph.videoMuted ? "volumeX" : "volume", ariaLabel: Ph.videoMuted ? "Unmute" : "Mute", act: "ph-video-toggle-mute", attrs: { ...ui.native(viewing && (Ph.videoMuted ? "Unmute" : "Mute"), Ph.videoMuted), ...(viewing && { "data-native-visit": Ph.viewerVisit }) }, id: "ph-vid-mute" })}
    </div>` : ""}

    ${Ph.viewerChrome && !preview ? `<div class="mw-viewer-bottom" data-proto-id="photos-viewer-bottom">
      ${item.trashed
        ? `${ui.button({ label: "Recover", variant: "primary", size: "sm", icon: "undo", act: "ph-viewer-recover", id: "ph-viewer-recover" })}
           ${ui.button({ label: "Delete forever", variant: "destructive", size: "sm", icon: "trash", act: "ph-viewer-delete-forever", id: "ph-viewer-del-forever" })}`
        : `<button type="button" class="mw-selection-tool" style="color:var(--mw-dark-fg)" data-act="ph-viewer-fav" data-proto-id="ph-viewer-fav">${heartIcon(item.favorite, "ico-sm")}<span>${item.favorite ? "Favorited" : "Favorite"}</span></button>
           <button type="button" class="mw-selection-tool" style="color:var(--mw-dark-fg)" data-act="ph-viewer-edit" data-proto-id="ph-viewer-edit">${icon("sliders", "ico-sm")}<span>${item.kind === "video" ? "Edit video" : "Edit photo"}</span></button>
           <button type="button" class="mw-selection-tool" style="color:var(--mw-dark-fg)" data-act="ph-viewer-zoom" data-proto-id="ph-viewer-zoom">${icon(Ph.viewerZoom ? "minimize" : "maximize", "ico-sm")}<span>${Ph.viewerZoom ? "1×" : "Zoom"}</span></button>
           <button type="button" class="mw-selection-tool" style="color:var(--mw-dark-fg)" data-act="ph-viewer-info" data-proto-id="ph-viewer-info"${viewing ? ` data-native-control="${infoLabel}"` : ""}>${icon("info", "ico-sm")}<span>${infoLabel}</span></button>`}
    </div>` : ""}

    ${Ph.viewerMenuOpen && !preview ? `<div class="mw-popover-backdrop" data-act="ph-viewer-toggle-menu" data-proto-id="ph-viewer-menu-backdrop">
      <div class="mw-menu-panel" role="menu" aria-label="Photo actions" data-stop="1" data-proto-id="ph-viewer-menu">
        <button type="button" class="mw-menu-item" data-act="ph-viewer-ask" data-proto-id="ph-vm-ask">${icon("sparkles", "ico-sm")} Ask Alpha</button>
        <button type="button" class="mw-menu-item" data-act="ph-viewer-add-album" data-proto-id="ph-vm-album">${icon("folderPlus", "ico-sm")} Add to album</button>
        <button type="button" class="mw-menu-item" data-act="ph-viewer-share" data-proto-id="ph-vm-share">${icon("share", "ico-sm")} Share</button>
        <button type="button" class="mw-menu-item" data-act="ph-viewer-email" data-proto-id="ph-vm-email">${icon("inbox", "ico-sm")} Email</button>
        <button type="button" class="mw-menu-item" data-act="ph-viewer-messages" data-proto-id="ph-vm-messages">${icon("messages", "ico-sm")} Use in Messages</button>
        <div class="mw-menu-sep"></div>
        <button type="button" class="mw-menu-item destructive" data-act="ph-viewer-delete" data-proto-id="ph-vm-delete">${icon("trash", "ico-sm")} Delete</button>
      </div>
    </div>` : ""}

    ${Ph.viewerInfoOpen && !preview ? ui.sheet({
      id: "photos-info-sheet",
      title: infoLabel,
      description: item.title,
      closeAct: "ph-viewer-info",
      closeAttrs: { ...ui.native(viewer && "Close " + infoLabel.toLowerCase()), ...(viewer && { "data-native-title": infoLabel }) },
      scrimAct: "ph-viewer-info",
      aboveDock: false,
      body: `${ui.listGroup({
        id: "photos-info-rows",
        rows: [
          ui.listRow({ title: esc(item.dateStr), detail: "Date", id: "ph-info-date" }),
          ui.listRow({ title: esc(item.title), detail: "File", id: "ph-info-file" }),
          ui.listRow({ title: esc(item.size), detail: "Size", id: "ph-info-size" }),
          ui.listRow({ title: esc(item.dims), detail: "Dimensions", id: "ph-info-dims" }),
          ...(item.length ? [ui.listRow({ title: esc(item.length), detail: "Length", id: "ph-info-len" })] : []),
          ui.listRow({ title: esc(item.folder), detail: "Folder", id: "ph-info-folder" }),
          ui.listRow({ title: esc(item.album), detail: "Albums", id: "ph-info-album" }),
        ],
      })}
      ${item.ocr ? `<div class="card-quiet" style="display:flex;flex-direction:column;gap:0.5rem" data-proto-id="photos-info-ocr">
        <div class="mw-inline-row" style="justify-content:space-between">
          <strong style="font-size:var(--text-sm)">Extracted OCR text</strong>
          ${ui.button({ label: "Copy text", variant: "secondary", size: "sm", icon: "copy", act: "toast-msg", attrs: { "data-text": "OCR text copied" }, id: "ph-info-copy-ocr" })}
        </div>
        <pre style="margin:0;white-space:pre-wrap;font-family:var(--font-mono);font-size:var(--text-xs)">${esc(item.ocr)}</pre>
      </div>` : ""}`,
    }) : ""}
  </div>`;
}

function renderPhotos(S, ctx) {
  const Ph = S.photos;
  if (P.nativeSuite && Ph.viewerFromCamera && Ph.viewerId) {
    return `<div class="view-layer" data-alpha-view="Photos" data-proto-id="view-photos" data-screen-withheld>
      ${renderPhotosViewer(S, ctx)}
    </div>`;
  }
  const isTrash = Ph.activeAlbumId === "trash";
  const currentItems = visiblePhotosFor(Ph);
  const gallery = P.nativeSuite && photosReady(Ph) && !Ph.viewerId;
  const browsing = gallery && !Ph.toolsOpen;
  const galleryTitle = Ph.activeAlbumId ? "Album" : Ph.tab === "Library" ? "Photo library" : Ph.tab;
  const toolsSearch = Ph.searchOpen ? "Hide search" : "Search";
  const activeCustomAlbum = Ph.albums.find((a) => a.id === Ph.activeAlbumId);

  const albumTitles = {
    favorites: "Favorites",
    videos: "Videos",
    camera: "Camera",
    screenshots: "Screenshots",
    trash: "Recently deleted",
  };
  const headerTitle = Ph.selecting
    ? (Ph.selectedIds.length ? `${Ph.selectedIds.length} selected` : "Select items")
    : Ph.activeAlbumId
      ? (activeCustomAlbum ? activeCustomAlbum.name : (albumTitles[Ph.activeAlbumId] || "Album"))
      : "Photos";

  // Body content
  let bodyHtml = "";
  if (Ph.permission === "denied" || Ph.permission === "unasked") {
    bodyHtml = ui.emptyState({
      icon: "photos",
      title: "Photos access needed",
      detail: "Alpha Photos needs permission to view your library.",
      id: "photos-perm-denied",
      action: `<div class="mw-inline-wrap" style="justify-content:center;margin-top:0.5rem">
        ${Ph.permission === "unasked"
          ? ui.button({ label: "Allow access", variant: "primary", size: "sm", act: "ph-grant-all", id: "ph-perm-allow-btn",
              attrs: { "data-story": photosAccessStory, "data-quint": "askAccess" } })
          : ui.button({ label: "Open settings", variant: "secondary", size: "sm", act: "nav", id: "ph-perm-settings-btn",
              attrs: { "data-view": "Settings", "data-story": photosAccessStory, "data-quint": "openSettings" } })}
      </div>`,
    });
  } else if (Ph.permission === "locked") {
    bodyHtml = ui.emptyState({
      icon: "lock",
      title: "Unlock to continue",
      detail: "Unlock the phone, then reopen Photos.",
      id: "photos-locked-state",
    });
  } else if (Ph.loadState === "loading") {
    bodyHtml = ui.loadingSkeleton({ rows: 4, id: "photos-loading-skel" });
  } else if (Ph.loadState === "error") {
    bodyHtml = ui.emptyState({
      icon: "alertCircle",
      title: "Couldn't load",
      detail: isTrash ? "Unable to read Recently deleted right now." : "Unable to read the photo library right now.",
      id: "photos-load-error",
      action: ui.button({ label: "Try again", variant: "primary", size: "sm", act: "ph-retry-load",
        id: isTrash ? "ph-trash-retry-btn" : "ph-retry-btn",
        attrs: { "data-story": isTrash ? 'spec/app/photos/trash.md, "Story: See what I deleted"' : photosBrowseStory, "data-quint": "retry" } }),
    });
  } else if (Ph.activeAlbumId) {
    bodyHtml = renderPhotosGrid(Ph, currentItems, isTrash);
  } else if (Ph.tab === "Library" || (P.nativeSuite && Ph.tab === "Videos") ||
      (Ph.tab === "Albums" && !Ph.items.length && !Ph.albums.length)) {
    bodyHtml = `${Ph.permission === "limited" ? `<div class="screen-pad" style="padding-bottom:0.5rem">
      ${ui.banner({
        variant: "info",
        text: "You can choose more photos and videos.",
        id: "photos-limited-banner",
        action: `<div class="mw-inline-wrap">
          ${ui.button({ label: "Choose items or allow all", variant: "secondary", size: "sm", act: "ph-choose-more", id: "ph-choose-more",
            attrs: { "data-story": photosAccessStory, "data-quint": "pickItems" } })}
          ${ui.button({ label: "Allow all photos", variant: "secondary", size: "sm", act: "nav", id: "ph-allow-all",
            attrs: { "data-view": "Settings", "data-story": photosAccessStory, "data-quint": "openSettings" } })}
        </div>`,
      })}
    </div>` : ""}
    ${renderPhotosGrid(Ph, currentItems, false)}`;
  } else if (Ph.tab === "Albums") {
    const live = Ph.items.filter((i) => !i.trashed);
    const trashCount = Ph.items.filter((i) => i.trashed).length;
    const sysAlbums = [
      { id: "favorites", name: "Favorites", count: live.filter((i) => i.favorite).length, scene: "sunset" },
      { id: "videos", name: "Videos", count: live.filter((i) => i.kind === "video").length, scene: "park" },
      { id: "camera", name: "Camera", count: live.filter((i) => i.album === "Camera").length, scene: "coffee" },
      { id: "screenshots", name: "Screenshots", count: live.filter((i) => i.album === "Screenshots").length, scene: "receipt" },
    ];
    const allCards = [
      ...sysAlbums,
      ...Ph.albums.map((a) => {
        const cover = live.find((p) => a.photoIds.includes(p.id));
        return { id: a.id, name: a.name, count: a.photoIds.length, scene: cover ? cover.scene : "mountain" };
      }),
    ];
    const query = P.nativeSuite && Ph.searchOpen ? Ph.search.trim().toLowerCase() : "";
    const matches = query ? allCards.filter(a => a.name.toLowerCase().includes(query)) : allCards;
    bodyHtml = matches.length === 0 ? renderPhotosGrid(Ph, [], false) : `<div class="mw-albums-grid" data-proto-id="photos-albums-grid">
      ${matches.map((a, i) => `<button type="button" class="mw-album-card" data-act="ph-open-album" data-id="${esc(a.id)}" data-proto-id="ph-album-${esc(a.id)}"${browsing ? ` data-native-control="Open album in position ${i + 1}"` : ""}>
        <span class="mw-album-cover">${renderPhotoScene(a.scene, "mw-scene")}</span>
        <span class="mw-album-title truncate">${esc(a.name)}</span>
        <span class="mw-album-meta">${a.count} ${a.count === 1 ? "item" : "items"}</span>
      </button>`).join("")}
    </div>
    <div class="screen-pad">
      ${ui.listGroup({
        id: "photos-trash-group",
        rows: [ui.listRow({
          title: "Recently deleted",
          detail: `${trashCount} ${trashCount === 1 ? "item" : "items"}`,
          leading: icon("trash", "ico-sm"),
          trailing: icon("chevronRight", "ico-sm"),
          act: "ph-open-album",
          attrs: { "data-id": "trash" },
          id: "ph-open-trash-row",
        })],
      })}
    </div>`;
  } else {
    // Memory (Photo Graph) Tab
    const mem = Ph.memory;
    const live = Ph.items.filter((i) => !i.trashed);
    const filteredMem = live.filter((i) => {
      if (mem.scope === "Screenshots" && i.album !== "Screenshots") return false;
      if (mem.category !== "All" && i.memCat !== mem.category) return false;
      if (mem.query.trim()) {
        const q = mem.query.trim().toLowerCase();
        return (i.memNote || "").toLowerCase().includes(q) || (i.ocr || "").toLowerCase().includes(q) || i.title.toLowerCase().includes(q);
      }
      return true;
    });
    const quickAsks = ["Saved spots", "Receipt spend", "Expiring returns", "Tickets & flights"];
    const cats = ["All", "Places", "Deadlines", "Receipts", "Safari"];

    bodyHtml = `<div class="screen-pad" data-proto-id="photos-memory-panel">
      <div class="card" data-proto-id="photos-memory-stats">
        <div class="mw-inline-row" style="justify-content:space-between">
          <strong>Photo Graph</strong>
          <span class="mw-badge alpha">${live.length} indexed · 3 spots · 2 deadlines</span>
        </div>
        <div style="font-size:var(--text-xs);color:var(--muted-foreground)">Vision + Semantic AI · On-device · Receipts $48.20</div>
        <div class="mw-inline-wrap">
          ${["Screenshots", "All photos"].map((sc) => ui.chip({
            label: sc,
            active: mem.scope === sc,
            act: "ph-mem-scope",
            attrs: { "data-scope": sc },
            id: `ph-mem-scope-${sc.toLowerCase().replace(/\s+/g, "-")}`,
          })).join("")}
          ${ui.button({
            label: mem.scanning ? "Stop scan" : `Scan ${mem.scope.toLowerCase()}`,
            variant: "secondary",
            size: "sm",
            icon: "scan",
            act: "ph-mem-scan-toggle",
            id: "ph-mem-scan-btn",
          })}
        </div>
        ${mem.scanning ? ui.progress({ value: 64, max: 100, label: "Scanning photos", id: "ph-mem-scan-progress" }) : ""}
      </div>

      <div class="card" data-proto-id="photos-memory-ask">
        <strong style="font-size:var(--text-base)">Ask Photo Memory</strong>
        <div class="mw-inline-wrap">
          ${quickAsks.map((qa, idx) => ui.chip({
            label: qa,
            icon: "sparkles",
            act: "ph-mem-quick-ask",
            attrs: { "data-ask": qa },
            id: `ph-mem-ask-${idx}`,
          })).join("")}
        </div>
        ${mem.askAnswer ? `<div class="card-quiet" style="font-size:var(--text-sm);line-height:var(--leading-normal)" data-proto-id="ph-mem-answer">${esc(mem.askAnswer)}</div>` : ""}
      </div>

      <input type="search" class="field" placeholder="Search photo memory & OCR…" value="${esc(mem.query)}" data-input="ph-mem-search" data-proto-id="ph-mem-search" aria-label="Search photo memory" />

      <div class="mw-inline-wrap" data-proto-id="ph-mem-cats">
        ${cats.map((c) => ui.chip({ label: c, active: mem.category === c, act: "ph-mem-cat", attrs: { "data-cat": c }, id: `ph-mem-cat-${c.toLowerCase()}` })).join("")}
      </div>

      ${filteredMem.length === 0
        ? ui.emptyState({ icon: "search", title: "No matches", detail: "Try switching scope to All photos or clearing filters.", id: "ph-mem-empty" })
        : ui.listGroup({
            id: "ph-mem-list",
            rows: filteredMem.map((item) => ui.listRow({
              title: esc(item.memNote || item.title),
              detail: `${esc(item.memCat)} · ${esc(item.dateStr)}`,
              leading: `<span style="width:2.5rem;height:2.5rem;border-radius:var(--radius-option);overflow:hidden;display:block">${renderPhotoScene(item.scene, "mw-scene")}</span>`,
              trailing: icon("chevronRight", "ico-sm"),
              act: "ph-mem-open-detail",
              attrs: { "data-id": item.id },
              id: `ph-mem-row-${item.id}`,
            })),
          })}
    </div>`;
  }

  if (!["full", "limited"].includes(Ph.permission) || Ph.loadState !== "ready") {
    return `<div class="view-layer" data-alpha-view="Photos" data-proto-id="view-photos">
      ${ui.header({ title: "Photos", view: "Photos", id: "photos-header" })}
      <div class="screen-scroll" data-proto-id="photos-scroll">${bodyHtml}</div>
    </div>`;
  }

  // Selection toolbar
  let selectionBar = "";
  if (Ph.selecting) {
    const none = Ph.selectedIds.length === 0;
    selectionBar = `<div class="mw-selection-toolbar" role="toolbar" aria-label="Selection actions" data-proto-id="photos-selection-bar">
      ${isTrash
        ? `<button type="button" class="mw-selection-tool" data-act="ph-sel-recover"${none ? " disabled" : ""} data-proto-id="ph-sel-recover">${icon("undo", "ico-sm")}<span>Recover</span></button>
           <button type="button" class="mw-selection-tool destructive" data-act="ph-sel-delete-forever"${none ? " disabled" : ""} data-proto-id="ph-sel-del-forever">${icon("trash", "ico-sm")}<span>Delete</span></button>`
        : `<button type="button" class="mw-selection-tool" data-act="ph-sel-share"${none ? " disabled" : ""} data-proto-id="ph-sel-share">${icon("share", "ico-sm")}<span>Share</span></button>
           <button type="button" class="mw-selection-tool" data-act="ph-sel-fav"${none ? " disabled" : ""} data-proto-id="ph-sel-fav">${heartIcon(false, "ico-sm")}<span>Favorite</span></button>
           <button type="button" class="mw-selection-tool" data-act="ph-sel-add-album"${none ? " disabled" : ""} data-proto-id="ph-sel-album">${icon("folderPlus", "ico-sm")}<span>Add to album</span></button>
           ${activeCustomAlbum ? `<button type="button" class="mw-selection-tool" data-act="ph-sel-rem-album"${none ? " disabled" : ""} data-proto-id="ph-sel-rem-album">${icon("minus", "ico-sm")}<span>Remove</span></button>` : ""}
           <button type="button" class="mw-selection-tool destructive" data-act="ph-sel-delete"${none ? " disabled" : ""} data-proto-id="ph-sel-delete">${icon("trash", "ico-sm")}<span>Delete</span></button>`}
    </div>`;
  }

  // Sub-overlays: Tools menu, Album dialog, Memory detail sheet, Agent Review, Fullscreen Viewer
  let subOverlay = "";
  if (Ph.toolsOpen) {
    subOverlay += `<div class="mw-popover-backdrop" data-act="ph-toggle-tools" data-proto-id="ph-tools-backdrop">
      <div class="mw-menu-panel" role="menu" aria-label="Photos tools" data-stop="1" data-proto-id="ph-tools-menu"${gallery ? ' data-native-title="Photos tools"' : ""}>
        ${gallery ? `<button type="button" class="mw-menu-item" data-act="ph-toggle-search" data-native-control="${toolsSearch}">${icon("search", "ico-sm")} ${toolsSearch}</button>` : ""}
        <button type="button" class="mw-menu-item" data-act="ph-start-select" data-proto-id="ph-tool-select">${icon("clipboardCheck", "ico-sm")} Select</button>
        ${!isTrash && Ph.tab === "Albums" && !Ph.activeAlbumId ? `<button type="button" class="mw-menu-item" data-act="ph-open-new-album" data-proto-id="ph-tool-new-album">${icon("folderPlus", "ico-sm")} New album</button>` : ""}
        ${activeCustomAlbum ? `<button type="button" class="mw-menu-item" data-act="ph-open-rename-album" data-proto-id="ph-tool-rename-album">${icon("pencil", "ico-sm")} Rename album</button>
          <button type="button" class="mw-menu-item destructive" data-act="ph-delete-album-confirm" data-proto-id="ph-tool-del-album">${icon("trash", "ico-sm")} Delete album</button>` : ""}
        ${isTrash ? `<button type="button" class="mw-menu-item destructive" data-act="ph-empty-trash-confirm" data-proto-id="ph-tool-empty-trash">${icon("trash", "ico-sm")} Empty</button>` : ""}
        <button type="button" class="mw-menu-item" data-act="ph-scan-image-text" data-proto-id="ph-tool-scan">${icon("scan", "ico-sm")} Scan image text</button>
        <div class="mw-menu-sep"></div>
        <div class="mw-menu-label">Grid density</div>
        ${[[3, "Spacious (3-col)"], [4, "Regular (4-col)"], [5, "Compact (5-col)"]].map(([d, lbl]) => `
          <button type="button" class="mw-menu-item${Ph.density === d ? " active" : ""}" data-act="ph-set-density" data-density="${d}" data-proto-id="ph-tool-density-${d}">${icon("grid", "ico-sm")} ${lbl}</button>
        `).join("")}
      </div>
    </div>`;
  }

  if (Ph.albumDialog) {
    const dlg = Ph.albumDialog;
    if (dlg.mode === "add") {
      subOverlay += ui.sheet({
        id: "photos-add-album-sheet",
        title: "Add to album",
        closeAct: "ph-close-album-dialog",
        scrimAct: "ph-close-album-dialog",
        body: ui.listGroup({
          id: "ph-add-album-list",
          rows: [
            ...Ph.albums.map((a) => ui.listRow({
              title: esc(a.name),
              detail: `${a.photoIds.length} items`,
              leading: icon("files", "ico-sm"),
              act: "ph-commit-add-album",
              attrs: { "data-album-id": a.id },
              id: `ph-pick-alb-${a.id}`,
            })),
            ui.listRow({
              title: "New album",
              leading: icon("plus", "ico-sm"),
              act: "ph-open-new-album",
              id: "ph-pick-new-album",
            }),
          ],
        }),
      });
    } else {
      subOverlay += ui.dialog({
        id: "photos-album-name-dialog",
        title: dlg.mode === "rename" ? "Rename album" : "New album",
        scrimAct: "ph-close-album-dialog",
        body: `<input type="text" class="field" placeholder="Album name" value="${esc(dlg.nameDraft)}" data-input="ph-album-name-input" data-enter="ph-save-album-dialog" data-proto-id="ph-album-name-input" aria-label="Album name" />`,
        actions: `${ui.button({ label: "Cancel", variant: "secondary", act: "ph-close-album-dialog", id: "ph-alb-cancel" })}
                  ${ui.button({ label: "Save", variant: "primary", act: "ph-save-album-dialog", id: "ph-alb-save" })}`,
      });
    }
  }

  if (Ph.memory.detailId) {
    const mi = Ph.items.find((i) => i.id === Ph.memory.detailId);
    if (mi) {
      subOverlay += ui.sheet({
        id: "photos-memory-detail-sheet",
        title: mi.memNote || mi.title,
        description: `${mi.memCat} · ${mi.dateStr}`,
        closeAct: "ph-mem-close-detail",
        scrimAct: "ph-mem-close-detail",
        body: `<div style="height:10rem;border-radius:var(--radius-lg);overflow:hidden">${renderPhotoScene(mi.scene, "mw-scene")}</div>
          ${mi.ocr ? `<div class="card-quiet" style="font-family:var(--font-mono);font-size:var(--text-xs);white-space:pre-wrap">${esc(mi.ocr)}</div>` : ""}`,
        actions: `${ui.button({ label: "Open in Maps", variant: "secondary", size: "sm", icon: "maps", act: "ph-mem-open-maps", id: "ph-mem-maps-btn" })}
                  ${ui.button({ label: "Copy text", variant: "secondary", size: "sm", icon: "copy", act: "toast-msg", attrs: { "data-text": "Memory text copied" }, id: "ph-mem-copy-btn" })}
                  ${ui.button({ label: "View photo", variant: "primary", size: "sm", act: "ph-open-viewer", attrs: { "data-id": mi.id }, id: "ph-mem-view-btn" })}`,
      });
    }
  }

  if (Ph.viewerId) {
    subOverlay += renderPhotosViewer(S, ctx);
  }

  return `<div class="view-layer" data-alpha-view="Photos" data-proto-id="view-photos"${browsing ? ` data-native-title="${galleryTitle}"` : !P.nativeSuite && Ph.activeAlbumId && !isTrash ? ' data-native-title="Photo album"' : ""}>
    ${ui.header({
      title: headerTitle,
      view: "Photos",
      detail: Boolean(Ph.activeAlbumId || Ph.selecting),
      back: Boolean(Ph.activeAlbumId && !Ph.selecting),
      backAct: "ph-close-album",
      backAttrs: ui.native(browsing && "Back to albums"),
      id: "photos-header",
      actions: Ph.selecting
        ? `${ui.button({ label: Ph.selectedIds.length === currentItems.length ? "Deselect all" : "Select all", variant: "ghost", size: "sm", act: "ph-select-all", id: "ph-sel-all-btn" })}
           ${ui.button({ label: "Cancel", variant: "secondary", size: "sm", act: "ph-end-select", id: "ph-sel-cancel-btn" })}`
        : ui.iconBtn({ icon: "ellipsis", ariaLabel: "Photos tools", act: "ph-toggle-tools", attrs: ui.native(browsing && "Photos tools"), id: "ph-tools-btn" }),
    })}

    ${!Ph.activeAlbumId && !Ph.selecting ? `<div class="screen-pad" style="padding-bottom:0.5rem">
      ${ui.tabs({
        items: P.nativeSuite
          ? [["Library", "photos"], ["Albums", "layers"], ["Videos", "play"]].map(([tab, glyph]) =>
              [tab, tab, glyph, ui.native(browsing && tab)])
          : [["Library", "Library", "photos"], ["Albums", "Albums", "layers"], ["Memory", "Memory", "sparkles"]],
        active: Ph.tab,
        act: "ph-set-tab",
        ariaLabel: "Photos sections",
        id: "photos-tabs",
      })}
    </div>` : ""}

    ${gallery && Ph.searchOpen ? `<div class="screen-pad mw-inline-row">
      <input type="search" class="field" placeholder="Search photos and albums" value="${esc(Ph.search)}" data-input="ph-search" aria-label="Search photos and albums"${browsing ? ' data-native-control="Search photos and albums"' : ""} />
      ${ui.iconBtn({ icon: "x", ariaLabel: "Clear search", act: "ph-toggle-search", attrs: ui.native(browsing && "Clear search") })}
    </div>` : ""}
    <div class="screen-scroll" data-proto-id="photos-scroll">
      ${bodyHtml}
    </div>

    ${selectionBar}
    ${subOverlay}
  </div>`;
}

/* ============================================================================
   Files Renderer (Home, Categories, Breadcrumbs, Tools, Filter, Selection,
   Move/Copy Picker, Conflict, Preview, Trash & Multi-Page Scanner)
   ============================================================================ */
function sortFileItems(list, sortBy, sortDesc) {
  const dir = sortDesc ? -1 : 1;
  return [...list].sort((a, b) => {
    const aDir = a.kind === "Folder" ? 0 : 1;
    const bDir = b.kind === "Folder" ? 0 : 1;
    if (aDir !== bDir) return aDir - bDir; // Folders always first!
    if (sortBy === "ByDate") return (b.modified - a.modified) * dir;
    if (sortBy === "BySize") return (b.bytes - a.bytes) * dir;
    return a.name.localeCompare(b.name) * dir;
  });
}

function fileIconName(item) {
  if (item.kind === "Folder") return "files";
  if (item.kind === "Image") return "photos";
  if (item.kind === "Video") return "video";
  if (item.kind === "Audio") return "audioLines";
  if (item.kind === "Download") return "download";
  return "fileText";
}

function listedFilesFor(F) {
  let rows = [];
  if (F.location.kind === "Folder") {
    const targetPath = F.location.path.join("/");
    rows = F.items.filter((i) => i.path.join("/") === targetPath);
  } else if (F.location.kind === "Category") {
    const cat = F.location.cat;
    rows = F.items.filter((i) => i.kind !== "Folder" && (cat === "All" || i.category === cat || i.kind === cat));
  }
  const f = F.activeFilter;
  if (f.text.trim()) {
    const q = f.text.trim().toLowerCase();
    rows = rows.filter((i) => i.name.toLowerCase().includes(q));
  }
  if (f.kind) {
    rows = rows.filter((i) => i.kind === f.kind || i.category === f.kind);
  }
  return sortFileItems(rows, F.sortBy, F.sortDesc);
}

P.confirmFilesHandoff = (label, page) => {
  if (!P.nativeSuite || !page?.isConnected || !page.matches(".phone-main[data-native-suite]")) return false;
  const files = page.querySelector(':scope > .view-layer[data-proto-id="view-files"]');
  if (!files || files.querySelector('[data-proto-id="fl-tools-menu"], [data-proto-id="fl-pv-menu"]')) return false;
  const dialog = [...page.querySelectorAll('[role="dialog"],[role="alertdialog"],[role="menu"]')].at(-1);
  const preview = files.querySelector('[data-proto-id="files-preview-screen"]');
  const visible = el => Boolean(el?.getClientRects().length && getComputedStyle(el).visibility === "visible" &&
    !el.closest('[hidden],[inert],[aria-hidden="true"]'));
  switch (label) {
    case "Scan document":
      return !dialog && visible(files.querySelector('[data-proto-id="files-scanner-screen"] [data-act="sc-capture"]'));
    case "New folder":
      return dialog?.dataset.protoId === "files-newfolder-dialog" && files.contains(dialog) &&
        visible(dialog.querySelector('[data-input="fl-nf-input"]'));
    case "Delete":
      return dialog?.dataset.protoId === "fl-pv-del-confirm" && visible(preview) &&
        visible(dialog.querySelector('[data-act="shell-confirm-ok"]'));
    default:
      return false;
  }
};

function nativeFilesAvailable(F) {
  return P.nativeSuite && F.permission === "granted" && F.storageState === "ready" && !F.scanner &&
    !F.trashSelecting && !F.trashItemCardId && !F.destPicker && !F.conflictDialog;
}

function nativeFilesReady(F) {
  return nativeFilesAvailable(F) && !F.renameDialog && !F.newFolderDialog;
}

function localFilePath(item) {
  return [...item.path, item.name].every(part => part && part !== "." && part !== ".." && !part.includes("/"));
}

function localFileKind(item) {
  if (item.errorState || !localFilePath(item)) return "";
  if (item.textLines) return !item.remembered && item.textLines.length && /\.txt$/i.test(item.name) &&
    item.bytes > 0 && item.bytes <= 256 * 1024 ? "text" : "";
  return item.kind === "Folder" ? "folder"
    : item.pdfPages?.length ? "PDF"
    : item.kind === "Image" && item.scene ? "image" : "";
}

function previewRenameVisit(F) {
  const pv = F.preview;
  if (!pv?.visit || !nativeFilesAvailable(F) || F.toolsOpen || F.selecting || pv.editingTitle ||
      F.location.kind !== "Folder" || pv.folder !== F.location || pv.entries !== F.items ||
      pv.entry.id !== pv.id || (F.detailsId && F.detailsId !== pv.id) || !listedFilesFor(F).includes(pv.entry)) return;
  const kind = localFileKind(pv.entry);
  if ((kind === "PDF" && pv.entry.pdfPages[pv.pdfPage] !== undefined) || kind === "image") return `${pv.visit}/${pv.pdfPage}`;
}

function nativeFolderListing(F) {
  return nativeFilesReady(F) && F.location.kind === "Folder" && !F.preview &&
    !F.filterOpen && !F.activeFilter.text.trim() && !F.activeFilter.kind;
}

function canBrowseStorage(F) {
  return nativeFolderListing(F) && F.toolsOpen && F.location.path.length > 1 && !F.detailsId && !F.selecting;
}

function selectedFile(F, listed = listedFilesFor(F)) {
  if (!F.selecting || F.selectedIds.length !== 1) return;
  return listed.find(item => item.id === F.selectedIds[0] && !item.remembered && localFilePath(item));
}

function selectedVisit(F, item) {
  const { location, items, sortBy, sortDesc, viewMode, selectedIds, filterOpen } = F;
  const { text, kind } = F.activeFilter;
  const { name } = item;
  const current = () => nativeFilesAvailable(F) && !F.preview && !F.toolsOpen && F.filterOpen === filterOpen &&
    F.activeFilter.text === text && F.activeFilter.kind === kind && F.location === location && F.items === items &&
    F.sortBy === sortBy && F.sortDesc === sortDesc && F.viewMode === viewMode && F.selectedIds === selectedIds &&
    item.name === name && selectedFile(F) === item;
  return { visit: ++mediaVisit, current };
}

P.captureFileAction = (S, el, visible) => {
  const F = S.files;
  const { location, items, sortBy, sortDesc, viewMode, selectedIds, toolsVisit, filterOpen, activeFilter, detailsVisit } = F;
  const { text, kind } = activeFilter;
  const { act, id, nativeControl } = el.dataset;
  if (act === "fl-rename-cancel") {
    const dialog = F.renameDialog;
    if (!dialog) return;
    const { draft, visit, previewVisit } = dialog;
    const sameTarget = () => S.view === "Files" && S.files === F && !F.detailsId &&
      (previewVisit ? F.preview?.id === dialog.id && previewRenameVisit(F) === previewVisit : dialog.current?.());
    return {
      current: () => visible() && F.renameDialog === dialog && dialog.draft === draft && el.dataset.nativeVisit === String(visit) &&
        el.closest('[role="dialog"]')?.querySelector('[data-input="fl-rename-input"]')?.value === draft && sameTarget(),
      arrived: after => !el.isConnected && !F.renameDialog && sameTarget() &&
        (previewVisit ? after?.title === "File preview" : after?.page.dataset.protoId === "view-files" && F.selectedIds === selectedIds),
    };
  }
  const start = act === "fl-start-select";
  const toggle = act === "fl-toggle-select";
  const folder = act === "fl-open-folder";
  const opening = folder || act === "fl-open-preview";
  const details = !!F.detailsId;
  const index = Number(nativeControl.match(/ in position (\d+)$/)?.[1]) - 1;
  const ready = () => S.view === "Files" && S.files === F && F.items === items &&
    F.sortBy === sortBy && F.sortDesc === sortDesc && F.viewMode === viewMode && F.toolsVisit === toolsVisit;
  let rows;
  let entry;
  const sameListing = () => {
    if (!ready() || F.location !== location || location.kind !== "Folder" || !nativeFilesReady(F) || F.preview ||
        F.filterOpen !== filterOpen || F.activeFilter.text !== text || F.activeFilter.kind !== kind || (!opening && !nativeFolderListing(F))) return false;
    const live = listedFilesFor(F);
    rows ??= live;
    return live.length > 0 && live.length === rows.length && rows.every((item, index) => live[index] === item);
  };
  return {
    current() {
      if (!visible() || el.dataset.id !== id || !sameListing() || F.selectedIds !== selectedIds || F.toolsOpen !== start) return false;
      if (details) {
        entry = selectedFile(F, rows);
        return entry?.id === id && F.detailsId === id && F.detailsVisit === detailsVisit && detailsVisit?.current() &&
          el.dataset.nativeVisit === String(detailsVisit.visit);
      }
      if (F.detailsId || F.selecting !== (!start && !opening)) return false;
      if (!opening && !toggle) return true;
      entry = rows[index];
      if (!entry || entry.id !== id || items.find(item => item.id === id) !== entry) return false;
      const selector = toggle ? '[data-act="fl-toggle-select"]' : '[data-act="fl-open-folder"],[data-act="fl-open-preview"]';
      return nativeControl === `${toggle ? "Toggle item" : "Open " + localFileKind(entry)} in position ${index + 1}` &&
        el.closest('[data-proto-id="files-grid-view"],[data-proto-id="files-list-view"]')?.querySelectorAll(selector)[index] === el;
    },
    arrived(after) {
      if (!after || el.isConnected || !ready() || F.toolsOpen) return false;
      const enabled = label => after.controls.some(c => c.label === label && !c.disabled);
      if (act === "fl-sel-rename") return F.renameDialog?.id === id && F.renameDialog.current?.() &&
        after.title === "Rename" && enabled("Name") && enabled("Cancel");
      if (opening) {
        if (!nativeFilesReady(F) || F.selecting || F.detailsId || items.find(item => item.id === id) !== entry) return false;
        if (folder) return after.title === "Files" && enabled("Files options") && !F.preview && !F.filterOpen &&
          !F.activeFilter.text && !F.activeFilter.kind && F.location.kind === "Folder" &&
          F.location.path.join("/") === [...entry.path, entry.name].join("/");
        return after.title === "File preview" && enabled("Close preview") && F.location === location &&
          F.preview?.entry === entry && F.preview.entries === items && F.preview.folder === location && F.preview.pdfPage === 0;
      }
      if (!sameListing()) return false;
      if (act === "fl-sel-details") return after.title === "File details" && F.detailsId === selectedIds[0] && F.selectedIds === selectedIds;
      if (act === "fl-cancel-select") return !F.selecting && !F.selectedIds.length && after.controls.some(c => c.label === "Files options");
      if (after.title !== "File selection" || !F.selecting) return false;
      if (start) return !F.selectedIds.length;
      if (toggle) return F.selectedIds.includes(id) !== selectedIds.includes(id) && after.controls.some(c => c.label === nativeControl);
      return F.selectedIds.length === rows.length && rows.every((item, index) => F.selectedIds[index] === item.id);
    },
  };
};

const changeFileSelection = change => (S, el) => change(S.files, el.dataset.id);

function clearFilesFilter(F) {
  F.activeFilter = { text: "", kind: "" };
  F.filterDraft = { text: "", kind: "" };
  F.filterOpen = false;
}

function renderFilesPreview(S, ctx) {
  const F = S.files;
  const pv = F.preview;
  if (!pv) return "";
  const item = F.items.find((i) => i.id === pv.id);
  if (!item) return "";

  const ready = nativeFilesReady(F) && !item.errorState && !pv.editingTitle && !F.detailsId && !F.toolsOpen && !F.selecting;
  const preview = ready && !pv.menuOpen;
  const rename = ready && pv.menuOpen && previewRenameVisit(F);
  let contentHtml = "";
  if (item.errorState === "locked") {
    contentHtml = ui.emptyState({
      icon: "lock",
      title: "Locked PDF",
      detail: "This PDF is password-protected and can't be previewed here.",
      id: "files-preview-locked",
      action: ui.button({ label: "Open in Android", variant: "secondary", size: "sm", icon: "external", act: "toast-msg", attrs: { "data-text": "Opened in external PDF viewer" }, id: "files-pv-open-ext" }),
    });
  } else if (item.errorState === "too-large") {
    contentHtml = ui.emptyState({
      icon: "alertTriangle",
      title: "File too large",
      detail: `${item.name} (${fmtBytes(item.bytes)}) exceeds the inline preview limit.`,
      id: "files-preview-large",
    });
  } else if (item.kind === "Pdf" || item.pdfPages) {
    const pages = item.pdfPages || ["PDF document preview"];
    const pIdx = Math.max(0, Math.min(pages.length - 1, pv.pdfPage));
    contentHtml = `<div class="mw-pdf-page" data-proto-id="files-pv-pdf-page">
      <div class="mw-inline-row" style="justify-content:space-between;font-size:var(--text-xs);opacity:0.65">
        <span>${esc(item.name)}</span>
        <span>Page ${pIdx + 1} of ${pages.length}</span>
      </div>
      <div style="font-size:var(--text-sm);line-height:var(--leading-relaxed);white-space:pre-wrap;flex:1">${esc(pages[pIdx])}</div>
    </div>
    <div class="mw-inline-row" style="justify-content:space-between;margin-top:0.75rem" data-proto-id="files-pv-pdf-pager">
      ${ui.button({ label: "Previous page", variant: "secondary", size: "sm", icon: "chevronLeft", act: "fl-pv-pdf-prev", attrs: ui.native(preview && pIdx > 0 && "Previous page"), disabled: pIdx === 0, id: "fl-pv-prev-page" })}
      <span style="font-size:var(--text-sm);font-weight:var(--weight-semibold)" data-proto-id="fl-pv-page-label">Page ${pIdx + 1} of ${pages.length}</span>
      ${ui.button({ label: "Next page", variant: "secondary", size: "sm", icon: "chevronRight", act: "fl-pv-pdf-next", attrs: ui.native(preview && pIdx < pages.length - 1 && "Next page"), disabled: pIdx >= pages.length - 1, id: "fl-pv-next-page" })}
    </div>`;
  } else if (item.textLines) {
    // White paper 8-line TextCards
    const cards = [];
    for (let i = 0; i < item.textLines.length; i += 8) {
      cards.push(item.textLines.slice(i, i + 8));
    }
    contentHtml = cards.map((chunk, ci) => `<div class="mw-paper-card" data-proto-id="files-pv-textcard-${ci}">${esc(chunk.join("\n"))}</div>`).join("");
  } else if (item.kind === "Image") {
    contentHtml = `<div style="border-radius:var(--radius-lg);overflow:hidden;aspect-ratio:4/3" data-proto-id="files-pv-image">${renderPhotoScene(item.scene || "sunset", "mw-scene")}</div>`;
  } else if (item.kind === "Audio" || item.kind === "Video") {
    const dur = item.duration || 60;
    contentHtml = `<div class="mw-media-player" data-proto-id="files-pv-media">
      ${item.kind === "Video" ? `<div style="border-radius:var(--radius-md);overflow:hidden;aspect-ratio:16/9">${renderPhotoScene(item.scene || "park", "mw-scene")}</div>` : `<div style="text-align:center;padding:1.25rem 0">${icon("audioLines", "ico-xl")}</div>`}
      <div class="mw-inline-row">
        ${ui.iconBtn({ icon: pv.mediaPlaying ? "pause" : "play", variant: "primary", ariaLabel: pv.mediaPlaying ? "Pause" : "Play", act: "fl-pv-media-toggle", id: "fl-pv-media-play" })}
        <input type="range" class="mw-range" min="0" max="${dur}" value="${pv.mediaPos}" data-input="fl-pv-media-seek" data-proto-id="fl-pv-media-slider" aria-label="Playback position" />
        <span class="tabular" style="font-size:var(--text-xs)">${ui.fmtTime(pv.mediaPos)} / ${ui.fmtTime(dur)}</span>
      </div>
    </div>`;
  } else {
    contentHtml = ui.emptyState({ icon: "fileText", title: "Can't preview file", detail: `${item.name} · ${fmtBytes(item.bytes)}`, id: "files-pv-unsupported" });
  }

  return `<div class="mw-full-overlay" data-proto-id="files-preview-screen"${preview ? ' role="dialog" data-native-title="File preview"' : ""}>
    ${ui.header({
      title: item.name,
      detail: true,
      back: true,
      backAct: "fl-pv-close",
      backAttrs: ui.native(preview && "Close preview"),
      backLabel: "Close preview",
      id: "files-preview-header",
      titleControl: pv.editingTitle
        ? `<div class="mw-inline-row"><input type="text" class="field" style="min-height:2.5rem" value="${esc(pv.titleDraft)}" data-input="fl-pv-title-input" data-enter="fl-pv-title-save" data-proto-id="fl-pv-title-input" aria-label="Rename file" />${ui.button({ label: "Save", variant: "primary", size: "sm", act: "fl-pv-title-save", id: "fl-pv-title-save" })}</div>`
        : `<button type="button" style="text-align:left;width:100%" data-act="fl-pv-title-edit" data-proto-id="fl-pv-title-btn"><span class="truncate" style="display:block;font-family:var(--font-display);font-size:var(--text-xl);font-weight:var(--weight-light)">${esc(item.name)}</span></button>`,
      actions: ui.iconBtn({ icon: "ellipsis", ariaLabel: "File actions", act: "fl-pv-toggle-menu", attrs: ui.native(preview && "File actions"), id: "fl-pv-menu-btn" }),
    })}

    <div class="screen-scroll screen-pad" data-proto-id="files-preview-scroll">
      ${contentHtml}
    </div>

    ${pv.menuOpen ? `<div class="mw-popover-backdrop" data-act="fl-pv-toggle-menu" data-proto-id="fl-pv-menu-backdrop">
      <div class="mw-menu-panel" role="menu" aria-label="File actions" data-stop="1" data-proto-id="fl-pv-menu"${ready ? ' data-native-title="File actions"' : ""}>
        <button type="button" class="mw-menu-item" data-act="fl-pv-share" data-proto-id="fl-pvm-share">${icon("share", "ico-sm")} Share</button>
        <button type="button" class="mw-menu-item" data-act="fl-pv-email" data-proto-id="fl-pvm-email">${icon("inbox", "ico-sm")} Email</button>
        <button type="button" class="mw-menu-item" data-act="fl-pv-ask" data-proto-id="fl-pvm-ask">${icon("sparkles", "ico-sm")} Ask Alpha</button>
        <button type="button" class="mw-menu-item" data-act="fl-pv-messages" data-proto-id="fl-pvm-msg">${icon("messages", "ico-sm")} Use in Messages</button>
        <button type="button" class="mw-menu-item" data-act="fl-pv-title-edit" data-proto-id="fl-pvm-rename"${rename ? ` data-native-control="Rename" data-native-review="true" data-native-visit="${rename}"` : ""}>${icon("pencil", "ico-sm")} Rename</button>
        <button type="button" class="mw-menu-item" data-act="fl-pv-details" data-proto-id="fl-pvm-details"${ready ? ' data-native-control="Details"' : ""}>${icon("info", "ico-sm")} Details</button>
        <button type="button" class="mw-menu-item" data-act="toast-msg" data-text="Opened in Android" data-proto-id="fl-pvm-android">${icon("external", "ico-sm")} Open in Android</button>
        <div class="mw-menu-sep"></div>
        <button type="button" class="mw-menu-item destructive" data-act="fl-pv-delete" data-proto-id="fl-pvm-delete"${ready ? ` data-native-control="Delete" data-native-review="true" data-native-visit="${pv.visit}"` : ""}>${icon("trash", "ico-sm")} Delete</button>
      </div>
    </div>` : ""}
  </div>`;
}

function renderFilesScanner(S, ctx) {
  const sc = S.files.scanner;
  if (!sc) return "";

  // Sub-view 1: ScanCorrection (4 corner handles + SVG quad + Rotate 0/90/180/270)
  if (sc.correctingIdx !== null) {
    const pg = sc.pages[sc.correctingIdx];
    if (pg) {
      const pts = pg.corners;
      const poly = `${pts.tl.x},${pts.tl.y} ${pts.tr.x},${pts.tr.y} ${pts.br.x},${pts.br.y} ${pts.bl.x},${pts.bl.y}`;
      const selCorner = sc.activeCorner || "tl";
      return `<div class="mw-full-overlay" data-proto-id="files-scan-correction">
        ${ui.header({
          title: `Correct page ${sc.correctingIdx + 1}`,
          detail: true,
          back: true,
          backAct: "sc-correct-cancel",
          id: "sc-corr-header",
          actions: ui.button({ label: "Apply", variant: "primary", size: "sm", act: "sc-correct-apply", id: "sc-corr-apply" }),
        })}
        <div class="screen-scroll screen-pad" data-proto-id="sc-corr-body">
          <div class="mw-scan-quad-box" data-proto-id="sc-corr-quad">
            <svg viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true" style="transform:rotate(${pg.rotate}deg)">
              <rect width="100" height="100" fill="oklch(0.18 0 0)"/>
              <rect x="12" y="10" width="76" height="80" rx="2" fill="oklch(0.96 0.005 90)"/>
              <polygon points="${poly}" fill="oklch(0.5 0.25 264 / 0.16)" stroke="var(--alpha)" stroke-width="1.4"/>
            </svg>
            ${["tl", "tr", "br", "bl"].map((k) => `<button type="button" class="mw-scan-handle${selCorner === k ? " active" : ""}" style="left:${pts[k].x}%;top:${pts[k].y}%" data-act="sc-select-corner" data-corner="${k}" aria-label="Corner ${k.toUpperCase()}" data-proto-id="sc-corner-${k}">${k.toUpperCase()}</button>`).join("")}
          </div>
          <div class="card" data-proto-id="sc-corr-controls">
            <div style="font-size:var(--text-xs);color:var(--muted-foreground)">Nudge selected corner (${selCorner.toUpperCase()})</div>
            <div class="mw-inline-wrap">
              ${ui.button({ label: "Left", variant: "secondary", size: "sm", icon: "arrowLeft", act: "sc-nudge-corner", attrs: { "data-dx": -4, "data-dy": 0 }, id: "sc-nudge-l" })}
              ${ui.button({ label: "Right", variant: "secondary", size: "sm", icon: "arrowRight", act: "sc-nudge-corner", attrs: { "data-dx": 4, "data-dy": 0 }, id: "sc-nudge-r" })}
              ${ui.button({ label: "Up", variant: "secondary", size: "sm", icon: "arrowUp", act: "sc-nudge-corner", attrs: { "data-dx": 0, "data-dy": -4 }, id: "sc-nudge-u" })}
              ${ui.button({ label: "Down", variant: "secondary", size: "sm", icon: "arrowDown", act: "sc-nudge-corner", attrs: { "data-dx": 0, "data-dy": 4 }, id: "sc-nudge-d" })}
            </div>
            <div class="mw-inline-wrap">
              ${[0, 90, 180, 270].map((deg) => ui.chip({
                label: `Rotate ${deg}°`,
                active: pg.rotate === deg,
                act: "sc-set-rotate",
                attrs: { "data-deg": deg },
                id: `sc-rot-${deg}`,
              })).join("")}
            </div>
          </div>
        </div>
      </div>`;
    }
  }

  // Sub-view 2: Searchable PDF review (ScanSearchable)
  if (sc.searchableOpen) {
    return `<div class="mw-full-overlay" data-proto-id="files-scan-searchable">
      ${ui.header({
        title: "Searchable PDF",
        detail: true,
        back: true,
        backAct: "sc-searchable-close",
        id: "sc-search-header",
        actions: ui.button({ label: "Save PDF", variant: "primary", size: "sm", act: "sc-save-pdf", attrs: { "data-searchable": "1" }, id: "sc-searchable-save" }),
      })}
      <div class="screen-scroll screen-pad" data-proto-id="sc-search-body">
        ${ui.banner({ variant: "info", text: "Review recognized OCR text per page before embedding into the PDF.", id: "sc-search-banner" })}
        ${sc.pages.map((pg, idx) => `<div class="card" data-proto-id="sc-search-page-${idx}">
          <div class="mw-inline-row" style="justify-content:space-between">
            <strong>Page ${idx + 1}</strong>
            <label class="mw-inline-row" style="font-size:var(--text-xs)">
              <span>Keep text</span>
              ${ui.switchEl({ checked: pg.keepText, ariaLabel: `Keep text for page ${idx + 1}`, act: "sc-toggle-keep-text", attrs: { "data-idx": idx }, id: `sc-keep-text-${idx}` })}
            </label>
          </div>
          <textarea class="field" data-input="sc-ocr-input" data-idx="${idx}" data-proto-id="sc-search-ocr-${idx}" aria-label="OCR text page ${idx + 1}">${esc(pg.ocr)}</textarea>
        </div>`).join("")}
      </div>
    </div>`;
  }

  return `<div class="mw-full-overlay" data-proto-id="files-scanner-screen">
    ${ui.header({
      title: "Scan document",
      detail: true,
      back: true,
      backAct: "sc-close",
      id: "files-scan-header",
      actions: `${ui.button({ label: "Save PDF", variant: "primary", size: "sm", act: "sc-save-pdf", disabled: sc.pages.length === 0, id: "sc-save-pdf-btn" })}`,
    })}
    <div class="screen-scroll screen-pad" data-proto-id="files-scan-body">
      <div class="mw-inline-row" style="justify-content:space-between">
        <span class="mw-badge alpha">${sc.pages.length}/12 pages · On device</span>
        <div class="mw-inline-row">
          ${ui.button({ label: "Capture page", variant: "primary", size: "sm", icon: "camera", act: "sc-capture", id: "sc-capture-btn" })}
          ${ui.button({ label: "Add image", variant: "secondary", size: "sm", icon: "photos", act: "sc-add-image", id: "sc-add-img-btn" })}
        </div>
      </div>

      <div class="mw-inline-wrap" data-proto-id="sc-draft-options">
        ${ui.button({ label: "Save draft", variant: "ghost", size: "sm", act: "sc-save-draft", disabled: sc.pages.length === 0, id: "sc-save-draft" })}
        ${S.files.savedScanDraft ? ui.button({ label: "Resume draft", variant: "secondary", size: "sm", act: "sc-resume-draft", id: "sc-resume-draft" }) : ""}
        ${S.files.savedScanDraft ? ui.button({ label: "Delete draft", variant: "ghost", size: "sm", act: "sc-delete-draft-confirm", id: "sc-del-draft" }) : ""}
        ${ui.button({ label: "Searchable PDF", variant: "secondary", size: "sm", icon: "fileText", act: "sc-searchable-open", disabled: sc.pages.length === 0, id: "sc-searchable-btn" })}
      </div>

      ${sc.pages.length === 0
        ? ui.emptyState({ icon: "scan", title: "No pages scanned", detail: "Capture a page or add an image to build a PDF.", id: "sc-empty" })
        : sc.pages.map((pg, idx) => `<div class="card" data-proto-id="sc-page-card-${idx}">
            <div class="mw-inline-row" style="justify-content:space-between">
              <strong>Page ${idx + 1} · ${pg.rotate}°</strong>
              <div class="mw-inline-row">
                ${ui.iconBtn({ icon: "arrowUp", ariaLabel: "Move earlier", act: "sc-move-page", attrs: { "data-idx": idx, "data-dir": -1 }, disabled: idx === 0, id: `sc-up-${idx}` })}
                ${ui.iconBtn({ icon: "arrowDown", ariaLabel: "Move later", act: "sc-move-page", attrs: { "data-idx": idx, "data-dir": 1 }, disabled: idx === sc.pages.length - 1, id: `sc-down-${idx}` })}
                ${ui.iconBtn({ icon: "trash", ariaLabel: "Remove page", act: "sc-remove-page", attrs: { "data-idx": idx }, id: `sc-rem-${idx}` })}
              </div>
            </div>
            <div style="height:8rem;border-radius:var(--radius-md);overflow:hidden;transform:rotate(${pg.rotate}deg)">${renderPhotoScene(pg.scene, "mw-scene")}</div>
            <div class="mw-inline-wrap">
              ${ui.button({ label: "Correct page", variant: "secondary", size: "sm", icon: "crop", act: "sc-correct-open", attrs: { "data-idx": idx }, id: `sc-corr-btn-${idx}` })}
              ${ui.button({ label: "Read text", variant: "secondary", size: "sm", icon: "fileText", act: "sc-toggle-ocr", attrs: { "data-idx": idx }, id: `sc-ocr-btn-${idx}` })}
              ${ui.button({ label: "Retake", variant: "ghost", size: "sm", icon: "refresh", act: "sc-retake-page", attrs: { "data-idx": idx }, id: `sc-retake-${idx}` })}
            </div>
            ${pg.ocrOpen ? `<div style="display:flex;flex-direction:column;gap:0.5rem" data-proto-id="sc-ocr-box-${idx}">
              <textarea class="field" data-input="sc-ocr-input" data-idx="${idx}" data-proto-id="sc-ocr-ta-${idx}" aria-label="Recognized text">${esc(pg.ocr)}</textarea>
              <div class="mw-inline-wrap">
                ${ui.button({ label: "Copy text", variant: "secondary", size: "sm", icon: "copy", act: "toast-msg", attrs: { "data-text": "Scanned text copied" }, id: `sc-copy-${idx}` })}
                ${ui.button({ label: "Review links", variant: "secondary", size: "sm", icon: "link", act: "sc-open-links", id: `sc-links-${idx}` })}
                ${ui.button({ label: "Suggest event", variant: "secondary", size: "sm", icon: "calendar", act: "sc-open-event", id: `sc-event-${idx}` })}
                ${ui.button({ label: "Make note", variant: "secondary", size: "sm", icon: "notes", act: "sc-open-note", id: `sc-note-${idx}` })}
              </div>
            </div>` : ""}
          </div>`).join("")}
    </div>

    ${sc.modal === "links" ? ui.dialog({
      id: "sc-links-dialog",
      title: "Scanned links",
      description: "Links detected in your scanned document:",
      scrimAct: "sc-close-modal",
      body: ui.listGroup({
        id: "sc-links-list",
        rows: [ui.listRow({
          title: "https://alpha.local/guide",
          detail: "Detected on Page 1",
          leading: icon("link", "ico-sm"),
          act: "sc-open-link-browser",
          attrs: { "data-url": "https://alpha.local/guide" },
          id: "sc-link-row-0",
        })],
      }),
      actions: ui.button({ label: "Close", variant: "secondary", act: "sc-close-modal", id: "sc-links-close" }),
    }) : ""}

    ${sc.modal === "event" ? ui.dialog({
      id: "sc-event-dialog",
      title: "Review in Calendar",
      description: "Detected event: Dentist Follow-Up · Dec 18, 2:00 PM",
      scrimAct: "sc-close-modal",
      actions: `${ui.button({ label: "Cancel", variant: "secondary", act: "sc-close-modal", id: "sc-ev-cancel" })}
                ${ui.button({ label: "Open Calendar", variant: "primary", act: "sc-send-calendar", id: "sc-ev-open" })}`,
    }) : ""}

    ${sc.modal === "note" ? ui.dialog({
      id: "sc-note-dialog",
      title: "Make note",
      description: "Save scanned OCR text as a new note in Alpha Notes?",
      scrimAct: "sc-close-modal",
      actions: `${ui.button({ label: "Cancel", variant: "secondary", act: "sc-close-modal", id: "sc-note-cancel" })}
                ${ui.button({ label: "Save note", variant: "primary", act: "sc-send-note", id: "sc-note-save" })}`,
    }) : ""}
  </div>`;
}

function renderFiles(S, ctx) {
  const F = S.files;
  const loc = F.location;
  const homeSearch = P.nativeSuite && loc.kind === "Home" && F.filterOpen && F.filterDraft.text.trim() !== "";
  const isHome = loc.kind === "Home" && !homeSearch;
  const isTrash = loc.kind === "Trash";
  const isBrowse = loc.kind === "Folder" || loc.kind === "Category" || homeSearch;
  const listed = homeSearch ? listedFilesFor({ ...F, location: { kind: "Category", cat: "All" } })
    : isBrowse ? listedFilesFor(F) : [];
  const native = nativeFilesReady(F) && !F.preview && !F.detailsId && !F.selecting;
  const main = native && !F.toolsOpen;
  const tools = native && F.toolsOpen;
  const filter = main && F.filterOpen;
  const selectable = nativeFolderListing(F) && listed.length > 0;
  const selection = selectable && F.selecting && !F.toolsOpen;
  const choosing = selection && !F.detailsId;
  const nested = choosing && loc.path.length > 1;
  const selectedItem = selection && selectedFile(F, listed);
  const rowStory = 'spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"';
  const selectionTarget = label => label ? { ...ui.native(label), "data-story": rowStory, "data-quint": "screenStepAllowed" } : {};
  const rowLabel = (item, index) => {
    if (nested && !item.remembered && localFilePath(item)) return `Toggle item in position ${index + 1}`;
    if (!main || loc.kind !== "Folder") return "";
    const kind = localFileKind(item);
    return kind ? `Open ${kind} in position ${index + 1}` : "";
  };

  const headerTitle = F.selecting
    ? `${F.selectedIds.length} selected`
    : F.trashSelecting
      ? `${F.trashSelectedIds.length} selected`
      : isHome
        ? "Files"
        : isTrash
          ? "Trash"
          : homeSearch ? "All files"
          : loc.kind === "Category"
            ? (loc.cat === "All" ? "All files" : loc.cat === "Download" ? "Downloads" : `${loc.cat}s`)
            : loc.path[loc.path.length - 1];

  let bodyHtml = "";
  if (F.permission === "denied") {
    bodyHtml = ui.emptyState({
      icon: "lock",
      title: "Allow all files access",
      detail: "Alpha Files needs storage permission to browse folders on this phone.",
      id: "files-perm-denied",
      action: `<div class="mw-inline-wrap" style="justify-content:center;margin-top:0.5rem">
        ${ui.button({ label: "Allow", variant: "primary", size: "sm", act: "fl-grant-perm", id: "fl-perm-allow" })}
        ${ui.button({ label: "Open Settings", variant: "secondary", size: "sm", act: "nav", attrs: { "data-view": "Settings" }, id: "fl-perm-settings" })}
      </div>`,
    });
  } else if (F.storageState === "loading") {
    bodyHtml = ui.loadingSkeleton({ rows: 5, id: "files-loading-skel" });
  } else if (F.storageState === "unavailable") {
    bodyHtml = ui.emptyState({
      icon: "hardDrive",
      title: "Storage unavailable",
      detail: "Shared storage is currently unavailable.",
      id: "files-storage-unavailable",
      action: ui.button({ label: "Retry", variant: "primary", size: "sm", act: "fl-retry-storage", id: "fl-unavail-retry" }),
    });
  } else if (F.storageState === "unreadable" || F.storageState === "error") {
    bodyHtml = ui.emptyState({
      icon: "alertCircle",
      title: F.storageState === "unreadable" ? "Storage unreadable" : "Couldn't load folder",
      detail: "Try again to read this folder.",
      id: "files-storage-error",
      action: ui.button({ label: "Retry", variant: "primary", size: "sm", act: "fl-retry-storage", id: "fl-err-retry" }),
    });
  } else if (isHome) {
    // Real Files Home Browse: Categories, Storage, Trash, Recent
    const allFiles = F.items.filter((i) => i.kind !== "Folder");
    const catDefs = [
      ["All", "All files", "files"],
      ["Download", "Downloads", "download"],
      ["Image", "Images", "photos"],
      ["Video", "Videos", "video"],
      ["Audio", "Audio", "audioLines"],
      ["Document", "Documents", "fileText"],
    ];
    bodyHtml = `<div class="screen-pad" data-proto-id="files-home">
      ${ui.listGroup({
        heading: "Categories",
        id: "files-home-categories",
        rows: catDefs.map(([key, label, ico]) => {
          const matching = key === "All" ? allFiles : allFiles.filter((i) => i.category === key || i.kind === key);
          const totalBytes = matching.reduce((acc, x) => acc + (x.bytes || 0), 0);
          return ui.listRow({
            title: esc(label),
            detail: `${matching.length} ${matching.length === 1 ? "item" : "items"} · ${fmtBytes(totalBytes)}`,
            leading: `<span class="list-row-icon">${icon(ico, "ico-sm")}</span>`,
            trailing: icon("chevronRight", "ico-sm"),
            act: P.nativeSuite && key === "All" ? "fl-open-root" : "fl-open-category",
            attrs: { "data-cat": key, ...ui.native(main && label) },
            id: `fl-cat-${key.toLowerCase()}`,
          });
        }),
      })}

      <section class="list-section" data-proto-id="files-home-storage">
        <h2 class="list-heading">Storage</h2>
        <div class="list-group">
          <button type="button" class="list-row" style="flex-direction:column;align-items:stretch;gap:0.5rem;padding:0.875rem 1rem" data-act="fl-open-root" data-proto-id="fl-storage-internal"${main ? ' data-native-control="Internal storage"' : ""}>
            <div class="mw-inline-row" style="justify-content:space-between">
              <span class="mw-inline-row">${icon("hardDrive", "ico-sm")} <strong>Internal storage</strong></span>
              <span style="font-size:var(--text-xs);color:var(--muted-foreground)">42.8 GB free of 128 GB</span>
            </div>
            ${ui.progress({ value: 85.2, max: 128, label: "Internal storage usage", id: "fl-storage-progress" })}
          </button>
          ${ui.listRow({
            title: "Trash",
            detail: `${F.trash.length} ${F.trash.length === 1 ? "item" : "items"}`,
            leading: `<span class="list-row-icon">${icon("trash", "ico-sm")}</span>`,
            trailing: icon("chevronRight", "ico-sm"),
            act: "fl-open-trash",
            attrs: ui.native(main && "Trash"),
            id: "fl-home-trash-row",
          })}
        </div>
      </section>

      ${ui.listGroup({
        heading: "Recent",
        id: "files-home-recent",
        rows: F.recent.map((r) => ui.listRow({
          title: esc(r.name),
          detail: r.lapsed ? `Access lapsed · ${r.when}` : `Opened ${r.when}`,
          leading: icon(r.lapsed ? "alertCircle" : "fileText", "ico-sm"),
          trailing: r.lapsed
            ? ui.button({ label: "Select again", variant: "secondary", size: "sm", act: "fl-recent-regrant", attrs: { "data-id": r.id }, id: `fl-regrant-${r.id}` })
            : icon("chevronRight", "ico-sm"),
          act: r.lapsed ? undefined : "fl-open-preview",
          attrs: r.lapsed ? undefined : { "data-id": r.id },
          id: `fl-recent-${r.id}`,
        })),
      })}
    </div>`;
  } else if (isTrash) {
    // Full Trash screen
    bodyHtml = `<div class="screen-pad" data-proto-id="files-trash-screen">
      <div class="mw-inline-wrap" data-proto-id="files-trash-actions">
        ${ui.button({ label: "Refresh", variant: "secondary", size: "sm", icon: "refresh", act: "toast-msg", attrs: { "data-text": "Trash refreshed" }, id: "fl-tr-refresh" })}
        ${ui.button({ label: "Restore all", variant: "secondary", size: "sm", icon: "undo", act: "fl-trash-restore-all", disabled: F.trash.length === 0, id: "fl-tr-restore-all" })}
        ${ui.button({ label: "Empty", variant: "destructive", size: "sm", icon: "trash", act: "fl-trash-empty-confirm", disabled: F.trash.length === 0, id: "fl-tr-empty" })}
        ${ui.button({ label: F.trashSelecting ? "Done" : "Select items", variant: "ghost", size: "sm", act: "fl-trash-toggle-select", disabled: F.trash.length === 0, id: "fl-tr-select" })}
      </div>
      ${F.trash.length === 0
        ? ui.emptyState({ icon: "trash", title: "Trash is empty", detail: "Items moved to Trash stay for 30 days.", id: "fl-trash-empty" })
        : ui.listGroup({
            id: "files-trash-list",
            rows: F.trash.map((t) => {
              const sel = F.trashSelectedIds.includes(t.id);
              return ui.listRow({
                title: esc(t.name),
                detail: `${fmtBytes(t.bytes)} · ${esc(t.origPath)} · ${t.daysLeft}d left`,
                leading: F.trashSelecting
                  ? `<span class="mw-photo-check${sel ? " checked" : ""}" style="position:static">${sel ? icon("check", "ico-xs") : ""}</span>`
                  : icon(fileIconName(t), "ico-sm"),
                trailing: F.trashSelecting ? "" : icon("chevronRight", "ico-sm"),
                act: F.trashSelecting ? "fl-trash-pick" : "fl-trash-open-card",
                attrs: { "data-id": t.id },
                selected: sel,
                id: `fl-tr-row-${t.id}`,
              });
            }),
          })}
    </div>`;
  } else {
    // Folder / Category Browse view
    const hasFilter = Boolean(F.activeFilter.text.trim() || F.activeFilter.kind);
    const kindChoices = [["", "Any kind"], ["Image", "Images"], ["Video", "Videos"], ["Audio", "Audio"], ["Document", "Documents"], ["Pdf", "PDFs"]];

    bodyHtml = `
      ${loc.kind === "Folder" && !(P.nativeSuite && F.selecting) ? `<nav class="mw-breadcrumbs" aria-label="Folder path" data-keep-scroll data-proto-id="files-breadcrumbs">
        ${loc.path.map((seg, i) => `
          ${i > 0 ? `<span aria-hidden="true">›</span>` : ""}
          ${i === loc.path.length - 1
            ? `<span class="mw-crumb-btn current" aria-current="page" data-proto-id="fl-crumb-${i}">${esc(seg)}</span>`
            : `<button type="button" class="mw-crumb-btn" data-act="fl-open-crumb" data-idx="${i}" data-proto-id="fl-crumb-${i}"${main ? ` data-native-control="${i === 0 ? "Internal storage" : "Open breadcrumb in position " + (i + 1)}"` : ""}>${esc(seg)}</button>`}
        `).join("")}
      </nav>` : ""}

      ${F.filterOpen && !P.nativeSuite ? `<div class="screen-pad" style="padding-bottom:0.5rem" data-proto-id="files-filter-form">
        <div class="mw-inline-row">
          <input type="search" class="field" placeholder="Filter files…" value="${esc(F.filterDraft.text)}" data-input="fl-filter-text" data-enter="fl-filter-apply" data-proto-id="fl-filter-input" aria-label="Filter files" />
          ${ui.button({ label: "Apply filter", variant: "outline", size: "sm", act: "fl-filter-apply", id: "fl-filter-apply" })}
          ${ui.iconBtn({ icon: "x", ariaLabel: "Close filter", act: "fl-filter-close", id: "fl-filter-close" })}
        </div>
        <div class="mw-inline-wrap" role="group" aria-label="Kind" data-proto-id="fl-filter-kinds">
          ${kindChoices.map(([val, lbl]) => ui.chip({
            label: lbl,
            active: F.filterDraft.kind === val,
            act: "fl-filter-kind",
            attrs: { "data-kind": val },
            id: `fl-fkind-${val || "any"}`,
          })).join("")}
        </div>
      </div>` : ""}

      ${hasFilter && !P.nativeSuite ? `<div class="screen-pad" style="padding-bottom:0.5rem">
        ${ui.chip({
          label: `Filter: ${[F.activeFilter.text, F.activeFilter.kind].filter(Boolean).join(" · ")}`,
          active: true,
          clearAct: "fl-filter-clear",
          id: "fl-active-filter-chip",
        })}
      </div>` : ""}

      ${listed.length === 0
        ? ui.emptyState({
            icon: "files",
            title: hasFilter ? "No matching files" : (loc.kind === "Folder" ? "Empty folder" : `No ${headerTitle.toLowerCase()}`),
            detail: hasFilter ? "Clear or adjust the filter." : "Use the tools menu to create a folder or scan a document.",
            id: "files-list-empty",
          })
        : F.viewMode === "grid"
          ? `<div class="mw-files-grid" data-proto-id="files-grid-view">
              ${listed.map((item, index) => {
                const sel = F.selectedIds.includes(item.id);
                const label = rowLabel(item, index);
                return `<button type="button" class="mw-file-grid-card${sel ? " selected" : ""}" data-act="${F.selecting ? "fl-toggle-select" : (item.kind === "Folder" ? "fl-open-folder" : "fl-open-preview")}" data-id="${esc(item.id)}" data-proto-id="fl-grid-${esc(item.id)}"${label ? ` data-native-control="${label}" data-story='${rowStory}' data-quint="screenStepAllowed"` : ""}>
                  ${icon(fileIconName(item), "ico-lg")}
                  <span class="mw-file-grid-name">${esc(item.name)}</span>
                  <span style="font-size:var(--text-2xs);color:var(--muted-foreground)">${item.kind === "Folder" ? "Folder" : fmtBytes(item.bytes)}</span>
                </button>`;
              }).join("")}
            </div>`
          : `<div class="screen-pad">
              ${ui.listGroup({
                id: "files-list-view",
                rows: listed.map((item, index) => {
                  const sel = F.selectedIds.includes(item.id);
                  const label = rowLabel(item, index);
                  return ui.listRow({
                    title: esc(item.name),
                    detail: item.kind === "Folder" ? `Folder · ${item.modifiedLabel}` : `${fmtBytes(item.bytes)} · ${item.modifiedLabel}`,
                    leading: F.selecting
                      ? `<span class="mw-photo-check${sel ? " checked" : ""}" style="position:static">${sel ? icon("check", "ico-xs") : ""}</span>`
                      : `<span class="list-row-icon">${icon(fileIconName(item), "ico-sm")}</span>`,
                    trailing: F.selecting ? "" : icon("chevronRight", "ico-sm"),
                    act: F.selecting ? "fl-toggle-select" : (item.kind === "Folder" ? "fl-open-folder" : "fl-open-preview"),
                    attrs: { "data-id": item.id, ...selectionTarget(label) },
                    selected: sel,
                    id: `fl-row-${item.id}`,
                  });
                }),
              })}
            </div>`}
    `;
  }

  // Selection bars
  let selectionBar = "";
  if (F.selecting) {
    const n = F.selectedIds.length;
    selectionBar = `<div class="mw-selection-toolbar" role="toolbar" aria-label="Files selection bar" data-proto-id="files-selection-bar">
      <button type="button" class="mw-selection-tool" data-act="fl-sel-share"${n === 0 ? " disabled" : ""} data-proto-id="fl-sel-share">${icon("share", "ico-sm")}<span>Share</span></button>
      <button type="button" class="mw-selection-tool" data-act="fl-sel-move"${n === 0 ? " disabled" : ""} data-proto-id="fl-sel-move">${icon("forward", "ico-sm")}<span>Move</span></button>
      <button type="button" class="mw-selection-tool" data-act="fl-sel-copy"${n === 0 ? " disabled" : ""} data-proto-id="fl-sel-copy">${icon("copy", "ico-sm")}<span>Copy</span></button>
      <button type="button" class="mw-selection-tool" data-act="fl-sel-rename"${n !== 1 ? " disabled" : ""} data-proto-id="fl-sel-rename">${icon("pencil", "ico-sm")}<span>Rename</span></button>
      <button type="button" class="mw-selection-tool" data-act="fl-sel-details"${n !== 1 ? " disabled" : ""} data-proto-id="fl-sel-details"${ui.attrStr(selectionTarget(choosing && selectedItem && "Details"))}>${icon("info", "ico-sm")}<span>Details</span></button>
      <button type="button" class="mw-selection-tool destructive" data-act="fl-sel-delete"${n === 0 ? " disabled" : ""} data-proto-id="fl-sel-delete">${icon("trash", "ico-sm")}<span>Delete</span></button>
    </div>`;
  } else if (F.trashSelecting) {
    const n = F.trashSelectedIds.length;
    selectionBar = `<div class="mw-selection-toolbar" role="toolbar" aria-label="Trash selection bar" data-proto-id="files-trash-sel-bar">
      <button type="button" class="mw-selection-tool" data-act="fl-trash-sel-restore"${n === 0 ? " disabled" : ""} data-proto-id="fl-tr-sel-restore">${icon("undo", "ico-sm")}<span>Restore</span></button>
      <button type="button" class="mw-selection-tool destructive" data-act="fl-trash-sel-delete"${n === 0 ? " disabled" : ""} data-proto-id="fl-tr-sel-del">${icon("trash", "ico-sm")}<span>Delete forever</span></button>
    </div>`;
  }

  // Overlays: Tools menu, Details card, Rename, New folder, Move/Copy destination picker, Name Conflict, Trash item card, Preview, Scanner
  let subOverlay = "";
  if (F.toolsOpen) {
    const sortDefs = [
      ["ByName", false, "Name A–Z"],
      ["ByName", true, "Name Z–A"],
      ["ByDate", false, "Newest first"],
      ["ByDate", true, "Oldest first"],
      ["BySize", false, "Largest first"],
      ["BySize", true, "Smallest first"],
    ];
    subOverlay += `<div class="mw-popover-backdrop" data-act="fl-toggle-tools" data-proto-id="fl-tools-backdrop">
      <div class="mw-menu-panel" role="menu" aria-label="Files tools" data-stop="1" data-proto-id="fl-tools-menu"${tools ? ' data-native-title="Files tools"' : ""}>
        <button type="button" class="mw-menu-item" data-act="sc-open" data-proto-id="fl-tool-scan"${tools && isHome ? ` data-native-control="Scan document" data-native-review="true" data-native-visit="${F.toolsVisit}"` : ""}>${icon("scan", "ico-sm")} Scan document</button>
        <button type="button" class="mw-menu-item" data-act="fl-open-remember" data-proto-id="fl-tool-remember">${icon("fileText", "ico-sm")} Open and remember a file</button>
        ${loc.kind === "Folder" || (tools && loc.kind === "Home") ? `<button type="button" class="mw-menu-item" data-act="fl-new-folder-open" data-proto-id="fl-tool-new-folder"${tools ? ` data-native-control="New folder" data-native-review="true" data-native-visit="${F.toolsVisit}"` : ""}>${icon("folderPlus", "ico-sm")} New folder</button>` : ""}
        ${isBrowse ? `<button type="button" class="mw-menu-item" data-act="fl-toggle-view-mode" data-proto-id="fl-tool-viewmode"${tools ? ` data-native-control="${F.viewMode === "grid" ? "List view" : "Grid view"}"` : ""}>${icon(F.viewMode === "grid" ? "list" : "grid", "ico-sm")} ${F.viewMode === "grid" ? "List view" : "Grid view"}</button>
          <button type="button" class="mw-menu-item" data-act="fl-start-select" data-proto-id="fl-tool-select"${ui.attrStr(selectionTarget(tools && selectable && "Select"))}>${icon("clipboardCheck", "ico-sm")} Select</button>
          ` : ""}
        ${isBrowse || tools ? `<button type="button" class="mw-menu-item" data-act="fl-filter-open" data-proto-id="fl-tool-filter"${tools ? ' data-native-control="Filter files"' : ""}>${icon("filter", "ico-sm")} Filter files</button>` : ""}
        <button type="button" class="mw-menu-item" data-act="fl-refresh" data-proto-id="fl-tool-refresh">${icon("refresh", "ico-sm")} Refresh</button>
        ${(P.nativeSuite ? canBrowseStorage(F) : !isHome) ? `<button type="button" class="mw-menu-item" data-act="fl-go-home" data-proto-id="fl-tool-browse"${tools ? ` data-native-control="Browse storage" data-native-visit="${F.toolsVisit}"` : ""}>${icon("hardDrive", "ico-sm")} Browse storage</button>` : ""}
        ${isBrowse ? `<div class="mw-menu-sep"></div><div class="mw-menu-label">Sort (folders first)</div>
          ${(tools ? sortDefs.filter(([by, desc]) => desc === (by === F.sortBy && !F.sortDesc)) : sortDefs).map(([by, desc, lbl], si) => `<button type="button" class="mw-menu-item${F.sortBy === by && F.sortDesc === desc ? " active" : ""}" data-act="fl-set-sort" data-by="${by}" data-desc="${desc ? "1" : "0"}" data-proto-id="fl-sort-${si}"${tools ? ` data-native-control="${by.slice(2)}"` : ""}>${F.sortBy === by && F.sortDesc === desc ? icon("check", "ico-xs") : `<span style="width:0.875rem"></span>`} ${lbl}</button>`).join("")}` : ""}
      </div>
    </div>`;
  }

  if (F.detailsId) {
    const it = F.items.find((x) => x.id === F.detailsId);
    if (it) {
      const selected = F.selecting && selectedItem === it && F.detailsVisit?.current();
      const info = F.selecting ? selected : nativeFilesReady(F) && !F.toolsOpen && !it.errorState;
      const preview = selected && ["PDF", "image", "text"].includes(localFileKind(it));
      const rename = selected ? F.detailsVisit.visit : info && previewRenameVisit(F);
      const source = selected ? { "data-id": it.id, "data-native-visit": F.detailsVisit.visit } : {};
      subOverlay += ui.dialog({
        id: "files-details-card",
        title: it.name,
        scrimAct: "fl-close-details",
        body: ui.listGroup({
          id: "files-details-rows",
          rows: [
            ui.listRow({ title: esc(it.kind), detail: "Type", id: "fl-det-type" }),
            ui.listRow({ title: `${fmtBytes(it.bytes)} (${it.bytes.toLocaleString()} bytes)`, detail: "Size", id: "fl-det-size" }),
            ui.listRow({ title: esc(it.modifiedLabel), detail: "Modified", id: "fl-det-mod" }),
            ui.listRow({ title: esc(it.path.join(" / ")), detail: "Location", id: "fl-det-loc" }),
          ],
        }),
        actions: ui.button({ label: "Close", variant: "secondary", act: "fl-close-details", attrs: info ? { ...ui.native("Close"), "data-native-title": "File details" } : {}, id: "fl-det-close" })
          + (preview ? ui.button({ label: "Preview", act: "fl-open-preview", id: "fl-det-preview",
            attrs: { ...source, ...selectionTarget("Preview") } }) : "")
          + (rename ? ui.button({ label: "Rename", act: selected ? "fl-sel-rename" : "fl-pv-title-edit", id: "fl-det-rename",
            attrs: { ...source, ...ui.native("Rename", true), "data-native-visit": rename, "data-story": rowStory, "data-quint": "screenStepAllowed" } }) : ""),
      });
    }
  }

  const nameDraft = F.renameDialog || F.newFolderDialog;
  const naming = nameDraft?.visit && nativeFilesAvailable(F) && !F.detailsId && !F.toolsOpen &&
    (nameDraft.previewVisit ? nameDraft.id === F.preview?.id && nameDraft.previewVisit === previewRenameVisit(F)
      : F.renameDialog ? nameDraft.current?.() : !F.preview);
  const cancelName = naming ? { ...ui.native("Cancel", true), "data-native-visit": nameDraft.visit } : {};
  const nameField = label => naming ? `data-native-title="${F.renameDialog ? "Rename" : "New folder"}" data-native-control="${label}" data-native-visit="${nameDraft.visit}" maxlength="255"` : "";
  if (F.renameDialog) {
    subOverlay += ui.dialog({
      id: "files-rename-dialog",
      title: "Rename",
      scrimAct: "fl-rename-cancel",
      body: `<input type="text" class="field" value="${esc(F.renameDialog.draft)}" data-input="fl-rename-input" data-enter="fl-rename-save" data-proto-id="fl-rename-input" aria-label="${P.nativeSuite ? "Name" : "New name"}" ${nameField("Name")} />`,
      actions: `${ui.button({ label: "Cancel", variant: "secondary", act: "fl-rename-cancel", id: "fl-ren-cancel", attrs: cancelName })}
                ${ui.button({ label: "Rename", variant: "primary", act: "fl-rename-save", id: "fl-ren-save" })}`,
    });
  }

  if (F.newFolderDialog) {
    subOverlay += ui.dialog({
      id: "files-newfolder-dialog",
      title: "New folder",
      scrimAct: "fl-nf-cancel",
      body: `<input type="text" class="field" placeholder="Folder name" value="${esc(F.newFolderDialog.draft)}" data-input="fl-nf-input" data-enter="fl-nf-save" data-proto-id="fl-nf-input" aria-label="Folder name" ${nameField("Folder name")} />`,
      actions: `${ui.button({ label: "Cancel", variant: "secondary", act: "fl-nf-cancel", id: "fl-nf-cancel", attrs: cancelName })}
                ${ui.button({ label: "Create", variant: "primary", act: "fl-nf-save", id: "fl-nf-save" })}`,
    });
  }

  if (F.destPicker) {
    const dp = F.destPicker;
    const pStr = dp.path.join("/");
    const subFolders = F.items.filter((i) => i.kind === "Folder" && i.path.join("/") === pStr);
    subOverlay += ui.sheet({
      id: "files-dest-picker",
      title: dp.mode === "move" ? "Move to…" : "Copy to…",
      description: dp.path.join(" › "),
      closeAct: "fl-dest-cancel",
      scrimAct: "fl-dest-cancel",
      body: `
        <div class="mw-inline-wrap">
          ${dp.path.length > 1 ? ui.button({ label: "Parent folder", variant: "secondary", size: "sm", icon: "chevronLeft", act: "fl-dest-up", id: "fl-dest-up" }) : ""}
          ${ui.button({ label: "New folder", variant: "secondary", size: "sm", icon: "folderPlus", act: "fl-dest-new-folder", id: "fl-dest-nf" })}
        </div>
        ${subFolders.length > 0 ? ui.listGroup({
          id: "fl-dest-folders",
          rows: subFolders.map((sf) => ui.listRow({
            title: esc(sf.name),
            leading: icon("files", "ico-sm"),
            trailing: icon("chevronRight", "ico-sm"),
            act: "fl-dest-enter",
            attrs: { "data-name": sf.name },
            id: `fl-dest-f-${sf.id}`,
          })),
        }) : `<div style="font-size:var(--text-sm);color:var(--muted-foreground);padding:0.5rem">No subfolders here</div>`}
      `,
      actions: `${ui.button({ label: "Cancel", variant: "secondary", act: "fl-dest-cancel", id: "fl-dest-cancel" })}
                ${ui.button({ label: dp.mode === "move" ? "Move here" : "Copy here", variant: "primary", act: "fl-dest-commit", id: "fl-dest-commit" })}`,
    });
  }

  if (F.conflictDialog) {
    const cf = F.conflictDialog;
    subOverlay += ui.dialog({
      id: "files-conflict-dialog",
      title: "Name conflict",
      description: `"${cf.targetName}" already exists in ${cf.destPath.join("/")}.`,
      scrimAct: "fl-conflict-back",
      actions: `${ui.button({ label: "Back", variant: "secondary", size: "sm", act: "fl-conflict-back", id: "fl-conf-back" })}
                ${ui.button({ label: "Keep both", variant: "secondary", size: "sm", act: "fl-conflict-keep", id: "fl-conf-keep" })}
                ${ui.button({ label: "Replace", variant: "destructive", size: "sm", act: "fl-conflict-replace", id: "fl-conf-replace" })}`,
    });
  }

  if (F.trashItemCardId) {
    const tr = F.trash.find((x) => x.id === F.trashItemCardId);
    if (tr) {
      subOverlay += ui.dialog({
        id: "files-trash-item-card",
        title: tr.name,
        description: `${fmtBytes(tr.bytes)} · From ${tr.origPath} · Deletes permanently in ${tr.daysLeft}d`,
        scrimAct: "fl-trash-close-card",
        actions: `${ui.button({ label: "Cancel", variant: "secondary", size: "sm", act: "fl-trash-close-card", id: "fl-trc-cancel" })}
                  ${ui.button({ label: "Delete now", variant: "destructive", size: "sm", act: "fl-trash-delete-one", id: "fl-trc-del" })}
                  ${ui.button({ label: "Restore", variant: "primary", size: "sm", act: "fl-trash-restore-one", id: "fl-trc-restore" })}`,
      });
    }
  }

  if (F.preview && (!P.nativeSuite || (!F.detailsId && !F.renameDialog))) subOverlay += renderFilesPreview(S, ctx);
  if (F.scanner) subOverlay += renderFilesScanner(S, ctx);

  const nativeTitle = choosing ? "File selection" : filter ? "Filter files" : main ? "Files" : undefined;
  const selectAll = !P.nativeSuite || (choosing && F.selectedIds.length < listed.length);
  return `<div class="view-layer" data-alpha-view="Files" data-proto-id="view-files"${nativeTitle ? ` data-native-title="${nativeTitle}"` : ""}>
    ${ui.header({
      title: headerTitle,
      view: "Files",
      detail: !isHome || F.selecting,
      back: !isHome && !F.selecting && !F.trashSelecting,
      backAct: "fl-nav-up",
      backAttrs: ui.native(main && "Parent folder"),
      id: "files-header",
      actions: F.selecting
        ? `${selectAll ? ui.button({ label: "Select all", variant: "ghost", size: "sm", act: "fl-select-all", id: "fl-sel-all-btn",
            attrs: selectionTarget(nested && "Select all") }) : ""}
           ${ui.button({ label: "Cancel", variant: "secondary", size: "sm", act: "fl-cancel-select", id: "fl-sel-cancel-btn",
            attrs: selectionTarget(choosing && "Cancel selection") })}`
        : (main && isHome && !filter ? ui.iconBtn({ icon: "search", ariaLabel: "Search files", act: "fl-filter-open",
            attrs: ui.native("Search files"), id: "fl-search-trigger" }) : "") +
          ui.iconBtn({ icon: "ellipsis", ariaLabel: P.nativeSuite && !isHome ? "Files options" : "Files tools",
            act: "fl-toggle-tools", attrs: ui.native(main && (isHome ? "Files tools" : "Files options")), id: "fl-tools-btn" }),
    })}

    ${native && F.filterOpen ? `<div class="screen-pad mw-inline-row" data-proto-id="files-filter-form">
      <input type="search" class="field" placeholder="Search files" value="${esc(F.filterDraft.text)}" data-input="fl-filter-text" data-proto-id="fl-filter-input" aria-label="Search files"${filter ? ' data-native-control="Search files"' : ""} />
      ${F.filterDraft.text ? ui.iconBtn({ icon: "x", ariaLabel: "Clear filter", act: "fl-filter-clear", attrs: ui.native(filter && "Clear filter") }) : ""}
      ${ui.iconBtn({ icon: "chevronUp", ariaLabel: "Close filter", act: "fl-filter-close", attrs: ui.native(filter && "Close filter"), id: "fl-filter-close" })}
    </div>` : ""}
    <div class="screen-scroll" data-proto-id="files-scroll">
      ${bodyHtml}
    </div>

    ${selectionBar}
    ${subOverlay}
  </div>`;
}

/* ============================================================================
   Domain Registration
   ============================================================================ */
P.registerDomain("camera-photos-files", {
  state: () => ({
    camera: makeInitialCameraState(),
    photos: makeInitialPhotosState(),
    files: makeInitialFilesState(),
  }),

  views: {
    Camera: renderCamera,
    Photos: renderPhotos,
    Files: renderFiles,
  },

  tick: (S) => {
    let dirty = false;
    if (S.camera && S.camera.recording) {
      S.camera.recordingSec += 1;
      if (S.camera.recordingSec >= 300) {
        S.camera.recording = false;
        S.camera.said = "5-minute limit reached";
      }
      dirty = true;
    }
    if (S.photos && S.photos.videoPlaying && S.photos.viewerId) {
      setVideoPosition(S.photos, S.photos.videoPos + 1);
      dirty = true;
    }
    if (S.files && S.files.preview && S.files.preview.mediaPlaying) {
      const it = S.files.items.find((x) => x.id === S.files.preview.id);
      const dur = (it && it.duration) || 60;
      S.files.preview.mediaPos = (S.files.preview.mediaPos + 1) % (dur + 1);
      dirty = true;
    }
    return dirty;
  },

  scenarios: {
    happy: (S) => {
      S.camera = makeInitialCameraState();
      S.photos = makeInitialPhotosState();
      S.files = makeInitialFilesState();
    },
    empty: (S) => {
      S.camera = makeInitialCameraState();
      S.camera.lastCaptureId = null;
      S.photos = makeInitialPhotosState();
      S.photos.items = [];
      S.photos.albums = [];
      S.files = makeInitialFilesState();
      S.files.items = [];
      S.files.trash = [];
      S.files.recent = [];
    },
    loading: (S) => {
      S.camera = makeInitialCameraState();
      S.photos = makeInitialPhotosState();
      S.photos.loadState = "loading";
      S.files = makeInitialFilesState();
      S.files.storageState = "loading";
    },
    offline: (S) => {
      S.camera = makeInitialCameraState();
      S.camera.status = "failed";
      S.photos = makeInitialPhotosState();
      S.photos.loadState = "error";
      S.files = makeInitialFilesState();
      S.files.storageState = "unreadable";
    },
    "photos-ask": (S) => showPhotosAccess(S, "unasked"),
    "photos-error": (S) => {
      showPhotosAccess(S, "full");
      S.photos.loadState = "error";
    },
    "photos-trash-error": (S) => {
      showPhotosAccess(S, "full");
      S.photos.tab = "Albums";
      S.photos.activeAlbumId = "trash";
      S.photos.loadState = "error";
    },
    "photos-denied": (S) => showPhotosAccess(S, "denied"),
    "photos-limited": (S) => showPhotosAccess(S, "limited"),
    "photos-locked": (S) => showPhotosAccess(S, "locked"),
    "signed-out": (S) => {
      S.camera = makeInitialCameraState();
      S.camera.status = "denied";
      S.photos = makeInitialPhotosState();
      S.photos.permission = "denied";
      S.files = makeInitialFilesState();
      S.files.permission = "denied";
    },
    approval: (S) => {
      S.camera = makeInitialCameraState();
      S.camera.agentRequest = { lens: "Back" };
    },
    "*": (S) => {
      S.camera.status = "ready";
      S.camera.agentRequest = null;
      S.photos.permission = "full";
      S.photos.loadState = "ready";
      S.files.permission = "granted";
      S.files.storageState = "ready";
    },
  },

  onNavigate: (S, nextView, opts) => {
    if (nextView === "Files" && opts && opts.openCategory) {
      S.files.location = { kind: "Category", cat: opts.openCategory };
    }
  },

  onBack: (S, ctx) => {
    if (S.view === "Camera") {
      if (S.camera.agentRequest) { S.camera.agentRequest = null; return true; }
      if (S.camera.recording) { S.camera.recording = false; return true; }
    }
    if (S.view === "Photos") {
      const Ph = S.photos;
      if (Ph.stillEdit) { Ph.stillEdit = null; return true; }
      if (Ph.clipEdit) { Ph.clipEdit = null; return true; }
      if (Ph.viewerInfoOpen) { Ph.viewerInfoOpen = false; return true; }
      if (Ph.viewerMenuOpen) { Ph.viewerMenuOpen = false; return true; }
      if (Ph.viewerId) {
        const backCam = Ph.viewerFromCamera;
        Ph.viewerId = null;
        Ph.viewerFromCamera = false;
        Ph.videoPlaying = false;
        if (backCam) { ctx.navTo("Camera"); return true; }
        return true;
      }
      if (Ph.albumDialog) { Ph.albumDialog = null; return true; }
      if (Ph.memory.detailId) { Ph.memory.detailId = null; return true; }
      if (Ph.toolsOpen) { Ph.toolsOpen = false; return true; }
      if (Ph.selecting) { Ph.selecting = false; Ph.selectedIds = []; return true; }
      if (Ph.activeAlbumId) { Ph.activeAlbumId = null; return true; }
    }
    if (S.view === "Files") {
      const F = S.files;
      if (F.scanner) {
        if (F.scanner.modal) { F.scanner.modal = null; return true; }
        if (F.scanner.correctingIdx !== null) { F.scanner.correctingIdx = null; return true; }
        if (F.scanner.searchableOpen) { F.scanner.searchableOpen = false; return true; }
        F.scanner = null;
        return true;
      }
      if (P.nativeSuite && F.detailsId) { F.detailsId = null; return true; }
      if (F.renameDialog) { F.renameDialog = null; return true; }
      if (F.preview) {
        if (F.preview.menuOpen) { F.preview.menuOpen = false; return true; }
        F.preview = null;
        return true;
      }
      if (F.conflictDialog) { F.conflictDialog = null; return true; }
      if (F.destPicker) { F.destPicker = null; return true; }
      if (F.newFolderDialog) { F.newFolderDialog = null; return true; }
      if (F.detailsId) { F.detailsId = null; return true; }
      if (F.trashItemCardId) { F.trashItemCardId = null; return true; }
      if (F.toolsOpen) { F.toolsOpen = false; return true; }
      if (F.selecting) { F.selecting = false; F.selectedIds = []; return true; }
      if (F.trashSelecting) { F.trashSelecting = false; F.trashSelectedIds = []; return true; }
      if (P.nativeSuite && F.filterOpen) { clearFilesFilter(F); return true; }
      if (F.location.kind === "Folder" && F.location.path.length > 1) {
        F.location = { kind: "Folder", path: F.location.path.slice(0, -1) };
        return true;
      }
      if (F.location.kind !== "Home") {
        F.location = { kind: "Home" };
        F.filterOpen = false;
        return true;
      }
    }
    return false;
  },

  inputs: {
    "ph-search": (S, el) => { if (S.photos.searchOpen) S.photos.search = el.value; },
    "ph-mem-search": (S, el) => { S.photos.memory.query = el.value; },
    "ph-album-name-input": (S, el) => { if (S.photos.albumDialog) S.photos.albumDialog.nameDraft = el.value; },
    "ph-video-seek": (S, el) => { setVideoPosition(S.photos, Number(el.value) || 0); },
    "ph-clip-start": (S, el) => { if (S.photos.clipEdit) S.photos.clipEdit.start = Math.min(Number(el.value) || 0, S.photos.clipEdit.end - 2); },
    "ph-clip-end": (S, el) => { if (S.photos.clipEdit) S.photos.clipEdit.end = Math.max(Number(el.value) || 4, S.photos.clipEdit.start + 2); },
    "fl-filter-text": (S, el) => {
      S.files.filterDraft.text = el.value;
      if (P.nativeSuite) S.files.activeFilter.text = el.value;
    },
    "fl-rename-input": (S, el) => { if (S.files.renameDialog) S.files.renameDialog.draft = el.value; },
    "fl-nf-input": (S, el) => { if (S.files.newFolderDialog) S.files.newFolderDialog.draft = el.value; },
    "fl-pv-title-input": (S, el) => { if (S.files.preview) S.files.preview.titleDraft = el.value; },
    "fl-pv-media-seek": (S, el) => { if (S.files.preview) S.files.preview.mediaPos = Number(el.value) || 0; },
    "sc-ocr-input": (S, el) => {
      const idx = Number(el.dataset.idx);
      if (S.files.scanner && S.files.scanner.pages[idx]) {
        S.files.scanner.pages[idx].ocr = el.value;
      }
    },
  },

  actions: {
    /* ---------- Camera actions ---------- */
    "cam-set-mode": (S, el) => {
      if (P.nativeSuite && S.camera.mode !== el.dataset.mode) {
        if (el.dataset.mode === "Video") S.camera.photoFlash = S.camera.flash;
        S.camera.flash = el.dataset.mode === "Video" ? "FlashOff" : S.camera.photoFlash || "FlashAuto";
      }
      S.camera.mode = el.dataset.mode || "Photo";
      S.camera.said = "";
    },
    "cam-set-flash": (S, el) => { S.camera.flash = el.dataset.flash || "FlashAuto"; },
    "cam-cycle-timer": (S) => { S.camera.timer = nextCameraTimer[S.camera.timer]; },
    "cam-flip": (S) => {
      S.camera.lens = S.camera.lens === "Back" ? "Front" : "Back";
      if (P.nativeSuite) S.camera.zoom = 10;
      if (P.nativeSuite && S.camera.mode === "Video") S.camera.flash = "FlashOff";
    },
    "cam-set-zoom": (S, el) => { S.camera.zoom = Number(el.dataset.zoom) || 10; },
    "cam-focus": (S, el, _ctx, ev) => {
      const rect = el.getBoundingClientRect();
      const x = rect.width ? Math.round(((ev.clientX - rect.left) / rect.width) * 100) : 50;
      const y = rect.height ? Math.round(((ev.clientY - rect.top) / rect.height) * 100) : 50;
      S.camera.focusPt = { x: Math.max(12, Math.min(88, x)), y: Math.max(12, Math.min(88, y)) };
    },
    "cam-shutter": (S, _el, ctx) => {
      if (S.camera.mode === "Video") {
        if (S.camera.recording) {
          const sec = S.camera.recordingSec;
          S.camera.recording = false;
          S.camera.recordingSec = 0;
          S.camera.captureCount += 1;
          const id = uid("ph-cap");
          S.photos.items.unshift({
            id,
            title: `VID_CAM_${S.camera.captureCount}.MP4`,
            scene: S.camera.lens === "Front" ? "camera" : "sunset",
            day: "Today",
            dateStr: "Just now",
            size: `${Math.max(1.2, (sec * 0.8)).toFixed(1)} MB`,
            dims: "1920 × 1080",
            length: ui.fmtTime(Math.max(1, sec)),
            kind: "video",
            favorite: false,
            album: "Camera",
            folder: "DCIM/Camera",
            ocr: "",
            trashed: false,
            daysLeft: 30,
            memCat: "Places",
            memNote: "Recorded with Alpha Camera",
          });
          S.camera.lastCaptureId = id;
          ctx.showToast("Video saved to Photos");
        } else {
          S.camera.recording = true;
          S.camera.recordingSec = 0;
          S.camera.recordingSilent = false;
        }
        return;
      }
      S.camera.captureCount += 1;
      const id = uid("ph-cap");
      S.photos.items.unshift({
        id,
        title: `IMG_CAM_${S.camera.captureCount}.JPG`,
        scene: S.camera.lens === "Front" ? "camera" : "sunset",
        day: "Today",
        dateStr: "Just now",
        size: "3.1 MB",
        dims: "4032 × 3024",
        kind: "photo",
        favorite: false,
        album: "Camera",
        folder: "DCIM/Camera",
        ocr: "",
        trashed: false,
        daysLeft: 30,
        memCat: "Places",
        memNote: "Captured with Alpha Camera",
      });
      S.camera.lastCaptureId = id;
      ctx.showToast("Photo saved");
    },
    "cam-open-last": (S, _el, ctx) => {
      if (!S.camera.lastCaptureId) return;
      openMedia(S.photos, S.camera.lastCaptureId, true);
      ctx.navTo("Photos");
    },
    "cam-grant": (S) => { S.camera.status = "ready"; },
    "cam-record-silent": (S) => {
      S.camera.status = "ready";
      S.camera.mode = "Video";
      S.camera.recording = true;
      S.camera.recordingSec = 0;
      S.camera.recordingSilent = true;
    },
    "cam-dismiss-said": (S) => { S.camera.said = ""; },
    "cam-sim-agent-req": (S) => { S.camera.agentRequest = { lens: S.camera.lens }; },
    "cam-agent-decline": (S, _el, ctx) => { S.camera.agentRequest = null; ctx.showToast("Camera request declined"); },
    "cam-agent-approve": (S, _el, ctx) => {
      S.camera.agentRequest = null;
      S.camera.captureCount += 1;
      const id = uid("ph-agent");
      S.photos.items.unshift({
        id, title: `IMG_ALPHA_${S.camera.captureCount}.JPG`, scene: "camera", day: "Today", dateStr: "Just now",
        size: "2.9 MB", dims: "4032 × 3024", kind: "photo", favorite: false, album: "Camera", folder: "DCIM/Camera",
        ocr: "", trashed: false, daysLeft: 30, memCat: "Places", memNote: "Taken for Alpha",
      });
      S.camera.lastCaptureId = id;
      ctx.showToast("Photo captured for Alpha");
    },

    /* ---------- Photos actions ---------- */
    "ph-set-tab": (S, el) => {
      S.photos.tab = el.dataset.tab || "Library";
      S.photos.activeAlbumId = null;
      S.photos.selecting = false;
      S.photos.selectedIds = [];
    },
    "ph-toggle-search": (S) => {
      if (!P.nativeSuite) return;
      S.photos.toolsOpen = false;
      S.photos.searchOpen = !S.photos.searchOpen;
      S.photos.search = "";
    },
    "ph-toggle-tools": (S) => { S.photos.toolsOpen = !S.photos.toolsOpen; },
    "ph-set-density": (S, el) => { S.photos.density = Number(el.dataset.density) || 3; S.photos.toolsOpen = false; },
    "ph-choose-more": (S) => {
      if (S.photos.permission !== "limited") return;
      const next = makeInitialPhotosState().items.find(i => !i.trashed && !S.photos.items.some(p => p.id === i.id));
      if (next) S.photos.items.push(next);
    },
    "ph-grant-all": (S) => {
      if (S.photos.permission === "unasked") S.photos = makeInitialPhotosState();
    },
    "ph-retry-load": (S) => { S.photos.loadState = "ready"; },
    "ph-show-more": (S) => { S.photos.pageLimit += 9; },
    "ph-open-album": (S, el) => {
      S.photos.activeAlbumId = el.dataset.id || null;
      if (P.nativeSuite) S.photos.search = "";
      S.photos.selecting = false;
      S.photos.selectedIds = [];
    },
    "ph-close-album": (S) => {
      S.photos.activeAlbumId = null;
      S.photos.selecting = false;
      S.photos.selectedIds = [];
    },
    "ph-start-select": (S) => { S.photos.selecting = true; S.photos.selectedIds = []; S.photos.toolsOpen = false; },
    "ph-end-select": (S) => { S.photos.selecting = false; S.photos.selectedIds = []; },
    "ph-toggle-select": (S, el) => {
      const id = el.dataset.id;
      const has = S.photos.selectedIds.includes(id);
      S.photos.selectedIds = has ? S.photos.selectedIds.filter((x) => x !== id) : [...S.photos.selectedIds, id];
    },
    "ph-select-all": (S) => {
      const ids = visiblePhotosFor(S.photos).map((i) => i.id);
      S.photos.selectedIds = S.photos.selectedIds.length === ids.length ? [] : ids;
    },
    "ph-sel-share": (S, _el, ctx) => {
      ctx.openShare({ title: "Share photos", summary: `${S.photos.selectedIds.length} selected items` });
    },
    "ph-sel-fav": (S, _el, ctx) => {
      for (const id of S.photos.selectedIds) {
        const it = S.photos.items.find((x) => x.id === id);
        if (it) it.favorite = !it.favorite;
      }
      ctx.showToast("Updated Favorites");
    },
    "ph-sel-add-album": (S) => { S.photos.albumDialog = { mode: "add", nameDraft: "" }; },
    "ph-sel-rem-album": (S, _el, ctx) => {
      const alb = S.photos.albums.find((a) => a.id === S.photos.activeAlbumId);
      if (alb) {
        alb.photoIds = alb.photoIds.filter((id) => !S.photos.selectedIds.includes(id));
        S.photos.selecting = false;
        S.photos.selectedIds = [];
        ctx.showToast(`Removed from ${alb.name}`);
      }
    },
    "ph-sel-delete": (S, _el, ctx) => {
      const ids = [...S.photos.selectedIds];
      for (const id of ids) {
        const it = S.photos.items.find((x) => x.id === id);
        if (it) it.trashed = true;
      }
      S.photos.selecting = false;
      S.photos.selectedIds = [];
      ctx.showToast(`Moved ${ids.length} to Recently deleted`, "Undo", () => {
        for (const id of ids) {
          const it = S.photos.items.find((x) => x.id === id);
          if (it) it.trashed = false;
        }
        ctx.showToast("Restored photos");
      });
    },
    "ph-sel-recover": (S, _el, ctx) => {
      for (const id of S.photos.selectedIds) {
        const it = S.photos.items.find((x) => x.id === id);
        if (it) it.trashed = false;
      }
      S.photos.selecting = false;
      S.photos.selectedIds = [];
      ctx.showToast("Recovered photos");
    },
    "ph-sel-delete-forever": (S, _el, ctx) => {
      const ids = [...S.photos.selectedIds];
      ctx.openConfirm({
        id: "ph-confirm-del-forever",
        title: "Delete photos forever?",
        description: `${ids.length} item(s) will be permanently removed.`,
        confirmLabel: "Delete forever",
        danger: true,
        onConfirm: () => {
          S.photos.items = S.photos.items.filter((i) => !ids.includes(i.id));
          S.photos.selecting = false;
          S.photos.selectedIds = [];
          ctx.showToast("Deleted forever");
        },
      });
    },
    "ph-empty-trash-confirm": (S, _el, ctx) => {
      S.photos.toolsOpen = false;
      ctx.openConfirm({
        id: "ph-confirm-empty-trash",
        title: "Delete all forever?",
        description: "All items in Recently deleted will be permanently removed.",
        confirmLabel: "Empty",
        danger: true,
        onConfirm: () => {
          S.photos.items = S.photos.items.filter((i) => !i.trashed);
          ctx.showToast("Recently deleted emptied");
        },
      });
    },
    "ph-open-new-album": (S) => { S.photos.toolsOpen = false; S.photos.albumDialog = { mode: "new", nameDraft: "" }; },
    "ph-open-rename-album": (S) => {
      S.photos.toolsOpen = false;
      const alb = S.photos.albums.find((a) => a.id === S.photos.activeAlbumId);
      if (alb) S.photos.albumDialog = { mode: "rename", albumId: alb.id, nameDraft: alb.name };
    },
    "ph-close-album-dialog": (S) => { S.photos.albumDialog = null; },
    "ph-save-album-dialog": (S, _el, ctx) => {
      const d = S.photos.albumDialog;
      if (!d || !d.nameDraft.trim()) return;
      if (d.mode === "rename") {
        const alb = S.photos.albums.find((a) => a.id === d.albumId);
        if (alb) alb.name = d.nameDraft.trim();
        ctx.showToast("Album renamed");
      } else {
        const ids = S.photos.selectedIds.length ? [...S.photos.selectedIds] : (S.photos.viewerId ? [S.photos.viewerId] : []);
        S.photos.albums.push({ id: uid("alb"), name: d.nameDraft.trim(), custom: true, photoIds: ids });
        ctx.showToast("Album created");
      }
      S.photos.albumDialog = null;
    },
    "ph-commit-add-album": (S, el, ctx) => {
      const alb = S.photos.albums.find((a) => a.id === el.dataset.albumId);
      const ids = S.photos.selectedIds.length ? S.photos.selectedIds : (S.photos.viewerId ? [S.photos.viewerId] : []);
      if (alb) {
        alb.photoIds = Array.from(new Set([...alb.photoIds, ...ids]));
        ctx.showToast(`Added to ${alb.name}`);
      }
      S.photos.albumDialog = null;
    },
    "ph-delete-album-confirm": (S, _el, ctx) => {
      S.photos.toolsOpen = false;
      const alb = S.photos.albums.find((a) => a.id === S.photos.activeAlbumId);
      if (!alb) return;
      ctx.openConfirm({
        id: "ph-confirm-del-album",
        title: `Delete ${alb.name}?`,
        description: "Photos in this album remain in your Library.",
        confirmLabel: "Delete",
        danger: true,
        onConfirm: () => {
          S.photos.albums = S.photos.albums.filter((a) => a.id !== alb.id);
          S.photos.activeAlbumId = null;
          ctx.showToast("Album deleted");
        },
      });
    },
    "ph-scan-image-text": (S, _el, ctx) => {
      S.photos.toolsOpen = false;
      S.files.scanner = makeNewScannerState();
      ctx.navTo("Files");
    },
    "ph-sim-agent-review": (S, _el, ctx) => {
      S.photos.toolsOpen = false;
      ctx.openConfirm({
        id: "ph-agent-review-dialog",
        title: "Move photos to Recently deleted?",
        description: "Alpha proposed moving 2 blurry screenshots (Screenshot_Receipt.PNG, Screenshot_Flight.PNG) to Recently deleted.",
        confirmLabel: "Move to Trash",
        danger: true,
        onConfirm: () => { ctx.showToast("Approved agent photo cleanup"); },
      });
    },
    "ph-open-viewer": (S, el) => openMedia(S.photos, el.dataset.id, false),
    "ph-close-viewer": (S, _el, ctx) => {
      const fromCam = S.photos.viewerFromCamera;
      S.photos.viewerId = null;
      S.photos.viewerFromCamera = false;
      S.photos.videoPlaying = false;
      if (fromCam) ctx.navTo("Camera");
    },
    "ph-viewer-tap": (S) => { S.photos.viewerChrome = !S.photos.viewerChrome; },
    "ph-viewer-zoom": (S) => { S.photos.viewerZoom = !S.photos.viewerZoom; },
    "ph-viewer-toggle-menu": (S) => { S.photos.viewerMenuOpen = !S.photos.viewerMenuOpen; },
    "ph-viewer-info": (S) => { S.photos.viewerInfoOpen = !S.photos.viewerInfoOpen; S.photos.viewerMenuOpen = false; },
    "ph-viewer-fav": (S) => {
      const it = S.photos.items.find((x) => x.id === S.photos.viewerId);
      if (it) it.favorite = !it.favorite;
    },
    "ph-viewer-edit": (S) => {
      const it = S.photos.items.find((x) => x.id === S.photos.viewerId);
      if (!it) return;
      if (it.kind === "video") {
        S.photos.clipEdit = { photoId: it.id, start: 2, end: 28, rotate: 0, centerCrop: false, playing: false };
      } else {
        S.photos.stillEdit = { photoId: it.id, rotate: 0, crop: "Free", filter: "Original", replace: false };
      }
    },
    "ph-viewer-ask": (S, _el, ctx) => {
      S.photos.viewerMenuOpen = false;
      S.assistantDetent = "Sheet";
      ctx.showToast("Attached photo to Ask Alpha");
    },
    "ph-viewer-add-album": (S) => { S.photos.viewerMenuOpen = false; S.photos.albumDialog = { mode: "add", nameDraft: "" }; },
    "ph-viewer-share": (S, _el, ctx) => {
      S.photos.viewerMenuOpen = false;
      const it = S.photos.items.find((x) => x.id === S.photos.viewerId);
      ctx.openShare({ title: "Share photo", summary: it ? it.title : "Photo" });
    },
    "ph-viewer-email": (S, _el, ctx) => { S.photos.viewerMenuOpen = false; ctx.navTo("Inbox"); ctx.showToast("Offered photo to Inbox"); },
    "ph-viewer-messages": (S, _el, ctx) => { S.photos.viewerMenuOpen = false; ctx.navTo("Messages"); ctx.showToast("Offered photo to Messages"); },
    "ph-viewer-delete": (S, _el, ctx) => {
      S.photos.viewerMenuOpen = false;
      const id = S.photos.viewerId;
      const it = S.photos.items.find((x) => x.id === id);
      if (!it) return;
      ctx.openConfirm({
        id: "ph-viewer-del-confirm",
        title: "Move photo to Recently deleted?",
        description: `${it.title} can be recovered for 30 days.`,
        confirmLabel: "Delete",
        danger: true,
        onConfirm: () => {
          it.trashed = true;
          S.photos.viewerId = null;
          ctx.showToast("Moved to Recently deleted", "Undo", () => { it.trashed = false; ctx.showToast("Photo restored"); });
        },
      });
    },
    "ph-viewer-recover": (S, _el, ctx) => {
      const it = S.photos.items.find((x) => x.id === S.photos.viewerId);
      if (it) { it.trashed = false; S.photos.viewerId = null; ctx.showToast("Photo recovered"); }
    },
    "ph-viewer-delete-forever": (S, _el, ctx) => {
      const id = S.photos.viewerId;
      ctx.openConfirm({
        id: "ph-viewer-del-forever-dlg",
        title: "Delete this item forever?",
        description: "This cannot be undone.",
        confirmLabel: "Delete forever",
        danger: true,
        onConfirm: () => {
          S.photos.items = S.photos.items.filter((x) => x.id !== id);
          S.photos.viewerId = null;
          ctx.showToast("Deleted forever");
        },
      });
    },
    "ph-video-toggle-play": (S) => {
      const Ph = S.photos;
      const end = clipLength(Ph.items.find(item => item.id === Ph.viewerId));
      if (!end) return;
      if (Ph.videoPos === end) Ph.videoPos = 0;
      Ph.videoPlaying = !Ph.videoPlaying;
    },
    "ph-video-toggle-mute": (S) => { S.photos.videoMuted = !S.photos.videoMuted; },
    "ph-still-cancel": (S) => { S.photos.stillEdit = null; },
    "ph-still-rotate": (S) => { if (S.photos.stillEdit) S.photos.stillEdit.rotate = (S.photos.stillEdit.rotate + 90) % 360; },
    "ph-still-reset": (S) => { if (S.photos.stillEdit) Object.assign(S.photos.stillEdit, { rotate: 0, crop: "Free", filter: "Original" }); },
    "ph-still-crop": (S, el) => { if (S.photos.stillEdit) S.photos.stillEdit.crop = el.dataset.crop || "Free"; },
    "ph-still-filter": (S, el) => { if (S.photos.stillEdit) S.photos.stillEdit.filter = el.dataset.filter || "Original"; },
    "ph-still-toggle-replace": (S) => { if (S.photos.stillEdit) S.photos.stillEdit.replace = !S.photos.stillEdit.replace; },
    "ph-still-save": (S, _el, ctx) => {
      const rep = S.photos.stillEdit && S.photos.stillEdit.replace;
      S.photos.stillEdit = null;
      ctx.showToast(rep ? "Replaced original photo" : "Saved edited copy");
    },
    "ph-clip-cancel": (S) => { S.photos.clipEdit = null; },
    "ph-clip-play": (S) => { if (S.photos.clipEdit) S.photos.clipEdit.playing = !S.photos.clipEdit.playing; },
    "ph-clip-rotate": (S) => { if (S.photos.clipEdit) S.photos.clipEdit.rotate = (S.photos.clipEdit.rotate + 90) % 360; },
    "ph-clip-crop": (S) => { if (S.photos.clipEdit) S.photos.clipEdit.centerCrop = !S.photos.clipEdit.centerCrop; },
    "ph-clip-save": (S, _el, ctx) => { S.photos.clipEdit = null; ctx.showToast("Saved trimmed video copy"); },
    "ph-mem-scope": (S, el) => { S.photos.memory.scope = el.dataset.scope || "Screenshots"; },
    "ph-mem-scan-toggle": (S) => { S.photos.memory.scanning = !S.photos.memory.scanning; },
    "ph-mem-cat": (S, el) => { S.photos.memory.category = el.dataset.cat || "All"; },
    "ph-mem-quick-ask": (S, el) => {
      const map = {
        "Saved spots": "Found 3 spots: Golden Gate Bridge overlook, Blue Bottle Coffee (66 Mint St), and Dolores Park.",
        "Receipt spend": "1 receipt indexed: Bi-Rite Market — $48.20 (Today).",
        "Expiring returns": "Bi-Rite Market receipt notes return deadline Dec 22.",
        "Tickets & flights": "SFO → JFK · Gate B14 · Seat 12A · Boarding Dec 14 at 08:15 AM.",
      };
      S.photos.memory.askAnswer = map[el.dataset.ask] || "Indexed photo memory results ready.";
    },
    "ph-mem-open-detail": (S, el) => { S.photos.memory.detailId = el.dataset.id; },
    "ph-mem-close-detail": (S) => { S.photos.memory.detailId = null; },
    "ph-mem-open-maps": (S, _el, ctx) => {
      S.photos.memory.detailId = null;
      ctx.navTo("Maps", { query: "Blue Bottle Coffee" });
    },

    /* ---------- Files actions ---------- */
    "fl-grant-perm": (S) => { S.files.permission = "granted"; },
    "fl-retry-storage": (S) => { S.files.storageState = "ready"; },
    "fl-open-category": (S, el) => {
      if (P.nativeSuite) clearFilesFilter(S.files);
      S.files.location = { kind: "Category", cat: el.dataset.cat || "All" };
      S.files.selecting = false;
      S.files.selectedIds = [];
    },
    "fl-open-root": (S) => {
      if (P.nativeSuite) clearFilesFilter(S.files);
      S.files.location = { kind: "Folder", path: ["Internal storage"] };
      S.files.selecting = false;
      S.files.selectedIds = [];
    },
    "fl-open-folder": (S, el) => {
      const folder = S.files.items.find((i) => i.id === el.dataset.id);
      if (folder && folder.kind === "Folder") {
        if (P.nativeSuite) clearFilesFilter(S.files);
        S.files.location = { kind: "Folder", path: [...folder.path, folder.name] };
      }
    },
    "fl-open-crumb": (S, el) => {
      const idx = Number(el.dataset.idx);
      if (S.files.location.kind === "Folder" && Number.isInteger(idx) && idx >= 0 && idx < S.files.location.path.length - 1) {
        if (P.nativeSuite) clearFilesFilter(S.files);
        S.files.location = { kind: "Folder", path: S.files.location.path.slice(0, idx + 1) };
      }
    },
    "fl-nav-up": (S) => {
      if (P.nativeSuite) clearFilesFilter(S.files);
      if (S.files.location.kind === "Folder" && S.files.location.path.length > 1) {
        S.files.location = { kind: "Folder", path: S.files.location.path.slice(0, -1) };
      } else {
        S.files.location = { kind: "Home" };
        S.files.filterOpen = false;
      }
    },
    "fl-go-home": (S, el) => {
      if (P.nativeSuite) {
        if (!canBrowseStorage(S.files) || el.dataset.nativeVisit !== String(S.files.toolsVisit)) return;
        clearFilesFilter(S.files);
      }
      S.files.location = { kind: "Home" };
      S.files.toolsOpen = false;
    },
    "fl-open-trash": (S) => {
      if (P.nativeSuite) clearFilesFilter(S.files);
      S.files.location = { kind: "Trash" };
      S.files.toolsOpen = false;
    },
    "fl-toggle-tools": (S) => {
      S.files.toolsOpen = !S.files.toolsOpen;
      if (P.nativeSuite && S.files.toolsOpen) S.files.toolsVisit = ++mediaVisit;
    },
    "fl-toggle-view-mode": (S) => { S.files.viewMode = S.files.viewMode === "grid" ? "list" : "grid"; S.files.toolsOpen = false; },
    "fl-set-sort": (S, el) => {
      S.files.sortBy = el.dataset.by || "ByName";
      S.files.sortDesc = el.dataset.desc === "1";
      S.files.toolsOpen = false;
    },
    "fl-refresh": (S, _el, ctx) => { S.files.toolsOpen = false; ctx.showToast("Refreshed"); },
    "fl-open-remember": (S, _el, ctx) => {
      S.files.toolsOpen = false;
      const newId = uid("f-rem");
      S.files.items.push({
        id: newId, name: "Remembered-Note.txt", kind: "Document", category: "Document", remembered: true,
        path: ["Internal storage", "Documents"], bytes: 612, modified: Date.now(), modifiedLabel: "Just now",
        textLines: ["Opened and remembered via Alpha Files document picker."],
      });
      S.files.recent.unshift({ id: newId, name: "Remembered-Note.txt", lapsed: false, when: "Just now" });
      ctx.showToast("Remembered file added to Recent");
    },
    "fl-recent-regrant": (S, el, ctx) => {
      const r = S.files.recent.find((x) => x.id === el.dataset.id);
      if (r) {
        r.lapsed = false;
        r.when = "Just now";
        if (!S.files.items.some((i) => i.id === r.id)) {
          S.files.items.push({
            id: r.id, name: r.name, kind: "Pdf", category: "Document", path: ["Internal storage", "Documents"],
            bytes: 342100, modified: Date.now(), modifiedLabel: "Just now",
            pdfPages: ["Tax Form 2025 — Re-authorized access granted."],
          });
        }
        ctx.showToast(`Re-authorized ${r.name}`);
      }
    },
    "fl-filter-open": (S) => { S.files.filterOpen = true; S.files.toolsOpen = false; },
    "fl-filter-close": (S) => {
      if (P.nativeSuite) clearFilesFilter(S.files);
      else S.files.filterOpen = false;
    },
    "fl-filter-kind": (S, el) => { S.files.filterDraft.kind = el.dataset.kind || ""; },
    "fl-filter-apply": (S) => { S.files.activeFilter = { ...S.files.filterDraft }; },
    "fl-filter-clear": (S) => {
      S.files.activeFilter = { text: "", kind: "" };
      S.files.filterDraft = { text: "", kind: "" };
    },
    "fl-start-select": changeFileSelection(F => { F.selecting = true; F.selectedIds = []; F.toolsOpen = false; }),
    "fl-cancel-select": changeFileSelection(F => { F.selecting = false; F.selectedIds = []; }),
    "fl-toggle-select": changeFileSelection((F, id) => {
      F.selectedIds = F.selectedIds.includes(id) ? F.selectedIds.filter(x => x !== id) : [...F.selectedIds, id];
    }),
    "fl-select-all": changeFileSelection(F => {
      const ids = listedFilesFor(F).map(i => i.id);
      F.selectedIds = F.selectedIds.length === ids.length ? [] : ids;
    }),
    "fl-sel-share": (S, _el, ctx) => {
      ctx.openShare({
        title: "Share files",
        summary: `${S.files.selectedIds.length} selected item(s)`,
        destinations: [
          { id: "chooser", label: "Share to an app", icon: "share" },
          { id: "inbox", label: "Email", icon: "inbox" },
          { id: "copy", label: "Copy", icon: "copy" },
        ],
      });
    },
    "fl-sel-details": changeFileSelection(F => {
      F.detailsId = F.selectedIds[0] || null;
      const item = P.nativeSuite && selectedFile(F);
      F.detailsVisit = item ? selectedVisit(F, item) : null;
    }),
    "fl-close-details": (S) => { S.files.detailsId = null; },
    "fl-sel-rename": (S, el) => {
      const F = S.files;
      const it = F.items.find(x => x.id === F.selectedIds[0]);
      if (!it || (F.detailsId && (F.detailsId !== el.dataset.id || !F.detailsVisit?.current()))) return;
      F.detailsId = null;
      F.renameDialog = { id: it.id, draft: it.name, ...(P.nativeSuite && selectedFile(F) === it ? selectedVisit(F, it) : {}) };
    },
    "fl-rename-cancel": (S) => { S.files.renameDialog = null; },
    "fl-rename-save": (S, _el, ctx) => {
      const d = S.files.renameDialog;
      if (!d || !d.draft.trim()) return;
      const it = S.files.items.find((x) => x.id === d.id);
      if (it) it.name = d.draft.trim();
      S.files.renameDialog = null;
      S.files.selecting = false;
      S.files.selectedIds = [];
      ctx.showToast("Renamed");
    },
    "fl-new-folder-open": (S) => { S.files.toolsOpen = false; S.files.newFolderDialog = { draft: "", inPicker: false, visit: ++mediaVisit }; },
    "fl-nf-cancel": (S) => { S.files.newFolderDialog = null; },
    "fl-nf-save": (S, _el, ctx) => {
      const d = S.files.newFolderDialog;
      if (!d || !d.draft.trim()) return;
      const targetPath = d.inPicker && S.files.destPicker
        ? [...S.files.destPicker.path]
        : (S.files.location.kind === "Folder" ? [...S.files.location.path] : ["Internal storage"]);
      S.files.items.push({
        id: uid("dir"), name: d.draft.trim(), kind: "Folder", path: targetPath, bytes: 0, modified: Date.now(), modifiedLabel: "Just now",
      });
      S.files.newFolderDialog = null;
      ctx.showToast("Folder created");
    },
    "fl-sel-move": (S) => { S.files.destPicker = { mode: "move", path: ["Internal storage"] }; },
    "fl-sel-copy": (S) => { S.files.destPicker = { mode: "copy", path: ["Internal storage"] }; },
    "fl-dest-cancel": (S) => { S.files.destPicker = null; },
    "fl-dest-up": (S) => { if (S.files.destPicker && S.files.destPicker.path.length > 1) S.files.destPicker.path.pop(); },
    "fl-dest-enter": (S, el) => { if (S.files.destPicker && el.dataset.name) S.files.destPicker.path.push(el.dataset.name); },
    "fl-dest-new-folder": (S) => { S.files.newFolderDialog = { draft: "", inPicker: true }; },
    "fl-dest-commit": (S, _el, ctx) => {
      const dp = S.files.destPicker;
      if (!dp) return;
      const destStr = dp.path.join("/");
      const picked = S.files.items.filter((i) => S.files.selectedIds.includes(i.id));
      const existingNames = new Set(S.files.items.filter((i) => i.path.join("/") === destStr).map((i) => i.name.toLowerCase()));
      const clash = picked.find((p) => existingNames.has(p.name.toLowerCase()));
      if (clash) {
        S.files.conflictDialog = { mode: dp.mode, targetName: clash.name, destPath: [...dp.path], itemIds: [...S.files.selectedIds] };
        return;
      }
      applyDestTransfer(S, dp.mode, dp.path, S.files.selectedIds, "replace", ctx);
    },
    "fl-conflict-back": (S) => { S.files.conflictDialog = null; },
    "fl-conflict-keep": (S, _el, ctx) => {
      const cf = S.files.conflictDialog;
      S.files.conflictDialog = null;
      if (cf) applyDestTransfer(S, cf.mode, cf.destPath, cf.itemIds, "keep", ctx);
    },
    "fl-conflict-replace": (S, _el, ctx) => {
      const cf = S.files.conflictDialog;
      S.files.conflictDialog = null;
      if (cf) applyDestTransfer(S, cf.mode, cf.destPath, cf.itemIds, "replace", ctx);
    },
    "fl-sel-delete": (S, _el, ctx) => {
      const ids = [...S.files.selectedIds];
      const first = S.files.items.find((x) => x.id === ids[0]);
      const title = ids.length === 1 && first ? `Move "${first.name}" to the Trash?` : `Move ${ids.length} items to the Trash?`;
      ctx.openConfirm({
        id: "files-confirm-trash",
        title,
        description: "Items stay in Trash for 30 days before permanent deletion.",
        confirmLabel: "Move to Trash",
        danger: true,
        onConfirm: () => {
          const moved = S.files.items.filter((i) => ids.includes(i.id));
          S.files.items = S.files.items.filter((i) => !ids.includes(i.id));
          const trashedEntries = moved.map((m) => ({ ...m, origPath: m.path.join("/"), daysLeft: 30 }));
          S.files.trash = [...trashedEntries, ...S.files.trash];
          S.files.selecting = false;
          S.files.selectedIds = [];
          ctx.showToast(`${moved.length} item(s) moved to Trash`, "Undo", () => {
            S.files.trash = S.files.trash.filter((t) => !ids.includes(t.id));
            S.files.items = [...moved, ...S.files.items];
            ctx.showToast("Restored from Trash");
          });
        },
      });
    },

    /* ---------- Files Trash actions ---------- */
    "fl-trash-toggle-select": (S) => { S.files.trashSelecting = !S.files.trashSelecting; S.files.trashSelectedIds = []; },
    "fl-trash-pick": (S, el) => {
      const id = el.dataset.id;
      const has = S.files.trashSelectedIds.includes(id);
      S.files.trashSelectedIds = has ? S.files.trashSelectedIds.filter((x) => x !== id) : [...S.files.trashSelectedIds, id];
    },
    "fl-trash-open-card": (S, el) => { S.files.trashItemCardId = el.dataset.id; },
    "fl-trash-close-card": (S) => { S.files.trashItemCardId = null; },
    "fl-trash-restore-one": (S, _el, ctx) => {
      const tr = S.files.trash.find((x) => x.id === S.files.trashItemCardId);
      if (!tr) return;
      S.files.trash = S.files.trash.filter((x) => x.id !== tr.id);
      S.files.items.unshift({ ...tr, path: tr.origPath.split("/"), modified: Date.now(), modifiedLabel: "Restored" });
      S.files.trashItemCardId = null;
      ctx.showToast(`Restored ${tr.name}`);
    },
    "fl-trash-delete-one": (S, _el, ctx) => {
      const id = S.files.trashItemCardId;
      S.files.trash = S.files.trash.filter((x) => x.id !== id);
      S.files.trashItemCardId = null;
      ctx.showToast("Deleted permanently");
    },
    "fl-trash-restore-all": (S, _el, ctx) => {
      const all = [...S.files.trash];
      S.files.trash = [];
      for (const tr of all) {
        S.files.items.unshift({ ...tr, path: tr.origPath.split("/"), modified: Date.now(), modifiedLabel: "Restored" });
      }
      ctx.showToast(`Restored ${all.length} item(s)`);
    },
    "fl-trash-empty-confirm": (S, _el, ctx) => {
      ctx.openConfirm({
        id: "files-confirm-empty-trash",
        title: "Empty Trash?",
        description: `Permanently delete ${S.files.trash.length} item(s). This cannot be undone.`,
        confirmLabel: "Empty Trash",
        danger: true,
        onConfirm: () => { S.files.trash = []; S.files.trashSelecting = false; S.files.trashSelectedIds = []; ctx.showToast("Trash emptied"); },
      });
    },
    "fl-trash-sel-restore": (S, _el, ctx) => {
      const ids = [...S.files.trashSelectedIds];
      const moving = S.files.trash.filter((x) => ids.includes(x.id));
      S.files.trash = S.files.trash.filter((x) => !ids.includes(x.id));
      for (const tr of moving) S.files.items.unshift({ ...tr, path: tr.origPath.split("/"), modified: Date.now(), modifiedLabel: "Restored" });
      S.files.trashSelecting = false;
      S.files.trashSelectedIds = [];
      ctx.showToast(`Restored ${moving.length} item(s)`);
    },
    "fl-trash-sel-delete": (S, _el, ctx) => {
      const ids = [...S.files.trashSelectedIds];
      ctx.openConfirm({
        id: "files-confirm-del-perm",
        title: "Delete permanently?",
        description: `Permanently delete ${ids.length} item(s).`,
        confirmLabel: "Delete forever",
        danger: true,
        onConfirm: () => {
          S.files.trash = S.files.trash.filter((x) => !ids.includes(x.id));
          S.files.trashSelecting = false;
          S.files.trashSelectedIds = [];
          ctx.showToast("Deleted permanently");
        },
      });
    },

    /* ---------- Files Preview actions ---------- */
    "fl-open-preview": (S, el) => {
      const it = S.files.items.find((x) => x.id === el.dataset.id);
      if (!it) return;
      if (P.nativeSuite && S.files.detailsId) {
        if (it.id !== S.files.detailsId || !S.files.detailsVisit?.current()) return;
        S.files.detailsId = null;
        S.files.selecting = false;
        S.files.selectedIds = [];
      }
      S.files.preview = { id: it.id, editingTitle: false, titleDraft: it.name, menuOpen: false, pdfPage: 0, mediaPlaying: false, mediaPos: 0 };
      if (P.nativeSuite) Object.assign(S.files.preview, { visit: ++mediaVisit, entry: it, entries: S.files.items, folder: S.files.location });
    },
    "fl-pv-close": (S) => { S.files.preview = null; },
    "fl-pv-title-edit": (S, el) => {
      if (!S.files.preview) return;
      const previewVisit = previewRenameVisit(S.files);
      if (el.dataset.nativeVisit && el.dataset.nativeVisit !== previewVisit) return;
      if (previewVisit) {
        const entry = S.files.preview.entry;
        S.files.preview.menuOpen = false;
        S.files.detailsId = null;
        S.files.renameDialog = { id: entry.id, draft: entry.name, visit: ++mediaVisit, previewVisit };
        return;
      }
      const it = S.files.items.find((x) => x.id === S.files.preview.id);
      S.files.preview.editingTitle = true;
      S.files.preview.titleDraft = it ? it.name : "";
      S.files.preview.menuOpen = false;
    },
    "fl-pv-title-save": (S, _el, ctx) => {
      if (!S.files.preview) return;
      const it = S.files.items.find((x) => x.id === S.files.preview.id);
      if (it && S.files.preview.titleDraft.trim()) {
        it.name = S.files.preview.titleDraft.trim();
        ctx.showToast("Renamed");
      }
      S.files.preview.editingTitle = false;
    },
    "fl-pv-toggle-menu": (S) => { if (S.files.preview) S.files.preview.menuOpen = !S.files.preview.menuOpen; },
    "fl-pv-pdf-prev": (S) => { if (S.files.preview && S.files.preview.pdfPage > 0) S.files.preview.pdfPage -= 1; },
    "fl-pv-pdf-next": (S) => { if (S.files.preview) S.files.preview.pdfPage += 1; },
    "fl-pv-media-toggle": (S) => { if (S.files.preview) S.files.preview.mediaPlaying = !S.files.preview.mediaPlaying; },
    "fl-pv-share": (S, _el, ctx) => {
      if (!S.files.preview) return;
      S.files.preview.menuOpen = false;
      const it = S.files.items.find((x) => x.id === S.files.preview.id);
      ctx.openShare({ title: "Share file", summary: it ? it.name : "File" });
    },
    "fl-pv-email": (S, _el, ctx) => { S.files.preview = null; ctx.navTo("Inbox"); ctx.showToast("Attached file to Inbox draft"); },
    "fl-pv-ask": (S, _el, ctx) => { S.files.preview.menuOpen = false; S.assistantDetent = "Sheet"; ctx.showToast("Attached file to Ask Alpha"); },
    "fl-pv-messages": (S, _el, ctx) => { S.files.preview = null; ctx.navTo("Messages"); ctx.showToast("Offered file to Messages"); },
    "fl-pv-details": (S) => {
      if (!S.files.preview) return;
      S.files.preview.menuOpen = false;
      S.files.detailsId = S.files.preview.id;
    },
    "fl-pv-delete": (S, _el, ctx) => {
      if (!S.files.preview) return;
      const id = S.files.preview.id;
      S.files.preview.menuOpen = false;
      const it = S.files.items.find((x) => x.id === id);
      if (!it) return;
      ctx.openConfirm({
        id: "fl-pv-del-confirm",
        title: `Move "${it.name}" to the Trash?`,
        description: "You can restore it from Trash for 30 days.",
        confirmLabel: "Move to Trash",
        danger: true,
        onConfirm: () => {
          S.files.items = S.files.items.filter((x) => x.id !== id);
          S.files.trash.unshift({ ...it, origPath: it.path.join("/"), daysLeft: 30 });
          S.files.preview = null;
          ctx.showToast("1 item moved to Trash", "Undo", () => {
            S.files.trash = S.files.trash.filter((x) => x.id !== id);
            S.files.items.unshift(it);
            ctx.showToast("Restored file");
          });
        },
      });
    },

    /* ---------- Multi-Page Document Scanner actions ---------- */
    "sc-open": (S) => {
      S.files.toolsOpen = false;
      S.files.scanner = makeNewScannerState();
    },
    "sc-close": (S) => { S.files.scanner = null; },
    "sc-capture": (S, _el, ctx) => {
      if (!S.files.scanner || S.files.scanner.pages.length >= 12) return;
      S.files.scanner.pages.push(makeScanPage(S.files.scanner.pages.length + 1, "receipt"));
      ctx.showToast("Captured page");
    },
    "sc-add-image": (S, _el, ctx) => {
      if (!S.files.scanner || S.files.scanner.pages.length >= 12) return;
      S.files.scanner.pages.push(makeScanPage(S.files.scanner.pages.length + 1, "whiteboard"));
      ctx.showToast("Added image to scan");
    },
    "sc-move-page": (S, el) => {
      const sc = S.files.scanner;
      if (!sc) return;
      const idx = Number(el.dataset.idx);
      const next = idx + Number(el.dataset.dir);
      if (next < 0 || next >= sc.pages.length) return;
      const [pg] = sc.pages.splice(idx, 1);
      sc.pages.splice(next, 0, pg);
    },
    "sc-remove-page": (S, el) => {
      if (!S.files.scanner) return;
      S.files.scanner.pages.splice(Number(el.dataset.idx), 1);
    },
    "sc-retake-page": (S, el, ctx) => {
      const idx = Number(el.dataset.idx);
      if (S.files.scanner && S.files.scanner.pages[idx]) {
        S.files.scanner.pages[idx].rotate = 0;
        ctx.showToast(`Retook page ${idx + 1}`);
      }
    },
    "sc-correct-open": (S, el) => {
      if (S.files.scanner) { S.files.scanner.correctingIdx = Number(el.dataset.idx); S.files.scanner.activeCorner = "tl"; }
    },
    "sc-correct-cancel": (S) => { if (S.files.scanner) S.files.scanner.correctingIdx = null; },
    "sc-correct-apply": (S, _el, ctx) => { if (S.files.scanner) { S.files.scanner.correctingIdx = null; ctx.showToast("Page perspective corrected"); } },
    "sc-select-corner": (S, el) => { if (S.files.scanner) S.files.scanner.activeCorner = el.dataset.corner || "tl"; },
    "sc-nudge-corner": (S, el) => {
      const sc = S.files.scanner;
      if (!sc || sc.correctingIdx === null) return;
      const pg = sc.pages[sc.correctingIdx];
      const c = pg.corners[sc.activeCorner || "tl"];
      c.x = Math.max(4, Math.min(96, c.x + (Number(el.dataset.dx) || 0)));
      c.y = Math.max(4, Math.min(96, c.y + (Number(el.dataset.dy) || 0)));
    },
    "sc-set-rotate": (S, el) => {
      const sc = S.files.scanner;
      if (!sc || sc.correctingIdx === null) return;
      sc.pages[sc.correctingIdx].rotate = Number(el.dataset.deg) || 0;
    },
    "sc-toggle-ocr": (S, el) => {
      const idx = Number(el.dataset.idx);
      if (S.files.scanner && S.files.scanner.pages[idx]) {
        S.files.scanner.pages[idx].ocrOpen = !S.files.scanner.pages[idx].ocrOpen;
      }
    },
    "sc-open-links": (S) => { if (S.files.scanner) S.files.scanner.modal = "links"; },
    "sc-open-event": (S) => { if (S.files.scanner) S.files.scanner.modal = "event"; },
    "sc-open-note": (S) => { if (S.files.scanner) S.files.scanner.modal = "note"; },
    "sc-close-modal": (S) => { if (S.files.scanner) S.files.scanner.modal = null; },
    "sc-open-link-browser": (S, el, ctx) => {
      S.files.scanner = null;
      ctx.navTo("Browser", { url: el.dataset.url });
    },
    "sc-send-calendar": (S, _el, ctx) => { S.files.scanner = null; ctx.navTo("Calendar"); ctx.showToast("Opened suggested event in Calendar"); },
    "sc-send-note": (S, _el, ctx) => { S.files.scanner = null; ctx.navTo("Notes"); ctx.showToast("Saved scanned text to Notes"); },
    "sc-searchable-open": (S) => { if (S.files.scanner) S.files.scanner.searchableOpen = true; },
    "sc-searchable-close": (S) => { if (S.files.scanner) S.files.scanner.searchableOpen = false; },
    "sc-toggle-keep-text": (S, el) => {
      const idx = Number(el.dataset.idx);
      if (S.files.scanner && S.files.scanner.pages[idx]) {
        S.files.scanner.pages[idx].keepText = !S.files.scanner.pages[idx].keepText;
      }
    },
    "sc-save-draft": (S, _el, ctx) => {
      if (!S.files.scanner) return;
      S.files.savedScanDraft = JSON.parse(JSON.stringify(S.files.scanner.pages));
      ctx.showToast("Scan draft saved");
    },
    "sc-resume-draft": (S, _el, ctx) => {
      if (S.files.scanner && S.files.savedScanDraft) {
        S.files.scanner.pages = JSON.parse(JSON.stringify(S.files.savedScanDraft));
        ctx.showToast("Resumed saved scan draft");
      }
    },
    "sc-delete-draft-confirm": (S, _el, ctx) => {
      ctx.openConfirm({
        id: "sc-del-draft-confirm",
        title: "Delete this draft?",
        description: "The saved scan draft will be permanently removed.",
        confirmLabel: "Delete draft",
        danger: true,
        onConfirm: () => { S.files.savedScanDraft = null; ctx.showToast("Draft deleted"); },
      });
    },
    "sc-save-pdf": (S, el, ctx) => {
      const sc = S.files.scanner;
      if (!sc || sc.pages.length === 0) return;
      const searchable = el.dataset.searchable === "1";
      const fileName = `Scan-${new Date().toISOString().slice(11, 19).replace(/:/g, "")}${searchable ? "-Searchable" : ""}.pdf`;
      const newFile = {
        id: uid("f-scan"),
        name: fileName,
        kind: "Pdf",
        category: "Document",
        path: ["Internal storage", "Scans"],
        bytes: sc.pages.length * 420000,
        modified: Date.now(),
        modifiedLabel: "Just now",
        pdfPages: sc.pages.map((p, i) => `Scanned Page ${i + 1}${searchable && p.keepText ? " (Searchable OCR)" : ""}\n\n${p.ocr}`),
      };
      S.files.items.unshift(newFile);
      S.files.recent.unshift({ id: newFile.id, name: newFile.name, lapsed: false, when: "Just now" });
      S.files.scanner = null;
      S.files.location = { kind: "Folder", path: ["Internal storage", "Scans"] };
      ctx.showToast(`Saved ${fileName} to Scans`);
    },
  },
});

function makeScanPage(num, scene) {
  return {
    id: uid(`pg-${num}`),
    scene: scene || "receipt",
    rotate: 0,
    corners: { tl: { x: 14, y: 12 }, tr: { x: 86, y: 14 }, br: { x: 84, y: 88 }, bl: { x: 16, y: 86 } },
    ocrOpen: false,
    keepText: true,
    ocr: num === 1
      ? "Invoice #2049 · Alpha Hardware\nVisit https://alpha.local/guide\nDentist Follow-Up Dec 18, 2:00 PM"
      : `Recognized text from page ${num} on device.`,
  };
}

function makeNewScannerState() {
  return {
    pages: [makeScanPage(1, "receipt")],
    correctingIdx: null,
    activeCorner: "tl",
    searchableOpen: false,
    modal: null,
  };
}

function applyDestTransfer(S, mode, destPath, itemIds, conflictStrategy, ctx) {
  const destStr = destPath.join("/");
  for (const id of itemIds) {
    const it = S.files.items.find((x) => x.id === id);
    if (!it) continue;
    let nextName = it.name;
    const clash = S.files.items.find((x) => x.id !== it.id && x.path.join("/") === destStr && x.name.toLowerCase() === nextName.toLowerCase());
    if (clash) {
      if (conflictStrategy === "replace") {
        S.files.items = S.files.items.filter((x) => x.id !== clash.id);
      } else {
        nextName = nextName.replace(/(\.[^.]+)?$/, " (2)$1");
      }
    }
    if (mode === "move") {
      it.path = [...destPath];
      it.name = nextName;
    } else {
      S.files.items.push({ ...it, id: uid(`${it.id}-copy`), path: [...destPath], name: nextName, modified: Date.now(), modifiedLabel: "Just now" });
    }
  }
  S.files.destPicker = null;
  S.files.selecting = false;
  S.files.selectedIds = [];
  ctx.showToast(mode === "move" ? `Moved to ${destPath[destPath.length - 1]}` : `Copied to ${destPath[destPath.length - 1]}`);
}
})();
