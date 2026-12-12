import { useCallback } from "react";
import { AlignCenter, AlignLeft, AlignRight, ArrowDown, ArrowUp, Bold, Check, ChevronDown, Copy, Download, Info, Italic, Layers, Menu as MenuIcon, MessageSquareText, MoreVertical, Plus, Redo2, RefreshCw, Table, Trash2, Type, Undo2, UserPlus, WrapText } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { DriveBanner, DriveSubTabs } from "./DriveCollection.tsx";
import { DriveFileTypeIcon } from "./DriveIcons.tsx";
import type { DriveSheetCellFormat, DriveSheetComment, DriveSheetData } from "./driveTypes.ts";

const colLetter = (index: number): string => {
  let remaining = index;
  let result = "";
  while (remaining >= 0) {
    result = String.fromCharCode(65 + (remaining % 26)) + result;
    remaining = Math.floor(remaining / 26) - 1;
  }
  return result;
};

const indexedSheets = (sheets: readonly DriveSheetData[]) => {
  const seen = new Map<string, number>();
  return sheets.map((tab, tabIdx) => {
    const base = tab.id ?? tab.name;
    const count = seen.get(base) ?? 0;
    seen.set(base, count + 1);
    return { key: count === 0 ? base : `${base}#${count}`, tab, tabIdx };
  });
};

const CELL_FILL_CLASS: Record<NonNullable<DriveSheetCellFormat["fill"]>, string> = {
  "": "",
  green: "bg-drive-swatch-green",
  blue: "bg-drive-swatch-blue",
  amber: "bg-drive-swatch-amber",
  red: "bg-drive-swatch-red",
};

const CELL_FILL_SWATCHES: readonly { key: NonNullable<DriveSheetCellFormat["fill"]>; label: string; bgClass: string }[] = [
  { key: "", label: "None", bgClass: "bg-drive-bg" },
  { key: "green", label: "Green", bgClass: "bg-drive-swatch-green" },
  { key: "blue", label: "Blue", bgClass: "bg-drive-swatch-blue" },
  { key: "amber", label: "Yellow", bgClass: "bg-drive-swatch-amber" },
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

/** Supported sheet insertion actions. */
export type DriveSheetInsertKind = "comment" | "rowAbove" | "rowBelow" | "colLeft" | "colRight";

/** Active sheet overlay inside the Google Sheets editor. */
export type DriveSheetOverlay = "format" | "insert" | "comments" | "allSheets" | "tabMenu" | "more" | null;

export type DriveSheetsEditorProps = {
  /** Workbook display title. */
  title: string;
  /** Worksheets in the workbook. */
  sheets: readonly DriveSheetData[];
  /** Zero-based index of the active sheet tab. */
  activeTab: number;
  /** Zero-based active row index. */
  selectedRow: number;
  /** Zero-based active column index. */
  selectedCol: number;
  /** Formula bar input draft for the active cell. */
  formulaDraft: string;
  /** Whether Row 1 is frozen sticky below the column letters. */
  freezeHeader: boolean;
  /** Whether Undo is available. */
  canUndo: boolean;
  /** Whether Redo is available. */
  canRedo: boolean;
  /** Active overlay sheet inside the editor. */
  activeOverlay: DriveSheetOverlay;
  /** Active tab inside the cell Format sheet. */
  formatTab: "text" | "cell";
  /** Spreadsheet comments. */
  comments: readonly DriveSheetComment[];
  /** Draft comment input value. */
  commentDraft: string;
  /** Draft sheet name inside the active tab menu. */
  renameTabDraft: string;
  /** Optional conflict notice when remote revision diverged. */
  conflictMessage?: string;
  /** Closes the spreadsheet editor. */
  onClose: () => void;
  /** Opens rename dialog for the workbook title. */
  onRenameWorkbook: () => void;
  /** Undoes the last workbook change. */
  onUndo: () => void;
  /** Redoes an undone change. */
  onRedo: () => void;
  /** Selects a cell by row and column index. */
  onSelectCell: (row: number, col: number) => void;
  /** Updates the formula bar draft text. */
  onFormulaDraftChange: (value: string) => void;
  /** Commits the formula bar draft into the selected cell. */
  onCommitFormula: () => void;
  /** Opens or closes an editor overlay sheet. */
  onOverlayChange: (overlay: DriveSheetOverlay) => void;
  /** Switches between Text and Cell tabs in the Format sheet. */
  onFormatTabChange: (tab: "text" | "cell") => void;
  /** Updates formatting on the selected cell. */
  onCellFormatChange: (patch: Partial<DriveSheetCellFormat>) => void;
  /** Executes a sheet insertion action. */
  onInsert: (kind: DriveSheetInsertKind) => void;
  /** Switches the active worksheet tab. */
  onSwitchTab: (index: number) => void;
  /** Adds a new blank worksheet tab. */
  onAddTab: () => void;
  /** Updates the rename draft for the active sheet tab. */
  onRenameTabDraftChange: (name: string) => void;
  /** Saves the renamed active sheet tab. */
  onSaveRenameTab: () => void;
  /** Duplicates the active sheet tab. */
  onDuplicateTab: () => void;
  /** Deletes the active sheet tab. */
  onDeleteTab: () => void;
  /** Sorts rows by the active column. */
  onSortColumn: (direction: "asc" | "desc") => void;
  /** Toggles Row 1 header freeze. */
  onToggleFreezeHeader: () => void;
  /** Updates the comment draft text. */
  onCommentDraftChange: (text: string) => void;
  /** Posts a new cell comment. */
  onAddComment: () => void;
  /** Toggles resolved state on a comment. */
  onToggleResolveComment: (commentId: string) => void;
  /** Opens Share screen. */
  onShare: () => void;
  /** Opens Export / Save as sheet. */
  onExport: () => void;
  /** Opens Details & activity screen. */
  onOpenDetails: () => void;
  /** Refreshes the workbook on conflict. */
  onRefreshConflict?: () => void;
};

function DriveSheetFormatSheet({
  selectedFormat,
  formatTab,
  onFormatTabChange,
  onCellFormatChange,
  onClose,
}: {
  selectedFormat: DriveSheetCellFormat;
  formatTab: "text" | "cell";
  onFormatTabChange: (tab: "text" | "cell") => void;
  onCellFormatChange: (patch: Partial<DriveSheetCellFormat>) => void;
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
        aria-label="Format cell"
        onClick={(event) => event.stopPropagation()}
        className="flex max-h-5/6 flex-col overflow-y-auto rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] shadow-lift outline-none dark:shadow-lift-dark"
      >
        <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 shrink-0 rounded-full bg-drive-border" />
        <DriveSubTabs
          tabs={[
            { id: "text", label: "Text" },
            { id: "cell", label: "Cell" },
          ]}
          active={formatTab}
          onSelect={onFormatTabChange}
          ariaLabel="Format tabs"
        />
        {formatTab === "text" ? (
          <div className="flex gap-2 px-4 py-3.5">
            <button type="button" aria-label="Bold" aria-pressed={Boolean(selectedFormat.bold)} onClick={() => onCellFormatChange({ bold: !selectedFormat.bold })} className={cn(fmtBtn, selectedFormat.bold && "bg-drive-active-pill text-drive-on-active-pill")}>
              <Bold aria-hidden className="size-4.5" />
            </button>
            <button type="button" aria-label="Italic" aria-pressed={Boolean(selectedFormat.italic)} onClick={() => onCellFormatChange({ italic: !selectedFormat.italic })} className={cn(fmtBtn, selectedFormat.italic && "bg-drive-active-pill text-drive-on-active-pill")}>
              <Italic aria-hidden className="size-4.5" />
            </button>
            <button type="button" aria-label="Align left" aria-pressed={selectedFormat.align === "left"} onClick={() => onCellFormatChange({ align: "left" })} className={cn(fmtBtn, selectedFormat.align === "left" && "bg-drive-active-pill text-drive-on-active-pill")}>
              <AlignLeft aria-hidden className="size-4.5" />
            </button>
            <button type="button" aria-label="Align center" aria-pressed={selectedFormat.align === "center"} onClick={() => onCellFormatChange({ align: "center" })} className={cn(fmtBtn, selectedFormat.align === "center" && "bg-drive-active-pill text-drive-on-active-pill")}>
              <AlignCenter aria-hidden className="size-4.5" />
            </button>
            <button type="button" aria-label="Align right" aria-pressed={selectedFormat.align === "right"} onClick={() => onCellFormatChange({ align: "right" })} className={cn(fmtBtn, selectedFormat.align === "right" && "bg-drive-active-pill text-drive-on-active-pill")}>
              <AlignRight aria-hidden className="size-4.5" />
            </button>
          </div>
        ) : (
          <div className="flex flex-col gap-3.5 px-4 py-3.5">
            <div>
              <div className="mb-1.5 text-xs text-drive-muted">Fill color</div>
              <div className="flex flex-wrap gap-2">
                {CELL_FILL_SWATCHES.map((swatch) => (
                  <button
                    key={swatch.label}
                    type="button"
                    aria-label={`Fill ${swatch.label}`}
                    aria-pressed={(selectedFormat.fill ?? "") === swatch.key}
                    onClick={() => onCellFormatChange({ fill: swatch.key })}
                    className={cn(focusRing, "size-7 rounded-full border-2", swatch.bgClass, (selectedFormat.fill ?? "") === swatch.key ? "border-drive-accent ring-2 ring-drive-bg ring-inset" : "border-drive-border")}
                  />
                ))}
              </div>
            </div>
            <div className="flex gap-2">
              <button
                type="button"
                aria-pressed={Boolean(selectedFormat.wrap)}
                onClick={() => onCellFormatChange({ wrap: !selectedFormat.wrap })}
                className={cn(focusRing, "inline-flex h-8 items-center gap-1.5 rounded-md border px-3 text-meta font-medium", selectedFormat.wrap ? "border-transparent bg-drive-active-pill font-semibold text-drive-on-active-pill" : "border-drive-border")}
              >
                <WrapText aria-hidden className="size-3.5" />
                <span>Wrap text</span>
              </button>
              <button
                type="button"
                aria-pressed={Boolean(selectedFormat.border)}
                onClick={() => onCellFormatChange({ border: !selectedFormat.border })}
                className={cn(focusRing, "inline-flex h-8 items-center gap-1.5 rounded-md border px-3 text-meta font-medium", selectedFormat.border ? "border-transparent bg-drive-active-pill font-semibold text-drive-on-active-pill" : "border-drive-border")}
              >
                <Table aria-hidden className="size-3.5" />
                <span>Borders</span>
              </button>
            </div>
            <div>
              <div className="mb-1.5 text-xs text-drive-muted">Number format</div>
              <div className="flex flex-wrap gap-2">
                {([
                  ["", "Auto"],
                  ["currency", "Currency ($)"],
                  ["percent", "Percent (%)"],
                  ["date", "Date"],
                ] as const).map(([value, label]) => (
                  <button
                    key={label}
                    type="button"
                    aria-pressed={(selectedFormat.numFmt ?? "") === value}
                    onClick={() => onCellFormatChange({ numFmt: value })}
                    className={cn(focusRing, "h-8 rounded-md border px-3 text-meta font-medium", (selectedFormat.numFmt ?? "") === value ? "border-transparent bg-drive-active-pill font-semibold text-drive-on-active-pill" : "border-drive-border")}
                  >
                    {label}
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

function DriveSheetOverlays({
  activeOverlay,
  sheet,
  sheets,
  activeTab,
  selectedCol,
  selRef,
  selectedFormat,
  formatTab,
  freezeHeader,
  comments,
  commentDraft,
  renameTabDraft,
  onOverlayChange,
  onFormatTabChange,
  onCellFormatChange,
  onInsert,
  onSwitchTab,
  onAddTab,
  onRenameTabDraftChange,
  onSaveRenameTab,
  onDuplicateTab,
  onDeleteTab,
  onSortColumn,
  onToggleFreezeHeader,
  onCommentDraftChange,
  onAddComment,
  onToggleResolveComment,
  onShare,
  onExport,
  onOpenDetails,
}: {
  activeOverlay: DriveSheetOverlay;
  sheet: DriveSheetData;
  sheets: readonly DriveSheetData[];
  activeTab: number;
  selectedCol: number;
  selRef: string;
  selectedFormat: DriveSheetCellFormat;
  formatTab: "text" | "cell";
  freezeHeader: boolean;
  comments: readonly DriveSheetComment[];
  commentDraft: string;
  renameTabDraft: string;
  onOverlayChange: (overlay: DriveSheetOverlay) => void;
  onFormatTabChange: (tab: "text" | "cell") => void;
  onCellFormatChange: (patch: Partial<DriveSheetCellFormat>) => void;
  onInsert: (kind: DriveSheetInsertKind) => void;
  onSwitchTab: (index: number) => void;
  onAddTab: () => void;
  onRenameTabDraftChange: (name: string) => void;
  onSaveRenameTab: () => void;
  onDuplicateTab: () => void;
  onDeleteTab: () => void;
  onSortColumn: (direction: "asc" | "desc") => void;
  onToggleFreezeHeader: () => void;
  onCommentDraftChange: (text: string) => void;
  onAddComment: () => void;
  onToggleResolveComment: (commentId: string) => void;
  onShare: () => void;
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
  const sheetEntries = indexedSheets(sheets);

  if (activeOverlay === "format") {
    return (
      <DriveSheetFormatSheet
        selectedFormat={selectedFormat}
        formatTab={formatTab}
        onFormatTabChange={onFormatTabChange}
        onCellFormatChange={onCellFormatChange}
        onClose={() => onOverlayChange(null)}
      />
    );
  }
  if (activeOverlay === "insert") {
    return (
      <div role="presentation" onClick={() => onOverlayChange(null)} onKeyDown={handleEscape} className="absolute inset-0 z-dialog flex flex-col justify-end bg-foreground/35 dark:bg-background/60">
        <div ref={focusDialog} tabIndex={-1} role="dialog" aria-modal="true" aria-label="Insert into sheet" onClick={(event) => event.stopPropagation()} className="flex flex-col rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] shadow-lift outline-none dark:shadow-lift-dark">
          <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 rounded-full bg-drive-border" />
          <h2 className="px-5 pt-1 pb-3 text-center text-md font-semibold">Insert</h2>
          <button type="button" onClick={() => onInsert("comment")} className={sheetRow}><MessageSquareText aria-hidden className="size-5 text-drive-muted" /><span>Comment on {selRef}</span></button>
          <button type="button" onClick={() => onInsert("rowAbove")} className={sheetRow}><Plus aria-hidden className="size-5 text-drive-muted" /><span>Row above</span></button>
          <button type="button" onClick={() => onInsert("rowBelow")} className={sheetRow}><Plus aria-hidden className="size-5 text-drive-muted" /><span>Row below</span></button>
          <button type="button" onClick={() => onInsert("colLeft")} className={sheetRow}><Plus aria-hidden className="size-5 text-drive-muted" /><span>Column left</span></button>
          <button type="button" onClick={() => onInsert("colRight")} className={sheetRow}><Plus aria-hidden className="size-5 text-drive-muted" /><span>Column right</span></button>
        </div>
      </div>
    );
  }
  if (activeOverlay === "comments") {
    return (
      <div role="presentation" onClick={() => onOverlayChange(null)} onKeyDown={handleEscape} className="absolute inset-0 z-dialog flex flex-col justify-end bg-foreground/35 dark:bg-background/60">
        <div ref={focusDialog} tabIndex={-1} role="dialog" aria-modal="true" aria-label="Spreadsheet comments" onClick={(event) => event.stopPropagation()} className="flex max-h-5/6 flex-col overflow-y-auto rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] shadow-lift outline-none dark:shadow-lift-dark">
          <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 shrink-0 rounded-full bg-drive-border" />
          <h2 className="px-5 pt-1 pb-3 text-center text-md font-semibold">Comments</h2>
          <div className="flex flex-col gap-3 px-4 py-2">
            {comments.length === 0 ? (
              <div className="py-4 text-center text-sm text-drive-muted">No comments yet</div>
            ) : (
              comments.map((comment) => (
                <div key={comment.id} className="flex flex-col gap-1.5 rounded-list-icon border border-drive-border bg-drive-surface-low p-3">
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-snippet font-semibold">{comment.author} · {comment.cell}</span>
                    <button type="button" onClick={() => onToggleResolveComment(comment.id)} className={cn(focusRing, "min-h-8 rounded-full px-2.5 text-meta font-semibold text-drive-accent")}>
                      {comment.resolved ? "Reopen" : "Resolve"}
                    </button>
                  </div>
                  <div className="text-sm">{comment.text}</div>
                </div>
              ))
            )}
            <form onSubmit={(event) => { event.preventDefault(); onAddComment(); }} className="flex gap-2">
              <input
                type="text"
                aria-label="Add sheet comment"
                placeholder={`Comment on ${selRef}`}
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
  if (activeOverlay === "allSheets") {
    return (
      <div role="presentation" onClick={() => onOverlayChange(null)} onKeyDown={handleEscape} className="absolute inset-0 z-dialog flex flex-col justify-end bg-foreground/35 dark:bg-background/60">
        <div ref={focusDialog} tabIndex={-1} role="dialog" aria-modal="true" aria-label="All sheets" onClick={(event) => event.stopPropagation()} className="flex max-h-5/6 flex-col overflow-y-auto rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] shadow-lift outline-none dark:shadow-lift-dark">
          <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 shrink-0 rounded-full bg-drive-border" />
          <h2 className="px-5 pt-1 pb-3 text-center text-md font-semibold">All sheets</h2>
          {sheetEntries.map(({ key, tab, tabIdx }) => {
            const active = tabIdx === activeTab;
            return (
              <button key={key} type="button" onClick={() => onSwitchTab(tabIdx)} className={cn(sheetRow, active && "bg-drive-active-pill/45 font-semibold text-drive-accent")}>
                <DriveFileTypeIcon kind="gsheet" className="size-5" />
                <span className="flex-1 truncate">{tab.name}</span>
                {active ? <Check aria-hidden className="size-4.5" /> : null}
              </button>
            );
          })}
          <button type="button" onClick={onAddTab} className={sheetRow}>
            <Plus aria-hidden className="size-5 text-drive-muted" />
            <span>Add sheet</span>
          </button>
        </div>
      </div>
    );
  }
  if (activeOverlay === "tabMenu") {
    return (
      <div role="presentation" onClick={() => onOverlayChange(null)} onKeyDown={handleEscape} className="absolute inset-0 z-dialog flex flex-col justify-end bg-foreground/35 dark:bg-background/60">
        <div ref={focusDialog} tabIndex={-1} role="dialog" aria-modal="true" aria-label="Sheet options" onClick={(event) => event.stopPropagation()} className="flex flex-col rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] shadow-lift outline-none dark:shadow-lift-dark">
          <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 rounded-full bg-drive-border" />
          <h2 className="px-5 pt-1 pb-2 text-center text-md font-semibold">{sheet.name}</h2>
          <form onSubmit={(event) => { event.preventDefault(); onSaveRenameTab(); }} className="flex gap-2 px-4 py-2.5">
            <input
              type="text"
              aria-label="Sheet name"
              value={renameTabDraft}
              onChange={(event) => onRenameTabDraftChange(event.target.value)}
              className="min-h-10 min-w-0 flex-1 rounded-md border border-drive-border bg-transparent px-3 text-sm outline-none focus:border-drive-accent"
            />
            <button type="submit" className={cn(focusRing, "inline-flex min-h-10 items-center justify-center rounded-full bg-drive-accent px-4 text-sm font-semibold text-drive-on-accent")}>
              Rename
            </button>
          </form>
          <button type="button" onClick={onDuplicateTab} className={sheetRow}><Copy aria-hidden className="size-5 text-drive-muted" /><span>Duplicate</span></button>
          {sheets.length > 1 ? (
            <button type="button" onClick={onDeleteTab} className={cn(sheetRow, "text-drive-danger")}><Trash2 aria-hidden className="size-5" /><span>Delete sheet</span></button>
          ) : null}
        </div>
      </div>
    );
  }
  if (activeOverlay === "more") {
    return (
      <div role="presentation" onClick={() => onOverlayChange(null)} onKeyDown={handleEscape} className="absolute inset-0 z-dialog flex flex-col justify-end bg-foreground/35 dark:bg-background/60">
        <div ref={focusDialog} tabIndex={-1} role="dialog" aria-modal="true" aria-label="Spreadsheet options" onClick={(event) => event.stopPropagation()} className="flex flex-col rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] shadow-lift outline-none dark:shadow-lift-dark">
          <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 rounded-full bg-drive-border" />
          <button type="button" onClick={onShare} className={sheetRow}><UserPlus aria-hidden className="size-5 text-drive-muted" /><span>Share</span></button>
          <button type="button" onClick={() => onSortColumn("asc")} className={sheetRow}><ArrowUp aria-hidden className="size-5 text-drive-muted" /><span>Sort column {colLetter(selectedCol)} A → Z</span></button>
          <button type="button" onClick={() => onSortColumn("desc")} className={sheetRow}><ArrowDown aria-hidden className="size-5 text-drive-muted" /><span>Sort column {colLetter(selectedCol)} Z → A</span></button>
          <button type="button" onClick={onToggleFreezeHeader} className={sheetRow}><Layers aria-hidden className="size-5 text-drive-muted" /><span className="flex-1">Freeze header row</span><span className="text-drive-muted">{freezeHeader ? "On" : "Off"}</span></button>
          <button type="button" onClick={onExport} className={sheetRow}><Download aria-hidden className="size-5 text-drive-muted" /><span>Share &amp; export</span></button>
          <button type="button" onClick={onOpenDetails} className={sheetRow}><Info aria-hidden className="size-5 text-drive-muted" /><span>Details</span></button>
        </div>
      </div>
    );
  }
  return null;
}

/**
 * Full-screen Google Sheets mobile editor with scrollable grid, sticky Row 1 freeze, active cell selection,
 * `fx` formula bar, sheet tabs + All sheets picker, Format sheet, Insert sheet, Comments, and Sort/Export options.
 */
export function DriveSheetsEditor({
  title,
  sheets,
  activeTab,
  selectedRow,
  selectedCol,
  formulaDraft,
  freezeHeader,
  canUndo,
  canRedo,
  activeOverlay,
  formatTab,
  comments,
  commentDraft,
  renameTabDraft,
  conflictMessage,
  onClose,
  onRenameWorkbook,
  onUndo,
  onRedo,
  onSelectCell,
  onFormulaDraftChange,
  onCommitFormula,
  onOverlayChange,
  onFormatTabChange,
  onCellFormatChange,
  onInsert,
  onSwitchTab,
  onAddTab,
  onRenameTabDraftChange,
  onSaveRenameTab,
  onDuplicateTab,
  onDeleteTab,
  onSortColumn,
  onToggleFreezeHeader,
  onCommentDraftChange,
  onAddComment,
  onToggleResolveComment,
  onShare,
  onExport,
  onOpenDetails,
  onRefreshConflict,
}: DriveSheetsEditorProps) {
  const sheet = sheets[activeTab] ?? sheets[0] ?? { name: "Sheet1", displayCells: [[""]] };
  const sheetEntries = indexedSheets(sheets);
  const colCount = Math.max(5, ...sheet.displayCells.map((row) => row.length));
  const rowCount = Math.max(10, sheet.displayCells.length);
  const selRef = `${colLetter(selectedCol)}${selectedRow + 1}`;
  const selectedFormat = sheet.cellFormats?.[`${selectedRow},${selectedCol}`] ?? {};

  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-13.5 shrink-0 items-center gap-0.5 border-b border-drive-border bg-drive-bg px-1 pt-[max(--spacing(2.5),var(--alpha-safe-top))] pb-1">
        <button type="button" onClick={onClose} aria-label="Done" className={cn(barBtn, "text-drive-sheet-fg")}>
          <Check aria-hidden className="size-5.5" />
        </button>
        <button type="button" onClick={onRenameWorkbook} className={cn(focusRing, "min-w-0 flex-1 truncate rounded-md px-1.5 py-1 text-left text-md font-medium hover:bg-drive-fg/6")}>
          {title}
        </button>
        <button type="button" onClick={onUndo} disabled={!canUndo} aria-label="Undo" className={barBtn}><Undo2 aria-hidden className="size-4.5" /></button>
        <button type="button" onClick={onRedo} disabled={!canRedo} aria-label="Redo" className={barBtn}><Redo2 aria-hidden className="size-4.5" /></button>
        <button type="button" onClick={() => onOverlayChange(activeOverlay === "format" ? null : "format")} aria-label="Format" className={cn(barBtn, activeOverlay === "format" && "bg-drive-active-pill text-drive-on-active-pill")}><Type aria-hidden className="size-4.5" /></button>
        <button type="button" onClick={() => onOverlayChange(activeOverlay === "insert" ? null : "insert")} aria-label="Insert" className={cn(barBtn, activeOverlay === "insert" && "bg-drive-active-pill text-drive-on-active-pill")}><Plus aria-hidden className="size-4.5" /></button>
        <button type="button" onClick={() => onOverlayChange("comments")} aria-label="Comments" className={barBtn}><MessageSquareText aria-hidden className="size-4.5" /></button>
        <button type="button" onClick={() => onOverlayChange("more")} aria-label="More options" className={barBtn}><MoreVertical aria-hidden className="size-4.5" /></button>
      </header>

      {conflictMessage ? (
        <DriveBanner message={conflictMessage} icon={<RefreshCw className="size-4" />} actionLabel={onRefreshConflict ? "Refresh" : undefined} onAction={onRefreshConflict} />
      ) : null}

      <div className="min-h-0 flex-1 overflow-auto bg-drive-bg">
        <table role="grid" aria-label={sheet.name} className="w-max min-w-full table-fixed border-collapse text-meta">
          <thead>
            <tr>
              <th className="sticky top-0 left-0 z-20 h-7 w-8.5 min-w-8.5 border border-drive-sheet-grid bg-drive-sheet-hdr" />
              {Array.from({ length: colCount }, (_, c) => (
                <th
                  key={c}
                  className={cn(
                    "sticky top-0 z-10 h-7 min-w-18.5 border border-drive-sheet-grid text-center text-xs font-semibold select-none",
                    c === selectedCol ? "bg-drive-active-pill text-drive-on-active-pill" : "bg-drive-sheet-hdr text-drive-muted",
                  )}
                >
                  {colLetter(c)}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {Array.from({ length: rowCount }, (_, r) => (
              <tr key={r}>
                <th
                  className={cn(
                    "sticky left-0 z-10 w-8.5 min-w-8.5 border border-drive-sheet-grid text-center text-xs font-semibold select-none",
                    freezeHeader && r === 0 && "top-7 z-20 border-b-2",
                    r === selectedRow ? "bg-drive-active-pill text-drive-on-active-pill" : "bg-drive-sheet-hdr text-drive-muted",
                  )}
                >
                  {r + 1}
                </th>
                {Array.from({ length: colCount }, (_, c) => {
                  const display = sheet.displayCells[r]?.[c] ?? "";
                  const fmt = sheet.cellFormats?.[`${r},${c}`] ?? {};
                  const isNumeric = display !== "" && /^-?\$?[\d,.]+%?$/.test(display);
                  const isActive = r === selectedRow && c === selectedCol;
                  return (
                    <td
                      key={c}
                      role="gridcell"
                      aria-selected={isActive}
                      tabIndex={isActive ? 0 : -1}
                      onClick={() => onSelectCell(r, c)}
                      onKeyDown={(event) => {
                        if (event.key === "Enter" || event.key === " ") {
                          event.preventDefault();
                          onSelectCell(r, c);
                        } else if (event.key === "ArrowUp" && r > 0) {
                          event.preventDefault();
                          onSelectCell(r - 1, c);
                        } else if (event.key === "ArrowDown" && r < rowCount - 1) {
                          event.preventDefault();
                          onSelectCell(r + 1, c);
                        } else if (event.key === "ArrowLeft" && c > 0) {
                          event.preventDefault();
                          onSelectCell(r, c - 1);
                        } else if (event.key === "ArrowRight" && c < colCount - 1) {
                          event.preventDefault();
                          onSelectCell(r, c + 1);
                        }
                      }}
                      className={cn(
                        "h-8 max-w-34 min-w-18.5 cursor-pointer border border-drive-sheet-grid px-1.75 py-1.25 text-drive-fg",
                        freezeHeader && r === 0 && "sticky top-7 z-10 border-b-2",
                        fmt.wrap ? "h-auto whitespace-normal wrap-anywhere" : "truncate whitespace-nowrap",
                        isNumeric && "text-right tabular-nums",
                        r === 0 && "bg-drive-surface-low font-bold",
                        r !== 0 && !fmt.fill && "bg-drive-bg",
                        fmt.fill ? CELL_FILL_CLASS[fmt.fill] : null,
                        fmt.bold && "font-bold",
                        fmt.italic && "italic",
                        fmt.align === "left" && "text-left",
                        fmt.align === "center" && "text-center",
                        fmt.align === "right" && "text-right",
                        fmt.border && "ring-1 ring-drive-fg ring-inset",
                        isActive && "relative z-10 bg-drive-sheet-sel outline-2 -outline-offset-2 outline-drive-accent",
                      )}
                    >
                      {display}
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <form
        onSubmit={(event) => {
          event.preventDefault();
          onCommitFormula();
        }}
        className="flex shrink-0 items-center gap-1.5 border-t border-drive-border bg-drive-bg px-2 py-1.5"
      >
        <span aria-hidden className="px-1 font-display text-base font-bold italic text-drive-muted">fx</span>
        <span className="min-w-8 text-center text-xs font-bold text-drive-sheet-fg tabular-nums">{selRef}</span>
        <input
          type="text"
          aria-label="Formula bar"
          placeholder="Enter text or =SUM(B2:B6)"
          value={formulaDraft}
          onChange={(event) => onFormulaDraftChange(event.target.value)}
          className="h-8.5 min-w-0 flex-1 rounded-box border border-drive-border bg-drive-surface-low px-2 font-mono text-snippet text-drive-fg outline-none focus:border-drive-accent"
        />
        <button type="submit" aria-label="Confirm formula" className={cn(focusRing, "inline-flex size-9 items-center justify-center rounded-full text-drive-sheet-fg hover:bg-drive-sheet-fg/10")}>
          <Check aria-hidden className="size-4.5" />
        </button>
      </form>

      <div className="flex h-[calc(--spacing(11)+var(--alpha-safe-bottom))] shrink-0 items-center gap-1 overflow-x-auto border-t border-drive-border bg-drive-surface px-1.5 pb-(--alpha-safe-bottom)">
        <button type="button" onClick={() => onOverlayChange("allSheets")} aria-label="All sheets" className={cn(focusRing, "inline-flex size-9 shrink-0 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
          <MenuIcon aria-hidden className="size-4.5" />
        </button>
        {sheetEntries.map(({ key, tab, tabIdx }) => {
          const active = tabIdx === activeTab;
          return (
            <button
              key={key}
              type="button"
              onClick={() => (active ? onOverlayChange("tabMenu") : onSwitchTab(tabIdx))}
              className={cn(
                focusRing,
                "relative inline-flex h-9 shrink-0 items-center gap-1 rounded-box px-3.5 text-meta whitespace-nowrap",
                active ? "bg-drive-bg font-bold text-drive-sheet-fg" : "font-medium text-drive-muted hover:bg-drive-fg/6",
              )}
            >
              <span>{tab.name}</span>
              {active ? <ChevronDown aria-hidden className="size-3.5" /> : null}
              {active ? <span aria-hidden className="absolute inset-x-2 bottom-0 h-0.5 rounded-full bg-drive-sheet-fg" /> : null}
            </button>
          );
        })}
        <button type="button" onClick={onAddTab} aria-label="Add sheet" className={cn(focusRing, "inline-flex size-9 shrink-0 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
          <Plus aria-hidden className="size-4.5" />
        </button>
      </div>

      <DriveSheetOverlays
        activeOverlay={activeOverlay}
        sheet={sheet}
        sheets={sheets}
        activeTab={activeTab}
        selectedCol={selectedCol}
        selRef={selRef}
        selectedFormat={selectedFormat}
        formatTab={formatTab}
        freezeHeader={freezeHeader}
        comments={comments}
        commentDraft={commentDraft}
        renameTabDraft={renameTabDraft}
        onOverlayChange={onOverlayChange}
        onFormatTabChange={onFormatTabChange}
        onCellFormatChange={onCellFormatChange}
        onInsert={onInsert}
        onSwitchTab={onSwitchTab}
        onAddTab={onAddTab}
        onRenameTabDraftChange={onRenameTabDraftChange}
        onSaveRenameTab={onSaveRenameTab}
        onDuplicateTab={onDuplicateTab}
        onDeleteTab={onDeleteTab}
        onSortColumn={onSortColumn}
        onToggleFreezeHeader={onToggleFreezeHeader}
        onCommentDraftChange={onCommentDraftChange}
        onAddComment={onAddComment}
        onToggleResolveComment={onToggleResolveComment}
        onShare={onShare}
        onExport={onExport}
        onOpenDetails={onOpenDetails}
      />
    </div>
  );
}
