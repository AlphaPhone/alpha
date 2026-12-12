// spec/app/drive/index.md, "Story: Browse my Google Drive"; spec/app/drive/index.md, "Story: Create, organize, upload, download and trash files safely"
import type { DriveFile } from "@elizaos/plugin-drive-client";
import { driveCacheKey } from "@elizaos/plugin-drive-client";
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
} from "@repo/ui";
import { Effect, Stream } from "effect";
import { CloudOff, FolderOpen, HardDrive, Lock, Star, Trash2, Users } from "lucide-react";
import { use, useCallback, useRef, useState } from "react";
import * as Session from "../../gen/app__account__session.effect.vibe";
import { Machine as DriveMachine } from "../../gen/app__drive.effect.vibe";
import { useMachine as useDrive } from "../../gen/app__drive.react.ts";
import {
  type Drive as DriveState,
  canCancelUpload,
  canCopyItemLink,
  canEnterFolder,
  canStartUpload,
  canToggleOfflinePin,
  canToggleSelect,
  createAllowedHere,
  readiness,
} from "../../gen/app__drive.ts";
import { maxUploadBytes } from "../../gen/app__drive__access.ts";
import { Machine as SharingMachine } from "../../gen/app__drive__sharing.effect.vibe";
import { useMachine as useSharing } from "../../gen/app__drive__sharing.react.ts";
import {
  canDenyAccessProposal,
  canDismissPending,
  canOpenPanel,
  canStageAcceptProposal,
  canStageDeleteForever,
  canStageEmptyTrash,
} from "../../gen/app__drive__sharing.ts";
import { useMachine as useViewer } from "../../gen/app__drive__viewer.react.ts";
import { useMachineSelector as useShell } from "../../gen/app__shell.react.ts";
import type { Shell as ShellState } from "../../gen/app__shell.ts";
import { Cloud, clearOfflinePins, cloudDriveClient, pickLocalFiles } from "../platform/index.vibe";
import { From, untimed } from "../runtime/index.vibe";
import { useTimed } from "../runtime/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { DriveOverlays } from "./DriveOverlays.tsx";
import { DriveViewerHost } from "./DriveViewerHost.tsx";
import {
  exportFormatOfExt,
  fileKindOfMime,
  specRoleOf,
  specTabOf,
  toActivityItems,
  toItemSummary,
  toSharedDriveSummary,
  uiSortKeyOf,
  uiTabOf,
} from "./mapping.ts";
import { type DriveLocalOverlay, type DriveRuntime, driveStoreOf, driveUiAccounts, openSettingsView, updateDriveStore, useDriveStore } from "./runtime.ts";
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

function DriveTopChrome({ runtime, d, listSummaries, selectedFileIds, onOverlayChange, onStartDownload, onShareFile, onDeleteForever }: {
  readonly runtime: DriveRuntime;
  readonly d: DriveState;
  readonly listSummaries: readonly DriveItemSummary[];
  readonly selectedFileIds: readonly string[];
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
                  const num = store.fileNumber(f.id);
                  const cur = yield* dm.get();
                  if (canToggleOfflinePin(cur, num, kind, "Owner")) {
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
  if (d.drawerView !== "NoDrawerView") {
    return (
      <DriveSubfolderTopBar
        title={drawerTitles[d.drawerView]}
        onBack={() => { if (drive.can({ type: "selectTab", tab: d.tab }, "Owner")) void drive.send({ type: "selectTab", tab: d.tab }, From.owner); }}
        onOpenSearch={drive.can({ type: "openSearch" }, "Owner") ? () => void drive.send({ type: "openSearch" }, From.owner) : undefined}
      />
    );
  }
  if (inSubfolder) {
    return (
      <DriveSubfolderTopBar
        title={snap.folderTrail.at(-1)?.name ?? "Folder"}
        onBack={() => {
          if (drive.can({ type: "navigateUp" }, "Owner")) {
            updateDriveStore(runtime, (now) => ({ ...now, folderTrail: now.folderTrail.slice(0, -1) }));
            void drive.send({ type: "navigateUp" }, From.owner);
          }
        }}
        onOpenSearch={drive.can({ type: "openSearch" }, "Owner") ? () => void drive.send({ type: "openSearch" }, From.owner) : undefined}
      />
    );
  }
  return (
    <DriveTopBar
      account={active}
      onOpenDrawer={() => { if (drive.can({ type: "openDrawer" }, "Owner")) void drive.send({ type: "openDrawer" }, From.owner); }}
      onOpenSearch={() => { if (drive.can({ type: "openSearch" }, "Owner")) void drive.send({ type: "openSearch" }, From.owner); }}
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
    return (
      <DriveEmptyView
        icon={<HardDrive className="size-7" />}
        title="Connect Google Drive"
        description="Sign in to your Google account in Settings to view, edit, upload, and share Drive files."
        actionLabel="Open Settings"
        onAction={() => openSettingsView(runtime)}
      />
    );
  }
  if (d.drawerView === "SettingsView") {
    return (
      <DriveSettingsView
        account={active}
        wifiOnly={snap.wifiOnly}
        cacheMb={Math.round((snap.offlineCacheBytes / (1024 * 1024)) * 10) / 10}
        onToggleWifiOnly={(next) => updateDriveStore(runtime, (now) => ({ ...now, wifiOnly: next }))}
        onClearCache={() => {
          void runtime.runPromise(Effect.gen(function* () {
            const ses = yield* Effect.flatMap(Session.Machine, (m) => m.get());
            const acc = store.accountByNumber(d.account);
            const key = driveCacheKey(ses.account > 0 ? String(ses.account) : "owner", acc);
            if (key !== null) yield* clearOfflinePins(key);
            yield* store.update((now) => ({ ...now, offlineFileIds: [], offlineCacheBytes: 0, lastNotice: "Cleared offline cache" }));
          }).pipe(Effect.ignore));
        }}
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
          const openEvt = {
            type: "openPanel" as const,
            account: d.account,
            grant: d.grant,
            online: d.online,
            itemId: itemNum,
            inTrash: false,
            isSharedDrive: file.driveId !== null,
            canShareCap: file.capabilities?.canShare ?? true,
            canDeleteCap: file.capabilities?.canDelete ?? true,
            canDeleteChildrenCap: false,
            trashCount: 0,
          };
          void runtime.runPromise(Effect.gen(function* () {
            const st = yield* DriveStore;
            const sm = yield* SharingMachine;
            yield* st.setStagedShare({ proposalId });
            const cur = yield* sm.get();
            if (!canOpenPanel(cur, openEvt.account, openEvt.grant, openEvt.online, openEvt.itemId, openEvt.inTrash, openEvt.isSharedDrive, openEvt.canShareCap, openEvt.canDeleteCap, openEvt.canDeleteChildrenCap, openEvt.trashCount, "Owner")) return;
            yield* sm.send(openEvt, From.owner);
            yield* Stream.runHead(Stream.filter(sm.changes, (s) => s.permissionsRead.status !== "Loading"));
            const fresh = yield* sm.get();
            if (decision === "deny" && canDenyAccessProposal(fresh, propNum, "Owner")) {
              yield* sm.send({ type: "denyAccessProposal", proposalId: propNum }, From.owner);
            } else if (decision === "approve" && canStageAcceptProposal(fresh, propNum, requestedRole, "Owner")) {
              yield* sm.send({ type: "stageAcceptProposal", proposalId: propNum, role: requestedRole }, From.owner);
            }
          }).pipe(Effect.ignore));
        }}
        onStartReply={(activityId) => setReplyingId(activityId)}
        onReplyDraftChange={(activityId, text) => setReplyDrafts((prev) => ({ ...prev, [activityId]: text }))}
        onSendReply={(activityId) => {
          const draft = (replyDrafts[activityId] ?? "").trim();
          const parts = activityId.split(":");
          if (!draft || parts.length < 3) return;
          const [, fileId, commentId] = parts;
          void runtime.runPromise(Effect.gen(function* () {
            const cloud = yield* Cloud;
            const st = yield* DriveStore;
            const acc = st.accountByNumber(d.account);
            const client = cloudDriveClient(cloud);
            const scope = acc?.connectionId ? { grantId: acc.connectionId, side: "owner" as const } : { side: "owner" as const };
            const res = yield* Effect.result(client.createReply(fileId, commentId, { content: draft }, scope));
            if (res._tag === "Success") {
              setReplyingId(null);
              setReplyDrafts((prev) => ({ ...prev, [activityId]: "" }));
              setRepliedIds((prev) => new Set([...prev, activityId]));
              yield* st.update((now) => ({ ...now, lastNotice: "Reply sent" }));
            } else {
              yield* st.update((now) => ({ ...now, lastNotice: "Could not send reply" }));
            }
          }).pipe(Effect.ignore));
        }}
      />
    );
  }
  if (listSummaries.length === 0) {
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
        <DriveFileGrid
          items={listSummaries}
          selecting={selecting}
          selectedIds={selectedFileIds}
          fromSuggested={fromSuggested}
          onItemPress={onItemPress}
          onItemLongPress={onItemLongPress}
          onOpenActions={(item, isSug) => {
            const found = store.fileById(item.id);
            if (found) onOverlayChange({ kind: "overflow", file: found, fromSuggested: isSug });
          }}
        />
      ) : (
        <DriveFileList
          items={listSummaries}
          selecting={selecting}
          selectedIds={selectedFileIds}
          showReasonLine={fromSuggested || d.tab === "SharedTab" || d.drawerView === "RecentView"}
          fromSuggested={fromSuggested}
          onItemPress={onItemPress}
          onItemLongPress={onItemLongPress}
          onOpenActions={(item, isSug) => {
            const found = store.fileById(item.id);
            if (found) onOverlayChange({ kind: "overflow", file: found, fromSuggested: isSug });
          }}
        />
      )}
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
              updateDriveStore(runtime, (now) => ({ ...now, folderTrail: [] }));
              void drive.send({ type: "selectFilesRoot", root: filesRoot }, From.owner);
            }
          }}
        />
      ) : null}
      {inSubfolder ? (
        <DriveBreadcrumbs
          crumbs={[
            { id: "root", label: d.filesRoot === "SharedDrivesRoot" ? "Shared drives" : "My Drive" },
            ...snap.folderTrail.map((seg) => ({ id: seg.fileId, label: seg.name })),
          ]}
          onNavigate={(depth) => {
            if (depth === 0 && drive.can({ type: "navigateBreadcrumbRoot" }, "Owner")) {
              updateDriveStore(runtime, (now) => ({ ...now, folderTrail: [] }));
              void drive.send({ type: "navigateBreadcrumbRoot" }, From.owner);
            } else if (depth < snap.folderTrail.length && drive.can({ type: "navigateUp" }, "Owner")) {
              updateDriveStore(runtime, (now) => ({ ...now, folderTrail: now.folderTrail.slice(0, depth) }));
              void drive.send({ type: "navigateUp" }, From.owner);
            }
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
      if (d.tab !== "FilesTab" && drive.can({ type: "selectTab", tab: "FilesTab" }, "Owner")) {
        void runtime.runPromise(Effect.gen(function* () {
          const dm = yield* DriveMachine;
          yield* dm.send({ type: "selectTab", tab: "FilesTab" }, From.owner);
          yield* store.update((now) => ({ ...now, folderTrail: [{ numId: folderNum, fileId: file.id, name: file.name }] }));
          const fresh = yield* dm.get();
          if (canEnterFolder(fresh, folderNum, "Owner")) yield* dm.send({ type: "enterFolder", folderId: folderNum }, From.owner);
        }).pipe(Effect.ignore));
        return;
      }
      if (drive.can({ type: "enterFolder", folderId: folderNum }, "Owner")) {
        updateDriveStore(runtime, (now) => ({ ...now, folderTrail: [...now.folderTrail, { numId: folderNum, fileId: file.id, name: file.name }] }));
        void drive.send({ type: "enterFolder", folderId: folderNum }, From.owner);
      }
      return;
    }
    const openEvt = {
      type: "openViewer" as const,
      account: d.account,
      itemId: store.fileNumber(file.id),
      kind,
      writable: d.grant.write,
      offlineAvailable: offlineSet.has(file.id),
      sizeBytes: file.size ?? 0,
      revision: store.revisionNumber(file.id, file.headRevisionId ?? "rev-1"),
    };
    if (viewer.can(openEvt, "Owner")) void viewer.send(openEvt, From.owner);
  };

  const startDownload = (file: DriveFile, ext?: string) => {
    const evt = {
      type: "startDownload" as const,
      itemId: store.fileNumber(file.id),
      kind: fileKindOfMime(file.mimeType),
      format: ext ? exportFormatOfExt(ext) : ("ExportNative" as const),
      sizeBytes: file.size ?? 0,
    };
    if (drive.can(evt, "Owner")) void drive.send(evt, From.owner);
  };

  const openShareFromSelection = (file: DriveFile) => {
    if (!d) return;
    const itemNum = store.fileNumber(file.id);
    const openEvt = {
      type: "openPanel" as const,
      account: d.account,
      grant: d.grant,
      online: d.online,
      itemId: itemNum,
      inTrash: file.trashed,
      isSharedDrive: file.driveId !== null,
      canShareCap: file.capabilities?.canShare ?? true,
      canDeleteCap: file.capabilities?.canDelete ?? true,
      canDeleteChildrenCap: file.capabilities?.canDeleteChildren ?? false,
      trashCount: snap.files.filter((f) => f.trashed).length,
    };
    if (sharing.can(openEvt, "Owner")) void sharing.send(openEvt, From.owner);
    setOverlay({ kind: "share", file, focusAccess: false });
  };

  const triggerDeleteForever = (file: DriveFile) => {
    if (!d) return;
    const itemNum = store.fileNumber(file.id);
    const openEvt = {
      type: "openPanel" as const,
      account: d.account,
      grant: d.grant,
      online: d.online,
      itemId: itemNum,
      inTrash: true,
      isSharedDrive: file.driveId !== null,
      canShareCap: false,
      canDeleteCap: file.capabilities?.canDelete ?? true,
      canDeleteChildrenCap: false,
      trashCount: Math.max(1, snap.files.length),
    };
    if (sharing.can(openEvt, "Owner")) {
      void runtime.runPromise(Effect.gen(function* () {
        const sm = yield* SharingMachine;
        yield* sm.send(openEvt, From.owner);
        yield* Stream.runHead(Stream.filter(sm.changes, (st) => st.permissionsRead.status !== "Loading"));
        const fresh = yield* sm.get();
        if (canStageDeleteForever(fresh, itemNum, "Owner")) yield* sm.send({ type: "stageDeleteForever", itemId: itemNum }, From.owner);
      }).pipe(Effect.ignore));
    }
  };

  const handleCreateSelect = (kind: DriveCreateKind) => {
    setFabOpen(false);
    if (!d) return;
    if (kind === "upload" || kind === "scan") {
      const source = kind === "scan" ? "ScanToPdf" : "UploadLocalFile";
      void pickLocalFiles(kind === "scan" ? "application/pdf,image/*" : undefined).then((picked) => {
        const first = picked[0];
        if (!first) return;
        if (first.bytes.byteLength > maxUploadBytes) {
          updateDriveStore(runtime, (now) => ({ ...now, lastNotice: "File exceeds the 512 MiB upload limit." }));
          return;
        }
        const folderId = d.tab === "FilesTab" && d.drawerView === "NoDrawerView" ? snap.folderTrail.at(-1)?.fileId : undefined;
        void runtime.runPromise(Effect.gen(function* () {
          const st = yield* DriveStore;
          const dm = yield* DriveMachine;
          yield* st.setStagedUpload({
            name: first.name,
            mimeType: first.mimeType,
            bytes: first.bytes,
            ...(folderId ? { folderId } : {}),
            uploadedBytes: 0,
            cancelled: false,
          });
          const cur = yield* dm.get();
          if (canStartUpload(cur, source, first.bytes.byteLength, "Owner")) {
            yield* dm.send({ type: "startUpload", source, sizeBytes: first.bytes.byteLength }, From.owner);
          }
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
      trashCount: Math.max(1, snap.files.length),
    };
    if (sharing.can(openEvt, "Owner")) {
      void runtime.runPromise(Effect.gen(function* () {
        const sm = yield* SharingMachine;
        yield* sm.send(openEvt, From.owner);
        const fresh = yield* sm.get();
        if (canStageEmptyTrash(fresh, "Owner")) yield* sm.send({ type: "stageEmptyTrash" }, From.owner);
      }).pipe(Effect.ignore));
    }
  };

  return { openFileOrFolder, startDownload, openShareFromSelection, triggerDeleteForever, handleCreateSelect, triggerEmptyTrash };
}

/** Main Google Drive screen for Alpha Phone, driven by the 4 proved Drive Quint machines and `@repo/ui` M3 Expressive components. */
export function DriveApp({ runtime }: { readonly runtime: DriveRuntime }) {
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
  const sensitive = v.secret || s.secret;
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
      if (drive.can({ type: "enterFolder", folderId: driveNum }, "Owner")) {
        updateDriveStore(runtime, (now) => ({ ...now, folderTrail: [{ numId: driveNum, fileId: item.id, name: item.name }] }));
        void drive.send({ type: "enterFolder", folderId: driveNum }, From.owner);
      }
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
      data-alpha-sensitive={sensitive ? "true" : undefined}
      data-screen-withheld-view={sensitive ? "" : undefined}
      className="relative flex min-h-0 flex-1 flex-col overflow-hidden bg-drive-bg text-drive-fg"
    >
      <DriveTopChrome
        runtime={runtime}
        d={d}
        listSummaries={listSummaries}
        selectedFileIds={selectedFileIds}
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

      {d.uploadStatus === "Uploading" && snap.activeUploadName ? (
        <DriveUploadToast
          upload={{ name: snap.activeUploadName, percent: d.uploadProgress }}
          clearDock={clearDock}
          onCancel={drive.can({ type: "cancelUpload" }, "Owner")
            ? () => {
                void runtime.runPromise(Effect.gen(function* () {
                  const st = yield* DriveStore;
                  const dm = yield* DriveMachine;
                  const staged = st.stagedUpload();
                  if (staged) yield* st.setStagedUpload({ ...staged, cancelled: true });
                  const cur = yield* dm.get();
                  if (canCancelUpload(cur, "Owner")) yield* dm.send({ type: "cancelUpload" }, From.owner);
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
          undoLabel="Dismiss"
          clearDock={clearDock}
          onUndo={() => updateDriveStore(runtime, (now) => ({ ...now, lastNotice: null }))}
        />
      ) : null}
      {showFab ? <DriveCreateFab open={fabOpen} onOpenChange={setFabOpen} onSelect={actions.handleCreateSelect} clearDock={clearDock} /> : null}
      {!inDrawerScreen ? (
        <DriveBottomNav
          activeTab={uiTabOf(d.tab)}
          clearDock={clearDock}
          onSelectTab={(tab) => {
            const nextTab = specTabOf(tab);
            if (drive.can({ type: "selectTab", tab: nextTab }, "Owner")) {
              updateDriveStore(runtime, (now) => ({ ...now, folderTrail: [] }));
              void drive.send({ type: "selectTab", tab: nextTab }, From.owner);
            }
          }}
        />
      ) : null}

      <DriveViewerHost runtime={runtime} onOpenOverlay={setOverlay} onDownloadFile={(file) => actions.startDownload(file)} />
      <DriveOverlays runtime={runtime} overlay={overlay} onOverlayChange={setOverlay} onOpenFile={actions.openFileOrFolder} onStartDownload={actions.startDownload} />
    </div>
  );
}
