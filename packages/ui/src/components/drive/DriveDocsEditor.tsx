import { type CSSProperties, type ReactNode, useCallback } from "react";
import { AlignCenter, AlignLeft, AlignRight, ArrowLeft, Bold, Check, Download, FileText, Highlighter, Image as ImageIcon, IndentIncrease, Info, Italic, Layout, Link2, List, ListOrdered, MessageSquareText, Minus, MoreVertical, Pencil, Plus, Redo2, RefreshCw, Search, Strikethrough, Table, Type, Underline, Undo2, UserPlus, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { DriveBanner, DriveSubTabs } from "./DriveCollection.tsx";
import type { DriveDocComment, DriveDocFormat, DriveDocTab } from "./driveTypes.ts";

const DOC_STYLE_SIZES: Record<DriveDocFormat["style"], { size: number; weight: number }> = {
  Normal: { size: 15, weight: 400 },
  Title: { size: 22, weight: 700 },
  H1: { size: 19, weight: 700 },
  H2: { size: 17, weight: 600 },
  H3: { size: 16, weight: 600 },
};

const TEXT_COLOR_CLASS: Record<DriveDocFormat["color"], string> = {
  "": "",
  accent: "text-drive-accent",
  green: "text-drive-sheet-fg",
  red: "text-drive-brand-red",
  orange: "text-drive-swatch-orange",
  purple: "text-drive-swatch-purple",
};

const TEXT_SWATCHES: readonly { key: DriveDocFormat["color"]; label: string; bgClass: string }[] = [
  { key: "", label: "Default", bgClass: "bg-drive-fg" },
  { key: "accent", label: "Blue", bgClass: "bg-drive-accent" },
  { key: "green", label: "Green", bgClass: "bg-drive-sheet-fg" },
  { key: "red", label: "Red", bgClass: "bg-drive-brand-red" },
  { key: "orange", label: "Orange", bgClass: "bg-drive-swatch-orange" },
  { key: "purple", label: "Purple", bgClass: "bg-drive-swatch-purple" },
];

const HIGHLIGHT_CLASS: Record<DriveDocFormat["highlight"], string> = {
  "": "",
  amber: "bg-drive-swatch-amber",
  green: "bg-drive-swatch-green",
  blue: "bg-drive-swatch-blue",
  red: "bg-drive-swatch-red",
};

const HIGHLIGHT_SWATCHES: readonly { key: DriveDocFormat["highlight"]; label: string; bgClass: string }[] = [
  { key: "", label: "None", bgClass: "bg-drive-bg" },
  { key: "amber", label: "Yellow", bgClass: "bg-drive-swatch-amber" },
  { key: "green", label: "Green", bgClass: "bg-drive-swatch-green" },
  { key: "blue", label: "Blue", bgClass: "bg-drive-swatch-blue" },
  { key: "red", label: "Red", bgClass: "bg-drive-swatch-red" },
];

const barBtn = cn(
  focusRing,
  "inline-flex size-9.5 min-w-9.5 shrink-0 items-center justify-center rounded-full text-drive-fg hover:bg-drive-fg/8 disabled:pointer-events-none disabled:opacity-40",
);

const fmtBtn = cn(
  focusRing,
  "inline-flex size-9.5 min-w-9.5 shrink-0 items-center justify-center rounded-md text-drive-fg hover:bg-drive-fg/8",
);

const sheetRow = cn(
  focusRing,
  "flex min-h-12 w-full items-center gap-4 px-5 text-left text-base text-drive-fg hover:bg-drive-surface",
);

function renderHighlightedText(text: string, query: string): ReactNode {
  const trimmed = query.trim();
  if (!trimmed) return text;
  const escaped = trimmed.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const segments: { key: string; part: string; hit: boolean }[] = [];
  let cursor = 0;
  for (const part of text.split(new RegExp(`(${escaped})`, "gi"))) {
    segments.push({ key: `${cursor}:${part.length}`, part, hit: part.toLowerCase() === trimmed.toLowerCase() });
    cursor += part.length;
  }
  return segments.map((segment) =>
    segment.hit ? (
      <mark key={segment.key} className="rounded-clip bg-drive-mark-bg px-0.5 text-drive-mark-fg">
        {segment.part}
      </mark>
    ) : (
      segment.part
    ),
  );
}

/** Supported Docs insert options (Horizontal line intentionally omitted per official mobile API parity). */
export type DriveDocInsertKind = "link" | "comment" | "image" | "table" | "pagebreak" | "bullet" | "number" | "indent";

/** Active sheet or dialog inside the Docs editor. */
export type DriveDocOverlay = "format" | "insert" | "comments" | "outline" | "wordCount" | "more" | null;

export type DriveDocsEditorProps = {
  /** Document display title. */
  title: string;
  /** Document body text. */
  body: string;
  /** True while in active editing mode; false in clean paper reading mode. */
  editing: boolean;
  /** Active text and paragraph format state. */
  format: DriveDocFormat;
  /** Active tab inside the Format sheet. */
  formatTab: "text" | "para";
  /** Whether print layout page card framing is enabled. */
  printLayout: boolean;
  /** Whether Undo is available. */
  canUndo: boolean;
  /** Whether Redo is available. */
  canRedo: boolean;
  /** Whether the Find & Replace bar is expanded. */
  findOpen: boolean;
  /** Current Find query text. */
  findQuery: string;
  /** Current Replace text. */
  replaceQuery: string;
  /** Active bottom sheet or dialog inside the editor. */
  activeOverlay: DriveDocOverlay;
  /** Document comments. */
  comments: readonly DriveDocComment[];
  /** New comment draft input value. */
  commentDraft: string;
  /** Optional reply draft values keyed by comment identifier. */
  replyDrafts?: Readonly<Record<string, string>>;
  /** Optional multi-tab document tabs (shown strictly when more than one tab exists). */
  tabs?: readonly DriveDocTab[];
  /** Active multi-tab document tab identifier. */
  activeTabId?: string;
  /** Optional conflict notice shown when the document changed remotely. */
  conflictMessage?: string;
  /** Closes the document viewer/editor. */
  onClose: () => void;
  /** Enters editing mode. */
  onStartEdit: () => void;
  /** Finishes editing and saves. */
  onDoneEdit: () => void;
  /** Opens rename dialog from the document title. */
  onRenameTitle: () => void;
  /** Updates document body text. */
  onBodyChange: (body: string) => void;
  /** Undoes the last change. */
  onUndo: () => void;
  /** Redoes the undone change. */
  onRedo: () => void;
  /** Updates one or more formatting properties. */
  onFormatChange: (patch: Partial<DriveDocFormat>) => void;
  /** Switches between Text and Paragraph tabs in the Format sheet. */
  onFormatTabChange: (tab: "text" | "para") => void;
  /** Inserts an item into the document. */
  onInsert: (kind: DriveDocInsertKind) => void;
  /** Opens or closes an editor sheet/dialog. */
  onOverlayChange: (overlay: DriveDocOverlay) => void;
  /** Toggles print layout mode. */
  onTogglePrintLayout: () => void;
  /** Toggles the Find & Replace bar. */
  onFindOpenChange: (open: boolean) => void;
  /** Updates the Find query. */
  onFindQueryChange: (query: string) => void;
  /** Updates the Replace text. */
  onReplaceQueryChange: (text: string) => void;
  /** Replaces the next occurrence. */
  onReplaceOne: () => void;
  /** Replaces all occurrences. */
  onReplaceAll: () => void;
  /** Updates the comment draft text. */
  onCommentDraftChange: (text: string) => void;
  /** Posts a new comment. */
  onAddComment: () => void;
  /** Toggles resolved state on a comment. */
  onToggleResolveComment: (commentId: string) => void;
  /** Updates a reply draft for a specific comment thread. */
  onReplyDraftChange?: (commentId: string, text: string) => void;
  /** Posts a reply to an existing comment thread. */
  onReplyComment?: (commentId: string) => void;
  /** Switches the active tab in a multi-tab Google Doc. */
  onSelectTab?: (tabId: string) => void;
  /** Jumps to a heading from the Document outline sheet. */
  onJumpHeading?: (heading: string) => void;
  /** Opens Share screen. */
  onShare: () => void;
  /** Opens Save as / Export sheet. */
  onExport: () => void;
  /** Opens Details & activity screen. */
  onOpenDetails: () => void;
  /** Refreshes the document after a remote edit conflict. */
  onRefreshConflict?: () => void;
};

function DriveDocFormatSheet({
  format,
  formatTab,
  onFormatTabChange,
  onFormatChange,
  onClose,
}: {
  format: DriveDocFormat;
  formatTab: "text" | "para";
  onFormatTabChange: (tab: "text" | "para") => void;
  onFormatChange: (patch: Partial<DriveDocFormat>) => void;
  onClose: () => void;
}) {
  const focusDialog = useCallback((node: HTMLDivElement | null) => {
    node?.focus();
  }, []);

  return (
    <div
      role="presentation"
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
        aria-label="Format"
        onClick={(event) => event.stopPropagation()}
        className="flex max-h-5/6 flex-col overflow-y-auto rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] text-drive-fg shadow-lift outline-none dark:shadow-lift-dark"
      >
        <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 shrink-0 rounded-full bg-drive-border" />
        <DriveSubTabs
          tabs={[
            { id: "text", label: "Text" },
            { id: "para", label: "Paragraph" },
          ]}
          active={formatTab}
          onSelect={onFormatTabChange}
          ariaLabel="Format tabs"
        />
        {formatTab === "text" ? (
          <div className="flex flex-col gap-3.5 px-4 py-3.5">
            <div className="flex gap-2">
              <button type="button" aria-label="Bold" aria-pressed={format.bold} onClick={() => onFormatChange({ bold: !format.bold })} className={cn(fmtBtn, format.bold && "bg-drive-active-pill text-drive-on-active-pill")}>
                <Bold aria-hidden className="size-4.5" />
              </button>
              <button type="button" aria-label="Italic" aria-pressed={format.italic} onClick={() => onFormatChange({ italic: !format.italic })} className={cn(fmtBtn, format.italic && "bg-drive-active-pill text-drive-on-active-pill")}>
                <Italic aria-hidden className="size-4.5" />
              </button>
              <button type="button" aria-label="Underline" aria-pressed={format.underline} onClick={() => onFormatChange({ underline: !format.underline })} className={cn(fmtBtn, format.underline && "bg-drive-active-pill text-drive-on-active-pill")}>
                <Underline aria-hidden className="size-4.5" />
              </button>
              <button type="button" aria-label="Strikethrough" aria-pressed={format.strike} onClick={() => onFormatChange({ strike: !format.strike })} className={cn(fmtBtn, format.strike && "bg-drive-active-pill text-drive-on-active-pill")}>
                <Strikethrough aria-hidden className="size-4.5" />
              </button>
            </div>
            <div>
              <div className="mb-1.5 text-xs text-drive-muted">Style</div>
              <div className="flex flex-wrap gap-1.5">
                {(["Normal", "Title", "H1", "H2", "H3"] as const).map((style) => (
                  <button
                    key={style}
                    type="button"
                    aria-pressed={format.style === style}
                    onClick={() => onFormatChange({ style })}
                    className={cn(
                      focusRing,
                      "h-8 rounded-md border px-3 text-meta font-medium",
                      format.style === style ? "border-transparent bg-drive-active-pill font-semibold text-drive-on-active-pill" : "border-drive-border text-drive-fg",
                    )}
                  >
                    {style}
                  </button>
                ))}
              </div>
            </div>
            <div className="flex items-center justify-between">
              <span className="text-sm">Size</span>
              <div className="flex items-center gap-2">
                <button type="button" aria-label="Decrease font size" onClick={() => onFormatChange({ fontSize: Math.max(10, format.fontSize - 1) })} className={barBtn}>
                  <Minus aria-hidden className="size-4" />
                </button>
                <strong className="min-w-6 text-center text-sm tabular-nums">{format.fontSize}</strong>
                <button type="button" aria-label="Increase font size" onClick={() => onFormatChange({ fontSize: Math.min(36, format.fontSize + 1) })} className={barBtn}>
                  <Plus aria-hidden className="size-4" />
                </button>
              </div>
            </div>
            <div>
              <div className="mb-1.5 text-xs text-drive-muted">Text color</div>
              <div className="flex flex-wrap items-center gap-2">
                {TEXT_SWATCHES.map((swatch) => (
                  <button
                    key={swatch.label}
                    type="button"
                    aria-label={`Text color ${swatch.label}`}
                    aria-pressed={format.color === swatch.key}
                    onClick={() => onFormatChange({ color: swatch.key })}
                    className={cn(focusRing, "size-7 rounded-full border-2", swatch.bgClass, format.color === swatch.key ? "border-drive-accent ring-2 ring-drive-bg ring-inset" : "border-drive-border")}
                  />
                ))}
              </div>
            </div>
            <div>
              <div className="mb-1.5 text-xs text-drive-muted">Highlight color</div>
              <div className="flex flex-wrap items-center gap-2">
                {HIGHLIGHT_SWATCHES.map((swatch) => (
                  <button
                    key={swatch.label}
                    type="button"
                    aria-label={`Highlight ${swatch.label}`}
                    aria-pressed={format.highlight === swatch.key}
                    onClick={() => onFormatChange({ highlight: swatch.key })}
                    className={cn(focusRing, "size-7 rounded-full border-2", swatch.bgClass, format.highlight === swatch.key ? "border-drive-accent ring-2 ring-drive-bg ring-inset" : "border-drive-border")}
                  />
                ))}
              </div>
            </div>
          </div>
        ) : (
          <div className="flex flex-col gap-3.5 px-4 py-3.5">
            <div className="flex gap-2">
              <button type="button" aria-label="Align left" aria-pressed={format.align === "left"} onClick={() => onFormatChange({ align: "left" })} className={cn(fmtBtn, format.align === "left" && "bg-drive-active-pill text-drive-on-active-pill")}>
                <AlignLeft aria-hidden className="size-4.5" />
              </button>
              <button type="button" aria-label="Align center" aria-pressed={format.align === "center"} onClick={() => onFormatChange({ align: "center" })} className={cn(fmtBtn, format.align === "center" && "bg-drive-active-pill text-drive-on-active-pill")}>
                <AlignCenter aria-hidden className="size-4.5" />
              </button>
              <button type="button" aria-label="Align right" aria-pressed={format.align === "right"} onClick={() => onFormatChange({ align: "right" })} className={cn(fmtBtn, format.align === "right" && "bg-drive-active-pill text-drive-on-active-pill")}>
                <AlignRight aria-hidden className="size-4.5" />
              </button>
            </div>
            <div className="flex items-center justify-between">
              <span className="text-sm">Line spacing</span>
              <div className="flex gap-1.5">
                {([1.15, 1.5, 1.65, 2] as const).map((spacing) => (
                  <button
                    key={spacing}
                    type="button"
                    aria-pressed={format.lineSpacing === spacing}
                    onClick={() => onFormatChange({ lineSpacing: spacing })}
                    className={cn(
                      focusRing,
                      "h-8 rounded-md border px-2.5 text-meta font-medium tabular-nums",
                      format.lineSpacing === spacing ? "border-transparent bg-drive-active-pill font-semibold text-drive-on-active-pill" : "border-drive-border text-drive-fg",
                    )}
                  >
                    {spacing}
                  </button>
                ))}
              </div>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}

function DriveDocOverlays({
  activeOverlay,
  format,
  formatTab,
  printLayout,
  comments,
  commentDraft,
  replyDrafts,
  headings,
  wordCount,
  charCount,
  charNoSpace,
  onOverlayChange,
  onFormatTabChange,
  onFormatChange,
  onInsert,
  onCommentDraftChange,
  onAddComment,
  onToggleResolveComment,
  onReplyDraftChange,
  onReplyComment,
  onJumpHeading,
  onTogglePrintLayout,
  onOpenFind,
  onExport,
  onOpenDetails,
}: {
  activeOverlay: DriveDocOverlay;
  format: DriveDocFormat;
  formatTab: "text" | "para";
  printLayout: boolean;
  comments: readonly DriveDocComment[];
  commentDraft: string;
  replyDrafts?: Readonly<Record<string, string>>;
  headings: readonly { id: string; text: string }[];
  wordCount: number;
  charCount: number;
  charNoSpace: number;
  onOverlayChange: (overlay: DriveDocOverlay) => void;
  onFormatTabChange: (tab: "text" | "para") => void;
  onFormatChange: (patch: Partial<DriveDocFormat>) => void;
  onInsert: (kind: DriveDocInsertKind) => void;
  onCommentDraftChange: (text: string) => void;
  onAddComment: () => void;
  onToggleResolveComment: (commentId: string) => void;
  onReplyDraftChange?: (commentId: string, text: string) => void;
  onReplyComment?: (commentId: string) => void;
  onJumpHeading?: (heading: string) => void;
  onTogglePrintLayout: () => void;
  onOpenFind: () => void;
  onExport: () => void;
  onOpenDetails: () => void;
}) {
  const focusDialog = useCallback((node: HTMLDivElement | null) => {
    node?.focus();
  }, []);
  const handleEscape = (event: { key: string; stopPropagation: () => void }) => {
    if (event.key === "Escape") {
      event.stopPropagation();
      onOverlayChange(null);
    }
  };

  if (activeOverlay === "format") {
    return (
      <DriveDocFormatSheet
        format={format}
        formatTab={formatTab}
        onFormatTabChange={onFormatTabChange}
        onFormatChange={onFormatChange}
        onClose={() => onOverlayChange(null)}
      />
    );
  }
  if (activeOverlay === "insert") {
    return (
      <div role="presentation" onClick={() => onOverlayChange(null)} onKeyDown={handleEscape} className="absolute inset-0 z-dialog flex flex-col justify-end bg-foreground/35 dark:bg-background/60">
        <div ref={focusDialog} tabIndex={-1} role="dialog" aria-modal="true" aria-label="Insert" onClick={(event) => event.stopPropagation()} className="flex flex-col rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] shadow-lift outline-none dark:shadow-lift-dark">
          <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 rounded-full bg-drive-border" />
          <h2 className="px-5 pt-1 pb-3 text-center text-md font-semibold">Insert</h2>
          <button type="button" onClick={() => onInsert("link")} className={sheetRow}><Link2 aria-hidden className="size-5 text-drive-muted" /><span>Link</span></button>
          <button type="button" onClick={() => onInsert("comment")} className={sheetRow}><MessageSquareText aria-hidden className="size-5 text-drive-muted" /><span>Comment</span></button>
          <button type="button" onClick={() => onInsert("image")} className={sheetRow}><ImageIcon aria-hidden className="size-5 text-drive-muted" /><span>Image</span></button>
          <button type="button" onClick={() => onInsert("table")} className={sheetRow}><Table aria-hidden className="size-5 text-drive-muted" /><span>Table (3×3)</span></button>
          <button type="button" onClick={() => onInsert("pagebreak")} className={sheetRow}><Layout aria-hidden className="size-5 text-drive-muted" /><span>Page break</span></button>
        </div>
      </div>
    );
  }
  if (activeOverlay === "comments") {
    return (
      <div role="presentation" onClick={() => onOverlayChange(null)} onKeyDown={handleEscape} className="absolute inset-0 z-dialog flex flex-col justify-end bg-foreground/35 dark:bg-background/60">
        <div ref={focusDialog} tabIndex={-1} role="dialog" aria-modal="true" aria-label="Comments" onClick={(event) => event.stopPropagation()} className="flex max-h-5/6 flex-col overflow-y-auto rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] shadow-lift outline-none dark:shadow-lift-dark">
          <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 shrink-0 rounded-full bg-drive-border" />
          <h2 className="px-5 pt-1 pb-3 text-center text-md font-semibold">Comments</h2>
          <div className="flex flex-col gap-3 px-4 py-2">
            {comments.length === 0 ? (
              <div className="py-4 text-center text-sm text-drive-muted">No comments yet</div>
            ) : (
              comments.map((comment) => (
                <div key={comment.id} className="flex flex-col gap-2 rounded-list-icon border border-drive-border bg-drive-surface-low p-3">
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-snippet font-semibold">
                      {comment.author} · <span className="font-normal text-drive-muted">{comment.time}</span>
                    </span>
                    <button type="button" onClick={() => onToggleResolveComment(comment.id)} className={cn(focusRing, "min-h-8 rounded-full px-2.5 text-meta font-semibold text-drive-accent")}>
                      {comment.resolved ? "Reopen" : "Resolve"}
                    </button>
                  </div>
                  {comment.quote ? <div className="border-l-2 border-drive-doc pl-2 text-xs text-drive-muted">{comment.quote}</div> : null}
                  <div className="text-sm">{comment.text}</div>
                  {comment.replies.map((reply) => (
                    <div key={`${comment.id}-${reply.author}-${reply.time}-${reply.text}`} className="pl-2.5 text-meta text-drive-muted">
                      <strong className="font-semibold text-drive-fg">{reply.author}:</strong> {reply.text}
                    </div>
                  ))}
                  {onReplyComment && onReplyDraftChange ? (
                    <form onSubmit={(event) => { event.preventDefault(); onReplyComment(comment.id); }} className="flex gap-1.5 pt-1">
                      <input
                        type="text"
                        aria-label={`Reply to ${comment.author}`}
                        placeholder="Reply"
                        value={replyDrafts?.[comment.id] ?? ""}
                        onChange={(event) => onReplyDraftChange(comment.id, event.target.value)}
                        className="min-h-8.5 min-w-0 flex-1 rounded-md border border-drive-border bg-drive-bg px-2.5 text-meta outline-none focus:border-drive-accent"
                      />
                      <button type="submit" className={cn(focusRing, "inline-flex min-h-8.5 items-center justify-center rounded-full bg-drive-active-pill px-3 text-meta font-semibold text-drive-on-active-pill")}>
                        Reply
                      </button>
                    </form>
                  ) : null}
                </div>
              ))
            )}
            <form onSubmit={(event) => { event.preventDefault(); onAddComment(); }} className="flex gap-2">
              <input
                type="text"
                aria-label="Add a comment"
                placeholder="Add a comment"
                value={commentDraft}
                onChange={(event) => onCommentDraftChange(event.target.value)}
                className="min-h-10 min-w-0 flex-1 rounded-md border border-drive-border bg-transparent px-3 text-sm outline-none focus:border-drive-accent"
              />
              <button type="submit" className={cn(focusRing, "inline-flex min-h-10 items-center justify-center rounded-full bg-drive-accent px-4 text-sm font-semibold text-drive-on-accent")}>
                Post
              </button>
            </form>
          </div>
        </div>
      </div>
    );
  }
  if (activeOverlay === "outline") {
    return (
      <div role="presentation" onClick={() => onOverlayChange(null)} onKeyDown={handleEscape} className="absolute inset-0 z-dialog flex flex-col justify-end bg-foreground/35 dark:bg-background/60">
        <div ref={focusDialog} tabIndex={-1} role="dialog" aria-modal="true" aria-label="Document outline" onClick={(event) => event.stopPropagation()} className="flex max-h-5/6 flex-col overflow-y-auto rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] shadow-lift outline-none dark:shadow-lift-dark">
          <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 shrink-0 rounded-full bg-drive-border" />
          <h2 className="px-5 pt-1 pb-3 text-center text-md font-semibold">Document outline</h2>
          {headings.length === 0 ? (
            <div className="p-5 text-center text-sm text-drive-muted">No headings found</div>
          ) : (
            headings.map((heading) => (
              <button key={heading.id} type="button" onClick={() => onJumpHeading?.(heading.text)} className={sheetRow}>
                <List aria-hidden className="size-4.5 shrink-0 text-drive-muted" />
                <span className="truncate">{heading.text}</span>
              </button>
            ))
          )}
        </div>
      </div>
    );
  }
  if (activeOverlay === "wordCount") {
    return (
      <div role="presentation" onClick={() => onOverlayChange(null)} onKeyDown={handleEscape} className="absolute inset-0 z-alert flex items-center justify-center bg-foreground/35 p-5 dark:bg-background/60">
        <div ref={focusDialog} tabIndex={-1} role="dialog" aria-modal="true" aria-label="Word count" onClick={(event) => event.stopPropagation()} className="flex w-full max-w-84 flex-col gap-3 rounded-panel bg-drive-bg p-5.5 shadow-lg outline-none dark:shadow-md-dark">
          <h2 className="text-xl font-medium">Word count</h2>
          <div className="flex flex-col gap-2">
            <div className="flex flex-col"><span className="text-xs text-drive-muted">Words</span><span className="text-subject tabular-nums">{wordCount}</span></div>
            <div className="flex flex-col"><span className="text-xs text-drive-muted">Characters</span><span className="text-subject tabular-nums">{charCount}</span></div>
            <div className="flex flex-col"><span className="text-xs text-drive-muted">Characters excluding spaces</span><span className="text-subject tabular-nums">{charNoSpace}</span></div>
          </div>
          <div className="flex justify-end">
            <button type="button" onClick={() => onOverlayChange(null)} className={cn(focusRing, "min-h-9 rounded-full px-3 text-meta font-semibold text-drive-accent")}>
              Close
            </button>
          </div>
        </div>
      </div>
    );
  }
  if (activeOverlay === "more") {
    return (
      <div role="presentation" onClick={() => onOverlayChange(null)} onKeyDown={handleEscape} className="absolute inset-0 z-dialog flex flex-col justify-end bg-foreground/35 dark:bg-background/60">
        <div ref={focusDialog} tabIndex={-1} role="dialog" aria-modal="true" aria-label="Document options" onClick={(event) => event.stopPropagation()} className="flex flex-col rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] shadow-lift outline-none dark:shadow-lift-dark">
          <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 rounded-full bg-drive-border" />
          <button type="button" onClick={onTogglePrintLayout} className={sheetRow}><Layout aria-hidden className="size-5 text-drive-muted" /><span className="flex-1">Print layout</span><span className="text-drive-muted">{printLayout ? "On" : "Off"}</span></button>
          <button type="button" onClick={() => onOverlayChange("outline")} className={sheetRow}><List aria-hidden className="size-5 text-drive-muted" /><span>Document outline</span></button>
          <button type="button" onClick={onOpenFind} className={sheetRow}><Search aria-hidden className="size-5 text-drive-muted" /><span>Find and replace</span></button>
          <button type="button" onClick={() => onOverlayChange("wordCount")} className={sheetRow}><FileText aria-hidden className="size-5 text-drive-muted" /><span className="flex-1">Word count</span><span className="text-drive-muted tabular-nums">{wordCount}</span></button>
          <button type="button" onClick={onExport} className={sheetRow}><Download aria-hidden className="size-5 text-drive-muted" /><span>Share &amp; export</span></button>
          <button type="button" onClick={onOpenDetails} className={sheetRow}><Info aria-hidden className="size-5 text-drive-muted" /><span>Details</span></button>
        </div>
      </div>
    );
  }
  return null;
}

function DriveDocFindBar({
  findQuery,
  replaceQuery,
  query,
  matchCount,
  onFindQueryChange,
  onReplaceQueryChange,
  onReplaceOne,
  onReplaceAll,
  onClose,
}: {
  findQuery: string;
  replaceQuery: string;
  query: string;
  matchCount: number;
  onFindQueryChange: (value: string) => void;
  onReplaceQueryChange: (value: string) => void;
  onReplaceOne: () => void;
  onReplaceAll: () => void;
  onClose: () => void;
}) {
  return (
    <div className="flex shrink-0 flex-col gap-1.5 border-b border-drive-border bg-drive-surface px-2.5 py-2">
      <div className="flex items-center gap-1.5">
        <input
          type="text"
          aria-label="Find in document"
          placeholder="Find"
          value={findQuery}
          onChange={(event) => onFindQueryChange(event.target.value)}
          className="h-8.5 min-w-0 flex-1 rounded-md border border-drive-border bg-drive-bg px-2.5 text-snippet text-drive-fg outline-none focus:border-drive-accent"
        />
        {query ? <span className="text-xs whitespace-nowrap text-drive-muted tabular-nums">{matchCount} found</span> : null}
        <button type="button" onClick={onClose} aria-label="Close find and replace" className={cn(focusRing, "inline-flex size-8 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
          <X aria-hidden className="size-4" />
        </button>
      </div>
      <div className="flex items-center gap-1.5">
        <input
          type="text"
          aria-label="Replace with"
          placeholder="Replace with"
          value={replaceQuery}
          onChange={(event) => onReplaceQueryChange(event.target.value)}
          className="h-8.5 min-w-0 flex-1 rounded-md border border-drive-border bg-drive-bg px-2.5 text-snippet text-drive-fg outline-none focus:border-drive-accent"
        />
        <button type="button" disabled={!query || matchCount === 0} onClick={onReplaceOne} className={cn(focusRing, "min-h-8 rounded-full px-2.5 text-meta font-semibold text-drive-accent disabled:opacity-40")}>
          Replace
        </button>
        <button type="button" disabled={!query || matchCount === 0} onClick={onReplaceAll} className={cn(focusRing, "min-h-8 rounded-full px-2.5 text-meta font-semibold text-drive-accent disabled:opacity-40")}>
          All
        </button>
      </div>
    </div>
  );
}

function DriveDocFormattingBar({
  format,
  onFormatChange,
  onOpenFormatSheet,
  onInsert,
}: {
  format: DriveDocFormat;
  onFormatChange: (patch: Partial<DriveDocFormat>) => void;
  onOpenFormatSheet: () => void;
  onInsert: (kind: "link" | "image" | "table" | "bullet" | "number" | "indent") => void;
}) {
  const nextAlign = format.align === "left" ? "center" : format.align === "center" ? "right" : "left";
  return (
    <div role="toolbar" aria-label="Formatting" className="flex shrink-0 items-center gap-0.5 overflow-x-auto border-t border-drive-border bg-drive-surface px-2 pt-1 pb-[max(--spacing(1.5),var(--alpha-safe-bottom))]">
      <button type="button" aria-label="Bold" aria-pressed={format.bold} onClick={() => onFormatChange({ bold: !format.bold })} className={cn(fmtBtn, format.bold && "bg-drive-active-pill text-drive-on-active-pill")}>
        <Bold aria-hidden className="size-4.5" />
      </button>
      <button type="button" aria-label="Italic" aria-pressed={format.italic} onClick={() => onFormatChange({ italic: !format.italic })} className={cn(fmtBtn, format.italic && "bg-drive-active-pill text-drive-on-active-pill")}>
        <Italic aria-hidden className="size-4.5" />
      </button>
      <button type="button" aria-label="Underline" aria-pressed={format.underline} onClick={() => onFormatChange({ underline: !format.underline })} className={cn(fmtBtn, format.underline && "bg-drive-active-pill text-drive-on-active-pill")}>
        <Underline aria-hidden className="size-4.5" />
      </button>
      <button type="button" aria-label="Text color" onClick={onOpenFormatSheet} className={fmtBtn}>
        <Type aria-hidden className="size-4.5" />
      </button>
      <button type="button" aria-label="Highlight" aria-pressed={Boolean(format.highlight)} onClick={() => onFormatChange({ highlight: format.highlight ? "" : "amber" })} className={cn(fmtBtn, Boolean(format.highlight) && "bg-drive-active-pill text-drive-on-active-pill")}>
        <Highlighter aria-hidden className="size-4.5" />
      </button>
      <button type="button" aria-label="Text alignment" onClick={() => onFormatChange({ align: nextAlign })} className={fmtBtn}>
        {format.align === "center" ? <AlignCenter aria-hidden className="size-4.5" /> : format.align === "right" ? <AlignRight aria-hidden className="size-4.5" /> : <AlignLeft aria-hidden className="size-4.5" />}
      </button>
      <button type="button" aria-label="Bulleted list" onClick={() => onInsert("bullet")} className={fmtBtn}>
        <List aria-hidden className="size-4.5" />
      </button>
      <button type="button" aria-label="Numbered list" onClick={() => onInsert("number")} className={fmtBtn}>
        <ListOrdered aria-hidden className="size-4.5" />
      </button>
      <button type="button" aria-label="Increase indent" onClick={() => onInsert("indent")} className={fmtBtn}>
        <IndentIncrease aria-hidden className="size-4.5" />
      </button>
    </div>
  );
}

/**
 * Full-screen Google Docs mobile editor and reader with view/edit toggle, formatting toolbar and sheet,
 * Insert sheet (without Horizontal line), Comments, Find & Replace, Document Outline, Word Count, and Conflict Refresh banner.
 */
export function DriveDocsEditor({
  title,
  body,
  editing,
  format,
  formatTab,
  printLayout,
  canUndo,
  canRedo,
  findOpen,
  findQuery,
  replaceQuery,
  activeOverlay,
  comments,
  commentDraft,
  replyDrafts,
  tabs,
  activeTabId,
  conflictMessage,
  onClose,
  onStartEdit,
  onDoneEdit,
  onRenameTitle,
  onBodyChange,
  onUndo,
  onRedo,
  onFormatChange,
  onFormatTabChange,
  onInsert,
  onOverlayChange,
  onTogglePrintLayout,
  onFindOpenChange,
  onFindQueryChange,
  onReplaceQueryChange,
  onReplaceOne,
  onReplaceAll,
  onCommentDraftChange,
  onAddComment,
  onToggleResolveComment,
  onReplyDraftChange,
  onReplyComment,
  onSelectTab,
  onJumpHeading,
  onShare,
  onExport,
  onOpenDetails,
  onRefreshConflict,
}: DriveDocsEditorProps) {
  const styleMeta = DOC_STYLE_SIZES[format.style];
  const effectiveSize = format.style !== "Normal" ? styleMeta.size : format.fontSize;
  const effectiveWeight = format.bold ? 700 : styleMeta.weight;
  const textStyle: CSSProperties = {
    fontSize: `${effectiveSize}px`,
    fontWeight: effectiveWeight,
    fontStyle: format.italic ? "italic" : "normal",
    textDecoration: format.underline && format.strike ? "underline line-through" : format.underline ? "underline" : format.strike ? "line-through" : "none",
    textAlign: format.align,
    lineHeight: format.lineSpacing,
  };

  const openCommentsCount = comments.filter((comment) => !comment.resolved).length;
  const query = findOpen ? findQuery.trim() : "";
  const matchCount = query ? body.toLowerCase().split(query.toLowerCase()).length - 1 : 0;
  const trimmed = body.trim();
  const wordCount = trimmed ? trimmed.split(/\s+/).length : 0;
  const charCount = body.length;
  const charNoSpace = body.replace(/\s/g, "").length;
  const headings: { id: string; text: string }[] = [];
  let lineOffset = 0;
  for (const rawLine of body.split("\n")) {
    const line = rawLine.trim();
    if (line.length > 0 && (lineOffset === 0 || /^\d+\.\s+/.test(line) || /^#{1,3}\s+/.test(line))) {
      headings.push({ id: `${lineOffset}:${line}`, text: line });
    }
    lineOffset += rawLine.length + 1;
  }

  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-13.5 shrink-0 items-center gap-0.5 border-b border-drive-border bg-drive-bg px-1 pt-[max(--spacing(2.5),var(--alpha-safe-top))] pb-1">
        {editing ? (
          <>
            <button type="button" onClick={onDoneEdit} aria-label="Done editing" className={cn(barBtn, "text-drive-doc")}>
              <Check aria-hidden className="size-5.5" />
            </button>
            <button type="button" onClick={onUndo} disabled={!canUndo} aria-label="Undo" className={barBtn}>
              <Undo2 aria-hidden className="size-4.5" />
            </button>
            <button type="button" onClick={onRedo} disabled={!canRedo} aria-label="Redo" className={barBtn}>
              <Redo2 aria-hidden className="size-4.5" />
            </button>
            <span className="flex-1" />
            <button type="button" onClick={() => onOverlayChange(activeOverlay === "format" ? null : "format")} aria-label="Format" className={cn(barBtn, activeOverlay === "format" && "bg-drive-active-pill text-drive-on-active-pill")}>
              <Type aria-hidden className="size-4.5" />
            </button>
            <button type="button" onClick={() => onOverlayChange(activeOverlay === "insert" ? null : "insert")} aria-label="Insert" className={cn(barBtn, activeOverlay === "insert" && "bg-drive-active-pill text-drive-on-active-pill")}>
              <Plus aria-hidden className="size-4.5" />
            </button>
            <button type="button" onClick={() => onOverlayChange("comments")} aria-label={`Comments (${openCommentsCount})`} className={barBtn}>
              <MessageSquareText aria-hidden className="size-4.5" />
            </button>
            <button type="button" onClick={() => onOverlayChange("more")} aria-label="More options" className={barBtn}>
              <MoreVertical aria-hidden className="size-4.5" />
            </button>
          </>
        ) : (
          <>
            <button type="button" onClick={onClose} aria-label="Back" className={barBtn}>
              <ArrowLeft aria-hidden className="size-5.5" />
            </button>
            <button type="button" onClick={onRenameTitle} className={cn(focusRing, "min-w-0 flex-1 truncate rounded-md px-1.5 py-1 text-left text-md font-medium text-drive-fg hover:bg-drive-fg/6")}>
              {title}
            </button>
            <button type="button" onClick={() => onOverlayChange("comments")} aria-label={`Comments (${openCommentsCount})`} className={barBtn}>
              <MessageSquareText aria-hidden className="size-4.5" />
            </button>
            <button type="button" onClick={onShare} aria-label="Share" className={barBtn}>
              <UserPlus aria-hidden className="size-4.5" />
            </button>
            <button type="button" onClick={() => onOverlayChange("more")} aria-label="More options" className={barBtn}>
              <MoreVertical aria-hidden className="size-4.5" />
            </button>
          </>
        )}
      </header>

      {tabs && tabs.length > 1 && onSelectTab ? (
        <div role="tablist" aria-label="Document tabs" className="flex shrink-0 items-center gap-1 overflow-x-auto border-b border-drive-border bg-drive-surface-low px-3 py-1.5">
          {tabs.map((docTab) => {
            const active = docTab.id === (activeTabId ?? tabs[0]?.id);
            return (
              <button
                key={docTab.id}
                type="button"
                role="tab"
                aria-selected={active}
                onClick={() => onSelectTab(docTab.id)}
                className={cn(
                  focusRing,
                  "h-8 shrink-0 rounded-full px-3 text-meta whitespace-nowrap",
                  active ? "bg-drive-active-pill font-semibold text-drive-on-active-pill" : "font-medium text-drive-muted hover:bg-drive-fg/6",
                )}
              >
                {docTab.title}
              </button>
            );
          })}
        </div>
      ) : null}

      {conflictMessage ? (
        <DriveBanner
          message={conflictMessage}
          icon={<RefreshCw className="size-4" />}
          actionLabel={onRefreshConflict ? "Refresh" : undefined}
          onAction={onRefreshConflict}
        />
      ) : null}

      {findOpen ? (
        <DriveDocFindBar
          findQuery={findQuery}
          replaceQuery={replaceQuery}
          query={query}
          matchCount={matchCount}
          onFindQueryChange={onFindQueryChange}
          onReplaceQueryChange={onReplaceQueryChange}
          onReplaceOne={onReplaceOne}
          onReplaceAll={onReplaceAll}
          onClose={() => onFindOpenChange(false)}
        />
      ) : null}

      <div className="min-h-0 flex-1 overflow-y-auto bg-drive-surface-low p-3">
        <div className={cn("flex min-h-full flex-col gap-3 bg-drive-paper px-4.5 pt-5 pb-20 text-drive-paper-fg", printLayout && "rounded-box border border-drive-border shadow-sm")}>
          {editing ? (
            <textarea
              aria-label="Document body"
              rows={Math.max(20, body.split("\n").length + 6)}
              value={body}
              onChange={(event) => onBodyChange(event.target.value)}
              style={textStyle}
              className={cn("min-h-112 w-full resize-none border-0 bg-transparent outline-none", TEXT_COLOR_CLASS[format.color], HIGHLIGHT_CLASS[format.highlight])}
            />
          ) : (
            <div style={textStyle} className={cn("whitespace-pre-wrap", TEXT_COLOR_CLASS[format.color], HIGHLIGHT_CLASS[format.highlight])}>
              {renderHighlightedText(body, query)}
            </div>
          )}
        </div>
      </div>

      {!editing ? (
        <button
          type="button"
          onClick={onStartEdit}
          aria-label="Edit document"
          className={cn(focusRing, "absolute right-4 bottom-[max(--spacing(5),var(--alpha-safe-bottom))] z-10 inline-flex size-14 items-center justify-center rounded-xl bg-drive-doc text-drive-icon-fg shadow-md dark:shadow-md-dark")}
        >
          <Pencil aria-hidden className="size-6" />
        </button>
      ) : (
        <DriveDocFormattingBar
          format={format}
          onFormatChange={onFormatChange}
          onOpenFormatSheet={() => onOverlayChange("format")}
          onInsert={onInsert}
        />
      )}

      <DriveDocOverlays
        activeOverlay={activeOverlay}
        format={format}
        formatTab={formatTab}
        printLayout={printLayout}
        comments={comments}
        commentDraft={commentDraft}
        replyDrafts={replyDrafts}
        headings={headings}
        wordCount={wordCount}
        charCount={charCount}
        charNoSpace={charNoSpace}
        onOverlayChange={onOverlayChange}
        onFormatTabChange={onFormatTabChange}
        onFormatChange={onFormatChange}
        onInsert={onInsert}
        onCommentDraftChange={onCommentDraftChange}
        onAddComment={onAddComment}
        onToggleResolveComment={onToggleResolveComment}
        onReplyDraftChange={onReplyDraftChange}
        onReplyComment={onReplyComment}
        onJumpHeading={onJumpHeading}
        onTogglePrintLayout={onTogglePrintLayout}
        onOpenFind={() => { onOverlayChange(null); onFindOpenChange(true); }}
        onExport={onExport}
        onOpenDetails={onOpenDetails}
      />
    </div>
  );
}
