import { isDeepStrictEqual } from "node:util";
import type { Page } from "playwright";
import { note, notesScene, prepared } from "../../fakes/notes.ts";
import { textReview } from "../../fakes/text-review.ts";
import type { Scene } from "../../fakes/scene.ts";
import type { AreaFlows, Capture, PhoneWorld } from "../flow.ts";
import { awayAndBack, standalone } from "../steps.ts";

const button = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" }).filter({ visible: true }).last();
const tap = (page: Page, name: string | RegExp) => button(page, name).click();
const text = (page: Page, words: string | RegExp) => page.getByText(words).filter({ visible: true }).first().waitFor();

/** `item` chosen from the menu that `trigger` opens. */
async function choose(page: Page, trigger: string, item: string | RegExp) {
  await tap(page, trigger);
  await page.getByRole("menuitem", { name: item }).last().click();
}

/** Notes opened from Home, once its list shows `first`. */
async function notesList(capture: Capture, first = "Open Enclave launch") {
  await capture.open("Notes");
  await button(capture.page, first).waitFor({ timeout: 60_000 });
}

/** Both reopening Notes from Home and foregrounding the standalone task refresh the list. */
async function refreshList(capture: Capture) {
  if (standalone(capture.page, "Notes")) await awayAndBack(capture.page, 500);
  else {
    await capture.press("home");
    await capture.open("Notes");
  }
}

/** The note `title` opened from the list. */
async function openNote(page: Page, title: string) {
  await tap(page, `Open ${title}`);
  await page.locator("[data-alpha-subview]").filter({ hasNot: page.locator("[data-alpha-subview=notes-list]") }).last().waitFor();
  await page.waitForTimeout(500);
}

/** The page restarted, and Notes in front again, whether it comes back by itself, with a recording it offers, or from Home. */
async function restart(capture: Capture, first: string) {
  const { page } = capture;
  await page.reload();
  const home = page.locator("[data-alpha-home-layer]:not([inert])");
  await button(page, first).or(page.getByRole("region", { name: "Voice recording" })).or(home).first().waitFor({ timeout: 60_000 });
  if (await home.isVisible()) await notesList(capture, first);
}

/** Recently deleted opened from the Notes options. */
async function recentlyDeleted(page: Page) {
  await choose(page, "Notes options", "Recently deleted");
  await page.getByRole("region", { name: "Recently deleted" }).waitFor();
}

/** The two oldest notes moved to Recently deleted, a minute and a day ago. */
function deletedTwo(world: Scene) {
  const radiator = world.notes.notes.pop();
  const gifts = world.notes.notes.pop();
  if (radiator === undefined || gifts === undefined) throw new Error("the notes fixture lost its last two notes");
  world.notes.trash.push({ note: gifts, deletedAt: new Date(Date.now() - 26 * 3_600_000).toISOString() }, { note: radiator, deletedAt: new Date(Date.now() - 60_000).toISOString() });
}

/** What the agent holds of an erased voice note whose recording its phone has not confirmed gone (`eraseIn`, plugin-notes/src/collection.vibe). */
function receipt(operationId: string, noteId: string, audioId: string) {
  return { operationId, noteId, audioId, deletedAt: new Date(Math.floor(Date.now() / 1000) * 1000 - 3_600_000).toISOString() };
}

type Phone = { readonly alphaCapture: { readonly world: { readonly notes: { readonly microphone?: { readonly answer?: unknown; readonly prompts: number; readonly settings: number }; readonly documents?: { readonly answer?: unknown } } } } };

/** Every write to the store held on its way until the returned release is called. */
function holdWrites(world: Scene) {
  let release = () => {};
  world.notes.interactGate = new Promise<void>((resolve) => { release = resolve; });
  return () => {
    delete world.notes.interactGate;
    release();
  };
}

/** The store's refusal of a deletion over a revision it moved past, as eliza's `/api/notes/interact` answers it (plugin-notes agent.vibe:659, collection.vibe:63). */
const conflict = (() => {
  const text = "The notes changed since this edit was prepared. Read the note again and reconcile the requested edit; nothing changed.";
  return { status: 409, json: { requestId: "notes-conflict", success: false, error: text, result: { success: false, text, error: text, data: { code: "NOTES_EDIT_CONFLICT" } } } };
})();

/** Each deletion sent to the store cut off before it is answered, or refused as overtaken. */
async function deletions(page: Page, answer: "abort" | "conflict") {
  await page.route("**/api/notes/interact", (route) => {
    const body = route.request().postDataJSON() as { readonly capability?: string };
    if (body.capability !== "delete-note") return route.fallback();
    return answer === "abort" ? route.abort("connectionreset") : route.fulfill(conflict);
  });
}

/** `words` typed to the conversation open over Notes, and its reply waited for. */
async function say(page: Page, words: string, reply: string) {
  await page.getByLabel("Message Alpha").fill(words);
  await tap(page, "Send");
  await text(page, reply);
  await page.waitForTimeout(1500);
}

/** The fake phone's microphone, as Android holds it. */
const microphoneOf = (page: Page) => page.evaluate(() => (globalThis as unknown as Phone).alphaCapture.world.notes.microphone);

/** Android's microphone prompt or document picker, once it is open on the fake phone. */
async function opened(page: Page, what: "microphone" | "documents") {
  await page.waitForFunction((which) => (globalThis as unknown as Phone).alphaCapture.world.notes[which]?.answer !== undefined, what);
}

const field = "field";
const fieldAudio = "field-recording";

/** A voice note the agent holds with its audio and no transcript yet, two segments long. */
function fieldRecording(world: Scene) {
  world.notes.notes.unshift(note(field, "Field recording", "", Date.now() - 5 * 60_000, {
    kind: "voice", data: { recordingId: fieldAudio, audio: { audioId: fieldAudio, durationMs: 32_000 }, segments: [{ durationMs: 22_000 }, { durationMs: 10_000 }] },
  }));
}

/** Pin a note, make a folder, file a note into it, narrow the list to it, rename and delete it, and meet a pin overtaken and one unconfirmed. */
async function organise(capture: Capture) {
  const { page, shot, world } = capture;
  await notesList(capture);
  await openNote(page, "Gift ideas · Priya");
  await tap(page, "More");
  await shot("More over Gift ideas: Pin offered");
  await page.getByRole("menuitem", { name: "Pin" }).click();
  await tap(page, "Done");
  await shot("Gift ideas pinned");
  await tap(page, "Notes options");
  await shot("the Notes options");
  await page.getByRole("menuitem", { name: "New folder" }).click();
  await page.getByLabel("Folder name").fill("Home");
  await shot("naming a new folder");
  await tap(page, "Save");
  const folders = page.getByRole("navigation", { name: "Note folders" });
  await folders.or(page.getByText(/Couldn't update/)).first().waitFor();
  await shot("after saving the folder");
  if (await folders.isVisible()) await filed(capture);
  else {
    await tap(page, "Reconnect");
    await button(page, "Open Groceries").waitFor();
  }
  world.notes.revision += 1;
  await openNote(page, "Groceries");
  await choose(page, "More", "Pin");
  await tap(page, "Done");
  await text(page, /Couldn't update|Change unconfirmed/);
  await shot("a pin over a revision the store moved past");
  world.notes.refusing = true;
  await openNote(page, "Radiator");
  await choose(page, "More", "Pin");
  await tap(page, "Done");
  await text(page, /Couldn't update|Change unconfirmed/);
  await shot("a pin whose answer never came: unconfirmed");
}

/** A note filed into the folder just made, the list narrowed to it, the folder renamed, then deleted. */
async function filed({ page, shot }: Capture) {
  const chip = (name: string) => page.getByRole("navigation", { name: "Note folders" }).getByRole("button", { name }).click();
  await chip("Home");
  await page.waitForTimeout(800);
  await shot("the Home folder, nothing filed in it yet");
  await tap(page, "Clear filter");
  await openNote(page, "Radiator");
  await tap(page, "More");
  await shot("More offers Move to Home");
  await page.getByRole("menuitem", { name: "Move to Home" }).click();
  await tap(page, "Done");
  await chip("Home");
  await shot("narrowed to the Home folder");
  await choose(page, "Notes options", "Rename folder");
  await page.getByLabel("Folder name").fill("Flat");
  await shot("renaming the folder");
  await tap(page, "Save");
  await shot("the folder renamed");
  await choose(page, "Notes options", "Delete folder");
  await button(page, "Open Radiator").waitFor();
  await page.waitForTimeout(800);
  await shot("the folder deleted: Radiator listed in no folder");
}

/** The agent serving the next owner now, with one note of theirs. */
function theirs(world: Scene) {
  world.notes.refusing = false;
  world.notes.ownerIdentity = "next-owner";
  world.notes.owner = "next-agent";
  world.notes.notes = [note("theirs", "Their shopping", "Bread, eggs", Date.now())];
  world.notes.trash = [];
  delete world.notes.recordingCleanup;
  world.notes.revision += 1;
}

/** The agent serving me again, with my notes. */
function mine(world: Scene) {
  world.notes.ownerIdentity = "cloud-owner";
  world.notes.owner = "agent-owner";
  world.notes.notes = notesScene().notes;
  world.notes.revision += 1;
}

/** The phone handed to the next owner, whose agent holds one note of theirs, then restarted. */
async function nextOwner(capture: Capture) {
  theirs(capture.world);
  await restart(capture, "Open Their shopping");
}

/** The phone handed back to me, whose agent holds my notes again, then restarted. */
async function firstOwner(capture: Capture, first: string) {
  mine(capture.world);
  await restart(capture, first);
}

/** Android puts Alpha behind another app, or brings it back: the WebView's page turns hidden or visible, which a headless browser's never does. */
const behind = (page: Page, hidden: boolean) => page.evaluate((now) => {
  Object.defineProperty(document, "visibilityState", { configurable: true, get: () => (now ? "hidden" : "visible") });
  Object.defineProperty(document, "hidden", { configurable: true, get: () => now });
  document.dispatchEvent(new Event("visibilitychange"));
}, hidden);

/** The phone handed over as it lies, Notes in front and whatever is open over it: Alpha behind another app a moment, and `to` its agent's owner when it is back. */
async function handedOver({ page, world }: Capture, to: (world: Scene) => void, first: string) {
  await behind(page, true);
  to(world);
  await page.waitForTimeout(500);
  await behind(page, false);
  await button(page, first).waitFor({ timeout: 30_000 });
  await page.waitForTimeout(800);
}

/** A phone whose secure store, recorder and kept recordings outlive the page, as Android's do: the tab keeps them between reloads, a recording left running paused as a crash leaves it. */
function durable(world: PhoneWorld) {
  const name = "alpha-capture-durable";
  type Recorder = NonNullable<PhoneWorld["notes"]["microphone"]>;
  const kept = JSON.parse(sessionStorage.getItem(name) ?? "{}") as { secrets?: [string, string][]; audio?: [string, { noteId: string; durationMs: number }][]; tape?: NonNullable<Recorder["tape"]> };
  for (const [key, value] of kept.secrets ?? []) world.secrets.set(key, value);
  for (const [key, value] of kept.audio ?? []) world.notes.audio.set(key, value);
  const microphone: Recorder = { grant: "granted", prompts: 0, settings: 0, ...(kept.tape === undefined ? {} : { tape: kept.tape }) };
  world.notes.microphone = microphone;
  world.notes.documents = { held: false, next: { status: "picked", handle: "content://documents/porch-light.txt" }, picks: [], written: [] };
  addEventListener("pagehide", () => {
    const tape = microphone.tape;
    const left = tape?.state === "recording" ? { ...tape, state: "paused", heldMs: tape.heldMs + Date.now() - tape.since, since: Date.now() } : tape;
    sessionStorage.setItem(name, JSON.stringify({ secrets: [...world.secrets], audio: [...world.notes.audio], ...(left === undefined ? {} : { tape: left }) }));
  });
}

/** The page restarted, and whatever Notes shows then, whether it comes back by itself or from Home. */
async function reopened(capture: Capture) {
  const { page } = capture;
  await page.reload();
  const home = page.locator("[data-alpha-home-layer]:not([inert])");
  await home.or(page.getByRole("region", { name: "Voice recording" })).or(page.locator("[data-alpha-subview=notes-list]")).first().waitFor({ timeout: 60_000 });
  await page.waitForTimeout(1500);
  if (await home.isVisible()) await capture.open("Notes");
  await page.waitForTimeout(3000);
}

/** The phone's kept draft turned into words it cannot read back. */
const garbleDraft = (capture: Capture) => capture.onPhone((world) => {
  for (const key of [...world.secrets.keys()]) if (key.startsWith("notes-draft:")) world.secrets.set(key, JSON.stringify("Porch light: check the bulb, then"));
});

/** A new note written while the store takes no writes, and left unsaved above the list. */
async function unsavedDraft({ page, world }: Capture) {
  world.notes.refusing = true;
  await tap(page, "New note");
  await page.getByLabel("Title").fill("Porch light");
  await page.getByLabel("Note", { exact: true }).fill("Check the bulb, then the switch");
  await text(page, "Couldn't save");
  await tap(page, "Back to notes");
  await text(page, "Unsaved Porch light");
}

/** The owner's pause, resume or stop on the recording's notification, as Android tells the page of it. */
const onNotification = (capture: Capture, state: "paused" | "recording" | "stopped") => capture.onPhone((world, to) => {
  const tape = world.notes.microphone?.tape;
  if (tape === undefined) return;
  tape.heldMs += tape.state === "recording" ? Date.now() - tape.since : 0;
  Object.assign(tape, { state: to, since: Date.now() });
  world.notes.tellRecorder?.();
}, state);

/** Android's recorder at rest, as it is once a kept recording's audio was handed on to the note. */
const handedOn = (capture: Capture) => capture.onPhone((world) => {
  if (world.notes.microphone) delete world.notes.microphone.tape;
});

/** A recording begun from the list, `ms` long so far. */
async function record(page: Page, ms: number) {
  await tap(page, "Record voice note");
  await text(page, "Recording");
  await page.waitForTimeout(ms);
}

/** Each write of `capability` to the store answered as `answer` says: refused as overtaken, its connection cut before it arrives or only once it landed, landed and never answered, or never even sent on. */
const answering = (page: Page, capability: string, answer: "conflict" | "cut" | "landed" | "unheard" | "never") => page.route("**/api/notes/interact", async (route) => {
  const body = route.request().postDataJSON() as { readonly capability?: string };
  if (body.capability !== capability) return route.fallback();
  if (answer === "landed" || answer === "unheard") await route.fetch();
  if (answer === "never" || answer === "unheard") return;
  if (answer === "conflict") return route.fulfill(conflict);
  await route.abort("connectionreset");
});

const unanswered = (page: Page) => page.unroute("**/api/notes/interact");

/** The store's reads held on their way until the returned release is called. */
function holdReads(world: Scene) {
  let release = () => {};
  world.notes.stateGate = new Promise<void>((resolve) => { release = resolve; });
  return () => {
    delete world.notes.stateGate;
    release();
  };
}

/** The conversation opened over Notes from its dock. */
/** What eliza's agent says of a request the owner reviews on the phone (agent-host `device-actions/proposal/action.vibe`, `reviewText`). */
export const reviewed = "Review this request on your phone before it can run.";

export function pending(world: Scene, id: string, operation: Parameters<typeof textReview>[2], minutes: number) {
  const review = world.telephony.textReview ?? textReview(world.notes.owner, id, operation);
  world.telephony.textReview = review;
  review.proposal.id = id;
  review.proposal.state = "pending";
  review.proposal.expiresAt = new Date(Date.now() + minutes * 60_000).toISOString();
  review.proposal.payload.operation = operation;
  return review;
}

/**
 * The agent's next turn: a Notes change `id` of `operation` proposed for the owner's review, as eliza's plugin-notes grounds it (`device-proposals.vibe`):
 * reviewed, so it names no message of the owner's (agent-host `proposal/offer.vibe` `carriesMessage`, `proposal-review.vibe` `devicePayload`).
 */
export function proposes(world: Scene, id: string, operation: Parameters<typeof textReview>[2], minutes = 5) {
  pending(world, id, operation, minutes);
  world.ask.nextReplyChunks = [reviewed];
  world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
}

async function converse(page: Page) {
  await tap(page, "Open conversation");
  await page.getByLabel("Message Alpha").waitFor();
  await page.waitForTimeout(800);
}

async function unreadableDraft(capture: Capture) {
  await notesList(capture);
  await unsavedDraft(capture);
  await garbleDraft(capture);
  await restart(capture, "Open Enclave launch");
  await text(capture.page, "Draft unreadable");
}

async function refusedNewNote(capture: Capture, title: string, body?: string) {
  const { page, world } = capture;
  await notesList(capture);
  world.notes.refusing = true;
  await tap(page, "New note");
  await page.getByLabel("Title").fill(title);
  if (body !== undefined) await page.getByLabel("Note", { exact: true }).fill(body);
  await text(page, "Couldn't save");
}

async function refusedUnsavedDraft(capture: Capture, title: string) {
  await refusedNewNote(capture, title);
  await tap(capture.page, "Back to notes");
  await text(capture.page, `Unsaved ${title}`);
}

async function playDesignSync(capture: Capture) {
  const { page } = capture;
  await notesList(capture);
  await openNote(page, "Design sync");
  await tap(page, "Play recording");
  await button(page, "Stop recording playback").waitFor();
}

function fieldAudioPhone(world: PhoneWorld) {
  world.notes.audio.set("field-recording", { noteId: "field", durationMs: 32_000 });
  world.voice.noteTranscription = (window) => Promise.resolve(window.offsetMs === 0 ? "The gate closes at dusk, so we start at four." : "Bring the long lens and a spare battery.");
}

async function removeWebSource(page: Page) {
  await choose(page, "More", "Remove source");
  await page.getByRole("button", { name: "Remove", exact: true }).click();
  await button(page, "Open Groceries").waitFor();
  await page.waitForTimeout(1500);
}

async function startRecording(capture: Capture, ms: number) {
  await notesList(capture);
  await record(capture.page, ms);
}

function promptMicrophone(world: PhoneWorld) {
  world.notes.microphone = { grant: "prompt", prompts: 0, settings: 0 };
}

function grantedMicrophone(world: PhoneWorld) {
  world.notes.microphone = { grant: "granted", prompts: 0, settings: 0 };
}

async function openMicPrompt(capture: Capture) {
  await notesList(capture);
  await tap(capture.page, "Record voice note");
  await opened(capture.page, "microphone");
}

export const notes: AreaFlows = {
  area: "notes",
  flows: [
    {
      id: "list",
      title: "My notes: loading, pinned first, unreachable, reconnected, read again",
      stories: ['spec/app/notes/index.md, "Story: See my notes"'],
      world(world) {
        const older = ["Boiler service", "Book club picks", "Bike fit numbers", "Wedding toast ideas", "Plant watering", "Tax documents", "Dentist questions", "Paint colours"];
        older.forEach((title, at) => world.notes.notes.push(note(`older-${String(at)}`, title, "A line or two kept for later", Date.now() - (300 + at * 40) * 86_400_000)));
      },
      async run(capture) {
        const { page, shot, world } = capture;
        let answer = () => {};
        world.notes.stateGate = new Promise<void>((resolve) => { answer = resolve; });
        await capture.open("Notes");
        await page.waitForTimeout(1500);
        await shot("the list loading");
        delete world.notes.stateGate;
        answer();
        await button(page, "Open Enclave launch").waitFor({ timeout: 60_000 });
        await shot("notes listed, pinned first");
        await page.mouse.move(195, 600);
        await page.mouse.wheel(0, 1600);
        await page.waitForTimeout(800);
        await shot("the bottom of the list");
        world.notes.failing = true;
        await refreshList(capture);
        await text(page, "Notes unavailable");
        await shot("notes unavailable, Reconnect offered");
        world.notes.failing = false;
        await tap(page, "Reconnect");
        await button(page, "Open Enclave launch").waitFor();
        await shot("reconnected");
        world.notes.notes.unshift(note("laptop", "Added on the laptop", "Written in the agent's web view", Date.now()));
        world.notes.revision += 1;
        await refreshList(capture);
        await button(page, "Open Added on the laptop").waitFor();
        await shot("Notes opened again: a note made elsewhere, read again");
      },
    },
    {
      id: "empty",
      title: "No notes yet, and a long one",
      stories: ['spec/app/notes/index.md, "Story: See my notes"'],
      world(world) {
        world.notes.notes = [];
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await capture.open("Notes");
        await text(page, "No notes");
        await shot("no notes");
        world.notes.notes.push(note("long", "A very long title for a note that keeps going well past the width of the phone screen", "First line of a long body that also runs past the edge of the screen to show how a preview is cut", Date.now()));
        world.notes.revision += 1;
        await refreshList(capture);
        await button(page, /^Open A very long title/).waitFor();
        await shot("one note with a long title and preview");
      },
    },
    {
      id: "open-kinds",
      title: "Each kind of note opens in its own view",
      stories: [
        'spec/app/notes/index.md, "Story: Open a note"',
        'spec/app/notes/note.md, "Story: Say what a note is"',
        'spec/app/notes/note.md, "Story: Keep one thing open at a time"',
        'spec/app/notes/linkNote.md, "Story: Leave a link note"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await openNote(page, "Enclave launch");
        await shot("a text note in the editor");
        await tap(page, "Back to notes");
        await openNote(page, "Groceries");
        await shot("a checklist in the editor");
        await tap(page, "Back to notes");
        await openNote(page, "Design sync");
        await shot("a voice note with its summary and transcript");
        await page.mouse.move(195, 500);
        await page.mouse.wheel(0, 900);
        await shot("the voice note's transcript, scrolled");
        await tap(page, "Back to notes");
        await openNote(page, "The case for on-device agents");
        await shot("a link note with its passages");
        await choose(page, "More", "Remove source");
        await text(page, "Remove web source?");
        await shot("one question over the link note");
        await capture.press("back");
        await shot("Back closed the question, the link note stays");
        await capture.press("back");
        await button(page, "Open Groceries").waitFor();
        await shot("Back again closed the link note");
      },
    },
    {
      id: "write",
      title: "Write a note, a checklist, and change one",
      stories: ['spec/app/notes/editor.md, "Story: Write a note"'],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await tap(page, "New note");
        await page.getByLabel("Title").waitFor();
        await shot("a new, empty note");
        await page.getByLabel("Title").fill("Studio invoice");
        await page.getByLabel("Note", { exact: true }).fill("Send by Friday\nInclude the March sessions");
        await shot("a new note typed");
        await tap(page, "More");
        await shot("More over a new note: Share, Pin, Delete");
        await page.getByRole("menuitem", { name: "Pin" }).click();
        await shot("the new note pinned from More");
        await tap(page, "Done");
        await button(page, "Open Studio invoice").waitFor();
        await shot("the new note among the pinned");
        await openNote(page, "Groceries");
        const release = holdWrites(capture.world);
        try {
          await page.getByLabel("Check Espresso beans").click();
          await page.getByLabel("New item").fill("Basil");
          await tap(page, "Add item");
          await text(page, "Saving…");
          await shot("a checklist ticked and added to");
        } finally {
          release();
        }
        await page.getByText("Saving…", { exact: true }).waitFor({ state: "hidden" });
        const items = capture.world.notes.notes.find(({ id }) => id === "groceries")?.format?.data.items;
        if (!Array.isArray(items) || !isDeepStrictEqual(items[1], { t: "Espresso beans", done: true })
          || !isDeepStrictEqual(items.at(-1), { t: "Basil", done: false })) throw new Error("The checklist edits were not saved");
        await shot("the saved checklist with the checked and added items");
        await tap(page, "Turn into text");
        await shot("the checklist turned into text");
        await tap(page, "Turn into checklist");
        await tap(page, "Done");
        await button(page, "Open Groceries").waitFor();
        await shot("the list after the checklist was saved");
        await openNote(page, "Studio invoice");
        await page.getByLabel("Note", { exact: true }).fill("Send by Monday");
        await shot("an edit being saved");
        await tap(page, "Done");
        await shot("the edit kept");
        await tap(page, "New note");
        await page.getByLabel("Title").fill("Scrap this");
        await choose(page, "More", "Delete");
        await page.locator("[data-alpha-subview=notes-list]").waitFor();
        await page.waitForTimeout(800);
        await shot("the new note discarded from More: nothing kept");
        await choose(page, "Notes options", "New folder");
        await page.getByLabel("Folder name").fill("Work");
        await tap(page, "Save");
        await page.getByRole("navigation", { name: "Note folders" }).getByRole("button", { name: "Work" }).click();
        await tap(page, "New note");
        await page.getByLabel("Title").fill("Quarterly review");
        await page.getByLabel("Note", { exact: true }).fill("Agenda for Thursday");
        await tap(page, "Done");
        await button(page, "Open Quarterly review").waitFor();
        await shot("a note made inside the Work folder, listed there");
      },
    },
    {
      id: "write-again",
      title: "A second new note, one left untouched, and a pin asked during a save that fails",
      stories: ['spec/app/notes/editor.md, "Story: Write a note"'],
      world(world) {
        world.notes.notes.push(note("new", "New note", "Left as it was named", Date.now() - 3_600_000));
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await tap(page, "New note");
        await page.getByLabel("Title").waitFor();
        await page.waitForTimeout(800);
        await shot("a second new note: named New note 2");
        await tap(page, "Back to notes");
        await page.locator("[data-alpha-subview=notes-list]").waitFor();
        await page.waitForTimeout(2500);
        await shot("left untouched: no New note 2 and nothing unsaved");
        await tap(page, "New note");
        await page.getByLabel("Title").waitFor();
        await tap(page, "Done");
        await page.locator("[data-alpha-subview=notes-list]").waitFor();
        await page.waitForTimeout(2500);
        await shot("Done on an untouched note: none listed");
        await openNote(page, "Radiator");
        const release = holdWrites(world);
        await page.getByLabel("Note", { exact: true }).fill("Call the landlord Monday");
        await text(page, "Saving…");
        await choose(page, "More", "Pin");
        await tap(page, "More");
        await page.waitForTimeout(500);
        await shot("Pin asked during the save: Unpin shown, waiting");
        await page.keyboard.press("Escape");
        world.notes.refusing = true;
        release();
        await text(page, "Couldn't save");
        await page.waitForTimeout(1500);
        await shot("the save failed: only its own failure told");
        await tap(page, "More");
        await page.waitForTimeout(500);
        await shot("More again: Pin, the pin asked forgotten");
      },
    },
    {
      id: "more-trouble",
      title: "More over a note that met a newer one, and one found deleted",
      stories: ['spec/app/notes/editor.md, "Story: Write a note"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await openNote(page, "Enclave launch");
        world.notes.notes = world.notes.notes.map((one) => one.id === "enclave" ? { ...one, body: "\nMoved to Thursday", updatedAt: new Date().toISOString() } : one);
        world.notes.revision += 1;
        await page.getByLabel("Note", { exact: true }).fill("Dry run Monday");
        await text(page, "Note changed");
        await tap(page, "More");
        await page.waitForTimeout(500);
        await shot("More over a note that changed elsewhere: what is off");
        await page.keyboard.press("Escape");
        await tap(page, "Use saved note");
        await page.waitForTimeout(1500);
        await tap(page, "Done");
        await openNote(page, "Gift ideas · Priya");
        world.notes.notes = world.notes.notes.filter((one) => one.id !== "gifts");
        world.notes.revision += 1;
        await page.getByLabel("Note", { exact: true }).fill("Film camera, a print");
        await text(page, "Note deleted");
        await tap(page, "More");
        await page.waitForTimeout(500);
        await shot("More over a note found deleted: what is off");
      },
    },
    {
      id: "removed-open",
      title: "A link note and a voice note removed elsewhere while I have them open",
      stories: ['spec/app/notes/linkNote.md, "Story: Open a link note"', 'spec/app/notes/voice.md, "Story: Read and use the transcript"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const gone = async (id: string) => {
          world.notes.notes = world.notes.notes.filter((one) => one.id !== id);
          world.notes.revision += 1;
          await behind(page, true);
          await page.waitForTimeout(1000);
          await behind(page, false);
          await page.waitForTimeout(6000);
        };
        await notesList(capture);
        await openNote(page, "The case for on-device agents");
        await gone("agents");
        await shot("the link note removed elsewhere while I was in another app: nothing accepted");
        await tap(page, "Back to notes");
        await button(page, "Open Design sync").waitFor();
        await openNote(page, "Design sync");
        await gone("sync");
        await shot("the voice note removed elsewhere while I was in another app");
      },
    },
    {
      id: "voice-elsewhere",
      title: "A voice note made elsewhere, whose audio this phone does not hold",
      stories: ['spec/app/notes/voice.md, "Story: Listen to a voice note"'],
      world(world) {
        world.notes.notes.unshift(note("elsewhere", "Standup", "", Date.now() - 5 * 60_000, {
          kind: "voice", data: { lines: [{ s: "Maya Chen", t: "The build is green again.", at: 0 }, { s: "me", t: "Then we ship after lunch.", at: 8 }], summary: ["Ship after lunch"] },
        }));
      },
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture, "Open Standup");
        await openNote(page, "Standup");
        await shot("no player, the lines alone");
        await page.getByText("The build is green again.", { exact: true }).last().click();
        await page.waitForTimeout(1000);
        await shot("a line tapped: nothing plays");
      },
    },
    {
      id: "draft-unsure",
      title: "A draft the phone cannot read back, saved out with the write unknown",
      phone: durable,
      stories: ['spec/app/notes/transfer.md, "Story: Import and export a text file"', 'spec/app/notes/editor.md, "Story: Keep my draft through a restart"'],
      async run(capture) {
        const { page, shot } = capture;
        await unreadableDraft(capture);
        await capture.onPhone((world) => {
          if (world.notes.documents) world.notes.documents.wrote = "unverified";
        });
        await tap(page, "Save out draft");
        await text(page, "Save unconfirmed");
        await page.waitForTimeout(800);
        await shot("the write unknown: check the file, the draft still held");
        await tap(page, "Discard draft");
        await page.waitForTimeout(800);
        await shot("still asked before the draft is dropped");
      },
    },
    {
      id: "save-trouble",
      title: "A save that fails, meets a newer note, or finds it deleted",
      stories: ['spec/app/notes/editor.md, "Story: Write a note"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await openNote(page, "Enclave launch");
        world.notes.refusing = true;
        await page.getByLabel("Title").fill("Enclave launch plan");
        await text(page, "Couldn't save");
        await shot("the save failed, Try again offered");
        world.notes.refusing = false;
        const save = (operation: "update-note" | "create-note" = "update-note") =>
          page.waitForResponse((response) => new URL(response.url()).pathname.endsWith("/api/notes/interact")
            && response.request().method() === "POST" && response.request().postData()?.includes(operation) === true
            && response.ok());
        await Promise.all([save(), tap(page, "Try again")]);
        await button(page, "Try again").waitFor({ state: "hidden" });
        if (!world.notes.notes.some((item) => item.id === "enclave" && item.title === "Enclave launch plan")) {
          throw new Error("Try again did not save the edited title");
        }
        await shot("the save went through on Try again");
        world.notes.revision += 1;
        await page.getByLabel("Note", { exact: true }).fill("Confirm attestation flow\nDry run Monday");
        await text(page, "Note changed");
        await shot("the note changed elsewhere: Keep mine or Use saved note");
        await Promise.all([save(), tap(page, "Keep mine")]);
        await button(page, "Keep mine").waitFor({ state: "hidden" });
        if (!world.notes.notes.some((item) => item.id === "enclave" && item.body === "\nConfirm attestation flow\nDry run Monday")) {
          throw new Error("Keep mine did not save the edited body");
        }
        await shot("kept mine");
        world.notes.notes = world.notes.notes.map((one) => one.id === "enclave" ? { ...one, body: "\nMoved to Thursday by the agent", updatedAt: new Date().toISOString() } : one);
        world.notes.revision += 1;
        await page.getByLabel("Note", { exact: true }).fill("Confirm attestation flow\nDry run Tuesday");
        await text(page, "Note changed");
        await shot("changed elsewhere again, my last words on screen");
        await tap(page, "Use saved note");
        await button(page, "Use saved note").waitFor({ state: "hidden" });
        await page.waitForFunction(() => document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Note"]')?.value === "Moved to Thursday by the agent");
        await shot("used the saved note: my last words dropped");
        await tap(page, "Done");
        await openNote(page, "Groceries");
        world.notes.notes = world.notes.notes.map((one) => one.id === "groceries" ? { ...one, title: "Groceries for Sunday", updatedAt: new Date().toISOString() } : one);
        await choose(page, "More", "Pin");
        await page.waitForTimeout(2500);
        await shot("an open note with nothing unsaved, read again after a change made elsewhere");
        await tap(page, "Done");
        await openNote(page, "Gift ideas · Priya");
        world.notes.notes = world.notes.notes.filter((one) => one.id !== "gifts");
        await page.getByLabel("Note", { exact: true }).fill("Film camera, ceramics class, a print");
        await text(page, "Note deleted");
        await shot("the note was deleted meanwhile: Keep as a new note");
        await Promise.all([save("create-note"), tap(page, "Keep as a new note")]);
        await button(page, "Keep as a new note").waitFor({ state: "hidden" });
        const kept = world.notes.notes.filter((item) => item.title === "Gift ideas · Priya");
        if (kept.length !== 1 || kept[0]?.id === "gifts" || kept[0]?.body !== "\nFilm camera, ceramics class, a print") {
          throw new Error("Notes did not preserve the unsaved draft as a new note");
        }
        await shot("kept as a new note");
      },
    },
    {
      id: "leave-editor",
      title: "Leave the editor with words unsaved, and keep them through a restart",
      device: "browser",
      stories: [
        'spec/app/notes/editor.md, "Story: Leave the editor"',
        'spec/app/notes/editor.md, "Story: Keep my draft through a restart"',
        'spec/app/notes/index.md, "Story: Come back after a restart"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await refusedNewNote(capture, "Half a thought", "About the porch light");
        await shot("a new note that cannot be saved yet");
        await tap(page, "Back to notes");
        await text(page, "Unsaved Half a thought");
        await shot("Back kept the unsaved draft above the list");
        world.notes.refusing = false;
        await tap(page, "Reopen");
        await page.getByLabel("Title").waitFor();
        await shot("the draft reopened");
        await tap(page, "Done");
        await button(page, "Open Half a thought").waitFor();
        await shot("saved at last");
        await restart(capture, "Open Half a thought");
        await shot("after a restart Notes shows what the store holds");
        await tap(page, "Open Radiator");
        await page.getByLabel("Title").fill("Radiator, bedroom");
        await tap(page, "Back to notes");
        await tap(page, "Back");
        await shot("left Notes");
        await capture.open("Notes");
        await button(page, "Open Radiator, bedroom").waitFor();
        await shot("back in Notes, the edit kept");
      },
    },
    {
      id: "discard-draft",
      title: "A draft cut off by a restart, and discarding one",
      device: "browser",
      stories: ['spec/app/notes/editor.md, "Story: Keep my draft through a restart"'],
      async run(capture) {
        const { page, shot } = capture;
        await refusedUnsavedDraft(capture, "Never mind");
        await shot("an unsaved draft waits: Reopen or Discard");
        await restart(capture, "Open Enclave launch");
        await shot("after a restart");
        if (await button(page, "Discard draft").isVisible()) {
          await tap(page, "Discard draft");
          await shot("asked before the unreadable draft is dropped");
          await tap(page, "Keep draft");
          await shot("kept the draft");
          await tap(page, "Discard draft");
          await tap(page, "Discard permanently");
        } else await tap(page, "Discard");
        await shot("the draft discarded");
      },
    },
    {
      id: "delete-open-note",
      title: "Delete the note I am writing",
      stories: [
        'spec/app/notes/editor.md, "Story: Delete the note I am writing"',
        'spec/app/notes/note.md, "Story: Say what a note is"',
        'spec/app/notes/trash.md, "Story: Erase for good"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await openNote(page, "Gift ideas · Priya");
        await deletions(page, "abort");
        await choose(page, "More", "Delete");
        await text(page, "Delete unconfirmed");
        await shot("the deletion's answer never came: unconfirmed");
        await page.unroute("**/api/notes/interact");
        world.notes.refusing = true;
        await tap(page, "Back to notes");
        await openNote(page, "Groceries");
        await choose(page, "More", "Delete");
        await text(page, /Couldn't delete|Delete unconfirmed/);
        await shot("the store could not take the deletion");
        world.notes.refusing = false;
        await page.waitForTimeout(6000);
        await shot("the store back: the note still open");
        await tap(page, "Back to notes");
        await openNote(page, "Enclave launch");
        const release = holdWrites(world);
        await page.getByLabel("Note", { exact: true }).fill("Confirm attestation flow\nDry run Monday");
        await text(page, "Saving…");
        await tap(page, "More");
        await shot("More while the save is on its way: Delete still offered");
        await page.getByRole("menuitem", { name: "Delete" }).click();
        await page.waitForTimeout(800);
        await shot("Delete waits for the save to land");
        release();
        await button(page, "Open Groceries").waitFor();
        await shot("the save landed, then the note was deleted");
        await openNote(page, "Radiator");
        await tap(page, "More");
        await shot("More over a saved note: Share, Pin, Delete");
        await page.keyboard.press("Escape");
        await deletions(page, "conflict");
        await choose(page, "More", "Delete");
        await text(page, "Couldn't delete");
        await shot("the deletion was refused, the note stays open");
        await page.unroute("**/api/notes/interact");
        await choose(page, "More", "Delete");
        await button(page, "Open Groceries").waitFor();
        await shot("deleted: the note left the list");
        await recentlyDeleted(page);
        await shot("the deleted note waits in Recently deleted");
      },
    },
    {
      id: "trash",
      title: "Recently deleted: read, recover, erase, empty",
      stories: [
        'spec/app/notes/trash.md, "Story: Delete a note and get it back"',
        'spec/app/notes/trash.md, "Story: Erase for good"',
        'spec/app/notes/trash.md, "Story: Leave Recently deleted"',
      ],
      world: deletedTwo,
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await recentlyDeleted(page);
        await shot("two notes in Recently deleted");
        await tap(page, "Radiator");
        await shot("a deleted note, Recover or Delete now");
        await tap(page, "Delete now");
        await shot("asked before erasing it for good");
        await capture.press("back");
        await shot("Back closed the question, the note stays open");
        await capture.press("back");
        await shot("Back closed the note");
        await tap(page, "Radiator");
        await tap(page, "Recover");
        await shot("recovered: one left");
        await tap(page, "Gift ideas · Priya");
        await tap(page, "Delete now");
        await page.getByRole("dialog").getByRole("button", { name: "Delete", exact: true }).click();
        await button(page, "Open Radiator").waitFor();
        await shot("erased for good: Recently deleted closed with nothing left, the recovered note listed");
      },
    },
    {
      id: "voice-erase",
      title: "Delete a voice note, then erase it and its recording for good",
      stories: ['spec/app/notes/voiceDeletion.md, "Story: Finish deleting a voice note for good"'],
      phone: (world) => {
        world.notes.purges = true;
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await openNote(page, "Design sync");
        await choose(page, "More", "Delete");
        await button(page, "Open Groceries").waitFor();
        await shot("the voice note moved to Recently deleted");
        await recentlyDeleted(page);
        await tap(page, "Design sync");
        await shot("the deleted voice note");
        await tap(page, "Delete now");
        await shot("asked before the note and its recording go");
        await page.getByRole("dialog").getByRole("button", { name: "Delete", exact: true }).click();
        await page.waitForTimeout(5000);
        await shot("the voice note and its recording erased");
        if ((world.notes.recordingCleanup ?? []).length > 0) throw new Error("The phone left the recording's receipt with the agent");
      },
    },
    {
      id: "empty-trash",
      requiresLauncher: "Returns to Home to check that leaving Notes closed Recently deleted.",
      title: "Empty Recently deleted, and when it cannot be read",
      stories: [
        'spec/app/notes/trash.md, "Story: Erase for good"',
        'spec/app/notes/trash.md, "Story: Leave Recently deleted"',
      ],
      world: deletedTwo,
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await recentlyDeleted(page);
        await page.waitForTimeout(3000);
        await tap(page, "Empty Recently deleted");
        await shot("asked before deleting all");
        await page.getByRole("dialog").getByRole("button", { name: /Delete all/ }).click();
        await shot("Recently deleted emptied");
        world.notes.failing = true;
        await recentlyDeleted(page);
        await text(page, "Trash unavailable");
        await shot("Recently deleted unavailable");
        world.notes.failing = false;
        await capture.press("home");
        await shot("leaving Notes closed Recently deleted");
      },
    },
    {
      id: "cut-off",
      title: "An action whose answer never came is not assumed done",
      stories: ['spec/app/notes/trash.md, "Story: Stay honest when an action is cut off"'],
      world: deletedTwo,
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await recentlyDeleted(page);
        let release = () => {};
        await page.route("**/api/notes/interact", (route) => {
          release = holdReads(world);
          return route.abort("connectionreset");
        });
        await tap(page, "Radiator");
        await tap(page, "Recover");
        await text(page, "Change unconfirmed");
        await shot("the recovery's answer never came: unconfirmed, nothing offered until the list is read");
        await unanswered(page);
        release();
        await page.waitForTimeout(2500);
        await shot("the list read again: Recover offered, the notice gone");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("the note still listed, nothing assumed");
        await answering(page, "restore-note", "conflict");
        await tap(page, "Radiator");
        await tap(page, "Recover");
        await text(page, "Update failed");
        await shot("the recovery refused");
        await unanswered(page);
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("refused, over the list");
        await page.evaluate(() => {
          const write = Object.getOwnPropertyDescriptor(Storage.prototype, "setItem")?.value as (this: Storage, key: string, value: string) => void;
          Storage.prototype.setItem = function full(this: Storage, key: string, value: string) {
            if (/alpha\/trash\/\d|alpha\/trash\/[0-9a-f-]{8}/.test(key)) throw new DOMException("The phone's storage is full", "QuotaExceededError");
            write.call(this, key, value);
          };
        });
        await tap(page, "Radiator");
        await tap(page, "Recover");
        await page.waitForTimeout(2500);
        await shot("an action the phone could not write down: dropped, not sent");
      },
    },
    {
      id: "cut-off-restart",
      title: "A recovery a restart cut off is told as unconfirmed, not repeated",
      stories: ['spec/app/notes/trash.md, "Story: Stay honest when an action is cut off"'],
      world: deletedTwo,
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await recentlyDeleted(page);
        await answering(page, "restore-note", "never");
        await tap(page, "Radiator");
        await tap(page, "Recover");
        await page.waitForTimeout(1000);
        await shot("a recovery on its way: Recover and Delete now not offered");
        const release = holdReads(world);
        await page.reload();
        const home = page.locator("[data-alpha-home-layer]:not([inert])");
        await home.or(page.locator("[data-alpha-subview=notes-list]")).first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        if (await home.isVisible()) await capture.open("Notes");
        await recentlyDeleted(page);
        await page.waitForTimeout(1500);
        await shot("after a restart, while the list is read: the cut-off recovery unconfirmed");
        await unanswered(page);
        release();
        await button(page, "Radiator").waitFor();
        await shot("the list read: Radiator still there, the recovery not sent again");
      },
    },
    {
      id: "written-again",
      title: "The phone goes down while a recovery is only written down: it is written down again",
      stories: ['spec/app/notes/trash.md, "Story: Stay honest when an action is cut off"'],
      world: deletedTwo,
      async run(capture) {
        const { page, shot, world } = capture;
        let sent = 0;
        page.on("request", (request) => {
          if (request.url().includes("/api/notes/interact") && request.postData()?.includes("restore-note") === true) sent += 1;
        });
        await notesList(capture);
        await recentlyDeleted(page);
        await page.evaluate(() => {
          const write = Object.getOwnPropertyDescriptor(Storage.prototype, "setItem")?.value as (this: Storage, key: string, value: string) => void;
          let down = false;
          Storage.prototype.setItem = function cut(this: Storage, key: string, value: string) {
            if (!down && key.startsWith("alpha/trash/")) {
              down = true;
              location.reload();
            }
            if (!down || (key.includes("notes/trash") && value.includes('"Recorded"'))) write.call(this, key, value);
          };
        });
        await tap(page, "Radiator");
        await shot("Radiator opened, about to be recovered");
        const release = holdWrites(world);
        let before = 0;
        page.once("framenavigated", () => { before = sent; });
        const restarting = page.waitForEvent("load", { timeout: 60_000 });
        await tap(page, "Recover");
        await restarting;
        const home = page.locator("[data-alpha-home-layer]:not([inert])");
        await home.or(page.locator("[data-alpha-subview=notes-list]")).first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot(`the phone went down with ${String(before)} recoveries sent: restarted`);
        if (await home.isVisible()) await capture.open("Notes");
        await page.waitForTimeout(2500);
        await recentlyDeleted(page);
        await page.waitForTimeout(1000);
        await tap(page, "Radiator").catch(() => undefined);
        await page.waitForTimeout(500);
        await shot(`written down again, ${String(sent - before)} sent since: Recover not offered while it runs`);
        release();
        await page.waitForTimeout(2500);
        await shot("Radiator recovered, as I asked before the phone went down");
      },
    },
    {
      id: "select",
      title: "Select notes, delete them together, undo",
      stories: ['spec/app/notes/index.md, "Story: Select and delete notes"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await choose(page, "Notes options", "Select");
        await shot("choosing notes to delete");
        await tap(page, "Select Enclave launch");
        await tap(page, "Select Groceries");
        await shot("two notes selected");
        await tap(page, "Delete selected notes");
        await shot("asked before moving two notes");
        await page.getByRole("alertdialog").or(page.getByRole("dialog")).getByRole("button", { name: "Cancel" }).click();
        await tap(page, "Delete selected notes");
        await page.getByRole("alertdialog").or(page.getByRole("dialog")).getByRole("button", { name: "Delete", exact: true }).click();
        await button(page, "Undo").waitFor();
        await shot("deleted, with Undo offered");
        await tap(page, "Undo");
        await page.waitForTimeout(1500);
        await shot("just after Undo");
        await button(page, "Open Groceries").waitFor({ timeout: 15_000 }).catch(() => undefined);
        await shot("what Undo left in the list");
        world.notes.refuseDiscardId = "groceries";
        await choose(page, "Notes options", "Select");
        await tap(page, "Select Enclave launch");
        await tap(page, "Select Groceries");
        await tap(page, "Select Design sync");
        await tap(page, "Delete selected notes");
        await page.getByRole("alertdialog").or(page.getByRole("dialog")).getByRole("button", { name: "Delete", exact: true }).click();
        await text(page, /Some notes not deleted/);
        await shot("one moved, the rest refused and still selected");
      },
    },
    {
      id: "organise",
      title: "Pin, file into folders, narrow the list",
      stories: ['spec/app/notes/index.md, "Story: Organise my notes"'],
      run: organise,
    },
    {
      id: "organise-browser",
      title: "Folders in a browser's Notes",
      device: "browser",
      stories: ['spec/app/notes/index.md, "Story: Organise my notes"'],
      run: organise,
    },
    {
      id: "share",
      requiresLauncher: "Shares into other apps and checks Home closes the open menu.",
      title: "Share a note anywhere, and the menu closes on Back, Home and a restart",
      stories: [
        'spec/app/notes/actions.md, "Story: Share a note"',
        'spec/app/notes/actions.md, "Story: Leave the menu"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await openNote(page, "Enclave launch");
        await tap(page, "More");
        await shot("the note's menu");
        await page.getByRole("menuitem", { name: "Share" }).click();
        await button(page, "Close share").waitFor();
        await shot("where the note's text can go");
        await tap(page, "Copy text");
        await text(page, "Note text copied.");
        await shot("note text copied, the menu still open");
        await capture.press("back");
        await shot("Back closed the menu, the note stays");
        await choose(page, "More", "Share");
        world.notes.revision += 1;
        await tap(page, "Copy text");
        await text(page, "Sharing unavailable");
        await shot("the note changed under the share: nothing handed over");
        const shareVia = async (target: string) => {
          await capture.press("home");
          await notesList(capture);
          await openNote(page, "Enclave launch");
          await choose(page, "More", "Share");
          await button(page, "Close share").waitFor();
          await tap(page, target);
          await page.waitForTimeout(1500);
        };
        await shareVia("Email");
        await shot("Email chosen: a new email holds the note, for me to review");
        await shareVia("Share");
        await shot("Share chosen: handed to the phone's share sheet");
        await page.keyboard.press("Escape");
        await page.getByLabel("Title").waitFor();
        await tap(page, "More");
        await capture.press("home");
        await shot("left Notes with the menu open: Home");
        await capture.open("Notes");
        await page.waitForTimeout(800);
        await shot("Notes again: the menu closed");
        if (await button(page, "Open Groceries").isVisible()) await openNote(page, "Enclave launch");
        await tap(page, "More");
        await restart(capture, "Open Groceries");
        await shot("after a restart: the menu closed");
        await tap(page, "New note");
        const release = holdWrites(world);
        await page.getByLabel("Title").fill("Packing for Lisbon");
        await page.getByLabel("Note", { exact: true }).fill("Adapters, sunscreen");
        await text(page, "Saving…");
        await choose(page, "More", "Share");
        await page.waitForTimeout(1500);
        await shot("Share over a new note while its first save is on its way");
        release();
        await page.waitForTimeout(2500);
        await shot("the first save landed: what the share did then");
      },
    },
    {
      id: "save-file",
      title: "Save a note as a text file",
      device: "browser",
      stories: ['spec/app/notes/transfer.md, "Story: Import and export a text file"'],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await openNote(page, "Gift ideas · Priya");
        await choose(page, "More", "Share");
        await button(page, "Close share").waitFor();
        await shot("Save file among the destinations");
        const saved = page.waitForEvent("download");
        await tap(page, "Save file");
        await saved;
        await shot("the note saved as a file");
      },
    },
    {
      id: "voice",
      requiresLauncher: "Sends the transcript to Inbox and the launcher conversation.",
      title: "Listen to a voice note and use its transcript",
      stories: [
        'spec/app/notes/voice.md, "Story: Listen to a voice note"',
        'spec/app/notes/voice.md, "Story: Read and use the transcript"',
        'spec/app/notes/voice.md, "Story: Share the text of a saved voice note"',
        'spec/app/notes/voice.md, "Story: Leave a voice note"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await playDesignSync(capture);
        await shot("the voice note playing");
        await page.waitForTimeout(4000);
        await shot("playing on, four seconds in");
        await tap(page, "Stop recording playback");
        await button(page, "Play recording").waitFor();
        await shot("stopped");
        await tap(page, "Copy text");
        await shot("transcript copied");
        await choose(page, "More", "Share");
        await button(page, "Close share").waitFor();
        await shot("where the voice note's text can go");
        await tap(page, "Copy text");
        await page.waitForTimeout(800);
        await shot("Copy text chosen in the share panel");
        await choose(page, "More", "Share");
        await button(page, "Close share").waitFor();
        await tap(page, "Email");
        await page.waitForTimeout(1500);
        await shot("Email chosen: a new email holds the transcript, for me to review");
        await capture.press("back");
        await page.waitForTimeout(1000);
        await shot("Back from the email: Inbox, not the voice note");
        await capture.press("home");
        await notesList(capture);
        await openNote(page, "Design sync");
        await choose(page, "More", "Share");
        await button(page, "Close share").waitFor();
        await capture.press("back");
        await shot("Back closed the share panel");
        await tap(page, "Ask Alpha about this transcript");
        await page.getByLabel("Message Alpha").waitFor();
        await shot("Ask Alpha holds the transcript");
        await capture.press("back");
        await tap(page, "Play recording");
        await capture.press("home");
        await shot("leaving Notes stopped the playing");
        await capture.open("Notes");
        await shot("Notes again, the voice note closed");
      },
    },
    {
      id: "transcribe",
      title: "Transcribe a recording, review it, add it, play from a line",
      world: fieldRecording,
      phone: (world) => {
        world.notes.audio.set("field-recording", { noteId: "field", durationMs: 32_000 });
      },
      stories: [
        'spec/app/notes/voice.md, "Story: Read and use the transcript"',
        'spec/app/notes/voice.md, "Story: Listen to a voice note"',
        'spec/app/notes/voice.md, "Story: Come back to a voice note after a restart"',
        'spec/app/notes/voice.md, "Story: Leave a voice note"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture, "Open Field recording");
        await openNote(page, "Field recording");
        await shot("a recording with no transcript yet");
        await tap(page, "Generate transcript");
        await text(page, "Transcription failed");
        await shot("the recording could not be transcribed, Try again offered");
        await capture.onPhone((world) => {
          world.voice.noteTranscription = () => new Promise<string>(() => {});
        });
        await tap(page, "Try again");
        await text(page, "Transcribing…");
        await shot("transcribing, Cancel offered");
        await tap(page, "Cancel transcription");
        await page.waitForTimeout(800);
        await shot("transcription cancelled");
        await capture.onPhone((world) => {
          world.voice.noteTranscription = (window) => Promise.resolve(window.offsetMs === 0 ? "The gate closes at dusk, so we start at four." : "Bring the long lens and a spare battery.");
        });
        await tap(page, /^(Try again|Generate transcript)$/);
        await button(page, "Review transcript").waitFor({ timeout: 30_000 });
        await tap(page, "Review transcript");
        await shot("the transcript to read before it joins the note");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("Back closed the review, the voice note stays");
        await tap(page, "Review transcript");
        world.notes.refusing = true;
        await tap(page, "Add to note");
        await text(page, /Couldn't add transcript|Transcript unconfirmed/);
        await shot("the store did not answer the transcript: unconfirmed");
        world.notes.refusing = false;
        await tap(page, "Back to notes");
        await openNote(page, "Field recording");
        await tap(page, /^(Generate transcript|Try again)$/);
        await button(page, "Review transcript").waitFor({ timeout: 30_000 });
        await tap(page, "Review transcript");
        await tap(page, "Add to note");
        await shot("the transcript added");
        await tap(page, /^Play from 0:25/);
        await shot("playing from the second line");
        await tap(page, "Stop recording playback");
        await restart(capture, "Open Field recording");
        await openNote(page, "Field recording");
        await shot("after a restart the note holds its transcript");
      },
    },
    {
      id: "summarised",
      requiresLauncher: "Reviews and saves the recording summary in the launcher conversation.",
      title: "A summary of the transcript I added, asked for through Ask Alpha and written to the note",
      world: fieldRecording,
      phone: fieldAudioPhone,
      stories: ['spec/app/notes/voice.md, "Story: Read and use the transcript"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture, "Open Field recording");
        await openNote(page, "Field recording");
        await tap(page, "Generate transcript");
        await button(page, "Review transcript").waitFor({ timeout: 30_000 });
        await tap(page, "Review transcript");
        await tap(page, "Add to note");
        await button(page, "Ask Alpha about this transcript").waitFor();
        await page.waitForTimeout(1000);
        await shot("the transcript added: no summary yet, and nothing on the note asks for one");
        await tap(page, "Ask Alpha about this transcript");
        await page.getByLabel("Message Alpha").waitFor();
        await page.waitForTimeout(1000);
        await shot("the transcript handed to Ask Alpha");
        world.ask.nextReplyChunks = ["Start at four, before the gate closes at dusk. Bring the long lens and a spare battery."];
        await page.getByLabel("Message Alpha").fill("Summarize this for me");
        await tap(page, "Send");
        await button(page, /^Review summary note/).waitFor({ timeout: 30_000 });
        await shot("the summary asked for and answered: Review summary note offered");
        await tap(page, /^Review summary note/);
        await page.waitForTimeout(1000);
        await shot("the summary reviewed before it joins the note");
        await tap(page, "Save recording summary");
        await text(page, "Saved to Notes");
        await shot("the summary saved, and said so");
        await tap(page, "Minimize chat");
        await page.waitForTimeout(1500);
        await shot("the voice note after it");
        await tap(page, "Back to notes");
        await openNote(page, "Field recording");
        await page.waitForTimeout(800);
        await shot("opened again: the note holds its summary above the transcript");
      },
    },
    {
      id: "unplayable",
      title: "A voice note whose recording cannot be played",
      world: fieldRecording,
      stories: ['spec/app/notes/voice.md, "Story: Listen to a voice note"'],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture, "Open Field recording");
        await openNote(page, "Field recording");
        await tap(page, "Play recording");
        await text(page, "Playback failed");
        await shot("the recording could not be played");
      },
    },
    {
      id: "link",
      requiresLauncher: "Opens a browser tab and leaves Notes for Home while reviewing removal.",
      title: "A link note: visit its page, remove its source, and what can go wrong",
      stories: [
        'spec/app/notes/linkNote.md, "Story: Open a link note"',
        'spec/app/notes/linkNote.md, "Story: Leave a link note"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await openNote(page, "The case for on-device agents");
        await shot("a link note");
        const opened = page.context().waitForEvent("page");
        const asked = page.context().waitForEvent("request", (request) => request.url().startsWith("https://news.example/on-device-agents"));
        await tap(page, "Open news.example");
        await asked;
        await (await opened).close();
        await shot("the page opened in a browser tab of its own, the dialog closed");
        await capture.press("home");
        await notesList(capture);
        await openNote(page, "The case for on-device agents");
        await tap(page, "More");
        await shot("the link note's menu");
        await page.getByRole("menuitem", { name: "Remove source" }).click();
        await shot("asked before removing the web source");
        await tap(page, "Cancel");
        await shot("Cancel closed the question");
        await page.route("**/api/notes/interact", (route) => route.fulfill({ status: 409, json: { error: "The note changed" } }));
        await removeWebSource(page);
        await shot("Remove closed the link note at once");
        await openNote(page, "The case for on-device agents");
        await text(page, /Couldn't remove source|Removal unconfirmed/);
        await shot("opened again: the removal refused");
        await page.unroute("**/api/notes/interact");
        await page.route("**/api/notes/interact", (route) => route.abort("connectionreset"));
        await removeWebSource(page);
        await openNote(page, "The case for on-device agents");
        await text(page, /Removal unconfirmed/);
        await shot("opened again: the removal's answer never came, unconfirmed");
        await page.unroute("**/api/notes/interact");
        await tap(page, "Back to notes");
        await openNote(page, "The case for on-device agents");
        world.notes.notes = world.notes.notes.map((one) => one.id === "agents" ? { ...one, title: "On-device agents, revised", updatedAt: new Date().toISOString() } : one);
        await choose(page, "More", "Pin");
        await text(page, "Note changed");
        await shot("the note changed while open: reopen it to continue");
        await tap(page, "Back to notes");
        await openNote(page, "On-device agents, revised");
        await choose(page, "More", "Remove source");
        await capture.press("home");
        await shot("left Notes with the question open: Home");
        await capture.open("Notes");
        await button(page, "Open Groceries").waitFor();
        await shot("Notes again: the question and the link note closed");
        await openNote(page, "On-device agents, revised");
        await choose(page, "More", "Remove source");
        await restart(capture, "Open Groceries");
        await shot("after a restart: the question and the link note closed");
        await openNote(page, "On-device agents, revised");
        await choose(page, "More", "Remove source");
        await page.getByRole("button", { name: "Remove", exact: true }).click();
        await shot("the web source removed");
        await openNote(page, "On-device agents, revised");
        await page.waitForTimeout(300);
        await shot("without its source it opens as a text note");
      },
    },
    {
      id: "record",
      title: "Record a voice note: pause, go on, keep it",
      device: "browser",
      stories: [
        'spec/app/notes/recording.md, "Story: Record a voice note"',
        'spec/app/notes/microphone.md, "Story: Allow the microphone for a voice note"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await page.context().clearPermissions();
        await tap(page, "Record voice note");
        const recorder = page.getByRole("region", { name: "Voice recording" });
        await recorder.waitFor({ timeout: 8000 }).catch(() => undefined);
        await shot("Record voice note asked for the microphone");
        if (!(await recorder.isVisible())) {
          await page.context().grantPermissions(["microphone"]);
          await tap(page, "Record voice note");
        }
        await recorder.waitFor();
        await text(page, "Recording");
        await page.waitForTimeout(3000);
        await shot("recording, levels moving");
        await tap(page, "Pause");
        await shot("paused, Resume offered");
        await tap(page, "Resume");
        await page.waitForTimeout(2000);
        await shot("recording again");
        await tap(page, "Stop recording");
        await page.locator("[data-alpha-subview=notes-list]").waitFor();
        await shot("the recording kept as a voice note");
        await tap(page, /^Open Voice note|^Open Recording|^Open New recording/);
        await shot("the new voice note");
      },
    },
    {
      id: "discard-recording",
      title: "Discard a recording only after saying so twice",
      device: "browser",
      stories: ['spec/app/notes/recording.md, "Story: Discard a recording"'],
      async run(capture) {
        const { page, shot } = capture;
        await startRecording(capture, 1500);
        await tap(page, "Discard recording");
        await shot("asked: Discard?");
        await tap(page, "Keep");
        await shot("kept recording");
        await tap(page, "Discard recording");
        await page.getByRole("group", { name: "Discard this recording?" }).getByRole("button", { name: "Discard" }).click();
        await page.locator("[data-alpha-subview=notes-list]").waitFor();
        await shot("discarded, back at the list");
      },
    },
    {
      id: "recording-away",
      title: "In a browser, the discard question closes and the recording goes on",
      device: "browser",
      stories: ['spec/app/notes/recording.md, "Story: Leave Notes while recording"'],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await tap(page, "Record voice note");
        await text(page, "Recording");
        await page.waitForTimeout(4000);
        await shot("recording");
        await tap(page, "Discard recording");
        await text(page, "Discard?");
        await shot("asked: Discard?");
        await page.keyboard.press("Escape");
        await page.waitForTimeout(800);
        await shot("Escape closed the question, still recording");
      },
    },
    {
      id: "recording-crash",
      title: "Pick up a recording a crash cut off",
      device: "browser",
      stories: ['spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off"'],
      async run(capture) {
        const { page, shot } = capture;
        await startRecording(capture, 28_000);
        await shot("recording for half a minute");
        await page.reload();
        const recorder = page.getByRole("region", { name: "Voice recording" });
        await recorder.or(page.locator("[data-alpha-home-layer]:not([inert])")).first().waitFor({ timeout: 60_000 });
        if (!(await recorder.isVisible())) await capture.open("Notes");
        await recorder.waitFor();
        await page.waitForTimeout(1500);
        await shot("after a crash: what the recorder offers");
        const save = button(page, "Save recording");
        if (await save.isVisible()) {
          await save.click();
          await page.locator("[data-alpha-subview=notes-list]").waitFor();
          await shot("what was recorded before the crash, kept");
        } else if (await button(page, "Discard recording").isEnabled()) {
          await tap(page, "Discard recording");
          await shot("the only way on: discard what was recovered");
        }
      },
    },
    {
      id: "recording-crash-short",
      title: "In a browser, a recording under twenty-five seconds that a reload cut off",
      device: "browser",
      stories: ['spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off"'],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await record(page, 12_000);
        await shot("recording in the browser for twelve seconds");
        await reopened(capture);
        await shot("after the reload: what is offered of it");
      },
    },
    {
      id: "recording-hidden",
      title: "In a browser, the tab hidden while recording",
      device: "browser",
      stories: ['spec/app/notes/recording.md, "Story: Leave Notes while recording"'],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await record(page, 4000);
        await shot("recording in the browser");
        await behind(page, true);
        await page.waitForTimeout(2500);
        await behind(page, false);
        await page.waitForTimeout(2500);
        await shot("the tab hidden and shown again: what the recorder says");
      },
    },
    {
      id: "another-owner",
      title: "Another owner takes the phone: nothing of mine shows",
      device: "browser",
      world: deletedTwo,
      stories: [
        'spec/app/notes/index.md, "Story: Another owner never sees my notes"',
        'spec/app/notes/editor.md, "Story: Another owner never sees my draft"',
        'spec/app/notes/trash.md, "Story: Another owner never sees my deleted notes"',
        'spec/app/notes/voice.md, "Story: Another owner never hears my voice notes"',
        'spec/app/notes/voiceDeletion.md, "Story: Restart, and another owner"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await refusedUnsavedDraft(capture, "Only mine");
        await shot("my notes, my voice note and my unsaved draft");
        await nextOwner(capture);
        await shot("the next owner sees only their notes, no draft of mine");
        await recentlyDeleted(page);
        await shot("and nothing of my Recently deleted");
        await firstOwner(capture, "Open Enclave launch");
        await page.waitForTimeout(1500);
        await shot("I take the phone again: what is offered of my draft");
      },
    },
    {
      id: "another-owner-recording",
      title: "Another owner never hears my unfinished recording",
      device: "browser",
      stories: ['spec/app/notes/recording.md, "Story: Another owner never hears my recording"'],
      async run(capture) {
        const { page, shot } = capture;
        await startRecording(capture, 1500);
        await tap(page, "Pause");
        await shot("my recording, paused");
        await nextOwner(capture);
        await shot("the next owner opens Notes: no recording of mine");
        await firstOwner(capture, "Open Enclave launch");
        await page.waitForTimeout(2000);
        await shot("I take the phone again: my recording offered back");
      },
    },
    {
      id: "agent-proposes",
      requiresLauncher: "Reviews the proposed note changes in the launcher conversation.",
      title: "I ask the agent to change my notes: words alone, nothing to approve",
      world: deletedTwo,
      stories: [
        'spec/app/notes/index.md, "Story: Let the agent suggest changes to my notes"',
        'spec/app/notes/index.md, "Story: Leave Notes and come back"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await converse(page);
        world.ask.nextReplyChunks = ["I can't make a folder in your notes from here. You can add one from the Notes options."];
        await say(page, "make a folder for my trip notes", "I can't make a folder in your notes from here.");
        await shot("asked for a folder: words alone, no card to approve");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("Back closed the conversation; nothing changed");
        await capture.press("home");
        await page.waitForTimeout(800);
        await shot("left Notes: Home");
        await notesList(capture);
        await shot("Notes again, still without the folder");
        await converse(page);
        await shot("the conversation again: its words, still no card");
        world.ask.nextReplyChunks = ["I can't recover that note from here. You can recover it from Recently deleted."];
        await say(page, "get my radiator note back", "I can't recover that note from here.");
        await shot("asked to recover a note: words alone");
        await capture.press("back");
        await openNote(page, "Groceries");
        await converse(page);
        world.ask.nextReplyChunks = ["I can't move that note between folders from here. Its More menu can."];
        await say(page, "file this under home", "I can't move that note between folders from here.");
        await shot("asked to file the note I have open: words alone");
      },
    },
    {
      id: "agent-proposes-folder",
      requiresLauncher: "Reviews a proposed folder in the launcher conversation.",
      title: "The agent proposes a new folder for my review: no card is drawn to review",
      stories: [
        'spec/app/notes/index.md, "Story: Let the agent suggest changes to my notes"',
        'spec/app/notes/index.md, "Story: Leave Notes and come back"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await converse(page);
        proposes(world, "notes-folder-trip", { type: "notes_folder_create", name: "Trip" });
        await say(page, "make a folder for my trip notes", reviewed);
        await page.waitForTimeout(3000);
        await shot("the agent asks me to review its new folder: no card to review");
        await capture.press("back");
        await page.waitForTimeout(1000);
        await shot("Back: the list, no folder and nothing to decide");
        await capture.press("home");
        await page.waitForTimeout(1000);
        await shot("left Notes: Home");
        await notesList(capture);
        await converse(page);
        await page.waitForTimeout(3000);
        await shot("Notes and the conversation again: still no card");
      },
    },
    {
      id: "previous",
      requiresLauncher: "Leaves an old note open when returning to Home to test its dismissal.",
      title: "The notes from before: read once it fails, opened, closed one layer at a time",
      phone: (world) => {
        world.notes.previous = {
          failing: true,
          records: [
            { id: "old-1", kind: "text", title: "Locker code", body: "Gym locker 2214, left side by the window." },
            { id: "old-2", kind: "list", title: "Camping", items: [{ t: "Tent pegs", done: true }, { t: "Headlamp" }, { t: "Matches" }] },
            { id: "old-3", kind: "link", title: "Sourdough starter guide", url: "https://bread.example/starter" },
          ],
          trash: [{ id: "old-4", kind: "text", title: "Old wifi password note", body: "Moved to the password manager." }],
        };
      },
      stories: [
        'spec/app/notes/savedImport.md, "Story: Look at saved imported notes"',
        'spec/app/notes/savedImport.md, "Story: Leave saved imported notes"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const previous = page.getByRole("region", { name: "Previous notes" });
        const old = (title: string) => previous.getByRole("button", { name: new RegExp(`^${title}`) }).click();
        await notesList(capture);
        await tap(page, "Notes options");
        await shot("Previous notes among the Notes options");
        await page.getByRole("menuitem", { name: "Previous notes" }).click();
        await text(page, "Couldn't load previous notes");
        await shot("the notes from before could not be read, Try again offered");
        await capture.onPhone((world) => {
          if (world.notes.previous) world.notes.previous.failing = false;
        });
        await tap(page, "Try again");
        await previous.getByRole("button", { name: /^Locker code/ }).waitFor();
        await shot("the notes from before, and their old Recently deleted");
        await old("Camping");
        await shot("an old checklist, open to read only");
        await capture.press("back");
        await shot("Back closed the old note");
        await old("Old wifi password note");
        await shot("an old deleted note, open to read only");
        await tap(page, "Back to previous notes");
        await capture.press("back");
        await button(page, "Open Enclave launch").waitFor();
        await shot("Back again closed the notes from before");
        await choose(page, "Notes options", "Previous notes");
        await old("Locker code");
        await capture.press("home");
        await capture.onPhone((world) => {
          if (world.notes.previous) Object.assign(world.notes.previous, { records: null, trash: null });
        });
        await notesList(capture);
        await shot("leaving Notes closed the old note and the notes from before");
        await choose(page, "Notes options", "Previous notes");
        await text(page, "No previous notes");
        await shot("the phone's old stores now empty");
        await tap(page, "Return to Notes");
        await shot("Return to Notes");
      },
    },
    {
      id: "android-asks",
      requiresLauncher: "Returns to Home with the microphone permission prompt open.",
      title: "Leave Notes while Android asks for the microphone",
      phone: promptMicrophone,
      stories: [
        'spec/app/notes/microphone.md, "Story: Leave Notes while Android asks"',
        'spec/app/notes/microphone.md, "Story: Allow the microphone for a voice note"',
        'spec/app/notes/recording.md, "Story: Record a voice note"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const recorder = page.getByRole("region", { name: "Voice recording" });
        await notesList(capture);
        await shot("the microphone not yet allowed, Record voice note offered");
        await tap(page, "Record voice note");
        await opened(page, "microphone");
        await shot("Android's prompt open: the recording waits behind it");
        await capture.press("home");
        await shot("left Notes with Android's prompt still open");
        await capture.onPhone((world) => world.notes.microphone?.answer?.("granted"));
        await notesList(capture);
        await page.waitForTimeout(2000);
        if (await recorder.isVisible()) throw new Error("a recording started by itself after Notes was left");
        await shot("allowed after leaving: nothing started recording");
        await tap(page, "Record voice note");
        await text(page, "Recording");
        await page.waitForTimeout(3000);
        await shot("now allowed, Record starts at once");
        await tap(page, "Pause");
        await shot("paused");
        await tap(page, "Resume");
        await page.waitForTimeout(1500);
        await tap(page, "Stop recording");
        await page.locator("[data-alpha-subview=notes-list]").waitFor();
        await shot("the recording kept as a voice note");
      },
    },
    {
      id: "android-denies",
      title: "Say no to the microphone: Record then opens Android's Settings",
      phone: promptMicrophone,
      stories: ['spec/app/notes/microphone.md, "Story: Allow the microphone for a voice note"'],
      async run(capture) {
        const { page, shot } = capture;
        await openMicPrompt(capture);
        await shot("Android's prompt open");
        await capture.onPhone((world) => world.notes.microphone?.answer?.("prompt" as "denied"));
        await button(page, "Record voice note").waitFor();
        await shot("Don't allow: nothing records, Record now leads to Settings");
        await tap(page, "Record voice note");
        await page.waitForTimeout(1000);
        const mic = await microphoneOf(page);
        if (mic?.settings !== 1 || mic.prompts !== 1) throw new Error(`Record did not open Android's Settings once without asking again: ${JSON.stringify(mic)}`);
        await shot("Record opened Android's Settings instead of asking again");
        await behind(page, true);
        await capture.onPhone((world) => {
          if (world.notes.microphone) world.notes.microphone.grant = "granted";
        });
        await behind(page, false);
        await page.waitForTimeout(1500);
        await record(page, 2500);
        await shot("allowed in Settings: Record starts at once");
      },
    },
    {
      id: "picker-away",
      requiresLauncher: "Leaves Notes for Home before the Android picker answers.",
      title: "Import a text file on the phone, and leave Notes while the picker is open",
      phone: (world) => {
        world.notes.documents = { held: false, next: { status: "picked", text: "Packing list\nPassport\nCharger\nRain jacket" }, picks: [], written: [] };
      },
      stories: [
        'spec/app/notes/transfer.md, "Story: Leave Notes while the picker is open"',
        'spec/app/notes/transfer.md, "Story: Import and export a text file"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await shot("the Notes list before importing");
        await choose(page, "Notes options", "Import text note");
        await button(page, "Open Packing list").waitFor();
        await shot("the picked file imported as a note");
        await capture.onPhone((world) => {
          if (world.notes.documents) world.notes.documents.next = { status: "unreadable" };
        });
        await choose(page, "Notes options", "Import text note");
        await text(page, "Unreadable text");
        await shot("a file that is not readable text");
        await capture.onPhone((world) => {
          if (world.notes.documents) world.notes.documents.next = { status: "cancelled" };
        });
        await choose(page, "Notes options", "Import text note");
        await page.waitForTimeout(1500);
        await shot("the picker cancelled: nothing imported");
        await capture.onPhone((world) => {
          if (world.notes.documents) world.notes.documents.next = { status: "denied" } as unknown as NonNullable<typeof world.notes.documents>["next"];
        });
        await choose(page, "Notes options", "Import text note");
        await text(page, "File inaccessible");
        await shot("the picked file refused: it couldn't be accessed");
        await capture.onPhone((world) => {
          if (world.notes.documents) world.notes.documents.held = true;
        });
        await choose(page, "Notes options", "Import text note");
        await opened(page, "documents");
        await shot("Android's picker open");
        await capture.press("home");
        await capture.onPhone((world) => world.notes.documents?.answer?.({ status: "picked", text: "Too late\nPicked after Notes was left" }));
        await notesList(capture);
        await page.waitForTimeout(2000);
        if (await button(page, "Open Too late").isVisible()) throw new Error("a pick answered after Notes was left was imported");
        await shot("back in Notes: the late pick changed nothing, no receipt shown");
        await capture.onPhone((world) => {
          if (world.notes.documents) Object.assign(world.notes.documents, { held: false, next: { status: "picked", handle: "content://documents/gift-ideas.txt" } });
        });
        await openNote(page, "Gift ideas · Priya");
        await choose(page, "More", "Share");
        await button(page, "Close share").waitFor();
        await shot("Save file among the phone's destinations");
        await tap(page, "Save file");
        await text(page, /^Saved(?:Dismiss)?$/);
        await shot("the note saved to the picked file");
        await capture.onPhone((world) => {
          if (world.notes.documents) world.notes.documents.wrote = "failed";
        });
        await page.keyboard.press("Escape");
        await choose(page, "More", "Share");
        await tap(page, "Save file");
        await text(page, "Couldn't save");
        await shot("the write to the file not done");
        await capture.onPhone((world) => {
          if (world.notes.documents) world.notes.documents.wrote = "unverified";
        });
        await page.keyboard.press("Escape");
        await choose(page, "More", "Share");
        await tap(page, "Save file");
        await text(page, "Save unconfirmed");
        await shot("the write to the file unconfirmed: check it first");
      },
    },
    {
      id: "agent-opens",
      requiresLauncher: "Opens a note from a reply in the launcher conversation.",
      title: "Ask Alpha opens the note I named, and nothing over my unsaved words",
      world(world) {
        world.notes.target = "landlord";
      },
      stories: ['spec/app/notes/index.md, "Story: Open a note"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const opening = (reply: string) => {
          world.ask.nextReplyChunks = [reply];
          world.ask.nextActions = (metadata) => [prepared(String((metadata as { readonly viewClientId?: unknown }).viewClientId), "notes", true)];
        };
        await notesList(capture);
        await converse(page);
        opening("Here is your Radiator note.");
        await say(page, "open my Radiator note", "Here is your Radiator note.");
        await shot("Ask Alpha answered and opened the Radiator note");
        await tap(page, "Minimize chat");
        await page.getByLabel("Title").waitFor();
        await shot("the Radiator note open in the editor");
        await tap(page, "Done");
        world.notes.refusing = true;
        await tap(page, "New note");
        await page.getByLabel("Title").fill("Half a thought");
        await text(page, "Couldn't save");
        await tap(page, "Back to notes");
        await text(page, "Unsaved Half a thought");
        await converse(page);
        opening("Here it is again.");
        await say(page, "open my Radiator note again", "Here it is again.");
        await tap(page, "Minimize chat");
        await page.waitForTimeout(800);
        await shot("with my unsaved draft waiting: what the agent's open did");
        world.notes.refusing = false;
      },
    },
    {
      id: "kinds",
      title: "Notes linked to a file, imported, and how a note's kind shows",
      phone: (world) => {
        world.notes.documents = { held: false, next: { status: "picked", handle: "content://documents/lease.txt" }, picks: [], written: [] };
      },
      world(world) {
        world.notes.notes.push(
          note("lease", "Lease terms", "Twelve months from March.\nDeposit returned within 30 days.", Date.now() - 5 * 86_400_000, { kind: "text", data: { sourceDocument: { blobId: "lease-document", name: "lease.txt" } } }),
          note("recipes", "Grandma's recipes", "Plum cake: 250 g flour, 3 eggs.", Date.now() - 6 * 86_400_000, { kind: "text", data: { origin: "imported" } }),
          note("scan", "Receipt, hardware store", "Hinges 2 x 4.20", Date.now() - 7 * 86_400_000, { kind: "text", data: { origin: "scanned", sourceDocument: { blobId: "scan-receipt", name: "receipt.pdf" } } }),
          note("tram", "Lisbon by tram", "The 28 climbs past the cathedral.", Date.now() - 8 * 86_400_000, { kind: "text", data: { url: "https://travel.example/tram-28", domain: "travel.example" } }),
        );
      },
      stories: ['spec/app/notes/note.md, "Story: Say what a note is"', 'spec/app/notes/transfer.md, "Story: Import and export a text file"'],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await page.mouse.move(195, 600);
        await page.mouse.wheel(0, 800);
        await shot("a file-linked and an imported note, listed like any text note");
        await openNote(page, "Lease terms");
        await shot("a note linked to a file");
        await tap(page, "More");
        await shot("its menu: Save as text, no Share");
        await page.getByRole("menuitem", { name: "Save as text" }).click();
        await text(page, /^(?:Saved|Couldn't save|Save unconfirmed)(?:Dismiss)?$/);
        await shot("Save as text: what the phone answered");
        await tap(page, "Back to notes");
        await openNote(page, "Grandma's recipes");
        await shot("an imported note, origin not shown, the Lease receipt still up");
        await tap(page, "Back to notes");
        await openNote(page, "Receipt, hardware store");
        await shot("a scanned note: its scan not shown");
        await tap(page, "More");
        await shot("the scanned note's menu: Save as text, no way to its scan");
        await page.keyboard.press("Escape");
        await tap(page, "Back to notes");
        await openNote(page, "Lisbon by tram");
        await shot("a text note taken from a page: its page not shown");
        await tap(page, "More");
        await shot("the page note's menu: no way to its page");
      },
    },
    {
      id: "restart-cut-off",
      title: "A change cut off by a restart is reported, not repeated",
      world: deletedTwo,
      stories: [
        'spec/app/notes/index.md, "Story: Come back after a restart"',
        'spec/app/notes/trash.md, "Story: Stay honest when an action is cut off"',
        'spec/app/notes/voice.md, "Story: Come back to a voice note after a restart"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        let release = holdWrites(world);
        await openNote(page, "Groceries");
        await choose(page, "More", "Pin");
        await tap(page, "Done");
        await page.waitForTimeout(1000);
        await shot("a pin on its way");
        await restart(capture, "Open Enclave launch");
        await page.waitForTimeout(2000);
        await shot("after a restart: the pin cut off, not sent again");
        release();
        await refreshList(capture);
        await button(page, "Open Enclave launch").waitFor();
        await shot("its late answer refused: the list shows what the store holds");
        release = holdWrites(world);
        await recentlyDeleted(page);
        await tap(page, "Radiator");
        await tap(page, "Recover");
        await page.waitForTimeout(1000);
        await shot("a recovery on its way");
        await restart(capture, "Open Enclave launch");
        await recentlyDeleted(page);
        await page.waitForTimeout(2000);
        await shot("after a restart: Recently deleted with the recovery cut off");
        release();
        await capture.press("back");
        release = holdWrites(world);
        await openNote(page, "Design sync");
        await choose(page, "More", "Pin");
        await page.waitForTimeout(1000);
        await shot("a voice note's pin on its way");
        await restart(capture, "Open Enclave launch");
        await openNote(page, "Design sync");
        await page.waitForTimeout(2000);
        await shot("after a restart: the voice note as the store holds it");
        release();
      },
    },
    {
      id: "draft-phone",
      title: "On the phone, a draft that a restart cut off is saved out to a file",
      phone: durable,
      stories: ['spec/app/notes/editor.md, "Story: Keep my draft through a restart"', 'spec/app/notes/transfer.md, "Story: Import and export a text file"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await unsavedDraft(capture);
        await shot("an unsaved draft waits above the list");
        await restart(capture, "Open Enclave launch");
        await page.waitForTimeout(1500);
        await shot("after a restart: what the phone kept of the draft");
        await tap(page, "Reopen");
        await page.getByLabel("Title").waitFor();
        await shot("the draft reopened after the restart");
        world.notes.refusing = false;
        await tap(page, "Done");
        await button(page, "Open Porch light").waitFor();
        await shot("the draft saved at last");
        await answering(page, "update-note", "never");
        await openNote(page, "Enclave launch");
        await page.getByLabel("Note", { exact: true }).fill("Confirm attestation flow\nDry run Thursday");
        await text(page, "Saving…");
        await shot("a save on its way");
        await restart(capture, "Open Groceries");
        await page.waitForTimeout(1500);
        await shot("after a restart: the save cut off, its words offered back");
        await unanswered(page);
        await tap(page, "Reopen");
        await page.waitForTimeout(3000);
        await shot("reopened: saved again over the same revision");
        await tap(page, "Done");
        await answering(page, "update-note", "unheard");
        await openNote(page, "Gift ideas · Priya");
        await page.getByLabel("Note", { exact: true }).fill("Film camera, a print");
        await text(page, "Saving…");
        await page.waitForTimeout(1000);
        await restart(capture, "Open Groceries");
        await page.waitForTimeout(1500);
        await unanswered(page);
        await shot("a save that landed as the phone went down: its words offered back");
        await tap(page, "Reopen");
        await page.waitForTimeout(3000);
        await shot("reopened: saved again, it finds the lost save, for me to choose");
      },
    },
    {
      id: "draft-unreadable",
      title: "A draft the phone cannot read back: saved out as a file, or dropped only once I say so",
      phone: durable,
      stories: ['spec/app/notes/editor.md, "Story: Keep my draft through a restart"', 'spec/app/notes/transfer.md, "Story: Import and export a text file"'],
      async run(capture) {
        const { page, shot } = capture;
        await unreadableDraft(capture);
        await shot("the draft could not be read back: Save out draft or Discard draft, nothing new begun");
        await tap(page, "Discard draft");
        await shot("asked before the draft is dropped");
        await tap(page, "Keep draft");
        await capture.onPhone((world) => {
          if (world.notes.documents) world.notes.documents.wrote = "failed";
        });
        await tap(page, "Save out draft");
        await text(page, "Couldn't save");
        await shot("the file was not written: the draft still held");
        await capture.onPhone((world) => {
          if (world.notes.documents) delete world.notes.documents.wrote;
        });
        await tap(page, "Save out draft");
        await text(page, /^Saved(?:Dismiss)?$/);
        await shot("the draft saved out as a file: it can go without asking");
        await tap(page, "Discard permanently");
        await page.waitForTimeout(1500);
        await shot("the draft dropped, New note offered again");
      },
    },
    {
      id: "another-owner-draft",
      title: "Another owner takes the phone: my draft is kept for me and offered back",
      phone: durable,
      stories: ['spec/app/notes/editor.md, "Story: Another owner never sees my draft"'],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await unsavedDraft(capture);
        await shot("my unsaved draft");
        await nextOwner(capture);
        await shot("the next owner: nothing of my draft");
        await firstOwner(capture, "Open Enclave launch");
        await page.waitForTimeout(1500);
        await shot("I take the phone again: my draft offered back");
        await tap(page, "Reopen");
        await page.getByLabel("Title").waitFor();
        await shot("reopened: every word I typed");
        capture.world.notes.refusing = true;
        await page.getByLabel("Note", { exact: true }).fill("Check the bulb, then the switch, then the fuse");
        await text(page, "Couldn't save");
        await tap(page, "Back to notes");
        await handedOver(capture, theirs, "Open Their shopping");
        await shot("handed over with Notes in front: nothing of my draft");
        await handedOver(capture, mine, "Open Groceries");
        await shot("handed back: my draft offered again");
        await garbleDraft(capture);
        await nextOwner(capture);
        await firstOwner(capture, "Open Enclave launch");
        await page.waitForTimeout(1500);
        await shot("handed back once the phone cannot read it: offered as unreadable");
      },
    },
    {
      id: "sweep",
      requiresLauncher: "Leaves a deletion question for Home while another device recovers the note.",
      title: "Recently deleted: a question to erase a note that is recovered elsewhere meanwhile",
      world: deletedTwo,
      stories: ['spec/app/notes/trash.md, "Story: Erase for good"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await recentlyDeleted(page);
        await page.waitForTimeout(1500);
        await tap(page, "Gift ideas · Priya");
        await tap(page, "Delete now");
        await shot("asked before erasing Gift ideas");
        world.notes.notes.unshift(world.notes.trash[0]?.note ?? note("gone", "Gone", "", Date.now()));
        world.notes.trash = [];
        world.notes.revision += 1;
        await capture.press("home");
        await notesList(capture, "Open Gift ideas · Priya");
        await recentlyDeleted(page);
        await page.waitForTimeout(1500);
        await shot("recovered elsewhere meanwhile: nothing left to erase");
      },
    },
    {
      id: "recording-review",
      title: "A recording whose deletion was never confirmed, reviewed in Recently deleted",
      world(world) {
        world.notes.notes = world.notes.notes.filter((one) => one.id !== "sync");
        world.notes.recordingCleanup = [receipt("0b6f1f0e-52b5-4a0c-9d27-4a0f0c3f7a11", "sync", "sync-recording")];
      },
      stories: [
        'spec/app/notes/voiceDeletion.md, "Story: Finish deleting a voice note for good"',
        'spec/app/notes/voiceDeletion.md, "Story: Restart, and another owner"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await recentlyDeleted(page);
        await text(page, "Recording deletion needs review");
        await shot("Recording deletion needs review");
        await tap(page, "Review");
        await text(page, "Delete the recording?");
        await shot("Delete the recording? Keep it or delete it");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("Back put the review aside");
        await restart(capture, "Open Enclave launch");
        await recentlyDeleted(page);
        await page.waitForTimeout(2500);
        await shot("after a restart: the review offered again");
        await tap(page, "Review");
        await tap(page, "Delete recording");
        await page.waitForTimeout(2500);
        await shot("Delete recording: the phone could not confirm it, still to review");
        await nextOwner(capture);
        await recentlyDeleted(page);
        await page.waitForTimeout(2500);
        await shot("the next owner: no review of my recording");
      },
    },
    {
      id: "browser-denies",
      title: "A browser that refuses the microphone: Mic unavailable",
      device: "browser",
      stories: ['spec/app/notes/microphone.md, "Story: Allow the microphone for a voice note"'],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await page.evaluate(() => {
          navigator.mediaDevices.getUserMedia = () => Promise.reject(new DOMException("Permission denied", "NotAllowedError"));
        });
        await page.context().clearPermissions();
        await tap(page, "Record voice note");
        await text(page, "Mic unavailable");
        await shot("the browser refused the microphone: Mic unavailable");
        await tap(page, "Discard recording");
        await page.locator("[data-alpha-subview=notes-list]").waitFor();
        await shot("Discard closed it, back at the list");
        await tap(page, "Record voice note");
        await text(page, "Mic unavailable");
        await page.waitForTimeout(800);
        await shot("Mic unavailable again, before the swipe in from the edge");
        await page.mouse.move(4, 420);
        await page.mouse.down();
        await page.mouse.move(160, 424, { steps: 10 });
        await page.mouse.up();
        await page.waitForTimeout(1500);
        await shot("Back, swiped from the edge: what it returns to");
        if (!(await page.getByText("Mic unavailable").filter({ visible: true }).first().isVisible())) {
          await tap(page, "Record voice note");
          await text(page, "Mic unavailable");
        }
        await tap(page, "Record");
        await page.waitForTimeout(1500);
        await shot("Record again, the browser still denying: Mic unavailable stays");
        await page.evaluate(() => {
          delete (navigator.mediaDevices as { getUserMedia?: unknown }).getUserMedia;
        });
        await page.context().grantPermissions(["microphone"]);
        await tap(page, "Record");
        await page.waitForTimeout(4000);
        await shot("Record once the browser allows it: what it does");
      },
    },
    {
      id: "record-phone",
      requiresLauncher: "Checks the ongoing phone recording from Home.",
      title: "Recording on the phone: from Home, and a microphone that fails",
      phone: grantedMicrophone,
      stories: [
        'spec/app/notes/recording.md, "Story: Record a voice note"',
        'spec/app/notes/recording.md, "Story: Leave Notes while recording"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await startRecording(capture, 3000);
        await shot("recording on the phone");
        await capture.press("home");
        await page.waitForTimeout(3000);
        await shot("Home while the recording goes on");
        await capture.open("Notes");
        await page.getByRole("region", { name: "Voice recording" }).waitFor();
        await shot("Notes again: still recording, the time gone on");
        await tap(page, "Discard recording");
        await text(page, "Discard?");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("Back closed the discard question, still recording");
        await page.waitForTimeout(20_000);
        await shot("recording past its first segment");
        await capture.onPhone((phone) => {
          const tape = phone.notes.microphone?.tape;
          if (tape === undefined) return;
          tape.heldMs += tape.state === "recording" ? Date.now() - tape.since : 0;
          Object.assign(tape, { state: "stopped", since: Date.now(), stopReason: "error" });
        });
        await text(page, "Recording stopped. The saved audio is still here.");
        await shot("the microphone failed: recording stopped, the audio kept");
        world.notes.refusing = true;
        await tap(page, "Save recording");
        await page.waitForTimeout(3000);
        await shot("keeping it as a voice note: the store did not take it");
        world.notes.refusing = false;
        if (await button(page, "Check again").isVisible()) {
          await tap(page, "Check again");
          await page.waitForTimeout(3000);
          await shot("checked again");
        }
        if (await button(page, "Save recording").isVisible()) {
          await tap(page, "Save recording");
          await page.waitForTimeout(3000);
          await shot("kept at the second try: the voice note listed");
        }
        await page.locator("[data-alpha-subview=notes-list]").waitFor();
      },
    },
    {
      id: "record-call",
      title: "A phone call pauses a recording on the phone",
      phone: grantedMicrophone,
      stories: ['spec/app/notes/recording.md, "Story: Record a voice note"'],
      async run(capture) {
        const { page, shot } = capture;
        await startRecording(capture, 3000);
        await capture.onPhone((phone) => {
          phone.telephony.live = [{ id: "call-1", state: "active", connectedAt: Date.now() }];
          phone.telephony.report();
        });
        await page.waitForTimeout(2500);
        await shot("a call came in: the recording paused");
        await capture.onPhone((phone) => {
          phone.telephony.live = [];
          phone.telephony.report();
        });
        await page.waitForTimeout(2500);
        await shot("the call ended: Resume offered");
        await tap(page, "Resume");
        await page.waitForTimeout(4000);
        await shot("Resume tapped after the call");
        await onNotification(capture, "recording");
        await page.waitForTimeout(3000);
        await shot("gone on from the notification after the call");
      },
    },
    {
      id: "record-notification",
      requiresLauncher: "Controls the recording from Home through the notification.",
      title: "Pause, go on and stop a recording from its notification",
      phone: durable,
      stories: [
        'spec/app/notes/recording.md, "Story: Record a voice note"',
        'spec/app/notes/recording.md, "Story: Leave Notes while recording"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await capture.onPhone((world) => {
          const held = globalThis as unknown as { alphaMicrophoneOpens?: () => void };
          if (world.notes.microphone) world.notes.microphone.startGate = new Promise<void>((resolve) => { held.alphaMicrophoneOpens = resolve; });
        });
        await tap(page, "Record voice note");
        await text(page, "Starting…");
        await shot("the microphone opening: Starting");
        await page.evaluate(() => { (globalThis as unknown as { alphaMicrophoneOpens?: () => void }).alphaMicrophoneOpens?.(); });
        await text(page, /^Recording$/);
        await page.waitForTimeout(3000);
        await shot("recording");
        await onNotification(capture, "paused");
        await page.waitForTimeout(2000);
        await shot("paused from the notification: Resume offered");
        await onNotification(capture, "recording");
        await page.waitForTimeout(3000);
        await shot("gone on from the notification");
        await tap(page, "Pause");
        await page.waitForTimeout(1500);
        await tap(page, "Resume");
        await page.waitForTimeout(3000);
        await shot("Pause then Resume tapped in Notes: what Resume did");
        await onNotification(capture, "recording");
        await page.waitForTimeout(1500);
        await capture.press("home");
        await page.waitForTimeout(2000);
        await onNotification(capture, "paused");
        await page.waitForTimeout(2000);
        await shot("Home: the recording paused from its notification");
        await capture.open("Notes");
        await page.getByRole("region", { name: "Voice recording" }).waitFor();
        await page.waitForTimeout(1500);
        await shot("Notes again: paused as the notification left it");
        await capture.press("home");
        await page.waitForTimeout(1500);
        await onNotification(capture, "recording");
        await page.waitForTimeout(3000);
        await capture.open("Notes");
        await page.getByRole("region", { name: "Voice recording" }).waitFor();
        await page.waitForTimeout(1500);
        await shot("gone on from the notification while away: what Notes shows");
        await onNotification(capture, "stopped");
        await page.locator("[data-alpha-subview=notes-list]").waitFor();
        await page.waitForTimeout(1500);
        await shot("stopped from the notification: kept as a voice note");
      },
    },
    {
      id: "record-kept",
      title: "Keeping a recording: on its way, refused, unknown, found and missing",
      phone: durable,
      stories: ['spec/app/notes/recording.md, "Story: Record a voice note"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const list = page.locator("[data-alpha-subview=notes-list]");
        await notesList(capture);
        await record(page, 2500);
        const release = holdWrites(world);
        await tap(page, "Stop recording");
        await page.waitForTimeout(1500);
        await shot("stopped, being kept: Saving");
        release();
        await list.waitFor();
        await page.waitForTimeout(1000);
        await shot("kept: the voice note listed");
        await handedOn(capture);
        await record(page, 2500);
        await answering(page, "create-note", "landed");
        await tap(page, "Stop recording");
        await button(page, "Check again").waitFor();
        await shot("the store's answer never came: Check again");
        await unanswered(page);
        await tap(page, "Check again");
        await list.waitFor();
        await page.waitForTimeout(1000);
        await shot("looked up and found: kept once");
        await handedOn(capture);
        await record(page, 2500);
        await answering(page, "create-note", "cut");
        await tap(page, "Stop recording");
        await button(page, "Check again").waitFor();
        await unanswered(page);
        world.notes.failing = true;
        await tap(page, "Check again");
        await page.waitForTimeout(3000);
        await shot("looked up while the store cannot be read: still unknown");
        world.notes.failing = false;
        await tap(page, "Check again");
        await button(page, "Save recording").waitFor();
        await shot("looked up and missing: Save recording or Discard");
        await capture.onPhone((phone) => {
          const tape = phone.notes.microphone?.tape;
          if (tape !== undefined) phone.notes.audio.set(tape.recordingId, { noteId: "", durationMs: 0, erased: "not retained" });
        });
        await tap(page, "Save recording");
        await button(page, "Check again").waitFor();
        await page.waitForTimeout(1000);
        await shot("the phone could not keep its audio: the keeping unknown, Check again");
        await capture.onPhone((phone) => {
          const tape = phone.notes.microphone?.tape;
          if (tape !== undefined) phone.notes.audio.delete(tape.recordingId);
        });
        await tap(page, "Check again");
        await list.waitFor();
        await page.waitForTimeout(1000);
        await shot("looked up again, its audio kept: the voice note listed");
        await capture.onPhone((phone) => {
          if (phone.notes.microphone) phone.notes.microphone.tape = { recordingId: "another-app", ownerDigest: "another-app", folderId: null, state: "recording", heldMs: 0, since: Date.now() };
        });
        await tap(page, "Record voice note");
        await page.waitForTimeout(3000);
        await shot("the microphone taken by another app: nothing recorded, nothing left");
      },
    },
    {
      id: "record-refused",
      title: "Stopped while the agent is still starting: keeping refused, the recording still held",
      phone: durable,
      stories: ['spec/app/notes/recording.md, "Story: Record a voice note"'],
      async run(capture) {
        const { page, shot } = capture;
        const owner = "**/agent/api/auth/me";
        await notesList(capture);
        await record(page, 2500);
        await page.route(owner, (route) => route.fulfill({ status: 503, json: { error: "starting" } }));
        await tap(page, "Stop recording");
        await page.waitForTimeout(3000);
        await shot("stopped while the agent is starting: Saving");
        await page.getByText("Recording stopped. The saved audio is still here.").waitFor({ timeout: 70_000 });
        await page.waitForTimeout(800);
        await button(page, "Save recording").waitFor();
        if (capture.world.notes.notes.some((item) => item.title === "Voice note")) throw new Error("The recording was saved before owner confirmation");
        await shot("keeping refused: the recording still held, Save recording or Discard");
        await page.unroute(owner);
        await tap(page, "Save recording");
        await page.locator("[data-alpha-subview=notes-list]").waitFor();
        await page.waitForTimeout(1000);
        await button(page, "Open Voice note").waitFor();
        if (capture.world.notes.notes.filter((item) => item.title === "Voice note").length !== 1) throw new Error("The recording was not saved exactly once");
        await shot("saved once the agent answered: the voice note listed");
      },
    },
    {
      id: "recording-crash-keeping",
      title: "A crash with nothing written yet: nothing is left, and Record starts nothing",
      phone: durable,
      stories: ['spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off"'],
      async run(capture) {
        const { page, shot } = capture;
        await startRecording(capture, 3000);
        await shot("recording, nothing written yet");
        await reopened(capture);
        await shot("after a crash: nothing was written, nothing is left");
        await capture.onPhone((world) => {
          const refused = Promise.reject(new Error("recovery"));
          refused.catch(() => undefined);
          if (world.notes.microphone) world.notes.microphone.startGate = refused;
        });
        await tap(page, "Record voice note");
        await page.waitForTimeout(3000);
        await shot("Record after that crash: Android refuses to start, nothing records");
      },
    },
    {
      id: "recording-crash-saving",
      title: "A crash while a recording is kept",
      phone: durable,
      stories: ['spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off"'],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await record(page, 4000);
        await answering(page, "create-note", "unheard");
        await tap(page, "Stop recording");
        await page.waitForTimeout(2000);
        await shot("being kept as the phone goes down");
        await reopened(capture);
        await button(page, "Check again").waitFor();
        await shot("after a crash: the keeping unknown, Check again, nothing new begun");
        await unanswered(page);
        await tap(page, "Check again");
        await page.waitForTimeout(3000);
        await shot("looked up: kept once");
      },
    },
    {
      id: "recording-damaged",
      title: "A recording a crash cut off whose parts Android cannot read back",
      phone: durable,
      stories: ['spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off"'],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await record(page, 28_000);
        await page.evaluate(() => addEventListener("pagehide", () => {
          const { tape: _unreadable, ...kept } = JSON.parse(sessionStorage.getItem("alpha-capture-durable") ?? "{}") as { readonly tape?: unknown };
          sessionStorage.setItem("alpha-capture-durable", JSON.stringify(kept));
        }));
        await reopened(capture);
        await shot("after the crash: found damaged, only Discard");
        await tap(page, "Discard recording");
        await page.waitForTimeout(1000);
        await shot("asked before the damaged recording is discarded");
        await page.getByRole("group", { name: "Discard this recording?" }).getByRole("button", { name: "Discard" }).click();
        await page.waitForTimeout(4000);
        await shot("Discard confirmed: what became of the damaged recording");
      },
    },
    {
      id: "recording-hours",
      title: "A recording past an hour",
      phone: grantedMicrophone,
      stories: ['spec/app/notes/recording.md, "Story: Record a voice note"'],
      async run(capture) {
        const { page, shot } = capture;
        await startRecording(capture, 3000);
        await capture.onPhone((world) => {
          const tape = world.notes.microphone?.tape;
          if (tape !== undefined) tape.heldMs += 3_600_000 + 23 * 60_000;
        });
        await text(page, /1:23:\d\d/);
        await page.waitForTimeout(3000);
        await shot("past an hour: h:mm:ss");
        await tap(page, "Pause");
        await page.waitForTimeout(1500);
        await shot("past an hour, paused");
      },
    },
    {
      id: "record-calling",
      title: "A call already on: Record in the Notes header, and Android's prompt allowed during one",
      phone: promptMicrophone,
      stories: ['spec/app/notes/recording.md, "Story: Record a voice note"', 'spec/app/notes/microphone.md, "Story: Allow the microphone for a voice note"'],
      async run(capture) {
        const { page, shot } = capture;
        const recorder = page.getByRole("region", { name: "Voice recording" });
        const call = (on: boolean) => capture.onPhone((phone, live) => {
          phone.telephony.live = live === true ? [{ id: "call-1", state: "active", connectedAt: Date.now() }] : [];
          phone.telephony.report();
        }, on);
        await openMicPrompt(capture);
        await call(true);
        await page.waitForTimeout(2000);
        await capture.onPhone((world) => world.notes.microphone?.answer?.("granted"));
        await page.waitForTimeout(3000);
        await shot("allowed at Android's prompt with a call on: what Notes does");
        if (await recorder.isVisible()) throw new Error("a recording started during a call");
        const offered = await button(page, "Record voice note").isVisible();
        await shot(offered ? "a call on: Record still in the header" : "a call on: no Record in the header");
        if (offered) {
          await tap(page, "Record voice note");
          await page.waitForTimeout(2500);
          await shot("Record tapped during the call: what it does");
        }
        await call(false);
        await page.waitForTimeout(2500);
        await shot("the call ended: Record offered again, nothing recording");
      },
    },
    {
      id: "another-owner-recording-phone",
      title: "On the phone, my unfinished recording is kept from the next owner and offered back",
      phone: durable,
      stories: ['spec/app/notes/recording.md, "Story: Another owner never hears my recording"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await record(page, 28_000);
        await tap(page, "Pause");
        await page.waitForTimeout(1500);
        await shot("my recording, half a minute long, after Pause was tapped");
        theirs(world);
        await reopened(capture);
        await shot("the next owner: no recording of mine");
        mine(world);
        await reopened(capture);
        await shot("I take the phone again: my recording found whole, cut off");
        await capture.onPhone((phone) => {
          const tape = phone.notes.microphone?.tape;
          if (tape !== undefined) Object.assign(tape, { saving: true, state: "stopped" });
        });
        theirs(world);
        await reopened(capture);
        mine(world);
        await reopened(capture);
        await shot("handed to the store before I left: Check again offered");
        if (await button(page, "Check again").isVisible()) {
          await tap(page, "Check again");
          await page.waitForTimeout(3000);
          await shot("looked up: not in the store, Save recording or Discard");
        }
      },
    },
    {
      id: "android-allows",
      title: "Allow the microphone while Notes waits: the recording starts",
      phone: promptMicrophone,
      stories: ['spec/app/notes/microphone.md, "Story: Allow the microphone for a voice note"'],
      async run(capture) {
        const { page, shot } = capture;
        await openMicPrompt(capture);
        await shot("Android's prompt open, the recording waiting behind it");
        await capture.onPhone((world) => world.notes.microphone?.answer?.("granted"));
        await text(page, /^Recording$/);
        await page.waitForTimeout(2500);
        await shot("allowed: the recording that waited started");
      },
    },
    {
      id: "not-connected",
      title: "Notes while the agent's notes are not connected",
      stories: ['spec/app/notes/index.md, "Story: See my notes"', 'spec/app/notes/index.md, "Story: Organise my notes"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        const release = holdReads(world);
        await refreshList(capture);
        await page.waitForTimeout(1500);
        await shot("read again: the last good reading stays while it is read");
        release();
        await page.waitForTimeout(1000);
        world.notes.failing = true;
        await refreshList(capture);
        await text(page, "Notes unavailable");
        await tap(page, "Notes options");
        await shot("unavailable: no New note, no Record, no New folder offered");
        await page.keyboard.press("Escape");
        world.notes.failing = false;
        await page.route("**/api/auth/me", (route) => route.fulfill({ status: 401, json: { error: "Not connected" } }));
        await refreshList(capture);
        await page.waitForTimeout(2500);
        await shot("the agent not connected: what Notes offers");
        await tap(page, "Notes options").catch(() => undefined);
        await page.waitForTimeout(500);
        await shot("the agent not connected: Notes' options");
      },
    },
    {
      id: "organise-more",
      title: "Unpin, move out of a folder, and what the folder's options offer",
      stories: ['spec/app/notes/index.md, "Story: Organise my notes"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const chip = (name: string) => page.getByRole("navigation", { name: "Note folders" }).getByRole("button", { name }).click();
        await notesList(capture);
        await openNote(page, "Enclave launch");
        await tap(page, "More");
        await shot("More over a pinned note: Unpin");
        await page.getByRole("menuitem", { name: "Unpin" }).click();
        await tap(page, "Done");
        await page.waitForTimeout(1500);
        await shot("unpinned: among the other notes");
        await choose(page, "Notes options", "New folder");
        await page.getByLabel("Folder name").fill("Home");
        await tap(page, "Save");
        await page.getByRole("navigation", { name: "Note folders" }).waitFor();
        await choose(page, "Notes options", "New folder");
        await page.getByLabel("Folder name").fill("home");
        await shot("a name a folder already has: Save off");
        await tap(page, "Cancel");
        await openNote(page, "Radiator");
        await choose(page, "More", "Move to Home");
        await tap(page, "Done");
        await chip("Home");
        await button(page, "Open Radiator").waitFor();
        await tap(page, "Notes options");
        await shot("the folder's options: Rename folder and Delete folder");
        await page.keyboard.press("Escape");
        await openNote(page, "Radiator");
        await tap(page, "More");
        await shot("More over a filed note: Move out of folder");
        await page.getByRole("menuitem", { name: "Move out of folder" }).click();
        await tap(page, "Done");
        await page.waitForTimeout(1500);
        await shot("moved out: the folder shows no match");
        await tap(page, "Clear filter");
        const release = holdWrites(world);
        await openNote(page, "Groceries");
        await choose(page, "More", "Pin");
        await tap(page, "Done");
        await page.waitForTimeout(800);
        await tap(page, "Notes options");
        await shot("a change on its way: no other change offered");
        await page.keyboard.press("Escape");
        release();
        await page.waitForTimeout(1500);
        await shot("the change landed: Groceries pinned");
      },
    },
    {
      id: "select-back",
      requiresLauncher: "Checks that leaving for Home ends selection.",
      title: "Back through a selection, and leaving Notes while selecting",
      stories: ['spec/app/notes/index.md, "Story: Select and delete notes"', 'spec/app/notes/index.md, "Story: Leave Notes and come back"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const dialog = page.getByRole("alertdialog").or(page.getByRole("dialog"));
        await notesList(capture);
        await choose(page, "Notes options", "Select");
        await tap(page, "Select Enclave launch");
        await tap(page, "Delete selected notes");
        await dialog.getByRole("button", { name: "Delete", exact: true }).waitFor();
        await shot("the selection under review");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("Back closed the review, the selection stays");
        await capture.press("back");
        await button(page, "Open Groceries").waitFor();
        await shot("Back again left selection");
        await choose(page, "Notes options", "Select");
        await tap(page, "Select Enclave launch");
        await tap(page, "Select Groceries");
        await tap(page, "Delete selected notes");
        let release = () => {};
        world.notes.discardGate = new Promise<void>((resolve) => { release = resolve; });
        await dialog.getByRole("button", { name: "Delete", exact: true }).click();
        await page.waitForTimeout(1200);
        await shot("the deletion on its way: the selection cannot change");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("Back waits for the deletion in progress");
        delete world.notes.discardGate;
        release();
        await button(page, "Undo").waitFor();
        await shot("the deletion done");
        await choose(page, "Notes options", "Select");
        await tap(page, "Select Design sync");
        await capture.press("home");
        await notesList(capture, "Open Design sync");
        await shot("left while selecting: the selection closed");
      },
    },
    {
      id: "write-waits",
      title: "Pin, Share and Delete wait for a save on its way, and a note on its way to Recently deleted",
      stories: ['spec/app/notes/editor.md, "Story: Write a note"', 'spec/app/notes/actions.md, "Story: Share a note"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const body = page.getByLabel("Note", { exact: true });
        await notesList(capture);
        await openNote(page, "Radiator");
        let release = holdWrites(world);
        await body.fill("Call the landlord Friday, before noon.");
        await text(page, "Saving…");
        await choose(page, "More", "Pin");
        await page.waitForTimeout(800);
        await tap(page, "More");
        await shot("Pin asked during the save: Unpin shown, waiting");
        await page.keyboard.press("Escape");
        release();
        await page.waitForTimeout(2500);
        await tap(page, "More");
        await shot("the save landed, then the pin: Unpin offered");
        await page.keyboard.press("Escape");
        release = holdWrites(world);
        await body.fill("Call the landlord Friday, before ten.");
        await text(page, "Saving…");
        await choose(page, "More", "Share");
        await page.waitForTimeout(800);
        await shot("Share asked during the save: waiting");
        release();
        const close = page.getByLabel("Close share").last();
        await close.waitFor({ timeout: 60_000 });
        await shot("the save landed: the share panel opened over the saved words");
        await close.click();
        await page.waitForTimeout(800);
        await shot("the panel closed, the menu still open");
        await page.keyboard.press("Escape");
        world.notes.refusing = true;
        await body.fill("Call the landlord Friday, at nine.");
        await choose(page, "More", "Share");
        await text(page, "Couldn't save");
        await shot("Share asked, the save failed: nothing shared");
        world.notes.refusing = false;
        await tap(page, "Try again");
        await page.waitForTimeout(2000);
        let gone = () => {};
        world.notes.discardGate = new Promise<void>((resolve) => { gone = resolve; });
        await choose(page, "More", "Delete");
        await page.waitForTimeout(1000);
        await shot("on its way to Recently deleted: nothing to type into");
        delete world.notes.discardGate;
        gone();
        await button(page, "Open Groceries").waitFor();
        await openNote(page, "Groceries");
        world.notes.notes = world.notes.notes.filter((one) => one.id !== "groceries");
        world.notes.revision += 1;
        await behind(page, true);
        await behind(page, false);
        await page.waitForTimeout(2500);
        await shot("a note with nothing unsaved, removed elsewhere: its editor closed");
        await tap(page, "New note");
        await page.getByLabel("Title").waitFor();
        await shot("a new note, started on New note");
        await capture.onPhone((phone) => {
          phone.secrets.set = () => { throw new Error("The phone's storage is full"); };
        });
        await page.getByLabel("Title").fill("");
        await body.fill("   ");
        await page.waitForTimeout(1500);
        await shot("no room to keep the draft: told");
        await capture.onPhone((phone) => {
          delete (phone.secrets as { set?: unknown }).set;
        });
        await body.fill("Ring the plumber");
        await page.waitForTimeout(2500);
        await shot("room again: the draft stored and saved");
      },
    },
    {
      id: "menu-next-owner",
      title: "Another owner takes the phone with the note's menu or share panel open",
      stories: ['spec/app/notes/actions.md, "Story: Leave the menu"', 'spec/app/notes/actions.md, "Story: Share a note"'],
      async run(capture) {
        const { page, shot } = capture;
        await notesList(capture);
        await openNote(page, "Enclave launch");
        await tap(page, "More");
        await shot("my note's menu open");
        await handedOver(capture, theirs, "Open Their shopping");
        await shot("the next owner: the menu and my note gone");
        await handedOver(capture, mine, "Open Enclave launch");
        await openNote(page, "Enclave launch");
        await choose(page, "More", "Share");
        await button(page, "Close share").waitFor();
        await capture.onPhone((world) => { world.settings.refusesCopy = true; });
        await tap(page, "Copy text");
        await text(page, "Sharing unavailable");
        await shot("the phone could not copy: Sharing is unavailable");
        await page.waitForTimeout(1000);
        if (!(await button(page, "Close share").isVisible())) await page.getByRole("menuitem", { name: "Share" }).last().click();
        await button(page, "Close share").waitFor();
        await handedOver(capture, theirs, "Open Their shopping");
        await shot("the next owner: the share panel gone");
      },
    },
    {
      id: "link-next-owner",
      title: "Another owner, or a restart, with a link note open and a removal on its way",
      stories: ['spec/app/notes/linkNote.md, "Story: Leave a link note"', 'spec/app/notes/linkNote.md, "Story: Open a link note"'],
      async run(capture) {
        const { page, shot } = capture;
        const agents = "The case for on-device agents";
        await notesList(capture);
        await openNote(page, agents);
        await choose(page, "More", "Remove source");
        await shot("my link note, its question open");
        await handedOver(capture, theirs, "Open Their shopping");
        await shot("the next owner: the question and my link note gone");
        await handedOver(capture, mine, "Open Enclave launch");
        await answering(page, "update-note", "never");
        await openNote(page, agents);
        await choose(page, "More", "Remove source");
        await page.getByRole("button", { name: "Remove", exact: true }).click();
        await button(page, "Open Groceries").waitFor();
        await shot("a removal on its way");
        await restart(capture, "Open Groceries");
        await openNote(page, agents);
        await page.waitForTimeout(1000);
        await shot("after a restart: the removal it cut off, unknown");
        await tap(page, "Back to notes");
        await openNote(page, agents);
        await choose(page, "More", "Remove source");
        let sent = 0;
        page.on("request", (request) => {
          if (request.url().includes("/api/notes/interact") && request.postData()?.includes("update-note") === true) sent += 1;
        });
        const removing = page.waitForRequest((request) => request.url().includes("/api/notes/interact") && request.postData()?.includes("update-note") === true);
        await page.getByRole("button", { name: "Remove", exact: true }).click();
        await removing;
        await button(page, "Open Groceries").waitFor();
        await page.waitForTimeout(1000);
        await shot("a second removal sent, its answer not here yet");
        await handedOver(capture, theirs, "Open Their shopping");
        await shot("the next owner while my removal was on its way: nothing of it");
        await unanswered(page);
        await handedOver(capture, mine, "Open Enclave launch");
        await openNote(page, agents);
        await page.waitForTimeout(1000);
        await shot(`mine again: the removal cut off, sent ${String(sent)} time and never again`);
      },
    },
    {
      id: "transfer-trouble",
      requiresLauncher: "Leaves Notes for Home while an import is being written and checks the late receipt.",
      title: "Imports the store refuses or never confirms, receipts waiting, dismissed and dropped",
      phone: (world) => {
        world.notes.documents = { held: false, next: { status: "picked", text: "Packing list\nPassport\nCharger" }, picks: [], written: [] };
      },
      stories: ['spec/app/notes/transfer.md, "Story: Import and export a text file"', 'spec/app/notes/transfer.md, "Story: Leave Notes while the picker is open"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await notesList(capture);
        await answering(page, "create-note", "conflict");
        await choose(page, "Notes options", "Import text note");
        await text(page, "Couldn't save");
        await shot("an import the store refused");
        await tap(page, "Dismiss");
        await page.waitForTimeout(500);
        await shot("the receipt dismissed");
        await unanswered(page);
        await answering(page, "create-note", "cut");
        await choose(page, "Notes options", "Import text note");
        await text(page, "Save unconfirmed");
        await shot("an import whose answer never came: unsure");
        await unanswered(page);
        await capture.onPhone((phone) => {
          if (phone.notes.documents) phone.notes.documents.next = { status: "broken" } as unknown as NonNullable<typeof phone.notes.documents>["next"];
        });
        await choose(page, "Notes options", "Import text note");
        await text(page, "File inaccessible");
        await shot("the picker failed: told as a file that couldn't be accessed");
        await capture.onPhone((phone) => {
          if (phone.notes.documents) phone.notes.documents.held = true;
        });
        await choose(page, "Notes options", "Import text note");
        await opened(page, "documents");
        await behind(page, true);
        await shot("the picker over Notes, the operation running: Import not offered again");
        await capture.onPhone((phone) => phone.notes.documents?.answer?.({ status: "unreadable" }));
        await page.waitForTimeout(1500);
        await shot("answered while the picker covers Notes");
        await behind(page, false);
        await text(page, "Unreadable text");
        await shot("Notes in front again: the receipt shown");
        await capture.onPhone((phone) => {
          if (phone.notes.documents) Object.assign(phone.notes.documents, { held: false, next: { status: "picked", text: "Too long ago\nPicked before I left" } });
        });
        const release = holdWrites(world);
        await choose(page, "Notes options", "Import text note");
        await page.waitForTimeout(1000);
        await shot("an import on its way: Import not offered");
        await capture.press("home");
        release();
        await notesList(capture, "Open Too long ago");
        await shot("left while it was written: imported, no receipt");
        await capture.onPhone((phone) => {
          if (phone.notes.documents) Object.assign(phone.notes.documents, { next: { status: "picked", handle: "content://documents/gift-ideas.txt" } });
        });
        await openNote(page, "Gift ideas · Priya");
        await choose(page, "More", "Share");
        await button(page, "Close share").waitFor();
        await tap(page, "Save file");
        await text(page, /^Saved(?:Dismiss)?$/);
        await page.keyboard.press("Escape");
        await page.waitForTimeout(800);
        await shot("saved to a file, its receipt in full");
        for (const [wrote, label] of [["failed", "not saved to a file, its receipt in full"], ["unverified", "unconfirmed, its receipt in full"]] as const) {
          await capture.onPhone((phone, to) => {
            if (phone.notes.documents) phone.notes.documents.wrote = to as "failed" | "unverified";
          }, wrote);
          await choose(page, "More", "Share");
          await button(page, "Close share").waitFor();
          await tap(page, "Save file");
          await text(page, wrote === "failed" ? "Couldn't save" : "Save unconfirmed");
          await page.keyboard.press("Escape");
          await page.waitForTimeout(800);
          await shot(label);
        }
        await tap(page, "Back to notes");
        await handedOver(capture, theirs, "Open Their shopping");
        await shot("the next owner: no receipt of mine");
        await handedOver(capture, mine, "Open Enclave launch");
        await capture.onPhone((phone) => {
          if (phone.notes.documents) Object.assign(phone.notes.documents, { next: { status: "picked", text: "Cut off\nAs the phone went down" } });
        });
        await answering(page, "create-note", "never");
        await choose(page, "Notes options", "Import text note");
        await page.waitForTimeout(1500);
        await reopened(capture);
        await shot("after a restart: what is told of the import it cut off");
      },
    },
    {
      id: "voice-trouble",
      title: "A voice note's writes refused, unknown and cut off, and playing to its end",
      world: fieldRecording,
      phone: fieldAudioPhone,
      stories: [
        'spec/app/notes/voice.md, "Story: Read and use the transcript"',
        'spec/app/notes/voice.md, "Story: Listen to a voice note"',
        'spec/app/notes/voice.md, "Story: Come back to a voice note after a restart"',
        'spec/app/notes/voice.md, "Story: Leave a voice note"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const review = async () => {
          await tap(page, /^(Try again|Generate transcript)$/);
          await button(page, "Review transcript").waitFor({ timeout: 30_000 });
          await tap(page, "Review transcript");
          await button(page, "Add to note").waitFor();
        };
        await notesList(capture, "Open Field recording");
        await openNote(page, "Field recording");
        await tap(page, "Play recording");
        await button(page, "Stop recording playback").waitFor();
        await page.waitForFunction(() => (globalThis as unknown as { alphaCapture: { world: PhoneWorld } }).alphaCapture.world.notes.playing !== undefined);
        await capture.onPhone((world) => world.notes.endPlaying?.());
        await button(page, "Play recording").waitFor();
        await shot("played to its end: at rest, Play offered");
        await review();
        await answering(page, "update-note", "conflict");
        await tap(page, "Add to note");
        await text(page, /Couldn't add transcript/);
        await shot("the transcript refused as overtaken");
        await unanswered(page);
        await tap(page, "Back to notes");
        await openNote(page, "Field recording");
        await review();
        await answering(page, "update-note", "never");
        await tap(page, "Add to note");
        await page.waitForTimeout(1500);
        await shot("the transcript on its way to the note");
        await restart(capture, "Open Field recording");
        await openNote(page, "Field recording");
        await page.waitForTimeout(1500);
        await shot("after a restart: what is told of the write it cut off");
        await unanswered(page);
        await capture.onPhone((world) => {
          const held = globalThis as unknown as { alphaHeard?: (words: string) => void };
          world.voice.noteTranscription = () => new Promise<string>((resolve) => { held.alphaHeard = resolve; });
        });
        await tap(page, "Generate transcript");
        await text(page, "Transcribing…");
        await tap(page, "Back to notes");
        await page.waitForTimeout(500);
        await shot("closed while it is transcribed: the list");
        await page.evaluate(() => { (globalThis as unknown as { alphaHeard?: (words: string) => void }).alphaHeard?.("The gate closes at dusk."); });
        await page.waitForTimeout(500);
        await page.evaluate(() => { (globalThis as unknown as { alphaHeard?: (words: string) => void }).alphaHeard?.("Bring the long lens."); });
        await page.waitForTimeout(1500);
        await openNote(page, "Field recording");
        await shot("opened again: what became of the transcript made behind");
        await answering(page, "update-note", "conflict");
        await choose(page, "More", "Pin");
        await text(page, "Couldn't update pin");
        await shot("the pin refused");
        await unanswered(page);
        await answering(page, "update-note", "cut");
        await tap(page, "Back to notes");
        await openNote(page, "Field recording");
        await choose(page, "More", "Pin");
        await text(page, "Pin unconfirmed");
        await shot("the pin unknown");
        await unanswered(page);
        await tap(page, "Back to notes");
        await openNote(page, "Design sync");
        await capture.onPhone((world) => { world.settings.refusesCopy = true; });
        await tap(page, "Copy text");
        await text(page, "Couldn’t copy text. Try again.");
        await shot("the phone could not copy the transcript");
        capture.world.notes.revision += 1;
        await page.waitForTimeout(5000);
        await tap(page, "Copy text");
        await text(page, "This note changed. Reopen it to copy.");
        await shot("the note changed since it was opened: reopen it to copy");
      },
    },
    {
      id: "recording-kept",
      requiresLauncher: "Reopens Notes from Home to settle a pending recording deletion.",
      title: "A recording left for review: kept, erased, or finished by the phone itself",
      world(world) {
        world.notes.notes = world.notes.notes.filter((one) => one.id !== "sync");
        world.notes.recordingCleanup = [receipt("0b6f1f0e-52b5-4a0c-9d27-4a0f0c3f7a11", "sync", "sync-recording")];
      },
      phone: (world) => {
        world.notes.audio.set("field-recording", { noteId: "field", durationMs: 32_000 });
        world.notes.audio.set("walk-recording", { noteId: "walk", durationMs: 12_000 });
      },
      stories: ['spec/app/notes/voiceDeletion.md, "Story: Finish deleting a voice note for good"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const pending = () => (world.notes.recordingCleanup ?? []).map(({ noteId }) => noteId);
        await notesList(capture);
        await recentlyDeleted(page);
        await text(page, "Recording deletion needs review");
        await tap(page, "Review");
        await tap(page, "Keep recording");
        await page.waitForTimeout(2500);
        await shot("Keep recording: settled, nothing left to review");
        await restart(capture, "Open Enclave launch");
        await recentlyDeleted(page);
        await page.waitForTimeout(2500);
        await shot("after a restart: kept, not asked again");
        world.notes.recordingCleanup?.push(receipt("3c9a7d54-8a3e-4c7b-8f10-6d2b5e9c0a22", "field", "field-recording"));
        await restart(capture, "Open Enclave launch");
        await recentlyDeleted(page);
        await text(page, "Recording deletion needs review");
        await shot("another recording whose deletion needs review");
        await tap(page, "Review");
        await text(page, "Delete the recording?");
        await capture.onPhone((phone) => { phone.notes.purges = true; });
        await tap(page, "Delete recording");
        await page.waitForTimeout(2500);
        await shot("Delete recording: erased, nothing left to review");
        if (pending().includes("field")) throw new Error("The field recording's receipt is still held");
        world.notes.recordingCleanup?.push(receipt("7f1d2e83-1c4b-4b6a-a5d9-0e8c7b6a5f33", "walk", "walk-recording"));
        await capture.press("home");
        await notesList(capture);
        await page.waitForTimeout(2500);
        await recentlyDeleted(page);
        await page.waitForTimeout(2500);
        await shot("a row the phone finished by itself: nothing to review");
        if (pending().includes("walk")) throw new Error("The walk recording's receipt is still held");
      },
    },
    {
      id: "recording-crash-whole",
      title: "A whole recording a crash cut off, offered paused with Resume",
      phone: durable,
      stories: ['spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off"'],
      async run(capture) {
        const { page, shot } = capture;
        await startRecording(capture, 28_000);
        await shot("recording on the phone for half a minute");
        await page.reload();
        const recorder = page.getByRole("region", { name: "Voice recording" });
        await recorder.or(page.locator("[data-alpha-home-layer]:not([inert])")).or(button(page, "Open Enclave launch")).first().waitFor({ timeout: 60_000 });
        if (await page.locator("[data-alpha-home-layer]:not([inert])").isVisible()) await capture.open("Notes");
        await page.waitForTimeout(3000);
        await shot("after the crash: the whole recording recovered, paused, Resume offered");
        if (!(await recorder.isVisible())) return;
        await tap(page, "Resume");
        await page.waitForTimeout(3000);
        await shot("Resume tapped after the crash");
        await tap(page, "Stop recording");
        await page.locator("[data-alpha-subview=notes-list]").waitFor();
        await shot("kept as a voice note");
      },
    },
    {
      id: "another-owner-voice",
      title: "Another owner takes the phone while my voice note plays",
      stories: ['spec/app/notes/voice.md, "Story: Another owner never hears my voice notes"'],
      async run(capture) {
        const { shot } = capture;
        await playDesignSync(capture);
        await shot("my voice note playing");
        await nextOwner(capture);
        await shot("the next owner: my voice note let go, nothing playing");
      },
    },
  ],
  unreachable: [
    {
      story: 'spec/app/notes/note.md, "Story: Review a Calendar draft from a note"',
      why: "No control of the page starts it: reviewNoteSchedule (apps/app/src/notes/calendar.vibe:38) has no caller in apps/app/src (only test/notes.test.tsx calls it), and the editor's More menu (apps/app/src/notes/Notes.tsx:167-175) and the voice note's NoteMenu (Notes.tsx:406-409) offer no Calendar action",
    },
  ],
};
