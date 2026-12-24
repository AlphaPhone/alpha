// spec/app/drive/access.md, "Story: Distinguish folders, Workspace files, Office files and binary files"; spec/app/drive/index.md, "Story: Browse my Google Drive"; spec/app/drive/viewer.md, "Story: Open, view and edit Drive files safely"; spec/app/drive/sharing.md, "Story: Share files, resolve access proposals and manage permissions safely"; spec/app/drive/agent.md, "Story: Execute approved Drive actions with phone-verified cards, live revocation, untrusted-data framing and strict bounds"
import { sha256Hex } from "@elizaos/core";
import {
  DRIVE_MIME_TYPES,
  type DriveAccessProposal as ClientAccessProposal,
  type DriveComment as ClientComment,
  type DriveDocDocument,
  type DriveFile,
  type DrivePermission,
  type DrivePermissionRole,
  type DriveSharedDrive,
  type DriveSheetSpreadsheet,
  type DriveSheetValueRange,
  type DriveSlidePresentation,
  type DriveSortOrder,
  type RgbColor,
  classifyDriveError,
} from "@elizaos/plugin-drive-client";
import type {
  DriveAccessProposal,
  DriveActivityItem,
  DriveCollaborator,
  DriveDocComment,
  DriveDocFormat,
  DriveDocTab,
  DriveDrawerSection,
  DriveExportOption,
  DriveFileDetails,
  DriveFileKind,
  DriveItemSummary,
  DriveRole,
  DriveSearchFilters,
  DriveSheetCellFormat,
  DriveSheetComment,
  DriveSheetData,
  DriveSlideComment,
  DriveSlideData,
  DriveSlideLayoutOption,
  DriveSlideTheme,
  DriveSortKey,
  DriveTab,
} from "@repo/ui";
import type { DrawerView, ModifiedFilter, RootTab, SortDir, SortKey, TypeFilter } from "../../gen/app__drive.ts";
import { type ExportFormat, type FileKind, maxAgentExtractBytes } from "../../gen/app__drive__access.ts";
import type { GeneralAccess, ShareRole } from "../../gen/app__drive__sharing.ts";

const officeMimes = new Set<string>([
  DRIVE_MIME_TYPES.docx,
  DRIVE_MIME_TYPES.xlsx,
  DRIVE_MIME_TYPES.pptx,
  "application/msword",
  "application/vnd.ms-excel",
  "application/vnd.ms-powerpoint",
]);

const textMimes = new Set<string>([
  DRIVE_MIME_TYPES.plainText,
  DRIVE_MIME_TYPES.markdown,
  DRIVE_MIME_TYPES.csv,
  DRIVE_MIME_TYPES.tsv,
  "application/json",
  "application/xml",
  "text/xml",
  "text/javascript",
  "application/javascript",
  "text/css",
]);

/** Whether `error` says a change was not made. The cloud also answers that the service failed when Google did not answer it in time. @throws {never} */
export function changeRefused(error: unknown): boolean {
  const kind = classifyDriveError(error);
  return kind !== "offline" && kind !== "service-unavailable";
}

/** Classify a Google Drive MIME type into Alpha's spec `FileKind`. @throws {never} */
export function fileKindOfMime(mimeType: string): FileKind {
  if (mimeType === DRIVE_MIME_TYPES.folder) return "DriveFolder";
  if (mimeType === DRIVE_MIME_TYPES.doc) return "GoogleDoc";
  if (mimeType === DRIVE_MIME_TYPES.sheet) return "GoogleSheet";
  if (mimeType === DRIVE_MIME_TYPES.slide) return "GoogleSlide";
  if (mimeType === DRIVE_MIME_TYPES.drawing) return "GoogleDrawing";
  if (officeMimes.has(mimeType)) return "OfficeFile";
  if (mimeType === DRIVE_MIME_TYPES.pdf) return "PdfFile";
  if (mimeType === DRIVE_MIME_TYPES.html || mimeType === "application/xhtml+xml") return "HtmlFile";
  if (mimeType.startsWith("video/")) return "VideoFile";
  if (mimeType.startsWith("audio/")) return "AudioFile";
  if (mimeType.startsWith("image/")) return "ImageFile";
  if (mimeType.startsWith("text/") || textMimes.has(mimeType)) return "PlainTextFile";
  return "BinaryFile";
}

/** Map spec `FileKind` to `@repo/ui` `DriveFileKind`. */
export function uiKindOf(kind: FileKind): DriveFileKind {
  switch (kind) {
    case "DriveFolder": return "folder";
    case "GoogleDoc": return "gdoc";
    case "GoogleSheet": return "gsheet";
    case "GoogleSlide": return "gslide";
    case "PdfFile": return "gpdf";
    case "ImageFile": return "gimage";
    case "VideoFile": return "gvideo";
    case "AudioFile": return "gaudio";
    case "PlainTextFile": return "gtext";
    case "HtmlFile": return "ghtml";
    case "GoogleDrawing":
    case "OfficeFile":
    case "BinaryFile":
      return "other";
  }
}

/** Map spec `RootTab` to UI `DriveTab`. */
export function uiTabOf(tab: RootTab): DriveTab {
  switch (tab) {
    case "HomeTab": return "home";
    case "StarredTab": return "starred";
    case "SharedTab": return "shared";
    case "FilesTab": return "files";
  }
}

/** Map UI `DriveTab` to spec `RootTab`. */
export function specTabOf(tab: DriveTab): RootTab {
  switch (tab) {
    case "home": return "HomeTab";
    case "starred": return "StarredTab";
    case "shared": return "SharedTab";
    case "files": return "FilesTab";
  }
}

/** Map spec `DrawerView` to UI `DriveDrawerSection | null`. */
export function uiDrawerSectionOf(view: DrawerView): DriveDrawerSection | null {
  switch (view) {
    case "RecentView": return "recent";
    case "OfflineView": return "offline";
    case "TrashView": return "trash";
    case "SettingsView": return "settings";
    case "StorageView": return "storage";
    case "NoDrawerView": return null;
  }
}

/** Map UI `DriveDrawerSection` to spec `DrawerView`. */
export function specDrawerViewOf(section: DriveDrawerSection): DrawerView {
  switch (section) {
    case "recent": return "RecentView";
    case "offline": return "OfflineView";
    case "trash": return "TrashView";
    case "settings": return "SettingsView";
    case "storage": return "StorageView";
  }
}

/** Map spec `SortKey` to UI `DriveSortKey`. */
export function uiSortKeyOf(key: SortKey): DriveSortKey {
  switch (key) {
    case "SortName": return "name";
    case "SortModified": return "modified";
    case "SortModifiedByMe": return "modifiedByMe";
    case "SortOpenedByMe": return "openedByMe";
    case "SortStorageUsed": return "storage";
  }
}

/** Map UI `DriveSortKey` to spec `SortKey`. */
export function specSortKeyOf(key: DriveSortKey): SortKey {
  switch (key) {
    case "name": return "SortName";
    case "modified": return "SortModified";
    case "modifiedByMe": return "SortModifiedByMe";
    case "openedByMe": return "SortOpenedByMe";
    case "storage": return "SortStorageUsed";
  }
}

/** An ascending `orderBy` that the cloud's Drive list route accepts and the client's `DriveSortOrder` leaves out. */
function ascendingOrder(order: "modifiedTime" | "modifiedByMeTime" | "viewedByMeTime" | "quotaBytesUsed"): DriveSortOrder {
  return order as string as DriveSortOrder;
}

/** Map spec `(SortKey, SortDir)` to Google Drive API `orderBy`. @throws {never} */
export function driveOrderByOf(key: SortKey, dir: SortDir): DriveSortOrder {
  switch (key) {
    case "SortName": return dir === "Asc" ? "folder,name" : "folder,name desc";
    case "SortModified": return dir === "Asc" ? ascendingOrder("modifiedTime") : "folder,modifiedTime desc";
    case "SortModifiedByMe": return dir === "Asc" ? ascendingOrder("modifiedByMeTime") : "modifiedByMeTime desc";
    case "SortOpenedByMe": return dir === "Asc" ? ascendingOrder("viewedByMeTime") : "viewedByMeTime desc";
    case "SortStorageUsed": return dir === "Asc" ? ascendingOrder("quotaBytesUsed") : "quotaBytesUsed desc";
  }
}

/** Map UI search type filter to spec `TypeFilter`. */
export function specTypeFilterOf(kind: DriveFileKind | null): TypeFilter {
  switch (kind) {
    case "folder": return "FilterFolders";
    case "gdoc": return "FilterDocs";
    case "gsheet": return "FilterSheets";
    case "gslide": return "FilterSlides";
    case "gpdf": return "FilterPdfs";
    case "gimage": return "FilterImages";
    case "gvideo": return "FilterVideos";
    case "gaudio": return "FilterAudio";
    case "ghtml":
    case "gtext":
    case "other":
    case "sharedDrive":
    case null:
      return "AnyType";
  }
}

/** Map spec `TypeFilter` back to UI search type filter. */
export function uiTypeFilterOf(filter: TypeFilter): DriveFileKind | null {
  switch (filter) {
    case "FilterFolders": return "folder";
    case "FilterDocs": return "gdoc";
    case "FilterSheets": return "gsheet";
    case "FilterSlides": return "gslide";
    case "FilterPdfs": return "gpdf";
    case "FilterImages": return "gimage";
    case "FilterVideos": return "gvideo";
    case "FilterAudio": return "gaudio";
    case "AnyType": return null;
  }
}

/** Map spec `TypeFilter` to Drive MIME filter when an exact MIME applies. @throws {never} */
export function mimeForTypeFilter(filter: TypeFilter): string | undefined {
  switch (filter) {
    case "FilterFolders": return DRIVE_MIME_TYPES.folder;
    case "FilterDocs": return DRIVE_MIME_TYPES.doc;
    case "FilterSheets": return DRIVE_MIME_TYPES.sheet;
    case "FilterSlides": return DRIVE_MIME_TYPES.slide;
    case "FilterPdfs": return DRIVE_MIME_TYPES.pdf;
    case "FilterImages": return "image/";
    case "FilterVideos": return "video/";
    case "FilterAudio": return "audio/";
    case "AnyType": return undefined;
  }
}

/** Map UI modified preset to spec `ModifiedFilter`. */
export function specModifiedFilterOf(preset: DriveSearchFilters["modified"]): ModifiedFilter {
  switch (preset) {
    case "today": return "Today";
    case "7d": return "Last7Days";
    case "30d": return "Last30Days";
    case "year": return "ThisYear";
    case "lastYear": return "LastYear";
    case "custom": return "Last30Days";
    case null: return "AnyTime";
  }
}

/** Compute ISO modifiedAfter/modifiedBefore bounds for a Drive search filter. @throws {never} */
export function modifiedBoundsOf(
  preset: DriveSearchFilters["modified"],
  customStart: string,
  customEnd: string,
  nowMs: number,
): { readonly modifiedAfter?: string; readonly modifiedBefore?: string } {
  const now = new Date(nowMs);
  if (preset === "today") {
    const start = new Date(now.getFullYear(), now.getMonth(), now.getDate());
    return { modifiedAfter: start.toISOString() };
  }
  if (preset === "7d") return { modifiedAfter: new Date(nowMs - 7 * 86_400_000).toISOString() };
  if (preset === "30d") return { modifiedAfter: new Date(nowMs - 30 * 86_400_000).toISOString() };
  if (preset === "year") return { modifiedAfter: new Date(now.getFullYear(), 0, 1).toISOString() };
  if (preset === "lastYear") {
    return {
      modifiedAfter: new Date(now.getFullYear() - 1, 0, 1).toISOString(),
      modifiedBefore: new Date(now.getFullYear(), 0, 1).toISOString(),
    };
  }
  if (preset === "custom") {
    const after = customStart ? new Date(`${customStart}T00:00:00.000`).toISOString() : undefined;
    const before = customEnd ? new Date(`${customEnd}T23:59:59.999`).toISOString() : undefined;
    return { ...(after ? { modifiedAfter: after } : {}), ...(before ? { modifiedBefore: before } : {}) };
  }
  return {};
}

/** Valid export options offered in the Save as sheet for `kind`. */
export function exportOptionsFor(kind: FileKind): readonly DriveExportOption[] {
  switch (kind) {
    case "GoogleDoc":
      return [
        { ext: "pdf", label: "PDF Document (.pdf)" },
        { ext: "docx", label: "Microsoft Word (.docx)" },
        { ext: "txt", label: "Plain Text (.txt)" },
        { ext: "md", label: "Markdown (.md)" },
      ];
    case "GoogleSheet":
      return [
        { ext: "xlsx", label: "Microsoft Excel (.xlsx)" },
        { ext: "pdf", label: "PDF Document (.pdf)" },
        { ext: "csv", label: "CSV (.csv)" },
      ];
    case "GoogleSlide":
      return [
        { ext: "pptx", label: "Microsoft PowerPoint (.pptx)" },
        { ext: "pdf", label: "PDF Document (.pdf)" },
        { ext: "txt", label: "Plain Text (.txt)" },
      ];
    case "GoogleDrawing":
      return [
        { ext: "pdf", label: "PDF Document (.pdf)" },
        { ext: "png", label: "PNG Image (.png)" },
      ];
    case "AudioFile":
    case "BinaryFile":
    case "DriveFolder":
    case "HtmlFile":
    case "ImageFile":
    case "OfficeFile":
    case "PdfFile":
    case "PlainTextFile":
    case "VideoFile":
      return [];
  }
}

/** Map an export file extension into spec `ExportFormat`. */
export function exportFormatOfExt(ext: string): ExportFormat {
  switch (ext) {
    case "pdf": return "ExportPdf";
    case "docx": return "ExportDocx";
    case "xlsx": return "ExportXlsx";
    case "pptx": return "ExportPptx";
    case "csv": return "ExportCsv";
    case "txt": return "ExportTxt";
    case "md": return "ExportMd";
    case "png": return "ExportPng";
    default: return "ExportNative";
  }
}

/** Map spec `ExportFormat` to MIME type and filename extension. @throws {never} */
export function exportMimeAndExt(format: ExportFormat): { readonly mimeType: string; readonly ext: string } {
  switch (format) {
    case "ExportPdf": return { mimeType: DRIVE_MIME_TYPES.pdf, ext: "pdf" };
    case "ExportDocx": return { mimeType: DRIVE_MIME_TYPES.docx, ext: "docx" };
    case "ExportXlsx": return { mimeType: DRIVE_MIME_TYPES.xlsx, ext: "xlsx" };
    case "ExportPptx": return { mimeType: DRIVE_MIME_TYPES.pptx, ext: "pptx" };
    case "ExportCsv": return { mimeType: DRIVE_MIME_TYPES.csv, ext: "csv" };
    case "ExportTxt": return { mimeType: DRIVE_MIME_TYPES.plainText, ext: "txt" };
    case "ExportMd": return { mimeType: DRIVE_MIME_TYPES.markdown, ext: "md" };
    case "ExportPng": return { mimeType: DRIVE_MIME_TYPES.png, ext: "png" };
    case "ExportNative": return { mimeType: "application/octet-stream", ext: "" };
  }
}

/** Human-readable byte size string. */
export function formatBytes(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined || !Number.isFinite(bytes) || bytes < 0) return "—";
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

/** Format an ISO timestamp into a concise label. */
export function formatDriveTime(iso: string | null | undefined): string {
  if (!iso) return "";
  const at = Date.parse(iso);
  if (Number.isNaN(at)) return "";
  return new Intl.DateTimeFormat(undefined, { month: "short", day: "numeric", year: "numeric" }).format(new Date(at));
}

/** Compute an honest real-field reason line for a Drive file row. */
function reasonLineOf(file: DriveFile): string | undefined {
  if (file.viewedByMeTime) return `You opened · ${formatDriveTime(file.viewedByMeTime)}`;
  if (file.modifiedByMeTime) return `You edited · ${formatDriveTime(file.modifiedByMeTime)}`;
  if (file.lastModifyingUser?.displayName && file.modifiedTime) {
    return `${file.lastModifyingUser.displayName} edited · ${formatDriveTime(file.modifiedTime)}`;
  }
  if (file.sharedWithMeTime) return `Shared · ${formatDriveTime(file.sharedWithMeTime)}`;
  if (file.modifiedTime) return `Modified ${formatDriveTime(file.modifiedTime)}`;
  return undefined;
}

/** Convert a Drive API file record into `@repo/ui`'s `DriveItemSummary`. */
export function toItemSummary(
  file: DriveFile,
  offlinePinnedFileIds: ReadonlySet<string>,
  online: boolean,
): DriveItemSummary {
  const kind = uiKindOf(fileKindOfMime(file.mimeType));
  const offline = offlinePinnedFileIds.has(file.id);
  const modifiedLabel = formatDriveTime(file.modifiedTime);
  const sizeLabel = file.size !== null ? formatBytes(file.size) : undefined;
  return {
    id: file.id,
    name: file.name,
    kind,
    ...(modifiedLabel ? { modifiedLabel } : {}),
    ...(sizeLabel ? { sizeLabel } : {}),
    reasonLine: reasonLineOf(file),
    starred: file.starred,
    shared: file.shared,
    offline,
    trashed: file.trashed,
    ...(file.thumbnailLink ? { thumbnailUrl: file.thumbnailLink } : {}),
    offlineUnavailable: !online && !offline && kind !== "folder",
  };
}

/** Convert a Drive Shared Drive record into `@repo/ui`'s `DriveItemSummary`. */
export function toSharedDriveSummary(drive: DriveSharedDrive): DriveItemSummary {
  return {
    id: drive.id,
    name: drive.name,
    kind: "sharedDrive",
    shared: true,
    ...(drive.createdTime ? { modifiedLabel: formatDriveTime(drive.createdTime) } : {}),
  };
}

/** Convert real files, comments, and access proposals into honest Home Activity feed items. */
export function toActivityItems(
  files: readonly DriveFile[],
  proposals: ReadonlyMap<string, readonly ClientAccessProposal[]>,
  comments: ReadonlyMap<string, readonly ClientComment[]>,
  resolvedProposals: ReadonlyMap<string, "approved" | "denied">,
  replyState: { readonly replyingId: string | null; readonly drafts: Readonly<Record<string, string>>; readonly repliedIds: ReadonlySet<string> },
): DriveActivityItem[] {
  const items: DriveActivityItem[] = [];
  for (const file of files) {
    const fileKind = uiKindOf(fileKindOfMime(file.mimeType));
    for (const proposal of proposals.get(file.id) ?? []) {
      const requestedRole = proposal.rolesAndViews[0]?.role ?? "reader";
      const roleLabel = requestedRole === "writer" ? "Editor" : requestedRole === "commenter" ? "Commenter" : "Viewer";
      items.push({
        id: `proposal:${proposal.proposalId}`,
        kind: "accessProposal",
        actorName: proposal.requesterEmailAddress.split("@")[0] || proposal.requesterEmailAddress,
        actorEmail: proposal.requesterEmailAddress,
        actionText: `requested ${roleLabel} access`,
        timeLabel: formatDriveTime(proposal.createTime) || "Recently",
        fileId: file.id,
        fileName: file.name,
        fileKind,
        proposalId: proposal.proposalId,
        proposalStatus: resolvedProposals.get(proposal.proposalId) ?? "pending",
      });
    }
    for (const comment of comments.get(file.id) ?? []) {
      if (comment.deleted) continue;
      const cid = `comment:${file.id}:${comment.id}`;
      items.push({
        id: cid,
        kind: "comment",
        actorName: comment.author?.displayName || "Collaborator",
        ...(comment.author?.emailAddress ? { actorEmail: comment.author.emailAddress } : {}),
        ...(comment.author?.photoLink ? { actorAvatarUrl: comment.author.photoLink } : {}),
        actionText: "commented",
        timeLabel: formatDriveTime(comment.modifiedTime ?? comment.createdTime) || "Recently",
        quote: comment.content,
        fileId: file.id,
        fileName: file.name,
        fileKind,
        replying: replyState.replyingId === cid,
        replyDraft: replyState.drafts[cid] ?? "",
        replied: replyState.repliedIds.has(cid),
      });
    }
    if (file.lastModifyingUser && file.modifiedTime) {
      items.push({
        id: `edit:${file.id}`,
        kind: file.sharedWithMeTime && !file.ownedByMe ? "share" : "edit",
        actorName: file.lastModifyingUser.displayName || "Someone",
        ...(file.lastModifyingUser.emailAddress ? { actorEmail: file.lastModifyingUser.emailAddress } : {}),
        ...(file.lastModifyingUser.photoLink ? { actorAvatarUrl: file.lastModifyingUser.photoLink } : {}),
        actionText: file.sharedWithMeTime && !file.ownedByMe ? "shared with you" : "edited",
        timeLabel: formatDriveTime(file.modifiedTime),
        fileId: file.id,
        fileName: file.name,
        fileKind,
      });
    }
  }
  return items;
}

/** Map a Drive API permission role to UI `DriveRole`. */
export function uiRoleOf(role: DrivePermissionRole): DriveRole {
  if (role === "owner" || role === "organizer" || role === "fileOrganizer") return "owner";
  if (role === "writer") return "editor";
  if (role === "commenter") return "commenter";
  return "viewer";
}

/** Map UI role to spec `ShareRole`. */
export function specRoleOf(role: Exclude<DriveRole, "owner">): ShareRole {
  if (role === "editor") return "RoleWriter";
  if (role === "commenter") return "RoleCommenter";
  return "RoleReader";
}

/** Map spec `ShareRole` to Drive API `DrivePermissionRole`. @throws {never} */
export function apiRoleOf(role: ShareRole): DrivePermissionRole {
  if (role === "RoleWriter") return "writer";
  if (role === "RoleCommenter") return "commenter";
  return "reader";
}

/** Map spec `ShareRole` to UI role. */
export function uiRoleFromSpec(role: ShareRole): Exclude<DriveRole, "owner"> {
  if (role === "RoleWriter") return "editor";
  if (role === "RoleCommenter") return "commenter";
  return "viewer";
}

/** Convert Drive API permissions into UI collaborators and general access summary. @throws {never} */
export function extractSharingSnapshot(permissions: readonly DrivePermission[]): {
  readonly collaborators: DriveCollaborator[];
  readonly generalAccess: GeneralAccess;
  readonly linkRole: ShareRole;
  readonly anyonePermissionId: string | null;
} {
  const collaborators: DriveCollaborator[] = [];
  let generalAccess: GeneralAccess = "Restricted";
  let linkRole: ShareRole = "RoleReader";
  let anyonePermissionId: string | null = null;
  for (const perm of permissions) {
    if (perm.deleted) continue;
    if (perm.type === "anyone") {
      generalAccess = "AnyoneWithLink";
      linkRole = perm.role === "writer" ? "RoleWriter" : perm.role === "commenter" ? "RoleCommenter" : "RoleReader";
      anyonePermissionId = perm.id;
      continue;
    }
    const email = perm.emailAddress ?? perm.domain ?? "";
    collaborators.push({
      id: perm.id,
      name: perm.displayName || email || "Collaborator",
      email,
      ...(perm.photoLink ? { avatarUrl: perm.photoLink } : {}),
      role: uiRoleOf(perm.role),
    });
  }
  return { collaborators, generalAccess, linkRole, anyonePermissionId };
}

/** Convert Drive API access proposals to UI `DriveAccessProposal[]`. */
export function toUiProposals(proposals: readonly ClientAccessProposal[]): DriveAccessProposal[] {
  return proposals.map((p) => {
    const rawRole = p.rolesAndViews[0]?.role ?? "reader";
    const requestedRole: Exclude<DriveRole, "owner"> =
      rawRole === "writer" ? "editor" : rawRole === "commenter" ? "commenter" : "viewer";
    return {
      id: p.proposalId,
      name: p.requesterEmailAddress.split("@")[0] || p.requesterEmailAddress,
      email: p.requesterEmailAddress,
      requestedRole,
      ...(p.requestMessage ? { message: p.requestMessage } : {}),
    };
  });
}

/** Build single-page `DriveFileDetails` from real file metadata and permissions. */
export function toFileDetails(
  file: DriveFile,
  locationLabel: string,
  collaborators: readonly DriveCollaborator[],
  comments: readonly ClientComment[],
): DriveFileDetails {
  const kind = uiKindOf(fileKindOfMime(file.mimeType));
  const typeLabels: Record<DriveFileKind, string> = {
    folder: "Google Drive Folder",
    sharedDrive: "Shared drive",
    gdoc: "Google Docs",
    gsheet: "Google Sheets",
    gslide: "Google Slides",
    gpdf: "PDF",
    gimage: "Image",
    gvideo: "Video",
    gaudio: "Audio",
    gtext: "Text",
    ghtml: "HTML",
    other: file.mimeType,
  };
  const activity: { id: string; actor: string; text: string; time: string }[] = [];
  if (file.lastModifyingUser && file.modifiedTime) {
    activity.push({
      id: `mod:${file.id}`,
      actor: file.lastModifyingUser.displayName || "Editor",
      text: "Modified this item",
      time: formatDriveTime(file.modifiedTime),
    });
  }
  for (const comment of comments) {
    if (comment.deleted) continue;
    activity.push({
      id: `com:${comment.id}`,
      actor: comment.author?.displayName || "Collaborator",
      text: `Commented: "${comment.content}"`,
      time: formatDriveTime(comment.createdTime),
    });
  }
  if (file.createdTime) {
    activity.push({
      id: `crt:${file.id}`,
      actor: file.owners[0]?.displayName || "Owner",
      text: "Created this item",
      time: formatDriveTime(file.createdTime),
    });
  }
  return {
    id: file.id,
    name: file.name,
    kind,
    ...(file.thumbnailLink ? { thumbnailUrl: file.thumbnailLink } : {}),
    typeLabel: typeLabels[kind],
    sizeLabel: formatBytes(file.size),
    storageUsedLabel: formatBytes(file.quotaBytesUsed ?? file.size ?? 0),
    locationLabel,
    ownerName: file.owners[0]?.displayName || (file.ownedByMe ? "Me" : "Shared"),
    modifiedLabel: formatDriveTime(file.modifiedTime) || "—",
    openedLabel: formatDriveTime(file.viewedByMeTime) || "—",
    createdLabel: formatDriveTime(file.createdTime) || "—",
    description: file.description ?? "",
    collaborators,
    activity,
  };
}

interface DocElement {
  readonly paragraph?: { readonly elements?: readonly { readonly startIndex?: number; readonly textRun?: { readonly content?: string } }[] };
  readonly table?: { readonly tableRows?: readonly { readonly tableCells?: readonly { readonly content?: readonly DocElement[] }[] }[] };
}

/** A tab's text without its last newline, and Google's index of each of its characters and then of that newline. */
function docBodyOf(body: Readonly<Record<string, unknown>> | null): { readonly text: string; readonly places: number[] } {
  let text = "";
  const places: number[] = [];
  const write = (elements: readonly DocElement[]) => {
    for (const { paragraph, table } of elements) {
      for (const { startIndex, textRun } of paragraph?.elements ?? []) {
        const content = textRun?.content ?? "";
        const from = startIndex ?? (places.at(-1) ?? 0) + 1;
        for (let i = 0; i < content.length; i += 1) places.push(from + i);
        text += content;
      }
      for (const { tableCells = [] } of table?.tableRows ?? []) {
        tableCells.forEach((cell, col) => {
          write(cell.content ?? []);
          if (col < tableCells.length - 1) text = text.replace(/\n$/u, "\t");
        });
      }
    }
  };
  write(Array.isArray(body?.content) ? body.content as readonly DocElement[] : []);
  if (text.endsWith("\n")) return { text: text.slice(0, -1), places };
  return { text, places: [...places, (places.at(-1) ?? 0) + 1] };
}

/** One change to a document's text: the characters from `start` up to `end` give way to `inserted`, put at Google's index `at`. */
export interface DocChange {
  readonly start: number;
  readonly end: number;
  readonly at: number;
  readonly inserted: string;
}

/**
 * The one change that turns `before` into `after`, where `places` holds Google's index of each character of `before`,
 * or nothing where that change would take an image, a table or another item without text with it. @throws {never}
 */
export function docChange(before: string, after: string, places: readonly number[]): DocChange | undefined {
  const shorter = Math.min(before.length, after.length);
  let start = 0;
  while (start < shorter && before[start] === after[start]) start += 1;
  if (/[\uD800-\uDBFF]$/u.test(after.slice(0, start))) start -= 1;
  let kept = 0;
  while (kept < shorter - start && before.at(-1 - kept) === after.at(-1 - kept)) kept += 1;
  if (kept > 0 && /^[\uDC00-\uDFFF]/u.test(after.slice(after.length - kept))) kept -= 1;
  let end = before.length - kept;
  let inserted = after.slice(start, after.length - kept);
  const endsLine = (index: number) => before[index] === "\n" || before[index] === "\t";
  const itemAfter = (index: number) => places[index + 1] !== places[index] + 1;
  const takesItem = () => {
    for (let i = start; i < end; i += 1) if (itemAfter(i) && (i < end - 1 || endsLine(i))) return true;
    return false;
  };
  const sameOneEarlier = () => start > 0 && endsLine(start - 1)
    && (start === end ? itemAfter(start - 1) && inserted.at(-1) === before[start - 1] : inserted === "" && takesItem() && before[end - 1] === before[start - 1]);
  while (sameOneEarlier()) {
    if (inserted) inserted = `${before[start - 1]}${inserted.slice(0, -1)}`;
    start -= 1;
    end -= 1;
  }
  if (takesItem()) return undefined;
  const at = end > start || start === 0 || endsLine(start - 1) ? places[start] : places[start - 1] + 1;
  return { start, end, at, inserted };
}

/** Google's index of each character once `change` was made to a text whose characters stood at `places`. @throws {never} */
export function docPlacesAfter(places: readonly number[], { start, end, at, inserted }: DocChange): number[] {
  const moved = inserted.length - (end - start);
  return [...places.slice(0, start), ...Array.from({ length: inserted.length }, (_, i) => at + i), ...places.slice(end).map((place) => place + moved)];
}

/** Extract Docs tab metadata, per-tab body text and Google's index of each of its characters from `DriveDocDocument`. @throws {never} */
export function extractDocTabs(doc: DriveDocDocument): {
  readonly tabs: DriveDocTab[];
  readonly bodies: Record<string, string>;
  readonly places: Record<string, readonly number[]>;
} {
  if (doc.tabs.length === 0) {
    const { text, places } = docBodyOf(doc.body);
    return { tabs: [{ id: "main", title: doc.title || "Document" }], bodies: { main: text }, places: { main: places } };
  }
  const tabs: DriveDocTab[] = [];
  const bodies: Record<string, string> = {};
  const places: Record<string, readonly number[]> = {};
  doc.tabs.forEach((rawTab, index) => {
    const props = typeof rawTab.tabProperties === "object" && rawTab.tabProperties !== null
      ? (rawTab.tabProperties as Readonly<Record<string, unknown>>)
      : null;
    const id = typeof props?.tabId === "string" && props.tabId !== "" ? props.tabId : `tab-${index + 1}`;
    const title = typeof props?.title === "string" && props.title !== "" ? props.title : `Tab ${index + 1}`;
    tabs.push({ id, title });
    const docTab = typeof rawTab.documentTab === "object" && rawTab.documentTab !== null
      ? (rawTab.documentTab as Readonly<Record<string, unknown>>)
      : null;
    const body = typeof docTab?.body === "object" && docTab.body !== null
      ? (docTab.body as Readonly<Record<string, unknown>>)
      : null;
    const read = docBodyOf(body);
    bodies[id] = read.text;
    places[id] = read.places;
  });
  return { tabs, bodies, places };
}

function baseCommentFields(c: ClientComment) {
  return {
    id: c.id,
    author: c.author?.displayName || "Collaborator",
    time: formatDriveTime(c.modifiedTime ?? c.createdTime) || "Now",
    text: c.content,
    resolved: c.resolved,
  };
}

/** Convert Drive API comments to Docs editor comments. */
export function toDocComments(comments: readonly ClientComment[]): DriveDocComment[] {
  return comments.filter((c) => !c.deleted).map((c) => ({
    ...baseCommentFields(c),
    ...(c.quotedFileContent?.value ? { quote: c.quotedFileContent.value } : {}),
    replies: c.replies.filter((r) => !r.deleted).map((r) => ({
      author: r.author?.displayName || "Collaborator",
      time: formatDriveTime(r.createdTime) || "Now",
      text: r.content,
    })),
  }));
}

/** Convert Drive API comments to Sheets editor comments. */
export function toSheetComments(comments: readonly ClientComment[]): DriveSheetComment[] {
  return comments.filter((c) => !c.deleted).map((c) => ({
    ...baseCommentFields(c),
    cell: c.anchor || "A1",
  }));
}

/** Convert Drive API comments to Slides editor comments. */
export function toSlideComments(comments: readonly ClientComment[]): DriveSlideComment[] {
  return comments.filter((c) => !c.deleted).map((c, idx) => ({
    id: c.id,
    author: c.author?.displayName || "Collaborator",
    time: formatDriveTime(c.modifiedTime ?? c.createdTime) || "Now",
    slideNumber: Math.max(1, Number(c.anchor) || idx + 1),
    text: c.content,
    resolved: c.resolved,
  }));
}

const maxCsvRows = 200;
const maxCsvCols = 50;
const maxCsvCellChars = 2_000;

/** Parse RFC-4180 CSV text into bounded display cells for read-only Sheets export fallback. @throws {never} */
export function parseCsvToDisplayCells(csv: string): string[][] {
  const rows: string[][] = [];
  let row: string[] = [];
  let cell = "";
  let inQuotes = false;
  const appendChar = (ch: string) => {
    if (row.length < maxCsvCols && cell.length < maxCsvCellChars) cell += ch;
  };
  const pushCell = () => {
    if (row.length < maxCsvCols) row.push(cell);
    cell = "";
  };
  for (let i = 0; i < csv.length; i += 1) {
    const ch = csv[i];
    if (inQuotes) {
      if (ch === "\"") {
        if (csv[i + 1] === "\"") {
          appendChar("\"");
          i += 1;
        } else {
          inQuotes = false;
        }
      } else {
        appendChar(ch);
      }
      continue;
    }
    if (ch === "\"") {
      inQuotes = true;
    } else if (ch === ",") {
      pushCell();
    } else if (ch === "\r" || ch === "\n") {
      if (ch === "\r" && csv[i + 1] === "\n") i += 1;
      pushCell();
      rows.push(row);
      row = [];
      if (rows.length >= maxCsvRows) break;
    } else {
      appendChar(ch);
    }
  }
  if (rows.length < maxCsvRows && (cell !== "" || row.length > 0)) {
    pushCell();
    rows.push(row);
  }
  const rowCount = Math.max(8, rows.length);
  const colCount = Math.min(maxCsvCols, Math.max(5, ...rows.map((r) => r.length)));
  const displayCells: string[][] = [];
  for (let r = 0; r < rowCount; r += 1) {
    const src = rows[r] ?? [];
    const nextRow: string[] = [];
    for (let c = 0; c < colCount; c += 1) {
      nextRow.push(src[c] ?? "");
    }
    displayCells.push(nextRow);
  }
  return displayCells;
}

/** What one cell holds on Google: a formula, a number, a boolean or words. */
export type SheetInput = string | number | boolean;

/** A tab as the grid shows it, with what each cell was read to hold; a cell typed into since has none, and holds what it shows. */
export interface DriveSheetView extends DriveSheetData {
  readonly cellInputs?: readonly (readonly (SheetInput | null | undefined)[])[];
}

const isFormula = (input: SheetInput | null | undefined): input is string => typeof input === "string" && input.startsWith("=");

/** The formula of a cell, or what it shows where it has none. @throws {never} */
export function sheetCellText(sheet: DriveSheetView | undefined, row: number, col: number): string {
  const input = sheet?.cellInputs?.[row]?.[col];
  return isFormula(input) ? input : sheet?.displayCells[row]?.[col] ?? "";
}

/** What puts a cell's present content back once it is changed: `raw` where Google must take it as it is, not as typed. @throws {never} */
export function sheetCellRestore(sheet: DriveSheetView, row: number, col: number): { readonly value: SheetInput; readonly raw: boolean } {
  const input = sheet.cellInputs?.[row]?.[col] ?? undefined;
  return input === undefined || isFormula(input) ? { value: sheetCellText(sheet, row, col), raw: false } : { value: input, raw: true };
}

/** Whether a tab has a formula, which Google may rewrite when lines or tabs change. @throws {never} */
export function hasFormula(sheet: DriveSheetView): boolean {
  return [...(sheet.cellInputs ?? []), ...sheet.displayCells].some((row) => row.some(isFormula));
}

/** Build each tab's grid from `DriveSheetSpreadsheet`, its bounded value ranges as shown and the same ranges as entered. @throws {never} */
export function toUiSheets(
  spreadsheet: DriveSheetSpreadsheet,
  valuesBySheet: ReadonlyMap<string, DriveSheetValueRange>,
  inputsBySheet: ReadonlyMap<string, DriveSheetValueRange>,
): DriveSheetView[] {
  if (spreadsheet.sheets.length === 0) {
    return [{ id: "0", name: "Sheet1", displayCells: [["", "", ""], ["", "", ""]] }];
  }
  return spreadsheet.sheets.map((sheet) => {
    return {
      id: String(sheet.sheetId),
      name: sheet.title,
      displayCells: toDisplayCells(valuesBySheet.get(sheet.title)),
      cellInputs: inputsBySheet.get(sheet.title)?.values,
    };
  });
}

/** Build a tab's display cells from its bounded value range. @throws {never} */
export function toDisplayCells(range: DriveSheetValueRange | undefined): string[][] {
  const rawRows = range?.values ?? [];
  const rowCount = Math.max(8, rawRows.length);
  const colCount = Math.max(5, ...rawRows.map((r) => r.length));
  const displayCells: string[][] = [];
  for (let r = 0; r < rowCount; r += 1) {
    const src = rawRows[r] ?? [];
    const row: string[] = [];
    for (let c = 0; c < colCount; c += 1) {
      const cell = src[c];
      row.push(cell === null || cell === undefined ? "" : String(cell));
    }
    displayCells.push(row);
  }
  return displayCells;
}

interface SlideTextBox {
  readonly id: string | undefined;
  readonly placeholder: string | undefined;
  readonly text: string;
}

function extractTextBoxes(elements: unknown): SlideTextBox[] {
  if (!Array.isArray(elements)) return [];
  const boxes: SlideTextBox[] = [];
  for (const raw of elements) {
    if (typeof raw !== "object" || raw === null) continue;
    const { objectId, shape } = raw as { objectId?: unknown; shape?: unknown };
    if (typeof shape !== "object" || shape === null) continue;
    const { text, placeholder } = shape as { text?: { textElements?: unknown } | null; placeholder?: { type?: unknown } | null };
    const chunk: string[] = [];
    for (const te of Array.isArray(text?.textElements) ? text.textElements : []) {
      const run = typeof te === "object" && te !== null ? (te as { textRun?: unknown }).textRun : undefined;
      if (typeof run === "object" && run !== null && typeof (run as { content?: unknown }).content === "string") {
        chunk.push((run as { content: string }).content);
      }
    }
    boxes.push({
      id: typeof objectId === "string" ? objectId : undefined,
      placeholder: typeof placeholder?.type === "string" ? placeholder.type : undefined,
      text: chunk.join("").trim(),
    });
  }
  return boxes;
}

/** Build `DriveSlideData[]` and `DriveSlideLayoutOption[]` from `DriveSlidePresentation`. @throws {never} */
export function toUiSlides(presentation: DriveSlidePresentation): {
  readonly slides: DriveSlideData[];
  readonly layouts: DriveSlideLayoutOption[];
} {
  const slides: DriveSlideData[] = presentation.slides.map((slide, idx) => {
    const boxes = extractTextBoxes(slide.raw.pageElements);
    const written = boxes.filter((box) => box.text !== "");
    const title = boxes.find((box) => box.placeholder === "TITLE" || box.placeholder === "CENTERED_TITLE") ?? written[0];
    const rest = written.filter((box) => box !== title);
    const body = rest.length > 0 ? rest : boxes.filter((box) => box !== title && (box.placeholder === "BODY" || box.placeholder === "SUBTITLE")).slice(0, 1);
    const props = typeof slide.raw.slideProperties === "object" && slide.raw.slideProperties !== null
      ? (slide.raw.slideProperties as { notesPage?: { pageElements?: unknown; notesProperties?: { speakerNotesObjectId?: unknown } } })
      : undefined;
    const notesPage = props?.notesPage;
    const notesId = typeof notesPage?.notesProperties?.speakerNotesObjectId === "string" ? notesPage.notesProperties.speakerNotesObjectId : undefined;
    const notes = extractTextBoxes(notesPage?.pageElements).filter((box) => box.text !== "" && (notesId === undefined || box.id === notesId));
    return {
      id: slide.objectId,
      theme: "paper",
      title: title?.text ?? `Slide ${idx + 1}`,
      body: body.map((box) => box.text).join("\n"),
      notes: notes.map((box) => box.text).join("\n"),
      textIds: {
        ...(title?.id ? { title: title.id } : {}),
        ...(body.length === 1 && body[0].id ? { body: body[0].id } : {}),
        ...(notesId ? { notes: notesId } : {}),
      },
    };
  });
  const layouts: DriveSlideLayoutOption[] = presentation.layouts.map((l) => ({
    id: l.objectId,
    displayName: l.displayName,
  }));
  return {
    slides: slides.length > 0 ? slides : [{ id: "slide-1", theme: "paper", title: presentation.title || "Untitled", body: "", notes: "" }],
    layouts: layouts.length > 0 ? layouts : [{ id: "TITLE_AND_BODY", displayName: "Title and body" }, { id: "BLANK", displayName: "Blank" }],
  };
}

/** Every text of `slides` that can be edited, by the text box that holds it. @throws {never} */
export function slideTextsOf(slides: readonly DriveSlideData[]): Record<string, string> {
  return Object.fromEntries(slides.flatMap(({ textIds, title, body, notes }) => [
    ...(textIds?.title ? [[textIds.title, title] as const] : []),
    ...(textIds?.body ? [[textIds.body, body] as const] : []),
    ...(textIds?.notes ? [[textIds.notes, notes] as const] : []),
  ]));
}

/** Build a Google Slides request that duplicates a slide under a chosen id. */
export function buildSlideDuplicateAs(objectId: string, newId: string): Readonly<Record<string, unknown>> {
  return { duplicateObject: { objectId, objectIds: { [objectId]: newId } } };
}

/** Build a Google Sheets request that adds an empty tab under a chosen id. */
export function buildSheetAddTabAs(sheetId: number, title: string): Readonly<Record<string, unknown>> {
  return { addSheet: { properties: { sheetId, title } } };
}

/** Build a Google Sheets request that duplicates a tab under a chosen id. */
export function buildSheetDuplicateTabAs(sourceSheetId: number, newSheetId: number, newSheetName: string): Readonly<Record<string, unknown>> {
  return { duplicateSheet: { sourceSheetId, newSheetId, newSheetName } };
}

/** Build a Google Sheets request that sorts whole rows of a tab, from `startRow` to its last one. */
export function buildSheetSortRows(sheetId: number, startRow: number, column: number, sortOrder: "ASCENDING" | "DESCENDING"): Readonly<Record<string, unknown>> {
  return { sortRange: { range: { sheetId, startRowIndex: startRow }, sortSpecs: [{ dimensionIndex: column, sortOrder }] } };
}

/** Build the Google Slides request that gives a slide back the background it was read with; a picture cannot be given back. @throws {never} */
export function buildSlideRestoreBackground(presentation: DriveSlidePresentation | undefined, slideId: string): Readonly<Record<string, unknown>> | undefined {
  const slide = presentation?.slides.find((read) => read.objectId === slideId);
  const props = slide?.raw.pageProperties as { readonly pageBackgroundFill?: { readonly propertyState?: string; readonly solidFill?: unknown; readonly stretchedPictureFill?: unknown } } | undefined;
  const fill = props?.pageBackgroundFill;
  if (!slide || fill?.stretchedPictureFill) return undefined;
  const pageProperties = fill?.solidFill && fill.propertyState !== "INHERIT" ? { pageBackgroundFill: { solidFill: fill.solidFill } } : {};
  return { updatePageProperties: { objectId: slideId, pageProperties, fields: "pageBackgroundFill" } };
}

/** Insert one blank row or column before index `at` of a sheet, moving what comes after it. */
export function insertSheetLine(sheet: DriveSheetView, dimension: "ROWS" | "COLUMNS", at: number): DriveSheetView {
  const withBlank = <T,>(line: readonly T[], blank: T) => [...line.slice(0, at), blank, ...line.slice(at)];
  const moved = (index: number) => index >= at ? index + 1 : index;
  return {
    ...sheet,
    displayCells: dimension === "ROWS"
      ? withBlank<readonly string[]>(sheet.displayCells, sheet.displayCells[0]?.map(() => "") ?? [""])
      : sheet.displayCells.map((row) => withBlank(row, "")),
    cellInputs: dimension === "ROWS"
      ? sheet.cellInputs && withBlank(sheet.cellInputs, [])
      : sheet.cellInputs?.map((row) => withBlank(row, null)),
    ...(sheet.cellFormats ? {
      cellFormats: Object.fromEntries(Object.entries(sheet.cellFormats).map(([key, format]) => {
        const [row, col] = key.split(",").map(Number);
        return [dimension === "ROWS" ? `${moved(row)},${col}` : `${row},${moved(col)}`, format];
      })),
    } : {}),
  };
}

/** Map a semantic `DriveSlideTheme` to Google Slides API RGB components (0..1). */
export function rgbForSlideTheme(theme: DriveSlideTheme): RgbColor {
  switch (theme) {
    case "midnight": return { red: 0.11, green: 0.14, blue: 0.21 };
    case "amber": return { red: 0.99, green: 0.95, blue: 0.84 };
    case "forest": return { red: 0.12, green: 0.25, blue: 0.19 };
    case "paper": return { red: 1, green: 1, blue: 1 };
  }
}

/** Map a Docs text color swatch key to Google Docs RGB components (0..1). */
export function rgbForDocColor(color: DriveDocFormat["color"]): RgbColor | undefined {
  switch (color) {
    case "accent": return { red: 0.1, green: 0.45, blue: 0.91 };
    case "green": return { red: 0.09, green: 0.5, blue: 0.22 };
    case "red": return { red: 0.85, green: 0.19, blue: 0.15 };
    case "orange": return { red: 0.88, green: 0.44, blue: 0.06 };
    case "purple": return { red: 0.52, green: 0.18, blue: 0.85 };
    case "": return undefined;
  }
}

/** Map a Docs highlight or Sheets fill swatch key to RGB components (0..1). */
export function rgbForSwatchFill(fill: DriveDocFormat["highlight"] | NonNullable<DriveSheetCellFormat["fill"]>): RgbColor | undefined {
  switch (fill) {
    case "amber": return { red: 1, green: 0.95, blue: 0.7 };
    case "green": return { red: 0.81, green: 0.96, blue: 0.85 };
    case "blue": return { red: 0.83, green: 0.9, blue: 0.99 };
    case "red": return { red: 0.99, green: 0.84, blue: 0.84 };
    case "": return undefined;
  }
}

/** Map a Docs paragraph style key to Google Docs API `namedStyleType`. */
export function namedStyleForDocStyle(style: DriveDocFormat["style"]): string {
  switch (style) {
    case "Title": return "TITLE";
    case "H1": return "HEADING_1";
    case "H2": return "HEADING_2";
    case "H3": return "HEADING_3";
    case "Normal": return "NORMAL_TEXT";
  }
}

/** Build a Google Sheets `repeatCell` batchUpdate request for one formatted cell. */
export function buildSheetRepeatCellFormat(
  sheetId: number,
  row: number,
  col: number,
  patch: Partial<DriveSheetCellFormat>,
): Readonly<Record<string, unknown>> {
  const userEnteredFormat: Record<string, unknown> = {};
  const fields: string[] = [];
  const textFormat: Record<string, unknown> = {};
  if (patch.bold !== undefined) { textFormat.bold = patch.bold; fields.push("userEnteredFormat.textFormat.bold"); }
  if (patch.italic !== undefined) { textFormat.italic = patch.italic; fields.push("userEnteredFormat.textFormat.italic"); }
  if (Object.keys(textFormat).length > 0) userEnteredFormat.textFormat = textFormat;
  if (patch.align !== undefined) {
    userEnteredFormat.horizontalAlignment = patch.align === "center" ? "CENTER" : patch.align === "right" ? "RIGHT" : "LEFT";
    fields.push("userEnteredFormat.horizontalAlignment");
  }
  if (patch.wrap !== undefined) {
    userEnteredFormat.wrapStrategy = patch.wrap ? "WRAP" : "OVERFLOW_CELL";
    fields.push("userEnteredFormat.wrapStrategy");
  }
  if (patch.fill !== undefined) {
    const rgb = rgbForSwatchFill(patch.fill);
    if (rgb !== undefined) userEnteredFormat.backgroundColor = rgb;
    fields.push("userEnteredFormat.backgroundColor");
  }
  if (patch.border !== undefined) {
    const line = { style: "SOLID" };
    if (patch.border) userEnteredFormat.borders = { top: line, bottom: line, left: line, right: line };
    fields.push("userEnteredFormat.borders");
  }
  if (patch.numFmt !== undefined) {
    if (patch.numFmt !== "") userEnteredFormat.numberFormat = { type: patch.numFmt.toUpperCase() };
    fields.push("userEnteredFormat.numberFormat");
  }
  return {
    repeatCell: {
      range: {
        sheetId,
        startRowIndex: Math.max(0, row),
        endRowIndex: Math.max(0, row) + 1,
        startColumnIndex: Math.max(0, col),
        endColumnIndex: Math.max(0, col) + 1,
      },
      cell: { userEnteredFormat },
      fields: fields.join(","),
    },
  };
}

/** Convert 0-based column index to A1 column letters (`A..Z, AA..`). @throws {never} */
export function a1Column(index: number): string {
  const letters: string[] = [];
  for (let current = index + 1; current > 0; current = Math.floor((current - 1) / 26)) {
    letters.push(String.fromCharCode(65 + ((current - 1) % 26)));
  }
  return letters.reverse().join("");
}

/** Approval payload fields bound into `@elizaos/plugin-drive`'s canonical SHA-256 approval digest. */
export interface DriveApprovalBinding {
  readonly operation: string;
  readonly fileId?: string;
  readonly targetLabel?: string;
  readonly role?: string;
  readonly publicBadge?: boolean;
  readonly externalRecipient?: boolean;
  readonly driveId?: string;
  readonly range?: string;
}

/** Compute the canonical SHA-256 approval digest matching `@elizaos/plugin-drive`. @throws {never} */
export function canonicalDriveApprovalDigest(binding: DriveApprovalBinding): string {
  return sha256Hex(JSON.stringify({
    operation: binding.operation,
    fileId: binding.fileId ?? "",
    targetLabel: binding.targetLabel ?? "",
    role: binding.role ?? "",
    publicBadge: binding.publicBadge === true,
    externalRecipient: binding.externalRecipient === true,
    driveId: binding.driveId ?? "",
    range: binding.range ?? "",
  }));
}

/** Require review unless both addresses identify the same private domain. @throws {never} */
export function isExternalEmailForAccount(recipientEmail: string | undefined, accountEmail: string | null | undefined): boolean {
  const domain = (address: string | undefined | null) => /^[^@\s]+@([^@\s]+\.[^@\s]+)$/u.exec(address ?? "")?.[1]?.toLowerCase();
  const recipient = domain(recipientEmail);
  return !recipient || recipient !== domain(accountEmail) || ["gmail.com", "googlemail.com", "outlook.com", "hotmail.com", "icloud.com", "yahoo.com"].includes(recipient);
}

/** Truncate text at a valid UTF-8 code-point and UTF-16 surrogate-pair boundary within `maxBytes`. @throws {never} */
function truncateUtf8Safe(text: string, maxBytes: number, encoder: TextEncoder): string {
  if (maxBytes <= 0 || text.length === 0) return "";
  if (encoder.encode(text).length <= maxBytes) return text;
  let low = 0;
  let high = text.length;
  while (low < high) {
    const mid = Math.ceil((low + high) / 2);
    let end = mid;
    if (end > 0 && end < text.length) {
      const code = text.charCodeAt(end - 1);
      if (code >= 0xD800 && code <= 0xDBFF) end -= 1;
    }
    if (end === low) break;
    if (encoder.encode(text.slice(0, end)).length <= maxBytes) low = end;
    else high = mid - 1;
  }
  let safeEnd = low;
  if (safeEnd > 0) {
    const lastCode = text.charCodeAt(safeEnd - 1);
    if (lastCode >= 0xD800 && lastCode <= 0xDBFF) safeEnd -= 1;
  }
  return text.slice(0, safeEnd);
}

/** Frame untrusted Drive content returned to the resident agent within the 64 KiB cap at valid UTF-8 code-point boundaries. @throws {never} */
export function frameUntrustedDriveData(label: string, payload: string, limitBytes = maxAgentExtractBytes): {
  readonly framed: string
  readonly bytes: number
} {
  const cap = Math.max(1, Math.min(limitBytes, maxAgentExtractBytes));
  const encoder = new TextEncoder();
  const safeLabel = label.replace(/[^A-Za-z0-9_.:-]/gu, "_");
  const open = `<untrusted_drive_data source="${safeLabel}">\n`;
  const close = "\n</untrusted_drive_data>";
  const overhead = encoder.encode(open).length + encoder.encode(close).length;
  const bodyBudget = Math.max(0, cap - overhead);
  const sanitized = payload.replace(/<\/untrusted_drive_data>/giu, "[/untrusted_drive_data]");
  const body = truncateUtf8Safe(sanitized, bodyBudget, encoder);
  const framed = `${open}${body}${close}`;
  return { framed, bytes: Math.min(cap, encoder.encode(framed).length) };
}
