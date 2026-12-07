// @vitest-environment happy-dom
import { readTurnContext } from "@elizaos/agent";
import type { CalendarMutationReceipt } from "@elizaos/plugin-calendar-client";
import { owned, said } from "@repo/eliza-harness";
import { Effect } from "effect";
import { afterEach, beforeAll, expect, it, vi } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Chats } from "../gen/app__assistant__chats.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Reply } from "../gen/app__assistant__reply.effect.vibe";
import { Machine as Calendar } from "../gen/app__calendar.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import type { View } from "../gen/app__shell.ts";
import { type Mount, allMounts } from "../src/areas.ts";
import assistant from "../src/assistant/index.tsx";
import calendar from "../src/calendar/index.tsx";
import { dateOfDay } from "../src/calendar/selection.ts";
import { SURFACE_VIEWS } from "../src/surface.ts";
import { button, closeAll, drawn, fill, goHome, heard, layOutNativePage, openOver, press, typeInto, underAct, until } from "./alpha.tsx";
import { finishTurn, onScreen, turnId } from "./eliza/conversation.ts";
import { type Exchange, forward } from "./eliza/forward.ts";
import { seededWorld } from "./eliza/qa/fixture.ts";
import { elizaWorld, phoneWorld } from "./eliza/world.vibe";

let elizaHandle: Awaited<ReturnType<typeof owned>>;

underAct();
beforeAll(async () => {
  // spec/app/assistant/index.md, "Story: Ask Alpha something": sign in against the real eliza harness for production Assistant.
  elizaHandle = await owned("assistant");
}, 600_000);
afterEach(closeAll);

function transcriptLines() {
  return Array.from(
    document.querySelectorAll("section[aria-label='Ask Alpha'] [role=log] article"),
    (article) => article.querySelector("span:not([aria-hidden])")?.textContent,
  );
}

// spec/app/assistant/index.md, "Story: Ask Alpha something"; spec/app/assistant/index.md, "Story: Stop a reply"
it("Ask Alpha production assistant talks to eliza's agent and stops a stalled turn (spec/app/assistant/index.md, \"Story: Ask Alpha something\")", async () => {
  const productionMount: Mount[] = [{ at: "assistant", load: () => import("../src/assistant/index.tsx") }];
  const { alpha } = await openOver(elizaWorld(elizaHandle), productionMount);
  const runtime = assistant.runtime(alpha);
  await until(alpha, runtime, Conversation, (s) => s.ready);
  await until(alpha, runtime, Composer, (s) => s.binding.owner > 0 && s.slot === "Open");

  await elizaHandle.script({ kind: "text", parts: ["[answer] Hello ", "from ", "Ask Alpha."] }, "Say hello.");
  await fill("Message Alpha", "Say hello.");
  await vi.waitFor(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");
  await until(alpha, runtime, Chats, (s) => s.chosen > 0 && s.page.status === "Loaded");
  await until(alpha, runtime, Conversation, (s) => s.turn.reply === "Complete");
  await until(alpha, runtime, Reply, (s) => s.status === "Settled");
  expect(transcriptLines()).toEqual(["Say hello.", "Hello from Ask Alpha."]);
  expect([button("Earlier"), button("Later")]).toEqual([undefined, undefined]);

  await elizaHandle.script({ kind: "stall", first: "[answer] Thinking" }, "Take your time.");
  await fill("Message Alpha", "Take your time.");
  await vi.waitFor(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");
  await until(alpha, runtime, Conversation, (s) => s.turn.reply === "Streaming");
  expect(button("Send")).toBeUndefined();
  await press("Stop reply");
  await until(alpha, runtime, Conversation, (s) => s.turn.reply === "Stopped" && s.check !== "Aborting" && s.recheck.status !== "Loading");
  await until(alpha, runtime, Chats, (s) => s.page.status === "Loaded");
  expect(transcriptLines()).toContain("Take your time.");
}, 300_000);

const initialObservation = {
  Home: { role: "button", label: "Notes" },
  Phone: { role: "tab", label: "Keypad" },
  Messages: { role: "button", label: "Search messages" },
  Inbox: { role: "button", label: "Search email" },
  Telegram: "sensitive",
  Slack: "sensitive",
  Calendar: { role: "button", label: "New event" },
  Clock: { role: "tab", label: "Alarms" },
  Reminders: { role: "button", label: "New list" },
  Browser: { role: "button", label: "Menu" },
  Camera: { role: "button", label: "Take photo" },
  Photos: { role: "tab", label: "Albums" },
  Maps: { role: "field", label: "Search Maps" },
  Notes: { role: "button", label: "Notes options" },
  Contacts: { role: "button", label: "New contact" },
  Files: { role: "button", label: "All files" },
  Workflows: { role: "button", label: "Filter workflows" },
  Wallet: { role: "tab", label: "Crypto" },
  Settings: { role: "button", label: "Privacy" },
} as const satisfies Record<View | "Home", { readonly role: "button" | "field" | "tab"; readonly label: string } | "sensitive">;

it('Sends the initial launcher screens as observations (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async ({ onTestFinished }) => {
  layOutNativePage(new DOMRect(0, 64, 412, 700));
  const mine = elizaHandle;
  const world = seededWorld();
  const now = world.now;
  const eventTitle = `Calendar observation meeting ${now}`;
  const key = `launcher-observation-${now}`;
  const { receipt } = await mine.agentSays<{ receipt: CalendarMutationReceipt }>("/api/lifeops/calendar/events", {
    title: eventTitle,
    startAt: new Date(now).toISOString(),
    endAt: new Date(now + 3_600_000).toISOString(),
    idempotencyKey: key,
  });
  onTestFinished(async () => {
    const query = new URLSearchParams({
      calendarId: receipt.source.calendarId,
      grantId: receipt.source.grantId,
      expectedProviderVersion: receipt.providerVersion,
      idempotencyKey: `${key}-remove`,
      cancellationMode: "remove_private_copy",
    });
    const url = `${mine.agent.origin}/api/lifeops/calendar/events/${encodeURIComponent(receipt.eventId)}?${query}`;
    expect(await said<unknown>(url, { method: "DELETE", headers: { authorization: `Bearer ${mine.agent.token}` } })).toMatchObject({ deleted: true });
  });
  world.settings.roles = world.settings.roles.map((role) => role.role === "home" ? { ...role, held: true, holders: ["ai.alphacompute.alphaphone"] } : role);
  const exchanges: Exchange[] = [];
  const { alpha } = await openOver(phoneWorld(world, {
    agent: forward(mine.agent.origin, mine.agent.token, exchanges), cloud: forward(mine.cloud.local, mine.key.token),
  }), allMounts);
  const chat = assistant.runtime(alpha);
  await onScreen(() => {
    expect(document.querySelector("main[data-alpha-launcher] [data-alpha-home-layer]")).not.toBeNull();
    expect(document.querySelector('[role="status"][aria-label="Loading Alpha"]')).toBeNull();
  }, 60_000);
  const composer = () => [...document.querySelectorAll<HTMLTextAreaElement>("textarea[data-alpha-composer]:not(:disabled)")]
    .find((field) => field.closest("[inert], [hidden]") === null);
  const shownDay = () => calendar.runtime(alpha).runSync(Effect.flatMap(Calendar, (machine) => machine.get())).anchor;
  for (const view of ["Home", ...SURFACE_VIEWS] as const) {
    const expected = initialObservation[view];
    if (view !== "Home") {
      await goHome(alpha);
      await drawn(() => alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view }))));
      await onScreen(() => {
        const page = document.querySelector(`[data-alpha-view="${view}"]`);
        expect(page, view).not.toBeNull();
        if (view === "Calendar") expect(page?.textContent, view).toContain(eventTitle);
        if (typeof expected === "object") {
          const controls = [...page?.querySelectorAll("button,input,[role=tab]") ?? []];
          expect(controls.some((control) => heard(control) === expected.label), view).toBe(true);
        }
      });
    }
    await onScreen(async () => {
      const { ready, observing, context } = await chat.runPromise(Effect.flatMap(Conversation, (machine) => machine.get()));
      expect([ready, observing, context.showing.tag === "App" ? context.showing.view : "Home", context.sensitive], view)
        .toEqual([true, true, view, expected === "sensitive"]);
      if (view === "Calendar") {
        expect(context.day, view).toBeGreaterThan(0);
        expect(context.day, view).toBe(shownDay());
      }
    });
    const stage = await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.get()));
    if (stage.assistant === "Bar") {
      await onScreen(() => expect(button("Open Alpha") ?? button("Open conversation"), view).toBeDefined());
      await press(button("Open Alpha") === undefined ? "Open conversation" : "Open Alpha");
    }
    await onScreen(async () => {
      const { binding, slot, away, unsettled } = await chat.runPromise(Effect.flatMap(Composer, (machine) => machine.get()));
      expect([binding.owner > 0, slot, away, unsettled], view).toEqual([true, "Open", "Free", false]);
      expect(composer() ?? button("Type"), view).toBeDefined();
    });
    const prompt = `What is visible in ${view}?`;
    const since = exchanges.length;
    const before = await turnId(chat);
    if (composer() === undefined) await press("Type");
    await onScreen(() => expect(composer(), view).toBeDefined());
    await drawn(() => {
      const field = composer();
      if (field === undefined) throw new Error(`Ask Alpha closed before typing in ${view}`);
      typeInto(field, prompt);
    });
    const posted = () => exchanges.slice(since).find(({ method, path }) => method === "POST" && path.endsWith("/messages/stream"));
    const privateScreen = expected === "sensitive";
    const send = () => document.querySelector<HTMLButtonElement>("[data-alpha-assistant-host] button[aria-label='Send']");
    await onScreen(() => expect(send()?.disabled, view).toBe(privateScreen));
    if (!privateScreen) await mine.script({ kind: "text", parts: ["[answer] Ready."] }, prompt);
    await drawn(() => {
      const submitted = send();
      if (submitted === null) throw new Error(`Ask Alpha closed before sending in ${view}`);
      submitted.click();
    });
    if (privateScreen) {
      expect([await turnId(chat), posted()], view).toEqual([before, undefined]);
      await drawn(() => {
        const field = composer();
        if (field !== undefined) typeInto(field, "");
      });
      continue;
    }
    await onScreen(() => expect(posted(), view).toBeDefined());
    const request: unknown = JSON.parse(posted()?.asked ?? "null");
    const metadata = request !== null && typeof request === "object" && "metadata" in request ? request.metadata : undefined;
    const { observation, screen } = readTurnContext({ content: { metadata } });
    expect.soft(request, view).toMatchObject({ text: prompt });
    expect.soft(observation, view).toMatchObject({ view: view.toLowerCase(), sensitive: expected === "withheld" });
    expect.soft(observation?.revision, view).toBeTypeOf("number");
    if (view === "Calendar") expect.soft(observation?.calendarDay?.date, view).toBe(dateOfDay(shownDay()));
    if (expected === "withheld") {
      expect.soft(metadata, view).not.toHaveProperty("screen");
    } else {
      expect.soft(screen, view).toMatchObject({ view: view.toLowerCase(), revision: observation?.revision });
      expect.soft(screen?.controls.map(({ role, label }) => ({ role, label })), view).toContainEqual(expected);
      expect.soft(screen?.controls.map(({ label }) => label), view).not.toContain("Message Alpha");
      if (view === "Wallet") expect.soft(screen, view).toMatchObject({
        layer: "wallet-sections",
        text: "Wallet sections",
        controls: [{ role: "tab", label: "Crypto", value: "selected" }, { role: "tab", label: "Passes & Cards" }],
      });
    }
    await finishTurn(alpha, chat, before);
  }
}, 300_000);
