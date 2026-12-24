/** Supported Google Drive file and container kinds. */
export type DriveFileKind =
  | "folder"
  | "sharedDrive"
  | "gdoc"
  | "gsheet"
  | "gslide"
  | "gpdf"
  | "gimage"
  | "gvideo"
  | "gaudio"
  | "gtext"
  | "ghtml"
  | "other";

/** Primary bottom navigation destinations in Google Drive. */
export type DriveTab = "home" | "starred" | "shared" | "files";

/** Sub-tabs shown under the Home tab. */
export type DriveHomeSubTab = "suggested" | "activity";

/** Sub-tabs shown under the Files tab. */
export type DriveFilesSubTab = "myDrive" | "sharedDrives";

/** Secondary destinations in the slide-over navigation drawer. */
export type DriveDrawerSection = "recent" | "offline" | "trash" | "settings" | "storage";

/** Sort keys offered by the official Google Drive sort sheet. */
export type DriveSortKey = "name" | "modified" | "modifiedByMe" | "openedByMe" | "storage";

/** Layout modes for Drive file collections. */
export type DriveViewMode = "list" | "grid";

/** Sharing role levels supported by Drive permissions. */
export type DriveRole = "viewer" | "commenter" | "editor" | "owner";

/** General link access policies for a Drive item. */
export type DriveGeneralAccess = "restricted" | "anyone";

/** Actions offered by the M3 Expressive create FAB menu. */
export type DriveCreateKind = "folder" | "upload" | "scan" | "gdoc" | "gsheet" | "gslide";

/** A connected Google account available in Drive. */
export type DriveAccount = {
  /** Stable identifier for the account. */
  id: string;
  /** Display name for the account holder. */
  name: string;
  /** Primary Google email address. */
  email: string;
  /** Optional profile image URL. */
  avatarUrl?: string;
  /** True only when the granted Drive scope is read-only. */
  readOnly?: boolean;
};

/** Summary metadata for a Drive file, folder, or shared drive in lists and grids. */
export type DriveItemSummary = {
  /** Unique Drive item identifier. */
  id: string;
  /** Display name of the file or folder. */
  name: string;
  /** File or container kind controlling icon and preview rendering. */
  kind: DriveFileKind;
  /** Human-readable modified timestamp label. */
  modifiedLabel?: string;
  /** Human-readable size label such as "2.4 MB". */
  sizeLabel?: string;
  /** Real-field activity reason line shown on Suggested, Recent, and Shared views. */
  reasonLine?: string;
  /** Whether the item is starred. */
  starred?: boolean;
  /** Whether the item is shared with others. */
  shared?: boolean;
  /** Whether an offline copy is pinned locally. */
  offline?: boolean;
  /** Whether the item is currently in Trash. */
  trashed?: boolean;
  /** Days remaining before automatic Trash deletion. */
  trashedDaysLeft?: number;
  /** Optional image thumbnail URL for previews. */
  thumbnailUrl?: string;
  /** True when the item cannot be opened because the device is offline and it is not pinned. */
  offlineUnavailable?: boolean;
};

/** An entry in the Home Activity feed. */
export type DriveActivityItem = {
  /** Stable activity identifier. */
  id: string;
  /** Activity category determining card chrome and actions. */
  kind: "accessProposal" | "comment" | "share" | "edit";
  /** Person who triggered the event. */
  actorName: string;
  /** Optional email address of the actor. */
  actorEmail?: string;
  /** Optional avatar image URL for the actor. */
  actorAvatarUrl?: string;
  /** Honest action description such as "edited" or "requested Editor access". */
  actionText: string;
  /** Formatted event timestamp. */
  timeLabel: string;
  /** Comment quote text, displayed strictly on comment items. */
  quote?: string;
  /** Related Drive item identifier. */
  fileId?: string;
  /** Related Drive item display name. */
  fileName?: string;
  /** Related Drive item kind for its chip icon. */
  fileKind?: DriveFileKind;
  /** Access proposal identifier when `kind` is `accessProposal`. */
  proposalId?: string;
  /** Resolution status for access proposals. */
  proposalStatus?: "pending" | "approved" | "denied";
  /** True while the inline comment reply box is open. */
  replying?: boolean;
  /** Draft reply text for comment items. */
  replyDraft?: string;
  /** True after a reply has been posted. */
  replied?: boolean;
};

/** One segment in a folder breadcrumb path. */
export type DriveBreadcrumb = {
  /** Target folder identifier or root sentinel. */
  id: string;
  /** Display name of the folder segment. */
  label: string;
};

/** A collaborator listed on the Share & Manage Access screen. */
export type DriveCollaborator = {
  /** Permission or user identifier. */
  id: string;
  /** Collaborator display name. */
  name: string;
  /** Collaborator email address. */
  email: string;
  /** Optional avatar URL. */
  avatarUrl?: string;
  /** Assigned role on the file. */
  role: DriveRole;
};

/** A pending access request shown on the Share & Manage Access screen. */
export type DriveAccessProposal = {
  /** Proposal identifier. */
  id: string;
  /** Requester display name. */
  name: string;
  /** Requester email address. */
  email: string;
  /** Optional avatar URL. */
  avatarUrl?: string;
  /** Role requested by the user. */
  requestedRole: Exclude<DriveRole, "owner">;
  /** Optional requester note. */
  message?: string;
};

/** Active search filter values for the Drive search screen. */
export type DriveSearchFilters = {
  /** Selected file type filter value. */
  type: DriveFileKind | null;
  /** Selected person filter value. */
  people: string | null;
  /** Selected modified preset value. */
  modified: "today" | "7d" | "30d" | "year" | "lastYear" | "custom" | null;
  /** Custom range start ISO date (YYYY-MM-DD). */
  customStart: string;
  /** Custom range end ISO date (YYYY-MM-DD). */
  customEnd: string;
};

/** A person option displayed in the Search People filter sheet. */
export type DrivePersonOption = {
  /** Stable identifier or email key. */
  id: string;
  /** Display label. */
  name: string;
  /** Email address. */
  email: string;
};

/** Active upload progress state displayed in the upload toast. */
export type DriveUploadProgress = {
  /** File name being uploaded. */
  name: string;
  /** Progress percentage from 0 to 100. */
  percent: number;
};

/** Export format option shown in the Save as sheet. */
export type DriveExportOption = {
  /** File extension or format key. */
  ext: string;
  /** Human-readable format label. */
  label: string;
};

/** Full metadata shown on the single-page Details & Activity screen. */
export type DriveFileDetails = {
  /** File item identifier. */
  id: string;
  /** File display name. */
  name: string;
  /** File kind. */
  kind: DriveFileKind;
  /** Optional preview thumbnail URL. */
  thumbnailUrl?: string;
  /** Human-readable file type label. */
  typeLabel: string;
  /** File size string. */
  sizeLabel: string;
  /** Quota storage used string. */
  storageUsedLabel: string;
  /** Parent folder display name. */
  locationLabel: string;
  /** Owner display name. */
  ownerName: string;
  /** Modified timestamp label. */
  modifiedLabel: string;
  /** Last opened timestamp label. */
  openedLabel: string;
  /** Created timestamp label. */
  createdLabel: string;
  /** Current editable description text. */
  description: string;
  /** Collaborators shown in the Who has access strip. */
  collaborators: readonly DriveCollaborator[];
  /** Chronological file activity entries. */
  activity: readonly {
    /** Unique entry identifier. */
    id: string;
    /** Person who performed the action. */
    actor: string;
    /** Honest action summary. */
    text: string;
    /** Timestamp label. */
    time: string;
  }[];
};

/** A document tab returned by Google Docs `includeTabsContent=true`. */
export type DriveDocTab = {
  /** Stable Docs tab identifier. */
  id: string;
  /** Visible tab title. */
  title: string;
};

/** Formatting state for the Google Docs editor. */
export type DriveDocFormat = {
  /** Bold toggle state. */
  bold: boolean;
  /** Italic toggle state. */
  italic: boolean;
  /** Underline toggle state. */
  underline: boolean;
  /** Strikethrough toggle state. */
  strike: boolean;
  /** Paragraph alignment. */
  align: "left" | "center" | "right";
  /** Paragraph style name. */
  style: "Normal" | "Title" | "H1" | "H2" | "H3";
  /** Font size in pixels. */
  fontSize: number;
  /** Semantic color token key or empty string for default. */
  color: "" | "accent" | "green" | "red" | "orange" | "purple";
  /** Semantic highlight token key or empty string for none. */
  highlight: "" | "amber" | "green" | "blue" | "red";
  /** Line spacing multiplier. */
  lineSpacing: 1.15 | 1.5 | 1.65 | 2;
};

/** A comment thread in a Google Doc. */
export type DriveDocComment = {
  /** Comment identifier. */
  id: string;
  /** Comment author name. */
  author: string;
  /** Timestamp label. */
  time: string;
  /** Optional anchored text quote. */
  quote?: string;
  /** Comment body text. */
  text: string;
  /** Whether the comment thread is resolved. */
  resolved: boolean;
  /** Replies within the thread. */
  replies: readonly {
    /** Reply author name. */
    author: string;
    /** Reply timestamp label. */
    time: string;
    /** Reply text. */
    text: string;
  }[];
};

/** Formatting metadata for an individual spreadsheet cell. */
export type DriveSheetCellFormat = {
  /** Bold cell text. */
  bold?: boolean;
  /** Italic cell text. */
  italic?: boolean;
  /** Horizontal alignment. */
  align?: "left" | "center" | "right";
  /** Semantic fill token key. */
  fill?: "" | "green" | "blue" | "amber" | "red";
  /** Wrap cell text onto multiple lines. */
  wrap?: boolean;
  /** Show cell border highlight. */
  border?: boolean;
  /** Number display format. */
  numFmt?: "" | "currency" | "percent" | "date";
};

/** A single worksheet inside a Google Sheets workbook. */
export type DriveSheetData = {
  /** Optional stable sheet identifier (e.g. Google Sheets `sheetId`). */
  id?: string;
  /** Sheet tab display name. */
  name: string;
  /** Display values matrix indexed by [row][col]. */
  displayCells: readonly (readonly string[])[];
  /** Cell format lookup keyed by "row,col". */
  cellFormats?: Readonly<Record<string, DriveSheetCellFormat>>;
};

/** A comment attached to a spreadsheet cell. */
export type DriveSheetComment = {
  /** Comment identifier. */
  id: string;
  /** Author name. */
  author: string;
  /** Timestamp label. */
  time: string;
  /** Cell reference such as "B2". */
  cell: string;
  /** Comment text. */
  text: string;
  /** Whether the comment is resolved. */
  resolved: boolean;
};

/** Semantic slide background theme keys backed by design tokens. */
export type DriveSlideTheme = "paper" | "midnight" | "amber" | "forest";

/** A single slide in a Google Slides presentation. */
export type DriveSlideData = {
  /** Slide identifier. */
  id: string;
  /** Background theme key. */
  theme: DriveSlideTheme;
  /** Slide title text. */
  title: string;
  /** Slide body text. */
  body: string;
  /** Speaker notes text. */
  notes: string;
  /** Identifier of the text box that holds each text; a text without one cannot be edited. */
  textIds?: { readonly title?: string; readonly body?: string; readonly notes?: string };
};

/** Available layout option from the presentation master deck. */
export type DriveSlideLayoutOption = {
  /** Layout identifier. */
  id: string;
  /** Human-readable layout name. */
  displayName: string;
};

/** A comment attached to a slide. */
export type DriveSlideComment = {
  /** Comment identifier. */
  id: string;
  /** Author name. */
  author: string;
  /** Timestamp label. */
  time: string;
  /** 1-based slide number. */
  slideNumber: number;
  /** Comment text. */
  text: string;
  /** Whether the comment is resolved. */
  resolved: boolean;
};

/** A rendered PDF page passed to the PDF viewer. */
export type DrivePdfPage = {
  /** 1-based page number. */
  pageNumber: number;
  /** Optional rasterized page image data URL or object URL from browser-pdf. */
  imageUrl?: string;
  /** Optional page heading text when rendering structured text fallback. */
  title?: string;
  /** Optional page body text for search highlighting or text fallback. */
  body?: string;
};

/** A timed caption cue loaded strictly from a sidecar .vtt or .srt file. */
export type DriveVideoCaption = {
  /** Cue start time in seconds. */
  atSeconds: number;
  /** Caption text. */
  text: string;
};
