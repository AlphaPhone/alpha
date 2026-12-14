import { Effect, Stream } from "effect";
import { afterEach, describe, expect, it } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { Machine as Canvas } from "../gen/app__shell__keyboard.effect.vibe";
import { Machine as Dock } from "../gen/app__assistant__dock.effect.vibe";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Chats } from "../gen/app__assistant__chats.effect.vibe";
import type { Shell as ShellState } from "../gen/app__shell.ts";
import type { Canvas as CanvasState } from "../gen/app__shell__keyboard.ts";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import { closeAll, coverLifted, only, open, until } from "./alpha.tsx";
import { closeAllDocks, mountDock } from "./dock-support.tsx";
import { untoldStep } from "./fakes/ask.ts";
import { alphaImage, holdHomeRole, scene } from "./fakes/scene.ts";
import { bindDirect, deviceReceipts } from "./review-support.tsx";
import { textReview } from "./fakes/text-review.ts";
import "../src/main.css";

afterEach(async () => {
  await closeAllDocks();
  await closeAll();
});

/** Wait until the dock's shell is in a state `ok` admits. */
const shellReaches = (runtime: Awaited<ReturnType<typeof mountDock>>["runtime"], ok: (state: ShellState) => boolean) =>
  runtime.runPromise(Effect.flatMap(Shell, (m) => Stream.runHead(Stream.filter(m.changes, ok))));

async function openSheetByMark(runtime: Awaited<ReturnType<typeof mountDock>>["runtime"]) {
  await page.getByRole("button", { name: "Open conversation" }).click();
  await shellReaches(runtime, (s) => s.assistant === "Sheet");
}

/** Wait until `element` runs no animation of its own and is drawn at the same height twice in a row; that height. */
async function settled(element: Element) {
  let last = Number.NaN;
  await expect.poll(() => {
    const height = Math.round(element.getBoundingClientRect().height);
    const still = height === last && element.getAnimations().every((motion) => motion.playState !== "running");
    last = height;
    return still;
  }).toBe(true);
  return last;
}

/** A phone at 390 by 844 showing the sheet over a kept conversation of `messages`. */
async function openPhoneChat(messages: { id: string; role: "user" | "assistant"; text: string }[]) {
  await page.viewport(390, 844);
  const world = scene();
  world.phone = true;
  world.ask.kept.set("c1", { roomId: "r1", title: "Compact chat", messages });
  const { runtime } = await mountDock({ view: "Home", over: world });
  await runtime.runPromise(Effect.flatMap(Chats, (m) => m.send({ type: "browse" })));
  const listed = await runtime.runPromise(Effect.flatMap(Chats, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.list.status === "Loaded" && s.ids.length > 0))));
  const first = listed._tag === "Some" ? listed.value.ids[0] ?? 1 : 1;
  await runtime.runPromise(Effect.flatMap(Chats, (m) => m.send({ type: "choose", conversation: first, replying: false, holding: false })));
  await runtime.runPromise(Effect.flatMap(Chats, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.page.status === "Loaded"))));
  await openSheetByMark(runtime);
  return { runtime, world };
}

/** On a phone of `width` by `height` in the Browser, where the open sheet is drawn, and where its copy is first drawn as Minimize puts it away. */
async function minimizedInPlace(width: number, height: number) {
  await page.viewport(width, height);
  const { runtime } = await mountDock({ view: "Browser", over: { ...scene(), phone: true } });
  await openSheetByMark(runtime);
  const sheet = page.getByRole("region", { name: "Ask Alpha" }).element();
  await settled(sheet);
  const bounds = (element: Element) => {
    const { left, top, right, bottom } = element.getBoundingClientRect();
    return [left, top, right, bottom].map(Math.round);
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
    return { open, closing: await closing.promise };
  } finally {
    observer.disconnect();
  }
}

describe("Ask Alpha dock", () => {
  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/notes/previous.md, "Story: Leave the notes from before"
  it('Ask about the Notes menu (spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone")', async () => {
    await page.viewport(390, 844);
    const world = { ...scene(), phone: true, image: true };
    holdHomeRole(world);
    const title = "Private earlier memo";
    const body = "Private words kept from before";
    const deleted = "Private old deleted note";
    world.notes.previous = {
      records: [{ id: "launcher-earlier-note", kind: "text", title, body }],
      trash: [{ id: "launcher-earlier-trash", kind: "text", title: deleted, body: "Other private words" }],
      failing: false,
    };
    const review = textReview(world.notes.owner, "press-notes-new-folder", { type: "screen_press", label: "New folder" });
    world.telephony.textReview = review;
    const { alpha } = await open(world, only("home", "assistant", "notice", "view:Notes"));
    await coverLifted(alpha);
    await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Notes" })));

    const opener = page.getByRole("button", { name: "Notes options", exact: true });
    const menu = page.getByRole("dialog", { name: "Notes options", exact: true });
    const actions = menu.getByRole("menu", { name: "Actions", exact: true });
    const dock = menu.getByRole("region", { name: "Ask Alpha", exact: true });
    const composer = dock.getByRole("textbox", { name: "Message Alpha" });
    const draft = page.getByRole("textbox", { name: "Folder name", exact: true });
    await expect.element(opener).toBeVisible();
    const button = opener.element();
    if (!(button instanceof HTMLButtonElement)) throw new Error("Notes did not mount its options button");
    button.focus();
    await userEvent.keyboard("{ArrowDown}");
    await expect.element(actions.getByRole("menuitem", { name: "New folder", exact: true })).toBeVisible();
    await expect.poll(() => actions.element().contains(document.activeElement)).toBe(true);
    const openChat = dock.getByRole("button", { name: "Open conversation" });
    await expect.element(openChat).toBeVisible();
    await userEvent.keyboard("{Tab}");
    await expect.element(openChat).toHaveFocus();
    actions.getByRole("menuitem", { name: "New folder", exact: true }).element().dispatchEvent(
      new PointerEvent("pointerout", { bubbles: true, pointerType: "mouse", relatedTarget: openChat.element() }),
    );
    await expect.element(openChat).toHaveFocus();

    const openConversation = async () => {
      await openChat.click();
      await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Sheet");
      await composer.click();
    };
    await openConversation();
    await userEvent.keyboard("New folder name");
    await expect.element(composer).toHaveValue("New folder name");
    await page.viewport(390, 360);
    const send = dock.getByRole("button", { name: "Send", exact: true });
    await expect.poll(() => {
      const control = send.element();
      const bounds = control.getBoundingClientRect();
      return control.contains(document.elementFromPoint(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2));
    }).toBe(true);
    await expect.element(composer).toHaveFocus();
    await page.viewport(390, 844);
    await expect.element(draft).not.toBeInTheDocument();
    const screen = seeScreen(document);
    expect(screen?.layer).toBe("Notes options");
    const names = screen?.controls.map(({ control }) => control.label) ?? [];
    expect(names).toContain("New folder");
    expect(names).not.toContain("Message Alpha");
    await composer.fill("");
    await userEvent.keyboard("{Escape}");
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
    await expect.element(menu).toBeVisible();
    await userEvent.keyboard("{Escape}");
    await expect.element(menu).not.toBeInTheDocument();
    await expect.element(opener).toHaveFocus();

    await opener.click();
    await openConversation();
    await userEvent.keyboard("Press New folder");
    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Opening a new folder draft."];
    world.ask.nextActions = () => bindDirect(world, review);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "press-notes-new-folder" })]);
    const metadata = world.ask.metadata.at(-1);
    expect(metadata).toMatchObject({ screen: { view: "notes", layer: "Notes options" } });
    expect(metadata).toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "New folder", role: "button" })]));
    await expect.element(menu).not.toBeInTheDocument();
    await expect.element(draft).toBeVisible();

    const minimize = async () => {
      await page.getByRole("button", { name: "Minimize chat", exact: true }).click();
      await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
    };
    await minimize();
    await page.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(draft).not.toBeInTheDocument();
    await opener.click();
    await expect.element(actions.getByRole("menuitem", { name: "Previous notes", exact: true })).toBeVisible();
    await openConversation();
    const earlier = textReview(world.notes.owner, "press-previous-notes", { type: "screen_press", label: "Previous notes" });
    world.telephony.textReview = earlier;
    world.ask.nextReplyChunks = ["Opening Previous notes."];
    world.ask.nextActions = () => bindDirect(world, earlier);
    await composer.fill("Press Previous notes");
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await deviceReceipts(alpha, earlier).toEqual([expect.objectContaining({ outcome: "applied", operationId: "press-previous-notes" })]);
    expect(world.ask.metadata.at(-1)).toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "Previous notes", role: "button" })]));

    const row = page.getByRole("button", { name: new RegExp(title, "u") });
    await expect.element(row).toBeVisible();
    await expect.element(page.getByText(deleted, { exact: true })).toBeVisible();
    const observed = () => {
      const shown = seeScreen(document);
      return { heading: shown?.heading, text: shown?.text, controls: shown?.controls.map(({ control }) => control.label) };
    };
    expect(observed().controls).toContain("Return to Notes");
    expect(JSON.stringify(observed())).not.toMatch(/Private/u);
    await minimize();
    await row.click();
    await expect.element(page.getByRole("heading", { name: title, exact: true })).toBeVisible();
    await expect.element(page.getByRole("article").getByText(body, { exact: true })).toBeVisible();
    expect(observed().controls).toContain("Back to previous notes");
    expect(JSON.stringify(observed())).not.toMatch(/Private/u);
  });

  // spec/app/assistant/dock.md, "Focusing the composer on the bar raises Ask Alpha to typing"; spec/app/shell/index.md, "Agent navigation shows an admitted app or Home, lowering Ask Alpha only where it would hide it"
  it("Drag the Browser composer (spec/app/assistant/dock.md, \"An empty Browser composer can start a drag without taking focus\")", async () => {
    await page.viewport(390, 844);
    const { runtime } = await mountDock({ view: "Browser" });

    const section = document.querySelector<HTMLElement>("section[aria-label='Ask Alpha']");
    const beforeTextarea = document.querySelector<HTMLTextAreaElement>("textarea[data-alpha-composer]");
    expect(section?.getAttribute("data-alpha-detent")).toBe("bar");
    expect(section?.hasAttribute("data-host-chrome")).toBe(true);
    expect(document.querySelector("header[data-host-chrome]")).not.toBeNull();
    expect(beforeTextarea).not.toBeNull();

    let touchDefaultPrevented = true;
    let pointerDefaultPrevented = true;
    const onTouchStart = (event: Event) => { touchDefaultPrevented = event.defaultPrevented; };
    const onPointerDown = (event: Event) => { pointerDefaultPrevented = event.defaultPrevented; };
    document.addEventListener("touchstart", onTouchStart);
    document.addEventListener("pointerdown", onPointerDown);
    try {
      beforeTextarea?.dispatchEvent(new Event("touchstart", { bubbles: true, cancelable: true }));
      beforeTextarea?.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true, cancelable: true, pointerType: "touch", pointerId: 1 }));
      beforeTextarea?.dispatchEvent(new PointerEvent("pointercancel", { bubbles: true, pointerType: "touch", pointerId: 1 }));
    } finally {
      document.removeEventListener("touchstart", onTouchStart);
      document.removeEventListener("pointerdown", onPointerDown);
    }
    expect([touchDefaultPrevented, pointerDefaultPrevented]).toEqual([false, false]);

    const textarea = page.getByRole("textbox", { name: "Message Alpha" });
    await expect.element(textarea).toBeVisible();
    const bounds = textarea.element().getBoundingClientRect();
    const x = bounds.x + bounds.width / 2;
    const y = bounds.y + bounds.height / 2;
    await userEvent.pointer([
      { keys: "[MouseLeft>]", target: textarea },
      { coords: { x, y: y - 45 } },
      { keys: "[/MouseLeft]", coords: { x, y: y - 180 } },
    ]);
    const assistant = page.getByRole("region", { name: "Ask Alpha" });
    await expect.element(assistant).toHaveAttribute("data-alpha-detent", "sheet");
    await expect.element(textarea).not.toHaveFocus();
    expect(textarea.element()).toBe(beforeTextarea);

    await runtime.runPromise(Effect.flatMap(Shell, (m) => m.send({ type: "goBack" })));
    await expect.element(assistant).toHaveAttribute("data-alpha-detent", "bar");
    await textarea.click();

    await shellReaches(runtime, (s) => s.assistant === "Typing");
    await runtime.runPromise(Effect.flatMap(Canvas, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.field === "Composer"))));

    const afterTextarea = document.querySelector<HTMLTextAreaElement>("textarea[data-alpha-composer]");
    expect(afterTextarea).toBe(beforeTextarea);
    expect(document.activeElement).toBe(beforeTextarea);
    expect(section?.getAttribute("data-alpha-detent")).toBe("bar");

    await openSheetByMark(runtime);

    // spec/app/shell/index.md, "Agent navigation shows an admitted app or Home, lowering Ask Alpha only where it would hide it"
    await runtime.runPromise(Effect.flatMap(Shell, (m) => m.send({ type: "agentOpenView", view: "Calendar" })));
    const afterAgentNav = await runtime.runPromise(Effect.flatMap(Shell, (m) => m.get()));
    expect([afterAgentNav.trail.at(-1), afterAgentNav.assistant]).toEqual(["Calendar", "Sheet"]);

    await runtime.runPromise(Effect.flatMap(Shell, (m) => m.send({ type: "agentGoHome" })));
    const afterAgentHome = await runtime.runPromise(Effect.flatMap(Shell, (m) => m.get()));
    expect([afterAgentHome.trail, afterAgentHome.assistant]).toEqual([[], "Sheet"]);
  });

  // spec/app/assistant/dock.md, "A tap of Alpha's mark opens the sheet, and a tap of the open sheet's handle fills the screen"; spec/app/assistant/dock.md, "A press that did not move taps its control once"
  it("The dock mark opens Sheet without the keyboard on click and touch (spec/app/assistant/dock.md, \"A tap of Alpha's mark opens the sheet, and a tap of the open sheet's handle fills the screen\")", async () => {
    await page.viewport(390, 844);
    const { runtime } = await mountDock({ view: "Browser" });

    await openSheetByMark(runtime);
    expect(document.activeElement).not.toBe(document.querySelector("textarea[data-alpha-composer]"));

    await runtime.runPromise(Effect.flatMap(Shell, (m) => m.send({ type: "goBack" })));
    await shellReaches(runtime, (s) => s.assistant === "Bar");
    (document.activeElement as HTMLElement | null)?.blur();

    const grabber = document.querySelector<HTMLButtonElement>("button[aria-label='Open conversation']");
    expect(grabber).not.toBeNull();
    grabber?.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true, isPrimary: true, button: 0, clientY: 760, pointerId: 2, pointerType: "touch" }));
    grabber?.dispatchEvent(new PointerEvent("pointerup", { bubbles: true, isPrimary: true, button: 0, clientY: 760, pointerId: 2, pointerType: "touch" }));
    await shellReaches(runtime, (s) => s.assistant === "Sheet");
    expect(document.activeElement).not.toBe(document.querySelector("textarea[data-alpha-composer]"));
  });
  // spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it"; spec/app/assistant/dock.md, "A released drag lands on the bar, a sheet at a height, or the full screen"
  it("Drag Ask Alpha up from anywhere on its resting bar (spec/app/assistant/dock.md, \"Story: Drag Ask Alpha where I want it\")", async () => {
    await page.viewport(390, 844);
    const { runtime } = await mountDock({ view: "Home" });
    const field = document.querySelector<HTMLTextAreaElement>("textarea[data-alpha-composer]");
    const section = document.querySelector<HTMLElement>("section[aria-label='Ask Alpha']");
    expect(section?.getAttribute("data-alpha-detent")).toBe("bar");
    const finger = (type: string, target: Element | null | undefined, clientY: number) =>
      target?.dispatchEvent(new PointerEvent(type, { bubbles: true, clientY, pointerId: 3, pointerType: "touch", isPrimary: true }));

    // spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it": a drag that starts on the bar's field carries Ask Alpha to the full screen, though the field lets go of the touch it held as the bar takes it
    finger("pointerdown", field, 800);
    finger("pointermove", field, 790);
    finger("lostpointercapture", field, 790);
    for (const y of [600, 300, 60]) finger("pointermove", field, y);
    finger("pointerup", field, 60);
    await shellReaches(runtime, (s) => s.assistant === "Full");

    // spec/app/assistant/dock.md, "A gesture asks the shell to raise Ask Alpha, to go back a step or two, or nothing; a press that did not move is a tap on its control": a press on the bar that does not move leaves Ask Alpha on the bar
    for (let step = 0; step < 3 && (await runtime.runPromise(Effect.flatMap(Shell, (m) => m.get()))).assistant !== "Bar"; step++) {
      await runtime.runPromise(Effect.flatMap(Shell, (m) => m.send({ type: "goBack" })));
    }
    await shellReaches(runtime, (s) => s.assistant === "Bar");
    finger("pointerdown", field, 800);
    finger("pointerup", field, 800);
    const still = await runtime.runPromise(Effect.flatMap(Shell, (m) => m.get()));
    expect(still.assistant).toBe("Bar");
  });
  // spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it"; spec/app/assistant/dock.md, "A released drag lands on the bar, a sheet at a height, or the full screen"; spec/app/assistant/dock.md, "A sheet keeps the share of the screen it was left at"; spec/app/assistant/dock.md, "A drag released asks the shell once for where it landed, and keeps a sheet's height"
  it("Drag and flick through v119 dock heights (spec/app/assistant/dock.md, \"Story: Drag Ask Alpha where I want it\")", async () => {
    await page.viewport(390, 844);
    const { runtime } = await mountDock({ view: "Home" });
    const section = () => document.querySelector<HTMLElement>("section[aria-label='Ask Alpha']");
    const height = () => Math.round(section()?.getBoundingClientRect().height ?? 0);
    const shell = async () => (await runtime.runPromise(Effect.flatMap(Shell, (m) => m.get()))).assistant;
    const reaches = (detent: "Bar" | "Sheet" | "Full", message: string) =>
      expect.poll(async () => ({
        shell: await shell(),
        drawn: section()?.getAttribute("data-alpha-detent"),
      }), { message, timeout: 5_000 }).toEqual({ shell: detent, drawn: detent.toLowerCase() });
    const pause = (ms: number) => Effect.runPromise(Effect.sleep(`${ms} millis`));
    let lastSampleAt = 0;
    const finger = (type: "pointerdown" | "pointermove" | "pointerup", target: Element | null | undefined, clientY: number, timeStamp: number) => {
      lastSampleAt = timeStamp;
      const event = new PointerEvent(type, { bubbles: true, cancelable: true, clientY, pointerId: 11, pointerType: "touch", isPrimary: true });
      Object.defineProperty(event, "timeStamp", { value: timeStamp });
      target?.dispatchEvent(event);
    };
    /** The pointer samples keep their intended timing while Chromium renders between moves. */
    const swipe = async (from: () => Element | null | undefined, by: number, { flick = false } = {}) => {
      const start = from();
      const box = start?.getBoundingClientRect();
      const y = Math.round((box?.top ?? 0) + (box?.height ?? 0) / 2);
      const startAt = Math.max(performance.now(), lastSampleAt + 1);
      const gap = flick ? 10 : 25;
      const hold = flick ? 1 : 120;
      finger("pointerdown", start, y, startAt);
      for (let step = 1; step <= 6; step++) {
        await pause(gap);
        finger("pointermove", from() ?? section(), y + Math.round((by * step) / 6), startAt + step * gap);
      }
      if (!flick) await pause(hold);
      finger("pointerup", from() ?? section(), y + by, lastSampleAt + hold);
    };
    const mark = () => document.querySelector("section[aria-label='Ask Alpha'] [aria-label='Open conversation']");
    const handle = () => document.querySelector("section[aria-label='Ask Alpha'] [aria-label='Resize chat']");
    const near = async (target: number) => expect.poll(() => Math.abs(height() - target) <= 3, { timeout: 3000 }).toBe(true);

    // spec/app/assistant/dock.md, "A released drag lands on the bar, a sheet at a height, or the full screen": pulled up from the bar and let go between the zones, the sheet stays at the height it was let go at
    const floor = (document.querySelector<HTMLElement>("[data-alpha-input-bar]")?.clientHeight ?? 62) + 28;
    await swipe(mark, -300);
    await reaches("Sheet", "Drag the bar up between detents");
    await near(floor + 300);
    // spec/app/assistant/dock.md, "A sheet keeps the share of the screen it was left at": dragged down and let go between the zones, it stays lower, and a second drag down takes it lower again
    await swipe(handle, 100);
    await near(floor + 200);
    expect(await shell()).toBe("Sheet");
    await swipe(handle, 60);
    await near(floor + 140);
    expect(await shell()).toBe("Sheet");
    // spec/app/assistant/dock.md, "A released drag lands on the bar, a sheet at a height, or the full screen": near the top it fills the screen, and shrinking it again returns to the height it was left at
    await swipe(handle, -560);
    await reaches("Full", "Drag the sheet toward the top");
    await near(844);
    await page.getByRole("button", { name: "Shrink chat" }).click();
    await reaches("Sheet", "Shrink from full screen after dragging");
    await near(floor + 140);
    // spec/app/assistant/dock.md, "A released drag lands on the bar, a sheet at a height, or the full screen": near the floor it goes to the bar
    await swipe(handle, 120);
    await reaches("Bar", "Drag the sheet toward the bar");

    // spec/app/assistant/dock.md, "A flick of an open sheet goes by its direction alone": flicked up from the bar it opens at its fitted height, flicked up again it fills the screen, and flicked down it rests on the bar
    await swipe(mark, -160, { flick: true });
    await reaches("Sheet", "Flick up from the bar");
    await pause(500);
    await swipe(handle, -120, { flick: true });
    await reaches("Full", "Flick the open sheet up");
    await page.getByRole("button", { name: "Shrink chat" }).click();
    await reaches("Sheet", "Shrink from full screen after flicking");
    await pause(500);
    await swipe(handle, 120, { flick: true });
    await reaches("Bar", "Flick the open sheet down");
  });

  // spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it": a sheet put away never carries its black Talk onto the bar, whose own Talk is drawn in its own colours from the first frame
  it("Put the sheet away without a black mic on the bar (spec/app/assistant/dock.md, \"Story: Drag Ask Alpha where I want it\")", async () => {
    await page.viewport(390, 844);
    const { runtime } = await mountDock({ view: "Home", speech: { onTalk: () => undefined } });
    const section = () => document.querySelector<HTMLElement>("section[aria-label='Ask Alpha']");
    /** How opaque a computed colour is: its alpha, or 1 when it names none. */
    const alphaOf = (color: string) => color === "transparent" ? 0 : Number(/(?:rgba\([^)]*,|\/)\s*([\d.]+)\)$/.exec(color)?.[1] ?? 1);
    await page.getByRole("button", { name: "Open conversation" }).click();
    await shellReaches(runtime, (s) => s.assistant === "Sheet");
    await Effect.runPromise(Effect.sleep("600 millis"));
    const sheetTalk = section()?.querySelector("button[aria-label='Talk']");
    expect(alphaOf(getComputedStyle(sheetTalk as Element).backgroundColor)).toBe(1);
    const blackOnTheBar: string[] = [];
    const watch = async () => {
      for (const until = performance.now() + 1200; performance.now() < until; await Effect.runPromise(Effect.sleep("8 millis"))) {
        const shown = section();
        if (shown?.getAttribute("data-alpha-detent") !== "bar") continue;
        for (const talk of shown.querySelectorAll<HTMLElement>("button[aria-label='Talk']")) {
          const color = getComputedStyle(talk).backgroundColor;
          if (alphaOf(color) > 0) blackOnTheBar.push(color);
        }
      }
    };
    const watched = watch();
    await page.getByRole("button", { name: "Minimize chat" }).click();
    await watched;
    expect(section()?.getAttribute("data-alpha-detent")).toBe("bar");
    expect(section()?.querySelector("button[aria-label='Talk']")).not.toBe(sheetTalk);
    expect(blackOnTheBar).toEqual([]);
  });

  const openHomeSheet = async (when: "settled" | "opening" = "settled") => {
    await page.viewport(390, 844);
    const { runtime } = await mountDock({ view: "Home" });
    const section = () => document.querySelector<HTMLElement>("section[aria-label='Ask Alpha']");
    let paused = false;
    const opening = new MutationObserver(() => {
      const sheet = section();
      if (!sheet?.hasAttribute("data-alpha-sliding")) return;
      const motions = sheet.getAnimations({ subtree: true }).filter((motion) => !(motion instanceof CSSAnimation || motion instanceof CSSTransition));
      if (motions.length === 0) return;
      for (const motion of motions) {
        motion.pause();
        motion.currentTime = 100;
      }
      paused = true;
      opening.disconnect();
    });
    if (when === "opening") opening.observe(document.body, { subtree: true, childList: true, attributes: true });
    try {
      await openSheetByMark(runtime);
      await expect.element(page.getByRole("button", { name: "Resize chat" })).toBeVisible();
      if (when === "opening") await expect.poll(() => paused).toBe(true);
      else await settled(page.getByRole("region", { name: "Ask Alpha" }).element());
    } finally {
      opening.disconnect();
    }
    return { runtime, section };
  };

  // spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it": a sheet that grew as a reply arrived is put away from the height it was drawn at, never snapping back first
  it("Put a sheet that grew away from the height it was drawn at (spec/app/assistant/dock.md, \"Story: Drag Ask Alpha where I want it\")", async () => {
    const { section } = await openHomeSheet();
    const fitted = section()?.getBoundingClientRect().height ?? 0;
    section()?.querySelector("[role='log'] > div")?.append(Object.assign(document.createElement("div"), { style: "height: 400px; flex-shrink: 0" }));
    await expect.poll(() => section()?.getBoundingClientRect().height ?? 0).toBeGreaterThan(fitted + 100);
    const grown = section()?.getBoundingClientRect().height ?? 0;
    const closing: number[] = [];
    const ghosts: HTMLElement[] = [];
    const placed = new MutationObserver((changes) => {
      for (const node of changes.flatMap((change) => [...change.addedNodes])) {
        if (ghosts.length > 0 || !(node instanceof HTMLElement) || !node.hasAttribute("data-alpha-ghost")) continue;
        ghosts.push(node);
        closing.push(Math.round(node.getBoundingClientRect().height));
      }
    });
    placed.observe(document.body, { childList: true, subtree: true });
    await page.getByRole("button", { name: "Minimize chat" }).click();
    await expect.poll(() => ghosts.length).toBe(1);
    placed.disconnect();
    for (const [ghost] = ghosts; ghost?.isConnected; await Effect.runPromise(Effect.sleep("8 millis"))) closing.push(Math.round(ghost.getBoundingClientRect().height));
    expect(closing[0]).toBeGreaterThan(grown - 40);
    expect(closing.every((height, at) => at === 0 || height <= (closing[at - 1] ?? height) + 1)).toBe(true);
  });

  it(`Put the sheet away over its app column in landscape (spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it")`, async () => {
    const { open, closing } = await minimizedInPlace(844, 390);
    expect([(open[0] ?? 0) > 400, closing]).toEqual([true, open]);
  });

  it(`Put the sheet away where it was drawn in portrait (spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it")`, async () => {
    const { open, closing } = await minimizedInPlace(390, 844);
    expect(closing).toEqual(open);
  });

  const pause = (ms: number) => Effect.runPromise(Effect.sleep(`${ms} millis`));
  const seen = (element: Element) => {
    let opacity = 1;
    for (let at: Element | null = element; at; at = at.parentElement) opacity *= Number(getComputedStyle(at).opacity);
    return opacity;
  };

  // spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it": only one field shows words at a time while a sheet is put away, by a tap or by a drag: the fading sheet's field is empty and the bar's own words show at once under it
  it("Put the sheet away with one field's words at a time (spec/app/assistant/dock.md, \"Story: Drag Ask Alpha where I want it\")", async () => {
    await page.viewport(390, 844);
    const { runtime } = await mountDock({ view: "Home" });
    const section = () => document.querySelector<HTMLElement>("section[aria-label='Ask Alpha']");
    const reaches = (detent: "Bar" | "Sheet") => runtime.runPromise(Effect.flatMap(Shell, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.assistant === detent))));
    /** The words each drawn field shows, its text or else its placeholder, where it can be seen at all. */
    const worded = () => [...document.querySelectorAll("textarea")]
      .filter((field) => field.getBoundingClientRect().height > 0 && seen(field) > 0.05 && (field.value || field.placeholder))
      .map((field) => field.value || field.placeholder);
    /** The words the fading copy of the sheet still shows in its fields, whatever its opacity. */
    const ghostWords = () => [...document.querySelectorAll<HTMLTextAreaElement>("[data-alpha-ghost] textarea")].map((field) => field.value || field.placeholder).filter(Boolean);
    /** The fields, and the filled buttons below its header such as the black Talk, that the fading copy of the sheet still draws. */
    const ghostComposer = () => [...document.querySelectorAll<HTMLElement>("[data-alpha-ghost] textarea, [data-alpha-ghost] button")]
      .filter((control) => control instanceof HTMLTextAreaElement || (!control.closest("[data-alpha-chat-header]") && !/rgba\([^)]*,\s*0\)$|transparent/.test(getComputedStyle(control).backgroundColor))).length;
    const watch = async (ms: number) => {
      const frames: { words: string[]; fading: boolean; ghost: string[]; composer: number }[] = [];
      for (const until = performance.now() + ms; performance.now() < until; await pause(8)) {
        frames.push({ words: worded(), fading: document.querySelector("[data-alpha-ghost]") !== null, ghost: ghostWords(), composer: ghostComposer() });
      }
      return frames;
    };
    const open = async () => {
      await page.getByRole("button", { name: "Open conversation" }).click();
      await reaches("Sheet");
      await pause(600);
    };

    await open();
    const tapped = watch(900);
    await page.getByRole("button", { name: "Minimize chat" }).click();
    const tapFrames = await tapped;
    expect(tapFrames.filter(({ words }) => words.length > 1)).toEqual([]);
    expect(tapFrames.at(-1)?.words).toEqual(["Ask Alpha"]);
    expect(tapFrames.some(({ composer }) => composer > 0)).toBe(true);

    const dragClose = async () => {
      const handle = section()?.querySelector("[aria-label='Resize chat']");
      const box = handle?.getBoundingClientRect();
      const y = Math.round((box?.top ?? 0) + (box?.height ?? 0) / 2);
      const finger = (type: string, clientY: number) => (handle?.isConnected ? handle : section())?.dispatchEvent(new PointerEvent(type, { bubbles: true, cancelable: true, clientY, pointerId: 12, pointerType: "touch", isPrimary: true }));
      const dragged = watch(1300);
      finger("pointerdown", y);
      for (let step = 1; step <= 8; step++) {
        await pause(25);
        finger("pointermove", y + step * 50);
      }
      await pause(120);
      finger("pointerup", y + 400);
      const frames = await dragged;
      await reaches("Bar");
      return frames;
    };

    await open();
    const dragFrames = await dragClose();
    expect(dragFrames.filter(({ words }) => words.length > 1)).toEqual([]);
    expect(dragFrames.filter(({ ghost }) => ghost.length > 0)).toEqual([]);
    // spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it": a sheet a drag put away falls with no composer, so no second Talk or + shows over the bar or under it
    expect(dragFrames.filter(({ composer }) => composer > 0)).toEqual([]);
    expect(dragFrames.some(({ fading, words }) => fading && words.join() === "Ask Alpha")).toBe(true);
    expect(dragFrames.at(-1)?.words).toEqual(["Ask Alpha"]);

    await open();
    await userEvent.type(section()?.querySelector("textarea") ?? document.body, "Hello");
    const draftFrames = await dragClose();
    expect(draftFrames.filter(({ words }) => words.length > 1)).toEqual([]);
    expect(draftFrames.filter(({ ghost }) => ghost.length > 0)).toEqual([]);
    expect(draftFrames.some(({ fading, words }) => fading && words.join() === "Hello")).toBe(true);
    expect(draftFrames.at(-1)?.words).toEqual(["Hello"]);
  });

  // spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it": as v119's (45f6bed30 chat-overlay-motion-adapter.ts:261-272, 1037-1039), an open sheet pulled down fades by how far it is into the zone above a floor of 62 and 28 points, where no bar is drawn at the press, and a flick down lets its header slide down onto the bar as it fades
  it.each(["settled", "opening"] as const)("Flick an open sheet down while %s (spec/app/assistant/dock.md, \"Story: Drag Ask Alpha where I want it\")", async (when) => {
    const { runtime, section } = await openHomeSheet(when);
    const handle = section()?.querySelector("[aria-label='Resize chat']");
    const box = handle?.getBoundingClientRect();
    const y = Math.round((box?.top ?? 0) + (box?.height ?? 0) / 2);
    const finger = (type: string, clientY: number) => (handle?.isConnected ? handle : section())?.dispatchEvent(new PointerEvent(type, { bubbles: true, cancelable: true, clientY, pointerId: 13, pointerType: "touch", isPrimary: true }));
    const header = () => section()?.querySelector("[data-alpha-chat-header]")?.getBoundingClientRect().top ?? 0;
    const visibleHeight = () => {
      const box = page.getByRole("region", { name: "Ask Alpha" }).element().getBoundingClientRect();
      return Math.min(box.bottom, window.innerHeight) - box.top;
    };
    const opened = visibleHeight();
    const floor = 62 + 28;
    const v119Opacity = (height: number) => 1 - Math.min(1, Math.max(0, (floor + 120 - height) / 120));

    const drawn: { height: number; opacity: number; v119: number }[] = [];
    finger("pointerdown", y);
    let by = 0;
    while (opened - by > 170) {
      by += 20;
      await pause(10);
      finger("pointermove", y + by);
      const height = visibleHeight();
      expect(Math.abs(height - (opened - by))).toBeLessThanOrEqual(2);
      drawn.push({ height: Math.round(height), opacity: Number(getComputedStyle(section() as HTMLElement).opacity), v119: v119Opacity(height) });
    }
    const inZone = drawn.filter(({ height }) => height < floor + 120);
    expect(inZone.length).toBeGreaterThan(0);
    expect(drawn.filter(({ opacity, v119 }) => Math.abs(opacity - v119) > 0.02)).toEqual([]);

    const released = header();
    const falling: { top: number; seen: number }[] = [];
    const placed = new MutationObserver(() => {
      const ghost = document.querySelector("[data-alpha-ghost]");
      const fading = ghost?.querySelector("[data-alpha-chat-header]");
      if (!ghost || !fading) return;
      placed.disconnect();
      const motions = [...ghost.getAnimations(), ...fading.getAnimations()];
      for (const motion of motions) motion.pause();
      try {
        const end = Math.max(...motions.map((motion) => Number(motion.effect?.getComputedTiming().endTime ?? 0)));
        for (let elapsed = 0; elapsed <= Math.min(end, 700); elapsed += 8) {
          for (const motion of motions) motion.currentTime = elapsed;
          falling.push({ top: Math.round(fading.getBoundingClientRect().top), seen: seen(fading) });
        }
      } finally {
        for (const motion of motions) {
          motion.currentTime = 0;
          motion.play();
        }
      }
    });
    placed.observe(document.body, { childList: true, subtree: true });
    try {
      finger("pointerup", y + by);
      await shellReaches(runtime, (s) => s.assistant === "Bar");
      await expect.poll(() => falling.length).toBeGreaterThan(0);
    } finally {
      placed.disconnect();
    }
    expect(falling.some(({ top, seen }) => seen > 0.1 && top >= released + 80)).toBe(true);
    await expect.poll(() => document.querySelector("[data-alpha-ghost]")).toBeNull();
    expect(section()?.getAttribute("data-alpha-detent")).toBe("bar");
  });

  // spec/app/assistant/dock.md, "A press does one thing: a tap is never also a drag, and a late click never taps"
  it("The resting bar's controls keep their presses and a written field scrolls (spec/app/assistant/dock.md, \"A press does one thing: a tap is never also a drag, and a late click never taps\")", async () => {
    await page.viewport(390, 844);
    const { runtime } = await mountDock({ view: "Home" });
    const section = document.querySelector<HTMLElement>("section[aria-label='Ask Alpha']");
    const field = document.querySelector<HTMLTextAreaElement>("textarea[data-alpha-composer]");
    expect(section?.getAttribute("data-alpha-detent")).toBe("bar");
    const finger = (type: string, target: Element | null | undefined, clientY: number) =>
      target?.dispatchEvent(new PointerEvent(type, { bubbles: true, clientY, pointerId: 4, pointerType: "touch", isPrimary: true }));
    const drag = (target: Element | null | undefined) => {
      finger("pointerdown", target, 800);
      for (const y of [790, 600, 300, 60]) finger("pointermove", target, y);
      finger("pointerup", target, 60);
    };
    const detent = async () => (await runtime.runPromise(Effect.flatMap(Shell, (m) => m.get()))).assistant;

    // spec/app/assistant/dock.md, "A press does one thing: a tap is never also a drag, and a late click never taps"
    const control = [...(section?.querySelectorAll("button") ?? [])].find((button) => !button.closest("[data-alpha-grabber],[data-alpha-input-drag-alpha]"));
    expect(control).toBeDefined();
    drag(control);
    await Effect.runPromise(Effect.sleep("50 millis"));
    expect(await detent()).toBe("Bar");

    // spec/app/assistant/dock.md, "A press does one thing: a tap is never also a drag, and a late click never taps"
    expect(field?.hidden).toBe(false);
    if (field) {
      expect(getComputedStyle(field).touchAction).toBe("none");
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set?.call(field, "a long draft");
      field.dispatchEvent(new Event("input", { bubbles: true }));
      await expect.poll(() => getComputedStyle(field).touchAction).toBe("pan-y");
      drag(field);
      await Effect.runPromise(Effect.sleep("50 millis"));
      expect(["Sheet", "Full"]).not.toContain(await detent());
    }
  });

  // spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it": as v119's Browser bar (45f6bed30 chat-overlay-motion-adapter.ts:637-646), a bar dragged down and let go is the pill where it is, with no entrance that drops it and lifts it again; spec/app/assistant/dock.md, "Stowed, Ask Alpha rests as a small white pill centred above the bottom edge, in every view, and on Phone, Messages and Contacts it rests there stowed"
  it("a swipe down on the Browser's bar stows it as the white pill in place, with no entrance, giving the page back the bar's room", async () => {
    await page.viewport(390, 844);
    const { runtime } = await mountDock({ view: "Browser" });
    const pill = () => document.querySelector<HTMLElement>("section[aria-label='Ask Alpha'] [data-alpha-stowed]");
    const room = () => document.querySelector("section[aria-label='Ask Alpha']")?.getBoundingClientRect().height ?? 0;
    const barRoom = room();
    const mark = document.querySelector("section[aria-label='Ask Alpha'] [aria-label='Open conversation']");
    const pause = (ms: number) => Effect.runPromise(Effect.sleep(`${ms} millis`));
    const finger = (type: string, clientY: number) =>
      mark?.dispatchEvent(new PointerEvent(type, { bubbles: true, cancelable: true, clientY, pointerId: 21, pointerType: "touch", isPrimary: true }));
    expect(pill()).toBeNull();
    const y = Math.round((mark?.getBoundingClientRect().top ?? 0) + 20);
    finger("pointerdown", y);
    for (let step = 1; step <= 6; step++) { await pause(25); finger("pointermove", y + step * 15); }
    await pause(120);
    finger("pointerup", y + 90);
    await expect.poll(() => pill()).not.toBeNull();
    expect((await runtime.runPromise(Effect.flatMap(Shell, (m) => m.get()))).assistant).toBe("Bar");
    expect(pill()?.getAnimations()).toEqual([]);
    expect(getComputedStyle(pill() as HTMLElement).opacity).toBe("1");
    const target = page.getByRole("button", { name: "Show Ask Alpha" }).element().getBoundingClientRect();
    expect({ reachable: target.height >= 44, smaller: room() < barRoom }).toEqual({ reachable: true, smaller: true });
  });

  // spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined"
  it("An unmentioned step's notice draws under its reply, clear of the message bar, live and kept (spec/app/assistant/reply.md, \"Story: Understand why a reply did not finish\")", async () => {
    await page.viewport(412, 915);
    const world = scene();
    const done = Promise.withResolvers<void>();
    world.ask.nextReplyChunks = ["Nopa has a table at seven."];
    world.ask.nextActions = () => [untoldStep("BOOK_TABLE")];
    world.ask.holdDoneAfterReady = done.promise;
    await mountDock({ view: "Home", over: world });
    await page.getByRole("button", { name: "Open conversation" }).click();
    await page.getByRole("textbox", { name: "Message Alpha" }).fill("Book a table at Nopa");
    await page.getByRole("button", { name: "Send" }).click();
    const box = (element: Element | null | undefined) => element?.getBoundingClientRect() ?? new DOMRect();
    const placed = async () => {
      await expect.element(page.getByText("Book table did not complete")).toBeVisible();
      const notice = page.getByText("Book table did not complete").element();
      const composer = page.getByRole("textbox", { name: "Message Alpha" }).element().parentElement?.parentElement;
      const middle = box(notice);
      return {
        inTranscript: Boolean(notice.closest("section[aria-label='Ask Alpha'] [role=log]")),
        underReply: box(page.getByText("Nopa has a table at seven.").element()).bottom <= middle.top,
        aboveComposer: middle.bottom <= box(composer).top,
        seen: notice.contains(document.elementFromPoint(middle.x + middle.width / 2, middle.y + middle.height / 2)),
        inComposer: composer?.textContent?.includes("did not complete"),
      };
    };
    const clear = { inTranscript: true, underReply: true, aboveComposer: true, seen: true, inComposer: false };
    // spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined": while the reply is still written
    expect([await placed(), Boolean(document.querySelector("[data-alpha-message-id='reply']"))]).toEqual([clear, true]);
    done.resolve();
    await expect.poll(() => document.querySelector("[data-alpha-message-id='reply']")).toBeNull();
    // spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined": once the reply is kept in the conversation
    expect(await placed()).toEqual(clear);
  });

  // spec/app/assistant/dock.md, "Inside an app other than the Browser, Ask Alpha at rest is the pill; Type raises it to typing, where the whole bar shows, and a swipe up from it opens the sheet": as v119's pill, a swipe up that starts on Type carries the sheet with the finger and opens it without typing; once it is a drag the sheet holds the pointer, so later moves reach the sheet as a captured touch's do
  it("a swipe up from Type on the pill follows the finger and opens Sheet without typing", async () => {
    await page.viewport(390, 844);
    const { runtime } = await mountDock({ view: "Calendar" });
    const type = document.querySelector<HTMLButtonElement>("[data-alpha-compact-dock] button[aria-label='Type']");
    expect(type).not.toBeNull();
    type?.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true, clientY: 780, pointerId: 3, pointerType: "touch", isPrimary: true }));
    type?.dispatchEvent(new PointerEvent("pointermove", { bubbles: true, clientY: 740, pointerId: 3, pointerType: "touch", isPrimary: true }));
    await runtime.runPromise(Effect.flatMap(Dock, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.gesture !== "Idle"))));
    const holder = () => type?.isConnected ? type : document.querySelector("section[aria-label='Ask Alpha']");
    holder()?.dispatchEvent(new PointerEvent("pointermove", { bubbles: true, clientY: 700, pointerId: 3, pointerType: "touch", isPrimary: true }));
    await expect.poll(() => document.querySelector("section[aria-label='Ask Alpha']")?.getAttribute("data-alpha-detent")).toBe("sheet");
    expect((await runtime.runPromise(Effect.flatMap(Shell, (m) => m.get()))).assistant).toBe("Bar");
    holder()?.dispatchEvent(new PointerEvent("pointerup", { bubbles: true, clientY: 700, pointerId: 3, pointerType: "touch", isPrimary: true }));
    await shellReaches(runtime, (s) => s.assistant === "Sheet");
    expect(document.querySelector("section[aria-label='Ask Alpha']")?.getAttribute("data-alpha-detent")).toBe("sheet");
  });

  // spec/app/assistant/dock.md, "The composer sits on the bottom of the canvas frame, which ends at the keyboard while it covers the composer, and is never lifted again"
  it("Keep the dock on the keyboard (spec/app/assistant/dock.md, \"Story: Type without losing the composer\")", async () => {
    await page.viewport(412, 915);
    const world = { ...scene(), phone: true };
    const { runtime } = await mountDock({ view: "Home", over: world });
    const field = page.getByRole("textbox", { name: "Message Alpha" });
    const canvasReaches = (ok: (state: CanvasState) => boolean) =>
      runtime.runPromise(Effect.flatMap(Canvas, (machine) => Stream.runHead(Stream.filter(machine.changes, ok))));

    await field.click();
    await Promise.all([shellReaches(runtime, (s) => s.assistant === "Typing"), canvasReaches((s) => s.field === "Composer" && s.height === 915 && s.visible === 915)]);

    const assertDockOnFrame = async (visible: number) => {
      await canvasReaches((s) => s.covered && s.visible === visible);
      await expect.poll(() => Math.round(document.querySelector("main")?.getBoundingClientRect().bottom ?? 0)).toBe(visible);
      const bar = document.querySelector<HTMLElement>("[data-alpha-input-bar]")?.getBoundingClientRect();
      expect(bar).toBeDefined();
      const { top, bottom } = bar ?? new DOMRect();
      expect([top >= 0, bottom <= visible, bottom >= visible - 64]).toEqual([true, true, true]);
    };

    await runtime.runPromise(Effect.flatMap(Canvas, (m) => m.send({ type: "resize", width: 412, height: 915, visible: 575 })));
    await assertDockOnFrame(575);
    await page.viewport(412, 555);
    await assertDockOnFrame(555);
    await field.fill("How is the weather?");
    const send = page.getByRole("button", { name: "Send", exact: true });
    await expect.element(send).toBeEnabled();
    const bounds = send.element().getBoundingClientRect();
    expect(bounds.bottom).toBeLessThanOrEqual(555);
    expect(send.element().contains(document.elementFromPoint(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2))).toBe(true);
    await send.click();
    await expect.element(page.getByText("How is the weather?", { exact: true })).toBeVisible();
  });

  // spec/app/phone/comms.md, "Story: Address the person or Alpha from one bar"; spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it"; spec/app/assistant/dock.md, "Story: Type without losing the composer"
  it("Phone's call bar opens the chat by a tap or a pull up, which keeps its top on screen while typing", async () => {
    await page.viewport(390, 844);
    const { runtime } = await mountDock({ view: "Phone", over: alphaImage() });
    const phone = () => document.querySelector("section[aria-label='Phone']");
    const section = () => document.querySelector<HTMLElement>("section[aria-label='Ask Alpha']");
    const dock = () => document.querySelector<HTMLElement>("[data-alpha-comms-dock]");
    await expect.poll(() => phone() !== null && dock() !== null).toBe(true);
    const flashes: string[] = [];
    const watcher = new MutationObserver((records) => {
      for (const record of records) {
        for (const node of record.removedNodes) if (node instanceof Element && (node.matches("section[aria-label='Phone']") || node.querySelector("section[aria-label='Phone']"))) flashes.push("Phone taken away");
        for (const node of record.addedNodes) if (node instanceof Element && (node.matches("[data-home-tile]") || node.querySelector("[data-home-tile]"))) flashes.push("Home drawn");
      }
    });
    watcher.observe(document.body, { childList: true, subtree: true });
    await page.getByRole("button", { name: "Open Alpha" }).click();
    await shellReaches(runtime, (s) => s.assistant === "Sheet");
    await settled(section() ?? document.body);
    watcher.disconnect();
    expect([flashes, phone() !== null]).toEqual([[], true]);

    await runtime.runPromise(Effect.flatMap(Shell, (m) => m.send({ type: "goBack" })));
    await shellReaches(runtime, (s) => s.assistant === "Bar");
    await expect.poll(() => dock() !== null).toBe(true);
    const bar = dock()?.getBoundingClientRect() ?? new DOMRect();
    const from = Math.round(bar.top + bar.height / 2);
    const x = Math.round(bar.left + bar.width / 2);
    const finger = (type: string, clientY: number) => (dock() ?? section())?.dispatchEvent(new PointerEvent(type, { bubbles: true, cancelable: true, clientX: x, clientY, pointerId: 21, pointerType: "touch", isPrimary: true, button: 0 }));
    finger("pointerdown", from);
    for (const y of [from - 20, 640, 520, 420]) finger("pointermove", y);
    finger("pointerup", 420);
    await shellReaches(runtime, (s) => s.assistant === "Sheet" || s.assistant === "Full");

    const field = page.getByRole("textbox", { name: "Ask Alpha" });
    await field.click();
    await runtime.runPromise(Effect.flatMap(Canvas, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.field === "Composer"))));
    await runtime.runPromise(Effect.flatMap(Canvas, (m) => m.send({ type: "resize", width: 390, height: 844, visible: 480 })));
    await page.viewport(390, 480);
    await runtime.runPromise(Effect.flatMap(Canvas, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.covered))));
    await field.fill("Who called me last?");
    await settled(section() ?? document.body);
    expect(Math.round(section()?.getBoundingClientRect().top ?? -1)).toBeGreaterThanOrEqual(0);
  });

  it(`Message actions fit a 390-point phone (spec/app/assistant/chats.md, "Story: Reuse words from a message"; spec/app/voice/output.md, "Story: Listen to a message, a note or a page")`, async () => {
    const { world } = await openPhoneChat([
      { id: "m1", role: "user", text: "What is on my schedule?" },
      { id: "m2", role: "assistant", text: "You have lunch with Ana at 12:30." },
    ]);
    await page.getByText("You have lunch with Ana at 12:30.").click();
    const menu = page.getByRole("menu", { name: "Message actions" });
    await expect.element(menu).toBeVisible();
    const row = menu.element();
    const items = [...row.querySelectorAll<HTMLElement>("[role='menuitem']")];
    const offered = items.map((item) => item.getAttribute("aria-label") ?? item.textContent?.trim() ?? "");
    const right = row.getBoundingClientRect().right;
    expect({
      forkInRow: offered.includes("New chat from here"),
      reply: offered.includes("Reply"),
      copy: offered.includes("Copy"),
      readAloud: offered.includes("Read aloud"),
      scrolls: row.scrollWidth > row.clientWidth + 1,
      outside: items.filter((item) => item.getBoundingClientRect().right > right + 1).length,
    }).toEqual({ forkInRow: false, reply: true, copy: true, readAloud: true, scrolls: false, outside: 0 });

    const story = 'spec/app/voice/output.md, "Story: Listen to a message, a note or a page"';
    const read = menu.getByRole("menuitem", { name: "Read aloud", exact: true });
    const stop = menu.getByRole("menuitem", { name: "Stop reading", exact: true });
    await expect.element(read).toHaveAttribute("data-story", story);
    await expect.element(read).toHaveAttribute("data-quint", "read");
    const playing = Promise.withResolvers<void>();
    world.voice.playbackHold = () => playing.promise;
    try {
      await read.click();
      await expect.poll(() => world.voice.sounding.size).toBe(1);
      expect(world.voice.played.map(({ text }) => text)).toEqual([expect.stringContaining("You have lunch with Ana")]);
      await expect.element(stop).toHaveAttribute("data-story", story);
      await expect.element(stop).toHaveAttribute("data-quint", "stop");
      await expect.element(stop).toHaveFocus();
      await stop.click();
      await expect.poll(() => world.voice.sounding.size).toBe(0);
      await expect.element(read).toHaveFocus();
      await expect.element(read).toHaveAttribute("data-quint", "read");
    } finally {
      playing.resolve();
    }
  });

  const openChatLog = async (prefix: string) => {
    const opened = await openPhoneChat(
      Array.from({ length: 14 }, (_, at) => ({
        id: `m-${at + 1}`,
        role: at % 2 === 0 ? "user" as const : "assistant" as const,
        text: `${prefix} ${at + 1}: enough text to wrap comfortably across two lines inside a compact mobile sheet.`,
      })),
    );
    const section = page.getByRole("region", { name: "Ask Alpha" }).element();
    const log = section.querySelector<HTMLElement>("[role='log']");
    if (!log) throw new Error("The conversation is missing");
    await settled(section);
    return { ...opened, section, log, fromEnd: () => log.scrollHeight - log.scrollTop - log.clientHeight };
  };

  const reopenSheet = async (runtime: Awaited<ReturnType<typeof openPhoneChat>>["runtime"], section: Element) => {
    await runtime.runPromise(Effect.flatMap(Shell, (m) => m.send({ type: "goBack" })));
    await expect.poll(() => section.getAttribute("data-alpha-detent")).toBe("bar");
    await runtime.runPromise(Effect.flatMap(Shell, (m) => m.send({ type: "raise", detent: "Sheet" })));
    await expect.poll(() => section.getAttribute("data-alpha-detent")).toBe("sheet");
    await settled(section);
  };

  // spec/app/assistant/dock.md, "Story: Type without losing the composer"; spec/app/assistant/dock.md, "A sheet keeps the share of the screen it was left at"; spec/app/assistant/chats.md, "The conversation keeps its newest message in view until the owner scrolls up from it"
  // spec/app/assistant/dock.md, "While the keyboard covers the composer, a sheet rests at least 300 points tall, and never taller than the full screen"
  it("Type and send from a short sheet (spec/app/assistant/dock.md, \"Story: Type without losing the composer\")", async () => {
    const { runtime, world, section, log, fromEnd } = await openChatLog("History line");
    const scrollToTop = async () => {
      const scrolled = new Promise<void>((done) => log.addEventListener("scroll", () => done(), { once: true }));
      log.scrollTop = 0;
      await scrolled;
    };
    await scrollToTop();
    expect(fromEnd()).toBeGreaterThan(120);

    await runtime.runPromise(Effect.flatMap(Dock, (m) => m.send({ type: "press", detent: "Sheet", now: 0 })));
    await runtime.runPromise(Effect.flatMap(Dock, (m) => m.send({ type: "drag" })));
    await runtime.runPromise(Effect.flatMap(Dock, (m) => m.send({ type: "release", direction: "Down", flick: false, height: 220, floor: 90, full: 844, now: 0 })));
    await expect.poll(() => Math.round(section.getBoundingClientRect().height)).toBeLessThanOrEqual(240);

    await page.getByRole("textbox", { name: "Message Alpha" }).click();
    await runtime.runPromise(Effect.flatMap(Canvas, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.field === "Composer"))));
    await page.viewport(390, 575);
    await runtime.runPromise(Effect.flatMap(Canvas, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.covered))));
    await expect.poll(() => Math.round(section.getBoundingClientRect().height)).toBeGreaterThanOrEqual(300);
    const typing = await settled(section);
    expect(Math.round(log.getBoundingClientRect().height)).toBeGreaterThanOrEqual(140);

    world.ask.holdAfterTools = true;
    await page.getByRole("textbox", { name: "Message Alpha" }).fill("Fresh compact check");
    await page.getByRole("button", { name: "Send" }).click();
    await expect.poll(() => world.ask.turns.size).toBe(1);
    await expect.poll(fromEnd).toBeLessThan(4);
    expect(await settled(section)).toBe(typing);
    await scrollToTop();
    for (const answer of world.ask.turns.values()) answer();
    await runtime.runPromise(Effect.flatMap(Conversation, (m) => Stream.runHead(Stream.filter(m.changes, (s) => s.turn.reply === "Complete"))));
    await expect.element(page.getByText("You said: Fresh compact check")).toBeInTheDocument();
    expect(log.scrollTop).toBe(0);
  });

  // spec/app/assistant/chats.md, "The conversation keeps its newest message in view until the owner scrolls up from it"
  it("Reopen keeps latest message or scrolled-up place", async () => {
    const { runtime, section, log, fromEnd } = await openChatLog("Reopen scroll line");
    await expect.poll(fromEnd).toBeLessThan(4);

    await reopenSheet(runtime, section);
    await expect.poll(fromEnd).toBeLessThan(4);

    const mid = Math.max(100, Math.round(log.scrollTop / 2));
    const scrolled = new Promise<void>((done) => log.addEventListener("scroll", () => done(), { once: true }));
    log.scrollTop = mid;
    await scrolled;
    await expect.poll(fromEnd).toBeGreaterThan(80);
    const keptTop = log.scrollTop;

    await reopenSheet(runtime, section);
    await expect.poll(() => Math.abs(log.scrollTop - keptTop)).toBeLessThan(4);
  });
});
