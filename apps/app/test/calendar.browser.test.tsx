import { Effect } from "effect";
import { afterEach, expect, it, vi } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as View } from "../gen/app__calendar.effect.vibe";
import { Machine as Reminders } from "../gen/app__reminders.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import assistant from "../src/assistant/index.tsx";
import calendar from "../src/calendar/index.tsx";
import { civilDay, dayStart, utcStart } from "../src/calendar/time.ts";
import { createReminderItem } from "../src/reminders/reminders.vibe";
import { DEFAULT_LIST_ID } from "../src/reminders/store.ts";
import { closeAll, coverLifted, only, open, until } from "./alpha.tsx";
import { holdHomeRole, scene } from "./fakes/scene.ts";
import { alsoPending, textReview } from "./fakes/text-review.ts";
import { bindDirect, deviceReceipts, directProposal, lastOwnerTurn, proposeDirect, setAskFirst } from "./review-support.tsx";
import "../src/main.css";

async function openCalendarAssistant(
  prepare: (world: ReturnType<typeof scene>) => ReturnType<typeof textReview>,
) {
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true, image: true, now: new Date(2026, 10, 25, 8).getTime() };
  holdHomeRole(world);
  world.calendar.granted = true;
  const review = prepare(world);
  world.telephony.textReview = review;
  world.ask.metadata = [];
  const { alpha } = await open(world, only("home", "assistant", "notice", "view:Calendar"));
  const assistantRuntime = assistant.runtime(alpha);
  await coverLifted(alpha);
  await setAskFirst(alpha, false);
  await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Calendar" })));
  return { alpha, world, review, assistantRuntime };
}

afterEach(async () => {
  await closeAll();
  document.documentElement.style.removeProperty("font-size");
  document.documentElement.style.removeProperty("--alpha-native-inset-top");
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
// spec/app/calendar/index.md, "Story: Look at an event"
it('Ask Alpha to edit and save an event (spec/app/calendar/editor.md, "Story: Write an event")', async () => {
  const title = "Design review";
  const { alpha, world, review, assistantRuntime } = await openCalendarAssistant((sceneWorld) => {
    const begin = dayStart(civilDay(sceneWorld.now)) + 9 * 3_600_000;
    sceneWorld.calendar.phoneEvents.push({ id: "1", calendarId: "local", title, begin, end: begin + 3_600_000, allDay: false, recurring: false });
    return textReview(sceneWorld.notes.owner, "edit-calendar-event", { type: "screen_press", label: "Edit event" });
  });

  await page.getByRole("button", { name: /^Design review,/ }).click();
  await page.getByRole("button", { name: "Event actions", exact: true }).click();
  await expect.poll(() => seeScreen(document)?.layer).toBe("Event actions");
  const menu = page.getByRole("dialog", { name: "Event actions", exact: true });
  await menu.getByRole("button", { name: "Open conversation" }).click();
  const composer = menu.getByRole("textbox", { name: "Message Alpha" });
  await composer.click();
  await userEvent.keyboard("Press Edit event");
  await expect.element(composer).toHaveValue("Press Edit event");

  world.ask.metadata = [];
  world.ask.nextReplyChunks = ["Opening the event editor."];
  world.ask.nextActions = () => bindDirect(world, review);
  await menu.getByRole("button", { name: "Send", exact: true }).click();
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "edit-calendar-event" })]);
  const metadata = world.ask.metadata.at(-1);
  expect(metadata).toMatchObject({ screen: { view: "calendar", layer: "Event actions" } });
  expect(metadata).toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ label: "Edit event", role: "button" }),
    expect.objectContaining({ label: "Delete", role: "button", consequence: "destructive" }),
  ]));
  await expect.element(menu).not.toBeInTheDocument();
  const titleField = page.getByRole("textbox", { name: "Title", exact: true });
  await expect.element(titleField).toHaveValue(title);
  const formComposer = page.getByRole("textbox", { name: "Message Alpha" });
  const formSend = page.getByRole("button", { name: "Send", exact: true });
  const openFormConversation = page.getByRole("button", { name: "Open conversation", exact: true });
  const sendFromForm = async (prompt: string, id: string, operation: Parameters<typeof alsoPending>[2]) => {
    await until(alpha, assistantRuntime, Conversation, (state) => state.turn.reply === "Complete");
    if (openFormConversation.query() !== null) await openFormConversation.click();
    world.ask.nextReplyChunks = ["Continuing in the calendar editor."];
    world.ask.nextActions = proposeDirect(world, review, id, operation);
    await formComposer.fill(prompt);
    await formSend.click();
  };
  const draftTitle = "Updated design review";
  await sendFromForm(`Fill Title with ${draftTitle}`, "fill-event-title", { type: "screen_fill", label: "Title", value: draftTitle });
  await deviceReceipts(alpha, review).toEqual([
    expect.objectContaining({ outcome: "applied", operationId: "edit-calendar-event" }),
    expect.objectContaining({ outcome: "applied", operationId: "fill-event-title" }),
  ]);
  await expect.element(titleField).toHaveValue(draftTitle);

  await sendFromForm("Press Save event", "review-save-event", { type: "screen_press", label: "Save event" });
  const approve = page.getByRole("button", { name: "Approve", exact: true });
  await expect.element(approve).toBeVisible();
  await expect.element(page.getByText(`Title: ${draftTitle}`, { exact: false })).toBeVisible();
  expect(world.ask.metadata.at(-1)).toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ label: "Save event", role: "button", consequence: "outward" }),
  ]));
  expect(world.calendar.phoneEvents.map(({ id, title }) => [id, title])).toEqual([["1", title]]);
  await page.getByRole("button", { name: "Decline", exact: true }).click();
  await expect.element(approve).not.toBeInTheDocument();
  await expect.element(titleField).toHaveValue(draftTitle);
  expect(world.calendar.phoneEvents.map(({ id, title }) => [id, title])).toEqual([["1", title]]);
});

// spec/app/calendar/index.md, "Story: Let Calendar read my phone's calendar"
// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask Alpha works an access-denied draft (spec/app/calendar/editor.md, "Story: Write an event")', async () => {
  const draftTitle = "Synthetic Calendar draft";
  const { alpha, world, review, assistantRuntime } = await openCalendarAssistant((sceneWorld) => {
    sceneWorld.calendar.down = true;
    sceneWorld.calendar.granted = false;
    sceneWorld.calendar.denies = true;
    return textReview(sceneWorld.notes.owner, "fill-denied-calendar-title", { type: "screen_fill", label: "Title", value: draftTitle });
  });
  await until(alpha, calendar.runtime(alpha), View, (state) => state.front && state.owner > 0 && !state.connected);
  const newEvent = page.getByRole("button", { name: "New event", exact: true });
  await newEvent.click();
  const form = page.getByRole("group", { name: "Calendar draft", exact: true });
  const title = form.getByRole("textbox", { name: "Title", exact: true });
  const save = form.getByRole("button", { name: "Save event", exact: true });
  await expect.element(form.getByText("No access", { exact: true })).toBeVisible();
  await expect.element(title).toHaveValue("");
  await expect.element(save).toHaveAttribute("aria-disabled", "true");
  await until(alpha, assistantRuntime, Conversation, (state) => state.ready && state.observing && state.context.showing.tag === "App" && state.context.showing.view === "Calendar");

  const openConversation = page.getByRole("button", { name: "Open conversation", exact: true });
  const composer = page.getByRole("textbox", { name: "Message Alpha", exact: true });
  const send = page.getByRole("button", { name: "Send", exact: true });
  const ask = async (prompt: string) => {
    const sent = (await assistantRuntime.runPromise(Effect.flatMap(Conversation, (machine) => machine.get()))).turn.send.id;
    if (openConversation.query() !== null) await openConversation.click();
    await composer.fill(prompt);
    await send.click();
    await until(alpha, assistantRuntime, Conversation, (state) => state.turn.send.id > sent && state.turn.reply === "Complete");
  };

  await ask("Describe the screen");
  const reply = page.getByRole("log");
  await expect.element(reply.getByText(/Title \(field\)/u)).toBeVisible();
  await expect.element(reply.getByText(/Back to calendar/u)).toBeVisible();
  await expect.element(reply.getByText(/Save event \(unavailable\)/u)).toBeVisible();
  expect(world.ask.said).not.toContain("Describe the screen");

  world.ask.nextReplyChunks = ["I’ve prepared that action."];
  world.ask.nextActions = () => bindDirect(world, review);
  await ask(`Fill Title with ${draftTitle}`);
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ operationId: "fill-denied-calendar-title", outcome: "applied" })]);
  await expect.element(title).toHaveValue(draftTitle);
  await expect.element(save).toHaveAttribute("aria-disabled", "true");

  world.ask.nextReplyChunks = ["I’ve prepared that action."];
  world.ask.nextActions = proposeDirect(world, review, "close-denied-calendar-draft", { type: "screen_press", label: "Back to calendar" });
  await ask("Press Back to calendar");
  await deviceReceipts(alpha, review).toEqual([
    expect.objectContaining({ operationId: "fill-denied-calendar-title", outcome: "applied" }),
    expect.objectContaining({ operationId: "close-denied-calendar-draft", outcome: "applied" }),
  ]);
  await expect.element(form).not.toBeInTheDocument();
  await expect.element(page.getByRole("region", { name: "Calendar timeline", exact: true })).toBeVisible();
  await page.getByRole("button", { name: "Minimize chat", exact: true }).click();
  await page.getByRole("button", { name: "Resume event draft", exact: true }).click();
  await expect.element(title).toHaveValue(draftTitle);
  await expect.element(save).toHaveAttribute("aria-disabled", "true");
  expect([world.calendar.asked, world.calendar.granted, world.calendar.phoneEvents, world.calendar.phoneSaves, world.calendar.handedOff, world.calendar.writes])
    .toEqual([1, false, [], 0, 0, []]);
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask Alpha picks a month and day (spec/app/calendar/index.md, "Story: Move through the days")', async () => {
  const date = new Date(2026, 11, 8);
  const dayLabel = new Intl.DateTimeFormat(undefined, { weekday: "long", month: "long", day: "numeric" }).format(date).replace(",", "");
  const monthName = new Intl.DateTimeFormat(undefined, { month: "long" });
  const { alpha, world, review, assistantRuntime } = await openCalendarAssistant((sceneWorld) => {
    const picked = textReview(sceneWorld.notes.owner, "fill-calendar-month", { type: "screen_fill", label: "Calendar month", value: monthName.format(date) });
    alsoPending(picked, "stale-calendar-next", { type: "screen_press", label: "Next month" });
    alsoPending(picked, "pick-calendar-day", { type: "screen_press", label: dayLabel });
    return picked;
  });
  const calendarRuntime = calendar.runtime(alpha);
  await until(alpha, assistantRuntime, Conversation, (state) => state.ready && state.context.showing.tag === "App" && state.context.showing.view === "Calendar");

  const chooseDate = page.getByRole("button", { name: /^Choose date:/ });
  const dialog = page.getByRole("dialog", { name: "Choose calendar date", exact: true });
  const month = dialog.getByRole("combobox", { name: "Calendar month", exact: true });
  const composer = dialog.getByRole("textbox", { name: "Message Alpha" });
  const send = dialog.getByRole("button", { name: "Send", exact: true });
  const openConversation = dialog.getByRole("button", { name: "Open conversation", exact: true });
  const ask = async (prompt: string, proposal?: (typeof review.others)[number]) => {
    if (openConversation.query() !== null) await openConversation.click();
    await composer.fill(prompt);
    world.ask.nextReplyChunks = ["I worked with the calendar date picker."];
    world.ask.nextActions = () => {
      if (proposal === undefined) return bindDirect(world, review);
      proposal.payload.requestMessageId = lastOwnerTurn(world).messageId;
      return [directProposal(proposal.id)];
    };
    await send.click();
  };

  await chooseDate.click();
  await expect.element(dialog).toBeVisible();
  await ask(`Fill Calendar month with ${monthName.format(date)}`);
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "fill-calendar-month" })]);
  await expect.element(month).toHaveValue("11");
  const described = world.ask.metadata?.at(-1);
  expect(described).toMatchObject({ screen: { view: "calendar", layer: "Choose calendar date" } });
  expect(described).toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ role: "field", label: "Calendar month", value: monthName.format(world.now) }),
    expect.objectContaining({ role: "field", label: "Calendar year", value: "2026" }),
    expect.objectContaining({ role: "button", label: "Next month" }),
  ]));
  expect(described).not.toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "New event" })]));

  await until(alpha, assistantRuntime, Conversation, (state) => state.turn.reply === "Complete");
  world.ask.holdAfterTools = true;
  await ask("Press Next month", review.others[0]);
  await expect.poll(() => world.ask.turns.size).toBe(1);
  await dialog.getByRole("button", { name: "Close month", exact: true }).click();
  await expect.element(dialog).not.toBeInTheDocument();
  await expect.element(chooseDate).toHaveFocus();
  await userEvent.keyboard("{Enter}");
  await expect.element(month).toHaveValue("10");
  await expect.poll(() => world.ask.turns.size).toBe(0);
  await expect.poll(async () => (await assistantRuntime.runPromise(Conversation.use((machine) => machine.get()))).turn.stopping).toBe(false);
  expect(review.claims).not.toContain("stale-calendar-next");
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "fill-calendar-month" })]);

  await dialog.getByRole("button", { name: "Next month", exact: true }).click();
  await expect.element(dialog.getByRole("button", { name: dayLabel, exact: true })).toBeVisible();
  await ask(`Press ${dayLabel}`, review.others[1]);
  await deviceReceipts(alpha, review).toEqual([
    expect.objectContaining({ outcome: "applied", operationId: "fill-calendar-month" }),
    expect.objectContaining({ outcome: "applied", operationId: "pick-calendar-day" }),
  ]);
  await expect.element(dialog).not.toBeInTheDocument();
  await until(alpha, calendarRuntime, View, (state) => state.anchor === civilDay(date.getTime()));

  await until(alpha, assistantRuntime, Conversation, (state) => state.turn.reply === "Complete");
  await page.getByRole("button", { name: "Minimize chat", exact: true }).click();
  await page.getByRole("button", { name: "New event", exact: true }).click();
  const form = page.getByRole("group", { name: "Calendar draft", exact: true });
  const startTime = form.getByLabelText("Start time", { exact: true });
  const endTime = form.getByLabelText("End time", { exact: true });
  const later = form.getByRole("button", { name: "Start later", exact: true });
  const askForTimeStep = async (label: "Start later" | "End earlier", id: string) => {
    await until(alpha, assistantRuntime, Conversation, (state) => state.turn.reply === "Complete");
    const openFormConversation = page.getByRole("button", { name: "Open conversation", exact: true });
    if (openFormConversation.query() !== null) await openFormConversation.click();
    form.getByRole("button", { name: label, exact: true }).element().scrollIntoView({ block: "center" });
    await page.getByRole("textbox", { name: "Message Alpha", exact: true }).fill(`Press ${label}`);
    const snapshots = world.ask.metadata?.length ?? 0;
    world.ask.nextReplyChunks = ["Checking the draft time."];
    world.ask.nextActions = () => {
      alsoPending(review, id, { type: "screen_press", label }, lastOwnerTurn(world).messageId);
      return [directProposal(id)];
    };
    await page.getByRole("button", { name: "Send", exact: true }).click();
    await expect.poll(() => world.ask.metadata?.length ?? 0).toBeGreaterThan(snapshots);
  };
  await startTime.fill("23:54");
  await expect.element(later).toBeEnabled();
  await askForTimeStep("Start later", "move-start-to-last-minute");
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "move-start-to-last-minute", outcome: "applied" }));
  await expect.element(startTime).toHaveValue("23:59");
  await expect.element(endTime).toHaveValue("00:59");
  await expect.element(form.getByLabelText("End date", { exact: true })).toHaveValue("2026-12-09");

  await until(alpha, assistantRuntime, Conversation, (state) => state.turn.reply === "Complete");
  await page.getByRole("button", { name: "Minimize chat", exact: true }).click();
  await askForTimeStep("Start later", "no-later-start-today");
  expect(world.ask.metadata?.at(-1)).toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ label: "Start later", role: "button", disabled: true }),
  ]));
  await until(alpha, assistantRuntime, Conversation, (state) => state.turn.reply === "Complete");
  await deviceReceipts(alpha, review).not.toContainEqual(expect.objectContaining({ operationId: "no-later-start-today", outcome: "applied" }));
  await expect.element(later).toBeDisabled();
  await expect.element(startTime).toHaveValue("23:59");
  await expect.element(endTime).toHaveValue("00:59");

  await page.getByRole("button", { name: "Minimize chat", exact: true }).click();
  await endTime.fill("00:00");
  await expect.element(form.getByRole("button", { name: "End earlier", exact: true })).toBeDisabled();
  await expect.element(form.getByRole("button", { name: "End later", exact: true })).toBeEnabled();
  await askForTimeStep("End earlier", "no-shorter-than-one-minute");
  expect(world.ask.metadata?.at(-1)).toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ label: "End earlier", role: "button", disabled: true }),
  ]));
  await until(alpha, assistantRuntime, Conversation, (state) => state.turn.reply === "Complete");
  await deviceReceipts(alpha, review).not.toContainEqual(expect.objectContaining({ operationId: "no-shorter-than-one-minute", outcome: "applied" }));
  await expect.element(startTime).toHaveValue("23:59");
  await expect.element(endTime).toHaveValue("00:00");
  expect([world.calendar.phoneEvents, world.calendar.phoneSaves, world.calendar.writes]).toEqual([[], 0, []]);
});

it('Opens timed and all-day events in another column when the selected day is empty (spec/app/calendar/index.md, "Story: Look at an event")', async () => {
  const world = { ...scene(), phone: true, signedIn: false, now: new Date(2026, 10, 25, 8).getTime() };
  world.calendar.granted = true;
  const today = civilDay(world.now);
  const tomorrow = dayStart(today + 1);
  world.calendar.phoneEvents.push(
    { id: "1", calendarId: "local", title: "Neighbor only", begin: tomorrow + 10 * 3_600_000, end: tomorrow + 11 * 3_600_000, allDay: false, recurring: false },
    { id: "2", calendarId: "local", title: "Neighbor holiday", begin: utcStart(today + 1), end: utcStart(today + 2), allDay: true, recurring: false },
  );

  await page.viewport(1280, 800);
  const { alpha } = await open(world, only("view:Calendar"));
  const view = calendar.runtime(alpha);
  const current = () => view.runPromise(Effect.flatMap(View, (machine) => machine.get()));
  await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Calendar" })));
  await until(alpha, view, View, (state) => state.wide && state.phone.status === "Loaded" && state.phoneRows === 0);
  const before = await current();
  const main = document.querySelector("main");
  if (!main) throw new Error("The Calendar host did not open");
  main.style.maxWidth = "none";

  await page.getByRole("button", { name: /^Neighbor only,/ }).click();
  await expect.element(page.getByRole("heading", { name: "Neighbor only", exact: true })).toBeVisible();
  await until(alpha, view, View, (state) => state.open > 0);
  const opened = await current();
  expect(opened.anchor).toBe(today);
  expect(opened.phone.ticket).toBe(before.phone.ticket);
  await page.getByRole("button", { name: "Back to calendar" }).click();
  await expect.element(page.getByRole("button", { name: /^Neighbor only,/ })).toBeVisible();
  await until(alpha, view, View, (state) => state.open === 0);
  const closed = await current();
  expect(closed.anchor).toBe(today);
  expect(closed.phoneRows).toBe(0);

  const date = new Intl.DateTimeFormat(undefined, { weekday: "short", day: "numeric" }).format(tomorrow);
  const holiday = page.getByRole("button", { name: `${date} · Neighbor holiday, All day`, exact: true });
  await holiday.click();
  await expect.element(page.getByRole("heading", { name: "Neighbor holiday", exact: true })).toBeVisible();
  const openedHoliday = await current();
  expect(openedHoliday.anchor).toBe(today);
  expect(openedHoliday.phone.ticket).toBe(before.phone.ticket);
  await page.getByRole("button", { name: "Back to calendar" }).click();
  await expect.element(holiday).toBeVisible();

  document.documentElement.style.fontSize = "24px";
  await expect.element(page.getByRole("region", { name: "Calendar agenda" })).toBeVisible();
  const anyHoliday = page.getByRole("button", { name: /Neighbor holiday/ });
  await expect.element(anyHoliday).not.toBeInTheDocument();
  document.documentElement.style.removeProperty("font-size");
  await page.viewport(412, 800);
  await until(alpha, view, View, (state) => !state.wide);
  await expect.element(anyHoliday).not.toBeInTheDocument();
  expect((await current()).anchor).toBe(today);

  document.documentElement.style.setProperty("--alpha-native-inset-top", "58px");
  const topOffset = (selector: string) => {
    const element = document.querySelector(selector);
    if (!element) throw new Error(`Missing element ${selector}`);
    return Math.round(element.getBoundingClientRect().top - main.getBoundingClientRect().top);
  };
  await vi.waitFor(() => expect(topOffset("header[data-host-chrome]")).toBe(58));
  await page.getByRole("button", { name: /^Choose date:/ }).click();
  await expect.element(page.getByRole("dialog", { name: "Choose calendar date" })).toBeVisible();
  expect(topOffset('[role="dialog"]')).toBeGreaterThanOrEqual(102);
  await page.getByRole("dialog", { name: "Choose calendar date" }).getByRole("button", { name: "Close month" }).click();
  await page.getByRole("button", { name: "New event", exact: true }).click();
  await expect.element(page.getByRole("button", { name: "Save event", exact: true })).toBeVisible();
  await expect.poll(() => topOffset('[data-alpha-subview="calendar-form"] [data-host-chrome]')).toBe(58);
  await page.getByRole("button", { name: "Back to calendar", exact: true }).click();
  main.setAttribute("data-alpha-launcher", "");
  try {
    expect(topOffset("header[data-host-chrome]")).toBe(58);
  } finally {
    main.removeAttribute("data-alpha-launcher");
  }
});

it('Shows the selected day across a wide canvas and at large text (spec/app/calendar/index.md, "Story: See my days"; spec/app/shell/keyboard.md, "Story: Read everything at the text size I chose")', async () => {
  const world = { ...scene(), phone: true, signedIn: false, now: new Date(2026, 10, 25, 8).getTime() };
  world.calendar.granted = true;
  const today = civilDay(world.now);
  const at = (day: number, hour: number) => dayStart(today + day) + hour * 3_600_000;
  world.calendar.phoneEvents.push(
    { id: "1", calendarId: "local", title: "Previous source", begin: at(-1, 14), end: at(-1, 15), allDay: false, recurring: false },
    { id: "2", calendarId: "local", title: "Current source", begin: at(0, 14), end: at(0, 15), allDay: false, recurring: false },
    { id: "3", calendarId: "local", title: "Overnight source", begin: at(0, 23), end: at(1, 1), allDay: false, recurring: false },
    { id: "4", calendarId: "local", title: "All-day source", begin: utcStart(today), end: utcStart(today + 1), allDay: true, recurring: false },
  );

  await page.viewport(1280, 800);
  const { alpha } = await open(world, only("view:Calendar"));
  const view = calendar.runtime(alpha);
  await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Calendar" })));
  await until(alpha, view, View, (state) => state.wide && state.phoneRows === 3);
  await until(alpha, alpha.runtime, Reminders, (state) => state.sync.status === "Loaded");
  await alpha.runtime.runPromise(createReminderItem({ listId: DEFAULT_LIST_ID, title: "Agenda reminder", notes: "", dueDate: "2026-11-25", dueMinute: 570, alertMinutes: null }));
  await until(alpha, view, View, (state) => state.reminders === 1);
  const main = document.querySelector("main");
  if (!main) throw new Error("The Calendar host did not open");
  main.style.maxWidth = "none";

  const columns = () => [...document.querySelectorAll("[data-alpha-calendar-day]")];
  await vi.waitFor(() => expect(columns()).toHaveLength(5));
  expect(columns()[1]?.getAttribute("aria-current")).toBe("date");
  expect(columns()[0]?.querySelector('button[aria-label^="Previous source,"]')).not.toBeNull();
  expect(columns()[1]?.querySelector('button[aria-label^="Current source,"]')).not.toBeNull();
  expect(columns()[1]?.querySelector('button[aria-label^="Agenda reminder,"]')).not.toBeNull();
  const date = new Intl.DateTimeFormat(undefined, { weekday: "short", day: "numeric" }).format(dayStart(today));
  await expect.element(page.getByRole("button", { name: `${date} · All-day source, All day`, exact: true })).toBeVisible();
  const chooseDate = page.getByRole("button", { name: /^Choose date:/ });
  await chooseDate.click();
  const views = page.getByRole("group", { name: "Calendar view" });
  await expect.element(views.getByRole("button", { name: "Day", exact: true })).toHaveAttribute("aria-pressed", "true");
  await expect.element(views.getByRole("button", { name: "Schedule", exact: true })).toBeVisible();
  await expect.element(views.getByRole("button", { name: "Days", exact: true })).not.toBeInTheDocument();
  await page.getByRole("dialog", { name: "Choose calendar date" }).getByRole("button", { name: "Close month" }).click();
  const dates = columns().map((column) => column.getAttribute("aria-label"));
  await page.getByRole("group", { name: dates[2] ?? undefined, exact: true }).getByRole("button", { name: /^Overnight source,/ }).click();
  await expect.element(page.getByRole("heading", { name: "Overnight source", exact: true })).toBeVisible();
  await page.getByRole("button", { name: "Back to calendar" }).click();
  await until(alpha, view, View, (state) => state.open === 0);
  expect(columns().map((column) => column.getAttribute("aria-label"))).toEqual(dates);

  document.documentElement.style.fontSize = "24px";
  const agenda = page.getByRole("region", { name: "Calendar agenda" });
  await expect.element(agenda).toBeVisible();
  expect(columns()).toHaveLength(0);
  expect(document.querySelector('[aria-label="Calendar timeline"]')).toBeNull();
  await expect.element(agenda.getByRole("button", { name: "All-day source, All day" })).toBeVisible();
  await expect.element(agenda.getByRole("button", { name: /^Current source,/ })).toBeVisible();
  await expect.element(agenda.getByRole("button", { name: /^Agenda reminder,/ })).toBeVisible();
  await agenda.getByRole("button", { name: /^Overnight source,/ }).click();
  await expect.element(page.getByRole("heading", { name: "Overnight source", exact: true })).toBeVisible();
  document.documentElement.style.setProperty("--alpha-native-inset-top", "58px");
  await expect.poll(() => {
    const detailHeader = document.querySelector('[data-alpha-subview="calendar-detail"] [data-host-chrome]');
    return detailHeader ? Math.round(detailHeader.getBoundingClientRect().top - main.getBoundingClientRect().top) : -1;
  }).toBe(58);
});

// spec/app/calendar/editor.md, "Story: Write an event"; spec/app/clock/alarms.md, "Story: Manage my alarms"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
it("Keeps Calendar new-event and Clock add-alarm controls clear of Ask Alpha without clipping", async () => {
  const world = { ...scene(), phone: true, signedIn: false, now: new Date(2026, 10, 25, 8).getTime() };
  world.calendar.granted = true;
  await page.viewport(412, 915);
  const { alpha } = await open(world, only("home", "assistant", "notice", "view:Calendar", "view:Clock"));
  await coverLifted(alpha);

  await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Calendar" })));
  await expect.element(page.getByRole("button", { name: "New event", exact: true })).toBeVisible();
  await page.getByRole("button", { name: "New event", exact: true }).click();
  const eventRegion = page.getByRole("region", { name: "Event details" });
  await expect.element(eventRegion).toBeVisible();
  const dock = () => document.querySelector<HTMLElement>('section[aria-label="Ask Alpha"]');
  await expect.poll(() => dock()?.getBoundingClientRect().height ?? 0).toBeGreaterThan(0);

  const regionEl = eventRegion.element();
  await expect.poll(() => Math.round(regionEl.getBoundingClientRect().bottom) <= Math.round(dock()!.getBoundingClientRect().top)).toBe(true);

  regionEl.scrollTop = regionEl.scrollHeight;
  const dockTop = dock()!.getBoundingClientRect().top;
  for (const label of ["Reminders", "This phone's calendar"]) {
    const chip = page.getByRole("button", { name: label, exact: true }).element();
    const box = chip.getBoundingClientRect();
    expect(box.bottom).toBeLessThanOrEqual(dockTop);
    const hit = document.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2);
    expect(chip.contains(hit)).toBe(true);
  }
  const notesBox = page.getByRole("textbox", { name: "Notes" }).element().getBoundingClientRect();
  expect(notesBox.bottom).toBeLessThanOrEqual(dockTop);

  await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Clock" })));
  const alarmsTab = page.getByRole("tab", { name: "Alarms", exact: true });
  await expect.element(alarmsTab).toBeVisible();
  await alarmsTab.click();
  await page.getByRole("button", { name: "Add alarm" }).click();
  const alarmSheet = page.getByRole("dialog", { name: "New alarm" });
  await expect.element(alarmSheet).toBeVisible();

  const presetTops = ["Weekdays", "Weekends", "Every day", "One-time"].map((name) =>
    Math.round(alarmSheet.getByRole("button", { name, exact: true }).element().getBoundingClientRect().top),
  );
  expect(new Set(presetTops).size).toBe(1);

  const vibrateBox = alarmSheet.getByRole("switch", { name: "Vibrate" }).element().getBoundingClientRect();
  const cancelBox = alarmSheet.getByRole("button", { name: "Cancel", exact: true }).element().getBoundingClientRect();
  const clockDockTop = dock()!.getBoundingClientRect().top;
  expect(vibrateBox.bottom).toBeLessThanOrEqual(cancelBox.top);
  expect(cancelBox.bottom).toBeLessThan(clockDockTop);

  await page.viewport(320, 640);
  await expect.poll(() => Math.round(alarmSheet.getByRole("button", { name: "Cancel", exact: true }).element().getBoundingClientRect().bottom) < Math.round(dock()!.getBoundingClientRect().top)).toBe(true);
  const scroller = alarmSheet.element().querySelector<HTMLElement>(".overflow-y-auto");
  if (!scroller) throw new Error("missing alarm sheet scroller");
  scroller.scrollTop = scroller.scrollHeight;
  const narrowVibrate = alarmSheet.getByRole("switch", { name: "Vibrate" }).element().getBoundingClientRect();
  const narrowCancel = alarmSheet.getByRole("button", { name: "Cancel", exact: true }).element().getBoundingClientRect();
  expect(narrowVibrate.bottom).toBeLessThanOrEqual(narrowCancel.top);
});
