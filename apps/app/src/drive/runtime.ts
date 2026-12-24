// spec/app/drive/index.md, "Story: Browse my Google Drive"; spec/app/drive/viewer.md, "Story: Open, view and edit Drive files safely"; spec/app/drive/sharing.md, "Story: Share files, resolve access proposals and manage permissions safely"; spec/app/drive/agent.md, "Story: Execute approved Drive actions with phone-verified cards, live revocation, untrusted-data framing and strict bounds"
import type { DriveFile, DriveScopeContext, ManagedDriveClient } from "@elizaos/plugin-drive-client";
import type { DriveAccount } from "@repo/ui";
import { Effect, Stream, type ManagedRuntime } from "effect";
import { useCallback, useMemo, useSyncExternalStore } from "react";
import type * as KeyValueStore from "effect/persistence/KeyValueStore";
import type { Machine as AccountAccess } from "../../gen/app__account__access.effect.vibe";
import type { Machine as GoogleLinks } from "../../gen/app__account__google.effect.vibe";
import type { Machine as Session } from "../../gen/app__account__session.effect.vibe";
import type { Machine as Drive } from "../../gen/app__drive.effect.vibe";
import type { Drive as DriveState } from "../../gen/app__drive.ts";
import type { Machine as AgentDrive } from "../../gen/app__drive__agent.effect.vibe";
import { type ShareRole, type Sharing as SharingState, canDenyAccessProposal, canStageAcceptProposal, canStageDeleteForever, Machine as Sharing } from "../../gen/app__drive__sharing.effect.vibe";
import type { Machine as Viewer } from "../../gen/app__drive__viewer.effect.vibe";
import type { Machine as Prefs } from "../../gen/app__settings__preferences.effect.vibe";
import { Machine as Shell } from "../../gen/app__shell.effect.vibe";
import { Cloud, type Device, cloudDriveClient } from "../platform/index.vibe";
import { From, type Time } from "../runtime/index.vibe";
import { DriveStore, type DriveStoreSnapshot, driveStoreFor } from "./store.vibe";

/** Full service environment provided to the Drive area screens. */
export type DriveServices =
  | Drive
  | Viewer
  | Sharing
  | AgentDrive
  | DriveStore
  | Shell
  | Session
  | GoogleLinks
  | AccountAccess
  | Prefs
  | Cloud
  | Device
  | KeyValueStore.KeyValueStore
  | Time;

/** Runtime type passed from `area(...)` to Drive React components. */
export type DriveRuntime = ManagedRuntime.ManagedRuntime<DriveServices, unknown>;

/** Local UI overlay state that does not belong to the formal state machines. */
export type DriveLocalOverlay =
  | { readonly kind: "none" }
  | { readonly kind: "overflow"; readonly file: DriveFile; readonly fromSuggested: boolean }
  | { readonly kind: "sort" }
  | { readonly kind: "accountSwitcher" }
  | { readonly kind: "export"; readonly file: DriveFile }
  | { readonly kind: "share"; readonly file: DriveFile; readonly focusAccess: boolean }
  | { readonly kind: "details"; readonly file: DriveFile }
  | { readonly kind: "move"; readonly mode: "move" | "shortcut"; readonly fileIds: readonly string[] }
  | { readonly kind: "prompt"; readonly action: "newFolder" | "newDoc" | "newSheet" | "newSlide" | "rename"; readonly file?: DriveFile; readonly initialValue: string };

/** Subscribe to non-machine Drive store snapshots via `useSyncExternalStore`. */
export function useDriveStore(runtime: DriveRuntime): DriveStoreSnapshot {
  const store = useMemo(() => runtime.runSync(DriveStore), [runtime]);
  const subscribe = useCallback((listener: () => void) => store.subscribe(listener), [store]);
  const getSnapshot = useCallback(() => store.snapshot(), [store]);
  return useSyncExternalStore(subscribe, getSnapshot, getSnapshot);
}

/** Synchronously resolve the `DriveStore` service handle from `runtime`. */
export function driveStoreOf(runtime: DriveRuntime) {
  return runtime.runSync(DriveStore);
}

/** The folders open in Files, outermost first, as the machine's stack holds them. */
export function folderTrailOf(
  d: Pick<DriveState, "folderStack">,
  snapshot: DriveStoreSnapshot,
  store: DriveStore.Shape,
): readonly { readonly fileId: string; readonly name: string }[] {
  return d.folderStack.flatMap((num) => {
    const fileId = store.fileIdByNumber(num);
    if (fileId === undefined) return [];
    const name = store.fileById(fileId)?.name ?? snapshot.sharedDrives.find((drive) => drive.id === fileId)?.name ?? "Folder";
    return [{ fileId, name }];
  });
}

/** Build `@repo/ui` `DriveAccount[]` and active account from the store snapshot. */
export function driveUiAccounts(snapshot: DriveStoreSnapshot, runtime: DriveRuntime): {
  readonly accounts: readonly DriveAccount[];
  readonly active: DriveAccount;
} {
  const store = driveStoreOf(runtime);
  const accounts: DriveAccount[] = snapshot.accounts.map((acc) => {
    const connKey = acc.connectionId ?? acc.email ?? acc.label;
    const id = String(store.accountNumber(connKey));
    const hasWrite = acc.grantedCapabilities.includes("google.drive.write");
    const hasRead = hasWrite || acc.grantedCapabilities.includes("google.drive.read");
    return {
      id,
      name: acc.label.split("@")[0] || acc.label,
      email: acc.email ?? acc.label,
      readOnly: hasRead && !hasWrite,
    };
  });
  const active = accounts.find((a) => a.id === String(snapshot.activeAccountNum)) ?? accounts[0] ?? {
    id: "0",
    name: "Google Drive",
    email: "Not signed in",
  };
  return { accounts, active };
}

/** Run a fire-and-forget Drive store update on `runtime`. */
export function updateDriveStore(runtime: DriveRuntime, fn: (now: DriveStoreSnapshot) => DriveStoreSnapshot): void {
  void runtime.runPromise(Effect.flatMap(DriveStore, (s) => s.update(fn)));
}

/** Navigate Alpha's Shell to the Settings view without invoking Effect service `.use` inside a React callback. */
export function openSettingsView(runtime: DriveRuntime): void {
  void runtime.runPromise(Effect.flatMap(Shell, (sh) => sh.send({ type: "openView", view: "Settings" })).pipe(Effect.ignore));
}

/** Run an Effect against the owner-scoped Drive client and `DriveStore` for `accountNum`. */
export function runWithDriveClient(
  runtime: DriveRuntime,
  accountNum: number,
  fn: (ctx: { readonly client: ManagedDriveClient; readonly scope: DriveScopeContext; readonly store: DriveStore.Shape }) => Effect.Effect<void, unknown, never>,
): void {
  void runtime.runPromise(Effect.gen(function* () {
    const cloud = yield* Cloud;
    const store = driveStoreFor(yield* DriveStore, accountNum);
    const acc = store?.accountByNumber(accountNum);
    if (!store || !acc?.connectionId) return;
    const scope: DriveScopeContext = { grantId: acc.connectionId, side: "owner" };
    yield* fn({ client: cloudDriveClient(cloud), scope, store });
  }).pipe(Effect.ignore));
}

/** Build a Sharing `openPanel` event from current Drive state and a target file. */
export function buildSharePanelEvent(
  d: Pick<DriveState, "account" | "grant" | "online">,
  file: DriveFile,
  itemId: number,
  options: { readonly inTrash?: boolean; readonly canShareCap?: boolean; readonly canDeleteChildrenCap?: boolean; readonly trashCount: number },
) {
  return {
    type: "openPanel" as const,
    account: d.account,
    grant: d.grant,
    online: d.online,
    itemId,
    inTrash: options.inTrash ?? file.trashed,
    isSharedDrive: file.driveId !== null,
    canShareCap: options.canShareCap ?? (file.capabilities?.canShare ?? true),
    canDeleteCap: file.capabilities?.canDelete ?? true,
    canDeleteChildrenCap: options.canDeleteChildrenCap ?? (file.capabilities?.canDeleteChildren ?? false),
    trashCount: options.trashCount,
  };
}

/** Dispatch an access-proposal approval or denial on `Sharing` once the panel is ready. */
export function dispatchProposalDecision(
  sm: Sharing.Shape,
  state: SharingState,
  proposalId: number,
  role: ShareRole,
  decision: "approve" | "deny",
) {
  if (decision === "deny") {
    return canDenyAccessProposal(state, proposalId, "Owner")
      ? sm.send({ type: "denyAccessProposal", proposalId }, From.owner)
      : Effect.void;
  }
  return canStageAcceptProposal(state, proposalId, role, "Owner")
    ? sm.send({ type: "stageAcceptProposal", proposalId, role }, From.owner)
    : Effect.void;
}

/** Open the Sharing panel in trash mode and stage Delete Forever once permissions load. */
export function stageDeleteForeverForFile(
  runtime: DriveRuntime,
  d: Pick<DriveState, "account" | "grant" | "online">,
  file: DriveFile,
  itemId: number,
  trashCount: number,
  canOpen: (evt: ReturnType<typeof buildSharePanelEvent>) => boolean,
): void {
  const openEvt = buildSharePanelEvent(d, file, itemId, {
    inTrash: true,
    canShareCap: false,
    canDeleteChildrenCap: false,
    trashCount: Math.max(1, trashCount),
  });
  if (!canOpen(openEvt)) return;
  void runtime.runPromise(Effect.gen(function* () {
    const sm = yield* Sharing;
    yield* sm.send(openEvt, From.owner);
    yield* Stream.runHead(Stream.filter(sm.changes, (st) => st.permissionsRead.status !== "Loading"));
    const fresh = yield* sm.get();
    if (canStageDeleteForever(fresh, itemId, "Owner")) {
      yield* sm.send({ type: "stageDeleteForever", itemId }, From.owner);
    }
  }).pipe(Effect.ignore));
}
