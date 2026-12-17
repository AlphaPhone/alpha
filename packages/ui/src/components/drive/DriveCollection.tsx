import type { ReactNode } from "react";
import { ArrowDown, ArrowUp, Check, ChevronRight, LayoutGrid, List, MoreVertical, Pin, Star, Users, WifiOff } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Avatar } from "../Avatar.tsx";
import { Switch } from "../Switch.tsx";
import { DriveBrandIcon, DriveFilePreviewThumb, DriveFileTypeIcon } from "./DriveIcons.tsx";
import type { DriveAccount, DriveActivityItem, DriveBreadcrumb, DriveItemSummary, DriveSortKey, DriveViewMode } from "./driveTypes.ts";

const SORT_LABELS: Record<DriveSortKey, string> = {
  name: "Name",
  modified: "Last modified",
  modifiedByMe: "Last modified by me",
  openedByMe: "Last opened by me",
  storage: "Storage used",
};

export type DriveSubTabOption<T extends string = string> = {
  /** Tab value. */
  id: T;
  /** Visible tab label. */
  label: string;
};

export type DriveSubTabsProps<T extends string = string> = {
  /** Ordered tab definitions (e.g. Suggested | Activity or My Drive | Shared drives). */
  tabs: readonly DriveSubTabOption<T>[];
  /** Currently active tab identifier. */
  active: T;
  /** Called when a tab is selected. */
  onSelect: (tab: T) => void;
  /** Accessible name for the tablist. */
  ariaLabel?: string;
  /** Additional classes for the tab bar. */
  className?: string;
};

/** Material 3 underline sub-tabs used for Home (Suggested | Activity) and Files (My Drive | Shared drives). */
export function DriveSubTabs<T extends string>({ tabs, active, onSelect, ariaLabel = "Section tabs", className }: DriveSubTabsProps<T>) {
  return (
    <div role="tablist" aria-label={ariaLabel} className={cn("flex shrink-0 items-stretch border-b border-drive-border bg-drive-bg px-2", className)}>
      {tabs.map((tab) => {
        const isActive = tab.id === active;
        return (
          <button
            key={tab.id}
            type="button"
            role="tab"
            data-alpha-drive-navigation=""
            aria-selected={isActive}
            onClick={() => onSelect(tab.id)}
            className={cn(
              focusRing,
              "relative inline-flex min-h-11 flex-1 items-center justify-center px-2 text-sm whitespace-nowrap transition-colors duration-fast ease-standard",
              isActive ? "font-semibold text-drive-accent" : "font-medium text-drive-muted hover:text-drive-fg",
            )}
          >
            <span>{tab.label}</span>
            {isActive ? <span aria-hidden className="absolute inset-x-1/5 bottom-0 h-0.75 rounded-t-sm bg-drive-accent" /> : null}
          </button>
        );
      })}
    </div>
  );
}

export type DriveBreadcrumbsProps = {
  /** Ordered path segments from root to current folder. */
  crumbs: readonly DriveBreadcrumb[];
  /** Called with the clicked breadcrumb depth index. */
  onNavigate: (depth: number) => void;
  /** Additional classes for the breadcrumb strip. */
  className?: string;
};

/** Horizontally scrollable folder breadcrumb bar for nested My Drive and Shared drives navigation. */
export function DriveBreadcrumbs({ crumbs, onNavigate, className }: DriveBreadcrumbsProps) {
  return (
    <nav aria-label="Folder path" className={cn("flex shrink-0 items-center gap-0.5 overflow-x-auto px-4 pt-1.5 pb-0.5", className)}>
      {crumbs.map((crumb, index) => {
        const isLast = index === crumbs.length - 1;
        return (
          <span key={crumb.id} className="inline-flex shrink-0 items-center gap-0.5">
            {index > 0 ? <ChevronRight aria-hidden className="size-3.5 shrink-0 text-drive-muted" /> : null}
            <button
              type="button"
              aria-current={isLast ? "location" : undefined}
              onClick={() => onNavigate(index)}
              className={cn(
                focusRing,
                "rounded-box px-1.5 py-1 text-meta whitespace-nowrap transition-colors duration-fast ease-standard hover:bg-drive-fg/6",
                isLast ? "font-semibold text-drive-fg" : "font-medium text-drive-muted",
              )}
            >
              {crumb.label}
            </button>
          </span>
        );
      })}
    </nav>
  );
}

export type DriveSortViewBarProps = {
  /** Active sort key. */
  sortBy: DriveSortKey;
  /** True for ascending sort direction. */
  sortAsc: boolean;
  /** Current collection layout mode. */
  viewMode: DriveViewMode;
  /** Opens the 5-option sort bottom sheet. */
  onOpenSort: () => void;
  /** Switches between list and grid layouts. */
  onChangeViewMode: (mode: DriveViewMode) => void;
  /** Additional classes for the bar. */
  className?: string;
};

/** Sort selector button paired with the connected Material 3 Expressive segmented List | Grid toggle. */
export function DriveSortViewBar({ sortBy, sortAsc, viewMode, onOpenSort, onChangeViewMode, className }: DriveSortViewBarProps) {
  return (
    <div className={cn("flex shrink-0 items-center justify-between py-1.5 pr-3 pl-4", className)}>
      <button
        type="button"
        data-alpha-drive-navigation=""
        onClick={onOpenSort}
        className={cn(focusRing, "inline-flex min-h-9 items-center gap-1.5 rounded-md pr-2 pl-1 text-meta font-semibold text-drive-muted hover:bg-drive-fg/6")}
      >
        <span>{SORT_LABELS[sortBy]}</span>
        {sortAsc ? <ArrowUp aria-hidden className="size-3.5" /> : <ArrowDown aria-hidden className="size-3.5" />}
      </button>
      <div role="group" aria-label="Layout" className="inline-flex items-center overflow-hidden rounded-full border border-drive-border bg-drive-bg">
        <button
          type="button"
          data-alpha-drive-navigation={viewMode === "list" ? undefined : ""}
          aria-label="List view"
          aria-pressed={viewMode === "list"}
          onClick={() => onChangeViewMode("list")}
          className={cn(
            focusRing,
            "inline-flex h-8 min-w-10 items-center justify-center px-2.5 transition-colors duration-fast ease-standard",
            viewMode === "list" ? "bg-drive-active-pill text-drive-on-active-pill" : "text-drive-muted hover:bg-drive-fg/6",
          )}
        >
          <List aria-hidden className="size-4" />
        </button>
        <button
          type="button"
          data-alpha-drive-navigation={viewMode === "grid" ? undefined : ""}
          aria-label="Grid view"
          aria-pressed={viewMode === "grid"}
          onClick={() => onChangeViewMode("grid")}
          className={cn(
            focusRing,
            "inline-flex h-8 min-w-10 items-center justify-center border-l border-drive-border px-2.5 transition-colors duration-fast ease-standard",
            viewMode === "grid" ? "bg-drive-active-pill text-drive-on-active-pill" : "text-drive-muted hover:bg-drive-fg/6",
          )}
        >
          <LayoutGrid aria-hidden className="size-4" />
        </button>
      </div>
    </div>
  );
}

export type DriveSuggestedFoldersStripProps = {
  /** Compact list of up to six suggested folders shown above suggested files on Home. */
  folders: readonly DriveItemSummary[];
  /** Called when a folder chip is tapped. */
  onOpenFolder: (id: string) => void;
  /** Additional classes for the strip. */
  className?: string;
};

/** Compact horizontal row of suggested folder chips displayed at the top of Home -> Suggested. */
export function DriveSuggestedFoldersStrip({ folders, onOpenFolder, className }: DriveSuggestedFoldersStripProps) {
  if (folders.length === 0) return null;
  return (
    <div className={cn("flex gap-2 overflow-x-auto px-4 pt-2.5 pb-1.5", className)}>
      {folders.slice(0, 6).map((folder) => (
        <button
          key={folder.id}
          type="button"
          onClick={() => onOpenFolder(folder.id)}
          className={cn(
            focusRing,
            "inline-flex h-10.5 shrink-0 items-center gap-2 rounded-lg bg-drive-surface pr-3.5 pl-2.5 text-meta font-medium whitespace-nowrap text-drive-fg transition-colors duration-fast ease-standard hover:bg-drive-surface-high",
          )}
        >
          <DriveFileTypeIcon kind={folder.kind} shared={folder.shared} className="size-4.5" />
          <span>{folder.name}</span>
        </button>
      ))}
    </div>
  );
}

export type DriveFileListProps = {
  /** Items rendered as authentic 56-64px Google Drive list rows. */
  items: readonly DriveItemSummary[];
  /** Whether multi-select mode is active. */
  selecting?: boolean;
  /** Identifiers of currently selected items. */
  selectedIds?: readonly string[];
  /** Displays each item's real-field `reasonLine` instead of standard modified/size metadata. */
  showReasonLine?: boolean;
  /** Marks overflow invocations as coming from Home -> Suggested so "Not a helpful suggestion" can be offered. */
  fromSuggested?: boolean;
  /** Opens a file/folder or toggles selection when `selecting` is true. */
  onItemPress: (item: DriveItemSummary) => void;
  /** Enters multi-select mode when the user requests context menu / long press on an item. */
  onItemLongPress?: (item: DriveItemSummary) => void;
  /** Opens the official overflow action sheet for an item. */
  onOpenActions?: (item: DriveItemSummary, fromSuggested: boolean) => void;
  /** Additional classes for the list container. */
  className?: string;
};

const defaultSubline = (item: DriveItemSummary, showReasonLine: boolean): string => {
  if (item.kind === "sharedDrive") return "";
  if (item.trashed && item.trashedDaysLeft !== undefined) {
    return item.reasonLine || `Deletes forever in ${item.trashedDaysLeft} days`;
  }
  if (showReasonLine && item.reasonLine) return item.reasonLine;
  if (item.kind === "folder") return item.modifiedLabel ? `Modified ${item.modifiedLabel}` : "";
  const parts = [item.modifiedLabel, item.sizeLabel].filter(Boolean);
  return parts.join(" · ");
};

/** Authentic Google Drive list view with status icons, optional image/video thumbnails, selection check circles, and overflow triggers. */
export function DriveFileList({ items, selecting = false, selectedIds = [], showReasonLine = false, fromSuggested = false, onItemPress, onItemLongPress, onOpenActions, className }: DriveFileListProps) {
  return (
    <div className={cn("flex flex-col", className)}>
      {items.map((item) => {
        const selected = selectedIds.includes(item.id);
        const sub = defaultSubline(item, showReasonLine);
        const showThumb = !selecting && (item.kind === "gimage" || item.kind === "gvideo");
        return (
          <div
            key={item.id}
            className={cn(
              "flex min-h-15 items-center gap-3.5 py-1 pr-1 pl-4 transition-colors duration-fast ease-standard",
              selected && "bg-drive-active-pill/55",
              item.offlineUnavailable && "opacity-50",
            )}
          >
            <button
              type="button"
              aria-pressed={selecting ? selected : undefined}
              onClick={() => onItemPress(item)}
              onContextMenu={onItemLongPress ? (event) => { event.preventDefault(); onItemLongPress(item); } : undefined}
              className={cn(focusRing, "flex min-h-13 min-w-0 flex-1 items-center gap-3.5 rounded-md text-left")}
            >
              {selecting ? (
                <span className="inline-flex size-9 shrink-0 items-center justify-center">
                  {selected ? (
                    <span className="inline-flex size-6 items-center justify-center rounded-full bg-drive-accent text-drive-on-accent">
                      <Check aria-hidden className="size-3.5" />
                    </span>
                  ) : (
                    <DriveFileTypeIcon kind={item.kind} shared={item.shared} />
                  )}
                </span>
              ) : showThumb ? (
                <span className="size-9 shrink-0 overflow-hidden rounded-md border border-drive-border">
                  <DriveFilePreviewThumb kind={item.kind} name={item.name} thumbnailUrl={item.thumbnailUrl} />
                </span>
              ) : (
                <span className="inline-flex size-9 shrink-0 items-center justify-center">
                  <DriveFileTypeIcon kind={item.kind} shared={item.shared} />
                </span>
              )}
              <span className="flex min-w-0 flex-1 flex-col gap-0.5">
                <span className="truncate text-base leading-snug font-medium text-drive-fg">{item.name}</span>
                {sub || item.starred || (item.shared && item.kind !== "sharedDrive") || item.offline ? (
                  <span className="flex items-center gap-1.25 overflow-hidden text-xs whitespace-nowrap text-drive-muted">
                    {item.starred ? <Star role="img" aria-label="Starred" className="size-3.25 shrink-0 fill-drive-slide text-drive-slide" /> : null}
                    {item.shared && item.kind !== "sharedDrive" ? <Users role="img" aria-label="Shared" className="size-3.25 shrink-0 text-drive-muted" /> : null}
                    {item.offline ? <Pin role="img" aria-label="Available offline" className="size-3.25 shrink-0 text-drive-muted" /> : null}
                    {sub ? <span className="truncate">{sub}</span> : null}
                  </span>
                ) : null}
              </span>
            </button>
            {!selecting && onOpenActions ? (
              <button
                type="button"
                aria-label={`More actions for ${item.name}`}
                onClick={() => onOpenActions(item, fromSuggested)}
                className={cn(focusRing, "inline-flex size-11 min-w-11 shrink-0 items-center justify-center rounded-full text-drive-muted hover:bg-drive-fg/8")}
              >
                <MoreVertical aria-hidden className="size-4.5" />
              </button>
            ) : null}
          </div>
        );
      })}
    </div>
  );
}

export type DriveFileGridProps = {
  /** Items rendered as 2-column compact folder pills above 2-column 16:10 file preview cards. */
  items: readonly DriveItemSummary[];
  /** Whether multi-select mode is active. */
  selecting?: boolean;
  /** Identifiers of currently selected items. */
  selectedIds?: readonly string[];
  /** Marks overflow invocations as coming from Home -> Suggested. */
  fromSuggested?: boolean;
  /** Opens a file/folder or toggles selection. */
  onItemPress: (item: DriveItemSummary) => void;
  /** Enters multi-select mode on context menu / hold. */
  onItemLongPress?: (item: DriveItemSummary) => void;
  /** Opens the official overflow action sheet for an item. */
  onOpenActions?: (item: DriveItemSummary, fromSuggested: boolean) => void;
  /** Additional classes for the grid container. */
  className?: string;
};

/** Authentic Google Drive 2-column grid with compact folder pills and 16:10 file preview cards. */
export function DriveFileGrid({ items, selecting = false, selectedIds = [], fromSuggested = false, onItemPress, onItemLongPress, onOpenActions, className }: DriveFileGridProps) {
  const folders = items.filter((item) => item.kind === "folder" || item.kind === "sharedDrive");
  const files = items.filter((item) => item.kind !== "folder" && item.kind !== "sharedDrive");

  return (
    <div className={cn("flex flex-col", className)}>
      {folders.length > 0 ? (
        <div className="grid grid-cols-2 gap-2.5 px-4 pt-1 pb-2.5">
          {folders.map((folder) => {
            const selected = selectedIds.includes(folder.id);
            return (
              <div
                key={folder.id}
                className={cn(
                  "flex h-12 items-center gap-2 rounded-lg pr-1 pl-3 transition-colors duration-fast ease-standard",
                  selected ? "bg-drive-active-pill text-drive-on-active-pill" : "bg-drive-surface text-drive-fg",
                )}
              >
                <button
                  type="button"
                  aria-pressed={selecting ? selected : undefined}
                  onClick={() => onItemPress(folder)}
                  onContextMenu={onItemLongPress ? (event) => { event.preventDefault(); onItemLongPress(folder); } : undefined}
                  className={cn(focusRing, "flex h-full min-w-0 flex-1 items-center gap-2 rounded-md text-left")}
                >
                  {selected ? (
                    <span className="inline-flex size-5 shrink-0 items-center justify-center rounded-full bg-drive-accent text-drive-on-accent">
                      <Check aria-hidden className="size-3" />
                    </span>
                  ) : (
                    <DriveFileTypeIcon kind={folder.kind} shared={folder.shared} className="size-5" />
                  )}
                  <span className="truncate text-snippet font-medium">{folder.name}</span>
                </button>
                {!selecting && onOpenActions ? (
                  <button
                    type="button"
                    aria-label={`More actions for ${folder.name}`}
                    onClick={() => onOpenActions(folder, fromSuggested)}
                    className={cn(focusRing, "inline-flex size-9 shrink-0 items-center justify-center rounded-full text-drive-muted hover:bg-drive-fg/8")}
                  >
                    <MoreVertical aria-hidden className="size-4" />
                  </button>
                ) : null}
              </div>
            );
          })}
        </div>
      ) : null}
      {files.length > 0 ? (
        <div className="grid grid-cols-2 gap-2.5 px-4 pt-1 pb-3">
          {files.map((file) => {
            const selected = selectedIds.includes(file.id);
            return (
              <div
                key={file.id}
                className={cn(
                  "flex flex-col overflow-hidden rounded-lg border transition-colors duration-fast ease-standard",
                  selected ? "border-drive-accent bg-drive-active-pill/45" : "border-drive-border bg-drive-surface-low",
                  file.offlineUnavailable && "opacity-50",
                )}
              >
                <div className="flex min-h-10 items-center gap-1.5 py-1 pr-0.5 pl-2.5">
                  <button
                    type="button"
                    aria-pressed={selecting ? selected : undefined}
                    onClick={() => onItemPress(file)}
                    onContextMenu={onItemLongPress ? (event) => { event.preventDefault(); onItemLongPress(file); } : undefined}
                    className={cn(focusRing, "flex min-w-0 flex-1 items-center gap-1.5 rounded-sm text-left")}
                  >
                    {selected ? (
                      <span className="inline-flex size-4.5 shrink-0 items-center justify-center rounded-full bg-drive-accent text-drive-on-accent">
                        <Check aria-hidden className="size-3" />
                      </span>
                    ) : (
                      <DriveFileTypeIcon kind={file.kind} className="size-4.5" />
                    )}
                    <span className="truncate text-meta font-medium text-drive-fg">{file.name}</span>
                  </button>
                  {!selecting && onOpenActions ? (
                    <button
                      type="button"
                      aria-label={`More actions for ${file.name}`}
                      onClick={() => onOpenActions(file, fromSuggested)}
                      className={cn(focusRing, "inline-flex size-8 shrink-0 items-center justify-center rounded-full text-drive-muted hover:bg-drive-fg/8")}
                    >
                      <MoreVertical aria-hidden className="size-3.5" />
                    </button>
                  ) : null}
                </div>
                <button
                  type="button"
                  aria-label={`Open ${file.name}`}
                  onClick={() => onItemPress(file)}
                  onContextMenu={onItemLongPress ? (event) => { event.preventDefault(); onItemLongPress(file); } : undefined}
                  className={cn(focusRing, "block aspect-16/10 w-full px-2 pb-2")}
                >
                  <span className="flex size-full items-center justify-center overflow-hidden rounded-md border border-drive-border bg-drive-bg">
                    <DriveFilePreviewThumb kind={file.kind} name={file.name} thumbnailUrl={file.thumbnailUrl} />
                  </span>
                </button>
              </div>
            );
          })}
        </div>
      ) : null}
    </div>
  );
}

export type DriveActivityFeedProps = {
  /** Activity events (access proposals, comment mentions, shares, and edits). */
  activities: readonly DriveActivityItem[];
  /** Opens the file linked from an activity card. */
  onOpenFile: (fileId: string) => void;
  /** Resolves a pending access proposal with approve or deny. */
  onResolveProposal?: (activity: DriveActivityItem, decision: "approve" | "deny") => void;
  /** Opens the inline reply input on a comment card. */
  onStartReply?: (activityId: string) => void;
  /** Updates the inline reply text for a comment card. */
  onReplyDraftChange?: (activityId: string, text: string) => void;
  /** Submits the inline reply for a comment card. */
  onSendReply?: (activityId: string) => void;
  /** Additional classes for the feed container. */
  className?: string;
};

/** Home -> Activity feed showing access proposal Approve/Deny cards, comment replies, and honest edit/share cards. */
export function DriveActivityFeed({ activities, onOpenFile, onResolveProposal, onStartReply, onReplyDraftChange, onSendReply, className }: DriveActivityFeedProps) {
  return (
    <div className={cn("flex flex-col gap-2.5 px-4 py-3", className)}>
      {activities.map((activity) => {
        const isComment = activity.kind === "comment";
        const isProposal = activity.kind === "accessProposal";
        const targetFileId = activity.fileId;
        return (
          <article key={activity.id} className="flex flex-col gap-2.5 rounded-list-icon border border-drive-border bg-drive-surface-low p-3.5">
            <div className="flex items-center gap-2.5">
              <Avatar name={activity.actorName} src={activity.actorAvatarUrl} size="sm" className="bg-drive-accent text-drive-on-accent" />
              <div className="flex min-w-0 flex-1 flex-col">
                <span className="text-sm leading-row text-drive-fg">
                  <strong className="font-semibold">{activity.actorName}</strong> {activity.actionText}
                </span>
                <span className="text-xs text-drive-muted">{activity.timeLabel}</span>
              </div>
            </div>
            {isComment && activity.quote ? (
              <div className="rounded-option bg-drive-surface px-3 py-2 text-snippet leading-normal text-drive-fg">{activity.quote}</div>
            ) : null}
            {targetFileId && activity.fileName ? (
              <button
                type="button"
                onClick={() => onOpenFile(targetFileId)}
                className={cn(focusRing, "inline-flex max-w-full items-center gap-2 self-start rounded-option border border-drive-border bg-drive-bg px-2.5 py-1.5 text-meta font-medium text-drive-fg")}
              >
                <DriveFileTypeIcon kind={activity.fileKind ?? "other"} className="size-4.5" />
                <span className="truncate">{activity.fileName}</span>
              </button>
            ) : null}
            {isProposal ? (
              <div className="flex items-center justify-end gap-2">
                {activity.proposalStatus === "pending" ? (
                  <>
                    <button
                      type="button"
                      onClick={() => onResolveProposal?.(activity, "deny")}
                      className={cn(focusRing, "min-h-9 rounded-full px-3 text-meta font-semibold text-drive-accent hover:bg-drive-accent/10")}
                    >
                      Deny
                    </button>
                    <button
                      type="button"
                      onClick={() => onResolveProposal?.(activity, "approve")}
                      className={cn(focusRing, "inline-flex min-h-8.5 items-center justify-center rounded-full bg-drive-accent px-4 text-meta font-semibold text-drive-on-accent")}
                    >
                      Approve
                    </button>
                  </>
                ) : (
                  <span className="text-xs text-drive-muted">{activity.proposalStatus === "approved" ? "Approved" : "Denied"}</span>
                )}
              </div>
            ) : isComment && activity.replying ? (
              <form
                onSubmit={(event) => {
                  event.preventDefault();
                  onSendReply?.(activity.id);
                }}
                className="flex gap-1.5"
              >
                <input
                  type="text"
                  aria-label="Write a reply"
                  placeholder="Write a reply"
                  value={activity.replyDraft ?? ""}
                  onChange={(event) => onReplyDraftChange?.(activity.id, event.target.value)}
                  className="min-h-9 min-w-0 flex-1 rounded-md border border-drive-border bg-drive-bg px-3 text-snippet text-drive-fg outline-none focus:border-drive-accent"
                />
                <button
                  type="submit"
                  className={cn(focusRing, "inline-flex min-h-9 items-center justify-center rounded-full bg-drive-accent px-4 text-meta font-semibold text-drive-on-accent")}
                >
                  Send
                </button>
              </form>
            ) : (
              <div className="flex items-center justify-end gap-2">
                {isComment ? (
                  activity.replied ? (
                    <span className="mr-auto text-xs text-drive-muted">Replied</span>
                  ) : (
                    <button
                      type="button"
                      onClick={() => onStartReply?.(activity.id)}
                      className={cn(focusRing, "min-h-9 rounded-full px-3 text-meta font-semibold text-drive-accent hover:bg-drive-accent/10")}
                    >
                      Reply
                    </button>
                  )
                ) : null}
                {targetFileId ? (
                  <button
                    type="button"
                    onClick={() => onOpenFile(targetFileId)}
                    className={cn(focusRing, "inline-flex min-h-8.5 items-center justify-center rounded-full bg-drive-active-pill px-3.5 text-meta font-semibold text-drive-on-active-pill")}
                  >
                    Open
                  </button>
                ) : null}
              </div>
            )}
          </article>
        );
      })}
    </div>
  );
}

export type DriveBannerProps = {
  /** Banner text message. */
  message: string;
  /** Optional leading icon. */
  icon?: ReactNode;
  /** Optional trailing action button label. */
  actionLabel?: string;
  /** Called when the trailing action button is pressed. */
  onAction?: () => void;
  /** Additional classes for the banner. */
  className?: string;
};

/** Contextual Drive notice banner used for Trash 30-day retention, offline mode, and editor conflict refresh. */
export function DriveBanner({ message, icon, actionLabel, onAction, className }: DriveBannerProps) {
  return (
    <div className={cn("mx-4 my-2 flex items-center gap-2.5 rounded-lg bg-drive-surface px-3.5 py-2.5 text-meta leading-detail text-drive-fg", className)}>
      {icon ? <span aria-hidden className="shrink-0 text-drive-muted">{icon}</span> : null}
      <span className="min-w-0 flex-1">{message}</span>
      {actionLabel && onAction ? (
        <button
          type="button"
          onClick={onAction}
          className={cn(focusRing, "min-h-9 shrink-0 rounded-full px-3 text-meta font-semibold whitespace-nowrap text-drive-accent hover:bg-drive-accent/10")}
        >
          {actionLabel}
        </button>
      ) : null}
    </div>
  );
}

export type DriveOfflineBannerProps = {
  /** Optional custom banner text. */
  message?: string;
};

/** Compact banner shown while browsing Drive without network connectivity. */
export function DriveOfflineBanner({ message = "Showing offline-pinned files" }: DriveOfflineBannerProps) {
  return <DriveBanner message={message} icon={<WifiOff className="size-4" />} className="py-2" />;
}

export type DriveEmptyViewProps = {
  /** Leading decorative icon. */
  icon?: ReactNode;
  /** Primary empty state headline. */
  title: string;
  /** Optional supporting line. */
  description?: string;
  /** Optional action button label. */
  actionLabel?: string;
  /** Called when the optional action button is pressed. */
  onAction?: () => void;
  /** Optional secondary action button label. */
  secondaryActionLabel?: string;
  /** Called when the optional secondary action button is pressed. */
  onSecondaryAction?: () => void;
  /** Optional tertiary text action button label. */
  tertiaryActionLabel?: string;
  /** Called when the optional tertiary action button is pressed. */
  onTertiaryAction?: () => void;
  /** Additional classes for the container. */
  className?: string;
};

/** Clean empty or signed-out state view for Drive tabs, folders, and search results. */
export function DriveEmptyView({ icon, title, description, actionLabel, onAction, secondaryActionLabel, onSecondaryAction, tertiaryActionLabel, onTertiaryAction, className }: DriveEmptyViewProps) {
  return (
    <div className={cn("flex flex-1 flex-col items-center justify-center gap-2.5 px-8 py-12 text-center text-drive-muted", className)}>
      {icon ? <span aria-hidden className="flex items-center justify-center [&_svg]:size-10">{icon}</span> : <DriveBrandIcon className="size-10" />}
      <strong className="text-md font-medium text-drive-fg">{title}</strong>
      {description ? <span className="text-snippet leading-normal">{description}</span> : null}
      {(actionLabel && onAction) || (secondaryActionLabel && onSecondaryAction) ? (
        <div className="mt-2 flex flex-wrap items-center justify-center gap-2">
          {actionLabel && onAction ? (
            <button
              type="button"
              onClick={onAction}
              className={cn(focusRing, "inline-flex min-h-10 items-center justify-center rounded-full bg-drive-accent px-5 text-sm font-semibold text-drive-on-accent")}
            >
              {actionLabel}
            </button>
          ) : null}
          {secondaryActionLabel && onSecondaryAction ? (
            <button
              type="button"
              onClick={onSecondaryAction}
              className={cn(focusRing, "inline-flex min-h-10 items-center justify-center rounded-full border border-drive-border bg-drive-surface px-4 text-sm font-medium text-drive-fg hover:bg-drive-fg/6")}
            >
              {secondaryActionLabel}
            </button>
          ) : null}
        </div>
      ) : null}
      {tertiaryActionLabel && onTertiaryAction ? (
        <button
          type="button"
          onClick={onTertiaryAction}
          className={cn(focusRing, "inline-flex min-h-9 items-center justify-center rounded-full px-3 text-sm font-medium text-drive-accent hover:bg-drive-accent/8")}
        >
          {tertiaryActionLabel}
        </button>
      ) : null}
    </div>
  );
}

export type DriveStorageSummaryProps = {
  /** Storage used in gigabytes. */
  usedGb: number;
  /** Total storage quota in gigabytes. */
  totalGb: number;
  /** Additional classes for the block. */
  className?: string;
};

/** Storage quota header block displayed on the Drive Storage screen above largest files. */
export function DriveStorageSummary({ usedGb, totalGb, className }: DriveStorageSummaryProps) {
  const pct = totalGb > 0 ? Math.min(100, Math.max(0, Math.round((usedGb / totalGb) * 100))) : 0;
  return (
    <div className={cn("flex flex-col gap-3 px-4 py-3.5", className)}>
      <div className="text-2xl font-semibold text-drive-fg">
        {usedGb.toFixed(1)} GB{" "}
        <span className="text-base font-normal text-drive-muted">of {totalGb} GB used</span>
      </div>
      <div className="h-2 w-full overflow-hidden rounded-full bg-drive-surface-high">
        <div className="h-full rounded-full bg-drive-accent" style={{ width: `${pct}%` }} />
      </div>
    </div>
  );
}

export type DriveSettingsViewProps = {
  /** Active Google account displayed under Connected Google account. */
  account: DriveAccount;
  /** Whether transfers are restricted to Wi-Fi only. */
  wifiOnly: boolean;
  /** Local offline cache size in megabytes. */
  cacheMb: number;
  /** Toggles Wi-Fi only transfers. */
  onToggleWifiOnly: (next: boolean) => void;
  /** Clears the local offline cache. */
  onClearCache: () => void;
  /** Opens Alpha's connected Google account settings. */
  onOpenAccountSettings: () => void;
};

/** Official Drive Settings destination shown from the navigation drawer. */
export function DriveSettingsView({ account, wifiOnly, cacheMb, onToggleWifiOnly, onClearCache, onOpenAccountSettings }: DriveSettingsViewProps) {
  return (
    <div className="flex flex-col gap-3.5 px-4 py-3.5 text-drive-fg">
      <div className="flex items-center justify-between gap-3 py-1">
        <div className="min-w-0 flex-1">
          <div className="text-base font-medium">Transfer files only over Wi-Fi</div>
          <div className="text-fine text-drive-muted">Uploading and updating files pauses on cellular</div>
        </div>
        <Switch checked={wifiOnly} onCheckedChange={onToggleWifiOnly} aria-label="Transfer files only over Wi-Fi" />
      </div>
      <div className="h-px bg-drive-border" />
      <button type="button" onClick={onClearCache} className={cn(focusRing, "flex min-h-12 w-full items-center rounded-md text-left hover:bg-drive-surface/60")}>
        <div className="min-w-0 flex-1">
          <div className="text-base font-medium">Clear cache</div>
          <div className="text-fine text-drive-muted">{cacheMb} MB cached locally</div>
        </div>
      </button>
      <div className="h-px bg-drive-border" />
      <button type="button" onClick={onOpenAccountSettings} className={cn(focusRing, "flex min-h-12 w-full items-center gap-3 rounded-md text-left hover:bg-drive-surface/60")}>
        <div className="min-w-0 flex-1">
          <div className="text-base font-medium">Connected Google account</div>
          <div className="truncate text-fine text-drive-muted">
            {account.email}
            {account.readOnly ? " · Read-only" : ""}
          </div>
        </div>
        <ChevronRight aria-hidden className="size-4 shrink-0 text-drive-muted" />
      </button>
    </div>
  );
}
