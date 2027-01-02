import { NOT_DISPATCHED } from "@elizaos/agent";
import { Effect, Stream } from "effect";
import { afterEach, describe, expect, it, vi } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Camera } from "../gen/app__camera.effect.vibe";
import { Machine as Storage } from "../gen/app__files.effect.vibe";
import { Machine as TrashMachine } from "../gen/app__files__trash.effect.vibe";
import { Machine as MapScreen } from "../gen/app__maps.effect.vibe";
import { Machine as Phone } from "../gen/app__phone.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { Machine as Passes } from "../gen/app__wallet__passes.effect.vibe";
import { Machine as WorkflowClock } from "../gen/app__workflows__clock.effect.vibe";
import { typingPause } from "../gen/kit__read.ts";
import assistant from "../src/assistant/index.tsx";
import { screenReadCommand, screenReadReply, screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import type { SuiteWebScreenBridge } from "../src/assistant/suite-web-screen.ts";
import { civilDay, dayStart, utcStart } from "../src/calendar/time.ts";
import camera from "../src/camera/index.tsx";
import { draftContact } from "../src/contacts/contacts.vibe";
import { showReviewedContact } from "../src/contacts/reads.vibe";
import files from "../src/files/index.tsx";
import { savedKey, written } from "../src/home/saved.vibe";
import mapsArea from "../src/maps/index.tsx";
import { Player } from "../src/phone/voicemail.vibe";
import { From } from "../src/runtime/index.vibe";
import { watchChrome } from "../src/shell/chrome.vibe";
import { offer, say } from "../src/notices/toasts.vibe";
import { TelegramDesk } from "../src/telegram/desk.vibe";
import wallet from "../src/wallet/index.tsx";
import workflows from "../src/workflows/index.tsx";
import { closeAll, coverLifted, hardware, later, only, open, openOver, until } from "./alpha.tsx";
import { countClockSheets } from "./bombadil/clock-sheets.ts";
import { agentEvent } from "./fakes/calendar.ts";
import { letter } from "./fakes/inbox.ts";
import { note } from "./fakes/notes.ts";
import type { Faked } from "./fakes/phone.ts";
import { plugins } from "./fakes/plugins.ts";
import { cloudPlace, cloudRoute, gallery, harbour as cafe, move as movePhone } from "./fakes/maps.ts";
import { holdHomeRole, scene, services, type Scene } from "./fakes/scene.ts";
import { elizaSystem } from "./fakes/settings.ts";
import { alsoPending, textReview } from "./fakes/text-review.ts";
import { fakeWorld } from "./fakes/world.vibe";
import { bindDirect, deviceReceipts, directProposal, lastOwnerTurn, proposeDirect, setAskFirst } from "./review-support.tsx";
import { chooseFile } from "./browser-download.ts";
import "../src/main.css";

afterEach(closeAll);

function suiteBridge(): SuiteWebScreenBridge | undefined {
  const host: Window & { alphaSuiteScreen?: SuiteWebScreenBridge } = window;
  return host.alphaSuiteScreen;
}

function suiteOffer() {
  return suiteBridge()?.read()?.offer;
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
function expectMenuAnswer(view: string, title: string) {
  const read = screenReadCommand("Which menu is open?", screenShown(view, 1, false, true, false));
  if (!read) throw new Error(`Expected a local menu answer in ${view}`);
  expect(screenReadReply(read, true)).toBe(`${title} is open.`);
  return read;
}

function expectSelectedTab(offer: ReturnType<typeof suiteOffer>, label: string) {
  expect(offer?.controls.filter((control) => control.role === "tab" && control.value !== undefined))
    .toEqual([{ role: "tab", label, value: "selected" }]);
}

async function actThin(label: string, value?: string, reviewed?: true) {
  const offeredId = () => suiteOffer()?.controls.find((control) => control.label === label && (control.role === "field") === (value !== undefined))?.id;
  const poll = { timeout: 4_000, message: label };
  await expect.poll(offeredId, poll).toBeDefined();
  const id = offeredId() ?? "";
  if (reviewed) expect(suiteBridge()?.perform(id, value)).toBe("refused");
  const outcome = suiteBridge()?.perform(id, value, reviewed);
  await expect.poll(() => outcome === "pending" ? suiteBridge()?.status(id) : outcome, poll).toBe("applied");
  if (reviewed) expect(suiteBridge()?.perform(id, value, reviewed)).toBe("refused");
  return id;
}

// spec/app/maps/index.md, "Story: Search for a place"
async function expectPlaceToSettle(current: string) {
  const details = page.getByRole("region", { name: "Place details", exact: true });
  const close = details.getByRole("button", { name: "Close place", exact: true });
  const hold = document.createElement("style");
  hold.textContent = 'section[aria-label="Maps"] > section[aria-label="Place details"] { bottom: -12px !important; }';
  document.head.append(hold);
  try {
    expect(suiteBridge()?.perform(current)).toBe("pending");
    const pressed = performance.now();
    await expect.element(close).toBeVisible();
    await expect.poll(() => performance.now() - pressed, { timeout: 2_500 }).toBeGreaterThan(1_300);
    const moving = details.element();
    if (!(moving instanceof HTMLElement) || !moving.offsetParent) throw new Error("Missing place card");
    expect(moving.getBoundingClientRect().bottom).toBeGreaterThan(moving.offsetParent.getBoundingClientRect().bottom + 1);
    expect(suiteBridge()?.status(current)).toBe("pending");
  } finally {
    hold.remove();
  }
  await expect.poll(() => suiteBridge()?.status(current)).toBe("applied");
  return details;
}

const parseNestedJson = (raw: string): unknown => JSON.parse(String(JSON.parse(raw)));

async function reviewContactCancel() {
  const bridge = suiteBridge();
  const cancel = bridge?.read()?.offer?.controls.find(({ label }) => label === "Cancel");
  if (!bridge || !cancel?.id) throw new Error("No contact draft Cancel control");
  const id = cancel.id;
  expect(cancel.consequence).toBe("destructive");
  expect(bridge.perform(id)).toBe("refused");
  const outcome = bridge.perform(id, undefined, true);
  await expect.poll(() => outcome === "pending" ? bridge.status(id) : outcome).toBe("applied");
  expect(bridge.perform(id, undefined, true)).toBe("refused");
}

async function dismissAskAndSheet(alpha: Awaited<ReturnType<typeof open>>["alpha"], sheet: ReturnType<typeof page.getByRole>) {
  await userEvent.keyboard("{Escape}");
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
  await expect.element(sheet).toBeVisible();
  await userEvent.keyboard("{Escape}");
  await expect.element(sheet).not.toBeInTheDocument();
}

async function withHeldProposals(
  alpha: Awaited<ReturnType<typeof open>>["alpha"],
  review: ReturnType<typeof textReview>,
  run: () => Promise<void>,
) {
  const held = Promise.withResolvers<void>();
  review.proposalsGate = held.promise;
  try {
    await run();
  } finally {
    review.proposalsGate = undefined;
    held.resolve();
  }
  await until(alpha, assistant.runtime(alpha), Conversation, (state) => state.turn.reply === "Complete");
}

async function openHomeEditBar(world: Scene, review: ReturnType<typeof textReview>) {
  world.telephony.textReview = review;
  const { alpha } = await open(world, only("home", "assistant", "notice"));
  await coverLifted(alpha);
  await setAskFirst(alpha, false);
  const home = page.getByRole("navigation", { name: "Apps on Home" });
  await home.getByRole("button", { name: "Notes", exact: true }).click({ button: "right" });
  const add = page.getByRole("button", { name: "Add to Home", exact: true });
  return { alpha, home, add };
}

async function expectUncertainSuiteRetry(failureNotice: ReturnType<typeof page.getByText>) {
  const retryId = () => suiteOffer()?.controls.find(({ label }) => label === "Retry")?.id;
  await expect.poll(retryId).toBeDefined();
  const failsAgain = retryId() ?? "";
  expect(suiteBridge()?.perform(failsAgain)).toBe("pending");
  await expect.poll(() => suiteBridge()?.status(failsAgain), { timeout: 6_000 }).toBe("uncertain");
  await expect.element(failureNotice).toBeVisible();
  return retryId;
}

async function expectSecondPageAppended(read: string, rows: () => Element[], initial: Element) {
  await expect.poll(() => suiteBridge()?.status(read)).toBe("applied");
  expect(rows()).toHaveLength(2);
  expect(rows()[0]).toBe(initial);
}

function expectUntouchedTelephony(world: Scene, originalPeople: Scene["telephony"]["people"]) {
  expect({
    people: world.telephony.people,
    permissionRequests: world.telephony.contactPermissionRequests,
    placed: world.telephony.placed,
    dialed: world.telephony.dialed,
    sent: world.telephony.sent,
    editors: world.telephony.editors,
    staged: world.telephony.staged,
  }).toEqual({ people: originalPeople, permissionRequests: 0, placed: [], dialed: [], sent: [], editors: [], staged: [] });
}

function calendarProviderActivity(world: Scene) {
  const contactReads: string[] = [];
  world.telephony.readContacts = (query) => { contactReads.push(query); return Promise.resolve(); };
  return () => ({
    contactReads: [...contactReads],
    eventReads: [...world.calendar.eventReads],
    feedReads: world.calendar.feedReads,
    calendarsAnswered: world.calendar.calendarsAnswered,
    handoffs: world.calendar.handedOff,
    phoneSaves: world.calendar.phoneSaves,
    writes: [...world.calendar.writes],
    approvals: world.calendar.approvals.length,
  });
}

async function runCalendarPeople(editor: "calendar-new-event" | "calendar-edit-event", kept?: string) {
  const addPeople = page.getByRole("button", { name: "Add people", exact: true });
  addPeople.element().scrollIntoView({ block: "center" });
  await expect.element(addPeople).toBeEnabled();
  await actThin("Add people");
  const field = page.getByRole("textbox", { name: "Name or email", exact: true });
  const done = page.getByRole("button", { name: "Done adding people", exact: true });
  await expect.element(field).toBeVisible();
  expect(suiteOffer()).toMatchObject({
    layer: "calendar-event-people", controls: [
      expect.objectContaining({ role: "field", label: "Name or email", id: expect.any(String) as unknown }) as unknown,
      expect.objectContaining({ role: "button", label: "Done adding people", id: expect.any(String) as unknown }) as unknown,
    ],
  });
  await field.fill("abc");
  const original = field.element();
  const beforeEdit = suiteOffer()?.controls.find(({ label }) => label === "Name or email")?.id ?? "";
  expect(beforeEdit).not.toBe("");
  await field.fill("abcd");
  expect(field.element()).toBe(original);
  expect(suiteBridge()?.perform(beforeEdit, "obsolete@example.test")).toBe("refused");
  await expect.element(field).toHaveValue("abcd");
  const query = "private-calendar-query@example.test";
  await actThin("Name or email", query);
  await expect.element(field).toHaveValue(query);
  await expect.element(page.getByRole("button", { name: `Add ${query}`, exact: true })).toBeVisible();
  await expect.element(page.getByRole("button", { name: `Remove ${query}`, exact: true })).not.toBeInTheDocument();
  const rich = seeScreen(document);
  const rendered = JSON.stringify({ text: rich?.text, controls: rich?.controls.map(({ control }) => control) });
  const wire = JSON.stringify(suiteBridge()?.read());
  expect(rich?.controls.find(({ control }) => control.label === "Name or email")?.control).toEqual({ role: "field", label: "Name or email" });
  for (const value of kept === undefined ? [query] : [query, kept]) {
    expect([rendered, wire].some((description) => description.includes(value))).toBe(false);
  }
  expect(suiteBridge()?.read()?.reviewOffer).toBeUndefined();
  await actThin("Done adding people");
  await expect.element(field).not.toBeInTheDocument();
  expect(suiteOffer()?.layer).toBe(editor);
  if (kept) await expect.element(page.getByRole("button", { name: `Remove ${kept}`, exact: true })).toBeVisible();

  addPeople.element().scrollIntoView({ block: "center" });
  await actThin("Add people");
  await expect.element(field).toHaveValue("");
  const stale = suiteOffer()?.controls.find(({ label }) => label === "Name or email")?.id ?? "";
  expect(stale).not.toBe("");
  await done.click();
  await expect.element(field).not.toBeInTheDocument();
  expect(suiteBridge()?.perform(stale, "obsolete@example.test")).toBe("refused");
  expect(suiteOffer()?.layer).toBe(editor);
}

function centerOf(element: Element): { x: number; y: number } {
  const rect = element.getBoundingClientRect();
  return { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 };
}

function hitAtCenter(element: Element): Element[] {
  const { x, y } = centerOf(element);
  return document.elementsFromPoint(x, y);
}

function numericZIndex(element: Element | null): number {
  if (element === null) return 0;
  const raw = getComputedStyle(element).zIndex;
  const parsed = Number.parseInt(raw, 10);
  return Number.isNaN(parsed) ? 0 : parsed;
}

async function openCameraReady(world: ReturnType<typeof scene>, extraView?: "view:Photos") {
  const launcher = await open(world, extraView === undefined ? only("home", "assistant", "notice", "view:Camera") : only("home", "assistant", "notice", "view:Camera", extraView));
  const { alpha } = launcher;
  const cameraRuntime = camera.runtime(alpha);
  const asking = assistant.runtime(alpha);
  await coverLifted(alpha);
  await setAskFirst(alpha, false);
  await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Camera" })));
  await until(alpha, cameraRuntime, Camera, (state) => state.phase === "Ready");
  await until(alpha, asking, Conversation, (state) => state.ready && state.context.showing.tag === "App" && state.context.showing.view === "Camera");
  return { launcher, alpha, cameraRuntime, asking };
}

async function openAfterAskSheet(alpha: Awaited<ReturnType<typeof open>>["alpha"], control: ReturnType<typeof page.getByRole>) {
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Sheet");
  await userEvent.keyboard("{Escape}");
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
  await control.click();
}

async function openStandaloneClockWatchingWrites(world: ReturnType<typeof scene>, withPath: boolean) {
  const clockWrites: string[] = [];
  const { agent } = services(world);
  await openOver(fakeWorld(world, { agent: (request) => {
    const path = new URL(request.url).pathname;
    if (path.startsWith("/api/alpha/clock") && request.method !== "GET") clockWrites.push(withPath ? `${request.method} ${path}` : request.method);
    return agent(request);
  } }), only("view:Clock", "notice"), { world, surface: { mode: "app", view: "Clock" } });
  return clockWrites;
}

async function expectReturnedToCrypto(
  sheet: ReturnType<typeof page.getByRole>,
  crypto: ReturnType<typeof page.getByRole>,
  section: Element | null,
  world: ReturnType<typeof scene>,
) {
  await expect.element(sheet).not.toBeInTheDocument();
  await expect.element(crypto).toHaveAttribute("aria-selected", "true");
  expect(crypto.element().closest("[data-alpha-wallet-sections]")).toBe(section);
  expect(world.settings.copied).toEqual([]);
}

describe("Browser hit-test", () => {
  it('keeps the visible field reachable in a scrolled dialog (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
    const form = document.createElement("form");
    const shell = document.createElement("main");
    shell.dataset.alphaShellPage = "";
    const behind = document.createElement("button");
    behind.textContent = "Behind the dialog";
    shell.append(behind, form);
    form.dataset.screenScrollport = "";
    form.setAttribute("role", "dialog");
    form.setAttribute("aria-modal", "true");
    form.setAttribute("aria-label", "設定".repeat(60));
    form.style.cssText = "position: fixed; top: 0; left: 0; height: 48px; overflow-y: auto";
    const label = (row: number) => `${"項目名".repeat(39)} ${row}`;
    const rows = 24;
    const group = document.createElement("div");
    for (let row = 1; row <= rows; row++) {
      const field = document.createElement("input");
      field.setAttribute("aria-label", label(row));
      field.value = "東京".repeat(100);
      field.style.cssText = "display: block; height: 48px";
      (row === rows ? group : form).append(field);
    }
    form.append(group);
    document.body.append(shell);
    try {
      form.scrollTop = form.scrollHeight;
      const captured = screenShown("clock", 1, false, true, false);
      const visit = screenVisit(captured, "What is on screen?");
      expect(captured?.description.truncated).toBe(true);
      expect(JSON.stringify(captured?.description)).not.toContain("東京");
      expect(new TextEncoder().encode(JSON.stringify(captured?.description)).byteLength).toBeLessThanOrEqual(8192);
      expect(captured?.description.controls.map(({ label }) => label)).toContain(label(1));
      for (const words of ["List the visible fields", "What controls are visible?"]) {
        const read = screenReadCommand(words, captured);
        const reply = read && screenReadReply(read, true);
        expect(reply).toContain(label(rows));
        expect(reply).not.toContain(label(1));
      }
      const fill = { type: "screen_fill", label: label(rows), value: "京都" } as const;
      expect(screenRunNow(fill, false, visit)).toBe("ControlRunsNow");
      group.style.opacity = "0";
      expect(screenRunNow(fill, false, visit)).toBe("ControlNotRun");
      expect(seeScreen(document)?.controls.map(({ control }) => control.label)).not.toContain(label(rows));
      group.style.opacity = "1";
      const fresh = screenVisit(screenShown("clock", 1, false, true, false), "What is on screen?");
      expect(screenRunNow(fill, false, fresh)).toBe("ControlRunsNow");
      form.style.opacity = "0";
      expect(seeScreen(document)).toEqual({ controls: [], text: "" });
    } finally {
      shell.remove();
    }
  });

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Fills the visible New item field at the end of a long checklist (spec/app/notes/editor.md, "Story: Write a note")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    holdHomeRole(world);
    const items = Array.from({ length: 3_001 }, (_, index) => ({ t: `Private row ${index + 1}`, done: false }));
    world.notes.notes.unshift(note("inventory", "Inventory", "", world.now, { kind: "list", data: { items } }));
    const review = textReview(world.notes.owner, "fill-new-item", { type: "screen_fill", label: "New item", value: "Milk" });
    world.telephony.textReview = review;
    world.ask.metadata = [];
    const { alpha } = await openOver(fakeWorld(world), only("home", "assistant", "notice", "view:Notes"), { world, surface: { mode: "integrated" } });
    await coverLifted(alpha);
    await setAskFirst(alpha, false);
    await page.getByRole("button", { name: "Notes", exact: true }).click();
    await page.getByRole("button", { name: "Open Inventory", exact: true }).click();
    const next = page.getByRole("textbox", { name: "New item", exact: true });
    await expect.element(next).toBeEnabled();
    next.element().scrollIntoView({ block: "center" });
    const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
    await dock.getByRole("button", { name: "Open conversation" }).click();
    await dock.getByRole("textbox", { name: "Message Alpha" }).fill("Fill New item with Milk");
    world.ask.nextReplyChunks = ["Filling the pending item."];
    world.ask.nextActions = () => bindDirect(world, review);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "fill-new-item" }) as unknown]);
    const metadata = world.ask.metadata.at(-1);
    expect(metadata).toMatchObject({ screen: { view: "notes", truncated: true, controls: expect.arrayContaining([
      expect.objectContaining({ role: "field", label: "Item (3001)" }) as unknown,
      expect.objectContaining({ role: "field", label: "New item" }) as unknown,
    ]) as unknown } });
    expect(JSON.stringify(metadata)).not.toContain("Private row");
    if (!metadata || typeof metadata !== "object" || !("screen" in metadata)) throw new Error("Expected the checklist screen");
    expect(new TextEncoder().encode(JSON.stringify(metadata.screen)).byteLength).toBeLessThanOrEqual(8_192);
    await expect.element(next).toHaveValue("Milk");
    await expect.element(page.getByRole("textbox", { name: "Item", exact: true }).last()).toHaveValue("Private row 3001");
  });

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Reviews silent recording from the microphone prompt (spec/app/camera/index.md, "Story: Take photos and videos")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    holdHomeRole(world);
    world.camera.microphone = "denied";
    const review = textReview(world.notes.owner, "review-silent-recording", { type: "screen_press", label: "Record without sound" });
    world.telephony.textReview = review;
    world.ask.metadata = [];
    const { alpha, cameraRuntime } = await openCameraReady(world);
    await page.getByRole("radio", { name: "Video mode", exact: true }).click();
    const noSound = page.getByRole("alert", { name: "Mic off", exact: true }).getByRole("button", { name: "Record without sound", exact: true });
    await expect.element(noSound).toBeVisible();

    await page.getByRole("button", { name: "Open conversation", exact: true }).click();
    await page.getByRole("textbox", { name: "Message Alpha" }).fill("Press Record without sound");
    world.ask.nextReplyChunks = ["You can review starting this recording."];
    world.ask.nextActions = () => bindDirect(world, review);
    await page.getByRole("button", { name: "Send", exact: true }).click();

    const approve = page.getByRole("button", { name: "Approve", exact: true });
    await expect.element(approve).toBeVisible();
    expect(world.ask.metadata.at(-1)).toMatchObject({ screen: { view: "camera", controls: expect.arrayContaining([
      expect.objectContaining({ label: "Record without sound", role: "button", consequence: "outward" }) as unknown,
    ]) as unknown } });
    await expect.element(page.getByRole("timer", { name: "Recording", exact: true })).not.toBeInTheDocument();
    await page.getByRole("button", { name: "Decline", exact: true }).click();
    await expect.element(approve).not.toBeInTheDocument();
    await page.getByRole("button", { name: "Minimize chat", exact: true }).click();
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
    await expect.element(noSound).toBeEnabled();
    expect(review.claims).toEqual([]);
    expect(world.camera.savedVideos).toEqual([]);

    await noSound.click();
    await until(alpha, cameraRuntime, Camera, (state) => state.film.stage === "Running");
    await page.getByRole("button", { name: "Stop recording", exact: true }).click();
    await until(alpha, cameraRuntime, Camera, (state) => state.film.stage === "Saved");
    expect(world.camera.savedVideos).toHaveLength(1);
  });

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it.each(["photo", "video"] as const)('Opens Camera %s in Photos (spec/app/camera/index.md, "The last capture opens in Photos")', async (kind) => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    holdHomeRole(world);
    world.camera.galleryVolume = "external_primary";
    const label = `Open last ${kind}`;
    const review = textReview(world.notes.owner, "open-last-camera-capture", { type: "screen_press", label });
    world.telephony.textReview = review;
    world.ask.metadata = [];
    const { launcher, alpha, cameraRuntime } = await openCameraReady(world, "view:Photos");

    const image = world.photos.rows.find(({ name }) => name === "Camera.jpg")?.image;
    if (!image) throw new Error("The captured JPEG fixture is unavailable");
    const clip = new URL("./fakes/img/clip.webm", import.meta.url).href;
    const name = kind === "photo" ? "Last Camera fixture.jpg" : "Last Camera fixture.mp4";
    if (kind === "photo") {
      await page.getByRole("button", { name: "Take photo", exact: true }).click();
      world.photos.rows.unshift({ id: "m:external_primary:i:1", name, owned: true, kind: "image", image,
        width: 1280, height: 720, size: 10_000, date: 1795401800000, revision: "last-camera-fixture" });
    } else {
      await page.getByRole("radio", { name: "Video mode", exact: true }).click();
      await until(alpha, cameraRuntime, Camera, (state) => state.mode === "Video");
      await page.getByRole("button", { name: "Start recording", exact: true }).click();
      await until(alpha, cameraRuntime, Camera, (state) => state.film.stage === "Running");
      await page.getByRole("button", { name: "Stop recording", exact: true }).click();
      await until(alpha, cameraRuntime, Camera, (state) => state.film.stage === "Saved");
      const recording = world.photos.rows.find(({ id }) => id === "m:external_primary:v:1");
      if (recording === undefined) throw new Error("The saved video fixture is unavailable");
      Object.assign(recording, { name, path: clip });
    }
    await expect.element(page.getByRole("button", { name: label, exact: true })).toBeVisible();

    const read = Promise.withResolvers<void>();
    world.photos.readGate = read.promise;
    const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
    try {
      await dock.getByRole("button", { name: "Open conversation", exact: true }).click();
      await dock.getByRole("textbox", { name: "Message Alpha" }).fill(`Press ${label}`);
      world.ask.nextReplyChunks = ["Opening the Camera capture."];
      world.ask.nextActions = () => bindDirect(world, review);
      await dock.getByRole("button", { name: "Send", exact: true }).click();
      await until(alpha, alpha.runtime, Shell, (shell) => shell.trail.at(-1) === "Photos");
      await later(alpha, 400);
      expect(review.receipts).toEqual([]);
      expect(world.ask.metadata.at(-1)).toMatchObject({ screen: { view: "camera", controls: expect.arrayContaining([
        expect.objectContaining({ label, role: "button" }) as unknown,
      ]) as unknown } });
      expect(JSON.stringify(world.ask.metadata.at(-1))).not.toContain(name);
    } finally {
      read.resolve();
    }
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ operationId: "open-last-camera-capture", outcome: "applied" }) as unknown]);
    const viewer = document.querySelector("[data-alpha-view='Photos'] [data-alpha-subview='photos-viewer']");
    const draw = viewer?.querySelector(kind === "photo" ? "[data-alpha-photo-frame] img" : "video");
    if (draw instanceof HTMLImageElement && kind === "photo") {
      expect(draw.alt).toBe(name);
      expect(draw.currentSrc).toBe(image);
      expect(draw.naturalWidth).toBeGreaterThan(0);
    } else if (draw instanceof HTMLVideoElement && kind === "video") {
      expect(draw.currentSrc).toBe(clip);
      expect(draw.videoWidth).toBeGreaterThan(0);
    } else {
      throw new Error("Photos did not draw the matching Camera media");
    }
    await userEvent.keyboard("{Escape}");
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
    const back = page.getByRole("button", { name: "Back to Camera", exact: true });
    await expect.element(back).toBeVisible();
    await back.click();
    await expect.element(page.getByRole("button", { name: label, exact: true })).toBeVisible();
    expect(world.photos.promptCount).toBe(0);

    await launcher.close();
    const recentId = kind === "photo" ? "m:external_primary:i:1" : "m:external_primary:v:1";
    const recent = world.photos.rows.find(({ id }) => id === recentId);
    if (recent === undefined) throw new Error("Camera did not keep its capture in the native library");
    delete recent.path;
    delete world.photos.readGate;
    const cameraLibrary = kind === "photo" ? "full" : "denied";
    world.photos.access = { scope: cameraLibrary, images: cameraLibrary, videos: cameraLibrary };
    const standalone = await openOver(fakeWorld(world), only("view:Camera", "notice"), { world, surface: { mode: "app", view: "Camera" } });
    await expect.element(page.getByRole("button", { name: label, exact: true })).toBeEnabled();
    const last = () => suiteOffer()?.controls.find((control) => control.label === label);
    await expect.poll(last).toMatchObject({ role: "button", label, id: expect.any(String) as unknown });
    const snapshot = suiteOffer();
    const handle = snapshot?.controls.find((control) => control.label === label)?.id;
    const bridge = suiteBridge();
    if (!bridge || handle === undefined) throw new Error("Standalone Camera did not offer the retained capture");
    const libraryId = kind === "photo" ? recentId : "v:1";
    expect(JSON.stringify(snapshot)).not.toContain(libraryId);
    expect(bridge.prepareCameraCapture(handle)).toEqual({ kind, path: "", libraryId });
    expect(bridge.cameraCaptureCurrent(handle)).toBe(true);
    await standalone.close();
    expect(bridge.cameraCaptureCurrent(handle)).toBe(false);
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/shell/layers.md, "Pressing Ask Alpha inside the top layer keeps it open, and pressing the separate dock closes a top layer that leaves Ask Alpha usable"
  it('Asks inside the alarm draft (spec/app/clock/alarms.md, "Story: Manage my alarms")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    holdHomeRole(world);
    const saved = { id: "launcher-review-alarm", hour: 9, minute: 15, daysMask: 0, label: "Saved walk", sound: "radar", vibrate: true,
      enabled: false, snoozeMinutes: 10, phase: "idle", fireAtMs: 0, snoozeUntilMs: null, missed: false, revision: 1, updatedAtMs: world.now } as const;
    world.clock.alarms.push(saved);
    const review = textReview(world.notes.owner, "press-snooze-duration", { type: "screen_press", label: "20m" });
    world.telephony.textReview = review;
    const { alpha } = await open(world, only("home", "assistant", "notice", "view:Clock"));
    await coverLifted(alpha);
    await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Clock" })));
    await page.getByRole("tab", { name: "Alarms", exact: true }).click();
    await page.getByRole("button", { name: "Add alarm", exact: true }).click();
    const alarm = page.getByRole("dialog", { name: "New alarm", exact: true });
    const snooze = alarm.getByRole("combobox", { name: "Snooze duration", exact: true });
    await snooze.click();
    await expect.element(page.getByRole("option", { name: "10m", exact: true })).toHaveFocus();
    const choice = page.getByRole("dialog", { name: "Snooze duration", exact: true });
    expect(countClockSheets({ document })).toBe(1);
    const dock = choice.getByRole("region", { name: "Ask Alpha", exact: true });
    await expect.element(dock.getByRole("button", { name: "Open conversation" }), { timeout: 2_000 }).toBeVisible();

    await userEvent.keyboard("{ArrowDown}{Enter}");
    await expect.element(choice).not.toBeInTheDocument();
    await expect.element(snooze).toHaveFocus();
    await expect.element(snooze).toHaveTextContent("15m");
    await userEvent.keyboard("{ArrowDown}");
    const openComposer = async () => {
      await dock.getByRole("button", { name: "Open conversation" }).click();
      const field = dock.getByRole("textbox", { name: "Message Alpha" });
      await field.click();
      return field;
    };
    const composer = await openComposer();
    await userEvent.keyboard("keep this open");
    await expect.element(composer).toHaveValue("keep this open");
    await expect.element(choice.getByRole("option", { name: "15m", exact: true })).toHaveAttribute("aria-selected", "true");
    await composer.fill("");
    await userEvent.keyboard("{Escape}");
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
    await expect.element(choice).toBeVisible();
    await userEvent.keyboard("{Escape}");
    await expect.element(choice).not.toBeInTheDocument();
    await expect.element(snooze).toHaveFocus();

    await snooze.click();
    const fresh = await openComposer();
    const sameComposer = fresh.element();
    await fresh.fill("Press 20m");
    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Setting the draft snooze duration."];
    world.ask.nextActions = () => bindDirect(world, review);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "press-snooze-duration" }) as unknown]);
    const metadata = world.ask.metadata.at(-1);
    expect(metadata).toMatchObject({ screen: { view: "clock", layer: "Snooze duration" } });
    expect(metadata).toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "20m", role: "option" }) as unknown]) as unknown);
    await expect.element(choice).not.toBeInTheDocument();
    await expect.element(snooze).toHaveTextContent("20m");
    const draftDock = alarm.getByRole("region", { name: "Ask Alpha", exact: true });
    const draftComposer = draftDock.getByRole("textbox", { name: "Message Alpha", exact: true });
    await expect.element(draftComposer, { timeout: 2_000 }).toBeVisible();
    expect(draftComposer.element()).toBe(sameComposer);
    const draftLabel = alarm.getByRole("textbox", { name: "Alarm label", exact: true });
    const draftMinute = alarm.getByLabelText("Selected minute", { exact: true });
    const askFrom = async (
      at: typeof draftDock, id: string,
      operation: Extract<Parameters<typeof alsoPending>[2], { type: "screen_fill" | "screen_press" }>,
      outcome: "applied" | "failed" = "applied",
      prompt = operation.type === "screen_fill" ? `Fill ${operation.label} with ${operation.value}` : `Press ${operation.label}`,
    ) => {
      const count = review.receipts.length;
      world.ask.nextReplyChunks = ["Changing the alarm draft."];
      world.ask.nextActions = () => {
        alsoPending(review, id, operation, lastOwnerTurn(world).messageId);
        return [directProposal(id)];
      };
      await at.getByRole("textbox", { name: "Message Alpha", exact: true }).fill(prompt);
      await at.getByRole("button", { name: "Send", exact: true }).click();
      await deviceReceipts(alpha, review).toHaveLength(count + 1);
      expect(review.receipts.at(-1)).toMatchObject({ outcome, operationId: id,
        ...(outcome === "failed" ? { code: NOT_DISPATCHED } : {}),
      });
      return world.ask.metadata?.at(-1);
    };
    const alarmScreen = { view: "clock", layer: "New alarm" };
    const fillLabel = await askFrom(draftDock, "fill-alarm-label", { type: "screen_fill", label: "Alarm label", value: "Morning walk" });
    expect(fillLabel).toMatchObject({ screen: { ...alarmScreen, controls: expect.arrayContaining([
      expect.objectContaining({ role: "field", label: "Alarm label" }) as unknown,
      expect.objectContaining({ role: "button", label: "Save", consequence: "outward" }) as unknown,
    ]) as unknown } });
    await expect.element(draftLabel).toHaveValue("Morning walk");
    await expect.element(draftMinute).toHaveTextContent("00");
    const advance = await askFrom(draftDock, "press-increase-minute", { type: "screen_press", label: "Increase minute" });
    expect(advance).toMatchObject({ screen: { ...alarmScreen, controls: expect.arrayContaining([
      expect.objectContaining({ role: "field", label: "Alarm label" }) as unknown,
      expect.objectContaining({ role: "button", label: "Increase minute" }) as unknown,
    ]) as unknown } });
    expect(JSON.stringify(advance)).not.toContain("Morning walk");
    await expect.element(draftLabel).toHaveValue("Morning walk");
    await expect.element(draftMinute).toHaveTextContent("01");

    const sound = alarm.getByRole("combobox", { name: "Alarm sound", exact: true });
    sound.element().scrollIntoView({ block: "center" });
    const pressSound = { type: "screen_press", label: "Alarm sound" } as const;
    const read = screenVisit(screenShown("clock", 1, false, true, false), "What controls are visible?");
    expect(screenRunNow(pressSound, false, read)).toBe("ControlNotRun");
    const openSound = await askFrom(draftDock, "open-alarm-sound", pressSound);
    expect(openSound).toMatchObject({ screen: { ...alarmScreen, controls: expect.arrayContaining([
      { role: "button", label: "Alarm sound" },
      expect.objectContaining({ role: "field", label: "Snooze duration", value: "20m" }) as unknown,
    ]) as unknown } });
    const soundChoices = page.getByRole("dialog", { name: "Alarm sound", exact: true });
    const soundDock = soundChoices.getByRole("region", { name: "Ask Alpha", exact: true });
    const soundComposer = soundDock.getByRole("textbox", { name: "Message Alpha", exact: true });
    await expect.element(soundComposer).toBeVisible();
    expect(soundComposer.element()).toBe(sameComposer);
    const chooseSound = await askFrom(soundDock, "press-chime", { type: "screen_press", label: "Chime" });
    expect(chooseSound).toMatchObject({ screen: { view: "clock", layer: "Alarm sound", controls: expect.arrayContaining([
      expect.objectContaining({ role: "option", label: "Chime" }) as unknown,
    ]) as unknown } });
    await expect.element(soundChoices).not.toBeInTheDocument();
    await expect.element(sound).toHaveTextContent("Chime");
    await askFrom(draftDock, "tap-alarm-button", pressSound, "applied", "Tap the Alarm sound button.");
    await expect.element(soundChoices.getByRole("option", { name: "Chime", exact: true })).toHaveAttribute("aria-selected", "true");
    await askFrom(soundDock, "close-tapped-alarm-sound", { type: "screen_press", label: "Close Alarm sound" });
    await expect.element(sound).toHaveTextContent("Chime");
    const closedSound = await askFrom(draftDock, "fill-alarm-sound", { type: "screen_fill", label: "Alarm sound", value: "Pulse" });
    expect(closedSound).toMatchObject({ screen: { ...alarmScreen, controls: expect.arrayContaining([
      expect.objectContaining({ role: "field", label: "Alarm sound", value: "Chime" }) as unknown,
    ]) as unknown } });
    await expect.element(sound).toHaveTextContent("Pulse");
    await expect.element(soundChoices).not.toBeInTheDocument();
    await askFrom(draftDock, "refuse-alarm-sound-prefix", { type: "screen_fill", label: "Alarm sound", value: "Ra" }, "failed");
    await expect.element(sound).toHaveTextContent("Pulse");
    await sound.click();
    await expect.element(soundChoices.getByRole("option", { name: "Pulse", exact: true })).toHaveAttribute("aria-selected", "true");
    await askFrom(soundDock, "close-alarm-sound", { type: "screen_press", label: "Close Alarm sound" });
    await expect.element(soundChoices).not.toBeInTheDocument();
    await expect.element(sound).toHaveTextContent("Pulse");
    snooze.element().scrollIntoView({ block: "center" });
    await askFrom(draftDock, "open-alarm-snooze", { type: "screen_press", label: "Snooze duration" });
    await expect.element(choice.getByRole("option", { name: "20m", exact: true })).toHaveAttribute("aria-selected", "true");
    await askFrom(dock, "close-alarm-snooze", { type: "screen_press", label: "Close Snooze duration" });
    await expect.element(choice).not.toBeInTheDocument();
    await expect.element(snooze).toHaveTextContent("20m");
    await expect.element(draftLabel).toHaveValue("Morning walk");
    expect(world.clock.alarms).toEqual([saved]);
    await alarm.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(alarm).not.toBeInTheDocument();
    expect(countClockSheets({ document })).toBe(0);
    const row = page.getByRole("button", { name: /^Edit alarm .*Saved walk$/u });
    const openSavedAlarm = async () => {
      const minimize = page.getByRole("region", { name: "Ask Alpha", exact: true })
        .getByRole("button", { name: "Minimize chat", exact: true });
      if (minimize.query() !== null) await minimize.click({ timeout: 4_000 });
      await expect.element(minimize).not.toBeInTheDocument();
      await row.click({ timeout: 4_000 });
    };
    await openSavedAlarm();
    const savedDraft = page.getByRole("dialog", { name: "Edit alarm", exact: true });
    const savedLabel = savedDraft.getByRole("textbox", { name: "Alarm label", exact: true });
    const savedDock = savedDraft.getByRole("region", { name: "Ask Alpha", exact: true });
    await expect.element(savedLabel).toHaveValue(saved.label);
    await setAskFirst(alpha, false);
    const approveChange = savedDock.getByRole("button", { name: "Approve", exact: true });
    const reviewSaved = async (id: string, operation: Extract<Parameters<typeof alsoPending>[2], { type: "screen_fill" | "screen_press" }>) => {
      await until(alpha, assistant.runtime(alpha), Conversation, (state) => state.turn.reply === "Complete");
      const open = savedDock.getByRole("button", { name: "Open conversation" });
      if (open.query() !== null) await open.click();
      const pending = textReview(world.notes.owner, id, operation);
      world.telephony.textReview = pending;
      world.ask.nextReplyChunks = ["Review the alarm draft change."];
      world.ask.nextActions = () => bindDirect(world, pending);
      const prompt = operation.type === "screen_fill" ? `Fill ${operation.label} with ${operation.value || '""'}` : `Press ${operation.label}`;
      await savedDock.getByRole("textbox", { name: "Message Alpha" }).fill(prompt);
      await savedDock.getByRole("button", { name: "Send", exact: true }).click();
      await expect.element(approveChange).toBeVisible();
      return pending;
    };
    savedLabel.element().scrollIntoView({ block: "center" });
    const clearLabel = async (id: string) => {
      const pending = await reviewSaved(id, { type: "screen_fill", label: "Alarm label", value: "" });
      await expect.element(savedDock.getByText("Clear alarm label?", { exact: true })).toBeVisible();
      await expect.element(savedLabel).toHaveValue(saved.label);
      return pending;
    };
    const declinedClear = await clearLabel("decline-clear-alarm-label");
    await savedDock.getByRole("button", { name: "Decline", exact: true }).click();
    await expect.element(approveChange).not.toBeInTheDocument();
    await expect.element(savedLabel).toHaveValue(saved.label);
    expect(declinedClear.claims).toEqual([]);
    const cleared = await clearLabel("approve-clear-alarm-label");
    await approveChange.click();
    await deviceReceipts(alpha, cleared).toEqual([expect.objectContaining({ outcome: "applied", operationId: "approve-clear-alarm-label" }) as unknown]);
    await expect.element(savedLabel).toHaveValue("");
    expect(world.clock.alarms).toEqual([saved]);
    await savedLabel.fill(saved.label);
    savedLabel.element().scrollIntoView({ block: "center" });
    const relabel = await reviewSaved("fill-saved-alarm-label", { type: "screen_fill", label: "Alarm label", value: "A different walk" });
    const offeredLabel = world.ask.metadata.at(-1);
    expect(offeredLabel).toMatchObject({ screen: { view: "clock", layer: "Edit alarm", controls: expect.arrayContaining([
      { role: "field", label: "Alarm label", consequence: "destructive" },
    ]) as unknown } });
    expect(JSON.stringify(offeredLabel)).not.toContain(saved.label);
    await expect.element(savedLabel).toHaveValue(saved.label);
    await approveChange.click();
    await deviceReceipts(alpha, relabel).toEqual([expect.objectContaining({ outcome: "applied", operationId: "fill-saved-alarm-label" }) as unknown]);
    await expect.element(savedLabel).toHaveValue("A different walk");
    expect(world.clock.alarms).toEqual([saved]);
    const reviewDiscard = async (id: string) => {
      const discard = await reviewSaved(id, { type: "screen_press", label: "Cancel" });
      expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toContain("A different walk");
      await expect.element(savedDock.getByText("Discard alarm changes?", { exact: true })).toBeVisible();
      await expect.element(savedLabel).toHaveValue("A different walk");
      return discard;
    };
    const declined = await reviewDiscard("decline-alarm-discard");
    await savedDock.getByRole("button", { name: "Decline", exact: true }).click();
    await expect.element(approveChange).not.toBeInTheDocument();
    await expect.element(savedLabel).toHaveValue("A different walk");
    expect(declined.claims).toEqual([]);
    const approved = await reviewDiscard("approve-alarm-discard");
    await approveChange.click();
    await deviceReceipts(alpha, approved).toEqual([expect.objectContaining({ outcome: "applied", operationId: "approve-alarm-discard" }) as unknown]);
    await expect.element(savedDraft).not.toBeInTheDocument();
    await openSavedAlarm();
    await expect.element(savedLabel).toHaveValue(saved.label);
    await savedDraft.getByRole("button", { name: "Increase minute", exact: true }).click();
    const savedMinute = savedDraft.getByLabelText("Selected minute", { exact: true });
    await expect.element(savedMinute).toHaveTextContent("16");
    const reviewedSave = await reviewSaved("approve-alarm-save", { type: "screen_press", label: "Save" });
    await expect.element(savedDock.getByText("Save this alarm's edited time. It will stay off.", { exact: true })).toBeVisible();
    expect(world.clock.alarms).toEqual([saved]);
    await approveChange.click();
    await deviceReceipts(alpha, reviewedSave).toEqual([expect.objectContaining({ outcome: "applied", operationId: "approve-alarm-save" }) as unknown]);
    await expect.element(savedDraft).not.toBeInTheDocument();
    await openSavedAlarm();
    await expect.element(savedMinute).toHaveTextContent("16");
    await expect.element(savedLabel).toHaveValue(saved.label);
    await savedDraft.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.poll(() => world.clock.alarms[0]).toMatchObject({ id: saved.id, minute: 16, revision: 2, enabled: false, fireAtMs: null });
  }, 45_000);

  // spec/app/assistant/attachments.md, "Each file is checked against its limits: an image is made to fit, audio and video never go, and the message's files fit together"
  it('Fits a large screenshot in chat (spec/app/assistant/attachments.md, "Story: Choose files to attach")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    holdHomeRole(world);
    world.ask.spokenFiles = [];
    const canvas = document.createElement("canvas");
    canvas.width = 512;
    canvas.height = 512;
    const context = canvas.getContext("2d");
    if (!context) throw new Error("Missing canvas");
    const pixels = context.createImageData(canvas.width, canvas.height);
    const colors = new Uint32Array(pixels.data.buffer);
    for (let i = 0; i < colors.length; i++) colors[i] = Math.imul(i ^ (i >>> 5), i + 1) | 0xff000000;
    context.putImageData(pixels, 0, 0);
    const data = canvas.toDataURL().split(",")[1] ?? "";
    expect(data.length).toBeGreaterThan(262144);
    const shot = { id: "saved", name: "Screen.png", mimeType: "image/png", data };
    const device = plugins(world, services(world)).AlphaDevice;
    let pending = true;
    const AlphaDevice: Faked = (emit, cleanup) => ({
      ...device?.(emit, cleanup),
      hasPendingScreenshot: () => Promise.resolve({ pending }),
      peekPendingScreenshot: () => Promise.resolve({ screenshot: pending ? shot : null }),
      acknowledgePendingScreenshot: () => {
        pending = false;
        return Promise.resolve({ acknowledged: true });
      },
    });
    const { alpha } = await openOver(fakeWorld(world, { nativePlugins: { AlphaDevice } }), only("home", "assistant", "notice"), world);
    await coverLifted(alpha);
    await expect.element(page.getByRole("button", { name: "Preview Screen.jpg" })).toBeVisible();
    expect(world.ask.spokenFiles).toHaveLength(0);
    await page.getByRole("button", { name: "Send", exact: true }).click();
    await expect.poll(() => world.ask.spokenFiles).toHaveLength(1);
    const sent = world.ask.spokenFiles.at(0)?.images;
    expect(sent).toMatchObject([{ name: "Screen.jpg", mimeType: "image/jpeg" }]);
    const image = sent?.[0];
    if (!image || typeof image !== "object" || !("data" in image) || typeof image.data !== "string") throw new Error("Missing picture");
    const frame = JSON.stringify({ texts: [`data:image/jpeg;base64,${image.data}`] });
    expect(frame.length).toBeLessThanOrEqual(262144);
    const bitmap = await createImageBitmap(new Blob([Uint8Array.from(atob(image.data), (char) => char.charCodeAt(0))], { type: "image/jpeg" }));
    expect([bitmap.width, bitmap.height]).toEqual([512, 512]);
    bitmap.close();
  });

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
  it('Works the World Clock city search (spec/app/clock/world.md, "Story: Track times around the world")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    holdHomeRole(world);
    const review = textReview(world.notes.owner, "fill-city-search", { type: "screen_fill", label: "Search cities", value: "Tokyo" });
    world.telephony.textReview = review;
    const { alpha } = await open(world, only("home", "assistant", "notice", "view:Clock"));
    await coverLifted(alpha);
    await setAskFirst(alpha, false);
    await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Clock" })));

    const worldTab = page.getByRole("tab", { name: "World", exact: true });
    await expect.element(worldTab).toHaveAttribute("aria-selected", "true");
    const worldClock = page.getByRole("region", { name: "World Clock", exact: true });
    const pinnedPane = worldClock.element();
    await page.getByRole("button", { name: "Add city", exact: true }).click();
    const sheet = page.getByRole("dialog", { name: "Add city", exact: true });
    const search = sheet.getByRole("searchbox", { name: "Search cities", exact: true });
    const london = sheet.getByRole("button", { name: /^London\b/ });
    await expect.element(search).toHaveValue("");
    await expect.element(london).toBeInTheDocument();

    const dock = sheet.getByRole("region", { name: "Ask Alpha", exact: true });
    await dock.getByRole("button", { name: "Open conversation" }).click();
    const composer = dock.getByRole("textbox", { name: "Message Alpha" });
    await composer.click();
    await page.viewport(390, 540);
    await userEvent.keyboard("Fill Search cities with Tokyo");
    await expect.element(composer).toHaveValue("Fill Search cities with Tokyo");
    await expect.element(search).toHaveValue("");
    await expect.element(sheet).toBeVisible();
    expect(countClockSheets({ document })).toBe(1);

    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Searching for Tokyo."];
    world.ask.nextActions = () => bindDirect(world, review);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "fill-city-search" }) as unknown]);
    const metadata = world.ask.metadata.at(-1);
    expect(metadata).toMatchObject({ screen: { view: "clock", layer: "Add city", truncated: false } });
    expect(metadata).toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "Search cities", role: "field" }) as unknown]) as unknown);
    await expect.element(search).toHaveValue("Tokyo");
    await expect.poll(() => hitAtCenter(search.element())[0]).toBe(search.element());
    const log = dock.getByRole("log");
    const answer = log.getByRole("article", { name: "Alpha", exact: true });
    const reply = answer.getByText("Filled “Search cities”.", { exact: true });
    await expect.element(reply).toBeVisible();
    await expect.element(answer).not.toHaveTextContent("Tokyo");
    await expect.poll(() => {
      const line = reply.element().getBoundingClientRect();
      const viewport = log.element().getBoundingClientRect();
      return line.top >= viewport.top && line.bottom <= viewport.bottom && line.bottom <= composer.element().getBoundingClientRect().top;
    }).toBe(true);
    await page.viewport(390, 844);
    await expect.element(sheet.getByRole("button", { name: /^Tokyo\b/ })).toBeVisible();
    await expect.element(london).not.toBeInTheDocument();
    expect(world.clock.world).toEqual([]);
    const picker = sheet.element();
    const close = { type: "screen_press", label: "Close add city" } as const;
    const askClose = async (id: string) => {
      world.ask.nextReplyChunks = ["Returning to World Clock."];
      world.ask.nextActions = () => { alsoPending(review, id, close, lastOwnerTurn(world).messageId); return [directProposal(id)]; };
      await composer.fill("Press Close add city");
      await dock.getByRole("button", { name: "Send", exact: true }).click();
    };
    const held = Promise.withResolvers<void>();
    const priorReads = review.pendingReads;
    review.proposalsGate = held.promise;
    try {
      await askClose("launcher-city-search-retired-close");
      await expect.poll(() => review.pendingReads).toBeGreaterThan(priorReads);
      await search.fill("London");
      await expect.element(london).toBeVisible();
      expect(sheet.element()).toBe(picker);
    } finally {
      review.proposalsGate = undefined;
      held.resolve();
    }
    await until(alpha, assistant.runtime(alpha), Conversation, (state) => state.turn.reply === "Complete");
    await later(alpha, 150);
    expect(review.claims).not.toContain("launcher-city-search-retired-close");
    await expect.element(search).toHaveValue("London");
    await askClose("launcher-city-search-current-close");
    await deviceReceipts(alpha, review).toEqual([
      expect.objectContaining({ outcome: "applied", operationId: "fill-city-search" }),
      expect.objectContaining({ outcome: "applied", operationId: "launcher-city-search-current-close" }),
    ]);
    await expect.element(sheet).not.toBeInTheDocument();
    expect(picker.isConnected).toBe(false);
    await expect.element(worldTab).toHaveAttribute("aria-selected", "true");
    expect(world.clock.world).toEqual([]);
    await openAfterAskSheet(alpha, page.getByRole("button", { name: "Add city", exact: true }));
    await expect.element(search).toHaveValue("");
    await dock.getByRole("button", { name: "Open conversation" }).click();
    await dismissAskAndSheet(alpha, sheet);
    await page.getByRole("button", { name: "Add city", exact: true }).click();
    await search.fill("Japan");
    await expect.element(sheet.getByRole("button", { name: /^Osaka\b/ })).toBeEnabled();
    await dock.getByRole("button", { name: "Open conversation" }).click();
    const pinOsaka = { type: "screen_press", label: "Add city in result position 2" } as const;
    world.ask.nextReplyChunks = ["Adding the second city."];
    world.ask.nextActions = () => {
      alsoPending(review, "launcher-city-search-add-result", pinOsaka, lastOwnerTurn(world).messageId);
      return [directProposal("launcher-city-search-add-result")];
    };
    await composer.fill("Press Add city in result position 2");
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await deviceReceipts(alpha, review).toEqual([
      expect.objectContaining({ outcome: "applied", operationId: "fill-city-search" }),
      expect.objectContaining({ outcome: "applied", operationId: "launcher-city-search-current-close" }),
      expect.objectContaining({ outcome: "applied", operationId: "launcher-city-search-add-result" }),
    ]);
    await expect.element(sheet).not.toBeInTheDocument();
    await expect.element(worldClock.getByRole("button", { name: "Osaka options", exact: true })).toBeVisible();
    await expect.element(worldClock.getByRole("button", { name: "Tokyo options", exact: true })).not.toBeInTheDocument();
    expect(worldClock.element()).toBe(pinnedPane);
    await openAfterAskSheet(alpha, page.getByRole("button", { name: "Add city", exact: true }));
    await search.fill("Tokyo");
    await sheet.getByRole("button", { name: /^Tokyo\b/ }).click();
    await expect.element(sheet).not.toBeInTheDocument();
    const cards = () => Array.from(pinnedPane.querySelectorAll("button[aria-label$=' options']"));
    const [osaka, tokyo] = cards();
    expect(cards().map((button) => button.getAttribute("aria-label"))).toEqual(["Osaka options", "Tokyo options"]);
    const mainDock = page.getByRole("region", { name: "Ask Alpha", exact: true });
    await mainDock.getByRole("button", { name: "Open conversation" }).click();
    const pressFrom = async (from: typeof mainDock, id: string, label: string) => {
      world.ask.nextReplyChunks = ["Working in World Clock."];
      world.ask.nextActions = () => {
        alsoPending(review, id, { type: "screen_press", label }, lastOwnerTurn(world).messageId);
        return [directProposal(id)];
      };
      await from.getByRole("textbox", { name: "Message Alpha" }).fill(`Press ${label}`);
      await from.getByRole("button", { name: "Send", exact: true }).click();
    };
    await pressFrom(mainDock, "launcher-world-city-options", "Tokyo options");
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ outcome: "applied", operationId: "launcher-world-city-options" }));
    const options = page.getByRole("menu", { name: "Tokyo options", exact: true });
    await expect.element(options.getByRole("menuitem", { name: "Move up", exact: true })).toBeVisible();
    expect(options.element().querySelector("[data-alpha-menu-dock], [data-alpha-assistant-in-layer]")).toBeNull();
    const menu = screenReadCommand("Which panel is open?", screenShown("clock", 1, false, true, false));
    if (!menu) throw new Error("Expected the open city menu");
    const panelAnswer = screenReadReply(menu, true);
    expect(panelAnswer).toContain("City options");
    expect(panelAnswer).toContain("Move up");
    expect(panelAnswer).not.toMatch(/Osaka|clock-city-options/u);
    const atTokyo = screenShown("clock", 1, false, true, false);
    const cityMenu = screenReadCommand("What menu is open?", atTokyo);
    if (!cityMenu) throw new Error("Expected the city menu title");
    expect(screenReadReply(cityMenu, true)).toBe("City options is open.");
    expect(screenReadReply(cityMenu, false)).not.toContain("City options");
    expect(screenReadCommand("What menu is open and press Remove", atTokyo)).toBeUndefined();
    await options.getByRole("menuitem", { name: "Move up", exact: true }).click();
    await expect.element(options).not.toBeInTheDocument();
    expect(screenReadReply(menu, true)).not.toContain("City options");
    expect(cards()).toEqual([tokyo, osaka]);
    await pressFrom(mainDock, "launcher-world-first-options", "Tokyo options");
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ outcome: "applied", operationId: "launcher-world-first-options" }));
    await expect.element(options.getByRole("menuitem", { name: "Move down", exact: true })).toBeVisible();
    expect(screenReadReply(cityMenu, true)).not.toContain("City options");
    await pressFrom(mainDock, "launcher-world-move-down", "Move down");
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ outcome: "applied", operationId: "launcher-world-move-down" }));
    await expect.element(options).not.toBeInTheDocument();
    expect(cards()).toEqual([osaka, tokyo]);
  });

  // spec/app/home/index.md, "Story: What Alpha's agent may do on Home"
  it('Works the portrait Home edit bar (spec/app/home/index.md, "Story: Edit Home")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    holdHomeRole(world);
    const kept = written([{ tag: "Own", view: "Notes" }]);
    localStorage.setItem(savedKey, kept);
    const review = textReview(world.notes.owner, "portrait-open-add", { type: "screen_press", label: "Add to Home" });
    const { alpha, add } = await openHomeEditBar(world, review);
    const done = page.getByRole("button", { name: "Done", exact: true });
    await expect.element(add).toBeEnabled();
    const ask = page.getByRole("region", { name: "Ask Alpha", exact: true });
    const openAsk = async () => {
      await ask.getByRole("button", { name: "Open conversation" }).click();
      await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Sheet");
    };
    await openAsk();
    await expect.poll(() => seeScreen(document)?.controls
      .filter(({ control }) => ["Add to Home", "Done", "Notes"].includes(control.label))
      .map(({ control }) => control), { timeout: 3_000 }).toEqual([
      { role: "button", label: "Add to Home" },
      { role: "button", label: "Done" },
      { role: "button", label: "Notes", disabled: true },
    ]);
    expect(document.querySelector('[data-home-tile="view:Notes"]')?.closest("[inert]")).toBeInstanceOf(HTMLElement);
    for (const locator of [add, done]) {
      const control = locator.element();
      const { x, y } = centerOf(control);
      expect(document.elementFromPoint(x, y)?.closest("button")).toBe(control);
    }
    const askFor = async (label: string, dock = ask) => {
      const composer = dock.getByRole("textbox", { name: "Message Alpha" });
      await composer.click();
      await userEvent.keyboard(`Press ${label}`);
      world.ask.nextReplyChunks = [`Pressing ${label}.`];
      world.ask.nextActions = () => bindDirect(world, review);
      await dock.getByRole("button", { name: "Send", exact: true }).click();
    };
    await askFor("Add to Home");
    const shelf = page.getByRole("dialog", { name: "Add to Home", exact: true });
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "portrait-open-add" })]);
    await expect.element(shelf).toBeVisible();
    await userEvent.keyboard("{Escape}");
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
    await expect.element(shelf).toBeVisible();
    await userEvent.keyboard("{Escape}");
    await expect.element(shelf).not.toBeInTheDocument();
    await openAsk();
    Object.assign(review.proposal, { id: "portrait-reopen-add", state: "pending" });
    await askFor("Add to Home");
    await deviceReceipts(alpha, review).toEqual([
      expect.objectContaining({ outcome: "applied", operationId: "portrait-open-add" }),
      expect.objectContaining({ outcome: "applied", operationId: "portrait-reopen-add" }),
    ]);
    await expect.element(shelf.getByRole("button", { name: "Close Add to Home", exact: true })).toBeEnabled();
    Object.assign(review.proposal, { id: "portrait-close-add", state: "pending" });
    review.proposal.payload.operation = { type: "screen_press", label: "Close Add to Home" };
    await askFor("Close Add to Home", shelf.getByRole("region", { name: "Ask Alpha", exact: true }));
    const appliedOps = (...ids: readonly string[]): unknown[] => ids.map((operationId): unknown => expect.objectContaining({ outcome: "applied", operationId }));
    await deviceReceipts(alpha, review).toEqual(appliedOps("portrait-open-add", "portrait-reopen-add", "portrait-close-add"));
    await expect.element(shelf).not.toBeInTheDocument();
    await expect.element(add).toBeEnabled();
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Sheet");
    expect(localStorage.getItem(savedKey)).toBe(kept);
    Object.assign(review.proposal, { id: "portrait-home-done", state: "pending" });
    review.proposal.payload.operation = { type: "screen_press", label: "Done" };
    await askFor("Done");
    await deviceReceipts(alpha, review).toEqual(appliedOps("portrait-open-add", "portrait-reopen-add", "portrait-close-add", "portrait-home-done"));
    await expect.element(done).not.toBeInTheDocument();
    expect(localStorage.getItem(savedKey)).toBe(kept);
  });

  // spec/app/home/index.md, "Story: What Alpha's agent may do on Home"
  it('Adds an app from portrait Add to Home (spec/app/home/index.md, "Story: Edit Home")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    holdHomeRole(world);
    const views = ["Inbox", "Telegram", "Slack", "Signal", "Calendar", "Clock", "Reminders", "Browser", "Camera", "Photos", "Maps", "Notes", "Drive", "Workflows", "Settings", "Wallet", "Phone", "Messages"] as const;
    const kept = views.map((view) => ({ tag: "Own" as const, view }));
    localStorage.setItem(savedKey, written(kept));
    const review = textReview(world.notes.owner, "portrait-add-files-old", { type: "screen_press", label: "Files" });
    const { alpha, home, add } = await openHomeEditBar(world, review);
    await expect.element(add).toBeEnabled();
    await add.click();
    const sheet = page.getByRole("dialog", { name: "Add to Home", exact: true });
    const files = sheet.getByRole("button", { name: "Files", exact: true });
    const dock = sheet.getByRole("region", { name: "Ask Alpha", exact: true });
    await expect.element(files).toBeEnabled();
    await expect.element(dock).toBeVisible();
    const askForFiles = async () => {
      const visit = sheet.element();
      await dock.getByRole("button", { name: "Open conversation" }).click();
      const composer = dock.getByRole("textbox", { name: "Message Alpha" });
      await composer.click();
      await userEvent.keyboard("Press Files");
      await expect.element(composer).toHaveValue("Press Files");
      expect(sheet.element()).toBe(visit);
      expect(localStorage.getItem(savedKey)).toBe(written(kept));
      world.ask.nextReplyChunks = ["Adding Files."];
      world.ask.nextActions = () => bindDirect(world, review);
      await dock.getByRole("button", { name: "Send", exact: true }).click();
    };
    const turns: NonNullable<typeof world.ask.metadata> = [];
    world.ask.metadata = turns;
    const first = sheet.element();
    const beforeReads = review.pendingReads;
    await withHeldProposals(alpha, review, async () => {
      await askForFiles();
      await expect.poll(() => review.pendingReads).toBeGreaterThan(beforeReads);
      await dismissAskAndSheet(alpha, sheet);
      await add.click();
      await expect.element(files).toBeEnabled();
      expect(sheet.element()).not.toBe(first);
    });
    expect(review.claims).not.toContain("portrait-add-files-old");
    expect(localStorage.getItem(savedKey)).toBe(written(kept));
    Object.assign(review.proposal, { id: "portrait-add-files", state: "pending" });
    await askForFiles();
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "portrait-add-files" })]);
    expect(turns.at(-1)).toMatchObject({ screen: { view: "home", layer: "Add to Home", controls: expect.arrayContaining([
      expect.objectContaining({ role: "button", label: "Files" }) as unknown,
    ]) as unknown } });
    expect(turns.at(-1)).toHaveProperty("screen.controls", expect.not.arrayContaining([expect.objectContaining({ label: "Done" })]));
    await expect.element(sheet).not.toBeInTheDocument();
    await expect.poll(() => localStorage.getItem(savedKey)).toBe(written([...kept, { tag: "Own", view: "Files" }]));
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Sheet");
    await userEvent.keyboard("{Escape}");
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
    await expect.element(home.getByRole("button", { name: "Files", exact: true })).toBeVisible();
  });

  it('Tracks pinned cities in packaged Clock (spec/app/clock/world.md, "Story: Track times around the world")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    const pinned = [
      { id: "city-54", city: "Rome", region: "Italy", timeZone: "Europe/Rome", order: 0 },
      { id: "city-45", city: "Paris", region: "France", timeZone: "Europe/Paris", order: 1 },
    ];
    world.clock.world = pinned;
    world.clock.version = 1;
    await openOver(fakeWorld(world), only("view:Clock", "notice"), { world, surface: { mode: "app", view: "Clock" } });
    const add = page.getByRole("button", { name: "Add city", exact: true });
    const worldClock = page.getByRole("region", { name: "World Clock", exact: true });
    await expect.element(worldClock.getByRole("button", { name: "Paris options", exact: true })).toBeVisible();
    const retainedWorld = worldClock.element();
    const worldButtons = () => Array.from(retainedWorld.querySelectorAll("button[aria-label$=' options']"), (button) => button.getAttribute("aria-label"));
    expect(worldButtons()).toEqual(["Rome options", "Paris options"]);
    await expect.element(add).toBeVisible();
    await expect.poll(() => suiteOffer()?.layer).toBe("clock-world");
    const optionsItem = page.getByRole("menuitem", { name: "Select", exact: true });
    await actThin("Clock options");
    await expect.element(optionsItem).toBeVisible();
    const options = suiteOffer();
    expect(options).toMatchObject({ layer: "clock-options", controls: [{ role: "button", label: "Select", id: expect.any(String) as unknown }] });
    await userEvent.keyboard("{Escape}");
    await expect.element(optionsItem).not.toBeInTheDocument();
    await page.getByRole("button", { name: "Clock options", exact: true }).click();
    await expect.element(optionsItem).toBeVisible();
    expect(suiteBridge()?.perform(options?.controls[0]?.id ?? "")).toBe("refused");
    await actThin("Select");
    const rome = worldClock.getByRole("checkbox", { name: "Select Rome", exact: true });
    await expect.element(rome).toBeVisible();
    const empty = suiteOffer();
    expect(empty).toMatchObject({ layer: "clock-selection-empty", controls: [{ role: "button", label: "Done", id: expect.any(String) as unknown }] });
    await rome.click();
    await expect.element(page.getByRole("button", { name: "Delete selected" })).toBeEnabled();
    expect(suiteBridge()?.perform(empty?.controls[0]?.id ?? "")).toBe("refused");
    expect(suiteOffer()).toMatchObject({ layer: "clock-selection", controls: [] });
    await rome.click();
    await actThin("Done");
    await expect.element(rome).not.toBeInTheDocument();
    expect([suiteOffer()?.layer, world.clock.world, worldClock.element() === retainedWorld]).toEqual(["clock-world", pinned, true]);
    const sheet = page.getByRole("dialog", { name: "Add city", exact: true });
    const close = sheet.getByRole("button", { name: "Close add city", exact: true });
    const search = sheet.getByRole("searchbox", { name: "Search cities", exact: true });
    const staleAdd = suiteOffer()?.controls.find(({ label }) => label === "Add city")?.id ?? "";
    expect(staleAdd).not.toBe("");
    await add.click();
    await expect.element(search).toBeVisible();
    await close.click();
    await expect.element(sheet).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(staleAdd)).toBe("refused");
    const opened = await actThin("Add city");
    await expect.element(search).toHaveValue("");
    expect(suiteBridge()?.perform(opened)).toBe("refused");
    const london = sheet.getByRole("button", { name: /^London\b/ });
    const firstCity = sheet.getByRole("button", { name: /^New York\b/ });
    const resultLabel = (position: number) => `Add city in result position ${position}`;
    const resultControl = (position: number, offer = suiteOffer()) => offer?.controls.find(({ label }) => label === resultLabel(position));
    await expect.element(close).toBeEnabled();
    await expect.element(search).toBeVisible();
    await expect.element(search).toHaveFocus();
    await expect.element(london).toBeVisible();
    await expect.element(firstCity).toBeEnabled();
    await expect.poll(() => resultControl(1)?.id).toBeDefined();
    const picker = suiteOffer();
    expect(picker).toMatchObject({ view: "clock", layer: "clock-add-city", controls: expect.arrayContaining([
      { id: expect.any(String) as unknown, role: "button", label: "Close add city" },
      { id: expect.any(String) as unknown, role: "field", label: "Search cities" },
      { id: expect.any(String) as unknown, role: "button", label: resultLabel(1) },
    ]) as unknown });
    expect(JSON.stringify(picker)).not.toMatch(/New York|London|Rome|Paris/u);
    const firstRow = firstCity.element();
    const resultScroll = firstRow.closest<HTMLElement>("[data-screen-scrollport]");
    if (resultScroll === null) throw new Error("City results need their sheet scrollport");
    const { scrollTop } = resultScroll;
    const clippedResult = resultControl(1, picker)?.id ?? "";
    try {
      resultScroll.scrollTop = resultScroll.scrollHeight;
      expect(firstRow.getBoundingClientRect().bottom).toBeLessThanOrEqual(resultScroll.getBoundingClientRect().top);
      expect(suiteBridge()?.perform(clippedResult)).toBe("refused");
      expect(resultControl(1)).toBeUndefined();
      expect(world.clock.world).toEqual(pinned);
    } finally {
      resultScroll.scrollTop = scrollTop;
    }
    const field = await actThin("Search cities", "Tokyo");
    await expect.element(search).toHaveValue("Tokyo");
    await expect.element(sheet.getByRole("button", { name: /^Tokyo\b/ })).toBeVisible();
    expect(JSON.stringify(suiteOffer())).not.toContain("Tokyo");
    expect(suiteBridge()?.perform(field, "London")).toBe("refused");
    await expect.element(sheet.getByRole("button", { name: "Clear", exact: true })).toBeEnabled();
    await expect.element(london).not.toBeInTheDocument();
    const retainedSheet = sheet.element();
    const retainedSearch = search.element();
    const staleClear = suiteOffer()?.controls.find(({ label }) => label === "Clear")?.id;
    expect(staleClear).toBeDefined();
    await search.fill("New York");
    await expect.element(sheet.getByRole("button", { name: /^New York\b/ })).toBeVisible();
    expect(suiteBridge()?.perform(staleClear ?? "")).toBe("refused");
    await expect.element(search).toHaveValue("New York");
    await actThin("Clear");
    await expect.element(search).toHaveValue("");
    await expect.element(london).toBeVisible();
    expect([sheet.element() === retainedSheet, search.element() === retainedSearch, world.clock.world]).toEqual([true, true, pinned]);

    await actThin("Search cities", "Tokyo");
    await expect.element(sheet.getByRole("button", { name: /^Tokyo\b/ })).toBeVisible();
    await actThin("Close add city");
    await expect.element(sheet).not.toBeInTheDocument();
    expect([worldClock.element() === retainedWorld, worldButtons(), world.clock.world]).toEqual([true, ["Rome options", "Paris options"], pinned]);
    await actThin("Add city");
    await expect.element(search).toHaveValue("");
    const staleClose = suiteOffer()?.controls.find(({ label }) => label === "Close add city")?.id ?? "";
    expect(staleClose).not.toBe("");
    await userEvent.keyboard("{Escape}");
    await expect.element(sheet).not.toBeInTheDocument();
    await actThin("Add city");
    await expect.element(close).toBeEnabled();
    expect(suiteBridge()?.perform(staleClose)).toBe("refused");
    await actThin("Close add city");
    await expect.element(sheet).not.toBeInTheDocument();
    await expect.element(add).toBeVisible();
    expect([worldButtons(), world.clock.world]).toEqual([["Rome options", "Paris options"], pinned]);

    await actThin("Add city");
    await actThin("Search cities", "New York");
    await expect.poll(() => resultControl(1)?.id).toBeDefined();
    const previousResult = resultControl(1)?.id ?? "";
    await search.fill("Tokyo");
    const tokyo = sheet.getByRole("button", { name: /^Tokyo\b/ });
    const osaka = sheet.getByRole("button", { name: /^Osaka\b/ });
    await expect.element(tokyo).toBeEnabled();
    expect(suiteBridge()?.perform(previousResult)).toBe("refused");
    await expect.element(sheet).toBeVisible();
    expect(world.clock.world).toEqual(pinned);
    await expect.poll(() => resultControl(1)?.id).toBeDefined();
    const tokyoOffer = suiteOffer();
    expect(resultControl(1, tokyoOffer)).toEqual({ id: expect.any(String) as unknown, role: "button", label: resultLabel(1) });
    expect(JSON.stringify(tokyoOffer)).not.toMatch(/Tokyo|Osaka|New York|Asia\/Tokyo/u);
    const added = await actThin(resultLabel(1));
    await expect.element(sheet).not.toBeInTheDocument();
    await expect.element(worldClock.getByRole("button", { name: "Tokyo options", exact: true })).toBeVisible();
    expect([worldClock.element() === retainedWorld, worldButtons(), suiteBridge()?.perform(added)])
      .toEqual([true, ["Rome options", "Paris options", "Tokyo options"], "refused"]);
    await expect.poll(() => world.clock.world.map(({ id, order }) => [id, order]), { timeout: 4_000 })
      .toEqual([["city-54", 0], ["city-45", 1], ["city-118", 2]]);

    const movingMenu = document.createElement("style");
    movingMenu.textContent = '[data-alpha-suite-layer="clock-options"] { translate: -200vw 0 !important; }';
    document.head.append(movingMenu);
    const openOptions = suiteOffer()?.controls.find(({ label }) => label === "Clock options")?.id ?? "";
    try {
      expect(suiteBridge()?.perform(openOptions)).toBe("pending");
      const pressed = performance.now();
      await expect.poll(() => performance.now() - pressed, { timeout: 2_500 }).toBeGreaterThan(1_300);
      expect(optionsItem.element().getBoundingClientRect().right).toBeLessThan(0);
      expect(suiteBridge()?.status(openOptions)).toBe("pending");
    } finally {
      movingMenu.remove();
    }
    await expect.poll(() => suiteBridge()?.status(openOptions)).toBe("applied");
    await actThin("Select");
    await actThin("Done");
    expect(worldButtons()).toEqual(["Rome options", "Paris options", "Tokyo options"]);

    await actThin("Add city");
    await actThin("Search cities", "Tokyo");
    await expect.element(tokyo).toBeDisabled();
    await expect.element(osaka).toBeEnabled();
    await expect.poll(() => resultControl(2)?.id).toBeDefined();
    expect(resultControl(1)).toBeUndefined();
    await actThin("Close add city");
    await expect.element(sheet).not.toBeInTheDocument();
    expect(worldButtons()).toEqual(["Rome options", "Paris options", "Tokyo options"]);

    const cards = () => Array.from(retainedWorld.querySelectorAll("[data-alpha-clock-city]"));
    const originalCards = cards();
    const persisted = () => world.clock.world.map(({ id, order }) => [id, order]);
    const originalOrder = [["city-54", 0], ["city-45", 1], ["city-118", 2]];
    const paris = worldClock.getByRole("button", { name: "Paris options", exact: true });
    const menu = page.getByRole("menu", { name: "Paris options", exact: true });
    const moveUp = menu.getByRole("menuitem", { name: "Move up", exact: true });
    const remove = menu.getByRole("menuitem", { name: "Remove", exact: true });
    const reviewOnlyRemove = { role: "button", label: "Remove", consequence: "destructive" };
    await actThin("City options in position 2");
    await expect.element(menu).toBeVisible();
    await expect.element(moveUp).toBeVisible();
    await expect.element(remove).toBeVisible();
    const menuOffer = suiteOffer();
    expect(menuOffer).toMatchObject({ view: "clock", layer: "clock-city-options", controls: [
      { role: "button", label: "Move up", id: expect.any(String) as unknown },
      { role: "button", label: "Move down", id: expect.any(String) as unknown },
      reviewOnlyRemove,
    ] });
    expect(JSON.stringify(menuOffer)).not.toMatch(/Rome|Paris|Tokyo/u);
    const staleMove = menuOffer?.controls.find(({ label }) => label === "Move up")?.id ?? "";
    expect(staleMove).not.toBe("");
    const originalMenu = menu.element();
    await userEvent.keyboard("{Escape}");
    await expect.element(menu).not.toBeInTheDocument();
    await paris.click();
    await expect.element(moveUp).toBeVisible();
    expect(menu.element()).not.toBe(originalMenu);
    expect(suiteBridge()?.perform(staleMove)).toBe("refused");
    expect([worldButtons(), persisted()]).toEqual([["Rome options", "Paris options", "Tokyo options"], originalOrder]);

    await actThin("Move up");
    await expect.element(menu).not.toBeInTheDocument();
    expect(worldClock.element()).toBe(retainedWorld);
    expect(worldButtons()).toEqual(["Paris options", "Rome options", "Tokyo options"]);
    const reorderedCards = [originalCards[1], originalCards[0], originalCards[2]];
    expect(cards().map((card, index) => card === reorderedCards[index])).toEqual([true, true, true]);
    await expect.poll(persisted).toEqual([["city-45", 0], ["city-54", 1], ["city-118", 2]]);

    await actThin("City options in position 1");
    await expect.element(menu).toBeVisible();
    await expect.element(moveUp).toHaveAttribute("aria-disabled", "true");
    expect(suiteOffer()).toMatchObject({ layer: "clock-city-options", controls: [
      { role: "button", label: "Move down", id: expect.any(String) as unknown },
      reviewOnlyRemove,
    ] });
    await actThin("Move down");
    await expect.element(menu).not.toBeInTheDocument();
    expect(worldClock.element()).toBe(retainedWorld);
    expect(worldButtons()).toEqual(["Rome options", "Paris options", "Tokyo options"]);
    expect(cards().map((card, index) => card === originalCards[index])).toEqual([true, true, true]);
    await expect.poll(persisted).toEqual(originalOrder);

    const bridge = suiteBridge();
    if (!bridge) throw new Error("The Clock activity has no signed screen bridge");
    const prepareRemove = async (city = "Paris") => {
      const before = [worldButtons(), persisted()];
      const targetMenu = page.getByRole("menu", { name: `${city} options`, exact: true });
      await expect.element(targetMenu.getByRole("menuitem", { name: "Remove", exact: true })).toBeVisible();
      const capture = bridge.read();
      const id = capture?.reviewOffer?.controls[0]?.id;
      if (!capture?.offer || !id) throw new Error("The pinned city has no owner review");
      expect(capture.offer.controls.find(({ label }) => label === "Remove")).toEqual(reviewOnlyRemove);
      expect(capture.reviewOffer).toEqual({ layer: "clock-city-options", revision: capture.offer.revision, controls: [{ label: "Remove", id }] });
      expect(JSON.stringify(capture)).not.toMatch(/Rome|Paris|Tokyo|city-(?:54|45|118)/u);
      expect(bridge.perform(id)).toBe("refused");
      expect(bridge.prepare(id)).toBe("pending");
      await expect.poll(() => bridge.reviewStatus(id)).toMatchObject({ status: "prepared", reviewTitle: "Remove World Clock city",
        reviewDetail: `Remove ${city} from World Clock.` });
      const prepared = bridge.reviewStatus(id);
      if (typeof prepared === "string") throw new Error("The pinned city review was lost");
      expect([worldButtons(), persisted()]).toEqual(before);
      return prepared.reviewNonce;
    };

    await actThin("City options in position 2");
    const staleReview = await prepareRemove();
    const reviewedMenu = menu.element();
    await userEvent.keyboard("{Escape}");
    await expect.element(menu).not.toBeInTheDocument();
    await paris.click();
    await expect.element(remove).toBeVisible();
    expect(menu.element()).not.toBe(reviewedMenu);
    expect(bridge.commit(staleReview)).toBe("refused");

    const currentReview = await prepareRemove();
    expect(bridge.commit(currentReview)).toBe("pending");
    await expect.poll(() => bridge.status(currentReview)).toBe("applied");
    await expect.element(menu).not.toBeInTheDocument();
    await expect.element(paris).not.toBeInTheDocument();
    expect(worldClock.element()).toBe(retainedWorld);
    expect(worldButtons()).toEqual(["Rome options", "Tokyo options"]);
    const remainingCards = [originalCards[0], originalCards[2]];
    expect(cards().map((card, index) => card === remainingCards[index])).toEqual([true, true]);
    expect(bridge.commit(currentReview)).toBe("refused");
    await expect.poll(persisted).toEqual([["city-54", 0], ["city-118", 1]]);
    await worldClock.getByRole("button", { name: "Rome options", exact: true }).click();
    await page.getByRole("menu", { name: "Rome options", exact: true }).getByRole("menuitem", { name: "Remove", exact: true }).click();
    await expect.poll(worldButtons).toEqual(["Tokyo options"]);
    await expect.poll(persisted).toEqual([["city-118", 0]]);
    await actThin("City options in position 1");
    const last = await prepareRemove("Tokyo");
    expect(bridge.commit(last)).toBe("pending");
    await expect.poll(() => bridge.status(last)).toBe("applied");
    await expect.element(add).toBeVisible();
    expect(worldClock.element()).toBe(retainedWorld);
    expect(cards()).toEqual([]);
    await expect.poll(persisted).toEqual([]);

    const pendingAdd = suiteOffer()?.controls.find(({ label }) => label === "Add city")?.id ?? "";
    expect(bridge.perform(pendingAdd)).toBe("pending");
    await expect.element(search).toBeVisible();
    await search.fill("London");
    await search.fill("");
    await expect.element(firstCity).toBeVisible();
    expect(bridge.status(pendingAdd)).not.toBe("applied");
    await close.click();
    await expect.element(sheet).not.toBeInTheDocument();
    await add.click();
    await expect.element(search).toHaveValue("");
    expect(bridge.status(pendingAdd)).not.toBe("applied");
    await close.click();
    await expect.element(sheet).not.toBeInTheDocument();
    const viewport = window.visualViewport;
    if (!viewport) throw new Error("Expected a visual viewport around the Clock sheet");
    const height = viewport.height;
    const visualHeight = vi.spyOn(viewport, "height", "get").mockReturnValue(height - 2 ** -14);
    try {
      await actThin("Add city");
      await expect.poll(() => sheet.element().getBoundingClientRect().bottom - viewport.height).toBe(2 ** -14);
    } finally {
      visualHeight.mockRestore();
    }
    await expect.element(search).toHaveValue("");
    await expect.element(firstCity).toBeEnabled();
    await actThin("Close add city");
    await expect.element(sheet).not.toBeInTheDocument();
    expect([worldClock.element() === retainedWorld, persisted()]).toEqual([true, []]);
  });

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Works the alarm draft in the packaged Clock view (spec/app/clock/alarms.md, "Story: Manage my alarms")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    const savedAlarm = { id: "pristine-alarm", hour: 9, minute: 15, daysMask: 0, label: "Private saved alarm", sound: "radar", vibrate: true,
      enabled: false, snoozeMinutes: 10, phase: "idle", fireAtMs: 0, snoozeUntilMs: null, missed: false, revision: 1, updatedAtMs: world.now } as const;
    const otherAlarm = { ...savedAlarm, id: "second-alarm", hour: 10, label: "Other saved alarm", revision: 2 };
    world.clock.alarms.push(savedAlarm, otherAlarm);
    const clockWrites = await openStandaloneClockWatchingWrites(world, true);
    const alarms = page.getByRole("tab", { name: "Alarms", exact: true });
    await expect.element(alarms).toBeEnabled();
    const worldOffer = suiteOffer();
    expectSelectedTab(worldOffer, "World");
    expect(worldOffer).toMatchObject({ view: "clock", layer: "clock-world", controls: expect.arrayContaining([
      expect.objectContaining({ role: "tab", label: "Alarms", id: expect.any(String) as unknown }) as unknown,
    ]) as unknown });
    await actThin("Alarms");
    await expect.element(alarms).toHaveAttribute("aria-selected", "true");
    const alarmsOffer = suiteOffer();
    expect(alarmsOffer?.layer).toBe("clock-alarms");
    expectSelectedTab(alarmsOffer, "Alarms");
    await actThin("Clock options");
    await actThin("Select");
    await actThin("Done");
    expect([suiteOffer()?.layer, clockWrites]).toEqual(["clock-alarms", []]);
    await actThin("Add alarm");

    const draft = page.getByRole("dialog", { name: "New alarm", exact: true });
    const label = draft.getByRole("textbox", { name: "Alarm label", exact: true });
    const snooze = draft.getByRole("combobox", { name: "Snooze duration", exact: true });
    const save = draft.getByRole("button", { name: "Save", exact: true });
    await expect.element(save).toBeEnabled();
    const offered = suiteOffer();
    expect(offered).toMatchObject({ view: "clock", layer: "clock-alarm-draft", controls: expect.arrayContaining([
      expect.objectContaining({ role: "field", label: "Alarm label", id: expect.any(String) as unknown }) as unknown,
      expect.objectContaining({ role: "field", label: "Snooze duration", id: expect.any(String) as unknown }) as unknown,
      expect.objectContaining({ role: "button", label: "Snooze duration", id: expect.any(String) as unknown }) as unknown,
      expect.objectContaining({ role: "button", label: "Save", consequence: "outward" }) as unknown,
    ]) as unknown });
    expect(offered?.controls.find(({ label }) => label === "Save")?.id).toBeUndefined();
    expect(suiteBridge()?.read()?.reviewOffer).toBeUndefined();

    const shownTime = () => ["Selected hour", "Selected minute", "Toggle AM or PM"].map((name) =>
      draft.element().querySelector(`[aria-label="${name}"]`)?.textContent?.trim());
    const earlierMinute = draft.getByRole("button", { name: "Decrease minute", exact: true });
    await expect.element(earlierMinute).toBeEnabled();
    earlierMinute.element().scrollIntoView({ block: "nearest" });
    const earlierMinuteOffer = suiteOffer()?.controls.find(({ label }) => label === "Decrease minute");
    expect([earlierMinuteOffer?.role, typeof earlierMinuteOffer?.id]).toEqual(["button", "string"]);
    const [firstHour, firstMinute, firstPeriod] = shownTime();
    expect([firstMinute, firstPeriod]).toEqual(["00", "AM"]);
    const sameDraft = draft.element();
    await actThin("Decrease minute");
    expect(shownTime()).toEqual([firstHour, "59", "AM"]);
    await actThin("Increase minute");
    expect(shownTime()).toEqual([firstHour, "00", "AM"]);
    await actThin("Increase hour");
    const nextHour = String(Number(firstHour) + 1).padStart(firstHour?.length ?? 1, "0");
    expect(shownTime()).toEqual([nextHour, "00", "AM"]);
    const oldHour = suiteOffer()?.controls.find(({ label }) => label === "Decrease hour")?.id ?? "";
    expect(oldHour).not.toBe("");
    await draft.getByRole("button", { name: "Increase minute", exact: true }).click();
    expect(suiteBridge()?.perform(oldHour)).toBe("refused");
    expect(shownTime()).toEqual([nextHour, "01", "AM"]);
    await actThin("Decrease hour");
    expect(shownTime()).toEqual([firstHour, "01", "AM"]);
    await actThin("Toggle AM or PM");
    expect(shownTime()).toEqual([firstHour, "01", "PM"]);
    await actThin("Toggle AM or PM");
    await actThin("Decrease minute");
    expect([shownTime(), draft.element() === sameDraft, world.clock.alarms, clockWrites])
      .toEqual([[firstHour, "00", "AM"], true, [savedAlarm, otherAlarm], []]);

    const repeat = draft.getByRole("group", { name: "Repeat days", exact: true });
    const activeDays = () => Array.from(repeat.element().querySelectorAll('button[aria-pressed="true"]'), (day) => day.getAttribute("aria-label"));
    const weekdays = draft.getByRole("button", { name: "Weekdays", exact: true });
    await expect.element(weekdays).toBeEnabled();
    weekdays.element().scrollIntoView({ block: "nearest" });
    expect(suiteOffer()?.controls.find(({ label }) => label === "Weekdays")).toMatchObject({ role: "toggle", id: expect.any(String) as unknown });
    await actThin("Weekdays");
    expect(activeDays()).toEqual(["Monday", "Tuesday", "Wednesday", "Thursday", "Friday"]);
    const selectedPreset = suiteOffer()?.controls.find(({ label }) => label === "Weekdays");
    expect(selectedPreset).toEqual({ role: "toggle", label: "Weekdays", disabled: true });

    const olderWeekends = suiteOffer()?.controls.find(({ label }) => label === "Weekends")?.id ?? "";
    expect(olderWeekends).not.toBe("");
    await repeat.getByRole("button", { name: "Monday", exact: true }).click();
    expect(suiteBridge()?.perform(olderWeekends)).toBe("refused");
    expect(activeDays()).toEqual(["Tuesday", "Wednesday", "Thursday", "Friday"]);
    await actThin("Weekends");
    expect(activeDays()).toEqual(["Sunday", "Saturday"]);
    await actThin("Every day");
    const allDays = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
    expect(activeDays()).toEqual(allDays);
    await actThin("One-time");
    expect(activeDays()).toEqual([]);
    for (const day of allDays) await actThin(day);
    expect(activeDays()).toEqual(allDays);
    await actThin("Sunday");
    expect(activeDays()).toEqual(allDays.slice(1));
    await actThin("One-time");
    expect([activeDays(), world.clock.alarms, clockWrites]).toEqual([[], [savedAlarm, otherAlarm], []]);

    await actThin("Alarm label", "Morning walk");
    await expect.element(label).toHaveValue("Morning walk");
    expect(JSON.stringify(suiteOffer())).not.toContain("Morning walk");
    await actThin("Snooze duration", "15m");
    await expect.element(snooze).toHaveTextContent("15m");
    const durationHandle = (role: "field" | "button") => suiteOffer()?.controls.find((control) =>
      control.label === "Snooze duration" && control.role === role)?.id ?? "";
    expect(suiteBridge()?.perform(durationHandle("field"), "20")).toBe("refused");
    expect(suiteBridge()?.perform(durationHandle("field"))).toBe("refused");
    expect(suiteBridge()?.perform(durationHandle("button"), "20m")).toBe("refused");
    await expect.element(snooze).toHaveTextContent("15m");

    const oldDraftField = suiteOffer()?.controls.find(({ label }) => label === "Alarm label")?.id ?? "";
    await snooze.click();
    const chooser = page.getByRole("dialog", { name: "Snooze duration", exact: true });
    await expect.element(chooser.getByRole("option", { name: "15m", exact: true })).toHaveAttribute("aria-selected", "true");
    expect(suiteBridge()?.perform(oldDraftField, "Old draft")).toBe("refused");
    await page.viewport(390, 340);
    const list = chooser.getByRole("listbox").element();
    const firstOption = chooser.getByRole("option", { name: "1m", exact: true }).element();
    list.scrollTop = 0;
    const firstId = () => suiteOffer()?.controls.find(({ label }) => label === "1m")?.id;
    await expect.poll(firstId).toBeDefined();
    const original = firstId() ?? "";
    list.scrollTop = firstOption.getBoundingClientRect().height / 2;
    const edge = list.getBoundingClientRect().top;
    expect(firstOption.getBoundingClientRect().top).toBeLessThan(edge);
    expect(firstOption.getBoundingClientRect().bottom).toBeGreaterThan(edge);
    expect(suiteBridge()?.perform(original)).toBe("refused");
    expect(firstId()).toBeUndefined();
    list.scrollTop = list.scrollHeight;
    const visible = seeScreen(document);
    expect(visible?.controls.map(({ control }) => control.label)).toContain("60m");
    expect(visible?.controls.map(({ control }) => control.label)).not.toContain("1m");
    expect(visible?.text).not.toContain("1m");
    expect(suiteOffer()?.controls.find(({ label }) => label === "60m")?.id).toBeDefined();
    await expect.element(chooser.getByRole("option", { name: "15m", exact: true })).toHaveAttribute("aria-selected", "true");
    await page.viewport(390, 844);
    await expect.poll(firstId).toBeDefined();
    const options = suiteOffer();
    expect(options).toMatchObject({ view: "clock", layer: "clock-alarm-snooze", controls: expect.arrayContaining([
      expect.objectContaining({ role: "option", label: "20m", id: expect.any(String) as unknown }) as unknown,
    ]) as unknown });
    expect(options?.controls.some(({ label }) => label === "Alarm label" || label === "Save")).toBe(false);
    const staleOption = options?.controls.find(({ label }) => label === "20m")?.id ?? "";
    const staleClose = options?.controls.find(({ label }) => label === "Close Snooze duration")?.id ?? "";
    expect(staleClose).not.toBe("");
    await userEvent.keyboard("{Escape}");
    await expect.element(chooser).not.toBeInTheDocument();
    await snooze.click();
    await expect.element(chooser).toBeVisible();
    expect(suiteBridge()?.perform(staleClose)).toBe("refused");
    await actThin("Close Snooze duration");
    await expect.element(chooser).not.toBeInTheDocument();
    expect(draft.element()).toBe(sameDraft);
    await expect.element(snooze).toHaveTextContent("15m");
    await actThin("Snooze duration");
    await expect.element(chooser).toBeVisible();
    expect(suiteBridge()?.perform(staleOption)).toBe("refused");
    await actThin("20m");
    await expect.element(chooser).not.toBeInTheDocument();
    await expect.element(snooze).toHaveTextContent("20m");
    await expect.element(label).toHaveValue("Morning walk");

    const sound = draft.getByRole("combobox", { name: "Alarm sound", exact: true });
    expect(suiteOffer()?.controls.find(({ label }) => label === "Preview sound")).toBeUndefined();
    await actThin("Alarm sound", "Pulse");
    await expect.element(sound).toHaveTextContent("Pulse");
    const closedSound = suiteOffer()?.controls.find(({ label, role }) => label === "Alarm sound" && role === "field")?.id ?? "";
    expect(suiteBridge()?.perform(closedSound, "Pu")).toBe("refused");
    await expect.element(sound).toHaveTextContent("Pulse");

    const formerSoundField = suiteOffer()?.controls.find(({ label, role }) => label === "Alarm sound" && role === "field")?.id ?? "";
    await sound.click();
    const sounds = page.getByRole("dialog", { name: "Alarm sound", exact: true });
    await expect.element(sounds.getByRole("option", { name: "Pulse", exact: true })).toHaveAttribute("aria-selected", "true");
    expect(suiteBridge()?.perform(formerSoundField, "Radar")).toBe("refused");
    const shownSounds = suiteOffer();
    expect(shownSounds).toMatchObject({ view: "clock", layer: "clock-alarm-sound" });
    expect(shownSounds?.controls.map(({ role, label }) => [role, label])).toEqual([
      ["option", "Radar"], ["option", "Chime"], ["option", "Pulse"], ["option", "Gentle"], ["option", "Classic"],
      ["button", "Close Alarm sound"],
    ]);
    const formerSoundChoice = shownSounds?.controls.find(({ label }) => label === "Chime")?.id ?? "";
    await userEvent.keyboard("{Escape}");
    await expect.element(sounds).not.toBeInTheDocument();
    await actThin("Alarm sound");
    await actThin("Close Alarm sound");
    await expect.element(sounds).not.toBeInTheDocument();
    expect(draft.element()).toBe(sameDraft);
    await expect.element(sound).toHaveTextContent("Pulse");
    await expect.element(label).toHaveValue("Morning walk");
    expect(clockWrites).toEqual([]);
    await actThin("Alarm sound");
    await expect.element(sounds).toBeVisible();
    expect(suiteBridge()?.perform(formerSoundChoice)).toBe("refused");
    await actThin("Chime");
    await expect.element(sounds).not.toBeInTheDocument();
    await expect.element(sound).toHaveTextContent("Chime");
    expect(suiteOffer()?.layer).toBe("clock-alarm-draft");
    await expect.element(snooze).toHaveTextContent("20m");
    await expect.element(label).toHaveValue("Morning walk");
    const vibrate = draft.getByRole("switch", { name: "Vibrate", exact: true });
    vibrate.element().scrollIntoView({ block: "center" });
    await expect.element(vibrate).toBeEnabled();
    await expect.element(vibrate).toHaveAttribute("aria-checked", "true");
    const vibrationOffer = () => suiteOffer()?.controls.find(({ label }) => label === "Vibrate");
    const ownerVibration = vibrationOffer();
    expect(ownerVibration).toMatchObject({ role: "toggle", label: "Vibrate", id: expect.any(String) as unknown });
    const retainedSwitch = vibrate.element();
    await vibrate.click();
    await expect.element(vibrate).toHaveAttribute("aria-checked", "false");
    await vibrate.click();
    await expect.element(vibrate).toHaveAttribute("aria-checked", "true");
    expect(suiteBridge()?.perform(ownerVibration?.id ?? "")).toBe("refused");

    await actThin("Vibrate");
    await expect.element(vibrate).toHaveAttribute("aria-checked", "false");
    await actThin("Vibrate");
    await expect.element(vibrate).toHaveAttribute("aria-checked", "true");
    expect(vibrate.element()).toBe(retainedSwitch);
    expect(draft.element()).toBe(sameDraft);
    expect([shownTime(), activeDays(), world.clock.alarms, clockWrites]).toEqual([[firstHour, "00", "AM"], [], [savedAlarm, otherAlarm], []]);
    await expect.element(label).toHaveValue("Morning walk");
    await expect.element(snooze).toHaveTextContent("20m");
    await expect.element(sound).toHaveTextContent("Chime");

    const closedVibration = vibrationOffer()?.id ?? "";
    expect(closedVibration).not.toBe("");
    await draft.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(draft).not.toBeInTheDocument();
    await page.getByRole("button", { name: "Add alarm", exact: true }).click();
    await expect.element(vibrate).toHaveAttribute("aria-checked", "true");
    expect(suiteBridge()?.perform(closedVibration)).toBe("refused");
    await actThin("Cancel");
    await expect.element(draft).not.toBeInTheDocument();
    expect(suiteOffer()?.layer).toBe("clock-alarms");
    const alarmRows = suiteOffer()?.controls.filter(({ label }) => label.startsWith("Edit alarm"));
    expect(alarmRows?.map(({ label }) => label)).toEqual(["Edit alarm in row 1", "Edit alarm in row 2"]);
    expect(JSON.stringify(alarmRows)).not.toMatch(/Private saved alarm|Other saved alarm|pristine-alarm|second-alarm/u);

    const firstSaved = page.getByRole("button", { name: /^Edit alarm .*Private saved alarm$/ });
    const secondSaved = page.getByRole("button", { name: /^Edit alarm .*Other saved alarm$/ });
    await expect.element(firstSaved).toBeEnabled();
    const writesBefore = clockWrites.length;
    const retainedAlarms = alarms.element();
    await firstSaved.click();
    const savedDraft = page.getByRole("dialog", { name: "Edit alarm", exact: true });
    const cancelSaved = savedDraft.getByRole("button", { name: "Cancel", exact: true });
    const savedLabel = savedDraft.getByRole("textbox", { name: "Alarm label", exact: true });
    const savedVibrate = savedDraft.getByRole("switch", { name: "Vibrate", exact: true });
    await expect.element(cancelSaved).toBeEnabled();
    await expect.element(savedLabel).toHaveValue(savedAlarm.label);
    await expect.element(savedVibrate).toHaveAttribute("aria-checked", "true");
    const savedIncrease = savedDraft.getByRole("button", { name: "Increase minute", exact: true });
    const savedMinute = () => savedDraft.element().querySelector("[aria-label='Selected minute']")?.textContent;
    savedIncrease.element().scrollIntoView({ block: "nearest" });
    const timeOffer = suiteOffer();
    expect(timeOffer?.layer).toBe("clock-alarm-edit");
    const staleMinute = timeOffer?.controls.find(({ label }) => label === "Increase minute")?.id ?? "";
    expect(staleMinute).not.toBe("");
    expect(JSON.stringify(timeOffer)).not.toMatch(/Private saved alarm|pristine-alarm|09:15|"value"/u);
    const editingTime = savedDraft.element();
    await savedIncrease.click();
    await expect.poll(savedMinute).toBe("16");
    expect(suiteBridge()?.perform(staleMinute)).toBe("refused");
    const reviewOnlyCancel = { role: "button", label: "Cancel", consequence: "destructive" };
    const reviewOnlySave = { role: "button", label: "Save", consequence: "outward" };
    expect(suiteOffer()?.controls.filter(({ label }) => label === "Cancel" || label === "Save" || label === "Vibrate"))
      .toEqual([reviewOnlyCancel, reviewOnlySave]);
    await actThin("Decrease minute");
    await expect.poll(savedMinute).toBe("15");
    await actThin("Increase minute");
    await expect.poll(savedMinute).toBe("16");
    await actThin("Decrease minute");
    await expect.poll(savedMinute).toBe("15");
    expect(savedDraft.element()).toBe(editingTime);
    expect([world.clock.alarms, clockWrites.slice(writesBefore)]).toEqual([[savedAlarm, otherAlarm], []]);
    cancelSaved.element().scrollIntoView({ block: "nearest" });
    await actThin("Cancel");
    await expect.element(savedDraft).not.toBeInTheDocument();
    await firstSaved.click();
    await expect.poll(savedMinute).toBe("15");
    savedVibrate.element().scrollIntoView({ block: "nearest" });
    const mountedSaved = savedDraft.element();
    const mountedVibrate = savedVibrate.element();
    const pristine = suiteOffer();
    expect(pristine?.layer).toBe("clock-alarm-edit");
    expect(pristine?.controls.filter(({ label }) => label === "Cancel" || label === "Vibrate").map(({ role, label, id }) => [role, label, typeof id]).sort()).toEqual([
      ["button", "Cancel", "string"], ["toggle", "Vibrate", "string"],
    ]);
    expect(JSON.stringify(pristine)).not.toContain(savedAlarm.label);
    const supersededVibration = pristine?.controls.find(({ label }) => label === "Vibrate")?.id ?? "";
    await savedVibrate.click();
    await expect.element(savedVibrate).toHaveAttribute("aria-checked", "false");
    await savedVibrate.click();
    await expect.element(savedVibrate).toHaveAttribute("aria-checked", "true");
    expect(suiteBridge()?.perform(supersededVibration)).toBe("refused");

    await actThin("Vibrate");
    await expect.element(savedVibrate).toHaveAttribute("aria-checked", "false");
    await actThin("Vibrate");
    await expect.element(savedVibrate).toHaveAttribute("aria-checked", "true");
    await actThin("Vibrate");
    await expect.element(savedVibrate).toHaveAttribute("aria-checked", "false");
    expect([savedDraft.element(), savedVibrate.element()]).toEqual([mountedSaved, mountedVibrate]);
    expect([world.clock.alarms, clockWrites.slice(writesBefore)]).toEqual([[savedAlarm, otherAlarm], []]);
    savedLabel.element().scrollIntoView({ block: "center" });
    const reviewedLabel = { role: "field", label: "Alarm label", consequence: "destructive", id: expect.any(String) as unknown };
    const changedSaved = suiteOffer();
    expect(changedSaved?.controls).toEqual(expect.arrayContaining([
      reviewOnlyCancel, reviewedLabel, { role: "toggle", label: "Vibrate", id: expect.any(String) as unknown },
    ]));
    expect(changedSaved?.controls).toHaveLength(3);
    const closedVibrate = changedSaved?.controls.find(({ label }) => label === "Vibrate")?.id ?? "";
    await cancelSaved.click();
    await expect.element(savedDraft).not.toBeInTheDocument();

    await firstSaved.click();
    await expect.element(savedVibrate).toHaveAttribute("aria-checked", "true");
    expect(suiteBridge()?.perform(closedVibrate)).toBe("refused");
    savedLabel.element().scrollIntoView({ block: "center" });
    const bridge = suiteBridge();
    if (!bridge) throw new Error("The Clock activity has no signed screen bridge");
    const offeredLabel = () => {
      const field = bridge.read()?.offer?.controls.find(({ label }) => label === "Alarm label");
      if (!field?.id) throw new Error("The saved alarm has no label control");
      expect(field).toEqual(reviewedLabel);
      return field.id;
    };
    const staleLabel = offeredLabel();
    await savedLabel.fill("Temporary edit");
    await savedLabel.fill(savedAlarm.label);
    expect(bridge.perform(staleLabel, "Outdated edit", true)).toBe("refused");
    expect(bridge.perform(offeredLabel(), "x".repeat(201), true)).toBe("refused");
    await expect.element(savedLabel).toHaveValue(savedAlarm.label);
    const staleCancel = suiteOffer()?.controls.find(({ label }) => label === "Cancel")?.id ?? "";
    expect(staleCancel).not.toBe("");
    await savedLabel.fill("Unfinished owner edit");
    expect(bridge.perform(staleCancel)).toBe("refused");
    const dirty = "Owner alarm draft kept private";
    await actThin("Alarm label", dirty, true);
    await expect.element(savedLabel).toHaveValue(dirty);
    expect([world.clock.alarms, clockWrites.slice(writesBefore)]).toEqual([[savedAlarm, otherAlarm], []]);
    const prepareDiscard = async () => {
      savedLabel.element().scrollIntoView({ block: "center" });
      const observed = bridge.read();
      const id = observed?.reviewOffer?.controls[0]?.id;
      if (!observed?.offer || !id) throw new Error("The dirty alarm editor has no owner review");
      expect(observed.offer.controls).toEqual(expect.arrayContaining([reviewOnlyCancel, reviewedLabel]));
      expect(observed.offer.controls).toHaveLength(2);
      expect(observed.reviewOffer).toEqual({ layer: "clock-alarm-edit", revision: observed.offer.revision, controls: [{ label: "Cancel", id }] });
      expect(JSON.stringify(observed)).not.toMatch(/Private saved alarm|Owner alarm draft|pristine-alarm|09:15/u);
      expect(bridge.perform(id, undefined, true)).toBe("refused");
      expect(bridge.prepare(id)).toBe("pending");
      await expect.poll(() => bridge.reviewStatus(id)).toMatchObject({
        status: "prepared", reviewTitle: "Discard alarm changes?",
        reviewDetail: "Close this editor and discard its unsaved changes. The saved alarm stays unchanged.",
      });
      const prepared = bridge.reviewStatus(id);
      if (typeof prepared === "string") throw new Error("The dirty alarm review was lost");
      await expect.element(savedLabel).toHaveValue(dirty);
      return prepared.reviewNonce;
    };
    const declinedDiscard = await prepareDiscard();
    bridge.read();
    expect(bridge.commit(declinedDiscard)).toBe("refused");
    await expect.element(savedLabel).toHaveValue(dirty);
    const staleDiscard = await prepareDiscard();
    await savedLabel.fill(`${dirty} changed`);
    await savedLabel.fill(dirty);
    expect(bridge.commit(staleDiscard)).toBe("refused");
    const approvedDiscard = await prepareDiscard();
    expect(bridge.commit(approvedDiscard)).toBe("pending");
    await expect.poll(() => bridge.status(approvedDiscard)).toBe("applied");
    await expect.element(savedDraft).not.toBeInTheDocument();
    expect(bridge.commit(approvedDiscard)).toBe("refused");
    await actThin("Edit alarm in row 1");
    await expect.element(savedLabel).toHaveValue(savedAlarm.label);
    await expect.poll(savedMinute).toBe("15");
    await actThin("Cancel");
    await actThin("Edit alarm in row 2");
    await expect.element(savedLabel).toHaveValue(otherAlarm.label);
    expect(suiteBridge()?.perform(staleCancel)).toBe("refused");
    await actThin("Cancel");
    await expect.element(savedDraft).not.toBeInTheDocument();
    await expect.element(firstSaved).toBeEnabled();
    await expect.element(secondSaved).toBeEnabled();
    expect([alarms.element() === retainedAlarms, suiteOffer()?.layer]).toEqual([true, "clock-alarms"]);
    expect([world.clock.alarms, clockWrites.slice(writesBefore)]).toEqual([[savedAlarm, otherAlarm], []]);

    await actThin("Edit alarm in row 1");
    savedIncrease.element().scrollIntoView({ block: "nearest" });
    await actThin("Increase minute");
    await expect.poll(savedMinute).toBe("16");
    const prepareSave = async () => {
      const observed = bridge.read();
      const id = observed?.reviewOffer?.controls.find(({ label }) => label === "Save")?.id;
      if (!observed?.offer || !id) throw new Error("The disabled alarm time draft has no owner Save review");
      expect(observed.offer.controls.filter(({ label }) => label === "Cancel" || label === "Save")).toEqual([reviewOnlyCancel, reviewOnlySave]);
      expect(observed.reviewOffer?.controls.map(({ label }) => label)).toEqual(["Cancel", "Save"]);
      expect(JSON.stringify(observed)).not.toMatch(/Private saved alarm|pristine-alarm|09:16/u);
      expect(bridge.perform(id, undefined, true)).toBe("refused");
      expect(bridge.prepare(id)).toBe("pending");
      await expect.poll(() => bridge.reviewStatus(id)).toMatchObject({
        status: "prepared", reviewTitle: "Save alarm changes?", reviewDetail: "Save this alarm's edited time. It will stay off.",
      });
      const prepared = bridge.reviewStatus(id);
      if (typeof prepared === "string") throw new Error("The disabled alarm Save review was lost");
      return prepared.reviewNonce;
    };
    const retiredSave = await prepareSave();
    await savedIncrease.click();
    await savedDraft.getByRole("button", { name: "Decrease minute", exact: true }).click();
    await expect.poll(savedMinute).toBe("16");
    expect(bridge.commit(retiredSave)).toBe("refused");
    expect([world.clock.alarms, clockWrites.slice(writesBefore)]).toEqual([[savedAlarm, otherAlarm], []]);
    const approvedSave = await prepareSave();
    expect(bridge.commit(approvedSave)).toBe("pending");
    await expect.poll(() => bridge.status(approvedSave)).toBe("applied");
    await expect.element(savedDraft).not.toBeInTheDocument();
    expect(bridge.commit(approvedSave)).toBe("refused");
    const keptAlarmState: unknown = JSON.parse(localStorage.getItem("alpha/app/clock/alarms@1") ?? "null");
    const expectedItems: unknown = expect.arrayContaining([expect.objectContaining({
      hour: 9, minute: 16, revision: 2, enabled: false, fireAt: 0, snoozeUntil: 0,
    })]);
    expect(keptAlarmState).toMatchObject({ items: expectedItems });
    await expect.poll(() => world.clock.alarms.find(({ id }) => id === savedAlarm.id)).toMatchObject({
      minute: 16, revision: 2, enabled: false, fireAtMs: null, snoozeUntilMs: null,
    });
    expect(clockWrites.slice(writesBefore)).toEqual(["PUT /api/alpha/clock"]);
    await actThin("Edit alarm in row 1");
    await expect.element(savedLabel).toHaveValue(savedAlarm.label);
    await expect.poll(savedMinute).toBe("16");
    await actThin("Cancel");
  }, 45_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Works the alarm draft in the packaged Clock view from one saved row (spec/app/clock/alarms.md, "Story: Manage my alarms")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    const savedAlarm = { id: "standalone-saved-alarm", hour: 9, minute: 15, daysMask: 0, label: "Private owner label", sound: "radar",
      vibrate: true, enabled: false, snoozeMinutes: 10, phase: "idle", fireAtMs: 0, snoozeUntilMs: null, missed: false, revision: 1,
      updatedAtMs: world.now } as const;
    world.clock.alarms.push(savedAlarm);
    const clockWrites = await openStandaloneClockWatchingWrites(world, false);
    await actThin("Alarms");
    const row = page.getByRole("button", { name: /^Edit alarm .*Private owner label$/ });
    const edit = () => suiteOffer()?.controls.find(({ label }) => label === "Edit alarm");
    await expect.element(row).toBeEnabled();
    await expect.poll(() => edit()?.id).toBeDefined();
    const offered = suiteOffer();
    const offeredId = offered?.controls.find(({ label }) => label === "Edit alarm")?.id ?? "";
    expect(offered?.controls.find(({ label }) => label === "Edit alarm")).toEqual({ role: "button", label: "Edit alarm", id: offeredId });
    expect(JSON.stringify(offered)).not.toContain(savedAlarm.label);
    expect(JSON.stringify(offered)).not.toContain(savedAlarm.id);

    const add = page.getByRole("button", { name: "Add alarm", exact: true });
    const newDraft = page.getByRole("dialog", { name: "New alarm", exact: true });
    await add.click();
    await expect.element(newDraft).toBeVisible();
    expect(suiteBridge()?.perform(offeredId)).toBe("refused");
    await newDraft.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(newDraft).not.toBeInTheDocument();

    const savedDraft = page.getByRole("dialog", { name: "Edit alarm", exact: true });
    const shownLabel = savedDraft.getByRole("textbox", { name: "Alarm label", exact: true });
    const cancel = savedDraft.getByRole("button", { name: "Cancel", exact: true });
    const retired = await actThin("Edit alarm");
    await expect.element(shownLabel).toHaveValue(savedAlarm.label);
    expect(savedDraft.element().querySelector("[aria-label='Selected minute']")?.textContent?.trim()).toBe("15");
    expect(suiteOffer()?.controls.map(({ label }) => label).sort()).toEqual([
      "Alarm label", "Cancel", "Decrease hour", "Decrease minute", "Increase hour", "Increase minute", "Toggle AM or PM",
    ]);
    savedDraft.getByRole("switch", { name: "Vibrate", exact: true }).element().scrollIntoView({ block: "nearest" });
    await expect.poll(() => suiteOffer()?.controls.find(({ label }) => label === "Vibrate")).toMatchObject({
      role: "toggle", label: "Vibrate", id: expect.any(String) as unknown,
    });
    await actThin("Cancel");
    await expect.element(savedDraft).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(retired)).toBe("refused");

    const pending = edit()?.id ?? "";
    expect(suiteBridge()?.perform(pending)).toBe("pending");
    await expect.element(shownLabel).toHaveValue(savedAlarm.label);
    const firstMount = savedDraft.element();
    await cancel.click();
    await expect.element(savedDraft).not.toBeInTheDocument();
    await row.click();
    await expect.element(shownLabel).toHaveValue(savedAlarm.label);
    expect([firstMount.isConnected, savedDraft.element() === firstMount, suiteBridge()?.status(pending) === "applied"])
      .toEqual([false, false, false]);
    await cancel.click();
    await expect.element(savedDraft).not.toBeInTheDocument();
    expect([world.clock.alarms, clockWrites, suiteOffer()?.layer]).toEqual([[savedAlarm], [], "clock-alarms"]);
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Keeps Clock navigation in reach at the last ready timer (spec/app/clock/index.md, "Story: Move between Clock tabs and sheets"; spec/app/clock/timers.md, "Story: Run multiple countdown timers")', async () => {
    await page.viewport(390, 640);
    const world = { ...scene(), phone: true };
    for (let i = 0; i < 16; i += 1) {
      const durationMs = (i + 2) * 60_000;
      world.clock.timers.push({ id: `timer-${i}`, label: `Private timer ${i}`, durationMs, remainingMs: durationMs, status: "ready",
        startedAtMs: null, endAtMs: null, ringStartedAtMs: null, revision: 1, updatedAtMs: Date.now() });
      world.clock.version += 1;
    }
    await openOver(fakeWorld(world), only("view:Clock", "notice"), { world, surface: { mode: "app", view: "Clock" } });
    await actThin("Timers");
    const last = page.getByRole("button", { name: /^Delete Private timer /u }).nth(15);
    await expect.element(last).toBeInTheDocument();
    await expect.poll(() => suiteOffer()?.controls.filter(({ role }) => role === "option")).toEqual(
      ["1m", "3m", "5m", "10m", "15m", "30m"].map((label) => ({ role: "option", label, disabled: true })),
    );
    expect(suiteBridge()?.perform("30m")).toBe("refused");
    await actThin("Clock options");
    await actThin("Select");
    await actThin("Done");
    last.element().scrollIntoView({ block: "center" });
    await expect.poll(() => last.element().contains(hitAtCenter(last.element())[0] ?? null)).toBe(true);
    const worldTab = page.getByRole("tab", { name: "World", exact: true });
    await expect.poll(() => worldTab.element().contains(hitAtCenter(worldTab.element())[0] ?? null)).toBe(true);
    const offer = suiteOffer();
    expect(offer?.layer).toBe("clock-timers");
    expect(JSON.stringify(offer)).not.toMatch(/Private timer|Start|Delete/u);
    expect(offer?.controls.filter(({ role }) => role === "option")).toEqual([]);
    await actThin("World");
    await expect.element(worldTab).toHaveAttribute("aria-selected", "true");
    expect(world.clock.timers).toHaveLength(16);
    expect(world.clock.timers.every((timer) => timer.status === "ready")).toBe(true);
  });

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Works the Clock timer draft and Stopwatch (spec/app/clock/timers.md, "Story: Run multiple countdown timers")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    const clock = await openOver(fakeWorld(world), only("view:Clock", "notice"), { world, surface: { mode: "app", view: "Clock" } });
    await actThin("Timers");
    const opener = page.getByRole("button", { name: "New timer", exact: true });
    await expect.element(opener).toBeEnabled();
    const timerTab = suiteOffer();
    expectSelectedTab(timerTab, "Timers");
    expect(timerTab?.controls.some(({ label }) => label === "Clock options")).toBe(false);
    expect(timerTab).toMatchObject({ view: "clock", layer: "clock-timers", controls: expect.arrayContaining([
      expect.objectContaining({ role: "button", label: "New timer", id: expect.any(String) as unknown }) as unknown,
    ]) as unknown });
    expect(timerTab?.controls.filter(({ role }) => role === "option")).toEqual(
      ["1m", "3m", "5m", "10m", "15m", "30m"].map((label) => ({ role: "option", label })),
    );
    expect(suiteBridge()?.perform("5m")).toBe("refused");
    expect(world.clock.timers).toEqual([]);
    await actThin("New timer");
    await expect.element(page.getByRole("heading", { name: "New timer", exact: true })).toBeVisible();
    const stepper = (name: string) => suiteOffer()?.controls.find((control) => control.label === name);
    const minutesField = page.getByRole("textbox", { name: "Minutes", exact: true });
    for (const [control, value] of [["Increase minutes", undefined], ["Back to timers", undefined], ["Minutes", "9"], ["Timer label", "Obsolete"]] as const) {
      const beforeEdit = stepper(control)?.id ?? "";
      expect(beforeEdit).not.toBe("");
      await minutesField.fill("6");
      await minutesField.fill("5");
      expect(suiteBridge()?.perform(beforeEdit, value)).toBe("refused");
      await expect.element(minutesField).toHaveValue("5");
    }
    for (const [name, maximum] of [["Hours", 23], ["Minutes", 59], ["Seconds", 59]] as const) {
      const input = page.getByRole("textbox", { name, exact: true });
      const decrease = `Decrease ${name.toLowerCase()}`;
      const increase = `Increase ${name.toLowerCase()}`;
      await actThin(name, "1");
      await actThin(decrease);
      await expect.element(input).toHaveValue("0");
      expect(stepper(decrease)).toEqual({ role: "button", label: decrease, disabled: true });
      await actThin(name, String(maximum - 1));
      await actThin(increase);
      await expect.element(input).toHaveValue(String(maximum));
      expect(stepper(increase)).toEqual({ role: "button", label: increase, disabled: true });
    }
    const fields = [["Hours", "1"], ["Minutes", "7"], ["Seconds", "8"], ["Timer label", "Tea"]] as const;
    for (const [label, value] of fields) {
      await actThin(label, value);
      await expect.element(page.getByRole("textbox", { name: label, exact: true })).toHaveValue(value);
    }
    const draft = suiteOffer();
    expect(draft).toMatchObject({ view: "clock", layer: "clock-timer-draft", controls: expect.arrayContaining([
      expect.objectContaining({ role: "button", label: "Start", consequence: "outward" }) as unknown,
    ]) as unknown });
    expect(draft?.controls.find(({ label }) => label === "Start")?.id).toBeUndefined();
    expect(draft?.controls.filter(({ role }) => role === "option")).toEqual([]);
    expect(JSON.stringify(draft)).not.toContain("Tea");
    expect(suiteBridge()?.read()?.reviewOffer).toBeUndefined();
    await expect.element(page.getByRole("button", { name: "Start", exact: true })).toBeEnabled();

    const back = page.getByRole("button", { name: "Back to timers", exact: true });
    const beforeClose = suiteOffer();
    const staleLabel = beforeClose?.controls.find(({ label }) => label === "Timer label")?.id ?? "";
    const staleStep = beforeClose?.controls.find(({ label }) => label === "Increase minutes")?.id ?? "";
    expect(staleLabel).not.toBe("");
    expect(staleStep).not.toBe("");
    await back.click();
    await opener.click();
    const label = page.getByRole("textbox", { name: "Timer label", exact: true });
    await expect.element(label).toHaveValue("");
    expect(suiteBridge()?.perform(staleLabel, "Old timer")).toBe("refused");
    expect(suiteBridge()?.perform(staleStep)).toBe("refused");
    await expect.element(minutesField).toHaveValue("5");
    await expect.element(label).toHaveValue("");
    await actThin("Back to timers");
    await expect.element(opener).toBeVisible();
    expect(suiteOffer()?.layer).toBe("clock-timers");
    expect(world.clock.timers).toEqual([]);

    // spec/app/clock/timers.md, "Starting, pausing, and resuming preserve remaining time accurately"
    await page.viewport(390, 1_100);
    const timers = page.getByRole("region", { name: "Timers", exact: true });
    const preset = (minutes: number) => timers.getByRole("button", { name: `Start ${minutes}m timer`, exact: true });
    const remove = (minutes: number) => timers.getByRole("button", { name: `Delete ${minutes}m timer`, exact: true });
    const timerOffer = () => suiteOffer()?.controls.find(({ role, label }) => role === "button" && label === "Pause");
    const resumeOffer = () => suiteOffer()?.controls.find(({ role, label }) => role === "button" && label === "Resume");
    await preset(5).click();
    const progress = timers.getByRole("progressbar", { name: "5m timer progress", exact: true });
    await expect.element(progress).toBeVisible();
    await expect.poll(() => timerOffer()?.id).toBeDefined();
    const beforeSecond = timerOffer()?.id ?? "";
    await preset(1).click();
    const secondTimer = timers.getByRole("progressbar", { name: "1m timer progress", exact: true });
    await expect.element(secondTimer).toBeVisible();
    expect(suiteBridge()?.perform(beforeSecond)).toBe("refused");
    await expect.poll(timerOffer).toBeUndefined();
    const numbered = () => suiteOffer()?.controls.filter(({ label }) => label.includes("timer in row")) ?? [];
    await expect.poll(() => numbered().map(({ label }) => label)).toEqual(["Pause timer in row 1", "Pause timer in row 2"]);
    expect(JSON.stringify(numbered())).not.toMatch(/5m timer|1m timer/u);
    const secondPause = timers.getByRole("button", { name: "Pause 1m timer", exact: true });
    const clippedOffer = numbered().find(({ label }) => label === "Pause timer in row 2")?.id ?? "";
    expect(clippedOffer).not.toBe("");
    await page.viewport(390, Math.floor(secondPause.element().getBoundingClientRect().bottom - 2));
    await expect.poll(() => secondPause.element().getBoundingClientRect().bottom > innerHeight).toBe(true);
    expect(suiteBridge()?.perform(clippedOffer)).toBe("refused");
    expect(numbered().map(({ label }) => label)).toEqual(["Pause timer in row 1"]);
    await page.viewport(390, 1_100);

    const firstBeforePause = progress.element().getAttribute("aria-valuenow");
    await actThin("Pause timer in row 2");
    await expect.element(timers.getByRole("button", { name: "Resume 1m timer", exact: true })).toBeEnabled();
    const secondFrozen = secondTimer.element().getAttribute("aria-valuenow");
    await later(clock.alpha, 2_000);
    await expect.poll(() => progress.element().getAttribute("aria-valuenow")).not.toBe(firstBeforePause);
    expect(secondTimer.element().getAttribute("aria-valuenow")).toBe(secondFrozen);
    await actThin("Pause");
    const firstFrozen = progress.element().getAttribute("aria-valuenow");
    await actThin("Resume timer in row 2");
    await expect.element(secondPause).toBeEnabled();
    await later(clock.alpha, 2_000);
    await expect.poll(() => secondTimer.element().getAttribute("aria-valuenow")).not.toBe(secondFrozen);
    expect(progress.element().getAttribute("aria-valuenow")).toBe(firstFrozen);
    await actThin("Resume");
    const shifted = numbered().find(({ label }) => label === "Pause timer in row 2")?.id ?? "";
    expect(shifted).not.toBe("");
    await remove(5).click();
    await expect.element(progress).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(shifted)).toBe("refused");
    await expect.element(secondPause).toBeEnabled();
    await remove(1).click();
    await expect.element(secondTimer).not.toBeInTheDocument();
    await preset(5).click();

    await expect.poll(() => timerOffer()?.id).toBeDefined();
    const beforeLeaving = timerOffer()?.id ?? "";
    await page.getByRole("tab", { name: "Alarms", exact: true }).click();
    await expect.element(timers).not.toBeInTheDocument();
    await page.getByRole("tab", { name: "Timers", exact: true }).click();
    await expect.element(progress).toBeVisible();
    expect(suiteBridge()?.perform(beforeLeaving)).toBe("refused");
    await expect.poll(() => timerOffer()?.id).toBeDefined();

    const offer = suiteOffer();
    const pause = offer?.controls.find(({ role, label }) => role === "button" && label === "Pause");
    expect(offer).toMatchObject({ view: "clock", layer: "clock-timers" });
    expect(pause).toEqual({ role: "button", label: "Pause", id: expect.any(String) as unknown });
    expect(offer?.controls.filter(({ label }) => /^(?:Start|Pause|Resume|Stop|Delete|Reset|Add 1 minute)\b/u.test(label)))
      .toEqual([pause]);
    expect(JSON.stringify(offer)).not.toContain("5m timer");
    const originalProgress = progress.element();
    const card = originalProgress.parentElement?.parentElement;
    const beforeTicking = originalProgress.getAttribute("aria-valuenow");
    await later(clock.alpha, 2_000);
    await expect.poll(() => progress.element().getAttribute("aria-valuenow")).not.toBe(beforeTicking);
    const pauseId = await actThin("Pause");
    const resume = timers.getByRole("button", { name: "Resume 5m timer", exact: true });
    await expect.element(resume).toBeEnabled();
    await expect.element(timers.getByRole("img", { name: "Paused", exact: true })).toBeVisible();
    expect(progress.element()).toBe(originalProgress);
    expect(card?.contains(resume.element())).toBe(true);
    const frozen = originalProgress.getAttribute("aria-valuenow");
    await later(clock.alpha, 2_000);
    expect(progress.element().getAttribute("aria-valuenow")).toBe(frozen);
    expect(suiteBridge()?.perform(pauseId)).toBe("refused");
    await expect.poll(timerOffer).toBeUndefined();
    await expect.poll(() => resumeOffer()?.id).toBeDefined();
    const beforePausedNeighbor = resumeOffer()?.id ?? "";
    await preset(1).click();
    await timers.getByRole("button", { name: "Pause 1m timer", exact: true }).click();
    await expect.element(timers.getByRole("button", { name: "Resume 1m timer", exact: true })).toBeEnabled();
    expect(suiteBridge()?.perform(beforePausedNeighbor)).toBe("refused");
    await expect.poll(resumeOffer).toBeUndefined();
    expect(numbered().map(({ label }) => label)).toEqual(["Resume timer in row 1", "Resume timer in row 2"]);
    expect(progress.element().getAttribute("aria-valuenow")).toBe(frozen);
    await remove(1).click();
    await expect.element(secondTimer).not.toBeInTheDocument();
    await expect.poll(() => resumeOffer()?.id).toBeDefined();
    const resumedOffer = suiteOffer();
    expect(resumedOffer?.controls.find(({ label }) => label === "Resume"))
      .toEqual({ role: "button", label: "Resume", id: expect.any(String) as unknown });
    expect(JSON.stringify(resumedOffer)).not.toContain("5m timer");
    const resumeId = await actThin("Resume");
    await expect.element(timers.getByRole("button", { name: "Pause 5m timer", exact: true })).toBeEnabled();
    await expect.element(timers.getByRole("img", { name: "Running", exact: true })).toBeVisible();
    expect(progress.element()).toBe(originalProgress);
    await later(clock.alpha, 2_000);
    await expect.poll(() => progress.element().getAttribute("aria-valuenow")).not.toBe(frozen);
    expect(suiteBridge()?.perform(resumeId)).toBe("refused");
    await remove(5).click();
    await expect.element(progress).not.toBeInTheDocument();

    // spec/app/clock/stopwatch.md, "Story: Time laps with the stopwatch"
    await actThin("Stopwatch");
    const stopwatch = page.getByRole("region", { name: "Stopwatch", exact: true });
    const control = (label: string) => stopwatch.getByRole("button", { name: label, exact: true });
    const offered = (label: string) => suiteOffer()?.controls.find((entry) => entry.label === label);
    const laps = stopwatch.getByRole("list", { name: "Recorded laps", exact: true });
    await expect.element(control("Start")).toBeEnabled();
    const stopwatchOffer = suiteOffer();
    expect(stopwatchOffer).toMatchObject({ view: "clock", layer: "clock-stopwatch" });
    expectSelectedTab(stopwatchOffer, "Stopwatch");
    expect(stopwatchOffer?.controls.find(({ label }) => label === "Start")).toMatchObject({ role: "button", label: "Start", id: expect.any(String) as unknown });
    expect(stopwatchOffer?.controls.find(({ label }) => label === "Lap")?.id).toBeUndefined();
    await actThin("Start");
    await expect.element(control("Pause")).toBeEnabled();

    const elapsed = stopwatch.getByLabelText("Stopwatch elapsed time", { exact: true });
    const beforeTick = elapsed.element().textContent;
    const tickingLap = offered("Lap")?.id ?? "";
    expect(tickingLap).not.toBe("");
    await later(clock.alpha, 1_200);
    await expect.poll(() => elapsed.element().textContent).not.toBe(beforeTick);
    const lapOutcome = suiteBridge()?.perform(tickingLap);
    await expect.poll(() => lapOutcome === "pending" ? suiteBridge()?.status(tickingLap) : lapOutcome).toBe("applied");
    await expect.element(laps.getByRole("listitem").nth(0)).toBeVisible();

    const staleLap = offered("Lap")?.id ?? "";
    expect(staleLap).not.toBe("");
    await control("Lap").click();
    await expect.element(laps.getByRole("listitem").nth(1)).toBeVisible();
    expect(suiteBridge()?.perform(staleLap)).toBe("refused");
    await expect.element(laps.getByRole("listitem").nth(2)).not.toBeInTheDocument();
    await actThin("Pause");
    await expect.element(control("Resume")).toBeEnabled();
    await expect.element(control("Reset")).toBeEnabled();
    const paused = elapsed.element().textContent;
    await later(clock.alpha, 700);
    expect(elapsed.element().textContent).toBe(paused);
    expect(offered("Reset")).toBeUndefined();
    expect(offered("Lap")).toBeUndefined();
    expect(Object.keys(offered("Resume") ?? {}).sort()).toEqual(["id", "label", "role"]);
    await actThin("Resume");
    await expect.element(control("Pause")).toBeEnabled();
    await expect.element(laps.getByRole("listitem").nth(1)).toBeVisible();
    const leftStopwatch = offered("Lap")?.id ?? "";
    expect(leftStopwatch).not.toBe("");
    await page.getByRole("tab", { name: "Alarms", exact: true }).click();
    await expect.element(stopwatch).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(leftStopwatch)).toBe("refused");
    expect(world.clock.alarms).toEqual([]);
    expect(world.clock.timers).toEqual([]);
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/workflows/builder.md, "Story: Choose when a workflow runs"; spec/app/workflows/clock.md, "Story: Describe an alarm for Clock"
  it('Edits a manual draft in standalone Workflows (spec/app/workflows/builder.md, "Story: Write a workflow step by step"; spec/app/workflows/builder.md, "Story: Keep the draft on the phone")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    world.telephony.textReview = textReview(world.notes.owner, "workflow-titles", { type: "screen_fill", label: "Note title", value: "Private note" });
    world.telephony.textReview.acceptsWorkflowRegistration = true;
    world.calendar.granted = true;
    world.workflows.catalogGeneration = 1;
    world.workflows.catalogPhoneOutputs = true;
    const mutations: string[] = [];
    const workflowRequests: string[] = [];
    const savedRequests: unknown[] = [];
    const savePending: { current?: Promise<void> } = {};
    const { agent } = services(world);
    const { alpha } = await openOver(fakeWorld(world, { agent: async (request) => {
      const { pathname } = new URL(request.url);
      if (/^\/api\/(?:workflow\/|triggers|scheduled-tasks)/u.test(pathname)) {
        workflowRequests.push(pathname);
        if (request.method !== "GET") mutations.push(pathname);
      }
      if (pathname === "/api/workflow/phone/workflows" && request.method === "POST") {
        savedRequests.push(await request.clone().json());
        await savePending.current;
      }
      return agent(request);
    } }), only("view:Workflows", "notice"), { world, surface: { mode: "app", view: "Workflows" } });
    await expect.element(page.getByRole("list", { name: "Workflows", exact: true })).toBeVisible();
    await actThin("Add to Workflows");
    const alarmOpener = page.getByRole("button", { name: "Clock alarms", exact: true });
    await expect.element(alarmOpener).toBeEnabled();
    const parentAlarmOpener = alarmOpener.element();
    const parentAdd = parentAlarmOpener.closest("[data-alpha-suite-layer='workflows-add']");
    await alarmOpener.click();
    const clockAlarms = page.getByRole("dialog", { name: "Clock alarms", exact: true });
    const closeClock = clockAlarms.getByRole("button", { name: "Close Clock", exact: true });
    const alarmLabel = clockAlarms.getByRole("textbox", { name: "Alarm label", exact: true });
    const currentClock = () => workflows.runtime(alpha).runSync(Effect.flatMap(WorkflowClock, (machine) => machine.get()));
    await expect.poll(() => currentClock().history.status).toBe("Loaded");
    await expect.element(alarmLabel).toBeEnabled();
    await alarmLabel.fill("Private unsent Clock label");
    await expect.element(alarmLabel).toHaveValue("Private unsent Clock label");
    await expect.element(closeClock).toBeEnabled();
    const clockOffer = suiteOffer();
    const clockControls = [
      { role: "button", label: "Close Clock", id: expect.any(String) as unknown },
      { role: "toggle", label: "Show alarms", id: expect.any(String) as unknown },
      { role: "toggle", label: "Snooze", id: expect.any(String) as unknown },
      { role: "toggle", label: "Dismiss", id: expect.any(String) as unknown },
      { role: "field", label: "Alarm time", id: expect.any(String) as unknown },
      { role: "field", label: "Alarm label", id: expect.any(String) as unknown },
      ...["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"].map((day) => ({
        role: "toggle", label: `Repeat on ${day}`, id: expect.any(String) as unknown, value: "off",
      })),
    ];
    expect(clockOffer?.layer).toBe("workflows-clock-alarms");
    expect(clockOffer?.controls).toEqual(clockControls);
    const clockDescription = seeScreen(document);
    expect([clockDescription?.layer, clockDescription?.controls.map(({ control }) => control.label)])
      .toEqual(["Clock alarms", clockControls.map(({ label }) => label)]);
    expect([JSON.stringify(clockOffer), clockDescription?.text].join(" ")).not.toMatch(/Private unsent Clock label|Review Clock request|Confirm Clock request/u);
    const beforeReview = clockOffer?.controls[0]?.id ?? "";
    const handoff = currentClock().handoff;
    await clockAlarms.getByRole("button", { name: "Review Clock request", exact: true }).click();
    await expect.element(clockAlarms.getByRole("button", { name: "Confirm Clock request", exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(beforeReview)).toBe("refused");
    expect(suiteOffer()).toBeUndefined();
    await clockAlarms.getByRole("button", { name: "Cancel Clock review", exact: true }).click();
    const oldClockClose = suiteOffer()?.controls.find(({ label }) => label === "Close Clock")?.id ?? "";
    expect(oldClockClose).not.toBe("");
    await closeClock.click();
    await expect.element(clockAlarms).not.toBeInTheDocument();
    await expect.element(alarmOpener).toBeEnabled();
    await alarmOpener.click();
    await expect.element(alarmLabel).toHaveValue("Private unsent Clock label");
    await expect.poll(() => currentClock().history.status).toBe("Loaded");
    expect(suiteBridge()?.perform(oldClockClose)).toBe("refused");
    await actThin("Close Clock");
    await expect.element(clockAlarms).not.toBeInTheDocument();
    await expect.element(alarmOpener).toBeEnabled();
    expect(alarmOpener.element()).toBe(parentAlarmOpener);
    expect(parentAlarmOpener.closest("[data-alpha-suite-layer='workflows-add']")).toBe(parentAdd);
    expect([currentClock().open, currentClock().handoff, world.clock.alarms]).toEqual([false, handoff, []]);

    // spec/app/workflows/automations.md, "Story: Create or edit an automation on a schedule"
    await actThin("Automation");
    const automation = page.getByRole("region", { name: "Automation", exact: true });
    const automationName = automation.getByRole("textbox", { name: "Name", exact: true });
    const instructions = automation.getByRole("textbox", { name: "Instructions", exact: true });
    const automationTime = automation.getByLabelText("Time", { exact: true });
    const automationCancel = automation.getByRole("button", { name: "Cancel", exact: true });
    const draftControl = (target: string) => {
      const control = suiteOffer()?.controls.find(({ label }) => label === target);
      if (!control?.id || control.consequence !== "destructive") throw new Error(`No reviewed automation control for ${target}`);
      return control.id;
    };
    await expect.element(automationName).toBeEnabled();
    const beforeAutomationTyping = draftControl("Cancel");
    await automationName.fill("Temporary title");
    await expect.element(automationName).toHaveValue("Temporary title");
    await automationName.fill("");
    expect(suiteBridge()?.perform(beforeAutomationTyping, undefined, true)).toBe("refused");
    const beforeInstructions = draftControl("Name");
    await instructions.fill("Temporary instructions");
    await expect.element(instructions).toHaveValue("Temporary instructions");
    await instructions.fill("");
    expect(suiteBridge()?.perform(beforeInstructions, "Stale name", true)).toBe("refused");
    const beforeScheduleChange = draftControl("Name");
    await automation.getByRole("button", { name: "Weekdays", exact: true }).click();
    await automation.getByRole("button", { name: "Every day", exact: true }).click();
    expect(suiteBridge()?.perform(beforeScheduleChange, "Stale name", true)).toBe("refused");
    await expect.element(automationName).toHaveValue("");
    for (const [field, invalid] of [
      ["Time", "24:00"], ["Time", "08:10:00"], ["Name", "A\nB"], ["Name", "X".repeat(81)], ["Instructions", "x".repeat(2001)],
    ] as const) {
      expect(suiteBridge()?.perform(draftControl(field), invalid, true)).toBe("refused");
    }
    const privateName = "Private morning draft";
    const privateInstructions = "Check private fixture\n\tDraft a summary";
    await actThin("Time", "06:23", true);
    await expect.element(automationTime).toHaveValue("06:23");
    await actThin("Name", privateName, true);
    await actThin("Instructions", privateInstructions, true);
    await expect.element(automationName).toHaveValue(privateName);
    await expect.element(instructions).toHaveValue(privateInstructions);
    await expect.element(automation.getByRole("button", { name: "Review", exact: true })).toBeEnabled();
    const offeredDraft = suiteBridge()?.read();
    expect(offeredDraft?.offer?.layer).toBe("workflows-automation-draft");
    expect(offeredDraft?.offer?.controls).toEqual(["Time", "Name", "Instructions", "Cancel"].map((label) => ({
      role: label === "Cancel" ? "button" : "field", label, consequence: "destructive", id: expect.any(String) as unknown,
    })));
    expect(offeredDraft?.reviewOffer).toBeUndefined();
    expect(JSON.stringify(offeredDraft)).not.toMatch(/06:23|Private morning|private fixture/u);
    const staleDraftCancel = draftControl("Cancel");
    await automation.getByRole("button", { name: "Review", exact: true }).click();
    const automationReview = page.getByRole("alertdialog");
    await expect.element(automationReview.getByRole("button", { name: "Save automation", exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(staleDraftCancel, undefined, true)).toBe("refused");
    const reviewNotice = suiteBridge()?.read();
    expect(reviewNotice?.offer).toMatchObject({ view: "workflows", layer: "workflows-automation-review", controls: [] });
    expect(reviewNotice?.reviewOffer).toBeUndefined();
    expect(JSON.stringify(reviewNotice)).not.toMatch(/06:23|Private morning|private fixture/u);
    await automationReview.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(automationReview).not.toBeInTheDocument();
    await expect.element(automationName).toHaveValue(privateName);
    await expect.element(instructions).toHaveValue(privateInstructions);
    expect(draftControl("Cancel")).not.toBe(staleDraftCancel);
    expect(mutations).toEqual([]);
    await actThin("Instructions", "", true);
    await expect.element(instructions).toHaveValue("");
    await actThin("Cancel", undefined, true);
    expect(suiteOffer()?.layer).toBe("workflows-add");
    await actThin("More options");
    await actThin("Automation");
    await expect.element(automationName).toHaveValue("");
    const oldTime = draftControl("Time");
    await automationCancel.click();
    await page.getByRole("button", { name: "Automation", exact: true }).click();
    await expect.element(automationTime).toBeEnabled();
    expect(suiteBridge()?.perform(oldTime, "12:30", true)).toBe("refused");
    await actThin("Cancel", undefined, true);
    expect(suiteOffer()?.layer).toBe("workflows-add-more");
    expect(mutations).toEqual([]);
    await actThin("Steps");

    const name = page.getByRole("textbox", { name: "Name", exact: true });
    const input = page.getByRole("textbox", { name: "Text", exact: true });
    const draftName = "Manual workflow fixture";
    const draftText = "Supplied fixture text\n\tSecond line";
    const manualDetail = `Save “${draftName}” in Workflows on your current Alpha agent. It starts turned off and runs only when you start it.`;
    const prepareSave = async (expectedName = draftName, detail = manualDetail) => {
      const bridge = suiteBridge();
      const offered = bridge?.read();
      const id = offered?.reviewOffer?.controls.find(({ label }) => label === "Save workflow")?.id;
      if (!bridge || !id) throw new Error("The current workflow has no Save review");
      expect(JSON.stringify(offered)).not.toContain(expectedName);
      expect(bridge.perform(id)).toBe("refused");
      expect(bridge.prepare(id)).toBe("pending");
      await expect.poll(() => bridge.reviewStatus(id)).toMatchObject({ status: "prepared", reviewTitle: "Save workflow",
        reviewDetail: detail });
      const prepared = bridge.reviewStatus(id);
      if (typeof prepared === "string") throw new Error("The workflow review was not prepared");
      return { bridge, nonce: prepared.reviewNonce };
    };
    await expect.element(name).toBeEnabled();
    await actThin("Name", draftName);
    await expect.element(name).toHaveValue(draftName);
    await actThin("Text", draftText);
    await expect.element(input).toHaveValue(draftText);

    const draft = suiteOffer();
    expect(draft).toMatchObject({ view: "workflows", layer: "workflows-step-draft" });
    expect(draft?.controls).toContainEqual(expect.objectContaining({ role: "field", label: "Text" }) as unknown);
    expect(JSON.stringify(draft)).not.toContain(draftName);
    expect(JSON.stringify(draft)).not.toContain(draftText);
    expect(draft?.controls.some(({ label, id }) => id !== undefined && /^(?:Review workflow|Save workflow|Run now|Discard draft)$/u.test(label))).toBe(false);
    expect(suiteBridge()?.read()?.reviewOffer).toBeUndefined();

    const add = page.getByRole("button", { name: "Add step", exact: true });
    add.element().scrollIntoView({ block: "center" });
    await actThin("Add step");
    const steps = page.getByRole("list", { name: "Workflow steps", exact: true });
    await expect.element(steps.getByRole("listitem")).toHaveTextContent("Supplied text");
    await expect.element(input).toHaveValue("");
    const schedule = page.getByRole("group", { name: "When", exact: true });
    const manual = schedule.getByRole("button", { name: "Manual", exact: true });
    const custom = schedule.getByRole("button", { name: "Custom", exact: true });
    const wednesday = schedule.getByRole("button", { name: "Wednesday", exact: true });
    const time = schedule.getByLabelText(/^Time(?: in .+)?$/u);
    await expect.element(manual).toHaveAttribute("aria-pressed", "true");
    await expect.element(custom).toBeEnabled();
    custom.element().scrollIntoView({ block: "center" });
    const beforeSchedule = [...workflowRequests];
    await actThin("Custom");
    await expect.element(custom).toHaveAttribute("aria-pressed", "true");
    await expect.element(wednesday).toBeEnabled();
    wednesday.element().scrollIntoView({ block: "center" });
    await actThin("Wednesday");
    await expect.element(wednesday).toHaveAttribute("aria-pressed", "true");
    await expect.element(time).toBeEnabled();
    time.element().scrollIntoView({ block: "center" });
    const zoneLabel = time.element().closest("label")?.textContent ?? "";
    expect(zoneLabel).toMatch(/^Time in /u);
    const beforeDayEdit = suiteOffer()?.controls.find(({ label }) => label === "Time")?.id ?? "";
    expect(beforeDayEdit).not.toBe("");
    const monday = schedule.getByRole("button", { name: "Monday", exact: true });
    await monday.click();
    await expect.element(monday).toHaveAttribute("aria-pressed", "false");
    expect(suiteBridge()?.perform(beforeDayEdit, "09:30")).toBe("refused");
    time.element().scrollIntoView({ block: "center" });
    await actThin("Time", "09:30");
    await expect.element(time).toHaveValue("09:30");
    const timedDraft = JSON.stringify(suiteOffer());
    expect(timedDraft).not.toContain(zoneLabel);
    expect(timedDraft).not.toContain("09:30");
    const scheduleReviewButton = page.getByRole("button", { name: "Review workflow", exact: true });
    await expect.element(scheduleReviewButton).toBeEnabled();
    await scheduleReviewButton.click();
    const timedConfirmation = page.getByRole("alertdialog", { name: `Save “${draftName}”?`, exact: true });
    await expect.element(timedConfirmation.getByRole("button", { name: "Save workflow", exact: true })).toBeEnabled();
    expect(suiteBridge()?.read()?.reviewOffer?.controls).toEqual([{ label: "Save workflow", id: expect.any(String) as unknown }]);
    const timeZone = zoneLabel.slice("Time in ".length);
    const scheduleDetail = (title: string, days: string, hour: string) =>
      `Save “${title}” in Workflows on your current Alpha agent. It starts turned off. Its schedule is ${days} at ${hour} in ${timeZone}.`;
    const timedApproval = await prepareSave(draftName, scheduleDetail(draftName, "Wednesday", "09:30"));
    await timedConfirmation.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(timedConfirmation).not.toBeInTheDocument();
    expect(timedApproval.bridge.commit(timedApproval.nonce)).toBe("refused");
    manual.element().scrollIntoView({ block: "center" });
    await actThin("Manual");
    await expect.element(manual).toHaveAttribute("aria-pressed", "true");
    await expect.element(time).not.toBeInTheDocument();
    await expect.element(wednesday).not.toBeInTheDocument();
    expect(workflowRequests).toEqual(beforeSchedule);
    // spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"
    const reviewWorkflow = page.getByRole("button", { name: "Review workflow", exact: true });
    await expect.element(reviewWorkflow).toBeEnabled();
    reviewWorkflow.element().scrollIntoView({ block: "center" });
    const staleReview = suiteOffer()?.controls.find(({ label }) => label === "Review workflow")?.id ?? "";
    expect(staleReview).not.toBe("");
    await reviewWorkflow.click();
    const saveReview = page.getByRole("alertdialog", { name: `Save “${draftName}”?`, exact: true });
    await expect.element(saveReview).toBeVisible();
    await expect.element(saveReview.getByRole("button", { name: "Save workflow", exact: true })).toBeEnabled();
    expect(suiteBridge()?.read()?.reviewOffer?.controls).toEqual([
      { label: "Save workflow", id: expect.any(String) as unknown },
    ]);
    expect(suiteOffer()).toMatchObject({ layer: "workflows-save-review", controls: [
      { role: "button", label: "Cancel", id: expect.any(String) as unknown },
      { role: "button", label: "Save workflow", consequence: "outward" },
    ] });
    expect(suiteOffer()?.controls.find(({ label }) => label === "Save workflow")?.id).toBeUndefined();
    const reviewScreen = JSON.stringify(suiteBridge()?.read());
    expect(reviewScreen).not.toContain(draftName);
    expect(reviewScreen).not.toContain("Runs only");
    const visibleReview = seeScreen(document);
    expect(visibleReview?.layer).toBe("Review workflow");
    expect(visibleReview?.controls.map(({ control }) => control.label)).toEqual(["Cancel", "Save workflow"]);
    expect(visibleReview?.text).not.toContain(draftName);
    expect(visibleReview?.text).not.toContain("Runs only");
    const staleCancel = suiteOffer()?.controls.find(({ label }) => label === "Cancel")?.id ?? "";
    expect(staleCancel).not.toBe("");
    await saveReview.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(saveReview).not.toBeInTheDocument();
    await name.fill("Owner is revising the workflow");
    await expect.element(reviewWorkflow).toBeEnabled();
    expect(suiteBridge()?.perform(staleReview)).toBe("refused");
    await name.fill(draftName);
    await expect.element(reviewWorkflow).toBeEnabled();
    reviewWorkflow.element().scrollIntoView({ block: "center" });
    await actThin("Review workflow");
    await expect.element(saveReview).toBeVisible();
    expect(suiteBridge()?.perform(staleCancel)).toBe("refused");
    await expect.element(saveReview).toBeVisible();
    await actThin("Cancel");
    await expect.element(saveReview).not.toBeInTheDocument();
    await expect.element(name).toHaveValue(draftName);
    await expect.element(steps.getByRole("listitem")).toHaveTextContent("Supplied text");
    expect(workflowRequests).toEqual(beforeSchedule);

    // spec/app/workflows/generate.md, "Story: Close the prompt"
    const describe = page.getByRole("button", { name: "Describe to Alpha", exact: true });
    describe.element().scrollIntoView({ block: "center" });
    const originalName = name.element();
    const originalStep = steps.getByRole("listitem").element();
    await actThin("Describe to Alpha");
    const description = page.getByRole("dialog", { name: "Describe a workflow", exact: true });
    const prompt = description.getByRole("textbox", { name: "What should it do?", exact: true });
    await expect.element(prompt).toBeVisible();
    const shownDescription = suiteOffer();
    expect(shownDescription).toMatchObject({ view: "workflows", layer: "workflows-describe-draft" });
    expect(shownDescription?.controls.map(({ label }) => label).sort()).toEqual(["Cancel", "What should it do?"]);
    const request = "Keep the supplied text.\n\tLeave the draft open.";
    await actThin("What should it do?", request);
    await expect.element(prompt).toHaveValue(request);
    await expect.element(description.getByRole("button", { name: "Draft workflow", exact: true })).toBeEnabled();
    const offeredDescription = suiteOffer();
    expect(JSON.stringify(offeredDescription)).not.toContain(request);
    const stalePrompt = offeredDescription?.controls.find(({ label }) => label === "What should it do?")?.id ?? "";
    await description.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(description).not.toBeInTheDocument();
    await describe.click();
    await expect.element(prompt).toHaveValue(request);
    expect(suiteBridge()?.perform(stalePrompt, "Older prompt")).toBe("refused");

    await actThin("Cancel");
    await expect.element(description).not.toBeInTheDocument();
    expect(suiteOffer()?.layer).toBe("workflows-step-draft");
    expect(name.element()).toBe(originalName);
    expect(steps.getByRole("listitem").element()).toBe(originalStep);
    await expect.element(name).toHaveValue(draftName);
    expect(mutations).toEqual([]);

    name.element().scrollIntoView({ block: "center" });
    const staleName = suiteOffer()?.controls.find(({ label }) => label === "Name")?.id ?? "";
    expect(staleName).not.toBe("");
    const back = page.getByRole("button", { name: "Back", exact: true });
    await back.click();
    await expect.element(name).not.toBeInTheDocument();
    await page.getByRole("button", { name: "Steps", exact: true }).click();
    await expect.element(name).toHaveValue(draftName);
    await expect.element(steps.getByRole("listitem")).toHaveTextContent("Supplied text");
    expect(suiteBridge()?.perform(staleName, "Obsolete draft")).toBe("refused");
    await expect.element(name).toHaveValue(draftName);

    const step = page.getByRole("combobox", { name: "Step", exact: true });
    await expect.element(step).toHaveTextContent("Supplied text");
    step.element().scrollIntoView({ block: "center" });
    const beforeCompose = [...workflowRequests];
    const stepOptions = page.getByRole("listbox", { name: "Step", exact: true });
    const accessRequests = world.calendar.asked;
    await actThin("Step");
    await expect.element(stepOptions).toBeVisible();
    await actThin("Calendar");
    await expect.element(step).toHaveTextContent("Calendar");
    expect(world.calendar.asked).toBe(accessRequests);
    await page.getByRole("button", { name: "Allow calendar access", exact: true }).click();
    await page.getByRole("button", { name: "Show calendars", exact: true }).click();
    const range = page.getByRole("combobox", { name: "Date range", exact: true });
    await expect.element(range).toHaveTextContent("Fixed dates");
    range.element().scrollIntoView({ block: "center" });
    await actThin("Date range");
    expect(suiteOffer()?.layer).toBe("workflows-step-date-options");
    const staleFixed = suiteOffer()?.controls.find(({ label }) => label === "Fixed dates")?.id ?? "";
    expect(staleFixed).not.toBe("");
    await actThin("From the run day");
    await expect.element(range).toHaveTextContent("From the run day");
    const days = page.getByRole("spinbutton", { name: "Days", exact: true });
    const oldDays = suiteOffer()?.controls.find(({ label }) => label === "Days")?.id ?? "";
    expect(oldDays).not.toBe("");
    expect(suiteBridge()?.perform(oldDays, "8")).toBe("refused");
    await expect.element(days).toHaveValue(1);
    await actThin("Days", "4");
    await expect.element(days).toHaveValue(4);
    await actThin("Date range");
    expect(suiteBridge()?.perform(staleFixed)).toBe("refused");
    await actThin("Fixed dates");
    await actThin("Date range", "From the run day");
    await expect.element(days).toHaveValue(4);
    expect(suiteBridge()?.perform(oldDays, "3")).toBe("refused");
    await actThin("Days", "1");
    await actThin("Date range", "Fixed dates");
    await actThin("Until", "2027-03-17");
    await actThin("From", "2027-03-10");
    await expect.element(page.getByLabelText("From", { exact: true })).toHaveValue("2027-03-10");
    expect(JSON.stringify(suiteBridge()?.read())).not.toContain("2027-03");
    await actThin("From", "");
    await actThin("Until", "");
    step.element().scrollIntoView({ block: "center" });
    await actThin("Step", "Supplied text");
    await expect.element(step).toHaveTextContent("Supplied text");
    expect(world.calendar.eventReads).toEqual([]);
    expect(mutations).toEqual([]);
    for (const [operation, label, literal, limit] of [
      ["Check for text", "Text", "Private matching phrase", 1_000],
      ["Draft with Alpha", "Instructions", "Private instruction\nKeep the original wording", 4_000],
      ["Save a note", "Note title", "Private note".padEnd(256, "n"), 256],
      ["Notify me", "Notification title", "Private notification".padEnd(200, "n"), 200],
    ] as const) {
      await step.click();
      const option = stepOptions.getByRole("option", { name: operation, exact: true });
      await expect.element(option).toBeVisible();
      option.element().scrollIntoView({ block: "nearest" });
      await expect.poll(() => suiteOffer()?.controls.find((control) => control.label === operation)).toEqual({ role: "option", label: operation });
      await option.click();
      await expect.element(step).toHaveTextContent(operation);
      const field = page.getByRole("textbox", { name: label, exact: true });
      field.element().scrollIntoView({ block: "center" });
      const offer = () => suiteOffer()?.controls.find((control) => control.label === label && control.role === "field")?.id;
      await expect.poll(offer).toBeDefined();
      expect(suiteBridge()?.perform(offer() ?? "", "a".repeat(limit + 1))).toBe("refused");
      await expect.element(field).toHaveValue("");
      const stale = offer() ?? "";
      expect(stale).not.toBe("");
      await field.fill("Owner edit");
      await field.fill("");
      expect(suiteBridge()?.perform(stale, "Expired")).toBe("refused");
      await actThin(label, literal);
      await expect.element(field).toHaveValue(literal);
      expect(JSON.stringify(suiteBridge()?.read())).not.toContain("Private");
      expect(suiteOffer()?.controls.some((control) => control.label === "Add step" && control.id)).toBe(false);
      await expect.element(steps.getByRole("listitem")).toHaveTextContent("Supplied text");
      await field.fill("");
      step.element().scrollIntoView({ block: "center" });
    }
    await step.click();
    await stepOptions.getByRole("option", { name: "Supplied text", exact: true }).click();
    await expect.element(step).toHaveTextContent("Supplied text");
    await step.click();
    const composeStep = stepOptions.getByRole("option", { name: "Compose text", exact: true });
    await expect.element(composeStep).toBeVisible();
    await expect.element(stepOptions.getByRole("option", { name: "Check for text", exact: true })).toBeVisible();
    const choices = () => suiteOffer()?.controls ?? [];
    expect(choices().find(({ label }) => label === "Check for text")).toEqual({ role: "option", label: "Check for text" });
    const oldCompose = choices().find(({ label }) => label === "Compose text")?.id ?? "";
    expect(oldCompose).not.toBe("");
    await userEvent.keyboard("{Escape}");
    await expect.element(stepOptions).not.toBeInTheDocument();
    await step.click();
    await expect.element(composeStep).toBeVisible();
    expect(suiteBridge()?.perform(oldCompose)).toBe("refused");
    await actThin("Compose text");
    await expect.element(stepOptions).not.toBeInTheDocument();
    await expect.element(step).toHaveTextContent("Compose text");
    await step.click();
    await actThin("Supplied text");
    await expect.element(step).toHaveTextContent("Supplied text");
    await actThin("Step", "Compose text");
    await expect.element(step).toHaveTextContent("Compose text");
    const inputFrom = page.getByRole("combobox", { name: "Input from", exact: true });
    const sourcePicker = page.getByRole("listbox", { name: "Input from", exact: true });
    await expect.element(inputFrom).toHaveTextContent("Step 1");
    await inputFrom.click();
    await expect.element(sourcePicker.getByRole("option", { name: "Step 1", exact: true })).toBeVisible();
    await actThin("Step 1");
    await expect.element(sourcePicker).not.toBeInTheDocument();
    await expect.element(inputFrom).toHaveTextContent("Step 1");
    const prefix = page.getByRole("textbox", { name: "Prefix", exact: true });
    const suffix = page.getByRole("textbox", { name: "Suffix", exact: true });
    const beforeTyping = suiteOffer()?.controls.find(({ label }) => label === "Step")?.id ?? "";
    expect(beforeTyping).not.toBe("");
    await prefix.fill("Owner started writing");
    expect(suiteBridge()?.perform(beforeTyping, "Supplied text")).toBe("refused");
    await expect.element(prefix).toHaveValue("Owner started writing");
    expect(suiteOffer()?.controls.find(({ label }) => label === "Step")).toBeUndefined();
    step.element().scrollIntoView({ block: "center" });
    await step.click();
    await expect.element(composeStep).toBeVisible();
    expect(choices().find(({ label }) => label === "Compose text")).toEqual({ role: "option", label: "Compose text" });
    expect(choices().every(({ id }) => id === undefined)).toBe(true);
    expect(JSON.stringify(suiteBridge()?.read())).not.toContain("Owner started writing");
    await userEvent.keyboard("{Escape}");
    await expect.element(stepOptions).not.toBeInTheDocument();
    await expect.element(prefix).toHaveValue("Owner started writing");
    const stalePrefix = suiteOffer()?.controls.find(({ label }) => label === "Prefix")?.id ?? "";
    expect(stalePrefix).not.toBe("");
    await suffix.fill("Owner’s other edit");
    expect(suiteBridge()?.perform(stalePrefix, "Older edit")).toBe("refused");
    await expect.element(prefix).toHaveValue("Owner started writing");
    const prefixText = "Private draft prefix\nSecond line";
    const suffixText = "Private draft suffix";
    await actThin("Prefix", prefixText);
    await actThin("Suffix", suffixText);
    await expect.element(prefix).toHaveValue(prefixText);
    await expect.element(suffix).toHaveValue(suffixText);
    expect(JSON.stringify(suiteBridge()?.read())).not.toMatch(/Private draft prefix|Private draft suffix/u);
    add.element().scrollIntoView({ block: "center" });
    await actThin("Add step");
    await expect.element(steps.getByRole("listitem").nth(1)).toHaveTextContent("Compose text");
    await expect.element(prefix).toHaveValue("");
    await expect.element(suffix).toHaveValue("");
    await expect.element(inputFrom).toHaveTextContent("Step 2");
    inputFrom.element().scrollIntoView({ block: "center" });
    await expect.element(inputFrom).toBeEnabled();
    await step.click();
    await stepOptions.getByRole("option", { name: "Check for text", exact: true }).click();
    await expect.element(step).toHaveTextContent("Check for text");
    inputFrom.element().scrollIntoView({ block: "center" });
    await actThin("Input from", "Step 1");
    await expect.element(inputFrom).toHaveTextContent("Step 1");
    await actThin("Input from");
    await actThin("Step 2");
    await expect.element(inputFrom).toHaveTextContent("Step 2");
    await step.click();
    await stepOptions.getByRole("option", { name: "Read aloud", exact: true }).click();
    await expect.element(step).toHaveTextContent("Read aloud");
    inputFrom.element().scrollIntoView({ block: "center" });
    await actThin("Input from", "Step 1");
    await expect.element(inputFrom).toHaveTextContent("Step 1");
    expect(suiteOffer()?.controls.some((control) => control.label === "Add step" && control.id)).toBe(false);
    await step.click();
    await composeStep.click();
    await expect.element(step).toHaveTextContent("Compose text");
    const getSource = () => suiteOffer()?.controls.find(({ label }) => label === "Input from");
    expect(getSource()).toMatchObject({ role: "field", label: "Input from", id: expect.any(String) as unknown });
    expect(suiteBridge()?.perform(getSource()?.id ?? "", "Step 99")).toBe("refused");
    await expect.element(inputFrom).toHaveTextContent("Step 2");
    await actThin("Input from", "Step 1");
    await expect.element(inputFrom).toHaveTextContent("Step 1");
    const oldSource = getSource()?.id ?? "";
    expect(oldSource).not.toBe("");
    const pickerPrefix = "Private picker draft";
    await prefix.fill(pickerPrefix);
    inputFrom.element().scrollIntoView({ block: "center" });
    await inputFrom.click();
    const secondSource = sourcePicker.getByRole("option", { name: "Step 2", exact: true });
    await expect.element(secondSource).toBeVisible();
    await expect.element(sourcePicker.getByRole("option", { name: "Step 1", exact: true })).toBeVisible();
    expect(suiteOffer()).toMatchObject({ layer: "workflows-step-input-options", controls: [
      { role: "option", label: "Step 1", id: expect.any(String) as unknown }, { role: "option", label: "Step 2", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(suiteBridge()?.read())).not.toContain(pickerPrefix);
    const oldOption = suiteOffer()?.controls.find(({ label }) => label === "Step 2")?.id ?? "";
    expect(oldOption).not.toBe("");
    await userEvent.keyboard("{Escape}");
    await expect.element(sourcePicker).not.toBeInTheDocument();
    await inputFrom.click();
    await expect.element(secondSource).toBeVisible();
    expect(suiteBridge()?.perform(oldOption)).toBe("refused");
    await expect.element(sourcePicker).toBeVisible();
    expect(secondSource.element().getAttribute("data-state")).toBe("unchecked");
    await actThin("Step 2");
    await expect.element(sourcePicker).not.toBeInTheDocument();
    await expect.element(inputFrom).toHaveTextContent("Step 2");
    await expect.element(prefix).toHaveValue(pickerPrefix);
    await inputFrom.click();
    await expect.element(secondSource).toBeVisible();
    await actThin("Step 2");
    await expect.element(sourcePicker).not.toBeInTheDocument();
    await expect.element(inputFrom).toHaveTextContent("Step 2");
    expect(suiteBridge()?.perform(oldSource, "Step 1")).toBe("refused");
    await actThin("Input from", "Step 1");
    await expect.element(inputFrom).toHaveTextContent("Step 1");
    await expect.element(steps.getByRole("listitem").nth(2)).not.toBeInTheDocument();
    expect(workflowRequests).toEqual(beforeCompose);

    name.element().scrollIntoView({ block: "center" });
    await actThin("Back");
    const stepsButton = page.getByRole("button", { name: "Steps", exact: true });
    await expect.element(stepsButton).toBeEnabled();
    await actThin("Steps");
    await expect.element(name).toHaveValue(draftName);
    await expect.element(steps.getByRole("listitem").nth(0)).toHaveTextContent("Supplied text");
    await expect.element(steps.getByRole("listitem").nth(1)).toHaveTextContent("Compose text");
    expect({ created: world.workflows.created, changes: world.workflows.changes, run: world.workflows.run }).toEqual({ created: [], changes: [], run: false });


    reviewWorkflow.element().scrollIntoView({ block: "center" });
    await actThin("Review workflow");
    const declined = await prepareSave();
    declined.bridge.read();
    expect(declined.bridge.commit(declined.nonce)).toBe("refused");
    const staleSave = await prepareSave();
    await saveReview.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(saveReview).not.toBeInTheDocument();
    await name.fill("Revised after review");
    expect(staleSave.bridge.commit(staleSave.nonce)).toBe("refused");
    await name.fill(draftName);
    await expect.element(reviewWorkflow).toBeEnabled();
    reviewWorkflow.element().scrollIntoView({ block: "center" });
    await actThin("Review workflow");
    const approved = await prepareSave();
    expect(mutations).toEqual([]);
    const writer = Promise.withResolvers<void>();
    savePending.current = writer.promise;
    try {
      expect(approved.bridge.commit(approved.nonce)).toBe("pending");
      await expect.poll(() => savedRequests.length).toBe(1);
      expect(approved.bridge.status(approved.nonce)).toBe("pending");
      expect(approved.bridge.commit(approved.nonce)).toBe("refused");
      expect(world.workflows.created).toEqual([]);
    } finally {
      writer.resolve();
    }
    await expect.poll(() => approved.bridge.status(approved.nonce)).toBe("applied");
    expect(savedRequests).toEqual([expect.objectContaining({ spec: expect.objectContaining({
      name: draftName, trigger: { kind: "manual" }, steps: [
        expect.objectContaining({ operation: "supplied_text", text: draftText }) as unknown,
        expect.objectContaining({ operation: "compose_draft", prefix: prefixText, suffix: suffixText }) as unknown,
      ],
    }) as unknown }) as unknown]);
    await expect.element(name).not.toBeInTheDocument();
    expect(suiteOffer()?.layer).toBe("workflows-add-more");
    await actThin("Back");
    await expect.element(page.getByRole("list", { name: "Workflows", exact: true }).getByText(draftName, { exact: true })).toBeVisible();
    expect(world.workflows.created).toEqual([expect.objectContaining({ name: draftName, active: false })]);
    expect(world.workflows.saves.size).toBe(1);
    expect([world.workflows.changes, world.workflows.run]).toEqual([[], false]);

    await actThin("Add to Workflows");
    if (suiteOffer()?.layer === "workflows-add") await actThin("More options");
    await actThin("Steps");
    // spec/app/workflows/builder.md, "Discarding takes two taps, and clears the name, the steps, the schedule and which workflow the draft was for"
    const discardDraft = page.getByRole("button", { name: "Discard draft", exact: true });
    const confirmDiscard = page.getByRole("button", { name: "Confirm discard", exact: true });
    const startComposeDraft = async (title: string, ...texts: string[]) => {
      await actThin("Name", title);
      for (const text of texts) {
        input.element().scrollIntoView({ block: "center" });
        await actThin("Text", text);
        add.element().scrollIntoView({ block: "center" });
        await actThin("Add step");
      }
      step.element().scrollIntoView({ block: "center" });
      await actThin("Step", "Compose text");
      await actThin("Prefix", prefixText);
    };
    await startComposeDraft("Temporary draft", "First step");
    await actThin("Suffix", suffixText);
    custom.element().scrollIntoView({ block: "center" });
    await actThin("Custom");
    time.element().scrollIntoView({ block: "center" });
    await actThin("Time", "07:15");
    await discardDraft.click();
    await expect.element(name).toHaveValue("Temporary draft");
    await expect.element(time).toHaveValue("07:15");
    await expect.element(prefix).toHaveValue(prefixText);
    await expect.element(suffix).toHaveValue(suffixText);
    prefix.element().scrollIntoView({ block: "center" });
    const discardedPrefix = suiteOffer()?.controls.find(({ label }) => label === "Prefix")?.id ?? "";
    expect(discardedPrefix).not.toBe("");
    await confirmDiscard.click();
    await expect.element(name).toHaveValue("");
    await expect.element(input).toHaveValue("");
    await expect.element(add).toBeDisabled();
    await expect.element(manual).toHaveAttribute("aria-pressed", "true");
    expect(steps.getByRole("listitem").elements()).toHaveLength(0);
    expect(suiteBridge()?.perform(discardedPrefix, "Old input")).toBe("refused");
    name.element().scrollIntoView({ block: "center" });
    // spec/app/workflows/builder.md, "A step is removed from the end, so no step loses what it reads"
    await startComposeDraft("No steps yet", "First input", "Second input");
    await expect.element(inputFrom).toHaveTextContent("Step 2");
    await actThin("Suffix", suffixText);
    const removeLast = page.getByRole("button", { name: "Remove last step", exact: true });
    await removeLast.click();
    await expect.element(inputFrom).toHaveTextContent("Step 1");
    await expect.element(prefix).toHaveValue("");
    await expect.element(suffix).toHaveValue("");
    prefix.element().scrollIntoView({ block: "center" });
    await actThin("Prefix", prefixText);
    await removeLast.click();
    await expect.element(input).toHaveValue("");
    input.element().scrollIntoView({ block: "center" });
    await actThin("Text", "No steps committed");
    await discardDraft.click();
    await confirmDiscard.click();
    await expect.element(input).toHaveValue("");
    name.element().scrollIntoView({ block: "center" });
    const scheduledName = "Scheduled workflow fixture";
    await actThin("Name", scheduledName);
    await actThin("Text", "Scheduled supplied fixture");
    add.element().scrollIntoView({ block: "center" });
    await actThin("Add step");
    await expect.element(step).toHaveTextContent("Supplied text");
    custom.element().scrollIntoView({ block: "center" });
    await actThin("Custom");
    await expect.element(time).toHaveValue("08:00");
    wednesday.element().scrollIntoView({ block: "center" });
    await actThin("Wednesday");
    await expect.element(monday).toHaveAttribute("aria-pressed", "true");
    time.element().scrollIntoView({ block: "center" });
    await actThin("Time", "07:45");
    await expect.element(reviewWorkflow).toBeEnabled();
    reviewWorkflow.element().scrollIntoView({ block: "center" });
    await actThin("Review workflow");
    const scheduledApproval = await prepareSave(scheduledName, scheduleDetail(scheduledName, "Monday, Wednesday", "07:45"));
    expect(scheduledApproval.bridge.commit(scheduledApproval.nonce)).toBe("pending");
    await expect.poll(() => scheduledApproval.bridge.status(scheduledApproval.nonce)).toBe("applied");
    expect(savedRequests).toHaveLength(2);
    expect(savedRequests[1]).toMatchObject({ spec: {
      name: scheduledName, trigger: { kind: "time", localTime: "07:45", timeZone, days: [1, 3] },
      steps: [expect.objectContaining({ operation: "supplied_text", text: "Scheduled supplied fixture" })],
    } });
    await expect.element(name).not.toBeInTheDocument();
    await actThin("Back");
    await expect.element(page.getByRole("list", { name: "Workflows", exact: true }).getByText(scheduledName, { exact: true })).toBeVisible();
    expect(world.workflows.created).toContainEqual(expect.objectContaining({ name: scheduledName, active: false }));
    expect(world.workflows.saves.size).toBe(2);
    expect([world.workflows.changes, world.workflows.run]).toEqual([[], false]);
  }, 30_000);

  it('Cancels in-flight drafting and discards a generated suggestion (spec/app/workflows/generate.md, "Story: Have the agent draft a workflow")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    world.workflows.catalogGeneration = 1;
    world.workflows.generatedDraft = {
      version: 1, name: "Private suggested workflow name", description: "Private suggested description", trigger: { kind: "manual" },
      steps: [
        { id: "suggested", kind: "Read", operation: "supplied_text", text: "Private generated text" },
        { id: "composed", kind: "Write", operation: "compose_draft", source: "suggested", prefix: "Private prefix", suffix: "" },
      ],
    };
    const requests: string[] = [];
    const received = Promise.withResolvers<void>();
    const release = Promise.withResolvers<void>();
    const replied = Promise.withResolvers<void>();
    const { agent } = services(world);
    await openOver(fakeWorld(world, { agent: async (request) => {
      const { pathname } = new URL(request.url);
      if (pathname.startsWith("/api/workflow/") && request.method !== "GET") requests.push(pathname);
      if (pathname === "/api/workflow/phone/generate" && requests.length === 1) {
        const response = await agent(request);
        received.resolve();
        await release.promise;
        replied.resolve();
        return response;
      }
      return agent(request);
    } }), only("view:Workflows", "notice"), { world, surface: { mode: "app", view: "Workflows" } });
    await actThin("Add to Workflows");
    await actThin("More options");
    await actThin("Steps");
    const name = page.getByRole("textbox", { name: "Name", exact: true });
    await expect.element(name).toBeEnabled();
    await actThin("Name", "Retained workflow fixture");
    await actThin("Text", "Retained supplied text");
    const add = page.getByRole("button", { name: "Add step", exact: true });
    add.element().scrollIntoView({ block: "center" });
    await actThin("Add step");
    const draftSteps = page.getByRole("list", { name: "Workflow steps", exact: true });
    await expect.element(draftSteps.getByRole("listitem")).toHaveTextContent("Supplied text");
    const retainedName = name.element();
    const retainedStep = draftSteps.getByRole("listitem").element();
    const opener = page.getByRole("button", { name: "Describe to Alpha", exact: true });
    opener.element().scrollIntoView({ block: "center" });
    await actThin("Describe to Alpha");
    const sheet = page.getByRole("dialog", { name: "Describe a workflow", exact: true });
    const prompt = sheet.getByRole("textbox", { name: "What should it do?", exact: true });
    const submitted = "Private generation request\nKeep the second line";
    await expect.element(prompt).toBeVisible();
    await actThin("What should it do?", submitted);
    const generate = sheet.getByRole("button", { name: "Draft workflow", exact: true });
    const cancelToRetainedDraft = async () => {
      await actThin("Cancel");
      await expect.element(sheet).not.toBeInTheDocument();
      expect(name.element()).toBe(retainedName);
      expect(draftSteps.getByRole("listitem").element()).toBe(retainedStep);
    };
    try {
      await generate.click();
      await received.promise;
      await expect.element(sheet.getByLabelText("Drafting workflow", { exact: true })).toBeVisible();
      await expect.element(generate).toBeDisabled();
      expect(suiteOffer()).toMatchObject({ layer: "workflows-drafting", controls: [
        { role: "button", label: "Cancel", id: expect.any(String) as unknown },
      ] });
      const loading = seeScreen(document);
      expect(loading?.controls.map(({ control }) => control.label)).toEqual(["Cancel"]);
      expect([loading?.text, JSON.stringify(suiteOffer())].join(" ")).not.toMatch(/Private|Draft workflow|What should it do/u);
      await cancelToRetainedDraft();
      await actThin("Describe to Alpha");
      await expect.element(prompt).toHaveValue(submitted);
    } finally {
      release.resolve();
    }
    await replied.promise;
    await expect.element(generate).toBeEnabled();
    await expect.element(sheet.getByText("Couldn’t draft", { exact: true })).not.toBeInTheDocument();
    await expect.element(sheet.getByRole("button", { name: "Use draft", exact: true })).not.toBeInTheDocument();
    const retainedPortal = sheet.element();
    const retainedPrompt = prompt.element();
    await generate.click();
    const discard = sheet.getByRole("button", { name: "Discard", exact: true });
    await expect.element(discard).toBeEnabled();
    await expect.element(sheet.getByRole("button", { name: "Use draft", exact: true })).toBeEnabled();
    await expect.poll(suiteOffer).toMatchObject({ layer: "workflows-generated-draft", controls: [
      { role: "button", label: "Discard", id: expect.any(String) as unknown },
      { role: "button", label: "Use draft", consequence: "destructive" },
    ] });
    await expect.element(sheet.getByText("Compose text", { exact: true })).toBeVisible();
    const firstOffer = suiteOffer();
    expect(firstOffer?.controls[1]?.id).toBeUndefined();
    const observed = seeScreen(document);
    expect(observed?.controls.map(({ control }) => control.label)).toEqual(["Discard", "Use draft"]);
    expect([observed?.text, JSON.stringify(firstOffer)].join(" ")).not.toMatch(/Private|Compose text|What should it do/u);
    const staleDiscard = firstOffer?.controls[0]?.id ?? "";
    expect(staleDiscard).not.toBe("");
    await discard.click();
    await expect.element(discard).not.toBeInTheDocument();
    await expect.element(generate).toBeEnabled();
    await generate.click();
    await expect.element(discard).toBeEnabled();
    expect(suiteBridge()?.perform(staleDiscard)).toBe("refused");
    await actThin("Discard");
    await expect.element(discard).not.toBeInTheDocument();
    await expect.element(generate).toBeEnabled();
    expect(suiteOffer()?.layer).toBe("workflows-describe-draft");
    expect(sheet.element()).toBe(retainedPortal);
    expect(prompt.element()).toBe(retainedPrompt);
    await expect.element(prompt).toHaveValue(submitted);
    await cancelToRetainedDraft();
    await expect.element(name).toHaveValue("Retained workflow fixture");
    await expect.element(draftSteps.getByRole("listitem")).toHaveTextContent("Supplied text");

    const bridge = suiteBridge();
    if (!bridge) throw new Error("The Workflows activity has no signed screen bridge");
    const useDraft = sheet.getByRole("button", { name: "Use draft", exact: true });
    const prepareUse = async () => {
      await expect.element(useDraft).toBeEnabled();
      const offered = bridge.read();
      const id = offered?.reviewOffer?.controls.find(({ label }) => label === "Use draft")?.id;
      if (!id) throw new Error("The current suggestion did not offer an owner review");
      expect(JSON.stringify(offered)).not.toMatch(/Private|Retained supplied text/u);
      expect(bridge.perform(id)).toBe("refused");
      expect(bridge.prepare(id)).toBe("pending");
      await expect.poll(() => bridge.reviewStatus(id)).toMatchObject({ status: "prepared", reviewTitle: "Use generated draft" });
      const prepared = bridge.reviewStatus(id);
      if (typeof prepared === "string") throw new Error("There was no exact prepared replacement");
      expect(prepared.reviewDetail).toContain('Current draft\nDescription "".\n1. Supplied text "Retained supplied text"');
      expect(prepared.reviewDetail).toContain('Generated replacement\nDescription "Private suggested description".\n1. Supplied text "Private generated text"');
      expect(prepared.reviewDetail).toContain('2. Compose text from step 1, prefix "Private prefix", suffix ""');
      expect(prepared.reviewDetail).not.toContain("Private generation request");
      return prepared.reviewNonce;
    };
    await actThin("Describe to Alpha");
    await generate.click();
    // spec/app/workflows/builder.md, "Story: Use a draft the agent wrote"
    const staleReview = await prepareUse();
    await discard.click();
    await expect.element(generate).toBeEnabled();
    await generate.click();
    await expect.element(useDraft).toBeEnabled();
    expect(bridge.commit(staleReview)).toBe("refused");
    const currentReview = await prepareUse();
    expect(bridge.commit(currentReview)).toBe("pending");
    await expect.poll(() => bridge.status(currentReview)).toBe("applied");
    expect(bridge.commit(currentReview)).toBe("refused");
    await expect.element(sheet).not.toBeInTheDocument();
    expect(name.element()).toBe(retainedName);
    await expect.element(name).toHaveValue("Retained workflow fixture");
    expect(draftSteps.getByRole("listitem").elements().map((step) => step.textContent)).toEqual(["Supplied text", "Compose text"]);

    const daily = page.getByRole("button", { name: "Every day", exact: true });
    daily.element().scrollIntoView({ block: "center" });
    await actThin("Every day");
    opener.element().scrollIntoView({ block: "center" });
    await actThin("Describe to Alpha");
    await generate.click();
    await expect.element(useDraft).toBeEnabled();
    const scheduled = bridge.read();
    expect(scheduled?.offer?.controls.map(({ label }) => label)).toEqual(["Discard"]);
    expect(scheduled?.reviewOffer).toBeUndefined();
    await actThin("Discard");
    await actThin("Cancel");
    expect(requests).toEqual(Array(6).fill("/api/workflow/phone/generate"));
    expect([world.workflows.created, world.workflows.changes, world.workflows.run]).toEqual([[], [], false]);
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Edits and cancels a new schedule in standalone digests (spec/app/digests/schedules.md, "Story: Keep my digest schedules")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, now: Date.UTC(2026, 0, 5, 12) };
    const revision = "d".repeat(64);
    const sourceLabel = "Private source calendar";
    world.workflows.hosted = { entries: [], reads: 0, acknowledgements: [], loops: [], sources: [{
      id: "phone-day", revision, kind: "calendar", label: sourceLabel, revoked: false,
      observedAt: new Date(world.now - 3_600_000).toISOString(), expiresAt: new Date(world.now + 86_400_000).toISOString(),
      live: { provider: "native", ownerId: "owner-1", agentId: "agent-1", installationId: "install-1", enrollmentId: "enrol-1", sourceId: "phone-day", revision },
    }] };
    const { agent } = services(world);
    const requests: Array<{ path: string; method: string }> = [];
    let releaseSources = () => {};
    const sources = new Promise<void>((resolve) => { releaseSources = resolve; });
    await openOver(fakeWorld(world, { agent: async (request) => {
      const path = new URL(request.url).pathname;
      if (path.startsWith("/api/workflow/hosted/")) requests.push({ path, method: request.method });
      if (path === "/api/workflow/hosted/sources") await sources;
      const response = await agent(request);
      if (path !== "/api/workflow/status") return response;
      const status: unknown = await response.clone().json();
      return status !== null && typeof status === "object"
        ? Response.json({ ...status, hostedNativeSourceProtocol: 1, hostedNativeEveningProtocol: 1 }) : response;
    } }), only("view:Workflows", "notice"), { world, surface: { mode: "app", view: "Workflows" } });

    await expect.element(page.getByRole("list", { name: "Workflows", exact: true })).toBeVisible();
    await actThin("Add to Workflows");
    const digest = page.getByRole("button", { name: "Scheduled digest", exact: true });
    await expect.element(digest).toBeEnabled();
    const openDigest = suiteOffer()?.controls.find(({ label }) => label === "Scheduled digest")?.id ?? "";
    expect(openDigest).not.toBe("");
    expect(suiteBridge()?.perform(openDigest)).toBe("pending");
    try {
      await expect.poll(() => requests.some(({ path }) => path === "/api/workflow/hosted/sources")).toBe(true);
      expect(suiteBridge()?.status(openDigest)).toBe("pending");
    } finally {
      releaseSources();
    }
    await expect.poll(() => suiteBridge()?.status(openDigest)).toBe("applied");
    await expect.element(page.getByRole("heading", { name: "Scheduled digests", exact: true })).toBeVisible();
    const enteredRequests = [...requests];
    const schedule = page.getByRole("button", { name: "Schedule digest", exact: true });
    await expect.element(schedule).toBeEnabled();
    schedule.element().scrollIntoView({ block: "center" });
    await actThin("Schedule digest");

    const morning = page.getByRole("button", { name: "Morning", exact: true });
    const evening = page.getByRole("button", { name: "Evening", exact: true });
    const time = page.getByLabelText("Time", { exact: true });
    await expect.element(morning).toHaveAttribute("aria-pressed", "true");
    await expect.element(evening).toBeEnabled();
    const staleTime = suiteOffer()?.controls.find(({ label }) => label === "Time")?.id ?? "";
    expect(staleTime).not.toBe("");
    await evening.click();
    await expect.element(evening).toHaveAttribute("aria-pressed", "true");
    expect(suiteBridge()?.perform(staleTime, "10:20")).toBe("refused");
    await actThin("Morning");
    await expect.element(morning).toHaveAttribute("aria-pressed", "true");
    await actThin("Evening");
    await expect.element(evening).toHaveAttribute("aria-pressed", "true");
    await actThin("Time", "21:15");
    await expect.element(time).toHaveValue("21:15");
    expect(JSON.stringify(suiteBridge()?.read())).not.toContain(sourceLabel);
    expect(JSON.stringify(suiteBridge()?.read())).not.toContain("21:15");
    expect(suiteOffer()?.controls.some(({ label }) => /^(?:Review|Schedule digest|Run missed digest)$/u.test(label))).toBe(false);

    const cancel = page.getByRole("button", { name: "Cancel", exact: true });
    cancel.element().scrollIntoView({ block: "center" });
    await actThin("Cancel");
    await expect.element(time).not.toBeInTheDocument();
    await expect.element(schedule).toBeEnabled();
    await schedule.click();
    await expect.element(morning).toHaveAttribute("aria-pressed", "true");
    await expect.element(time).not.toHaveValue("21:15");
    const previousVisit = suiteOffer()?.controls.find(({ label }) => label === "Time")?.id ?? "";
    expect(previousVisit).not.toBe("");
    await cancel.click();
    await schedule.click();
    await expect.element(time).toBeEnabled();
    expect(suiteBridge()?.perform(previousVisit, "09:20")).toBe("refused");
    await cancel.click();
    await expect.element(time).not.toBeInTheDocument();
    expect(requests).toEqual(enteredRequests);
    await actThin("Back");
    await expect.element(page.getByRole("heading", { name: "Add to Workflows", exact: true })).toBeVisible();
    await expect.element(digest).toBeEnabled();
    expect(world.workflows.hosted.loops).toEqual([]);
    expect(requests.every(({ method }) => method === "GET")).toBe(true);
  }, 30_000);

  // spec/app/inbox/index.md, "Story: See my mail"; spec/app/workflows/sheet.md, "Story: Read a run's sheet"; spec/app/shell/index.md, "Back closes one layer: Ask Alpha by a step, then the app on top"
  // spec/app/shell/index.md, "On the launcher the first page of Settings and of Workflows draws no Back, and Android's Back still leaves it"
  it(`Uses standalone filters and folders (spec/app/workflows/list.md, "Story: Find a workflow"; spec/app/workflows/sheet.md, "Story: See a workflow's history")`, async () => {
    await page.viewport(390, 844);
    const workflows = { ...scene(), phone: true };
    workflows.launcher.launcher = false;
    workflows.workflows.run = true;
    const { agent } = services(workflows);
    const runPath = "/api/workflow/executions/monthly-statement-r1";
    const runReads: string[] = [];
    const runWrites: string[] = [];
    const listEndpoints = new Set(["/api/workflow/workflows", "/api/workflow/removed-workflows", "/api/triggers", "/api/scheduled-tasks"]);
    const listReads: string[] = [];
    let heldListRead: Promise<void> | undefined;
    let heldRunRead: Promise<void> | undefined;
    let failListRead = false;
    let failPrompt = false;
    let failedRunRead = true;
    const opened = await openOver(fakeWorld(workflows, { agent: async (request) => {
      const path = new URL(request.url).pathname;
      if (failPrompt && path === "/api/triggers/desk-check" && request.method === "GET") return new Response(null, { status: 503 });
      if (/^\/api\/workflow\/executions\/[^/]+$/u.test(path) && request.method === "GET") {
        runReads.push(path);
        if (path === runPath) {
          if (failedRunRead) return new Response(null, { status: 503 });
          await heldRunRead;
        }
      } else if (listEndpoints.has(path) && request.method === "GET") {
        listReads.push(path);
        await heldListRead;
        if (failListRead) return new Response(null, { status: 503 });
      } else if (path.startsWith("/api/workflow/") && request.method !== "GET") {
        runWrites.push(path);
      }
      return agent(request);
    } }), only("view:Workflows", "notice"), {
      world: workflows, surface: { mode: "app", view: "Workflows" },
    });
    const rows = page.getByRole("list", { name: "Workflows", exact: true });
    const monthly = rows.getByText("Monthly statement", { exact: true });
    await expect.element(monthly).toBeVisible();
    const back = page.getByRole("button", { name: "Back", exact: true });
    await expect.element(back).not.toBeInTheDocument();
    workflows.launcher.refuseNextFinish = true;
    await opened.alpha.back();
    const afterRefusal = await opened.alpha.runtime.runPromise(Shell.use((shell) => shell.get()));
    expect([workflows.launcher.refuseNextFinish, workflows.launcher.finishedTasks, afterRefusal.trail]).toEqual([false, 0, ["Workflows"]]);
    await expect.element(monthly).toBeVisible();
    await opened.alpha.back();
    await expect.poll(() => workflows.launcher.finishedTasks).toBe(1);
    await actThin("Filter workflows");
    const filters = page.getByRole("dialog", { name: "Filter workflows", exact: true });
    await expect.element(filters).toBeVisible();
    const refreshList = filters.getByRole("button", { name: "Refresh list", exact: true });
    await expect.element(refreshList).toBeEnabled();
    refreshList.element().scrollIntoView({ block: "center" });
    expect(suiteOffer()?.controls.find(({ label }) => label === "Refresh list")).toMatchObject({ role: "button", label: "Refresh list", id: expect.any(String) as unknown });
    expect(suiteOffer()).toMatchObject({ view: "workflows", layer: "workflows-filters", controls: expect.arrayContaining([
      expect.objectContaining({ role: "option", label: "Prompts" }) as unknown,
    ]) as unknown });
    const refreshId = () => {
      refreshList.element().scrollIntoView({ block: "center" });
      return suiteOffer()?.controls.find(({ label }) => label === "Refresh list")?.id ?? "";
    };
    const staleRefresh = refreshId();
    await filters.getByRole("radio", { name: "Prompts", exact: true }).click();
    expect(suiteBridge()?.perform(staleRefresh)).toBe("refused");
    const sourceReads = listReads.length;
    let releaseList = () => {};
    heldListRead = new Promise<void>((resolve) => { releaseList = resolve; });
    const refreshPress = refreshId();
    expect(suiteBridge()?.perform(refreshPress)).toBe("pending");
    try {
      await expect.element(filters).not.toBeInTheDocument();
      await expect.poll(() => listReads.length - sourceReads).toBe(listEndpoints.size);
      expect(suiteBridge()?.status(refreshPress)).toBe("pending");
    } finally {
      heldListRead = undefined;
      releaseList();
    }
    await expect.poll(() => suiteBridge()?.status(refreshPress)).toBe("applied");
    await expect.element(monthly).toBeVisible();
    expect(listReads.slice(sourceReads).sort()).toEqual([...listEndpoints].sort());

    failListRead = true;
    await actThin("Filter workflows");
    const failedRefresh = refreshId();
    const failedReads = listReads.length;
    expect(suiteBridge()?.perform(failedRefresh)).toBe("pending");
    const retryWorkflows = page.getByRole("button", { name: "Retry workflows", exact: true });
    await expect.element(retryWorkflows).toBeEnabled();
    await expect.poll(() => suiteBridge()?.status(failedRefresh), { timeout: 5_500 }).toBe("uncertain");
    expect(listReads.slice(failedReads).sort()).toEqual([...listEndpoints].sort());
    const staleListRetry = suiteOffer()?.controls.find(({ label }) => label === "Retry workflows")?.id ?? "";
    expect(staleListRetry).not.toBe("");
    await page.getByRole("button", { name: "Filter workflows", exact: true }).click();
    await userEvent.keyboard("{Escape}");
    await expect.element(filters).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(staleListRetry)).toBe("refused");
    failListRead = false;
    const retryReads = listReads.length;
    await actThin("Retry workflows");
    await expect.element(retryWorkflows).not.toBeInTheDocument();
    await expect.element(monthly).toBeVisible();
    expect(listReads.slice(retryReads).sort()).toEqual([...listEndpoints].sort());
    expect(runWrites).toEqual([]);
    await actThin("Filter workflows");
    await actThin("Prompts");
    await actThin("Done");
    await expect.element(filters).not.toBeInTheDocument();
    await expect.element(monthly).not.toBeInTheDocument();
    await expect.element(rows.getByText("Desk check", { exact: true })).toBeVisible();
    const appliedList = rows.element();
    const filterOpener = page.getByRole("button", { name: "Filter workflows", exact: true });
    const closeFilters = filters.getByRole("button", { name: "Close filters", exact: true });
    await filterOpener.click();
    await expect.element(closeFilters).toBeVisible();
    const earlierClose = suiteOffer()?.controls.find(({ label }) => label === "Close filters")?.id ?? "";
    expect(earlierClose).not.toBe("");
    await closeFilters.click();
    await expect.element(filters).not.toBeInTheDocument();
    await filterOpener.click();
    await expect.element(filters).toBeVisible();
    expect(suiteBridge()?.perform(earlierClose)).toBe("refused");
    await actThin("All types");
    const beforeDismiss = [listReads.length, runWrites.length];
    await actThin("Close filters");
    await expect.element(filters).not.toBeInTheDocument();
    await expect.element(filterOpener).toHaveFocus();
    await expect.element(monthly).not.toBeInTheDocument();
    await expect.element(rows.getByText("Desk check", { exact: true })).toBeVisible();
    expect(rows.element()).toBe(appliedList);
    expect([listReads.length, runWrites.length]).toEqual(beforeDismiss);
    // spec/app/workflows/automations.md, "Story: See my automations"
    const returnLabel = "Back to workflows";
    const openAutomation = async (title: string) => {
      await rows.getByText(title, { exact: true }).click();
      await expect.poll(suiteOffer).toMatchObject({ layer: "workflows-detail", controls: [
        { role: "button", label: returnLabel, id: expect.any(String) as unknown },
      ] });
      const detail = suiteOffer();
      expect(JSON.stringify(detail)).not.toContain(title);
      return detail?.controls[0]?.id ?? "";
    };
    await actThin("Search workflows", "Desk");
    const beforeMenu = await openAutomation("Desk check");
    const automationTitle = (layer: string) => expect.poll(() => suiteBridge()?.read()).toEqual({
      offer: { protocol: "ai.alphacompute.screen.v1", view: "workflows", layer, revision: expect.any(Number) as unknown, controls: [] },
    });
    await page.getByRole("button", { name: "More automation actions", exact: true }).click();
    const automationMenu = page.getByRole("menu", { name: "More automation actions", exact: true });
    await expect.element(automationMenu).toBeVisible();
    expectMenuAnswer("workflows", "More automation actions");
    await automationTitle("workflows-automation-actions");
    expect(suiteBridge()?.perform(beforeMenu)).toBe("refused");
    await userEvent.keyboard("{Escape}");
    await expect.element(automationMenu).not.toBeInTheDocument();
    const beforeReview = suiteOffer()?.controls[0]?.id;
    if (!beforeReview) throw new Error("Missing return from prompt");
    await page.getByRole("button", { name: "Run now", exact: true }).click();
    const runReview = page.getByRole("group", { name: "Review workflow action", exact: true });
    await expect.element(runReview).toBeVisible();
    expect(suiteBridge()?.perform(beforeReview)).toBe("refused");
    expect(suiteOffer()?.controls.some(({ label }) => label === returnLabel)).not.toBe(true);
    await runReview.getByRole("button", { name: "Cancel", exact: true }).click();
    await page.getByRole("button", { name: "More automation actions", exact: true }).click();
    await page.getByRole("menuitem", { name: "Edit prompt", exact: true }).click();
    const instructions = page.getByRole("textbox", { name: "Instructions", exact: true });
    await expect.element(instructions).toHaveValue("Check the desk");
    await instructions.fill("Private changed instructions");
    await automationTitle("workflows-automation-edit");
    expect(suiteBridge()?.perform(beforeReview)).toBe("refused");
    await expect.element(instructions).toHaveValue("Private changed instructions");
    await page.getByRole("button", { name: "Cancel", exact: true }).click();
    await actThin(returnLabel);
    await expect.element(page.getByRole("searchbox", { name: "Search workflows", exact: true })).toHaveValue("Desk");
    failPrompt = true;
    await rows.getByText("Desk check", { exact: true }).click();
    await automationTitle("workflows-automation-detail");
    await back.click();
    failPrompt = false;
    await actThin("Clear search");
    await actThin("Filter workflows");
    await expect.element(filters.getByRole("radio", { name: "Prompts", exact: true })).toBeChecked();
    await actThin("All types");
    await actThin("Done");

    const previousReminder = await openAutomation("Check the draft");
    await opened.alpha.back();
    await openAutomation("Check the draft");
    expect(suiteBridge()?.perform(previousReminder)).toBe("refused");
    await actThin(returnLabel);
    await openAutomation("Weekly review");
    await actThin(returnLabel);
    expect(workflows.workflows.taskActions).toEqual([]);
    expect(workflows.workflows.promptEdits).toEqual([]);
    expect(workflows.workflows.prompts.get("desk-check")?.enabled).toBe(true);
    await monthly.click();
    await page.getByRole("button", { name: "Workflow actions", exact: true }).click();
    const remove = page.getByRole("menuitem", { name: "Remove workflow", exact: true });
    await expect.element(remove).toBeVisible();
    expectMenuAnswer("workflows", "Workflow actions");
    expect(suiteOffer()).toMatchObject({ layer: "workflows-actions", controls: [
      { role: "button", label: "Remove workflow", consequence: "destructive" },
    ] });
    expect(suiteOffer()?.controls[0]?.id).toBeUndefined();
    await remove.click();
    const review = page.getByRole("group", { name: "Review workflow change", exact: true });
    await expect.element(review).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    expect(workflows.workflows.changes).toEqual([]);
    await review.getByRole("button", { name: "Cancel", exact: true }).click();
    const history = page.getByRole("region", { name: "Run history", exact: true });
    const execution = history.getByRole("button", { name: "Finished execution", exact: true });
    const firstRunLabel = "Open finished run in position 1";
    await expect.element(execution).toBeEnabled();
    execution.element().scrollIntoView({ block: "center" });
    const initialHistory = suiteOffer();
    expect(initialHistory).toMatchObject({ view: "workflows", layer: "workflows-run-history" });
    expect(initialHistory?.controls.map(({ role, label, id }) => [role, label, typeof id])).toEqual([["button", firstRunLabel, "string"]]);
    const oldOpen = initialHistory?.controls[0]?.id ?? "";
    await execution.click();
    const runDetails = page.getByRole("region", { name: "Run details", exact: true });
    const done = runDetails.getByRole("button", { name: "Done", exact: true });
    const retry = runDetails.getByRole("button", { name: "Retry", exact: true });
    const failed = runDetails.getByRole("status").filter({ hasText: "Couldn’t load run" });
    await expect.element(failed).toBeVisible();
    await expect.element(retry).toBeEnabled();
    const failedOffer = suiteOffer();
    expect(failedOffer).toMatchObject({
      view: "workflows", layer: "workflows-run-details", controls: [{ role: "button", label: "Retry", id: expect.any(String) as unknown }],
    });
    expect(JSON.stringify(failedOffer)).not.toMatch(/Monthly statement|monthly-statement-r1|Finished execution/);
    const staleRetry = failedOffer?.controls[0]?.id ?? "";
    const beforeRetries = runReads.length;
    const beforeWrites = [...runWrites];
    await done.click();
    await expect.element(execution).toBeVisible();
    await execution.click();
    await expect.element(failed).toBeVisible();
    expect(suiteBridge()?.perform(staleRetry)).toBe("refused");
    expect(runReads).toHaveLength(beforeRetries + 1);
    await expectUncertainSuiteRetry(failed);
    expect(runReads).toHaveLength(beforeRetries + 2);

    const retainedRun = runDetails.element();
    failedRunRead = false;
    await actThin("Retry");
    await expect.element(retry).not.toBeInTheDocument();
    expect(runDetails.element()).toBe(retainedRun);
    expect(runReads.slice(beforeRetries)).toEqual([runPath, runPath, runPath]);
    expect(runWrites).toEqual(beforeWrites);
    const output = "Your statement is ready.";
    const runText = runDetails.getByText(output, { exact: true });
    await expect.element(runText).toBeVisible();
    await expect.element(done).toBeEnabled();
    const firstRun = suiteOffer();
    const oldDone = firstRun?.controls.find(({ label }) => label === "Done")?.id ?? "";
    expect(oldDone).not.toBe("");
    await done.click();
    await expect.element(execution).toBeVisible();
    execution.element().scrollIntoView({ block: "center" });
    const reopenedHistory = suiteOffer();
    const openRun = reopenedHistory?.controls.find(({ label }) => label === firstRunLabel)?.id ?? "";
    expect(openRun).not.toBe("");
    expect(openRun).not.toBe(oldOpen);
    const beforeNamedOpen = runReads.length;
    expect(suiteBridge()?.perform(oldOpen)).toBe("refused");
    expect(runReads).toHaveLength(beforeNamedOpen);
    const outputRead = Promise.withResolvers<void>();
    heldRunRead = outputRead.promise;
    try {
      expect(suiteBridge()?.perform(openRun)).toBe("pending");
      await expect.poll(() => runReads.slice(beforeNamedOpen)).toEqual([runPath]);
      await expect.element(runText).not.toBeInTheDocument();
      expect(suiteBridge()?.status(openRun)).toBe("pending");
    } finally {
      outputRead.resolve();
      heldRunRead = undefined;
    }
    await expect.poll(() => suiteBridge()?.status(openRun)).toBe("applied");
    await expect.element(runText).toBeVisible();
    expect(runReads.slice(beforeNamedOpen)).toEqual([runPath]);
    expect(runWrites).toEqual(beforeWrites);
    expect(suiteBridge()?.perform(oldDone)).toBe("refused");

    const doneTop = Math.floor(done.element().getBoundingClientRect().top);
    await page.viewport(390, doneTop - 1);
    await expect.poll(() => done.element().getBoundingClientRect().top >= window.innerHeight).toBe(true);
    expect(suiteOffer()).toMatchObject({ view: "workflows", layer: "workflows-run-details", controls: [] });
    await page.viewport(390, 844);
    const mountedRun = runDetails.element();
    const countReads = workflows.workflows.receiptReads;
    const runOffer = suiteOffer();
    expect(runOffer).toMatchObject({ view: "workflows", layer: "workflows-run-details", controls: [{ role: "button", label: "Done", id: expect.any(String) as unknown }] });
    expect(runOffer?.controls).toHaveLength(1);
    await actThin("Done");
    await expect.element(execution).toBeVisible();
    await expect.element(runDetails).not.toBeInTheDocument();
    expect(history.element().closest('[data-alpha-suite-layer="workflows-run-history"]')).toBe(mountedRun);
    execution.element().scrollIntoView({ block: "center" });
    const retainedHistory = suiteOffer();
    expect(retainedHistory).toMatchObject({ view: "workflows", layer: "workflows-run-history" });
    expect(retainedHistory?.controls.map(({ label }) => label)).toEqual([firstRunLabel]);
    expect(workflows.workflows.receiptReads).toBe(countReads);
    const wire = JSON.stringify([initialHistory, reopenedHistory, firstRun, runOffer, retainedHistory]);
    for (const value of [output, "Monthly statement", "monthly-statement-r1", "Finished execution", "2026-11-24"]) expect(wire).not.toContain(value);

    workflows.workflows.olderExecutions = 21;
    const moreHistory = history.getByRole("button", { name: "More history", exact: true });
    const historySize = () => history.element().querySelectorAll("ul > li").length;
    const reopenHistory = async () => {
      await back.click();
      await expect.element(monthly).toBeVisible();
      await monthly.click();
      await expect.element(moreHistory).toBeEnabled();
      moreHistory.element().scrollIntoView({ block: "center" });
      await expect.poll(historySize).toBe(20);
    };
    await reopenHistory();
    const paged = suiteOffer();
    expect(paged).toMatchObject({ view: "workflows", layer: "workflows-run-history" });
    expect(paged?.controls.find(({ label }) => label === "More history")?.role).toBe("button");
    const tail = paged?.controls.find(({ label }) => label === "Open finished run in position 20");
    expect([tail?.role, typeof tail?.id]).toEqual(["button", "string"]);
    expect(paged?.controls.some(({ label }) => label === firstRunLabel)).toBe(false);
    for (const value of [output, "Monthly statement", "monthly-statement-r1", "earlier-statement-21", "Finished execution"]) expect(JSON.stringify(paged)).not.toContain(value);
    const firstRow = history.element().querySelector("ul > li");
    if (firstRow === null) throw new Error("Expected the first workflow run in the paged history");
    const beforeClipped = runReads.length;
    firstRow.scrollIntoView({ block: "center" });
    expect(suiteBridge()?.perform(tail?.id ?? "")).toBe("refused");
    expect(runReads).toHaveLength(beforeClipped);
    moreHistory.element().scrollIntoView({ block: "center" });
    const staleMore = suiteOffer()?.controls.find(({ label }) => label === "More history")?.id ?? "";
    expect(staleMore).not.toBe("");
    await moreHistory.click();
    await expect.poll(historySize).toBe(22);
    expect(suiteBridge()?.perform(staleMore)).toBe("refused");

    await reopenHistory();
    const mountedHistory = history.element();
    const executionReads = workflows.workflows.executionListReads;
    await actThin("More history");
    expect(history.element()).toBe(mountedHistory);
    await expect.poll(historySize).toBe(22);
    await expect.element(moreHistory).not.toBeInTheDocument();
    const expandedHistory = suiteOffer();
    expect(expandedHistory).toMatchObject({ view: "workflows", layer: "workflows-run-history" });
    expect(expandedHistory?.controls.some(({ label }) => label === "More history")).toBe(false);
    expect(workflows.workflows.executionListReads).toBe(executionReads);
    expect(runWrites).toEqual(beforeWrites);

    workflows.workflows.stage = "Waiting";
    await back.click();
    await expect.element(monthly).toBeVisible();
    expect(workflows.launcher.finishedTasks).toBe(1);
    await monthly.click();
    await history.getByRole("button", { name: "Waiting for approval execution", exact: true }).click();
    await expect.element(runDetails.getByRole("region", { name: "Workflow approval", exact: true })).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    expect([workflows.workflows.admissions, workflows.workflows.changes, workflows.workflows.decisions]).toEqual([[], [], []]);
    await opened.close();

    const inbox = { ...scene(), phone: true };
    const mailServer = services(inbox).cloud;
    let draftReads = 0;
    const draftsReady = Promise.withResolvers<void>();
    await openOver(fakeWorld(inbox, { cloud: async (request) => {
      const result = await mailServer(request);
      if (new URL(request.url).pathname.endsWith("/gmail/inbox-v1/drafts")) {
        draftReads += 1;
        await draftsReady.promise;
      }
      return result;
    } }), only("view:Inbox", "notice"), { world: inbox, surface: { mode: "app", view: "Inbox" } });
    const more = page.getByRole("button", { name: "More folders", exact: true });
    await expect.element(more).toBeEnabled();
    const privateMail = inbox.inbox.mail[0]?.card.subject;
    expect(privateMail).toBeDefined();
    expect(JSON.stringify(suiteOffer())).not.toContain(privateMail);
    await actThin("More folders");
    const draft = page.getByRole("menuitemradio", { name: "Drafts", exact: true });
    await expect.element(draft).toBeVisible();
    const foldersRead = expectMenuAnswer("inbox", "Mail folders");
    expect(suiteOffer()).toMatchObject({ view: "inbox", layer: "inbox-folders", controls: expect.arrayContaining([
      expect.objectContaining({ role: "option", label: "Drafts" }) as unknown,
    ]) as unknown });
    const staleDrafts = suiteOffer()?.controls.find(({ label }) => label === "Drafts")?.id;
    if (!staleDrafts) throw new Error("The folder menu did not offer Drafts");
    await userEvent.keyboard("{Escape}");
    await expect.element(draft).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(staleDrafts)).toBe("refused");
    await actThin("More folders");
    await expect.element(draft).toBeVisible();
    expect(screenReadReply(foldersRead, true)).not.toContain("Mail folders");
    expectMenuAnswer("inbox", "Mail folders");
    const chooseDrafts = suiteOffer()?.controls.find(({ label }) => label === "Drafts")?.id ?? "";
    try {
      expect(suiteBridge()?.perform(chooseDrafts)).toBe("pending");
      await expect.poll(() => draftReads).toBe(1);
      await expect.element(draft).not.toBeInTheDocument();
      await expect.element(page.getByRole("button", { name: "Drafts, more folders", exact: true })).toBeVisible();
      expect(suiteBridge()?.status(chooseDrafts)).toBe("pending");
      draftsReady.resolve();
      await expect.element(page.getByText("No drafts", { exact: true })).toBeVisible();
      await expect.poll(() => suiteBridge()?.status(chooseDrafts)).toBe("applied");
      expect(suiteBridge()?.perform(chooseDrafts)).toBe("refused");
    } finally {
      draftsReady.resolve();
    }
    await actThin("Drafts, more folders");
    await actThin("Trash");
    const trashMenu = await actThin("Trash, more folders");
    await expect.element(draft).toBeVisible();
    await actThin("Starred");
    await expect.element(page.getByRole("button", { name: "Starred, more folders", exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(trashMenu)).toBe("refused");
    expect(inbox.inbox.changes).toEqual([]);
    expect(JSON.stringify(suiteOffer())).not.toContain(privateMail);
  });

  // spec/app/inbox/drafts.md, "Story: Set a draft aside or discard it"
  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  // spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"
  it('Works a standalone local draft (spec/app/inbox/drafts.md, "Story: Write a message")', async () => {
    await page.viewport(390, 844);
    const signedOut = { ...scene(), phone: true, signedIn: false };
    const landing = await openOver(fakeWorld(signedOut), [
      ...only("view:Inbox", "notice", "settings/account"),
      { at: "overlay", load: () => import("../src/account/index.tsx") },
    ], { world: signedOut, surface: { mode: "app", view: "Inbox" } });
    const signIn = page.getByRole("button", { name: "Sign in", exact: true });
    await expect.element(page.getByText("Sign in to Alpha", { exact: true })).toBeVisible();
    await expect.element(signIn).toBeVisible();
    const describeSignedOut = () => expect.poll(() => suiteBridge()?.read()).toMatchObject({
      offer: { protocol: "ai.alphacompute.screen.v1", view: "inbox", layer: "inbox-signed-out", controls: [] },
    });
    await describeSignedOut();
    expect(suiteBridge()?.read()?.reviewOffer).toBeUndefined();
    expect(suiteBridge()?.perform("Sign in")).toBe("refused");
    await signIn.click();
    const account = page.getByRole("dialog", { name: "Account", exact: true });
    await expect.element(account).toBeVisible();
    await expect.poll(() => suiteBridge()?.read()).toBeNull();
    await account.getByRole("button", { name: "Close Account", exact: true }).click();
    await expect.element(account).not.toBeInTheDocument();
    await describeSignedOut();
    await landing.close();

    const world = { ...scene(), phone: true, image: true };
    const { alpha } = await openOver(fakeWorld(world), only("view:Inbox", "notice"), { world, surface: { mode: "app", view: "Inbox" } });
    const compose = page.getByRole("button", { name: "Compose", exact: true });
    const subject = page.getByRole("textbox", { name: "Subject", exact: true });
    const message = page.getByRole("textbox", { name: "Message", exact: true });
    const back = page.getByRole("button", { name: "Back from draft", exact: true });
    const words = { subject: "Studio booking", message: "Could we meet on Tuesday?\n\tBetween 10 and 12." };

    await expect.element(compose).toBeEnabled();
    await actThin("Compose");
    await expect.element(subject).toBeVisible();
    const offer = suiteOffer();
    expect(offer).toMatchObject({ view: "inbox", layer: "inbox-compose", controls: expect.arrayContaining([
      expect.objectContaining({ role: "field", label: "Subject" }) as unknown,
      expect.objectContaining({ role: "field", label: "Message" }) as unknown,
    ]) as unknown });
    expect(offer?.controls.map(({ label }) => label).sort()).toEqual(["Back from draft", "Message", "Subject"]);
    const beforeEdit = offer?.controls.find(({ label }) => label === "Message")?.id ?? "";
    expect(beforeEdit).not.toBe("");
    await subject.fill("Owner's wording");
    await expect.element(subject).toHaveValue("Owner's wording");
    expect(suiteBridge()?.perform(beforeEdit, "From before the edit")).toBe("refused");
    await expect.element(message).toHaveValue("");
    for (const character of ["\n", "\t"]) {
      const target = suiteOffer()?.controls.find(({ label }) => label === "Subject")?.id ?? "";
      expect(suiteBridge()?.perform(target, `First${character}second`)).toBe("refused");
    }
    for (const character of ["\r", "\u0000", "\u001b", "\u007f", "\u0085", "\u2028", "\u2029"]) {
      const target = suiteOffer()?.controls.find(({ label }) => label === "Message")?.id ?? "";
      expect(suiteBridge()?.perform(target, `First${character}second`)).toBe("refused");
    }
    await expect.element(subject).toHaveValue("Owner's wording");
    await expect.element(message).toHaveValue("");
    await actThin("Subject", words.subject);
    await actThin("Message", words.message);
    await expect.element(subject).toHaveValue(words.subject);
    await expect.element(message).toHaveValue(words.message);
    const draft = JSON.stringify(suiteOffer());
    expect(draft).not.toContain(words.subject);
    expect(draft).not.toContain(words.message);
    expect(draft).not.toContain(world.inbox.google?.email);
    expect(suiteBridge()?.read()?.reviewOffer).toBeUndefined();
    await expect.element(page.getByRole("button", { name: "Send email", exact: true })).toBeDisabled();

    const contacts = page.getByRole("button", { name: "Choose contacts", exact: true });
    const beforeContacts = suiteOffer()?.controls.find(({ label }) => label === "Subject")?.id;
    expect(beforeContacts).toBeTruthy();
    await contacts.click();
    await expect.element(contacts).toHaveAttribute("aria-expanded", "true");
    expect(suiteBridge()?.read()).toBeNull();
    expect(seeScreen(document)).toMatchObject({ text: "", controls: [] });
    expect(suiteBridge()?.perform(beforeContacts ?? "", "Changed during lookup")).toBe("refused");
    await expect.element(subject).toHaveValue(words.subject);
    await contacts.click();
    await expect.element(contacts).toHaveAttribute("aria-expanded", "false");
    await later(alpha, 2_000);
    const actions = page.getByRole("button", { name: "Draft actions", exact: true });
    await actions.click();
    const save = page.getByRole("menuitem", { name: "Save to Gmail", exact: true });
    await expect.element(save).toBeVisible();
    expectMenuAnswer("inbox", "Draft actions");
    expect(suiteOffer()).toBeUndefined();
    await save.click();
    const review = page.getByRole("dialog", { name: "Save to Gmail Drafts?", exact: true });
    await expect.element(review).toBeVisible();
    expect(suiteBridge()?.read()).toBeNull();
    await review.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(review).not.toBeInTheDocument();
    await expect.element(back).toBeEnabled();
    const staleMessage = suiteOffer()?.controls.find(({ label }) => label === "Message")?.id ?? "";
    expect(staleMessage).not.toBe("");
    await back.click();
    await expect.element(compose).toBeEnabled();
    await compose.click();
    await expect.element(message).toHaveValue("");
    expect(suiteBridge()?.perform(staleMessage, "From the last draft")).toBe("refused");
    await expect.element(message).toHaveValue("");
    await actThin("Back from draft");
    await expect.element(compose).toBeEnabled();

    await actThin("More folders");
    await actThin("Drafts");
    await page.getByText(words.subject, { exact: true }).click();
    await expect.element(subject).toHaveValue(words.subject);
    await expect.element(message).toHaveValue(words.message);
    expect([world.inbox.drafts.size, world.inbox.changes, world.inbox.attached]).toEqual([0, [], []]);
  }, 30_000);

  it('Reads further back in standalone Inbox (spec/app/inbox/index.md, "Story: Read further back")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    for (let at = 10; at <= 30; at += 1) {
      const mail = letter(at, `Private Inbox newsletter ${at}`, at === 30 ? ["INBOX", "UNREAD"] : ["INBOX"],
        at === 30 ? "About Private Inbox newsletter 30\r\nNext edition on Thursday" : undefined);
      if (at === 30) mail.card = { ...mail.card, cc: ["Private guest <guest@mail.test>", "Another guest <other@mail.test>"] };
      world.inbox.mail.push(mail);
    }
    const { cloud } = services(world);
    const heldPage = Promise.withResolvers<void>();
    const { alpha } = await openOver(fakeWorld(world, { cloud: async (request) => {
      const url = new URL(request.url);
      const answer = await cloud(request);
      if (url.pathname.endsWith("/gmail/search") && url.searchParams.get("pageToken") === "p25") await heldPage.promise;
      return answer;
    } }), only("view:Inbox", "notice"), { world, surface: { mode: "app", view: "Inbox" } });
    const messages = page.getByRole("list", { name: "Email messages" });
    const more = page.getByRole("button", { name: "Load more", exact: true });
    const lastMessage = messages.getByRole("button", { name: /Private Inbox newsletter 30/ });
    const offerPage = async () => {
      await expect.element(more).toBeEnabled();
      more.element().scrollIntoView({ block: "center" });
      await expect.element(more).toBeVisible();
      expect(messages.element().children).toHaveLength(25);
      const offered = suiteOffer();
      expect(offered).toMatchObject({ view: "inbox", layer: "inbox-list", controls: expect.arrayContaining([
        expect.objectContaining({ role: "button", label: "Load more", id: expect.any(String) as unknown }) as unknown,
      ]) as unknown });
      expect(JSON.stringify(offered)).not.toMatch(/Private Inbox newsletter|g30|p25|@mail.test/u);
      return offered?.controls.find(({ label }) => label === "Load more")?.id ?? "";
    };
    try {
      const stale = await offerPage();
      await page.getByRole("button", { name: "Sent", exact: true }).click();
      await expect.element(more).not.toBeInTheDocument();
      await page.getByRole("button", { name: "Inbox", exact: true }).click();
      await expect.element(more).toBeEnabled();
      expect(suiteBridge()?.perform(stale)).toBe("refused");
      const current = await offerPage();
      const mounted = messages.element();
      const original = Array.from(mounted.children);
      expect(suiteBridge()?.perform(current)).toBe("pending");
      expect(suiteBridge()?.status(current)).toBe("pending");
      expect(mounted.children).toHaveLength(25);
      await expect.element(lastMessage).not.toBeInTheDocument();
      await expect.poll(() => world.inbox.pageReads.some(({ query, cursor }) => query === "in:inbox" && cursor === "p25")).toBe(true);
      heldPage.resolve();
      await expect.poll(() => suiteBridge()?.status(current)).toBe("applied");
      expect(messages.element()).toBe(mounted);
      expect(Array.from(mounted.children).slice(0, 25)).toEqual(original);
      expect(mounted.children).toHaveLength(28);
      await expect.element(lastMessage).toBeVisible();
      await expect.element(more).not.toBeInTheDocument();
      expect(suiteBridge()?.perform(current)).toBe("refused");
      expect([world.inbox.changes, world.inbox.attachmentReads, world.inbox.attached]).toEqual([[], [], []]);
      // spec/app/inbox/message.md, "Opening a row reads the exact message chosen while its account may be read"; spec/app/inbox/marking.md, "Opening an unread message marks it read once in a session, silently, and never again, even when it is not known to have worked"
      lastMessage.element().scrollIntoView({ block: "center" });
      const target = "Open email in position 28";
      const captured = suiteOffer();
      const held = captured?.controls.find(({ label }) => label === target);
      expect(held).toEqual({ role: "button", label: target, id: expect.any(String) as unknown, consequence: "destructive" });
      expect(JSON.stringify(captured)).not.toMatch(/Private Inbox newsletter|g30|@mail.test/u);
      expect(suiteBridge()?.perform(held?.id ?? "")).toBe("refused");
      messages.element().firstElementChild?.scrollIntoView();
      expect(suiteBridge()?.perform(held?.id ?? "", undefined, true)).toBe("refused");
      expect(world.inbox.changes).toEqual([]);
      lastMessage.element().scrollIntoView({ block: "center" });
      await actThin(target, undefined, true);
      await expect.element(page.getByRole("main", { name: "Private Inbox newsletter 30", exact: true })).toBeVisible();
      await expect.poll(() => world.inbox.changes).toEqual(["mark-read g30"]);
      // spec/app/inbox/drafts.md, "Story: Write a message"; spec/app/inbox/letter.md, "Every change to what would be sent is a new revision"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
      const subject = page.getByRole("textbox", { name: "Subject", exact: true });
      const body = page.getByRole("textbox", { name: "Message", exact: true });
      const options = page.getByRole("button", { name: "More actions", exact: true });
      const reviewedFields = ["Subject", "Message"].map((label) => ({ label, role: "field", consequence: "destructive", id: expect.any(String) as unknown }));
      for (const [action, layer] of [["Reply", "inbox-reply"], ["Reply all", "inbox-reply-all"], ["Forward", "inbox-forward"]] as const) {
        await actThin("More actions");
        const menu = suiteOffer();
        expect(menu).toMatchObject({ layer: "inbox-message-actions", controls: ["Reply", "Reply all", "Forward"]
          .map((label) => ({ label, role: "button", id: expect.any(String) as unknown })) });
        expect(JSON.stringify(menu)).not.toMatch(/Private|newsletter|@mail.test|g30|Mark read|Trash|Archive|Send/u);
        if (action === "Reply") {
          expectMenuAnswer("inbox", "More actions");
          const retired = menu?.controls[0]?.id ?? "";
          await userEvent.keyboard("{Escape}");
          await expect.element(options).toHaveAttribute("aria-expanded", "false");
          await actThin("More actions");
          expect(suiteBridge()?.perform(retired)).toBe("refused");
        }
        await actThin(action);
        await expect.element(subject).toHaveValue(`${action === "Forward" ? "Fwd" : "Re"}: Private Inbox newsletter 30`);
        await expect.poll(() => suiteOffer()?.layer).toBe(layer);
        const draft = suiteOffer();
        expect(draft?.controls).toEqual(reviewedFields);
        expect(JSON.stringify(draft)).not.toMatch(/Private|newsletter|@mail.test|g30|Forwarded message/u);
        const stale = draft?.controls.find(({ label }) => label === "Message")?.id ?? "";
        await subject.fill("Owner subject");
        expect(suiteBridge()?.perform(stale, "Earlier version", true)).toBe("refused");
        await actThin("Subject", "This week", true);
        await expect.element(subject).toHaveValue("This week");
        if (action === "Forward") expect(body.element()).toHaveProperty("value", expect.stringContaining("About Private Inbox newsletter 30\nNext edition on Thursday"));
        else await expect.element(body).toHaveValue("");
        const reply = `Thanks for the update.\n\t${action} draft`;
        await actThin("Message", reply, true);
        await expect.element(body).toHaveValue(reply);
        expect(JSON.stringify(suiteBridge()?.read())).not.toMatch(/This week|Thanks for|Private|newsletter|@mail.test/u);
        await later(alpha, 2_000);
        await page.getByRole("button", { name: "Back from draft", exact: true }).click();
        await expect.element(options).toBeEnabled();
      }
      expect([world.inbox.drafts.size, world.inbox.attached]).toEqual([0, []]);
      await actThin("Back to the list");
      expect(messages.element()).toBe(mounted);
      expect(world.inbox.changes).toEqual(["mark-read g30"]);
    } finally {
      heldPage.resolve();
    }
  }, 30_000);

  const openSuiteInbox = async (start: "unavailable" | "recovered") => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    world.slots.add("inbox-saved-bodies");
    const fixture = world.inbox.mail.find(({ card }) => card.id === "g1");
    if (fixture === undefined) throw new Error("Missing Inbox message fixture");
    fixture.card = { ...fixture.card, isUnread: false, labels: fixture.card.labels.filter((label) => label !== "UNREAD") };
    const privateFile = "Private reviewed Inbox attachment.txt";
    const privateContents = "Fixture private content from the reviewed Inbox attachment";
    const attachmentBytes = new TextEncoder().encode(privateContents);
    fixture.files = [...(fixture.files ?? []), { partId: "2", name: privateFile, mimeType: "text/plain", size: attachmentBytes.length, supported: true }];
    fixture.attachmentData = { ...fixture.attachmentData, "2": attachmentBytes };
    const arrived = letter(78, "Latest Inbox result after refresh", ["INBOX"]);
    const recovered = letter(79, "A recovered Inbox result", ["INBOX"]);
    if (start === "recovered") world.inbox.mail.unshift(recovered, arrived);
    const replies: { unavailable: boolean; sent?: Promise<void>; inbox?: Promise<void>; accounts?: Promise<void> } = {
      unavailable: start === "unavailable",
    };
    const { cloud } = services(world);
    const mount = () => openOver(fakeWorld(world, { cloud: async (request) => {
      const url = new URL(request.url);
      if (replies.accounts !== undefined && url.pathname === "/api/v1/eliza/google/accounts") await replies.accounts;
      const answer = await cloud(request);
      if (replies.sent !== undefined && url.pathname.endsWith("/gmail/search") && url.searchParams.get("query") === "in:sent") await replies.sent;
      if (replies.unavailable && url.pathname.endsWith("/gmail/search") && url.searchParams.get("query") === "in:inbox"
        && !url.searchParams.has("pageToken")) return Response.json({ error: "temporarily_unavailable" }, { status: 503 });
      if (replies.inbox !== undefined && url.pathname.endsWith("/gmail/search") && url.searchParams.get("query") === "in:inbox"
        && !url.searchParams.has("pageToken")) await replies.inbox;
      return answer;
    } }), only("view:Inbox", "notice"), { world, surface: { mode: "app", view: "Inbox" } });
    const app = await mount();
    const list = page.getByRole("list", { name: "Email messages" });
    const inboxReads = () => world.inbox.pageReads.filter(({ query, cursor }) => query === "in:inbox" && cursor === null).length;
    const standup = list.getByRole("button", { name: /Standup notes/ });
    return { app, mount, world, fixture, privateFile, privateContents, arrived, recovered, replies, list, inboxReads, standup };
  };

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Recovers Inbox folders and refreshes (spec/app/inbox/index.md, "Story: See my mail")', async () => {
    const { world, arrived, recovered, replies, list, inboxReads, standup } = await openSuiteInbox("unavailable");
    const initialFailure = page.getByText("Mail could not be read", { exact: true });
    const firstTryAgain = page.getByRole("button", { name: "Try again", exact: true });
    await expect.element(initialFailure).toBeVisible();
    await expect.element(firstTryAgain).toBeEnabled();
    await expect.element(list).not.toBeInTheDocument();
    const failedFirst = suiteOffer();
    expect(failedFirst).toMatchObject({ view: "inbox", layer: "inbox-list-unreachable", controls: expect.arrayContaining([
      { role: "button", label: "Try again", id: expect.any(String) as unknown },
    ]) as unknown });
    const initialPane = firstTryAgain.element().closest("[data-alpha-subview='inbox-list']");
    const retryFirst = failedFirst?.controls.find(({ label }) => label === "Try again")?.id ?? "";
    const heldFirst = Promise.withResolvers<void>();
    const failedFirstReads = inboxReads();
    expect(failedFirstReads).toBeGreaterThanOrEqual(2);
    replies.unavailable = false;
    const firstMessages = world.inbox.mail.splice(0);
    replies.inbox = heldFirst.promise;
    try {
      expect(suiteBridge()?.perform(retryFirst)).toBe("pending");
      await expect.poll(inboxReads).toBe(failedFirstReads + 1);
      await expect.element(list).not.toBeInTheDocument();
      expect(suiteBridge()?.status(retryFirst)).toBe("pending");
      heldFirst.resolve();
      await expect.poll(() => suiteBridge()?.status(retryFirst)).toBe("applied");
    } finally {
      delete replies.inbox;
      heldFirst.resolve();
      world.inbox.mail.push(...firstMessages);
    }
    await expect.element(initialFailure).not.toBeInTheDocument();
    const emptyInbox = page.getByText("Your Inbox is empty", { exact: true });
    await expect.element(emptyInbox).toBeVisible();
    expect(emptyInbox.element().closest("[data-alpha-subview='inbox-list']")).toBe(initialPane);
    await actThin("Mail options");
    await actThin("Refresh");
    await expect.element(standup).toBeEnabled();
    expect(standup.element().closest("[data-alpha-subview='inbox-list']")).toBe(initialPane);
    const folders = page.getByRole("group", { name: "Folder", exact: true });
    const sent = folders.getByRole("button", { name: "Sent", exact: true });
    const inboxFolder = folders.getByRole("button", { name: "Inbox", exact: true });
    const archiveFolder = folders.getByRole("button", { name: "Archive", exact: true });
    const sentNote = list.getByRole("button", { name: /Notes from me/ });
    await expect.element(sent).toBeEnabled();
    const primary = suiteOffer();
    expect(primary?.controls).toEqual(expect.arrayContaining([
      expect.objectContaining({ label: "Sent", role: "toggle", id: expect.any(String) as unknown }) as unknown,
      expect.objectContaining({ label: "Archive", role: "toggle", id: expect.any(String) as unknown }) as unknown,
    ]));
    expect(primary?.controls.find(({ label }) => label === "Inbox")).toBeUndefined();
    expect(JSON.stringify(primary)).not.toMatch(/Revised term sheet|Notes from me|gmail.example/u);
    const staleSent = primary?.controls.find(({ label }) => label === "Sent")?.id ?? "";
    const originalPane = folders.element().closest("[data-alpha-subview='inbox-list']");
    await sent.click();
    await expect.element(sentNote).toBeVisible();
    await inboxFolder.click();
    await expect.element(standup).toBeEnabled();
    expect(suiteBridge()?.perform(staleSent)).toBe("refused");

    const heldSent = Promise.withResolvers<void>();
    replies.sent = heldSent.promise;
    const sentId = suiteOffer()?.controls.find(({ label }) => label === "Sent")?.id ?? "";
    const beforeSent = world.inbox.pageReads.filter(({ query }) => query === "in:sent").length;
    try {
      expect(suiteBridge()?.perform(sentId)).toBe("pending");
      await expect.element(sent).toHaveAttribute("aria-pressed", "true");
      await expect.poll(() => world.inbox.pageReads.filter(({ query }) => query === "in:sent").length).toBe(beforeSent + 1);
      expect(suiteBridge()?.status(sentId)).toBe("pending");
      await expect.element(sentNote).not.toBeInTheDocument();
      heldSent.resolve();
      await expect.poll(() => suiteBridge()?.status(sentId)).toBe("applied");
    } finally {
      delete replies.sent;
      heldSent.resolve();
    }
    await expect.element(sentNote).toBeVisible();
    expect(suiteOffer()?.controls.find(({ label }) => label === "Sent")).toBeUndefined();
    await actThin("Archive");
    await expect.element(archiveFolder).toHaveAttribute("aria-pressed", "true");
    await expect.element(page.getByText("No archived messages", { exact: true })).toBeVisible();
    await actThin("Inbox");
    await expect.element(standup).toBeEnabled();
    expect(folders.element().closest("[data-alpha-subview='inbox-list']")).toBe(originalPane);
    expect(suiteOffer()?.controls).toEqual(expect.arrayContaining([
      expect.objectContaining({ label: "Compose", id: expect.any(String) as unknown }) as unknown,
      expect.objectContaining({ label: "More folders", id: expect.any(String) as unknown }) as unknown,
    ]) as unknown);
    const options = page.getByRole("button", { name: "Mail options", exact: true });
    await expect.element(options).toBeEnabled();
    const opener = suiteOffer()?.controls.find(({ label }) => label === "Mail options");
    await options.click();
    const refreshMail = page.getByRole("menuitem", { name: "Refresh", exact: true });
    await expect.element(refreshMail).toBeEnabled();
    await expect.element(page.getByRole("menuitem", { name: "Select emails", exact: true })).toBeVisible();
    const firstOptions = suiteOffer();
    expect({ opener, menu: firstOptions }).toMatchObject({
      opener: { role: "button", label: "Mail options", id: expect.any(String) as unknown },
      menu: { layer: "inbox-options", controls: [{ role: "button", label: "Refresh", id: expect.any(String) as unknown }] },
    });
    const staleRefresh = firstOptions?.controls[0]?.id ?? "";
    await userEvent.keyboard("{Escape}");
    await expect.element(refreshMail).not.toBeInTheDocument();
    await options.click();
    await expect.element(refreshMail).toBeEnabled();
    expect(suiteBridge()?.perform(staleRefresh)).toBe("refused");
    await userEvent.keyboard("{Escape}");
    await expect.element(refreshMail).not.toBeInTheDocument();
    await actThin("Mail options");
    await expect.element(refreshMail).toBeEnabled();
    const offeredRefresh = suiteOffer();
    expect(offeredRefresh).toMatchObject({ view: "inbox", layer: "inbox-options", controls: [{ role: "button", label: "Refresh", id: expect.any(String) as unknown }] });
    expect(JSON.stringify(offeredRefresh)).not.toMatch(/Select emails|Google account|Revised term sheet|gmail.example/u);
    const menu = refreshMail.element().closest("[data-alpha-suite-layer='inbox-options']");
    const refreshId = offeredRefresh?.controls[0]?.id ?? "";
    const heldRefresh = Promise.withResolvers<void>();
    world.inbox.mail.unshift(arrived);
    const newRow = list.getByRole("button", { name: new RegExp(arrived.card.subject, "u") });
    const priorReads = inboxReads();
    replies.inbox = heldRefresh.promise;
    try {
      expect(suiteBridge()?.perform(refreshId)).toBe("pending");
      await expect.poll(inboxReads).toBe(priorReads + 1);
      await expect.element(refreshMail).not.toBeInTheDocument();
      await expect.element(newRow).not.toBeInTheDocument();
      expect(suiteBridge()?.status(refreshId)).toBe("pending");
      heldRefresh.resolve();
      await expect.poll(() => suiteBridge()?.status(refreshId)).toBe("applied");
    } finally {
      delete replies.inbox;
      heldRefresh.resolve();
    }
    await expect.element(newRow).toBeVisible();
    expect(menu?.isConnected).toBe(false);
    expect(folders.element().closest("[data-alpha-subview='inbox-list']")).toBe(originalPane);
    replies.unavailable = true;
    await options.click();
    await refreshMail.click();
    const failedList = page.getByText("Gmail could not be reached", { exact: true });
    const tryAgain = page.getByRole("button", { name: "Try again", exact: true });
    await expect.element(failedList).toBeVisible();
    await expect.element(tryAgain).toBeEnabled();
    const failedOffer = suiteOffer();
    expect(failedOffer).toMatchObject({ view: "inbox", layer: "inbox-list-unreachable", controls: expect.arrayContaining([
      { role: "button", label: "Compose", id: expect.any(String) as unknown },
      { role: "button", label: "More folders", id: expect.any(String) as unknown },
      { role: "button", label: "Try again", id: expect.any(String) as unknown },
    ]) as unknown });
    expect(JSON.stringify(failedOffer)).not.toMatch(/Reconnect Gmail|Revised term sheet|gmail.example|temporarily_unavailable/u);
    const staleRetry = failedOffer?.controls.find(({ label }) => label === "Try again")?.id ?? "";
    const beforeOwnerRetry = inboxReads();
    await tryAgain.click();
    await expect.poll(inboxReads).toBe(beforeOwnerRetry + 2);
    await expect.element(failedList).toBeVisible();
    expect(suiteBridge()?.perform(staleRetry)).toBe("refused");

    const repeatedRetry = suiteOffer()?.controls.find(({ label }) => label === "Try again")?.id ?? "";
    const beforeRepeatedRetry = inboxReads();
    expect(suiteBridge()?.perform(repeatedRetry)).toBe("pending");
    await expect.poll(inboxReads).toBe(beforeRepeatedRetry + 2);
    await expect.element(failedList).toBeVisible();
    await expect.poll(() => suiteBridge()?.status(repeatedRetry), { timeout: 4_500 }).toBe("uncertain");

    replies.unavailable = false;
    const retryId = suiteOffer()?.controls.find(({ label }) => label === "Try again")?.id ?? "";
    const heldRetry = Promise.withResolvers<void>();
    world.inbox.mail.unshift(recovered);
    const recoveredRow = list.getByRole("button", { name: new RegExp(recovered.card.subject, "u") });
    const beforeRetry = inboxReads();
    replies.inbox = heldRetry.promise;
    try {
      expect(suiteBridge()?.perform(retryId)).toBe("pending");
      await expect.poll(inboxReads).toBe(beforeRetry + 1);
      await expect.element(recoveredRow).not.toBeInTheDocument();
      expect(suiteBridge()?.status(retryId)).toBe("pending");
      heldRetry.resolve();
      await expect.poll(() => suiteBridge()?.status(retryId)).toBe("applied");
    } finally {
      delete replies.inbox;
      heldRetry.resolve();
    }
    await expect.element(recoveredRow).toBeVisible();
    await expect.element(failedList).not.toBeInTheDocument();
    expect(folders.element().closest("[data-alpha-subview='inbox-list']")).toBe(originalPane);
    await expect.element(standup).toBeEnabled();
    expect([world.inbox.changes, world.inbox.attached, world.inbox.attachmentReads]).toEqual([[], [], []]);
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/inbox/index.md, "Story: See my mail"; spec/app/inbox/index.md, "Story: See my last list when offline"
  it('Returns from Inbox messages (spec/app/inbox/message.md, "Story: Read a message")', async () => {
    const { app, mount, world, fixture, privateFile, privateContents, replies, list, inboxReads, standup } = await openSuiteInbox("recovered");
    const revised = list.getByRole("button", { name: /Revised term sheet/ });
    const back = page.getByRole("button", { name: "Back to the list", exact: true });
    const standupMessage = page.getByRole("main", { name: "Standup notes", exact: true });
    const revisedMessage = page.getByRole("main", { name: "Revised term sheet", exact: true });
    await expect.element(standup).toBeEnabled();
    const openSearch = page.getByRole("button", { name: "Search email", exact: true });
    const search = page.getByRole("searchbox", { name: "Search mail", exact: true });
    const closeSearch = page.getByRole("button", { name: "Back to inbox", exact: true });
    const query = "private budget test query";
    const targetList = list.element();
    const pageReads = [...world.inbox.pageReads];
    await expect.element(openSearch).toBeEnabled();
    await actThin("Search email");
    await expect.element(search).toHaveValue("");
    const openedSearch = suiteOffer();
    const emailInPosition = (position: number) => ({ role: "button", label: `Open email in position ${position}`, consequence: "destructive", id: expect.any(String) as unknown });
    const emailRows = () => [...list.element().children].flatMap((item, at) => {
      const box = item.getBoundingClientRect();
      return box.top >= 0 && box.bottom <= innerHeight ? [emailInPosition(at + 1)] : [];
    });
    expect(openedSearch).toMatchObject({ view: "inbox", layer: "inbox-search", controls: [
      { role: "button", label: "Back to inbox", id: expect.any(String) as unknown },
      { role: "field", label: "Search mail", id: expect.any(String) as unknown },
      ...emailRows(),
    ] });
    const beforeEditing = openedSearch?.controls[2]?.id ?? "";
    expect(beforeEditing).not.toBe("");
    expect(suiteBridge()?.perform(beforeEditing)).toBe("refused");
    const beforeTyping = openedSearch?.controls.find(({ label }) => label === "Search mail")?.id ?? "";
    await search.fill("Something the owner typed");
    await search.fill("");
    expect(suiteBridge()?.perform(beforeEditing, undefined, true)).toBe("refused");
    expect(suiteBridge()?.perform(beforeTyping, query)).toBe("refused");
    await actThin("Search mail", query);
    await expect.element(search).toHaveValue(query);
    const clearDraft = page.getByRole("button", { name: "Clear search", exact: true });
    await expect.element(clearDraft).toBeVisible();
    await expect.element(clearDraft).toBeEnabled();
    const offeredClear = suiteOffer();
    const clearControl = offeredClear?.controls.find(({ label }) => label === "Clear search");
    expect(clearControl).toEqual({ role: "button", label: "Clear search", id: expect.any(String) as unknown });
    expect(JSON.stringify(offeredClear)).not.toContain(query);
    const heldSearch = search.element();
    await search.fill("Typing remained with the owner");
    await search.fill(query);
    expect(suiteBridge()?.perform(clearControl?.id ?? "")).toBe("refused");
    await actThin("Clear search");
    await expect.element(search).toHaveValue("");
    await expect.element(clearDraft).toBeEnabled();
    expect(suiteOffer()?.controls.find(({ label }) => label === "Clear search")).toBeUndefined();
    expect(search.element()).toBe(heldSearch);
    expect(world.inbox.pageReads).toEqual(pageReads);
    await actThin("Search mail", query);
    for (const privateValue of [query, world.inbox.google?.email ?? "missing account", fixture.card.subject]) {
      expect(JSON.stringify(suiteOffer())).not.toContain(privateValue);
    }
    await actThin("Back to inbox");
    await expect.element(openSearch).toBeEnabled();
    expect(list.element()).toBe(targetList);
    expect(world.inbox.pageReads).toEqual(pageReads);

    await openSearch.click();
    await search.fill(query);
    const beforeSubmitting = suiteOffer()?.controls.find(({ label }) => label === "Search mail")?.id ?? "";
    expect(beforeSubmitting).not.toBe("");
    const loadingSearch = Promise.withResolvers<void>();
    world.inbox.pageReply = loadingSearch.promise;
    try {
      await userEvent.keyboard("{Enter}");
      await expect.poll(() => world.inbox.pageReads.at(-1)?.query).toContain(query);
      expect(suiteBridge()?.perform(beforeSubmitting, "stale query")).toBe("refused");
      expect(suiteOffer()).toBeUndefined();
    } finally {
      delete world.inbox.pageReply;
      loadingSearch.resolve();
    }
    await expect.element(page.getByText("No messages match this search", { exact: true })).toBeVisible();
    const emptyResults = suiteOffer();
    expect(emptyResults?.controls.map(({ label }) => label)).toEqual(["Back to inbox", "Search mail", "Clear search"]);
    expect(JSON.stringify(emptyResults)).not.toContain(query);
    const submittedReads = world.inbox.pageReads.length;
    expect(suiteBridge()?.perform(emptyResults?.controls.find(({ label }) => label === "Search mail")?.id ?? "", "")).toBe("refused");
    await expect.element(search).toHaveValue(query);
    const retiredClear = suiteOffer()?.controls.find(({ label }) => label === "Clear search")?.id ?? "";
    expect(retiredClear).not.toBe("");
    await search.fill("Owner changed the search");
    await search.fill(query);
    expect(suiteBridge()?.perform(retiredClear)).toBe("refused");
    await actThin("Search mail", "Standup");
    await expect.element(search).toHaveValue("Standup");
    expect(world.inbox.pageReads).toHaveLength(submittedReads);
    const staleBack = suiteOffer()?.controls.find(({ label }) => label === "Back to inbox")?.id ?? "";
    expect(staleBack).not.toBe("");
    await search.click();
    await userEvent.keyboard("{Enter}");
    await expect.element(standup).toBeEnabled();
    expect(suiteBridge()?.perform(staleBack)).toBe("refused");
    await expect.element(closeSearch).toBeEnabled();
    const found = suiteOffer();
    expect(found?.controls.slice(3)).toEqual([emailInPosition(1)]);
    expect(JSON.stringify(found)).not.toMatch(/Standup|Sam Okafor|okafor.example|Quick notes/u);
    await actThin("Open email in position 1", undefined, true);
    await expect.element(standupMessage.getByText(/Quick notes from standup/)).toBeVisible();
    await actThin("Back to the list");
    await expect.element(search).toHaveValue("Standup");
    await expect.element(standup).toBeEnabled();
    expect(suiteOffer()?.layer).toBe("inbox-search");
    const returnFromResults = async (action: "Clear search" | "Back to inbox") => {
      const matchingResults = suiteOffer();
      expect(JSON.stringify(matchingResults)).not.toContain("Standup");
      const leaveResults = matchingResults?.controls.find(({ label }) => label === action)?.id ?? "";
      const beforeLeaving = inboxReads();
      const heldReturn = Promise.withResolvers<void>();
      replies.inbox = heldReturn.promise;
      try {
        expect(suiteBridge()?.perform(leaveResults)).toBe("pending");
        await expect.poll(inboxReads).toBe(beforeLeaving + 1);
        expect(suiteBridge()?.status(leaveResults)).toBe("pending");
        expect(suiteBridge()?.perform(leaveResults)).toBe("refused");
        heldReturn.resolve();
        await expect.poll(() => suiteBridge()?.status(leaveResults)).toBe("applied");
      } finally {
        delete replies.inbox;
        heldReturn.resolve();
      }
      expect(inboxReads()).toBe(beforeLeaving + 1);
    };
    const resultField = search.element();
    // spec/app/inbox/index.md, "Inbox reads ahead only from a fresh list on screen"
    const readBeforeClear = world.inbox.bodyReads.length;
    const changesBeforeClear = [...world.inbox.changes];
    const ahead = world.inbox.mail.slice(0, 2).map(({ card }) => card.id).sort();
    await returnFromResults("Clear search");
    expect(search.element()).toBe(resultField);
    await expect.element(search).toHaveValue("");
    await expect.element(revised).toBeEnabled();
    await expect.poll(() => world.inbox.bodyReads.slice(readBeforeClear).sort()).toEqual(ahead);
    expect(world.inbox.changes).toEqual(changesBeforeClear);
    await expect.element(revisedMessage).not.toBeInTheDocument();
    await expect.element(standupMessage).not.toBeInTheDocument();
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Back to inbox", "Search mail", ...emailRows().map(({ label }) => label)]);
    await search.fill("Standup");
    await userEvent.keyboard("{Enter}");
    await expect.element(revised).not.toBeInTheDocument();
    await expect.element(standup).toBeEnabled();
    await returnFromResults("Back to inbox");
    await expect.element(search).not.toBeInTheDocument();
    await expect.element(standup).toBeEnabled();
    await page.getByRole("button", { name: "More folders", exact: true }).click();
    await page.getByRole("menuitemradio", { name: "Drafts", exact: true }).click();
    await expect.element(page.getByText("No drafts", { exact: true })).toBeVisible();
    expect(suiteOffer()?.controls.length).toBeGreaterThan(0);
    await page.getByRole("group", { name: "Folder", exact: true }).getByRole("button", { name: "Inbox", exact: true }).click();
    await expect.element(standup).toBeEnabled();
    const retained = list.element();
    await page.viewport(1280, 800);
    const openedPosition = [...retained.children].findIndex((item) => item.contains(standup.element())) + 1;
    expect(openedPosition).toBeGreaterThan(1);
    await actThin(emailInPosition(openedPosition).label, undefined, true);
    await expect.element(standupMessage.getByText(/Quick notes from standup/)).toBeVisible();
    await expect.element(standup).toHaveAttribute("aria-current", "true");
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Back to the list", "More actions"]);
    await actThin("Back to the list");
    await expect.element(standup).toBeEnabled();
    expect(list.element()).toBe(retained);
    await page.viewport(390, 844);
    await standup.click();
    await expect.element(standupMessage.getByText(/Quick notes from standup/)).toBeVisible();
    await expect.element(back).toBeEnabled();
    const captured = suiteBridge()?.read();
    expect(captured?.offer).toMatchObject({ view: "inbox", layer: "inbox-message", controls: [
      { role: "button", label: "Back to the list", id: expect.any(String) as unknown },
      { role: "button", label: "More actions", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(captured)).not.toMatch(/Standup notes|Quick notes from standup|sam@okafor|Reply|Archive/u);
    const retired = captured?.offer?.controls[0]?.id ?? "";
    await back.click();
    await expect.element(standup).toBeVisible();
    await revised.click();
    await expect.element(revisedMessage.getByText(/Need your eyes by Friday/)).toBeVisible();
    expect(suiteBridge()?.perform(retired)).toBe("refused");

    await actThin("More actions");
    await expect.element(page.getByRole("menuitem", { name: "Forward", exact: true })).toBeVisible();
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Reply"]);
    await userEvent.keyboard("{Escape}");
    await expect.poll(() => suiteOffer()?.layer).toBe("inbox-message");
    const beforeReview = suiteOffer()?.controls[0]?.id ?? "";
    expect(beforeReview).not.toBe("");
    const attachment = page.getByRole("button", { name: /^Open Term sheet v3\.pdf/ });
    await attachment.click();
    const review = page.getByRole("dialog", { name: "Open this file?", exact: true });
    await expect.element(review).toBeVisible();
    expect(suiteBridge()?.perform(beforeReview)).toBe("refused");
    expect(suiteOffer()).toBeUndefined();
    await review.getByRole("button", { name: "Cancel", exact: true }).click();
    // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
    const openTextFile = page.getByRole("button", { name: /^Open Private reviewed Inbox attachment\.txt/u });
    const preview = page.getByRole("dialog", { name: privateFile, exact: true });
    const closeFile = preview.getByRole("button", { name: "Close", exact: true });
    const openPreview = async (retiredClose?: string) => {
      await openTextFile.click();
      await expect.element(review).toBeVisible();
      if (retiredClose) expect(suiteBridge()?.perform(retiredClose)).toBe("refused");
      expect(suiteOffer()).toBeUndefined();
      await review.getByRole("button", { name: "Open", exact: true }).click();
      await expect.element(preview.getByText(privateContents, { exact: true })).toBeVisible();
      await expect.element(closeFile).toBeEnabled();
      if (retiredClose) expect(suiteBridge()?.perform(retiredClose)).toBe("refused");
      const attachmentOffer = suiteOffer();
      expect(attachmentOffer).toMatchObject({ layer: "inbox-attachment", controls: [
        { role: "button", label: "Close", id: expect.any(String) as unknown },
      ] });
      const attachmentScreen = seeScreen(document);
      expect([attachmentScreen?.layer, attachmentScreen?.controls.map(({ control }) => control.label)]).toEqual(["Attachment", ["Close"]]);
      expect([JSON.stringify(attachmentOffer), attachmentScreen?.text].join(" ")).not.toMatch(/Revised|Private reviewed Inbox|Fixture private content|SHA-256|Save as|Save/u);
      return attachmentOffer?.controls[0]?.id ?? "";
    };
    const closePreview = async (retiredClose: string) => {
      const reader = revisedMessage.element();
      await openPreview(retiredClose);
      const before = [[...world.inbox.bodyReads], [...world.inbox.attachmentReads], world.inbox.savedAttachments.size, [...world.inbox.changes]];
      const closed = await actThin("Close");
      await expect.element(preview).not.toBeInTheDocument();
      await expect.element(openTextFile).toBeEnabled();
      expect(revisedMessage.element()).toBe(reader);
      expect([world.inbox.bodyReads, world.inbox.attachmentReads, world.inbox.savedAttachments.size, world.inbox.changes]).toEqual(before);
      return closed;
    };
    const retainedMessage = revisedMessage.element();
    const olderAttachment = await openPreview();
    await closeFile.click();
    await expect.element(preview).not.toBeInTheDocument();
    await expect.element(openTextFile).toBeEnabled();
    const closedAttachment = await closePreview(olderAttachment);
    expect(revisedMessage.element()).toBe(retainedMessage);
    expect(world.inbox.attachmentReads).toEqual(["g1/2", "g1/2"]);
    expect(world.inbox.savedAttachments.size).toBe(0);
    await actThin("Back to the list");
    await expect.element(revised).toHaveFocus();
    expect(list.element()).toBe(retained);
    await actThin("Search email");
    await search.fill("Revised");
    await userEvent.keyboard("{Enter}");
    await expect.element(standup).not.toBeInTheDocument();
    await expect.element(revised).toBeEnabled();
    expect(list.element().firstElementChild?.contains(revised.element())).toBe(true);
    await actThin("Open email in position 1", undefined, true);
    await expect.element(openTextFile).toBeEnabled();
    await closePreview(closedAttachment);
    await actThin("Back to the list");
    await expect.element(search).toHaveValue("Revised");
    await expect.element(revised).toBeEnabled();
    expect(suiteOffer()?.layer).toBe("inbox-search");
    await actThin("Back to inbox");
    await expect.element(standup).toBeEnabled();
    world.inbox.offline = true;
    await page.getByRole("button", { name: "Mail options", exact: true }).click();
    await page.getByRole("menuitem", { name: "Refresh", exact: true }).click();
    await expect.element(page.getByText("You are offline", { exact: true })).toBeVisible();
    await expect.poll(() => world.secrets.has("inbox-saved-bodies")).toBe(true);
    await app.close();

    const held = Promise.withResolvers<void>();
    replies.accounts = held.promise;
    try {
      await mount();
      await expect.element(page.getByText("Saved list", { exact: true })).toBeVisible();
      await expect.element(revised).toBeVisible();
      expect(suiteOffer()?.controls.length).not.toBe(0);
      expect(suiteOffer()?.controls.find(({ label }) => label === "Search email")).toBeUndefined();
    } finally {
      held.resolve();
    }
    const messageList = { protocol: "ai.alphacompute.screen.v1", view: "inbox", layer: "inbox-list", revision: expect.any(Number) as unknown, controls: [] };
    await expect.poll(() => suiteOffer()).toEqual(messageList);
    await revised.click();
    await expect.element(page.getByText("Saved copy · Links and attachments are off", { exact: true })).toBeVisible();
    await expect.element(revisedMessage.getByText(/Need your eyes by Friday/)).toBeVisible();
    await expect.element(attachment).not.toBeInTheDocument();
    const saved = suiteBridge()?.read();
    expect(saved?.offer).toMatchObject({ layer: "inbox-message", controls: [{ role: "button", label: "Back to the list", id: expect.any(String) as unknown }] });
    expect(JSON.stringify(saved)).not.toMatch(/Revised term sheet|Need your eyes|northpoint|Term sheet v3/u);
    await actThin("Back to the list");
    await expect.element(revised).toBeVisible();
    expect(suiteOffer()).toEqual(messageList);
    expect([world.inbox.changes, world.inbox.attached, world.inbox.attachmentReads]).toEqual([[], [], ["g1/2", "g1/2", "g1/2"]]);
  }, 30_000);

  const openSuiteFiles = async () => {
    await page.viewport(390, 844);
    const checkDraft = async (heading: string, layer: string, label: string, value: string, choice?: string) => {
      const dialog = page.getByRole("dialog", { name: heading, exact: true });
      const name = dialog.getByRole("textbox", { name: "Name", exact: true });
      await expect.element(name).toBeVisible();
      expect(suiteOffer()).toMatchObject({ layer });
      await actThin("Name", value);
      await expect.element(name).toHaveValue(value);
      if (choice) {
        await actThin(choice);
        await expect.element(dialog.getByRole("button", { name: choice, exact: true })).toHaveAttribute("aria-pressed", "true");
      }
      const offer = suiteOffer();
      expect(JSON.stringify(offer)).not.toContain(value);
      expect(offer?.controls.find((control) => control.label === label)).toEqual({ role: "button", label, consequence: "outward" });
      await actThin("Cancel");
      await expect.element(dialog).not.toBeInTheDocument();
    };

    const library = { ...scene(), phone: true };
    const unindexedName = "Unindexed download.txt";
    library.files.stored.push({ volume: "primary", path: `Download/${unindexedName}`, directory: false, mimeType: "text/plain", size: 6, modified: 8, indexed: false });
    const folderName = "Private download folder";
    library.files.stored.push({ volume: "primary", path: `Download/${folderName}`, directory: true, mimeType: "", size: 0, modified: 4 });
    const trashedName = "Discarded budget.txt";
    const discarded = [trashedName, "Old travel plan.txt"].map((name, index) => ({
      id: String(91 + index), was: { volume: "primary", path: `Documents/${name}`, directory: false, mimeType: "text/plain", size: 720, modified: 4 }, deletedAt: library.now,
    }));
    library.files.trash.push(...discarded);
    const paths = () => library.files.stored.map(({ volume, path }) => [volume, path]);
    const original = paths();
    const filesApp = await openOver(fakeWorld(library), only("view:Files", "notice"), { world: library, surface: { mode: "app", view: "Files" } });
    await expect.element(page.getByRole("button", { name: "Files tools", exact: true })).toBeVisible();
    const sections = page.getByRole("group", { name: "Categories", exact: true });
    await expect.element(sections.getByRole("button", { name: "All files", exact: true })).toBeVisible();
    const pressBeforeRead = async (label: string, method: "storageList" | "storageState" = "storageList") => {
      const read = Promise.withResolvers<void>();
      const ready = library.files.gate;
      const calls = library.files.calls.length;
      library.files.gate = read.promise;
      try {
        const id = suiteOffer()?.controls.find((control) => control.label === label)?.id ?? "";
        expect(id).not.toBe("");
        expect(suiteBridge()?.perform(id)).toBe("pending");
        await expect.poll(() => library.files.calls.slice(calls).filter((call) => call === method)).toEqual([method]);
        expect(suiteBridge()?.status(id)).toBe("pending");
        read.resolve();
        await expect.poll(() => suiteBridge()?.status(id)).toBe("applied");
        return id;
      } finally {
        read.resolve();
        library.files.gate = ready;
      }
    };
    const browseRows = page.getByRole("group", { name: "Listed", exact: true });
    const ownerSortFolderRows = async (label: string) => {
      await page.getByRole("button", { name: "Files options", exact: true }).click();
      await page.getByRole("menuitem", { name: label, exact: true }).click();
    };
    const ownerCancel = page.getByRole("button", { name: "Cancel", exact: true });
    const ownerSelect = page.getByRole("menuitem", { name: "Select", exact: true });
    const ownerSelectAll = page.getByRole("button", { name: "Select all", exact: true });
    return {
      library, paths, original, filesApp, unindexedName, folderName, sections, browseRows, pressBeforeRead, ownerSortFolderRows,
      ownerCancel, ownerSelect, ownerSelectAll, checkDraft, trashedName, discarded,
    };
  };

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/files/index.md, "Story: Browse my storage"; spec/app/files/index.md, "Story: Change my files"; spec/app/files/trash.md, "Story: See what is in the Trash"
  it('Works suite Files controls (spec/app/files/index.md, "Story: Arrange and filter what I see")', async () => {
    const {
      library, paths, original, filesApp, unindexedName, folderName, sections, browseRows, pressBeforeRead, ownerSortFolderRows,
      ownerCancel, ownerSelect, ownerSelectAll, checkDraft, trashedName, discarded,
    } = await openSuiteFiles();
    const storage = page.getByRole("group", { name: "Storage", exact: true });
    const card = storage.getByRole("button", { name: "SD card", exact: true });
    await expect.element(card).toBeEnabled();
    const volumeRows = () => suiteOffer()?.controls.filter(({ label }) => label.startsWith("Open volume in position "));
    const primaryVolume = "Open volume in position 1";
    const secondVolume = "Open volume in position 2";
    expect(volumeRows()?.map(({ label }) => label)).toEqual([primaryVolume, secondVolume]);
    expect(JSON.stringify(suiteOffer())).not.toMatch(/Internal storage|SD card|primary|free of|song\.mp3/u);
    const clippedCard = volumeRows()?.[1]?.id ?? "";
    expect(clippedCard).not.toBe("");
    const beforeClip = library.files.calls.length;
    const storagePort = storage.element().closest<HTMLElement>("[data-screen-scrollport]");
    if (storagePort === null) throw new Error("Storage rows need their scrolling viewport");
    const storageHeight = storagePort.style.maxHeight;
    const cardBox = card.element().getBoundingClientRect();
    try {
      storagePort.style.maxHeight = `${cardBox.top + cardBox.height / 2 - storagePort.getBoundingClientRect().top}px`;
      const clip = storagePort.getBoundingClientRect().bottom;
      expect(card.element().getBoundingClientRect().top).toBeLessThan(clip);
      expect(card.element().getBoundingClientRect().bottom).toBeGreaterThan(clip);
      expect(suiteBridge()?.perform(clippedCard)).toBe("refused");
      expect(volumeRows()?.map(({ label }) => label)).toEqual([primaryVolume]);
      expect(library.files.calls.slice(beforeClip)).not.toContain("storageList");
    } finally {
      storagePort.style.maxHeight = storageHeight;
    }
    const previousCard = volumeRows()?.[1]?.id ?? "";
    expect(previousCard).not.toBe("");
    const storageRuntime = files.runtime(filesApp.alpha);
    await storageRuntime.runPromise(Effect.flatMap(Storage, (machine) => machine.send({ type: "refresh" }, From.owner)));
    await until(filesApp.alpha, storageRuntime, Storage, (state) => state.storage.status === "Loaded");
    expect(suiteBridge()?.perform(previousCard)).toBe("refused");
    await pressBeforeRead(secondVolume);
    const folderPath = page.getByRole("navigation", { name: "Folder path", exact: true });
    await expect.element(folderPath.getByText("SD card", { exact: true })).toHaveAttribute("aria-current", "location");
    const song = browseRows.getByRole("button", { name: "song.mp3", exact: true });
    await expect.element(song).toBeVisible();
    expect(JSON.stringify(suiteOffer())).not.toMatch(/SD card|song\.mp3/u);
    const rootSong = song.element();
    const rootReads = library.files.calls.length;
    const emptySelectionTitle = page.getByRole("heading", { name: "0 selected", exact: true });
    await actThin("Files options");
    expectMenuAnswer("files", "Files options");
    await actThin("Select");
    await expect.element(emptySelectionTitle).toBeVisible();
    await expect.element(song).toHaveAttribute("aria-pressed", "false");
    await expect.element(ownerSelectAll).toBeEnabled();
    const rootSelection = suiteOffer();
    expect(rootSelection).toMatchObject({ layer: "files-selection-empty", controls: [
      { role: "button", label: "Cancel selection", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(rootSelection)).not.toMatch(/SD card|song\.mp3/u);
    await actThin("Cancel selection");
    await expect.element(emptySelectionTitle).not.toBeInTheDocument();
    expect(song.element()).toBe(rootSong);
    expect(library.files.calls).toHaveLength(rootReads);
    await actThin("Back");
    await expect.element(card).toBeEnabled();
    await pressBeforeRead(primaryVolume);
    await expect.element(browseRows.getByRole("button", { name: "Download", exact: true })).toBeVisible();
    await actThin("Back");
    expect(paths()).toEqual(original);
    const trash = page.getByRole("button", { name: "Trash", exact: true });
    trash.element().scrollIntoView({ block: "center" });
    await expect.element(trash).toBeVisible();
    await expect.element(trash).toBeEnabled();
    const offeredTrash = suiteOffer()?.controls.find(({ label }) => label === "Trash");
    expect(offeredTrash).toEqual({ role: "button", label: "Trash", id: expect.any(String) as unknown });
    const openTrash = offeredTrash?.id ?? "";
    const trashRead = Promise.withResolvers<void>();
    const trashCalls = library.files.calls.length;
    library.files.hold = trashRead.promise;
    try {
      expect(suiteBridge()?.perform(openTrash)).toBe("pending");
      await expect.poll(() => library.files.calls.slice(trashCalls).filter((call) => call === "trashList")).toEqual(["trashList"]);
      expect(suiteBridge()?.status(openTrash)).toBe("pending");
      trashRead.resolve();
      await expect.poll(() => suiteBridge()?.status(openTrash)).toBe("applied");
    } finally {
      trashRead.resolve();
      delete library.files.hold;
    }
    const discardedRow = page.getByRole("button", { name: trashedName, exact: true });
    await expect.element(discardedRow).toBeVisible();
    await expect.element(page.getByRole("button", { name: "Restore all", exact: true })).toBeEnabled();
    await expect.element(page.getByRole("button", { name: "Empty", exact: true })).toBeEnabled();
    const trashOffer = suiteOffer();
    expect(trashOffer).toMatchObject({ layer: "files-trash", controls: [{ role: "button", label: "Files", id: expect.any(String) as unknown }] });
    expect(JSON.stringify(trashOffer)).not.toMatch(/Discarded budget|Old travel plan|Documents|Restore|Empty/u);
    const oldFiles = trashOffer?.controls[0]?.id;
    const beforeCancel = library.files.calls.length;
    const keptRow = discardedRow.element();
    await discardedRow.click();
    const trashDetails = page.getByRole("dialog", { name: trashedName, exact: true });
    await expect.element(trashDetails).toBeVisible();
    expect(suiteBridge()?.perform(oldFiles ?? "")).toBe("refused");
    const trashCard = suiteOffer();
    expect(trashCard).toMatchObject({ layer: "files-trash-item", controls: [{ role: "button", label: "Cancel", id: expect.any(String) as unknown }] });
    expect(JSON.stringify(trashCard)).not.toMatch(/Discarded budget|Old travel plan|Documents|Restore|Delete now/u);
    await trashDetails.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(trashDetails).not.toBeInTheDocument();
    await discardedRow.click();
    await expect.element(trashDetails).toBeVisible();
    expect(suiteBridge()?.perform(trashCard?.controls[0]?.id ?? "")).toBe("refused");
    await actThin("Cancel");
    await expect.element(trashDetails).not.toBeInTheDocument();
    await expect.element(discardedRow).toBeVisible();
    expect([suiteOffer()?.layer, discardedRow.element() === keptRow, library.files.calls.slice(beforeCancel)]).toEqual(["files-trash", true, []]);
    const empty = page.getByRole("button", { name: "Empty", exact: true });
    const emptyReview = page.getByRole("dialog", { name: "Empty Trash?", exact: true });
    await empty.click();
    await expect.element(emptyReview.getByRole("button", { name: "Empty", exact: true })).toBeEnabled();
    const initialEmptyOffer = suiteOffer();
    expect(initialEmptyOffer).toMatchObject({ layer: "files-trash-empty-review", controls: [{ role: "button", label: "Cancel", id: expect.any(String) as unknown }] });
    const previousEmptyCancel = initialEmptyOffer?.controls[0]?.id ?? "";
    await emptyReview.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(emptyReview).not.toBeInTheDocument();
    await empty.click();
    await expect.element(emptyReview).toBeVisible();
    expect(suiteBridge()?.perform(previousEmptyCancel)).toBe("refused");
    await actThin("Cancel");
    await expect.element(emptyReview).not.toBeInTheDocument();

    await discardedRow.click();
    await trashDetails.getByRole("button", { name: "Delete now", exact: true }).click();
    const deleteReview = page.getByRole("dialog", { name: "Delete permanently?", exact: true });
    await expect.element(deleteReview.getByRole("button", { name: "Delete", exact: true })).toBeEnabled();
    const deleteOffer = suiteOffer();
    expect(deleteOffer).toMatchObject({ layer: "files-trash-delete-review", controls: [{ role: "button", label: "Cancel", id: expect.any(String) as unknown }] });
    expect(JSON.stringify(deleteOffer)).not.toMatch(/Discarded budget|Documents|1 item|"label":"Delete"/u);
    await actThin("Cancel");
    await expect.element(deleteReview).not.toBeInTheDocument();
    expect([discardedRow.element() === keptRow, library.files.calls.slice(beforeCancel), library.files.trash]).toEqual([true, [], discarded]);

    await empty.click();
    await expect.element(emptyReview).toBeVisible();
    const beforeChange = suiteOffer()?.controls[0]?.id ?? "";
    expect(beforeChange).not.toBe("");
    library.files.trash.push({ ...discarded[0], id: "98", was: { ...discarded[0].was, path: "Documents/A new item.txt" } });
    const trashRuntime = files.runtime(filesApp.alpha);
    const refreshTrash = () => trashRuntime.runPromise(Effect.flatMap(TrashMachine, (machine) => machine.send({ type: "refresh" }, From.owner)));
    await refreshTrash();
    await until(filesApp.alpha, trashRuntime, TrashMachine, (state) => state.listing.status === "Loaded"
      && state.erasing.showing && state.erasing.shown !== state.erasing.revision);
    await expect.element(emptyReview.getByText("Trash changed", { exact: true })).toBeVisible();
    await expect.element(emptyReview.getByRole("button", { name: "Empty", exact: true })).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(beforeChange)).toBe("refused");
    expect(suiteOffer()).toBeUndefined();
    await expect.element(emptyReview).toBeVisible();
    await emptyReview.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(emptyReview).not.toBeInTheDocument();
    library.files.trash.pop();
    await refreshTrash();
    await expect.element(page.getByRole("button", { name: "A new item.txt", exact: true })).not.toBeInTheDocument();
    await actThin("Files");
    await expect.element(sections.getByRole("button", { name: "All files", exact: true })).toBeVisible();
    expect(library.files.trash).toEqual(discarded);
    expect(library.files.calls.slice(trashCalls).filter((call) => /restore|erase/u.test(call))).toEqual([]);
    for (const name of ["All files", "Downloads", "Images", "Videos", "Audio", "Documents"]) {
      await expect.element(sections.getByRole("button", { name, exact: true })).toBeEnabled();
      expect(suiteOffer()?.controls.find(({ label }) => label === name)).toMatchObject({ role: "button", id: expect.any(String) as unknown });
    }
    const failFilesRead = async (method: "storageList" | "storageState", alert: ReturnType<typeof page.getByText>, begin: () => void | Promise<void>) => {
      const failing = Promise.withResolvers<void>();
      const ready = library.files.gate;
      const calls = library.files.calls.length;
      library.files.gate = failing.promise;
      try {
        await begin();
        await expect.element(alert).not.toBeInTheDocument();
        await expect.poll(() => library.files.calls.slice(calls)).toEqual([method]);
        failing.resolve();
        await expect.element(alert).toBeVisible();
      } finally {
        failing.resolve();
        library.files.gate = ready;
      }
    };
    await pressBeforeRead("All files");
    const downloadFolder = browseRows.getByRole("button", { name: "Download", exact: true });
    const ownerBack = page.getByRole("button", { name: "Back", exact: true });
    await expect.element(downloadFolder).toBeVisible();
    await ownerSortFolderRows("Name A–Z");
    const rootRows = () => Array.from(browseRows.element().children, (row) => row.querySelector("button")?.getAttribute("aria-label"));
    await expect.poll(rootRows).toEqual(["Documents", "Download"]);
    const folderLabels = () => suiteOffer()?.controls.filter(({ label }) => label.startsWith("Open folder in position "));
    const positions = ["Open folder in position 1", "Open folder in position 2"];
    expect(folderLabels()?.map(({ label }) => label)).toEqual(positions);
    const staleSorted = folderLabels()?.[1]?.id ?? "";
    expect(staleSorted).not.toBe("");
    const folderReadCount = library.files.calls.length;
    await ownerSortFolderRows("Name Z–A");
    await expect.poll(rootRows).toEqual(["Download", "Documents"]);
    expect([suiteBridge()?.perform(staleSorted), library.files.calls.length]).toEqual(["refused", folderReadCount]);
    await ownerSortFolderRows("Name A–Z");
    await expect.poll(rootRows).toEqual(["Documents", "Download"]);
    const viewport = browseRows.element().closest<HTMLElement>("[data-screen-scrollport]");
    const clipped = folderLabels()?.[1]?.id ?? "";
    expect(clipped).not.toBe("");
    if (viewport === null) throw new Error("Files rows need their scrolling viewport");
    const { maxHeight, paddingBlock } = viewport.style;
    try {
      viewport.style.maxHeight = "1px";
      viewport.style.paddingBlock = "0px";
      expect(viewport.getBoundingClientRect().height).toBeLessThanOrEqual(1);
      expect([suiteBridge()?.perform(clipped), library.files.calls.length]).toEqual(["refused", folderReadCount]);
      expect(folderLabels() ?? []).toEqual([]);
    } finally {
      viewport.style.maxHeight = maxHeight;
      viewport.style.paddingBlock = paddingBlock;
    }
    expect(JSON.stringify(suiteOffer())).not.toMatch(/Documents|Download|Internal storage/u);
    await pressBeforeRead("Open folder in position 2");
    await expect.element(browseRows.getByRole("button", { name: unindexedName, exact: true })).toBeVisible();
    await ownerSortFolderRows("Newest first");
    const settledFolder = browseRows.element();
    const refreshItem = page.getByRole("menuitem", { name: "Refresh", exact: true });
    await actThin("Files options");
    await expect.element(refreshItem).toBeEnabled();
    const folderRefreshOffer = suiteOffer();
    expect(folderRefreshOffer?.controls.find(({ label }) => label === "Refresh")).toEqual({ role: "button", label: "Refresh", id: expect.any(String) as unknown });
    expect(JSON.stringify(folderRefreshOffer)).not.toMatch(/Unindexed download|Private download folder|lease\.pdf|Internal storage/u);
    const readsBeforeRefresh = library.files.calls.length;
    const closedRefresh = folderRefreshOffer?.controls.find(({ label }) => label === "Refresh")?.id ?? "";
    await userEvent.keyboard("{Escape}");
    await expect.element(refreshItem).not.toBeInTheDocument();
    await page.getByRole("button", { name: "Files options", exact: true }).click();
    await expect.element(refreshItem).toBeEnabled();
    expect([suiteBridge()?.perform(closedRefresh), library.files.calls.length]).toEqual(["refused", readsBeforeRefresh]);
    const refreshedFolder = await pressBeforeRead("Refresh");
    expect(suiteBridge()?.perform(refreshedFolder)).toBe("refused");
    await expect.element(browseRows.getByRole("button", { name: unindexedName, exact: true })).toBeVisible();
    expect([browseRows.element() === settledFolder, library.files.calls.slice(readsBeforeRefresh), paths()]).toEqual([true, ["storageList"], original]);
    const folderRefreshFrame = page.getByRole("region", { name: "Files", exact: true });
    const retainedFolderFrame = folderRefreshFrame.element();
    const currentFolderTitle = page.getByRole("heading", { name: "Download", exact: true });
    const failedFolderAt = library.files.refusing.length;
    library.files.refusing.push("storageList:Download:lost");
    await actThin("Files options");
    await refreshItem.click();
    const folderReadError = page.getByText("Couldn't load folder", { exact: true });
    await expect.element(folderReadError).toBeVisible();
    await expect.element(currentFolderTitle).toBeVisible();
    await page.getByRole("button", { name: "Files options", exact: true }).click();
    await expect.element(refreshItem).toBeEnabled();
    const failedFolderOffer = suiteOffer();
    expect(failedFolderOffer?.controls.find(({ label }) => label === "Refresh")).toEqual({ role: "button", label: "Refresh", id: expect.any(String) as unknown });
    expect(JSON.stringify(failedFolderOffer)).not.toMatch(/Unindexed download|Private download folder|Internal storage/u);
    await failFilesRead("storageList", folderReadError, () => refreshItem.click());
    await page.getByRole("button", { name: "Files options", exact: true }).click();
    await expect.element(refreshItem).toBeEnabled();
    expect(suiteBridge()?.perform(failedFolderOffer?.controls.find(({ label }) => label === "Refresh")?.id ?? "")).toBe("refused");
    const retryFolderHandle = suiteOffer()?.controls.find(({ label }) => label === "Refresh")?.id ?? "";
    await failFilesRead("storageList", folderReadError, () => {
      expect(suiteBridge()?.perform(retryFolderHandle)).toBe("pending");
      expect(suiteBridge()?.status(retryFolderHandle)).toBe("pending");
    });
    await expect.poll(() => suiteBridge()?.status(retryFolderHandle), { timeout: 5_500 }).toBe("uncertain");
    await expect.element(folderReadError).toBeVisible();
    await expect.element(page.getByText("Folder removed", { exact: true })).not.toBeInTheDocument();
    await expect.element(currentFolderTitle).toBeVisible();
    library.files.refusing.splice(failedFolderAt, 1);
    await actThin("Files options");
    await expect.element(refreshItem).toBeEnabled();
    const goodFolderRefresh = library.files.calls.length;
    await pressBeforeRead("Refresh");
    await expect.element(folderReadError).not.toBeInTheDocument();
    await expect.element(currentFolderTitle).toBeVisible();
    await expect.element(browseRows.getByRole("button", { name: unindexedName, exact: true })).toBeEnabled();
    expect([folderRefreshFrame.element() === retainedFolderFrame, library.files.calls.slice(goodFolderRefresh), paths(), library.files.trash])
      .toEqual([true, ["storageList"], original, discarded]);
    const selectDownload = browseRows.getByRole("checkbox", { name: `Select ${unindexedName}`, exact: true });
    const otherRow = browseRows.getByRole("button", { name: "lease.pdf", exact: true });
    const privateFolder = browseRows.getByRole("button", { name: folderName, exact: true });
    const selectionTitle = page.getByRole("heading", { name: "2 selected", exact: true });
    const listingBeforeSelection = browseRows.element();
    const rowsBeforeSelection = Array.from(listingBeforeSelection.children);
    const sameRows = () => browseRows.element() === listingBeforeSelection && listingBeforeSelection.children.length === rowsBeforeSelection.length
      && rowsBeforeSelection.every((row, index) => listingBeforeSelection.children[index] === row);
    const callsBeforeSelection = library.files.calls.length;
    await actThin("Files options");
    await expect.element(ownerSelect).toBeEnabled();
    const selectOffer = suiteOffer();
    expect(selectOffer?.controls.find(({ label }) => label === "Select")).toEqual({ role: "button", label: "Select", id: expect.any(String) as unknown });
    expect(JSON.stringify(selectOffer)).not.toMatch(/Unindexed download|Private download folder|Internal storage/u);
    await actThin("Select");
    await expect.element(emptySelectionTitle).toBeVisible();
    await expect.element(otherRow).toHaveAttribute("aria-pressed", "false");
    await expect.element(ownerSelectAll).toBeEnabled();
    const emptySelection = suiteOffer();
    expect(emptySelection?.controls.find(({ label }) => label === "Select all")).toEqual({ role: "button", label: "Select all", id: expect.any(String) as unknown });
    expect(emptySelection).toMatchObject({ layer: "files-selection-empty", controls: [
      { role: "button", label: "Cancel selection", id: expect.any(String) as unknown },
      { role: "button", label: "Select all", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(emptySelection)).not.toMatch(/Unindexed download|Private download folder|Internal storage/u);
    const staleEmptyCancel = emptySelection?.controls[0]?.id ?? "";
    await ownerCancel.click();
    await expect.element(emptySelectionTitle).not.toBeInTheDocument();
    await page.getByRole("button", { name: "Files options", exact: true }).click();
    await ownerSelect.click();
    await expect.element(emptySelectionTitle).toBeVisible();
    expect(suiteBridge()?.perform(staleEmptyCancel)).toBe("refused");
    await actThin("Cancel selection");
    await expect.element(emptySelectionTitle).not.toBeInTheDocument();
    await expect.element(otherRow).not.toHaveAttribute("aria-pressed");
    expect([sameRows(), library.files.calls.slice(callsBeforeSelection), paths(), library.files.trash]).toEqual([true, [], original, discarded]);
    const downloadRow = browseRows.getByRole("button", { name: unindexedName, exact: true });
    const singleSelectionTitle = page.getByRole("heading", { name: "1 selected", exact: true });
    const selectionBar = page.getByRole("toolbar", { name: "Selection actions", exact: true });
    const ownerDetails = page.getByRole("button", { name: "Details", exact: true });
    const selectOne = async () => {
      selectDownload.element().focus();
      await userEvent.keyboard(" ");
      await expect.element(singleSelectionTitle).toBeVisible();
    };
    const selectedFileOffer = () => {
      const offer = suiteOffer();
      expect(offer).toMatchObject({ view: "files", layer: "files-selection-single", controls: [
        { role: "button", label: "Cancel selection", id: expect.any(String) as unknown },
        { role: "button", label: "Details", id: expect.any(String) as unknown },
        { role: "button", label: "Select all", id: expect.any(String) as unknown },
        { role: "button", label: "Rename", id: expect.any(String) as unknown },
      ] });
      return offer;
    };
    await selectOne();
    for (const label of ["Rename", "Copy", "Move"]) {
      await expect.element(selectionBar.getByRole("button", { name: label, exact: true })).toBeEnabled();
    }
    await expect.element(ownerDetails).toBeEnabled();
    expect(JSON.stringify(selectedFileOffer())).not.toMatch(/Unindexed download|Private download folder|Copy|Move/u);
    const detailsDialog = page.getByRole("dialog", { name: unindexedName, exact: true });
    const ownerCloseDetails = detailsDialog.getByRole("button", { name: "Close", exact: true });
    await actThin("Details");
    await expect.element(detailsDialog.getByText("Location", { exact: true })).toBeVisible();
    const markedDetailsOffer = suiteOffer();
    expect(markedDetailsOffer).toMatchObject({ view: "files", layer: "files-selection-details", controls: [
      { role: "button", label: "Close details", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(markedDetailsOffer)).not.toMatch(/Unindexed download|Private download folder|Internal storage|Location|Modified|Size|Download\//u);
    await ownerCloseDetails.click();
    await expect.element(detailsDialog).not.toBeInTheDocument();
    await ownerDetails.click();
    await expect.element(ownerCloseDetails).toBeVisible();
    expect(suiteBridge()?.perform(markedDetailsOffer?.controls[0]?.id ?? "")).toBe("refused");
    await actThin("Close details");
    await expect.element(detailsDialog).not.toBeInTheDocument();
    await expect.element(downloadRow).toHaveAttribute("aria-pressed", "true");
    expect([sameRows(), library.files.calls.slice(callsBeforeSelection), paths()]).toEqual([true, [], original]);
    await actThin("Rename");
    await checkDraft("Rename", "files-rename", "Rename", "unsubmitted-name.txt");
    await expect.element(downloadRow).toHaveAttribute("aria-pressed", "true");
    const oneSelection = selectedFileOffer();
    await ownerCancel.click();
    await selectOne();
    expect(suiteBridge()?.perform(oneSelection?.controls[0]?.id ?? "")).toBe("refused");
    const previousSingle = selectedFileOffer()?.controls[0]?.id ?? "";
    await otherRow.click();
    await downloadRow.click();
    await expect.element(singleSelectionTitle).toBeVisible();
    expect(suiteBridge()?.perform(previousSingle)).toBe("refused");
    await expect.element(otherRow).toHaveAttribute("aria-pressed", "true");
    await actThin("Cancel selection");
    await expect.element(otherRow).not.toHaveAttribute("aria-pressed");
    expect([sameRows(), library.files.calls.slice(callsBeforeSelection), paths()]).toEqual([true, [], original]);
    const selectTwo = async () => {
      await selectOne();
      await otherRow.click();
      await expect.element(selectionTitle).toBeVisible();
      await expect.element(ownerCancel).toBeEnabled();
    };
    await selectTwo();
    const selectedOffer = suiteOffer();
    expect(selectedOffer).toMatchObject({ view: "files", layer: "files-selection", controls: [
      { role: "button", label: "Cancel selection", id: expect.any(String) as unknown },
      { role: "button", label: "Select all", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(selectedOffer)).not.toMatch(/lease\.pdf|Unindexed download|Private download folder|Share|Delete|Copy/u);
    const staleSelection = selectedOffer?.controls[0]?.id ?? "";
    await otherRow.click();
    await privateFolder.click();
    await expect.element(selectionTitle).toBeVisible();
    expect(suiteBridge()?.perform(staleSelection)).toBe("refused");
    await expect.element(privateFolder).toHaveAttribute("aria-pressed", "true");
    const reviewedSelection = suiteOffer()?.controls[0]?.id ?? "";
    expect(reviewedSelection).not.toBe("");
    await selectionBar.getByRole("button", { name: "Delete", exact: true }).click();
    const deletion = page.getByRole("dialog", { name: "Move 2 items to the Trash?", exact: true });
    await expect.element(deletion).toBeVisible();
    expect(suiteBridge()?.perform(reviewedSelection)).toBe("refused");
    expect(suiteOffer()?.layer).not.toBe("files-selection");
    await deletion.getByRole("button", { name: "Cancel", exact: true }).click();
    await ownerCancel.click();
    await selectTwo();
    const retiredSelection = suiteOffer()?.controls[0]?.id ?? "";
    expect(retiredSelection).not.toBe("");
    await ownerCancel.click();
    await selectTwo();
    expect(suiteBridge()?.perform(retiredSelection)).toBe("refused");
    await actThin("Cancel selection");
    await expect.element(page.getByRole("heading", { name: "Download", exact: true })).toBeVisible();
    await expect.element(selectionBar).not.toBeInTheDocument();
    expect(sameRows()).toBe(true);
    expect([listingBeforeSelection.querySelectorAll("button[aria-pressed]").length, library.files.calls.slice(callsBeforeSelection), paths()]).toEqual([0, [], original]);
    await selectTwo();
    const copyDialog = page.getByRole("dialog", { name: "Copy to", exact: true });
    const chooseDestination = copyDialog.getByRole("button", { name: `Open ${folderName}`, exact: true });
    const closeCopy = copyDialog.getByRole("button", { name: "Cancel", exact: true });
    const openCopy = async () => {
      await selectionBar.getByRole("button", { name: "Copy", exact: true }).click();
      await expect.element(chooseDestination).toBeVisible();
      await expect.element(copyDialog.getByRole("button", { name: "Copy here", exact: true })).toBeVisible();
      await expect.element(closeCopy).toBeEnabled();
    };
    const destinationCancelHandle = () => suiteOffer()?.controls.find(({ label }) => label === "Cancel")?.id;
    const destinationPath = copyDialog.getByRole("navigation", { name: "Destination path", exact: true });
    const destinationFolder = () => destinationPath.element().querySelector('[aria-current="location"]')?.textContent?.split(" › ").at(-1);
    await openCopy();
    const keptPicker = copyDialog.element();
    const beforeFolderDraft = library.files.calls.length;
    await copyDialog.getByRole("button", { name: "New folder", exact: true }).click();
    const nestedFolder = page.getByRole("dialog", { name: "New folder", exact: true });
    const nestedField = nestedFolder.getByRole("textbox", { name: "Name", exact: true });
    await expect.element(nestedField).toBeVisible();
    const folderOffer = suiteOffer();
    expect(folderOffer).toMatchObject({ view: "files", layer: "files-destination-folder-draft", controls: [
      { role: "field", label: "Name", id: expect.any(String) as unknown }, { role: "button", label: "Cancel", id: expect.any(String) as unknown },
    ] });
    const retainedName = folderOffer?.controls[0]?.id ?? "";
    await nestedFolder.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(nestedFolder).not.toBeInTheDocument();
    await copyDialog.getByRole("button", { name: "New folder", exact: true }).click();
    expect(suiteBridge()?.perform(retainedName, "Stale folder")).toBe("refused");
    await actThin("Name", "Unsubmitted folder");
    await expect.element(nestedField).toHaveValue("Unsubmitted folder");
    expect(JSON.stringify(suiteOffer())).not.toMatch(/Unsubmitted folder|Create|Private download folder/u);
    await actThin("Cancel");
    await expect.element(nestedFolder).not.toBeInTheDocument();
    await expect.element(copyDialog).toBeVisible();
    expect([copyDialog.element() === keptPicker, library.files.calls.slice(beforeFolderDraft), paths()]).toEqual([true, [], original]);
    const copyOffer = suiteOffer();
    expect(copyOffer).toMatchObject({ view: "files", layer: "files-copy-to", controls: [
      { role: "button", label: "Parent folder", id: expect.any(String) as unknown },
      { role: "button", label: "Cancel", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(copyOffer)).not.toMatch(/Private download folder|Unindexed download|lease\.pdf|Copy here|Open /u);
    const oldDestination = copyOffer?.controls.find(({ label }) => label === "Cancel")?.id ?? "";
    await chooseDestination.click();
    await expect.poll(destinationFolder).toBe(folderName);
    expect(suiteBridge()?.perform(oldDestination)).toBe("refused");
    await expect.poll(destinationCancelHandle).toBeDefined();
    const parentButton = copyDialog.getByRole("button", { name: "Parent folder", exact: true }).element();
    const parentId = suiteOffer()?.controls.find(({ label }) => label === "Parent folder")?.id ?? "";
    const earlierCalls = library.files.calls.length;
    const parentRead = Promise.withResolvers<void>();
    library.files.gate = parentRead.promise;
    try {
      expect(suiteBridge()?.perform(parentId)).toBe("pending");
      await expect.element(copyDialog.getByRole("status", { name: "Reading the folder", exact: true })).toBeVisible();
      expect(suiteBridge()?.status(parentId)).toBe("pending");
      expect(parentButton.getAttribute("data-alpha-suite-control")).toBeNull();
    } finally {
      parentRead.resolve();
      library.files.gate = Promise.resolve();
    }
    await expect.poll(() => suiteBridge()?.status(parentId)).toBe("applied");
    await expect.element(chooseDestination).toBeVisible();
    expect([copyDialog.element() === keptPicker, destinationFolder(), library.files.calls.slice(earlierCalls), paths()])
      .toEqual([true, "Download", ["storageList"], original]);
    expect(suiteBridge()?.perform(parentId)).toBe("refused");
    const previousPick = destinationCancelHandle() ?? "";
    await closeCopy.click();
    await otherRow.click();
    await expect.element(singleSelectionTitle).toBeVisible();
    await openCopy();
    expect(suiteBridge()?.perform(previousPick)).toBe("refused");
    const expectSingleSelectionKept = async (dialog: ReturnType<typeof page.getByRole>, beforeCalls: number) => {
      await expect.element(dialog).not.toBeInTheDocument();
      await expect.element(singleSelectionTitle).toBeVisible();
      selectedFileOffer();
      await expect.element(downloadRow).toHaveAttribute("aria-pressed", "true");
      await expect.element(otherRow).toHaveAttribute("aria-pressed", "false");
      expect([sameRows(), library.files.calls.slice(beforeCalls), paths()]).toEqual([true, [], original]);
    };
    const beforeSingleCancel = library.files.calls.length;
    await actThin("Cancel");
    await expectSingleSelectionKept(copyDialog, beforeSingleCancel);
    await otherRow.click();
    await expect.element(selectionTitle).toBeVisible();
    await openCopy();
    await chooseDestination.click();
    await expect.poll(destinationFolder).toBe(folderName);
    await expect.poll(destinationCancelHandle).toBeDefined();
    const beforeCancelCopy = library.files.calls.length;
    await actThin("Cancel");
    await expect.element(copyDialog).not.toBeInTheDocument();
    await expect.element(selectionTitle).toBeVisible();
    await expect.element(otherRow).toHaveAttribute("aria-pressed", "true");
    await expect.element(browseRows.getByRole("button", { name: unindexedName, exact: true })).toHaveAttribute("aria-pressed", "true");
    expect([sameRows(), library.files.calls.slice(beforeCancelCopy), paths()]).toEqual([true, [], original]);
    const moveDialog = page.getByRole("dialog", { name: "Move to", exact: true });
    const chooseMoveFolder = moveDialog.getByRole("button", { name: `Open ${folderName}`, exact: true });
    const closeMove = moveDialog.getByRole("button", { name: "Cancel", exact: true });
    const openMove = async () => {
      await selectionBar.getByRole("button", { name: "Move", exact: true }).click();
      await expect.element(chooseMoveFolder).toBeVisible();
      await expect.element(moveDialog.getByRole("button", { name: "Move here", exact: true })).toBeVisible();
      await expect.element(closeMove).toBeEnabled();
    };
    await openMove();
    const moveOffer = suiteOffer();
    expect(moveOffer).toMatchObject({ view: "files", layer: "files-move-to", controls: [
      { role: "button", label: "Parent folder", id: expect.any(String) as unknown },
      { role: "button", label: "Cancel", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(moveOffer)).not.toMatch(/Private download folder|Unindexed download|lease\.pdf|Move here|Open /u);
    const previousMove = moveOffer?.controls.find(({ label }) => label === "Cancel")?.id ?? "";
    await closeMove.click();
    await openCopy();
    expect(suiteBridge()?.perform(previousMove)).toBe("refused");
    await closeCopy.click();
    await openMove();
    const originalMoveFolder = destinationCancelHandle() ?? "";
    expect(originalMoveFolder).not.toBe("");
    await chooseMoveFolder.click();
    const movePath = moveDialog.getByRole("navigation", { name: "Destination path", exact: true });
    await expect.poll(() => movePath.element().querySelector('[aria-current="location"]')?.textContent?.split(" › ").at(-1)).toBe(folderName);
    expect(suiteBridge()?.perform(originalMoveFolder)).toBe("refused");
    await expect.poll(destinationCancelHandle).toBeDefined();
    const keptMovePicker = moveDialog.element();
    await actThin("Parent folder");
    await expect.element(chooseMoveFolder).toBeVisible();
    await actThin("Parent folder");
    const beforeVolumes = library.files.calls.length;
    await actThin("Parent folder");
    await expect.element(movePath.getByText("Storage", { exact: true })).toBeVisible();
    expect([moveDialog.element() === keptMovePicker, suiteOffer()?.controls.map(({ label }) => label), library.files.calls.slice(beforeVolumes)])
      .toEqual([true, ["Cancel"], []]);
    const beforeCancelMove = library.files.calls.length;
    await actThin("Cancel");
    await expect.element(moveDialog).not.toBeInTheDocument();
    await expect.element(selectionTitle).toBeVisible();
    await expect.element(otherRow).toHaveAttribute("aria-pressed", "true");
    await expect.element(browseRows.getByRole("button", { name: unindexedName, exact: true })).toHaveAttribute("aria-pressed", "true");
    expect([sameRows(), library.files.calls.slice(beforeCancelMove), paths()]).toEqual([true, [], original]);
    await otherRow.click();
    await expect.element(singleSelectionTitle).toBeVisible();
    await openMove();
    const beforeSingleMove = library.files.calls.length;
    await actThin("Cancel");
    await expectSingleSelectionKept(moveDialog, beforeSingleMove);
    await actThin("Cancel selection");

    await actThin("Files options");
    await actThin("Select");
    const watchedSelectAll = suiteOffer()?.controls.find(({ label }) => label === "Select all")?.id;
    expect(watchedSelectAll).toBeDefined();
    await expect.poll(() => library.files.watching).toBe("primary:Download");
    const changedRow = library.files.stored.find(({ path }) => path === `Download/${unindexedName}`);
    if (!changedRow) throw new Error("The watched folder is missing its seeded file");
    const updatedPath = "Refreshed private row.txt";
    changedRow.path = `Download/${updatedPath}`;
    library.files.changed();
    const updatedRow = browseRows.getByRole("button", { name: updatedPath, exact: true });
    await expect.element(updatedRow).toBeEnabled();
    await expect.element(downloadRow).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(watchedSelectAll ?? "")).toBe("refused");
    const watchedList = browseRows.element();
    const watchedRows = Array.from(watchedList.children);
    const pathsAfterWatch = paths();
    const callsBeforeSelectAll = library.files.calls.length;
    const allSelected = page.getByRole("heading", { name: `${watchedRows.length} selected`, exact: true });
    const drawsAllMarks = () => browseRows.element() === watchedList && watchedList.children.length === watchedRows.length
      && watchedRows.every((row, index) => watchedList.children[index] === row && row.querySelector('button[aria-pressed="true"]') !== null);
    await actThin("Select all");
    await expect.element(allSelected).toBeVisible();
    await expect.element(ownerSelectAll).toBeEnabled();
    expect(suiteOffer()?.controls.find(({ label }) => label === "Select all")).toBeUndefined();
    expect(drawsAllMarks()).toBe(true);
    await updatedRow.click();
    await expect.element(updatedRow).toHaveAttribute("aria-pressed", "false");
    await actThin("Select all");
    await expect.element(allSelected).toBeVisible();
    expect([drawsAllMarks(), library.files.calls.slice(callsBeforeSelectAll), paths(), library.files.trash]).toEqual([true, [], pathsAfterWatch, discarded]);
    await actThin("Cancel selection");
    changedRow.path = `Download/${unindexedName}`;
    const listingLimit = library.files.listMost;
    library.files.listMost = 1;
    library.files.changed();
    const partialListing = page.getByText("Partial listing", { exact: true });
    await expect.element(partialListing).toBeVisible();
    await actThin("Files options");
    await actThin("Select");
    await expect.element(ownerSelectAll).toBeEnabled();
    expect(suiteOffer()?.controls.find(({ label }) => label === "Select all")).toBeUndefined();
    await actThin("Cancel selection");
    library.files.listMost = listingLimit;
    library.files.changed();
    await expect.element(partialListing).not.toBeInTheDocument();
    await expect.element(downloadRow).toBeEnabled();

    const nested = suiteOffer();
    const staleBack = nested?.controls.find(({ label }) => label === "Back")?.id;
    expect(staleBack).toBeDefined();
    expect(JSON.stringify(nested)).not.toMatch(/Unindexed download|Private download folder|Internal storage/u);
    await ownerBack.click();
    await expect.element(downloadFolder).toBeVisible();
    expect(suiteBridge()?.perform(staleBack ?? "")).toBe("refused");
    await downloadFolder.click();
    await expect.element(browseRows.getByRole("button", { name: unindexedName, exact: true })).toBeVisible();
    await pressBeforeRead("Back");
    await expect.element(downloadFolder).toBeVisible();
    await actThin("Back");
    await expect.element(sections.getByRole("button", { name: "Downloads", exact: true })).toBeVisible();
    const settledHome = sections.element();
    await actThin("Files tools");
    await expect.element(refreshItem).toBeEnabled();
    const homeReadsBeforeRefresh = library.files.calls.length;
    const refreshedHome = await pressBeforeRead("Refresh", "storageState");
    expect(suiteBridge()?.perform(refreshedHome)).toBe("refused");
    await expect.element(sections.getByRole("button", { name: "All files", exact: true })).toBeEnabled();
    expect(sections.element()).toBe(settledHome);
    expect(new Set(library.files.calls.slice(homeReadsBeforeRefresh))).toEqual(new Set(["storageState", "storageCategory", "trashList"]));
    expect([paths(), library.files.trash]).toEqual([original, discarded]);
    const retryHomeFrame = page.getByRole("region", { name: "Files", exact: true });
    const retainedRetryHome = retryHomeFrame.element();
    await actThin("Files tools");
    const lostStorage = "storageState:lost";
    const lostStorageAt = library.files.refusing.length;
    library.files.refusing.push(lostStorage);
    await refreshItem.click();
    const unreadableStorage = page.getByText("Storage unreadable", { exact: true });
    const retryStorage = page.getByRole("button", { name: "Retry", exact: true });
    await expect.element(unreadableStorage).toBeVisible();
    await expect.element(retryStorage).toBeEnabled();
    const retryOffer = suiteOffer();
    expect(retryOffer?.controls.find(({ label }) => label === "Retry")).toEqual({ role: "button", label: "Retry", id: expect.any(String) as unknown });
    expect(volumeRows()).toEqual([]);
    expect(JSON.stringify(retryOffer)).not.toMatch(/Internal storage|Private download folder|Unindexed download/u);
    await failFilesRead("storageState", unreadableStorage, () => retryStorage.click());
    await expect.element(retryStorage).toBeEnabled();
    expect(suiteBridge()?.perform(retryOffer?.controls.find(({ label }) => label === "Retry")?.id ?? "")).toBe("refused");
    const failingRetry = suiteOffer()?.controls.find(({ label }) => label === "Retry")?.id ?? "";
    await failFilesRead("storageState", unreadableStorage, () => {
      expect(suiteBridge()?.perform(failingRetry)).toBe("pending");
      expect(suiteBridge()?.status(failingRetry)).toBe("pending");
    });
    await expect.element(retryStorage).toBeEnabled();
    await expect.poll(() => suiteBridge()?.status(failingRetry), { timeout: 5_500 }).toBe("uncertain");
    await expect.element(unreadableStorage).toBeVisible();
    library.files.refusing.splice(lostStorageAt, 1);
    const goodHomeRetry = library.files.calls.length;
    await pressBeforeRead("Retry", "storageState");
    await expect.element(retryStorage).not.toBeInTheDocument();
    await expect.element(sections.getByRole("button", { name: "All files", exact: true })).toBeEnabled();
    expect(retryHomeFrame.element()).toBe(retainedRetryHome);
    expect(new Set(library.files.calls.slice(goodHomeRetry))).toEqual(new Set(["storageState", "storageCategory", "trashList"]));
    expect([paths(), library.files.trash]).toEqual([original, discarded]);
    await pressBeforeRead("All files");
    await expect.element(downloadFolder).toBeEnabled();
    await downloadFolder.click();
    await expect.element(privateFolder).toBeEnabled();
    await actThin("Files options");
    const ownerBrowse = page.getByRole("menuitem", { name: "Browse storage", exact: true });
    await expect.element(ownerBrowse).toBeEnabled();
    const browseOffer = suiteOffer();
    const offeredBrowse = browseOffer?.controls.find(({ label }) => label === "Browse storage");
    expect(offeredBrowse).toEqual({ role: "button", label: "Browse storage", id: expect.any(String) as unknown });
    expect(JSON.stringify(browseOffer)).not.toMatch(/Unindexed download|Private download folder|Internal storage/u);
    await userEvent.keyboard("{Escape}");
    await expect.element(ownerBrowse).not.toBeInTheDocument();
    const childOffer = folderLabels();
    expect(childOffer).toEqual([{ role: "button", label: "Open folder in position 1", id: expect.any(String) as unknown }]);
    await pressBeforeRead("Open folder in position 1");
    await expect.element(page.getByText("Empty folder", { exact: true })).toBeVisible();
    await expect.poll(() => library.files.watching).toBe(`primary:Download/${folderName}`);
    const filesFrame = page.getByRole("region", { name: "Files", exact: true });
    const heldFilesFrame = filesFrame.element();
    await page.getByRole("button", { name: "Files options", exact: true }).click();
    await expect.element(ownerBrowse).toBeEnabled();
    const callsBeforeBrowse = library.files.calls.length;
    expect([suiteBridge()?.perform(offeredBrowse?.id ?? ""), library.files.calls.length]).toEqual(["refused", callsBeforeBrowse]);
    await actThin("Browse storage");
    await expect.element(ownerBrowse).not.toBeInTheDocument();
    await expect.element(sections.getByRole("button", { name: "All files", exact: true })).toBeEnabled();
    await expect.poll(() => library.files.watching).toBeUndefined();
    expect([filesFrame.element() === heldFilesFrame, library.files.calls.slice(callsBeforeBrowse), paths(), library.files.trash]).toEqual([true, ["storageUnwatch"], original, discarded]);
    await filesApp.close();
  }, 60_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/files/index.md, "Story: Browse my storage"; spec/app/files/index.md, "Story: Change my files"; spec/app/files/preview.md, "Story: Look at a file"; spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists"
  it('Works suite Files controls for categories, filters and previews (spec/app/files/index.md, "Story: Arrange and filter what I see")', async () => {
    const {
      library, paths, original, filesApp, unindexedName, folderName, sections, browseRows, pressBeforeRead, ownerSortFolderRows,
      ownerCancel, ownerSelect, ownerSelectAll, checkDraft,
    } = await openSuiteFiles();
    for (const category of ["Downloads", "Images", "Videos", "Audio", "Documents"]) {
      if (category === "Videos") library.files.stored.push({ volume: "primary", path: "Documents/Old/Private clip.mp4", directory: false, mimeType: "video/mp4", size: 6, modified: 9 });
      await actThin(category);
      await expect.element(page.getByRole("heading", { name: category, exact: true })).toBeVisible();
      if (category === "Downloads") await expect.element(browseRows.getByRole("button", { name: unindexedName, exact: true })).toBeVisible();
      if (category === "Downloads" || category === "Images") {
        const listed = category === "Downloads" ? browseRows : page.getByRole("group", { name: "Folders", exact: true });
        await expect.element(listed).toBeVisible();
        const originalListing = listed.element();
        const rows = Array.from(originalListing.children);
        const callsBeforeLayout = library.files.calls.length;
        const sameRows = () => {
          const current = listed.element();
          return current === originalListing && current.children.length === rows.length && rows.every((row, index) => current.children[index] === row);
        };
        await actThin("Files options");
        await expect.element(page.getByRole("menuitem", { name: "Grid view", exact: true })).toBeEnabled();
        const gridOffer = suiteOffer();
        expect(gridOffer?.controls.find(({ label }) => label === "Grid view")).toMatchObject({ role: "button", id: expect.any(String) as unknown });
        expect(JSON.stringify(gridOffer)).not.toMatch(/lease\.pdf|beach\.jpg|Unindexed download|Open Download/u);
        expect(gridOffer?.controls.some(({ label }) => label === "Largest first")).toBe(false);
        await actThin("Grid view");
        expect([sameRows(), getComputedStyle(originalListing).display]).toEqual([true, "grid"]);
        await actThin("Files options");
        const listHandle = () => suiteOffer()?.controls.find(({ label }) => label === "List view")?.id;
        await expect.poll(listHandle, { timeout: 4_000 }).toBeDefined();
        const oldList = listHandle();
        await userEvent.keyboard("{Escape}");
        expect(suiteBridge()?.perform(oldList ?? "")).toBe("refused");
        await actThin("Files options");
        await actThin("List view");
        expect([sameRows(), getComputedStyle(originalListing).display, library.files.calls.slice(callsBeforeLayout)]).toEqual([true, "block", []]);
      }
      if (category === "Images" || category === "Videos") {
        const images = category === "Images";
        const groups = page.getByRole("group", { name: "Folders", exact: true });
        const row = groups.getByRole("button", { name: images ? "Open Download" : "Open Old", exact: true });
        await expect.element(row).toBeEnabled();
        const label = "Open folder in position 1";
        const held = () => suiteOffer()?.controls.find((control) => control.label === label);
        await expect.poll(held).toEqual({ role: "button", label, id: expect.any(String) as unknown });
        expect(JSON.stringify(suiteOffer())).not.toMatch(/Download|Documents|Old|Private clip|beach\.jpg|Internal storage/u);
        const old = held()?.id ?? "";
        expect(old).not.toBe("");
        const reads = library.files.calls.filter((call) => call === "storageList").length;
        if (images) {
          const viewport = row.element().closest<HTMLElement>("[data-screen-scrollport]");
          if (!viewport) throw new Error("Missing folder group scrollport");
          const { maxHeight, paddingBlock } = viewport.style;
          try {
            viewport.style.paddingBlock = "0px";
            viewport.style.maxHeight = `${row.element().getBoundingClientRect().bottom - viewport.getBoundingClientRect().top - 2}px`;
            expect(row.element().getBoundingClientRect().bottom).toBeGreaterThan(viewport.getBoundingClientRect().bottom);
            expect(suiteBridge()?.perform(old)).toBe("refused");
            expect(held()).toBeUndefined();
          } finally {
            viewport.style.maxHeight = maxHeight;
            viewport.style.paddingBlock = paddingBlock;
          }
          const replaced = held()?.id ?? "";
          expect(replaced).not.toBe("");
          const before = library.files.calls.length;
          library.files.changed();
          await expect.poll(() => library.files.calls.slice(before)).toContain("storageCategory");
          await expect.element(row).toBeEnabled();
          expect(suiteBridge()?.perform(replaced)).toBe("refused");
        } else {
          await ownerSortFolderRows("Grid view");
          await expect.element(row).toBeEnabled();
          expect(suiteBridge()?.perform(old)).toBe("refused");
          library.files.stored.pop();
        }
        expect(library.files.calls.filter((call) => call === "storageList")).toHaveLength(reads);
        await expect.poll(held).toBeDefined();
        await pressBeforeRead(label);
        await expect.poll(() => library.files.watching).toBe(images ? "primary:Download" : "primary:Documents/Old");
        if (images) {
          await expect.element(browseRows.getByRole("button", { name: "lease.pdf", exact: true })).toBeVisible();
        } else {
          await expect.element(page.getByText("Empty folder", { exact: true })).toBeVisible();
          await actThin("Back");
          await ownerSortFolderRows("List view");
        }
        await actThin("Back");
      }
      await actThin("Back");
      await expect.element(sections.getByRole("button", { name: "All files", exact: true })).toBeVisible();
    }
    const initialCalls = library.files.calls.length;
    const filter = page.getByRole("searchbox", { name: "Filter", exact: true });
    const closeFilter = page.getByRole("button", { name: "Close filter controls", exact: true });
    const openFilter = async (tools = "Files tools") => {
      await actThin(tools);
      await expect.element(page.getByRole("menuitem", { name: "Filter files", exact: true })).toBeVisible();
      await actThin("Filter files");
      await expect.element(filter).toBeVisible();
    };
    await openFilter();
    const fill = await actThin("Filter", "Alpha private filter draft");
    expect.soft(suiteBridge()?.status(fill)).toBe("applied");
    expect(suiteBridge()?.perform(fill, "Replay")).toBe("refused");
    await expect.element(filter).toHaveValue("Alpha private filter draft");
    await expect.element(page.getByRole("button", { name: "Apply filter", exact: true })).toBeEnabled();
    const filterOffer = suiteOffer();
    expect(filterOffer).toMatchObject({ view: "files", layer: "files-filter", controls: [
      { label: "Filter", role: "field", id: expect.any(String) as unknown },
      { label: "Apply filter", role: "button", id: expect.any(String) as unknown },
      { label: "Close filter controls", role: "button", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(filterOffer)).not.toMatch(/Alpha private filter draft|notes\.txt|Documents|Internal storage/u);
    await actThin("Close filter controls");
    await expect.element(filter).not.toBeInTheDocument();
    await openFilter();
    await expect.element(filter).toHaveValue("");
    const stale = suiteOffer()?.controls.find(({ label }) => label === "Filter")?.id;
    expect(stale).toBeDefined();
    await filter.fill("Current owner draft");
    expect(suiteBridge()?.perform(stale ?? "", "Stale private filter draft")).toBe("refused");
    await expect.element(filter).toHaveValue("Current owner draft");
    const closed = suiteOffer()?.controls.find(({ label }) => label === "Filter")?.id;
    expect(closed).toBeDefined();
    await closeFilter.click();
    expect(suiteBridge()?.perform(closed ?? "", "Stale private filter draft")).toBe("refused");
    expect(library.files.calls.slice(initialCalls)).toEqual([]);
    await openFilter();
    await actThin("Filter", "notes");
    const search = Promise.withResolvers<void>();
    library.files.hold = search.promise;
    try {
      const apply = suiteOffer()?.controls.find(({ label }) => label === "Apply filter")?.id;
      expect(apply).toBeDefined();
      expect(suiteBridge()?.perform(apply ?? "")).toBe("pending");
      await expect.poll(() => library.files.calls.slice(initialCalls)).toEqual(["storageQuery"]);
      expect(suiteBridge()?.status(apply ?? "")).toBe("pending");
      search.resolve();
      await expect.poll(() => suiteBridge()?.status(apply ?? "")).toBe("applied");
      expect.soft(suiteBridge()?.status(apply ?? "")).toBe("applied");
      expect(suiteBridge()?.perform(apply ?? "")).toBe("refused");
      expect(suiteBridge()?.status(fill)).toBe("uncertain");
      await expect.element(page.getByRole("group", { name: "Found", exact: true }).getByRole("button", { name: "notes.txt", exact: true })).toBeVisible();
      expect(JSON.stringify(suiteOffer())).not.toMatch(/notes\.txt|Documents/u);
      expect(suiteBridge()?.status(apply ?? "")).toBe("uncertain");
      expect(library.files.calls.slice(initialCalls)).toEqual(["storageQuery"]);
    } finally {
      search.resolve();
      delete library.files.hold;
    }
    await actThin("Close filter controls");
    await page.getByRole("button", { name: "Clear the filter", exact: true }).click();

    await page.getByRole("button", { name: "Internal storage", exact: true }).click();
    const currentList = page.getByRole("group", { name: "Listed", exact: true });
    await currentList.getByRole("button", { name: "Download", exact: true }).click();
    await expect.element(currentList.getByRole("button", { name: unindexedName, exact: true })).toBeVisible();
    await actThin("Files options");
    const gridView = page.getByRole("menuitem", { name: "Grid view", exact: true });
    await expect.element(gridView).toBeEnabled();
    const oldest = page.getByRole("menuitem", { name: "Oldest first", exact: true });
    await expect.element(oldest).toBeEnabled();
    const gridOffer = suiteOffer();
    const staleGrid = gridOffer?.controls.find(({ label }) => label === "Grid view");
    const staleSort = gridOffer?.controls.find(({ label }) => label === "Oldest first");
    expect(staleGrid).toMatchObject({ role: "button", label: "Grid view", id: expect.any(String) as unknown });
    expect(staleSort).toMatchObject({ role: "button", label: "Oldest first", id: expect.any(String) as unknown });
    expect(gridOffer?.controls.filter(({ label }) => /^(Name |Newest |Oldest |Largest |Smallest )/u.test(label)).map(({ label }) => label))
      .toEqual(["Name A–Z", "Name Z–A", "Oldest first", "Largest first", "Smallest first"]);
    expect(JSON.stringify(gridOffer)).not.toMatch(/Unindexed download\.txt|Private download folder|lease\.pdf|beach\.jpg/u);
    await userEvent.keyboard("{Escape}");
    const folderPath = page.getByRole("navigation", { name: "Folder path", exact: true });
    const rootFolder = folderPath.getByRole("button", { name: "Internal storage", exact: true });
    await rootFolder.click();
    await currentList.getByRole("button", { name: "Documents", exact: true }).click();
    await expect.element(currentList.getByRole("button", { name: "notes.txt", exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(staleSort?.id ?? "")).toBe("refused");
    expect(suiteBridge()?.perform(staleGrid?.id ?? "")).toBe("refused");
    expect(getComputedStyle(currentList.element()).display).toBe("block");
    await currentList.getByRole("button", { name: "Old", exact: true }).click();
    await expect.element(page.getByText("Empty folder", { exact: true })).toBeVisible();
    const pathOffer = suiteOffer();
    const goToStorageRoot = "Go to folder in path position 1";
    const pathLabels = (offer = suiteOffer()) => offer?.controls.filter(({ label }) => label.startsWith("Go to folder in path position ")) ?? [];
    expect(pathLabels(pathOffer)).toEqual([
      { role: "button", label: goToStorageRoot, id: expect.any(String) as unknown },
      { role: "button", label: "Go to folder in path position 2", id: expect.any(String) as unknown },
    ]);
    expect(JSON.stringify(pathOffer)).not.toMatch(/Internal storage|Documents|\bOld\b|notes\.txt/u);
    const clippedCrumb = pathLabels(pathOffer)[0]?.id ?? "";
    const path = folderPath.element();
    const { maxWidth, paddingInline } = path.style;
    const beforeCrumb = library.files.calls.length;
    try {
      path.style.maxWidth = "1px";
      path.style.paddingInline = "0px";
      expect(path.getBoundingClientRect().width).toBeLessThanOrEqual(1);
      expect(suiteBridge()?.perform(clippedCrumb)).toBe("refused");
      expect(pathLabels()).toEqual([]);
      expect(library.files.calls.slice(beforeCrumb).filter((call) => call === "storageList")).toEqual([]);
    } finally {
      path.style.maxWidth = maxWidth;
      path.style.paddingInline = paddingInline;
    }
    const openedRoot = await pressBeforeRead(goToStorageRoot);
    await expect.element(folderPath.getByText("Internal storage", { exact: true })).toHaveAttribute("aria-current", "location");
    await expect.element(currentList.getByRole("button", { name: "Documents", exact: true })).toBeVisible();
    expect([folderPath.element() === path, suiteBridge()?.perform(openedRoot),
      library.files.calls.slice(beforeCrumb).filter((call) => call === "storageList")]).toEqual([true, "refused", ["storageList"]]);
    await currentList.getByRole("button", { name: "Download", exact: true }).click();
    await expect.element(currentList.getByRole("button", { name: unindexedName, exact: true })).toBeVisible();

    const folderListing = currentList.element();
    const scroll = folderListing.parentElement;
    const names = () => Array.from(currentList.element().children, (row) => row.querySelector("button[aria-label]")?.getAttribute("aria-label"));
    const namesBefore = names();
    const callsBeforeDisplay = library.files.calls.length;
    await actThin("Files options");
    const displayOrders = [
      ["Name A–Z", [folderName, "beach.jpg", "lease.pdf", unindexedName]],
      ["Oldest first", [folderName, "lease.pdf", "beach.jpg", unindexedName]],
      ["Name Z–A", [folderName, unindexedName, "lease.pdf", "beach.jpg"]],
      ["Smallest first", [folderName, unindexedName, "lease.pdf", "beach.jpg"]],
      ["Largest first", [folderName, "beach.jpg", "lease.pdf", unindexedName]],
      ["Newest first", namesBefore],
    ] as const;
    for (const [name, expected] of displayOrders) {
      const sorted = await actThin(name);
      expect(suiteBridge()?.status(sorted)).toBe("applied");
      expect([names(), currentList.element() === folderListing, currentList.element().parentElement === scroll]).toEqual([expected, true, true]);
      await actThin("Files options");
      await expect.element(page.getByRole("menuitem", { name, exact: true })).toHaveAttribute("aria-checked", "true");
      expect(suiteOffer()?.controls.find(({ label }) => label === name)).toBeUndefined();
    }
    await actThin("Grid view");
    expect(getComputedStyle(currentList.element()).display).toBe("grid");
    expect([names(), currentList.element() === folderListing, currentList.element().parentElement === scroll]).toEqual([namesBefore, true, true]);
    await actThin("Files options");
    await actThin("List view");
    expect(getComputedStyle(currentList.element()).display).toBe("block");
    expect([names(), currentList.element() === folderListing, currentList.element().parentElement === scroll]).toEqual([namesBefore, true, true]);
    expect(library.files.calls.slice(callsBeforeDisplay)).toEqual([]);
    await openFilter("Files options");
    await actThin("Filter", "unindexed download");
    await actThin("Apply filter");
    expect(document.querySelector('[aria-label="Found"]')?.textContent ?? "").toContain(unindexedName);
    await actThin("Close filter controls");
    const clear = page.getByRole("button", { name: "Clear the filter", exact: true });
    await expect.element(clear).toBeEnabled();
    const clearOffer = suiteOffer();
    const oldClear = clearOffer?.controls.find(({ label }) => label === "Clear the filter");
    expect([oldClear?.label, oldClear?.role, typeof oldClear?.id, oldClear?.consequence]).toEqual(["Clear the filter", "button", "string", undefined]);
    expect(JSON.stringify(clearOffer)).not.toMatch(/unindexed download|lease\.pdf|Download\//iu);

    await page.getByRole("button", { name: "Files options", exact: true }).click();
    await page.getByRole("menuitem", { name: "Filter files", exact: true }).click();
    await filter.fill("lease");
    await page.getByRole("button", { name: "Apply filter", exact: true }).click();
    const found = page.getByRole("group", { name: "Found", exact: true });
    await expect.element(found.getByRole("button", { name: "lease.pdf", exact: true })).toBeVisible();
    await closeFilter.click();
    expect(suiteBridge()?.perform(oldClear?.id ?? "")).toBe("refused");
    await expect.element(found.getByRole("button", { name: "lease.pdf", exact: true })).toBeVisible();
    await page.getByRole("button", { name: "Files options", exact: true }).click();
    await ownerSelect.click();
    await expect.element(ownerSelectAll).toBeEnabled();
    expect(suiteOffer()?.controls.find(({ label }) => label === "Select all")).toBeUndefined();
    await ownerCancel.click();
    const callsBeforeClear = library.files.calls.length;
    await actThin("Clear the filter");
    await expect.element(clear).not.toBeInTheDocument();
    await expect.element(found).not.toBeInTheDocument();
    await expect.element(currentList.getByRole("button", { name: unindexedName, exact: true })).toBeVisible();
    expect([names(), currentList.element().parentElement === scroll, library.files.calls.slice(callsBeforeClear)]).toEqual([namesBefore, true, []]);

    const pdf = page.getByRole("dialog", { name: "Preview", exact: true });
    const pdfRowOffer = (position: number, offer = suiteOffer()) => offer?.controls.find(({ label }) => label === `Open PDF in position ${position}`);
    await expect.poll(() => pdfRowOffer(4)?.id).toBeDefined();
    const beforePdfReorder = pdfRowOffer(4)?.id ?? "";
    await ownerSortFolderRows("Name A–Z");
    await expect.poll(names).toEqual(displayOrders[0][1]);
    expect(suiteBridge()?.perform(beforePdfReorder)).toBe("refused");
    await expect.element(pdf).not.toBeInTheDocument();
    await expect.poll(() => pdfRowOffer(3)?.id).toBeDefined();
    await ownerSortFolderRows("Newest first");
    await expect.poll(names).toEqual(namesBefore);

    library.files.drawsPages = true;
    library.files.pdfPages = 2;
    const drawnPage = (number: number) => pdf.getByRole("img", { name: `Page ${number} of 2`, exact: true });
    const expectPagePixels = async (number: number) => {
      const pageImage = drawnPage(number);
      await expect.element(pageImage).toBeVisible();
      const image = pageImage.element();
      const canvas = document.createElement("canvas");
      canvas.width = 1;
      canvas.height = 1;
      const paint = canvas.getContext("2d");
      if (!(image instanceof HTMLImageElement) || !image.complete || image.naturalWidth === 0 || !paint) {
        throw new Error("The PDF page did not decode");
      }
      paint.drawImage(image, 4, 4, 1, 1, 0, 0, 1, 1);
      expect(Array.from(paint.getImageData(0, 0, 1, 1).data)).toEqual([number, 0, 0, 255]);
    };
    await expect.poll(() => pdfRowOffer(4)?.id).toBeDefined();
    const libraryOffer = suiteOffer();
    const openPdfOffer = pdfRowOffer(4, libraryOffer);
    expect(openPdfOffer).toEqual({ role: "button", label: "Open PDF in position 4", id: expect.any(String) as unknown });
    expect(JSON.stringify(libraryOffer)).not.toMatch(/lease\.pdf|beach\.jpg|Private download folder|Internal storage|Download\//iu);
    const openPdf = openPdfOffer?.id ?? "";
    const firstPage = Promise.withResolvers<void>();
    library.files.hold = firstPage.promise;
    try {
      expect(suiteBridge()?.perform(openPdf)).toBe("pending");
      await expect.element(pdf.getByRole("status", { name: "Opening the file", exact: true })).toBeVisible();
      await expect.element(drawnPage(1)).not.toBeInTheDocument();
      expect(suiteBridge()?.status(openPdf)).toBe("pending");
      firstPage.resolve();
      await expect.poll(() => suiteBridge()?.status(openPdf)).toBe("applied");
      await expect.element(pdf.getByRole("heading", { name: "lease.pdf", exact: true })).toBeVisible();
      await expectPagePixels(1);
      const previewOffer = suiteOffer();
      expect(previewOffer?.layer).toBe("files-preview");
      expect(JSON.stringify(previewOffer)).not.toMatch(/lease\.pdf|Download\//iu);
    } finally {
      firstPage.resolve();
      delete library.files.hold;
    }
    const nextPage = pdf.getByRole("button", { name: "Next page", exact: true });
    const nextPageOffer = () => suiteOffer()?.controls.find(({ label }) => label === "Next page");
    await expect.element(nextPage).toBeVisible();
    const pageOffer = nextPageOffer();
    expect(pageOffer).toMatchObject({ role: "button", label: "Next page", id: expect.any(String) as unknown });
    expect(Object.keys(pageOffer ?? {}).sort()).toEqual(["id", "label", "role"]);
    expect(suiteOffer()?.controls.some(({ label }) => label === "Previous page")).toBe(false);

    const drawing = Promise.withResolvers<void>();
    library.files.hold = drawing.promise;
    try {
      const next = nextPageOffer()?.id ?? "";
      expect(suiteBridge()?.perform(next)).toBe("pending");
      await expect.element(pdf.getByText("Page 2 of 2", { exact: true })).toBeVisible();
      await expect.element(drawnPage(2)).not.toBeInTheDocument();
      expect(suiteBridge()?.status(next)).toBe("pending");
      drawing.resolve();
      await expect.poll(() => suiteBridge()?.status(next)).toBe("applied");
      await expectPagePixels(2);
    } finally {
      drawing.resolve();
      delete library.files.hold;
    }
    await actThin("Previous page");
    await expectPagePixels(1);
    const staleNext = nextPageOffer()?.id ?? "";
    expect(staleNext).not.toBe("");
    await nextPage.click();
    await expect.element(drawnPage(2)).toBeVisible();
    expect(suiteBridge()?.perform(staleNext)).toBe("refused");
    await actThin("Previous page");
    await expect.element(drawnPage(1)).toBeVisible();

    library.files.refusing.push("pdfSelected:page");
    const failedNext = nextPageOffer()?.id ?? "";
    expect(suiteBridge()?.perform(failedNext)).toBe("pending");
    await expect.element(pdf.getByText("Can't preview page", { exact: true })).toBeVisible();
    await expect.poll(() => suiteBridge()?.status(failedNext), { timeout: 5_000 }).toBe("uncertain");
    expect(nextPageOffer()).toBeUndefined();
    await actThin("Close");
    await expect.element(pdf).not.toBeInTheDocument();

    await page.getByRole("button", { name: "Files options", exact: true }).click();
    await page.getByRole("menuitem", { name: "Browse storage", exact: true }).click();

    await actThin("Files tools");
    await expect.element(page.getByRole("menuitem", { name: "New folder", exact: true })).toBeVisible();
    await actThin("New folder");
    await checkDraft("New folder", "files-new-folder", "Create", "Weekend plans");

    library.files.texts["Documents/notes.txt"] = "Weekend document";
    const listed = page.getByRole("group", { name: "Listed", exact: true });
    for (const label of ["Documents", "notes.txt"]) {
      await expect.element(listed.getByRole("button", { name: label, exact: true })).toBeEnabled();
      await listed.getByRole("button", { name: label, exact: true }).click();
    }
    await expect.element(page.getByText("Weekend document", { exact: true })).toBeVisible();
    await expect.element(page.getByRole("button", { name: "Rename notes.txt", exact: true })).toBeVisible();
    const providerCalls = library.files.calls.length;
    await actThin("File actions");
    const fileActions = page.getByRole("menu", { name: "File actions", exact: true });
    await expect.element(fileActions.getByRole("menuitem", { name: "Details", exact: true })).toBeVisible();
    const menuOffer = suiteOffer();
    expect(menuOffer).toMatchObject({ view: "files", layer: "files-preview-options", controls: [
      expect.objectContaining({ label: "Details", role: "button", id: expect.any(String) as unknown }) as unknown,
    ] });
    await actThin("Details");
    await expect.element(fileActions).not.toBeInTheDocument();
    const details = page.getByRole("dialog", { name: "notes.txt", exact: true });
    await expect.element(details.getByText("Internal storage › Documents", { exact: true })).toBeVisible();
    const detailsOffer = suiteOffer();
    expect(detailsOffer).toMatchObject({ view: "files", layer: "files-preview-details", controls: [
      expect.objectContaining({ label: "Close details", role: "button", id: expect.any(String) as unknown }) as unknown,
    ] });
    const wire = JSON.stringify([menuOffer, detailsOffer]);
    for (const privateValue of ["notes.txt", "Weekend document", "Internal storage", "Documents"]) expect(wire).not.toContain(privateValue);
    expect(suiteBridge()?.read()?.reviewOffer).toBeUndefined();
    const staleDetails = detailsOffer?.controls.find(({ label }) => label === "Close details")?.id ?? "";
    const heldPreview = page.getByText("Weekend document", { exact: true }).element();
    await details.getByRole("button", { name: "Close details", exact: true }).click();
    await expect.element(details).not.toBeInTheDocument();
    await page.getByRole("button", { name: "File actions", exact: true }).click();
    await fileActions.getByRole("menuitem", { name: "Details", exact: true }).click();
    await expect.element(details).toBeVisible();
    expect(suiteBridge()?.perform(staleDetails)).toBe("refused");
    await actThin("Close details");
    await expect.element(details).not.toBeInTheDocument();
    await expect.element(page.getByText("Weekend document", { exact: true })).toBeVisible();
    expect([suiteOffer()?.layer, page.getByText("Weekend document", { exact: true }).element() === heldPreview, library.files.calls.slice(providerCalls)])
      .toEqual(["files-preview", true, []]);
    await actThin("Rename notes.txt");
    await checkDraft("Rename", "files-rename", "Rename", "revised-notes.txt");
    expect(paths()).toEqual(original);
    await filesApp.close();

    const reminder = { ...scene(), phone: true };
    const reminderLists = () => reminder.reminders.lists.map(({ id, name }) => [id, name]);
    const originals = reminderLists();
    await openOver(fakeWorld(reminder), only("view:Reminders", "notice"), { world: reminder, surface: { mode: "app", view: "Reminders" } });
    await expect.element(page.getByRole("button", { name: "New list", exact: true })).toBeVisible();
    await actThin("New list");
    await checkDraft("New list", "reminders-list-draft", "Create list", "Weekend errands", "Rose");
    expect(reminderLists()).toEqual(originals);
  }, 60_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Works the suite reminder task draft (spec/app/reminders/editor.md, "Story: Create and edit a reminder safely")', async () => {
    await page.viewport(412, 915);
    const world = { ...scene(), phone: true, now: new Date(2026, 11, 9, 23, 59, 30).getTime() };
    const privateList = "Confidential packing";
    world.reminders.lists.push({ id: "private", name: privateList, color: "accent", icon: "list", isDefault: false, order: 1, createdAtMs: world.now, updatedAtMs: world.now });
    const completed = {
      id: "private-completed", listId: "private", title: "Packed the signed papers", notes: "In the blue envelope",
      dueDate: null, dueMinute: null, alertMinutes: null, recurrence: "none", priority: "none", flagged: false, subtasks: [],
      completed: true, completedAtMs: world.now, snoozedUntilMs: null, notifiedAtMs: null, agentTaskId: null,
      revision: 1, createdAtMs: world.now, updatedAtMs: world.now,
    } as const;
    const alphabetical = { ...completed, id: "private-active-a", title: "Alphabetical errand", notes: "Private envelope directions", dueDate: "2026-12-24", priority: "high", completed: false, completedAtMs: null } as const;
    const scheduled = { ...alphabetical, id: "private-active-z", title: "Zipper repair", notes: "", dueDate: "2026-12-20", priority: "low", createdAtMs: world.now + 1 } as const;
    world.reminders.items.push(completed, alphabetical, scheduled);
    const writes: string[] = [];
    const { agent } = services(world);
    const { alpha } = await openOver(fakeWorld(world, { agent: (request) => {
      const path = new URL(request.url).pathname;
      if (path.startsWith("/api/alpha/reminders/") && request.method !== "GET") writes.push(`${request.method} ${path}`);
      return agent(request);
    } }), only("view:Reminders", "notice"), { world, surface: { mode: "app", view: "Reminders" } });
    const openDraft = page.getByRole("button", { name: "New reminder", exact: true });
    await expect.element(openDraft).toBeEnabled();
    await expect.poll(() => suiteOffer()?.layer).toBe("reminders-lists");
    expect(JSON.stringify(suiteOffer())).not.toContain(privateList);

    // spec/app/reminders/index.md, "Switching smart views, custom lists, sort, filter, search and item selection keeps every reference valid"
    const allSmartViews = ["Overdue", "Today", "Scheduled", "All", "Completed"] as const;
    const smartViews = ["Scheduled", "All", "Completed"] as const;
    const overview = page.getByRole("region", { name: "Smart lists", exact: true });
    const search = page.getByRole("searchbox", { name: "Search reminders", exact: true });
    const home = search.element().closest("[data-alpha-suite-layer='reminders-lists']");
    const schedules = [...world.reminders.scheduled];
    const listRows = () => suiteOffer()?.controls.filter(({ label }) => label.startsWith("Open list in position "));
    await expect.poll(listRows).toHaveLength(2);
    const listed = listRows();
    expect(listed).toEqual([1, 2].map((position) => ({
      role: "button", label: `Open list in position ${position}`, id: expect.any(String) as unknown,
    })));
    const staleList = listed?.[1]?.id ?? "";
    await search.fill(" ");
    await search.fill("");
    await expect.element(overview).toBeVisible();
    expect(suiteBridge()?.perform(staleList)).toBe("refused");
    expect(JSON.stringify(suiteOffer())).not.toMatch(/private|Confidential packing|Manage|Alphabetical errand|Zipper repair/u);
    const panel = overview.element().closest<HTMLElement>("[data-screen-scrollport]");
    if (!panel) throw new Error("The Reminders overview has no scrolling panel");
    const firstList = page.getByRole("button", { name: "Reminders 0", exact: true }).element();
    const rowHeight = firstList.getBoundingClientRect().height;
    const beforeScroll = listRows()?.[0]?.id ?? "";
    expect(beforeScroll).not.toBe("");
    const padding = panel.style.paddingBottom;
    try {
      panel.style.paddingBottom = `${panel.clientHeight}px`;
      panel.scrollTop += Math.floor(firstList.getBoundingClientRect().top - panel.getBoundingClientRect().top + rowHeight / 4);
      const clippedList = firstList.getBoundingClientRect();
      expect(clippedList.top).toBeGreaterThan(0);
      expect(clippedList.top).toBeLessThan(panel.getBoundingClientRect().top);
      expect(clippedList.bottom).toBeGreaterThan(panel.getBoundingClientRect().top);
      expect(suiteBridge()?.perform(beforeScroll)).toBe("refused");
      expect(listRows()?.map(({ label }) => label)).toEqual(["Open list in position 2"]);
    } finally {
      panel.scrollTop = 0;
      panel.style.paddingBottom = padding;
    }
    await actThin("Open list in position 1");
    await expect.element(page.getByRole("heading", { name: "Reminders", exact: true })).toBeVisible();
    await expect.element(page.getByText(alphabetical.title, { exact: true })).not.toBeInTheDocument();
    await actThin("Back");
    await expect.element(overview).toBeVisible();
    await actThin("Search reminders", "Zipper repair");
    await expect.element(search).toHaveValue("Zipper repair");
    await expect.element(page.getByText("Zipper repair", { exact: true })).toBeVisible();
    await expect.element(page.getByText("Alphabetical errand", { exact: true })).not.toBeInTheDocument();
    const results = suiteOffer();
    expect(results).toMatchObject({ view: "reminders", layer: "reminders-search" });
    expect(results?.controls.map(({ role, label }) => ({ role, label })))
      .toEqual([{ role: "button", label: "New reminder" }, { role: "field", label: "Search reminders" }, { role: "button", label: "Clear" },
        { role: "button", label: "Open reminder in position 1" }]);
    expect(JSON.stringify(results)).not.toMatch(/Zipper repair|Alphabetical errand|Confidential packing/u);
    const staleClear = results?.controls.find(({ label }) => label === "Clear")?.id ?? "";
    expect(staleClear).not.toBe("");
    await search.fill("Alphabetical errand");
    await expect.element(page.getByText("Alphabetical errand", { exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(staleClear)).toBe("refused");
    await expect.element(search).toHaveValue("Alphabetical errand");
    await actThin("Search reminders", "No matching reminder fixture");
    await expect.element(page.getByText("No matches", { exact: true })).toBeVisible();
    await actThin("Clear");
    await expect.element(search).toHaveValue("");
    await expect.element(overview).toBeVisible();
    expect(search.element().closest("[data-alpha-suite-layer='reminders-lists']")).toBe(home);
    expect([writes, [...world.reminders.scheduled]]).toEqual([[], schedules]);

    const viewHandles = () => suiteOffer()?.controls.filter(({ role, label }) => role === "button" && allSmartViews.some((view) => view === label));
    await expect.poll(() => viewHandles()?.length).toBe(smartViews.length);
    expect(viewHandles()?.map(({ role, label, id }) => ({ role, label, actionable: id !== undefined })))
      .toEqual(smartViews.map((label) => ({ role: "button", label, actionable: true })));
    const overviewOffer = suiteOffer();
    expect(overviewOffer?.controls.filter(({ role }) => role === "toggle")).toEqual(["Today", "Tomorrow"].map((label) => ({
      role: "toggle", label, id: expect.any(String) as unknown,
    })));
    const staleScheduled = overviewOffer?.controls.find(({ label }) => label === "Scheduled")?.id ?? "";
    const staleSearch = overviewOffer?.controls.find(({ label }) => label === "Search reminders")?.id ?? "";
    expect(staleSearch).not.toBe("");
    await overview.getByRole("button", { name: /^All \d+$/u }).click();
    await expect.element(page.getByRole("heading", { name: "All", exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(staleScheduled)).toBe("refused");
    await actThin("Back");
    expect(suiteBridge()?.perform(staleSearch, "Retired reminder query")).toBe("refused");
    await expect.element(search).toHaveValue("");
    for (const view of smartViews) {
      await actThin(view);
      await expect.element(page.getByRole("heading", { name: view, exact: true })).toBeVisible();
      await actThin("Back");
      await expect.element(overview).toBeVisible();
    }
    await actThin("New reminder");

    const form = page.getByRole("main", { name: "New reminder", exact: true });
    const titleField = form.getByRole("textbox", { name: "Title", exact: true });
    const notesField = form.getByRole("textbox", { name: "Notes", exact: true });
    const title = "Pack before the train";
    const notes = "Put passport in the front pocket";
    const priorDraft = suiteOffer()?.controls.find(({ label }) => label === "Today")?.id ?? "";
    expect(priorDraft).not.toBe("");
    await titleField.fill("Owner edit");
    expect(suiteBridge()?.perform(priorDraft)).toBe("refused");
    await actThin("Title", title);
    await actThin("Notes", notes);
    await expect.element(titleField).toHaveValue(title);
    await expect.element(notesField).toHaveValue(notes);
    await actThin("Date");
    await actThin("Due date", "2026-12-15");
    await expect.element(form.getByLabelText("Due date", { exact: true })).toHaveValue("2026-12-15");
    await actThin("Time");
    await actThin("Due time", "14:30");
    await expect.element(form.getByLabelText("Due time", { exact: true })).toHaveValue("14:30");
    const beforeMidnight = suiteOffer()?.controls.find(({ label }) => label === "Tomorrow")?.id ?? "";
    expect(beforeMidnight).not.toBe("");
    await later(alpha, 61_000);
    expect(suiteBridge()?.perform(beforeMidnight)).toBe("refused");
    await expect.element(form.getByLabelText("Due date", { exact: true })).toHaveValue("2026-12-15");
    const dateChips = [["Today", "2026-12-10"], ["Tomorrow", "2026-12-11"], ["Next week", "2026-12-17"]] as const;
    const timeChips = [["Morning (9 AM)", "09:00"], ["Afternoon (1 PM)", "13:00"], ["Evening (6 PM)", "18:00"]] as const;
    for (const [label, date] of dateChips) {
      await actThin(label);
      await expect.element(form.getByLabelText("Due date", { exact: true })).toHaveValue(date);
    }
    for (const [label, time] of timeChips) {
      await actThin(label);
      await expect.element(form.getByLabelText("Due time", { exact: true })).toHaveValue(time);
    }

    await actThin("Repeat");
    const repeat = page.getByRole("main", { name: "Repeat", exact: true });
    await expect.element(repeat.getByRole("button", { name: "Weekends", exact: true })).toBeVisible();
    await actThin("Weekends");
    await expect.element(form.getByText("Weekends", { exact: true })).toBeVisible();
    await actThin("Repeat");
    await expect.element(repeat.getByRole("button", { name: "Weekends", exact: true })).toHaveAttribute("aria-pressed", "true");
    await actThin("Back");

    await actThin("Alert");
    await actThin("15 minutes before");
    await expect.element(form.getByText("15 minutes before", { exact: true })).toBeVisible();
    await actThin("Priority");
    await actThin("High");
    await expect.element(form.getByText("High", { exact: true })).toBeVisible();
    await actThin("List");
    const lists = page.getByRole("main", { name: "List", exact: true });
    const privateChoice = lists.getByRole("button", { name: privateList, exact: true });
    await expect.element(privateChoice).toBeVisible();
    const picker = suiteBridge()?.read();
    const listControls = [
      { role: "button", label: "Back", id: expect.any(String) as unknown },
      ...[1, 2].map((position) => ({
        role: "button", label: `Select list in position ${position}`, consequence: "destructive", id: expect.any(String) as unknown,
      })),
    ];
    expect(picker?.offer?.layer).toBe("reminders-task-list");
    expect(picker?.offer?.controls).toEqual(listControls);
    expect(JSON.stringify(picker)).not.toMatch(/private|Confidential packing|Pack before the train|front pocket/u);
    const clippedChoice = picker?.offer?.controls[2]?.id ?? "";
    await page.viewport(412, Math.floor(privateChoice.element().getBoundingClientRect().bottom - 2));
    expect(suiteBridge()?.perform(clippedChoice, undefined, true)).toBe("refused");
    await expect.poll(() => suiteOffer()?.controls).toEqual(listControls.slice(0, 2));
    await page.viewport(412, 915);
    await actThin("Select list in position 1", undefined, true);
    await expect.element(form.getByText("Reminders", { exact: true })).toBeVisible();
    await actThin("List");
    const staleChoice = suiteOffer()?.controls[2]?.id ?? "";
    expect(staleChoice).not.toBe("");
    await page.getByRole("button", { name: "Back", exact: true }).click();
    await form.getByRole("button", { name: /^List/u }).click();
    await expect.element(privateChoice).toBeVisible();
    expect(suiteBridge()?.perform(staleChoice, undefined, true)).toBe("refused");
    await actThin("Select list in position 2", undefined, true);
    await expect.element(form.getByText(privateList, { exact: true })).toBeVisible();
    await expect.element(notesField).toHaveValue(notes);
    await actThin("List");
    expect(suiteOffer()?.controls).toEqual(listControls);
    await actThin("Back");
    await expect.element(form.getByText(privateList, { exact: true })).toBeVisible();
    expect([writes, [...world.reminders.scheduled]]).toEqual([[], schedules]);
    await expect.element(titleField).toHaveValue(title);
    const capture = suiteBridge()?.read();
    expect(JSON.stringify(capture)).not.toMatch(/Confidential packing|Pack before the train|front pocket/u);
    expect(capture?.offer?.controls.find(({ label }) => label === "Save")).toEqual({ label: "Save", role: "button", consequence: "outward" });
    expect(capture?.reviewOffer).toBeUndefined();
    const oldTitle = capture?.offer?.controls.find(({ label }) => label === "Title")?.id ?? "";
    expect(oldTitle).not.toBe("");
    await page.getByRole("button", { name: "Back", exact: true }).click();
    await expect.element(openDraft).toBeVisible();
    await openDraft.click();
    await expect.element(titleField).toBeVisible();
    expect(suiteBridge()?.perform(oldTitle, "Stale draft")).toBe("refused");
    await expect.element(titleField).toHaveValue("");
    await actThin("Back");
    await expect.element(openDraft).toBeVisible();

    await expect.element(page.getByRole("button", { name: `${privateList} 2`, exact: true })).toBeVisible();
    await actThin("Open list in position 2");
    await expect.poll(() => suiteOffer()?.layer).toBe("reminders-items");
    await expect.element(page.getByRole("heading", { name: privateList, exact: true })).toBeVisible();
    await expect.element(page.getByText(alphabetical.title, { exact: true })).toBeVisible();
    expect(JSON.stringify(suiteOffer())).not.toContain(privateList);
    await actThin("New reminder");
    await expect.element(titleField).toHaveValue("");
    await actThin("Back");
    expect(suiteOffer()?.layer).toBe("reminders-items");

    const quick = page.getByRole("textbox", { name: "Quick add reminder", exact: true });
    const quickToday = page.getByRole("button", { name: "Today", exact: true });
    const quickTomorrow = page.getByRole("button", { name: "Tomorrow", exact: true });
    await expect.element(quick).toBeEnabled();
    const opening = (position: number) => suiteOffer()?.controls.find(({ label }) => label === `Open reminder in position ${position}`);
    const expectRowsWithheld = () => {
      const offer = suiteOffer();
      expect(offer?.controls.some(({ label }) => label.startsWith("Open reminder in position "))).toBe(false);
      const screen = seeScreen(document);
      const description = JSON.stringify([offer, screen?.text, screen?.controls.map(({ control }) => control)]);
      for (const value of [privateList, alphabetical.title, alphabetical.notes, scheduled.title, "Private quick add draft"]) {
        expect(description).not.toContain(value);
      }
    };
    await expect.poll(() => opening(2)?.id).toBeDefined();
    const beforeQuick = opening(2)?.id ?? "";
    expect(beforeQuick).not.toBe("");
    await quick.fill("Private quick add draft");
    await expect.element(quick).toHaveValue("Private quick add draft");
    expect(suiteBridge()?.perform(beforeQuick)).toBe("refused");
    expectRowsWithheld();
    await quickToday.click();
    await expect.element(quickToday).toHaveAttribute("aria-pressed", "true");
    await expect.element(quickTomorrow).toHaveAttribute("aria-pressed", "false");
    expectRowsWithheld();
    await expect.element(quick).toHaveValue("Private quick add draft");
    await quick.fill("");
    expectRowsWithheld();
    await expect.element(quickToday).toHaveAttribute("aria-pressed", "true");
    await quick.fill("Private quick add draft");
    const quickOffer = suiteOffer();
    const quickControl = quickOffer?.controls.find(({ label }) => label === "Quick add reminder");
    expect(quickControl).toMatchObject({ role: "field", label: "Quick add reminder", id: expect.any(String) as unknown });
    expect(JSON.stringify(quickOffer)).not.toContain("Private quick add draft");
    await quick.fill("Changed by the owner");
    expect(suiteBridge()?.perform(quickControl?.id ?? "", "Stale quick draft")).toBe("refused");
    await expect.element(quick).toHaveValue("Changed by the owner");
    await actThin("Quick add reminder", "Pack the spare key");
    await expect.element(quick).toHaveValue("Pack the spare key");
    await actThin("Tomorrow");
    await expect.element(quickTomorrow).toHaveAttribute("aria-pressed", "true");
    await expect.element(quickToday).toHaveAttribute("aria-pressed", "false");
    await actThin("Today");
    await expect.element(quickToday).toHaveAttribute("aria-pressed", "true");
    await expect.element(quickTomorrow).toHaveAttribute("aria-pressed", "false");
    await expect.element(quick).toHaveValue("Pack the spare key");
    await expect.element(page.getByRole("button", { name: "Add", exact: true })).toBeEnabled();
    const draftOffer = suiteOffer();
    expect(JSON.stringify(draftOffer)).not.toContain("Pack the spare key");
    expect(draftOffer?.controls.some(({ label }) => label === "Add")).toBe(false);
    const closedDraft = draftOffer?.controls.find(({ label }) => label === "Quick add reminder")?.id ?? "";
    await page.getByRole("button", { name: "Back", exact: true }).click();
    await page.getByRole("button", { name: `${privateList} 2`, exact: true }).click();
    await expect.element(quick).toHaveValue("");
    expect(suiteBridge()?.perform(closedDraft, "Closed quick draft")).toBe("refused");
    await expect.element(quick).toHaveValue("");

    const second = page.getByText(alphabetical.title, { exact: true });
    await expect.element(second).toBeVisible();
    await expect.poll(() => opening(1)?.id).toBeDefined();
    await expect.poll(() => opening(2)?.id).toBeDefined();
    const captured = suiteOffer();
    expect(JSON.stringify(captured)).not.toMatch(/Alphabetical errand|Private envelope directions|Zipper repair|Complete Alphabetical/u);
    const oldSecond = captured?.controls.find(({ label }) => label === "Open reminder in position 2")?.id ?? "";
    expect(oldSecond).not.toBe("");
    const row = second.element().closest("[data-alpha-suite-row]");
    if (!row) throw new Error("Expected the rendered Reminder row");
    await page.viewport(412, Math.floor(row.getBoundingClientRect().bottom - 2));
    expect(suiteBridge()?.perform(oldSecond)).toBe("refused");
    await expect.poll(() => opening(2)).toBeUndefined();
    await page.viewport(412, 915);
    await actThin("Open reminder in position 2");
    const savedEditor = page.getByRole("group", { name: "Edit reminder", exact: true });
    await expect.element(savedEditor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(alphabetical.title);
    await expect.element(savedEditor.getByRole("textbox", { name: "Notes", exact: true })).toHaveValue(alphabetical.notes);
    expect(JSON.stringify(suiteOffer())).not.toMatch(/Alphabetical errand|Private envelope directions|Zipper repair/u);
    await expect.element(savedEditor.getByRole("button", { name: "Save", exact: true })).toBeDisabled();
    await actThin("Back");
    await expect.element(quick).toHaveValue("");
    await expect.element(page.getByRole("heading", { name: privateList, exact: true })).toBeVisible();
    await second.click();
    await expect.element(savedEditor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(alphabetical.title);
    await actThin("Tomorrow");
    await actThin("Morning (9 AM)");
    const privateTiming = suiteOffer();
    const presets = [...dateChips, ...timeChips];
    expect(privateTiming?.controls.filter(({ label }) => presets.some(([name]) => name === label)))
      .toEqual(presets.map(([label]) => ({ role: "toggle", label, id: expect.any(String) as unknown })));
    expect(JSON.stringify(privateTiming)).not.toMatch(/Alphabetical errand|Private envelope directions|2026-12-|09:00/u);
    await actThin("Morning (9 AM)");
    await expect.element(savedEditor.getByLabelText("Due date", { exact: true })).toHaveValue("2026-12-11");
    await expect.element(savedEditor.getByLabelText("Due time", { exact: true })).toHaveValue("09:00");
    await savedEditor.getByRole("button", { name: "Back", exact: true }).click();
    await expect.element(second).toBeVisible();
    expect([writes, [...world.reminders.scheduled]]).toEqual([[], schedules]);

    const doneItem = page.getByText(completed.title, { exact: true });
    const sortMenu = page.getByRole("menu", { name: "Sort and filter", exact: true });
    const sortTrigger = page.getByRole("button", { name: "Sort and filter", exact: true });
    await expect.element(doneItem).not.toBeInTheDocument();
    await expect.element(sortTrigger).toBeEnabled();
    expect(suiteOffer()?.controls.find(({ label }) => label === "Sort and filter"))
      .toMatchObject({ role: "button", label: "Sort and filter", id: expect.any(String) as unknown });
    await actThin("Sort and filter");
    await expect.element(sortMenu).toBeVisible();
    await expect.element(sortMenu.getByRole("menuitemradio", { name: "Sort by Due date", exact: true })).toBeChecked();
    await expect.element(sortMenu.getByRole("menuitemradio", { name: "All priorities", exact: true })).toBeChecked();
    const selectedChoices = () => suiteOffer()?.controls.filter(({ role, id }) => role === "option" && id === undefined);
    await expect.poll(selectedChoices).toEqual([
      { role: "option", label: "Sort by Due date" }, { role: "option", label: "All priorities" },
    ]);
    const alphaItem = page.getByText(alphabetical.title, { exact: true });
    const scheduledItem = page.getByText(scheduled.title, { exact: true });
    const alphabeticalFirst = () => Boolean(alphaItem.element().compareDocumentPosition(scheduledItem.element()) & Node.DOCUMENT_POSITION_FOLLOWING);
    expect(alphabeticalFirst()).toBe(false);
    await sortMenu.getByRole("menuitemradio", { name: "Sort by Title", exact: true }).click();
    await expect.element(sortMenu).not.toBeInTheDocument();
    await expect.poll(alphabeticalFirst).toBe(true);

    await actThin("Sort and filter");
    await expect.element(sortMenu).toBeVisible();
    await expect.poll(() => suiteOffer()?.layer).toBe("reminders-sort-filter");
    const firstSortOffer = suiteOffer();
    const highPriority = sortMenu.getByRole("menuitemradio", { name: "High priority", exact: true });
    await expect.element(highPriority).toBeEnabled();
    expect(firstSortOffer?.controls.find(({ label }) => label === "High priority")?.id).toBeDefined();
    expect(firstSortOffer).toMatchObject({ view: "reminders", layer: "reminders-sort-filter", controls: [
      { role: "option", label: "Sort by Due date", id: expect.any(String) as unknown },
      { role: "option", label: "Sort by Priority", id: expect.any(String) as unknown },
      { role: "option", label: "Sort by Title" },
      { role: "option", label: "Sort by Created", id: expect.any(String) as unknown },
      { role: "button", label: "Show completed", id: expect.any(String) as unknown },
      { role: "option", label: "All priorities" },
      { role: "option", label: "High priority", id: expect.any(String) as unknown },
      { role: "option", label: "Medium priority", id: expect.any(String) as unknown },
      { role: "option", label: "Low priority", id: expect.any(String) as unknown },
    ] });
    const staleSort = firstSortOffer?.controls.find(({ label }) => label === "Sort by Due date")?.id ?? "";
    const sorted = suiteBridge()?.perform(staleSort);
    await expect.poll(() => sorted === "pending" ? suiteBridge()?.status(staleSort) : sorted).toBe("applied");
    await expect.element(sortMenu).not.toBeInTheDocument();
    await expect.poll(alphabeticalFirst).toBe(false);
    expect(suiteBridge()?.perform(staleSort)).toBe("refused");
    for (const [label, expected] of [["Sort by Priority", true], ["Sort by Created", false], ["Sort by Title", true]] as const) {
      await actThin("Sort and filter");
      await actThin(label);
      await expect.element(sortMenu).not.toBeInTheDocument();
      await expect.poll(alphabeticalFirst).toBe(expected);
      await expect.element(page.getByRole("heading", { name: privateList, exact: true })).toBeVisible();
      await expect.element(doneItem).not.toBeInTheDocument();
    }

    await actThin("Sort and filter");
    await actThin("High priority");
    await expect.element(alphaItem).toBeVisible();
    await expect.element(scheduledItem).not.toBeInTheDocument();
    await actThin("Sort and filter");
    const mediumOffered = () => suiteOffer()?.controls.find(({ label }) => label === "Medium priority")?.id;
    await expect.poll(mediumOffered).toBeDefined();
    const priorityOffer = suiteOffer();
    const priorPriority = priorityOffer?.controls.find(({ label }) => label === "Medium priority")?.id;
    expect(priorPriority).toBeDefined();
    expect(priorityOffer?.controls.find(({ label }) => label === "High priority")).toEqual({ role: "option", label: "High priority" });
    await sortMenu.getByRole("menuitemradio", { name: "Low priority", exact: true }).click();
    await expect.element(scheduledItem).toBeVisible();
    expect(suiteBridge()?.perform(priorPriority ?? "")).toBe("refused");
    await expect.element(alphaItem).not.toBeInTheDocument();
    await actThin("Sort and filter");
    await actThin("Medium priority");
    await expect.element(scheduledItem).not.toBeInTheDocument();
    await expect.element(alphaItem).not.toBeInTheDocument();
    await actThin("Sort and filter");
    await actThin("Low priority");
    await expect.element(scheduledItem).toBeVisible();
    await actThin("Sort and filter");
    await actThin("All priorities");
    await expect.element(alphaItem).toBeVisible();
    await expect.element(scheduledItem).toBeVisible();
    await expect.poll(alphabeticalFirst).toBe(true);
    await expect.element(doneItem).not.toBeInTheDocument();

    await actThin("Sort and filter");
    await expect.element(sortMenu).toBeVisible();
    await expect.poll(() => suiteOffer()?.layer).toBe("reminders-sort-filter");
    const showOffer = suiteOffer();
    expect(JSON.stringify(showOffer)).not.toMatch(/Confidential packing|signed papers|blue envelope|Alphabetical errand|Zipper repair/u);
    const showCompleted = showOffer?.controls.find(({ label }) => label === "Show completed")?.id ?? "";
    await later(alpha, 61_000);
    await expect.element(sortMenu.getByRole("menuitem", { name: "Show completed", exact: true })).toBeVisible();
    const afterRedraw = suiteBridge()?.perform(showCompleted);
    await expect.poll(() => afterRedraw === "pending" ? suiteBridge()?.status(showCompleted) : afterRedraw).toBe("applied");
    await expect.element(sortMenu).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(showCompleted)).toBe("refused");
    await expect.element(page.getByRole("heading", { name: privateList, exact: true })).toBeVisible();
    await expect.element(doneItem).toBeVisible();
    expect(JSON.stringify(suiteOffer())).not.toMatch(/Confidential packing|signed papers|blue envelope/u);

    await actThin("Sort and filter");
    const hideCompleted = sortMenu.getByRole("menuitem", { name: "Hide completed", exact: true });
    await expect.element(hideCompleted).toBeVisible();
    const hideHandle = () => suiteOffer()?.controls.find(({ label }) => label === "Hide completed")?.id;
    await expect.poll(hideHandle).toBeDefined();
    const staleHide = hideHandle() ?? "";
    await hideCompleted.click();
    await expect.element(doneItem).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(staleHide)).toBe("refused");
    await actThin("Sort and filter");
    await actThin("Show completed");
    await actThin("Sort and filter");
    await actThin("Hide completed");
    await expect.element(sortMenu).not.toBeInTheDocument();
    await expect.element(doneItem).not.toBeInTheDocument();

    await actThin("Back");
    expect(suiteOffer()?.layer).toBe("reminders-lists");
    await expect.element(page.getByRole("button", { name: /^All \d+$/u })).toBeVisible();
    await actThin("All");
    await actThin("Sort and filter");
    await actThin("Show completed");
    await expect.element(doneItem).toBeVisible();
    await actThin("Sort and filter");
    await actThin("Sort by Due date");
    await expect.poll(alphabeticalFirst).toBe(false);
    await expect.element(doneItem).toBeVisible();
    await actThin("Sort and filter");
    await actThin("Hide completed");
    await expect.element(doneItem).not.toBeInTheDocument();
    await actThin("Back");
    await actThin("Completed");
    await expect.element(page.getByRole("heading", { name: "Completed", exact: true })).toBeVisible();
    await sortTrigger.click();
    await expect.element(sortMenu.getByRole("menuitem", { name: "Clear completed", exact: true })).toBeVisible();
    expect(suiteOffer()?.controls.some(({ label }) => label === "Clear completed")).not.toBe(true);
    expect(writes).toEqual([]);
    expect(world.reminders.items).toEqual([completed, alphabetical, scheduled]);
  }, 30_000);

  it('Reviews Create for the current suite Files draft (spec/app/files/index.md, "An approved new folder is created once in the exact parent shown on the approval")', async () => {
    await page.viewport(390, 844);
    const library = { ...scene(), phone: true };
    const folders = () => library.files.stored.filter(({ directory, path }) => directory && path.startsWith("Documents/Review fixture"));
    await openOver(fakeWorld(library), only("view:Files", "notice"), { world: library, surface: { mode: "app", view: "Files" } });
    await page.getByRole("button", { name: "Internal storage", exact: true }).click();
    await page.getByRole("group", { name: "Listed", exact: true }).getByRole("button", { name: "Documents", exact: true }).click();
    await actThin("Files options");
    await actThin("New folder");
    const dialog = page.getByRole("dialog", { name: "New folder", exact: true });
    const name = dialog.getByRole("textbox", { name: "Name", exact: true });
    await expect.element(name).toBeVisible();
    const prepare = async (draft: string) => {
      await actThin("Name", draft);
      await expect.element(name).toHaveValue(draft);
      const bridge = suiteBridge();
      const captured = bridge?.read();
      const id = captured?.reviewOffer?.controls.find(({ label }) => label === "Create")?.id;
      if (!bridge || !id) throw new Error("The current folder draft has no review");
      expect(captured?.offer?.controls.find(({ label }) => label === "Create")).toEqual({ role: "button", label: "Create", consequence: "outward" });
      expect(JSON.stringify(captured)).not.toContain(draft);
      expect(bridge.perform(id)).toBe("refused");
      expect(bridge.prepare(id)).toBe("pending");
      await expect.poll(() => bridge.reviewStatus(id)).toMatchObject({ status: "prepared", reviewTitle: "Create folder", reviewDetail: `Create “${draft}” in Internal storage › Documents.` });
      const review = bridge.reviewStatus(id);
      if (typeof review === "string") throw new Error("The current folder draft could not be prepared");
      return { bridge, nonce: review.reviewNonce };
    };

    const declined = await prepare("Review fixture declined");
    expect(folders()).toEqual([]);
    expect(declined.bridge.read()?.reviewOffer).toBeDefined();
    expect(declined.bridge.commit(declined.nonce)).toBe("refused");
    const stale = await prepare("Review fixture changed");
    await name.fill("Review fixture different");
    await name.fill("Review fixture changed");
    expect(stale.bridge.commit(stale.nonce)).toBe("refused");
    expect(folders()).toEqual([]);

    const replaced = await prepare("Review fixture replaced parent");
    const parent = library.files.stored.find(({ directory, path }) => directory && path === "Documents");
    if (!parent) throw new Error("The Documents fixture is missing");
    parent.modified += 1;
    expect(replaced.bridge.commit(replaced.nonce)).toBe("pending");
    await expect.poll(() => replaced.bridge.status(replaced.nonce)).toBe("refused");
    expect(folders()).toEqual([]);

    const approved = await prepare("Review fixture approved");
    expect(approved.bridge.commit(approved.nonce)).toBe("pending");
    await expect.poll(() => approved.bridge.status(approved.nonce)).toBe("applied");
    await expect.element(dialog).not.toBeInTheDocument();
    await expect.element(page.getByRole("button", { name: "Review fixture approved", exact: true })).toBeVisible();
    expect(approved.bridge.commit(approved.nonce)).toBe("refused");
    expect(folders().map(({ path }) => path)).toEqual(["Documents/Review fixture approved"]);
  }, 30_000);

  // spec/app/phone/index.md, "The Voicemail tab is offered only while the carrier's visual voicemail is ready"
  it('Drives standalone heard voicemail playback (spec/app/phone/voicemail.md, "Story: Listen to a voicemail")', async () => {
    await page.viewport(390, 844);
    const phone = { ...scene(), phone: true, image: true, now: 1_700_000_400_000 };
    const caller = "Private voicemail caller";
    const transcript = "Private fixture transcript";
    phone.telephony.playableVoicemail = true;
    const seconds = 6;
    phone.telephony.voicemails = [{ id: 11, number: "+14155550123", date: phone.now, seconds, heard: false, deleted: false, name: caller, transcript }];
    const phoneView = await openOver(fakeWorld(phone), only("view:Phone", "notice"), { world: phone, surface: { mode: "app", view: "Phone" } });
    await until(phoneView.alpha, phoneView.alpha.runtime, Phone, (state) => state.front && state.voicemail && state.telecom === "NoCall");
    const tab = page.getByRole("tab", { name: /^Voicemail(?: Unheard voicemail)?$/u });
    const player = phoneView.alpha.runtime.runSync(Effect.flatMap(Player, (service) => service.element()));
    await actThin("Voicemail");
    await expect.element(tab).toHaveAttribute("aria-selected", "true");
    const voicemailRow = page.getByRole("button", { name: /^Voicemail from Private voicemail caller,/u });
    await expect.element(voicemailRow).toHaveAttribute("aria-expanded", "false");
    expect(JSON.stringify(suiteOffer())).not.toMatch(/Private voicemail caller|Private fixture transcript|14155550123|Unheard voicemail/u);
    expect([player.paused, phone.telephony.voicemailHeardWrites, phone.telephony.dialed, phone.telephony.placed]).toEqual([true, [], [], []]);
    await voicemailRow.click();
    const voicemail = page.getByRole("region", { name: "Open voicemail", exact: true });
    const play = voicemail.getByRole("button", { name: "Play", exact: true });
    const pause = voicemail.getByRole("button", { name: "Pause", exact: true });
    await expect.element(play).toBeEnabled();
    expect(suiteOffer()?.controls.some(({ label }) => label === "Play" || label === "Pause")).toBe(false);
    expect(phone.telephony.voicemailHeardWrites).toEqual([]);
    const expectPlayback = async (after: number) => {
      await expect.poll(() => player.currentTime, { timeout: 3_500 }).toBeGreaterThan(after);
      expect([player.duration, player.paused, player.error]).toEqual([seconds, false, null]);
    };
    await play.click();
    await expect.element(pause).toBeEnabled();
    await expectPlayback(0);
    await expect.poll(() => phone.telephony.voicemailHeardWrites).toEqual(["11"]);
    const playbackOffer = () => suiteOffer()?.controls.map(({ role, label }) => ({ role, label }));
    await expect.poll(playbackOffer).toEqual([{ role: "button", label: "Pause" }]);
    const activePlayback = suiteOffer();
    expect(activePlayback).toMatchObject({ view: "phone", layer: "phone-voicemail-playback" });
    expect(JSON.stringify(activePlayback)).not.toMatch(/Private voicemail caller|Private fixture transcript|14155550123|data:audio/u);
    await actThin("Pause");
    await expect.element(play).toBeEnabled();
    expect(player.paused).toBe(true);
    const heardPosition = player.currentTime;
    expect(heardPosition).toBeGreaterThan(0);
    await actThin("Play");
    await expect.element(pause).toBeEnabled();
    await expectPlayback(heardPosition);

    const stalePause = suiteOffer()?.controls.find(({ label }) => label === "Pause")?.id ?? "";
    expect(stalePause).not.toBe("");
    await voicemailRow.click();
    await expect.element(voicemail).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(stalePause)).toBe("refused");
    await expect.poll(() => player.paused).toBe(true);
    expect([phone.telephony.voicemailHeardWrites, phone.telephony.dialed, phone.telephony.placed, phone.telephony.deletionAttempts])
      .toEqual([["11"], [], [], []]);
  });

  it.each([
    ["inbox", "Your code is 482 910"],
    ["inbox", "Code ٤٨٢‑٩١٠"],
    ["inbox", "Verification code is Q3RA91"],
    ["sent", "Recovery phrase for my account"],
    ["sent", "My temporary password is juniper"],
    ["inbox", "Card ending in 0193 was charged today"],
    ["inbox", "Payment received for your order"],
    ["inbox", "Balance is $28.00"],
    ["inbox", "Charged 84.01 at checkout"],
  ] as const)('Withholds a private %s conversation containing %s (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async (box, body) => {
    const messages = { ...scene(), phone: true, image: true };
    const [ordinary] = messages.telephony.texts;
    if (!ordinary) throw new Error("The Messages fixture needs an ordinary conversation");
    messages.telephony.texts.push({ ...ordinary, id: 8311, date: messages.now, box, body });
    await openOver(fakeWorld(messages), only("view:Messages", "notice"), { world: messages, surface: { mode: "app", view: "Messages" } });
    const maya = page.getByRole("button", { name: "Maya Chen", exact: true });
    await expect.poll(() => suiteOffer()?.layer).toBe("messages-list");
    await maya.click();
    await expect.element(page.getByText(body, { exact: true })).toBeVisible();
    await expect.element(page.getByRole("textbox", { name: "Text Maya", exact: true })).toBeVisible();
    expect(suiteBridge()?.read()).toBeNull();
    expect(seeScreen(document)).toMatchObject({ text: "", controls: [] });
    expect(messages.telephony.sent).toEqual([]);
  });

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Pages suite Messages (spec/app/messages/index.md, "Story: See my conversations")', async () => {
    const messages = { ...scene(), phone: true, image: true };
    messages.telephony.threadPageLimit = 1;
    messages.telephony.texts.push(
      { id: 20, thread: 20, address: "+14155550122", box: "inbox", date: 1_600_000_018_000, body: "Private older reply", read: false },
      { id: 21, thread: 21, address: "+14155550123", box: "inbox", date: 1_600_000_008_000, body: "Another older reply", read: false },
    );
    const before = JSON.stringify(messages.telephony.texts);
    const world = fakeWorld(messages);
    const { close } = await openOver(world, only("view:Messages", "notice"), { world: messages, surface: { mode: "app", view: "Messages" } });
    try {
      const rows = () => [...document.querySelectorAll("[data-alpha-messages-threads] ul > li")];
      const older = page.getByRole("button", { name: "Older conversations", exact: true });
      const olderId = () => suiteOffer()?.controls.find(({ label }) => label === "Older conversations")?.id ?? "";
      const labels = () => suiteOffer()?.controls.map(({ label }) => label);
      await expect.element(older).toBeVisible();
      await expect.poll(labels).toEqual(["Search messages", "New message", "All", "Unread", "Older conversations"]);
      const stale = olderId();
      expect(stale).not.toBe("");
      await page.getByRole("button", { name: "Search messages", exact: true }).click();
      await expect.element(page.getByRole("searchbox", { name: "Search conversations", exact: true })).toBeVisible();
      await page.getByRole("button", { name: "Back to messages", exact: true }).click();
      await expect.element(older).toBeVisible();
      expect(suiteBridge()?.perform(stale)).toBe("refused");
      const [initial] = rows();
      expect(rows()).toHaveLength(1);
      const requested = Promise.withResolvers<void>();
      const pageReady = Promise.withResolvers<void>();
      messages.telephony.beforeThreadPage = (cursor) => {
        if (cursor === undefined) return undefined;
        requested.resolve();
        return pageReady.promise;
      };
      const read = olderId();
      try {
        expect(suiteBridge()?.perform(read)).toBe("pending");
        await requested.promise;
        expect(suiteBridge()?.status(read)).toBe("pending");
        expect(rows()).toEqual([initial]);
      } finally {
        delete messages.telephony.beforeThreadPage;
        pageReady.resolve();
      }
      await expectSecondPageAppended(read, rows, initial);
      expect(suiteBridge()?.perform(read)).toBe("refused");
      const prefix = rows();
      await actThin("Older conversations");
      expect(rows()).toHaveLength(3);
      expect(rows().slice(0, prefix.length)).toEqual(prefix);
      await expect.element(older).not.toBeInTheDocument();
      expect(labels()).toEqual(["Search messages", "New message", "All", "Unread"]);
      for (const privateWord of ["Maya", "Private older reply", "Another older reply", "+14155550123"]) {
        expect(JSON.stringify(suiteOffer())).not.toContain(privateWord);
      }
      const filters = () => suiteOffer()?.controls.filter(({ role }) => role === "toggle");
      expect(filters()).toEqual([{ role: "toggle", label: "All" }, { role: "toggle", label: "Unread", id: expect.any(String) as unknown }]);
      const unread = await actThin("Unread");
      expect(rows()).toHaveLength(1);
      expect(suiteBridge()?.perform(unread)).toBe("refused");
      expect(filters()).toEqual([{ role: "toggle", label: "All", id: expect.any(String) as unknown }, { role: "toggle", label: "Unread" }]);
      expect(olderId()).toBe("");
      await actThin("All");
      await expect.element(older).toBeVisible();
      expect(olderId()).not.toBe("");
      expect([JSON.stringify(messages.telephony.texts), messages.telephony.sent]).toEqual([before, []]);
    } finally {
      await close();
    }
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Retries suite Messages reads (spec/app/messages/index.md, "Story: See my conversations")', async () => {
    const messages = { ...scene(), phone: true, image: true };
    messages.telephony.texts.push({ id: 2, thread: 2, address: "+14155550122", box: "inbox", date: messages.now, body: "Meet me at five", read: true });
    const unavailable = () => Promise.reject(new Error("Synthetic conversation read unavailable"));
    messages.telephony.beforeThreadPage = unavailable;
    const unchangedMessages = JSON.stringify(messages.telephony.texts);
    const { alpha, close } = await openOver(fakeWorld(messages), only("view:Messages", "notice"), {
      world: messages, surface: { mode: "app", view: "Messages" },
    });
    try {
      const actionId = (name: "Retry" | "All" | "Unread") => suiteOffer()?.controls.find(({ label }) => label === name)?.id ?? "";
      const maya = page.getByRole("button", { name: "Maya Chen", exact: true });
      const ben = page.getByRole("button", { name: "Ben Ortiz", exact: true });
      const failure = page.getByText("Couldn’t load conversations", { exact: true });
      const readFrom = async (name: Parameters<typeof actionId>[0]) => {
        await expect.element(page.getByRole("button", { name, exact: true })).toBeEnabled();
        await expect.poll(() => actionId(name)).not.toBe("");
        const handle = actionId(name);
        const reading = Promise.withResolvers<void>();
        const finish = Promise.withResolvers<void>();
        messages.telephony.beforeThreadPage = () => { reading.resolve(); return finish.promise; };
        try {
          expect(suiteBridge()?.perform(handle)).toBe("pending");
          await reading.promise;
          expect(suiteBridge()?.status(handle)).toBe("pending");
        } finally {
          delete messages.telephony.beforeThreadPage;
          finish.resolve();
        }
        await expect.poll(() => suiteBridge()?.status(handle)).toBe("applied");
        expect(suiteBridge()?.perform(handle)).toBe("refused");
        await expect.element(failure).not.toBeInTheDocument();
      };
      await expect.element(failure).toBeVisible();
      expect(suiteOffer()?.controls.filter(({ role }) => role === "toggle")).toEqual([]);
      await readFrom("Retry");
      await expect.element(maya).toBeVisible();
      await expect.element(ben).toBeVisible();
      messages.telephony.beforeThreadPage = unavailable;
      const failedFilter = actionId("Unread");
      expect(suiteBridge()?.perform(failedFilter)).toBe("pending");
      await expect.element(failure).toBeVisible();
      await expect.poll(() => suiteBridge()?.status(failedFilter), { timeout: 6_000 }).toBe("uncertain");
      expect(suiteOffer()?.controls.filter(({ role }) => role === "toggle")).toEqual([]);
      await readFrom("Retry");
      await expect.element(maya).toBeVisible();
      await expect.element(ben).not.toBeInTheDocument();
      await actThin("All");
      await expect.element(ben).toBeVisible();
      await actThin("Search messages");
      const query = page.getByRole("searchbox", { name: "Search conversations", exact: true });
      // spec/app/messages/index.md, "The search field opens over the list, and Back closes it with what it typed"
      const openSearch = page.getByRole("button", { name: "Search messages", exact: true });
      const closeId = () => suiteOffer()?.controls.find(({ label }) => label === "Close search")?.id ?? "";
      await expect.element(query).toHaveValue("");
      let extraReads = 0;
      messages.telephony.beforeThreadPage = () => { extraReads += 1; return undefined; };
      const closed = await actThin("Close search");
      await expect.element(query).not.toBeInTheDocument();
      expect(suiteOffer()?.layer).toBe("messages-list");
      await expect.element(ben).toBeVisible();
      await openSearch.click();
      await expect.element(query).toHaveValue("");
      expect(suiteBridge()?.perform(closed)).toBe("refused");
      const abandoned = closeId();
      expect(abandoned).not.toBe("");
      await page.getByRole("button", { name: "Back to messages", exact: true }).click();
      await openSearch.click();
      await expect.element(query).toHaveValue("");
      expect(suiteBridge()?.perform(abandoned)).toBe("refused");
      await later(alpha, typingPause);
      expect(extraReads).toBe(0);
      const beforeTyping = closeId();
      expect(beforeTyping).not.toBe("");
      messages.telephony.beforeThreadPage = unavailable;
      await query.fill("prior private query");
      expect(suiteBridge()?.perform(beforeTyping)).toBe("refused");
      await expect.element(query).toHaveValue("prior private query");
      await later(alpha, typingPause);
      await expect.element(failure).toBeVisible();
      expect(closeId()).toBe("");
      const stale = actionId("Retry");
      expect(stale).not.toBe("");
      await query.fill("five");
      await later(alpha, typingPause);
      await expect.element(failure).toBeVisible();
      expect(suiteBridge()?.perform(stale)).toBe("refused");
      const field = query.element();
      const search = suiteOffer();
      expect(search?.layer).toBe("messages-search");
      expect(JSON.stringify(search)).not.toMatch(/five|Maya|prior private query/u);
      await readFrom("Retry");
      expect(query.element()).toBe(field);
      await expect.element(query).toHaveValue("five");
      await expect.element(maya).toBeVisible();
      await expect.element(ben).toBeVisible();
      const oldFilter = actionId("Unread");
      expect(oldFilter).not.toBe("");
      await query.fill("another private query");
      await later(alpha, typingPause);
      await expect.element(page.getByText("No matches", { exact: true })).toBeVisible();
      await query.fill("five");
      await later(alpha, typingPause);
      await expect.element(ben).toBeVisible();
      expect(suiteBridge()?.perform(oldFilter)).toBe("refused");
      await readFrom("Unread");
      await expect.element(maya).toBeVisible();
      await expect.element(ben).not.toBeInTheDocument();
      expect(JSON.stringify(suiteBridge()?.read())).not.toMatch(/five|Maya|Ben|415555|another private query/u);
      await readFrom("All");
      await expect.element(ben).toBeVisible();
      expect(query.element()).toBe(field);
      await expect.element(query).toHaveValue("five");
      expect([JSON.stringify(messages.telephony.texts), messages.telephony.sent]).toEqual([unchangedMessages, []]);
    } finally {
      delete messages.telephony.beforeThreadPage;
      await close();
    }
  }, 30_000);

  it('Pages contacts in suite New message (spec/app/messages/index.md, "Story: Start a new message")', async () => {
    const messages = { ...scene(), phone: true, image: true };
    messages.telephony.contactPageLimit = 1;
    const world = fakeWorld(messages, { nativePlugins: { AlphaImportedMessagesDraft: () => ({ presence: () => Promise.resolve({ status: "absent" }) }) } });
    const { alpha, close } = await openOver(world, only("view:Messages", "notice"), { world: messages, surface: { mode: "app", view: "Messages" } });
    try {
      await expect.poll(() => suiteOffer()?.controls.some(({ label }) => label === "New message")).toBe(true);
      await actThin("New message");
      const to = page.getByRole("textbox", { name: "To", exact: true });
      const more = page.getByRole("button", { name: "More contacts", exact: true });
      const rows = () => [...document.querySelectorAll("[data-alpha-messages-contact-picker] > li")];
      const moreId = () => suiteOffer()?.controls.find(({ label }) => label === "More contacts")?.id ?? "";
      await expect.element(to).toHaveValue("");
      await expect.element(more).toBeVisible();
      await expect.poll(moreId).not.toBe("");
      expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Back", "To", "More contacts", "Message"]);
      const stale = moreId();
      await to.fill("Ben");
      await later(alpha, typingPause);
      await expect.element(page.getByRole("button", { name: "Ben Ortiz", exact: true })).toBeVisible();
      await expect.element(more).not.toBeInTheDocument();
      await to.fill("");
      await later(alpha, typingPause);
      await expect.element(more).toBeVisible();
      expect(suiteBridge()?.perform(stale)).toBe("refused");
      const [initial] = rows();
      expect(rows()).toHaveLength(1);
      const slot = "sms-draft:v2:new";
      const before = messages.secrets.get(slot);
      const beforeContacts = JSON.stringify(messages.telephony.people);
      const requested = Promise.withResolvers<readonly [string, string]>();
      const accepted = Promise.withResolvers<void>();
      messages.telephony.readContacts = async (query, cursor) => {
        if (cursor === undefined) return;
        requested.resolve([query, cursor]);
        await accepted.promise;
      };
      const read = moreId();
      try {
        expect(suiteBridge()?.perform(read)).toBe("pending");
        expect(await requested.promise).toEqual(["", expect.any(String) as unknown]);
        expect(suiteBridge()?.status(read)).toBe("pending");
        expect(rows()).toEqual([initial]);
      } finally {
        delete messages.telephony.readContacts;
        accepted.resolve();
      }
      await expectSecondPageAppended(read, rows, initial);
      await expect.element(more).not.toBeInTheDocument();
      await expect.element(to).toHaveValue("");
      expect(suiteBridge()?.perform(read)).toBe("refused");
      expect(JSON.stringify(suiteOffer())).not.toMatch(/Maya|Ben|41555501|Send/u);
      expect([messages.secrets.get(slot), messages.telephony.contacts, JSON.stringify(messages.telephony.people), messages.telephony.sent])
        .toEqual([before, true, beforeContacts, []]);
    } finally {
      await close();
    }
  }, 30_000);

  it('Saves a reviewed New message body (spec/app/messages/index.md, "Story: Start a new message")', async () => {
    const messages = { ...scene(), phone: true, image: true };
    messages.telephony.sms = "denied";
    messages.telephony.callStateKnown = false;
    const reads: unknown[] = [];
    const world = fakeWorld(messages, { nativePlugins: { AlphaImportedMessagesDraft: () => ({
      presence: (options: unknown) => { reads.push(options); return Promise.resolve({ status: "absent" }); },
    }) } });
    const { alpha, close } = await openOver(world, only("view:Messages", "notice"), { world: messages, surface: { mode: "app", view: "Messages" } });
    try {
      const opening = page.getByRole("button", { name: "New message", exact: true });
      const to = page.getByRole("textbox", { name: "To", exact: true });
      const body = page.getByRole("textbox", { name: "Message", exact: true });
      const bodyId = () => suiteOffer()?.controls.find(({ role, label }) => role === "field" && label === "Message")?.id ?? "";
      const leaveDraft = async () => {
        await actThin("Back");
        if (document.querySelector("[data-alpha-messages-draft-visit]") !== null) await actThin("Back");
        await expect.element(to).not.toBeInTheDocument();
      };
      await expect.element(opening).toBeEnabled();
      await actThin("New message");
      await expect.element(body).toHaveValue("");
      await expect.element(to).toHaveValue("");
      expect(reads).toEqual([{ threadId: null }]);
      await until(alpha, alpha.runtime, Phone, (state) => state.telecom === "CallUnknown");
      await expect.poll(bodyId).not.toBe("");
      expect(suiteOffer()?.controls.find(({ label }) => label === "Message")).toMatchObject({ role: "field", consequence: "destructive" });
      const stale = bodyId();
      const typed = "4155550139";
      const slot = "sms-draft:v2:new";
      const before = messages.secrets.get(slot);
      await to.fill(typed);
      expect(suiteBridge()?.perform(stale, "Unwanted changes", true)).toBe("refused");
      await expect.element(to).toHaveValue(typed);
      await expect.element(body).toHaveValue("");
      expect(messages.secrets.get(slot)).toBe(before);
      await to.fill("");
      await expect.poll(bodyId).not.toBe("");
      const earlierBlank = bodyId();
      await to.fill(typed);
      await to.fill("");
      await expect.element(to).toHaveValue("");
      expect(suiteBridge()?.perform(earlierBlank, "Another unwanted change", true)).toBe("refused");
      expect(messages.secrets.get(slot)).toBe(before);
      await leaveDraft();
      await actThin("New message");
      await expect.element(to).toHaveValue("");
      await expect.element(body).toHaveValue("");
      const beforeCall = bodyId();
      expect(beforeCall).not.toBe("");
      messages.telephony.callStateKnown = true;
      messages.telephony.emergency = true;
      messages.telephony.live = [{ id: "draft-call-fixture", state: "active", connectedAt: messages.now }];
      messages.telephony.report();
      await until(alpha, alpha.runtime, Phone, (state) => state.telecom === "MaybeEmergencyCall");
      expect(suiteBridge()?.perform(beforeCall, "Do not write while a call is live", true)).toBe("refused");
      expect(bodyId()).toBe("");
      expect(messages.secrets.get(slot)).toBe(before);
      messages.telephony.live = [];
      messages.telephony.callStateKnown = false;
      messages.telephony.report();
      await until(alpha, alpha.runtime, Phone, (state) => state.telecom === "CallUnknown");
      await expect.element(body).toHaveValue("");
      const field = body.element();
      const focus = document.activeElement;
      const saveReady = Promise.withResolvers<void>();
      const saving = Promise.withResolvers<void>();
      let writes = 0;
      messages.platform.secureExchange = (key) => {
        if (key !== slot) return undefined;
        writes += 1;
        saving.resolve();
        return saveReady.promise;
      };
      await expect.poll(bodyId).not.toBe("");
      const reviewed = bodyId();
      const written = "This will stay in my unaddressed draft";
      try {
        expect(suiteBridge()?.perform(reviewed, written)).toBe("refused");
        expect(suiteBridge()?.perform(reviewed, written, true)).toBe("pending");
        await saving.promise;
        expect([writes, messages.secrets.get(slot), suiteBridge()?.status(reviewed)]).toEqual([1, before, "pending"]);
        expect(document.activeElement).toBe(focus);
        await expect.element(to).toHaveValue("");
      } finally {
        delete messages.platform.secureExchange;
        saveReady.resolve();
      }
      await expect.poll(() => suiteBridge()?.status(reviewed)).toBe("applied");
      await expect.element(body).toHaveValue(written);
      expect(body.element()).toBe(field);
      expect(document.activeElement).toBe(focus);
      const kept = messages.secrets.get(slot);
      if (kept === undefined) throw new Error("Expected the encrypted New draft to have a kept revision");
      expect(parseNestedJson(kept)).toMatchObject({ source: { kind: "new" }, revision: 1, recipients: "", body: written, pictures: [] });
      expect(suiteBridge()?.perform(reviewed, written, true)).toBe("refused");
      expect(JSON.stringify(suiteOffer())).not.toMatch(/unaddressed draft|4155550139|Send/u);
      expect(bodyId()).toBe("");
      await leaveDraft();
      await actThin("New message");
      await expect.element(body).toHaveValue(written);
      await expect.element(to).toHaveValue("");
      expect([messages.secrets.get(slot), messages.telephony.sms, messages.telephony.sent]).toEqual([kept, "denied", []]);
    } finally {
      await close();
    }
  }, 30_000);

  // spec/app/phone/index.md, "Story: Type a number"; spec/app/messages/index.md, "The search field opens over the list, and Back closes it with what it typed"
  // spec/app/messages/composer.md, "Story: Keep my draft"; spec/app/messages/index.md, "The filter chip starts a new list at once, the search once typing pauses, and Retry reads it again"
  it('Drives suite Phone and Messages drafts (spec/app/messages/index.md, "Story: Start a new message")', async () => {
    await page.viewport(390, 844);
    const phone = { ...scene(), phone: true, image: true };
    phone.telephony.callStateKnown = false;
    phone.telephony.voicemails = [];
    const phoneView = await openOver(fakeWorld(phone), only("view:Phone", "notice"), { world: phone, surface: { mode: "app", view: "Phone" } });
    const keypad = page.getByRole("tab", { name: "Keypad", exact: true });
    const phoneNumber = page.getByRole("textbox", { name: "Phone number", exact: true });
    const zero = page.getByRole("button", { name: "0", exact: true });
    const erase = page.getByRole("button", { name: "Delete digit", exact: true });
    await expect.element(keypad).toBeVisible();
    await actThin("Keypad");
    await expect.element(keypad).toHaveAttribute("aria-selected", "true");
    await expect.element(phoneNumber).toHaveValue("");
    await until(phoneView.alpha, phoneView.alpha.runtime, Phone, (state) => state.telecom === "CallUnknown");
    const phoneTabs = suiteOffer();
    expect(phoneTabs?.layer).toBe("phone-tabs");
    expect(phoneTabs?.controls.map(({ label, role }) => [label, role])).toEqual([["Recents", "tab"], ["Keypad", "tab"]]);
    expectSelectedTab(phoneTabs, "Keypad");

    phone.telephony.callStateKnown = true;
    phone.telephony.report();
    await until(phoneView.alpha, phoneView.alpha.runtime, Phone, (state) => state.voicemail && state.telecom === "NoCall");
    await expect.element(zero).toBeEnabled();
    const keypadOffer = suiteOffer();
    expect(keypadOffer?.controls.find(({ label }) => label === "0")?.id).toBeTypeOf("string");
    expect(keypadOffer?.layer).toBe("phone-keypad");
    expectSelectedTab(keypadOffer, "Keypad");
    expect(keypadOffer?.controls.map(({ label }) => label)).toEqual(["Recents", "Keypad", "Voicemail", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0"]);
    await actThin("0");
    await expect.element(phoneNumber).toHaveValue("0");
    await actThin("5");
    await expect.element(phoneNumber).toHaveValue("05");
    await actThin("Delete digit");
    await expect.element(phoneNumber).toHaveValue("0");
    await actThin("Delete digit");
    await expect.element(phoneNumber).toHaveValue("");
    await expect.element(erase).not.toBeInTheDocument();

    const mayaNumber = "+14155550100";
    const benNumber = "+14155550122";
    await phoneNumber.fill(mayaNumber);
    await expect.element(page.getByRole("button", { name: "Call Maya Chen", exact: true })).toBeVisible();
    const ownedKeys = suiteOffer();
    expect(ownedKeys?.controls.map(({ label }) => label)).toEqual(["Recents", "Keypad", "Voicemail", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "Delete digit"]);
    for (const secret of [mayaNumber, "Maya Chen", "Phone number", "Call"]) expect(JSON.stringify(ownedKeys)).not.toContain(secret);
    const replaced = ownedKeys?.controls.find(({ label }) => label === "5")?.id;
    expect(replaced).toBeTypeOf("string");
    await phoneNumber.fill(benNumber);
    await expect.element(page.getByRole("button", { name: "Call Ben Ortiz", exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(replaced ?? "")).toBe("refused");
    await expect.element(phoneNumber).toHaveValue(benNumber);

    // spec/app/phone/index.md, "The Voicemail tab is offered only while the carrier's visual voicemail is ready"
    const oldVoicemail = suiteOffer()?.controls.find(({ label, role }) => label === "Voicemail" && role === "tab")?.id;
    expect(oldVoicemail).toBeTypeOf("string");
    await phoneNumber.fill(mayaNumber);
    await phoneNumber.fill(benNumber);
    await expect.element(page.getByRole("button", { name: "Call Ben Ortiz", exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(oldVoicemail ?? "")).toBe("refused");
    await expect.element(keypad).toHaveAttribute("aria-selected", "true");
    const entered = await actThin("Voicemail");
    await expect.element(page.getByText("No voicemails", { exact: true })).toBeVisible();
    await actThin("Keypad");
    await expect.element(phoneNumber).toHaveValue(benNumber);
    expect(suiteBridge()?.perform(entered)).toBe("refused");
    expect([phone.telephony.dialed, phone.telephony.placed, phone.telephony.voicemailHeardWrites]).toEqual([[], [], []]);

    const beforeCall = suiteOffer()?.controls.find(({ label }) => label === "6")?.id;
    expect(beforeCall).toBeTypeOf("string");
    phone.telephony.live = [{ id: "call-fixture", state: "active", connectedAt: phone.now }];
    phone.telephony.report();
    await until(phoneView.alpha, phoneView.alpha.runtime, Phone, (state) => state.telecom === "OrdinaryCall");
    expect(suiteBridge()?.perform(beforeCall ?? "")).toBe("refused");
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Recents", "Keypad"]);
    await expect.element(phoneNumber).toHaveValue(benNumber);
    expect(phone.telephony.live).toEqual([{ id: "call-fixture", state: "active", connectedAt: phone.now }]);
    phone.telephony.emergency = true;
    phone.telephony.report();
    await until(phoneView.alpha, phoneView.alpha.runtime, Phone, (state) => state.telecom === "MaybeEmergencyCall");
    expect(suiteOffer()?.controls.some(({ role }) => role === "button") ?? false).toBe(false);
    expect(suiteOffer()?.controls.some(({ label }) => label === "Voicemail") ?? false).toBe(false);
    phone.telephony.emergency = false;
    phone.telephony.live = [];
    phone.telephony.report();
    await until(phoneView.alpha, phoneView.alpha.runtime, Phone, (state) => state.telecom === "NoCall");
    await actThin("Recents");
    await expect.element(page.getByRole("tab", { name: "Recents", exact: true })).toHaveAttribute("aria-selected", "true");
    expect([phone.telephony.dialed, phone.telephony.placed]).toEqual([[], []]);
    await phoneView.close();

    const messages = { ...scene(), phone: true, image: true };
    let importedDraftStatus: "absent" | "present" | "unavailable" | "refused" | "malformed" = "absent";
    let heldImported: Promise<void> | undefined;
    const importedDraftProbes: unknown[] = [];
    const { alpha, close } = await openOver(fakeWorld(messages, { nativePlugins: {
      AlphaImportedMessagesDraft: () => ({
        async presence(options: unknown) {
          importedDraftProbes.push(options);
          await heldImported;
          if (importedDraftStatus === "refused") throw new Error("Core did not establish imported draft absence");
          if (importedDraftStatus === "malformed") return { status: "absent", value: "Unexpected imported contents" };
          return { status: importedDraftStatus };
        },
      }),
    } }), only("view:Messages", "notice"), { world: messages, surface: { mode: "app", view: "Messages" } });
    await expect.element(page.getByRole("button", { name: "Search messages", exact: true })).toBeEnabled();
    expect(JSON.stringify(suiteOffer())).not.toContain("See you at five");
    await actThin("Search messages");
    const query = page.getByRole("searchbox", { name: "Search conversations", exact: true });
    await expect.element(query).toBeVisible();
    await actThin("Search conversations", "unmatched private query");
    await expect.element(query).toHaveValue("unmatched private query");
    await later(alpha, typingPause);
    await expect.element(page.getByText("No matches", { exact: true })).toBeVisible();
    expect(JSON.stringify(suiteOffer())).not.toContain("unmatched private query");
    await actThin("Unread");
    await expect.element(query).toHaveValue("unmatched private query");
    await expect.element(page.getByText("No matches", { exact: true })).toBeVisible();
    await actThin("All");
    const clearSearch = page.getByRole("button", { name: "Clear search", exact: true });
    await expect.element(clearSearch).toBeVisible();
    const clearId = () => suiteOffer()?.controls.find(({ label }) => label === "Clear search")?.id ?? "";
    await expect.poll(clearId).not.toBe("");
    const oldClear = clearId();
    const latePage = Promise.withResolvers<void>();
    const lateRequested = Promise.withResolvers<void>();
    const clearPage = Promise.withResolvers<void>();
    const clearRequested = Promise.withResolvers<void>();
    let holdingTypedPage = false;
    const unchangedMessages = JSON.stringify(messages.telephony.texts);
    messages.telephony.beforeThreadPage = () => {
      if (holdingTypedPage) return undefined;
      holdingTypedPage = true;
      lateRequested.resolve();
      return latePage.promise;
    };
    try {
      await query.fill("previous private query");
      expect(suiteBridge()?.perform(oldClear)).toBe("refused");
      await later(alpha, typingPause);
      await lateRequested.promise;
      await query.fill("current private query");
      await later(alpha, typingPause);
      await expect.poll(clearId).not.toBe("");
      const field = query.element();
      const clearing = suiteOffer();
      expect(JSON.stringify(clearing)).not.toContain("current private query");
      const freshClear = clearing?.controls.find(({ label }) => label === "Clear search")?.id ?? "";
      messages.telephony.beforeThreadPage = () => { clearRequested.resolve(); return clearPage.promise; };
      expect(suiteBridge()?.perform(freshClear)).toBe("pending");
      await clearRequested.promise;
      await expect.element(query).toHaveValue("");
      expect(query.element()).toBe(field);
      expect(suiteBridge()?.status(freshClear)).toBe("pending");
      delete messages.telephony.beforeThreadPage;
      clearPage.resolve();
      await expect.poll(() => suiteBridge()?.status(freshClear)).toBe("applied");
      latePage.resolve();
      await later(alpha, typingPause);
      await expect.element(page.getByRole("button", { name: "Maya Chen", exact: true })).toBeVisible();
      await expect.element(query).toHaveValue("");
      expect(clearId()).toBe("");
      expect(JSON.stringify(messages.telephony.texts)).toBe(unchangedMessages);
    } finally {
      delete messages.telephony.beforeThreadPage;
      clearPage.resolve();
      latePage.resolve();
    }
    await actThin("Back to messages");
    await expect.element(query).not.toBeInTheDocument();
    const opening = page.getByRole("button", { name: "New message", exact: true });
    await expect.element(opening).toBeEnabled();
    const threads = () => [...document.querySelectorAll("[data-alpha-messages-threads] ul button")].map((row) => row.getAttribute("aria-label"));
    await expect.poll(() => threads().length).toBeGreaterThan(0);
    const original = threads();
    const to = page.getByRole("textbox", { name: "To", exact: true });
    await opening.click();
    await expect.element(to).toHaveValue("");
    expect(importedDraftProbes).toEqual([{ threadId: null }]);
    await actThin("Back");
    await expect.element(to).not.toBeInTheDocument();
    const failedDraft = page.getByText("Couldn’t open draft", { exact: true });
    const newSlot = "sms-draft:v2:new";
    const knownDraftAbsence = messages.secrets.get(newSlot);
    for (const state of ["present", "unavailable", "refused", "malformed"] as const) {
      const probes = importedDraftProbes.length;
      importedDraftStatus = state;
      await opening.click();
      await expect.poll(() => importedDraftProbes.length).toBe(probes + 1);
      await expect.element(failedDraft).toBeVisible();
      await expect.element(to).not.toBeInTheDocument();
      expect(messages.secrets.get(newSlot)).toBe(knownDraftAbsence);
    }
    importedDraftStatus = "absent";
    const draftRead = Promise.withResolvers<void>();
    heldImported = draftRead.promise;
    const probesBeforeOpening = importedDraftProbes.length;
    const newOffer = () => suiteOffer()?.controls.find(({ label }) => label === "New message")?.id;
    await expect.poll(newOffer).toBeDefined();
    const newDraftId = newOffer() ?? "";
    expect(suiteBridge()?.perform(newDraftId)).toBe("pending");
    const pressedAt = performance.now();
    try {
      await expect.poll(() => importedDraftProbes.length).toBe(probesBeforeOpening + 1);
      await expect.poll(() => performance.now() - pressedAt, { timeout: 3_000 }).toBeGreaterThan(1_300);
      expect(suiteBridge()?.status(newDraftId)).toBe("pending");
      await expect.element(to).not.toBeInTheDocument();
    } finally {
      heldImported = undefined;
      draftRead.resolve();
    }
    await expect.poll(() => suiteBridge()?.status(newDraftId)).toBe("applied");
    await expect.element(to).toHaveValue("");
    expect(importedDraftProbes).toHaveLength(probesBeforeOpening + 1);
    const rejected = suiteOffer()?.controls.find(({ label }) => label === "To")?.id ?? "";
    expect(rejected).not.toBe("");
    expect(suiteBridge()?.perform(rejected, "4155550139,4155550140")).toBe("refused");
    await expect.element(to).toHaveValue("");
    const typed = "4155550139";
    await actThin("To", typed);
    await expect.element(to).toHaveValue(typed);
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Back", "To"]);
    expect(JSON.stringify(suiteOffer())).not.toContain(typed);
    expect(to.element().parentElement?.querySelectorAll("button")).toHaveLength(0);

    const stale = suiteOffer()?.controls.find(({ label }) => label === "To")?.id ?? "";
    expect(stale).not.toBe("");
    await to.fill("4155550118");
    expect(suiteBridge()?.perform(stale, typed)).toBe("refused");
    await expect.element(to).toHaveValue("4155550118");
    await actThin("Back");
    await expect.element(to).toHaveValue("4155550118");
    expect(suiteOffer()?.layer).toBe("messages-new");
    await actThin("Back");
    await expect.element(to).not.toBeInTheDocument();
    expect(threads()).toEqual(original);
    await actThin("New message");
    await expect.element(to).toHaveValue("");
    expect(suiteBridge()?.perform(stale, typed)).toBe("refused");
    await actThin("Back");

    const maya = page.getByRole("button", { name: "Maya Chen", exact: true });
    const sourceText = messages.telephony.texts.find(({ address }) => address === "+14155550100");
    if (!sourceText) throw new Error("Expected the Messages fixture's conversation");
    await maya.click();
    const reply = page.getByRole("textbox", { name: "Text Maya", exact: true });
    await expect.element(reply).toHaveValue("");
    expect(importedDraftProbes.at(-1)).toEqual({ threadId: `thread:${sourceText.thread}` });
    await expect.poll(() => suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Back", "Message attachments", "Message"]);
    expect(suiteOffer()?.layer).toBe("messages-conversation");
    // spec/app/messages/composer.md, "Story: Let Alpha suggest a draft"
    const originalReply = reply.element();
    const beforePicker = JSON.stringify(messages.telephony.texts);
    const attachReply = page.getByRole("button", { name: "Message attachments", exact: true });
    const closeReplyPicker = page.getByRole("button", { name: "Close message attachments", exact: true });
    await actThin("Message attachments");
    await expect.element(page.getByRole("menuitem", { name: "Camera", exact: true })).toBeVisible();
    const replyPicker = suiteBridge()?.read();
    expect(replyPicker?.offer).toMatchObject({ layer: "messages-attachments", controls: [
      { role: "button", label: "Close message attachments", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(replyPicker)).not.toMatch(/Maya|See you at five|Camera|Add media|Send|4155550100/u);
    const previousPicker = replyPicker?.offer?.controls[0]?.id ?? "";
    await closeReplyPicker.click();
    await expect.element(closeReplyPicker).not.toBeInTheDocument();
    await attachReply.click();
    await expect.element(closeReplyPicker).toBeEnabled();
    expect(suiteBridge()?.perform(previousPicker)).toBe("refused");
    await actThin("Close message attachments");
    await expect.element(closeReplyPicker).not.toBeInTheDocument();
    expect(reply.element()).toBe(originalReply);
    await expect.element(reply).toHaveValue("");
    expect(JSON.stringify(messages.telephony.texts)).toBe(beforePicker);
    const replyId = () => suiteOffer()?.controls.find(({ label, role }) => label === "Message" && role === "field")?.id ?? "";
    expect(suiteOffer()?.controls.find(({ label }) => label === "Message")).toMatchObject({ consequence: "destructive" });
    const fromEmpty = suiteOffer()?.controls[0]?.id ?? "";
    expect(fromEmpty).not.toBe("");
    for (const privateWord of ["Maya", "See you at five", "Text Maya", "Send"]) {
      expect(JSON.stringify(suiteOffer())).not.toContain(privateWord);
    }
    const ownerEditRetires = replyId();
    expect(ownerEditRetires).not.toBe("");
    await reply.fill("Synthetic reply draft");
    await expect.element(reply).toHaveValue("Synthetic reply draft");
    expect(suiteBridge()?.perform(ownerEditRetires, "Unexpected replacement", true)).toBe("refused");
    expect(suiteBridge()?.perform(fromEmpty)).toBe("refused");
    const conversationBack = () => suiteOffer()?.controls.find(({ label, role }) => label === "Back" && role === "button")?.id ?? "";
    await expect.poll(conversationBack).not.toBe("");
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Back"]);
    await attachReply.click();
    await expect.element(closeReplyPicker).toBeEnabled();
    expect(suiteOffer()).toBeUndefined();
    await closeReplyPicker.click();
    await expect.element(closeReplyPicker).not.toBeInTheDocument();
    await expect.element(reply).toHaveValue("Synthetic reply draft");
    await reply.fill("");
    await expect.element(reply).toHaveValue("");
    await expect.poll(replyId).not.toBe("");
    const staleVisit = replyId();
    const ownerBack = page.getByRole("button", { name: "Back", exact: true });
    await ownerBack.click();
    await expect.element(maya).toBeVisible();
    await maya.click();
    await expect.element(reply).toHaveValue("");
    expect(suiteBridge()?.perform(staleVisit, "Unexpected reply after reopening", true)).toBe("refused");
    await expect.poll(replyId).not.toBe("");

    const written = "Keep this reply on my phone";
    const replySlot = `sms-draft:v2:thread:${sourceText.thread}`;
    const rawBefore = messages.secrets.get(replySlot);
    if (rawBefore === undefined) throw new Error("The owner-cleared reply must already have a saved revision");
    const before: unknown = parseNestedJson(rawBefore);
    if (typeof before !== "object" || before === null || !("revision" in before) || typeof before.revision !== "number") {
      throw new Error("The earlier reply lacks its stored revision");
    }
    const releaseSave = Promise.withResolvers<void>();
    let saves = 0;
    messages.platform.secureExchange = (slot) => {
      if (slot !== replySlot) return undefined;
      saves += 1;
      return releaseSave.promise;
    };
    const reviewedReply = replyId();
    try {
      expect(suiteBridge()?.perform(reviewedReply, written)).toBe("refused");
      expect(suiteBridge()?.perform(reviewedReply, written, true)).toBe("pending");
      await expect.poll(() => saves).toBe(1);
      expect([messages.secrets.get(replySlot), suiteBridge()?.status(reviewedReply)]).toEqual([rawBefore, "pending"]);
    } finally {
      delete messages.platform.secureExchange;
      releaseSave.resolve();
    }
    await expect.poll(() => suiteBridge()?.status(reviewedReply)).toBe("applied");
    await expect.element(reply).toHaveValue(written);
    const rawAfter = messages.secrets.get(replySlot);
    if (rawAfter === undefined) throw new Error("The reviewed reply was not saved");
    expect(parseNestedJson(rawAfter)).toMatchObject({ revision: before.revision + 1, body: written, author: "OwnerWrote", pictures: [],
      source: { kind: "thread", thread: `thread:${sourceText.thread}` } });
    await expect.poll(conversationBack).not.toBe("");
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Back"]);
    expect(JSON.stringify(suiteOffer())).not.toContain(written);
    expect(suiteBridge()?.perform(reviewedReply, written, true)).toBe("refused");
    const staleKeptBack = conversationBack();
    await ownerBack.click();
    await expect.element(maya).toBeVisible();
    await maya.click();
    await expect.element(reply).toHaveValue(written);
    expect(suiteBridge()?.perform(staleKeptBack)).toBe("refused");
    let unexpectedWrites = 0;
    messages.platform.secureExchange = (slot) => {
      if (slot === replySlot) unexpectedWrites += 1;
      return undefined;
    };
    try {
      await actThin("Back");
      await expect.element(reply).not.toBeInTheDocument();
      expect(threads()).toEqual(original);
      await maya.click();
      await expect.element(reply).toHaveValue(written);
      expect([messages.secrets.get(replySlot), unexpectedWrites]).toEqual([rawAfter, 0]);
    } finally {
      delete messages.platform.secureExchange;
    }
    await expect.poll(conversationBack).not.toBe("");
    const beforeOwnerChange = conversationBack();
    await reply.fill("");
    await expect.element(reply).toHaveValue("");
    expect(suiteBridge()?.perform(beforeOwnerChange)).toBe("refused");
    await actThin("Back");
    expect(threads()).toEqual(original);

    const verification = "Your verification code is 481920";
    messages.telephony.texts.push({ ...sourceText, id: 8310, date: messages.now, body: verification, box: "inbox" });
    messages.telephony.changed();
    await maya.click();
    await expect.element(page.getByText(verification, { exact: true })).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    expect(messages.telephony.sent).toEqual([]);
    await close();

    const unreadable = { ...scene(), phone: true, image: true };
    unreadable.telephony.sms = "denied";
    unreadable.telephony.contacts = false;
    await openOver(fakeWorld(unreadable), only("view:Messages", "notice"), { world: unreadable, surface: { mode: "app", view: "Messages" } });
    const smsAccess = page.getByRole("button", { name: "Allow SMS read access", exact: true });
    await expect.element(smsAccess).toBeVisible();
    await expect.poll(() => suiteOffer()?.controls.map(({ label }) => label)).toEqual(["New message"]);
    await actThin("New message");
    await expect.element(to).toHaveValue("");
    await expect.element(page.getByRole("textbox", { name: "Message", exact: true })).toBeVisible();
    await actThin("To", typed);
    await expect.element(to).toHaveValue(typed);
    const previousTo = suiteOffer()?.controls.find(({ label }) => label === "To")?.id ?? "";
    expect(previousTo).not.toBe("");
    expect(JSON.stringify(suiteOffer())).not.toContain(typed);
    await actThin("Back");
    await expect.element(to).toHaveValue(typed);
    await actThin("Back");
    await expect.element(smsAccess).toBeVisible();
    expect(suiteBridge()?.perform(previousTo, typed)).toBe("refused");
    expect(threads()).toEqual([]);
    expect([unreadable.telephony.sms, unreadable.telephony.contacts, unreadable.telephony.sent]).toEqual(["denied", false, []]);
  }, 30_000);

  // spec/app/contacts/index.md, "Closing the contact returns to the list"
  it('Returns from a Launcher Contacts card through Ask Alpha (spec/app/contacts/index.md, "Story: Look at one contact")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    holdHomeRole(world);
    world.telephony.contacts = true;
    const person = world.telephony.people.find(({ id }) => id === "7");
    if (!person || !person.notes || !person.phoneNumbers[0]) throw new Error("The fixture needs a contact with private details");
    const email = "owner-only-contact@example.test";
    person.emailAddresses.push({ address: email, type: "work" });
    const people = structuredClone(world.telephony.people);
    const review = textReview(world.notes.owner, "launcher-contact-back", { type: "screen_press", label: "Back to contacts" });
    world.telephony.textReview = review;
    const { alpha } = await open(world, only("home", "assistant", "notice", "view:Contacts"));
    await coverLifted(alpha);
    await setAskFirst(alpha, false);
    await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Contacts" })));
    const row = page.getByRole("button", { name: person.displayName, exact: true });
    await expect.element(row).toBeVisible();
    expect(await alpha.runtime.runPromise(showReviewedContact({ type: "contact_show", query: person.givenName }, () => Promise.resolve(true))))
      .toEqual({ kind: "applied", result: { kind: "contact-show", status: "shown" } });
    const filter = page.getByRole("button", { name: `Clear filter ${person.givenName}`, exact: true });
    await expect.element(filter).toBeVisible();
    const keptRow = row.element();
    const keptFilter = filter.element();
    const reads: string[] = [];
    world.telephony.readContacts = (query) => { reads.push(query); return Promise.resolve(); };
    await row.click();
    const back = page.getByRole("button", { name: "Back to contacts", exact: true });
    await expect.element(back).toBeEnabled();
    await expect.element(page.getByText(email, { exact: true })).toBeVisible();
    await page.getByRole("button", { name: "Delete contact", exact: true }).click();
    const deletion = page.getByRole("group", { name: "Delete contact", exact: true });
    await expect.element(deletion).toBeVisible();
    expect(seeScreen(document)?.controls).toEqual([]);
    await deletion.getByRole("button", { name: "Keep", exact: true }).click();
    await expect.element(deletion).not.toBeInTheDocument();
    const card = back.element().closest("[data-alpha-contact-detail]");
    await page.getByRole("button", { name: "Open Alpha", exact: true }).click();
    const ask = page.getByRole("region", { name: "Ask Alpha", exact: true });
    await ask.getByRole("textbox", { name: "Ask Alpha", exact: true }).fill("Press Back to contacts");
    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Returning to Contacts."];
    world.ask.nextActions = () => bindDirect(world, review);
    await ask.getByRole("button", { name: "Send", exact: true }).click();
    await expect.poll(() => world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "contacts", layer: "contacts-detail", text: "Contact details", controls: [
      { role: "button", label: "Back to contacts" },
    ] } });
    const screen = JSON.stringify(world.ask.metadata.at(-1));
    for (const value of [person.displayName, person.notes, person.phoneNumbers[0].number, email, "Edit contact", "Delete contact"]) expect(screen).not.toContain(value);
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "launcher-contact-back" })]);
    expect(card?.isConnected).toBe(false);
    await expect.element(filter).toBeVisible();
    await expect.element(row).toBeVisible();
    expect([row.element(), filter.element()]).toEqual([keptRow, keptFilter]);
    await expect.element(page.getByRole("button", { name: "Ben Ortiz", exact: true })).not.toBeInTheDocument();
    expect({ reads, people: world.telephony.people, placed: world.telephony.placed, dialed: world.telephony.dialed, sent: world.telephony.sent, editors: world.telephony.editors })
      .toEqual({ reads: [], people, placed: [], dialed: [], sent: [], editors: [] });
  }, 30_000);

  it('Waits for Core before opening standalone Contacts or the call stage (spec/app/shell/index.md, "Phone and Messages exist only on an Alpha image, and Contacts only where that image admits it")', async () => {
    const world = { ...scene(), phone: true, image: true };
    world.telephony.contacts = true;
    const device = plugins(world, services(world)).AlphaDevice;
    const first = Promise.withResolvers<{ admitted: boolean }>();
    const replacement = Promise.withResolvers<{ admitted: boolean }>();
    let reading = first;
    const imageProvisioning = vi.fn(() => reading.promise);
    const AlphaDevice: Faked = (emit, cleanup) => ({ ...device?.(emit, cleanup), imageProvisioning });
    const opened: string[] = [];
    const mounts = only("view:Contacts", "phone/stage").map((mount) => ({
      ...mount, heavy: true as const, load: () => { opened.push(mount.at); return mount.load(); },
    }));
    const opening = openOver(fakeWorld(world, { nativePlugins: { AlphaDevice } }), mounts, { world, surface: { mode: "app", view: "Contacts" } });
    try {
      await expect.element(page.getByRole("status", { name: "Loading Alpha" })).toBeVisible();
      await expect.poll(() => imageProvisioning.mock.calls.length).toBeGreaterThan(0);
      const initialReads = imageProvisioning.mock.calls.length;
      reading = replacement;
      window.dispatchEvent(new Event("alpha-image-provisioning"));
      await expect.poll(() => imageProvisioning.mock.calls.length).toBeGreaterThan(initialReads);
      first.resolve({ admitted: true });
      await expect.element(page.getByRole("status", { name: "Loading Alpha" })).toBeVisible();
      expect(suiteBridge()).toBeUndefined();
      expect(opened).toEqual([]);
    } finally {
      first.resolve({ admitted: false });
      replacement.resolve({ admitted: false });
      await opening;
    }
    await expect.poll(suiteOffer).toMatchObject({ view: "contacts", layer: "contacts-image-unavailable", controls: [] });
    expect(opened).toEqual([]);
    expect(world.telephony.contactPermissionRequests).toBe(0);
  }, 30_000);

  // spec/app/shell/index.md, "The phone says what it admits, and an app it no longer admits leaves the trail"
  it('Withholds new Contacts controls until the latest Core read admits them (spec/app/shell/index.md, "Story: Move between Home and the apps")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    world.telephony.contacts = true;
    const device = plugins(world, services(world)).AlphaDevice;
    const check = () => Promise.withResolvers<{ admitted: boolean }>();
    const earlier = check(), latest = check(), foreground = check(), silent = check();
    let next: ReturnType<typeof check> | undefined;
    let read: typeof next;
    const AlphaDevice: Faked = (emit, cleanup) => ({
      ...device?.(emit, cleanup),
      imageProvisioning: () => {
        read = next;
        return next?.promise ?? Promise.resolve({ admitted: true });
      },
    });
    const { alpha } = await openOver(fakeWorld(world, { nativePlugins: { AlphaDevice } }),
      only("view:Contacts", "notice"), { world, surface: { mode: "app", view: "Contacts" } });
    const open = () => suiteOffer()?.controls.find(({ label }) => label === "Open contact in position 1")?.id;
    try {
      await expect.poll(open).toBeDefined();
      const before = open();
      next = earlier;
      window.dispatchEvent(new Event("alpha-image-provisioning"));
      expect(suiteBridge()?.perform(before ?? "")).toBe("refused");
      expect(suiteBridge()?.read()).toBeNull();
      await expect.poll(() => read === earlier).toBe(true);
      next = latest;
      window.dispatchEvent(new Event("alpha-image-provisioning"));
      earlier.resolve({ admitted: true });
      await expect.poll(() => read === latest).toBe(true);
      expect(suiteBridge()?.read()).toBeNull();
      latest.resolve({ admitted: true });
      await expect.poll(open).toBeDefined();
      expect(open()).not.toBe(before);
      const priorVisit = open();
      next = foreground;
      const visibility = vi.spyOn(document, "visibilityState", "get");
      try {
        visibility.mockReturnValue("hidden");
        document.dispatchEvent(new Event("visibilitychange"));
        visibility.mockReturnValue("visible");
        document.dispatchEvent(new Event("visibilitychange"));
        expect(suiteBridge()?.perform(priorVisit ?? "")).toBe("refused");
        expect(suiteBridge()?.read()).toBeNull();
        await expect.poll(() => read === foreground).toBe(true);
        expect(suiteBridge()?.read()).toBeNull();
        foreground.resolve({ admitted: true });
        await expect.poll(open).toBeDefined();
        expect(open()).not.toBe(priorVisit);
      } finally {
        visibility.mockRestore();
      }
      next = silent;
      window.dispatchEvent(new Event("alpha-image-provisioning"));
      await expect.poll(() => read === silent).toBe(true);
      expect(suiteBridge()?.read()).toBeNull();
      await later(alpha, 5_001);
      await expect.poll(suiteOffer).toMatchObject({ layer: "contacts-image-unavailable", controls: [] });
      silent.resolve({ admitted: true });
      await later(alpha, 1);
      expect(suiteOffer()).toMatchObject({ layer: "contacts-image-unavailable", controls: [] });
    } finally {
      for (const held of [earlier, latest, foreground, silent]) held.resolve({ admitted: false });
    }
  }, 30_000);

  // spec/app/contacts/index.md, "A refresh reads the list again and keeps the rows shown until it answers"
  // spec/app/shell/index.md, "Phone and Messages exist only on an Alpha image, and Contacts only where that image admits it"
  it('Retries a failed standalone Contacts list (spec/app/contacts/index.md, "Story: Browse my contacts")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    world.telephony.contacts = true;
    world.telephony.contactsListFails = true;
    const requests: { query: string; cursor: string | undefined }[] = [];
    world.telephony.readContacts = (query, cursor) => { requests.push({ query, cursor }); return Promise.resolve(); };
    const originalPeople = structuredClone(world.telephony.people);
    await openOver(fakeWorld(world), only("view:Contacts", "notice"), { world, surface: { mode: "app", view: "Contacts" } });
    const retry = page.getByRole("button", { name: "Retry", exact: true });
    const error = page.getByText("Couldn’t load contacts", { exact: true });
    await expect.element(error).toBeVisible();
    await expect.element(retry).toBeEnabled();
    const retained = retry.element().closest("[data-alpha-suite-layer='contacts-list']");
    expect(retained).not.toBeNull();
    const offer = suiteOffer();
    expect(offer).toMatchObject({ view: "contacts", layer: "contacts-list" });
    const stale = offer?.controls.find(({ label }) => label === "Retry");
    expect(stale).toMatchObject({ role: "button", label: "Retry", id: expect.any(String) as unknown });
    expect(JSON.stringify(offer)).not.toContain("Maya Chen");
    const started = requests.length;

    await retry.click();
    await expect.poll(() => requests.length).toBe(started + 1);
    await expect.element(error).toBeVisible();
    expect(suiteBridge()?.perform(stale?.id ?? "")).toBe("refused");
    expect(requests).toHaveLength(started + 1);
    const retryId = await expectUncertainSuiteRetry(error);
    expect(requests).toHaveLength(started + 2);

    world.telephony.contactsListFails = false;
    await actThin("Retry");
    await expect.element(error).not.toBeInTheDocument();
    const maya = page.getByRole("button", { name: "Maya Chen", exact: true });
    await expect.element(maya).toBeVisible();
    expect(maya.element().closest("[data-alpha-suite-layer='contacts-list']")).toBe(retained);
    expect(retryId()).toBeUndefined();
    expect(JSON.stringify(suiteOffer())).not.toContain("Maya Chen");
    expect(requests.slice(started)).toEqual(Array.from({ length: 3 }, () => ({ query: "", cursor: undefined })));
    const previous = suiteOffer()?.controls.find(({ label }) => label === "Open contact in position 1")?.id;
    expect(previous).toBeDefined();
    world.image = false;
    window.dispatchEvent(new Event("alpha-image-provisioning"));
    expect(suiteBridge()?.perform(previous ?? "")).toBe("refused");
    await expect.poll(suiteOffer).toMatchObject({ view: "contacts", layer: "contacts-image-unavailable", controls: [] });
    await expect.element(maya).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(previous ?? "")).toBe("refused");
    expect(requests).toHaveLength(started + 3);
    world.image = true;
    window.dispatchEvent(new Event("alpha-image-provisioning"));
    await expect.element(maya).toBeVisible();
    await expect.poll(() => requests.length).toBe(started + 4);
    expect(suiteBridge()?.perform(previous ?? "")).toBe("refused");
    expectUntouchedTelephony(world, originalPeople);
  }, 30_000);

  // spec/app/contacts/index.md, "Closing the contact returns to the list"; spec/app/contacts/index.md, "Story: Give Alpha access to my contacts"
  it('Reviews a suite contact save (spec/app/contacts/index.md, "Story: Know what happened to my change")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    const maya = world.telephony.people.find(({ id }) => id === "7");
    const originalPhone = maya?.phoneNumbers[0]?.number;
    if (!maya?.notes || !originalPhone) throw new Error("Expected a writable contact with notes and a phone number");
    const originalNotes = maya.notes;
    const originalEmail = "contact-fixture@example.test";
    const customLabel = "Private clinic";
    const customNumber = "+14155550177";
    maya.phoneNumbers.push({ number: customNumber, type: `custom:${customLabel}` });
    maya.emailAddresses.push({ address: originalEmail, type: "home" });
    const ambiguous = {
      ...maya, id: "9", displayName: "Rowan Ellis", givenName: "Rowan", familyName: "Ellis",
      phoneNumbers: [{ number: "+14155550131", type: "work" }, { number: "+14155550132", type: "work" }],
      emailAddresses: [{ address: "rowan-team@example.test", type: "work" }, { address: "rowan-office@example.test", type: "work" }],
    };
    world.telephony.people.push(ambiguous);
    const saved = () => world.telephony.people.filter(({ displayName }) => displayName === "Thalia Fixture");
    const contactView = await openOver(fakeWorld(world), only("view:Contacts", "notice"), { world, surface: { mode: "app", view: "Contacts" } });
    await expect.element(page.getByRole("button", { name: "New contact", exact: true })).toBeVisible();
    await actThin("New contact");
    const first = page.getByRole("textbox", { name: "First name", exact: true });
    await expect.element(first).toBeVisible();
    await actThin("First name", "Thalia");
    await actThin("Last name", "Fixture");

    const prepare = async () => {
      const bridge = suiteBridge();
      const captured = bridge?.read();
      const id = captured?.reviewOffer?.controls.find(({ label }) => label === "Save")?.id;
      if (!bridge || !id) throw new Error("The current contact has no Save review");
      expect(captured?.offer?.controls.find(({ label }) => label === "Save")).toEqual({ role: "button", label: "Save", consequence: "outward" });
      expect(JSON.stringify(captured)).not.toContain("Thalia");
      expect(bridge.perform(id)).toBe("refused");
      expect(bridge.prepare(id)).toBe("pending");
      const detail = { status: "prepared", reviewTitle: "Save contact", reviewDetail: "First name “Thalia” · Last name “Fixture”" };
      await expect.poll(() => bridge.reviewStatus(id)).toMatchObject(detail);
      const staged = bridge.reviewStatus(id);
      if (typeof staged === "string") throw new Error("The current contact Save review could not be prepared");
      return { bridge, nonce: staged.reviewNonce };
    };

    const declined = await prepare();
    expect(saved()).toEqual([]);
    declined.bridge.read();
    expect(declined.bridge.commit(declined.nonce)).toBe("refused");
    const stale = await prepare();
    await first.fill("Changed");
    await first.fill("Thalia");
    expect(stale.bridge.commit(stale.nonce)).toBe("refused");
    const notes = page.getByRole("textbox", { name: "Notes", exact: true });
    await notes.fill("private note");
    expect(suiteBridge()?.read()?.reviewOffer).toBeUndefined();
    await notes.fill("");

    const receipt = Promise.withResolvers<void>();
    world.telephony.contactSaveGate = receipt.promise;
    const approved = await prepare();
    try {
      expect(approved.bridge.commit(approved.nonce)).toBe("pending");
      const form = page.getByRole("form", { name: "New contact", exact: true });
      await expect.element(form.getByText("Contact change pending", { exact: true })).toBeInTheDocument();
      expect(approved.bridge.status(approved.nonce)).toBe("pending");
      expect(saved()).toEqual([]);
    } finally {
      receipt.resolve();
    }
    await expect.poll(() => approved.bridge.status(approved.nonce)).toBe("applied");
    await expect.element(first).not.toBeInTheDocument();
    await expect.element(page.getByRole("button", { name: "Thalia Fixture", exact: true })).toBeVisible();
    expect(approved.bridge.commit(approved.nonce)).toBe("refused");
    expect(saved()).toEqual([expect.objectContaining({ givenName: "Thalia", familyName: "Fixture", phoneNumbers: [], emailAddresses: [] }) as unknown]);
    const providerBefore = structuredClone(world.telephony.people);
    expect(suiteOffer()?.controls.some(({ label }) => label === "Edit contact" || label === "Notes")).toBe(false);

    const mayaRow = page.getByRole("button", { name: maya.displayName, exact: true });
    const mayaCard = page.getByRole("heading", { name: maya.displayName, exact: true });
    const edit = page.getByRole("button", { name: "Edit contact", exact: true });
    const cancel = page.getByRole("button", { name: "Cancel", exact: true });
    const backToContacts = page.getByRole("button", { name: "Back to contacts", exact: true });
    await mayaRow.click();
    await expect.element(mayaCard).toBeVisible();
    await expect.element(edit).toBeEnabled();
    await expect.element(backToContacts).toBeEnabled();
    const detailOffer = suiteOffer();
    const beforeDelete = detailOffer?.controls.find(({ label }) => label === "Back to contacts");
    expect(beforeDelete).toMatchObject({ role: "button", label: "Back to contacts", id: expect.any(String) as unknown });
    await page.getByRole("button", { name: "Delete contact", exact: true }).click();
    const deleteReview = page.getByRole("group", { name: "Delete contact", exact: true });
    await expect.element(deleteReview).toBeVisible();
    expect(suiteBridge()?.perform(beforeDelete?.id ?? "")).toBe("refused");
    expect(suiteOffer()).toBeUndefined();
    await deleteReview.getByRole("button", { name: "Keep", exact: true }).click();
    await edit.click();
    await expect.element(notes).toHaveValue(originalNotes);
    notes.element().scrollIntoView({ block: "center" });
    const editorOffer = suiteOffer();
    await cancel.click();
    await expect.element(mayaCard).toBeVisible();
    expect([detailOffer?.layer, editorOffer?.layer]).toEqual(["contacts-detail", "contacts-edit"]);

    const retiredCard = suiteOffer();
    const retiredEdit = retiredCard?.controls.find(({ label }) => label === "Edit contact")?.id;
    const retiredBack = retiredCard?.controls.find(({ label }) => label === "Back to contacts")?.id;
    expect(retiredEdit).toBeTypeOf("string");
    expect(retiredBack).toBeTypeOf("string");
    await backToContacts.click();
    await mayaRow.click();
    await expect.element(mayaCard).toBeVisible();
    expect(suiteBridge()?.perform(retiredBack ?? "")).toBe("refused");
    expect(suiteBridge()?.perform(retiredEdit ?? "")).toBe("refused");
    await backToContacts.click();
    await page.getByRole("button", { name: "Ben Ortiz", exact: true }).click();
    const ben = page.getByRole("heading", { name: "Ben Ortiz", exact: true });
    await expect.element(ben).toBeVisible();
    await actThin("Edit contact");
    await expect.element(first).toHaveValue("Ben");
    await expect.element(notes).not.toBeInTheDocument();
    await actThin("First name", "Benn");
    await expect.element(first).toHaveValue("Benn");
    await reviewContactCancel();
    await expect.element(ben).toBeVisible();
    await backToContacts.click();
    await mayaRow.click();
    await expect.element(mayaCard).toBeVisible();
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Back to contacts", "Edit contact"]);
    await actThin("Edit contact");
    await expect.element(notes).toHaveValue(originalNotes);
    const last = page.getByRole("textbox", { name: "Last name", exact: true });
    const phoneField = page.getByRole("textbox", { name: "Phone", exact: true });
    const emailField = page.getByRole("textbox", { name: "Email", exact: true });
    const fields = [
      { label: "First name", input: first, saved: maya.givenName, draft: "Inez" },
      { label: "Last name", input: last, saved: maya.familyName, draft: "Parker" },
      { label: "Phone", input: phoneField, saved: originalPhone, draft: "+14155550162" },
      { label: "Email", input: emailField, saved: originalEmail, draft: "draft-contact@example.test" },
    ];
    for (const { input, saved } of fields) await expect.element(input).toHaveValue(saved);
    await expect.element(page.getByRole("textbox", { name: `${customLabel} phone`, exact: true })).toHaveValue(customNumber);
    const fieldsOffer = suiteOffer();
    for (const { label } of fields) {
      expect(fieldsOffer?.controls.find((control) => control.label === label)?.id, label).toBeTypeOf("string");
    }
    const retiredName = fieldsOffer?.controls.find(({ label }) => label === "First name")?.id ?? "";
    const ownerName = "Lina";
    await first.fill(ownerName);
    await expect.element(first).toHaveValue(ownerName);
    expect(suiteBridge()?.perform(retiredName, "Stale")).toBe("refused");
    await expect.element(first).toHaveValue(ownerName);
    for (const { label, input, draft } of fields) {
      await actThin(label, draft);
      await expect.element(input).toHaveValue(draft);
    }
    const draftsOffer = suiteOffer();
    notes.element().scrollIntoView({ block: "center" });
    const draftNotes = "Local draft note for the fixture";
    await actThin("Notes", draftNotes);
    await expect.element(notes).toHaveValue(draftNotes);
    const offer = suiteBridge()?.read();
    expect(offer?.offer?.controls.map(({ label }) => label)).toEqual(expect.arrayContaining(["Cancel", "Notes"]) as unknown);
    expect(offer?.offer?.controls.some(({ label }) => /^(?:Save|Add|Remove|Share|Call|Message|Delete)\b/u.test(label))).toBe(false);
    expect(offer?.reviewOffer).toBeUndefined();
    const wire = JSON.stringify([detailOffer, editorOffer, fieldsOffer, draftsOffer, offer]);
    for (const value of [customLabel, customNumber, ownerName, originalNotes, draftNotes, ...fields.flatMap(({ saved, draft }) => [saved, draft])]) {
      expect(wire).not.toContain(value);
    }
    await reviewContactCancel();
    await expect.element(mayaCard).toBeVisible();
    await expect.element(page.getByText(originalNotes, { exact: true })).toBeVisible();
    await expect.element(page.getByText(draftNotes, { exact: true })).not.toBeInTheDocument();
    await backToContacts.click();
    await page.getByRole("button", { name: ambiguous.displayName, exact: true }).click();
    const ambiguousCard = page.getByRole("heading", { name: ambiguous.displayName, exact: true });
    await expect.element(ambiguousCard).toBeVisible();
    await actThin("Edit contact");
    const duplicateLabels = page.getByRole("form", { name: "Edit contact", exact: true });
    await expect.element(duplicateLabels).toBeVisible();
    expect([...duplicateLabels.element().querySelectorAll('input[aria-label^="Work "]')].map((input) => input.getAttribute("aria-label")))
      .toEqual(["Work phone", "Work phone", "Work email", "Work email"]);
    expect(suiteOffer()?.controls.some(({ label }) => label.startsWith("Work "))).toBe(false);
    await reviewContactCancel();
    await expect.element(ambiguousCard).toBeVisible();
    expect(await contactView.alpha.runtime.runPromise(showReviewedContact({ type: "contact_show", query: "Maya" }, () => Promise.resolve(true))))
      .toEqual({ kind: "applied", result: { kind: "contact-show", status: "shown" } });
    const filter = page.getByRole("button", { name: "Clear filter Maya", exact: true });
    const benRow = page.getByRole("button", { name: "Ben Ortiz", exact: true });
    await expect.element(filter).toBeVisible();
    await expect.element(benRow).not.toBeInTheDocument();
    await mayaRow.click();
    await expect.element(mayaCard).toBeVisible();
    expect(JSON.stringify(suiteOffer())).not.toContain("Maya");
    await actThin("Back to contacts");
    await expect.element(mayaCard).not.toBeInTheDocument();
    await expect.element(filter).toBeVisible();
    await expect.element(mayaRow).toBeVisible();
    await expect.element(benRow).not.toBeInTheDocument();
    const filtered = suiteOffer();
    const staleFilter = filtered?.controls.find(({ label }) => label === "Clear filter");
    expect([staleFilter?.role, typeof staleFilter?.id]).toEqual(["button", "string"]);
    expect(filtered?.controls.filter(({ label }) => label === "Clear filter")).toHaveLength(1);
    expect(JSON.stringify(filtered)).not.toMatch(/Maya|Ben Ortiz/u);

    const reads: string[] = [];
    const fullList = Promise.withResolvers<void>();
    world.telephony.readContacts = async (query) => {
      reads.push(query);
      if (query === "") await fullList.promise;
    };
    expect(await contactView.alpha.runtime.runPromise(showReviewedContact({ type: "contact_show", query: "Ben" }, () => Promise.resolve(true))))
      .toEqual({ kind: "applied", result: { kind: "contact-show", status: "shown" } });
    await expect.element(page.getByRole("button", { name: "Clear filter Ben", exact: true })).toBeVisible();
    await expect.element(benRow).toBeVisible();
    await expect.element(mayaRow).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(staleFilter?.id ?? "")).toBe("refused");
    const clearCurrent = suiteOffer()?.controls.find(({ label }) => label === "Clear filter")?.id ?? "";
    try {
      expect(suiteBridge()?.perform(clearCurrent)).toBe("pending");
      await expect.poll(() => reads).toEqual(["Ben", ""]);
      expect(suiteBridge()?.status(clearCurrent)).toBe("pending");
    } finally {
      fullList.resolve();
    }
    await expect.poll(() => suiteBridge()?.status(clearCurrent)).toBe("applied");
    await expect.element(page.getByRole("button", { name: "Clear filter Ben", exact: true })).not.toBeInTheDocument();
    await expect.element(mayaRow).toBeVisible();
    await expect.element(benRow).toBeVisible();
    expect(reads).toEqual(["Ben", ""]);
    expect([world.telephony.people, world.telephony.editors, world.telephony.placed, world.telephony.sent]).toEqual([providerBefore, [], [], []]);
    await contactView.close();

    const readOnly = { ...scene(), phone: true, image: true };
    readOnly.telephony.contacts = false;
    readOnly.telephony.editable = false;
    const readOnlyView = await openOver(fakeWorld(readOnly), only("view:Contacts", "notice"), { world: readOnly, surface: { mode: "app", view: "Contacts" } });
    const allow = page.getByRole("button", { name: "Allow", exact: true });
    await expect.element(allow).toBeEnabled();
    await expect.poll(suiteOffer).toMatchObject({ view: "contacts", layer: "contacts-access", controls: [] });
    expect(readOnly.telephony.contactPermissionRequests).toBe(0);
    await allow.click();
    await expect.element(mayaRow).toBeVisible();
    await expect.poll(suiteOffer).toMatchObject({ view: "contacts", layer: "contacts-list", controls: [
      { role: "button", label: "Open contact in position 1", id: expect.any(String) as unknown },
      { role: "button", label: "Open contact in position 2", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(suiteOffer())).not.toContain("Maya Chen");
    expect(readOnly.telephony.contactPermissionRequests).toBe(1);
    await mayaRow.click();
    await expect.element(mayaCard).toBeVisible();
    await expect.element(edit).toBeEnabled();
    expect(suiteOffer()).toMatchObject({ layer: "contacts-detail", controls: [{ role: "button", label: "Back to contacts", id: expect.any(String) as unknown }] });
    await actThin("Back to contacts");
    await expect.element(mayaRow).toBeVisible();
    await expect.element(mayaCard).not.toBeInTheDocument();
    expect(readOnly.telephony.editors).toEqual([]);
    await readOnlyView.close();
  }, 30_000);

  it('Pages the standalone Contacts list (spec/app/contacts/index.md, "Story: Browse my contacts"; spec/app/contacts/index.md, "Story: Look at one contact")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    world.telephony.contacts = true;
    world.telephony.contactPageLimit = 1;
    const first = world.telephony.people.at(0);
    if (first === undefined) throw new Error("Expected the owner's first contact");
    world.telephony.people.push({ ...first, id: "9", displayName: "Ada Fixture", givenName: "Ada", familyName: "Fixture" });
    const originalPeople = structuredClone(world.telephony.people);
    const pageReply = Promise.withResolvers<void>();
    const requests: { query: string; cursor: string | undefined }[] = [];
    const heldRead = { at: undefined as number | undefined };
    world.telephony.readContacts = async (query, cursor) => {
      requests.push({ query, cursor });
      if (requests.length === heldRead.at) await pageReply.promise;
    };
    await openOver(fakeWorld(world), only("view:Contacts", "notice"), { world, surface: { mode: "app", view: "Contacts" } });
    const more = page.getByRole("button", { name: "More contacts", exact: true });
    const maya = page.getByRole("button", { name: "Maya Chen", exact: true });
    const ben = page.getByRole("button", { name: "Ben Ortiz", exact: true });
    const ada = page.getByRole("button", { name: "Ada Fixture", exact: true });
    await expect.element(maya).toBeVisible();
    await expect.element(more).toBeEnabled();
    const list = more.element().closest("[data-alpha-suite-layer='contacts-list']");
    const mayaRow = maya.element();
    expect(list).not.toBeNull();
    const offer = suiteOffer();
    expect(offer).toMatchObject({ view: "contacts", layer: "contacts-list" });
    const stale = offer?.controls.find(({ label }) => label === "More contacts");
    expect(stale)
      .toMatchObject({ role: "button", label: "More contacts", id: expect.any(String) as unknown });
    const oldFirst = offer?.controls.find(({ label }) => label === "Open contact in position 1");
    expect(oldFirst).toMatchObject({ role: "button", id: expect.any(String) as unknown });
    expect(JSON.stringify(offer)).not.toContain("Maya Chen");
    const started = requests.length;

    await more.click();
    await expect.element(ben).toBeVisible();
    await expect.element(more).toBeEnabled();
    const benRow = ben.element();
    expect(maya.element()).toBe(mayaRow);
    expect(suiteBridge()?.perform(oldFirst?.id ?? "")).toBe("refused");
    expect(suiteBridge()?.perform(stale?.id ?? "")).toBe("refused");
    expect(requests).toHaveLength(started + 1);

    const moreId = () => suiteOffer()?.controls.find(({ label }) => label === "More contacts")?.id;
    await expect.poll(moreId).toBeDefined();
    const id = moreId() ?? "";
    heldRead.at = started + 2;
    try {
      expect(suiteBridge()?.perform(id)).toBe("pending");
      await expect.poll(() => requests.length).toBe(heldRead.at);
      expect(suiteBridge()?.status(id)).toBe("pending");
      await expect.element(ada).not.toBeInTheDocument();
    } finally {
      pageReply.resolve();
    }
    await expect.poll(() => suiteBridge()?.status(id)).toBe("applied");
    await expect.element(ada).toBeVisible();
    expect(ada.element().closest("[data-alpha-suite-layer='contacts-list']")).toBe(list);
    expect(maya.element()).toBe(mayaRow);
    expect(ben.element()).toBe(benRow);
    await expect.element(more).not.toBeInTheDocument();
    expect(moreId()).toBeUndefined();
    expect(requests.slice(started)).toEqual([{ query: "", cursor: expect.any(String) as unknown }, { query: "", cursor: expect.any(String) as unknown }]);
    expect(requests.at(-1)?.cursor).not.toBe(requests.at(-2)?.cursor);
    const opened = Promise.withResolvers<void>();
    const openedIds: string[] = [];
    world.telephony.readContact = async (contact) => { openedIds.push(contact); await opened.promise; };
    const expectedPositions = ["Open contact in position 1", "Open contact in position 2", "Open contact in position 3"];
    const positions = (offer: ReturnType<typeof suiteOffer>) => offer?.controls.filter(({ label }) => label.startsWith("Open contact")).map(({ label }) => label);
    const scrollport = benRow.closest<HTMLElement>("[data-screen-scrollport]");
    const viewport = window.visualViewport;
    const windowWidth = Object.getOwnPropertyDescriptor(window, "innerWidth");
    if (!scrollport || !viewport) throw new Error("Expected a drawn Contacts scrollport and visual viewport");
    const { width } = scrollport.style;
    const visualWidth = vi.spyOn(viewport, "width", "get");
    try {
      scrollport.style.width = "calc(100% - 0.75px)";
      const edge = benRow.getBoundingClientRect().right - viewport.offsetLeft;
      expect(edge).toBeGreaterThan(Math.floor(edge));
      Object.defineProperty(window, "innerWidth", { configurable: true, value: Math.floor(edge) });
      visualWidth.mockReturnValue(edge);
      expect(positions(suiteOffer())).toEqual(expectedPositions);
      visualWidth.mockReturnValue(edge - 2 ** -15);
      expect(positions(suiteOffer())).toEqual(expectedPositions);
      visualWidth.mockReturnValue(edge - 0.25);
      expect(positions(suiteOffer())).toEqual([]);
    } finally {
      scrollport.style.width = width;
      visualWidth.mockRestore();
      if (windowWidth) Object.defineProperty(window, "innerWidth", windowWidth);
      else Reflect.deleteProperty(window, "innerWidth");
    }
    const rowsOffer = suiteOffer();
    expect(positions(rowsOffer)).toEqual(expectedPositions);
    expect(JSON.stringify(rowsOffer)).not.toMatch(/Maya Chen|Ben Ortiz|Ada Fixture|v1\./);
    const benId = world.telephony.people.find(({ displayName }) => displayName === "Ben Ortiz")?.id;
    const second = rowsOffer?.controls.find(({ label }) => label === "Open contact in position 2")?.id ?? "";
    const benCard = page.getByRole("heading", { name: "Ben Ortiz", exact: true });
    try {
      expect(suiteBridge()?.perform(second)).toBe("pending");
      await expect.poll(() => openedIds).toEqual([benId]);
      expect(suiteBridge()?.status(second)).toBe("pending");
      await expect.element(benCard).not.toBeInTheDocument();
    } finally {
      opened.resolve();
    }
    await expect.poll(() => suiteBridge()?.status(second)).toBe("applied");
    await expect.element(benCard).toBeVisible();
    expect(JSON.stringify(suiteOffer())).not.toMatch(/Maya Chen|Ben Ortiz|Ada Fixture|v1\./);
    await actThin("Back to contacts");
    await expect.element(benCard).not.toBeInTheDocument();
    await expect.element(ben).toBeVisible();
    expect([ada.element().closest("[data-alpha-suite-layer='contacts-list']"), ben.element(), maya.element(), openedIds])
      .toEqual([list, benRow, mayaRow, [benId]]);
    expectUntouchedTelephony(world, originalPeople);
  }, 30_000);

  async function fillThin({ label, value, layer, role }: { label: string; value: string; layer: string; role: "textbox" | "searchbox" }) {
    const field = page.getByRole(role, { name: label, exact: true });
    await expect.element(field).toBeVisible();
    expect(suiteOffer()).toMatchObject({ layer });
    await actThin(label, value);
    await expect.element(field).toHaveValue(value);
    expect(JSON.stringify(suiteOffer())).not.toContain(value);
  }

  it.each([false, true])('Reviews a proposed contact before discarding it with Ask first %s (spec/app/contacts/index.md, "Story: Add or change a contact")', async (askFirst) => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    holdHomeRole(world);
    const people = structuredClone(world.telephony.people);
    const cancel = { type: "screen_press", label: "Cancel" } as const;
    const review = textReview(world.notes.owner, "discard-proposed-contact", cancel);
    world.telephony.textReview = review;
    const { alpha } = await open(world, only("home", "assistant", "notice", "view:Contacts"));
    await coverLifted(alpha);
    await setAskFirst(alpha, askFirst);
    const propose = (displayName?: string) => alpha.runtime.runPromise(draftContact({
      type: "contact_create", contact: displayName === undefined ? {} : { displayName },
    }, () => Promise.resolve(true)));
    const visit = () => screenVisit(screenShown("contacts", 1, false, true, false), "Cancel this new contact");
    const first = page.getByRole("textbox", { name: "First name", exact: true });
    await propose();
    await expect.element(first).toHaveValue("");
    const blank = visit();
    expect(screenRunNow(cancel, false, blank)).toBe("ControlRunsNow");
    await propose("River Fixture");
    await expect.element(first).toHaveValue("River");
    expect(screenRunNow(cancel, false, blank)).toBe("ControlNotRun");
    const offered = visit();
    expect(screenRunNow(cancel, false, offered)).toBe("ControlNeedsReview");
    await first.fill("Changed");
    await first.fill("River");
    expect(screenRunNow(cancel, true, offered)).toBe("ControlNotRun");
    await page.getByRole("button", { name: "Open Alpha", exact: true }).click();
    const ask = page.getByRole("region", { name: "Ask Alpha", exact: true });
    await ask.getByRole("textbox", { name: "Ask Alpha", exact: true }).fill("Cancel this new contact");
    world.ask.nextReplyChunks = ["Review discarding the draft."];
    world.ask.nextActions = () => bindDirect(world, review);
    await ask.getByRole("button", { name: "Send", exact: true }).click();
    const approve = page.getByRole("button", { name: "Approve", exact: true });
    await expect.element(approve).toBeVisible();
    await expect.element(ask.getByText("Discard contact changes?", { exact: true })).toBeVisible();
    await expect.element(ask.getByText("Close this draft without saving.", { exact: true })).toBeVisible();
    expect(review.claims).toEqual([]);
    await expect.element(first).toHaveValue("River");
    if (askFirst) {
      await page.getByRole("button", { name: "Decline", exact: true }).click();
      await expect.element(approve).not.toBeInTheDocument();
      await expect.element(first).toHaveValue("River");
      expect(review.claims).toEqual([]);
    } else {
      await approve.click();
      await deviceReceipts(alpha, review).toMatchObject([{ outcome: "applied", operationId: "discard-proposed-contact" }]);
      await expect.element(first).not.toBeInTheDocument();
    }
    expect(world.telephony.people).toEqual(people);
  }, 30_000);

  it('Fills and cancels a private contact draft (spec/app/contacts/index.md, "Story: Add or change a contact")', async () => {
    await page.viewport(390, 844);
    const contacts = { ...scene(), phone: true, image: true };
    const before = structuredClone(contacts.telephony.people);
    const contactView = await openOver(fakeWorld(contacts), only("view:Contacts", "notice"), { world: contacts, surface: { mode: "app", view: "Contacts" } });
    await expect.element(page.getByRole("button", { name: "New contact", exact: true })).toBeVisible();
    await actThin("New contact");
    await page.viewport(390, 340);
    const first = page.getByRole("textbox", { name: "First name", exact: true });
    const oldName = suiteOffer()?.controls.find(({ label }) => label === "First name")?.id;
    expect(oldName).toBeDefined();
    const fields = first.element().parentElement;
    if (!fields) throw new Error("The contact editor has no fields");
    fields.scrollTop += Math.ceil(first.element().getBoundingClientRect().bottom - fields.getBoundingClientRect().top);
    const clipped = first.element().getBoundingClientRect();
    expect(clipped.top).toBeGreaterThan(0);
    expect(clipped.bottom).toBeLessThanOrEqual(fields.getBoundingClientRect().top);
    expect(suiteBridge()?.perform(oldName ?? "", "Hidden")).toBe("refused");
    const scrolled = suiteOffer()?.controls;
    expect(scrolled?.some(({ label }) => label === "First name")).toBe(false);
    expect(scrolled?.find(({ label }) => label === "Last name")?.id).toBeDefined();
    await expect.element(first).toHaveValue("");
    fields.scrollTop = 0;
    await page.viewport(390, 844);
    await fillThin({ label: "First name", value: "Elena", layer: "contacts-new", role: "textbox" });
    await fillThin({ label: "Last name", value: "Grant", layer: "contacts-new", role: "textbox" });
    const bridge = suiteBridge();
    const initialDraft = bridge?.read();
    expect(initialDraft?.reviewOffer?.controls.map(({ label }) => label)).toEqual(["Save"]);
    const oldCancel = initialDraft?.offer?.controls.find(({ label }) => label === "Cancel")?.id;
    expect(oldCancel).toBeDefined();
    const oldPhone = initialDraft?.offer?.controls.find(({ label }) => label === "Phone")?.id;
    expect(oldPhone).toBeDefined();
    await page.getByRole("textbox", { name: "Notes", exact: true }).fill("Owner draft");
    expect(bridge?.perform(oldPhone ?? "", "+14155550163")).toBe("refused");
    expect(bridge?.perform(oldCancel ?? "", undefined, true)).toBe("refused");
    await expect.element(page.getByRole("textbox", { name: "Notes", exact: true })).toHaveValue("Owner draft");
    await fillThin({ label: "Phone", value: "+14155550162", layer: "contacts-new", role: "textbox" });
    await fillThin({ label: "Email", value: "elena.fixture@example.test", layer: "contacts-new", role: "textbox" });
    await fillThin({ label: "Notes", value: "Draft contact fixture", layer: "contacts-new", role: "textbox" });
    const addPhone = page.getByRole("button", { name: "Add phone", exact: true });
    const addEmail = page.getByRole("button", { name: "Add email", exact: true });
    const fillExtraContactValue = async (label: string, value: string) => {
      const field = page.getByRole("textbox", { name: label, exact: true });
      await expect.element(field).toHaveValue("");
      field.element().scrollIntoView({ block: "center" });
      await fillThin({ label, value, layer: "contacts-new", role: "textbox" });
    };
    addPhone.element().scrollIntoView({ block: "center" });
    await expect.element(addPhone).toBeEnabled();
    await actThin("Add phone");
    await fillExtraContactValue("Phone 2", "+14155550164");
    addPhone.element().scrollIntoView({ block: "center" });
    const oldAddPhone = suiteOffer()?.controls.find(({ label }) => label === "Add phone")?.id;
    expect(oldAddPhone).toBeDefined();
    await addPhone.click();
    expect(bridge?.perform(oldAddPhone ?? "")).toBe("refused");
    await fillExtraContactValue("Phone 3", "+14155550165");
    addEmail.element().scrollIntoView({ block: "center" });
    await actThin("Add email");
    await fillExtraContactValue("Email 2", "elena.second@example.test");
    await expect.element(page.getByRole("textbox", { name: "Phone", exact: true })).toHaveValue("+14155550162");
    await expect.element(page.getByRole("textbox", { name: "Phone 2", exact: true })).toHaveValue("+14155550164");
    await expect.element(page.getByRole("textbox", { name: "Email", exact: true })).toHaveValue("elena.fixture@example.test");
    expect(suiteOffer()?.controls.find(({ label }) => label === "Save")).toEqual({ label: "Save", role: "button", consequence: "outward" });
    expect(suiteBridge()?.read()?.reviewOffer).toBeUndefined();
    await expect.element(page.getByRole("button", { name: "Save", exact: true })).toBeEnabled();
    await reviewContactCancel();
    expect(contacts.telephony.people).toEqual(before);
    await contactView.close();
  }, 30_000);

  // spec/app/calendar/editor.md, "The owner restores the draft offered, read against the event as it now is, or discards it"
  // spec/app/calendar/index.md, "Schedule and Search open an event in the loaded window without changing the selected day"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  function calendarInvitation(title: string, begin: number) {
    return agentEvent(title, begin, begin + 3_600_000, {
      provider: "google", organizer: { email: "host@alpha.test" }, location: "Private venue",
      attendees: [
        { email: "host@alpha.test", displayName: "Private host", responseStatus: "accepted", self: false, organizer: true, optional: false },
        { email: "owner@alpha.test", displayName: "You", responseStatus: "needsAction", self: true, organizer: false, optional: false },
      ],
    });
  }

  // spec/app/calendar/index.md, "Opening an invitation over the days keeps the selected day and leaves the answer to the owner"
  it('Resets Calendar search (spec/app/calendar/index.md, "Story: Search my events and choose which calendars I see")', async () => {
    await page.viewport(1280, 800);
    const calendar = { ...scene(), phone: true, image: true, now: new Date(2026, 10, 25, 8).getTime() };
    calendar.calendar.granted = true;
    const hour = 3_600_000;
    const starts = dayStart(civilDay(calendar.now) + 1) + 9 * hour;
    const title = "Afternoon design review";
    calendar.calendar.phoneEvents.push({ id: "preview", calendarId: "local", title, begin: starts, end: starts + hour, allDay: false, recurring: false });
    calendar.calendar.events.push(agentEvent("Private remote planning", starts - hour, starts),
      ...Array.from({ length: 12 }, (_, at) => agentEvent(`Private remote slot ${at}`, starts + (at + 1) * hour, starts + (at + 2) * hour)),
      calendarInvitation("Private breakfast", starts + 24 * hour), calendarInvitation("Private lunch", starts + 27 * hour));
    const launch = () => openOver(fakeWorld(calendar), only("view:Calendar", "notice"), { world: calendar, surface: { mode: "app", view: "Calendar" } });
    const calendarView = await launch();
    await expect.element(page.getByRole("button", { name: "Search events", exact: true })).toBeVisible();
    const invitation = "Open invitation in position 2";
    const invitations = () => suiteOffer()?.controls.filter(({ label }) => label.startsWith("Open invitation in position "));
    const lunch = page.getByRole("button", { name: /^Invite: .*Private lunch/ });
    await expect.element(lunch).toBeVisible();
    await expect.poll(() => invitations()?.map(({ label }) => label)).toEqual(["Open invitation in position 1", invitation]);
    const cards = seeScreen(document);
    expect(JSON.stringify([suiteOffer(), cards?.text, cards?.controls.map(({ control }) => control)]))
      .not.toMatch(/Private (breakfast|lunch|host|venue)|host@alpha|Accept invite|Decline invite/u);
    const hidden = invitations()?.[0]?.id ?? "";
    expect(hidden).not.toBe("");
    const breakfast = page.getByRole("button", { name: /^Invite: .*Private breakfast/ }).element();
    if (!(breakfast instanceof HTMLButtonElement)) throw new Error("Missing first invitation");
    breakfast.style.translate = `0 -${breakfast.getBoundingClientRect().top + 5}px`;
    try {
      expect(suiteBridge()?.perform(hidden)).toBe("refused");
      expect(invitations()?.map(({ label }) => label)).toEqual([invitation]);
    } finally {
      breakfast.style.removeProperty("translate");
    }
    await expect.poll(() => invitations()?.length).toBe(2);
    const earlierDay = invitations()?.[1]?.id ?? "";
    expect(earlierDay).not.toBe("");
    const week = page.getByRole("navigation", { name: "Week", exact: true });
    await week.getByRole("button", { name: "T 24", exact: true }).click();
    await expect.element(week.getByRole("button", { name: "T 24", exact: true })).toHaveAttribute("aria-current", "date");
    await week.getByRole("button", { name: "W 25", exact: true }).click();
    await expect.element(week.getByRole("button", { name: "W 25", exact: true })).toHaveAttribute("aria-current", "date");
    await expect.element(lunch).toBeVisible();
    expect(suiteBridge()?.perform(earlierDay)).toBe("refused");
    const opened = await actThin(invitation);
    await expect.element(page.getByRole("heading", { name: "Private lunch", exact: true })).toBeVisible();
    expect(suiteOffer()?.layer).toBe("calendar-event-detail");
    expect(JSON.stringify(suiteOffer())).not.toMatch(/Private (lunch|host|venue)|host@alpha|Going|Maybe|"No"/u);
    await actThin("Back to calendar");
    await expect.element(week.getByRole("button", { name: "W 25", exact: true })).toHaveAttribute("aria-current", "date");
    await expect.element(lunch).toBeVisible();
    expect(suiteBridge()?.perform(opened)).toBe("refused");
    expect([calendar.calendar.writes, calendar.calendar.approvals, calendar.calendar.handedOff]).toEqual([[], [], 0]);
    await actThin("Search events");
    await fillThin({ label: "Search events", value: "zzzz", layer: "calendar-search", role: "searchbox" });
    await expect.element(page.getByText("No matching events", { exact: true })).toBeVisible();
    expect(JSON.stringify(suiteOffer())).not.toContain("zzzz");
    await actThin("New event");
    await expect.element(page.getByRole("group", { name: "Calendar draft", exact: true })).toBeVisible();
    await actThin("Title", "Draft from search");
    expect(JSON.stringify(suiteOffer())).not.toContain("Draft from search");
    await actThin("Back to calendar");
    await expect.element(page.getByRole("button", { name: "Resume event draft", exact: true })).not.toBeInTheDocument();
    const day = suiteOffer();
    expect(day?.layer).toBe("calendar-day");
    expect(day?.controls.some(({ label }) => label === "Resume event draft")).toBe(false);
    expect(Object.keys(localStorage).filter((key) => key.startsWith("alpha.calendar.form."))).toEqual([]);
    await page.getByRole("button", { name: "Search events", exact: true }).click();
    await expect.element(page.getByRole("searchbox", { name: "Search events", exact: true })).toBeVisible();
    await fillThin({ label: "Search events", value: "zzzz", layer: "calendar-search", role: "searchbox" });
    const search = suiteOffer();
    expect(JSON.stringify(search)).not.toMatch(/Draft from search|zzzz/);
    expect(search?.controls.some(({ label }) => label === "Resume event draft")).toBe(false);
    expect([calendar.calendar.phoneSaves, calendar.calendar.writes]).toEqual([0, []]);
    await expect.element(page.getByRole("button", { name: "Reset event search", exact: true })).toBeVisible();
    await actThin("Reset event search");
    const field = page.getByRole("searchbox", { name: "Search events", exact: true });
    await expect.element(field).toHaveValue("");
    const results = page.getByRole("region", { name: "Search results" });
    const local = results.getByRole("button", { name: /Afternoon design review/ });
    const remote = results.getByRole("button", { name: /Private remote planning/ });
    await expect.element(local).toBeVisible();
    await expect.element(remote).toBeVisible();
    const eventControls = () => suiteOffer()?.controls.filter(({ label }) => label.startsWith("Open event in position "));
    const second = "Open event in position 2";
    await expect.poll(eventControls).toEqual([{ role: "button", label: second, id: expect.any(String) as unknown }]);
    const mixed = seeScreen(document);
    expect(JSON.stringify([mixed?.text, mixed?.controls.map(({ control }) => control)])).not.toMatch(/Afternoon design review|Private remote/u);
    const clipped = eventControls()?.[0]?.id ?? "";
    expect(clipped).not.toBe("");
    const list = results.element();
    list.scrollTop += local.element().getBoundingClientRect().top - list.getBoundingClientRect().top + 5;
    expect(suiteBridge()?.perform(clipped)).toBe("refused");
    await expect.poll(eventControls).toEqual([]);
    list.scrollTop = 0;
    await expect.poll(() => eventControls()?.[0]?.label).toBe(second);
    await fillThin({ label: "Search events", value: "DESIGN", layer: "calendar-search", role: "searchbox" });
    await expect.element(remote).not.toBeInTheDocument();
    const first = "Open event in position 1";
    await expect.poll(() => eventControls()?.[0]?.label).toBe(first);
    const firstVisible = () => seeScreen(document)?.controls.some(({ control }) => control.label === first);
    const stale = eventControls()?.[0]?.id ?? "";
    expect(stale).not.toBe("");
    await field.fill("REVIEW");
    await field.fill("DESIGN");
    await expect.poll(firstVisible).toBe(true);
    expect(suiteBridge()?.perform(stale)).toBe("refused");
    const screen = seeScreen(document);
    expect(JSON.stringify([suiteOffer(), screen?.text, screen?.controls.map(({ control }) => control)])).not.toMatch(/Afternoon design review|Private remote|REVIEW|DESIGN/u);
    const beforeReset = eventControls()?.[0]?.id ?? "";
    expect(beforeReset).not.toBe("");
    await page.getByRole("button", { name: "Reset event search", exact: true }).click();
    await expect.element(field).toHaveValue("");
    await field.fill("DESIGN");
    await expect.poll(firstVisible).toBe(true);
    expect(suiteBridge()?.perform(beforeReset)).toBe("refused");
    await actThin(first);
    await expect.element(page.getByRole("heading", { name: title, exact: true })).toBeVisible();
    expect(suiteOffer()?.layer).toBe("calendar-event-detail");
    await actThin("Back to calendar");
    await expect.element(page.getByRole("navigation", { name: "Week", exact: true }).getByRole("button", { name: "W 25", exact: true }))
      .toHaveAttribute("aria-current", "date");
    await actThin("Search events");
    await actThin("Close search");
    expect(calendar.calendar.phoneEvents).toHaveLength(1);
    await calendarView.close();
    calendar.calendar.truncated = true;
    await launch();
    await expect.element(lunch).toBeVisible();
    await expect.element(page.getByText("Partial phone events", { exact: true })).toBeVisible();
    expect(invitations()).toEqual([]);
    await actThin("Search events");
    await expect.element(local).toBeVisible();
    await expect.element(page.getByText("Partial phone events", { exact: true })).toBeVisible();
    expect(eventControls()).toEqual([]);
    expect([calendar.calendar.phoneSaves, calendar.calendar.writes]).toEqual([0, []]);
  }, 30_000);

  function seedSavedPlace() {
    const savedKey = "alpha/maps/saved@1";
    const savedName = "Private lookout";
    const savedPlaces = JSON.stringify([{ name: savedName, spot: { name: savedName, at: { lat: 43740000, lng: 7426000 } } }]);
    localStorage.setItem(savedKey, savedPlaces);
    return { savedKey, savedName, savedPlaces };
  }

  function mapSearchControls() {
    const mapsSearch = page.getByRole("searchbox", { name: "Search Maps", exact: true });
    const searchSheet = page.getByRole("region", { name: "Search results", exact: true });
    const kinds = searchSheet.getByRole("navigation", { name: "Kinds of place", exact: true });
    return { mapsSearch, searchSheet, kinds };
  }

  const privateMapDetails = /harbour|gallery|quai|monaco|grimaldi|private lookout|43\.73|7\.42|7\.4167|test-open/iu;

  async function refreshMapResult({ alpha, world, next }: {
    alpha: Awaited<ReturnType<typeof open>>["alpha"]; world: Scene; next: typeof gallery;
  }) {
    world.maps.places = world.maps.places.map((place) => place.id === next.id ? next : place);
    const runtime = mapsArea.runtime(alpha);
    await runtime.runPromise(Effect.flatMap(MapScreen, (machine) => machine.send({ type: "agentSearch", query: next.name })));
    const refreshed = mapSearchControls().searchSheet.getByRole("button", { name: next.name, exact: true });
    await expect.element(refreshed).toBeVisible();
    return refreshed.element();
  }

  async function openSavedMap(maps: ReturnType<typeof scene>) {
    const { savedKey, savedName, savedPlaces } = seedSavedPlace();
    const mapsView = await openOver(fakeWorld(maps), only("view:Maps", "notice"), { world: maps, surface: { mode: "app", view: "Maps" } });
    await expect.element(page.getByRole("searchbox", { name: "Search Maps", exact: true })).toBeVisible();
    const disclosure = page.getByRole("button", { name: "Continue", exact: true });
    await expect.poll(() => disclosure.query() !== null || suiteOffer()?.layer === "maps-browse").toBe(true);
    if (disclosure.query() !== null) {
      expect(suiteOffer()).toBeUndefined();
      await disclosure.click();
    }
    await expect.poll(() => suiteOffer()?.layer).toBe("maps-browse");
    return { savedKey, savedName, savedPlaces, mapsView };
  }

  // spec/app/maps/index.md, "The sheet can be raised or lowered in search, on a place and on directions"
  it('Confirms one delayed place resize only when the original sheet settles (spec/app/maps/index.md, "Story: Search for a place")', async () => {
    await page.viewport(390, 844);
    const maps = { ...scene(), phone: true };
    maps.maps.here = undefined;
    maps.platform.network.failing = true;
    const { savedName, mapsView } = await openSavedMap(maps);
    await expect.poll(() => [...maps.maps.watches]).toHaveLength(1);
    await page.getByRole("button", { name: savedName, exact: true }).click();
    const place = page.getByRole("region", { name: "Place details", exact: true });
    const grabber = place.getByRole("button", { name: "Resize place sheet", exact: true });
    await expect.element(grabber).toBeEnabled();
    await expect.element(place).toHaveAttribute("data-alpha-suite-ready", "Half");
    const pane = place.element();
    const parent = pane.parentElement;
    if (parent === null) throw new Error("Place details must be mounted in Maps");
    const settled = () => Math.abs(pane.getBoundingClientRect().bottom - parent.getBoundingClientRect().bottom) <= 1;
    const handle = () => suiteOffer()?.controls.find(({ label }) => label === "Resize place sheet")?.id;
    await expect.poll(() => settled() ? handle() : undefined, { timeout: 4_000 }).toBeDefined();
    const id = handle() ?? "";
    expect(id).not.toBe("");
    const button = grabber.element();
    const bottom = pane.style.bottom;
    let presses = 0;
    const hold = () => {
      presses += 1;
      pane.style.bottom = "-12px";
    };
    button.addEventListener("click", hold);
    try {
      const requests = maps.maps.asked.slice();
      try {
        expect(suiteBridge()?.perform(id)).toBe("pending");
        const pressed = performance.now();
        await expect.element(place).toHaveAttribute("data-alpha-suite-ready", "Full");
        await expect.poll(() => performance.now() - pressed, { timeout: 2_500 }).toBeGreaterThan(1_300);
        expect(settled()).toBe(false);
        expect(suiteBridge()?.status(id)).toBe("pending");
      } finally {
        pane.style.bottom = bottom;
      }
      await expect.poll(() => suiteBridge()?.status(id), { timeout: 4_000 }).toBe("applied");
      expect(place.element()).toBe(pane);
      expect(settled()).toBe(true);
      expect(suiteBridge()?.perform(id)).toBe("refused");
      expect(presses).toBe(1);
      expect(maps.maps.asked).toEqual(requests);
    } finally {
      button.removeEventListener("click", hold);
      await mapsView.close();
    }
  }, 15_000);

  it('Gets directions to a saved place and returns to search (spec/app/maps/index.md, "Story: Search for a place")', async () => {
    await page.viewport(390, 844);
    const maps = { ...scene(), phone: true };
    const savedLocation = maps.maps.here;
    maps.maps.here = undefined;
    maps.platform.network.failing = true;
    const originPoint = { latitude: 43.73, longitude: 7.42 };
    const destination = { latitude: 43.74, longitude: 7.426 };
    maps.maps.routes = [
      cloudRoute("initial", originPoint, destination, 650, 3),
      cloudRoute("scenic", originPoint, destination, 950, 4),
      cloudRoute("longer", originPoint, destination, 1350, 5),
    ];
    const { savedKey, savedName, savedPlaces, mapsView } = await openSavedMap(maps);
    await expect.poll(() => [...maps.maps.watches]).toHaveLength(1);
    const quietWatch = [...maps.maps.watches];
    await page.getByRole("button", { name: savedName, exact: true }).click();
    const savedPlace = page.getByRole("region", { name: "Place details", exact: true });
    await expect.element(savedPlace.getByRole("heading", { name: savedName, exact: true })).toBeVisible();
    await expect.poll(() => suiteOffer()?.layer).toBe("maps-place");
    expect(JSON.stringify(suiteOffer())).not.toContain(savedName);
    // spec/app/maps/index.md, "Story: Get directions"
    await expect.element(savedPlace.getByRole("button", { name: "Directions", exact: true })).toBeEnabled();
    // spec/app/maps/index.md, "The sheet can be raised or lowered in search, on a place and on directions"
    const placePane = savedPlace.element();
    const placeMap = placePane.parentElement;
    if (placeMap === null) throw new Error("Place details must be mounted in Maps");
    const resizePlace = savedPlace.getByRole("button", { name: "Resize place sheet", exact: true });
    const placeHeight = () => Number.parseFloat(getComputedStyle(placePane).height);
    const placeSettled = () => Math.abs(placePane.getBoundingClientRect().bottom - placeMap.getBoundingClientRect().bottom) <= 1;
    const placeResizeId = () => suiteOffer()?.controls.find(({ label }) => label === "Resize place sheet")?.id;
    const resizeInShortWindow = async (label: string, pane: Element) => {
      const height = () => Number.parseFloat(getComputedStyle(pane).height);
      const tall = height();
      await page.viewport(390, 427);
      await expect.poll(height).toBeLessThan(tall);
      const half = height();
      await actThin(label);
      expect(height()).toBeGreaterThan(half);
      await actThin(label);
      expect(height()).toBeLessThan(half);
      await actThin(label);
      expect(height()).toBe(half);
      await page.viewport(390, 844);
      await expect.poll(height).toBe(tall);
    };
    await expect.poll(() => placeSettled() ? placeResizeId() : undefined, { timeout: 4_000 }).toBeDefined();
    const halfPlace = placeHeight();
    const halfPlaceLayout = placePane.style.minHeight;
    const providerBeforeResize = maps.maps.asked.slice();
    const stalePlaceResize = placeResizeId() ?? "";
    expect(stalePlaceResize).not.toBe("");
    await resizePlace.click();
    await expect.poll(placeSettled).toBe(true);
    const fullPlace = placeHeight();
    expect(fullPlace).toBeGreaterThan(halfPlace);
    expect(suiteBridge()?.perform(stalePlaceResize)).toBe("refused");
    await actThin("Resize place sheet");
    expect(placeHeight()).toBeLessThan(fullPlace);
    expect(placeSettled()).toBe(true);
    await actThin("Resize place sheet");
    expect(placePane.style.minHeight).toBe(halfPlaceLayout);
    expect(placeHeight()).toBeCloseTo(halfPlace, 2);
    expect(placeSettled()).toBe(true);
    await resizeInShortWindow("Resize place sheet", placePane);
    expect(savedPlace.element()).toBe(placePane);
    await expect.element(savedPlace.getByRole("heading", { name: savedName, exact: true })).toBeVisible();
    expect(maps.maps.asked).toEqual(providerBeforeResize);
    expect([...maps.maps.watches]).toEqual(quietWatch);
    maps.maps.here = savedLocation;
    maps.platform.network.failing = false;
    const placeOffer = suiteOffer();
    expect(placeOffer?.controls.find(({ label }) => label === "Directions")).toMatchObject({ role: "button", id: expect.any(String) as unknown });
    const placeDirections = placeOffer?.controls.find(({ label }) => label === "Directions")?.id ?? "";
    await actThin("Directions");
    const origin = page.getByRole("textbox", { name: "Starting point", exact: true });
    await expect.element(origin).toBeEnabled();
    const askedRoutes = () => maps.maps.asked.filter(({ path }) => path === "/api/v1/maps/routes");
    const beforeTyping = askedRoutes();
    const directionsDraft = suiteOffer();
    expect(directionsDraft).toMatchObject({ view: "maps", layer: "maps-directions", controls: expect.arrayContaining([
      { role: "field", label: "Starting point", id: expect.any(String) as unknown },
      { role: "button", label: "Back to place", id: expect.any(String) as unknown },
    ]) as unknown });
    expect(suiteBridge()?.perform(placeDirections)).toBe("refused");
    const oldOrigin = directionsDraft?.controls.find(({ label }) => label === "Starting point")?.id ?? "";
    await origin.fill("Private origin draft");
    expect(suiteBridge()?.perform(oldOrigin, "43.73, 7.42")).toBe("refused");
    await expect.element(origin).toHaveValue("Private origin draft");
    expect(JSON.stringify(suiteOffer())).not.toMatch(/Private origin draft|Private lookout|43\.73/u);
    await actThin("Starting point", "43.73, 7.42");
    await expect.element(origin).toHaveValue("43.73, 7.42");
    expect(askedRoutes()).toEqual(beforeTyping);
    await origin.click();
    await userEvent.keyboard("{Enter}");
    const directions = page.getByRole("region", { name: "Directions", exact: true });
    // spec/app/maps/index.md, "The provider's routes are listed in order, and choosing one shows it and sends no new request"
    const routeChoices = directions.getByRole("group", { name: "Routes", exact: true });
    const recommended = routeChoices.getByRole("button", { name: /^Recommended, /u });
    const first = routeChoices.getByRole("button", { name: /^Alternative 1, /u });
    const second = routeChoices.getByRole("button", { name: /^Alternative 2, /u });
    await expect.element(recommended).toHaveAttribute("aria-pressed", "true");
    const routeOrder = routeChoices.element();
    const routeButtons = [recommended.element(), first.element(), second.element()];
    const activity = () => ({ routes: askedRoutes(), location: [...maps.maps.watches], guidance: maps.maps.guidance.session });
    const providerBefore = activity();
    first.element().scrollIntoView({ block: "nearest" });
    const routeOffer = suiteOffer();
    const oldChoice = routeOffer?.controls.find(({ label }) => label === "Alternative 1")?.id ?? "";
    expect(oldChoice).not.toBe("");
    expect(routeOffer).toMatchObject({ view: "maps", layer: "maps-directions", controls: expect.arrayContaining([
      { role: "toggle", label: "Alternative 1", id: expect.any(String) as unknown },
      { role: "toggle", label: "Alternative 2", id: expect.any(String) as unknown },
    ]) as unknown });
    expect(JSON.stringify(routeOffer)).not.toMatch(/650 m|950 m|1\.4 km|Private lookout|43\.73/u);
    await first.click();
    await expect.element(first).toHaveAttribute("aria-pressed", "true");
    await recommended.click();
    await expect.element(recommended).toHaveAttribute("aria-pressed", "true");
    expect(suiteBridge()?.perform(oldChoice)).toBe("refused");
    for (const [choice, label] of [[first, "Alternative 1"], [second, "Alternative 2"], [recommended, "Recommended"]] as const) {
      choice.element().scrollIntoView({ block: "nearest" });
      await actThin(label);
      await expect.element(choice).toHaveAttribute("aria-pressed", "true");
      expect(routeButtons.filter((button) => button.getAttribute("aria-pressed") === "true")).toEqual([choice.element()]);
      expect(suiteOffer()?.controls.find((control) => control.label === label)).toBeUndefined();
    }
    expect(routeChoices.element()).toBe(routeOrder);
    expect([recommended.element(), first.element(), second.element()]).toEqual(routeButtons);
    expect(activity()).toEqual(providerBefore);
    // spec/app/maps/index.md, "The sheet can be raised or lowered in search, on a place and on directions"
    const pane = directions.element();
    const positionedMap = pane.parentElement;
    if (positionedMap === null) throw new Error("Directions must be mounted in Maps");
    const resize = directions.getByRole("button", { name: "Resize directions sheet", exact: true });
    const shownHeight = () => Number.parseFloat(getComputedStyle(pane).height);
    const flushWithMap = () => Math.abs(pane.getBoundingClientRect().bottom - positionedMap.getBoundingClientRect().bottom) <= 1;
    const handle = () => suiteOffer()?.controls.find(({ label }) => label === "Resize directions sheet")?.id;
    await expect.element(resize).toBeEnabled();
    await expect.poll(flushWithMap).toBe(true);
    const grabber = resize.element();
    const half = shownHeight();
    const halfSize = pane.style.minHeight;
    expect(handle()).toBeDefined();
    await actThin("Resize directions sheet");
    expect(shownHeight()).toBeGreaterThan(half);
    expect(flushWithMap()).toBe(true);
    const full = shownHeight();
    const fullSize = pane.style.minHeight;
    const staleResize = handle() ?? "";
    expect(staleResize).not.toBe("");
    const ownerSizes: string[] = [];
    for (let press = 0; press < 3; press += 1) {
      const oldSize = pane.style.minHeight;
      await resize.click();
      await expect.poll(() => pane.style.minHeight).not.toBe(oldSize);
      await expect.poll(flushWithMap).toBe(true);
      ownerSizes.push(pane.style.minHeight);
    }
    const [peekSize] = ownerSizes;
    expect(peekSize).toBeTruthy();
    expect(new Set(ownerSizes).size).toBe(3);
    expect(ownerSizes.slice(1)).toEqual([halfSize, fullSize]);
    expect(shownHeight()).toBe(full);
    expect(suiteBridge()?.perform(staleResize)).toBe("refused");
    await actThin("Resize directions sheet");
    expect(pane.style.minHeight).toBe(peekSize);
    expect(shownHeight()).toBeLessThan(full);
    expect(flushWithMap()).toBe(true);
    await actThin("Resize directions sheet");
    expect(pane.style.minHeight).toBe(halfSize);
    expect(shownHeight()).toBe(half);
    expect(flushWithMap()).toBe(true);
    await resizeInShortWindow("Resize directions sheet", pane);
    expect(directions.element()).toBe(pane);
    expect(resize.element()).toBe(grabber);
    expect(routeChoices.element()).toBe(routeOrder);
    await expect.element(recommended).toHaveAttribute("aria-pressed", "true");
    expect(activity()).toEqual(providerBefore);
    const steps = directions.getByText("Steps", { exact: true });
    const instructions = directions.getByRole("list").getByText("Head north", { exact: true });
    await expect.element(steps).toBeVisible();
    steps.element().scrollIntoView({ block: "nearest" });
    const routed = askedRoutes();
    expect(routed.at(-1)?.body).toMatchObject({ from: { latitude: 43.73, longitude: 7.42 } });
    const priorSteps = suiteOffer()?.controls.find(({ label }) => label === "Steps")?.id;
    expect(priorSteps).toBeDefined();
    await steps.click();
    await expect.element(instructions).toBeVisible();
    expect(suiteBridge()?.perform(priorSteps ?? "")).toBe("refused");
    await actThin("Steps");
    await expect.element(instructions).not.toBeInTheDocument();
    await actThin("Steps");
    await expect.element(instructions).toBeVisible();
    expect(suiteOffer()).toMatchObject({ view: "maps", layer: "maps-directions", controls: expect.arrayContaining([{ role: "button", label: "Steps", id: expect.any(String) as unknown }]) as unknown });
    expect(JSON.stringify(suiteOffer())).not.toMatch(/Head north|Turn left|Private lookout|43\.73/u);
    expect([askedRoutes(), maps.maps.guidance.session]).toEqual([routed, undefined]);
    // spec/app/maps/index.md, "Story: Navigate"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    const staleSteps = suiteOffer()?.controls.find(({ label }) => label === "Steps")?.id;
    expect(staleSteps).toBeDefined();
    const startNavigation = directions.getByRole("button", { name: "Start", exact: true });
    await startNavigation.click();
    const end = page.getByRole("button", { name: "End navigation", exact: true });
    await expect.element(end).toBeEnabled();
    expect(suiteBridge()?.perform(staleSteps ?? "")).toBe("refused");
    const onlyGuidance = (layer: "maps-guidance" | "maps-arrived") => expect.poll(() => suiteBridge()?.read()).toEqual({
      offer: { protocol: "ai.alphacompute.screen.v1", view: "maps", layer, revision: expect.any(Number) as unknown, controls: [] },
    });
    await onlyGuidance("maps-guidance");
    await expect.poll(() => maps.maps.guidance.session).toBeDefined();
    await end.click();
    await expect.poll(() => maps.maps.guidance.session).toBeUndefined();
    await expect.poll(() => suiteOffer()?.layer).toBe("maps-directions");
    // spec/app/maps/index.md, "A fix goes to whoever holds the location"
    await expect.poll(() => maps.maps.watches.size).toBe(0);
    const backToPlace = () => suiteOffer()?.controls.find(({ label }) => label === "Back to place")?.id;
    await expect.poll(backToPlace).toBeDefined();
    const previousBack = backToPlace() ?? "";
    expect(previousBack).not.toBe("");
    await startNavigation.click();
    await expect.poll(() => maps.maps.guidance.session).toBeDefined();
    await expect.poll(() => maps.maps.watches.size).toBe(1);
    movePhone(maps.maps, destination.latitude, destination.longitude, 8, maps.now);
    await expect.poll(() => [maps.maps.guidance.session, maps.maps.watches.size]).toEqual([undefined, 0]);
    expect(suiteBridge()?.perform(previousBack)).toBe("refused");
    await onlyGuidance("maps-arrived");
    await end.click();
    await expect.poll(() => suiteOffer()?.layer).toBe("maps-directions");
    await expect.element(page.getByRole("button", { name: "Back to place", exact: true })).toBeEnabled();
    await expect.poll(backToPlace).toBeDefined();
    const backId = backToPlace() ?? "";
    await expectPlaceToSettle(backId);
    await expect.element(savedPlace.getByRole("heading", { name: savedName, exact: true })).toBeVisible();
    expect(suiteOffer()?.layer).toBe("maps-place");
    expect(JSON.stringify(suiteOffer())).not.toContain(savedName);
    expect([askedRoutes(), maps.maps.guidance.session]).toEqual([routed, undefined]);
    await actThin("Close place");
    expect(suiteOffer()?.layer).toBe("maps-browse");
    await actThin("Search");
    await expect.element(mapSearchControls().kinds).toBeVisible();
    expect(localStorage.getItem(savedKey)).toBe(savedPlaces);
    await mapsView.close();
  }, 30_000);

  it('Clears a map search in place (spec/app/maps/index.md, "Story: Search for a place")', async () => {
    await page.viewport(390, 844);
    const maps = { ...scene(), phone: true };
    maps.maps.here = undefined;
    maps.platform.network.failing = true;
    maps.maps.places.push(cloudPlace("test:station", "Hill Gas Station", 43.7305, 7.422));
    const { savedKey, savedPlaces, mapsView } = await openSavedMap(maps);
    await expect.poll(() => maps.maps.watches.size).toBe(1);
    const quietWatch = [...maps.maps.watches];
    await actThin("Search");
    const { mapsSearch, searchSheet, kinds } = mapSearchControls();
    const clearSearch = page.getByRole("button", { name: "Clear search", exact: true });
    await expect.element(kinds).toBeVisible();
    const openedSearch = searchSheet.element();
    // spec/app/maps/index.md, "Opening Maps with location already allowed and nothing chosen takes one fix quietly, once a visit"
    const categories = ["Coffee", "Food", "Gas", "Pharmacy", "Groceries", "Gym"];
    const chips = () => suiteOffer()?.controls.filter(({ label }) => categories.includes(label));
    const offeredKinds = categories.map((label) => ({ role: "button", label, id: expect.any(String) as unknown }));
    await expect.poll(chips).toEqual(offeredKinds);
    // spec/app/maps/index.md, "The sheet can be raised or lowered in search, on a place and on directions"
    const height = () => Number.parseFloat(getComputedStyle(openedSearch).height);
    const fullWindowHalf = height();
    await page.viewport(390, 520);
    await expect.poll(height).toBeLessThan(fullWindowHalf);
    const compactHalf = height();
    await actThin("Raise the search");
    expect(height()).toBeGreaterThan(compactHalf);
    await actThin("Lower the search");
    expect(height()).toBeLessThan(compactHalf);
    expect(suiteOffer()?.controls.some(({ label }) => label === "Recenter")).toBe(false);
    await actThin("Show half the search");
    expect(height()).toBe(compactHalf);
    await page.viewport(390, 844);
    await expect.poll(height).toBe(fullWindowHalf);
    await expect.poll(chips).toEqual(offeredKinds);
    expect([...maps.maps.watches]).toEqual(quietWatch);
    const requests = () => maps.maps.asked.filter(({ path }) => path === "/api/v1/maps/places/search");
    expect(requests()).toHaveLength(0);
    await actThin("Food");
    await expect.poll(() => maps.maps.watches.size).toBe(0);
    await expect.element(mapsSearch).toHaveValue("food");
    await expect.poll(requests).toMatchObject([{ body: { query: "food" } }]);
    await actThin("Clear search");
    await fillThin({ label: "Search Maps", value: "harbour", layer: "maps-search", role: "searchbox" });
    await mapsSearch.click();
    await userEvent.keyboard("{Enter}");
    const harbour = searchSheet.getByRole("button", { name: "Harbour Cafe", exact: true });
    await expect.element(harbour).toBeVisible();
    const searchActivity = () => ({
      provider: requests().length,
      coverage: maps.maps.coverageReads,
      location: [...maps.maps.watches],
    });
    const beforeClear = searchActivity();
    expect(requests()).toMatchObject([{ body: { query: "food" } }, { body: { query: "harbour" } }]);
    const searched = suiteOffer();
    expect(searched?.controls.find(({ label }) => label === "Clear search")?.id).toBeTypeOf("string");
    expect(JSON.stringify(searched)).not.toMatch(/harbour|private lookout|43\.73/iu);
    // spec/app/maps/index.md, "The sheet can be raised or lowered in search, on a place and on directions"
    const half = height();
    const raised = await actThin("Raise the search");
    expect(height()).toBeGreaterThan(half);
    await actThin("Lower the search");
    expect(height()).toBeLessThan(half);
    await actThin("Show half the search");
    expect(height()).toBe(half);
    expect(suiteBridge()?.perform(raised)).toBe("refused");
    await expect.element(mapsSearch).toHaveValue("harbour");
    await expect.element(harbour).toBeVisible();
    expect(searchActivity()).toEqual(beforeClear);
    await actThin("Clear search");
    await expect.element(clearSearch).not.toBeInTheDocument();
    await expect.element(mapsSearch).toHaveValue("");
    await expect.element(kinds).toBeVisible();
    await expect.element(harbour).not.toBeInTheDocument();
    await expect.element(searchSheet.getByRole("button", { name: "Search harbour", exact: true })).toBeVisible();
    expect(searchSheet.element()).toBe(openedSearch);
    await fillThin({ label: "Search Maps", value: "coffee", layer: "maps-search", role: "searchbox" });
    const retiredClear = suiteOffer()?.controls.find(({ label }) => label === "Clear search")?.id ?? "";
    expect(retiredClear).not.toBe("");
    await mapsSearch.fill("owner map replacement");
    expect(suiteBridge()?.perform(retiredClear)).toBe("refused");
    await expect.element(mapsSearch).toHaveValue("owner map replacement");
    const retiredResize = suiteOffer()?.controls.find(({ label }) => label === "Raise the search")?.id ?? "";
    expect(retiredResize).not.toBe("");
    await mapsSearch.fill("owner edited again");
    expect(suiteBridge()?.perform(retiredResize)).toBe("refused");
    expect(height()).toBe(half);
    await expect.element(mapsSearch).toHaveValue("owner edited again");
    await actThin("Clear search");
    await later(mapsView.alpha, 400);
    expect(searchActivity()).toEqual(beforeClear);
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    await expect.poll(chips).toEqual(offeredKinds);
    const gym = kinds.getByRole("button", { name: "Gym", exact: true }).element();
    const port = gym.closest<HTMLElement>("[data-screen-scrollport]");
    if (!port) throw new Error("The search sheet has no scrolling viewport");
    const clipped = chips()?.find(({ label }) => label === "Gym")?.id ?? "";
    expect(clipped).not.toBe("");
    const { maxHeight, paddingBottom } = port.style;
    const box = gym.getBoundingClientRect();
    try {
      port.style.paddingBottom = "0px";
      port.style.maxHeight = `${box.top + box.height / 2 - port.getBoundingClientRect().top}px`;
      const edge = port.getBoundingClientRect().bottom;
      expect(gym.getBoundingClientRect().top).toBeLessThan(edge);
      expect(gym.getBoundingClientRect().bottom).toBeGreaterThan(edge);
      expect(suiteBridge()?.perform(clipped)).toBe("refused");
      const visible = chips()?.map(({ label }) => label);
      expect(visible).toContain("Coffee");
      expect(visible).not.toContain("Gym");
    } finally {
      port.style.maxHeight = maxHeight;
      port.style.paddingBottom = paddingBottom;
    }
    const stale = chips()?.find(({ label }) => label === "Gas")?.id ?? "";
    expect(stale).not.toBe("");
    await mapsSearch.fill("private replacement");
    expect(suiteBridge()?.perform(stale)).toBe("refused");
    await expect.element(mapsSearch).toHaveValue("private replacement");
    expect(chips()).toEqual([]);
    await actThin("Clear search");
    await later(mapsView.alpha, 400);
    expect(searchActivity()).toEqual(beforeClear);
    const pressed = await actThin("Gas");
    expect(suiteBridge()?.perform(pressed)).toBe("refused");
    await expect.element(mapsSearch).toHaveValue("gas station");
    await expect.element(searchSheet.getByRole("button", { name: "Hill Gas Station", exact: true })).toBeVisible();
    expect(requests().slice(beforeClear.provider)).toMatchObject([{ body: { query: "gas station" } }]);
    expect(chips()).toEqual([]);
    expect(JSON.stringify(suiteOffer())).not.toMatch(/station|harbour|private|43\.73/iu);
    await actThin("Clear search");
    await expect.element(kinds).toBeVisible();
    expect(searchSheet.element()).toBe(openedSearch);
    expect(localStorage.getItem(savedKey)).toBe(savedPlaces);
    // spec/app/maps/index.md, "A result opens its place"
    await searchSheet.getByRole("button", { name: "Search harbour", exact: true }).click();
    await expect.element(harbour).toBeVisible();
    const rows = () => suiteOffer()?.controls.filter(({ label }) => label.startsWith("Open result in position "));
    const resultId = (position: number) => {
      const id = rows()?.find(({ label }) => label === `Open result in position ${position}`)?.id;
      if (!id) throw new Error(`Missing result in position ${position}`);
      return id;
    };
    await expect.poll(rows).toEqual([1, 2].map((position) => ({
      role: "button", label: `Open result in position ${position}`, id: expect.any(String) as unknown,
    })));
    expect(JSON.stringify(suiteBridge()?.read())).not.toMatch(privateMapDetails);
    const first = harbour.element();
    expect(port.contains(first)).toBe(true);
    const clippedResult = resultId(1);
    try {
      port.style.paddingBottom = `${port.clientHeight}px`;
      port.scrollTop = first.getBoundingClientRect().height / 2;
      const top = port.getBoundingClientRect().top;
      expect(first.getBoundingClientRect().top).toBeLessThan(top);
      expect(first.getBoundingClientRect().bottom).toBeGreaterThan(top);
      expect(suiteBridge()?.perform(clippedResult)).toBe("refused");
      expect(rows()?.map(({ label }) => label)).toEqual(["Open result in position 2"]);
    } finally {
      port.scrollTop = 0;
      port.style.paddingBottom = paddingBottom;
    }
    const edited = resultId(2);
    await mapsSearch.fill("43.73, 7.42");
    expect(suiteBridge()?.perform(edited)).toBe("refused");
    await expect.element(mapsSearch).toHaveValue("43.73, 7.42");
    await expect.element(harbour).toBeVisible();
    expect(rows()).toEqual([]);
    await mapsSearch.fill("harbour");
    await later(mapsView.alpha, 400);
    await expect.poll(() => rows()?.length).toBe(2);
    const second = searchSheet.getByRole("button", { name: gallery.name, exact: true }).element();
    const replaced = resultId(2);
    const renamed = { ...gallery, name: "Harbour Art Gallery" };
    // spec/app/maps/index.md, "Story: Let the agent help with Maps"
    // spec/app/maps/index.md, "The agent's search shows its cards in the conversation and leaves the screen alone"
    const beforeAgent = maps.maps.asked.length;
    expect(await refreshMapResult({ alpha: mapsView.alpha, world: maps, next: renamed })).toBe(second);
    const agentSearches = maps.maps.asked.slice(beforeAgent).filter(({ path }) => path === "/api/v1/maps/places/search");
    expect(agentSearches.map(({ body }) => body)).toContainEqual(expect.objectContaining({ query: renamed.name }));
    await expect.element(mapsSearch).toHaveValue("harbour");
    expect(suiteOffer()?.layer).toBe("maps-search");
    expect(suiteBridge()?.perform(replaced)).toBe("refused");
    expect(searchSheet.element()).toBe(openedSearch);
    expect(JSON.stringify(suiteBridge()?.read())).not.toMatch(privateMapDetails);
    const current = resultId(2);
    expect(await refreshMapResult({ alpha: mapsView.alpha, world: maps, next: { ...cafe, name: "Harbour Corner Cafe" } })).toBe(first);
    const details = await expectPlaceToSettle(current);
    expect(suiteBridge()?.perform(current)).toBe("refused");
    await expect.element(details.getByRole("heading", { name: renamed.name, exact: true })).toBeVisible();
    expect(suiteOffer()?.layer).toBe("maps-place");
    expect(JSON.stringify(suiteBridge()?.read())).not.toMatch(privateMapDetails);
    await actThin("Close place");
    await expect.element(mapsSearch).toHaveValue("harbour");
    await expect.element(searchSheet.getByRole("button", { name: renamed.name, exact: true })).toBeVisible();
    await actThin("Clear search");
    await expect.element(kinds).toBeVisible();
    expect(localStorage.getItem(savedKey)).toBe(savedPlaces);
    await actThin("Back");
    expect(suiteOffer()?.layer).toBe("maps-browse");
    await expect.element(page.getByRole("button", { name: "Search", exact: true })).toBeEnabled();
    const browseField = mapsSearch.element();
    const staleSearch = suiteOffer()?.controls.find(({ label }) => label === "Search Maps")?.id;
    expect(staleSearch).toBeDefined();
    await page.getByRole("button", { name: "Search", exact: true }).click();
    await expect.element(searchSheet).toBeVisible();
    await page.getByRole("button", { name: "Back", exact: true }).click();
    await expect.element(searchSheet).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(staleSearch ?? "", "stale")).toBe("refused");
    await expect.element(mapsSearch).toHaveValue("");
    const previous = requests().length;
    await fillThin({ label: "Search Maps", value: "harbour", layer: "maps-browse", role: "searchbox" });
    expect(mapsSearch.element()).toBe(browseField);
    expect(suiteOffer()?.layer).toBe("maps-search");
    await later(mapsView.alpha, 400);
    await expect.element(searchSheet.getByRole("button", { name: renamed.name, exact: true })).toBeVisible();
    expect(requests().slice(previous)).toMatchObject([{ body: { query: "harbour" } }]);
    expect(JSON.stringify(suiteBridge()?.read())).not.toMatch(privateMapDetails);
    await mapsView.alpha.back();
    await expect.element(searchSheet).not.toBeInTheDocument();
    await expect.element(mapsSearch).toHaveValue("");
    await fillThin({ label: "Search Maps", value: "43.73, 7.42", layer: "maps-browse", role: "searchbox" });
    await later(mapsView.alpha, 400);
    expect(requests()).toHaveLength(previous + 1);
    await mapsView.close();
  }, 30_000);

  it('Keeps a signed-out map search and place draft private (spec/app/maps/index.md, "Story: Search for a place")', async () => {
    await page.viewport(390, 844);
    const { savedKey, savedName, savedPlaces } = seedSavedPlace();
    const signedOut = { ...scene(), phone: true, signedIn: false };
    await openOver(fakeWorld(signedOut), only("view:Maps", "notice"), { world: signedOut, surface: { mode: "app", view: "Maps" } });
    await expect.element(page.getByRole("button", { name: "Sign in", exact: true })).toBeVisible();
    const locationDisclosure = page.getByRole("button", { name: "Continue", exact: true });
    await expect.poll(() => locationDisclosure.query() !== null || suiteOffer()?.layer === "maps-browse").toBe(true);
    if (locationDisclosure.query() !== null) {
      expect(suiteOffer()).toBeUndefined();
      await locationDisclosure.click();
    }
    expect(suiteOffer()?.controls.some(({ label }) => label === "Sign in" || label === "My location")).toBe(false);
    const { mapsSearch, kinds } = mapSearchControls();
    await fillThin({ label: "Search Maps", value: "offline query", layer: "maps-browse", role: "searchbox" });
    await fillThin({ label: "Search Maps", value: "fixture result", layer: "maps-search", role: "searchbox" });
    await actThin("Clear search");
    await expect.element(mapsSearch).toHaveValue("");
    await expect.element(kinds).toBeVisible();
    expect(suiteOffer()?.controls.some(({ label }) => label === "Gas")).toBe(false);
    expect(signedOut.maps.asked.filter(({ path }) => path.includes("search"))).toEqual([]);

    // spec/app/maps/index.md, "Story: Look at a place"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    const coordinates = "43.73, 7.42";
    await actThin("Search Maps", coordinates);
    await page.getByRole("searchbox", { name: "Search Maps", exact: true }).click();
    await userEvent.keyboard("{Enter}");
    const place = page.getByRole("region", { name: "Place details", exact: true });
    await expect.element(place.getByRole("button", { name: "Rename place", exact: true })).toBeVisible();
    await expect.poll(() => suiteOffer()?.layer).toBe("maps-place");
    const card = place.element();
    if (!(card instanceof HTMLElement)) throw new Error("Missing place card");
    const earlyShare = suiteOffer()?.controls.find(({ label }) => label === "Share")?.id;
    expect(earlyShare).toBeDefined();
    card.style.translate = "0 12px";
    try {
      expect(suiteBridge()?.perform(earlyShare ?? "")).toBe("refused");
      expect(suiteOffer()).toBeUndefined();
    } finally {
      card.style.removeProperty("translate");
    }
    const details = suiteOffer();
    expect(details).toMatchObject({ view: "maps", layer: "maps-place" });
    expect(details?.controls.map(({ label }) => label).sort()).toEqual(["Back", "Close place", "Rename place", "Resize place sheet", "Share"]);
    const staleRename = details?.controls.find(({ label }) => label === "Rename place")?.id ?? "";
    const staleBack = details?.controls.find(({ label }) => label === "Back")?.id ?? "";
    expect(staleBack).not.toBe("");
    const openShare = await actThin("Share");
    await expect.element(page.getByRole("button", { name: "Close share", exact: true })).toBeVisible();
    const share = suiteBridge()?.read();
    expect(share?.offer?.layer).toBe("maps-share");
    expect(share?.offer?.controls).toEqual([{ role: "button", label: "Close share", id: expect.any(String) as unknown }]);
    expect(share?.reviewOffer).toBeUndefined();
    expect(JSON.stringify(share)).not.toMatch(/Dropped pin|43\.73|7\.42|Copy link|Email/);
    expect(suiteBridge()?.perform(staleBack)).toBe("refused");
    const closeShare = await actThin("Close share");
    expect(place.element()).toBe(card);
    expect(suiteBridge()?.perform(openShare)).toBe("refused");
    await place.getByRole("button", { name: "Share", exact: true }).click();
    await expect.element(page.getByRole("button", { name: "Close share", exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(closeShare)).toBe("refused");
    await page.getByRole("button", { name: "Close share", exact: true }).click();
    expect(suiteBridge()?.perform(staleRename)).toBe("refused");

    await actThin("Rename place");
    const name = place.getByRole("textbox", { name: "Place name", exact: true });
    await expect.element(name).toHaveValue("Dropped pin");
    const exactName = () => {
      const draft = suiteOffer();
      expect(draft).toMatchObject({ view: "maps", layer: "maps-place-name" });
      expect(draft?.controls.map(({ label }) => label).sort()).toEqual(["Cancel", "Place name"]);
      const fill = draft?.controls.find(({ label }) => label === "Place name");
      expect(fill).toMatchObject({ role: "field", consequence: "destructive", id: expect.any(String) as unknown });
      return fill?.id ?? "";
    };
    const previous = "Owner's draft name";
    const value = "Landmark draft";
    await name.fill(previous);
    const changed = exactName();
    expect(suiteBridge()?.perform(changed, value)).toBe("refused");
    await expect.element(name).toHaveValue(previous);
    await name.fill("Changed");
    await name.fill(previous);
    expect(suiteBridge()?.perform(changed, value, true)).toBe("refused");

    const accepted = exactName();
    expect(suiteBridge()?.perform(accepted, value, true)).toBe("applied");
    await expect.element(name).toHaveValue(value);
    expect(suiteBridge()?.perform(accepted, value, true)).toBe("refused");
    const projection = JSON.stringify(suiteOffer());
    for (const privateText of [coordinates, previous, value, "Dropped pin", savedName]) expect(projection).not.toContain(privateText);

    const staleDraft = exactName();
    await actThin("Cancel");
    await expect.element(name).not.toBeInTheDocument();
    await expect.element(place.getByRole("heading", { name: "Dropped pin", exact: true })).toBeVisible();
    await actThin("Rename place");
    expect(suiteBridge()?.perform(staleDraft, value, true)).toBe("refused");
    await expect.element(name).toHaveValue("Dropped pin");
    await actThin("Cancel");
    await actThin("Close place");
    expect(suiteOffer()?.layer).toBe("maps-search");
    expect(signedOut.maps.asked.filter(({ path }) => path.includes("/places/") || path.includes("/routes"))).toEqual([]);
    expect(localStorage.getItem(savedKey)).toBe(savedPlaces);
  }, 30_000);

  it('Works Launcher Map credits (spec/app/maps/credits.md, "Story: See the map for what I am looking at")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    world.maps.here = { latitude: 43.741, longitude: 7.431, accuracy: 8 };
    holdHomeRole(world);
    const operation = { type: "screen_press", label: "Map credits" } as const;
    const review = textReview(world.notes.owner, "launcher-map-credits-unused", operation);
    world.telephony.textReview = review;
    const fetchFromPage = window.fetch.bind(window);
    window.fetch = (input, init) => (input instanceof Request ? input.url : String(input)) === "https://tiles.openfreemap.org/styles/bright"
      // eslint-disable-next-line design-system/no-literal-colors -- MapLibre GL style JSON test fixture
      ? Promise.resolve(Response.json({ version: 8, sources: {}, layers: [{ id: "land", type: "background", paint: { "background-color": "rgb(203, 224, 192)" } }] }))
      : fetchFromPage.call(window, input, init);
    try {
      const { alpha } = await open(world, only("home", "assistant", "notice", "view:Maps"));
      await coverLifted(alpha);
      await setAskFirst(alpha, false);
      await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Maps" })));
      const map = page.getByRole("application", { name: "Map", exact: true });
      const credits = page.getByRole("button", { name: "Map credits", exact: true });
      const panel = page.getByRole("dialog", { name: "Map credits", exact: true });
      await expect.element(credits).toBeEnabled();
      await expect.element(page.getByRole("link", { name: "OpenFreeMap", exact: true })).toBeVisible();
      const drawn = map.element();
      const canvas = drawn.querySelector("canvas.maplibregl-canvas");
      expect(canvas).toBeInstanceOf(HTMLCanvasElement);
      const trigger = credits.element();
      await credits.click();
      await expect.element(panel).toBeVisible();
      await expect.element(panel.getByText("Routes share selected points", { exact: true })).toBeVisible();
      const original = panel.element();
      const ask = page.getByRole("region", { name: "Ask Alpha", exact: true });
      await ask.getByRole("button", { name: "Open conversation" }).click();
      const composer = ask.getByRole("textbox", { name: "Message Alpha", exact: true });
      world.ask.metadata = [];
      const request = async (id: string, label: string = operation.label) => {
        world.ask.nextReplyChunks = ["Working on this map."];
        world.ask.nextActions = proposeDirect(world, review, id, { type: "screen_press", label });
        await composer.fill(`Press ${label}`);
        await ask.getByRole("button", { name: "Send", exact: true }).click();
      };
      const mapActivity = () => ({ coverage: world.maps.coverageReads, asked: [...world.maps.asked], location: [...world.maps.watches] });
      const expectPrivateCredits = () => {
        const metadata = world.ask.metadata?.at(-1);
        expect(metadata).toMatchObject({ screen: { view: "maps", controls: expect.arrayContaining([
          { role: "button", label: "Map credits" },
        ]) as unknown } });
        expect(JSON.stringify(metadata)).not.toMatch(/OpenFreeMap|OpenMapTiles|OpenStreetMap|Map data from the test provider|Test search|receive searches and route points|Routes share selected points/u);
      };
      const activity = mapActivity();
      const applied = (step: string): unknown => expect.objectContaining({ outcome: "applied", operationId: `launcher-${step}` });
      const creditsReceipts = [applied("map-credits-close"), applied("map-credits-open")];
      const searchReceipts = [...creditsReceipts, applied("map-fill")];
      const resultReceipts = [...searchReceipts, applied("map-current-result")];
      await request("launcher-map-credits-close");
      await expect.poll(() => world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "maps", layer: "maps-credits", text: "Map credits",
        controls: [{ role: "button", label: "Map credits" }] } });
      expectPrivateCredits();
      await deviceReceipts(alpha, review).toEqual([applied("map-credits-close")]);
      expect(original.isConnected).toBe(false);
      await expect.element(credits).toHaveAttribute("aria-expanded", "false");
      await request("launcher-map-credits-open");
      await deviceReceipts(alpha, review).toEqual(creditsReceipts);
      await expect.element(panel).toBeVisible();
      expect(panel.element()).not.toBe(original);
      expectPrivateCredits();
      const previousReads = review.pendingReads;
      let replacement: Element | undefined;
      await withHeldProposals(alpha, review, async () => {
        await request("launcher-map-credits-retired");
        await expect.poll(() => review.pendingReads).toBeGreaterThan(previousReads);
        const retired = panel.element();
        await userEvent.keyboard("{Escape}");
        await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
        expect(panel.element()).toBe(retired);
        await credits.click();
        await expect.element(panel).not.toBeInTheDocument();
        await credits.click();
        await expect.element(panel).toBeVisible();
        replacement = panel.element();
        expect(replacement).not.toBe(retired);
      });
      expect(review.claims).not.toContain("launcher-map-credits-retired");
      expect(panel.element()).toBe(replacement);
      expect([map.element(), drawn.querySelector("canvas.maplibregl-canvas"), credits.element(), mapActivity()]).toEqual([drawn, canvas, trigger, activity]);
      // spec/app/maps/index.md, "A result opens its place"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
      await credits.click();
      await expect.element(panel).not.toBeInTheDocument();
      const { mapsSearch, searchSheet } = mapSearchControls();
      await ask.getByRole("button", { name: "Open conversation" }).click();
      world.ask.nextReplyChunks = ["Searching the map."];
      world.ask.nextActions = proposeDirect(world, review, "launcher-map-fill", { type: "screen_fill", label: "Search Maps", value: "harbour" });
      await composer.fill("Fill Search Maps with harbour");
      await ask.getByRole("button", { name: "Send", exact: true }).click();
      await deviceReceipts(alpha, review).toEqual(searchReceipts);
      await expect.element(mapsSearch).toHaveValue("harbour");
      await userEvent.keyboard("{Escape}");
      await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
      await later(alpha, 400);
      const row = searchSheet.getByRole("button", { name: gallery.name, exact: true });
      await expect.element(row).toBeVisible();
      const mounted = row.element();
      const result = "Open result in position 2";
      const renamed = { ...gallery, name: "Harbour City Gallery" };
      const place = page.getByRole("region", { name: "Place details", exact: true });
      await ask.getByRole("button", { name: "Open conversation" }).click();
      const reads = review.pendingReads;
      await withHeldProposals(alpha, review, async () => {
        await request("launcher-map-replaced-result", result);
        await expect.poll(() => review.pendingReads).toBeGreaterThan(reads);
        expect(world.ask.metadata?.at(-1)).toMatchObject({ observation: { location: { latitude: 43.741, longitude: 7.431 } } });
        expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "maps", controls: expect.arrayContaining([
          { role: "button", label: "Open result in position 1" }, { role: "button", label: result },
        ]) as unknown } });
        expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toMatch(privateMapDetails);
        expect(await refreshMapResult({ alpha, world, next: renamed })).toBe(mounted);
      });
      expect(review.claims).not.toContain("launcher-map-replaced-result");
      await expect.element(place).not.toBeInTheDocument();
      await expect.element(mapsSearch).toHaveValue("harbour");
      await request("launcher-map-current-result", result);
      await deviceReceipts(alpha, review).toEqual(resultReceipts);
      expect(JSON.stringify(world.ask.metadata.at(-1))).not.toMatch(privateMapDetails);
      await expect.element(place.getByRole("heading", { name: renamed.name, exact: true })).toBeVisible();
      await expect.element(searchSheet).not.toBeInTheDocument();
      const card = place.element();
      await expect.element(credits).toBeEnabled();
      await request("launcher-place-credits-open");
      await deviceReceipts(alpha, review).toContainEqual(applied("place-credits-open"));
      expectPrivateCredits();
      expect(world.ask.metadata.at(-1)).toMatchObject({ screen: { controls: expect.arrayContaining([
        { role: "button", label: "Close place" },
      ]) as unknown } });
      expect(JSON.stringify(world.ask.metadata.at(-1))).not.toMatch(privateMapDetails);
      await expect.element(panel).toBeVisible();
      await request("launcher-place-credits-close");
      await deviceReceipts(alpha, review).toEqual([...resultReceipts, applied("place-credits-open"), applied("place-credits-close")]);
      await expect.element(panel).not.toBeInTheDocument();
      expect(place.element()).toBe(card);
      expect(drawn.querySelector("canvas.maplibregl-canvas")).toBe(canvas);
      expectPrivateCredits();
      expect(JSON.stringify(world.ask.metadata.at(-1))).not.toMatch(privateMapDetails);
    } finally {
      window.fetch = fetchFromPage;
    }
  }, 30_000);

  it('Maps credits (spec/app/maps/credits.md, "Story: See the map for what I am looking at")', async () => {
    // spec/app/maps/connection.md, "Story: See the map"
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    const unavailable = () => new Response(null, { status: 503 });
    const mapStyle = () => Response.json({
      version: 8, sources: {}, layers: [{ id: "land", type: "background", paint: { "background-color": ["rgb", 203, 224, 192] } }],
    });
    const ownerRetry = Promise.withResolvers<Response>();
    const failed = Promise.withResolvers<Response>();
    const drawn = Promise.withResolvers<Response>();
    let answer = () => Promise.resolve(unavailable());
    let styles = 0;
    const originalFetch = Object.getOwnPropertyDescriptor(window, "fetch");
    const fetchFromPage = window.fetch.bind(window);
    window.fetch = (input, init) => {
      const url = input instanceof Request ? input.url : String(input);
      if (url !== "https://tiles.openfreemap.org/styles/bright") return fetchFromPage(input, init);
      styles += 1;
      return answer();
    };
    try {
      const { alpha } = await openOver(fakeWorld(world), only("view:Maps", "notice"), { world, surface: { mode: "app", view: "Maps" } });
      const parent = page.getByRole("region", { name: "Maps", exact: true });
      const map = page.getByRole("application", { name: "Map", exact: true });
      const retry = page.getByRole("button", { name: "Retry map", exact: true });
      const handle = () => suiteOffer()?.controls.find(({ label }) => label === "Retry map")?.id;
      const recenter = () => suiteOffer()?.controls.find(({ label }) => label === "Recenter")?.id;
      await expect.element(retry).toBeEnabled();
      await expect.poll(() => styles).toBeGreaterThan(0);
      await expect.poll(handle, { timeout: 4_000 }).toBeDefined();
      expect(recenter()).toBeUndefined();
      const before = () => ({ coverage: world.maps.coverageReads, asked: [...world.maps.asked], location: [...world.maps.watches] });
      const activity = before();
      const section = parent.element();
      const mounted = map.element();
      answer = () => ownerRetry.promise;
      const held = handle() ?? "";
      const ownerRequested = styles;
      await retry.click();
      await expect.poll(() => styles).toBeGreaterThan(ownerRequested);
      await expect.element(retry).not.toBeInTheDocument();
      ownerRetry.resolve(unavailable());
      await expect.element(retry).toBeEnabled();
      expect(handle()).toBeDefined();
      expect(suiteBridge()?.perform(held)).toBe("refused");

      answer = () => failed.promise;
      const offered = suiteOffer();
      const unsuccessful = offered?.controls.find(({ label }) => label === "Retry map")?.id ?? "";
      const started = styles;
      expect(offered).toMatchObject({ view: "maps", layer: "maps-browse" });
      expect(suiteBridge()?.perform(unsuccessful)).toBe("pending");
      await expect.poll(() => styles).toBeGreaterThan(started);
      expect(suiteBridge()?.status(unsuccessful)).toBe("pending");
      failed.resolve(unavailable());
      await expect.element(retry).toBeEnabled();
      await expect.poll(() => suiteBridge()?.status(unsuccessful), { timeout: 5_000 }).toBe("uncertain");
      expect(suiteBridge()?.perform(unsuccessful)).toBe("refused");

      answer = () => drawn.promise;
      const previous = mounted.querySelector("canvas.maplibregl-canvas");
      const success = handle() ?? "";
      const requested = styles;
      expect(previous).toBeInstanceOf(HTMLCanvasElement);
      expect(suiteBridge()?.perform(success)).toBe("pending");
      await expect.poll(() => styles).toBeGreaterThan(requested);
      await expect.poll(() => {
        const canvas = mounted.querySelector("canvas.maplibregl-canvas");
        return canvas !== null && canvas !== previous;
      }).toBe(true);
      expect(suiteBridge()?.status(success)).toBe("pending");
      // spec/app/maps/credits.md, "The credits panel opens from the badge or the information button of a drawn surface"
      const credits = page.getByRole("button", { name: "Map credits", exact: true });
      expect(credits.query()).toBeNull();
      drawn.resolve(mapStyle());
      await expect.poll(() => suiteBridge()?.status(success)).toBe("applied");
      await expect.element(retry).not.toBeInTheDocument();
      expect(parent.element()).toBe(section);
      expect(map.element()).toBe(mounted);
      expect(previous?.isConnected).toBe(false);
      const replacement = mounted.querySelector<HTMLCanvasElement>("canvas.maplibregl-canvas");
      expect(replacement?.width).toBeGreaterThan(0);
      expect(replacement?.height).toBeGreaterThan(0);
      const panel = page.getByRole("dialog", { name: "Map credits", exact: true });
      await expect.element(credits).toBeEnabled();
      const toggle = credits.element();
      await actThin("Map credits");
      await expect.element(panel).toBeVisible();
      await expect.element(credits).toHaveAttribute("aria-expanded", "true");
      expect(suiteOffer()).toMatchObject({ view: "maps", layer: "maps-credits", controls: [{ role: "button", label: "Map credits" }] });
      expect(seeScreen(document)?.text).not.toContain("receive searches and route points");
      const oldClose = suiteOffer()?.controls.find(({ label }) => label === "Map credits")?.id ?? "";
      expect(oldClose).not.toBe("");
      await credits.click();
      await expect.element(panel).not.toBeInTheDocument();
      await credits.click();
      await expect.element(panel).toBeVisible();
      expect(suiteBridge()?.perform(oldClose)).toBe("refused");
      await actThin("Map credits");
      await expect.element(panel).not.toBeInTheDocument();
      await expect.element(credits).toHaveAttribute("aria-expanded", "false");
      expect(suiteOffer()?.layer).toBe("maps-browse");
      expect(credits.element()).toBe(toggle);
      expect(map.element()).toBe(mounted);
      expect(mounted.querySelector("canvas.maplibregl-canvas")).toBe(replacement);
      expect(before()).toEqual(activity);

      // spec/app/maps/index.md, "Story: Use my location"; spec/app/maps/index.md, "A fix goes to whoever holds the location"
      const dot = map.getByRole("img", { name: "Your location", exact: true });
      const recenterAt = async (latitude: number, longitude: number) => {
        await expect.poll(recenter).toBeDefined();
        world.maps.here = undefined;
        const ticket = recenter() ?? "";
        expect(suiteBridge()?.perform(ticket)).toBe("pending");
        await expect.poll(() => world.maps.watches.size).toBe(1);
        expect(suiteBridge()?.status(ticket)).toBe("pending");
        movePhone(world.maps, latitude, longitude, 8, world.now);
        await expect.poll(() => suiteBridge()?.status(ticket), { timeout: 5_000 }).toBe("applied");
        await expect.poll(() => world.maps.watches.size).toBe(0);
        await expect.element(dot).toBeVisible();
        await expect.poll(() => {
          const phone = centerOf(dot.element());
          const centre = centerOf(mounted);
          return Math.hypot(phone.x - centre.x, phone.y - centre.y);
        }).toBeLessThanOrEqual(1);
        expect(mounted.querySelector("canvas.maplibregl-canvas")).toBe(replacement);
        expect(JSON.stringify(suiteOffer())).not.toMatch(/43\.7|7\.4|latitude|longitude/u);
      };
      await recenterAt(43.742, 7.435);
      const replaced = recenter() ?? "";
      expect(replaced).not.toBe("");
      world.maps.here = undefined;
      await page.getByRole("button", { name: "Recenter", exact: true }).click();
      await expect.poll(() => world.maps.watches.size).toBe(1);
      movePhone(world.maps, 43.735, 7.415, 8, world.now);
      await expect.poll(() => world.maps.watches.size).toBe(0);
      expect(suiteBridge()?.perform(replaced)).toBe("refused");

      // spec/app/maps/index.md, "Story: Search for a place"
      await actThin("Search");
      const { mapsSearch, searchSheet } = mapSearchControls();
      expect(recenter()).toBeUndefined();
      await actThin("Raise the search");
      expect(recenter()).toBeUndefined();
      await actThin("Lower the search");
      await recenterAt(43.736, 7.419);
      await expect.element(mapsSearch).toHaveValue("");
      expect(centerOf(dot.element()).y).toBeLessThan(searchSheet.element().getBoundingClientRect().top);
      const beforeTyping = recenter() ?? "";
      expect(beforeTyping).not.toBe("");
      await mapsSearch.fill("owner edit");
      expect(suiteBridge()?.perform(beforeTyping)).toBe("refused");
      expect(recenter()).toBeUndefined();
      await actThin("Show half the search");
      await fillThin({ label: "Search Maps", value: "harbour", layer: "maps-search", role: "searchbox" });
      await mapsSearch.click();
      await userEvent.keyboard("{Enter}");
      const result = searchSheet.getByRole("button", { name: "Harbour Cafe", exact: true });
      await expect.element(result).toBeVisible();
      const searchActivity = before();
      const field = mapsSearch.element();
      const sheet = searchSheet.element();
      const recent = result.element();
      const searchOffer = suiteOffer();
      expect(searchOffer?.layer).toBe("maps-search");
      expect(searchOffer?.controls.some(({ label }) => label === "Recenter")).toBe(false);
      expect(JSON.stringify(searchOffer)).not.toMatch(/harbour|openfreemap|43\.73/iu);
      await actThin("Map credits");
      await expect.element(panel).toBeVisible();
      const creditsOffer = suiteOffer();
      expect(creditsOffer).toMatchObject({ layer: "maps-credits", controls: [{ role: "button", label: "Map credits" }] });
      expect(JSON.stringify(creditsOffer)).not.toMatch(/harbour|openfreemap|43\.73/iu);
      await actThin("Map credits");
      await expect.element(panel).not.toBeInTheDocument();
      expect(suiteOffer()?.layer).toBe("maps-search");
      expect(mapsSearch.element()).toBe(field);
      await expect.element(mapsSearch).toHaveValue("harbour");
      expect(searchSheet.element()).toBe(sheet);
      expect(result.element()).toBe(recent);
      expect(mounted.querySelector("canvas.maplibregl-canvas")).toBe(replacement);
      expect(before()).toEqual(searchActivity);
      const oldOpen = suiteOffer()?.controls.find(({ label }) => label === "Map credits")?.id ?? "";
      expect(oldOpen).not.toBe("");
      await mapsSearch.fill("owner edit");
      expect(suiteBridge()?.perform(oldOpen)).toBe("refused");
      await expect.element(panel).not.toBeInTheDocument();
      await expect.element(mapsSearch).toHaveValue("owner edit");
      await actThin("Clear search");
      await expect.element(searchSheet.getByRole("button", { name: "Search harbour", exact: true })).toBeVisible();
      expect(before()).toEqual(searchActivity);
      await searchSheet.getByRole("button", { name: "Search harbour", exact: true }).click();
      await expect.element(result).toBeVisible();
      await actThin("Open result in position 1");
      const place = page.getByRole("region", { name: "Place details", exact: true });
      await expect.element(place.getByRole("heading", { name: "Harbour Cafe", exact: true })).toBeVisible();
      const card = place.element();
      await expect.poll(() => Math.abs(card.getBoundingClientRect().bottom - section.getBoundingClientRect().bottom)).toBeLessThanOrEqual(1);
      const placeActivity = before();
      const placeOffer = suiteOffer();
      expect(placeOffer?.layer).toBe("maps-place");
      expect(placeOffer?.controls.map(({ label }) => label)).toEqual(expect.arrayContaining(["Close place", "Map credits"]));
      expect(JSON.stringify(placeOffer)).not.toMatch(privateMapDetails);
      await actThin("Map credits");
      await expect.element(panel).toBeVisible();
      expect(suiteOffer()).toMatchObject({ layer: "maps-credits", controls: [{ role: "button", label: "Map credits" }] });
      const closeCredits = await actThin("Map credits");
      await expect.element(panel).not.toBeInTheDocument();
      expect(place.element()).toBe(card);
      expect(mounted.querySelector("canvas.maplibregl-canvas")).toBe(replacement);
      expect(before()).toEqual(placeActivity);
      expect(suiteBridge()?.perform(closeCredits)).toBe("refused");
      const returned = suiteOffer();
      expect(returned?.layer).toBe("maps-place");
      const staleCredits = returned?.controls.find(({ label }) => label === "Map credits")?.id ?? "";
      expect(staleCredits).not.toBe("");
      await actThin("Back");
      await expect.element(result).toBeVisible();
      expect(suiteBridge()?.perform(staleCredits)).toBe("refused");
      await expect.element(panel).not.toBeInTheDocument();
      await actThin("Clear search");
      // spec/app/maps/index.md, "What Android reports about location is taken at once; guidance without it ends"
      await actThin("Back");
      const maps = mapsArea.runtime(alpha);
      const grantLocation = MapScreen.use((machine) => machine.send({ type: "observeLocation", grant: "Granted" }));
      for (const revoke of ["before the press", "before the watch"]) {
        await expect.poll(recenter).toBeDefined();
        const request = recenter() ?? "";
        const network = [...world.platform.network.asked];
        if (revoke === "before the press") world.maps.allowed = "denied";
        else world.maps.permissionRead = () => {
          delete world.maps.permissionRead;
          world.maps.allowed = "prompt";
          return Promise.resolve();
        };
        expect(suiteBridge()?.perform(request)).toBe("pending");
        const grant = revoke === "before the press" ? "Denied" : "Unasked";
        await expect.poll(() => maps.runPromise(MapScreen.use((machine) => machine.get()))).toMatchObject({
          link: { locator: "Nobody", prompting: false, location: { grant } },
        });
        await expect.poll(() => seeScreen(document)?.controls.some(({ control }) => control.label === "Recenter")).toBe(false);
        await later(alpha, 5_000);
        await expect.poll(() => suiteBridge()?.status(request), { timeout: 5_000 }).toBe("uncertain");
        expect(suiteBridge()?.perform(request)).toBe("refused");
        expect(recenter()).toBeUndefined();
        expect(world.maps.watches.size).toBe(0);
        expect(world.platform.network.asked).toEqual(network);
        expect(world.settings.opened).not.toContain("location");
        world.maps.allowed = "granted";
        await maps.runPromise(grantLocation);
      }
      await expect.poll(recenter).toBeDefined();
      const revoked = recenter() ?? "";
      expect(revoked).not.toBe("");
      world.maps.allowed = "denied";
      await maps.runPromise(MapScreen.use((machine) => machine.send({ type: "observeLocation", grant: "Denied" })));
      await expect.poll(() => seeScreen(document)?.controls.some(({ control }) => control.label === "Recenter")).toBe(false);
      expect(suiteBridge()?.perform(revoked)).toBe("refused");
      expect(recenter()).toBeUndefined();
      expect(world.settings.opened).not.toContain("location");
      expect(world.maps.watches.size).toBe(0);
    } finally {
      ownerRetry.resolve(unavailable());
      failed.resolve(unavailable());
      drawn.resolve(mapStyle());
      if (originalFetch) Object.defineProperty(window, "fetch", originalFetch);
      else window.fetch = fetchFromPage;
    }
  }, 30_000);

  // spec/app/camera/index.md, "Focus is written to the lens one tap at a time, and only for the newest tap"
  it('Suite Camera controls (spec/app/camera/index.md, "Story: Take photos and videos")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    const { alpha } = await openOver(fakeWorld(world), only("view:Camera", "notice"), { world, surface: { mode: "app", view: "Camera" } });
    const runtime = camera.runtime(alpha);
    const video = page.getByRole("radio", { name: "Video mode", exact: true });
    const photo = page.getByRole("radio", { name: "Photo mode", exact: true });
    const flashOn = page.getByRole("radio", { name: "Flash on", exact: true });
    const bridge = suiteBridge();
    const id = (label: string) => suiteOffer()?.controls.find((control) => control.label === label)?.id;
    await expect.element(video).toBeEnabled();
    await expect.element(flashOn).toBeEnabled();
    await expect.element(page.getByRole("button", { name: "Open last photo", exact: true })).toBeEnabled();
    const before = await runtime.runPromise(Camera.use((machine) => machine.get()));
    const focusLabel = "Focus at center";
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual([focusLabel, "Flash off", "Flash auto", "Flash on", "Switch to front camera", "Zoom 1x", "Zoom 2x", "Zoom 5x", "Video mode", "Photo mode", "Open last photo"]);
    expect(id("Flash off")).toBeUndefined();
    const finder = page.getByRole("button", { name: "Viewfinder. Tap to focus or pinch to zoom", exact: true }).element();
    const box = finder.getBoundingClientRect();
    const center = {
      x: (box.left + box.width / 2) / document.documentElement.clientWidth,
      y: (box.top + box.height / 2) / document.documentElement.clientHeight,
    };
    const preview = world.camera.preview;
    const focused = page.getByRole("status", { name: "Camera focus applied", exact: true });
    const pressFocus = async (reply: "applied" | "rejected" | "superseded") => {
      const token = id(focusLabel) ?? "";
      expect(token).not.toBe("");
      const writes = world.camera.focus.length;
      const gate = Promise.withResolvers<void>();
      world.camera.focusGate = gate.promise;
      try {
        expect(bridge?.perform(token)).toBe("pending");
        await expect.poll(() => world.camera.focus.slice(writes)).toEqual([center]);
        expect(bridge?.status(token)).toBe("pending");
        if (reply === "superseded") {
          await userEvent.click(finder, { position: { x: 90, y: 160 } });
          await until(alpha, runtime, Camera, (state) => state.writing > 0 && state.focus > state.writing);
          expect(world.camera.focus.slice(writes)).toEqual([center]);
        }
        if (reply === "rejected") gate.reject(new Error("Camera refused focus"));
      } finally {
        delete world.camera.focusGate;
        gate.resolve();
      }
      await expect.poll(() => bridge?.status(token)).toBe(reply === "applied" ? "applied" : "uncertain");
      expect(bridge?.perform(token)).toBe("refused");
    };
    await pressFocus("applied");
    await expect.element(focused).toBeVisible();
    const staleFocus = id(focusLabel) ?? "";
    expect(staleFocus).not.toBe("");
    await userEvent.click(finder, { position: { x: 290, y: 360 } });
    await expect.poll(() => world.camera.focus.length).toBe(2);
    await expect.element(focused).toBeVisible();
    expect(bridge?.perform(staleFocus)).toBe("refused");
    await pressFocus("superseded");
    await expect.poll(() => world.camera.focus.length).toBe(4);
    await expect.element(focused).toBeVisible();
    expect(world.camera.focus.at(-1)).not.toEqual(center);
    await pressFocus("rejected");
    await expect.element(focused).not.toBeInTheDocument();
    expect(world.camera.preview).toBe(preview);
    expect([world.camera.focus.length, world.camera.photos, world.camera.savedVideos]).toEqual([5, [], []]);
    const zoomTwo = page.getByRole("radio", { name: "Zoom 2x", exact: true });
    await expect.element(zoomTwo).toBeEnabled();
    const zoom = Promise.withResolvers<void>();
    world.camera.zoomGate = zoom.promise;
    const zoomOffer = suiteOffer()?.controls;
    const two = zoomOffer?.find(({ label }) => label === "Zoom 2x")?.id ?? "";
    const oldFive = zoomOffer?.find(({ label }) => label === "Zoom 5x")?.id ?? "";
    try {
      expect(bridge?.perform(two)).toBe("pending");
      await expect.element(zoomTwo).toHaveAttribute("aria-checked", "true");
      await expect.poll(() => world.camera.zooms).toEqual([{ direction: "back", zoom: 2 }]);
      expect(bridge?.status(two)).toBe("pending");
    } finally {
      zoom.resolve();
      delete world.camera.zoomGate;
    }
    await expect.poll(() => bridge?.status(two)).toBe("applied");
    expect(bridge?.perform(oldFive)).toBe("refused");
    expect(id("Zoom 2x")).toBeUndefined();
    await actThin("Video mode");
    await expect.element(video).toHaveAttribute("aria-checked", "true");
    expect(world.camera.modes.at(-1)).toBe("video");
    const lightOn = page.getByRole("radio", { name: "Light on", exact: true });
    const lightOff = page.getByRole("radio", { name: "Light off", exact: true });
    await expect.element(lightOn).toBeEnabled();
    const torch = Promise.withResolvers<void>();
    const light = id("Light on") ?? "";
    const beforeLight = [...world.camera.flashes];
    world.camera.flashGate = () => torch.promise;
    try {
      expect(bridge?.perform(light)).toBe("pending");
      await expect.element(lightOn).toHaveAttribute("aria-checked", "true");
      expect([bridge?.status(light), world.camera.flashes]).toEqual(["pending", beforeLight]);
    } finally {
      torch.resolve();
      delete world.camera.flashGate;
    }
    await expect.poll(() => bridge?.status(light)).toBe("applied");
    expect(id("Light on")).toBeUndefined();
    await actThin("Light off");
    await expect.element(lightOff).toHaveAttribute("aria-checked", "true");
    expect(world.camera.flashes).toEqual([...beforeLight, "torch", "off"]);
    const retiredLight = id("Light on") ?? "";
    await lightOn.click();
    await expect.poll(() => world.camera.flashes.at(-1)).toBe("torch");
    await lightOff.click();
    await expect.poll(() => world.camera.flashes.at(-1)).toBe("off");
    expect(bridge?.perform(retiredLight)).toBe("refused");
    await actThin("Photo mode");
    await expect.element(photo).toHaveAttribute("aria-checked", "true");
    expect(world.camera.modes.at(-1)).toBe("photo");

    const write = Promise.withResolvers<void>();
    world.camera.flashGate = () => write.promise;
    const flash = id("Flash on") ?? "";
    const previous = [...world.camera.flashes];
    try {
      expect(bridge?.perform(flash)).toBe("pending");
      await expect.element(flashOn).toHaveAttribute("aria-checked", "true");
      expect([bridge?.status(flash), world.camera.flashes]).toEqual(["pending", previous]);
    } finally {
      write.resolve();
      delete world.camera.flashGate;
    }
    await expect.poll(() => bridge?.status(flash)).toBe("applied");
    expect(id("Flash on")).toBeUndefined();
    await actThin("Flash auto");
    await actThin("Flash off");
    expect(world.camera.flashes).toEqual([...previous, "on", "auto", "off"]);

    const refused = Promise.withResolvers<void>();
    const requested = Promise.withResolvers<void>();
    world.camera.flashGate = () => {
      requested.resolve();
      return refused.promise;
    };
    const rejected = id("Flash on") ?? "";
    try {
      expect(bridge?.perform(rejected)).toBe("pending");
      await expect.element(flashOn).toHaveAttribute("aria-checked", "true");
      await requested.promise;
      refused.reject(new Error("Camera refused to set the flash"));
      await expect.poll(() => bridge?.status(rejected)).toBe("uncertain");
    } finally {
      refused.resolve();
      delete world.camera.flashGate;
    }
    expect(world.camera.flashes).toEqual([...previous, "on", "auto", "off"]);
    await actThin("Flash off");

    world.camera.refuseMode = true;
    const mode = id("Video mode") ?? "";
    expect(bridge?.perform(mode)).toBe("pending");
    await expect.poll(() => bridge?.status(mode)).toBe("uncertain");
    const after = await runtime.runPromise(Camera.use((machine) => machine.get()));
    expect(world.camera.modes.at(-1)).toBe("photo");
    expect([after.visit, after.preview, after.permission, after.mic, after.film]).toEqual([before.visit, before.preview, before.permission, before.mic, before.film]);
    const unconfirmedLight = id("Light on") ?? "";
    const afterFlash = [...world.camera.flashes];
    expect(bridge?.perform(unconfirmedLight)).toBe("pending");
    await expect.poll(() => bridge?.status(unconfirmedLight)).toBe("refused");
    expect(world.camera.flashes).toEqual(afterFlash);
    delete world.camera.refuseMode;

    const retry = page.getByRole("button", { name: "Retry", exact: true });
    world.camera.emit?.("error", { code: "PREVIEW_STOPPED", message: "Camera preview stopped" });
    await retry.click();
    await expect.element(zoomTwo).toHaveAttribute("aria-checked", "true");
    expect(world.camera.zooms).toEqual([{ direction: "back", zoom: 2 }]);

    world.camera.emit?.("error", { code: "PREVIEW_STOPPED", message: "Camera preview stopped" });
    const restore = Promise.withResolvers<void>();
    world.camera.startZoom = 1;
    world.camera.zoomGate = restore.promise;
    try {
      await retry.click();
      await expect.poll(() => world.camera.zooms).toEqual([{ direction: "back", zoom: 2 }, { direction: "back", zoom: 2 }]);
      await expect.element(zoomTwo).not.toBeInTheDocument();
      expect(suiteOffer()).toBeUndefined();
    } finally {
      delete world.camera.startZoom;
      delete world.camera.zoomGate;
      restore.resolve();
    }
    await expect.element(zoomTwo).toHaveAttribute("aria-checked", "true");

    const flip = page.getByRole("button", { name: "Switch to front camera", exact: true });
    const front = page.getByRole("button", { name: "Switch to back camera", exact: true });
    const lensButton = flip.element();
    const delayed = Promise.withResolvers<void>();
    world.camera.zoomGate = delayed.promise;
    const five = id("Zoom 5x") ?? "";
    try {
      expect(bridge?.perform(five)).toBe("pending");
      await expect.poll(() => world.camera.zooms.at(-1)).toEqual({ direction: "back", zoom: 5 });
      await flip.click();
      await expect.poll(() => [lensButton.isConnected, lensButton.hasAttribute("disabled"),
        lensButton.hasAttribute("hidden"), lensButton.hasAttribute("data-alpha-suite-control")])
        .toEqual([true, true, true, false]);
    } finally {
      delete world.camera.zoomGate;
      delayed.resolve();
    }
    await expect.poll(() => bridge?.status(five)).toBe("uncertain");
    await expect.element(front).toBeEnabled();
    expect(front.element()).toBe(lensButton);
    expect(world.camera.preview?.direction).toBe("front");
    expect(world.camera.zooms).toEqual([2, 2, 5, 1].map((zoom) => ({ direction: "back", zoom })));
    await expect.element(zoomTwo).not.toBeInTheDocument();

    await actThin("Switch to back camera");
    await expect.element(video).toHaveAttribute("aria-checked", "true");
    await expect.poll(() => world.camera.modes.at(-1)).toBe("video");
    const idleOffer = suiteOffer();
    const idleLight = idleOffer?.controls.find(({ label }) => label === "Light on")?.id ?? "";
    const idleFocus = idleOffer?.controls.find(({ label }) => label === focusLabel)?.id ?? "";
    expect(idleLight).not.toBe("");
    expect(idleFocus).not.toBe("");
    world.camera.videoBytes = 0;
    await page.getByRole("button", { name: "Start recording", exact: true }).click();
    await expect.element(page.getByRole("timer", { name: "Recording", exact: true })).toBeVisible();
    await expect.element(lightOn).toBeEnabled();
    expect(bridge?.perform(idleLight)).toBe("refused");
    expect(bridge?.perform(idleFocus)).toBe("refused");
    expect(suiteOffer()).toMatchObject({ view: "camera", layer: "camera-recording", controls: [] });
    await page.getByRole("button", { name: "Stop recording", exact: true }).click();
    await until(alpha, runtime, Camera, (state) => state.film.stage === "Empty");
    // spec/app/camera/index.md, "The banner says what was not taken or not saved, until the owner dismisses it"
    const noticeLabel = "Dismiss camera message";
    const notice = page.getByRole("button", { name: noticeLabel, exact: true });
    await expect.element(notice).toHaveTextContent("Not saved");
    const noticeOffer = suiteOffer();
    expect(noticeOffer).toMatchObject({ view: "camera", layer: "camera-mode", controls: expect.arrayContaining([
      { role: "button", label: noticeLabel, id: expect.any(String) as unknown },
    ]) as unknown });
    expect(noticeOffer?.controls.some(({ label }) => label === focusLabel)).toBe(false);
    expect(bridge?.perform(idleFocus)).toBe("refused");
    const dismiss = noticeOffer?.controls.find(({ label }) => label === noticeLabel)?.id ?? "";
    const viewfinder = page.getByRole("region", { name: "Camera", exact: true }).element();
    expect(["applied", "pending"]).toContain(bridge?.perform(dismiss));
    await expect.poll(() => bridge?.status(dismiss)).toBe("applied");
    await expect.element(notice).not.toBeInTheDocument();
    expect(page.getByRole("region", { name: "Camera", exact: true }).element()).toBe(viewfinder);
    await expect.element(video).toHaveAttribute("aria-checked", "true");
    expect(id(noticeLabel)).toBeUndefined();
    expect(bridge?.perform(dismiss)).toBe("refused");
    expect([world.camera.photos, world.camera.savedVideos]).toEqual([[], []]);
  }, 30_000);

  // spec/app/camera/index.md, "Alpha confirms a Camera setting on the viewfinder that accepted its press"
  it('Suite Camera flash and lens without mic (spec/app/camera/index.md, "Story: Frame the shot")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    let prompts = 0;
    world.camera.microphone = "denied";
    world.camera.microphonePrompt = () => { prompts += 1; return Promise.resolve("denied"); };
    const { alpha } = await openOver(fakeWorld(world), only("view:Camera", "notice"), { world, surface: { mode: "app", view: "Camera" } });
    const runtime = camera.runtime(alpha);
    await until(alpha, runtime, Camera, (state) => state.phase === "Ready" && state.permission.grant === "Granted" && state.mic.grant === "Denied");
    const before = await runtime.runPromise(Camera.use((machine) => machine.get()));
    const on = page.getByRole("radio", { name: "Flash on", exact: true });
    await expect.element(on).toBeEnabled();
    await expect.element(page.getByRole("button", { name: "Open last photo", exact: true })).toBeEnabled();
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Focus at center", "Flash off", "Flash auto", "Flash on", "Switch to front camera", "Zoom 1x", "Zoom 2x", "Zoom 5x", "Open last photo"]);
    const bridge = suiteBridge();
    const flash = suiteOffer()?.controls.find(({ label }) => label === "Flash on")?.id ?? "";
    const write = Promise.withResolvers<void>();
    world.camera.flashGate = () => write.promise;
    try {
      expect(bridge?.perform(flash)).toBe("pending");
      await expect.element(on).toHaveAttribute("aria-checked", "true");
      expect([bridge?.status(flash), world.camera.flashes]).toEqual(["pending", []]);
    } finally {
      write.resolve();
      delete world.camera.flashGate;
    }
    await expect.poll(() => bridge?.status(flash)).toBe("applied");
    const after = await runtime.runPromise(Camera.use((machine) => machine.get()));
    expect(after).toMatchObject({ visit: before.visit, preview: before.preview, mic: before.mic, permission: before.permission, mode: "Photo", film: before.film });
    expect([world.camera.flashes, prompts, world.camera.photos, world.camera.savedVideos]).toEqual([["on"], 0, [], []]);
    const front = page.getByRole("button", { name: "Switch to front camera", exact: true });
    const back = page.getByRole("button", { name: "Switch to back camera", exact: true });
    await expect.element(front).toBeEnabled();
    const lensButton = front.element();
    const flip = suiteOffer()?.controls.find(({ label }) => label === "Switch to front camera")?.id ?? "";
    const started = Promise.withResolvers<void>();
    world.camera.startGate = started.promise;
    try {
      expect(bridge?.perform(flip)).toBe("pending");
      await expect.poll(() => [lensButton.isConnected, lensButton.hasAttribute("disabled"),
        lensButton.hasAttribute("hidden"), lensButton.hasAttribute("data-alpha-suite-control")])
        .toEqual([true, true, true, false]);
      expect(bridge?.status(flip)).toBe("pending");
      expect(world.camera.preview?.direction).not.toBe("front");
    } finally {
      started.resolve();
    }
    await expect.poll(() => bridge?.status(flip)).toBe("applied");
    await expect.element(back).toBeEnabled();
    expect(back.element()).toBe(lensButton);
    await expect.element(on).not.toBeInTheDocument();
    expect(world.camera.preview?.direction).toBe("front");
    expect(bridge?.perform(flip)).toBe("refused");
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Focus at center", "Switch to back camera", "Open last photo"]);
    await actThin("Switch to back camera");
    await expect.element(front).toBeEnabled();
    await expect.element(on).toBeEnabled();
    const returned = await runtime.runPromise(Camera.use((machine) => machine.get()));
    expect(returned).toMatchObject({ visit: before.visit, preview: before.preview + 2, lens: "Back", mode: "Photo", permission: before.permission, mic: before.mic, film: before.film });
    expect([world.camera.preview?.direction, prompts, world.camera.photos, world.camera.savedVideos]).toEqual(["back", 0, [], []]);
    const beforeShot = suiteOffer()?.controls.find(({ label }) => label === "Focus at center")?.id ?? "";
    expect(beforeShot).not.toBe("");
    const saving = Promise.withResolvers<void>();
    world.camera.photoGate = saving.promise;
    try {
      await page.getByRole("button", { name: "Take photo", exact: true }).click();
      await expect.poll(() => world.camera.photos.length).toBe(1);
      expect(bridge?.perform(beforeShot)).toBe("refused");
      expect(suiteOffer()?.controls.some(({ label }) => label === "Focus at center") ?? false).toBe(false);
    } finally {
      delete world.camera.photoGate;
      saving.resolve();
    }
    await until(alpha, runtime, Camera, (state) => state.shot === 0);
    await actThin("Focus at center");
    expect([world.camera.focus.length, world.camera.photos.length, world.camera.savedVideos, prompts]).toEqual([1, 1, [], 0]);
  }, 30_000);

  it.each(["only the back lens", "no lens inventory"] as const)('Keeps the suite Camera preview with %s (spec/app/camera/index.md, "Story: Frame the shot")', async (inventory) => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    world.camera.microphone = "denied";
    if (inventory === "only the back lens") world.camera.directions = ["back"];
    else world.camera.inventoryUnavailable = true;
    await openOver(fakeWorld(world), only("view:Camera", "notice"), { world, surface: { mode: "app", view: "Camera" } });
    const shutter = page.getByRole("button", { name: "Take photo", exact: true });
    const label = "Switch to front camera";
    await expect.element(shutter).toBeEnabled();
    await expect.element(page.getByRole("button", { name: label, exact: true })).not.toBeInTheDocument();
    expect(suiteOffer()?.controls.map(({ label }) => label)).not.toContain(label);
    const working = world.camera.preview;
    expect(working?.direction).toBe("back");
    await actThin("Flash on");
    await expect.element(page.getByRole("radio", { name: "Flash on", exact: true })).toHaveAttribute("aria-checked", "true");
    await expect.element(shutter).toBeEnabled();
    expect(world.camera.preview).toBe(working);
    expect([world.camera.photos, world.camera.savedVideos]).toEqual([[], []]);
  });

  it('Returns to the suite Camera viewfinder after the microphone prompt (spec/app/camera/index.md, "Story: Take photos and videos")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    const reply = Promise.withResolvers<never>();
    let prompts = 0;
    world.camera.microphone = "prompt";
    world.camera.microphonePrompt = () => { prompts += 1; return reply.promise; };
    world.camera.startGate = Promise.reject(new Error("The camera is busy"));
    void world.camera.startGate.catch(() => undefined);
    const { alpha } = await openOver(fakeWorld(world), only("view:Camera", "notice"), { world, surface: { mode: "app", view: "Camera" } });
    const cameraRuntime = camera.runtime(alpha);
    // spec/app/camera/index.md, "A preview that failed to start can be started again"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    const notice = (layer: "camera-failed" | "camera-mic-off") => expect.poll(() => suiteBridge()?.read()).toEqual({
      offer: { protocol: "ai.alphacompute.screen.v1", view: "camera", layer, revision: expect.any(Number) as unknown, controls: [] },
    });
    const failed = page.getByRole("alert", { name: "Can’t start camera", exact: true });
    await expect.element(failed).toBeVisible();
    await notice("camera-failed");
    world.camera.startGate = Promise.resolve();
    await failed.getByRole("button", { name: "Retry", exact: true }).click();
    await until(alpha, cameraRuntime, Camera, (state) => state.phase === "Ready");
    const before = await cameraRuntime.runPromise(Camera.use((machine) => machine.get()));
    const video = page.getByRole("radio", { name: "Video mode", exact: true });
    const alert = page.getByRole("alert", { name: "Mic off", exact: true });
    const focus = () => suiteOffer()?.controls.find(({ label }) => label === "Focus at center")?.id;
    await expect.poll(focus).toBeDefined();
    const staleFocus = focus() ?? "";
    await video.click();
    await expect.element(alert).toBeVisible();
    expect(suiteBridge()?.perform(staleFocus)).toBe("refused");
    await notice("camera-mic-off");
    await alert.getByRole("button", { name: "Allow", exact: true }).click();
    await expect.poll(() => prompts).toBe(1);
    await expect.element(alert).toBeVisible();
    expect(suiteOffer()).toBeUndefined();

    world.camera.microphone = "granted";
    reply.reject(new Error("Missing the following permissions in AndroidManifest.xml:\nandroid.permission.WRITE_EXTERNAL_STORAGE"));
    await expect.element(alert).not.toBeInTheDocument();
    expect(suiteOffer()).toMatchObject({ view: "camera", layer: "camera-mode" });
    await actThin("Photo mode");
    await actThin("Video mode");
    const after = await cameraRuntime.runPromise(Camera.use((machine) => machine.get()));
    expect([after.visit, after.preview, after.mic.grant, prompts, world.camera.savedVideos]).toEqual([before.visit, before.preview, "Granted", 1, []]);
  }, 30_000);

  // spec/app/photos/index.md, "Story: Browse the library"; spec/app/settings/index.md, "Back shows the parent and forgets the page it closed"; spec/app/settings/licences.md, "Story: Read the licences"
  // spec/app/settings/preferences.md, "Story: Choose how Alpha looks"; spec/app/settings/preferences.md, "Story: Make the text larger or smaller"
  it("Describes standalone access notices without granting access (spec/app/platform/index.md, \"Story: Reach the phone's native capabilities\")", async () => {
    await page.viewport(390, 844);
    for (const view of ["Phone", "Messages", "Contacts", "Camera", "Files", "Photos"] as const) {
      const world = { ...scene(), phone: true };
      world.camera.permission = "denied";
      world.files.access = "denied";
      world.photos.rows.length = 0;
      const opened = await openOver(fakeWorld(world), only(`view:${view}`, "notice"), { world, surface: { mode: "app", view } });
      const id = view.toLowerCase();
      const layer = view === "Camera" || view === "Files" || view === "Photos" ? `${id}-access` : `${id}-image-unavailable`;
      await expect.poll(suiteOffer).toMatchObject({ view: id, layer, controls: [] });
      expect([world.telephony.contactPermissionRequests, world.camera.preview, world.files.access]).toEqual([0, undefined, "denied"]);
      await opened.close();
    }
  }, 30_000);

  it('Navigates suite Photos and retries a failed preview (spec/app/photos/index.md, "Story: Browse the library")', async () => {
    await page.viewport(390, 844);
    const photos = { ...scene(), phone: true };
    const photosView = await openOver(fakeWorld(photos), only("view:Photos", "notice"), { world: photos, surface: { mode: "app", view: "Photos" } });
    await expect.element(page.getByRole("button", { name: "Allow access", exact: true })).toBeVisible();
    await expect.poll(suiteOffer).toMatchObject({ view: "photos", layer: "photos-library-grid", controls: [] });
    expect(suiteOffer()?.controls.find(({ label }) => label === "Allow access")).toBeUndefined();
    await page.getByRole("button", { name: "Allow access", exact: true }).click();
    await expect.element(page.getByRole("tab", { name: "Albums", exact: true })).toBeVisible();
    for (const label of ["Albums", "Library"]) {
      await actThin(label);
      await expect.element(page.getByRole("tab", { name: label, exact: true })).toHaveAttribute("aria-selected", "true");
      expect(suiteOffer()?.controls.find((control) => control.label === label)?.id).toBeUndefined();
    }
    // spec/app/photos/viewer.md, "Story: Look at a photo or video"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    const viewerStatus = (layer: string) => expect.poll(suiteOffer).toEqual({
      protocol: "ai.alphacompute.screen.v1", view: "photos", layer, revision: expect.any(Number) as unknown, controls: [],
    });
    const pendingRead = Promise.withResolvers<void>();
    const reads = photos.photos.readCount;
    photos.photos.readGate = pendingRead.promise;
    try {
      await page.getByRole("button", { name: "Park.jpg", exact: true }).click();
      await expect.poll(() => photos.photos.readCount).toBe(reads + 1);
      await viewerStatus("photos-viewer-loading");
      pendingRead.reject(new Error("Cannot read Park.jpg"));
      await expect.element(page.getByRole("button", { name: "Try again", exact: true })).toBeVisible();
      await viewerStatus("photos-viewer-failed");
    } finally {
      delete photos.photos.readGate;
      pendingRead.resolve();
    }
    await page.getByRole("button", { name: "Try again", exact: true }).click();
    const backFromPhoto = () => suiteOffer()?.controls.find(({ label }) => label === "Back from photo")?.id;
    await expect.poll(backFromPhoto).toBeDefined();
    const priorBack = backFromPhoto() ?? "";
    const preview = page.getByRole("group", { name: /^Photo\. Zoom/u });
    await preview.click();
    await viewerStatus("photos-viewer-hidden");
    expect(suiteBridge()?.perform(priorBack)).toBe("refused");
    await preview.click();
    await actThin("Back from photo");
    await expect.element(page.getByRole("button", { name: "Park.jpg", exact: true })).toBeVisible();
    await photosView.close();
  }, 30_000);

  const openSuiteSettings = async (display: "default" | "enlarged" = "default") => {
    await page.viewport(390, 844);
    const settings = { ...scene(), phone: true, image: true };
    settings.launcher.standalone = true;
    settings.settings.channels = [{ id: "opaque-standalone-channel", name: "Fixture private channel", importance: 3, blocked: false, groupBlocked: false }];
    const networkName = "Fixture private Wi-Fi";
    settings.settings.networks = settings.settings.networks.map((network) => ({ ...network, ssid: networkName }));
    settings.inbox.googleAccounts = [{
      email: "calendar-fixture@example.invalid", connection: "settings-calendar-connection",
      capabilities: ["google.basic_identity", "google.calendar.read", "google.calendar.write"],
    }];
    const { cloud } = services(settings);
    const connection: { reads: number; pending?: Promise<void> } = { reads: 0 };
    let settingsCloudWrites = 0;
    let settingsPreferenceWrites = 0;
    const androidOpened = Promise.withResolvers<void>();
    const permissionsOpened = Promise.withResolvers<void>();
    const ElizaSystem: Faked = (emit, onUnplug) => ({
      ...elizaSystem(settings.launcher, settings.settings)(emit, onUnplug),
      openSettingsPage: async ({ page: target }: { page: string }) => {
        settings.settings.opened.push(target);
        await (target === "privacy" ? permissionsOpened.promise : androidOpened.promise);
        return { status: "opened", page: target, specific: true };
      },
    });
    const preferences = new Map<string, string>([
      ["alpha.preferences", JSON.stringify({ askFirst: true, images: true, shares: [] })],
    ]);
    if (display === "enlarged") {
      preferences.set("alpha.appearance", JSON.stringify({ theme: "Dark", legible: false }));
      preferences.set("alpha.textScale", "115");
    }
    const appearance = { refuse: false, refusal: Promise.withResolvers<boolean>() };
    const AlphaPreferences = () => ({
      get: ({ key, launcherValue }: { key: string; launcherValue?: string }) => {
        if (!preferences.has(key) && launcherValue !== undefined) preferences.set(key, launcherValue);
        return Promise.resolve({ found: preferences.has(key), value: preferences.get(key) ?? null, launcherValueSettled: true });
      },
      set: async ({ key, value }: { key: string; value: string }) => {
        settingsPreferenceWrites += 1;
        const ok = key === "alpha.appearance" && appearance.refuse ? await appearance.refusal.promise : true;
        if (ok) preferences.set(key, value);
        return { ok };
      },
    });
    const settingsView = await openOver(fakeWorld(settings, { nativePlugins: { AlphaPreferences, ElizaSystem }, cloud: async (request) => {
      if (request.method !== "GET") settingsCloudWrites += 1;
      if (request.method === "GET" && new URL(request.url).pathname === "/api/v1/eliza/google/accounts") {
        connection.reads += 1;
        await connection.pending;
      }
      return cloud(request);
    } }), only("view:Settings", "settings/phone", "notice"), {
      world: settings, requireNativeSignIn: true, surface: { mode: "app", view: "Settings" },
    });
    const general = page.getByRole("heading", { name: "General", exact: true });
    const generalRow = page.getByRole("button", { name: "General", exact: true });
    await expect.element(generalRow).toBeVisible();
    if (display === "enlarged") await expect.poll(() => document.documentElement.style.fontSize).toBe("115%");
    const privacyWrites = () => [settingsCloudWrites, settingsPreferenceWrites, settings.settings.opened.length, settings.settings.consents.length];
    return {
      settings, settingsView, general, generalRow, networkName, preferences, appearance, androidOpened, permissionsOpened, connection, privacyWrites,
    };
  };

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Keeps suite Settings carrier and phone details private (spec/app/settings/carrier.md, "Story: Read what my carrier needs to activate a SIM")', async () => {
    const { settings, generalRow } = await openSuiteSettings();
    // spec/app/settings/index.md, "Back shows the parent and forgets the page it closed"
    await generalRow.click();
    // spec/app/settings/index.md, "Story: Find a setting and come back"
    const setupRow = page.getByRole("button", { name: /^Carrier & SIM setup/ });
    const setupRead = Promise.withResolvers<void>();
    let identifierReads = 0;
    settings.settings.carrier.beforeRead = () => { identifierReads += 1; return setupRead.promise; };
    const setupOffer = {
      protocol: "ai.alphacompute.screen.v1", view: "settings", layer: "settings-carrier", revision: expect.any(Number) as unknown,
      controls: [{ role: "button", label: "Back to General", id: expect.any(String) as unknown }],
    };
    await actThin("Carrier & SIM setup");
    await expect.poll(suiteOffer).toEqual(setupOffer);
    const oldSetupBack = suiteOffer()?.controls[0]?.id ?? "";
    await hardware("back");
    await expect.element(setupRow).toHaveFocus();
    await setupRow.click();
    await expect.element(page.getByRole("button", { name: "Show identifiers", exact: true })).toBeEnabled();
    expect(suiteBridge()?.perform(oldSetupBack)).toBe("refused");
    await expect.poll(suiteOffer).toEqual(setupOffer);
    expect(identifierReads).toBe(0);
    const beforeReading = suiteOffer()?.controls[0]?.id ?? "";
    try {
      await page.getByRole("button", { name: "Show identifiers", exact: true }).click();
      await expect.poll(() => identifierReads).toBe(1);
      expect(suiteBridge()?.perform(beforeReading)).toBe("refused");
      expect(suiteOffer()).toBeUndefined();
    } finally {
      setupRead.resolve();
    }
    await expect.element(page.getByRole("button", { name: "Refresh identifiers", exact: true })).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await hardware("back");
    await expect.element(setupRow).toHaveFocus();
    await actThin("Carrier & SIM setup");
    await expect.poll(suiteOffer).toEqual(setupOffer);
    await actThin("Back to General");
    await expect.element(setupRow).toHaveFocus();
    expect([identifierReads, settings.settings.copied, settings.settings.opened]).toEqual([1, [], []]);
    const phoneRow = page.getByRole("button", { name: "Phone", exact: true });
    await phoneRow.click();
    await expect.element(page.getByRole("heading", { name: "Phone", exact: true })).toBeVisible();
    await expect.element(page.getByRole("button", { name: "Back to General", exact: true })).toBeEnabled();
    const phoneDetails = page.getByRole("region", { name: "Phone details", exact: true });
    const privateNumber = phoneDetails.getByText("+14155550199", { exact: true });
    await expect.element(privateNumber).toBeVisible();
    await expect.element(phoneDetails.getByRole("button", { name: /^Mobile network/ })).toBeEnabled();
    const phoneSettings = suiteOffer();
    expect(phoneSettings).toEqual({
      protocol: "ai.alphacompute.screen.v1", view: "settings", layer: "settings-phone", revision: expect.any(Number) as unknown,
      controls: [{ role: "button", label: "Back to General", id: expect.any(String) as unknown }],
    });
    await hardware("back");
    await expect.element(phoneRow).toHaveFocus();
    await actThin("Phone");
    await expect.element(privateNumber).toBeVisible();
    expect(suiteBridge()?.perform(phoneSettings?.controls[0]?.id ?? "")).toBe("refused");
    await actThin("Back to General");
    await expect.element(phoneRow).toHaveFocus();
    expect([settings.settings.opened, settings.telephony.roleRequests]).toEqual([[], []]);
    await hardware("back");
    await expect.element(generalRow).toHaveFocus();
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Navigates suite Settings sound, notifications and battery (spec/app/settings/index.md, "Story: Find a setting and come back")', async () => {
    const { settings, general, androidOpened } = await openSuiteSettings();
    await actThin("General");
    await expect.element(general).toBeVisible();
    await actThin("Sound");
    await expect.element(page.getByRole("heading", { name: "Sound", exact: true })).toBeVisible();
    await expect.element(page.getByText("40%", { exact: true })).toBeVisible();
    await expect.element(page.getByRole("button", { name: /^Sound settings\b/ })).toBeEnabled();
    await expect.element(page.getByRole("button", { name: /^Do Not Disturb\b/ })).toBeEnabled();
    const sound = suiteOffer();
    expect(sound).toMatchObject({ view: "settings", layer: "settings-sound", controls: [
      { role: "button", label: "Back to General", id: expect.any(String) as unknown },
    ] });
    const soundBack = sound?.controls[0]?.id ?? "";
    await page.getByRole("button", { name: "Back to General", exact: true }).click();
    await expect.element(general).toBeVisible();
    expect(suiteBridge()?.perform(soundBack)).toBe("refused");
    await actThin("Sound");
    await actThin("Back to General");
    await expect.element(general).toBeVisible();
    expect([settings.settings.opened, settings.settings.volumeAsks]).toEqual([[], []]);

    const statusPages = [
      { label: "Notifications", layer: "settings-notifications", row: /^Notifications\b/, ownerControl: /^Fixture private channel\b/ },
      { label: "Battery", layer: "settings-battery", row: /^Battery$/, ownerControl: /^Battery saver\b/ },
    ];
    const generalStatus = suiteOffer();
    const statusOffers = [];
    for (const { label, row, ownerControl } of statusPages) {
      await page.getByRole("button", { name: row }).click();
      await expect.element(page.getByRole("heading", { name: label, exact: true })).toBeVisible();
      await expect.element(page.getByRole("button", { name: ownerControl })).toBeEnabled();
      if (label === "Battery") await expect.element(page.getByText("80%, charging", { exact: true })).toBeVisible();
      statusOffers.push(suiteOffer());
      await page.getByRole("button", { name: "Back to General", exact: true }).click();
      await expect.element(general).toBeVisible();
    }
    expect(statusOffers.map((offer) => offer?.layer)).toEqual(statusPages.map(({ layer }) => layer));
    expect(generalStatus?.controls.filter(({ label }) => statusPages.some((status) => status.label === label))).toEqual(
      statusPages.map(({ label }) => ({ role: "button", label, id: expect.any(String) as unknown })),
    );
    for (const { label, layer, row } of statusPages) {
      await actThin(label);
      await expect.element(page.getByRole("heading", { name: label, exact: true })).toBeVisible();
      const shown = suiteOffer();
      expect(shown).toEqual({
        protocol: "ai.alphacompute.screen.v1", view: "settings", layer, revision: expect.any(Number) as unknown,
        controls: [{ role: "button", label: "Back to General", id: expect.any(String) as unknown }],
      });
      const oldBack = shown?.controls[0]?.id ?? "";
      await page.getByRole("button", { name: "Back to General", exact: true }).click();
      await expect.element(general).toBeVisible();
      await page.getByRole("button", { name: row }).click();
      await expect.element(page.getByRole("heading", { name: label, exact: true })).toBeVisible();
      expect(suiteBridge()?.perform(oldBack)).toBe("refused");
      await actThin("Back to General");
      await expect.element(general).toBeVisible();
    }
    expect(settings.settings.opened).toEqual([]);
    await actThin("Battery");
    const beforeHandoff = suiteOffer()?.controls[0]?.id ?? "";
    try {
      await page.getByRole("button", { name: /^Battery saver\b/ }).click();
      await expect.poll(() => settings.settings.opened).toEqual(["battery"]);
      expect(suiteBridge()?.perform(beforeHandoff)).toBe("refused");
      expect(suiteOffer()).toBeUndefined();
    } finally {
      androidOpened.resolve();
    }
    await actThin("Back to General");
    await expect.element(general).toBeVisible();
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/settings/index.md, "Story: Find a setting and come back"
  // spec/app/settings/preferences.md, "Story: Make the text larger or smaller"
  it('Handles a refused theme change in suite Settings (spec/app/settings/preferences.md, "Story: Choose how Alpha looks")', async () => {
    const { general, preferences, appearance } = await openSuiteSettings();
    await actThin("General");
    await expect.element(general).toBeVisible();
    const displayRow = page.getByRole("button", { name: /^Display\b/ });
    const displayHeading = page.getByRole("heading", { name: "Display", exact: true });
    const displayBack = page.getByRole("button", { name: "Back to General", exact: true });
    await actThin("Display");
    await expect.element(displayHeading).toBeVisible();
    const dark = page.getByRole("radio", { name: "Dark", exact: true });
    const larger = page.getByRole("button", { name: "115 percent", exact: true });
    await expect.element(dark).toBeEnabled();
    await expect.element(larger).toBeEnabled();
    expect(suiteOffer()).toMatchObject({ layer: "settings-display", controls: expect.arrayContaining([
      expect.objectContaining({ label: "Dark", role: "option", id: expect.any(String) as unknown }) as unknown,
      expect.objectContaining({ label: "115 percent", role: "toggle", id: expect.any(String) as unknown }) as unknown,
    ]) as unknown });
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(expect.arrayContaining([
      "System", "Light", "Dark", "75 percent", "100 percent", "115 percent", "130 percent", "150 percent",
    ]) as unknown);
    await actThin("Dark");
    await expect.element(dark).toHaveAttribute("aria-checked", "true");
    await actThin("115 percent");
    await expect.element(larger).toHaveAttribute("aria-pressed", "true");
    expect([preferences.get("alpha.appearance"), preferences.get("alpha.textScale"), document.documentElement.style.fontSize])
      .toEqual([JSON.stringify({ theme: "Dark", legible: false }), "115", "115%"]);

    const status = suiteBridge();
    const system = page.getByRole("radio", { name: "System", exact: true });
    const systemId = suiteOffer()?.controls.find(({ label }) => label === "System")?.id ?? "";
    appearance.refuse = true;
    let delayedDisplayId = "";
    try {
      expect(status?.perform(systemId)).toBe("pending");
      await expect.element(system).toHaveAttribute("aria-checked", "true");
      expect(status?.status(systemId)).toBe("pending");
      await displayBack.click();
      await expect.element(displayRow).toHaveFocus();
      const displayHandle = () => suiteOffer()?.controls.find(({ label }) => label === "Display")?.id;
      await expect.poll(displayHandle).toBeDefined();
      delayedDisplayId = displayHandle() ?? "";
      expect(status?.perform(delayedDisplayId)).toBe("pending");
      await expect.element(displayHeading).toBeVisible();
      expect(status?.status(delayedDisplayId)).toBe("pending");
    } finally {
      appearance.refusal.resolve(false);
    }
    await expect.poll(() => status?.status(delayedDisplayId)).toBe("applied");
    await expect.poll(() => status?.status(systemId)).toBe("uncertain");
    await expect.element(dark).toHaveAttribute("aria-checked", "true");
    await expect.element(page.getByText("Not saved. Nothing changed")).toBeVisible();
    expect(preferences.get("alpha.appearance")).toBe(JSON.stringify({ theme: "Dark", legible: false }));
    const ownerControls = ["Legible text", "Manage brightness in Android", "Display settings"];
    expect(suiteOffer()?.controls.filter(({ label }) => ownerControls.includes(label))).toEqual([]);

    const stale = suiteOffer()?.controls.find(({ label }) => label === "System")?.id ?? "";
    const staleDisplayBack = suiteOffer()?.controls.find(({ label }) => label === "Back to General")?.id ?? "";
    await displayBack.click();
    await expect.element(general).toBeVisible();
    expect(suiteBridge()?.perform(stale)).toBe("refused");
    await actThin("Display");
    expect(suiteBridge()?.perform(staleDisplayBack)).toBe("refused");
    await actThin("Back to General");
    await expect.element(general).toBeVisible();
    await expect.element(displayRow).toHaveFocus();
    await actThin("Back to Settings");
    await expect.element(page.getByRole("heading", { name: "Settings", exact: true })).toBeVisible();
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/settings/index.md, "Story: Find a setting and come back"
  it('Keeps the component search in suite Settings (spec/app/settings/licences.md, "Story: Read the licences")', async () => {
    await openSuiteSettings("enlarged");
    await actThin("About");
    await actThin("Licenses");
    const component = "@antithesishq/bombadil";
    const licenceSearch = page.getByRole("searchbox", { name: "Search components", exact: true });
    await expect.element(licenceSearch).toBeVisible();
    await actThin("Search components", component);
    await expect.element(licenceSearch).toHaveValue(component);
    await actThin(component);
    await expect.element(page.getByRole("heading", { name: "License details", exact: true })).toBeVisible();
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Back to Licenses"]);
    await actThin("Back to Licenses");
    await expect.element(licenceSearch).toHaveValue(component);
    await actThin("Back to About");
    await actThin("Back to Settings");
    await expect.element(page.getByRole("heading", { name: "Settings", exact: true })).toBeVisible();
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Navigates suite Settings permissions and app privacy pages (spec/app/settings/index.md, "Story: Find a setting and come back")', async () => {
    const { settings, connection, permissionsOpened, privacyWrites } = await openSuiteSettings("enlarged");
    const privacyRow = page.getByRole("button", { name: "Privacy", exact: true });
    await expect.element(privacyRow).toBeEnabled();
    page.getByRole("button", { name: "About", exact: true }).element().focus({ preventScroll: true });
    const privacyId = await actThin("Privacy");
    const privacyScreen = page.getByRole("heading", { name: "Privacy", exact: true });
    await expect.element(privacyScreen).toBeVisible();
    const ownerPrivacy = page.getByRole("button", { name: "Password manager", exact: true });
    await expect.element(ownerPrivacy).toBeEnabled();
    ownerPrivacy.element().focus({ preventScroll: true });
    const permissionsRow = page.getByRole("button", { name: "Permissions", exact: true });
    // spec/app/settings/index.md, "A row opens only an admitted page that hangs from the page showing, at its top"
    const controlsInPrivacy = {
      protocol: "ai.alphacompute.screen.v1", view: "settings", layer: "settings-privacy", revision: expect.any(Number) as unknown,
      controls: [
        { role: "button", label: "Back to Settings", id: expect.any(String) as unknown },
        { role: "button", label: "Permissions", id: expect.any(String) as unknown },
        { role: "button", label: "Inbox", id: expect.any(String) as unknown },
        { role: "button", label: "Calendar", id: expect.any(String) as unknown },
      ],
    };
    await expect.poll(suiteOffer).toEqual(controlsInPrivacy);
    expect(suiteBridge()?.perform(privacyId)).toBe("refused");
    const permissionsId = await actThin("Permissions");
    await expect.element(page.getByRole("heading", { name: "App permissions", exact: true })).toBeVisible();
    const permissionCamera = page.getByRole("button", { name: /^Camera\b/ });
    const permissionBack = page.getByRole("button", { name: "Back to Privacy", exact: true });
    await expect.element(permissionCamera).toBeEnabled();
    await expect.element(permissionBack).toBeEnabled();
    const grantsBefore = structuredClone(settings.settings.hostFacts.permissions);
    const beforePermissions = settings.settings.opened.length;
    await expect.poll(suiteOffer).toEqual({
      protocol: "ai.alphacompute.screen.v1", view: "settings", layer: "settings-app-permissions", revision: expect.any(Number) as unknown,
      controls: [
        { role: "button", label: "Back to Privacy", id: expect.any(String) as unknown },
        { role: "button", label: "Notifications", id: expect.any(String) as unknown },
      ],
    });
    expect(suiteBridge()?.read()?.reviewOffer).toBeUndefined();
    const backId = await actThin("Back to Privacy");
    await expect.element(privacyScreen).toBeVisible();
    await expect.element(permissionsRow).toHaveFocus();
    expect(suiteBridge()?.perform(permissionsId)).toBe("refused");
    await expect.poll(suiteOffer).toEqual(controlsInPrivacy);
    expect([settings.settings.opened.length, settings.settings.hostFacts.permissions]).toEqual([beforePermissions, grantsBefore]);
    await actThin("Permissions");
    await expect.element(permissionBack).toBeEnabled();
    expect(suiteBridge()?.perform(backId)).toBe("refused");
    await expect.poll(() => suiteOffer()?.controls[0]?.id).toBeDefined();
    const handedOffBack = suiteOffer()?.controls[0]?.id ?? "";
    try {
      await permissionCamera.click();
      await expect.poll(() => settings.settings.opened.slice(beforePermissions)).toEqual(["privacy"]);
      expect(suiteBridge()?.perform(handedOffBack)).toBe("refused");
      expect(suiteOffer()).toBeUndefined();
    } finally {
      permissionsOpened.resolve();
    }
    await expect.poll(() => suiteOffer()?.layer).toBe("settings-app-permissions");
    await expect.element(page.getByRole("button", { name: /^Notifications\b/ })).toBeEnabled();
    const notificationsId = await actThin("Notifications");
    await expect.element(page.getByRole("heading", { name: "Notifications", exact: true })).toBeVisible();
    await expect.element(page.getByRole("heading", { name: "App permissions", exact: true })).not.toBeInTheDocument();
    await expect.element(page.getByRole("button", { name: /Fixture private channel/ })).toBeEnabled();
    await expect.poll(suiteOffer).toEqual({
      protocol: "ai.alphacompute.screen.v1", view: "settings", layer: "settings-privacy-notifications", revision: expect.any(Number) as unknown,
      controls: [{ role: "button", label: "Back to Privacy", id: expect.any(String) as unknown }],
    });
    expect(suiteBridge()?.perform(notificationsId)).toBe("refused");
    await actThin("Back to Privacy");
    await expect.element(privacyScreen).toBeVisible();
    await expect.element(permissionsRow).toHaveFocus();
    await expect.poll(suiteOffer).toEqual(controlsInPrivacy);
    await actThin("Back to Settings");
    await expect.element(page.getByRole("heading", { name: "Settings", exact: true })).toBeVisible();
    await expect.element(privacyRow).toHaveFocus();
    expect([settings.settings.opened.slice(beforePermissions), settings.settings.hostFacts.permissions]).toEqual([["privacy"], grantsBefore]);

    await actThin("Privacy");
    const beforeAppPages = privacyWrites();
    const calendarRow = page.getByRole("button", { name: "Calendar", exact: true });
    const staleCalendar = suiteOffer()?.controls.find(({ label }) => label === "Calendar")?.id;
    expect(staleCalendar).toBeDefined();
    await hardware("back");
    await expect.element(privacyRow).toHaveFocus();
    await privacyRow.click();
    await expect.element(calendarRow).toBeVisible();
    expect(suiteBridge()?.perform(staleCalendar ?? "")).toBe("refused");
    const calendarBack = page.getByRole("button", { name: "Back to Privacy", exact: true });
    const calendarHeading = page.getByRole("heading", { name: "Calendar", exact: true });
    const calendarOffer = {
      protocol: "ai.alphacompute.screen.v1", view: "settings", layer: "settings-privacy-calendar", revision: expect.any(Number) as unknown,
      controls: [{ role: "button", label: "Back to Privacy", id: expect.any(String) as unknown }],
    };
    const readingCalendar = Promise.withResolvers<void>();
    const previousReads = connection.reads;
    connection.pending = readingCalendar.promise;
    let calendarBackId: string;
    try {
      await actThin("Calendar");
      await expect.element(calendarHeading).toBeVisible();
      await expect.poll(() => connection.reads).toBe(previousReads + 1);
      await expect.element(page.getByRole("button", { name: /^Google Calendar\b/ })).toBeEnabled();
      await expect.element(page.getByRole("button", { name: "Permissions Opens in Android settings", exact: true })).toBeEnabled();
      await expect.element(calendarBack).toBeEnabled();
      await expect.poll(suiteOffer).toEqual(calendarOffer);
      calendarBackId = await actThin("Back to Privacy");
      await expect.element(privacyScreen).toBeVisible();
      await expect.element(calendarRow).toHaveFocus();
      expect(connection.reads).toBe(previousReads + 1);
    } finally {
      delete connection.pending;
      readingCalendar.resolve();
    }
    await calendarRow.click();
    await expect.element(calendarHeading).toBeVisible();
    await expect.element(page.getByText("Connected", { exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(calendarBackId)).toBe("refused");
    await expect.poll(suiteOffer).toEqual(calendarOffer);
    await actThin("Back to Privacy");
    await expect.element(calendarRow).toHaveFocus();
    const inboxRow = page.getByRole("button", { name: "Inbox", exact: true });
    inboxRow.element().scrollIntoView({ block: "start" });
    await expect.poll(suiteOffer).toEqual({
      ...controlsInPrivacy, controls: controlsInPrivacy.controls.filter(({ label }) => label !== "Permissions"),
    });
    permissionsRow.element().scrollIntoView({ block: "start" });
    await expect.poll(suiteOffer).toEqual(controlsInPrivacy);
    expect([connection.reads, settings.settings.opened.slice(beforePermissions), settings.settings.hostFacts.permissions])
      .toEqual([previousReads + 2, ["privacy"], grantsBefore]);

    const inboxBack = page.getByRole("button", { name: "Back to Privacy", exact: true });
    const inboxHeading = page.getByRole("heading", { name: "Inbox", exact: true });
    const inboxOffer = {
      protocol: "ai.alphacompute.screen.v1", view: "settings", layer: "settings-privacy-inbox", revision: expect.any(Number) as unknown,
      controls: [{ role: "button", label: "Back to Privacy", id: expect.any(String) as unknown }],
    };
    await actThin("Inbox");
    await expect.element(inboxHeading).toBeVisible();
    await expect.element(page.getByRole("button", { name: "Google & email", exact: true })).toBeEnabled();
    const images = page.getByRole("switch", { name: "Load images", exact: true });
    await expect.element(images).toBeEnabled();
    await expect.element(images).toHaveAttribute("aria-checked", "true");
    await expect.poll(suiteOffer).toEqual(inboxOffer);
    const oldInboxBack = suiteOffer()?.controls[0]?.id ?? "";
    await inboxBack.click();
    await expect.element(inboxRow).toHaveFocus();
    await inboxRow.click();
    await expect.element(inboxHeading).toBeVisible();
    expect(suiteBridge()?.perform(oldInboxBack)).toBe("refused");
    await expect.poll(suiteOffer).toEqual(inboxOffer);
    expect(privacyWrites()).toEqual(beforeAppPages);
    await actThin("Back to Privacy");
    await expect.element(privacyScreen).toBeVisible();
    await expect.element(inboxRow).toHaveFocus();
    expect(privacyWrites()).toEqual(beforeAppPages);

    await actThin("Back to Settings");
    await expect.element(page.getByRole("heading", { name: "Settings", exact: true })).toBeVisible();
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/settings/index.md, "Story: Find a setting and come back"
  it('Protects suite Settings network details and returns to the task root (spec/app/shell/index.md, "Story: Open each app in its own task")', async () => {
    const { settings, settingsView, generalRow, networkName } = await openSuiteSettings("enlarged");
    await actThin("General");
    const networkRow = page.getByRole("button", { name: "Network", exact: true });
    const networkHeading = page.getByRole("heading", { name: "Network", exact: true });
    const networkOffer = {
      protocol: "ai.alphacompute.screen.v1", view: "settings", layer: "settings-network", revision: expect.any(Number) as unknown,
      controls: [{ role: "button", label: "Back to General", id: expect.any(String) as unknown }],
    };
    await expect.element(networkRow).toBeEnabled();
    expect(suiteOffer()?.controls.find(({ label }) => label === "Network")).toBeUndefined();
    const scanPending = Promise.withResolvers<void>();
    const previousScans = settings.settings.wifiScans;
    const previousJoins = settings.settings.joins.length;
    const previousAndroid = settings.settings.opened.length;
    settings.settings.wifiScanGate = scanPending.promise;
    try {
      await networkRow.click();
      await expect.element(networkHeading).toBeVisible();
      await expect.poll(() => settings.settings.wifiScans).toBe(previousScans + 1);
      expect(suiteOffer()).toBeUndefined();
    } finally {
      scanPending.resolve();
    }
    const network = page.getByRole("button", { name: new RegExp(`^${networkName}`, "u") });
    await expect.element(network).toBeEnabled();
    await expect.element(page.getByRole("button", { name: "Scan again", exact: true })).toBeEnabled();
    await expect.poll(suiteOffer).toEqual(networkOffer);
    const staleNetworkBack = suiteOffer()?.controls[0]?.id ?? "";
    await network.click();
    await expect.element(page.getByLabelText(`Password for ${networkName}`, { exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(staleNetworkBack)).toBe("refused");
    expect(suiteOffer()).toBeUndefined();
    await page.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.poll(suiteOffer).toEqual(networkOffer);
    await actThin("Back to General");
    await expect.element(networkHeading).not.toBeInTheDocument();
    await expect.element(networkRow).toHaveFocus();
    expect([settings.settings.wifiScans, settings.settings.joins.length, settings.settings.opened.length])
      .toEqual([previousScans + 1, previousJoins, previousAndroid]);
    await hardware("back");
    await expect.element(generalRow).toHaveFocus();
    expect(settings.launcher.finishedTasks).toBe(0);
    // spec/app/shell/index.md, "A standalone task keeps only its own app in its trail"
    expect(settings.launcher.siblings).toEqual([]);
    await settingsView.alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Photos" })));
    await expect.poll(() => settings.launcher.siblings).toEqual(["Photos"]);
    await expect.poll(async () => (await settingsView.alpha.runtime.runPromise(Shell.use((shell) => shell.get()))).trail).toEqual(["Settings"]);
    await hardware("back");
    await expect.poll(() => settings.launcher.finishedTasks).toBe(1);
    expect(settings.launcher.siblings).toEqual(["Photos"]);
    await expect.element(generalRow).toBeVisible();
  }, 30_000);

  // spec/app/settings/index.md, "Back shows the parent and forgets the page it closed"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Returns from Agent activity (spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    const entry = textReview(world.notes.owner, "private-journal-id", {
      type: "sms_compose", query: "Private journal contact", body: "Private journal text",
    });
    world.telephony.textReview = entry;
    const app = await openOver(fakeWorld(world), only("view:Settings", "notice"), { world, surface: { mode: "app", view: "Settings" } });
    await actThin("About");
    const activity = page.getByRole("button", { name: "Agent activity", exact: true });
    await expect.element(activity).toBeEnabled();
    await actThin("Agent activity");
    await expect.element(page.getByRole("heading", { name: "Agent activity", exact: true })).toBeVisible();
    await expect.element(page.getByRole("button", { name: "Decline", exact: true })).toBeEnabled();
    const captured = suiteBridge()?.read();
    expect(captured?.offer).toMatchObject({ view: "settings", layer: "settings-activity", controls: [
      { role: "button", label: "Back to About", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(captured)).not.toMatch(/Decline|private-journal-id|Private journal contact|Private journal text/u);
    const retired = captured?.offer?.controls[0]?.id ?? "";
    await page.getByRole("button", { name: "Back to About", exact: true }).click();
    await expect.element(activity).toBeVisible();
    await actThin("Agent activity");
    await expect.element(page.getByRole("heading", { name: "Agent activity", exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(retired)).toBe("refused");
    await actThin("Back to About");
    await expect.element(activity).toBeVisible();
    expect([entry.proposal.state, entry.decisions, entry.rejections, world.settings.opened]).toEqual(["pending", [], [], []]);
    await app.close();

    const recovery = { retained: 3, archived: 3, starts: 0, tokens: [] as string[] };
    const blocked = { ...scene(), phone: true };
    blocked.settings.recovery = recovery;
    await openOver(fakeWorld(blocked), only("view:Settings", "notice"), { world: blocked, surface: { mode: "app", view: "Settings" } });
    await actThin("About");
    await expect.element(activity).toBeEnabled();
    expect(suiteOffer()?.controls.map(({ label }) => label)).not.toContain("Agent activity");
    await activity.click();
    await page.getByRole("button", { name: "Restart Alpha", exact: true }).click();
    const review = page.getByRole("alertdialog", { name: "Restart Alpha?", exact: true });
    await expect.element(review).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await review.getByRole("button", { name: "Cancel", exact: true }).click();
    expect([recovery.starts, recovery.tokens]).toEqual([0, []]);
  }, 30_000);

  // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Uses suite messaging tabs and drafts only after sign-in (spec/app/telegram/index.md, "Story: Use my Telegram account on my phone")', async () => {
    await page.viewport(390, 844);
    for (const { view, signIn } of [{ view: "Telegram", signIn: "Sign in to Telegram" }, { view: "Slack", signIn: "Connect workspace" }] as const) {
      const disconnected = { ...scene(), phone: true };
      const service = view === "Telegram" ? disconnected.telegram : disconnected.slack;
      service.unreachable = true;
      const app = await openOver(fakeWorld(disconnected), only(`view:${view}`, "notice"), { world: disconnected, surface: { mode: "app", view } });
      await expect.element(page.getByRole("button", { name: "Try again", exact: true })).toBeEnabled();
      const retry = suiteOffer()?.controls[0]?.id ?? "";
      service.unreachable = false;
      expect(suiteBridge()?.perform(retry)).toBe("pending");
      await expect.element(page.getByText(signIn, { exact: true })).toBeVisible();
      expect(suiteBridge()?.status(retry)).not.toBe("applied");
      expect(suiteBridge()?.read()).toBeNull();
      expect(suiteBridge()?.perform(retry)).toBe("refused");
      await app.close();
    }
  }, 30_000);

  const suiteMessagingRetry = async (view: "slack" | "telegram") => {
    const retry = page.getByRole("button", { name: "Try again", exact: true });
    await expect.element(retry).toBeEnabled();
    const failed = suiteBridge()?.read();
    expect(failed).toEqual({ offer: {
      protocol: "ai.alphacompute.screen.v1", view, layer: `${view}-list-unreachable`, revision: expect.any(Number) as unknown,
      controls: [{ role: "button", label: "Try again", id: expect.any(String) as unknown }],
    } });
    await retry.click();
    await expect.element(retry).toBeEnabled();
    expect(suiteBridge()?.perform(failed?.offer?.controls[0]?.id ?? "")).toBe("refused");
    return suiteOffer()?.controls[0]?.id ?? "";
  };

  const suiteTelegramFixture = () => {
    const telegram = { ...scene(), phone: true };
    const tg = telegram.telegram;
    tg.status = { ...tg.status, user: tg.me, auth: { ...tg.status.auth, stage: "Authenticated", account: 701067, credentialRev: 701073 } };
    const chat = "user:82", title = "Fixture confidential contact";
    const telegramChannel = "channel:92", channelTitle = "Fixture confidential channel";
    tg.chats = [
      { chat, title, kind: "DirectMessage", unread: 0, mentions: 0, pinned: false, archived: false, muteUntil: 0, canPost: true, readInboxMaxId: 0 },
      { chat: telegramChannel, title: channelTitle, kind: "BroadcastChannel", unread: 0, mentions: 0, pinned: false, archived: false, muteUntil: 0, canPost: false, readInboxMaxId: 0 },
    ];
    const fileName = "private-telegram-file.txt", fileText = "Fixture private Telegram file content";
    const fileMedia = { kind: "document", id: "705010", mime: "text/plain", size: fileText.length, name: fileName } as const;
    const filePayload = { mime: fileMedia.mime, base64: btoa(fileText), name: fileName };
    tg.messages.set(chat, [
      { id: 4, chat, date: 1_700_000_004, text: "", out: true, mentioned: false, reactions: [], media: fileMedia },
      { id: 3, chat, date: 1_700_000_003, text: "", out: false, mentioned: false, reactions: [], fromName: title, media: fileMedia },
      { id: 1, chat, date: 1_700_000_001, text: "Telegram history stays private", out: false, mentioned: false, reactions: [], fromName: title },
    ]);
    tg.messages.set(telegramChannel, [{ id: 2, chat: telegramChannel, date: 1_700_000_002, text: "Broadcast history stays private", out: false, mentioned: false, reactions: [], fromName: channelTitle }]);
    const mount = async (agent: ReturnType<typeof services>["agent"]) => {
      const telegramApp = await openOver(fakeWorld(telegram, { agent }), only("view:Telegram", "notice"),
        { world: telegram, surface: { mode: "app", view: "Telegram" } });
      const contact = page.getByRole("button", { name: new RegExp(title) });
      return { telegramApp, contact };
    };
    return { mount, telegram, tg, chat, title, telegramChannel, channelTitle, fileName, fileText, fileMedia, filePayload };
  };

  const openTelegramContact = async (contact: ReturnType<typeof page.getByRole>) => {
    await contact.click();
    const telegramField = page.getByRole("textbox", { name: "Message", exact: true });
    await expect.element(telegramField).toBeVisible();
    await expect.element(page.getByText("Telegram history stays private", { exact: true })).toBeVisible();
    await expect.element(page.getByRole("button", { name: "Back to chats", exact: true })).toBeEnabled();
    return telegramField;
  };

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  // spec/app/telegram/index.md, "A search goes to the agent once typing pauses, and clearing it shows the chats at once"
  it('Uses suite messaging tabs and drafts across Telegram accounts (spec/app/telegram/index.md, "Story: Use my Telegram account on my phone")', async () => {
    await page.viewport(390, 844);
    const { mount, telegram, tg, title, channelTitle } = suiteTelegramFixture();
    const { agent: telegramAgent } = services(telegram);
    tg.unreachable = true;
    let chatsRequested = false;
    const chatsAvailable = Promise.withResolvers<void>();
    const filteredSearch = Promise.withResolvers<void>();
    const filteredAnswer = Promise.withResolvers<void>();
    const clearedList = Promise.withResolvers<void>();
    const listSearches: string[] = [];
    const clearFilters: string[] = [];
    const pages: Array<readonly [string, string]> = [];
    const heldListPage = Promise.withResolvers<void>();
    let holdListPage = false;
    const contactLookups: string[] = [];
    let holdClearList = false;
    const { telegramApp, contact } = await mount(async (request) => {
      const url = new URL(request.url);
      const query = url.searchParams.get("query") ?? "";
      if (url.pathname === "/api/telegram/account/resolve") contactLookups.push(url.searchParams.get("name") ?? "");
      if (url.pathname === "/api/telegram/account/chats") {
        if (!chatsRequested) {
          chatsRequested = true;
          await chatsAvailable.promise;
        }
        const cursor = url.searchParams.get("cursor");
        if (cursor) {
          pages.push([url.searchParams.get("filter") ?? "all", cursor]);
          if (holdListPage) await heldListPage.promise;
        }
      }
      if (url.pathname === "/api/telegram/account/search" && !url.searchParams.get("chat")) {
        listSearches.push(query);
        if (query === title) {
          await filteredSearch.promise;
          const answer = await telegramAgent(request);
          filteredAnswer.resolve();
          return answer;
        }
      }
      if (holdClearList && url.pathname === "/api/telegram/account/chats" && query === "") {
        clearFilters.push(url.searchParams.get("filter") ?? "all");
        await clearedList.promise;
      }
      return telegramAgent(request);
    });
    const retryTelegram = await suiteMessagingRetry("telegram");
    tg.unreachable = false;
    try {
      expect(suiteBridge()?.perform(retryTelegram)).toBe("pending");
      expect(suiteBridge()?.perform(retryTelegram)).toBe("refused");
      await expect.poll(() => chatsRequested).toBe(true);
      await expect.element(contact).not.toBeInTheDocument();
      expect(suiteBridge()?.status(retryTelegram)).toBe("pending");
    } finally {
      chatsAvailable.resolve();
    }
    await expect.poll(() => suiteBridge()?.status(retryTelegram), { timeout: 4_000 }).toBe("applied");
    await expect.element(contact).toBeVisible();
    const listSearch = page.getByRole("searchbox", { name: "Search Telegram", exact: true });
    const clearListSearch = page.getByRole("button", { name: "Clear search", exact: true });
    await expect.element(listSearch).toBeEnabled();
    const retainedListInput = listSearch.element();
    const retainedList = retainedListInput.closest("[data-alpha-telegram-list]");
    const mainOffer = suiteOffer();
    expectSelectedTab(mainOffer, "All");
    const offeredListSearch = mainOffer?.controls.find(({ label }) => label === "Search Telegram");
    const mainTab = page.getByRole("tab", { name: "All", exact: true });
    const otherChat = page.getByRole("button", { name: new RegExp(channelTitle) });
    expect(mainOffer).toMatchObject({ layer: "telegram-chat-filters", controls: expect.arrayContaining([
      { role: "button", label: "Telegram options", id: expect.any(String) as unknown },
      { role: "field", label: "Search Telegram", id: expect.any(String) as unknown },
      { role: "tab", label: "Unread", id: expect.any(String) as unknown },
    ]) as unknown });
    try {
      const fillList = offeredListSearch?.id ?? "";
      expect(suiteBridge()?.perform(fillList, title)).toBe("pending");
      await expect.element(listSearch).toHaveValue(title);
      await later(telegramApp.alpha, 350);
      await expect.poll(() => listSearches).toEqual([title]);
      await expect.poll(() => suiteBridge()?.status(fillList), { timeout: 4_000 }).toBe("applied");
      await expect.element(contact).toBeVisible();
      await expect.element(otherChat).not.toBeInTheDocument();
      await expect.element(clearListSearch).toBeEnabled();
      const filtered = suiteOffer();
      const olderClear = filtered?.controls.find(({ label }) => label === "Clear search");
      expect(olderClear).toMatchObject({ role: "button", label: "Clear search", id: expect.any(String) as unknown });
      expect(filtered?.controls.some(({ label }) => label === "Telegram options")).toBe(false);
      expect(JSON.stringify(filtered)).not.toMatch(/Fixture confidential|701067|701073|user:82|channel:92/u);
      await listSearch.fill("Different owner draft");
      await listSearch.fill(title);
      expect(suiteBridge()?.perform(olderClear?.id ?? "")).toBe("refused");

      const currentClear = suiteOffer()?.controls.find(({ label }) => label === "Clear search")?.id ?? "";
      expect(currentClear).not.toBe("");
      holdClearList = true;
      expect(suiteBridge()?.perform(currentClear)).toBe("pending");
      await expect.element(listSearch).toHaveValue("");
      await expect.poll(() => clearFilters).toEqual(["all"]);
      expect(suiteBridge()?.status(currentClear)).toBe("pending");
      await expect.element(otherChat).not.toBeInTheDocument();
      clearedList.resolve();
      await expect.poll(() => suiteBridge()?.status(currentClear), { timeout: 4_000 }).toBe("applied");
      await expect.element(otherChat).toBeVisible();
      await expect.element(contact).toBeVisible();
      await expect.element(mainTab).toHaveAttribute("aria-selected", "true");
      await expect.element(clearListSearch).not.toBeInTheDocument();
      expect(listSearch.element()).toBe(retainedListInput);
      expect(listSearch.element().closest("[data-alpha-telegram-list]")).toBe(retainedList);
    } finally {
      holdClearList = false;
      clearedList.resolve();
      filteredSearch.resolve();
    }
    await filteredAnswer.promise;
    await later(telegramApp.alpha, 1);
    const afterClearingList = telegramApp.alpha.runtime.runSync(Effect.map(TelegramDesk, (desk) => desk.shown.get()));
    expect([afterClearingList.list.state.selected.query, afterClearingList.found, listSearches, clearFilters, tg.read, tg.sent])
      .toEqual(["", undefined, [title], ["all"], [], []]);
    const beforeSwitch = suiteOffer()?.controls.find(({ label }) => label === "Search Telegram")?.id ?? "";
    expect(beforeSwitch).not.toBe("");
    const switchTelegramAccount = async (account: number) => {
      tg.status = { ...tg.status, auth: { ...tg.status.auth, account } };
      await telegramApp.alpha.runtime.runPromise(Effect.flatMap(TelegramDesk, (desk) => desk.look()));
      await expect.poll(() => telegramApp.alpha.runtime.runSync(Effect.map(TelegramDesk, (desk) => {
        const latest = desk.shown.get();
        return [latest.status?.auth.account, latest.list.state.list.status];
      }))).toEqual([account, "Loaded"]);
      await expect.element(contact).toBeVisible();
    };
    await switchTelegramAccount(701071);
    expect(suiteBridge()?.perform(beforeSwitch, "Old account draft")).toBe("refused");
    await expect.element(listSearch).toHaveValue("");
    const optionsId = () => suiteOffer()?.controls.find(({ label }) => label === "Telegram options")?.id ?? "";
    const otherOptions = optionsId();
    expect(otherOptions).not.toBe("");
    await switchTelegramAccount(701067);
    expect(suiteBridge()?.perform(otherOptions)).toBe("refused");
    const beforeTyping = optionsId();
    expect(beforeTyping).not.toBe("");
    await listSearch.fill("Private local edit");
    await listSearch.fill("");
    expect(suiteBridge()?.perform(beforeTyping)).toBe("refused");
    const telegramOptions = await actThin("Telegram options");
    const signOut = page.getByRole("menuitem", { name: "Sign out", exact: true });
    await expect.element(signOut).toBeVisible();
    const optionsMenu = suiteBridge()?.read();
    expect(optionsMenu?.offer).toMatchObject({ view: "telegram", layer: "telegram-options", controls: [] });
    expect(JSON.stringify(optionsMenu)).not.toMatch(/Sign out|Edit profile|New chat|Owner|Private local edit|Fixture confidential|701067|701073|user:82|channel:92/u);
    await userEvent.keyboard("{Escape}");
    await expect.element(signOut).not.toBeInTheDocument();
    await expect.element(contact).toBeVisible();
    expect(suiteBridge()?.perform(telegramOptions)).toBe("refused");
    const newChatButton = page.getByRole("button", { name: "New chat", exact: true });
    await expect.element(newChatButton).toBeEnabled();
    const finderParent = newChatButton.element().closest("[data-alpha-telegram-list]");
    await actThin("New chat");
    const newChatSheet = page.getByRole("dialog", { name: "New chat", exact: true });
    const newChatName = newChatSheet.getByRole("textbox", { name: "Username or phone number", exact: true });
    const closeNewChat = newChatSheet.getByRole("button", { name: "Close new chat", exact: true });
    await expect.element(newChatName).toBeEnabled();
    await expect.element(closeNewChat).toBeEnabled();
    const submitNewChat = newChatSheet.getByRole("button", { name: "Open", exact: true });
    await expect.element(submitNewChat).toBeDisabled();
    const mountedFinder = newChatSheet.element();
    const mountedName = newChatName.element();
    const newChatOffer = suiteOffer();
    expect(newChatOffer).toMatchObject({ layer: "telegram-new-chat", controls: [
      { role: "button", label: "Close new chat", id: expect.any(String) as unknown },
      { role: "field", label: "Username or phone number", id: expect.any(String) as unknown },
    ] });
    const oldName = newChatOffer?.controls.find(({ role }) => role === "field")?.id ?? "";
    await newChatName.fill("@owner_fixture_contact");
    await newChatName.fill("");
    expect(suiteBridge()?.perform(oldName, "@old_fixture_contact")).toBe("refused");
    const privateName = "+1 415 555 0102";
    await actThin("Username or phone number", privateName);
    await expect.element(newChatName).toHaveValue(privateName);
    await expect.element(submitNewChat).toBeEnabled();
    expect(newChatSheet.element()).toBe(mountedFinder);
    expect(newChatName.element()).toBe(mountedName);
    const typedFinder = suiteOffer();
    expect(JSON.stringify(typedFinder)).not.toMatch(/415 555 0102|701067|701073|Fixture confidential|"label":"Open"/u);
    const drawnFinder = seeScreen(document)?.controls.map(({ control }) => control);
    expect(drawnFinder?.map(({ label }) => label)).toEqual(["Close new chat", "Username or phone number"]);
    expect(drawnFinder?.find(({ role }) => role === "field")?.value).toBeUndefined();
    const oldCloseFinder = typedFinder?.controls.find(({ label }) => label === "Close new chat")?.id ?? "";
    expect(oldCloseFinder).not.toBe("");
    await closeNewChat.click();
    await expect.element(newChatSheet).not.toBeInTheDocument();
    await expect.element(contact).toBeVisible();
    await newChatButton.click();
    await expect.element(newChatName).toHaveValue("");
    expect(newChatSheet.element()).not.toBe(mountedFinder);
    expect(suiteBridge()?.perform(oldCloseFinder)).toBe("refused");
    await actThin("Username or phone number", privateName);
    await actThin("Close new chat");
    await expect.element(newChatSheet).not.toBeInTheDocument();
    await expect.element(contact).toBeVisible();
    expect(newChatButton.element().closest("[data-alpha-telegram-list]")).toBe(finderParent);
    expect([contactLookups, tg.read, tg.sent]).toEqual([[], [], []]);
    const unread = page.getByRole("tab", { name: "Unread", exact: true });
    expect(JSON.stringify(suiteOffer())).not.toContain(title);
    await actThin("Unread");
    await expect.element(unread).toHaveAttribute("aria-selected", "true");
    await expect.element(contact).not.toBeInTheDocument();
    tg.chatsPageSize = 1;
    await actThin("All");
    await expect.element(contact).toBeVisible();
    await expect.element(otherChat).not.toBeInTheDocument();
    const loadMoreChats = page.getByRole("button", { name: "Load more", exact: true });
    await expect.element(loadMoreChats).toBeEnabled();
    const oldAccountPage = suiteOffer()?.controls.find(({ label }) => label === "Load more")?.id ?? "";
    expect(oldAccountPage).not.toBe("");
    await switchTelegramAccount(701071);
    expect(suiteBridge()?.perform(oldAccountPage)).toBe("refused");
    await switchTelegramAccount(701067);
    await expect.element(loadMoreChats).toBeEnabled();
    const oldFilterPage = suiteOffer()?.controls.find(({ label }) => label === "Load more")?.id ?? "";
    expect(oldFilterPage).not.toBe("");
    await unread.click();
    await expect.element(contact).not.toBeInTheDocument();
    await mainTab.click();
    await expect.element(loadMoreChats).toBeEnabled();
    expect(suiteBridge()?.perform(oldFilterPage)).toBe("refused");
    const firstEntry = contact.element();
    const pageList = firstEntry.closest("ul[data-alpha-telegram-list-read]");
    const currentPage = suiteOffer();
    const pageId = currentPage?.controls.find(({ label }) => label === "Load more")?.id ?? "";
    expect(pageId).not.toBe("");
    expect(JSON.stringify(currentPage)).not.toMatch(/Fixture confidential|701067|701073|user:82|channel:92|"cursor"/u);
    try {
      holdListPage = true;
      expect(suiteBridge()?.perform(pageId)).toBe("pending");
      await expect.poll(() => pages).toEqual([["all", "1"]]);
      expect(suiteBridge()?.status(pageId)).toBe("pending");
      await expect.element(otherChat).not.toBeInTheDocument();
      heldListPage.resolve();
      await expect.poll(() => suiteBridge()?.status(pageId), { timeout: 4_000 }).toBe("applied");
      await expect.element(otherChat).toBeVisible();
      await expect.element(loadMoreChats).not.toBeInTheDocument();
      expect(contact.element()).toBe(firstEntry);
      expect(otherChat.element().closest("ul[data-alpha-telegram-list-read]")).toBe(pageList);
      expect([pages, tg.read, tg.sent]).toEqual([[["all", "1"]], [], []]);
    } finally {
      holdListPage = false;
      heldListPage.resolve();
      delete tg.chatsPageSize;
    }
    await openTelegramContact(contact);
    await telegramApp.close();
  }, 30_000);

  const inspectAttachments = async (view: "telegram" | "slack", field: ReturnType<typeof page.getByRole>) => {
    const original = field.element();
    const open = page.getByRole("button", { name: "Attach media", exact: true });
    const close = page.getByRole("button", { name: "Close attachments", exact: true });
    await actThin("Attach media");
    await expect.element(close).toBeEnabled();
    const picker = suiteBridge()?.read();
    expect(picker?.offer).toMatchObject({ view, layer: view + "-attachments", controls: [
      { role: "button", label: "Close attachments", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(picker)).not.toMatch(/Fixture confidential|fixture-confidential|Send to|Photo|File|Voice note|Caption|history stays private/u);
    const stale = picker?.offer?.controls[0]?.id ?? "";
    await close.click();
    await expect.element(close).not.toBeInTheDocument();
    await open.click();
    await expect.element(close).toBeEnabled();
    expect(suiteBridge()?.perform(stale)).toBe("refused");
    await actThin("Close attachments");
    await expect.element(close).not.toBeInTheDocument();
    expect(field.element()).toBe(original);
    await expect.element(field).toHaveValue("");
    await actThin("Attach media");
    const beforeChoice = suiteOffer()?.controls[0]?.id;
    expect(beforeChoice).toBeDefined();
    const input = document.querySelector<HTMLInputElement>('[data-alpha-attach-sheet] input[aria-label="Choose file"]');
    if (!input) throw new Error("Missing file chooser");
    chooseFile(input, new File(["Owner file"], "private-picker-file.txt", { type: "text/plain" }));
    await expect.element(page.getByText("private-picker-file.txt", { exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(beforeChoice ?? "")).toBe("refused");
    const caption = page.getByRole("textbox", { name: "Caption", exact: true });
    await caption.fill("Owner caption");
    expect(suiteBridge()?.read()).toBeNull();
    await expect.element(caption).toHaveValue("Owner caption");
    await close.click();
    await expect.element(close).not.toBeInTheDocument();
    await expect.element(field).toHaveValue("");
    expect(field.element()).toBe(original);
  };

  const draftId = async (field: ReturnType<typeof page.getByRole>, layer: string, privateText: string) => {
    const previous = "Unsent original";
    const replacement = "Reviewed local draft";
    await field.fill(previous);
    const offer = suiteOffer();
    expect(offer).toMatchObject({ layer, controls: [{ role: "field", label: "Message", consequence: "destructive", id: expect.any(String) as unknown }] });
    const id = offer?.controls[0]?.id ?? "";
    expect(JSON.stringify(offer)).not.toContain(privateText);
    expect(JSON.stringify(offer)).not.toContain(previous);
    expect(suiteBridge()?.perform(id, replacement)).toBe("refused");
    await expect.element(field).toHaveValue(previous);
    expect(suiteBridge()?.perform(id, replacement, true)).toBe("applied");
    await expect.element(field).toHaveValue(replacement);
    expect(suiteBridge()?.perform(id, "Replay", true)).toBe("refused");
    expect(JSON.stringify(suiteOffer())).not.toContain(replacement);
    const changed = suiteOffer()?.controls[0]?.id;
    expect(changed).toBeDefined();
    await field.fill("Owner revised the draft");
    expect(suiteBridge()?.perform(changed ?? "", replacement, true)).toBe("refused");
    await expect.element(field).toHaveValue("Owner revised the draft");
    const current = suiteOffer()?.controls[0]?.id;
    expect(current).toBeDefined();
    return current ?? "";
  };

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  // spec/app/telegram/index.md, "A search goes to the agent once typing pauses, and clearing it shows the chats at once"
  it('Uses suite messaging tabs and drafts (spec/app/telegram/index.md, "Story: Use my Telegram account on my phone")', async () => {
    await page.viewport(390, 844);
    const { mount, telegram, tg, chat, title, telegramChannel, channelTitle, fileName, fileText, fileMedia, filePayload } = suiteTelegramFixture();
    const heldFile = Promise.withResolvers<typeof filePayload>();
    tg.media.set(`${chat}:3@${fileMedia.id}`, filePayload);
    tg.media.set(`${chat}:4@${fileMedia.id}`, heldFile.promise);
    const profileTitle = "Fixture private Telegram profile", profileAbout = "Fixture private Telegram biography";
    tg.profiles.set(chat, { chat, kind: "DirectMessage", title: profileTitle, about: profileAbout, username: "private_fixture_handle", phone: "+1 415 555 0102" });
    const searches: Array<readonly [string, string]> = [];
    const clearSearchRead = Promise.withResolvers<void>();
    const clearSearchReply = Promise.withResolvers<void>();
    const lateSearch = Promise.withResolvers<void>();
    const lateReply = Promise.withResolvers<void>();
    tg.chatSearch = async (peer, query) => {
      searches.push([peer, query]);
      if (query === "telegram history stays") {
        await clearSearchRead.promise;
        clearSearchReply.resolve();
      }
      if (query !== "stays private") return;
      await lateSearch.promise;
      lateReply.resolve();
    };
    const { agent: telegramAgent } = services(telegram);
    const profileRequests: string[] = [];
    const heldProfileRead = Promise.withResolvers<void>();
    const releasedProfileReply = Promise.withResolvers<void>();
    let holdProfile = false;
    const { telegramApp, contact } = await mount(async (request) => {
      const url = new URL(request.url);
      if (url.pathname === "/api/telegram/account/profile" && url.searchParams.get("chat") === chat) {
        profileRequests.push(chat);
        if (holdProfile) {
          await heldProfileRead.promise;
          const result = await telegramAgent(request);
          releasedProfileReply.resolve();
          return result;
        }
      }
      return telegramAgent(request);
    });
    await expect.element(contact).toBeVisible();
    const telegramField = await openTelegramContact(contact);
    await inspectAttachments("telegram", telegramField);
    const conversation = suiteBridge()?.read();
    expect(conversation?.offer).toMatchObject({ view: "telegram", layer: "telegram-composer", controls: [
      { role: "button", label: "Back to chats", id: expect.any(String) as unknown },
      { role: "button", label: "Chat options", id: expect.any(String) as unknown },
      { role: "button", label: "Attach media", id: expect.any(String) as unknown },
      { role: "field", label: "Message", consequence: "destructive", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(conversation)).not.toMatch(/Telegram history stays private|Fixture confidential contact|private-picker-file|Owner caption|Send file/u);
    const priorBack = conversation?.offer?.controls.find(({ label }) => label === "Back to chats")?.id ?? "";
    await telegramField.fill("Owner is still writing");
    expect(suiteBridge()?.perform(priorBack)).toBe("refused");
    await expect.element(telegramField).toHaveValue("Owner is still writing");
    await telegramField.fill("");
    const retainedChat = document.querySelector("[data-alpha-telegram-conversation]");
    const retainedTimeline = retainedChat?.querySelector("[data-alpha-chat-scroller]");
    const profileOpener = page.getByRole("button", { name: `Open ${title} profile`, exact: true });
    await expect.element(profileOpener).toBeEnabled();
    const beforeProfile = [tg.read.length, tg.sent.length, tg.chats[0]?.muteUntil];
    await profileOpener.click();
    const profileSheet = page.getByRole("dialog", { name: profileTitle, exact: true });
    const closeProfile = profileSheet.getByRole("button", { name: "Close profile", exact: true });
    await expect.element(profileSheet.getByText(profileAbout, { exact: true })).toBeVisible();
    await expect.element(closeProfile).toBeEnabled();
    const profileOffer = suiteOffer();
    expect(profileOffer).toMatchObject({ layer: "telegram-profile", controls: [
      { role: "button", label: "Close profile", id: expect.any(String) as unknown },
    ] });
    const describedProfile = seeScreen(document);
    expect([describedProfile?.layer, describedProfile?.controls.map(({ control }) => control.label)]).toEqual(["Profile", ["Close profile"]]);
    expect([JSON.stringify(profileOffer), describedProfile?.text].join(" ")).not.toMatch(/Fixture private Telegram|private_fixture_handle|415 555 0102|Mute notifications|701067|user:82/u);
    const earlierProfileClose = profileOffer?.controls[0]?.id ?? "";
    await closeProfile.click();
    await expect.element(profileSheet).not.toBeInTheDocument();
    await expect.element(page.getByText("Telegram history stays private", { exact: true })).toBeVisible();
    try {
      holdProfile = true;
      await profileOpener.click();
      await expect.element(page.getByLabelText("Loading profile details", { exact: true })).toBeVisible();
      await expect.poll(() => profileRequests).toEqual([chat, chat]);
      expect(suiteBridge()?.perform(earlierProfileClose)).toBe("refused");
      await actThin("Close profile");
      await expect.element(page.getByRole("button", { name: "Close profile", exact: true })).not.toBeInTheDocument();
      await expect.element(page.getByText("Telegram history stays private", { exact: true })).toBeVisible();
      expect([document.querySelector("[data-alpha-telegram-conversation]") === retainedChat,
        retainedChat?.querySelector("[data-alpha-chat-scroller]") === retainedTimeline]).toEqual([true, true]);
      expect([tg.read.length, tg.sent.length, tg.chats[0]?.muteUntil]).toEqual(beforeProfile);
    } finally {
      holdProfile = false;
      heldProfileRead.resolve();
    }
    await releasedProfileReply.promise;
    await later(telegramApp.alpha, 1);
    const afterProfile = telegramApp.alpha.runtime.runSync(Effect.map(TelegramDesk, (desk) => desk.shown.get()));
    expect([afterProfile.conversation.state.chat, afterProfile.profile, afterProfile.profileLoading]).toEqual([chat, undefined, false]);
    const fileButtons = page.getByRole("button", { name: /private-telegram-file\.txt/u });
    const openFile = fileButtons.nth(0), openCopiedFile = fileButtons.nth(1);
    await expect.element(openFile).toBeEnabled();
    await openFile.click();
    const attachmentSheet = page.getByRole("dialog", { name: fileName, exact: true });
    const closeFile = attachmentSheet.getByRole("button", { name: "Close file", exact: true });
    await expect.element(attachmentSheet.getByText(fileText, { exact: true })).toBeVisible();
    await expect.element(attachmentSheet.getByRole("button", { name: "Save copy", exact: true })).toBeEnabled();
    await expect.element(closeFile).toBeEnabled();
    const fileOffer = suiteOffer();
    expect(fileOffer).toMatchObject({ layer: "telegram-file", controls: [
      { role: "button", label: "Close file", id: expect.any(String) as unknown },
    ] });
    const earlierFileClose = fileOffer?.controls[0]?.id ?? "";
    const describedFile = seeScreen(document);
    expect([describedFile?.layer, describedFile?.controls.map(({ control }) => control.label)]).toEqual(["File", ["Close file"]]);
    expect([JSON.stringify(fileOffer), describedFile?.text].join(" ")).not.toMatch(/private-telegram-file|Fixture private Telegram|text\/plain|705010|Save copy|Retry/u);
    await closeFile.click();
    await expect.element(attachmentSheet).not.toBeInTheDocument();
    const download = vi.spyOn(URL, "createObjectURL");
    try {
      await openCopiedFile.click();
      await expect.element(attachmentSheet.getByLabelText(`Loading ${fileName}`, { exact: true })).toBeVisible();
      expect(suiteBridge()?.perform(earlierFileClose)).toBe("refused");
      await actThin("Close file");
      await expect.element(attachmentSheet).not.toBeInTheDocument();
      await expect.element(openFile).toBeVisible();
      await expect.element(openCopiedFile).toBeVisible();
      expect([document.querySelector("[data-alpha-telegram-conversation]") === retainedChat,
        retainedChat?.querySelector("[data-alpha-chat-scroller]") === retainedTimeline]).toEqual([true, true]);
      expect([tg.mediaReads, tg.forwarded, tg.sentMedia]).toEqual([[`${chat}:3@${fileMedia.id}`, `${chat}:4@${fileMedia.id}`], [], []]);
      expect(download).not.toHaveBeenCalled();
    } finally {
      download.mockRestore();
      heldFile.resolve(filePayload);
    }
    await expect.poll(() => telegramApp.alpha.runtime.runSync(Effect.map(TelegramDesk, (desk) => desk.media.get().get(`${chat}:4`)?.status))).toBe("ready");
    await expect.element(attachmentSheet).not.toBeInTheDocument();
    const searchField = page.getByRole("searchbox", { name: "Search in chat", exact: true });
    const closeSearch = page.getByRole("button", { name: "Close chat search", exact: true });
    const searchItem = page.getByRole("menuitem", { name: "Search in chat", exact: true });
    await actThin("Chat options");
    await expect.element(searchItem).toBeVisible();
    expect(suiteOffer()).toMatchObject({ layer: "telegram-chat-options", controls: [{ role: "button", label: "Search in chat", id: expect.any(String) as unknown }] });
    const oldMenuSearch = await actThin("Search in chat");
    await expect.element(searchItem).not.toBeInTheDocument();
    await expect.element(searchField).toHaveValue("");
    expect(suiteOffer()).toMatchObject({ layer: "telegram-chat-search", controls: [
      { role: "field", label: "Search in chat", id: expect.any(String) as unknown },
      { role: "button", label: "Close chat search", id: expect.any(String) as unknown },
    ] });
    await actThin("Search in chat", "Telegram history");
    await expect.element(searchField).toHaveValue("Telegram history");
    await expect.element(page.getByLabelText("Searching messages")).toBeVisible();
    await later(telegramApp.alpha, 350);
    await expect.poll(() => document.querySelector('[aria-label="Chat search results"]')?.textContent).toContain("Telegram history stays private");
    const clearChat = page.getByRole("button", { name: "Clear chat search", exact: true });
    await expect.element(clearChat).toBeEnabled();
    const searchOffer = suiteOffer();
    const oldClear = searchOffer?.controls.find(({ label }) => label === "Clear chat search");
    expect(oldClear).toMatchObject({ role: "button", label: "Clear chat search", id: expect.any(String) as unknown });
    expect(JSON.stringify(searchOffer)).not.toMatch(/Telegram history|Fixture confidential contact|701067|701073|user:82|Mute chat/u);
    const oldField = searchOffer?.controls.find(({ role }) => role === "field")?.id ?? "";
    await searchField.fill("Owner query replaced earlier text");
    expect(suiteBridge()?.perform(oldClear?.id ?? "")).toBe("refused");
    expect(suiteBridge()?.perform(oldField, "Stale query")).toBe("refused");
    await expect.element(searchField).toHaveValue("Owner query replaced earlier text");
    const retainedField = searchField.element();
    const retainedSearch = retainedField.closest("[data-alpha-telegram-chat-search]");
    const readChat = () => telegramApp.alpha.runtime.runSync(Effect.map(TelegramDesk, (desk) => desk.shown.get()));
    try {
      await actThin("Search in chat", "Telegram history stays");
      await expect.element(page.getByLabelText("Searching messages")).toBeVisible();
      await later(telegramApp.alpha, 350);
      await expect.poll(() => searches).toEqual([[chat, "telegram history"], [chat, "telegram history stays"]]);
      await actThin("Clear chat search");
      await expect.element(searchField).toHaveValue("");
      await expect.element(clearChat).not.toBeInTheDocument();
      await expect.element(page.getByLabelText("Searching messages")).not.toBeInTheDocument();
      expect(searchField.element()).toBe(retainedField);
      expect(searchField.element().closest("[data-alpha-telegram-chat-search]")).toBe(retainedSearch);
      expect(retainedChat?.querySelector("[data-alpha-chat-scroller]")).toBe(retainedTimeline);
      expect(document.querySelector('[aria-label="Chat search results"]')).toBeNull();
    } finally {
      clearSearchRead.resolve();
    }
    await clearSearchReply.promise;
    await later(telegramApp.alpha, 1);
    const afterClear = readChat();
    expect([afterClear.conversation.state.chat, afterClear.chatSearching, afterClear.chatFound]).toEqual([chat, false, undefined]);
    expect(searches).toEqual([[chat, "telegram history"], [chat, "telegram history stays"]]);
    try {
      await actThin("Search in chat", "stays private");
      await expect.element(searchField).toHaveValue("stays private");
      await expect.element(page.getByLabelText("Searching messages")).toBeVisible();
      await later(telegramApp.alpha, 350);
      await expect.poll(() => searches).toEqual([[chat, "telegram history"], [chat, "telegram history stays"], [chat, "stays private"]]);
      const oldClose = await actThin("Close chat search");
      await expect.element(searchField).not.toBeInTheDocument();
      await expect.element(telegramField).toHaveValue("");
      expect([document.querySelector("[data-alpha-telegram-conversation]") === retainedChat,
        retainedChat?.querySelector("[data-alpha-chat-scroller]") === retainedTimeline]).toEqual([true, true]);
      await actThin("Chat options");
      expect(suiteBridge()?.perform(oldMenuSearch)).toBe("refused");
      await actThin("Search in chat");
      await expect.element(searchField).toHaveValue("");
      expect(suiteBridge()?.perform(oldClose)).toBe("refused");
    } finally {
      lateSearch.resolve();
    }
    await lateReply.promise;
    await later(telegramApp.alpha, 1);
    const afterLate = readChat();
    expect([afterLate.conversation.state.chat, afterLate.chatSearching, afterLate.chatFound]).toEqual([chat, false, undefined]);
    await expect.element(page.getByLabelText("Searching messages")).not.toBeInTheDocument();
    expect(document.querySelector('[aria-label="Chat search results"]')).toBeNull();
    await expect.element(closeSearch).toBeEnabled();
    await actThin("Close chat search");
    const telegramDraft = await draftId(telegramField, "telegram-composer", title);
    await page.getByText("Telegram history stays private", { exact: true }).click();
    await page.getByRole("menuitem", { name: "Reply", exact: true }).click();
    await expect.element(page.getByRole("button", { name: "Cancel reply", exact: true })).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    expect(suiteBridge()?.perform(telegramDraft, "An old draft", true)).toBe("refused");
    await page.getByRole("button", { name: "Cancel reply", exact: true }).click();
    await telegramField.fill("");
    await actThin("Back to chats");
    await expect.element(contact).toBeVisible();
    await expect.element(page.getByRole("tab", { name: "All", exact: true })).toHaveAttribute("aria-selected", "true");
    await expect.element(telegramField).not.toBeInTheDocument();
    const chats = contact.element().closest("[data-alpha-telegram-list]");
    expect(chats).not.toBeNull();
    expect(Array.from(chats?.attributes ?? [], ({ value }) => value).join(" ")).not.toMatch(/701067|701073/u);
    const channelRow = page.getByRole("button", { name: new RegExp(channelTitle) });
    await channelRow.click();
    await expect.element(page.getByText("Broadcast history stays private", { exact: true })).toBeVisible();
    await expect.element(telegramField).not.toBeInTheDocument();
    expect(suiteOffer()).toMatchObject({ view: "telegram", layer: "telegram-chat", controls: [
      { role: "button", label: "Chat options", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(suiteOffer())).not.toMatch(/Fixture confidential channel|Broadcast history|channel:92|Mute/u);
    const releasedAccountRead = Promise.withResolvers<void>();
    const returnedAccountRead = Promise.withResolvers<void>();
    tg.chatSearch = async (peer, query) => {
      searches.push([peer, query]);
      if (query !== "broadcast history") return;
      await releasedAccountRead.promise;
      returnedAccountRead.resolve();
    };
    try {
      await actThin("Chat options");
      await actThin("Search in chat");
      await actThin("Search in chat", "Broadcast history");
      await expect.element(searchField).toHaveValue("Broadcast history");
      await expect.element(page.getByLabelText("Searching messages")).toBeVisible();
      await later(telegramApp.alpha, 350);
      await expect.poll(() => searches.at(-1)).toEqual([telegramChannel, "broadcast history"]);
      const oldAccount = suiteOffer();
      const fieldBeforeAccountChange = oldAccount?.controls.find(({ role }) => role === "field")?.id ?? "";
      const closeBeforeAccountChange = oldAccount?.controls.find(({ role }) => role === "button")?.id ?? "";
      tg.status = { ...tg.status, auth: { ...tg.status.auth, account: 701069 } };
      await telegramApp.alpha.runtime.runPromise(Effect.flatMap(TelegramDesk, (desk) => desk.look()));
      await expect.element(channelRow).toBeVisible();
      await expect.element(searchField).not.toBeInTheDocument();
      await channelRow.click();
      await expect.element(page.getByText("Broadcast history stays private", { exact: true })).toBeVisible();
      expect(suiteBridge()?.perform(fieldBeforeAccountChange, "Retired query")).toBe("refused");
      expect(suiteBridge()?.perform(closeBeforeAccountChange)).toBe("refused");
      await actThin("Chat options");
      await actThin("Search in chat");
      await expect.element(searchField).toHaveValue("");
    } finally {
      releasedAccountRead.resolve();
    }
    await returnedAccountRead.promise;
    await later(telegramApp.alpha, 1);
    const afterAccountChange = telegramApp.alpha.runtime.runSync(Effect.map(TelegramDesk, (desk) => desk.shown.get()));
    expect([afterAccountChange.status?.auth.account, afterAccountChange.conversation.state.chat, afterAccountChange.chatFound])
      .toEqual([701069, telegramChannel, undefined]);
    await actThin("Close chat search");
    await expect.element(searchField).not.toBeInTheDocument();
    await expect.element(page.getByText("Broadcast history stays private", { exact: true })).toBeVisible();
    expect(tg.sent).toEqual([]);
    expect(tg.messages.get(chat)?.map(({ text }) => text)).toEqual(["", "", "Telegram history stays private"]);
    await telegramApp.close();
  }, 30_000);

  const openSuiteSlack = async (start: "ready" | "unreachable" = "ready") => {
    await page.viewport(390, 844);
    const slack = { ...scene(), phone: true };
    slack.slack.unreachable = start === "unreachable";
    const workspace = "Fixture confidential workspace";
    const slackAccount = "T724311", slackOwner = "U724392";
    slack.slack.accounts = [{ accountId: slackAccount, teamId: slackAccount, teamName: workspace, userId: slackOwner, userName: "fixtureOwner" }];
    slack.slack.users.set(slackAccount, [{ id: "U3", name: "ben", realName: "Ben Ito" }]);
    slack.slack.conversations.set(slackAccount, [{
      id: "C1", kind: "channel", name: "fixture-confidential-channel", title: "fixture-confidential-channel",
      latestTs: "1700000100.000100", lastRead: "", counted: true, unread: 2, unreadAtLeast: false, mentions: 1, threadReplies: 1, muted: false,
    }]);
    slack.slack.messages.set(`${slackAccount}/C1`, [{
      ts: "1700000100.000100", user: "U2", userName: "ana", text: "Slack history stays private", replyCount: 1,
      latestReply: "1700000101.000100", reactions: [], edited: false, own: false,
    }]);
    const slackApp = await openOver(fakeWorld(slack), only("view:Slack", "notice"), { world: slack, surface: { mode: "app", view: "Slack" } });
    const channel = page.getByRole("button", { name: /fixture-confidential-channel/ });
    if (start === "unreachable") {
      const retrySlack = await suiteMessagingRetry("slack");
      const conversations = Promise.withResolvers<void>();
      slack.slack.holdConversations = new Map([[slackAccount, conversations.promise]]);
      slack.slack.unreachable = false;
      try {
        expect(suiteBridge()?.perform(retrySlack)).toBe("pending");
        await expect.poll(() => slack.slack.holdConversations?.has(slackAccount)).toBe(false);
        await expect.element(channel).not.toBeInTheDocument();
        expect(suiteBridge()?.perform(retrySlack)).toBe("refused");
        expect(slack.slack.accountReads).toBe(1);
        expect(suiteBridge()?.status(retrySlack)).toBe("pending");
      } finally {
        conversations.resolve();
      }
      await expect.poll(() => suiteBridge()?.status(retrySlack), { timeout: 4_000 }).toBe("applied");
      expect(suiteOffer()?.layer).toBe("slack-sections");
    }
    await expect.element(channel).toBeVisible();
    const slackSearch = page.getByRole("searchbox", { name: "Search Slack", exact: true });
    await expect.element(slackSearch).toBeEnabled();
    return { slack, slackApp, slackAccount, workspace, channel, slackSearch };
  };

  const inspectSlackMenu = async (label: string, layer: string, item: string) => {
    const opener = await actThin(label);
    const ownerAction = page.getByRole("menuitem", { name: item, exact: true });
    await expect.element(ownerAction).toBeVisible();
    const menu = suiteBridge()?.read();
    expect(menu?.offer).toMatchObject({ view: "slack", layer, controls: [] });
    expect(JSON.stringify(menu)).not.toMatch(/Sign out|Mute conversation|Fixture confidential|fixture-confidential-channel|Slack history|T724311|U724392/u);
    await userEvent.keyboard("{Escape}");
    await expect.element(ownerAction).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(opener)).toBe("refused");
  };

  // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Uses suite messaging tabs and drafts while finding people and searching Slack (spec/app/slack/index.md, "Story: Search my Slack workspace")', async () => {
    const { slack, slackApp, slackAccount, workspace, channel, slackSearch } = await openSuiteSlack();
    await inspectSlackMenu("Slack options", "slack-options", `Sign out ${workspace}`);
    const newMessage = page.getByRole("dialog", { name: "New message", exact: true });
    const person = newMessage.getByRole("searchbox", { name: "Find a person", exact: true });
    const closeFinder = newMessage.getByRole("button", { name: "Close new message", exact: true });
    const openPerson = await actThin("New message");
    await expect.element(person).toHaveValue("");
    const firstPerson = suiteOffer()?.controls.find(({ role }) => role === "field")?.id ?? "";
    expect(firstPerson).not.toBe("");
    await person.fill("owner");
    await person.fill("");
    expect(suiteBridge()?.perform(firstPerson, "stale")).toBe("refused");
    await actThin("Find a person", "ben");
    await expect.element(person).toHaveValue("ben");
    await expect.element(newMessage.getByRole("button", { name: /Ben Ito/ })).toBeVisible();
    const peopleOffer = suiteOffer();
    expect(peopleOffer?.layer).toBe("slack-new-dm");
    expect(peopleOffer?.controls.map(({ label, role }) => [label, role])).toEqual([
      ["Close new message", "button"], ["Find a person", "field"],
    ]);
    expect(JSON.stringify(peopleOffer)).not.toMatch(/ben|ito|fixture|T724311|U724392|U3\b/iu);
    const personClose = peopleOffer?.controls.find(({ role }) => role === "button")?.id ?? "";
    expect(personClose).not.toBe("");
    await closeFinder.click();
    await expect.element(channel).toBeVisible();
    expect(suiteBridge()?.perform(openPerson)).toBe("refused");
    await actThin("New message");
    await expect.element(person).toHaveValue("");
    expect(suiteBridge()?.perform(personClose)).toBe("refused");
    await actThin("Close new message");
    await expect.element(newMessage).not.toBeInTheDocument();
    await expect.element(channel).toBeVisible();
    await actThin("New message");
    const unchangedClose = suiteOffer()?.controls.find(({ label }) => label === "Close new message")?.id;
    if (!unchangedClose) throw new Error("Expected Close for the empty finder");
    await person.fill("owner");
    await person.fill("");
    expect(suiteBridge()?.perform(unchangedClose)).toBe("refused");
    const lookup = Promise.withResolvers<void>();
    slack.slack.holdUsers = new Map([["ben", lookup.promise]]);
    let waitingClose: string | undefined;
    try {
      await actThin("Find a person", "ben");
      await expect.poll(() => slack.slack.holdUsers?.has("ben")).toBe(false);
      waitingClose = suiteOffer()?.controls.find(({ label }) => label === "Close new message")?.id;
    } finally {
      lookup.resolve();
    }
    await expect.element(newMessage.getByRole("button", { name: /Ben Ito/ })).toBeVisible();
    if (!waitingClose) throw new Error("Expected Close while the directory search was pending");
    const closing = suiteBridge()?.perform(waitingClose);
    await expect.poll(() => closing === "pending" ? suiteBridge()?.status(waitingClose) : closing).toBe("applied");
    await expect.element(channel).toBeVisible();
    expect(suiteBridge()?.perform(waitingClose)).toBe("refused");
    expect(slack.slack.posted).toEqual([]);
    const unreadSection = page.getByRole("tab", { name: /^Unread\s*1$/u });
    const mentionsSection = page.getByRole("tab", { name: /^Mentions\s*1$/u });
    await expect.element(unreadSection).toBeVisible();
    await expect.element(mentionsSection).toBeVisible();
    expect(seeScreen(document)?.controls.filter(({ control }) => control.role === "tab").map(({ control }) => control.label))
      .toEqual(["All", "Unread", "Mentions", "Channels", "DMs"]);
    await actThin("Unread");
    await expect.element(unreadSection).toHaveAttribute("aria-selected", "true");
    await expect.element(channel).toBeVisible();
    await actThin("Mentions");
    await expect.element(mentionsSection).toHaveAttribute("aria-selected", "true");
    await expect.element(channel).toBeVisible();
    await actThin("All");
    await expect.element(page.getByRole("tab", { name: "All", exact: true })).toHaveAttribute("aria-selected", "true");
    await expect.poll(() => suiteOffer()?.controls.some(({ label }) => label === "Slack options")).toBe(true);
    const slackSearchOffer = suiteOffer();
    expectSelectedTab(slackSearchOffer, "All");
    expect(slackSearchOffer?.controls.map(({ label }) => label)).toEqual(["New message", "Slack options", "Search Slack", "All", "Unread", "Mentions", "Channels", "DMs"]);
    const searchId = slackSearchOffer?.controls.find(({ label }) => label === "Search Slack")?.id ?? "";
    const heldSearch = Promise.withResolvers<void>();
    slack.slack.holdConversations = new Map([[slackAccount, heldSearch.promise]]);
    const query = "Slack history";
    try {
      expect(suiteBridge()?.perform(searchId, query)).toBe("pending");
      await expect.element(slackSearch).toHaveValue(query);
      await expect.poll(async () => {
        if (slack.slack.holdConversations?.has(slackAccount)) await later(slackApp.alpha, 100);
        return slack.slack.holdConversations?.has(slackAccount);
      }).toBe(false);
      expect(suiteBridge()?.status(searchId)).toBe("pending");
      expect(slack.slack.searched).toEqual([]);
    } finally {
      heldSearch.resolve();
    }
    await expect.poll(() => slack.slack.searched).toEqual([query.toLowerCase()]);
    const match = page.getByText("Slack history stays private", { exact: true });
    await expect.element(match).toBeVisible();
    await expect.poll(() => suiteBridge()?.status(searchId)).toBe("applied");
    const onSearch = suiteOffer();
    const retiredClear = onSearch?.controls.find(({ label }) => label === "Clear search")?.id ?? "";
    expect(retiredClear).not.toBe("");
    expect(onSearch?.controls.some(({ label }) => label === "Slack options")).toBe(false);
    expect(onSearch?.controls.some(({ label }) => label === "New message")).toBe(false);
    expect(onSearch?.controls.some(({ label }) => label === "Unread" || label === "Mentions")).toBe(false);
    expect(JSON.stringify(onSearch)).not.toMatch(/Slack history|fixture-confidential-channel|T724311|U724392/u);
    await slackSearch.fill("No matching confidential results");
    await expect.poll(async () => {
      if (slack.slack.searched.length < 2) await later(slackApp.alpha, 100);
      return slack.slack.searched;
    }).toEqual([query.toLowerCase(), "no matching confidential results"]);
    await expect.element(page.getByText("No results", { exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(retiredClear)).toBe("refused");
    await actThin("Clear search");
    await expect.element(slackSearch).toHaveValue("");
    await expect.element(channel).toBeVisible();
    await expect.element(match).not.toBeInTheDocument();
    expect([slack.slack.searched, slack.slack.posted]).toEqual([[query.toLowerCase(), "no matching confidential results"], []]);
    expect(JSON.stringify(suiteOffer())).not.toContain(workspace);
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Uses suite messaging tabs and drafts in Slack channels and threads (spec/app/slack/index.md, "Story: See what changed in Slack while it is open")', async () => {
    const { slack, channel } = await openSuiteSlack("unreachable");
    await actThin("DMs");
    await expect.element(page.getByRole("tab", { name: "DMs", exact: true })).toHaveAttribute("aria-selected", "true");
    await expect.element(channel).not.toBeInTheDocument();
    await actThin("Channels");
    await expect.element(channel).toBeVisible();
    const channelOffer = suiteOffer();
    expectSelectedTab(channelOffer, "Channels");
    const workspaceOptions = channelOffer?.controls.find(({ label }) => label === "Slack options")?.id;
    expect(workspaceOptions).toBeDefined();
    await channel.click();
    const slackField = page.getByRole("textbox", { name: "Message #fixture-confidential-channel", exact: true });
    await expect.element(slackField).toBeVisible();
    const slackBack = page.getByRole("button", { name: "Back to conversations", exact: true });
    await expect.element(slackBack).toBeEnabled();
    await expect.element(page.getByText("Slack history stays private", { exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(workspaceOptions ?? "")).toBe("refused");
    await inspectSlackMenu("Conversation options", "slack-conversation-options", "Mute conversation");
    await inspectAttachments("slack", slackField);
    const originalSlack = slackField.element();
    const originalTimeline = document.querySelector("[data-alpha-slack-conversation] [data-alpha-chat-scroller]");
    await actThin("Conversation info");
    const infoClose = page.getByRole("button", { name: "Close channel info", exact: true });
    await expect.element(infoClose).toBeVisible();
    const infoSheet = suiteBridge()?.read();
    expect(infoSheet?.offer).toMatchObject({ view: "slack", layer: "slack-info", controls: [
      { role: "button", label: "Close channel info", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(infoSheet)).not.toMatch(/fixture-confidential-channel|Slack history stays private|Mute|T724311|U724392/u);
    const staleCloseInfo = infoSheet?.offer?.controls[0]?.id ?? "";
    await infoClose.click();
    await expect.element(infoClose).not.toBeInTheDocument();
    await actThin("Conversation info");
    expect(suiteBridge()?.perform(staleCloseInfo)).toBe("refused");
    await actThin("Close channel info");
    await expect.element(infoClose).not.toBeInTheDocument();
    expect(slackField.element()).toBe(originalSlack);
    await expect.element(slackField).toHaveValue("");
    expect(originalTimeline).not.toBeNull();
    expect(document.querySelector("[data-alpha-slack-conversation] [data-alpha-chat-scroller]")).toBe(originalTimeline);
    const slackConversation = suiteBridge()?.read();
    expect(slackConversation?.offer).toMatchObject({ view: "slack", layer: "slack-composer", controls: [
      { role: "button", label: "Back to conversations", id: expect.any(String) as unknown },
      { role: "button", label: "Conversation info", id: expect.any(String) as unknown },
      { role: "button", label: "Conversation options", id: expect.any(String) as unknown },
      { role: "button", label: "Attach media", id: expect.any(String) as unknown },
      { role: "field", label: "Message", consequence: "destructive", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(slackConversation)).not.toMatch(/fixture-confidential-channel|Slack history stays private|private-picker-file|Owner caption|Send file|T724311|U724392/u);
    const slackBackId = slackConversation?.offer?.controls[0]?.id ?? "";
    const conversationOptions = slackConversation?.offer?.controls.find(({ label }) => label === "Conversation options")?.id ?? "";
    const infoTrigger = slackConversation?.offer?.controls.find(({ label }) => label === "Conversation info")?.id ?? "";
    await slackField.fill(" ");
    expect(suiteBridge()?.perform(infoTrigger)).toBe("refused");
    expect(suiteBridge()?.perform(conversationOptions)).toBe("refused");
    expect(suiteBridge()?.perform(slackBackId)).toBe("refused");
    await expect.element(slackField).toHaveValue(" ");
    const slackDraft = await draftId(slackField, "slack-composer", "fixture-confidential-channel");
    await slackBack.click();
    await expect.element(channel).toBeVisible();
    await channel.click();
    await expect.element(slackField).toHaveValue("");
    await expect.element(page.getByText("Slack history stays private", { exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(slackDraft, "An old draft", true)).toBe("refused");
    const beforeThread = suiteOffer()?.controls.find(({ label }) => label === "Back to conversations")?.id;
    expect(beforeThread).toBeDefined();
    const openThread = page.getByRole("button", { name: /^1 reply(?: |$)/u });
    await openThread.click();
    const threadBack = page.getByRole("button", { name: "Back to channel", exact: true });
    const reply = page.getByRole("textbox", { name: "Reply…", exact: true });
    await expect.element(threadBack).toBeEnabled();
    expect(suiteBridge()?.perform(beforeThread ?? "")).toBe("refused");
    await expect.poll(suiteOffer).toMatchObject({ view: "slack", layer: "slack-thread", controls: [
      { role: "button", label: "Back to channel", id: expect.any(String) as unknown },
    ] });
    const offeredThread = suiteOffer();
    expect(JSON.stringify(offeredThread)).not.toMatch(/fixture-confidential-channel|Slack history stays private|Reply…|Send|T724311|U724392/u);
    const threadDraftChanged = offeredThread?.controls[0]?.id ?? "";
    await reply.fill("Keep what the owner typed");
    expect(suiteBridge()?.perform(threadDraftChanged)).toBe("refused");
    expect(suiteOffer()).toBeUndefined();
    await expect.element(reply).toHaveValue("Keep what the owner typed");
    await reply.fill("");
    const markedBeforeBack = [...slack.slack.marked];
    let resetFronts = 0;
    slack.slack.holdFrontReset = () => { resetFronts += 1; return Promise.resolve(); };
    const previousThread = await actThin("Back to channel");
    expect([slack.slack.marked, slack.slack.posted, slack.slack.uploadedFiles]).toEqual([markedBeforeBack, [], []]);
    await expect.element(slackField).toHaveValue("");
    await expect.element(page.getByText("Slack history stays private", { exact: true })).toBeVisible();
    await openThread.click();
    await expect.element(threadBack).toBeEnabled();
    expect(suiteBridge()?.perform(previousThread)).toBe("refused");
    await actThin("Back to channel");
    expect(resetFronts).toBe(0);
    const closeStarted = Promise.withResolvers<void>();
    const releaseClose = Promise.withResolvers<void>();
    slack.slack.holdFrontReset = () => { closeStarted.resolve(); return releaseClose.promise; };
    const delayedBack = suiteOffer()?.controls.find(({ label }) => label === "Back to conversations")?.id ?? "";
    try {
      expect(suiteBridge()?.perform(delayedBack)).toBe("pending");
      await closeStarted.promise;
      await slackField.fill("Owner typed while closing");
    } finally {
      delete slack.slack.holdFrontReset;
      releaseClose.resolve();
    }
    await expect.poll(() => suiteBridge()?.status(delayedBack), { timeout: 4_000 }).toBe("uncertain");
    await expect.element(slackField).toHaveValue("Owner typed while closing");
    await slackField.fill("");
    await actThin("Back to conversations");
    await expect.element(channel).toBeVisible();
    await expect.element(page.getByRole("tab", { name: "Channels", exact: true })).toHaveAttribute("aria-selected", "true");
    expectSelectedTab(suiteOffer(), "Channels");
    const slackList = channel.element().closest("[data-alpha-slack-list]");
    expect(slackList).not.toBeNull();
    expect(Array.from(slackList?.attributes ?? [], ({ value }) => value).join(" ")).not.toMatch(/T724311|U724392/u);
    expect(slack.slack.posted).toEqual([]);
  }, 30_000);

  // spec/app/wallet/transfer.md, "Story: Send"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Suite Wallet (spec/app/wallet/passes.md, "The add sheet opens on the Passes tab when no pass detail is open")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    world.wallet.custody = "ready";
    const { alpha } = await openOver(fakeWorld(world), only("view:Wallet", "notice"), { world, surface: { mode: "app", view: "Wallet" } });
    const deck = () => wallet.runtime(alpha).runPromise(Effect.flatMap(Passes, (machine) => machine.get()));
    const passes = page.getByRole("tab", { name: "Passes & Cards", exact: true });
    const crypto = page.getByRole("tab", { name: "Crypto", exact: true });
    const receive = page.getByRole("button", { name: "Receive", exact: true });
    await expect.element(passes).toBeVisible();
    await expect.element(receive).toBeVisible();
    await expect.poll(() => suiteOffer()?.layer).toBe("wallet-sections");
    expect(suiteOffer()?.controls).toEqual([
      { role: "tab", label: "Crypto", value: "selected" },
      { role: "tab", label: "Passes & Cards", id: expect.any(String) as unknown },
      { role: "button", label: "Receive", id: expect.any(String) as unknown },
    ]);
    const switched = await actThin("Passes & Cards");
    await expect.element(passes).toHaveAttribute("aria-selected", "true");
    expect(suiteBridge()?.perform(switched)).toBe("refused");
    const held = (await deck()).items;
    const add = await actThin("Add pass");
    const dialog = page.getByRole("dialog", { name: "Add to Passes", exact: true });
    const title = dialog.getByRole("textbox", { name: "Pass title", exact: true });
    const issuer = dialog.getByRole("textbox", { name: "Issuer", exact: true });
    const subtitle = dialog.getByRole("textbox", { name: "Subtitle", exact: true });
    const close = dialog.getByRole("button", { name: "Close add pass", exact: true });
    await expect.element(title).toBeVisible();
    await expect.element(issuer).toBeVisible();
    await expect.element(subtitle).toBeVisible();
    expect(suiteOffer()).toMatchObject({
      layer: "wallet-add-pass",
      controls: [
        { role: "button", label: "Close add pass", id: expect.any(String) as unknown },
        { role: "field", label: "Pass title", id: expect.any(String) as unknown },
        { role: "field", label: "Issuer", id: expect.any(String) as unknown },
        { role: "field", label: "Subtitle", id: expect.any(String) as unknown },
        { role: "toggle", label: "Boarding pass", id: expect.any(String) as unknown },
        { role: "toggle", label: "Event ticket", id: expect.any(String) as unknown },
        { role: "toggle", label: "Membership", id: expect.any(String) as unknown },
        { role: "toggle", label: "Transit pass", id: expect.any(String) as unknown },
      ],
    });
    expect(suiteBridge()?.perform(add)).toBe("refused");
    await actThin("Close add pass");
    await expect.element(passes).toHaveAttribute("aria-selected", "true");

    await actThin("Add pass");
    const handle = (name = "Pass title") => suiteOffer()?.controls.find(({ label }) => label === name)?.id ?? "";
    await expect.element(title).toBeVisible();
    expect(suiteBridge()?.perform(handle(), "4532 0151 1283 0366")).toBe("refused");
    await expect.element(title).toHaveValue("");
    const old = handle();
    await close.click();
    await actThin("Add pass");
    expect(suiteBridge()?.perform(old, "Old draft")).toBe("refused");
    const original = dialog.element();
    const staleKindField = handle();
    const boarding = dialog.getByRole("button", { name: "Boarding pass", exact: true });
    const ticket = dialog.getByRole("button", { name: "Event ticket", exact: true });
    await boarding.click();
    await expect.element(boarding).toHaveAttribute("aria-pressed", "true");
    expect(suiteBridge()?.perform(staleKindField, "Old pass type")).toBe("refused");
    await actThin("Event ticket");
    await expect.element(ticket).toHaveAttribute("aria-pressed", "true");
    await expect.element(boarding).toHaveAttribute("aria-pressed", "false");
    await expect.element(title).toHaveValue("");
    expect(dialog.element()).toBe(original);
    expect(suiteOffer()?.controls.map(({ label }) => label)).not.toContain("Close add pass");
    const privateTitle = "Local conference pass draft";
    const privateIssuer = "Fixture Community Center";
    const privateSubtitle = "Synthetic event admission";
    await actThin("Pass title", privateTitle);
    await expect.element(title).toHaveValue(privateTitle);
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Issuer", "Subtitle"]);
    const retiredIssuer = handle("Issuer");
    const barcode = dialog.getByRole("textbox", { name: "Barcode or member code", exact: true });
    await barcode.fill("Owner entered barcode fixture");
    expect(suiteBridge()?.perform(retiredIssuer, "Wrong visit")).toBe("refused");
    expect(suiteOffer()?.controls).toEqual([]);
    await barcode.fill("");
    issuer.element().scrollIntoView({ block: "center" });
    expect(suiteBridge()?.perform(handle("Issuer"), "4532 0151 1283 0366")).toBe("refused");
    await expect.element(issuer).toHaveValue("");
    await actThin("Issuer", privateIssuer);
    await expect.element(issuer).toHaveValue(privateIssuer);
    const subtitleOffer = suiteOffer();
    expect(subtitleOffer?.controls.map(({ label }) => label)).toEqual(["Subtitle"]);
    expect(JSON.stringify(subtitleOffer)).not.toMatch(/Local conference pass draft|Fixture Community Center|Barcode or member code|NFC/u);
    expect(suiteBridge()?.perform(handle("Subtitle"), "4532 0151 1283 0366")).toBe("refused");
    await expect.element(subtitle).toHaveValue("");
    await actThin("Subtitle", privateSubtitle);
    await expect.element(subtitle).toHaveValue(privateSubtitle);
    await expect.element(title).toHaveValue(privateTitle);
    await expect.element(issuer).toHaveValue(privateIssuer);
    expect(dialog.element()).toBe(original);
    expect(suiteOffer()).toMatchObject({ layer: "wallet-add-pass", controls: [] });
    expect(seeScreen(document)).toMatchObject({ text: "Add to Passes", controls: [] });
    expect((await deck()).items).toEqual(held);
    await close.click();
    await expect.element(dialog).not.toBeInTheDocument();
    expect((await deck()).items).toEqual(held);
    await actThin("Add pass");
    await dialog.getByRole("button", { name: "Bank link", exact: true }).click();
    await expect.element(dialog.getByRole("textbox", { name: "Bank name" })).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await close.click();
    await expect.element(passes).toHaveAttribute("aria-selected", "true");
    expect((await deck()).items).toEqual(held);

    const stale = suiteOffer()?.controls.find(({ label }) => label === "Crypto")?.id;
    expect(stale).toBeDefined();
    await crypto.click();
    await expect.element(crypto).toHaveAttribute("aria-selected", "true");
    await passes.click();
    await expect.element(passes).toHaveAttribute("aria-selected", "true");
    expect(suiteBridge()?.perform(stale ?? "")).toBe("refused");
    await actThin("Crypto");

    // spec/app/wallet/index.md, "Story: Receive"
    const section = crypto.element().closest("[data-alpha-wallet-sections]");
    await actThin("Receive");
    const receiveSheet = await visibleWalletReceive();
    const offer = suiteOffer();
    expect(offer).toMatchObject({ layer: "wallet-receive", controls: [{ role: "button", label: "Close receive", id: expect.any(String) as unknown }] });
    expect(JSON.stringify(offer)).not.toMatch(/Ethereum|Solana|address|QR code|Copy/u);
    const formerClose = offer?.controls[0]?.id ?? "";
    await receiveSheet.getByRole("button", { name: "Close receive", exact: true }).click();
    await receive.click();
    await visibleWalletReceive();
    expect(suiteBridge()?.perform(formerClose)).toBe("refused");
    await actThin("Close receive");
    await expectReturnedToCrypto(receiveSheet, crypto, section, world);

    const beforeSheet = suiteOffer()?.controls.find(({ label }) => label === "Passes & Cards")?.id;
    expect(beforeSheet).toBeDefined();
    // spec/app/wallet/transfer.md, "The send form opens when nothing else is under way, and closes without asking anything"
    const sendButton = page.getByRole("button", { name: "Send", exact: true });
    const transferDraft = page.getByRole("dialog", { name: "Send", exact: true });
    const recipient = transferDraft.getByRole("textbox", { name: "Recipient", exact: true });
    await sendButton.click();
    await expect.element(recipient).toHaveValue("");
    expect(suiteBridge()?.perform(beforeSheet ?? "")).toBe("refused");
    expect(suiteOffer()).toMatchObject({ layer: "wallet-transfer-draft", controls: [{ role: "button", label: "Close transfer draft", id: expect.any(String) as unknown }] });
    await actThin("Close transfer draft");
    await expect.element(transferDraft).not.toBeInTheDocument();
    expect(crypto.element().closest("[data-alpha-wallet-sections]")).toBe(section);
    await sendButton.click();
    await expect.element(recipient).toBeVisible();
    const blankClose = suiteOffer()?.controls[0]?.id ?? "";
    await recipient.fill("Owner private recipient fixture");
    await transferDraft.getByRole("textbox", { name: "Amount", exact: true }).fill("1");
    await expect.element(transferDraft.getByRole("button", { name: "Review", exact: true })).toBeEnabled();
    expect(suiteBridge()?.perform(blankClose)).toBe("refused");
    expect(suiteOffer()).toBeUndefined();
    expect(seeScreen(document)?.controls).toEqual([]);
    await expect.element(recipient).toHaveValue("Owner private recipient fixture");
    await transferDraft.getByRole("button", { name: "Close transfer draft", exact: true }).click();
    await expect.element(transferDraft).not.toBeInTheDocument();
    expect(world.wallet.askings).toEqual([]);
    expect(world.wallet.operations).toEqual([]);
  }, 30_000);

  async function visibleWalletReceive() {
    const dialog = page.getByRole("dialog", { name: "Receive", exact: true });
    await expect.element(dialog.getByText("0x52908400098527886E0F7030069857D2E4169EE7", { exact: true })).toBeVisible();
    await expect.element(dialog.getByRole("button", { name: "Copy Ethereum address", exact: true })).toBeEnabled();
    return dialog;
  }

  it('Launcher Wallet (spec/app/wallet/passes.md, "The add sheet opens on the Passes tab when no pass detail is open")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    holdHomeRole(world);
    world.wallet.custody = "ready";
    const review = textReview(world.notes.owner, "open-wallet-pass", { type: "screen_press", label: "Add pass" });
    world.telephony.textReview = review;
    const { alpha } = await open(world, only("home", "assistant", "notice", "view:Wallet"));
    await coverLifted(alpha);
    await setAskFirst(alpha, false);
    await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Wallet" })));
    const passes = page.getByRole("tab", { name: "Passes & Cards", exact: true });
    await passes.click();
    await expect.element(passes).toHaveAttribute("aria-selected", "true");
    await page.getByRole("button", { name: "Open conversation", exact: true }).click();

    const ask = async (id: string, operation: Extract<Parameters<typeof alsoPending>[2], { type: "screen_press" | "screen_fill" }>) => {
      const count = review.receipts.length;
      const prompt = operation.type === "screen_press" ? `Press ${operation.label}` : `Fill ${operation.label} with ${operation.value}`;
      world.ask.nextReplyChunks = ["Working on Wallet."];
      world.ask.nextActions = () => {
        alsoPending(review, id, operation, lastOwnerTurn(world).messageId);
        return [directProposal(id)];
      };
      const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
      await dock.getByRole("textbox", { name: "Message Alpha", exact: true }).fill(prompt);
      await dock.getByRole("button", { name: "Send", exact: true }).click();
      await deviceReceipts(alpha, review).toHaveLength(count + 1);
      expect(review.receipts.at(-1)).toMatchObject({ outcome: "applied", operationId: id });
    };
    const dialog = page.getByRole("dialog", { name: "Add to Passes", exact: true });
    await ask("open-manual-pass", { type: "screen_press", label: "Add pass" });
    await expect.element(dialog.getByRole("region", { name: "Ask Alpha", exact: true })).toBeVisible();
    await ask("close-pristine-pass", { type: "screen_press", label: "Close add pass" });
    await expect.element(dialog).not.toBeInTheDocument();
    await expect.element(passes).toHaveAttribute("aria-selected", "true");
    await ask("reopen-manual-pass", { type: "screen_press", label: "Add pass" });
    world.ask.metadata = [];
    const retained = dialog.element();
    const privateTitle = "Local gallery pass draft";
    const privateIssuer = "Fixture Art Gallery";
    const privateSubtitle = "Synthetic afternoon visit";
    await ask("pick-wallet-event-ticket", { type: "screen_press", label: "Event ticket" });
    await expect.element(dialog.getByRole("button", { name: "Event ticket", exact: true })).toHaveAttribute("aria-pressed", "true");
    expect(seeScreen(document)?.controls.some(({ control }) => control.label === "Close add pass")).toBe(false);
    await ask("fill-manual-pass-title", { type: "screen_fill", label: "Pass title", value: privateTitle });
    await ask("fill-manual-pass-issuer", { type: "screen_fill", label: "Issuer", value: privateIssuer });
    await ask("fill-manual-pass-subtitle", { type: "screen_fill", label: "Subtitle", value: privateSubtitle });
    await expect.element(dialog.getByRole("textbox", { name: "Pass title", exact: true })).toHaveValue(privateTitle);
    await expect.element(dialog.getByRole("textbox", { name: "Issuer", exact: true })).toHaveValue(privateIssuer);
    await expect.element(dialog.getByRole("textbox", { name: "Subtitle", exact: true })).toHaveValue(privateSubtitle);
    expect(dialog.element()).toBe(retained);
    expect(world.ask.metadata.at(-1)).toMatchObject({ screen: { view: "wallet", layer: "wallet-add-pass", controls: [{ role: "field", label: "Subtitle" }] } });
    expect(JSON.stringify(world.ask.metadata)).not.toMatch(/Local gallery pass draft|Fixture Art Gallery|Synthetic afternoon visit|Barcode or member code|NFC/u);
    expect(seeScreen(document)).toMatchObject({ text: "Add to Passes", controls: [] });
    expect((await wallet.runtime(alpha).runPromise(Effect.flatMap(Passes, (machine) => machine.get()))).items).toEqual([]);

    // spec/app/wallet/index.md, "Story: Receive"
    await dialog.getByRole("button", { name: "Close add pass", exact: true }).click();
    await expect.element(dialog).not.toBeInTheDocument();
    expect((await wallet.runtime(alpha).runPromise(Effect.flatMap(Passes, (machine) => machine.get()))).items).toEqual([]);
    const crypto = page.getByRole("tab", { name: "Crypto", exact: true });
    await ask("wallet-crypto", { type: "screen_press", label: "Crypto" });
    await expect.element(crypto).toHaveAttribute("aria-selected", "true");
    const section = crypto.element().closest("[data-alpha-wallet-sections]");
    await ask("wallet-open-receive", { type: "screen_press", label: "Receive" });
    const receiveSheet = await visibleWalletReceive();
    await expect.element(receiveSheet.getByRole("region", { name: "Ask Alpha", exact: true })).toBeVisible();
    await ask("wallet-close-receive", { type: "screen_press", label: "Close receive" });
    expect(world.ask.metadata.at(-1)).toMatchObject({ screen: {
      view: "wallet", layer: "wallet-receive", text: "Receive", controls: [{ role: "button", label: "Close receive" }],
    } });
    expect(JSON.stringify(world.ask.metadata.at(-1))).not.toMatch(/Ethereum|Solana|address|QR code|Copy/u);
    await expectReturnedToCrypto(receiveSheet, crypto, section, world);

    // spec/app/wallet/transfer.md, "The send form opens when nothing else is under way, and closes without asking anything"
    await page.getByRole("region", { name: "Ask Alpha", exact: true }).getByRole("button", { name: "Minimize chat", exact: true }).click();
    await page.getByRole("region", { name: "Wallet", exact: true }).getByRole("button", { name: "Send", exact: true }).click();
    const transferDraft = page.getByRole("dialog", { name: "Send", exact: true });
    const transferDock = transferDraft.getByRole("region", { name: "Ask Alpha", exact: true });
    await expect.element(transferDraft.getByRole("textbox", { name: "Recipient", exact: true })).toHaveValue("");
    await transferDock.getByRole("button", { name: "Open conversation", exact: true }).click();
    await ask("wallet-close-transfer-draft", { type: "screen_press", label: "Close transfer draft" });
    expect(world.ask.metadata.at(-1)).toMatchObject({ screen: {
      view: "wallet", layer: "wallet-transfer-draft", text: "Send", controls: [{ role: "button", label: "Close transfer draft" }],
    } });
    await expect.element(transferDraft).not.toBeInTheDocument();
    await expect.element(crypto).toHaveAttribute("aria-selected", "true");
    expect(crypto.element().closest("[data-alpha-wallet-sections]")).toBe(section);
    expect(world.wallet.askings).toEqual([]);
    expect(world.wallet.operations).toEqual([]);
  }, 30_000);

  async function walletPassDetail(standalone: boolean) {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    world.wallet.custody = "ready";
    holdHomeRole(world);
    const operation = { type: "screen_press", label: "Close pass" } as const;
    const review = textReview(world.notes.owner, "close-wallet-pass-detail", operation);
    world.telephony.textReview = review;
    const { alpha } = standalone
      ? await openOver(fakeWorld(world), only("view:Wallet", "notice"), { world, surface: { mode: "app", view: "Wallet" } })
      : await open(world, only("home", "assistant", "notice", "view:Wallet"));
    if (!standalone) {
      await coverLifted(alpha);
      await setAskFirst(alpha, false);
      await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Wallet" })));
    }
    const passes = page.getByRole("tab", { name: "Passes & Cards", exact: true });
    await passes.click();
    const deck = passes.element().closest("[data-alpha-wallet-sections]");
    expect(deck).not.toBeNull();
    const title = "Private gallery pass";
    const privateValue = "Gallery QR Payload Fixture";
    const add = page.getByRole("button", { name: "Add pass", exact: true });
    const draft = page.getByRole("dialog", { name: "Add to Passes", exact: true });
    for (const issuer of ["First private issuer", "Second private issuer"]) {
      await add.click();
      await draft.getByRole("textbox", { name: "Pass title", exact: true }).fill(title);
      await draft.getByRole("textbox", { name: "Issuer", exact: true }).fill(issuer);
      await draft.getByRole("textbox", { name: "Barcode or member code", exact: true }).fill(privateValue);
      await draft.getByRole("button", { name: "Save pass", exact: true }).click();
      await expect.element(draft).not.toBeInTheDocument();
    }
    const rows = page.getByRole("button", { name: `Open ${title}`, exact: true });
    const first = rows.filter({ hasText: "First private issuer" });
    const second = rows.filter({ hasText: "Second private issuer" });
    const details = page.getByRole("dialog", { name: title, exact: true });
    const close = details.getByRole("button", { name: "Close pass", exact: true });
    const state = () => wallet.runtime(alpha).runPromise(Effect.flatMap(Passes, (machine) => machine.get()));
    const kept = (await state()).items;
    await first.click();
    await expect.element(details.getByText(privateValue, { exact: true })).toBeVisible();
    await expect.element(close).toBeEnabled();

    if (standalone) {
      const offer = suiteOffer();
      expect(offer).toMatchObject({ layer: "wallet-pass-detail", controls: [{ role: "button", label: "Close pass", id: expect.any(String) as unknown }] });
      expect(JSON.stringify(offer)).not.toMatch(/Private gallery pass|Gallery QR Payload Fixture|private issuer|Pin|Archive|Delete/u);
      const old = offer?.controls[0]?.id ?? "";
      await close.click();
      await second.click();
      await expect.element(details.getByText("Second private issuer", { exact: true })).toBeVisible();
      expect(suiteBridge()?.perform(old)).toBe("refused");
      const beforeDelete = suiteOffer()?.controls[0]?.id ?? "";
      await details.getByRole("button", { name: "Delete", exact: true }).click();
      const deletePass = page.getByRole("alertdialog", { name: "Delete pass?", exact: true });
      await expect.element(deletePass.getByRole("button", { name: "Delete pass", exact: true })).toBeEnabled();
      expect(suiteOffer()).toBeUndefined();
      expect(suiteBridge()?.perform(beforeDelete)).toBe("refused");
      await deletePass.getByRole("button", { name: "Cancel", exact: true }).click();
      await actThin("Close pass");
    } else {
      const dock = details.getByRole("region", { name: "Ask Alpha", exact: true });
      await expect.element(dock).toBeVisible();
      await dock.getByRole("button", { name: "Open conversation", exact: true }).click();
      world.ask.metadata = [];
      world.ask.nextReplyChunks = ["Closing the current pass."];
      world.ask.nextActions = () => {
        alsoPending(review, "close-current-wallet-pass", operation, lastOwnerTurn(world).messageId);
        return [directProposal("close-current-wallet-pass")];
      };
      await dock.getByRole("textbox", { name: "Message Alpha", exact: true }).fill("Press Close pass");
      await dock.getByRole("button", { name: "Send", exact: true }).click();
      await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ outcome: "applied", operationId: "close-current-wallet-pass" }));
      const metadata = world.ask.metadata.at(-1);
      expect(metadata).toMatchObject({ screen: { view: "wallet", layer: "wallet-pass-detail", text: "Pass details", controls: [{ role: "button", label: "Close pass" }] } });
      expect(JSON.stringify(metadata)).not.toMatch(/Private gallery pass|Gallery QR Payload Fixture|private issuer|Pin|Archive|Delete/u);
    }
    await expect.element(details).not.toBeInTheDocument();
    await expect.element(passes).toHaveAttribute("aria-selected", "true");
    expect(passes.element().closest("[data-alpha-wallet-sections]")).toBe(deck);
    expect(await state()).toMatchObject({ items: kept, selected: "", brightnessBoosted: false, nfc: "NfcIdle" });
    expect(world.wallet.operations).toEqual([]);
  }

  it('Closes the APK Wallet pass (spec/app/wallet/passes.md, "Story: Present a pass with scannable barcode, brightness boost, and NFC tap")', () => walletPassDetail(true), 30_000);
  it('Closes the Launcher Wallet pass (spec/app/wallet/passes.md, "Story: Present a pass with scannable barcode, brightness boost, and NFC tap")', () => walletPassDetail(false), 30_000);

  // spec/app/calendar/index.md, "The owner reads again whenever a source can be read"
  it('Retries a failed standalone Calendar day (spec/app/calendar/index.md, "Story: See my days")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true, signedIn: false, now: new Date(2026, 10, 25, 8).getTime() };
    world.inbox.google = undefined;
    world.calendar.granted = true;
    world.calendar.dayReadFails = true;
    const title = "Private Calendar Retry event";
    const begin = dayStart(civilDay(world.now)) + 9 * 3_600_000;
    world.calendar.phoneEvents.push({ id: "retry-day", calendarId: "local", title, begin, end: begin + 3_600_000, allDay: false, recurring: false });
    const activity = calendarProviderActivity(world);
    await openOver(fakeWorld(world), only("view:Calendar", "notice"), { world, surface: { mode: "app", view: "Calendar" } });
    const retry = page.getByRole("button", { name: "Retry", exact: true });
    const error = page.getByText("Couldn't load day", { exact: true });
    const day = page.getByRole("navigation", { name: "Week", exact: true }).getByRole("button", { name: "W 25", exact: true });
    const timeline = page.getByRole("region", { name: "Calendar timeline", exact: true });
    await expect.element(error).toBeVisible();
    await expect.element(retry).toBeEnabled();
    await expect.element(day).toHaveAttribute("aria-current", "date");
    const retained = timeline.element();
    const ownerOffer = suiteOffer();
    expect(ownerOffer).toMatchObject({ view: "calendar", layer: "calendar-day" });
    const offeredRetry = (offer = suiteOffer()) => offer?.controls.find(({ label }) => label === "Retry");
    const staleRetry = offeredRetry(ownerOffer);
    expect(staleRetry).toMatchObject({ role: "button", label: "Retry", id: expect.any(String) as unknown });
    expect(JSON.stringify(ownerOffer)).not.toContain(title);
    const before = activity();
    const started = before.eventReads.length;

    await retry.click();
    await expect.poll(() => world.calendar.eventReads.length).toBe(started + 1);
    await expect.element(error).toBeVisible();
    expect(suiteBridge()?.perform(staleRetry?.id ?? "")).toBe("refused");
    expect(world.calendar.eventReads).toHaveLength(started + 1);
    await expect.poll(() => offeredRetry()?.id).toBeDefined();
    const failingId = offeredRetry()?.id ?? "";
    expect(suiteBridge()?.perform(failingId)).toBe("pending");
    await expect.poll(() => suiteBridge()?.status(failingId), { timeout: 6_000 }).toBe("uncertain");
    await expect.element(error).toBeVisible();
    expect(world.calendar.eventReads).toHaveLength(started + 2);

    world.calendar.dayReadFails = false;
    await actThin("Retry");
    await expect.element(error).not.toBeInTheDocument();
    await expect.element(timeline.getByRole("button", { name: /^Private Calendar Retry event,/ })).toBeVisible();
    await expect.element(day).toHaveAttribute("aria-current", "date");
    expect(timeline.element()).toBe(retained);
    expect(offeredRetry()).toBeUndefined();
    expect(JSON.stringify(suiteOffer())).not.toContain(title);
    expect(activity()).toEqual({ ...before, eventReads: [...before.eventReads, "list", "list", "list"] });
  }, 30_000);

  // spec/app/calendar/index.md, "Story: Look at an event"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  // spec/app/shell/keyboard.md, "Story: Read everything at the text size I chose"
  it('Keeps Calendar header free of the Calendars sheet trigger and opens local events across text sizes (spec/app/calendar/index.md, "Story: Search my events and choose which calendars I see")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true, now: new Date(2026, 10, 25, 8).getTime() };
    world.calendar.granted = true;
    const today = civilDay(world.now);
    const begin = dayStart(today) + 9 * 3_600_000;
    const calendarId = "private-calendar-fixture";
    const title = "Private Calendar Event";
    world.calendar.phoneEvents.push(
      { id: "sources-event", calendarId, title, location: "Private room", begin, end: begin + 3_600_000, allDay: false, recurring: false },
      { id: "holiday", calendarId, title: "Private holiday", begin: utcStart(today), end: utcStart(today + 1), allDay: true, recurring: false },
    );
    world.calendar.events.push(agentEvent("Private Google", begin - 3_600_000, begin, { provider: "google" }));
    world.calendar.holdFeed = true;
    await openOver(fakeWorld(world), only("view:Calendar", "notice"), { world, surface: { mode: "app", view: "Calendar" } });
    const week = page.getByRole("navigation", { name: "Week", exact: true });
    await expect.element(week.getByRole("button", { name: "W 25", exact: true })).toHaveAttribute("aria-current", "date");
    await expect.element(page.getByRole("button", { name: "Calendars", exact: true })).not.toBeInTheDocument();
    await expect.element(page.getByRole("dialog", { name: "Calendars", exact: true })).not.toBeInTheDocument();
    await expect.element(page.getByRole("button", { name: "New event", exact: true })).toBeVisible();
    expect(suiteOffer()?.controls.some(({ label }) => label === "Calendars")).toBe(false);
    const events = () => suiteOffer()?.controls.filter(({ label }) => label.startsWith("Open event in position "));
    const checkPrivacy = () => {
      const seen = seeScreen(document);
      expect(JSON.stringify([suiteOffer(), seen?.text, seen?.controls.map(({ control }) => control)])).not.toMatch(/Private|private-calendar-fixture/u);
    };
    const local = page.getByRole("button", { name: /^Private Calendar Event,/ });
    try {
      await expect.poll(() => world.calendar.heldFeed.length).toBeGreaterThan(0);
      await expect.element(local).toBeVisible();
      await expect.element(page.getByRole("button", { name: "Private holiday, All day", exact: true })).toBeEnabled();
      expect(events()).toEqual([]);
      checkPrivacy();
    } finally {
      world.calendar.holdFeed = false;
      world.calendar.heldFeed.splice(0).forEach((release) => release());
    }
    await expect.element(page.getByRole("button", { name: /^Private Google,/ })).toBeVisible();
    local.element().scrollIntoView({ block: "center" });
    const second = "Open event in position 2";
    await expect.poll(events).toEqual([{ role: "button", label: second, id: expect.any(String) as unknown }]);
    checkPrivacy();
    const heading = page.getByRole("heading", { name: title, exact: true });
    await actThin(second);
    await expect.element(heading).toBeVisible();
    await actThin("Back to calendar");
    await expect.element(local).toBeVisible();
    local.element().scrollIntoView({ block: "center" });
    const previous = events()?.[0]?.id ?? "";
    expect(previous).not.toBe("");
    const originalSize = document.documentElement.style.fontSize;
    try {
      document.documentElement.style.fontSize = "24px";
      const agenda = page.getByRole("region", { name: "Calendar agenda", exact: true });
      await expect.element(agenda).toBeVisible();
      expect(suiteBridge()?.perform(previous)).toBe("refused");
      local.element().scrollIntoView({ block: "center" });
      const third = "Open event in position 3";
      await expect.poll(() => events()?.map(({ label }) => label)).toContain(third);
      expect(events()?.some(({ label }) => label === second)).toBe(false);
      checkPrivacy();
      await actThin(third);
      await expect.element(heading).toBeVisible();
      await actThin("Back to calendar");
      await expect.element(agenda).toBeVisible();
      agenda.element().scrollTop = 0;
      await actThin("Open event in position 1");
      await expect.element(page.getByRole("heading", { name: "Private holiday", exact: true })).toBeVisible();
      await actThin("Back to calendar");
    } finally {
      document.documentElement.style.fontSize = originalSize;
    }
    await expect.element(page.getByRole("region", { name: "Calendar timeline", exact: true })).toBeVisible();
    expect(world.calendar.writes).toEqual([]);
    expect(world.calendar.phoneSaves).toBe(0);
  }, 30_000);

  // spec/app/calendar/editor.md, "The owner restores the draft offered, read against the event as it now is, or discards it"; spec/app/calendar/editor.md, "Story: Write an event"
  // spec/app/calendar/index.md, "Story: Look at an event"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  // spec/app/calendar/index.md, "Opening an invitation over the days keeps the selected day and leaves the answer to the owner"
  // spec/app/calendar/index.md, "The owner reads again whenever a source can be read"; spec/app/calendar/index.md, "Choosing a layout closes the menu, and the agenda goes back to today"
  it('Works Calendars from the Launcher date chooser (spec/app/calendar/index.md, "Story: Search my events and choose which calendars I see")', async () => {
    await page.viewport(1280, 900);
    const world = { ...scene(), phone: true, image: true, now: new Date(2026, 10, 25, 8).getTime() };
    holdHomeRole(world);
    world.calendar.granted = true;
    world.ask.metadata = [];
    const begin = dayStart(civilDay(world.now) + 1) + 9 * 3_600_000;
    const calendarId = "private-launcher-calendar-fixture";
    const eventTitle = "Private Calendar Event";
    world.calendar.phoneEvents.push({ id: "launcher-sources-event", calendarId, title: eventTitle, begin, end: begin + 3_600_000, allDay: false, recurring: false });
    world.calendar.events.push(agentEvent("Earlier private appointment", begin - 3_600_000, begin),
      calendarInvitation("Private lunch", begin + 3 * 3_600_000));
    const review = textReview(world.notes.owner, "calendars-open", { type: "screen_press", label: "Calendars" });
    world.telephony.textReview = review;
    const { alpha } = await open(world, only("home", "assistant", "notice", "view:Calendar"));
    await coverLifted(alpha);
    await setAskFirst(alpha, false);
    await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Calendar" })));
    await expect.element(page.getByRole("button", { name: "Search events", exact: true })).toBeVisible();
    await page.getByRole("button", { name: "Choose date: November", exact: true }).click();
    const chooser = page.getByRole("dialog", { name: "Choose calendar date", exact: true });
    await expect.element(chooser.getByRole("button", { name: "Calendars", exact: true })).not.toBeInTheDocument();
    await chooser.getByRole("button", { name: "Close month", exact: true }).click();
    await expect.element(chooser).not.toBeInTheDocument();
    await page.getByRole("button", { name: "Open conversation", exact: true }).click();
    const request = async (id: string, label: string, value?: string) => {
      world.ask.nextReplyChunks = ["Opening the requested Calendar control."];
      world.ask.nextActions = proposeDirect(world, review, id, value === undefined ? { type: "screen_press", label } : { type: "screen_fill", label, value });
      await page.getByRole("textbox", { name: "Message Alpha", exact: true }).fill(value === undefined ? `Press ${label}` : `Fill ${label} with ${value}`);
      await page.getByRole("button", { name: "Send", exact: true }).click();
    };
    const ask = async (id: string, label: string, value?: string) => {
      const count = review.receipts.length;
      await request(id, label, value);
      await deviceReceipts(alpha, review).toHaveLength(count + 1);
      expect(review.receipts.at(-1)).toMatchObject({ outcome: "applied", operationId: id });
    };
    const invitation = "Open invitation in position 1";
    await ask("launcher-calendar-invite", invitation);
    expect(world.ask.metadata?.at(-1)).toHaveProperty("screen.controls", expect.arrayContaining([{ role: "button", label: invitation }]) as unknown);
    await expect.element(page.getByRole("heading", { name: "Private lunch", exact: true })).toBeVisible();
    await ask("launcher-calendar-invite-back", "Back to calendar");
    expect(JSON.stringify(world.ask.metadata?.slice(-2))).not.toMatch(/Private (lunch|host|venue)|host@alpha|Accept invite|Decline invite|Going|Maybe/u);
    await expect.element(page.getByRole("navigation", { name: "Week", exact: true }).getByRole("button", { name: "W 25", exact: true }))
      .toHaveAttribute("aria-current", "date");
    const openEvent = async (source: "search" | "schedule", position: number) => {
      const label = `Open event in position ${position}`;
      await ask(`launcher-calendar-${source}-event`, label);
      const metadata = world.ask.metadata?.at(-1);
      expect(metadata).toHaveProperty("screen.controls", expect.arrayContaining([{ role: "button", label }]) as unknown);
      expect(JSON.stringify(metadata)).not.toMatch(/Private Calendar Event|Earlier private appointment|private-launcher-calendar-fixture|CALENDAR EVENT/u);
      await expect.element(page.getByRole("heading", { name: eventTitle, exact: true })).toBeVisible();
      await ask(`launcher-calendar-${source}-back`, "Back to calendar");
      expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toContain(eventTitle);
    };
    await ask("launcher-calendar-search", "Search events");
    await ask("launcher-calendar-query", "Search events", "CALENDAR EVENT");
    await expect.element(page.getByRole("searchbox", { name: "Search events", exact: true })).toHaveValue("CALENDAR EVENT");
    const results = page.getByRole("region", { name: "Search results", exact: true });
    await expect.element(results.getByRole("button", { name: /Private Calendar Event/ })).toBeVisible();
    await expect.element(results.getByRole("button", { name: /Earlier private appointment/ })).not.toBeInTheDocument();
    await openEvent("search", 1);
    await expect.element(page.getByRole("navigation", { name: "Week", exact: true }).getByRole("button", { name: "W 25", exact: true }))
      .toHaveAttribute("aria-current", "date");
    const choose = async (layout: "Schedule" | "Day") => {
      await openAfterAskSheet(alpha, page.getByRole("button", { name: "Choose date: November", exact: true }));
      await chooser.getByRole("button", { name: layout, exact: true }).click();
      await page.getByRole("button", { name: "Open conversation", exact: true }).click();
    };
    await choose("Schedule");
    const schedule = page.getByRole("region", { name: "Schedule", exact: true });
    await expect.element(schedule.getByRole("button", { name: /Earlier private appointment/ })).toBeVisible();
    await openEvent("schedule", 2);
    await expect.element(schedule.getByRole("button", { name: /Private Calendar Event/ })).toBeVisible();
    await choose("Day");
    await page.viewport(390, 844);
    await expect.element(page.getByRole("button", { name: "Calendars", exact: true })).not.toBeInTheDocument();
    await expect.element(page.getByRole("button", { name: "Schedule view", exact: true })).toBeEnabled();
    await ask("launcher-phone-schedule", "Schedule view");
    await expect.element(schedule).toBeVisible();
    await ask("launcher-phone-day", "Day view");
    await expect.element(page.getByRole("navigation", { name: "Week", exact: true })).toBeVisible();
    const date = page.getByRole("button", { name: "Choose date: November", exact: true });
    const conversation = chooser.getByRole("button", { name: "Open conversation", exact: true });
    await openAfterAskSheet(alpha, date);
    const search = { type: "screen_press", label: "Search events" } as const;
    const visit = () => screenVisit(screenShown("calendar", 1, false, true, false), "Press Search events");
    await expect.poll(() => screenRunNow(search, false, visit())).toBe("ControlRunsNow");
    const november = visit();
    const month = chooser.getByRole("combobox", { name: "Calendar month", exact: true });
    await chooser.getByRole("button", { name: "Next month", exact: true }).click();
    await expect.element(month).toHaveValue("11");
    expect(screenRunNow(search, false, november)).toBe("ControlNotRun");
    await chooser.getByRole("button", { name: "Previous month", exact: true }).click();
    await expect.element(month).toHaveValue("10");
    expect(screenRunNow(search, false, november)).toBe("ControlNotRun");
    expect(screenRunNow(search, false, visit())).toBe("ControlRunsNow");

    await conversation.click();
    world.calendar.dayReadFails = true;
    await request("launcher-calendar-failed-refresh", "Refresh calendar");
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "launcher-calendar-failed-refresh", outcome: "unknown" }));
    const readError = page.getByText("Couldn't load day", { exact: true });
    await expect.element(readError).toBeVisible();
    world.calendar.dayReadFails = false;
    await openAfterAskSheet(alpha, date);
    await conversation.click();
    const count = review.receipts.length;
    world.calendar.holdFeed = true;
    try {
      await request("launcher-calendar-refresh", "Refresh calendar");
      await expect.poll(async () => {
        await later(alpha, 150);
        return world.calendar.heldFeed.length;
      }).toBeGreaterThan(0);
      await later(alpha, 450);
      expect(review.receipts).toHaveLength(count);
    } finally {
      world.calendar.holdFeed = false;
      world.calendar.heldFeed.splice(0).forEach((release) => release());
    }
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "launcher-calendar-refresh", outcome: "applied" }));
    await expect.element(readError).not.toBeInTheDocument();
    expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toMatch(/Private Calendar Event|private-launcher-calendar-fixture|Private lunch/u);
    const hour = "New event at 11 AM";
    const timeline = page.getByRole("region", { name: "Calendar timeline", exact: true });
    const freeHour = timeline.getByRole("button", { name: hour, exact: true });
    const slot = { type: "screen_press", label: hour } as const;
    const currentHour = () => screenVisit(screenShown("calendar", 1, false, true, false), `Press ${hour}`);
    const port = timeline.element();
    port.scrollTop = 0;
    await expect.poll(() => screenRunNow(slot, false, currentHour())).toBe("ControlRunsNow");
    const wednesday = currentHour();
    port.scrollTop = port.scrollHeight;
    expect(freeHour.element().getBoundingClientRect().top).toBeLessThan(port.getBoundingClientRect().top);
    expect(screenRunNow(slot, false, wednesday)).toBe("ControlNotRun");
    port.scrollTop = 0;
    await expect.poll(() => screenRunNow(slot, false, wednesday)).toBe("ControlRunsNow");
    await openAfterAskSheet(alpha, page.getByRole("navigation", { name: "Week", exact: true }).getByRole("button", { name: "T 26", exact: true }));
    const event = timeline.getByRole("button", { name: /Private Calendar Event/ });
    await expect.element(event).toBeVisible();
    event.element().scrollIntoView({ block: "center", behavior: "instant" });
    await expect.poll(() => seeScreen(document)?.controls.some(({ control }) => control.label === "Open event in position 2")).toBe(true);
    expect(seeScreen(document)?.controls.some(({ control }) => control.label === "New event at 9 AM")).toBe(false);
    freeHour.element().scrollIntoView({ block: "center", behavior: "instant" });
    await expect.poll(() => screenRunNow(slot, false, currentHour())).toBe("ControlRunsNow");
    expect(screenRunNow(slot, false, wednesday)).toBe("ControlNotRun");
    await page.getByRole("button", { name: "Open conversation", exact: true }).click();
    await ask("launcher-calendar-hour", hour);
    await expect.element(page.getByLabelText("Calendar date", { exact: true })).toHaveValue("2026-11-26");
    await expect.element(page.getByLabelText("Start time", { exact: true })).toHaveValue("11:00");
    await expect.element(page.getByLabelText("End time", { exact: true })).toHaveValue("12:00");
    await ask("launcher-calendar-hour-back", "Back to calendar");
    await page.getByRole("region", { name: "Ask Alpha", exact: true }).getByRole("button", { name: "Minimize chat", exact: true }).click();
    await page.getByRole("button", { name: "New event", exact: true }).click();
    const title = page.getByRole("textbox", { name: "Title", exact: true });
    await title.fill("Held launcher event");
    await page.getByRole("button", { name: "Back to calendar", exact: true }).click();
    await expect.element(page.getByRole("button", { name: "Resume event draft", exact: true })).not.toBeInTheDocument();
    await page.getByRole("button", { name: "New event", exact: true }).click();
    await expect.element(title).toHaveValue("");
    await page.getByRole("button", { name: "Back to calendar", exact: true }).click();
    expect([world.calendar.phoneSaves, world.calendar.handedOff, world.calendar.approvals]).toEqual([0, 0, []]);
    expect(world.calendar.writes).toEqual([]);
  }, 30_000);

  // spec/app/calendar/index.md, "Picking a day in the week strip or the month dialog shows that day's timeline"; spec/app/calendar/index.md, "Today comes back to today"; spec/app/calendar/index.md, "Opening a reminder shows that reminder by itself until I go back"; spec/app/calendar/index.md, "Choosing a layout closes the menu, and the agenda goes back to today"
  // spec/app/calendar/index.md, "The owner reads again whenever a source can be read"; spec/app/calendar/index.md, "Search and the Calendars sheet open over the days, never over an open event"
  it('Chooses a suite Calendar date (spec/app/calendar/index.md, "Story: See my days")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true, now: new Date(2026, 10, 25, 8).getTime() };
    world.calendar.granted = true;
    const begins = dayStart(civilDay(new Date(2026, 11, 8, 8).getTime())) + 9 * 3_600_000;
    const todayBegins = dayStart(civilDay(world.now)) + 9 * 3_600_000;
    world.calendar.phoneEvents.push({ id: "date-proof", calendarId: "local", title: "December date fixture", begin: begins, end: begins + 3_600_000, allDay: false, recurring: false });
    world.calendar.phoneEvents.push({ id: "today-proof", calendarId: "local", title: "Private event on today's date", begin: todayBegins, end: todayBegins + 3_600_000, allDay: false, recurring: false });
    const reminder = {
      id: "date-reminder", listId: "default", title: "Private dated task", notes: "Private task note",
      dueDate: "2026-12-08", dueMinute: 630, alertMinutes: null, recurrence: "none", priority: "none", flagged: false, subtasks: [],
      completed: true, completedAtMs: world.now, snoozedUntilMs: null, notifiedAtMs: null, agentTaskId: null,
      revision: 1, createdAtMs: world.now, updatedAtMs: world.now,
    } as const;
    const anotherReminder = { ...reminder, id: "other-reminder", title: "Second private dated task", notes: "Other task note", dueMinute: 660, completed: false, completedAtMs: null };
    world.reminders.items.push(reminder, anotherReminder);
    const reminderWrites: string[] = [];
    const { agent } = services(world);
    await openOver(fakeWorld(world, { agent: (request) => {
      const path = new URL(request.url).pathname;
      if (path.startsWith("/api/alpha/reminders/") && request.method !== "GET") reminderWrites.push(`${request.method} ${path}`);
      return agent(request);
    } }), only("view:Calendar", "notice"), { world, surface: { mode: "app", view: "Calendar" } });
    await expect.element(page.getByRole("button", { name: "Choose date: November", exact: true })).toBeEnabled();
    await actThin("Choose date: November");
    const chooser = page.getByRole("dialog", { name: "Choose calendar date", exact: true });
    await expect.element(chooser).toBeVisible();
    expect(suiteOffer()?.layer).toBe("calendar-date");
    const month = chooser.getByRole("combobox", { name: "Calendar month", exact: true });
    const year = chooser.getByRole("combobox", { name: "Calendar year", exact: true });
    const next = chooser.getByRole("button", { name: "Next month", exact: true });
    await expect.element(next).toBeEnabled();
    expect(suiteOffer()?.controls.find(({ label }) => label === "Next month"))
      .toMatchObject({ role: "button", label: "Next month", id: expect.any(String) as unknown });
    await actThin("Next month");
    await expect.element(month).toHaveValue("11");
    await expect.element(year).toHaveValue("2026");
    await actThin("Next month");
    await expect.element(month).toHaveValue("0");
    await expect.element(year).toHaveValue("2027");
    await expect.element(chooser.getByRole("button", { name: "Friday January 15", exact: true })).toBeVisible();
    await actThin("Previous month");
    await expect.element(month).toHaveValue("11");
    await expect.element(year).toHaveValue("2026");
    const staleNext = suiteOffer()?.controls.find(({ label }) => label === "Next month")?.id ?? "";
    expect(staleNext).not.toBe("");
    await chooser.getByRole("button", { name: "Previous month", exact: true }).click();
    await expect.element(month).toHaveValue("10");
    expect(suiteBridge()?.perform(staleNext)).toBe("refused");
    await chooser.getByRole("button", { name: "Close month", exact: true }).click();
    await expect.element(chooser).not.toBeInTheDocument();
    await actThin("Choose date: November");
    await expect.element(chooser.getByRole("button", { name: "Wednesday November 25", exact: true })).toHaveAttribute("aria-current", "date");
    expect([world.calendar.phoneSaves, world.calendar.writes]).toEqual([0, []]);

    const monthId = suiteOffer()?.controls.find(({ label }) => label === "Calendar month")?.id ?? "";
    expect(monthId).not.toBe("");
    expect(suiteBridge()?.perform(monthId, "1")).toBe("refused");
    await expect.element(month).toHaveValue("10");
    await actThin("Calendar year", "2027");
    await expect.element(year).toHaveValue("2027");
    await actThin("Calendar year", "2026");
    await actThin("Calendar month", "December");
    await expect.element(month).toHaveValue("11");
    await actThin("Tuesday December 8");
    await expect.element(chooser).not.toBeInTheDocument();
    await expect.element(page.getByRole("button", { name: /^December date fixture,/ })).toBeVisible();
    const week = page.getByRole("navigation", { name: "Week", exact: true });
    const firstReminder = page.getByRole("button", { name: /^Private dated task,/ });
    const reminderHeading = page.getByRole("heading", { name: reminder.title, exact: true });
    const backToDay = page.getByRole("button", { name: "Back to calendar", exact: true });
    await firstReminder.click();
    await expect.element(reminderHeading).toBeVisible();
    await expect.element(backToDay).toBeEnabled();
    const reminderOffer = suiteOffer();
    expect(reminderOffer).toMatchObject({ layer: "calendar-reminder-detail", controls: [{ role: "button", label: "Back to calendar", id: expect.any(String) as unknown }] });
    for (const privateValue of [reminder.title, reminder.notes, anotherReminder.title, "Reopen reminder", "Edit event", "Delete event"]) {
      expect(JSON.stringify(reminderOffer)).not.toContain(privateValue);
    }
    const beforeReview = reminderOffer?.controls[0]?.id ?? "";
    await page.getByRole("button", { name: "Reopen reminder", exact: true }).click();
    const reopen = page.getByRole("dialog", { name: "Reopen?", exact: true });
    await expect.element(reopen).toBeVisible();
    expect(suiteBridge()?.perform(beforeReview)).toBe("refused");
    expect(suiteOffer()).toBeUndefined();
    await reopen.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(reopen).not.toBeInTheDocument();
    const beforeOtherReminder = suiteOffer()?.controls.find(({ label }) => label === "Back to calendar")?.id ?? "";
    expect(beforeOtherReminder).not.toBe("");
    await backToDay.click();
    await page.getByRole("button", { name: /^Second private dated task,/ }).click();
    await expect.element(page.getByRole("heading", { name: anotherReminder.title, exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(beforeOtherReminder)).toBe("refused");
    await actThin("Back to calendar");
    await expect.element(week.getByRole("button", { name: "T 8", exact: true })).toHaveAttribute("aria-current", "date");
    expect(suiteOffer()?.layer).toBe("calendar-day");
    expect([world.reminders.items, reminderWrites]).toEqual([[reminder, anotherReminder], []]);

    const today = page.getByRole("button", { name: "Today", exact: true });
    await expect.element(today).toBeEnabled();
    const returned = suiteOffer();
    const oldToday = returned?.controls.find(({ label }) => label === "Today");
    expect(oldToday).toMatchObject({ role: "button", label: "Today", id: expect.any(String) as unknown });
    expect(JSON.stringify(returned)).not.toContain("December date fixture");
    await week.getByRole("button", { name: "W 9", exact: true }).click();
    await expect.element(week.getByRole("button", { name: "W 9", exact: true })).toHaveAttribute("aria-current", "date");
    expect(suiteBridge()?.perform(oldToday?.id ?? "")).toBe("refused");
    await actThin("Today");
    await expect.element(week.getByRole("button", { name: "W 25", exact: true })).toHaveAttribute("aria-current", "date");
    await expect.element(page.getByRole("button", { name: /^Private event on today's date,/ })).toBeVisible();
    await expect.element(today).not.toBeInTheDocument();
    expect(JSON.stringify(suiteOffer())).not.toContain("Private event on today's date");

    await actThin("Thursday, November 26, 2026");
    await actThin("Schedule view");
    const scheduleView = page.getByRole("region", { name: "Schedule", exact: true });
    await expect.element(scheduleView).toBeVisible();
    await expect.element(scheduleView.getByRole("heading", { name: "Today · Wednesday, November 25", exact: true })).toBeVisible();
    expect(JSON.stringify(suiteOffer())).not.toContain("Private event on today's date");
    await actThin("Day view");
    await expect.element(week.getByRole("button", { name: "W 25", exact: true })).toHaveAttribute("aria-current", "date");

    await actThin("Thursday, November 26, 2026");
    await actThin("Choose date: November");
    const oldSearch = suiteOffer()?.controls.find(({ label }) => label === "Search events")?.id ?? "";
    expect(oldSearch).not.toBe("");
    await next.click();
    await expect.element(month).toHaveValue("11");
    expect(suiteBridge()?.perform(oldSearch)).toBe("refused");
    await actThin("Today");
    await expect.element(chooser).not.toBeInTheDocument();
    await expect.element(week.getByRole("button", { name: "W 25", exact: true })).toHaveAttribute("aria-current", "date");
    await expect.element(page.getByRole("button", { name: /^Private event on today's date,/ })).toBeVisible();

    await actThin("Choose date: November");
    const readsBeforeRefresh = [...world.calendar.eventReads];
    world.calendar.dayReadFails = true;
    const failedRefresh = suiteOffer()?.controls.find(({ label }) => label === "Refresh calendar")?.id ?? "";
    expect(suiteBridge()?.perform(failedRefresh)).toBe("pending");
    const readError = page.getByText("Couldn't load day", { exact: true });
    await expect.element(readError).toBeVisible();
    expect(suiteBridge()?.status(failedRefresh)).not.toBe("applied");
    world.calendar.dayReadFails = false;
    await actThin("Choose date: November");
    await actThin("Refresh calendar");
    expect(world.calendar.eventReads).toEqual([...readsBeforeRefresh, "list", "list"]);
    await expect.element(readError).not.toBeInTheDocument();
    await expect.element(page.getByRole("button", { name: /^Private event on today's date,/ })).toBeVisible();
    expect(JSON.stringify(suiteOffer())).not.toContain("Private event on today's date");
    await actThin("Choose date: November");
    await actThin("Search events");
    await fillThin({ label: "Search events", value: "zzzz", layer: "calendar-search", role: "searchbox" });
    await expect.element(page.getByText("No matching events", { exact: true })).toBeVisible();
    await actThin("Close search");
    await expect.element(week.getByRole("button", { name: "W 25", exact: true })).toHaveAttribute("aria-current", "date");

    await actThin("Choose date: November");
    await actThin("Next month");
    await actThin("Monday December 28");
    const weekOffer = suiteOffer();
    const tuesday = "Tuesday, December 29, 2026";
    const thursday = "Thursday, December 31, 2026";
    const friday = "Friday, January 1, 2027";
    const issuedDays = weekOffer?.controls.filter(({ label }) => [tuesday, thursday, friday].includes(label));
    expect(issuedDays).toEqual([tuesday, thursday, friday].map((label) => ({ role: "button", label, id: expect.any(String) as unknown })));
    expect(weekOffer?.controls.find(({ label }) => label === "Monday, December 28, 2026")).toBeUndefined();
    expect(new Set(issuedDays?.map(({ id }) => id)).size).toBe(3);
    await actThin(thursday);
    await expect.element(week.getByRole("button", { name: "T 31", exact: true })).toHaveAttribute("aria-current", "date");
    await actThin(friday);
    await expect.element(week.getByRole("button", { name: "F 1", exact: true })).toHaveAttribute("aria-current", "date");

    const staleWeekDay = suiteOffer()?.controls.find(({ label }) => label === tuesday)?.id ?? "";
    expect(staleWeekDay).not.toBe("");
    await page.getByRole("button", { name: "Choose date: January 2027", exact: true }).click();
    await chooser.getByRole("button", { name: "Friday January 8", exact: true }).click();
    await expect.element(week.getByRole("button", { name: "F 8", exact: true })).toHaveAttribute("aria-current", "date");
    expect(suiteBridge()?.perform(staleWeekDay)).toBe("refused");
    await actThin("Thursday, January 7, 2027");
    await expect.element(week.getByRole("button", { name: "T 7", exact: true })).toHaveAttribute("aria-current", "date");

    await page.viewport(1280, 800);
    await expect.element(page.getByRole("button", { name: "Search events", exact: true })).toBeEnabled();
    const january = page.getByRole("button", { name: "Choose date: January 2027", exact: true });
    const calendarView = chooser.getByRole("group", { name: "Calendar view", exact: true });
    const scheduleChoice = calendarView.getByRole("button", { name: "Schedule", exact: true });
    const dayChoice = calendarView.getByRole("button", { name: "Day", exact: true });
    const retainedCalendar = week.element().closest("[data-alpha-calendar-root]");
    await january.click();
    await expect.element(dayChoice).toHaveAttribute("aria-pressed", "true");
    await expect.element(scheduleChoice).toBeEnabled();
    expect(suiteOffer()?.controls.some(({ label }) => label === "Calendars")).toBe(false);
    const scheduleOffer = suiteOffer();
    const scheduleControl = scheduleOffer?.controls.find(({ label }) => label === "Schedule");
    expect(scheduleControl).toMatchObject({ role: "toggle", label: "Schedule", id: expect.any(String) as unknown });
    expect(scheduleOffer?.controls.some(({ label }) => label === "Day")).toBe(false);
    await chooser.getByRole("button", { name: "Close month", exact: true }).click();
    await january.click();
    expect(suiteBridge()?.perform(scheduleControl?.id ?? "")).toBe("refused");
    await actThin("Schedule");
    await expect.element(scheduleView).toBeVisible();
    await expect.element(scheduleView.getByRole("heading", { name: "Today · Wednesday, November 25", exact: true })).toBeVisible();
    await expect.element(scheduleView.getByRole("button", { name: /Private event on today's date$/ })).toBeVisible();
    expect(scheduleView.element().closest("[data-alpha-calendar-root]")).toBe(retainedCalendar);
    expect(JSON.stringify(suiteOffer())).not.toContain("Private event on today's date");
    const opened = await actThin("Open event in position 1");
    await expect.element(page.getByRole("heading", { name: "Private event on today's date", exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(opened)).toBe("refused");
    expect(suiteOffer()?.layer).toBe("calendar-event-detail");
    await actThin("Back to calendar");
    await expect.element(scheduleView).toBeVisible();
    const previousSchedule = suiteOffer()?.controls.find(({ label }) => label === "Open event in position 1")?.id ?? "";
    expect(previousSchedule).not.toBe("");
    await page.getByRole("button", { name: "Choose date: November", exact: true }).click();
    await expect.element(scheduleChoice).toHaveAttribute("aria-pressed", "true");
    expect(suiteBridge()?.perform(previousSchedule)).toBe("refused");
    expect(suiteOffer()?.controls.some(({ label }) => label === "Schedule")).toBe(false);
    await actThin("Day");
    await expect.element(scheduleView).not.toBeInTheDocument();
    await expect.element(week.getByRole("button", { name: "W 25", exact: true })).toHaveAttribute("aria-current", "date");
    expect(week.element().closest("[data-alpha-calendar-root]")).toBe(retainedCalendar);
    expect(world.calendar.phoneEvents.map(({ id }) => id)).toEqual(["date-proof", "today-proof"]);
    expect([world.calendar.phoneSaves, world.calendar.writes]).toEqual([0, []]);
  }, 30_000);

  async function setupCalendarScene() {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true, now: new Date(2026, 10, 25, 8).getTime() };
    const activity = calendarProviderActivity(world);
    world.calendar.granted = true;
    return { world, activity };
  }

  it('Clears a Calendar draft on Back to calendar and never offers a Resume pill across restarts (spec/app/calendar/editor.md, "Story: Keep my draft through a restart")', async () => {
    const { world } = await setupCalendarScene();
    const launch = () => openOver(fakeWorld(world), only("view:Calendar", "notice"), { world, surface: { mode: "app", view: "Calendar" } });
    const first = await launch();
    const heldTitle = "Before the upgrade";
    await actThin("New event");
    await actThin("Title", heldTitle);
    await actThin("Back to calendar");
    const resume = page.getByRole("button", { name: "Resume event draft", exact: true });
    await expect.element(resume).not.toBeInTheDocument();
    expect(Object.keys(localStorage).filter((key) => key.startsWith("alpha.calendar.form."))).toEqual([]);
    await first.close();

    await launch();
    await expect.poll(suiteOffer).toMatchObject({ view: "calendar", layer: "calendar-day" });
    await expect.poll(() => suiteOffer()?.controls.some(({ label }) => label === "New event")).toBe(true);
    await expect.element(resume).not.toBeInTheDocument();
    expect(suiteOffer()?.controls.some(({ label }) => label === "Resume event draft")).toBe(false);
    await actThin("New event");
    await expect.element(page.getByRole("textbox", { name: "Title", exact: true })).toHaveValue("");
    await actThin("Back to calendar");
    expect([world.calendar.phoneSaves, world.calendar.handedOff, world.calendar.approvals, world.calendar.writes]).toEqual([0, 0, [], []]);
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Keeps a Calendar reminder draft when Alpha cancels discard (spec/app/calendar/editor.md, "Story: Keep my draft through a restart"; spec/app/calendar/editor.md, "Story: Write an event")', async () => {
    const { world: scene } = await setupCalendarScene();
    const world = { ...scene, signedIn: false };
    const { agent } = services(world);
    const writes: string[] = [];
    await openOver(fakeWorld(world, { agent: (request) => {
      if (new URL(request.url).pathname.startsWith("/api/alpha/reminders/") && request.method !== "GET") writes.push(request.method);
      return agent(request);
    } }), only("view:Calendar", "notice"), { world, surface: { mode: "app", view: "Calendar" } });
    await actThin("New event");
    const draft = page.getByRole("group", { name: "Calendar draft", exact: true });
    await draft.getByRole("button", { name: "Reminders", exact: true }).click();
    const fields = [
      { label: "Title", value: "Private Calendar reminder draft" },
      { label: "Calendar date", value: "2026-11-26", invalid: "2026-02-30" },
      { label: "Reminder time", value: "15:45", invalid: "24:60" },
      { label: "Notes", value: "Bring the blue notebook" },
    ];
    await draft.getByRole("textbox", { name: "Title", exact: true }).fill("Owner draft");
    for (const { label, value, invalid } of fields) {
      const field = draft.getByLabelText(label, { exact: true });
      field.element().scrollIntoView({ block: "nearest", behavior: "instant" });
      await actThin(label, value);
      if (invalid) {
        const id = suiteOffer()?.controls.find((control) => control.label === label)?.id ?? "";
        expect(id).not.toBe("");
        expect(suiteBridge()?.perform(id, invalid)).toBe("refused");
      }
      await expect.element(field).toHaveValue(value);
    }
    await page.viewport(390, 1080);
    const discard = draft.getByRole("button", { name: "Discard calendar draft", exact: true });
    const dialog = page.getByRole("alertdialog", { name: "Discard calendar draft?", exact: true });
    await expect.element(discard).toBeEnabled();
    const sameDraft = draft.element();
    const controls = fields.map(({ label }) => ({ role: "field", label, id: expect.any(String) as unknown }));
    const before = suiteOffer();
    expect(before).toMatchObject({ view: "calendar", layer: "calendar-new-reminder" });
    expect(before?.controls).toEqual(controls);
    const staleTitle = before?.controls.find(({ label }) => label === "Title")?.id ?? "";
    expect(staleTitle).not.toBe("");
    await discard.click();
    const cancel = dialog.getByRole("button", { name: "Cancel", exact: true });
    await expect.element(cancel).toBeEnabled();
    expect(suiteBridge()?.perform(staleTitle, "Stale replacement")).toBe("refused");
    const offer = suiteOffer();
    expect(offer).toMatchObject({ view: "calendar", layer: "calendar-reminder-discard", controls: [
      { role: "button", label: "Cancel", id: expect.any(String) as unknown },
    ] });
    for (const { value } of fields) expect(JSON.stringify(offer)).not.toContain(value);
    const stale = offer?.controls[0]?.id ?? "";
    expect(stale).not.toBe("");
    await cancel.click();
    await expect.element(dialog).not.toBeInTheDocument();
    await discard.click();
    await expect.element(cancel).toBeVisible();
    expect(suiteBridge()?.perform(stale)).toBe("refused");
    await actThin("Cancel");
    await expect.element(dialog).not.toBeInTheDocument();
    expect(draft.element()).toBe(sameDraft);
    const restored = suiteBridge()?.read();
    expect(restored?.offer).toMatchObject({ view: "calendar", layer: "calendar-new-reminder" });
    expect(restored?.offer?.controls).toEqual(controls);
    expect(restored?.reviewOffer).toBeUndefined();
    const oldIds = new Set(before?.controls.map(({ id }) => id));
    expect(restored?.offer?.controls.some(({ id }) => oldIds.has(id))).toBe(false);
    for (const { label, value } of fields) {
      await expect.element(draft.getByLabelText(label, { exact: true })).toHaveValue(value);
      expect(JSON.stringify(restored)).not.toContain(value);
    }
    expect([world.reminders.items, writes, world.calendar.phoneSaves, world.calendar.writes]).toEqual([[], [], 0, []]);
  }, 30_000);

  it('Fills a new event in the packaged Calendar view (spec/app/calendar/editor.md, "Story: Write an event")', async () => {
    const { world, activity } = await setupCalendarScene();
    await openOver(fakeWorld(world), only("view:Calendar", "notice"), { world, surface: { mode: "app", view: "Calendar" } });
    const opener = page.getByRole("button", { name: "New event", exact: true });
    await expect.element(opener).toBeEnabled();
    expect(suiteOffer()).toMatchObject({ view: "calendar", layer: "calendar-day" });
    await actThin("New event");

    const draft = page.getByRole("group", { name: "Calendar draft", exact: true });
    const title = draft.getByRole("textbox", { name: "Title", exact: true });
    await expect.element(title).toBeVisible();
    expect(suiteOffer()).toMatchObject({ view: "calendar", layer: "calendar-new-event" });
    await actThin("Title", "Private calendar fixture");
    await expect.element(title).toHaveValue("Private calendar fixture");
    await actThin("Calendar date", "2026-11-26");
    await expect.element(draft.getByLabelText("Calendar date", { exact: true })).toHaveValue("2026-11-26");
    const startTime = draft.getByLabelText("Start time", { exact: true });
    const endTime = draft.getByLabelText("End time", { exact: true });
    const earlier = draft.getByRole("button", { name: "Start earlier", exact: true });
    const later = draft.getByRole("button", { name: "Start later", exact: true });
    const endEarlier = draft.getByRole("button", { name: "End earlier", exact: true });
    const endLater = draft.getByRole("button", { name: "End later", exact: true });
    await actThin("Start time", "10:30");
    await expect.element(startTime).toHaveValue("10:30");
    await expect.element(endTime).toHaveValue("11:30");
    const beforeTime = activity();
    const friday = draft.getByRole("button", { name: "Fri 27", exact: true });
    const details = draft.getByRole("region", { name: "Event details", exact: true }).element();
    const originalTop = details.scrollTop;
    await page.viewport(390, 440);
    friday.element().scrollIntoView({ block: "center", inline: "nearest", behavior: "instant" });
    const clipped = suiteOffer()?.controls.find(({ label }) => label === "Fri 27")?.id ?? "";
    expect(clipped).not.toBe("");
    const selected = draft.getByRole("button", { name: "Thu 26", exact: true }).element();
    expect(seeScreen(document)?.controls.some(({ element }) => element === selected)).toBe(true);
    details.scrollTop += Math.ceil(friday.element().getBoundingClientRect().top - details.getBoundingClientRect().top + 4);
    const top = friday.element().getBoundingClientRect().top;
    expect(top).toBeGreaterThan(0);
    expect(top).toBeLessThan(details.getBoundingClientRect().top);
    expect(suiteBridge()?.perform(clipped)).toBe("refused");
    expect(suiteOffer()?.controls.map(({ label }) => label)).not.toContain("Fri 27");
    expect(seeScreen(document)?.controls.some(({ element }) => element === selected)).toBe(false);
    await page.viewport(390, 844);
    details.scrollTop = originalTop;
    friday.element().scrollIntoView({ block: "center", inline: "nearest", behavior: "instant" });
    const away = suiteOffer()?.controls.find(({ label }) => label === "Fri 27")?.id ?? "";
    expect(away).not.toBe("");
    draft.getByRole("button", { name: "Wed 9", exact: true }).element().scrollIntoView({ inline: "center", block: "nearest" });
    expect(suiteBridge()?.perform(away)).toBe("refused");
    const scrolled = suiteOffer()?.controls.map(({ label }) => label);
    expect(scrolled).toContain("Wed 9");
    expect(scrolled).not.toContain("Fri 27");
    draft.getByRole("button", { name: "Today 25", exact: true }).element().scrollIntoView({ inline: "start", block: "nearest" });
    const choices = suiteOffer();
    expect(choices?.controls).toContainEqual({ role: "toggle", label: "Fri 27", id: expect.any(String) as unknown });
    expect(JSON.stringify(choices)).not.toMatch(/Thu 26|2026-11|10:30|11:30|Private calendar fixture/);
    const staleDay = choices?.controls.find(({ label }) => label === "Fri 27")?.id ?? "";
    await friday.click();
    const starts = draft.getByLabelText("Calendar date", { exact: true });
    const ends = draft.getByLabelText("End date", { exact: true });
    await expect.element(starts).toHaveValue("2026-11-27");
    expect(suiteBridge()?.perform(staleDay)).toBe("refused");
    draft.getByRole("button", { name: "Thu 26", exact: true }).element().scrollIntoView({ inline: "center", block: "nearest", behavior: "instant" });
    await actThin("Thu 26");
    await expect.element(starts).toHaveValue("2026-11-26");
    await expect.element(ends).toHaveValue("2026-11-26");
    await expect.element(startTime).toHaveValue("10:30");
    await expect.element(endTime).toHaveValue("11:30");
    await later.click();
    await expect.element(startTime).toHaveValue("10:45");
    await expect.element(endTime).toHaveValue("11:45");
    await actThin("Start earlier");
    await expect.element(startTime).toHaveValue("10:30");
    await expect.element(endTime).toHaveValue("11:30");
    await actThin("Start later");
    await expect.element(startTime).toHaveValue("10:45");
    await expect.element(endTime).toHaveValue("11:45");
    const timingOffer = suiteOffer();
    const staleTime = timingOffer?.controls.find(({ label }) => label === "Start later")?.id ?? "";
    expect(staleTime).not.toBe("");
    expect(JSON.stringify(timingOffer)).not.toMatch(/10:45|11:45|2026-11-26/);
    await earlier.click();
    expect(suiteBridge()?.perform(staleTime)).toBe("refused");
    await expect.element(startTime).toHaveValue("10:30");
    await actThin("Start time", "23:54");
    await actThin("Start later");
    await expect.element(startTime).toHaveValue("23:59");
    await expect.element(endTime).toHaveValue("00:59");
    await expect.element(draft.getByLabelText("End date", { exact: true })).toHaveValue("2026-11-27");
    await expect.element(later).toBeDisabled();
    expect(suiteOffer()?.controls.some(({ label }) => label === "Start later")).toBe(false);
    await actThin("End time", "00:00");
    await expect.element(endEarlier).toBeDisabled();
    expect(suiteOffer()?.controls.some(({ label }) => label === "End earlier")).toBe(false);
    await endLater.click();
    await expect.element(endTime).toHaveValue("00:15");
    await actThin("End earlier");
    await expect.element(startTime).toHaveValue("23:59");
    await expect.element(endTime).toHaveValue("00:00");
    await actThin("End later");
    await expect.element(endTime).toHaveValue("00:15");
    await actThin("End earlier");
    await expect.element(endEarlier).toBeDisabled();
    await expect.element(draft.getByLabelText("End date", { exact: true })).toHaveValue("2026-11-27");
    await actThin("Start time", "10:30");
    await actThin("Start later");
    expect(activity()).toEqual(beforeTime);
    expect(JSON.stringify(suiteOffer())).not.toContain("Private calendar fixture");
    const agentCalendar = draft.getByRole("button", { name: "Eliza Calendar", exact: true });
    const phoneCalendar = draft.getByRole("button", { name: "This phone's calendar", exact: true });
    const videoLink = draft.getByRole("switch", { name: "Video link", exact: true });
    await expect.element(agentCalendar).toHaveAttribute("aria-pressed", "true");
    await expect.element(videoLink).not.toBeInTheDocument();
    expect(suiteOffer()?.controls.find(({ label }) => label === "Video link")).toBeUndefined();
    phoneCalendar.element().scrollIntoView({ block: "center" });
    const phoneTarget = suiteOffer()?.controls.find(({ label }) => label === "This phone's calendar");
    expect(phoneTarget).toMatchObject({ role: "toggle", id: expect.any(String) as unknown });
    const beforeCalendarChoice = activity();
    const beforeDestinationTimes = [startTime, endTime].map((field) => {
      const input = field.element();
      if (!(input instanceof HTMLInputElement)) throw new Error("Expected the calendar's time input");
      return input.value;
    });
    await phoneCalendar.click();
    await expect.element(phoneCalendar).toHaveAttribute("aria-pressed", "true");
    await agentCalendar.click();
    await expect.element(agentCalendar).toHaveAttribute("aria-pressed", "true");
    expect(suiteBridge()?.perform(phoneTarget?.id ?? "")).toBe("refused");
    expect(suiteOffer()?.controls.some(({ label }) => label === "Eliza Calendar")).toBe(false);
    phoneCalendar.element().scrollIntoView({ block: "center" });
    await actThin("This phone's calendar");
    await expect.element(phoneCalendar).toHaveAttribute("aria-pressed", "true");
    await expect.element(title).toHaveValue("Private calendar fixture");
    await expect.element(startTime).toHaveValue(beforeDestinationTimes[0]);
    await expect.element(endTime).toHaveValue(beforeDestinationTimes[1]);
    expect(activity()).toEqual(beforeCalendarChoice);
    await expect.element(videoLink).toBeEnabled();
    videoLink.element().scrollIntoView({ block: "center" });
    const beforeVideo = activity();
    await actThin("Video link");
    await expect.element(videoLink).toHaveAttribute("aria-checked", "true");
    await expect.element(draft.getByRole("button", { name: "Open in Android Calendar", exact: true })).toBeEnabled();
    expect(suiteOffer()?.controls.find(({ label }) => label === "Open in Android Calendar")).toBeUndefined();
    await actThin("Video link");
    await expect.element(videoLink).toHaveAttribute("aria-checked", "false");
    await expect.element(draft.getByRole("button", { name: "Open in Android Calendar", exact: true })).not.toBeInTheDocument();
    expect(activity()).toEqual(beforeVideo);

    const repeatGroup = draft.getByRole("group", { name: "Repeat", exact: true });
    const repeatChip = (label: string) => repeatGroup.getByRole("button", { name: label, exact: true });
    await expect.element(repeatChip("Once")).toHaveAttribute("aria-pressed", "true");
    repeatChip("Daily").element().scrollIntoView({ block: "center" });
    const beforeRepeat = activity();
    await actThin("Daily");
    await expect.element(repeatChip("Daily")).toHaveAttribute("aria-pressed", "true");
    await actThin("Weekly");
    await expect.element(repeatChip("Weekly")).toHaveAttribute("aria-pressed", "true");
    const alertGroup = draft.getByRole("group", { name: "Alert", exact: true });
    const alertChip = (label: string) => alertGroup.getByRole("button", { name: label, exact: true });
    const noAlert = alertChip("None");
    const tenMinutes = alertChip("10 min");
    const hour = alertChip("1 hour");
    const androidHandoff = draft.getByRole("button", { name: "Open in Android Calendar", exact: true });
    await expect.element(noAlert).toHaveAttribute("aria-pressed", "true");
    const retainedAlert = alertGroup.element();
    for (const label of ["At start", "1 hour", "10 min"]) {
      const chip = alertChip(label);
      await expect.element(chip).toBeEnabled();
      chip.element().scrollIntoView({ block: "center" });
      expect(suiteOffer()?.controls.find((control) => control.label === label)).toMatchObject({ role: "toggle", label, id: expect.any(String) as unknown });
      await actThin(label);
      await expect.element(chip).toHaveAttribute("aria-pressed", "true");
      await expect.element(androidHandoff).toBeEnabled();
      expect(suiteOffer()?.controls.find((control) => control.label === label || control.label === "Open in Android Calendar")).toBeUndefined();
      expect(alertGroup.element()).toBe(retainedAlert);
    }
    noAlert.element().scrollIntoView({ block: "center" });
    const staleAlertChoices = suiteOffer()?.controls.filter(({ label }) => label === "None" || label === "At start");
    expect(staleAlertChoices).toEqual([
      { label: "None", role: "toggle", id: expect.any(String) as unknown },
      { label: "At start", role: "toggle", id: expect.any(String) as unknown },
    ]);
    await hour.click();
    await expect.element(hour).toHaveAttribute("aria-pressed", "true");
    await tenMinutes.click();
    await expect.element(tenMinutes).toHaveAttribute("aria-pressed", "true");
    for (const stale of staleAlertChoices ?? []) expect(suiteBridge()?.perform(stale.id ?? "")).toBe("refused");
    noAlert.element().scrollIntoView({ block: "center" });
    await actThin("None");
    await expect.element(noAlert).toHaveAttribute("aria-pressed", "true");
    await expect.element(androidHandoff).not.toBeInTheDocument();
    await expect.element(phoneCalendar).toHaveAttribute("aria-pressed", "true");
    await expect.element(repeatChip("Weekly")).toHaveAttribute("aria-pressed", "true");
    await expect.element(title).toHaveValue("Private calendar fixture");
    await expect.element(startTime).toHaveValue(beforeDestinationTimes[0]);
    await expect.element(endTime).toHaveValue(beforeDestinationTimes[1]);
    expect(alertGroup.element()).toBe(retainedAlert);

    repeatChip("Weekly").element().scrollIntoView({ block: "center" });
    const staleRepeat = suiteOffer()?.controls.find(({ label }) => label === "Weekdays");
    expect(staleRepeat).toMatchObject({ label: "Weekdays", role: "toggle" });
    expect(staleRepeat?.id).toBeTypeOf("string");
    expect(activity()).toEqual(beforeRepeat);
    await expect.element(repeatChip("Weekly")).toHaveAttribute("aria-pressed", "true");
    await expect.element(phoneCalendar).toHaveAttribute("aria-pressed", "true");
    await expect.element(noAlert).toHaveAttribute("aria-pressed", "true");
    repeatChip("Once").element().scrollIntoView({ block: "center" });
    await actThin("Once");
    await expect.element(repeatChip("Once")).toHaveAttribute("aria-pressed", "true");
    videoLink.element().scrollIntoView({ block: "center" });
    const phoneVideo = suiteOffer()?.controls.find(({ label }) => label === "Video link")?.id ?? "";
    expect(phoneVideo).not.toBe("");
    await agentCalendar.click();
    await expect.element(videoLink).not.toBeInTheDocument();
    await expect.element(repeatGroup).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(staleRepeat?.id ?? "")).toBe("refused");
    expect(suiteBridge()?.perform(phoneVideo)).toBe("refused");
    title.element().scrollIntoView({ block: "center" });
    const save = suiteOffer()?.controls.find(({ label }) => label === "Save event");
    expect(save).toMatchObject({ role: "button", consequence: "outward" });
    expect(save?.id).toBeUndefined();
    expect(suiteBridge()?.read()?.reviewOffer).toBeUndefined();
    const keptPerson = "owner-staged-calendar-person@example.test";
    await page.getByRole("button", { name: "Add people", exact: true }).click();
    await page.getByRole("textbox", { name: "Name or email", exact: true }).fill(keptPerson);
    await page.getByRole("button", { name: `Add ${keptPerson}`, exact: true }).click();
    await expect.element(page.getByRole("button", { name: `Remove ${keptPerson}`, exact: true })).toBeVisible();
    const beforePeople = activity();
    await runCalendarPeople("calendar-new-event", keptPerson);
    expect(activity()).toEqual(beforePeople);

    title.element().scrollIntoView({ block: "center" });
    const staleTitle = suiteOffer()?.controls.find(({ label }) => label === "Title")?.id ?? "";
    expect(staleTitle).not.toBe("");
    await actThin("Back to calendar");
    await expect.element(draft).not.toBeInTheDocument();
    expect(suiteOffer()).toMatchObject({ view: "calendar", layer: "calendar-day" });
    await expect.element(page.getByRole("button", { name: "Resume event draft", exact: true })).not.toBeInTheDocument();
    expect(suiteBridge()?.perform(staleTitle, "Stale title")).toBe("refused");
    expect([world.calendar.phoneEvents, world.calendar.phoneSaves, world.calendar.handedOff, world.calendar.writes]).toEqual([[], 0, 0, []]);
  }, 30_000);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/calendar/editor.md, "Story: Write an event"
  it('Works an existing Calendar event (spec/app/calendar/index.md, "Story: Look at an event")', async () => {
    const { world: scene, activity } = await setupCalendarScene();
    const world = { ...scene, signedIn: false };
    const title = "Private existing event";
    const begin = dayStart(civilDay(world.now)) + 10 * 3_600_000;
    const event = { id: "1", calendarId: "local", title, body: "Private event notes", location: "Private event room",
      begin, end: begin + 3_600_000, allDay: false, recurring: false };
    const earlierEvent = { ...event, id: "2", title: "Private earlier event", begin: begin - 3_600_000, end: begin };
    world.calendar.phoneEvents.push({ ...event }, { ...earlierEvent });
    await openOver(fakeWorld(world), only("view:Calendar", "notice"), { world, surface: { mode: "app", view: "Calendar" } });
    const timeline = page.getByRole("region", { name: "Calendar timeline", exact: true });
    const row = timeline.getByRole("button", { name: /^Private existing event,/ });
    await expect.element(row).toBeVisible();
    const targetLabel = "Open event in position 2";
    const target = () => suiteOffer()?.controls.find(({ label }) => label === targetLabel);
    row.element().scrollIntoView({ block: "center" });
    await expect.poll(target).toMatchObject({ label: targetLabel, role: "button", id: expect.any(String) as unknown });
    const beforeOpen = suiteOffer();
    expect(beforeOpen).toMatchObject({ view: "calendar", layer: "calendar-day" });
    const describedDay = seeScreen(document);
    expect(describedDay?.controls.some(({ control }) => control.label === targetLabel)).toBe(true);
    const clippedId = target()?.id ?? "";
    expect(clippedId).not.toBe("");
    const scrollport = timeline.element();
    scrollport.scrollTop += row.element().getBoundingClientRect().bottom - scrollport.getBoundingClientRect().top - 1;
    await expect.poll(target).toBeUndefined();
    expect(suiteBridge()?.perform(clippedId)).toBe("refused");
    row.element().scrollIntoView({ block: "center" });
    const heading = page.getByRole("heading", { name: title, exact: true });
    await actThin(targetLabel);
    await expect.element(heading).toBeVisible();
    await actThin("Back to calendar");
    await expect.element(row).toBeVisible();
    expect(suiteOffer()).toMatchObject({ view: "calendar", layer: "calendar-day" });
    row.element().scrollIntoView({ block: "center" });
    await actThin(targetLabel);
    await expect.element(heading).toBeVisible();
    const detail = suiteOffer();
    expect(detail).toMatchObject({ view: "calendar", layer: "calendar-event-detail" });
    const describedDetail = seeScreen(document);
    expect(describedDetail?.controls.some(({ control }) => control.label === "Event actions")).toBe(true);
    await actThin("Event actions");
    await expect.element(page.getByRole("menuitem", { name: "Edit event", exact: true })).toBeVisible();
    await expect.poll(() => suiteOffer()?.layer).toBe("calendar-event-actions");
    const actions = suiteOffer();
    expect(actions).toMatchObject({ view: "calendar", layer: "calendar-event-actions", controls: [
      expect.objectContaining({ label: "Edit event" }) as unknown,
    ] });
    await actThin("Edit event");
    const form = page.getByRole("group", { name: "Calendar draft", exact: true });
    const titleField = form.getByRole("textbox", { name: "Title", exact: true });
    await expect.element(titleField).toHaveValue(title);
    const draft = suiteOffer();

    expect(draft).toMatchObject({ view: "calendar", layer: "calendar-edit-event" });
    const offered = JSON.stringify([
      beforeOpen, detail, actions, draft,
      ...[describedDay, describedDetail].map((description) => ({
        text: description?.text, controls: description?.controls.map(({ control }) => control),
      })),
    ]);
    for (const privateValue of [title, earlierEvent.title, event.body, event.location]) expect(offered).not.toContain(privateValue);
    expect(draft?.controls.some(({ label }) => label === "Save event")).toBe(false);
    expect(suiteBridge()?.read()?.reviewOffer).toBeUndefined();
    const staleTitle = suiteOffer()?.controls.find(({ label }) => label === "Title")?.id ?? "";
    expect(staleTitle).not.toBe("");
    await form.getByRole("button", { name: "Back to event", exact: true }).click();
    await expect.element(heading).toBeVisible();
    await actThin("Edit event");
    await expect.element(titleField).toHaveValue(title);
    expect(suiteBridge()?.perform(staleTitle, "Stale title")).toBe("refused");
    // spec/app/calendar/writing.md, "Times are minutes of the day; the start stays within the day and nudges by fifteen minutes"
    // spec/app/calendar/writing.md, "The duration is at least one minute, and an end at or before the start is refused"
    const start = form.getByLabelText("Start time", { exact: true });
    const end = form.getByLabelText("End time", { exact: true });
    const timing = suiteOffer();
    const staleTime = timing?.controls.find(({ label }) => label === "Start later")?.id ?? "";
    expect(staleTime).not.toBe("");
    expect(JSON.stringify(timing)).not.toMatch(/Private|Today 25|10:00|11:00|2026-11|Save event/);
    await titleField.fill("Owner edited the draft");
    expect(suiteBridge()?.perform(staleTime)).toBe("refused");
    const changedTitle = "New private event draft";
    await actThin("Title", changedTitle);
    await expect.element(titleField).toHaveValue(changedTitle);
    const beforeTiming = activity();
    await actThin("Start later");
    await expect.element(start).toHaveValue("10:15");
    await expect.element(end).toHaveValue("11:15");
    await actThin("End earlier");
    await expect.element(start).toHaveValue("10:15");
    await expect.element(end).toHaveValue("11:00");
    await actThin("Thu 26");
    await expect.element(form.getByLabelText("Calendar date", { exact: true })).toHaveValue("2026-11-26");
    await expect.element(form.getByLabelText("End date", { exact: true })).toHaveValue("2026-11-26");
    expect(JSON.stringify(suiteOffer())).not.toMatch(/New private|Thu 26|10:15|11:00|2026-11|Save event/);
    await actThin("Today 25");
    await actThin("End later");
    await actThin("Start earlier");
    await expect.element(start).toHaveValue("10:00");
    await expect.element(end).toHaveValue("11:00");
    expect(activity()).toEqual(beforeTiming);
    await actThin("Start time", "10:30");
    await expect.element(form.getByLabelText("Start time", { exact: true })).toHaveValue("10:30");
    const location = form.getByRole("textbox", { name: "Location", exact: true });
    location.element().scrollIntoView({ block: "center" });
    await actThin("Location", "Draft room");
    await expect.element(location).toHaveValue("Draft room");
    expect(JSON.stringify(suiteOffer())).not.toContain("Draft room");
    const beforePeople = activity();
    await runCalendarPeople("calendar-edit-event");
    expect(activity()).toEqual(beforePeople);

    await actThin("Back to event");
    await expect.element(heading).toBeVisible();
    expect(suiteOffer()?.controls.some(({ label }) => label === "Event actions")).toBe(true);
    await actThin("Back to calendar");
    await expect.element(heading).not.toBeInTheDocument();
    await expect.element(page.getByRole("button", { name: "Resume event draft", exact: true })).not.toBeInTheDocument();
    expect(suiteOffer()).toMatchObject({ view: "calendar", layer: "calendar-day" });
    expect([world.calendar.phoneSaves, world.calendar.writes]).toEqual([0, []]);
    expect(world.calendar.phoneEvents).toEqual([event, earlierEvent]);
  }, 30_000);

  // spec/app/browser/library.md, "Story: Keep bookmarks"; spec/app/browser/address.md, "Story: Watch a page load"; spec/app/browser/address.md, "Story: Find in page"
  it('Recovers a failed standalone Browser tab creation (spec/app/browser/index.md, "A tab gets its native tab when it is the one shown and loads a page, and loses it if Android cannot make one")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    world.browser.saved = { history: [], tabs: [], cur: "" };
    world.browser.refusing = ["create"];
    const launch = () => openOver(fakeWorld(world), only("view:Browser", "notice"), { world, surface: { mode: "app", view: "Browser" } });
    const first = await launch();
    const address = page.getByRole("textbox", { name: "Address", exact: true });
    const requested = "https://example.org/first";
    await actThin("Edit address");
    await address.fill(requested);
    await userEvent.keyboard("{Enter}");
    await expect.element(page.getByRole("status").filter({ hasText: "Page unavailable" })).toBeVisible();
    await expect.poll(() => suiteOffer()?.layer).toBe("browser-failed");
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Edit address"]);
    expect(JSON.stringify(suiteOffer())).not.toContain("example.org");
    const before = await actThin("Edit address");
    await expect.element(address).toHaveValue(requested);
    await actThin("Address", "https://example.org/owner");
    await expect.element(address).toHaveValue("https://example.org/owner");
    expect(world.browser.tabs.size).toBe(0);
    await actThin("Cancel editing");
    await actThin("Edit address");
    await expect.element(address).toHaveValue(requested);
    await address.fill("https://example.org/login");
    await userEvent.keyboard("{Enter}");
    await expect.element(page.getByText("/login", { exact: true })).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await page.getByRole("button", { name: /^Edit address .*example\.org/u }).click();
    await address.fill(requested);
    await userEvent.keyboard("{Enter}");
    await expect.poll(() => suiteOffer()?.layer).toBe("browser-failed");
    expect(suiteBridge()?.perform(before)).toBe("refused");
    delete world.browser.refusing;
    await page.getByRole("button", { name: "Menu", exact: true }).click();
    await page.getByRole("button", { name: "Reload page", exact: true }).click();
    await expect.element(page.getByRole("img", { name: "Secure connection", exact: true })).toBeVisible();
    await expect.poll(() => suiteOffer()?.layer).toBe("browser-page");
    expect([...world.browser.tabs.values()].flatMap(({ history }) => history)).toEqual([requested]);

    // spec/app/browser/index.md, "Story: Keep my tabs through a restart"
    const latest = "https://example.com/second";
    await actThin("Tabs");
    await actThin("New tab");
    await address.fill(latest);
    await userEvent.keyboard("{Enter}");
    await expect.poll(() => world.browser.saved.tabs).toMatchObject([{ url: requested }, { url: latest }]);
    await first.close();
    world.browser.tabs.clear();
    await launch();
    await expect.element(page.getByRole("button", { name: /^Edit address .*example\.com/u })).toBeVisible();
    await actThin("Tabs");
    const unloaded = page.getByText("New tab", { exact: true });
    await expect.element(unloaded).toBeVisible();
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Back to page", "New tab"]);
    expect([...world.browser.tabs.values()].flatMap(({ history }) => history)).toEqual([latest]);
    await unloaded.click();
    await expect.poll(() => world.browser.shown && world.browser.tabs.get(world.browser.shown.id)?.history).toEqual([requested]);
  });

  it('Retires a stale Browser offer (spec/app/browser/index.md, "Picking another open tab shows it and uncovers the page")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    world.browser.saved = { history: [], tabs: [], cur: "" };
    const { alpha } = await open(world, only("home", "notice", "view:Browser"));
    await coverLifted(alpha);
    await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Browser" })));
    await expect.poll(() => world.browser.calls, { timeout: 4_000 }).toContain("browsingState");
    const button = (name: string) => page.getByRole("button", { name, exact: true });
    await button("Menu").click();
    await button("New tab").click();
    const url = "https://example.org/start";
    await page.getByRole("textbox", { name: "Address", exact: true }).fill(url);
    await userEvent.keyboard("{Enter}");
    await expect.element(page.getByRole("img", { name: "Secure connection", exact: true })).toBeVisible();
    await expect.poll(() => world.browser.shown?.id).toBeDefined();
    const selected = world.browser.shown?.id;
    if (!selected) throw new Error("Missing selected Browser page");
    await button("Tabs, 2 open").click();
    const pick = { type: "screen_press", label: "Open tab in position 1" } as const;
    const visit = () => screenVisit(screenShown("browser", 1, false, true, false), "Press " + pick.label);
    await expect.poll(() => screenRunNow(pick, false, visit())).toBe("ControlRunsNow");
    const offered = visit();
    expect(screenRunNow(pick, false, offered)).toBe("ControlRunsNow");
    const changed = url + "#next";
    world.browser.readdressFromPage?.(selected, changed);
    await expect.element(page.getByText(changed, { exact: true })).toBeVisible();
    expect(screenRunNow(pick, false, offered)).toBe("ControlNotRun");
    world.browser.readdressFromPage?.(selected, url);
    await expect.element(page.getByText(url, { exact: true })).toBeVisible();
    expect(screenRunNow(pick, false, offered)).toBe("ControlNotRun");
    expect(screenRunNow(pick, false, visit())).toBe("ControlRunsNow");
  });

  it('Works suite Browser tabs (spec/app/browser/index.md, "Story: Open, pick and close tabs")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true };
    const loadedUrl = "https://example.com/browser-fixture?search=retained-search";
    const loadedTitle = "Fixture article title";
    const loadedContent = "Fixture article content";
    const secondUrl = "https://example.org/second-retained-page?private=fixture";
    const secondContent = "Second retained fixture document";
    const repeatTerm = "lighthouse";
    const privateUrl = "https://private.example.com/private-fixture";
    const privateTitle = "Fixture private tab title";
    const privateContent = "Fixture private tab content";
    const bookmark = { url: "https://archive.example/saved-fixture?from=owner", title: "Saved private reference" };
    world.browser.saved = { history: [], tabs: [], cur: "" };
    world.browser.bookmarks = [bookmark];
    world.browser.findStepSupport = true;
    world.browser.pages = new Map([
      [loadedUrl, { title: loadedTitle, markup: `<article>${loadedContent} <p>${repeatTerm} ${repeatTerm} ${repeatTerm}</p></article>` }],
      [privateUrl, { title: privateTitle, markup: `<article>${privateContent}</article>` }],
      [secondUrl, { title: loadedTitle, markup: `<article>${secondContent}</article>` }],
    ]);
    const restoration = Promise.withResolvers<void>();
    world.browser.holdRestore = restoration.promise;
    const blankEdit = page.getByRole("button", { name: /^Edit address Search/u });
    const address = page.getByRole("textbox", { name: "Address", exact: true });
    try {
      await openOver(fakeWorld(world), only("view:Browser", "notice"), { world, requireNativeSignIn: true, surface: { mode: "app", view: "Browser" } });
      await expect.element(blankEdit).toBeEnabled();
      await expect.poll(() => world.browser.calls, { timeout: 4_000 }).toContain("browsingState");
      await expect.poll(() => suiteOffer()?.layer).toBe("browser-blank");
      expect(suiteOffer()?.controls.some(({ label }) => label === "Edit address" || label === "Menu")).not.toBe(true);
    } finally {
      restoration.resolve();
      delete world.browser.holdRestore;
    }
    await actThin("Edit address");
    await expect.element(address).toHaveValue("");
    const addressTab = () => address.element().closest("header")?.getAttribute("data-alpha-browser-address-tab");
    const originalBlankTab = addressTab();
    expect(originalBlankTab).toBeTruthy();
    await actThin("Cancel editing");
    await expect.element(blankEdit).toBeEnabled();
    const previousBlankEdit = suiteOffer()?.controls.find(({ label }) => label === "Edit address")?.id ?? "";
    expect(previousBlankEdit).not.toBe("");
    await blankEdit.click();
    await expect.element(address).toHaveValue("");
    expect(addressTab()).toBe(originalBlankTab);
    await page.getByRole("button", { name: "Cancel editing", exact: true }).click();
    await expect.element(blankEdit).toBeEnabled();
    expect(suiteBridge()?.perform(previousBlankEdit)).toBe("refused");
    expect([world.browser.tabs.size, world.browser.shown]).toEqual([0, undefined]);
    const field = page.getByRole("searchbox", { name: "Search Google or type a URL", exact: true });
    await expect.element(field).toBeVisible();
    await actThin("Search Google or type a URL", "private local draft");
    await expect.element(field).toHaveValue("private local draft");
    await actThin("Edit address");
    await expect.element(address).toHaveValue("");
    expect(addressTab()).toBe(originalBlankTab);
    await actThin("Cancel editing");
    await expect.element(field).toHaveValue("private local draft");
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Edit address", "Tabs, 1 open", "Menu", "Search Google or type a URL"]);
    expect(JSON.stringify(suiteOffer())).not.toContain("private local draft");
    const libraryLabel = "Library, bookmarks and history";
    const menu = page.getByRole("button", { name: "Menu", exact: true });
    const menuPanel = page.getByRole("dialog", { name: "Browser menu", exact: true });
    const backToPage = page.getByRole("button", { name: "Back to page", exact: true });
    await actThin("Menu");
    const blankMenu = suiteOffer();
    expect(blankMenu?.controls.map(({ label }) => label)).toEqual(["Close menu", "New tab", libraryLabel]);
    const menuRead = screenReadCommand("What menu is in front?", screenShown("browser", 1, false, true, false));
    if (!menuRead) throw new Error("Expected a local Browser menu reply");
    expect(screenReadReply(menuRead, true)).toBe("Browser menu is open.");
    const clippedLibrary = blankMenu?.controls.find(({ label }) => label === libraryLabel)?.id;
    expect(clippedLibrary).toBeTypeOf("string");
    const scrollPanel = menuPanel.element();
    if (!(scrollPanel instanceof HTMLElement)) throw new Error("Browser menu did not open");
    const libraryRow = page.getByRole("button", { name: libraryLabel, exact: true }).element();
    const rowBox = libraryRow.getBoundingClientRect();
    scrollPanel.style.maxHeight = `${rowBox.top + rowBox.height / 2 - scrollPanel.getBoundingClientRect().top}px`;
    expect(libraryRow.getBoundingClientRect().top).toBeLessThan(scrollPanel.getBoundingClientRect().bottom);
    expect(libraryRow.getBoundingClientRect().bottom).toBeGreaterThan(scrollPanel.getBoundingClientRect().bottom);
    expect(suiteBridge()?.perform(clippedLibrary ?? "")).toBe("refused");
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Close menu", "New tab"]);
    libraryRow.scrollIntoView({ block: "center" });
    await expect.poll(() => suiteOffer()?.controls.map(({ label }) => label)).toContain(libraryLabel);
    scrollPanel.style.removeProperty("max-height");
    const earlierLibrary = suiteOffer()?.controls.find(({ label }) => label === libraryLabel)?.id;
    expect(earlierLibrary).toBeTypeOf("string");
    await userEvent.keyboard("{Escape}");
    await expect.element(menuPanel).not.toBeInTheDocument();
    await menu.click();
    await expect.element(menuPanel).toBeVisible();
    expect(screenReadReply(menuRead, true)).not.toContain("Browser menu");
    expect(suiteBridge()?.perform(earlierLibrary ?? "")).toBe("refused");
    await actThin("Close menu");
    await expect.element(field).toHaveValue("private local draft");
    // spec/app/browser/index.md, "One layer at a time covers the page, and Back uncovers it"
    const canGoBack = () => document.documentElement.dataset.alphaCanGoBack;
    const deviceBack = async () => {
      await expect.poll(canGoBack).toBe("true");
      await hardware("back");
    };
    await expect.poll(canGoBack).toBe("false");
    await actThin("Menu");
    const menuBeforeBack = suiteOffer()?.controls.find(({ label }) => label === "New tab")?.id ?? "";
    expect(menuBeforeBack).not.toBe("");
    await deviceBack();
    await expect.element(menuPanel).not.toBeInTheDocument();
    await expect.poll(canGoBack).toBe("false");
    await menu.click();
    await expect.element(menuPanel).toBeVisible();
    expect(suiteBridge()?.perform(menuBeforeBack)).toBe("refused");
    await deviceBack();
    await expect.element(menuPanel).not.toBeInTheDocument();
    await expect.poll(canGoBack).toBe("false");
    await actThin("Tabs, 1 open");
    await expect.element(backToPage).toBeEnabled();
    expect(suiteOffer()?.layer).toBe("browser-switcher");
    await deviceBack();
    await expect.element(backToPage).not.toBeInTheDocument();
    await expect.element(field).toHaveValue("private local draft");
    await expect.poll(canGoBack).toBe("false");
    await actThin("Menu");
    await actThin(libraryLabel);
    await actThin("History");
    expect(JSON.stringify(suiteOffer())).not.toContain("private local draft");
    await actThin("Bookmarks");
    expect(JSON.stringify(suiteOffer())).not.toContain(bookmark.title);
    await actThin("Back to page");
    await expect.element(field).toHaveValue("private local draft");
    await actThin("Menu");
    await actThin("New tab");
    await expect.element(address).toHaveValue("");
    expect(addressTab()).not.toBe(originalBlankTab);
    await actThin("Cancel editing");
    await actThin("Tabs, 2 open");
    await page.getByRole("button", { name: "Close current tab", exact: true }).click();
    await backToPage.click();
    await actThin("Edit address");
    expect(addressTab()).toBe(originalBlankTab);
    await actThin("Cancel editing");
    expect([...world.browser.tabs.values()].flatMap(({ history }) => history)).toEqual([]);
    await actThin("Tabs, 1 open");
    expect(suiteOffer()?.controls.map(({ label }) => label)).toEqual(["Back to page", "New tab"]);
    await actThin("New tab");
    const clearAddress = page.getByRole("button", { name: "Clear address", exact: true });
    const visits = () => [...world.browser.tabs.values()].map(({ id, navigation, history }) => ({ id, navigation, history: [...history] }));
    await expect.element(address).toHaveValue("");
    await actThin("Address", "https://example.org/");
    await expect.element(address).toHaveValue("https://example.org/");
    const blankOffer = suiteOffer();
    await clearAddress.click();
    await expect.element(address).toHaveValue("");
    expect(blankOffer).toMatchObject({ view: "browser", layer: "browser-address", controls: [
      { role: "field", label: "Address", id: expect.any(String) as unknown },
      { role: "button", label: "Clear address", id: expect.any(String) as unknown },
      { role: "button", label: "Cancel editing", id: expect.any(String) as unknown },
    ] });
    expect(JSON.stringify(blankOffer)).not.toContain("https://example.org/");
    await actThin("Address", "Private new-tab draft");
    const staleBlankClear = suiteOffer()?.controls.find(({ label }) => label === "Clear address")?.id ?? "";
    expect(staleBlankClear).not.toBe("");
    await address.fill("Owner's new-tab draft");
    expect(suiteBridge()?.perform(staleBlankClear)).toBe("refused");
    await expect.element(address).toHaveValue("Owner's new-tab draft");
    const blankBeforeClear = visits();
    await actThin("Clear address");
    await expect.element(address).toHaveValue("");
    expect(suiteOffer()?.controls.find(({ label }) => label === "Clear address")).toEqual({ role: "button", label: "Clear address" });
    expect(visits()).toEqual(blankBeforeClear);
    await actThin("Cancel editing");
    await expect.element(page.getByRole("button", { name: "Tabs, 2 open", exact: true })).toBeVisible();
    await expect.element(field).toHaveValue("");

    const navigation = Promise.withResolvers<void>();
    world.browser.hold = navigation.promise;
    try {
      await field.fill(loadedUrl);
      await page.getByRole("button", { name: "Search", exact: true }).click();
      await expect.poll(suiteOffer).toMatchObject({ view: "browser", layer: "browser-loading", controls: [] });
      expect(JSON.stringify(suiteOffer())).not.toContain(loadedUrl);
    } finally {
      delete world.browser.hold;
      navigation.resolve();
    }
    await expect.element(field).not.toBeInTheDocument();
    await expect.poll(() => [...world.browser.tabs.values()].flatMap(({ history }) => history)).toEqual([loadedUrl]);
    await expect.element(page.getByRole("img", { name: "Secure connection", exact: true })).toBeVisible();
    await expect.poll(() => world.browser.shown?.id).toBeDefined();
    const loadedTab = world.browser.shown?.id;
    if (loadedTab === undefined) throw new Error("The first page lost its native tab");
    const before = visits();
    const editAddress = page.getByRole("button", { name: /^Edit address .*example\.com/u });
    const cancelAddress = page.getByRole("button", { name: "Cancel editing", exact: true });
    const editOffer = suiteOffer()?.controls.find(({ label }) => label === "Edit address");
    await editAddress.click();
    await expect.element(address).toHaveValue(loadedUrl);
    const editorOffer = suiteOffer();
    await clearAddress.click();
    await expect.element(address).toHaveValue("");
    await cancelAddress.click();
    await expect.element(editAddress).toBeVisible();
    expect({ editOffer, editorOffer }).toMatchObject({
      editOffer: { role: "button", label: "Edit address", id: expect.any(String) as unknown },
      editorOffer: { view: "browser", layer: "browser-loaded-address", controls: [
        { role: "field", label: "Address", id: expect.any(String) as unknown },
        { role: "button", label: "Clear address", id: expect.any(String) as unknown },
        { role: "button", label: "Cancel editing", id: expect.any(String) as unknown },
      ] },
    });

    const addressDraft = "https://draft.example/local-only?text=fixture";
    const editor = () => {
      const offer = suiteOffer();
      expect(offer).toMatchObject({ view: "browser", layer: "browser-loaded-address" });
      expect(offer?.controls).toEqual([
        { role: "field", label: "Address", id: expect.any(String) as unknown },
        { role: "button", label: "Clear address", id: expect.any(String) as unknown },
        { role: "button", label: "Cancel editing", id: expect.any(String) as unknown },
      ]);
      for (const withheld of [loadedUrl, "example.com", "browser-fixture", loadedTitle, loadedContent, "draft.example", "local-only", bookmark.title, bookmark.url]) {
        expect(JSON.stringify(offer)).not.toContain(withheld);
      }
      return offer;
    };
    await actThin("Edit address");
    await expect.element(address).toHaveValue(loadedUrl);
    const earlierField = editor()?.controls[0]?.id ?? "";
    await address.fill("Owner edit on the phone");
    expect(suiteBridge()?.perform(earlierField, "Retired draft edit")).toBe("refused");
    await actThin("Address", addressDraft);
    await expect.element(address).toHaveValue(addressDraft);
    const staleClear = suiteOffer()?.controls.find(({ label }) => label === "Clear address")?.id ?? "";
    expect(staleClear).not.toBe("");
    await address.fill("Replacement from the owner");
    expect(suiteBridge()?.perform(staleClear)).toBe("refused");
    await expect.element(address).toHaveValue("Replacement from the owner");
    await actThin("Clear address");
    await expect.element(address).toHaveValue("");
    const emptyEditor = suiteOffer();
    expect(emptyEditor?.layer).toBe("browser-loaded-address");
    expect(emptyEditor?.controls.find(({ label }) => label === "Clear address")).toEqual({ role: "button", label: "Clear address" });
    expect(visits()).toEqual(before);
    const earlierCancel = emptyEditor?.controls.find(({ label }) => label === "Cancel editing")?.id ?? "";
    await cancelAddress.click();
    await expect.element(editAddress).toBeVisible();
    await editAddress.click();
    await expect.element(address).toHaveValue(loadedUrl);
    expect(suiteBridge()?.perform(earlierCancel)).toBe("refused");
    await actThin("Cancel editing");
    await expect.element(address).not.toBeInTheDocument();
    await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
    expect(visits()).toEqual(before);

    const blankTarget = "Open tab in position 1";
    const loadedControls = (layer: string, label: string) => {
      const offered = suiteOffer();
      const labels = layer === "browser-page" ? ["Edit address", label, "Menu"]
        : layer === "browser-switcher" ? [label, "New tab", blankTarget]
          : layer === "browser-menu" ? ["Close menu", "New tab", label, "Find in page"] : [label];
      expect(offered).toMatchObject({ view: "browser", layer });
      expect(offered?.controls.map(({ role, label }) => ({ role, label }))).toEqual(labels.map((label) => ({ role: "button", label })));
      expect(offered?.controls.every(({ id }) => typeof id === "string")).toBe(true);
      const wire = JSON.stringify(offered);
      for (const secret of ["example.com", "browser-fixture", "private-fixture", loadedTitle, loadedContent, privateTitle, privateContent, "Private", "open"]) {
        expect(wire).not.toContain(secret);
      }
    };
    const closeMenu = page.getByRole("button", { name: "Close menu", exact: true });
    const closeMenuAsOwner = async () => {
      const backdrop = closeMenu.element();
      const box = backdrop.getBoundingClientRect();
      const at = { x: 8, y: box.height / 2 };
      expect(document.elementFromPoint(box.left + at.x, box.top + at.y)).toBe(backdrop);
      await userEvent.click(backdrop, { position: at });
      await expect.element(menuPanel).not.toBeInTheDocument();
    };
    const tabsButton = page.getByRole("button", { name: /^Tabs, [0-9]+ open$/u });
    const newTab = () => {
      const control = document.querySelector('button[aria-label="New tab"]');
      if (!control) throw new Error("The switcher's New tab button is missing");
      return page.elementLocator(control);
    };
    const returnToLoaded = async () => {
      await cancelAddress.click();
      await expect.element(tabsButton).toHaveAttribute("aria-label", "Tabs, 3 open");
      await tabsButton.click();
      await expect.element(page.getByText(loadedTitle, { exact: true })).toBeVisible();
      await page.getByRole("button", { name: "Close current tab", exact: true }).click();
      await backToPage.click();
      await expect.element(editAddress).toBeVisible();
      await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
      expect(visits()).toEqual(before);
    };
    await expect.element(menu).toBeVisible();
    loadedControls("browser-page", "Tabs");
    await actThin("Tabs");
    await expect.element(page.getByText(loadedTitle, { exact: true })).toBeVisible();
    loadedControls("browser-switcher", "Back to page");
    const priorNew = suiteOffer()?.controls.find(({ label }) => label === "New tab")?.id;
    await newTab().click();
    await expect.element(address).toHaveValue("");
    await returnToLoaded();
    expect(priorNew).toBeTypeOf("string");
    await tabsButton.click();
    expect(suiteBridge()?.perform(priorNew ?? "")).toBe("refused");
    await actThin("New tab");
    await expect.element(address).toHaveValue("");
    expect(suiteOffer()).toMatchObject({ view: "browser", layer: "browser-address" });
    await returnToLoaded();

    await actThin("Tabs");
    await actThin("Back to page");
    await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
    expect(visits()).toEqual(before);
    loadedControls("browser-page", "Tabs");

    const bookmarks = page.getByRole("tab", { name: "Bookmarks", exact: true });
    const history = page.getByRole("tab", { name: "History", exact: true });
    const libraryShown = async () => {
      await expect.element(bookmarks).toHaveAttribute("aria-selected", "true");
      await expect.element(backToPage).toBeEnabled();
    };
    const openLibraryAsOwner = async () => {
      await menu.click();
      await menuPanel.getByRole("button", { name: libraryLabel, exact: true }).click();
      await libraryShown();
    };
    const openMenu = async () => {
      await actThin("Menu");
      await expect.element(menuPanel).toBeVisible();
      loadedControls("browser-menu", libraryLabel);
    };
    const libraryOffer = (selected: "Bookmarks" | "History") => {
      const offer = suiteOffer();
      expect(offer).toMatchObject({ view: "browser", layer: "browser-library" });
      expect(offer?.controls.map(({ label }) => label)).toEqual(["Back to page", "Bookmarks", "History"]);
      expectSelectedTab(offer, selected);
      expect(offer?.controls.find(({ label }) => label === (selected === "Bookmarks" ? "History" : "Bookmarks"))?.id).toBeTypeOf("string");
      const captured = JSON.stringify(offer);
      for (const value of [bookmark.title, "archive.example", "saved-fixture", loadedTitle, "example.com", "browser-fixture", privateUrl, privateTitle]) {
        expect(captured).not.toContain(value);
      }
      return offer;
    };
    await openMenu();
    await expect.element(menuPanel.getByRole("button", { name: "Reload page", exact: true })).toHaveFocus();
    const earlierClose = suiteOffer()?.controls.find(({ label }) => label === "Close menu")?.id;
    const earlierNewTab = suiteOffer()?.controls.find(({ label }) => label === "New tab")?.id;
    await closeMenuAsOwner();
    await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
    expect(visits()).toEqual(before);
    expect(earlierClose).toBeTypeOf("string");
    await menu.click();
    await expect.element(menuPanel).toBeVisible();
    expect(suiteBridge()?.perform(earlierClose ?? "")).toBe("refused");
    expect(earlierNewTab).toBeTypeOf("string");
    expect(suiteBridge()?.perform(earlierNewTab ?? "")).toBe("refused");
    await actThin("Close menu");
    await expect.element(menuPanel).not.toBeInTheDocument();
    await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
    expect(visits()).toEqual(before);

    await openMenu();
    await actThin("New tab");
    await expect.element(address).toHaveValue("");
    expect(suiteOffer()).toMatchObject({ view: "browser", layer: "browser-address" });
    await returnToLoaded();
    const findMenu = menuPanel.getByRole("button", { name: "Find in page", exact: true });
    const findBar = page.getByRole("search", { name: "Find in page", exact: true });
    const findField = findBar.getByRole("searchbox", { name: "Find in page", exact: true });
    const closeFind = findBar.getByRole("button", { name: "Close find in page", exact: true });
    await openMenu();
    await expect.element(findMenu).toBeEnabled();
    await findMenu.click();
    await expect.element(findField).toHaveValue("");
    const earlierFind = suiteOffer()?.controls.find(({ role }) => role === "field")?.id;
    expect(earlierFind).toBeTypeOf("string");
    await findField.fill("content");
    expect(suiteBridge()?.perform(earlierFind ?? "", "retired search")).toBe("refused");
    await actThin("Find in page", "article");
    await expect.element(findField).toHaveValue("article");
    await expect.element(findBar.getByRole("status")).toHaveTextContent("1 of 1");
    const offeredFind = suiteOffer();
    expect(offeredFind).toMatchObject({ view: "browser", layer: "browser-find", controls: [
      { role: "field", label: "Find in page", id: expect.any(String) as unknown },
      { role: "button", label: "Close find in page", id: expect.any(String) as unknown },
    ] });
    for (const hidden of ["article", loadedContent, loadedTitle, loadedUrl, "1 of 1", "retained-search"]) {
      expect(JSON.stringify(offeredFind)).not.toContain(hidden);
    }
    const findStatus = findBar.getByRole("status");
    const nextMatch = findBar.getByRole("button", { name: "Next match", exact: true });
    const previousMatch = findBar.getByRole("button", { name: "Previous match", exact: true });
    await findField.fill(repeatTerm);
    await expect.element(findStatus).toHaveTextContent("1 of 3");
    const arrows = suiteOffer();
    expect(arrows?.controls.map(({ label }) => label)).toEqual([
      "Find in page", "Previous match", "Next match", "Close find in page",
    ]);
    expect(arrows?.controls.every(({ id }) => typeof id === "string")).toBe(true);
    for (const hidden of [repeatTerm, loadedContent, loadedTitle, loadedUrl, "1 of 3"]) {
      expect(JSON.stringify(arrows)).not.toContain(hidden);
    }
    const previousId = arrows?.controls.find(({ label }) => label === "Previous match")?.id ?? "";
    const findPaint = Promise.withResolvers<void>();
    world.browser.holdFindStepPaint = findPaint.promise;
    try {
      expect(suiteBridge()?.perform(previousId)).toBe("pending");
      await expect.poll(() => world.browser.tabs.get(loadedTab)?.match).toBe(3);
      await expect.element(findStatus).toHaveTextContent("1 of 3");
      expect(suiteBridge()?.status(previousId)).toBe("pending");
      findPaint.resolve();
      await expect.element(findStatus).toHaveTextContent("3 of 3");
      await expect.poll(() => suiteBridge()?.status(previousId)).toBe("applied");
      expect(suiteBridge()?.perform(previousId)).toBe("refused");
    } finally {
      findPaint.resolve();
      delete world.browser.holdFindStepPaint;
    }
    await actThin("Next match");
    await expect.element(findStatus).toHaveTextContent("1 of 3");
    const nextId = () => suiteOffer()?.controls.find(({ label }) => label === "Next match")?.id ?? "";
    const earlierStep = nextId();
    await nextMatch.click();
    await expect.element(findStatus).toHaveTextContent("2 of 3");
    await previousMatch.click();
    await expect.element(findStatus).toHaveTextContent("1 of 3");
    expect(suiteBridge()?.perform(earlierStep)).toBe("refused");
    const unverifiedStep = nextId();
    world.browser.rejectFindStepWithMatchingResult = true;
    expect(suiteBridge()?.perform(unverifiedStep)).toBe("pending");
    await expect.element(findStatus).toHaveTextContent("2 of 3");
    await expect.poll(() => suiteBridge()?.status(unverifiedStep)).toBe("uncertain");
    expect(world.browser.calls.filter((method) => method === "stepFind")).toHaveLength(2);
    const priorSearch = nextId();
    expect(priorSearch).not.toBe("");
    await findField.fill("article");
    await expect.element(findStatus).toHaveTextContent("1 of 1");
    expect(suiteBridge()?.perform(priorSearch)).toBe("refused");
    expect(visits()).toEqual(before);
    await closeFind.click();
    await expect.element(findBar).not.toBeInTheDocument();

    // spec/app/browser/address.md, "Closing the find bar clears the search"
    const pressFindControl = async (label: "Find in page" | "Close find in page") => {
      const id = suiteOffer()?.controls.find((control) => control.role === "button" && control.label === label)?.id ?? "";
      expect(id).not.toBe("");
      const started = performance.now();
      expect(["pending", "applied"]).toContain(suiteBridge()?.perform(id));
      if (label === "Find in page") await expect.element(findField).toHaveValue("");
      else await expect.element(findBar).not.toBeInTheDocument();
      await expect.poll(() => performance.now() - started, { timeout: 3_000 }).toBeGreaterThan(1_300);
      await expect.poll(() => suiteBridge()?.status(id)).toBe("applied");
      expect(suiteBridge()?.perform(id)).toBe("refused");
    };
    await openMenu();
    await pressFindControl("Find in page");
    await expect.element(previousMatch).toBeDisabled();
    await expect.element(nextMatch).toBeDisabled();
    const retiredFind = suiteOffer()?.controls.find(({ role }) => role === "field")?.id ?? "";
    expect(retiredFind).not.toBe("");
    expect(suiteOffer()).toMatchObject({ view: "browser", layer: "browser-find", controls: [
      { role: "field", label: "Find in page", id: expect.any(String) as unknown },
      { role: "button", label: "Close find in page", id: expect.any(String) as unknown },
    ] });
    expect(suiteBridge()?.perform(retiredFind, "stale query")).toBe("refused");
    await expect.element(findField).toHaveValue("");
    await actThin("Find in page", "article");
    await expect.element(findStatus).toHaveTextContent("1 of 1");
    const filledFind = suiteOffer();
    expect(JSON.stringify(filledFind)).not.toContain("article");
    await pressFindControl("Close find in page");
    await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
    expect(visits()).toEqual(before);
    loadedControls("browser-page", "Tabs");

    await openMenu();
    await actThin("Find in page");
    await expect.element(findField).toHaveValue("");
    await actThin("Close find in page");
    await expect.element(findBar).not.toBeInTheDocument();
    await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
    expect(visits()).toEqual(before);

    await openMenu();
    const retiredMenu = suiteOffer()?.controls.find(({ label }) => label === libraryLabel)?.id ?? "";
    expect(retiredMenu).not.toBe("");
    await userEvent.keyboard("{Escape}");
    await expect.element(menuPanel).not.toBeInTheDocument();
    await openMenu();
    expect(suiteBridge()?.perform(retiredMenu)).toBe("refused");
    world.browser.refusing = ["bookmarks"];
    await actThin(libraryLabel);
    await libraryShown();
    const retryButton = page.getByRole("button", { name: "Retry", exact: true });
    const retryControl = () => suiteOffer()?.controls.find(({ label }) => label === "Retry");
    const libraryReads = () => world.browser.calls.filter((call) => call === "bookmarks").length;
    await expect.element(retryButton).toBeVisible();
    expect(suiteOffer()).toMatchObject({ view: "browser", layer: "browser-library" });
    const offeredRetry = retryControl();
    expect(offeredRetry).toMatchObject({ role: "button", label: "Retry" });
    expect(offeredRetry?.id).toBeTypeOf("string");
    const staleRetry = offeredRetry?.id ?? "";
    const readsBeforeRetry = libraryReads();
    await actThin("History");
    await expect.element(history).toHaveAttribute("aria-selected", "true");
    expect(suiteBridge()?.perform(staleRetry)).toBe("refused");
    expect(libraryReads()).toBe(readsBeforeRetry);
    await actThin("Retry");
    await expect.element(retryButton).toBeVisible();
    expect(libraryReads()).toBe(readsBeforeRetry + 1);

    const recovered = Promise.withResolvers<void>();
    delete world.browser.refusing;
    world.browser.holdBookmarks = recovered.promise;
    const recoveryId = retryControl()?.id ?? "";
    try {
      expect(suiteBridge()?.perform(recoveryId)).toBe("pending");
      await expect.element(page.getByLabelText("Loading history", { exact: true })).toBeVisible();
      expect(suiteBridge()?.status(recoveryId)).toBe("pending");
      await expect.element(retryButton).not.toBeInTheDocument();
    } finally {
      delete world.browser.holdBookmarks;
      recovered.resolve();
    }
    await expect.element(page.getByText(loadedTitle, { exact: true })).toBeVisible();
    await expect.poll(() => suiteBridge()?.status(recoveryId)).toBe("applied");
    expect(libraryReads()).toBe(readsBeforeRetry + 2);
    await expect.element(history).toHaveAttribute("aria-selected", "true");
    libraryOffer("History");
    await actThin("Bookmarks");
    await expect.element(page.getByText(bookmark.title, { exact: true })).toBeVisible();
    libraryOffer("Bookmarks");
    await actThin("History");
    await expect.element(history).toHaveAttribute("aria-selected", "true");
    await expect.element(page.getByText(loadedTitle, { exact: true })).toBeVisible();
    libraryOffer("History");
    await actThin("Bookmarks");
    await expect.element(page.getByText(bookmark.title, { exact: true })).toBeVisible();
    await actThin("History");
    await page.getByRole("button", { name: "Clear history", exact: true }).click();
    const clearOptions = page.getByRole("group", { name: "Clear history options", exact: true });
    await expect.element(clearOptions).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await clearOptions.getByRole("button", { name: "Clear history", exact: true }).click();
    const clearReview = page.getByRole("alertdialog", { name: "Clear history?", exact: true });
    await expect.element(clearReview).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await clearReview.getByRole("button", { name: "Cancel", exact: true }).click();
    await bookmarks.click();
    await expect.element(bookmarks).toHaveAttribute("aria-selected", "true");
    const retiredLibrary = libraryOffer("Bookmarks")?.controls.find(({ label }) => label === "Back to page")?.id ?? "";
    expect(retiredLibrary).not.toBe("");
    await backToPage.click();
    await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
    await openLibraryAsOwner();
    expect(suiteBridge()?.perform(retiredLibrary)).toBe("refused");
    await actThin("Back to page");
    await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
    expect([visits(), world.browser.bookmarks, world.browser.handedOff, world.browser.shared, world.browser.elsewhere])
      .toEqual([before, [bookmark], [], [], []]);
    expect(world.browser.calls).not.toContain("clearSiteData");

    await actThin("Tabs");
    await actThin("New tab");
    await address.fill(secondUrl);
    await userEvent.keyboard("{Enter}");
    await expect.element(page.getByRole("img", { name: "Secure connection", exact: true })).toBeVisible();
    await expect.poll(() => {
      const shown = world.browser.shown;
      return shown === undefined ? [] : world.browser.tabs.get(shown.id)?.history;
    }).toEqual([secondUrl]);
    const secondTab = world.browser.shown?.id;
    expect(secondTab).toBeTypeOf("string");
    const twoLoaded = visits();
    const retainedHistory = structuredClone(world.browser.saved.history);
    await actThin("Tabs");
    const retainedTarget = "Open tab in position 2";
    const retainedId = () => suiteOffer()?.controls.find(({ label }) => label === retainedTarget)?.id;
    await expect.poll(retainedId).toBeTypeOf("string");
    const retainedOffer = suiteOffer();
    const describedTabs = seeScreen(document);
    expect(describedTabs?.controls.some(({ control }) => control.label === retainedTarget)).toBe(true);
    const wire = JSON.stringify([retainedOffer, describedTabs?.text, describedTabs?.controls.map(({ control }) => control)]);
    for (const withheld of [loadedUrl, loadedTitle, loadedContent, secondUrl, secondContent]) {
      expect(wire).not.toContain(withheld);
    }
    const openRetainedTab = async (handle: string, target: string | null) => {
      const presentation = Promise.withResolvers<void>();
      try {
        world.browser.holdPresentation = (id) => id === target ? presentation.promise : undefined;
        expect(suiteBridge()?.perform(handle)).toBe("pending");
        await expect.element(target === null ? field : editAddress).toBeVisible();
        expect(suiteBridge()?.status(handle)).toBe("pending");
      } finally {
        delete world.browser.holdPresentation;
        presentation.resolve();
      }
      await expect.poll(() => suiteBridge()?.status(handle)).toBe("applied");
      await expect.poll(() => world.browser.shown?.id).toBe(target ?? undefined);
      expect([visits(), world.browser.saved.history]).toEqual([twoLoaded, retainedHistory]);
    };
    const pendingTarget = retainedId() ?? "";
    await openRetainedTab(pendingTarget, loadedTab);

    await actThin("Tabs");
    const blankId = () => suiteOffer()?.controls.find(({ label }) => label === blankTarget)?.id;
    await expect.poll(blankId).toBeTypeOf("string");
    expect(seeScreen(document)?.controls.some(({ control }) => control.label === blankTarget)).toBe(true);
    const openedBlank = blankId() ?? "";
    await openRetainedTab(openedBlank, null);
    await actThin("Edit address");
    expect(addressTab()).toBe(originalBlankTab);
    await actThin("Cancel editing");
    await actThin("Tabs, 3 open");
    expect(suiteBridge()?.perform(openedBlank)).toBe("refused");
    await actThin(retainedTarget);
    await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
    expect([visits(), world.browser.saved.history]).toEqual([twoLoaded, retainedHistory]);

    await actThin("Tabs");
    const secondLabel = "Open tab in position 3";
    const secondId = () => suiteOffer()?.controls.find(({ label }) => label === secondLabel)?.id;
    await expect.poll(secondId).toBeTypeOf("string");
    const clippedTab = secondId() ?? "";
    try {
      await page.viewport(390, 340);
      await expect.poll(secondId).toBeUndefined();
      expect(suiteBridge()?.perform(clippedTab)).toBe("refused");
    } finally {
      await page.viewport(390, 844);
    }
    expect(suiteBridge()?.perform(pendingTarget)).toBe("refused");
    await page.getByRole("button", { name: `Close tab 3, ${loadedTitle}`, exact: true }).click();
    await expect.poll(() => world.browser.tabs.has(secondTab ?? "")).toBe(false);
    await actThin("Back to page");
    await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
    expect(visits()).toEqual(before);

    await actThin("Tabs");
    await expect.element(page.getByRole("button", { name: "New private tab", exact: true })).toBeVisible();
    await page.getByRole("button", { name: "New private tab", exact: true }).click();
    await expect.element(address).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await cancelAddress.click();
    await menu.click();
    await expect.element(menuPanel).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await closeMenuAsOwner();
    await page.getByRole("button", { name: /^Edit address .*Private tab/u }).click();
    await expect.element(address).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    // spec/app/browser/address.md, "Story: Go where I typed"
    const failedUrl = "https://down.example/today";
    const failedAddress = page.getByRole("button", { name: /^Edit address .*down\.example/u });
    world.browser.failing.set("down.example", "unreachable");
    await address.fill(failedUrl);
    await userEvent.keyboard("{Enter}");
    await expect.element(failedAddress).toBeVisible();
    await expect.poll(() => [...world.browser.tabs.values()].some((tab) => tab.private && tab.error !== "")).toBe(true);
    expect(suiteOffer()).toBeUndefined();
    await failedAddress.click();
    expect(suiteOffer()).toBeUndefined();
    await address.fill(privateUrl);
    await userEvent.keyboard("{Enter}");
    await expect.element(page.getByText("private.example.com", { exact: true })).toBeVisible();
    await expect.element(page.getByRole("img", { name: "Secure connection", exact: true })).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await menu.click();
    await expect.element(menuPanel).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await menuPanel.getByRole("button", { name: libraryLabel, exact: true }).click();
    await libraryShown();
    expect(suiteOffer()).toBeUndefined();
    await backToPage.click();
    await page.getByRole("button", { name: "Tabs, 3 open", exact: true }).click();
    await expect.element(page.getByText(loadedTitle, { exact: true })).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await page.getByText(loadedTitle, { exact: true }).click();
    await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
    const withPrivate = visits();
    loadedControls("browser-page", "Tabs");
    await actThin("Tabs");
    await expect.element(page.getByText(privateTitle, { exact: true })).toBeVisible();
    loadedControls("browser-switcher", "Back to page");
    await actThin("Back to page");
    await expect.poll(() => world.browser.shown?.id).toBe(loadedTab);
    expect(visits()).toEqual(withPrivate);

    await actThin("Edit address");
    await expect.element(address).toHaveValue(loadedUrl);
    const retiredField = editor()?.controls[0]?.id ?? "";
    world.browser.readdressFromPage?.(loadedTab, `${loadedUrl}#new-visit`);
    await expect.poll(suiteOffer).toBeUndefined();
    expect(suiteBridge()?.perform(retiredField, "Address from an old visit")).toBe("refused");
    await expect.element(address).toHaveValue(loadedUrl);
    await cancelAddress.click();
    await expect.element(editAddress).toBeVisible();

    const stale = suiteOffer()?.controls[0]?.id ?? "";
    expect(stale).not.toBe("");
    world.browser.navigateFromPage?.(loadedTab, "https://example.com/new-visit");
    await expect.element(page.getByText("/new-visit", { exact: true })).toBeVisible();
    await expect.element(page.getByRole("img", { name: "Secure connection", exact: true })).toBeVisible();
    expect(suiteBridge()?.perform(stale)).toBe("refused");
    loadedControls("browser-page", "Tabs");

    // spec/app/browser/address.md, "Back and forward move through the tab's own pages"
    await openMenu();
    await deviceBack();
    await expect.element(menuPanel).not.toBeInTheDocument();
    await expect.element(page.getByText("/new-visit", { exact: true })).toBeVisible();
    await deviceBack();
    await expect.poll(canGoBack).toBe("false");
    await expect.element(page.getByRole("img", { name: "Secure connection", exact: true })).toBeVisible();
    await actThin("Edit address");
    await expect.element(address).toHaveValue(`${loadedUrl}#new-visit`);
    await actThin("Cancel editing");
    loadedControls("browser-page", "Tabs");

    // spec/app/browser/address.md, "Story: Go where I typed"; spec/app/browser/share.md, "The next load of the page ends the offer for a failed page"
    world.browser.navigateFromPage?.(loadedTab, failedUrl);
    const recovery = () => {
      const offer = suiteOffer();
      expect(offer).toMatchObject({ view: "browser", layer: "browser-failed", controls: [
        { role: "button", label: "Edit address", id: expect.any(String) as unknown },
      ] });
      expect(JSON.stringify(offer)).not.toContain("down.example");
      return offer?.controls[0]?.id;
    };
    await expect.element(page.getByRole("button", { name: "Open in browser", exact: true })).toBeVisible();
    const failedBefore = visits();
    recovery();
    await actThin("Edit address");
    await expect.element(address).toHaveValue(failedUrl);
    expect(JSON.stringify(editor())).not.toContain("down.example");
    await actThin("Address", addressDraft);
    await expect.element(address).toHaveValue(addressDraft);
    editor();
    await actThin("Clear address");
    await expect.element(address).toHaveValue("");
    await actThin("Cancel editing");
    await expect.element(failedAddress).toBeVisible();
    expect([visits(), world.browser.elsewhere]).toEqual([failedBefore, []]);
    const repeatFailure = async () => {
      const previous = visits();
      await userEvent.keyboard("{Enter}");
      await expect.poll(() => visits()).not.toEqual(previous);
      await expect.element(page.getByRole("button", { name: "Open in browser", exact: true })).toBeVisible();
    };
    const oldFailure = recovery() ?? "";
    await failedAddress.click();
    await expect.element(address).toHaveValue(failedUrl);
    await repeatFailure();
    expect(suiteBridge()?.perform(oldFailure)).toBe("refused");
    await actThin("Edit address");
    const staleFailureField = editor()?.controls[0]?.id ?? "";
    await repeatFailure();
    await failedAddress.click();
    await expect.element(address).toHaveValue(failedUrl);
    expect(suiteBridge()?.perform(staleFailureField, "Retired address")).toBe("refused");
    await expect.element(address).toHaveValue(failedUrl);
    await address.fill("https://down.example/login");
    await userEvent.keyboard("{Enter}");
    await expect.element(page.getByText("/login", { exact: true })).toBeVisible();
    await expect.element(page.getByRole("button", { name: "Open in browser", exact: true })).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await failedAddress.click();
    expect(suiteOffer()).toBeUndefined();
    await address.fill(loadedUrl);
    await userEvent.keyboard("{Enter}");
    await expect.element(page.getByRole("img", { name: "Secure connection", exact: true })).toBeVisible();
    loadedControls("browser-page", "Tabs");

    await openMenu();
    const libraryBeforeNavigation = suiteOffer()?.controls.find(({ label }) => label === libraryLabel)?.id ?? "";
    expect(libraryBeforeNavigation).not.toBe("");
    world.browser.navigateFromPage?.(loadedTab, "https://account.example.test/login");
    await expect.element(page.getByRole("button", { name: /^Edit address .*account\.example\.test/u })).toBeVisible();
    expect(suiteBridge()?.perform(libraryBeforeNavigation)).toBe("refused");
    expect(suiteOffer()).toBeUndefined();
    await userEvent.keyboard("{Escape}");
    await expect.element(menuPanel).not.toBeInTheDocument();
    await menu.click();
    await expect.element(menuPanel).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await closeMenuAsOwner();
    await openLibraryAsOwner();
    expect(suiteOffer()).toBeUndefined();
    await backToPage.click();
    await menu.click();
    await findMenu.click();
    await expect.element(findField).toHaveValue("");
    expect(suiteOffer()).toBeUndefined();
    await closeFind.click();
    await page.getByRole("button", { name: /^Edit address .*account\.example\.test/u }).click();
    await expect.element(address).toBeVisible();
    expect(suiteOffer()).toBeUndefined();
    await cancelAddress.click();
    await tabsButton.click();
    await expect.element(backToPage).toBeVisible();
    await expect.element(newTab()).toBeEnabled();
    expect(suiteOffer()).toBeUndefined();
  }, 60_000);

  // spec/app/shell/index.md, "Ask Alpha rises to typing, a sheet or the full screen"; spec/app/notices/toasts.md, "Story: Read a toast before it goes"
  it("layers Home, Ask Alpha, Attach sheet, and Toast", async () => {
    await page.viewport(390, 844);
    const { alpha } = await open(scene(), only("home", "assistant", "notice", "view:Browser", "view:Settings", "settings/account"));
    const notesTile = page.getByRole("button", { name: "Notes" });
    await expect.element(notesTile).toBeVisible();
    await coverLifted(alpha);
    await expect.element(page.getByRole("status", { name: "Loading Alpha" })).not.toBeInTheDocument();

    const notesEl = notesTile.element();
    expect(notesEl.contains(hitAtCenter(notesEl)[0] ?? null)).toBe(true);

    const openConv = page.getByRole("button", { name: "Open conversation" });
    await expect.element(openConv).toBeVisible();
    const openConvEl = openConv.element();
    expect(openConvEl.contains(hitAtCenter(openConvEl)[0] ?? null)).toBe(true);
    await openConv.click();

    await alpha.runtime.runPromise(Effect.flatMap(Shell, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.assistant === "Sheet"))));
    const assistant = document.querySelector<HTMLElement>("section[aria-label='Ask Alpha']");
    expect(assistant?.getAttribute("data-alpha-detent")).toBe("sheet");

    const composer = document.querySelector<HTMLTextAreaElement>("textarea[data-alpha-composer]");
    expect(composer).not.toBeNull();
    expect(hitAtCenter(composer!)).toContain(composer!);

    await alpha.runtime.runPromise(say("Saved change"));
    const toast = page.getByText("Saved change");
    await expect.element(toast).toBeVisible();
    const toastEl = toast.element();
    const toastContainer = toastEl.closest("[data-alpha-toast-region]") ?? toastEl.closest("[role=status]") ?? toastEl;
    expect(hitAtCenter(toastEl)).toContain(toastEl);
    expect(numericZIndex(toastContainer) >= numericZIndex(assistant)).toBe(true);

    const actions = page.getByRole("button", { name: "Chat actions" });
    await actions.click();
    const attachItem = page.getByRole("menuitem", { name: "Attach media" });
    await expect.element(attachItem).toBeVisible();
    expect(hitAtCenter(attachItem.element())).toContain(attachItem.element());
    await attachItem.click();

    const closeAttach = page.getByRole("button", { name: "Close attachments" });
    await expect.element(closeAttach).toBeVisible();
    const attachDialog = document.querySelector<HTMLElement>("[aria-label='Attach files']");
    expect(attachDialog).not.toBeNull();
    expect(hitAtCenter(closeAttach.element())).toContain(closeAttach.element());
    await closeAttach.click();

    await page.getByRole("button", { name: "Expand chat" }).click();
    await alpha.runtime.runPromise(Effect.flatMap(Shell, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.assistant === "Full"))));
    expect(assistant?.getAttribute("data-alpha-detent")).toBe("full");
    const shrink = page.getByRole("button", { name: "Shrink chat" });
    await expect.element(shrink).toBeVisible();
    expect(hitAtCenter(shrink.element())).toContain(shrink.element());

    // spec/app/notices/toasts.md, "A toast that is not held goes in time"
    await later(alpha, 2_000);
    await expect.element(toast).not.toBeInTheDocument();
    // spec/app/settings/index.md, "Story: Find a setting and come back": Account opens over Settings as a page of its own and leaves Ask Alpha in reach, at rest and raised.
    await alpha.runtime.runPromise(Effect.flatMap(Shell, (m) => m.send({ type: "openView", view: "Settings" })));
    const accountRow = page.getByRole("button", { name: /^Account/ });
    await expect.element(accountRow).toBeVisible();
    await accountRow.click();
    await expect.element(page.getByRole("button", { name: "Back to Settings" })).toBeVisible();
    await expect.element(openConv).toBeVisible();
    expect(openConv.element().contains(hitAtCenter(openConv.element())[0] ?? null)).toBe(true);
    await openConv.click();
    await alpha.runtime.runPromise(Effect.flatMap(Shell, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.assistant === "Sheet"))));
    expect(hitAtCenter(composer!)).toContain(composer!);
  });

  // spec/app/files/index.md, "The owner opens a volume, a category, a listed folder, a step of the path, or goes back to the top; a category lists exactly the files of its kind"; spec/app/notices/toasts.md, "Story: Keep an Undo in reach"; spec/app/shell/keyboard.md, "Ask Alpha's footprint is what it covers now and its bar alone, which is never more; while nothing of Ask Alpha shows, the last footprint stays"
  it("opens the Files folder under an Undo toast, which keeps its Undo and sits just below the risen header", async () => {
    await page.viewport(390, 844);
    const { alpha } = await open({ ...scene(), phone: true }, only("home", "view:Files", "notice"));
    await coverLifted(alpha);
    const storage = files.runtime(alpha);
    await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Files" })));
    await until(alpha, storage, Storage, (s) => s.storage.status === "Loaded");
    await page.getByRole("button", { name: "Internal storage" }).click();
    await until(alpha, storage, Storage, (s) => s.listing.status === "Loaded" && s.trail.length === 1);
    let undone = 0;
    await alpha.runtime.runPromise(offer("Deleted Lunch", "notes", 1, Effect.sync(() => { undone += 1; })));
    await expect.element(page.getByText("Deleted Lunch")).toBeVisible();
    const pill = page.getByText("Deleted Lunch").element().closest("[data-host-chrome]");
    const header = document.querySelector("[data-alpha-shell-page] [data-host-chrome]:not([data-alpha-comms-dock]):not([data-host-chrome=bottom])");
    if (!pill || !header) throw new Error("no Undo toast or Files header");

    await expect.poll(() => Math.round(pill.getBoundingClientRect().top - header.getBoundingClientRect().bottom)).toBe(8);

    const toast = pill.getBoundingClientRect();
    const row = [...document.querySelectorAll("[aria-label=Listed] button:not([role=checkbox])")].find((one) => {
      const box = one.getBoundingClientRect();
      return box.top < toast.bottom && box.bottom > toast.top;
    });
    if (!row) throw new Error("the Undo toast covers no listed row");
    const box = row.getBoundingClientRect();
    const tap = { x: toast.left + 8, y: (Math.max(box.top, toast.top) + Math.min(box.bottom, toast.bottom)) / 2 };
    expect(row.contains(document.elementFromPoint(tap.x, tap.y))).toBe(true);
    await userEvent.click(row, { position: { x: tap.x - box.left, y: tap.y - box.top } });
    await until(alpha, storage, Storage, (s) => s.listing.status === "Loaded" && s.trail.length === 2);

    await page.getByRole("button", { name: "Undo" }).click();
    await expect.poll(() => undone).toBe(1);
    await expect.element(page.getByText("Deleted Lunch")).not.toBeInTheDocument();
  });

  // spec/app/shell/keyboard.md, "Ask Alpha's footprint is what it covers now and its bar alone, which is never more; while nothing of Ask Alpha shows, the last footprint stays"
  it("measures the header again when a transition that moved it ends, until the shell lets it go", async () => {
    const root = document.createElement("div");
    root.style.cssText = "position: fixed; inset: 0";
    const shellPage = document.createElement("div");
    shellPage.setAttribute("data-alpha-shell-page", "");
    const header = document.createElement("header");
    header.setAttribute("data-host-chrome", "");
    header.style.cssText = "height: 100px; transition: translate 40ms linear";
    shellPage.append(header);
    root.append(shellPage);
    document.body.append(root);
    const heard: number[] = [];
    const stop = watchChrome(root, (event) => { if (event.type === "headerMeasured") heard.push(event.px); });
    const clearance = () => root.style.getPropertyValue("--alpha-header-clearance");
    const moved = () => new Promise<void>((done) => header.addEventListener("transitionend", () => done(), { once: true }));
    try {
      expect(clearance()).toBe("100px");
      const risen = moved();
      header.style.translate = "0 -20px";
      await risen;
      expect(clearance()).toBe("80px");
      expect(heard).toEqual([100, 80]);

      stop();
      const back = moved();
      header.style.translate = "0 0";
      await back;
      expect(clearance()).toBe("80px");
      expect(heard).toEqual([100, 80]);
    } finally {
      stop();
      root.remove();
    }
  });

  // spec/app/shell/index.md, "Story: Move between Home and the apps"
  it("moves Tab focus across Home and Ask Alpha", async () => {
    await page.viewport(390, 844);
    const { alpha } = await open(scene(), only("home", "assistant"));
    await coverLifted(alpha);

    await expect.element(page.getByRole("button", { name: "Open conversation" })).toBeVisible();
    const visited = new Set<Element>();
    for (let step = 0; step < 6; step += 1) {
      await userEvent.tab();
      if (document.activeElement && document.activeElement !== document.body) {
        visited.add(document.activeElement);
        const rect = document.activeElement.getBoundingClientRect();
        expect(rect.width).toBeGreaterThan(0);
        expect(rect.height).toBeGreaterThan(0);
      }
    }
    expect(visited.size).toBeGreaterThanOrEqual(2);
  });

  // spec/app/assistant/dock.md, "A drag released asks the shell once for where it landed, and keeps a sheet's height"; spec/app/assistant/dock.md, "A press that did not move taps its control once"
  it("expands Ask Alpha via real pointer drag", async () => {
    await page.viewport(390, 844);
    const { alpha } = await open(scene(), only("home", "assistant"));
    await coverLifted(alpha);

    const openConv = page.getByRole("button", { name: "Open conversation" });
    await expect.element(openConv).toBeVisible();
    await openConv.click();
    await alpha.runtime.runPromise(Effect.flatMap(Shell, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.assistant === "Sheet"))));

    const grabber = document.querySelector<HTMLElement>("button[aria-label='Resize chat'], [aria-label='Resize chat']");
    expect(grabber).not.toBeNull();
    await expect.poll(() => hitAtCenter(grabber!).includes(grabber!)).toBe(true);
    const start = centerOf(grabber!);

    grabber!.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true, isPrimary: true, button: 0, clientX: start.x, clientY: start.y, pointerId: 7, pointerType: "touch" }));
    for (const nextY of [Math.max(20, start.y - 80), Math.max(20, start.y - 200), 100, 20]) {
      grabber!.dispatchEvent(new PointerEvent("pointermove", { bubbles: true, isPrimary: true, button: 0, clientX: start.x, clientY: nextY, pointerId: 7, pointerType: "touch" }));
    }
    grabber!.dispatchEvent(new PointerEvent("pointerup", { bubbles: true, isPrimary: true, button: 0, clientX: start.x, clientY: 20, pointerId: 7, pointerType: "touch" }));

    await expect.poll(() => document.querySelector<HTMLElement>("section[aria-label='Ask Alpha']")?.getAttribute("data-alpha-detent")).toBe("full");
  });

  // spec/app/maps/index.md, "Story: Search for a place"
  it("mounts Maps with hit-testable controls", async () => {
    await page.viewport(390, 844);
    const uncaught: string[] = [];
    const onError = (event: ErrorEvent) => { uncaught.push(event.message); };
    window.addEventListener("error", onError);
    try {
      const world = scene();
      const { alpha } = await open(world, only("home", "assistant", "view:Maps"));
      await coverLifted(alpha);
      await page.getByRole("button", { name: "Maps" }).click();
      await expect.element(page.getByRole("button", { name: "Back" })).toBeVisible();

      const back = page.getByRole("button", { name: "Back" }).element();
      expect(hitAtCenter(back)).toContain(back);

      const search = page.getByRole("searchbox", { name: "Search Maps" });
      await expect.element(search, { timeout: 15_000 }).toBeVisible();
      expect(hitAtCenter(search.element())).toContain(search.element());
      expect(document.querySelector("canvas, section[aria-label='Maps'], [role=region][aria-label*='Map'], [data-alpha-map]")).not.toBeNull();
      expect(uncaught).toEqual([]);
    } finally {
      window.removeEventListener("error", onError);
    }
  });
});
