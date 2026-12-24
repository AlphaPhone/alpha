// @vitest-environment happy-dom
// spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists"; spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"; spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"; spec/app/reminders/recurrence.md, "Story: Repeat reminders cleanly across months and leap years"
import type { AndroidReminderCancelInput, AndroidReminderTarget } from "@elizaos/os-bridges";
import type { ReminderItemRecord, ReminderListRecord, RemindersSnapshot } from "@repo/launcher-records";
import { HttpClient, HttpClientResponse } from "effect/http";
import { Clock, Effect, Layer, Schema } from "effect";
import { TestClock } from "effect/testing";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import * as RemindersMachine from "../gen/app__reminders.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import * as AlertsMachine from "../gen/app__reminders__alerts.effect.vibe";
import * as EditorMachine from "../gen/app__reminders__editor.effect.vibe";
import { Machine as Editor } from "../gen/app__reminders__editor.effect.vibe";
import { Machine as Listing } from "../gen/app__workflows__list.effect.vibe";
import { Machine as Toasts } from "../gen/app__notices__toasts.effect.vibe";
import { at } from "../src/areas.ts";
import home from "../src/home/index.tsx";
import { agentAt } from "../src/platform/agent.vibe";
import { cloudAt } from "../src/platform/cloud.vibe";
import { pagePlatform } from "../src/platform/platform.vibe";
import { PhoneReminders, RemindersUnread } from "../src/platform/reminders.vibe";
import { syncAlertsWithSnapshot } from "../src/reminders/alerts.vibe";
import alertOverlayArea from "../src/reminders/alertOverlay.tsx";
import { agentReminderLists } from "../src/reminders/agent.vibe";
import { beginEditReminder, updateEditorDraft } from "../src/reminders/editor.vibe";
import remindersArea from "../src/reminders/index.tsx";
import { advanceDueDate, civilDateAt, dueInstantMs, formatCivilDate, formatRelativeDue, quickDatePresets, snoozeTargetMs } from "../src/reminders/recurrence.ts";
import {
  clearCompletedReminders,
  createReminderItem,
  createReminderList,
  deleteReminderItem,
  deleteReminderList,
  saveReminderDraft,
  snoozeReminderItem,
  syncRemindersNow,
  toggleReminderComplete,
  updateReminderList,
} from "../src/reminders/reminders.vibe";
import { RemindersShelf } from "../src/reminders/shelf.vibe";
import {
  computeSmartCounts,
  DEFAULT_LIST_ID,
  defaultSnapshot,
} from "../src/reminders/store.ts";
import workflows from "../src/workflows/index.tsx";
import { button, closeAll, drawn, fill, hardware, input, later, only, openOver, press, pressOnTop, typeInto, underAct, until } from "./alpha.tsx";
import { memoryIndexedDB } from "./fakes/indexeddb.ts";
import { plugIn } from "./fakes/phone.ts";
import { scene } from "./fakes/scene.ts";

underAct();

/** The buttons a person is offered under `name`, outside a Home layer that is set aside. */
const offered = (name: string) => [...document.querySelectorAll("button")]
  .filter((found) => !found.closest("[data-alpha-home-layer][inert]") && (found.getAttribute("aria-label") ?? found.textContent) === name && !found.disabled);

/** The field a visible label names. */
const labelled = (name: string) => {
  const label = [...document.querySelectorAll("label")].find((found) => found.textContent === name);
  const field = label === undefined ? null : document.getElementById(label.htmlFor);
  return field instanceof HTMLInputElement ? field : undefined;
};

interface AgentRecorder {
  snapshot: RemindersSnapshot;
  refuseWrites?: number;
  readsOffline?: boolean;
  completionAnswers?: Promise<void>;
  readonly calls: { readonly method: string; readonly path: string; readonly query: string; readonly key: string | undefined; readonly body: Record<string, unknown> }[];
}

function deleteKey(recorder: AgentRecorder, target: string, mode?: "reassign" | "cascade") {
  const calls = recorder.calls.filter((call) => call.method === "DELETE" && call.path === `/api/alpha/reminders/${target}`);
  expect(calls).toHaveLength(1);
  expect(calls[0].key).toBeUndefined();
  const params = new URLSearchParams(calls[0].query);
  expect([...params.keys()].sort()).toEqual(mode === undefined ? ["idempotencyKey"] : ["idempotencyKey", "mode"]);
  expect(params.get("mode")).toBe(mode ?? null);
  const key = params.get("idempotencyKey");
  expect(key).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  return key;
}

function makeFakeAgentReminders(initialNowMs: number, held: readonly ReminderItemRecord[] = []): { readonly recorder: AgentRecorder; readonly layer: Layer.Layer<HttpClient.HttpClient> } {
  const recorder: AgentRecorder = {
    snapshot: { ...defaultSnapshot(initialNowMs), items: [...held] },
    calls: [],
  };
  const layer = Layer.succeed(
    HttpClient.HttpClient,
    HttpClient.make((request, url) => Effect.andThen(Effect.suspend(() => {
      const waiting = url.pathname.endsWith("/complete") ? recorder.completionAnswers : undefined;
      return waiting === undefined ? Effect.void : Effect.promise(() => waiting);
    }), Effect.sync(() => {
      const path = url.pathname;
      const method = request.method;
      const rawBody = request.body._tag === "Uint8Array" ? new TextDecoder().decode(request.body.body) : "";
      const parsed = rawBody ? JSON.parse(rawBody) as Record<string, unknown> : {};
      recorder.calls.push({ method, path, query: url.search, key: request.headers["idempotency-key"], body: parsed });

      if (path === "/api/health") {
        return HttpClientResponse.fromWeb(request, new Response(JSON.stringify({ ready: true }), { status: 200, headers: { "content-type": "application/json" } }));
      }
      if (path === "/api/auth/me" && method === "GET") {
        return HttpClientResponse.fromWeb(request, Response.json({ identity: { id: "local-agent", kind: "owner" }, access: { role: "OWNER", mode: "local" } }));
      }
      if (recorder.refuseWrites !== undefined && method !== "GET" && path.startsWith("/api/alpha/reminders")) {
        return HttpClientResponse.fromWeb(request, Response.json({ error: "reminders_unavailable" }, { status: recorder.refuseWrites }));
      }
      if (method === "DELETE" && path.startsWith("/api/alpha/reminders/") && (request.body._tag !== "Empty" || request.headers["idempotency-key"] !== undefined)) {
        return HttpClientResponse.fromWeb(request, Response.json({ code: "RouteRefused" }, { status: 404 }));
      }
      if (path === "/api/alpha/reminders" && method === "GET") {
        if (recorder.readsOffline) return HttpClientResponse.fromWeb(request, Response.json({ error: "offline" }, { status: 503 }));
        return HttpClientResponse.fromWeb(request, new Response(JSON.stringify(recorder.snapshot), { status: 200, headers: { "content-type": "application/json" } }));
      }
      if (path === "/api/alpha/reminders/lists" && method === "POST") {
        const list = parsed as unknown as ReminderListRecord;
        recorder.snapshot = { ...recorder.snapshot, version: recorder.snapshot.version + 1, lists: [...recorder.snapshot.lists, list] };
        return HttpClientResponse.fromWeb(request, new Response(JSON.stringify(list), { status: 200, headers: { "content-type": "application/json" } }));
      }
      if (path.startsWith("/api/alpha/reminders/lists/") && method === "PATCH") {
        const id = decodeURIComponent(path.slice("/api/alpha/reminders/lists/".length));
        const list = parsed as unknown as ReminderListRecord;
        recorder.snapshot = { ...recorder.snapshot, version: recorder.snapshot.version + 1, lists: recorder.snapshot.lists.map((l) => (l.id === id ? list : l)) };
        return HttpClientResponse.fromWeb(request, new Response(JSON.stringify(list), { status: 200, headers: { "content-type": "application/json" } }));
      }
      if (path.startsWith("/api/alpha/reminders/lists/") && method === "DELETE") {
        const id = decodeURIComponent(path.slice("/api/alpha/reminders/lists/".length));
        const mode = url.searchParams.get("mode");
        recorder.snapshot = {
          ...recorder.snapshot,
          version: recorder.snapshot.version + 1,
          lists: recorder.snapshot.lists.filter((l) => l.id !== id),
          items: mode === "cascade"
            ? recorder.snapshot.items.filter((i) => i.listId !== id)
            : recorder.snapshot.items.map((i) => (i.listId === id ? { ...i, listId: DEFAULT_LIST_ID } : i)),
        };
        return HttpClientResponse.fromWeb(request, new Response(JSON.stringify({ ok: true }), { status: 200, headers: { "content-type": "application/json" } }));
      }
      if (path === "/api/alpha/reminders/items" && method === "POST") {
        const item = parsed as unknown as ReminderItemRecord;
        recorder.snapshot = { ...recorder.snapshot, version: recorder.snapshot.version + 1, items: [...recorder.snapshot.items, item] };
        return HttpClientResponse.fromWeb(request, new Response(JSON.stringify(item), { status: 200, headers: { "content-type": "application/json" } }));
      }
      if (path.startsWith("/api/alpha/reminders/items/") && method === "PATCH") {
        const id = decodeURIComponent(path.slice("/api/alpha/reminders/items/".length));
        recorder.snapshot = {
          ...recorder.snapshot,
          version: recorder.snapshot.version + 1,
          items: recorder.snapshot.items.map((i) => (i.id === id ? { ...i, ...parsed, revision: i.revision + 1 } : i)),
        };
        return HttpClientResponse.fromWeb(request, new Response(JSON.stringify({ ok: true }), { status: 200, headers: { "content-type": "application/json" } }));
      }
      if (path.startsWith("/api/alpha/reminders/items/") && method === "DELETE") {
        const id = decodeURIComponent(path.slice("/api/alpha/reminders/items/".length));
        recorder.snapshot = { ...recorder.snapshot, version: recorder.snapshot.version + 1, items: recorder.snapshot.items.filter((i) => i.id !== id) };
        return HttpClientResponse.fromWeb(request, new Response(JSON.stringify({ ok: true }), { status: 200, headers: { "content-type": "application/json" } }));
      }
      if (path.startsWith("/api/alpha/reminders/items/") && method === "POST") {
        const suffix = path.slice("/api/alpha/reminders/items/".length);
        const [rawId, action] = suffix.split("/");
        const id = decodeURIComponent(rawId ?? "");
        if (action === "complete") {
          const item = (parsed.item as ReminderItemRecord | undefined);
          recorder.snapshot = {
            ...recorder.snapshot,
            version: recorder.snapshot.version + 1,
            items: recorder.snapshot.items.map((i) => (i.id === id ? { ...(item ?? { ...i, completed: true }), revision: i.revision + 1 } : i)),
          };
        } else if (action === "reopen") {
          recorder.snapshot = {
            ...recorder.snapshot,
            version: recorder.snapshot.version + 1,
            items: recorder.snapshot.items.map((i) => (i.id === id ? { ...i, completed: false, completedAtMs: null, revision: i.revision + 1 } : i)),
          };
        } else if (action === "restore") {
          const prior = parsed.item as ReminderItemRecord | undefined;
          const current = recorder.snapshot.items.find((item) => item.id === id);
          if (!prior || !current || prior.id !== id || current.revision !== prior.revision + 1) {
            return HttpClientResponse.fromWeb(request, Response.json({ error: "reminder_completion_changed" }, { status: 409 }));
          }
          const relink = current.dueDate !== null && current.agentTaskId === null;
          const item = { ...prior, revision: current.revision + (relink ? 2 : 1), agentTaskId: relink ? "restored-task" : current.agentTaskId };
          recorder.snapshot = {
            ...recorder.snapshot,
            version: recorder.snapshot.version + 1,
            items: recorder.snapshot.items.map((i) => (i.id === id ? item : i)),
          };
          return HttpClientResponse.fromWeb(request, Response.json({ item, snapshot: recorder.snapshot }));
        } else if (action === "snooze") {
          const untilMs = Number(parsed.untilMs ?? parsed.snoozedUntilMs ?? 0);
          recorder.snapshot = {
            ...recorder.snapshot,
            version: recorder.snapshot.version + 1,
            items: recorder.snapshot.items.map((i) => (i.id === id ? { ...i, snoozedUntilMs: untilMs, notifiedAtMs: null, revision: i.revision + 1 } : i)),
          };
        }
        return HttpClientResponse.fromWeb(request, new Response(JSON.stringify({ ok: true }), { status: 200, headers: { "content-type": "application/json" } }));
      }
      return HttpClientResponse.fromWeb(request, new Response(JSON.stringify({}), { status: 200, headers: { "content-type": "application/json" } }));
    }))),
  );
  return { recorder, layer };
}

const withReminders = [
  ...only("home", "notice", "view:Workflows"),
  at("view:Reminders", () => Promise.resolve({ default: remindersArea })),
  at("overlay", () => Promise.resolve({ default: alertOverlayArea })),
];

interface ArmedCall {
  readonly id: string;
  readonly at: number;
  readonly occurrenceId: string;
}

function makePlatform(nowMs: number, agentHttp: Layer.Layer<HttpClient.HttpClient>, armed?: ArmedCall[]) {
  const clock = Layer.provideMerge(Layer.effectDiscard(TestClock.setTime(nowMs)), TestClock.layer());
  const base = pagePlatform(
    Layer.provide(agentAt("http://agent.test"), agentHttp),
    Layer.provide(cloudAt("http://cloud.test"), agentHttp),
  );
  const withClock = Layer.provideMerge(base, clock);
  if (!armed) return withClock;
  const receipts = new Map<string, string>();
  const fakePhoneReminders = Layer.succeed(PhoneReminders, {
    present: true,
    schedule: (input) => Effect.sync(() => {
      armed.push({ id: input.id, at: input.at, occurrenceId: crypto.randomUUID() });
      return { id: input.id, status: "scheduled", at: input.at, mode: "inexact", message: "" };
    }),
    cancel: (input) => Effect.suspend(() => {
      const bound = receipts.get(input.operationId);
      if (bound !== undefined && bound !== input.bindingHash) return Effect.fail(new RemindersUnread({ cause: "Reminder operation binding changed" }));
      receipts.set(input.operationId, input.bindingHash);
      armed.splice(0, armed.length, ...armed.filter(({ occurrenceId }) => occurrenceId !== input.target.occurrenceId));
      return Effect.succeed({ id: input.id, status: "cancelled" as const, mode: "inexact" as const, message: "" });
    }),
    list: () => Effect.sync(() => ({
      notificationsEnabled: true,
      reminders: armed.map(({ id, at: ringsAt, occurrenceId }) => ({
        id, title: id, body: "", occurrenceId, createdAt: nowMs, at: ringsAt, dueAt: ringsAt, alertMinutes: 0,
        target: { sourceId: id, sourceRevision: "1", reminderId: id, occurrenceId, revision: "1" },
        status: "scheduled" as const, mode: "inexact" as const, history: [],
      })),
    })),
    operate: () => Effect.succeed({ status: "unknown" as const }),
    pendingTap: () => Effect.succeed({}),
    consumeTap: () => Effect.void,
  });
  return Layer.provideMerge(fakePhoneReminders, withClock);
}

afterEach(async () => {
  await closeAll();
});

describe("Reminders recurrence laws", () => {
  // spec/app/reminders/recurrence.md, "Story: Repeat reminders cleanly across months and leap years"
  it("advances daily, weekday, weekend, weekly, two-weekly, monthly, three- and six-monthly (clamped) and yearly (leap-clamped) dates strictly later", () => {
    expect(advanceDueDate("2026-05-01", "daily")).toBe("2026-05-02");
    expect(advanceDueDate("2026-05-01", "weekdays")).toBe("2026-05-04");
    expect(["2026-05-01", "2026-05-02", "2026-05-03"].map((date) => advanceDueDate(date, "weekends"))).toEqual(["2026-05-02", "2026-05-03", "2026-05-09"]);
    expect(advanceDueDate("2026-05-01", "weekly")).toBe("2026-05-08");
    expect(advanceDueDate("2026-12-25", "biweekly")).toBe("2027-01-08");
    expect(advanceDueDate("2026-01-31", "monthly")).toBe("2026-02-28");
    expect(advanceDueDate("2026-11-30", "quarterly")).toBe("2027-02-28");
    expect(advanceDueDate("2026-08-31", "halfyearly")).toBe("2027-02-28");
    expect(advanceDueDate("2024-01-31", "monthly")).toBe("2024-02-29");
    expect(advanceDueDate("2024-02-29", "yearly")).toBe("2025-02-28");
    expect(advanceDueDate("2027-02-28", "yearly")).toBe("2028-02-28");
    expect(formatRelativeDue("2026-05-01", 540, dueInstantMs("2026-05-01", 480)!, false)).toContain("Today");
    // spec/app/reminders/index.md, "A dated reminder with no time comes due at nine in the morning of its date"
    expect(dueInstantMs("2026-05-01", null)).toBe(new Date(2026, 4, 1, 9, 0).getTime());
  });
});

describe("Reminders full journeys", () => {
  const baseNow = Date.UTC(2026, 4, 15, 13, 0, 0);

  async function launchReminders(
    nowMs: number,
    optionsOrHeld?:
      | readonly ReminderItemRecord[]
      | ((recorder: AgentRecorder) => void)
      | { readonly armed?: ArmedCall[]; readonly seed?: (snap: RemindersSnapshot) => RemindersSnapshot },
  ) {
    const held: readonly ReminderItemRecord[] = Array.isArray(optionsOrHeld) ? optionsOrHeld : [];
    const options = typeof optionsOrHeld === "object" && !Array.isArray(optionsOrHeld)
      ? optionsOrHeld as { readonly armed?: ArmedCall[]; readonly seed?: (snap: RemindersSnapshot) => RemindersSnapshot }
      : undefined;
    const world = { ...scene(), now: nowMs };
    const { recorder, layer: agentHttp } = makeFakeAgentReminders(world.now, held);
    if (typeof optionsOrHeld === "function") optionsOrHeld(recorder);
    if (options?.seed) recorder.snapshot = options.seed(recorder.snapshot);
    const platform = makePlatform(world.now, agentHttp, options?.armed);
    const opened = await openOver(platform, withReminders);
    const runtime = remindersArea.runtime(opened.alpha);
    const currentShell = await opened.alpha.runtime.runPromise(Effect.flatMap(Shell, (m) => m.get()));
    if (currentShell.trail.at(-1) !== "Reminders") {
      await until(opened.alpha, home.runtime(opened.alpha), Home, (s) => s.tiles.load.status === "Loaded");
      await press("Reminders");
    }
    await until(opened.alpha, opened.alpha.runtime, Shell, (s) => s.trail.at(-1) === "Reminders");
    await until(opened.alpha, runtime, RemindersMachine.Machine, (s) => s.sync.status === "Loaded");
    const storeView = () => runtime.runSync(Effect.map(RemindersShelf, (service) => service.store.snapshot()));
    const writeId = () => runtime.runPromise(RemindersMachine.Machine.use((m) => Effect.map(m.get(), (s) => s.write.id)));
    const waitConfirmedAfter = async (prevId: number) => {
      await until(opened.alpha, runtime, RemindersMachine.Machine, (s) => s.write.id > prevId && s.write.outcome === "Confirmed");
    };
    const bulkReview = () => ({
      owner: runtime.runSync(RemindersMachine.Machine.use((m) => Effect.map(m.get(), (s) => s.owner))),
      snapshot: storeView().snapshot,
    });
    return { world, recorder, platform, ...opened, runtime, storeView, writeId, waitConfirmedAfter, bulkReview };
  }

  // spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists": Workflows' More options also opens a phone reminder
  it("opens a phone reminder from Workflows' More options", async () => {
    const world = { ...scene(), now: baseNow };
    const { layer: agentHttp } = makeFakeAgentReminders(world.now);
    const platform = makePlatform(world.now, agentHttp);
    const { alpha } = await openOver(platform, withReminders);
    const runtime = remindersArea.runtime(alpha);
    await until(alpha, home.runtime(alpha), Home, (s) => s.tiles.load.status === "Loaded");
    await press("Workflows");
    await until(alpha, workflows.runtime(alpha), Listing, (s) => s.owner > 0);
    await press("Add to Workflows");
    expect(button(/^Phone reminder/)).toBeUndefined();
    await press("More options");
    await press(/^Phone reminder/);
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.sync.status === "Loaded");
    await until(alpha, runtime, Editor, (s) => s.open);
    await press("Back");
    await until(alpha, runtime, Editor, (s) => !s.open);
  });

  it("organizes smart lists, custom lists (rename + reassign/cascade delete), search and editor creation", async () => {
    const { alpha, world, recorder, runtime, storeView, writeId, waitConfirmedAfter, bulkReview } = await launchReminders(baseNow);
    // spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists": empty overview omits zero-count smart cards and empty list chrome
    expect(document.querySelector('section[aria-label="Smart lists"]')).toBeNull();
    expect(document.body.textContent).not.toContain("My Lists");
    expect(document.body.textContent).toContain("No reminders");

    const today = formatCivilDate(civilDateAt(world.now));
    let prev = await writeId();
    const work = await runtime.runPromise(createReminderList("Work", "green", "work"));
    expect(work?.name).toBe("Work");
    await waitConfirmedAfter(prev);

    prev = await writeId();
    const errands = await runtime.runPromise(createReminderList("Errands", "amber", "shopping"));
    await waitConfirmedAfter(prev);

    prev = await writeId();
    await runtime.runPromise(updateReminderList(work!.id, "Deep Work", "violet", "bolt"));
    await waitConfirmedAfter(prev);

    // spec/app/reminders/index.md, "Back from an open list returns to the overview before leaving Reminders, and leaving the app resets the overview"
    await press(/^Deep Work/);
    expect({ backs: offered("Back").length, overview: document.querySelector("[data-reminders-overview]") }).toEqual({ backs: 1, overview: null });
    await drawn(() => alpha.back());
    expect(document.querySelector("[data-reminders-overview]")).toBeTruthy();

    prev = await writeId();
    const dueItem = await runtime.runPromise(createReminderItem({
      listId: work!.id,
      title: "Ship Alpha Reminders",
      notes: "Verify proofs and UI polish",
      dueDate: today,
      dueMinute: 23 * 60,
      recurrence: "daily",
      priority: "high",
    }));
    await waitConfirmedAfter(prev);

    prev = await writeId();
    await runtime.runPromise(createReminderItem({
      listId: errands!.id,
      title: "Buy coffee beans",
      dueDate: formatCivilDate(civilDateAt(world.now - 2 * 86_400_000)),
      priority: "low",
    }));
    await waitConfirmedAfter(prev);

    // spec/app/reminders/index.md, "Smart-list counts stay mathematically consistent across Overdue, Today, Scheduled, All and Completed"
    const counts = computeSmartCounts(storeView().snapshot.items, storeView().hiddenIds, world.now);
    expect(counts.OverdueView).toBe(1);
    expect(counts.TodayView).toBe(2);
    expect(counts.ScheduledView).toBe(2);
    expect(counts.AllView).toBe(2);
    expect(counts.CompletedView).toBe(0);

    // spec/app/reminders/index.md, "Smart-list counts stay mathematically consistent across Overdue, Today, Scheduled, All and Completed": a reminder whose time today has come is overdue on the screen
    const at = new Date(world.now);
    prev = await writeId();
    await runtime.runPromise(createReminderItem({ listId: errands!.id, title: "Call the bank", dueDate: today, dueMinute: Math.max(0, at.getHours() * 60 + at.getMinutes() - 30) }));
    await waitConfirmedAfter(prev);
    const tiles = Object.fromEntries([...document.querySelectorAll('section[aria-label="Smart lists"] button')].map((tile) => {
      const match = /^(.+?)(\d+)$/.exec(tile.textContent?.trim() ?? "");
      return [match?.[1]?.trim() ?? "", Number(match?.[2])];
    }));
    expect(tiles).toEqual({ Overdue: 2, Today: 3, Scheduled: 3, All: 3 });
    await press(/^Overdue\d+$/);
    expect({ backs: offered("Back").length, overview: document.querySelector("[data-reminders-overview]") }).toEqual({ backs: 1, overview: null });
    expect(document.body.textContent).toContain("Call the bank");
    await press("Back");
    expect(document.querySelector("[data-reminders-overview]")).toBeTruthy();

    // spec/app/reminders/index.md, "Switching smart views, custom lists, sort, filter, search and item selection keeps every reference valid": live search across notes
    await fill("Search reminders", "proofs");
    expect(document.body.textContent).toContain("Ship Alpha Reminders");
    await fill("Search reminders", "");

    // spec/app/reminders/index.md, "Creating, renaming and deleting custom lists protects the default Reminders list and keeps every item in a valid list"
    prev = await writeId();
    const beforeMove = bulkReview();
    await runtime.runPromise(deleteReminderList(work!.id, "ReassignToDefault", { ...beforeMove, owner: beforeMove.owner + 1 }));
    expect(await writeId()).toBe(prev);
    await runtime.runPromise(deleteReminderList(work!.id, "ReassignToDefault", beforeMove));
    await waitConfirmedAfter(prev);
    expect(storeView().snapshot.items.find((i) => i.id === dueItem!.id)?.listId).toBe(DEFAULT_LIST_ID);

    prev = await writeId();
    await runtime.runPromise(deleteReminderList(errands!.id, "CascadeItems", beforeMove));
    expect(await writeId()).toBe(prev);
    expect(storeView().snapshot.items.some((item) => item.title === "Buy coffee beans")).toBe(true);
    await runtime.runPromise(deleteReminderList(errands!.id, "CascadeItems", bulkReview()));
    await waitConfirmedAfter(prev);
    expect(storeView().snapshot.items.some((i) => i.title === "Buy coffee beans")).toBe(false);
    expect(recorder.snapshot.items.find((item) => item.id === dueItem!.id)?.listId).toBe(DEFAULT_LIST_ID);
    expect(recorder.snapshot.items.some((item) => item.title === "Buy coffee beans")).toBe(false);
    expect(deleteKey(recorder, `lists/${work!.id}`, "reassign")).not.toBe(deleteKey(recorder, `lists/${errands!.id}`, "cascade"));
  });

  // spec/app/reminders/index.md, "Completing a reminder holds a five-second Undo snapshot and advances a repeating reminder to its next due day"
  // spec/app/reminders/index.md, "Deleting a reminder hides it immediately and holds it for five seconds before committing the deletion"
  it("advances recurring completion with 5s Undo and holds delete for 5s before committing to agent", async () => {
    const { world, recorder, alpha, runtime, storeView, writeId, waitConfirmedAfter } = await launchReminders(baseNow);

    const today = formatCivilDate(civilDateAt(world.now));
    const expectedNext = advanceDueDate(today, "daily");
    let prev = await writeId();
    const recurring = await runtime.runPromise(createReminderItem({
      listId: DEFAULT_LIST_ID,
      title: "Take vitamins",
      dueDate: today,
      recurrence: "daily",
    }));
    await waitConfirmedAfter(prev);

    // spec/app/reminders/index.md, "Completing a reminder holds a five-second Undo snapshot and advances a repeating reminder to its next due day"
    prev = await writeId();
    await drawn(() => runtime.runPromise(toggleReminderComplete(recurring!.id)));
    await waitConfirmedAfter(prev);
    const afterComplete = storeView().snapshot.items.find((i) => i.id === recurring!.id)!;
    expect(afterComplete.completed).toBe(false);
    expect(afterComplete.dueDate).toBe(expectedNext);
    expect(Boolean(button("Undo"))).toBe(true);

    prev = await writeId();
    await later(alpha, 2_000);
    await press("Undo");
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Undone" && s.write.id > prev && s.write.outcome === "Confirmed");
    const restored = storeView().snapshot.items.find((i) => i.id === recurring!.id)!;
    expect(restored).toMatchObject({ dueDate: today, revision: afterComplete.revision + 2, agentTaskId: "restored-task" });
    expect(restored.history).toBeUndefined();

    prev = await writeId();
    await drawn(() => runtime.runPromise(toggleReminderComplete(recurring!.id)));
    await waitConfirmedAfter(prev);
    prev = await writeId();
    await press("Undo");
    await waitConfirmedAfter(prev);
    const restores = recorder.calls.filter((call) => call.path.endsWith("/restore"));
    expect(restores.every((call) => call.body.completionOnly === true)).toBe(true);
    expect(restores.map((call) => (call.body.item as ReminderItemRecord).revision)).toEqual([recurring!.revision, restored.revision]);
    expect(storeView().snapshot.items.find((i) => i.id === recurring!.id)).toMatchObject({
      dueDate: today, revision: restored.revision + 2, agentTaskId: "restored-task",
    });

    // spec/app/reminders/index.md, "Undo within five seconds restores a hidden deletion or reverts the completed reminder's exact prior state": an Undo tapped before the agent has answered the completion waits for the answer
    let answerCompletion = () => {};
    recorder.completionAnswers = new Promise((resolve) => { answerCompletion = resolve; });
    prev = await writeId();
    await drawn(() => runtime.runPromise(toggleReminderComplete(recurring!.id)));
    await press("Undo");
    expect(storeView().snapshot.items.find((i) => i.id === recurring!.id)?.dueDate).toBe(expectedNext);
    recorder.completionAnswers = undefined;
    await drawn(answerCompletion);
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Undone" && s.write.id === prev + 2 && s.write.outcome === "Confirmed");
    expect(storeView().snapshot.items.find((i) => i.id === recurring!.id)?.dueDate).toBe(today);

    // spec/app/reminders/index.md, "Creating, updating and moving a reminder validates its list, due time and recurrence and sends one write at a time"
    prev = await writeId();
    await drawn(() => runtime.runPromise(beginEditReminder(storeView().snapshot.items.find((i) => i.id === recurring!.id)!)));
    await drawn(() => runtime.runPromise(updateEditorDraft({ priority: "high" })));
    await drawn(() => runtime.runPromise(saveReminderDraft()));
    await waitConfirmedAfter(prev);
    expect(storeView().snapshot.items.find((i) => i.id === recurring!.id)?.priority).toBe("high");

    // spec/app/reminders/index.md, "Undo within five seconds restores a hidden deletion or reverts the completed reminder's exact prior state"
    await drawn(() => runtime.runPromise(deleteReminderItem(recurring!.id)));
    expect(storeView().hiddenIds.has(recurring!.id)).toBe(true);
    await later(alpha, 3_000);
    await press("Undo");
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Undone");
    expect(storeView().hiddenIds.size).toBe(0);
    expect(recorder.calls.some((c) => c.method === "DELETE" && c.path.includes("/items/"))).toBe(false);

    // spec/app/reminders/index.md, "Once the five-second window expires, a held deletion is committed and a held completion settles"
    prev = await writeId();
    await drawn(() => runtime.runPromise(deleteReminderItem(recurring!.id)));
    await later(alpha, 5_100);
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Released" && s.write.id > prev && s.write.outcome === "Confirmed");
    expect(storeView().snapshot.items.length).toBe(0);
    expect(recorder.calls.some((c) => c.method === "DELETE" && c.path.includes(`/items/${recurring!.id}`))).toBe(true);
  });

  // spec/app/reminders/index.md, "A reminder the agent holds is one the owner can complete, delete and undo, wherever it was made"; spec/app/reminders/index.md, "Once the five-second window expires, a held deletion is committed and a held completion settles"
  it("completes and deletes a reminder made in chat, and its Undo goes when the five seconds do", async () => {
    const today = formatCivilDate(civilDateAt(baseNow));
    const plumber: ReminderItemRecord = {
      id: "rem-task-plumber", listId: DEFAULT_LIST_ID, title: "Call the plumber", notes: "", dueDate: today, dueMinute: 18 * 60, alertMinutes: 0,
      recurrence: "none", priority: "none", flagged: false, subtasks: [], completed: false, completedAtMs: null, snoozedUntilMs: null,
      notifiedAtMs: null, agentTaskId: "plumber-task", revision: 1, createdAtMs: baseNow, updatedAtMs: baseNow,
    };
    const { recorder, alpha, runtime, close, platform, storeView } = await launchReminders(baseNow, [plumber]);

    await drawn(() => runtime.runPromise(toggleReminderComplete(plumber.id)));
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Held" && s.write.outcome === "Confirmed");
    expect(recorder.calls.some((c) => c.method === "POST" && c.path === `/api/alpha/reminders/items/${plumber.id}/complete`)).toBe(true);
    expect(Boolean(button("Undo"))).toBe(true);
    await later(alpha, 5_100);
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Released");
    expect(Boolean(button("Undo"))).toBe(false);

    await drawn(() => runtime.runPromise(toggleReminderComplete(plumber.id)));
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === "Confirmed");
    await drawn(() => runtime.runPromise(deleteReminderItem(plumber.id)));
    expect(storeView().hiddenIds.has(plumber.id)).toBe(true);
    await later(alpha, 5_100);
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Released" && s.write.outcome === "Confirmed");
    const plumberKey = deleteKey(recorder, `items/${plumber.id}`);
    expect(recorder.snapshot.items.some((item) => item.id === plumber.id)).toBe(false);
    expect(Boolean(button("Undo"))).toBe(false);

    // spec/app/reminders/index.md, "A reminder the agent holds is one the owner can complete, delete and undo, wherever it was made": two quick deletes both happen
    const first = await runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Water plants" }));
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === "Confirmed");
    const second = await runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Take out trash" }));
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === "Confirmed");
    await drawn(() => runtime.runPromise(deleteReminderItem(first!.id)));
    await drawn(() => runtime.runPromise(deleteReminderItem(second!.id)));
    expect(recorder.snapshot.items.some((item) => item.id === first!.id)).toBe(false);
    expect({ hidden: [...storeView().hiddenIds], undo: Boolean(button("Undo")) }).toEqual({ hidden: [second!.id], undo: true });
    await later(alpha, 5_100);
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Released" && s.write.outcome === "Confirmed");
    expect(recorder.snapshot.items.filter((item) => item.id === first!.id || item.id === second!.id)).toEqual([]);

    // spec/app/reminders/index.md, "Completing or deleting a reminder is offered while an Undo is held or a write is answered, as the change waits its turn": the owner checks off and deletes one reminder after another
    const cat = await runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Feed the cat" }));
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === "Confirmed");
    const letter = await runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Post the letter" }));
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === "Confirmed");
    const bin = await runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Empty the bin" }));
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === "Confirmed");
    await press(/^All\d+$/);
    await press("Complete Feed the cat");
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Held" && s.write.outcome === "Confirmed");
    expect(button("Complete Post the letter")?.disabled).toBe(false);
    await press("Complete Post the letter");
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Held" && s.undoData.kind === "UndoComplete" && s.write.outcome === "Confirmed"
      && recorder.snapshot.items.some((item) => item.id === letter!.id && item.completed));
    await press(/^Empty the bin/);
    await until(alpha, runtime, Editor, (s) => s.open);
    expect(button("Delete")?.disabled).toBe(false);
    await press("Delete");
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Held" && s.undoData.kind === "UndoDelete");
    expect({ completed: recorder.snapshot.items.filter((item) => item.id === cat!.id || item.id === letter!.id).map((item) => item.completed), hidden: [...storeView().hiddenIds] })
      .toEqual({ completed: [true, true], hidden: [bin!.id] });
    await press("Back");

    // spec/app/reminders/index.md, "A reminder the agent holds is one the owner can complete, delete and undo, wherever it was made": three fast changes run in turn, each with its own write
    const gone = await runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Old list" }));
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === "Confirmed");
    await drawn(() => runtime.runPromise(deleteReminderItem(gone!.id)));
    await drawn(() => Promise.all([runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Buy stamps" })), runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Call mom" }))]));
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === "Confirmed" && s.undo.holding !== "Held");
    expect(recorder.snapshot.items.map((item) => item.title).filter((title) => ["Old list", "Buy stamps", "Call mom"].includes(title)).toSorted()).toEqual(["Buy stamps", "Call mom"]);

    // spec/app/reminders/index.md, "A reminder the agent holds is one the owner can complete, delete and undo, wherever it was made": a held delete resumed after a restart commits the reminder it held
    const kept = storeView().snapshot.items.find((item) => item.title === "Call mom")!;
    await drawn(() => runtime.runPromise(deleteReminderItem(kept.id)));
    await close();
    const again = await openOver(platform, withReminders);
    const againRuntime = remindersArea.runtime(again.alpha);
    await later(again.alpha, 60_000);
    await until(again.alpha, againRuntime, RemindersMachine.Machine, (s) => s.undo.holding !== "Held" && s.write.outcome !== "Sent");
    expect(recorder.snapshot.items.some((item) => item.id === kept.id)).toBe(false);
    expect(deleteKey(recorder, `items/${kept.id}`)).not.toBe(plumberKey);
    expect(recorder.snapshot.items.some((item) => item.title === "Buy stamps")).toBe(true);
  });

  // spec/app/reminders/index.md, "Creating, updating and moving a reminder validates its list, due time and recurrence and sends one write at a time"
  it("a full Reminders refuses another add and says so, instead of showing one that vanishes", async () => {
    const held: ReminderItemRecord[] = Array.from({ length: 200 }, (_, n) => ({
      id: `rem-full-${n}`, listId: DEFAULT_LIST_ID, title: `Reminder ${n}`, notes: "", dueDate: null, dueMinute: null, alertMinutes: null,
      recurrence: "none", priority: "none", flagged: false, subtasks: [], completed: false, completedAtMs: null, snoozedUntilMs: null,
      notifiedAtMs: null, agentTaskId: null, revision: 1, createdAtMs: baseNow, updatedAtMs: baseNow,
    }));
    const { recorder, runtime, storeView } = await launchReminders(baseNow, held);
    let extra: ReminderItemRecord | undefined = held[0];
    await drawn(async () => { extra = await runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "One more" })); });
    expect({
      made: extra,
      kept: storeView().snapshot.items.some((item) => item.title === "One more"),
      sent: recorder.calls.some((call) => call.method === "POST" && call.path === "/api/alpha/reminders/items"),
      said: document.body.textContent?.includes("Reminders holds 200 reminders. Delete one to add another."),
    }).toEqual({ made: undefined, kept: false, sent: false, said: true });
  });

  // spec/app/reminders/index.md, "A write ends as the agent answered it, a completion the agent refused is put back and its Undo goes, and a write the agent did not confirm reads the agent's reminders again"
  it("reads back an unconfirmed completion Undo without repeating it or claiming success", async () => {
    const { recorder, alpha, runtime, storeView, writeId, waitConfirmedAfter } = await launchReminders(baseNow);
    const start = await writeId();
    const item = await runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Return book" }));
    await waitConfirmedAfter(start);
    const prev = await writeId();
    await drawn(() => runtime.runPromise(toggleReminderComplete(item!.id)));
    await waitConfirmedAfter(prev);
    recorder.refuseWrites = 503;
    await press("Undo");
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === "Unknown" && s.sync.status === "Loaded");
    expect(storeView().snapshot.items.find((i) => i.id === item!.id)?.completed).toBe(true);
    expect(document.body.textContent).toContain("Reminders couldn't confirm the change");
    expect(document.body.textContent).not.toContain("Restored “Return book”");
    recorder.refuseWrites = undefined;
    await later(alpha, 5_100);
    expect(recorder.calls.filter((call) => call.path.endsWith("/restore"))).toHaveLength(1);
  });

  // spec/app/reminders/index.md, "A write ends as the agent answered it, a completion the agent refused is put back and its Undo goes, and a write the agent did not confirm reads the agent's reminders again"
  it("a change the agent refuses goes away at once and says so, and one it may have kept shows what the agent holds", async () => {
    const { recorder, alpha, runtime, storeView } = await launchReminders(baseNow);
    const shown = () => storeView().snapshot.items.map((item) => `${item.title}${item.completed ? " done" : ""}`);
    const said = (text: string) => document.body.textContent?.includes(text) ?? false;
    const ended = (outcome: string) => until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === outcome && s.sync.status !== "Loading");
    recorder.refuseWrites = 409;
    recorder.readsOffline = true;
    await drawn(() => runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Buy milk" })));
    await ended("Refused");
    expect({ shown: shown(), said: said("Reminders couldn't save the change") }).toEqual({ shown: [], said: true });

    const baseList = recorder.snapshot.lists[0];
    const lists = [baseList, ...Array.from({ length: 30 }, (_, order) => ({ ...baseList, id: `list-${order}`, name: `List ${order}`, isDefault: false, order: order + 1 }))];
    recorder.snapshot = { ...recorder.snapshot, lists };
    recorder.readsOffline = false;
    await drawn(() => runtime.runPromise(syncRemindersNow()));
    await until(alpha, runtime, RemindersMachine.Machine, (state) => state.lists.length === lists.length && state.sync.status !== "Loading");
    recorder.readsOffline = true;
    await drawn(() => runtime.runPromise(createReminderList("Groceries", "green", "shopping")));
    await ended("Refused");
    expect(storeView().snapshot.lists.map((list) => list.id)).toEqual(lists.map((list) => list.id));

    recorder.refuseWrites = undefined;
    const retried = await runtime.runPromise(createReminderList("Groceries", "green", "shopping"));
    expect(retried?.name).toBe("Groceries");
    await ended("Confirmed");
    expect(recorder.snapshot.lists.at(-1)?.id).toBe(retried?.id);
    recorder.readsOffline = false;
    const milk = await runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Buy milk" }));
    await ended("Confirmed");
    recorder.refuseWrites = 409;
    await drawn(() => runtime.runPromise(toggleReminderComplete(milk!.id)));
    await ended("Refused");
    expect({ shown: shown(), undo: button("Undo") !== undefined }).toEqual({ shown: ["Buy milk"], undo: false });

    recorder.refuseWrites = 503;
    await drawn(() => runtime.runPromise(toggleReminderComplete(milk!.id)));
    await ended("Unknown");
    await later(alpha, 5_000);
    expect({ shown: shown(), agent: recorder.snapshot.items.map((item) => item.completed), said: said("Reminders couldn't confirm the change") })
      .toEqual({ shown: ["Buy milk"], agent: [false], said: true });
  });

  // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
  it("fires due reminder alert on time (never early), snoozes 10m and completes from banner, and syncs chat updates across restarts", async () => {
    const armed: ArmedCall[] = [];
    // spec/app/notices/browserAlerts.md, "Story: Choose whether Alpha shows browser alerts": the browser keeps web Alerts on, so a due reminder shows its banner
    vi.stubGlobal("indexedDB", memoryIndexedDB());
    onTestFinished(() => { vi.unstubAllGlobals(); });

    const first = await launchReminders(baseNow, { armed });
    const { world, recorder, platform, alpha, runtime, storeView, writeId, waitConfirmedAfter } = first;

    const fireAt = world.now + 10 * 60_000;
    const fireDate = formatCivilDate(civilDateAt(fireAt));
    const d = new Date(fireAt);
    const dueMinute = d.getHours() * 60 + d.getMinutes();

    let prev = await writeId();
    const item = await runtime.runPromise(createReminderItem({
      listId: DEFAULT_LIST_ID,
      title: "Join standup",
      dueDate: fireDate,
      dueMinute,
      alertMinutes: 0,
    }));
    await waitConfirmedAfter(prev);
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.entries.some((entry) => entry.phase === "Scheduled"));
    await drawn(() => Promise.resolve());
    expect(armed.some((a) => a.id === item!.id)).toBe(true);

    // spec/app/reminders/alerts.md, "An alert rings only once its due time has arrived and never for a completed reminder"
    await later(alpha, 5 * 60_000);
    expect(document.querySelector("[role=alertdialog]")).toBeNull();

    await later(alpha, 6 * 60_000);
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId > 0);
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Join standup");

    // spec/app/reminders/alerts.md, "Snoozing from the banner moves the exact ringing revision strictly into the future, clears the banner, re-arms it and syncs once"
    await press("10m");
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId === 0);
    expect(document.querySelector("[role=alertdialog]")).toBeNull();

    // spec/app/reminders/alerts.md, "Completing from the banner marks the exact ringing revision completed, clears the banner and syncs once"
    await later(alpha, 10 * 60_000 + 1_000);
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId > 0);
    await press("Complete");
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId === 0
      && s.entries.every((entry) => entry.attempt.outcome !== "Sent")
      && recorder.snapshot.items.some((row) => row.id === item!.id && row.completed));
    expect(storeView().snapshot.items.find((i) => i.id === item!.id)?.completed).toBe(true);
    expect(recorder.calls.filter((call) => call.method === "POST" && call.path === `/api/alpha/reminders/items/${item!.id}/complete`))
      .toMatchObject([{ body: { item: { id: item!.id, completed: true } } }]);

    // spec/app/reminders/index.md, "Refreshing fetches under the next ticket, only the newest answer settles, and a change from chat refreshes once free"
    const chatItem: ReminderItemRecord = {
      id: "rem_chat_1",
      listId: DEFAULT_LIST_ID,
      title: "Call dentist from chat",
      notes: "Created by Alpha",
      dueDate: fireDate,
      dueMinute: null,
      alertMinutes: null,
      recurrence: "none",
      priority: "medium",
      flagged: false,
      subtasks: [],
      completed: false,
      completedAtMs: null,
      snoozedUntilMs: null,
      notifiedAtMs: null,
      agentTaskId: "task_99",
      revision: 1,
      createdAtMs: world.now,
      updatedAtMs: world.now,
    };
    recorder.snapshot = { ...recorder.snapshot, version: recorder.snapshot.version + 1, items: [...recorder.snapshot.items, chatItem] };
    await drawn(() => runtime.runPromise(syncRemindersNow()));
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.sync.status === "Loaded" && !s.again && s.items.length >= 2);
    expect(storeView().snapshot.items.some((i) => i.id === "rem_chat_1")).toBe(true);

    // spec/app/reminders/alerts.md, "Cancelling removes a scheduled or ringing alert and clears the banner if it was showing": deleting a reminder, alone or with its list, withdraws the phone's alarm for it and no other, also after a delete the agent refused put it back
    armed.splice(0, armed.length, { id: "7", at: fireAt, occurrenceId: "7" });
    const tomorrow = quickDatePresets(world.now).tomorrow;
    prev = await writeId();
    const ladder = await runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Return ladder", dueDate: tomorrow }));
    await waitConfirmedAfter(prev);
    prev = await writeId();
    const errands = await runtime.runPromise(createReminderList("Errands", "blue", "list"));
    await waitConfirmedAfter(prev);
    prev = await writeId();
    const parcel = await runtime.runPromise(createReminderItem({ listId: errands!.id, title: "Post parcel", dueDate: tomorrow }));
    await waitConfirmedAfter(prev);
    await expect.poll(() => armed.map(({ id }) => id)).toEqual(["7", ladder!.id, parcel!.id]);
    recorder.refuseWrites = 409;
    await drawn(() => runtime.runPromise(deleteReminderItem(ladder!.id)));
    await later(alpha, 5_100);
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === "Refused" && s.sync.status === "Loaded");
    await expect.poll(() => armed.map(({ id }) => id)).toEqual(["7", parcel!.id, ladder!.id]);
    recorder.refuseWrites = undefined;
    prev = await writeId();
    await drawn(() => runtime.runPromise(deleteReminderItem(ladder!.id)));
    await later(alpha, 5_100);
    await waitConfirmedAfter(prev);
    await expect.poll(() => armed.map(({ id }) => id)).toEqual(["7", parcel!.id]);
    prev = await writeId();
    await drawn(() => runtime.runPromise(deleteReminderList(errands!.id, "CascadeItems", first.bulkReview())));
    await waitConfirmedAfter(prev);
    await expect.poll(() => armed.map(({ id }) => id)).toEqual(["7"]);

    // spec/app/reminders/editor.md, "Story: Create and edit a reminder safely": one way to add, a page of its own with Back and Save
    prev = await writeId();
    expect(offered("New reminder").length).toBe(1);
    await press("New reminder");
    expect({ title: input("Title")?.value, lists: document.querySelector('section[aria-label="Smart lists"]'), saves: offered("Save").length }).toEqual({ title: "", lists: null, saves: 0 });
    await fill("Title", "Pack passport");
    // spec/app/reminders/editor.md, "Editing any field marks the draft edited and keeps the time and repeat dependent on a date": a time set with no date dates it today
    await drawn(() => document.getElementById("reminder-time")?.click());
    await until(alpha, runtime, Editor, (e) => e.hasDueTime && e.hasDueDate && e.page === "FormPage");
    // spec/app/reminders/editor.md, "Each choice opens from the form as a page of its own, Back returns to the form, and the repeat and alert pages need a date"
    await press(/^Repeat/);
    await until(alpha, runtime, Editor, (e) => e.page === "RepeatPage");
    await hardware("back");
    await until(alpha, runtime, Editor, (e) => e.open && e.page === "FormPage");
    await press(/^Repeat/);
    await press("Weekends");
    await until(alpha, runtime, Editor, (e) => e.open && e.page === "FormPage" && e.hasRepeat);
    await press("Save");
    await waitConfirmedAfter(prev);
    expect(storeView().snapshot.items.find((i) => i.title === "Pack passport")).toMatchObject({ dueDate: formatCivilDate(civilDateAt(world.now)), dueMinute: 540, recurrence: "weekends" });

    // spec/app/reminders/index.md, "Story: Sync with the resident agent and recover across restarts"
    await first.close();
    const second = await openOver(platform, withReminders);
    const secondRuntime = remindersArea.runtime(second.alpha);
    await until(second.alpha, secondRuntime, RemindersMachine.Machine, (s) => s.sync.status === "Loaded");
    const secondView = secondRuntime.runSync(Effect.map(RemindersShelf, (service) => service.store.snapshot()));
    expect(secondView.snapshot.items.some((i) => i.title === "Pack passport")).toBe(true);
  });

  it("hydrates synced custom lists/items into Reminders.Machine, rings overdue alerts, handles Hardware Back, and clears completed via machine", async () => {
    const overdueAt = baseNow - 5 * 60_000;
    const overdueDate = formatCivilDate(civilDateAt(overdueAt));
    const overdueD = new Date(overdueAt);
    const overdueMinute = overdueD.getHours() * 60 + overdueD.getMinutes();

    const { alpha, runtime, recorder, storeView, writeId, waitConfirmedAfter, bulkReview } = await launchReminders(baseNow, {
      seed: (snap) => ({
        ...snap,
        version: 3,
        lists: [
          ...snap.lists,
          { id: "list_synced", name: "Groceries", color: "accent", icon: "shopping", isDefault: false, order: 1, createdAtMs: baseNow - 10_000, updatedAtMs: baseNow - 10_000 },
        ],
        items: [
          {
            id: "rem_synced_1",
            listId: "list_synced",
            title: "Buy oat milk",
            notes: "",
            dueDate: overdueDate,
            dueMinute: overdueMinute,
            alertMinutes: 0,
            recurrence: "none",
            priority: "high",
            flagged: false,
            subtasks: [],
            completed: false,
            completedAtMs: null,
            snoozedUntilMs: null,
            notifiedAtMs: null,
            agentTaskId: null,
            revision: 1,
            createdAtMs: baseNow - 10_000,
            updatedAtMs: baseNow - 10_000,
          },
          {
            id: "rem_done_1",
            listId: DEFAULT_LIST_ID,
            title: "Already done",
            notes: "",
            dueDate: null,
            dueMinute: null,
            alertMinutes: null,
            recurrence: "none",
            priority: "none",
            flagged: false,
            subtasks: [],
            completed: true,
            completedAtMs: baseNow - 20_000,
            snoozedUntilMs: null,
            notifiedAtMs: null,
            agentTaskId: null,
            revision: 1,
            createdAtMs: baseNow - 30_000,
            updatedAtMs: baseNow - 20_000,
          },
        ],
      }),
    });

    // spec/app/reminders/alerts.md, "Scheduling arms a reminder for its due time (including already-due overdue reminders) and replaces any earlier schedule for that reminder"
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId > 0);
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Buy oat milk");
    await press("Dismiss reminder alert");
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId === 0);

    // spec/app/reminders/index.md, "Switching smart views, custom lists, sort, filter, search and item selection keeps every reference valid"
    await press(/^Groceries/);
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.view.tag === "CustomList");
    expect(document.body.textContent).toContain("Buy oat milk");
    await hardware("back");
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.view.tag === "Overview");
    expect((await alpha.runtime.runPromise(Shell.use((m) => m.get()))).trail).toEqual(["Reminders"]);
    await fill("Search reminders", "oat");
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.searchOpen);
    expect(document.querySelector('section[aria-label="Smart lists"]')).toBeNull();
    await hardware("back");
    await until(alpha, runtime, RemindersMachine.Machine, (s) => !s.searchOpen);
    expect({
      trail: (await alpha.runtime.runPromise(Shell.use((m) => m.get()))).trail, query: input("Search reminders")?.value,
      overview: document.querySelector('section[aria-label="Smart lists"]') !== null,
    }).toEqual({ trail: ["Reminders"], query: "", overview: true });

    // spec/app/reminders/index.md, "Creating, updating and moving a reminder validates its list, due time and recurrence and sends one write at a time"
    let prev = await writeId();
    await drawn(() => runtime.runPromise(beginEditReminder(storeView().snapshot.items.find((i) => i.id === "rem_synced_1")!)));
    await drawn(() => runtime.runPromise(updateEditorDraft({ priority: "low" })));
    await drawn(() => runtime.runPromise(saveReminderDraft()));
    await waitConfirmedAfter(prev);
    expect(storeView().snapshot.items.find((i) => i.id === "rem_synced_1")?.priority).toBe("low");
    expect(recorder.calls.some((c) => c.method === "PATCH" && c.path.includes("/items/rem_synced_1"))).toBe(true);

    // spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"
    prev = await writeId();
    const done = await runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "File receipt" }));
    await waitConfirmedAfter(prev);
    prev = await writeId();
    const beforeCompletion = bulkReview();
    await drawn(() => runtime.runPromise(toggleReminderComplete(done!.id)));
    await waitConfirmedAfter(prev);
    prev = await writeId();
    await drawn(() => runtime.runPromise(clearCompletedReminders(beforeCompletion)));
    expect(await writeId()).toBe(prev);
    expect(storeView().snapshot.items.find((item) => item.id === done!.id)?.completed).toBe(true);
    await drawn(() => runtime.runPromise(clearCompletedReminders(bulkReview())));
    await waitConfirmedAfter(prev);
    expect(storeView().snapshot.items.some((i) => i.id === "rem_done_1")).toBe(false);
    expect(recorder.snapshot.items.map((item) => item.id)).toEqual(["rem_synced_1"]);
    expect(deleteKey(recorder, "items/rem_done_1")).not.toBe(deleteKey(recorder, `items/${done!.id}`));
  });

  // spec/app/reminders/index.md, "Story: Sync with the resident agent and recover across restarts"
  it("syncs agent lists and items into RemindersMachine so synced reminders support Undo delete and completion", async () => {
    const overdue = formatCivilDate(civilDateAt(baseNow - 2 * 86_400_000));
    const { recorder, alpha, runtime, storeView } = await launchReminders(baseNow, (rec) => {
      const list: ReminderListRecord = {
        id: "list_chat",
        name: "Groceries",
        color: "accent",
        icon: "shopping",
        isDefault: false,
        order: 1,
        createdAtMs: baseNow,
        updatedAtMs: baseNow,
      };
      const item: ReminderItemRecord = {
        id: "rem_chat_2",
        listId: list.id,
        title: "Buy milk",
        notes: "",
        dueDate: overdue,
        dueMinute: null,
        alertMinutes: null,
        recurrence: "none",
        priority: "medium",
        flagged: false,
        subtasks: [],
        completed: false,
        completedAtMs: null,
        snoozedUntilMs: null,
        notifiedAtMs: null,
        agentTaskId: "task_chat",
        revision: 1,
        createdAtMs: baseNow,
        updatedAtMs: baseNow,
      };
      rec.snapshot = { ...rec.snapshot, version: 2, lists: [...rec.snapshot.lists, list], items: [item] };
    });

    await press(/^Overdue\d+$/);
    await press(/^Medium priorityBuy milk/);
    await until(alpha, runtime, Editor, (s) => s.open);
    await press("Delete");
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Held");
    await press("Back");
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.view.tag === "Overview");
    expect(recorder.calls.filter((call) => call.method === "DELETE")).toHaveLength(0);
    expect(storeView().hiddenIds.has("rem_chat_2")).toBe(true);
    expect((await runtime.runPromise(RemindersMachine.Machine.use((m) => m.get()))).undo.holding).toBe("Held");
    await later(alpha, 5_100);
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Released" && s.write.outcome === "Confirmed");
    expect(storeView().snapshot.items.some((i) => i.id === "rem_chat_2")).toBe(false);
    deleteKey(recorder, "items/rem_chat_2");
    expect(recorder.snapshot.items).toEqual([]);
  });

  it('opens a blank standalone reminder form, preserves a saved draft and releases Saving on a vanished item (spec/app/reminders/editor.md, "Story: Create and edit a reminder safely")', async () => {
    type OverlayReply = { readonly claimId: string; readonly switched: boolean; readonly result: string };
    const replies: OverlayReply[] = [];
    const recordReply = (receipt: OverlayReply) => {
      replies.push(receipt);
      return { delivered: true };
    };
    onTestFinished(plugIn({
      AlphaContext: () => ({
        replyAction: recordReply,
        clear: () => ({ cleared: true }),
        publish: () => ({ published: true }),
      }),
    }));
    const createFromOverlay = (claimId: string) => drawn(() => window.dispatchEvent(new CustomEvent("alpha-intent", { detail: {
      uri: "alpha://reminders/", claimId, payload: JSON.stringify({ view: "Reminders", reminderForm: "new" }),
    } })));
    const received = Schema.decodeUnknownSync(Schema.fromJsonString(Schema.Struct({ reminderForm: Schema.optionalKey(Schema.Literal("new")) })));
    const receipts = () => replies.map(({ claimId, switched, result }) => [claimId, switched, received(result).reminderForm]);
    const today = formatCivilDate(civilDateAt(baseNow));
    const { layer: agentHttp } = makeFakeAgentReminders(baseNow);
    const { alpha } = await openOver(makePlatform(baseNow, agentHttp), withReminders, { surface: { mode: "app", view: "Reminders" } });
    const runtime = remindersArea.runtime(alpha);
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.sync.status === "Loaded");
    const created = await runtime.runPromise(createReminderItem({
      listId: DEFAULT_LIST_ID,
      title: "Stretch",
      dueDate: today,
      recurrence: "daily",
    }));
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === "Confirmed");
    if (!created) throw new Error("expected created reminder");

    // spec/app/reminders/editor.md, "Opening the editor for a new or existing reminder shows its form and resets its draft onto that item's base revision": the agent's New Reminder view opens the blank form, and never in place of a saved reminder the owner has open.
    const editorNow = () => runtime.runPromise(EditorMachine.Machine.use((m) => m.get()));
    await createFromOverlay("blank-form");
    await expect.poll(receipts).toEqual([["blank-form", true, "new"]]);
    const blank = await editorNow();
    expect([blank.open, blank.itemId, blank.hasDueDate, document.querySelector<HTMLInputElement>("input[aria-label='Title']")?.value]).toEqual([true, 0, false, ""]);
    // spec/app/reminders/editor.md, "Closing discards the open editor from any of its pages, and reopening after a restart keeps an open unsaved draft editable": the agent's plain Reminders view closes the untouched blank form for the lists, and leaves an edited draft open.
    const lists: boolean[] = [];
    await drawn(async () => { lists.push(await runtime.runPromise(agentReminderLists())); });
    expect([(await editorNow()).open, document.querySelector("input[aria-label='Title']")]).toEqual([false, null]);

    await drawn(() => runtime.runPromise(beginEditReminder(created)));
    await until(alpha, runtime, EditorMachine.Machine, (e) => e.open && e.draft.sync === "Kept");
    const kept = (await editorNow()).itemId;
    await createFromOverlay("saved-editor");
    await expect.poll(receipts).toEqual([["blank-form", true, "new"], ["saved-editor", false, undefined]]);
    expect([(await editorNow()).itemId === kept, kept > 0]).toEqual([true, true]);
    await drawn(() => runtime.runPromise(updateEditorDraft({ recurrence: "weekly" })));
    const afterRecurrence = await runtime.runPromise(EditorMachine.Machine.use((m) => m.get()));
    expect(afterRecurrence.draft.sync).toBe("Edited");
    await drawn(async () => { lists.push(await runtime.runPromise(agentReminderLists())); });
    expect([lists, (await editorNow()).open]).toEqual([[true, false], true]);

    const shelf = runtime.runSync(RemindersShelf);
    const curSnap = shelf.store.snapshot().snapshot;
    shelf.store.replace({ ...curSnap, items: [] });
    await drawn(() => runtime.runPromise(saveReminderDraft()));
    const afterFailedSave = await runtime.runPromise(EditorMachine.Machine.use((m) => m.get()));
    expect(afterFailedSave.draft.sync).not.toBe("Saving");
    expect(EditorMachine.canClose(afterFailedSave)).toBe(true);
  });

  // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
  it("snoozes from a long-open banner using click time and persists plus reschedules recurring banner completion", async () => {
    const { world, recorder, alpha, runtime, storeView, writeId, waitConfirmedAfter } = await launchReminders(baseNow);
    const scheduledAt = new Date(world.now + 10 * 60_000);
    const fireDate = formatCivilDate(civilDateAt(scheduledAt.getTime()));
    const item = await runtime.runPromise(createReminderItem({
      listId: DEFAULT_LIST_ID,
      title: "Daily pill",
      dueDate: fireDate,
      dueMinute: scheduledAt.getHours() * 60 + scheduledAt.getMinutes(),
      alertMinutes: 0,
      recurrence: "daily",
    }));
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.outcome === "Confirmed");
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.entries.some((entry) => entry.phase === "Scheduled"));

    await later(alpha, 11 * 60_000);
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId > 0);
    await later(alpha, 12 * 60_000);
    await press("10m");
    expect((await runtime.runPromise(AlertsMachine.Machine.use((m) => m.get()))).bannerId).toBe(0);

    await later(alpha, 601_000);
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId > 0);
    await press("Complete");
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId === 0 && s.entries.some((entry) => entry.phase === "Scheduled"));
    const expectedNext = advanceDueDate(fireDate, "daily");
    expect(recorder.snapshot.items.find((one) => one.id === item!.id)).toMatchObject({ dueDate: expectedNext, completed: false });
    const persistedRaw = localStorage.getItem("alpha.reminders.snapshot@1");
    expect(persistedRaw).not.toBeNull();
    expect((JSON.parse(persistedRaw!) as RemindersSnapshot).items.find((one) => one.id === item!.id)?.dueDate).toBe(expectedNext);

    // spec/app/reminders/alerts.md, "Scheduling arms a reminder for its due time (including already-due overdue reminders) and replaces any earlier schedule for that reminder": a ringing reminder completed or snoozed in the list stops ringing and waits for its new time
    const held = (id: string) => storeView().snapshot.items.find((one) => one.id === id);
    const ringing = async (title: string, recurrence: "none" | "daily", minutesAhead: number) => {
      const dueAt = new Date((await runtime.runPromise(Clock.currentTimeMillis)) + minutesAhead * 60_000);
      const prev = await writeId();
      const made = await runtime.runPromise(createReminderItem({
        listId: DEFAULT_LIST_ID, title, dueDate: formatCivilDate(civilDateAt(dueAt.getTime())),
        dueMinute: dueAt.getHours() * 60 + dueAt.getMinutes(), alertMinutes: 0, recurrence,
      }));
      await waitConfirmedAfter(prev);
      await later(alpha, minutesAhead * 60_000);
      await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId > 0);
      return made!;
    };
    const plants = await ringing("Water plants", "daily", 10);
    let prev = await writeId();
    await drawn(() => runtime.runPromise(toggleReminderComplete(plants.id)));
    await waitConfirmedAfter(prev);
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId === 0 && s.entries.every((entry) => entry.phase === "Scheduled"));
    expect(document.querySelector("[role=alertdialog]")).toBeNull();
    expect(held(plants.id)).toMatchObject({ dueDate: advanceDueDate(plants.dueDate!, "daily"), history: [{}] });

    const oven = await ringing("Check oven", "none", 10);
    prev = await writeId();
    await drawn(() => runtime.runPromise(snoozeReminderItem(oven.id, "1h")));
    await waitConfirmedAfter(prev);
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId === 0);
    await later(alpha, 60 * 60_000);
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId > 0);

    // spec/app/reminders/alerts.md, "Dismissing from the banner silences the exact ringing revision, clears the banner and syncs once": the reminder then checked off in the list can still be undone
    await press("Dismiss reminder alert");
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId === 0 && s.entries.every((entry) => entry.attempt.outcome !== "Sent"));
    prev = await writeId();
    await drawn(() => runtime.runPromise(toggleReminderComplete(oven.id)));
    await waitConfirmedAfter(prev);
    prev = await writeId();
    await press("Undo");
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.write.id > prev && s.write.outcome !== "Sent");
    expect([held(oven.id)?.completed, recorder.snapshot.items.find((one) => one.id === oven.id)?.completed]).toEqual([false, false]);
  });

  // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
  it("cancels native reminder alarms using the live alarm target from phone.list() and SHA-256 bindingHash", async () => {
    const today = formatCivilDate(civilDateAt(baseNow));
    const cancelled: AndroidReminderCancelInput[] = [];
    const liveTarget: AndroidReminderTarget = {
      sourceId: "reminders-store",
      sourceRevision: "7",
      reminderId: "rem-native-cancel",
      occurrenceId: "rem-native-cancel:occ-42",
      revision: "3",
    };
    const item: ReminderItemRecord = {
      id: "rem-native-cancel",
      listId: DEFAULT_LIST_ID,
      title: "Take medicine",
      notes: "With water",
      dueDate: today,
      dueMinute: 18 * 60,
      alertMinutes: 0,
      recurrence: "none",
      priority: "none",
      flagged: false,
      subtasks: [],
      completed: true,
      completedAtMs: baseNow,
      snoozedUntilMs: null,
      notifiedAtMs: null,
      agentTaskId: null,
      revision: 4,
      createdAtMs: baseNow - 60_000,
      updatedAtMs: baseNow,
    };
    const { runtime } = await launchReminders(baseNow, [item]);
    const unused = () => Effect.fail(new RemindersUnread({ cause: "unused" }));
    const fakePhone = {
      present: true,
      schedule: unused,
      cancel: (input: AndroidReminderCancelInput) => Effect.sync(() => {
        cancelled.push(input);
        return { id: input.id, status: "cancelled" as const, mode: "inexact" as const, message: "Cancelled" };
      }),
      list: () => Effect.succeed({
        notificationsEnabled: true,
        reminders: [{
          id: item.id,
          title: item.title,
          body: item.notes,
          occurrenceId: liveTarget.occurrenceId,
          target: liveTarget,
          createdAt: baseNow - 60_000,
          at: baseNow + 60_000,
          dueAt: baseNow + 60_000,
          alertMinutes: 0,
          status: "scheduled" as const,
          mode: "inexact" as const,
          history: [],
        }],
      }),
      operate: unused,
      pendingTap: unused,
      consumeTap: unused,
    };
    const snapshot: RemindersSnapshot = { ...defaultSnapshot(baseNow), items: [item] };
    await runtime.runPromise(Effect.provideService(syncAlertsWithSnapshot(snapshot, baseNow), PhoneReminders, fakePhone));

    const expectedOp = { type: "reminder_cancel", target: liveTarget };
    const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify(expectedOp)));
    const expectedHash = Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");

    expect(cancelled).toEqual([{
      id: item.id,
      target: liveTarget,
      operationId: `cancel-${liveTarget.occurrenceId}`,
      bindingHash: expectedHash,
    }]);

    cancelled.length = 0;
    await runtime.runPromise(Effect.provideService(
      syncAlertsWithSnapshot(snapshot, baseNow),
      PhoneReminders,
      { ...fakePhone, list: () => Effect.succeed({ notificationsEnabled: true, reminders: [] }) },
    ));
    expect(cancelled).toEqual([]);
  });

  // spec/app/reminders/alerts.md, "Scheduling arms a reminder for its due time (including already-due overdue reminders) and replaces any earlier schedule for that reminder"
  it("clears snoozedUntilMs and notifiedAtMs when rescheduling a reminder through the editor so the new time rings", async () => {
    const initialAt = new Date(baseNow + 10 * 60_000);
    const rescheduledAt = new Date(baseNow + 40 * 60_000);
    const initialDate = formatCivilDate(civilDateAt(initialAt.getTime()));
    const rescheduledDate = formatCivilDate(civilDateAt(rescheduledAt.getTime()));
    const snoozedItem: ReminderItemRecord = {
      id: "rem_reschedule_1",
      listId: DEFAULT_LIST_ID,
      title: "Check oven",
      notes: "",
      dueDate: initialDate,
      dueMinute: initialAt.getHours() * 60 + initialAt.getMinutes(),
      alertMinutes: 0,
      recurrence: "none",
      priority: "none",
      flagged: false,
      subtasks: [],
      completed: false,
      completedAtMs: null,
      snoozedUntilMs: baseNow + 15 * 60_000,
      notifiedAtMs: baseNow + 45 * 60_000,
      agentTaskId: null,
      revision: 1,
      createdAtMs: baseNow - 60_000,
      updatedAtMs: baseNow,
    };
    const { alpha, runtime, storeView, writeId, waitConfirmedAfter } = await launchReminders(baseNow, [snoozedItem]);

    const prev = await writeId();
    await drawn(() => runtime.runPromise(beginEditReminder(snoozedItem)));
    await until(alpha, runtime, EditorMachine.Machine, (e) => e.open);
    await drawn(() => runtime.runPromise(updateEditorDraft({
      dueDate: rescheduledDate,
      dueMinute: rescheduledAt.getHours() * 60 + rescheduledAt.getMinutes(),
    })));
    await drawn(() => runtime.runPromise(saveReminderDraft()));
    await waitConfirmedAfter(prev);

    const updated = storeView().snapshot.items.find((i) => i.id === snoozedItem.id);
    expect(updated).toMatchObject({
      snoozedUntilMs: null,
      notifiedAtMs: null,
      dueDate: rescheduledDate,
      dueMinute: rescheduledAt.getHours() * 60 + rescheduledAt.getMinutes(),
    });

    await later(alpha, 20 * 60_000);
    expect((await runtime.runPromise(AlertsMachine.Machine.use((m) => m.get()))).bannerId).toBe(0);
    await later(alpha, 21 * 60_000);
    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId > 0);
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Check oven");
  });

  // spec/app/reminders/index.md, "Creating, updating and moving a reminder validates its list, due time and recurrence and sends one write at a time"; spec/app/reminders/index.md, "Creating, renaming and deleting custom lists protects the default Reminders list and keeps every item in a valid list"; spec/app/reminders/index.md, "Deleting a reminder hides it immediately and holds it for five seconds before committing the deletion"
  it("keeps what was typed in Quick Add and the list editor when Reminders fills, and closes the editor before deleting", async () => {
    const nearFullItems: ReminderItemRecord[] = Array.from({ length: 199 }, (_, n) => ({
      id: `rem-cap-${n}`, listId: DEFAULT_LIST_ID, title: `Item ${n}`, notes: "", dueDate: null, dueMinute: null, alertMinutes: null,
      recurrence: "none", priority: "none", flagged: false, subtasks: [], completed: false, completedAtMs: null, snoozedUntilMs: null,
      notifiedAtMs: null, agentTaskId: null, revision: 1, createdAtMs: baseNow, updatedAtMs: baseNow,
    }));
    const nearFullLists: ReminderListRecord[] = Array.from({ length: 30 }, (_, n) => ({
      id: `list-cap-${n}`, name: `List ${n}`, color: "accent", icon: "list", isDefault: false, order: n + 1, createdAtMs: baseNow, updatedAtMs: baseNow,
    }));
    const { alpha, runtime, storeView, writeId, waitConfirmedAfter } = await launchReminders(baseNow, {
      seed: (snap) => ({ ...snap, version: 2, lists: [...snap.lists, ...nearFullLists], items: nearFullItems }),
    });

    await press("New list");
    await drawn(() => {
      const nameField = labelled("Name");
      if (!nameField) throw new Error("no field Name");
      typeInto(nameField, "Keep list name");
    });
    const prevListWrite = await writeId();
    await drawn(() => runtime.runPromise(createReminderList("List 30", "green", "work")));
    await waitConfirmedAfter(prevListWrite);
    expect({ name: labelled("Name")?.value, create: offered("Create list").length }).toEqual({ name: "Keep list name", create: 0 });
    await pressOnTop("Cancel");

    await press(/^All\d+$/);
    await fill("Quick add reminder", "Keep my typed draft");
    await drawn(async () => {
      const filler = runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Item 199" }));
      button("Add")?.click();
      await filler;
    });
    await until(alpha, alpha.runtime, Toasts, (t) => t.showing);
    expect(input("Quick add reminder")?.value).toBe("Keep my typed draft");

    await drawn(() => runtime.runPromise(beginEditReminder(nearFullItems[0])));
    await until(alpha, runtime, EditorMachine.Machine, (e) => e.open);
    await press("Delete");
    await until(alpha, runtime, EditorMachine.Machine, (e) => !e.open);
    await until(alpha, runtime, RemindersMachine.Machine, (s) => s.undo.holding === "Held");
    expect(storeView().hiddenIds.has(nearFullItems[0].id)).toBe(true);
  });

  // spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists"; spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"
  it("guards New list and Quick Add against double-tap duplicates", async () => {
    const { storeView, writeId, waitConfirmedAfter } = await launchReminders(baseNow);

    await press("New list");
    await drawn(() => {
      const nameField = labelled("Name");
      if (!nameField) throw new Error("no field Name");
      typeInto(nameField, "Groceries");
    });
    const prevListWrite = await writeId();
    await drawn(() => {
      const createBtn = offered("Create list")[0];
      if (!createBtn) throw new Error("no Create list button");
      createBtn.click();
      createBtn.click();
    });
    await waitConfirmedAfter(prevListWrite);
    expect(storeView().snapshot.lists.filter((list) => list.name === "Groceries")).toHaveLength(1);

    await fill("Quick add reminder", "Buy milk");
    const prevItemWrite = await writeId();
    await drawn(() => {
      const addBtn = button("Add");
      if (!addBtn) throw new Error("no Add button");
      addBtn.click();
      addBtn.click();
    });
    await waitConfirmedAfter(prevItemWrite);
    expect(storeView().snapshot.items.filter((item) => item.title === "Buy milk")).toHaveLength(1);
  });

  // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
  it("docks overdue reminder alert banner above the bottom dock instead of overlapping top headers or Home row 1", async () => {
    vi.stubGlobal("indexedDB", memoryIndexedDB());
    onTestFinished(() => { vi.unstubAllGlobals(); });

    const overdueMs = baseNow - 15 * 60_000;
    const overdueAt = new Date(overdueMs);
    const overdueDate = formatCivilDate(civilDateAt(overdueMs));
    const overdueItem: ReminderItemRecord = {
      id: "rem-overdue-birch",
      listId: DEFAULT_LIST_ID,
      title: "Alpha QA Birch",
      notes: "",
      dueDate: overdueDate,
      dueMinute: overdueAt.getHours() * 60 + overdueAt.getMinutes(),
      alertMinutes: 0,
      recurrence: "none",
      priority: "none",
      flagged: false,
      subtasks: [],
      completed: false,
      completedAtMs: null,
      snoozedUntilMs: null,
      notifiedAtMs: null,
      agentTaskId: null,
      revision: 1,
      createdAtMs: baseNow - 60 * 60_000,
      updatedAtMs: baseNow - 60 * 60_000,
    };
    const { alpha, runtime } = await launchReminders(baseNow, {
      seed: (snap) => ({ ...snap, version: 2, items: [overdueItem] }),
    });

    await until(alpha, runtime, AlertsMachine.Machine, (s) => s.bannerId > 0);
    const banner = document.querySelector<HTMLElement>('[role="alertdialog"][aria-label="Due reminder: Alpha QA Birch"]');
    expect(banner).not.toBeNull();
    expect(banner?.className).toContain("bottom-[");
    expect(banner?.className).not.toContain("top-[");
    expect(banner?.className).toContain("z-alert");
    expect(banner?.textContent).toContain("Alpha QA Birch");
  });

  // spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists"
  it("preserves the overview Lists invariant when adding a Tomorrow unicode reminder and creating a custom list", async () => {
    const { writeId, waitConfirmedAfter } = await launchReminders(baseNow);
    const overviewState = () => {
      const overview = document.querySelector("[data-reminders-overview]");
      const listsSection = overview?.querySelector('section[aria-label="Lists"]') ?? null;
      const listButtons = [...(listsSection?.querySelectorAll("button") ?? [])].map((b) => (b.getAttribute("aria-label") ?? b.textContent ?? "").trim());
      return {
        onOverview: Boolean(overview),
        hasSmartLists: Boolean(overview?.querySelector('section[aria-label="Smart lists"]')),
        hasListsSection: Boolean(listsSection),
        hasDefaultList: listButtons.some((text) => text === "Reminders" || text.startsWith("Reminders")),
        hasNewList: Boolean(button("New list")),
      };
    };

    expect(overviewState()).toEqual({ onOverview: true, hasSmartLists: false, hasListsSection: false, hasDefaultList: false, hasNewList: true });

    await fill("Quick add reminder", "日本語テスト 🚀 — très long titre avec caractères spéciaux & símbolos #1");
    await press("Tomorrow");
    const prevAdd = await writeId();
    await press("Add");
    await waitConfirmedAfter(prevAdd);
    expect(overviewState()).toEqual({ onOverview: true, hasSmartLists: true, hasListsSection: false, hasDefaultList: false, hasNewList: true });

    await press("New list");
    await pressOnTop("Cancel");
    expect(overviewState()).toEqual({ onOverview: true, hasSmartLists: true, hasListsSection: false, hasDefaultList: false, hasNewList: true });

    await press("New list");
    await drawn(() => {
      const nameField = labelled("Name");
      if (!nameField) throw new Error("no field Name");
      typeInto(nameField, "Errands");
    });
    const prevList = await writeId();
    await pressOnTop("Create list");
    await waitConfirmedAfter(prevList);
    expect(overviewState()).toEqual({ onOverview: true, hasSmartLists: true, hasListsSection: true, hasDefaultList: true, hasNewList: true });
  });

  // spec/app/reminders/editor.md, "Story: Create and edit a reminder safely"
  it("populates due date and time via 1-tap preset chips in the reminder editor and saves cleanly", async () => {
    const { alpha, runtime, storeView, writeId, waitConfirmedAfter } = await launchReminders(baseNow);
    const presets = quickDatePresets(baseNow);

    await press("New reminder");
    await vi.waitFor(() => expect(document.querySelector('[aria-label="New reminder"]')).not.toBeNull());

    await fill("Title", "Preset chip reminder");

    await press("Next week");
    await vi.waitFor(() => {
      const dateInput = document.querySelector<HTMLInputElement>('input[aria-label="Due date"]');
      expect(dateInput?.value).toBe(presets.nextWeek);
    });

    await press("Tomorrow");
    await vi.waitFor(() => {
      const dateInput = document.querySelector<HTMLInputElement>('input[aria-label="Due date"]');
      expect(dateInput?.value).toBe(presets.tomorrow);
    });

    await press("Evening (6 PM)");
    await vi.waitFor(() => {
      const timeInput = document.querySelector<HTMLInputElement>('input[aria-label="Due time"]');
      expect(timeInput?.value).toBe("18:00");
    });

    await press("Morning (9 AM)");
    await vi.waitFor(() => {
      const timeInput = document.querySelector<HTMLInputElement>('input[aria-label="Due time"]');
      expect(timeInput?.value).toBe("09:00");
    });

    const prevWrite = await writeId();
    await press("Save");
    await waitConfirmedAfter(prevWrite);

    const saved = storeView().snapshot.items.find((item) => item.title === "Preset chip reminder");
    expect(saved).toBeDefined();
    expect(saved?.dueDate).toBe(presets.tomorrow);
    expect(saved?.dueMinute).toBe(9 * 60);

    // spec/app/reminders/editor.md, "Story: Create and edit a reminder safely": moving the day keeps an explicit choice of no alert
    await drawn(() => runtime.runPromise(beginEditReminder(saved!)));
    await press(/^Alert/);
    await press("No alert");
    await until(alpha, runtime, Editor, (e) => e.page === "FormPage");
    await press("Next week");
    const movedWrite = await writeId();
    await press("Save");
    await waitConfirmedAfter(movedWrite);
    expect(storeView().snapshot.items.find((item) => item.id === saved?.id)).toMatchObject({ dueDate: presets.nextWeek, alertMinutes: null });
  });

  // spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"
  it("offers per-row quick actions for Snooze 15m, Snooze 1h, Snooze until Tomorrow, Flag/Unflag, and Delete without opening the editor", async () => {
    const { storeView, writeId, waitConfirmedAfter } = await launchReminders(baseNow);

    await fill("Quick add reminder", "Renew passport");
    const createdWrite = await writeId();
    await press("Add");
    await waitConfirmedAfter(createdWrite);

    const openRowMenuAndChoose = async (itemLabel: string) => {
      await drawn(() => {
        const trigger = button("More actions for Renew passport");
        if (!trigger) throw new Error("no row menu trigger");
        trigger.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true }));
      });
      await vi.waitFor(() => {
        expect(document.querySelector('[aria-label="Edit reminder"]')).toBeNull();
        expect(document.querySelector("[role=menu]")).not.toBeNull();
      });
      const entry = [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((node) => node.textContent?.trim() === itemLabel);
      if (!entry) throw new Error(`no menuitem ${itemLabel}`);
      await drawn(() => { entry.click(); });
    };

    const item = () => storeView().snapshot.items.find((row) => row.title === "Renew passport");

    let prev = await writeId();
    await openRowMenuAndChoose("Flag");
    await waitConfirmedAfter(prev);
    expect(item()?.flagged).toBe(true);
    await vi.waitFor(() => expect(document.body.textContent).toContain("Flagged"));

    prev = await writeId();
    await openRowMenuAndChoose("Unflag");
    await waitConfirmedAfter(prev);
    expect(item()?.flagged).toBe(false);

    prev = await writeId();
    await openRowMenuAndChoose("Snooze 15m");
    await waitConfirmedAfter(prev);
    expect(item()?.snoozedUntilMs).toBe(baseNow + 15 * 60_000);

    prev = await writeId();
    await openRowMenuAndChoose("Snooze 1h");
    await waitConfirmedAfter(prev);
    expect(item()?.snoozedUntilMs).toBe(baseNow + 60 * 60_000);

    prev = await writeId();
    await openRowMenuAndChoose("Snooze until Tomorrow");
    await waitConfirmedAfter(prev);
    expect(item()?.snoozedUntilMs).toBe(snoozeTargetMs(baseNow, "tomorrow"));

    const targetId = item()?.id ?? "";
    await openRowMenuAndChoose("Delete");
    await vi.waitFor(() => {
      expect(storeView().hiddenIds.has(targetId)).toBe(true);
      expect(button("More actions for Renew passport")).toBeUndefined();
    });
  });
});
