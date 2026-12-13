// @vitest-environment happy-dom
import { NOT_DISPATCHED } from "@elizaos/agent";
import { type Context, Effect, type ManagedRuntime, Option, type Stream } from "effect";
import * as KeyValueStore from "effect/persistence/KeyValueStore";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as View from "../gen/app__calendar.effect.vibe";
import * as AgentCalendar from "../gen/app__calendar__agent.effect.vibe";
import * as Editor from "../gen/app__calendar__editor.effect.vibe";
import * as ReminderReopen from "../gen/app__calendar__reminderReopen.effect.vibe";
import * as Sharing from "../gen/app__calendar__sharing.ts";
import * as Shell from "../gen/app__shell.effect.vibe";
import { openColumn } from "../src/calendar/calendar.vibe";
import { executeCalendar } from "../src/calendar/device-actions.vibe";
import { blank, checkSlot, readKept, startForm, typed } from "../src/calendar/editor.vibe";
import calendar from "../src/calendar/index.tsx";
import { confirmReopening, reviewReopening } from "../src/calendar/reopen.vibe";
import { Shown } from "../src/calendar/stores.vibe";
import { civilDay, dayStart, minutesOf, wallSpan } from "../src/calendar/time.ts";
import { createReminderItem, toggleReminderComplete } from "../src/reminders/reminders.vibe";
import { RemindersShelf } from "../src/reminders/shelf.vibe";
import { DEFAULT_LIST_ID } from "../src/reminders/store.ts";
import type { Alpha } from "../src/runtime/area.tsx";
import { From, Time } from "../src/runtime/index.vibe";
import { button, closeAll, drawn, later, only, open, press, underAct, until } from "./alpha.tsx";
import { agentEvent } from "./fakes/calendar.ts";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(async () => {
  await closeAll();
  localStorage.clear();
  sessionStorage.clear();
});

const HOUR_MS = 3_600_000;

function storyWorld(overrides: { readonly phone?: boolean; readonly hour?: number; readonly minute?: number } = {}) {
  const world = { ...scene(), phone: overrides.phone ?? false };
  world.now = new Date(2026, 10, 24, overrides.hour ?? 9, overrides.minute ?? 0).getTime();
  const today = civilDay(world.now);
  const at = (dayOffset: number, hours: number) => dayStart(today + dayOffset) + hours * HOUR_MS;
  world.calendar.events.push(
    agentEvent("Planning", at(0, 10), at(0, 11)),
    agentEvent("Checkup", at(1, 15), at(1, 16)),
  );
  world.calendar.phoneEvents.push({
    id: "phone-piano",
    calendarId: "local",
    title: "Piano lesson",
    begin: at(0, 17),
    end: at(0, 18),
    allDay: false,
    recurring: false,
  });
  return { world, today, at };
}

async function waitState<I, S>(
  alpha: Alpha,
  runtime: ManagedRuntime.ManagedRuntime<I, unknown>,
  key: Context.Key<I, { readonly get: () => Effect.Effect<S>; readonly changes: Stream.Stream<S> }>,
  predicate: (state: S) => boolean,
): Promise<S> {
  await until(alpha, runtime, key, predicate);
  return runtime.runPromise(Effect.flatMap(key, (machine) => machine.get()));
}

async function openCalendarView(world: ReturnType<typeof storyWorld>["world"]) {
  const mounted = await open(world, only("view:Calendar", "notice"));
  const runtime = calendar.runtime(mounted.alpha);
  await mounted.alpha.runtime.runPromise(Shell.Machine.use((m) => m.send({ type: "openView", view: "Calendar" })));
  await until(mounted.alpha, runtime, View.Machine, (s) => s.front && s.google.status === "Loaded");
  return { ...mounted, runtime };
}

describe("Calendar story specifications", () => {
  it('allows the agent to read events and free time without approval cards while rejecting non-agent reads (spec/app/calendar/agent.md, "Story: Let the agent read my calendar")', async () => {
    const { world } = storyWorld();
    const { alpha, runtime } = await openCalendarView(world);

    const initial = await runtime.runPromise(AgentCalendar.Machine.use((m) => m.get()));
    expect(AgentCalendar.canRead(initial, "Owner")).toBe(false);
    expect(AgentCalendar.canRead(initial, "World")).toBe(false);
    expect(AgentCalendar.canRead(initial, "Agent")).toBe(true);

    world.calendar.holdFeed = true;
    const readEvents = await runtime.runPromise(
      AgentCalendar.Machine.use((m) => m.send({ type: "read", query: "Events" }, From.agent)),
    );
    const staleTicket = readEvents.state.feed.ticket;
    expect(readEvents.state.stage).toBe("Idle");
    expect(readEvents.state.query).toBe("Events");
    expect(readEvents.state.feed.status).toBe("Loading");

    const readFreeTime = await runtime.runPromise(
      AgentCalendar.Machine.use((m) => m.send({ type: "read", query: "FreeTime" }, From.agent)),
    );
    expect(readFreeTime.state.query).toBe("FreeTime");
    expect(AgentCalendar.canFeedAnswered(readFreeTime.state, staleTicket, "World")).toBe(false);
    expect(AgentCalendar.canFeedAnswered(readFreeTime.state, readFreeTime.state.feed.ticket, "World")).toBe(true);

    world.calendar.holdFeed = false;
    while (world.calendar.heldFeed.length > 0) world.calendar.heldFeed.shift()?.();
    const done = await waitState(
      alpha,
      runtime,
      AgentCalendar.Machine,
      (s) => s.feed.status === "Loaded" && s.feed.ticket === readFreeTime.state.feed.ticket,
    );
    expect(done.query).toBe("FreeTime");
    expect(done.card.showing).toBe(false);
  });

  it('keeps unreadable draft slots intact, avoids writing over them, and permits reset only in development builds (spec/app/calendar/editor.md, "Story: Recover a draft the phone cannot read")', async () => {
    const { world, today } = storyWorld();
    const { alpha, runtime } = await openCalendarView(world);

    const activeOwner = (await runtime.runPromise(Editor.Machine.use((m) => m.get()))).owner;
    const slotKey = `alpha.calendar.form.${activeOwner}`;
    await runtime.runPromise(KeyValueStore.KeyValueStore.use((store) => store.set(slotKey, "{corrupt-draft")));
    await runtime.runPromise(checkSlot());
    const unreadable = await waitState(alpha, runtime, Editor.Machine, (s) => s.unreadable);
    expect(Editor.canResetSlot(unreadable, false)).toBe(false);
    expect(Editor.canResetSlot(unreadable, true)).toBe(true);
    expect(Option.isNone(await runtime.runPromise(readKept(activeOwner)))).toBe(true);

    await runtime.runPromise(startForm({ type: "newEvent", day: today }, today));
    await runtime.runPromise(typed({ ...blank(today, world.now), title: "Attempted overwrite" }, { type: "editTitle", blank: false }));
    const edited = await runtime.runPromise(Editor.Machine.use((m) => m.get()));
    expect(edited.kept).toBe(false);
    const rawStillIntact = await runtime.runPromise(KeyValueStore.KeyValueStore.use((store) => store.get(slotKey)));
    expect(rawStillIntact).toBe("{corrupt-draft");

    await runtime.runPromise(Editor.Machine.use((m) => m.send({ type: "close" })));
    await runtime.runPromise(Editor.Machine.use((m) => m.send({ type: "resetSlot", development: true })));
    const cleared = await waitState(alpha, runtime, Editor.Machine, (s) => !s.unreadable);
    expect(cleared.unreadable).toBe(false);
    const afterReset = await runtime.runPromise(KeyValueStore.KeyValueStore.use((store) => store.get(slotKey)));
    expect(afterReset).toBeUndefined();
  });

  // spec/app/calendar/editor.md, "Story: Keep each account's draft with that account"
  it("closes the open draft editor when another owner signs in and isolates owner slots", async () => {
    const { world, today } = storyWorld();
    const { alpha, runtime } = await openCalendarView(world);

    const initialOwner = (await runtime.runPromise(Editor.Machine.use((m) => m.get()))).owner;
    expect(initialOwner).toBe(1);
    await runtime.runPromise(startForm({ type: "newEvent", day: today + 1 }, today + 1));
    await runtime.runPromise(typed({ ...blank(today + 1, world.now), title: "Owner one draft" }, { type: "editTitle", blank: false }));

    const beforeSwitch = await runtime.runPromise(Editor.Machine.use((m) => m.get()));
    expect(beforeSwitch.owner).toBe(1);
    expect(beforeSwitch.form).toBe("NewEvent");
    expect(Editor.canOwnerChanged(beforeSwitch, 1)).toBe(false);
    expect(Editor.canOwnerChanged(beforeSwitch, 2)).toBe(true);

    const switched = await runtime.runPromise(Editor.Machine.use((m) => m.send({ type: "ownerChanged", owner: 2 })));
    expect(switched.state.owner).toBe(2);
    expect(switched.state.form).toBe("NoForm");
    expect(switched.state.shown).toBe(false);
    expect(switched.state.unreadable).toBe(false);

    const ownerOneKept = await runtime.runPromise(readKept(1));
    const ownerTwoKept = await runtime.runPromise(readKept(2));
    expect(Option.isSome(ownerOneKept) ? ownerOneKept.value.title : undefined).toBe("Owner one draft");
    expect(Option.isNone(ownerTwoKept)).toBe(true);

    const returned = await waitState(alpha, runtime, Editor.Machine, (s) => s.owner === 1 && s.banner === "Available");
    expect(returned.draft).toEqual(beforeSwitch.draft);
    expect(returned.parked).toEqual([]);
    await runtime.runPromise(Editor.Machine.use((m) => m.send({ type: "restore", revision: returned.revision })));
    await runtime.runPromise(typed({ ...blank(today + 1, world.now), title: "In-flight save" }, { type: "editTitle", blank: false }));
    await until(alpha, runtime, Editor.Machine, (s) => s.receipts.status !== "Loading");
    world.calendar.stalled = true;
    const saving = await runtime.runPromise(Editor.Machine.use((m) => m.send({ type: "save" })));
    expect(Editor.inFlight(saving.state)).toBe(true);
    expect(Editor.canOwnerChanged(saving.state, 2)).toBe(false);
  });

  it('opens Calendar on a tapped day in Timeline layout with overlays and open items cleared (spec/app/calendar/index.md, "Story: Open Calendar on the day I tapped")', async () => {
    const { world, today } = storyWorld({ phone: true });
    world.calendar.granted = true;
    const { alpha, runtime } = await openCalendarView(world);

    await runtime.runPromise(View.Machine.use((m) => m.send({ type: "openLayoutMenu" })));
    await runtime.runPromise(View.Machine.use((m) => m.send({ type: "chooseLayout", layout: "Agenda" })));
    const withOverlay = await runtime.runPromise(View.Machine.use((m) => m.send({ type: "openMonth" })));
    expect(withOverlay.state.layout).toBe("Agenda");
    expect(withOverlay.state.overlay).toBe("MonthDialog");
    expect(View.canOpenOn(withOverlay.state, today + 4)).toBe(true);
    expect(View.canOpenOn(withOverlay.state, -1)).toBe(false);

    const jumped = await runtime.runPromise(View.Machine.use((m) => m.send({ type: "openOn", day: today + 4 })));
    expect(jumped.state.anchor).toBe(today + 4);
    expect(jumped.state.layout).toBe("Timeline");
    expect(jumped.state.overlay).toBe("NoOverlay");
    expect(jumped.state.open).toBe(0);
    expect(jumped.state.reminder).toBe(0);
    await waitState(alpha, runtime, View.Machine, (s) => s.google.status === "Loaded" && s.anchor === today + 4);

    await runtime.runPromise(View.Machine.use((m) => m.send({ type: "openOn", day: today })));
    const loadedToday = await waitState(alpha, runtime, View.Machine, (s) => s.google.status === "Loaded" && s.anchor === today);
    await runtime.runPromise(View.Machine.use((m) => m.send({ type: "openLayoutMenu" })));
    await runtime.runPromise(View.Machine.use((m) => m.send({ type: "chooseLayout", layout: "Columns" })));
    const checkupRow = await runtime.runPromise(Shown.use((s) => Effect.sync(() => s.all("Google").find((r) => r.title === "Checkup"))));
    expect(checkupRow).toBeDefined();
    await runtime.runPromise(openColumn(checkupRow!.id, today + 1, 3));
    const afterColumn = await runtime.runPromise(View.Machine.use((m) => m.get()));
    expect(afterColumn.open).toBe(checkupRow!.id);
    expect(afterColumn.anchor).toBe(loadedToday.anchor);
  });

  it('holds one selected reminder in review, blocks expired confirmations, and submits only once (spec/app/calendar/reminderReopen.md, "Story: Review reopening the selected reminder without an alert")', async () => {
    const { world, today } = storyWorld();
    const { alpha, runtime } = await openCalendarView(world);

    const created = await alpha.runtime.runPromise(
      createReminderItem({
        title: "Call dentist",
        notes: "",
        listId: DEFAULT_LIST_ID,
        dueDate: "2026-11-24",
        dueMinute: 660,
        alertMinutes: null,
        recurrence: "none",
      }),
    );
    expect(created).toBeDefined();
    await alpha.runtime.runPromise(toggleReminderComplete(created!.id, created!.revision));
    const shelf = alpha.runtime.runSync(Effect.map(RemindersShelf, (s) => s.store));
    const completed = shelf.findItem(created!.id)!;
    expect(completed.completed).toBe(true);

    const specId = 11;
    await runtime.runPromise(View.Machine.use((m) => m.send({ type: "openReminder", id: specId, day: today })));
    const startNow = await alpha.runtime.runPromise(Time.use((t) => t.now()));

    await runtime.runPromise(reviewReopening(specId, completed.id, completed.revision, startNow + 3 * 60_000));
    const offered = await runtime.runPromise(ReminderReopen.Machine.use((m) => m.get()));
    expect(offered.showing).toBe(true);
    expect(ReminderReopen.canOffer(offered, specId + 1, "other-reminder", 1, startNow + 5 * 60_000, startNow)).toBe(false);

    await later(alpha, offered.dueAt - startNow + 60_000);
    await runtime.runPromise(confirmReopening());
    const retiredOnExpiry = await waitState(alpha, runtime, ReminderReopen.Machine, (s) => !s.showing && !s.sending);
    expect(retiredOnExpiry.nextAttempt).toBe(1);

    const viewAfterExpiry = await runtime.runPromise(View.Machine.use((m) => m.get()));
    if (viewAfterExpiry.reminder !== specId) {
      await runtime.runPromise(View.Machine.use((m) => m.send({ type: "openReminder", id: specId, day: today })));
    }
    const nowAfter = await alpha.runtime.runPromise(Time.use((t) => t.now()));
    const latestCompleted = shelf.findItem(created!.id)!;
    await runtime.runPromise(reviewReopening(specId, latestCompleted.id, latestCompleted.revision, nowAfter + 2 * HOUR_MS));
    const reoffered = await runtime.runPromise(ReminderReopen.Machine.use((m) => m.get()));
    expect(reoffered.showing).toBe(true);
    await runtime.runPromise(confirmReopening());
    const settled = await waitState(alpha, runtime, ReminderReopen.Machine, (s) => !s.showing && !s.sending && s.nextAttempt === 2);
    expect(settled.nextAttempt).toBe(2);

    const afterReopenView = await runtime.runPromise(View.Machine.use((m) => m.get()));
    expect(afterReopenView.reminder).toBe(0);
    const closed = await runtime.runPromise(ReminderReopen.Machine.use((m) => m.get()));
    expect(closed.showing).toBe(false);
  });

  it('permits agent-requested deletion only on the owner first matching Yes or exact Title reply (spec/app/calendar/sharing.md, "Story: Delete only after I said yes")', async () => {
    const { world } = storyWorld({ phone: true });
    world.calendar.granted = true;
    const { alpha, runtime } = await openCalendarView(world);
    await until(alpha, runtime, View.Machine, (s) => s.phone.status === "Loaded");

    const call = { proposalId: "del-1", operationId: "op-del-1", attemptId: 1 };
    const current = () => Promise.resolve(true);
    const pianoRow = await runtime.runPromise(Shown.use((s) => Effect.sync(() => s.all("Phone").find((r) => r.title === "Piano lesson"))));
    expect(pianoRow).toBeDefined();
    // spec/app/calendar/sharing.md, "An event the owner named with nothing open is the one event Calendar shows under that title, opened before it is changed or deleted": with nothing open, the named event is opened and its deletion still waits for the owner's answer.
    world.calendar.review = "cancelled";
    const noOpenResult = await runtime.runPromise(
      executeCalendar({ type: "calendar_named", action: "delete", name: "Piano lesson" }, call, current),
    );
    expect(noOpenResult).toEqual({ kind: "refused", code: "cancelled" });
    await until(alpha, runtime, View.Machine, (s) => s.open === pianoRow!.id);
    expect(world.calendar.phoneEvents).toHaveLength(1);
    await until(alpha, runtime, View.Machine, (s) => s.open === pianoRow!.id && s.inspection.status === "Loaded");

    const wrongName = await runtime.runPromise(
      executeCalendar({ type: "calendar_named", action: "delete", name: "Dentist" }, { ...call, operationId: "op-del-2" }, current),
    );
    expect(wrongName).toEqual({ kind: "refused", code: "name_differs" });
    expect(world.calendar.phoneEvents).toHaveLength(1);

    const ownerSaidNo = await runtime.runPromise(
      executeCalendar({ type: "calendar_named", action: "delete", name: "Piano lesson" }, { ...call, operationId: "op-del-3" }, current),
    );
    expect(ownerSaidNo).toEqual({ kind: "refused", code: "cancelled" });
    expect(world.calendar.phoneEvents).toHaveLength(1);

    world.calendar.review = "applied";
    const revoked = await runtime.runPromise(executeCalendar(
      { type: "calendar_named", action: "delete", name: "Piano lesson" },
      { ...call, operationId: "op-del-revoked" }, () => Promise.resolve(false),
    ));
    expect(revoked).toEqual({ kind: "refused", code: NOT_DISPATCHED });
    expect(world.calendar.reviewed).not.toContain("calendar_delete op-del-revoked");
    expect(world.calendar.phoneEvents).toHaveLength(1);
    const ownerSaidYes = await runtime.runPromise(
      executeCalendar({ type: "calendar_named", action: "delete", name: "Piano lesson" }, { ...call, operationId: "op-del-4" }, current),
    );
    expect(ownerSaidYes).toBeUndefined();
    expect(world.calendar.reviewed).toContain("calendar_delete op-del-4");
    expect(world.calendar.phoneEvents).toHaveLength(0);

    expect(Sharing.deleteConfirmed(true, "Yes", true)).toBe(true);
    expect(Sharing.deleteConfirmed(true, "Title", true)).toBe(true);
    expect(Sharing.deleteConfirmed(true, "No", true)).toBe(false);
    expect(Sharing.deleteConfirmed(true, "Question", true)).toBe(false);
    expect(Sharing.deleteConfirmed(true, "Other", true)).toBe(false);
    expect(Sharing.deleteConfirmed(false, "Yes", true)).toBe(false);
    expect(Sharing.deleteConfirmed(true, "Yes", false)).toBe(false);
  });

  // spec/app/calendar/writing.md, "Story: Set an event's time with controls that never produce an impossible range"
  it("clamps event start times inside the day, enforces positive durations, and sets safe default start hours", async () => {
    const { world, today } = storyWorld({ hour: 14, minute: 20 });
    const { alpha, runtime } = await openCalendarView(world);

    const todayDefault = blank(today, world.now);
    const tomorrowDefault = blank(today + 1, world.now);
    expect(minutesOf(todayDefault.begin)).toBe(15 * 60);
    expect(wallSpan(todayDefault.begin, todayDefault.end)).toBe(60);
    expect(minutesOf(tomorrowDefault.begin)).toBe(10 * 60);

    await press("New event");
    const openEditor = await waitState(alpha, runtime, Editor.Machine, (s) => s.form === "NewEvent" && s.shown);
    const owner = openEditor.owner;
    await vi.waitFor(() => expect(button("Start earlier")).toBeDefined());

    for (let i = 0; i < 6; i += 1) {
      await press("End earlier");
    }
    const afterShorten = await runtime.runPromise(readKept(owner));
    expect(Option.isSome(afterShorten)).toBe(true);
    const shortenedSpan = Option.isSome(afterShorten) ? wallSpan(afterShorten.value.begin, afterShorten.value.end) : 0;
    expect(shortenedSpan).toBeGreaterThanOrEqual(1);

    await press("End later");
    const afterLengthen = await runtime.runPromise(readKept(owner));
    const lengthenedSpan = Option.isSome(afterLengthen) ? wallSpan(afterLengthen.value.begin, afterLengthen.value.end) : 0;
    expect(lengthenedSpan).toBeGreaterThan(shortenedSpan);

    const earlyFields = { ...blank(today, world.now), begin: dayStart(today) + 5 * 60_000, end: dayStart(today) + 35 * 60_000 };
    await drawn(async () => {
      await runtime.runPromise(typed(earlyFields, { type: "setTiming", start: 5, end: 35 }));
    });
    await press("Start earlier");
    const clampedStart = await runtime.runPromise(readKept(owner));
    expect(Option.isSome(clampedStart)).toBe(true);
    if (Option.isSome(clampedStart)) {
      expect(minutesOf(clampedStart.value.begin)).toBeGreaterThanOrEqual(0);
      expect(minutesOf(clampedStart.value.begin)).toBeLessThanOrEqual(1439);
      expect(clampedStart.value.end).toBeGreaterThan(clampedStart.value.begin);
    }
  });
});
