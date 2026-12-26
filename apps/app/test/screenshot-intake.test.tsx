// @vitest-environment happy-dom
import { Effect } from "effect";
import { act } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as AssistantConversation } from "../gen/app__assistant.effect.vibe";
import { Machine as AssistantComposer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as ShellMachine } from "../gen/app__shell.effect.vibe";
import type { Mount } from "../src/areas.ts";
import assistant from "../src/assistant/index.tsx";
import { Talk } from "../src/assistant/talk.vibe";
import type { PendingScreenshot } from "../src/platform/index.vibe";
import { button, closeAll, drawn, openOver, press, typeInto, underAct, until } from "./alpha.tsx";
import { memoryIndexedDB } from "./fakes/indexeddb.ts";
import type { Faked } from "./fakes/phone.ts";
import { plugins } from "./fakes/plugins.ts";
import { scene, services } from "./fakes/scene.ts";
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

async function openAssistantReady(...pending: PendingScreenshot[]) {
  const world = { ...scene(), phone: true };
  const device = plugins(world, services(world)).AlphaDevice;
  const AlphaDevice: Faked = (emit, cleanup) => ({
    ...device?.(emit, cleanup),
    hasPendingScreenshot: async () => ({ pending: pending.length > 0 }),
    peekPendingScreenshot: async () => ({ screenshot: pending[0] ?? null }),
    acknowledgePendingScreenshot: async ({ id }: { id: string }) => {
      if (pending[0]?.id !== id) return { acknowledged: false };
      pending.shift();
      return { acknowledged: true };
    },
  });
  const { alpha } = await openOver(fakeWorld(world, { nativePlugins: { AlphaDevice } }), mounts, world);
  const runtime = assistant.runtime(alpha);
  await until(alpha, runtime, AssistantComposer, (state) => state.slot === "Open" && state.away === "Free");
  await until(alpha, runtime, AssistantConversation, (state) => state.ready);
  async function capture(...files: PendingScreenshot[]) {
    pending.push(...files);
    await drawn(() => {
      window.dispatchEvent(new Event("alpha-screenshot-intake"));
    });
    await drawn(() => vi.waitFor(() => expect(pending).toHaveLength(0)));
  }
  return { alpha, runtime, world, capture };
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

  it('enforces the four-attachment limit and reports an attachment notice when full (spec/app/assistant/composer.md, "Files chosen are added up to the upload limit of four")', async () => {
    const shots = [1, 2, 3, 4].map((i) => sampleScreenshot(`shot-${i}`, `Shot-${i}.png`));
    const { alpha, runtime, capture } = await openAssistantReady(...shots);
    await until(alpha, runtime, AssistantComposer, (state) => state.editor.files === 4);

    await capture(sampleScreenshot("shot-5", "Shot-5.png"));
    const files = await runtime.runPromise(Effect.map(Talk, ({ board }) => board.snapshot().files));
    expect(files.map((file) => file.id)).toEqual(shots.map((file) => file.id));
    const notice = await runtime.runPromise(Effect.map(Talk, ({ board }) => board.snapshot().attachmentNotice));
    expect(notice).toBe("Could not attach screenshot");
  });
});
