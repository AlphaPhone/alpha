// spec/app/drive/index.md, "Story: Browse my Google Drive"; spec/app/drive/sharing.md, "Story: Share files, resolve access proposals and manage permissions safely"; spec/app/drive/sharing.md, "Story: Two-step confirmation for public links, external sharing, access-proposal approval and permanent deletion"; spec/app/drive/agent.md, "Story: Execute approved Drive actions with phone-verified cards, live revocation, untrusted-data framing and strict bounds"
import { DRIVE_MIME_TYPES, type DriveFile } from "@elizaos/plugin-drive-client";
import {
  DriveAccountSwitcherSheet,
  DriveConfirmDialog,
  type DriveConfirmVariant,
  DriveDetailsScreen,
  DriveExportSheet,
  type DriveFilesSubTab,
  type DriveItemSummary,
  DriveMovePicker,
  DriveNavigationDrawer,
  DriveOverflowSheet,
  type DriveSearchFilterSheetKind,
  DriveSearchScreen,
  type DriveShareMenuState,
  DriveShareScreen,
  DriveSortSheet,
  DriveTextPromptDialog,
} from "@repo/ui";
import { Effect, Stream } from "effect";
import { useCallback, useRef, useState } from "react";
import { Machine as DriveMachine } from "../../gen/app__drive.effect.vibe";
import { useMachine as useDrive } from "../../gen/app__drive.react.ts";
import { canBatchMutation, canBeginMutation, canUpdateSearch } from "../../gen/app__drive.ts";
import { useMachine as useAgentDrive } from "../../gen/app__drive__agent.react.ts";
import { Machine as SharingMachine } from "../../gen/app__drive__sharing.effect.vibe";
import { useMachine as useSharing } from "../../gen/app__drive__sharing.react.ts";
import {
  canAddInternalCollaborator,
  canDenyAccessProposal,
  canDismissPending,
  canRevokeCollaborator,
  canStageAcceptProposal,
  canStageDeleteForever,
  canStageExternalRoleUpgrade,
  canStageExternalShare,
  canUpdateInternalCollaboratorRole,
} from "../../gen/app__drive__sharing.ts";
import { Cloud, cloudDriveClient } from "../platform/index.vibe";
import { From, untimed } from "../runtime/index.vibe";
import { useTimed } from "../runtime/ui.tsx";
import {
  exportOptionsFor,
  extractSharingSnapshot,
  fileKindOfMime,
  specDrawerViewOf,
  specModifiedFilterOf,
  specRoleOf,
  specSortKeyOf,
  specTypeFilterOf,
  toFileDetails,
  toItemSummary,
  toSharedDriveSummary,
  toUiProposals,
  uiDrawerSectionOf,
  uiRoleFromSpec,
  uiSortKeyOf,
  uiTypeFilterOf,
} from "./mapping.ts";
import { type DriveLocalOverlay, type DriveRuntime, driveStoreOf, driveUiAccounts, openSettingsView, updateDriveStore, useDriveStore } from "./runtime.ts";
import { syncDriveAccounts } from "./shell.vibe";
import { DriveStore } from "./store.vibe";

export interface DriveOverlaysProps {
  readonly runtime: DriveRuntime;
  readonly overlay: DriveLocalOverlay;
  readonly onOverlayChange: (next: DriveLocalOverlay) => void;
  readonly onOpenFile: (file: DriveFile) => void;
  readonly onStartDownload: (file: DriveFile, ext?: string) => void;
}

function DriveShareOverlay({ runtime, file, focusAccess, onClose }: {
  readonly runtime: DriveRuntime;
  readonly file: DriveFile;
  readonly focusAccess: boolean;
  readonly onClose: () => void;
}) {
  const drive = useDrive(runtime);
  const sharing = useSharing(runtime);
  const snap = useDriveStore(runtime);
  const store = driveStoreOf(runtime);
  const [emailDraft, setEmailDraft] = useState("");
  const [inviteRole, setInviteRole] = useState<"viewer" | "commenter" | "editor">("editor");
  const [notifyPeople, setNotifyPeople] = useState(true);
  const [messageDraft, setMessageDraft] = useState("");
  const [activeMenu, setActiveMenu] = useState<DriveShareMenuState>(null);

  const s = sharing.state;
  const d = drive.state;
  if (!s || !d) return null;
  const { active } = driveUiAccounts(snap, runtime);
  const matchedPerms = snap.permissionsFileId === file.id ? snap.permissions : [];
  const extracted = extractSharingSnapshot(matchedPerms);
  const proposals = snap.permissionsFileId === file.id ? toUiProposals(snap.accessProposals) : [];
  const activeDomain = active.email.includes("@") ? active.email.split("@")[1]?.toLowerCase() ?? "" : "";
  const isExternalEmail = (email: string) => {
    const domain = email.includes("@") ? email.split("@")[1]?.toLowerCase() ?? "" : "";
    return domain !== "" && activeDomain !== "" && domain !== activeDomain;
  };
  const itemNum = store.fileNumber(file.id);

  const handleClose = () => {
    void runtime.runPromise(Effect.gen(function* () {
      const sm = yield* SharingMachine;
      const cur = yield* sm.get();
      if (cur.inFlightKind === "NoInFlight") {
        yield* sm.send({ type: "restart" }, From.owner);
      } else if (cur.confirmReview.showing && canDismissPending(cur, "Owner")) {
        yield* sm.send({ type: "dismissPending" }, From.owner);
      }
    }).pipe(Effect.ignore));
    onClose();
  };

  const submitInvite = () => {
    const email = emailDraft.trim();
    if (!email) return;
    const personNum = store.personNumber(email);
    const role = specRoleOf(inviteRole);
    const message = messageDraft.trim() || undefined;
    const external = isExternalEmail(email);
    const notify = notifyPeople;
    setEmailDraft("");
    setMessageDraft("");
    void runtime.runPromise(Effect.gen(function* () {
      const st = yield* DriveStore;
      const sm = yield* SharingMachine;
      yield* st.setStagedShare({ email, message });
      const cur = yield* sm.get();
      if (external) {
        if (canStageExternalShare(cur, personNum, role, notify, "Owner")) {
          yield* sm.send({ type: "stageExternalShare", person: personNum, role, notify }, From.owner);
        }
      } else if (canAddInternalCollaborator(cur, personNum, role, notify, "Owner")) {
        yield* sm.send({ type: "addInternalCollaborator", person: personNum, role, notify }, From.owner);
      }
    }).pipe(Effect.ignore));
  };

  return (
    <div
      className="contents"
      data-alpha-sensitive={s.secret ? "true" : undefined}
      data-screen-withheld-view={s.secret ? "" : undefined}
    >
      <DriveShareScreen
        fileName={file.name}
        focusAccess={focusAccess}
        emailDraft={emailDraft}
        inviteRole={inviteRole}
        notifyPeople={notifyPeople}
        messageDraft={messageDraft}
        pendingProposals={proposals}
        collaborators={extracted.collaborators}
        generalAccess={s.generalAccess === "AnyoneWithLink" ? "anyone" : "restricted"}
        linkRole={uiRoleFromSpec(s.linkRole)}
        activeMenu={activeMenu}
        onClose={handleClose}
        onCopyLink={() => {
          if (drive.can({ type: "copyItemLink", itemId: itemNum }, "Owner")) {
            void drive.send({ type: "copyItemLink", itemId: itemNum }, From.owner);
          }
        }}
        onSubmitInvite={submitInvite}
        onEmailDraftChange={setEmailDraft}
        onToggleNotify={setNotifyPeople}
        onMessageDraftChange={setMessageDraft}
        onMenuChange={setActiveMenu}
        onSelectInviteRole={setInviteRole}
        onChangeCollaboratorRole={(collaboratorId, nextRole) => {
          const collab = extracted.collaborators.find((c) => c.id === collaboratorId);
          const personNum = store.personNumber(collaboratorId);
          void runtime.runPromise(Effect.gen(function* () {
            const st = yield* DriveStore;
            const sm = yield* SharingMachine;
            yield* st.setStagedShare({ permissionId: collaboratorId, email: collab?.email });
            const cur = yield* sm.get();
            if (nextRole === "remove") {
              if (canRevokeCollaborator(cur, personNum, "Owner")) {
                yield* sm.send({ type: "revokeCollaborator", person: personNum }, From.owner);
              }
              return;
            }
            const role = specRoleOf(nextRole);
            const external = collab !== undefined && isExternalEmail(collab.email);
            if (external && role !== "RoleReader") {
              if (canStageExternalRoleUpgrade(cur, personNum, role, "Owner")) {
                yield* sm.send({ type: "stageExternalRoleUpgrade", person: personNum, role }, From.owner);
              }
            } else if (canUpdateInternalCollaboratorRole(cur, personNum, role, "Owner")) {
              yield* sm.send({ type: "updateInternalCollaboratorRole", person: personNum, role }, From.owner);
            }
          }).pipe(Effect.ignore));
        }}
        onChangeGeneralAccess={(next) => {
          if (next === "restricted") {
            if (sharing.can({ type: "restrictGeneralAccess" }, "Owner")) {
              void sharing.send({ type: "restrictGeneralAccess" }, From.owner);
            }
          } else if (sharing.can({ type: "stagePublicLink", role: s.linkRole }, "Owner")) {
            void sharing.send({ type: "stagePublicLink", role: s.linkRole }, From.owner);
          }
        }}
        onChangeLinkRole={(nextRole) => {
          const role = specRoleOf(nextRole);
          if (sharing.can({ type: "stagePublicLink", role }, "Owner")) {
            void sharing.send({ type: "stagePublicLink", role }, From.owner);
          }
        }}
        onResolveProposal={(proposalId, decision) => {
          const prop = proposals.find((p) => p.id === proposalId);
          const propNum = store.proposalNumber(proposalId);
          const role = specRoleOf(prop?.requestedRole ?? "viewer");
          void runtime.runPromise(Effect.gen(function* () {
            const st = yield* DriveStore;
            const sm = yield* SharingMachine;
            yield* st.setStagedShare({ proposalId });
            const cur = yield* sm.get();
            if (decision === "deny") {
              if (canDenyAccessProposal(cur, propNum, "Owner")) {
                yield* sm.send({ type: "denyAccessProposal", proposalId: propNum }, From.owner);
              }
            } else if (canStageAcceptProposal(cur, propNum, role, "Owner")) {
              yield* sm.send({ type: "stageAcceptProposal", proposalId: propNum, role }, From.owner);
            }
          }).pipe(Effect.ignore));
        }}
      />
    </div>
  );
}

function DriveSearchOverlay({ runtime, onOpenFile, onOpenOverlay }: {
  readonly runtime: DriveRuntime;
  readonly onOpenFile: (file: DriveFile) => void;
  readonly onOpenOverlay: (next: DriveLocalOverlay) => void;
}) {
  const drive = useTimed(runtime, useDrive);
  const snap = useDriveStore(runtime);
  const store = driveStoreOf(runtime);
  const [filterSheet, setFilterSheet] = useState<DriveSearchFilterSheetKind>(null);
  const d = drive.state;
  if (!d || !d.searching) return null;

  const offlineSet = new Set(snap.offlineFileIds);
  const newestModified = snap.files[0]?.modifiedTime ?? "";
  const currentYear = /^\d{4}/u.test(newestModified) ? Number(newestModified.slice(0, 4)) : 2026;
  const uiModified = d.filters.modified === "Today" ? "today"
    : d.filters.modified === "Last7Days" ? "7d"
    : d.filters.modified === "Last30Days" ? (snap.customStart || snap.customEnd ? "custom" : "30d")
    : d.filters.modified === "ThisYear" ? "year"
    : d.filters.modified === "LastYear" ? "lastYear"
    : null;
  const peopleMap = new Map<string, { id: string; name: string; email: string }>();
  for (const person of snap.knownPeople) peopleMap.set(person.email, person);
  for (const f of snap.files) {
    for (const owner of f.owners) {
      if (owner.emailAddress && !peopleMap.has(owner.emailAddress)) {
        peopleMap.set(owner.emailAddress, { id: owner.emailAddress, name: owner.displayName || owner.emailAddress, email: owner.emailAddress });
      }
    }
  }
  const sendSearch = (nextQuery: string, nextFilters: typeof d.filters) => {
    if (drive.can({ type: "updateSearch", query: nextQuery, filters: nextFilters, now: untimed }, "Owner")) {
      void drive.send({ type: "updateSearch", query: nextQuery, filters: nextFilters, now: untimed }, From.owner);
    }
  };
  const summaries = snap.files.map((f) => toItemSummary(f, offlineSet, d.online));

  return (
    <DriveSearchScreen
      query={d.query}
      filters={{
        type: uiTypeFilterOf(d.filters.typeFilter),
        people: snap.personFilterEmail,
        modified: uiModified,
        customStart: snap.customStart,
        customEnd: snap.customEnd,
      }}
      openFilterSheet={filterSheet}
      currentYear={currentYear}
      peopleOptions={[...peopleMap.values()]}
      recentSearches={snap.recentSearches}
      recentFiles={summaries.slice(0, 5)}
      results={summaries}
      onClose={() => { if (drive.can({ type: "closeSearch" }, "Owner")) void drive.send({ type: "closeSearch" }, From.owner); }}
      onQueryChange={(q) => sendSearch(q, d.filters)}
      onCommitQuery={() => {
        const trimmed = d.query.trim();
        if (trimmed && !snap.recentSearches.includes(trimmed)) {
          updateDriveStore(runtime, (now) => ({ ...now, recentSearches: [trimmed, ...now.recentSearches].slice(0, 6) }));
        }
        if (drive.can({ type: "flushSearch", now: untimed }, "Owner")) {
          void drive.send({ type: "flushSearch", now: untimed }, From.owner);
        }
      }}
      onPickRecentSearch={(q) => sendSearch(q, d.filters)}
      onOpenFilterSheet={setFilterSheet}
      onSelectType={(kind) => {
        sendSearch(d.query, { ...d.filters, typeFilter: specTypeFilterOf(kind) });
        setFilterSheet(null);
      }}
      onSelectPerson={(email) => {
        const nextFilters = { ...d.filters, person: email ? store.personNumber(email) : 0 };
        void runtime.runPromise(Effect.gen(function* () {
          const st = yield* DriveStore;
          const dm = yield* DriveMachine;
          yield* st.update((now) => ({ ...now, personFilterEmail: email }));
          const cur = yield* dm.get();
          if (canUpdateSearch(cur, cur.query, nextFilters, untimed, "Owner")) {
            yield* dm.send({ type: "updateSearch", query: cur.query, filters: nextFilters, now: untimed }, From.owner);
          }
        }).pipe(Effect.ignore));
        setFilterSheet(null);
      }}
      onSelectModified={(preset) => {
        const nextFilters = { ...d.filters, modified: specModifiedFilterOf(preset) };
        if (preset !== "custom") {
          void runtime.runPromise(Effect.gen(function* () {
            const st = yield* DriveStore;
            const dm = yield* DriveMachine;
            yield* st.update((now) => ({ ...now, customStart: "", customEnd: "" }));
            const cur = yield* dm.get();
            if (canUpdateSearch(cur, cur.query, nextFilters, untimed, "Owner")) {
              yield* dm.send({ type: "updateSearch", query: cur.query, filters: nextFilters, now: untimed }, From.owner);
            }
          }).pipe(Effect.ignore));
          setFilterSheet(null);
          return;
        }
        sendSearch(d.query, nextFilters);
      }}
      onChangeCustomRange={(start, end) => updateDriveStore(runtime, (now) => ({ ...now, customStart: start, customEnd: end }))}
      onApplyCustomRange={() => {
        sendSearch(d.query, { ...d.filters, modified: "Last30Days" });
        setFilterSheet(null);
      }}
      onOpenItem={(item) => {
        const file = store.fileById(item.id);
        if (file) onOpenFile(file);
      }}
      onOpenActions={(item) => {
        const file = store.fileById(item.id);
        if (file) onOpenOverlay({ kind: "overflow", file, fromSuggested: false });
      }}
    />
  );
}

function DriveConfirmOverlays({ runtime }: { readonly runtime: DriveRuntime }) {
  const drive = useDrive(runtime);
  const sharing = useSharing(runtime);
  const agent = useAgentDrive(runtime);
  const snap = useDriveStore(runtime);

  const d = drive.state;
  const s = sharing.state;
  const a = agent.state;
  const sensitive = Boolean(s?.secret || a?.stage === "AgentAwaitingApproval");

  const sharingDialog = (() => {
    if (!s || !s.confirmReview.showing || s.pending === "NoDanger") return null;
    const config: Record<Exclude<typeof s.pending, "NoDanger">, { variant: DriveConfirmVariant; title: string; description: string; confirmLabel: string }> = {
      ConfirmPublicLink: { variant: "publicShare", title: "Share publicly with link?", description: "Anyone on the internet with this link will be able to access this file.", confirmLabel: "Make public" },
      ConfirmExternalShare: { variant: "publicShare", title: "Share outside your organization?", description: "You are granting access to an external email address.", confirmLabel: "Share externally" },
      ConfirmExternalUpgrade: { variant: "publicShare", title: "Upgrade external collaborator?", description: "This external collaborator will receive expanded permissions on this file.", confirmLabel: "Upgrade role" },
      ConfirmAcceptProposal: { variant: "publicShare", title: "Approve access request?", description: "Grant the requested Drive access to this requester.", confirmLabel: "Approve" },
      ConfirmDeleteForever: { variant: "deleteForever", title: "Delete forever?", description: "This item will be permanently deleted and cannot be recovered.", confirmLabel: "Delete forever" },
      ConfirmEmptyTrash: { variant: "emptyTrash", title: "Empty trash?", description: "All items in trash will be permanently deleted forever.", confirmLabel: "Empty trash" },
    };
    const spec = config[s.pending];
    return (
      <DriveConfirmDialog
        open
        variant={spec.variant}
        title={spec.title}
        description={spec.description}
        confirmLabel={spec.confirmLabel}
        onCancel={() => { if (sharing.can({ type: "dismissPending" }, "Owner")) void sharing.send({ type: "dismissPending" }, From.owner); }}
        onConfirm={() => { if (sharing.can({ type: "confirmPending" }, "Owner")) void sharing.send({ type: "confirmPending" }, From.owner); }}
      />
    );
  })();

  const transferDialog = (() => {
    if (!d) return null;
    if (d.transferStatus === "AbusePrompt") {
      return (
        <DriveConfirmDialog
          open
          variant="abuseDownload"
          title="Download flagged file?"
          description="Google Drive identified this file as potentially unsafe or abusive. Only download if you trust the source."
          confirmLabel="Download anyway"
          onCancel={() => { if (drive.can({ type: "dismissAbuseDownload" }, "Owner")) void drive.send({ type: "dismissAbuseDownload" }, From.owner); }}
          onConfirm={() => { if (drive.can({ type: "confirmAbuseDownload" }, "Owner")) void drive.send({ type: "confirmAbuseDownload" }, From.owner); }}
        />
      );
    }
    if (d.transferStatus === "ExportLimitHit") {
      return (
        <DriveConfirmDialog
          open
          variant="exportSizeFallback"
          title="Export exceeds 10 MiB limit"
          description="Google's standard export is capped at 10 MiB. Continue using Drive's long-running download operation?"
          confirmLabel="Use long download"
          onCancel={() => {
            updateDriveStore(runtime, (now) => ({ ...now, lastNotice: "Export cancelled" }));
            if (drive.can({ type: "selectTab", tab: d.tab }, "Owner")) void drive.send({ type: "selectTab", tab: d.tab }, From.owner);
          }}
          onConfirm={() => { if (drive.can({ type: "startExportFallback" }, "Owner")) void drive.send({ type: "startExportFallback" }, From.owner); }}
        />
      );
    }
    return null;
  })();

  const agentDialog = (() => {
    if (!a || a.stage !== "AgentAwaitingApproval") return null;
    const summary = snap.agentPending?.summary ?? `Allow Alpha to run ${a.act}`;
    return (
      <DriveConfirmDialog
        open
        variant={a.dangerCard ? "deleteForever" : "publicShare"}
        title={a.dangerCard ? "High-risk Drive action" : "Approve Drive action?"}
        description={summary}
        confirmLabel="Approve"
        cancelLabel="Decline"
        onCancel={() => { if (agent.can({ type: "declineAction" }, "Owner")) void agent.send({ type: "declineAction" }, From.owner); }}
        onConfirm={() => { if (agent.can({ type: "approveAction" }, "Owner")) void agent.send({ type: "approveAction" }, From.owner); }}
      />
    );
  })();

  return (
    <div
      className="contents"
      data-alpha-sensitive={sensitive ? "true" : undefined}
      data-screen-withheld-view={sensitive ? "" : undefined}
    >
      {sharingDialog}
      {transferDialog}
      {agentDialog}
    </div>
  );
}

function DriveOverflowActionSheet({ runtime, overlay, onOverlayChange, onStartDownload, onOpenShare, onDeleteForever }: {
  readonly runtime: DriveRuntime;
  readonly overlay: DriveLocalOverlay;
  readonly onOverlayChange: (next: DriveLocalOverlay) => void;
  readonly onStartDownload: (file: DriveFile, ext?: string) => void;
  readonly onOpenShare: (file: DriveFile, focusAccess: boolean) => void;
  readonly onDeleteForever: (file: DriveFile) => void;
}) {
  const drive = useTimed(runtime, useDrive);
  const snap = useDriveStore(runtime);
  const store = driveStoreOf(runtime);
  const d = drive.state;
  if (!d) return null;

  const offlineSet = new Set(snap.offlineFileIds);
  const overflowFile = overlay.kind === "overflow" ? overlay.file : null;
  const fromSuggested = overlay.kind === "overflow" && overlay.fromSuggested;
  const overflowSummary = overflowFile ? toItemSummary(overflowFile, offlineSet, d.online) : null;
  const overflowNum = overflowFile ? store.fileNumber(overflowFile.id) : 0;
  const overflowKind = overflowFile ? fileKindOfMime(overflowFile.mimeType) : "BinaryFile";

  return (
    <DriveOverflowSheet
      item={overflowSummary}
      fromSuggested={fromSuggested}
      onClose={() => onOverlayChange({ kind: "none" })}
      onShare={overflowFile && !overflowFile.trashed ? () => onOpenShare(overflowFile, false) : undefined}
      onManageAccess={overflowFile && !overflowFile.trashed ? () => onOpenShare(overflowFile, true) : undefined}
      onToggleStar={overflowFile && drive.can({ type: "beginMutation", kind: "ToggleStar", target: overflowNum, targetKind: overflowKind, dest: 0 }, "Owner")
        ? () => {
            const nextStar = !overflowFile.starred;
            void runtime.runPromise(Effect.gen(function* () {
              const st = yield* DriveStore;
              const dm = yield* DriveMachine;
              yield* st.setStagedMutation({ starred: nextStar });
              const cur = yield* dm.get();
              if (canBeginMutation(cur, "ToggleStar", overflowNum, overflowKind, 0, "Owner")) {
                yield* dm.send({ type: "beginMutation", kind: "ToggleStar", target: overflowNum, targetKind: overflowKind, dest: 0 }, From.owner);
              }
            }).pipe(Effect.ignore));
            onOverlayChange({ kind: "none" });
          }
        : undefined}
      onToggleOffline={overflowFile && drive.can({ type: "toggleOfflinePin", itemId: overflowNum, targetKind: overflowKind }, "Owner")
        ? () => {
            void drive.send({ type: "toggleOfflinePin", itemId: overflowNum, targetKind: overflowKind }, From.owner);
            onOverlayChange({ kind: "none" });
          }
        : undefined}
      onCopyLink={overflowFile && drive.can({ type: "copyItemLink", itemId: overflowNum }, "Owner")
        ? () => {
            void drive.send({ type: "copyItemLink", itemId: overflowNum }, From.owner);
            onOverlayChange({ kind: "none" });
          }
        : undefined}
      onMakeCopy={overflowFile && drive.can({ type: "beginMutation", kind: "CopyItem", target: overflowNum, targetKind: overflowKind, dest: 0 }, "Owner")
        ? () => {
            void drive.send({ type: "beginMutation", kind: "CopyItem", target: overflowNum, targetKind: overflowKind, dest: 0 }, From.owner);
            onOverlayChange({ kind: "none" });
          }
        : undefined}
      onSendCopy={overflowFile && drive.can({ type: "sendCopyOrPrint", itemId: overflowNum, targetKind: overflowKind, printMode: false }, "Owner")
        ? () => {
            void drive.send({ type: "sendCopyOrPrint", itemId: overflowNum, targetKind: overflowKind, printMode: false }, From.owner);
            onOverlayChange({ kind: "none" });
          }
        : undefined}
      onDownloadOrExport={overflowFile && overflowKind !== "DriveFolder"
        ? () => {
            const opts = exportOptionsFor(overflowKind);
            if (opts.length > 0) onOverlayChange({ kind: "export", file: overflowFile });
            else {
              onStartDownload(overflowFile);
              onOverlayChange({ kind: "none" });
            }
          }
        : undefined}
      onRename={overflowFile && drive.can({ type: "beginMutation", kind: "RenameItem", target: overflowNum, targetKind: overflowKind, dest: 0 }, "Owner")
        ? () => onOverlayChange({ kind: "prompt", action: "rename", file: overflowFile, initialValue: overflowFile.name })
        : undefined}
      onAddShortcut={overflowFile && drive.can({ type: "beginMutation", kind: "AddShortcut", target: overflowNum, targetKind: overflowKind, dest: 0 }, "Owner")
        ? () => onOverlayChange({ kind: "move", mode: "shortcut", fileIds: [overflowFile.id] })
        : undefined}
      onMove={overflowFile && drive.can({ type: "beginMutation", kind: "MoveItem", target: overflowNum, targetKind: overflowKind, dest: 0 }, "Owner")
        ? () => onOverlayChange({ kind: "move", mode: "move", fileIds: [overflowFile.id] })
        : undefined}
      onOpenDetails={overflowFile ? () => onOverlayChange({ kind: "details", file: overflowFile }) : undefined}
      onPrint={overflowFile && drive.can({ type: "sendCopyOrPrint", itemId: overflowNum, targetKind: overflowKind, printMode: true }, "Owner")
        ? () => {
            void drive.send({ type: "sendCopyOrPrint", itemId: overflowNum, targetKind: overflowKind, printMode: true }, From.owner);
            onOverlayChange({ kind: "none" });
          }
        : undefined}
      onDismissSuggested={overflowFile && fromSuggested
        ? () => {
            updateDriveStore(runtime, (now) => ({
              ...now,
              dismissedSuggestedIds: now.dismissedSuggestedIds.includes(overflowFile.id) ? now.dismissedSuggestedIds : [...now.dismissedSuggestedIds, overflowFile.id],
              lastNotice: "Suggestion dismissed",
            }));
            onOverlayChange({ kind: "none" });
          }
        : undefined}
      onMoveToTrash={overflowFile && drive.can({ type: "stageTrash", itemId: overflowNum, now: untimed }, "Owner")
        ? () => {
            void drive.send({ type: "stageTrash", itemId: overflowNum, now: untimed }, From.owner);
            onOverlayChange({ kind: "none" });
          }
        : undefined}
      onRestore={overflowFile && drive.can({ type: "beginMutation", kind: "RestoreItem", target: overflowNum, targetKind: overflowKind, dest: 0 }, "Owner")
        ? () => {
            void drive.send({ type: "beginMutation", kind: "RestoreItem", target: overflowNum, targetKind: overflowKind, dest: 0 }, From.owner);
            onOverlayChange({ kind: "none" });
          }
        : undefined}
      onDeleteForever={overflowFile && overflowFile.trashed ? () => onDeleteForever(overflowFile) : undefined}
    />
  );
}

function DriveDetailsOverlay({ runtime, file, onClose, onManageAccess, onUpdateFile }: {
  readonly runtime: DriveRuntime;
  readonly file: DriveFile;
  readonly onClose: () => void;
  readonly onManageAccess: (file: DriveFile) => void;
  readonly onUpdateFile: (updated: DriveFile) => void;
}) {
  const drive = useDrive(runtime);
  const snap = useDriveStore(runtime);
  const store = driveStoreOf(runtime);
  const [seedId, setSeedId] = useState(file.id);
  const [descDraft, setDescDraft] = useState(file.description ?? "");
  const [committedDesc, setCommittedDesc] = useState(file.description ?? "");
  const fetchedForRef = useRef<string | null>(null);

  if (seedId !== file.id) {
    setSeedId(file.id);
    setDescDraft(file.description ?? "");
    setCommittedDesc(file.description ?? "");
  }

  const d = drive.state;
  const loadPermissions = useCallback((node: HTMLDivElement | null) => {
    if (!node || !d || !d.online || !d.grant.read) return;
    if (fetchedForRef.current === file.id) return;
    fetchedForRef.current = file.id;
    const accountNum = d.account;
    const targetId = file.id;
    void runtime.runPromise(Effect.gen(function* () {
      const cloud = yield* Cloud;
      const st = yield* DriveStore;
      const acc = st.accountByNumber(accountNum);
      const scope = acc?.connectionId ? { grantId: acc.connectionId, side: "owner" as const } : { side: "owner" as const };
      const res = yield* Effect.result(cloudDriveClient(cloud).listPermissions(targetId, { pageSize: 50 }, scope));
      if (res._tag === "Success" && fetchedForRef.current === targetId) {
        yield* st.update((now) => ({ ...now, permissionsFileId: targetId, permissions: res.success.permissions }));
      }
    }).pipe(Effect.ignore));
  }, [d, file.id, runtime]);

  const commitDescription = useCallback(() => {
    if (!d || descDraft === committedDesc) return;
    if (!d.online || !d.grant.write) {
      updateDriveStore(runtime, (now) => ({ ...now, lastNotice: "Write access and connection required to edit description" }));
      return;
    }
    const nextDesc = descDraft;
    const accountNum = d.account;
    setCommittedDesc(nextDesc);
    void runtime.runPromise(Effect.gen(function* () {
      const cloud = yield* Cloud;
      const st = yield* DriveStore;
      const acc = st.accountByNumber(accountNum);
      const scope = acc?.connectionId ? { grantId: acc.connectionId, side: "owner" as const } : { side: "owner" as const };
      const res = yield* Effect.result(cloudDriveClient(cloud).updateFile(file.id, { description: nextDesc }, scope));
      if (res._tag === "Success") {
        yield* st.rememberFiles([res.success]);
        yield* st.update((now) => ({
          ...now,
          files: now.files.map((f) => f.id === res.success.id ? res.success : f),
          lastNotice: "Description saved",
        }));
        onUpdateFile(res.success);
      } else {
        yield* st.update((now) => ({ ...now, lastNotice: "Could not save description" }));
      }
    }).pipe(Effect.ignore));
  }, [committedDesc, d, descDraft, file.id, onUpdateFile, runtime]);

  const latestFile = store.fileById(file.id) ?? file;
  const collaborators = snap.permissionsFileId === file.id ? extractSharingSnapshot(snap.permissions).collaborators : [];
  const details = {
    ...toFileDetails(latestFile, snap.folderTrail.at(-1)?.name ?? "My Drive", collaborators, snap.commentsByFile.get(file.id) ?? []),
    description: descDraft,
  };

  return (
    <div
      ref={loadPermissions}
      className="contents"
      onBlurCapture={(event) => {
        if ((event.target as HTMLElement | null)?.id === "drive-details-description") commitDescription();
      }}
      onKeyDownCapture={(event) => {
        if (event.key === "Enter" && (event.target as HTMLElement | null)?.id === "drive-details-description") {
          commitDescription();
        }
      }}
    >
      <DriveDetailsScreen
        details={details}
        onClose={() => {
          commitDescription();
          onClose();
        }}
        onManageAccess={() => {
          commitDescription();
          onManageAccess(latestFile);
        }}
        onDescriptionChange={setDescDraft}
      />
    </div>
  );
}

interface MoveCrumb {
  readonly id: string;
  readonly name: string;
  readonly sharedDriveId?: string;
}

function DriveMoveAndPromptOverlays({ runtime, overlay, onOverlayChange }: {
  readonly runtime: DriveRuntime;
  readonly overlay: DriveLocalOverlay;
  readonly onOverlayChange: (next: DriveLocalOverlay) => void;
}) {
  const drive = useTimed(runtime, useDrive);
  const snap = useDriveStore(runtime);
  const store = driveStoreOf(runtime);
  const [promptDraft, setPromptDraft] = useState("");
  const [promptSeedKey, setPromptSeedKey] = useState("");
  const [moveRoot, setMoveRoot] = useState<DriveFilesSubTab>("myDrive");
  const [moveStack, setMoveStack] = useState<readonly MoveCrumb[]>([]);
  const [moveFolders, setMoveFolders] = useState<readonly DriveItemSummary[]>([]);
  const [newMoveFolderOpen, setNewMoveFolderOpen] = useState(false);
  const [newMoveFolderDraft, setNewMoveFolderDraft] = useState("Untitled folder");
  const moveLoadSeqRef = useRef(0);
  const moveInitRef = useRef(false);

  const d = drive.state;

  const fetchMoveFolders = useCallback((root: DriveFilesSubTab, stack: readonly MoveCrumb[]) => {
    if (!d) return;
    const seq = ++moveLoadSeqRef.current;
    const accountNum = d.account;
    const online = d.online;
    const offlineSet = new Set(store.snapshot().offlineFileIds);
    void runtime.runPromise(Effect.gen(function* () {
      const cloud = yield* Cloud;
      const st = yield* DriveStore;
      const acc = st.accountByNumber(accountNum);
      const scope = acc?.connectionId ? { grantId: acc.connectionId, side: "owner" as const } : { side: "owner" as const };
      const client = cloudDriveClient(cloud);
      if (root === "sharedDrives" && stack.length === 0) {
        const res = yield* Effect.result(client.listDrives({ pageSize: 50 }, scope));
        if (res._tag === "Success" && moveLoadSeqRef.current === seq) {
          for (const drv of res.success.drives) st.fileNumber(drv.id);
          setMoveFolders(res.success.drives.map(toSharedDriveSummary));
        }
        return;
      }
      const top = stack.at(-1);
      const driveId = top?.sharedDriveId ?? (root === "sharedDrives" ? stack[0]?.id : undefined);
      const parentId = top?.id ?? "root";
      const res = yield* Effect.result(client.listFiles({
        trashed: false,
        mimeType: DRIVE_MIME_TYPES.folder,
        parentId,
        ...(driveId ? { corpora: "drive" as const, driveId } : {}),
        orderBy: "folder,name",
        pageSize: 50,
      }, scope));
      if (res._tag === "Success" && moveLoadSeqRef.current === seq) {
        yield* st.rememberFiles(res.success.files);
        setMoveFolders(res.success.files.map((f) => toItemSummary(f, offlineSet, online)));
      }
    }).pipe(Effect.ignore));
  }, [d, runtime, store]);

  const onMoveMount = useCallback((node: HTMLDivElement | null) => {
    if (node && !moveInitRef.current) {
      moveInitRef.current = true;
      fetchMoveFolders("myDrive", []);
    } else if (!node) {
      moveInitRef.current = false;
    }
  }, [fetchMoveFolders]);

  if (!d) return null;

  if (overlay.kind === "prompt") {
    const key = `${overlay.action}:${overlay.file?.id ?? ""}:${overlay.initialValue}`;
    if (key !== promptSeedKey) {
      setPromptSeedKey(key);
      setPromptDraft(overlay.initialValue);
    }
  }

  return (
    <>
      {overlay.kind === "move" ? (
        <div ref={onMoveMount} className="contents">
          <DriveMovePicker
            mode={overlay.mode}
            title={moveStack.at(-1)?.name ?? (moveRoot === "myDrive" ? "My Drive" : "Shared drives")}
            rootTab={moveRoot}
            inSubfolder={moveStack.length > 0}
            folders={moveFolders}
            canConfirm={moveRoot === "myDrive" || moveStack.length > 0}
            onBack={() => {
              if (moveStack.length === 0) {
                onOverlayChange({ kind: "none" });
                return;
              }
              const nextStack = moveStack.slice(0, -1);
              setMoveStack(nextStack);
              fetchMoveFolders(moveRoot, nextStack);
            }}
            onSelectRootTab={(tab) => {
              setMoveRoot(tab);
              setMoveStack([]);
              fetchMoveFolders(tab, []);
            }}
            onEnterFolder={(folder) => {
              const nextCrumb: MoveCrumb = {
                id: folder.id,
                name: folder.name,
                ...(folder.kind === "sharedDrive" ? { sharedDriveId: folder.id } : moveStack[0]?.sharedDriveId ? { sharedDriveId: moveStack[0].sharedDriveId } : {}),
              };
              const nextStack = [...moveStack, nextCrumb];
              setMoveStack(nextStack);
              fetchMoveFolders(moveRoot, nextStack);
            }}
            onCreateFolder={d.grant.write && d.online && (moveRoot === "myDrive" || moveStack.length > 0)
              ? () => {
                  setNewMoveFolderDraft("Untitled folder");
                  setNewMoveFolderOpen(true);
                }
              : undefined}
            onCancel={() => { setMoveStack([]); setMoveRoot("myDrive"); onOverlayChange({ kind: "none" }); }}
            onConfirm={() => {
              const destCrumb = moveStack.at(-1);
              const destId = destCrumb?.id ?? "root";
              const destNum = destCrumb ? store.fileNumber(destCrumb.id) : 0;
              const firstId = overlay.fileIds[0];
              const firstFile = firstId ? store.fileById(firstId) : undefined;
              const batch = overlay.fileIds.length > 1;
              const mode = overlay.mode;
              if (firstFile) {
                const targetNum = store.fileNumber(firstFile.id);
                const targetKind = fileKindOfMime(firstFile.mimeType);
                const kind = mode === "shortcut" ? "AddShortcut" : "MoveItem";
                void runtime.runPromise(Effect.gen(function* () {
                  const st = yield* DriveStore;
                  const dm = yield* DriveMachine;
                  yield* st.setStagedMutation({ targetFileId: firstFile.id, folderId: destId, addParentId: destId });
                  const cur = yield* dm.get();
                  if (batch && kind === "MoveItem" && canBatchMutation(cur, "MoveItem", destNum, "Owner")) {
                    yield* dm.send({ type: "batchMutation", kind: "MoveItem", dest: destNum }, From.owner);
                  } else if (canBeginMutation(cur, kind, targetNum, targetKind, destNum, "Owner")) {
                    yield* dm.send({ type: "beginMutation", kind, target: targetNum, targetKind, dest: destNum }, From.owner);
                  }
                }).pipe(Effect.ignore));
              }
              setMoveStack([]);
              setMoveRoot("myDrive");
              onOverlayChange({ kind: "none" });
            }}
          />
          <DriveTextPromptDialog
            open={newMoveFolderOpen}
            title="New folder"
            inputLabel="Folder name"
            value={newMoveFolderDraft}
            confirmLabel="Create"
            onValueChange={setNewMoveFolderDraft}
            onCancel={() => setNewMoveFolderOpen(false)}
            onConfirm={() => {
              const name = newMoveFolderDraft.trim();
              if (!name) return;
              const parentId = moveStack.at(-1)?.id ?? "root";
              const accountNum = d.account;
              const curRoot = moveRoot;
              const curStack = moveStack;
              setNewMoveFolderOpen(false);
              void runtime.runPromise(Effect.gen(function* () {
                const cloud = yield* Cloud;
                const st = yield* DriveStore;
                const acc = st.accountByNumber(accountNum);
                const scope = acc?.connectionId ? { grantId: acc.connectionId, side: "owner" as const } : { side: "owner" as const };
                const res = yield* Effect.result(cloudDriveClient(cloud).createFile({
                  name,
                  mimeType: DRIVE_MIME_TYPES.folder,
                  parents: [parentId],
                }, scope));
                if (res._tag === "Success") {
                  yield* st.rememberFiles([res.success]);
                  yield* st.update((now) => ({ ...now, lastNotice: `Created "${res.success.name}"` }));
                  fetchMoveFolders(curRoot, curStack);
                } else {
                  yield* st.update((now) => ({ ...now, lastNotice: "Could not create folder" }));
                }
              }).pipe(Effect.ignore));
            }}
          />
        </div>
      ) : null}

      <DriveTextPromptDialog
        open={overlay.kind === "prompt"}
        title={overlay.kind === "prompt"
          ? overlay.action === "rename" ? "Rename"
            : overlay.action === "newFolder" ? "New folder"
            : overlay.action === "newDoc" ? "New Google Doc"
            : overlay.action === "newSheet" ? "New Google Sheet"
            : "New Google Slide"
          : ""}
        inputLabel="Name"
        value={promptDraft}
        confirmLabel={overlay.kind === "prompt" && overlay.action === "rename" ? "Rename" : "Create"}
        onValueChange={setPromptDraft}
        onCancel={() => onOverlayChange({ kind: "none" })}
        onConfirm={() => {
          const name = promptDraft.trim();
          if (overlay.kind !== "prompt" || !name) return;
          const action = overlay.action;
          const file = overlay.file;
          const currentFolderId = d.tab === "FilesTab" && d.drawerView === "NoDrawerView" ? snap.folderTrail.at(-1)?.fileId : undefined;
          void runtime.runPromise(Effect.gen(function* () {
            const st = yield* DriveStore;
            const dm = yield* DriveMachine;
            yield* st.setStagedMutation({ name, ...(currentFolderId ? { folderId: currentFolderId } : {}) });
            const cur = yield* dm.get();
            if (action === "rename" && file) {
              const target = st.fileNumber(file.id);
              const targetKind = fileKindOfMime(file.mimeType);
              if (canBeginMutation(cur, "RenameItem", target, targetKind, 0, "Owner")) {
                yield* dm.send({ type: "beginMutation", kind: "RenameItem", target, targetKind, dest: 0 }, From.owner);
              }
            } else {
              const mutKind = action === "newFolder" ? "CreateFolder"
                : action === "newDoc" ? "CreateDoc"
                : action === "newSheet" ? "CreateSheet"
                : "CreateSlide";
              if (canBeginMutation(cur, mutKind, 0, "DriveFolder", 0, "Owner")) {
                yield* dm.send({ type: "beginMutation", kind: mutKind, target: 0, targetKind: "DriveFolder", dest: 0 }, From.owner);
              }
            }
          }).pipe(Effect.ignore));
          onOverlayChange({ kind: "none" });
        }}
      />
    </>
  );
}

/** Navigation drawer, search screen, overflow/sort/account/export/move sheets, share/details screens, and confirmation dialogs. */
export function DriveOverlays({ runtime, overlay, onOverlayChange, onOpenFile, onStartDownload }: DriveOverlaysProps) {
  const drive = useTimed(runtime, useDrive);
  const sharing = useSharing(runtime);
  const snap = useDriveStore(runtime);
  const store = driveStoreOf(runtime);

  const d = drive.state;
  const s = sharing.state;
  if (!d || !s) return null;

  const { accounts, active } = driveUiAccounts(snap, runtime);
  const usedGb = Math.round(((snap.about?.storageQuota.usage ?? 0) / (1024 ** 3)) * 10) / 10;
  const totalGb = Math.round(((snap.about?.storageQuota.limit ?? 15 * 1024 ** 3) / (1024 ** 3)) * 10) / 10;

  const openSharePanel = (file: DriveFile, focusAccess: boolean) => {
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
    onOverlayChange({ kind: "share", file, focusAccess });
  };

  const triggerDeleteForever = (file: DriveFile) => {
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
        if (canStageDeleteForever(fresh, itemNum, "Owner")) {
          yield* sm.send({ type: "stageDeleteForever", itemId: itemNum }, From.owner);
        }
      }).pipe(Effect.ignore));
    }
    onOverlayChange({ kind: "none" });
  };

  return (
    <>
      <DriveNavigationDrawer
        open={d.drawerOpen}
        activeSection={uiDrawerSectionOf(d.drawerView)}
        storageUsedGb={usedGb}
        storageTotalGb={totalGb}
        onClose={() => { if (drive.can({ type: "closeDrawer" }, "Owner")) void drive.send({ type: "closeDrawer" }, From.owner); }}
        onSelectSection={(section) => {
          const view = specDrawerViewOf(section);
          if (drive.can({ type: "selectDrawerView", view }, "Owner")) void drive.send({ type: "selectDrawerView", view }, From.owner);
        }}
      />

      <DriveSearchOverlay runtime={runtime} onOpenFile={onOpenFile} onOpenOverlay={onOverlayChange} />

      <DriveOverflowActionSheet
        runtime={runtime}
        overlay={overlay}
        onOverlayChange={onOverlayChange}
        onStartDownload={onStartDownload}
        onOpenShare={openSharePanel}
        onDeleteForever={triggerDeleteForever}
      />

      <DriveSortSheet
        open={overlay.kind === "sort"}
        sortBy={uiSortKeyOf(d.sortKey)}
        sortAsc={d.sortDir === "Asc"}
        onClose={() => onOverlayChange({ kind: "none" })}
        onSelectSort={(key) => {
          const nextKey = specSortKeyOf(key);
          if (drive.can({ type: "setSort", key: nextKey }, "Owner")) void drive.send({ type: "setSort", key: nextKey }, From.owner);
          onOverlayChange({ kind: "none" });
        }}
      />

      <DriveAccountSwitcherSheet
        open={overlay.kind === "accountSwitcher"}
        accounts={accounts}
        activeAccountId={active.id}
        onClose={() => onOverlayChange({ kind: "none" })}
        onSelectAccount={(accountId) => {
          void runtime.runPromise(syncDriveAccounts(Number(accountId)));
          onOverlayChange({ kind: "none" });
        }}
        onManageAccount={() => { onOverlayChange({ kind: "none" }); openSettingsView(runtime); }}
        onAddAnotherAccount={() => { onOverlayChange({ kind: "none" }); openSettingsView(runtime); }}
      />

      <DriveExportSheet
        open={overlay.kind === "export"}
        options={overlay.kind === "export" ? exportOptionsFor(fileKindOfMime(overlay.file.mimeType)) : []}
        onClose={() => onOverlayChange({ kind: "none" })}
        onSelectFormat={(ext) => {
          if (overlay.kind === "export") onStartDownload(overlay.file, ext);
          onOverlayChange({ kind: "none" });
        }}
      />

      {overlay.kind === "share" ? (
        <DriveShareOverlay runtime={runtime} file={overlay.file} focusAccess={overlay.focusAccess} onClose={() => onOverlayChange({ kind: "none" })} />
      ) : null}

      {overlay.kind === "details" ? (
        <DriveDetailsOverlay
          runtime={runtime}
          file={overlay.file}
          onClose={() => onOverlayChange({ kind: "none" })}
          onManageAccess={(f) => openSharePanel(f, true)}
          onUpdateFile={(updated) => onOverlayChange({ kind: "details", file: updated })}
        />
      ) : null}

      <DriveMoveAndPromptOverlays runtime={runtime} overlay={overlay} onOverlayChange={onOverlayChange} />
      <DriveConfirmOverlays runtime={runtime} />
    </>
  );
}
