import type {
  DriveAccessProposal,
  DriveAccount,
  DriveActivityItem,
  DriveBreadcrumb,
  DriveCollaborator,
  DriveDocComment,
  DriveDocFormat,
  DriveExportOption,
  DriveFileDetails,
  DriveItemSummary,
  DrivePdfPage,
  DrivePersonOption,
  DriveSearchFilters,
  DriveSheetComment,
  DriveSheetData,
  DriveSlideComment,
  DriveSlideData,
  DriveSlideLayoutOption,
  DriveUploadProgress,
} from "./driveTypes.ts";

export const samplePrimaryDriveAccount: DriveAccount = {
  id: "acct-1",
  name: "Sam Rivera",
  email: "sam.rivera@gmail.com",
};

export const sampleDriveAccounts: DriveAccount[] = [
  samplePrimaryDriveAccount,
  { id: "acct-2", name: "Rivera Studio", email: "studio@riveradesign.example", readOnly: true },
];

export const samplePrimaryDriveFolder: DriveItemSummary = {
  id: "folder-1",
  name: "Q4 Planning",
  kind: "folder",
  modifiedLabel: "Nov 14",
  reasonLine: "You opened today",
  starred: true,
  shared: true,
};

export const samplePrimaryDriveDoc: DriveItemSummary = {
  id: "doc-1",
  name: "Product Roadmap 2026",
  kind: "gdoc",
  modifiedLabel: "Nov 14",
  sizeLabel: "24 KB",
  reasonLine: "You edited 2 hours ago",
  starred: true,
  shared: true,
  offline: true,
};

export const sampleDriveItems: DriveItemSummary[] = [
  samplePrimaryDriveFolder,
  samplePrimaryDriveDoc,
  {
    id: "sheet-1",
    name: "Q4 Budget Forecast",
    kind: "gsheet",
    modifiedLabel: "Nov 12",
    sizeLabel: "58 KB",
    reasonLine: "Maya Lin edited yesterday",
    shared: true,
  },
  {
    id: "pdf-1",
    name: "Launch Checklist.pdf",
    kind: "gpdf",
    modifiedLabel: "Nov 10",
    sizeLabel: "1.8 MB",
    reasonLine: "You opened Nov 10",
  },
];

export const sampleDriveFolders: DriveItemSummary[] = [
  samplePrimaryDriveFolder,
  {
    id: "folder-2",
    name: "Design Assets",
    kind: "folder",
    modifiedLabel: "Nov 11",
    shared: true,
  },
];

export const sampleDriveBreadcrumbs: DriveBreadcrumb[] = [
  { id: "root", label: "My Drive" },
  { id: "folder-1", label: "Q4 Planning" },
];

export const sampleDriveActivities: DriveActivityItem[] = [
  {
    id: "act-1",
    kind: "accessProposal",
    actorName: "Maya Lin",
    actorEmail: "maya@example.com",
    actionText: "requested Editor access",
    timeLabel: "10m ago",
    fileId: "doc-1",
    fileName: "Product Roadmap 2026",
    fileKind: "gdoc",
    proposalId: "prop-1",
    proposalStatus: "pending",
  },
  {
    id: "act-2",
    kind: "comment",
    actorName: "Devon Park",
    actionText: "commented on",
    timeLabel: "2h ago",
    quote: "Can we confirm the mobile target date?",
    fileId: "doc-1",
    fileName: "Product Roadmap 2026",
    fileKind: "gdoc",
  },
];

export const sampleDriveCollaborators: DriveCollaborator[] = [
  { id: "perm-1", name: "Sam Rivera", email: "sam.rivera@gmail.com", role: "owner" },
  { id: "perm-2", name: "Maya Lin", email: "maya@example.com", role: "editor" },
];

export const sampleDriveProposals: DriveAccessProposal[] = [
  {
    id: "prop-1",
    name: "Devon Park",
    email: "devon@example.com",
    requestedRole: "commenter",
    message: "Reviewing Q4 milestones.",
  },
];

export const sampleDriveDetails: DriveFileDetails = {
  id: "doc-1",
  name: "Product Roadmap 2026",
  kind: "gdoc",
  typeLabel: "Google Docs",
  sizeLabel: "24 KB",
  storageUsedLabel: "24 KB",
  locationLabel: "Q4 Planning",
  ownerName: "Sam Rivera",
  modifiedLabel: "Nov 14, 2026",
  openedLabel: "Nov 14, 2026",
  createdLabel: "Oct 02, 2026",
  description: "Annual roadmap for Alpha Phone apps.",
  collaborators: sampleDriveCollaborators,
  activity: [
    { id: "ev-1", actor: "Sam Rivera", text: "edited this document", time: "2h ago" },
  ],
};

export const sampleDriveDocFormat: DriveDocFormat = {
  bold: false,
  italic: false,
  underline: false,
  strike: false,
  align: "left",
  style: "Normal",
  fontSize: 15,
  color: "",
  highlight: "",
  lineSpacing: 1.5,
};

export const sampleDriveDocComments: DriveDocComment[] = [
  {
    id: "c-1",
    author: "Maya Lin",
    time: "1h ago",
    quote: "Offline sync targets",
    text: "Let us clarify the 50 MiB limit here.",
    resolved: false,
    replies: [],
  },
];

export const sampleDriveSheets: DriveSheetData[] = [
  {
    id: "0",
    name: "Summary",
    displayCells: [
      ["Item", "Q3", "Q4"],
      ["Storage", "$120", "$140"],
      ["Compute", "$480", "$510"],
    ],
  },
];

export const sampleDriveSheetComments: DriveSheetComment[] = [
  {
    id: "sc-1",
    author: "Maya Lin",
    time: "Yesterday",
    cell: "C2",
    text: "Confirm revised forecast.",
    resolved: false,
  },
];

export const sampleDriveSlides: DriveSlideData[] = [
  {
    id: "s-1",
    theme: "paper",
    title: "Q4 Launch Review",
    body: "Mobile Drive viewer and workspace editors",
    notes: "Open with adoption metrics.",
    textIds: { title: "s-1-title", body: "s-1-body", notes: "s-1-notes" },
  },
];

export const sampleDriveSlideLayouts: DriveSlideLayoutOption[] = [
  { id: "TITLE", displayName: "Title slide" },
  { id: "TITLE_AND_BODY", displayName: "Title and body" },
];

export const sampleDriveSlideComments: DriveSlideComment[] = [
  {
    id: "slc-1",
    author: "Devon Park",
    time: "3h ago",
    slideNumber: 1,
    text: "Looks sharp.",
    resolved: false,
  },
];

export const sampleDrivePdfPages: DrivePdfPage[] = [
  { pageNumber: 1, title: "Launch Checklist", body: "1. Verify account sign-in\n2. Confirm offline pins" },
];

export const sampleDriveSearchFilters: DriveSearchFilters = {
  type: null,
  people: null,
  modified: null,
  customStart: "",
  customEnd: "",
};

export const sampleDrivePeople: DrivePersonOption[] = [
  { id: "maya@example.com", name: "Maya Lin", email: "maya@example.com" },
];

export const sampleDriveExportOptions: DriveExportOption[] = [
  { ext: "pdf", label: "PDF Document (.pdf)" },
  { ext: "docx", label: "Microsoft Word (.docx)" },
];

export const sampleDriveUpload: DriveUploadProgress = {
  name: "Launch Checklist.pdf",
  percent: 64,
};
