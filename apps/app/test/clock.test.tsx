// @vitest-environment happy-dom
import type { ClockSnapshot } from "@repo/launcher-records";
import { type Context, Effect, Layer, Schema, type Stream } from "effect";
import { HttpClient, HttpClientError, HttpClientResponse } from "effect/http";
import { TestClock } from "effect/testing";
import { afterEach, describe, expect, it } from "vitest";
import * as ClockView from "../gen/app__clock.effect.vibe";
import * as Alarms from "../gen/app__clock__alarms.effect.vibe";
import * as Stopwatch from "../gen/app__clock__stopwatch.effect.vibe";
import * as Timers from "../gen/app__clock__timers.effect.vibe";
import * as World from "../gen/app__clock__world.effect.vibe";
import * as Toasts from "../gen/app__notices__toasts.effect.vibe";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import * as Shell from "../gen/app__shell.effect.vibe";
import { at } from "../src/areas.ts";
import { screenReadCommand, screenReadReply, screenRunNow, screenShown, screenVisit, type ScreenOperation } from "../src/assistant/screen-control.vibe";
import alertOverlayArea from "../src/clock/alertOverlay.tsx";
import clockCardsArea from "../src/clock/cards.tsx";
import { WORLD_CITIES } from "../src/clock/cities.ts";
import { deleteAlarmWithUndo } from "../src/clock/alarms.vibe";
import clockArea from "../src/clock/index.tsx";
import { createClockRecords } from "../src/clock/records.ts";
import { activeClockRecords, activeClockTicks } from "../src/clock/shelf.vibe";
import { syncClockNow } from "../src/clock/sync.vibe";
import { nextAlarmFireAt } from "../src/clock/time.ts";
import { fromAreas } from "../src/home/cards.vibe";
import home from "../src/home/index.tsx";
import { agentAt } from "../src/platform/agent.vibe";
import { phoneClockAlerts } from "../src/platform/clock-alerts.vibe";
import { cloudAt } from "../src/platform/cloud.vibe";
import { pagePlatform } from "../src/platform/platform.vibe";
import { button, choose, closeAll, drawn, fill, only, openOver, press, pressOnTop, seen, underAct, until } from "./alpha.tsx";
import { installClockScheduler, syncedClock } from "./fakes/clock.ts";
import { plugIn } from "./fakes/phone.ts";
import { answering, fetched } from "./fakes/routes.ts";

underAct();

type ClockWrite = Omit<ClockSnapshot, "world"> & { readonly world?: ClockSnapshot["world"]; readonly worldBaseVersion?: number };

interface RemoteClock {
  snapshot: ClockSnapshot;
  puts: number;
  gets: number;
  offline: boolean;
  waitForPut: () => Promise<void>;
  notifyPut: () => void;
  putReply?: Promise<void>;
  answerPut?: (saved: ClockSnapshot) => ClockSnapshot;
  lastPut?: ClockWrite;
  beforeWorldPut?: () => void;
}

function emptyRemote(nowMs: number): RemoteClock {
  const waiters: (() => void)[] = [];
  return {
    snapshot: { version: 0, updatedAtMs: nowMs, alarms: [], timers: [], world: [], deletedAlarmIds: [], deletedTimerIds: [] },
    puts: 0,
    gets: 0,
    offline: false,
    waitForPut() {
      return new Promise((resolve) => {
        waiters.push(resolve);
      });
    },
    notifyPut() {
      for (const resolve of waiters.splice(0)) resolve();
    },
  };
}

function fakeHttp(answer: ReturnType<typeof answering>) {
  return Layer.succeed(HttpClient.HttpClient, HttpClient.make((request, url, signal) => Effect.tryPromise({
    try: () => fetched(answer, url, { method: request.method, headers: request.headers, body: request.body._tag === "Uint8Array" ? request.body.body : undefined, signal }),
    catch: (cause) => new HttpClientError.HttpClientError({ reason: new HttpClientError.TransportError({ request, cause }) }),
  }).pipe(Effect.map((response) => HttpClientResponse.fromWeb(request, response)))));
}

const withClock = [
  ...only("home", "notice"),
  at("view:Clock", () => Promise.resolve({ default: clockArea })),
  at("overlay", () => Promise.resolve({ default: alertOverlayArea })),
  at("home/cards", () => Promise.resolve({ default: clockCardsArea })),
];

function makePlatform(startMs: number, remote: RemoteClock) {
  const agentAnswer = answering([
    (request, url) => (request.method === "GET" && url.pathname === "/api/health" ? Response.json({ ready: true }) : undefined),
    (request, url) => {
      if (url.pathname !== "/api/alpha/clock") return undefined;
      if (remote.offline) return new Response("offline", { status: 503 });
      if (request.method === "GET") {
        remote.gets += 1;
        return Response.json(remote.snapshot);
      }
      if (request.method === "PUT") {
        remote.puts += 1;
        return request.json().then((body: ClockWrite) => {
          remote.lastPut = body;
          if (body.world !== undefined) {
            remote.beforeWorldPut?.();
            if (body.worldBaseVersion !== remote.snapshot.version) {
              remote.notifyPut();
              return Response.json({ error: "clock_world_conflict" }, { status: 409 });
            }
          }
          remote.snapshot = syncedClock(remote.snapshot, body, body.updatedAtMs);
          const reply = Response.json(remote.answerPut?.(remote.snapshot) ?? remote.snapshot);
          remote.notifyPut();
          return remote.putReply === undefined ? reply : remote.putReply.then(() => reply);
        });
      }
      return undefined;
    },
  ]);
  const cloudAnswer = answering([]);
  return Layer.provideMerge(
    pagePlatform(
      Layer.provide(agentAt("http://agent.test"), fakeHttp(agentAnswer)),
      Layer.provide(cloudAt("http://cloud.test"), fakeHttp(cloudAnswer)),
    ),
    Layer.provideMerge(Layer.effectDiscard(TestClock.setTime(startMs)), TestClock.layer()),
  );
}

let scheduler: ReturnType<typeof installClockScheduler> | undefined;
afterEach(async () => {
  await closeAll();
  scheduler?.unplug();
  scheduler = undefined;
  document.body.innerHTML = "";
});

async function mountClock(startMs: number, remote: RemoteClock, onDevice = false) {
  const page = makePlatform(startMs, remote);
  const platform = onDevice ? Layer.merge(page, phoneClockAlerts) : page;
  const { alpha, close } = await openOver(platform, withClock);
  const runtime = clockArea.runtime(alpha);
  const currentShell = await alpha.runtime.runPromise(Shell.Machine.use((m) => m.get()));
  if (!Shell.showing(currentShell, "Clock")) {
    await until(alpha, home.runtime(alpha), Home, (h) => h.tiles.load.status === "Loaded");
    await press("Clock");
  }
  await until(alpha, alpha.runtime, Shell.Machine, (s) => Shell.showing(s, "Clock"));
  await until(alpha, runtime, ClockView.Machine, () => true);

  const advance = async (ms: number) => {
    await drawn(() => alpha.runtime.runPromise(TestClock.adjust(ms)));
  };
  const waitFor = async <I, S>(key: Context.Key<I, { readonly changes: Stream.Stream<S> }>, ok: (state: S) => boolean) => {
    await until(alpha, runtime as never, key as never, ok);
  };
  return { alpha, runtime, advance, waitFor, close };
}

function clickTab(name: string) {
  return drawn(() => {
    const tab = [...document.querySelectorAll<HTMLElement>("[role=tab]")].find((el) => el.textContent === name);
    if (!tab) throw new Error(`no tab ${name}`);
    tab.focus();
    tab.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, button: 0 }));
    tab.click();
  });
}

describe("Clock journeys", () => {
  it("Alarms create, edit, toggle, undoable delete with real Toasts, ring, snooze, dismiss, and missed recovery (spec/app/clock/alarms.md, \"Story: Manage my alarms\"; spec/app/clock/alarms.md, \"Story: Ring, snooze, dismiss, and recover alarms\")", async () => {
    const startMs = new Date(2026, 10, 24, 6, 58, 0, 0).getTime();
    const remote = emptyRemote(startMs);
    const { runtime, advance, waitFor } = await mountClock(startMs, remote);

    // spec/app/clock/index.md, "Back closes an open sheet before leaving Clock"
    expect(clockArea).toBeDefined();
    expect(alertOverlayArea).toBeDefined();
    expect(clockCardsArea).toBeDefined();
    await clickTab("Alarms");
    await press("Add alarm");
    await waitFor(ClockView.Machine, (s) => s.sheet.tag === "NewAlarm");
    await drawn(() => runtime.runPromise(ClockView.Machine.use((m) => m.send({ type: "back" }))));
    await waitFor(ClockView.Machine, (s) => s.sheet.tag === "NoSheet");

    // spec/app/clock/alarms.md, "Creating an alarm assigns the next id and schedules it enabled when under the limit"
    await press("Add alarm");
    await fill("Alarm label", "Morning workout");
    await pressOnTop("Weekdays");
    await pressOnTop("Save");
    await waitFor(Alarms.Machine, (s) => s.items.length === 1);
    expect(document.body.textContent).toContain("Morning workout");
    expect(document.body.textContent).toContain("Weekdays");
    expect(document.body.textContent).toContain("7:00");
    // spec/app/clock/alarms.md, "A new alarm snoozes for ten minutes until the owner picks another length"
    await waitFor(Alarms.Machine, (s) => s.items[0]?.snoozeMinutes === 10);

    // spec/app/clock/alarms.md, "Toggling an alarm enables it for its next fire time or disables it cleanly to idle"
    const toggle = document.querySelector<HTMLElement>("[role=switch][aria-label^='Toggle alarm']");
    if (!toggle) throw new Error("missing alarm toggle");
    await drawn(() => toggle.click());
    await waitFor(Alarms.Machine, (s) => s.items[0]?.enabled === false);
    await drawn(() => toggle.click());
    await waitFor(Alarms.Machine, (s) => s.items[0]?.enabled === true);

    // spec/app/clock/alarms.md, "Deleting an alarm holds it for a five-second Undo window before committing removal"
    await press("Add alarm");
    await fill("Alarm label", "Backup alarm");
    await pressOnTop("Save");
    await waitFor(Alarms.Machine, (s) => s.items.length === 2);
    await drawn(() => runtime.runPromise(syncClockNow()));

    const bareDeletes = [...document.querySelectorAll<HTMLButtonElement>("button")].filter((b) => (b.getAttribute("aria-label") ?? "").startsWith("Delete alarm"));
    expect(bareDeletes).toHaveLength(0);
    const alarmMenus = () => [...document.querySelectorAll<HTMLButtonElement>("button")].filter((b) => (b.getAttribute("aria-label") ?? "").startsWith("Alarm options "));
    if (alarmMenus().length < 2) throw new Error("missing alarm option menus");
    await choose(alarmMenus()[0]?.getAttribute("aria-label") ?? "", "Delete");
    await waitFor(Alarms.Machine, (s) => s.items.length === 1 && s.hasHidden);
    await waitFor(Toasts.Machine, (s) => s.showing && s.current.undo);

    // spec/app/clock/alarms.md, "Syncing from the resident agent admits only valid, unique, bounded alarm lists"
    await drawn(() => runtime.runPromise(syncClockNow()));
    remote.snapshot = {
      ...remote.snapshot,
      version: remote.snapshot.version + 1,
      world: [{ id: "tokyo", city: "Tokyo", region: "Japan", timeZone: "Asia/Tokyo", order: 0 }],
    };
    await drawn(() => runtime.runPromise(syncClockNow()));
    const held = await runtime.runPromise(Alarms.Machine.use((m) => m.get()));
    const world = await runtime.runPromise(World.Machine.use((m) => m.get()));
    expect({
      held: held.hasHidden,
      visibleAlarms: held.items.length,
      syncedAlarms: remote.snapshot.alarms.length,
      tombstones: remote.snapshot.deletedAlarmIds,
      syncedCities: world.cities.length,
    }).toEqual({ held: true, visibleAlarms: 1, syncedAlarms: 2, tombstones: [], syncedCities: 1 });

    await press("Undo");
    await waitFor(Alarms.Machine, (s) => s.items.length === 2 && !s.hasHidden);
    expect(document.body.textContent).toContain("Morning workout");
    await drawn(() => runtime.runPromise(syncClockNow()));
    await drawn(() => runtime.runPromise(syncClockNow()));
    expect({ labels: remote.snapshot.alarms.map((a) => a.label).sort(), deleted: remote.snapshot.deletedAlarmIds })
      .toEqual({ labels: ["Backup alarm", "Morning workout"], deleted: [] });
    await waitFor(Alarms.Machine, (s) => s.items.length === 2);

    await choose(alarmMenus()[1]?.getAttribute("aria-label") ?? "", "Delete");
    await waitFor(Alarms.Machine, (s) => s.items.length === 1 && s.hasHidden);
    await advance(5_500);
    await waitFor(Alarms.Machine, (s) => s.items.length === 1 && !s.hasHidden);
    await expect.poll(() => ({ count: remote.snapshot.alarms.length, deleted: remote.snapshot.deletedAlarmIds.length })).toEqual({ count: 1, deleted: 1 });

    // spec/app/clock/alarms.md, "An enabled alarm rings only once its scheduled or snoozed time has come"
    await advance(120_000);
    await waitFor(Alarms.Machine, (s) => s.items[0]?.phase === "Ringing");
    await waitFor(ClockView.Machine, (s) => s.ringingAlarm === 1 && s.soundOn);
    const alertEl = document.querySelector<HTMLElement>("[role=alertdialog][aria-label='Ringing alarm']");
    expect(alertEl).not.toBeNull();
    expect(alertEl?.className).toContain("z-alert");
    expect(alertEl?.className).toContain("top-[var(--alpha-safe-top)]");
    expect(alertEl?.className).not.toContain("z-50");

    // spec/app/clock/index.md, "Muting silences alert audio while keeping the alert visible"
    await press("Mute alarm sound");
    await waitFor(ClockView.Machine, (s) => s.muted && !s.soundOn);

    // spec/app/clock/alarms.md, "Snoozing a ringing alarm schedules it for its snooze duration in the future"
    await press("Snooze 10m");
    await waitFor(Alarms.Machine, (s) => s.items[0]?.phase === "Snoozed");
    expect(document.querySelector("[role=alertdialog][aria-label='Ringing alarm']")).toBeNull();

    // spec/app/clock/alarms.md, "Dismissing disables a one-off alarm and advances a repeating alarm to its next occurrence"
    await advance(10 * 60_000);
    await waitFor(Alarms.Machine, (s) => s.items[0]?.phase === "Ringing");
    await press("Dismiss");
    await waitFor(Alarms.Machine, (s) => s.items[0]?.phase === "Idle" && s.items[0]?.enabled === true);

    // spec/app/clock/alarms.md, "A ringing alarm that goes unanswered for ten minutes auto-silences and is marked missed": the ten-minute snooze ends at 7:10, so this one-off alarm is set for 7:11, a minute ahead.
    await press("Add alarm");
    for (let step = 0; step < 11; step++) await pressOnTop("Increase minute");
    await fill("Alarm label", "One-off tea");
    await pressOnTop("Save");
    await waitFor(Alarms.Machine, (s) => s.items.length === 2);
    await advance(60_000);
    await waitFor(Alarms.Machine, (s) => s.items.some((a) => a.phase === "Ringing"));
    await advance(600_000);
    await waitFor(Alarms.Machine, (s) => s.items.some((a) => a.missed && !a.enabled));
    expect(document.body.textContent).toContain("Missed alarm:");
    await press("Dismiss");
    await waitFor(Alarms.Machine, (s) => s.items.every((a) => !a.missed));
  });

  it("Concurrent timers, +1:00 extension while ringing, alarm ring priority over timer, and a running timer first on Home (spec/app/clock/timers.md, \"Story: Run multiple countdown timers\"; spec/app/clock/index.md, \"A ringing alarm takes priority over a ringing timer\"; spec/app/home/cards.md, \"Story: See my running timer first\")", async () => {
    const startMs = new Date(2026, 10, 24, 9, 0, 0, 0).getTime();
    const remote = emptyRemote(startMs);
    const host = installClockScheduler();
    scheduler = host;
    remote.offline = true;
    const { alpha, runtime, advance, waitFor } = await mountClock(startMs, remote, true);

    await clickTab("Timers");
    await waitFor(ClockView.Machine, (s) => s.tab === "Timers");

    // spec/app/clock/timers.md, "Creating a timer adds a ready or running countdown under the limit"
    await press("Start 1m timer");
    await press("Start 5m timer");
    await expect.poll(() => host.alerts().map(({ title, at }) => ({ title, at }))).toEqual([
      { title: "1m timer", at: startMs + 60_000 }, { title: "5m timer", at: startMs + 300_000 },
    ]);
    expect(host.projection().ready).toBe(false);
    remote.offline = false;
    await drawn(() => runtime.runPromise(syncClockNow()));
    await expect.poll(() => host.projection().ready).toBe(true);
    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts": Clock has notifications enabled by default without asking for notification permission.
    expect(button("Allow notifications")).toBeUndefined();
    expect(document.body.textContent).not.toContain("Notifications off");
    await waitFor(Timers.Machine, (s) => s.items.length === 2 && s.items.every((t) => t.status === "Running"));

    // spec/app/clock/timers.md, "Starting, pausing, and resuming preserve remaining time accurately"
    await advance(10_000);
    await press("Pause 5m timer");
    await waitFor(Timers.Machine, (s) => s.items.some((t) => t.status === "Paused"));
    await expect.poll(() => host.alerts().map(({ id }) => id)).toEqual([1]);
    expect(host.projection().known).toHaveLength(2);
    expect(new Set(host.projection().known.map((entry) => entry.remoteId)).size).toBe(2);
    await press("Resume 5m timer");
    await expect.poll(() => host.alerts().at(-1)?.at).toBe(startMs + 300_000);
    await waitFor(Timers.Machine, (s) => s.items.every((t) => t.status === "Running"));

    // spec/app/clock/timers.md, "A running timer finishes only at or after its end time, and dismissing or resetting returns it to ready"
    await advance(50_000);
    await waitFor(Timers.Machine, (s) => s.items[0]?.status === "Ringing");
    await waitFor(ClockView.Machine, (s) => s.ringingTimer === 1);
    const timerAlert = document.querySelector<HTMLElement>("[role=alertdialog][aria-label='Ringing timer']");
    expect(timerAlert).not.toBeNull();
    expect(timerAlert?.className).toContain("z-alert");
    expect(timerAlert?.className).toContain("top-[var(--alpha-safe-top)]");

    // spec/app/clock/timers.md, "Adding time extends a running or paused timer and restarts a ringing timer"
    await press("+1:00");
    await waitFor(Timers.Machine, (s) => s.items[0]?.status === "Running");
    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"; spec/app/clock/index.md, "Back closes an open sheet before leaving Clock"
    await clickTab("Alarms");
    await press("Add alarm");
    await fill("Alarm label", "Morning swim");
    await advance(60_000);
    await waitFor(Timers.Machine, (s) => s.items[0]?.status === "Ringing");
    const countdown = host.alerts().find((item) => item.kind === "timer" && item.id === 1);
    if (!countdown) throw new Error("Extended countdown was not scheduled");
    await drawn(() => host.tap({ kind: "timer", remoteId: countdown.remoteId, token: "extended-countdown" }));
    await expect.poll(() => host.pending()).toBeUndefined();
    await drawn(() => alpha.back());
    expect(await runtime.runPromise(ClockView.Machine.use((m) => m.get()))).toMatchObject({
      ringingTimer: 1, sheet: { tag: "NewAlarm" }, tab: "Alarms",
    });
    await press("Stop");
    await waitFor(Timers.Machine, (s) => s.items[0]?.status === "Ready");
    expect(document.querySelector<HTMLInputElement>('input[aria-label="Alarm label"]')?.value).toBe("Morning swim");
    await drawn(() => alpha.back());
    await waitFor(ClockView.Machine, (s) => s.sheet.tag === "NoSheet" && s.tab === "Alarms");
    await clickTab("Timers");
    await expect.poll(() => host.alerts().map(({ id }) => id)).toEqual([2]);

    await press("Start 1m timer");
    await clickTab("Alarms");
    await press("Add alarm");
    for (let step = 0; step < 2; step++) await pressOnTop("Increase hour");
    for (let step = 0; step < 5; step++) await pressOnTop("Increase minute");
    await fill("Alarm label", "Breakfast");
    await pressOnTop("Save");
    await clickTab("World");
    await advance(180_000);
    await waitFor(ClockView.Machine, (s) => s.ringingAlarm === 1);
    await waitFor(Timers.Machine, (s) => s.items.filter((item) => item.status === "Ringing").length === 2);
    await drawn(() => alpha.runtime.runPromise(Shell.Machine.use((m) => m.send({ type: "goHome" }))));
    await until(alpha, alpha.runtime, Shell.Machine, (s) => !Shell.showing(s, "Clock"));
    host.installStandalone();
    const thirdTimer = host.alerts().find((item) => item.kind === "timer" && item.id === 3);
    if (!thirdTimer) throw new Error("Third countdown was not scheduled");
    const tap = { kind: "timer" as const, remoteId: thirdTimer.remoteId, token: "third-countdown" };
    await drawn(() => host.tap(tap));
    await until(alpha, alpha.runtime, Shell.Machine, (s) => Shell.showing(s, "Clock"));
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Breakfast");
    expect(host.pending()).toEqual(tap);
    await press("Mute alarm sound");
    await waitFor(ClockView.Machine, (s) => s.muted && !s.soundOn);
    await press("Dismiss");
    await waitFor(ClockView.Machine, (s) => s.tab === "Timers" && s.ringingTimer === 3 && !s.muted && s.soundOn);
    await expect.poll(() => host.pending()).toBeUndefined();
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("1m timer");
    await press("Stop");
    await waitFor(ClockView.Machine, (s) => s.ringingTimer === 2);
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("5m timer");
    await press("Stop");

    // spec/app/clock/index.md, "Back closes an open sheet before leaving Clock": New timer is a page of its own, and Back returns to Timers
    await press("New timer");
    await waitFor(ClockView.Machine, (s) => s.sheet.tag === "NewTimer");
    expect({ tabs: document.querySelector("[role=tablist]"), dialog: document.querySelector("[role=dialog]") }).toEqual({ tabs: null, dialog: null });
    await press("Back to timers");
    await waitFor(ClockView.Machine, (s) => s.sheet.tag === "NoSheet" && s.tab === "Timers");
    await press("New timer");
    await fill("Minutes", "2");
    await fill("Timer label", "Tea");
    await press("Start");
    await waitFor(Timers.Machine, (s) => s.items.some((t) => t.durationMs === 120_000 && t.status === "Running"));
    await waitFor(ClockView.Machine, (s) => s.sheet.tag === "NoSheet" && s.tab === "Timers");
    expect(document.body.textContent).toContain("Tea");
    await drawn(() => alpha.runtime.runPromise(Shell.Machine.use((m) => m.send({ type: "goHome" }))));
    expect(host.foreground()).toBe("");
    // spec/app/home/cards.md, "A running or ringing timer is always the first card, and the next alarm is never drawn beside it": the timer is a card of the day's one row, ahead of the Workflows card, and the Breakfast alarm waits behind it
    await drawn(() => fromAreas.flows({ rows: [{ title: "Morning brief", detail: "Daily" }], freshness: "UpToDate" }));
    const rows = () => [...document.querySelectorAll("section[aria-label='Your day']")].map((row) => [...row.querySelectorAll("button")].map((card) => card.getAttribute("aria-label") ?? card.textContent ?? ""));
    await expect.poll(() => {
      const [day, ...others] = rows();
      return { rows: 1 + others.length, first: day?.[0]?.startsWith("Clock timer: Tea "), workflows: day?.some((card) => card.startsWith("Morning brief")), alarm: day?.some((card) => card.startsWith("Clock alarm")) };
    }).toEqual({ rows: 1, first: true, workflows: true, alarm: false });
    await drawn(() => fromAreas.flows({ rows: [], freshness: "UpToDate" }));
    await press("Clock");
    await expect.poll(() => host.foreground()).toBe("Clock");
    await until(alpha, alpha.runtime, Shell.Machine, (s) => !Shell.showing(s, "Clock"));
  });

  it('Opens the tapped timer after Clock restores its alerts (spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts")', async () => {
    const startMs = new Date(2026, 10, 24, 9, 0, 0, 0).getTime();
    const remote = emptyRemote(startMs);
    remote.snapshot = {
      ...remote.snapshot,
      version: 1,
      timers: Object.entries({ "timer-1": "First countdown", "agent-countdown": "Tapped countdown" }).map(([id, label]): ClockSnapshot["timers"][number] => ({
        id, label, durationMs: 60_000, remainingMs: 0, status: "ringing",
        startedAtMs: null, endAtMs: null, ringStartedAtMs: startMs - 1_000, revision: 1, updatedAtMs: startMs,
      })),
    };
    remote.offline = true;
    const host = installClockScheduler();
    scheduler = host;
    const tap = { kind: "timer" as const, remoteId: "agent-countdown", token: "cold-countdown" };
    host.tap(tap);

    const { runtime, advance } = await mountClock(startMs, remote, true);
    await advance(1_000);
    expect(host.pending()).toEqual(tap);
    remote.offline = false;
    await drawn(async () => {
      await runtime.runPromise(syncClockNow());
      await expect.poll(() => host.pending()).toBeUndefined();
    });
    await expect.poll(() => document.querySelector("[role=alertdialog][aria-label='Ringing timer']")?.textContent ?? "").toContain("Tapped countdown");
  });

  it('Opens the requested tab on the standalone Clock and preserves an open editor (spec/app/clock/index.md, "Switching tabs happens when no sheet is open")', async () => {
    const startMs = new Date(2026, 10, 24, 9).getTime();
    const replies: { readonly claimId: string; readonly switched: boolean; readonly result: string }[] = [];
    const unplug = plugIn({ AlphaContext: () => ({
      publish: () => ({ published: true }),
      clear: () => ({ cleared: true }),
      replyAction: (receipt: (typeof replies)[number]) => {
        replies.push(receipt);
        return { delivered: true };
      },
    }) });
    try {
      const { alpha, close } = await openOver(makePlatform(startMs, emptyRemote(startMs)), withClock, { surface: { mode: "app", view: "Clock" } });
      const selected = () => document.querySelector('[role="tab"][aria-selected="true"]')?.textContent;
      const openTab = (clockTab: string, claimId: string) => drawn(() => window.dispatchEvent(new CustomEvent("alpha-intent", { detail: {
        uri: "alpha://clock/", claimId, payload: JSON.stringify({ view: "Clock", clockTab }),
      } })));
      await until(alpha, alpha.runtime, Shell.Machine, (state) => Shell.showing(state, "Clock"));
      await expect.poll(selected).toBe("World");
      await openTab("Stopwatch", "show-stopwatch");
      await expect.poll(selected).toBe("Stopwatch");
      await openTab("Timers", "show-timers");
      await expect.poll(selected).toBe("Timers");
      await openTab("Alarms", "show-alarms");
      await expect.poll(selected).toBe("Alarms");
      await press("Add alarm");
      await openTab("Stopwatch", "editor-open");
      await openTab("Alarms", "same-tab-editor-open");
      const payload = Schema.decodeUnknownSync(Schema.fromJsonString(Schema.Struct({ clockTab: Schema.optionalKey(Schema.String) })));
      await expect.poll(() => replies.map(({ claimId, switched, result }) => [claimId, switched, payload(result).clockTab])).toEqual([
        ["show-stopwatch", true, "Stopwatch"],
        ["show-timers", true, "Timers"],
        ["show-alarms", true, "Alarms"],
        ["editor-open", false, undefined],
        ["same-tab-editor-open", false, undefined],
      ]);
      expect(selected()).toBe("Alarms");
      await close();
    } finally {
      unplug();
    }
  });

  it("Stopwatch laps, fastest/slowest highlight, pause, resume, reset, and visibility ticker gating (spec/app/clock/stopwatch.md, \"Story: Time laps with the stopwatch\")", async () => {
    const startMs = new Date(2026, 10, 24, 10, 0, 0, 0).getTime();
    const remote = emptyRemote(startMs);
    const { runtime, advance, waitFor } = await mountClock(startMs, remote);

    await clickTab("Stopwatch");
    await waitFor(ClockView.Machine, (s) => s.tab === "Stopwatch");

    // spec/app/clock/stopwatch.md, "Start, pause, resume, lap, reset, and reopen keep elapsed time and laps consistent"
    await press("Start");
    await waitFor(Stopwatch.Machine, (s) => s.status === "Running");
    await advance(1500);
    await press("Lap");
    await advance(800);
    await press("Lap");
    await advance(2200);
    await press("Lap");
    await waitFor(Stopwatch.Machine, (s) => s.laps.length === 3);

    // spec/app/clock/stopwatch.md, "Best and worst lap indices are computed only when at least two laps exist"
    expect(document.body.textContent).toContain("Lap 2 · Fastest");
    expect(document.body.textContent).toContain("Lap 3 · Slowest");

    const ticks = await runtime.runPromise(activeClockTicks());
    await advance(150);
    const tickWhileVisible = ticks.stopwatchNow.snapshot();
    await seen(false);
    await advance(500);
    expect(ticks.stopwatchNow.snapshot()).toBe(tickWhileVisible);
    await seen(true);
    await advance(150);
    expect(ticks.stopwatchNow.snapshot()).toBeGreaterThan(tickWhileVisible);

    await press("Pause");
    await waitFor(Stopwatch.Machine, (s) => s.status === "Paused");
    await press("Reset");
    await waitFor(Stopwatch.Machine, (s) => s.status === "Reset" && s.laps.length === 0);
  });

  it("World Clock add, search, reorder, and remove cities (spec/app/clock/world.md, \"Story: Track times around the world\")", async () => {
    const startMs = new Date(2026, 10, 24, 12, 0, 0, 0).getTime();
    const remote = emptyRemote(startMs);
    const { waitFor, close } = await mountClock(startMs, remote);

    // spec/app/clock/index.md, "Clock holds its active tab, starting on World, the sheet showing over it, any ringing alarm or timer, and whether alert audio is active"
    await waitFor(ClockView.Machine, (s) => s.tab === "World");
    expect([...document.querySelectorAll("[role=tab]")].map((tab) => tab.textContent)).toEqual(["World", "Alarms", "Timers", "Stopwatch"]);

    // spec/app/clock/world.md, "Adding a city appends it once while under the limit"
    await press("Add city");
    await fill("Search cities", "Tokyo");
    const tokyoRow = [...document.querySelectorAll<HTMLElement>("[role=dialog] button")].find((b) => (b.textContent ?? "").includes("Tokyo"));
    if (!tokyoRow) throw new Error("missing Tokyo city row");
    await drawn(() => tokyoRow.click());
    await waitFor(World.Machine, (s) => s.cities.length === 1);

    await press("Add city");
    await fill("Search cities", "London");
    const londonRow = [...document.querySelectorAll<HTMLElement>("[role=dialog] button")].find((b) => (b.textContent ?? "").includes("London"));
    if (!londonRow) throw new Error("missing London city row");
    await drawn(() => londonRow.click());
    await waitFor(World.Machine, (s) => s.cities.length === 2);

    // spec/app/clock/world.md, "Moving a city places it immediately before or after another pinned city without changing the set of cities"
    expect([button("Move London up"), button("Remove Tokyo")].every((entry) => entry === undefined)).toBe(true);
    await choose("London options", "Move up");
    await waitFor(World.Machine, (s) => s.cities.length === 2);
    await drawn(() => button("London options")?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true })));
    const firstMoveUp = [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((one) => one.textContent === "Move up");
    expect(firstMoveUp?.getAttribute("aria-disabled")).toBe("true");
    await drawn(() => document.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true })));

    // spec/app/clock/world.md, "Removing a city drops it from the list"
    await choose("Tokyo options", "Remove");
    await waitFor(World.Machine, (s) => s.cities.length === 1);
    expect(document.body.textContent).not.toContain("Tokyo");

    const hanoi = WORLD_CITIES.find((c) => c.city === "Hanoi");
    expect(hanoi?.timeZone).toBe("Asia/Ho_Chi_Minh");

    // spec/app/clock/world.md, "Reopening after a restart keeps the pinned cities as they were": a phone updated from the release before Ponta Delgada, Kabul and Darwin joined the catalog kept Tokyo and London under the ids that release gave them.
    await close();
    localStorage.setItem("alpha/app/clock/world@1", JSON.stringify({ cities: [118, 40] }));
    const offline = emptyRemote(startMs);
    offline.offline = true;
    const updated = await mountClock(startMs, offline);
    await clickTab("World");
    await updated.waitFor(World.Machine, (s) => s.cities.length === 2);
    expect([button("Tokyo options"), button("London options")].map(Boolean)).toEqual([true, true]);
  });

  const oxford = { id: "agent-ox", city: "Oxford", region: "England", timeZone: "Europe/London" };
  const london = { id: "agent-ldn", city: "London", region: "England", timeZone: "Europe/London" };
  const tokyo = { id: "agent-tky", city: "Tokyo", region: "Japan", timeZone: "Asia/Tokyo" };
  const paris = { id: "agent-par", city: "Paris", region: "France", timeZone: "Europe/Paris" };
  const ordered = (...rows: typeof oxford[]) => rows.map((row, order) => ({ ...row, order }));

  it('Leaves all agent cities untouched on an unrelated timer edit, even when an unknown city shares a zone (spec/app/clock/world.md, "Syncing from the resident agent admits only valid, unique, bounded city lists")', async () => {
    const startMs = new Date(2026, 10, 24, 9).getTime();
    const remote = emptyRemote(startMs);
    remote.snapshot = { ...remote.snapshot, version: 1, world: ordered(oxford, tokyo), timers: [teaTimer(startMs)] };
    const { runtime, waitFor } = await mountClock(startMs, remote);
    await waitFor(World.Machine, (s) => s.cities.length > 0);
    expect((await runtime.runPromise(World.Machine.use((m) => m.get()))).cities).toEqual([118]);
    remote.snapshot = { ...remote.snapshot, version: 2, world: ordered(oxford, paris) };
    await clickTab("Timers");
    const sent = remote.waitForPut();
    await press("Add 1 minute to Tea");
    await sent;
    expect(remote.lastPut).not.toHaveProperty("world");
    expect(remote.lastPut).not.toHaveProperty("worldBaseVersion");
    expect(remote.snapshot.world).toEqual(ordered(oxford, paris));
    await drawn(() => runtime.runPromise(syncClockNow()));
    expect((await runtime.runPromise(World.Machine.use((m) => m.get()))).cities).toEqual([45]);
  });

  it('Merges offline removals on both sides and keeps new cities alongside a pending timer across restart (spec/app/clock/world.md, "Removing a city drops it from the list")', async () => {
    const startMs = new Date(2026, 10, 24, 9).getTime();
    const remote = emptyRemote(startMs);
    remote.snapshot = { ...remote.snapshot, version: 1, world: ordered(oxford, london, tokyo), timers: [teaTimer(startMs)] };
    const first = await mountClock(startMs, remote);
    await first.waitFor(World.Machine, (s) => s.cities.length === 2);
    remote.offline = true;
    await choose("London options", "Remove");
    await first.waitFor(World.Machine, (s) => s.cities.length === 1);
    await clickTab("Timers");
    await press("Add 1 minute to Tea");
    await first.waitFor(Timers.Machine, (s) => s.items[0]?.remainingMs === 120_000);
    await first.close();
    const { runtime } = await mountClock(startMs, remote);
    remote.snapshot = { ...remote.snapshot, version: 2, world: ordered(oxford, london, paris) };
    remote.offline = false;
    await drawn(() => runtime.runPromise(syncClockNow()));
    expect(remote.snapshot.world).toEqual(ordered(oxford, paris));
    expect(remote.snapshot.timers[0]?.remainingMs).toBe(120_000);
    expect((await runtime.runPromise(World.Machine.use((m) => m.get()))).cities).toEqual([45]);
    expect((await runtime.runPromise(activeClockRecords())).snapshot().dirty).toBe(false);
  });

  async function mountLondonAndTokyo() {
    const startMs = new Date(2026, 10, 24, 9).getTime();
    const remote = emptyRemote(startMs);
    remote.snapshot = { ...remote.snapshot, version: 1, world: ordered(london, tokyo) };
    const { runtime, waitFor } = await mountClock(startMs, remote);
    await waitFor(World.Machine, (s) => s.cities.length === 2);
    return { startMs, remote, runtime };
  }

  it('Reads the latest agent list before a move and retains agent ids and unlisted cities across a reset (spec/app/clock/world.md, "Moving a city places it immediately before or after another pinned city without changing the set of cities")', async () => {
    const { startMs, remote, runtime } = await mountLondonAndTokyo();
    remote.snapshot = { ...remote.snapshot, version: 2, world: ordered(london, oxford, tokyo) };
    const sent = remote.waitForPut();
    await choose("Tokyo options", "Move up");
    await sent;
    expect(remote.snapshot.world).toEqual(ordered(tokyo, oxford, london));
    expect(remote.lastPut?.worldBaseVersion).toBe(2);
    await drawn(() => runtime.runPromise(syncClockNow()));
    remote.snapshot = emptyRemote(startMs).snapshot;
    await drawn(() => runtime.runPromise(syncClockNow()));
    expect(remote.snapshot.world).toEqual(ordered(tokyo, oxford, london));
    expect(remote.lastPut?.worldBaseVersion).toBe(0);
  });

  it('Retains a removal when the agent adds a city between read and write (spec/app/clock/world.md, "Removing a city drops it from the list")', async () => {
    const { remote, runtime } = await mountLondonAndTokyo();
    remote.beforeWorldPut = () => {
      delete remote.beforeWorldPut;
      remote.snapshot = { ...remote.snapshot, version: 2, world: ordered(london, oxford, tokyo) };
    };
    const sent = remote.waitForPut();
    await choose("London options", "Remove");
    await sent;
    expect(remote.lastPut?.worldBaseVersion).toBe(1);
    expect(remote.snapshot.world).toEqual(ordered(london, oxford, tokyo));
    await drawn(() => runtime.runPromise(syncClockNow()));
    expect(remote.lastPut?.worldBaseVersion).toBe(2);
    expect(remote.snapshot.world).toEqual(ordered(oxford, tokyo));
    expect((await runtime.runPromise(activeClockRecords())).snapshot().dirty).toBe(false);
  });

  it('Keeps a valid local timer and its label through invalid replacements while importing peers and honoring deletions (spec/app/clock/timers.md, "Timers are bounded and keep positive durations, non-negative remaining times, and coherent endpoints")', async () => {
    const startMs = Date.UTC(2026, 10, 24, 8);
    const remote = emptyRemote(startMs);
    const held: ClockSnapshot["timers"][number] = {
      id: "agent-pasta", label: "Pasta", durationMs: 120_000, remainingMs: 15_000, status: "paused",
      startedAtMs: null, endAtMs: null, ringStartedAtMs: null, revision: 1, updatedAtMs: startMs,
    };
    remote.snapshot = { ...remote.snapshot, version: 1, timers: [held] };
    const { runtime, waitFor } = await mountClock(startMs, remote);
    const read = () => runtime.runPromise(Timers.Machine.use((machine) => machine.get()));
    await waitFor(Timers.Machine, (s) => s.items.length === 1);
    const prior = (await read()).items[0];
    if (!prior) throw new Error("Expected a paused timer");
    const puts = remote.puts;
    const peer = { ...held, id: "timer-" + prior.id, label: "Tea", remainingMs: 1 };
    const invalid = { ...held, label: "Wrong label", revision: 2, updatedAtMs: startMs + 1, remainingMs: 0 };
    remote.snapshot = {
      ...remote.snapshot, version: 2, timers: [
        peer, invalid,
        { ...held, id: "negative", remainingMs: -1 },
        { ...held, id: "fraction", remainingMs: 1.5 },
        { ...held, id: "overflow", remainingMs: Number.MAX_SAFE_INTEGER },
        { ...held, id: "too-short", durationMs: 999 },
        { ...held, id: "too-long", durationMs: 86_400_001 },
        { ...held, id: "missing-end", status: "running", startedAtMs: startMs },
        { ...held, id: "bad-ready", status: "ready" },
        { ...held, id: "bad-ring", status: "ringing" },
      ],
    };
    await drawn(() => runtime.runPromise(syncClockNow()));
    expect((await read()).items).toEqual([expect.objectContaining({ status: "Paused", remainingMs: 1 }), prior]);
    const records = await runtime.runPromise(activeClockRecords());
    expect(records.timer(prior.id)).toEqual({ remoteId: held.id, label: held.label, updatedAtMs: startMs });
    expect(remote.puts).toBe(puts);

    remote.snapshot = { ...remote.snapshot, version: 3, timers: [peer, invalid], deletedTimerIds: [held.id] };
    await drawn(() => runtime.runPromise(syncClockNow()));
    expect((await read()).items).toEqual([expect.objectContaining({ status: "Paused", remainingMs: 1 })]);
    expect(records.snapshot().timers.has(prior.id)).toBe(false);
  });

  it('A paused extension beyond a day survives sync and offline restart, resumes in full and resets to the original duration (spec/app/clock/timers.md, "Adding time extends a running or paused timer and restarts a ringing timer")', async () => {
    const startMs = Date.UTC(2026, 10, 24, 8);
    const remote = emptyRemote(startMs);
    const day = 86_400_000;
    remote.snapshot = {
      ...remote.snapshot, version: 1,
      timers: [{
        id: "long", label: "Long countdown", durationMs: day, remainingMs: day + 60_000, status: "paused",
        startedAtMs: null, endAtMs: null, ringStartedAtMs: null, revision: 2, updatedAtMs: startMs,
      }],
    };
    const first = await mountClock(startMs, remote);
    await first.waitFor(Timers.Machine, (s) => s.items[0]?.remainingMs === day + 60_000);
    await clickTab("Timers");
    const pushed = remote.waitForPut();
    await press("Add 1 minute to Long countdown");
    await pushed;
    expect(remote.snapshot.timers[0]).toMatchObject({ status: "paused", durationMs: day, remainingMs: day + 120_000 });
    await first.close();

    remote.offline = true;
    const second = await mountClock(startMs + 300_000, remote);
    await second.waitFor(Timers.Machine, (s) => s.items[0]?.status === "Paused" && s.items[0]?.remainingMs === day + 120_000);
    await clickTab("Timers");
    await press("Resume Long countdown");
    await second.waitFor(Timers.Machine, (s) => s.items[0]?.status === "Running" && s.items[0].endAt - s.items[0].startedAt === day + 120_000);
    await press("Reset Long countdown");
    await second.waitFor(Timers.Machine, (s) => s.items[0]?.status === "Ready" && s.items[0].remainingMs === day);
  });

  function teaTimer(startMs: number): ClockSnapshot["timers"][number] {
    return {
      id: "tea", label: "Tea", durationMs: 60_000, remainingMs: 60_000, status: "paused",
      startedAtMs: null, endAtMs: null, ringStartedAtMs: null, revision: 3, updatedAtMs: startMs + 5_000,
    };
  }

  function wakeAlarm(startMs: number): ClockSnapshot["alarms"][number] {
    return {
      id: "wake", hour: 10, minute: 0, daysMask: 0, label: "Wake", sound: "chime", vibrate: true,
      enabled: true, snoozeMinutes: 10, phase: "idle", fireAtMs: nextAlarmFireAt(10, 0, 0, startMs),
      snoozeUntilMs: null, missed: false, revision: 1, updatedAtMs: startMs + 5_000,
    };
  }

  async function openBlankAlarm() {
    const startMs = new Date(2026, 10, 24, 9).getTime();
    const remote = emptyRemote(startMs);
    const saved: ClockSnapshot["alarms"][number] = { ...wakeAlarm(startMs), label: "", sound: "radar", enabled: false, fireAtMs: null };
    remote.snapshot = { ...remote.snapshot, version: 1, alarms: [saved] };
    const { runtime, waitFor } = await mountClock(startMs, remote);
    await waitFor(Alarms.Machine, (s) => s.items.length === 1);
    await clickTab("Alarms");
    const records = await runtime.runPromise(activeClockRecords());
    const alarm = (await runtime.runPromise(Alarms.Machine.use((m) => m.get()))).items[0];
    if (!alarm) throw new Error("Missing saved alarm");
    const settings = records.snapshot().alarms.get(alarm.id);
    if (!settings) throw new Error("Missing saved alarm settings");
    const edit = async () => {
      const trigger = document.querySelector<HTMLButtonElement>('button[aria-label^="Edit alarm "]');
      if (!trigger) throw new Error("Missing alarm editor button");
      await drawn(() => trigger.click());
      await waitFor(ClockView.Machine, (s) => s.sheet.tag === "EditAlarm");
    };
    await edit();
    const visit = () => screenVisit(screenShown("clock", 1, false, true, false), "Fill Alarm label with Wake");
    const fillLabel: ScreenOperation = { type: "screen_fill", label: "Alarm label", value: "Wake" };
    return { runtime, remote, saved, records, alarm, settings, fillLabel, visit, waitFor, startMs, edit };
  }

  it('Retires label, save and discard approvals when a saved alarm loses its settings (spec/app/clock/alarms.md, "Ask Alpha can review a saved alarm only while it is idle and its settings are loaded")', async () => {
    const { records, alarm, settings, fillLabel, visit, remote, startMs } = await openBlankAlarm();
    await pressOnTop("Increase minute");
    const request = (label: string) => screenVisit(screenShown("clock", 1, false, true, false), `Press ${label}`);
    const edits = ["Save", "Cancel"].map((label) => ({
      operation: { type: "screen_press", label } satisfies ScreenOperation,
      before: request(label),
    }));
    for (const { operation, before } of edits) expect(screenRunNow(operation, false, before)).toBe("ControlNeedsReview");
    const original = visit();
    expect(screenRunNow(fillLabel, false, original)).toBe("ControlNeedsReview");
    await drawn(() => records.deleteAlarm(alarm.id));
    expect(screenRunNow(fillLabel, true, original)).toBe("ControlNotRun");
    expect(screenRunNow(fillLabel, false, visit())).toBe("ControlNotRun");
    await drawn(() => records.setAlarm(alarm.id, { updatedAtMs: startMs }));
    expect(screenRunNow(fillLabel, false, visit())).toBe("ControlNotRun");
    for (const partial of [{}, { label: "" }, { sound: "radar" }, { label: "", sound: "missing" }]) {
      await drawn(() => records.restore(JSON.stringify({ alarms: [[alarm.id, partial]] })));
      expect(screenRunNow(fillLabel, false, visit())).toBe("ControlNotRun");
      await drawn(() => records.setAlarm(alarm.id, { updatedAtMs: startMs }));
      await drawn(() => records.restore(records.serialize()));
      expect(screenRunNow(fillLabel, false, visit())).toBe("ControlNotRun");
    }
    await drawn(() => records.setAlarm(alarm.id, settings));
    expect(screenRunNow(fillLabel, true, original)).toBe("ControlNotRun");
    expect(screenRunNow(fillLabel, false, visit())).toBe("ControlNeedsReview");
    for (const { operation, before } of edits) {
      expect(screenRunNow(operation, true, before)).toBe("ControlNotRun");
      expect(screenRunNow(operation, false, request(operation.label))).toBe("ControlNeedsReview");
    }
    expect(remote.puts).toBe(0);
  });

  it('Keeps echoed defaults incomplete until the owner saves them (spec/app/clock/alarms.md, "Ask Alpha can review a saved alarm only while it is idle and its settings are loaded")', async () => {
    const { runtime, remote, saved, records, alarm, fillLabel, visit, waitFor, edit } = await openBlankAlarm();
    const updatedAtMs = saved.updatedAtMs + 1;
    const partial = { label: saved.label, remoteId: saved.id, updatedAtMs };
    await drawn(() => records.restore(JSON.stringify({
      version: remote.snapshot.version, dirty: true, alarms: [[alarm.id, partial]],
    })));
    const sync = () => drawn(async () => { expect(await runtime.runPromise(syncClockNow())).toBe(true); });
    await sync();
    expect(remote.lastPut?.alarms).toEqual([{ ...saved, updatedAtMs }]);
    expect(remote.snapshot.alarms).toEqual(remote.lastPut?.alarms);
    expect(records.snapshot().dirty).toBe(false);
    await sync();
    expect(records.alarm(alarm.id).incomplete).toBe(true);
    expect(screenRunNow(fillLabel, false, visit())).toBe("ControlNotRun");
    await pressOnTop("Save");
    await waitFor(ClockView.Machine, (s) => s.sheet.tag === "NoSheet");
    await waitFor(Alarms.Machine, (s) => s.items[0]?.revision === saved.revision + 1);
    expect(records.alarm(alarm.id)).toMatchObject({ label: "", sound: "radar", remoteId: saved.id });
    expect(records.alarm(alarm.id).incomplete).toBeUndefined();
    await edit();
    expect(screenRunNow(fillLabel, false, visit())).toBe("ControlNeedsReview");
  });

  it('Rejects invalid alarm snapshots without changing saved times, enabled state or labels (spec/app/clock/alarms.md, "Alarms are bounded and keep valid wall times, repeat masks, snooze lengths, and ringing phases")', async () => {
    const startMs = new Date(2026, 10, 24, 9).getTime();
    const remote = emptyRemote(startMs);
    const saved = { ...wakeAlarm(startMs), enabled: false, snoozeMinutes: 9, fireAtMs: null };
    remote.snapshot = { ...remote.snapshot, version: 1, alarms: [saved] };
    const { runtime, waitFor } = await mountClock(startMs, remote);
    await waitFor(Alarms.Machine, (s) => s.items.length === 1);
    await drawn(() => runtime.runPromise(syncClockNow()));
    const read = () => runtime.runPromise(Alarms.Machine.use((machine) => machine.get()));
    const before = await read();
    const prior = before.items[0];
    if (!prior) throw new Error("Missing saved alarm");
    const records = await runtime.runPromise(activeClockRecords());
    const meta = records.snapshot();
    const replacement = { ...wakeAlarm(startMs), revision: 2, label: "Changed" };
    const invalid: Partial<ClockSnapshot["alarms"][number]>[] = [
      { hour: 24 }, { minute: -1 }, { minute: 5.5 }, { daysMask: 128 }, { snoozeMinutes: 0 },
      { snoozeMinutes: 61 }, { revision: -1 }, { updatedAtMs: Number.MAX_SAFE_INTEGER + 1 },
      { enabled: false, phase: "ringing" }, { phase: "snoozed" }, { phase: "snoozed", snoozeUntilMs: 0 },
      { fireAtMs: -1 }, { snoozeUntilMs: 0.5 },
    ];
    for (const fields of invalid) {
      remote.snapshot = { ...remote.snapshot, version: 2, alarms: [{ ...replacement, ...fields }] };
      expect(await runtime.runPromise(syncClockNow())).toBe(false);
      expect(await read()).toEqual(before);
      expect(records.snapshot()).toEqual(meta);
    }
    for (const alarms of [[saved, saved], Array.from({ length: Alarms.maxAlarms + 1 }, (_, i) => ({ ...saved, id: "foreign-" + i }))]) {
      remote.snapshot = { ...remote.snapshot, version: 2, alarms };
      expect(await runtime.runPromise(syncClockNow())).toBe(false);
      expect(await read()).toEqual(before);
    }
    expect(remote.puts).toBe(0);

    const until = startMs + 600_000;
    const snoozed = { ...replacement, id: "alarm-" + prior.id, phase: "snoozed" as const, fireAtMs: startMs, snoozeUntilMs: until };
    const fresh = { ...replacement, id: "alarm-" + Number.MAX_SAFE_INTEGER, fireAtMs: null };
    remote.snapshot = { ...remote.snapshot, version: 3, alarms: [snoozed, saved, fresh] };
    await drawn(() => runtime.runPromise(syncClockNow()));
    const after = await read();
    expect(after.issued).toBe(before.issued + 2);
    expect(after.items).toEqual([
      expect.objectContaining({ phase: "Snoozed", snoozeUntil: until }),
      prior,
      expect.objectContaining({ phase: "Idle", fireAt: nextAlarmFireAt(10, 0, 0, startMs) }),
    ]);
    expect(records.alarm(prior.id)).toEqual(meta.alarms.get(prior.id));
    remote.snapshot = { ...remote.snapshot, version: 4, alarms: [snoozed, { ...replacement, hour: 24 }, fresh], deletedAlarmIds: [saved.id] };
    await drawn(() => runtime.runPromise(syncClockNow()));
    expect((await read()).items).toEqual(after.items.filter((item) => item.id !== prior.id));
    expect(records.snapshot().deletedAlarmIds).toContain(saved.id);
  });

  it('Keeps an offline edit pending when the write reply contains a malformed alarm (spec/app/clock/alarms.md, "Syncing from the resident agent admits only valid, unique, bounded alarm lists")', async () => {
    const startMs = new Date(2026, 10, 24, 9).getTime();
    const remote = emptyRemote(startMs);
    const { runtime } = await withOfflineMinute(startMs, remote);
    const records = await runtime.runPromise(activeClockRecords());
    const version = records.snapshot().version;
    remote.answerPut = (saved) => ({ ...saved, alarms: [{ ...wakeAlarm(startMs), phase: "snoozed", snoozeUntilMs: null }] });
    remote.offline = false;
    await drawn(async () => { expect(await runtime.runPromise(syncClockNow())).toBe(false); });
    expect(remote.puts).toBeGreaterThan(0);
    expect(records.snapshot()).toMatchObject({ version, dirty: true });
    expect((await runtime.runPromise(Timers.Machine.use((m) => m.get()))).items[0]?.remainingMs).toBe(120_000);
    delete remote.answerPut;
    await drawn(async () => { expect(await runtime.runPromise(syncClockNow())).toBe(true); });
    expect(records.snapshot().dirty).toBe(false);
    expect(remote.snapshot.timers[0]?.remainingMs).toBe(120_000);
  });

  async function withOfflineMinute(startMs: number, remote: RemoteClock) {
    remote.snapshot = { ...remote.snapshot, version: 1, alarms: [wakeAlarm(startMs)], timers: [teaTimer(startMs)] };
    const first = await mountClock(startMs, remote);
    await first.waitFor(Timers.Machine, (s) => s.items[0]?.status === "Paused");
    remote.offline = true;
    await clickTab("Timers");
    await press("Add 1 minute to Tea");
    await first.waitFor(Timers.Machine, (s) => s.items[0]?.remainingMs === 120_000);
    await first.close();
    const second = await mountClock(startMs, remote);
    await second.waitFor(Timers.Machine, (s) => s.items[0]?.remainingMs === 120_000);
    return second;
  }

  it(`Keeps the higher revision on each side when the clock moves back during offline edits (spec/agent/index.md, "The agent merges the phone's Clock by the kit's merge rules")`, async () => {
    const startMs = new Date(2026, 10, 24, 9).getTime();
    const remote = emptyRemote(startMs);
    const { runtime } = await withOfflineMinute(startMs, remote);
    const until = startMs + 600_000;
    const snoozed = { ...wakeAlarm(startMs), phase: "snoozed" as const, fireAtMs: until, snoozeUntilMs: until, revision: 2, updatedAtMs: startMs };
    remote.snapshot = { ...remote.snapshot, version: 2, alarms: [snoozed] };
    remote.offline = false;
    await drawn(() => runtime.runPromise(syncClockNow()));
    const alarms = await runtime.runPromise(Alarms.Machine.use((m) => m.get()));
    const timers = await runtime.runPromise(Timers.Machine.use((m) => m.get()));
    expect(alarms.items[0]).toMatchObject({ phase: "Snoozed", snoozeUntil: until, revision: 2 });
    expect(timers.items[0]).toMatchObject({ status: "Paused", remainingMs: 120_000, revision: 4 });
    expect(remote.snapshot.alarms).toEqual([snoozed]);
    expect(remote.snapshot.timers[0]).toMatchObject({ status: "paused", remainingMs: 120_000, revision: 4 });
  });

  it('Keeps a synced timer at the last exact deadline after adding a minute (spec/app/clock/timers.md, "Adding time extends a running or paused timer and restarts a ringing timer")', async () => {
    const startMs = new Date(2026, 10, 24, 9).getTime();
    const remote = emptyRemote(startMs);
    const limit = Number.MAX_SAFE_INTEGER - startMs;
    const timer = { ...teaTimer(startMs), remainingMs: limit - 60_000 };
    remote.snapshot = { ...remote.snapshot, version: 1, timers: [timer] };
    const { waitFor } = await mountClock(startMs, remote);
    await waitFor(Timers.Machine, (s) => s.items.length === 1);
    await clickTab("Timers");
    const sent = remote.waitForPut();
    await press("Add 1 minute to Tea");
    await sent;
    expect(remote.snapshot.timers[0]?.remainingMs).toBe(limit);
    expect(button("Add 1 minute to Tea")?.disabled).toBe(true);
  });

  it('Does not report a late reply as syncing a newer edit (spec/app/clock/timers.md, "Adding time extends a running or paused timer and restarts a ringing timer")', async () => {
    const startMs = new Date(2026, 10, 24, 9).getTime();
    const remote = emptyRemote(startMs);
    const { runtime, waitFor } = await withOfflineMinute(startMs, remote);
    await clickTab("Timers");
    const release = Promise.withResolvers<void>();
    remote.putReply = release.promise;
    remote.offline = false;
    const received = remote.waitForPut();
    const syncing = runtime.runPromise(syncClockNow());
    try {
      await received;
      remote.offline = true;
      await press("Add 1 minute to Tea");
      await waitFor(Timers.Machine, (s) => s.items[0]?.remainingMs === 180_000);
    } finally {
      release.resolve();
    }
    expect(await syncing).toBe(false);
    const records = await runtime.runPromise(activeClockRecords());
    expect(records.snapshot().dirty).toBe(true);
    expect(remote.snapshot.timers[0]?.remainingMs).toBe(120_000);
    remote.offline = false;
    await drawn(() => runtime.runPromise(syncClockNow()));
    expect(remote.snapshot.timers[0]?.remainingMs).toBe(180_000);
    expect(records.snapshot().dirty).toBe(false);
  });

  it(`Refuses a mixed sync that would discard an unsent alarm or timer at capacity (spec/agent/index.md, "The agent merges the phone's Clock by the kit's merge rules")`, async () => {
    const startMs = new Date(2026, 10, 24, 9).getTime();
    const remote = emptyRemote(startMs);
    remote.offline = true;
    const first = await mountClock(startMs, remote);
    await clickTab("Alarms");
    await press("Add alarm");
    await fill("Alarm label", "Local wake");
    await pressOnTop("Save");
    await first.waitFor(Alarms.Machine, (s) => s.items.length === 1);
    await clickTab("Timers");
    await press("Start 1m timer");
    await first.waitFor(Timers.Machine, (s) => s.items.length === 1);
    await first.close();
    const { runtime } = await mountClock(startMs, remote);
    const records = await runtime.runPromise(activeClockRecords());
    const local = records.snapshot();
    expect(local.dirty).toBe(true);
    remote.offline = false;
    for (const alarms of [false, true]) {
      remote.snapshot = {
        ...remote.snapshot, version: remote.snapshot.version + 1,
        alarms: alarms ? Array.from({ length: 64 }, (_, i) => ({ ...wakeAlarm(startMs), id: "wake-" + i })) : [],
        timers: alarms ? [] : Array.from({ length: 16 }, (_, i) => ({ ...teaTimer(startMs), id: "tea-" + i })),
      };
      await drawn(async () => { expect(await runtime.runPromise(syncClockNow())).toBe(false); });
      expect(records.snapshot()).toEqual(local);
      expect(remote.puts).toBe(0);
    }
  });

  it('Bidirectional agent sync, zero spurious PUTs on pull, deletedTimerIds tombstones, offline preservation, and restart persistence (spec/app/clock/alarms.md, "Syncing from the resident agent admits only valid, unique, bounded alarm lists"; spec/app/clock/timers.md, "Reopening after a restart finishes elapsed running timers and updates live remaining times")', async () => {
    const startMs = new Date(2026, 10, 24, 8, 0, 0, 0).getTime();
    const remote = emptyRemote(startMs);
    const first = await mountClock(startMs, remote);

    await clickTab("Alarms");
    await first.waitFor(ClockView.Machine, (s) => s.tab === "Alarms");
    const pushed = remote.waitForPut();
    await press("Add alarm");
    await fill("Alarm label", "Local alarm");
    await pressOnTop("Save");
    await first.waitFor(Alarms.Machine, (s) => s.items.length === 1);
    await pushed;
    expect(remote.puts).toBeGreaterThanOrEqual(1);
    expect(remote.snapshot.alarms.some((a) => a.label === "Local alarm")).toBe(true);

    const putsBeforePull = remote.puts;
    remote.snapshot = {
      version: remote.snapshot.version + 1,
      updatedAtMs: startMs + 5_000,
      alarms: [
        ...remote.snapshot.alarms,
        {
          id: "alarm-9",
          hour: 14,
          minute: 30,
          daysMask: 62,
          label: "Agent standup",
          sound: "chime",
          vibrate: true,
          enabled: true,
          snoozeMinutes: 10,
          phase: "idle",
          fireAtMs: nextAlarmFireAt(14, 30, 62, startMs),
          snoozeUntilMs: null,
          missed: false,
          revision: 1,
          updatedAtMs: startMs + 5_000,
        },
      ],
      timers: [
        {
          id: "timer-5",
          label: "Agent pasta",
          durationMs: 120_000,
          remainingMs: 120_000,
          status: "running",
          startedAtMs: startMs,
          endAtMs: startMs + 120_000,
          ringStartedAtMs: null,
          revision: 1,
          updatedAtMs: startMs + 5_000,
        },
      ],
      world: [{ id: "city-40", city: "London", region: "United Kingdom", timeZone: "Europe/London", order: 0 }],
      deletedAlarmIds: [],
      deletedTimerIds: [],
    };

    await drawn(() => first.runtime.runPromise(syncClockNow()));
    await first.waitFor(Alarms.Machine, (s) => s.items.length === 2);
    await first.waitFor(Timers.Machine, (s) => s.items.length === 1);
    await first.waitFor(World.Machine, (s) => s.cities.length === 1);
    expect(document.body.textContent).toContain("Agent standup");
    expect(remote.puts).toBe(putsBeforePull);

    remote.offline = true;
    await clickTab("Timers");
    await first.waitFor(ClockView.Machine, (s) => s.tab === "Timers");
    await press("Delete Agent pasta");
    await first.waitFor(Timers.Machine, (s) => s.items.length === 0);

    await clickTab("Alarms");
    await first.waitFor(ClockView.Machine, (s) => s.tab === "Alarms");
    await press("Add alarm");
    await fill("Alarm label", "Offline alarm");
    await pressOnTop("Save");
    await first.waitFor(Alarms.Machine, (s) => s.items.length === 3);

    remote.offline = false;
    await drawn(() => first.runtime.runPromise(syncClockNow()));
    await first.waitFor(Alarms.Machine, (s) => s.items.length === 3);
    await first.waitFor(Timers.Machine, (s) => s.items.length === 0);
    expect(remote.snapshot.alarms.some((a) => a.label === "Offline alarm")).toBe(true);
    expect(remote.snapshot.timers.length).toBe(0);
    expect(remote.snapshot.deletedTimerIds).toContain("timer-5");

    remote.snapshot = {
      ...remote.snapshot,
      version: remote.snapshot.version + 1,
      timers: [
        {
          id: "timer-5",
          label: "Agent pasta",
          durationMs: 120_000,
          remainingMs: 120_000,
          status: "ready",
          startedAtMs: null,
          endAtMs: null,
          ringStartedAtMs: null,
          revision: 1,
          updatedAtMs: startMs + 5_000,
        },
        {
          id: "timer-7",
          label: "Bad timer",
          durationMs: 0,
          remainingMs: 0,
          status: "ready",
          startedAtMs: null,
          endAtMs: null,
          ringStartedAtMs: null,
          revision: 1,
          updatedAtMs: startMs + 6_000,
        },
        {
          id: "timer-8",
          label: "Restart pasta",
          durationMs: 120_000,
          remainingMs: 120_000,
          status: "running",
          startedAtMs: startMs,
          endAtMs: startMs + 120_000,
          ringStartedAtMs: null,
          revision: 1,
          updatedAtMs: startMs + 7_000,
        },
      ],
      deletedTimerIds: ["timer-5"],
    };
    await drawn(() => first.runtime.runPromise(syncClockNow()));
    await first.waitFor(Timers.Machine, (s) => s.items.length === 1);
    const recordsAfterSync = await first.runtime.runPromise(activeClockRecords());
    expect(recordsAfterSync.snapshot().timers.size).toBe(1);

    await first.close();
    const second = await mountClock(startMs + 150_000, remote);
    await second.waitFor(Timers.Machine, (s) => s.items.some((t) => t.status === "Ringing"));
    await second.waitFor(ClockView.Machine, (s) => s.ringingTimer > 0);
    expect(document.querySelector("[role=alertdialog][aria-label='Ringing timer']")).not.toBeNull();

    // spec/app/clock/stopwatch.md, "Syncing from the resident agent admits only a stopwatch that keeps every stopwatch rule": the agent's first stopwatch command, made before this session's sync, is taken, and a restart neither reverts nor overwrites it
    const agentStarted = { status: "running", startedAtMs: startMs + 100_000, accumulatedMs: 0, laps: [], revision: 1, updatedAtMs: startMs + 100_000 } as const;
    remote.snapshot = { ...remote.snapshot, version: remote.snapshot.version + 1, stopwatch: agentStarted };
    await drawn(() => second.runtime.runPromise(syncClockNow()));
    await second.waitFor(Stopwatch.Machine, (s) => s.status === "Running");
    await second.close();
    const third = await mountClock(startMs + 200_000, remote);
    await drawn(() => third.runtime.runPromise(syncClockNow()));
    expect({
      phone: (await third.runtime.runPromise(Stopwatch.Machine.use((m) => m.get()))).status,
      agent: remote.snapshot.stopwatch,
    }).toEqual({ phone: "Running", agent: agentStarted });
  });

  async function mountWithDailyAlarm(startMs: number, label: string) {
    const remote = emptyRemote(startMs);
    const first = await mountClock(startMs, remote);
    await clickTab("Alarms");
    await press("Add alarm");
    await fill("Alarm label", label);
    await pressOnTop("Every day");
    await pressOnTop("Save");
    await first.waitFor(Alarms.Machine, (s) => s.items.length === 1);
    return { remote, first };
  }

  it('Reopen settles timed-out repeating alarms into the future and missed Idle alarms without re-ringing (spec/app/clock/alarms.md, "Reopening after a restart clears pending Undo and settles timed-out rings and missed alarms without double-firing")', async () => {
    const startMs = new Date(2026, 10, 24, 6, 59, 0, 0).getTime();
    const { first } = await mountWithDailyAlarm(startMs, "Daily ring");

    await press("Add alarm");
    for (let step = 0; step < 5; step++) await pressOnTop("Increase minute");
    await fill("Alarm label", "One-off missed");
    await pressOnTop("Save");
    await first.waitFor(Alarms.Machine, (s) => s.items.length === 2);

    await first.advance(60_000);
    await first.waitFor(Alarms.Machine, (s) => s.items.some((a) => a.id === 1 && a.phase === "Ringing"));
    await first.close();

    const reopenMs = startMs + 2 * 3_600_000;
    const offlineRemote = emptyRemote(reopenMs);
    offlineRemote.offline = true;
    const second = await mountClock(reopenMs, offlineRemote);
    await second.waitFor(Alarms.Machine, (s) => {
      const repeating = s.items.find((a) => a.id === 1);
      const oneOff = s.items.find((a) => a.id === 2);
      return Boolean(
        repeating
        && repeating.phase === "Idle"
        && repeating.enabled
        && repeating.missed
        && repeating.fireAt > reopenMs
        && oneOff
        && oneOff.phase === "Idle"
        && !oneOff.enabled
        && oneOff.missed
        && oneOff.fireAt === 0,
      );
    });
    expect(document.querySelector("[role=alertdialog][aria-label='Ringing alarm']")).toBeNull();

    // spec/app/clock/alarms.md, "Syncing from the resident agent admits only valid, unique, bounded alarm lists"
    const due = reopenMs - 10 * 60_000;
    const incoming = { ...wakeAlarm(startMs), hour: new Date(due).getHours(), minute: new Date(due).getMinutes(), fireAtMs: due };
    offlineRemote.snapshot = { ...offlineRemote.snapshot, version: 100, alarms: [
      { ...incoming, id: "expired-idle" },
      { ...incoming, id: "expired-snooze", phase: "snoozed", snoozeUntilMs: due },
      { ...incoming, id: "expired-daily", phase: "ringing", daysMask: 127 },
      { ...incoming, id: "recent", phase: "snoozed", snoozeUntilMs: due + 60_000 },
    ] };
    offlineRemote.offline = false;
    await drawn(async () => { expect(await second.runtime.runPromise(syncClockNow())).toBe(true); });
    await second.advance(1000);
    const restored = await second.runtime.runPromise(Alarms.Machine.use((machine) => machine.get()));
    expect(restored.items.slice(0, 4)).toMatchObject([
      { enabled: false, phase: "Idle", missed: true, fireAt: 0 },
      { enabled: false, phase: "Idle", missed: true, snoozeUntil: 0 },
      { enabled: true, phase: "Idle", missed: true },
      { enabled: true, phase: "Ringing", missed: false },
    ]);
    expect(restored.items[2]?.fireAt).toBeGreaterThan(reopenMs);
  });

  it(`Travel keeps a waiting alarm at its wall time (spec/app/clock/alarms.md, "An alarm waiting to ring moves to its wall time in the phone's new time zone")`, async () => {
    const homeZone = process.env.TZ;
    process.env.TZ = "America/New_York";
    try {
      const startMs = new Date(2026, 10, 24, 6, 59, 0, 0).getTime();
      const { first, remote: travel } = await mountWithDailyAlarm(startMs, "Wake up");
      const home = (await first.runtime.runPromise(Alarms.Machine.use((m) => m.get()))).items[0];
      expect(home?.fireAt).toBe(startMs + 60_000);

      process.env.TZ = "Europe/London";
      await seen(false);
      await seen(true);
      await first.advance(60_000);
      const abroad = (await first.runtime.runPromise(Alarms.Machine.use((m) => m.get()))).items[0];
      const rings = new Date(abroad?.fireAt ?? 0);
      expect({ phase: abroad?.phase, wall: [rings.getHours(), rings.getMinutes()], ahead: (abroad?.fireAt ?? 0) > startMs + 60_000 })
        .toEqual({ phase: "Idle", wall: [7, 0], ahead: true });

      await first.close();
      travel.offline = true;
      process.env.TZ = "Asia/Tokyo";
      const restarted = await mountClock(startMs + 60_000, travel);
      const tokyo = new Date(2026, 10, 25, 7, 0).getTime();
      await restarted.waitFor(Alarms.Machine, (s) => s.items.some((alarm) => alarm.id === home?.id && alarm.fireAt === tokyo));
      await restarted.close();
      process.env.TZ = "America/New_York";
      localStorage.clear();
      const springEve = new Date(2026, 2, 7, 22, 0, 0, 0).getTime();
      const remote = emptyRemote(springEve);
      const agentFireAt = new Date(2026, 2, 8, 2, 30, 0, 0).getTime();
      remote.snapshot = {
        ...remote.snapshot, version: 1,
        alarms: [{
          id: "alarm-skipped", hour: 2, minute: 30, daysMask: 127, label: "Skipped hour", sound: "chime", vibrate: true, enabled: true,
          snoozeMinutes: 10, phase: "idle", fireAtMs: agentFireAt, snoozeUntilMs: null, missed: false, revision: 1, updatedAtMs: springEve,
        }],
      };
      const spring = await mountClock(springEve, remote);
      await drawn(() => spring.runtime.runPromise(syncClockNow()));
      await spring.waitFor(Alarms.Machine, (s) => s.items.length === 1);
      const skipped = (await spring.runtime.runPromise(Alarms.Machine.use((m) => m.get()))).items[0];
      expect({ fireAt: skipped?.fireAt, wall: new Date(skipped?.fireAt ?? 0).getHours() }).toEqual({ fireAt: agentFireAt, wall: 3 });
    } finally {
      if (homeZone === undefined) delete process.env.TZ;
      else process.env.TZ = homeZone;
    }
  });

  it('Backward clock steps do not lock out Stopwatch or Timer pause, DST fire times stay strictly future, and Schema rejects corrupt metadata (spec/app/clock/stopwatch.md, "Start, pause, resume, lap, reset, and reopen keep elapsed time and laps consistent"; spec/app/clock/timers.md, "Starting, pausing, and resuming preserve remaining time accurately")', () => {
    const runningSw = Stopwatch.start(Stopwatch.initial, 5000);
    expect(Stopwatch.canLap(runningSw, 4000)).toBe(true);
    const lapped = Stopwatch.lap(runningSw, 4000);
    expect(lapped.laps[0]?.totalMs).toBe(0);
    expect(Stopwatch.canPause(lapped, 3000)).toBe(true);
    const pausedSw = Stopwatch.pause(lapped, 3000);
    expect(pausedSw.status).toBe("Paused");
    expect(pausedSw.accumulatedMs).toBe(0);

    const runningTimer = Timers.create(Timers.initial, 60_000, true, 5000);
    expect(Timers.canPause(runningTimer, 1, 4000)).toBe(true);
    const pausedTimer = Timers.pause(runningTimer, 1, 4000);
    expect(pausedTimer.items[0]?.status).toBe("Paused");
    expect(pausedTimer.items[0]?.remainingMs).toBe(60_000);

    const springMorning = new Date(2026, 2, 8, 1, 30, 0, 0).getTime();
    const springFire = nextAlarmFireAt(2, 30, 0b1111111, springMorning);
    expect(springFire).toBeGreaterThan(springMorning);
    const afterSpringFire = nextAlarmFireAt(2, 30, 0b1111111, springFire + 5000);
    expect(afterSpringFire).toBeGreaterThan(springFire + 12 * 3_600_000);

    const fallNight = new Date(2026, 10, 1, 0, 30, 0, 0).getTime();
    const fallFire = nextAlarmFireAt(1, 30, 0b1111111, fallNight);
    expect(fallFire).toBeGreaterThan(fallNight);
    const afterFallFire = nextAlarmFireAt(1, 30, 0b1111111, fallFire + 60_000);
    expect(afterFallFire).toBeGreaterThan(fallFire + 12 * 3_600_000);

    const store = createClockRecords();
    store.setAlarm(1, { label: "Valid", sound: "chime", remoteId: "alarm-1", updatedAtMs: 100 });
    store.restore("{not json");
    expect(store.alarm(1).label).toBe("Valid");
    store.restore(JSON.stringify({ alarms: [["bad", {}]], version: "oops" }));
    expect(store.alarm(1).label).toBe("Valid");
  });

  it('Settles timed-out repeating alarms across restart without double-firing and auto-silences after clock jumps (spec/app/clock/alarms.md, "Reopening after a restart clears pending Undo and settles timed-out rings and missed alarms without double-firing"; spec/app/clock/alarms.md, "A ringing alarm that goes unanswered for ten minutes auto-silences and is marked missed")', async () => {
    const startMs = new Date(2026, 10, 24, 6, 59, 0, 0).getTime();
    const { remote, first } = await mountWithDailyAlarm(startMs, "Daily standup");
    await first.advance(60_000);
    await first.waitFor(Alarms.Machine, (s) => s.items[0]?.phase === "Ringing");
    await first.close();

    const reopenMs = startMs + 60_000 + 15 * 60_000;
    const second = await mountClock(reopenMs, remote);
    await second.advance(1_000);
    const afterReopen = await second.runtime.runPromise(Alarms.Machine.use((m) => m.get()));
    expect(afterReopen.items[0]).toMatchObject({ enabled: true, phase: "Idle", missed: true });
    expect(afterReopen.items[0]?.fireAt).toBeGreaterThan(reopenMs);

    await drawn(() => second.alpha.runtime.runPromise(Shell.Machine.use((m) => m.send({ type: "goHome" }))));
    await until(second.alpha, second.alpha.runtime, Shell.Machine, (s) => !Shell.showing(s, "Clock"));

    const nextDue = afterReopen.items[0]?.fireAt ?? 0;
    await drawn(() => second.alpha.runtime.runPromise(TestClock.setTime(nextDue)));
    await second.advance(1_000);
    await second.waitFor(Alarms.Machine, (s) => s.items[0]?.phase === "Ringing");
    const jumpedTo = nextDue + 30 * 3_600_000;
    await drawn(() => second.alpha.runtime.runPromise(TestClock.setTime(jumpedTo)));
    await second.advance(1_000);
    await second.waitFor(Alarms.Machine, (s) => s.items[0]?.phase === "Idle" && s.items[0]?.missed === true);
    const afterJump = await second.runtime.runPromise(Alarms.Machine.use((m) => m.get()));
    expect(afterJump.items[0]?.fireAt).toBeGreaterThan(jumpedTo);
  });

  it('Preserves timer tombstones and never lets a stale empty remote overwrite newer local clock state (spec/app/clock/alarms.md, "Syncing from the resident agent admits only valid, unique, bounded alarm lists")', async () => {
    const startMs = new Date(2026, 10, 24, 9, 0, 0, 0).getTime();
    const remote = emptyRemote(startMs);
    let session = await mountClock(startMs, remote);
    await clickTab("Alarms");

    const alarmPushed = remote.waitForPut();
    await press("Add alarm");
    await fill("Alarm label", "Keep me");
    await pressOnTop("Save");
    await session.waitFor(Alarms.Machine, (s) => s.items.length === 1);
    await alarmPushed;

    await clickTab("Timers");
    await session.waitFor(ClockView.Machine, (s) => s.tab === "Timers");
    const timerPushed = remote.waitForPut();
    await press("Start 1m timer");
    await session.waitFor(Timers.Machine, (s) => s.items.length === 1);
    await timerPushed;
    const remoteTimer = remote.snapshot.timers[0];
    if (!remoteTimer) throw new Error("expected synced remote timer");

    await press("Delete 1m timer");
    await session.waitFor(Timers.Machine, (s) => s.items.length === 0);

    remote.snapshot = {
      ...remote.snapshot,
      version: remote.snapshot.version + 1,
      timers: [remoteTimer],
      deletedTimerIds: [],
    };
    await drawn(() => session.runtime.runPromise(syncClockNow()));
    expect((await session.runtime.runPromise(Timers.Machine.use((m) => m.get()))).items).toHaveLength(0);

    // spec/app/clock/alarms.md, "A deletion on either side stays deleted through a sync, and the phone remembers the newest 128 deletions as the agent does": an agent that remembers more than the bound
    const agentDeleted = Array.from({ length: 200 }, (_, index) => `alarm-gone-${index}`);
    remote.snapshot = { ...remote.snapshot, version: remote.snapshot.version + 1, deletedAlarmIds: agentDeleted };
    await drawn(() => session.runtime.runPromise(syncClockNow()));
    const remembered = (await session.runtime.runPromise(activeClockRecords())).snapshot();
    expect({ alarms: remembered.deletedAlarmIds.length, newest: remembered.deletedAlarmIds.at(-1), timers: remembered.deletedTimerIds })
      .toEqual({ alarms: 128, newest: "alarm-gone-199", timers: [remoteTimer.id] });

    // spec/app/clock/alarms.md, "A deletion on either side stays deleted through a sync, and the phone remembers the newest 128 deletions as the agent does": a deletion the phone has not sent outlasts more than the bound from the agent
    const timerKept = remote.waitForPut();
    await press("Start 5m timer");
    await session.waitFor(Timers.Machine, (s) => s.items.length === 1);
    await timerKept;
    const unsent = remote.snapshot.timers[0]?.id;
    remote.offline = true;
    await press("Delete 5m timer");
    await session.waitFor(Timers.Machine, (s) => s.items.length === 0);
    await session.close();
    session = await mountClock(startMs, remote);
    await clickTab("Timers");
    remote.offline = false;
    const agentForgot = Array.from({ length: 200 }, (_, index) => `timer-gone-${index}`);
    remote.snapshot = { ...remote.snapshot, version: remote.snapshot.version + 1, deletedTimerIds: agentForgot };
    await drawn(() => session.runtime.runPromise(syncClockNow()));
    await drawn(() => session.runtime.runPromise(syncClockNow()));
    const kept = (await session.runtime.runPromise(activeClockRecords())).snapshot();
    expect({
      phone: kept.deletedTimerIds.at(-1),
      agent: remote.snapshot.deletedTimerIds.at(-1),
      agentTimers: remote.snapshot.timers.map((timer) => timer.id),
      shown: (await session.runtime.runPromise(Timers.Machine.use((m) => m.get()))).items.length,
    }).toEqual({ phone: unsent, agent: unsent, agentTimers: [], shown: 0 });

    // spec/app/clock/alarms.md, "A deletion on either side stays deleted through a sync, and the phone remembers the newest 128 deletions as the agent does": later agent deletions survive an unrelated phone edit and a stale timer replay
    const newTimer = remote.waitForPut();
    await press("Start 1m timer");
    await newTimer;
    const stale = structuredClone(remote.snapshot);
    const deleted = stale.timers.find((timer) => timer.durationMs === 60_000);
    if (!deleted) throw new Error("expected a 1 minute timer on both devices");
    const recent = [...Array.from({ length: 127 }, (_, index) => `new-agent-deletion-${index}`), deleted.id];
    remote.snapshot = { ...remote.snapshot, version: remote.snapshot.version + 1, timers: [], deletedTimerIds: recent };
    await drawn(() => session.runtime.runPromise(syncClockNow()));
    const afterPull = (await session.runtime.runPromise(activeClockRecords())).snapshot().deletedTimerIds.includes(deleted.id);
    const unseen = "deleted-while-phone-was-away";
    remote.snapshot = { ...remote.snapshot, version: remote.snapshot.version + 1, deletedTimerIds: [
      ...Array.from({ length: 126 }, (_, index) => `next-agent-deletion-${index}`), unseen, deleted.id,
    ] };
    const nextPush = remote.waitForPut();
    await press("Start 5m timer");
    await nextPush;
    const afterPush = [deleted.id, unseen].every((id) => remote.snapshot.deletedTimerIds.includes(id));
    remote.snapshot = syncedClock(remote.snapshot, stale, startMs + 10_000);
    await drawn(() => session.runtime.runPromise(syncClockNow()));
    const returned = (await session.runtime.runPromise(Timers.Machine.use((m) => m.get()))).items.some((timer) => timer.durationMs === 60_000);
    expect({ afterPull, afterPush, returned }).toEqual({ afterPull: true, afterPush: true, returned: false });

    remote.snapshot = {
      version: 0,
      updatedAtMs: startMs,
      alarms: [],
      timers: [],
      world: [],
      deletedAlarmIds: [],
      deletedTimerIds: [],
    };
    await drawn(() => session.runtime.runPromise(syncClockNow()));
    expect((await session.runtime.runPromise(Alarms.Machine.use((m) => m.get()))).items).toHaveLength(1);
  });

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Resets World Clock city search when Add city closes and guards New timer Start against double-tap duplicates (spec/app/clock/world.md, "Story: Track times around the world"; spec/app/clock/timers.md, "Story: Run multiple countdown timers")', async () => {
    const startMs = new Date(2026, 10, 24, 10, 0, 0, 0).getTime();
    const session = await mountClock(startMs, emptyRemote(startMs));

    await press("Add city");
    await fill("Search cities", "zzz-no-city");
    expect(document.querySelector("[role=dialog]")?.textContent).toContain("No matching cities");
    const panel = (words: string) => screenReadCommand(words, screenShown("clock", 1, false, true, false, words));
    const pending = panel("Which fields are visible here?");
    for (const read of [pending, panel("List the visible fields"), panel("Which fields can I type in?"),
      panel("Which panel is open, and what is the exact label of its text field?")]) {
      const answer = read && screenReadReply(read, true);
      expect(answer).toContain("Add city");
      expect(answer).toContain("Search cities");
      expect(answer).not.toMatch(/zzz-no-city|No matching cities|Close add city/u);
    }
    expect(panel("Which panel is open and what is the label of its field and press Back?")).toBeUndefined();
    await drawn(() => session.runtime.runPromise(ClockView.Machine.use((m) => m.send({ type: "closeSheet" }))));
    await session.waitFor(ClockView.Machine, (s) => s.sheet.tag === "NoSheet");
    expect(pending && screenReadReply(pending, true)).not.toContain("Search cities");

    await press("Add city");
    const searchField = document.querySelector<HTMLInputElement>('input[aria-label="Search cities"]');
    expect(searchField?.value).toBe("");
    await drawn(() => session.runtime.runPromise(ClockView.Machine.use((m) => m.send({ type: "closeSheet" }))));
    await session.waitFor(ClockView.Machine, (s) => s.sheet.tag === "NoSheet");

    await clickTab("Timers");
    await press("New timer");
    await session.waitFor(ClockView.Machine, (s) => s.sheet.tag === "NewTimer");
    await fill("Timer label", "Pasta");
    await drawn(() => {
      const startBtn = button("Start");
      if (!startBtn) throw new Error("missing Start button");
      startBtn.click();
      startBtn.click();
    });
    await session.waitFor(ClockView.Machine, (s) => s.sheet.tag === "NoSheet");
    const created = await session.runtime.runPromise(Timers.Machine.use((m) => m.get()));
    expect(created.items).toHaveLength(1);
  });

  it('Commits the previous pending alarm deletion when deleting a second alarm inside the Undo window (spec/app/clock/alarms.md, "Deleting an alarm holds it for a five-second Undo window before committing removal")', async () => {
    const startMs = new Date(2026, 10, 24, 8, 0, 0, 0).getTime();
    const remote = emptyRemote(startMs);
    const session = await mountClock(startMs, remote);

    await clickTab("Alarms");
    await press("Add alarm");
    await fill("Alarm label", "First alarm");
    await pressOnTop("Save");
    await session.waitFor(Alarms.Machine, (s) => s.items.length === 1);

    await press("Add alarm");
    await fill("Alarm label", "Second alarm");
    await pressOnTop("Save");
    await session.waitFor(Alarms.Machine, (s) => s.items.length === 2);

    const alarmMenus = () => [...document.querySelectorAll<HTMLButtonElement>("button")]
      .filter((b) => (b.getAttribute("aria-label") ?? "").startsWith("Alarm options "));
    await choose(alarmMenus()[0]?.getAttribute("aria-label") ?? "", "Delete");
    await session.waitFor(Alarms.Machine, (s) => s.items.length === 1 && s.hasHidden);

    await choose(alarmMenus()[0]?.getAttribute("aria-label") ?? "", "Delete");
    const afterSecond = await session.runtime.runPromise(Alarms.Machine.use((m) => m.get()));
    expect(afterSecond.items).toHaveLength(0);
    expect(afterSecond.hasHidden).toBe(true);
  });

  it('Never leaves a stale Undo toast when two alarms are deleted concurrently or expire (spec/app/clock/alarms.md, "Deleting an alarm holds it for a five-second Undo window before committing removal")', async () => {
    const when = Date.UTC(2026, 10, 24, 9, 30);
    const session = await mountClock(when, emptyRemote(when));
    await clickTab("Alarms");

    for (const [count, label] of [[1, "Early alarm"], [2, "Late alarm"]] as const) {
      await press("Add alarm");
      await fill("Alarm label", label);
      await pressOnTop("Save");
      await session.waitFor(Alarms.Machine, (s) => s.items.length === count);
    }

    const [firstId, secondId] = (await session.runtime.runPromise(Alarms.Machine.use((m) => m.get()))).items.map((a) => a.id);
    expect([firstId, secondId].every((id) => id !== undefined)).toBe(true);

    await drawn(() => session.runtime.runPromise(Effect.all([
      deleteAlarmWithUndo(firstId),
      deleteAlarmWithUndo(secondId),
    ], { concurrency: "unbounded" })));

    const alarmsAfter = await session.runtime.runPromise(Alarms.Machine.use((m) => m.get()));
    expect(alarmsAfter.items).toHaveLength(0);
    expect(alarmsAfter.hasHidden).toBe(true);

    await session.waitFor(Toasts.Machine, (t) => t.showing && t.current.undo && t.current.about === alarmsAfter.hidden.id && t.undos.length === 0);
    const toastsWhileHidden = await session.runtime.runPromise(Toasts.Machine.use((m) => m.get()));
    expect([toastsWhileHidden.current.about, toastsWhileHidden.undos.length]).toEqual([alarmsAfter.hidden.id, 0]);

    await session.advance(5_000);
    await session.waitFor(Alarms.Machine, (s) => !s.hasHidden);
    await session.waitFor(Toasts.Machine, (t) => !t.showing && t.undos.length === 0);
  });

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Shows a single New timer action in the top-right header in both empty and populated Timers states (spec/app/clock/timers.md, "Story: Run multiple countdown timers")', async () => {
    const startMs = new Date(2026, 10, 24, 9, 0, 0, 0).getTime();
    const session = await mountClock(startMs, emptyRemote(startMs));

    await clickTab("Timers");
    await session.waitFor(ClockView.Machine, (s) => s.tab === "Timers");

    const expectHeaderNewTimer = () => {
      const buttons = [...document.querySelectorAll<HTMLButtonElement>("button")]
        .filter((btn) => (btn.getAttribute("aria-label") ?? btn.textContent?.trim() ?? "") === "New timer");
      const presets = [...document.querySelectorAll<HTMLButtonElement>("section[aria-label='Timers'] button")]
        .filter((btn) => btn.getAttribute("aria-label")?.startsWith("Start ") && btn.getAttribute("aria-label")?.endsWith(" timer"));
      expect(buttons).toHaveLength(1);
      expect(buttons[0]?.closest("header")).not.toBeNull();
      expect(presets).toHaveLength(6);
    };

    expectHeaderNewTimer();

    const read = (words: string) => screenReadCommand(words, screenShown("clock", 1, false, true, false, words));
    const active = read("Which tab is currently selected?");
    expect(active && screenReadReply(active, true)).toBe("Clock has the “Timers” tab selected.");
    expect(active && screenReadReply(active, false)).not.toContain("Timers");
    expect(read("What tab is active and start a timer?")).toBeUndefined();
    const question = "Which preset durations can I choose here?";
    const pending = read(question);
    for (const request of [pending, read("Name the available preset durations"), read("What timer presets are available?")]) {
      const answer = request && screenReadReply(request, true);
      expect(answer).toContain("1m, 3m, 5m, 10m, 15m, 30m");
      expect(answer).not.toMatch(/New timer|Start|Delete|Alarms/u);
    }
    expect(read("Name the available preset durations and start a timer")).toBeUndefined();
    expect((await session.runtime.runPromise(Timers.Machine.use((machine) => machine.get()))).items).toHaveLength(0);
    await press("New timer");
    await session.waitFor(ClockView.Machine, (s) => s.sheet.tag === "NewTimer");
    expect(pending && screenReadReply(pending, true)).not.toContain("5m");
    expect(active && screenReadReply(active, true)).not.toContain("Timers");
    const inSheet = read("What tab is active?");
    expect(inSheet && screenReadReply(inSheet, true)).not.toContain("Timers");
    const nested = read(question);
    expect(nested && screenReadReply(nested, true)).toContain("don’t see any available preset durations");
    await press("Back to timers");
    await session.waitFor(ClockView.Machine, (s) => s.sheet.tag === "NoSheet");

    await press("Start 1m timer");
    await session.waitFor(Timers.Machine, (s) => s.items.length === 1);
    expectHeaderNewTimer();

    await press("Delete 1m timer");
    await session.waitFor(Timers.Machine, (s) => s.items.length === 0);
    expectHeaderNewTimer();
  });

  it('Adopts an agent-started revision 1 stopwatch on cold boot and after an untouched idle boot, while keeping local Reset ahead (spec/app/clock/stopwatch.md, "Story: Time laps with the stopwatch")', async () => {
    const startMs = new Date(2026, 10, 24, 10, 0, 0, 0).getTime();
    const coldRemote = emptyRemote(startMs - 5_000);
    coldRemote.snapshot = {
      ...coldRemote.snapshot,
      version: 1,
      updatedAtMs: startMs - 5_000,
      stopwatch: { status: "running", startedAtMs: startMs - 5_000, accumulatedMs: 0, laps: [], revision: 1, updatedAtMs: startMs - 5_000 },
    };
    const coldSession = await mountClock(startMs, coldRemote);
    await clickTab("Stopwatch");
    await coldSession.waitFor(Stopwatch.Machine, (s) => s.status === "Running" && s.startedAt === startMs - 5_000);
    expect(button("Pause")).toBeDefined();

    await press("Pause");
    await coldSession.waitFor(Stopwatch.Machine, (s) => s.status === "Paused");
    await press("Reset");
    await coldSession.waitFor(Stopwatch.Machine, (s) => s.status === "Reset");
    await expect.poll(() => coldRemote.snapshot.stopwatch?.status).toBe("reset");
    expect((coldRemote.snapshot.stopwatch?.revision ?? 0)).toBeGreaterThan(1);

    await closeAll();
    const idleRemote = emptyRemote(startMs);
    const idleSession = await mountClock(startMs, idleRemote);
    await clickTab("Stopwatch");
    await idleSession.waitFor(Stopwatch.Machine, (s) => s.status === "Reset");
    idleRemote.snapshot = {
      ...idleRemote.snapshot,
      version: 1,
      updatedAtMs: startMs - 1_000,
      stopwatch: { status: "running", startedAtMs: startMs - 1_000, accumulatedMs: 0, laps: [], revision: 1, updatedAtMs: startMs - 1_000 },
    };
    await drawn(() => idleSession.runtime.runPromise(syncClockNow()));
    await idleSession.waitFor(Stopwatch.Machine, (s) => s.status === "Running" && s.startedAt === startMs - 1_000);
  });

  it('uses compact narrow-viewport spacing on ClockTabs so all four tabs including Stopwatch fit cleanly (spec/app/clock/index.md, "Switching tabs happens when no sheet is open")', async () => {
    const startMs = new Date(2026, 10, 24, 10, 0, 0, 0).getTime();
    await mountClock(startMs, emptyRemote(startMs));
    const tabs = [...document.querySelectorAll<HTMLButtonElement>('[role="tablist"][aria-label="Clock sections"] [role="tab"]')];
    expect(tabs.map((tab) => tab.textContent?.trim())).toEqual(["World", "Alarms", "Timers", "Stopwatch"]);
    for (const tab of tabs) {
      expect(tab.className).toContain("px-1.5");
      expect(tab.className).toContain("gap-0.5");
    }
  });

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it('Provides tactile +/- steppers for hours, minutes, and seconds on NewTimerPage (spec/app/clock/timers.md, "Story: Run multiple countdown timers")', async () => {
    const startMs = new Date(2026, 10, 24, 10, 0, 0, 0).getTime();
    await mountClock(startMs, emptyRemote(startMs));
    await clickTab("Timers");
    await press("New timer");
    const minutesInput = () => document.querySelector<HTMLInputElement>("#timer-minutes")?.value;
    const hoursInput = () => document.querySelector<HTMLInputElement>("#timer-hours")?.value;
    const secondsInput = () => document.querySelector<HTMLInputElement>("#timer-seconds")?.value;
    expect([hoursInput(), minutesInput(), secondsInput()]).toEqual(["0", "5", "0"]);

    const visit = () => screenVisit(screenShown("clock", 1, false, true, false), "Press Increase minutes");
    const actions = ["Increase minutes", "Back to timers", "Start"].map((label) => ({ type: "screen_press", label } as const));
    const setMinutes = { type: "screen_fill", label: "Minutes", value: "9" } as const;
    const setLabel = { type: "screen_fill", label: "Timer label", value: "Tea" } as const;
    const before = visit();
    expect(screenRunNow(setMinutes, false, before)).toBe("ControlRunsNow");
    await press("Increase minutes");
    expect(screenRunNow(setMinutes, false, before)).toBe("ControlNotRun");
    expect(screenRunNow(setLabel, false, before)).toBe("ControlRunsNow");
    await press("Decrease minutes");
    expect(minutesInput()).toBe("5");
    const restored = visit();
    expect(screenRunNow(setMinutes, false, before)).toBe("ControlNotRun");
    expect(screenRunNow(setMinutes, false, restored)).toBe("ControlRunsNow");
    for (const action of actions) {
      expect(screenRunNow(action, true, before)).toBe("ControlNotRun");
      expect(screenRunNow(action, false, restored)).toBe(action.label === "Start" ? "ControlNeedsReview" : "ControlRunsNow");
    }
    await press("Increase hours");
    await press("Decrease minutes");
    await press("Increase seconds");
    expect([hoursInput(), minutesInput(), secondsInput()]).toEqual(["1", "4", "1"]);
    expect(button("Decrease hours")?.disabled).toBe(false);
    await press("Decrease hours");
    expect(hoursInput()).toBe("0");
    expect(button("Decrease hours")?.disabled).toBe(true);
    const sameRequest = screenVisit(screenShown("clock", 1, false, true, false), "Set Minutes to 9 and Timer label to Tea");
    expect(screenRunNow(setMinutes, false, sameRequest)).toBe("ControlRunsNow");
    await fill("Minutes", "9");
    expect(minutesInput()).toBe("9");
    expect(screenRunNow(setMinutes, false, sameRequest)).toBe("ControlNotRun");
    expect(screenRunNow(setLabel, false, sameRequest)).toBe("ControlRunsNow");
    await fill("Timer label", "Tea");
    expect(screenRunNow(setLabel, false, sameRequest)).toBe("ControlNotRun");
  });

  it('Offers unified top-right actions per tab and multi-select bulk delete via Clock options (spec/app/clock/index.md, "Story: Move between Clock tabs and sheets"; spec/app/clock/timers.md, "Story: Run multiple countdown timers")', async () => {
    const startMs = new Date(2026, 10, 24, 10, 0, 0, 0).getTime();
    const session = await mountClock(startMs, emptyRemote(startMs));

    expect(button("Add city")?.closest("header")).not.toBeNull();
    expect(button("Clock options")).toBeUndefined();

    await clickTab("Alarms");
    expect(button("Add alarm")?.closest("header")).not.toBeNull();
    expect(button("Clock options")).toBeUndefined();

    await clickTab("Stopwatch");
    expect(button("Add city")).toBeUndefined();
    expect(button("Add alarm")).toBeUndefined();
    expect(button("New timer")).toBeUndefined();
    expect(button("Clock options")).toBeUndefined();

    await clickTab("Timers");
    expect(button("New timer")?.closest("header")).not.toBeNull();
    await press("Start 1m timer");
    await press("Start 3m timer");
    await session.waitFor(Timers.Machine, (s) => s.items.length === 2);
    expect(button("Clock options")?.closest("header")).not.toBeNull();

    await choose("Clock options", "Select");
    expect(document.querySelector("header h1")?.textContent).toBe("Select timers");
    expect(button("Delete selected")?.disabled).toBe(true);

    const checkboxes = [...document.querySelectorAll<HTMLButtonElement>("section[aria-label='Timers'] [role='checkbox']")];
    expect(checkboxes).toHaveLength(2);
    await drawn(() => { checkboxes[0]?.click(); });
    expect(document.querySelector("header h1")?.textContent).toBe("1 selected");
    await drawn(() => { checkboxes[1]?.click(); });
    expect(document.querySelector("header h1")?.textContent).toBe("2 selected");

    await press("Delete selected");
    await session.waitFor(Timers.Machine, (s) => s.items.length === 0);
    expect(document.querySelector("header h1")?.textContent).toBe("Clock");
    expect(button("Clock options")).toBeUndefined();
  });
});
