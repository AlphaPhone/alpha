// @vitest-environment happy-dom
// spec/app/settings/preferences.md, "Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts"
// spec/app/browser/reading.md, "Story: Review an excerpt to ask about"
// spec/app/notes/voice.md, "Story: Read and use the transcript"
import { afterEach, describe, expect, it, vi } from "vitest";
import { Effect } from "effect";
import { Machine as BrowserTabs } from "../gen/app__browser.effect.vibe";
import { Machine as NotesList } from "../gen/app__notes.effect.vibe";
import { Machine as NotesVoice } from "../gen/app__notes__voice.effect.vibe";
import * as Prefs from "../gen/app__settings__preferences.effect.vibe";
import * as Shell from "../gen/app__shell.effect.vibe";
import { isScreenTargetProtected, seeScreen } from "../src/assistant/screen-dom.ts";
import browser from "../src/browser/index.tsx";
import { decodeReadingOverlay } from "../src/browser/reading.vibe";
import notes from "../src/notes/index.tsx";
import { button, closeAll, drawn, later, only, open, press, underAct, until } from "./alpha.tsx";
import { note, prepared } from "./fakes/notes.ts";
import { scene, type Scene } from "./fakes/scene.ts";
import { textReview } from "./fakes/text-review.ts";
import { approveButtons, bindDirect, openAssistant, sendTyped, setAskFirst } from "./review-support.tsx";

underAct();
afterEach(closeAll);

const mounts = only("home", "assistant", "view:Settings", "view:Messages", "view:Notes", "view:Phone", "notice");

const bootAssistant = (world: Scene, askFirst: boolean) => openAssistant(world, mounts, { askFirst, sheet: true });

describe("Honest Ask before Alpha acts, Notes transcript Sheet, and BrowserReadingSheet", () => {
  it("keeps Ask before Alpha acts OFF by default and propagates askBeforeActing only when ON", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.ask.metadata = [];
    const { alpha, area } = await bootAssistant(world, false);

    const defaults = await alpha.runtime.runPromise(Effect.flatMap(Prefs.Machine, (m) => m.get()));
    expect(defaults.askFirst).toBe(false);

    world.ask.nextReplyChunks = ["Checked."];
    await sendTyped(alpha, area, "Hello Alpha");
    expect((world.ask.metadata.at(-1) as { askBeforeActing?: boolean } | undefined)?.askBeforeActing).toBeUndefined();

    await setAskFirst(alpha, true);
    world.ask.nextReplyChunks = ["Checked with approvals on."];
    await sendTyped(alpha, area, "Delete my alarm");
    expect((world.ask.metadata.at(-1) as { askBeforeActing?: boolean } | undefined)?.askBeforeActing).toBe(true);

    // spec/app/assistant/index.md, "A complete reply may open one view, once, while the screen it was asked from still shows"
    world.ask.nextReplyChunks = ["Opening Notes."];
    world.ask.nextActions = (metadata) => [prepared(String((metadata as { viewClientId?: unknown }).viewClientId), "notes", false)];
    await sendTyped(alpha, area, "Open Notes and press New note");
    await vi.waitFor(async () => {
      await later(alpha, 150);
      const field = document.querySelector<HTMLInputElement>('[data-alpha-subview="notes-editor"] input[aria-label="Title"]');
      expect([world.notes.views.at(-1)?.body.success, field?.value, field?.disabled, field?.readOnly]).toEqual([true, "", false, false]);
    }, { timeout: 8_000 });
    expect((await alpha.runtime.runPromise(Effect.flatMap(Prefs.Machine, (m) => m.get()))).askFirst).toBe(true);
  });

  it("holds system_volume and open-only sms_compose behind review cards when Ask before Alpha acts is ON", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const review = textReview(world.notes.owner, "vol-ask-first", { type: "system_volume", stream: "media", percent: 40 });
    review.extraCapabilities.push("system.controls.v1", "sms.compose.v1", "sms.compose.v2");
    world.telephony.textReview = review;
    const { alpha, area } = await bootAssistant(world, true);

    world.ask.nextReplyChunks = ["Setting media volume to 40%."];
    world.ask.nextActions = () => bindDirect(world, review);
    await sendTyped(alpha, area, "Set volume to 40%");

    await drawn(() => vi.waitFor(() => expect(approveButtons()).toHaveLength(1)));
    await later(alpha, 200);
    expect([review.claims, review.receipts]).toEqual([[], []]);

    review.proposal.id = "sms-open-ask-first";
    review.proposal.state = "pending";
    review.proposal.payload.requestMessageId = undefined;
    review.proposal.payload.operation = { type: "sms_compose", draft: true, target: { kind: "number", number: "+14155550199" } };
    world.ask.nextReplyChunks = ["Opening messages for +14155550199."];
    world.ask.nextActions = () => bindDirect(world, review);
    await sendTyped(alpha, area, "Open messages with +14155550199");

    await drawn(() => vi.waitFor(() => {
      const openDraft = [...document.querySelectorAll("button")].filter((one) => one.textContent === "Open draft");
      expect(openDraft).toHaveLength(1);
    }));
    await later(alpha, 200);
    expect(review.claims).toEqual([]);
  });

  it("renders Notes transcript review in Alpha's bottom Sheet instead of a centered Dialog", async () => {
    const world = scene();
    world.phone = true;
    const recordingId = "sheet-rec";
    const noteId = "sheet-voice";
    world.notes.notes.push(note(noteId, "Standup recording", "", Date.now(), {
      kind: "voice", data: { audioId: recordingId, durationMs: 12_000, segments: [{ durationMs: 12_000 }] },
    }));
    world.notes.audio.set(recordingId, { noteId, durationMs: 12_000 });
    world.voice.noteTranscription = () => Promise.resolve("Ship the bottom sheet polish today.");

    const { alpha } = await open(world, only("assistant", "view:Notes"));
    const runtime = notes.runtime(alpha);
    await drawn(() => runtime.runPromise(Effect.flatMap(Shell.Machine, (shell) => shell.send({ type: "openView", view: "Notes" }))));
    await until(alpha, runtime, NotesList, (s) => s.read.status === "Loaded");
    await press("Open Standup recording");
    await until(alpha, runtime, NotesVoice, (s) => s.showing);
    await press("Generate transcript");
    await until(alpha, runtime, NotesVoice, (s) => s.listen.status === "Loaded");
    await press("Review transcript");

    const dialog = document.querySelector("[role=dialog]");
    expect(dialog?.textContent).toContain("Review transcript");
    expect(dialog?.textContent).toContain("Check the generated transcript before adding it to this note.");
    expect(dialog?.textContent).toContain("Ship the bottom sheet polish today.");
    expect(dialog?.className).toContain("rounded-t-sheet");
    expect(dialog?.className).not.toContain("-translate-1/2");
  });

  it('Withholds the native reading review and lets the owner approve or stop reading (spec/app/browser/reading.md, "Story: Review an excerpt to ask about"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    expect(decodeReadingOverlay({ session: "wrong", active: true, kind: "speaking", requestId: "r1", onDevice: true }, "s1")).toBeUndefined();
    expect(decodeReadingOverlay({ session: "s1", active: true, kind: "review", requestId: "r1", question: true, source: "example.com", text: "Hello page", truncated: false }, "s1")).toEqual({
      active: true,
      overlay: { kind: "review", requestId: "r1", question: true, source: "example.com", text: "Hello page", truncated: false },
    });

    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const { alpha } = await open(world, only("assistant", "view:Browser"));
    const browserRuntime = browser.runtime(alpha);
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.send({ type: "openView", view: "Browser" }))));
    await until(alpha, browserRuntime, BrowserTabs, (s) => s.hydrated);
    await drawn(() => vi.waitFor(() => expect(world.browser.emitReadingOverlay).toBeTypeOf("function")));
    expect(seeScreen(document)?.controls.map(({ control }) => control.label)).toContain("Menu");

    await drawn(() => {
      world.browser.emitReadingOverlay?.({
        active: true,
        kind: "review",
        requestId: "req-42",
        question: true,
        source: "docs.alpha.computer",
        text: "Alpha runs your personal assistant locally.",
        truncated: false,
      });
    });

    await drawn(() => vi.waitFor(() => expect(document.querySelector("[data-alpha-browser-reading-sheet='review']")?.textContent).toContain("Ask about this page?")));
    expect(document.querySelector("[data-alpha-browser-reading-sheet='review']")?.textContent).toContain("Alpha runs your personal assistant locally.");
    expect(seeScreen(document)).toBeUndefined();
    const approve = button("Review question");
    if (approve === undefined) throw new Error("The owner cannot review the Browser question");
    expect(isScreenTargetProtected(approve)).toBe(true);

    await press("Review question");
    await drawn(() => vi.waitFor(() => expect(world.browser.calls).toContain("respondReading:req-42:approve")));
    expect(document.querySelector("[data-alpha-browser-reading-sheet]")).toBeNull();

    await drawn(() => {
      world.browser.emitReadingOverlay?.({
        active: true,
        kind: "speaking",
        requestId: "speak-9",
        onDevice: true,
      });
    });
    await drawn(() => vi.waitFor(() => expect(document.querySelector("[data-alpha-browser-reading-sheet='speaking']")?.textContent).toContain("Reading aloud on this phone")));
    expect(seeScreen(document)?.controls.map(({ control }) => control.label)).toContain("Stop reading");
    await press("Stop reading");
    await drawn(() => vi.waitFor(() => expect(world.browser.calls).toContain("respondReading:speak-9:cancel")));
    expect(document.querySelector("[data-alpha-browser-reading-sheet]")).toBeNull();
  });
});
