import { useCallback } from "react";
import { Clock, Cloud, Folder, Home, Pin, Plus, ScanLine, Settings, Star, Trash2, Upload, Users, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { DriveBrandIcon, DriveFileTypeIcon } from "./DriveIcons.tsx";
import type { DriveCreateKind, DriveDrawerSection, DriveTab } from "./driveTypes.ts";

export type DriveBottomNavProps = {
  /** Currently active bottom navigation tab. */
  activeTab: DriveTab;
  /** Called when a user selects one of the four Drive tabs. */
  onSelectTab: (tab: DriveTab) => void;
  /** Reserves clearance above the Ask Alpha floating dock when both are visible. */
  clearDock?: boolean;
  /** Additional classes for the nav bar. */
  className?: string;
};

const NAV_ITEMS: readonly { id: DriveTab; label: string; icon: typeof Home }[] = [
  { id: "home", label: "Home", icon: Home },
  { id: "starred", label: "Starred", icon: Star },
  { id: "shared", label: "Shared", icon: Users },
  { id: "files", label: "Files", icon: Folder },
];

/** Official 4-tab Material 3 Google Drive bottom navigation bar with active pill indicator. */
export function DriveBottomNav({ activeTab, onSelectTab, clearDock = false, className }: DriveBottomNavProps) {
  return (
    <nav
      aria-label="Drive tabs"
      className={cn(
        "relative z-20 grid shrink-0 grid-cols-4 items-center bg-drive-surface",
        clearDock
          ? "h-[calc(--spacing(17)+var(--alpha-dock-overlap,0px)+var(--alpha-safe-bottom))] pb-[calc(var(--alpha-dock-overlap,0px)+var(--alpha-safe-bottom))]"
          : "h-[calc(--spacing(17)+var(--alpha-safe-bottom))] pb-(--alpha-safe-bottom)",
        className,
      )}
    >
      {NAV_ITEMS.map(({ id, label, icon: Icon }) => {
        const active = activeTab === id;
        return (
          <button
            key={id}
            type="button"
            aria-current={active ? "page" : undefined}
            data-alpha-drive-navigation=""
            onClick={() => onSelectTab(id)}
            className={cn(focusRing, "flex h-full flex-col items-center justify-center gap-1 text-drive-muted")}
          >
            <span
              className={cn(
                "inline-flex h-8 w-16 items-center justify-center rounded-full transition-colors duration-fast ease-standard",
                active ? "bg-drive-active-pill text-drive-on-active-pill" : "text-drive-muted",
              )}
            >
              <Icon aria-hidden className={cn("size-5", active && "fill-current")} />
            </span>
            <span className={cn("text-xs leading-none", active ? "font-bold text-drive-fg" : "font-medium text-drive-muted")}>{label}</span>
          </button>
        );
      })}
    </nav>
  );
}

export type DriveCreateFabProps = {
  /** Whether the M3 Expressive vertical tonal pill menu is expanded. */
  open: boolean;
  /** Toggles the create menu open or closed. */
  onOpenChange: (open: boolean) => void;
  /** Called when one of the six creation options is chosen. */
  onSelect: (kind: DriveCreateKind) => void;
  /** Shifts the resting FAB upward to clear the Ask Alpha floating dock when active. */
  clearDock?: boolean;
  /** Additional classes for positioning the FAB button. */
  className?: string;
};

const CREATE_OPTIONS: readonly { kind: DriveCreateKind; label: string }[] = [
  { kind: "folder", label: "Folder" },
  { kind: "upload", label: "Upload" },
  { kind: "scan", label: "Scan" },
  { kind: "gdoc", label: "Google Docs" },
  { kind: "gsheet", label: "Google Sheets" },
  { kind: "gslide", label: "Google Slides" },
];

const createIcon = (kind: DriveCreateKind) => {
  if (kind === "upload") return <Upload aria-hidden className="size-5 shrink-0" />;
  if (kind === "scan") return <ScanLine aria-hidden className="size-5 shrink-0" />;
  return <DriveFileTypeIcon kind={kind} className="size-5" />;
};

/**
 * Material 3 Expressive morphing `+` / `×` FAB and vertical stack of right-aligned tonal pills
 * (Folder, Upload, Scan, Google Docs, Google Sheets, Google Slides).
 */
export function DriveCreateFab({ open, onOpenChange, onSelect, clearDock = false, className }: DriveCreateFabProps) {
  const focusPanel = useCallback((node: HTMLDivElement | null) => {
    node?.focus();
  }, []);

  if (!open) {
    return (
      <button
        type="button"
        data-alpha-drive-navigation=""
        aria-label="Create new"
        aria-expanded={false}
        onClick={() => onOpenChange(true)}
        className={cn(
          focusRing,
          "absolute right-4 z-20 inline-flex size-14 items-center justify-center rounded-xl bg-drive-active-pill text-drive-on-active-pill shadow-md transition-transform duration-fast ease-standard active:scale-95 dark:shadow-md-dark",
          clearDock
            ? "bottom-[calc(--spacing(21)+var(--alpha-dock-overlap,0px)+var(--alpha-safe-bottom))]"
            : "bottom-[calc(--spacing(21)+var(--alpha-safe-bottom))]",
          className,
        )}
      >
        <Plus aria-hidden className="size-6" />
      </button>
    );
  }

  return (
    <div
      ref={focusPanel}
      tabIndex={-1}
      role="presentation"
      data-alpha-covers-assistant=""
      onClick={() => onOpenChange(false)}
      onKeyDown={(event) => {
        if (event.key === "Escape") {
          event.stopPropagation();
          onOpenChange(false);
        }
      }}
      className={cn(
        "absolute inset-0 z-dialog flex flex-col items-end justify-end gap-2.5 bg-foreground/35 px-4 outline-none dark:bg-background/60",
        clearDock
          ? "pb-[calc(--spacing(21)+var(--alpha-dock-overlap,0px)+var(--alpha-safe-bottom))]"
          : "pb-[calc(--spacing(21)+var(--alpha-safe-bottom))]",
      )}
    >
      <div
        role="menu"
        aria-label="Create new"
        onClick={(event) => event.stopPropagation()}
        className="flex flex-col items-end gap-2"
      >
        {CREATE_OPTIONS.map(({ kind, label }) => (
          <button
            key={kind}
            type="button"
            role="menuitem"
            onClick={() => onSelect(kind)}
            className={cn(
              focusRing,
              "inline-flex min-h-12 items-center gap-3 rounded-full bg-drive-active-pill pr-5 pl-4 text-subject font-semibold whitespace-nowrap text-drive-on-active-pill shadow-md transition-colors duration-fast ease-standard hover:bg-drive-active-pill/90 dark:shadow-md-dark",
            )}
          >
            {createIcon(kind)}
            <span>{label}</span>
          </button>
        ))}
      </div>
      <button
        type="button"
        data-alpha-drive-navigation=""
        aria-label="Close create menu"
        onClick={(event) => {
          event.stopPropagation();
          onOpenChange(false);
        }}
        className={cn(
          focusRing,
          "inline-flex size-14 items-center justify-center rounded-full bg-drive-accent text-drive-on-accent shadow-md dark:shadow-md-dark",
        )}
      >
        <X aria-hidden className="size-6" />
      </button>
    </div>
  );
}

export type DriveNavigationDrawerProps = {
  /** Whether the slide-over drawer is open. */
  open: boolean;
  /** Currently active drawer section, if any. */
  activeSection: DriveDrawerSection | null;
  /** Storage used in gigabytes. */
  storageUsedGb: number;
  /** Total storage quota in gigabytes. */
  storageTotalGb: number;
  /** Closes the drawer. */
  onClose: () => void;
  /** Navigates to one of the official drawer sections (Recent, Offline, Trash, Settings, Storage). */
  onSelectSection: (section: DriveDrawerSection) => void;
};

const DRAWER_LINKS: readonly { id: Exclude<DriveDrawerSection, "storage">; label: string; icon: typeof Clock }[] = [
  { id: "recent", label: "Recent", icon: Clock },
  { id: "offline", label: "Offline", icon: Pin },
  { id: "trash", label: "Trash", icon: Trash2 },
  { id: "settings", label: "Settings", icon: Settings },
];

/** Official Google Drive slide-over navigation drawer (Recent, Offline, Trash, Settings, and Storage meter). */
export function DriveNavigationDrawer({ open, activeSection, storageUsedGb, storageTotalGb, onClose, onSelectSection }: DriveNavigationDrawerProps) {
  const focusDrawer = useCallback((node: HTMLElement | null) => {
    node?.focus();
  }, []);

  if (!open) return null;
  const pct = storageTotalGb > 0 ? Math.min(100, Math.max(0, Math.round((storageUsedGb / storageTotalGb) * 100))) : 0;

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
      className="absolute inset-0 z-dialog flex bg-foreground/35 dark:bg-background/60"
    >
      <nav
        ref={focusDrawer}
        tabIndex={-1}
        aria-label="Drive navigation"
        onClick={(event) => event.stopPropagation()}
        className="flex h-full w-4/5 max-w-78 flex-col overflow-y-auto rounded-r-xl bg-drive-bg px-3 pt-[max(--spacing(4),var(--alpha-safe-top))] pb-[calc(--spacing(5)+var(--alpha-dock-overlap,0px)+var(--alpha-safe-bottom))] text-drive-fg shadow-lg outline-none dark:shadow-md-dark"
      >
        <div className="mb-2 flex items-center gap-2.5 border-b border-drive-border px-3 pt-2 pb-3.5">
          <DriveBrandIcon className="size-6.5" />
          <span className="text-lead font-medium tracking-tight">Google Drive</span>
        </div>
        <div className="flex flex-col gap-0.5">
          {DRAWER_LINKS.map(({ id, label, icon: Icon }) => {
            const active = activeSection === id;
            return (
              <button
                key={id}
                type="button"
                aria-current={active ? "page" : undefined}
                data-alpha-drive-navigation=""
                data-consequence={id === "trash" ? "none" : undefined}
                onClick={() => onSelectSection(id)}
                className={cn(
                  focusRing,
                  "flex min-h-12 w-full items-center gap-3.5 rounded-full px-4 text-left text-subject transition-colors duration-fast ease-standard",
                  active ? "bg-drive-active-pill font-semibold text-drive-on-active-pill" : "font-medium text-drive-fg hover:bg-drive-fg/6",
                )}
              >
                <Icon aria-hidden className="size-5 shrink-0" />
                <span>{label}</span>
              </button>
            );
          })}
        </div>
        <div className="my-2.5 h-px bg-drive-border" />
        <button
          type="button"
          data-alpha-drive-navigation=""
          data-screen-label="Storage"
          aria-current={activeSection === "storage" ? "page" : undefined}
          onClick={() => onSelectSection("storage")}
          className={cn(
            focusRing,
            "flex w-full flex-col gap-2 rounded-lg px-4 py-2.5 text-left transition-colors duration-fast ease-standard hover:bg-drive-fg/5",
            activeSection === "storage" && "bg-drive-active-pill/45",
          )}
        >
          <span className="flex items-center gap-3.5 text-subject font-medium">
            <Cloud aria-hidden className="size-5 shrink-0" />
            <span>Storage</span>
          </span>
          <div className="h-1.5 w-full overflow-hidden rounded-full bg-drive-surface-high">
            <div className="h-full rounded-full bg-drive-accent" style={{ width: `${pct}%` }} />
          </div>
          <span className="text-fine text-drive-muted">
            {storageUsedGb.toFixed(1)} GB of {storageTotalGb} GB used
          </span>
        </button>
      </nav>
    </div>
  );
}
