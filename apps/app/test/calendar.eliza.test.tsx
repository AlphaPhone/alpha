// @vitest-environment happy-dom
// spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"; spec/app/calendar/writing.md, "A new event goes to the calendar chosen in the form: the agent's own calendar, or a writable calendar on this phone"; spec/app/calendar/sharing.md, "The days the owner asked about are read from the calendars Calendar shows, with titles and times alone"; spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
import { type DeviceOperation, readResult } from "@elizaos/agent";
import { owned } from "@repo/eliza-harness";
import { Effect, Schema } from "effect";
import { afterEach, beforeAll, expect, it, vi } from "vitest";
import { Machine as Calendar } from "../gen/app__calendar.effect.vibe";
import { Machine as Editor } from "../gen/app__calendar__editor.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import calendar from "../src/calendar/index.tsx";
import { button, closeAll, goHome, input, only, openOver, press, underAct } from "./alpha.tsx";
import { askProductivity, onScreen } from "./eliza/conversation.ts";
import { type Exchange, forward } from "./eliza/forward.ts";
import { phoneWorld } from "./eliza/world.vibe";
import { scene } from "./fakes/scene.ts";

const receiptOf = Schema.decodeUnknownOption(Schema.fromJsonString(Schema.Struct({ receipt: Schema.Struct({ result: Schema.Unknown }) })));
const timeZone = "America/New_York";
const hour = 3_600_000;
const dayOf = (at: Date) => [at.getFullYear(), String(at.getMonth() + 1).padStart(2, "0"), String(at.getDate()).padStart(2, "0")].join("-");
const proposal = (operation: DeviceOperation) => ({ name: "PROPOSE_DEVICE_ACTION", input: { operation } });

let mine: Awaited<ReturnType<typeof owned>>;
underAct();
beforeAll(async () => { mine = await owned("calendar"); }, 600_000);
afterEach(closeAll);

it('Open Calendar, save two drafts, read what landed on each date beside the agent’s calendar and move one event twice (spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"; spec/app/calendar/editor.md, "Story: Write an event"; spec/app/calendar/sharing.md, "Story: Hear what is on my days, and change the event I pointed at, without a card")', async ({ onTestFinished }) => {
  vi.stubEnv("TZ", timeZone);
  onTestFinished(() => {
    vi.unstubAllEnvs();
  });
  const now = Date.now();
  const today = new Date(now);
  const todayAt = (hours: number) => new Date(today.getFullYear(), today.getMonth(), today.getDate(), hours);
  const thisDecember = new Date(today.getFullYear(), 11, 15, 17);
  const december = dayOf(thisDecember) > dayOf(today) ? thisDecember : new Date(today.getFullYear() + 1, 11, 15, 17);
  expect(await mine.agentSays<unknown>("/api/lifeops/calendar/calendars")).toMatchObject({ calendars: [{ provider: "eliza" }] });

  const world = { ...scene(), phone: true, image: true, now };
  world.calendar.granted = true;
  world.telephony.enrollment = { journal: new Map() };
  const heard: Exchange[] = [];
  const { alpha } = await openOver(phoneWorld(world, {
    agent: forward(mine.agent.origin, mine.agent.token, heard), cloud: forward(mine.cloud.local, mine.key.token),
  }), only("home", "assistant", "view:Calendar", "notice"));
  const app = calendar.runtime(alpha);
  const ask = askProductivity(alpha, mine);
  const shell = () => alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
  const edit = () => app.runPromise(Effect.flatMap(Editor, (machine) => machine.get()));
  const home = async () => {
    if ((await shell()).trail.length > 0) await goHome(alpha);
  };
  const read = async (prompt: string, date: Date, status: "read" | "permission-required", titles: readonly string[]) => {
    await home();
    const before = heard.length;
    const operation = { type: "calendar_read_day", date: dayOf(date) } as const satisfies DeviceOperation;
    await ask(prompt, "Checking your phone's calendar.", proposal(operation));
    await onScreen(() => {
      const exchanges = heard.slice(before).filter((exchange) => exchange.method === "POST" && exchange.path.endsWith("/receipt") && exchange.ended);
      const receipts = exchanges.flatMap(({ asked }) => {
        const receipt = receiptOf(asked);
        if (receipt._tag !== "Some") return [];
        const answer = readResult<"calendar_read_day">(operation, receipt.value.receipt.result);
        return answer === undefined ? [] : [answer];
      });
      expect(receipts.map((receipt) => ({ status: receipt.status, date: receipt.date, titles: receipt.events.map(({ title }) => title) })))
        .toContainEqual({ status, date: operation.date, titles });
      expect(heard.slice(before).some((exchange) => exchange.path.endsWith("/read-completion") && exchange.status === 200 && exchange.ended)).toBe(true);
    });
  };
  const showForm = async (title: string, at: Date, form: "NewEvent" | "EditEvent") => {
    await onScreen(async () => {
      expect(await edit(), title).toMatchObject({ shown: true, form, kept: true });
      const start = String(at.getHours()).padStart(2, "0") + ":00";
      expect([input("Title")?.value, input("Calendar date")?.value, input("Start time")?.value]).toEqual([title, dayOf(at), start]);
      expect(button("Save event")?.getAttribute("aria-disabled")).toBe("false");
    });
  };
  const save = async () => {
    await press("Save event");
    await onScreen(async () => expect(await edit()).toMatchObject({ form: "NoForm", write: { outcome: "Confirmed" } }));
  };
  const draft = async (prompt: string, title: string, at: Date) => {
    await home();
    const held = world.calendar.phoneEvents.length;
    await ask(prompt, "Opening a new event for " + title + ".", proposal({ type: "calendar_create_local", fields: {
      title, start: at.toISOString(), end: new Date(at.getTime() + hour).toISOString(), timeZone,
    } }));
    await showForm(title, at, "NewEvent");
    expect(world.calendar.phoneEvents).toHaveLength(held);
    await save();
    const event = world.calendar.phoneEvents.at(-1);
    if (event === undefined) throw new Error("The new event was not saved in the phone's calendar");
    expect([world.calendar.phoneEvents.length, event.title, event.begin, event.end]).toEqual([held + 1, title, at.getTime(), at.getTime() + hour]);
    return event.id;
  };
  const move = async (prompt: string, event: Extract<DeviceOperation, { type: "calendar_edit_local" }>["event"], target: string, from: Date, to: Date) => {
    await home();
    await ask(prompt, "Finding that event in Calendar on your phone.", proposal({
      type: "calendar_edit_local", event, change: { time: String(to.getHours()).padStart(2, "0") + ":00" },
    }));
    await showForm("test event", to, "EditEvent");
    const timeInCalendar = () => world.calendar.phoneEvents.find(({ id }) => id === target)?.begin;
    expect(timeInCalendar()).toBe(from.getTime());
    await save();
    expect(world.calendar.phoneEvents.filter(({ id }) => id === target).map(({ title, begin, end }) => [title, begin, end]))
      .toEqual([["test event", to.getTime(), to.getTime() + hour]]);
  };

  await ask("Could you open calendar?", "Opening Calendar.", { name: "VIEWS", input: { view: "calendar" } });
  await onScreen(async () => {
    expect((await shell()).trail.at(-1)).toBe("Calendar");
    const view = await app.runPromise(Effect.flatMap(Calendar, (machine) => machine.get()));
    expect(view).toMatchObject({ front: true, access: { grant: "Granted" } });
  });
  const target = await draft('Create a new event for 5pm "test event" today', "test event", todayAt(17));
  const later = await draft('Create a new event for 5pm on December 15 "new test event"', "new test event", december);
  await mine.agentSays("/api/lifeops/calendar/events", { title: "Team lunch", startAt: todayAt(13).toISOString(), endAt: todayAt(14).toISOString(), idempotencyKey: "journey-team-lunch" });
  await read("What’s on my calendar today?", today, "read", ["Team lunch", "test event"]);
  await read("Whats on my calendar for December 15?", december, "read", ["new test event"]);
  await move("Change the 5pm calendar event today to be at 6pm", { title: "Lunch", date: dayOf(today), time: "17:00" }, target, todayAt(17), todayAt(18));
  await move('Change the "test event" time to be at 7pm', { title: "test event" }, target, todayAt(18), todayAt(19));
  expect(world.calendar.phoneEvents.filter(({ id }) => id === later).map(({ title, begin, end }) => [title, begin, end]))
    .toEqual([["new test event", december.getTime(), december.getTime() + hour]]);

  world.calendar.granted = false;
  await read("What’s on my calendar today?", today, "permission-required", []);
}, 300_000);
