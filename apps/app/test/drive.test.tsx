// @vitest-environment happy-dom
// spec/app/drive/access.md, "Story: Do only what the Google Drive grant allows"
// spec/app/drive/index.md, "Story: Browse my Google Drive"; spec/app/drive/index.md, "Story: Create, organize, upload, download and trash files safely"
// spec/app/drive/viewer.md, "Story: Open, view and edit Drive files safely"; spec/app/drive/viewer.md, "Story: Edit Docs, Sheets, Slides and Plain Text with conflict safety"; spec/app/drive/viewer.md, "Story: View PDF, media, images, text and sandboxed HTML safely"
// spec/app/drive/sharing.md, "Story: Share files, resolve access proposals and manage permissions safely"; spec/app/drive/sharing.md, "Story: Two-step confirmation for public links, external sharing, access-proposal approval and permanent deletion"
// spec/app/drive/agent.md, "Story: Classify every Drive agent action and enforce owner approval"; spec/app/drive/agent.md, "Story: Execute approved Drive actions with phone-verified cards, live revocation, untrusted-data framing and strict bounds"
import { CloudRefused } from "@elizaos/os-bridges";
import { DRIVE_MIME_TYPES, DriveProtocolFailed, driveCacheKey } from "@elizaos/plugin-drive-client";
import { Effect } from "effect";
import * as KeyValueStore from "effect/persistence/KeyValueStore";
import { act } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as Session from "../gen/app__account__session.ts";
import { Machine as Drive } from "../gen/app__drive.effect.vibe";
import * as BrowserModel from "../gen/app__drive.ts";
import * as SharingModel from "../gen/app__drive__sharing.ts";
import * as ViewerModel from "../gen/app__drive__viewer.ts";
import { Machine as AgentDrive } from "../gen/app__drive__agent.effect.vibe";
import { canApproveAction } from "../gen/app__drive__agent.ts";
import { Machine as Sharing } from "../gen/app__drive__sharing.effect.vibe";
import { Machine as Viewer } from "../gen/app__drive__viewer.effect.vibe";
import { isOpen } from "../gen/app__drive__viewer.ts";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Prefs } from "../gen/app__settings__preferences.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { inFlight } from "../gen/kit__attempt.ts";
import { screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { openDriveTarget, proposeDriveAgentAction } from "../src/drive/agent-shell.vibe";
import driveArea from "../src/drive/index.tsx";
import { canonicalDriveApprovalDigest, frameUntrustedDriveData, isExternalEmailForAccount, parseCsvToDisplayCells } from "../src/drive/mapping.ts";
import { clearDriveCache, syncDriveAccounts } from "../src/drive/shell.vibe";
import { type DriveRuntime } from "../src/drive/runtime.ts";
import { DriveStore, driveOwnerFor, driveStoreFor } from "../src/drive/store.vibe";
import home from "../src/home/index.tsx";
import { cloudDriveClient, readOfflinePin, removeOfflinePin, saveOfflinePin } from "../src/platform/drive.vibe";
import { From, untimed } from "../src/runtime/index.vibe";
import { closeAll, drawn, later, only, open, openOver, press, underAct, until } from "./alpha.tsx";
import type { FakeDriveAccount } from "./fakes/drive.ts";
import { type Scene, scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

underAct();
afterEach(closeAll);

const driveScreen = () => screenShown("drive", 1, false, true, false);
const driveMounts = only("home", "view:Drive", "view:Settings");

const fullDriveAccount = (email = "owner@alpha.test", connectionId = "grant-drive-1"): FakeDriveAccount => ({
  configured: true,
  connected: true,
  reason: "connected",
  identity: { id: `google-${email}`, email, name: email.split("@")[0] },
  linkedAt: "2026-11-01T10:00:00.000Z",
  grantedCapabilities: ["google.basic_identity", "google.drive.read", "google.drive.write"],
  connectionId,
});

const readOnlyDriveAccount = (email = "reader@alpha.test", connectionId = "grant-drive-ro"): FakeDriveAccount => ({
  configured: true,
  connected: true,
  reason: "connected",
  identity: { id: `google-${email}`, email, name: "Reader" },
  linkedAt: "2026-11-01T10:00:00.000Z",
  grantedCapabilities: ["google.basic_identity", "google.drive.read"],
  connectionId,
});

const afterDraw = (check: () => void | Promise<void>) => vi.waitFor(async () => {
  await drawn(() => undefined);
  await check();
}, { timeout: 3_000 });

const clickByText = (text: string, root: ParentNode = document.querySelector("[data-alpha-drive]") ?? document) => drawn(() => {
  const candidates = [...root.querySelectorAll<HTMLElement>("button, [role=tab], [role=menuitem], [role=option], [role=dialog] button")];
  const found = candidates.find((el) => el.textContent?.trim() === text || el.getAttribute("aria-label") === text)
    ?? candidates.find((el) => el.textContent?.trim().startsWith(text));
  if (!found) throw new Error(`No control matching "${text}" in DOM`);
  found.click();
});

const clickDialogButton = (label: string) => drawn(() => {
  const found = [...document.querySelectorAll<HTMLButtonElement>("[role=dialog] button, [role=alertdialog] button")]
    .find((el) => el.textContent?.trim() === label || el.getAttribute("aria-label") === label);
  if (!found) throw new Error(`No dialog button "${label}"`);
  found.click();
});

async function openDriveWorld(configure?: (w: Scene) => void) {
  const world = scene();
  world.drive.accounts = [fullDriveAccount()];
  configure?.(world);
  const opened = await open(world, driveMounts);
  const { alpha } = opened;
  await afterDraw(async () => {
    const state = await home.runtime(alpha).runPromise(Home.use((m) => m.get()));
    expect(state.tiles.load.status).toBe("Loaded");
    expect(document.querySelector("[data-home-tile='view:Drive']")).not.toBeNull();
  });
  await drawn(() => {
    const tile = document.querySelector<HTMLButtonElement>("[data-home-tile='view:Drive']");
    if (!tile) throw new Error("Missing Drive tile on Home");
    tile.click();
  });
  await until(alpha, alpha.runtime, Shell, (sh) => sh.trail.at(-1) === "Drive");
  const runtime = driveArea.runtime(alpha);
  const rt: typeof runtime = {
    ...runtime,
    runPromise: async (effect, options) => await act(() => runtime.runPromise(effect, options)),
  };
  await until(alpha, rt, Drive, (d) => d.account > 0 || (world.drive.accounts?.length ?? 0) === 0);
  if ((world.drive.accounts?.length ?? 0) > 0 && !world.drive.offline) {
    await until(alpha, rt, Drive, (d) => d.listing.status === "Loaded");
  }
  return { world, alpha, rt, close: opened.close };
}

async function openDriveWithChanges(configure?: (w: Scene) => void) {
  const opened = await openDriveWorld(configure);
  const { alpha, rt } = opened;
  const store = rt.runSync(DriveStore);
  await until(alpha, rt, Prefs, (state) => state.document.read.status === "Loaded");
  await until(alpha, rt, AgentDrive, (a) => !a.driveChangesEnabled);
  await rt.runPromise(Effect.flatMap(Prefs, (m) => m.send({ type: "setShare", share: "DriveChanges", on: true, at: untimed }, From.owner)));
  await until(alpha, rt, AgentDrive, (a) => a.driveChangesEnabled);
  return { ...opened, store };
}

describe("Alpha Phone Google Drive app", () => {
  it(`Restores the exact pending search on reconnect and forgets it on read revocation (spec/app/drive/index.md, "Story: Browse my Google Drive")`, async () => {
    const account = { type: "accountUpdated", account: 3, signedIn: true, grant: { read: true, write: true }, online: true } as const;
    const active = BrowserModel.step(BrowserModel.initial, account, "Owner").state;
    const search = BrowserModel.step(active, { type: "openSearch" }, "Owner").state;
    const update = { type: "updateSearch", query: "Travel", filters: { typeFilter: "FilterDocs", person: 17, modified: "Last7Days" }, now: 1 } as const;
    const pending = BrowserModel.step(search, update, "Owner").state;
    const offline = BrowserModel.step(pending, { ...account, online: false }, "Owner").state;
    expect(BrowserModel.canListingAnswered(offline, pending.listing.ticket)).toBe(false);
    expect(BrowserModel.step(offline, { ...update, query: "late" }, "Owner").state).toEqual(offline);
    const resumed = BrowserModel.step(offline, account, "Owner");
    expect(resumed.out).toMatchObject([{ tag: "FetchListing", query: update.query, filters: update.filters }]);
    const revoked = BrowserModel.step(resumed.state, { ...account, grant: { read: false, write: false } }, "Owner").state;
    expect(revoked).toMatchObject({ searching: false, query: "", failure: "GrantRevoked", filters: { person: 0 }, listing: { status: "Idle" } });
    expect(BrowserModel.canListingAnswered(revoked, resumed.state.listing.ticket)).toBe(false);

    const { world, alpha, rt } = await openDriveWorld();
    const store = rt.runSync(DriveStore);
    const current = { ...account, account: store.snapshot().activeAccountNum };
    const email = "owner@alpha.test";
    const filters = { ...update.filters, person: store.personNumber(email) };
    await rt.runPromise(store.update((snap) => ({ ...snap, personFilterEmail: email })));
    const send = (event: BrowserModel.Event) => rt.runPromise(Effect.flatMap(Drive, (m) => m.send(event, From.owner)));
    await send({ type: "openSearch" });
    await send({ ...update, filters, now: untimed });
    await send({ ...current, online: false });
    await later(alpha, 350);
    const queries = () => world.drive.recordedRequests.map(({ path }) => new URL(path, "https://drive.test").searchParams)
      .filter((query) => query.get("fullTextContains") === "Travel");
    expect(queries()).toEqual([]);
    await send(current);
    await until(alpha, rt, Drive, (d) => d.listing.status === "Loaded" && d.searchPause.ticket === 0);
    expect(queries().map((query) => Object.fromEntries(query))).toMatchObject([{
      mimeType: "application/vnd.google-apps.document", ownerEmail: email,
    }]);
    expect(queries()[0]?.get("modifiedAfter")).toMatch(/^\d{4}-\d{2}-\d{2}T/);
    await send({ ...current, grant: { read: false, write: false } });
    expect(await rt.runPromise(Drive.use((m) => m.get()))).toMatchObject({
      failure: "GrantRevoked", searching: false, query: "", filters: { person: 0 }, listing: { status: "Idle" },
    });
    await afterDraw(() => {
      const screen = driveScreen();
      expect(screen?.description.controls).toContainEqual({ role: "button", label: "Search in Drive", disabled: true });
      const visit = screenVisit(screen, "Press Search in Drive");
      expect(screenRunNow({ type: "screen_press", label: "Search in Drive" }, false, visit)).toBe("ControlNotRun");
    });
  });

  it("Keeps the active permission and proposal namespaces separate and erases them when read access ends (spec/app/drive/sharing.md)", () => {
    const open = { type: "openPanel", account: 1, grant: { read: true, write: true }, online: true, itemId: 27,
      inTrash: false, isSharedDrive: false, canShareCap: true, canDeleteCap: true, canDeleteChildrenCap: true, trashCount: 5 } as const;
    const panel = SharingModel.step(SharingModel.initial, open, "Owner").state;
    const loaded: SharingModel.Event = { type: "permissionsLoaded", ticket: panel.permissionsRead.ticket, ok: true, collaborators: [2], proposals: [99], generalAccess: "Restricted", linkRole: "RoleReader" };
    const grants = SharingModel.step(panel, loaded, "Owner").state;
    const review = SharingModel.step(grants, { type: "stageAcceptProposal", proposalId: 99, role: "RoleReader" }, "Owner").state;
    const sent = SharingModel.step(review, { type: "confirmPending" }, "Owner").state;
    const result = SharingModel.step(sent, { type: "actionEnded", attemptId: sent.actionAttempt.id, confirmed: true, known: true }, "Owner");
    expect(result.state.collaborators).toEqual([2]);
    expect(result.out).toMatchObject([{ tag: "LoadPermissions", itemId: 27, account: 1 }]);
    const removed = SharingModel.step(result.state, { type: "syncAccess", signedIn: true, account: 1, grant: { read: false, write: false }, online: true }, "Owner").state;
    expect(removed).toMatchObject({ itemId: 0, collaborators: [], pendingProposals: [], canShareCap: false, canDeleteCap: false, trashCount: 0, permissionsRead: { status: "Idle" } });
    expect(SharingModel.step(removed, { ...loaded, ticket: result.state.permissionsRead.ticket }, "Owner").state).toEqual(removed);
    const item = SharingModel.step(panel, { ...open, inTrash: true }, "Owner").state;
    expect(SharingModel.canStageEmptyTrash(item, "Owner")).toBe(false);
    expect(isExternalEmailForAccount("guest@alpha.test", null)).toBe(true);
    expect(isExternalEmailForAccount("other@gmail.com", "owner@gmail.com")).toBe(true);
    expect(isExternalEmailForAccount("a@other.com@alpha.test", "owner@alpha.test")).toBe(true);
  });

  it("Discards stale thumbnails and applies bounded exponential backoff across repeated throttles (spec/app/drive/viewer.md)", () => {
    const open = { type: "openViewer", account: 1, itemId: 42, kind: "GoogleSlide", writable: true, offlineAvailable: false, sizeBytes: 1024, revision: 1 } as const;
    const opened = ViewerModel.step(ViewerModel.initial, open, "Owner").state;
    const content = ViewerModel.step(opened, { type: "contentLoaded", ticket: opened.content.ticket, ok: true, err: "ViewerOk", pages: 0, duration: 0, tabCount: 0, slideCount: 3, sheetCount: 0 }, "Owner").state;
    const editing = ViewerModel.step(content, { type: "enterEdit" }, "Owner").state;
    let changed = ViewerModel.step(editing, { type: "mutateSlideFilmstrip", mut: "SlideAdd" }, "Owner").state;
    expect(ViewerModel.canSlideThumbLoaded(changed, content.thumbRead.ticket)).toBe(false);
    for (const expected of [1000, 2000, 4000, 8000, 16000, 32000, 32000]) {
      const saving = ViewerModel.step(changed, { type: "saveDraft" }, "Owner").state;
      const waiting = ViewerModel.step(saving, { type: "saveRateLimited", attemptId: saving.saveAttempt.id }, "Owner").state;
      expect(waiting.rateLimitBackoffMs).toBe(expected);
      expect(ViewerModel.canSaveDraft(waiting, "Owner")).toBe(false);
      changed = ViewerModel.step(waiting, { type: "backoffElapsed" }, "Owner").state;
    }
    const saving = ViewerModel.step(changed, { type: "saveDraft" }, "Owner").state;
    const saved = ViewerModel.step(saving, { type: "saveLanded", attemptId: saving.saveAttempt.id }, "Owner").state;
    expect(saved.previousBackoffMs).toBe(0);
    const conflict = ViewerModel.step(saving, { type: "saveConflicted", attemptId: saving.saveAttempt.id, serverRevision: 2 }, "Owner").state;
    const restricted = ViewerModel.step(conflict, { type: "syncAccess", signedIn: true, account: 1, grant: { read: true, write: false }, online: true }, "Owner").state;
    expect(restricted.mode).toBe("ConflictRefresh");
    expect(ViewerModel.canDiscardDraft(restricted, "Owner")).toBe(false);
    expect(ViewerModel.canResolveConflict(restricted, true, "Owner")).toBe(false);
    const reload = ViewerModel.step(restricted, { type: "resolveConflict", keepMine: false }, "Owner");
    expect(reload.out).toMatchObject([{ tag: "LoadContent", itemId: 42 }]);
    const replaced = ViewerModel.step(reload.state, { ...open, itemId: 43 }, "Owner");
    expect(replaced.out).toMatchObject([{ tag: "CloseViewer", itemId: 42 }, { tag: "LoadContent", itemId: 43 }]);
  });

  it(`Browses Home Suggested & Activity, Starred, Shared, Files (My Drive & Shared drives), breadcrumbs, sort, grid/list and multi-select (spec/app/drive/index.md, "Story: Browse my Google Drive")`, async () => {
    const { world, alpha, rt } = await openDriveWorld();

    await afterDraw(() => {
      expect(document.body.textContent).toContain("Q4 Strategy Plan");
      expect(document.body.textContent).toContain("Projects");
    });

    await clickByText("Activity");
    await until(alpha, rt, Drive, (d) => d.homeSection === "ActivitySection" && d.listing.status === "Loaded");
    await afterDraw(() => {
      expect(document.body.textContent).toContain("requested Commenter access");
      expect(document.body.textContent).toContain("Can we confirm the launch date?");
    });

    await clickByText("Starred");
    await until(alpha, rt, Drive, (d) => d.tab === "StarredTab" && d.listing.status === "Loaded");
    await afterDraw(() => expect(document.body.textContent).toContain("Q4 Strategy Plan"));

    await clickByText("Shared");
    await until(alpha, rt, Drive, (d) => d.tab === "SharedTab" && d.listing.status === "Loaded");
    await afterDraw(() => expect(document.body.textContent).toContain("Partner Spec"));

    await clickByText("Files");
    await until(alpha, rt, Drive, (d) => d.tab === "FilesTab" && d.listing.status === "Loaded");

    const store = rt.runSync(DriveStore);
    // spec/app/drive/access.md, "Story: Distinguish folders, Workspace files, Office files and binary files"
    const projectsNum = store.fileNumber("folder-projects");
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "enterFolder", folderId: projectsNum }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.folderStack.length === 1 && d.listing.status === "Loaded");
    await afterDraw(() => expect(document.body.textContent).toContain("Handbook.pdf"));

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "navigateBreadcrumbRoot" }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.folderStack.length === 0 && d.listing.status === "Loaded");

    await clickByText("Shared drives");
    await until(alpha, rt, Drive, (d) => d.filesRoot === "SharedDrivesRoot" && d.listing.status === "Loaded");
    await afterDraw(() => expect(document.body.textContent).toContain("Engineering Team"));

    await clickByText("My Drive");
    await until(alpha, rt, Drive, (d) => d.filesRoot === "MyDriveRoot" && d.listing.status === "Loaded");

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "setSort", key: "SortName" }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.sortKey === "SortName" && d.listing.status === "Loaded");
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "toggleViewMode" }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.viewMode === "GridView");

    const docNum = store.fileNumber("doc-q4");
    const sheetNum = store.fileNumber("sheet-budget");
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "toggleSelect", itemId: docNum }, From.owner)));
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "toggleSelect", itemId: sheetNum }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.selectedIds.length === 2);
    await afterDraw(() => {
      const exitBtn = document.querySelector("[data-alpha-drive] button[aria-label='Exit selection']");
      expect(exitBtn).not.toBeNull();
      expect(exitBtn?.parentElement?.querySelector("h2")?.textContent?.trim()).toBe("2");
    });

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "batchMutation", kind: "ToggleStar", dest: 0 }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.selectedIds.length === 0 && !inFlight(d.mutation));
    expect(world.drive.recordedRequests.some((r) => r.method === "PATCH" && r.path.startsWith("/files/sheet-budget"))).toBe(true);
  });

  it(`Handles Drawer (Recent, Offline pinning, Trash 5-second Undo + Restore + Delete Forever & Empty Trash two-step confirm, Settings, Storage) (spec/app/drive/index.md; spec/app/drive/sharing.md)`, async () => {
    const { world, alpha, rt } = await openDriveWorld();
    const store = rt.runSync(DriveStore);

    const waitState = async <S,>(label: string, read: () => Promise<S>, ok: (s: S) => boolean) => {
      await vi.waitFor(async () => {
        await drawn(() => undefined);
        const cur = await read();
        expect(ok(cur), `${label}: ${JSON.stringify(cur)}`).toBe(true);
      }, { timeout: 3_000 });
    };
    const getD = () => rt.runPromise(Effect.flatMap(Drive, (m) => m.get()));
    const getV = () => rt.runPromise(Effect.flatMap(Viewer, (m) => m.get()));
    const getS = () => rt.runPromise(Effect.flatMap(Sharing, (m) => m.get()));

    // spec/app/drive/index.md, "Story: Browse my Google Drive"
    await press("Open navigation drawer", "openDrawer");
    await waitState("drawerOpen", getD, (d) => d.drawerOpen);
    const drawer = driveScreen();
    const drawerVisit = screenVisit(drawer, "Press Storage");
    const storage = { type: "screen_press", label: "Storage" } as const;
    expect(screenRunNow(storage, false, drawerVisit)).toBe("ControlRunsNow");
    expect(screenRunNow({ type: "screen_press", label: "Search in Drive" }, false, drawerVisit)).toBe("ControlNotRun");
    expect(JSON.stringify(drawer?.description)).not.toContain("GB");
    await clickByText("Storage");
    await waitState("StorageView", getD, (d) => d.drawerView === "StorageView" && d.listing.status === "Loaded");
    expect(screenRunNow(storage, false, drawerVisit)).toBe("ControlNotRun");
    await afterDraw(() => expect(document.body.textContent).toContain("of 15 GB"));

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "selectDrawerView", view: "SettingsView" }, From.owner)));
    await waitState("SettingsView", getD, (d) => d.drawerView === "SettingsView");
    await afterDraw(() => expect(document.body.textContent).toContain("Transfer files only over Wi-Fi"));

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "selectTab", tab: "FilesTab" }, From.owner)));
    await waitState("FilesTab", getD, (d) => d.drawerView === "NoDrawerView" && d.listing.status === "Loaded");

    const txtNum = store.fileNumber("txt-notes");
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "toggleOfflinePin", itemId: txtNum, targetKind: "PlainTextFile" }, From.owner)));
    await afterDraw(() => expect(store.snapshot().offlineFileIds).toContain("txt-notes"));

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({
      type: "accountUpdated",
      signedIn: true,
      account: 1,
      grant: { read: true, write: true },
      online: false,
    }, From.owner)));
    await waitState("offline", getD, (d) => !d.online);
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "selectDrawerView", view: "OfflineView" }, From.owner)));
    await waitState("OfflineView", getD, (d) => d.drawerView === "OfflineView");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
      type: "openViewer",
      account: 1,
      itemId: txtNum,
      kind: "PlainTextFile",
      writable: true,
      offlineAvailable: true,
      sizeBytes: 512,
      revision: 1,
    }, From.owner)));
    await waitState("offlineViewerLoaded", getV, (v) => isOpen(v) && v.mode === "Viewing" && v.content.status === "Loaded");
    await afterDraw(() => expect(document.body.textContent).toContain("Alpha Drive plain text readme"));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "closeViewer" }, From.owner)));
    await waitState("offlineViewerClosed", getV, (v) => !isOpen(v));

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({
      type: "accountUpdated",
      signedIn: true,
      account: 1,
      grant: { read: true, write: true },
      online: true,
    }, From.owner)));
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "selectTab", tab: "FilesTab" }, From.owner)));
    await waitState("backOnlineFiles", getD, (d) => d.online && d.listing.status === "Loaded");

    const imgNum = store.fileNumber("img-diagram");
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "stageTrash", itemId: imgNum, now: untimed }, From.owner)));
    await waitState("trashHeld1", getD, (d) => d.trashUndo.holding === "Held");
    await clickByText("Undo");
    await waitState("trashUndone", getD, (d) => d.trashUndo.holding === "Undone");
    expect(world.drive.files.find((f) => f.id === "img-diagram")?.trashed).toBe(false);

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "stageTrash", itemId: imgNum, now: untimed }, From.owner)));
    await waitState("trashHeld2", getD, (d) => d.trashUndo.holding === "Held");
    await later(alpha, 5_500);
    await waitState("trashReleased", getD, (d) => d.trashUndo.holding === "Released" && !inFlight(d.trashAttempt));
    expect(world.drive.files.find((f) => f.id === "img-diagram")?.trashed).toBe(true);

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "selectDrawerView", view: "TrashView" }, From.owner)));
    await waitState("TrashView", getD, (d) => d.drawerView === "TrashView" && d.listing.status === "Loaded");
    await afterDraw(() => expect(document.body.textContent).toContain("Old Draft"));

    const oldNum = store.fileNumber("doc-old");
    await rt.runPromise(Effect.flatMap(Sharing, (m) => m.send({
      type: "openPanel",
      account: 1,
      grant: { read: true, write: true },
      online: true,
      itemId: oldNum,
      inTrash: true,
      isSharedDrive: false,
      canShareCap: false,
      canDeleteCap: true,
      canDeleteChildrenCap: true,
      trashCount: 2,
    }, From.owner)));
    await waitState("deletePanelLoaded", getS, (s) => s.permissionsRead.status === "Loaded");
    await rt.runPromise(Effect.flatMap(Sharing, (m) => m.send({ type: "stageDeleteForever", itemId: oldNum }, From.owner)));
    await waitState("ConfirmDeleteForever", getS, (s) => s.pending === "ConfirmDeleteForever" && s.confirmReview.showing);
    expect(world.drive.files.some((f) => f.id === "doc-old")).toBe(true);
    await clickDialogButton("Delete forever");
    await waitState("DeleteForeverDone", getS, (s) => s.pending === "NoDanger" && s.inFlightKind === "NoInFlight");
    expect(world.drive.files.some((f) => f.id === "doc-old")).toBe(false);

    await clickByText("Empty trash");
    await waitState("ConfirmEmptyTrash", getS, (s) => s.pending === "ConfirmEmptyTrash" && s.confirmReview.showing);
    await clickDialogButton("Empty trash");
    await waitState("EmptyTrashDone", getS, (s) => s.pending === "NoDanger" && s.inFlightKind === "NoInFlight");
    expect(world.drive.recordedRequests.some((r) => r.method === "DELETE" && r.path.startsWith("/trash") && r.path.includes("ownerConfirmed=true"))).toBe(true);
  });

  it(`Supports Search with Type, People and Modified filters plus debounce (spec/app/drive/index.md, "Story: Browse my Google Drive")`, async () => {
    const { alpha, rt } = await openDriveWorld();
    const store = rt.runSync(DriveStore);

    const browse = driveScreen();
    expect(browse?.description.tab).toBe("Home · Suggested");
    expect(browse?.description.controls.some(({ label }) => label === "Home" || label === "Suggested")).toBe(false);
    const openSearch = { type: "screen_press", label: "Search in Drive" } as const;
    const browseVisit = screenVisit(browse, "Press Search in Drive");
    expect(screenRunNow(openSearch, false, browseVisit)).toBe("ControlRunsNow");
    expect(JSON.stringify(browse?.description)).not.toContain("Q4 Strategy Plan");
    await press("Search in Drive", "openSearch");
    await until(alpha, rt, Drive, (d) => d.searching);
    const search = driveScreen();
    const searchVisit = screenVisit(search, "Press Back");
    const back = { type: "screen_press", label: "Back" } as const;
    expect(screenRunNow(back, false, searchVisit)).toBe("ControlRunsNow");
    expect(screenRunNow(openSearch, false, browseVisit)).toBe("ControlNotRun");
    expect(screenRunNow({ type: "screen_fill", label: openSearch.label, value: "Budget" }, true, searchVisit)).toBe("ControlNotRun");
    expect(search?.description.controls.some((control) => control.label === "Files")).toBe(false);
    expect(search?.description.tab).toBeUndefined();
    for (const name of ["Type", "People", "Modified"]) {
      const open = { type: "screen_press", label: name } as const;
      expect(screenRunNow(open, false, screenVisit(driveScreen(), "Press " + name))).toBe("ControlRunsNow");
      await clickByText(name);
      const sheet = driveScreen();
      const close = { type: "screen_press", label: `Close ${name} filter` } as const;
      const visit = screenVisit(sheet, "Press " + close.label);
      expect(sheet?.description.controls.map(({ label }) => label)).toEqual([close.label]);
      expect(screenRunNow(close, false, visit)).toBe("ControlRunsNow");
      expect(screenRunNow(back, false, searchVisit)).toBe("ControlNotRun");
      await clickDialogButton(close.label);
      expect(screenRunNow(close, false, visit)).toBe("ControlNotRun");
    }

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({
      type: "updateSearch",
      query: "Budget",
      filters: { typeFilter: "FilterSheets", person: store.personNumber("owner@alpha.test"), modified: "Last30Days" },
      now: untimed,
    }, From.owner)));
    await later(alpha, 350);
    await until(alpha, rt, Drive, (d) => d.listing.status === "Loaded" && d.searchPause.ticket === 0);
    await afterDraw(() => {
      expect(document.body.textContent).toContain("2026 Budget");
      expect(store.snapshot().files.every((f) => f.name.includes("Budget"))).toBe(true);
    });

    expect(JSON.stringify(driveScreen()?.description)).not.toContain("Budget");
    await clickByText(back.label);
    await until(alpha, rt, Drive, (d) => !d.searching);
    expect(screenRunNow(back, false, searchVisit)).toBe("ControlNotRun");
    expect(screenRunNow(openSearch, false, browseVisit)).toBe("ControlNotRun");
    expect(screenRunNow(openSearch, false, screenVisit(driveScreen(), "Press Search in Drive"))).toBe("ControlRunsNow");
  });

  it("Does not invent resumable upload progress when the server acknowledges zero bytes (spec/app/drive/index.md)", async () => {
    const { world, alpha, rt } = await openDriveWorld((w) => { w.drive.uploadReceiptOffset = 0; });
    const store = rt.runSync(DriveStore);
    const bytes = new Uint8Array(5 * 1024 * 1024 + 1);
    await rt.runPromise(store.setStagedUpload({ name: "failed.bin", mimeType: "application/octet-stream", bytes, uploadedBytes: 0, cancelled: false }));
    await rt.runPromise(Drive.use((m) => m.send({ type: "startUpload", source: "UploadLocalFile", sizeBytes: bytes.byteLength }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.uploadStatus === "UploadDone" || d.uploadStatus === "UploadFailed");
    expect(await rt.runPromise(Drive.use((m) => m.get()))).toMatchObject({ uploadStatus: "UploadFailed", uploadProgress: 0 });
    expect(world.drive.recordedRequests.filter((r) => r.path === "/uploads/chunks")).toHaveLength(1);
    expect(world.drive.files.some((f) => f.name === "failed.bin")).toBe(false);
  });

  it(`Runs multipart <=5 MiB and resumable >5 MiB uploads, >10 MiB export LRO fallback, and abuse-warning download confirmation (spec/app/drive/index.md, "Story: Create, organize, upload, download and trash files safely")`, async () => {
    const { world, alpha, rt } = await openDriveWorld((w) => {
      w.drive.exportTooLargeIds.add("doc-q4");
    });
    const store = rt.runSync(DriveStore);

    const smallBytes = new TextEncoder().encode("small upload body");
    await rt.runPromise(store.setStagedUpload({ name: "notes-upload.txt", mimeType: DRIVE_MIME_TYPES.plainText, bytes: smallBytes, uploadedBytes: 0, cancelled: false }));
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "startUpload", source: "UploadLocalFile", sizeBytes: smallBytes.byteLength }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.uploadStatus === "UploadDone" || d.uploadStatus === "UploadFailed");
    expect((await rt.runPromise(Drive.use((m) => m.get()))).uploadStatus).toBe("UploadDone");
    expect(world.drive.recordedRequests.some((r) => r.method === "POST" && r.path === "/files/upload")).toBe(true);
    expect(world.drive.files.some((f) => f.name === "notes-upload.txt")).toBe(true);

    const largeBytes = new Uint8Array(5_400_000);
    largeBytes[0] = 42;
    await rt.runPromise(store.setStagedUpload({ name: "large-video.bin", mimeType: "application/octet-stream", bytes: largeBytes, uploadedBytes: 0, cancelled: false }));
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "startUpload", source: "UploadLocalFile", sizeBytes: largeBytes.byteLength }, From.owner)));
    await until(alpha, rt, Drive, (d) => (d.uploadStatus === "UploadDone" || d.uploadStatus === "UploadFailed") && d.uploadResumable);
    expect((await rt.runPromise(Drive.use((m) => m.get()))).uploadStatus).toBe("UploadDone");
    expect(world.drive.recordedRequests.some((r) => r.method === "POST" && r.path === "/uploads/sessions")).toBe(true);
    expect(world.drive.recordedRequests.filter((r) => r.method === "POST" && r.path === "/uploads/chunks").length).toBeGreaterThanOrEqual(2);

    const docNum = store.fileNumber("doc-q4");
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "startDownload", itemId: docNum, kind: "GoogleDoc", format: "ExportPdf", sizeBytes: 12_000_000 }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.transferStatus === "ExportLimitHit");
    await afterDraw(() => expect(document.body.textContent).toContain("Export exceeds 10 MiB limit"));
    expect(driveScreen()).toBeUndefined();
    await clickDialogButton("Use long download");
    await until(alpha, rt, Drive, (d) => d.transferStatus === "TransferDone");
    expect(world.drive.recordedRequests.some((r) => r.method === "POST" && r.path === "/files/doc-q4/download")).toBe(true);

    const flaggedNum = store.fileNumber("bin-flagged");
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "startDownload", itemId: flaggedNum, kind: "BinaryFile", format: "ExportNative", sizeBytes: 4096 }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.transferStatus === "AbusePrompt");
    await afterDraw(() => expect(document.body.textContent).toContain("Download flagged file?"));
    expect(driveScreen()).toBeUndefined();
    await clickDialogButton("Download anyway");
    await until(alpha, rt, Drive, (d) => d.transferStatus === "TransferDone");
    expect(world.drive.recordedRequests.some((r) => r.method === "GET" && r.path.includes("/files/bin-flagged/content") && r.path.includes("acknowledgeAbuse=true"))).toBe(true);
  });

  const openTestViewer = async (
    rt: DriveRuntime,
    itemId: number,
    kind: "GoogleDoc" | "GoogleSheet" | "GoogleSlide" | "PdfFile" | "VideoFile" | "AudioFile" | "ImageFile" | "PlainTextFile" | "HtmlFile",
    sizeBytes: number,
  ) => {
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
      type: "openViewer",
      account: 1,
      itemId,
      kind,
      writable: true,
      offlineAvailable: false,
      sizeBytes,
      revision: 1,
    }, From.owner)));
  };

  it(`Edits Docs (with revision conflict refresh), Sheets (with 429 backoff), and Slides (notes & Present mode) (spec/app/drive/viewer.md, "Story: Edit Docs, Sheets, Slides and Plain Text with conflict safety")`, async () => {
    const { world, alpha, rt } = await openDriveWorld((w) => {
      w.drive.rateLimitOnceIds.add("sheet-budget");
    });
    const store = rt.runSync(DriveStore);

    await openTestViewer(rt, store.fileNumber("doc-q4"), "GoogleDoc", 12_000);
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleDoc");
    await afterDraw(() => expect(document.body.textContent).toContain("Executive summary for Q4 goals."));

    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "enterEdit" }, From.owner)));
    await rt.runPromise(store.setViewerDocBody("main", "Updated Q4 goals.", { insertText: { location: { index: 1 }, text: "Updated " } }));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "applyDocEdit", docAct: "DocEditText" }, From.owner)));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "saveDraft" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => v.draft.sync === "Kept" && !inFlight(v.saveAttempt));
    expect(world.drive.recordedRequests.some((r) => r.method === "POST" && r.path === "/docs/doc-q4/batch-update")).toBe(true);

    const fakeDoc = world.drive.docs.get("doc-q4");
    if (fakeDoc) fakeDoc.revisionId = "rev-remote-99";
    await rt.runPromise(store.setViewerDocBody("main", "Conflicting local edit", { insertText: { location: { index: 1 }, text: "Conflict " } }));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "applyDocEdit", docAct: "DocEditText" }, From.owner)));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "saveDraft" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => v.mode === "ConflictRefresh");
    await afterDraw(() => expect(document.body.textContent).toContain("Another edit updated this document"));

    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "resolveConflict", keepMine: false }, From.owner)));
    await until(alpha, rt, Viewer, (v) => v.mode === "Viewing" && v.draft.sync === "Kept");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "closeViewer" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => !isOpen(v));

    await openTestViewer(rt, store.fileNumber("sheet-budget"), "GoogleSheet", 8_400);
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleSheet");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "enterEdit" }, From.owner)));
    await rt.runPromise(store.setViewerSheetCell(0, 1, 1, "125000"));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "applyGridOrTextEdit" }, From.owner)));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "saveDraft" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => v.rateLimitBackoffMs > 0);
    expect((await rt.runPromise(Viewer.use((m) => m.get()))).draft.sync).toBe("Edited");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "closeViewer" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => !isOpen(v));

    const slideNum = store.fileNumber("slide-pitch");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
      type: "openViewer",
      account: 1,
      itemId: slideNum,
      kind: "GoogleSlide",
      writable: true,
      offlineAvailable: false,
      sizeBytes: 18_500,
      revision: 1,
    }, From.owner)));
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleSlide");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "selectSlide", slideIdx: 2 }, From.owner)));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "toggleSpeakerNotes" }, From.owner)));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "togglePresent" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => v.activeSlide === 2 && v.notesOpen && v.presenting);
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "closeViewer" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => !isOpen(v));
  });

  it(`Renders PDF, Video, Audio, Image (with blob URL revocation), PlainText, sandboxed sanitized HTML, and oversized fallback viewer safely (spec/app/drive/viewer.md, "Story: View PDF, media, images, text and sandboxed HTML safely")`, async () => {
    const createSpy = vi.spyOn(URL, "createObjectURL").mockImplementation(() => "blob:alpha-drive-test-1");
    const revokeSpy = vi.spyOn(URL, "revokeObjectURL").mockImplementation(() => undefined);
    try {
      const { alpha, rt } = await openDriveWorld();
      const store = rt.runSync(DriveStore);

      const openAndClose = async (fileId: string, kind: "PdfFile" | "VideoFile" | "AudioFile" | "ImageFile" | "PlainTextFile" | "HtmlFile", sizeBytes: number, assertDom: () => void) => {
        await openTestViewer(rt, store.fileNumber(fileId), kind, sizeBytes);
        await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === kind);
        await afterDraw(assertDom);
        await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "closeViewer" }, From.owner)));
        await until(alpha, rt, Viewer, (v) => !isOpen(v));
      };

      await openAndClose("pdf-handbook", "PdfFile", 42_000, () => {
        expect(document.body.textContent).toContain("Handbook.pdf");
      });

      await openAndClose("vid-demo", "VideoFile", 4_200_000, () => {
        expect(document.body.textContent).toContain("Product Demo.mp4");
        expect(createSpy).toHaveBeenCalled();
      });

      await openAndClose("aud-memo", "AudioFile", 1_200_000, () => {
        expect(document.body.textContent).toContain("Voice Memo.mp3");
      });

      const revokesBeforeImg = revokeSpy.mock.calls.length;
      await openAndClose("img-diagram", "ImageFile", 15_000, () => {
        const img = document.querySelector<HTMLImageElement>("img[src='blob:alpha-drive-test-1']");
        expect(img).not.toBeNull();
        expect(img?.src).not.toContain("Bearer");
      });
      expect(revokeSpy.mock.calls.length).toBeGreaterThan(revokesBeforeImg);

      await openAndClose("txt-notes", "PlainTextFile", 512, () => {
        expect(document.body.textContent).toContain("Alpha Drive plain text readme");
      });

      await openAndClose("html-report", "HtmlFile", 1024, () => {
        const iframe = document.querySelector<HTMLIFrameElement>("iframe");
        expect(iframe).not.toBeNull();
        expect(iframe?.getAttribute("sandbox")).toBe("");
        const docHtml = iframe?.getAttribute("srcdoc") ?? "";
        expect(docHtml).toContain("Quarterly Report");
        expect(docHtml).not.toContain("<script");
        expect(docHtml).not.toContain("__xss");
      });

      const bigId = store.fileNumber("bin-flagged");
      await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
        type: "openViewer",
        account: 1,
        itemId: bigId,
        kind: "ImageFile",
        writable: true,
        offlineAvailable: false,
        sizeBytes: 120_000_000,
        revision: 1,
      }, From.owner)));
      await until(alpha, rt, Viewer, (v) => v.loadError === "ViewerTooLarge");
      await afterDraw(() => expect(document.body.textContent).toContain("exceeds the mobile preview size limit"));
    } finally {
      createSpy.mockRestore();
      revokeSpy.mockRestore();
    }
  });

  it(`Enforces sharing, external share & public link two-step confirmations, failed revoke preservation, and access proposals (spec/app/drive/sharing.md, "Story: Share files, resolve access proposals and manage permissions safely")`, async () => {
    const { world, alpha, rt } = await openDriveWorld((w) => {
      w.drive.failRevokePermissionIds.add("perm-maya");
    });
    const store = rt.runSync(DriveStore);
    const docNum = store.fileNumber("doc-q4");

    await rt.runPromise(Effect.flatMap(Sharing, (m) => m.send({
      type: "openPanel",
      account: 1,
      grant: { read: true, write: true },
      online: true,
      itemId: docNum,
      inTrash: false,
      isSharedDrive: false,
      canShareCap: true,
      canDeleteCap: true,
      canDeleteChildrenCap: false,
      trashCount: 1,
    }, From.owner)));
    await until(alpha, rt, Sharing, (s) => s.permissionsRead.status === "Loaded");

    await rt.runPromise(store.setStagedShare({ email: "teammate@alpha.test" }));
    await rt.runPromise(Effect.flatMap(Sharing, (m) => m.send({
      type: "addInternalCollaborator",
      person: store.personNumber("teammate@alpha.test"),
      role: "RoleWriter",
      notify: true,
    }, From.owner)));
    await until(alpha, rt, Sharing, (s) => s.inFlightKind === "NoInFlight" && s.permissionsRead.status === "Loaded");
    expect(world.drive.permissions.get("doc-q4")?.some((p) => p.emailAddress === "teammate@alpha.test")).toBe(true);

    await rt.runPromise(store.setStagedShare({ email: "guest@external.org" }));
    await rt.runPromise(Effect.flatMap(Sharing, (m) => m.send({
      type: "stageExternalShare",
      person: store.personNumber("guest@external.org"),
      role: "RoleReader",
      notify: true,
    }, From.owner)));
    await until(alpha, rt, Sharing, (s) => s.pending === "ConfirmExternalShare" && s.confirmReview.showing);
    expect(world.drive.permissions.get("doc-q4")?.some((p) => p.emailAddress === "guest@external.org")).toBe(false);
    expect(driveScreen()).toBeUndefined();
    expect(document.body.textContent).toContain("guest@external.org");
    await rt.runPromise(store.setStagedShare({ email: "not-approved@external.org", message: "wrong target" }));
    await clickDialogButton("Share externally");
    await until(alpha, rt, Sharing, (s) => s.pending === "NoDanger" && s.inFlightKind === "NoInFlight" && s.permissionsRead.status === "Loaded");
    expect(world.drive.permissions.get("doc-q4")?.some((p) => p.emailAddress === "guest@external.org")).toBe(true);

    expect(world.drive.permissions.get("doc-q4")?.some((p) => p.emailAddress === "not-approved@external.org")).toBe(false);
    await rt.runPromise(store.setStagedShare({ permissionId: "perm-owner", email: "maya@alpha.test" }));
    await rt.runPromise(Effect.flatMap(Sharing, (m) => m.send({
      type: "revokeCollaborator",
      person: store.personNumber("perm-maya"),
    }, From.owner)));
    await until(alpha, rt, Sharing, (s) => s.inFlightKind === "NoInFlight" && s.permissionsRead.status === "Loaded");
    expect(world.drive.permissions.get("doc-q4")?.some((p) => p.id === "perm-maya")).toBe(true);

    await rt.runPromise(Effect.flatMap(Sharing, (m) => m.send({ type: "stagePublicLink", role: "RoleReader" }, From.owner)));
    await until(alpha, rt, Sharing, (s) => s.pending === "ConfirmPublicLink" && s.confirmReview.showing);
    await clickDialogButton("Make public");
    await until(alpha, rt, Sharing, (s) => s.generalAccess === "AnyoneWithLink" && s.inFlightKind === "NoInFlight" && s.permissionsRead.status === "Loaded");
    expect(world.drive.permissions.get("doc-q4")?.some((p) => p.type === "anyone")).toBe(true);

    await rt.runPromise(Effect.flatMap(Sharing, (m) => m.send({ type: "restrictGeneralAccess" }, From.owner)));
    await until(alpha, rt, Sharing, (s) => s.generalAccess === "Restricted" && s.inFlightKind === "NoInFlight" && s.permissionsRead.status === "Loaded");
    expect(world.drive.permissions.get("doc-q4")?.some((p) => p.type === "anyone")).toBe(false);

    const propNum = store.proposalNumber("prop-1");
    await rt.runPromise(store.setStagedShare({ proposalId: "wrong-proposal" }));
    await rt.runPromise(Effect.flatMap(Sharing, (m) => m.send({ type: "stageAcceptProposal", proposalId: propNum, role: "RoleCommenter" }, From.owner)));
    await until(alpha, rt, Sharing, (s) => s.pending === "ConfirmAcceptProposal" && s.confirmReview.showing);
    expect(driveScreen()).toBeUndefined();
    await clickDialogButton("Approve");
    await until(alpha, rt, Sharing, (s) => s.pending === "NoDanger" && s.inFlightKind === "NoInFlight" && s.permissionsRead.status === "Loaded");
    expect(world.drive.recordedRequests.some((r) => r.method === "POST" && r.path.includes("/access-proposals/prop-1/resolve"))).toBe(true);
    const member = store.snapshot().permissions.find((p) => p.emailAddress === "sam@partner.io");
    if (!member) throw new Error("Granted permission not loaded");
    expect((await rt.runPromise(Sharing.use((m) => m.get()))).collaborators).toContain(store.personNumber(member.id));
  });

  it(`Allows only confirmed pin receipts for the current owner visit and retires pending pins on clear (spec/app/drive/index.md, "Story: Browse my Google Drive")`, async () => {
    const account = { type: "accountUpdated", account: 3, signedIn: true, grant: { read: true, write: false }, online: true } as const;
    const active = BrowserModel.step(BrowserModel.initial, account, "Owner").state;
    const request = { type: "toggleOfflinePin", itemId: 17, targetKind: "GoogleDoc" } as const;
    const queued = BrowserModel.step(active, request, "Owner");
    expect(queued.out).toEqual([{ tag: "CacheOfflineItem", account: 3, visit: active.pinVisit, item: 17 }]);
    expect(queued.state.offlinePinned).toEqual([]);
    const receipt = { type: "offlinePinsRead" as const, account: 3, visit: active.pinVisit, pins: [17], cleared: false };
    expect(BrowserModel.step(active, receipt, "Agent").state.offlinePinned).toEqual([]);
    expect(BrowserModel.step(active, { ...receipt, account: 4 }, "Owner").state.offlinePinned).toEqual([]);
    const loaded = BrowserModel.step(active, receipt, "Owner").state;
    const removal = BrowserModel.step({ ...loaded, online: false }, request, "Owner");
    expect(removal.out).toEqual([{ tag: "RemoveOfflineItem", account: 3, visit: active.pinVisit, item: 17 }]);
    expect(removal.state.offlinePinned).toEqual([17]);
    const cleared = BrowserModel.step(loaded, { ...receipt, cleared: true, pins: [] }, "Owner").state;
    const restart = BrowserModel.step(loaded, { type: "restart" }, "Owner").state;
    const other = BrowserModel.step(loaded, { ...account, account: 4 }, "Owner").state;
    for (const stale of [cleared, restart, BrowserModel.step(other, account, "Owner").state]) {
      expect(BrowserModel.step(stale, receipt, "Owner").state.offlinePinned).toEqual([]);
      expect(BrowserModel.step(stale, { ...receipt, visit: stale.pinVisit }, "Owner").state.offlinePinned).toEqual([17]);
    }

    const { rt, alpha } = await openDriveWorld();
    const store = rt.runSync(DriveStore);
    const doc = store.fileNumber("doc-q4");
    const read = () => rt.runPromise(Effect.flatMap(Drive, (m) => m.get()));
    const before = await read();
    await rt.runPromise(Drive.use((m) => m.send({ ...request, itemId: doc }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.offlinePinned.includes(doc));
    expect(store.snapshot().offlineFileIds).toEqual(["doc-q4"]);
    await rt.runPromise(clearDriveCache(store.snapshot(), before.pinVisit));
    expect(store.snapshot().offlineFileIds).toEqual([]);
    expect((await read()).pinVisit).not.toBe(before.pinVisit);
    const stalePin = { ...receipt, account: before.account, visit: before.pinVisit, pins: [doc] };
    await expect(rt.runPromise(Drive.use((m) => m.send(stalePin, From.owner)))).rejects.toMatchObject({
      name: "Rejected", event: stalePin,
    });
    expect((await read()).offlinePinned).toEqual([]);
  });

  it("Preserves concurrent pins and ignores a replayed Clear after a new download (spec/app/drive/index.md)", async () => {
    const { rt } = await openDriveWorld();
    const store = rt.runSync(DriveStore);
    const doc = store.fileNumber("doc-q4");
    const sheet = store.fileNumber("sheet-budget");
    const read = () => rt.runPromise(Effect.flatMap(Drive, (m) => m.get()));
    const pin = (itemId: number, targetKind: "GoogleDoc" | "GoogleSheet") =>
      Effect.flatMap(Drive, (m) => m.send({ type: "toggleOfflinePin", itemId, targetKind }, From.owner));
    await rt.runPromise(Effect.all([pin(doc, "GoogleDoc"), pin(sheet, "GoogleSheet")], { concurrency: 2 }));
    await afterDraw(() => expect(new Set(store.snapshot().offlineFileIds)).toEqual(new Set(["doc-q4", "sheet-budget"])));
    const pinned = await read();
    expect(new Set(pinned.offlinePinned)).toEqual(new Set([doc, sheet]));
    const settings = store.snapshot();
    await rt.runPromise(clearDriveCache(settings, pinned.pinVisit));
    expect((await read()).offlinePinned).toEqual([]);
    await rt.runPromise(pin(sheet, "GoogleSheet"));
    await afterDraw(() => expect(store.snapshot().offlineFileIds).toEqual(["sheet-budget"]));
    await rt.runPromise(clearDriveCache(settings, pinned.pinVisit));
    expect((await read()).offlinePinned).toEqual([sheet]);
    await rt.runPromise(syncDriveAccounts());
    expect(store.snapshot().offlineFileIds).toEqual(["sheet-budget"]);
  });

  it("Opens an offline Workspace export in the read-only PDF viewer without consulting the network (spec/app/drive/viewer.md)", async () => {
    for (const kind of ["GoogleDoc", "GoogleSheet", "GoogleSlide", "GoogleDrawing"] as const) {
      expect(ViewerModel.viewerKindFor(kind, true, true)).toBe(kind);
      expect(ViewerModel.viewerKindFor(kind, false, true)).toBe("PdfFile");
    }
    const { world, rt, alpha } = await openDriveWorld();
    const store = rt.runSync(DriveStore);
    const itemId = store.fileNumber("doc-q4");
    const account = store.snapshot().activeAccountNum;
    await rt.runPromise(Drive.use((m) => m.send({ type: "toggleOfflinePin", itemId, targetKind: "GoogleDoc" }, From.owner)));
    await afterDraw(() => expect(store.snapshot().offlineFileIds).toContain("doc-q4"));
    await rt.runPromise(Drive.use((m) => m.send({ type: "accountUpdated", signedIn: true, account, grant: { read: true, write: true }, online: false }, From.owner)));
    const requests = world.drive.recordedRequests.length;
    expect(await rt.runPromise(openDriveTarget({ fileId: "no-such-pin" }))).toBe(false);
    expect(await rt.runPromise(openDriveTarget({ fileId: "doc-q4" }))).toBe(true);
    await until(alpha, rt, Viewer, (v) => v.content.status === "Loaded");
    const viewing = await rt.runPromise(Viewer.use((m) => m.get()));
    expect(viewing).toMatchObject({ writable: false, kind: "PdfFile", mode: "Viewing" });
    expect(store.snapshot().viewer).toMatchObject({ docBodies: {}, sheets: [], slides: [], kind: "PdfFile" });
    expect(store.snapshot().viewer?.pdfBytes?.byteLength).toBeGreaterThan(0);
    expect(world.drive.recordedRequests).toHaveLength(requests);
    await rt.runPromise(Viewer.use((m) => m.send({ type: "closeViewer" }, From.owner)));
    await rt.runPromise(Drive.use((m) => m.send({ type: "toggleOfflinePin", itemId, targetKind: "GoogleDoc" }, From.owner)));
    await until(alpha, rt, Drive, (d) => !d.offlinePinned.includes(itemId));
    await afterDraw(() => expect(store.snapshot().offlineFileIds).toEqual([]));
  });

  it("Binds Drive grants to a verified sign-in and keeps offline keys stable only for the same owner (spec/app/drive/access.md)", () => {
    const person = { id: 13, organizationId: "org:division", userId: "user", credentialId: "cred-a" };
    const session = { ...Session.initial, account: person.id, signIn: 2, authority: JSON.stringify(["org:division", "user", "cred-a"]) };
    const original = driveOwnerFor(session, person);
    expect(original?.cacheId).toBe(JSON.stringify([person.organizationId, person.userId]));
    expect(driveOwnerFor({ ...session, known: false }, person)).toBeUndefined();
    expect(driveOwnerFor(session, undefined)).toBeUndefined();
    const collision = { ...person, organizationId: "org", userId: "division:user" };
    expect(driveOwnerFor(session, collision)).toBeUndefined();
    const other = driveOwnerFor({ ...session, authority: JSON.stringify(["org", "division:user", "cred-a"]) }, collision);
    expect(other?.cacheId).toBe(JSON.stringify([collision.organizationId, collision.userId]));
    expect(other?.cacheId).not.toBe(original?.cacheId);
    const replacement = { ...person, credentialId: "cred-b" };
    expect(driveOwnerFor(session, replacement)).toBeUndefined();
    const renewed = driveOwnerFor({ ...session, signIn: 3, authority: JSON.stringify(["org:division", "user", "cred-b"]) }, replacement);
    expect(renewed?.cacheId).toBe(original?.cacheId);
    expect(renewed?.authority).not.toBe(original?.authority);
  });

  it("Retires rows on a failed grant lookup and fences stale cache clears across a return to the same connection (spec/app/drive/index.md)", async () => {
    const { world, rt } = await openDriveWorld();
    const store = rt.runSync(DriveStore);
    const { activeAccountNum, owner } = store.snapshot();
    const account = store.accountByNumber(activeAccountNum);
    const key = driveCacheKey(owner?.cacheId, account);
    const file = store.fileById("doc-q4");
    if (!key || !file || !owner) throw new Error("Missing Drive grant or fixture file");
    const capture = driveStoreFor(store, activeAccountNum);
    expect(capture?.isCurrent()).toBe(true);
    const entry = { file, contentBase64: "QUJD", mimeType: "application/pdf", cachedAt: 1 };
    expect(await rt.runPromise(saveOfflinePin(key, entry))).toBe(true);
    await rt.runPromise(syncDriveAccounts());
    const reviewed = store.snapshot();
    expect(reviewed.offlineFileIds).toEqual([file.id]);
    expect(reviewed.files.length).toBeGreaterThan(0);
    world.drive.offline = true;
    await rt.runPromise(syncDriveAccounts());
    expect(capture?.isCurrent()).toBe(false);
    expect(store.snapshot()).toMatchObject({ files: [], offlineFileIds: [], accounts: [], activeAccountNum: 0 });
    world.drive.offline = false;
    await rt.runPromise(syncDriveAccounts());
    expect(store.snapshot().offlineFileIds).toEqual([file.id]);
    const restored = await rt.runPromise(Drive.use((m) => m.get()));
    expect(restored.offlinePinned).toContain(store.fileNumber(file.id));
    await rt.runPromise(clearDriveCache(reviewed, restored.pinVisit));
    expect(await rt.runPromise(readOfflinePin(key, file.id))).toEqual(entry);
    const kv = rt.runSync(KeyValueStore.KeyValueStore);
    const remove = kv.remove;
    const blocked = vi.spyOn(kv, "remove").mockImplementation((slot) =>
      slot === `alpha/drive/offline-blob/${key}/${file.id}` ? Effect.void : remove(slot));
    try {
      await rt.runPromise(clearDriveCache(store.snapshot(), restored.pinVisit));
      expect(store.snapshot()).toMatchObject({ lastNotice: "Could not clear offline cache", offlineFileIds: [file.id] });
      const failed = await rt.runPromise(Drive.use((m) => m.get()));
      expect(failed.offlinePinned).toEqual(restored.offlinePinned);
      expect(failed.pinVisit).toBe(restored.pinVisit);
      expect(await rt.runPromise(removeOfflinePin(key, file.id))).toBe(false);
    } finally {
      blocked.mockRestore();
    }
    await rt.runPromise(clearDriveCache(store.snapshot(), restored.pinVisit));
    expect(store.snapshot()).toMatchObject({ lastNotice: "Cleared offline cache", offlineFileIds: [], offlineCacheBytes: 0 });
    expect(await rt.runPromise(readOfflinePin(key, file.id))).toBeUndefined();
    const clear = await rt.runPromise(Drive.use((m) => m.get()));
    expect(clear.offlinePinned).toEqual([]);
    expect(clear.pinVisit).toBeGreaterThan(restored.pinVisit);
  });

  it("Rejects mismatched offline payloads and preserves an unreadable index for recovery (spec/app/drive/index.md)", async () => {
    const { rt } = await openDriveWorld();
    const store = rt.runSync(DriveStore);
    const { activeAccountNum, owner } = store.snapshot();
    const key = driveCacheKey(owner?.cacheId, store.accountByNumber(activeAccountNum));
    const file = store.fileById("doc-q4");
    if (!key || !file) throw new Error("Missing scoped Drive document");
    const kv = rt.runSync(KeyValueStore.KeyValueStore);
    const index = `alpha/drive/offline-index/${key}`;
    const blob = `alpha/drive/offline-blob/${key}/other`;
    const entry = { file, contentBase64: "AA==", mimeType: "application/pdf", cachedAt: 2 };
    await rt.runPromise(kv.set(blob, JSON.stringify(entry)));
    expect(await rt.runPromise(readOfflinePin(key, "other"))).toBeUndefined();
    await rt.runPromise(kv.set(index, "{"));
    expect(await rt.runPromise(saveOfflinePin(key, entry))).toBe(false);
    const visit = await rt.runPromise(Drive.use((m) => Effect.map(m.get(), (state) => state.pinVisit)));
    await rt.runPromise(clearDriveCache(store.snapshot(), visit));
    expect(store.snapshot().lastNotice).toBe("Could not clear offline cache");
    expect(await rt.runPromise(kv.get(index))).toBe("{");
    expect(await rt.runPromise(kv.get(blob))).toBe(JSON.stringify(entry));
  });

  it(`Handles Read-Only consent upgrade, multi-account switching, and Signed-Out empty state (spec/app/drive/access.md; spec/app/drive/index.md)`, async () => {
    const { world, alpha, rt } = await openDriveWorld((w) => {
      w.drive.accounts = [readOnlyDriveAccount(), fullDriveAccount("work@alpha.test", "grant-work")];
    });

    await afterDraw(() => {
      expect(document.body.textContent).toContain("Read-only Google Drive access");
      expect(document.body.textContent).toContain("Allow editing");
    });

    await clickByText("Allow editing");
    await afterDraw(() => {
      expect(world.drive.connectCapabilities.some((caps) => caps.includes("google.drive.write"))).toBe(true);
    });

    const store = rt.runSync(DriveStore);
    const before = driveStoreFor(store, store.snapshot().activeAccountNum);
    expect(before?.isCurrent()).toBe(true);
    const previousDoc = store.fileNumber("doc-q4");
    await rt.runPromise(store.update((now) => ({ ...now, personFilterEmail: "retired@alpha.test", recentSearches: ["prior"] })));
    const workAccNum = store.accountNumber("grant-work");
    await rt.runPromise(syncDriveAccounts(workAccNum));
    await until(alpha, rt, Drive, (d) => d.account === workAccNum && d.grant.write);
    await afterDraw(() => expect(document.body.textContent).not.toContain("Read-only Google Drive access"));
    expect(before?.isCurrent()).toBe(false);
    expect(store.fileByNumber(previousDoc)).toBeUndefined();
    await rt.runPromise(syncDriveAccounts(store.accountNumber("grant-drive-ro")));
    await until(alpha, rt, Drive, (d) => d.account !== workAccNum && d.listing.status === "Loaded");
    expect(before?.isCurrent()).toBe(false);
    if (!before) throw new Error("Missing capture");
    await rt.runPromise(before.update((now) => ({ ...now, lastNotice: "late result" })));
    expect(store.snapshot().lastNotice).not.toBe("late result");
    expect(store.snapshot().recentSearches).toEqual([]);
    expect(store.snapshot().personFilterEmail).toBeNull();

    const { owner, activeAccountNum } = store.snapshot();
    const work = store.accountByNumber(workAccNum);
    const personalKey = driveCacheKey(owner?.cacheId, store.accountByNumber(activeAccountNum));
    const workKey = driveCacheKey(owner?.cacheId, work);
    const otherOwnerKey = driveCacheKey(JSON.stringify(["another-org", "another-user"]), work);
    const file = store.fileById("doc-q4");
    if (!personalKey || !workKey || !otherOwnerKey || !file) throw new Error("Missing Drive accounts or fixture file");
    const entry = { file, contentBase64: "QUJD", mimeType: "application/pdf", cachedAt: 1 };
    for (const key of [personalKey, workKey, otherOwnerKey]) {
      expect(await rt.runPromise(saveOfflinePin(key, entry))).toBe(true);
    }
    world.drive.accounts = [
      readOnlyDriveAccount(),
      { ...readOnlyDriveAccount("work@alpha.test", "grant-work"), grantedCapabilities: ["google.basic_identity"] },
    ];
    const expectOnlyWorkPinRemoved = async () => {
      await rt.runPromise(syncDriveAccounts());
      expect(store.snapshot().activeAccountNum).toBe(activeAccountNum);
      expect(await rt.runPromise(readOfflinePin(workKey, file.id))).toBeUndefined();
      expect(await rt.runPromise(readOfflinePin(personalKey, file.id))).toEqual(entry);
      expect(await rt.runPromise(readOfflinePin(otherOwnerKey, file.id))).toEqual(entry);
    };
    await expectOnlyWorkPinRemoved();
    world.drive.accounts = [readOnlyDriveAccount(), fullDriveAccount("work@alpha.test", "grant-work")];
    await rt.runPromise(syncDriveAccounts());
    expect(driveCacheKey(owner?.cacheId, store.accountByNumber(workAccNum))).toBe(workKey);
    expect(await rt.runPromise(saveOfflinePin(workKey, entry))).toBe(true);
    world.drive.accounts = [readOnlyDriveAccount()];
    await expectOnlyWorkPinRemoved();

    await closeAll();

    const signedOut = await openDriveWorld((w) => {
      w.drive.accounts = [];
    });
    await afterDraw(() => expect(document.body.textContent).toContain("Connect Google Drive"));
    await signedOut.close();
  });

  it(`Enforces Agentic approval gate, untrusted-data framing <=64 KiB, Shared Drive EmptyTrash refusal, live revocation abort, and deep linking (spec/app/drive/agent.md)`, async () => {
    const { world, alpha, rt, store } = await openDriveWithChanges();

    const readOk = await rt.runPromise(proposeDriveAgentAction({
      act: "ActReadFile",
      fileId: "txt-notes",
      summary: "Read README.txt",
    }));
    expect(readOk).toBe(true);
    await until(alpha, rt, AgentDrive, (a) => a.stage === "AgentAwaitingApproval");
    expect(driveScreen()).toBeUndefined();
    await clickDialogButton("Approve");
    await until(alpha, rt, AgentDrive, (a) => a.stage === "AgentIdle" && a.outcome === "OutcomeDone");
    const framed = store.snapshot().agentLastFramed ?? "";
    expect(framed).toContain('<untrusted_drive_data source="txt-notes">');
    expect(framed).toContain("</untrusted_drive_data>");
    expect(framed).toContain("Alpha Drive plain text readme");
    expect(framed.length).toBeLessThanOrEqual(65_536);

    const renameProposal = await rt.runPromise(proposeDriveAgentAction({
      act: "ActRenameFile",
      fileId: "txt-notes",
      fileName: "README-AGENT.txt",
      summary: "Rename README.txt to README-AGENT.txt",
    }));
    expect(renameProposal).toBe(true);
    await until(alpha, rt, AgentDrive, (a) => a.stage === "AgentAwaitingApproval");
    await afterDraw(() => expect(document.body.textContent).toContain("Rename README.txt to README-AGENT.txt"));
    expect(world.drive.files.find((f) => f.id === "txt-notes")?.name).toBe("README.txt");

    await clickDialogButton("Approve");
    await until(alpha, rt, AgentDrive, (a) => a.stage === "AgentIdle" && a.outcome === "OutcomeDone");
    expect(world.drive.files.find((f) => f.id === "txt-notes")?.name).toBe("README-AGENT.txt");

    const target = world.drive.files.find((f) => f.id === "txt-notes");
    if (!target) throw new Error("Missing test file");
    const heldName = target.name;
    Object.defineProperty(target, "name", { configurable: true, enumerable: true, get: () => heldName, set: () => undefined });
    const unverified = await rt.runPromise(proposeDriveAgentAction({
      act: "ActRenameFile",
      fileId: "txt-notes",
      fileName: "unchanged.txt",
      summary: "Rename README-AGENT.txt to unchanged.txt",
    }));
    expect(unverified).toBe(true);
    await until(alpha, rt, AgentDrive, (a) => a.stage === "AgentAwaitingApproval");
    await clickDialogButton("Approve");
    await until(alpha, rt, AgentDrive, (a) => a.stage === "AgentIdle" && a.outcome === "OutcomeUnverified");
    expect(target.name).toBe("README-AGENT.txt");
    Object.defineProperty(target, "name", { configurable: true, enumerable: true, value: heldName, writable: true });

    const refusedSharedEmpty = await rt.runPromise(proposeDriveAgentAction({
      act: "ActEmptyTrash",
      driveId: "sd-eng",
      summary: "Empty shared drive trash",
    }));
    expect(refusedSharedEmpty).toBe(false);
    await until(alpha, rt, AgentDrive, (a) => a.stage === "AgentIdle" && a.outcome === "OutcomeRefused");

    const trashProposal = await rt.runPromise(proposeDriveAgentAction({
      act: "ActTrashFile",
      fileId: "txt-notes",
      summary: "Move README-AGENT.txt to trash",
    }));
    expect(trashProposal).toBe(true);
    await until(alpha, rt, AgentDrive, (a) => a.stage === "AgentAwaitingApproval");

    await rt.runPromise(Effect.flatMap(Prefs, (m) => m.send({ type: "setShare", share: "DriveChanges", on: false, at: untimed }, From.owner)));
    await until(alpha, rt, AgentDrive, (a) => !a.driveChangesEnabled && a.stage === "AgentIdle");
    expect(world.drive.files.find((f) => f.id === "txt-notes")?.trashed).toBe(false);

    const active = store.snapshot().activeAccountNum;
    await rt.runPromise(store.update((snap) => ({ ...snap, activeAccountNum: 0 })));
    const beforeStaleLink = world.drive.recordedRequests.length;
    expect(await rt.runPromise(openDriveTarget({ fileId: "doc-q4" }))).toBe(false);
    expect(world.drive.recordedRequests).toHaveLength(beforeStaleLink);
    await rt.runPromise(store.update((snap) => ({ ...snap, activeAccountNum: active })));
    const linked = await rt.runPromise(openDriveTarget({ fileId: "doc-q4" }));
    expect(linked).toBe(true);
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleDoc");
  });

  it(`Sets privacy withholding attributes on open viewers/sharing, coalesces Docs saves with real Undo/Redo, chains Sheets UI saves, and resolves Home Activity proposals with real requestedRole (spec/app/drive/viewer.md; spec/app/drive/sharing.md)`, async () => {
    const { world, alpha, rt } = await openDriveWorld();
    const store = rt.runSync(DriveStore);

    const driveRoot = () => document.querySelector<HTMLElement>("[data-alpha-drive]");
    expect(driveRoot()?.getAttribute("data-alpha-sensitive")).toBeNull();
    expect(driveRoot()?.hasAttribute("data-screen-withheld-view")).toBe(false);

    await openTestViewer(rt, store.fileNumber("doc-q4"), "GoogleDoc", 12_000);
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.secret);
    await afterDraw(() => {
      expect(driveRoot()?.getAttribute("data-alpha-sensitive")).toBe("true");
      expect(driveRoot()?.hasAttribute("data-screen-withheld-view")).toBe(true);
      expect(driveScreen()).toBeUndefined();
    });

    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "enterEdit" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => v.mode === "Editing");
    await rt.runPromise(store.setViewerDocBody("main", "Step 1"));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "applyDocEdit", docAct: "DocEditText" }, From.owner)));
    await rt.runPromise(store.setViewerDocBody("main", "Step 2"));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "applyDocEdit", docAct: "DocEditText" }, From.owner)));
    await rt.runPromise(store.setViewerDocBody("main", "Step 3"));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "applyDocEdit", docAct: "DocEditText" }, From.owner)));

    await clickByText("Undo");
    await afterDraw(() => expect(store.snapshot().viewer?.docBodies.main).toBe("Step 2"));
    await clickByText("Redo");
    await afterDraw(() => expect(store.snapshot().viewer?.docBodies.main).toBe("Step 3"));

    const beforeSaveReqs = world.drive.recordedRequests.length;
    await clickByText("Done editing");
    await until(alpha, rt, Viewer, (v) => v.draft.sync === "Kept" && !inFlight(v.saveAttempt));
    const saveReq = world.drive.recordedRequests.slice(beforeSaveReqs).find((r) => r.method === "POST" && r.path === "/docs/doc-q4/batch-update");
    expect(saveReq).toBeDefined();
    const saveBody = saveReq?.body as { requests?: ReadonlyArray<Record<string, unknown>> } | undefined;
    const insertReqs = (saveBody?.requests ?? []).filter((r) => "insertText" in r);
    const deleteReqs = (saveBody?.requests ?? []).filter((r) => "deleteContentRange" in r);
    expect(deleteReqs.length).toBe(1);
    expect(insertReqs.length).toBe(1);

    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "closeViewer" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => !isOpen(v));
    await afterDraw(() => {
      expect(driveRoot()?.getAttribute("data-alpha-sensitive")).toBeNull();
      expect(driveRoot()?.hasAttribute("data-screen-withheld-view")).toBe(false);
    });

    await openTestViewer(rt, store.fileNumber("sheet-budget"), "GoogleSheet", 8_400);
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleSheet" && v.mode === "Viewing");
    const beforeSheetSave = world.drive.recordedRequests.length;
    await drawn(() => {
      const input = document.querySelector<HTMLInputElement>("input[aria-label='Formula bar']");
      if (!input) throw new Error("Missing formula bar input");
      const desc = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value");
      desc?.set?.call(input, "99999");
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });
    await clickByText("Confirm formula");
    await until(alpha, rt, Viewer, (v) => v.mode === "Editing" && v.draft.sync === "Kept" && !inFlight(v.saveAttempt));
    expect(world.drive.recordedRequests.slice(beforeSheetSave).some((r) => r.method === "POST" && r.path === "/sheets/sheet-budget/values/update")).toBe(true);
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "closeViewer" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => !isOpen(v));

    await clickByText("Activity");
    await until(alpha, rt, Drive, (d) => d.homeSection === "ActivitySection" && d.listing.status === "Loaded");
    await clickByText("Approve");
    await until(alpha, rt, Sharing, (s) => s.pending === "ConfirmAcceptProposal" && s.confirmReview.showing && s.secret);
    await afterDraw(() => expect(driveRoot()?.getAttribute("data-alpha-sensitive")).toBe("true"));
    await clickDialogButton("Approve");
    await until(alpha, rt, Sharing, (s) => s.pending === "NoDanger" && s.inFlightKind === "NoInFlight");
    const resolveReq = world.drive.recordedRequests.find((r) => r.method === "POST" && r.path.includes("/access-proposals/prop-1/resolve"));
    expect((resolveReq?.body as { role?: string } | undefined)?.role).toBe("commenter");
  });

  it(`Verifies canonical agent approval digest, fails closed on missing share email, truncates multi-byte UTF-8 safely, and enforces decoded viewer byte caps (spec/app/drive/agent.md; spec/app/drive/viewer.md)`, async () => {
    const { world, alpha, rt, store } = await openDriveWithChanges((w) => {
      w.drive.contents.set("txt-notes", {
        mimeType: DRIVE_MIME_TYPES.plainText,
        bytes: new TextEncoder().encode("x".repeat(2_200_000)),
      });
    });

    const validDigest = canonicalDriveApprovalDigest({
      operation: "ActShareFile",
      fileId: "doc-q4",
      targetLabel: "partner@external.org",
      role: "reader",
      publicBadge: false,
      externalRecipient: true,
      driveId: "",
      range: "",
    });
    expect(validDigest).toHaveLength(64);

    const rejectedMismatch = await rt.runPromise(proposeDriveAgentAction({
      act: "ActShareFile",
      fileId: "doc-q4",
      email: "partner@external.org",
      role: "reader",
      summary: "Share Q4 Strategy Plan",
    }, { approvalDigest: "0".repeat(64) }));
    expect(rejectedMismatch).toBe(false);

    const missingEmailShare = await rt.runPromise(proposeDriveAgentAction({
      act: "ActShareFile",
      fileId: "doc-q4",
      role: "reader",
      summary: "Share without recipient",
    }));
    expect(missingEmailShare).toBe(false);
    await until(alpha, rt, AgentDrive, (a) => a.stage === "AgentIdle" && a.outcome === "OutcomeRefused" && !a.card.showing);
    const incompleteAgent = await rt.runPromise(Effect.flatMap(AgentDrive, (m) => m.get()));
    expect(canApproveAction(incompleteAgent, "Owner")).toBe(false);
    expect(world.drive.permissions.get("doc-q4")?.some((p) => p.emailAddress === "collaborator@example.com")).toBe(false);

    for (const act of ["ActEditDoc", "ActEditSlide", "ActUpdatePermission", "ActMoveFile"] as const) {
      expect(await rt.runPromise(proposeDriveAgentAction({ act, fileId: "doc-q4", summary: "Incomplete change" }))).toBe(false);
      await until(alpha, rt, AgentDrive, (a) => a.act === act && a.stage === "AgentIdle" && a.outcome === "OutcomeRefused" && !a.card.showing);
      expect(canApproveAction(await rt.runPromise(Effect.flatMap(AgentDrive, (m) => m.get())), "Owner")).toBe(false);
    }

    expect(await rt.runPromise(proposeDriveAgentAction({
      act: "ActShareFile", fileId: "doc-q4", email: "partner@external.org", role: "reader", summary: "Share Q4 Strategy Plan",
    }))).toBe(true);
    await until(alpha, rt, AgentDrive, (a) => a.card.showing && canApproveAction(a, "Owner"));
    await rt.runPromise(Effect.flatMap(AgentDrive, (m) => m.send({ type: "declineAction" }, From.owner)));
    await until(alpha, rt, AgentDrive, (a) => a.stage === "AgentIdle" && a.outcome === "OutcomeDeclined");
    expect(world.drive.permissions.get("doc-q4")?.some((p) => p.emailAddress === "partner@external.org")).toBe(false);

    const emojiPayload = "🚀日本語".repeat(50);
    const framed = frameUntrustedDriveData("emoji-doc", emojiPayload, 120);
    expect(framed.bytes).toBeLessThanOrEqual(120);
    expect(framed.framed).not.toContain("\uFFFD");

    const txtNum = store.fileNumber("txt-notes");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
      type: "openViewer",
      account: 1,
      itemId: txtNum,
      kind: "PlainTextFile",
      writable: true,
      offlineAvailable: false,
      sizeBytes: 10,
      revision: 1,
    }, From.owner)));
    await until(alpha, rt, Viewer, (v) => v.loadError === "ViewerTooLarge");
  });

  it("shows top-level Back to Home in integrated launcher Drive and hides it in standalone Drive", async () => {
    const world = scene();
    world.drive.accounts = [fullDriveAccount()];
    const { alpha } = await open(world, driveMounts);
    await until(alpha, home.runtime(alpha), Home, (h) => h.tiles.load.status === "Loaded");
    await press("Drive");
    const rt = driveArea.runtime(alpha);
    await until(alpha, rt, Drive, (d) => d.account === 1 && d.listing.status === "Loaded");

    const backBtn = document.querySelector<HTMLButtonElement>('[data-alpha-drive] header button[aria-label="Back"]');
    expect(backBtn).not.toBeNull();
    await press("Back");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);

    await closeAll();
    const standaloneWorld = scene();
    standaloneWorld.drive.accounts = [fullDriveAccount()];
    const standalone = await openOver(fakeWorld(standaloneWorld), only("view:Drive"), {
      world: standaloneWorld,
      surface: { mode: "app", view: "Drive" },
    });
    const standaloneRt = driveArea.runtime(standalone.alpha);
    await until(standalone.alpha, standaloneRt, Drive, (d) => d.account === 1 && d.listing.status === "Loaded");
    expect(document.querySelector('[data-alpha-drive] header button[aria-label="Back"]')).toBeNull();
  });

  it(`Offers direct Allow Drive access and Check accounts in disconnected states, interactive lower-right Edit FAB in Docs, and clear top-left Back button in Sheets (spec/app/drive/index.md, "Story: Browse my Google Drive"; spec/app/drive/viewer.md, "Story: Edit Docs, Sheets, Slides and Plain Text with conflict safety")`, async () => {
    const { world, alpha, rt } = await openDriveWorld((w) => {
      w.drive.accounts = [];
    });
    await afterDraw(() => {
      expect(document.body.textContent).toContain("Connect Google Drive");
      expect(document.body.textContent).toContain("Open Settings");
      expect(document.body.textContent).toContain("Check accounts");
    });

    world.drive.accounts = [{
      configured: true,
      connected: true,
      reason: "connected",
      identity: { email: "nodrive@alpha.test", name: "NoDrive" },
      grantedCapabilities: ["google.basic_identity"],
      connectionId: "grant-nodrive-1",
    }];
    await clickByText("Check accounts");
    await afterDraw(() => {
      expect(document.body.textContent).toContain("Allow Google Drive access");
      expect(document.body.textContent).toContain("Allow Drive access");
      expect(document.body.textContent).toContain("Check accounts");
    });
    const beforeReadConsent = world.drive.connectCapabilities.length;
    await clickByText("Allow Drive access");
    await afterDraw(() => {
      expect(world.drive.connectCapabilities.slice(beforeReadConsent).some((caps) => caps.includes("google.drive.read"))).toBe(true);
    });

    world.drive.accounts = [readOnlyDriveAccount()];
    await clickByText("Check accounts");
    await until(alpha, rt, Drive, (d) => d.grant.read && !d.grant.write && d.listing.status === "Loaded");
    const store = rt.runSync(DriveStore);
    const docNum = store.fileNumber("doc-q4");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
      type: "openViewer",
      account: store.snapshot().activeAccountNum,
      itemId: docNum,
      kind: "GoogleDoc",
      writable: false,
      offlineAvailable: false,
      sizeBytes: 12_000,
      revision: 1,
    }, From.owner)));
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleDoc");
    await afterDraw(() => {
      expect(document.querySelector('button[aria-label="Edit document"]')).toBeNull();
      expect(document.querySelector('button[aria-label="Allow editing"]')).not.toBeNull();
    });
    const beforeWriteUpgrade = world.drive.connectCapabilities.length;
    await clickByText("Allow editing");
    await afterDraw(() => {
      expect(world.drive.connectCapabilities.slice(beforeWriteUpgrade).some((caps) => caps.includes("google.drive.write"))).toBe(true);
    });
    await clickByText("Back");
    await until(alpha, rt, Viewer, (v) => !isOpen(v));

    world.drive.accounts = [fullDriveAccount()];
    await rt.runPromise(syncDriveAccounts());
    await until(alpha, rt, Drive, (d) => d.grant.read && d.grant.write && d.listing.status === "Loaded");
    const docNumFull = store.fileNumber("doc-q4");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
      type: "openViewer",
      account: store.snapshot().activeAccountNum,
      itemId: docNumFull,
      kind: "GoogleDoc",
      writable: true,
      offlineAvailable: false,
      sizeBytes: 12_000,
      revision: 1,
    }, From.owner)));
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleDoc" && v.mode === "Viewing");
    await clickByText("Edit document");
    await until(alpha, rt, Viewer, (v) => v.mode === "Editing");
    await afterDraw(() => {
      const textarea = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Document body"]');
      expect(textarea).not.toBeNull();
      expect(document.activeElement).toBe(textarea);
    });
    await drawn(() => {
      const textarea = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Document body"]');
      if (!textarea) throw new Error("Missing document textarea");
      const desc = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value");
      desc?.set?.call(textarea, "Edited via lower-right FAB");
      textarea.dispatchEvent(new Event("input", { bubbles: true }));
    });
    await clickByText("Done editing");
    await until(alpha, rt, Viewer, (v) => v.mode === "Viewing" && v.draft.sync === "Kept" && !inFlight(v.saveAttempt));
    await clickByText("Back");
    await until(alpha, rt, Viewer, (v) => !isOpen(v));

    const sheetNum = store.fileNumber("sheet-budget");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
      type: "openViewer",
      account: store.snapshot().activeAccountNum,
      itemId: sheetNum,
      kind: "GoogleSheet",
      writable: true,
      offlineAvailable: false,
      sizeBytes: 8_400,
      revision: 1,
    }, From.owner)));
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleSheet");
    await afterDraw(() => {
      const header = document.querySelector('[data-alpha-covers-assistant] header');
      expect(header?.querySelector('button[aria-label="Back"]')).not.toBeNull();
      expect(header?.querySelector('button[aria-label="Done"]')).toBeNull();
    });
    await drawn(() => {
      const input = document.querySelector<HTMLInputElement>("input[aria-label='Formula bar']");
      if (!input) throw new Error("Missing formula bar input");
      const desc = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value");
      desc?.set?.call(input, "42000");
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });
    await clickByText("Confirm formula");
    await until(alpha, rt, Viewer, (v) => v.mode === "Editing" && v.draft.sync === "Kept" && !inFlight(v.saveAttempt));
    await afterDraw(() => {
      const header = document.querySelector('[data-alpha-covers-assistant] header');
      expect(header?.querySelector('button[aria-label="Back"]')).not.toBeNull();
      expect(header?.querySelector('[role="status"]')?.textContent).toContain("Saved");
    });
    await clickByText("Back");
    await until(alpha, rt, Viewer, (v) => !isOpen(v));
  });

  it("classifies CloudRefused(not-listed) as DriveProtocolFailed, falls back to Drive export for Google Docs/Sheets without false-offline errors, and shows a spinner while listing loads", async () => {
    const refusedClient = cloudDriveClient({
      fetch: () => Promise.reject(new TypeError("the cloud request failed", { cause: new CloudRefused({ method: "GET", failure: "not-listed" }) })),
    } as unknown as Parameters<typeof cloudDriveClient>[0]);
    const failure = await Effect.runPromise(Effect.flip(refusedClient.getDoc("doc-q4", {})));
    expect(failure).toBeInstanceOf(DriveProtocolFailed);
    expect((failure as DriveProtocolFailed).status).toBe(501);

    expect(parseCsvToDisplayCells('Item,"Notes, Q4"\r\n"Alpha ""One""",42')).toEqual([
      ["Item", "Notes, Q4", "", "", ""],
      ['Alpha "One"', "42", "", "", ""],
      ...Array.from({ length: 6 }, () => ["", "", "", "", ""]),
    ]);

    const hugeCsv = `${Array.from({ length: 120 }, (_, i) => `c${i}`).join(",")}\n${"x".repeat(5_000)}`;
    const bounded = parseCsvToDisplayCells(hugeCsv);
    expect(bounded[0]).toHaveLength(50);
    expect(bounded[0]?.[49]).toBe("c49");
    expect(bounded[1]?.[0]).toHaveLength(2_000);

    const { world, alpha, rt } = await openDriveWorld((w) => {
      w.drive.accounts = [readOnlyDriveAccount()];
      w.drive.docs.delete("doc-q4");
      w.drive.sheets.delete("sheet-budget");
    });
    const store = rt.runSync(DriveStore);
    const viewer = rt.runSync(Viewer);

    for (const [fileId, kind, sizeBytes, expectedText] of [
      ["doc-q4", "GoogleDoc", 31_130, "exported:doc-q4:text/plain"],
      ["sheet-budget", "GoogleSheet", 4_096, "exported:sheet-budget:text/csv"],
    ] as const) {
      await rt.runPromise(viewer.send({
        type: "openViewer",
        account: 1,
        itemId: store.fileNumber(fileId),
        kind,
        writable: false,
        offlineAvailable: false,
        sizeBytes,
        revision: 1,
      }, From.owner));
      await until(alpha, rt, Viewer, (v) => v.content.status === "Loaded");
      await afterDraw(() => {
        expect(document.body.textContent).toContain(expectedText);
        expect(document.body.textContent).not.toContain("You are offline");
      });
      await rt.runPromise(viewer.send({ type: "closeViewer" }, From.owner));
    }
    expect(world.drive.recordedRequests.some((r) => r.method === "GET" && r.path.startsWith("/files/doc-q4/export"))).toBe(true);

    let releaseList!: () => void;
    world.drive.listGate = new Promise<void>((resolve) => { releaseList = resolve; });
    await rt.runPromise(store.update((s) => ({ ...s, files: [] })));
    await rt.runPromise(Drive.use((m) => m.send({ type: "selectTab", tab: "StarredTab" }, From.owner)));
    await afterDraw(() => {
      expect(document.querySelector('[data-alpha-drive] [role="status"][aria-label="Loading files"]')).not.toBeNull();
      expect(document.body.textContent).not.toContain("No files here");
    });
    world.drive.listGate = undefined;
    releaseList();
    await until(alpha, rt, Drive, (d) => d.listing.status === "Loaded");
  });

  it(`Keeps loaded Drive editors and offline-pinned viewers mounted with non-destructive notices on save failure or offline transition (spec/app/drive/viewer.md, "Story: Edit Docs, Sheets, Slides and Plain Text with conflict safety")`, async () => {
    const { world, alpha, rt } = await openDriveWorld();
    const store = rt.runSync(DriveStore);

    const docNum = store.fileNumber("doc-q4");
    await openTestViewer(rt, docNum, "GoogleDoc", 12_000);
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleDoc");

    await clickByText("Edit document");
    await until(alpha, rt, Viewer, (v) => v.mode === "Editing");
    await drawn(() => {
      const textarea = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Document body"]');
      if (!textarea) throw new Error("Missing document textarea");
      const desc = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value");
      desc?.set?.call(textarea, "Unsaved draft before failure");
      textarea.dispatchEvent(new Event("input", { bubbles: true }));
    });
    await until(alpha, rt, Viewer, (v) => v.draft.sync === "Edited");

    const savedDoc = world.drive.docs.get("doc-q4");
    world.drive.docs.delete("doc-q4");
    await clickByText("Done editing");
    await until(alpha, rt, Viewer, (v) => v.loadError === "ViewerFailed" && !inFlight(v.saveAttempt));
    await afterDraw(() => {
      const textarea = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Document body"]');
      expect(textarea).not.toBeNull();
      expect(textarea?.value).toBe("Unsaved draft before failure");
      expect(document.body.textContent).toContain("Could not save changes");
      expect(document.body.textContent).not.toContain("Unable to load preview right now");
    });

    if (savedDoc) world.drive.docs.set("doc-q4", savedDoc);
    await clickByText("Done editing");
    await until(alpha, rt, Viewer, (v) => v.mode === "Viewing" && v.loadError === "ViewerOk" && !inFlight(v.saveAttempt));
    await clickByText("Back");
    await until(alpha, rt, Viewer, (v) => !isOpen(v));

    const txtNum = store.fileNumber("txt-notes");
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "toggleOfflinePin", itemId: txtNum, targetKind: "PlainTextFile" }, From.owner)));
    await afterDraw(() => expect(store.snapshot().offlineFileIds).toContain("txt-notes"));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
      type: "openViewer",
      account: store.snapshot().activeAccountNum,
      itemId: txtNum,
      kind: "PlainTextFile",
      writable: true,
      offlineAvailable: true,
      sizeBytes: 512,
      revision: 1,
    }, From.owner)));
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "PlainTextFile");
    await afterDraw(() => expect(document.body.textContent).toContain("Alpha Drive plain text readme"));

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({
      type: "accountUpdated",
      signedIn: true,
      account: store.snapshot().activeAccountNum,
      grant: { read: true, write: true },
      online: false,
    }, From.owner)));
    await until(alpha, rt, Viewer, (v) => v.loadError === "ViewerOffline");
    await afterDraw(() => {
      expect(document.body.textContent).toContain("Alpha Drive plain text readme");
      expect(document.body.textContent).toContain("Viewing saved offline copy");
      expect(document.body.textContent).not.toContain("not pinned for offline access");
    });
  });

  it(`Prevents read-only Sheets and Slides from mutating DriveStore and hides Edit FAB when a writable Doc loads via export fallback (spec/app/drive/viewer.md, "Story: Edit Docs, Sheets, Slides and Plain Text with conflict safety")`, async () => {
    const { world, alpha, rt } = await openDriveWorld((w) => {
      w.drive.accounts = [readOnlyDriveAccount()];
    });
    const store = rt.runSync(DriveStore);

    const sheetNum = store.fileNumber("sheet-budget");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
      type: "openViewer",
      account: store.snapshot().activeAccountNum,
      itemId: sheetNum,
      kind: "GoogleSheet",
      writable: false,
      offlineAvailable: false,
      sizeBytes: 8_400,
      revision: 1,
    }, From.owner)));
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleSheet");
    const cellBefore = store.snapshot().viewer?.sheets[0]?.displayCells[0]?.[0];
    const tabsBefore = store.snapshot().viewer?.sheets.length;

    await drawn(() => {
      const input = document.querySelector<HTMLInputElement>("input[aria-label='Formula bar']");
      if (!input) throw new Error("Missing formula bar input");
      const desc = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value");
      desc?.set?.call(input, "MUTATED_RO");
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });
    await clickByText("Confirm formula");
    await clickByText("Add sheet");
    await afterDraw(() => {
      expect(store.snapshot().viewer?.sheets[0]?.displayCells[0]?.[0]).toBe(cellBefore);
      expect(store.snapshot().viewer?.sheets.length).toBe(tabsBefore);
      expect(store.snapshot().viewer?.sheetPendingRequests).toEqual([]);
    });
    await clickByText("Back");
    await until(alpha, rt, Viewer, (v) => !isOpen(v));

    const slideNum = store.fileNumber("slide-pitch");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
      type: "openViewer",
      account: store.snapshot().activeAccountNum,
      itemId: slideNum,
      kind: "GoogleSlide",
      writable: false,
      offlineAvailable: false,
      sizeBytes: 18_500,
      revision: 1,
    }, From.owner)));
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleSlide");
    const slideTitleBefore = store.snapshot().viewer?.slides[0]?.title;
    const slidesBefore = store.snapshot().viewer?.slides.length;

    await drawn(() => {
      const input = document.querySelector<HTMLInputElement>("input[aria-label='Slide title']");
      if (!input) throw new Error("Missing slide title input");
      const desc = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value");
      desc?.set?.call(input, "MUTATED_SLIDE_RO");
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });
    await afterDraw(() => {
      expect(store.snapshot().viewer?.slides[0]?.title).toBe(slideTitleBefore);
      expect(store.snapshot().viewer?.slides.length).toBe(slidesBefore);
      expect(store.snapshot().viewer?.slidePendingRequests).toEqual([]);
    });
    await clickByText("Back");
    await until(alpha, rt, Viewer, (v) => !isOpen(v));

    world.drive.accounts = [fullDriveAccount()];
    world.drive.docs.delete("doc-q4");
    await rt.runPromise(syncDriveAccounts());
    await until(alpha, rt, Drive, (d) => d.grant.read && d.grant.write && d.listing.status === "Loaded");

    const docNum = store.fileNumber("doc-q4");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
      type: "openViewer",
      account: store.snapshot().activeAccountNum,
      itemId: docNum,
      kind: "GoogleDoc",
      writable: true,
      offlineAvailable: false,
      sizeBytes: 12_000,
      revision: 1,
    }, From.owner)));
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleDoc");
    await afterDraw(() => {
      expect(store.snapshot().viewer?.doc).toBeUndefined();
      expect(document.body.textContent).toContain("exported:doc-q4:text/plain");
      expect(document.querySelector('button[aria-label="Edit document"]')).toBeNull();
      expect(document.querySelector('button[aria-label="Allow editing"]')).toBeNull();
    });
  });
});
