// spec/app/drive/viewer.md, "Story: Open, view and edit Drive files safely"; spec/app/drive/viewer.md, "Story: Edit Docs, Sheets, Slides and Plain Text with conflict safety"; spec/app/drive/viewer.md, "Story: View PDF, media, images, text and sandboxed HTML safely"
import {
  buildDocCreateBullets,
  buildDocInsertPageBreak,
  buildDocInsertTable,
  buildDocUpdateParagraphStyle,
  buildDocUpdateTextStyle,
  buildSheetDeleteDimension,
  buildSheetDeleteTab,
  buildSheetFreezeRows,
  buildSheetInsertDimension,
  buildSheetRenameTab,
  buildSlideCreate,
  buildSlideDelete,
  buildSlideReorder,
  buildSlideSetBackground,
  type DriveFile,
} from "@elizaos/plugin-drive-client";
import {
  DriveAudioViewer,
  DriveBanner,
  DriveConfirmDialog,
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
import { Effect } from "effect";
import { useCallback, useRef, useState } from "react";
import { Machine as DriveMachine } from "../../gen/app__drive.effect.vibe";
import { useMachine as useDrive } from "../../gen/app__drive.react.ts";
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
  canExitEdit,
  canMutateSheetTabs,
  canMutateSlideFilmstrip,
  canRedoEdit,
  canUndoEdit,
  isOpen,
} from "../../gen/app__drive__viewer.ts";
import { inFlight } from "../../gen/kit__attempt.ts";
import { From } from "../runtime/index.vibe";
import {
  a1Column,
  buildSheetAddTabAs,
  buildSheetDuplicateTabAs,
  buildSheetRepeatCellFormat,
  buildSheetSortRows,
  buildSlideDuplicateAs,
  buildSlideRestoreBackground,
  formatBytes,
  hasFormula,
  insertSheetLine,
  namedStyleForDocStyle,
  rgbForDocColor,
  rgbForSlideTheme,
  rgbForSwatchFill,
  sheetCellText,
  toDocComments,
  toSheetComments,
  toSlideComments,
  uiKindOf,
} from "./mapping.ts";
import { type DriveLocalOverlay, type DriveRuntime, driveStoreOf, runWithDriveClient, updateDriveStore, useDriveStore } from "./runtime.ts";
import { DriveStore, type DriveStoreSnapshot, type SheetPendingEdit, type ViewerEditStep, canStepEdit, queueSlideRequests } from "./store.vibe";
import { leaveViewer, readPdfWords, settleDraft, sheetTabsRead } from "./viewer-shell.vibe";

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
  readonly onShareFile: (file: DriveFile) => void;
  readonly onDownloadFile: (file: DriveFile) => void;
}

interface ViewerActions {
  readonly closeViewer: () => void;
  readonly openMore: () => void;
  readonly openShare: () => void;
  readonly openExport: () => void;
  readonly openDetails: () => void;
  readonly openRename?: () => void;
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
    runWithDriveClient(runtime, activeAccountNum, ({ client, scope, store }) => Effect.gen(function* () {
      const res = yield* Effect.result(client.createComment(file.id, { content: text, ...(anchor ? { anchor } : {}) }, scope));
      if (res._tag === "Failure") {
        setCommentDraft((typedSince) => [text, typedSince].filter(Boolean).join(" "));
        yield* store.update((now) => ({ ...now, lastNotice: "Could not send comment" }));
        return;
      }
      yield* store.update((now) => now.viewer ? ({ ...now, viewer: { ...now.viewer, comments: [res.success, ...now.viewer.comments] } }) : now);
    }));
  }, [activeAccountNum, commentDraft, file.id, runtime]);

  const toggleResolveComment = useCallback((commentId: string, currentlyResolved: boolean) => {
    runWithDriveClient(runtime, activeAccountNum, ({ client, scope, store }) => Effect.gen(function* () {
      const res = yield* Effect.result(client.createReply(file.id, commentId, currentlyResolved
        ? { content: "Reopened", action: "reopen" }
        : { content: "Marked as resolved", action: "resolve" }, scope));
      if (res._tag === "Failure") {
        yield* store.update((now) => ({ ...now, lastNotice: currentlyResolved ? "Could not reopen comment" : "Could not resolve comment" }));
        return;
      }
      yield* store.update((now) => now.viewer ? ({
        ...now,
        viewer: {
          ...now.viewer,
          comments: now.viewer.comments.map((c) => c.id === commentId ? { ...c, resolved: !currentlyResolved, replies: [...c.replies, res.success] } : c),
        },
      }) : now);
    }));
  }, [activeAccountNum, file.id, runtime]);

  const replyComment = useCallback((commentId: string) => {
    const text = (replyDrafts[commentId] ?? "").trim();
    if (!text) return;
    setReplyDrafts((prev) => ({ ...prev, [commentId]: "" }));
    runWithDriveClient(runtime, activeAccountNum, ({ client, scope, store }) => Effect.gen(function* () {
      const res = yield* Effect.result(client.createReply(file.id, commentId, { content: text }, scope));
      if (res._tag === "Failure") {
        setReplyDrafts((prev) => ({ ...prev, [commentId]: [text, prev[commentId]].filter(Boolean).join(" ") }));
        yield* store.update((now) => ({ ...now, lastNotice: "Could not send reply" }));
        return;
      }
      yield* store.update((now) => now.viewer ? ({
        ...now,
        viewer: {
          ...now.viewer,
          comments: now.viewer.comments.map((c) => c.id === commentId ? { ...c, replies: [...c.replies, res.success] } : c),
        },
      }) : now);
    }));
  }, [activeAccountNum, file.id, replyDrafts, runtime]);

  return { commentDraft, setCommentDraft, replyDrafts, setReplyDrafts, postComment, toggleResolveComment, replyComment };
}

function runUndoOrRedo(runtime: DriveRuntime, direction: "undo" | "redo"): void {
  void runtime.runPromise(Effect.gen(function* () {
    const vm = yield* ViewerMachine;
    const store = yield* DriveStore;
    const fresh = yield* vm.get();
    const content = store.snapshot().viewer;
    if (content === null || !canStepEdit(content, direction, inFlight(fresh.saveAttempt))) return;
    if (direction === "undo" && canUndoEdit(fresh, "Owner")) {
      yield* store.undoViewerContent();
      yield* vm.send({ type: "undoEdit" }, From.owner);
    } else if (direction === "redo" && canRedoEdit(fresh, "Owner")) {
      yield* store.redoViewerContent();
      yield* vm.send({ type: "redoEdit" }, From.owner);
    }
    if (content.kind === "GoogleSheet" || content.kind === "GoogleSlide") yield* settleDraft();
  }).pipe(Effect.ignore));
}

function historyControls(viewer: ReturnType<typeof useViewer>, v: ViewerState, content: ViewerPayload) {
  const saving = inFlight(v.saveAttempt);
  return {
    canUndo: viewer.can({ type: "undoEdit" }, "Owner") && canStepEdit(content, "undo", saving),
    canRedo: viewer.can({ type: "redoEdit" }, "Owner") && canStepEdit(content, "redo", saving),
  };
}

interface WorkspaceSurfaceProps {
  readonly runtime: DriveRuntime;
  readonly v: ViewerState;
  readonly content: ViewerPayload;
  readonly file: DriveFile;
  readonly activeAccountNum: number;
  readonly actions: ViewerActions;
}

function viewerErrorNotice(v: ViewerState): string | undefined {
  if (v.content.status !== "Loaded") return undefined;
  if (v.loadError === "ViewerOffline") {
    return v.mode === "Editing" || v.draft.sync === "Edited"
      ? "You are offline. Changes could not be saved."
      : "You are offline. Viewing saved offline copy.";
  }
  if (v.loadError === "ViewerFailed") {
    return "Could not save changes. Your edits are still here — try saving again.";
  }
  return undefined;
}

function runWorkspaceEdit(
  runtime: DriveRuntime,
  canMutate: (state: ViewerState) => boolean,
  applyStore: (store: DriveStore.Shape) => Effect.Effect<void>,
  dispatchMutation: (vm: ViewerMachine.Shape) => Effect.Effect<unknown, unknown, never>,
): void {
  void runtime.runPromise(Effect.gen(function* () {
    const vm = yield* ViewerMachine;
    const store = yield* DriveStore;
    const s0 = yield* vm.get();
    if (s0.mode === "Viewing" && canEnterEdit(s0, "Owner")) {
      yield* vm.send({ type: "enterEdit" }, From.owner);
    }
    const s1 = yield* vm.get();
    if (!canMutate(s1)) return;
    yield* applyStore(store);
    yield* dispatchMutation(vm);
    yield* settleDraft();
  }).pipe(Effect.ignore));
}

function sharedEditorFooterProps(
  viewer: ReturnType<typeof useViewer>,
  content: ViewerPayload,
  comments: ReturnType<typeof useViewerComments>,
  actions: ViewerActions,
  anchor?: string,
) {
  return {
    onCommentDraftChange: comments.setCommentDraft,
    onAddComment: () => comments.postComment(anchor),
    onToggleResolveComment: (cid: string) => {
      const existing = content.comments.find((c) => c.id === cid);
      comments.toggleResolveComment(cid, existing?.resolved ?? false);
    },
    onShare: actions.openShare,
    onExport: actions.openExport,
    onOpenDetails: actions.openDetails,
    onRefreshConflict: viewer.can({ type: "resolveConflict", keepMine: false }, "Owner")
      ? () => void viewer.send({ type: "resolveConflict", keepMine: false }, From.owner)
      : undefined,
  };
}

function DocsViewerSurface({ runtime, v, content, file, activeAccountNum, actions }: WorkspaceSurfaceProps) {
  const drive = useDrive(runtime);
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
      : viewerErrorNotice(v);

  const applyDocMutation = (docAct: "DocEditText" | "DocFormat" | "DocInsert", nextBody: string, requestAt?: (last: number) => Readonly<Record<string, unknown>>) => {
    if (!content.doc) return;
    void runtime.runPromise(Effect.gen(function* () {
      const vm = yield* ViewerMachine;
      const store = yield* DriveStore;
      const fresh = yield* vm.get();
      if (!canApplyDocEdit(fresh, docAct, "Owner")) return;
      const readAgain = () => store.snapshot().viewer?.docPlaces[activeTab.id] === undefined;
      if (yield* store.setViewerDocBody(activeTab.id, nextBody, requestAt)) {
        yield* vm.send({ type: "applyDocEdit", docAct }, From.owner);
      } else {
        const lastNotice = readAgain()
          ? "Still updating the document. Try again in a moment."
          : "An image, table or break in that text cannot be removed here.";
        yield* store.update((now) => ({ ...now, lastNotice }));
      }
      if (readAgain()) yield* settleDraft();
    }).pipe(Effect.ignore));
  };

  const handleDocBodyChange = (nextBody: string) => applyDocMutation("DocEditText", nextBody);

  const handleDocFormat = (patch: Partial<DriveDocFormat>) => {
    setDocFormat((prev) => ({ ...prev, ...patch }));
    const isPara = patch.align !== undefined || patch.lineSpacing !== undefined || patch.style !== undefined;
    const fgRgb = patch.color !== undefined ? rgbForDocColor(patch.color) : undefined;
    const bgRgb = patch.highlight !== undefined ? rgbForSwatchFill(patch.highlight) : undefined;
    applyDocMutation("DocFormat", body, (last) => isPara
      ? buildDocUpdateParagraphStyle(1, Math.max(2, last), {
          ...(patch.align ? { alignment: patch.align === "center" ? "CENTER" : patch.align === "right" ? "END" : "START" } : {}),
          ...(patch.lineSpacing ? { lineSpacing: Math.round(patch.lineSpacing * 100) } : {}),
          ...(patch.style ? { namedStyleType: namedStyleForDocStyle(patch.style) } : {}),
        }, tabArg)
      : buildDocUpdateTextStyle(1, Math.max(2, last), {
          ...(patch.bold !== undefined ? { bold: patch.bold } : {}),
          ...(patch.italic !== undefined ? { italic: patch.italic } : {}),
          ...(patch.underline !== undefined ? { underline: patch.underline } : {}),
          ...(patch.strike !== undefined ? { strikethrough: patch.strike } : {}),
          ...(patch.fontSize !== undefined ? { fontSizePt: patch.fontSize } : {}),
          ...(fgRgb ? { foregroundColor: fgRgb } : {}),
          ...(bgRgb ? { backgroundColor: bgRgb } : {}),
        }, tabArg));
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
    if (kind === "link") {
      applyDocMutation("DocInsert", `${body}${body ? " " : ""}https://`);
      return;
    }
    applyDocMutation("DocInsert", body, (last) => kind === "indent"
      ? buildDocUpdateParagraphStyle(1, Math.max(2, last), { indentStartPt: 36 }, tabArg)
      : kind === "table"
        ? buildDocInsertTable(1, 3, 3, tabArg)
        : kind === "pagebreak"
          ? buildDocInsertPageBreak(last, tabArg)
          : buildDocCreateBullets(1, Math.max(2, last), kind === "number" ? "NUMBERED_DECIMAL_ALPHA_ROMAN" : "BULLET_DISC_CIRCLE_SQUARE", tabArg));
  };

  const doneEdit = () => {
    void runtime.runPromise(Effect.gen(function* () {
      const vm = yield* ViewerMachine;
      const after = yield* settleDraft();
      if (canExitEdit(after, "Owner")) {
        yield* vm.send({ type: "exitEdit" }, From.owner);
      }
    }).pipe(Effect.ignore));
  };

  const canUpgradeWrite = !v.writable && drive.can({ type: "requestWriteUpgrade" }, "Owner");
  const docEditable = v.writable && Boolean(content.doc);
  const docFindWords = docFindQuery.trim();
  const docFound = (flags: "i" | "gi") => new RegExp(docFindWords.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"), flags);

  return (
    <DriveDocsEditor
      title={file.name}
      body={body}
      editing={v.mode === "Editing"}
      writable={docEditable}
      canEdit={docEditable && viewer.can({ type: "enterEdit" }, "Owner")}
      onRequestWriteAccess={canUpgradeWrite ? () => void drive.send({ type: "requestWriteUpgrade" }, From.owner) : undefined}
      format={docFormat}
      formatTab={docFormatTab}
      printLayout={docPrintLayout}
      {...historyControls(viewer, v, content)}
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
      onStartEdit={() => { if (content.doc && viewer.can({ type: "enterEdit" }, "Owner")) void viewer.send({ type: "enterEdit" }, From.owner); }}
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
      onReplaceOne={() => { if (docFindWords) handleDocBodyChange(body.replace(docFound("i"), () => docReplaceQuery)); }}
      onReplaceAll={() => {
        if (docFindWords) handleDocBodyChange(body.replace(docFound("gi"), () => docReplaceQuery));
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
      {...sharedEditorFooterProps(viewer, content, comments, actions)}
    />
  );
}

function SheetsViewerSurface({ runtime, v, content, file, activeAccountNum, actions }: WorkspaceSurfaceProps) {
  const viewer = useViewer(runtime);
  const [sheetOverlay, setSheetOverlay] = useState<DriveSheetOverlay>(null);
  const [sheetFormatTab, setSheetFormatTab] = useState<"text" | "cell">("text");
  const [formulaDraft, setFormulaDraft] = useState<string | null>(null);
  const [renameTabDraft, setRenameTabDraft] = useState("");
  const comments = useViewerComments(runtime, activeAccountNum, file);

  const activeTabIdx = Math.max(0, v.activeSheet - 1);
  const activeSheet = content.sheets[activeTabIdx] ?? content.sheets[0];
  const sheetIdNum = Number(activeSheet?.id ?? 0) || 0;
  const { rowCount, frozenRowCount } = content.spreadsheet?.sheets.find((sheet) => sheet.sheetId === sheetIdNum) ?? {};
  const sheetRows = rowCount ?? 0;
  const cellText = sheetCellText(activeSheet, v.activeRow - 1, v.activeCol - 1);

  const runSheetEdit = (
    kind: { readonly type: "cell" } | { readonly type: "mut"; readonly mut: SheetMutation },
    applyStore: (store: DriveStore.Shape) => Effect.Effect<void>,
  ) => {
    if (!content.spreadsheet) return;
    if (content.sheetPendingRequests.some((edit) => edit.kind === "read")) {
      updateDriveStore(runtime, (now) => ({ ...now, lastNotice: "Still updating the sheet. Try again in a moment." }));
      void runtime.runPromise(settleDraft().pipe(Effect.ignore));
      return;
    }
    runWorkspaceEdit(
      runtime,
      (s1) => (kind.type === "cell" ? canApplyGridOrTextEdit(s1, "Owner") : canMutateSheetTabs(s1, kind.mut, "Owner")),
      applyStore,
      (vm) => (kind.type === "cell"
        ? vm.send({ type: "applyGridOrTextEdit" }, From.owner)
        : vm.send({ type: "mutateSheetTabs", mut: kind.mut }, From.owner)),
    );
  };

  const commitCell = () => {
    if (formulaDraft === null || formulaDraft === cellText) {
      setFormulaDraft(null);
      return;
    }
    const row = v.activeRow - 1;
    const col = v.activeCol - 1;
    runSheetEdit({ type: "cell" }, (store) => Effect.gen(function* () {
      yield* store.setViewerSheetCell(activeTabIdx, row, col, formulaDraft);
      setFormulaDraft(null);
    }));
  };

  const pushSheetBatch = (
    mut: SheetMutation,
    request: Readonly<Record<string, unknown>>,
    extraUpdate?: (now: DriveStoreSnapshot) => DriveStoreSnapshot,
    then: readonly SheetPendingEdit[] = [],
    back?: readonly SheetPendingEdit[],
  ) => {
    const again: readonly SheetPendingEdit[] = [{ kind: "request", request }, ...then];
    runSheetEdit({ type: "mut", mut }, (store) => Effect.gen(function* () {
      yield* store.pushViewerUndo(back === undefined ? { kind: "final" } : { kind: "send", back, again });
      yield* store.update((now) => {
        const base = extraUpdate ? extraUpdate(now) : now;
        return base.viewer ? ({
          ...base,
          viewer: { ...base.viewer, sheetPendingRequests: [...base.viewer.sheetPendingRequests, ...again] },
        }) : base;
      });
    }));
  };

  const rereadFormulas = (sheets: ViewerPayload["sheets"]): readonly SheetPendingEdit[] => sheets.filter(hasFormula)
    .map(({ id, name }) => ({ kind: "read", sheetId: String(id), sheetName: name }));

  const insertLine = (dimension: "ROWS" | "COLUMNS", at: number, blankCell: boolean) => {
    const formulas = rereadFormulas(content.sheets);
    pushSheetBatch("SheetSortFilter", buildSheetInsertDimension(sheetIdNum, dimension, at, at + 1), (now) => {
      if (!now.viewer) return now;
      if (blankCell) setFormulaDraft(null);
      return { ...now, viewer: { ...now.viewer, sheets: now.viewer.sheets.map((s, idx) => idx === activeTabIdx ? insertSheetLine(s, dimension, at) : s) } };
    }, formulas, [{ kind: "request", request: buildSheetDeleteDimension(sheetIdNum, dimension, at, at + 1) }, ...formulas]);
  };

  const sheetNameTaken = (name: string) => [...content.sheets.map((s) => s.name), ...(content.spreadsheet?.sheets.slice(sheetTabsRead).map((s) => s.title) ?? [])]
    .some((taken) => taken.toLowerCase() === name.toLowerCase());

  const freeSheetName = (nameOf: (n: number) => string, from: number) => {
    let n = from;
    while (sheetNameTaken(nameOf(n))) n += 1;
    return nameOf(n);
  };

  const newSheetId = () => crypto.getRandomValues(new Uint32Array(1))[0] >>> 1;

  const handleSheetCellFormat = (patch: Partial<DriveSheetCellFormat>) => {
    const row = v.activeRow - 1;
    const col = v.activeCol - 1;
    const key = `${row},${col}`;
    const known = activeSheet?.cellFormats?.[key] ?? {};
    const changed = Object.keys(patch) as (keyof DriveSheetCellFormat)[];
    const back = changed.every((field) => known[field] !== undefined)
      ? buildSheetRepeatCellFormat(sheetIdNum, row, col, Object.fromEntries(changed.map((field) => [field, known[field]])))
      : undefined;
    pushSheetBatch("SheetFormatCell", buildSheetRepeatCellFormat(sheetIdNum, row, col, patch), (now) => {
      if (!now.viewer) return now;
      const nextSheets = now.viewer.sheets.map((s, idx) => idx === activeTabIdx
        ? { ...s, cellFormats: { ...(s.cellFormats ?? {}), [key]: { ...(s.cellFormats?.[key] ?? {}), ...patch } } }
        : s);
      return { ...now, viewer: { ...now.viewer, sheets: nextSheets } };
    }, [], back && [{ kind: "request", request: back }]);
  };

  const handleSheetInsert = (kind: DriveSheetInsertKind) => {
    if (kind === "comment") {
      setSheetOverlay("comments");
      return;
    }
    if (kind === "rowAbove" || kind === "rowBelow") {
      insertLine("ROWS", kind === "rowAbove" ? Math.max(0, v.activeRow - 1) : v.activeRow, kind === "rowAbove");
    } else if (kind === "colLeft" || kind === "colRight") {
      insertLine("COLUMNS", kind === "colLeft" ? Math.max(0, v.activeCol - 1) : v.activeCol, kind === "colLeft");
    }
  };

  return (
    <DriveSheetsEditor
      title={file.name}
      sheets={content.sheets}
      activeTab={activeTabIdx}
      selectedRow={v.activeRow - 1}
      selectedCol={v.activeCol - 1}
      formulaDraft={formulaDraft ?? cellText}
      freezeHeader={content.freezeHeader}
      moreRows={sheetRows > v.windowEndRow ? {
        shown: v.windowEndRow,
        total: sheetRows,
        onLoad: viewer.can({ type: "expandSheetWindow" }, "Owner") ? () => void viewer.send({ type: "expandSheetWindow" }, From.owner) : undefined,
      } : undefined}
      {...historyControls(viewer, v, content)}
      activeOverlay={sheetOverlay}
      formatTab={sheetFormatTab}
      comments={toSheetComments(content.comments)}
      commentDraft={comments.commentDraft}
      renameTabDraft={renameTabDraft}
      conflictMessage={
        v.mode === "ConflictRefresh"
          ? "Spreadsheet changed elsewhere. Refresh to load the latest revision."
          : v.rateLimitBackoffMs > 0
            ? "Google Sheets rate limit reached. Waiting to retry…"
            : viewerErrorNotice(v)
      }
      saveStatus={inFlight(v.saveAttempt) ? "saving" : v.mode === "Editing" && v.draft.sync === "Kept" ? "saved" : undefined}
      onClose={actions.closeViewer}
      onRenameWorkbook={actions.openRename}
      onUndo={() => runUndoOrRedo(runtime, "undo")}
      onRedo={() => runUndoOrRedo(runtime, "redo")}
      onSelectCell={(r, c) => {
        setFormulaDraft(null);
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
        setFormulaDraft(null);
        if (viewer.can({ type: "selectSheetCell", sheetIdx: idx + 1, row: 1, col: 1 }, "Owner")) {
          void viewer.send({ type: "selectSheetCell", sheetIdx: idx + 1, row: 1, col: 1 }, From.owner);
        }
      }}
      onAddTab={() => {
        const name = freeSheetName((n) => `Sheet${n}`, content.sheets.length + 1);
        const id = newSheetId();
        pushSheetBatch("SheetAddTab", buildSheetAddTabAs(id, name), (now) => now.viewer ? ({
          ...now,
          viewer: { ...now.viewer, sheets: [...now.viewer.sheets, { id: String(id), name, displayCells: [["", ""], ["", ""]] }] },
        }) : now);
      }}
      onRenameTabDraftChange={setRenameTabDraft}
      onSaveRenameTab={() => {
        const nextName = renameTabDraft.trim();
        if (!nextName) return;
        if (nextName.toLowerCase() !== activeSheet?.name.toLowerCase() && sheetNameTaken(nextName)) {
          updateDriveStore(runtime, (now) => ({ ...now, lastNotice: `A sheet named “${nextName}” already exists.` }));
          return;
        }
        const renamed = (sheets: ViewerPayload["sheets"]) => sheets.map((s, idx) => idx === activeTabIdx ? { ...s, name: nextName } : s);
        pushSheetBatch(
          "SheetRenameTab",
          buildSheetRenameTab(sheetIdNum, nextName),
          (now) => now.viewer ? ({ ...now, viewer: { ...now.viewer, sheets: renamed(now.viewer.sheets) } }) : now,
          rereadFormulas(renamed(content.sheets)),
          activeSheet && [{ kind: "request", request: buildSheetRenameTab(sheetIdNum, activeSheet.name) }, ...rereadFormulas(content.sheets)],
        );
        setSheetOverlay(null);
      }}
      onDuplicateTab={() => {
        const name = freeSheetName((n) => `${activeSheet?.name ?? "Sheet"} (Copy${n > 1 ? ` ${n}` : ""})`, 1);
        const id = newSheetId();
        pushSheetBatch("SheetDuplicateTab", buildSheetDuplicateTabAs(sheetIdNum, id, name), (now) => now.viewer ? ({
          ...now,
          viewer: { ...now.viewer, sheets: [...now.viewer.sheets, { id: String(id), name, displayCells: activeSheet?.displayCells ?? [[""]], cellInputs: activeSheet?.cellInputs }] },
        }) : now);
      }}
      onDeleteTab={() => {
        if (content.sheets.length <= 1) return;
        pushSheetBatch("SheetDeleteTab", buildSheetDeleteTab(sheetIdNum), (now) => now.viewer ? ({
          ...now,
          viewer: { ...now.viewer, sheets: now.viewer.sheets.filter((_, idx) => idx !== activeTabIdx) },
        }) : now, rereadFormulas(content.sheets.filter((_, idx) => idx !== activeTabIdx)));
      }}
      onSortColumn={(direction) => {
        if (!activeSheet) return;
        pushSheetBatch(
          "SheetSortFilter",
          buildSheetSortRows(sheetIdNum, content.freezeHeader ? 1 : 0, Math.max(0, v.activeCol - 1), direction === "asc" ? "ASCENDING" : "DESCENDING"),
          (now) => now.viewer ? ({
            ...now,
            viewer: { ...now.viewer, sheets: now.viewer.sheets.map((s, idx) => idx === activeTabIdx ? { ...s, cellFormats: undefined } : s) },
          }) : now,
          [{ kind: "read", sheetId: String(sheetIdNum), sheetName: activeSheet.name }, ...rereadFormulas(content.sheets.filter((_, idx) => idx !== activeTabIdx))],
        );
      }}
      onToggleFreezeHeader={() => {
        const next = !content.freezeHeader;
        pushSheetBatch(
          "SheetFreezeToggle",
          buildSheetFreezeRows(sheetIdNum, next ? 1 : 0),
          (now) => now.viewer ? ({ ...now, viewer: { ...now.viewer, freezeHeader: next } }) : now,
          [],
          [{ kind: "request", request: buildSheetFreezeRows(sheetIdNum, next ? 0 : frozenRowCount || 1) }],
        );
      }}
      {...sharedEditorFooterProps(viewer, content, comments, actions, `${a1Column(v.activeCol - 1)}${v.activeRow}`)}
    />
  );
}

function SlidesViewerSurface({ runtime, v, content, file, activeAccountNum, actions }: WorkspaceSurfaceProps) {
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
    if (!content.presentation) return;
    runWorkspaceEdit(
      runtime,
      (s1) => (kind.type === "text" ? canApplyGridOrTextEdit(s1, "Owner") : canMutateSlideFilmstrip(s1, kind.mut, "Owner")),
      applyStore,
      (vm) => (kind.type === "text"
        ? vm.send({ type: "applyGridOrTextEdit" }, From.owner)
        : vm.send({ type: "mutateSlideFilmstrip", mut: kind.mut }, From.owner)),
    );
  };

  const updateSlideList = (
    mut: SlideMutation,
    nextSlides: (prev: ViewerPayload["slides"]) => ViewerPayload["slides"],
    requests: (prev: ViewerPayload["slides"]) => readonly Readonly<Record<string, unknown>>[],
    step: ViewerEditStep = { kind: "final" },
  ) => runSlideEdit({ type: "mut", mut }, (store) => Effect.gen(function* () {
    yield* store.pushViewerUndo(step);
    yield* store.update((now) => now.viewer ? ({
      ...now,
      viewer: { ...queueSlideRequests(now.viewer, requests(now.viewer.slides)), slides: nextSlides(now.viewer.slides) },
    }) : now);
  }));

  const commitSlideText = (patch: { readonly title?: string; readonly body?: string; readonly notes?: string }) => {
    runSlideEdit({ type: "text" }, (store) => store.setViewerSlideEdit(activeIdx, patch));
  };

  const handleSlideInsert = (kind: DriveSlideInsertKind) => {
    if (kind === "comment") {
      setSlideOverlay("comments");
      return;
    }
    if (kind === "text") {
      if (!activeSlide?.textIds?.body) {
        updateDriveStore(runtime, (now) => ({ ...now, lastNotice: "This slide has no text box to write in." }));
        return;
      }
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
      conflictMessage={
        v.mode === "ConflictRefresh"
          ? "Presentation changed elsewhere. Refresh to load the latest revision."
          : v.rateLimitBackoffMs > 0
            ? "Google Slides rate limit reached. Retrying shortly…"
            : viewerErrorNotice(v)
      }
      onClose={actions.closeViewer}
      onRenameTitle={actions.openRename}
      onSelectSlide={(idx) => { if (viewer.can({ type: "selectSlide", slideIdx: idx + 1 }, "Owner")) void viewer.send({ type: "selectSlide", slideIdx: idx + 1 }, From.owner); }}
      onSlideTitleChange={(title) => commitSlideText({ title })}
      onSlideBodyChange={(body) => commitSlideText({ body })}
      onSlideNotesChange={(notes) => commitSlideText({ notes })}
      onChangeSlideBackground={(theme: DriveSlideTheme) => {
        const slideId = activeSlide?.id ?? "slide-1";
        const themeOf = (slides: ViewerPayload["slides"]) => slides.find((slide) => slide.id === slideId)?.theme ?? "paper";
        const chosenBefore = [content, ...content.undoStack].some(({ slides }) => themeOf(slides) !== "paper");
        const back = chosenBefore
          ? buildSlideSetBackground(slideId, rgbForSlideTheme(themeOf(content.slides)))
          : buildSlideRestoreBackground(content.presentation, slideId);
        runSlideEdit({ type: "mut", mut: "SlideChangeBackground" }, (store) =>
          store.setViewerSlideEdit(activeIdx, { theme }, buildSlideSetBackground(slideId, rgbForSlideTheme(theme)), back),
        );
      }}
      onAddSlideWithLayout={(layoutId) => {
        const newId = `slide-${crypto.randomUUID()}`;
        updateSlideList(
          "SlideAdd",
          (prev) => [...prev, { id: newId, theme: "paper", title: "New slide", body: "", notes: "" }],
          (prev) => [buildSlideCreate(prev.length, layoutId, newId)],
        );
      }}
      onMoveSlide={(delta) => {
        const targetIdx = activeIdx + delta;
        if (targetIdx < 0 || targetIdx >= content.slides.length) return;
        const copy = [...content.slides];
        const [moved] = copy.splice(activeIdx, 1);
        copy.splice(targetIdx, 0, moved);
        const request = buildSlideReorder([moved.id], delta > 0 ? targetIdx + 1 : targetIdx);
        const back = buildSlideReorder([moved.id], delta > 0 ? activeIdx : activeIdx + 1);
        updateSlideList("SlideReorder", () => copy, () => [request], {
          kind: "send",
          back: [{ kind: "request", request: back }],
          again: [{ kind: "request", request }],
        });
      }}
      onDuplicateSlide={() => {
        if (!activeSlide) return;
        const newId = `slide-${crypto.randomUUID()}`;
        updateSlideList(
          "SlideDuplicate",
          (prev) => [...prev, { ...activeSlide, id: newId, textIds: undefined }],
          (prev) => [buildSlideDuplicateAs(activeSlide.id, newId), buildSlideReorder([newId], prev.length + 1)],
        );
      }}
      onDeleteSlide={() => {
        if (!activeSlide || content.slides.length <= 1) return;
        updateSlideList(
          "SlideDelete",
          (prev) => prev.filter((_, idx) => idx !== activeIdx),
          () => [buildSlideDelete(activeSlide.id)],
        );
      }}
      onInsert={handleSlideInsert}
      onToggleNotes={() => { if (viewer.can({ type: "toggleSpeakerNotes" }, "Owner")) void viewer.send({ type: "toggleSpeakerNotes" }, From.owner); }}
      onPresentModeChange={(next) => { if (next !== v.presenting && viewer.can({ type: "togglePresent" }, "Owner")) void viewer.send({ type: "togglePresent" }, From.owner); }}
      onTogglePresentHud={() => setPresentHud((p) => !p)}
      onOverlayChange={setSlideOverlay}
      {...sharedEditorFooterProps(viewer, content, comments, actions, String(v.activeSlide))}
    />
  );
}

function pdfMatchesFor(pages: readonly ViewerPayload["pdfPages"][number][], query: string): readonly number[] {
  const needle = query.trim().toLowerCase();
  if (!needle) return [];
  const hits: number[] = [];
  for (const page of pages) {
    const haystack = (page.text ?? "").replace(/\s+/gu, " ").toLowerCase();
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
        onToggleSearch={() => {
          if (!viewer.can({ type: "togglePdfSearch" }, "Owner")) return;
          void viewer.send({ type: "togglePdfSearch" }, From.owner);
          void runtime.runPromise(readPdfWords());
        }}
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
export function DriveViewerHost({ runtime, onOpenOverlay, onShareFile, onDownloadFile }: DriveViewerHostProps) {
  const drive = useDrive(runtime);
  const viewer = useViewer(runtime);
  const snap = useDriveStore(runtime);
  const v = viewer.state;
  const content = snap.viewer;

  if (!v || !isOpen(v)) return null;
  const store = driveStoreOf(runtime);
  const file = content?.file ?? store.fileByNumber(v.itemId);
  if (!file) return null;

  const actions: ViewerActions = {
    closeViewer: () => void runtime.runPromise(leaveViewer()),
    openMore: () => onOpenOverlay({ kind: "overflow", file, fromSuggested: false }),
    openShare: () => onShareFile(file),
    openExport: () => onOpenOverlay({ kind: "export", file }),
    openDetails: () => onOpenOverlay({ kind: "details", file }),
    openRename: drive.can({ type: "beginMutation", kind: "RenameItem", target: store.fileNumber(file.id), targetKind: v.kind, dest: 0 }, "Owner")
      ? () => onOpenOverlay({ kind: "prompt", action: "rename", file, initialValue: file.name })
      : undefined,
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

  const showFallback = v.loadError === "ViewerTooLarge"
    || v.loadError === "ViewerUnsupported"
    || (v.content.status !== "Loaded" && (v.loadError === "ViewerFailed" || v.loadError === "ViewerOffline"));
  const isWorkspaceSurface = !showFallback && Boolean(content) && (v.kind === "GoogleDoc" || v.kind === "GoogleSheet" || v.kind === "GoogleSlide");
  const nativeNotice = !showFallback && !isWorkspaceSurface ? viewerErrorNotice(v) : undefined;

  const surface = (() => {
    if (showFallback) {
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
      {nativeNotice ? (
        <div role="status" className="pointer-events-none absolute inset-x-0 top-[calc(max(--spacing(2.5),var(--alpha-safe-top))+--spacing(14))] z-toast">
          <DriveBanner message={nativeNotice} />
        </div>
      ) : null}
      <DriveConfirmDialog
        open={content?.leaveBlocked ?? false}
        variant="deleteForever"
        title="Discard changes?"
        description="Your latest edits could not be saved to Google Drive. Leaving now loses them."
        confirmLabel="Discard"
        cancelLabel="Keep editing"
        onCancel={() => updateDriveStore(runtime, (now) => now.viewer ? ({ ...now, viewer: { ...now.viewer, leaveBlocked: false } }) : now)}
        onConfirm={() => { if (canCloseViewer(v, "Owner")) void viewer.send({ type: "closeViewer" }, From.owner); }}
      />
    </div>
  );
}
