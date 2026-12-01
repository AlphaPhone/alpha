import { Effect, Stream } from "effect";
import { afterEach, describe, expect, it } from "vitest";
import { page } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Chats } from "../gen/app__assistant__chats.effect.vibe";
import { Machine as Dock } from "../gen/app__assistant__dock.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { Machine as Canvas } from "../gen/app__shell__keyboard.effect.vibe";
import { closeAllDocks, mountDock } from "./dock-support.tsx";
import { scene } from "./fakes/scene.ts";
import "../src/main.css";

afterEach(closeAllDocks);

type SeedMessage = { id: string; role: "user" | "assistant"; text: string };

async function openPhoneChat(messages: SeedMessage[]) {
  await page.viewport(390, 844);
  const world = scene();
  world.phone = true;
  world.ask.kept.set("c1", { roomId: "r1", title: "Compact chat", messages });
  const { runtime } = await mountDock({ view: "Home", over: world });
  await runtime.runPromise(Effect.flatMap(Chats, (m) => m.send({ type: "browse" })));
  const listed = await runtime.runPromise(Effect.flatMap(Chats, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.list.status === "Loaded" && s.ids.length > 0))));
  const firstId = listed._tag === "Some" ? listed.value.ids[0] : 1;
  await runtime.runPromise(Effect.flatMap(Chats, (m) => m.send({ type: "choose", conversation: firstId ?? 1, replying: false, holding: false })));
  await runtime.runPromise(Effect.flatMap(Chats, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.page.status === "Loaded"))));
  await page.getByRole("button", { name: "Open conversation" }).click();
  await runtime.runPromise(Effect.flatMap(Shell, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.assistant === "Sheet"))));
  return { runtime, world };
}

describe("Compact chat polish", () => {
  // spec/app/assistant/chats.md, "Story: Reuse words from a message"
  it("action pill fits without fork", async () => {
    await openPhoneChat([
      { id: "m1", role: "user", text: "What is on my schedule?" },
      { id: "m2", role: "assistant", text: "You have lunch with Ana at 12:30." },
    ]);

    await expect.element(page.getByText("You have lunch with Ana at 12:30.")).toBeVisible();
    await page.getByText("You have lunch with Ana at 12:30.").click();
    await expect.poll(() => document.querySelector<HTMLElement>("[role='menu'][aria-label='Message actions']")).not.toBeNull();
    const menuEl = document.querySelector<HTMLElement>("[role='menu'][aria-label='Message actions']");
    expect(menuEl).not.toBeNull();
    const items = [...(menuEl?.querySelectorAll<HTMLElement>("[role='menuitem']") ?? [])];
    const labels = items.map((el) => el.getAttribute("aria-label") ?? el.textContent?.trim() ?? "");
    expect(labels).not.toContain("New chat from here");
    expect(labels).toContain("Reply");
    expect(labels).toContain("Copy");
    expect(labels).toContain("Read aloud");
    if (menuEl) {
      expect(menuEl.scrollWidth).toBeLessThanOrEqual(menuEl.clientWidth + 1);
      const menuRect = menuEl.getBoundingClientRect();
      for (const item of items) {
        expect(item.getBoundingClientRect().right).toBeLessThanOrEqual(menuRect.right + 1);
      }
    }
  });

  // spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it"
  it("keeps the closing sheet over its app column in landscape", async () => {
    await page.viewport(844, 390);
    const { runtime } = await mountDock({ view: "Browser", over: { ...scene(), phone: true } });
    await page.getByRole("button", { name: "Open conversation" }).click();
    await runtime.runPromise(Effect.flatMap(Shell, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.assistant === "Sheet"))));
    const sheet = page.getByRole("region", { name: "Ask Alpha" }).element();
    await expect.poll(() => sheet.getBoundingClientRect().left).toBeGreaterThan(400);
    const bounds = (element: Element) => {
      const { left, right } = element.getBoundingClientRect();
      return [Math.round(left), Math.round(right)];
    };
    const open = bounds(sheet);
    const closing = Promise.withResolvers<number[]>();
    const observer = new MutationObserver(() => {
      const ghost = document.querySelector("[data-alpha-ghost]");
      if (ghost) closing.resolve(bounds(ghost));
    });
    observer.observe(sheet.parentElement ?? document.body, { childList: true });
    try {
      await page.getByRole("button", { name: "Minimize chat" }).click();
      expect(await closing.promise).toEqual(open);
    } finally {
      observer.disconnect();
    }
  });

  // spec/app/assistant/dock.md, "Story: Type without losing the composer"; spec/app/assistant/dock.md, "A sheet keeps the share of the screen it was left at"; spec/app/assistant/chats.md, "The conversation keeps its newest message in view until the owner scrolls up from it"
  it("compact sheet stays steady on send", async () => {
    const { runtime, world } = await openPhoneChat(
      Array.from({ length: 14 }, (_, idx) => ({
        id: `m-${idx + 1}`,
        role: idx % 2 === 0 ? "user" as const : "assistant" as const,
        text: `History line ${idx + 1}: enough text to wrap comfortably across two lines inside a compact mobile sheet.`,
      })),
    );
    await Effect.runPromise(Effect.sleep("520 millis"));

    const section = document.querySelector<HTMLElement>("section[aria-label='Ask Alpha']");
    const log = section?.querySelector<HTMLElement>("[role='log']");
    const composerWrap = section?.lastElementChild as HTMLElement | null;
    expect(section).not.toBeNull();
    expect(log).not.toBeNull();
    expect(composerWrap).not.toBeNull();

    if (section) {
      expect(getComputedStyle(section).transitionProperty.split(",").map((p) => p.trim())).not.toContain("height");
    }

    if (log) {
      const scrolled = new Promise<void>((done) => log.addEventListener("scroll", () => done(), { once: true }));
      log.scrollTop = 0;
      await scrolled;
      expect(log.scrollHeight - log.scrollTop - log.clientHeight).toBeGreaterThan(120);
    }

    await runtime.runPromise(Effect.flatMap(Dock, (m) => m.send({ type: "press", detent: "Sheet", now: 0 })));
    await runtime.runPromise(Effect.flatMap(Dock, (m) => m.send({ type: "drag" })));
    await runtime.runPromise(Effect.flatMap(Dock, (m) => m.send({ type: "release", direction: "Down", flick: false, height: 220, floor: 90, full: 844, now: 0 })));
    await expect.poll(() => Math.round(section?.getBoundingClientRect().height ?? 0)).toBeLessThanOrEqual(240);

    await page.getByRole("textbox", { name: "Message Alpha" }).click();
    await runtime.runPromise(Effect.flatMap(Canvas, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.field === "Composer"))));
    await page.viewport(390, 575);
    await expect.poll(() => document.documentElement.hasAttribute("data-alpha-covered")).toBe(true);

    await expect.poll(() => Math.round(section?.getBoundingClientRect().height ?? 0)).toBeGreaterThanOrEqual(300);
    expect(Math.round(log?.getBoundingClientRect().height ?? 0)).toBeGreaterThanOrEqual(140);
    if (composerWrap) {
      expect(parseFloat(getComputedStyle(composerWrap).marginBottom)).toBeLessThanOrEqual(10);
    }

    world.ask.holdAfterTools = true;
    await page.getByRole("textbox", { name: "Message Alpha" }).fill("Fresh compact check");
    await page.getByRole("button", { name: "Send" }).click();
    await expect.poll(() => world.ask.turns.size).toBe(1);
    await expect.poll(() => (log ? log.scrollHeight - log.scrollTop - log.clientHeight : Infinity)).toBeLessThan(4);
    if (!log) throw new Error("The conversation is missing");
    const scrolling = new Promise<void>((done) => log.addEventListener("scroll", () => done(), { once: true }));
    log.scrollTop = 0;
    await scrolling;
    for (const answer of world.ask.turns.values()) answer();
    await runtime.runPromise(Effect.flatMap(Conversation, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.turn.reply === "Complete"))));
    await expect.element(page.getByText("You said: Fresh compact check")).toBeInTheDocument();
    expect(log.scrollTop).toBe(0);
  });
});
