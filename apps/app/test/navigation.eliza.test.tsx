// @vitest-environment happy-dom
import { Effect } from "effect";
import { expect, it } from "vitest";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Tabs } from "../gen/app__browser.effect.vibe";
import { Machine as Inbox } from "../gen/app__inbox.effect.vibe";
import { Machine as Shell, showing } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import type { ScreenOperation } from "../src/assistant/screen-control.vibe";
import browser from "../src/browser/index.tsx";
import inbox from "../src/inbox/index.tsx";
import { button, fill, input, layOutNativePage, only, openOver, press, until } from "./alpha.tsx";
import { askProductivity, elizaOwner, enrolledPhone, finishTurn, onScreen, raiseConversation } from "./eliza/conversation.ts";
import { type Exchange, forward } from "./eliza/forward.ts";
import { postedScreen, receiptsOf, turnOf } from "./eliza/qa/observe.ts";
import { elizaWorld, phoneWorld } from "./eliza/world.vibe";
import { holdHomeRole, services } from "./fakes/scene.ts";

const owner = elizaOwner("navigation");

it.each([
  { prompt: "Could you open maps?", name: "Maps", view: "maps" },
  { prompt: "Could you open notes?", name: "Notes", view: "notes" },
  { prompt: "Could you open files?", name: "Files", view: "files" },
  { prompt: "Open my inbox", name: "Inbox", view: "inbox" },
  { prompt: "Could you open Telegram?", name: "Telegram", view: "telegram" },
  { prompt: "Could you open Slack?", name: "Slack", view: "slack" },
] as const)('Open $name through Ask Alpha (spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"; spec/app/shell/index.md, "Agent navigation shows an admitted app or Home, lowering Ask Alpha only where it would hide it")', async ({ prompt, name, view }) => {
  const mine = owner();
  const { alpha } = await openOver(elizaWorld(mine), only("home", "assistant", "notice", `view:${name}`));
  const chat = assistant.runtime(alpha);
  await raiseConversation(alpha, chat);
  await until(alpha, chat, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free" && !state.unsettled);
  await mine.script({ kind: "tool", name: "VIEWS", input: { view } }, prompt);
  await mine.script({ kind: "text", parts: [`[answer] Opening ${name}.`] }, prompt);
  await fill("Message Alpha", prompt);
  await onScreen(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");
  await until(alpha, alpha.runtime, Shell, (state) => showing(state, name));
  await finishTurn(alpha, chat);
}, 300_000);

async function openWithResident(name: "Browser" | "Inbox") {
  const mine = owner();
  const { world, enrollment } = enrolledPhone();
  holdHomeRole(world);
  if (name === "Browser") {
    layOutNativePage(new DOMRect(0, 64, 412, 700));
    world.browser.saved = { history: [], tabs: [], cur: "" };
  }
  const exchanges: Exchange[] = [];
  const { alpha } = await openOver(phoneWorld(world, {
    agent: forward(mine.agent.origin, mine.agent.token, exchanges),
    cloud: services(world).cloud,
  }), only("home", "assistant", "notice", `view:${name}`), world);
  await onScreen(() => {
    expect(document.querySelector('[role="status"][aria-label="Loading Alpha"]')).toBeNull();
    expect(button("Open conversation")).toBeDefined();
  });
  const ask = askProductivity(alpha, mine);
  const view = name.toLowerCase();
  const turns = (from: number) => exchanges.slice(from).filter(({ method, path }) => method === "POST" && path.endsWith("/messages/stream"));
  await ask(name === "Browser" ? "Could you open the browser?" : "Could you open Inbox?", `Opening ${name}.`, { name: "VIEWS", input: { view } });
  await onScreen(async () => {
    expect(turns(0).flatMap((turn) => turnOf(turn).actions.map(({ action }) => action))).toContain("VIEWS");
    const state = await alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
    expect(state.trail.at(-1)).toBe(name);
    expect(enrollment.journal.size).toBe(0);
  });
  const apply = async (prompt: string, operation: ScreenOperation) => {
    const mark = exchanges.length;
    await ask(prompt, "I can do that.", { name: "PROPOSE_DEVICE_ACTION", input: { operation } });
    await onScreen(() => {
      const [turn] = turns(mark);
      const screen = turn && postedScreen(turn);
      expect(screen?.view).toBe(view);
      expect(screen?.controls).toContainEqual(expect.objectContaining({ label: operation.label }));
      expect(receiptsOf(exchanges.slice(mark))).toEqual([expect.objectContaining({ operation: operation.type, outcome: "applied" })]);
      const entries = [...enrollment.journal.values()].filter((entry) => entry.operation === JSON.stringify(operation));
      expect(entries).toEqual([expect.objectContaining({ acknowledged: true })]);
    });
  };
  return { alpha, world, apply };
}

it('Edits, clears and cancels a blank address through the resident (spec/app/browser/address.md, "Story: Go where I typed"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { alpha, world, apply } = await openWithResident("Browser");
  const tabs = () => browser.runtime(alpha).runPromise(Effect.flatMap(Tabs, (machine) => machine.get()));
  await onScreen(async () => {
    expect(await tabs()).toMatchObject({ hydrated: true, layer: "Uncovered" });
    expect(button(/^Edit address/)).toBeDefined();
  });
  const { selected, open } = await tabs();
  expect(open).toEqual([selected]);
  await apply("Press Edit address", { type: "screen_press", label: "Edit address" });
  expect(input("Address")?.value).toBe("");
  await apply("Fill Address with orchid.invalid", { type: "screen_fill", label: "Address", value: "orchid.invalid" });
  expect(input("Address")?.value).toBe("orchid.invalid");
  await apply("Press Clear address", { type: "screen_press", label: "Clear address" });
  expect(input("Address")?.value).toBe("");
  await apply("Press Cancel editing", { type: "screen_press", label: "Cancel editing" });
  expect(input("Address")).toBeNull();
  expect(await tabs()).toMatchObject({ selected, open: [selected], layer: "Uncovered" });
  expect([...world.browser.tabs.values()].flatMap((tab) => tab.history)).toEqual([]);
  expect(world.browser.handedOff).toEqual([]);
}, 300_000);

it('Reads Sent through the resident without a mail write (spec/app/inbox/index.md, "Choosing a folder or a search reads its first page"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { alpha, world, apply } = await openWithResident("Inbox");
  const page = () => inbox.runtime(alpha).runPromise(Effect.flatMap(Inbox, (machine) => machine.get()));
  await onScreen(async () => {
    expect(await page()).toMatchObject({ selected: { folder: "Incoming" }, saved: false, list: { status: "Loaded" } });
    expect(button("Sent")?.disabled).toBe(false);
  });
  const before = await page();
  expect(before.selected.account).toBeGreaterThan(0);
  const mark = world.inbox.pageReads.length;
  await apply("Tap Sent", { type: "screen_press", label: "Sent" });
  await onScreen(async () => {
    const after = await page();
    expect(after.selected).toEqual({ account: before.selected.account, folder: "Sent", query: "" });
    expect(after.list.ticket).toBeGreaterThan(before.list.ticket);
    expect(after).toMatchObject({ saved: false, list: { status: "Loaded" }, pages: 1 });
    expect(document.querySelector('[data-alpha-subview="inbox-list"] [data-inbox-row]')?.textContent).toContain("Notes from me");
  });
  expect(world.inbox.pageReads.slice(mark)).toContainEqual({ query: "in:sent", cursor: null });
  expect(world.inbox.changes).toEqual([]);
}, 300_000);
