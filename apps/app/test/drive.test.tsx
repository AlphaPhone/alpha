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
import { choose, closeAll, drawn, fill, hardware, later, only, open, openOver, press, typeInto, underAct, until } from "./alpha.tsx";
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

async function pinPlainTextOffline(rt: DriveRuntime) {
  const store = rt.runSync(DriveStore);
  const txtNum = store.fileNumber("txt-notes");
  await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "toggleOfflinePin", itemId: txtNum, targetKind: "PlainTextFile" }, From.owner)));
  await afterDraw(() => expect(store.snapshot().offlineFileIds).toContain("txt-notes"));
  return txtNum;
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
    const { world, alpha, rt } = await openDriveWorld((w) => {
      const projects = w.drive.files.find((f) => f.id === "folder-projects");
      if (!projects) throw new Error("Missing Projects folder");
      w.drive.files.push(
        { ...projects, id: "folder-plans", name: "Plans", parents: ["folder-projects"], starred: false },
        { ...projects, id: "folder-drafts", name: "Drafts", parents: ["folder-plans"], starred: false },
      );
      const budget = w.drive.files.find((f) => f.id === "sheet-budget");
      if (!budget) throw new Error("Missing Budget sheet");
      Object.assign(budget, { modifiedTime: "2026-10-01T12:00:00Z", modifiedByMeTime: "2026-10-01T12:00:00Z", viewedByMeTime: "2026-10-01T12:00:00Z" });
    });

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

    const folderPath = () => [...document.querySelectorAll("nav[aria-label='Folder path'] button")].map((crumb) => crumb.textContent);
    const inFolders = (depth: number) => until(alpha, rt, Drive, (d) => d.folderStack.length === depth && d.listing.status === "Loaded");
    await clickByText("Plans");
    await inFolders(2);
    await clickByText("Drafts");
    await inFolders(3);
    await afterDraw(() => expect(folderPath()).toEqual(["My Drive", "Projects", "Plans", "Drafts"]));
    await clickByText("Projects");
    await inFolders(1);
    await afterDraw(() => {
      expect(folderPath()).toEqual(["My Drive", "Projects"]);
      expect(document.body.textContent).toContain("Handbook.pdf");
    });

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "selectDrawerView", view: "RecentView" }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.drawerView === "RecentView" && d.listing.status === "Loaded");
    await clickByText("Back");
    await until(alpha, rt, Drive, (d) => d.drawerView === "NoDrawerView" && d.listing.status === "Loaded");
    await press("Search in Drive", "openSearch");
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "updateSearch", query: "Plans", filters: BrowserModel.defaultFilters, now: untimed }, From.owner)));
    await later(alpha, 350);
    await until(alpha, rt, Drive, (d) => d.listing.status === "Loaded" && d.searchPause.ticket === 0);
    await clickByText("Plans", document.querySelector("[role=search]")?.parentElement ?? document);
    await inFolders(1);
    await afterDraw(() => expect(folderPath()).toEqual(["My Drive", "Plans"]));

    world.drive.offline = true;
    await clickByText("My Drive");
    await until(alpha, rt, Drive, (d) => d.folderStack.length === 0 && d.listing.status === "Failed");
    await afterDraw(() => {
      expect(document.body.textContent).toContain("Files didn’t load");
      expect(document.body.textContent).not.toContain("Drafts");
    });
    world.drive.offline = false;
    await clickByText("Try again");
    await inFolders(0);
    await afterDraw(() => expect(document.body.textContent).toContain("2026 Budget"));

    await clickByText("Shared drives");
    await until(alpha, rt, Drive, (d) => d.filesRoot === "SharedDrivesRoot" && d.listing.status === "Loaded");
    await afterDraw(() => expect(document.body.textContent).toContain("Engineering Team"));

    await clickByText("Home");
    await until(alpha, rt, Drive, (d) => d.tab === "HomeTab" && d.listing.status === "Loaded");
    await clickByText("Projects");
    await inFolders(1);
    await afterDraw(() => {
      expect(folderPath()).toEqual(["My Drive", "Projects"]);
      expect(document.body.textContent).toContain("Handbook.pdf");
    });

    await clickByText("My Drive");
    await until(alpha, rt, Drive, (d) => d.filesRoot === "MyDriveRoot" && d.listing.status === "Loaded");

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "setSort", key: "SortName" }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.sortKey === "SortName" && d.listing.status === "Loaded");
    // spec/app/drive/index.md, "The owner sorts by any of the five official Drive sort keys, toggles direction and switches between list and grid views"
    for (const [key, field] of [["SortModified", "modifiedTime"], ["SortModifiedByMe", "modifiedByMeTime"], ["SortOpenedByMe", "viewedByMeTime"], ["SortStorageUsed", "quotaBytesUsed"]] as const) {
      for (const sortDir of ["Desc", "Asc"]) {
        await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "setSort", key }, From.owner)));
        await until(alpha, rt, Drive, (d) => d.sortKey === key && d.sortDir === sortDir && d.listing.status === "Loaded");
        const shown = store.snapshot().files.map((file) => file[field] ?? "");
        const least = shown.reduce((a, b) => (b < a ? b : a));
        expect(new Set(shown).size).toBeGreaterThan(1);
        expect(shown.at(sortDir === "Asc" ? 0 : -1)).toBe(least);
      }
    }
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
    await choose("More selection options", "Download");
    await clickDialogButton("PDF Document (.pdf)");
    await until(alpha, rt, Drive, (d) => d.transferStatus === "TransferDone");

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

    const txtNum = await pinPlainTextOffline(rt);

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
    world.drive.refuseOnceIds.add("img-diagram");
    await later(alpha, 5_500);
    await waitState("trashRefused", getD, (d) => d.trashAttempt.outcome === "Refused");
    expect(world.drive.files.find((f) => f.id === "img-diagram")?.trashed).toBe(false);
    await afterDraw(() => clickByText("Retry"));
    await waitState("trashHeld3", getD, (d) => d.trashUndo.holding === "Held");
    await later(alpha, 5_500);
    await waitState("trashReleased", getD, (d) => d.trashUndo.holding === "Released" && !inFlight(d.trashAttempt));
    expect(world.drive.files.find((f) => f.id === "img-diagram")?.trashed).toBe(true);

    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "selectDrawerView", view: "TrashView" }, From.owner)));
    await waitState("TrashView", getD, (d) => d.drawerView === "TrashView" && d.listing.status === "Loaded");
    await afterDraw(() => {
      expect(document.body.textContent).toContain("Old Draft");
      expect(document.body.textContent).not.toMatch(/Deletes forever in \d+ days/u);
    });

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
    const { world, alpha, rt } = await openDriveWorld();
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

    await rt.runPromise(store.update((now) => ({ ...now, files: now.files.map((f) => ({ ...f, modifiedTime: "2023-05-01T10:00:00Z" })) })));
    await press("Search in Drive", "openSearch");
    await clickByText("Modified");
    await afterDraw(() => expect(document.body.textContent).toContain(`Last year (${new Date(world.now).getFullYear() - 1})`));
    await clickDialogButton("Close Modified filter");
    const personFiltered = () => document.querySelector("[aria-label='Clear people filter']") !== null;
    await clickByText("People");
    await clickByText("Alex Owner");
    await afterDraw(() => expect(personFiltered()).toBe(true));
    await clickByText(back.label);
    await until(alpha, rt, Drive, (d) => !d.searching);
    await press("Search in Drive", "openSearch");
    await until(alpha, rt, Drive, (d) => d.searching);
    await afterDraw(() => expect(document.querySelector("[role=search]")).not.toBeNull());
    expect(personFiltered()).toBe(false);

    const [plan, picture, report] = ["doc-q4", "img-diagram", "html-report"].map((id) => world.drive.files.find((f) => f.id === id));
    if (!plan || !picture || !report) throw new Error("Missing seeded files");
    world.drive.files.unshift(...Array.from({ length: 60 }, (_, n) => ({ ...plan, id: `filler-${n}`, name: `Filler ${n}` })));
    const found = async () => {
      await later(alpha, 350);
      await until(alpha, rt, Drive, (d) => d.listing.status === "Loaded" && d.searchPause.ticket === 0);
      return store.snapshot().files.map((f) => f.id);
    };
    await clickByText("Type");
    await clickByText("Photos & images");
    expect(await found()).toEqual(["img-diagram"]);
    await clickByText("Clear type filter");

    vi.stubEnv("TZ", "America/Los_Angeles");
    try {
      picture.modifiedTime = "2026-06-06T02:00:00Z";
      report.modifiedTime = "2026-06-05T02:00:00Z";
      await clickByText("Modified");
      await fill("Start date", "2026-06-05");
      await fill("End date", "2026-06-05");
      await clickByText("Apply range");
      expect(await found()).toEqual(["img-diagram"]);
    } finally {
      vi.unstubAllEnvs();
    }
    await clickByText("Clear modified filter");

    await fill("Search in Drive", "Filler");
    expect(await found()).toHaveLength(50);
    await clickByText("Load more");
    await until(alpha, rt, Drive, (d) => d.pageCursor === 1 && d.listing.status === "Loaded");
    expect(store.snapshot().files).toHaveLength(60);
  });

  it(`Keeps a comment, reply or description that Drive refused, resolves comments through replies, and offers Rename only where it is allowed (spec/app/drive/viewer.md, "Story: Edit Docs, Sheets, Slides and Plain Text with conflict safety"; spec/app/drive/index.md, "Remote file mutations require write consent, enforce file-kind rules and valid write roots, and include shortcuts")`, async () => {
    const { world, alpha, rt } = await openDriveWorld();
    const store = rt.runSync(DriveStore);
    const noticed = (notice: string) => afterDraw(() => expect(store.snapshot().lastNotice).toBe(notice));
    const field = (label: string) => document.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`)?.value;
    const titleControl = (title = "Q4 Strategy Plan") => [...document.querySelectorAll<HTMLButtonElement>("header button")].find((el) => el.textContent === title);

    await press("Search in Drive", "openSearch");
    await openTestViewer(rt, store.fileNumber("doc-q4"), "GoogleDoc", 12_000, { account: store.snapshot().activeAccountNum });
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded");
    await afterDraw(() => expect(titleControl()?.disabled).toBe(true));
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "closeSearch" }, From.owner)));
    await afterDraw(() => expect(titleControl()?.disabled).toBe(false));

    for (const [before, after] of [["Q4 Strategy Plan", "Board Plan"], ["Board Plan", "Q4 Strategy Plan"]]) {
      await drawn(() => titleControl(before)?.click());
      expect(field("Name")).toBe(before);
      await fill("Name", after);
      await clickDialogButton("Rename");
      await afterDraw(() => expect(titleControl(after)?.disabled).toBe(false));
    }

    world.drive.refuseOnceIds.add("doc-q4");
    await drawn(() => titleControl()?.click());
    await fill("Name", "Final Plan");
    await clickDialogButton("Rename");
    await noticed('Could not rename "Q4 Strategy Plan"');
    expect(titleControl()?.disabled).toBe(false);
    await clickByText("Retry");
    await afterDraw(() => expect(titleControl("Final Plan")?.disabled).toBe(false));
    expect(world.drive.files.find((f) => f.id === "doc-q4")?.name).toBe("Final Plan");
    await drawn(() => titleControl("Final Plan")?.click());
    await fill("Name", "Q4 Strategy Plan");
    await clickDialogButton("Rename");
    await afterDraw(() => expect(titleControl()?.disabled).toBe(false));

    world.drive.unansweredCopyIds.add("doc-q4");
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "beginMutation", kind: "CopyItem", target: store.fileNumber("doc-q4"), targetKind: "GoogleDoc", dest: 0 }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.mutation.outcome === "Unknown");
    await afterDraw(() => expect(document.body.textContent).toContain("Google Drive did not answer"));
    expect([...document.querySelectorAll("button")].some((el) => el.textContent === "Retry")).toBe(false);

    // spec/app/drive/sharing.md, "Story: Share files, resolve access proposals and manage permissions safely"
    await clickByText("Share");
    await afterDraw(() => expect(document.body.textContent).toContain("maya@alpha.test"));
    await hardware("back");
    await afterDraw(() => expect(document.body.textContent).not.toContain("maya@alpha.test"));

    await clickByText("Comments (1)");
    world.drive.offline = true;
    await fill("Add a comment", "Ship on Friday");
    await clickByText("Post");
    await noticed("Could not send comment");
    await fill("Reply to Maya Lin", "Confirmed");
    await clickByText("Reply");
    await noticed("Could not send reply");
    expect([field("Add a comment"), field("Reply to Maya Lin")]).toEqual(["Ship on Friday", "Confirmed"]);
    world.drive.offline = false;
    await clickByText("Resolve");
    await afterDraw(() => expect(store.snapshot().viewer?.comments[0]?.resolved).toBe(true));
    expect(world.drive.comments.get("doc-q4")?.[0]?.resolved).toBe(true);
    await clickByText("Reopen");
    await afterDraw(() => expect(world.drive.comments.get("doc-q4")?.[0]?.resolved).toBe(false));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "closeViewer" }, From.owner)));

    await clickByText("More actions for Q4 Strategy Plan");
    await clickByText("Details & activity");
    const description = () => {
      const found = document.querySelector<HTMLInputElement>("#drive-details-description");
      if (!found) throw new Error("Missing description field");
      return found;
    };
    world.drive.offline = true;
    await drawn(() => typeInto(description(), "Board draft"));
    await drawn(() => { description().dispatchEvent(new FocusEvent("focusout", { bubbles: true })); });
    await noticed("Could not save description");
    world.drive.offline = false;
    await clickByText("Back", description().closest("[data-alpha-covers-assistant]") ?? undefined);
    await noticed("Description saved");
    expect(world.drive.files.find((f) => f.id === "doc-q4")?.description).toBe("Board draft");
    await afterDraw(() => expect(document.querySelector("#drive-details-description")).toBeNull());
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

    const largeBytes = new Uint8Array(120 * 1024 * 1024);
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
    for (const cancel of [() => clickDialogButton("Cancel"), () => hardware("back")]) {
      await cancel();
      await until(alpha, rt, Drive, (d) => d.transferStatus === "NoTransfer");
      await afterDraw(() => expect(document.querySelector("[role=alertdialog], [role=dialog]")).toBeNull());
      await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "startDownload", itemId: docNum, kind: "GoogleDoc", format: "ExportPdf", sizeBytes: 12_000_000 }, From.owner)));
      await afterDraw(() => expect(document.body.textContent).toContain("Export exceeds 10 MiB limit"));
    }
    expect(world.drive.recordedRequests.some((r) => r.path === "/files/doc-q4/download")).toBe(false);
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

    world.drive.refuseOnceIds.add("txt-notes");
    await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "startDownload", itemId: store.fileNumber("txt-notes"), kind: "PlainTextFile", format: "ExportNative", sizeBytes: 512 }, From.owner)));
    await until(alpha, rt, Drive, (d) => d.transferStatus === "TransferFailed");
    await afterDraw(() => clickByText("Retry"));
    await until(alpha, rt, Drive, (d) => d.transferStatus === "TransferDone");
  });

  it(`Keeps transfers to Wi-Fi when asked, across restarts, and resumes an upload that lost its connection (spec/app/drive/index.md, "Uploads enforce the 512 MiB cap, use resumable 256 KiB sessions above 5 MiB bound to their original folder, support Scan-to-PDF, and pause or resume cleanly")`, async () => {
    const onPhone = (w: Scene) => { w.phone = true; };
    const { world, alpha, rt, close } = await openDriveWorld(onPhone);
    const store = rt.runSync(DriveStore);
    const wifiSwitch = () => document.querySelector<HTMLButtonElement>("[aria-label='Transfer files only over Wi-Fi']");
    const send = (event: BrowserModel.Event) => rt.runPromise(Effect.flatMap(Drive, (m) => m.send(event, From.owner)));
    const upload = async (name: string, size: number) => {
      await rt.runPromise(store.setStagedUpload({ name, mimeType: "application/octet-stream", bytes: new Uint8Array(size), uploadedBytes: 0, cancelled: false }));
      await send({ type: "startUpload", source: "UploadLocalFile", sizeBytes: size });
    };
    const uploadIs = (status: BrowserModel.UploadStatus) => until(alpha, rt, Drive, (d) => d.uploadStatus === status);
    const transfers = () => world.drive.recordedRequests.filter((r) => /upload|\/content/u.test(r.path));

    await send({ type: "selectDrawerView", view: "SettingsView" });
    await afterDraw(() => expect(wifiSwitch()).not.toBeNull());
    await drawn(() => wifiSwitch()?.click());
    await afterDraw(() => expect(wifiSwitch()?.getAttribute("aria-checked")).toBe("true"));
    await send({ type: "selectTab", tab: "FilesTab" });
    await until(alpha, rt, Drive, (d) => d.listing.status === "Loaded");

    world.settings.facts.wifiActive = false;
    await send({ type: "startDownload", itemId: store.fileNumber("txt-notes"), kind: "PlainTextFile", format: "ExportNative", sizeBytes: 512 });
    await until(alpha, rt, Drive, (d) => d.transferStatus === "TransferFailed");
    await upload("small.bin", 1024);
    await uploadIs("UploadFailed");
    await upload("large.bin", 5_400_000);
    await uploadIs("UploadPaused");
    await afterDraw(() => expect(document.body.textContent).toContain("Paused large.bin"));
    expect(transfers()).toEqual([]);

    world.settings.facts.wifiActive = true;
    await clickByText("Resume");
    await uploadIs("UploadDone");

    world.drive.dropNextChunk = true;
    await upload("dropped.bin", 5_400_000);
    await uploadIs("UploadPaused");
    await afterDraw(() => expect(document.body.textContent).toContain("Paused dropped.bin"));
    await clickByText("Resume");
    await uploadIs("UploadDone");
    expect(world.drive.files.map((f) => f.name)).toEqual(expect.arrayContaining(["large.bin", "dropped.bin"]));

    await close();
    const reopened = await openDriveWorld(onPhone);
    await reopened.rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "selectDrawerView", view: "SettingsView" }, From.owner)));
    await afterDraw(() => expect(wifiSwitch()?.getAttribute("aria-checked")).toBe("true"));
  });

  it(`Says a file was downloaded on the phone only once Android's save picker kept it (spec/app/drive/index.md, "Story: Create, organize, upload, download and trash files safely")`, async () => {
    const { world, alpha, rt } = await openDriveWorld((w) => {
      w.phone = true;
      w.inbox.pickerCancels = 1;
    });
    const store = rt.runSync(DriveStore);
    const download = async () => {
      await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "startDownload", itemId: store.fileNumber("txt-notes"), kind: "PlainTextFile", format: "ExportNative", sizeBytes: 512 }, From.owner)));
      await until(alpha, rt, Drive, (d) => d.transferStatus === "TransferDone" || d.transferStatus === "TransferFailed");
      return (await rt.runPromise(Effect.flatMap(Drive, (m) => m.get()))).transferStatus;
    };
    expect([await download(), world.inbox.savedAttachments.size]).toEqual(["TransferFailed", 0]);
    expect([await download(), [...world.inbox.savedAttachments]]).toEqual(["TransferDone", [["README.txt", "Alpha Drive plain text readme\nLine two for search"]]]);
  });

  it(`Prints the chosen file itself, never Alpha's own page (spec/app/drive/index.md, "Long-pressing enters multi-select mode, and device-local offline pinning, Copy link, Send a copy and Print work without write consent")`, async () => {
    const { rt } = await openDriveWorld();
    const store = rt.runSync(DriveStore);
    const pagePrint = vi.fn();
    vi.stubGlobal("print", pagePrint);
    const held = vi.spyOn(URL, "createObjectURL");
    try {
      await rt.runPromise(Effect.flatMap(Drive, (m) => m.send({ type: "sendCopyOrPrint", itemId: store.fileNumber("doc-q4"), targetKind: "GoogleDoc", printMode: true }, From.owner)));
      const frame = await vi.waitFor(() => {
        const found = document.querySelector<HTMLIFrameElement>("iframe[src^='blob:']");
        if (!found) throw new Error("No document was handed to print");
        return found;
      }, { timeout: 3_000 });
      const documentPrint = vi.fn();
      Object.defineProperty(frame, "contentWindow", { value: { focus: () => undefined, print: documentPrint } });
      await drawn(() => { frame.dispatchEvent(new Event("load")); });
      await afterDraw(() => expect(store.snapshot().lastNotice).toBe("Opened print dialog"));
      const printed = held.mock.calls.at(-1)?.[0];
      expect(printed instanceof Blob ? await printed.text() : undefined).toBe("exported:doc-q4:application/pdf");
      expect([documentPrint.mock.calls.length, pagePrint.mock.calls.length]).toEqual([1, 0]);
    } finally {
      held.mockRestore();
      vi.unstubAllGlobals();
    }
  });

  const openTestViewer = async (
    rt: DriveRuntime,
    itemId: number,
    kind: "GoogleDoc" | "GoogleSheet" | "GoogleSlide" | "PdfFile" | "VideoFile" | "AudioFile" | "ImageFile" | "PlainTextFile" | "HtmlFile",
    sizeBytes: number,
    options?: { account?: number; writable?: boolean; offlineAvailable?: boolean },
  ) => {
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({
      type: "openViewer",
      account: options?.account ?? 1,
      itemId,
      kind,
      writable: options?.writable ?? true,
      offlineAvailable: options?.offlineAvailable ?? false,
      sizeBytes,
      revision: 1,
    }, From.owner)));
  };

  const setDocumentBody = async (value: string) => {
    await drawn(() => {
      const textarea = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Document body"]');
      if (!textarea) throw new Error("Missing document textarea");
      const desc = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value");
      desc?.set?.call(textarea, value);
      textarea.dispatchEvent(new Event("input", { bubbles: true }));
    });
  };

  const confirmSheetFormula = async (
    alpha: Parameters<typeof until>[0],
    rt: DriveRuntime,
    value: string,
  ) => {
    await drawn(() => {
      const input = document.querySelector<HTMLInputElement>("input[aria-label='Formula bar']");
      if (!input) throw new Error("Missing formula bar input");
      const desc = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value");
      desc?.set?.call(input, value);
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });
    await clickByText("Confirm formula");
    await until(alpha, rt, Viewer, (v) => v.mode === "Editing" && v.draft.sync === "Kept" && !inFlight(v.saveAttempt));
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
    await rt.runPromise(store.setViewerDocBody("main", "Updated Q4 goals."));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "applyDocEdit", docAct: "DocEditText" }, From.owner)));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "saveDraft" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => v.draft.sync === "Kept" && !inFlight(v.saveAttempt));
    expect(world.drive.recordedRequests.some((r) => r.method === "POST" && r.path === "/docs/doc-q4/batch-update")).toBe(true);

    const fakeDoc = world.drive.docs.get("doc-q4");
    if (fakeDoc) fakeDoc.revisionId = "rev-remote-99";
    await rt.runPromise(store.setViewerDocBody("main", "Conflicting local edit"));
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
    await later(alpha, 5_000);
    await until(alpha, rt, Viewer, (v) => v.draft.sync === "Kept" && !inFlight(v.saveAttempt));
    expect(world.drive.sheets.get("sheet-budget")?.tabs[0]?.values[1]?.[1]).toBe("125000");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "closeViewer" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => !isOpen(v));

    const slideNum = store.fileNumber("slide-pitch");
    await openTestViewer(rt, slideNum, "GoogleSlide", 18_500);
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleSlide");
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "selectSlide", slideIdx: 2 }, From.owner)));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "toggleSpeakerNotes" }, From.owner)));
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "togglePresent" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => v.activeSlide === 2 && v.notesOpen && v.presenting);
    await rt.runPromise(Effect.flatMap(Viewer, (m) => m.send({ type: "closeViewer" }, From.owner)));
    await until(alpha, rt, Viewer, (v) => !isOpen(v));
  });

  it(`Saves each Docs, Sheets and Slides edit to the file once and where it was made (spec/app/drive/viewer.md, "Story: Edit Docs, Sheets, Slides and Plain Text with conflict safety")`, async () => {
    const { world, alpha, rt } = await openDriveWorld();
    const store = rt.runSync(DriveStore);
    const opened = async (fileId: string, kind: "GoogleDoc" | "GoogleSheet" | "GoogleSlide") => {
      await openTestViewer(rt, store.fileNumber(fileId), kind, 8_000, { account: store.snapshot().activeAccountNum });
      await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === kind);
    };
    const saved = () => until(alpha, rt, Viewer, (v) => v.draft.sync === "Kept" && v.mode === "Editing" && !inFlight(v.saveAttempt));
    const leave = async () => {
      await clickByText("Back");
      await until(alpha, rt, Viewer, (v) => !isOpen(v));
    };

    await opened("doc-q4", "GoogleDoc");
    await clickByText("Edit document");
    await until(alpha, rt, Viewer, (v) => v.mode === "Editing");
    await clickByText("More options");
    await clickByText("Find and replace");
    await fill("Find in document", "goals");
    await fill("Replace with", "goals and goals");
    await clickByText("All");
    await clickByText("Insert");
    await clickByText("Page break");
    await clickByText("Link");
    await clickByText("Done editing");
    await until(alpha, rt, Viewer, (v) => v.mode === "Viewing");
    await leave();
    expect(world.drive.docs.get("doc-q4")?.text).toBe("Executive summary for Q4 goals and goals.\f\n https://");

    const planDoc = world.drive.docs.get("doc-q4");
    const budgetTab = world.drive.sheets.get("sheet-budget")?.tabs[0];
    if (!planDoc || !budgetTab) throw new Error("Missing fake files");
    planDoc.text = "\n\nIntro\n\uFFFCAfter image";
    await opened("doc-q4", "GoogleDoc");
    await clickByText("Edit document");
    await until(alpha, rt, Viewer, (v) => v.mode === "Editing");
    await setDocumentBody((store.snapshot().viewer?.docBodies.main ?? "").replace("After", "Below"));
    await clickByText("Done editing");
    await until(alpha, rt, Viewer, (v) => v.mode === "Viewing");
    await leave();
    expect(planDoc.text).toBe("\n\nIntro\n\uFFFCBelow image");

    budgetTab.values.push(["Total", "=SUM(B2:B3)", ""], ...Array.from({ length: 246 }, (_, row) => [`Item ${row + 5}`, "", ""]));
    budgetTab.results = { "=SUM(B2:B3)": "165000" };
    await opened("sheet-budget", "GoogleSheet");
    const selectCell = (text: string) => drawn(() => {
      const cell = [...document.querySelectorAll<HTMLElement>("[role=gridcell]")].find((el) => el.textContent === text);
      if (!cell) throw new Error(`No cell ${text}`);
      (cell.querySelector("button") ?? cell).click();
    });
    const tab = (title: string) => world.drive.sheets.get("sheet-budget")?.tabs.find((one) => one.title === title)?.values;
    world.drive.unreadSheetIds.add("sheet-budget");
    await clickByText("Load more rows");
    await afterDraw(() => expect(store.snapshot().lastNotice).toContain("Could not load more rows"));
    await afterDraw(() => selectCell("Item 200"));
    await clickByText("Load more rows");
    await afterDraw(() => selectCell("Item 250"));
    await selectCell("165000");
    expect(document.querySelector<HTMLInputElement>("input[aria-label='Formula bar']")?.value).toBe("=SUM(B2:B3)");
    await clickByText("Confirm formula");
    await selectCell("Design");
    await confirmSheetFormula(alpha, rt, "Artwork");
    await saved();
    expect(budgetTab.values[2]?.[0]).toBe("Artwork");
    await clickByText("Undo");
    await afterDraw(() => expect(tab("Summary")?.slice(2, 4)).toEqual([["Design", "45000", "48000"], ["Total", "=SUM(B2:B3)", ""]]));
    await saved();
    await leave();
    budgetTab.values.splice(3);
    await opened("sheet-budget", "GoogleSheet");
    await selectCell("Engineering");
    await clickByText("Insert");
    await clickByText("Row above");
    await saved();
    await selectCell("Engineering");
    await confirmSheetFormula(alpha, rt, "Research");
    await afterDraw(() => expect(tab("Summary")).toEqual([["Category", "Q1", "Q2"], [], ["Research", "120000", "130000"], ["Design", "45000", "48000"]]));
    await clickByText("More options");
    await clickByText("Sort column A Z → A");
    await afterDraw(() => expect(store.snapshot().viewer?.sheets[0]?.displayCells.slice(1, 3).map((row) => row[0])).toEqual(["Research", "Design"]));
    await saved();
    await selectCell("Design");
    await confirmSheetFormula(alpha, rt, "Brand");
    await afterDraw(() => expect(tab("Summary")?.map((row) => row[0])).toEqual(["Category", "Research", "Brand", undefined]));
    await clickByText("Format");
    await clickByText("Bold");
    await clickByText("Cell");
    await clickByText("Borders");
    await clickByText("Currency ($)");
    await clickByText("Format");
    const solid = { style: "SOLID" };
    await afterDraw(() => expect(world.drive.sheets.get("sheet-budget")?.tabs[0]?.formats).toEqual({
      "2,0": {
        "userEnteredFormat.textFormat.bold": true,
        "userEnteredFormat.borders": { top: solid, bottom: solid, left: solid, right: solid },
        "userEnteredFormat.numberFormat": { type: "CURRENCY" },
      },
    }));
    const tabsBecome = (...names: string[]) => afterDraw(() => expect(world.drive.sheets.get("sheet-budget")?.tabs.map((one) => one.title)).toEqual(names));
    await clickByText("Add sheet");
    await tabsBecome("Summary", "Details", "Sheet3");
    await clickByText("Details");
    await clickByText("Details");
    await clickByText("Delete sheet");
    await tabsBecome("Summary", "Sheet3");
    await clickByText("Add sheet");
    await tabsBecome("Summary", "Sheet3", "Sheet4");
    await clickByText("Sheet3");
    await clickByText("Sheet3");
    await fill("Sheet name", "Plan");
    await clickByText("Rename");
    await tabsBecome("Summary", "Plan", "Sheet4");
    await leave();

    await opened("slide-pitch", "GoogleSlide");
    const deckBecomes = (...slides: [title: string, body: string][]) =>
      afterDraw(() => expect(world.drive.slides.get("slide-pitch")?.slides.map(({ title, body }) => [title, body])).toEqual(slides));
    const [drive, alphaSlide]: [string, string][] = [["Google Drive", "Native Docs, Sheets, Slides"], ["Alpha", "Personal agent phone"]];
    await fill("Slide title", "Alpha");
    await deckBecomes(alphaSlide, drive);
    await clickByText("Slide 1 Alpha");
    await clickByText("Move right");
    await deckBecomes(drive, alphaSlide);
    await clickByText("Duplicate slide");
    await deckBecomes(drive, alphaSlide, drive);
    await clickByText("Slide 3");
    await afterDraw(() => expect(document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Slide body']")?.readOnly).toBe(false));
    await fill("Slide body", "The copy");
    await deckBecomes(drive, alphaSlide, ["Google Drive", "The copy"]);
    await clickByText("Slide 3");
    await clickByText("Delete slide");
    await deckBecomes(drive, alphaSlide);
    await leave();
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
    await confirmSheetFormula(alpha, rt, "99999");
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
    await openTestViewer(rt, docNum, "GoogleDoc", 12_000, { account: store.snapshot().activeAccountNum, writable: false });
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
    await openTestViewer(rt, docNumFull, "GoogleDoc", 12_000, { account: store.snapshot().activeAccountNum, writable: true });
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleDoc" && v.mode === "Viewing");
    // spec/app/drive/viewer.md, "Entering edit mode requires a loaded writable editable file; edits and discarding keep Draft and undo/redo in sync": the find bar offers Replace and All only while the document is being edited
    const offeredReplaces = () => [...document.querySelectorAll<HTMLButtonElement>("[data-alpha-drive] button")]
      .filter((el) => (el.textContent === "Replace" || el.textContent === "All") && !el.disabled).length;
    await clickByText("More options");
    await clickByText("Find and replace");
    await fill("Find in document", "executive");
    await fill("Replace with", "Edited");
    expect(document.body.textContent).toContain("1 found");
    expect(offeredReplaces()).toBe(0);
    await clickByText("Edit document");
    await until(alpha, rt, Viewer, (v) => v.mode === "Editing");
    await afterDraw(() => {
      const textarea = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Document body"]');
      expect(textarea).not.toBeNull();
      expect(document.activeElement).toBe(textarea);
      expect(offeredReplaces()).toBe(2);
    });
    await clickByText("Replace");
    await afterDraw(() => expect(document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Document body"]')?.value).toMatch(/^Edited summary/));
    await clickByText("Close find and replace");
    await setDocumentBody("Edited via lower-right FAB");
    await clickByText("Done editing");
    await until(alpha, rt, Viewer, (v) => v.mode === "Viewing" && v.draft.sync === "Kept" && !inFlight(v.saveAttempt));
    await clickByText("Back");
    await until(alpha, rt, Viewer, (v) => !isOpen(v));

    const sheetNum = store.fileNumber("sheet-budget");
    await openTestViewer(rt, sheetNum, "GoogleSheet", 8_400, { account: store.snapshot().activeAccountNum, writable: true });
    await until(alpha, rt, Viewer, (v) => isOpen(v) && v.content.status === "Loaded" && v.kind === "GoogleSheet");
    await afterDraw(() => {
      const header = document.querySelector('[data-alpha-covers-assistant] header');
      expect(header?.querySelector('button[aria-label="Back"]')).not.toBeNull();
      expect(header?.querySelector('button[aria-label="Done"]')).toBeNull();
    });
    // spec/app/drive/viewer.md, "Sheets manages tabs, cell selection, duplicate/freeze/sort/filter/format mutations and bounded range windowing without clobbering unsaved edits": each arrow key moves on from the cell the last one reached
    await drawn(() => document.querySelector<HTMLElement>("[role=gridcell]")?.focus());
    for (const key of ["ArrowDown", "ArrowDown", "ArrowRight"]) {
      await drawn(() => { document.activeElement?.dispatchEvent(new KeyboardEvent("keydown", { key, bubbles: true, cancelable: true })); });
    }
    await until(alpha, rt, Viewer, (v) => v.activeRow === 3 && v.activeCol === 2);
    expect(document.activeElement?.getAttribute("aria-selected")).toBe("true");
    await confirmSheetFormula(alpha, rt, "42000");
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
    await setDocumentBody("Unsaved draft before failure");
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

    const editorStays = async () => {
      await afterDraw(() => expect(document.querySelector("[role=alertdialog]")?.getAttribute("aria-label")).toBe("Discard changes?"));
      expect(store.snapshot().viewer?.docBodies.main).toBe("Unsaved draft before failure");
    };
    await hardware("back");
    await editorStays();
    await hardware("back");
    await afterDraw(() => expect(document.querySelector("[role=alertdialog]")).toBeNull());
    await hardware("back");
    await editorStays();
    await clickDialogButton("Keep editing");

    if (savedDoc) world.drive.docs.set("doc-q4", savedDoc);
    await clickByText("Done editing");
    await until(alpha, rt, Viewer, (v) => v.mode === "Viewing" && v.loadError === "ViewerOk" && !inFlight(v.saveAttempt));
    await clickByText("Back");
    await until(alpha, rt, Viewer, (v) => !isOpen(v));

    const txtNum = await pinPlainTextOffline(rt);
    await openTestViewer(rt, txtNum, "PlainTextFile", 512, { account: store.snapshot().activeAccountNum, offlineAvailable: true });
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
    await openTestViewer(rt, sheetNum, "GoogleSheet", 8_400, { account: store.snapshot().activeAccountNum, writable: false });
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
    await openTestViewer(rt, slideNum, "GoogleSlide", 18_500, { account: store.snapshot().activeAccountNum, writable: false });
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
