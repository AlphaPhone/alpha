import { useCallback } from "react";
import { ArrowLeft, ArrowRight, ChevronLeft, ChevronRight, Copy, Image as ImageIcon, Layout, MessageSquareText, Palette, Plus, Presentation, Shapes, StickyNote, Trash2, Type, UserPlus, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { type DriveEditorCommentHandlers, type DriveEditorFooterHandlers, driveBarBtn as barBtn, driveParts, driveSheetRow as sheetRow } from "./driveShared.tsx";

const {
  BottomSheet: DriveBottomSheet,
  EditorFrame: DriveEditorFrame,
  EditorMoreFooter: DriveEditorMoreFooter,
  EditorTrailingButtons: DriveEditorTrailingButtons,
  SimpleCommentsSheet: DriveSimpleCommentsSheet,
} = driveParts;
import type { DriveSlideComment, DriveSlideData, DriveSlideLayoutOption, DriveSlideTheme } from "./driveTypes.ts";

const SLIDE_THEME_SURFACE: Record<DriveSlideTheme, string> = {
  paper: "bg-drive-icon-fg text-drive-mark-fg",
  midnight: "bg-drive-slide-midnight text-drive-icon-fg",
  amber: "bg-drive-slide-amber text-drive-mark-fg",
  forest: "bg-drive-slide-forest text-drive-slide-forest-fg",
};

const SLIDE_THEMES: readonly { id: DriveSlideTheme; label: string; swatchClass: string }[] = [
  { id: "paper", label: "Paper", swatchClass: "bg-drive-icon-fg" },
  { id: "midnight", label: "Midnight", swatchClass: "bg-drive-slide-midnight" },
  { id: "amber", label: "Amber", swatchClass: "bg-drive-slide-amber" },
  { id: "forest", label: "Forest", swatchClass: "bg-drive-slide-forest" },
];

/** Supported Slides insertion actions. */
export type DriveSlideInsertKind = "text" | "image" | "shape" | "comment";

/** Active sheet inside the Google Slides editor. */
export type DriveSlideOverlay = "insert" | "comments" | "slideActions" | "newSlideLayout" | "background" | "more" | null;

export type DriveSlidesEditorProps = DriveEditorCommentHandlers & DriveEditorFooterHandlers & {
  /** Presentation title. */
  title: string;
  /** Slides in the deck. */
  slides: readonly DriveSlideData[];
  /** Zero-based index of the active slide. */
  activeSlideIndex: number;
  /** Deck master layout options offered strictly when adding a new slide. */
  layouts: readonly DriveSlideLayoutOption[];
  /** Presentation comments. */
  comments: readonly DriveSlideComment[];
  /** Draft comment input text. */
  commentDraft: string;
  /** Whether the Speaker notes tray is open. */
  notesOpen: boolean;
  /** Whether full-screen dark Present mode is active. */
  presentMode: boolean;
  /** Whether the Present mode top/bottom HUD is visible. */
  presentHudVisible: boolean;
  /** Active overlay sheet inside the editor. */
  activeOverlay: DriveSlideOverlay;
  /** Optional conflict notice when remote revision diverged. */
  conflictMessage?: string;
  /** Closes the Slides editor. */
  onClose: () => void;
  /** Opens rename dialog for the presentation title; given only when the presentation can be renamed. */
  onRenameTitle?: () => void;
  /** Selects a slide thumbnail by index. */
  onSelectSlide: (index: number) => void;
  /** Updates the active slide's title. */
  onSlideTitleChange: (title: string) => void;
  /** Updates the active slide's body text. */
  onSlideBodyChange: (body: string) => void;
  /** Updates the active slide's speaker notes. */
  onSlideNotesChange: (notes: string) => void;
  /** Updates the active slide's background color theme. */
  onChangeSlideBackground: (theme: DriveSlideTheme) => void;
  /** Adds a new slide with the chosen master layout. */
  onAddSlideWithLayout: (layoutId: string) => void;
  /** Moves the active slide left (-1) or right (+1). */
  onMoveSlide: (delta: -1 | 1) => void;
  /** Duplicates the active slide. */
  onDuplicateSlide: () => void;
  /** Deletes the active slide. */
  onDeleteSlide: () => void;
  /** Executes a slide insert action. */
  onInsert: (kind: DriveSlideInsertKind) => void;
  /** Toggles Speaker notes visibility. */
  onToggleNotes: () => void;
  /** Enters or exits Present mode. */
  onPresentModeChange: (presenting: boolean) => void;
  /** Toggles the HUD overlay in Present mode. */
  onTogglePresentHud: () => void;
  /** Opens or closes an editor sheet. */
  onOverlayChange: (overlay: DriveSlideOverlay) => void;
};

function DriveSlideOverlays({
  activeOverlay,
  safeIdx,
  slide,
  slideCount,
  layouts,
  comments,
  commentDraft,
  notesOpen,
  onOverlayChange,
  onInsert,
  onCommentDraftChange,
  onAddComment,
  onToggleResolveComment,
  onMoveSlide,
  onDuplicateSlide,
  onDeleteSlide,
  onChangeSlideBackground,
  onAddSlideWithLayout,
  onToggleNotes,
  onShare,
  onExport,
  onOpenDetails,
}: {
  activeOverlay: DriveSlideOverlay;
  safeIdx: number;
  slide: DriveSlideData;
  slideCount: number;
  layouts: readonly DriveSlideLayoutOption[];
  comments: readonly DriveSlideComment[];
  commentDraft: string;
  notesOpen: boolean;
  onOverlayChange: (overlay: DriveSlideOverlay) => void;
  onInsert: (kind: DriveSlideInsertKind) => void;
  onCommentDraftChange: (text: string) => void;
  onAddComment: () => void;
  onToggleResolveComment: (commentId: string) => void;
  onMoveSlide: (delta: -1 | 1) => void;
  onDuplicateSlide: () => void;
  onDeleteSlide: () => void;
  onChangeSlideBackground: (theme: DriveSlideTheme) => void;
  onAddSlideWithLayout: (layoutId: string) => void;
  onToggleNotes: () => void;
  onShare: () => void;
  onExport: () => void;
  onOpenDetails: () => void;
}) {
  const closeOverlay = () => onOverlayChange(null);

  if (activeOverlay === "insert") {
    return (
      <DriveBottomSheet label="Insert into slide" title="Insert" onClose={closeOverlay}>
        <button type="button" onClick={() => onInsert("text")} className={sheetRow}><Type aria-hidden className="size-5 text-drive-muted" /><span>Text box</span></button>
        <button type="button" onClick={() => onInsert("image")} className={sheetRow}><ImageIcon aria-hidden className="size-5 text-drive-muted" /><span>Image</span></button>
        <button type="button" onClick={() => onInsert("shape")} className={sheetRow}><Shapes aria-hidden className="size-5 text-drive-muted" /><span>Shape</span></button>
        <button type="button" onClick={() => onInsert("comment")} className={sheetRow}><MessageSquareText aria-hidden className="size-5 text-drive-muted" /><span>Comment</span></button>
      </DriveBottomSheet>
    );
  }
  if (activeOverlay === "comments") {
    return (
      <DriveSimpleCommentsSheet
        label="Slide comments"
        comments={comments}
        headerOf={(comment) => `${comment.author} · Slide ${comment.slideNumber}`}
        ariaLabel="Add slide comment"
        placeholder={`Comment on slide ${safeIdx + 1}`}
        commentDraft={commentDraft}
        onCommentDraftChange={onCommentDraftChange}
        onAddComment={onAddComment}
        onToggleResolveComment={onToggleResolveComment}
        onClose={closeOverlay}
      />
    );
  }
  if (activeOverlay === "slideActions") {
    return (
      <DriveBottomSheet label={`Slide ${safeIdx + 1} options`} title={`Slide ${safeIdx + 1}`} onClose={closeOverlay}>
        {safeIdx > 0 ? <button type="button" onClick={() => onMoveSlide(-1)} className={sheetRow}><ArrowLeft aria-hidden className="size-5 text-drive-muted" /><span>Move left</span></button> : null}
        {safeIdx < slideCount - 1 ? <button type="button" onClick={() => onMoveSlide(1)} className={sheetRow}><ArrowRight aria-hidden className="size-5 text-drive-muted" /><span>Move right</span></button> : null}
        <button type="button" onClick={() => onOverlayChange("background")} className={sheetRow}><Palette aria-hidden className="size-5 text-drive-muted" /><span>Background color</span></button>
        <button type="button" onClick={onDuplicateSlide} className={sheetRow}><Copy aria-hidden className="size-5 text-drive-muted" /><span>Duplicate slide</span></button>
        {slideCount > 1 ? <button type="button" onClick={onDeleteSlide} className={cn(sheetRow, "text-drive-danger")}><Trash2 aria-hidden className="size-5" /><span>Delete slide</span></button> : null}
      </DriveBottomSheet>
    );
  }
  if (activeOverlay === "background") {
    return (
      <DriveBottomSheet label="Slide background color" title="Background color" sheetClassName="gap-3 px-5 pb-[max(--spacing(5),var(--alpha-safe-bottom))]" onClose={closeOverlay}>
        <div className="flex items-center justify-center gap-4 py-2">
          {SLIDE_THEMES.map((option) => (
            <button
              key={option.id}
              type="button"
              aria-label={`Background ${option.label}`}
              aria-pressed={slide.theme === option.id}
              onClick={() => onChangeSlideBackground(option.id)}
              className={cn(
                focusRing,
                "size-10 rounded-full border-2",
                option.swatchClass,
                slide.theme === option.id ? "border-drive-accent ring-2 ring-drive-bg ring-inset" : "border-drive-border",
              )}
            />
          ))}
        </div>
      </DriveBottomSheet>
    );
  }
  if (activeOverlay === "newSlideLayout") {
    return (
      <DriveBottomSheet label="New slide layout" title="Add slide" scrollable onClose={closeOverlay}>
        {layouts.map((layout) => (
          <button key={layout.id} type="button" onClick={() => onAddSlideWithLayout(layout.id)} className={sheetRow}>
            <Layout aria-hidden className="size-5 text-drive-muted" />
            <span>{layout.displayName}</span>
          </button>
        ))}
      </DriveBottomSheet>
    );
  }
  if (activeOverlay === "more") {
    return (
      <DriveBottomSheet label="Presentation options" onClose={closeOverlay}>
        <button type="button" onClick={onShare} className={sheetRow}><UserPlus aria-hidden className="size-5 text-drive-muted" /><span>Share</span></button>
        <button type="button" onClick={onToggleNotes} className={sheetRow}><StickyNote aria-hidden className="size-5 text-drive-muted" /><span>{notesOpen ? "Hide speaker notes" : "Show speaker notes"}</span></button>
        <button type="button" onClick={() => onOverlayChange("background")} className={sheetRow}><Palette aria-hidden className="size-5 text-drive-muted" /><span>Background color</span></button>
        <DriveEditorMoreFooter onExport={onExport} onOpenDetails={onOpenDetails} />
      </DriveBottomSheet>
    );
  }
  return null;
}

/**
 * Full-screen Google Slides editor and dark Present mode: clean 16:9 canvas with zero floating chips,
 * filmstrip with tap-active-thumbnail actions, New Slide master layout picker, Background color picker,
 * and Speaker Notes tray.
 */
export function DriveSlidesEditor({
  title,
  slides,
  activeSlideIndex,
  layouts,
  comments,
  commentDraft,
  notesOpen,
  presentMode,
  presentHudVisible,
  activeOverlay,
  conflictMessage,
  onClose,
  onRenameTitle,
  onSelectSlide,
  onSlideTitleChange,
  onSlideBodyChange,
  onSlideNotesChange,
  onChangeSlideBackground,
  onAddSlideWithLayout,
  onMoveSlide,
  onDuplicateSlide,
  onDeleteSlide,
  onInsert,
  onToggleNotes,
  onPresentModeChange,
  onTogglePresentHud,
  onOverlayChange,
  onCommentDraftChange,
  onAddComment,
  onToggleResolveComment,
  onShare,
  onExport,
  onOpenDetails,
  onRefreshConflict,
}: DriveSlidesEditorProps) {
  const focusPresent = useCallback((node: HTMLDivElement | null) => {
    node?.focus();
  }, []);
  const safeIdx = Math.min(Math.max(0, activeSlideIndex), Math.max(0, slides.length - 1));
  const slide = slides[safeIdx] ?? { id: "empty", theme: "paper" as const, title: "", body: "", notes: "" };
  const surfaceClass = SLIDE_THEME_SURFACE[slide.theme];

  if (presentMode) {
    return (
      <div
        ref={focusPresent}
        tabIndex={-1}
        data-alpha-covers-assistant=""
        onKeyDown={(event) => {
          if (event.key === "Escape") {
            event.stopPropagation();
            onPresentModeChange(false);
          }
        }}
        className="absolute inset-0 z-alert flex flex-col bg-drive-theater-bg text-drive-theater-fg outline-none"
      >
        {presentHudVisible ? (
          <div className="flex shrink-0 items-center justify-between px-3 pt-[max(--spacing(3),var(--alpha-safe-top))] pb-2">
            <span className="text-sm font-semibold tabular-nums">
              Slide {safeIdx + 1} of {slides.length}
            </span>
            <div className="flex items-center gap-1">
              <button type="button" onClick={onToggleNotes} aria-label="Toggle speaker notes" className={cn(focusRing, "inline-flex size-10 items-center justify-center rounded-full text-drive-theater-fg hover:bg-drive-theater-fg/12")}>
                <StickyNote aria-hidden className="size-5" />
              </button>
              <button type="button" onClick={() => onPresentModeChange(false)} aria-label="Exit presentation" className={cn(focusRing, "inline-flex size-10 items-center justify-center rounded-full text-drive-theater-fg hover:bg-drive-theater-fg/12")}>
                <X aria-hidden className="size-5.5" />
              </button>
            </div>
          </div>
        ) : null}

        <div role="presentation" onClick={onTogglePresentHud} className="relative flex min-h-0 flex-1 items-center justify-center p-4">
          <div className={cn("flex aspect-16/9 w-full flex-col justify-center gap-2 overflow-hidden rounded-md px-5.5 py-5 shadow-lg", surfaceClass)}>
            <div className="text-panel-title font-bold">{slide.title}</div>
            <div className="text-sm leading-normal whitespace-pre-line opacity-90">{slide.body}</div>
          </div>
        </div>

        {notesOpen ? (
          <div className="shrink-0 bg-drive-theater-surface px-4 py-2.5 text-meta text-drive-theater-muted">
            {slide.notes || "No speaker notes"}
          </div>
        ) : null}

        {presentHudVisible ? (
          <div className="flex shrink-0 items-center justify-between px-4 pt-3 pb-[max(--spacing(4),var(--alpha-safe-bottom))]">
            <button
              type="button"
              disabled={safeIdx === 0}
              onClick={() => onSelectSlide(safeIdx - 1)}
              className={cn(focusRing, "inline-flex h-8 items-center gap-1 rounded-full bg-drive-theater-pill px-3 text-xs font-semibold text-drive-theater-fg disabled:opacity-40")}
            >
              <ChevronLeft aria-hidden className="size-3.5" />
              <span>Previous</span>
            </button>
            <button
              type="button"
              disabled={safeIdx >= slides.length - 1}
              onClick={() => onSelectSlide(safeIdx + 1)}
              className={cn(focusRing, "inline-flex h-8 items-center gap-1 rounded-full bg-drive-theater-pill px-3 text-xs font-semibold text-drive-theater-fg disabled:opacity-40")}
            >
              <span>Next</span>
              <ChevronRight aria-hidden className="size-3.5" />
            </button>
          </div>
        ) : null}
      </div>
    );
  }

  return (
    <DriveEditorFrame
      conflictMessage={conflictMessage}
      onRefreshConflict={onRefreshConflict}
      header={(
        <>
          <button type="button" onClick={onClose} aria-label="Back" className={barBtn}><ArrowLeft aria-hidden className="size-5.5" /></button>
          <button type="button" disabled={!onRenameTitle} onClick={onRenameTitle} className={cn(focusRing, "min-w-0 flex-1 truncate rounded-md px-1.5 py-1 text-left text-md font-medium enabled:hover:bg-drive-fg/6")}>
            {title}
          </button>
          <button type="button" onClick={() => onPresentModeChange(true)} aria-label="Present" className={barBtn}><Presentation aria-hidden className="size-4.5" /></button>
          <DriveEditorTrailingButtons activeOverlay={activeOverlay} onOverlayChange={onOverlayChange} />
        </>
      )}
    >

      <div className="flex min-h-0 flex-1 flex-col items-center justify-center bg-drive-surface-low p-4">
        <div className={cn("relative flex aspect-16/9 w-full flex-col justify-center gap-2 overflow-hidden rounded-md px-5.5 py-5 shadow-md dark:shadow-md-dark", surfaceClass)}>
          <input
            type="text"
            aria-label="Slide title"
            readOnly={!slide.textIds?.title}
            value={slide.title}
            onChange={(event) => onSlideTitleChange(event.target.value)}
            className="w-full rounded-box border border-dashed border-transparent bg-transparent px-1 py-0.5 text-lead font-bold outline-none focus:border-drive-slide"
          />
          <textarea
            aria-label="Slide body"
            readOnly={!slide.textIds?.body}
            value={slide.body}
            onChange={(event) => onSlideBodyChange(event.target.value)}
            className="w-full flex-1 resize-none rounded-box border border-dashed border-transparent bg-transparent p-1 text-meta leading-details opacity-90 outline-none focus:border-drive-slide"
          />
        </div>
      </div>

      {notesOpen ? (
        <div className="flex shrink-0 flex-col gap-1 border-t border-drive-border bg-drive-bg px-3.5 py-2">
          <label htmlFor="drive-speaker-notes" className="text-badge font-semibold text-drive-muted">
            Speaker notes
          </label>
          <textarea
            id="drive-speaker-notes"
            placeholder="Add speaker notes..."
            readOnly={!slide.textIds?.notes}
            value={slide.notes}
            onChange={(event) => onSlideNotesChange(event.target.value)}
            className="min-h-13 w-full resize-none rounded-md border border-drive-border bg-drive-surface-low px-2 py-1.5 text-meta text-drive-fg outline-none focus:border-drive-accent"
          />
        </div>
      ) : null}

      <div className="flex shrink-0 items-center gap-2 overflow-x-auto border-t border-drive-border bg-drive-surface px-4 pt-2.5 pb-[max(--spacing(3),var(--alpha-safe-bottom))]">
        {slides.map((entry, index) => {
          const active = index === safeIdx;
          return (
            <button
              key={entry.id}
              type="button"
              onClick={() => (active ? onOverlayChange("slideActions") : onSelectSlide(index))}
              className={cn(
                focusRing,
                "relative flex aspect-16/9 w-19 shrink-0 flex-col justify-center overflow-hidden rounded-box border-2 px-1.5 py-1 text-left",
                SLIDE_THEME_SURFACE[entry.theme],
                active ? "border-drive-slide ring-1 ring-drive-slide" : "border-drive-border",
              )}
            >
              <span className="sr-only">Slide </span>
              <span className="absolute top-0.5 left-1 text-camera-badge font-bold opacity-75 tabular-nums">{index + 1}</span>
              <span className="sr-only"> </span>
              <span className="truncate text-2xs font-bold">{entry.title || "Untitled"}</span>
              {active ? <span className="sr-only"> (tap for slide options)</span> : null}
            </button>
          );
        })}
        <button
          type="button"
          onClick={() => onOverlayChange("newSlideLayout")}
          aria-label="Add slide"
          className={cn(focusRing, "inline-flex aspect-16/9 w-15 shrink-0 items-center justify-center rounded-box border border-dashed border-drive-muted text-drive-muted hover:bg-drive-fg/6")}
        >
          <Plus aria-hidden className="size-4.5" />
        </button>
      </div>

      <DriveSlideOverlays
        activeOverlay={activeOverlay}
        safeIdx={safeIdx}
        slide={slide}
        slideCount={slides.length}
        layouts={layouts}
        comments={comments}
        commentDraft={commentDraft}
        notesOpen={notesOpen}
        onOverlayChange={onOverlayChange}
        onInsert={onInsert}
        onCommentDraftChange={onCommentDraftChange}
        onAddComment={onAddComment}
        onToggleResolveComment={onToggleResolveComment}
        onMoveSlide={onMoveSlide}
        onDuplicateSlide={onDuplicateSlide}
        onDeleteSlide={onDeleteSlide}
        onChangeSlideBackground={onChangeSlideBackground}
        onAddSlideWithLayout={onAddSlideWithLayout}
        onToggleNotes={onToggleNotes}
        onShare={onShare}
        onExport={onExport}
        onOpenDetails={onOpenDetails}
      />
    </DriveEditorFrame>
  );
}
