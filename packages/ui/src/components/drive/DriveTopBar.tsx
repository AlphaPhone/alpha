import type { ReactNode } from "react";
import { ArrowLeft, CheckCircle2, Download, FolderInput, Link2, Menu as MenuIcon, MoreVertical, Pin, RotateCcw, Search, Star, Trash2, UserPlus, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Avatar } from "../Avatar.tsx";
import { Menu, MenuContent, MenuItem, MenuTrigger } from "../Menu.tsx";
import type { DriveAccount } from "./driveTypes.ts";

const iconBtn = cn(
  focusRing,
  "inline-flex size-11 min-w-11 shrink-0 items-center justify-center rounded-full text-drive-fg transition-colors duration-fast ease-standard hover:bg-drive-fg/8 active:bg-drive-fg/12 disabled:pointer-events-none disabled:opacity-40",
);

export type DriveTopBarProps = {
  /** Optional leading control (e.g. Back to Home in the integrated launcher). */
  leading?: ReactNode;
  /** Active Google account shown in the outer 32px avatar button. */
  account: DriveAccount;
  /** Opens the slide-over navigation drawer. */
  onOpenDrawer: () => void;
  /** Opens the full-screen Drive search screen. */
  onOpenSearch?: () => void;
  /** Opens the Google Account Switcher sheet. */
  onOpenAccountSwitcher: () => void;
  /** Placeholder text inside the search pill. */
  searchPlaceholder?: string;
  /** Additional classes for the top bar wrapper. */
  className?: string;
};

/**
 * Material 3 Expressive Google Drive top bar: outer hamburger menu and outer 32px account avatar
 * flanking a 50px "Search in Drive" pill.
 */
export function DriveTopBar({ leading, account, onOpenDrawer, onOpenSearch, onOpenAccountSwitcher, searchPlaceholder = "Search in Drive", className }: DriveTopBarProps) {
  return (
    <header className={cn("flex shrink-0 items-center gap-1.5 bg-drive-bg px-3 pt-[max(--spacing(3),var(--alpha-safe-top))] pb-1.5", className)}>
      {leading}
      <button
        data-alpha-drive-navigation=""
        data-story='spec/app/drive/index.md, "Story: Browse my Google Drive"' data-quint="openDrawer"
        type="button" onClick={onOpenDrawer} aria-label="Open navigation drawer" className={iconBtn}>
        <MenuIcon aria-hidden className="size-5.5" />
      </button>
      <button
        type="button"
        data-alpha-drive-navigation=""
        onClick={onOpenSearch}
        disabled={!onOpenSearch}
        data-story='spec/app/drive/index.md, "Story: Browse my Google Drive"' data-quint="openSearch"
        className={cn(focusRing, "flex h-12.5 min-w-0 flex-1 items-center rounded-full bg-drive-surface px-4 text-left text-prose text-drive-muted transition-colors duration-fast ease-standard hover:bg-drive-surface-high disabled:pointer-events-none disabled:opacity-40")}
      >
        <span className="truncate">{searchPlaceholder}</span>
      </button>
      <button
        type="button"
        onClick={onOpenAccountSwitcher}
        className={cn(focusRing, "inline-flex size-10 shrink-0 items-center justify-center rounded-full")}
      >
        <span className="sr-only">Switch Google account ({account.name})</span>
        <Avatar aria-hidden name={account.name} src={account.avatarUrl} size="sm" className="bg-drive-accent text-drive-on-accent" />
      </button>
    </header>
  );
}

export type DriveSubfolderTopBarProps = {
  /** Folder or drawer section title. */
  title: string;
  /** Navigates back up one folder or closes the drawer destination. */
  onBack: () => void;
  /** Opens search when provided. */
  onOpenSearch?: () => void;
  /** Opens folder overflow options when provided. */
  onOpenMore?: () => void;
  /** Accessible label for the overflow button. */
  moreLabel?: string;
  /** Additional classes for the header. */
  className?: string;
};

/** Standard Material 3 top app bar for subfolders and drawer destinations. */
export function DriveSubfolderTopBar({ title, onBack, onOpenSearch, onOpenMore, moreLabel = "Folder options", className }: DriveSubfolderTopBarProps) {
  return (
    <header className={cn("flex min-h-14 shrink-0 items-center gap-1 bg-drive-bg px-1.5 pt-[max(--spacing(3),var(--alpha-safe-top))] pb-1 text-drive-fg", className)}>
      <button type="button" data-alpha-drive-navigation="" onClick={onBack} aria-label="Back" className={iconBtn}>
        <ArrowLeft aria-hidden className="size-5.5" />
      </button>
      <h2 className="min-w-0 flex-1 truncate pl-1 font-sans text-xl leading-snug font-medium">{title}</h2>
      {onOpenSearch ? (
        <button type="button" data-alpha-drive-navigation="" onClick={onOpenSearch} aria-label="Search in Drive" className={iconBtn}>
          <Search aria-hidden className="size-5" />
        </button>
      ) : null}
      {onOpenMore ? (
        <button type="button" onClick={onOpenMore} aria-label={moreLabel} className={iconBtn}>
          <MoreVertical aria-hidden className="size-5" />
        </button>
      ) : null}
    </header>
  );
}

export type DriveSelectionTopBarProps = {
  /** Number of currently selected items. */
  selectedCount: number;
  /** Whether the selection is active inside Trash. */
  inTrash?: boolean;
  /** Exits multi-select mode. */
  onClose: () => void;
  /** Selects all visible items. */
  onSelectAll?: () => void;
  /** Shares the selected item(s) in standard mode. */
  onShare?: () => void;
  /** Stars the selected items in standard mode. */
  onStar?: () => void;
  /** Moves the selected items in standard mode. */
  onMove?: () => void;
  /** Moves the selected items to Trash in standard mode. */
  onTrash?: () => void;
  /** Downloads the selected items from the overflow menu. */
  onDownload?: () => void;
  /** Pins the selected items offline from the overflow menu. */
  onMakeOffline?: () => void;
  /** Copies link from the overflow menu. */
  onCopyLink?: () => void;
  /** Restores selected Trash items. */
  onRestore?: () => void;
  /** Permanently deletes selected Trash items. */
  onDeleteForever?: () => void;
  /** Additional classes for the header. */
  className?: string;
};

/** Contextual Material 3 top bar for Drive multi-select in normal views and in Trash. */
export function DriveSelectionTopBar({
  selectedCount,
  inTrash = false,
  onClose,
  onSelectAll,
  onShare,
  onStar,
  onMove,
  onTrash,
  onDownload,
  onMakeOffline,
  onCopyLink,
  onRestore,
  onDeleteForever,
  className,
}: DriveSelectionTopBarProps) {
  const hasOverflow = Boolean(onSelectAll || (!inTrash && (onDownload || onMakeOffline || onCopyLink)));
  return (
    <header className={cn("flex min-h-14 shrink-0 items-center gap-0.5 bg-drive-surface px-1.5 pt-[max(--spacing(3),var(--alpha-safe-top))] pb-1 text-drive-fg", className)}>
      <button type="button" data-alpha-drive-navigation="" onClick={onClose} aria-label="Exit selection" className={iconBtn}>
        <X aria-hidden className="size-5.5" />
      </button>
      <h2 className="min-w-0 flex-1 truncate pl-1 font-sans text-date font-medium tabular-nums">{selectedCount}</h2>
      {inTrash ? (
        <>
          {onRestore ? (
            <button type="button" onClick={onRestore} aria-label="Restore selected" className={iconBtn}>
              <RotateCcw aria-hidden className="size-5" />
            </button>
          ) : null}
          {onDeleteForever ? (
            <button type="button" onClick={onDeleteForever} aria-label="Delete forever" className={cn(iconBtn, "text-drive-danger")}>
              <Trash2 aria-hidden className="size-5" />
            </button>
          ) : null}
        </>
      ) : (
        <>
          {onShare ? (
            <button type="button" onClick={onShare} aria-label="Share" className={iconBtn}>
              <UserPlus aria-hidden className="size-5" />
            </button>
          ) : null}
          {onStar ? (
            <button type="button" onClick={onStar} aria-label="Star" className={iconBtn}>
              <Star aria-hidden className="size-5" />
            </button>
          ) : null}
          {onMove ? (
            <button type="button" onClick={onMove} aria-label="Move" className={iconBtn}>
              <FolderInput aria-hidden className="size-5" />
            </button>
          ) : null}
          {onTrash ? (
            <button type="button" onClick={onTrash} aria-label="Move to trash" className={iconBtn}>
              <Trash2 aria-hidden className="size-5" />
            </button>
          ) : null}
        </>
      )}
      {hasOverflow ? (
        <Menu>
          <MenuTrigger asChild>
            <button type="button" aria-label="More selection options" className={iconBtn}>
              <MoreVertical aria-hidden className="size-5" />
            </button>
          </MenuTrigger>
          <MenuContent>
            {onSelectAll ? (
              <MenuItem onSelect={onSelectAll}>
                <CheckCircle2 aria-hidden className="size-4.5" />
                <span>Select all</span>
              </MenuItem>
            ) : null}
            {!inTrash && onDownload ? (
              <MenuItem onSelect={onDownload}>
                <Download aria-hidden className="size-4.5" />
                <span>Download</span>
              </MenuItem>
            ) : null}
            {!inTrash && onMakeOffline ? (
              <MenuItem onSelect={onMakeOffline}>
                <Pin aria-hidden className="size-4.5" />
                <span>Make available offline</span>
              </MenuItem>
            ) : null}
            {!inTrash && onCopyLink ? (
              <MenuItem onSelect={onCopyLink}>
                <Link2 aria-hidden className="size-4.5" />
                <span>Copy link</span>
              </MenuItem>
            ) : null}
          </MenuContent>
        </Menu>
      ) : null}
    </header>
  );
}
