// @vitest-environment happy-dom
import { Effect } from "effect";
import { act } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as AssistantConversation } from "../gen/app__assistant.effect.vibe";
import { Machine as AssistantComposer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Contacts } from "../gen/app__contacts.effect.vibe";
import { Machine as Messages } from "../gen/app__messages.effect.vibe";
import { Machine as MessageComposer } from "../gen/app__messages__composer.effect.vibe";
import { Machine as Phone } from "../gen/app__phone.effect.vibe";
import { Machine as Comms } from "../gen/app__phone__comms.effect.vibe";
import { Machine as ShellMachine } from "../gen/app__shell.effect.vibe";
import type { Mount } from "../src/areas.ts";
import assistant from "../src/assistant/index.tsx";
import { Talk } from "../src/assistant/talk.vibe";
import type { PendingScreenshot } from "../src/platform/index.vibe";
import { button, closeAll, drawn, fill, only, openOver, press, typeInto, underAct, until } from "./alpha.tsx";
import { memoryIndexedDB } from "./fakes/indexeddb.ts";
import type { Faked } from "./fakes/phone.ts";
import { plugins } from "./fakes/plugins.ts";
import { alphaImage, scene, services } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

underAct();
afterEach(closeAll);

const mounts: Mount[] = [
  { at: "assistant", load: () => import("../src/assistant/index.tsx") },
];

const SAMPLE_PNG_BASE64 =
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO7Z0sQAAAAASUVORK5CYII=";

function sampleScreenshot(id: string, name = "Screenshot.png"): PendingScreenshot {
  return {
    id,
    name,
    mimeType: "image/png",
    data: SAMPLE_PNG_BASE64,
  };
}

async function openAssistantReady(pending: PendingScreenshot[] = [], world = { ...scene(), phone: true }) {
  const device = plugins(world, services(world)).AlphaDevice;
  const refused: string[] = [];
  let beforeReply: (() => Promise<void>) | undefined;
  const AlphaDevice: Faked = (emit, cleanup) => ({
    ...device?.(emit, cleanup),
    hasPendingScreenshot: async () => {
      if (pending.length > 0 && beforeReply) await beforeReply();
      return { pending: pending.length > 0 };
    },
    peekPendingScreenshot: async () => ({ screenshot: pending[0] ?? null }),
    acknowledgePendingScreenshot: async ({ id, staged }: { id: string; staged: boolean }) => {
      if (pending[0]?.id !== id) return { acknowledged: false };
      if (!staged) refused.push(id);
      pending.shift();
      return { acknowledged: true };
    },
  });
  const screens = world.image ? only("home", "assistant", "notice", "phone/stage", "view:Contacts", "view:Phone", "view:Messages") : mounts;
  const { alpha } = await openOver(fakeWorld(world, { nativePlugins: { AlphaDevice } }), screens, world);
  const runtime = assistant.runtime(alpha);
  await until(alpha, runtime, AssistantComposer, (state) => state.slot === "Open" && state.away === "Free");
  await until(alpha, runtime, AssistantConversation, (state) => state.ready);
  async function deliver(...files: PendingScreenshot[]) {
    pending.push(...files);
    await drawn(() => {
      window.dispatchEvent(new Event("alpha-screenshot-intake"));
    });
  }
  async function capture(...files: PendingScreenshot[]) {
    await deliver(...files);
    await drawn(() => vi.waitFor(() => expect(pending).toHaveLength(0)));
  }
  async function captureDuring(file: PendingScreenshot, changeSubject: () => Promise<void>) {
    const checked = Promise.withResolvers<void>();
    const reply = Promise.withResolvers<void>();
    beforeReply = () => { checked.resolve(); return reply.promise; };
    try {
      await deliver(file);
      await checked.promise;
      await changeSubject();
    } finally {
      beforeReply = undefined;
      reply.resolve();
    }
    await drawn(() => vi.waitFor(() => expect(pending).toHaveLength(0)));
  }
  const draft = () => runtime.runSync(Effect.map(Talk, ({ board }) => board.snapshot()));
  return { alpha, runtime, world, capture, captureDuring, deliver, draft, refused };
}

describe('Core screenshot intake into Photos -> Chat composer (spec/app/assistant/composer.md, "Story: Attach, quote and edit again")', () => {
  it(`stages a screenshot as a removable thumbnail chip, preserves draft text, and never auto-submits (spec/app/assistant/composer.md, "A shared result adds its file and leaves the owner's draft as written")`, async () => {
    const { alpha, runtime, world, capture } = await openAssistantReady();
    await alpha.runtime.runPromise(Effect.flatMap(ShellMachine, (shell) => shell.send({ type: "raise", detent: "Typing" })));
    await until(alpha, alpha.runtime, ShellMachine, (state) => state.assistant === "Typing");
    act(() => {
      const box = document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']");
      if (!box) throw new Error("missing composer");
      typeInto(box, "Explain this error");
    });
    await until(alpha, runtime, AssistantComposer, (state) => state.editor.text && !state.unsettled);

    await capture(sampleScreenshot("shot-1"), sampleScreenshot("shot-1"));
    await until(alpha, runtime, AssistantComposer, (state) => state.editor.files === 1);

    await drawn(() => vi.waitFor(() => {
      const preview = document.querySelector("button[aria-label='Preview Screenshot.png']");
      const thumb = preview?.querySelector("img");
      const remove = document.querySelector("button[aria-label='Remove Screenshot.png']");
      expect(preview).not.toBeNull();
      expect(thumb).not.toBeNull();
      expect(remove).not.toBeNull();
    }));

    const box = document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']");
    expect(box?.value).toBe("Explain this error");
    expect(world.ask.said).toHaveLength(0);

    await press("Remove Screenshot.png");
    await until(alpha, runtime, AssistantComposer, (state) => state.editor.files === 0);
    await drawn(() => expect(document.querySelector("button[aria-label='Preview Screenshot.png']")).toBeNull());
  });

  it(`raises Ask Alpha from the bar and allows sending a staged screenshot with no extra text (spec/app/assistant/composer.md, "A shared result adds its file and leaves the owner's draft as written")`, async () => {
    vi.stubGlobal("indexedDB", memoryIndexedDB());
    try {
      const { alpha, runtime, world, capture } = await openAssistantReady();
      const initialShell = await alpha.runtime.runPromise(Effect.flatMap(ShellMachine, (shell) => shell.get()));
      expect(initialShell.assistant).toBe("Bar");
      await capture(sampleScreenshot("shot-2", "Capture.png"));
      await until(alpha, alpha.runtime, ShellMachine, (state) => state.assistant === "Sheet");
      await until(alpha, runtime, AssistantComposer, (state) => state.editor.files === 1);

      await drawn(() => vi.waitFor(() => {
        const sendBtn = button("Send");
        expect(sendBtn).toBeDefined();
        expect(sendBtn?.disabled).toBe(false);
      }));

      await press("Send");
      await until(alpha, runtime, AssistantComposer, (state) => state.editor.files === 0 && state.away === "Free");
      await until(alpha, runtime, AssistantConversation, (state) => state.turn.reply === "Complete");
      expect(world.ask.said).toHaveLength(1);
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it(`keeps a later screenshot out of the message already queued for a new chat (spec/app/assistant/composer.md, "A shared result adds its file and leaves the owner's draft as written")`, async () => {
    const { alpha, runtime, world, deliver } = await openAssistantReady();
    await alpha.runtime.runPromise(Effect.flatMap(ShellMachine, (shell) => shell.send({ type: "raise", detent: "Typing" })));
    await until(alpha, alpha.runtime, ShellMachine, (state) => state.assistant === "Typing");
    const box = document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']");
    if (!box) throw new Error("missing composer");
    act(() => { typeInto(box, "Hello"); });
    await until(alpha, runtime, AssistantComposer, (state) => state.editor.text && state.draft.sync === "Kept");
    world.ask.spokenFiles = [];
    world.ask.holdCreates = true;
    try {
      await press("Send");
      await vi.waitFor(() => expect(world.ask.heldCreates).toHaveLength(1));
      await deliver(sampleScreenshot("after-send"));
    } finally {
      world.ask.holdCreates = false;
      await drawn(() => { for (const release of world.ask.heldCreates.splice(0)) release(); });
    }
    await until(alpha, runtime, AssistantConversation, (state) => state.turn.reply === "Complete");
    await until(alpha, runtime, AssistantComposer, (state) => state.editor.files === 1);
    expect(world.ask.said).toEqual(["Hello"]);
    expect(world.ask.spokenFiles.map((turn) => turn.images ?? [])).toEqual([[]]);
  });

  it('keeps the Contacts list screenshot out of a selected card and sends only the image reviewed there (spec/app/assistant/index.md, "A communications request can send only the screenshots reviewed for its current subject"; spec/app/assistant/index.md, "A selected Contact can send the files its owner reviewed for that Contact")', async () => {
    vi.stubGlobal("indexedDB", memoryIndexedDB());
    try {
      const { alpha, runtime, world, capture, draft } = await openAssistantReady([], alphaImage());
      world.ask.spokenFiles = [];
      await until(alpha, alpha.runtime, ShellMachine, (state) => state.image && state.contacts);
      await drawn(() => alpha.runtime.runPromise(ShellMachine.use((shell) => shell.send({ type: "openView", view: "Contacts" }))));
      await until(alpha, alpha.runtime, Contacts, (state) => state.front && state.list.status === "Loaded");
      await until(alpha, runtime, Comms, (state) => state.key === "contacts:list:");
      await until(alpha, runtime, AssistantConversation, (state) => state.context.showing.tag === "App" && state.context.showing.view === "Contacts");
      await capture(sampleScreenshot("list", "List.png"));
      await until(alpha, alpha.runtime, ShellMachine, (state) => state.assistant === "Sheet");
      await vi.waitFor(() => expect(button("Remove List.png")).toBeDefined());
      expect([draft().files, draft().subjectDraft?.target.about, world.ask.said]).toEqual([[], "contacts:list:", []]);
      await press("Maya Chen");
      await until(alpha, alpha.runtime, Contacts, (state) => state.card.status === "Loaded");
      await until(alpha, runtime, Comms, (state) => state.subject === "ContactSubject");
      await until(alpha, runtime, AssistantConversation, (state) => state.context.selected);
      await vi.waitFor(() => expect(draft().subjectDraft).toBeUndefined());
      expect(button("Remove List.png")).toBeUndefined();
      await capture(sampleScreenshot("card", "Card.png"), sampleScreenshot("card", "Card.png"));
      await vi.waitFor(() => expect(button("Remove Card.png")).toBeDefined());
      expect([draft().files, draft().subjectDraft?.files.map((file) => file.id), world.ask.said]).toEqual([[], ["card"], []]);
      await fill("Ask Alpha", "Read the attached picture");
      await press("Send");
      await until(alpha, runtime, AssistantConversation, (state) => state.turn.reply === "Complete");
      expect(world.ask.said).toEqual(["Read the attached picture"]);
      expect(world.ask.spokenFiles).toMatchObject([{ images: [{ name: "Card.png" }] }]);
      expect([draft().files, draft().subjectDraft, world.telephony.sent, world.telephony.dialed, world.telephony.placed]).toEqual([[], undefined, [], [], []]);
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('sends a thread screenshot without a caption and a separate keypad screenshot without touching SMS, calls or a Home draft (spec/app/assistant/index.md, "A communications request can send only the screenshots reviewed for its current subject")', async () => {
    vi.stubGlobal("indexedDB", memoryIndexedDB());
    try {
      const { alpha, runtime, world, capture, captureDuring, draft, refused } = await openAssistantReady([], alphaImage());
      world.ask.spokenFiles = [];
      world.ask.metadata = [];
      await until(alpha, alpha.runtime, ShellMachine, (state) => state.image);
      await capture(sampleScreenshot("home", "Home.png"));
      await until(alpha, alpha.runtime, ShellMachine, (state) => state.assistant === "Sheet");
      await drawn(() => alpha.runtime.runPromise(ShellMachine.use((shell) => shell.send({ type: "goBack" }))));
      await drawn(() => alpha.runtime.runPromise(ShellMachine.use((shell) => shell.send({ type: "openView", view: "Messages" }))));
      await until(alpha, alpha.runtime, Messages, (state) => state.front && state.list.status === "Loaded");
      await until(alpha, runtime, Comms, (state) => state.key === "messages:list:");
      await until(alpha, runtime, AssistantConversation, (state) => state.context.showing.tag === "App" && state.context.showing.view === "Messages");
      const revision = () => runtime.runSync(AssistantConversation.use((machine) => machine.get())).context.revision;
      const listRevision = revision();
      await captureDuring(sampleScreenshot("inbox", "Inbox.png"), async () => {
        await press("Maya Chen");
        await until(alpha, runtime, Comms, (state) => state.subject === "ThreadSubject");
      });
      expect([revision(), refused, draft().subjectDraft, button("Remove Inbox.png")]).toEqual([listRevision, ["inbox"], undefined, undefined]);
      await until(alpha, alpha.runtime, MessageComposer, (state) => state.thread > 0 && state.recipients === 1);
      await fill("Text Maya", "Keep this text private");
      await until(alpha, alpha.runtime, MessageComposer, (state) => state.slot.author === "OwnerWrote" && state.slot.draft.sync === "Kept");
      await capture(sampleScreenshot("thread", "Thread.png"));
      await until(alpha, alpha.runtime, ShellMachine, (state) => state.assistant === "Sheet");
      await vi.waitFor(() => expect(button("Remove Thread.png")).toBeDefined());
      expect([button("Remove Home.png"), world.ask.said, world.telephony.sent]).toEqual([undefined, [], []]);
      await drawn(() => {
        const send = document.querySelector<HTMLButtonElement>("[data-alpha-assistant-host] button[aria-label='Send']");
        if (!send || send.disabled) throw new Error("Ask Alpha cannot send the reviewed screenshot");
        send.click();
      });
      await until(alpha, runtime, AssistantConversation, (state) => state.turn.reply === "Complete");
      expect(world.ask.spokenFiles).toMatchObject([{ images: [{ name: "Thread.png" }] }]);
      expect(JSON.stringify(world.ask.metadata)).not.toContain("Keep this text private");
      expect(draft().subjectDraft).toBeUndefined();
      await press("Call Maya Chen");
      await until(alpha, alpha.runtime, Phone, (state) => state.front && state.tab === "Keypad");
      await until(alpha, runtime, Comms, (state) => state.subject === "KeypadSubject");
      await until(alpha, runtime, AssistantConversation, (state) => state.context.showing.tag === "App" && state.context.showing.view === "Phone");
      await until(alpha, runtime, AssistantComposer, (state) => state.slot === "Open" && state.away === "Free" && !state.unsettled);
      await capture(sampleScreenshot("phone", "Phone.png"));
      await vi.waitFor(() => expect(button("Remove Phone.png")).toBeDefined());
      expect([draft().subjectDraft?.target.about, world.ask.said]).toEqual(["phone:keypad:", [""]]);
      await fill("Ask Alpha", "Describe the keypad");
      await press("Send");
      await vi.waitFor(() => expect(world.ask.said).toEqual(["", "Describe the keypad"]));
      await until(alpha, runtime, AssistantConversation, (state) => state.turn.reply === "Complete");
      expect(world.ask.spokenFiles).toMatchObject([{ images: [{ name: "Thread.png" }] }, { images: [{ name: "Phone.png" }] }]);
      expect([draft().files.map((file) => file.id), draft().subjectDraft, world.telephony.sent, world.telephony.dialed, world.telephony.placed]).toEqual([["home"], undefined, [], [], []]);
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('enforces the four-attachment limit and reports an attachment notice when full (spec/app/assistant/composer.md, "Files chosen are added up to the upload limit of four")', async () => {
    const shots = [1, 2, 3, 4].map((i) => sampleScreenshot(`shot-${i}`, `Shot-${i}.png`));
    const { alpha, runtime, capture } = await openAssistantReady(shots);
    await until(alpha, runtime, AssistantComposer, (state) => state.editor.files === 4);

    await capture(sampleScreenshot("shot-5", "Shot-5.png"));
    const files = await runtime.runPromise(Effect.map(Talk, ({ board }) => board.snapshot().files));
    expect(files.map((file) => file.id)).toEqual(shots.map((file) => file.id));
    const notice = await runtime.runPromise(Effect.map(Talk, ({ board }) => board.snapshot().attachmentNotice));
    expect(notice).toBe("Could not attach screenshot");
  });
});
