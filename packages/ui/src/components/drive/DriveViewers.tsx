import { type ReactNode, type Ref, useCallback } from "react";
import { ArrowLeft, Captions, ChevronDown, ChevronUp, Download, ExternalLink, Gauge, Info, Maximize2, Minimize2, MoreVertical, Pause, Play, RotateCcw, RotateCw, Search, UserPlus, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { DriveFilePreviewThumb, DriveFileTypeIcon } from "./DriveIcons.tsx";
import type { DriveFileKind, DrivePdfPage, DriveVideoCaption } from "./driveTypes.ts";

const barBtn = cn(
  focusRing,
  "inline-flex size-9.5 min-w-9.5 shrink-0 items-center justify-center rounded-full text-drive-fg hover:bg-drive-fg/8 disabled:pointer-events-none disabled:opacity-40",
);

const darkBarBtn = cn(
  focusRing,
  "inline-flex size-11 min-w-11 shrink-0 items-center justify-center rounded-full text-drive-theater-fg hover:bg-drive-theater-fg/12 disabled:pointer-events-none disabled:opacity-40",
);

const sheetRow = cn(
  focusRing,
  "flex min-h-12 w-full items-center gap-4 px-5 text-left text-base text-drive-fg hover:bg-drive-surface",
);

function formatClock(seconds: number): string {
  const safe = Math.max(0, Math.floor(seconds));
  const mins = Math.floor(safe / 60);
  const secs = safe % 60;
  return `${mins}:${secs < 10 ? "0" : ""}${secs}`;
}

function highlightQuery(text: string, query: string): ReactNode {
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

export type DrivePdfViewerProps = {
  /** PDF file display name. */
  fileName: string;
  /** Rasterized page images or structured text pages to display continuously. */
  pages: readonly DrivePdfPage[];
  /** Currently focused 1-based page number shown in the fading page pill. */
  currentPage: number;
  /** Whether the floating page indicator pill is currently visible. */
  showPagePill?: boolean;
  /** Whether the in-PDF search bar is open. */
  searchOpen: boolean;
  /** Current search query string. */
  searchQuery: string;
  /** Active zero-based match index across all pages. */
  matchIndex?: number;
  /** Total match count across the PDF. */
  matchCount?: number;
  /** Closes the PDF viewer. */
  onClose: () => void;
  /** Opens the item overflow action sheet. */
  onOpenMore: () => void;
  /** Toggles the search bar. */
  onToggleSearch: () => void;
  /** Updates the PDF search query. */
  onSearchQueryChange: (query: string) => void;
  /** Steps to the previous or next search match. */
  onStepMatch?: (delta: -1 | 1) => void;
  /** Called when the user selects or scrolls onto a page. */
  onSelectPage?: (pageNumber: number) => void;
};

/**
 * Clean native Google Drive PDF viewer: continuous rasterized or text pages, clean search bar,
 * and minimal fading page-number pill with zero persistent +/- zoom or arrow chrome.
 */
export function DrivePdfViewer({
  fileName,
  pages,
  currentPage,
  showPagePill = true,
  searchOpen,
  searchQuery,
  matchIndex = 0,
  matchCount = 0,
  onClose,
  onOpenMore,
  onToggleSearch,
  onSearchQueryChange,
  onStepMatch,
  onSelectPage,
}: DrivePdfViewerProps) {
  const query = searchOpen ? searchQuery.trim() : "";

  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-13.5 shrink-0 items-center gap-0.5 border-b border-drive-border bg-drive-bg px-1 pt-[max(--spacing(2.5),var(--alpha-safe-top))] pb-1">
        <button type="button" onClick={onClose} aria-label="Back" className={barBtn}>
          <ArrowLeft aria-hidden className="size-5.5" />
        </button>
        <span className="min-w-0 flex-1 truncate px-1.5 text-md font-medium">{fileName}</span>
        <button type="button" onClick={onToggleSearch} aria-label="Search in PDF" className={cn(barBtn, searchOpen && "bg-drive-active-pill text-drive-on-active-pill")}>
          <Search aria-hidden className="size-4.5" />
        </button>
        <button type="button" onClick={onOpenMore} aria-label="More options" className={barBtn}>
          <MoreVertical aria-hidden className="size-4.5" />
        </button>
      </header>

      {searchOpen ? (
        <div className="flex shrink-0 items-center gap-1.5 border-b border-drive-border bg-drive-surface px-2.5 py-2">
          <input
            type="search"
            aria-label="Search in PDF"
            placeholder="Search in PDF"
            value={searchQuery}
            onChange={(event) => onSearchQueryChange(event.target.value)}
            className="h-8.5 min-w-0 flex-1 rounded-md border border-drive-border bg-drive-bg px-2.5 text-snippet text-drive-fg outline-none focus:border-drive-accent"
          />
          {query ? <span className="text-xs whitespace-nowrap text-drive-muted tabular-nums">{matchCount > 0 ? `${matchIndex + 1}/${matchCount}` : "0"}</span> : null}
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
          <button type="button" onClick={onToggleSearch} aria-label="Close search" className={cn(focusRing, "inline-flex size-8 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
            <X aria-hidden className="size-4" />
          </button>
        </div>
      ) : null}

      <div className="relative flex min-h-0 flex-1 flex-col items-center gap-3.5 overflow-y-auto bg-drive-surface-high px-3.5 pt-3.5 pb-19">
        {pages.map((page) => {
          const active = page.pageNumber === currentPage;
          return (
            <article
              key={page.pageNumber}
              tabIndex={onSelectPage ? 0 : undefined}
              aria-current={active ? "page" : undefined}
              onClick={() => onSelectPage?.(page.pageNumber)}
              onKeyDown={onSelectPage ? (event) => {
                if (event.key === "Enter" || event.key === " ") {
                  event.preventDefault();
                  onSelectPage(page.pageNumber);
                }
              } : undefined}
              className={cn(
                focusRing,
                "flex w-full flex-col gap-2.5 overflow-hidden rounded-sm bg-drive-icon-fg text-drive-mark-fg shadow-sm",
                active && "ring-2 ring-drive-accent",
              )}
            >
              {page.imageUrl ? (
                <img src={page.imageUrl} alt={`${fileName} page ${page.pageNumber}`} className="block w-full" />
              ) : (
                <div className="flex flex-col gap-2.5 p-5 text-sm">
                  {page.title ? <div className="text-md font-bold">{highlightQuery(page.title, query)}</div> : null}
                  {page.body ? <div className="leading-message whitespace-pre-line">{highlightQuery(page.body, query)}</div> : null}
                  <div className="text-right text-2xs text-drive-mark-fg/65">
                    Page {page.pageNumber} of {pages.length}
                  </div>
                </div>
              )}
            </article>
          );
        })}
      </div>

      {showPagePill && pages.length > 0 ? (
        <div className="pointer-events-none absolute bottom-4.5 left-1/2 z-10 -translate-x-1/2 rounded-full bg-drive-theater-bg/90 px-3 py-1.5 text-fine font-semibold whitespace-nowrap text-drive-theater-fg tabular-nums">
          {currentPage} / {pages.length}
        </div>
      ) : null}
    </div>
  );
}

export type DriveVideoViewerProps = {
  /** Video file display name. */
  fileName: string;
  /** Optional playable media stream/blob URL. */
  mediaUrl?: string;
  /** Optional ref attached to the underlying HTMLVideoElement so the shell can synchronize play/pause/seek/rate. */
  videoRef?: Ref<HTMLVideoElement>;
  /** Optional custom media element slot overriding the default `<video>` renderer. */
  mediaSlot?: ReactNode;
  /** Current playback position in seconds. */
  positionSeconds: number;
  /** Total video duration in seconds. */
  durationSeconds: number;
  /** Whether playback is active. */
  playing: boolean;
  /** Current playback speed multiplier (adjusted strictly inside `⋮`). */
  playbackSpeed: number;
  /** True strictly when a matching sidecar .vtt or .srt file exists in the same folder. */
  hasSidecarCaptions: boolean;
  /** Whether sidecar captions are toggled on. */
  captionsEnabled: boolean;
  /** Sidecar caption cues when available. */
  captions?: readonly DriveVideoCaption[];
  /** Whether theater fullscreen expansion is active. */
  fullscreen: boolean;
  /** Whether the `⋮` playback options sheet is open. */
  moreOpen: boolean;
  /** Closes the video viewer. */
  onClose: () => void;
  /** Toggles play or pause. */
  onTogglePlay: () => void;
  /** Seeks to a specific position in seconds. */
  onSeek: (seconds: number) => void;
  /** Skips backward (-10) or forward (+10) seconds. */
  onSkip: (deltaSeconds: number) => void;
  /** Called by the `<video>` element as playback progresses. */
  onTimeUpdate?: (seconds: number) => void;
  /** Called by the `<video>` element once media duration metadata is loaded. */
  onLoadedMetadata?: (durationSeconds: number) => void;
  /** Called by the `<video>` element when playback reaches the end. */
  onEnded?: () => void;
  /** Toggles sidecar closed captions. */
  onToggleCaptions: () => void;
  /** Toggles fullscreen mode. */
  onToggleFullscreen: () => void;
  /** Opens or closes the `⋮` options sheet. */
  onMoreOpenChange: (open: boolean) => void;
  /** Cycles playback speed from inside the `⋮` options sheet. */
  onCycleSpeed: () => void;
  /** Downloads the video file. */
  onDownload: () => void;
  /** Opens Details & activity for the video file. */
  onOpenDetails: () => void;
};

/**
 * Material 3 dark theater Video viewer: playback speed strictly in `⋮`, closed captions strictly gated on
 * matching sidecar `.vtt`/`.srt` files, and zero mute pill clutter.
 */
export function DriveVideoViewer({
  fileName,
  mediaUrl,
  videoRef,
  mediaSlot,
  positionSeconds,
  durationSeconds,
  playing,
  playbackSpeed,
  hasSidecarCaptions,
  captionsEnabled,
  captions = [],
  fullscreen,
  moreOpen,
  onClose,
  onTogglePlay,
  onSeek,
  onSkip,
  onTimeUpdate,
  onLoadedMetadata,
  onEnded,
  onToggleCaptions,
  onToggleFullscreen,
  onMoreOpenChange,
  onCycleSpeed,
  onDownload,
  onOpenDetails,
}: DriveVideoViewerProps) {
  const focusMore = useCallback((node: HTMLDivElement | null) => {
    node?.focus();
  }, []);
  let activeCaption = "";
  if (hasSidecarCaptions && captionsEnabled) {
    for (const cue of captions) {
      if (positionSeconds >= cue.atSeconds) activeCaption = cue.text;
    }
  }

  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-theater-bg text-drive-theater-fg">
      <header className="flex min-h-14 shrink-0 items-center gap-1 px-1.5 pt-[max(--spacing(3),var(--alpha-safe-top))] pb-1">
        <button type="button" onClick={onClose} aria-label="Back" className={darkBarBtn}>
          <ArrowLeft aria-hidden className="size-5.5" />
        </button>
        <h2 className="min-w-0 flex-1 truncate pl-1 font-sans text-md font-medium">{fileName}</h2>
        <button type="button" onClick={() => onMoreOpenChange(true)} aria-label="Playback options" className={darkBarBtn}>
          <MoreVertical aria-hidden className="size-5" />
        </button>
      </header>

      <div className="relative flex min-h-0 flex-1 items-center justify-center overflow-hidden p-3">
        <div className={cn("relative overflow-hidden bg-drive-theater-surface shadow-lg", fullscreen ? "size-full rounded-none" : "aspect-16/9 w-full rounded-option")}>
          {mediaSlot ? (
            mediaSlot
          ) : mediaUrl ? (
            <video
              ref={videoRef}
              src={mediaUrl}
              playsInline
              onTimeUpdate={onTimeUpdate ? (event) => onTimeUpdate(event.currentTarget.currentTime) : undefined}
              onLoadedMetadata={onLoadedMetadata ? (event) => {
                if (Number.isFinite(event.currentTarget.duration)) onLoadedMetadata(event.currentTarget.duration);
              } : undefined}
              onEnded={onEnded}
              className="size-full object-contain"
            />
          ) : (
            <DriveFilePreviewThumb kind="gvideo" name={fileName} />
          )}
          {activeCaption ? (
            <div className="absolute bottom-3 left-1/2 max-w-11/12 -translate-x-1/2 rounded-box bg-drive-theater-bg/85 px-2.5 py-1 text-center text-fine text-drive-theater-fg">
              {activeCaption}
            </div>
          ) : null}
        </div>
      </div>

      <div className="flex shrink-0 flex-col gap-2.5 bg-drive-theater-surface px-4 pt-3 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))]">
        <div className="flex items-center gap-2.5 text-xs text-drive-theater-muted tabular-nums">
          <span>{formatClock(positionSeconds)}</span>
          <input
            type="range"
            aria-label="Seek video"
            min={0}
            max={Math.max(1, durationSeconds)}
            value={Math.min(positionSeconds, Math.max(1, durationSeconds))}
            onChange={(event) => onSeek(Number(event.target.value))}
            className="h-1 flex-1 accent-drive-theater-accent"
          />
          <span>{formatClock(durationSeconds)}</span>
        </div>

        <div className="flex items-center justify-center gap-6">
          <button type="button" onClick={() => onSkip(-10)} aria-label="Rewind 10 seconds" className={darkBarBtn}>
            <RotateCcw aria-hidden className="size-5.5" />
          </button>
          <button
            type="button"
            onClick={onTogglePlay}
            aria-label={playing ? "Pause" : "Play"}
            className={cn(focusRing, "inline-flex size-13 items-center justify-center rounded-full bg-drive-theater-accent text-drive-theater-on-accent")}
          >
            {playing ? <Pause aria-hidden className="size-6" /> : <Play aria-hidden className="size-6 fill-current" />}
          </button>
          <button type="button" onClick={() => onSkip(10)} aria-label="Forward 10 seconds" className={darkBarBtn}>
            <RotateCw aria-hidden className="size-5.5" />
          </button>
        </div>

        <div className="flex items-center justify-center gap-2">
          {hasSidecarCaptions ? (
            <button
              type="button"
              onClick={onToggleCaptions}
              aria-label="Toggle captions"
              aria-pressed={captionsEnabled}
              className={cn(
                focusRing,
                "inline-flex h-8 items-center gap-1.25 rounded-full px-3 text-xs font-semibold",
                captionsEnabled ? "bg-drive-active-pill text-drive-on-active-pill" : "bg-drive-theater-pill text-drive-theater-fg",
              )}
            >
              <Captions aria-hidden className="size-3.5" />
              <span>CC</span>
            </button>
          ) : null}
          <button
            type="button"
            onClick={onToggleFullscreen}
            aria-label={fullscreen ? "Exit fullscreen" : "Enter fullscreen"}
            aria-pressed={fullscreen}
            className={cn(
              focusRing,
              "inline-flex h-8 items-center gap-1.25 rounded-full px-3 text-xs font-semibold",
              fullscreen ? "bg-drive-active-pill text-drive-on-active-pill" : "bg-drive-theater-pill text-drive-theater-fg",
            )}
          >
            {fullscreen ? <Minimize2 aria-hidden className="size-3.5" /> : <Maximize2 aria-hidden className="size-3.5" />}
          </button>
        </div>
      </div>

      {moreOpen ? (
        <div
          role="presentation"
          onClick={() => onMoreOpenChange(false)}
          onKeyDown={(event) => {
            if (event.key === "Escape") {
              event.stopPropagation();
              onMoreOpenChange(false);
            }
          }}
          className="absolute inset-0 z-dialog flex flex-col justify-end bg-foreground/35 dark:bg-background/60"
        >
          <div ref={focusMore} tabIndex={-1} role="dialog" aria-modal="true" aria-label="Video options" onClick={(event) => event.stopPropagation()} className="flex flex-col rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] text-drive-fg shadow-lift outline-none dark:shadow-lift-dark">
            <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 rounded-full bg-drive-border" />
            <button type="button" onClick={onCycleSpeed} className={sheetRow}>
              <Gauge aria-hidden className="size-5 text-drive-muted" />
              <span className="flex-1">Playback speed</span>
              <span className="text-drive-muted tabular-nums">{playbackSpeed}×</span>
            </button>
            <button type="button" onClick={onDownload} className={sheetRow}>
              <Download aria-hidden className="size-5 text-drive-muted" />
              <span>Download</span>
            </button>
            <button type="button" onClick={onOpenDetails} className={sheetRow}>
              <Info aria-hidden className="size-5 text-drive-muted" />
              <span>Details &amp; activity</span>
            </button>
          </div>
        </div>
      ) : null}
    </div>
  );
}

export type DriveAudioViewerProps = {
  /** Audio file display name. */
  fileName: string;
  /** Optional playable audio stream/blob URL. */
  mediaUrl?: string;
  /** Optional ref attached to the underlying HTMLAudioElement so the shell can synchronize play/pause/seek. */
  audioRef?: Ref<HTMLAudioElement>;
  /** Optional custom audio element slot overriding the default `<audio>` element. */
  mediaSlot?: ReactNode;
  /** Optional cover art URL when available from file metadata. */
  coverUrl?: string;
  /** Current playback position in seconds. */
  positionSeconds: number;
  /** Total audio duration in seconds. */
  durationSeconds: number;
  /** Whether playback is active. */
  playing: boolean;
  /** Closes the audio viewer. */
  onClose: () => void;
  /** Opens overflow actions for the audio file. */
  onOpenMore: () => void;
  /** Toggles play or pause. */
  onTogglePlay: () => void;
  /** Seeks to a specific position in seconds. */
  onSeek: (seconds: number) => void;
  /** Skips backward (-10) or forward (+10) seconds. */
  onSkip: (deltaSeconds: number) => void;
  /** Called by the `<audio>` element as playback progresses. */
  onTimeUpdate?: (seconds: number) => void;
  /** Called by the `<audio>` element once media duration metadata is loaded. */
  onLoadedMetadata?: (durationSeconds: number) => void;
  /** Called by the `<audio>` element when playback reaches the end. */
  onEnded?: () => void;
};

/** Clean minimal Audio viewer: icon/art, filename, scrubber, and play/pause transport (no fake waveform or bitrate). */
export function DriveAudioViewer({
  fileName,
  mediaUrl,
  audioRef,
  mediaSlot,
  coverUrl,
  positionSeconds,
  durationSeconds,
  playing,
  onClose,
  onOpenMore,
  onTogglePlay,
  onSeek,
  onSkip,
  onTimeUpdate,
  onLoadedMetadata,
  onEnded,
}: DriveAudioViewerProps) {
  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-13.5 shrink-0 items-center gap-0.5 border-b border-drive-border bg-drive-bg px-1 pt-[max(--spacing(2.5),var(--alpha-safe-top))] pb-1">
        <button type="button" onClick={onClose} aria-label="Back" className={barBtn}>
          <ArrowLeft aria-hidden className="size-5.5" />
        </button>
        <span className="min-w-0 flex-1 truncate px-1.5 text-md font-medium">{fileName}</span>
        <button type="button" onClick={onOpenMore} aria-label="More options" className={barBtn}>
          <MoreVertical aria-hidden className="size-4.5" />
        </button>
      </header>

      {mediaSlot ? (
        mediaSlot
      ) : mediaUrl ? (
        <audio
          ref={audioRef}
          src={mediaUrl}
          preload="metadata"
          onTimeUpdate={onTimeUpdate ? (event) => onTimeUpdate(event.currentTarget.currentTime) : undefined}
          onLoadedMetadata={onLoadedMetadata ? (event) => {
            if (Number.isFinite(event.currentTarget.duration)) onLoadedMetadata(event.currentTarget.duration);
          } : undefined}
          onEnded={onEnded}
          className="hidden"
        />
      ) : null}

      <div className="flex flex-1 flex-col items-center justify-center bg-drive-surface-low px-5 py-6">
        <div className="flex w-full max-w-80 flex-col items-center gap-4 rounded-tile border border-drive-border bg-drive-bg px-5 py-6 shadow-sm">
          <div className="flex size-18 items-center justify-center overflow-hidden rounded-tile bg-drive-surface">
            {coverUrl ? (
              <img src={coverUrl} alt={fileName} className="size-full object-cover" />
            ) : (
              <DriveFileTypeIcon kind="gaudio" className="size-9" />
            )}
          </div>
          <div className="w-full truncate text-center text-md font-semibold text-drive-fg">{fileName}</div>
          <div className="flex w-full items-center gap-2.5 text-xs text-drive-muted tabular-nums">
            <span>{formatClock(positionSeconds)}</span>
            <input
              type="range"
              aria-label="Seek audio"
              min={0}
              max={Math.max(1, durationSeconds)}
              value={Math.min(positionSeconds, Math.max(1, durationSeconds))}
              onChange={(event) => onSeek(Number(event.target.value))}
              className="h-1 flex-1 accent-drive-accent"
            />
            <span>{formatClock(durationSeconds)}</span>
          </div>
          <div className="flex items-center justify-center gap-6">
            <button type="button" onClick={() => onSkip(-10)} aria-label="Rewind 10 seconds" className={barBtn}>
              <RotateCcw aria-hidden className="size-5" />
            </button>
            <button
              type="button"
              onClick={onTogglePlay}
              aria-label={playing ? "Pause" : "Play"}
              className={cn(focusRing, "inline-flex size-13 items-center justify-center rounded-full bg-drive-accent text-drive-on-accent")}
            >
              {playing ? <Pause aria-hidden className="size-6" /> : <Play aria-hidden className="size-6 fill-current" />}
            </button>
            <button type="button" onClick={() => onSkip(10)} aria-label="Forward 10 seconds" className={barBtn}>
              <RotateCw aria-hidden className="size-5" />
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}

export type DriveImageViewerProps = {
  /** Image file display name. */
  fileName: string;
  /** Image source URL. */
  imageUrl?: string;
  /** Current zoom scale factor (e.g. 1 or 2). */
  zoom: number;
  /** Whether top chrome is visible. */
  chromeVisible?: boolean;
  /** Closes the image viewer. */
  onClose: () => void;
  /** Opens Share screen for the image. */
  onShare: () => void;
  /** Opens overflow action sheet (containing Star and other actions). */
  onOpenMore: () => void;
  /** Toggles image zoom (double-tap when `onToggleChrome` is provided, or single-tap otherwise). */
  onToggleZoom: () => void;
  /** Toggles top chrome visibility on single tap so hidden chrome can always be restored. */
  onToggleChrome?: () => void;
};

/** Clean dark-canvas Image viewer with tap chrome / double-tap zoom and zero floating bottom zoom/Star pills. */
export function DriveImageViewer({
  fileName,
  imageUrl,
  zoom,
  chromeVisible = true,
  onClose,
  onShare,
  onOpenMore,
  onToggleZoom,
  onToggleChrome,
}: DriveImageViewerProps) {
  const showChrome = chromeVisible || !onToggleChrome;

  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-theater-bg text-drive-theater-fg">
      {showChrome ? (
        <header className="flex min-h-14 shrink-0 items-center gap-1 px-1.5 pt-[max(--spacing(3),var(--alpha-safe-top))] pb-1">
          <button type="button" onClick={onClose} aria-label="Back" className={darkBarBtn}>
            <ArrowLeft aria-hidden className="size-5.5" />
          </button>
          <h2 className="min-w-0 flex-1 truncate pl-1 font-sans text-md font-medium">{fileName}</h2>
          <button type="button" onClick={onShare} aria-label="Share" className={darkBarBtn}>
            <UserPlus aria-hidden className="size-5" />
          </button>
          <button type="button" onClick={onOpenMore} aria-label="More options" className={darkBarBtn}>
            <MoreVertical aria-hidden className="size-5" />
          </button>
        </header>
      ) : null}

      <button
        type="button"
        aria-label={onToggleChrome ? (chromeVisible ? `Hide controls for ${fileName}` : `Show controls for ${fileName}`) : `Zoom ${fileName}`}
        onClick={onToggleChrome ?? onToggleZoom}
        onDoubleClick={onToggleChrome ? onToggleZoom : undefined}
        className="relative flex min-h-0 flex-1 items-center justify-center overflow-hidden p-3"
      >
        <div
          className="aspect-4/3 w-full max-w-88 overflow-hidden rounded-option transition-transform duration-base ease-standard"
          style={{ transform: `scale(${zoom})` }}
        >
          {imageUrl ? (
            <img src={imageUrl} alt={fileName} className="size-full object-contain" />
          ) : (
            <DriveFilePreviewThumb kind="gimage" name={fileName} />
          )}
        </div>
      </button>
    </div>
  );
}

export type DriveTextViewerProps = {
  /** Text or source code filename. */
  fileName: string;
  /** Plain text content rendered read-only. */
  content: string;
  /** Whether the Find bar is open. */
  findOpen: boolean;
  /** Active find query string. */
  findQuery: string;
  /** Active zero-based match index when stepping through matches. */
  matchIndex?: number;
  /** Total match count across the file. */
  matchCount?: number;
  /** Closes the text viewer. */
  onClose: () => void;
  /** Toggles the Find bar. */
  onToggleFind: () => void;
  /** Updates the find query. */
  onFindQueryChange: (query: string) => void;
  /** Steps to the previous or next search match. */
  onStepMatch?: (delta: -1 | 1) => void;
  /** Triggers "Open with" external app handoff. */
  onOpenWith: () => void;
  /** Opens overflow action sheet. */
  onOpenMore: () => void;
};

/** Clean read-only Text/Code viewer with search and "Open with" (zero line-number, wrap, or edit chrome). */
export function DriveTextViewer({
  fileName,
  content,
  findOpen,
  findQuery,
  matchIndex = 0,
  matchCount = 0,
  onClose,
  onToggleFind,
  onFindQueryChange,
  onStepMatch,
  onOpenWith,
  onOpenMore,
}: DriveTextViewerProps) {
  const query = findOpen ? findQuery.trim() : "";
  const lines: { key: string; text: string }[] = [];
  let lineOffset = 0;
  for (const line of content.split("\n")) {
    lines.push({ key: `${lineOffset}:${line.length}`, text: line });
    lineOffset += line.length + 1;
  }

  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-13.5 shrink-0 items-center gap-0.5 border-b border-drive-border bg-drive-bg px-1 pt-[max(--spacing(2.5),var(--alpha-safe-top))] pb-1">
        <button type="button" onClick={onClose} aria-label="Back" className={barBtn}>
          <ArrowLeft aria-hidden className="size-5.5" />
        </button>
        <span className="min-w-0 flex-1 truncate px-1.5 text-md font-medium">{fileName}</span>
        <button type="button" onClick={onToggleFind} aria-label="Find" className={cn(barBtn, findOpen && "bg-drive-active-pill text-drive-on-active-pill")}>
          <Search aria-hidden className="size-4.5" />
        </button>
        <button type="button" onClick={onOpenWith} aria-label="Open with" className={barBtn}>
          <ExternalLink aria-hidden className="size-4.5" />
        </button>
        <button type="button" onClick={onOpenMore} aria-label="More options" className={barBtn}>
          <MoreVertical aria-hidden className="size-4.5" />
        </button>
      </header>

      {findOpen ? (
        <div className="flex shrink-0 items-center gap-1.5 border-b border-drive-border bg-drive-surface px-2.5 py-2">
          <input
            type="search"
            aria-label="Find in file"
            placeholder="Find in file"
            value={findQuery}
            onChange={(event) => onFindQueryChange(event.target.value)}
            className="h-8.5 min-w-0 flex-1 rounded-md border border-drive-border bg-drive-bg px-2.5 text-snippet text-drive-fg outline-none focus:border-drive-accent"
          />
          {query && onStepMatch ? (
            <span className="text-xs whitespace-nowrap text-drive-muted tabular-nums">
              {matchCount > 0 ? `${matchIndex + 1}/${matchCount}` : "0"}
            </span>
          ) : null}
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
          <button type="button" onClick={onToggleFind} aria-label="Close find" className={cn(focusRing, "inline-flex size-8 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
            <X aria-hidden className="size-4" />
          </button>
        </div>
      ) : null}

      <div className="min-h-0 flex-1 overflow-auto bg-drive-bg py-3 font-mono text-meta leading-relaxed">
        {lines.map((line) => (
          <div key={line.key} className="px-3.5 whitespace-pre-wrap wrap-anywhere">
            {line.text ? highlightQuery(line.text, query) : " "}
          </div>
        ))}
      </div>
    </div>
  );
}

export type DriveHtmlViewerProps = {
  /** HTML file display name. */
  fileName: string;
  /** Raw HTML document string rendered strictly inside a sandboxed iframe. */
  htmlContent: string;
  /** Closes the HTML viewer. */
  onClose: () => void;
  /** Triggers "Open with" external app handoff. */
  onOpenWith?: () => void;
  /** Opens overflow action sheet. */
  onOpenMore: () => void;
};

/** Sandboxed HTML preview container (`sandbox=""`) preventing script execution and origin access. */
export function DriveHtmlViewer({ fileName, htmlContent, onClose, onOpenWith, onOpenMore }: DriveHtmlViewerProps) {
  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-13.5 shrink-0 items-center gap-0.5 border-b border-drive-border bg-drive-bg px-1 pt-[max(--spacing(2.5),var(--alpha-safe-top))] pb-1">
        <button type="button" onClick={onClose} aria-label="Back" className={barBtn}>
          <ArrowLeft aria-hidden className="size-5.5" />
        </button>
        <span className="min-w-0 flex-1 truncate px-1.5 text-md font-medium">{fileName}</span>
        {onOpenWith ? (
          <button type="button" onClick={onOpenWith} aria-label="Open with" className={barBtn}>
            <ExternalLink aria-hidden className="size-4.5" />
          </button>
        ) : null}
        <button type="button" onClick={onOpenMore} aria-label="More options" className={barBtn}>
          <MoreVertical aria-hidden className="size-4.5" />
        </button>
      </header>
      <iframe
        title={fileName}
        sandbox=""
        srcDoc={htmlContent}
        className="min-h-0 w-full flex-1 border-0 bg-drive-icon-fg"
      />
    </div>
  );
}

export type DriveFallbackViewerProps = {
  /** File display name. */
  fileName: string;
  /** File kind for its official icon. */
  kind: DriveFileKind;
  /** Human-readable explanation such as oversized file or unsupported format. */
  reason: string;
  /** Optional formatted file size string. */
  sizeLabel?: string;
  /** Closes the viewer. */
  onClose: () => void;
  /** Opens overflow action sheet. */
  onOpenMore: () => void;
  /** Starts downloading the file locally. */
  onDownload: () => void;
};

/** Clean fallback viewer for unplayable or oversized Drive files with a prominent Download CTA. */
export function DriveFallbackViewer({ fileName, kind, reason, sizeLabel, onClose, onOpenMore, onDownload }: DriveFallbackViewerProps) {
  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-13.5 shrink-0 items-center gap-0.5 border-b border-drive-border bg-drive-bg px-1 pt-[max(--spacing(2.5),var(--alpha-safe-top))] pb-1">
        <button type="button" onClick={onClose} aria-label="Back" className={barBtn}>
          <ArrowLeft aria-hidden className="size-5.5" />
        </button>
        <span className="min-w-0 flex-1 truncate px-1.5 text-md font-medium">{fileName}</span>
        <button type="button" onClick={onOpenMore} aria-label="More options" className={barBtn}>
          <MoreVertical aria-hidden className="size-4.5" />
        </button>
      </header>

      <div className="flex flex-1 flex-col items-center justify-center gap-3 px-8 py-12 text-center">
        <div className="flex size-18 items-center justify-center rounded-tile bg-drive-surface">
          <DriveFileTypeIcon kind={kind} className="size-10" />
        </div>
        <strong className="max-w-full truncate text-md font-semibold text-drive-fg">{fileName}</strong>
        {sizeLabel ? <span className="text-xs text-drive-muted">{sizeLabel}</span> : null}
        <p className="max-w-72 text-snippet leading-normal text-drive-muted">{reason}</p>
        <button
          type="button"
          onClick={onDownload}
          className={cn(focusRing, "mt-2 inline-flex min-h-10 items-center justify-center gap-2 rounded-full bg-drive-accent px-5 text-sm font-semibold text-drive-on-accent")}
        >
          <Download aria-hidden className="size-4.5" />
          <span>Download</span>
        </button>
      </div>
    </div>
  );
}
