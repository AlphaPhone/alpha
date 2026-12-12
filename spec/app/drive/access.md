# Drive access and file kinds

Shared types and rules for Google Drive in Alpha: what a connected Google
account's Drive grant allows, how folders, Google Workspace files, unconverted
Office files and binary files are distinguished, valid export formats, and the
hard byte, upload and pagination bounds enforced at the boundary. The
[Drive browser](./index.md), the [viewer and editors](./viewer.md),
[sharing and destructive actions](./sharing.md) and the
[agent action policy](./agent.md) all share these definitions.

Planned Step 9 integration with shared account specs (not yet edited during
spec/prototype iteration so existing `apps/app/src/` stays green): extend
`spec/app/account/google.md` (`Link` and `OpenConsent`) with `driveRead`
(`https://www.googleapis.com/auth/drive.readonly`) and `driveWrite`
(`https://www.googleapis.com/auth/drive`) incremental OAuth capabilities
(`include_granted_scopes=true`), and extend `spec/app/account/access.md`
(`Switch`) with `DriveChanges`. Per Google's live discovery documents,
`drive.readonly` covers all Drive v3 reads including thumbnails and
`accessproposals.list` plus Docs/Sheets/Slides reads, and `drive` covers
Drive v3 writes, `accessproposals.resolve`, and full Docs/Sheets/Slides
read/write with zero extra Activity or People scopes required.

## Story: Do only what the Google Drive grant allows

> As the owner, I want Alpha to read or change my Google Drive only under the
> grant I approved for that Google account, and to stop the moment that grant
> is withdrawn.

### A Drive grant records read and write consent for one connected Google account

Account 0 stands for no connected account. Read consent covers browsing,
searching, metadata, comments, permissions, storage quota and reading
Docs, Sheets and Slides; write consent adds mutations, uploads, editing,
sharing and deletion.

```quint
type DriveGrant = { read: bool, write: bool }
type DriveAccess = { account: int, grant: DriveGrant }
type DriveDeed = DriveRead | DriveWrite

pure val noDriveAccess: DriveGrant = { read: false, write: false }
pure val readOnlyDriveAccess: DriveGrant = { read: true, write: false }
pure val fullDriveAccess: DriveGrant = { read: true, write: true }

pure val grantValues = Set(
  { read: false, write: false },
  { read: true, write: false },
  { read: true, write: true },
)

pure val accessValues = Set(
  { account: 0, grant: { read: false, write: false } },
  { account: 1, grant: { read: true, write: false } },
  { account: 1, grant: { read: true, write: true } },
  { account: 2, grant: { read: true, write: true } },
)
```

### Writing to Drive requires reading consent too, and no grant allows nothing

```quint
pure def allowsDrive(grant: DriveGrant, deed: DriveDeed): bool =
  grant.read and (if (deed == DriveWrite) grant.write else true)

pure def lawWritingNeedsReading(grant: DriveGrant, deed: DriveDeed): bool =
  allowsDrive(grant, deed) implies allowsDrive(grant, DriveRead)

pure def lawNoDriveAccessAllowsNothing(deed: DriveDeed): bool =
  not(allowsDrive(noDriveAccess, deed))
```

### A Drive grant counts only for the Google account it belongs to

```quint
pure def allowsDriveFor(access: DriveAccess, account: int, deed: DriveDeed): bool =
  account > 0 and access.account == account and allowsDrive(access.grant, deed)

pure def lawDriveGrantIsNotLentToAnotherAccount(access: DriveAccess, account: int, deed: DriveDeed): bool =
  (account <= 0 or account != access.account) implies not(allowsDriveFor(access, account, deed))
```

## Story: Distinguish folders, Workspace files, Office files and binary files

> As the owner, I want Drive to offer only the actions, export formats and
> viewers that fit each file type, prevent raw Office files from hitting
> Workspace batchUpdate APIs, and enforce safe byte, upload and page limits.

### Every Drive item is a folder, a Workspace format, an unconverted Office file, a native-viewed format or another binary file

Folders cannot be copied, downloaded, exported or pinned offline as files.
Workspace formats (Docs, Sheets, Slides and Drawings) export through Google's
export endpoint, which enforces a 10 MiB output cap; Drawings are export-only
and never editable. Raw Office files (`.docx`, `.xlsx`, `.pptx`) are binary
downloads that cannot be edited via Docs/Sheets/Slides `batchUpdate` unless
explicitly converted via `files.copy`. Native viewers enforce hard caps:
20 MiB for PDF rasterization, 20 MiB for WebView image decoding, 25 MiB for
in-memory media blobs (streaming proxy above), 2 MiB for plain-text preview
and 512 KiB for sandboxed HTML preview. Uploads above 5 MiB use resumable
256 KiB-aligned sessions up to the 512 MiB mobile upload cap.

```quint
type FileKind =
  | DriveFolder
  | GoogleDoc
  | GoogleSheet
  | GoogleSlide
  | GoogleDrawing
  | OfficeFile
  | PdfFile
  | VideoFile
  | AudioFile
  | ImageFile
  | PlainTextFile
  | HtmlFile
  | BinaryFile

type ExportFormat =
  | ExportNative
  | ExportPdf
  | ExportDocx
  | ExportXlsx
  | ExportPptx
  | ExportCsv
  | ExportTxt
  | ExportMd
  | ExportPng

pure val exportLimitBytes = 10485760
pure val pdfLimitBytes = 20971520
pure val imageLimitBytes = 20971520
pure val mediaBlobLimitBytes = 26214400
pure val plainTextLimitBytes = 2097152
pure val htmlLimitBytes = 524288
pure val resumableThresholdBytes = 5242880
pure val uploadChunkBytes = 262144
pure val maxUploadBytes = 536870912
pure val maxListPageSize = 50
pure val maxAgentExtractBytes = 65536

pure def isWorkspaceKind(k: FileKind): bool =
  k == GoogleDoc or k == GoogleSheet or k == GoogleSlide or k == GoogleDrawing

pure def isEditableWorkspaceKind(k: FileKind): bool =
  k == GoogleDoc or k == GoogleSheet or k == GoogleSlide

pure def isMediaKind(k: FileKind): bool =
  k == VideoFile or k == AudioFile

pure def isEditableKind(k: FileKind): bool =
  isEditableWorkspaceKind(k) or k == PlainTextFile

pure def canDownloadKind(k: FileKind): bool = k != DriveFolder

pure def canCopyKind(k: FileKind): bool = k != DriveFolder

pure def canOfflineKind(k: FileKind): bool = k != DriveFolder

pure def validExportFormat(k: FileKind, fmt: ExportFormat): bool =
  if (k == DriveFolder) false
  else if (k == GoogleDoc) (fmt == ExportPdf or fmt == ExportDocx or fmt == ExportTxt or fmt == ExportMd)
  else if (k == GoogleSheet) (fmt == ExportPdf or fmt == ExportXlsx or fmt == ExportCsv)
  else if (k == GoogleSlide) (fmt == ExportPdf or fmt == ExportPptx or fmt == ExportTxt)
  else if (k == GoogleDrawing) (fmt == ExportPdf or fmt == ExportPng)
  else fmt == ExportNative
```

### Folders, Drawings and unconverted Office files are never directly editable, and every export format matches its file kind

```quint
pure def lawFoldersOfficeAndDrawingsRespectKindRules(k: FileKind, fmt: ExportFormat): bool =
  (k == DriveFolder implies (not(isWorkspaceKind(k)) and not(isEditableKind(k)) and not(canDownloadKind(k)) and not(canCopyKind(k)) and not(canOfflineKind(k)) and not(validExportFormat(k, fmt))))
    and (k == OfficeFile implies (not(isWorkspaceKind(k)) and not(isEditableKind(k)) and canDownloadKind(k)))
    and (k == GoogleDrawing implies (isWorkspaceKind(k) and not(isEditableKind(k))))
    and (isEditableWorkspaceKind(k) implies (isWorkspaceKind(k) and isEditableKind(k)))
    and (validExportFormat(k, fmt) implies canDownloadKind(k))
```

### Every preview, upload and agent extraction bound is strictly positive

```quint
pure def previewLimitBytes(k: FileKind): int =
  if (k == PdfFile) pdfLimitBytes
  else if (k == ImageFile) imageLimitBytes
  else if (k == PlainTextFile) plainTextLimitBytes
  else if (k == HtmlFile) htmlLimitBytes
  else if (isMediaKind(k)) mediaBlobLimitBytes
  else exportLimitBytes

pure def lawPreviewUploadAndAgentBoundsArePositive(k: FileKind): bool =
  previewLimitBytes(k) > 0
    and resumableThresholdBytes > uploadChunkBytes
    and maxUploadBytes > resumableThresholdBytes
    and maxListPageSize == 50
    and maxAgentExtractBytes == 65536
```
