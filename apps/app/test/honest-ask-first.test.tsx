// @vitest-environment happy-dom
// spec/app/settings/preferences.md, "Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts"
// spec/app/browser/reading.md, "Story: Review an excerpt to ask about"
// spec/app/notes/voice.md, "Story: Read and use the transcript"
import { act } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Effect } from "effect";
import { Machine as BrowserTabs } from "../gen/app__browser.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as NotesList } from "../gen/app__notes.effect.vibe";
import { Machine as NotesVoice } from "../gen/app__notes__voice.effect.vibe";
import * as Prefs from "../gen/app__settings__preferences.effect.vibe";
import * as Shell from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import browser from "../src/browser/index.tsx";
import { decodeReadingOverlay } from "../src/browser/reading.vibe";
import notes from "../src/notes/index.tsx";
import type { Alpha } from "../src/runtime/area.tsx";
import { untimed } from "../src/runtime/reactor.vibe";
import * as From from "../src/runtime/senders.auth.vibe";
import { closeAll, drawn, later, only, open, press, typeInto, underAct, until } from "./alpha.tsx";
import { note } from "./fakes/notes.ts";
import { scene, type Scene } from "./fakes/scene.ts";
import { textReview, type TextReviewScene } from "./fakes/text-review.ts";

underAct();
afterEach(closeAll);

const mounts = only("home", "assistant", "view:Settings", "view:Messages", "view:Notes", "view:Phone", "notice");

const directProposal = (proposalId: string) => ({
  action: "PROPOSE_DEVICE_ACTION",
  data: { proposalId, state: "pending", executed: false, approvalRequired: false, awaitingDeviceExecution: true, directRequest: true },
});

function lastOwnerTurn(world: Scene) {
  const chat = [...world.ask.kept].at(-1);
  const owner = chat?.[1].messages.at(-1);
  if (!chat || owner?.role !== "user") throw new Error("Missing retained owner turn");
  return owner.id;
}

function bindDirect(world: Scene, review: TextReviewScene) {
  review.proposal.payload.requestMessageId = lastOwnerTurn(world);
  return [directProposal(review.proposal.id)];
}

async function setAskFirst(alpha: Alpha, askFirst: boolean) {
  await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded");
  const current = await alpha.runtime.runPromise(Effect.flatMap(Prefs.Machine, (m) => m.get()));
  if (current.askFirst !== askFirst) {
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Prefs.Machine, (m) => m.send({ type: "setAskFirst", askFirst, at: untimed }, From.owner))));
    await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.askFirst === askFirst);
  }
}

async function bootAssistant(world: Scene, askFirst: boolean) {
  const { alpha, close } = await open(world, mounts);
  const area = assistant.runtime(alpha);
  await until(alpha, area, Composer, (s) => s.slot === "Open");
  await until(alpha, area, Conversation, (s) => s.ready && s.observing);
  await until(alpha, alpha.runtime, Shell.Machine, (s) => s.image);
  await setAskFirst(alpha, askFirst);
  await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.send({ type: "raise", detent: "Sheet" }))));
  await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Sheet");
  return { alpha, area, close };
}

async function sendTyped(alpha: Alpha, area: ReturnType<typeof assistant.runtime>, text: string) {
  await drawn(() => vi.waitFor(() => expect(document.querySelector("textarea[aria-label='Message Alpha']")).not.toBeNull()));
  act(() => {
    const box = document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']");
    if (!box) throw new Error("Missing composer");
    typeInto(box, text);
  });
  await until(alpha, area, Composer, (s) => s.draft.sync === "Kept");
  await press("Send");
  await until(alpha, area, Conversation, (s) => s.turn.reply === "Complete");
}

const approveButtons = () => [...document.querySelectorAll("button")].filter((one) => one.textContent === "Approve");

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

  it("bridges native Browser readingOverlay events into BrowserReadingSheet and sends respondReading", async () => {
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
    await press("Stop reading");
    await drawn(() => vi.waitFor(() => expect(world.browser.calls).toContain("respondReading:speak-9:cancel")));
    expect(document.querySelector("[data-alpha-browser-reading-sheet]")).toBeNull();
  });
});
