// spec/app/drive/index.md, "Story: Browse my Google Drive"; spec/app/drive/index.md, "Story: Create, organize, upload, download and trash files safely"
import type { DriveFile } from "@elizaos/plugin-drive-client";
import {
  DriveActivityFeed,
  DriveBanner,
  DriveBottomNav,
  DriveBreadcrumbs,
  DriveCreateFab,
  type DriveCreateKind,
  DriveEmptyView,
  DriveFileGrid,
  DriveFileList,
  type DriveItemSummary,
  DriveOfflineBanner,
  DriveSelectionTopBar,
  DriveSettingsView,
  DriveSortViewBar,
  DriveStorageSummary,
  DriveSubTabs,
  DriveSubfolderTopBar,
  DriveSuggestedFoldersStrip,
  DriveTopBar,
  DriveUndoToast,
  DriveUploadToast,
  Spinner,
  cn,
} from "@repo/ui";
import { Effect, Stream } from "effect";
import { CloudOff, FolderOpen, HardDrive, Lock, Star, Trash2, Users } from "lucide-react";
import { type ReactNode, use, useCallback, useRef, useState } from "react";
import { Machine as DriveMachine } from "../../gen/app__drive.effect.vibe";
import { useMachine as useDrive } from "../../gen/app__drive.react.ts";
import {
  type Drive as DriveState,
  canCancelUpload,
  canCopyItemLink,
  canNavigateUp,
  canStartUpload,
  canToggleOfflinePin,
  canToggleSelect,
  createAllowedHere,
  createTargetFolder,
  readiness,
} from "../../gen/app__drive.ts";
import { maxUploadBytes } from "../../gen/app__drive__access.ts";
import { Machine as SharingMachine } from "../../gen/app__drive__sharing.effect.vibe";
import { useMachine as useSharing } from "../../gen/app__drive__sharing.react.ts";
import {
  canDismissPending,
  canOpenPanel,
  canStageEmptyTrash,
} from "../../gen/app__drive__sharing.ts";
import { useMachine as useViewer } from "../../gen/app__drive__viewer.react.ts";
import { viewerKindFor } from "../../gen/app__drive__viewer.ts";
import { useMachineSelector as useShell } from "../../gen/app__shell.react.ts";
import type { Shell as ShellState } from "../../gen/app__shell.ts";
import { pickLocalFiles } from "../platform/index.vibe";
import { From, untimed } from "../runtime/index.vibe";
import { type Alpha, useTimed } from "../runtime/ui.tsx";
import { AppBack } from "../shell/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { DriveOverlays } from "./DriveOverlays.tsx";
import { DriveViewerHost } from "./DriveViewerHost.tsx";
import {
  exportFormatOfExt,
  exportOptionsFor,
  fileKindOfMime,
  specRoleOf,
  specTabOf,
  toActivityItems,
  toItemSummary,
  toSharedDriveSummary,
  uiSortKeyOf,
  uiTabOf,
} from "./mapping.ts";
import { type DriveLocalOverlay, type DriveRuntime, buildSharePanelEvent, dispatchProposalDecision, driveStoreOf, driveUiAccounts, folderTrailOf, openSettingsView, runWithDriveClient, stageDeleteForeverForFile, updateDriveStore, useDriveStore } from "./runtime.ts";
import { clearDriveCache, requestDriveReadConsent, setWifiOnly, showFolder, syncDriveAccounts } from "./shell.vibe";
import { DriveStore } from "./store.vibe";

const assistantAtBar = (shell: ShellState | undefined) => shell?.assistant === "Bar";

const homeSubTabs = [
  { id: "suggested" as const, label: "Suggested" },
  { id: "activity" as const, label: "Activity" },
];

const filesSubTabs = [
  { id: "myDrive" as const, label: "My Drive" },
  { id: "sharedDrives" as const, label: "Shared drives" },
];

const drawerTitles: Record<Exclude<DriveState["drawerView"], "NoDrawerView">, string> = {
  RecentView: "Recent",
  OfflineView: "Offline",
  TrashView: "Trash",
  SettingsView: "Settings",
  StorageView: "Storage",
};

function DriveTopChrome({ runtime, d, listSummaries, selectedFileIds, leading, onOverlayChange, onStartDownload, onShareFile, onDeleteForever }: {
  readonly runtime: DriveRuntime;
  readonly d: DriveState;
  readonly listSummaries: readonly DriveItemSummary[];
  readonly selectedFileIds: readonly string[];
  readonly leading?: ReactNode;
  readonly onOverlayChange: (next: DriveLocalOverlay) => void;
  readonly onStartDownload: (file: DriveFile) => void;
  readonly onShareFile: (file: DriveFile) => void;
  readonly onDeleteForever: (file: DriveFile) => void;
}) {
  const drive = useTimed(runtime, useDrive);
  const snap = useDriveStore(runtime);
  const store = driveStoreOf(runtime);
  const { active } = driveUiAccounts(snap, runtime);
  const selecting = d.selectedIds.length > 0;
  const inSubfolder = d.tab === "FilesTab" && d.drawerView === "NoDrawerView" && d.folderStack.length > 0;

  if (selecting) {
    const selectedFiles = selectedFileIds.flatMap((id) => {
      const f = store.fileById(id);
      return f ? [f] : [];
    });
    const firstFile = selectedFiles[0];
    const firstNonFolder = selectedFiles.find((f) => fileKindOfMime(f.mimeType) !== "DriveFolder");
    const selectableVisible = listSummaries.filter((item) => item.kind !== "sharedDrive");
    return (
      <DriveSelectionTopBar
        selectedCount={d.selectedIds.length}
        inTrash={d.drawerView === "TrashView"}
        onClose={() => { if (drive.can({ type: "clearSelection" }, "Owner")) void drive.send({ type: "clearSelection" }, From.owner); }}
        onSelectAll={selectableVisible.length > d.selectedIds.length
          ? () => {
              void runtime.runPromise(Effect.gen(function* () {
                const dm = yield* DriveMachine;
                for (const item of selectableVisible) {
                  const num = store.fileNumber(item.id);
                  const cur = yield* dm.get();
                  if (!cur.selectedIds.includes(num) && canToggleSelect(cur, num, "Owner")) {
                    yield* dm.send({ type: "toggleSelect", itemId: num }, From.owner);
                  }
                }
              }).pipe(Effect.ignore));
            }
          : undefined}
        onShare={firstFile && !firstFile.trashed ? () => onShareFile(firstFile) : undefined}
        onStar={drive.can({ type: "batchMutation", kind: "ToggleStar", dest: 0 }, "Owner")
          ? () => void drive.send({ type: "batchMutation", kind: "ToggleStar", dest: 0 }, From.owner)
          : undefined}
        onMove={drive.can({ type: "batchMutation", kind: "MoveItem", dest: 0 }, "Owner")
          ? () => onOverlayChange({ kind: "move", mode: "move", fileIds: selectedFileIds })
          : undefined}
        onTrash={drive.can({ type: "stageBatchTrash", now: untimed }, "Owner")
          ? () => void drive.send({ type: "stageBatchTrash", now: untimed }, From.owner)
          : undefined}
        onDownload={firstNonFolder ? () => onStartDownload(firstNonFolder) : undefined}
        onMakeOffline={firstNonFolder
          ? () => {
              void runtime.runPromise(Effect.gen(function* () {
                const dm = yield* DriveMachine;
                for (const f of selectedFiles) {
                  const kind = fileKindOfMime(f.mimeType);
                  if (kind === "DriveFolder") continue;
                  const cur = yield* dm.get();
                  if (cur.account !== d.account || cur.pinVisit !== d.pinVisit) return;
                  const num = store.fileNumber(f.id);
                  if (!cur.offlinePinned.includes(num) && canToggleOfflinePin(cur, num, kind, "Owner")) {
                    yield* dm.send({ type: "toggleOfflinePin", itemId: num, targetKind: kind }, From.owner);
                  }
                }
              }).pipe(Effect.ignore));
            }
          : undefined}
        onCopyLink={firstFile
          ? () => {
              const num = store.fileNumber(firstFile.id);
              void runtime.runPromise(Effect.gen(function* () {
                const dm = yield* DriveMachine;
                const cur = yield* dm.get();
                if (canCopyItemLink(cur, num, "Owner")) yield* dm.send({ type: "copyItemLink", itemId: num }, From.owner);
              }).pipe(Effect.ignore));
            }
          : undefined}
        onRestore={drive.can({ type: "batchMutation", kind: "RestoreItem", dest: 0 }, "Owner")
          ? () => void drive.send({ type: "batchMutation", kind: "RestoreItem", dest: 0 }, From.owner)
          : undefined}
        onDeleteForever={d.drawerView === "TrashView" && firstFile ? () => onDeleteForever(firstFile) : undefined}
      />
    );
  }
  const openSearch = drive.can({ type: "openSearch" }, "Owner") ? () => void drive.send({ type: "openSearch" }, From.owner) : undefined;
  if (d.drawerView !== "NoDrawerView") {
    return (
      <DriveSubfolderTopBar
        title={drawerTitles[d.drawerView]}
        onBack={() => { if (drive.can({ type: "selectTab", tab: d.tab }, "Owner")) void drive.send({ type: "selectTab", tab: d.tab }, From.owner); }}
        onOpenSearch={openSearch}
      />
    );
  }
  if (inSubfolder) {
    return (
      <DriveSubfolderTopBar
        title={folderTrailOf(d, snap, store).at(-1)?.name ?? "Folder"}
        onBack={() => { if (drive.can({ type: "navigateUp" }, "Owner")) void drive.send({ type: "navigateUp" }, From.owner); }}
        onOpenSearch={openSearch}
      />
    );
  }
  return (
    <DriveTopBar
      leading={leading}
      account={active}
      onOpenDrawer={() => { if (drive.can({ type: "openDrawer" }, "Owner")) void drive.send({ type: "openDrawer" }, From.owner); }}
      onOpenSearch={openSearch}
      onOpenAccountSwitcher={() => onOverlayChange({ kind: "accountSwitcher" })}
    />
  );
}

function DriveBodyContent({ runtime, d, listSummaries, selectedFileIds, onOpenFile, onItemPress, onItemLongPress, onOverlayChange }: {
  readonly runtime: DriveRuntime;
  readonly d: DriveState;
  readonly listSummaries: readonly DriveItemSummary[];
  readonly selectedFileIds: readonly string[];
  readonly onOpenFile: (file: DriveFile) => void;
  readonly onItemPress: (item: DriveItemSummary) => void;
  readonly onItemLongPress: (item: DriveItemSummary) => void;
  readonly onOverlayChange: (next: DriveLocalOverlay) => void;
}) {
  const drive = useTimed(runtime, useDrive);
  const snap = useDriveStore(runtime);
  const store = driveStoreOf(runtime);
  const [replyingId, setReplyingId] = useState<string | null>(null);
  const [replyDrafts, setReplyDrafts] = useState<Record<string, string>>({});
  const [repliedIds, setRepliedIds] = useState<ReadonlySet<string>>(() => new Set());

  const { active } = driveUiAccounts(snap, runtime);
  const stateReadiness = readiness(d);
  const inDrawerScreen = d.drawerView !== "NoDrawerView";
  const selecting = d.selectedIds.length > 0;
  const offlineSet = new Set(snap.offlineFileIds);

  if (stateReadiness === "SignedOut") {
    const hasLinkedGoogleAccount = (d.signedIn && d.account > 0) || snap.accounts.length > 0;
    const refreshAccounts = () => {
      void runtime.runPromise(syncDriveAccounts().pipe(Effect.ignore));
    };
    if (hasLinkedGoogleAccount) {
      return (
        <DriveEmptyView
          icon={<HardDrive className="size-7" />}
          title="Allow Google Drive access"
          description="Your Google account is connected, but Drive reading is not enabled yet. Allow Drive access to browse and open your files."
          actionLabel="Allow Drive access"
          onAction={() => { void runtime.runPromise(requestDriveReadConsent(d.account > 0 ? d.account : undefined).pipe(Effect.ignore)); }}
          secondaryActionLabel="Check accounts"
          onSecondaryAction={refreshAccounts}
          tertiaryActionLabel="Open Settings"
          onTertiaryAction={() => openSettingsView(runtime)}
        />
      );
    }
    return (
      <DriveEmptyView
        icon={<HardDrive className="size-7" />}
        title="Connect Google Drive"
        description="Sign in to your Google account in Settings to view, edit, upload, and share Drive files."
        actionLabel="Open Settings"
        onAction={() => openSettingsView(runtime)}
        secondaryActionLabel="Check accounts"
        onSecondaryAction={refreshAccounts}
      />
    );
  }
  if (d.drawerView === "SettingsView") {
    return (
      <DriveSettingsView
        account={active}
        wifiOnly={snap.wifiOnly}
        cacheMb={Math.round((snap.offlineCacheBytes / (1024 * 1024)) * 10) / 10}
        onToggleWifiOnly={(next) => { void runtime.runPromise(setWifiOnly(next)); }}
        onClearCache={() => { void runtime.runPromise(clearDriveCache(snap, d.pinVisit)); }}
        onOpenAccountSettings={() => openSettingsView(runtime)}
      />
    );
  }
  if (!d.online && d.drawerView !== "OfflineView") {
    return (
      <DriveEmptyView
        icon={<CloudOff className="size-7" />}
        title="You’re offline"
        description="Reconnect to browse Drive, or open Offline files to view items pinned on this device."
        actionLabel="View Offline files"
        onAction={() => {
          if (drive.can({ type: "selectDrawerView", view: "OfflineView" }, "Owner")) {
            void drive.send({ type: "selectDrawerView", view: "OfflineView" }, From.owner);
          }
        }}
      />
    );
  }
  const retryListing = drive.can({ type: "retryListing" }, "Owner") ? () => void drive.send({ type: "retryListing" }, From.owner) : undefined;
  if (d.listing.status === "Failed" && d.pageCursor === 0) {
    return (
      <DriveEmptyView
        icon={<CloudOff className="size-7" />}
        title="Files didn’t load"
        description={d.drawerView === "OfflineView" ? undefined : "Google Drive did not answer."}
        actionLabel="Try again"
        onAction={retryListing}
      />
    );
  }
  if (d.tab === "HomeTab" && !inDrawerScreen && d.homeSection === "ActivitySection") {
    const activities = toActivityItems(snap.files, snap.proposalsByFile, snap.commentsByFile, snap.resolvedProposals, {
      replyingId,
      drafts: replyDrafts,
      repliedIds,
    });
    return (
      <DriveActivityFeed
        activities={activities}
        onOpenFile={(fileId) => {
          const file = store.fileById(fileId);
          if (file) onOpenFile(file);
        }}
        onResolveProposal={(activity, decision) => {
          const file = activity.fileId ? store.fileById(activity.fileId) : undefined;
          if (!file || !activity.proposalId) return;
          const proposalId = activity.proposalId;
          const itemNum = store.fileNumber(file.id);
          const propNum = store.proposalNumber(proposalId);
          const matchingProposal = (snap.proposalsByFile.get(file.id) ?? []).find((p) => p.proposalId === proposalId);
          const rawRole = matchingProposal?.rolesAndViews[0]?.role ?? "reader";
          const requestedRole = specRoleOf(rawRole === "writer" ? "editor" : rawRole === "commenter" ? "commenter" : "viewer");
          const openEvt = buildSharePanelEvent(d, file, itemNum, { inTrash: false, canDeleteChildrenCap: false, trashCount: 0 });
          void runtime.runPromise(Effect.gen(function* () {
            const st = yield* DriveStore;
            const sm = yield* SharingMachine;
            if (st.snapshot().writeGeneration !== snap.writeGeneration || st.snapshot().activeAccountNum !== openEvt.account) return;
            const cur = yield* sm.get();
            if (!canOpenPanel(cur, openEvt.account, openEvt.grant, openEvt.online, openEvt.itemId, openEvt.inTrash, openEvt.isSharedDrive, openEvt.canShareCap, openEvt.canDeleteCap, openEvt.canDeleteChildrenCap, openEvt.trashCount, "Owner")) return;
            yield* sm.send(openEvt, From.owner);
            yield* Stream.runHead(Stream.filter(sm.changes, (s) => s.permissionsRead.status !== "Loading"));
            const fresh = yield* sm.get();
            if (fresh.account !== d.account || fresh.itemId !== itemNum || fresh.permissionsRead.ticket !== cur.permissionsRead.ticket + 1) return;
            yield* dispatchProposalDecision(sm, fresh, propNum, requestedRole, decision);
          }).pipe(Effect.ignore));
        }}
        onStartReply={(activityId) => setReplyingId(activityId)}
        onReplyDraftChange={(activityId, text) => setReplyDrafts((prev) => ({ ...prev, [activityId]: text }))}
        onSendReply={(activityId) => {
          const draft = (replyDrafts[activityId] ?? "").trim();
          const parts = activityId.split(":");
          if (!draft || parts.length < 3) return;
          const [, fileId, commentId] = parts;
          runWithDriveClient(runtime, d.account, ({ client, scope, store: st }) => Effect.gen(function* () {
            const res = yield* Effect.result(client.createReply(fileId, commentId, { content: draft }, scope));
            if (res._tag === "Success") {
              setReplyingId(null);
              setReplyDrafts((prev) => ({ ...prev, [activityId]: "" }));
              setRepliedIds((prev) => new Set([...prev, activityId]));
              yield* st.update((now) => ({ ...now, lastNotice: "Reply sent" }));
            } else {
              yield* st.update((now) => ({ ...now, lastNotice: "Could not send reply" }));
            }
          }));
        }}
      />
    );
  }
  if (listSummaries.length === 0) {
    if (d.listing.status === "Loading") {
      return (
        <div role="status" aria-label="Loading files" className="flex flex-1 items-center justify-center py-16">
          <Spinner className="size-6 text-drive-muted" />
        </div>
      );
    }
    const emptyIcon = d.drawerView === "TrashView" ? <Trash2 className="size-7" />
      : d.tab === "StarredTab" ? <Star className="size-7" />
      : d.tab === "SharedTab" ? <Users className="size-7" />
      : <FolderOpen className="size-7" />;
    const emptyTitle = d.drawerView === "TrashView" ? "Trash is empty"
      : d.drawerView === "OfflineView" ? "No offline files"
      : d.tab === "StarredTab" ? "No starred files"
      : d.tab === "SharedTab" ? "Nothing shared with you yet"
      : "No files here";
    return <DriveEmptyView icon={emptyIcon} title={emptyTitle} />;
  }

  const fromSuggested = d.tab === "HomeTab" && !inDrawerScreen && d.homeSection === "SuggestedSection";
  const dismissedSet = new Set(snap.dismissedSuggestedIds);
  const suggestedFolders = snap.files
    .filter((f) => fileKindOfMime(f.mimeType) === "DriveFolder" && !f.trashed && !dismissedSet.has(f.id))
    .slice(0, 8)
    .map((f) => toItemSummary(f, offlineSet, d.online));

  const openItemActions = (item: DriveItemSummary, isSug: boolean) => {
    const found = store.fileById(item.id);
    if (found) onOverlayChange({ kind: "overflow", file: found, fromSuggested: isSug });
  };
  const sharedCollectionProps = {
    items: listSummaries,
    selecting,
    selectedIds: selectedFileIds,
    fromSuggested,
    onItemPress,
    onItemLongPress,
    onOpenActions: openItemActions,
  };

  return (
    <div className="flex flex-col pb-24">
      {fromSuggested && suggestedFolders.length > 0 ? (
        <DriveSuggestedFoldersStrip
          folders={suggestedFolders}
          onOpenFolder={(id) => {
            const found = store.fileById(id);
            if (found) onOpenFile(found);
          }}
        />
      ) : null}
      {d.viewMode === "GridView" ? (
        <DriveFileGrid {...sharedCollectionProps} />
      ) : (
        <DriveFileList {...sharedCollectionProps} showReasonLine={fromSuggested || d.tab === "SharedTab" || d.drawerView === "RecentView"} />
      )}
      {retryListing ? (
        <DriveBanner icon={<CloudOff className="size-4" />} message="More files didn’t load." actionLabel="Try again" onAction={retryListing} />
      ) : null}
      {d.hasMore && drive.can({ type: "loadMore" }, "Owner") ? (
        <div className="flex justify-center py-3">
          <button
            type="button"
            onClick={() => void drive.send({ type: "loadMore" }, From.owner)}
            className="rounded-full border border-drive-border bg-drive-surface px-4 py-2 text-sm font-medium text-drive-fg"
          >
            Load more
          </button>
        </div>
      ) : null}
    </div>
  );
}

function DriveMiddleChrome({ runtime, d, hasItems, onOpenSort, onTriggerEmptyTrash }: {
  readonly runtime: DriveRuntime;
  readonly d: DriveState;
  readonly hasItems: boolean;
  readonly onOpenSort: () => void;
  readonly onTriggerEmptyTrash: () => void;
}) {
  const drive = useTimed(runtime, useDrive);
  const snap = useDriveStore(runtime);
  const store = driveStoreOf(runtime);
  const stateReadiness = readiness(d);
  const inDrawerScreen = d.drawerView !== "NoDrawerView";
  const inSubfolder = d.tab === "FilesTab" && !inDrawerScreen && d.folderStack.length > 0;
  const usedGb = Math.round(((snap.about?.storageQuota.usage ?? 0) / (1024 ** 3)) * 10) / 10;
  const totalGb = Math.round(((snap.about?.storageQuota.limit ?? 15 * 1024 ** 3) / (1024 ** 3)) * 10) / 10;

  return (
    <>
      {!d.online ? <DriveOfflineBanner /> : null}
      {stateReadiness === "ReadOnly" ? (
        <DriveBanner
          icon={<Lock className="size-4" />}
          message="Read-only Google Drive access. Grant write access to upload, edit, or share."
          actionLabel={drive.can({ type: "requestWriteUpgrade" }, "Owner") ? "Allow editing" : undefined}
          onAction={drive.can({ type: "requestWriteUpgrade" }, "Owner") ? () => void drive.send({ type: "requestWriteUpgrade" }, From.owner) : undefined}
        />
      ) : null}
      {d.drawerView === "TrashView" && hasItems ? (
        <DriveBanner
          icon={<Trash2 className="size-4" />}
          message="Items in trash are deleted forever after 30 days."
          actionLabel={d.grant.write && d.online ? "Empty trash" : undefined}
          onAction={d.grant.write && d.online ? onTriggerEmptyTrash : undefined}
        />
      ) : null}
      {d.drawerView === "StorageView" ? <DriveStorageSummary usedGb={usedGb} totalGb={totalGb} /> : null}
      {!inDrawerScreen && d.tab === "HomeTab" && stateReadiness !== "SignedOut" ? (
        <DriveSubTabs
          tabs={homeSubTabs}
          active={d.homeSection === "ActivitySection" ? "activity" : "suggested"}
          onSelect={(sec) => {
            const section = sec === "activity" ? "ActivitySection" : "SuggestedSection";
            if (drive.can({ type: "selectHomeSection", section }, "Owner")) void drive.send({ type: "selectHomeSection", section }, From.owner);
          }}
        />
      ) : null}
      {!inDrawerScreen && d.tab === "FilesTab" && !inSubfolder && stateReadiness !== "SignedOut" ? (
        <DriveSubTabs
          tabs={filesSubTabs}
          active={d.filesRoot === "SharedDrivesRoot" ? "sharedDrives" : "myDrive"}
          onSelect={(root) => {
            const filesRoot = root === "sharedDrives" ? "SharedDrivesRoot" : "MyDriveRoot";
            if (drive.can({ type: "selectFilesRoot", root: filesRoot }, "Owner")) {
              void drive.send({ type: "selectFilesRoot", root: filesRoot }, From.owner);
            }
          }}
        />
      ) : null}
      {inSubfolder ? (
        <DriveBreadcrumbs
          crumbs={[
            { id: "root", label: d.filesRoot === "SharedDrivesRoot" ? "Shared drives" : "My Drive" },
            ...folderTrailOf(d, snap, store).map((seg) => ({ id: seg.fileId, label: seg.name })),
          ]}
          onNavigate={(depth) => {
            if (depth === 0) {
              if (drive.can({ type: "navigateBreadcrumbRoot" }, "Owner")) void drive.send({ type: "navigateBreadcrumbRoot" }, From.owner);
              return;
            }
            void runtime.runPromise(Effect.gen(function* () {
              const dm = yield* DriveMachine;
              for (let cur = yield* dm.get(); cur.folderStack.length > depth && canNavigateUp(cur, "Owner"); cur = yield* dm.get()) {
                yield* dm.send({ type: "navigateUp" }, From.owner);
              }
            }).pipe(Effect.ignore));
          }}
        />
      ) : null}
      {stateReadiness !== "SignedOut" && d.drawerView !== "SettingsView" && !(d.tab === "HomeTab" && !inDrawerScreen && d.homeSection === "ActivitySection") ? (
        <DriveSortViewBar
          sortBy={uiSortKeyOf(d.sortKey)}
          sortAsc={d.sortDir === "Asc"}
          viewMode={d.viewMode === "GridView" ? "grid" : "list"}
          onOpenSort={onOpenSort}
          onChangeViewMode={(mode) => {
            const wanted = mode === "grid" ? "GridView" : "ListView";
            if (wanted !== d.viewMode && drive.can({ type: "toggleViewMode" }, "Owner")) void drive.send({ type: "toggleViewMode" }, From.owner);
          }}
        />
      ) : null}
    </>
  );
}

function useDriveAppActions(
  runtime: DriveRuntime,
  d: DriveState | undefined,
  setOverlay: (next: DriveLocalOverlay) => void,
  setFabOpen: (open: boolean) => void,
) {
  const drive = useTimed(runtime, useDrive);
  const viewer = useViewer(runtime);
  const sharing = useSharing(runtime);
  const snap = useDriveStore(runtime);
  const store = driveStoreOf(runtime);
  const offlineSet = new Set(snap.offlineFileIds);

  const openFileOrFolder = (file: DriveFile) => {
    if (!d) return;
    const kind = fileKindOfMime(file.mimeType);
    if (kind === "DriveFolder") {
      const folderNum = store.fileNumber(file.id);
      if (drive.can({ type: "enterFolder", folderId: folderNum }, "Owner")) void drive.send({ type: "enterFolder", folderId: folderNum }, From.owner);
      else void runtime.runPromise(showFolder(folderNum));
      return;
    }
    if (store.snapshot().readGeneration !== snap.readGeneration) return;
    const offlineAvailable = offlineSet.has(file.id);
    if (!d.online && !offlineAvailable) return;
    const openEvt = {
      type: "openViewer" as const,
      account: d.account,
      itemId: store.fileNumber(file.id),
      kind: viewerKindFor(kind, d.online, offlineAvailable),
      // spec/app/drive/access.md, "Story: Do only what the Google Drive grant allows"
      writable: d.online && d.grant.write,
      offlineAvailable,
      sizeBytes: file.size ?? 0,
      revision: store.revisionNumber(file.id, file.headRevisionId ?? "rev-1"),
    };
    if (viewer.can(openEvt, "Owner")) void viewer.send(openEvt, From.owner);
  };

  const startDownload = (file: DriveFile, ext?: string) => {
    const kind = fileKindOfMime(file.mimeType);
    if (!ext && exportOptionsFor(kind).length > 0) {
      setOverlay({ kind: "export", file });
      return;
    }
    const evt = {
      type: "startDownload" as const,
      itemId: store.fileNumber(file.id),
      kind,
      format: ext ? exportFormatOfExt(ext) : ("ExportNative" as const),
      sizeBytes: file.size ?? 0,
    };
    if (drive.can(evt, "Owner")) void drive.send(evt, From.owner);
  };

  const openShareFromSelection = (file: DriveFile) => {
    if (!d) return;
    const openEvt = buildSharePanelEvent(d, file, store.fileNumber(file.id), {
      trashCount: snap.files.filter((f) => f.trashed).length,
    });
    if (sharing.can(openEvt, "Owner")) void sharing.send(openEvt, From.owner);
    setOverlay({ kind: "share", file, focusAccess: false });
  };

  const triggerDeleteForever = (file: DriveFile) => {
    if (!d) return;
    stageDeleteForeverForFile(runtime, d, file, store.fileNumber(file.id), snap.files.length, (evt) => sharing.can(evt, "Owner"));
  };

  const handleCreateSelect = (kind: DriveCreateKind) => {
    setFabOpen(false);
    if (!d) return;
    if (kind === "upload" || kind === "scan") {
      const source = kind === "scan" ? "ScanToPdf" : "UploadLocalFile";
      void pickLocalFiles(kind === "scan" ? "application/pdf,image/*" : undefined).then((picked) => {
        const first = picked[0];
        if (!first || store.snapshot().writeGeneration !== snap.writeGeneration) return;
        if (first.bytes.byteLength > maxUploadBytes) {
          updateDriveStore(runtime, (now) => ({ ...now, lastNotice: "File exceeds the 512 MiB upload limit." }));
          return;
        }
        const folderId = store.fileIdByNumber(createTargetFolder(d));
        void runtime.runPromise(Effect.gen(function* () {
          const st = yield* DriveStore;
          const dm = yield* DriveMachine;
          const cur = yield* dm.get();
          if (cur.account !== d.account || cur.upload.id !== d.upload.id || cur.listing.ticket !== d.listing.ticket
            || st.snapshot().writeGeneration !== snap.writeGeneration || !canStartUpload(cur, source, first.bytes.byteLength, "Owner")) return;
          yield* st.setStagedUpload({
            name: first.name,
            mimeType: first.mimeType,
            bytes: first.bytes,
            ...(folderId ? { folderId } : {}),
            uploadedBytes: 0,
            cancelled: false,
          });
          yield* dm.send({ type: "startUpload", source, sizeBytes: first.bytes.byteLength }, From.owner);
        }).pipe(Effect.ignore));
      });
      return;
    }
    const map: Record<Exclude<DriveCreateKind, "upload" | "scan">, { action: "newFolder" | "newDoc" | "newSheet" | "newSlide"; init: string }> = {
      folder: { action: "newFolder", init: "Untitled folder" },
      gdoc: { action: "newDoc", init: "Untitled document" },
      gsheet: { action: "newSheet", init: "Untitled spreadsheet" },
      gslide: { action: "newSlide", init: "Untitled presentation" },
    };
    const chosen = map[kind];
    setOverlay({ kind: "prompt", action: chosen.action, initialValue: chosen.init });
  };

  const triggerEmptyTrash = () => {
    if (!d) return;
    const openEvt = {
      type: "openPanel" as const,
      account: d.account,
      grant: d.grant,
      online: d.online,
      itemId: 0,
      inTrash: true,
      isSharedDrive: false,
      canShareCap: false,
      canDeleteCap: true,
      canDeleteChildrenCap: true,
      trashCount: snap.files.filter((f) => f.trashed && !f.driveId).length,
    };
    if (openEvt.trashCount === 0) {
      updateDriveStore(runtime, (now) => ({ ...now, lastNotice: "No items in My Drive trash" }));
      return;
    }
    if (sharing.can(openEvt, "Owner")) {
      void runtime.runPromise(Effect.gen(function* () {
        const sm = yield* SharingMachine;
        if (store.snapshot().writeGeneration !== snap.writeGeneration) return;
        yield* sm.send(openEvt, From.owner);
        const fresh = yield* sm.get();
        if (canStageEmptyTrash(fresh, "Owner")) yield* sm.send({ type: "stageEmptyTrash" }, From.owner);
      }).pipe(Effect.ignore));
    }
  };

  return { openFileOrFolder, startDownload, openShareFromSelection, triggerDeleteForever, handleCreateSelect, triggerEmptyTrash };
}

/** Main Google Drive screen for Alpha Phone, driven by the 4 proved Drive Quint machines and `@repo/ui` M3 Expressive components. */
export function DriveApp({ runtime, alpha }: { readonly runtime: DriveRuntime; readonly alpha?: Alpha }) {
  const { readGeneration } = useDriveStore(runtime);
  return <DriveAccountSurface key={readGeneration} runtime={runtime} alpha={alpha} />;
}

function DriveAccountSurface({ runtime, alpha }: { readonly runtime: DriveRuntime; readonly alpha?: Alpha }) {
  const drive = useTimed(runtime, useDrive);
  const viewer = useViewer(runtime);
  const sharing = useSharing(runtime);
  const snap = useDriveStore(runtime);
  const standalone = use(StandaloneView) === "Drive";
  const dockBarVisible = useShell(runtime, assistantAtBar);

  const [fabOpen, setFabOpen] = useState(false);
  const [overlay, setOverlay] = useState<DriveLocalOverlay>({ kind: "none" });
  const localUiRef = useRef<{ fabOpen: boolean; overlay: DriveLocalOverlay }>({ fabOpen: false, overlay: { kind: "none" } });
  localUiRef.current = { fabOpen, overlay };

  const store = driveStoreOf(runtime);
  const actions = useDriveAppActions(runtime, drive.state, setOverlay, setFabOpen);
  const bindLocalBack = useCallback((node: HTMLDivElement | null) => {
    if (!node) {
      store.setLocalBackHandler(null);
      return;
    }
    store.setLocalBackHandler(() => {
      if (localUiRef.current.fabOpen) {
        setFabOpen(false);
        return true;
      }
      if (localUiRef.current.overlay.kind !== "none") {
        const wasShare = localUiRef.current.overlay.kind === "share";
        setOverlay({ kind: "none" });
        if (wasShare) {
          void runtime.runPromise(Effect.gen(function* () {
            const sm = yield* SharingMachine;
            const cur = yield* sm.get();
            if (cur.inFlightKind === "NoInFlight") yield* sm.send({ type: "restart" }, From.owner);
            else if (cur.confirmReview.showing && canDismissPending(cur, "Owner")) yield* sm.send({ type: "dismissPending" }, From.owner);
          }).pipe(Effect.ignore));
        }
        return true;
      }
      return false;
    });
  }, [runtime, store]);

  const d = drive.state;
  const v = viewer.state;
  const s = sharing.state;
  if (!d || !v || !s) return null;

  const stateReadiness = readiness(d);
  const clearDock = !standalone && dockBarVisible === true;
  const retry = snap.failed?.notice === snap.lastNotice ? snap.failed?.retry : undefined;
  const dismissNotice = () => updateDriveStore(runtime, (now) => ({ ...now, lastNotice: null }));
  const sensitive = v.secret || s.secret || overlay.kind === "details" || overlay.kind === "share";
  const publicPanel = !standalone && !sensitive && (overlay.kind === "sort" || overlay.kind === "accountSwitcher" || overlay.kind === "move"
    || (overlay.kind === "none" && (d.searching || d.drawerOpen || fabOpen)));
  const offlineSet = new Set(snap.offlineFileIds);
  const dismissedSet = new Set(snap.dismissedSuggestedIds);
  const selecting = d.selectedIds.length > 0;
  const selectedFileIds = d.selectedIds.flatMap((num) => {
    const id = store.fileIdByNumber(num);
    return id ? [id] : [];
  });

  const handleItemPress = (item: DriveItemSummary) => {
    if (selecting) {
      const itemNum = store.fileNumber(item.id);
      if (drive.can({ type: "toggleSelect", itemId: itemNum }, "Owner")) void drive.send({ type: "toggleSelect", itemId: itemNum }, From.owner);
      return;
    }
    if (item.kind === "sharedDrive") {
      const driveNum = store.fileNumber(item.id);
      if (drive.can({ type: "enterFolder", folderId: driveNum }, "Owner")) void drive.send({ type: "enterFolder", folderId: driveNum }, From.owner);
      return;
    }
    const file = store.fileById(item.id);
    if (file) actions.openFileOrFolder(file);
  };

  const handleItemLongPress = (item: DriveItemSummary) => {
    if (item.kind === "sharedDrive") return;
    const itemNum = store.fileNumber(item.id);
    if (drive.can({ type: "toggleSelect", itemId: itemNum }, "Owner")) void drive.send({ type: "toggleSelect", itemId: itemNum }, From.owner);
  };

  const inDrawerScreen = d.drawerView !== "NoDrawerView";
  const fromSuggested = d.tab === "HomeTab" && !inDrawerScreen && d.homeSection === "SuggestedSection";
  const showingSharedDrivesRoot = !inDrawerScreen && d.tab === "FilesTab" && d.filesRoot === "SharedDrivesRoot" && d.folderStack.length === 0;
  const visibleFiles = fromSuggested ? snap.files.filter((f) => !dismissedSet.has(f.id)) : snap.files;
  const listSummaries: DriveItemSummary[] = showingSharedDrivesRoot
    ? snap.sharedDrives.map(toSharedDriveSummary)
    : visibleFiles.map((f) => toItemSummary(f, offlineSet, d.online));
  const showFab = stateReadiness === "FullAccess" && createAllowedHere(d) && !selecting;

  return (
    <div
      ref={bindLocalBack}
      data-alpha-drive=""
      data-state={[snap.version, d.listing.ticket, d.tab, d.homeSection, d.filesRoot, d.drawerView, d.drawerOpen, d.searching,
        d.viewMode, selecting, fabOpen, overlay.kind, d.transferStatus, sensitive].join(":")}
      data-alpha-sensitive={sensitive ? "true" : undefined}
      data-screen-withheld-view={sensitive ? "" : undefined}
      className={cn(
        "relative flex min-h-0 flex-1 flex-col overflow-hidden bg-drive-bg text-drive-fg",
        publicPanel && "[&:not(:has([data-screen-withheld-view]))]:isolate",
        publicPanel && clearDock && !fabOpen && !d.drawerOpen && "[&_[data-alpha-covers-assistant]]:pb-[var(--alpha-dock-overlap,0px)]",
      )}
    >
      <DriveTopChrome
        runtime={runtime}
        d={d}
        listSummaries={listSummaries}
        selectedFileIds={selectedFileIds}
        leading={!standalone && alpha ? <AppBack alpha={alpha} standaloneHide className="size-11 shrink-0 rounded-full text-drive-fg hover:bg-drive-fg/8 active:bg-drive-fg/12" /> : undefined}
        onOverlayChange={setOverlay}
        onStartDownload={(file) => actions.startDownload(file)}
        onShareFile={actions.openShareFromSelection}
        onDeleteForever={actions.triggerDeleteForever}
      />
      <DriveMiddleChrome
        runtime={runtime}
        d={d}
        hasItems={listSummaries.length > 0}
        onOpenSort={() => setOverlay({ kind: "sort" })}
        onTriggerEmptyTrash={actions.triggerEmptyTrash}
      />

      <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain">
        <DriveBodyContent
          runtime={runtime}
          d={d}
          listSummaries={listSummaries}
          selectedFileIds={selectedFileIds}
          onOpenFile={actions.openFileOrFolder}
          onItemPress={handleItemPress}
          onItemLongPress={handleItemLongPress}
          onOverlayChange={setOverlay}
        />
      </div>

      {(d.uploadStatus === "Uploading" || d.uploadStatus === "UploadPaused") && snap.activeUploadName ? (
        <DriveUploadToast
          upload={{ name: snap.activeUploadName, percent: d.uploadProgress }}
          paused={d.uploadStatus === "UploadPaused"}
          clearDock={clearDock}
          onResume={drive.can({ type: "resumeUpload" }, "Owner") ? () => void drive.send({ type: "resumeUpload" }, From.owner) : undefined}
          onCancel={drive.can({ type: "cancelUpload" }, "Owner")
            ? () => {
                void runtime.runPromise(Effect.gen(function* () {
                  const st = yield* DriveStore;
                  const dm = yield* DriveMachine;
                  const cur = yield* dm.get();
                  if (cur.account !== d.account || cur.upload.id !== d.upload.id || !canCancelUpload(cur, "Owner")) return;
                  yield* st.setStagedUpload(undefined);
                  yield* st.update((now) => ({ ...now, activeUploadName: null }));
                  yield* dm.send({ type: "cancelUpload" }, From.owner);
                }).pipe(Effect.ignore));
              }
            : undefined}
        />
      ) : null}
      {d.trashUndo.holding === "Held" ? (
        <DriveUndoToast
          message={d.trashTargets.length > 1 ? `Moved ${d.trashTargets.length} items to trash` : "Moved to trash"}
          clearDock={clearDock}
          onUndo={drive.can({ type: "undoTrash", now: untimed }, "Owner") ? () => void drive.send({ type: "undoTrash", now: untimed }, From.owner) : undefined}
        />
      ) : snap.lastNotice !== null ? (
        <DriveUndoToast
          message={snap.lastNotice}
          undoLabel="Retry"
          clearDock={clearDock}
          onUndo={retry && drive.can(retry, "Owner") ? () => {
            dismissNotice();
            void drive.send(retry, From.owner);
          } : undefined}
          onDismiss={dismissNotice}
        />
      ) : null}
      {showFab ? <DriveCreateFab open={fabOpen} onOpenChange={setFabOpen} onSelect={actions.handleCreateSelect} clearDock={clearDock} /> : null}
      {!inDrawerScreen ? (
        <DriveBottomNav
          activeTab={uiTabOf(d.tab)}
          clearDock={clearDock}
          onSelectTab={(tab) => {
            const nextTab = specTabOf(tab);
            if (drive.can({ type: "selectTab", tab: nextTab }, "Owner")) void drive.send({ type: "selectTab", tab: nextTab }, From.owner);
          }}
        />
      ) : null}

      <DriveViewerHost runtime={runtime} onOpenOverlay={setOverlay} onShareFile={actions.openShareFromSelection} onDownloadFile={(file) => actions.startDownload(file)} />
      <DriveOverlays runtime={runtime} overlay={overlay} onOverlayChange={setOverlay} onOpenFile={actions.openFileOrFolder} onStartDownload={actions.startDownload} />
    </div>
  );
}
