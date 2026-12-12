import { type ReactNode, useCallback } from "react";
import { ArrowDown, ArrowUp, Copy, Download, EyeOff, FolderInput, FolderSymlink, Info, Link2, Pencil, Pin, Printer, RotateCcw, Share2, Star, Trash2, UserPlus, Users, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Avatar } from "../Avatar.tsx";
import { Switch } from "../Switch.tsx";
import { DriveFileTypeIcon } from "./DriveIcons.tsx";
import type { DriveAccount, DriveExportOption, DriveItemSummary, DriveSortKey } from "./driveTypes.ts";

const sheetRow = cn(
  focusRing,
  "flex min-h-12 w-full items-center gap-4 px-5 text-left text-base text-drive-fg transition-colors duration-fast ease-standard hover:bg-drive-surface",
);

type SheetShellProps = {
  open: boolean;
  ariaLabel: string;
  onClose: () => void;
  children: ReactNode;
};

function DriveBottomSheetFrame({ open, ariaLabel, onClose, children }: SheetShellProps) {
  const focusDialog = useCallback((node: HTMLDivElement | null) => {
    node?.focus();
  }, []);

  if (!open) return null;
  return (
    <div
      role="presentation"
      data-alpha-covers-assistant=""
      onClick={onClose}
      onKeyDown={(event) => {
        if (event.key === "Escape") {
          event.stopPropagation();
          onClose();
        }
      }}
      className="absolute inset-0 z-dialog flex flex-col justify-end bg-foreground/35 dark:bg-background/60"
    >
      <div
        ref={focusDialog}
        tabIndex={-1}
        role="dialog"
        aria-modal="true"
        aria-label={ariaLabel}
        onClick={(event) => event.stopPropagation()}
        className="flex max-h-5/6 flex-col overflow-y-auto rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] text-drive-fg shadow-lift outline-none dark:shadow-lift-dark"
      >
        <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 shrink-0 rounded-full bg-drive-border" />
        {children}
      </div>
    </div>
  );
}

const KIND_LABELS: Record<DriveItemSummary["kind"], string> = {
  folder: "Google Drive folder",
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
  other: "File",
};

export type DriveOverflowSheetProps = {
  /** Item whose actions are displayed, or null when closed. */
  item: DriveItemSummary | null;
  /** True when opened from Home -> Suggested so "Not a helpful suggestion" is shown. */
  fromSuggested?: boolean;
  /** Closes the overflow sheet. */
  onClose: () => void;
  /** Opens Share screen. */
  onShare?: (item: DriveItemSummary) => void;
  /** Opens Manage access screen. */
  onManageAccess?: (item: DriveItemSummary) => void;
  /** Toggles Starred state. */
  onToggleStar?: (item: DriveItemSummary) => void;
  /** Toggles Make available offline switch. */
  onToggleOffline?: (item: DriveItemSummary, next: boolean) => void;
  /** Copies share link to clipboard. */
  onCopyLink?: (item: DriveItemSummary) => void;
  /** Duplicates the file. */
  onMakeCopy?: (item: DriveItemSummary) => void;
  /** Opens system share / send a copy sheet. */
  onSendCopy?: (item: DriveItemSummary) => void;
  /** Downloads a binary file or opens Export / Save as for Workspace files. */
  onDownloadOrExport?: (item: DriveItemSummary) => void;
  /** Opens Rename dialog. */
  onRename?: (item: DriveItemSummary) => void;
  /** Opens Add shortcut to Drive picker. */
  onAddShortcut?: (item: DriveItemSummary) => void;
  /** Opens Move folder picker. */
  onMove?: (item: DriveItemSummary) => void;
  /** Opens Details & activity page. */
  onOpenDetails?: (item: DriveItemSummary) => void;
  /** Triggers print flow. */
  onPrint?: (item: DriveItemSummary) => void;
  /** Dismisses an item from Home -> Suggested. */
  onDismissSuggested?: (item: DriveItemSummary) => void;
  /** Moves the item to Trash. */
  onMoveToTrash?: (item: DriveItemSummary) => void;
  /** Restores a trashed item. */
  onRestore?: (item: DriveItemSummary) => void;
  /** Requests permanent deletion of a trashed item. */
  onDeleteForever?: (item: DriveItemSummary) => void;
};

/**
 * Official Google Drive overflow action sheet with exact action order, trailing M3 offline switch,
 * "Move to trash", and dedicated Trash actions (Restore / Delete forever).
 */
export function DriveOverflowSheet({
  item,
  fromSuggested = false,
  onClose,
  onShare,
  onManageAccess,
  onToggleStar,
  onToggleOffline,
  onCopyLink,
  onMakeCopy,
  onSendCopy,
  onDownloadOrExport,
  onRename,
  onAddShortcut,
  onMove,
  onOpenDetails,
  onPrint,
  onDismissSuggested,
  onMoveToTrash,
  onRestore,
  onDeleteForever,
}: DriveOverflowSheetProps) {
  if (!item) return null;
  const isFolder = item.kind === "folder" || item.kind === "sharedDrive";
  const isWorkspace = item.kind === "gdoc" || item.kind === "gsheet" || item.kind === "gslide";

  if (item.trashed) {
    return (
      <DriveBottomSheetFrame open ariaLabel={`Trash actions for ${item.name}`} onClose={onClose}>
        <div className="mb-1 flex items-center gap-3 border-b border-drive-border px-5 pt-1 pb-3">
          <DriveFileTypeIcon kind={item.kind} shared={item.shared} />
          <div className="min-w-0 flex-1">
            <div className="truncate text-prose font-semibold">{item.name}</div>
            <div className="text-xs text-drive-muted">Deletes forever in {item.trashedDaysLeft ?? 30} days</div>
          </div>
        </div>
        {onRestore ? (
          <button type="button" onClick={() => onRestore(item)} className={sheetRow}>
            <RotateCcw aria-hidden className="size-5 shrink-0 text-drive-muted" />
            <span>Restore</span>
          </button>
        ) : null}
        {onDeleteForever ? (
          <button type="button" onClick={() => onDeleteForever(item)} className={cn(sheetRow, "text-drive-danger")}>
            <Trash2 aria-hidden className="size-5 shrink-0" />
            <span>Delete forever</span>
          </button>
        ) : null}
      </DriveBottomSheetFrame>
    );
  }

  return (
    <DriveBottomSheetFrame open ariaLabel={`Actions for ${item.name}`} onClose={onClose}>
      <div className="mb-1 flex items-center gap-3 border-b border-drive-border px-5 pt-1 pb-3">
        <DriveFileTypeIcon kind={item.kind} shared={item.shared} />
        <div className="min-w-0 flex-1">
          <div className="truncate text-prose font-semibold">{item.name}</div>
          <div className="text-xs text-drive-muted">
            {KIND_LABELS[item.kind]}
            {item.sizeLabel ? ` · ${item.sizeLabel}` : ""}
          </div>
        </div>
      </div>
      {onShare ? (
        <button type="button" onClick={() => onShare(item)} className={sheetRow}>
          <UserPlus aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>Share</span>
        </button>
      ) : null}
      {onManageAccess ? (
        <button type="button" onClick={() => onManageAccess(item)} className={sheetRow}>
          <Users aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>Manage access</span>
        </button>
      ) : null}
      {onToggleStar ? (
        <button type="button" onClick={() => onToggleStar(item)} className={sheetRow}>
          <Star aria-hidden className={cn("size-5 shrink-0", item.starred ? "fill-drive-slide text-drive-slide" : "text-drive-muted")} />
          <span>{item.starred ? "Remove from Starred" : "Add to Starred"}</span>
        </button>
      ) : null}
      {!isFolder && onToggleOffline ? (
        <label
          htmlFor="drive-overflow-offline-switch"
          className="flex min-h-12 w-full cursor-pointer items-center gap-4 px-5 text-base text-drive-fg hover:bg-drive-surface"
        >
          <Pin aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span className="flex-1">Make available offline</span>
          <Switch id="drive-overflow-offline-switch" checked={Boolean(item.offline)} onCheckedChange={(next) => onToggleOffline(item, next)} aria-label="Make available offline" />
        </label>
      ) : null}
      {onCopyLink ? (
        <button type="button" onClick={() => onCopyLink(item)} className={sheetRow}>
          <Link2 aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>Copy link</span>
        </button>
      ) : null}
      {!isFolder && onMakeCopy ? (
        <button type="button" onClick={() => onMakeCopy(item)} className={sheetRow}>
          <Copy aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>Make a copy</span>
        </button>
      ) : null}
      {!isFolder && onSendCopy ? (
        <button type="button" onClick={() => onSendCopy(item)} className={sheetRow}>
          <Share2 aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>Send a copy</span>
        </button>
      ) : null}
      {!isFolder && onDownloadOrExport ? (
        <button type="button" onClick={() => onDownloadOrExport(item)} className={sheetRow}>
          <Download aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>{isWorkspace ? "Export / Save as" : "Download"}</span>
        </button>
      ) : null}
      {onRename ? (
        <button type="button" onClick={() => onRename(item)} className={sheetRow}>
          <Pencil aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>Rename</span>
        </button>
      ) : null}
      {onAddShortcut ? (
        <button type="button" onClick={() => onAddShortcut(item)} className={sheetRow}>
          <FolderSymlink aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>Add shortcut to Drive</span>
        </button>
      ) : null}
      {onMove ? (
        <button type="button" onClick={() => onMove(item)} className={sheetRow}>
          <FolderInput aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>Move</span>
        </button>
      ) : null}
      {onOpenDetails ? (
        <button type="button" onClick={() => onOpenDetails(item)} className={sheetRow}>
          <Info aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>Details &amp; activity</span>
        </button>
      ) : null}
      {!isFolder && onPrint ? (
        <button type="button" onClick={() => onPrint(item)} className={sheetRow}>
          <Printer aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>Print</span>
        </button>
      ) : null}
      {fromSuggested && onDismissSuggested ? (
        <button type="button" onClick={() => onDismissSuggested(item)} className={sheetRow}>
          <EyeOff aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>Not a helpful suggestion</span>
        </button>
      ) : null}
      {onMoveToTrash ? (
        <button type="button" onClick={() => onMoveToTrash(item)} className={cn(sheetRow, "text-drive-danger")}>
          <Trash2 aria-hidden className="size-5 shrink-0" />
          <span>Move to trash</span>
        </button>
      ) : null}
    </DriveBottomSheetFrame>
  );
}

const SORT_OPTIONS: readonly { key: DriveSortKey; label: string }[] = [
  { key: "name", label: "Name" },
  { key: "modified", label: "Last modified" },
  { key: "modifiedByMe", label: "Last modified by me" },
  { key: "openedByMe", label: "Last opened by me" },
  { key: "storage", label: "Storage used" },
];

export type DriveSortSheetProps = {
  /** Whether the sort sheet is open. */
  open: boolean;
  /** Currently selected sort key. */
  sortBy: DriveSortKey;
  /** True for ascending sort direction. */
  sortAsc: boolean;
  /** Closes the sort sheet. */
  onClose: () => void;
  /** Called when a sort option is selected. */
  onSelectSort: (key: DriveSortKey) => void;
};

/** 5-option official Google Drive sort bottom sheet. */
export function DriveSortSheet({ open, sortBy, sortAsc, onClose, onSelectSort }: DriveSortSheetProps) {
  return (
    <DriveBottomSheetFrame open={open} ariaLabel="Sort by" onClose={onClose}>
      <h2 className="px-5 pt-1 pb-3 text-center text-md font-semibold">Sort by</h2>
      {SORT_OPTIONS.map(({ key, label }) => {
        const active = sortBy === key;
        return (
          <button
            key={key}
            type="button"
            onClick={() => onSelectSort(key)}
            className={cn(sheetRow, active && "bg-drive-active-pill/45 font-semibold text-drive-accent")}
          >
            <span className="inline-flex w-5 shrink-0 justify-center">
              {active ? (sortAsc ? <ArrowUp aria-hidden className="size-4.5" /> : <ArrowDown aria-hidden className="size-4.5" />) : null}
            </span>
            <span>{label}</span>
          </button>
        );
      })}
    </DriveBottomSheetFrame>
  );
}

export type DriveAccountSwitcherSheetProps = {
  /** Whether the account switcher sheet is open. */
  open: boolean;
  /** Connected Google accounts. */
  accounts: readonly DriveAccount[];
  /** Currently active account identifier. */
  activeAccountId: string;
  /** Closes the sheet. */
  onClose: () => void;
  /** Switches the active Drive account. */
  onSelectAccount: (accountId: string) => void;
  /** Opens Google account management in Alpha Settings. */
  onManageAccount: () => void;
  /** Starts adding another Google account. */
  onAddAnotherAccount: () => void;
};

/**
 * Official Google Account Switcher sheet: top-left `×` close, active account card with "Manage account" pill,
 * "Read-only" badge strictly on limited grants, other connected accounts, and "Add another account".
 */
export function DriveAccountSwitcherSheet({
  open,
  accounts,
  activeAccountId,
  onClose,
  onSelectAccount,
  onManageAccount,
  onAddAnotherAccount,
}: DriveAccountSwitcherSheetProps) {
  if (!open) return null;
  const active = accounts.find((account) => account.id === activeAccountId) ?? accounts[0];
  if (!active) return null;
  const others = accounts.filter((account) => account.id !== active.id);

  return (
    <DriveBottomSheetFrame open ariaLabel="Accounts" onClose={onClose}>
      <div className="flex items-center px-3 pt-1 pb-2">
        <button
          type="button"
          onClick={onClose}
          aria-label="Close accounts"
          className={cn(focusRing, "inline-flex size-11 items-center justify-center rounded-full text-drive-fg hover:bg-drive-fg/8")}
        >
          <X aria-hidden className="size-5" />
        </button>
        <span className="flex-1 pr-11 text-center text-base font-semibold">Google</span>
      </div>
      <div className="mx-4 mt-1 mb-2 flex flex-col gap-3 rounded-tile bg-drive-surface p-4">
        <div className="flex items-center gap-3">
          <Avatar name={active.name} src={active.avatarUrl} size="md" className="bg-drive-accent text-drive-on-accent" />
          <div className="min-w-0 flex-1">
            <div className="truncate text-base font-semibold">{active.name}</div>
            <div className="truncate text-fine text-drive-muted">{active.email}</div>
          </div>
          {active.readOnly ? <span className="rounded-full bg-drive-surface-high px-2 py-0.5 text-2xs font-semibold text-drive-muted">Read-only</span> : null}
        </div>
        <button
          type="button"
          onClick={onManageAccount}
          className={cn(focusRing, "inline-flex min-h-9 items-center justify-center self-start rounded-full border border-drive-border bg-drive-bg px-4 text-meta font-semibold text-drive-fg hover:bg-drive-surface-low")}
        >
          Manage account
        </button>
      </div>
      {others.map((account) => (
        <button
          key={account.id}
          type="button"
          onClick={() => onSelectAccount(account.id)}
          className={cn(sheetRow, "min-h-14.5 gap-3")}
        >
          <Avatar name={account.name} src={account.avatarUrl} size="sm" className="bg-drive-accent text-drive-on-accent" />
          <span className="flex min-w-0 flex-1 flex-col">
            <span className="truncate text-sm font-medium text-drive-fg">{account.name}</span>
            <span className="truncate text-xs text-drive-muted">{account.email}</span>
          </span>
          {account.readOnly ? <span className="rounded-full bg-drive-surface-high px-2 py-0.5 text-2xs font-semibold text-drive-muted">Read-only</span> : null}
        </button>
      ))}
      <button type="button" onClick={onAddAnotherAccount} className={sheetRow}>
        <UserPlus aria-hidden className="size-5 shrink-0 text-drive-muted" />
        <span>Add another account</span>
      </button>
    </DriveBottomSheetFrame>
  );
}

export type DriveExportSheetProps = {
  /** Whether the Save as export sheet is open. */
  open: boolean;
  /** Export format options appropriate for the active Workspace document. */
  options: readonly DriveExportOption[];
  /** Closes the export sheet. */
  onClose: () => void;
  /** Called with the chosen export extension. */
  onSelectFormat: (ext: string) => void;
};

/** Save as / Export bottom sheet for Google Docs, Sheets, and Slides. */
export function DriveExportSheet({ open, options, onClose, onSelectFormat }: DriveExportSheetProps) {
  return (
    <DriveBottomSheetFrame open={open} ariaLabel="Export file" onClose={onClose}>
      <h2 className="px-5 pt-1 pb-3 text-center text-md font-semibold">Save as</h2>
      {options.map((option) => (
        <button key={option.ext} type="button" onClick={() => onSelectFormat(option.ext)} className={sheetRow}>
          <Download aria-hidden className="size-5 shrink-0 text-drive-muted" />
          <span>{option.label}</span>
        </button>
      ))}
    </DriveBottomSheetFrame>
  );
}
