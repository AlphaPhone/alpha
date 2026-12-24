// spec/app/drive/index.md, "Story: Browse my Google Drive"; spec/app/drive/viewer.md, "Story: Open, view and edit Drive files safely"; spec/app/drive/sharing.md, "Story: Share files, resolve access proposals and manage permissions safely"; spec/app/drive/agent.md, "Story: Execute approved Drive actions with phone-verified cards, live revocation, untrusted-data framing and strict bounds"
import { DRIVE_MIME_TYPES } from "@elizaos/plugin-drive-client";
import { readJsonBody, type Route } from "./routes.ts";

export interface FakeDriveAccount {
  configured: boolean;
  connected: boolean;
  reason: string;
  identity: { id?: string | null; email: string; name?: string | null } | null;
  linkedAt?: string | null;
  grantedCapabilities: string[];
  connectionId: string | null;
}

export interface FakeDriveFile {
  id: string;
  name: string;
  mimeType: string;
  size: number | null;
  parents: string[];
  driveId: string | null;
  starred: boolean;
  trashed: boolean;
  shared: boolean;
  ownedByMe: boolean;
  createdTime: string;
  modifiedTime: string;
  modifiedByMeTime?: string | null;
  viewedByMeTime?: string | null;
  sharedWithMeTime?: string | null;
  headRevisionId: string;
  description: string | null;
  webViewLink: string;
  quotaBytesUsed?: number | null;
  owners: Array<{ displayName: string; emailAddress: string; me: boolean }>;
  lastModifyingUser: { displayName: string; emailAddress: string; me: boolean } | null;
  capabilities: {
    canEdit: boolean;
    canComment: boolean;
    canShare: boolean;
    canCopy: boolean;
    canDelete: boolean;
    canTrash: boolean;
    canUntrash: boolean;
    canDownload: boolean;
    canRename: boolean;
    canMoveItemWithinDrive: boolean;
    canAddChildren: boolean;
    canDeleteChildren: boolean;
  };
}

export interface FakeDrivePermission {
  id: string;
  type: "user" | "group" | "domain" | "anyone";
  role: "owner" | "organizer" | "fileOrganizer" | "writer" | "commenter" | "reader";
  emailAddress?: string | null;
  displayName?: string | null;
  deleted?: boolean;
}

export interface FakeDriveProposal {
  proposalId: string;
  fileId: string;
  requesterEmailAddress: string;
  requestMessage?: string | null;
  createTime: string;
  rolesAndViews: Array<{ role: "writer" | "commenter" | "reader"; view?: string | null }>;
}

export interface FakeDriveComment {
  id: string;
  content: string;
  author: { displayName: string; emailAddress: string; me: boolean };
  createdTime: string;
  modifiedTime: string;
  resolved: boolean;
  deleted: boolean;
  anchor?: string | null;
  replies: Array<{
    id: string;
    content: string;
    author: { displayName: string; emailAddress: string; me: boolean };
    createdTime: string;
  }>;
}

export interface DriveScene {
  /** When set, `driveRoutes` answers `/api/v1/eliza/google/accounts` and `/connect/initiate` from here. */
  accounts?: FakeDriveAccount[];
  readonly files: FakeDriveFile[];
  readonly sharedDrives: Array<{ id: string; name: string; createdTime: string }>;
  readonly contents: Map<string, { mimeType: string; bytes: Uint8Array }>;
  readonly docs: Map<string, { documentId: string; title: string; revisionId: string; text: string }>;
  readonly sheets: Map<string, { spreadsheetId: string; title: string; tabs: FakeSheetTab[] }>;
  readonly slides: Map<string, { presentationId: string; title: string; revisionId: string; slides: Array<{ objectId: string; title: string; body: string; notes: string }> }>;
  readonly permissions: Map<string, FakeDrivePermission[]>;
  readonly proposals: Map<string, FakeDriveProposal[]>;
  readonly comments: Map<string, FakeDriveComment[]>;
  readonly exportTooLargeIds: Set<string>;
  readonly abuseFlaggedIds: Set<string>;
  readonly failRevokePermissionIds: Set<string>;
  /** Files Drive refuses the next change or read of, once. */
  readonly refuseOnceIds: Set<string>;
  /** Files Drive copies the next time without its answer reaching the cloud. */
  readonly unansweredCopyIds: Set<string>;
  /** Spreadsheets whose cells Drive fails to read, once. */
  readonly unreadSheetIds: Set<string>;
  uploadReceiptOffset?: number;
  readonly rateLimitOnceIds: Set<string>;
  listGate?: Promise<void>;
  /** Drops the connection of the next upload chunk, before Drive has it. */
  dropNextChunk?: boolean;
  readonly recordedRequests: Array<{ method: string; path: string; body?: unknown }>;
  readonly connectCapabilities: string[][];
  storageUsed: number;
  storageLimit: number;
  offline: boolean;
  nextId: number;
}

function toBase64(bytes: Uint8Array): string {
  const parts: string[] = [];
  for (let i = 0; i < bytes.byteLength; i += 0x8000) {
    parts.push(String.fromCharCode(...bytes.subarray(i, Math.min(bytes.byteLength, i + 0x8000))));
  }
  return btoa(parts.join(""));
}

function fromBase64(b64: string): Uint8Array {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i += 1) out[i] = bin.charCodeAt(i);
  return out;
}

function str(value: unknown, fallback = ""): string {
  return typeof value === "string" ? value : fallback;
}

type BatchRequest = Record<string, Record<string, unknown>>;
/** `formats` holds each formatted cell's set fields, by "row,column" and then by the field's path; `results` what each formula shows. */
type FakeSheetTab = { sheetId: number; title: string; values: string[][]; formats?: Record<string, Record<string, unknown>>; results?: Record<string, string> };
type FakeSlide = { objectId: string; title: string; body: string; notes: string };

const badRequest = () => Response.json({ error: "invalid_argument", reason: "invalid_argument" }, { status: 400 });

const replacedAll = (text: string, { containsText, replaceText }: Record<string, unknown>) =>
  text.replaceAll(str((containsText as { text?: string } | undefined)?.text), str(replaceText));

/** A document's content as Google sends it: `text` holds "\f" for a page break and "\uFFFC" for an image, and ends with a newline. */
function docContent(text: string) {
  const elements = [...`${text}\n`.matchAll(/\f|\uFFFC|[^\f\uFFFC]+/gu)].map(({ 0: content, index }) => ({
    startIndex: index + 1,
    endIndex: index + 1 + content.length,
    ...(content === "\f" ? { pageBreak: {} } : content === "\uFFFC" ? { inlineObjectElement: { inlineObjectId: "kix.image" } } : { textRun: { content } }),
  }));
  return [{ paragraph: { elements } }];
}

/** The document's text after Google runs `requests` in order, or nothing when it refuses one. */
function editedDoc(text: string, requests: readonly BatchRequest[]): string | undefined {
  let now = text;
  for (const { insertText, insertPageBreak, deleteContentRange, replaceAllText } of requests) {
    const insert = insertText ?? insertPageBreak;
    if (insert) {
      const at = Number((insert.location as { index?: number } | undefined)?.index) - 1;
      if (!(at >= 0 && at <= now.length)) return undefined;
      now = `${now.slice(0, at)}${insertText ? str(insertText.text) : "\f\n"}${now.slice(at)}`;
    } else if (deleteContentRange) {
      const { startIndex, endIndex } = deleteContentRange.range as { startIndex: number; endIndex: number };
      if (startIndex < 1 || endIndex <= startIndex || endIndex - 1 > now.length) return undefined;
      now = `${now.slice(0, startIndex - 1)}${now.slice(endIndex - 1)}`;
    } else if (replaceAllText) now = replacedAll(now, replaceAllText);
  }
  return now;
}

/** The spreadsheet's tabs after Google runs `requests` in order, or nothing when it refuses one. */
function editedTabs(tabs: readonly FakeSheetTab[], requests: readonly BatchRequest[]): FakeSheetTab[] | undefined {
  const now = structuredClone([...tabs]);
  const tabOf = (sheetId: unknown) => now.find((tab) => tab.sheetId === sheetId);
  const taken = (sheetId: unknown, title: unknown) => now.some((tab) => tab.sheetId === sheetId || tab.title.toLowerCase() === str(title).toLowerCase());
  for (const { addSheet, duplicateSheet, deleteSheet, updateSheetProperties, insertDimension, deleteDimension, sortRange, repeatCell } of requests) {
    if (addSheet) {
      const { sheetId, title } = addSheet.properties as { sheetId?: number; title: string };
      const id = sheetId ?? 1_000 + now.length;
      if (taken(id, title)) return undefined;
      now.push({ sheetId: id, title, values: [] });
    } else if (duplicateSheet) {
      const source = tabOf(duplicateSheet.sourceSheetId);
      const id = Number(duplicateSheet.newSheetId ?? 2_000 + now.length);
      if (!source || taken(id, duplicateSheet.newSheetName)) return undefined;
      now.push({ sheetId: id, title: str(duplicateSheet.newSheetName), values: structuredClone(source.values) });
    } else if (deleteSheet) {
      const at = now.findIndex((tab) => tab.sheetId === deleteSheet.sheetId);
      if (at < 0) return undefined;
      now.splice(at, 1);
    } else if (updateSheetProperties) {
      const { sheetId, title } = updateSheetProperties.properties as { sheetId: number; title?: string };
      const tab = tabOf(sheetId);
      if (!tab) return undefined;
      if (title !== undefined) tab.title = title;
    } else if (insertDimension) {
      const { sheetId, dimension, startIndex } = insertDimension.range as { sheetId: number; dimension: string; startIndex: number };
      const tab = tabOf(sheetId);
      if (!tab) return undefined;
      if (dimension === "ROWS") tab.values.splice(startIndex, 0, []);
      else for (const row of tab.values) row.splice(startIndex, 0, "");
    } else if (deleteDimension) {
      const { sheetId, dimension, startIndex, endIndex } = deleteDimension.range as { sheetId: number; dimension: string; startIndex: number; endIndex: number };
      const tab = tabOf(sheetId);
      if (!tab) return undefined;
      for (const line of dimension === "ROWS" ? [tab.values] : tab.values) line.splice(startIndex, endIndex - startIndex);
    } else if (sortRange) {
      const { sheetId, startRowIndex, endRowIndex } = sortRange.range as { sheetId: number; startRowIndex: number; endRowIndex: number };
      const [{ dimensionIndex, sortOrder }] = sortRange.sortSpecs as { dimensionIndex: number; sortOrder: string }[];
      const tab = tabOf(sheetId);
      if (!tab) return undefined;
      const sorted = tab.values.slice(startRowIndex, endRowIndex)
        .sort((a, b) => (a[dimensionIndex] ?? "").localeCompare(b[dimensionIndex] ?? "") * (sortOrder === "DESCENDING" ? -1 : 1));
      tab.values.splice(startRowIndex, sorted.length, ...sorted);
    } else if (repeatCell) {
      const { sheetId, startRowIndex, startColumnIndex } = repeatCell.range as { sheetId: number; startRowIndex: number; startColumnIndex: number };
      const tab = tabOf(sheetId);
      const masked = str(repeatCell.fields).split(",");
      if (!tab || masked.includes("")) return undefined;
      const key = `${startRowIndex},${startColumnIndex}`;
      const format = Object.fromEntries(Object.entries(tab.formats?.[key] ?? {}).filter(([field]) => !masked.some((path) => `${field}.`.startsWith(`${path}.`))));
      for (const path of masked) {
        const value = path.split(".").reduce<unknown>((part, name) => (part as Record<string, unknown> | undefined)?.[name], repeatCell.cell);
        if (value !== undefined) format[path] = value;
      }
      tab.formats = { ...tab.formats, [key]: format };
    }
  }
  return now;
}

/** The deck after Google runs `requests` in order, or nothing when it refuses one. */
function editedSlides(slides: readonly FakeSlide[], requests: readonly BatchRequest[]): FakeSlide[] | undefined {
  let now = structuredClone([...slides]);
  const boxes = ["title", "body", "notes"] as const;
  const box = (objectId: unknown) => {
    for (const slide of now) for (const field of boxes) if (objectId === `${slide.objectId}-${field}`) return { slide, field };
    return undefined;
  };
  for (const { insertText, deleteText, replaceAllText, createSlide, duplicateObject, deleteObject, updateSlidesPosition, updatePageProperties } of requests) {
    if (insertText || deleteText) {
      const found = box((insertText ?? deleteText).objectId);
      if (!found || (deleteText && found.slide[found.field] === "")) return undefined;
      found.slide[found.field] = insertText ? `${str(insertText.text)}${found.slide[found.field]}` : "";
    } else if (replaceAllText) {
      for (const slide of now) for (const field of boxes) slide[field] = replacedAll(slide[field], replaceAllText);
    } else if (createSlide) {
      const objectId = str(createSlide.objectId, `g${now.length}`);
      if (now.some((slide) => slide.objectId === objectId)) return undefined;
      now.splice(Number(createSlide.insertionIndex ?? now.length), 0, { objectId, title: "", body: "", notes: "" });
    } else if (duplicateObject) {
      const at = now.findIndex((slide) => slide.objectId === duplicateObject.objectId);
      if (at < 0) return undefined;
      const ids = duplicateObject.objectIds as Record<string, string> | undefined;
      now.splice(at + 1, 0, { ...now[at], objectId: ids?.[now[at].objectId] ?? `g${now.length}` });
    } else if (deleteObject) {
      if (!now.some((slide) => slide.objectId === deleteObject.objectId)) return undefined;
      now = now.filter((slide) => slide.objectId !== deleteObject.objectId);
    } else if (updateSlidesPosition) {
      const moving = updateSlidesPosition.slideObjectIds as string[];
      const at = Number(updateSlidesPosition.insertionIndex);
      if (at > now.length || moving.some((id) => !now.some((slide) => slide.objectId === id))) return undefined;
      const stays = (slide: FakeSlide) => !moving.includes(slide.objectId);
      now = [...now.slice(0, at).filter(stays), ...now.filter((slide) => !stays(slide)), ...now.slice(at).filter(stays)];
    } else if (updatePageProperties && !now.some((slide) => slide.objectId === updatePageProperties.objectId)) return undefined;
  }
  return now;
}

function defaultFile(partial: Partial<FakeDriveFile> & Pick<FakeDriveFile, "id" | "name" | "mimeType">): FakeDriveFile {
  return {
    size: 2048,
    parents: ["root"],
    driveId: null,
    starred: false,
    trashed: false,
    shared: false,
    ownedByMe: true,
    createdTime: "2026-11-01T10:00:00Z",
    modifiedTime: "2026-12-01T12:00:00Z",
    viewedByMeTime: "2026-12-05T12:00:00Z",
    headRevisionId: "rev-1",
    description: "",
    webViewLink: `https://drive.google.com/file/d/${partial.id}/view`,
    quotaBytesUsed: partial.size ?? 2048,
    owners: [{ displayName: "Alex Owner", emailAddress: "owner@alpha.test", me: true }],
    lastModifyingUser: { displayName: "Alex Owner", emailAddress: "owner@alpha.test", me: true },
    capabilities: {
      canEdit: true,
      canComment: true,
      canShare: true,
      canCopy: true,
      canDelete: true,
      canTrash: true,
      canUntrash: true,
      canDownload: true,
      canRename: true,
      canMoveItemWithinDrive: true,
      canAddChildren: true,
      canDeleteChildren: true,
    },
    ...partial,
  };
}

/** Seed a realistic Google Drive scene with folders, Docs, Sheets, Slides, PDF, video, audio, image, text, HTML, shared drive, and trash. */
export function driveScene(): DriveScene {
  const enc = new TextEncoder();
  const files: FakeDriveFile[] = [
    defaultFile({ id: "folder-projects", name: "Projects", mimeType: DRIVE_MIME_TYPES.folder, size: null, starred: true }),
    defaultFile({ id: "doc-q4", name: "Q4 Strategy Plan", mimeType: DRIVE_MIME_TYPES.doc, size: 12_000, parents: ["root"], starred: true, shared: true }),
    defaultFile({ id: "sheet-budget", name: "2026 Budget", mimeType: DRIVE_MIME_TYPES.sheet, size: 8_400, parents: ["root"] }),
    defaultFile({ id: "slide-pitch", name: "Launch Deck", mimeType: DRIVE_MIME_TYPES.slide, size: 18_500, parents: ["root"] }),
    defaultFile({ id: "pdf-handbook", name: "Handbook.pdf", mimeType: DRIVE_MIME_TYPES.pdf, size: 42_000, parents: ["folder-projects"] }),
    defaultFile({ id: "img-diagram", name: "Architecture.png", mimeType: DRIVE_MIME_TYPES.png, size: 15_000, parents: ["root"] }),
    defaultFile({ id: "vid-demo", name: "Product Demo.mp4", mimeType: "video/mp4", size: 4_200_000, parents: ["root"] }),
    defaultFile({ id: "aud-memo", name: "Voice Memo.mp3", mimeType: "audio/mpeg", size: 1_200_000, parents: ["root"] }),
    defaultFile({ id: "txt-notes", name: "README.txt", mimeType: DRIVE_MIME_TYPES.plainText, size: 512, parents: ["root"] }),
    defaultFile({ id: "html-report", name: "Report.html", mimeType: DRIVE_MIME_TYPES.html, size: 1024, parents: ["root"] }),
    defaultFile({ id: "doc-shared", name: "Partner Spec", mimeType: DRIVE_MIME_TYPES.doc, size: 6000, parents: ["root"], shared: true, ownedByMe: false, sharedWithMeTime: "2026-12-03T09:00:00Z" }),
    defaultFile({ id: "bin-flagged", name: "Suspicious.bin", mimeType: "application/octet-stream", size: 4096, parents: ["root"] }),
    defaultFile({ id: "doc-old", name: "Old Draft", mimeType: DRIVE_MIME_TYPES.doc, size: 4096, parents: ["root"], trashed: true }),
  ];

  const contents = new Map<string, { mimeType: string; bytes: Uint8Array }>([
    ["pdf-handbook", { mimeType: DRIVE_MIME_TYPES.pdf, bytes: enc.encode("%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF") }],
    ["img-diagram", { mimeType: DRIVE_MIME_TYPES.png, bytes: new Uint8Array([137, 80, 78, 71, 13, 10, 26, 10]) }],
    ["vid-demo", { mimeType: "video/mp4", bytes: new Uint8Array([0, 0, 0, 24, 102, 116, 121, 112]) }],
    ["aud-memo", { mimeType: "audio/mpeg", bytes: new Uint8Array([73, 68, 51, 3, 0, 0, 0, 0]) }],
    ["txt-notes", { mimeType: DRIVE_MIME_TYPES.plainText, bytes: enc.encode("Alpha Drive plain text readme\nLine two for search") }],
    ["html-report", { mimeType: DRIVE_MIME_TYPES.html, bytes: enc.encode("<h1>Quarterly Report</h1><script>window.__xss=1</script><p>Revenue up 24%</p>") }],
    ["bin-flagged", { mimeType: "application/octet-stream", bytes: enc.encode("binary-payload") }],
  ]);

  const docs = new Map([
    ["doc-q4", { documentId: "doc-q4", title: "Q4 Strategy Plan", revisionId: "rev-1", text: "Executive summary for Q4 goals." }],
    ["doc-shared", { documentId: "doc-shared", title: "Partner Spec", revisionId: "rev-1", text: "Shared partner integration milestones." }],
  ]);

  const sheets = new Map([
    ["sheet-budget", {
      spreadsheetId: "sheet-budget",
      title: "2026 Budget",
      tabs: [
        { sheetId: 0, title: "Summary", values: [["Category", "Q1", "Q2"], ["Engineering", "120000", "130000"], ["Design", "45000", "48000"]] },
        { sheetId: 1, title: "Details", values: [["Item", "Cost"], ["Cloud", "12000"]] },
      ],
    }],
  ]);

  const slides = new Map([
    ["slide-pitch", {
      presentationId: "slide-pitch",
      title: "Launch Deck",
      revisionId: "rev-1",
      slides: [
        { objectId: "s1", title: "Alpha Phone", body: "Personal agent phone", notes: "Welcome everyone" },
        { objectId: "s2", title: "Google Drive", body: "Native Docs, Sheets, Slides", notes: "Show live editing" },
      ],
    }],
  ]);

  const permissions = new Map<string, FakeDrivePermission[]>([
    ["doc-q4", [
      { id: "perm-owner", type: "user", role: "owner", emailAddress: "owner@alpha.test", displayName: "Alex Owner" },
      { id: "perm-maya", type: "user", role: "writer", emailAddress: "maya@alpha.test", displayName: "Maya Lin" },
    ]],
  ]);

  const proposals = new Map<string, FakeDriveProposal[]>([
    ["doc-q4", [
      {
        proposalId: "prop-1",
        fileId: "doc-q4",
        requesterEmailAddress: "sam@partner.io",
        requestMessage: "Need to review Q4 milestones",
        createTime: "2026-12-06T14:00:00Z",
        rolesAndViews: [{ role: "commenter", view: null }],
      },
    ]],
  ]);

  const comments = new Map<string, FakeDriveComment[]>([
    ["doc-q4", [
      {
        id: "com-1",
        content: "Can we confirm the launch date?",
        author: { displayName: "Maya Lin", emailAddress: "maya@alpha.test", me: false },
        createdTime: "2026-12-05T10:00:00Z",
        modifiedTime: "2026-12-05T10:00:00Z",
        resolved: false,
        deleted: false,
        replies: [],
      },
    ]],
  ]);

  return {
    files,
    sharedDrives: [{ id: "sd-eng", name: "Engineering Team", createdTime: "2026-01-10T00:00:00Z" }],
    contents,
    docs,
    sheets,
    slides,
    permissions,
    proposals,
    comments,
    exportTooLargeIds: new Set(),
    abuseFlaggedIds: new Set(["bin-flagged"]),
    failRevokePermissionIds: new Set(),
    refuseOnceIds: new Set(),
    unansweredCopyIds: new Set(),
    unreadSheetIds: new Set(),
    rateLimitOnceIds: new Set(),
    recordedRequests: [],
    connectCapabilities: [],
    storageUsed: Math.round(3.3 * 1024 ** 3),
    storageLimit: 15 * 1024 ** 3,
    offline: false,
    nextId: 100,
  };
}

/** Network-boundary fake routes for `/api/v1/eliza/google/drive/**` (and Google accounts when configured on `scene`). */
export function driveRoutes(scene: DriveScene): Route[] {
  const resumableSessions = new Map<string, { name: string; mimeType: string; totalBytes: number; parents: string[]; chunks: Uint8Array[]; uploadedBytes: number }>();

  return [
    (request, url) => {
      if (scene.accounts === undefined) return undefined;
      if (request.method === "GET" && url.pathname === "/api/v1/eliza/google/accounts") {
        if (scene.offline) return new Response(null, { status: 503 });
        return Response.json(scene.accounts);
      }
      if (request.method === "POST" && url.pathname === "/api/v1/eliza/google/connect/initiate") {
        return (async () => {
          const body = await readJsonBody(request);
          const caps = Array.isArray(body.capabilities) ? body.capabilities.map(String) : [];
          scene.connectCapabilities.push(caps);
          return Response.json({ authUrl: "https://accounts.google.com/o/oauth2/v2/auth?state=drive-upgrade" });
        })();
      }
      return undefined;
    },
    (request, url) => {
      if (!url.pathname.startsWith("/api/v1/eliza/google/drive")) return undefined;
      if (scene.offline) return new Response(JSON.stringify({ error: "offline", reason: "network_offline" }), { status: 503 });

      const sub = url.pathname.slice("/api/v1/eliza/google/drive".length);

      return (async () => {
        const body = request.method === "GET" || request.method === "DELETE" ? undefined : await readJsonBody(request);
        scene.recordedRequests.push({ method: request.method, path: `${sub}${url.search}`, ...(body ? { body } : {}) });

        if (scene.refuseOnceIds.delete(/^\/files\/([^/]+)/u.exec(sub)?.[1] ?? "")) return Response.json({ error: "rate_limited", retryAfterSeconds: 1 }, { status: 429 });

        if (request.method === "GET" && sub === "/about") {
          return Response.json({
            user: { displayName: "Alex Owner", emailAddress: "owner@alpha.test", me: true },
            storageQuota: { limit: scene.storageLimit, usage: scene.storageUsed, usageInDrive: scene.storageUsed, usageInDriveTrash: 4096 },
            canCreateDrives: true,
            folderColorPalette: [],
            exportFormats: {},
            importFormats: {},
          });
        }

        if (request.method === "GET" && sub === "/drives") {
          return Response.json({ drives: scene.sharedDrives, nextPageToken: null });
        }

        if (request.method === "GET" && sub === "/files") {
          const trashedParam = url.searchParams.get("trashed");
          const starredParam = url.searchParams.get("starred");
          const sharedParam = url.searchParams.get("sharedWithMe");
          const parentId = url.searchParams.get("parentId");
          const driveId = url.searchParams.get("driveId");
          const mimeType = url.searchParams.get("mimeType");
          const excludeFolders = url.searchParams.get("excludeFolders") === "true";
          const fullText = url.searchParams.get("fullTextContains")?.toLowerCase();
          const ownerEmail = url.searchParams.get("ownerEmail")?.toLowerCase();
          const modifiedAfter = url.searchParams.get("modifiedAfter");
          const modifiedBefore = url.searchParams.get("modifiedBefore");
          const pageSize = Number(url.searchParams.get("pageSize") ?? "50");
          const pageToken = url.searchParams.get("pageToken");
          if (scene.listGate) await scene.listGate;

          let list = scene.files.filter((f) => {
            if (trashedParam === "true" && !f.trashed) return false;
            if (trashedParam === "false" && f.trashed) return false;
            if (starredParam === "true" && !f.starred) return false;
            if (sharedParam === "true" && !(f.shared && !f.ownedByMe)) return false;
            if (driveId && f.driveId !== driveId) return false;
            if (parentId && !f.parents.includes(parentId)) return false;
            if (excludeFolders && f.mimeType === DRIVE_MIME_TYPES.folder) return false;
            if (mimeType && f.mimeType !== mimeType) return false;
            if (fullText && !f.name.toLowerCase().includes(fullText)) return false;
            if (ownerEmail && !f.owners.some((o) => o.emailAddress.toLowerCase() === ownerEmail)) return false;
            if (modifiedAfter && Date.parse(f.modifiedTime) <= Date.parse(modifiedAfter)) return false;
            if (modifiedBefore && Date.parse(f.modifiedTime) >= Date.parse(modifiedBefore)) return false;
            return true;
          });
          const orderBy = url.searchParams.get("orderBy") ?? "recency desc";
          if (orderBy === "folder,modifiedTime") return badRequest();
          const [field, direction] = orderBy.replace("folder,", "").split(" ");
          if (field !== "recency") {
            const keyOf = (file: FakeDriveFile) => String(file[field as "name" | "modifiedTime" | "modifiedByMeTime" | "viewedByMeTime" | "sharedWithMeTime" | "quotaBytesUsed"] ?? "");
            list = list.sort((a, b) => keyOf(a).localeCompare(keyOf(b), undefined, { numeric: field === "quotaBytesUsed" }) * (direction === "desc" ? -1 : 1));
          }
          const offset = pageToken ? Number(pageToken) || 0 : 0;
          const sliced = list.slice(offset, offset + pageSize);
          const next = offset + pageSize < list.length ? String(offset + pageSize) : null;
          return Response.json({ files: sliced, nextPageToken: next, incompleteSearch: false });
        }

        if (request.method === "POST" && sub === "/files") {
          const id = `file-${++scene.nextId}`;
          const name = str(body?.name, "Untitled");
          const mimeType = str(body?.mimeType, DRIVE_MIME_TYPES.doc);
          const parents = Array.isArray(body?.parents) ? body.parents.map(String) : ["root"];
          const created = defaultFile({ id, name, mimeType, parents, size: mimeType === DRIVE_MIME_TYPES.folder ? null : 1024 });
          scene.files.unshift(created);
          if (mimeType === DRIVE_MIME_TYPES.doc) scene.docs.set(id, { documentId: id, title: name, revisionId: "rev-1", text: "" });
          if (mimeType === DRIVE_MIME_TYPES.sheet) scene.sheets.set(id, { spreadsheetId: id, title: name, tabs: [{ sheetId: 0, title: "Sheet1", values: [["", ""]] }] });
          if (mimeType === DRIVE_MIME_TYPES.slide) scene.slides.set(id, { presentationId: id, title: name, revisionId: "rev-1", slides: [{ objectId: "s1", title: name, body: "", notes: "" }] });
          return Response.json({ file: created });
        }

        if (request.method === "POST" && sub === "/files/upload") {
          const id = `upload-${++scene.nextId}`;
          const bytes = fromBase64(str(body?.dataBase64));
          const created = defaultFile({
            id,
            name: str(body?.name, "Uploaded file"),
            mimeType: str(body?.mimeType, "application/octet-stream"),
            parents: Array.isArray(body?.parents) ? body.parents.map(String) : ["root"],
            size: bytes.byteLength,
          });
          scene.files.unshift(created);
          scene.contents.set(id, { mimeType: created.mimeType, bytes });
          return Response.json({ file: created });
        }

        if (request.method === "POST" && sub === "/uploads/sessions") {
          const token = `sess-${++scene.nextId}`;
          resumableSessions.set(token, {
            name: str(body?.name, "Large file"),
            mimeType: str(body?.mimeType, "application/octet-stream"),
            totalBytes: Number(body?.totalBytes ?? 0),
            parents: Array.isArray(body?.parents) ? body.parents.map(String) : ["root"],
            chunks: [],
            uploadedBytes: 0,
          });
          return Response.json({ sessionToken: token, totalBytes: Number(body?.totalBytes ?? 0), chunkQuantum: 262144, maxChunkBytes: 1048576 });
        }

        if (request.method === "POST" && sub === "/uploads/chunks") {
          if (scene.dropNextChunk) {
            scene.dropNextChunk = false;
            throw new TypeError("Failed to fetch");
          }
          const token = str(body?.sessionToken);
          const sess = resumableSessions.get(token);
          if (!sess) return Response.json({ error: "not_found" }, { status: 404 });
          const b64 = str(body?.dataBase64);
          const bytes = b64 ? fromBase64(b64) : new Uint8Array(0);
          sess.chunks.push(bytes);
          sess.uploadedBytes += bytes.byteLength;
          if (sess.uploadedBytes >= sess.totalBytes) {
            const id = `resumable-${++scene.nextId}`;
            const created = defaultFile({ id, name: sess.name, mimeType: sess.mimeType, parents: sess.parents, size: sess.totalBytes });
            scene.files.unshift(created);
            resumableSessions.delete(token);
            return Response.json({ complete: true, uploadedBytes: sess.uploadedBytes, file: created });
          }
          return Response.json({ complete: false, uploadedBytes: scene.uploadReceiptOffset ?? sess.uploadedBytes, file: null });
        }

        if (request.method === "DELETE" && sub === "/trash") {
          if (url.searchParams.get("ownerConfirmed") !== "true") {
            return Response.json({ error: "owner_confirmation_required" }, { status: 400 });
          }
          for (let i = scene.files.length - 1; i >= 0; i -= 1) {
            if (scene.files[i].trashed) scene.files.splice(i, 1);
          }
          return Response.json({ ok: true });
        }

        const docBatchMatch = /^\/docs\/([^/]+)\/batch-update$/u.exec(sub);
        if (request.method === "POST" && docBatchMatch) {
          const id = docBatchMatch[1];
          const doc = scene.docs.get(id);
          if (!doc) return Response.json({ error: "not_found" }, { status: 404 });
          if (body?.requiredRevisionId && body.requiredRevisionId !== doc.revisionId) {
            return Response.json({ error: "stale_revision", reason: "revision_mismatch" }, { status: 412 });
          }
          const text = editedDoc(doc.text, body?.requests as BatchRequest[]);
          if (text === undefined) return badRequest();
          doc.text = text;
          doc.revisionId = `rev-${++scene.nextId}`;
          return Response.json({ documentId: id, writeControl: { requiredRevisionId: doc.revisionId }, replies: [] });
        }

        const docGetMatch = /^\/docs\/([^/]+)$/u.exec(sub);
        if (request.method === "GET" && docGetMatch) {
          const id = docGetMatch[1];
          const doc = scene.docs.get(id);
          if (!doc) return Response.json({ error: "not_found" }, { status: 404 });
          return Response.json({
            document: {
              documentId: doc.documentId,
              title: doc.title,
              revisionId: doc.revisionId,
              body: { content: docContent(doc.text) },
            },
          });
        }

        const sheetValuesUpdate = /^\/sheets\/([^/]+)\/values\/update$/u.exec(sub);
        if (request.method === "POST" && sheetValuesUpdate) {
          const id = sheetValuesUpdate[1];
          if (scene.rateLimitOnceIds.delete(id)) {
            return Response.json({ error: "rate_limited", retryAfterSeconds: 1 }, { status: 429 });
          }
          const [, title, column, row] = /^'?(.+?)'?!([A-Z])(\d+)$/u.exec(str(body?.range)) ?? [];
          const values = scene.sheets.get(id)?.tabs.find((tab) => tab.title === title)?.values;
          if (values === undefined) return badRequest();
          while (values.length < Number(row)) values.push([]);
          const cells = values[Number(row) - 1];
          while (cells.length < column.charCodeAt(0) - 64) cells.push("");
          cells[column.charCodeAt(0) - 65] = String((body?.values as unknown[][])[0][0]);
          return Response.json({ spreadsheetId: id, updatedRange: str(body?.range, "Sheet1!A1"), updatedRows: 1, updatedColumns: 1, updatedCells: 1 });
        }

        const sheetBatchMatch = /^\/sheets\/([^/]+)\/batch-update$/u.exec(sub);
        if (request.method === "POST" && sheetBatchMatch) {
          const sheet = scene.sheets.get(sheetBatchMatch[1]);
          const tabs = sheet && editedTabs(sheet.tabs, body?.requests as BatchRequest[]);
          if (!sheet || !tabs) return badRequest();
          sheet.tabs = tabs;
          return Response.json({ spreadsheetId: sheetBatchMatch[1], replies: [] });
        }

        const sheetValuesGet = /^\/sheets\/([^/]+)\/values$/u.exec(sub);
        if (request.method === "GET" && sheetValuesGet) {
          const id = sheetValuesGet[1];
          if (scene.unreadSheetIds.delete(id)) return Response.json({ error: "provider_unavailable" }, { status: 503 });
          const sheet = scene.sheets.get(id);
          const range = url.searchParams.get("range") ?? "Summary!A1:Z200";
          const tabTitle = range.split("!")[0]?.replace(/^'|'$/gu, "") ?? "";
          const tab = sheet?.tabs.find((t) => t.title === tabTitle) ?? sheet?.tabs[0];
          const [, firstRow, lastRow] = /![A-Z]+(\d+):[A-Z]+(\d+)$/u.exec(range) ?? [];
          const lines = tab?.values.slice(Number(firstRow) - 1, Number(lastRow)) ?? [[]];
          const formulas = url.searchParams.get("valueRenderOption") === "FORMULA";
          return Response.json({ spreadsheetId: id, range, values: lines.map((line) => line.map((cell) => formulas ? cell : tab?.results?.[cell] ?? cell)) });
        }

        const sheetGetMatch = /^\/sheets\/([^/]+)$/u.exec(sub);
        if (request.method === "GET" && sheetGetMatch) {
          const id = sheetGetMatch[1];
          const sheet = scene.sheets.get(id);
          if (!sheet) return Response.json({ error: "not_found" }, { status: 404 });
          return Response.json({
            spreadsheet: {
              spreadsheetId: sheet.spreadsheetId,
              properties: { title: sheet.title },
              sheets: sheet.tabs.map((t, index) => ({
                properties: { sheetId: t.sheetId, title: t.title, index, gridProperties: { rowCount: Math.max(200, t.values.length), columnCount: 26, frozenRowCount: 1 } },
              })),
            },
          });
        }

        const slideThumbMatch = /^\/slides\/([^/]+)\/pages\/([^/]+)\/thumbnail$/u.exec(sub);
        if (request.method === "GET" && slideThumbMatch) {
          const png = new Uint8Array([137, 80, 78, 71, 13, 10, 26, 10]);
          return Response.json({
            fileId: slideThumbMatch[1],
            pageObjectId: slideThumbMatch[2],
            size: png.byteLength,
            mimeType: "image/png",
            width: 320,
            height: 180,
            dataBase64: toBase64(png),
            sha256: "fake-sha",
            issuedAt: Date.now(),
            expiresAt: Date.now() + 1_800_000,
          });
        }

        const slideBatchMatch = /^\/slides\/([^/]+)\/batch-update$/u.exec(sub);
        if (request.method === "POST" && slideBatchMatch) {
          const id = slideBatchMatch[1];
          const pres = scene.slides.get(id);
          if (!pres) return Response.json({ error: "not_found" }, { status: 404 });
          if (body?.requiredRevisionId && body.requiredRevisionId !== pres.revisionId) {
            return Response.json({ error: "stale_revision", reason: "revision_mismatch" }, { status: 412 });
          }
          const slides = editedSlides(pres.slides, body?.requests as BatchRequest[]);
          if (slides === undefined) return badRequest();
          pres.slides = slides;
          pres.revisionId = `rev-${++scene.nextId}`;
          return Response.json({ presentationId: id, writeControl: { requiredRevisionId: pres.revisionId }, replies: [] });
        }

        const slideGetMatch = /^\/slides\/([^/]+)$/u.exec(sub);
        if (request.method === "GET" && slideGetMatch) {
          const id = slideGetMatch[1];
          const pres = scene.slides.get(id);
          if (!pres) return Response.json({ error: "not_found" }, { status: 404 });
          return Response.json({
            presentation: {
              presentationId: pres.presentationId,
              title: pres.title,
              revisionId: pres.revisionId,
              layouts: [{ objectId: "TITLE_AND_BODY", layoutProperties: { name: "TITLE_AND_BODY", displayName: "Title and body" } }],
              slides: pres.slides.map((s) => ({
                objectId: s.objectId,
                pageElements: [
                  { objectId: `${s.objectId}-title`, shape: { placeholder: { type: "TITLE" }, text: { textElements: [{ textRun: { content: s.title } }] } } },
                  { objectId: `${s.objectId}-body`, shape: { placeholder: { type: "BODY" }, text: { textElements: [{ textRun: { content: s.body } }] } } },
                ],
                slideProperties: {
                  notesPage: {
                    notesProperties: { speakerNotesObjectId: `${s.objectId}-notes` },
                    pageElements: [{ objectId: `${s.objectId}-notes`, shape: { placeholder: { type: "BODY" }, text: { textElements: [{ textRun: { content: s.notes } }] } } }],
                  },
                },
              })),
            },
          });
        }

        const contentMatch = /^\/files\/([^/]+)\/content$/u.exec(sub);
        if (contentMatch) {
          const id = contentMatch[1];
          if (request.method === "GET") {
            if (scene.abuseFlaggedIds.has(id) && url.searchParams.get("acknowledgeAbuse") !== "true") {
              return Response.json({ error: "abuse_confirmation_required", reason: "abuse_confirmation_required" }, { status: 403 });
            }
            const stored = scene.contents.get(id);
            const bytes = stored?.bytes ?? new TextEncoder().encode("file-content");
            return Response.json({
              fileId: id,
              mimeType: stored?.mimeType ?? "application/octet-stream",
              size: bytes.byteLength,
              totalBytes: bytes.byteLength,
              rangeStart: 0,
              rangeEnd: Math.max(0, bytes.byteLength - 1),
              partial: false,
              dataBase64: toBase64(bytes),
              sha256: "fake-sha",
            });
          }
          if (request.method === "PATCH") {
            const file = scene.files.find((f) => f.id === id);
            if (!file) return Response.json({ error: "not_found" }, { status: 404 });
            if (body?.expectedHeadRevisionId && body.expectedHeadRevisionId !== file.headRevisionId) {
              return Response.json({ error: "stale_revision" }, { status: 412 });
            }
            const bytes = fromBase64(str(body?.dataBase64));
            scene.contents.set(id, { mimeType: str(body?.mimeType, file.mimeType), bytes });
            file.headRevisionId = `rev-${++scene.nextId}`;
            return Response.json({ file });
          }
        }

        const exportMatch = /^\/files\/([^/]+)\/export$/u.exec(sub);
        if (request.method === "GET" && exportMatch) {
          const id = exportMatch[1];
          if (scene.exportTooLargeIds.has(id)) {
            return Response.json({ error: "export_too_large", reason: "export_too_large" }, { status: 413 });
          }
          const mimeType = url.searchParams.get("mimeType") ?? DRIVE_MIME_TYPES.pdf;
          const bytes = new TextEncoder().encode(`exported:${id}:${mimeType}`);
          return Response.json({ fileId: id, sourceMimeType: DRIVE_MIME_TYPES.doc, mimeType, size: bytes.byteLength, dataBase64: toBase64(bytes), sha256: "fake-sha" });
        }

        const downloadMatch = /^\/files\/([^/]+)\/download$/u.exec(sub);
        if (request.method === "POST" && downloadMatch) {
          const id = downloadMatch[1];
          const mimeType = str(body?.mimeType, DRIVE_MIME_TYPES.pdf);
          const bytes = new TextEncoder().encode(`lro-download:${id}:${mimeType}`);
          return Response.json({ fileId: id, mimeType, size: bytes.byteLength, dataBase64: toBase64(bytes), sha256: "fake-sha" });
        }

        const copyMatch = /^\/files\/([^/]+)\/copy$/u.exec(sub);
        if (request.method === "POST" && copyMatch) {
          const src = scene.files.find((f) => f.id === copyMatch[1]);
          if (!src) return Response.json({ error: "not_found" }, { status: 404 });
          const copied = defaultFile({
            ...src,
            id: `copy-${++scene.nextId}`,
            name: str(body?.name, `Copy of ${src.name}`),
            mimeType: str(body?.mimeType, src.mimeType),
          });
          scene.files.unshift(copied);
          if (scene.unansweredCopyIds.delete(src.id)) return Response.json({ error: "provider_unavailable" }, { status: 503 });
          return Response.json({ file: copied });
        }

        const permItemMatch = /^\/files\/([^/]+)\/permissions\/([^/]+)$/u.exec(sub);
        if (permItemMatch) {
          const [, fileId, permId] = permItemMatch;
          const list = scene.permissions.get(fileId) ?? [];
          if (request.method === "PATCH") {
            const target = list.find((p) => p.id === permId);
            if (!target) return Response.json({ error: "not_found" }, { status: 404 });
            target.role = str(body?.role, target.role) as FakeDrivePermission["role"];
            return Response.json({ permission: target });
          }
          if (request.method === "DELETE") {
            if (scene.failRevokePermissionIds.has(permId)) {
              return Response.json({ error: "forbidden", reason: "revoke_refused" }, { status: 403 });
            }
            scene.permissions.set(fileId, list.filter((p) => p.id !== permId));
            return Response.json({ ok: true });
          }
        }

        const permListMatch = /^\/files\/([^/]+)\/permissions$/u.exec(sub);
        if (permListMatch) {
          const fileId = permListMatch[1];
          const list = scene.permissions.get(fileId) ?? [];
          if (request.method === "GET") return Response.json({ permissions: list, nextPageToken: null });
          if (request.method === "POST") {
            const created: FakeDrivePermission = {
              id: `perm-${++scene.nextId}`,
              type: (body?.type as FakeDrivePermission["type"]) ?? "user",
              role: (body?.role as FakeDrivePermission["role"]) ?? "reader",
              emailAddress: typeof body?.emailAddress === "string" ? body.emailAddress : null,
              displayName: typeof body?.emailAddress === "string" ? body.emailAddress.split("@")[0] : "Anyone",
            };
            scene.permissions.set(fileId, [...list, created]);
            return Response.json({ permission: created });
          }
        }

        const proposalResolveMatch = /^\/files\/([^/]+)\/access-proposals\/([^/]+)\/resolve$/u.exec(sub);
        if (request.method === "POST" && proposalResolveMatch) {
          const [, fileId, proposalId] = proposalResolveMatch;
          const list = scene.proposals.get(fileId) ?? [];
          const found = list.find((p) => p.proposalId === proposalId);
          scene.proposals.set(fileId, list.filter((p) => p.proposalId !== proposalId));
          if (body?.action === "ACCEPT" && found) {
            const perms = scene.permissions.get(fileId) ?? [];
            perms.push({
              id: `perm-${++scene.nextId}`,
              type: "user",
              role: (body.role as FakeDrivePermission["role"]) ?? "reader",
              emailAddress: found.requesterEmailAddress,
              displayName: found.requesterEmailAddress.split("@")[0],
            });
            scene.permissions.set(fileId, perms);
          }
          return Response.json({ ok: true });
        }

        const proposalListMatch = /^\/files\/([^/]+)\/access-proposals$/u.exec(sub);
        if (request.method === "GET" && proposalListMatch) {
          return Response.json({ accessProposals: scene.proposals.get(proposalListMatch[1]) ?? [], nextPageToken: null });
        }

        const replyMatch = /^\/files\/([^/]+)\/comments\/([^/]+)\/replies$/u.exec(sub);
        if (request.method === "POST" && replyMatch) {
          const [, fileId, commentId] = replyMatch;
          const reply = {
            id: `rep-${++scene.nextId}`,
            content: str(body?.content),
            author: { displayName: "Alex Owner", emailAddress: "owner@alpha.test", me: true },
            createdTime: "2026-12-10T10:00:00Z",
          };
          const list = scene.comments.get(fileId) ?? [];
          const target = list.find((c) => c.id === commentId);
          target?.replies.push(reply);
          if (target && (body?.action === "resolve" || body?.action === "reopen")) target.resolved = body.action === "resolve";
          return Response.json({ reply });
        }

        const commentItemMatch = /^\/files\/([^/]+)\/comments\/([^/]+)$/u.exec(sub);
        if (request.method === "PATCH" && commentItemMatch) {
          const [, fileId, commentId] = commentItemMatch;
          const target = (scene.comments.get(fileId) ?? []).find((c) => c.id === commentId);
          if (!target) return Response.json({ error: "not_found" }, { status: 404 });
          if (typeof body?.content === "string") target.content = body.content;
          return Response.json({ comment: target });
        }

        const commentListMatch = /^\/files\/([^/]+)\/comments$/u.exec(sub);
        if (commentListMatch) {
          const fileId = commentListMatch[1];
          const list = scene.comments.get(fileId) ?? [];
          if (request.method === "GET") return Response.json({ comments: list, nextPageToken: null });
          if (request.method === "POST") {
            const created: FakeDriveComment = {
              id: `com-${++scene.nextId}`,
              content: str(body?.content),
              author: { displayName: "Alex Owner", emailAddress: "owner@alpha.test", me: true },
              createdTime: "2026-12-10T10:00:00Z",
              modifiedTime: "2026-12-10T10:00:00Z",
              resolved: false,
              deleted: false,
              anchor: typeof body?.anchor === "string" ? body.anchor : null,
              replies: [],
            };
            scene.comments.set(fileId, [created, ...list]);
            return Response.json({ comment: created });
          }
        }

        const fileItemMatch = /^\/files\/([^/]+)$/u.exec(sub);
        if (fileItemMatch) {
          const id = fileItemMatch[1];
          const idx = scene.files.findIndex((f) => f.id === id);
          if (idx < 0) return Response.json({ error: "not_found" }, { status: 404 });
          const target = scene.files[idx];
          if (request.method === "GET") return Response.json({ file: target });
          if (request.method === "PATCH") {
            if (typeof body?.name === "string") target.name = body.name;
            if (typeof body?.starred === "boolean") target.starred = body.starred;
            if (typeof body?.trashed === "boolean") target.trashed = body.trashed;
            if (typeof body?.description === "string") target.description = body.description;
            if (Array.isArray(body?.addParents)) {
              const removed = new Set(Array.isArray(body.removeParents) ? body.removeParents.map(String) : []);
              target.parents = [...target.parents.filter((p) => !removed.has(p)), ...body.addParents.map(String)];
            }
            return Response.json({ file: target });
          }
          if (request.method === "DELETE") {
            if (url.searchParams.get("ownerConfirmed") !== "true") {
              return Response.json({ error: "owner_confirmation_required" }, { status: 400 });
            }
            scene.files.splice(idx, 1);
            return Response.json({ ok: true });
          }
        }

        return Response.json({ error: "unhandled_drive_route", path: sub }, { status: 404 });
      })();
    },
  ];
}
