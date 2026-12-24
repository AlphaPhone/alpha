(() => {
const P = (window.AlphaProto = window.AlphaProto || {});
const { ui, icon, svgAvatar } = P;
const { esc, fmtTime } = ui;

let _drvSeq = 100;
const nextId = (prefix) => `${prefix}-${++_drvSeq}`;
const REF_NOW = 1796950000000; // Dec 11, 2026 UTC (so 2026 = "This year (2026)", 2025 = "Last year (2025)")

const SORT_OPTIONS = [
  ["name", "Name"],
  ["modified", "Last modified"],
  ["modifiedByMe", "Last modified by me"],
  ["openedByMe", "Last opened by me"],
  ["storage", "Storage used"],
];

const TYPE_FILTERS = [
  ["folder", "Folders", "gfolder"],
  ["gdoc", "Documents", "gdoc"],
  ["gsheet", "Spreadsheets", "gsheet"],
  ["gslide", "Presentations", "gslide"],
  ["gpdf", "PDFs", "gpdf"],
  ["gimage", "Photos & images", "gimage"],
  ["gvideo", "Videos", "gvideo"],
  ["gaudio", "Audio", "gaudio"],
];

const PEOPLE_FILTERS = [
  ["me", "Alex Rivera (me)", "alex@alphacompute.ai"],
  ["maya", "Maya Chen", "maya@alphacompute.ai"],
  ["elena", "Elena Vance", "elena@alphacompute.ai"],
  ["daniel", "Daniel Park", "daniel@forma.studio"],
];

const MODIFIED_FILTERS = [
  ["today", "Today"],
  ["7d", "Last 7 days"],
  ["30d", "Last 30 days"],
  ["year", "This year (2026)"],
  ["lastYear", "Last year (2025)"],
  ["custom", "Custom date range"],
];

const DOC_STYLES = [
  ["Normal", 15, 400],
  ["Title", 22, 700],
  ["H1", 19, 700],
  ["H2", 17, 600],
  ["H3", 16, 600],
];

const SLIDE_DECK_BG = {
  midnight: { bg: "#1B2332", fg: "#FFFFFF" },
  paper: { bg: "#FFFFFF", fg: "#1F1F1F" },
  amber: { bg: "#FEF7E0", fg: "#1F1F1F" },
  forest: { bg: "#132A1E", fg: "#E6F4EA" },
};

const SPEEDS = [0.5, 1, 1.25, 1.5, 2];

/* ============================================================================
   Formatting, Initials, Icons & Safe Formula Evaluator for Google Sheets
   ============================================================================ */
function initialsOf(nameOrEmail) {
  const s = String(nameOrEmail || "").replace(/\([^)]*\)/g, "").trim();
  if (!s) return "?";
  const base = s.includes("@") ? s.split("@")[0].replace(/[._-]+/g, " ") : s;
  const parts = base.split(/\s+/).filter(Boolean);
  if (parts.length >= 2) return (parts[0][0] + parts[parts.length - 1][0]).toUpperCase();
  return base.slice(0, 2).toUpperCase();
}

function highlightMatches(text, query) {
  if (!query) return esc(text);
  const literal = query.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return text.split(new RegExp(`(${literal})`, "gi"))
    .map((part, i) => i % 2 ? `<mark class="drv-mark">${esc(part)}</mark>` : esc(part))
    .join("");
}

function fmtBytes(b) {
  if (!b || b <= 0) return "—";
  if (b < 1024) return `${b} B`;
  if (b < 1024 * 1024) return `${(b / 1024).toFixed(1)} KB`;
  if (b < 1024 * 1024 * 1024) return `${(b / (1024 * 1024)).toFixed(1)} MB`;
  return `${(b / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

function fileIconName(item) {
  if (item.kind === "folder" || item.kind === "sharedDrive") {
    return item.shared || item.kind === "sharedDrive" ? "gfolderShared" : "gfolder";
  }
  const map = {
    gdoc: "gdoc", gsheet: "gsheet", gslide: "gslide",
    gpdf: "gpdf", gimage: "gimage", gvideo: "gvideo",
    gaudio: "gaudio", gtext: "gtext",
  };
  return map[item.kind] || "gtext";
}

function kindLabel(kind) {
  const map = {
    folder: "Google Drive folder", sharedDrive: "Shared drive",
    gdoc: "Google Docs", gsheet: "Google Sheets", gslide: "Google Slides",
    gpdf: "PDF", gimage: "Image", gvideo: "Video", gaudio: "Audio", gtext: "Text",
  };
  return map[kind] || "File";
}

function roleLabel(role) {
  if (role === "editor") return "Editor";
  if (role === "commenter") return "Commenter";
  if (role === "owner") return "Owner";
  return "Viewer";
}

function colLetter(idx) {
  return String.fromCharCode(65 + idx);
}

function parseCellRef(ref) {
  const m = /^([A-Z])(\d+)$/i.exec(String(ref || "").trim());
  if (!m) return null;
  const col = m[1].toUpperCase().charCodeAt(0) - 65;
  const row = Number(m[2]) - 1;
  if (col < 0 || col > 25 || row < 0 || row > 99) return null;
  return { row, col };
}

function evalSheetCell(sheet, r, c, depth = 0) {
  if (depth > 8) return "#REF!";
  const raw = (sheet.cells[r] && sheet.cells[r][c] !== undefined) ? String(sheet.cells[r][c]) : "";
  if (!raw.startsWith("=")) return raw;
  const expr = raw.slice(1).trim();
  const numOf = (rr, cc) => {
    const v = evalSheetCell(sheet, rr, cc, depth + 1);
    const cleaned = String(v).replace(/[$,%\s,]/g, "");
    const n = Number(cleaned);
    return Number.isFinite(n) ? n : 0;
  };
  const rangeVals = (startRef, endRef) => {
    const a = parseCellRef(startRef);
    const b = parseCellRef(endRef);
    if (!a || !b) return [];
    const out = [];
    for (let rr = Math.min(a.row, b.row); rr <= Math.max(a.row, b.row); rr++) {
      for (let cc = Math.min(a.col, b.col); cc <= Math.max(a.col, b.col); cc++) {
        if (sheet.cells[rr] && sheet.cells[rr][cc]) out.push(numOf(rr, cc));
      }
    }
    return out;
  };
  const fnMatch = /^(SUM|AVG|AVERAGE|MIN|MAX|COUNT)\(([A-Z]\d+):([A-Z]\d+)\)$/i.exec(expr);
  if (fnMatch) {
    const fn = fnMatch[1].toUpperCase();
    const vals = rangeVals(fnMatch[2], fnMatch[3]);
    if (vals.length === 0) return "0";
    if (fn === "SUM") return String(Math.round(vals.reduce((a, b) => a + b, 0) * 100) / 100);
    if (fn === "AVG" || fn === "AVERAGE") return String(Math.round((vals.reduce((a, b) => a + b, 0) / vals.length) * 100) / 100);
    if (fn === "MIN") return String(Math.min(...vals));
    if (fn === "MAX") return String(Math.max(...vals));
    if (fn === "COUNT") return String(vals.length);
  }
  const replaced = expr.replace(/\b([A-Z]\d+)\b/gi, (ref) => {
    const p = parseCellRef(ref);
    return p ? String(numOf(p.row, p.col)) : "0";
  });
  const tokens = replaced.match(/(\d+(?:\.\d+)?|[+\-*/()])/g);
  if (!tokens || tokens.join("") !== replaced.replace(/\s+/g, "")) return "#ERR";
  try {
    let idx = 0;
    const parseExpr = () => {
      let left = parseTerm();
      while (idx < tokens.length && (tokens[idx] === "+" || tokens[idx] === "-")) {
        const op = tokens[idx++];
        const right = parseTerm();
        left = op === "+" ? left + right : left - right;
      }
      return left;
    };
    const parseTerm = () => {
      let left = parseFactor();
      while (idx < tokens.length && (tokens[idx] === "*" || tokens[idx] === "/")) {
        const op = tokens[idx++];
        const right = parseFactor();
        left = op === "*" ? left * right : (right === 0 ? NaN : left / right);
      }
      return left;
    };
    const parseFactor = () => {
      if (tokens[idx] === "(") {
        idx++;
        const v = parseExpr();
        if (tokens[idx] === ")") idx++;
        return v;
      }
      if (tokens[idx] === "-") { idx++; return -parseFactor(); }
      return Number(tokens[idx++] || 0);
    };
    const val = parseExpr();
    if (!Number.isFinite(val)) return "#DIV/0!";
    return String(Math.round(val * 100) / 100);
  } catch (_) {
    return "#ERR";
  }
}

function formatSheetDisplay(sheet, r, c) {
  const val = evalSheetCell(sheet, r, c);
  const fmt = sheet.cellFormats && sheet.cellFormats[`${r},${c}`];
  const n = Number(val);
  if (fmt && fmt.numFmt && val !== "") {
    if (fmt.numFmt === "currency" && Number.isFinite(n)) return `$${n.toLocaleString("en-US", { minimumFractionDigits: 0, maximumFractionDigits: 2 })}`;
    if (fmt.numFmt === "percent" && Number.isFinite(n)) return `${Math.round(n * 100)}%`;
    if (fmt.numFmt === "date") return /^\d{4}-\d{2}-\d{2}$/.test(val) ? val : "Dec 11, 2026";
  }
  return val;
}

function moveFormulaRefs(raw, moveRow, moveCol) {
  if (!raw.startsWith("=")) return raw;
  return raw.replace(/\b([A-Z]\d+)\b/gi, (ref) => {
    const p = parseCellRef(ref);
    return p ? `${colLetter(moveCol(p.col))}${moveRow(p.row) + 1}` : ref;
  });
}

function moveCellFormats(sheet, moveRow, moveCol) {
  sheet.cellFormats = Object.fromEntries(Object.entries(sheet.cellFormats || {}).map(([key, fmt]) => {
    const [r, c] = key.split(",").map(Number);
    return [`${moveRow(r)},${moveCol(c)}`, fmt];
  }));
}

function pushDocUndo(doc) {
  doc.undoStack.push(doc.body);
  if (doc.undoStack.length > 30) doc.undoStack.shift();
  doc.redoStack = [];
}

function pushWorkbookUndo(wb) {
  wb.undoStack = wb.undoStack || [];
  wb.redoStack = [];
  wb.undoStack.push(JSON.stringify(wb.sheets));
  if (wb.undoStack.length > 20) wb.undoStack.shift();
}

function itemSearchableText(item) {
  const parts = [item.name, item.owner, item.ownerEmail, item.description];
  if (item.doc && item.doc.body) parts.push(item.doc.body);
  if (item.pdfPages) parts.push(...item.pdfPages.map((p) => `${p.title} ${p.body}`));
  if (item.deck && item.deck.slides) parts.push(...item.deck.slides.map((s) => `${s.title} ${s.body} ${s.notes || ""}`));
  if (item.workbook && item.workbook.sheets) {
    for (const sh of item.workbook.sheets) parts.push(sh.name, ...(sh.cells || []).flat());
  }
  if (item.textContent) parts.push(item.textContent);
  return parts.filter(Boolean).join(" ").toLowerCase();
}

/** Check if a video file has a matching sidecar .vtt or .srt file in the same folder */
function findSidecarCaptions(S, videoItem) {
  if (!videoItem) return null;
  const stem = videoItem.name.replace(/\.[^.]+$/, "").toLowerCase();
  return S.drive.items.find((f) => {
    if (f.trashed || f.parentId !== videoItem.parentId || f.id === videoItem.id) return false;
    const low = f.name.toLowerCase();
    return low === `${stem}.vtt` || low === `${stem}.srt`;
  }) || null;
}

/* ============================================================================
   Inline SVG Thumbnail Previews (preserveAspectRatio slice + Dark Mode Tokens)
   ============================================================================ */
function renderFileThumbnail(item) {
  const par = 'preserveAspectRatio="xMidYMid slice"';
  if (item.kind === "gdoc") {
    return `<svg viewBox="0 0 160 100" ${par} aria-hidden="true">
      <rect width="160" height="100" fill="var(--drv-thumb-doc-bg)"/>
      <rect x="16" y="14" width="76" height="8" rx="3" fill="#4285F4" opacity="0.88"/>
      <rect x="16" y="30" width="128" height="5" rx="2" fill="var(--drv-thumb-line)" opacity="0.65"/>
      <rect x="16" y="40" width="118" height="5" rx="2" fill="var(--drv-thumb-line)" opacity="0.5"/>
      <rect x="16" y="50" width="124" height="5" rx="2" fill="var(--drv-thumb-line)" opacity="0.5"/>
      <rect x="16" y="64" width="96" height="5" rx="2" fill="var(--drv-thumb-line)" opacity="0.45"/>
      <rect x="16" y="74" width="110" height="5" rx="2" fill="var(--drv-thumb-line)" opacity="0.4"/>
    </svg>`;
  }
  if (item.kind === "gsheet") {
    return `<svg viewBox="0 0 160 100" ${par} aria-hidden="true">
      <rect width="160" height="100" fill="var(--drv-thumb-sheet-bg)"/>
      <rect x="0" y="0" width="160" height="22" fill="var(--drv-thumb-sheet-hdr)"/>
      <line x1="0" y1="22" x2="160" y2="22" stroke="#0F9D58" stroke-width="1.2"/>
      <line x1="0" y1="42" x2="160" y2="42" stroke="var(--drv-border)"/>
      <line x1="0" y1="62" x2="160" y2="62" stroke="var(--drv-border)"/>
      <line x1="0" y1="82" x2="160" y2="82" stroke="var(--drv-border)"/>
      <line x1="56" y1="0" x2="56" y2="100" stroke="var(--drv-border)"/>
      <line x1="108" y1="0" x2="108" y2="100" stroke="var(--drv-border)"/>
      <rect x="8" y="8" width="38" height="6" rx="2" fill="#0F9D58"/>
      <rect x="64" y="8" width="34" height="6" rx="2" fill="#0F9D58"/>
      <rect x="116" y="8" width="32" height="6" rx="2" fill="#0F9D58"/>
      <rect x="8" y="29" width="32" height="5" rx="2" fill="var(--drv-thumb-line)" opacity="0.55"/>
      <rect x="74" y="29" width="24" height="5" rx="2" fill="var(--drv-thumb-line)" opacity="0.65"/>
      <rect x="122" y="29" width="26" height="5" rx="2" fill="#0F9D58" opacity="0.8"/>
      <rect x="8" y="49" width="36" height="5" rx="2" fill="var(--drv-thumb-line)" opacity="0.55"/>
      <rect x="74" y="49" width="24" height="5" rx="2" fill="var(--drv-thumb-line)" opacity="0.65"/>
    </svg>`;
  }
  if (item.kind === "gslide") {
    return `<svg viewBox="0 0 160 100" ${par} aria-hidden="true">
      <rect width="160" height="100" fill="#1B2332"/>
      <rect x="14" y="22" width="84" height="10" rx="3" fill="#FFFFFF"/>
      <rect x="14" y="38" width="58" height="5" rx="2" fill="#A8C7FA"/>
      <rect x="14" y="54" width="70" height="4" rx="2" fill="#C4C7C5" opacity="0.6"/>
      <rect x="14" y="64" width="60" height="4" rx="2" fill="#C4C7C5" opacity="0.5"/>
      <circle cx="126" cy="52" r="22" fill="#F4B400" opacity="0.22"/>
      <circle cx="126" cy="52" r="12" fill="#F4B400" opacity="0.72"/>
    </svg>`;
  }
  if (item.kind === "gpdf") {
    return `<svg viewBox="0 0 160 100" ${par} aria-hidden="true">
      <rect width="160" height="100" fill="var(--drv-thumb-pdf-bg)"/>
      <rect x="16" y="14" width="128" height="16" rx="3" fill="#EA4335" opacity="0.18"/>
      <rect x="22" y="19" width="62" height="6" rx="2" fill="#EA4335"/>
      <rect x="16" y="38" width="128" height="4" rx="2" fill="var(--drv-thumb-line)" opacity="0.55"/>
      <rect x="16" y="48" width="114" height="4" rx="2" fill="var(--drv-thumb-line)" opacity="0.45"/>
      <rect x="16" y="60" width="56" height="28" rx="4" fill="#EA4335" opacity="0.16"/>
      <rect x="80" y="60" width="64" height="28" rx="4" fill="#4285F4" opacity="0.16"/>
    </svg>`;
  }
  if (item.kind === "gimage") {
    return `<svg viewBox="0 0 160 100" ${par} aria-hidden="true">
      <defs><linearGradient id="drv-img-g" x1="0" y1="0" x2="1" y2="1">
        <stop offset="0%" stop-color="#1E293B"/><stop offset="100%" stop-color="#0F172A"/>
      </linearGradient></defs>
      <rect width="160" height="100" fill="url(#drv-img-g)"/>
      <rect x="44" y="14" width="72" height="72" rx="14" fill="#334155" stroke="#94A3B8" stroke-width="2"/>
      <rect x="52" y="22" width="56" height="56" rx="8" fill="#0B57D0" opacity="0.4"/>
      <circle cx="80" cy="50" r="14" fill="#A8C7FA" opacity="0.85"/>
    </svg>`;
  }
  if (item.kind === "gvideo") {
    return `<svg viewBox="0 0 160 100" ${par} aria-hidden="true">
      <defs><linearGradient id="drv-vid-g" x1="0" y1="0" x2="1" y2="1">
        <stop offset="0%" stop-color="#1F2937"/><stop offset="100%" stop-color="#111827"/>
      </linearGradient></defs>
      <rect width="160" height="100" fill="url(#drv-vid-g)"/>
      <path d="M0 78 Q42 52 84 68 T160 58 L160 100 L0 100 Z" fill="#0B57D0" opacity="0.38"/>
      <circle cx="80" cy="50" r="20" fill="rgba(0,0,0,0.62)"/>
      <polygon points="74,40 92,50 74,60" fill="#FFFFFF"/>
    </svg>`;
  }
  if (item.kind === "gaudio") {
    return `<svg viewBox="0 0 160 100" ${par} aria-hidden="true">
      <rect width="160" height="100" fill="var(--drv-thumb-audio-bg)"/>
      <circle cx="80" cy="50" r="22" fill="#EA4335" opacity="0.16"/>
      <path fill="none" stroke="#EA4335" stroke-width="3" stroke-linecap="round" d="M68 54v-5a12 12 0 0 1 24 0v5"/>
      <rect x="65" y="51" width="6" height="12" rx="2.5" fill="#EA4335"/>
      <rect x="89" y="51" width="6" height="12" rx="2.5" fill="#EA4335"/>
    </svg>`;
  }
  return `<svg viewBox="0 0 160 100" ${par} aria-hidden="true">
    <rect width="160" height="100" fill="#1E1F22"/>
    <rect x="14" y="16" width="44" height="5" rx="2" fill="#A8C7FA"/>
    <rect x="14" y="28" width="98" height="4" rx="2" fill="#81C995"/>
    <rect x="24" y="39" width="84" height="4" rx="2" fill="#E3E3E3" opacity="0.7"/>
    <rect x="24" y="50" width="106" height="4" rx="2" fill="#E3E3E3" opacity="0.65"/>
    <rect x="14" y="64" width="64" height="4" rx="2" fill="#FDD663"/>
    <rect x="24" y="75" width="90" height="4" rx="2" fill="#E3E3E3" opacity="0.6"/>
  </svg>`;
}

/* ============================================================================
   Initial Drive Fixtures & State (100% Public-API Backed)
   ============================================================================ */
function createDriveItems() {
  const day = 86400000;
  return [
    // My Drive Folders
    {
      id: "fld-projects", name: "Projects", kind: "folder", parentId: "root",
      starred: true, shared: true, offline: false, trashed: false,
      bytes: 0, modifiedTs: REF_NOW - day, modifiedByMeTs: REF_NOW - day, openedByMeTs: REF_NOW - 10 * 3600000,
      modifiedLabel: "Dec 10", openedLabel: "Dec 10", reason: "You opened · Dec 10",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Oct 4, 2026", description: "Active Alpha Phone Q4 deliverables",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [
        { name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 },
        { name: "Maya Chen", email: "maya@alphacompute.ai", role: "editor", hue: 198 },
      ],
      activity: [{ actor: "Alex Rivera", text: "created folder Projects", time: "Oct 4" }],
    },
    {
      id: "fld-q4", name: "Q4 Launch", kind: "folder", parentId: "fld-projects",
      starred: false, shared: true, offline: false, trashed: false,
      bytes: 0, modifiedTs: REF_NOW - 5 * 3600000, modifiedByMeTs: REF_NOW - 5 * 3600000, openedByMeTs: REF_NOW - 4 * 3600000,
      modifiedLabel: "Today", openedLabel: "Today", reason: "You opened · Today",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Nov 12, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [
        { name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 },
        { name: "Maya Chen", email: "maya@alphacompute.ai", role: "editor", hue: 198 },
        { name: "Elena Vance", email: "elena@alphacompute.ai", role: "commenter", hue: 145 },
      ],
      activity: [{ actor: "Maya Chen", text: "edited", time: "Yesterday" }],
    },
    {
      id: "fld-design", name: "Design Assets", kind: "folder", parentId: "root",
      starred: false, shared: false, offline: false, trashed: false,
      bytes: 0, modifiedTs: REF_NOW - 2 * day, modifiedByMeTs: REF_NOW - 2 * day, openedByMeTs: REF_NOW - 2 * day,
      modifiedLabel: "Dec 9", openedLabel: "Dec 9", reason: "You edited · Dec 9",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Sep 18, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [{ name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 }],
      activity: [{ actor: "Alex Rivera", text: "edited", time: "Dec 8" }],
    },
    {
      id: "fld-finance", name: "Finance", kind: "folder", parentId: "root",
      starred: false, shared: false, offline: false, trashed: false,
      bytes: 0, modifiedTs: REF_NOW - 3 * day, modifiedByMeTs: REF_NOW - 3 * day, openedByMeTs: REF_NOW - 12 * 3600000,
      modifiedLabel: "Dec 8", openedLabel: "Dec 10", reason: "You opened · Dec 10",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Aug 2, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [{ name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 }],
      activity: [{ actor: "Alex Rivera", text: "edited", time: "11:40 AM" }],
    },
    {
      id: "fld-media", name: "Media", kind: "folder", parentId: "root",
      starred: false, shared: false, offline: false, trashed: false,
      bytes: 0, modifiedTs: REF_NOW - 4 * day, modifiedByMeTs: REF_NOW - 4 * day, openedByMeTs: REF_NOW - 4 * day,
      modifiedLabel: "Dec 7", openedLabel: "Dec 7", reason: "You opened · Dec 7",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Oct 20, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [{ name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 }],
      activity: [],
    },

    // Shared Drives (NO invented member count line!)
    {
      id: "sd-hw", name: "Alpha Hardware Team", kind: "sharedDrive", parentId: "sharedDrives",
      starred: false, shared: true, offline: false, trashed: false,
      bytes: 0, modifiedTs: REF_NOW - day, modifiedByMeTs: REF_NOW - 2 * day, openedByMeTs: REF_NOW - day,
      modifiedLabel: "Dec 10", openedLabel: "Dec 10", reason: "",
      owner: "Alpha Hardware Team", ownerEmail: "hardware@alphacompute.ai", createdLabel: "Jun 1, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [
        { name: "Alex Rivera", email: "alex@alphacompute.ai", role: "editor", hue: 264 },
        { name: "Maya Chen", email: "maya@alphacompute.ai", role: "editor", hue: 198 },
      ],
      activity: [],
    },
    {
      id: "sd-ds", name: "Design Systems", kind: "sharedDrive", parentId: "sharedDrives",
      starred: false, shared: true, offline: false, trashed: false,
      bytes: 0, modifiedTs: REF_NOW - 2 * day, modifiedByMeTs: REF_NOW - 3 * day, openedByMeTs: REF_NOW - 2 * day,
      modifiedLabel: "Dec 9", openedLabel: "Dec 9", reason: "",
      owner: "Design Systems", ownerEmail: "design@alphacompute.ai", createdLabel: "Jul 14, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [
        { name: "Alex Rivera", email: "alex@alphacompute.ai", role: "editor", hue: 264 },
        { name: "Daniel Park", email: "daniel@forma.studio", role: "editor", hue: 34 },
      ],
      activity: [],
    },

    // Root Representative Files (My Drive Grid shows folder pills + 16:10 file cards)
    {
      id: "doc-launch", name: "Q4 Product Launch Plan", kind: "gdoc", parentId: "root",
      starred: true, shared: true, offline: true, trashed: false,
      bytes: 184320, modifiedTs: REF_NOW - 3600000, modifiedByMeTs: REF_NOW - 3600000, openedByMeTs: REF_NOW - 1800000,
      modifiedLabel: "2:15 PM", openedLabel: "2:45 PM", reason: "You edited · 2:15 PM",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Nov 14, 2026",
      description: "Q4 Alpha Phone release milestones and sign-off gates",
      generalAccess: "restricted", linkRole: "commenter",
      accessProposals: [
        { id: "prop-1", name: "Jordan Patel", email: "jordan@alphacompute.ai", requestedRole: "editor", message: "Need to update carrier rollout dates.", hue: 112 },
      ],
      collaborators: [
        { name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 },
        { name: "Maya Chen", email: "maya@alphacompute.ai", role: "editor", hue: 198 },
        { name: "Elena Vance", email: "elena@alphacompute.ai", role: "commenter", hue: 145 },
      ],
      activity: [
        { actor: "Alex Rivera", text: "edited", time: "2:15 PM" },
        { actor: "Maya Chen", text: "commented", time: "1:04 PM" },
      ],
      doc: {
        body: "Q4 Product Launch Plan\n\n1. Executive Summary\nAlpha Phone ships in Q4 with the on-device resident agent, native Workspace integrations, and verified offline resilience across core apps.\n\n2. Launch Milestones\n• Dec 12 — Hardware EVT thermal verification sign-off\n• Dec 15 — Carrier VoLTE & visual voicemail certification lock\n• Dec 18 — Pilot cohort OTA rollout (500 devices)\n• Dec 22 — Press embargo lift and keynote stream\n\n3. Readiness Checklist\nAll core areas pass end-to-end QA, Google account auth sharing across Gmail and Drive is verified, and emergency call protections remain enforced.",
        undoStack: [], redoStack: [],
        format: { bold: false, italic: false, underline: false, strike: false, align: "left", style: "Normal", fontSize: 15, color: "", highlight: "", list: "none", lineSpacing: 1.65 },
        comments: [
          { id: "cm-1", author: "Maya Chen", time: "1:04 PM", quote: "Hardware EVT thermal verification sign-off", text: "Shenzhen units hit 38.4°C peak — ready to mark complete.", resolved: false, replies: [{ author: "Alex Rivera", time: "1:20 PM", text: "Updated! Linking Thermal-Bench-Report.pdf too." }] },
          { id: "cm-2", author: "Elena Vance", time: "Yesterday", quote: "Carrier VoLTE & visual voicemail certification", text: "Bundle 412 cleared lab regression.", resolved: false, replies: [] },
        ],
      },
    },
    {
      id: "sheet-budget", name: "Q4 Budget & Forecast", kind: "gsheet", parentId: "root",
      starred: true, shared: true, offline: false, trashed: false,
      bytes: 294912, modifiedTs: REF_NOW - 4 * 3600000, modifiedByMeTs: REF_NOW - 4 * 3600000, openedByMeTs: REF_NOW - 3 * 3600000,
      modifiedLabel: "11:40 AM", openedLabel: "12:05 PM", reason: "You edited · 11:40 AM",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Oct 10, 2026", description: "Hardware, cloud, and launch spend",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [
        { name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 },
        { name: "Elena Vance", email: "elena@alphacompute.ai", role: "editor", hue: 145 },
      ],
      activity: [{ actor: "Alex Rivera", text: "edited", time: "11:40 AM" }],
      workbook: {
        activeTab: 0, freezeHeader: true, undoStack: [], redoStack: [],
        comments: [{ id: "scm-1", author: "Elena Vance", time: "Yesterday", cell: "B2", text: "Hardware EVT came in $6,800 under plan.", resolved: false }],
        sheets: [
          {
            name: "Q4 Budget",
            cells: [
              ["Category", "Planned", "Actual", "Variance", "Owner"],
              ["Hardware EVT", "145000", "138200", "=B2-C2", "Maya"],
              ["Cloud Infra", "38000", "35400", "=B3-C3", "Alex"],
              ["Carrier Lab", "24500", "24500", "=B4-C4", "Elena"],
              ["Design Studio", "32000", "29800", "=B5-C5", "Daniel"],
              ["Launch Event", "54000", "48900", "=B6-C6", "Maya"],
              ["Total", "=SUM(B2:B6)", "=SUM(C2:C6)", "=SUM(D2:D6)", ""],
              ["Average", "=AVERAGE(B2:B6)", "=AVERAGE(C2:C6)", "=AVERAGE(D2:D6)", ""],
              ["", "", "", "", ""],
              ["", "", "", "", ""],
            ],
            cellFormats: {
              "1,1": { numFmt: "currency" }, "1,2": { numFmt: "currency" }, "1,3": { numFmt: "currency" },
              "2,1": { numFmt: "currency" }, "2,2": { numFmt: "currency" }, "2,3": { numFmt: "currency" },
              "3,1": { numFmt: "currency" }, "3,2": { numFmt: "currency" }, "3,3": { numFmt: "currency" },
              "4,1": { numFmt: "currency" }, "4,2": { numFmt: "currency" }, "4,3": { numFmt: "currency" },
              "5,1": { numFmt: "currency" }, "5,2": { numFmt: "currency" }, "5,3": { numFmt: "currency" },
              "6,0": { bold: true }, "6,1": { bold: true, numFmt: "currency" }, "6,2": { bold: true, numFmt: "currency" }, "6,3": { bold: true, numFmt: "currency" },
              "7,1": { numFmt: "currency" }, "7,2": { numFmt: "currency" }, "7,3": { numFmt: "currency" },
            },
          },
          {
            name: "Headcount",
            cells: [
              ["Team", "Current", "Open", "Total", "Location"],
              ["Hardware", "12", "2", "=B2+C2", "SF"],
              ["OS & Runtime", "18", "3", "=B3+C3", "SF / Remote"],
              ["Design", "6", "1", "=B4+C4", "NY"],
              ["QA & Release", "8", "1", "=B5+C5", "SF"],
              ["Total", "=SUM(B2:B5)", "=SUM(C2:C5)", "=SUM(D2:D5)", ""],
              ["", "", "", "", ""],
              ["", "", "", "", ""],
            ],
            cellFormats: { "5,0": { bold: true }, "5,1": { bold: true }, "5,2": { bold: true }, "5,3": { bold: true } },
          },
        ],
      },
    },
    {
      id: "img-render", name: "Prototype-Enclosure-Render.png", kind: "gimage", parentId: "root",
      starred: false, shared: true, offline: false, trashed: false,
      bytes: 3774873, modifiedTs: REF_NOW - 3 * day, modifiedByMeTs: REF_NOW - 3 * day, openedByMeTs: REF_NOW - 2 * day,
      modifiedLabel: "Dec 8", openedLabel: "Dec 9", reason: "Daniel Park shared · Dec 8",
      owner: "Daniel Park", ownerEmail: "daniel@forma.studio", createdLabel: "Dec 8, 2026", description: "Rev C aluminum enclosure render",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [
        { name: "Daniel Park", email: "daniel@forma.studio", role: "owner", hue: 34 },
        { name: "Alex Rivera", email: "alex@alphacompute.ai", role: "editor", hue: 264 },
      ],
      activity: [],
      image: { dims: "3840 × 2160" },
    },

    // Google Slides (deck carries its own presentation.layouts[] — no Change theme / Change layout on existing slides)
    {
      id: "slide-keynote", name: "Alpha Phone Keynote", kind: "gslide", parentId: "fld-q4",
      starred: true, shared: true, offline: false, trashed: false,
      bytes: 4613734, modifiedTs: REF_NOW - day, modifiedByMeTs: REF_NOW - 2 * day, openedByMeTs: REF_NOW - day,
      modifiedLabel: "Yesterday", openedLabel: "Yesterday", reason: "You opened · Yesterday",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Nov 22, 2026", description: "Q4 keynote presentation",
      generalAccess: "anyone", linkRole: "viewer", accessProposals: [],
      collaborators: [
        { name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 },
        { name: "Daniel Park", email: "daniel@forma.studio", role: "editor", hue: 34 },
      ],
      activity: [{ actor: "Daniel Park", text: "edited", time: "Yesterday" }],
      deck: {
        activeSlide: 0,
        layouts: [
          { id: "lay-title", displayName: "Title slide", bg: "midnight" },
          { id: "lay-title-body", displayName: "Title and body", bg: "paper" },
          { id: "lay-section", displayName: "Section header", bg: "forest" },
          { id: "lay-two-col", displayName: "Title and two columns", bg: "amber" },
          { id: "lay-caption", displayName: "Caption", bg: "paper" },
          { id: "lay-blank", displayName: "Blank", bg: "paper" },
        ],
        comments: [
          { id: "slcm-1", author: "Daniel Park", time: "Dec 9", slide: 3, text: "Updated display and thermal callout hierarchy.", resolved: false },
        ],
        slides: [
          { id: "sl-1", layout: "Title slide", bg: "midnight", title: "Alpha Phone", body: "Personal Agent Hardware · Q4 Launch Keynote", notes: "Pause 3 seconds on stage before introducing the live on-device demo." },
          { id: "sl-2", layout: "Title and body", bg: "paper", title: "Built Around One Resident Agent", body: "• Private on-device reasoning with explicit approval gates\n• Native Workspace access across Gmail, Calendar & Drive\n• Sub-second voice and touch handoffs", notes: "Highlight that Google account sign-in is shared once across Mail and Drive." },
          { id: "sl-3", layout: "Title and two columns", bg: "amber", title: "Hardware EVT Milestones", body: "Thermal Peak: 38.4°C under sustained load\nBattery Life: 36h mixed agent usage\nDisplay: 412×915 high-DPI OLED with adaptive type", notes: "Reference Thermal-Bench-Report.pdf for press Q&A." },
          { id: "sl-4", layout: "Section header", bg: "forest", title: "Live Demo & Q&A", body: "Pilot cohort ships December 18", notes: "Switch HDMI feed to live Alpha unit in Studio B." },
        ],
      },
    },

    // PDF (4 continuous pages)
    {
      id: "pdf-thermal", name: "Thermal-Bench-Report.pdf", kind: "gpdf", parentId: "fld-projects",
      starred: false, shared: true, offline: true, trashed: false,
      bytes: 2516582, modifiedTs: REF_NOW - 2 * day, modifiedByMeTs: REF_NOW - 3 * day, openedByMeTs: REF_NOW - 6 * 3600000,
      modifiedLabel: "Dec 9", openedLabel: "Today", reason: "Maya Chen shared · Dec 9",
      owner: "Maya Chen", ownerEmail: "maya@alphacompute.ai", createdLabel: "Dec 8, 2026", description: "Shenzhen chamber #4 EVT Rev C results",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [
        { name: "Maya Chen", email: "maya@alphacompute.ai", role: "owner", hue: 198 },
        { name: "Alex Rivera", email: "alex@alphacompute.ai", role: "editor", hue: 264 },
      ],
      activity: [{ actor: "Maya Chen", text: "edited", time: "Dec 9" }],
      pdfPages: [
        { title: "Thermal Bench Verification — EVT Rev C", body: "Test Facility: Shenzhen Thermal Chamber #4\nAmbient Temp: 23.0°C · Relative Humidity: 45%\n\nSummary Result: PASS. Sustained 45-minute local LLM inference plus 5G streaming stayed at 38.4°C skin peak, 3.6°C below the 42.0°C comfort ceiling." },
        { title: "2. Enclosure Hotspot Mapping", body: "Upper Rear Frame: 38.4°C (near SoC vapor chamber)\nDisplay Center: 36.1°C\nLower Grip Zone: 32.8°C\nBattery Pack Internal: 37.9°C\n\nVapor chamber revision C reduced hot-spot delta by 2.3°C compared to EVT Rev B." },
        { title: "3. Power & Throttling Telemetry", body: "Sustained package power held steady at 4.8W with zero frequency drop over the first 28 minutes. Gentle 8% step-down maintained 42 tokens/sec local generation through minute 45." },
        { title: "4. Sign-Off & Next Steps", body: "Approved for pilot batch CNC production (500 units).\n\nSigned: Maya Chen (Hardware Lead) · Dec 9, 2026" },
      ],
    },

    // Video (MP4) + matching sidecar .vtt in fld-media (CC only appears when sidecar exists!)
    {
      id: "vid-demo", name: "Studio-Demo-Walkthrough.mp4", kind: "gvideo", parentId: "fld-media",
      starred: false, shared: false, offline: false, trashed: false,
      bytes: 48234496, modifiedTs: REF_NOW - 3 * day, modifiedByMeTs: REF_NOW - 3 * day, openedByMeTs: REF_NOW - 2 * day,
      modifiedLabel: "Dec 8", openedLabel: "Dec 9", reason: "You opened · Dec 9",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Dec 8, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [{ name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 }],
      activity: [],
      video: {
        duration: 150,
        captions: [
          { at: 0, text: "Welcome to Studio B — walking through the EVT prototype enclosure." },
          { at: 35, text: "Here you can see the Material 3 Google Drive integration running live." },
          { at: 80, text: "Switching to dark theme preserves exact contrast across Docs and Sheets." },
          { at: 115, text: "Ask Alpha summarizes the thermal report without leaving the document." },
        ],
      },
    },
    {
      id: "vtt-demo", name: "Studio-Demo-Walkthrough.vtt", kind: "gtext", parentId: "fld-media",
      starred: false, shared: false, offline: false, trashed: false,
      bytes: 1240, modifiedTs: REF_NOW - 3 * day, modifiedByMeTs: REF_NOW - 3 * day, openedByMeTs: REF_NOW - 3 * day,
      modifiedLabel: "Dec 8", openedLabel: "Dec 8", reason: "You edited · Dec 8",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Dec 8, 2026", description: "Sidecar captions for Studio-Demo-Walkthrough.mp4",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [{ name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 }],
      activity: [],
      textContent: "WEBVTT\n\n00:00.000 --> 00:35.000\nWelcome to Studio B — walking through the EVT prototype enclosure.\n\n00:35.000 --> 01:20.000\nHere you can see the Material 3 Google Drive integration running live.\n",
    },

    // Audio (MP3 — minimal real player, no invented waveform or stereo metadata)
    {
      id: "aud-sync", name: "Design-Review-Sync.mp3", kind: "gaudio", parentId: "fld-media",
      starred: false, shared: false, offline: true, trashed: false,
      bytes: 14680064, modifiedTs: REF_NOW - 4 * day, modifiedByMeTs: REF_NOW - 4 * day, openedByMeTs: REF_NOW - 4 * day,
      modifiedLabel: "Dec 7", openedLabel: "Dec 7", reason: "You opened · Dec 7",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Dec 7, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [{ name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 }],
      activity: [],
      audio: { duration: 860 },
    },

    // Plain Text / Markdown (read-only preview + search + Open with)
    {
      id: "txt-config", name: "release-config.md", kind: "gtext", parentId: "fld-projects",
      starred: false, shared: false, offline: true, trashed: false,
      bytes: 4280, modifiedTs: REF_NOW - day, modifiedByMeTs: REF_NOW - day, openedByMeTs: REF_NOW - 8 * 3600000,
      modifiedLabel: "Dec 10", openedLabel: "Dec 10", reason: "You edited · Dec 10",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Dec 3, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [{ name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 }],
      activity: [],
      textContent: `# Alpha Phone Q4 Release Config\n\nchannel: pilot-evt\nversion: 2.4.0-rc3\ntarget_device: alpha-p1\n\n## Workspace Scopes\n- https://www.googleapis.com/auth/drive\n- https://www.googleapis.com/auth/gmail.modify\n- https://www.googleapis.com/auth/calendar\n\n## Feature Flags\ndrive_docs_editor: true\ndrive_sheets_formulas: true\ndrive_slides_present: true\noffline_pin_cache_mb: 512\n`,
    },

    // 2025 Archive PDF ("Last year (2025)")
    {
      id: "pdf-2025", name: "2025-Annual-Summary.pdf", kind: "gpdf", parentId: "fld-finance",
      starred: false, shared: false, offline: false, trashed: false,
      bytes: 1620400, modifiedTs: Date.UTC(2025, 10, 24), modifiedByMeTs: Date.UTC(2025, 10, 24), openedByMeTs: Date.UTC(2025, 11, 2),
      modifiedLabel: "Nov 2025", openedLabel: "Dec 2025", reason: "You opened · Dec 2025",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Nov 24, 2025", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [{ name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 }],
      activity: [],
      pdfPages: [{ title: "2025 Annual Summary", body: "FY2025 hardware R&D and seed prototype spend summary." }],
    },

    // Shared Drive Files
    {
      id: "doc-sd-1", name: "EVT Bring-up Checklist", kind: "gdoc", parentId: "sd-hw",
      starred: false, shared: true, offline: false, trashed: false,
      bytes: 98304, modifiedTs: REF_NOW - day, modifiedByMeTs: REF_NOW - 2 * day, openedByMeTs: REF_NOW - day,
      modifiedLabel: "Dec 10", openedLabel: "Dec 10", reason: "Maya Chen edited · Dec 10",
      owner: "Alpha Hardware Team", ownerEmail: "hardware@alphacompute.ai", createdLabel: "Nov 28, 2026", description: "",
      generalAccess: "restricted", linkRole: "editor", accessProposals: [],
      collaborators: [{ name: "Maya Chen", email: "maya@alphacompute.ai", role: "editor", hue: 198 }],
      activity: [],
      doc: {
        body: "EVT Bring-up Checklist\n\n• PMIC rail voltages verified\n• Wi-Fi 7 & Bluetooth 5.4 antenna tuning locked\n• Camera ISP calibration profile uploaded\n• Audio codec mic array beamforming verified",
        undoStack: [], redoStack: [],
        format: { bold: false, italic: false, underline: false, strike: false, align: "left", style: "Normal", fontSize: 15, color: "", highlight: "", list: "none", lineSpacing: 1.65 },
        comments: [],
      },
    },
    {
      id: "slide-sd-1", name: "Material 3 Token Audit", kind: "gslide", parentId: "sd-ds",
      starred: false, shared: true, offline: false, trashed: false,
      bytes: 2150400, modifiedTs: REF_NOW - 2 * day, modifiedByMeTs: REF_NOW - 2 * day, openedByMeTs: REF_NOW - 2 * day,
      modifiedLabel: "Dec 9", openedLabel: "Dec 9", reason: "Daniel Park edited · Dec 9",
      owner: "Design Systems", ownerEmail: "design@alphacompute.ai", createdLabel: "Nov 19, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [{ name: "Daniel Park", email: "daniel@forma.studio", role: "editor", hue: 34 }],
      activity: [],
      deck: {
        activeSlide: 0, comments: [],
        layouts: [
          { id: "sds-l1", displayName: "Title slide", bg: "paper" },
          { id: "sds-l2", displayName: "Title and body", bg: "midnight" },
          { id: "sds-l3", displayName: "Blank", bg: "paper" },
        ],
        slides: [
          { id: "sds-1", layout: "Title slide", bg: "paper", title: "Material 3 Token Audit", body: "Light & Dark WCAG AA verification", notes: "" },
          { id: "sds-2", layout: "Title and body", bg: "midnight", title: "Surface Hierarchy", body: "• Light: #FFFFFF / #F8FAFD / #EEF3FC\n• Dark: #131314 / #1B1C1D / #282A2C", notes: "" },
        ],
      },
    },

    // Shared with me items
    {
      id: "sh-doc-1", name: "Partner Press Brief", kind: "gdoc", parentId: "sharedWithMe",
      sharedWithMe: true, sharedBy: "Maya Chen", sharedDateLabel: "Dec 10",
      starred: false, shared: true, offline: false, trashed: false,
      bytes: 131072, modifiedTs: REF_NOW - day, modifiedByMeTs: REF_NOW - 2 * day, openedByMeTs: REF_NOW - day,
      modifiedLabel: "Dec 10", openedLabel: "Dec 10", reason: "Maya Chen shared · Dec 10",
      owner: "Maya Chen", ownerEmail: "maya@alphacompute.ai", createdLabel: "Dec 9, 2026", description: "",
      generalAccess: "restricted", linkRole: "commenter", accessProposals: [],
      collaborators: [
        { name: "Maya Chen", email: "maya@alphacompute.ai", role: "owner", hue: 198 },
        { name: "Alex Rivera", email: "alex@alphacompute.ai", role: "commenter", hue: 264 },
      ],
      activity: [],
      doc: {
        body: "Partner Press Brief (Embargo Dec 22)\n\nKey Talking Points\n1. Alpha Phone combines personal hardware with an on-device agent.\n2. Native Google Drive, Docs, Sheets, and Slides workflows work seamlessly over your existing Google account.\n3. Every external share or send requires explicit human approval.",
        undoStack: [], redoStack: [],
        format: { bold: false, italic: false, underline: false, strike: false, align: "left", style: "Normal", fontSize: 15, color: "", highlight: "", list: "none", lineSpacing: 1.65 },
        comments: [],
      },
    },
    {
      id: "sh-sheet-1", name: "Carrier Certification Matrix", kind: "gsheet", parentId: "sharedWithMe",
      sharedWithMe: true, sharedBy: "Elena Vance", sharedDateLabel: "Dec 9",
      starred: false, shared: true, offline: false, trashed: false,
      bytes: 172032, modifiedTs: REF_NOW - 2 * day, modifiedByMeTs: REF_NOW - 3 * day, openedByMeTs: REF_NOW - 2 * day,
      modifiedLabel: "Dec 9", openedLabel: "Dec 9", reason: "Elena Vance shared · Dec 9",
      owner: "Elena Vance", ownerEmail: "elena@alphacompute.ai", createdLabel: "Dec 4, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [
        { name: "Elena Vance", email: "elena@alphacompute.ai", role: "owner", hue: 145 },
        { name: "Alex Rivera", email: "alex@alphacompute.ai", role: "editor", hue: 264 },
      ],
      activity: [],
      workbook: {
        activeTab: 0, freezeHeader: true, undoStack: [], redoStack: [], comments: [],
        sheets: [
          {
            name: "Carriers",
            cells: [
              ["Carrier", "VoLTE", "Wi-Fi Call", "Pass Rate"],
              ["T-Mobile US", "Pass", "Pass", "0.99"],
              ["AT&T", "Pass", "Pass", "0.98"],
              ["Verizon", "Pass", "In Review", "0.95"],
              ["Average", "", "", "=AVERAGE(D2:D4)"],
            ],
            cellFormats: { "1,3": { numFmt: "percent" }, "2,3": { numFmt: "percent" }, "3,3": { numFmt: "percent" }, "4,3": { bold: true, numFmt: "percent" } },
          },
        ],
      },
    },
    {
      id: "sh-pdf-1", name: "Denton-Optical-Spec.pdf", kind: "gpdf", parentId: "sharedWithMe",
      sharedWithMe: true, sharedBy: "Daniel Park", sharedDateLabel: "Dec 7",
      starred: false, shared: true, offline: false, trashed: false,
      bytes: 942080, modifiedTs: REF_NOW - 4 * day, modifiedByMeTs: REF_NOW - 5 * day, openedByMeTs: REF_NOW - 4 * day,
      modifiedLabel: "Dec 7", openedLabel: "Dec 7", reason: "Daniel Park shared · Dec 7",
      owner: "Daniel Park", ownerEmail: "daniel@forma.studio", createdLabel: "Dec 6, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [
        { name: "Daniel Park", email: "daniel@forma.studio", role: "owner", hue: 34 },
        { name: "Alex Rivera", email: "alex@alphacompute.ai", role: "viewer", hue: 264 },
      ],
      activity: [],
      pdfPages: [
        { title: "Denton Optical Size Metrics", body: "Optical size range 12pt–144pt verified for Android dynamic text scaling up to 150%." },
        { title: "Public Sans Pairing", body: "Drive surfaces use geometric sans exclusively for crisp 12px–20px mobile hierarchy." },
      ],
    },

    // Trashed items
    {
      id: "tr-doc-1", name: "Q3-Draft", kind: "gdoc", parentId: "root",
      starred: false, shared: false, offline: false, trashed: true, trashedDaysLeft: 24,
      bytes: 64512, modifiedTs: REF_NOW - 30 * day, modifiedByMeTs: REF_NOW - 30 * day, openedByMeTs: REF_NOW - 30 * day,
      modifiedLabel: "Nov 11", openedLabel: "Nov 11", reason: "Deleted 6 days ago",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Sep 3, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [{ name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 }],
      activity: [],
      doc: { body: "Archived Q3 planning notes.", undoStack: [], redoStack: [], format: { bold: false, italic: false, underline: false, strike: false, align: "left", style: "Normal", fontSize: 15, color: "", highlight: "", list: "none", lineSpacing: 1.65 }, comments: [] },
    },
    {
      id: "tr-pdf-1", name: "Q3-Spec-Draft.pdf", kind: "gpdf", parentId: "fld-projects",
      starred: false, shared: false, offline: false, trashed: true, trashedDaysLeft: 12,
      bytes: 1887436, modifiedTs: REF_NOW - 45 * day, modifiedByMeTs: REF_NOW - 45 * day, openedByMeTs: REF_NOW - 45 * day,
      modifiedLabel: "Oct 26", openedLabel: "Oct 26", reason: "Deleted 18 days ago",
      owner: "Alex Rivera", ownerEmail: "alex@alphacompute.ai", createdLabel: "Aug 15, 2026", description: "",
      generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
      collaborators: [{ name: "Alex Rivera", email: "alex@alphacompute.ai", role: "owner", hue: 264 }],
      activity: [],
      pdfPages: [{ title: "Q3 Spec Draft", body: "Replaced by Q4 Product Launch Plan." }],
    },
  ];
}

function setOfflineCopy(item, enabled) {
  item.offline = enabled;
  delete item.offlinePages;
  if (!enabled) return;
  if (item.doc) item.offlinePages = [{ title: item.name, body: item.doc.body }];
  if (item.workbook) item.offlinePages = item.workbook.sheets.map(sheet => ({
    title: sheet.name,
    body: sheet.cells.map((row, r) => row.map((_, c) => evalSheetCell(sheet, r, c)).join("   ")).join("\n"),
  }));
  if (item.deck) item.offlinePages = item.deck.slides.map(({ title, body }) => ({ title, body }));
}

function createInitialDriveState() {
  const items = createDriveItems();
  for (const item of items) if (item.offline) setOfflineCopy(item, true);
  return {
    tab: "home", // "home" | "starred" | "shared" | "files"
    homeSub: "suggested", // "suggested" | "activity"
    filesSub: "myDrive", // "myDrive" | "sharedDrives"
    folderStack: [],
    drawerOpen: false,
    drawerSection: null, // null | "recent" | "offline" | "trash" | "settings" | "storage"
    viewMode: "list", // "list" | "grid"
    sortBy: "name",
    sortAsc: true,
    sortSheetOpen: false,
    createMenuOpen: false,
    uploadSheetOpen: false,
    uploadProgress: null,
    accountSheetOpen: false,
    selectedAccountId: 1,
    libraries: {},
    pinVisit: 1,
    dismissedSuggestedIds: [],

    // Multi-select
    selecting: false,
    selectedIds: [],
    multiMoreOpen: false,

    // Search
    searchOpen: false,
    searchQuery: "",
    searchFilters: { type: null, people: null, modified: null, customStart: "2026-12-01", customEnd: "2026-12-11" },
    searchFilterSheet: null,
    recentSearches: ["Q4 Budget", "Thermal", "Keynote"],

    // Action sheet & management flows
    actionFileId: null,
    actionFromSuggested: false,
    renameDialog: null,
    newFolderDialog: null,
    shareScreen: null, // null | { id, focusAccess, emailDraft, role, notify, message, menu: null | { kind: "newRole"|"collabRole"|"generalAccess"|"linkRole", idx? } }
    movePicker: null, // null | { mode: "move"|"shortcut", ids: [...], tab: "myDrive"|"sharedDrives", stack: [] }
    detailsFileId: null,
    exportSheet: null,
    deleteForeverId: null,

    // Active viewer / editor
    openFileId: null,
    docEditor: { editing: false, dirty: false, formatOpen: false, formatTab: "text", insertOpen: false, commentsOpen: false, commentDraft: "", findOpen: false, findQuery: "", replaceQuery: "", outlineOpen: false, wordCountOpen: false, moreOpen: false, printLayout: true },
    sheetEditor: { selR: 6, selC: 1, fxDraft: "", formatOpen: false, formatTab: "text", insertOpen: false, commentsOpen: false, commentDraft: "", allSheetsOpen: false, moreOpen: false, tabMenuIdx: null, renameTabDraft: "" },
    slideEditor: { notesOpen: false, layoutOpen: false, insertOpen: false, commentsOpen: false, commentDraft: "", slideActionsIdx: null, presentMode: false, presentHud: true, moreOpen: false },
    pdfViewer: { page: 1, searchOpen: false, searchQuery: "", matchIdx: 0 },
    videoViewer: { playing: false, pos: 14, cc: true, speedIdx: 1, fullscreen: false, moreOpen: false },
    audioViewer: { playing: false, pos: 128 },
    imageViewer: { zoom: 1, chrome: true },
    textViewer: { findOpen: false, findQuery: "" },

    // Activity feed (real Drive v3 events: access proposal, comment mention with quote, edit without quote)
    activities: [
      { id: "act-prop", kind: "accessProposal", proposalId: "prop-1", actor: "Jordan Patel", email: "jordan@alphacompute.ai", hue: 112, action: "requested Editor access", time: "2:30 PM", fileId: "doc-launch", status: "pending" },
      { id: "act-1", kind: "comment", actor: "Maya Chen", hue: 198, action: "mentioned you in a comment", time: "1:04 PM", quote: "@alex Shenzhen units hit 38.4°C peak — ready to sign off?", fileId: "doc-launch", replying: false, replyDraft: "", replied: false },
      { id: "act-2", kind: "share", actor: "Elena Vance", hue: 145, action: "shared with you", time: "Yesterday", fileId: "sh-sheet-1" },
      { id: "act-3", kind: "edit", actor: "Daniel Park", hue: 34, action: "edited", time: "Dec 9", fileId: "slide-keynote" },
    ],

    settings: { wifiOnly: true },
    storage: { usedGb: 6.4, totalGb: 15 },
    agentShareApproval: null,
    items,
  };
}

/* ============================================================================
   Helpers
   ============================================================================ */
function getAccounts(S) {
  if (S.inbox && Array.isArray(S.inbox.accounts) && S.inbox.accounts.length) {
    return S.inbox.accounts.map((a, idx) => ({
      id: a.id,
      name: a.id === 1 ? "Alex Rivera" : "Alex Rivera (Personal)",
      email: a.email,
      readOnly: !(a.grant && a.grant.send),
      hue: idx === 0 ? 264 : 165,
    }));
  }
  return [
    { id: 1, name: "Alex Rivera", email: "alex@alphacompute.ai", readOnly: false, hue: 264 },
    { id: 2, name: "Alex Rivera (Personal)", email: "alex.personal@gmail.com", readOnly: true, hue: 165 },
  ];
}

function activeAccount(S) {
  const accs = getAccounts(S);
  return accs.find((a) => a.id === S.drive.selectedAccountId) || accs[0];
}

function switchDriveAccount(S, id) {
  const next = getAccounts(S).find(a => a.id === id);
  const current = activeAccount(S);
  if (!next || current.id === id || S.scenario === "signed-out") return false;
  const key = account => JSON.stringify([S.account?.email || "", account.id, account.email]);
  const { libraries, items, activities, storage, recentSearches, settings, pinVisit } = S.drive;
  libraries[key(current)] = { items, activities, storage, recentSearches };
  const library = libraries[key(next)] ?? { items: [], activities: [], storage: { usedGb: 0, totalGb: 15 }, recentSearches: [] };
  S.drive = { ...createInitialDriveState(), ...library, settings, libraries, selectedAccountId: id, pinVisit: pinVisit + 1 };
  return true;
}

function getItem(S, id) {
  return S.drive.items.find((x) => x.id === id) || null;
}

function grantAccess(item, person) {
  item.collaborators = item.collaborators || [];
  const known = item.collaborators.find((c) => c.email.toLowerCase() === person.email.toLowerCase());
  if (!known) item.collaborators.push(person);
  else if (known.role !== "owner") known.role = person.role;
}

function currentParentId(D) {
  if (D.filesSub === "sharedDrives") {
    return D.folderStack.length ? D.folderStack[D.folderStack.length - 1] : "sharedDrives";
  }
  return D.folderStack.length ? D.folderStack[D.folderStack.length - 1] : "root";
}

function sortItems(list, sortBy, asc, foldersFirst = true) {
  const arr = [...list];
  const dir = asc ? 1 : -1;
  arr.sort((a, b) => {
    if (foldersFirst) {
      const af = a.kind === "folder" || a.kind === "sharedDrive" ? 0 : 1;
      const bf = b.kind === "folder" || b.kind === "sharedDrive" ? 0 : 1;
      if (af !== bf) return af - bf;
    }
    if (sortBy === "name") return a.name.localeCompare(b.name) * dir;
    if (sortBy === "modified") return ((a.modifiedTs || 0) - (b.modifiedTs || 0)) * dir;
    if (sortBy === "modifiedByMe") return ((a.modifiedByMeTs || 0) - (b.modifiedByMeTs || 0)) * dir;
    if (sortBy === "openedByMe") return ((a.openedByMeTs || 0) - (b.openedByMeTs || 0)) * dir;
    if (sortBy === "storage") return ((a.bytes || 0) - (b.bytes || 0)) * dir;
    return 0;
  });
  return arr;
}

function getVisibleItems(S) {
  const D = S.drive;
  if (S.scenario === "empty") return [];
  const live = D.items.filter((i) => !i.trashed);
  if (D.drawerSection === "recent") return sortItems(live.filter((i) => i.kind !== "folder" && i.kind !== "sharedDrive"), "openedByMe", false, false);
  if (D.drawerSection === "offline") return live.filter((i) => i.offline);
  if (D.drawerSection === "trash") return D.items.filter((i) => i.trashed);
  if (D.drawerSection === "storage") return sortItems(live.filter((i) => i.bytes > 0), "storage", false, false);
  if (D.tab === "home" && D.homeSub === "suggested") {
    return sortItems(live.filter((i) => i.kind !== "folder" && i.kind !== "sharedDrive" && !D.dismissedSuggestedIds.includes(i.id)), "openedByMe", false, false).slice(0, 8);
  }
  if (D.tab === "starred") return sortItems(live.filter((i) => i.starred), D.sortBy, D.sortAsc);
  if (D.tab === "shared") return sortItems(live.filter((i) => i.sharedWithMe), D.sortBy, D.sortAsc);
  if (D.tab === "files") {
    const pid = currentParentId(D);
    return sortItems(live.filter((i) => i.parentId === pid), D.sortBy, D.sortAsc);
  }
  return [];
}

function withoutAddresses(text) {
  return text
    .replace(/[^\s,;]+@[^\s,;]+/g, " ")
    .replace(/^\W*(?:(?:hey|ok|okay)\W+alpha\b|alpha(?=\s*[,:!.]|\s+(?:please|can|could|share|summarize|open|find|show|search)\b))|,\s*alpha(?=\W*$)/g, " ");
}

function askedItem(items, asked) {
  let best = null;
  let bestScore = 0;
  for (const item of items) {
    const words = item.name.toLowerCase().split(/[\s._-]+/).filter((w) => w.length > 2 || /^q\d$/.test(w));
    const hits = words.filter((w) => asked.includes(w)).length;
    const score = hits + hits / words.length;
    if (score > bestScore) { best = item; bestScore = score; }
  }
  return best;
}

function requestedItem(items, open, lead, phrases) {
  const opened = /\b(?:open|find|show|search|read|look at)\b(.*)$/s.exec(lead);
  const antecedent = (opened && askedItem(items, opened[1])) || open;
  for (const phrase of phrases) {
    const [before, pronoun] = phrase.split(/\b(this|it)\b/);
    const named = askedItem(items, before);
    if (named || (pronoun && antecedent)) return named || antecedent;
  }
  return antecedent;
}

function openFileInDrive(S, id, ctx) {
  const D = S.drive;
  const item = getItem(S, id);
  if (!item) return;
  if (item.shortcutTargetId && !getItem(S, item.shortcutTargetId)) {
    if (ctx && ctx.showToast) ctx.showToast("This shortcut's original was deleted");
    return;
  }
  if (S.scenario === "offline" && !item.offline && item.kind !== "folder" && item.kind !== "sharedDrive") {
    if (ctx && ctx.showToast) ctx.showToast("Unavailable offline");
    return;
  }
  if (item.kind === "folder" || item.kind === "sharedDrive") {
    D.drawerSection = null;
    D.searchOpen = false;
    D.tab = "files";
    const path = [];
    for (let folder = getItem(S, item.shortcutTargetId) || item; folder; folder = getItem(S, folder.parentId)) path.unshift(folder);
    D.filesSub = path[0].kind === "sharedDrive" ? "sharedDrives" : "myDrive";
    D.folderStack = path.map((folder) => folder.id);
    return;
  }
  item.openedByMeTs = Date.now();
  D.openFileId = item.id;
  D.actionFileId = null;
  if (S.scenario === "offline" && item.offlinePages) {
    D.pdfViewer = { page: 1, searchOpen: false, searchQuery: "", matchIdx: 0 };
    return;
  }
  if (item.kind === "gdoc") {
    D.docEditor = { ...D.docEditor, editing: false, dirty: false, formatOpen: false, insertOpen: false, commentsOpen: false, findOpen: false, outlineOpen: false, wordCountOpen: false, moreOpen: false };
  } else if (item.kind === "gsheet") {
    const sh = item.workbook.sheets[item.workbook.activeTab || 0];
    const r = Math.min(6, Math.max(0, sh.cells.length - 1));
    const c = 1;
    D.sheetEditor = { selR: r, selC: c, fxDraft: (sh.cells[r] && sh.cells[r][c]) || "", formatOpen: false, formatTab: "text", insertOpen: false, commentsOpen: false, commentDraft: "", allSheetsOpen: false, moreOpen: false, tabMenuIdx: null, renameTabDraft: "" };
  } else if (item.kind === "gslide") {
    D.slideEditor = { notesOpen: false, layoutOpen: false, insertOpen: false, commentsOpen: false, commentDraft: "", slideActionsIdx: null, presentMode: false, presentHud: true, moreOpen: false };
  } else if (item.kind === "gpdf") {
    D.pdfViewer = { page: 1, searchOpen: false, searchQuery: "", matchIdx: 0 };
  } else if (item.kind === "gvideo") {
    D.videoViewer = { playing: false, pos: 14, cc: Boolean(findSidecarCaptions(S, item)), speedIdx: 1, fullscreen: false, moreOpen: false };
  } else if (item.kind === "gaudio") {
    D.audioViewer = { playing: false, pos: 128 };
  } else if (item.kind === "gimage") {
    D.imageViewer = { zoom: 1, chrome: true };
  } else if (item.kind === "gtext") {
    D.textViewer = { findOpen: false, findQuery: "" };
  }
}

function createWorkspaceFile(S, kind, titleOverride) {
  const D = S.drive;
  const parent = D.tab === "files" ? currentParentId(D) : "root";
  const now = Date.now();
  const base = {
    id: nextId(kind), kind,
    parentId: parent === "sharedDrives" ? "root" : parent,
    starred: false, shared: false, offline: true, trashed: false,
    bytes: 4096, modifiedTs: now, modifiedByMeTs: now, openedByMeTs: now,
    modifiedLabel: "Just now", openedLabel: "Just now", reason: "You edited · Just now",
    owner: "Alex Rivera", ownerEmail: activeAccount(S).email, createdLabel: "Dec 11, 2026", description: "",
    generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
    collaborators: [{ name: "Alex Rivera", email: activeAccount(S).email, role: "owner", hue: 264 }],
    activity: [{ actor: "Alex Rivera", text: "created this file", time: "Just now" }],
  };
  if (kind === "gdoc") {
    base.name = titleOverride || "Untitled document";
    base.doc = {
      body: `${base.name}\n\n`, undoStack: [], redoStack: [],
      format: { bold: false, italic: false, underline: false, strike: false, align: "left", style: "Normal", fontSize: 15, color: "", highlight: "", list: "none", lineSpacing: 1.65 },
      comments: [],
    };
  } else if (kind === "gsheet") {
    base.name = titleOverride || "Untitled spreadsheet";
    base.workbook = {
      activeTab: 0, freezeHeader: false, undoStack: [], redoStack: [], comments: [],
      sheets: [{
        name: "Sheet1",
        cells: Array.from({ length: 10 }, (_, r) => r === 0 ? ["Item", "Q1", "Q2", "Total"] : r === 1 ? ["Sample", "100", "150", "=SUM(B2:C2)"] : ["", "", "", ""]),
        cellFormats: {},
      }],
    };
  } else if (kind === "gslide") {
    base.name = titleOverride || "Untitled presentation";
    base.deck = {
      activeSlide: 0, comments: [],
      layouts: [
        { id: "lay-t", displayName: "Title slide", bg: "paper" },
        { id: "lay-tb", displayName: "Title and body", bg: "paper" },
        { id: "lay-sec", displayName: "Section header", bg: "midnight" },
        { id: "lay-blank", displayName: "Blank", bg: "paper" },
      ],
      slides: [{ id: nextId("sl"), layout: "Title slide", bg: "paper", title: base.name, body: "Tap to add subtitle", notes: "" }],
    };
  }
  D.items.unshift(base);
  D.createMenuOpen = false;
  openFileInDrive(S, base.id);
  if (kind === "gdoc") D.docEditor.editing = true;
  return base;
}

function scrollPdfPageIntoView(pageNum) {
  if (typeof requestAnimationFrame === "function" && typeof document !== "undefined") {
    requestAnimationFrame(() => {
      const el = document.querySelector(`[data-proto-id="drive-pdf-page-${pageNum}"]`);
      if (el && typeof el.scrollIntoView === "function") {
        el.scrollIntoView({ behavior: "smooth", block: "start" });
      }
    });
  }
}

/* ============================================================================
   List / Grid File Item Renderers
   ============================================================================ */
function renderFileRow(S, item, opts = {}) {
  const D = S.drive;
  const pfx = opts.idPrefix || "";
  const isSel = D.selectedIds.includes(item.id);
  const offlineDim = S.scenario === "offline" && !item.offline && item.kind !== "folder" && item.kind !== "sharedDrive";
  const sub = item.kind === "sharedDrive"
    ? ""
    : (opts.subline !== undefined ? opts.subline : (item.kind === "folder"
        ? `Modified ${item.modifiedLabel}`
        : `${item.modifiedLabel}${item.bytes ? ` · ${fmtBytes(item.bytes)}` : ""}`));
  const showThumb = !D.selecting && (item.kind === "gimage" || item.kind === "gvideo");

  return `<div class="drv-row${isSel ? " selected" : ""}${offlineDim ? " offline-dim" : ""}" data-proto-id="drive-${pfx}row-${esc(item.id)}">
    <button type="button" class="drv-row-hit"
      data-act="${D.selecting ? "drive-toggle-select" : "drive-open-item"}"
      data-hold-act="drive-start-select"
      data-id="${esc(item.id)}"
      data-proto-id="drive-${pfx}item-${esc(item.id)}">
      ${D.selecting
        ? `<span class="drv-row-ico">${isSel ? `<span class="drv-sel-circle">${icon("check", "ico-xs")}</span>` : icon(fileIconName(item))}</span>`
        : showThumb
          ? `<span class="drv-row-thumb">${renderFileThumbnail(item)}</span>`
          : `<span class="drv-row-ico">${icon(fileIconName(item))}</span>`}
      <span class="drv-row-body">
        <span class="drv-row-title">${esc(item.name)}</span>
        ${sub || item.starred || item.shared || item.offline ? `<span class="drv-row-meta">
          ${item.starred ? `<span class="drv-meta-ico star" aria-label="Starred">${icon("starFilled", "ico-xs")}</span>` : ""}
          ${item.shared && item.kind !== "sharedDrive" ? `<span class="drv-meta-ico" aria-label="Shared">${icon("users", "ico-xs")}</span>` : ""}
          ${item.offline ? `<span class="drv-meta-ico" aria-label="Available offline">${icon("offlinePin", "ico-xs")}</span>` : ""}
          ${sub ? `<span class="drv-row-meta-text">${esc(sub)}</span>` : ""}
        </span>` : ""}
      </span>
    </button>
    ${!D.selecting && !(P.nativeSuite && item.kind === "sharedDrive") ? `<button type="button" class="drv-icon-btn muted" data-act="drive-open-actions" data-id="${esc(item.id)}"${opts.fromSuggested ? ' data-suggested="1"' : ""} aria-label="${P.nativeSuite ? "Details" : "More actions"} for ${esc(item.name)}" data-proto-id="drive-${pfx}more-${esc(item.id)}">${icon(P.nativeSuite ? "info" : "moreVertical", "ico-sm")}</button>` : ""}
  </div>`;
}

function renderFilesCollection(S, items, opts = {}) {
  const D = S.drive;
  const pfx = opts.idPrefix || "";
  if (D.viewMode === "list" || opts.forceList) {
    return `<div class="drv-list" data-proto-id="drive-${pfx}file-list">
      ${items.map((it) => renderFileRow(S, it, { subline: opts.reasonSub ? it.reason : undefined, idPrefix: pfx, fromSuggested: opts.fromSuggested })).join("")}
    </div>`;
  }
  const folders = items.filter((i) => i.kind === "folder" || i.kind === "sharedDrive");
  const files = items.filter((i) => i.kind !== "folder" && i.kind !== "sharedDrive");
  return `<div data-proto-id="drive-${pfx}file-grid">
    ${folders.length ? `<div class="drv-folder-grid">
      ${folders.map((f) => {
        const isSel = D.selectedIds.includes(f.id);
        return `<div class="drv-folder-pill${isSel ? " selected" : ""}" data-proto-id="drive-${pfx}grid-folder-${esc(f.id)}">
          <button type="button" class="drv-folder-pill-hit" data-act="${D.selecting ? "drive-toggle-select" : "drive-open-item"}" data-hold-act="drive-start-select" data-id="${esc(f.id)}">
            ${isSel ? `<span class="drv-sel-circle">${icon("check", "ico-xs")}</span>` : icon(fileIconName(f))}
            <span class="drv-folder-pill-name">${esc(f.name)}</span>
          </button>
          ${!D.selecting && !(P.nativeSuite && f.kind === "sharedDrive") ? `<button type="button" class="drv-icon-btn muted" style="width:2.25rem;height:2.25rem;min-width:2.25rem" data-act="drive-open-actions" data-id="${esc(f.id)}" aria-label="${P.nativeSuite ? "Details" : "More actions"} for ${esc(f.name)}">${icon(P.nativeSuite ? "info" : "moreVertical", "ico-xs")}</button>` : ""}
        </div>`;
      }).join("")}
    </div>` : ""}
    ${files.length ? `<div class="drv-file-grid">
      ${files.map((it) => {
        const isSel = D.selectedIds.includes(it.id);
        const offlineDim = S.scenario === "offline" && !it.offline;
        return `<div class="drv-grid-card${isSel ? " selected" : ""}${offlineDim ? " offline-dim" : ""}" data-proto-id="drive-${pfx}grid-card-${esc(it.id)}">
          <div class="drv-grid-head">
            <button type="button" class="drv-grid-head-hit" data-act="${D.selecting ? "drive-toggle-select" : "drive-open-item"}" data-hold-act="drive-start-select" data-id="${esc(it.id)}">
              ${isSel ? `<span class="drv-sel-circle">${icon("check", "ico-xs")}</span>` : icon(fileIconName(it))}
              <span class="drv-grid-title">${esc(it.name)}</span>
            </button>
            ${!D.selecting && !(P.nativeSuite && it.kind === "sharedDrive") ? `<button type="button" class="drv-icon-btn muted" style="width:2rem;height:2rem;min-width:2rem" data-act="drive-open-actions" data-id="${esc(it.id)}"${opts.fromSuggested ? ' data-suggested="1"' : ""} aria-label="${P.nativeSuite ? "Details" : "More actions"} for ${esc(it.name)}">${icon(P.nativeSuite ? "info" : "moreVertical", "ico-xs")}</button>` : ""}
          </div>
          <button type="button" class="drv-grid-preview" data-act="${D.selecting ? "drive-toggle-select" : "drive-open-item"}" data-hold-act="drive-start-select" data-id="${esc(it.id)}" aria-label="Open ${esc(it.name)}">
            <span class="drv-grid-preview-inner">${renderFileThumbnail(it)}</span>
          </button>
        </div>`;
      }).join("")}
    </div>` : ""}
  </div>`;
}

/* ============================================================================
   Editors & Viewers (Full-Screen, 100% API-Feasible & Official Chrome)
   ============================================================================ */
function renderDocsEditor(S, item) {
  const D = S.drive;
  const E = D.docEditor;
  const writable = !activeAccount(S).readOnly;
  const doc = item.doc;
  const fmt = doc.format;
  const stMeta = DOC_STYLES.find((s) => s[0] === fmt.style) || DOC_STYLES[0];
  const effSize = fmt.style !== "Normal" ? stMeta[1] : fmt.fontSize;
  const effWeight = fmt.bold ? 700 : stMeta[2];
  const styleParts = [
    `font-weight:${effWeight}`,
    fmt.italic ? "font-style:italic" : "",
    fmt.underline && fmt.strike ? "text-decoration:underline line-through" : fmt.underline ? "text-decoration:underline" : fmt.strike ? "text-decoration:line-through" : "",
    `text-align:${fmt.align}`,
    `font-size:${effSize}px`,
    `line-height:${fmt.lineSpacing}`,
    fmt.color ? `color:${fmt.color}` : "",
    fmt.highlight ? `background:${fmt.highlight}` : "",
  ].filter(Boolean).join(";");

  const openCommentsCount = (doc.comments || []).filter((c) => !c.resolved).length;
  const q = E.findOpen ? E.findQuery.trim() : "";
  const matchCount = q ? (doc.body.toLowerCase().split(q.toLowerCase()).length - 1) : 0;
  const highlightedBody = highlightMatches(doc.body, q);

  const trimmed = (doc.body || "").trim();
  const wordCount = trimmed ? trimmed.split(/\s+/).length : 0;
  const charCount = (doc.body || "").length;
  const charNoSpace = (doc.body || "").replace(/\s/g, "").length;
  const textareaRows = Math.max(20, (doc.body || "").split("\n").length + 6);
  const headings = (doc.body || "").split("\n").map((l) => l.trim()).filter((l, i) => i === 0 || /^\d+\.\s+/.test(l) || /^#{1,3}\s+/.test(l));

  return `<div class="drv-fs" data-proto-id="drive-doc-editor">
    <header class="drv-editor-bar" data-proto-id="drive-doc-topbar">
      ${E.editing
        ? `<button type="button" class="drv-icon-btn" style="color:var(--drv-doc)" data-act="drive-doc-done" aria-label="Done editing" data-proto-id="drive-doc-done">${icon("check")}</button>
           <button type="button" class="drv-icon-btn" data-act="drive-doc-undo" aria-label="Undo"${doc.undoStack.length === 0 ? " disabled" : ""} data-proto-id="drive-doc-undo">${icon("undo", "ico-sm")}</button>
           <button type="button" class="drv-icon-btn" data-act="drive-doc-redo" aria-label="Redo"${doc.redoStack.length === 0 ? " disabled" : ""} data-proto-id="drive-doc-redo">${icon("redo", "ico-sm")}</button>
           <span style="flex:1"></span>
           <button type="button" class="drv-icon-btn${E.formatOpen ? " active" : ""}" data-act="drive-doc-toggle-format" aria-label="Format" data-proto-id="drive-doc-format-btn">${icon("textFormat", "ico-sm")}</button>
           <button type="button" class="drv-icon-btn${E.insertOpen ? " active" : ""}" data-act="drive-doc-toggle-insert" aria-label="Insert" data-proto-id="drive-doc-insert-btn">${icon("plus", "ico-sm")}</button>
           <button type="button" class="drv-icon-btn" data-act="drive-doc-toggle-comments" aria-label="Comments (${openCommentsCount})" data-proto-id="drive-doc-comments-btn">${icon("comment", "ico-sm")}</button>
           <button type="button" class="drv-icon-btn" data-act="drive-doc-toggle-more" aria-label="More options" data-proto-id="drive-doc-more-btn">${icon("moreVertical", "ico-sm")}</button>`
        : `<button type="button" class="drv-icon-btn" data-act="drive-close-viewer" aria-label="Back" data-proto-id="drive-doc-back">${icon("arrowLeft")}</button>
           <button type="button" class="drv-editor-title-btn" data-act="drive-open-rename" data-id="${esc(item.id)}" data-proto-id="drive-doc-title">${esc(item.name)}</button>
           <button type="button" class="drv-icon-btn" data-act="drive-doc-toggle-comments" aria-label="Comments (${openCommentsCount})" data-proto-id="drive-doc-view-comments">${icon("comment", "ico-sm")}</button>
           <button type="button" class="drv-icon-btn" data-act="drive-open-share" data-id="${esc(item.id)}" aria-label="Share" data-proto-id="drive-doc-share">${icon("userPlus", "ico-sm")}</button>
           <button type="button" class="drv-icon-btn" data-act="drive-doc-toggle-more" aria-label="More options" data-proto-id="drive-doc-more-btn">${icon("moreVertical", "ico-sm")}</button>`}
    </header>

    ${E.findOpen ? `<div class="drv-find-bar" data-proto-id="drive-doc-find-bar">
      <div class="drv-find-row">
        <input class="drv-find-input" placeholder="Find" value="${esc(E.findQuery)}" data-input="drive-doc-find" data-proto-id="drive-doc-find-input" aria-label="Find in document" />
        ${q ? `<span style="font-size:0.75rem;color:var(--drv-muted);white-space:nowrap" data-proto-id="drive-doc-find-count">${matchCount} found</span>` : ""}
        <button type="button" class="drv-icon-btn" style="width:2rem;height:2rem;min-width:2rem" data-act="drive-doc-find-close" aria-label="Close find and replace">${icon("x", "ico-xs")}</button>
      </div>
      <div class="drv-find-row">
        <input class="drv-find-input" placeholder="Replace with" value="${esc(E.replaceQuery)}" data-input="drive-doc-replace" data-proto-id="drive-doc-replace-input" aria-label="Replace with" />
        <button type="button" class="drv-text-btn" style="min-height:2rem;padding:0 0.5rem" data-act="drive-doc-replace-one"${!q || matchCount === 0 ? " disabled" : ""} data-proto-id="drive-doc-replace-one">Replace</button>
        <button type="button" class="drv-text-btn" style="min-height:2rem;padding:0 0.5rem" data-act="drive-doc-replace-all"${!q || matchCount === 0 ? " disabled" : ""} data-proto-id="drive-doc-replace-all">All</button>
      </div>
    </div>` : ""}

    <div class="drv-doc-canvas-wrap" data-keep-scroll="1" data-proto-id="drive-doc-canvas">
      <div class="drv-doc-page" style="${E.printLayout ? "" : "border:0;box-shadow:none;border-radius:0"}">
        ${E.editing
          ? `<textarea class="drv-doc-textarea" autofocus rows="${textareaRows}" style="${styleParts}" data-input="drive-doc-body" data-proto-id="drive-doc-textarea" aria-label="Document body">${esc(doc.body)}</textarea>`
          : `<div class="drv-doc-body" style="${styleParts}" data-proto-id="drive-doc-readonly">${highlightedBody}</div>`}
      </div>
    </div>

    ${!E.editing && writable
      ? `<button type="button" class="drv-doc-edit-fab" data-act="drive-doc-edit" aria-label="Edit document" data-proto-id="drive-doc-edit-fab">${icon("pencil")}</button>`
      : !E.editing
        ? `<button type="button" class="drv-doc-edit-fab" style="width:auto;padding:0 1rem;gap:0.5rem;font-size:0.875rem;font-weight:600" data-act="drive-doc-request-write" aria-label="Allow editing" data-proto-id="drive-doc-allow-edit-fab">${icon("pencil", "ico-sm")}<span>Allow editing</span></button>`
        : ""}

    ${E.editing ? `<div class="drv-quick-strip" role="toolbar" aria-label="Formatting" data-proto-id="drive-doc-quick-strip">
      <button type="button" class="drv-fmt-btn${fmt.bold ? " active" : ""}" data-act="drive-doc-fmt" data-k="bold" aria-label="Bold" data-proto-id="drive-doc-bold">${icon("bold", "ico-sm")}</button>
      <button type="button" class="drv-fmt-btn${fmt.italic ? " active" : ""}" data-act="drive-doc-fmt" data-k="italic" aria-label="Italic" data-proto-id="drive-doc-italic">${icon("italic", "ico-sm")}</button>
      <button type="button" class="drv-fmt-btn${fmt.underline ? " active" : ""}" data-act="drive-doc-fmt" data-k="underline" aria-label="Underline" data-proto-id="drive-doc-underline">${icon("underline", "ico-sm")}</button>
      <button type="button" class="drv-fmt-btn" data-act="drive-doc-toggle-format" aria-label="Text color" data-proto-id="drive-doc-color">${icon("textFormat", "ico-sm")}</button>
      <button type="button" class="drv-fmt-btn${fmt.highlight ? " active" : ""}" data-act="drive-doc-fmt" data-k="highlight" aria-label="Highlight" data-proto-id="drive-doc-highlight">${icon("highlight", "ico-sm")}</button>
      <button type="button" class="drv-fmt-btn" data-act="drive-doc-cycle-align" aria-label="Text alignment" data-proto-id="drive-doc-align">${icon(fmt.align === "center" ? "alignCenter" : fmt.align === "right" ? "alignRight" : "alignLeft", "ico-sm")}</button>
      <button type="button" class="drv-fmt-btn" data-act="drive-doc-insert-item" data-kind="bullet" aria-label="Bulleted list" data-proto-id="drive-doc-bullets">${icon("listBullets", "ico-sm")}</button>
      <button type="button" class="drv-fmt-btn" data-act="drive-doc-insert-item" data-kind="number" aria-label="Numbered list" data-proto-id="drive-doc-numbers">${icon("listNumbers", "ico-sm")}</button>
      <button type="button" class="drv-fmt-btn" data-act="drive-doc-insert-item" data-kind="indent" aria-label="Increase indent" data-proto-id="drive-doc-indent">${icon("indentInc", "ico-sm")}</button>
    </div>` : ""}

    ${E.formatOpen ? `<div class="drv-sheet-scrim" data-act="drive-doc-toggle-format" data-proto-id="drive-doc-format-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Format" data-stop="1" data-proto-id="drive-doc-format-sheet">
        <div class="drv-sheet-handle"></div>
        <div class="drv-subtabs">
          <button type="button" class="drv-subtab${E.formatTab === "text" ? " active" : ""}" data-act="drive-doc-fmt-tab" data-tab="text">Text</button>
          <button type="button" class="drv-subtab${E.formatTab === "para" ? " active" : ""}" data-act="drive-doc-fmt-tab" data-tab="para">Paragraph</button>
        </div>
        ${E.formatTab === "text" ? `<div class="drv-form-pad">
          <div style="display:flex;gap:0.5rem">
            <button type="button" class="drv-fmt-btn${fmt.bold ? " active" : ""}" data-act="drive-doc-fmt" data-k="bold" aria-label="Bold">${icon("bold", "ico-sm")}</button>
            <button type="button" class="drv-fmt-btn${fmt.italic ? " active" : ""}" data-act="drive-doc-fmt" data-k="italic" aria-label="Italic">${icon("italic", "ico-sm")}</button>
            <button type="button" class="drv-fmt-btn${fmt.underline ? " active" : ""}" data-act="drive-doc-fmt" data-k="underline" aria-label="Underline">${icon("underline", "ico-sm")}</button>
            <button type="button" class="drv-fmt-btn${fmt.strike ? " active" : ""}" data-act="drive-doc-fmt" data-k="strike" aria-label="Strikethrough">${icon("strikethrough", "ico-sm")}</button>
          </div>
          <div>
            <div style="font-size:0.75rem;color:var(--drv-muted);margin-bottom:0.375rem">Style</div>
            <div style="display:flex;gap:0.375rem;flex-wrap:wrap">
              ${DOC_STYLES.map(([st]) => `<button type="button" class="drv-fchip${fmt.style === st ? " active" : ""}" data-act="drive-doc-style" data-style="${st}" data-proto-id="drive-doc-style-${st.toLowerCase()}">${st}</button>`).join("")}
            </div>
          </div>
          <div style="display:flex;align-items:center;justify-content:space-between">
            <span style="font-size:0.875rem">Size</span>
            <div style="display:flex;align-items:center;gap:0.5rem">
              <button type="button" class="drv-icon-btn" data-act="drive-doc-size" data-delta="-1" aria-label="Decrease font size">${icon("minus", "ico-xs")}</button>
              <strong class="tabular">${fmt.fontSize}</strong>
              <button type="button" class="drv-icon-btn" data-act="drive-doc-size" data-delta="1" aria-label="Increase font size">${icon("plus", "ico-xs")}</button>
            </div>
          </div>
          <div>
            <div style="font-size:0.75rem;color:var(--drv-muted);margin-bottom:0.375rem">Text color</div>
            <div class="drv-swatches">
              ${["", "#0B57D0", "#0F9D58", "#EA4335", "#E37400", "#9334E6"].map((c) => `<button type="button" class="drv-swatch${fmt.color === c ? " active" : ""}" style="background:${c || "var(--drv-fg)"}" data-act="drive-doc-color" data-color="${c}" aria-label="Text color ${c || "default"}"></button>`).join("")}
            </div>
          </div>
          <div>
            <div style="font-size:0.75rem;color:var(--drv-muted);margin-bottom:0.375rem">Highlight color</div>
            <div class="drv-swatches">
              ${["", "#FEF7E0", "#E6F4EA", "#E8F0FE", "#FCE8E6"].map((c) => `<button type="button" class="drv-swatch${fmt.highlight === c ? " active" : ""}" style="background:${c || "var(--drv-bg)"}" data-act="drive-doc-highlight-color" data-color="${c}" aria-label="Highlight ${c || "none"}"></button>`).join("")}
            </div>
          </div>
        </div>` : `<div class="drv-form-pad">
          <div style="display:flex;gap:0.5rem">
            ${[["left", "alignLeft", "Align left"], ["center", "alignCenter", "Align center"], ["right", "alignRight", "Align right"]].map(([al, ic, lbl]) => `<button type="button" class="drv-fmt-btn${fmt.align === al ? " active" : ""}" data-act="drive-doc-align" data-align="${al}" aria-label="${lbl}">${icon(ic, "ico-sm")}</button>`).join("")}
          </div>
          <div style="display:flex;align-items:center;justify-content:space-between">
            <span style="font-size:0.875rem">Line spacing</span>
            <div style="display:flex;gap:0.375rem">
              ${[1.15, 1.5, 1.65, 2].map((sp) => `<button type="button" class="drv-fchip${fmt.lineSpacing === sp ? " active" : ""}" data-act="drive-doc-spacing" data-val="${sp}">${sp}</button>`).join("")}
            </div>
          </div>
        </div>`}
      </div>
    </div>` : ""}

    ${E.insertOpen ? `<div class="drv-sheet-scrim" data-act="drive-doc-toggle-insert" data-proto-id="drive-doc-insert-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Insert" data-stop="1" data-proto-id="drive-doc-insert-sheet">
        <div class="drv-sheet-handle"></div>
        <h2 class="drv-sheet-title">Insert</h2>
        <button type="button" class="drv-sheet-row" data-act="drive-doc-insert-item" data-kind="link">${icon("link", "ico-sm")}<span>Link</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-doc-insert-item" data-kind="comment">${icon("comment", "ico-sm")}<span>Comment</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-doc-insert-item" data-kind="image">${icon("photos", "ico-sm")}<span>Image</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-doc-insert-item" data-kind="table">${icon("table", "ico-sm")}<span>Table (3×3)</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-doc-insert-item" data-kind="pagebreak">${icon("layers", "ico-sm")}<span>Page break</span></button>
      </div>
    </div>` : ""}

    ${E.commentsOpen ? `<div class="drv-sheet-scrim" data-act="drive-doc-toggle-comments" data-proto-id="drive-doc-comments-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Comments" data-stop="1" data-proto-id="drive-doc-comments-sheet">
        <div class="drv-sheet-handle"></div>
        <h2 class="drv-sheet-title">Comments</h2>
        <div class="drv-form-pad">
          ${(doc.comments || []).length === 0
            ? `<div style="text-align:center;color:var(--drv-muted);padding:1rem;font-size:0.875rem">No comments yet</div>`
            : doc.comments.map((cm) => `<div class="drv-activity-card" data-proto-id="drive-comment-${esc(cm.id)}">
                <div style="display:flex;justify-content:space-between;align-items:center">
                  <strong style="font-size:0.84375rem">${esc(cm.author)} · <span style="font-weight:400;color:var(--drv-muted)">${esc(cm.time)}</span></strong>
                  <button type="button" class="drv-text-btn" data-act="drive-doc-resolve-comment" data-cid="${esc(cm.id)}">${cm.resolved ? "Reopen" : "Resolve"}</button>
                </div>
                ${cm.quote ? `<div style="font-size:0.75rem;color:var(--drv-muted);border-left:2px solid var(--drv-doc);padding-left:0.5rem">${esc(cm.quote)}</div>` : ""}
                <div style="font-size:0.875rem">${esc(cm.text)}</div>
                ${(cm.replies || []).map((rp) => `<div style="font-size:0.8125rem;padding-left:0.625rem;color:var(--drv-muted)"><strong>${esc(rp.author)}:</strong> ${esc(rp.text)}</div>`).join("")}
              </div>`).join("")}
          <div style="display:flex;gap:0.5rem">
            <input class="drv-input" style="min-height:2.5rem" placeholder="Add a comment" value="${esc(E.commentDraft)}" data-input="drive-doc-comment-draft" data-enter="drive-doc-add-comment" data-proto-id="drive-doc-comment-input" aria-label="Add a comment" />
            <button type="button" class="drv-filled-btn" data-act="drive-doc-add-comment" data-proto-id="drive-doc-comment-send">Post</button>
          </div>
        </div>
      </div>
    </div>` : ""}

    ${E.outlineOpen ? `<div class="drv-sheet-scrim" data-act="drive-doc-close-outline" data-proto-id="drive-doc-outline-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Document outline" data-stop="1" data-proto-id="drive-doc-outline-sheet">
        <div class="drv-sheet-handle"></div>
        <h2 class="drv-sheet-title">Document outline</h2>
        ${headings.length === 0
          ? `<div style="padding:1.25rem;text-align:center;color:var(--drv-muted);font-size:0.875rem">No headings found</div>`
          : headings.map((h, i) => `<button type="button" class="drv-sheet-row" data-act="drive-doc-jump-heading" data-heading="${esc(h)}" data-proto-id="drive-doc-outline-${i}">${icon("list", "ico-sm")}<span class="truncate">${esc(h)}</span></button>`).join("")}
      </div>
    </div>` : ""}

    ${E.wordCountOpen ? `<div class="drv-dialog-scrim" data-act="drive-doc-close-wordcount" data-proto-id="drive-doc-wordcount-scrim">
      <div class="drv-dialog" role="dialog" aria-modal="true" aria-label="Word count" data-stop="1" data-proto-id="drive-doc-wordcount-dialog">
        <h2>Word count</h2>
        <div class="drv-detail-kv"><span class="drv-detail-k">Words</span><span class="drv-detail-v tabular">${wordCount}</span></div>
        <div class="drv-detail-kv"><span class="drv-detail-k">Characters</span><span class="drv-detail-v tabular">${charCount}</span></div>
        <div class="drv-detail-kv"><span class="drv-detail-k">Characters excluding spaces</span><span class="drv-detail-v tabular">${charNoSpace}</span></div>
        <div class="drv-dialog-actions">
          <button type="button" class="drv-text-btn" data-act="drive-doc-close-wordcount">Close</button>
        </div>
      </div>
    </div>` : ""}

    ${E.moreOpen ? `<div class="drv-sheet-scrim" data-act="drive-doc-toggle-more" data-proto-id="drive-doc-more-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Document options" data-stop="1" data-proto-id="drive-doc-more-sheet">
        <div class="drv-sheet-handle"></div>
        <button type="button" class="drv-sheet-row" data-act="drive-doc-toggle-print">${icon("layout", "ico-sm")}<span style="flex:1">Print layout</span><span>${E.printLayout ? "On" : "Off"}</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-doc-open-outline" data-proto-id="drive-doc-opt-outline">${icon("list", "ico-sm")}<span>Document outline</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-doc-open-find" data-proto-id="drive-doc-opt-find">${icon("search", "ico-sm")}<span>Find and replace</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-doc-open-wordcount" data-proto-id="drive-doc-opt-wordcount">${icon("fileText", "ico-sm")}<span style="flex:1">Word count</span><span style="color:var(--drv-muted)">${wordCount}</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-open-export" data-id="${esc(item.id)}">${icon("download", "ico-sm")}<span>Share &amp; export</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-open-details" data-id="${esc(item.id)}">${icon("info", "ico-sm")}<span>Details</span></button>
      </div>
    </div>` : ""}
  </div>`;
}

function renderSheetsEditor(S, item) {
  const D = S.drive;
  const E = D.sheetEditor;
  const wb = item.workbook;
  const sheet = wb.sheets[wb.activeTab] || wb.sheets[0];
  const cols = Math.max(5, ...(sheet.cells.map((r) => r.length)));
  const rows = Math.max(10, sheet.cells.length);
  const selRef = `${colLetter(E.selC)}${E.selR + 1}`;
  const selFmt = (sheet.cellFormats && sheet.cellFormats[`${E.selR},${E.selC}`]) || {};
  const canUndo = (wb.undoStack || []).length > 0;
  const canRedo = (wb.redoStack || []).length > 0;

  return `<div class="drv-fs" data-proto-id="drive-sheets-editor">
    <header class="drv-editor-bar" data-proto-id="drive-sheets-topbar">
      <button type="button" class="drv-icon-btn" data-act="drive-close-viewer" aria-label="Back" data-proto-id="drive-sheets-back">${icon("arrowLeft")}</button>
      <button type="button" class="drv-editor-title-btn" data-act="drive-open-rename" data-id="${esc(item.id)}" data-proto-id="drive-sheets-title">${esc(item.name)}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-sheet-undo" aria-label="Undo"${!canUndo ? " disabled" : ""} data-proto-id="drive-sheets-undo">${icon("undo", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-sheet-redo" aria-label="Redo"${!canRedo ? " disabled" : ""} data-proto-id="drive-sheets-redo">${icon("redo", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn${E.formatOpen ? " active" : ""}" data-act="drive-sheet-toggle-format" aria-label="Format" data-proto-id="drive-sheets-format">${icon("textFormat", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn${E.insertOpen ? " active" : ""}" data-act="drive-sheet-toggle-insert" aria-label="Insert" data-proto-id="drive-sheets-insert">${icon("plus", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-sheet-toggle-comments" aria-label="Comments" data-proto-id="drive-sheets-comments">${icon("comment", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-sheet-toggle-more" aria-label="More options" data-proto-id="drive-sheets-more">${icon("moreVertical", "ico-sm")}</button>
    </header>

    <div class="drv-sheets-grid-wrap" data-keep-scroll="1" data-proto-id="drive-sheets-grid">
      <table class="drv-sheets-table${wb.freezeHeader ? " freeze-hdr" : ""}">
        <thead>
          <tr>
            <th class="corner"></th>
            ${Array.from({ length: cols }, (_, c) => `<th class="${c === E.selC ? "active-hdr" : ""}">${colLetter(c)}</th>`).join("")}
          </tr>
        </thead>
        <tbody>
          ${Array.from({ length: rows }, (_, r) => `<tr>
            <th class="${r === E.selR ? "active-hdr" : ""}">${r + 1}</th>
            ${Array.from({ length: cols }, (_, c) => {
              const disp = formatSheetDisplay(sheet, r, c);
              const fmt = (sheet.cellFormats && sheet.cellFormats[`${r},${c}`]) || {};
              const isNum = disp !== "" && /^-?\$?[\d,.]+%?$/.test(disp);
              const isAct = r === E.selR && c === E.selC;
              const style = [
                fmt.bold ? "font-weight:700" : "",
                fmt.italic ? "font-style:italic" : "",
                fmt.fill ? `background:${fmt.fill}` : "",
                fmt.align ? `text-align:${fmt.align}` : "",
              ].filter(Boolean).join(";");
              return `<td class="drv-sheets-cell${isNum ? " num" : ""}${r === 0 ? " hdr-row" : ""}${fmt.wrap ? " wrap-text" : ""}${fmt.border ? " bordered" : ""}${isAct ? " active" : ""}" style="${style}" data-act="drive-sheet-select" data-r="${r}" data-c="${c}" data-proto-id="drive-cell-${colLetter(c)}${r + 1}">${esc(disp)}</td>`;
            }).join("")}
          </tr>`).join("")}
        </tbody>
      </table>
    </div>

    <div class="drv-fx-bar" data-proto-id="drive-sheets-fx-bar">
      <span class="drv-fx-badge">fx</span>
      <span class="drv-fx-ref">${esc(selRef)}</span>
      <input class="drv-fx-input" value="${esc(E.fxDraft)}" placeholder="Enter text or =SUM(B2:B6)" data-input="drive-sheet-fx" data-enter="drive-sheet-commit" data-proto-id="drive-sheets-fx-input" aria-label="Formula bar" />
      <button type="button" class="drv-icon-btn" style="color:var(--drv-sheet);width:2.25rem;height:2.25rem;min-width:2.25rem" data-act="drive-sheet-commit" aria-label="Confirm formula" data-proto-id="drive-sheets-fx-ok">${icon("check", "ico-sm")}</button>
    </div>

    <div class="drv-sheet-tabs" data-proto-id="drive-sheets-tabs">
      <button type="button" class="drv-icon-btn" style="width:2.25rem;height:2.25rem;min-width:2.25rem" data-act="drive-sheet-all-tabs" aria-label="All sheets" data-proto-id="drive-sheet-all-tabs">${icon("menu", "ico-sm")}</button>
      ${wb.sheets.map((sh, i) => `<button type="button" class="drv-sheet-tab${i === wb.activeTab ? " active" : ""}" data-act="${i === wb.activeTab ? "drive-sheet-tab-menu" : "drive-sheet-switch"}" data-idx="${i}" data-proto-id="drive-sheet-tab-${i}">
        <span>${esc(sh.name)}</span>
        ${i === wb.activeTab ? icon("chevronDown", "ico-xs") : ""}
      </button>`).join("")}
      <button type="button" class="drv-icon-btn" style="width:2.25rem;height:2.25rem;min-width:2.25rem" data-act="drive-sheet-add-tab" aria-label="Add sheet" data-proto-id="drive-sheet-add-tab">${icon("plus", "ico-sm")}</button>
    </div>

    ${E.formatOpen ? `<div class="drv-sheet-scrim" data-act="drive-sheet-toggle-format" data-proto-id="drive-sheet-fmt-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Format cell" data-stop="1" data-proto-id="drive-sheet-fmt-sheet">
        <div class="drv-sheet-handle"></div>
        <div class="drv-subtabs">
          <button type="button" class="drv-subtab${E.formatTab === "text" ? " active" : ""}" data-act="drive-sheet-fmt-tab" data-tab="text">Text</button>
          <button type="button" class="drv-subtab${E.formatTab === "cell" ? " active" : ""}" data-act="drive-sheet-fmt-tab" data-tab="cell">Cell</button>
        </div>
        ${E.formatTab === "text" ? `<div class="drv-form-pad">
          <div style="display:flex;gap:0.5rem">
            <button type="button" class="drv-fmt-btn${selFmt.bold ? " active" : ""}" data-act="drive-sheet-cell-fmt" data-k="bold" aria-label="Bold">${icon("bold", "ico-sm")}</button>
            <button type="button" class="drv-fmt-btn${selFmt.italic ? " active" : ""}" data-act="drive-sheet-cell-fmt" data-k="italic" aria-label="Italic">${icon("italic", "ico-sm")}</button>
            <button type="button" class="drv-fmt-btn${selFmt.align === "left" ? " active" : ""}" data-act="drive-sheet-cell-fmt" data-k="align" data-v="left" aria-label="Align left">${icon("alignLeft", "ico-sm")}</button>
            <button type="button" class="drv-fmt-btn${selFmt.align === "center" ? " active" : ""}" data-act="drive-sheet-cell-fmt" data-k="align" data-v="center" aria-label="Align center">${icon("alignCenter", "ico-sm")}</button>
            <button type="button" class="drv-fmt-btn${selFmt.align === "right" ? " active" : ""}" data-act="drive-sheet-cell-fmt" data-k="align" data-v="right" aria-label="Align right">${icon("alignRight", "ico-sm")}</button>
          </div>
        </div>` : `<div class="drv-form-pad">
          <div>
            <div style="font-size:0.75rem;color:var(--drv-muted);margin-bottom:0.375rem">Fill color</div>
            <div class="drv-swatches">
              ${["", "#E6F4EA", "#E8F0FE", "#FEF7E0", "#FCE8E6"].map((c) => `<button type="button" class="drv-swatch${(selFmt.fill || "") === c ? " active" : ""}" style="background:${c || "var(--drv-bg)"}" data-act="drive-sheet-cell-fmt" data-k="fill" data-v="${c}" aria-label="Fill ${c || "none"}"></button>`).join("")}
            </div>
          </div>
          <div style="display:flex;gap:0.5rem">
            <button type="button" class="drv-fchip${selFmt.wrap ? " active" : ""}" data-act="drive-sheet-cell-fmt" data-k="wrap" data-proto-id="drive-sheet-wrap">${icon("wrapText", "ico-xs")} Wrap text</button>
            <button type="button" class="drv-fchip${selFmt.border ? " active" : ""}" data-act="drive-sheet-cell-fmt" data-k="border" data-proto-id="drive-sheet-border">${icon("table", "ico-xs")} Borders</button>
          </div>
          <div>
            <div style="font-size:0.75rem;color:var(--drv-muted);margin-bottom:0.375rem">Number format</div>
            <div style="display:flex;gap:0.5rem;flex-wrap:wrap">
              ${[["", "Auto"], ["currency", "Currency ($)"], ["percent", "Percent (%)"], ["date", "Date"]].map(([v, l]) => `<button type="button" class="drv-fchip${(selFmt.numFmt || "") === v ? " active" : ""}" data-act="drive-sheet-cell-fmt" data-k="numFmt" data-v="${v}">${l}</button>`).join("")}
            </div>
          </div>
        </div>`}
      </div>
    </div>` : ""}

    ${E.insertOpen ? `<div class="drv-sheet-scrim" data-act="drive-sheet-toggle-insert" data-proto-id="drive-sheet-insert-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Insert into sheet" data-stop="1" data-proto-id="drive-sheet-insert-sheet">
        <div class="drv-sheet-handle"></div>
        <h2 class="drv-sheet-title">Insert</h2>
        <button type="button" class="drv-sheet-row" data-act="drive-sheet-insert-item" data-kind="comment">${icon("comment", "ico-sm")}<span>Comment on ${esc(selRef)}</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-sheet-insert-item" data-kind="rowAbove">${icon("plus", "ico-sm")}<span>Row above</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-sheet-insert-item" data-kind="rowBelow">${icon("plus", "ico-sm")}<span>Row below</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-sheet-insert-item" data-kind="colLeft">${icon("plus", "ico-sm")}<span>Column left</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-sheet-insert-item" data-kind="colRight">${icon("plus", "ico-sm")}<span>Column right</span></button>
      </div>
    </div>` : ""}

    ${E.commentsOpen ? `<div class="drv-sheet-scrim" data-act="drive-sheet-toggle-comments" data-proto-id="drive-sheet-comments-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Spreadsheet comments" data-stop="1" data-proto-id="drive-sheet-comments-sheet">
        <div class="drv-sheet-handle"></div>
        <h2 class="drv-sheet-title">Comments</h2>
        <div class="drv-form-pad">
          ${(wb.comments || []).length === 0
            ? `<div style="text-align:center;color:var(--drv-muted);padding:1rem;font-size:0.875rem">No comments yet</div>`
            : wb.comments.map((cm) => `<div class="drv-activity-card">
                <div style="display:flex;justify-content:space-between;align-items:center">
                  <strong style="font-size:0.84375rem">${esc(cm.author)} · ${esc(cm.cell || selRef)}</strong>
                  <button type="button" class="drv-text-btn" data-act="drive-sheet-resolve-comment" data-cid="${esc(cm.id)}">${cm.resolved ? "Reopen" : "Resolve"}</button>
                </div>
                <div style="font-size:0.875rem">${esc(cm.text)}</div>
              </div>`).join("")}
          <div style="display:flex;gap:0.5rem">
            <input class="drv-input" style="min-height:2.5rem" placeholder="Comment on ${esc(selRef)}" value="${esc(E.commentDraft)}" data-input="drive-sheet-comment-draft" data-enter="drive-sheet-add-comment" aria-label="Add sheet comment" />
            <button type="button" class="drv-filled-btn" data-act="drive-sheet-add-comment">Post</button>
          </div>
        </div>
      </div>
    </div>` : ""}

    ${E.allSheetsOpen ? `<div class="drv-sheet-scrim" data-act="drive-sheet-all-tabs" data-proto-id="drive-sheet-alltabs-scrim">
      <div class="drv-sheet" role="dialog" aria-label="All sheets" data-stop="1" data-proto-id="drive-sheet-alltabs-sheet">
        <div class="drv-sheet-handle"></div>
        <h2 class="drv-sheet-title">All sheets</h2>
        ${wb.sheets.map((sh, i) => `<button type="button" class="drv-sheet-row${i === wb.activeTab ? " active" : ""}" data-act="drive-sheet-switch" data-idx="${i}">${icon("gsheet", "ico-sm")}<span style="flex:1">${esc(sh.name)}</span>${i === wb.activeTab ? icon("check", "ico-xs") : ""}</button>`).join("")}
        <button type="button" class="drv-sheet-row" data-act="drive-sheet-add-tab">${icon("plus", "ico-sm")}<span>Add sheet</span></button>
      </div>
    </div>` : ""}

    ${E.tabMenuIdx !== null ? `<div class="drv-sheet-scrim" data-act="drive-sheet-tab-menu-close" data-proto-id="drive-sheet-tabmenu-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Sheet options" data-stop="1" data-proto-id="drive-sheet-tabmenu">
        <div class="drv-sheet-handle"></div>
        <h2 class="drv-sheet-title">${esc(sheet.name)}</h2>
        <div class="drv-form-pad">
          <div style="display:flex;gap:0.5rem">
            <input class="drv-input" style="min-height:2.5rem" value="${esc(E.renameTabDraft)}" data-input="drive-sheet-rename-tab" data-enter="drive-sheet-rename-save" aria-label="Sheet name" />
            <button type="button" class="drv-filled-btn" data-act="drive-sheet-rename-save">Rename</button>
          </div>
        </div>
        <button type="button" class="drv-sheet-row" data-act="drive-sheet-dup-tab">${icon("copy", "ico-sm")}<span>Duplicate</span></button>
        ${wb.sheets.length > 1 ? `<button type="button" class="drv-sheet-row danger" data-act="drive-sheet-del-tab">${icon("trash", "ico-sm")}<span>Delete sheet</span></button>` : ""}
      </div>
    </div>` : ""}

    ${E.moreOpen ? `<div class="drv-sheet-scrim" data-act="drive-sheet-toggle-more" data-proto-id="drive-sheet-more-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Spreadsheet options" data-stop="1" data-proto-id="drive-sheet-more-sheet">
        <div class="drv-sheet-handle"></div>
        <button type="button" class="drv-sheet-row" data-act="drive-open-share" data-id="${esc(item.id)}">${icon("userPlus", "ico-sm")}<span>Share</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-sheet-sort-col" data-dir="asc">${icon("arrowUp", "ico-sm")}<span>Sort column ${colLetter(E.selC)} A → Z</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-sheet-sort-col" data-dir="desc">${icon("arrowDown", "ico-sm")}<span>Sort column ${colLetter(E.selC)} Z → A</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-sheet-toggle-freeze">${icon("layers", "ico-sm")}<span style="flex:1">Freeze header row</span><span>${wb.freezeHeader ? "On" : "Off"}</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-open-export" data-id="${esc(item.id)}">${icon("download", "ico-sm")}<span>Share &amp; export</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-open-details" data-id="${esc(item.id)}">${icon("info", "ico-sm")}<span>Details</span></button>
      </div>
    </div>` : ""}
  </div>`;
}

function renderSlidesEditor(S, item) {
  const D = S.drive;
  const E = D.slideEditor;
  const deck = item.deck;
  const idx = Math.min(deck.activeSlide, deck.slides.length - 1);
  const slide = deck.slides[idx];
  const palette = SLIDE_DECK_BG[slide.bg] || SLIDE_DECK_BG.paper;
  const deckLayouts = deck.layouts || [{ id: "lay-tb", displayName: "Title and body", bg: "paper" }];

  if (E.presentMode) {
    return `<div class="drv-present" data-proto-id="drive-slides-present">
      ${E.presentHud ? `<div class="drv-present-hud" data-proto-id="drive-present-hud">
        <span style="font-size:0.875rem;font-weight:600">Slide ${idx + 1} of ${deck.slides.length}</span>
        <div style="display:flex;gap:0.25rem">
          <button type="button" class="drv-icon-btn" style="color:#FFF" data-act="drive-slide-toggle-notes" aria-label="Toggle speaker notes">${icon("speakerNotes", "ico-sm")}</button>
          <button type="button" class="drv-icon-btn" style="color:#FFF" data-act="drive-slide-exit-present" aria-label="Exit presentation" data-proto-id="drive-present-exit">${icon("x")}</button>
        </div>
      </div>` : ""}
      <div class="drv-present-stage" data-act="drive-slide-toggle-hud">
        <div class="drv-slide-canvas" style="background:${palette.bg};color:${palette.fg}">
          <div style="font-size:1.375rem;font-weight:700">${esc(slide.title)}</div>
          <div style="font-size:0.875rem;line-height:1.5;white-space:pre-line;opacity:0.9">${esc(slide.body)}</div>
        </div>
      </div>
      ${E.notesOpen ? `<div style="padding:0.625rem 1rem;background:#1C1D20;color:#C4C7C5;font-size:0.8125rem">${esc(slide.notes || "No speaker notes")}</div>` : ""}
      ${E.presentHud ? `<div class="drv-present-nav">
        <button type="button" class="drv-pod-pill" data-act="drive-slide-step" data-delta="-1"${idx === 0 ? " disabled" : ""} data-proto-id="drive-present-prev">${icon("chevronLeft", "ico-xs")} Previous</button>
        <button type="button" class="drv-pod-pill" data-act="drive-slide-step" data-delta="1"${idx >= deck.slides.length - 1 ? " disabled" : ""} data-proto-id="drive-present-next">Next ${icon("chevronRight", "ico-xs")}</button>
      </div>` : ""}
    </div>`;
  }

  return `<div class="drv-fs" data-proto-id="drive-slides-editor">
    <header class="drv-editor-bar" data-proto-id="drive-slides-topbar">
      <button type="button" class="drv-icon-btn" data-act="drive-close-viewer" aria-label="Back" data-proto-id="drive-slides-back">${icon("arrowLeft")}</button>
      <button type="button" class="drv-editor-title-btn" data-act="drive-open-rename" data-id="${esc(item.id)}" data-proto-id="drive-slides-title">${esc(item.name)}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-slide-present" aria-label="Present" data-proto-id="drive-slides-present-btn">${icon("present", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn${E.insertOpen ? " active" : ""}" data-act="drive-slide-toggle-insert" aria-label="Insert" data-proto-id="drive-slides-insert-btn">${icon("plus", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-slide-toggle-comments" aria-label="Comments" data-proto-id="drive-slides-comments-btn">${icon("comment", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-slide-toggle-more" aria-label="More options" data-proto-id="drive-slides-more">${icon("moreVertical", "ico-sm")}</button>
    </header>

    <div class="drv-slides-stage" data-proto-id="drive-slides-stage">
      <div class="drv-slide-canvas" style="background:${palette.bg};color:${palette.fg}" data-proto-id="drive-slide-canvas">
        <input class="drv-slide-title-input" value="${esc(slide.title)}" data-input="drive-slide-title" data-proto-id="drive-slide-title-input" aria-label="Slide title" />
        <textarea class="drv-slide-body-input" data-input="drive-slide-body" data-proto-id="drive-slide-body-input" aria-label="Slide body">${esc(slide.body)}</textarea>
      </div>
    </div>

    ${E.notesOpen ? `<div class="drv-speaker-notes" data-proto-id="drive-speaker-notes">
      <label for="drv-notes-area">Speaker notes</label>
      <textarea id="drv-notes-area" placeholder="Add speaker notes..." data-input="drive-slide-notes" data-proto-id="drive-slide-notes-input">${esc(slide.notes || "")}</textarea>
    </div>` : ""}

    <div class="drv-filmstrip" data-proto-id="drive-slides-filmstrip">
      ${deck.slides.map((sl, i) => {
        const pal = SLIDE_DECK_BG[sl.bg] || SLIDE_DECK_BG.paper;
        const act = i === idx;
        return `<button type="button" class="drv-slide-thumb${act ? " active" : ""}" style="background:${pal.bg};color:${pal.fg}" data-act="${act ? "drive-slide-actions-open" : "drive-slide-select"}" data-idx="${i}" aria-label="Slide ${i + 1}${act ? " (tap for slide options)" : ""}" data-proto-id="drive-slide-thumb-${i}">
          <span class="drv-slide-thumb-num">${i + 1}</span>
          <span class="drv-slide-thumb-title">${esc(sl.title || "Untitled")}</span>
        </button>`;
      }).join("")}
      <button type="button" class="drv-add-slide-btn" data-act="drive-slide-open-layout" aria-label="Add slide" data-proto-id="drive-slide-add">${icon("plus", "ico-sm")}</button>
    </div>

    ${E.insertOpen ? `<div class="drv-sheet-scrim" data-act="drive-slide-toggle-insert" data-proto-id="drive-slide-insert-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Insert into slide" data-stop="1" data-proto-id="drive-slide-insert-sheet">
        <div class="drv-sheet-handle"></div>
        <h2 class="drv-sheet-title">Insert</h2>
        <button type="button" class="drv-sheet-row" data-act="drive-slide-insert-item" data-kind="text">${icon("textFormat", "ico-sm")}<span>Text box</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-slide-insert-item" data-kind="image">${icon("photos", "ico-sm")}<span>Image</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-slide-insert-item" data-kind="shape">${icon("layers", "ico-sm")}<span>Shape</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-slide-insert-item" data-kind="comment">${icon("comment", "ico-sm")}<span>Comment</span></button>
      </div>
    </div>` : ""}

    ${E.commentsOpen ? `<div class="drv-sheet-scrim" data-act="drive-slide-toggle-comments" data-proto-id="drive-slide-comments-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Slide comments" data-stop="1" data-proto-id="drive-slide-comments-sheet">
        <div class="drv-sheet-handle"></div>
        <h2 class="drv-sheet-title">Comments</h2>
        <div class="drv-form-pad">
          ${(deck.comments || []).length === 0
            ? `<div style="text-align:center;color:var(--drv-muted);padding:1rem;font-size:0.875rem">No comments yet</div>`
            : deck.comments.map((cm) => `<div class="drv-activity-card">
                <div style="display:flex;justify-content:space-between;align-items:center">
                  <strong style="font-size:0.84375rem">${esc(cm.author)} · Slide ${cm.slide || idx + 1}</strong>
                  <button type="button" class="drv-text-btn" data-act="drive-slide-resolve-comment" data-cid="${esc(cm.id)}">${cm.resolved ? "Reopen" : "Resolve"}</button>
                </div>
                <div style="font-size:0.875rem">${esc(cm.text)}</div>
              </div>`).join("")}
          <div style="display:flex;gap:0.5rem">
            <input class="drv-input" style="min-height:2.5rem" placeholder="Comment on slide ${idx + 1}" value="${esc(E.commentDraft)}" data-input="drive-slide-comment-draft" data-enter="drive-slide-add-comment" aria-label="Add slide comment" />
            <button type="button" class="drv-filled-btn" data-act="drive-slide-add-comment">Post</button>
          </div>
        </div>
      </div>
    </div>` : ""}

    ${E.slideActionsIdx !== null ? `<div class="drv-sheet-scrim" data-act="drive-slide-actions-close" data-proto-id="drive-slide-actions-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Slide ${idx + 1} options" data-stop="1" data-proto-id="drive-slide-actions-sheet">
        <div class="drv-sheet-handle"></div>
        <h2 class="drv-sheet-title">Slide ${idx + 1}</h2>
        ${idx > 0 ? `<button type="button" class="drv-sheet-row" data-act="drive-slide-move" data-delta="-1" data-proto-id="drive-slide-move-left">${icon("arrowLeft", "ico-sm")}<span>Move left</span></button>` : ""}
        ${idx < deck.slides.length - 1 ? `<button type="button" class="drv-sheet-row" data-act="drive-slide-move" data-delta="1" data-proto-id="drive-slide-move-right">${icon("arrowRight", "ico-sm")}<span>Move right</span></button>` : ""}
        <button type="button" class="drv-sheet-row" data-act="drive-slide-dup" data-proto-id="drive-slide-dup-btn">${icon("copy", "ico-sm")}<span>Duplicate slide</span></button>
        ${deck.slides.length > 1 ? `<button type="button" class="drv-sheet-row danger" data-act="drive-slide-del" data-proto-id="drive-slide-del-btn">${icon("trash", "ico-sm")}<span>Delete slide</span></button>` : ""}
      </div>
    </div>` : ""}

    ${E.layoutOpen ? `<div class="drv-sheet-scrim" data-act="drive-slide-close-layout" data-proto-id="drive-slide-layout-scrim">
      <div class="drv-sheet" role="dialog" aria-label="New slide layout" data-stop="1" data-proto-id="drive-slide-layout-sheet">
        <div class="drv-sheet-handle"></div>
        <h2 class="drv-sheet-title">Add slide</h2>
        ${deckLayouts.map((lay) => `<button type="button" class="drv-sheet-row" data-act="drive-slide-add-layout" data-layout-id="${esc(lay.id)}" data-proto-id="drive-layout-${esc(lay.id)}">${icon("layout", "ico-sm")}<span>${esc(lay.displayName)}</span></button>`).join("")}
      </div>
    </div>` : ""}

    ${E.moreOpen ? `<div class="drv-sheet-scrim" data-act="drive-slide-toggle-more" data-proto-id="drive-slide-more-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Presentation options" data-stop="1" data-proto-id="drive-slide-more-sheet">
        <div class="drv-sheet-handle"></div>
        <button type="button" class="drv-sheet-row" data-act="drive-open-share" data-id="${esc(item.id)}">${icon("userPlus", "ico-sm")}<span>Share</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-slide-toggle-notes">${icon("speakerNotes", "ico-sm")}<span>${E.notesOpen ? "Hide speaker notes" : "Show speaker notes"}</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-open-export" data-id="${esc(item.id)}">${icon("download", "ico-sm")}<span>Share &amp; export</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-open-details" data-id="${esc(item.id)}">${icon("info", "ico-sm")}<span>Details</span></button>
      </div>
    </div>` : ""}
  </div>`;
}

function renderPdfViewer(S, item) {
  const V = S.drive.pdfViewer;
  const pages = item.pdfPages || [{ title: item.name, body: "PDF document" }];
  const q = V.searchOpen ? V.searchQuery.trim() : "";
  const hl = (txt) => highlightMatches(txt, q);
  const matchPages = [];
  if (q) {
    const ql = q.toLowerCase();
    pages.forEach((p, idx) => {
      const hits = `${p.title} ${p.body}`.toLowerCase().split(ql).length - 1;
      for (let h = 0; h < hits; h++) matchPages.push(idx + 1);
    });
  }
  const matchCount = matchPages.length;
  const curMatch = matchCount > 0 ? ((V.matchIdx % matchCount) + matchCount) % matchCount : 0;

  return `<div class="drv-fs" data-proto-id="drive-pdf-viewer">
    <header class="drv-editor-bar" data-proto-id="drive-pdf-topbar">
      <button type="button" class="drv-icon-btn" data-act="drive-close-viewer" aria-label="Back" data-proto-id="drive-pdf-back">${icon("arrowLeft")}</button>
      <span class="drv-editor-title-btn" style="cursor:default">${esc(item.name)}</span>
      <button type="button" class="drv-icon-btn${V.searchOpen ? " active" : ""}" data-act="drive-pdf-toggle-search" aria-label="Search in PDF" data-proto-id="drive-pdf-search-btn">${icon("search", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-open-actions" data-id="${esc(item.id)}" aria-label="More options" data-proto-id="drive-pdf-more">${icon("moreVertical", "ico-sm")}</button>
    </header>
    ${V.searchOpen ? `<div class="drv-find-bar" data-proto-id="drive-pdf-find-bar">
      <div class="drv-find-row">
        <input class="drv-find-input" placeholder="Search in PDF" value="${esc(V.searchQuery)}" data-input="drive-pdf-search" data-proto-id="drive-pdf-search-input" aria-label="Search in PDF" />
        ${q ? `<span style="font-size:0.75rem;color:var(--drv-muted);white-space:nowrap">${matchCount ? `${curMatch + 1}/${matchCount}` : "0"}</span>` : ""}
        ${matchCount > 0 ? `<button type="button" class="drv-icon-btn" style="width:1.875rem;height:1.875rem;min-width:1.875rem" data-act="drive-pdf-match-step" data-delta="-1" aria-label="Previous match" data-proto-id="drive-pdf-match-prev">${icon("chevronUp", "ico-xs")}</button>
          <button type="button" class="drv-icon-btn" style="width:1.875rem;height:1.875rem;min-width:1.875rem" data-act="drive-pdf-match-step" data-delta="1" aria-label="Next match" data-proto-id="drive-pdf-match-next">${icon("chevronDown", "ico-xs")}</button>` : ""}
        <button type="button" class="drv-icon-btn" style="width:2rem;height:2rem;min-width:2rem" data-act="drive-pdf-toggle-search" aria-label="Close search">${icon("x", "ico-xs")}</button>
      </div>
    </div>` : ""}
    <div class="drv-pdf-scroll" data-keep-scroll="1" data-proto-id="drive-pdf-pages">
      ${pages.map((pg, i) => `<article class="drv-pdf-page${V.page === i + 1 ? " active-page" : ""}" style="font-size:0.875rem" data-act="drive-pdf-tap-page" data-page="${i + 1}" data-proto-id="drive-pdf-page-${i + 1}">
        <div style="font-weight:700;font-size:1.05em">${hl(pg.title)}</div>
        <div style="white-space:pre-line;line-height:1.55">${hl(pg.body)}</div>
        <div class="drv-pdf-page-num">Page ${i + 1} of ${pages.length}</div>
      </article>`).join("")}
    </div>
    <div class="drv-pdf-pill" data-proto-id="drive-pdf-pill">
      <span class="tabular" data-proto-id="drive-pdf-page-count">${V.page} / ${pages.length}</span>
    </div>
  </div>`;
}

function renderVideoViewer(S, item) {
  const V = S.drive.videoViewer;
  const dur = (item.video && item.video.duration) || 150;
  const speed = SPEEDS[V.speedIdx] || 1;
  const sidecar = findSidecarCaptions(S, item);
  const caps = sidecar && item.video ? (item.video.captions || []) : [];
  let activeCap = "";
  for (const c of caps) {
    if (V.pos >= c.at) activeCap = c.text;
  }

  return `<div class="drv-dark-viewer drv-fs" data-proto-id="drive-video-viewer">
    <header class="drv-appbar" style="background:transparent;color:#F1F3F4" data-proto-id="drive-video-topbar">
      <button type="button" class="drv-icon-btn" data-act="drive-close-viewer" aria-label="Back" data-proto-id="drive-video-back">${icon("arrowLeft")}</button>
      <h2 class="drv-appbar-title" style="font-size:1rem">${esc(item.name)}</h2>
      <button type="button" class="drv-icon-btn" data-act="drive-video-toggle-more" aria-label="Playback options" data-proto-id="drive-video-more">${icon("moreVertical", "ico-sm")}</button>
    </header>
    <div class="drv-media-stage">
      <div class="drv-video-frame${V.fullscreen ? " fullscreen" : ""}" data-proto-id="drive-video-stage">
        <svg viewBox="0 0 320 180" preserveAspectRatio="xMidYMid slice" style="width:100%;height:100%;display:block" aria-hidden="true">
          <defs><linearGradient id="drv-vid-bg" x1="0" y1="0" x2="1" y2="1">
            <stop offset="0%" stop-color="#1E293B"/><stop offset="100%" stop-color="#0B1120"/>
          </linearGradient></defs>
          <rect width="320" height="180" fill="url(#drv-vid-bg)"/>
          <circle cx="${120 + (V.pos % 80)}" cy="72" r="36" fill="#0B57D0" opacity="0.35"/>
          <rect x="116" y="38" width="88" height="104" rx="14" fill="#1F2937" stroke="#A8C7FA" stroke-width="2"/>
          <rect x="124" y="48" width="72" height="84" rx="8" fill="#131314"/>
          <rect x="132" y="58" width="56" height="8" rx="4" fill="#282A2C"/>
          <rect x="132" y="74" width="44" height="6" rx="3" fill="#4285F4" opacity="0.8"/>
          <rect x="132" y="86" width="52" height="6" rx="3" fill="#0F9D58" opacity="0.8"/>
          <rect x="132" y="98" width="38" height="6" rx="3" fill="#F4B400" opacity="0.8"/>
        </svg>
        ${sidecar && V.cc && activeCap ? `<div class="drv-video-cc" data-proto-id="drive-video-cc">${esc(activeCap)}</div>` : ""}
      </div>
    </div>
    <div class="drv-video-controls" data-proto-id="drive-video-controls">
      <div class="drv-scrubber-row">
        <span>${fmtTime(V.pos)}</span>
        <input type="range" class="drv-range" min="0" max="${dur}" value="${V.pos}" data-input="drive-video-seek" data-proto-id="drive-video-scrubber" aria-label="Seek video" />
        <span>${fmtTime(dur)}</span>
      </div>
      <div class="drv-video-transport">
        <button type="button" class="drv-icon-btn" data-act="drive-video-skip" data-delta="-10" aria-label="Rewind 10 seconds" data-proto-id="drive-video-rew">${icon("rewind10")}</button>
        <button type="button" class="drv-play-fab" data-act="drive-video-play" aria-label="${V.playing ? "Pause" : "Play"}" data-proto-id="drive-video-play">${icon(V.playing ? "pause" : "play")}</button>
        <button type="button" class="drv-icon-btn" data-act="drive-video-skip" data-delta="10" aria-label="Forward 10 seconds" data-proto-id="drive-video-fwd">${icon("forward10")}</button>
      </div>
      <div class="drv-control-pod">
        ${sidecar ? `<button type="button" class="drv-pod-pill${V.cc ? " active" : ""}" data-act="drive-video-cc" aria-label="Toggle captions" data-proto-id="drive-video-cc-btn">${icon("captions", "ico-xs")} CC</button>` : ""}
        <button type="button" class="drv-pod-pill${V.fullscreen ? " active" : ""}" data-act="drive-video-fs" aria-label="${V.fullscreen ? "Exit fullscreen" : "Enter fullscreen"}" data-proto-id="drive-video-fs-btn">${icon(V.fullscreen ? "minimize" : "maximize", "ico-xs")}</button>
      </div>
    </div>

    ${V.moreOpen ? `<div class="drv-sheet-scrim" data-act="drive-video-toggle-more" data-proto-id="drive-video-more-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Video options" data-stop="1" data-proto-id="drive-video-more-sheet">
        <div class="drv-sheet-handle"></div>
        <button type="button" class="drv-sheet-row" data-act="drive-video-speed" data-proto-id="drive-video-speed-row">${icon("gauge", "ico-sm")}<span style="flex:1">Playback speed</span><span style="color:var(--drv-muted)">${speed}×</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-download" data-id="${esc(item.id)}">${icon("download", "ico-sm")}<span>Download</span></button>
        <button type="button" class="drv-sheet-row" data-act="drive-open-details" data-id="${esc(item.id)}">${icon("info", "ico-sm")}<span>Details &amp; activity</span></button>
      </div>
    </div>` : ""}
  </div>`;
}

function renderAudioViewer(S, item) {
  const A = S.drive.audioViewer;
  const dur = (item.audio && item.audio.duration) || 860;

  return `<div class="drv-fs" data-proto-id="drive-audio-viewer">
    <header class="drv-editor-bar" data-proto-id="drive-audio-topbar">
      <button type="button" class="drv-icon-btn" data-act="drive-close-viewer" aria-label="Back" data-proto-id="drive-audio-back">${icon("arrowLeft")}</button>
      <span class="drv-editor-title-btn" style="cursor:default">${esc(item.name)}</span>
      <button type="button" class="drv-icon-btn" data-act="drive-open-actions" data-id="${esc(item.id)}" aria-label="More options" data-proto-id="drive-audio-more">${icon("moreVertical", "ico-sm")}</button>
    </header>
    <div class="drv-audio-wrap">
      <div class="drv-audio-card" data-proto-id="drive-audio-card">
        <div style="width:4.5rem;height:4.5rem;border-radius:20px;background:var(--drv-surface);display:flex;align-items:center;justify-content:center">${icon("gaudio", "ico-xl")}</div>
        <div style="text-align:center;font-weight:600;font-size:1rem">${esc(item.name)}</div>
        <div class="drv-scrubber-row" style="width:100%;color:var(--drv-muted)">
          <span>${fmtTime(A.pos)}</span>
          <input type="range" class="drv-range" min="0" max="${dur}" value="${A.pos}" data-input="drive-audio-seek" data-proto-id="drive-audio-scrubber" aria-label="Seek audio" />
          <span>${fmtTime(dur)}</span>
        </div>
        <div class="drv-video-transport">
          <button type="button" class="drv-icon-btn" data-act="drive-audio-skip" data-delta="-10" aria-label="Rewind 10 seconds" data-proto-id="drive-audio-rew">${icon("rewind10")}</button>
          <button type="button" class="drv-play-fab" style="background:var(--drv-accent);color:var(--drv-on-accent)" data-act="drive-audio-play" aria-label="${A.playing ? "Pause" : "Play"}" data-proto-id="drive-audio-play">${icon(A.playing ? "pause" : "play")}</button>
          <button type="button" class="drv-icon-btn" data-act="drive-audio-skip" data-delta="10" aria-label="Forward 10 seconds" data-proto-id="drive-audio-fwd">${icon("forward10")}</button>
        </div>
      </div>
    </div>
  </div>`;
}

function renderImageViewer(S, item) {
  const V = S.drive.imageViewer;
  return `<div class="drv-dark-viewer drv-fs" data-proto-id="drive-image-viewer">
    ${V.chrome ? `<header class="drv-appbar" style="background:transparent;color:#F1F3F4" data-proto-id="drive-image-topbar">
      <button type="button" class="drv-icon-btn" data-act="drive-close-viewer" aria-label="Back" data-proto-id="drive-image-back">${icon("arrowLeft")}</button>
      <h2 class="drv-appbar-title" style="font-size:1rem">${esc(item.name)}</h2>
      <button type="button" class="drv-icon-btn" data-act="drive-open-share" data-id="${esc(item.id)}" aria-label="Share" data-proto-id="drive-image-share">${icon("userPlus", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-open-actions" data-id="${esc(item.id)}" aria-label="More options" data-proto-id="drive-image-more">${icon("moreVertical", "ico-sm")}</button>
    </header>` : ""}
    <div class="drv-media-stage" data-act="drive-image-zoom" data-proto-id="drive-image-stage">
      <div style="width:100%;max-width:22rem;aspect-ratio:4/3;border-radius:10px;overflow:hidden;transform:scale(${V.zoom});transition:transform 180ms ease">
        ${renderFileThumbnail(item)}
      </div>
    </div>
  </div>`;
}

function renderTextViewer(S, item) {
  const V = S.drive.textViewer;
  const content = item.textContent || "";
  const lines = content.split("\n");
  const q = V.findOpen ? V.findQuery.trim() : "";
  const hl = (txt) => highlightMatches(txt, q);

  return `<div class="drv-fs" data-proto-id="drive-text-viewer">
    <header class="drv-editor-bar" data-proto-id="drive-text-topbar">
      <button type="button" class="drv-icon-btn" data-act="drive-close-viewer" aria-label="Back" data-proto-id="drive-text-back">${icon("arrowLeft")}</button>
      <span class="drv-editor-title-btn" style="cursor:default">${esc(item.name)}</span>
      <button type="button" class="drv-icon-btn${V.findOpen ? " active" : ""}" data-act="drive-text-toggle-find" aria-label="Find" data-proto-id="drive-text-find-btn">${icon("search", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="toast-msg" data-text="Open with another app" aria-label="Open with" data-proto-id="drive-text-open-with">${icon("external", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-open-actions" data-id="${esc(item.id)}" aria-label="More options" data-proto-id="drive-text-more">${icon("moreVertical", "ico-sm")}</button>
    </header>
    ${V.findOpen ? `<div class="drv-find-bar" data-proto-id="drive-text-find-bar">
      <div class="drv-find-row">
        <input class="drv-find-input" placeholder="Find in file" value="${esc(V.findQuery)}" data-input="drive-text-find" data-proto-id="drive-text-find-input" aria-label="Find in file" />
        <button type="button" class="drv-icon-btn" style="width:2rem;height:2rem;min-width:2rem" data-act="drive-text-toggle-find" aria-label="Close find">${icon("x", "ico-xs")}</button>
      </div>
    </div>` : ""}
    <div class="drv-code-wrap wrap" data-keep-scroll="1" data-proto-id="drive-text-content">
      ${lines.map((ln) => `<div class="drv-code-line"><span class="drv-code-txt">${hl(ln || " ")}</span></div>`).join("")}
    </div>
  </div>`;
}

function renderActiveViewer(S) {
  const item = getItem(S, S.drive.openFileId);
  if (!item) return "";
  if (S.scenario === "offline" && item.offlinePages) return renderPdfViewer(S, { ...item, pdfPages: item.offlinePages });
  if (item.kind === "gdoc") return renderDocsEditor(S, item);
  if (item.kind === "gsheet") return renderSheetsEditor(S, item);
  if (item.kind === "gslide") return renderSlidesEditor(S, item);
  if (item.kind === "gpdf") return renderPdfViewer(S, item);
  if (item.kind === "gvideo") return renderVideoViewer(S, item);
  if (item.kind === "gaudio") return renderAudioViewer(S, item);
  if (item.kind === "gimage") return renderImageViewer(S, item);
  return renderTextViewer(S, item);
}

/* ============================================================================
   Full-Screen Search (Exact 3 Chips + Years + Custom Date Range)
   ============================================================================ */
function matchesModified(ts, f) {
  if (!f.modified) return true;
  const ageMs = REF_NOW - (ts || 0);
  const day = 86400000;
  const refYearStart = Date.UTC(new Date(REF_NOW).getUTCFullYear(), 0, 1);
  if (f.modified === "today") return ageMs <= day;
  if (f.modified === "7d") return ageMs <= 7 * day;
  if (f.modified === "30d") return ageMs <= 30 * day;
  if (f.modified === "year") return (ts || 0) >= refYearStart;
  if (f.modified === "lastYear") return (ts || 0) < refYearStart;
  if (f.modified === "custom") {
    const start = Date.parse(f.customStart || "2026-01-01") || 0;
    const end = (Date.parse(f.customEnd || "2026-12-31") || REF_NOW) + day;
    return (ts || 0) >= start && (ts || 0) <= end;
  }
  return true;
}

function renderSearchView(S) {
  const D = S.drive;
  const f = D.searchFilters;
  const q = D.searchQuery.trim().toLowerCase();
  const hasFilter = Boolean(q || f.type || f.people || f.modified);
  const live = D.items.filter((i) => !i.trashed && i.kind !== "sharedDrive");
  const matches = hasFilter ? live.filter((it) => {
    if (q && !itemSearchableText(it).includes(q)) return false;
    if (f.type && it.kind !== f.type) return false;
    if (f.people) {
      const pf = PEOPLE_FILTERS.find((p) => p[0] === f.people);
      if (pf && it.ownerEmail !== pf[2] && !(it.collaborators || []).some((c) => c.email === pf[2])) return false;
    }
    if (!matchesModified(it.modifiedTs, f)) return false;
    return true;
  }) : [];

  const typeLbl = f.type ? (TYPE_FILTERS.find((x) => x[0] === f.type)?.[1] || "Type") : "Type";
  const peopleLbl = f.people ? (PEOPLE_FILTERS.find((x) => x[0] === f.people)?.[1].split(" ")[0] || "People") : "People";
  const modLbl = f.modified
    ? (f.modified === "custom" ? `${f.customStart} – ${f.customEnd}` : (MODIFIED_FILTERS.find((x) => x[0] === f.modified)?.[1] || "Modified"))
    : "Modified";

  return `<div class="drv-fs" data-proto-id="drive-search-view">
    <div class="drv-search-bar-fs">
      <button type="button" class="drv-icon-btn" data-act="drive-close-search" aria-label="Back" data-proto-id="drive-search-back">${icon("arrowLeft")}</button>
      <input class="drv-search-input-fs" type="search" placeholder="Search in Drive" value="${esc(D.searchQuery)}" data-input="drive-search-query" data-enter="drive-search-commit" data-proto-id="drive-search-input" aria-label="Search in Drive" />
      ${D.searchQuery ? `<button type="button" class="drv-icon-btn" data-act="drive-search-clear" aria-label="Clear search" data-proto-id="drive-search-clear">${icon("x", "ico-sm")}</button>` : ""}
    </div>

    <div class="drv-filter-chips" role="toolbar" aria-label="Search filters" data-proto-id="drive-search-filters">
      ${[
        ["type", typeLbl, Boolean(f.type)],
        ["people", peopleLbl, Boolean(f.people)],
        ["modified", modLbl, Boolean(f.modified)],
      ].map(([k, lbl, active]) => active
        ? `<span class="drv-fchip active" data-proto-id="drive-filter-${k}">
            <button type="button" style="display:inline-flex;align-items:center;gap:0.3125rem;color:inherit" data-act="drive-search-open-filter" data-filter="${k}">${icon("check", "ico-xs")}<span>${esc(lbl)}</span></button>
            <button type="button" style="display:inline-flex;align-items:center;color:inherit" data-act="drive-search-clear-filter" data-filter="${k}" aria-label="Clear ${k} filter" data-proto-id="drive-filter-${k}-clear">${icon("x", "ico-xs")}</button>
          </span>`
        : `<button type="button" class="drv-fchip" data-act="drive-search-open-filter" data-filter="${k}" data-proto-id="drive-filter-${k}">
            <span>${esc(lbl)}</span>${icon("chevronDown", "ico-xs")}
          </button>`).join("")}
    </div>

    <div class="drv-scroll" style="padding-bottom:2rem" data-proto-id="drive-search-results">
      ${!hasFilter
        ? `<div>
            ${D.recentSearches.map((rs, i) => `<button type="button" class="drv-sheet-row" data-act="drive-search-pick-recent" data-q="${esc(rs)}" data-proto-id="drive-recent-q-${i}">${icon("history", "ico-sm")}<span>${esc(rs)}</span></button>`).join("")}
            <div class="drv-grid-section-label">Recent files</div>
            ${renderFilesCollection(S, sortItems(live, "openedByMe", false, false).slice(0, 5), { forceList: true, reasonSub: true, idPrefix: "search-" })}
          </div>`
        : matches.length === 0
          ? `<div class="drv-empty" data-proto-id="drive-search-empty">${icon("search", "ico-xl")}<strong>No matching files</strong><span>Try another keyword or clear filters.</span></div>`
          : renderFilesCollection(S, matches, { forceList: true, idPrefix: "search-" })}
    </div>

    ${D.searchFilterSheet ? `<div class="drv-sheet-scrim" data-act="drive-search-close-filter" data-proto-id="drive-filter-sheet-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Filter by ${esc(D.searchFilterSheet)}" data-stop="1" data-proto-id="drive-filter-sheet">
        <div class="drv-sheet-handle"></div>
        <h2 class="drv-sheet-title">${D.searchFilterSheet === "type" ? "Type" : D.searchFilterSheet === "people" ? "People" : "Modified"}</h2>
        ${D.searchFilterSheet === "type"
          ? TYPE_FILTERS.map(([val, lbl, ic]) => `<button type="button" class="drv-sheet-row${f.type === val ? " active" : ""}" data-act="drive-search-set-filter" data-filter="type" data-val="${val}">${icon(ic, "ico-sm")}<span style="flex:1">${esc(lbl)}</span>${f.type === val ? icon("check", "ico-sm") : ""}</button>`).join("")
          : D.searchFilterSheet === "people"
            ? PEOPLE_FILTERS.map(([val, lbl, email]) => `<button type="button" class="drv-sheet-row${f.people === val ? " active" : ""}" data-act="drive-search-set-filter" data-filter="people" data-val="${val}"><span style="flex:1">${esc(lbl)}<div style="font-size:0.75rem;color:var(--drv-muted)">${esc(email)}</div></span>${f.people === val ? icon("check", "ico-sm") : ""}</button>`).join("")
            : `${MODIFIED_FILTERS.filter(([v]) => v !== "custom").map(([val, lbl]) => `<button type="button" class="drv-sheet-row${f.modified === val ? " active" : ""}" data-act="drive-search-set-filter" data-filter="modified" data-val="${val}"><span style="flex:1">${esc(lbl)}</span>${f.modified === val ? icon("check", "ico-sm") : ""}</button>`).join("")}
               <div class="drv-drawer-divider"></div>
               <div class="drv-form-pad" style="padding-top:0.25rem">
                 <div style="font-size:0.8125rem;font-weight:600">Custom date range</div>
                 <div style="display:flex;gap:0.5rem">
                   <input type="date" class="drv-input" style="min-height:2.375rem;font-size:0.8125rem" value="${esc(f.customStart)}" data-input="drive-search-custom-start" aria-label="Start date" />
                   <input type="date" class="drv-input" style="min-height:2.375rem;font-size:0.8125rem" value="${esc(f.customEnd)}" data-input="drive-search-custom-end" aria-label="End date" />
                 </div>
                 <button type="button" class="drv-tonal-btn" data-act="drive-search-apply-custom" data-proto-id="drive-search-custom-apply">Apply range</button>
               </div>`}
      </div>
    </div>` : ""}
  </div>`;
}

/* ============================================================================
   Share & Manage Access Screen (M3 Menus + Switch + Access Proposals)
   ============================================================================ */
function renderShareScreen(S) {
  const sh = S.drive.shareScreen;
  if (!sh) return "";
  const item = getItem(S, sh.id);
  if (!item) return "";
  const pendingProps = (item.accessProposals || []).filter((p) => !p.resolved);

  const menuSheet = (() => {
    if (!sh.menu) return "";
    if (sh.menu.kind === "newRole") {
      return `<div class="drv-sheet-scrim" data-act="drive-share-menu-close" data-proto-id="drive-share-role-menu-scrim">
        <div class="drv-sheet" role="dialog" aria-label="Choose role" data-stop="1" data-proto-id="drive-share-role-menu">
          <div class="drv-sheet-handle"></div>
          <h2 class="drv-sheet-title">Role</h2>
          ${[["viewer", "Viewer"], ["commenter", "Commenter"], ["editor", "Editor"]].map(([v, l]) => `<button type="button" class="drv-sheet-row${sh.role === v ? " active" : ""}" data-act="drive-share-set-role" data-role="${v}"><span style="flex:1">${l}</span>${sh.role === v ? icon("check", "ico-sm") : ""}</button>`).join("")}
        </div>
      </div>`;
    }
    if (sh.menu.kind === "collabRole") {
      const c = item.collaborators[sh.menu.idx];
      if (!c) return "";
      return `<div class="drv-sheet-scrim" data-act="drive-share-menu-close" data-proto-id="drive-collab-role-menu-scrim">
        <div class="drv-sheet" role="dialog" aria-label="Change role for ${esc(c.name)}" data-stop="1" data-proto-id="drive-collab-role-menu">
          <div class="drv-sheet-handle"></div>
          <h2 class="drv-sheet-title">${esc(c.name)}</h2>
          ${[["viewer", "Viewer"], ["commenter", "Commenter"], ["editor", "Editor"]].map(([v, l]) => `<button type="button" class="drv-sheet-row${c.role === v ? " active" : ""}" data-act="drive-collab-set-role" data-idx="${sh.menu.idx}" data-role="${v}"><span style="flex:1">${l}</span>${c.role === v ? icon("check", "ico-sm") : ""}</button>`).join("")}
          <button type="button" class="drv-sheet-row danger" data-act="drive-collab-set-role" data-idx="${sh.menu.idx}" data-role="remove">${icon("trash", "ico-sm")}<span>Remove access</span></button>
        </div>
      </div>`;
    }
    if (sh.menu.kind === "generalAccess") {
      return `<div class="drv-sheet-scrim" data-act="drive-share-menu-close" data-proto-id="drive-ga-menu-scrim">
        <div class="drv-sheet" role="dialog" aria-label="General access" data-stop="1" data-proto-id="drive-ga-menu">
          <div class="drv-sheet-handle"></div>
          <h2 class="drv-sheet-title">General access</h2>
          <button type="button" class="drv-sheet-row${item.generalAccess === "restricted" ? " active" : ""}" data-act="drive-set-general-access" data-val="restricted"><span style="flex:1">Restricted</span>${item.generalAccess === "restricted" ? icon("check", "ico-sm") : ""}</button>
          <button type="button" class="drv-sheet-row${item.generalAccess === "anyone" ? " active" : ""}" data-act="drive-set-general-access" data-val="anyone"><span style="flex:1">Anyone with the link</span>${item.generalAccess === "anyone" ? icon("check", "ico-sm") : ""}</button>
        </div>
      </div>`;
    }
    if (sh.menu.kind === "linkRole") {
      return `<div class="drv-sheet-scrim" data-act="drive-share-menu-close" data-proto-id="drive-linkrole-menu-scrim">
        <div class="drv-sheet" role="dialog" aria-label="Link role" data-stop="1" data-proto-id="drive-linkrole-menu">
          <div class="drv-sheet-handle"></div>
          <h2 class="drv-sheet-title">Anyone with the link</h2>
          ${[["viewer", "Viewer"], ["commenter", "Commenter"], ["editor", "Editor"]].map(([v, l]) => `<button type="button" class="drv-sheet-row${item.linkRole === v ? " active" : ""}" data-act="drive-set-link-role" data-role="${v}"><span style="flex:1">${l}</span>${item.linkRole === v ? icon("check", "ico-sm") : ""}</button>`).join("")}
        </div>
      </div>`;
    }
    return "";
  })();

  return `<div class="drv-fs" data-proto-id="drive-share-screen">
    <header class="drv-appbar">
      <button type="button" class="drv-icon-btn" data-act="drive-close-share" aria-label="Back" data-proto-id="drive-share-back">${icon("arrowLeft")}</button>
      <h2 class="drv-appbar-title" style="font-size:1.125rem">${sh.focusAccess ? "Manage access" : `Share "${esc(item.name)}"`}</h2>
      <button type="button" class="drv-icon-btn" data-act="drive-copy-link" data-id="${esc(item.id)}" aria-label="Copy link" data-proto-id="drive-share-copylink-top">${icon("link", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" style="color:var(--drv-accent)" data-act="drive-share-submit" aria-label="Send" data-proto-id="drive-share-send">${icon("send", "ico-sm")}</button>
    </header>
    <div class="drv-scroll" style="padding-bottom:2rem">
      <div class="drv-form-pad">
        <div style="display:flex;gap:0.5rem;align-items:center">
          <input class="drv-input" style="flex:1" type="email" placeholder="Add people or groups" value="${esc(sh.emailDraft)}" data-input="drive-share-email" data-enter="drive-share-submit" data-proto-id="drive-share-email-input" aria-label="Add people or groups" />
          <button type="button" class="drv-role-pill" data-act="drive-share-menu-open" data-kind="newRole" data-proto-id="drive-share-role-btn">
            <span>${roleLabel(sh.role)}</span>${icon("chevronDown", "ico-xs")}
          </button>
        </div>
        <div style="display:flex;align-items:center;justify-content:space-between">
          <span style="font-size:0.875rem">Notify people</span>
          ${ui.switchEl({ checked: sh.notify, ariaLabel: "Notify people", act: "drive-share-toggle-notify", id: "drive-share-notify-switch" })}
        </div>
        ${sh.notify ? `<textarea class="drv-input" rows="2" placeholder="Message" data-input="drive-share-msg" aria-label="Share message">${esc(sh.message)}</textarea>` : ""}

        ${pendingProps.length ? `<div class="drv-drawer-divider" style="margin:0.25rem 0"></div>
        <div style="font-size:0.8125rem;font-weight:600;color:var(--drv-muted)">Pending requests</div>
        ${pendingProps.map((p) => `<div class="drv-activity-card" data-proto-id="drive-proposal-${esc(p.id)}">
          <div class="drv-activity-top">
            ${svgAvatar(initialsOf(p.name), p.hue)}
            <div class="drv-activity-info">
              <span class="drv-activity-summary"><strong>${esc(p.name)}</strong> requested ${roleLabel(p.requestedRole)}</span>
              <span class="drv-activity-time">${esc(p.email)}</span>
            </div>
          </div>
          ${p.message ? `<div style="font-size:0.8125rem;color:var(--drv-muted)">${esc(p.message)}</div>` : ""}
          <div class="drv-activity-actions">
            <button type="button" class="drv-text-btn" data-act="drive-proposal-resolve" data-fid="${esc(item.id)}" data-pid="${esc(p.id)}" data-decision="deny" data-proto-id="drive-prop-deny-${esc(p.id)}">Deny</button>
            <button type="button" class="drv-filled-btn" style="min-height:2.125rem;font-size:0.8125rem" data-act="drive-proposal-resolve" data-fid="${esc(item.id)}" data-pid="${esc(p.id)}" data-decision="approve" data-proto-id="drive-prop-approve-${esc(p.id)}">Approve</button>
          </div>
        </div>`).join("")}` : ""}

        <div class="drv-drawer-divider" style="margin:0.25rem 0"></div>
        <div style="font-size:0.8125rem;font-weight:600;color:var(--drv-muted)">People with access</div>
        ${(item.collaborators || []).map((c, i) => `<div style="display:flex;align-items:center;gap:0.75rem;padding:0.25rem 0" data-proto-id="drive-collab-${i}">
          ${svgAvatar(initialsOf(c.name), c.hue || 210)}
          <div style="flex:1;min-width:0">
            <div class="truncate" style="font-size:0.90625rem;font-weight:500">${esc(c.name)}</div>
            <div class="truncate" style="font-size:0.75rem;color:var(--drv-muted)">${esc(c.email)}</div>
          </div>
          ${c.role === "owner"
            ? `<span style="font-size:0.78125rem;color:var(--drv-muted)">Owner</span>`
            : `<button type="button" class="drv-role-pill" data-act="drive-share-menu-open" data-kind="collabRole" data-idx="${i}" data-proto-id="drive-collab-role-${i}"><span>${roleLabel(c.role)}</span>${icon("chevronDown", "ico-xs")}</button>`}
        </div>`).join("")}

        <div class="drv-drawer-divider" style="margin:0.25rem 0"></div>
        <div style="font-size:0.8125rem;font-weight:600;color:var(--drv-muted)">General access</div>
        <div style="display:flex;align-items:center;gap:0.75rem">
          <span class="drv-icon-btn" style="background:var(--drv-surface)">${icon(item.generalAccess === "anyone" ? "browser" : "lock", "ico-sm")}</span>
          <div style="flex:1;min-width:0">
            <button type="button" class="drv-role-pill" data-act="drive-share-menu-open" data-kind="generalAccess" data-proto-id="drive-general-access-btn">
              <span>${item.generalAccess === "anyone" ? "Anyone with the link" : "Restricted"}</span>${icon("chevronDown", "ico-xs")}
            </button>
            <div style="font-size:0.75rem;color:var(--drv-muted);margin-top:0.25rem">${item.generalAccess === "anyone" ? "Anyone on the internet with the link can open" : "Only people with access can open"}</div>
          </div>
        </div>
        ${item.generalAccess === "anyone" ? `<div style="display:flex;align-items:center;justify-content:space-between;padding-left:3.5rem">
          <span style="font-size:0.84375rem">Link role</span>
          <button type="button" class="drv-role-pill" data-act="drive-share-menu-open" data-kind="linkRole" data-proto-id="drive-link-role-btn"><span>${roleLabel(item.linkRole)}</span>${icon("chevronDown", "ico-xs")}</button>
        </div>` : ""}

        <button type="button" class="drv-outline-pill" style="margin-top:0.25rem;gap:0.375rem" data-act="drive-copy-link" data-id="${esc(item.id)}" data-proto-id="drive-share-copy-link-btn">${icon("link", "ico-xs")} Copy link</button>
      </div>
    </div>
    ${menuSheet}
  </div>`;
}

function renderMovePicker(S) {
  const mp = S.drive.movePicker;
  if (!mp) return "";
  const curId = mp.stack.length ? mp.stack[mp.stack.length - 1] : (mp.tab === "sharedDrives" ? "sharedDrives" : "root");
  const curFolder = curId === "root" ? null : getItem(S, curId);
  const title = curFolder ? curFolder.name : (mp.tab === "sharedDrives" ? "Shared drives" : "My Drive");
  const folders = S.drive.items.filter((i) => !i.trashed && (i.kind === "folder" || i.kind === "sharedDrive") && i.parentId === curId && !mp.ids.includes(i.id) && !i.shortcutTargetId);
  const isShortcut = mp.mode === "shortcut";

  return `<div class="drv-fs" data-proto-id="drive-move-picker">
    <header class="drv-appbar">
      <button type="button" class="drv-icon-btn" data-act="${mp.stack.length ? "drive-move-up" : "drive-move-cancel"}" aria-label="Back">${icon("arrowLeft")}</button>
      <h2 class="drv-appbar-title" style="font-size:1.125rem">${esc(title)}</h2>
      <button type="button" class="drv-icon-btn" data-act="drive-new-folder-open" data-in-move="1" aria-label="New folder" data-proto-id="drive-move-new-folder">${icon("folderPlus", "ico-sm")}</button>
    </header>
    ${mp.stack.length === 0 ? `<div class="drv-subtabs">
      <button type="button" class="drv-subtab${mp.tab === "myDrive" ? " active" : ""}" data-act="drive-move-tab" data-tab="myDrive">My Drive</button>
      <button type="button" class="drv-subtab${mp.tab === "sharedDrives" ? " active" : ""}" data-act="drive-move-tab" data-tab="sharedDrives">Shared drives</button>
    </div>` : ""}
    <div class="drv-scroll" style="padding-bottom:1rem">
      ${folders.length === 0
        ? `<div class="drv-empty">${icon("gfolder", "ico-xl")}<strong>No subfolders</strong></div>`
        : folders.map((f) => `<button type="button" class="drv-sheet-row" data-act="drive-move-enter" data-id="${esc(f.id)}" data-proto-id="drive-move-folder-${esc(f.id)}">${icon(fileIconName(f), "ico-sm")}<span style="flex:1">${esc(f.name)}</span>${icon("chevronRight", "ico-xs")}</button>`).join("")}
    </div>
    <div class="drv-move-footer">
      <button type="button" class="drv-text-btn" data-act="drive-move-cancel">Cancel</button>
      <button type="button" class="drv-filled-btn" data-act="drive-move-confirm"${curId === "sharedDrives" ? " disabled" : ""} data-proto-id="drive-move-here-btn">${isShortcut ? "Add here" : "Move here"}</button>
    </div>
  </div>`;
}

/* Single Scrolling Details & Activity Page (Official Mobile Layout — No Tabs) */
function renderDetailsScreen(S) {
  const id = S.drive.detailsFileId;
  if (!id) return "";
  const item = getItem(S, id);
  if (!item) return "";
  const parent = item.parentId === "root" ? "My Drive" : (getItem(S, item.parentId)?.name || "Shared with me");

  return `<div class="drv-fs" data-proto-id="drive-details-screen">
    <header class="drv-appbar">
      <button type="button" class="drv-icon-btn" data-act="drive-close-details" aria-label="Back" data-proto-id="drive-details-back">${icon("arrowLeft")}</button>
      <h2 class="drv-appbar-title" style="font-size:1.125rem">${esc(item.name)}</h2>
    </header>
    <div class="drv-scroll" style="padding-bottom:2rem">
      <div class="drv-form-pad">
        <div style="height:8.5rem;border-radius:12px;overflow:hidden;border:1px solid var(--drv-border)">${renderFileThumbnail(item)}</div>
        <div>
          <div class="drv-detail-k" style="margin-bottom:0.375rem">Who has access</div>
          <div style="display:flex;align-items:center;gap:0.375rem;flex-wrap:wrap">
            ${(item.collaborators || []).map((c) => svgAvatar(initialsOf(c.name), c.hue || 210)).join("")}
            <button type="button" class="drv-text-btn" data-act="drive-open-manage" data-id="${esc(item.id)}" data-proto-id="drive-details-manage-btn">Manage access</button>
          </div>
        </div>
        <div class="drv-drawer-divider" style="margin:0.25rem 0"></div>
        <div style="font-size:0.8125rem;font-weight:600;color:var(--drv-muted)">File details</div>
        <div class="drv-detail-kv"><span class="drv-detail-k">Type</span><span class="drv-detail-v">${esc(kindLabel(item.kind))}</span></div>
        <div class="drv-detail-kv"><span class="drv-detail-k">Size</span><span class="drv-detail-v">${esc(fmtBytes(item.bytes))}</span></div>
        <div class="drv-detail-kv"><span class="drv-detail-k">Storage used</span><span class="drv-detail-v">${esc(fmtBytes(item.bytes))}</span></div>
        <div class="drv-detail-kv"><span class="drv-detail-k">Location</span><span class="drv-detail-v">${esc(parent)}</span></div>
        <div class="drv-detail-kv"><span class="drv-detail-k">Owner</span><span class="drv-detail-v">${esc(item.owner)}</span></div>
        <div class="drv-detail-kv"><span class="drv-detail-k">Modified</span><span class="drv-detail-v">${esc(item.modifiedLabel)}</span></div>
        <div class="drv-detail-kv"><span class="drv-detail-k">Opened</span><span class="drv-detail-v">${esc(item.openedLabel || item.modifiedLabel)}</span></div>
        <div class="drv-detail-kv"><span class="drv-detail-k">Created</span><span class="drv-detail-v">${esc(item.createdLabel || "Dec 1, 2026")}</span></div>
        <div class="drv-detail-kv">
          <label for="drv-details-desc" class="drv-detail-k" style="margin-bottom:0.25rem">Description</label>
          <input id="drv-details-desc" class="drv-input" style="min-height:2.375rem;font-size:0.875rem" placeholder="Add a description" value="${esc(item.description || "")}" data-input="drive-details-desc" data-proto-id="drive-details-desc-input" />
        </div>
        <div class="drv-drawer-divider" style="margin:0.25rem 0"></div>
        <div style="font-size:0.8125rem;font-weight:600;color:var(--drv-muted)" data-proto-id="drive-details-activity-section">Activity</div>
        ${(item.activity || []).length === 0
          ? `<div style="color:var(--drv-muted);font-size:0.875rem">No recent activity</div>`
          : item.activity.map((a) => `<div class="drv-activity-card"><div class="drv-activity-summary"><strong>${esc(a.actor)}</strong> ${esc(a.text)}</div><div class="drv-activity-time">${esc(a.time)}</div></div>`).join("")}
      </div>
    </div>
  </div>`;
}

/* ============================================================================
   Navigation Drawer, M3 Expressive FAB Menu, Official Account Sheet & Overflow
   ============================================================================ */
function renderDriveDrawer(S) {
  const D = S.drive;
  if (!D.drawerOpen) return "";
  const pct = Math.round((D.storage.usedGb / D.storage.totalGb) * 100);
  const navItem = (id, ico, label) => `<button type="button" class="drv-drawer-item${D.drawerSection === id ? " active" : ""}" data-act="drive-drawer-nav" data-section="${id}" data-proto-id="drive-drawer-${id}">
    ${icon(ico, "ico-sm")}<span>${esc(label)}</span>
  </button>`;

  return `<div class="drv-drawer-scrim" data-act="drive-drawer-close" data-proto-id="drive-drawer-scrim">
    <nav class="drv-drawer" aria-label="Drive navigation" data-stop="1" data-proto-id="drive-drawer">
      <div class="drv-drawer-head">
        ${icon("drive")}
        <span class="drv-drawer-brand">Google Drive</span>
      </div>
      ${navItem("recent", "clock", "Recent")}
      ${navItem("offline", "offlinePin", "Offline")}
      ${navItem("trash", "trash", "Trash")}
      ${navItem("settings", "settings", "Settings")}
      <div class="drv-drawer-divider"></div>
      <button type="button" class="drv-storage-block" data-act="drive-drawer-nav" data-section="storage" data-proto-id="drive-drawer-storage">
        <div style="display:flex;align-items:center;gap:0.875rem;font-size:0.90625rem;font-weight:500">${icon("cloud", "ico-sm")}<span>Storage</span></div>
        <div class="drv-storage-bar"><div class="drv-storage-fill" style="width:${pct}%"></div></div>
        <div class="drv-storage-caption">${D.storage.usedGb.toFixed(1)} GB of ${D.storage.totalGb} GB used</div>
      </button>
    </nav>
  </div>`;
}

/** M3 Expressive FAB Menu: right-aligned vertical stack of tonal pills, + morphs to × */
function renderCreateFabMenu(S) {
  if (!S.drive.createMenuOpen) return "";
  const items = [
    ["folder", "gfolder", "Folder"],
    ["upload", "upload", "Upload"],
    ["scan", "scan", "Scan"],
    ["gdoc", "gdoc", "Google Docs"],
    ["gsheet", "gsheet", "Google Sheets"],
    ["gslide", "gslide", "Google Slides"],
  ];
  return `<div class="drv-fab-scrim" data-act="drive-create-close" data-proto-id="drive-create-scrim">
    <div class="drv-fab-menu" role="menu" aria-label="Create new" data-stop="1" data-proto-id="drive-create-menu">
      ${items.map(([kind, ic, lbl]) => `<button type="button" role="menuitem" class="drv-fab-pill" data-act="drive-create-pick" data-kind="${kind}" data-proto-id="drive-create-${kind}">
        ${icon(ic)}<span>${esc(lbl)}</span>
      </button>`).join("")}
    </div>
    <button type="button" class="drv-fab-close" data-act="drive-create-close" aria-label="Close create menu" data-proto-id="drive-fab-close">${icon("x")}</button>
  </div>`;
}

function renderUploadSheet(S) {
  if (!S.drive.uploadSheetOpen) return "";
  const picks = [
    { name: "EVT-Test-Log.pdf", kind: "gpdf", bytes: 1420000 },
    { name: "Studio-Whiteboard.png", kind: "gimage", bytes: 2850000 },
    { name: "Hardware-Briefing.md", kind: "gtext", bytes: 6400 },
  ];
  return `<div class="drv-sheet-scrim" data-act="drive-upload-close" data-proto-id="drive-upload-scrim">
    <div class="drv-sheet" role="dialog" aria-label="Upload file" data-stop="1" data-proto-id="drive-upload-sheet">
      <div class="drv-sheet-handle"></div>
      <h2 class="drv-sheet-title">Upload from device</h2>
      ${picks.map((p, i) => `<button type="button" class="drv-sheet-row" data-act="drive-upload-start" data-name="${esc(p.name)}" data-kind="${p.kind}" data-bytes="${p.bytes}" data-proto-id="drive-upload-pick-${i}">
        ${icon(p.kind, "ico-sm")}
        <span style="flex:1">${esc(p.name)}</span>
        <span style="font-size:0.75rem;color:var(--drv-muted)">${fmtBytes(p.bytes)}</span>
      </button>`).join("")}
    </div>
  </div>`;
}

function renderSortSheet(S) {
  const D = S.drive;
  if (!D.sortSheetOpen) return "";
  return `<div class="drv-sheet-scrim" data-act="drive-sort-close" data-proto-id="drive-sort-scrim">
    <div class="drv-sheet" role="dialog" aria-label="Sort by" data-stop="1" data-proto-id="drive-sort-sheet">
      <div class="drv-sheet-handle"></div>
      <h2 class="drv-sheet-title">Sort by</h2>
      ${SORT_OPTIONS.map(([key, label]) => {
        const act = D.sortBy === key;
        return `<button type="button" class="drv-sheet-row${act ? " active" : ""}" data-act="drive-sort-set" data-sort="${key}" data-proto-id="drive-sort-opt-${key}">
          <span style="width:1.25rem;display:inline-flex">${act ? icon(D.sortAsc ? "arrowUp" : "arrowDown", "ico-sm") : ""}</span>
          <span>${esc(label)}</span>
        </button>`;
      }).join("")}
    </div>
  </div>`;
}

function renderActionSheet(S) {
  const D = S.drive;
  if (!D.actionFileId) return "";
  const item = getItem(S, D.actionFileId);
  if (!item) return "";
  const isFolder = item.kind === "folder" || item.kind === "sharedDrive";
  const isWorkspace = item.kind === "gdoc" || item.kind === "gsheet" || item.kind === "gslide";

  if (S.scenario === "offline" && item.offline) {
    return `<div class="drv-sheet-scrim" data-act="drive-close-actions" data-proto-id="drive-actions-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Offline copy" data-stop="1">
        <div class="drv-file-name">${esc(item.name)}</div>
        <button type="button" class="drv-sheet-row" data-act="drive-toggle-offline" data-id="${esc(item.id)}" data-visit="${D.pinVisit}" data-proto-id="drive-remove-offline">Remove offline copy</button>
      </div>
    </div>`;
  }
  if (item.trashed) {
    return `<div class="drv-sheet-scrim" data-act="drive-close-actions" data-proto-id="drive-actions-scrim">
      <div class="drv-sheet" role="dialog" aria-label="Trash actions" data-stop="1" data-proto-id="drive-trash-actions-sheet">
        <div class="drv-sheet-handle"></div>
        <div class="drv-sheet-file-head">
          ${icon(fileIconName(item))}
          <div style="min-width:0;flex:1">
            <div class="drv-sheet-file-name">${esc(item.name)}</div>
            <div class="drv-sheet-file-sub">Deletes forever in ${item.trashedDaysLeft || 30} days</div>
          </div>
        </div>
        <button type="button" class="drv-sheet-row" data-act="drive-restore-item" data-id="${esc(item.id)}" data-proto-id="drive-act-restore">${icon("restore", "ico-sm")}<span>Restore</span></button>
        <button type="button" class="drv-sheet-row danger" data-act="drive-ask-delete-forever" data-id="${esc(item.id)}" data-proto-id="drive-act-delete-forever">${icon("trash", "ico-sm")}<span>Delete forever</span></button>
      </div>
    </div>`;
  }

  return `<div class="drv-sheet-scrim" data-act="drive-close-actions" data-proto-id="drive-actions-scrim">
    <div class="drv-sheet" role="dialog" aria-label="Actions for ${esc(item.name)}" data-stop="1" data-proto-id="drive-actions-sheet">
      <div class="drv-sheet-handle"></div>
      <div class="drv-sheet-file-head">
        ${icon(fileIconName(item))}
        <div style="min-width:0;flex:1">
          <div class="drv-sheet-file-name">${esc(item.name)}</div>
          <div class="drv-sheet-file-sub">${esc(kindLabel(item.kind))}${item.bytes ? ` · ${fmtBytes(item.bytes)}` : ""}</div>
        </div>
      </div>
      <button type="button" class="drv-sheet-row" data-act="drive-open-share" data-id="${esc(item.id)}" data-proto-id="drive-act-share">${icon("userPlus", "ico-sm")}<span>Share</span></button>
      <button type="button" class="drv-sheet-row" data-act="drive-open-manage" data-id="${esc(item.id)}" data-proto-id="drive-act-manage">${icon("users", "ico-sm")}<span>Manage access</span></button>
      <button type="button" class="drv-sheet-row" data-act="drive-toggle-star" data-id="${esc(item.id)}" data-proto-id="drive-act-star">${icon(item.starred ? "starFilled" : "star", "ico-sm")}<span>${item.starred ? "Remove from Starred" : "Add to Starred"}</span></button>
      ${!isFolder ? `<div class="drv-sheet-row" data-proto-id="drive-act-offline">
        ${icon("offlinePin", "ico-sm")}
        <span style="flex:1">Make available offline</span>
        ${ui.switchEl({ checked: item.offline, ariaLabel: "Make available offline", act: "drive-toggle-offline", attrs: { "data-id": item.id, "data-visit": D.pinVisit }, id: "drive-act-offline-switch" })}
      </div>` : ""}
      <button type="button" class="drv-sheet-row" data-act="drive-copy-link" data-id="${esc(item.id)}" data-proto-id="drive-act-copylink">${icon("link", "ico-sm")}<span>Copy link</span></button>
      ${!isFolder ? `<button type="button" class="drv-sheet-row" data-act="drive-make-copy" data-id="${esc(item.id)}" data-proto-id="drive-act-copy">${icon("copy", "ico-sm")}<span>Make a copy</span></button>` : ""}
      ${!isFolder ? `<button type="button" class="drv-sheet-row" data-act="drive-send-copy" data-id="${esc(item.id)}" data-proto-id="drive-act-send-copy">${icon("share", "ico-sm")}<span>Send a copy</span></button>` : ""}
      ${!isFolder ? `<button type="button" class="drv-sheet-row" data-act="${isWorkspace ? "drive-open-export" : "drive-download"}" data-id="${esc(item.id)}" data-proto-id="drive-act-download">${icon("download", "ico-sm")}<span>${isWorkspace ? "Export / Save as" : "Download"}</span></button>` : ""}
      <button type="button" class="drv-sheet-row" data-act="drive-open-rename" data-id="${esc(item.id)}" data-proto-id="drive-act-rename">${icon("pencil", "ico-sm")}<span>Rename</span></button>
      <button type="button" class="drv-sheet-row" data-act="drive-open-shortcut" data-id="${esc(item.id)}" data-proto-id="drive-act-shortcut">${icon("shortcut", "ico-sm")}<span>Add shortcut to Drive</span></button>
      <button type="button" class="drv-sheet-row" data-act="drive-open-move" data-ids="${esc(item.id)}" data-proto-id="drive-act-move">${icon("driveMove", "ico-sm")}<span>Move</span></button>
      <button type="button" class="drv-sheet-row" data-act="drive-open-details" data-id="${esc(item.id)}" data-proto-id="drive-act-details">${icon("info", "ico-sm")}<span>Details &amp; activity</span></button>
      ${!isFolder ? `<button type="button" class="drv-sheet-row" data-act="drive-print-item" data-id="${esc(item.id)}" data-proto-id="drive-act-print">${icon("printer", "ico-sm")}<span>Print</span></button>` : ""}
      ${D.actionFromSuggested ? `<button type="button" class="drv-sheet-row" data-act="drive-dismiss-suggested" data-id="${esc(item.id)}" data-proto-id="drive-act-not-helpful">${icon("eyeOff", "ico-sm")}<span>Not a helpful suggestion</span></button>` : ""}
      <button type="button" class="drv-sheet-row danger" data-act="drive-remove-item" data-id="${esc(item.id)}" data-proto-id="drive-act-trash">${icon("trash", "ico-sm")}<span>Move to trash</span></button>
    </div>
  </div>`;
}

function renderDialogs(S) {
  const D = S.drive;
  const parts = [];

  if (D.renameDialog) {
    parts.push(`<div class="drv-dialog-scrim" data-act="drive-rename-cancel" data-proto-id="drive-rename-scrim">
      <div class="drv-dialog" role="dialog" aria-modal="true" aria-label="Rename" data-stop="1" data-proto-id="drive-rename-dialog">
        <h2>Rename</h2>
        <input class="drv-input" value="${esc(D.renameDialog.draft)}" data-input="drive-rename-draft" data-enter="drive-rename-confirm" data-proto-id="drive-rename-input" aria-label="New name" />
        <div class="drv-dialog-actions">
          <button type="button" class="drv-text-btn" data-act="drive-rename-cancel">Cancel</button>
          <button type="button" class="drv-text-btn" data-act="drive-rename-confirm" data-proto-id="drive-rename-ok">Rename</button>
        </div>
      </div>
    </div>`);
  }

  if (D.newFolderDialog) {
    parts.push(`<div class="drv-dialog-scrim" data-act="drive-new-folder-cancel" data-proto-id="drive-newfolder-scrim">
      <div class="drv-dialog" role="dialog" aria-modal="true" aria-label="New folder" data-stop="1" data-proto-id="drive-newfolder-dialog">
        <h2>New folder</h2>
        <input class="drv-input" value="${esc(D.newFolderDialog.draft)}" data-input="drive-newfolder-draft" data-enter="drive-newfolder-confirm" data-proto-id="drive-newfolder-input" aria-label="Folder name" />
        <div class="drv-dialog-actions">
          <button type="button" class="drv-text-btn" data-act="drive-new-folder-cancel">Cancel</button>
          <button type="button" class="drv-text-btn" data-act="drive-newfolder-confirm" data-proto-id="drive-newfolder-ok">Create</button>
        </div>
      </div>
    </div>`);
  }

  if (D.exportSheet) {
    const it = getItem(S, D.exportSheet.id);
    if (it) {
      const fmts = it.kind === "gdoc"
        ? [["docx", "Word (.docx)"], ["pdf", "PDF Document (.pdf)"], ["txt", "Plain Text (.txt)"], ["md", "Markdown (.md)"]]
        : it.kind === "gsheet"
          ? [["xlsx", "Microsoft Excel (.xlsx)"], ["csv", "Comma-separated values (.csv)"], ["pdf", "PDF Document (.pdf)"]]
          : [["pptx", "PowerPoint (.pptx)"], ["pdf", "PDF Document (.pdf)"]];
      parts.push(`<div class="drv-sheet-scrim" data-act="drive-close-export" data-proto-id="drive-export-scrim">
        <div class="drv-sheet" role="dialog" aria-label="Export file" data-stop="1" data-proto-id="drive-export-sheet">
          <div class="drv-sheet-handle"></div>
          <h2 class="drv-sheet-title">Save as</h2>
          ${fmts.map(([ext, label]) => `<button type="button" class="drv-sheet-row" data-act="drive-export-pick" data-ext="${ext}" data-proto-id="drive-export-${ext}">${icon("download", "ico-sm")}<span>${esc(label)}</span></button>`).join("")}
        </div>
      </div>`);
    }
  }

  if (D.deleteForeverId) {
    const it = getItem(S, D.deleteForeverId);
    if (it) {
      parts.push(`<div class="drv-dialog-scrim" data-act="drive-delete-forever-cancel" data-proto-id="drive-delforever-scrim">
        <div class="drv-dialog" role="dialog" aria-modal="true" aria-label="Delete forever?" data-stop="1" data-proto-id="drive-delforever-dialog">
          <h2>Delete forever?</h2>
          <p>"${esc(it.name)}" will be deleted forever and you won't be able to restore it.</p>
          <div class="drv-dialog-actions">
            <button type="button" class="drv-text-btn" data-act="drive-delete-forever-cancel">Cancel</button>
            <button type="button" class="drv-text-btn danger" data-act="drive-delete-forever-confirm" data-proto-id="drive-delforever-ok">Delete forever</button>
          </div>
        </div>
      </div>`);
    }
  }

  // Official Account Switcher Sheet (× close in header, active card + Manage account pill, Read-only tag ONLY on limited grants)
  if (D.accountSheetOpen) {
    const accs = getAccounts(S);
    const active = activeAccount(S);
    const others = accs.filter((a) => a.id !== active.id);
    parts.push(`<div class="drv-sheet-scrim" data-act="drive-account-close" data-proto-id="drive-account-scrim">
      <div class="drv-sheet" role="dialog" aria-modal="true" aria-label="Accounts" data-stop="1" data-proto-id="drive-account-sheet">
        <div class="drv-acc-head">
          <button type="button" class="drv-icon-btn" data-act="drive-account-close" aria-label="Close accounts" data-proto-id="drive-account-close">${icon("x", "ico-sm")}</button>
          <span style="flex:1;text-align:center;font-weight:600;font-size:0.9375rem;padding-right:2.75rem">Google</span>
        </div>
        <div class="drv-acc-card" data-proto-id="drive-acc-active-card">
          <div class="drv-acc-active-row">
            ${svgAvatar(initialsOf(active.name), active.hue)}
            <div style="flex:1;min-width:0">
              <div class="truncate" style="font-size:0.9375rem;font-weight:600">${esc(active.name)}</div>
              <div class="truncate" style="font-size:0.78125rem;color:var(--drv-muted)">${esc(active.email)}</div>
            </div>
            ${active.readOnly ? `<span class="drv-readonly-tag">Read-only</span>` : ""}
          </div>
          <button type="button" class="drv-outline-pill" data-act="drive-open-alpha-account" data-proto-id="drive-manage-account-btn">Manage account</button>
        </div>
        ${others.map((a) => `<button type="button" class="drv-sheet-row" style="min-height:3.625rem" data-act="drive-account-pick" data-id="${a.id}" data-proto-id="drive-acc-${a.id}">
          ${svgAvatar(initialsOf(a.name), a.hue)}
          <span style="flex:1;min-width:0;display:flex;flex-direction:column">
            <span class="truncate" style="font-size:0.875rem;font-weight:500">${esc(a.name)}</span>
            <span class="truncate" style="font-size:0.75rem;color:var(--drv-muted)">${esc(a.email)}</span>
          </span>
          ${a.readOnly ? `<span class="drv-readonly-tag">Read-only</span>` : ""}
        </button>`).join("")}
        <button type="button" class="drv-sheet-row" data-act="drive-open-alpha-account" data-proto-id="drive-add-another-account">
          ${icon("userPlus", "ico-sm")}<span>Add another account</span>
        </button>
      </div>
    </div>`);
  }

  if (D.multiMoreOpen) {
    parts.push(`<div class="drv-sheet-scrim" data-act="drive-multi-more-close">
      <div class="drv-sheet" role="dialog" aria-label="Selection actions" data-stop="1" data-proto-id="drive-multi-more-sheet">
        <div class="drv-sheet-handle"></div>
        <button type="button" class="drv-sheet-row" data-act="drive-select-all" data-proto-id="drive-sel-all">${icon("checkCircle", "ico-sm")}<span>Select all</span></button>
        ${D.drawerSection !== "trash" ? `
          <button type="button" class="drv-sheet-row" data-act="drive-multi-download" data-proto-id="drive-sel-download">${icon("download", "ico-sm")}<span>Download</span></button>
          <button type="button" class="drv-sheet-row" data-act="drive-multi-offline">${icon("offlinePin", "ico-sm")}<span>Make available offline</span></button>
          <button type="button" class="drv-sheet-row" data-act="drive-multi-copylink">${icon("link", "ico-sm")}<span>Copy link</span></button>
        ` : ""}
      </div>
    </div>`);
  }

  if (D.agentShareApproval) {
    const ap = D.agentShareApproval;
    parts.push(`<div class="drv-dialog-scrim" data-act="drive-agent-share-decline" data-proto-id="drive-agent-share-scrim">
      <div class="drv-dialog" role="dialog" aria-modal="true" aria-label="Approve Drive share" data-stop="1" data-proto-id="drive-agent-share-dialog">
        <h2>Share from Ask Alpha?</h2>
        <p>Share <strong>${esc(ap.fileName)}</strong> with <strong>${esc(ap.email)}</strong> as ${esc(ap.role)}.</p>
        <div class="drv-dialog-actions">
          <button type="button" class="drv-text-btn" data-act="drive-agent-share-decline" data-proto-id="drive-agent-share-decline">Decline</button>
          <button type="button" class="drv-filled-btn" data-act="drive-agent-share-approve" data-proto-id="drive-agent-share-approve">Approve &amp; share</button>
        </div>
      </div>
    </div>`);
  }

  return parts.join("");
}

/* ============================================================================
   Main Drive View Renderer
   ============================================================================ */
function renderDriveView(S) {
  const D = S.drive;
  const signedOut = S.scenario === "signed-out";
  const isLoading = S.scenario === "loading";
  const isOffline = S.scenario === "offline";
  const isEmpty = S.scenario === "empty";
  const acc = activeAccount(S);

  if (signedOut) {
    return `<div class="view-layer" data-proto-id="view-drive">
      <div class="drive-root">
        <h1 class="sr-only">Google Drive</h1>
        <div class="drv-empty" data-proto-id="drive-signed-out">
          ${icon("drive", "ico-xl")}
          <strong>Connect Google Drive</strong>
          <span>Use your connected Google account to browse, open, and edit Drive files.</span>
          <div style="display:flex;gap:0.5rem;margin-top:0.5rem;flex-wrap:wrap;justify-content:center">
            <button type="button" class="drv-filled-btn" data-act="drive-open-alpha-account" data-proto-id="drive-sign-in-btn">Open Settings</button>
            <button type="button" class="drv-outlined-btn" data-act="drive-check-accounts" data-proto-id="drive-check-accounts-btn">Check accounts</button>
          </div>
        </div>
      </div>
    </div>`;
  }

  // Skip root chrome when any full-screen overlay is active -> 0 duplicate data-proto-id anchors
  const fsActive = Boolean(D.detailsFileId || D.movePicker || D.shareScreen || D.openFileId || D.searchOpen);
  if (fsActive) {
    let fsHtml = "";
    if (D.detailsFileId) fsHtml = renderDetailsScreen(S);
    else if (D.movePicker) fsHtml = renderMovePicker(S);
    else if (D.shareScreen) fsHtml = renderShareScreen(S);
    else if (D.openFileId) fsHtml = renderActiveViewer(S);
    else if (D.searchOpen) fsHtml = renderSearchView(S);

    return `<div class="view-layer" data-proto-id="view-drive">
      <div class="drive-root" data-proto-id="drive-root">
        <h1 class="sr-only">Google Drive</h1>
        ${fsHtml}
        ${renderActionSheet(S)}
        ${renderDialogs(S)}
      </div>
    </div>`;
  }

  const inSubfolder = D.tab === "files" && D.folderStack.length > 0 && !D.drawerSection;
  const curFolder = inSubfolder ? getItem(S, D.folderStack[D.folderStack.length - 1]) : null;
  const drawerTitles = { recent: "Recent", offline: "Offline", trash: "Trash", settings: "Settings", storage: "Storage" };

  let topBarHtml = "";
  if (D.selecting && D.drawerSection === "trash") {
    topBarHtml = `<header class="drv-appbar contextual" data-proto-id="drive-trash-multiselect-bar">
      <button type="button" class="drv-icon-btn" data-act="drive-exit-select" aria-label="Exit selection" data-proto-id="drive-sel-close">${icon("x")}</button>
      <h2 class="drv-appbar-title" style="font-size:1.125rem">${D.selectedIds.length}</h2>
      <button type="button" class="drv-icon-btn" data-act="drive-multi-restore" aria-label="Restore selected" data-proto-id="drive-sel-restore">${icon("restore", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" style="color:var(--drv-danger)" data-act="drive-multi-delete-forever" aria-label="Delete forever" data-proto-id="drive-sel-delforever">${icon("trash", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-multi-more-open" aria-label="More selection options" data-proto-id="drive-sel-more">${icon("moreVertical", "ico-sm")}</button>
    </header>`;
  } else if (D.selecting) {
    // Official multi-select bar: ×, count, Share, Star, Move, Trash, ⋮ (Select all & Download inside ⋮)
    topBarHtml = `<header class="drv-appbar contextual" data-proto-id="drive-multiselect-bar">
      <button type="button" class="drv-icon-btn" data-act="drive-exit-select" aria-label="Exit selection" data-proto-id="drive-sel-close">${icon("x")}</button>
      <h2 class="drv-appbar-title" style="font-size:1.125rem">${D.selectedIds.length}</h2>
      <button type="button" class="drv-icon-btn" data-act="drive-multi-share" aria-label="Share" data-proto-id="drive-sel-share">${icon("userPlus", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-multi-star" aria-label="Star" data-proto-id="drive-sel-star">${icon("star", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-multi-move" aria-label="Move" data-proto-id="drive-sel-move">${icon("driveMove", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-multi-trash" aria-label="Move to trash" data-proto-id="drive-sel-trash">${icon("trash", "ico-sm")}</button>
      <button type="button" class="drv-icon-btn" data-act="drive-multi-more-open" aria-label="More selection options" data-proto-id="drive-sel-more">${icon("moreVertical", "ico-sm")}</button>
    </header>`;
  } else if (D.drawerSection) {
    topBarHtml = `<header class="drv-appbar" data-proto-id="drive-drawer-section-bar">
      <button type="button" class="drv-icon-btn" data-act="drive-drawer-section-back" aria-label="Back" data-proto-id="drive-section-back">${icon("arrowLeft")}</button>
      <h2 class="drv-appbar-title">${esc(drawerTitles[D.drawerSection] || "Drive")}</h2>
      ${!isOffline && D.drawerSection !== "settings" && D.drawerSection !== "storage"
        ? `<button type="button" class="drv-icon-btn" data-act="drive-open-search" aria-label="Search in Drive">${icon("search", "ico-sm")}</button>`
        : ""}
    </header>`;
  } else if (inSubfolder) {
    topBarHtml = `<header class="drv-appbar" data-proto-id="drive-folder-bar">
      <button type="button" class="drv-icon-btn" data-act="drive-folder-up" aria-label="Back" data-proto-id="drive-folder-back">${icon("arrowLeft")}</button>
      <h2 class="drv-appbar-title">${esc(curFolder ? curFolder.name : "Folder")}</h2>
      ${isOffline ? "" : `<button type="button" class="drv-icon-btn" data-act="drive-open-search" aria-label="Search in Drive">${icon("search", "ico-sm")}</button>`}
      <button type="button" class="drv-icon-btn" data-act="drive-open-actions" data-id="${esc(curFolder.id)}" aria-label="Folder options">${icon("moreVertical", "ico-sm")}</button>
    </header>`;
  } else {
    // M3 Expressive Top Bar: [☰] and [Avatar] sit OUTSIDE the thicker "Search in Drive" pill
    topBarHtml = `<div class="drv-top-wrap" data-proto-id="drive-search-pill-wrap">
      <button type="button" class="drv-icon-btn" data-act="drive-drawer-open" aria-label="Open navigation drawer" data-proto-id="drive-hamburger">${icon("menu", "ico-sm")}</button>
      <div class="drv-search-pill" data-proto-id="drive-search-pill">
        <button type="button" class="drv-search-trigger" data-act="drive-open-search" data-proto-id="drive-search-trigger"${isOffline ? " disabled" : ""}>Search in Drive</button>
      </div>
      <button type="button" class="drv-avatar-btn" data-act="drive-account-open" aria-label="Switch Google account (${esc(acc.name)})" data-proto-id="drive-account-avatar">
        ${svgAvatar(initialsOf(acc.name), acc.hue)}
      </button>
    </div>`;
  }

  let subHeaderHtml = "";
  let bodyHtml = "";
  const visibleItems = getVisibleItems(S);
  const sortLabel = SORT_OPTIONS.find((x) => x[0] === D.sortBy)?.[1] || "Name";

  // Connected M3 Expressive Segmented List | Grid Button Group
  const sortBarHtml = `<div class="drv-sort-bar" data-proto-id="drive-sort-bar">
    <button type="button" class="drv-sort-btn" data-act="drive-sort-open" data-proto-id="drive-sort-btn">
      <span>${esc(sortLabel)}</span>
      ${icon(D.sortAsc ? "arrowUp" : "arrowDown", "ico-xs")}
    </button>
    <div class="drv-view-seg" role="group" aria-label="Layout" data-proto-id="drive-view-toggle">
      <button type="button" class="drv-view-seg-btn${D.viewMode === "list" ? " active" : ""}" data-act="drive-set-view" data-mode="list" aria-pressed="${D.viewMode === "list"}" aria-label="List view" data-proto-id="drive-view-list">${icon("list", "ico-xs")}</button>
      <button type="button" class="drv-view-seg-btn${D.viewMode === "grid" ? " active" : ""}" data-act="drive-set-view" data-mode="grid" aria-pressed="${D.viewMode === "grid"}" aria-label="Grid view" data-proto-id="drive-view-grid">${icon("grid", "ico-xs")}</button>
    </div>
  </div>`;

  if (isLoading) {
    bodyHtml = ui.loadingSkeleton({ rows: 6, id: "drive-loading" });
  } else if (D.drawerSection === "settings") {
    bodyHtml = `<div class="drv-form-pad" data-proto-id="drive-settings-body">
      <div style="display:flex;align-items:center;justify-content:space-between;padding:0.25rem 0">
        <div>
          <div style="font-size:0.9375rem;font-weight:500">Transfer files only over Wi-Fi</div>
          <div style="font-size:0.78125rem;color:var(--drv-muted)">Uploading and updating files pauses on cellular</div>
        </div>
        ${ui.switchEl({ checked: D.settings.wifiOnly, ariaLabel: "Transfer files only over Wi-Fi", act: "drive-settings-wifi", id: "drive-settings-wifi" })}
      </div>
      <div class="drv-drawer-divider" style="margin:0"></div>
      <button type="button" class="drv-sheet-row" style="padding:0" data-act="drive-settings-clear-cache" data-visit="${D.pinVisit}" data-proto-id="drive-settings-cache">
        <div style="flex:1">
          <div style="font-size:0.9375rem;font-weight:500">Clear cache</div>
          <div style="font-size:0.78125rem;color:var(--drv-muted)">${Math.round(D.items.reduce((sum, item) => sum + (item.offline ? item.bytes || 0 : 0), 0) / 1048576 * 10) / 10} MB cached locally</div>
        </div>
      </button>
      <div class="drv-drawer-divider" style="margin:0"></div>
      <button type="button" class="drv-sheet-row" style="padding:0" data-act="drive-open-alpha-account" data-proto-id="drive-settings-google-account">
        <div style="flex:1">
          <div style="font-size:0.9375rem;font-weight:500">Connected Google account</div>
          <div style="font-size:0.78125rem;color:var(--drv-muted)">${esc(acc.email)}${acc.readOnly ? " · Read-only" : ""}</div>
        </div>
        ${icon("chevronRight", "ico-xs")}
      </button>
    </div>`;
  } else if (isOffline && D.drawerSection !== "offline") {
    bodyHtml = `<div class="drv-empty">
      ${icon("wifiOff", "ico-xl")}<strong>You’re offline</strong>
      <span>Reconnect to browse Drive, or open files pinned on this device.</span>
      <button type="button" class="drv-filled-btn" data-act="drive-drawer-nav" data-section="offline" data-proto-id="drive-offline-open">View Offline files</button>
    </div>`;
  } else if (D.drawerSection === "storage") {
    const pct = Math.round((D.storage.usedGb / D.storage.totalGb) * 100);
    bodyHtml = `<div data-proto-id="drive-storage-view">
      <div class="drv-form-pad">
        <div style="font-size:1.5rem;font-weight:600">${D.storage.usedGb.toFixed(1)} GB <span style="font-size:0.9375rem;font-weight:400;color:var(--drv-muted)">of ${D.storage.totalGb} GB used</span></div>
        <div class="drv-storage-bar" style="height:0.5rem"><div class="drv-storage-fill" style="width:${pct}%"></div></div>
      </div>
      <div class="drv-grid-section-label">Largest files</div>
      ${visibleItems.length ? renderFilesCollection(S, visibleItems, { forceList: true, idPrefix: "storage-" }) : `<div class="drv-empty">${icon("cloud", "ico-xl")}<strong>No files using storage</strong></div>`}
    </div>`;
  } else if (D.drawerSection === "recent") {
    bodyHtml = visibleItems.length ? renderFilesCollection(S, visibleItems, { reasonSub: true }) : `<div class="drv-empty">${icon("clock", "ico-xl")}<strong>No recent files</strong></div>`;
  } else if (D.drawerSection === "offline") {
    bodyHtml = visibleItems.length ? renderFilesCollection(S, visibleItems) : `<div class="drv-empty">${icon("offlinePin", "ico-xl")}<strong>No offline files</strong><span>Mark files available offline to access them without a connection.</span></div>`;
  } else if (D.drawerSection === "trash") {
    bodyHtml = `<div data-proto-id="drive-trash-view">
      <div class="drv-banner" data-proto-id="drive-trash-banner">
        <span class="drv-banner-text">Items in trash are deleted forever after 30 days</span>
        ${visibleItems.length ? `<button type="button" class="drv-text-btn" data-act="drive-empty-trash" data-proto-id="drive-empty-trash-btn">Empty trash</button>` : ""}
      </div>
      ${visibleItems.length ? renderFilesCollection(S, visibleItems, { forceList: true, reasonSub: true }) : `<div class="drv-empty" data-proto-id="drive-trash-empty">${icon("trash", "ico-xl")}<strong>Trash is empty</strong></div>`}
    </div>`;
  } else if (D.tab === "home") {
    subHeaderHtml = `<div class="drv-subtabs" role="tablist" data-proto-id="drive-home-subtabs">
      <button type="button" role="tab" aria-selected="${D.homeSub === "suggested"}" class="drv-subtab${D.homeSub === "suggested" ? " active" : ""}" data-act="drive-home-sub" data-sub="suggested" data-proto-id="drive-home-suggested">Suggested</button>
      <button type="button" role="tab" aria-selected="${D.homeSub === "activity"}" class="drv-subtab${D.homeSub === "activity" ? " active" : ""}" data-act="drive-home-sub" data-sub="activity" data-proto-id="drive-home-activity">Activity</button>
    </div>`;
    if (D.homeSub === "suggested") {
      const suggFolders = isEmpty ? [] : sortItems(D.items.filter((i) => !i.trashed && i.kind === "folder"), "openedByMe", false, false).slice(0, 6);
      const foldersStrip = suggFolders.length ? `<div class="drv-suggested-folders" data-proto-id="drive-suggested-folders">
        ${suggFolders.map((f) => `<button type="button" class="drv-sugg-folder-chip" data-act="drive-open-item" data-id="${esc(f.id)}" data-proto-id="drive-sugg-folder-${esc(f.id)}">${icon(fileIconName(f))}<span>${esc(f.name)}</span></button>`).join("")}
      </div>` : "";
      bodyHtml = (suggFolders.length || visibleItems.length)
        ? foldersStrip + (visibleItems.length ? renderFilesCollection(S, visibleItems, { reasonSub: true, fromSuggested: true }) : "")
        : `<div class="drv-empty" data-proto-id="drive-home-empty">${icon("drive", "ico-xl")}<strong>No suggested files</strong></div>`;
    } else {
      bodyHtml = isEmpty
        ? `<div class="drv-empty" data-proto-id="drive-activity-empty">${icon("comment", "ico-xl")}<strong>No recent activity</strong></div>`
        : `<div class="drv-activity-list" data-proto-id="drive-activity-list">
            ${D.activities.map((ac) => {
              const f = getItem(S, ac.fileId);
              const isComment = ac.kind === "comment";
              const isProposal = ac.kind === "accessProposal";
              return `<div class="drv-activity-card" data-proto-id="drive-activity-${esc(ac.id)}">
                <div class="drv-activity-top">
                  ${svgAvatar(initialsOf(ac.actor), ac.hue)}
                  <div class="drv-activity-info">
                    <span class="drv-activity-summary"><strong>${esc(ac.actor)}</strong> ${esc(ac.action)}</span>
                    <span class="drv-activity-time">${esc(ac.time)}</span>
                  </div>
                </div>
                ${isComment && ac.quote ? `<div class="drv-activity-quote">${esc(ac.quote)}</div>` : ""}
                ${f ? `<button type="button" class="drv-activity-file-chip" data-act="drive-open-item" data-id="${esc(f.id)}">${icon(fileIconName(f), "ico-xs")}<span class="truncate">${esc(f.name)}</span></button>` : ""}
                ${isProposal ? `<div class="drv-activity-actions">
                  ${ac.status === "pending" ? `
                    <button type="button" class="drv-text-btn" data-act="drive-proposal-resolve" data-fid="${esc(ac.fileId)}" data-pid="${esc(ac.proposalId)}" data-decision="deny" data-proto-id="drive-act-deny-${esc(ac.id)}">Deny</button>
                    <button type="button" class="drv-filled-btn" style="min-height:2.125rem;font-size:0.8125rem" data-act="drive-proposal-resolve" data-fid="${esc(ac.fileId)}" data-pid="${esc(ac.proposalId)}" data-decision="approve" data-proto-id="drive-act-approve-${esc(ac.id)}">Approve</button>
                  ` : `<span style="font-size:0.75rem;color:var(--drv-muted)">${ac.status === "approved" ? "Approved" : "Denied"}</span>`}
                </div>` : isComment && ac.replying ? `<div style="display:flex;gap:0.375rem">
                  <input class="drv-input" style="min-height:2.25rem;font-size:0.84375rem" placeholder="Write a reply" value="${esc(ac.replyDraft)}" data-input="drive-act-reply" data-aid="${esc(ac.id)}" data-enter="drive-act-reply-send" aria-label="Write a reply" />
                  <button type="button" class="drv-filled-btn" style="min-height:2.25rem" data-act="drive-act-reply-send" data-aid="${esc(ac.id)}">Send</button>
                </div>` : `<div class="drv-activity-actions">
                  ${isComment ? (ac.replied ? `<span style="font-size:0.75rem;color:var(--drv-muted);margin-right:auto">Replied</span>` : `<button type="button" class="drv-text-btn" data-act="drive-act-reply-open" data-aid="${esc(ac.id)}">Reply</button>`) : ""}
                  ${f ? `<button type="button" class="drv-tonal-btn" style="min-height:2.125rem;padding:0 0.875rem;font-size:0.8125rem" data-act="drive-open-item" data-id="${esc(f.id)}">Open</button>` : ""}
                </div>`}
              </div>`;
            }).join("")}
          </div>`;
    }
  } else if (D.tab === "starred") {
    subHeaderHtml = sortBarHtml;
    bodyHtml = visibleItems.length
      ? renderFilesCollection(S, visibleItems)
      : `<div class="drv-empty" data-proto-id="drive-starred-empty">${icon("star", "ico-xl")}<strong>No starred files</strong><span>Add stars to things that you want to easily find later.</span></div>`;
  } else if (D.tab === "shared") {
    subHeaderHtml = sortBarHtml;
    bodyHtml = visibleItems.length
      ? renderFilesCollection(S, visibleItems, { reasonSub: true })
      : `<div class="drv-empty" data-proto-id="drive-shared-empty">${icon("users", "ico-xl")}<strong>Nothing shared with you</strong></div>`;
  } else {
    // Files Tab — strictly My Drive and Shared drives (Computers removed)
    const crumbsHtml = inSubfolder ? `<div class="drv-breadcrumbs" data-proto-id="drive-breadcrumbs">
      <button type="button" class="drv-crumb" data-act="drive-crumb" data-depth="0">${D.filesSub === "sharedDrives" ? "Shared drives" : "My Drive"}</button>
      ${D.folderStack.map((fid, i) => {
        const f = getItem(S, fid);
        const last = i === D.folderStack.length - 1;
        return `<span class="drv-crumb-sep">${icon("chevronRight", "ico-xs")}</span><button type="button" class="drv-crumb${last ? " current" : ""}" data-act="drive-crumb" data-depth="${i + 1}">${esc(f ? f.name : "Folder")}</button>`;
      }).join("")}
    </div>` : `<div class="drv-subtabs" role="tablist" data-proto-id="drive-files-subtabs">
      <button type="button" role="tab" aria-selected="${D.filesSub === "myDrive"}" class="drv-subtab${D.filesSub === "myDrive" ? " active" : ""}" data-act="drive-files-sub" data-sub="myDrive" data-proto-id="drive-files-mydrive">My Drive</button>
      <button type="button" role="tab" aria-selected="${D.filesSub === "sharedDrives"}" class="drv-subtab${D.filesSub === "sharedDrives" ? " active" : ""}" data-act="drive-files-sub" data-sub="sharedDrives" data-proto-id="drive-files-shared">Shared drives</button>
    </div>`;

    subHeaderHtml = crumbsHtml + sortBarHtml;
    bodyHtml = visibleItems.length
      ? renderFilesCollection(S, visibleItems)
      : `<div class="drv-empty" data-proto-id="drive-folder-empty">${icon("gfolder", "ico-xl")}<strong>Folder is empty</strong></div>`;
  }

  const offlineBanner = isOffline && D.drawerSection === "offline" ? `<div class="drv-banner" style="padding:0.4375rem 0.875rem" data-proto-id="drive-offline-banner">
    ${icon("wifiOff", "ico-xs")}
    <span class="drv-banner-text">Showing offline-pinned files</span>
  </div>` : "";

  const uploadBanner = D.uploadProgress ? `<div class="drv-upload-toast" data-proto-id="drive-upload-progress">
    <div class="drv-upload-row">
      <span class="truncate">Uploading ${esc(D.uploadProgress.name)}</span>
      <button type="button" class="drv-text-btn" style="min-height:1.75rem" data-act="drive-upload-cancel">Cancel</button>
    </div>
    <div class="drv-storage-bar"><div class="drv-storage-fill" style="width:${D.uploadProgress.pct}%"></div></div>
  </div>` : "";

  const showFab = !isOffline && !D.drawerSection && !D.selecting && !D.createMenuOpen;
  const showBottomNav = !D.drawerSection;

  const navTabs = [
    ["home", "Home", "home", "homeFilled"],
    ["starred", "Starred", "star", "starFilled"],
    ["shared", "Shared", "users", "usersFilled"],
    ["files", "Files", "files", "folderFilled"],
  ];

  return `<div class="view-layer" data-proto-id="view-drive">
    <div class="drive-root" data-proto-id="drive-root">
      <h1 class="sr-only">Google Drive</h1>
      ${topBarHtml}
      ${subHeaderHtml}
      <div class="drv-scroll" data-keep-scroll="1" data-proto-id="drive-scroll">
        ${offlineBanner}
        ${bodyHtml}
      </div>

      ${uploadBanner}

      ${showFab ? `<button type="button" class="drv-fab" data-act="drive-create-open" aria-label="Create new" data-proto-id="drive-fab">${icon("plus")}</button>` : ""}

      ${showBottomNav ? `<nav class="drv-bottom-nav" aria-label="Drive tabs" data-proto-id="drive-bottom-nav">
        ${navTabs.map(([id, lbl, icOut, icFill]) => {
          const act = D.tab === id;
          return `<button type="button" class="drv-nav-item${act ? " active" : ""}" data-act="drive-tab" data-tab="${id}" aria-current="${act ? "page" : "false"}" data-proto-id="drive-nav-${id}">
            <span class="drv-nav-pill">${icon(act ? icFill : icOut, "ico-sm")}</span>
            <span class="drv-nav-label">${lbl}</span>
          </button>`;
        }).join("")}
      </nav>` : ""}

      ${renderDriveDrawer(S)}
      ${renderCreateFabMenu(S)}
      ${renderUploadSheet(S)}
      ${renderSortSheet(S)}
      ${renderActionSheet(S)}
      ${renderDialogs(S)}
    </div>
  </div>`;
}

/* ============================================================================
   Domain Registration
   ============================================================================ */
function nativeDriveDomain() {
  const sections = { home: "Home", starred: "Starred", shared: "Shared", files: "My Drive", drives: "Shared drives", recent: "Recent", trash: "Trash", storage: "Storage" };
  const sorts = { name: "Name", modified: "Modified", modifiedByMe: "Modified by me", openedByMe: "Opened by me", storage: "Storage used" };
  const types = { folder: "Folders", gdoc: "Docs", gsheet: "Sheets", gslide: "Slides", gpdf: "PDFs", gimage: "Images", gvideo: "Videos", gaudio: "Audio" };
  const actions = { create: "New folder", rename: "Rename", star: "Star", unstar: "Unstar", trash: "Move to trash", restore: "Restore" };
  const accounts = [
    { email: "alex@alphacompute.ai", writable: true },
    { email: "alex.personal@gmail.com", writable: false },
  ];
  const location = (section = "home") => ({ section, folderStack: [], selectedIds: [], selecting: false, selected: null, preview: false, query: "", filters: {}, sortBy: "", sortAsc: true, panel: null, review: null, hold: null, message: "" });
  const initial = () => ({ ...location(), viewMode: "list", account: null, owner: null, libraries: [], items: [] });
  const signedIn = S => S.scenario !== "signed-out" && S.account?.signedIn !== false;
  const ready = S => signedIn(S) && !["loading", "offline"].includes(S.scenario);
  const owner = S => S.account?.email || accounts[0].email;
  function choose(S, index) {
    const d = S.drive;
    if (!ready(S) || !accounts[index]) return;
    if (d.owner !== owner(S)) S.drive = initial();
    const D = S.drive;
    D.owner = owner(S);
    if (!D.libraries[index]) {
      const items = S.scenario === "empty" || index === 1 || D.owner !== accounts[0].email ? [] : createDriveItems();
      for (const item of items) {
        item.offline = false;
        if (item.id === "doc-launch") item.doc.body = "Q4 Product Launch Plan\n\n1. Executive summary\nPrepare a native build for device testing.\n\n2. Milestones\nCheck heat under sustained load, voicemail, account switching and recovery after a restart.\n\n3. Release checklist\nRecord the test build and device for each result before sign-off.";
      }
      D.libraries[index] = items;
    }
    Object.assign(D, location(), { account: accounts[index], items: D.libraries[index], viewMode: "list" });
  }
  const folder = item => item && ["folder", "sharedDrive"].includes(item.kind);
  const onDrives = D => D.section === "drives" && !D.folderStack.length;
  const parent = D => D.folderStack.at(-1) || (D.section === "files" ? "root" : "");
  const searchActive = D => Boolean(D.query.trim() || D.filters.type || D.filters.modified || D.filters.email);
  const selectable = D => D.account.writable && !D.selected && !onDrives(D) && D.section !== "storage" && (D.section !== "search" || D.folderStack.length > 0);
  function visible(D) {
    let items = D.items.filter(i => i.trashed === (D.section === "trash"));
    let sort = D.sortBy;
    const root = parent(D);
    if (root) items = items.filter(i => i.parentId === root);
    else if (onDrives(D)) return items.filter(i => i.kind === "sharedDrive");
    else {
      items = items.filter(i => i.kind !== "sharedDrive");
      if (D.section === "starred") items = items.filter(i => i.starred);
      if (D.section === "shared") items = items.filter(i => i.sharedWithMe);
      if (D.section === "storage" || D.section === "recent") items = items.filter(i => !folder(i));
      if (D.section === "search") {
        const f = D.filters;
        items = items.filter(i => (!f.type || i.kind === f.type) && (!f.email || i.ownerEmail?.toLowerCase() === f.email.toLowerCase()) &&
          matchesModified(i.modifiedTs, f) && itemSearchableText(i).includes(D.query.trim().toLowerCase()));
      }
      if (!sort && ["home", "recent"].includes(D.section)) sort = "openedByMe";
      if (!sort && D.section === "storage") sort = "storage";
    }
    return sortItems(items, sort || "name", D.sortBy ? D.sortAsc : !sort, Boolean(root));
  }
  function targets(D, action) {
    if (!D.account?.writable) return [];
    if (action === "create") {
      if (!parent(D) || D.section === "trash" || D.selected || D.selecting) return [];
      return [{ id: parent(D), name: D.items.find(i => i.id === parent(D))?.name || "My Drive" }];
    }
    if (action === "rename" && !D.selected) return [];
    const candidates = D.selected ? [D.selected] : visible(D).filter(i => D.selectedIds.includes(i.id));
    const permitted = candidates.filter(i => {
      if (i.trashed) return action === "restore";
      if (action === "star") return !i.starred;
      if (action === "unstar") return i.starred;
      return (action === "rename" || action === "trash") && !i.sharedWithMe;
    });
    return permitted.length === candidates.length || action === "star" || action === "unstar" ? permitted : [];
  }
  function begin(S, action) {
    const D = S.drive;
    const items = targets(D, action);
    if (!items.length) return;
    D.review = { action, items, account: D.account, id: nextId("review"), name: action === "rename" ? items[0].name : "" };
  }
  function valid(D, review) {
    if (review.account !== D.account || !D.account?.writable) return false;
    const current = targets(D, review.action);
    if (current.length !== review.items.length || current.some((i, n) => i.id !== review.items[n].id || i.name !== review.items[n].name)) return false;
    return !["create", "rename"].includes(review.action) || (review.name.trim() && review.name.length <= 255 &&
      !/[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/u.test(review.name) && (review.action !== "rename" || review.name.trim() !== review.items[0].name));
  }
  function commit(S, review) {
    const D = S.drive;
    if (S.view !== "Drive" || !ready(S) || D.owner !== owner(S) || !valid(D, review)) return;
    for (const item of review.items) {
      if (review.action === "create") D.items.push({ id: nextId("new"), kind: "folder", name: review.name.trim(), parentId: item.id, ownerEmail: D.account.email, modifiedTs: REF_NOW, modifiedLabel: "Today", trashed: false });
      else if (review.action === "rename") item.name = review.name.trim();
      else if (["trash", "restore"].includes(review.action)) item.trashed = review.action === "trash";
      else item.starred = review.action === "star";
    }
    Object.assign(D, { selected: null, review: null, hold: null, selectedIds: [], selecting: false });
    D.message = "Change saved in Drive.";
  }
  function back(S) {
    if (S.view !== "Drive" || S.assistantDetent !== "Bar") return false;
    const D = S.drive;
    if (D.panel) D.panel = null;
    else if (D.hold || D.review) { D.hold = null; D.review = null; }
    else if (D.selecting) { D.selectedIds = []; D.selecting = false; }
    else if (D.preview) D.preview = false;
    else if (D.selected) D.selected = null;
    else if (D.folderStack.length) D.folderStack.pop();
    else if (D.section !== "home") Object.assign(D, location());
    else {
      D.account = null;
      return false;
    }
    return true;
  }
  function select(S, el, ctx) {
    const D = S.drive;
    const id = el.dataset.id;
    if (!selectable(D) || !visible(D).some(i => i.id === id)) return;
    if (D.selectedIds.includes(id)) D.selectedIds = D.selectedIds.filter(n => n !== id);
    else if (D.selectedIds.length < 10) D.selectedIds.push(id);
    else ctx.showToast("Select up to 10 items at a time.");
    D.selecting = D.selectedIds.length > 0;
  }
  function preview(item) {
    if (item.trashed) return "";
    if (item.kind === "gimage" && item.bytes <= 10 * 1024 ** 2) return renderFileThumbnail(item);
    if (item.kind === "gtext" && item.bytes <= 2 * 1024 ** 2) return esc(item.textContent || "");
    if (item.kind === "gpdf" && item.bytes <= 10 * 1024 ** 2) return (item.pdfPages || []).map(p => esc(p.title + "\n" + p.body)).join("\n\n");
    if (item.doc?.body) return esc(item.doc.body);
    if (item.deck) return item.deck.slides.map(s => esc(s.title + "\n" + s.body)).join("\n\n");
    if (item.workbook) return item.workbook.sheets.map(s => esc(s.name + "\n" + s.cells.map(r => r.join("    ")).join("\n"))).join("\n\n");
    return "";
  }
  const btn = (label, act, id, attrs, disabled = false) => ui.button({ label, act, attrs, disabled, id: "drive-" + id, variant: "secondary", size: "sm" });
  const cancel = () => btn("Cancel", "drive-back", "cancel");
  const settings = () => btn("Account settings", "drive-open-alpha-account", "account-settings");
  const accountPicker = () => accounts.map((a, index) => ui.listRow({
    title: esc(a.email), detail: a.writable ? "Drive" : "Read only", act: "drive-account-pick", attrs: { "data-index": index }, id: "drive-account-" + index,
  })).join("") + settings();
  const field = (label, key, value, limit) => `<label class="drv-search-pill"><input class="drv-search-input-fs" aria-label="${label}" placeholder="${label}" maxlength="${limit}" data-input="drive-${key}" data-proto-id="drive-${key}" value="${esc(value)}"></label>`;
  function dialog(D) {
    if (D.review) {
      const review = D.review;
      const title = actions[review.action];
      return ui.dialog({
        title, id: "drive-review", scrimAct: "drive-back", description: D.account.email,
        body: review.items.map(i => `<p dir="auto">${esc(i.name)}</p>`).join("") +
          (["create", "rename"].includes(review.action) ? field("Name", "name", review.name, 255) : "") +
          (review.action === "trash" ? "<p>You’ll have 5 seconds to undo.</p>" : ""),
        actions: cancel() + btn(title, "drive-confirm", "confirm", { "data-review": review.id }, !valid(D, review)),
      });
    }
    if (D.panel === "accounts") return ui.sheet({ title: "Drive", id: "drive-accounts", body: accountPicker(), closeAct: "drive-back" });
    if (D.panel === "sort") return ui.sheet({ title: "Sort", id: "drive-sort-panel", closeAct: "drive-back",
      body: ui.listGroup({ rows: Object.entries(sorts).map(([key, title]) => ui.listRow({ title, act: "drive-sort", attrs: { "data-key": key }, selected: D.sortBy === key })) }) });
    if (D.panel !== "filters") return "";
    const f = D.draft;
    const chips = (key, items) => `<div class="drv-native-options">${items.map(([value, label]) => ui.chip({ label, act: "drive-filter", active: f[key] === value, attrs: { "data-key": key, "data-value": value } })).join("")}</div>`;
    return ui.dialog({ title: "Search filters", id: "drive-filters-panel", scrimAct: "drive-back",
      body: chips("type", [["", "Any type"], ...Object.entries(types)]) + field("Owner email", "owner", f.email || "", 254) +
        chips("modified", [["", "Any time"], ...MODIFIED_FILTERS.slice(0, 3), ["year", "This year"], ["lastYear", "Last year"]]) + btn("Clear filters", "drive-clear-filters", "reset"),
      actions: cancel() + btn("Apply", "drive-apply", "apply", {}, !!f.email && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/u.test(f.email)),
    });
  }
  function render(S) {
    const D = S.drive;
    const scrollKey = D.selected ? (D.preview ? "preview" : "details") : D.selecting ? "selection" : D.section + "-" + D.folderStack.length;
    const frame = (body, overlay = "") => `<div class="view-layer" data-proto-id="view-drive" data-screen-withheld-view data-alpha-sensitive="true">
      <div class="drive-root drv-native" data-proto-id="drive-root"><div class="drv-scroll" data-keep-scroll="1" data-proto-id="drive-scroll-${esc(scrollKey)}">${body}</div>${overlay}</div></div>`;
    if (!ready(S)) {
      const message = !signedIn(S) ? "Connect to Alpha to access Drive." : S.scenario === "loading" ? "Checking your Alpha account…" : "Drive is unavailable offline.";
      return frame(ui.emptyState({ title: "Drive", icon: "drive", detail: message, action: S.scenario === "loading" ? "" : btn("Retry", "drive-refresh", "retry") + settings() }));
    }
    if (!D.account || D.owner !== owner(S)) return frame(`<h1>Drive</h1><h2>Choose a Google account</h2>${accountPicker()}`);
    const item = D.selected;
    const creation = targets(D, "create").length ? ui.iconBtn({ icon: "plus", ariaLabel: "New folder", act: "drive-review", attrs: { "data-key": "create" }, id: "drive-new-folder" }) : "";
    const top = `<div class="drv-appbar">
      ${item || D.folderStack.length || D.section !== "home" || D.selecting || D.hold ? ui.iconBtn({ icon: "arrowLeft", ariaLabel: "Back", act: "drive-back", id: "drive-back" }) : ""}
      <button type="button" class="drv-appbar-title" data-act="drive-accounts" data-proto-id="drive-accounts-open" ${D.hold ? "disabled" : ""}>
        ${esc(item?.name || "Drive")}<small>${esc(D.account.email)}${D.account.writable ? "" : " · Read only"} ▾</small>
      </button>
      ${creation}${ui.iconBtn({ icon: "refresh", ariaLabel: "Refresh files", act: "drive-refresh", id: "drive-refresh", disabled: !!D.hold })}
    </div>`;
    const controls = Object.entries(actions).map(([key, label]) => {
      const count = targets(D, key).length;
      if (key === "create" || !count) return "";
      return btn(label + (D.selecting ? ` (${count})` : ""), "drive-review", key, { "data-key": key });
    }).join("");
    const undo = D.hold ? `<div role="status">${btn("Undo move to trash", "drive-back", "undo")} Moving to trash in 5 seconds…</div>` : D.message ? ui.alert({ text: D.message }) : "";
    if (item) {
      const content = preview(item);
      if (D.preview) return frame(top + `<article class="drv-native-preview" data-proto-id="drive-preview">${content}</article>`);
      const details = [kindLabel(item.kind), item.bytes ? fmtBytes(item.bytes) : "", item.owner, item.modifiedLabel, item.trashed && "In trash"].filter(Boolean);
      const open = content ? btn("Preview", "drive-preview", "preview-open") : !item.trashed && !folder(item) ? "<p>Preview unavailable for this file or permission.</p>" : "";
      return frame(top + undo + `<h2 dir="auto">${esc(item.name)}</h2><p>${esc(details.join(" · "))}</p>
        <div class="drv-native-options"${D.hold ? " inert" : ""}>${open}${controls}</div><p>${esc(item.description || "")}</p>`, dialog(D));
    }
    const path = [sections[D.section] || "Search", ...D.folderStack.map(id => getItem(S, id)?.name)];
    const items = visible(D);
    const title = path.length === 1 ? esc(path[0]) : path.map((name, depth) => ui.chip({ label: name, act: "drive-crumb", attrs: { "data-depth": depth } })).join("");
    const selection = D.selecting ? `<div class="chip-row"><span>${D.selectedIds.length} selected</span> ${btn("Clear", "drive-back", "clear")}${controls}</div>` : "";
    const tabs = Object.entries(sections).map(([key, label]) => ui.chip({ label, act: "drive-tab", attrs: { "data-tab": key }, active: key === D.section, id: "drive-tab-" + key })).join("");
    const sort = onDrives(D) || (D.query && !D.folderStack.length) ? "" : btn(D.sortBy ? sorts[D.sortBy] + (D.sortAsc ? " ↑" : " ↓") : "Sort", "drive-sort-open", "sort");
    const list = D.viewMode === "list";
    return frame(top + undo + `<div${D.hold ? " inert" : ""}>
      ${selection}${field("Search Drive", "search", D.query, 512)}
      <div class="chip-row" data-proto-id="drive-sections">${ui.chip({ label: Object.values(D.filters).some(Boolean) ? "Filters on" : "Filters", act: "drive-filters", id: "drive-filters" })}${tabs}</div>
      <div class="drv-appbar"><div class="chip-row">${title}</div>${sort}${ui.iconBtn({ icon: list ? "grid" : "list", ariaLabel: list ? "Grid view" : "List view", act: "drive-set-view", id: "drive-layout" })}</div>
      ${D.section === "storage" && D.account.writable ? "<p>6.4 GB of 15 GB used</p>" : ""}
      ${items.length ? renderFilesCollection(S, items) : ui.emptyState({ title: D.section === "search" ? "No matches" : "No items" })}
    </div>`, dialog(D));
  }
  function search(D) {
    D.section = searchActive(D) ? "search" : "home";
    Object.assign(D, { panel: null, message: "", selectedIds: [], selecting: false, folderStack: [], sortBy: "" });
  }
  function open(S, el, details) {
    const D = S.drive;
    const item = visible(D).find(i => i.id === el.dataset.id);
    if (!item || D.selecting) return;
    if (folder(item) && !item.trashed && (!details || onDrives(D))) D.folderStack.push(item.id);
    else D.selected = item;
  }
  const handlers = {
    "drive-tab": (S, el) => { if (Object.hasOwn(sections, el.dataset.tab)) Object.assign(S.drive, location(el.dataset.tab)); },
    "drive-crumb": (S, el) => { S.drive.folderStack = S.drive.folderStack.slice(0, Number(el.dataset.depth)); },
    "drive-set-view": S => { S.drive.viewMode = S.drive.viewMode === "list" ? "grid" : "list"; },
    "drive-refresh": S => { Object.assign(S.drive, { selected: null, selecting: false, selectedIds: [], preview: false }); },
    "drive-accounts": S => { S.drive.panel = "accounts"; },
    "drive-filters": S => { S.drive.panel = "filters"; S.drive.draft = { type: "", modified: "", ...S.drive.filters }; },
    "drive-filter": (S, el) => { S.drive.draft[el.dataset.key] = el.dataset.value; },
    "drive-clear-filters": S => { S.drive.draft = { type: "", modified: "" }; },
    "drive-apply": S => { S.drive.filters = S.drive.draft; search(S.drive); },
    "drive-sort-open": S => { S.drive.panel = "sort"; },
    "drive-sort": (S, el) => {
      const key = el.dataset.key;
      S.drive.sortAsc = S.drive.sortBy === key ? !S.drive.sortAsc : key === "name";
      S.drive.sortBy = key;
      S.drive.panel = null;
    },
    "drive-open-item": (S, el) => open(S, el, false),
    "drive-open-actions": (S, el) => open(S, el, true),
    "drive-preview": S => { S.drive.preview = Boolean(S.drive.selected && preview(S.drive.selected)); },
    "drive-start-select": select,
    "drive-toggle-select": select,
    "drive-review": (S, el) => begin(S, el.dataset.key),
    "drive-confirm": (S, el, ctx) => {
      const D = S.drive;
      const r = D.review;
      if (!r || r.id !== el.dataset.review || !valid(D, r)) return;
      if (r.action !== "trash") return commit(S, r);
      D.review = null;
      D.hold = r;
      setTimeout(() => {
        if (D.hold !== r || S.drive !== D) return;
        commit(S, r);
        D.hold = null;
        ctx.render();
      }, 5000);
    },
  };
  return {
    state: () => ({ drive: initial() }),
    views: { Drive: render },
    actions: {
      ...Object.fromEntries(Object.entries(handlers).map(([key, fn]) => [key, (S, el, ctx) => {
        if (!ready(S) || !S.drive.account || S.drive.owner !== owner(S) || S.drive.hold || (S.drive.review && key !== "drive-confirm")) return;
        S.drive.message = "";
        return fn(S, el, ctx);
      }])),
      "drive-back": back,
      "drive-account-pick": (S, el) => choose(S, Number(el.dataset.index)),
      "drive-open-alpha-account": (S, _el, ctx) => ctx.navTo("Settings", { settingsPage: "Account" }),
    },
    inputs: {
      "drive-search": (S, el) => { S.drive.query = el.value; search(S.drive); },
      "drive-name": (S, el) => { if (S.drive.review) S.drive.review.name = el.value; },
      "drive-owner": (S, el) => { S.drive.draft.email = el.value.trim(); },
    },
    scenarios: {
      "*": S => { S.drive = initial(); },
      "deletions-undo": (S, ctx) => {
        ctx.navTo("Drive");
        choose(S, 0);
        S.drive.selected = getItem(S, "txt-config");
        begin(S, "trash");
        if (S.drive.review) handlers["drive-confirm"](S, { dataset: { review: S.drive.review.id } }, ctx);
      },
    },
    onBack: back,
    tick: S => {
      if (S.drive.owner && (!ready(S) || S.drive.owner !== owner(S))) {
        S.drive = initial();
        return S.view === "Drive";
      }
      return false;
    },
    onNavigate: (S, view) => {
      if (view !== "Drive") Object.assign(S.drive, location(), { account: null });
      if (!ready(S) || S.drive.owner !== owner(S)) S.drive = initial();
    },
    reply: (S, text, ctx) => {
      if (/^open (?:google )?drive[.!]?$/i.test(text.trim())) {
        ctx.navTo("Drive");
        return { text: "Opened Drive." };
      }
      if (S.view === "Drive" || /\b(?:google )?drive\b/i.test(text)) return { text: "Drive is private. Review files and changes in the app." };
    },
  };
}

P.registerDomain("drive", P.nativeSuite ? nativeDriveDomain() : {
  state: () => ({ drive: createInitialDriveState() }),

  views: {
    Drive: (S, ctx) => renderDriveView(S, ctx),
  },

  actions: {
    "drive-tab": (S, el) => {
      S.drive.tab = el.dataset.tab || "home";
      S.drive.drawerSection = null;
      S.drive.selecting = false;
      S.drive.selectedIds = [];
      if (S.drive.tab !== "files") S.drive.folderStack = [];
    },
    "drive-home-sub": (S, el) => { S.drive.homeSub = el.dataset.sub || "suggested"; },
    "drive-files-sub": (S, el) => { S.drive.filesSub = el.dataset.sub || "myDrive"; S.drive.folderStack = []; },
    "drive-crumb": (S, el) => { S.drive.folderStack = S.drive.folderStack.slice(0, Number(el.dataset.depth || 0)); },
    "drive-folder-up": (S) => { S.drive.folderStack = S.drive.folderStack.slice(0, -1); },
    "drive-set-view": (S, el) => { S.drive.viewMode = el.dataset.mode === "grid" ? "grid" : "list"; },

    "drive-drawer-open": (S) => { S.drive.drawerOpen = true; },
    "drive-drawer-close": (S) => { S.drive.drawerOpen = false; },
    "drive-drawer-nav": (S, el) => {
      S.drive.drawerOpen = false;
      S.drive.drawerSection = el.dataset.section || null;
      S.drive.selecting = false;
      S.drive.selectedIds = [];
    },
    "drive-drawer-section-back": (S) => { S.drive.drawerSection = null; S.drive.selecting = false; S.drive.selectedIds = []; },

    "drive-account-open": (S) => { S.drive.accountSheetOpen = true; },
    "drive-account-close": (S) => { S.drive.accountSheetOpen = false; },
    "drive-account-pick": (S, el, ctx) => {
      const id = Number(el.dataset.id || 1);
      if (!switchDriveAccount(S, id)) return;
      if (S.inbox) S.inbox.selectedAccount = id;
      S.drive.accountSheetOpen = false;
      ctx.showToast(`Switched to ${activeAccount(S).email}`);
    },
    "drive-open-alpha-account": (S, _el, ctx) => {
      S.drive.accountSheetOpen = false;
      ctx.navTo("Settings", { settingsPage: "Account" });
    },

    "drive-sort-open": (S) => { S.drive.sortSheetOpen = true; },
    "drive-sort-close": (S) => { S.drive.sortSheetOpen = false; },
    "drive-sort-set": (S, el) => {
      const k = el.dataset.sort;
      if (S.drive.sortBy === k) S.drive.sortAsc = !S.drive.sortAsc;
      else { S.drive.sortBy = k; S.drive.sortAsc = k === "name"; }
      S.drive.sortSheetOpen = false;
    },

    "drive-open-item": (S, el, ctx) => { openFileInDrive(S, el.dataset.id, ctx); },
    "drive-close-viewer": (S) => {
      S.drive.openFileId = null;
      S.drive.videoViewer.playing = false;
      S.drive.audioViewer.playing = false;
      S.drive.slideEditor.presentMode = false;
    },

    // Multi-select
    "drive-start-select": (S, el) => {
      const id = el.dataset.id;
      S.drive.selecting = true;
      S.drive.selectedIds = id ? [id] : [];
    },
    "drive-toggle-select": (S, el) => {
      const id = el.dataset.id;
      const cur = S.drive.selectedIds;
      S.drive.selectedIds = cur.includes(id) ? cur.filter((x) => x !== id) : [...cur, id];
      if (S.drive.selectedIds.length === 0) S.drive.selecting = false;
    },
    "drive-exit-select": (S) => { S.drive.selecting = false; S.drive.selectedIds = []; S.drive.multiMoreOpen = false; },
    "drive-select-all": (S) => {
      S.drive.selectedIds = getVisibleItems(S).map((i) => i.id);
      S.drive.multiMoreOpen = false;
    },
    "drive-multi-restore": (S, _el, ctx) => {
      const n = S.drive.selectedIds.length;
      for (const id of S.drive.selectedIds) { const it = getItem(S, id); if (it) it.trashed = false; }
      S.drive.selecting = false; S.drive.selectedIds = [];
      ctx.showToast(`Restored ${n} item(s)`);
    },
    "drive-multi-delete-forever": (S, _el, ctx) => {
      const ids = [...S.drive.selectedIds];
      ctx.openConfirm({
        title: `Delete ${ids.length} item(s) forever?`,
        description: "These items will be deleted forever and cannot be restored.",
        confirmLabel: "Delete forever",
        danger: true,
        onConfirm: () => {
          S.drive.items = S.drive.items.filter((i) => !ids.includes(i.id));
          S.drive.selecting = false; S.drive.selectedIds = [];
          ctx.showToast(`Deleted ${ids.length} item(s) forever`);
        },
      });
    },
    "drive-multi-star": (S, _el, ctx) => {
      for (const id of S.drive.selectedIds) { const it = getItem(S, id); if (it) it.starred = true; }
      ctx.showToast(`Starred ${S.drive.selectedIds.length} item(s)`);
      S.drive.selecting = false; S.drive.selectedIds = [];
    },
    "drive-multi-trash": (S, _el, ctx) => {
      const ids = [...S.drive.selectedIds];
      for (const id of ids) { const it = getItem(S, id); if (it) { it.trashed = true; it.trashedDaysLeft = 30; } }
      S.drive.selecting = false; S.drive.selectedIds = [];
      ctx.showToast(`Moved ${ids.length} item(s) to trash`, "Undo", () => {
        for (const id of ids) { const it = getItem(S, id); if (it) it.trashed = false; }
      });
    },
    "drive-multi-move": (S) => {
      if (!S.drive.selectedIds.length) return;
      S.drive.movePicker = { mode: "move", ids: [...S.drive.selectedIds], tab: "myDrive", stack: [] };
    },
    "drive-multi-more-open": (S) => { S.drive.multiMoreOpen = true; },
    "drive-multi-more-close": (S) => { S.drive.multiMoreOpen = false; },
    "drive-multi-share": (S) => {
      S.drive.multiMoreOpen = false;
      const id = S.drive.selectedIds[0];
      if (id) S.drive.shareScreen = { id, focusAccess: false, emailDraft: "", role: "editor", notify: true, message: "", menu: null };
    },
    "drive-multi-download": (S, _el, ctx) => {
      const files = S.drive.selectedIds.map((id) => getItem(S, id)).filter((i) => i && i.kind !== "folder" && i.kind !== "sharedDrive");
      S.drive.multiMoreOpen = false; S.drive.selecting = false; S.drive.selectedIds = [];
      ctx.showToast(files.length ? `Downloading ${files.length} file(s)` : "No downloadable files selected");
    },
    "drive-multi-offline": (S, _el, ctx) => {
      const selected = S.drive.selectedIds.map(id => getItem(S, id)).filter(item => item && !item.offline && !item.trashed && !["folder", "sharedDrive"].includes(item.kind));
      if (S.scenario === "offline") return ctx.showToast("Reconnect to save a new offline copy");
      for (const item of selected) setOfflineCopy(item, true);
      S.drive.multiMoreOpen = false; S.drive.selecting = false; S.drive.selectedIds = [];
      ctx.showToast(selected.length ? "Made available offline" : "No new files to save");
    },
    "drive-multi-copylink": (S, _el, ctx) => {
      S.drive.multiMoreOpen = false; S.drive.selecting = false; S.drive.selectedIds = [];
      ctx.showToast("Link copied");
    },

    // FAB M3 Expressive Create Menu / Upload / Scan
    "drive-create-open": (S) => { S.drive.createMenuOpen = true; },
    "drive-create-close": (S) => { S.drive.createMenuOpen = false; },
    "drive-create-pick": (S, el, ctx) => {
      const kind = el.dataset.kind;
      S.drive.createMenuOpen = false;
      if (kind === "folder") {
        S.drive.newFolderDialog = { draft: "Untitled folder", inMovePicker: false };
      } else if (kind === "upload") {
        S.drive.uploadSheetOpen = true;
      } else if (kind === "scan") {
        const parent = S.drive.tab === "files" ? currentParentId(S.drive) : "root";
        const scanned = {
          id: nextId("scan"), name: "Scan_Dec_11.pdf", kind: "gpdf", parentId: parent === "sharedDrives" ? "root" : parent,
          starred: false, shared: false, offline: true, trashed: false,
          bytes: 842000, modifiedTs: Date.now(), modifiedByMeTs: Date.now(), openedByMeTs: Date.now(),
          modifiedLabel: "Just now", openedLabel: "Just now", reason: "You edited · Just now",
          owner: "Alex Rivera", ownerEmail: activeAccount(S).email, createdLabel: "Dec 11, 2026", description: "",
          generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
          collaborators: [{ name: "Alex Rivera", email: activeAccount(S).email, role: "owner", hue: 264 }],
          activity: [{ actor: "Alex Rivera", text: "created Scan_Dec_11.pdf", time: "Just now" }],
          pdfPages: [{ title: "Scanned Document — Dec 11, 2026", body: "Captured with Alpha camera scanner.\nOCR text verified and saved to Google Drive." }],
        };
        S.drive.items.unshift(scanned);
        openFileInDrive(S, scanned.id, ctx);
        ctx.showToast("Saved Scan_Dec_11.pdf");
      } else {
        createWorkspaceFile(S, kind);
      }
    },
    "drive-upload-close": (S) => { S.drive.uploadSheetOpen = false; },
    "drive-upload-start": (S, el) => {
      S.drive.uploadSheetOpen = false;
      S.drive.uploadProgress = {
        name: el.dataset.name || "Upload.pdf",
        kind: el.dataset.kind || "gpdf",
        bytes: Number(el.dataset.bytes || 524288),
        pct: 25,
      };
    },
    "drive-upload-cancel": (S, _el, ctx) => { S.drive.uploadProgress = null; ctx.showToast("Upload canceled"); },

    "drive-new-folder-open": (S, el) => { S.drive.newFolderDialog = { draft: "Untitled folder", inMovePicker: el.dataset.inMove === "1" }; },
    "drive-new-folder-cancel": (S) => { S.drive.newFolderDialog = null; },
    "drive-newfolder-confirm": (S, _el, ctx) => {
      const dlg = S.drive.newFolderDialog;
      if (!dlg) return;
      const name = (dlg.draft || "").trim() || "Untitled folder";
      const parentId = dlg.inMovePicker && S.drive.movePicker
        ? (S.drive.movePicker.stack.length ? S.drive.movePicker.stack[S.drive.movePicker.stack.length - 1] : "root")
        : (S.drive.tab === "files" ? currentParentId(S.drive) : "root");
      S.drive.items.unshift({
        id: nextId("fld"), name, kind: "folder", parentId: parentId === "sharedDrives" ? "root" : parentId,
        starred: false, shared: false, offline: false, trashed: false,
        bytes: 0, modifiedTs: Date.now(), modifiedByMeTs: Date.now(), openedByMeTs: Date.now(),
        modifiedLabel: "Just now", openedLabel: "Just now", reason: "You edited · Just now",
        owner: "Alex Rivera", ownerEmail: activeAccount(S).email, createdLabel: "Dec 11, 2026", description: "",
        generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
        collaborators: [{ name: "Alex Rivera", email: activeAccount(S).email, role: "owner", hue: 264 }],
        activity: [{ actor: "Alex Rivera", text: `created folder ${name}`, time: "Just now" }],
      });
      S.drive.newFolderDialog = null;
      ctx.showToast(`Created "${name}"`);
    },

    // Search
    "drive-open-search": (S) => { if (S.scenario !== "offline" && S.scenario !== "signed-out") S.drive.searchOpen = true; },
    "drive-close-search": (S) => { S.drive.searchOpen = false; S.drive.searchFilterSheet = null; },
    "drive-search-clear": (S) => { S.drive.searchQuery = ""; },
    "drive-search-commit": (S) => {
      const q = S.drive.searchQuery.trim();
      if (q && !S.drive.recentSearches.includes(q)) S.drive.recentSearches = [q, ...S.drive.recentSearches].slice(0, 5);
    },
    "drive-search-pick-recent": (S, el) => { S.drive.searchQuery = el.dataset.q || ""; },
    "drive-search-open-filter": (S, el) => { S.drive.searchFilterSheet = el.dataset.filter || null; },
    "drive-search-close-filter": (S) => { S.drive.searchFilterSheet = null; },
    "drive-search-set-filter": (S, el) => {
      const k = el.dataset.filter;
      const v = el.dataset.val;
      S.drive.searchFilters[k] = S.drive.searchFilters[k] === v ? null : v;
      S.drive.searchFilterSheet = null;
    },
    "drive-search-apply-custom": (S) => {
      S.drive.searchFilters.modified = "custom";
      S.drive.searchFilterSheet = null;
    },
    "drive-search-clear-filter": (S, el) => { S.drive.searchFilters[el.dataset.filter] = null; },

    // Overflow Action Sheet & File Ops
    "drive-open-actions": (S, el) => {
      S.drive.actionFileId = el.dataset.id;
      S.drive.actionFromSuggested = el.dataset.suggested === "1";
    },
    "drive-close-actions": (S) => { S.drive.actionFileId = null; S.drive.actionFromSuggested = false; },
    "drive-dismiss-suggested": (S, el, ctx) => {
      const id = el.dataset.id;
      if (id && !S.drive.dismissedSuggestedIds.includes(id)) {
        S.drive.dismissedSuggestedIds = [...S.drive.dismissedSuggestedIds, id];
      }
      S.drive.actionFileId = null;
      S.drive.actionFromSuggested = false;
      ctx.showToast("Suggestion removed", "Undo", () => {
        S.drive.dismissedSuggestedIds = S.drive.dismissedSuggestedIds.filter((x) => x !== id);
      });
    },
    "drive-toggle-star": (S, el, ctx) => {
      const it = getItem(S, el.dataset.id);
      if (!it) return;
      it.starred = !it.starred;
      S.drive.actionFileId = null;
      ctx.showToast(it.starred ? "Added to Starred" : "Removed from Starred");
    },
    "drive-toggle-offline": (S, el, ctx) => {
      const it = getItem(S, el.dataset.id);
      if (!it || it.trashed || ["folder", "sharedDrive"].includes(it.kind) || Number(el.dataset.visit) !== S.drive.pinVisit) return;
      if (S.scenario === "offline" && !it.offline) return ctx.showToast("Reconnect to save a new offline copy");
      setOfflineCopy(it, !it.offline);
      if (S.scenario === "offline") {
        S.drive.actionFileId = null;
        S.drive.openFileId = null;
      }
      ctx.showToast(it.offline ? "Available offline" : "Removed offline copy");
    },
    "drive-copy-link": (S, _el, ctx) => { S.drive.actionFileId = null; ctx.showToast("Link copied"); },
    "drive-make-copy": (S, el, ctx) => {
      const it = getItem(S, el.dataset.id);
      if (!it) return;
      const copy = JSON.parse(JSON.stringify(it));
      copy.id = nextId("copy");
      delete copy.shortcutTargetId;
      copy.name = `Copy of ${it.name}`;
      copy.modifiedTs = Date.now();
      copy.modifiedLabel = "Just now";
      copy.reason = "You edited · Just now";
      S.drive.items.unshift(copy);
      S.drive.actionFileId = null;
      ctx.showToast(`Created "${copy.name}"`);
    },
    "drive-send-copy": (S, el, ctx) => {
      const it = getItem(S, el.dataset.id);
      S.drive.actionFileId = null;
      if (it && ctx.openShare) ctx.openShare({ title: "Send a copy", summary: `${it.name} · ${kindLabel(it.kind)}` });
    },
    "drive-print-item": (S, el, ctx) => {
      const it = getItem(S, el.dataset.id);
      S.drive.actionFileId = null;
      ctx.showToast(`Preparing "${it ? it.name : "file"}" for print`);
    },
    "drive-open-shortcut": (S, el) => {
      S.drive.actionFileId = null;
      S.drive.movePicker = { mode: "shortcut", ids: [el.dataset.id], tab: "myDrive", stack: [] };
    },
    "drive-download": (S, el, ctx) => {
      const it = getItem(S, el.dataset.id);
      S.drive.actionFileId = null;
      S.drive.videoViewer.moreOpen = false;
      ctx.showToast(`Downloaded ${it ? it.name : "file"}`);
    },
    "drive-open-export": (S, el) => {
      S.drive.actionFileId = null;
      S.drive.docEditor.moreOpen = false;
      S.drive.sheetEditor.moreOpen = false;
      S.drive.slideEditor.moreOpen = false;
      S.drive.exportSheet = { id: el.dataset.id };
    },
    "drive-close-export": (S) => { S.drive.exportSheet = null; },
    "drive-export-pick": (S, el, ctx) => {
      const it = S.drive.exportSheet ? getItem(S, S.drive.exportSheet.id) : null;
      const ext = el.dataset.ext || "pdf";
      S.drive.exportSheet = null;
      ctx.showToast(`Exported ${it ? it.name : "file"}.${ext}`);
    },
    "drive-open-rename": (S, el) => {
      const it = getItem(S, el.dataset.id);
      if (!it) return;
      S.drive.actionFileId = null;
      S.drive.renameDialog = { id: it.id, draft: it.name };
    },
    "drive-rename-cancel": (S) => { S.drive.renameDialog = null; },
    "drive-rename-confirm": (S, _el, ctx) => {
      const dlg = S.drive.renameDialog;
      if (!dlg) return;
      const it = getItem(S, dlg.id);
      const next = (dlg.draft || "").trim();
      if (it && next) it.name = next;
      S.drive.renameDialog = null;
      ctx.showToast("Renamed");
    },
    "drive-remove-item": (S, el, ctx) => {
      const it = getItem(S, el.dataset.id);
      if (!it) return;
      it.trashed = true;
      it.trashedDaysLeft = 30;
      S.drive.actionFileId = null;
      if (S.drive.openFileId === it.id) S.drive.openFileId = null;
      ctx.showToast("Moved to trash", "Undo", () => { it.trashed = false; });
    },
    "drive-restore-item": (S, el, ctx) => {
      const it = getItem(S, el.dataset.id);
      if (it) it.trashed = false;
      S.drive.actionFileId = null;
      ctx.showToast("Restored from trash");
    },
    "drive-ask-delete-forever": (S, el) => { S.drive.actionFileId = null; S.drive.deleteForeverId = el.dataset.id; },
    "drive-delete-forever-cancel": (S) => { S.drive.deleteForeverId = null; },
    "drive-delete-forever-confirm": (S, _el, ctx) => {
      const id = S.drive.deleteForeverId;
      S.drive.items = S.drive.items.filter((i) => i.id !== id);
      const depth = S.drive.folderStack.indexOf(id);
      if (depth >= 0) S.drive.folderStack = S.drive.folderStack.slice(0, depth);
      S.drive.deleteForeverId = null;
      ctx.showToast("Deleted forever");
    },
    "drive-empty-trash": (S, _el, ctx) => {
      ctx.openConfirm({
        title: "Empty trash?",
        description: "All items in trash will be deleted forever and cannot be restored.",
        confirmLabel: "Empty trash",
        danger: true,
        onConfirm: () => {
          S.drive.items = S.drive.items.filter((i) => !i.trashed);
          ctx.showToast("Trash emptied");
        },
      });
    },

    // Share & Manage Access + Access Proposals
    "drive-open-share": (S, el) => {
      S.drive.actionFileId = null;
      S.drive.sheetEditor.moreOpen = false;
      S.drive.slideEditor.moreOpen = false;
      S.drive.shareScreen = { id: el.dataset.id, focusAccess: false, emailDraft: "", role: "editor", notify: true, message: "", menu: null };
    },
    "drive-open-manage": (S, el) => {
      S.drive.actionFileId = null;
      S.drive.detailsFileId = null;
      S.drive.shareScreen = { id: el.dataset.id, focusAccess: true, emailDraft: "", role: "editor", notify: true, message: "", menu: null };
    },
    "drive-close-share": (S) => { S.drive.shareScreen = null; },
    "drive-share-menu-open": (S, el) => {
      if (!S.drive.shareScreen) return;
      S.drive.shareScreen.menu = { kind: el.dataset.kind, idx: el.dataset.idx !== undefined ? Number(el.dataset.idx) : undefined };
    },
    "drive-share-menu-close": (S) => { if (S.drive.shareScreen) S.drive.shareScreen.menu = null; },
    "drive-share-set-role": (S, el) => {
      if (S.drive.shareScreen) { S.drive.shareScreen.role = el.dataset.role || "viewer"; S.drive.shareScreen.menu = null; }
    },
    "drive-share-toggle-notify": (S) => { if (S.drive.shareScreen) S.drive.shareScreen.notify = !S.drive.shareScreen.notify; },
    "drive-collab-set-role": (S, el, ctx) => {
      const it = S.drive.shareScreen && getItem(S, S.drive.shareScreen.id);
      const idx = Number(el.dataset.idx);
      const role = el.dataset.role;
      if (it && it.collaborators[idx]) {
        if (role === "remove") { it.collaborators.splice(idx, 1); ctx.showToast("Access removed"); }
        else { it.collaborators[idx].role = role; ctx.showToast("Role updated"); }
      }
      if (S.drive.shareScreen) S.drive.shareScreen.menu = null;
    },
    "drive-set-general-access": (S, el, ctx) => {
      const it = S.drive.shareScreen && getItem(S, S.drive.shareScreen.id);
      if (it) { it.generalAccess = el.dataset.val || "restricted"; ctx.showToast("Access updated"); }
      if (S.drive.shareScreen) S.drive.shareScreen.menu = null;
    },
    "drive-set-link-role": (S, el, ctx) => {
      const it = S.drive.shareScreen && getItem(S, S.drive.shareScreen.id);
      if (it) { it.linkRole = el.dataset.role || "viewer"; ctx.showToast("Link role updated"); }
      if (S.drive.shareScreen) S.drive.shareScreen.menu = null;
    },
    "drive-share-submit": (S, _el, ctx) => {
      const sh = S.drive.shareScreen;
      if (!sh) return;
      const email = (sh.emailDraft || "").trim();
      const it = getItem(S, sh.id);
      if (!email || !email.includes("@")) { ctx.showToast("Enter a valid email address"); return; }
      if (it) {
        it.shared = true;
        grantAccess(it, { name: email.split("@")[0], email, role: sh.role, hue: 170 });
        it.activity = [{ actor: "Alex Rivera", text: `shared with ${email}`, time: "Just now" }, ...(it.activity || [])];
      }
      sh.emailDraft = "";
      sh.message = "";
      ctx.showToast(`Shared with ${email}`);
    },
    "drive-proposal-resolve": (S, el, ctx) => {
      const fid = el.dataset.fid;
      const pid = el.dataset.pid;
      const approve = el.dataset.decision === "approve";
      const it = getItem(S, fid);
      if (it && it.accessProposals) {
        const prop = it.accessProposals.find((p) => p.id === pid);
        if (prop) {
          prop.resolved = true;
          if (approve) {
            it.shared = true;
            grantAccess(it, { name: prop.name, email: prop.email, role: prop.requestedRole, hue: prop.hue || 112 });
          }
        }
      }
      const act = S.drive.activities.find((a) => a.proposalId === pid);
      if (act) act.status = approve ? "approved" : "denied";
      ctx.showToast(approve ? "Access approved" : "Access request denied");
    },

    // Move & Add Shortcut Picker
    "drive-open-move": (S, el) => {
      S.drive.actionFileId = null;
      const ids = String(el.dataset.ids || "").split(",").filter(Boolean);
      S.drive.movePicker = { mode: "move", ids, tab: "myDrive", stack: [] };
    },
    "drive-move-tab": (S, el) => { if (S.drive.movePicker) { S.drive.movePicker.tab = el.dataset.tab; S.drive.movePicker.stack = []; } },
    "drive-move-enter": (S, el) => { if (S.drive.movePicker) S.drive.movePicker.stack = [...S.drive.movePicker.stack, el.dataset.id]; },
    "drive-move-up": (S) => { if (S.drive.movePicker) S.drive.movePicker.stack = S.drive.movePicker.stack.slice(0, -1); },
    "drive-move-cancel": (S) => { S.drive.movePicker = null; },
    "drive-move-confirm": (S, _el, ctx) => {
      const mp = S.drive.movePicker;
      if (!mp) return;
      const dest = mp.stack.length ? mp.stack[mp.stack.length - 1] : "root";
      if (mp.mode === "shortcut") {
        const src = getItem(S, mp.ids[0]);
        if (src) {
          const sc = { ...src };
          sc.id = nextId("sc");
          sc.parentId = dest;
          sc.shortcutTargetId = src.shortcutTargetId || src.id;
          sc.modifiedLabel = "Just now";
          for (const key of ["shared", "generalAccess", "linkRole", "description", "activity"]) {
            Object.defineProperty(sc, key, { enumerable: true, get: () => src[key], set: (value) => { src[key] = value; } });
          }
          S.drive.items.unshift(sc);
          ctx.showToast(`Added shortcut to "${src.name}"`);
        }
      } else {
        for (const id of mp.ids) { const it = getItem(S, id); if (it) it.parentId = dest; }
        ctx.showToast(`Moved ${mp.ids.length} item(s)`);
      }
      S.drive.movePicker = null;
      S.drive.selecting = false; S.drive.selectedIds = [];
    },

    // Details & Activity (Single Scrolling Page)
    "drive-open-details": (S, el) => {
      S.drive.actionFileId = null;
      S.drive.docEditor.moreOpen = false;
      S.drive.sheetEditor.moreOpen = false;
      S.drive.slideEditor.moreOpen = false;
      S.drive.videoViewer.moreOpen = false;
      S.drive.detailsFileId = el.dataset.id;
    },
    "drive-close-details": (S) => { S.drive.detailsFileId = null; },

    // Home Activity quick reply
    "drive-act-reply-open": (S, el) => {
      const ac = S.drive.activities.find((a) => a.id === el.dataset.aid);
      if (ac) ac.replying = true;
    },
    "drive-act-reply-send": (S, el, ctx) => {
      const ac = S.drive.activities.find((a) => a.id === (el.dataset.aid || ""));
      if (!ac) return;
      ac.replying = false; ac.replied = true; ac.replyDraft = "";
      ctx.showToast("Reply posted");
    },

    // Settings
    "drive-settings-wifi": (S) => { S.drive.settings.wifiOnly = !S.drive.settings.wifiOnly; },
    "drive-settings-clear-cache": (S, el, ctx) => {
      if (Number(el.dataset.visit) !== S.drive.pinVisit) return;
      for (const item of S.drive.items) setOfflineCopy(item, false);
      S.drive.pinVisit++;
      ctx.showToast("Cleared offline cache");
    },

    // Docs Editor
    "drive-doc-edit": (S) => { S.drive.docEditor.editing = true; S.drive.docEditor.dirty = false; },
    "drive-doc-request-write": (S, _el, ctx) => {
      const acc = activeAccount(S);
      if (S.inbox && Array.isArray(S.inbox.accounts)) {
        const found = S.inbox.accounts.find((a) => a.id === acc.id);
        if (found) found.grant = { ...(found.grant || {}), read: true, send: true };
      }
      S.drive.docEditor.editing = true;
      S.drive.docEditor.dirty = false;
      ctx.showToast("Drive write access enabled");
    },
    "drive-check-accounts": (S, _el, ctx) => {
      if (S.scenario === "signed-out") S.scenario = "normal";
      ctx.showToast("Checked Google accounts");
    },
    "drive-doc-done": (S, _el, ctx) => {
      const wasDirty = S.drive.docEditor.dirty;
      S.drive.docEditor.editing = false; S.drive.docEditor.dirty = false;
      S.drive.docEditor.formatOpen = false; S.drive.docEditor.insertOpen = false;
      if (wasDirty) ctx.showToast("All changes saved");
    },
    "drive-doc-undo": (S) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.doc || !it.doc.undoStack.length) return;
      it.doc.redoStack.push(it.doc.body); it.doc.body = it.doc.undoStack.pop(); S.drive.docEditor.dirty = true;
    },
    "drive-doc-redo": (S) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.doc || !it.doc.redoStack.length) return;
      it.doc.undoStack.push(it.doc.body); it.doc.body = it.doc.redoStack.pop(); S.drive.docEditor.dirty = true;
    },
    "drive-doc-fmt": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.doc) return;
      const k = el.dataset.k;
      if (k === "highlight") it.doc.format.highlight = it.doc.format.highlight ? "" : "#FEF7E0";
      else it.doc.format[k] = !it.doc.format[k];
      S.drive.docEditor.dirty = true;
    },
    "drive-doc-style": (S, el) => { const it = getItem(S, S.drive.openFileId); if (it && it.doc) { it.doc.format.style = el.dataset.style || "Normal"; S.drive.docEditor.dirty = true; } },
    "drive-doc-highlight-color": (S, el) => { const it = getItem(S, S.drive.openFileId); if (it && it.doc) { it.doc.format.highlight = el.dataset.color || ""; S.drive.docEditor.dirty = true; } },
    "drive-doc-cycle-align": (S) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.doc) return;
      const order = ["left", "center", "right"];
      it.doc.format.align = order[(order.indexOf(it.doc.format.align) + 1) % order.length];
      S.drive.docEditor.dirty = true;
    },
    "drive-doc-align": (S, el) => { const it = getItem(S, S.drive.openFileId); if (it && it.doc) { it.doc.format.align = el.dataset.align; S.drive.docEditor.dirty = true; } },
    "drive-doc-spacing": (S, el) => { const it = getItem(S, S.drive.openFileId); if (it && it.doc) { it.doc.format.lineSpacing = Number(el.dataset.val || 1.65); S.drive.docEditor.dirty = true; } },
    "drive-doc-size": (S, el) => { const it = getItem(S, S.drive.openFileId); if (it && it.doc) { it.doc.format.fontSize = Math.max(11, Math.min(26, it.doc.format.fontSize + Number(el.dataset.delta || 0))); S.drive.docEditor.dirty = true; } },
    "drive-doc-color": (S, el) => { const it = getItem(S, S.drive.openFileId); if (it && it.doc) { it.doc.format.color = el.dataset.color || ""; S.drive.docEditor.dirty = true; } },
    "drive-doc-toggle-format": (S) => { S.drive.docEditor.formatOpen = !S.drive.docEditor.formatOpen; S.drive.docEditor.insertOpen = false; },
    "drive-doc-fmt-tab": (S, el) => { S.drive.docEditor.formatTab = el.dataset.tab; },
    "drive-doc-toggle-insert": (S) => { S.drive.docEditor.insertOpen = !S.drive.docEditor.insertOpen; S.drive.docEditor.formatOpen = false; },
    "drive-doc-insert-item": (S, el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.doc) return;
      const k = el.dataset.kind;
      S.drive.docEditor.insertOpen = false;
      if (k === "comment") { S.drive.docEditor.commentsOpen = true; return; }
      pushDocUndo(it.doc);
      const snippets = {
        bullet: "\n• ", number: "\n1. ", indent: "\n    ",
        link: " [alphacompute.ai](https://alphacompute.ai)",
        image: "\n[Image: Prototype-Enclosure-Render.png]\n",
        table: "\n| Column 1 | Column 2 | Column 3 |\n| --- | --- | --- |\n| Value A | Value B | Value C |\n",
        pagebreak: "\n— Page Break —\n",
      };
      it.doc.body += snippets[k] || "";
      S.drive.docEditor.dirty = true;
      ctx.showToast("Inserted");
    },
    "drive-doc-toggle-comments": (S) => { S.drive.docEditor.commentsOpen = !S.drive.docEditor.commentsOpen; },
    "drive-doc-add-comment": (S, _el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      const txt = S.drive.docEditor.commentDraft.trim();
      if (!it || !it.doc || !txt) return;
      it.doc.comments.unshift({ id: nextId("cm"), author: "Alex Rivera", time: "Just now", quote: "", text: txt, resolved: false, replies: [] });
      S.drive.docEditor.commentDraft = "";
      ctx.showToast("Comment added");
    },
    "drive-doc-resolve-comment": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      const cm = it && it.doc && it.doc.comments.find((c) => c.id === el.dataset.cid);
      if (cm) cm.resolved = !cm.resolved;
    },
    "drive-doc-toggle-more": (S) => { S.drive.docEditor.moreOpen = !S.drive.docEditor.moreOpen; },
    "drive-doc-toggle-print": (S) => { S.drive.docEditor.printLayout = !S.drive.docEditor.printLayout; S.drive.docEditor.moreOpen = false; },
    "drive-doc-open-find": (S) => { S.drive.docEditor.findOpen = true; S.drive.docEditor.moreOpen = false; },
    "drive-doc-find-close": (S) => { S.drive.docEditor.findOpen = false; S.drive.docEditor.findQuery = ""; S.drive.docEditor.replaceQuery = ""; },
    "drive-doc-replace-one": (S, _el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      const q = S.drive.docEditor.findQuery;
      if (!it || !it.doc || !q) return;
      const rq = q.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
      const next = it.doc.body.replace(new RegExp(rq, "i"), S.drive.docEditor.replaceQuery);
      if (next !== it.doc.body) { pushDocUndo(it.doc); it.doc.body = next; S.drive.docEditor.dirty = true; ctx.showToast("Replaced 1 match"); }
    },
    "drive-doc-replace-all": (S, _el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      const q = S.drive.docEditor.findQuery;
      if (!it || !it.doc || !q) return;
      const rq = q.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
      const matches = it.doc.body.match(new RegExp(rq, "gi"));
      if (matches && matches.length) { pushDocUndo(it.doc); it.doc.body = it.doc.body.replace(new RegExp(rq, "gi"), S.drive.docEditor.replaceQuery); S.drive.docEditor.dirty = true; ctx.showToast(`Replaced ${matches.length} match(es)`); }
    },
    "drive-doc-open-outline": (S) => { S.drive.docEditor.outlineOpen = true; S.drive.docEditor.moreOpen = false; },
    "drive-doc-close-outline": (S) => { S.drive.docEditor.outlineOpen = false; },
    "drive-doc-jump-heading": (S, el, ctx) => { S.drive.docEditor.outlineOpen = false; ctx.showToast(`Jumped to "${el.dataset.heading || "Section"}"`); },
    "drive-doc-open-wordcount": (S) => { S.drive.docEditor.wordCountOpen = true; S.drive.docEditor.moreOpen = false; },
    "drive-doc-close-wordcount": (S) => { S.drive.docEditor.wordCountOpen = false; },

    // Sheets Editor
    "drive-sheet-select": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.workbook) return;
      const r = Number(el.dataset.r || 0);
      const c = Number(el.dataset.c || 0);
      S.drive.sheetEditor.selR = r; S.drive.sheetEditor.selC = c;
      const sh = it.workbook.sheets[it.workbook.activeTab];
      S.drive.sheetEditor.fxDraft = (sh.cells[r] && sh.cells[r][c] !== undefined) ? String(sh.cells[r][c]) : "";
    },
    "drive-sheet-commit": (S, _el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.workbook) return;
      pushWorkbookUndo(it.workbook);
      const sh = it.workbook.sheets[it.workbook.activeTab];
      const { selR, selC, fxDraft } = S.drive.sheetEditor;
      while (sh.cells.length <= selR) sh.cells.push(["", "", "", "", ""]);
      while (sh.cells[selR].length < selC) sh.cells[selR].push("");
      sh.cells[selR][selC] = fxDraft;
      it.modifiedLabel = "Just now";
      ctx.showToast(`Updated ${colLetter(selC)}${selR + 1}`);
    },
    "drive-sheet-undo": (S) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.workbook || !(it.workbook.undoStack || []).length) return;
      it.workbook.redoStack = it.workbook.redoStack || [];
      it.workbook.redoStack.push(JSON.stringify(it.workbook.sheets));
      it.workbook.sheets = JSON.parse(it.workbook.undoStack.pop());
      it.workbook.activeTab = Math.min(it.workbook.activeTab, it.workbook.sheets.length - 1);
      const sh = it.workbook.sheets[it.workbook.activeTab];
      S.drive.sheetEditor.fxDraft = (sh.cells[S.drive.sheetEditor.selR] && sh.cells[S.drive.sheetEditor.selR][S.drive.sheetEditor.selC]) || "";
    },
    "drive-sheet-redo": (S) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.workbook || !(it.workbook.redoStack || []).length) return;
      it.workbook.undoStack.push(JSON.stringify(it.workbook.sheets));
      it.workbook.sheets = JSON.parse(it.workbook.redoStack.pop());
      it.workbook.activeTab = Math.min(it.workbook.activeTab, it.workbook.sheets.length - 1);
      const sh = it.workbook.sheets[it.workbook.activeTab];
      S.drive.sheetEditor.fxDraft = (sh.cells[S.drive.sheetEditor.selR] && sh.cells[S.drive.sheetEditor.selR][S.drive.sheetEditor.selC]) || "";
    },
    "drive-sheet-all-tabs": (S) => { S.drive.sheetEditor.allSheetsOpen = !S.drive.sheetEditor.allSheetsOpen; },
    "drive-sheet-switch": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.workbook) return;
      it.workbook.activeTab = Number(el.dataset.idx || 0);
      S.drive.sheetEditor.allSheetsOpen = false;
      const sh = it.workbook.sheets[it.workbook.activeTab];
      S.drive.sheetEditor.selR = 0; S.drive.sheetEditor.selC = 0;
      S.drive.sheetEditor.fxDraft = (sh.cells[0] && sh.cells[0][0]) || "";
    },
    "drive-sheet-add-tab": (S, _el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.workbook) return;
      pushWorkbookUndo(it.workbook);
      const n = it.workbook.sheets.length + 1;
      it.workbook.sheets.push({ name: `Sheet${n}`, cells: [["Column A", "Column B", "Total"], ["10", "20", "=SUM(A2:B2)"], ["", "", ""]], cellFormats: {} });
      it.workbook.activeTab = it.workbook.sheets.length - 1;
      S.drive.sheetEditor.allSheetsOpen = false;
      S.drive.sheetEditor.selR = 1; S.drive.sheetEditor.selC = 2; S.drive.sheetEditor.fxDraft = "=SUM(A2:B2)";
      ctx.showToast(`Added Sheet${n}`);
    },
    "drive-sheet-tab-menu": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      const idx = Number(el.dataset.idx || 0);
      S.drive.sheetEditor.tabMenuIdx = idx;
      S.drive.sheetEditor.renameTabDraft = it.workbook.sheets[idx].name;
    },
    "drive-sheet-tab-menu-close": (S) => { S.drive.sheetEditor.tabMenuIdx = null; },
    "drive-sheet-rename-save": (S) => {
      const it = getItem(S, S.drive.openFileId);
      const idx = S.drive.sheetEditor.tabMenuIdx;
      const nm = S.drive.sheetEditor.renameTabDraft.trim();
      if (it && idx !== null && nm) it.workbook.sheets[idx].name = nm;
      S.drive.sheetEditor.tabMenuIdx = null;
    },
    "drive-sheet-dup-tab": (S) => {
      const it = getItem(S, S.drive.openFileId);
      const idx = S.drive.sheetEditor.tabMenuIdx;
      if (it && idx !== null) {
        pushWorkbookUndo(it.workbook);
        const clone = JSON.parse(JSON.stringify(it.workbook.sheets[idx]));
        clone.name = `Copy of ${clone.name}`;
        it.workbook.sheets.push(clone);
        it.workbook.activeTab = it.workbook.sheets.length - 1;
      }
      S.drive.sheetEditor.tabMenuIdx = null;
    },
    "drive-sheet-del-tab": (S) => {
      const it = getItem(S, S.drive.openFileId);
      const idx = S.drive.sheetEditor.tabMenuIdx;
      if (it && idx !== null && it.workbook.sheets.length > 1) {
        pushWorkbookUndo(it.workbook);
        it.workbook.sheets.splice(idx, 1);
        it.workbook.activeTab = Math.max(0, idx - 1);
      }
      S.drive.sheetEditor.tabMenuIdx = null;
    },
    "drive-sheet-toggle-format": (S) => { S.drive.sheetEditor.formatOpen = !S.drive.sheetEditor.formatOpen; S.drive.sheetEditor.insertOpen = false; },
    "drive-sheet-fmt-tab": (S, el) => { S.drive.sheetEditor.formatTab = el.dataset.tab; },
    "drive-sheet-cell-fmt": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.workbook) return;
      const sh = it.workbook.sheets[it.workbook.activeTab];
      const key = `${S.drive.sheetEditor.selR},${S.drive.sheetEditor.selC}`;
      sh.cellFormats = sh.cellFormats || {};
      sh.cellFormats[key] = sh.cellFormats[key] || {};
      const k = el.dataset.k;
      if (k === "bold" || k === "italic" || k === "wrap" || k === "border") sh.cellFormats[key][k] = !sh.cellFormats[key][k];
      else sh.cellFormats[key][k] = el.dataset.v || "";
    },
    "drive-sheet-toggle-insert": (S) => { S.drive.sheetEditor.insertOpen = !S.drive.sheetEditor.insertOpen; S.drive.sheetEditor.formatOpen = false; },
    "drive-sheet-insert-item": (S, el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.workbook) return;
      const k = el.dataset.kind;
      S.drive.sheetEditor.insertOpen = false;
      if (k === "comment") { S.drive.sheetEditor.commentsOpen = true; return; }
      pushWorkbookUndo(it.workbook);
      const sh = it.workbook.sheets[it.workbook.activeTab];
      const { selR, selC } = S.drive.sheetEditor;
      const cols = Math.max(5, ...(sh.cells.map((r) => r.length)));
      const newRow = { rowAbove: selR, rowBelow: selR + 1 }[k];
      const newCol = { colLeft: selC, colRight: selC + 1 }[k];
      const moveRow = (r) => r >= newRow ? r + 1 : r;
      const moveCol = (c) => c >= newCol ? c + 1 : c;
      sh.cells = sh.cells.map((row) => row.map((raw) => moveFormulaRefs(raw, moveRow, moveCol)));
      moveCellFormats(sh, moveRow, moveCol);
      if (k === "rowAbove") sh.cells.splice(selR, 0, Array(cols).fill(""));
      else if (k === "rowBelow") sh.cells.splice(selR + 1, 0, Array(cols).fill(""));
      else if (k === "colLeft") sh.cells.forEach((row) => row.splice(selC, 0, ""));
      else if (k === "colRight") sh.cells.forEach((row) => row.splice(selC + 1, 0, ""));
      ctx.showToast("Inserted");
    },
    "drive-sheet-toggle-comments": (S) => { S.drive.sheetEditor.commentsOpen = !S.drive.sheetEditor.commentsOpen; },
    "drive-sheet-add-comment": (S, _el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      const txt = S.drive.sheetEditor.commentDraft.trim();
      if (!it || !it.workbook || !txt) return;
      it.workbook.comments = it.workbook.comments || [];
      it.workbook.comments.unshift({ id: nextId("scm"), author: "Alex Rivera", time: "Just now", cell: `${colLetter(S.drive.sheetEditor.selC)}${S.drive.sheetEditor.selR + 1}`, text: txt, resolved: false });
      S.drive.sheetEditor.commentDraft = "";
      ctx.showToast("Comment added");
    },
    "drive-sheet-resolve-comment": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      const cm = it && it.workbook && (it.workbook.comments || []).find((c) => c.id === el.dataset.cid);
      if (cm) cm.resolved = !cm.resolved;
    },
    "drive-sheet-toggle-more": (S) => { S.drive.sheetEditor.moreOpen = !S.drive.sheetEditor.moreOpen; },
    "drive-sheet-toggle-freeze": (S) => { const it = getItem(S, S.drive.openFileId); if (it && it.workbook) it.workbook.freezeHeader = !it.workbook.freezeHeader; S.drive.sheetEditor.moreOpen = false; },
    "drive-sheet-sort-col": (S, el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.workbook) return;
      pushWorkbookUndo(it.workbook);
      const sh = it.workbook.sheets[it.workbook.activeTab];
      const c = S.drive.sheetEditor.selC;
      const dir = el.dataset.dir === "desc" ? -1 : 1;
      const sortable = [...sh.cells.keys()].slice(1).filter((r) => !/^(Total|Average)$/i.test(sh.cells[r][0] || ""));
      const isBlank = (r) => sh.cells[r].every((x) => x.trim() === "");
      const sorted = [...sortable].sort((a, b) => isBlank(a) - isBlank(b)
        || (sh.cells[a][c] || "").localeCompare(sh.cells[b][c] || "", undefined, { numeric: true }) * dir);
      const movedTo = new Map(sorted.map((from, i) => [from, sortable[i]]));
      const cells = [...sh.cells];
      for (const [from, to] of movedTo) {
        cells[to] = sh.cells[from].map((raw) => moveFormulaRefs(raw, (r) => r === from ? to : r, (col) => col));
      }
      sh.cells = cells;
      moveCellFormats(sh, (r) => movedTo.get(r) ?? r, (col) => col);
      S.drive.sheetEditor.moreOpen = false;
      ctx.showToast(`Sorted column ${colLetter(c)}`);
    },

    // Slides Editor (New slide uses deck.layouts[]; no Change theme / Change layout on existing slide)
    "drive-slide-select": (S, el) => { const it = getItem(S, S.drive.openFileId); if (it && it.deck) it.deck.activeSlide = Number(el.dataset.idx || 0); },
    "drive-slide-actions-open": (S, el) => { S.drive.slideEditor.slideActionsIdx = Number(el.dataset.idx || 0); },
    "drive-slide-actions-close": (S) => { S.drive.slideEditor.slideActionsIdx = null; },
    "drive-slide-move": (S, el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.deck) return;
      const i = it.deck.activeSlide;
      const next = i + Number(el.dataset.delta || 0);
      if (next < 0 || next >= it.deck.slides.length) return;
      const [moved] = it.deck.slides.splice(i, 1);
      it.deck.slides.splice(next, 0, moved);
      it.deck.activeSlide = next;
      S.drive.slideEditor.slideActionsIdx = null;
      ctx.showToast(`Moved slide to position ${next + 1}`);
    },
    "drive-slide-open-layout": (S) => { S.drive.slideEditor.layoutOpen = true; },
    "drive-slide-close-layout": (S) => { S.drive.slideEditor.layoutOpen = false; },
    "drive-slide-add-layout": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.deck) return;
      const lay = (it.deck.layouts || []).find((l) => l.id === el.dataset.layoutId) || { displayName: "Title and body", bg: "paper" };
      it.deck.slides.push({
        id: nextId("sl"), layout: lay.displayName, bg: lay.bg || "paper",
        title: lay.displayName === "Blank" ? "" : lay.displayName,
        body: lay.displayName === "Blank" ? "" : "Tap to edit text",
        notes: "",
      });
      it.deck.activeSlide = it.deck.slides.length - 1;
      S.drive.slideEditor.layoutOpen = false;
    },
    "drive-slide-dup": (S, _el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.deck) return;
      const cur = it.deck.slides[it.deck.activeSlide];
      it.deck.slides.splice(it.deck.activeSlide + 1, 0, { ...cur, id: nextId("sl") });
      it.deck.activeSlide += 1;
      S.drive.slideEditor.slideActionsIdx = null;
      ctx.showToast("Slide duplicated");
    },
    "drive-slide-del": (S, _el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.deck || it.deck.slides.length <= 1) return;
      it.deck.slides.splice(it.deck.activeSlide, 1);
      it.deck.activeSlide = Math.max(0, it.deck.activeSlide - 1);
      S.drive.slideEditor.slideActionsIdx = null;
      ctx.showToast("Slide deleted");
    },
    "drive-slide-toggle-insert": (S) => { S.drive.slideEditor.insertOpen = !S.drive.slideEditor.insertOpen; },
    "drive-slide-insert-item": (S, el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.deck) return;
      const k = el.dataset.kind;
      S.drive.slideEditor.insertOpen = false;
      if (k === "comment") { S.drive.slideEditor.commentsOpen = true; return; }
      const sl = it.deck.slides[it.deck.activeSlide];
      if (k === "text") sl.body = `${sl.body}\n• New text block`;
      else if (k === "image") sl.body = `${sl.body}\n[Image: Prototype-Enclosure-Render.png]`;
      else if (k === "shape") sl.body = `${sl.body}\n[Callout Card]`;
      ctx.showToast("Inserted onto slide");
    },
    "drive-slide-toggle-comments": (S) => { S.drive.slideEditor.commentsOpen = !S.drive.slideEditor.commentsOpen; },
    "drive-slide-add-comment": (S, _el, ctx) => {
      const it = getItem(S, S.drive.openFileId);
      const txt = S.drive.slideEditor.commentDraft.trim();
      if (!it || !it.deck || !txt) return;
      it.deck.comments = it.deck.comments || [];
      it.deck.comments.unshift({ id: nextId("slcm"), author: "Alex Rivera", time: "Just now", slide: it.deck.activeSlide + 1, text: txt, resolved: false });
      S.drive.slideEditor.commentDraft = "";
      ctx.showToast("Comment added");
    },
    "drive-slide-resolve-comment": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      const cm = it && it.deck && (it.deck.comments || []).find((c) => c.id === el.dataset.cid);
      if (cm) cm.resolved = !cm.resolved;
    },
    "drive-slide-toggle-notes": (S) => { S.drive.slideEditor.notesOpen = !S.drive.slideEditor.notesOpen; S.drive.slideEditor.moreOpen = false; },
    "drive-slide-toggle-more": (S) => { S.drive.slideEditor.moreOpen = !S.drive.slideEditor.moreOpen; },
    "drive-slide-present": (S) => { S.drive.slideEditor.presentMode = true; S.drive.slideEditor.presentHud = true; },
    "drive-slide-exit-present": (S) => { S.drive.slideEditor.presentMode = false; },
    "drive-slide-toggle-hud": (S) => { S.drive.slideEditor.presentHud = !S.drive.slideEditor.presentHud; },
    "drive-slide-step": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.deck) return;
      const next = it.deck.activeSlide + Number(el.dataset.delta || 0);
      it.deck.activeSlide = Math.max(0, Math.min(it.deck.slides.length - 1, next));
    },

    // PDF, Video, Audio, Image, Text Viewers
    "drive-pdf-tap-page": (S, el) => { S.drive.pdfViewer.page = Number(el.dataset.page || 1); },
    "drive-pdf-match-step": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      const pages = (S.scenario === "offline" && it?.offlinePages) || it?.pdfPages || [];
      const q = S.drive.pdfViewer.searchQuery.trim().toLowerCase();
      if (!q) return;
      const matchPages = [];
      pages.forEach((p, idx) => {
        const hits = `${p.title} ${p.body}`.toLowerCase().split(q).length - 1;
        for (let h = 0; h < hits; h++) matchPages.push(idx + 1);
      });
      if (!matchPages.length) return;
      S.drive.pdfViewer.matchIdx = (S.drive.pdfViewer.matchIdx + Number(el.dataset.delta || 1) + matchPages.length) % matchPages.length;
      S.drive.pdfViewer.page = matchPages[S.drive.pdfViewer.matchIdx];
      scrollPdfPageIntoView(S.drive.pdfViewer.page);
    },
    "drive-pdf-toggle-search": (S) => { S.drive.pdfViewer.searchOpen = !S.drive.pdfViewer.searchOpen; if (!S.drive.pdfViewer.searchOpen) { S.drive.pdfViewer.searchQuery = ""; S.drive.pdfViewer.matchIdx = 0; } },
    "drive-video-play": (S) => { S.drive.videoViewer.playing = !S.drive.videoViewer.playing; },
    "drive-video-skip": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      const dur = (it && it.video && it.video.duration) || 150;
      S.drive.videoViewer.pos = Math.max(0, Math.min(dur, S.drive.videoViewer.pos + Number(el.dataset.delta || 0)));
    },
    "drive-video-cc": (S) => { S.drive.videoViewer.cc = !S.drive.videoViewer.cc; },
    "drive-video-toggle-more": (S) => { S.drive.videoViewer.moreOpen = !S.drive.videoViewer.moreOpen; },
    "drive-video-speed": (S, _el, ctx) => {
      S.drive.videoViewer.speedIdx = (S.drive.videoViewer.speedIdx + 1) % SPEEDS.length;
      ctx.showToast(`Playback speed ${SPEEDS[S.drive.videoViewer.speedIdx]}×`);
    },
    "drive-video-fs": (S) => { S.drive.videoViewer.fullscreen = !S.drive.videoViewer.fullscreen; },
    "drive-audio-play": (S) => { S.drive.audioViewer.playing = !S.drive.audioViewer.playing; },
    "drive-audio-skip": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      const dur = (it && it.audio && it.audio.duration) || 860;
      S.drive.audioViewer.pos = Math.max(0, Math.min(dur, S.drive.audioViewer.pos + Number(el.dataset.delta || 0)));
    },
    "drive-image-zoom": (S) => { S.drive.imageViewer.zoom = S.drive.imageViewer.zoom > 1 ? 1 : 2; },
    "drive-text-toggle-find": (S) => { S.drive.textViewer.findOpen = !S.drive.textViewer.findOpen; if (!S.drive.textViewer.findOpen) S.drive.textViewer.findQuery = ""; },

    // Ask Alpha agentic share approval
    "drive-agent-share-decline": (S, _el, ctx) => { S.drive.agentShareApproval = null; ctx.showToast("Share canceled"); },
    "drive-agent-share-approve": (S, _el, ctx) => {
      const ap = S.drive.agentShareApproval;
      if (ap) {
        const it = getItem(S, ap.fileId);
        if (it) {
          it.shared = true;
          grantAccess(it, { name: ap.email.split("@")[0], email: ap.email, role: ap.role, hue: 198 });
          it.activity = [{ actor: "Alex Rivera (via Ask Alpha)", text: `shared with ${ap.email}`, time: "Just now" }, ...(it.activity || [])];
        }
        ctx.showToast(`Shared ${ap.fileName} with ${ap.email}`);
      }
      S.drive.agentShareApproval = null;
    },
  },

  inputs: {
    "drive-search-query": (S, el) => { S.drive.searchQuery = el.value; },
    "drive-search-custom-start": (S, el) => { S.drive.searchFilters.customStart = el.value; return false; },
    "drive-search-custom-end": (S, el) => { S.drive.searchFilters.customEnd = el.value; return false; },
    "drive-rename-draft": (S, el) => { if (S.drive.renameDialog) S.drive.renameDialog.draft = el.value; return false; },
    "drive-newfolder-draft": (S, el) => { if (S.drive.newFolderDialog) S.drive.newFolderDialog.draft = el.value; return false; },
    "drive-share-email": (S, el) => { if (S.drive.shareScreen) S.drive.shareScreen.emailDraft = el.value; return false; },
    "drive-share-msg": (S, el) => { if (S.drive.shareScreen) S.drive.shareScreen.message = el.value; return false; },
    "drive-details-desc": (S, el) => {
      const it = S.drive.detailsFileId && getItem(S, S.drive.detailsFileId);
      if (it) it.description = el.value;
      return false;
    },
    "drive-act-reply": (S, el) => {
      const ac = S.drive.activities.find((a) => a.id === el.dataset.aid);
      if (ac) ac.replyDraft = el.value;
      return false;
    },
    "drive-doc-body": (S, el) => {
      const it = getItem(S, S.drive.openFileId);
      if (!it || !it.doc) return false;
      const historyButtonsChange = it.doc.undoStack.length === 0 || it.doc.redoStack.length > 0;
      pushDocUndo(it.doc);
      it.doc.body = el.value;
      S.drive.docEditor.dirty = true;
      return historyButtonsChange;
    },
    "drive-doc-find": (S, el) => { S.drive.docEditor.findQuery = el.value; },
    "drive-doc-replace": (S, el) => { S.drive.docEditor.replaceQuery = el.value; return false; },
    "drive-doc-comment-draft": (S, el) => { S.drive.docEditor.commentDraft = el.value; return false; },
    "drive-sheet-fx": (S, el) => { S.drive.sheetEditor.fxDraft = el.value; return false; },
    "drive-sheet-rename-tab": (S, el) => { S.drive.sheetEditor.renameTabDraft = el.value; return false; },
    "drive-sheet-comment-draft": (S, el) => { S.drive.sheetEditor.commentDraft = el.value; return false; },
    "drive-slide-title": (S, el) => { const it = getItem(S, S.drive.openFileId); if (it && it.deck) it.deck.slides[it.deck.activeSlide].title = el.value; return false; },
    "drive-slide-body": (S, el) => { const it = getItem(S, S.drive.openFileId); if (it && it.deck) it.deck.slides[it.deck.activeSlide].body = el.value; return false; },
    "drive-slide-notes": (S, el) => { const it = getItem(S, S.drive.openFileId); if (it && it.deck) it.deck.slides[it.deck.activeSlide].notes = el.value; return false; },
    "drive-slide-comment-draft": (S, el) => { S.drive.slideEditor.commentDraft = el.value; return false; },
    "drive-pdf-search": (S, el) => { S.drive.pdfViewer.searchQuery = el.value; S.drive.pdfViewer.matchIdx = 0; },
    "drive-video-seek": (S, el) => { S.drive.videoViewer.pos = Number(el.value || 0); },
    "drive-audio-seek": (S, el) => { S.drive.audioViewer.pos = Number(el.value || 0); },
    "drive-text-find": (S, el) => { S.drive.textViewer.findQuery = el.value; },
  },

  tick: (S, ctx) => {
    const D = S.drive;
    let dirty = false;
    if (D.uploadProgress) {
      D.uploadProgress.pct = Math.min(100, D.uploadProgress.pct + 35);
      if (D.uploadProgress.pct >= 100) {
        const up = D.uploadProgress;
        const parent = D.tab === "files" ? currentParentId(D) : "root";
        D.items.unshift({
          id: nextId("up"), name: up.name, kind: up.kind, parentId: parent === "sharedDrives" ? "root" : parent,
          starred: false, shared: false, offline: true, trashed: false,
          bytes: up.bytes, modifiedTs: Date.now(), modifiedByMeTs: Date.now(), openedByMeTs: Date.now(),
          modifiedLabel: "Just now", openedLabel: "Just now", reason: "You edited · Just now",
          owner: "Alex Rivera", ownerEmail: activeAccount(S).email, createdLabel: "Dec 11, 2026", description: "",
          generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
          collaborators: [{ name: "Alex Rivera", email: activeAccount(S).email, role: "owner", hue: 264 }],
          activity: [{ actor: "Alex Rivera", text: `uploaded ${up.name}`, time: "Just now" }],
          pdfPages: up.kind === "gpdf" ? [{ title: up.name, body: "Uploaded PDF document ready for preview." }] : undefined,
          textContent: up.kind === "gtext" ? `# ${up.name}\n\nUploaded from Alpha Phone.` : undefined,
        });
        D.uploadProgress = null;
        ctx.showToast(`Uploaded ${up.name}`);
      }
      dirty = true;
    }
    if (D.openFileId && D.videoViewer.playing) {
      const it = getItem(S, D.openFileId);
      const dur = (it && it.video && it.video.duration) || 150;
      D.videoViewer.pos = D.videoViewer.pos + 1 >= dur ? 0 : D.videoViewer.pos + 1;
      dirty = true;
    }
    if (D.openFileId && D.audioViewer.playing) {
      const it = getItem(S, D.openFileId);
      const dur = (it && it.audio && it.audio.duration) || 860;
      D.audioViewer.pos = D.audioViewer.pos + 1 >= dur ? 0 : D.audioViewer.pos + 1;
      dirty = true;
    }
    return dirty;
  },

  scenarios: {
    "*": (S, name) => {
      S.drive = createInitialDriveState();
      if (name === "deletions-undo") {
        S.view = "Drive";
        S.trail = ["Drive"];
        S.dockPill = true;
      }
    },
    "deletions-undo": (S, ctx) => {
      const target = S.drive.items.find((i) => i.id === "txt-config");
      if (target) {
        target.trashed = true;
        ctx.showToast(`Moved "${target.name}" to trash`, "Undo", () => { target.trashed = false; });
      }
    },
  },

  onBack: (S) => {
    if (S.view !== "Drive" || S.assistantDetent !== "Bar") return false;
    const D = S.drive;
    if (D.agentShareApproval) { D.agentShareApproval = null; return true; }
    if (D.deleteForeverId) { D.deleteForeverId = null; return true; }
    if (D.renameDialog) { D.renameDialog = null; return true; }
    if (D.newFolderDialog) { D.newFolderDialog = null; return true; }
    if (D.accountSheetOpen) { D.accountSheetOpen = false; return true; }
    if (D.exportSheet) { D.exportSheet = null; return true; }
    if (D.multiMoreOpen) { D.multiMoreOpen = false; return true; }
    if (D.sortSheetOpen) { D.sortSheetOpen = false; return true; }
    if (D.createMenuOpen) { D.createMenuOpen = false; return true; }
    if (D.uploadSheetOpen) { D.uploadSheetOpen = false; return true; }
    if (D.actionFileId) { D.actionFileId = null; return true; }
    if (D.detailsFileId) { D.detailsFileId = null; return true; }
    if (D.shareScreen) {
      if (D.shareScreen.menu) { D.shareScreen.menu = null; return true; }
      D.shareScreen = null;
      return true;
    }
    if (D.movePicker) {
      if (D.movePicker.stack.length) { D.movePicker.stack = D.movePicker.stack.slice(0, -1); return true; }
      D.movePicker = null;
      return true;
    }
    if (D.openFileId) {
      if (D.videoViewer.moreOpen) { D.videoViewer.moreOpen = false; return true; }
      if (D.slideEditor.presentMode) { D.slideEditor.presentMode = false; return true; }
      if (D.slideEditor.slideActionsIdx !== null || D.slideEditor.layoutOpen || D.slideEditor.insertOpen || D.slideEditor.commentsOpen || D.slideEditor.moreOpen) {
        D.slideEditor.slideActionsIdx = null; D.slideEditor.layoutOpen = false; D.slideEditor.insertOpen = false; D.slideEditor.commentsOpen = false; D.slideEditor.moreOpen = false;
        return true;
      }
      if (D.docEditor.formatOpen || D.docEditor.insertOpen || D.docEditor.commentsOpen || D.docEditor.outlineOpen || D.docEditor.wordCountOpen || D.docEditor.moreOpen) {
        D.docEditor.formatOpen = false; D.docEditor.insertOpen = false; D.docEditor.commentsOpen = false; D.docEditor.outlineOpen = false; D.docEditor.wordCountOpen = false; D.docEditor.moreOpen = false;
        return true;
      }
      if (D.sheetEditor.formatOpen || D.sheetEditor.insertOpen || D.sheetEditor.commentsOpen || D.sheetEditor.allSheetsOpen || D.sheetEditor.moreOpen || D.sheetEditor.tabMenuIdx !== null) {
        D.sheetEditor.formatOpen = false; D.sheetEditor.insertOpen = false; D.sheetEditor.commentsOpen = false; D.sheetEditor.allSheetsOpen = false; D.sheetEditor.moreOpen = false; D.sheetEditor.tabMenuIdx = null;
        return true;
      }
      D.openFileId = null;
      D.videoViewer.playing = false;
      D.audioViewer.playing = false;
      return true;
    }
    if (D.searchFilterSheet) { D.searchFilterSheet = null; return true; }
    if (D.searchOpen) { D.searchOpen = false; return true; }
    if (D.selecting) { D.selecting = false; D.selectedIds = []; return true; }
    if (D.drawerOpen) { D.drawerOpen = false; return true; }
    if (D.drawerSection) { D.drawerSection = null; return true; }
    if (D.tab === "files" && D.folderStack.length > 0) { D.folderStack = D.folderStack.slice(0, -1); return true; }
    if (D.tab !== "home") { D.tab = "home"; return true; }
    return false;
  },

  reply: (S, text, ctx) => {
    const low = String(text || "").toLowerCase();
    const isDriveIntent = S.view === "Drive" || /\b(drive|gdoc|google doc|google sheet|google slide|spreadsheet|keynote|thermal|launch plan|budget)\b/.test(low);
    if (!isDriveIntent) return undefined;

    const D = S.drive;
    const request = withoutAddresses(low);
    const live = D.items.filter((i) => !i.trashed);
    const open = D.openFileId ? getItem(S, D.openFileId) : null;
    const openFirst = open ? [open, ...live] : live;

    if (/\bshare\b/.test(request)) {
      const emailMatch = /([^\s,;]+@[^\s,;]+)/.exec(text);
      const email = emailMatch ? emailMatch[1] : "maya@alphacompute.ai";
      const [, lead, object] = /^(.*?)\bshare\b(.*)$/s.exec(request);
      const [asked, ...recipient] = request.split(/\bwith\b/);
      const target = requestedItem(openFirst, open, lead, [/\b(?:with|for|as|to)\b/, /\b(?:with|for|as)\b/].map((end) => object.split(end)[0]))
        || askedItem(live, asked) || askedItem(live, recipient.join(" "))
        || getItem(S, "sheet-budget");
      if (target) {
        ctx.navTo("Drive");
        D.agentShareApproval = {
          fileId: target.id,
          fileName: target.name,
          email,
          role: low.includes("view") ? "viewer" : low.includes("comment") ? "commenter" : "editor",
        };
        S.assistantDetent = "Bar";
        return {
          text: `Prepared share request for **${target.name}** with \`${email}\` (${D.agentShareApproval.role}). Approve in the confirmation dialog to apply permissions.`,
          steps: [{ label: `Located "${target.name}" in Drive`, done: true }, { label: "Requested user confirmation before sharing", done: true }],
        };
      }
    }

    if (/\b(create|new|make)\b/.test(low) && /\b(doc|document|sheet|spreadsheet|slide|presentation|deck|folder)\b/.test(low)) {
      const nameMatch = /(?:called|named|titled)\s+["']?([^"'.!?]+)["']?/i.exec(text);
      const title = nameMatch ? nameMatch[1].trim() : null;
      ctx.navTo("Drive");
      if (/\bfolder\b/.test(low)) {
        const fname = title || "New Project Folder";
        D.items.unshift({
          id: nextId("fld"), name: fname, kind: "folder", parentId: "root",
          starred: false, shared: false, offline: false, trashed: false,
          bytes: 0, modifiedTs: Date.now(), modifiedByMeTs: Date.now(), openedByMeTs: Date.now(),
          modifiedLabel: "Just now", openedLabel: "Just now", reason: "You edited · Just now",
          owner: "Alex Rivera", ownerEmail: activeAccount(S).email, createdLabel: "Dec 11, 2026", description: "",
          generalAccess: "restricted", linkRole: "viewer", accessProposals: [],
          collaborators: [{ name: "Alex Rivera", email: activeAccount(S).email, role: "owner", hue: 264 }],
          activity: [],
        });
        D.tab = "files"; D.filesSub = "myDrive"; D.folderStack = [];
        return { text: `Created folder **${fname}** in My Drive.` };
      }
      const kind = /\b(sheet|spreadsheet)\b/.test(low) ? "gsheet" : /\b(slide|presentation|deck)\b/.test(low) ? "gslide" : "gdoc";
      const created = createWorkspaceFile(S, kind, title || undefined);
      return {
        text: `Created **${created.name}** and opened it in ${kindLabel(kind)}.`,
        steps: [{ label: `Created ${kindLabel(kind)} in My Drive`, done: true }],
      };
    }

    if (/\bsummarize\b/.test(request)) {
      const files = openFirst.filter((f) => f.kind !== "folder" && f.kind !== "sharedDrive");
      const [, lead, object] = /^(.*?)\bsummarize\b(.*)$/s.exec(request);
      const target = requestedItem(files, open, lead, [object.split(/\bfor\b/)[0], object])
        || askedItem(files, request)
        || getItem(S, "doc-launch");
      if (target) {
        if (target.id === "doc-launch") {
          return {
            text: `Summary of **${target.name}**:\n- **Dec 12**: EVT thermal sign-off (38.4°C peak passed)\n- **Dec 15**: Carrier VoLTE certification lock\n- **Dec 18**: Pilot OTA rollout to 500 devices\n- **Dec 22**: Press embargo lift & keynote`,
            steps: [{ label: `Read "${target.name}" from Google Drive`, done: true }],
          };
        }
        if (target.id === "pdf-thermal") {
          return {
            text: `Summary of **${target.name}**:\n- **Result**: PASS (38.4°C peak vs 42.0°C ceiling)\n- **Delta**: Vapor chamber Rev C lowered hotspots by 2.3°C\n- **Sign-off**: Approved by Maya Chen for 500-unit pilot CNC batch`,
            steps: [{ label: `Read 4 pages of "${target.name}"`, done: true }],
          };
        }
        return {
          text: `Summary of **${target.name}** (${kindLabel(target.kind)}, modified ${target.modifiedLabel}): owned by ${target.owner}, ${target.collaborators ? target.collaborators.length : 1} collaborator(s).`,
          steps: [{ label: `Inspected "${target.name}"`, done: true }],
        };
      }
    }

    if (/\b(open|find|show|search)\b/.test(low)) {
      const match = askedItem(live, request);
      if (match) {
        ctx.navTo("Drive");
        openFileInDrive(S, match.id, ctx);
        return {
          text: `Opened **${match.name}** in Google Drive.`,
          steps: [{ label: `Found "${match.name}" in Drive`, done: true }],
        };
      }
      if (low.includes("drive")) {
        ctx.navTo("Drive");
        return { text: "Opened **Google Drive**." };
      }
    }

    return undefined;
  },
});
})();
