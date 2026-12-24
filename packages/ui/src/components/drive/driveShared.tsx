import { ArrowLeft, ChevronDown, ChevronUp, Download, Info, MessageSquareText, MoreVertical, Plus, RefreshCw, X } from "lucide-react";
import { type ReactNode, useCallback } from "react";
import { cn, focusRing } from "../../lib/cn.ts";
import { DriveBanner } from "./DriveCollection.tsx";

/** Standard circular icon button style for Drive editor and viewer top bars. */
export const driveBarBtn = cn(
  focusRing,
  "inline-flex size-9.5 min-w-9.5 shrink-0 items-center justify-center rounded-full text-drive-fg hover:bg-drive-fg/8 disabled:pointer-events-none disabled:opacity-40",
);

/** Standard square formatting button style for Drive Docs and Sheets editors. */
export const driveFmtBtn = cn(
  focusRing,
  "inline-flex size-9.5 min-w-9.5 shrink-0 items-center justify-center rounded-md text-drive-fg hover:bg-drive-fg/8",
);

/** Standard full-width menu row style inside Drive bottom sheets. */
export const driveSheetRow = cn(
  focusRing,
  "flex min-h-12 w-full items-center gap-4 px-5 text-left text-base text-drive-fg hover:bg-drive-surface",
);

function scrollToMatch(mark: HTMLElement | null) {
  mark?.scrollIntoView({ block: "center" });
}

/** Highlights every case-insensitive match of `query` in `text` with a Drive mark span; the one numbered `current` from zero is marked as such and scrolled into view. */
export function renderHighlightedText(text: string, query: string, current?: number): ReactNode {
  const trimmed = query.trim();
  if (!trimmed) return text;
  const escaped = trimmed.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const segments: { key: string; part: string; hit: boolean }[] = [];
  let cursor = 0;
  for (const part of text.split(new RegExp(`(${escaped})`, "gi"))) {
    segments.push({ key: `${cursor}:${part.length}`, part, hit: part.toLowerCase() === trimmed.toLowerCase() });
    cursor += part.length;
  }
  const currentHit = current === undefined ? undefined : segments.filter((segment) => segment.hit)[current];
  return segments.map((segment) =>
    segment.hit ? (
      <mark
        key={segment.key}
        ref={segment === currentHit ? scrollToMatch : undefined}
        aria-current={segment === currentHit ? "true" : undefined}
        className={cn("rounded-clip bg-drive-mark-bg px-0.5 text-drive-mark-fg", segment === currentHit && "outline-2 outline-drive-accent")}
      >
        {segment.part}
      </mark>
    ) : (
      segment.part
    ),
  );
}

/** Accessible modal bottom sheet shared across Drive editors, search filters, and detail views. */
function DriveBottomSheet({
  label,
  title,
  scrollable = false,
  coversAssistant = false,
  sheetClassName,
  onClose,
  children,
}: {
  label: string;
  title?: string;
  scrollable?: boolean;
  coversAssistant?: boolean;
  sheetClassName?: string;
  onClose: () => void;
  children: ReactNode;
}) {
  const focusDialog = useCallback((node: HTMLDivElement | null) => {
    node?.focus();
  }, []);

  return (
    <div
      role="presentation"
      data-alpha-covers-assistant={coversAssistant ? "" : undefined}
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
        aria-label={label}
        onClick={(event) => event.stopPropagation()}
        className={cn(
          "flex flex-col rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] text-drive-fg shadow-lift outline-none dark:shadow-lift-dark",
          scrollable && "max-h-5/6 overflow-y-auto",
          sheetClassName,
        )}
      >
        <div aria-hidden className={cn("mx-auto mb-2.5 h-1 w-9 rounded-full bg-drive-border", scrollable && "shrink-0")} />
        {title ? <h2 className="px-5 pt-1 pb-3 text-center text-md font-semibold">{title}</h2> : null}
        {children}
      </div>
    </div>
  );
}

/** Shared comment entry form used inside Docs, Sheets, and Slides comment sheets. */
function DriveCommentComposer({
  ariaLabel,
  placeholder,
  value,
  onChange,
  onSubmit,
}: {
  ariaLabel: string;
  placeholder: string;
  value: string;
  onChange: (value: string) => void;
  onSubmit: () => void;
}) {
  return (
    <form onSubmit={(event) => { event.preventDefault(); onSubmit(); }} className="flex gap-2">
      <input
        type="text"
        aria-label={ariaLabel}
        placeholder={placeholder}
        value={value}
        onChange={(event) => onChange(event.target.value)}
        className="min-h-10 min-w-0 flex-1 rounded-md border border-drive-border bg-transparent px-3 text-sm outline-none focus:border-drive-accent"
      />
      <button type="submit" className={cn(focusRing, "inline-flex min-h-10 items-center justify-center rounded-full bg-drive-accent px-4 text-sm font-semibold text-drive-on-accent")}>
        Post
      </button>
    </form>
  );
}

/** Shared comment list card header with resolve/reopen toggle. */
function DriveCommentCard({
  header,
  quote,
  text,
  resolved,
  onToggleResolve,
  children,
}: {
  header: ReactNode;
  quote?: string;
  text: string;
  resolved: boolean;
  onToggleResolve: () => void;
  children?: ReactNode;
}) {
  return (
    <div className="flex flex-col gap-1.5 rounded-list-icon border border-drive-border bg-drive-surface-low p-3">
      <div className="flex items-center justify-between gap-2">
        <span className="text-snippet font-semibold">{header}</span>
        <button type="button" onClick={onToggleResolve} className={cn(focusRing, "min-h-8 rounded-full px-2.5 text-meta font-semibold text-drive-accent")}>
          {resolved ? "Reopen" : "Resolve"}
        </button>
      </div>
      {quote ? <div className="border-l-2 border-drive-doc pl-2 text-xs text-drive-muted">{quote}</div> : null}
      <div className="text-sm">{text}</div>
      {children}
    </div>
  );
}

/** Shared revision conflict banner displayed at the top of Docs, Sheets, and Slides editors. */
function DriveConflictNotice({
  message,
  onRefresh,
}: {
  message?: string | null;
  onRefresh?: () => void;
}) {
  if (!message) return null;
  return (
    <DriveBanner
      message={message}
      icon={<RefreshCw className="size-4" />}
      actionLabel={onRefresh ? "Refresh" : undefined}
      onAction={onRefresh}
    />
  );
}

/** Shared trailing Insert / Comments / More buttons for Drive editor headers. */
function DriveEditorTrailingButtons({
  activeOverlay,
  commentsLabel = "Comments",
  onOverlayChange,
}: {
  activeOverlay: string | null;
  commentsLabel?: string;
  onOverlayChange: (overlay: "insert" | "comments" | "more" | null) => void;
}) {
  const insertActive = activeOverlay === "insert";
  return (
    <>
      <button type="button" onClick={() => onOverlayChange(insertActive ? null : "insert")} aria-label="Insert" className={cn(driveBarBtn, insertActive && "bg-drive-active-pill text-drive-on-active-pill")}>
        <Plus aria-hidden className="size-4.5" />
      </button>
      <button type="button" onClick={() => onOverlayChange("comments")} aria-label={commentsLabel} className={driveBarBtn}>
        <MessageSquareText aria-hidden className="size-4.5" />
      </button>
      <button type="button" onClick={() => onOverlayChange("more")} aria-label="More options" className={driveBarBtn}>
        <MoreVertical aria-hidden className="size-4.5" />
      </button>
    </>
  );
}

/** Shared Share & export + Details footer rows for Drive editor overflow menus. */
function DriveEditorMoreFooter({
  onExport,
  onOpenDetails,
}: {
  onExport: () => void;
  onOpenDetails: () => void;
}) {
  return (
    <>
      <button type="button" onClick={onExport} className={driveSheetRow}>
        <Download aria-hidden className="size-5 text-drive-muted" />
        <span>Share &amp; export</span>
      </button>
      <button type="button" onClick={onOpenDetails} className={driveSheetRow}>
        <Info aria-hidden className="size-5 text-drive-muted" />
        <span>Details</span>
      </button>
    </>
  );
}

/** Shared light-chrome full-screen viewer container with Back, filename, optional extra buttons, and More. */
function DriveLightViewerShell({
  fileName,
  onClose,
  onOpenMore,
  extraActions,
  children,
}: {
  fileName: string;
  onClose: () => void;
  onOpenMore: () => void;
  extraActions?: ReactNode;
  children: ReactNode;
}) {
  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-13.5 shrink-0 items-center gap-0.5 border-b border-drive-border bg-drive-bg px-1 pt-[max(--spacing(2.5),var(--alpha-safe-top))] pb-1">
        <button type="button" onClick={onClose} aria-label="Back" className={driveBarBtn}>
          <ArrowLeft aria-hidden className="size-5.5" />
        </button>
        <span className="min-w-0 flex-1 truncate px-1.5 text-md font-medium">{fileName}</span>
        {extraActions}
        <button type="button" onClick={onOpenMore} aria-label="More options" className={driveBarBtn}>
          <MoreVertical aria-hidden className="size-4.5" />
        </button>
      </header>
      {children}
    </div>
  );
}

/** Shared search bar used by PDF and Text Drive viewers. */
function DriveViewerSearchBar({
  label,
  closeLabel = "Close search",
  query,
  matchIndex,
  matchCount,
  showCount = true,
  onQueryChange,
  onStepMatch,
  onClose,
}: {
  label: string;
  closeLabel?: string;
  query: string;
  matchIndex: number;
  matchCount: number;
  showCount?: boolean;
  onQueryChange: (value: string) => void;
  onStepMatch?: (delta: -1 | 1) => void;
  onClose: () => void;
}) {
  const trimmed = query.trim();
  return (
    <div className="flex shrink-0 items-center gap-1.5 border-b border-drive-border bg-drive-surface px-2.5 py-2">
      <input
        type="search"
        aria-label={label}
        placeholder={label}
        value={query}
        onChange={(event) => onQueryChange(event.target.value)}
        className="h-8.5 min-w-0 flex-1 rounded-md border border-drive-border bg-drive-bg px-2.5 text-snippet text-drive-fg outline-none focus:border-drive-accent"
      />
      {trimmed && showCount ? <span className="text-xs whitespace-nowrap text-drive-muted tabular-nums">{matchCount > 0 ? `${matchIndex + 1}/${matchCount}` : "0"}</span> : null}
      {matchCount > 0 && onStepMatch ? (
        <>
          <button type="button" onClick={() => onStepMatch(-1)} aria-label="Previous match" className={cn(focusRing, "inline-flex size-7.5 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
            <ChevronUp aria-hidden className="size-4" />
          </button>
          <button type="button" onClick={() => onStepMatch(1)} aria-label="Next match" className={cn(focusRing, "inline-flex size-7.5 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
            <ChevronDown aria-hidden className="size-4" />
          </button>
        </>
      ) : null}
      <button type="button" onClick={onClose} aria-label={closeLabel} className={cn(focusRing, "inline-flex size-8 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
        <X aria-hidden className="size-4" />
      </button>
    </div>
  );
}

/** Shared centered modal dialog backdrop with Escape-to-cancel handling. */
function DriveModalBackdrop({
  onCancel,
  children,
}: {
  onCancel: () => void;
  children: ReactNode;
}) {
  return (
    <div
      role="presentation"
      data-alpha-covers-assistant=""
      onClick={onCancel}
      onKeyDown={(event) => {
        if (event.key === "Escape") {
          event.stopPropagation();
          onCancel();
        }
      }}
      className="absolute inset-0 z-alert flex items-center justify-center bg-foreground/35 p-5 dark:bg-background/60"
    >
      {children}
    </div>
  );
}

/** Shared full-screen Drive sub-screen shell with back button, title, and optional trailing actions. */
function DriveSubScreenShell({
  title,
  onClose,
  trailing,
  children,
}: {
  title: string;
  onClose: () => void;
  trailing?: ReactNode;
  children: ReactNode;
}) {
  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-14 shrink-0 items-center gap-1 px-1.5 pt-[max(--spacing(3),var(--alpha-safe-top))] pb-1">
        <button type="button" onClick={onClose} aria-label="Back" className={cn(focusRing, "inline-flex size-11 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
          <ArrowLeft aria-hidden className="size-5.5" />
        </button>
        <h2 className="min-w-0 flex-1 truncate pl-1 font-sans text-date font-medium">{title}</h2>
        {trailing}
      </header>
      {children}
    </div>
  );
}

/** Shared media transport callback props used by Drive video and audio viewers. */
export type DriveMediaTransportProps = {
  /** Closes the viewer. */
  onClose: () => void;
  /** Toggles play or pause. */
  onTogglePlay: () => void;
  /** Seeks to a specific position in seconds. */
  onSeek: (seconds: number) => void;
  /** Skips backward (-10) or forward (+10) seconds. */
  onSkip: (deltaSeconds: number) => void;
  /** Called by the media element as playback progresses. */
  onTimeUpdate?: (seconds: number) => void;
  /** Called by the media element once duration metadata is loaded. */
  onLoadedMetadata?: (durationSeconds: number) => void;
  /** Called by the media element when playback reaches the end. */
  onEnded?: () => void;
};

/** Shared comment callback props for Drive Docs, Sheets, and Slides editors. */
export type DriveEditorCommentHandlers = {
  /** Updates the comment draft text. */
  onCommentDraftChange: (text: string) => void;
  /** Posts a new comment. */
  onAddComment: () => void;
  /** Toggles resolved state on a comment. */
  onToggleResolveComment: (commentId: string) => void;
};

/** Shared share/export/details/conflict callback props for Drive Workspace editors. */
export type DriveEditorFooterHandlers = {
  /** Opens Share screen. */
  onShare: () => void;
  /** Opens Save as / Export sheet. */
  onExport: () => void;
  /** Opens Details & activity screen. */
  onOpenDetails: () => void;
  /** Refreshes the file on conflict. */
  onRefreshConflict?: () => void;
};

/** Shared comments bottom sheet body with empty state and comment composer. */
function DriveCommentsSheet({
  label,
  empty,
  ariaLabel,
  placeholder,
  commentDraft,
  onCommentDraftChange,
  onAddComment,
  onClose,
  children,
}: {
  label: string;
  empty: boolean;
  ariaLabel: string;
  placeholder: string;
  commentDraft: string;
  onCommentDraftChange: (value: string) => void;
  onAddComment: () => void;
  onClose: () => void;
  children: ReactNode;
}) {
  return (
    <DriveBottomSheet label={label} title="Comments" scrollable onClose={onClose}>
      <div className="flex flex-col gap-3 px-4 py-2">
        {empty ? <div className="py-4 text-center text-sm text-drive-muted">No comments yet</div> : children}
        <DriveCommentComposer
          ariaLabel={ariaLabel}
          placeholder={placeholder}
          value={commentDraft}
          onChange={onCommentDraftChange}
          onSubmit={onAddComment}
        />
      </div>
    </DriveBottomSheet>
  );
}

function DriveSimpleCommentsSheet<T extends { readonly id: string; readonly text: string; readonly resolved: boolean }>({
  label,
  comments,
  headerOf,
  ariaLabel,
  placeholder,
  commentDraft,
  onCommentDraftChange,
  onAddComment,
  onToggleResolveComment,
  onClose,
}: {
  label: string;
  comments: readonly T[];
  headerOf: (comment: T) => ReactNode;
  ariaLabel: string;
  placeholder: string;
  commentDraft: string;
  onCommentDraftChange: (value: string) => void;
  onAddComment: () => void;
  onToggleResolveComment: (commentId: string) => void;
  onClose: () => void;
}) {
  return (
    <DriveCommentsSheet
      label={label}
      empty={comments.length === 0}
      ariaLabel={ariaLabel}
      placeholder={placeholder}
      commentDraft={commentDraft}
      onCommentDraftChange={onCommentDraftChange}
      onAddComment={onAddComment}
      onClose={onClose}
    >
      {comments.map((comment) => (
        <DriveCommentCard
          key={comment.id}
          header={headerOf(comment)}
          text={comment.text}
          resolved={comment.resolved}
          onToggleResolve={() => onToggleResolveComment(comment.id)}
        />
      ))}
    </DriveCommentsSheet>
  );
}

/** Shared outer shell for Drive Workspace editors with header bar and conflict notice. */
function DriveEditorFrame({
  header,
  conflictMessage,
  onRefreshConflict,
  children,
}: {
  header: ReactNode;
  conflictMessage?: string | null;
  onRefreshConflict?: () => void;
  children: ReactNode;
}) {
  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-13.5 shrink-0 items-center gap-0.5 border-b border-drive-border bg-drive-bg px-1 pt-[max(--spacing(2.5),var(--alpha-safe-top))] pb-1">
        {header}
      </header>
      <DriveConflictNotice message={conflictMessage} onRefresh={onRefreshConflict} />
      {children}
    </div>
  );
}

/** Maps Drive media callbacks onto HTMLMediaElement event handlers. */
export function driveMediaEventHandlers(
  onTimeUpdate?: (seconds: number) => void,
  onLoadedMetadata?: (durationSeconds: number) => void,
  onEnded?: () => void,
) {
  return {
    onTimeUpdate: onTimeUpdate ? (event: { currentTarget: { currentTime: number } }) => onTimeUpdate(event.currentTarget.currentTime) : undefined,
    onLoadedMetadata: onLoadedMetadata
      ? (event: { currentTarget: { duration: number } }) => {
          if (Number.isFinite(event.currentTarget.duration)) onLoadedMetadata(event.currentTarget.duration);
        }
      : undefined,
    onEnded,
  };
}

/** Internal Drive UI building blocks grouped under a lowercase export so story discovery skips them. */
export const driveParts = {
  BottomSheet: DriveBottomSheet,
  CommentCard: DriveCommentCard,
  CommentsSheet: DriveCommentsSheet,
  ConflictNotice: DriveConflictNotice,
  EditorFrame: DriveEditorFrame,
  EditorMoreFooter: DriveEditorMoreFooter,
  EditorTrailingButtons: DriveEditorTrailingButtons,
  LightViewerShell: DriveLightViewerShell,
  ModalBackdrop: DriveModalBackdrop,
  SimpleCommentsSheet: DriveSimpleCommentsSheet,
  SubScreenShell: DriveSubScreenShell,
  ViewerSearchBar: DriveViewerSearchBar,
};
