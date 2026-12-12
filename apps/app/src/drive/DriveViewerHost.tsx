// spec/app/drive/viewer.md, "Story: Open, view and edit Drive files safely"; spec/app/drive/viewer.md, "Story: Edit Docs, Sheets, Slides and Plain Text with conflict safety"; spec/app/drive/viewer.md, "Story: View PDF, media, images, text and sandboxed HTML safely"
import {
  buildDocCreateBullets,
  buildDocInsertPageBreak,
  buildDocInsertTable,
  buildDocInsertText,
  buildDocReplaceAllText,
  buildDocUpdateParagraphStyle,
  buildDocUpdateTextStyle,
  buildSheetAddTab,
  buildSheetDeleteTab,
  buildSheetDuplicateTab,
  buildSheetFreezeRows,
  buildSheetInsertDimension,
  buildSheetRenameTab,
  buildSheetSortRange,
  buildSlideCreate,
  buildSlideDelete,
  buildSlideDuplicate,
  buildSlideInsertText,
  buildSlideReorder,
  buildSlideSetBackground,
  type DriveFile,
} from "@elizaos/plugin-drive-client";
import {
  DriveAudioViewer,
  DriveDocsEditor,
  type DriveDocFormat,
  type DriveDocInsertKind,
  type DriveDocOverlay,
  DriveFallbackViewer,
  DriveHtmlViewer,
  DriveImageViewer,
  DrivePdfViewer,
  type DriveSheetCellFormat,
  type DriveSheetInsertKind,
  type DriveSheetOverlay,
  DriveSheetsEditor,
  type DriveSlideInsertKind,
  type DriveSlideOverlay,
  type DriveSlideTheme,
  DriveSlidesEditor,
  DriveTextViewer,
  DriveVideoViewer,
} from "@repo/ui";
import { Effect, Stream } from "effect";
import { useCallback, useRef, useState } from "react";
import { Machine as DriveMachine } from "../../gen/app__drive.effect.vibe";
import { canSendCopyOrPrint } from "../../gen/app__drive.ts";
import { Machine as ViewerMachine } from "../../gen/app__drive__viewer.effect.vibe";
import { useMachine as useViewer } from "../../gen/app__drive__viewer.react.ts";
import {
  type SheetMutation,
  type SlideMutation,
  type Viewer as ViewerState,
  canApplyDocEdit,
  canApplyGridOrTextEdit,
  canCloseViewer,
  canEnterEdit,
  canMutateSheetTabs,
  canMutateSlideFilmstrip,
  canRedoEdit,
  canSaveDraft,
  canUndoEdit,
  isOpen,
} from "../../gen/app__drive__viewer.ts";
import { inFlight } from "../../gen/kit__attempt.ts";
import { Cloud, cloudDriveClient } from "../platform/index.vibe";
import { From } from "../runtime/index.vibe";
import {
  a1Column,
  buildSheetRepeatCellFormat,
  formatBytes,
  namedStyleForDocStyle,
  rgbForDocColor,
  rgbForSlideTheme,
  rgbForSwatchFill,
  toDocComments,
  toSheetComments,
  toSlideComments,
  uiKindOf,
} from "./mapping.ts";
import { type DriveLocalOverlay, type DriveRuntime, driveStoreOf, updateDriveStore, useDriveStore } from "./runtime.ts";
import { DriveStore, type DriveStoreSnapshot } from "./store.vibe";

type ViewerPayload = NonNullable<DriveStoreSnapshot["viewer"]>;

const defaultDocFormat: DriveDocFormat = {
  bold: false,
  italic: false,
  underline: false,
  strike: false,
  align: "left",
  style: "Normal",
  fontSize: 15,
  color: "",
  highlight: "",
  lineSpacing: 1.5,
};

export interface DriveViewerHostProps {
  readonly runtime: DriveRuntime;
  readonly onOpenOverlay: (overlay: DriveLocalOverlay) => void;
  readonly onDownloadFile: (file: DriveFile) => void;
}

interface ViewerActions {
  readonly closeViewer: () => void;
  readonly openMore: () => void;
  readonly openShare: () => void;
  readonly openExport: () => void;
  readonly openDetails: () => void;
  readonly openRename: () => void;
  readonly downloadFile: () => void;
  readonly openWithExternal: () => void;
}

function useViewerComments(runtime: DriveRuntime, activeAccountNum: number, file: DriveFile) {
  const [commentDraft, setCommentDraft] = useState("");
  const [replyDrafts, setReplyDrafts] = useState<Record<string, string>>({});

  const postComment = useCallback((anchor?: string) => {
    const text = commentDraft.trim();
    if (!text) return;
    setCommentDraft("");
    void runtime.runPromise(Effect.gen(function* () {
      const cloud = yield* Cloud;
      const store = yield* DriveStore;
      const acc = store.accountByNumber(activeAccountNum);
      const client = cloudDriveClient(cloud);
      const scope = acc?.connectionId ? { grantId: acc.connectionId, side: "owner" as const } : { side: "owner" as const };
      const created = yield* client.createComment(file.id, { content: text, ...(anchor ? { anchor } : {}) }, scope);
      yield* store.update((now) => now.viewer ? ({ ...now, viewer: { ...now.viewer, comments: [created, ...now.viewer.comments] } }) : now);
    }).pipe(Effect.ignore));
  }, [activeAccountNum, commentDraft, file.id, runtime]);

  const toggleResolveComment = useCallback((commentId: string, currentlyResolved: boolean) => {
    void runtime.runPromise(Effect.gen(function* () {
      const cloud = yield* Cloud;
      const store = yield* DriveStore;
      const acc = store.accountByNumber(activeAccountNum);
      const client = cloudDriveClient(cloud);
      const scope = acc?.connectionId ? { grantId: acc.connectionId, side: "owner" as const } : { side: "owner" as const };
      const updated = yield* client.updateComment(file.id, commentId, { resolved: !currentlyResolved }, scope);
      yield* store.update((now) => now.viewer ? ({
        ...now,
        viewer: { ...now.viewer, comments: now.viewer.comments.map((c) => c.id === updated.id ? updated : c) },
      }) : now);
    }).pipe(Effect.ignore));
  }, [activeAccountNum, file.id, runtime]);

  const replyComment = useCallback((commentId: string) => {
    const text = (replyDrafts[commentId] ?? "").trim();
    if (!text) return;
    setReplyDrafts((prev) => ({ ...prev, [commentId]: "" }));
    void runtime.runPromise(Effect.gen(function* () {
      const cloud = yield* Cloud;
      const store = yield* DriveStore;
      const acc = store.accountByNumber(activeAccountNum);
      const client = cloudDriveClient(cloud);
      const scope = acc?.connectionId ? { grantId: acc.connectionId, side: "owner" as const } : { side: "owner" as const };
      const reply = yield* client.createReply(file.id, commentId, { content: text }, scope);
      yield* store.update((now) => now.viewer ? ({
        ...now,
        viewer: {
          ...now.viewer,
          comments: now.viewer.comments.map((c) => c.id === commentId ? { ...c, replies: [...c.replies, reply] } : c),
        },
      }) : now);
    }).pipe(Effect.ignore));
  }, [activeAccountNum, file.id, replyDrafts, runtime]);

  return { commentDraft, setCommentDraft, replyDrafts, setReplyDrafts, postComment, toggleResolveComment, replyComment };
}

function runUndoOrRedo(runtime: DriveRuntime, direction: "undo" | "redo"): void {
  void runtime.runPromise(Effect.gen(function* () {
    const vm = yield* ViewerMachine;
    const store = yield* DriveStore;
    const fresh = yield* vm.get();
    if (direction === "undo" && canUndoEdit(fresh, "Owner")) {
      yield* store.undoViewerContent();
      yield* vm.send({ type: "undoEdit" }, From.owner);
    } else if (direction === "redo" && canRedoEdit(fresh, "Owner")) {
      yield* store.redoViewerContent();
      yield* vm.send({ type: "redoEdit" }, From.owner);
    }
  }).pipe(Effect.ignore));
}

function DocsViewerSurface({ runtime, v, content, file, activeAccountNum, actions }: {
  readonly runtime: DriveRuntime;
  readonly v: ViewerState;
  readonly content: ViewerPayload;
  readonly file: DriveFile;
  readonly activeAccountNum: number;
  readonly actions: ViewerActions;
}) {
  const viewer = useViewer(runtime);
  const [docFormat, setDocFormat] = useState<DriveDocFormat>(defaultDocFormat);
  const [docFormatTab, setDocFormatTab] = useState<"text" | "para">("text");
  const [docPrintLayout, setDocPrintLayout] = useState(false);
  const [docFindOpen, setDocFindOpen] = useState(false);
  const [docFindQuery, setDocFindQuery] = useState("");
  const [docReplaceQuery, setDocReplaceQuery] = useState("");
  const [docOverlay, setDocOverlay] = useState<DriveDocOverlay>(null);
  const comments = useViewerComments(runtime, activeAccountNum, file);

  const tabs = content.docTabs.length > 0 ? content.docTabs : [{ id: "main", title: file.name }];
  const activeTab = tabs[Math.max(0, v.activeDocTab - 1)] ?? tabs[0];
  const tabArg = activeTab.id === "main" ? undefined : activeTab.id;
  const body = content.docBodies[activeTab.id] ?? "";
  const conflictMessage = v.mode === "ConflictRefresh"
    ? "Another edit updated this document. Refresh to load the latest revision before saving."
    : v.rateLimitBackoffMs > 0
      ? "Google Docs rate limit reached. Retrying shortly…"
      : undefined;

  const applyDocMutation = (docAct: "DocEditText" | "DocFormat" | "DocInsert", nextBody: string, req?: Readonly<Record<string, unknown>>) => {
    void runtime.runPromise(Effect.gen(function* () {
      const vm = yield* ViewerMachine;
      const store = yield* DriveStore;
      const fresh = yield* vm.get();
      if (!canApplyDocEdit(fresh, docAct, "Owner")) return;
      yield* store.setViewerDocBody(activeTab.id, nextBody, req);
      yield* vm.send({ type: "applyDocEdit", docAct }, From.owner);
    }).pipe(Effect.ignore));
  };

  const handleDocBodyChange = (nextBody: string) => applyDocMutation("DocEditText", nextBody);

  const handleDocFormat = (patch: Partial<DriveDocFormat>) => {
    setDocFormat((prev) => ({ ...prev, ...patch }));
    const endIndex = Math.max(2, body.length + 1);
    const isPara = patch.align !== undefined || patch.lineSpacing !== undefined || patch.style !== undefined;
    const fgRgb = patch.color !== undefined ? rgbForDocColor(patch.color) : undefined;
    const bgRgb = patch.highlight !== undefined ? rgbForSwatchFill(patch.highlight) : undefined;
    const req = isPara
      ? buildDocUpdateParagraphStyle(1, endIndex, {
          ...(patch.align ? { alignment: patch.align === "center" ? "CENTER" : patch.align === "right" ? "END" : "START" } : {}),
          ...(patch.lineSpacing ? { lineSpacing: Math.round(patch.lineSpacing * 100) } : {}),
          ...(patch.style ? { namedStyleType: namedStyleForDocStyle(patch.style) } : {}),
        }, tabArg)
      : buildDocUpdateTextStyle(1, endIndex, {
          ...(patch.bold !== undefined ? { bold: patch.bold } : {}),
          ...(patch.italic !== undefined ? { italic: patch.italic } : {}),
          ...(patch.underline !== undefined ? { underline: patch.underline } : {}),
          ...(patch.strike !== undefined ? { strikethrough: patch.strike } : {}),
          ...(patch.fontSize !== undefined ? { fontSizePt: patch.fontSize } : {}),
          ...(fgRgb ? { foregroundColor: fgRgb } : {}),
          ...(bgRgb ? { backgroundColor: bgRgb } : {}),
        }, tabArg);
    applyDocMutation("DocFormat", body, req);
  };

  const handleDocInsert = (kind: DriveDocInsertKind) => {
    if (kind === "comment") {
      setDocOverlay("comments");
      return;
    }
    if (kind === "image") {
      updateDriveStore(runtime, (now) => ({ ...now, lastNotice: "Insert image requires a hosted image URL." }));
      return;
    }
    const endIndex = Math.max(2, body.length + 1);
    if (kind === "indent") {
      applyDocMutation("DocInsert", body, buildDocUpdateParagraphStyle(1, endIndex, { indentStartPt: 36 }, tabArg));
      return;
    }
    const req = kind === "table"
      ? buildDocInsertTable(1, 3, 3, tabArg)
      : kind === "pagebreak"
        ? buildDocInsertPageBreak(1, tabArg)
        : kind === "bullet" || kind === "number"
          ? buildDocCreateBullets(1, endIndex, kind === "number" ? "NUMBERED_DECIMAL_ALPHA_ROMAN" : "BULLET_DISC_CIRCLE_SQUARE", tabArg)
          : buildDocInsertText(1, "https://", tabArg);
    const nextBody = kind === "pagebreak" ? `${body}\n---\n` : kind === "link" ? `${body}${body ? " " : ""}https://` : body;
    applyDocMutation("DocInsert", nextBody, req);
  };

  const doneEdit = () => {
    if (viewer.can({ type: "saveDraft" }, "Owner")) void viewer.send({ type: "saveDraft" }, From.owner);
    else if (viewer.can({ type: "exitEdit" }, "Owner")) void viewer.send({ type: "exitEdit" }, From.owner);
  };

  return (
    <DriveDocsEditor
      title={file.name}
      body={body}
      editing={v.mode === "Editing"}
      format={docFormat}
      formatTab={docFormatTab}
      printLayout={docPrintLayout}
      canUndo={viewer.can({ type: "undoEdit" }, "Owner")}
      canRedo={viewer.can({ type: "redoEdit" }, "Owner")}
      findOpen={docFindOpen}
      findQuery={docFindQuery}
      replaceQuery={docReplaceQuery}
      activeOverlay={docOverlay}
      comments={toDocComments(content.comments)}
      commentDraft={comments.commentDraft}
      replyDrafts={comments.replyDrafts}
      tabs={tabs}
      activeTabId={activeTab.id}
      conflictMessage={conflictMessage}
      onClose={actions.closeViewer}
      onStartEdit={() => { if (viewer.can({ type: "enterEdit" }, "Owner")) void viewer.send({ type: "enterEdit" }, From.owner); }}
      onDoneEdit={doneEdit}
      onRenameTitle={actions.openRename}
      onBodyChange={handleDocBodyChange}
      onUndo={() => runUndoOrRedo(runtime, "undo")}
      onRedo={() => runUndoOrRedo(runtime, "redo")}
      onFormatChange={handleDocFormat}
      onFormatTabChange={setDocFormatTab}
      onInsert={handleDocInsert}
      onOverlayChange={setDocOverlay}
      onTogglePrintLayout={() => setDocPrintLayout((p) => !p)}
      onFindOpenChange={setDocFindOpen}
      onFindQueryChange={setDocFindQuery}
      onReplaceQueryChange={setDocReplaceQuery}
      onReplaceOne={() => { if (docFindQuery) handleDocBodyChange(body.replace(docFindQuery, docReplaceQuery)); }}
      onReplaceAll={() => {
        if (!docFindQuery) return;
        const next = body.split(docFindQuery).join(docReplaceQuery);
        applyDocMutation("DocEditText", next, buildDocReplaceAllText(docFindQuery, docReplaceQuery));
      }}
      onCommentDraftChange={comments.setCommentDraft}
      onAddComment={() => comments.postComment()}
      onToggleResolveComment={(cid) => {
        const existing = content.comments.find((c) => c.id === cid);
        comments.toggleResolveComment(cid, existing?.resolved ?? false);
      }}
      onReplyDraftChange={(cid, text) => comments.setReplyDrafts((prev) => ({ ...prev, [cid]: text }))}
      onReplyComment={(cid) => comments.replyComment(cid)}
      onSelectTab={(tabId) => {
        const idx = tabs.findIndex((t) => t.id === tabId) + 1;
        if (idx >= 1 && viewer.can({ type: "selectDocTab", tabIdx: idx }, "Owner")) {
          void viewer.send({ type: "selectDocTab", tabIdx: idx }, From.owner);
        }
      }}
      onJumpHeading={(heading) => {
        setDocOverlay(null);
        setDocFindOpen(true);
        setDocFindQuery(heading);
      }}
      onShare={actions.openShare}
      onExport={actions.openExport}
      onOpenDetails={actions.openDetails}
      onRefreshConflict={viewer.can({ type: "resolveConflict", keepMine: false }, "Owner")
        ? () => void viewer.send({ type: "resolveConflict", keepMine: false }, From.owner)
        : undefined}
    />
  );
}

function SheetsViewerSurface({ runtime, v, content, file, activeAccountNum, actions }: {
  readonly runtime: DriveRuntime;
  readonly v: ViewerState;
  readonly content: ViewerPayload;
  readonly file: DriveFile;
  readonly activeAccountNum: number;
  readonly actions: ViewerActions;
}) {
  const viewer = useViewer(runtime);
  const [sheetOverlay, setSheetOverlay] = useState<DriveSheetOverlay>(null);
  const [sheetFormatTab, setSheetFormatTab] = useState<"text" | "cell">("text");
  const [formulaDraft, setFormulaDraft] = useState("");
  const [renameTabDraft, setRenameTabDraft] = useState("");
  const comments = useViewerComments(runtime, activeAccountNum, file);

  const activeTabIdx = Math.max(0, v.activeSheet - 1);
  const activeSheet = content.sheets[activeTabIdx] ?? content.sheets[0];
  const sheetIdNum = Number(activeSheet?.id ?? 0) || 0;

  const runSheetEdit = (
    kind: { readonly type: "cell" } | { readonly type: "mut"; readonly mut: SheetMutation },
    applyStore: (store: DriveStore.Shape) => Effect.Effect<void>,
  ) => {
    void runtime.runPromise(Effect.gen(function* () {
      const vm = yield* ViewerMachine;
      const store = yield* DriveStore;
      const s0 = yield* vm.get();
      if (s0.mode === "Viewing" && canEnterEdit(s0, "Owner")) {
        yield* vm.send({ type: "enterEdit" }, From.owner);
      }
      yield* applyStore(store);
      const s1 = yield* vm.get();
      if (kind.type === "cell") {
        if (canApplyGridOrTextEdit(s1, "Owner")) yield* vm.send({ type: "applyGridOrTextEdit" }, From.owner);
      } else if (canMutateSheetTabs(s1, kind.mut, "Owner")) {
        yield* vm.send({ type: "mutateSheetTabs", mut: kind.mut }, From.owner);
      }
      const s2 = yield* vm.get();
      if (canSaveDraft(s2, "Owner")) yield* vm.send({ type: "saveDraft" }, From.owner);
    }).pipe(Effect.ignore));
  };

  const commitCell = () => {
    const row = v.activeRow - 1;
    const col = v.activeCol - 1;
    runSheetEdit({ type: "cell" }, (store) => store.setViewerSheetCell(activeTabIdx, row, col, formulaDraft));
  };

  const pushSheetBatch = (mut: SheetMutation, req: Readonly<Record<string, unknown>>, extraUpdate?: (now: DriveStoreSnapshot) => DriveStoreSnapshot) => {
    runSheetEdit({ type: "mut", mut }, (store) => Effect.gen(function* () {
      yield* store.pushViewerUndo();
      yield* store.update((now) => {
        const base = extraUpdate ? extraUpdate(now) : now;
        return base.viewer ? ({ ...base, viewer: { ...base.viewer, sheetPendingRequests: [...base.viewer.sheetPendingRequests, req] } }) : base;
      });
    }));
  };

  const handleSheetCellFormat = (patch: Partial<DriveSheetCellFormat>) => {
    const row = v.activeRow - 1;
    const col = v.activeCol - 1;
    const key = `${row},${col}`;
    const req = buildSheetRepeatCellFormat(sheetIdNum, row, col, patch);
    pushSheetBatch("SheetFormatCell", req, (now) => {
      if (!now.viewer) return now;
      const nextSheets = now.viewer.sheets.map((s, idx) => idx === activeTabIdx
        ? { ...s, cellFormats: { ...(s.cellFormats ?? {}), [key]: { ...(s.cellFormats?.[key] ?? {}), ...patch } } }
        : s);
      return { ...now, viewer: { ...now.viewer, sheets: nextSheets } };
    });
  };

  const handleSheetInsert = (kind: DriveSheetInsertKind) => {
    if (kind === "comment") {
      setSheetOverlay("comments");
      return;
    }
    if (kind === "rowAbove" || kind === "rowBelow") {
      const at = kind === "rowAbove" ? Math.max(0, v.activeRow - 1) : v.activeRow;
      pushSheetBatch("SheetSortFilter", buildSheetInsertDimension(sheetIdNum, "ROWS", at, at + 1));
    } else if (kind === "colLeft" || kind === "colRight") {
      const at = kind === "colLeft" ? Math.max(0, v.activeCol - 1) : v.activeCol;
      pushSheetBatch("SheetSortFilter", buildSheetInsertDimension(sheetIdNum, "COLUMNS", at, at + 1));
    }
  };

  return (
    <DriveSheetsEditor
      title={file.name}
      sheets={content.sheets}
      activeTab={activeTabIdx}
      selectedRow={v.activeRow - 1}
      selectedCol={v.activeCol - 1}
      formulaDraft={formulaDraft}
      freezeHeader={content.freezeHeader}
      canUndo={viewer.can({ type: "undoEdit" }, "Owner")}
      canRedo={viewer.can({ type: "redoEdit" }, "Owner")}
      activeOverlay={sheetOverlay}
      formatTab={sheetFormatTab}
      comments={toSheetComments(content.comments)}
      commentDraft={comments.commentDraft}
      renameTabDraft={renameTabDraft}
      conflictMessage={v.rateLimitBackoffMs > 0 ? "Google Sheets rate limit reached. Waiting to retry…" : undefined}
      onClose={actions.closeViewer}
      onRenameWorkbook={actions.openRename}
      onUndo={() => runUndoOrRedo(runtime, "undo")}
      onRedo={() => runUndoOrRedo(runtime, "redo")}
      onSelectCell={(r, c) => {
        setFormulaDraft(activeSheet?.displayCells[r]?.[c] ?? "");
        if (viewer.can({ type: "selectSheetCell", sheetIdx: activeTabIdx + 1, row: r + 1, col: c + 1 }, "Owner")) {
          void viewer.send({ type: "selectSheetCell", sheetIdx: activeTabIdx + 1, row: r + 1, col: c + 1 }, From.owner);
        }
      }}
      onFormulaDraftChange={setFormulaDraft}
      onCommitFormula={commitCell}
      onOverlayChange={(next) => {
        if (next === "tabMenu") setRenameTabDraft(activeSheet?.name ?? "");
        setSheetOverlay(next);
      }}
      onFormatTabChange={setSheetFormatTab}
      onCellFormatChange={handleSheetCellFormat}
      onInsert={handleSheetInsert}
      onSwitchTab={(idx) => {
        setFormulaDraft(content.sheets[idx]?.displayCells[0]?.[0] ?? "");
        if (viewer.can({ type: "selectSheetCell", sheetIdx: idx + 1, row: 1, col: 1 }, "Owner")) {
          void viewer.send({ type: "selectSheetCell", sheetIdx: idx + 1, row: 1, col: 1 }, From.owner);
        }
      }}
      onAddTab={() => {
        const name = `Sheet${content.sheets.length + 1}`;
        pushSheetBatch("SheetAddTab", buildSheetAddTab(name), (now) => now.viewer ? ({
          ...now,
          viewer: { ...now.viewer, sheets: [...now.viewer.sheets, { id: String(now.viewer.sheets.length), name, displayCells: [["", ""], ["", ""]] }] },
        }) : now);
      }}
      onRenameTabDraftChange={setRenameTabDraft}
      onSaveRenameTab={() => {
        const nextName = renameTabDraft.trim();
        if (!nextName) return;
        pushSheetBatch("SheetRenameTab", buildSheetRenameTab(sheetIdNum, nextName), (now) => now.viewer ? ({
          ...now,
          viewer: { ...now.viewer, sheets: now.viewer.sheets.map((s, idx) => idx === activeTabIdx ? { ...s, name: nextName } : s) },
        }) : now);
        setSheetOverlay(null);
      }}
      onDuplicateTab={() => {
        const name = `${activeSheet?.name ?? "Sheet"} (Copy)`;
        pushSheetBatch("SheetDuplicateTab", buildSheetDuplicateTab(sheetIdNum, name), (now) => now.viewer ? ({
          ...now,
          viewer: { ...now.viewer, sheets: [...now.viewer.sheets, { id: String(now.viewer.sheets.length), name, displayCells: activeSheet?.displayCells ?? [[""]] }] },
        }) : now);
      }}
      onDeleteTab={() => {
        if (content.sheets.length <= 1) return;
        pushSheetBatch("SheetDeleteTab", buildSheetDeleteTab(sheetIdNum), (now) => now.viewer ? ({
          ...now,
          viewer: { ...now.viewer, sheets: now.viewer.sheets.filter((_, idx) => idx !== activeTabIdx) },
        }) : now);
      }}
      onSortColumn={(direction) => {
        pushSheetBatch("SheetSortFilter", buildSheetSortRange(sheetIdNum, content.freezeHeader ? 1 : 0, Math.max(2, activeSheet?.displayCells.length ?? 2), 0, Math.max(1, activeSheet?.displayCells[0]?.length ?? 1), Math.max(0, v.activeCol - 1), direction === "asc" ? "ASCENDING" : "DESCENDING"));
      }}
      onToggleFreezeHeader={() => {
        const next = !content.freezeHeader;
        pushSheetBatch("SheetFreezeToggle", buildSheetFreezeRows(sheetIdNum, next ? 1 : 0), (now) => now.viewer ? ({ ...now, viewer: { ...now.viewer, freezeHeader: next } }) : now);
      }}
      onCommentDraftChange={comments.setCommentDraft}
      onAddComment={() => comments.postComment(`${a1Column(v.activeCol - 1)}${v.activeRow}`)}
      onToggleResolveComment={(cid) => {
        const existing = content.comments.find((c) => c.id === cid);
        comments.toggleResolveComment(cid, existing?.resolved ?? false);
      }}
      onShare={actions.openShare}
      onExport={actions.openExport}
      onOpenDetails={actions.openDetails}
    />
  );
}

function SlidesViewerSurface({ runtime, v, content, file, activeAccountNum, actions }: {
  readonly runtime: DriveRuntime;
  readonly v: ViewerState;
  readonly content: ViewerPayload;
  readonly file: DriveFile;
  readonly activeAccountNum: number;
  readonly actions: ViewerActions;
}) {
  const viewer = useViewer(runtime);
  const [slideOverlay, setSlideOverlay] = useState<DriveSlideOverlay>(null);
  const [presentHud, setPresentHud] = useState(true);
  const comments = useViewerComments(runtime, activeAccountNum, file);

  const activeIdx = Math.max(0, v.activeSlide - 1);
  const activeSlide = content.slides[activeIdx] ?? content.slides[0];

  const runSlideEdit = (
    kind: { readonly type: "text" } | { readonly type: "mut"; readonly mut: SlideMutation },
    applyStore: (store: DriveStore.Shape) => Effect.Effect<void>,
  ) => {
    void runtime.runPromise(Effect.gen(function* () {
      const vm = yield* ViewerMachine;
      const store = yield* DriveStore;
      const s0 = yield* vm.get();
      if (s0.mode === "Viewing" && canEnterEdit(s0, "Owner")) {
        yield* vm.send({ type: "enterEdit" }, From.owner);
      }
      yield* applyStore(store);
      const s1 = yield* vm.get();
      if (kind.type === "text") {
        if (canApplyGridOrTextEdit(s1, "Owner")) yield* vm.send({ type: "applyGridOrTextEdit" }, From.owner);
      } else if (canMutateSlideFilmstrip(s1, kind.mut, "Owner")) {
        yield* vm.send({ type: "mutateSlideFilmstrip", mut: kind.mut }, From.owner);
      }
      const s2 = yield* vm.get();
      if (canSaveDraft(s2, "Owner")) yield* vm.send({ type: "saveDraft" }, From.owner);
    }).pipe(Effect.ignore));
  };

  const commitSlideText = (patch: { readonly title?: string; readonly body?: string; readonly notes?: string }) => {
    const textVal = patch.title ?? patch.body ?? patch.notes ?? "";
    const slideId = activeSlide?.id ?? "slide-1";
    runSlideEdit({ type: "text" }, (store) => store.setViewerSlideEdit(activeIdx, patch, buildSlideInsertText(slideId, textVal)));
  };

  const handleSlideInsert = (kind: DriveSlideInsertKind) => {
    if (kind === "comment") {
      setSlideOverlay("comments");
      return;
    }
    if (kind === "text") {
      const nextBody = activeSlide?.body ? `${activeSlide.body}\nNew text` : "New text";
      commitSlideText({ body: nextBody });
      return;
    }
    updateDriveStore(runtime, (now) => ({
      ...now,
      lastNotice: kind === "image" ? "Insert image requires a hosted image URL." : "Shape insertion is unavailable in mobile preview.",
    }));
  };

  return (
    <DriveSlidesEditor
      title={file.name}
      slides={content.slides}
      activeSlideIndex={activeIdx}
      layouts={content.slideLayouts}
      comments={toSlideComments(content.comments)}
      commentDraft={comments.commentDraft}
      notesOpen={v.notesOpen}
      presentMode={v.presenting}
      presentHudVisible={presentHud}
      activeOverlay={slideOverlay}
      conflictMessage={v.mode === "ConflictRefresh" ? "Presentation changed elsewhere. Refresh to load the latest revision." : undefined}
      onClose={actions.closeViewer}
      onRenameTitle={actions.openRename}
      onSelectSlide={(idx) => { if (viewer.can({ type: "selectSlide", slideIdx: idx + 1 }, "Owner")) void viewer.send({ type: "selectSlide", slideIdx: idx + 1 }, From.owner); }}
      onSlideTitleChange={(title) => commitSlideText({ title })}
      onSlideBodyChange={(body) => commitSlideText({ body })}
      onSlideNotesChange={(notes) => commitSlideText({ notes })}
      onChangeSlideBackground={(theme: DriveSlideTheme) => {
        const slideId = activeSlide?.id ?? "slide-1";
        runSlideEdit({ type: "mut", mut: "SlideChangeBackground" }, (store) =>
          store.setViewerSlideEdit(activeIdx, { theme }, buildSlideSetBackground(slideId, rgbForSlideTheme(theme))),
        );
      }}
      onAddSlideWithLayout={(layoutId) => {
        const newId = `slide-${content.slides.length + 1}`;
        runSlideEdit({ type: "mut", mut: "SlideAdd" }, (store) => Effect.gen(function* () {
          yield* store.pushViewerUndo();
          yield* store.update((now) => now.viewer ? ({
            ...now,
            viewer: {
              ...now.viewer,
              slides: [...now.viewer.slides, { id: newId, theme: "paper", title: "New slide", body: "", notes: "" }],
              slidePendingRequests: [...now.viewer.slidePendingRequests, buildSlideCreate(now.viewer.slides.length, layoutId, newId)],
            },
          }) : now);
        }));
      }}
      onMoveSlide={(delta) => {
        const targetIdx = activeIdx + delta;
        if (targetIdx < 0 || targetIdx >= content.slides.length) return;
        const copy = [...content.slides];
        const [moved] = copy.splice(activeIdx, 1);
        copy.splice(targetIdx, 0, moved);
        runSlideEdit({ type: "mut", mut: "SlideReorder" }, (store) => Effect.gen(function* () {
          yield* store.pushViewerUndo();
          yield* store.update((now) => now.viewer ? ({
            ...now,
            viewer: { ...now.viewer, slides: copy, slidePendingRequests: [...now.viewer.slidePendingRequests, buildSlideReorder([moved.id], targetIdx)] },
          }) : now);
        }));
      }}
      onDuplicateSlide={() => {
        if (!activeSlide) return;
        runSlideEdit({ type: "mut", mut: "SlideDuplicate" }, (store) => Effect.gen(function* () {
          yield* store.pushViewerUndo();
          yield* store.update((now) => now.viewer ? ({
            ...now,
            viewer: {
              ...now.viewer,
              slides: [...now.viewer.slides, { ...activeSlide, id: `${activeSlide.id}-copy` }],
              slidePendingRequests: [...now.viewer.slidePendingRequests, buildSlideDuplicate(activeSlide.id)],
            },
          }) : now);
        }));
      }}
      onDeleteSlide={() => {
        if (!activeSlide || content.slides.length <= 1) return;
        runSlideEdit({ type: "mut", mut: "SlideDelete" }, (store) => Effect.gen(function* () {
          yield* store.pushViewerUndo();
          yield* store.update((now) => now.viewer ? ({
            ...now,
            viewer: {
              ...now.viewer,
              slides: now.viewer.slides.filter((_, idx) => idx !== activeIdx),
              slidePendingRequests: [...now.viewer.slidePendingRequests, buildSlideDelete(activeSlide.id)],
            },
          }) : now);
        }));
      }}
      onInsert={handleSlideInsert}
      onToggleNotes={() => { if (viewer.can({ type: "toggleSpeakerNotes" }, "Owner")) void viewer.send({ type: "toggleSpeakerNotes" }, From.owner); }}
      onPresentModeChange={(next) => { if (next !== v.presenting && viewer.can({ type: "togglePresent" }, "Owner")) void viewer.send({ type: "togglePresent" }, From.owner); }}
      onTogglePresentHud={() => setPresentHud((p) => !p)}
      onOverlayChange={setSlideOverlay}
      onCommentDraftChange={comments.setCommentDraft}
      onAddComment={() => comments.postComment(String(v.activeSlide))}
      onToggleResolveComment={(cid) => {
        const existing = content.comments.find((c) => c.id === cid);
        comments.toggleResolveComment(cid, existing?.resolved ?? false);
      }}
      onShare={actions.openShare}
      onExport={actions.openExport}
      onOpenDetails={actions.openDetails}
      onRefreshConflict={viewer.can({ type: "resolveConflict", keepMine: false }, "Owner")
        ? () => void viewer.send({ type: "resolveConflict", keepMine: false }, From.owner)
        : undefined}
    />
  );
}

function pdfMatchesFor(pages: readonly ViewerPayload["pdfPages"][number][], query: string): readonly number[] {
  const needle = query.trim().toLowerCase();
  if (!needle) return [];
  const hits: number[] = [];
  for (const page of pages) {
    const haystack = `${page.title ?? ""}\n${page.body ?? ""}`.toLowerCase();
    const count = haystack.split(needle).length - 1;
    for (let i = 0; i < count; i += 1) hits.push(page.pageNumber);
  }
  return hits;
}

function NativeMediaViewerSurface({ runtime, v, content, file, actions }: {
  readonly runtime: DriveRuntime;
  readonly v: ViewerState;
  readonly content: ViewerPayload | null;
  readonly file: DriveFile;
  readonly actions: ViewerActions;
}) {
  const viewer = useViewer(runtime);
  const [pdfQuery, setPdfQuery] = useState("");
  const [pdfMatchIdx, setPdfMatchIdx] = useState(0);
  const [textFindOpen, setTextFindOpen] = useState(false);
  const [textFindQuery, setTextFindQuery] = useState("");
  const [textMatchIdx, setTextMatchIdx] = useState(0);
  const [videoCaptionsOn, setVideoCaptionsOn] = useState(false);
  const [videoFullscreen, setVideoFullscreen] = useState(false);
  const [videoMoreOpen, setVideoMoreOpen] = useState(false);
  const [imageChromeVisible, setImageChromeVisible] = useState(true);
  const videoElRef = useRef<HTMLVideoElement | null>(null);
  const audioElRef = useRef<HTMLAudioElement | null>(null);

  const realDuration = content?.mediaDurationSec ?? 0;
  const shownPosition = content?.mediaPositionSec ?? v.positionSec;

  const syncMedia = (el: HTMLMediaElement | null, playing: boolean, sec: number, speed: number, seekEl: boolean) => {
    const upper = realDuration > 0 ? realDuration : v.durationSec;
    const clamped = Math.max(0, Math.min(upper, Math.round(sec)));
    if (el) {
      el.playbackRate = speed / 10;
      if (seekEl) el.currentTime = clamped;
      if (playing && el.paused) void Promise.resolve(el.play()).catch(() => undefined);
      else if (!playing && !el.paused) el.pause();
    }
    updateDriveStore(runtime, (now) => now.viewer ? ({ ...now, viewer: { ...now.viewer, mediaPositionSec: clamped } }) : now);
    const machineSec = Math.max(0, Math.min(v.durationSec, clamped));
    if (viewer.can({ type: "controlMedia", playing, sec: machineSec, speed }, "Owner")) {
      void viewer.send({ type: "controlMedia", playing, sec: machineSec, speed }, From.owner);
    }
  };

  const handleLoadedMetadata = (durationSec: number) => {
    const clean = Number.isFinite(durationSec) && durationSec > 0 ? Math.round(durationSec) : 0;
    updateDriveStore(runtime, (now) => now.viewer ? ({ ...now, viewer: { ...now.viewer, mediaDurationSec: clean } }) : now);
  };

  if (v.kind === "PdfFile" && content) {
    const matches = v.pdfSearching ? pdfMatchesFor(content.pdfPages, pdfQuery) : [];
    const safeIdx = matches.length > 0 ? pdfMatchIdx % matches.length : 0;
    return (
      <DrivePdfViewer
        fileName={file.name}
        pages={content.pdfPages}
        currentPage={Math.max(1, v.pdfPage)}
        searchOpen={v.pdfSearching}
        searchQuery={pdfQuery}
        matchIndex={safeIdx}
        matchCount={matches.length}
        onClose={actions.closeViewer}
        onOpenMore={actions.openMore}
        onToggleSearch={() => { if (viewer.can({ type: "togglePdfSearch" }, "Owner")) void viewer.send({ type: "togglePdfSearch" }, From.owner); }}
        onSearchQueryChange={(q) => { setPdfQuery(q); setPdfMatchIdx(0); }}
        onStepMatch={(delta) => {
          if (matches.length === 0) return;
          const nextIdx = (safeIdx + delta + matches.length) % matches.length;
          setPdfMatchIdx(nextIdx);
          const targetPage = matches[nextIdx];
          if (targetPage !== undefined && viewer.can({ type: "goPdfPage", page: targetPage }, "Owner")) {
            void viewer.send({ type: "goPdfPage", page: targetPage }, From.owner);
          }
        }}
        onSelectPage={(page) => { if (viewer.can({ type: "goPdfPage", page }, "Owner")) void viewer.send({ type: "goPdfPage", page }, From.owner); }}
      />
    );
  }
  if (v.kind === "VideoFile" && content) {
    const speeds = [5, 10, 15, 20] as const;
    return (
      <DriveVideoViewer
        fileName={file.name}
        mediaUrl={content.mediaUrl}
        videoRef={videoElRef}
        positionSeconds={shownPosition}
        durationSeconds={realDuration}
        playing={v.playing}
        playbackSpeed={v.speedTenths / 10}
        hasSidecarCaptions={content.mediaCaptions.length > 0}
        captionsEnabled={videoCaptionsOn}
        captions={content.mediaCaptions}
        fullscreen={videoFullscreen}
        moreOpen={videoMoreOpen}
        onClose={actions.closeViewer}
        onTogglePlay={() => syncMedia(videoElRef.current, !v.playing, shownPosition, v.speedTenths, false)}
        onSeek={(sec) => syncMedia(videoElRef.current, v.playing, sec, v.speedTenths, true)}
        onSkip={(delta) => syncMedia(videoElRef.current, v.playing, shownPosition + delta, v.speedTenths, true)}
        onTimeUpdate={(sec) => syncMedia(null, v.playing, sec, v.speedTenths, false)}
        onLoadedMetadata={handleLoadedMetadata}
        onEnded={() => syncMedia(videoElRef.current, false, realDuration, v.speedTenths, false)}
        onToggleCaptions={() => setVideoCaptionsOn((c) => !c)}
        onToggleFullscreen={() => setVideoFullscreen((f) => !f)}
        onMoreOpenChange={setVideoMoreOpen}
        onCycleSpeed={() => {
          const next = speeds[(speeds.indexOf(v.speedTenths as 5 | 10 | 15 | 20) + 1) % speeds.length];
          syncMedia(videoElRef.current, v.playing, shownPosition, next, false);
        }}
        onDownload={actions.downloadFile}
        onOpenDetails={actions.openDetails}
      />
    );
  }
  if (v.kind === "AudioFile" && content) {
    return (
      <DriveAudioViewer
        fileName={file.name}
        mediaUrl={content.mediaUrl}
        audioRef={audioElRef}
        positionSeconds={shownPosition}
        durationSeconds={realDuration}
        playing={v.playing}
        onClose={actions.closeViewer}
        onOpenMore={actions.openMore}
        onTogglePlay={() => syncMedia(audioElRef.current, !v.playing, shownPosition, v.speedTenths, false)}
        onSeek={(sec) => syncMedia(audioElRef.current, v.playing, sec, v.speedTenths, true)}
        onSkip={(delta) => syncMedia(audioElRef.current, v.playing, shownPosition + delta, v.speedTenths, true)}
        onTimeUpdate={(sec) => syncMedia(null, v.playing, sec, v.speedTenths, false)}
        onLoadedMetadata={handleLoadedMetadata}
        onEnded={() => syncMedia(audioElRef.current, false, realDuration, v.speedTenths, false)}
      />
    );
  }
  if (v.kind === "ImageFile" && content) {
    return (
      <DriveImageViewer
        fileName={file.name}
        imageUrl={content.imageUrl}
        zoom={v.imageZoomPct / 100}
        chromeVisible={imageChromeVisible}
        onClose={actions.closeViewer}
        onShare={actions.openShare}
        onOpenMore={actions.openMore}
        onToggleZoom={() => {
          const next = v.imageZoomPct > 100 ? 100 : 200;
          if (viewer.can({ type: "setImageZoom", zoom: next }, "Owner")) void viewer.send({ type: "setImageZoom", zoom: next }, From.owner);
        }}
        onToggleChrome={() => setImageChromeVisible((c) => !c)}
      />
    );
  }
  if (v.kind === "PlainTextFile" && content) {
    const text = content.textContent ?? "";
    const matchCount = textFindOpen && textFindQuery.trim() !== ""
      ? text.toLowerCase().split(textFindQuery.trim().toLowerCase()).length - 1
      : 0;
    return (
      <DriveTextViewer
        fileName={file.name}
        content={text}
        findOpen={textFindOpen}
        findQuery={textFindQuery}
        matchIndex={matchCount > 0 ? textMatchIdx % matchCount : 0}
        matchCount={matchCount}
        onClose={actions.closeViewer}
        onToggleFind={() => setTextFindOpen((o) => !o)}
        onFindQueryChange={(q) => { setTextFindQuery(q); setTextMatchIdx(0); }}
        onStepMatch={(delta) => setTextMatchIdx((i) => matchCount > 0 ? (i + delta + matchCount) % matchCount : 0)}
        onOpenWith={actions.openWithExternal}
        onOpenMore={actions.openMore}
      />
    );
  }
  if (v.kind === "HtmlFile" && content) {
    return (
      <DriveHtmlViewer
        fileName={file.name}
        htmlContent={content.htmlContent ?? ""}
        onClose={actions.closeViewer}
        onOpenWith={actions.openWithExternal}
        onOpenMore={actions.openMore}
      />
    );
  }
  return (
    <DriveFallbackViewer
      fileName={file.name}
      kind={uiKindOf(v.kind)}
      reason={content?.fallbackReason ?? "Loading preview…"}
      sizeLabel={file.size !== null ? formatBytes(file.size) : undefined}
      onClose={actions.closeViewer}
      onOpenMore={actions.openMore}
      onDownload={actions.downloadFile}
    />
  );
}

/** Full-screen Docs, Sheets, Slides editors and native PDF, video, audio, image, text and HTML viewers driven by `Viewer.Machine`. */
export function DriveViewerHost({ runtime, onOpenOverlay, onDownloadFile }: DriveViewerHostProps) {
  const viewer = useViewer(runtime);
  const snap = useDriveStore(runtime);
  const v = viewer.state;
  const content = snap.viewer;

  if (!v || !isOpen(v)) return null;
  const store = driveStoreOf(runtime);
  const file = content?.file ?? store.fileByNumber(v.itemId);
  if (!file) return null;

  const actions: ViewerActions = {
    closeViewer: () => {
      void runtime.runPromise(Effect.gen(function* () {
        const dm = yield* DriveMachine;
        const vm = yield* ViewerMachine;
        const dCur = yield* dm.get();
        const cur = yield* vm.get();
        if (dCur.online && cur.draft.sync === "Edited" && canSaveDraft(cur, "Owner")) {
          yield* vm.send({ type: "saveDraft" }, From.owner);
          yield* Stream.runHead(Stream.filter(vm.changes, (st) => !inFlight(st.saveAttempt)));
        }
        const after = yield* vm.get();
        if (canCloseViewer(after, "Owner")) yield* vm.send({ type: "closeViewer" }, From.owner);
      }).pipe(Effect.ignore));
    },
    openMore: () => onOpenOverlay({ kind: "overflow", file, fromSuggested: false }),
    openShare: () => onOpenOverlay({ kind: "share", file, focusAccess: false }),
    openExport: () => onOpenOverlay({ kind: "export", file }),
    openDetails: () => onOpenOverlay({ kind: "details", file }),
    openRename: () => onOpenOverlay({ kind: "prompt", action: "rename", file, initialValue: file.name }),
    downloadFile: () => onDownloadFile(file),
    openWithExternal: () => {
      void runtime.runPromise(Effect.gen(function* () {
        const dm = yield* DriveMachine;
        const dState = yield* dm.get();
        const itemNum = store.fileNumber(file.id);
        if (canSendCopyOrPrint(dState, itemNum, v.kind, false, "Owner")) {
          yield* dm.send({ type: "sendCopyOrPrint", itemId: itemNum, targetKind: v.kind, printMode: false }, From.owner);
          return;
        }
        onDownloadFile(file);
      }).pipe(Effect.ignore));
    },
  };

  const surface = (() => {
    if (v.loadError === "ViewerTooLarge" || v.loadError === "ViewerUnsupported" || v.loadError === "ViewerFailed" || v.loadError === "ViewerOffline") {
      const reason = v.loadError === "ViewerTooLarge"
        ? "This file exceeds the mobile preview size limit. Download it to open locally."
        : v.loadError === "ViewerOffline"
          ? "You are offline and this file is not pinned for offline access."
          : "Unable to load preview right now. Try downloading instead.";
      return (
        <DriveFallbackViewer
          fileName={file.name}
          kind={uiKindOf(v.kind)}
          reason={reason}
          sizeLabel={file.size !== null ? formatBytes(file.size) : undefined}
          onClose={actions.closeViewer}
          onOpenMore={actions.openMore}
          onDownload={actions.downloadFile}
        />
      );
    }
    if (v.kind === "GoogleDoc" && content) {
      return <DocsViewerSurface runtime={runtime} v={v} content={content} file={file} activeAccountNum={snap.activeAccountNum} actions={actions} />;
    }
    if (v.kind === "GoogleSheet" && content) {
      return <SheetsViewerSurface runtime={runtime} v={v} content={content} file={file} activeAccountNum={snap.activeAccountNum} actions={actions} />;
    }
    if (v.kind === "GoogleSlide" && content) {
      return <SlidesViewerSurface runtime={runtime} v={v} content={content} file={file} activeAccountNum={snap.activeAccountNum} actions={actions} />;
    }
    return <NativeMediaViewerSurface runtime={runtime} v={v} content={content} file={file} actions={actions} />;
  })();

  return (
    <div
      className="contents"
      data-alpha-sensitive={v.secret ? "true" : undefined}
      data-screen-withheld-view={v.secret ? "" : undefined}
    >
      {surface}
    </div>
  );
}
