import { createHash } from "node:crypto";
import type { IncomingHttpHeaders } from "node:http";
import { createPngFixture } from "vibestack/emulate";
import {
  asBoolean,
  asNumber,
  asRecord,
  asString,
  asStringArray,
  randomToken,
} from "./shared.ts";

/** Full Google Drive read/write OAuth2 scope covering Drive, Docs, Sheets, and Slides. */
export const GOOGLE_DRIVE_SCOPE = "https://www.googleapis.com/auth/drive";

/** Read-only Google Drive OAuth2 scope covering Drive, Docs, Sheets, and Slides reads. */
export const GOOGLE_DRIVE_READONLY_SCOPE = "https://www.googleapis.com/auth/drive.readonly";

/** Google Drive folder MIME type. */
export const DRIVE_FOLDER_MIME = "application/vnd.google-apps.folder";

/** Google Docs MIME type. */
export const DRIVE_DOC_MIME = "application/vnd.google-apps.document";

/** Google Sheets MIME type. */
export const DRIVE_SHEET_MIME = "application/vnd.google-apps.spreadsheet";

/** Google Slides MIME type. */
export const DRIVE_SLIDE_MIME = "application/vnd.google-apps.presentation";

/** Google Drive shortcut MIME type. */
export const DRIVE_SHORTCUT_MIME = "application/vnd.google-apps.shortcut";

const EXPORT_LIMIT_BYTES = 10 * 1024 * 1024;
const RESUMABLE_CHUNK_GRANULARITY = 256 * 1024;
const DEFAULT_QUOTA_LIMIT_BYTES = 16_106_127_360;

const FOLDER_COLOR_PALETTE: readonly string[] = [
  "#ac725e", "#d06b64", "#f83a22", "#fa573c", "#ff7537", "#ffad46",
  "#fbe983", "#fad165", "#4986e7", "#9fc6e7", "#9fe1e7", "#92e1c0",
  "#42d692", "#16a765", "#7bd148", "#b3dc6c", "#cabdbf", "#cca6ac",
  "#f691b2", "#cd74e6", "#a47ae2", "#b99aff", "#8f8f8f", "#5f6368",
];

const EXPORT_FORMATS: Readonly<Record<string, readonly string[]>> = {
  [DRIVE_DOC_MIME]: [
    "application/pdf",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "text/plain",
    "text/markdown",
    "text/html",
    "application/vnd.oasis.opendocument.text",
  ],
  [DRIVE_SHEET_MIME]: [
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/pdf",
    "text/csv",
    "text/tab-separated-values",
  ],
  [DRIVE_SLIDE_MIME]: [
    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "application/pdf",
    "text/plain",
  ],
};

/** Wire response produced by Google Drive, Docs, Sheets, and Slides handlers. */
export interface DriveWireAnswer {
  readonly status: number;
  readonly type: string;
  readonly body: Uint8Array;
  readonly location?: string;
  readonly headers?: Readonly<Record<string, string>>;
}

/** Drive user metadata embedded on files, comments, and revisions. */
export interface DriveUser {
  readonly kind: "drive#user";
  readonly displayName: string;
  readonly emailAddress: string;
  readonly me?: boolean;
  readonly permissionId?: string;
}

/** Capabilities flags on a Google Shared Drive. */
export interface DriveCapabilities {
  readonly canAddChildren: boolean;
  readonly canComment: boolean;
  readonly canCopy: boolean;
  readonly canDeleteChildren: boolean;
  readonly canDeleteDrive: boolean;
  readonly canDownload: boolean;
  readonly canEdit: boolean;
  readonly canListChildren: boolean;
  readonly canManageMembers: boolean;
  readonly canRename: boolean;
  readonly canShare: boolean;
  readonly canTrashChildren: boolean;
}

/** Seeded Google Shared Drive entry. */
export interface SeededSharedDrive {
  readonly id: string;
  readonly name: string;
  readonly createdTime?: string;
  readonly hidden?: boolean;
  readonly capabilities?: Partial<DriveCapabilities>;
}

/** Seeded Drive file permission. */
export interface SeededDrivePermission {
  readonly id: string;
  readonly type: "user" | "group" | "domain" | "anyone";
  readonly role: "owner" | "organizer" | "fileOrganizer" | "writer" | "commenter" | "reader";
  readonly emailAddress?: string;
  readonly displayName?: string;
  readonly domain?: string;
  readonly allowFileDiscovery?: boolean;
  readonly expirationTime?: string;
}

/** Seeded Drive file access proposal. */
export interface SeededAccessProposal {
  readonly proposalId: string;
  readonly requesterEmailAddress: string;
  readonly recipientEmailAddress?: string;
  readonly requestMessage?: string;
  readonly rolesAndViews: readonly { readonly role: string; readonly view?: string }[];
  readonly createTime?: string;
}

/** Seeded reply on a Drive comment. */
export interface SeededDriveReply {
  readonly id: string;
  readonly content: string;
  readonly authorEmail: string;
  readonly authorName: string;
  readonly createdTime?: string;
  readonly modifiedTime?: string;
  readonly action?: "resolve" | "reopen";
}

/** Seeded comment on a Drive file. */
export interface SeededDriveComment {
  readonly id: string;
  readonly content: string;
  readonly authorEmail: string;
  readonly authorName: string;
  readonly createdTime?: string;
  readonly modifiedTime?: string;
  readonly resolved?: boolean;
  readonly anchor?: string;
  readonly quotedFileContent?: { readonly mimeType: string; readonly value: string };
  readonly replies?: readonly SeededDriveReply[];
}

/** Seeded Google Drive file metadata and content. */
export interface SeededDriveFile {
  readonly id: string;
  readonly name: string;
  readonly mimeType: string;
  readonly parents?: readonly string[];
  readonly driveId?: string;
  readonly trashed?: boolean;
  readonly starred?: boolean;
  readonly shared?: boolean;
  readonly sharedWithMeTime?: string;
  readonly description?: string;
  readonly folderColorRgb?: string;
  readonly shortcutDetails?: { readonly targetId: string; readonly targetMimeType?: string };
  readonly createdTime?: string;
  readonly modifiedTime?: string;
  readonly modifiedByMeTime?: string;
  readonly viewedByMeTime?: string;
  readonly ownerEmail?: string;
  readonly ownerName?: string;
  readonly content?: string | Uint8Array;
  readonly abuseWarning?: boolean;
  readonly exportTooLarge?: boolean;
  readonly permissions?: readonly SeededDrivePermission[];
  readonly accessProposals?: readonly SeededAccessProposal[];
  readonly comments?: readonly SeededDriveComment[];
}

/** Seeded Google Docs document initial paragraphs. */
export interface SeededDoc {
  readonly documentId: string;
  readonly title: string;
  readonly paragraphs: readonly {
    readonly text: string;
    readonly namedStyleType?: string;
    readonly bulletPreset?: string;
  }[];
}

/** Seeded Google Sheets workbook initial sheets and raw user-entered grid rows. */
export interface SeededSpreadsheet {
  readonly spreadsheetId: string;
  readonly title: string;
  readonly sheets: readonly {
    readonly sheetId: number;
    readonly title: string;
    readonly frozenRowCount?: number;
    readonly rows: readonly (readonly (string | number | boolean)[])[];
  }[];
}

/** Seeded Google Slides presentation initial slides. */
export interface SeededPresentation {
  readonly presentationId: string;
  readonly title: string;
  readonly slides: readonly {
    readonly objectId: string;
    readonly layoutId?: string;
    readonly title?: string;
    readonly body?: string;
    readonly speakerNotes?: string;
    readonly isSkipped?: boolean;
    readonly backgroundHex?: string;
  }[];
}

/** Per-account Google Drive, Docs, Sheets, and Slides seed configuration. */
export interface GoogleDriveSeed {
  readonly drives?: readonly SeededSharedDrive[];
  readonly files?: readonly SeededDriveFile[];
  readonly documents?: readonly SeededDoc[];
  readonly spreadsheets?: readonly SeededSpreadsheet[];
  readonly presentations?: readonly SeededPresentation[];
  readonly quotaLimitBytes?: number;
}

interface StoredSharedDrive {
  readonly id: string;
  name: string;
  readonly createdTime: string;
  hidden: boolean;
  readonly capabilities: DriveCapabilities;
}

interface StoredPermission {
  readonly id: string;
  type: "user" | "group" | "domain" | "anyone";
  role: "owner" | "organizer" | "fileOrganizer" | "writer" | "commenter" | "reader";
  emailAddress?: string;
  displayName?: string;
  domain?: string;
  allowFileDiscovery?: boolean;
  expirationTime?: string;
  notificationSent?: boolean;
  emailMessage?: string;
}

interface StoredAccessProposal {
  readonly fileId: string;
  readonly proposalId: string;
  readonly requesterEmailAddress: string;
  readonly recipientEmailAddress: string;
  readonly requestMessage?: string;
  readonly rolesAndViews: readonly { readonly role: string; readonly view?: string }[];
  readonly createTime: string;
}

interface StoredReply {
  readonly id: string;
  content: string;
  readonly author: DriveUser;
  readonly createdTime: string;
  modifiedTime: string;
  deleted: boolean;
  action?: "resolve" | "reopen";
}

interface StoredComment {
  readonly id: string;
  content: string;
  readonly author: DriveUser;
  readonly createdTime: string;
  modifiedTime: string;
  deleted: boolean;
  resolved: boolean;
  anchor?: string;
  quotedFileContent?: { readonly mimeType: string; readonly value: string };
  readonly replies: StoredReply[];
}

interface StoredRevision {
  readonly id: string;
  readonly mimeType: string;
  readonly modifiedTime: string;
  readonly keepForever: boolean;
  readonly lastModifyingUser: DriveUser;
  readonly size?: string;
  readonly md5Checksum?: string;
  readonly bytes?: Buffer;
}

interface StoredDriveFile {
  readonly id: string;
  name: string;
  mimeType: string;
  parents: string[];
  driveId?: string;
  trashed: boolean;
  starred: boolean;
  shared: boolean;
  sharedWithMeTime?: string;
  description?: string;
  folderColorRgb?: string;
  shortcutDetails?: { readonly targetId: string; readonly targetMimeType?: string };
  readonly createdTime: string;
  modifiedTime: string;
  modifiedByMeTime?: string;
  viewedByMeTime?: string;
  version: number;
  headRevisionId: string;
  readonly owners: DriveUser[];
  lastModifyingUser: DriveUser;
  content: Buffer;
  abuseWarning: boolean;
  exportTooLarge: boolean;
  readonly permissions: StoredPermission[];
  readonly accessProposals: StoredAccessProposal[];
  readonly comments: StoredComment[];
  readonly revisions: StoredRevision[];
}

interface StoredUploadSession {
  readonly uploadId: string;
  readonly targetFileId?: string;
  readonly metadata: Record<string, unknown>;
  readonly contentType: string;
  readonly expectedLength?: number;
  readonly chunks: Buffer[];
  receivedBytes: number;
  completedFileId?: string;
}

interface StoredDownloadArtifact {
  readonly token: string;
  readonly operationName: string;
  readonly fileId: string;
  readonly mimeType: string;
  readonly bytes: Buffer;
}

interface DocRun {
  text: string;
  textStyle: Record<string, unknown>;
}

interface DocElement {
  kind: "text" | "pageBreak" | "inlineImage";
  run?: DocRun;
  inlineObjectId?: string;
}

interface DocParagraphBlock {
  kind: "paragraph";
  paragraphStyle: Record<string, unknown>;
  bullet?: { readonly listId: string; readonly nestingLevel: number };
  elements: DocElement[];
}

interface DocTableBlock {
  kind: "table";
  rows: number;
  columns: number;
  cells: string[][];
}

type DocBlock = DocParagraphBlock | DocTableBlock;

interface StoredDocument {
  readonly documentId: string;
  title: string;
  revisionNum: number;
  revisionId: string;
  blocks: DocBlock[];
  readonly lists: Record<string, Record<string, unknown>>;
  readonly inlineObjects: Record<string, Record<string, unknown>>;
  listSeq: number;
  inlineSeq: number;
}

type SheetScalar =
  | { readonly stringValue: string }
  | { readonly numberValue: number }
  | { readonly boolValue: boolean }
  | { readonly formulaValue: string }
  | { readonly errorValue: { readonly type: string; readonly message: string } };

interface StoredCell {
  userEnteredValue?: SheetScalar;
  effectiveValue?: SheetScalar;
  formattedValue?: string;
  userEnteredFormat?: Record<string, unknown>;
}

interface GridRange {
  readonly sheetId: number;
  readonly startRowIndex: number;
  readonly endRowIndex: number;
  readonly startColumnIndex: number;
  readonly endColumnIndex: number;
}

interface StoredSheet {
  readonly sheetId: number;
  title: string;
  index: number;
  hidden: boolean;
  rowCount: number;
  columnCount: number;
  frozenRowCount: number;
  frozenColumnCount: number;
  cells: Map<string, StoredCell>;
  merges: GridRange[];
  basicFilter?: Record<string, unknown>;
  columnWidths: Map<number, number>;
  rowHeights: Map<number, number>;
}

interface StoredSpreadsheet {
  readonly spreadsheetId: string;
  title: string;
  readonly locale: string;
  readonly timeZone: string;
  sheets: StoredSheet[];
  sheetSeq: number;
}

interface SlideTextSpan {
  content: string;
  style: Record<string, unknown>;
}

interface StoredSlideElement {
  readonly objectId: string;
  readonly kind: "shape" | "image";
  shapeType?: string;
  placeholderType?: string;
  textSpans?: SlideTextSpan[];
  imageUrl?: string;
  size?: Record<string, unknown>;
  transform?: Record<string, unknown>;
}

interface StoredSlide {
  readonly objectId: string;
  readonly layoutObjectId: string;
  isSkipped: boolean;
  backgroundFill?: Record<string, unknown>;
  readonly speakerNotesObjectId: string;
  speakerNotes: SlideTextSpan[];
  elements: StoredSlideElement[];
}

interface StoredPresentation {
  readonly presentationId: string;
  title: string;
  revisionNum: number;
  revisionId: string;
  readonly layouts: readonly {
    readonly objectId: string;
    readonly name: string;
    readonly displayName: string;
  }[];
  slides: StoredSlide[];
  objSeq: number;
}

/** Mutable per-account state for Drive v3, Docs v1, Sheets v4, and Slides v1. */
export interface DriveAccountState {
  readonly email: string;
  readonly name: string;
  readonly subject: string;
  readonly quotaLimitBytes: number;
  fileSeq: number;
  permSeq: number;
  commentSeq: number;
  replySeq: number;
  revSeq: number;
  opSeq: number;
  readonly drives: Map<string, StoredSharedDrive>;
  readonly files: Map<string, StoredDriveFile>;
  readonly documents: Map<string, StoredDocument>;
  readonly spreadsheets: Map<string, StoredSpreadsheet>;
  readonly presentations: Map<string, StoredPresentation>;
  readonly uploadSessions: Map<string, StoredUploadSession>;
  readonly downloads: Map<string, StoredDownloadArtifact>;
}

/** Check whether an OAuth grant holds Drive read access (`drive.readonly` or `drive`). */
export function hasDriveReadScope(scopes: readonly string[]): boolean {
  return scopes.includes(GOOGLE_DRIVE_SCOPE) || scopes.includes(GOOGLE_DRIVE_READONLY_SCOPE);
}

/** Check whether an OAuth grant holds full Drive write access (`drive`). */
export function hasDriveWriteScope(scopes: readonly string[]): boolean {
  return scopes.includes(GOOGLE_DRIVE_SCOPE);
}

function isDriveWireAnswer(value: unknown): value is DriveWireAnswer {
  if (typeof value !== "object" || value === null) return false;
  const rec = value as Record<string, unknown>;
  return typeof rec.status === "number" && typeof rec.type === "string" && rec.body instanceof Uint8Array;
}

function requestOrigin(url: URL, headers: IncomingHttpHeaders): string {
  const host = typeof headers.host === "string" ? headers.host.trim() : "";
  if (host !== "") return `${url.protocol}//${host}`;
  return url.origin;
}

function jsonAnswer(status: number, body: unknown, headers?: Readonly<Record<string, string>>): DriveWireAnswer {
  return {
    status,
    type: "application/json",
    body: Buffer.from(JSON.stringify(body)),
    ...(headers !== undefined ? { headers } : {}),
  };
}

function driveError(
  status: number,
  grpcStatus: string,
  message: string,
  reason?: string,
  headers?: Readonly<Record<string, string>>,
): DriveWireAnswer {
  const payload = reason === undefined
    ? { error: { code: status, message, status: grpcStatus } }
    : {
        error: {
          code: status,
          message,
          status: grpcStatus,
          errors: [{ domain: "global", reason, message }],
        },
      };
  return jsonAnswer(status, payload, headers);
}

function insufficientScopeError(): DriveWireAnswer {
  return driveError(
    403,
    "PERMISSION_DENIED",
    "Request had insufficient authentication scopes.",
    "insufficientPermissions",
  );
}

function parseJsonObject(text: string): Record<string, unknown> | undefined {
  if (text.trim() === "") return undefined;
  try {
    return asRecord(JSON.parse(text) as unknown);
  } catch {
    return undefined;
  }
}

function md5Hex(bytes: Buffer): string {
  return createHash("md5").update(bytes).digest("hex");
}

function makeUser(email: string, displayName: string, me = true): DriveUser {
  return {
    kind: "drive#user",
    displayName,
    emailAddress: email,
    me,
    permissionId: `perm-user-${createHash("sha256").update(email.toLowerCase()).digest("hex").slice(0, 10)}`,
  };
}

function isWorkspaceMime(mimeType: string): boolean {
  return mimeType === DRIVE_DOC_MIME || mimeType === DRIVE_SHEET_MIME || mimeType === DRIVE_SLIDE_MIME;
}

function buildMinimalPdf(title: string, bodyText: string): Buffer {
  const safe = `${title} - ${bodyText}`.replace(/[()\\]/g, " ").replace(/[^\x20-\x7e]/g, " ").slice(0, 240);
  const stream = `BT /F1 12 Tf 40 720 Td (${safe}) Tj ET`;
  const pdf = [
    "%PDF-1.4",
    "1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj",
    "2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj",
    "3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >> endobj",
    `4 0 obj << /Length ${Buffer.byteLength(stream, "ascii")} >> stream\n${stream}\nendstream endobj`,
    "5 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj",
    "trailer << /Root 1 0 R >>",
    "%%EOF",
  ].join("\n");
  return Buffer.from(pdf, "ascii");
}

function defaultSharedDriveCapabilities(overrides?: Partial<DriveCapabilities>): DriveCapabilities {
  return {
    canAddChildren: overrides?.canAddChildren ?? true,
    canComment: overrides?.canComment ?? true,
    canCopy: overrides?.canCopy ?? true,
    canDeleteChildren: overrides?.canDeleteChildren ?? true,
    canDeleteDrive: overrides?.canDeleteDrive ?? false,
    canDownload: overrides?.canDownload ?? true,
    canEdit: overrides?.canEdit ?? true,
    canListChildren: overrides?.canListChildren ?? true,
    canManageMembers: overrides?.canManageMembers ?? false,
    canRename: overrides?.canRename ?? true,
    canShare: overrides?.canShare ?? true,
    canTrashChildren: overrides?.canTrashChildren ?? true,
  };
}

function webViewLinkFor(id: string, mimeType: string): string {
  if (mimeType === DRIVE_DOC_MIME) return `https://docs.google.com/document/d/${id}/edit`;
  if (mimeType === DRIVE_SHEET_MIME) return `https://docs.google.com/spreadsheets/d/${id}/edit`;
  if (mimeType === DRIVE_SLIDE_MIME) return `https://docs.google.com/presentation/d/${id}/edit`;
  if (mimeType === DRIVE_FOLDER_MIME) return `https://drive.google.com/drive/folders/${id}`;
  return `https://drive.google.com/file/d/${id}/view`;
}

function exportLinksFor(origin: string, id: string, mimeType: string): Record<string, string> | undefined {
  const formats = EXPORT_FORMATS[mimeType];
  if (formats === undefined) return undefined;
  const links: Record<string, string> = {};
  for (const target of formats) {
    links[target] = `${origin}/drive/v3/files/${encodeURIComponent(id)}/export?mimeType=${encodeURIComponent(target)}`;
  }
  return links;
}

function createEmptyDocument(documentId: string, title: string, initialParagraphs?: readonly { readonly text: string; readonly namedStyleType?: string; readonly bulletPreset?: string }[]): StoredDocument {
  const doc: StoredDocument = {
    documentId,
    title,
    revisionNum: 1,
    revisionId: "rev-doc-1",
    blocks: [],
    lists: {},
    inlineObjects: {},
    listSeq: 0,
    inlineSeq: 0,
  };
  if (initialParagraphs === undefined || initialParagraphs.length === 0) {
    doc.blocks.push({
      kind: "paragraph",
      paragraphStyle: { namedStyleType: "NORMAL_TEXT" },
      elements: [{ kind: "text", run: { text: "\n", textStyle: {} } }],
    });
    return doc;
  }
  for (const para of initialParagraphs) {
    const content = para.text.endsWith("\n") ? para.text : `${para.text}\n`;
    let bullet: { readonly listId: string; readonly nestingLevel: number } | undefined;
    if (para.bulletPreset !== undefined) {
      doc.listSeq += 1;
      const listId = `kix.list.${doc.listSeq}`;
      doc.lists[listId] = {
        listProperties: {
          nestingLevels: [{ glyphType: para.bulletPreset.includes("NUMBERED") ? "DECIMAL" : "GLYPH_TYPE_UNSPECIFIED", bulletPreset: para.bulletPreset }],
        },
      };
      bullet = { listId, nestingLevel: 0 };
    }
    doc.blocks.push({
      kind: "paragraph",
      paragraphStyle: { namedStyleType: para.namedStyleType ?? "NORMAL_TEXT" },
      ...(bullet !== undefined ? { bullet } : {}),
      elements: [{ kind: "text", run: { text: content, textStyle: {} } }],
    });
  }
  return doc;
}

function createDefaultLayouts() {
  return [
    { objectId: "layout-title", name: "TITLE", displayName: "Title Slide" },
    { objectId: "layout-title-body", name: "TITLE_AND_BODY", displayName: "Title and Body" },
    { objectId: "layout-section", name: "SECTION_HEADER", displayName: "Section Header" },
    { objectId: "layout-blank", name: "BLANK", displayName: "Blank" },
  ] as const;
}

function makeSlideFromSeed(
  objectId: string,
  layoutObjectId: string,
  title?: string,
  body?: string,
  speakerNotes?: string,
  isSkipped = false,
  backgroundHex?: string,
): StoredSlide {
  const elements: StoredSlideElement[] = [];
  if (title !== undefined || layoutObjectId !== "layout-blank") {
    elements.push({
      objectId: `${objectId}-title`,
      kind: "shape",
      shapeType: "TEXT_BOX",
      placeholderType: "TITLE",
      textSpans: [{ content: title ?? "", style: { bold: true } }],
    });
  }
  if (body !== undefined || layoutObjectId === "layout-title-body") {
    elements.push({
      objectId: `${objectId}-body`,
      kind: "shape",
      shapeType: "TEXT_BOX",
      placeholderType: "BODY",
      textSpans: [{ content: body ?? "", style: {} }],
    });
  }
  return {
    objectId,
    layoutObjectId,
    isSkipped,
    ...(backgroundHex !== undefined ? { backgroundFill: { solidFill: { color: { rgbColor: hexToRgbColor(backgroundHex) } } } } : {}),
    speakerNotesObjectId: `${objectId}-notes`,
    speakerNotes: [{ content: speakerNotes ?? "", style: {} }],
    elements,
  };
}

function hexToRgbColor(hex: string): { readonly red: number; readonly green: number; readonly blue: number } {
  const cleaned = hex.replace(/^#/, "");
  const r = Number.parseInt(cleaned.slice(0, 2) || "ff", 16) / 255;
  const g = Number.parseInt(cleaned.slice(2, 4) || "ff", 16) / 255;
  const b = Number.parseInt(cleaned.slice(4, 6) || "ff", 16) / 255;
  return { red: r, green: g, blue: b };
}

function createEmptyPresentation(presentationId: string, title: string, seededSlides?: SeededPresentation["slides"]): StoredPresentation {
  const layouts = createDefaultLayouts();
  const slides: StoredSlide[] = [];
  if (seededSlides !== undefined && seededSlides.length > 0) {
    for (const s of seededSlides) {
      slides.push(
        makeSlideFromSeed(
          s.objectId,
          s.layoutId ?? "layout-title-body",
          s.title,
          s.body,
          s.speakerNotes,
          s.isSkipped ?? false,
          s.backgroundHex,
        ),
      );
    }
  } else {
    slides.push(makeSlideFromSeed("slide-1", "layout-title", title, undefined, ""));
  }
  return {
    presentationId,
    title,
    revisionNum: 1,
    revisionId: "rev-slide-1",
    layouts,
    slides,
    objSeq: slides.length + 10,
  };
}

function cellKey(row: number, col: number): string {
  return `${row}:${col}`;
}

function colIndexToLetters(colIndex: number): string {
  let n = colIndex + 1;
  let out = "";
  while (n > 0) {
    const rem = (n - 1) % 26;
    out = String.fromCharCode(65 + rem) + out;
    n = Math.floor((n - 1) / 26);
  }
  return out;
}

function lettersToColIndex(letters: string): number {
  let result = 0;
  const upper = letters.toUpperCase();
  for (let i = 0; i < upper.length; i += 1) {
    result = result * 26 + (upper.charCodeAt(i) - 64);
  }
  return result - 1;
}

function parseUserEnteredScalar(raw: unknown, valueInputOption: string): SheetScalar | undefined {
  if (raw === null || raw === undefined || raw === "") return undefined;
  if (typeof raw === "number" && Number.isFinite(raw)) return { numberValue: raw };
  if (typeof raw === "boolean") return { boolValue: raw };
  if (typeof raw !== "string") return undefined;
  const str = raw;
  if (valueInputOption === "RAW") return { stringValue: str };
  if (str.startsWith("=")) return { formulaValue: str };
  const upper = str.trim().toUpperCase();
  if (upper === "TRUE") return { boolValue: true };
  if (upper === "FALSE") return { boolValue: false };
  if (/^-?\d+(?:\.\d+)?$/.test(str.trim())) return { numberValue: Number(str.trim()) };
  return { stringValue: str };
}

function formatEffectiveScalar(val: SheetScalar | undefined): string {
  if (val === undefined) return "";
  if ("numberValue" in val) return String(val.numberValue);
  if ("boolValue" in val) return val.boolValue ? "TRUE" : "FALSE";
  if ("stringValue" in val) return val.stringValue;
  if ("errorValue" in val) return val.errorValue.type;
  return val.formulaValue;
}

function parseA1Cell(token: string): { readonly row: number; readonly col: number } | undefined {
  const m = /^\$?([A-Za-z]+)\$?(\d+)$/.exec(token.trim());
  if (m === null) return undefined;
  const col = lettersToColIndex(m[1] ?? "A");
  const row = Number(m[2]) - 1;
  if (row < 0 || col < 0) return undefined;
  return { row, col };
}

function parseA1Range(
  workbook: StoredSpreadsheet,
  rawRange: string,
): {
  readonly sheet: StoredSheet;
  readonly startRow: number;
  readonly endRow: number;
  readonly startCol: number;
  readonly endCol: number;
} | undefined {
  const trimmed = decodeURIComponent(rawRange).trim();
  let sheetTitle: string | undefined;
  let refPart = trimmed;
  const bangIndex = trimmed.lastIndexOf("!");
  if (bangIndex >= 0) {
    sheetTitle = trimmed.slice(0, bangIndex).replace(/^'|'$/g, "").replace(/''/g, "'");
    refPart = trimmed.slice(bangIndex + 1);
  }
  const sheet = sheetTitle !== undefined
    ? workbook.sheets.find((s) => s.title.toLowerCase() === sheetTitle.toLowerCase())
    : workbook.sheets[0];
  if (sheet === undefined) return undefined;
  if (refPart === "" || refPart === sheet.title) {
    return { sheet, startRow: 0, endRow: sheet.rowCount - 1, startCol: 0, endCol: sheet.columnCount - 1 };
  }
  const parts = refPart.split(":");
  const first = parseA1Cell(parts[0] ?? "");
  if (first !== undefined) {
    const second = parts[1] !== undefined ? parseA1Cell(parts[1]) : first;
    if (second === undefined) return undefined;
    return {
      sheet,
      startRow: Math.min(first.row, second.row),
      endRow: Math.max(first.row, second.row),
      startCol: Math.min(first.col, second.col),
      endCol: Math.max(first.col, second.col),
    };
  }
  const colOnly = /^\$?([A-Za-z]+)(?::\$?([A-Za-z]+))?$/.exec(refPart);
  if (colOnly !== null) {
    const c1 = lettersToColIndex(colOnly[1] ?? "A");
    const c2 = colOnly[2] !== undefined ? lettersToColIndex(colOnly[2]) : c1;
    return { sheet, startRow: 0, endRow: sheet.rowCount - 1, startCol: Math.min(c1, c2), endCol: Math.max(c1, c2) };
  }
  const rowOnly = /^\$?(\d+)(?::\$?(\d+))?$/.exec(refPart);
  if (rowOnly !== null) {
    const r1 = Math.max(0, Number(rowOnly[1]) - 1);
    const r2 = rowOnly[2] !== undefined ? Math.max(0, Number(rowOnly[2]) - 1) : r1;
    return { sheet, startRow: Math.min(r1, r2), endRow: Math.max(r1, r2), startCol: 0, endCol: sheet.columnCount - 1 };
  }
  return undefined;
}

function formatA1Range(sheetTitle: string, startRow: number, startCol: number, endRow: number, endCol: number): string {
  const needsQuote = /[^A-Za-z0-9_]/.test(sheetTitle);
  const prefix = needsQuote ? `'${sheetTitle.replace(/'/g, "''")}'` : sheetTitle;
  return `${prefix}!${colIndexToLetters(startCol)}${startRow + 1}:${colIndexToLetters(endCol)}${endRow + 1}`;
}

type FormulaToken =
  | { readonly kind: "num"; readonly value: number }
  | { readonly kind: "str"; readonly value: string }
  | { readonly kind: "ident"; readonly value: string }
  | { readonly kind: "op"; readonly value: string }
  | { readonly kind: "paren"; readonly value: "(" | ")" }
  | { readonly kind: "comma" };

function tokenizeFormula(expr: string): FormulaToken[] {
  const tokens: FormulaToken[] = [];
  let i = 0;
  while (i < expr.length) {
    const ch = expr[i] ?? "";
    if (/\s/.test(ch)) {
      i += 1;
      continue;
    }
    if (ch === "(" || ch === ")") {
      tokens.push({ kind: "paren", value: ch });
      i += 1;
      continue;
    }
    if (ch === ",") {
      tokens.push({ kind: "comma" });
      i += 1;
      continue;
    }
    if (ch === '"') {
      let s = "";
      i += 1;
      while (i < expr.length) {
        if (expr[i] === '"' && expr[i + 1] === '"') {
          s += '"';
          i += 2;
        } else if (expr[i] === '"') {
          i += 1;
          break;
        } else {
          s += expr[i] ?? "";
          i += 1;
        }
      }
      tokens.push({ kind: "str", value: s });
      continue;
    }
    const two = expr.slice(i, i + 2);
    if (two === "<=" || two === ">=" || two === "<>") {
      tokens.push({ kind: "op", value: two });
      i += 2;
      continue;
    }
    if ("+-*/=<>".includes(ch)) {
      tokens.push({ kind: "op", value: ch });
      i += 1;
      continue;
    }
    if (/[0-9]/.test(ch) || (ch === "." && /[0-9]/.test(expr[i + 1] ?? ""))) {
      let raw = "";
      while (i < expr.length && /[0-9.]/.test(expr[i] ?? "")) {
        raw += expr[i] ?? "";
        i += 1;
      }
      tokens.push({ kind: "num", value: Number(raw) });
      continue;
    }
    if (ch === "'") {
      let raw = "'";
      i += 1;
      while (i < expr.length && expr[i] !== "'") {
        raw += expr[i] ?? "";
        i += 1;
      }
      if (expr[i] === "'") {
        raw += "'";
        i += 1;
      }
      while (i < expr.length && /[A-Za-z0-9_$!:.-]/.test(expr[i] ?? "")) {
        raw += expr[i] ?? "";
        i += 1;
      }
      tokens.push({ kind: "ident", value: raw });
      continue;
    }
    if (/[A-Za-z_$]/.test(ch)) {
      let raw = "";
      while (i < expr.length && /[A-Za-z0-9_$!:.]/.test(expr[i] ?? "")) {
        raw += expr[i] ?? "";
        i += 1;
      }
      tokens.push({ kind: "ident", value: raw });
      continue;
    }
    i += 1;
  }
  return tokens;
}

type EvalResult = number | string | boolean | readonly (number | string | boolean)[];

function toNumberValue(val: EvalResult): number {
  if (typeof val === "number") return val;
  if (typeof val === "boolean") return val ? 1 : 0;
  if (typeof val === "string") {
    const n = Number(val);
    return Number.isFinite(n) ? n : 0;
  }
  return 0;
}

function flattenArgs(args: readonly EvalResult[]): (number | string | boolean)[] {
  const out: (number | string | boolean)[] = [];
  for (const arg of args) {
    if (Array.isArray(arg)) {
      for (const item of arg) out.push(item as number | string | boolean);
    } else {
      out.push(arg as number | string | boolean);
    }
  }
  return out;
}

function resolveFormulaFunction(name: string, args: readonly EvalResult[]): EvalResult {
  const upper = name.toUpperCase();
  const flat = flattenArgs(args);
  const nums = flat.filter((v): v is number => typeof v === "number" && Number.isFinite(v));
  if (upper === "SUM") return nums.reduce((acc, n) => acc + n, 0);
  if (upper === "AVERAGE" || upper === "AVG") return nums.length === 0 ? 0 : nums.reduce((acc, n) => acc + n, 0) / nums.length;
  if (upper === "MIN") return nums.length === 0 ? 0 : Math.min(...nums);
  if (upper === "MAX") return nums.length === 0 ? 0 : Math.max(...nums);
  if (upper === "COUNT") return nums.length;
  if (upper === "COUNTA") return flat.filter((v) => v !== "").length;
  if (upper === "ABS") return Math.abs(toNumberValue(args[0] ?? 0));
  if (upper === "ROUND") {
    const val = toNumberValue(args[0] ?? 0);
    const digits = toNumberValue(args[1] ?? 0);
    const factor = 10 ** digits;
    return Math.round(val * factor) / factor;
  }
  if (upper === "IF") {
    const cond = args[0];
    const truthy = typeof cond === "boolean" ? cond : typeof cond === "number" ? cond !== 0 : Boolean(cond);
    return truthy ? (args[1] ?? true) : (args[2] ?? false);
  }
  if (upper === "CONCAT" || upper === "CONCATENATE") return flat.map(String).join("");
  if (upper === "LEN") return String(args[0] ?? "").length;
  throw new Error(`#NAME?`);
}

function evaluateCell(
  workbook: StoredSpreadsheet,
  sheet: StoredSheet,
  row: number,
  col: number,
  visiting: Set<string>,
): SheetScalar | undefined {
  const cell = sheet.cells.get(cellKey(row, col));
  if (cell === undefined || cell.userEnteredValue === undefined) return undefined;
  const val = cell.userEnteredValue;
  if (!("formulaValue" in val)) return val;
  const visitKey = `${sheet.sheetId}:${row}:${col}`;
  if (visiting.has(visitKey)) {
    return { errorValue: { type: "#REF!", message: "Circular dependency detected" } };
  }
  visiting.add(visitKey);
  try {
    const result = evaluateFormulaExpression(workbook, sheet, val.formulaValue.slice(1), visiting);
    if (typeof result === "number") {
      if (!Number.isFinite(result)) return { errorValue: { type: "#DIV/0!", message: "Division by zero" } };
      return { numberValue: result };
    }
    if (typeof result === "boolean") return { boolValue: result };
    if (typeof result === "string") return { stringValue: result };
    return { stringValue: String(result) };
  } catch (err) {
    const msg = err instanceof Error ? err.message : "#ERROR!";
    const type = msg.startsWith("#") ? msg : "#ERROR!";
    return { errorValue: { type, message: msg } };
  } finally {
    visiting.delete(visitKey);
  }
}

function evaluateFormulaExpression(
  workbook: StoredSpreadsheet,
  activeSheet: StoredSheet,
  expr: string,
  visiting: Set<string>,
): EvalResult {
  const tokens = tokenizeFormula(expr);
  let pos = 0;

  const peek = () => tokens[pos];
  const consume = () => {
    const tok = tokens[pos];
    pos += 1;
    return tok;
  };

  const readRefValue = (ident: string): EvalResult => {
    const upper = ident.toUpperCase();
    if (upper === "TRUE") return true;
    if (upper === "FALSE") return false;
    const rangeSpec = ident.includes("!") ? ident : `${activeSheet.title}!${ident}`;
    const parsed = parseA1Range(workbook, rangeSpec);
    if (parsed === undefined) throw new Error("#REF!");
    if (ident.includes(":")) {
      const items: (number | string | boolean)[] = [];
      for (let r = parsed.startRow; r <= parsed.endRow; r += 1) {
        for (let c = parsed.startCol; c <= parsed.endCol; c += 1) {
          const scalar = evaluateCell(workbook, parsed.sheet, r, c, visiting);
          if (scalar === undefined) continue;
          if ("numberValue" in scalar) items.push(scalar.numberValue);
          else if ("boolValue" in scalar) items.push(scalar.boolValue);
          else if ("stringValue" in scalar) items.push(scalar.stringValue);
          else if ("errorValue" in scalar) throw new Error(scalar.errorValue.type);
        }
      }
      return items;
    }
    const scalar = evaluateCell(workbook, parsed.sheet, parsed.startRow, parsed.startCol, visiting);
    if (scalar === undefined) return 0;
    if ("numberValue" in scalar) return scalar.numberValue;
    if ("boolValue" in scalar) return scalar.boolValue;
    if ("stringValue" in scalar) return scalar.stringValue;
    if ("errorValue" in scalar) throw new Error(scalar.errorValue.type);
    return 0;
  };

  const parseComparison = (): EvalResult => {
    let left = parseAddSub();
    while (true) {
      const next = peek();
      if (next?.kind !== "op" || !["=", "<>", "<", "<=", ">", ">="].includes(next.value)) break;
      consume();
      const right = parseAddSub();
      if (next.value === "=") left = left === right;
      else if (next.value === "<>") left = left !== right;
      else if (next.value === "<") left = toNumberValue(left) < toNumberValue(right);
      else if (next.value === "<=") left = toNumberValue(left) <= toNumberValue(right);
      else if (next.value === ">") left = toNumberValue(left) > toNumberValue(right);
      else left = toNumberValue(left) >= toNumberValue(right);
    }
    return left;
  };

  const parseAddSub = (): EvalResult => {
    let left = parseMulDiv();
    while (true) {
      const next = peek();
      if (next?.kind !== "op" || (next.value !== "+" && next.value !== "-")) break;
      consume();
      const right = parseMulDiv();
      left = next.value === "+" ? toNumberValue(left) + toNumberValue(right) : toNumberValue(left) - toNumberValue(right);
    }
    return left;
  };

  const parseMulDiv = (): EvalResult => {
    let left = parseUnary();
    while (true) {
      const next = peek();
      if (next?.kind !== "op" || (next.value !== "*" && next.value !== "/")) break;
      consume();
      const right = parseUnary();
      if (next.value === "*") {
        left = toNumberValue(left) * toNumberValue(right);
      } else {
        const denom = toNumberValue(right);
        if (denom === 0) throw new Error("#DIV/0!");
        left = toNumberValue(left) / denom;
      }
    }
    return left;
  };

  const parseUnary = (): EvalResult => {
    const next = peek();
    if (next?.kind === "op" && next.value === "-") {
      consume();
      return -toNumberValue(parseUnary());
    }
    if (next?.kind === "op" && next.value === "+") {
      consume();
      return toNumberValue(parseUnary());
    }
    return parsePrimary();
  };

  const peekParen = (expected: "(" | ")") => {
    const t = peek();
    return t?.kind === "paren" && t.value === expected;
  };

  const parsePrimary = (): EvalResult => {
    const tok = consume();
    if (tok === undefined) return 0;
    if (tok.kind === "num") return tok.value;
    if (tok.kind === "str") return tok.value;
    if (tok.kind === "paren" && tok.value === "(") {
      const inner = parseComparison();
      if (peekParen(")")) consume();
      return inner;
    }
    if (tok.kind === "ident") {
      if (peekParen("(")) {
        consume();
        const args: EvalResult[] = [];
        if (!peekParen(")")) {
          args.push(parseComparison());
          while (peek()?.kind === "comma") {
            consume();
            args.push(parseComparison());
          }
        }
        if (peekParen(")")) consume();
        return resolveFormulaFunction(tok.value, args);
      }
      return readRefValue(tok.value);
    }
    throw new Error("#ERROR!");
  };

  return parseComparison();
}

function recalculateSpreadsheet(workbook: StoredSpreadsheet): void {
  for (const sheet of workbook.sheets) {
    for (const [key, cell] of sheet.cells.entries()) {
      const parts = key.split(":");
      const r = Number(parts[0]);
      const c = Number(parts[1]);
      const eff = evaluateCell(workbook, sheet, r, c, new Set());
      cell.effectiveValue = eff;
      cell.formattedValue = formatEffectiveScalar(eff);
    }
  }
}

function createEmptySpreadsheet(spreadsheetId: string, title: string, seededSheets?: SeededSpreadsheet["sheets"]): StoredSpreadsheet {
  const sheets: StoredSheet[] = [];
  if (seededSheets !== undefined && seededSheets.length > 0) {
    seededSheets.forEach((s, idx) => {
      const cells = new Map<string, StoredCell>();
      s.rows.forEach((rowVals, r) => {
        rowVals.forEach((val, c) => {
          const scalar = parseUserEnteredScalar(val, "USER_ENTERED");
          if (scalar !== undefined) {
            cells.set(cellKey(r, c), { userEnteredValue: scalar });
          }
        });
      });
      sheets.push({
        sheetId: s.sheetId,
        title: s.title,
        index: idx,
        hidden: false,
        rowCount: Math.max(100, s.rows.length + 20),
        columnCount: 26,
        frozenRowCount: s.frozenRowCount ?? 0,
        frozenColumnCount: 0,
        cells,
        merges: [],
        columnWidths: new Map(),
        rowHeights: new Map(),
      });
    });
  } else {
    sheets.push({
      sheetId: 0,
      title: "Sheet1",
      index: 0,
      hidden: false,
      rowCount: 100,
      columnCount: 26,
      frozenRowCount: 0,
      frozenColumnCount: 0,
      cells: new Map(),
      merges: [],
      columnWidths: new Map(),
      rowHeights: new Map(),
    });
  }
  const workbook: StoredSpreadsheet = {
    spreadsheetId,
    title,
    locale: "en_US",
    timeZone: "UTC",
    sheets,
    sheetSeq: sheets.reduce((max, s) => Math.max(max, s.sheetId), 0) + 1,
  };
  recalculateSpreadsheet(workbook);
  return workbook;
}

function qaDriveFiles(now: number, email: string, name: string): readonly SeededDriveFile[] {
  const hourMs = 3_600_000;
  const dayMs = 86_400_000;
  const iso = (deltaMs: number) => new Date(now + deltaMs).toISOString();
  const samplePng = createPngFixture({ width: 64, height: 64, rgba: [26, 115, 232, 255] });
  const samplePdf = buildMinimalPdf("Signed Contract", "Agreement between Alpha Compute and Lena Ruiz.");
  const sampleVideo = Buffer.alloc(64 * 1024);
  for (let i = 0; i < sampleVideo.length; i += 1) {
    sampleVideo[i] = i % 251;
  }
  return [
    {
      id: "qa-folder-projects",
      name: "Q4 Launch",
      mimeType: DRIVE_FOLDER_MIME,
      parents: ["root"],
      folderColorRgb: "#4986e7",
      starred: true,
      createdTime: iso(-14 * dayMs),
      modifiedTime: iso(-2 * hourMs),
      viewedByMeTime: iso(-1 * hourMs),
    },
    {
      id: "qa-doc-plan",
      name: "Launch Plan",
      mimeType: DRIVE_DOC_MIME,
      parents: ["qa-folder-projects"],
      starred: true,
      description: "Master Q4 product launch checklist and milestones",
      createdTime: iso(-10 * dayMs),
      modifiedTime: iso(-30 * 60_000),
      modifiedByMeTime: iso(-30 * 60_000),
      viewedByMeTime: iso(-15 * 60_000),
      accessProposals: [
        {
          proposalId: "qa-proposal-1",
          requesterEmailAddress: "noah@park.example",
          recipientEmailAddress: email,
          requestMessage: "Need access to review launch dates",
          rolesAndViews: [{ role: "writer" }],
          createTime: iso(-20 * 60_000),
        },
      ],
      comments: [
        {
          id: "qa-comment-1",
          content: "Let us finalize the release date before Friday.",
          authorEmail: "lena@ruiz.example",
          authorName: "Lena Ruiz",
          createdTime: iso(-45 * 60_000),
          modifiedTime: iso(-45 * 60_000),
          replies: [],
        },
      ],
    },
    {
      id: "qa-sheet-budget",
      name: "Q4 Budget",
      mimeType: DRIVE_SHEET_MIME,
      parents: ["qa-folder-projects"],
      createdTime: iso(-9 * dayMs),
      modifiedTime: iso(-3 * hourMs),
      modifiedByMeTime: iso(-3 * hourMs),
      viewedByMeTime: iso(-2 * hourMs),
    },
    {
      id: "qa-slide-deck",
      name: "Product Keynote",
      mimeType: DRIVE_SLIDE_MIME,
      parents: ["root"],
      createdTime: iso(-8 * dayMs),
      modifiedTime: iso(-4 * hourMs),
      modifiedByMeTime: iso(-4 * hourMs),
      viewedByMeTime: iso(-3 * hourMs),
    },
    {
      id: "qa-pdf-contract",
      name: "Signed Contract.pdf",
      mimeType: "application/pdf",
      parents: ["root"],
      content: samplePdf,
      createdTime: iso(-5 * dayMs),
      modifiedTime: iso(-5 * hourMs),
      viewedByMeTime: iso(-4 * hourMs),
    },
    {
      id: "qa-img-mockup",
      name: "App Mockup.png",
      mimeType: "image/png",
      parents: ["qa-folder-projects"],
      content: samplePng,
      createdTime: iso(-4 * dayMs),
      modifiedTime: iso(-6 * hourMs),
      viewedByMeTime: iso(-5 * hourMs),
    },
    {
      id: "qa-video-demo",
      name: "Demo Clip.mp4",
      mimeType: "video/mp4",
      parents: ["root"],
      content: sampleVideo,
      createdTime: iso(-3 * dayMs),
      modifiedTime: iso(-7 * hourMs),
      viewedByMeTime: iso(-6 * hourMs),
    },
    {
      id: "qa-text-notes",
      name: "Release Notes.txt",
      mimeType: "text/plain",
      parents: ["root"],
      content: "Alpha Phone v2 release notes: Drive, Docs, Sheets, and Slides support.",
      createdTime: iso(-2 * dayMs),
      modifiedTime: iso(-1 * hourMs),
      modifiedByMeTime: iso(-1 * hourMs),
      viewedByMeTime: iso(-30 * 60_000),
    },
    {
      id: "qa-shared-roadmap",
      name: "Partner Roadmap",
      mimeType: DRIVE_DOC_MIME,
      parents: [],
      shared: true,
      sharedWithMeTime: iso(-90 * 60_000),
      ownerEmail: "lena@ruiz.example",
      ownerName: "Lena Ruiz",
      createdTime: iso(-7 * dayMs),
      modifiedTime: iso(-90 * 60_000),
      viewedByMeTime: iso(-50 * 60_000),
      permissions: [
        { id: "perm-owner-lena", type: "user", role: "owner", emailAddress: "lena@ruiz.example", displayName: "Lena Ruiz" },
        { id: "perm-writer-me", type: "user", role: "writer", emailAddress: email, displayName: name },
      ],
    },
    {
      id: "qa-eng-rfc",
      name: "Architecture RFC.txt",
      mimeType: "text/plain",
      parents: ["qa-shared-eng"],
      driveId: "qa-shared-eng",
      content: "Shared drive engineering architecture document.",
      createdTime: iso(-6 * dayMs),
      modifiedTime: iso(-12 * hourMs),
    },
    {
      id: "qa-trashed-my",
      name: "Old Draft.txt",
      mimeType: "text/plain",
      parents: ["root"],
      trashed: true,
      content: "Superseded draft text.",
      createdTime: iso(-20 * dayMs),
      modifiedTime: iso(-10 * dayMs),
    },
    {
      id: "qa-trashed-eng",
      name: "Obsolete Spec.txt",
      mimeType: "text/plain",
      parents: ["qa-shared-eng"],
      driveId: "qa-shared-eng",
      trashed: true,
      content: "Old engineering spec in shared drive trash.",
      createdTime: iso(-20 * dayMs),
      modifiedTime: iso(-10 * dayMs),
    },
    {
      id: "qa-trashed-policy",
      name: "Locked Policy.pdf",
      mimeType: "application/pdf",
      parents: ["qa-shared-policy"],
      driveId: "qa-shared-policy",
      trashed: true,
      content: buildMinimalPdf("Locked Policy", "Cannot delete children in Company Policies."),
      createdTime: iso(-25 * dayMs),
      modifiedTime: iso(-15 * dayMs),
    },
    {
      id: "qa-abuse-file",
      name: "Suspicious Archive.bin",
      mimeType: "application/octet-stream",
      parents: ["root"],
      content: Buffer.from("flagged-payload-bytes", "utf8"),
      abuseWarning: true,
      createdTime: iso(-1 * dayMs),
      modifiedTime: iso(-1 * dayMs),
    },
    {
      id: "qa-large-doc",
      name: "Giant Manual",
      mimeType: DRIVE_DOC_MIME,
      parents: ["root"],
      exportTooLarge: true,
      createdTime: iso(-12 * dayMs),
      modifiedTime: iso(-2 * dayMs),
    },
  ];
}

/** Build the default deterministic QA Google Drive, Docs, Sheets, and Slides seed for one account. */
export function qaDriveSeed(now = Date.now(), email = "gmail@alpha.test", name = "Alpha Owner"): GoogleDriveSeed {
  const dayMs = 86_400_000;
  const iso = (deltaMs: number) => new Date(now + deltaMs).toISOString();
  return {
    quotaLimitBytes: DEFAULT_QUOTA_LIMIT_BYTES,
    drives: [
      {
        id: "qa-shared-eng",
        name: "Engineering Team",
        createdTime: iso(-30 * dayMs),
        capabilities: { canAddChildren: true, canDeleteChildren: true, canTrashChildren: true, canManageMembers: true },
      },
      {
        id: "qa-shared-policy",
        name: "Company Policies",
        createdTime: iso(-60 * dayMs),
        capabilities: { canAddChildren: false, canDeleteChildren: false, canTrashChildren: false, canManageMembers: false },
      },
    ],
    files: qaDriveFiles(now, email, name),
    documents: [
      {
        documentId: "qa-doc-plan",
        title: "Launch Plan",
        paragraphs: [
          { text: "Q4 Launch Plan", namedStyleType: "HEADING_1" },
          { text: "Ship Google Drive on Alpha Phone with full offline testing." },
          { text: "Verify Docs, Sheets, and Slides editors.", bulletPreset: "BULLET_CHECKBOX" },
        ],
      },
      {
        documentId: "qa-shared-roadmap",
        title: "Partner Roadmap",
        paragraphs: [
          { text: "Partner Roadmap", namedStyleType: "HEADING_1" },
          { text: "Joint Q4 milestones with Lena Ruiz." },
        ],
      },
      {
        documentId: "qa-large-doc",
        title: "Giant Manual",
        paragraphs: [
          { text: "Oversized Manual", namedStyleType: "HEADING_1" },
          { text: "This document simulates exceeding the 10 MiB synchronous files.export cap." },
        ],
      },
    ],
    spreadsheets: [
      {
        spreadsheetId: "qa-sheet-budget",
        title: "Q4 Budget",
        sheets: [
          {
            sheetId: 0,
            title: "Summary",
            frozenRowCount: 1,
            rows: [
              ["Category", "Amount"],
              ["Infra", 1200],
              ["Devices", 2400],
              ["QA", 900],
              ["Total", "=SUM(B2:B4)"],
              ["Average", "=AVERAGE(B2:B4)"],
            ],
          },
        ],
      },
    ],
    presentations: [
      {
        presentationId: "qa-slide-deck",
        title: "Product Keynote",
        slides: [
          {
            objectId: "slide-1",
            layoutId: "layout-title",
            title: "Alpha Phone Keynote",
            body: "Personal Agent Phone",
            speakerNotes: "Welcome everyone to the keynote.",
            backgroundHex: "#ffffff",
          },
          {
            objectId: "slide-2",
            layoutId: "layout-title-body",
            title: "Google Drive Integration",
            body: "Native Drive, Docs, Sheets, and Slides.",
            speakerNotes: "Highlight offline emulator parity.",
            backgroundHex: "#f8f9fa",
          },
        ],
      },
    ],
  };
}

/** Initialize mutable Drive, Docs, Sheets, and Slides state for one Google account. */
export function buildDriveAccountState(
  email: string,
  subject: string,
  name: string,
  seed?: GoogleDriveSeed,
): DriveAccountState {
  const effectiveSeed = seed ?? qaDriveSeed(Date.now(), email, name);
  const nowIso = new Date().toISOString();
  const state: DriveAccountState = {
    email,
    name,
    subject,
    quotaLimitBytes: effectiveSeed.quotaLimitBytes ?? DEFAULT_QUOTA_LIMIT_BYTES,
    fileSeq: 0,
    permSeq: 0,
    commentSeq: 0,
    replySeq: 0,
    revSeq: 0,
    opSeq: 0,
    drives: new Map(),
    files: new Map(),
    documents: new Map(),
    spreadsheets: new Map(),
    presentations: new Map(),
    uploadSessions: new Map(),
    downloads: new Map(),
  };

  for (const d of effectiveSeed.drives ?? []) {
    state.drives.set(d.id, {
      id: d.id,
      name: d.name,
      createdTime: d.createdTime ?? nowIso,
      hidden: d.hidden ?? false,
      capabilities: defaultSharedDriveCapabilities(d.capabilities),
    });
  }

  const seededDocMap = new Map((effectiveSeed.documents ?? []).map((doc) => [doc.documentId, doc]));
  const seededSheetMap = new Map((effectiveSeed.spreadsheets ?? []).map((sh) => [sh.spreadsheetId, sh]));
  const seededSlideMap = new Map((effectiveSeed.presentations ?? []).map((pr) => [pr.presentationId, pr]));

  for (const f of effectiveSeed.files ?? []) {
    const ownerEmail = f.ownerEmail ?? email;
    const ownerName = f.ownerName ?? name;
    const ownerUser = makeUser(ownerEmail, ownerName, ownerEmail.toLowerCase() === email.toLowerCase());
    const content = f.content === undefined
      ? Buffer.alloc(0)
      : typeof f.content === "string"
        ? Buffer.from(f.content, "utf8")
        : Buffer.from(f.content);
    const createdTime = f.createdTime ?? nowIso;
    const modifiedTime = f.modifiedTime ?? createdTime;
    const permissions: StoredPermission[] = f.permissions !== undefined && f.permissions.length > 0
      ? f.permissions.map((p) => ({ ...p }))
      : [{ id: `perm-owner-${f.id}`, type: "user", role: "owner", emailAddress: ownerEmail, displayName: ownerName }];
    const accessProposals: StoredAccessProposal[] = (f.accessProposals ?? []).map((ap) => ({
      fileId: f.id,
      proposalId: ap.proposalId,
      requesterEmailAddress: ap.requesterEmailAddress,
      recipientEmailAddress: ap.recipientEmailAddress ?? email,
      ...(ap.requestMessage !== undefined ? { requestMessage: ap.requestMessage } : {}),
      rolesAndViews: ap.rolesAndViews.map((rv) => ({ ...rv })),
      createTime: ap.createTime ?? modifiedTime,
    }));
    const comments: StoredComment[] = (f.comments ?? []).map((c) => ({
      id: c.id,
      content: c.content,
      author: makeUser(c.authorEmail, c.authorName, c.authorEmail.toLowerCase() === email.toLowerCase()),
      createdTime: c.createdTime ?? modifiedTime,
      modifiedTime: c.modifiedTime ?? c.createdTime ?? modifiedTime,
      deleted: false,
      resolved: c.resolved ?? false,
      ...(c.anchor !== undefined ? { anchor: c.anchor } : {}),
      ...(c.quotedFileContent !== undefined ? { quotedFileContent: { ...c.quotedFileContent } } : {}),
      replies: (c.replies ?? []).map((r) => ({
        id: r.id,
        content: r.content,
        author: makeUser(r.authorEmail, r.authorName, r.authorEmail.toLowerCase() === email.toLowerCase()),
        createdTime: r.createdTime ?? modifiedTime,
        modifiedTime: r.modifiedTime ?? r.createdTime ?? modifiedTime,
        deleted: false,
        ...(r.action !== undefined ? { action: r.action } : {}),
      })),
    }));
    const headRevisionId = `rev-${f.id}-1`;
    const revisions: StoredRevision[] = f.mimeType === DRIVE_FOLDER_MIME || f.mimeType === DRIVE_SHORTCUT_MIME
      ? []
      : [{
          id: headRevisionId,
          mimeType: f.mimeType,
          modifiedTime,
          keepForever: false,
          lastModifyingUser: ownerUser,
          ...(!isWorkspaceMime(f.mimeType) ? { size: String(content.length), md5Checksum: md5Hex(content), bytes: Buffer.from(content) } : {}),
        }];

    const stored: StoredDriveFile = {
      id: f.id,
      name: f.name,
      mimeType: f.mimeType,
      parents: f.parents !== undefined ? [...f.parents] : ["root"],
      ...(f.driveId !== undefined ? { driveId: f.driveId } : {}),
      trashed: f.trashed ?? false,
      starred: f.starred ?? false,
      shared: f.shared ?? permissions.some((p) => p.role !== "owner"),
      ...(f.sharedWithMeTime !== undefined ? { sharedWithMeTime: f.sharedWithMeTime } : {}),
      ...(f.description !== undefined ? { description: f.description } : {}),
      ...(f.folderColorRgb !== undefined ? { folderColorRgb: f.folderColorRgb } : {}),
      ...(f.shortcutDetails !== undefined ? { shortcutDetails: { ...f.shortcutDetails } } : {}),
      createdTime,
      modifiedTime,
      ...(f.modifiedByMeTime !== undefined ? { modifiedByMeTime: f.modifiedByMeTime } : {}),
      ...(f.viewedByMeTime !== undefined ? { viewedByMeTime: f.viewedByMeTime } : {}),
      version: 1,
      headRevisionId,
      owners: [ownerUser],
      lastModifyingUser: ownerUser,
      content,
      abuseWarning: f.abuseWarning ?? false,
      exportTooLarge: f.exportTooLarge ?? false,
      permissions,
      accessProposals,
      comments,
      revisions,
    };
    state.files.set(stored.id, stored);

    if (f.mimeType === DRIVE_DOC_MIME) {
      const sd = seededDocMap.get(f.id);
      state.documents.set(f.id, createEmptyDocument(f.id, sd?.title ?? f.name, sd?.paragraphs));
    } else if (f.mimeType === DRIVE_SHEET_MIME) {
      const ss = seededSheetMap.get(f.id);
      state.spreadsheets.set(f.id, createEmptySpreadsheet(f.id, ss?.title ?? f.name, ss?.sheets));
    } else if (f.mimeType === DRIVE_SLIDE_MIME) {
      const sp = seededSlideMap.get(f.id);
      state.presentations.set(f.id, createEmptyPresentation(f.id, sp?.title ?? f.name, sp?.slides));
    }
  }

  return state;
}

function fileTextCorpus(state: DriveAccountState, file: StoredDriveFile): string {
  const parts: string[] = [file.name, file.description ?? ""];
  for (const c of file.comments) {
    if (!c.deleted) parts.push(c.content);
  }
  if (file.mimeType === DRIVE_DOC_MIME) {
    const doc = state.documents.get(file.id);
    if (doc !== undefined) parts.push(extractDocPlainText(doc));
  } else if (file.mimeType === DRIVE_SHEET_MIME) {
    const sheet = state.spreadsheets.get(file.id);
    if (sheet !== undefined) parts.push(extractSpreadsheetPlainText(sheet));
  } else if (file.mimeType === DRIVE_SLIDE_MIME) {
    const pres = state.presentations.get(file.id);
    if (pres !== undefined) parts.push(extractPresentationPlainText(pres));
  } else if (file.mimeType.startsWith("text/") || file.mimeType === "application/json") {
    parts.push(file.content.toString("utf8"));
  }
  return parts.join("\n").toLowerCase();
}

function serializeDriveFile(state: DriveAccountState, file: StoredDriveFile, origin: string) {
  const isFolder = file.mimeType === DRIVE_FOLDER_MIME;
  const isWorkspace = isWorkspaceMime(file.mimeType);
  const isShortcut = file.mimeType === DRIVE_SHORTCUT_MIME;
  const sharedDrive = file.driveId !== undefined ? state.drives.get(file.driveId) : undefined;
  const canDelete = sharedDrive !== undefined ? sharedDrive.capabilities.canDeleteChildren : true;
  const canAddChildren = sharedDrive !== undefined ? sharedDrive.capabilities.canAddChildren : true;
  const quotaBytesUsed = isFolder || isWorkspace || isShortcut ? "0" : String(file.content.length);
  return {
    kind: "drive#file",
    id: file.id,
    name: file.name,
    mimeType: file.mimeType,
    parents: [...file.parents],
    ...(file.driveId !== undefined ? { driveId: file.driveId } : {}),
    trashed: file.trashed,
    starred: file.starred,
    shared: file.shared,
    ...(file.sharedWithMeTime !== undefined ? { sharedWithMeTime: file.sharedWithMeTime } : {}),
    ...(file.description !== undefined ? { description: file.description } : {}),
    ...(file.folderColorRgb !== undefined ? { folderColorRgb: file.folderColorRgb } : {}),
    ...(file.shortcutDetails !== undefined ? { shortcutDetails: { ...file.shortcutDetails } } : {}),
    createdTime: file.createdTime,
    modifiedTime: file.modifiedTime,
    ...(file.modifiedByMeTime !== undefined ? { modifiedByMeTime: file.modifiedByMeTime } : {}),
    ...(file.viewedByMeTime !== undefined ? { viewedByMeTime: file.viewedByMeTime } : {}),
    ...(!isFolder && !isWorkspace && !isShortcut ? { size: String(file.content.length), md5Checksum: md5Hex(file.content) } : {}),
    quotaBytesUsed,
    headRevisionId: file.headRevisionId,
    version: String(file.version),
    webViewLink: webViewLinkFor(file.id, file.mimeType),
    ...(!isFolder && !isWorkspace && !isShortcut ? { webContentLink: `${origin}/drive/v3/files/${encodeURIComponent(file.id)}?alt=media` } : {}),
    owners: file.owners,
    lastModifyingUser: file.lastModifyingUser,
    capabilities: {
      canEdit: true,
      canDelete,
      canShare: true,
      canTrash: sharedDrive !== undefined ? sharedDrive.capabilities.canTrashChildren : true,
      canDownload: !isFolder && !isShortcut,
      canAddChildren,
      canDeleteChildren: canDelete,
      canCopy: !isFolder && !isShortcut,
      canRename: true,
      canComment: true,
    },
    ...(isWorkspace ? { exportLinks: exportLinksFor(origin, file.id, file.mimeType) } : {}),
  };
}

type QToken =
  | { readonly kind: "str"; readonly value: string }
  | { readonly kind: "word"; readonly value: string }
  | { readonly kind: "op"; readonly value: string }
  | { readonly kind: "paren"; readonly value: "(" | ")" };

function tokenizeDriveQuery(q: string): QToken[] {
  const tokens: QToken[] = [];
  let i = 0;
  while (i < q.length) {
    const ch = q[i] ?? "";
    if (/\s/.test(ch)) {
      i += 1;
      continue;
    }
    if (ch === "(" || ch === ")") {
      tokens.push({ kind: "paren", value: ch });
      i += 1;
      continue;
    }
    if (ch === "'" || ch === '"') {
      const quote = ch;
      let val = "";
      i += 1;
      while (i < q.length) {
        const cur = q[i] ?? "";
        if (cur === "\\" && i + 1 < q.length) {
          val += q[i + 1] ?? "";
          i += 2;
        } else if (cur === quote) {
          i += 1;
          break;
        } else {
          val += cur;
          i += 1;
        }
      }
      tokens.push({ kind: "str", value: val });
      continue;
    }
    const two = q.slice(i, i + 2);
    if (two === "!=" || two === "<=" || two === ">=") {
      tokens.push({ kind: "op", value: two });
      i += 2;
      continue;
    }
    if (ch === "=" || ch === "<" || ch === ">") {
      tokens.push({ kind: "op", value: ch });
      i += 1;
      continue;
    }
    let word = "";
    while (i < q.length && !/[\s()'"=<>!]/.test(q[i] ?? "")) {
      word += q[i] ?? "";
      i += 1;
    }
    if (word !== "") tokens.push({ kind: "word", value: word });
  }
  return tokens;
}

function compareTimeValue(fileIso: string | undefined, op: string, targetIso: string): boolean {
  if (fileIso === undefined) return false;
  const left = Date.parse(fileIso);
  const right = Date.parse(targetIso);
  if (!Number.isFinite(left) || !Number.isFinite(right)) return false;
  if (op === "=") return left === right;
  if (op === "!=") return left !== right;
  if (op === ">") return left > right;
  if (op === ">=") return left >= right;
  if (op === "<") return left < right;
  if (op === "<=") return left <= right;
  return false;
}

function hasPrincipalRole(
  state: DriveAccountState,
  file: StoredDriveFile,
  rawPrincipal: string,
  collection: "owners" | "writers" | "readers",
): boolean {
  const email = rawPrincipal.toLowerCase() === "me" ? state.email.toLowerCase() : rawPrincipal.toLowerCase();
  if (collection === "owners") {
    return file.owners.some((o) => o.emailAddress.toLowerCase() === email)
      || file.permissions.some((p) => p.role === "owner" && p.emailAddress?.toLowerCase() === email);
  }
  if (collection === "writers") {
    return file.permissions.some(
      (p) => (p.role === "writer" || p.role === "organizer" || p.role === "fileOrganizer" || p.role === "owner")
        && (p.emailAddress?.toLowerCase() === email || p.type === "anyone"),
    );
  }
  return file.permissions.some(
    (p) => p.emailAddress?.toLowerCase() === email || p.type === "anyone",
  );
}

function evaluateDriveQuery(state: DriveAccountState, file: StoredDriveFile, q: string): boolean {
  const tokens = tokenizeDriveQuery(q);
  if (tokens.length === 0) return true;
  let pos = 0;
  const peek = () => tokens[pos];
  const consume = () => {
    const tok = tokens[pos];
    pos += 1;
    return tok;
  };

  const parseOr = (): boolean => {
    let left = parseAnd();
    while (peek()?.kind === "word" && peek()?.value.toLowerCase() === "or") {
      consume();
      const right = parseAnd();
      left = left || right;
    }
    return left;
  };

  const parseAnd = (): boolean => {
    let left = parseNot();
    while (peek()?.kind === "word" && peek()?.value.toLowerCase() === "and") {
      consume();
      const right = parseNot();
      left = left && right;
    }
    return left;
  };

  const parseNot = (): boolean => {
    if (peek()?.kind === "word" && peek()?.value.toLowerCase() === "not") {
      consume();
      return !parseNot();
    }
    return parsePrimary();
  };

  const parsePrimary = (): boolean => {
    const first = consume();
    if (first === undefined) return true;
    if (first.kind === "paren" && first.value === "(") {
      const inner = parseOr();
      if (peek()?.kind === "paren" && peek()?.value === ")") consume();
      return inner;
    }
    if (first.kind === "str" && peek()?.kind === "word" && peek()?.value.toLowerCase() === "in") {
      consume();
      const collection = consume();
      const colName = collection?.kind === "word" ? collection.value.toLowerCase() : "";
      if (colName === "parents") {
        return file.parents.includes(first.value);
      }
      if (colName === "owners" || colName === "writers" || colName === "readers") {
        return hasPrincipalRole(state, file, first.value, colName);
      }
      return false;
    }
    if (first.kind === "word") {
      const field = first.value.toLowerCase();
      if (field === "sharedwithme" && (peek() === undefined || (peek()?.kind === "word" && (peek()?.value.toLowerCase() === "and" || peek()?.value.toLowerCase() === "or")) || (peek()?.kind === "paren" && peek()?.value === ")"))) {
        return file.sharedWithMeTime !== undefined;
      }
      const opTok = consume();
      const valTok = consume();
      const op = opTok !== undefined ? opTok.value.toLowerCase() : "";
      const val = valTok !== undefined ? valTok.value : "";
      if (field === "trashed") {
        const expected = val.toLowerCase() === "true";
        return op === "!=" ? file.trashed !== expected : file.trashed === expected;
      }
      if (field === "starred") {
        const expected = val.toLowerCase() === "true";
        return op === "!=" ? file.starred !== expected : file.starred === expected;
      }
      if (field === "sharedwithme") {
        const expected = val.toLowerCase() === "true";
        const isShared = file.sharedWithMeTime !== undefined;
        return op === "!=" ? isShared !== expected : isShared === expected;
      }
      if (field === "mimetype") {
        if (op === "=") return file.mimeType === val;
        if (op === "!=") return file.mimeType !== val;
        if (op === "contains") return file.mimeType.toLowerCase().includes(val.toLowerCase());
        return false;
      }
      if (field === "name") {
        if (op === "=") return file.name === val;
        if (op === "!=") return file.name !== val;
        if (op === "contains") return file.name.toLowerCase().includes(val.toLowerCase());
        return false;
      }
      if (field === "fulltext" && op === "contains") {
        return fileTextCorpus(state, file).includes(val.toLowerCase());
      }
      if (field === "modifiedtime") return compareTimeValue(file.modifiedTime, op, val);
      if (field === "createdtime") return compareTimeValue(file.createdTime, op, val);
      if (field === "viewedbymetime") return compareTimeValue(file.viewedByMeTime, op, val);
      if (field === "modifiedbymetime") return compareTimeValue(file.modifiedByMeTime, op, val);
      if (field === "sharedwithmetime") return compareTimeValue(file.sharedWithMeTime, op, val);
    }
    return true;
  };

  return parseOr();
}

function fileTimeMs(iso: string | undefined): number {
  if (iso === undefined) return 0;
  const parsed = Date.parse(iso);
  return Number.isFinite(parsed) ? parsed : 0;
}

function compareByOrderKey(left: StoredDriveFile, right: StoredDriveFile, key: string): number {
  if (key === "folder") {
    const lf = left.mimeType === DRIVE_FOLDER_MIME ? 0 : 1;
    const rf = right.mimeType === DRIVE_FOLDER_MIME ? 0 : 1;
    return lf - rf;
  }
  if (key === "name" || key === "name_natural") {
    return left.name.localeCompare(right.name, "en", { numeric: key === "name_natural", sensitivity: "base" });
  }
  if (key === "modifiedTime") return fileTimeMs(left.modifiedTime) - fileTimeMs(right.modifiedTime);
  if (key === "modifiedByMeTime") return fileTimeMs(left.modifiedByMeTime ?? left.modifiedTime) - fileTimeMs(right.modifiedByMeTime ?? right.modifiedTime);
  if (key === "viewedByMeTime") return fileTimeMs(left.viewedByMeTime) - fileTimeMs(right.viewedByMeTime);
  if (key === "sharedWithMeTime") return fileTimeMs(left.sharedWithMeTime) - fileTimeMs(right.sharedWithMeTime);
  if (key === "createdTime") return fileTimeMs(left.createdTime) - fileTimeMs(right.createdTime);
  if (key === "quotaBytesUsed") return left.content.length - right.content.length;
  if (key === "starred") return Number(left.starred) - Number(right.starred);
  if (key === "recency") {
    const lr = Math.max(fileTimeMs(left.modifiedTime), fileTimeMs(left.viewedByMeTime), fileTimeMs(left.modifiedByMeTime));
    const rr = Math.max(fileTimeMs(right.modifiedTime), fileTimeMs(right.viewedByMeTime), fileTimeMs(right.modifiedByMeTime));
    return lr - rr;
  }
  return 0;
}

function sortDriveFiles(files: readonly StoredDriveFile[], orderByRaw: string | null): StoredDriveFile[] {
  const raw = (orderByRaw ?? "modifiedTime desc").trim();
  const specs = raw
    .split(",")
    .map((part) => part.trim())
    .filter(Boolean)
    .map((part) => {
      const pieces = part.split(/\s+/);
      return { key: pieces[0] ?? "modifiedTime", desc: (pieces[1] ?? "asc").toLowerCase() === "desc" };
    });
  return [...files].toSorted((left, right) => {
    for (const spec of specs) {
      const cmp = compareByOrderKey(left, right, spec.key);
      if (cmp !== 0) return spec.desc ? -cmp : cmp;
    }
    return left.id.localeCompare(right.id);
  });
}

function decodeCursorOffset(token: string | null): number {
  if (token === null || token.trim() === "") return 0;
  try {
    const parsed = JSON.parse(Buffer.from(token, "base64url").toString("utf8")) as { o?: unknown };
    if (typeof parsed.o === "number" && Number.isInteger(parsed.o) && parsed.o >= 0) return parsed.o;
  } catch {
    const asInt = Number(token);
    if (Number.isInteger(asInt) && asInt >= 0) return asInt;
  }
  return 0;
}

function encodeCursorOffset(offset: number): string {
  return Buffer.from(JSON.stringify({ o: offset }), "utf8").toString("base64url");
}

function paginateCursor<T>(
  rows: readonly T[],
  query: URLSearchParams,
  defaultPageSize: number,
  maxPageSize: number,
): { readonly items: readonly T[]; readonly nextPageToken?: string } {
  const rawSize = Number(query.get("pageSize") ?? String(defaultPageSize));
  const pageSize = Math.max(1, Math.min(maxPageSize, Number.isFinite(rawSize) && rawSize > 0 ? Math.floor(rawSize) : defaultPageSize));
  const offset = decodeCursorOffset(query.get("pageToken"));
  const items = rows.slice(offset, offset + pageSize);
  const nextPageToken = offset + pageSize < rows.length ? encodeCursorOffset(offset + pageSize) : undefined;
  return { items, ...(nextPageToken !== undefined ? { nextPageToken } : {}) };
}

function bumpFileRevision(state: DriveAccountState, file: StoredDriveFile, bytes?: Buffer): void {
  state.revSeq += 1;
  const nowIso = new Date().toISOString();
  file.modifiedTime = nowIso;
  file.modifiedByMeTime = nowIso;
  file.version += 1;
  file.headRevisionId = `rev-${file.id}-${file.version}`;
  file.lastModifyingUser = makeUser(state.email, state.name, true);
  if (bytes !== undefined) {
    file.content = Buffer.from(bytes);
  }
  if (file.mimeType !== DRIVE_FOLDER_MIME && file.mimeType !== DRIVE_SHORTCUT_MIME) {
    file.revisions.push({
      id: file.headRevisionId,
      mimeType: file.mimeType,
      modifiedTime: nowIso,
      keepForever: false,
      lastModifyingUser: file.lastModifyingUser,
      ...(!isWorkspaceMime(file.mimeType)
        ? { size: String(file.content.length), md5Checksum: md5Hex(file.content), bytes: Buffer.from(file.content) }
        : {}),
    });
  }
}

function resolveDriveIdForParents(state: DriveAccountState, parents: readonly string[]): string | undefined {
  for (const parentId of parents) {
    if (state.drives.has(parentId)) return parentId;
    const parentFile = state.files.get(parentId);
    if (parentFile?.driveId !== undefined) return parentFile.driveId;
  }
  return undefined;
}

function createDriveFileRecord(
  state: DriveAccountState,
  metadata: Record<string, unknown>,
  content: Buffer,
  fallbackMimeType?: string,
): StoredDriveFile | DriveWireAnswer {
  const mimeType = asString(metadata.mimeType) ?? fallbackMimeType ?? "application/octet-stream";
  const name = asString(metadata.name) ?? "Untitled";
  const parentsRaw = asStringArray(metadata.parents);
  const parents = parentsRaw !== undefined && parentsRaw.length > 0 ? parentsRaw : ["root"];
  let shortcutDetails: { readonly targetId: string; readonly targetMimeType?: string } | undefined;
  if (mimeType === DRIVE_SHORTCUT_MIME) {
    const detailsRec = asRecord(metadata.shortcutDetails);
    const targetId = asString(detailsRec?.targetId);
    if (targetId === undefined) {
      return driveError(400, "INVALID_ARGUMENT", "shortcutDetails.targetId is required for shortcuts");
    }
    const target = state.files.get(targetId);
    if (target === undefined) {
      return driveError(404, "NOT_FOUND", `Shortcut target file not found: ${targetId}`);
    }
    shortcutDetails = { targetId, targetMimeType: target.mimeType };
  }
  state.fileSeq += 1;
  const id = `qa-file-${state.fileSeq}`;
  const nowIso = new Date().toISOString();
  const owner = makeUser(state.email, state.name, true);
  const driveId = resolveDriveIdForParents(state, parents);
  const headRevisionId = `rev-${id}-1`;
  const revisions: StoredRevision[] = mimeType === DRIVE_FOLDER_MIME || mimeType === DRIVE_SHORTCUT_MIME
    ? []
    : [{
        id: headRevisionId,
        mimeType,
        modifiedTime: nowIso,
        keepForever: false,
        lastModifyingUser: owner,
        ...(!isWorkspaceMime(mimeType) ? { size: String(content.length), md5Checksum: md5Hex(content), bytes: Buffer.from(content) } : {}),
      }];
  const stored: StoredDriveFile = {
    id,
    name,
    mimeType,
    parents,
    ...(driveId !== undefined ? { driveId } : {}),
    trashed: asBoolean(metadata.trashed) ?? false,
    starred: asBoolean(metadata.starred) ?? false,
    shared: false,
    ...(asString(metadata.description) !== undefined ? { description: asString(metadata.description) } : {}),
    ...(asString(metadata.folderColorRgb) !== undefined ? { folderColorRgb: asString(metadata.folderColorRgb) } : {}),
    ...(shortcutDetails !== undefined ? { shortcutDetails } : {}),
    createdTime: nowIso,
    modifiedTime: nowIso,
    modifiedByMeTime: nowIso,
    viewedByMeTime: nowIso,
    version: 1,
    headRevisionId,
    owners: [owner],
    lastModifyingUser: owner,
    content: Buffer.from(content),
    abuseWarning: false,
    exportTooLarge: false,
    permissions: [{ id: `perm-owner-${id}`, type: "user", role: "owner", emailAddress: state.email, displayName: state.name }],
    accessProposals: [],
    comments: [],
    revisions,
  };
  state.files.set(id, stored);
  if (mimeType === DRIVE_DOC_MIME && !state.documents.has(id)) {
    state.documents.set(id, createEmptyDocument(id, name));
  } else if (mimeType === DRIVE_SHEET_MIME && !state.spreadsheets.has(id)) {
    state.spreadsheets.set(id, createEmptySpreadsheet(id, name));
  } else if (mimeType === DRIVE_SLIDE_MIME && !state.presentations.has(id)) {
    state.presentations.set(id, createEmptyPresentation(id, name));
  }
  return stored;
}

function parseMultipartUpload(
  contentTypeHeader: string,
  rawBytes: Buffer,
): { readonly metadata: Record<string, unknown>; readonly mediaType: string; readonly mediaBytes: Buffer } | undefined {
  const boundaryMatch = /boundary=(?:"([^"]+)"|([^;\s]+))/i.exec(contentTypeHeader);
  const boundary = boundaryMatch?.[1] ?? boundaryMatch?.[2];
  if (boundary === undefined || boundary === "") return undefined;
  const delim = Buffer.from(`--${boundary}`, "ascii");
  const positions: number[] = [];
  let cursor = 0;
  while (cursor < rawBytes.length) {
    const idx = rawBytes.indexOf(delim, cursor);
    if (idx < 0) break;
    positions.push(idx);
    cursor = idx + delim.length;
  }
  if (positions.length < 3) return undefined;
  const parts: { readonly headers: Record<string, string>; readonly body: Buffer }[] = [];
  for (let i = 0; i < positions.length - 1; i += 1) {
    let start = (positions[i] ?? 0) + delim.length;
    if (rawBytes[start] === 0x2d && rawBytes[start + 1] === 0x2d) break;
    if (rawBytes[start] === 0x0d && rawBytes[start + 1] === 0x0a) start += 2;
    else if (rawBytes[start] === 0x0a) start += 1;
    let end = positions[i + 1] ?? rawBytes.length;
    if (rawBytes[end - 2] === 0x0d && rawBytes[end - 1] === 0x0a) end -= 2;
    else if (rawBytes[end - 1] === 0x0a) end -= 1;
    const slice = rawBytes.subarray(start, end);
    const crlfSep = slice.indexOf(Buffer.from("\r\n\r\n", "ascii"));
    const lfSep = slice.indexOf(Buffer.from("\n\n", "ascii"));
    const sepIdx = crlfSep >= 0 ? crlfSep : lfSep;
    const sepLen = crlfSep >= 0 ? 4 : 2;
    if (sepIdx < 0) continue;
    const headerLines = slice.subarray(0, sepIdx).toString("utf8").split(/\r?\n/);
    const headers: Record<string, string> = {};
    for (const line of headerLines) {
      const colon = line.indexOf(":");
      if (colon <= 0) continue;
      headers[line.slice(0, colon).trim().toLowerCase()] = line.slice(colon + 1).trim();
    }
    parts.push({ headers, body: Buffer.from(slice.subarray(sepIdx + sepLen)) });
  }
  if (parts.length < 2) return undefined;
  const metaPart = parts[0];
  const mediaPart = parts[1];
  if (metaPart === undefined || mediaPart === undefined) return undefined;
  const metadata = parseJsonObject(metaPart.body.toString("utf8")) ?? {};
  const mediaType = mediaPart.headers["content-type"]?.split(";")[0]?.trim() ?? "application/octet-stream";
  return { metadata, mediaType, mediaBytes: mediaPart.body };
}

function extractDocPlainText(doc: StoredDocument): string {
  const lines: string[] = [];
  for (const block of doc.blocks) {
    if (block.kind === "paragraph") {
      lines.push(block.elements.map((el) => (el.kind === "text" ? el.run?.text ?? "" : el.kind === "pageBreak" ? "\f" : "")).join(""));
    } else {
      lines.push(block.cells.map((row) => row.join("\t")).join("\n"));
    }
  }
  return lines.join("");
}

function extractSpreadsheetPlainText(workbook: StoredSpreadsheet): string {
  const lines: string[] = [];
  for (const sheet of workbook.sheets) {
    lines.push(sheet.title);
    for (const cell of sheet.cells.values()) {
      if (cell.formattedValue !== undefined && cell.formattedValue !== "") lines.push(cell.formattedValue);
    }
  }
  return lines.join("\n");
}

function extractSpreadsheetCsv(workbook: StoredSpreadsheet, separator: "," | "\t"): string {
  const sheet = workbook.sheets[0];
  if (sheet === undefined) return "";
  let maxRow = -1;
  let maxCol = -1;
  for (const key of sheet.cells.keys()) {
    const [rStr, cStr] = key.split(":");
    const r = Number(rStr);
    const c = Number(cStr);
    if (r > maxRow) maxRow = r;
    if (c > maxCol) maxCol = c;
  }
  if (maxRow < 0 || maxCol < 0) return "";
  const rows: string[] = [];
  for (let r = 0; r <= maxRow; r += 1) {
    const cols: string[] = [];
    for (let c = 0; c <= maxCol; c += 1) {
      const raw = sheet.cells.get(cellKey(r, c))?.formattedValue ?? "";
      if (separator === "," && /[,"\n]/.test(raw)) {
        cols.push(`"${raw.replace(/"/g, '""')}"`);
      } else {
        cols.push(raw);
      }
    }
    rows.push(cols.join(separator));
  }
  return rows.join("\n");
}

function extractPresentationPlainText(pres: StoredPresentation): string {
  const lines: string[] = [pres.title];
  for (const slide of pres.slides) {
    for (const el of slide.elements) {
      if (el.kind === "shape" && el.textSpans !== undefined) {
        lines.push(el.textSpans.map((s) => s.content).join(""));
      }
    }
    const notes = slide.speakerNotes.map((s) => s.content).join("");
    if (notes !== "") lines.push(notes);
  }
  return lines.join("\n");
}

function renderWorkspaceExport(state: DriveAccountState, file: StoredDriveFile, targetMime: string): Buffer | undefined {
  const allowed = EXPORT_FORMATS[file.mimeType];
  if (allowed === undefined || !allowed.includes(targetMime)) return undefined;
  if (file.mimeType === DRIVE_DOC_MIME) {
    const doc = state.documents.get(file.id);
    const plain = doc !== undefined ? extractDocPlainText(doc) : file.name;
    if (targetMime === "text/plain") return Buffer.from(plain, "utf8");
    if (targetMime === "text/markdown") return Buffer.from(`# ${file.name}\n\n${plain}`, "utf8");
    if (targetMime === "text/html") return Buffer.from(`<!doctype html><html><body><h1>${file.name}</h1><p>${plain.replace(/</g, "&lt;")}</p></body></html>`, "utf8");
    if (targetMime === "application/pdf") return buildMinimalPdf(file.name, plain);
    return Buffer.from(`PK\x03\x04DOCX:${file.name}\n${plain}`, "utf8");
  }
  if (file.mimeType === DRIVE_SHEET_MIME) {
    const wb = state.spreadsheets.get(file.id);
    if (targetMime === "text/csv") return Buffer.from(wb !== undefined ? extractSpreadsheetCsv(wb, ",") : "", "utf8");
    if (targetMime === "text/tab-separated-values") return Buffer.from(wb !== undefined ? extractSpreadsheetCsv(wb, "\t") : "", "utf8");
    const plain = wb !== undefined ? extractSpreadsheetPlainText(wb) : file.name;
    if (targetMime === "application/pdf") return buildMinimalPdf(file.name, plain);
    return Buffer.from(`PK\x03\x04XLSX:${file.name}\n${plain}`, "utf8");
  }
  if (file.mimeType === DRIVE_SLIDE_MIME) {
    const pres = state.presentations.get(file.id);
    const plain = pres !== undefined ? extractPresentationPlainText(pres) : file.name;
    if (targetMime === "text/plain") return Buffer.from(plain, "utf8");
    if (targetMime === "application/pdf") return buildMinimalPdf(file.name, plain);
    return Buffer.from(`PK\x03\x04PPTX:${file.name}\n${plain}`, "utf8");
  }
  return undefined;
}

function handleBinaryRangeDownload(file: StoredDriveFile, headers: IncomingHttpHeaders, url: URL): DriveWireAnswer {
  if (isWorkspaceMime(file.mimeType) || file.mimeType === DRIVE_FOLDER_MIME) {
    return driveError(403, "PERMISSION_DENIED", "Only files with binary content can be downloaded. Use Export with Docs Editors files.", "fileNotDownloadable");
  }
  if (file.abuseWarning && url.searchParams.get("acknowledgeAbuse") !== "true") {
    return driveError(
      403,
      "PERMISSION_DENIED",
      "This file has been identified as malware or spam and cannot be downloaded.",
      "cannotDownloadAbusiveFile",
    );
  }
  const total = file.content.length;
  const rangeHeader = typeof headers.range === "string" ? headers.range.trim() : undefined;
  if (rangeHeader !== undefined && rangeHeader !== "") {
    const match = /^bytes=(\d*)-(\d*)$/i.exec(rangeHeader);
    if (match === null) {
      return driveError(416, "OUT_OF_RANGE", "Requested range not satisfiable", "invalidRange", { "content-range": `bytes */${total}` });
    }
    const startRaw = match[1] ?? "";
    const endRaw = match[2] ?? "";
    let start: number;
    let end: number;
    if (startRaw === "" && endRaw !== "") {
      const suffix = Number(endRaw);
      if (!Number.isInteger(suffix) || suffix <= 0 || total === 0) {
        return driveError(416, "OUT_OF_RANGE", "Requested range not satisfiable", "invalidRange", { "content-range": `bytes */${total}` });
      }
      start = Math.max(0, total - suffix);
      end = total - 1;
    } else if (startRaw !== "") {
      start = Number(startRaw);
      end = endRaw === "" ? total - 1 : Math.min(total - 1, Number(endRaw));
      if (!Number.isInteger(start) || !Number.isInteger(end) || start < 0 || start >= total || start > end) {
        return driveError(416, "OUT_OF_RANGE", "Requested range not satisfiable", "invalidRange", { "content-range": `bytes */${total}` });
      }
    } else {
      return driveError(416, "OUT_OF_RANGE", "Requested range not satisfiable", "invalidRange", { "content-range": `bytes */${total}` });
    }
    const slice = Buffer.from(file.content.subarray(start, end + 1));
    return {
      status: 206,
      type: file.mimeType,
      body: slice,
      headers: {
        "accept-ranges": "bytes",
        "content-range": `bytes ${start}-${end}/${total}`,
        "content-length": String(slice.length),
      },
    };
  }
  return {
    status: 200,
    type: file.mimeType,
    body: Buffer.from(file.content),
    headers: {
      "accept-ranges": "bytes",
      "content-length": String(total),
    },
  };
}

function handleUploadRoutes(
  state: DriveAccountState,
  method: string,
  rest: string,
  url: URL,
  headers: IncomingHttpHeaders,
  body: string,
  rawBytes: Buffer,
): DriveWireAnswer | undefined {
  const origin = requestOrigin(url, headers);
  const uploadType = url.searchParams.get("uploadType") ?? "";
  const uploadId = url.searchParams.get("upload_id");
  const isCollection = rest === "/files";
  const itemMatch = /^\/files\/([^/]+)$/.exec(rest);
  const targetFileId = itemMatch !== null ? decodeURIComponent(itemMatch[1] ?? "") : undefined;

  if (method === "PUT" && uploadId !== null) {
    const session = state.uploadSessions.get(uploadId);
    if (session === undefined) return driveError(404, "NOT_FOUND", "Resumable upload session not found");
    if (session.completedFileId !== undefined) {
      const doneFile = state.files.get(session.completedFileId);
      if (doneFile !== undefined) return jsonAnswer(200, serializeDriveFile(state, doneFile, origin));
    }
    const contentRange = typeof headers["content-range"] === "string" ? headers["content-range"].trim() : undefined;
    if (contentRange !== undefined && /^bytes \*\/(\d+|\*)$/i.test(contentRange)) {
      const probeHeaders: Record<string, string> = session.receivedBytes > 0 ? { range: `bytes=0-${session.receivedBytes - 1}` } : {};
      return { status: 308, type: "text/plain", body: Buffer.alloc(0), headers: probeHeaders };
    }
    let isFinal = true;
    if (contentRange !== undefined) {
      const parsedRange = /^bytes (\d+)-(\d+)\/(\d+|\*)$/i.exec(contentRange);
      if (parsedRange === null) return driveError(400, "INVALID_ARGUMENT", "Invalid Content-Range header");
      const start = Number(parsedRange[1]);
      const end = Number(parsedRange[2]);
      const totalStr = parsedRange[3] ?? "*";
      const expectedChunkLen = end - start + 1;
      if (start !== session.receivedBytes) {
        const probeHeaders: Record<string, string> = session.receivedBytes > 0 ? { range: `bytes=0-${session.receivedBytes - 1}` } : {};
        return { status: 308, type: "text/plain", body: Buffer.alloc(0), headers: probeHeaders };
      }
      if (rawBytes.length !== expectedChunkLen) {
        return driveError(400, "INVALID_ARGUMENT", `Chunk byte length ${rawBytes.length} does not match Content-Range length ${expectedChunkLen}`);
      }
      isFinal = totalStr !== "*" && end + 1 === Number(totalStr);
      if (!isFinal && rawBytes.length % RESUMABLE_CHUNK_GRANULARITY !== 0) {
        return driveError(400, "INVALID_ARGUMENT", "Non-final chunk size must be a multiple of 256 KiB (262144 bytes).");
      }
    }
    if (rawBytes.length > 0) {
      session.chunks.push(Buffer.from(rawBytes));
      session.receivedBytes += rawBytes.length;
    }
    if (!isFinal) {
      return {
        status: 308,
        type: "text/plain",
        body: Buffer.alloc(0),
        headers: { range: `bytes=0-${session.receivedBytes - 1}` },
      };
    }
    const fullBytes = Buffer.concat(session.chunks);
    if (session.targetFileId !== undefined) {
      const existing = state.files.get(session.targetFileId);
      if (existing === undefined) return driveError(404, "NOT_FOUND", "Target file not found");
      const nextName = asString(session.metadata.name);
      if (nextName !== undefined) existing.name = nextName;
      if (asString(session.metadata.description) !== undefined) existing.description = asString(session.metadata.description);
      bumpFileRevision(state, existing, fullBytes);
      session.completedFileId = existing.id;
      return jsonAnswer(200, serializeDriveFile(state, existing, origin));
    }
    const created = createDriveFileRecord(state, session.metadata, fullBytes, session.contentType);
    if ("status" in created) return created;
    session.completedFileId = created.id;
    return jsonAnswer(200, serializeDriveFile(state, created, origin));
  }

  if (method === "POST" && isCollection) {
    if (uploadType === "resumable") {
      const metadata = parseJsonObject(body) ?? {};
      const xType = typeof headers["x-upload-content-type"] === "string" ? headers["x-upload-content-type"] : undefined;
      const xLen = typeof headers["x-upload-content-length"] === "string" ? Number(headers["x-upload-content-length"]) : undefined;
      const newUploadId = randomToken("resumable_", 12);
      state.uploadSessions.set(newUploadId, {
        uploadId: newUploadId,
        metadata,
        contentType: xType ?? asString(metadata.mimeType) ?? "application/octet-stream",
        ...(xLen !== undefined && Number.isFinite(xLen) ? { expectedLength: xLen } : {}),
        chunks: [],
        receivedBytes: 0,
      });
      const sessionUri = `${origin}/upload/drive/v3/files?uploadType=resumable&upload_id=${encodeURIComponent(newUploadId)}`;
      return { status: 200, type: "application/json", body: Buffer.alloc(0), headers: { location: sessionUri } };
    }
    if (uploadType === "multipart") {
      const ct = typeof headers["content-type"] === "string" ? headers["content-type"] : "";
      const parsed = parseMultipartUpload(ct, rawBytes);
      if (parsed === undefined) return driveError(400, "INVALID_ARGUMENT", "Malformed multipart upload body");
      const created = createDriveFileRecord(state, parsed.metadata, parsed.mediaBytes, parsed.mediaType);
      if ("status" in created) return created;
      return jsonAnswer(200, serializeDriveFile(state, created, origin));
    }
    if (uploadType === "media") {
      const ct = (typeof headers["content-type"] === "string" ? headers["content-type"] : "application/octet-stream").split(";")[0]?.trim() ?? "application/octet-stream";
      const created = createDriveFileRecord(state, { name: "Untitled", mimeType: ct }, rawBytes, ct);
      if ("status" in created) return created;
      return jsonAnswer(200, serializeDriveFile(state, created, origin));
    }
    return driveError(400, "INVALID_ARGUMENT", "Unsupported uploadType");
  }

  if (method === "PATCH" && targetFileId !== undefined) {
    const existing = state.files.get(targetFileId);
    if (existing === undefined) return driveError(404, "NOT_FOUND", "File not found");
    if (uploadType === "resumable") {
      const metadata = parseJsonObject(body) ?? {};
      const xType = typeof headers["x-upload-content-type"] === "string" ? headers["x-upload-content-type"] : existing.mimeType;
      const newUploadId = randomToken("resumable_", 12);
      state.uploadSessions.set(newUploadId, {
        uploadId: newUploadId,
        targetFileId: existing.id,
        metadata,
        contentType: xType,
        chunks: [],
        receivedBytes: 0,
      });
      const sessionUri = `${origin}/upload/drive/v3/files/${encodeURIComponent(existing.id)}?uploadType=resumable&upload_id=${encodeURIComponent(newUploadId)}`;
      return { status: 200, type: "application/json", body: Buffer.alloc(0), headers: { location: sessionUri } };
    }
    if (uploadType === "multipart") {
      const ct = typeof headers["content-type"] === "string" ? headers["content-type"] : "";
      const parsed = parseMultipartUpload(ct, rawBytes);
      if (parsed === undefined) return driveError(400, "INVALID_ARGUMENT", "Malformed multipart upload body");
      const nextName = asString(parsed.metadata.name);
      if (nextName !== undefined) existing.name = nextName;
      if (asString(parsed.metadata.description) !== undefined) existing.description = asString(parsed.metadata.description);
      const nextMime = asString(parsed.metadata.mimeType);
      if (nextMime !== undefined) existing.mimeType = nextMime;
      bumpFileRevision(state, existing, parsed.mediaBytes);
      return jsonAnswer(200, serializeDriveFile(state, existing, origin));
    }
    bumpFileRevision(state, existing, rawBytes);
    return jsonAnswer(200, serializeDriveFile(state, existing, origin));
  }

  return undefined;
}

function handlePermissionsRoutes(
  state: DriveAccountState,
  file: StoredDriveFile,
  method: string,
  subpath: string,
  url: URL,
  body: string,
): DriveWireAnswer | undefined {
  if (subpath === "" && method === "GET") {
    return jsonAnswer(200, {
      kind: "drive#permissionList",
      permissions: file.permissions.map((p) => ({
        kind: "drive#permission",
        id: p.id,
        type: p.type,
        role: p.role,
        ...(p.emailAddress !== undefined ? { emailAddress: p.emailAddress } : {}),
        ...(p.displayName !== undefined ? { displayName: p.displayName } : {}),
        ...(p.domain !== undefined ? { domain: p.domain } : {}),
        ...(p.allowFileDiscovery !== undefined ? { allowFileDiscovery: p.allowFileDiscovery } : {}),
        ...(p.expirationTime !== undefined ? { expirationTime: p.expirationTime } : {}),
      })),
    });
  }
  if (subpath === "" && method === "POST") {
    const parsed = parseJsonObject(body);
    if (parsed === undefined) return driveError(400, "INVALID_ARGUMENT", "Invalid permission payload");
    const type = asString(parsed.type);
    const role = asString(parsed.role);
    if (type !== "user" && type !== "group" && type !== "domain" && type !== "anyone") {
      return driveError(400, "INVALID_ARGUMENT", "Invalid permission type");
    }
    if (role !== "owner" && role !== "organizer" && role !== "fileOrganizer" && role !== "writer" && role !== "commenter" && role !== "reader") {
      return driveError(400, "INVALID_ARGUMENT", "Invalid permission role");
    }
    const emailAddress = asString(parsed.emailAddress);
    const domain = asString(parsed.domain);
    if ((type === "user" || type === "group") && (emailAddress === undefined || emailAddress.trim() === "")) {
      return driveError(400, "INVALID_ARGUMENT", "emailAddress is required for user/group permissions");
    }
    if (type === "domain" && (domain === undefined || domain.trim() === "")) {
      return driveError(400, "INVALID_ARGUMENT", "domain is required for domain permissions");
    }
    state.permSeq += 1;
    const permId = type === "anyone" ? "anyoneWithLink" : `perm-${state.permSeq}`;
    const existingIdx = file.permissions.findIndex((p) => (type === "anyone" ? p.type === "anyone" : p.emailAddress?.toLowerCase() === emailAddress?.toLowerCase() && p.type === type));
    const notify = url.searchParams.get("sendNotificationEmail") !== "false";
    const emailMessage = url.searchParams.get("emailMessage") ?? undefined;
    const created: StoredPermission = {
      id: existingIdx >= 0 ? (file.permissions[existingIdx]?.id ?? permId) : permId,
      type,
      role,
      ...(emailAddress !== undefined ? { emailAddress, displayName: asString(parsed.displayName) ?? emailAddress.split("@")[0] } : {}),
      ...(domain !== undefined ? { domain } : {}),
      ...(asBoolean(parsed.allowFileDiscovery) !== undefined ? { allowFileDiscovery: asBoolean(parsed.allowFileDiscovery) } : {}),
      ...(asString(parsed.expirationTime) !== undefined ? { expirationTime: asString(parsed.expirationTime) } : {}),
      notificationSent: notify,
      ...(emailMessage !== undefined ? { emailMessage } : {}),
    };
    if (existingIdx >= 0) file.permissions[existingIdx] = created;
    else file.permissions.push(created);
    if (role !== "owner") file.shared = true;
    return jsonAnswer(200, {
      kind: "drive#permission",
      id: created.id,
      type: created.type,
      role: created.role,
      ...(created.emailAddress !== undefined ? { emailAddress: created.emailAddress } : {}),
      ...(created.displayName !== undefined ? { displayName: created.displayName } : {}),
      ...(created.domain !== undefined ? { domain: created.domain } : {}),
      ...(created.allowFileDiscovery !== undefined ? { allowFileDiscovery: created.allowFileDiscovery } : {}),
    });
  }
  const singleMatch = /^\/([^/]+)$/.exec(subpath);
  if (singleMatch !== null) {
    const permId = decodeURIComponent(singleMatch[1] ?? "");
    const idx = file.permissions.findIndex((p) => p.id === permId);
    const perm = idx >= 0 ? file.permissions[idx] : undefined;
    if (perm === undefined) return driveError(404, "NOT_FOUND", "Permission not found");
    if (method === "GET") {
      return jsonAnswer(200, {
        kind: "drive#permission",
        id: perm.id,
        type: perm.type,
        role: perm.role,
        ...(perm.emailAddress !== undefined ? { emailAddress: perm.emailAddress } : {}),
        ...(perm.displayName !== undefined ? { displayName: perm.displayName } : {}),
        ...(perm.domain !== undefined ? { domain: perm.domain } : {}),
        ...(perm.allowFileDiscovery !== undefined ? { allowFileDiscovery: perm.allowFileDiscovery } : {}),
      });
    }
    if (method === "PATCH") {
      const parsed = parseJsonObject(body);
      if (parsed === undefined) return driveError(400, "INVALID_ARGUMENT", "Invalid permission update payload");
      const role = asString(parsed.role);
      if (role === "owner" || role === "organizer" || role === "fileOrganizer" || role === "writer" || role === "commenter" || role === "reader") {
        perm.role = role;
      }
      if (asBoolean(parsed.allowFileDiscovery) !== undefined) perm.allowFileDiscovery = asBoolean(parsed.allowFileDiscovery);
      if (asString(parsed.expirationTime) !== undefined) perm.expirationTime = asString(parsed.expirationTime);
      return jsonAnswer(200, {
        kind: "drive#permission",
        id: perm.id,
        type: perm.type,
        role: perm.role,
        ...(perm.emailAddress !== undefined ? { emailAddress: perm.emailAddress } : {}),
        ...(perm.displayName !== undefined ? { displayName: perm.displayName } : {}),
        ...(perm.domain !== undefined ? { domain: perm.domain } : {}),
        ...(perm.allowFileDiscovery !== undefined ? { allowFileDiscovery: perm.allowFileDiscovery } : {}),
      });
    }
    if (method === "DELETE") {
      if (perm.role === "owner") return driveError(403, "PERMISSION_DENIED", "Cannot delete the owner permission", "cannotDeleteOwner");
      file.permissions.splice(idx, 1);
      file.shared = file.permissions.some((p) => p.role !== "owner");
      return { status: 204, type: "text/plain", body: Buffer.alloc(0) };
    }
  }
  return undefined;
}

function handleAccessProposalRoutes(
  state: DriveAccountState,
  file: StoredDriveFile,
  method: string,
  subpath: string,
  url: URL,
  body: string,
): DriveWireAnswer | undefined {
  if (subpath === "" && method === "GET") {
    const { items, nextPageToken } = paginateCursor(file.accessProposals, url.searchParams, 50, 100);
    return jsonAnswer(200, {
      accessProposals: items,
      ...(nextPageToken !== undefined ? { nextPageToken } : {}),
    });
  }
  const resolveMatch = /^\/([^/:]+):resolve$/.exec(subpath);
  if (resolveMatch !== null && method === "POST") {
    const proposalId = decodeURIComponent(resolveMatch[1] ?? "");
    const idx = file.accessProposals.findIndex((p) => p.proposalId === proposalId);
    const proposal = idx >= 0 ? file.accessProposals[idx] : undefined;
    if (proposal === undefined) return driveError(404, "NOT_FOUND", "Access proposal not found");
    const parsed = parseJsonObject(body);
    const action = asString(parsed?.action);
    if (action !== "ACCEPT" && action !== "DENY") {
      return driveError(400, "INVALID_ARGUMENT", "action must be ACCEPT or DENY");
    }
    file.accessProposals.splice(idx, 1);
    if (action === "ACCEPT") {
      const rolesRaw = asStringArray(parsed?.role);
      const chosenRole = rolesRaw?.[0] ?? proposal.rolesAndViews[0]?.role ?? "reader";
      const validRole: StoredPermission["role"] = chosenRole === "writer" || chosenRole === "commenter" || chosenRole === "reader" ? chosenRole : "reader";
      state.permSeq += 1;
      file.permissions.push({
        id: `perm-${state.permSeq}`,
        type: "user",
        role: validRole,
        emailAddress: proposal.requesterEmailAddress,
        displayName: proposal.requesterEmailAddress.split("@")[0],
        notificationSent: asBoolean(parsed?.sendNotification) ?? true,
      });
      file.shared = true;
    }
    return jsonAnswer(200, {});
  }
  const getMatch = /^\/([^/]+)$/.exec(subpath);
  if (getMatch !== null && method === "GET") {
    const proposalId = decodeURIComponent(getMatch[1] ?? "");
    const proposal = file.accessProposals.find((p) => p.proposalId === proposalId);
    if (proposal === undefined) return driveError(404, "NOT_FOUND", "Access proposal not found");
    return jsonAnswer(200, proposal);
  }
  return undefined;
}

function serializeReply(reply: StoredReply) {
  return {
    kind: "drive#reply",
    id: reply.id,
    createdTime: reply.createdTime,
    modifiedTime: reply.modifiedTime,
    author: reply.author,
    htmlContent: reply.content,
    content: reply.content,
    deleted: reply.deleted,
    ...(reply.action !== undefined ? { action: reply.action } : {}),
  };
}

function serializeComment(comment: StoredComment) {
  return {
    kind: "drive#comment",
    id: comment.id,
    createdTime: comment.createdTime,
    modifiedTime: comment.modifiedTime,
    author: comment.author,
    htmlContent: comment.content,
    content: comment.content,
    deleted: comment.deleted,
    resolved: comment.resolved,
    ...(comment.anchor !== undefined ? { anchor: comment.anchor } : {}),
    ...(comment.quotedFileContent !== undefined ? { quotedFileContent: comment.quotedFileContent } : {}),
    replies: comment.replies.filter((r) => !r.deleted).map(serializeReply),
  };
}

function handleCommentAndReplyRoutes(
  state: DriveAccountState,
  file: StoredDriveFile,
  method: string,
  subpath: string,
  url: URL,
  body: string,
): DriveWireAnswer | undefined {
  if (subpath === "" && method === "GET") {
    const includeDeleted = url.searchParams.get("includeDeleted") === "true";
    const visible = file.comments.filter((c) => includeDeleted || !c.deleted).map(serializeComment);
    const { items, nextPageToken } = paginateCursor(visible, url.searchParams, 20, 100);
    return jsonAnswer(200, {
      kind: "drive#commentList",
      comments: items,
      ...(nextPageToken !== undefined ? { nextPageToken } : {}),
    });
  }
  if (subpath === "" && method === "POST") {
    const parsed = parseJsonObject(body);
    const content = asString(parsed?.content);
    if (content === undefined || content.trim() === "") {
      return driveError(400, "INVALID_ARGUMENT", "Comment content is required");
    }
    state.commentSeq += 1;
    const nowIso = new Date().toISOString();
    const quoted = asRecord(parsed?.quotedFileContent);
    const quotedVal = asString(quoted?.value);
    const created: StoredComment = {
      id: `comment-${state.commentSeq}`,
      content,
      author: makeUser(state.email, state.name, true),
      createdTime: nowIso,
      modifiedTime: nowIso,
      deleted: false,
      resolved: false,
      ...(asString(parsed?.anchor) !== undefined ? { anchor: asString(parsed?.anchor) } : {}),
      ...(quoted !== undefined && quotedVal !== undefined
        ? { quotedFileContent: { mimeType: asString(quoted.mimeType) ?? "text/plain", value: quotedVal } }
        : {}),
      replies: [],
    };
    file.comments.push(created);
    return jsonAnswer(200, serializeComment(created));
  }
  const repliesCollMatch = /^\/([^/]+)\/replies$/.exec(subpath);
  if (repliesCollMatch !== null) {
    const commentId = decodeURIComponent(repliesCollMatch[1] ?? "");
    const comment = file.comments.find((c) => c.id === commentId && !c.deleted);
    if (comment === undefined) return driveError(404, "NOT_FOUND", "Comment not found");
    if (method === "GET") {
      const includeDeleted = url.searchParams.get("includeDeleted") === "true";
      const visible = comment.replies.filter((r) => includeDeleted || !r.deleted).map(serializeReply);
      const { items, nextPageToken } = paginateCursor(visible, url.searchParams, 20, 100);
      return jsonAnswer(200, { kind: "drive#replyList", replies: items, ...(nextPageToken !== undefined ? { nextPageToken } : {}) });
    }
    if (method === "POST") {
      const parsed = parseJsonObject(body);
      const content = asString(parsed?.content) ?? "";
      const actionRaw = asString(parsed?.action);
      const action = actionRaw === "resolve" || actionRaw === "reopen" ? actionRaw : undefined;
      if (content === "" && action === undefined) return driveError(400, "INVALID_ARGUMENT", "Reply content or action is required");
      state.replySeq += 1;
      const nowIso = new Date().toISOString();
      const reply: StoredReply = {
        id: `reply-${state.replySeq}`,
        content,
        author: makeUser(state.email, state.name, true),
        createdTime: nowIso,
        modifiedTime: nowIso,
        deleted: false,
        ...(action !== undefined ? { action } : {}),
      };
      comment.replies.push(reply);
      if (action === "resolve") comment.resolved = true;
      if (action === "reopen") comment.resolved = false;
      comment.modifiedTime = nowIso;
      return jsonAnswer(200, serializeReply(reply));
    }
  }
  const replyItemMatch = /^\/([^/]+)\/replies\/([^/]+)$/.exec(subpath);
  if (replyItemMatch !== null) {
    const commentId = decodeURIComponent(replyItemMatch[1] ?? "");
    const replyId = decodeURIComponent(replyItemMatch[2] ?? "");
    const comment = file.comments.find((c) => c.id === commentId && !c.deleted);
    const reply = comment?.replies.find((r) => r.id === replyId && !r.deleted);
    if (reply === undefined) return driveError(404, "NOT_FOUND", "Reply not found");
    if (method === "GET") return jsonAnswer(200, serializeReply(reply));
    if (method === "PATCH") {
      const parsed = parseJsonObject(body);
      const nextContent = asString(parsed?.content);
      if (nextContent !== undefined) reply.content = nextContent;
      reply.modifiedTime = new Date().toISOString();
      return jsonAnswer(200, serializeReply(reply));
    }
    if (method === "DELETE") {
      reply.deleted = true;
      reply.modifiedTime = new Date().toISOString();
      return { status: 204, type: "text/plain", body: Buffer.alloc(0) };
    }
  }
  const commentItemMatch = /^\/([^/]+)$/.exec(subpath);
  if (commentItemMatch !== null) {
    const commentId = decodeURIComponent(commentItemMatch[1] ?? "");
    const comment = file.comments.find((c) => c.id === commentId && !c.deleted);
    if (comment === undefined) return driveError(404, "NOT_FOUND", "Comment not found");
    if (method === "GET") return jsonAnswer(200, serializeComment(comment));
    if (method === "PATCH") {
      const parsed = parseJsonObject(body);
      const nextContent = asString(parsed?.content);
      const nextResolved = asBoolean(parsed?.resolved);
      if (nextContent !== undefined) comment.content = nextContent;
      if (nextResolved !== undefined) comment.resolved = nextResolved;
      comment.modifiedTime = new Date().toISOString();
      return jsonAnswer(200, serializeComment(comment));
    }
    if (method === "DELETE") {
      comment.deleted = true;
      comment.modifiedTime = new Date().toISOString();
      return { status: 204, type: "text/plain", body: Buffer.alloc(0) };
    }
  }
  return undefined;
}

function handleRevisionRoutes(
  file: StoredDriveFile,
  method: string,
  subpath: string,
  url: URL,
  origin: string,
): DriveWireAnswer | undefined {
  const serializeRev = (rev: StoredRevision) => ({
    kind: "drive#revision",
    id: rev.id,
    mimeType: rev.mimeType,
    modifiedTime: rev.modifiedTime,
    keepForever: rev.keepForever,
    lastModifyingUser: rev.lastModifyingUser,
    ...(rev.size !== undefined ? { size: rev.size } : {}),
    ...(rev.md5Checksum !== undefined ? { md5Checksum: rev.md5Checksum } : {}),
    ...(isWorkspaceMime(rev.mimeType) ? { exportLinks: exportLinksFor(origin, file.id, rev.mimeType) } : {}),
  });
  if (subpath === "" && method === "GET") {
    const { items, nextPageToken } = paginateCursor(file.revisions.map(serializeRev), url.searchParams, 200, 1000);
    return jsonAnswer(200, {
      kind: "drive#revisionList",
      revisions: items,
      ...(nextPageToken !== undefined ? { nextPageToken } : {}),
    });
  }
  const revMatch = /^\/([^/]+)$/.exec(subpath);
  if (revMatch !== null && method === "GET") {
    const revId = decodeURIComponent(revMatch[1] ?? "");
    const rev = file.revisions.find((r) => r.id === revId);
    if (rev === undefined) return driveError(404, "NOT_FOUND", "Revision not found");
    if (url.searchParams.get("alt") === "media") {
      if (rev.bytes === undefined) {
        return driveError(403, "PERMISSION_DENIED", "Only binary revisions support alt=media", "fileNotDownloadable");
      }
      return { status: 200, type: rev.mimeType, body: Buffer.from(rev.bytes) };
    }
    return jsonAnswer(200, serializeRev(rev));
  }
  return undefined;
}

function deepCopyWorkspaceContent(state: DriveAccountState, source: StoredDriveFile, copy: StoredDriveFile): void {
  if (source.mimeType === DRIVE_DOC_MIME) {
    const orig = state.documents.get(source.id);
    if (orig !== undefined) {
      state.documents.set(copy.id, {
        documentId: copy.id,
        title: copy.name,
        revisionNum: 1,
        revisionId: "rev-doc-1",
        blocks: structuredClone(orig.blocks),
        lists: structuredClone(orig.lists),
        inlineObjects: structuredClone(orig.inlineObjects),
        listSeq: orig.listSeq,
        inlineSeq: orig.inlineSeq,
      });
    }
  } else if (source.mimeType === DRIVE_SHEET_MIME) {
    const orig = state.spreadsheets.get(source.id);
    if (orig !== undefined) {
      const clonedSheets: StoredSheet[] = orig.sheets.map((s) => ({
        ...s,
        cells: new Map([...s.cells.entries()].map(([k, v]) => [k, structuredClone(v)])),
        merges: structuredClone(s.merges),
        ...(s.basicFilter !== undefined ? { basicFilter: structuredClone(s.basicFilter) } : {}),
        columnWidths: new Map(s.columnWidths),
        rowHeights: new Map(s.rowHeights),
      }));
      state.spreadsheets.set(copy.id, {
        spreadsheetId: copy.id,
        title: copy.name,
        locale: orig.locale,
        timeZone: orig.timeZone,
        sheets: clonedSheets,
        sheetSeq: orig.sheetSeq,
      });
    }
  } else if (source.mimeType === DRIVE_SLIDE_MIME) {
    const orig = state.presentations.get(source.id);
    if (orig !== undefined) {
      state.presentations.set(copy.id, {
        presentationId: copy.id,
        title: copy.name,
        revisionNum: 1,
        revisionId: "rev-slide-1",
        layouts: orig.layouts,
        slides: structuredClone(orig.slides),
        objSeq: orig.objSeq,
      });
    }
  }
}

function handleDriveFileSubResource(
  state: DriveAccountState,
  file: StoredDriveFile,
  resource: string,
  subpath: string,
  method: string,
  url: URL,
  origin: string,
  body: string,
): DriveWireAnswer | undefined {
  if (resource === "export" && subpath === "" && method === "GET") {
    const targetMime = url.searchParams.get("mimeType");
    if (targetMime === null || targetMime.trim() === "") {
      return driveError(400, "INVALID_ARGUMENT", "mimeType query parameter is required");
    }
    if (!isWorkspaceMime(file.mimeType)) {
      return driveError(400, "INVALID_ARGUMENT", "Export only supports Docs Editors files.", "fileNotExportable");
    }
    if (file.exportTooLarge) {
      return driveError(403, "PERMISSION_DENIED", "This file is too large to be exported.", "exportSizeLimitExceeded");
    }
    const rendered = renderWorkspaceExport(state, file, targetMime);
    if (rendered === undefined) {
      return driveError(400, "INVALID_ARGUMENT", `Unsupported export conversion to ${targetMime}`, "conversionUnsupported");
    }
    if (rendered.length > EXPORT_LIMIT_BYTES) {
      return driveError(403, "PERMISSION_DENIED", "This file is too large to be exported.", "exportSizeLimitExceeded");
    }
    return { status: 200, type: targetMime, body: rendered };
  }

  if (resource === "download" && subpath === "" && method === "POST") {
    const requestedMime = url.searchParams.get("mimeType") ?? (isWorkspaceMime(file.mimeType) ? "application/pdf" : file.mimeType);
    const revisionId = url.searchParams.get("revisionId");
    let bytes: Buffer;
    if (isWorkspaceMime(file.mimeType)) {
      const rendered = renderWorkspaceExport(state, file, requestedMime);
      if (rendered === undefined) return driveError(400, "INVALID_ARGUMENT", `Unsupported download mimeType: ${requestedMime}`);
      bytes = rendered;
    } else if (revisionId !== null && revisionId !== "") {
      const rev = file.revisions.find((r) => r.id === revisionId);
      if (rev === undefined) return driveError(404, "NOT_FOUND", "Revision not found");
      bytes = rev.bytes ?? file.content;
    } else {
      bytes = file.content;
    }
    state.opSeq += 1;
    const opName = `operations/dl-${state.opSeq}`;
    const token = randomToken("dl_", 14);
    state.downloads.set(token, { token, operationName: opName, fileId: file.id, mimeType: requestedMime, bytes: Buffer.from(bytes) });
    return jsonAnswer(200, {
      name: opName,
      done: true,
      response: {
        "@type": "type.googleapis.com/google.apps.drive.v3.DownloadFileResponse",
        downloadUri: `${origin}/drive/v3/downloads/${encodeURIComponent(token)}`,
      },
    });
  }

  if (resource === "copy" && subpath === "" && method === "POST") {
    if (file.mimeType === DRIVE_FOLDER_MIME) {
      return driveError(403, "PERMISSION_DENIED", "Folders cannot be copied", "cannotCopyFile");
    }
    const parsed = parseJsonObject(body) ?? {};
    const copyMeta: Record<string, unknown> = {
      name: asString(parsed.name) ?? `Copy of ${file.name}`,
      mimeType: file.mimeType,
      parents: asStringArray(parsed.parents) ?? file.parents,
      ...(asString(parsed.description) !== undefined ? { description: asString(parsed.description) } : file.description !== undefined ? { description: file.description } : {}),
      starred: asBoolean(parsed.starred) ?? false,
    };
    const created = createDriveFileRecord(state, copyMeta, file.content, file.mimeType);
    if ("status" in created) return created;
    deepCopyWorkspaceContent(state, file, created);
    return jsonAnswer(200, serializeDriveFile(state, created, origin));
  }

  if (resource === "permissions") return handlePermissionsRoutes(state, file, method, subpath, url, body);
  if (resource === "accessproposals") return handleAccessProposalRoutes(state, file, method, subpath, url, body);
  if (resource === "comments") return handleCommentAndReplyRoutes(state, file, method, subpath, url, body);
  if (resource === "revisions") return handleRevisionRoutes(file, method, subpath, url, origin);
  return undefined;
}

function handleDriveSingleFile(
  state: DriveAccountState,
  fileId: string,
  method: string,
  url: URL,
  headers: IncomingHttpHeaders,
  origin: string,
  body: string,
): DriveWireAnswer | undefined {
  const file = state.files.get(fileId);
  if (file === undefined) return driveError(404, "NOT_FOUND", `File not found: ${fileId}`);

  if (method === "GET") {
    if (url.searchParams.get("alt") === "media") {
      return handleBinaryRangeDownload(file, headers, url);
    }
    return jsonAnswer(200, serializeDriveFile(state, file, origin));
  }

  if (method === "PATCH") {
    const parsed = parseJsonObject(body) ?? {};
    const nextName = asString(parsed.name);
    if (nextName !== undefined) {
      file.name = nextName;
      const doc = state.documents.get(file.id);
      if (doc !== undefined) doc.title = file.name;
      const wb = state.spreadsheets.get(file.id);
      if (wb !== undefined) wb.title = file.name;
      const pres = state.presentations.get(file.id);
      if (pres !== undefined) pres.title = file.name;
    }
    const nextStarred = asBoolean(parsed.starred);
    if (nextStarred !== undefined) file.starred = nextStarred;
    const nextTrashed = asBoolean(parsed.trashed);
    if (nextTrashed !== undefined) file.trashed = nextTrashed;
    if (parsed.description !== undefined) file.description = asString(parsed.description);
    if (asString(parsed.folderColorRgb) !== undefined) file.folderColorRgb = asString(parsed.folderColorRgb);
    const removeParents = (url.searchParams.get("removeParents") ?? "").split(",").map((s) => s.trim()).filter(Boolean);
    const addParents = (url.searchParams.get("addParents") ?? "").split(",").map((s) => s.trim()).filter(Boolean);
    if (removeParents.length > 0 || addParents.length > 0) {
      for (const p of addParents) {
        if (p !== "root" && !state.files.has(p) && !state.drives.has(p)) {
          return driveError(404, "NOT_FOUND", `Parent folder not found: ${p}`);
        }
      }
      const nextParents = file.parents.filter((p) => !removeParents.includes(p));
      for (const p of addParents) {
        if (!nextParents.includes(p)) nextParents.push(p);
      }
      file.parents = nextParents;
      const nextDriveId = resolveDriveIdForParents(state, nextParents);
      if (nextDriveId !== undefined) file.driveId = nextDriveId;
      else delete file.driveId;
    }
    const nowIso = new Date().toISOString();
    file.modifiedTime = nowIso;
    file.modifiedByMeTime = nowIso;
    file.version += 1;
    file.lastModifyingUser = makeUser(state.email, state.name, true);
    return jsonAnswer(200, serializeDriveFile(state, file, origin));
  }

  if (method === "DELETE") {
    if (file.driveId !== undefined) {
      const sharedDrive = state.drives.get(file.driveId);
      if (sharedDrive !== undefined && !sharedDrive.capabilities.canDeleteChildren) {
        return driveError(403, "PERMISSION_DENIED", "User does not have permission to permanently delete files in this shared drive.", "insufficientFilePermissions");
      }
    }
    state.files.delete(fileId);
    state.documents.delete(fileId);
    state.spreadsheets.delete(fileId);
    state.presentations.delete(fileId);
    return { status: 204, type: "text/plain", body: Buffer.alloc(0) };
  }
  return undefined;
}

function handleDriveV3Routes(
  state: DriveAccountState,
  method: string,
  rest: string,
  url: URL,
  headers: IncomingHttpHeaders,
  body: string,
): DriveWireAnswer | undefined {
  const origin = requestOrigin(url, headers);
  if (method === "GET" && rest === "/about") {
    let usageInDrive = 0;
    let usageInDriveTrash = 0;
    for (const file of state.files.values()) {
      if (file.driveId !== undefined) continue;
      if (file.trashed) usageInDriveTrash += file.content.length;
      else usageInDrive += file.content.length;
    }
    return jsonAnswer(200, {
      kind: "drive#about",
      user: makeUser(state.email, state.name, true),
      storageQuota: {
        limit: String(state.quotaLimitBytes),
        usage: String(usageInDrive + usageInDriveTrash),
        usageInDrive: String(usageInDrive),
        usageInDriveTrash: String(usageInDriveTrash),
      },
      canCreateDrives: true,
      folderColorPalette: FOLDER_COLOR_PALETTE,
      exportFormats: EXPORT_FORMATS,
      maxUploadSize: "5242880000000",
    });
  }

  if (rest === "/drives") {
    if (method === "GET") {
      const q = (url.searchParams.get("q") ?? "").toLowerCase();
      const allDrives = [...state.drives.values()].filter((d) => {
        if (q.includes("hidden = false") && d.hidden) return false;
        const nameMatch = /name contains '([^']*)'/.exec(q);
        if (nameMatch !== null && !d.name.toLowerCase().includes(nameMatch[1] ?? "")) return false;
        return true;
      });
      const { items, nextPageToken } = paginateCursor(
        allDrives.map((d) => ({
          kind: "drive#drive",
          id: d.id,
          name: d.name,
          createdTime: d.createdTime,
          hidden: d.hidden,
          capabilities: d.capabilities,
        })),
        url.searchParams,
        50,
        100,
      );
      return jsonAnswer(200, { kind: "drive#driveList", drives: items, ...(nextPageToken !== undefined ? { nextPageToken } : {}) });
    }
    if (method === "POST") {
      const parsed = parseJsonObject(body);
      const name = asString(parsed?.name);
      if (name === undefined || name.trim() === "") return driveError(400, "INVALID_ARGUMENT", "Shared drive name is required");
      state.fileSeq += 1;
      const id = `qa-drive-${state.fileSeq}`;
      const created: StoredSharedDrive = {
        id,
        name,
        createdTime: new Date().toISOString(),
        hidden: false,
        capabilities: defaultSharedDriveCapabilities({ canDeleteDrive: true, canManageMembers: true }),
      };
      state.drives.set(id, created);
      return jsonAnswer(200, { kind: "drive#drive", ...created });
    }
  }

  const singleDriveMatch = /^\/drives\/([^/]+)$/.exec(rest);
  if (singleDriveMatch !== null && method === "GET") {
    const drive = state.drives.get(decodeURIComponent(singleDriveMatch[1] ?? ""));
    if (drive === undefined) return driveError(404, "NOT_FOUND", "Shared drive not found");
    return jsonAnswer(200, { kind: "drive#drive", ...drive });
  }

  const downloadTokenMatch = /^\/downloads\/([^/]+)$/.exec(rest);
  if (downloadTokenMatch !== null && method === "GET") {
    const artifact = state.downloads.get(decodeURIComponent(downloadTokenMatch[1] ?? ""));
    if (artifact === undefined) return driveError(404, "NOT_FOUND", "Download link not found or expired");
    return { status: 200, type: artifact.mimeType, body: Buffer.from(artifact.bytes) };
  }

  const opMatch = /^\/operations\/([^/]+)$/.exec(rest);
  if (opMatch !== null && method === "GET") {
    const opName = `operations/${decodeURIComponent(opMatch[1] ?? "")}`;
    const artifact = [...state.downloads.values()].find((d) => d.operationName === opName);
    if (artifact === undefined) return driveError(404, "NOT_FOUND", "Operation not found");
    return jsonAnswer(200, {
      name: artifact.operationName,
      done: true,
      response: {
        "@type": "type.googleapis.com/google.apps.drive.v3.DownloadFileResponse",
        downloadUri: `${origin}/drive/v3/downloads/${encodeURIComponent(artifact.token)}`,
      },
    });
  }

  if (rest === "/files" && method === "GET") {
    const includeAllDrives = url.searchParams.get("includeItemsFromAllDrives") === "true";
    const driveIdParam = url.searchParams.get("driveId");
    const corpora = url.searchParams.get("corpora");
    const q = (url.searchParams.get("q") ?? "").trim();
    const filtered = [...state.files.values()].filter((file) => {
      if (driveIdParam !== null && driveIdParam !== "") {
        if (file.driveId !== driveIdParam) return false;
      } else if (corpora === "user") {
        if (file.driveId !== undefined) return false;
      } else if (!includeAllDrives && file.driveId !== undefined) {
        return false;
      }
      return q === "" ? true : evaluateDriveQuery(state, file, q);
    });
    const sorted = sortDriveFiles(filtered, url.searchParams.get("orderBy"));
    const { items, nextPageToken } = paginateCursor(sorted, url.searchParams, 100, 1000);
    return jsonAnswer(200, {
      kind: "drive#fileList",
      incompleteSearch: false,
      files: items.map((f) => serializeDriveFile(state, f, origin)),
      ...(nextPageToken !== undefined ? { nextPageToken } : {}),
    });
  }

  if (rest === "/files" && method === "POST") {
    const parsed = parseJsonObject(body);
    if (parsed === undefined) return driveError(400, "INVALID_ARGUMENT", "Invalid file metadata JSON");
    const created = createDriveFileRecord(state, parsed, Buffer.alloc(0));
    if ("status" in created) return created;
    return jsonAnswer(200, serializeDriveFile(state, created, origin));
  }

  if (rest === "/files/trash" && method === "DELETE") {
    const driveIdParam = url.searchParams.get("driveId");
    if (driveIdParam !== null && driveIdParam !== "") {
      const sharedDrive = state.drives.get(driveIdParam);
      if (sharedDrive === undefined) return driveError(404, "NOT_FOUND", "Shared drive not found");
      if (!sharedDrive.capabilities.canDeleteChildren) {
        return driveError(
          403,
          "PERMISSION_DENIED",
          "User does not have permission to permanently delete files in this shared drive.",
          "insufficientFilePermissions",
        );
      }
      for (const [id, file] of [...state.files.entries()]) {
        if (file.trashed && file.driveId === driveIdParam) {
          state.files.delete(id);
          state.documents.delete(id);
          state.spreadsheets.delete(id);
          state.presentations.delete(id);
        }
      }
      return { status: 204, type: "text/plain", body: Buffer.alloc(0) };
    }
    for (const [id, file] of [...state.files.entries()]) {
      if (file.trashed && file.driveId === undefined) {
        state.files.delete(id);
        state.documents.delete(id);
        state.spreadsheets.delete(id);
        state.presentations.delete(id);
      }
    }
    return { status: 204, type: "text/plain", body: Buffer.alloc(0) };
  }

  const subResourceMatch = /^\/files\/([^/]+)\/(export|download|copy|permissions|accessproposals|comments|revisions)(.*)$/.exec(rest);
  if (subResourceMatch !== null) {
    const fileId = decodeURIComponent(subResourceMatch[1] ?? "");
    const file = state.files.get(fileId);
    if (file === undefined) return driveError(404, "NOT_FOUND", `File not found: ${fileId}`);
    return handleDriveFileSubResource(state, file, subResourceMatch[2] ?? "", subResourceMatch[3] ?? "", method, url, origin, body);
  }

  const singleFileMatch = /^\/files\/([^/]+)$/.exec(rest);
  if (singleFileMatch !== null) {
    return handleDriveSingleFile(state, decodeURIComponent(singleFileMatch[1] ?? ""), method, url, headers, origin, body);
  }

  return undefined;
}

function serializeDocumentBody(doc: StoredDocument) {
  let cursor = 1;
  const content: Record<string, unknown>[] = [
    { startIndex: 0, endIndex: 1, sectionBreak: { sectionStyle: { columnSeparatorStyle: "NONE" } } },
  ];
  for (const block of doc.blocks) {
    if (block.kind === "paragraph") {
      const startIndex = cursor;
      const elements: Record<string, unknown>[] = [];
      for (const el of block.elements) {
        if (el.kind === "text" && el.run !== undefined) {
          const elStart = cursor;
          cursor += el.run.text.length;
          elements.push({
            startIndex: elStart,
            endIndex: cursor,
            textRun: { content: el.run.text, textStyle: el.run.textStyle },
          });
        } else if (el.kind === "pageBreak") {
          const elStart = cursor;
          cursor += 1;
          elements.push({ startIndex: elStart, endIndex: cursor, pageBreak: { textStyle: {} } });
        } else if (el.kind === "inlineImage") {
          const elStart = cursor;
          cursor += 1;
          elements.push({
            startIndex: elStart,
            endIndex: cursor,
            inlineObjectElement: { inlineObjectId: el.inlineObjectId ?? "", textStyle: {} },
          });
        }
      }
      content.push({
        startIndex,
        endIndex: cursor,
        paragraph: {
          elements,
          paragraphStyle: block.paragraphStyle,
          ...(block.bullet !== undefined ? { bullet: block.bullet } : {}),
        },
      });
    } else {
      const tableStart = cursor;
      cursor += 1;
      const tableRows = block.cells.map((row) => {
        const rowStart = cursor;
        const tableCells = row.map((cellText) => {
          const cellStart = cursor;
          const text = cellText.endsWith("\n") ? cellText : `${cellText}\n`;
          const paraEnd = cellStart + text.length;
          cursor = paraEnd + 1;
          return {
            startIndex: cellStart,
            endIndex: cursor,
            content: [{
              startIndex: cellStart,
              endIndex: paraEnd,
              paragraph: {
                elements: [{ startIndex: cellStart, endIndex: paraEnd, textRun: { content: text, textStyle: {} } }],
                paragraphStyle: { namedStyleType: "NORMAL_TEXT" },
              },
            }],
          };
        });
        return { startIndex: rowStart, endIndex: cursor, tableCells };
      });
      content.push({
        startIndex: tableStart,
        endIndex: cursor,
        table: { rows: block.rows, columns: block.columns, tableRows },
      });
    }
  }
  return { content, endIndex: cursor };
}

function serializeDocument(doc: StoredDocument, includeTabsContent: boolean) {
  const { content } = serializeDocumentBody(doc);
  const body = { content };
  return {
    documentId: doc.documentId,
    title: doc.title,
    revisionId: doc.revisionId,
    body,
    documentStyle: { pageSize: { height: { magnitude: 792, unit: "PT" }, width: { magnitude: 612, unit: "PT" } } },
    namedStyles: { styles: [{ namedStyleType: "NORMAL_TEXT" }, { namedStyleType: "HEADING_1" }, { namedStyleType: "HEADING_2" }] },
    lists: doc.lists,
    inlineObjects: doc.inlineObjects,
    ...(includeTabsContent
      ? {
          tabs: [{
            tabProperties: { tabId: "t.0", title: "Tab 1", index: 0 },
            documentTab: { body, lists: doc.lists, inlineObjects: doc.inlineObjects },
          }],
        }
      : {}),
  };
}

function docInsertTextAt(doc: StoredDocument, text: string, targetIndex: number | undefined): void {
  let cursor = 1;
  let lastPara: DocParagraphBlock | undefined;
  for (const block of doc.blocks) {
    if (block.kind !== "paragraph") {
      cursor += 1 + block.cells.reduce((acc, row) => acc + row.reduce((ra, c) => ra + c.length + 2, 0), 0);
      continue;
    }
    lastPara = block;
    for (let i = 0; i < block.elements.length; i += 1) {
      const el = block.elements[i];
      if (el === undefined) continue;
      const len = el.kind === "text" ? (el.run?.text.length ?? 0) : 1;
      if (targetIndex !== undefined && targetIndex >= cursor && targetIndex <= cursor + len) {
        if (el.kind === "text" && el.run !== undefined) {
          const offset = targetIndex - cursor;
          el.run.text = `${el.run.text.slice(0, offset)}${text}${el.run.text.slice(offset)}`;
          return;
        }
        block.elements.splice(i, 0, { kind: "text", run: { text, textStyle: {} } });
        return;
      }
      cursor += len;
    }
  }
  if (lastPara === undefined) {
    doc.blocks.push({
      kind: "paragraph",
      paragraphStyle: { namedStyleType: "NORMAL_TEXT" },
      elements: [{ kind: "text", run: { text: `${text}\n`, textStyle: {} } }],
    });
    return;
  }
  const lastEl = lastPara.elements.at(-1);
  if (lastEl?.kind === "text" && lastEl.run !== undefined) {
    if (lastEl.run.text.endsWith("\n")) {
      lastEl.run.text = `${lastEl.run.text.slice(0, -1)}${text}\n`;
    } else {
      lastEl.run.text += text;
    }
  } else {
    lastPara.elements.push({ kind: "text", run: { text, textStyle: {} } });
  }
}

function docDeleteRange(doc: StoredDocument, startIndex: number, endIndex: number): void {
  if (endIndex <= startIndex) return;
  let cursor = 1;
  for (const block of doc.blocks) {
    if (block.kind !== "paragraph") {
      cursor += 1 + block.cells.reduce((acc, row) => acc + row.reduce((ra, c) => ra + c.length + 2, 0), 0);
      continue;
    }
    const nextElements: DocElement[] = [];
    for (const el of block.elements) {
      const len = el.kind === "text" ? (el.run?.text.length ?? 0) : 1;
      const elStart = cursor;
      const elEnd = cursor + len;
      cursor = elEnd;
      if (elEnd <= startIndex || elStart >= endIndex) {
        nextElements.push(el);
        continue;
      }
      if (el.kind === "text" && el.run !== undefined) {
        const keepBefore = Math.max(0, startIndex - elStart);
        const keepAfter = Math.max(0, endIndex - elStart);
        const remaining = `${el.run.text.slice(0, keepBefore)}${el.run.text.slice(keepAfter)}`;
        if (remaining.length > 0) nextElements.push({ kind: "text", run: { text: remaining, textStyle: { ...el.run.textStyle } } });
      }
    }
    if (nextElements.length === 0) {
      nextElements.push({ kind: "text", run: { text: "\n", textStyle: {} } });
    }
    block.elements = nextElements;
  }
}

function docUpdateTextStyle(doc: StoredDocument, startIndex: number, endIndex: number, stylePatch: Record<string, unknown>): void {
  let cursor = 1;
  for (const block of doc.blocks) {
    if (block.kind !== "paragraph") {
      cursor += 1 + block.cells.reduce((acc, row) => acc + row.reduce((ra, c) => ra + c.length + 2, 0), 0);
      continue;
    }
    const nextElements: DocElement[] = [];
    for (const el of block.elements) {
      const len = el.kind === "text" ? (el.run?.text.length ?? 0) : 1;
      const elStart = cursor;
      const elEnd = cursor + len;
      cursor = elEnd;
      if (el.kind !== "text" || el.run === undefined || elEnd <= startIndex || elStart >= endIndex) {
        nextElements.push(el);
        continue;
      }
      const splitStart = Math.max(0, startIndex - elStart);
      const splitEnd = Math.min(len, endIndex - elStart);
      if (splitStart > 0) {
        nextElements.push({ kind: "text", run: { text: el.run.text.slice(0, splitStart), textStyle: { ...el.run.textStyle } } });
      }
      nextElements.push({
        kind: "text",
        run: { text: el.run.text.slice(splitStart, splitEnd), textStyle: { ...el.run.textStyle, ...stylePatch } },
      });
      if (splitEnd < len) {
        nextElements.push({ kind: "text", run: { text: el.run.text.slice(splitEnd), textStyle: { ...el.run.textStyle } } });
      }
    }
    block.elements = nextElements;
  }
}

function docBlocksInRange(doc: StoredDocument, startIndex: number, endIndex: number): DocParagraphBlock[] {
  const matched: DocParagraphBlock[] = [];
  let cursor = 1;
  for (const block of doc.blocks) {
    if (block.kind !== "paragraph") {
      cursor += 1 + block.cells.reduce((acc, row) => acc + row.reduce((ra, c) => ra + c.length + 2, 0), 0);
      continue;
    }
    const len = block.elements.reduce((acc, el) => acc + (el.kind === "text" ? (el.run?.text.length ?? 0) : 1), 0);
    const blockStart = cursor;
    const blockEnd = cursor + len;
    cursor = blockEnd;
    if (blockEnd > startIndex && blockStart < endIndex) matched.push(block);
  }
  return matched;
}

function applyDocsBatchRequest(
  state: DriveAccountState,
  doc: StoredDocument,
  reqObj: Record<string, unknown>,
): Record<string, unknown> | DriveWireAnswer {
  const insertText = asRecord(reqObj.insertText);
  if (insertText !== undefined) {
    const text = asString(insertText.text) ?? "";
    const loc = asRecord(insertText.location);
    const idx = asNumber(loc?.index);
    docInsertTextAt(doc, text, idx);
    return {};
  }
  const delRange = asRecord(reqObj.deleteContentRange);
  if (delRange !== undefined) {
    const range = asRecord(delRange.range);
    const startIndex = asNumber(range?.startIndex);
    const endIndex = asNumber(range?.endIndex);
    if (startIndex === undefined || endIndex === undefined) {
      return driveError(400, "INVALID_ARGUMENT", "deleteContentRange requires startIndex and endIndex");
    }
    docDeleteRange(doc, startIndex, endIndex);
    return {};
  }
  const updText = asRecord(reqObj.updateTextStyle);
  if (updText !== undefined) {
    const range = asRecord(updText.range);
    const style = asRecord(updText.textStyle) ?? {};
    const startIndex = asNumber(range?.startIndex) ?? 1;
    const endIndex = asNumber(range?.endIndex) ?? startIndex + 1;
    docUpdateTextStyle(doc, startIndex, endIndex, style);
    return {};
  }
  const updPara = asRecord(reqObj.updateParagraphStyle);
  if (updPara !== undefined) {
    const range = asRecord(updPara.range);
    const style = asRecord(updPara.paragraphStyle) ?? {};
    const startIndex = asNumber(range?.startIndex) ?? 1;
    const endIndex = asNumber(range?.endIndex) ?? startIndex + 1;
    for (const para of docBlocksInRange(doc, startIndex, endIndex)) {
      para.paragraphStyle = { ...para.paragraphStyle, ...style };
    }
    return {};
  }
  const createBullets = asRecord(reqObj.createParagraphBullets);
  if (createBullets !== undefined) {
    const range = asRecord(createBullets.range);
    const preset = asString(createBullets.bulletPreset) ?? "BULLET_DISC_CIRCLE_SQUARE";
    const startIndex = asNumber(range?.startIndex) ?? 1;
    const endIndex = asNumber(range?.endIndex) ?? startIndex + 1;
    doc.listSeq += 1;
    const listId = `kix.list.${doc.listSeq}`;
    doc.lists[listId] = { listProperties: { nestingLevels: [{ bulletPreset: preset }] } };
    for (const para of docBlocksInRange(doc, startIndex, endIndex)) {
      para.bullet = { listId, nestingLevel: 0 };
    }
    return {};
  }
  const deleteBullets = asRecord(reqObj.deleteParagraphBullets);
  if (deleteBullets !== undefined) {
    const range = asRecord(deleteBullets.range);
    const startIndex = asNumber(range?.startIndex) ?? 1;
    const endIndex = asNumber(range?.endIndex) ?? startIndex + 1;
    for (const para of docBlocksInRange(doc, startIndex, endIndex)) {
      delete para.bullet;
    }
    return {};
  }
  const insertTable = asRecord(reqObj.insertTable);
  if (insertTable !== undefined) {
    const rows = Math.max(1, Math.floor(asNumber(insertTable.rows) ?? 1));
    const columns = Math.max(1, Math.floor(asNumber(insertTable.columns) ?? 1));
    const cells = Array.from({ length: rows }, () => Array.from({ length: columns }, () => ""));
    doc.blocks.push({ kind: "table", rows, columns, cells });
    return {};
  }
  const insertPageBreak = asRecord(reqObj.insertPageBreak);
  if (insertPageBreak !== undefined) {
    doc.blocks.push({
      kind: "paragraph",
      paragraphStyle: { namedStyleType: "NORMAL_TEXT" },
      elements: [{ kind: "pageBreak" }, { kind: "text", run: { text: "\n", textStyle: {} } }],
    });
    return {};
  }
  const replaceAll = asRecord(reqObj.replaceAllText);
  if (replaceAll !== undefined) {
    const contains = asRecord(replaceAll.containsText);
    const needle = asString(contains?.text) ?? "";
    const matchCase = asBoolean(contains?.matchCase) ?? false;
    const replacement = asString(replaceAll.replaceText) ?? "";
    let count = 0;
    if (needle !== "") {
      const escaped = needle.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
      const regex = new RegExp(escaped, matchCase ? "g" : "gi");
      for (const block of doc.blocks) {
        if (block.kind === "paragraph") {
          for (const el of block.elements) {
            if (el.kind === "text" && el.run !== undefined) {
              const matches = el.run.text.match(regex);
              if (matches !== null) {
                count += matches.length;
                el.run.text = el.run.text.replace(regex, replacement);
              }
            }
          }
        }
      }
    }
    return { replaceAllText: { occurrencesChanged: count } };
  }
  const insertImage = asRecord(reqObj.insertInlineImage);
  if (insertImage !== undefined) {
    const uri = asString(insertImage.uri);
    if (uri === undefined || uri.trim() === "") return driveError(400, "INVALID_ARGUMENT", "insertInlineImage requires uri");
    doc.inlineSeq += 1;
    const inlineObjectId = `kix.img.${doc.inlineSeq}`;
    doc.inlineObjects[inlineObjectId] = {
      objectId: inlineObjectId,
      inlineObjectProperties: {
        embeddedObject: {
          imageProperties: { contentUri: uri, sourceUri: uri },
          ...(asRecord(insertImage.objectSize) !== undefined ? { size: asRecord(insertImage.objectSize) } : {}),
        },
      },
    };
    doc.blocks.push({
      kind: "paragraph",
      paragraphStyle: { namedStyleType: "NORMAL_TEXT" },
      elements: [{ kind: "inlineImage", inlineObjectId }, { kind: "text", run: { text: "\n", textStyle: {} } }],
    });
    return { insertInlineImage: { objectId: inlineObjectId } };
  }
  const insertComment = asRecord(reqObj.insertComment);
  if (insertComment !== undefined) {
    const content = asString(insertComment.content) ?? asString(insertComment.text);
    if (content === undefined || content.trim() === "") return driveError(400, "INVALID_ARGUMENT", "insertComment requires content");
    const file = state.files.get(doc.documentId);
    state.commentSeq += 1;
    const commentId = `comment-${state.commentSeq}`;
    const nowIso = new Date().toISOString();
    if (file !== undefined) {
      file.comments.push({
        id: commentId,
        content,
        author: makeUser(state.email, state.name, true),
        createdTime: nowIso,
        modifiedTime: nowIso,
        deleted: false,
        resolved: false,
        anchor: JSON.stringify(insertComment.anchor ?? insertComment.range ?? {}),
        replies: [],
      });
    }
    return { insertComment: { commentId } };
  }
  return {};
}

function handleDocsRoutes(
  state: DriveAccountState,
  method: string,
  rest: string,
  url: URL,
  body: string,
): DriveWireAnswer | undefined {
  if (method === "POST" && rest === "/documents") {
    const parsed = parseJsonObject(body) ?? {};
    const title = asString(parsed.title) ?? "Untitled document";
    const createdFile = createDriveFileRecord(state, { name: title, mimeType: DRIVE_DOC_MIME }, Buffer.alloc(0));
    if ("status" in createdFile) return createdFile;
    const doc = state.documents.get(createdFile.id);
    if (doc === undefined) return driveError(500, "INTERNAL", "Document initialization failed");
    return jsonAnswer(200, serializeDocument(doc, false));
  }
  const batchMatch = /^\/documents\/([^/:]+):batchUpdate$/.exec(rest);
  if (batchMatch !== null && method === "POST") {
    const docId = decodeURIComponent(batchMatch[1] ?? "");
    const doc = state.documents.get(docId);
    if (doc === undefined) return driveError(404, "NOT_FOUND", `Document not found: ${docId}`);
    const parsed = parseJsonObject(body);
    if (parsed === undefined) return driveError(400, "INVALID_ARGUMENT", "Invalid batchUpdate JSON");
    const writeControl = asRecord(parsed.writeControl);
    const reqRev = asString(writeControl?.requiredRevisionId) ?? asString(writeControl?.targetRevisionId);
    if (reqRev !== undefined && reqRev !== doc.revisionId) {
      return driveError(400, "FAILED_PRECONDITION", `The document has been modified since required revision ${reqRev}.`);
    }
    const requests = Array.isArray(parsed.requests) ? parsed.requests : [];
    const snapshot = structuredClone(doc);
    const replies: Record<string, unknown>[] = [];
    for (const rawReq of requests) {
      const reqObj = asRecord(rawReq);
      if (reqObj === undefined) continue;
      const result = applyDocsBatchRequest(state, doc, reqObj);
      if (isDriveWireAnswer(result)) {
        state.documents.set(docId, snapshot);
        return result;
      }
      replies.push(result);
    }
    doc.revisionNum += 1;
    doc.revisionId = `rev-doc-${doc.revisionNum}`;
    const file = state.files.get(docId);
    if (file !== undefined) bumpFileRevision(state, file);
    return jsonAnswer(200, {
      documentId: doc.documentId,
      replies,
      writeControl: { requiredRevisionId: doc.revisionId },
    });
  }
  const getMatch = /^\/documents\/([^/]+)$/.exec(rest);
  if (getMatch !== null && method === "GET") {
    const docId = decodeURIComponent(getMatch[1] ?? "");
    const doc = state.documents.get(docId);
    if (doc === undefined) return driveError(404, "NOT_FOUND", `Document not found: ${docId}`);
    const includeTabs = url.searchParams.get("includeTabsContent") === "true";
    return jsonAnswer(200, serializeDocument(doc, includeTabs));
  }
  return undefined;
}

function serializeSheetGridData(
  sheet: StoredSheet,
  startRow: number,
  endRow: number,
  startCol: number,
  endCol: number,
) {
  let maxRow = startRow - 1;
  let maxCol = startCol - 1;
  for (const key of sheet.cells.keys()) {
    const [rStr, cStr] = key.split(":");
    const r = Number(rStr);
    const c = Number(cStr);
    if (r >= startRow && r <= endRow && c >= startCol && c <= endCol) {
      if (r > maxRow) maxRow = r;
      if (c > maxCol) maxCol = c;
    }
  }
  const rowData: { readonly values: Record<string, unknown>[] }[] = [];
  for (let r = startRow; r <= maxRow; r += 1) {
    const values: Record<string, unknown>[] = [];
    for (let c = startCol; c <= maxCol; c += 1) {
      const cell = sheet.cells.get(cellKey(r, c));
      if (cell === undefined) {
        values.push({});
      } else {
        values.push({
          ...(cell.userEnteredValue !== undefined ? { userEnteredValue: cell.userEnteredValue } : {}),
          ...(cell.effectiveValue !== undefined ? { effectiveValue: cell.effectiveValue } : {}),
          ...(cell.formattedValue !== undefined ? { formattedValue: cell.formattedValue } : {}),
          ...(cell.userEnteredFormat !== undefined ? { userEnteredFormat: cell.userEnteredFormat, effectiveFormat: cell.userEnteredFormat } : {}),
        });
      }
    }
    rowData.push({ values });
  }
  const columnMetadata: { readonly pixelSize: number }[] = [];
  const colsCount = Math.max(maxCol - startCol + 1, sheet.columnWidths.size);
  for (let i = 0; i < colsCount; i += 1) {
    columnMetadata.push({ pixelSize: sheet.columnWidths.get(startCol + i) ?? 100 });
  }
  return { startRow, startColumn: startCol, rowData, columnMetadata };
}

function serializeSpreadsheet(workbook: StoredSpreadsheet, includeGridData: boolean, ranges: readonly string[]) {
  const parsedRanges = ranges.map((r) => parseA1Range(workbook, r)).filter((x): x is NonNullable<typeof x> => x !== undefined);
  return {
    spreadsheetId: workbook.spreadsheetId,
    properties: { title: workbook.title, locale: workbook.locale, timeZone: workbook.timeZone },
    spreadsheetUrl: webViewLinkFor(workbook.spreadsheetId, DRIVE_SHEET_MIME),
    sheets: workbook.sheets
      .toSorted((a, b) => a.index - b.index)
      .map((sheet) => {
        const sheetRanges = parsedRanges.filter((pr) => pr.sheet.sheetId === sheet.sheetId);
        const includeData = includeGridData || sheetRanges.length > 0;
        const data = !includeData
          ? undefined
          : sheetRanges.length > 0
            ? sheetRanges.map((pr) => serializeSheetGridData(sheet, pr.startRow, pr.endRow, pr.startCol, pr.endCol))
            : [serializeSheetGridData(sheet, 0, sheet.rowCount - 1, 0, sheet.columnCount - 1)];
        return {
          properties: {
            sheetId: sheet.sheetId,
            title: sheet.title,
            index: sheet.index,
            sheetType: "GRID",
            hidden: sheet.hidden,
            gridProperties: {
              rowCount: sheet.rowCount,
              columnCount: sheet.columnCount,
              frozenRowCount: sheet.frozenRowCount,
              frozenColumnCount: sheet.frozenColumnCount,
            },
          },
          ...(sheet.merges.length > 0 ? { merges: sheet.merges } : {}),
          ...(sheet.basicFilter !== undefined ? { basicFilter: sheet.basicFilter } : {}),
          ...(data !== undefined ? { data } : {}),
        };
      }),
  };
}

function readValueRange(
  workbook: StoredSpreadsheet,
  rawRange: string,
  valueRenderOption: string,
  majorDimension: string,
): { readonly range: string; readonly majorDimension: string; readonly values: unknown[][] } | undefined {
  const parsed = parseA1Range(workbook, rawRange);
  if (parsed === undefined) return undefined;
  const { sheet, startRow, endRow, startCol, endCol } = parsed;
  let lastRow = startRow - 1;
  let lastCol = startCol - 1;
  for (const key of sheet.cells.keys()) {
    const [rStr, cStr] = key.split(":");
    const r = Number(rStr);
    const c = Number(cStr);
    if (r >= startRow && r <= endRow && c >= startCol && c <= endCol) {
      const cell = sheet.cells.get(key);
      if (cell?.userEnteredValue !== undefined) {
        if (r > lastRow) lastRow = r;
        if (c > lastCol) lastCol = c;
      }
    }
  }
  const renderCell = (cell: StoredCell | undefined): unknown => {
    if (cell === undefined || cell.userEnteredValue === undefined) return "";
    if (valueRenderOption === "FORMULA" && "formulaValue" in cell.userEnteredValue) return cell.userEnteredValue.formulaValue;
    if (valueRenderOption === "UNFORMATTED_VALUE") {
      const eff = cell.effectiveValue ?? cell.userEnteredValue;
      if ("numberValue" in eff) return eff.numberValue;
      if ("boolValue" in eff) return eff.boolValue;
      if ("stringValue" in eff) return eff.stringValue;
      if ("errorValue" in eff) return eff.errorValue.type;
      return eff.formulaValue;
    }
    return cell.formattedValue ?? formatEffectiveScalar(cell.effectiveValue ?? cell.userEnteredValue);
  };
  const rows: unknown[][] = [];
  for (let r = startRow; r <= lastRow; r += 1) {
    const row: unknown[] = [];
    for (let c = startCol; c <= lastCol; c += 1) {
      row.push(renderCell(sheet.cells.get(cellKey(r, c))));
    }
    rows.push(row);
  }
  const outValues = majorDimension === "COLUMNS"
    ? Array.from({ length: Math.max(0, lastCol - startCol + 1) }, (_, c) => rows.map((row) => row[c] ?? ""))
    : rows;
  return {
    range: formatA1Range(sheet.title, startRow, startCol, Math.max(startRow, lastRow), Math.max(startCol, lastCol)),
    majorDimension,
    values: outValues,
  };
}

function writeGridValues(
  workbook: StoredSpreadsheet,
  sheet: StoredSheet,
  startRow: number,
  startCol: number,
  values: readonly (readonly unknown[])[],
  valueInputOption: string,
): { readonly updatedRange: string; readonly updatedRows: number; readonly updatedColumns: number; readonly updatedCells: number } {
  let updatedCells = 0;
  let maxCols = 0;
  for (let r = 0; r < values.length; r += 1) {
    const row = values[r] ?? [];
    if (row.length > maxCols) maxCols = row.length;
    for (let c = 0; c < row.length; c += 1) {
      const targetRow = startRow + r;
      const targetCol = startCol + c;
      const key = cellKey(targetRow, targetCol);
      const scalar = parseUserEnteredScalar(row[c], valueInputOption);
      const existing = sheet.cells.get(key);
      if (scalar === undefined) {
        if (existing !== undefined) {
          delete existing.userEnteredValue;
          delete existing.effectiveValue;
          delete existing.formattedValue;
        }
      } else {
        sheet.cells.set(key, {
          ...(existing?.userEnteredFormat !== undefined ? { userEnteredFormat: existing.userEnteredFormat } : {}),
          userEnteredValue: scalar,
        });
      }
      updatedCells += 1;
    }
  }
  recalculateSpreadsheet(workbook);
  const endRow = startRow + Math.max(0, values.length - 1);
  const endCol = startCol + Math.max(0, maxCols - 1);
  return {
    updatedRange: formatA1Range(sheet.title, startRow, startCol, endRow, endCol),
    updatedRows: values.length,
    updatedColumns: maxCols,
    updatedCells,
  };
}

function parseGridRange(raw: Record<string, unknown> | undefined): GridRange | undefined {
  if (raw === undefined) return undefined;
  const sheetId = asNumber(raw.sheetId) ?? 0;
  const startRowIndex = asNumber(raw.startRowIndex) ?? 0;
  const endRowIndex = asNumber(raw.endRowIndex) ?? startRowIndex + 1;
  const startColumnIndex = asNumber(raw.startColumnIndex) ?? 0;
  const endColumnIndex = asNumber(raw.endColumnIndex) ?? startColumnIndex + 1;
  return { sheetId, startRowIndex, endRowIndex, startColumnIndex, endColumnIndex };
}

function shiftSheetDimension(sheet: StoredSheet, dimension: "ROWS" | "COLUMNS", startIndex: number, delta: number): void {
  const nextCells = new Map<string, StoredCell>();
  for (const [key, cell] of sheet.cells.entries()) {
    const [rStr, cStr] = key.split(":");
    let r = Number(rStr);
    let c = Number(cStr);
    if (dimension === "ROWS") {
      if (delta < 0 && r >= startIndex && r < startIndex - delta) continue;
      if (r >= startIndex) r += delta;
    } else {
      if (delta < 0 && c >= startIndex && c < startIndex - delta) continue;
      if (c >= startIndex) c += delta;
    }
    if (r >= 0 && c >= 0) nextCells.set(cellKey(r, c), cell);
  }
  sheet.cells = nextCells;
  if (dimension === "ROWS") sheet.rowCount = Math.max(1, sheet.rowCount + delta);
  else sheet.columnCount = Math.max(1, sheet.columnCount + delta);
}

function applySheetsSortRange(
  workbook: StoredSpreadsheet,
  sortRange: Record<string, unknown>,
): Record<string, unknown> | DriveWireAnswer {
  const range = parseGridRange(asRecord(sortRange.range));
  const sheet = range !== undefined ? workbook.sheets.find((s) => s.sheetId === range.sheetId) : undefined;
  const specs = Array.isArray(sortRange.sortSpecs) ? sortRange.sortSpecs : [];
  if (range === undefined || sheet === undefined) return driveError(400, "INVALID_ARGUMENT", "Invalid sortRange request");
  const extracted: (StoredCell | undefined)[][] = [];
  for (let r = range.startRowIndex; r < range.endRowIndex; r += 1) {
    const row: (StoredCell | undefined)[] = [];
    for (let c = range.startColumnIndex; c < range.endColumnIndex; c += 1) {
      row.push(sheet.cells.get(cellKey(r, c)));
    }
    extracted.push(row);
  }
  extracted.sort((rowA, rowB) => {
    for (const rawSpec of specs) {
      const spec = asRecord(rawSpec);
      const dimIdx = (asNumber(spec?.dimensionIndex) ?? range.startColumnIndex) - range.startColumnIndex;
      const desc = asString(spec?.sortOrder) === "DESCENDING";
      const cellA = rowA[dimIdx];
      const cellB = rowB[dimIdx];
      const effA = cellA?.effectiveValue;
      const effB = cellB?.effectiveValue;
      const cmp = effA !== undefined && effB !== undefined && "numberValue" in effA && "numberValue" in effB
        ? effA.numberValue - effB.numberValue
        : (cellA?.formattedValue ?? "").localeCompare(cellB?.formattedValue ?? "");
      if (cmp !== 0) return desc ? -cmp : cmp;
    }
    return 0;
  });
  for (let r = 0; r < extracted.length; r += 1) {
    const row = extracted[r];
    if (row === undefined) continue;
    for (let c = 0; c < row.length; c += 1) {
      const key = cellKey(range.startRowIndex + r, range.startColumnIndex + c);
      const val = row[c];
      if (val === undefined) sheet.cells.delete(key);
      else sheet.cells.set(key, val);
    }
  }
  return {};
}

function applySheetsBatchRequest(
  workbook: StoredSpreadsheet,
  reqObj: Record<string, unknown>,
): Record<string, unknown> | DriveWireAnswer {
  const updBook = asRecord(reqObj.updateSpreadsheetProperties);
  if (updBook !== undefined) {
    const props = asRecord(updBook.properties);
    const nextTitle = asString(props?.title);
    if (nextTitle !== undefined) workbook.title = nextTitle;
    return {};
  }
  const addSheet = asRecord(reqObj.addSheet);
  if (addSheet !== undefined) {
    const props = asRecord(addSheet.properties) ?? {};
    const gridProps = asRecord(props.gridProperties) ?? {};
    workbook.sheetSeq += 1;
    const sheetId = asNumber(props.sheetId) ?? workbook.sheetSeq;
    const title = asString(props.title) ?? `Sheet${workbook.sheets.length + 1}`;
    const index = asNumber(props.index) ?? workbook.sheets.length;
    const created: StoredSheet = {
      sheetId,
      title,
      index,
      hidden: asBoolean(props.hidden) ?? false,
      rowCount: asNumber(gridProps.rowCount) ?? 100,
      columnCount: asNumber(gridProps.columnCount) ?? 26,
      frozenRowCount: asNumber(gridProps.frozenRowCount) ?? 0,
      frozenColumnCount: asNumber(gridProps.frozenColumnCount) ?? 0,
      cells: new Map(),
      merges: [],
      columnWidths: new Map(),
      rowHeights: new Map(),
    };
    workbook.sheets.push(created);
    return { addSheet: { properties: { sheetId: created.sheetId, title: created.title, index: created.index, sheetType: "GRID", gridProperties: { rowCount: created.rowCount, columnCount: created.columnCount, frozenRowCount: created.frozenRowCount, frozenColumnCount: created.frozenColumnCount } } } };
  }
  const dupSheet = asRecord(reqObj.duplicateSheet);
  if (dupSheet !== undefined) {
    const srcId = asNumber(dupSheet.sourceSheetId);
    const src = workbook.sheets.find((s) => s.sheetId === srcId);
    if (src === undefined) return driveError(400, "INVALID_ARGUMENT", "Source sheet not found");
    workbook.sheetSeq += 1;
    const newId = asNumber(dupSheet.newSheetId) ?? workbook.sheetSeq;
    const newTitle = asString(dupSheet.newSheetName) ?? `Copy of ${src.title}`;
    const index = asNumber(dupSheet.insertSheetIndex) ?? workbook.sheets.length;
    const copy: StoredSheet = {
      sheetId: newId,
      title: newTitle,
      index,
      hidden: src.hidden,
      rowCount: src.rowCount,
      columnCount: src.columnCount,
      frozenRowCount: src.frozenRowCount,
      frozenColumnCount: src.frozenColumnCount,
      cells: new Map([...src.cells.entries()].map(([k, v]) => [k, structuredClone(v)])),
      merges: structuredClone(src.merges),
      columnWidths: new Map(src.columnWidths),
      rowHeights: new Map(src.rowHeights),
    };
    workbook.sheets.push(copy);
    return { duplicateSheet: { properties: { sheetId: copy.sheetId, title: copy.title, index: copy.index, sheetType: "GRID" } } };
  }
  const delSheet = asRecord(reqObj.deleteSheet);
  if (delSheet !== undefined) {
    if (workbook.sheets.length <= 1) return driveError(400, "INVALID_ARGUMENT", "Cannot delete the last remaining sheet");
    const targetId = asNumber(delSheet.sheetId);
    const idx = workbook.sheets.findIndex((s) => s.sheetId === targetId);
    if (idx < 0) return driveError(400, "INVALID_ARGUMENT", "Sheet not found");
    workbook.sheets.splice(idx, 1);
    return {};
  }
  const updSheet = asRecord(reqObj.updateSheetProperties);
  if (updSheet !== undefined) {
    const props = asRecord(updSheet.properties);
    const sheet = workbook.sheets.find((s) => s.sheetId === asNumber(props?.sheetId));
    if (sheet === undefined) return driveError(400, "INVALID_ARGUMENT", "Sheet not found");
    const nextTitle = asString(props?.title);
    if (nextTitle !== undefined) sheet.title = nextTitle;
    const nextIndex = asNumber(props?.index);
    if (nextIndex !== undefined) sheet.index = nextIndex;
    const nextHidden = asBoolean(props?.hidden);
    if (nextHidden !== undefined) sheet.hidden = nextHidden;
    const grid = asRecord(props?.gridProperties);
    if (grid !== undefined) {
      const frozenRows = asNumber(grid.frozenRowCount);
      if (frozenRows !== undefined) sheet.frozenRowCount = frozenRows;
      const frozenCols = asNumber(grid.frozenColumnCount);
      if (frozenCols !== undefined) sheet.frozenColumnCount = frozenCols;
      const rowCount = asNumber(grid.rowCount);
      if (rowCount !== undefined) sheet.rowCount = rowCount;
      const colCount = asNumber(grid.columnCount);
      if (colCount !== undefined) sheet.columnCount = colCount;
    }
    return {};
  }
  const insDim = asRecord(reqObj.insertDimension);
  if (insDim !== undefined) {
    const range = asRecord(insDim.range);
    const sheet = workbook.sheets.find((s) => s.sheetId === (asNumber(range?.sheetId) ?? 0));
    const dim = asString(range?.dimension);
    const start = asNumber(range?.startIndex) ?? 0;
    const end = asNumber(range?.endIndex) ?? start + 1;
    if (sheet === undefined || (dim !== "ROWS" && dim !== "COLUMNS")) return driveError(400, "INVALID_ARGUMENT", "Invalid insertDimension request");
    shiftSheetDimension(sheet, dim, start, Math.max(1, end - start));
    return {};
  }
  const delDim = asRecord(reqObj.deleteDimension);
  if (delDim !== undefined) {
    const range = asRecord(delDim.range);
    const sheet = workbook.sheets.find((s) => s.sheetId === (asNumber(range?.sheetId) ?? 0));
    const dim = asString(range?.dimension);
    const start = asNumber(range?.startIndex) ?? 0;
    const end = asNumber(range?.endIndex) ?? start + 1;
    if (sheet === undefined || (dim !== "ROWS" && dim !== "COLUMNS")) return driveError(400, "INVALID_ARGUMENT", "Invalid deleteDimension request");
    shiftSheetDimension(sheet, dim, start, -Math.max(1, end - start));
    return {};
  }
  const repeatCell = asRecord(reqObj.repeatCell);
  if (repeatCell !== undefined) {
    const range = parseGridRange(asRecord(repeatCell.range));
    const cellSpec = asRecord(repeatCell.cell);
    const sheet = range !== undefined ? workbook.sheets.find((s) => s.sheetId === range.sheetId) : undefined;
    if (range === undefined || sheet === undefined || cellSpec === undefined) return driveError(400, "INVALID_ARGUMENT", "Invalid repeatCell request");
    const fmt = asRecord(cellSpec.userEnteredFormat);
    for (let r = range.startRowIndex; r < range.endRowIndex; r += 1) {
      for (let c = range.startColumnIndex; c < range.endColumnIndex; c += 1) {
        const key = cellKey(r, c);
        const existing = sheet.cells.get(key) ?? {};
        if (fmt !== undefined) existing.userEnteredFormat = { ...(existing.userEnteredFormat ?? {}), ...fmt };
        sheet.cells.set(key, existing);
      }
    }
    return {};
  }
  const updBorders = asRecord(reqObj.updateBorders);
  if (updBorders !== undefined) {
    const range = parseGridRange(asRecord(updBorders.range));
    const sheet = range !== undefined ? workbook.sheets.find((s) => s.sheetId === range.sheetId) : undefined;
    if (range === undefined || sheet === undefined) return driveError(400, "INVALID_ARGUMENT", "Invalid updateBorders request");
    const borderPatch: Record<string, unknown> = {};
    for (const edge of ["top", "bottom", "left", "right"] as const) {
      if (updBorders[edge] !== undefined) borderPatch[edge] = updBorders[edge];
    }
    for (let r = range.startRowIndex; r < range.endRowIndex; r += 1) {
      for (let c = range.startColumnIndex; c < range.endColumnIndex; c += 1) {
        const key = cellKey(r, c);
        const existing = sheet.cells.get(key) ?? {};
        existing.userEnteredFormat = { ...(existing.userEnteredFormat ?? {}), borders: borderPatch };
        sheet.cells.set(key, existing);
      }
    }
    return {};
  }
  const mergeCells = asRecord(reqObj.mergeCells);
  if (mergeCells !== undefined) {
    const range = parseGridRange(asRecord(mergeCells.range));
    const sheet = range !== undefined ? workbook.sheets.find((s) => s.sheetId === range.sheetId) : undefined;
    if (range === undefined || sheet === undefined) return driveError(400, "INVALID_ARGUMENT", "Invalid mergeCells request");
    sheet.merges.push(range);
    return {};
  }
  const unmergeCells = asRecord(reqObj.unmergeCells);
  if (unmergeCells !== undefined) {
    const range = parseGridRange(asRecord(unmergeCells.range));
    const sheet = range !== undefined ? workbook.sheets.find((s) => s.sheetId === range.sheetId) : undefined;
    if (range !== undefined && sheet !== undefined) {
      sheet.merges = sheet.merges.filter(
        (m) => m.endRowIndex <= range.startRowIndex || m.startRowIndex >= range.endRowIndex || m.endColumnIndex <= range.startColumnIndex || m.startColumnIndex >= range.endColumnIndex,
      );
    }
    return {};
  }
  const sortRange = asRecord(reqObj.sortRange);
  if (sortRange !== undefined) return applySheetsSortRange(workbook, sortRange);
  const setFilter = asRecord(reqObj.setBasicFilter);
  if (setFilter !== undefined) {
    const filter = asRecord(setFilter.filter);
    const range = parseGridRange(asRecord(filter?.range));
    const sheet = range !== undefined ? workbook.sheets.find((s) => s.sheetId === range.sheetId) : undefined;
    if (sheet === undefined || filter === undefined) return driveError(400, "INVALID_ARGUMENT", "Invalid setBasicFilter request");
    sheet.basicFilter = filter;
    return {};
  }
  const clearFilter = asRecord(reqObj.clearBasicFilter);
  if (clearFilter !== undefined) {
    const sheet = workbook.sheets.find((s) => s.sheetId === (asNumber(clearFilter.sheetId) ?? 0));
    if (sheet !== undefined) delete sheet.basicFilter;
    return {};
  }
  const autoResize = asRecord(reqObj.autoResizeDimensions);
  if (autoResize !== undefined) {
    const dims = asRecord(autoResize.dimensions);
    const sheet = workbook.sheets.find((s) => s.sheetId === (asNumber(dims?.sheetId) ?? 0));
    const dim = asString(dims?.dimension);
    const start = asNumber(dims?.startIndex) ?? 0;
    const end = asNumber(dims?.endIndex) ?? start + 1;
    if (sheet === undefined || (dim !== "ROWS" && dim !== "COLUMNS")) return driveError(400, "INVALID_ARGUMENT", "Invalid autoResizeDimensions request");
    for (let idx = start; idx < end; idx += 1) {
      if (dim === "COLUMNS") {
        let maxLen = 6;
        for (const [key, cell] of sheet.cells.entries()) {
          if (Number(key.split(":")[1]) === idx) maxLen = Math.max(maxLen, (cell.formattedValue ?? "").length);
        }
        sheet.columnWidths.set(idx, Math.min(400, 24 + maxLen * 8));
      } else {
        sheet.rowHeights.set(idx, 28);
      }
    }
    return {};
  }
  return {};
}

function handleSheetsRoutes(
  state: DriveAccountState,
  method: string,
  rest: string,
  url: URL,
  body: string,
): DriveWireAnswer | undefined {
  if (method === "POST" && rest === "/spreadsheets") {
    const parsed = parseJsonObject(body) ?? {};
    const props = asRecord(parsed.properties);
    const title = asString(props?.title) ?? "Untitled spreadsheet";
    const createdFile = createDriveFileRecord(state, { name: title, mimeType: DRIVE_SHEET_MIME }, Buffer.alloc(0));
    if ("status" in createdFile) return createdFile;
    const wb = state.spreadsheets.get(createdFile.id);
    if (wb === undefined) return driveError(500, "INTERNAL", "Spreadsheet initialization failed");
    if (Array.isArray(parsed.sheets) && parsed.sheets.length > 0) {
      wb.sheets = parsed.sheets.map((rawSheet, idx) => {
        const sp = asRecord(asRecord(rawSheet)?.properties);
        const gp = asRecord(sp?.gridProperties);
        return {
          sheetId: asNumber(sp?.sheetId) ?? idx,
          title: asString(sp?.title) ?? `Sheet${idx + 1}`,
          index: idx,
          hidden: asBoolean(sp?.hidden) ?? false,
          rowCount: asNumber(gp?.rowCount) ?? 100,
          columnCount: asNumber(gp?.columnCount) ?? 26,
          frozenRowCount: asNumber(gp?.frozenRowCount) ?? 0,
          frozenColumnCount: asNumber(gp?.frozenColumnCount) ?? 0,
          cells: new Map(),
          merges: [],
          columnWidths: new Map(),
          rowHeights: new Map(),
        };
      });
    }
    return jsonAnswer(200, serializeSpreadsheet(wb, true, []));
  }

  const batchGetMatch = /^\/spreadsheets\/([^/]+)\/values:batchGet$/.exec(rest);
  if (batchGetMatch !== null && method === "GET") {
    const id = decodeURIComponent(batchGetMatch[1] ?? "");
    const wb = state.spreadsheets.get(id);
    if (wb === undefined) return driveError(404, "NOT_FOUND", `Spreadsheet not found: ${id}`);
    const valueRenderOption = url.searchParams.get("valueRenderOption") ?? "FORMATTED_VALUE";
    const majorDimension = url.searchParams.get("majorDimension") ?? "ROWS";
    const valueRanges = [];
    for (const r of url.searchParams.getAll("ranges")) {
      const vr = readValueRange(wb, r, valueRenderOption, majorDimension);
      if (vr === undefined) return driveError(400, "INVALID_ARGUMENT", `Unable to parse range: ${r}`);
      valueRanges.push(vr);
    }
    return jsonAnswer(200, { spreadsheetId: wb.spreadsheetId, valueRanges });
  }

  const appendMatch = /^\/spreadsheets\/([^/]+)\/values\/(.+):append$/.exec(rest);
  if (appendMatch !== null && method === "POST") {
    const id = decodeURIComponent(appendMatch[1] ?? "");
    const range = decodeURIComponent(appendMatch[2] ?? "");
    const wb = state.spreadsheets.get(id);
    if (wb === undefined) return driveError(404, "NOT_FOUND", `Spreadsheet not found: ${id}`);
    const parsedRange = parseA1Range(wb, range);
    if (parsedRange === undefined) return driveError(400, "INVALID_ARGUMENT", `Invalid range: ${range}`);
    const parsedBody = parseJsonObject(body);
    const values = Array.isArray(parsedBody?.values) ? (parsedBody.values as unknown[][]) : [];
    const valueInputOption = url.searchParams.get("valueInputOption") ?? "USER_ENTERED";
    let nextRow = parsedRange.startRow;
    for (const key of parsedRange.sheet.cells.keys()) {
      const [rStr, cStr] = key.split(":");
      const r = Number(rStr);
      const c = Number(cStr);
      if (r >= parsedRange.startRow && c >= parsedRange.startCol && c <= parsedRange.endCol && parsedRange.sheet.cells.get(key)?.userEnteredValue !== undefined) {
        nextRow = Math.max(nextRow, r + 1);
      }
    }
    const updates = writeGridValues(wb, parsedRange.sheet, nextRow, parsedRange.startCol, values, valueInputOption);
    const file = state.files.get(id);
    if (file !== undefined) bumpFileRevision(state, file);
    return jsonAnswer(200, {
      spreadsheetId: wb.spreadsheetId,
      tableRange: formatA1Range(parsedRange.sheet.title, parsedRange.startRow, parsedRange.startCol, Math.max(parsedRange.startRow, nextRow - 1), parsedRange.endCol),
      updates: { spreadsheetId: wb.spreadsheetId, ...updates },
    });
  }

  const clearMatch = /^\/spreadsheets\/([^/]+)\/values\/(.+):clear$/.exec(rest);
  if (clearMatch !== null && method === "POST") {
    const id = decodeURIComponent(clearMatch[1] ?? "");
    const range = decodeURIComponent(clearMatch[2] ?? "");
    const wb = state.spreadsheets.get(id);
    if (wb === undefined) return driveError(404, "NOT_FOUND", `Spreadsheet not found: ${id}`);
    const parsedRange = parseA1Range(wb, range);
    if (parsedRange === undefined) return driveError(400, "INVALID_ARGUMENT", `Invalid range: ${range}`);
    for (let r = parsedRange.startRow; r <= parsedRange.endRow; r += 1) {
      for (let c = parsedRange.startCol; c <= parsedRange.endCol; c += 1) {
        const existing = parsedRange.sheet.cells.get(cellKey(r, c));
        if (existing !== undefined) {
          delete existing.userEnteredValue;
          delete existing.effectiveValue;
          delete existing.formattedValue;
        }
      }
    }
    recalculateSpreadsheet(wb);
    const file = state.files.get(id);
    if (file !== undefined) bumpFileRevision(state, file);
    return jsonAnswer(200, {
      spreadsheetId: wb.spreadsheetId,
      clearedRange: formatA1Range(parsedRange.sheet.title, parsedRange.startRow, parsedRange.startCol, parsedRange.endRow, parsedRange.endCol),
    });
  }

  const valueItemMatch = /^\/spreadsheets\/([^/]+)\/values\/(.+)$/.exec(rest);
  if (valueItemMatch !== null) {
    const id = decodeURIComponent(valueItemMatch[1] ?? "");
    const range = decodeURIComponent(valueItemMatch[2] ?? "");
    const wb = state.spreadsheets.get(id);
    if (wb === undefined) return driveError(404, "NOT_FOUND", `Spreadsheet not found: ${id}`);
    if (method === "GET") {
      const valueRenderOption = url.searchParams.get("valueRenderOption") ?? "FORMATTED_VALUE";
      const majorDimension = url.searchParams.get("majorDimension") ?? "ROWS";
      const vr = readValueRange(wb, range, valueRenderOption, majorDimension);
      if (vr === undefined) return driveError(400, "INVALID_ARGUMENT", `Invalid range: ${range}`);
      return jsonAnswer(200, vr);
    }
    if (method === "PUT") {
      const parsedRange = parseA1Range(wb, range);
      if (parsedRange === undefined) return driveError(400, "INVALID_ARGUMENT", `Invalid range: ${range}`);
      const parsedBody = parseJsonObject(body);
      const values = Array.isArray(parsedBody?.values) ? (parsedBody.values as unknown[][]) : [];
      const valueInputOption = url.searchParams.get("valueInputOption") ?? "USER_ENTERED";
      const updates = writeGridValues(wb, parsedRange.sheet, parsedRange.startRow, parsedRange.startCol, values, valueInputOption);
      const file = state.files.get(id);
      if (file !== undefined) bumpFileRevision(state, file);
      return jsonAnswer(200, { spreadsheetId: wb.spreadsheetId, ...updates });
    }
  }

  const batchUpdateMatch = /^\/spreadsheets\/([^/:]+):batchUpdate$/.exec(rest);
  if (batchUpdateMatch !== null && method === "POST") {
    const id = decodeURIComponent(batchUpdateMatch[1] ?? "");
    const wb = state.spreadsheets.get(id);
    if (wb === undefined) return driveError(404, "NOT_FOUND", `Spreadsheet not found: ${id}`);
    const parsed = parseJsonObject(body);
    if (parsed === undefined) return driveError(400, "INVALID_ARGUMENT", "Invalid batchUpdate JSON");
    const requests = Array.isArray(parsed.requests) ? parsed.requests : [];
    const replies: Record<string, unknown>[] = [];
    for (const rawReq of requests) {
      const reqObj = asRecord(rawReq);
      if (reqObj === undefined) continue;
      const result = applySheetsBatchRequest(wb, reqObj);
      if (isDriveWireAnswer(result)) return result;
      replies.push(result);
    }
    recalculateSpreadsheet(wb);
    const file = state.files.get(id);
    if (file !== undefined) {
      file.name = wb.title;
      bumpFileRevision(state, file);
    }
    return jsonAnswer(200, { spreadsheetId: wb.spreadsheetId, replies });
  }

  const getMatch = /^\/spreadsheets\/([^/]+)$/.exec(rest);
  if (getMatch !== null && method === "GET") {
    const id = decodeURIComponent(getMatch[1] ?? "");
    const wb = state.spreadsheets.get(id);
    if (wb === undefined) return driveError(404, "NOT_FOUND", `Spreadsheet not found: ${id}`);
    const includeGridData = url.searchParams.get("includeGridData") === "true";
    const ranges = url.searchParams.getAll("ranges");
    return jsonAnswer(200, serializeSpreadsheet(wb, includeGridData, ranges));
  }

  return undefined;
}

function serializeSlideTextElements(spans: readonly SlideTextSpan[]) {
  let cursor = 0;
  const elements: Record<string, unknown>[] = [];
  for (const span of spans) {
    const startIndex = cursor;
    cursor += span.content.length;
    elements.push({ startIndex, endIndex: cursor, textRun: { content: span.content, style: span.style } });
  }
  return elements;
}

function serializePresentation(pres: StoredPresentation) {
  return {
    presentationId: pres.presentationId,
    title: pres.title,
    revisionId: pres.revisionId,
    pageSize: { width: { magnitude: 9_144_000, unit: "EMU" }, height: { magnitude: 5_143_500, unit: "EMU" } },
    masters: [{ objectId: "master-1", pageType: "MASTER" }],
    layouts: pres.layouts.map((l) => ({
      objectId: l.objectId,
      pageType: "LAYOUT",
      layoutProperties: { name: l.name, displayName: l.displayName },
    })),
    slides: pres.slides.map((slide) => ({
      objectId: slide.objectId,
      pageType: "SLIDE",
      slideProperties: {
        layoutObjectId: slide.layoutObjectId,
        isSkipped: slide.isSkipped,
        notesPage: {
          objectId: `${slide.objectId}-notes-page`,
          pageType: "NOTES",
          notesProperties: { speakerNotesObjectId: slide.speakerNotesObjectId },
          pageElements: [{
            objectId: slide.speakerNotesObjectId,
            shape: {
              shapeType: "TEXT_BOX",
              text: { textElements: serializeSlideTextElements(slide.speakerNotes) },
            },
          }],
        },
      },
      pageProperties: {
        ...(slide.backgroundFill !== undefined ? { pageBackgroundFill: slide.backgroundFill } : {}),
      },
      pageElements: slide.elements.map((el) => {
        if (el.kind === "image") {
          return {
            objectId: el.objectId,
            ...(el.size !== undefined ? { size: el.size } : {}),
            ...(el.transform !== undefined ? { transform: el.transform } : {}),
            image: { contentUrl: el.imageUrl, sourceUrl: el.imageUrl },
          };
        }
        return {
          objectId: el.objectId,
          ...(el.size !== undefined ? { size: el.size } : {}),
          ...(el.transform !== undefined ? { transform: el.transform } : {}),
          shape: {
            shapeType: el.shapeType ?? "TEXT_BOX",
            ...(el.placeholderType !== undefined ? { placeholder: { type: el.placeholderType } } : {}),
            text: { textElements: serializeSlideTextElements(el.textSpans ?? []) },
          },
        };
      }),
    })),
  };
}

function findSlideTextTarget(pres: StoredPresentation, objectId: string): SlideTextSpan[] | undefined {
  for (const slide of pres.slides) {
    if (slide.speakerNotesObjectId === objectId) return slide.speakerNotes;
    const el = slide.elements.find((e) => e.objectId === objectId && e.kind === "shape");
    if (el !== undefined) {
      if (el.textSpans === undefined) el.textSpans = [{ content: "", style: {} }];
      return el.textSpans;
    }
  }
  return undefined;
}

function applySlidesBatchRequest(
  state: DriveAccountState,
  pres: StoredPresentation,
  reqObj: Record<string, unknown>,
): Record<string, unknown> | DriveWireAnswer {
  const createSlide = asRecord(reqObj.createSlide);
  if (createSlide !== undefined) {
    pres.objSeq += 1;
    const objectId = asString(createSlide.objectId) ?? `slide-${pres.objSeq}`;
    const layoutRef = asRecord(createSlide.slideLayoutReference);
    const layoutId = asString(layoutRef?.layoutId)
      ?? pres.layouts.find((l) => l.name === asString(layoutRef?.predefinedLayout))?.objectId
      ?? "layout-title-body";
    const slide = makeSlideFromSeed(objectId, layoutId);
    const idx = asNumber(createSlide.insertionIndex);
    if (idx !== undefined && idx >= 0 && idx <= pres.slides.length) pres.slides.splice(idx, 0, slide);
    else pres.slides.push(slide);
    return { createSlide: { objectId } };
  }
  const dupObj = asRecord(reqObj.duplicateObject);
  if (dupObj !== undefined) {
    const targetId = asString(dupObj.objectId);
    const slideIdx = pres.slides.findIndex((s) => s.objectId === targetId);
    const origSlide = slideIdx >= 0 ? pres.slides[slideIdx] : undefined;
    if (origSlide !== undefined) {
      pres.objSeq += 1;
      const newId = `slide-${pres.objSeq}`;
      const cloned: StoredSlide = {
        ...structuredClone(origSlide),
        objectId: newId,
        speakerNotesObjectId: `${newId}-notes`,
        elements: origSlide.elements.map((el, i) => ({ ...structuredClone(el), objectId: `${newId}-el-${i + 1}` })),
      };
      pres.slides.splice(slideIdx + 1, 0, cloned);
      return { duplicateObject: { objectId: newId } };
    }
    for (const slide of pres.slides) {
      const el = slide.elements.find((e) => e.objectId === targetId);
      if (el !== undefined) {
        pres.objSeq += 1;
        const newId = `el-${pres.objSeq}`;
        slide.elements.push({ ...structuredClone(el), objectId: newId });
        return { duplicateObject: { objectId: newId } };
      }
    }
    return driveError(400, "INVALID_ARGUMENT", `Object not found for duplication: ${targetId ?? ""}`);
  }
  const delObj = asRecord(reqObj.deleteObject);
  if (delObj !== undefined) {
    const targetId = asString(delObj.objectId);
    const slideIdx = pres.slides.findIndex((s) => s.objectId === targetId);
    if (slideIdx >= 0) {
      pres.slides.splice(slideIdx, 1);
      return {};
    }
    for (const slide of pres.slides) {
      const elIdx = slide.elements.findIndex((e) => e.objectId === targetId);
      if (elIdx >= 0) {
        slide.elements.splice(elIdx, 1);
        return {};
      }
    }
    return driveError(400, "INVALID_ARGUMENT", `Object not found for deletion: ${targetId ?? ""}`);
  }
  const reorder = asRecord(reqObj.updateSlidesPosition);
  if (reorder !== undefined) {
    const ids = asStringArray(reorder.slideObjectIds) ?? [];
    const insertionIndex = Math.max(0, Math.floor(asNumber(reorder.insertionIndex) ?? 0));
    const moving = pres.slides.filter((s) => ids.includes(s.objectId));
    const remaining = pres.slides.filter((s) => !ids.includes(s.objectId));
    const bounded = Math.min(insertionIndex, remaining.length);
    remaining.splice(bounded, 0, ...moving);
    pres.slides = remaining;
    return {};
  }
  const createShape = asRecord(reqObj.createShape);
  if (createShape !== undefined) {
    const elProps = asRecord(createShape.elementProperties);
    const pageId = asString(elProps?.pageObjectId);
    const slide = pres.slides.find((s) => s.objectId === pageId);
    if (slide === undefined) return driveError(400, "INVALID_ARGUMENT", `Slide not found: ${pageId ?? ""}`);
    pres.objSeq += 1;
    const objectId = asString(createShape.objectId) ?? `shape-${pres.objSeq}`;
    slide.elements.push({
      objectId,
      kind: "shape",
      shapeType: asString(createShape.shapeType) ?? "TEXT_BOX",
      textSpans: [{ content: "", style: {} }],
      ...(asRecord(elProps?.size) !== undefined ? { size: asRecord(elProps?.size) } : {}),
      ...(asRecord(elProps?.transform) !== undefined ? { transform: asRecord(elProps?.transform) } : {}),
    });
    return { createShape: { objectId } };
  }
  const insertText = asRecord(reqObj.insertText);
  if (insertText !== undefined) {
    const objectId = asString(insertText.objectId) ?? "";
    const text = asString(insertText.text) ?? "";
    const spans = findSlideTextTarget(pres, objectId);
    if (spans === undefined) return driveError(400, "INVALID_ARGUMENT", `Text target not found: ${objectId}`);
    const full = spans.map((s) => s.content).join("");
    const idx = asNumber(insertText.insertionIndex);
    const pos = idx === undefined ? full.length : Math.max(0, Math.min(full.length, Math.floor(idx)));
    const next = `${full.slice(0, pos)}${text}${full.slice(pos)}`;
    spans.splice(0, spans.length, { content: next, style: { ...(spans[0]?.style ?? {}) } });
    return {};
  }
  const deleteText = asRecord(reqObj.deleteText);
  if (deleteText !== undefined) {
    const objectId = asString(deleteText.objectId) ?? "";
    const spans = findSlideTextTarget(pres, objectId);
    if (spans === undefined) return driveError(400, "INVALID_ARGUMENT", `Text target not found: ${objectId}`);
    const range = asRecord(deleteText.textRange);
    const rangeType = asString(range?.type) ?? "ALL";
    const full = spans.map((s) => s.content).join("");
    let next = "";
    if (rangeType === "FIXED_RANGE") {
      const s = Math.max(0, Math.floor(asNumber(range?.startIndex) ?? 0));
      const e = Math.min(full.length, Math.floor(asNumber(range?.endIndex) ?? full.length));
      next = `${full.slice(0, s)}${full.slice(e)}`;
    } else if (rangeType === "FROM_START_INDEX") {
      const s = Math.max(0, Math.floor(asNumber(range?.startIndex) ?? 0));
      next = full.slice(0, s);
    }
    spans.splice(0, spans.length, { content: next, style: { ...(spans[0]?.style ?? {}) } });
    return {};
  }
  const updTextStyle = asRecord(reqObj.updateTextStyle);
  if (updTextStyle !== undefined) {
    const objectId = asString(updTextStyle.objectId) ?? "";
    const spans = findSlideTextTarget(pres, objectId);
    if (spans === undefined) return driveError(400, "INVALID_ARGUMENT", `Text target not found: ${objectId}`);
    const stylePatch = asRecord(updTextStyle.style) ?? {};
    for (const span of spans) {
      span.style = { ...span.style, ...stylePatch };
    }
    return {};
  }
  const updPageProps = asRecord(reqObj.updatePageProperties);
  if (updPageProps !== undefined) {
    const pageId = asString(updPageProps.objectId);
    const slide = pres.slides.find((s) => s.objectId === pageId);
    if (slide === undefined) return driveError(400, "INVALID_ARGUMENT", `Slide not found: ${pageId ?? ""}`);
    const pageProps = asRecord(updPageProps.pageProperties);
    const bgFill = asRecord(pageProps?.pageBackgroundFill);
    if (bgFill !== undefined) slide.backgroundFill = bgFill;
    return {};
  }
  const updSlideProps = asRecord(reqObj.updateSlideProperties);
  if (updSlideProps !== undefined) {
    const pageId = asString(updSlideProps.objectId);
    const slide = pres.slides.find((s) => s.objectId === pageId);
    if (slide === undefined) return driveError(400, "INVALID_ARGUMENT", `Slide not found: ${pageId ?? ""}`);
    const sp = asRecord(updSlideProps.slideProperties);
    const nextSkipped = asBoolean(sp?.isSkipped);
    if (nextSkipped !== undefined) slide.isSkipped = nextSkipped;
    return {};
  }
  const replaceAll = asRecord(reqObj.replaceAllText);
  if (replaceAll !== undefined) {
    const contains = asRecord(replaceAll.containsText);
    const needle = asString(contains?.text) ?? "";
    const matchCase = asBoolean(contains?.matchCase) ?? false;
    const replacement = asString(replaceAll.replaceText) ?? "";
    const pageIds = asStringArray(replaceAll.pageObjectIds);
    let count = 0;
    if (needle !== "") {
      const escaped = needle.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
      const regex = new RegExp(escaped, matchCase ? "g" : "gi");
      for (const slide of pres.slides) {
        if (pageIds !== undefined && !pageIds.includes(slide.objectId)) continue;
        for (const el of slide.elements) {
          for (const span of el.textSpans ?? []) {
            const matches = span.content.match(regex);
            if (matches !== null) {
              count += matches.length;
              span.content = span.content.replace(regex, replacement);
            }
          }
        }
        for (const span of slide.speakerNotes) {
          const matches = span.content.match(regex);
          if (matches !== null) {
            count += matches.length;
            span.content = span.content.replace(regex, replacement);
          }
        }
      }
    }
    return { replaceAllText: { occurrencesChanged: count } };
  }
  const createImage = asRecord(reqObj.createImage);
  if (createImage !== undefined) {
    const elProps = asRecord(createImage.elementProperties);
    const pageId = asString(elProps?.pageObjectId);
    const imageUrl = asString(createImage.url);
    const slide = pres.slides.find((s) => s.objectId === pageId);
    if (slide === undefined || imageUrl === undefined) return driveError(400, "INVALID_ARGUMENT", "createImage requires valid pageObjectId and url");
    pres.objSeq += 1;
    const objectId = asString(createImage.objectId) ?? `img-${pres.objSeq}`;
    slide.elements.push({
      objectId,
      kind: "image",
      imageUrl,
      ...(asRecord(elProps?.size) !== undefined ? { size: asRecord(elProps?.size) } : {}),
      ...(asRecord(elProps?.transform) !== undefined ? { transform: asRecord(elProps?.transform) } : {}),
    });
    return { createImage: { objectId } };
  }
  const insertComment = asRecord(reqObj.insertComment);
  if (insertComment !== undefined) {
    const content = asString(insertComment.content) ?? asString(insertComment.text);
    if (content === undefined || content.trim() === "") return driveError(400, "INVALID_ARGUMENT", "insertComment requires content");
    const file = state.files.get(pres.presentationId);
    state.commentSeq += 1;
    const commentId = `comment-${state.commentSeq}`;
    const nowIso = new Date().toISOString();
    if (file !== undefined) {
      file.comments.push({
        id: commentId,
        content,
        author: makeUser(state.email, state.name, true),
        createdTime: nowIso,
        modifiedTime: nowIso,
        deleted: false,
        resolved: false,
        anchor: asString(insertComment.objectId),
        replies: [],
      });
    }
    return { insertComment: { commentId } };
  }
  return {};
}

function slideThumbnailColor(slide: StoredSlide, index: number): readonly [number, number, number, number] {
  const solid = asRecord(asRecord(slide.backgroundFill)?.solidFill);
  const rgb = asRecord(asRecord(solid?.color)?.rgbColor);
  if (rgb !== undefined) {
    return [
      Math.round((asNumber(rgb.red) ?? 0.2) * 255),
      Math.round((asNumber(rgb.green) ?? 0.4) * 255),
      Math.round((asNumber(rgb.blue) ?? 0.8) * 255),
      255,
    ];
  }
  const palette: readonly (readonly [number, number, number, number])[] = [
    [66, 133, 244, 255],
    [52, 168, 83, 255],
    [251, 188, 5, 255],
    [234, 67, 53, 255],
  ];
  return palette[index % palette.length] ?? [66, 133, 244, 255];
}

function handleSlidesRoutes(
  state: DriveAccountState,
  method: string,
  rest: string,
  url: URL,
  headers: IncomingHttpHeaders,
  body: string,
): DriveWireAnswer | undefined {
  const origin = requestOrigin(url, headers);
  if (method === "POST" && rest === "/presentations") {
    const parsed = parseJsonObject(body) ?? {};
    const title = asString(parsed.title) ?? "Untitled presentation";
    const createdFile = createDriveFileRecord(state, { name: title, mimeType: DRIVE_SLIDE_MIME }, Buffer.alloc(0));
    if ("status" in createdFile) return createdFile;
    const pres = state.presentations.get(createdFile.id);
    if (pres === undefined) return driveError(500, "INTERNAL", "Presentation initialization failed");
    return jsonAnswer(200, serializePresentation(pres));
  }

  const thumbBytesMatch = /^\/presentations\/([^/]+)\/pages\/([^/]+)\/thumbnail-bytes$/.exec(rest);
  if (thumbBytesMatch !== null && method === "GET") {
    const presId = decodeURIComponent(thumbBytesMatch[1] ?? "");
    const pageId = decodeURIComponent(thumbBytesMatch[2] ?? "");
    const pres = state.presentations.get(presId);
    if (pres === undefined) return driveError(404, "NOT_FOUND", `Presentation not found: ${presId}`);
    const slideIdx = pres.slides.findIndex((s) => s.objectId === pageId);
    const targetSlide = slideIdx >= 0 ? pres.slides[slideIdx] : undefined;
    if (targetSlide === undefined) return driveError(404, "NOT_FOUND", `Page not found: ${pageId}`);
    const sizeParam = url.searchParams.get("size") ?? "MEDIUM";
    const dims = sizeParam === "LARGE" ? { width: 160, height: 90 } : sizeParam === "SMALL" ? { width: 32, height: 18 } : { width: 80, height: 45 };
    const png = createPngFixture({ width: dims.width, height: dims.height, rgba: slideThumbnailColor(targetSlide, slideIdx) });
    return { status: 200, type: "image/png", body: png };
  }

  const thumbMatch = /^\/presentations\/([^/]+)\/pages\/([^/]+)\/thumbnail$/.exec(rest);
  if (thumbMatch !== null && method === "GET") {
    const presId = decodeURIComponent(thumbMatch[1] ?? "");
    const pageId = decodeURIComponent(thumbMatch[2] ?? "");
    const pres = state.presentations.get(presId);
    if (pres === undefined) return driveError(404, "NOT_FOUND", `Presentation not found: ${presId}`);
    const slide = pres.slides.find((s) => s.objectId === pageId);
    if (slide === undefined) return driveError(404, "NOT_FOUND", `Page not found: ${pageId}`);
    const sizeParam = url.searchParams.get("thumbnailProperties.thumbnailSize") ?? "MEDIUM";
    const dims = sizeParam === "LARGE" ? { width: 1600, height: 900 } : sizeParam === "SMALL" ? { width: 200, height: 112 } : { width: 800, height: 450 };
    return jsonAnswer(200, {
      width: dims.width,
      height: dims.height,
      contentUrl: `${origin}/v1/presentations/${encodeURIComponent(presId)}/pages/${encodeURIComponent(pageId)}/thumbnail-bytes?size=${encodeURIComponent(sizeParam)}&rev=${encodeURIComponent(pres.revisionId)}`,
    });
  }

  const batchMatch = /^\/presentations\/([^/:]+):batchUpdate$/.exec(rest);
  if (batchMatch !== null && method === "POST") {
    const presId = decodeURIComponent(batchMatch[1] ?? "");
    const pres = state.presentations.get(presId);
    if (pres === undefined) return driveError(404, "NOT_FOUND", `Presentation not found: ${presId}`);
    const parsed = parseJsonObject(body);
    if (parsed === undefined) return driveError(400, "INVALID_ARGUMENT", "Invalid batchUpdate JSON");
    const writeControl = asRecord(parsed.writeControl);
    const reqRev = asString(writeControl?.requiredRevisionId);
    if (reqRev !== undefined && reqRev !== pres.revisionId) {
      return driveError(400, "FAILED_PRECONDITION", `The presentation has been modified since required revision ${reqRev}.`);
    }
    const requests = Array.isArray(parsed.requests) ? parsed.requests : [];
    const snapshot = structuredClone(pres);
    const replies: Record<string, unknown>[] = [];
    for (const rawReq of requests) {
      const reqObj = asRecord(rawReq);
      if (reqObj === undefined) continue;
      const result = applySlidesBatchRequest(state, pres, reqObj);
      if (isDriveWireAnswer(result)) {
        state.presentations.set(presId, snapshot);
        return result;
      }
      replies.push(result);
    }
    pres.revisionNum += 1;
    pres.revisionId = `rev-slide-${pres.revisionNum}`;
    const file = state.files.get(presId);
    if (file !== undefined) bumpFileRevision(state, file);
    return jsonAnswer(200, {
      presentationId: pres.presentationId,
      replies,
      writeControl: { requiredRevisionId: pres.revisionId },
    });
  }

  const getMatch = /^\/presentations\/([^/]+)$/.exec(rest);
  if (getMatch !== null && method === "GET") {
    const presId = decodeURIComponent(getMatch[1] ?? "");
    const pres = state.presentations.get(presId);
    if (pres === undefined) return driveError(404, "NOT_FOUND", `Presentation not found: ${presId}`);
    return jsonAnswer(200, serializePresentation(pres));
  }

  return undefined;
}

/** Check whether a request path belongs to the Drive, Docs, Sheets, or Slides emulator surface. */
export function isGoogleWorkspaceDrivePath(pathname: string): boolean {
  return pathname.startsWith("/drive/v3/")
    || pathname.startsWith("/upload/drive/v3/")
    || pathname.startsWith("/v1/documents")
    || pathname.startsWith("/v4/spreadsheets")
    || pathname.startsWith("/v1/presentations");
}

/** Check whether a Workspace Drive/Docs/Sheets/Slides path allows bearer-less capability-URL fetches (thumbnail bytes, download URI, or resumable session PUT). */
export function isCapabilityUrlDriveRequest(method: string, url: URL): boolean {
  if (method === "GET" && /^\/v1\/presentations\/[^/]+\/pages\/[^/]+\/thumbnail-bytes$/.test(url.pathname)) return true;
  if (method === "GET" && /^\/drive\/v3\/downloads\/[^/]+$/.test(url.pathname)) return true;
  if (method === "PUT" && url.pathname.startsWith("/upload/drive/v3/files") && url.searchParams.has("upload_id")) return true;
  return false;
}

/** Check whether a specific account's Drive state owns a bearer-less capability-URL target. */
export function ownsCapabilityDriveRequest(state: DriveAccountState, method: string, url: URL): boolean {
  if (method === "GET") {
    const thumbMatch = /^\/v1\/presentations\/([^/]+)\/pages\/[^/]+\/thumbnail-bytes$/.exec(url.pathname);
    if (thumbMatch !== null) return state.presentations.has(decodeURIComponent(thumbMatch[1] ?? ""));
    const dlMatch = /^\/drive\/v3\/downloads\/([^/]+)$/.exec(url.pathname);
    if (dlMatch !== null) return state.downloads.has(decodeURIComponent(dlMatch[1] ?? ""));
  }
  if (method === "PUT" && url.pathname.startsWith("/upload/drive/v3/files")) {
    const uploadId = url.searchParams.get("upload_id");
    return uploadId !== null && state.uploadSessions.has(uploadId);
  }
  return false;
}

/** Determine whether a Drive, Docs, Sheets, or Slides request requires write (`drive`) scope rather than read (`drive.readonly`). */
export function isDriveWriteRequest(method: string, pathname: string): boolean {
  if (method === "GET" || method === "HEAD") return false;
  if (method === "POST" && /^\/drive\/v3\/files\/[^/]+\/download$/.test(pathname)) return false;
  return true;
}

/** Dispatch one authenticated Drive v3, Docs v1, Sheets v4, or Slides v1 request against an account's Drive state. */
export function handleGoogleDriveWorkspaceRequest(
  state: DriveAccountState,
  scopes: readonly string[],
  method: string,
  url: URL,
  headers: IncomingHttpHeaders,
  body: string,
  rawBytes: Buffer,
  bypassScopeCheck = false,
): DriveWireAnswer | undefined {
  if (!bypassScopeCheck) {
    const needsWrite = isDriveWriteRequest(method, url.pathname);
    if (needsWrite && !hasDriveWriteScope(scopes)) return insufficientScopeError();
    if (!needsWrite && !hasDriveReadScope(scopes)) return insufficientScopeError();
  }

  if (url.pathname.startsWith("/upload/drive/v3/")) {
    return handleUploadRoutes(state, method, url.pathname.slice("/upload/drive/v3".length), url, headers, body, rawBytes);
  }
  if (url.pathname.startsWith("/drive/v3/")) {
    return handleDriveV3Routes(state, method, url.pathname.slice("/drive/v3".length), url, headers, body);
  }
  if (url.pathname.startsWith("/v1/documents")) {
    return handleDocsRoutes(state, method, url.pathname.slice("/v1".length), url, body);
  }
  if (url.pathname.startsWith("/v4/spreadsheets")) {
    return handleSheetsRoutes(state, method, url.pathname.slice("/v4".length), url, body);
  }
  if (url.pathname.startsWith("/v1/presentations")) {
    return handleSlidesRoutes(state, method, url.pathname.slice("/v1".length), url, headers, body);
  }
  return undefined;
}
