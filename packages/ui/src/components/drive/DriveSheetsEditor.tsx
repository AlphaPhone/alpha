import { AlignCenter, AlignLeft, AlignRight, ArrowDown, ArrowLeft, ArrowUp, Bold, Check, ChevronDown, Copy, Italic, Layers, Menu as MenuIcon, MessageSquareText, Plus, Redo2, Table, Trash2, Type, Undo2, UserPlus, WrapText } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { DriveSubTabs } from "./DriveCollection.tsx";
import { DriveFileTypeIcon } from "./DriveIcons.tsx";
import { type DriveEditorCommentHandlers, type DriveEditorFooterHandlers, driveBarBtn as barBtn, driveFmtBtn as fmtBtn, driveParts, driveSheetRow as sheetRow } from "./driveShared.tsx";

const {
  BottomSheet: DriveBottomSheet,
  EditorFrame: DriveEditorFrame,
  EditorMoreFooter: DriveEditorMoreFooter,
  EditorTrailingButtons: DriveEditorTrailingButtons,
  SimpleCommentsSheet: DriveSimpleCommentsSheet,
} = driveParts;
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

/** Supported sheet insertion actions. */
export type DriveSheetInsertKind = "comment" | "rowAbove" | "rowBelow" | "colLeft" | "colRight";

/** Active sheet overlay inside the Google Sheets editor. */
export type DriveSheetOverlay = "format" | "insert" | "comments" | "allSheets" | "tabMenu" | "more" | null;

type DriveSheetOverlayActions = DriveEditorCommentHandlers & Pick<DriveEditorFooterHandlers, "onShare" | "onExport" | "onOpenDetails"> & {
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
};

export type DriveSheetsEditorProps = DriveSheetOverlayActions & Pick<DriveEditorFooterHandlers, "onRefreshConflict"> & {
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
  /** Given when the tab has more rows than those shown; `onLoad` reads the next ones. */
  moreRows?: { shown: number; total: number; onLoad?: () => void };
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
  /** Optional unambiguous save state indicator shown separately from the top-left Back button. */
  saveStatus?: "saving" | "saved";
  /** Closes the spreadsheet editor. */
  onClose: () => void;
  /** Opens rename dialog for the workbook title; given only when the workbook can be renamed. */
  onRenameWorkbook?: () => void;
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
  return (
    <DriveBottomSheet label="Format cell" scrollable onClose={onClose}>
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
    </DriveBottomSheet>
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
}: DriveSheetOverlayActions & {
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
}) {
  const closeOverlay = () => onOverlayChange(null);
  const sheetEntries = indexedSheets(sheets);

  if (activeOverlay === "format") {
    return (
      <DriveSheetFormatSheet
        selectedFormat={selectedFormat}
        formatTab={formatTab}
        onFormatTabChange={onFormatTabChange}
        onCellFormatChange={onCellFormatChange}
        onClose={closeOverlay}
      />
    );
  }
  if (activeOverlay === "insert") {
    return (
      <DriveBottomSheet label="Insert into sheet" title="Insert" onClose={closeOverlay}>
        <button type="button" onClick={() => onInsert("comment")} className={sheetRow}><MessageSquareText aria-hidden className="size-5 text-drive-muted" /><span>Comment on {selRef}</span></button>
        <button type="button" onClick={() => onInsert("rowAbove")} className={sheetRow}><Plus aria-hidden className="size-5 text-drive-muted" /><span>Row above</span></button>
        <button type="button" onClick={() => onInsert("rowBelow")} className={sheetRow}><Plus aria-hidden className="size-5 text-drive-muted" /><span>Row below</span></button>
        <button type="button" onClick={() => onInsert("colLeft")} className={sheetRow}><Plus aria-hidden className="size-5 text-drive-muted" /><span>Column left</span></button>
        <button type="button" onClick={() => onInsert("colRight")} className={sheetRow}><Plus aria-hidden className="size-5 text-drive-muted" /><span>Column right</span></button>
      </DriveBottomSheet>
    );
  }
  if (activeOverlay === "comments") {
    return (
      <DriveSimpleCommentsSheet
        label="Spreadsheet comments"
        comments={comments}
        headerOf={(comment) => `${comment.author} · ${comment.cell}`}
        ariaLabel="Add sheet comment"
        placeholder={`Comment on ${selRef}`}
        commentDraft={commentDraft}
        onCommentDraftChange={onCommentDraftChange}
        onAddComment={onAddComment}
        onToggleResolveComment={onToggleResolveComment}
        onClose={closeOverlay}
      />
    );
  }
  if (activeOverlay === "allSheets") {
    return (
      <DriveBottomSheet label="All sheets" title="All sheets" scrollable onClose={closeOverlay}>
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
      </DriveBottomSheet>
    );
  }
  if (activeOverlay === "tabMenu") {
    return (
      <DriveBottomSheet label="Sheet options" title={sheet.name} onClose={closeOverlay}>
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
      </DriveBottomSheet>
    );
  }
  if (activeOverlay === "more") {
    return (
      <DriveBottomSheet label="Spreadsheet options" onClose={closeOverlay}>
        <button type="button" onClick={onShare} className={sheetRow}><UserPlus aria-hidden className="size-5 text-drive-muted" /><span>Share</span></button>
        <button type="button" onClick={() => onSortColumn("asc")} className={sheetRow}><ArrowUp aria-hidden className="size-5 text-drive-muted" /><span>Sort column {colLetter(selectedCol)} A → Z</span></button>
        <button type="button" onClick={() => onSortColumn("desc")} className={sheetRow}><ArrowDown aria-hidden className="size-5 text-drive-muted" /><span>Sort column {colLetter(selectedCol)} Z → A</span></button>
        <button type="button" onClick={onToggleFreezeHeader} className={sheetRow}><Layers aria-hidden className="size-5 text-drive-muted" /><span className="flex-1">Freeze header row</span><span className="text-drive-muted">{freezeHeader ? "On" : "Off"}</span></button>
        <DriveEditorMoreFooter onExport={onExport} onOpenDetails={onOpenDetails} />
      </DriveBottomSheet>
    );
  }
  return null;
}

/** How much of a long tab is shown, and the control that reads the next rows. */
function MoreRows({ shown, total, onLoad }: NonNullable<DriveSheetsEditorProps["moreRows"]>) {
  return (
    <div className="sticky left-0 flex w-fit items-center gap-3 px-3 py-2 text-meta text-drive-muted">
      <span>Rows 1–{shown} of {total}</span>
      {onLoad ? (
        <button type="button" onClick={onLoad} className={cn(focusRing, "h-9 rounded-full px-3 font-semibold text-drive-sheet-fg hover:bg-drive-sheet-fg/10")}>Load more rows</button>
      ) : null}
    </div>
  );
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
  moreRows,
  canUndo,
  canRedo,
  activeOverlay,
  formatTab,
  comments,
  commentDraft,
  renameTabDraft,
  conflictMessage,
  saveStatus,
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
    <DriveEditorFrame
      conflictMessage={conflictMessage}
      onRefreshConflict={onRefreshConflict}
      header={(
        <>
          <button type="button" onClick={onClose} aria-label="Back" className={barBtn}>
            <ArrowLeft aria-hidden className="size-5.5" />
          </button>
          <button type="button" disabled={!onRenameWorkbook} onClick={onRenameWorkbook} className={cn(focusRing, "min-w-0 flex-1 truncate rounded-md px-1.5 py-1 text-left text-md font-medium enabled:hover:bg-drive-fg/6")}>
            {title}
          </button>
          {saveStatus ? (
            <span
              role="status"
              aria-live="polite"
              className="inline-flex shrink-0 items-center gap-1 rounded-full bg-drive-surface px-2 py-0.5 text-xs font-medium text-drive-sheet-fg"
            >
              {saveStatus === "saved" ? <Check aria-hidden className="size-3.5" /> : null}
              <span>{saveStatus === "saving" ? "Saving…" : "Saved"}</span>
            </span>
          ) : null}
          <button type="button" onClick={onUndo} disabled={!canUndo} aria-label="Undo" className={barBtn}><Undo2 aria-hidden className="size-4.5" /></button>
          <button type="button" onClick={onRedo} disabled={!canRedo} aria-label="Redo" className={barBtn}><Redo2 aria-hidden className="size-4.5" /></button>
          <button type="button" onClick={() => onOverlayChange(activeOverlay === "format" ? null : "format")} aria-label="Format" className={cn(barBtn, activeOverlay === "format" && "bg-drive-active-pill text-drive-on-active-pill")}><Type aria-hidden className="size-4.5" /></button>
          <DriveEditorTrailingButtons activeOverlay={activeOverlay} onOverlayChange={onOverlayChange} />
        </>
      )}
    >

      <div className="min-h-0 flex-1 overflow-auto bg-drive-bg">
        <table role="grid" aria-label={sheet.name} className="w-max min-w-full table-fixed border-collapse text-meta">
          <thead>
            <tr>
              <th scope="col" className="sticky top-0 left-0 z-20 h-7 w-8.5 min-w-8.5 border border-drive-sheet-grid bg-drive-sheet-hdr">
                <span className="sr-only">Row</span>
              </th>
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
                        const moveTo = (row: number, col: number) => {
                          event.preventDefault();
                          onSelectCell(row, col);
                          event.currentTarget.closest("table")?.rows[row + 1]?.cells[col + 1]?.focus();
                        };
                        if (event.key === "Enter" || event.key === " ") moveTo(r, c);
                        else if (event.key === "ArrowUp" && r > 0) moveTo(r - 1, c);
                        else if (event.key === "ArrowDown" && r < rowCount - 1) moveTo(r + 1, c);
                        else if (event.key === "ArrowLeft" && c > 0) moveTo(r, c - 1);
                        else if (event.key === "ArrowRight" && c < colCount - 1) moveTo(r, c + 1);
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
                        isActive && !(freezeHeader && r === 0) && "relative",
                        isActive && "z-10 bg-drive-sheet-sel outline-2 -outline-offset-2 outline-drive-accent",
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
        {moreRows ? <MoreRows {...moreRows} /> : null}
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
    </DriveEditorFrame>
  );
}
