import { Effect } from "effect";
import { expect, it, onTestFinished, vi } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { describeScreen, seeScreen } from "../src/assistant/screen-dom.ts";
import { screenPanelCommand, screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { forgetOwner } from "../src/platform/index.vibe";
import { closeAll, coverLifted, later, only, openOver, until } from "./alpha.tsx";
import { developedRecording, note } from "./fakes/notes.ts";
import { holdHomeRole, scene, services } from "./fakes/scene.ts";
import { alsoPending, textReview } from "./fakes/text-review.ts";
import { fakeWorld } from "./fakes/world.vibe";
import { bindDirect, deviceReceipts, directProposal, lastOwnerTurn, setAskFirst } from "./review-support.tsx";
import type { SuiteWebScreenBridge } from "../src/assistant/suite-web-screen.ts";
import "../src/main.css";

const host: Window & { alphaSuiteScreen?: SuiteWebScreenBridge } = window;
const read = () => host.alphaSuiteScreen?.read();

type NotesScene = ReturnType<typeof scene> & { phone: true; image: true };
type ReviewFixture = ReturnType<typeof textReview>;
type RegionLocator = ReturnType<typeof page.getByRole>;

function attachDevelopedRecording(world: ReturnType<typeof scene>) {
  const { audioId, noteId, durationMs } = developedRecording;
  world.notes.audio.set(audioId, { noteId, durationMs });
  world.notes.notes = world.notes.notes.map((item) => item.id === noteId && item.format !== undefined
    ? { ...item, format: { ...item.format, data: { ...item.format.data, audioId } } }
    : item);
  return developedRecording;
}

async function openLauncherNotes(
  operationId: string,
  action: Parameters<typeof textReview>[2],
  options: { readonly now?: number; readonly prepare?: (world: NotesScene) => void; readonly openNote?: string } = {},
) {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world: NotesScene = { ...scene(), phone: true, image: true, ...(options.now === undefined ? {} : { now: options.now }) };
  holdHomeRole(world);
  options.prepare?.(world);
  const review = textReview(world.notes.owner, operationId, action);
  world.telephony.textReview = review;
  const { alpha, close } = await openOver(fakeWorld(world), only("home", "assistant", "notice", "view:Notes"), { world, surface: { mode: "integrated" } });
  const asking = assistant.runtime(alpha);
  await coverLifted(alpha);
  await setAskFirst(alpha, false);
  await page.getByRole("button", { name: "Notes", exact: true }).click();
  if (options.openNote !== undefined) {
    await page.getByRole("button", { name: `Open ${options.openNote}`, exact: true }).click();
  }
  await until(alpha, asking, Conversation, (state) => state.ready && state.context.showing.tag === "App" && state.context.showing.view === "Notes");
  return { world, review, alpha, asking, close };
}

async function sendScreenPress(
  session: {
    readonly world: NotesScene;
    readonly review: ReviewFixture;
    readonly alpha: Awaited<ReturnType<typeof openOver>>["alpha"];
    readonly asking: ReturnType<typeof assistant.runtime>;
  },
  dock: RegionLocator,
  label: string | undefined,
  id: string | undefined,
  replyText: string,
  waitComplete = true,
) {
  const open = dock.getByRole("button", { name: "Open conversation", exact: true });
  if (open.query() !== null) await open.click();
  await dock.getByRole("textbox", { name: "Message Alpha" }).fill(label === undefined ? "Help me decide what to do in Notes." : `Press ${label}`);
  session.world.ask.metadata = [];
  session.world.ask.nextReplyChunks = [replyText];
  session.world.ask.nextActions = () => {
    if (id === undefined || label === undefined) return [];
    if (id === session.review.proposal.id) return bindDirect(session.world, session.review);
    alsoPending(session.review, id, { type: "screen_press", label }, lastOwnerTurn(session.world).messageId);
    return [directProposal(id)];
  };
  await dock.getByRole("button", { name: "Send", exact: true }).click();
  if (waitComplete) await until(session.alpha, session.asking, Conversation, (state) => state.turn.reply === "Complete");
}

async function startActiveRecording(world: ReturnType<typeof scene>) {
  await page.getByRole("button", { name: "Record voice note", exact: true }).click();
  const recorder = page.getByRole("region", { name: "Voice recording", exact: true });
  await expect.element(recorder.getByRole("button", { name: "Pause", exact: true })).toBeEnabled();
  await expect.poll(() => world.notes.tape.state).toBe("recording");
  world.notes.tape.durationMs = 3_000;
  world.notes.tapeChanged();
  await expect.element(recorder.getByText("Recording", { exact: true })).toBeVisible();
  return { recorder, retained: recorder.element() };
}

async function expectEditorActionsMenu(actions: RegionLocator, trigger: Element) {
  await expect.element(actions).toBeVisible();
  expect(actions.element().id).toBe(trigger.getAttribute("aria-controls"));
  const shareNote = page.getByRole("menuitem", { name: "Share note", exact: true });
  await expect.element(shareNote).toBeVisible();
  expect(read()).toEqual({ offer: expect.objectContaining({ layer: "notes-editor-actions", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "Share note" },
  ] }) as unknown });
  return shareNote;
}

it('Keeps the exact checklist Add item review in the mounted Notes editor (spec/app/notes/editor.md, "Story: Write a note")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const review = textReview(world.notes.owner, "embedded-checklist-add", { type: "screen_press", label: "Add item" });
  world.telephony.textReview = review;
  const { alpha, close } = await openOver(fakeWorld(world), only("home", "assistant", "notice", "view:Notes"), { world, surface: { mode: "integrated" } });
  await coverLifted(alpha);
  await setAskFirst(alpha, false);
  await page.getByRole("button", { name: "Notes", exact: true }).click();
  await page.getByRole("button", { name: "Open Groceries", exact: true }).click();
  const item = "Private card test checklist item";
  const next = page.getByRole("textbox", { name: "New item", exact: true });
  await next.fill(item);
  const add = page.getByRole("button", { name: "Add item", exact: true });
  await expect.element(add).toBeEnabled();
  const shown = screenShown("notes", 1, false, true, false);
  expect(shown?.description.controls).toContainEqual(expect.objectContaining({ role: "button", label: "Add item", consequence: "outward" }));
  expect(JSON.stringify(shown?.description)).not.toContain(item);
  const action = { type: "screen_press", label: "Add item" } as const;
  expect(screenRunNow(action, true, screenVisit(shown, "Press Add item"))).toBe("ControlNotRun");
  const ask = page.getByRole("region", { name: "Ask Alpha", exact: true });
  await ask.getByRole("button", { name: "Open conversation", exact: true }).click();
  await ask.getByRole("textbox", { name: "Message Alpha" }).fill("Press Add item");
  const reply = "I can take you to the checklist item review.";
  world.ask.nextReplyChunks = [reply];
  world.ask.nextActions = () => bindDirect(world, review);
  await ask.getByRole("button", { name: "Send", exact: true }).click();
  await expect.element(ask.getByText(reply, { exact: true })).toBeVisible();
  await expect.element(ask.getByRole("button", { name: "Approve", exact: true })).not.toBeInTheDocument();
  await expect.element(ask.getByText(item, { exact: true })).not.toBeInTheDocument();
  expect(review.claims).toEqual([]);
  expect(world.notes.notes.find(({ id }) => id === "groceries")?.format?.data.items).not.toContainEqual(expect.objectContaining({ t: item }));
  await userEvent.keyboard("{Escape}");
  await expect.element(add).toBeEnabled();
  await add.click();
  await expect.element(next).toHaveValue("");
  await expect.element(page.getByRole("textbox", { name: "Item", exact: true }).last()).toHaveValue(item);
  await close();
});

it('Works Launcher voice transcription (spec/app/notes/voice.md, "Story: Read and use the transcript")', async () => {
  const noteId = "launcher-voice";
  const audioId = "launcher-voice-audio";
  const title = "Launcher recording";
  const durationMs = 4_000;
  const held = Promise.withResolvers<string>();
  const words = "The private rehearsal starts at noon.";
  let requests = 0;
  const session = await openLauncherNotes("generate-launcher-transcript", { type: "screen_press", label: "Generate transcript" }, {
    openNote: title,
    prepare: (prepared) => {
      prepared.notes.notes.unshift(note(noteId, title, "", prepared.now, { kind: "voice", data: { audioId, durationMs, segments: [{ durationMs }] } }));
      prepared.notes.audio.set(audioId, { noteId, durationMs });
      prepared.voice.noteTranscription = () => ++requests === 1 ? Promise.resolve("") : held.promise;
    },
  });
  const { world, review, alpha, asking, close } = session;
  const noteRegion = page.getByRole("region", { name: title, exact: true });
  const ask = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const askToPress = async (label: "Generate transcript" | "Try again" | "Cancel transcription" | "Review transcript" | "Cancel", id: string, scope = ask) => {
    await sendScreenPress(session, scope, label, id, "Working on this recording.", false);
    await expect.poll(() => world.ask.metadata?.at(-1)).toHaveProperty("screen.controls", expect.arrayContaining([
      expect.objectContaining({ role: "button", label }),
    ]));
    expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toContain(words);
    await until(alpha, asking, Conversation, (state) => state.turn.reply === "Complete");
  };
  await expect.element(noteRegion.getByRole("button", { name: "Generate transcript", exact: true })).toBeEnabled();
  const mounted = noteRegion.element();
  const revision = world.notes.revision;
  await askToPress("Generate transcript", review.proposal.id);
  await expect.poll(async () => {
    await later(alpha, 150);
    return { requests, claims: review.claims };
  }).toEqual({ requests: 1, claims: [review.proposal.id] });
  await expect.element(noteRegion.getByText("Transcription failed", { exact: true })).toBeVisible();
  await later(alpha, 300);
  expect(review.receipts).not.toContainEqual(expect.objectContaining({ operationId: review.proposal.id, outcome: "applied" }));
  await askToPress("Try again", "retry-launcher-transcript");
  await expect.element(noteRegion.getByRole("button", { name: "Cancel transcription", exact: true })).toBeEnabled();
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "retry-launcher-transcript", outcome: "applied" }));
  await askToPress("Cancel transcription", "cancel-launcher-transcript");
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "cancel-launcher-transcript", outcome: "applied" }));
  await expect.element(noteRegion.getByRole("button", { name: "Try again", exact: true })).toBeEnabled();
  held.resolve(words);
  await later(alpha, 150);
  expect(noteRegion.element()).toBe(mounted);
  const reviewTranscript = noteRegion.getByRole("button", { name: "Review transcript", exact: true });
  await expect.element(reviewTranscript).not.toBeInTheDocument();
  expect({ requests, revision: world.notes.revision }).toEqual({ requests: 2, revision });
  world.voice.noteTranscription = () => { requests += 1; return Promise.resolve(words); };
  await askToPress("Try again", "stage-launcher-transcript");
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "stage-launcher-transcript", outcome: "applied" }));
  await expect.element(reviewTranscript).toBeEnabled();
  await askToPress("Review transcript", "review-launcher-transcript");
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "review-launcher-transcript", outcome: "applied" }));
  const dialog = page.getByRole("dialog", { name: "Review transcript", exact: true });
  await expect.element(dialog.getByText(words, { exact: true })).toBeVisible();
  const reviewAsk = dialog.getByRole("region", { name: "Ask Alpha", exact: true });
  await expect.element(reviewAsk, { timeout: 3_000 }).toBeInTheDocument();
  await askToPress("Cancel", "dismiss-launcher-transcript", reviewAsk);
  expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "notes", layer: "Review transcript", controls: [
    { role: "button", label: "Cancel" },
  ] } });
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "dismiss-launcher-transcript", outcome: "applied" }));
  await expect.element(dialog).not.toBeInTheDocument();
  await expect.element(reviewTranscript).toBeEnabled();
  expect(noteRegion.element()).toBe(mounted);
  expect({ requests, revision: world.notes.revision }).toEqual({ requests: 3, revision });
  await close();
});

async function pressNamed(label: string) {
  const control = read()?.offer?.controls.find((entry) => entry.role === "button" && entry.label === label);
  expect(control?.id).toBeDefined();
  const id = control?.id ?? "";
  const outcome = host.alphaSuiteScreen?.perform(id);
  await expect.poll(() => outcome === "pending" ? host.alphaSuiteScreen?.status(id) : outcome).toBe("applied");
}

function positionOfNote(button: Element) {
  const index = page.getByRole("button", { name: /^Open /u }).elements().findIndex((one) => one === button);
  if (index === -1) throw new Error("Expected a listed note");
  return `Open note in position ${index + 1}`;
}

async function openListedNote(title: string) {
  const button = page.getByRole("button", { name: `Open ${title}`, exact: true });
  await expect.element(button).toBeVisible();
  button.element().scrollIntoView({ block: "center" });
  const label = positionOfNote(button.element());
  await expect.poll(() => read()?.offer?.controls.find((control) => control.label === label)?.id).toBeDefined();
  expect(JSON.stringify(read())).not.toContain(title);
  await pressNamed(label);
}

// spec/app/notes/editor.md, "Only the owner discards an unsaved draft, or a new note open in the editor, and never one being saved"
it('Shows discard only in the new editor through autosave (spec/app/notes/editor.md, "Story: Write a note")', async () => {
  const { world, alpha, asking, close } = await openLauncherNotes("discard-new", { type: "screen_press", label: "More" });
  const discard = () => {
    const command = screenPanelCommand("Discard this note", "notes");
    const screen = screenShown("notes", 1, false, true, false);
    if (!command || !screen) throw new Error("Missing Notes command or screen");
    expect(command.failure).not.toMatch(/delete/iu);
    return () => asking.runPromise(command.open(screen, Effect.succeed(true)));
  };
  const more = page.getByRole("button", { name: "More", exact: true });
  const choice = page.getByRole("menuitem", { name: "Delete", exact: true });
  const title = page.getByRole("textbox", { name: "Title", exact: true });
  await page.getByRole("button", { name: "New note", exact: true }).click();
  await expect.element(title).toBeVisible();
  const first = title.element();
  const stale = discard();
  await title.fill("test");
  await later(alpha, 1_000);
  await expect.poll(() => world.notes.notes.filter((row) => row.title === "test")).toHaveLength(1);
  await expect.element(more).toBeEnabled();
  expect(title.element()).toBe(first);
  expect(await stale()).toBe(false);
  const revision = world.notes.revision;
  const opened = discard()();
  await expect.element(choice).toBeEnabled();
  await later(alpha, 150);
  expect(await opened).toBe(true);
  await userEvent.keyboard("{Escape}");
  await expect.element(choice).not.toBeInTheDocument();
  const priorVisit = discard();
  await page.getByRole("button", { name: "Done", exact: true }).click();
  await page.getByRole("button", { name: "Open test", exact: true }).click();
  await expect.element(title).toHaveValue("test");
  expect(title.element()).not.toBe(first);
  expect(await priorVisit()).toBe(false);
  expect(await discard()()).toBe(false);
  await expect.element(choice).not.toBeInTheDocument();
  await more.click();
  await expect.element(choice).toBeEnabled();
  expect(choice.element().hasAttribute("data-note-delete")).toBe(false);
  expect(world.notes.revision).toBe(revision);
  await close();
});

it('Works Launcher Notes Share (spec/app/notes/actions.md, "Story: Share a note")', async () => {
  const title = "Launcher share test";
  const body = "Private draft text that stays in Notes.";
  const session = await openLauncherNotes("open-share-actions", { type: "screen_press", label: "More" }, {
    openNote: title,
    prepare: (prepared) => {
      prepared.notes.notes.unshift(note("launcher-share-note", title, body, prepared.now));
    },
  });
  const { world, review, alpha, close } = session;
  const askToPress = async (label: "More" | "Share note" | "Close share", id: string, scope = page.getByRole("region", { name: "Ask Alpha", exact: true })) => {
    await sendScreenPress(session, scope, label, id, "Opening the available Notes control.");
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: id, outcome: "applied" }));
  };
  const revision = world.notes.revision;
  await expect.element(page.getByRole("button", { name: "More", exact: true })).toBeEnabled();
  await askToPress("More", review.proposal.id);
  const menu = page.getByRole("menu", { name: "Note actions", exact: true });
  await expect.element(menu.getByRole("menuitem", { name: "Share note", exact: true })).toBeEnabled();
  expect(menu.element().querySelector("[data-alpha-menu-dock], [data-alpha-assistant-in-layer]")).toBeNull();
  const retained = menu.element();
  await menu.getByRole("menuitem", { name: "Share note", exact: true }).click();
  const share = page.getByRole("dialog", { name: "Share", exact: true });
  await expect.element(share.getByRole("button", { name: "Close share", exact: true })).toBeEnabled();
  const shareAsk = share.getByRole("region", { name: "Ask Alpha", exact: true });
  await expect.element(shareAsk, { timeout: 3_000 }).toBeInTheDocument();
  await askToPress("Close share", "dismiss-launcher-share", shareAsk);
  expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "notes", layer: "Share", controls: [{ role: "button", label: "Close share" }] } });
  expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toContain(body);
  await expect.element(share).not.toBeInTheDocument();
  await expect.element(menu.getByRole("menuitem", { name: "Share note", exact: true })).toBeEnabled();
  expect(menu.element()).toBe(retained);
  expect({ copied: world.settings.copied, revision: world.notes.revision }).toEqual({ copied: [], revision });
  // spec/app/notes/transfer.md, "Story: Import and export a text file"
  expect(world.notes.saved).toEqual([]);
  await menu.getByRole("menuitem", { name: "Share note", exact: true }).click();
  await share.getByRole("button", { name: "Save file", exact: true }).click();
  await expect.poll(() => world.notes.saved).toEqual([
    { handle: `content://documents/${encodeURIComponent(title)}.txt`, text: `${title}\n\n${body}` },
  ]);
  expect([world.settings.shared, world.settings.copied, world.notes.revision]).toEqual([[], [], revision]);
  await close();
});

// spec/app/notes/voice.md, "Story: Share the text of a saved voice note"
it('Launcher voice playback (spec/app/notes/voice.md, "Story: Listen to a voice note")', async () => {
  const { audioId, noteId } = developedRecording;
  const session = await openLauncherNotes("play-launcher-voice", { type: "screen_press", label: "Play recording" }, {
    openNote: "Design sync",
    prepare: attachDevelopedRecording,
  });
  const { world, review, alpha, close } = session;
  const detail = page.getByRole("region", { name: "Design sync", exact: true });
  const more = detail.getByRole("button", { name: "More", exact: true });
  const play = detail.getByRole("button", { name: "Play recording", exact: true });
  const stop = detail.getByRole("button", { name: "Stop recording playback", exact: true });
  const askToPress = async (
    label: "Play recording" | "Stop recording playback" | "Close share", id: string,
    ask = page.getByRole("region", { name: "Ask Alpha", exact: true }),
  ) => {
    await sendScreenPress(session, ask, label, id, "Working on this recording.");
    expect(world.ask.metadata?.at(-1)).toHaveProperty("screen.controls",
      expect.arrayContaining([expect.objectContaining({ label, role: "button" })]));
  };
  await expect.element(play).toBeEnabled();
  const start = Promise.withResolvers<void>();
  world.notes.playGate = start.promise;
  try {
    await askToPress("Play recording", review.proposal.id);
    await expect.poll(() => world.notes.preparingPlayback).toBe(true);
    await later(alpha, 300);
    expect(world.notes.playing).toBeUndefined();
    expect(review.receipts).not.toContainEqual(expect.objectContaining({ operationId: review.proposal.id, outcome: "applied" }));
  } finally {
    delete world.notes.playGate;
    start.resolve();
  }
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: review.proposal.id, outcome: "applied" }));
  await expect.poll(() => world.notes.playing).toEqual({ audioId, noteId, offsetMs: 0 });
  await expect.element(stop).toBeEnabled();
  const currentRequest = world.notes.playing;
  const pane = detail.element();
  const moreButton = more.element();
  const revision = world.notes.revision;
  await page.getByRole("button", { name: "Minimize chat", exact: true }).click();
  await more.click();
  await page.getByRole("menuitem", { name: "Share", exact: true }).click();
  const share = page.getByRole("dialog", { name: "Share", exact: true });
  await expect.element(share.getByRole("button", { name: "Close share", exact: true })).toBeEnabled();
  const ask = share.getByRole("region", { name: "Ask Alpha", exact: true });
  await expect.element(ask, { timeout: 3_000 }).toBeInTheDocument();
  await askToPress("Close share", "close-voice-share", ask);
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "close-voice-share", outcome: "applied" }));
  expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "notes", layer: "Share", controls: [{ role: "button", label: "Close share" }] } });
  await expect.element(share).not.toBeInTheDocument();
  await expect.element(stop).toBeEnabled();
  expect(detail.element()).toBe(pane);
  expect(more.element()).toBe(moreButton);
  expect(world.notes.playing).toBe(currentRequest);
  const halt = Promise.withResolvers<void>();
  world.notes.haltGate = halt.promise;
  try {
    await askToPress("Stop recording playback", "stop-launcher-voice");
    await expect.element(stop).toBeDisabled();
    await later(alpha, 300);
    expect(world.notes.playing).toBe(currentRequest);
    expect(review.receipts).not.toContainEqual(expect.objectContaining({ operationId: "stop-launcher-voice", outcome: "applied" }));
  } finally {
    delete world.notes.haltGate;
    halt.resolve();
  }
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "stop-launcher-voice", outcome: "applied" }));
  await expect.element(play).toBeEnabled();
  expect(play.element().closest("section")).toBe(pane);
  expect(world.notes.playing).toBeUndefined();
  expect({ copied: world.settings.copied, revision: world.notes.revision }).toEqual({ copied: [], revision });
  await close();
});

// spec/app/notes/voice.md, "Story: Leave a voice note"
it('Launcher Notes details (spec/app/notes/linkNote.md, "Story: Leave a link note")', async () => {
  const openPage = vi.spyOn(window, "open").mockReturnValue(null);
  onTestFinished(() => openPage.mockRestore());
  const session = await openLauncherNotes("open-link-actions", { type: "screen_press", label: "More" });
  const { world, review, alpha, close } = session;
  const ask = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const reply = async (label?: "More" | "Back to notes" | "Cancel", id?: string, scope = ask) => {
    await sendScreenPress(session, scope, label, id, "Checking Notes.");
    if (id !== undefined) {
      await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: id, outcome: "applied" }));
    }
  };
  const revision = world.notes.revision;
  for (const [kind, title] of [["link", "The case for on-device agents"], ["voice", "Design sync"]] as const) {
    const row = page.getByRole("button", { name: `Open ${title}`, exact: true });
    await expect.element(row).toBeVisible();
    const original = row.element();
    const list = original.closest('[data-alpha-subview="notes-list"]');
    await row.click();
    const pane = page.getByRole("region", { name: title, exact: true });
    const more = pane.getByRole("button", { name: "More", exact: true });
    await expect.element(more).toBeEnabled();
    const originalPane = pane.element();
    const trigger = more.element();
    await reply("More", `open-${kind}-actions`);
    const menu = page.getByRole("menu", { name: "Note actions", exact: true });
    await expect.element(menu).toBeVisible();
    const shown = menu.element();
    expect(shown.id).toBe(trigger.getAttribute("aria-controls"));
    expect(shown.querySelector("[data-alpha-menu-dock], [data-alpha-assistant-in-layer]")).toBeNull();
    expect(seeScreen(document)).toMatchObject({ layer: "Note actions", controls: [] });
    expect(menu.element()).toBe(shown);
    if (kind === "link") {
      await menu.getByRole("menuitem", { name: "Remove source", exact: true }).click();
      const warning = pane.getByRole("alert").filter({ has: page.getByRole("button", { name: "Cancel", exact: true }) });
      await expect.element(warning).toBeVisible();
      await reply();
      expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "notes", controls: [{ role: "button", label: "Cancel" }],
        text: expect.stringContaining("Remove web source?") as unknown } });
      expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toContain(title);
      await reply("Cancel", "cancel-launcher-link-source");
      await expect.element(warning).not.toBeInTheDocument();
      expect(pane.element()).toBe(originalPane);
    } else {
      await userEvent.keyboard("{Escape}");
      if (menu.query() !== null) await userEvent.keyboard("{Escape}");
    }
    await expect.element(menu).not.toBeInTheDocument();
    await reply("Back to notes", `return-from-${kind}-detail`);
    await expect.element(pane).not.toBeInTheDocument();
    expect(row.element()).toBe(original);
    expect(original.closest('[data-alpha-subview="notes-list"]')).toBe(list);
    const minimize = ask.getByRole("button", { name: "Minimize chat", exact: true });
    if (minimize.query() !== null) await minimize.click();
  }
  expect(openPage).not.toHaveBeenCalled();
  expect({ playing: world.notes.playing, copied: world.settings.copied, revision: world.notes.revision }).toEqual({
    playing: undefined, copied: [], revision,
  });
  await close();
});

// spec/app/notes/recording.md, "Story: Discard a recording"
it('Launcher recorder commands (spec/app/notes/recording.md, "Story: Record a voice note")', async () => {
  const session = await openLauncherNotes("pause-launcher-tape", { type: "screen_press", label: "Pause" });
  const { world, review, alpha, close } = session;
  const { recorder, retained } = await startActiveRecording(world);
  const native = world.notes.tape.recordingId;
  const revision = world.notes.revision;
  const ask = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const send = (label: "Pause" | "Resume" | "Keep", id: string) =>
    sendScreenPress(session, ask, label, id, "Checking the recorder.");
  const check = async (label: "Pause" | "Resume", id: string, before: "recording" | "paused", drawn: "Recording" | "Paused", succeeds: boolean) => {
    const acknowledgement = Promise.withResolvers<void>();
    void acknowledgement.promise.catch(() => undefined);
    world.notes.commandGate = acknowledgement.promise;
    try {
      await send(label, id);
      expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "notes", controls: expect.arrayContaining([{ role: "button", label }]) as unknown } });
      await expect.element(recorder.getByText(drawn, { exact: true })).toBeVisible();
      await later(alpha, 350);
      expect(world.notes.tape.state).toBe(before);
      expect(review.receipts).not.toContainEqual(expect.objectContaining({ operationId: id, outcome: "applied" }));
    } finally {
      delete world.notes.commandGate;
      if (succeeds) acknowledgement.resolve();
      else acknowledgement.reject(new Error("The recorder did not acknowledge the command"));
    }
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: id, outcome: succeeds ? "applied" : "unknown" }));
    expect(recorder.element()).toBe(retained);
  };
  await check("Pause", review.proposal.id, "recording", "Paused", true);
  expect(world.notes.tape.state).toBe("paused");
  await check("Resume", "resume-launcher-tape", "paused", "Recording", true);
  expect(world.notes.tape.state).toBe("recording");
  const discard = recorder.getByRole("button", { name: "Discard recording", exact: true });
  const warning = recorder.getByRole("group", { name: "Discard this recording?", exact: true });
  const minimize = ask.getByRole("button", { name: "Minimize chat", exact: true });
  if (minimize.query() !== null) await minimize.click();
  await discard.click();
  await expect.element(warning.getByRole("button", { name: "Keep", exact: true })).toBeEnabled();
  const held = retained.ownerDocument.createElement("style");
  held.textContent = '[data-test-held-recorder][data-alpha-suite-layer="notes-recording-active"] { display: none !important; }';
  retained.setAttribute("data-test-held-recorder", "");
  retained.ownerDocument.head.append(held);
  try {
    await send("Keep", "hidden-recorder-return");
    await expect.element(warning).not.toBeInTheDocument();
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "hidden-recorder-return", outcome: "unknown" }));
  } finally {
    held.remove();
    retained.removeAttribute("data-test-held-recorder");
  }
  if (minimize.query() !== null) await minimize.click();
  await discard.click();
  await expect.element(warning.getByRole("button", { name: "Keep", exact: true })).toBeEnabled();
  world.notes.tape.durationMs = 4_300;
  world.notes.tapeChanged();
  await send("Keep", "keep-launcher-tape");
  expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "notes", controls: [{ role: "button", label: "Keep" }],
    text: expect.stringContaining("Discard?") as unknown } });
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "keep-launcher-tape", outcome: "applied" }));
  await expect.element(warning).not.toBeInTheDocument();
  expect(recorder.element()).toBe(retained);
  expect({ requests: world.notes.told, recording: world.notes.tape.recordingId, state: world.notes.tape.state })
    .toEqual({ requests: ["Start", "Pause", "Resume"], recording: native, state: "recording" });
  await check("Pause", "unacknowledged-launcher-pause", "recording", "Paused", false);
  // spec/app/notes/recording.md, "A microphone error, or the microphone taken away, stops the recording and keeps every segment already written"
  await expect.poll(() => world.notes.tape.state).toBe("stopped");
  expect({ requests: world.notes.told, recording: world.notes.tape.recordingId, revision: world.notes.revision })
    .toEqual({ requests: ["Start", "Pause", "Resume", "End"], recording: native, revision });
  await close();
});

// spec/app/notes/recording.md, "Story: Discard a recording"
it('Standalone recorder commands (spec/app/notes/recording.md, "Story: Record a voice note")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const { close } = await openOver(fakeWorld(world), only("view:Notes", "notice"), { world, surface: { mode: "app", view: "Notes" } });
  const { recorder, retained } = await startActiveRecording(world);
  const tape = world.notes.tape.recordingId;
  const offer = read()?.offer;
  expect(offer).toMatchObject({ layer: "notes-recording-active", controls: [{ role: "button", label: "Pause", id: expect.any(String) as unknown }] });
  expect(JSON.stringify(offer)).not.toContain(tape);
  const id = offer?.controls[0]?.id ?? "";
  const acknowledgement = Promise.withResolvers<void>();
  world.notes.commandGate = acknowledgement.promise;
  try {
    expect(host.alphaSuiteScreen?.perform(id)).toBe("pending");
    await expect.element(recorder.getByText("Paused", { exact: true })).toBeVisible();
    expect(host.alphaSuiteScreen?.status(id)).toBe("pending");
    expect(world.notes.tape.state).toBe("recording");
  } finally {
    delete world.notes.commandGate;
    acknowledgement.resolve();
  }
  await expect.poll(() => host.alphaSuiteScreen?.status(id)).toBe("applied");
  expect(world.notes.tape.state).toBe("paused");
  expect(host.alphaSuiteScreen?.perform(id)).toBe("refused");
  await pressNamed("Resume");
  const discard = recorder.getByRole("button", { name: "Discard recording", exact: true });
  const warning = recorder.getByRole("group", { name: "Discard this recording?", exact: true });
  const originalDiscard = discard.element();
  await discard.click();
  await expect.element(warning.getByRole("button", { name: "Keep", exact: true })).toBeEnabled();
  const discardOffer = read()?.offer;
  expect(discardOffer).toMatchObject({ layer: "notes-recording-discard-review", controls: [{ role: "button", label: "Keep", id: expect.any(String) as unknown }] });
  const oldKeep = discardOffer?.controls[0]?.id ?? "";
  await userEvent.keyboard("{Escape}");
  await expect.element(warning).not.toBeInTheDocument();
  await discard.click();
  await expect.element(warning).toBeVisible();
  expect(host.alphaSuiteScreen?.perform(oldKeep)).toBe("refused");
  await pressNamed("Keep");
  await expect.element(warning).not.toBeInTheDocument();
  expect(discard.element()).toBe(originalDiscard);
  await expect.poll(() => originalDiscard.ownerDocument.activeElement === originalDiscard).toBe(true);
  expect({ motion: world.notes.tape.state, recording: world.notes.tape.recordingId, requests: world.notes.told })
    .toEqual({ motion: "recording", recording: tape, requests: ["Start", "Pause", "Resume"] });
  expect(recorder.element()).toBe(retained);
  await close();
});

it('Launcher Notes selection (spec/app/notes/index.md, "Story: Select and delete notes")', async () => {
  const session = await openLauncherNotes("enter-launcher-selection", { type: "screen_press", label: "Select" });
  const { world, review, alpha, asking, close } = session;
  const shelf = page.getByRole("region", { name: "Notes", exact: true });
  const options = shelf.getByRole("button", { name: "Notes options", exact: true });
  await expect.element(options).toBeEnabled();
  const mounted = shelf.element();
  const openGroceries = shelf.getByRole("button", { name: "Open Groceries", exact: true });
  await expect.element(openGroceries).toBeVisible();
  const groceryRow = openGroceries.element();
  const revision = world.notes.revision;
  const ask = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const minimize = ask.getByRole("button", { name: "Minimize chat", exact: true });
  const send = (dock: typeof ask, label: "Select" | "Done", id: string) =>
    sendScreenPress(session, dock, label, id, "Checking the Notes selection.", false);
  await options.click();
  const select = page.getByRole("menuitem", { name: "Select", exact: true });
  await expect.element(select).toBeVisible();
  expect(page.getByRole("menu", { name: "Notes options", exact: true }).element().querySelector("[data-alpha-menu-dock], [data-alpha-assistant-in-layer]")).toBeNull();
  await select.click();
  const groceries = shelf.getByRole("button", { name: "Select Groceries", exact: true });
  const article = shelf.getByRole("button", { name: "Select The case for on-device agents", exact: true });
  await groceries.click();
  await expect.element(groceries).toHaveAttribute("aria-pressed", "true");
  world.ask.holdAfterTools = true;
  await send(ask, "Done", "stale-launcher-selection");
  await expect.poll(() => world.ask.turns.size).toBe(1);
  const [answer] = world.ask.turns.values();
  try {
    if (minimize.query() !== null) await minimize.click();
    await groceries.click();
    await article.click();
    await expect.element(article).toHaveAttribute("aria-pressed", "true");
    await expect.element(shelf.getByRole("heading", { name: "1 selected", exact: true })).toBeVisible();
  } finally {
    answer?.();
  }
  await until(alpha, asking, Conversation, (state) => state.turn.reply === "Complete");
  await later(alpha, 150);
  expect(review.claims).not.toContain("stale-launcher-selection");
  expect(review.receipts).toEqual([]);
  await expect.element(article).toHaveAttribute("aria-pressed", "true");
  expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "notes", controls: [{ role: "button", label: "Done" }] } });
  expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toMatch(/Groceries|on-device agents|Delete selected/u);
  await send(ask, "Done", "fresh-launcher-selection");
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "fresh-launcher-selection", outcome: "applied" }));
  expect(shelf.element()).toBe(mounted);
  expect(openGroceries.element()).toBe(groceryRow);
  expect({ revision: world.notes.revision, trash: world.notes.trash }).toEqual({ revision, trash: [] });
  await close();
});

// spec/app/notes/index.md, "Story: Organise my notes"; spec/app/notes/index.md, "The owner narrows the list to a folder, and clears the filter"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Works the visible Notes folder draft (spec/app/notes/index.md, "Story: Select and delete notes")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  world.notes.authMeFailures = 100;
  const { alpha, close, mutations, listReads } = await openNotesAppTrackingMutations(world);
  // spec/app/notes/index.md, "Story: See my notes"; spec/app/notes/index.md, "Opening Notes, or trying again, reads the owner's notes"
  const reconnect = page.getByRole("button", { name: "Reconnect", exact: true });
  const unavailable = (controls: readonly unknown[]) => expect.poll(read).toEqual({
    offer: expect.objectContaining({ view: "notes", layer: "notes-list-unavailable", controls }) as unknown,
  });
  const retryable = () => unavailable([{ id: expect.any(String) as unknown, role: "button", label: "Reconnect" }]);
  await expect.element(reconnect).toBeEnabled();
  await unavailable([]);
  delete world.notes.authMeFailures;
  world.notes.failing = true;
  await reconnect.click();
  await retryable();
  const staleRetry = read()?.offer?.controls[0]?.id ?? "";
  expect(staleRetry).not.toBe("");
  const failedReads = listReads();
  await reconnect.click();
  await expect.poll(listReads).toBeGreaterThan(failedReads);
  await expect.element(reconnect).toBeEnabled();
  expect(host.alphaSuiteScreen?.perform(staleRetry)).toBe("refused");

  // spec/app/notes/index.md, "Story: Another owner never sees my notes"
  const originalOwner = world.notes.owner;
  for (const loss of ["unavailable", "changed"]) {
    const lostOwnerRetry = read()?.offer?.controls[0]?.id ?? "";
    const before = listReads();
    if (loss === "unavailable") world.notes.authMeFailures = 100;
    else world.notes.owner = "another-owner";
    expect(host.alphaSuiteScreen?.perform(lostOwnerRetry)).toBe("pending");
    await unavailable([]);
    expect(listReads()).toBe(before);
    expect(host.alphaSuiteScreen?.perform(lostOwnerRetry)).toBe("refused");
    delete world.notes.authMeFailures;
    world.notes.owner = originalOwner;
    await reconnect.click();
    await retryable();
  }

  const retry = read()?.offer?.controls[0]?.id ?? "";
  const beforeRetry = listReads();
  const recovery = Promise.withResolvers<void>();
  world.notes.failing = false;
  world.notes.stateGate = recovery.promise;
  try {
    expect(host.alphaSuiteScreen?.perform(retry)).toBe("pending");
    await expect.poll(listReads).toBe(beforeRetry + 1);
    await expect.element(page.getByRole("status", { name: "Loading notes", exact: true })).toBeVisible();
    expect(host.alphaSuiteScreen?.status(retry)).toBe("pending");
    expect(host.alphaSuiteScreen?.perform(retry)).toBe("refused");
  } finally {
    delete world.notes.stateGate;
    recovery.resolve();
  }
  await expect.poll(() => host.alphaSuiteScreen?.status(retry)).toBe("applied");
  const groceries = page.getByRole("button", { name: "Open Groceries", exact: true });
  await expect.element(groceries).toBeVisible();
  expect(read()?.offer?.layer).toBe("notes-list");
  expect(listReads()).toBe(beforeRetry + 1);

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/notes/index.md, "Story: See my notes"
  const search = page.getByRole("searchbox", { name: "Search notes", exact: true });
  const oldPosition = read()?.offer?.controls.find(({ label }) => label === "Open note in position 2")?.id ?? "";
  expect(oldPosition).not.toBe("");
  await search.fill("attestation");
  const match = page.getByRole("button", { name: "Open Enclave launch", exact: true });
  await expect.element(match).toBeVisible();
  await expect.element(groceries).not.toBeInTheDocument();
  expect(host.alphaSuiteScreen?.perform(oldPosition)).toBe("refused");
  const oldRow = read()?.offer?.controls.find(({ label }) => label === "Open note in position 1")?.id ?? "";
  expect(oldRow).not.toBe("");
  await page.getByRole("button", { name: "Switch to grid view", exact: true }).click();
  await page.getByRole("button", { name: "Switch to list view", exact: true }).click();
  expect(host.alphaSuiteScreen?.perform(oldRow)).toBe("refused");
  for (const layout of ["Switch to grid view", "Switch to list view"]) {
    const id = read()?.offer?.controls.find(({ role, label }) => role === "toggle" && label === layout)?.id ?? "";
    expect(id).not.toBe("");
    const result = host.alphaSuiteScreen?.perform(id);
    await expect.poll(() => result === "pending" ? host.alphaSuiteScreen?.status(id) : result).toBe("applied");
    await expect.element(search).toHaveValue("attestation");
    await expect.element(match).toBeVisible();
    await expect.element(groceries).not.toBeInTheDocument();
  }
  for (const label of ["Search notes", "Clear search", "Open note in position 1"]) {
    const filtered = read();
    expect(JSON.stringify(filtered)).not.toMatch(/attestation|Enclave launch|Open note in position 2/iu);
    const stale = filtered?.offer?.controls.find((control) => control.label === label)?.id ?? "";
    expect(stale).not.toBe("");
    await search.fill("ATTESTATION ");
    await search.fill("attestation");
    expect(host.alphaSuiteScreen?.perform(stale, label === "Search notes" ? "Stale query" : undefined)).toBe("refused");
    await expect.element(search).toHaveValue("attestation");
  }
  const selectNote = page.getByRole("menuitem", { name: "Select", exact: true });
  await pressNamed("Notes options");
  await expect.element(selectNote).toBeVisible();
  await expect.poll(() => read()?.offer?.controls.find(({ label }) => label === "Select")?.id).toBeDefined();
  await pressNamed("Select");
  await expect.element(page.getByRole("button", { name: "Select Enclave launch", exact: true })).toBeVisible();
  expect(JSON.stringify(read())).not.toMatch(/attestation|Enclave launch/iu);
  await pressNamed("Done");
  await expect.element(search).toHaveValue("attestation");
  await pressNamed("Clear search");
  await expect.element(search).toHaveValue("");
  await expect.element(groceries).toBeVisible();
  const searchHandle = () => read()?.offer?.controls.find(({ role, label }) => role === "field" && label === "Search notes")?.id ?? "";
  const searchId = searchHandle();
  expect(searchId).not.toBe("");
  const missing = "Private missing itinerary";
  const searched = host.alphaSuiteScreen?.perform(searchId, missing);
  await expect.poll(() => searched === "pending" ? host.alphaSuiteScreen?.status(searchId) : searched).toBe("applied");
  await expect.element(search).toHaveValue(missing);
  await expect.element(page.getByRole("heading", { name: "No matching notes", exact: true })).toBeVisible();
  const noMatches = read();
  expect(JSON.stringify(noMatches)).not.toContain(missing);
  expect(noMatches?.offer?.controls.some(({ label }) => label.startsWith("Open note in position"))).toBe(false);
  expect(noMatches?.offer?.controls.filter(({ label }) => label.startsWith("Clear search"))).toEqual([
    { id: expect.any(String) as unknown, role: "button", label: "Clear search" },
    { id: expect.any(String) as unknown, role: "button", label: "Clear search (2)" },
  ]);
  await pressNamed("Notes options");
  await expect.element(selectNote).toBeVisible();
  await expect.poll(() => read()?.offer?.controls.map(({ label }) => label)).toEqual(["Recently deleted", "New folder"]);
  await userEvent.keyboard("{Escape}");
  await expect.element(selectNote).not.toBeInTheDocument();
  await pressNamed("Clear search (2)");
  await expect.element(search).toHaveValue("");
  await expect.element(groceries).toBeVisible();
  expect(listReads()).toBe(beforeRetry + 1);
  expect(mutations).toEqual([]);

  const options = page.getByRole("button", { name: "Notes options", exact: true });
  await expect.element(options).toBeVisible();
  await expect.poll(() => read()?.labels).toEqual(expect.arrayContaining(["Notes", "Notes options"]) as unknown);
  const previous = read()?.offer?.controls[0]?.id ?? "";
  const folder = page.getByRole("menuitem", { name: "New folder", exact: true });
  await options.click();
  await expect.element(folder).toBeVisible();
  await userEvent.keyboard("{Escape}");
  await expect.element(folder).not.toBeInTheDocument();
  expect(host.alphaSuiteScreen?.perform(previous)).toBe("refused");

  const trigger = options.element();
  const offered = read()?.offer?.controls;
  const currentOptions = offered?.find(({ label }) => label === "Notes options")?.id ?? "";
  const beforeRefresh = offered?.find(({ label }) => label === "Open note in position 2")?.id ?? "";
  expect(beforeRefresh).not.toBe("");
  const earlierNewNote = offered?.find(({ label }) => label === "New note")?.id ?? "";
  expect(currentOptions).not.toBe("");
  expect(earlierNewNote).not.toBe("");
  const refreshedTitle = "Private note from a live refresh";
  const alternateTitle = "Another private note in the shelf";
  world.notes.notes.unshift(note("notes-options-refresh", refreshedTitle, "", world.now));
  world.notes.notes.unshift(note("notes-selection-other", alternateTitle, "", world.now));
  world.notes.revision += 1;
  await later(alpha, 31_000);
  await expect.element(page.getByRole("button", { name: `Open ${refreshedTitle}`, exact: true })).toBeVisible();
  expect(options.element()).toBe(trigger);
  expect(host.alphaSuiteScreen?.perform(beforeRefresh)).toBe("refused");
  expect(host.alphaSuiteScreen?.perform(earlierNewNote)).toBe("refused");
  const menuOpened = host.alphaSuiteScreen?.perform(currentOptions);
  await expect.poll(() => menuOpened === "pending" ? host.alphaSuiteScreen?.status(currentOptions) : menuOpened).toBe("applied");
  await expect.element(folder).toBeVisible();
  const openMenu = read();
  expect(openMenu).toEqual({ offer: expect.objectContaining({ layer: "notes-options", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "Select" },
    { id: expect.any(String) as unknown, role: "button", label: "Recently deleted" },
    { id: expect.any(String) as unknown, role: "button", label: "New folder" },
  ] }) as unknown });
  const earlierFolder = openMenu?.offer?.controls[0]?.id ?? "";
  const folderBeforeRead = folder.element();
  const menu = folderBeforeRead.closest('[role="menu"]');
  expect(menu).not.toBeNull();
  const shelf = trigger.closest('[data-alpha-subview="notes-list"]');
  const shelfRevision = shelf?.getAttribute("data-alpha-suite-ready");
  const newNoteInShelf = () => shelf?.querySelector('[data-alpha-suite-control="notes-editor"]');
  const noteBeforeRead = newNoteInShelf();
  expect(noteBeforeRead).toBeInstanceOf(HTMLElement);

  const finishRead = Promise.withResolvers<void>();
  world.notes.stateGate = finishRead.promise;
  try {
    await later(alpha, 31_000);
    await expect.element(folder).not.toBeInTheDocument();
    expect(folderBeforeRead.isConnected).toBe(false);
    expect(menu?.isConnected).toBe(true);
    expect(newNoteInShelf()).toBeNull();
  } finally {
    delete world.notes.stateGate;
    finishRead.resolve();
  }
  await expect.element(folder).toBeVisible();
  expect(trigger.isConnected).toBe(true);
  expect(trigger.getAttribute("aria-expanded")).toBe("true");
  expect(trigger.closest('[data-alpha-subview="notes-list"]')).toBe(shelf);
  expect(shelf?.getAttribute("data-alpha-suite-ready")).toBe(shelfRevision);
  expect(newNoteInShelf()).toBeInstanceOf(HTMLElement);
  expect(newNoteInShelf()).not.toBe(noteBeforeRead);
  expect(folder.element().closest('[role="menu"]')).toBe(menu);
  expect(folder.element()).not.toBe(folderBeforeRead);
  expect(host.alphaSuiteScreen?.perform(earlierFolder)).toBe("refused");

  await pressNamed("New folder");
  const field = page.getByRole("textbox", { name: "Folder name", exact: true });
  await expect.element(field).toBeVisible();
  const draft = read();
  expect(draft).toEqual({ offer: expect.objectContaining({ layer: "notes-folder-draft", controls: [
    { id: expect.any(String) as unknown, role: "field", label: "Folder name" },
    { id: expect.any(String) as unknown, role: "button", label: "Cancel" },
  ] }) as unknown });
  const fieldId = draft?.offer?.controls.find((control) => control.role === "field")?.id ?? "";
  expect(host.alphaSuiteScreen?.perform(fieldId, "Private folder draft")).toBe("applied");
  await expect.element(field).toHaveValue("Private folder draft");
  expect(host.alphaSuiteScreen?.perform(fieldId, "Replay")).toBe("refused");
  expect(JSON.stringify(read())).not.toContain("Private folder draft");
  await pressNamed("Cancel");
  await expect.element(field).not.toBeInTheDocument();
  await expect.poll(() => read()?.labels).toEqual(expect.arrayContaining(["Notes", "Notes options"]) as unknown);
  await expect.element(page.getByRole("button", { name: "Private folder draft" })).not.toBeInTheDocument();

  const ordinaryRow = page.getByRole("button", { name: `Open ${refreshedTitle}`, exact: true });
  const row = ordinaryRow.element();
  await pressNamed("Notes options");
  await expect.element(page.getByRole("menuitem", { name: "Select", exact: true })).toBeVisible();
  await pressNamed("Select");
  const selectingRow = page.getByRole("button", { name: `Select ${refreshedTitle}`, exact: true });
  await expect.element(selectingRow).toHaveAttribute("aria-pressed", "false");
  expect(selectingRow.element()).toBe(row);
  const selectingOffer = read()?.offer;
  expect(selectingOffer).toMatchObject({ layer: "notes-selection-empty", controls: [{ id: expect.any(String) as unknown, role: "button", label: "Done" }] });
  expect(JSON.stringify(selectingOffer)).not.toContain(refreshedTitle);
  const oldDone = selectingOffer?.controls[0]?.id ?? "";
  await selectingRow.click();
  await expect.element(selectingRow).toHaveAttribute("aria-pressed", "true");
  await selectingRow.click();
  await expect.element(selectingRow).toHaveAttribute("aria-pressed", "false");
  expect(host.alphaSuiteScreen?.perform(oldDone)).toBe("refused");
  await selectingRow.click();
  await expect.element(selectingRow).toHaveAttribute("aria-pressed", "true");
  await expect.element(page.getByRole("heading", { name: "1 selected", exact: true })).toBeVisible();
  const picked = read();
  expect(picked?.offer).toMatchObject({ layer: "notes-selection", controls: [{ id: expect.any(String) as unknown, role: "button", label: "Done" }] });
  expect(JSON.stringify(picked)).not.toMatch(/1 selected|Private note|Another private note|Delete selected notes/);
  const heldDone = picked?.offer?.controls[0]?.id ?? "";
  const done = page.getByRole("button", { name: "Done", exact: true });
  const doneButton = done.element();
  const otherRow = page.getByRole("button", { name: `Select ${alternateTitle}`, exact: true });
  const otherNode = otherRow.element();
  await otherRow.click();
  await selectingRow.click();
  await expect.element(selectingRow).toHaveAttribute("aria-pressed", "false");
  await expect.element(otherRow).toHaveAttribute("aria-pressed", "true");
  await expect.element(page.getByRole("heading", { name: "1 selected", exact: true })).toBeVisible();
  expect(done.element()).toBe(doneButton);
  expect(host.alphaSuiteScreen?.perform(heldDone)).toBe("refused");
  await pressNamed("Done");
  await expect.element(ordinaryRow).toBeVisible();
  expect(ordinaryRow.element()).toBe(row);
  expect(page.getByRole("button", { name: `Open ${alternateTitle}`, exact: true }).element()).toBe(otherNode);
  expect(row.closest('[data-alpha-subview="notes-list"]')).toBe(shelf);
  expect(read()?.offer?.layer).toBe("notes-list");
  await pressNamed("Notes options");
  await expect.element(page.getByRole("menuitem", { name: "Select", exact: true })).toBeVisible();
  await pressNamed("Select");
  await pressNamed("Done");
  expect(mutations).toEqual([]);

  const firstFolder = "Original private folder";
  const otherFolder = "Different private folder";
  const pick = (name: string) => page.getByRole("button", { name, exact: true });
  for (const name of [firstFolder, otherFolder]) {
    await options.click();
    await folder.click();
    await field.fill(name);
    await page.getByRole("button", { name: "Save", exact: true }).click();
    await expect.element(pick(name)).toBeEnabled();
  }
  const folders = () => [...world.secrets].filter(([key]) => key.startsWith("notes-folders:"));
  const persisted = folders();
  expect(persisted).toHaveLength(1);
  const unfilteredOptions = read()?.offer?.controls.find(({ label }) => label === "Notes options")?.id ?? "";
  expect(unfilteredOptions).not.toBe("");
  await pick(firstFolder).click();
  await expect.element(page.getByRole("status").filter({ hasText: firstFolder })).toBeVisible();
  expect(host.alphaSuiteScreen?.perform(unfilteredOptions)).toBe("refused");
  await expect.element(folder).not.toBeInTheDocument();
  await pressNamed("Notes options");
  const rename = page.getByRole("menuitem", { name: "Rename folder", exact: true });
  await expect.element(rename).toBeVisible();
  const oldRename = read()?.offer?.controls.find(({ label }) => label === "Rename folder")?.id ?? "";
  expect(oldRename).not.toBe("");
  await userEvent.keyboard("{Escape}");
  await pick(otherFolder).click();
  await options.click();
  await expect.element(rename).toBeVisible();
  expect(host.alphaSuiteScreen?.perform(oldRename)).toBe("refused");

  await pressNamed("Rename folder");
  await expect.element(field).toHaveValue(otherFolder);
  const renameDraft = read();
  expect(renameDraft).toEqual({ offer: expect.objectContaining({ layer: "notes-folder-rename", controls: [
    { id: expect.any(String) as unknown, role: "field", label: "Folder name" },
    { id: expect.any(String) as unknown, role: "button", label: "Cancel" },
  ] }) as unknown });
  expect(JSON.stringify(renameDraft)).not.toContain(otherFolder);
  const oldName = renameDraft?.offer?.controls.find(({ role }) => role === "field")?.id ?? "";
  await field.fill("Owner started editing");
  expect(host.alphaSuiteScreen?.perform(oldName, "Stale text")).toBe("refused");
  await expect.element(field).toHaveValue("Owner started editing");
  const currentName = read()?.offer?.controls.find(({ role }) => role === "field")?.id ?? "";
  expect(host.alphaSuiteScreen?.perform(currentName, "Unsubmitted private rename")).toBe("applied");
  await expect.element(field).toHaveValue("Unsubmitted private rename");
  expect(JSON.stringify(read())).not.toContain("Unsubmitted private rename");
  await pressNamed("Cancel");
  await expect.element(field).not.toBeInTheDocument();
  await expect.element(page.getByRole("status").filter({ hasText: otherFolder })).toBeVisible();
  await expect.element(pick(firstFolder)).toBeEnabled();

  const clear = page.getByRole("button", { name: "Clear filter", exact: true });
  await expect.element(clear).toBeEnabled();
  await options.click();
  await rename.click();
  await field.fill("Unsubmitted private rename");
  await pick(firstFolder).click();
  await expect.element(page.getByRole("button", { name: "Save", exact: true })).toBeDisabled();
  await expect.element(field).toHaveAttribute("data-screen-value-withheld", "");
  expect(JSON.stringify(read()) ?? "").not.toContain("Unsubmitted private rename");
  await page.getByRole("button", { name: "Cancel", exact: true }).click();
  await pick(otherFolder).click();
  await expect.element(page.getByRole("status").filter({ hasText: otherFolder })).toBeVisible();
  const fromOtherFolder = clear.element();
  const initialClear = read()?.offer?.controls.find(({ label }) => label === "Clear filter");
  expect(initialClear).toMatchObject({ id: expect.any(String) as unknown, role: "button" });
  await pick(firstFolder).click();
  await expect.element(page.getByRole("status").filter({ hasText: firstFolder })).toBeVisible();
  expect(clear.element()).toBe(fromOtherFolder);
  expect(host.alphaSuiteScreen?.perform(initialClear?.id ?? "")).toBe("refused");
  await expect.element(page.getByRole("heading", { name: "No matches", exact: true })).toBeVisible();
  expect(JSON.stringify(read())).not.toContain(firstFolder);
  const readsBeforeClear = listReads();
  await pressNamed("Clear filter");
  await expect.element(clear).not.toBeInTheDocument();
  await expect.element(ordinaryRow).toBeVisible();
  expect(ordinaryRow.element().closest('[data-alpha-subview="notes-list"]')).toBe(shelf);
  expect(listReads()).toBe(readsBeforeClear);
  expect(folders()).toEqual(persisted);
  expect(mutations).toEqual([]);

  // spec/app/notes/editor.md, "Story: Leave the editor"; spec/app/notes/index.md, "A draft that waits in the editor is shown at the top of the list, marked unsaved, with Reopen and Discard"
  world.notes.refusing = true;
  await pick("New note").click();
  const title = page.getByRole("textbox", { name: "Title", exact: true });
  await title.fill("Private unfinished trip");
  await pick("Back to notes").click();
  await expect.element(pick("Discard")).toBeEnabled();
  const beforeSearch = [listReads(), mutations.length, world.notes.revision];
  const held = searchHandle();
  expect(held).not.toBe("");
  const applied = host.alphaSuiteScreen?.perform(held, "attestation");
  await expect.poll(() => applied === "pending" ? host.alphaSuiteScreen?.status(held) : applied).toBe("applied");
  await expect.element(search).toHaveValue("attestation");
  await expect.element(match).toBeVisible();
  await expect.element(groceries).not.toBeInTheDocument();
  expect(host.alphaSuiteScreen?.perform(held, "Replay")).toBe("refused");
  const filteredDraft = read();
  expect(filteredDraft?.offer?.controls.map(({ label }) => label)).toEqual(["Search notes", "Clear search"]);
  expect(JSON.stringify(filteredDraft)).not.toMatch(/Private unfinished trip|attestation|Enclave launch/iu);
  await pressNamed("Clear search");
  await expect.element(search).toHaveValue("");
  await expect.element(groceries).toBeVisible();
  expect([listReads(), mutations.length, world.notes.revision]).toEqual(beforeSearch);
  const staleSearch = searchHandle();
  expect(staleSearch).not.toBe("");
  await pick("Reopen").click();
  await expect.element(title).toHaveValue("Private unfinished trip");
  await pick("Back to notes").click();
  await expect.element(pick("Discard")).toBeEnabled();
  expect(host.alphaSuiteScreen?.perform(staleSearch, "Stale query")).toBe("refused");
  await expect.element(search).toHaveValue("");
  await close();
  expect(host.alphaSuiteScreen).toBeUndefined();

  // spec/app/notes/editor.md, "Story: Keep my draft through a restart"
  const draftKey = [...world.secrets.keys()].find((key) => key.startsWith("notes-draft:"));
  if (!draftKey) throw new Error("The phone did not keep the unsaved draft");
  const damaged = JSON.stringify("Private damaged draft");
  world.secrets.set(draftKey, damaged);
  const restarted = await openNotesAppTrackingMutations(world);
  const discard = pick("Discard draft");
  await expect.element(discard).toBeEnabled();
  await expect.element(match).toBeVisible();
  const beforeDrop = searchHandle();
  expect(beforeDrop).not.toBe("");
  await discard.click();
  const keep = pick("Keep draft");
  await expect.element(keep).toBeEnabled();
  expect(host.alphaSuiteScreen?.perform(beforeDrop, "Replace query")).toBe("refused");
  const review = read();
  expect(review).toEqual({ offer: expect.objectContaining({ layer: "notes-draft-discard-review", controls: [
    { role: "button", label: "Keep draft", id: expect.any(String) as unknown },
  ] }) as unknown });
  expect(JSON.stringify(review)).not.toMatch(/Private|Enclave|Discard permanently|Save out draft/iu);
  const visible = screenShown("notes", 1, false, true, false)?.description;
  expect(visible).toMatchObject({ text: "Draft unreadable", controls: [{ role: "button", label: "Keep draft" }] });
  expect(JSON.stringify(visible)).not.toMatch(/Private|Enclave|Discard permanently|Save out draft/iu);
  await keep.click();
  await discard.click();
  await expect.element(keep).toBeEnabled();
  expect(host.alphaSuiteScreen?.perform(review?.offer?.controls[0]?.id ?? "")).toBe("refused");
  const fresh = read()?.offer?.controls[0]?.id ?? "";
  const outcome = host.alphaSuiteScreen?.perform(fresh);
  await expect.poll(() => outcome === "pending" ? host.alphaSuiteScreen?.status(fresh) : outcome).toBe("applied");
  await expect.element(discard).toBeEnabled();
  await expect.element(search).toHaveValue("");
  expect(host.alphaSuiteScreen?.perform(fresh)).toBe("refused");
  expect([read()?.offer?.layer, world.secrets.get(draftKey), restarted.mutations]).toEqual(["notes-list", damaged, []]);
  await discard.click();
  await expect.element(keep).toBeEnabled();
  const racing = read()?.offer?.controls.find(({ label }) => label === "Keep draft")?.id ?? "";
  expect(racing).not.toBe("");
  let removing = false;
  const releaseRemoval = Promise.withResolvers<void>();
  restarted.alpha.runtime.runSync(forgetOwner());
  world.notes.beforeOwnerAuth = () => { removing = true; return releaseRemoval.promise; };
  try {
    await pick("Discard permanently").click();
    await expect.poll(() => removing).toBe(true);
    expect(host.alphaSuiteScreen?.perform(racing)).toBe("pending");
    await later(restarted.alpha, 100);
    expect(host.alphaSuiteScreen?.status(racing)).toBe("pending");
    await expect.element(keep).toBeEnabled();
  } finally {
    delete world.notes.beforeOwnerAuth;
    releaseRemoval.resolve();
  }
  await expect.poll(() => world.secrets.has(draftKey)).toBe(false);
  await expect.element(keep).not.toBeInTheDocument();
  await expect.element(discard).not.toBeInTheDocument();
  await expect.poll(() => host.alphaSuiteScreen?.status(racing), { timeout: 6_000 }).toBe("uncertain");
  expect(read()?.offer?.layer).toBe("notes-list");
  await restarted.close();

  const launcher = await openLauncherNotes("keep-unreadable-draft", { type: "screen_press", label: "Keep draft" }, {
    prepare: (phone) => { phone.secrets.set(draftKey, damaged); },
  });
  await discard.click();
  await expect.element(keep).toBeEnabled();
  const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
  await sendScreenPress(launcher, dock, "Keep draft", launcher.review.proposal.id, "Keeping the draft.");
  await deviceReceipts(launcher.alpha, launcher.review).toContainEqual(expect.objectContaining({ operationId: "keep-unreadable-draft", outcome: "applied" }));
  const sent = launcher.world.ask.metadata?.at(-1);
  expect(sent).toMatchObject({ screen: { view: "notes", controls: [{ role: "button", label: "Keep draft" }] } });
  expect(JSON.stringify(sent)).not.toMatch(/Private|Enclave|Discard permanently|Save out draft/iu);
  expect(launcher.world.secrets.get(draftKey)).toBe(damaged);
  await expect.element(discard).toBeEnabled();
  await launcher.close();
});

async function openNotesAppTrackingMutations(world: ReturnType<typeof scene>) {
  const mutations: string[] = [];
  let reads = 0;
  const { agent } = services(world);
  const opened = await openOver(fakeWorld(world, { agent: (request) => {
    const path = new URL(request.url).pathname;
    if (request.method === "GET" && path === "/api/notes/state") reads += 1;
    if (request.method !== "GET" && path.startsWith("/api/notes/")) mutations.push(path);
    return agent(request);
  } }), only("view:Notes", "notice"), { world, surface: { mode: "app", view: "Notes" } });
  return { ...opened, mutations, listReads: () => reads };
}

async function openNotesOptionsMenu() {
  const options = page.getByRole("button", { name: "Notes options", exact: true });
  await expect.element(options).toBeEnabled();
  const original = options.element();
  await options.click();
  return { options, original };
}

// spec/app/notes/savedImport.md, "Story: Look at saved imported notes"
it('Launcher saved imported notes (spec/app/notes/savedImport.md, "Story: Leave saved imported notes")', async () => {
  const title = "Private earlier Launcher memo";
  const body = "Private text from the earlier library";
  const store = { records: [{ id: "old-launcher", kind: "text" as const, title, body }], trash: [], failing: true };
  const session = await openLauncherNotes("failed-earlier-open", { type: "screen_press", label: "Previous notes" }, {
    prepare: (prepared) => { prepared.notes.previous = store; },
  });
  const { world, review, alpha, close } = session;
  const options = page.getByRole("button", { name: "Notes options", exact: true });
  await expect.element(options).toBeEnabled();
  const original = options.element();
  await options.click();
  const option = page.getByRole("menuitem", { name: "Previous notes", exact: true });
  await expect.element(option).toBeVisible();
  expect(page.getByRole("menu", { name: "Notes options", exact: true }).element().querySelector("[data-alpha-menu-dock], [data-alpha-assistant-in-layer]")).toBeNull();
  const ask = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const askToPress = async (label: "Back to previous notes" | "Return to Notes" | "Try again", id: string) => {
    await sendScreenPress(session, ask, label, id, "Checking Previous notes.");
    const observed = (label === "Try again" ? ["Return to Notes", label] : [label]).map((name) => ({ role: "button", label: name }));
    expect(world.ask.metadata?.at(-1)).toHaveProperty("screen.controls", observed);
    expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toMatch(/Private/u);
  };
  const previous = page.getByRole("region", { name: "Previous notes", exact: true });
  await option.click();
  await expect.element(previous.getByRole("button", { name: "Try again", exact: true })).toBeEnabled();
  const earlierList = previous.element();
  await askToPress("Try again", "failed-earlier-retry");
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "failed-earlier-retry", outcome: "unknown" }));
  await expect.element(previous.getByText("Couldn't load previous notes", { exact: false })).toBeVisible();
  store.failing = false;
  await askToPress("Try again", "loaded-earlier-retry");
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "loaded-earlier-retry", outcome: "applied" }));
  const earlier = page.getByRole("button", { name: new RegExp(title, "u") });
  await expect.element(earlier).toBeVisible();
  expect(previous.element()).toBe(earlierList);
  const article = previous.getByRole("article");
  const minimize = ask.getByRole("button", { name: "Minimize chat", exact: true });
  if (minimize.query() !== null) await minimize.click();
  await earlier.click();
  await expect.element(article.getByText(body, { exact: true })).toBeVisible();
  const held = earlierList.ownerDocument.createElement("style");
  held.textContent = '[data-test-held-earlier][data-alpha-suite-layer="notes-previous-list"] { display: none !important; }';
  earlierList.setAttribute("data-test-held-earlier", "");
  earlierList.ownerDocument.head.append(held);
  try {
    await askToPress("Back to previous notes", "hidden-earlier-return");
    await expect.element(article).not.toBeInTheDocument();
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "hidden-earlier-return", outcome: "unknown" }));
  } finally {
    held.remove();
    earlierList.removeAttribute("data-test-held-earlier");
  }
  if (minimize.query() !== null) await minimize.click();
  await earlier.click();
  await expect.element(article.getByText(body, { exact: true })).toBeVisible();
  await askToPress("Back to previous notes", "show-earlier-list");
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "show-earlier-list", outcome: "applied" }));
  await expect.element(article).not.toBeInTheDocument();
  expect(earlier.element().closest("section")).toBe(earlierList);
  await askToPress("Return to Notes", "return-to-current-notes");
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "return-to-current-notes", outcome: "applied" }));
  expect(options.element()).toBe(original);
  expect(earlierList.isConnected).toBe(false);
  if (minimize.query() !== null) await minimize.click();
  await options.click();
  await expect.element(option).toBeVisible();
  await option.click();
  await expect.element(earlier).toBeVisible();
  expect(previous.element()).not.toBe(earlierList);
  await close();
});

// spec/app/notes/savedImport.md, "Story: Look at saved imported notes"
it('Leaves owner-opened saved imported notes (spec/app/notes/savedImport.md, "Story: Leave saved imported notes")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const title = "Private earlier memo";
  const body = "Private words kept from before";
  const deleted = "Private old deleted note";
  const store = {
    records: [{ id: "old-1", kind: "text" as const, title, body }],
    trash: [{ id: "old-trash-1", kind: "text" as const, title: deleted, body: "Other private words" }],
    failing: true,
  };
  world.notes.previous = store;
  const { close } = await openOver(fakeWorld(world), only("view:Notes", "notice"), { world, surface: { mode: "app", view: "Notes" } });
  const { options, original } = await openNotesOptionsMenu();
  const previous = page.getByRole("menuitem", { name: "Previous notes", exact: true });
  await expect.element(previous).toBeEnabled();
  const optionsOffer = read()?.offer;
  expect(optionsOffer?.controls).toContainEqual({ id: expect.any(String) as unknown, role: "button", label: "Previous notes" });
  expect(JSON.stringify(optionsOffer)).not.toMatch(/Private/u);
  const oldOpen = optionsOffer?.controls.find(({ label }) => label === "Previous notes")?.id ?? "";
  store.failing = false;
  await pressNamed("Previous notes");
  await expect.element(page.getByRole("button", { name: new RegExp(title, "u") })).toBeVisible();
  await pressNamed("Return to Notes");
  expect(options.element()).toBe(original);
  store.failing = true;
  await options.click();
  await expect.element(previous).toBeEnabled();
  expect(host.alphaSuiteScreen?.perform(oldOpen)).toBe("refused");
  await previous.click();
  await expect.element(page.getByRole("button", { name: "Try again", exact: true })).toBeEnabled();
  const failure = read()?.offer;
  expect(failure).toMatchObject({ layer: "notes-previous-failed", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "Return to Notes" }, { id: expect.any(String) as unknown, role: "button", label: "Try again" },
  ] });
  expect(JSON.stringify(failure)).not.toMatch(/Private/u);
  const earlierRetry = failure?.controls[1]?.id ?? "";
  await pressNamed("Return to Notes");
  expect(options.element()).toBe(original);
  await options.click();
  await previous.click();
  await expect.element(page.getByRole("button", { name: "Try again", exact: true })).toBeEnabled();
  expect(host.alphaSuiteScreen?.perform(earlierRetry)).toBe("refused");
  store.failing = false;
  await pressNamed("Try again");

  const earlier = page.getByRole("button", { name: new RegExp(title, "u") });
  await expect.element(earlier).toBeVisible();
  await expect.element(page.getByText(deleted, { exact: true })).toBeVisible();
  const list = read()?.offer;
  expect(list).toMatchObject({ layer: "notes-previous-list", controls: [{ id: expect.any(String) as unknown, role: "button", label: "Return to Notes" }] });
  expect(JSON.stringify(list)).not.toMatch(/Private/u);
  const oldReturn = list?.controls[0]?.id ?? "";

  await earlier.click();
  await expect.element(page.getByRole("article").getByText(body, { exact: true })).toBeVisible();
  expect(host.alphaSuiteScreen?.perform(oldReturn)).toBe("refused");
  const note = read()?.offer;
  expect(note).toMatchObject({ layer: "notes-previous-note", controls: [{ id: expect.any(String) as unknown, role: "button", label: "Back to previous notes" }] });
  expect(JSON.stringify(note)).not.toMatch(/Private/u);
  await pressNamed("Back to previous notes");
  await expect.element(page.getByRole("article")).not.toBeInTheDocument();
  await expect.element(earlier).toBeVisible();
  await pressNamed("Return to Notes");
  await expect.element(earlier).not.toBeInTheDocument();
  expect(options.element()).toBe(original);
  expect(read()?.offer?.layer).toBe("notes-list");
  await close();
});

// spec/app/notes/linkNote.md, "Story: Leave a link note"; spec/app/notes/voice.md, "Story: Leave a voice note"; spec/app/notes/voice.md, "Story: Listen to a voice note"; spec/app/notes/voice.md, "Story: Share the text of a saved voice note"; spec/app/notes/voice.md, "Story: Read and use the transcript"
it('Works Notes details (spec/app/notes/linkNote.md, "Story: Leave a link note"; spec/app/notes/voice.md, "Story: Read and use the transcript")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const { audioId, noteId } = attachDevelopedRecording(world);
  const reviewClip = { noteId: "held-transcript-note", audioId: "held-transcript-audio", durationMs: 5_000, title: "Private field recording" };
  const transcriptWords = "The private meeting moves to Thursday.";
  const stoppedTranscription = Promise.withResolvers<string>();
  const playingTranscription = Promise.withResolvers<string>();
  const finishingTranscription = Promise.withResolvers<string>();
  const pendingReadbackTranscription = Promise.withResolvers<string>();
  const retryTranscription = Promise.withResolvers<string>();
  const transcribedWindows: number[] = [];
  world.notes.notes.unshift(note(reviewClip.noteId, reviewClip.title, "", world.now, {
    kind: "voice", data: { audioId: reviewClip.audioId, durationMs: reviewClip.durationMs, segments: [{ durationMs: reviewClip.durationMs }] },
  }));
  world.notes.audio.set(reviewClip.audioId, { noteId: reviewClip.noteId, durationMs: reviewClip.durationMs });
  world.voice.noteTranscription = ({ noteId, recordingId, offsetMs }) => {
    expect({ noteId, recordingId }).toEqual({ noteId: reviewClip.noteId, recordingId: reviewClip.audioId });
    transcribedWindows.push(offsetMs);
    if (transcribedWindows.length === 1) return stoppedTranscription.promise;
    if (transcribedWindows.length === 2) return playingTranscription.promise;
    if (transcribedWindows.length === 3) return finishingTranscription.promise;
    if (transcribedWindows.length === 4) return pendingReadbackTranscription.promise;
    if (transcribedWindows.length === 5) return retryTranscription.promise;
    return Promise.resolve(transcribedWindows.length === 6 ? "" : transcriptWords);
  };
  const openPage = vi.spyOn(window, "open").mockReturnValue(null);
  onTestFinished(() => openPage.mockRestore());
  const { close, mutations } = await openNotesAppTrackingMutations(world);
  const linkTitle = "The case for on-device agents";
  const voiceTitle = "Design sync";
  const link = page.getByRole("button", { name: `Open ${linkTitle}`, exact: true });
  const voice = page.getByRole("button", { name: `Open ${voiceTitle}`, exact: true });
  const back = page.getByRole("button", { name: "Back to notes", exact: true });
  await expect.element(link).toBeVisible();
  const linkRow = link.element();
  const voiceRow = voice.element();
  const linkPosition = positionOfNote(linkRow);
  const afterLink = page.getByRole("button", { name: "Open Gift ideas · Priya", exact: true }).element();
  const afterLinkPosition = positionOfNote(afterLink);
  const offersFollowingNote = () => read()?.offer?.controls.some(({ label }) => label === afterLinkPosition);
  await page.viewport(390, 360);
  await expect.poll(offersFollowingNote).toBe(false);
  afterLink.scrollIntoView({ block: "center" });
  await expect.poll(offersFollowingNote).toBe(true);
  await page.viewport(390, 844);
  expect(read()?.offer?.controls.some(({ label }) => label === linkPosition)).toBe(false);
  expect(JSON.stringify(read())).not.toMatch(/Design sync|The case for on-device agents|news\.example|Private field recording|Gift ideas|Film camera/u);
  const shelf = linkRow.closest('[data-alpha-subview="notes-list"]');
  const offeredBack = (layer: string) => {
    const offer = read()?.offer;
    expect(offer).toMatchObject({ layer, controls: [
      { id: expect.any(String) as unknown, role: "button", label: "Back to notes" },
      { id: expect.any(String) as unknown, role: "button", label: "More" },
      ...(layer === "notes-voice-note" ? [{ id: expect.any(String) as unknown, role: "button", label: "Play recording" }] : []),
    ] });
    expect(JSON.stringify(offer)).not.toMatch(/on-device agents|Design sync|https:|transcript/i);
    return offer?.controls[0]?.id ?? "";
  };
  const detailActions = async () => {
    const more = page.getByRole("button", { name: "More", exact: true });
    const menu = page.getByRole("menu", { name: "Note actions", exact: true });
    await expect.element(more).toBeVisible();
    const trigger = more.element();
    const old = read()?.offer?.controls.find(({ label }) => label === "More")?.id ?? "";
    expect(old).not.toBe("");
    await more.click();
    await expect.element(menu).toBeVisible();
    await userEvent.keyboard("{Escape}");
    await expect.element(menu).not.toBeInTheDocument();
    expect(host.alphaSuiteScreen?.perform(old)).toBe("refused");
    await pressNamed("More");
    await expect.element(menu).toBeVisible();
    expect(menu.element().id).toBe(trigger.getAttribute("aria-controls"));
    await expect.element(page.getByRole("menuitem", { name: "Delete", exact: true })).toBeVisible();
    expect(read()).toEqual({ offer: expect.objectContaining({ layer: "notes-detail-actions", controls: [] }) as unknown });
    await userEvent.keyboard("{Escape}");
    await expect.element(menu).not.toBeInTheDocument();
    expect(more.element()).toBe(trigger);
  };

  await link.click();
  const linkDetail = page.getByRole("region", { name: linkTitle, exact: true });
  await expect.element(linkDetail).toBeVisible();
  await expect.element(linkDetail.getByRole("button", { name: "More", exact: true })).toBeEnabled();
  const oldLink = offeredBack("notes-linked-note");
  await back.click();
  await expect.element(linkDetail).not.toBeInTheDocument();
  await link.click();
  await expect.element(linkDetail).toBeVisible();
  expect(host.alphaSuiteScreen?.perform(oldLink)).toBe("refused");
  await detailActions();
  const beforeReview = offeredBack("notes-linked-note");
  await linkDetail.getByRole("button", { name: "More", exact: true }).click();
  await page.getByRole("menuitem", { name: "Remove source", exact: true }).click();
  const remove = linkDetail.getByRole("button", { name: "Remove", exact: true });
  await expect.element(remove).toBeVisible();
  expect(host.alphaSuiteScreen?.perform(beforeReview)).toBe("refused");
  const review = read()?.offer;
  expect(review).toMatchObject({ layer: "notes-link-remove-review", controls: [{ id: expect.any(String) as unknown, role: "button", label: "Cancel" }] });
  expect(JSON.stringify(review)).not.toContain(linkTitle);
  const staleCancel = review?.controls[0]?.id ?? "";
  const originalPane = linkDetail.element();
  await linkDetail.getByRole("button", { name: "Cancel", exact: true }).click();
  await expect.element(remove).not.toBeInTheDocument();
  await linkDetail.getByRole("button", { name: "More", exact: true }).click();
  await page.getByRole("menuitem", { name: "Remove source", exact: true }).click();
  await expect.element(remove).toBeVisible();
  expect(host.alphaSuiteScreen?.perform(staleCancel)).toBe("refused");
  await pressNamed("Cancel");
  await expect.element(remove).not.toBeInTheDocument();
  expect(linkDetail.element()).toBe(originalPane);
  await pressNamed("Back to notes");
  await expect.element(linkDetail).not.toBeInTheDocument();
  expect(link.element()).toBe(linkRow);

  await openListedNote(voiceTitle);
  const voiceDetail = page.getByRole("region", { name: voiceTitle, exact: true });
  await expect.element(voiceDetail).toBeVisible();
  await detailActions();
  const voicePane = voiceDetail.element();
  const voiceMore = voiceDetail.getByRole("button", { name: "More", exact: true });
  const moreButton = voiceMore.element();
  const voiceShare = page.getByRole("dialog", { name: "Share", exact: true });
  const openVoiceShare = async () => {
    await voiceMore.click();
    const actions = page.getByRole("menu", { name: "Note actions", exact: true });
    await actions.getByRole("menuitem", { name: "Share", exact: true }).click();
    await expect.element(voiceShare).toBeVisible();
    await expect.element(actions).not.toBeInTheDocument();
    await expect.element(voiceShare.getByRole("button", { name: "Close share", exact: true })).toBeEnabled();
  };
  await openVoiceShare();
  const shareOffer = read()?.offer;
  expect(shareOffer).toMatchObject({ layer: "notes-share", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "Close share" },
  ] });
  expect(JSON.stringify(shareOffer)).not.toMatch(/Design sync|Copy text|Email|Save file/i);
  const oldShare = shareOffer?.controls[0]?.id ?? "";
  await voiceShare.getByRole("button", { name: "Close share", exact: true }).click();
  await expect.element(voiceShare).not.toBeInTheDocument();
  await openVoiceShare();
  expect(host.alphaSuiteScreen?.perform(oldShare)).toBe("refused");
  await pressNamed("Close share");
  await expect.element(voiceShare).not.toBeInTheDocument();
  await expect.element(voiceMore).toBeEnabled();
  expect(voiceDetail.element()).toBe(voicePane);
  expect(voiceMore.element()).toBe(moreButton);
  expect(world.notes.playing).toBeUndefined();
  expect(mutations).toEqual([]);
  const play = voiceDetail.getByRole("button", { name: "Play recording", exact: true });
  await expect.element(play).toBeEnabled();
  const beforePlaying = offeredBack("notes-voice-note");
  const playHandle = () => read()?.offer?.controls.find(({ label }) => label === "Play recording")?.id ?? "";
  const stop = voiceDetail.getByRole("button", { name: "Stop recording playback", exact: true });
  const start = async (late?: () => void) => {
    const release = Promise.withResolvers<void>();
    world.notes.playGate = release.promise;
    const playId = playHandle();
    expect(playId).not.toBe("");
    try {
      expect(host.alphaSuiteScreen?.perform(playId)).toBe("pending");
      await expect.element(stop).toBeVisible();
      await expect.poll(() => world.notes.preparingPlayback).toBe(true);
      expect(world.notes.playing).toBeUndefined();
      late?.();
      expect(host.alphaSuiteScreen?.status(playId)).toBe("pending");
    } finally {
      delete world.notes.playGate;
      release.resolve();
    }
    await expect.poll(() => world.notes.playing).toEqual({ audioId, noteId, offsetMs: 0 });
    await expect.poll(() => host.alphaSuiteScreen?.status(playId)).toBe("applied");
  };
  await start();
  const retainedPlayback = world.notes.playing;
  await openVoiceShare();
  const playingShare = read()?.offer;
  expect(playingShare).toMatchObject({ layer: "notes-share", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "Close share" },
  ] });
  await pressNamed("Close share");
  await expect.element(voiceShare).not.toBeInTheDocument();
  await expect.element(stop).toBeEnabled();
  expect(voiceDetail.element()).toBe(voicePane);
  expect(voiceMore.element()).toBe(moreButton);
  expect(world.notes.playing).toBe(retainedPlayback);
  expect(mutations).toEqual([]);

  const late = world.notes.tellPlaybackStarted;
  expect(late).toBeDefined();
  expect(host.alphaSuiteScreen?.perform(beforePlaying)).toBe("refused");
  const stopOffer = () => read()?.offer;
  expect(stopOffer()).toMatchObject({ layer: "notes-voice-playback", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "Stop recording playback" },
  ] });
  expect(JSON.stringify(stopOffer())).not.toContain(voiceTitle);
  const stopHandle = () => stopOffer()?.controls[0]?.id ?? "";
  const player = stop.element();
  const earlierClip = stopHandle();
  await openVoiceShare();
  const earlierShare = read()?.offer?.controls[0]?.id ?? "";
  expect(earlierShare).not.toBe("");
  world.notes.endPlaying?.();
  await expect.poll(() => voicePane.querySelector('button[aria-label="Play recording"]:not([disabled])') !== null).toBe(true);
  expect(host.alphaSuiteScreen?.perform(earlierShare)).toBe("refused");
  await pressNamed("Close share");
  await expect.element(voiceShare).not.toBeInTheDocument();
  await expect.element(play).toBeEnabled();
  await start(late);
  await expect.element(stop).toBeEnabled();
  expect(stop.element()).toBe(player);
  expect(host.alphaSuiteScreen?.perform(earlierClip)).toBe("refused");
  expect(world.notes.playing?.noteId).toBe(noteId);

  await openVoiceShare();
  const closingDialog = voiceShare.element();
  const exitMotion = closingDialog.ownerDocument.createElement("style");
  exitMotion.textContent = `@keyframes held-share-exit { from { opacity: 1; } to { opacity: 0; } }
    [data-test-share-exit][data-state="closed"] { animation: held-share-exit 1s paused !important; }`;
  closingDialog.setAttribute("data-test-share-exit", "");
  closingDialog.ownerDocument.head.append(exitMotion);
  try {
    const closingShare = read()?.offer?.controls[0]?.id ?? "";
    expect(closingShare).not.toBe("");
    expect(host.alphaSuiteScreen?.perform(closingShare)).toBe("pending");
    expect(closingDialog.isConnected).toBe(true);
    world.notes.endPlaying?.();
    await expect.poll(() => voicePane.querySelector('button[aria-label="Play recording"]:not([disabled])') !== null).toBe(true);
    const [animation] = closingDialog.getAnimations();
    expect(animation).toBeDefined();
    animation?.finish();
    await expect.element(voiceShare).not.toBeInTheDocument();
    await expect.element(play).toBeEnabled();
    await expect.poll(() => host.alphaSuiteScreen?.status(closingShare)).toBe("applied");
  } finally {
    exitMotion.remove();
  }
  expect(voiceDetail.element()).toBe(voicePane);
  expect(voiceMore.element()).toBe(moreButton);
  expect(mutations).toEqual([]);
  await start();

  world.notes.haltRefused = true;
  const refusedStop = stopHandle();
  expect(refusedStop).not.toBe("");
  const failedStop = host.alphaSuiteScreen?.perform(refusedStop);
  await expect.poll(() => failedStop === "pending" ? host.alphaSuiteScreen?.status(refusedStop) : failedStop, { timeout: 6_000 }).toBe("uncertain");
  await expect.element(stop).toBeEnabled();
  expect(world.notes.playing?.noteId).toBe(noteId);
  delete world.notes.haltRefused;

  const release = Promise.withResolvers<void>();
  world.notes.haltGate = release.promise;
  const currentStop = stopHandle();
  expect(currentStop).not.toBe("");
  try {
    expect(host.alphaSuiteScreen?.perform(currentStop)).toBe("pending");
    await expect.element(stop).toBeDisabled();
    expect(world.notes.playing?.noteId).toBe(noteId);
    expect(host.alphaSuiteScreen?.status(currentStop)).toBe("pending");
  } finally {
    delete world.notes.haltGate;
    release.resolve();
  }
  await expect.poll(() => host.alphaSuiteScreen?.status(currentStop)).toBe("applied");
  await expect.element(play).toBeEnabled();
  expect(play.element()).toBe(player);
  await expect.poll(() => world.notes.playing).toBeUndefined();
  offeredBack("notes-voice-note");
  const previousVisitPlay = playHandle();
  await pressNamed("Back to notes");
  await expect.element(voiceDetail).not.toBeInTheDocument();
  await voice.click();
  await expect.element(play).toBeEnabled();
  expect(host.alphaSuiteScreen?.perform(previousVisitPlay)).toBe("refused");
  expect(world.notes.playing).toBeUndefined();
  await pressNamed("Back to notes");
  await expect.element(voiceDetail).not.toBeInTheDocument();
  expect(voice.element()).toBe(voiceRow);
  expect(voiceRow.closest('[data-alpha-subview="notes-list"]')).toBe(shelf);
  expect(read()?.offer?.layer).toBe("notes-list");
  expect(world.notes.playing).toBeUndefined();
  expect(openPage).not.toHaveBeenCalled();
  expect(mutations).toEqual([]);
  await page.getByRole("button", { name: `Open ${reviewClip.title}`, exact: true }).click();
  const generateTranscript = page.getByRole("button", { name: "Generate transcript", exact: true });
  await expect.element(generateTranscript).toBeEnabled();
  const retainedPane = page.getByRole("region", { name: reviewClip.title, exact: true }).element();
  const paneMore = page.getByRole("button", { name: "More", exact: true }).element();
  const revisionBefore = world.notes.revision;
  const cancelTranscription = page.getByRole("button", { name: "Cancel transcription", exact: true });
  const retryTranscript = page.getByRole("button", { name: "Try again", exact: true });
  const reviewTranscript = page.getByRole("button", { name: "Review transcript", exact: true });
  const findReviewControl = (label: string) => read()?.offer?.controls.find((control) => control.label === label);
  const originalGenerate = findReviewControl("Generate transcript");
  expect(originalGenerate).toMatchObject({ role: "button", id: expect.any(String) as unknown });
  await pressNamed("Generate transcript");
  await expect.element(cancelTranscription).toBeEnabled();
  await expect.poll(() => transcribedWindows).toEqual([0]);
  expect(read()?.offer).toMatchObject({ layer: "notes-voice-transcribing", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "Cancel transcription" },
  ] });
  expect(JSON.stringify(read())).not.toMatch(/private meeting|Private field recording|held-transcript/u);
  const oldTranscription = findReviewControl("Cancel transcription")?.id ?? "";
  await pressNamed("Cancel transcription");
  await expect.element(cancelTranscription).not.toBeInTheDocument();
  await expect.element(retryTranscript).toBeEnabled();
  expect(retryTranscript.element().closest("section")).toBe(retainedPane);
  expect(read()?.offer?.layer).toBe("notes-voice-note");
  stoppedTranscription.resolve("An old private result stayed cancelled.");
  await pressNamed("Try again");
  await expect.element(cancelTranscription).toBeEnabled();
  await expect.poll(() => transcribedWindows).toEqual([0, 0]);
  expect(host.alphaSuiteScreen?.perform(oldTranscription)).toBe("refused");
  await expect.element(reviewTranscript).not.toBeInTheDocument();
  const playReviewClip = page.getByRole("button", { name: "Play recording", exact: true });
  const stopReviewClip = page.getByRole("button", { name: "Stop recording playback", exact: true });
  await playReviewClip.click();
  await expect.poll(() => world.notes.playing).toEqual({ audioId: reviewClip.audioId, noteId: reviewClip.noteId, offsetMs: 0 });
  const playingDuringRecognition = world.notes.playing;
  expect(read()?.offer).toMatchObject({ layer: "notes-voice-transcribing", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "Cancel transcription" },
  ] });
  await pressNamed("Cancel transcription");
  await expect.element(retryTranscript).toBeEnabled();
  await expect.element(stopReviewClip).toBeEnabled();
  expect(world.notes.playing).toBe(playingDuringRecognition);
  playingTranscription.resolve("A cancelled result during playback stayed private.");
  await retryTranscript.click();
  await expect.element(cancelTranscription).toBeEnabled();
  await expect.poll(() => transcribedWindows).toEqual([0, 0, 0]);
  const beforeFinish = findReviewControl("Cancel transcription")?.id ?? "";
  expect(beforeFinish).not.toBe("");
  world.notes.endPlaying?.();
  await expect.element(playReviewClip).toBeEnabled();
  expect(host.alphaSuiteScreen?.perform(beforeFinish)).toBe("refused");
  await pressNamed("Cancel transcription");
  await expect.element(retryTranscript).toBeEnabled();
  expect(world.notes.playing).toBeUndefined();
  expect(playReviewClip.element().closest("section")).toBe(retainedPane);
  finishingTranscription.resolve("A cancelled result after playback stayed private.");
  await retryTranscript.click();
  await expect.element(cancelTranscription).toBeEnabled();
  await expect.poll(() => transcribedWindows).toEqual([0, 0, 0, 0]);
  await playReviewClip.click();
  await expect.poll(() => world.notes.playing).toEqual({ audioId: reviewClip.audioId, noteId: reviewClip.noteId, offsetMs: 0 });
  const renderAfterFinish = retainedPane.ownerDocument.createElement("style");
  renderAfterFinish.textContent = '[data-test-cancel-readback][data-alpha-suite-layer="notes-voice-playback"] { display: none !important; }';
  retainedPane.setAttribute("data-test-cancel-readback", "");
  retainedPane.ownerDocument.head.append(renderAfterFinish);
  try {
    const cancellation = findReviewControl("Cancel transcription")?.id ?? "";
    expect(host.alphaSuiteScreen?.perform(cancellation)).toBe("pending");
    world.notes.endPlaying?.();
    await expect.poll(() => host.alphaSuiteScreen?.status(cancellation)).toBe("applied");
  } finally {
    renderAfterFinish.remove();
    retainedPane.removeAttribute("data-test-cancel-readback");
  }
  await expect.element(playReviewClip).toBeEnabled();
  await expect.element(retryTranscript).toBeEnabled();
  pendingReadbackTranscription.resolve("A cancelled result during playback completion stayed private.");
  await retryTranscript.click();
  await expect.element(cancelTranscription).toBeEnabled();
  await expect.poll(() => transcribedWindows).toEqual([0, 0, 0, 0, 0]);
  await expect.element(reviewTranscript).not.toBeInTheDocument();
  retryTranscription.resolve(transcriptWords);
  await expect.element(reviewTranscript).toBeEnabled();
  const priorOpen = findReviewControl("Review transcript");
  expect(priorOpen).toMatchObject({ role: "button", id: expect.any(String) as unknown });
  const transcriptDialog = page.getByRole("dialog", { name: "Review transcript", exact: true });
  const cancelReview = transcriptDialog.getByRole("button", { name: "Cancel", exact: true });
  await reviewTranscript.click();
  await expect.element(transcriptDialog.getByText(transcriptWords)).toBeVisible();
  const priorDialog = transcriptDialog.element();
  expect(host.alphaSuiteScreen?.perform(priorOpen?.id ?? "")).toBe("refused");
  const priorCancel = findReviewControl("Cancel");
  expect(priorCancel).toMatchObject({ role: "button", id: expect.any(String) as unknown });
  await cancelReview.click();
  await expect.element(transcriptDialog).not.toBeInTheDocument();
  await expect.element(reviewTranscript).toBeEnabled();
  await pressNamed("Review transcript");
  await expect.element(transcriptDialog.getByText(transcriptWords)).toBeVisible();
  expect(transcriptDialog.element()).not.toBe(priorDialog);
  await expect.element(transcriptDialog.getByRole("button", { name: "Add to note", exact: true })).toBeEnabled();
  expect(host.alphaSuiteScreen?.perform(priorCancel?.id ?? "")).toBe("refused");
  expect(read()?.offer).toMatchObject({ layer: "notes-voice-transcript-review", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "Cancel" },
  ] });
  const actualReview = seeScreen(document);
  expect(JSON.stringify(actualReview && describeScreen(actualReview, "notes", 1))).not.toContain(transcriptWords);
  expect(JSON.stringify(read())).not.toMatch(/private meeting|Private field recording|Add to note|held-transcript/u);
  await pressNamed("Cancel");
  await expect.element(transcriptDialog).not.toBeInTheDocument();
  await expect.element(reviewTranscript).toBeEnabled();
  expect(page.getByRole("region", { name: reviewClip.title, exact: true }).element()).toBe(retainedPane);
  expect(page.getByRole("button", { name: "More", exact: true }).element()).toBe(paneMore);
  expect(read()?.offer?.layer).toBe("notes-voice-note");
  await pressNamed("Review transcript");
  await expect.element(transcriptDialog.getByText(transcriptWords)).toBeVisible();
  await pressNamed("Cancel");
  await pressNamed("Play recording");
  await expect.element(page.getByRole("button", { name: "Stop recording playback", exact: true })).toBeEnabled();
  await expect.element(reviewTranscript).toBeEnabled();
  expect(world.notes.playing).toEqual({ audioId: reviewClip.audioId, noteId: reviewClip.noteId, offsetMs: 0 });
  expect(read()?.offer).toMatchObject({ layer: "notes-voice-playback", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "Stop recording playback" },
    { id: expect.any(String) as unknown, role: "button", label: "Review transcript" },
  ] });
  const playingReview = world.notes.playing;
  await pressNamed("Review transcript");
  await expect.element(transcriptDialog.getByText(transcriptWords)).toBeVisible();
  await pressNamed("Cancel");
  await expect.element(page.getByRole("button", { name: "Stop recording playback", exact: true })).toBeEnabled();
  expect(world.notes.playing).toBe(playingReview);
  await pressNamed("Review transcript");
  const activeCancel = findReviewControl("Cancel")?.id ?? "";
  expect(activeCancel).not.toBe("");
  world.notes.endPlaying?.();
  await expect.element(cancelReview).toHaveAttribute("data-alpha-suite-control", "notes-voice-note");
  expect(host.alphaSuiteScreen?.perform(activeCancel)).toBe("refused");
  await pressNamed("Cancel");
  await expect.element(page.getByRole("button", { name: "Play recording", exact: true })).toBeEnabled();
  await expect.element(reviewTranscript).toBeEnabled();
  await pressNamed("Review transcript");
  await expect.element(transcriptDialog.getByText(transcriptWords)).toBeVisible();
  await pressNamed("Cancel");
  await pressNamed("Play recording");
  await pressNamed("Review transcript");
  const closingTranscript = transcriptDialog.element();
  const exitTranscript = closingTranscript.ownerDocument.createElement("style");
  exitTranscript.textContent = `@keyframes held-transcript-exit { from { opacity: 1; } to { opacity: 0; } }
    [data-test-transcript-exit][data-state="closed"] { animation: held-transcript-exit 1s paused !important; }`;
  closingTranscript.setAttribute("data-test-transcript-exit", "");
  closingTranscript.ownerDocument.head.append(exitTranscript);
  try {
    const exactCancel = findReviewControl("Cancel")?.id ?? "";
    expect(host.alphaSuiteScreen?.perform(exactCancel)).toBe("pending");
    expect(closingTranscript.isConnected).toBe(true);
    world.notes.endPlaying?.();
    await expect.poll(() => retainedPane.querySelector('button[aria-label="Play recording"]:not([disabled])') !== null).toBe(true);
    const [animation] = closingTranscript.getAnimations();
    expect(animation).toBeDefined();
    animation?.finish();
    await expect.poll(() => host.alphaSuiteScreen?.status(exactCancel)).toBe("applied");
  } finally {
    exitTranscript.remove();
  }
  await expect.element(transcriptDialog).not.toBeInTheDocument();
  await expect.element(reviewTranscript).toBeEnabled();
  expect(page.getByRole("region", { name: reviewClip.title, exact: true }).element()).toBe(retainedPane);
  await back.click();
  await page.getByRole("button", { name: `Open ${reviewClip.title}`, exact: true }).click();
  await expect.element(generateTranscript).toBeEnabled();
  expect(host.alphaSuiteScreen?.perform(originalGenerate?.id ?? "")).toBe("refused");
  await generateTranscript.click();
  await expect.element(page.getByText("Transcription failed", { exact: true })).toBeVisible();
  expect(transcribedWindows).toEqual([0, 0, 0, 0, 0, 0]);
  await pressNamed("Try again");
  await expect.element(reviewTranscript).toBeEnabled();
  expect(JSON.stringify(read())).not.toMatch(/private meeting|Private field recording|held-transcript/u);
  expect({ revision: world.notes.revision, mutations, transcribedWindows, playing: world.notes.playing, copied: world.settings.copied })
    .toEqual({ revision: revisionBefore, mutations: [], transcribedWindows: [0, 0, 0, 0, 0, 0, 0], playing: undefined, copied: [] });
  await close();
});

it('Launcher Recently deleted (spec/app/notes/trash.md, "Story: Leave Recently deleted")', async () => {
  const title = "Private Launcher deleted memo";
  const body = "Private Launcher deleted body";
  let entry: NotesScene["notes"]["trash"][number] | undefined;
  const session = await openLauncherNotes("failed-launcher-trash", { type: "screen_press", label: "Recently deleted" }, {
    now: Date.UTC(2026, 0, 5, 12),
    prepare: (prepared) => {
      entry = { note: note("launcher-deleted", title, body, prepared.now - 120_000), deletedAt: new Date(prepared.now - 60_000).toISOString() };
      prepared.notes.trash.push(entry);
    },
  });
  const { world, review, alpha, close } = session;
  const revision = world.notes.revision;
  const options = page.getByRole("button", { name: "Notes options", exact: true });
  await expect.element(options).toBeEnabled();
  const original = options.element();
  const item = page.getByRole("menuitem", { name: "Recently deleted", exact: true });
  const ask = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const askToPress = (label: "Back to notes" | "Cancel", id: string, dock: typeof ask) =>
    sendScreenPress(session, dock, label, id, "Checking the Recently deleted view.");
  const trash = page.getByRole("region", { name: "Recently deleted", exact: true });
  const back = trash.getByRole("button", { name: "Back to notes", exact: true });
  await options.click();
  await expect.element(item).toBeEnabled();
  expect(page.getByRole("menu", { name: "Notes options", exact: true }).element().querySelector("[data-alpha-menu-dock], [data-alpha-assistant-in-layer]")).toBeNull();
  world.notes.failing = true;
  await item.click();
  await expect.element(trash.getByText("Trash unavailable", { exact: true })).toBeVisible();
  await expect.element(back).toBeEnabled();
  await askToPress("Back to notes", "leave-failed-launcher-trash", ask);
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "leave-failed-launcher-trash", outcome: "applied" }));
  const minimize = ask.getByRole("button", { name: "Minimize chat", exact: true });
  if (minimize.query() !== null) await minimize.click();
  expect(options.element()).toBe(original);
  world.notes.failing = false;
  await options.click();
  await expect.element(item).toBeEnabled();
  await item.click();
  const row = trash.getByRole("button", { name: title, exact: true });
  await expect.element(row).toBeVisible();
  const retained = trash.element();
  if (minimize.query() !== null) await minimize.click();
  await trash.getByRole("button", { name: "Empty Recently deleted", exact: true }).click();
  const confirmation = page.getByRole("dialog", { name: "Delete all?", exact: true });
  await expect.element(confirmation.getByRole("button", { name: "Cancel", exact: true })).toBeEnabled();
  expect(seeScreen(document)?.controls.map(({ control }) => ({ role: control.role, label: control.label })))
    .toEqual([{ role: "button", label: "Cancel" }]);
  const confirmationAsk = confirmation.getByRole("region", { name: "Ask Alpha", exact: true });
  await askToPress("Cancel", "cancel-empty-launcher-trash", confirmationAsk);
  expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "notes", layer: "Delete all?", controls: [{ role: "button", label: "Cancel" }] } });
  expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toMatch(/Private|"label":"Delete all"/u);
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "cancel-empty-launcher-trash", outcome: "applied" }));
  await expect.element(confirmation).not.toBeInTheDocument();
  await expect.element(row).toBeVisible();
  expect(trash.element()).toBe(retained);
  await askToPress("Back to notes", "leave-launcher-trash", ask);
  expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "notes", controls: [{ role: "button", label: "Back to notes" }] } });
  expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toMatch(/Private|Empty Recently deleted|Recover|Delete now/u);
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "leave-launcher-trash", outcome: "applied" }));
  await expect.element(trash).not.toBeInTheDocument();
  expect(options.element()).toBe(original);
  expect({ trash: world.notes.trash, revision: world.notes.revision }).toEqual({ trash: [entry], revision });
  await close();
});

it('Opens and returns from Recently deleted with Ask Alpha (spec/app/notes/trash.md, "Story: Leave Recently deleted")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true, now: Date.UTC(2026, 0, 5, 12) };
  const title = "Private recently deleted memo";
  const body = "Private deleted words";
  const entry = { note: note("deleted-1", title, body, world.now - 120_000), deletedAt: new Date(world.now - 60_000).toISOString() };
  world.notes.trash.push(entry);
  const { close, mutations } = await openNotesAppTrackingMutations(world);
  const { options, original } = await openNotesOptionsMenu();
  const openTrash = page.getByRole("menuitem", { name: "Recently deleted", exact: true });
  await expect.element(openTrash).toBeEnabled();
  expect(read()?.offer?.controls.find(({ label }) => label === "Recently deleted")).toMatchObject({ role: "button", id: expect.any(String) as unknown });
  await pressNamed("Recently deleted");

  const row = page.getByRole("button", { name: title, exact: true });
  await expect.element(row).toBeVisible();
  const bin = read()?.offer;
  expect(bin).toMatchObject({ layer: "notes-trash", controls: [{ id: expect.any(String) as unknown, role: "button", label: "Back to notes" }] });
  expect(JSON.stringify(bin)).not.toMatch(/Private|Recover|Erase|Empty/u);
  const empty = page.getByRole("button", { name: "Empty Recently deleted", exact: true });
  await empty.click();
  const confirmation = page.getByRole("dialog", { name: "Delete all?", exact: true });
  await expect.element(confirmation.getByRole("button", { name: "Cancel", exact: true })).toBeEnabled();
  const review = read()?.offer;
  expect(review).toMatchObject({ layer: "notes-trash-empty-review", controls: [{ role: "button", label: "Cancel", id: expect.any(String) as unknown }] });
  expect(JSON.stringify(review)).not.toMatch(/Private|Delete all/u);
  const retiredCancel = review?.controls[0]?.id ?? "";
  await userEvent.keyboard("{Escape}");
  await expect.element(confirmation).not.toBeInTheDocument();
  await empty.click();
  await expect.element(confirmation).toBeVisible();
  expect(host.alphaSuiteScreen?.perform(retiredCancel)).toBe("refused");
  await pressNamed("Cancel");
  await expect.element(confirmation).not.toBeInTheDocument();
  await expect.element(row).toBeVisible();
  const oldBack = bin?.controls[0]?.id ?? "";
  await row.click();
  const entrySheet = page.getByRole("dialog", { name: `Recover “${title}”?` });
  await expect.element(entrySheet).toBeVisible();
  expect(host.alphaSuiteScreen?.perform(oldBack)).toBe("refused");
  expect(read()?.offer).toBeUndefined();
  await userEvent.keyboard("{Escape}");
  await expect.element(entrySheet).not.toBeInTheDocument();
  await expect.element(row).toBeVisible();
  await pressNamed("Back to notes");
  await expect.element(row).not.toBeInTheDocument();
  expect(options.element()).toBe(original);
  expect(read()?.offer?.layer).toBe("notes-list");
  expect(world.notes.trash).toEqual([entry]);
  expect(mutations).toEqual([]);
  await close();
});

// spec/app/notes/actions.md, "The owner opens the menu over the note the editor shows saved, with nothing else of Notes over it"; spec/app/notes/actions.md, "Story: Share a note"
it('Works the Notes editor (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const sourceTitle = "Private trip preparation";
  const firstItem = "Pack charger";
  const secondItem = "Confirm the gate";
  const longItem = "A very long packing item ".repeat(25);
  const sourceBody = `${firstItem}\n\n${secondItem}\n${longItem}`;
  const oversizedTitle = "Private oversized preparation";
  const oversizedBody = Array.from({ length: 10 }, (_, index) => `${index} ${longItem}`).join("\n");
  world.notes.notes.unshift(note("reviewed-checklist-source", sourceTitle, sourceBody, world.now));
  world.notes.notes.unshift(note("oversized-checklist-source", oversizedTitle, oversizedBody, world.now));
  const originalCount = world.notes.notes.length;
  const stored = world.notes.notes;
  world.notes.notes = [];
  const { alpha, close } = await openOver(fakeWorld(world), only("view:Notes", "notice"), { world, surface: { mode: "app", view: "Notes" } });
  const offered = (label: string) => read()?.offer?.controls.find((one) => one.label === label);
  const press = async (id: string, reviewed?: true) => {
    const outcome = host.alphaSuiteScreen?.perform(id, undefined, reviewed);
    await expect.poll(() => outcome === "pending" ? host.alphaSuiteScreen?.status(id) : outcome).toBe("applied");
  };
  // spec/app/notes/index.md, "Opening Notes, or trying again, reads the owner's notes"
  const newNote = page.getByRole("button", { name: "New note", exact: true });
  await expect.element(newNote).toBeEnabled();
  const refreshedEmpty = async () => {
    const id = offered("New note")?.id ?? "";
    expect(id).not.toBe("");
    const held = Promise.withResolvers<void>();
    world.notes.stateGate = held.promise;
    try {
      await later(alpha, 31_000);
      await expect.element(newNote).toBeDisabled();
    } finally {
      delete world.notes.stateGate;
      held.resolve();
    }
    await expect.element(newNote).toBeEnabled();
    return id;
  };
  world.notes.revision += 1;
  expect(host.alphaSuiteScreen?.perform(await refreshedEmpty())).toBe("refused");
  const mounted = newNote.element();
  const unchanged = await refreshedEmpty();
  expect(newNote.element()).toBe(mounted);
  await press(unchanged);
  await expect.element(page.getByRole("textbox", { name: "Title", exact: true })).toHaveValue("");
  await press(offered("Back to notes")?.id ?? "", true);
  await expect.element(newNote).toBeEnabled();
  expect(world.notes.notes).toEqual([]);
  world.notes.notes = stored;
  world.notes.revision += 1;
  await later(alpha, 31_000);
  await expect.element(page.getByRole("button", { name: `Open ${sourceTitle}`, exact: true })).toBeVisible();
  await expect.element(newNote).toBeVisible();
  const create = offered("New note");
  expect(create).toMatchObject({ role: "button", id: expect.any(String) as unknown });
  await press(create?.id ?? "");
  const title = page.getByRole("textbox", { name: "Title", exact: true });
  const bodyText = page.getByRole("textbox", { name: "Note", exact: true });
  await expect.element(title).toBeVisible();
  await expect.element(bodyText).toBeVisible();
  const pristine = read()?.offer;
  expect(pristine).toMatchObject({ layer: "notes-editor", controls: [
    { role: "button", label: "Back to notes", consequence: "destructive", id: expect.any(String) as unknown },
    { role: "button", label: "More", id: expect.any(String) as unknown },
    { role: "field", label: "Title", consequence: "outward", id: expect.any(String) as unknown },
    { role: "field", label: "Note", consequence: "outward", id: expect.any(String) as unknown },
  ] });
  const priorTitle = pristine?.controls.find(({ label }) => label === "Title")?.id ?? "";
  await press(pristine?.controls.find(({ label }) => label === "More")?.id ?? "");
  await expect.poll(read).toMatchObject({ offer: { layer: "notes-editor-actions", controls: [] } });
  expect(world.notes.notes).toHaveLength(originalCount);
  expect(host.alphaSuiteScreen?.perform(priorTitle, "No longer in front", true)).toBe("refused");
  await userEvent.keyboard("{Escape}");
  await expect.poll(() => offered("Title")?.id).toBeDefined();
  await expect.element(title).toHaveValue("");
  for (const character of ["\n", "\t"]) {
    const target = offered("Title")?.id ?? "";
    expect(host.alphaSuiteScreen?.perform(target, `First${character}second`, true)).toBe("refused");
  }
  const beforeTyping = read()?.offer;
  const titleId = beforeTyping?.controls.find(({ label }) => label === "Title")?.id ?? "";
  const priorMore = beforeTyping?.controls.find(({ label }) => label === "More")?.id;
  expect(priorMore).toBeDefined();
  expect(host.alphaSuiteScreen?.perform(titleId, "Unapproved name")).toBe("refused");
  await expect.element(title).toHaveValue("");
  expect(world.notes.notes).toHaveLength(originalCount);
  expect(host.alphaSuiteScreen?.perform(titleId, "Screen draft title", true)).toBe("applied");
  await expect.element(title).toHaveValue("Screen draft title");
  expect(host.alphaSuiteScreen?.perform(priorMore ?? "")).toBe("refused");
  expect(host.alphaSuiteScreen?.perform(titleId, "Replay", true)).toBe("refused");
  const bodyId = offered("Note")?.id ?? "";
  const body = "Private draft words\n\tKept through the existing Notes autosave";
  expect(host.alphaSuiteScreen?.perform(bodyId, body)).toBe("refused");
  expect(host.alphaSuiteScreen?.perform(bodyId, body, true)).toBe("applied");
  await expect.element(bodyText).toHaveValue(body);
  expect(JSON.stringify(read())).not.toMatch(/Screen draft title|Private draft words|Enclave launch/u);
  await later(alpha, 1_000);
  await expect.poll(() => world.notes.notes.filter((row) => row.title === "Screen draft title").map(({ body }) => body)).toEqual([`\n${body}`]);
  const unreviewed = offered("Back to notes")?.id ?? "";
  expect(unreviewed).not.toBe("");
  expect(host.alphaSuiteScreen?.perform(unreviewed)).toBe("refused");
  await expect.element(bodyText).toBeVisible();
  const returnId = offered("Back to notes")?.id ?? "";
  await press(returnId, true);
  await expect.element(bodyText).not.toBeInTheDocument();
  expect(read()?.offer?.layer).toBe("notes-list");
  expect(host.alphaSuiteScreen?.perform(returnId, undefined, true)).toBe("refused");
  expect(world.notes.notes).toHaveLength(originalCount + 1);
  await openListedNote("Screen draft title");
  await expect.element(bodyText).toHaveValue(body);
  expect(JSON.stringify(read())).not.toMatch(/Screen draft title|Private draft words/u);
  const more = page.getByRole("button", { name: "More", exact: true });
  const actions = page.getByRole("menu", { name: "Note actions", exact: true });
  await expect.element(more).toBeVisible();
  const savedMore = offered("More");
  expect(savedMore).toMatchObject({ role: "button", label: "More", id: expect.any(String) as unknown });
  const trigger = more.element();
  const editor = trigger.closest('[data-alpha-subview="notes-editor"]');
  const bodyField = bodyText.element();
  const saved = world.notes.notes.find((row) => row.title === "Screen draft title");
  const revision = world.notes.revision;
  await more.click();
  await expect.element(actions).toBeVisible();
  const staleOpen = offered("Share note")?.id ?? "";
  expect(staleOpen).not.toBe("");
  await userEvent.keyboard("{Escape}");
  await expect.element(actions).not.toBeInTheDocument();
  expect(host.alphaSuiteScreen?.perform(savedMore?.id ?? "")).toBe("refused");

  const freshMore = offered("More");
  expect(freshMore?.id).toBeDefined();
  await press(freshMore?.id ?? "");
  const shareNote = await expectEditorActionsMenu(actions, trigger);
  await expect.element(page.getByRole("menuitem", { name: "Delete", exact: true })).toBeVisible();
  const actionsMenu = actions.element();
  const previewItem = shareNote.element();
  expect(host.alphaSuiteScreen?.perform(staleOpen)).toBe("refused");
  const share = page.getByRole("dialog", { name: "Share", exact: true });
  const closeShare = share.getByRole("button", { name: "Close share", exact: true });
  await shareNote.click();
  await expect.element(closeShare).toBeEnabled();
  await closeShare.click();
  await expect.element(share).not.toBeInTheDocument();
  await expect.element(actions).toBeVisible();
  expect(actions.element()).toBe(actionsMenu);

  await pressNamed("Share note");
  await expect.element(closeShare).toBeEnabled();
  const oldShare = share.element();
  await expect.element(share.getByRole("button", { name: "Copy text", exact: true })).toBeVisible();
  expect(read()).toEqual({ offer: expect.objectContaining({ layer: "notes-share", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "Close share" },
  ] }) as unknown });
  const staleClose = offered("Close share")?.id ?? "";
  expect(staleClose).not.toBe("");
  await closeShare.click();
  await expect.element(actions).toBeVisible();
  await pressNamed("Share note");
  await expect.element(closeShare).toBeVisible();
  expect(share.element()).not.toBe(oldShare);
  expect(host.alphaSuiteScreen?.perform(staleClose)).toBe("refused");
  await pressNamed("Close share");
  await expect.element(share).not.toBeInTheDocument();
  await expect.element(actions).toBeVisible();
  expect(actions.element()).toBe(actionsMenu);
  expect(shareNote.element()).toBe(previewItem);
  expect(read()).toEqual({ offer: expect.objectContaining({ layer: "notes-editor-actions", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "Share note" },
  ] }) as unknown });
  expect([world.settings.shared, world.settings.copied, world.notes.saved]).toEqual([[], [], []]);
  await userEvent.keyboard("{Escape}");
  await expect.element(actions).not.toBeInTheDocument();
  expect(bodyField).toBe(bodyText.element());
  expect(more.element()).toBe(trigger);
  expect(trigger.closest('[data-alpha-subview="notes-editor"]')).toBe(editor);
  await expect.element(bodyText).toHaveValue(body);
  expect([world.notes.revision, world.notes.notes.find((row) => row.title === "Screen draft title")]).toEqual([revision, saved]);
  const done = page.getByRole("button", { name: "Done", exact: true });
  const savedRow = page.getByRole("button", { name: "Open Screen draft title", exact: true });
  await expect.element(done).toBeEnabled();
  const earlierDone = offered("Done");
  expect(earlierDone).toMatchObject({ id: expect.any(String) as unknown, role: "button", consequence: "destructive" });
  await done.click();
  await expect.element(savedRow).toBeVisible();
  await savedRow.click();
  await expect.element(bodyText).toHaveValue(body);
  expect(host.alphaSuiteScreen?.perform(earlierDone?.id ?? "", undefined, true)).toBe("refused");
  const reviewedDone = offered("Done")?.id ?? "";
  expect(reviewedDone).not.toBe("");
  expect(host.alphaSuiteScreen?.perform(reviewedDone)).toBe("refused");
  await press(reviewedDone, true);
  await expect.element(done).not.toBeInTheDocument();
  await expect.element(savedRow).toBeVisible();
  expect(read()?.offer?.layer).toBe("notes-list");
  expect([world.notes.revision, world.notes.notes.find((row) => row.title === "Screen draft title")]).toEqual([revision, saved]);
  const sourceRow = page.getByRole("button", { name: `Open ${sourceTitle}`, exact: true });
  await sourceRow.click();
  const turnIntoChecklist = page.getByRole("button", { name: "Turn into checklist", exact: true });
  await expect.element(turnIntoChecklist).toBeEnabled();
  await expect.element(bodyText).toHaveValue(sourceBody);
  const button = turnIntoChecklist.element();
  const sourceEditor = button.closest('[data-alpha-subview="notes-editor"]');
  const expectedItems = [firstItem, secondItem, longItem.slice(0, 500)];
  const sourceSaved = () => world.notes.notes.find((row) => row.id === "reviewed-checklist-source");
  const prepareFormat = async () => {
    const offer = read();
    const control = offer?.offer?.controls.find(({ label }) => label === "Turn into checklist");
    expect(control).toEqual({ role: "button", label: "Turn into checklist", consequence: "outward" });
    const reviewId = offer?.reviewOffer?.controls.find(({ label }) => label === "Turn into checklist")?.id ?? "";
    expect(reviewId).not.toBe("");
    expect(JSON.stringify(offer)).not.toMatch(/Private trip preparation|Pack charger|Confirm the gate|very long packing item/u);
    expect(host.alphaSuiteScreen?.perform(reviewId, undefined, true)).toBe("refused");
    expect(host.alphaSuiteScreen?.prepare(reviewId)).toBe("pending");
    await expect.poll(() => host.alphaSuiteScreen?.reviewStatus(reviewId)).toMatchObject({
      status: "prepared", reviewTitle: "Turn note into checklist", reviewNonce: expect.any(String) as unknown,
    });
    return host.alphaSuiteScreen?.reviewStatus(reviewId);
  };
  const staleFormat = await prepareFormat();
  const request = { type: "screen_press", label: "Turn into checklist" } as const;
  const shown = screenShown("notes", 1, false, true, false);
  expect(shown?.description.controls).toContainEqual(expect.objectContaining({ label: request.label }));
  expect(screenRunNow(request, true, screenVisit(shown, "Press Turn into checklist"))).toBe("ControlNotRun");
  const exactDetail = `Each nonblank line becomes an unchecked item. Lines over 500 characters are shortened. This can save the note automatically.\n${expectedItems.map((item, index) => `${index + 1}. ${item}`).join("\n")}`;
  expect(staleFormat).toMatchObject({ reviewDetail: exactDetail });
  expect(JSON.stringify(shown?.description)).not.toMatch(/Private trip preparation|Pack charger|Confirm the gate|very long packing item/u);
  await expect.element(bodyText).toHaveValue(sourceBody);
  expect(sourceSaved()?.format?.kind).toBeUndefined();
  await more.click();
  await expect.element(actions).toBeVisible();
  expect(host.alphaSuiteScreen?.commit(typeof staleFormat === "object" ? staleFormat.reviewNonce : "")).toBe("refused");
  await userEvent.keyboard("{Escape}");
  await expect.element(actions).not.toBeInTheDocument();
  const approvedFormat = await prepareFormat();
  const nonce = typeof approvedFormat === "object" ? approvedFormat.reviewNonce : "";
  const savedBeforeFormat = world.notes.revision;
  const formatGate = Promise.withResolvers<void>();
  world.notes.interactGate = formatGate.promise;
  const items = page.getByRole("textbox", { name: "Item", exact: true });
  try {
    expect(host.alphaSuiteScreen?.commit(nonce)).toBe("pending");
    await expect.poll(() => host.alphaSuiteScreen?.status(nonce)).toBe("applied");
    await expect.element(bodyText).not.toBeInTheDocument();
    expect(page.getByRole("button", { name: "Turn into text", exact: true }).element()).toBe(button);
    expect(button.closest('[data-alpha-subview="notes-editor"]')).toBe(sourceEditor);
    await expect.element(title).toHaveValue(sourceTitle);
    for (const [index, item] of expectedItems.entries()) {
      await expect.element(items.nth(index)).toHaveValue(item);
      await expect.element(page.getByRole("checkbox").nth(index)).toHaveAttribute("aria-checked", "false");
    }
    const converting = read();
    expect(converting?.offer).toMatchObject({ layer: "notes-checklist-draft", controls: [] });
    expect(JSON.stringify(converting)).not.toMatch(/Private trip preparation|Pack charger|Confirm the gate|very long packing item/u);
    expect(host.alphaSuiteScreen?.commit(nonce)).toBe("refused");
    await later(alpha, 1_000);
    expect([world.notes.revision, sourceSaved()?.format?.kind]).toEqual([savedBeforeFormat, undefined]);
  } finally {
    delete world.notes.interactGate;
    formatGate.resolve();
  }
  await expect.poll(() => sourceSaved()?.format?.data.items).toEqual(expectedItems.map((t) => ({ t, done: false })));
  expect(world.notes.revision).toBe(savedBeforeFormat + 1);
  await done.click();
  await expect.element(sourceRow).toBeVisible();
  await sourceRow.click();
  await expect.element(items.nth(2)).toHaveValue(expectedItems[2] ?? "");
  await done.click();
  await page.getByRole("button", { name: `Open ${oversizedTitle}`, exact: true }).click();
  await expect.element(turnIntoChecklist).toBeEnabled();
  await expect.element(bodyText).toHaveValue(oversizedBody);
  expect(read()?.reviewOffer).toBeUndefined();
  expect(offered("Turn into checklist")).toBeUndefined();
  const oversizedVisit = screenVisit(screenShown("notes", 2, false, true, false), "Press Turn into checklist");
  expect(screenRunNow(request, true, oversizedVisit)).toBe("ControlNotRun");
  await turnIntoChecklist.click();
  await expect.element(bodyText).not.toBeInTheDocument();
  await expect.element(items.nth(9)).toHaveValue(`9 ${longItem}`.slice(0, 500));
  await close();
});

it('Leaves a conflicting or deleted note with its owner (spec/app/notes/editor.md, "Story: Write a note"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const { alpha, close } = await openNotesAppTrackingMutations(world);
  const button = (name: string) => page.getByRole("button", { name, exact: true });
  const body = page.getByRole("textbox", { name: "Note", exact: true });
  await button("Open Enclave launch").click();
  await expect.element(body).toBeVisible();
  for (const [layer, choice] of [["notes-draft-conflict", "Use saved note"], ["notes-draft-deleted", "Keep as a new note"]] as const) {
    const prior = read()?.offer?.controls.find(({ label }) => label === "Note")?.id ?? "";
    expect(prior).not.toBe("");
    world.notes.notes = layer === "notes-draft-conflict"
      ? world.notes.notes.map((entry) => entry.id === "enclave" ? { ...entry, body: "\nSaved privately" } : entry)
      : world.notes.notes.filter((entry) => entry.id !== "enclave");
    world.notes.revision += 1;
    await body.fill("Private unsaved change");
    await later(alpha, 1_000);
    await expect.element(button(choice)).toBeEnabled();
    expect(host.alphaSuiteScreen?.perform(prior, "Stale replacement", true)).toBe("refused");
    const warning = read();
    expect(warning).toEqual({ offer: expect.objectContaining({ view: "notes", layer, controls: [] }) as unknown });
    const shown = screenShown("notes", 1, false, true, false);
    expect(shown?.description).toMatchObject({ text: layer === "notes-draft-conflict" ? "Note changed" : "Note deleted", controls: [] });
    expect(screenRunNow({ type: "screen_press", label: choice }, true, screenVisit(shown, "Press " + choice))).toBe("ControlNotRun");
    expect(JSON.stringify(warning)).not.toMatch(/private|Enclave|Keep mine|Use saved note/iu);
    await button("More").click();
    await expect.poll(read).toEqual({ offer: expect.objectContaining({ view: "notes", layer: "notes-editor-actions", controls: [] }) as unknown });
    expect(host.alphaSuiteScreen?.perform(prior, "Stale replacement", true)).toBe("refused");
    await userEvent.keyboard("{Escape}");
    await expect.poll(read).toMatchObject({ offer: { layer, controls: [] } });
    await expect.element(body).toHaveValue("Private unsaved change");
    if (layer === "notes-draft-conflict") {
      await button(choice).click();
      await expect.element(body).toHaveValue("Saved privately");
    }
  }
  await close();
});

it('Types a pending item in a saved checklist (spec/app/notes/editor.md, "Story: Write a note")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const savedChecklist = () => world.notes.notes.find(({ id }) => id === "groceries");
  const original = structuredClone(savedChecklist());
  const initialItems = Array.isArray(original?.format?.data.items) ? original.format.data.items : [];
  const revision = world.notes.revision;
  const { agent } = services(world);
  let editsSent = 0;
  const { alpha, close } = await openOver(fakeWorld(world, { agent: (request) => {
    if (request.method === "POST" && new URL(request.url).pathname === "/api/notes/interact") editsSent += 1;
    return agent(request);
  } }), only("view:Notes", "notice"), { world, surface: { mode: "app", view: "Notes" } });
  const opener = page.getByRole("button", { name: "Open Groceries", exact: true });
  await expect.element(opener).toBeVisible();
  expect(positionOfNote(opener.element())).toBe("Open note in position 3");
  const query = "Espresso beans";
  const searchId = read()?.offer?.controls.find(({ label }) => label === "Search notes")?.id ?? "";
  expect(host.alphaSuiteScreen?.perform(searchId, query)).toBe("applied");
  expect(positionOfNote(opener.element())).toBe("Open note in position 1");
  expect(JSON.stringify(read())).not.toContain(query);
  await openListedNote("Groceries");
  const field = page.getByRole("textbox", { name: "New item", exact: true });
  const title = page.getByRole("textbox", { name: "Title", exact: true });
  await expect.element(field).toBeVisible();
  await expect.element(field).toHaveValue("");
  const input = field.element();
  const offered = () => read()?.offer;
  const handle = () => offered()?.controls.find(({ label }) => label === "New item")?.id ?? "";
  const more = page.getByRole("button", { name: "More", exact: true });
  await expect.element(more).toBeEnabled();
  const back = page.getByRole("button", { name: "Back to notes", exact: true });
  await expect.element(back).toBeEnabled();
  expect(offered()?.controls.find(({ label }) => label === "Back to notes")).toMatchObject({
    id: expect.any(String) as unknown, role: "button", consequence: "destructive",
  });
  const format = page.getByRole("button", { name: "Turn into text", exact: true });
  await expect.element(format).toBeEnabled();
  expect(offered()?.controls.find(({ label }) => label === "Turn into text")).toMatchObject({
    id: expect.any(String) as unknown, role: "button", consequence: "destructive",
  });
  await expect.element(title).toHaveValue("Groceries");
  expect(offered()?.controls.find(({ label }) => label === "Title")).toMatchObject({
    id: expect.any(String) as unknown, role: "field", consequence: "outward",
  });
  const existingRows = page.getByRole("textbox", { name: "Item", exact: true });
  await expect.element(existingRows.nth(1)).toBeEnabled();
  expect(offered()?.controls.find(({ label }) => label === "Item (2)")).toMatchObject({
    id: expect.any(String) as unknown, role: "field", consequence: "outward",
  });
  const checks = page.getByRole("checkbox");
  await expect.element(checks.nth(1)).toHaveAttribute("aria-checked", "false");
  expect(offered()?.controls.find(({ label }) => label === "Check item 2")).toMatchObject({
    id: expect.any(String) as unknown, role: "toggle", consequence: "destructive",
  });
  expect(offered()).toMatchObject({
    layer: "notes-checklist-draft",
    controls: [
      { id: expect.any(String) as unknown, role: "button", label: "Back to notes", consequence: "destructive" },
      { id: expect.any(String) as unknown, role: "button", label: "Turn into text", consequence: "destructive" },
      { id: expect.any(String) as unknown, role: "button", label: "More" },
      { id: expect.any(String) as unknown, role: "button", label: "Done", consequence: "destructive" },
      { id: expect.any(String) as unknown, role: "field", label: "Title", consequence: "outward" },
      ...initialItems.flatMap((row, index) => [
        { id: expect.any(String) as unknown, role: "toggle", label: `${typeof row === "object" && row !== null && "done" in row && row.done === true ? "Uncheck" : "Check"} item ${index + 1}`, consequence: "destructive" },
        { id: expect.any(String) as unknown, role: "field", label: index === 0 ? "Item" : `Item (${index + 1})`, consequence: "outward" },
      ]),
      { id: expect.any(String) as unknown, role: "field", label: "New item" },
    ],
  });
  const stale = handle();
  await field.fill("The owner's unadded words");
  await field.fill("");
  expect(field.element()).toBe(input);
  expect(host.alphaSuiteScreen?.perform(stale, "Stale replacement")).toBe("refused");
  await title.click();
  const holdFocus = document.activeElement;
  expect(holdFocus).toBe(title.element());
  const current = handle();
  expect(current).not.toBe("");
  const item = "Pick up a small paper bag of local peaches after visiting the hardware store";
  const result = host.alphaSuiteScreen?.perform(current, item);
  await expect.poll(() => result === "pending" ? host.alphaSuiteScreen?.status(current) : result).toBe("applied");
  await expect.element(field).toHaveValue(item);
  expect(field.element()).toBe(input);
  expect(document.activeElement).toBe(holdFocus);
  expect(host.alphaSuiteScreen?.perform(current, "Replay")).toBe("refused");
  expect(JSON.stringify(read())).not.toMatch(/Groceries|Oat milk|local peaches/u);
  expect([world.notes.revision, savedChecklist()]).toEqual([revision, original]);

  const trigger = more.element();
  const actions = page.getByRole("menu", { name: "Note actions", exact: true });
  const moreHandle = () => offered()?.controls.find(({ label }) => label === "More")?.id ?? "";
  const earlierItem = moreHandle();
  expect(earlierItem).not.toBe("");
  await field.fill("Owner intermediate edit");
  await field.fill(item);
  expect(field.element()).toBe(input);
  expect(more.element()).toBe(trigger);
  expect(host.alphaSuiteScreen?.perform(earlierItem)).toBe("refused");
  const earlierMenu = moreHandle();
  await more.click();
  await expect.element(actions).toBeVisible();
  await userEvent.keyboard("{Escape}");
  await expect.element(actions).not.toBeInTheDocument();
  expect(host.alphaSuiteScreen?.perform(earlierMenu)).toBe("refused");
  await pressNamed("More");
  await expectEditorActionsMenu(actions, trigger);
  const originalMenu = actions.element();
  await pressNamed("Share note");
  await expect.element(page.getByRole("button", { name: "Close share", exact: true })).toBeVisible();
  expect(JSON.stringify(read())).not.toContain(item);
  await pressNamed("Close share");
  await expect.element(actions).toBeVisible();
  expect(actions.element()).toBe(originalMenu);
  await userEvent.keyboard("{Escape}");
  await expect.element(actions).not.toBeInTheDocument();
  expect(more.element()).toBe(trigger);
  expect(field.element()).toBe(input);
  await expect.element(field).toHaveValue(item);
  expect([world.notes.revision, savedChecklist()]).toEqual([revision, original]);

  const add = page.getByRole("button", { name: "Add item", exact: true });
  await expect.element(add).toBeEnabled();
  expect(read()?.reviewOffer?.controls.find(({ label }) => label === "Add item")).toMatchObject({
    id: expect.any(String) as unknown, label: "Add item",
  });
  expect(offered()?.controls.find(({ label }) => label === "Add item")).toEqual({ role: "button", label: "Add item", consequence: "outward" });
  const addHandle = () => read()?.reviewOffer?.controls.find(({ label }) => label === "Add item")?.id ?? "";
  const prepareAdd = async () => {
    const candidate = addHandle();
    expect(candidate).not.toBe("");
    expect(host.alphaSuiteScreen?.prepare(candidate)).toBe("pending");
    await expect.poll(() => host.alphaSuiteScreen?.reviewStatus(candidate)).toMatchObject({
      status: "prepared", reviewTitle: "Add checklist item", reviewDetail: `Checklist “Groceries”. Item “${item}”.`,
    });
    const packet = host.alphaSuiteScreen?.reviewStatus(candidate);
    return typeof packet === "object" ? packet.reviewNonce : "";
  };
  const staleAdd = await prepareAdd();
  expect(staleAdd).not.toBe("");
  await field.fill("Pending item changed while awaiting approval");
  await field.fill(item);
  expect(host.alphaSuiteScreen?.commit(staleAdd)).toBe("refused");
  expect(host.alphaSuiteScreen?.perform(addHandle(), undefined, true)).toBe("refused");
  expect([world.notes.revision, savedChecklist()]).toEqual([revision, original]);
  const editor = input.closest("section");
  const renderedItems = () => Array.from(editor?.querySelectorAll<HTMLInputElement>('input[aria-label="Item"]') ?? [], ({ value }) => value);
  const originalRows = renderedItems();
  const approved = await prepareAdd();
  expect(approved).not.toBe("");
  // spec/app/notes/editor.md, "A save carries the revision the draft builds on, its creation number and folder, and only one save runs at a time"
  const saving = page.getByText("Saving…", { exact: true });
  const localItem = "Fresh pears waiting in the editor";
  const titleHandle = () => offered()?.controls.find(({ label }) => label === "Title")?.id ?? "";
  const itemHandle = () => offered()?.controls.find(({ label }) => label === "Item (2)")?.id ?? "";
  let savingTitle: string;
  const release = Promise.withResolvers<void>();
  world.notes.interactGate = release.promise;
  try {
    const added = host.alphaSuiteScreen?.commit(approved);
    await expect.poll(() => added === "pending" ? host.alphaSuiteScreen?.status(approved) : added).toBe("applied");
    expect(field.element()).toBe(input);
    await expect.element(field).toHaveValue("");
    expect(renderedItems()).toEqual([...originalRows, item]);
    expect(editsSent).toBe(0);
    await later(alpha, 1_000);
    await expect.poll(() => editsSent).toBe(1);
    expect([world.notes.revision, savedChecklist()]).toEqual([revision, original]);
    expect(host.alphaSuiteScreen?.commit(approved)).toBe("refused");
    await expect.element(saving).toBeVisible();
    const busy = read();
    expect(busy?.offer).toMatchObject({
      layer: "notes-checklist-draft",
      controls: [
        { id: expect.any(String) as unknown, role: "field", label: "Title", consequence: "outward" },
        ...renderedItems().map((_, index) => ({
          id: expect.any(String) as unknown, role: "field", label: index === 0 ? "Item" : `Item (${index + 1})`, consequence: "outward",
        })),
        { id: expect.any(String) as unknown, role: "field", label: "New item" },
      ],
    });
    expect(busy?.reviewOffer).toBeUndefined();
    expect(host.alphaSuiteScreen?.perform(titleHandle(), "Unapproved title")).toBe("refused");
    expect(host.alphaSuiteScreen?.perform(itemHandle(), "Unapproved row")).toBe("refused");
    const pendingVisit = handle();
    expect(pendingVisit).not.toBe("");
    await field.fill("Owner typed while saving");
    await field.fill("");
    expect(host.alphaSuiteScreen?.perform(pendingVisit, localItem)).toBe("refused");
    const fresh = handle();
    expect(fresh).not.toBe("");
    const pending = host.alphaSuiteScreen?.perform(fresh, localItem);
    await expect.poll(() => pending === "pending" ? host.alphaSuiteScreen?.status(fresh) : pending).toBe("applied");
    await expect.element(field).toHaveValue(localItem);
    expect(handle()).toBe("");
    const visible = seeScreen(document);
    expect(JSON.stringify([read(), visible && describeScreen(visible, "notes", 1)])).not.toMatch(/Groceries|Oat milk|local peaches|Fresh pears/u);
    expect([renderedItems(), editsSent, world.notes.revision]).toEqual([[...originalRows, item], 1, revision]);
    savingTitle = titleHandle();
    expect(savingTitle).not.toBe("");
  } finally {
    delete world.notes.interactGate;
    release.resolve();
  }
  await expect.poll(() => savedChecklist()?.format?.data.items).toEqual([
    ...initialItems, expect.objectContaining({ t: item, done: false }),
  ]);
  expect(world.notes.revision).toBe(revision + 1);
  await expect.element(saving).not.toBeInTheDocument();
  expect(host.alphaSuiteScreen?.perform(savingTitle, "Stale after save", true)).toBe("refused");
  await expect.element(title).toHaveValue("Groceries");
  await expect.element(field).toHaveValue(localItem);
  expect(editsSent).toBe(1);
  const afterAdd = structuredClone(savedChecklist());
  const doneItem = "Add another checklist item on Done";
  await field.fill(doneItem);
  await expect.poll(() => offered()?.controls.some(({ label }) => label === "Done")).toBe(true);

  const doneHandle = () => offered()?.controls.find(({ label }) => label === "Done")?.id ?? "";
  const earlierDone = doneHandle();
  expect(earlierDone).not.toBe("");
  await field.fill("Owner edit while Done was awaiting approval");
  await field.fill(doneItem);
  expect(host.alphaSuiteScreen?.perform(earlierDone, undefined, true)).toBe("refused");
  const reviewedDone = doneHandle();
  expect(reviewedDone).not.toBe("");
  expect(host.alphaSuiteScreen?.perform(reviewedDone)).toBe("refused");
  expect([world.notes.revision, savedChecklist()]).toEqual([revision + 1, afterAdd]);
  const finished = host.alphaSuiteScreen?.perform(reviewedDone, undefined, true);
  await expect.poll(() => finished === "pending" ? host.alphaSuiteScreen?.status(reviewedDone) : finished).toBe("applied");
  await expect.element(opener).toBeVisible();
  await expect.element(field).not.toBeInTheDocument();
  expect(read()?.offer?.layer).toBe("notes-list");
  await expect.poll(() => savedChecklist()?.format?.data.items).toEqual([
    ...initialItems, expect.objectContaining({ t: item, done: false }), expect.objectContaining({ t: doneItem, done: false }),
  ]);
  expect(world.notes.revision).toBe(revision + 2);
  expect(host.alphaSuiteScreen?.perform(reviewedDone, undefined, true)).toBe("refused");
  await opener.click();
  await expect.element(field).toHaveValue("");
  const ownerItem = "Owner addition converted to text";
  await field.fill(ownerItem);
  const titleInput = title.element();
  const pendingInput = field.element();
  const staleTitle = titleHandle();
  expect(staleTitle).not.toBe("");
  await field.fill("Owner revised the pending checklist item");
  await field.fill(ownerItem);
  expect(host.alphaSuiteScreen?.perform(staleTitle, "Stale title", true)).toBe("refused");
  const renamed = "Weekend groceries list";
  expect(host.alphaSuiteScreen?.perform(titleHandle(), renamed)).toBe("refused");
  expect(host.alphaSuiteScreen?.perform(titleHandle(), "A".repeat(241), true)).toBe("refused");
  expect(host.alphaSuiteScreen?.perform(titleHandle(), "Two\nlines", true)).toBe("refused");
  await expect.element(title).toHaveValue("Groceries");
  const titleChange = titleHandle();
  expect(titleChange).not.toBe("");
  const beforeRename = structuredClone(savedChecklist());
  const priorEdits = editsSent;
  const renameGate = Promise.withResolvers<void>();
  let failedSaveTitle: string;
  world.notes.interactGate = renameGate.promise;
  try {
    const applied = host.alphaSuiteScreen?.perform(titleChange, renamed, true);
    await expect.poll(() => applied === "pending" ? host.alphaSuiteScreen?.status(titleChange) : applied).toBe("applied");
    expect(title.element()).toBe(titleInput);
    expect(field.element()).toBe(pendingInput);
    await expect.element(title).toHaveValue(renamed);
    await expect.element(field).toHaveValue(ownerItem);
    expect(JSON.stringify(read())).not.toMatch(/Groceries|Weekend groceries list|Owner addition/u);
    expect(host.alphaSuiteScreen?.perform(titleChange, "Replay", true)).toBe("refused");
    await later(alpha, 1_000);
    await expect.poll(() => editsSent).toBe(priorEdits + 1);
    expect([world.notes.revision, savedChecklist()]).toEqual([revision + 2, beforeRename]);
    await expect.poll(titleHandle).not.toBe("");
    failedSaveTitle = titleHandle();
    world.notes.refusing = true;
  } finally {
    delete world.notes.interactGate;
    renameGate.resolve();
  }
  const retry = page.getByRole("button", { name: "Try again", exact: true });
  await expect.element(retry).toBeEnabled();
  world.notes.refusing = false;
  const retryGate = Promise.withResolvers<void>();
  world.notes.interactGate = retryGate.promise;
  try {
    await retry.click();
    await expect.poll(() => editsSent).toBe(priorEdits + 2);
    expect(host.alphaSuiteScreen?.perform(failedSaveTitle, "Replay", true)).toBe("refused");
    await expect.poll(titleHandle).not.toBe("");
    expect(host.alphaSuiteScreen?.perform(titleHandle(), "Unreviewed")).toBe("refused");
    await expect.element(title).toHaveValue(renamed);
    await expect.element(field).toHaveValue(ownerItem);
  } finally {
    delete world.notes.interactGate;
    retryGate.resolve();
  }
  await expect.poll(() => savedChecklist()?.title).toBe(renamed);
  expect(savedChecklist()?.format?.data.items).toEqual(beforeRename?.format?.data.items);
  expect(world.notes.revision).toBe(revision + 3);
  const backHandle = () => offered()?.controls.find(({ label }) => label === "Back to notes")?.id ?? "";
  await expect.poll(backHandle).not.toBe("");
  const staleBack = backHandle();
  expect(staleBack).not.toBe("");
  await field.fill("Owner temporarily changed the item while reviewing Back");
  await field.fill(ownerItem);
  expect(host.alphaSuiteScreen?.perform(staleBack, undefined, true)).toBe("refused");
  expect(host.alphaSuiteScreen?.perform(backHandle())).toBe("refused");
  await expect.element(field).toHaveValue(ownerItem);
  expect(world.notes.revision).toBe(revision + 3);
  const approvedBack = backHandle();
  expect(approvedBack).not.toBe("");
  const returned = host.alphaSuiteScreen?.perform(approvedBack, undefined, true);
  await expect.poll(() => returned === "pending" ? host.alphaSuiteScreen?.status(approvedBack) : returned).toBe("applied");
  await expect.element(back).not.toBeInTheDocument();
  expect(read()?.offer?.layer).toBe("notes-list");
  expect(host.alphaSuiteScreen?.perform(approvedBack, undefined, true)).toBe("refused");
  const reopened = page.getByRole("button", { name: `Open ${renamed}`, exact: true });
  await expect.element(reopened).toBeVisible();
  const returnedSearch = page.getByRole("searchbox", { name: "Search notes", exact: true });
  await expect.element(returnedSearch).toHaveValue(query);
  await pressNamed("Clear search");
  await expect.element(returnedSearch).toHaveValue("");
  await reopened.click();
  await expect.element(field).toHaveValue("");
  await expect.poll(() => savedChecklist()?.format?.data.items).toEqual([
    ...initialItems, expect.objectContaining({ t: item, done: false }), expect.objectContaining({ t: doneItem, done: false }),
    expect.objectContaining({ t: ownerItem, done: false }),
  ]);
  expect(world.notes.revision).toBe(revision + 4);
  const formatItem = "Another owner item converted to text";
  await field.fill(formatItem);
  await expect.poll(itemHandle).not.toBe("");
  const previousRow = existingRows.nth(0).element();
  const editedRow = existingRows.nth(1).element();
  const beforeEdit = structuredClone(savedChecklist());
  const itemsBeforeEdit = beforeEdit?.format?.data.items;
  expect(Array.isArray(itemsBeforeEdit)).toBe(true);
  const duplicateText = previousRow instanceof HTMLInputElement ? previousRow.value : "";
  expect(duplicateText).not.toBe("");
  await expect.element(existingRows.nth(1)).not.toHaveValue(duplicateText);
  const staleItem = itemHandle();
  await field.fill("Pending item changed while reviewing the row");
  await field.fill(formatItem);
  expect(host.alphaSuiteScreen?.perform(staleItem, duplicateText, true)).toBe("refused");
  expect(host.alphaSuiteScreen?.perform(itemHandle(), duplicateText)).toBe("refused");
  expect(host.alphaSuiteScreen?.perform(itemHandle(), "X".repeat(501), true)).toBe("refused");
  expect(host.alphaSuiteScreen?.perform(itemHandle(), "First\nSecond", true)).toBe("refused");
  expect([world.notes.revision, savedChecklist()]).toEqual([revision + 4, beforeEdit]);
  const reviewedItem = itemHandle();
  expect(reviewedItem).not.toBe("");
  const previousWrites = editsSent;
  const itemGate = Promise.withResolvers<void>();
  world.notes.interactGate = itemGate.promise;
  try {
    const changed = host.alphaSuiteScreen?.perform(reviewedItem, duplicateText, true);
    await expect.poll(() => changed === "pending" ? host.alphaSuiteScreen?.status(reviewedItem) : changed).toBe("applied");
    expect(existingRows.nth(0).element()).toBe(previousRow);
    expect(existingRows.nth(1).element()).toBe(editedRow);
    await expect.element(existingRows.nth(0)).toHaveValue(duplicateText);
    await expect.element(existingRows.nth(1)).toHaveValue(duplicateText);
    await expect.element(field).toHaveValue(formatItem);
    expect(JSON.stringify(read())).not.toContain(duplicateText);
    const checklistScreen = seeScreen(document);
    expect(checklistScreen?.controls.find(({ control }) => control.label === "Item (2)")?.control).toMatchObject({ role: "field", label: "Item (2)" });
    expect(JSON.stringify(checklistScreen && describeScreen(checklistScreen, "notes", 1))).not.toContain(duplicateText);
    await later(alpha, 1_000);
    await expect.poll(() => editsSent).toBe(previousWrites + 1);
    expect([world.notes.revision, savedChecklist()]).toEqual([revision + 4, beforeEdit]);
    expect(host.alphaSuiteScreen?.perform(reviewedItem, "Replay", true)).toBe("refused");
  } finally {
    delete world.notes.interactGate;
    itemGate.resolve();
  }
  const expectedRows = (Array.isArray(itemsBeforeEdit) ? itemsBeforeEdit : []).map((row, index) =>
    index === 1 && typeof row === "object" && row !== null ? { ...row, t: duplicateText } : row);
  await expect.poll(() => savedChecklist()?.format?.data.items).toEqual(expectedRows);
  expect(world.notes.revision).toBe(revision + 5);
  const toggleHandle = (label: string) => offered()?.controls.find((control) => control.label === label)?.id ?? "";
  await expect.poll(() => toggleHandle("Check item 2")).not.toBe("");
  const firstCheck = checks.nth(0).element();
  const secondCheck = checks.nth(1).element();
  const oldTick = toggleHandle("Check item 2");
  await field.fill("Owner temporarily changed the item while reviewing the checkbox");
  await field.fill(formatItem);
  expect(host.alphaSuiteScreen?.perform(oldTick, undefined, true)).toBe("refused");
  expect(host.alphaSuiteScreen?.perform(toggleHandle("Check item 2"))).toBe("refused");
  await expect.element(checks.nth(1)).toHaveAttribute("aria-checked", "false");
  const approvedTick = toggleHandle("Check item 2");
  expect(approvedTick).not.toBe("");
  const priorTickWrites = editsSent;
  const tickGate = Promise.withResolvers<void>();
  world.notes.interactGate = tickGate.promise;
  try {
    const checked = host.alphaSuiteScreen?.perform(approvedTick, undefined, true);
    await expect.poll(() => checked === "pending" ? host.alphaSuiteScreen?.status(approvedTick) : checked).toBe("applied");
    expect(checks.nth(0).element()).toBe(firstCheck);
    expect(checks.nth(1).element()).toBe(secondCheck);
    await expect.element(checks.nth(0)).toHaveAttribute("aria-checked", "true");
    await expect.element(checks.nth(1)).toHaveAttribute("aria-checked", "true");
    await expect.element(field).toHaveValue(formatItem);
    expect(JSON.stringify(read())).not.toContain(duplicateText);
    expect(host.alphaSuiteScreen?.perform(approvedTick, undefined, true)).toBe("refused");
    await later(alpha, 1_000);
    await expect.poll(() => editsSent).toBe(priorTickWrites + 1);
    expect([world.notes.revision, savedChecklist()?.format?.data.items]).toEqual([revision + 5, expectedRows]);
  } finally {
    delete world.notes.interactGate;
    tickGate.resolve();
  }
  const checkedRows = expectedRows.map((row, index) => index === 1 && typeof row === "object" && row !== null ? { ...row, done: true } : row);
  await expect.poll(() => savedChecklist()?.format?.data.items).toEqual(checkedRows);
  expect(world.notes.revision).toBe(revision + 6);
  await expect.poll(() => toggleHandle("Uncheck item 2")).not.toBe("");
  const undoTick = toggleHandle("Uncheck item 2");
  const unchecked = host.alphaSuiteScreen?.perform(undoTick, undefined, true);
  await expect.poll(() => unchecked === "pending" ? host.alphaSuiteScreen?.status(undoTick) : unchecked).toBe("applied");
  await expect.element(checks.nth(1)).toHaveAttribute("aria-checked", "false");
  // spec/kit/draft.md, "Edits made during a save are never reported as saved"
  const writesBeforeUncheck = editsSent;
  const duringSave = "Roasted almonds for tomorrow";
  const uncheckGate = Promise.withResolvers<void>();
  world.notes.interactGate = uncheckGate.promise;
  try {
    await later(alpha, 1_000);
    await expect.poll(() => editsSent).toBe(writesBeforeUncheck + 1);
    await expect.element(saving).toBeVisible();
    expect(handle()).toBe("");
    const savingRow = existingRows.nth(1).element();
    const pendingRow = itemHandle();
    expect(pendingRow).not.toBe("");
    const changed = host.alphaSuiteScreen?.perform(pendingRow, duringSave, true);
    await expect.poll(() => changed === "pending" ? host.alphaSuiteScreen?.status(pendingRow) : changed).toBe("applied");
    expect(existingRows.nth(1).element()).toBe(savingRow);
    await expect.element(existingRows.nth(0)).toHaveValue(duplicateText);
    await expect.element(existingRows.nth(1)).toHaveValue(duringSave);
    await expect.element(checks.nth(1)).toHaveAttribute("aria-checked", "false");
    await expect.element(field).toHaveValue(formatItem);
    await expect.element(title).toHaveValue(renamed);
    expect(host.alphaSuiteScreen?.perform(pendingRow, "Replay", true)).toBe("refused");
    await expect.poll(offered).toMatchObject({ layer: "notes-checklist-draft", controls: [] });
    expect(JSON.stringify(read())).not.toMatch(/Roasted almonds|Weekend groceries|Another owner item|Oat milk/u);
    await later(alpha, 1_000);
    expect([editsSent, world.notes.revision, savedChecklist()?.format?.data.items]).toEqual([writesBeforeUncheck + 1, revision + 6, checkedRows]);
  } finally {
    delete world.notes.interactGate;
    uncheckGate.resolve();
  }
  await expect.poll(() => savedChecklist()?.format?.data.items).toEqual(expectedRows);
  expect(world.notes.revision).toBe(revision + 7);
  await expect.element(saving).not.toBeInTheDocument();
  await expect.element(existingRows.nth(1)).toHaveValue(duringSave);
  await later(alpha, 1_000);
  const editedRows = expectedRows.map((row, index) => index === 1 && typeof row === "object" && row !== null ? { ...row, t: duringSave } : row);
  await expect.poll(() => savedChecklist()?.format?.data.items).toEqual(editedRows);
  expect([editsSent, world.notes.revision]).toEqual([writesBeforeUncheck + 2, revision + 8]);
  await expect.element(format).toBeEnabled();
  const formatHandle = () => offered()?.controls.find(({ label }) => label === "Turn into text")?.id ?? "";
  await expect.poll(formatHandle).not.toBe("");
  const staleFormat = formatHandle();
  await field.fill("Owner revised the trailing item while reviewing the format");
  await field.fill(formatItem);
  expect(host.alphaSuiteScreen?.perform(staleFormat, undefined, true)).toBe("refused");
  expect(host.alphaSuiteScreen?.perform(formatHandle())).toBe("refused");
  const formattingEditor = field.element().closest("section");
  const checklistRows = Array.from(formattingEditor?.querySelectorAll<HTMLInputElement>('input[aria-label="Item"]') ?? [], ({ value }) => value);
  const convertedText = [...checklistRows, formatItem].join("\n");
  const approvedFormat = formatHandle();
  expect(approvedFormat).not.toBe("");
  const converted = host.alphaSuiteScreen?.perform(approvedFormat, undefined, true);
  await expect.poll(() => converted === "pending" ? host.alphaSuiteScreen?.status(approvedFormat) : converted).toBe("applied");
  await expect.element(format).not.toBeInTheDocument();
  await expect.element(field).not.toBeInTheDocument();
  const body = page.getByRole("textbox", { name: "Note", exact: true });
  await expect.element(body).toHaveValue(convertedText);
  expect(body.element().closest("section")).toBe(formattingEditor);
  expect(read()?.offer?.layer).toBe("notes-editor");
  expect(JSON.stringify(read())).not.toMatch(/Weekend groceries list|Oat milk|local peaches|Another owner item/u);
  const seen = seeScreen(document);
  const description = seen && describeScreen(seen, "notes", 1);
  expect(description?.controls).toEqual(expect.arrayContaining([
    expect.objectContaining({ role: "field", label: "Title" }), expect.objectContaining({ role: "field", label: "Note" }),
  ]));
  expect(JSON.stringify(description)).not.toMatch(/Weekend groceries list|Oat milk|local peaches|Another owner item/u);
  expect([world.notes.revision, savedChecklist()?.format?.kind]).toEqual([revision + 8, "list"]);
  expect(host.alphaSuiteScreen?.perform(approvedFormat, undefined, true)).toBe("refused");
  await page.getByRole("button", { name: "Done", exact: true }).click();
  await expect.poll(() => savedChecklist()?.body).toContain(convertedText);
  expect(savedChecklist()?.format?.kind).toBe("text");
  await expect.element(reopened).toBeVisible();
  await close();
});
