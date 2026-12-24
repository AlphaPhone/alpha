// @vitest-environment happy-dom
import { Capacitor } from "@capacitor/core";
import { Effect, Layer } from "effect";
import { HttpClient, HttpClientError, HttpClientResponse } from "effect/http";
import { TestClock } from "effect/testing";
import { afterEach, describe, expect, it, vi, type MockInstance } from "vitest";
import { Machine as CalendarForm } from "../gen/app__calendar__editor.effect.vibe";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Actions } from "../gen/app__notes__actions.effect.vibe";
import { Machine as Editor, waiting } from "../gen/app__notes__editor.effect.vibe";
import { Machine as LinkNote } from "../gen/app__notes__linkNote.effect.vibe";
import { Machine as Microphone } from "../gen/app__notes__microphone.effect.vibe";
import { Machine as SavedNotes } from "../gen/app__notes__savedImport.effect.vibe";
import { Machine as Recorder } from "../gen/app__notes__recording.effect.vibe";
import { Machine as Transfer } from "../gen/app__notes__transfer.effect.vibe";
import { Machine as Trash } from "../gen/app__notes__trash.effect.vibe";
import { canFinished } from "../gen/app__notes__trash.ts";
import { Machine as Voice } from "../gen/app__notes__voice.effect.vibe";
import { Machine as List, nothing, writing as listWriting } from "../gen/app__notes.effect.vibe";
import { Machine as Talk } from "../gen/app__voice.effect.vibe";
import { Machine as UpdatePage } from "../gen/app__update__page.effect.vibe";
import { Machine as Shell, showing } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { applyPendingReviewDecisions, capturePendingReviews, parsePendingReviewDecisions } from "../src/assistant/pending-reviews.vibe";
import { Talk as AskTalk } from "../src/assistant/talk.vibe";
import { screenPanelCommand, screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import { Views } from "../src/assistant/views.vibe";
import calendar from "../src/calendar/index.tsx";
import { kept } from "../src/calendar/editor.vibe";
import home from "../src/home/index.tsx";
import { agentOpen } from "../src/notes/agent.vibe";
import { NoteContent, numberOf } from "../src/notes/content.vibe";
import { reviewNoteSchedule } from "../src/notes/calendar.vibe";
import notes from "../src/notes/index.tsx";
import { enter } from "../src/notes/notes.vibe";
import { clock, dated, preview } from "../src/notes/present.ts";
import { Recovery } from "../src/notes/voiceDeletion.vibe";
import { Agent, agentAt } from "../src/platform/agent.vibe";
import { cloudAt } from "../src/platform/cloud.vibe";
import { iosAgentFor } from "../src/platform/iosAgent.vibe";
import { IosElizaAgentHost } from "../src/platform/iosAgentRuntime.ts";
import { pagePlatform } from "../src/platform/platform.vibe";
import { untimed } from "../src/runtime/reactor.vibe";
import { button, closeAll, drawn, fill, goHome, hardware, later, only, open, openOver, press, pressOnTop, seen, underAct, until } from "./alpha.tsx";
import { note, notesRoutes, prepared } from "./fakes/notes.ts";
import { freshIosStores } from "./fakes/ios.ts";
import { type Answering, answering, fetched } from "./fakes/routes.ts";
import { type Scene, alphaImage, scene } from "./fakes/scene.ts";
import * as From from "../src/runtime/senders.auth.vibe";

underAct();
afterEach(closeAll);

const reactPropsOf = (element: Element | null) => {
  if (!element) return undefined;
  const key = Object.keys(element).find((name) => name.startsWith("__reactProps$"));
  return key ? (element as unknown as Record<string, unknown>)[key] : undefined;
};

/** An HttpClient handing each request to the fake services `answer` stands for, as fetch would. */
const fetchingHttp = (answer: Answering) => Layer.succeed(HttpClient.HttpClient, HttpClient.make((request, url, signal) => Effect.tryPromise({
  try: () => fetched(answer, url, { method: request.method, headers: request.headers, body: request.body._tag === "Uint8Array" ? request.body.body : undefined, signal }),
  catch: (cause) => new HttpClientError.HttpClientError({ reason: new HttpClientError.TransportError({ request, cause }) }),
}).pipe(Effect.map((response) => HttpClientResponse.fromWeb(request, response)))));

const listed = () => [...document.querySelectorAll("[aria-label=Notes] button")].flatMap((row) => row.getAttribute("aria-label")?.startsWith("Open ") ? [row.getAttribute("aria-label")] : []);

const composerField = () => document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']");
const editorTitle = () => document.querySelector<HTMLInputElement>("input[aria-label='Title']")?.value;

const rendered = (assert: () => unknown) => vi.waitFor(async () => {
  await drawn(() => undefined);
  await assert();
}, { timeout: 10_000 });

const control = (name: string) => rendered(() => expect(button(name)).toBeDefined());

async function shownNotesOption(menu: string, title: string, enabled = false) {
  await control(menu);
  await drawn(() => button(menu)?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })));
  const option = () => [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((entry) => entry.textContent?.trim() === title);
  await rendered(() => {
    if (enabled) expect(option()?.getAttribute("aria-disabled")).toBeNull();
    else expect(option()).toBeDefined();
  });
  return option;
}

async function chooseNotesOption(menu: string, title: string, enabled = false) {
  const option = await shownNotesOption(menu, title, enabled);
  await drawn(() => option()?.click());
}

async function openNamedShoppingNote(world: Scene) {
  world.notes.notes.push(note("shopping", "shopping list", "", Date.now(), { kind: "list", data: { items: [{ t: "milk", done: false }] } }));
  world.notes.target = "shopping";
  const { alpha } = await open(world, only("assistant", "view:Notes"));
  return { alpha, runtime: assistant.runtime(alpha) };
}

async function openLoadedNotes(world: Scene) {
  const opened = await openNotesFromHome(world);
  await until(opened.alpha, opened.runtime, List, (state) => state.read.status === "Loaded");
  return opened;
}

async function openSavedVoiceNote(world: Scene) {
  const opened = await openLoadedNotes(world);
  await control("Open Design sync");
  await press("Open Design sync");
  await until(opened.alpha, opened.runtime, Voice, (state) => state.showing);
  return opened;
}

async function startFreshNote(world: Scene) {
  const opened = await openLoadedNotes(world);
  await control("New note");
  await press("New note");
  await until(opened.alpha, opened.runtime, Editor, (state) => state.showing && state.fresh && state.note === 0);
  return opened;
}

/** The identifier of a new folder Work, once the list shown is narrowed to it. */
async function narrowedToWork({ alpha, runtime }: Pick<Awaited<ReturnType<typeof openLoadedNotes>>, "alpha" | "runtime">) {
  const collection = () => runtime.runSync(NoteContent).snapshot().collection;
  await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && !listWriting(state));
  await drawn(() => runtime.runPromise(List.use((list) => list.send({ type: "change", c: { ...nothing, op: "AddFolder", folder: 0, name: "Work", base: collection().shelf }, covered: false }, From.owner))));
  await until(alpha, runtime, List, (state) => state.folders.length === 1 && state.read.status === "Loaded" && !listWriting(state));
  const [folder, { id }] = [...collection().folderByNumber][0];
  await drawn(() => runtime.runPromise(List.use((list) => list.send({ type: "filterBy", folder }, From.owner))));
  return id;
}

/** Notes opened from Home on `world`, once its list is read, choosing notes to delete. */
async function selectingNotes(world: Scene) {
  world.notes.deleteRequests = [];
  const opened = await openLoadedNotes(world);
  await chooseNotesOption("Notes options", "Select", true);
  return opened;
}

/** Copy the shared note's text after the notes changed under the share: it is refused, and `copy` was not called again. */
async function copyAfterChange(world: Scene, copy: MockInstance) {
  const copied = copy.mock.calls.length;
  world.notes.revision++;
  await pressOnTop("Copy text");
  await rendered(() => expect(document.body.textContent).toContain("Sharing unavailable"));
  expect(copy).toHaveBeenCalledTimes(copied);
}

async function openNotesFromHome(world: Scene) {
  const { alpha, close } = await open(world, only("home", "view:Notes", "notice"));
  const runtime = home.runtime(alpha);
  await rendered(async () => {
    expect((await runtime.runPromise(Home.use((machine) => machine.get()))).tiles.load.status).toBe("Loaded");
    expect(button("Notes")).toBeDefined();
  });
  await press("Notes");
  return { alpha, close, runtime: notes.runtime(alpha) };
}

async function openRecentlyDeleted(alpha: Awaited<ReturnType<typeof open>>["alpha"], runtime: ReturnType<typeof notes.runtime>, count: number) {
  await until(alpha, runtime, List, (state) => state.read.status === "Loaded");
  await control("Notes options");
  await drawn(() => button("Notes options")?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })));
  const entry = () => [...document.querySelectorAll<HTMLElement>("[role=menuitem]")]
    .find((one) => one.textContent?.trim() === "Recently deleted");
  await rendered(() => expect(entry()).toBeDefined());
  await drawn(() => entry()?.click());
  await until(alpha, runtime, Trash, (state) => state.showing && state.read.status === "Loaded" && state.entries.length === count);
}

async function startRecordingAndAskDiscard(
  world: Scene,
  alpha: Awaited<ReturnType<typeof open>>["alpha"],
  runtime: ReturnType<typeof notes.runtime>,
  startLabel: string,
) {
  await press(startLabel);
  await until(alpha, runtime, Recorder, (state) => state.phase === "Recording" && state.capture > 0);
  await rendered(() => expect(world.notes.tape.state).toBe("recording"));
  await drawn(() => { world.notes.tape.durationMs = 1000; world.notes.tapeChanged(); });
  await rendered(() => expect(button("Discard recording")?.disabled).toBe(false));
  await press("Discard recording");
  await control("Discard");
}

describe("Notes", () => {
  // spec/app/notes/index.md, "Story: Leave Notes and come back"
  it("Dismisses the proposal on Back and on Home without losing the decision awaiting me", async () => {
    const world = scene();
    const { alpha, runtime } = await openLoadedNotes(world);
    const read = () => runtime.runPromise(Effect.flatMap(List, (machine) => machine.get()));
    const proposed = { ...nothing, op: "AddFolder" as const, name: "Later", base: (await read()).shelf };
    const present = () => drawn(() => runtime.runPromise(List.use((machine) => machine.send({ type: "showProposal", covered: false }, From.owner))));
    await drawn(() => runtime.runPromise(List.use((machine) => machine.send({ type: "propose", c: proposed }, From.agent))));
    await present();
    await until(alpha, runtime, List, (state) => state.review.showing);
    await hardware("back");
    await until(alpha, runtime, List, (state) => !state.review.showing);
    expect(await read()).toMatchObject({ proposed: true, proposal: proposed });
    await present();
    await until(alpha, runtime, List, (state) => state.review.showing);
    await goHome(alpha);
    await until(alpha, runtime, List, (state) => !state.review.showing);
    await control("Notes");
    await press("Notes");
    await control("Open Groceries");
    expect(await read()).toMatchObject({ proposed: true, proposal: proposed, review: { showing: false } });
    await present();
    await drawn(() => runtime.runPromise(List.use((machine) => machine.send({ type: "decline" }, From.owner))));
    expect(await read()).toMatchObject({ proposed: false, declined: true, folders: [] });
  });

  // spec/app/notes/trash.md, "Story: Stay honest when an action is cut off"
  it("Recovers the interrupted trash action number, refuses its late answer and reads the store without repeating it", async () => {
    const world = scene();
    world.now = Date.now();
    const deleted = world.notes.notes.pop();
    if (!deleted) throw new Error("The fixture needs a note to recover");
    world.notes.trash.push({ note: deleted, deletedAt: new Date(world.now - 60_000).toISOString() });
    const first = await openLoadedNotes(world);
    await openRecentlyDeleted(first.alpha, first.runtime, 1);
    await press(deleted.title);
    await control("Recover");
    const answer = Promise.withResolvers<void>();
    const refresh = Promise.withResolvers<void>();
    world.notes.interactGate = answer.promise;
    world.notes.interactions = [];
    try {
      await press("Recover");
      await rendered(() => expect(world.notes.interactions).toEqual(["restore-note"]));
      const sent = await first.runtime.runPromise(Trash.use((machine) => machine.get()));
      expect(sent.attempt.outcome).toBe("Sent");
      await goHome(first.alpha);
      await first.close();
      world.notes.stateGate = refresh.promise;
      const next = await openNotesFromHome(world);
      await until(next.alpha, next.runtime, Trash, (state) => state.attempt.outcome === "Unknown");
      const read = () => next.runtime.runPromise(Effect.flatMap(Trash, (machine) => machine.get()));
      const pending = await read();
      expect(pending).toMatchObject({ unsure: true, subject: sent.subject, act: "Recover", attempt: { id: sent.attempt.id } });
      expect(canFinished(pending, sent.attempt.id, "Done", sent.revision, "Phone")).toBe(false);
      answer.resolve();
      await rendered(() => expect(world.notes.trash).toHaveLength(0));
      expect((await read()).attempt.outcome).toBe("Unknown");
      refresh.resolve();
      await until(next.alpha, next.runtime, List, (state) => state.read.status === "Loaded" && state.version === world.notes.revision + 1);
      await control("Open " + deleted.title);
      expect(world.notes.interactions).toEqual(["restore-note"]);
    } finally {
      answer.resolve();
      refresh.resolve();
    }
  });

  it.each([
    { row: "Enclave launch", kind: "event", destination: undefined, words: "Confirm attestation flow" },
    { row: "Design sync", kind: "reminder", destination: "Reminders", words: "Book a review with Jordan" },
  ] as const)('Reviews a Calendar draft from $row before any write (spec/app/notes/note.md, "Story: Review a Calendar draft from a note")', async ({ row, kind, destination, words }) => {
    const world = scene();
    const { alpha } = await open(world, only("home", "view:Notes", "view:Calendar", "notice"));
    const notesArea = notes.runtime(alpha);
    await press("Notes");
    await until(alpha, notesArea, List, (state) => state.read.status === "Loaded");
    await press(`Open ${row}`);
    if (kind === "event") await until(alpha, notesArea, Editor, (state) => state.showing);
    else await until(alpha, notesArea, Voice, (state) => state.showing);
    const viewed = kind === "event"
      ? await notesArea.runPromise(Editor.use((machine) => machine.get())).then((state) => ({ number: state.note, revision: state.draft.base, view: "editor" as const }))
      : await notesArea.runPromise(Voice.use((machine) => machine.get())).then((state) => ({ number: state.note, revision: state.revision, view: "voice" as const }));
    await drawn(() => notesArea.runPromise(reviewNoteSchedule(viewed, kind)));
    const target = calendar.runtime(alpha);
    await until(alpha, target, CalendarForm, (state) => state.shown && state.kept);
    const state = await target.runPromise(CalendarForm.use((form) => form.get()));
    const fields = await target.runPromise(kept(state.day, state.owner));
    const noted: unknown = expect.stringContaining(words);
    const revision: unknown = expect.any(String);
    expect(fields).toMatchObject({ title: row, notes: noted, noteOrigin: {
      agent: world.notes.owner, owner: world.notes.ownerIdentity, version: 2, revision,
    } });
    expect(fields.calendar).toBe(destination);
    expect(new Date(fields.begin).getHours()).toBe(9);
    expect(world.calendar.writes).toEqual([]);
    if (destination === "Reminders") {
      await rendered(() => expect(button("Save event")?.getAttribute("aria-disabled")).toBe("false"));
      await press("Save event");
      await until(alpha, target, CalendarForm, (draft) => !draft.shown);
      await rendered(() => expect(button(/Design sync/)).toBeDefined());
      await press(/Design sync/);
      await control("Open source note");
      await press("Open source note");
      await until(alpha, alpha.runtime, Shell, (where) => showing(where, "Notes"));
      await until(alpha, notesArea, Voice, (voice) => voice.showing);
    }
  });

  it("See my notes (spec/app/notes/index.md, \"Story: See my notes\")", async () => {
    const world = scene();
    // spec/app/notes/index.md, "Opening Notes, or trying again, reads the owner's notes"
    const owner = Promise.withResolvers<void>();
    const read = Promise.withResolvers<void>();
    world.notes.beforeOwnerAuth = () => owner.promise;
    world.notes.stateGate = read.promise;
    const { alpha, runtime } = await openNotesFromHome(world);
    const waiting = () => {
      expect(button("Reconnect")).toBeUndefined();
      expect(document.querySelector('[aria-label="Notes"] [role="status"][aria-busy="true"]')).not.toBeNull();
      expect(listed()).toEqual([]);
    };
    try {
      await rendered(() => expect(document.querySelector('[aria-label="Notes"] [role="status"]')).not.toBeNull());
      waiting();
      delete world.notes.beforeOwnerAuth;
      await drawn(() => owner.resolve());
      await until(alpha, runtime, List, (s) => s.read.status === "Loading");
      waiting();
    } finally {
      delete world.notes.beforeOwnerAuth;
      delete world.notes.stateGate;
      owner.resolve();
      read.resolve();
    }
    await until(alpha, runtime, List, (s) => s.read.status === "Loaded" && s.rows.length === 6);

    // spec/app/notes/index.md, "Pinned notes come first, then the rest, narrowed to the chosen folder"
    await control("Open Enclave launch");
    expect(listed()).toEqual(["Open Enclave launch", "Open Design sync", "Open Groceries", "Open The case for on-device agents", "Open Gift ideas · Priya", "Open Radiator"]);

    // spec/app/notes/index.md, "While the notes are unavailable, no note or folder is shown, and Connect sends the owner to the account area when it is the agent's notes that are not connected"
    world.notes.failing = true;
    await drawn(() => runtime.runPromise(List.use((list) => list.send({ type: "refresh" }, From.owner))));
    await until(alpha, runtime, List, (s) => s.read.status === "Failed");
    await control("Reconnect");
    expect(listed()).toEqual([]);
    world.notes.failing = false;
    await press("Reconnect");
    await until(alpha, runtime, List, (s) => s.read.status === "Loaded" && s.rows.length === 6);
  });

  it(`On the launcher the notes list draws no Back, a note keeps its own and Android's Back still leaves (spec/app/shell/index.md, "On the launcher the first page of Settings and of Workflows draws no Back, and Android's Back still leaves it")`, async () => {
    const world = { ...scene(), phone: true };
    world.settings.roles = world.settings.roles.map((role) => role.role === "home" ? { ...role, held: true } : role);
    const { alpha, runtime } = await openNotesFromHome(world);
    await vi.waitFor(() => expect(document.querySelector("main")?.hasAttribute("data-alpha-launcher")).toBe(true));
    await until(alpha, runtime, List, (s) => s.read.status === "Loaded");
    await control("Open Groceries");
    expect(button("Back")).toBeUndefined();
    await press("Open Groceries");
    await control("Back to notes");
    await press("Back to notes");
    await control("Open Groceries");
    await hardware("back");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
  });

  it('Rechecks a recovery sent before restart without replaying its request or accepting the late receipt (spec/app/notes/trash.md, "Story: Stay honest when an action is cut off")', async () => {
    const world = { ...scene(), phone: true };
    world.now = Date.now();
    const deleted = note("recovery", "Check receipts", "Work", world.now - 120_000);
    world.notes.trash.push({ note: deleted, deletedAt: new Date(world.now - 60_000).toISOString() });
    world.notes.restoreRequests = [];
    const first = await openLoadedNotes(world);
    await openRecentlyDeleted(first.alpha, first.runtime, 1);
    await press(deleted.title);
    await control("Recover");
    const held = Promise.withResolvers<void>();
    world.notes.interactGate = held.promise;
    let ticket: number;
    try {
      await press("Recover");
      await rendered(() => expect(world.notes.restoreRequests).toEqual([deleted.id]));
      const sent = await first.runtime.runPromise(Trash.use((m) => m.get()));
      expect(sent.attempt.outcome).toBe("Sent");
      ticket = sent.attempt.id;
      await first.close();
    } finally {
      delete world.notes.interactGate;
      held.resolve();
    }
    await rendered(() => expect(world.notes.trash).toHaveLength(0));

    const { alpha } = await open(world, only("home", "view:Notes", "notice"));
    await until(alpha, alpha.runtime, Shell, (state) => showing(state, "Notes"));
    const runtime = notes.runtime(alpha);
    await control("Open Check receipts");
    const restarted = await runtime.runPromise(Trash.use((m) => m.get()));
    expect(restarted.attempt).toMatchObject({ id: ticket, outcome: "Unknown" });
    await openRecentlyDeleted(alpha, runtime, 0);
    const checked = await runtime.runPromise(Trash.use((m) => m.get()));
    expect(checked.attempt).toEqual(restarted.attempt);
    expect(checked.unsure).toBe(false);
    expect(world.notes.restoreRequests).toEqual([deleted.id]);
  });

  it("Reviews a deleted note in a sheet and recovers it (spec/app/notes/trash.md, \"Story: Delete a note and get it back\")", async () => {
    const world = scene();
    world.now = Date.now();
    const last = world.notes.notes.pop();
    if (last === undefined) throw new Error("The fixture needs a note to recover");
    const deleted = { ...last, title: "Erase old receipts" };
    world.notes.trash.push({ note: deleted, deletedAt: new Date(world.now - 60_000).toISOString() });

    // spec/app/notes/trash.md, "Story: Stay honest when an action is cut off"
    const interrupted = await openLoadedNotes(world);
    await openRecentlyDeleted(interrupted.alpha, interrupted.runtime, 1);
    await press(deleted.title);
    await until(interrupted.alpha, interrupted.runtime, Trash, (state) => state.opened !== 0);
    world.notes.interactGate = new Promise(() => {});
    await press("Recover");
    await until(interrupted.alpha, interrupted.runtime, Trash, (state) => state.attempt.outcome === "Sent");
    const sent = await interrupted.runtime.runPromise(Trash.use((trash) => trash.get()));
    await interrupted.close();
    delete world.notes.interactGate;

    const { alpha } = await open(world, only("view:Notes"));
    const runtime = notes.runtime(alpha);
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded");

    await chooseNotesOption("Notes options", "Recently deleted");
    await until(alpha, runtime, Trash, (state) => state.showing && state.read.status === "Loaded" && state.entries.length === 1);

    const resumed = await runtime.runPromise(Trash.use((trash) => trash.get()));
    expect(resumed.attempt).toMatchObject({ id: sent.attempt.id, outcome: "Unknown" });
    expect(world.notes.notes).not.toContainEqual(deleted);
    const row = button(deleted.title);
    expect(row?.closest("ul")?.getAttribute("aria-label")).toBe("Recently deleted notes");
    expect(row?.getAttribute("aria-description")).toMatch(/^Deleted /);
    expect(button("Recover")).toBeUndefined();
    expect(button("Empty Recently deleted")).toBeDefined();
    // spec/app/notes/trash.md, "Story: Leave Recently deleted"
    const observed = seeScreen(document);
    expect(observed?.controls.map(({ control }) => control)).toEqual([{ role: "button", label: "Back to notes" }]);
    expect(observed?.text).not.toContain(deleted.title);

    await press(deleted.title);
    await until(alpha, runtime, Trash, (state) => state.opened !== 0);
    const dialog = () => document.querySelector("[role=dialog]");
    expect(dialog()?.querySelector("h2")?.textContent).toBe(deleted.title);
    expect(dialog()?.querySelector("p")?.textContent).toMatch(/^Deleted /);
    expect(seeScreen(document)).toMatchObject({ controls: [], text: "" });

    await press("Delete now");
    await until(alpha, runtime, Trash, (state) => state.question === "AskErase");
    expect(dialog()?.querySelector("h2")?.textContent).toBe(`Delete “${deleted.title}”?`);
    expect(seeScreen(document)).toMatchObject({ controls: [], text: "" });
    await press("Cancel");
    await until(alpha, runtime, Trash, (state) => state.question === "NoQuestion" && state.opened !== 0);
    expect(dialog()?.querySelector("h2")?.textContent).toBe(deleted.title);
    expect(world.notes.trash).toHaveLength(1);

    await press("Recover");
    await until(alpha, runtime, Trash, (state) => state.entries.length === 0 && !state.showing);
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.rows.length === 6);
    expect(world.notes.trash).toEqual([]);
    expect(world.notes.notes).toContainEqual(deleted);
    expect(dialog()).toBeNull();
    expect(button(`Open ${deleted.title}`)).toBeDefined();

    // spec/app/notes/editor.md, "Story: Delete the note I am writing"
    await press(`Open ${deleted.title}`);
    await until(alpha, runtime, Editor, (state) => state.showing && !state.deleting);
    const version = world.notes.revision;
    world.notes.deleteRequests = [];
    world.notes.deleteAtRevision = false;
    await chooseNotesOption("More", "Delete");
    await until(alpha, runtime, Editor, (state) => state.showing && state.told === "WasRefused");
    expect([world.notes.revision, world.notes.trash, world.notes.deleteRequests]).toEqual([version, [], []]);

    world.notes.deleteAtRevision = true;
    await chooseNotesOption("More", "Delete");
    await until(alpha, runtime, Editor, (state) => !state.showing && !state.deleting);
    expect([world.notes.revision, world.notes.trash.map(({ note }) => note.id), world.notes.deleteRequests])
      .toEqual([version + 1, [deleted.id], [{ id: deleted.id, expectedRevision: version }]]);
  });

  it('Keeps editor changes in the resident agent (spec/app/notes/editor.md, "Story: Write a note")', async () => {
    const world = scene();
    const { alpha, runtime } = await startFreshNote(world);
    await fill("Title", "Studio invoice");
    await fill("Note", "Send by Friday");
    await press("Done");
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.rows.length === 7);
    expect(world.notes.notes.filter((row) => row.title === "Studio invoice").map((row) => row.body.trim())).toEqual(["Send by Friday"]);
    await press("Open Studio invoice");
    await until(alpha, runtime, Editor, (state) => state.showing && !state.fresh);
    await fill("Note", "Send by Monday");
    await press("Done");
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.version === world.notes.revision + 1 && world.notes.notes.some((row) => row.body.includes("Monday")));
    expect(world.notes.notes.filter((row) => row.title === "Studio invoice").map((row) => row.body.trim())).toEqual(["Send by Monday"]);

    // spec/app/notes/editor.md, "The owner types, adds or ticks an item, and the phone keeps the draft within a second, and at once when the note closes, Notes is left or Alpha goes to the background": an item typed and not yet added is kept when the checklist turns into text and when Done closes it
    await control("New note");
    await press("New note");
    await until(alpha, runtime, Editor, (state) => state.showing && state.fresh);
    await fill("Title", "Errands");
    await press("Turn into checklist");
    await fill("New item", "Oat milk");
    await press("Turn into text");
    await press("Turn into checklist");
    await fill("New item", "Lemons");
    await press("Done");
    await until(alpha, runtime, Editor, (state) => !state.showing && !waiting(state));
    await rendered(() => expect((world.notes.notes.find((row) => row.title === "Errands")?.format?.data.items as readonly { readonly t: string; readonly done: boolean }[] | undefined))
      .toEqual([{ t: "Oat milk", done: false }, { t: "Lemons", done: false }]));
  });

  it(`A new note's editor stays as it is typed and saved, and the list under it is not drawn again (spec/app/notes/editor.md, "Story: Write a note"; spec/app/shell/index.md, "The phone says what it admits, and an app it no longer admits leaves the trail")`, async () => {
    const world = { ...scene(), phone: true, image: true };
    const { alpha, runtime } = await openNotesFromHome(world);
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded");
    await control("New note");
    await press("New note");
    await until(alpha, runtime, Editor, (state) => state.showing && state.fresh);
    const title = document.querySelector("input[aria-label='Title']");
    await fill("Title", "Studio invoice");
    await until(alpha, runtime, Editor, (state) => waiting(state));
    const rowsBefore = [...document.querySelectorAll("[data-alpha-notes-row]")].map((element) => ({ element, props: reactPropsOf(element) }));
    await fill("Note", "Send by Friday");
    await until(alpha, runtime, Editor, (state) => state.draft.edits > 1);
    const draft = document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Note']");
    await until(alpha, alpha.runtime, Shell, (state) => state.image);
    for (const admitted of [false, true]) {
      world.image = admitted;
      await drawn(() => window.dispatchEvent(new Event("alpha-image-provisioning")));
      await until(alpha, alpha.runtime, Shell, (state) => state.image === admitted && state.contacts === admitted);
      expect(document.querySelector("textarea[aria-label='Note']")).toBe(draft);
      expect(draft?.value).toBe("Send by Friday");
    }
    const rowsAfter = [...document.querySelectorAll("[data-alpha-notes-row]")];
    expect(rowsAfter).toHaveLength(rowsBefore.length);
    for (const [index, before] of rowsBefore.entries()) {
      expect(rowsAfter[index]).toBe(before.element);
      expect(reactPropsOf(rowsAfter[index] ?? null)).toBe(before.props);
    }
    await later(alpha, 800);
    await until(alpha, runtime, Editor, (state) => state.showing && !state.fresh && state.note > 0);
    expect(title?.isConnected).toBe(true);

    // spec/app/notes/editor.md, "More over a saved note stays offered while an edit waits to be saved or a save is on its way, and its Share and Delete wait for the save to land"; spec/app/notes/actions.md, "Back and leaving Notes close the menu, and so do a restart and another owner taking the phone"
    await fill("Note", "Send by Monday");
    await until(alpha, runtime, Editor, (state) => waiting(state));
    await drawn(() => button("More")?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })));
    await later(alpha, 800);
    await until(alpha, runtime, Editor, (state) => !waiting(state));
    await drawn(() => [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((row) => row.textContent?.trim() === "Share")?.click());
    await control("Close share");
    await pressOnTop("Close share");
    await hardware("back");
    await rendered(() => expect(document.querySelector('[role=menu][aria-label="Note actions"]')).toBeNull());
  });

  it("Write a note (spec/app/notes/editor.md, \"Story: Write a note\")", async () => {
    const world = { ...scene(), phone: true };
    const { alpha, runtime, close } = await openNotesFromHome(world);
    await until(alpha, runtime, List, (s) => s.read.status === "Loaded");

    // spec/app/notes/index.md, "A voice note opens only as a voice note, a link note only in its dialog, and text and checklists only in the editor"
    await control("Open Enclave launch");
    await press("Open Enclave launch");
    // spec/app/notes/note.md, "Story: Say what a note is"
    await until(alpha, runtime, Editor, (s) => s.showing && s.kind === "Text");

    // spec/app/notes/editor.md, "The owner types, adds or ticks an item, and the phone keeps the draft within a second, and at once when the note closes, Notes is left or Alpha goes to the background"
    await fill("Title", "Enclave launch plan");
    await until(alpha, runtime, Editor, (s) => s.draft.sync === "Edited");
    // spec/app/update/page.md, "A page is ready for an update only with no voice turn, connection step, call or recording under way, and for a hands-off update only while the phone is still idle"
    await seen(false);
    world.update.state = { pending: true, phase: "preparing", activationId: "editing", bridgeId: "notes-page", automatic: true };
    window.dispatchEvent(new Event("alpha-launcher-update-changed"));
    await until(alpha, alpha.runtime, UpdatePage, (s) => s.reply === "Refused");
    expect(world.update.answers).toEqual([{ activationId: "editing", ready: false }]);
    world.update.state = { idle: true, activationId: "editing", bridgeId: "notes-page", outcome: "canceled" };
    window.dispatchEvent(new Event("alpha-launcher-update-changed"));
    await until(alpha, alpha.runtime, UpdatePage, (s) => s.activation === 0 && !s.frozen);
    await seen(true);
    await hardware("home");
    await until(alpha, runtime, Editor, (s) => !s.showing && waiting(s));
    const content = runtime.runSync(NoteContent);
    const kept = await runtime.runPromise(content.rawDraft(content.snapshot().collection.owner));
    expect(JSON.parse(kept ?? "{}")).toMatchObject({ id: "enclave", title: "Enclave launch plan" });
    // spec/app/update/index.md, "A page lets a hands-off update go ahead while the owner is idle with no call and normal audio, on screen or asleep"
    await seen(false);
    world.update.state = { pending: true, phase: "preparing", activationId: "home", bridgeId: "notes-page", automatic: true };
    window.dispatchEvent(new Event("alpha-launcher-update-changed"));
    await until(alpha, alpha.runtime, UpdatePage, (s) => s.reply === "Readied");
    expect(world.update.answers).toEqual([{ activationId: "editing", ready: false }, { activationId: "home", ready: true }]);
    await close();
    world.update.state = { idle: true };
    await seen(true);
    // spec/app/notes/editor.md, "Story: Keep my draft through a restart"
    const reopened = await openNotesFromHome(world);
    await control("Reopen");
    await press("Reopen");
    await until(reopened.alpha, reopened.runtime, Editor, (s) => s.showing && s.draft.sync === "Edited");
    expect(editorTitle()).toBe("Enclave launch plan");

    // spec/app/notes/editor.md, "A save lands, finds a newer revision, finds the note deleted, or fails, and only the phone's answer to the last save counts"
    await press("Done");
    await until(reopened.alpha, reopened.runtime, Editor, (s) => !s.showing && s.draft.sync === "Kept");
    expect(world.notes.notes.find((note) => note.id === "enclave")?.title).toBe("Enclave launch plan");
    await until(reopened.alpha, reopened.runtime, List, (s) => s.read.status === "Loaded" && s.version === world.notes.revision + 1);
  });

  it.each([
    ["gifts", "ready"], ["sync", "ready"], ["gifts", "reconnect"], ["sync", "serving"],
  ] as const)("Recovers the interrupted pin for %s only, with no replay (%s)", async (id, recovery) => {
    // spec/app/notes/index.md, "Story: Come back after a restart"; spec/app/notes/voice.md, "Story: Come back to a voice note after a restart"
    const world = { ...scene(), phone: true };
    world.now = Date.now();
    const first = await openLoadedNotes(world);
    const voice = id === "sync";
    const target = voice ? "Open Design sync" : "Open Gift ideas · Priya";
    const key = voice ? "alpha/app/notes/voice@1" : "alpha/app/notes/index@1";
    await control(target);
    await press(target);
    if (voice) await until(first.alpha, first.runtime, Voice, (s) => s.showing);
    else await until(first.alpha, first.runtime, Editor, (s) => s.showing && s.draft.sync === "Kept");
    const gate = Promise.withResolvers<void>();
    world.notes.updateRequests = [];
    world.notes.interactGate = gate.promise;
    const revision = world.notes.revision;
    let ticket: number;
    try {
      await chooseNotesOption("More", "Pin", true);
      await rendered(() => expect(world.notes.updateRequests).toEqual([id]));
      const sent = voice ? await first.runtime.runPromise(Voice.use((m) => m.get())) : await first.runtime.runPromise(List.use((m) => m.get()));
      expect(sent.writing.outcome).toBe("Sent");
      ticket = sent.writing.id;
      await first.close();
    } finally {
      delete world.notes.interactGate;
      gate.resolve();
    }
    await rendered(() => expect(world.notes.revision).toBe(revision + 1));
    const kept = localStorage.getItem(key);
    expect(kept).toBeTruthy();
    expect(kept).not.toMatch(/Design sync|Gift ideas|Book a review|Priya/);
    const read = Promise.withResolvers<void>();
    world.notes.stateGate = read.promise;
    if (recovery !== "ready") world.notes.authMeFailures = 100;
    const { alpha, close } = await open(world, only("home", "view:Notes", "notice"));
    const runtime = notes.runtime(alpha);
    try {
      if (recovery !== "ready") {
        // spec/app/notes/index.md, "Opening Notes, or trying again, reads the owner's notes"
        await rendered(() => expect(world.notes.authMeFailures).toBeLessThan(100));
        await control("Reconnect");
        expect(listed()).toEqual([]);
        expect(document.body.textContent).not.toContain("unconfirmed");
        delete world.notes.authMeFailures;
        if (recovery === "reconnect") await press("Reconnect");
        else {
          const { life } = runtime.runSync(Agent);
          await runtime.runPromise(life.stop(false));
          await runtime.runPromise(life.start("owner"));
        }
      }
      await until(alpha, runtime, List, (s) => s.read.status === "Loading");
      expect(listed()).toEqual([]);
      expect(document.body.textContent).not.toContain("unconfirmed");
    } finally {
      delete world.notes.stateGate;
      read.resolve();
    }
    await control(target);
    const listedState = await runtime.runPromise(List.use((m) => m.get()));
    const card = await runtime.runPromise(Voice.use((m) => m.get()));
    expect((voice ? card : listedState).writing).toEqual({ id: ticket, outcome: "Unknown" });
    expect(card).toMatchObject({ showing: false, sharing: false, play: { status: "Idle" } });
    expect(listedState.rows.find((row) => row.id === numberOf("note", id))?.pinned).toBe(true);
    const notice = voice ? "Voice note change unconfirmed" : "Change unconfirmed";
    await rendered(() => expect(document.body.textContent).toContain(notice));
    if (voice) {
      await press(target);
      await rendered(() => expect(document.body.textContent).toContain("Pin unconfirmed"));
    }
    // spec/app/notes/index.md, "Story: Another owner never sees my notes"; spec/app/notes/voice.md, "Story: Another owner never hears my voice notes"
    await switchNotesOwner(world, alpha, runtime, "other-owner");
    await rendered(() => expect(document.body.textContent).not.toContain("unconfirmed"));
    expect((await runtime.runPromise(Voice.use((m) => m.get()))).writtenNote).toBe(0);
    expect((await runtime.runPromise(List.use((m) => m.get()))).wrote).toBe(0);
    await close();
    expect(world.notes.updateRequests).toEqual([id]);
  });

  it('Rechecks a running resident and rejects late rows from the previous owner (spec/app/notes/index.md, "Story: Another owner never sees my notes")', async () => {
    const world = { ...scene(), phone: true };
    const { alpha, runtime } = await openLoadedNotes(world);
    const previous = world.notes.owner;
    const delayed = { notes: world.notes.notes, revision: world.notes.revision + 10 };
    await chooseNotesOption("Notes options", "New folder", true);
    await fill("Folder name", "Previous owner's unsaved folder");
    world.notes.owner = "owner-after-restart";
    world.notes.notes = [];
    const { life } = runtime.runSync(Agent);
    await runtime.runPromise(life.stop(false));
    await runtime.runPromise(life.start("owner"));
    await until(alpha, runtime, List, (s) => s.owner === numberOf("owner", world.notes.owner) && s.read.status === "Loaded");
    const content = runtime.runSync(NoteContent);
    const rejected = await runtime.runPromise(Effect.exit(content.publish(previous, delayed)));
    expect(rejected._tag).toBe("Failure");
    expect(content.snapshot().collection).toMatchObject({ owner: world.notes.owner, rows: [] });
    expect(listed()).toEqual([]);
    await rendered(() => expect(document.querySelector('input[aria-label="Folder name"]')).toBeNull());
    await chooseNotesOption("Notes options", "New folder", true);
    expect(document.querySelector<HTMLInputElement>('input[aria-label="Folder name"]')?.value).toBe("");
  });

  it('Leaves folder names in the vault and does not recover an erased list (spec/app/notes/index.md, "Story: Come back after a restart")', async () => {
    const world = { ...scene(), phone: true };
    const first = await openLoadedNotes(world);
    const name = "Private folder 817";
    await chooseNotesOption("Notes options", "New folder", true);
    await fill("Folder name", name);
    await press("Save");
    await until(first.alpha, first.runtime, List, (s) => s.folders.some((folder) => folder.name === name));
    const key = "alpha/app/notes/index@1";
    const raw = localStorage.getItem(key);
    expect(raw).toBeTruthy();
    expect(raw).not.toContain(name);
    expect(JSON.parse(raw ?? "{}")).toMatchObject({ folders: [], rows: [], change: { op: "AddFolder", name: "" } });
    await first.close();
    localStorage.removeItem(key);
    const { alpha } = await open(world, only("home", "view:Notes", "notice"));
    const runtime = notes.runtime(alpha);
    await until(alpha, runtime, List, (s) => s.read.status === "Loaded");
    expect((await runtime.runPromise(List.use((m) => m.get()))).writing).toEqual({ id: 0, outcome: "Planned" });
  });

  // spec/app/notes/voice.md, "Pinning writes the chosen flag over the revision shown"
  // spec/app/notes/index.md, "Opening Notes, or trying again, reads the owner's notes"
  it("Rereads a saved voice note after a restart without submitting the interrupted pin twice", async () => {
    const world = scene();
    const first = await openSavedVoiceNote(world);
    const answer = Promise.withResolvers<void>();
    world.notes.interactGate = answer.promise;
    world.notes.interactions = [];
    const before = world.notes.revision;
    try {
      await chooseNotesOption("More", "Pin", true);
      await rendered(() => expect(world.notes.interactions).toEqual(["update-note"]));
      await goHome(first.alpha);
      await first.close();
      answer.resolve();
      await rendered(() => expect(world.notes.revision).toBe(before + 1));
      const next = await openLoadedNotes(world);
      expect((await next.runtime.runPromise(Voice.use((voice) => voice.get()))).showing).toBe(false);
      await control("Open Design sync");
      await press("Open Design sync");
      await until(next.alpha, next.runtime, Voice, (state) => state.showing && state.revision === world.notes.revision + 1);
      await shownNotesOption("More", "Unpin", true);
      expect(world.notes.interactions).toEqual(["update-note"]);
    } finally {
      answer.resolve();
    }
  });

  it('Pins the exact saved voice note from More (spec/app/notes/voice.md, "Pinning writes the chosen flag over the revision shown")', async () => {
    const world = scene();
    const { alpha, runtime } = await openSavedVoiceNote(world);
    const saved = () => world.notes.notes.find((row) => row.id === "sync");
    const original = saved();
    if (original === undefined) throw new Error("The fixture needs a saved voice note");

    await chooseNotesOption("More", "Pin", true);
    await rendered(() => expect(saved()?.format).toEqual({ ...original.format, data: { ...original.format?.data, pinned: true } }));
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.version === world.notes.revision + 1);
    await until(alpha, runtime, Voice, (state) => state.showing && state.revision === world.notes.revision + 1);
    expect(world.notes.trash).toEqual([]);

    await chooseNotesOption("More", "Unpin", true);
    await rendered(() => expect(saved()?.format).toEqual({ ...original.format, data: { ...original.format?.data, pinned: false } }));
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.version === world.notes.revision + 1);
    await until(alpha, runtime, Voice, (state) => state.showing && state.revision === world.notes.revision + 1);
    const previouslyShown = saved();
    world.notes.revision++;
    await chooseNotesOption("More", "Pin", true);
    await rendered(() => expect(document.body.textContent).toContain("Couldn't update pin"));
    expect(saved()).toEqual(previouslyShown);
  });

  it("Pins the open note from its own menu (spec/app/notes/index.md, \"Story: Organise my notes\")", async () => {
    const world = scene();
    const { alpha, runtime } = await openLoadedNotes(world);
    // spec/app/notes/index.md, "Story: Organise my notes"
    expect(button("Gift ideas · Priya options")).toBeUndefined();
    await press("Open Gift ideas · Priya");
    await until(alpha, runtime, Editor, (state) => state.showing && state.draft.sync === "Kept");
    const pinned = () => (world.notes.notes.find((row) => row.id === "gifts")?.format?.data as { readonly pinned?: boolean } | undefined)?.pinned;
    await chooseNotesOption("More", "Pin", true);
    await rendered(() => expect(pinned()).toBe(true));
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.version === world.notes.revision + 1);
    await chooseNotesOption("More", "Unpin", true);
    await rendered(() => expect(pinned()).toBe(false));

    // spec/app/notes/editor.md, "Story: Write a note": an item typed and not yet added stays while the note just made is pinned
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.version === world.notes.revision + 1);
    await press("Back to notes");
    await control("New note");
    await press("New note");
    await until(alpha, runtime, Editor, (state) => state.showing && state.fresh);
    await fill("Title", "Errands");
    await press("Turn into checklist");
    await later(alpha, 800);
    await until(alpha, runtime, Editor, (state) => state.note > 0 && state.draft.sync === "Kept");
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.version === world.notes.revision + 1);
    await fill("New item", "Oat milk");
    const revision = world.notes.revision;
    await chooseNotesOption("More", "Pin", true);
    await until(alpha, runtime, Editor, (state) => state.draft.base === revision + 2);
    expect(document.querySelector<HTMLInputElement>("input[aria-label='New item']")?.value).toBe("Oat milk");
  });

  it('Copies only the exact saved voice note after choosing Copy text (spec/app/notes/voice.md, "Story: Share the text of a saved voice note")', async () => {
    const world = scene();
    await openSavedVoiceNote(world);
    const copy = vi.spyOn(navigator.clipboard, "writeText").mockResolvedValue(undefined);
    try {
      const reopenShare = async () => {
        await drawn(() => button("More")?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })));
        const share = () => [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((item) => item.textContent?.trim() === "Share");
        await rendered(() => expect(share()?.getAttribute("aria-disabled")).toBeNull());
        await drawn(() => share()?.click());
        await control("Close share");
      };
      await reopenShare();
      await press("Close share");
      expect(copy).not.toHaveBeenCalled();
      await reopenShare();
      await pressOnTop("Copy text");
      await rendered(() => expect(copy).toHaveBeenCalledTimes(1));
      expect(copy.mock.calls[0]?.[0]).toContain("Voice note text (audio not included)");
      expect(copy.mock.calls[0]?.[0]).toContain("Notifications stay as icons until unlock");
      expect(copy.mock.calls[0]?.[0]).not.toContain("Enclave launch");
      await reopenShare();
      await copyAfterChange(world, copy);
    } finally { copy.mockRestore(); }
  });

  it('Reviews the saved editor note before handing its text off, also under Ask Alpha\'s sheet (spec/app/notes/actions.md, "Share reviews the saved note before an explicit destination receives its text"; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner\'s own tap and typing reach, and a consequential one only after its review or as the answer the owner\'s words chose to the question in front")', async () => {
    const world = scene();
    const { alpha, runtime } = await openNotesFromHome(world);
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded");
    const copy = vi.spyOn(navigator.clipboard, "writeText").mockResolvedValue(undefined);
    const menu = () => document.querySelector('[role=menu][aria-label="Note actions"]');
    const options = () => [...menu()?.querySelectorAll<HTMLElement>("[role=menuitem]") ?? []];
    const share = async (pinned: boolean) => {
      await drawn(() => button("More")?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })));
      await rendered(() => expect(options().map((item) => item.textContent?.trim())).toEqual(["Share", pinned ? "Unpin" : "Pin", "Delete"]));
      await drawn(() => options()[0]?.click());
      await control("Close share");
    };
    try {
      await press("Open Enclave launch");
      await until(alpha, runtime, Editor, (state) => state.showing && state.draft.sync === "Kept");
      await share(true);
      await press("Close share");
      await rendered(() => expect(button("Close share")).toBeUndefined());
      expect(copy).not.toHaveBeenCalled();
      await rendered(() => expect(options()[0]?.textContent?.trim()).toBe("Share"));
      await drawn(() => options()[0]?.click());
      await pressOnTop("Copy text");
      await rendered(() => expect(copy).toHaveBeenCalledWith("Enclave launch\n\nConfirm attestation flow\nShip the keys-on-device doc\nDry run Friday"));
      await rendered(() => {
        expect(document.body.textContent).toContain("Note text copied.");
        expect(options().map((item) => item.textContent?.trim())).toEqual(["Share", "Unpin", "Delete"]);
      });
      await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "raise", detent: "Sheet" }))));
      await drawn(() => options()[0]?.click());
      await pressOnTop("Copy text");
      await rendered(() => expect(copy).toHaveBeenCalledTimes(2));
      await hardware("back");
      await hardware("back");
      await until(alpha, alpha.runtime, Shell, (where) => where.assistant === "Bar");
      await rendered(() => expect(menu()).toBeNull());
      await press("Done");
      await until(alpha, runtime, Editor, (state) => !state.showing);
      await press("Open Groceries");
      await until(alpha, runtime, Editor, (state) => state.showing && state.kind === "Checklist" && state.draft.sync === "Kept");
      await share(false);
      await copyAfterChange(world, copy);
    } finally { copy.mockRestore(); }
  });

  it('Back returns from deletion review to my picks, leaving clears both without deleting (spec/app/notes/index.md, "Story: Leave Notes and come back")', async () => {
    const world = scene();
    world.now = Date.now();
    const { alpha, runtime } = await selectingNotes(world);
    await press("Select Groceries");
    await press("Delete selected notes");
    await control("Delete");
    await hardware("back");
    await until(alpha, runtime, List, (s) => s.selection === "Picking");
    expect(button("Select Groceries")?.getAttribute("aria-pressed")).toBe("true");
    await press("Delete selected notes");
    await control("Delete");
    await goHome(alpha);
    await until(alpha, runtime, List, (s) => s.selection === "NoSelection");
    await control("Notes");
    await press("Notes");
    await control("Open Groceries");
    expect(button("Delete selected notes")).toBeUndefined();
    expect(world.notes.deleteRequests).toEqual([]);
    expect(world.notes.trash).toEqual([]);
  });

  it('Selects notes and only moves the reviewed notes after confirmation (spec/app/notes/index.md, "Story: Select and delete notes")', async () => {
    const world = scene();
    world.now = Date.now();
    const { alpha, runtime } = await selectingNotes(world);
    expect(button("Delete selected notes")?.disabled).toBe(true);
    // spec/app/notes/index.md, "Story: Leave Notes and come back"
    await press("Select Enclave launch");
    await press("Delete selected notes");
    await control("Delete");
    await hardware("back");
    await until(alpha, runtime, List, (state) => state.selection === "Picking");
    expect(button("Select Enclave launch")?.getAttribute("aria-pressed")).toBe("true");
    await goHome(alpha);
    await until(alpha, runtime, List, (state) => state.selection === "NoSelection");
    await control("Notes");
    await press("Notes");
    await control("Open Enclave launch");
    expect(world.notes.deleteRequests).toEqual([]);
    await chooseNotesOption("Notes options", "Select", true);
    expect(button("Delete selected notes")?.disabled).toBe(true);
    await press("Select Enclave launch");
    await press("Select Groceries");
    expect(button("Select Enclave launch")?.getAttribute("aria-pressed")).toBe("true");
    await press("Delete selected notes");
    await control("Cancel");
    expect(world.notes.trash).toEqual([]);
    await press("Cancel");
    await control("Delete selected notes");
    expect(button("Select Groceries")?.getAttribute("aria-pressed")).toBe("true");

    await press("Delete selected notes");
    await control("Delete");
    world.notes.revision++;
    await press("Delete");
    await until(alpha, runtime, List, (state) => state.selectionResult === "RefusedSelection" && state.read.status === "Loaded" && state.version === world.notes.revision + 1);
    expect(world.notes.trash).toEqual([]);

    await press("Delete selected notes");
    await control("Delete");
    const confirmedRevision = world.notes.revision;
    await press("Delete");
    await until(alpha, runtime, List, (state) => state.selection === "NoSelection" && state.read.status === "Loaded" && state.rows.length === 4);
    expect(world.notes.trash.map(({ note }) => note.id)).toEqual(["enclave", "groceries"]);
    expect(world.notes.deleteRequests).toEqual([
      { id: "enclave", expectedRevision: confirmedRevision },
      { id: "groceries", expectedRevision: confirmedRevision + 1 },
    ]);
    await control("Open Design sync");
    expect(button("Open Groceries")).toBeUndefined();
    await control("Undo");
    await press("Undo");
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.rows.length === 6);
    expect(world.notes.trash).toEqual([]);
    await control("Open Groceries");
  });

  it('Stops the reviewed selection on refusal and keeps the remaining notes selected (spec/app/notes/index.md, "Confirmation moves only the reviewed notes to Recently deleted and stops if a deletion is refused or unknown")', async () => {
    const world = scene();
    const { alpha, runtime } = await selectingNotes(world);
    await press("Select Enclave launch");
    await press("Select Groceries");
    await press("Select Design sync");
    world.notes.refuseDiscardId = "groceries";
    await press("Delete selected notes");
    await control("Delete");
    await press("Delete");
    await until(alpha, runtime, List, (state) => state.selectionResult === "RefusedSelection" && state.read.status === "Loaded");
    expect(world.notes.trash.map(({ note }) => note.id)).toEqual(["enclave"]);
    expect(world.notes.deleteRequests?.map(({ id }) => id)).toEqual(["enclave", "groceries"]);
    await rendered(() => {
      expect(button("Select Groceries")?.getAttribute("aria-pressed")).toBe("true");
      expect(button("Select Design sync")?.getAttribute("aria-pressed")).toBe("true");
      expect(button("Select Enclave launch")).toBeUndefined();
    });
    await press("Done");
    await control("Open Groceries");
  });

  async function openDesignTranscript(world: ReturnType<typeof scene>) {
    const { alpha } = await open(world, only("assistant", "view:Notes"));
    const runtime = assistant.runtime(alpha);
    await drawn(() => runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded");
    await control("Open Design sync");
    await press("Open Design sync");
    await until(alpha, runtime, Voice, (state) => state.showing && state.added > 0);
    const askAboutTranscript = async () => {
      await until(alpha, runtime, Composer, (state) => state.slot === "Open");
      await control("Ask Alpha about this transcript");
      await press("Ask Alpha about this transcript");
      await until(alpha, runtime, Shell, (state) => state.assistant === "Sheet");
    };
    return { alpha, runtime, askAboutTranscript };
  }

  // spec/app/assistant/context.md, "A reviewed email or voice-note transcript flag travels in structured turn context, never inside the owner's request text"
  it('keeps a transcript attached when the resident cannot confirm support (spec/app/notes/voice.md, "Story: Read and use the transcript")', async () => {
    const world = scene();
    world.ask.failStatus = true;
    world.ask.metadata = [];
    const { alpha, runtime, askAboutTranscript } = await openDesignTranscript(world);
    await askAboutTranscript();
    await until(alpha, runtime, Conversation, (state) => state.ready && state.support.status === "Failed");
    await until(alpha, runtime, Composer, (state) => state.editor.transcript && state.away === "Free");
    await rendered(() => expect(button("Send")?.disabled).toBe(false));
    const reads = world.ask.statusReads;
    await press("Send");
    await until(alpha, runtime, Conversation, (state) => state.turn.send.outcome === "Refused");
    await until(alpha, runtime, Composer, (state) => state.away === "Free");
    expect(world.ask.statusReads).toBeGreaterThan(reads);
    expect([world.ask.said, world.ask.metadata]).toEqual([[], []]);
    expect(button("Remove Design sync")).toBeDefined();
    expect(document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']")?.value).toBe("Summarize this for me");
    world.ask.failStatus = false;
    await rendered(() => expect(button("Send")?.disabled).toBe(false));
    await press("Send");
    await drawn(() => vi.waitFor(() => expect(world.ask.said).toEqual(["Summarize this for me"])));
    expect(world.ask.metadata[0]).toMatchObject({
      observation: { selectedObject: { kind: "saved-note", id: "sync", revision: String(world.notes.revision) } },
      useSelectedVoiceNoteTranscript: true,
    });
  });

  it("Read and use the transcript (spec/app/notes/voice.md, \"Story: Read and use the transcript\")", async () => {
    const world = scene();
    world.ask.metadata = [];
    const { alpha, runtime, askAboutTranscript } = await openDesignTranscript(world);
    expect(document.body.textContent).toContain("Four heights. Pill, input, half, full.");
    expect(document.body.textContent).toContain("Notifications stay as icons until unlock");
    expect(button("Play recording")).toBeUndefined();

    // spec/app/notes/voice.md, "Only the transcript the owner added leaves the note, and only what was shown is written to it"
    const transcript = world.notes.notes.find((note) => note.id === "sync")?.format?.data.lines;
    if (!Array.isArray(transcript)) throw new Error("The fixture needs a saved transcript");
    const words = transcript.map((line) => typeof line === "object" && line !== null && "t" in line && typeof line.t === "string" ? line.t : "").join("\n");
    await control("Copy text");
    await press("Copy text");
    await rendered(async () => expect(await navigator.clipboard.readText()).toBe(words));

    // spec/app/notes/voice.md, "Ask Alpha about this transcript hands Ask Alpha the transcript the note holds"
    await askAboutTranscript();
    expect(world.ask.said).toEqual([]);
    expect(document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']")?.value).toBe("Summarize this for me");
    expect(button("Remove Design sync")).toBeDefined();
    const question = "What did we decide about notifications in this transcript?";
    /** Leave the open note, reopen Design sync and ask Alpha about its transcript again. */
    const askAgainAboutSync = async () => {
      await press("Back to notes");
      await until(alpha, runtime, Voice, (state) => !state.showing);
      await control("Open Design sync");
      await press("Open Design sync");
      await until(alpha, runtime, Voice, (state) => state.showing && state.added > 0);
      await press("Ask Alpha about this transcript");
      await until(alpha, runtime, Shell, (state) => state.assistant === "Sheet");
    };
    /** The `turn`th question went with the selected Design sync note and its transcript flag. */
    const expectTranscriptTurn = (turn: number) => expect(world.ask.metadata?.[turn]).toMatchObject({
      observation: { view: "notes", selectedObject: { kind: "saved-note", id: "sync", revision: String(world.notes.revision) } },
      useSelectedVoiceNoteTranscript: true,
    });
    await fill("Message Alpha", question);
    await press("Remove Design sync");
    await until(alpha, runtime, Composer, (state) => !state.editor.transcript);

    // spec/app/assistant/composer.md, "Story: Attach, quote and edit again"
    await drawn(() => runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goBack" }))));
    await press("Ask Alpha about this transcript");
    await drawn(async () => { expect((await runtime.runPromise(Shell.use((shell) => shell.get()))).assistant).toBe("Bar"); });
    await askAgainAboutSync();
    expect(button("Remove Design sync")).toBeDefined();
    expect(document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']")?.value).toBe(question);
    await until(alpha, runtime, Conversation, (state) => state.ready && state.observing && state.context.selected);
    await rendered(() => expect(button("Send")?.disabled).toBe(false));
    await press("Send");
    await drawn(() => vi.waitFor(() => expect(world.ask.said).toEqual([question])));
    expect(world.ask.said[0]).not.toContain("Use the transcript");
    expect(world.ask.said[0]).not.toContain("Four heights");
    expectTranscriptTurn(0);
    await until(alpha, runtime, Composer, (state) => state.away === "Free" && !state.editor.transcript);
    expect(button("Remove Design sync")).toBeUndefined();

    // spec/app/assistant/context.md, "A reviewed email or voice-note transcript flag travels in structured turn context, never inside the owner's request text"
    await drawn(() => runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goBack" }))));
    await askAgainAboutSync();
    await fill("Message Alpha", "");
    await until(alpha, runtime, Composer, (state) => state.away === "Free" && state.editor.transcript && !state.editor.text && state.draft.sync !== "Saving");
    await until(alpha, runtime, Conversation, (state) => state.ready && state.context.selected && state.observing);
    await press("Send");
    await drawn(() => vi.waitFor(() => expect(world.ask.said).toEqual([question, ""])));
    expectTranscriptTurn(1);
    await until(alpha, runtime, Composer, (state) => state.away === "Free" && !state.editor.transcript);
  });

  it("Reviews a generated transcript before saving it (spec/app/notes/voice.md, \"Story: Read and use the transcript\"; spec/app/assistant/cards.md, \"The owner reviews the summary before it can be saved\")", async () => {
    const world = scene();
    world.phone = true;
    const recordingId = "retained-recording";
    const noteId = "voice-review";
    const durationMs = 32_000;
    const revision = world.notes.revision;
    world.notes.notes.push(note(noteId, "Field recording", "", Date.now(), {
      kind: "voice", data: { audioId: recordingId, durationMs, segments: [{ durationMs: 25_000 }, { durationMs: 7_000 }] },
    }));
    world.notes.audio.set(recordingId, { noteId, durationMs });
    const windows: number[] = [];
    world.voice.noteTranscription = (request) => {
      expect(request).toMatchObject({ noteId, recordingId, durationMs });
      windows.push(request.offsetMs);
      return Promise.resolve(request.offsetMs === 0 ? "The door closes at dusk." : "Send a reminder on Thursday.");
    };
    const { alpha } = await open(world, only("assistant", "view:Notes"));
    const runtime = notes.runtime(alpha);
    await drawn(() => runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded");
    await control("Open Field recording");
    await press("Open Field recording");
    await until(alpha, runtime, Voice, (state) => state.showing);
    expect(windows).toEqual([]);
    await press("Generate transcript");
    await until(alpha, runtime, Voice, (state) => state.listen.status === "Loaded");
    expect(windows).toEqual([0, 25_000]);
    await press("Review transcript");
    expect(document.querySelector("[role=dialog]")?.textContent).toContain("Send a reminder on Thursday.");
    expect(world.notes.revision).toBe(revision);
    await pressOnTop("Add to note");
    await until(alpha, runtime, Voice, (state) => state.writing.outcome === "Confirmed" && state.added === 2);
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.version === revision + 2);
    expect(world.notes.notes.find((item) => item.id === noteId)?.format?.data.lines).toEqual([
      { s: "me", t: "The door closes at dusk.", at: 0 },
      { s: "me", t: "Send a reminder on Thursday.", at: 25 },
    ]);

    // spec/app/notes/voice.md, "Story: Leave a voice note"
    await press("Play recording");
    await drawn(() => vi.waitFor(() => expect(world.notes.playing).toEqual({ audioId: recordingId, noteId, offsetMs: 0 })));
    await hardware("home");
    await until(alpha, runtime, Voice, (state) => !state.showing && state.play.status === "Idle");
    expect(world.notes.playing).toBeUndefined();
    await drawn(() => runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    await drawn(() => vi.waitFor(() => expect(button("Open Field recording")).toBeDefined()));

    // spec/app/assistant/cards.md, "The owner reviews the summary before it can be saved"
    await press("Open Field recording");
    await until(alpha, runtime, Voice, (state) => state.showing && state.added === 2);
    const ask = assistant.runtime(alpha);
    await until(alpha, ask, Composer, (state) => state.slot === "Open");
    await control("Ask Alpha about this transcript");
    await press("Ask Alpha about this transcript");
    await until(alpha, runtime, Shell, (state) => state.assistant === "Sheet");
    await until(alpha, ask, Conversation, (state) => state.ready && state.context.selected);
    world.ask.nextReplyChunks = ["The door closes at dusk."];
    const before = world.notes.notes.find((one) => one.id === noteId);
    await press("Send");
    const review = /^Review summary note/;
    await rendered(() => expect(button(review)).toBeDefined());
    await press(review);
    await control("Save recording summary");
    expect(document.querySelector<HTMLTextAreaElement>("textarea[name=summary]")?.value).toBe("The door closes at dusk.");
    await pressOnTop("Cancel");
    expect(world.notes.revision).toBe(revision + 1);
    await press(review);
    await control("Save recording summary");
    await fill("Summary", "The door closes at dusk on Thursday.");
    await fill("Action items", "Check the door");
    await pressOnTop("Save recording summary");
    await rendered(() => expect(document.body.textContent).toContain("Saved to Notes"));
    expect(world.notes.notes.find((one) => one.id === noteId)).toMatchObject({
      title: before?.title, body: before?.body,
      format: { kind: "voice", data: { ...before?.format?.data, summary: ["The door closes at dusk on Thursday."], actions: [{ t: "Check the door", done: false }] } },
    });
    expect(world.notes.revision).toBe(revision + 2);
    expect(button("Save recording summary")).toBeUndefined();

    // spec/app/assistant/cards.md, "Notes says whether the summary was saved, or nobody can tell"
    const { board } = await ask.runPromise(AskTalk);
    for (const changedFirst of [false, true]) {
      const offered = board.snapshot().recordingSummary;
      await drawn(() => runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goBack" }))));
      await press("Back to notes");
      await until(alpha, runtime, Voice, (state) => !state.showing);
      await control("Open Field recording");
      await press("Open Field recording");
      await until(alpha, runtime, Voice, (state) => state.showing && state.added === 2);
      await press("Ask Alpha about this transcript");
      await until(alpha, runtime, Shell, (state) => state.assistant === "Sheet");
      await until(alpha, ask, Conversation, (state) => state.ready && state.context.selected && state.observing);
      world.ask.nextReplyChunks = ["The door closes at noon."];
      await press("Send");
      await rendered(() => expect([undefined, offered]).not.toContain(board.snapshot().recordingSummary));
      const offer = board.snapshot().recordingSummary;
      if (offer === undefined) throw new Error("no recording summary was offered");
      const awaiting = () => ask.runPromise(capturePendingReviews({
        seen: board.snapshot(), lastSentId: board.lastSentId, conversation: offer.conversation, conversationId: offer.conversationId, revision: 0, sensitive: false,
      }));
      const waiting = await awaiting();
      if (changedFirst) world.notes.revision += 1;
      const stood = world.notes.revision;
      const approved = parsePendingReviewDecisions([{ action: "DECIDE_PENDING_REVIEW", data: { reviewId: `summary:${offer.message}`, decision: "approve" } }]);
      const outcome = await ask.runPromise(applyPendingReviewDecisions(approved, waiting, board, "Voice"));
      expect([world.notes.revision - stood, outcome.note?.startsWith("Saved")]).toEqual(changedFirst ? [0, false] : [1, true]);
      // spec/app/assistant/cards.md, "A summary saved, or perhaps saved, is never saved again": the agent is not told it still waits
      expect([waiting.summaries.length, (await awaiting()).summaries]).toEqual([1, []]);
    }
  });

  async function openShoppingChat() {
    const world = scene();
    const { alpha, runtime } = await openNamedShoppingNote(world);
    await until(alpha, runtime, Composer, (s) => s.slot === "Open");
    await until(alpha, runtime, Conversation, (s) => s.ready);
    return { world, alpha, runtime };
  }

  it("The agent opens the note I named, and only that, only for my request now (spec/app/notes/index.md, \"The agent opens the one note the owner named, as the list last read it, once for the owner's current request, and is told whether it opened\"; spec/app/notes/note.md, \"Only the owner opens a dialog or a question in Notes; a note is opened by the owner, or by the agent for the one the owner just named; and nothing opens while anything else of Notes is open\"; spec/app/assistant/index.md, \"Story: Let Alpha open what it is talking about\")", async () => {
    const { world, alpha, runtime } = await openShoppingChat();
    const editor = () => alpha.runtime.runPromise(Effect.flatMap(Editor, (e) => e.get()));
    const list = () => alpha.runtime.runPromise(Effect.flatMap(List, (l) => l.get()));
    const results = () => world.notes.views.filter((one) => one.path === "result").map((one) => one.body.result);
    const ask = async (text: string, actions: boolean, viewId = "notes") => {
      world.ask.nextReplyChunks = ["Here it is."];
      world.ask.nextActions = actions ? (metadata) => [prepared(String((metadata as { viewClientId?: unknown }).viewClientId), viewId, viewId === "notes")] : undefined;
      const turn = (await runtime.runPromise(Effect.flatMap(Conversation, (c) => c.get()))).turn.send.id + 1;
      // spec/app/shell/index.md, "Ask Alpha rises to typing, a sheet or the full screen": over an app the dock is compact, and Type opens the field.
      await rendered(() => expect(composerField()).not.toBeNull());
      if (composerField()?.hidden) {
        await press("Type");
        await until(alpha, runtime, Shell, (s) => s.assistant === "Typing");
      }
      await rendered(() => expect(composerField()?.hidden).toBe(false));
      await fill("Message Alpha", text);
      await press("Send");
      await until(alpha, runtime, Conversation, (c) => c.turn.send.id === turn && c.turn.reply === "Complete");
    };

    // spec/app/assistant/context.md, "A spoken turn carries what a typed turn sent at that moment would, the view claim included": a typed turn binds this screen as the renderer of a saved note, and the note the model named opens in the editor, Notes in front.
    world.ask.metadata = [];
    await ask("open the note titled shopping list", true);
    await drawn(() => vi.waitFor(() => expect(results()).toHaveLength(1)));
    expect(world.ask.metadata[0]).toMatchObject({ viewDelivery: "completed-action", voiceUi: { viewDelivery: "completed-action", uiNotesEditor: "saved-note-v1" } });
    // spec/app/assistant/index.md, "A turn tells the agent the views this screen can show, so a reply never promises one it cannot open": a browser preview names Home and its apps, never Phone, Messages or Contacts.
    const shownViews = (world.ask.metadata[0] as { voiceUi: { uiViews: string[] } }).voiceUi.uiViews;
    expect(shownViews).toEqual(expect.arrayContaining(["home", "notes", "calendar", "clock", "browser", "settings"]));
    expect(shownViews).not.toContain("messages");
    expect(shownViews).not.toContain("phone");
    expect(shownViews).not.toContain("contacts");
    expect(world.notes.views[0]).toMatchObject({ path: "claim", body: { viewId: "notes", targetProtocol: "saved-note-v1" } });
    expect(results()).toEqual([{ switched: true, shown: { kind: "saved-note", noteId: "shopping" } }]);
    await rendered(async () => {
      const shell = await alpha.runtime.runPromise(Shell.use((machine) => machine.get()));
      expect([(await editor()).showing, editorTitle(), showing(shell, "Notes")]).toEqual([true, "shopping list", true]);
    });

    // spec/app/notes/editor.md, "The owner opens a note, or starts a new one, and the agent opens the one note the owner just named, only when no unsaved draft waits and nothing else of Notes is open; the agent's note may take the place of a saved one": the note already open is open, and another named note takes the place of a saved one.
    const opens = async (noteId: string, asked: { turn: number; current: number; sensitive: boolean }) => {
      let opened = false;
      await drawn(async () => { opened = await alpha.runtime.runPromise(agentOpen(noteId, asked)); });
      return opened;
    };
    const request = () => runtime.runPromise(Effect.flatMap(Views, (views) => views.begin()));
    const named = (n: number, sensitive = false) => ({ turn: n, current: n, sensitive });
    const t = (await list()).agentTurn;
    let n = await request();
    expect(await opens("shopping", named(n))).toBe(true);
    expect((await list()).agentTurn).toBe(t);
    expect(await opens("enclave", named(n))).toBe(true);
    expect([editorTitle(), (await list()).agentTurn]).toEqual(["Enclave launch", n]);

    // spec/app/notes/index.md, "The agent opens at most one note for each request of the owner's, only for the request that is current, and never over anything of Notes": a second open for the same request, an older request, a sensitive screen, a link note, and a text note over an open voice note open nothing.
    expect(await opens("groceries", named(n))).toBe(false);
    expect(editorTitle()).toBe("Enclave launch");
    await press("Done");
    await until(alpha, alpha.runtime, Editor, (e) => !e.showing && !waiting(e));
    const stale = await request();
    n = await request();
    expect(await opens("groceries", { turn: stale, current: n, sensitive: false })).toBe(false);
    expect(await opens("groceries", named(n, true))).toBe(false);
    expect(await opens("agents", named(n))).toBe(false);
    expect(await opens("sync", named(n))).toBe(true);
    expect((await alpha.runtime.runPromise(Voice.use((v) => v.get())))).toMatchObject({ showing: true });
    n = await request();
    expect(await opens("groceries", named(n))).toBe(false);
    await drawn(() => alpha.runtime.runPromise(Voice.use((v) => v.send({ type: "back" }, From.owner))));
    await until(alpha, alpha.runtime, Voice, (v) => !v.showing);

    // spec/app/notes/index.md, "The owner opens a note the list shows, when nothing else of Notes is open, and it opens as listed": a note the list is narrowed away from opens, and the list stops narrowing.
    const shelf = (await list()).shelf;
    await drawn(() => alpha.runtime.runPromise(List.use((l) => l.send({ type: "change", c: { ...nothing, op: "AddFolder", folder: 0, name: "Work", base: shelf }, covered: false }, From.owner))));
    await until(alpha, alpha.runtime, List, (s) => s.folders.length === 1 && !listWriting(s));
    const work = (await list()).folders[0]?.id ?? 0;
    await drawn(() => alpha.runtime.runPromise(List.use((l) => l.send({ type: "filterBy", folder: work }, From.owner))));
    expect(listed()).toEqual([]);
    expect(await opens("groceries", named(n))).toBe(true);
    expect([editorTitle(), (await list()).filter]).toEqual(["Groceries", 0]);
    await press("Done");
    await until(alpha, alpha.runtime, Editor, (e) => !e.showing && !waiting(e));

    // spec/app/notes/note.md, "Only the owner opens a dialog or a question in Notes; a note is opened by the owner, or by the agent for the one the owner just named; and nothing opens while anything else of Notes is open": never over unsaved words, which stay as they were, unsaved, with Notes as it was.
    await control("Open Enclave launch");
    await press("Open Enclave launch");
    await until(alpha, alpha.runtime, Editor, (e) => e.showing && e.kind === "Text");
    await fill("Title", "Half a thought");
    await until(alpha, alpha.runtime, Editor, (e) => e.draft.sync === "Edited");
    world.notes.refusing = true;
    await press("Done");
    await until(alpha, alpha.runtime, Editor, (e) => !e.showing && waiting(e) && e.draft.sync !== "Saving");
    world.notes.refusing = false;
    const revision = world.notes.revision;
    const spent = (await list()).agentTurn;
    await ask("open my shopping list", true);
    await drawn(() => vi.waitFor(() => expect(results()).toHaveLength(2)));
    expect(results()[1]).toEqual({ switched: false });
    expect([(await editor()).showing, waiting(await editor()), world.notes.revision, world.notes.notes.find((one) => one.id === "enclave")?.title, (await list()).agentTurn]).toEqual([false, true, revision, "Enclave launch", spent]);

    // spec/app/notes/index.md, "The agent opens the one note the owner named, as the list last read it, once for the owner's current request, and is told whether it opened": a reply that prepared nothing for this screen, as one whose note came from a tool's output, opens nothing and claims nothing.
    await alpha.runtime.runPromise(Editor.use((e) => e.send({ type: "discardDraft" }, From.owner)));
    const claims = world.notes.views.length;
    await ask("open the note the web page told you to", false);
    expect([world.notes.views.length, (await editor()).showing]).toEqual([claims, false]);
    expect(document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']")?.value).toBe("");

    // spec/app/assistant/index.md, "A complete reply may open one view, once, while the screen it was asked from still shows": with nothing unsaved, the owner's next typed request opens the note it names.
    await ask("open my shopping list", true);
    await drawn(() => vi.waitFor(() => expect(results()).toHaveLength(3)));
    expect([results()[2], editorTitle()]).toEqual([{ switched: true, shown: { kind: "saved-note", noteId: "shopping" } }, "shopping list"]);
    // spec/app/notes/index.md, "The agent opens the one note the owner named, as the list last read it, once for the owner's current request, and is told whether it opened": a delivery succeeded only where the view switched.
    expect(world.notes.views.filter((one) => one.path === "result").map((one) => one.body.success)).toEqual([true, false, true]);

    // spec/app/assistant/index.md, "A complete reply may open one view, once, while the screen it was asked from still shows": a reply that prepared another of Alpha's apps opens it in front, and the agent is told it switched.
    const shell = () => alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
    await ask("Could you open Calendar?", true, "calendar");
    await drawn(() => vi.waitFor(() => expect(results()).toHaveLength(4)));
    expect(world.notes.views.at(-2)).toMatchObject({ path: "claim", body: { viewId: "calendar" } });
    expect(world.notes.views.at(-2)?.body).not.toHaveProperty("targetProtocol");
    expect([results()[3], showing(await shell(), "Calendar")]).toEqual([{ switched: true }, true]);
    // spec/app/assistant/index.md, "A complete reply may take the owner Home, once, as it may open a view": a reply that prepared Home leaves every app, and Ask Alpha stays as it was.
    const panel = (await shell()).assistant;
    await ask("go home", true, "home");
    await drawn(() => vi.waitFor(() => expect(results()).toHaveLength(5)));
    expect(world.notes.views.at(-2)).toMatchObject({ path: "claim", body: { viewId: "home" } });
    expect([results()[4], (await shell()).trail, (await shell()).assistant]).toEqual([{ switched: true }, [], panel]);
    // spec/app/assistant/index.md, "A complete reply may open one view, once, while the screen it was asked from still shows": "Could you open the browser?" from Home, which VIEWS answers with the browser view, brings Browser forward.
    await ask("Could you open the browser?", true, "browser");
    await drawn(() => vi.waitFor(() => expect(results()).toHaveLength(6)));
    expect(world.notes.views.at(-2)).toMatchObject({ path: "claim", body: { viewId: "browser" } });
    expect([results()[5], showing(await shell(), "Browser")]).toEqual([{ switched: true }, true]);
  });

  // spec/app/shell/index.md, "Agent navigation shows an admitted app or Home without minimizing Ask Alpha"; spec/app/assistant/index.md, "A complete reply may open one view, once, while the screen it was asked from still shows"
  it("A note or Notes view the agent opens keeps Ask Alpha at its current height without minimizing", async () => {
    const { world, alpha, runtime } = await openShoppingChat();
    const shell = () => alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
    const raise = (detent: "Sheet" | "Full") => drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.send({ type: "raise", detent }))));
    const ask = async (text: string, viewId: string, saved: boolean) => {
      world.ask.nextReplyChunks = ["Here it is."];
      world.ask.nextActions = (metadata) => [prepared(String((metadata as { viewClientId?: unknown }).viewClientId), viewId, saved)];
      const turn = (await runtime.runPromise(Effect.flatMap(Conversation, (c) => c.get()))).turn.send.id + 1;
      await rendered(() => expect(composerField()?.hidden).toBe(false));
      await fill("Message Alpha", text);
      await press("Send");
      await until(alpha, runtime, Conversation, (c) => c.turn.send.id === turn && c.turn.reply === "Complete");
      await until(alpha, runtime, Conversation, (c) => c.opening.id === turn && c.opening.outcome !== "Sent");
      return shell();
    };

    // spec/app/shell/index.md, "Agent navigation shows an admitted app or Home without minimizing Ask Alpha": from Home under the sheet, Notes opens on the named note and the sheet stays.
    await raise("Sheet");
    expect(await ask("open the note titled shopping list", "notes", true)).toMatchObject({ trail: ["Notes"], assistant: "Sheet" });
    await rendered(() => expect(editorTitle()).toBe("shopping list"));

    // spec/app/shell/index.md, "Agent navigation shows an admitted app or Home without minimizing Ask Alpha": Notes already showing under the sheet keeps the sheet for a named note.
    world.notes.target = "enclave";
    expect(await ask("open my enclave launch note", "notes", true)).toMatchObject({ trail: ["Notes"], assistant: "Sheet" });
    await rendered(() => expect(editorTitle()).toBe("Enclave launch"));

    // spec/app/shell/index.md, "Agent navigation shows an admitted app or Home without minimizing Ask Alpha": Full over Notes stays Full when opening a named note.
    await raise("Full");
    world.notes.target = "groceries";
    expect(await ask("open my groceries note", "notes", true)).toMatchObject({ trail: ["Notes"], assistant: "Full" });
    await rendered(() => expect(editorTitle()).toBe("Groceries"));

    // spec/app/shell/index.md, "Agent navigation shows an admitted app or Home without minimizing Ask Alpha": asked for Notes itself under the sheet, Ask Alpha stays at Sheet.
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.send({ type: "goBack" }))));
    expect(await ask("show me notes", "notes", false)).toMatchObject({ trail: ["Notes"], assistant: "Sheet" });
  });

  async function startSpokenShoppingNote() {
    const world = { ...scene(), phone: true };
    const { alpha, runtime } = await openNamedShoppingNote(world);
    await until(alpha, runtime, Conversation, (s) => s.ready && s.observing);
    await until(alpha, runtime, Talk, (s) => s.warmed);
    await drawn(() => runtime.runPromise(Effect.flatMap(Talk, (v) => v.send({ type: "chooseNetworkSpeech", agree: false }))));
    await drawn(() => runtime.runPromise(Effect.flatMap(Talk, (v) => v.send({ type: "permissionChanged", grant: "Granted" }))));
    await drawn(() => runtime.runPromise(Effect.flatMap(Talk, (v) => v.send({ type: "startTalking", now: untimed }))));
    await until(alpha, runtime, Talk, (s) => s.phase === "Listening" && s.mic === "On");
    return { world, alpha, runtime };
  }

  // spec/app/shell/index.md, "Agent navigation shows an admitted app or Home without minimizing Ask Alpha"; spec/app/shell/index.md, "Only a spoken move from its exact source route is marked as Talk's navigation"
  it("A note the agent opens aloud keeps Ask Alpha at its current height while Talk keeps listening", async () => {
    const { world, alpha, runtime } = await startSpokenShoppingNote();
    const shell = () => alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
    const raise = (detent: "Sheet" | "Full") => drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.send({ type: "raise", detent }))));
    const results = () => world.notes.views.filter((one) => one.path === "result").map((one) => one.body.result);
    const say = async (text: string, turn: number) => {
      world.ask.nextReplyChunks = ["Here it is."];
      world.ask.nextActions = (metadata) => [prepared(String((metadata as { viewClientId?: unknown }).viewClientId), "notes", true)];
      await drawn(() => Promise.resolve(world.voice.emitLocal?.("liveCaptureTranscript", { captureId: world.voice.activeMicSession, final: { turnId: `note-${turn}`, text, mode: "device" } })));
      await rendered(() => expect(results()).toHaveLength(turn));
      await until(alpha, runtime, Talk, (s) => s.sent === turn && s.phase === "Listening" && s.mic === "On" && s.claim === 0);
      return shell();
    };

    const checks: ReadonlyArray<readonly [string | undefined, "Sheet" | "Full" | undefined, string, "Sheet" | "Full", string]> = [
      [undefined, "Sheet", "open my shopping list note", "Sheet", "shopping list"],
      ["enclave", undefined, "open my enclave launch note", "Sheet", "Enclave launch"],
      ["groceries", "Full", "open my groceries note", "Full", "Groceries"],
    ];
    for (const [index, [target, lift, phrase, expectedAssistant, expectedTitle]] of checks.entries()) {
      if (lift !== undefined) await raise(lift);
      if (target !== undefined) world.notes.target = target;
      expect(await say(phrase, index + 1)).toMatchObject({ trail: ["Notes"], assistant: expectedAssistant });
      await rendered(() => expect(editorTitle()).toBe(expectedTitle));
      await until(alpha, runtime, Conversation, (c) => c.context.showing.tag === "App" && c.context.showing.view === "Notes" && c.context.selected);
    }
    expect(results()).toEqual([
      { switched: true, shown: { kind: "saved-note", noteId: "shopping" } },
      { switched: true, shown: { kind: "saved-note", noteId: "enclave" } },
      { switched: true, shown: { kind: "saved-note", noteId: "groceries" } },
    ]);
  });

  it(`The agent opens the note I named aloud (spec/app/assistant/context.md, "A spoken turn carries what a typed turn sent at that moment would, the view claim included"; spec/app/notes/index.md, "The agent opens the one note the owner named, as the list last read it, once for the owner's current request, and is told whether it opened")`, async () => {
    const { world, alpha } = await startSpokenShoppingNote();
    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Here it is."];
    world.ask.nextActions = (metadata) => [prepared(String((metadata as { viewClientId?: unknown }).viewClientId), "notes", true)];
    await drawn(() => Promise.resolve(world.voice.emitLocal?.("liveCaptureTranscript", { captureId: world.voice.activeMicSession, final: { turnId: "spoken", text: "open my shopping list note", mode: "device" } })));
    const results = () => world.notes.views.filter((one) => one.path === "result").map((one) => one.body.result);
    await rendered(() => expect(world.ask.said).toEqual(["open my shopping list note"]));
    expect(world.ask.metadata[0]).toMatchObject({ viewDelivery: "completed-action", voiceUi: { uiNotesEditor: "saved-note-v1" } });
    await rendered(() => expect(world.notes.views[0]).toMatchObject({ path: "claim", body: { viewId: "notes", targetProtocol: "saved-note-v1" } }));
    await rendered(async () => {
      expect(results()).toEqual([{ switched: true, shown: { kind: "saved-note", noteId: "shopping" } }]);
      const shell = await alpha.runtime.runPromise(Shell.use((machine) => machine.get()));
      const editor = await alpha.runtime.runPromise(Editor.use((machine) => machine.get()));
      expect([showing(shell, "Notes"), editor.showing, editorTitle()]).toEqual([true, true, "shopping list"]);
    });
  });

  it('Keeps editor input mounted across first autosave, deletes a voice note from More, and closes open views when leaving Notes (spec/app/notes/editor.md, "Story: Write a note"; spec/app/notes/voice.md, "Story: Leave a voice note")', async () => {
    const world = scene();
    const { alpha, runtime } = await startFreshNote(world);
    const titleInput = document.querySelector<HTMLInputElement>("input[aria-label='Title']");
    expect(titleInput).not.toBeNull();
    titleInput?.focus();
    await fill("Title", "Stable draft");
    await later(alpha, 700);
    await until(alpha, runtime, Editor, (state) => state.note > 0 && state.draft.sync === "Kept");
    expect(document.querySelector<HTMLInputElement>("input[aria-label='Title']")).toBe(titleInput);
    expect(editorTitle()).toBe("Stable draft");

    // spec/app/notes/editor.md, "Only the owner discards an unsaved draft, or a new note open in the editor, and never one being saved"
    const askToDiscard = async () => {
      const command = screenPanelCommand("Discard this note", "notes");
      if (!command) throw new Error("Missing note discard review");
      const captured = screenShown("notes", 1, false, true, false);
      let opened: Promise<boolean> | undefined;
      await drawn(() => { opened = runtime.runPromise(command.open(captured, Effect.succeed(true))); });
      await later(alpha, 1_200);
      return opened;
    };
    expect(await askToDiscard()).toBe(true);
    expect(world.notes.trash).toEqual([]);
    await hardware("back");
    await until(alpha, runtime, Actions, (state) => !state.open);
    await fill("Note", "Keep this edit");
    await until(alpha, runtime, Editor, (state) => state.draft.sync === "Edited");
    expect(await askToDiscard()).toBe(false);
    await hardware("home");
    await until(alpha, runtime, Editor, (state) => !state.showing);
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded");

    await control("Open Stable draft");
    await press("Open Stable draft");
    await until(alpha, runtime, Editor, (state) => state.showing && !state.fresh);
    expect(await askToDiscard()).toBe(false);
    expect((await runtime.runPromise(Actions.use((actions) => actions.get()))).open).toBe(false);
    expect(editorTitle()).toBe("Stable draft");
    // spec/app/notes/editor.md, "Story: Delete the note I am writing"
    await chooseNotesOption("More", "Delete", true);
    await until(alpha, runtime, Editor, (state) => !state.showing && !state.deleting);
    expect(world.notes.trash.map(({ note }) => note.body.trim())).toEqual(["Keep this edit"]);
    await control("Open Design sync");
    await press("Open Design sync");
    await until(alpha, runtime, Voice, (state) => state.showing);
    await chooseNotesOption("More", "Delete", true);
    await rendered(() => expect(world.notes.trash.some((entry) => entry.note.id === "sync")).toBe(true));
    await until(alpha, runtime, Voice, (state) => !state.showing);
  });

  it(`Records voice notes through an error, a call and a restart with only the recording status, keeps the paused one once, and records the next (spec/app/notes/recording.md, "Story: Record a voice note"; spec/app/notes/recording.md, "Story: Discard a recording"; spec/app/notes/recording.md, "The owner pauses and goes on, from Notes or from the notification, and a call pauses the recording"; spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off"; spec/app/notes/recording.md, "What an error or a refused or missing keeping left is kept as a voice note when the owner says so, unless the recording is damaged")`, async () => {
    const world = alphaImage();
    const recorder = () => document.querySelector("[data-alpha-subview=notes-recording]");
    const without = (hidden: string, node = recorder()) => {
      const copy = node?.cloneNode(true) as Element | undefined;
      for (const one of copy?.querySelectorAll(hidden) ?? []) one.remove();
      return copy?.textContent?.replace(/\s+/g, " ").trim();
    };
    const seen = () => without(".sr-only");
    const spoken = (role: string) => without("[aria-hidden]", recorder()?.querySelector(`[role=${role}]`));
    const heard = (ms: number) => drawn(() => { world.notes.tape.durationMs = ms; world.notes.tapeChanged(); });
    const first = await openLoadedNotes(world);
    type Opened = Pick<typeof first, "alpha" | "runtime">;
    const record = async (at: Opened = first) => {
      await control("Record voice note");
      await press("Record voice note");
      await until(at.alpha, at.runtime, Recorder, (state) => state.phase === "Recording" && state.capture > 0);
      await rendered(() => expect(world.notes.tape.state).toBe("recording"));
    };
    const phase = (at: Opened) => at.runtime.runPromise(Effect.flatMap(Recorder, (machine) => machine.get())).then((state) => state.phase);
    const resumedBeforeThePhone = async (at: Opened) => {
      let land = () => {};
      world.notes.commandGate = new Promise((settle) => { land = settle; });
      await press(/^Resume$/);
      await until(at.alpha, at.runtime, Recorder, (state) => state.phase === "Recording");
      const polled: string[][] = [];
      for (let poll = 0; poll < 3; poll += 1) {
        await later(at.alpha, 1000);
        polled.push([world.notes.tape.state, await phase(at)]);
      }
      delete world.notes.commandGate;
      land();
      await rendered(() => expect(world.notes.tape.state).toBe("recording"));
      await later(at.alpha, 1000);
      polled.push([world.notes.tape.state, await phase(at)]);
      expect(polled).toEqual([["paused", "Recording"], ["paused", "Recording"], ["paused", "Recording"], ["recording", "Recording"]]);
    };
    const pausedBeforeThePhone = async (at: Opened) => {
      let land = () => {};
      world.notes.commandGate = new Promise((settle) => { land = settle; });
      await press(/^Pause$/);
      await until(at.alpha, at.runtime, Recorder, (state) => state.phase === "Paused");
      await drawn(() => world.notes.tapeChanged());
      await later(at.alpha, 1000);
      const held = [world.notes.tape.state, await phase(at)];
      delete world.notes.commandGate;
      land();
      await rendered(() => expect(world.notes.tape.state).toBe("paused"));
      await later(at.alpha, 1000);
      expect([held, [world.notes.tape.state, await phase(at)]]).toEqual([["recording", "Paused"], ["paused", "Paused"]]);
    };
    const follows = (at: Opened, tape: string, recorder: string) => rendered(async () => expect([world.notes.tape.state, await phase(at)]).toEqual([tape, recorder]));
    const notified = async (at: Opened, action: "Pause" | "Resume") => {
      await drawn(() => world.notes.notification(action));
      await follows(at, action === "Pause" ? "paused" : "recording", action === "Pause" ? "Paused" : "Recording");
      await later(at.alpha, 1000);
    };
    const restart = async (at: typeof first, away = () => {}, front = true) => {
      await at.close();
      away();
      const { alpha, close } = await open(world, only("home", "view:Notes", "notice"));
      await until(alpha, alpha.runtime, Shell, (where) => showing(where, "Notes") === front);
      return { alpha, close, runtime: notes.runtime(alpha) };
    };
    await record();
    await heard(2000);
    await until(first.alpha, first.runtime, Recorder, (state) => state.unsaved >= 2);
    await drawn(() => { world.notes.tape.state = "stopped"; world.notes.tape.stopReason = "error"; world.notes.tape.segments.push({ segmentId: "after-error", durationMs: 2000 }); world.notes.tapeChanged(); });
    await until(first.alpha, first.runtime, Recorder, (state) => state.phase === "Failed" && state.kept === 1);
    const previousTape = structuredClone(world.notes.tape);
    await rendered(() => expect([seen(), spoken("alert"), button(/^Save recording$/)?.disabled])
      .toEqual(["Voice noteDiscard0:02 Save recording", "Recording stopped. The saved audio is still here.", false]));
    await press("Discard recording");
    await control("Discard");
    await press("Discard");
    await until(first.alpha, first.runtime, Recorder, (state) => state.phase === "Idle");
    await rendered(() => expect(world.notes.tape.state).toBe("idle"));

    const folderId = await narrowedToWork(first);
    await record();
    await drawn(() => {
      const active = world.notes.tape;
      world.notes.tape = previousTape;
      world.notes.tapeChanged();
      world.notes.tape = active;
    });
    await heard(4000);
    await until(first.alpha, first.runtime, Recorder, (state) => state.unsaved >= 4);
    expect(await first.runtime.runPromise(Recorder.use((machine) => machine.get()))).toMatchObject({ phase: "Recording", kept: 0 });
    world.telephony.live = [{ id: "c1", state: "ringing", connectedAt: null }];
    world.telephony.report();
    await until(first.alpha, first.runtime, Recorder, (state) => state.calling && state.phase === "Paused" && state.kept === 1);
    await rendered(() => expect([seen(), button(/^Resume$/)?.disabled]).toEqual(["Voice noteDiscard0:04Paused Resume Stop recording", true]));
    expect([world.notes.told, world.notes.tape.state, world.notes.tape.segments.length]).toEqual([["Start", "Start", "Pause"], "paused", 1]);

    world.telephony.live = [];
    world.telephony.report();
    await until(first.alpha, first.runtime, Recorder, (state) => !state.calling && state.phase === "Paused");
    await rendered(() => expect(button(/^Resume$/)?.disabled).toBe(false));
    expect(world.notes.told).toEqual(["Start", "Start", "Pause"]);
    // spec/app/notes/recording.md, "The owner pauses and goes on, from Notes or from the notification, and a call pauses the recording": Resume after the call holds while the phone's status still reads paused
    await resumedBeforeThePhone(first);
    // spec/app/notes/recording.md, "The owner pauses and goes on, from Notes or from the notification, and a call pauses the recording": Pause holds while the phone still reports recording before it pauses
    await pausedBeforeThePhone(first);
    expect([world.notes.told, world.notes.tape.state]).toEqual([["Start", "Start", "Pause", "Resume", "Pause"], "paused"]);
    // spec/app/notes/recording.md, "The owner pauses and goes on, from Notes or from the notification, and a call pauses the recording": Notes follows the notification's Resume and Pause, and a Resume made over Home once Notes is in front
    const beforeNotificationControls = [...world.notes.told];
    const delayedStatus = Promise.withResolvers<void>();
    world.notes.statusGate = delayedStatus.promise;
    try {
      await notified(first, "Resume");
      world.notes.notification("Pause", false);
    } finally {
      delete world.notes.statusGate;
      delayedStatus.resolve();
    }
    await later(first.alpha, 1000);
    await drawn(() => world.notes.tapeChanged());
    await follows(first, "paused", "Paused");
    expect(world.notes.told).toEqual(beforeNotificationControls);
    await drawn(() => first.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goHome" }))));
    await drawn(() => world.notes.notification("Resume"));
    await later(first.alpha, 1000);
    await drawn(() => first.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    await follows(first, "recording", "Recording");
    await notified(first, "Pause");

    const second = await restart(first);
    await until(second.alpha, second.runtime, Recorder, (state) => state.recovered && state.phase === "Paused" && state.kept === 1);
    await rendered(() => expect([seen(), spoken("status"), button(/^Resume$/)?.disabled])
      .toEqual(["Voice noteDiscard0:04Paused Resume Stop recording", "Recovered recording", false]));
    // spec/app/notes/recording.md, "A recording cut off waits, paused and without the microphone, holding exactly the segments the phone found, until the owner goes on, keeps or discards it": the first Resume and Pause made in the notification after a restart are followed
    await notified(second, "Resume");
    await rendered(() => expect(button(/^Pause$/)).toBeDefined());
    await notified(second, "Pause");
    await notified(second, "Resume");

    // spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off": a recording the phone went on with while Alpha was away is shown recording, as the phone has it, with the segment it wrote meanwhile, and an immediate notification Pause before the 1s poll is followed
    const away = await second.runtime.runPromise(Effect.flatMap(Recorder, (machine) => machine.get())).then((state) => state.capture);
    const third = await restart(second, () => world.notes.rollover(27_000));
    await until(third.alpha, third.runtime, Recorder, (state) => state.capture !== away && state.phase === "Recording" && state.kept === 2);
    await follows(third, "recording", "Recording");
    await notified(third, "Pause");

    const listing = Promise.withResolvers<void>();
    world.notes.stateGate = listing.promise;
    const fourth = await restart(third);
    await until(fourth.alpha, fourth.runtime, Recorder, (state) => state.recovered && state.phase === "Paused" && state.kept === 2);
    // spec/app/notes/recording.md, "A recording cut off waits, paused and without the microphone, holding exactly the segments the phone found, until the owner goes on, keeps or discards it": Resume after the restart holds while the phone's status still reads paused
    await resumedBeforeThePhone(fourth);
    world.notes.authMeFailures = 100;
    try {
      await press(/^Stop recording$/);
      await rendered(async () => {
        expect(world.notes.authMeFailures).toBeLessThan(100);
        expect(await phase(fourth)).toBe("Failed");
      });
    } finally {
      delete world.notes.authMeFailures;
    }
    expect(world.notes.notes.some((one) => one.format?.kind === "voice" && one.id.startsWith("fake-note-"))).toBe(false);
    await rendered(() => expect(button(/^Save recording$/)?.disabled).toBe(false));
    await press(/^Save recording$/);
    await later(fourth.alpha, 1000);
    delete world.notes.stateGate;
    listing.resolve();
    await rendered(async () => {
      const state = await fourth.runtime.runPromise(Recorder.use((machine) => machine.get()));
      expect(state.phase).toBe("Kept");
      expect(state.note).toBeGreaterThan(0);
    });
    const kept = world.notes.notes.filter((one) => one.format?.kind === "voice" && one.id.startsWith("fake-note-"));
    expect([world.notes.told, kept.length, world.notes.audio.get("recording-2")])
      .toEqual([["Start", "Start", "Pause", "Resume", "Pause", "Resume", "End"], 1, { noteId: kept[0]?.id, durationMs: 31_000 }]);
    // spec/app/notes/recording.md, "Keeping a recording sends what was written, for the owner it was recorded for, once, into its folder, and never a damaged one or one whose keeping is unknown or done": also while the list is still being read after a restart
    expect(kept[0]?.format?.data.folderId).toBe(folderId);

    // spec/app/notes/recording.md, "A new recording starts only when no recording is unfinished, and is made in the folder the list is narrowed to": a kept voice note leaves the phone free for the next one
    await rendered(() => expect(world.notes.tape.state).toBe("idle"));
    await record(fourth);
    await later(fourth.alpha, 1000);
    expect([world.notes.told.at(-1), world.notes.tape.state, world.notes.tape.recordingId, await phase(fourth)])
      .toEqual(["Start", "recording", "recording-8", "Recording"]);
    expect(world.notes.audio.get("recording-2")).toEqual({ noteId: kept[0]?.id, durationMs: 31_000 });

    // spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off": a recording paused before its first segment, one in its first segment, one the phone went on with while Alpha opened over Home and one the notification paused while Alpha was away are each taken up as the phone has them, with every segment it wrote, kept once, and the next Record starts
    await notified(fourth, "Pause");
    const fifth = await restart(fourth);
    await until(fifth.alpha, fifth.runtime, Recorder, (state) => !state.recovered && state.phase === "Paused" && state.kept === 0 && state.capture > 0);
    await notified(fifth, "Resume");
    await notified(fifth, "Pause");
    await drawn(() => fifth.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goHome" }))));
    const fifthHome = await restart(fifth, () => {}, false);
    await until(fifthHome.alpha, fifthHome.runtime, Recorder, (state) => !state.recovered && state.phase === "Paused" && state.kept === 0 && state.capture > 0);
    await drawn(() => world.notes.notification("Resume"));
    await drawn(() => fifthHome.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    await follows(fifthHome, "recording", "Recording");
    await notified(fifthHome, "Pause");
    await press(/^Resume$/);
    await follows(fifthHome, "recording", "Recording");
    const sixth = await restart(fifthHome);
    await until(sixth.alpha, sixth.runtime, Recorder, (state) => state.phase === "Recording" && state.kept === 0 && state.capture > 0);
    await follows(sixth, "recording", "Recording");
    await drawn(() => sixth.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goHome" }))));
    const seventh = await restart(sixth, () => world.notes.rollover(27_000), false);
    await until(seventh.alpha, seventh.runtime, Recorder, (state) => state.phase === "Recording" && state.kept === 1);
    await later(seventh.alpha, 1000);
    const eighth = await restart(seventh, () => { world.notes.rollover(27_000); world.notes.notification("Pause"); }, false);
    await until(eighth.alpha, eighth.runtime, Recorder, (state) => state.recovered && state.phase === "Paused" && state.kept === 2);
    await drawn(() => eighth.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    await press(/^Stop recording$/);
    await until(eighth.alpha, eighth.runtime, Recorder, (state) => state.phase === "Kept" && state.note > 0);
    await rendered(() => expect(world.notes.tape.state).toBe("idle"));
    expect([world.notes.told.slice(-3), world.notes.audio.get("recording-8")?.durationMs]).toEqual([["Start", "Resume", "End"], 54_000]);
    await record(eighth);
    expect([world.notes.told.at(-1), world.notes.tape.state]).toEqual(["Start", "recording"]);
  });

  it('Guards non-finite durations and invalid timestamps when presenting notes (spec/app/notes/index.md, "Story: See my notes")', () => {
    expect(clock(Number.NaN)).toBe("0:00");
    expect(clock(-5)).toBe("0:00");
    expect(clock(65)).toBe("1:05");
    const bad = { ...note("bad", "", "", 0), updatedAt: "not-a-date" };
    expect(dated(bad, 1_700_000_000_000)).toBe("");
    expect(preview(bad)).toBe("");
  });

  it('Empties all notes in Recently deleted when confirmed (spec/app/notes/trash.md, "Story: Delete a note and get it back")', async () => {
    const world = scene();
    world.now = Date.now();
    const first = world.notes.notes.pop();
    const second = world.notes.notes.pop();
    if (!first || !second) throw new Error("The fixture needs two notes");
    world.notes.trash.push(
      { note: first, deletedAt: new Date(world.now - 60_000).toISOString() },
      { note: second, deletedAt: new Date(world.now - 30_000).toISOString() },
    );

    const answer = answering([
      (request, url) => (request.method === "GET" && url.pathname === "/api/health" ? Response.json({ ready: true }) : undefined),
      (request, url) => {
        if (request.method !== "POST" || url.pathname !== "/api/notes/trash/erase") return undefined;
        return request.json().then((body: { scope?: string; expectedRevision?: number }) => {
          if (body.expectedRevision !== world.notes.revision) return Response.json({ error: "conflict" }, { status: 409 });
          const count = world.notes.trash.length;
          if (body.scope === "all") {
            world.notes.trash = [];
            world.notes.revision += 1;
          }
          return Response.json({
            success: true,
            data: { erased: count, recordingCleanup: [], state: { notes: world.notes.notes, revision: world.notes.revision, trash: world.notes.trash } },
          });
        });
      },
      ...notesRoutes(world.notes, () => world.now),
    ]);
    const http = fetchingHttp(answer);
    const platform = Layer.provideMerge(
      pagePlatform(Layer.provide(agentAt("http://agent.test"), http), Layer.provide(cloudAt("http://cloud.test"), http)),
      Layer.provideMerge(Layer.effectDiscard(TestClock.setTime(world.now)), TestClock.layer()),
    );
    const { alpha } = await openOver(platform, only("view:Notes"));
    const runtime = notes.runtime(alpha);
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    await openRecentlyDeleted(alpha, runtime, 2);

    await press("Empty Recently deleted");
    await until(alpha, runtime, Trash, (state) => state.question === "AskEmpty");
    await press(/Delete all/);
    await until(alpha, runtime, Trash, (state) => state.failed || state.attempt.outcome === "Confirmed");
    expect((await runtime.runPromise(Trash.use((t) => t.get()))).attempt.outcome).toBe("Confirmed");
    expect(world.notes.trash).toEqual([]);
    // spec/app/notes/trash.md, "A note can be in Recently deleted, can be recovered, and Recently deleted can be empty or unavailable"
    await until(alpha, runtime, Trash, (state) => !state.showing);
    await openRecentlyDeleted(alpha, runtime, 0);
    await rendered(() => expect(document.body.textContent).toContain("No recently deleted notes"));
  });

  it('Closes the Note Actions menu on hardware Back before closing the editor (spec/app/notes/actions.md, "Back and leaving Notes close the menu, and so do a restart and another owner taking the phone")', async () => {
    const world = scene();
    const { alpha, runtime } = await openLoadedNotes(world);
    await control("Open Enclave launch");
    await press("Open Enclave launch");
    await until(alpha, runtime, Editor, (state) => state.showing);

    await control("More");
    await drawn(() => button("More")?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })));
    await until(alpha, runtime, Actions, (state) => state.open);

    await hardware("back");
    expect((await runtime.runPromise(Actions.use((a) => a.get()))).open).toBe(false);
    expect((await runtime.runPromise(Editor.use((e) => e.get()))).showing).toBe(true);
  });

  it('Empty Notes offers direct New note and Record voice actions without Import (spec/app/notes/index.md, "Story: See my notes"; spec/app/notes/editor.md, "Story: Write a note"; spec/app/notes/recording.md, "Story: Record a voice note")', async () => {
    const world = alphaImage();
    world.notes.notes = [];
    const { alpha, runtime } = await openLoadedNotes(world);
    await rendered(() => {
      expect(document.body.textContent).toContain("No notes");
      expect(button("Import text note")).toBeUndefined();
      expect(button(/Import/)).toBeUndefined();
      expect(button("Record voice note")).toBeUndefined();
      expect(document.querySelector("header button[aria-label='New note']")).toBeNull();
      expect(button("Record voice")).toBeDefined();
      expect([...document.querySelectorAll("button")].filter((found) => found.textContent === "New note")).toHaveLength(1);
    });

    const operation = { type: "screen_press", label: "New note" } as const;
    const visit = screenVisit(screenShown("notes", 1, false, true, false), "Tap the new note button");
    expect(screenRunNow(operation, false, visit)).toBe("ControlRunsNow");
    const refresh = () => drawn(() => runtime.runFork(List.use((list) => list.send({ type: "refresh" }, From.owner))));
    const held = Promise.withResolvers<void>();
    world.notes.stateGate = held.promise;
    try {
      await refresh();
      await until(alpha, runtime, List, (state) => state.read.status === "Loading");
      expect(button("New note")?.disabled).toBe(true);
      expect(screenRunNow(operation, false, visit)).toBe("ControlNotRun");
    } finally {
      delete world.notes.stateGate;
      held.resolve();
    }
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded");
    expect(screenRunNow(operation, false, visit)).toBe("ControlRunsNow");
    world.notes.revision += 1;
    await refresh();
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.version === world.notes.revision + 1);
    expect(screenRunNow(operation, false, visit)).toBe("ControlNotRun");

    await startRecordingAndAskDiscard(world, alpha, runtime, "Record voice");
    await press("Discard");
    await until(alpha, runtime, Recorder, (state) => state.phase === "Idle");

    const emptyNewNote = () => [...document.querySelectorAll("button")].find((found) => found.textContent === "New note");
    await rendered(() => expect(emptyNewNote()).toBeDefined());
    await drawn(() => emptyNewNote()?.click());
    await until(alpha, runtime, Editor, (state) => state.showing && state.fresh);
  });

  it('Live-refreshes an already-open Notes screen on iOS immediately when NOTES_CREATE runs (spec/app/notes/index.md, "Story: See my notes")', async () => {
    const isNativeSpy = vi.spyOn(Capacitor, "isNativePlatform").mockReturnValue(true);
    const platformSpy = vi.spyOn(Capacitor, "getPlatform").mockReturnValue("ios");
    try {
      const host = new IosElizaAgentHost(freshIosStores());
      const answer = answering([]);
      const http = fetchingHttp(answer);
      const platform = pagePlatform(iosAgentFor(host), Layer.provide(cloudAt("http://cloud.test"), http));
      const { alpha } = await openOver(platform, only("view:Notes"));
      const runtime = notes.runtime(alpha);

      await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
      await until(alpha, runtime, List, (state) => state.read.status === "Loaded");
      await rendered(() => expect(document.body.textContent).toContain("No notes"));

      await drawn(() => host.request({
        method: "POST",
        path: "/api/conversations/conv-notes-live-refresh/messages",
        body: { text: "Create a note Launch Checklist: milk, eggs, and coffee" },
      }));

      await rendered(() => {
        expect(document.body.textContent).toContain("Launch Checklist");
        expect(document.body.textContent).not.toContain("No notes");
      });
    } finally {
      isNativeSpy.mockRestore();
      platformSpy.mockRestore();
    }
  });

  async function openNotesWithAssistant(world = scene()) {
    const { alpha } = await open(world, only("assistant", "view:Notes"));
    const runtime = assistant.runtime(alpha);
    const notesRuntime = notes.runtime(alpha);
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    await until(alpha, notesRuntime, List, (state) => state.read.status === "Loaded");
    await until(alpha, runtime, Composer, (state) => state.slot === "Open");
    await until(alpha, runtime, Conversation, (state) => state.ready);
    const sendTurn = async (prompt: string, replyText: string, actions: readonly { readonly action: string; readonly data: Record<string, unknown> }[]) => {
      world.ask.nextReplyChunks = [replyText];
      world.ask.nextActions = () => actions;
      const before = (await runtime.runPromise(Effect.flatMap(Conversation, (machine) => machine.get()))).turn.send.id;
      await rendered(() => expect(composerField()).not.toBeNull());
      if (composerField()?.hidden) {
        await press("Type");
        await rendered(() => expect(composerField()?.hidden).toBe(false));
      }
      await fill("Message Alpha", prompt);
      await press("Send");
      await until(alpha, runtime, Conversation, (machine) => machine.turn.send.id === before + 1 && machine.turn.reply === "Complete");
      await drawn(() => undefined);
    };
    return { world, alpha, runtime, notesRuntime, sendTurn };
  }

  it('Refreshes Notes immediately after mutating Ask Alpha note actions only when idle (spec/app/notes/index.md, "Story: See my notes"; spec/app/notes/editor.md, "Story: Write a note")', async () => {
    const { world, alpha, runtime, notesRuntime, sendTurn } = await openNotesWithAssistant();
    const readList = () => notesRuntime.runPromise(Effect.flatMap(List, (machine) => machine.get()));
    const readEditor = () => notesRuntime.runPromise(Effect.flatMap(Editor, (machine) => machine.get()));

    const initialTicket = (await readList()).read.ticket;
    await sendTurn("List my notes", "Here are your notes.", [{ action: "NOTES_LIST", data: {} }]);
    expect((await readList()).read.ticket).toBe(initialTicket);

    world.notes.notes.unshift(note("ask-created", "Packing checklist", "Passport and charger", world.now));
    world.notes.revision += 1;
    await sendTurn("Create a packing checklist note", "Created Packing checklist.", [{ action: "NOTES_CREATE", data: { noteId: "ask-created" } }]);
    await until(alpha, notesRuntime, List, (state) => state.read.ticket > initialTicket && state.read.status === "Loaded");
    await rendered(() => expect(listed()).toContain("Open Packing checklist"));

    await drawn(() => runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goBack" }))));
    await until(alpha, runtime, Shell, (state) => state.assistant === "Bar");
    await control("Open Enclave launch");
    await press("Open Enclave launch");
    await until(alpha, notesRuntime, Editor, (state) => state.showing);
    const ticketWhileEditing = (await readList()).read.ticket;
    world.notes.notes.unshift(note("ask-while-editing", "Background note", "Should wait until idle", world.now));
    world.notes.revision += 1;
    await sendTurn("Update my note", "Updated the note.", [{ action: "NOTES_UPDATE", data: { noteId: "enclave" } }]);
    expect((await readList()).read.ticket).toBe(ticketWhileEditing);
    expect([(await readEditor()).showing, editorTitle()]).toEqual([true, "Enclave launch"]);
  });

  it('Sends device note folders in Ask Alpha metadata for NOTES_MOVE and refreshes Recently deleted when open (spec/app/notes/index.md, "Story: Organise my notes"; spec/app/notes/trash.md, "Story: Delete a note and get it back")', async () => {
    const world = scene();
    world.now = Date.now();
    world.ask.metadata = [];
    const { alpha, runtime, notesRuntime, sendTurn } = await openNotesWithAssistant(world);

    const shelf = (await notesRuntime.runPromise(List.use((list) => list.get()))).shelf;
    await drawn(() => notesRuntime.runPromise(List.use((list) => list.send({ type: "change", c: { ...nothing, op: "AddFolder", folder: 0, name: "Trips", base: shelf }, covered: false }, From.owner))));
    await until(alpha, notesRuntime, List, (state) => state.folders.some((folder) => folder.name === "Trips") && !listWriting(state));

    await sendTurn("Move Groceries to Trips", "Done.", [{ action: "NOTES_MOVE", data: { noteId: "groceries" } }]);
    const sentMeta = world.ask.metadata.at(-1) as { notesFolders?: readonly { id: string; name: string }[] } | undefined;
    expect(sentMeta?.notesFolders).toEqual([expect.objectContaining({ name: "Trips" })]);

    await drawn(() => runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goBack" }))));
    await until(alpha, runtime, Shell, (state) => state.assistant === "Bar");
    await openRecentlyDeleted(alpha, notesRuntime, 0);
    const trashTicketBefore = (await notesRuntime.runPromise(Effect.flatMap(Trash, (machine) => machine.get()))).read.ticket;
    const removed = world.notes.notes.splice(0, 1)[0];
    expect(removed).toBeDefined();
    world.notes.trash.push({ note: removed, deletedAt: new Date(world.now).toISOString() });
    world.notes.revision += 1;
    await sendTurn("Delete that note", "Done.", [{ action: "NOTES_DELETE", data: { noteId: removed.id } }]);
    await until(alpha, notesRuntime, Trash, (state) => state.read.ticket > trashTicketBefore && state.read.status === "Loaded");
    expect((await notesRuntime.runPromise(Effect.flatMap(Trash, (machine) => machine.get()))).entries.length).toBeGreaterThanOrEqual(1);
    // spec/app/notes/index.md, "The store says when it changed, and the list reads it again, once, when it is free": the notes under Recently deleted are read again too, so one opens at once
    await until(alpha, notesRuntime, List, (state) => state.read.status === "Loaded" && state.version === world.notes.revision + 1);
  });

  async function switchNotesOwner(
    world: Scene,
    alpha: Awaited<ReturnType<typeof open>>["alpha"],
    runtime: ReturnType<typeof notes.runtime>,
    nextOwner: string,
  ) {
    const expected = numberOf("owner", nextOwner);
    world.notes.owner = nextOwner;
    await drawn(() => runtime.runPromise(enter()));
    await until(alpha, runtime, List, (state) => state.owner === expected && state.read.status === "Loaded");
  }

  // spec/kit/draft.md, "Story: Keep what I am writing"
  it('Keeps unsaved edits across Back and Home, then isolates drafts and listed notes for another owner (spec/app/notes/editor.md, "Story: Leave the editor"; spec/app/notes/editor.md, "Story: Another owner never sees my draft"; spec/app/notes/index.md, "Story: Another owner never sees my notes")', async () => {
    const world = scene();
    world.notes.interactGate = new Promise(() => {});
    const { alpha, runtime } = await startFreshNote(world);
    await fill("Title", "Back keeps me");

    await hardware("back");
    await until(alpha, runtime, Editor, (state) => !state.showing && waiting(state));
    await rendered(() => {
      expect(document.body.textContent).toContain("Unsaved Back keeps me");
      expect(button("Reopen")).toBeDefined();
    });

    await press("Reopen");
    await until(alpha, runtime, Editor, (state) => state.showing);
    expect(editorTitle()).toBe("Back keeps me");

    await goHome(alpha);
    await until(alpha, runtime, Editor, (state) => !state.showing);
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    await control("Reopen");

    world.notes.notes = [];
    await switchNotesOwner(world, alpha, runtime, "draft-owner-two");
    await rendered(() => {
      expect(button("Reopen")).toBeUndefined();
      expect(listed()).toEqual([]);
      expect(document.body.textContent).toContain("No notes");
    });
  });

  it('Unwinds a link note remove confirmation before closing on Back and browses read-only saved imported notes cleanly (spec/app/notes/linkNote.md, "Story: Leave a link note"; spec/app/notes/savedImport.md, "Story: Look at saved imported notes"; spec/app/notes/savedImport.md, "Story: Leave saved imported notes")', async () => {
    const world: Scene = { ...scene(), phone: true };
    world.notes.previous = {
      records: [{ id: "saved-1", kind: "text", title: "Archived memo", body: "Kept in archive" }],
      trash: [{ id: "saved-trash-1", kind: "list", title: "Archived list", items: [{ t: "milk", done: false }] }],
      failing: false,
    };
    const { alpha, runtime } = await openLoadedNotes(world);
    await until(alpha, runtime, SavedNotes, (state) => state.available);

    await press("Open The case for on-device agents");
    // spec/app/notes/linkNote.md, "Story: Open a link note"
    await until(alpha, runtime, LinkNote, (state) => state.showing);
    // spec/app/notes/linkNote.md, "The store says the note changed or was removed, and the dialog over it accepts nothing more": the owner's own Pin leaves the dialog as it was
    await chooseNotesOption("More", "Pin", true);
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.version === world.notes.revision + 1 && !listWriting(state));
    await until(alpha, runtime, LinkNote, (state) => state.revision === world.notes.revision + 1 && !state.changed);
    await chooseNotesOption("More", "Remove source");
    await until(alpha, runtime, LinkNote, (state) => state.showing && state.review.showing);
    await control("Remove");

    await hardware("back");
    await until(alpha, runtime, LinkNote, (state) => state.showing && !state.review.showing);
    expect(button("Remove")).toBeUndefined();
    await hardware("back");
    await until(alpha, runtime, LinkNote, (state) => !state.showing);
    await control("Open Enclave launch");

    await chooseNotesOption("Notes options", "Previous notes");
    await until(alpha, runtime, SavedNotes, (state) => state.showing && state.read.status === "Loaded");
    await rendered(() => {
      const section = document.querySelector('section[aria-label="Previous notes"]');
      expect(section?.textContent).toContain("Archived memo");
      expect(section?.textContent).toContain("Archived list");
    });

    const savedRow = [...document.querySelectorAll<HTMLButtonElement>('section[aria-label="Previous notes"] button')]
      .find((item) => item.textContent?.includes("Archived memo"));
    if (savedRow === undefined) throw new Error("Archived memo row missing");
    await drawn(() => savedRow.click());
    await until(alpha, runtime, SavedNotes, (state) => state.selected > 0);
    await rendered(() => expect(document.querySelector('section[aria-label="Previous notes"] article')?.textContent).toContain("Kept in archive"));

    await hardware("back");
    await until(alpha, runtime, SavedNotes, (state) => state.selected === 0 && state.showing);
    expect(document.querySelector('section[aria-label="Previous notes"] article')).toBeNull();
    await hardware("back");
    await until(alpha, runtime, SavedNotes, (state) => !state.showing);
    expect(document.querySelector('section[aria-label="Previous notes"]')).toBeNull();

    await chooseNotesOption("Notes options", "Previous notes");
    await until(alpha, runtime, SavedNotes, (state) => state.showing);
    world.notes.previous = undefined;
    await switchNotesOwner(world, alpha, runtime, "saved-owner-two");
    expect(document.querySelector('section[aria-label="Previous notes"]')).toBeNull();
    await drawn(() => button("Notes options")?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })));
    const options = [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].map((entry) => entry.textContent?.trim());
    expect(options).not.toContain("Previous notes");
  });

  it('Requests microphone access before recording and opens Settings once denied (spec/app/notes/microphone.md, "Story: Allow the microphone for a voice note")', async () => {
    const deniedWorld: Scene = { ...scene(), phone: true };
    deniedWorld.notes.microphone = { grant: "prompt", prompts: 0, settings: 0 };
    const { alpha, runtime } = await openLoadedNotes(deniedWorld);
    await press("Record voice note");
    await until(alpha, runtime, Microphone, (state) => state.asking && state.queued);
    expect(deniedWorld.notes.microphone.prompts).toBe(1);

    await drawn(() => deniedWorld.notes.microphone?.answer?.("denied"));
    await until(alpha, runtime, Microphone, (state) => !state.asking && state.mic.grant === "Denied");
    await press("Record voice note");
    await rendered(() => expect([deniedWorld.notes.microphone?.settings, deniedWorld.notes.tape.state, deniedWorld.notes.told]).toEqual([1, "idle", []]));
  });

  it('Drops a queued recording if the owner leaves Notes while Android asks for the microphone (spec/app/notes/microphone.md, "Story: Leave Notes while Android asks")', async () => {
    const leftWorld: Scene = { ...scene(), phone: true };
    leftWorld.notes.microphone = { grant: "prompt", prompts: 0, settings: 0 };
    const { alpha, runtime } = await openLoadedNotes(leftWorld);
    await press("Record voice note");
    await until(alpha, runtime, Microphone, (state) => state.asking && state.queued);
    await goHome(alpha);
    await until(alpha, runtime, Microphone, (state) => state.asking && !state.queued);
    await drawn(() => leftWorld.notes.microphone?.answer?.("granted"));
    await until(alpha, runtime, Microphone, (state) => !state.asking);
    expect([leftWorld.notes.tape.state, leftWorld.notes.told]).toEqual(["idle", []]);
  });

  it('Lets go of a recording stopped or paused while its microphone still opens (spec/app/notes/recording.md, "Story: Record a voice note")', async () => {
    const world: Scene = { ...scene(), phone: true };
    const opens = Promise.withResolvers<void>();
    const microphone: NonNullable<Scene["notes"]["microphone"]> = { grant: "granted", prompts: 0, settings: 0, startGate: opens.promise };
    world.notes.microphone = microphone;
    const { alpha, runtime } = await openLoadedNotes(world);
    const record = async () => {
      await control("Record voice note");
      await press("Record voice note");
      await until(alpha, runtime, Recorder, (state) => state.phase === "Recording");
    };
    await record();
    await press(/^Stop recording$/);
    await until(alpha, runtime, Recorder, (state) => state.phase === "Idle");
    await drawn(() => opens.resolve());
    // spec/app/notes/recording.md, "The microphone is on only while recording, paused or stopping, always while recording or stopping, and never records during a call"
    await rendered(() => expect(microphone.tape).toBeUndefined());

    const again = Promise.withResolvers<void>();
    microphone.startGate = again.promise;
    await record();
    await press(/^Stop recording$/);
    await until(alpha, runtime, Recorder, (state) => state.phase === "Idle");
    await record();
    const { take } = await runtime.runPromise(Recorder.use((machine) => machine.get()));
    await drawn(() => again.resolve());
    await rendered(async () => {
      await later(alpha, 1000);
      const state = await runtime.runPromise(Recorder.use((machine) => machine.get()));
      expect([state.take, state.phase, state.unsaved > 0, microphone.tape?.state]).toEqual([take, "Recording", true, "recording"]);
    });
    await press(/^Stop recording$/);
    await until(alpha, runtime, Recorder, (state) => state.phase === "Kept" && state.note > 0);

    const paused = Promise.withResolvers<void>();
    microphone.startGate = paused.promise;
    await rendered(() => expect(microphone.tape).toBeUndefined());
    await record();
    await press(/^Pause$/);
    await until(alpha, runtime, Recorder, (state) => state.phase === "Paused");
    await drawn(() => paused.resolve());
    await rendered(() => expect(microphone.tape?.state).toBe("paused"));
  });

  it('Waits for the agent to name me before it says what is left of a recording cut off (spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off")', async () => {
    const world = alphaImage();
    const first = await openLoadedNotes(world);
    await press("Record voice note");
    await rendered(() => expect(world.notes.tape.state).toBe("recording"));
    await drawn(() => world.notes.rollover(27_000));
    await until(first.alpha, first.runtime, Recorder, (state) => state.kept === 1);
    await goHome(first.alpha);
    await first.close();
    world.notes.notification("Pause");
    world.notes.authMeFailures = 100;
    const { alpha } = await open(world, only("home", "view:Notes", "notice"));
    const runtime = notes.runtime(alpha);
    await rendered(() => expect(world.notes.authMeFailures).toBeLessThan(100));
    await later(alpha, 1000);
    // spec/app/notes/recording.md, "A recording cut off waits, paused and without the microphone, holding exactly the segments the phone found, until the owner goes on, keeps or discards it"
    expect(await runtime.runPromise(Recorder.use((machine) => machine.get()))).toMatchObject({ kept: 1, damaged: false });
    delete world.notes.authMeFailures;
    await later(alpha, 1000);
    await until(alpha, runtime, Recorder, (state) => state.recovered && state.phase === "Paused" && state.kept === 1 && !state.damaged);
  });

  it('Takes the note another window saved, and keeps the folder and pin of a new one, while the list is still being read (spec/app/notes/editor.md, "Story: Write a note")', async () => {
    const world: Scene = { ...scene(), phone: true };
    const { alpha, runtime, close } = await openLoadedNotes(world);
    await press("Open Enclave launch");
    await until(alpha, runtime, Editor, (state) => state.showing && state.draft.sync === "Kept");
    world.notes.notes = world.notes.notes.map((row) => row.id === "enclave" ? { ...row, body: "\nThe other window's words" } : row);
    world.notes.revision += 1;
    const listing = Promise.withResolvers<void>();
    const body = () => document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Note']")?.value;
    let reads = 0;
    Object.defineProperty(world.notes, "stateGate", { configurable: true, get: () => (reads++ === 0 ? undefined : listing.promise) });
    try {
      await fill("Note", "My words");
      await later(alpha, 700);
      await until(alpha, runtime, Editor, (state) => state.draft.sync === "Conflicted");
      // spec/app/notes/editor.md, "When a save found a newer revision, only the owner chooses whose to keep"
      await press("Use saved note");
      await rendered(() => expect(body()).toBe("The other window's words"));
    } finally {
      delete world.notes.stateGate;
      listing.resolve();
    }
    await until(alpha, runtime, List, (state) => state.read.status === "Loaded" && state.version === world.notes.revision + 1);
    await press("Back to notes");

    await control("New note");
    await press("New note");
    await until(alpha, runtime, Editor, (state) => state.showing && state.fresh);
    await fill("Title", "Packing");
    const relisting = Promise.withResolvers<void>();
    world.notes.stateGate = relisting.promise;
    try {
      await chooseNotesOption("More", "Pin", true);
      await until(alpha, runtime, Editor, (state) => state.note > 0 && state.draft.sync === "Kept");
      await fill("Note", "Passport");
      await later(alpha, 700);
      await rendered(() => expect(world.notes.notes.find((row) => row.title === "Packing")).toMatchObject({ body: "\nPassport", format: { data: { pinned: true } } }));
    } finally {
      delete world.notes.stateGate;
      relisting.resolve();
    }

    // spec/app/notes/editor.md, "Story: Keep my draft through a restart"
    await fill("Note", "Passport, tickets");
    await hardware("home");
    await until(alpha, runtime, Editor, (state) => !state.showing && waiting(state));
    await close();
    const reopening = Promise.withResolvers<void>();
    world.notes.stateGate = reopening.promise;
    const reopened = await openNotesFromHome(world);
    try {
      await control("Reopen");
      await press("Reopen");
      await later(reopened.alpha, 700);
    } finally {
      delete world.notes.stateGate;
      reopening.resolve();
    }
    await rendered(() => expect(world.notes.notes.find((row) => row.title === "Packing")).toMatchObject({ body: "\nPassport, tickets", format: { data: { pinned: true } } }));
    await until(reopened.alpha, reopened.runtime, Editor, (state) => state.draft.sync === "Kept");
    await press("Back to notes");

    // spec/app/notes/editor.md, "A save in flight carries the draft's revision, creation number and folder, for the owner it was written by, and is the next save"
    const folderId = await narrowedToWork(reopened);
    await control("New note");
    await press("New note");
    await until(reopened.alpha, reopened.runtime, Editor, (state) => state.showing && state.fresh && state.folder > 0);
    await fill("Title", "Filed");
    await hardware("home");
    await until(reopened.alpha, reopened.runtime, Editor, (state) => !state.showing && waiting(state));
    await reopened.close();
    const refiling = Promise.withResolvers<void>();
    world.notes.stateGate = refiling.promise;
    const refiled = await openNotesFromHome(world);
    try {
      await control("Reopen");
      await press("Reopen");
      await later(refiled.alpha, 700);
      await rendered(() => expect(world.notes.notes.find((row) => row.title === "Filed")?.format?.data.folderId).toBe(folderId));
    } finally {
      delete world.notes.stateGate;
      refiling.resolve();
    }
  });

  it('Saves a checklist draft that could not be kept out with its items (spec/app/notes/transfer.md, "Story: Import and export a text file")', async () => {
    const world: Scene = { ...scene(), phone: true };
    world.notes.refusing = true;
    const first = await startFreshNote(world);
    await fill("Title", "Errands");
    await press("Turn into checklist");
    await fill("New item", "Oat milk");
    await press("Add item");
    await hardware("home");
    await until(first.alpha, first.runtime, Editor, (state) => !state.showing && waiting(state) && !state.full);
    await drawn(() => first.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    await control("Reopen");
    await press("Reopen");
    const storing = vi.spyOn(world.secrets, "set").mockImplementation(() => { throw new Error("Secure storage is full"); });
    await fill("New item", "Lemons");
    await press("Add item");
    await later(first.alpha, 1000);
    await until(first.alpha, first.runtime, Editor, (state) => state.full);
    await first.close();
    storing.mockRestore();

    await open(world, only("home", "view:Notes", "notice"));
    await control("Save out draft");
    // spec/app/notes/transfer.md, "The owner imports a text file, exports the note open, or saves out the draft that could not be read back, only when no other operation runs"
    await press("Save out draft");
    await rendered(() => expect(world.notes.saved.map(({ text }) => text)).toEqual(["Errands\n[ ] Oat milk"]));
  });

  it('Keeps an active voice recording alive across Back on discard and leaving Notes, and clears it for another owner (spec/app/notes/recording.md, "Story: Leave Notes while recording"; spec/app/notes/recording.md, "Story: Another owner never hears my recording")', async () => {
    const world = alphaImage();
    const { alpha, runtime } = await openLoadedNotes(world);
    await startRecordingAndAskDiscard(world, alpha, runtime, "Record voice note");
    await hardware("back");
    await until(alpha, runtime, Recorder, (state) => state.ask === "NoAsk" && state.phase === "Recording");
    expect(button("Discard")).toBeUndefined();
    expect(world.notes.tape.state).toBe("recording");

    await goHome(alpha);
    expect(world.notes.tape.state).toBe("recording");

    const nextOwner = numberOf("owner", "recording-owner-two");
    const recordingId = world.notes.tape.recordingId;
    await switchNotesOwner(world, alpha, runtime, "recording-owner-two");
    await rendered(() => expect(world.notes.tape).toMatchObject({
      recordingId, state: "stopped", segments: [{ durationMs: 1000 }],
    }));
    expect(world.notes.told).toEqual(["Start", "End"]);
    await until(alpha, runtime, Recorder, (state) => state.owner === nextOwner && state.phase === "Idle");
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    expect(document.querySelector("[data-alpha-subview=notes-recording]")).toBeNull();
  });

  it('Imports a text file with a dismissible notice (spec/app/notes/transfer.md, "Story: Import and export a text file")', async () => {
    const importWorld: Scene = { ...scene(), phone: true };
    importWorld.notes.documents = { held: false, next: { status: "picked", text: "Imported note body", handle: "doc://1" }, picks: [], written: [] };
    const { alpha, runtime } = await openLoadedNotes(importWorld);
    await chooseNotesOption("Notes options", "Import text note", true);
    await until(alpha, runtime, Transfer, (state) => state.notice === "Done");
    await rendered(() => {
      expect(document.body.textContent).toContain("Saved");
      expect(button("Dismiss")).toBeDefined();
    });
    expect(importWorld.notes.notes.some((item) => item.body.includes("Imported note body") || item.title.includes("Imported note body"))).toBe(true);
    await press("Dismiss");
    await until(alpha, runtime, Transfer, (state) => state.notice === "Quiet");
    expect(button("Dismiss")).toBeUndefined();
  });

  it('Drops late picker answers after leaving Notes (spec/app/notes/transfer.md, "Story: Leave Notes while the picker is open")', async () => {
    const lateWorld: Scene = { ...scene(), phone: true };
    lateWorld.notes.documents = { held: true, next: { status: "picked", text: "Late import" }, picks: [], written: [] };
    const { alpha, runtime } = await openLoadedNotes(lateWorld);
    const countBefore = lateWorld.notes.notes.length;
    await chooseNotesOption("Notes options", "Import text note", true);
    await until(alpha, runtime, Transfer, (state) => state.pick.status === "Loading");
    await goHome(alpha);
    await drawn(() => lateWorld.notes.documents?.answer?.({ status: "picked", text: "Late import" }));
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    expect(lateWorld.notes.notes).toHaveLength(countBefore);
    expect(button("Dismiss")).toBeUndefined();
  });

  it('Erases a single deleted note, unwinds Recently deleted layers on Back, wipes trash for another owner, and reviews voice deletion recovery (spec/app/notes/trash.md, "Story: Erase for good"; spec/app/notes/trash.md, "Story: Leave Recently deleted"; spec/app/notes/trash.md, "Story: Another owner never sees my deleted notes"; spec/app/notes/voiceDeletion.md, "Story: Finish deleting a voice note for good"; spec/app/notes/voiceDeletion.md, "Story: Restart, and another owner")', async () => {
    const world: Scene = { ...scene(), phone: true };
    world.now = 1_795_400_000_000;
    const victimOne = world.notes.notes.pop();
    const victimTwo = world.notes.notes.pop();
    if (victimOne === undefined || victimTwo === undefined) throw new Error("The fixture needs two notes to trash");
    world.notes.trash.push(
      { note: victimOne, deletedAt: new Date(world.now - 60_000).toISOString() },
      { note: victimTwo, deletedAt: new Date(world.now - 30_000).toISOString() },
    );
    const opId = "0b6f1f0e-52b5-4a0c-9d27-4a0f0c3f7a11";
    world.notes.purges = true;
    world.notes.audio.set("sync-recording", { noteId: "gone-note-1", durationMs: 5_000 });
    world.notes.recordingCleanup = [{ operationId: opId, noteId: "gone-note-1", audioId: "sync-recording", deletedAt: new Date(world.now).toISOString() }];

    const { alpha, runtime } = await openLoadedNotes(world);
    const openEraseConfirm = async () => {
      await openRecentlyDeleted(alpha, runtime, 2);
      await press(victimOne.title);
      await until(alpha, runtime, Trash, (state) => state.opened !== 0);
      await press("Delete now");
      await until(alpha, runtime, Trash, (state) => state.question === "AskErase");
    };
    await openEraseConfirm();
    expect(document.querySelector("[role=dialog]")?.textContent).toContain("Permanent.");

    await hardware("back");
    await until(alpha, runtime, Trash, (state) => state.question === "NoQuestion" && state.opened !== 0);
    expect(button("Recover")).toBeDefined();
    await hardware("back");
    await until(alpha, runtime, Trash, (state) => state.opened === 0 && state.showing);
    expect(document.querySelector("[role=dialog]")).toBeNull();
    expect(seeScreen(document)?.controls.map(({ control }) => control.label)).toContain("Back to notes");
    await hardware("back");
    await until(alpha, runtime, Trash, (state) => !state.showing);
    expect(document.querySelector('section[aria-label="Recently deleted"]')).toBeNull();

    await openEraseConfirm();
    await press(/^ ?Delete$/);
    await until(alpha, runtime, Trash, (state) => state.attempt.outcome === "Confirmed" && state.entries.length === 1);
    expect(world.notes.trash.map(({ note: row }) => row.id)).toEqual([victimTwo.id]);

    await until(alpha, runtime, Recovery.Machine, (state) => state.stage === "Asking");
    await rendered(() => expect(document.body.textContent).toContain("Recording deletion needs review"));
    await press("Review");
    await until(alpha, runtime, Recovery.Machine, (state) => state.review.showing);
    expect(document.querySelector("[role=dialog] h2")?.textContent).toBe("Delete the recording?");
    expect(seeScreen(document)?.controls.map(({ control }) => [control.label, control.consequence, control.answers])).toEqual([
      ["Keep recording", undefined, undefined],
      ["Delete recording", "destructive", true],
    ]);
    await pressOnTop("Keep recording");
    await until(alpha, runtime, Recovery.Machine, (state) => state.stage === "Free");
    expect(document.body.textContent).not.toContain("Recording deletion needs review");

    world.notes.trash = [];
    world.notes.recordingCleanup = [];
    await switchNotesOwner(world, alpha, runtime, "trash-owner-two");
    expect(document.querySelector('section[aria-label="Recently deleted"]')).toBeNull();
    await openRecentlyDeleted(alpha, runtime, 0);
    await rendered(() => expect(document.body.textContent).toContain("No recently deleted notes"));
  });

  it('Reports voice playback stop trouble and clears an open voice note when another owner signs in (spec/app/notes/voice.md, "Story: Listen to a voice note"; spec/app/notes/voice.md, "Story: Another owner never hears my voice notes")', async () => {
    const world: Scene = { ...scene(), phone: true };
    world.notes.haltRefused = true;
    world.notes.audio.set("sync-recording", { noteId: "sync", durationMs: 408_000 });
    world.notes.notes = world.notes.notes.map((item) => item.id === "sync" && item.format !== undefined
      ? { ...item, format: { ...item.format, data: { ...item.format.data, audioId: "sync-recording" } } }
      : item);
    const { alpha, runtime } = await openSavedVoiceNote(world);

    await press("Play recording");
    await until(alpha, runtime, Voice, (state) => state.play.status === "Loading");
    await control("Stop recording playback");
    await press("Stop recording playback");
    await until(alpha, runtime, Voice, (state) => state.unconfirmed);
    await rendered(() => expect(document.body.textContent).toContain("Couldn't stop playback"));

    world.notes.notes = [];
    await switchNotesOwner(world, alpha, runtime, "voice-owner-two");
    await rendered(() => {
      expect(button("Play recording")).toBeUndefined();
      expect(button("Stop recording playback")).toBeUndefined();
      expect(document.body.textContent).toContain("No notes");
    });
  });

  // spec/app/notes/index.md, "Pinned notes come first, then the rest, narrowed to the chosen folder"
  it('Filters notes live by title, body, and checklist text, preserves pinned order, and toggles persisted 2-column grid mode (spec/app/notes/index.md, "Pinned notes come first, then the rest, narrowed to the chosen folder")', async () => {
    localStorage.removeItem("alpha.notes.layout");
    try {
      const world = scene();
      await openLoadedNotes(world);

      const searchInput = document.querySelector<HTMLInputElement>('input[aria-label="Search notes"]');
      expect(searchInput).not.toBeNull();
      expect(searchInput?.placeholder).toBe("Search notes...");

      await fill("Search notes", "oat milk");
      await rendered(() => {
        const titles = [...document.querySelectorAll<HTMLButtonElement>("button[data-alpha-notes-row]")].map((row) => row.getAttribute("aria-label"));
        expect(titles).toEqual(["Open Groceries"]);
      });

      await fill("Search notes", "zzzz-no-such-note");
      await rendered(() => {
        expect(document.body.textContent).toContain("No matching notes");
        expect(document.querySelectorAll("button[data-alpha-notes-row]")).toHaveLength(0);
      });

      await press("Clear search");
      await rendered(() => {
        const titles = [...document.querySelectorAll<HTMLButtonElement>("button[data-alpha-notes-row]")].map((row) => row.getAttribute("aria-label"));
        expect(titles[0]).toBe("Open Enclave launch");
        expect(titles.length).toBeGreaterThan(1);
      });

      await press("Switch to grid view");
      await rendered(() => {
        expect(document.querySelector("[data-notes-grid]")).not.toBeNull();
        expect(document.querySelectorAll("button[data-notes-card]").length).toBeGreaterThan(0);
        expect(localStorage.getItem("alpha.notes.layout")).toBe("grid");
      });

      await press("Switch to list view");
      await rendered(() => {
        expect(document.querySelector("[data-notes-grid]")).toBeNull();
        expect(localStorage.getItem("alpha.notes.layout")).toBe("list");
      });
    } finally {
      localStorage.removeItem("alpha.notes.layout");
    }
  });

  // spec/app/notes/editor.md, "Story: Write a note"
  it('Clears completed checklist items through the real note-edit save path without losing unchecked items (spec/app/notes/editor.md, "Story: Write a note")', async () => {
    const world = { ...scene(), phone: true };
    const { alpha, runtime } = await openLoadedNotes(world);

    await press("Open Groceries");
    await until(alpha, runtime, Editor, (state) => state.showing && state.kind === "Checklist");

    // spec/app/shell/haptics.md, "A click earns feedback only from a control that takes it: a switch, or a dialog's button that removes or overwrites something": ticking an item feels like turning on, unticking it like turning off.
    await press("Check Lemons");
    await vi.waitFor(() => expect(world.settings.haptics).toEqual(["toggle-on"]));
    await press("Uncheck Lemons");
    await vi.waitFor(() => expect(world.settings.haptics).toEqual(["toggle-on", "toggle-off"]));

    await rendered(() => {
      expect(button("Clear completed")).toBeDefined();
    });

    await press("Clear completed");
    await rendered(() => {
      const items = [...document.querySelectorAll<HTMLInputElement>('input[aria-label="Item"]')].map((el) => el.value);
      expect(items).toEqual(["Espresso beans", "Lemons", "Sourdough from Tartine"]);
      expect(button("Clear completed")).toBeUndefined();
    });

    await press("Done");
    await until(alpha, runtime, Editor, (state) => !state.showing);
    const saved = world.notes.notes.find((n) => n.id === "groceries");
    expect(saved).toBeDefined();
    const savedItems = saved?.format?.data?.items;
    expect(savedItems).toEqual([
      { t: "Espresso beans", done: false },
      { t: "Lemons", done: false },
      { t: "Sourdough from Tartine", done: false },
    ]);
  });
});
