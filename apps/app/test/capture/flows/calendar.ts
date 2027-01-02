import type { Page } from "playwright";
import type { SuiteWebScreenBridge } from "../../../src/assistant/suite-web-screen.ts";
import { agentEvent, agentRequest } from "../../fakes/calendar.ts";
import { account } from "../../fakes/cloud.ts";
import type { Scene } from "../../fakes/scene.ts";
import { alsoPending, textReview } from "../../fakes/text-review.ts";
import type { AreaFlows, Capture, PhoneWorld } from "../flow.ts";
import { awayAndBack, drawPage, standalone } from "../steps.ts";
import { agendaCard } from "./home.ts";
import { behind } from "./shell.ts";
import { deviceNoteWorld, deviceNoticesPhone, servePhoneRead, startStatementDeviceReview, storageFull } from "./workflows.ts";

const hour = 3_600_000;
const wide = { width: 1024, height: 768 };

/** Only a new reminder offers editable fields. Private editors report their status and the reschedule review is withheld. */
async function expectCalendarStatus(page: Page, layer: "calendar-new-reminder" | "calendar-reminder-draft" | "calendar-event-changed" | null) {
  if (!standalone(page, "Calendar")) return;
  const response = await page.evaluate(() => {
    const host: Window & { alphaSuiteScreen?: SuiteWebScreenBridge } = window;
    return host.alphaSuiteScreen?.read();
  });
  if (layer === null) {
    if (response !== null) throw new Error("The Calendar reschedule review must withhold the entire screen");
    return;
  }
  const offer = response?.offer;
  const fields = new Set(layer === "calendar-new-reminder" ? ["Title", "Calendar date", "Reminder time", "Notes"] : []);
  if (!offer || offer.view !== "calendar" || offer.layer !== layer || offer.controls.length !== fields.size || response?.reviewOffer
    || response?.labels || Object.keys(offer).some((key) => !["protocol", "view", "layer", "revision", "controls"].includes(key))) {
    throw new Error(`Unexpected Calendar screen offer for ${layer}`);
  }
  const ids = new Set<string>();
  for (const control of offer.controls) {
    if (control.role !== "field" || !fields.delete(control.label) || !control.id || ids.has(control.id) || Object.keys(control).length !== 3) {
      throw new Error("Expected only the four named reminder fields with distinct handles and no values");
    }
    ids.add(control.id);
  }
}

/** Midnight of the day `off` days from today. */
const midnight = (off: number) => {
  const now = new Date();
  return new Date(now.getFullYear(), now.getMonth(), now.getDate() + off);
};

/** `hours` into the day `off` days from today, in ms. */
const at = (off: number, hours: number) => midnight(off).getTime() + hours * hour;

/** The month grid's name for the day `off` days from today. */
const cell = (off: number) => new Intl.DateTimeFormat(undefined, { weekday: "long", month: "long", day: "numeric" }).format(midnight(off)).replace(",", "");

/** The week strip's name for the day `off` days from today. */
const strip = (off: number) => `${new Intl.DateTimeFormat(undefined, { weekday: "narrow" }).format(midnight(off))} ${String(midnight(off).getDate())}`;

/** A button of the page by its whole name, or by a pattern. */
const button = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" }).first();

/** The days' row or block of the event titled `title`. */
const row = (page: Page, title: string) =>
  page.locator('[data-alpha-subview="calendar-list"]').getByRole("button", { name: new RegExp(`(^|, )${title.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}(,|$)`) }).first();

/** The first day after today, within six weeks, that the agent's calendar holds nothing on. */
function freeDay(world: Capture["world"]): number {
  const busy = (off: number) => world.calendar.events.some((event) => Date.parse(event.startAt) < at(off + 1, 0) && Date.parse(event.endAt) > at(off, 0));
  return Array.from({ length: 42 }, (_, index) => index + 1).find((off) => !busy(off)) ?? 7;
}

/** Calendar opened from its tile on Home, once its days are drawn. */
async function calendarOpen({ open, page }: Capture) {
  await open("Calendar");
  await button(page, /^Choose date/).waitFor();
  await page.waitForTimeout(2500);
}

/** The month dialog under the title, open. */
async function month(page: Page) {
  await button(page, /^Choose date/).click();
  await button(page, "Close month").waitFor();
}

/** The day `off` days from today, from the week strip where it shows that day, and otherwise from the month dialog. */
async function day(page: Page, off: number) {
  if (await button(page, strip(off)).isVisible()) await button(page, strip(off)).click();
  else await pick(page, off);
  await page.waitForTimeout(1500);
}

/** The day `off` days from today, picked in the month dialog: shown in the grid already, or reached by Next month. */
async function pick(page: Page, off: number) {
  await month(page);
  const target = midnight(off);
  const now = new Date();
  for (let step = 0; step < (target.getFullYear() - now.getFullYear()) * 12 + target.getMonth() - now.getMonth() && !(await button(page, cell(off)).isVisible()); step += 1) await button(page, "Next month").click();
  await button(page, cell(off)).click();
  await page.waitForTimeout(1500);
}

/** The event titled `title` opened from the days. */
async function openEvent(page: Page, title: string) {
  if (await button(page, "Back to calendar").isVisible()) {
    await button(page, "Back to calendar").click();
    await page.waitForTimeout(800);
  }
  await row(page, title).click();
  await button(page, "Back to calendar").waitFor();
  await page.waitForTimeout(800);
}

/** The open event's actions menu, and the item named `name` chosen there. */
async function act(page: Page, name: string) {
  await button(page, "Event actions").click();
  await page.getByRole("menuitem", { name, exact: true }).click();
}

/** The delete review answered yes, however it words it. */
async function confirmDelete(page: Page) {
  await page.getByRole("alertdialog").getByRole("button", { name: /^(Yes|Delete)$/ }).click();
}

/** A new event's form, open over the days. */
async function newEvent(page: Page) {
  await button(page, "New event").click();
  await page.getByRole("textbox", { name: "Title" }).waitFor();
  await page.waitForTimeout(800);
}

/** The wheel turned `by` over the region named `name`, as a finger scrolls it. */
async function scroll(page: Page, name: string, by: number) {
  const box = await page.getByRole("region", { name }).first().boundingBox();
  if (box === null) return;
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  await page.mouse.wheel(0, by);
}

/** Alpha killed, as Android kills it, with nothing written after, and started again, back on Calendar. */
async function restart(capture: Capture) {
  const { page } = capture;
  await page.evaluate(() => { Storage.prototype.setItem = () => undefined; });
  await page.reload({ waitUntil: "domcontentloaded" });
  const home = page.locator("[data-alpha-home-layer]:not([inert])");
  const days = button(page, /^Choose date/);
  await home.or(days).first().waitFor({ timeout: 120_000 });
  if (!(await days.isVisible())) await calendarOpen(capture);
  await page.waitForTimeout(2500);
}

/** `text` sent to Ask Alpha from Home. */
async function ask(page: Page, text: string) {
  const box = page.getByRole("textbox", { name: "Message Alpha" });
  if (!(await box.isVisible())) await button(page, "Type").click();
  await box.fill(text);
  await button(page, "Send").click();
}

/** The phone's own calendar, granted, with a piano lesson this evening; it runs in the page. */
function phoneCalendar(world: PhoneWorld) {
  const today = new Date();
  today.setHours(0, 0, 0, 0);
  world.calendar.granted = true;
  world.calendar.phoneEvents.push({ id: "p1", calendarId: "local", title: "Piano lesson", begin: today.getTime() + 17.5 * 3_600_000, end: today.getTime() + 18.5 * 3_600_000, allDay: false, recurring: false });
}

/** A change the agent filed for the owner's approval: a new event tomorrow named `title`. */
const proposed = (id: string, title: string, more: Record<string, unknown> = {}) => agentRequest(id, {
  action: "schedule_event", account: "owner", source: { calendarId: "eliza-calendar/primary" }, recurrence: null,
  fields: { title, description: "", location: "Corner cafe", startAt: new Date(at(1, 15)).toISOString(), endAt: new Date(at(1, 16)).toISOString(), isAllDay: false, timeZone: "Europe/Lisbon", ...more },
});

type Proposed = Parameters<typeof textReview>[2];

/** The agent's next turn, `words` said alone. */
function says(world: Scene, words: string) {
  world.ask.nextReplyChunks = [words];
  world.ask.nextActions = () => [];
}

/**
 * The agent's next turn, a Calendar action proposed for this phone as eliza's agent at the pin proposes one: grounded with no grounding of its own,
 * so it carries no message (plugin-calendar device-proposals.vibe `groundCalendar`, agent-host proposal/offer.vibe `carriesMessage`), and waits pending
 * ten minutes beside every other.
 */
function proposes(world: Scene, words: string, id: string, operation: Proposed) {
  const review = world.telephony.textReview;
  if (review === undefined) world.telephony.textReview = textReview(world.notes.owner, id, operation);
  else alsoPending(review, id, operation);
  for (const one of [world.telephony.textReview?.proposal, ...(world.telephony.textReview?.others ?? [])]) if (one?.id === id) one.expiresAt = utc(Date.now() + 10 * 60_000);
  world.ask.nextReplyChunks = [words];
  world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
}

async function openSettingsFromHome({ open, page, press }: Capture) {
  if (await button(page, "Minimize chat").isVisible()) await minimizeChat(page);
  await press("home");
  await page.locator("[data-alpha-home-layer]:not([inert])").first().waitFor();
  await open("Settings");
}

/** Settings > Privacy > Calendar, where Google Calendar sync lives. */
async function calendarSettings(capture: Capture, pause = 2000) {
  await openSettingsFromHome(capture);
  await button(capture.page, "Privacy").click();
  await button(capture.page, "Calendar").click();
  await capture.page.getByRole("heading", { name: "Calendar", exact: true }).waitFor();
  await capture.page.waitForTimeout(pause);
}

/** Settings' list of what the agent did or waits for on this phone, under About. */
async function activity(capture: Capture) {
  await openSettingsFromHome(capture);
  await button(capture.page, "About").click();
  await button(capture.page, /Agent activity/).click();
  await capture.page.waitForTimeout(3000);
}

/** An event of mine on the Google calendar the agent is connected to, as eliza's managed calendar answers one (plugin-calendar-client feed/broker.vibe `cloudEventOf`). */
const ownGoogle = (title: string, begin: number, end: number, more: Parameters<typeof agentEvent>[3] = {}) => {
  const externalId = `${title.toLowerCase().replace(/\W+/g, "-")}${more.recurringEventId === undefined ? "" : `-${String(begin)}`}`;
  return agentEvent(title, begin, end, { provider: "google", calendarId: account.email ?? "", id: `google-owner:${encodeURIComponent(account.email ?? "")}:${externalId}`, externalId, timezone: zone, ...more });
};

/** The change of `event` the agent files for the owner's card, as eliza's calendar host files one of Google's (plugin-calendar plugin/host.vibe `change`). */
function googleChange(id: string, event: ReturnType<typeof ownGoogle>, fields: Record<string, unknown>, scope = "instance") {
  const { title, description, location, startAt, endAt, isAllDay } = event;
  const request = agentRequest(id, {
    action: "modify_event", account: "resident:agent", target: { source: { provider: "google", calendarId: event.calendarId }, eventId: event.id, expectedVersion: String(event.metadata["etag"]) },
    scope, fields: { title, description, location, startAt, endAt, isAllDay, timeZone: zone, ...fields },
  });
  Object.assign(request.payload, { targetStartAt: startAt });
  return request;
}

/** Each change of a Google event the form sends filed for the owner's card and answered 202, as eliza's calendar answers one (plugin-calendar routes.vibe `changed`). */
async function googleFiles({ page, world }: Capture) {
  await page.route(oneEvent, (route) => {
    const request = route.request();
    const id = decodeURIComponent(new URL(request.url()).pathname.split("/").at(-1) ?? "");
    const event = world.calendar.events.find((one) => one.id === id);
    if (request.method() !== "PATCH" || event?.provider !== "google") return route.fallback();
    const { title, location, startAt, endAt, isAllDay, recurrenceScope } = request.postDataJSON() as Record<string, string>;
    const filed = googleChange(`calendar-${String(world.calendar.approvals.length + 1).padStart(40, "0")}`, event, { title, location, startAt, endAt, isAllDay }, recurrenceScope);
    world.calendar.approvals.push(filed);
    return route.fulfill({ status: 202, json: { approvalRequestId: filed.id } });
  });
}

/** The conversation opened over Calendar from its dock. */
async function converse(page: Page) {
  await button(page, "Open conversation").click();
  await page.getByRole("textbox", { name: "Message Alpha" }).waitFor();
  await page.waitForTimeout(800);
}

/** `words` said to the open conversation, and the agent's reply waited for: its card, or `reply`. */
async function said(page: Page, words: string, reply?: string) {
  await page.getByRole("textbox", { name: "Message Alpha" }).fill(words);
  await button(page, "Send").click();
  await (reply === undefined ? button(page, "Approve") : page.getByText(reply).last()).waitFor({ timeout: 30_000 });
}

/** A Calendar action asked for in the open conversation: the agent's own reply to it, and time for a card to come. */
async function asksFor({ page, world }: Capture, words: string, reply: string, id: string, operation: Proposed) {
  proposes(world, reply, id, operation);
  await said(page, words, reply);
  await page.waitForTimeout(5000);
}

/** The phone's own calendar as `phoneCalendar` holds it, with a second event, a dentist visit tomorrow morning. */
function twoPhoneEvents(world: PhoneWorld) {
  const today = new Date();
  today.setHours(0, 0, 0, 0);
  world.calendar.granted = true;
  world.calendar.phoneEvents.push(
    { id: "p1", calendarId: "local", title: "Piano lesson", begin: today.getTime() + 17.5 * 3_600_000, end: today.getTime() + 18.5 * 3_600_000, allDay: false, recurring: false },
    { id: "p2", calendarId: "local", title: "Dentist", begin: today.getTime() + 33 * 3_600_000, end: today.getTime() + 34 * 3_600_000, allDay: false, recurring: false },
  );
}

/** The phone's own calendar, granted, with a school run this morning, in view when Calendar opens; it runs in the page. */
function morningPhone(world: PhoneWorld) {
  const today = new Date();
  today.setHours(0, 0, 0, 0);
  world.calendar.granted = true;
  world.calendar.phoneEvents.push({ id: "p1", calendarId: "local", title: "School run", begin: today.getTime() + 8 * 3_600_000, end: today.getTime() + 8.75 * 3_600_000, allDay: false, recurring: false });
}

/** Both a hidden standalone task and a trip through Home drive Calendar's foreground refresh. */
async function away(capture: Capture, pause = 1000) {
  if (standalone(capture.page, "Calendar")) await awayAndBack(capture.page, pause);
  else {
    await capture.press("home");
    await capture.page.waitForTimeout(pause);
    await capture.open("Calendar");
  }
  await capture.page.waitForTimeout(3000);
}

/** A draft offered to the returning owner must restore exactly the words they left. */
async function resumeDraft(page: Page, title: string) {
  await button(page, "Resume event draft").click();
  const field = page.getByRole("textbox", { name: "Title", exact: true });
  await field.waitFor();
  if (await field.inputValue() !== title) throw new Error("Calendar restored the wrong draft");
}

async function closeEventMenu(page: Page) {
  const menu = page.getByRole("menu");
  await menu.waitFor();
  await page.keyboard.press("Escape");
  await menu.waitFor({ state: "hidden" });
}

/** The day from today whose next night the clocks change in: an event from its evening to the next morning crosses the change. */
const clockChange = () => Array.from({ length: 400 }, (_, index) => index + 1).find((off) => midnight(off + 1).getTimezoneOffset() !== midnight(off + 2).getTimezoneOffset()) ?? 100;

/**
 * The agent's approval of `request` answered by `answer` in place of the agent's own, as eliza's approvals route answers (agent-host approvals/queue.vibe `resolvedKinds`),
 * which takes it off its pending list; "lost" is an approval the agent took whose answer never reached the phone.
 */
async function resolveWith(page: Page, request: ReturnType<typeof agentRequest>, answer: "invalidated" | "succeeded" | "lost") {
  await page.route("**/api/approvals/*/resolve", async (route) => {
    if (answer === "lost") {
      await route.fetch();
      return route.abort();
    }
    request.state = answer === "succeeded" ? "done" : "rejected";
    return route.fulfill({ json: { requestId: request.id, decision: "approve", kind: answer, text: "" } });
  });
}

/** The card of `request`, filed by the agent, brought in by leaving Calendar and coming back. */
async function card(capture: Capture, request: ReturnType<typeof agentRequest>) {
  capture.world.calendar.approvals.push(request);
  await away(capture);
  await capture.page.getByRole("region", { name: "Calendar change" }).waitFor({ timeout: 20_000 });
}

const utc = (ms: number) => new Date(ms).toISOString();

/** The zone the walker's clock, and so the page's, reads time in. */
const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;

/** The agent's calendar feed, and one event of the agent's calendar, at the network. */
const feed = "**/api/calendar/feed**";
const oneEvent = "**/api/calendar/events/**";

/** Every read of the agent's calendar unanswered until the returned release is called. */
async function unread(page: Page) {
  await page.route(feed, (route) => route.abort());
  return () => page.unroute(feed);
}

/** Each request `method` of `pattern` kept waiting, and answered as it would have been once the returned release is called. */
async function hold(page: Page, pattern: string, method: string) {
  const waiting: (() => Promise<void>)[] = [];
  let holding = true;
  await page.route(pattern, (route) => {
    if (!holding || route.request().method() !== method) return route.fallback();
    waiting.push(() => route.fallback());
    return undefined;
  });
  return async () => {
    holding = false;
    await Promise.all(waiting.splice(0).map((answer) => answer()));
  };
}

/** Each request `method` of `pattern` answered `json` with `status`, in place of the agent. */
const answers = (page: Page, pattern: string, method: string, json: Record<string, unknown>, status = 200) =>
  page.route(pattern, (route) => (route.request().method() === method ? route.fulfill({ status, json }) : route.fallback()));

/** The agent's event titled `title`, changed elsewhere: `more` of it, at its next version. */
function touched(world: Scene, title: string, more: Record<string, unknown> = {}) {
  const event = world.calendar.events.find((one) => one.title === title);
  if (event) Object.assign(event, more, { updatedAt: utc(Date.parse(event.updatedAt) + 60_000), metadata: { ...event.metadata, etag: String(Number(event.metadata["etag"]) + 1) } });
}

/** Another owner signed in, with a calendar of their own, until the returned sign-in brings the first owner and their calendar back. */
async function samSignsIn({ page, world }: Capture) {
  const mine = world.calendar.events;
  await page.route("**/api/v1/user", (route) => route.fulfill({ json: { success: true, data: { ...account, id: "user-2", email: "sam@alpha.test", name: "Sam" } } }));
  world.calendar.events = [agentEvent("Sam's studio visit", at(0, 10), at(0, 11)), agentEvent("Sam's school play", at(0, 13), at(0, 14.5))];
  return async () => {
    await page.unroute("**/api/v1/user");
    world.calendar.events = mine;
  };
}

/** What Ask Alpha was given with one turn, as eliza's agent reads it. */
interface Given {
  readonly view?: string;
  readonly calendarDay?: { readonly date: string };
  readonly selectedObject?: { readonly kind: string; readonly id: string; readonly revision: string; readonly accountId?: string };
}

/** The agent's answer that says what it was given with the turn. */
function givenWords(world: Scene, { view, calendarDay, selectedObject }: Given): string {
  if (selectedObject?.kind === "calendar-event" && selectedObject.accountId === undefined) return `the event ${world.calendar.events.find((event) => event.id === selectedObject.id)?.title ?? selectedObject.id}, at version ${selectedObject.revision}`;
  if (selectedObject?.kind === "calendar-event") return `the phone's event ${selectedObject.id === "p1" ? "Piano lesson" : selectedObject.id}, at revision ${selectedObject.revision.slice(0, 6)}`;
  if (selectedObject?.kind === "calendar-source") return "this phone's own calendar, which the form saves to";
  if (selectedObject !== undefined) return `no event, only what ${view ?? "the screen"} shows`;
  return calendarDay === undefined ? `no event and no day, in ${view ?? "Alpha"}` : `no event, only the day ${calendarDay.date}`;
}

async function limitPhoneCalendar({ page, onPhone }: Capture) {
  await onPhone((world) => { world.calendar.truncated = true; });
  await page.addInitScript(() => {
    const start = globalThis as { alphaCapturePrepare?: (phone: PhoneWorld) => void };
    const before = start.alphaCapturePrepare;
    start.alphaCapturePrepare = (phone) => {
      before?.(phone);
      phone.calendar.truncated = true;
    };
  });
}

async function dismissUndo(page: Page, after?: () => Promise<void>) {
  for (let stale = 0; stale < 3 && (await button(page, "Undo").isVisible()); stale += 1) {
    await button(page, "Undo").click();
    await page.waitForTimeout(300);
    await after?.();
  }
}

async function askDelete(capture: Capture, title: string) {
  await calendarOpen(capture);
  await openEvent(capture.page, title);
  await act(capture.page, "Delete");
  await capture.page.getByRole("alertdialog").waitFor();
}

async function startReminder(page: Page, title: string, time: string) {
  await newEvent(page);
  await button(page, "Reminders").click();
  await page.getByRole("textbox", { name: "Title" }).fill(title);
  await page.getByLabel("Reminder time").fill(time);
}

async function openNewReminder(page: Page, title: string, time: string) {
  await startReminder(page, title, time);
  await save(page);
  await scroll(page, "Calendar timeline", 3000);
  await page.waitForTimeout(500);
  await page.locator('[data-alpha-subview="calendar-list"]').getByRole("button", { name: new RegExp(`^${title}`) }).first().click();
  await page.waitForTimeout(1000);
}

async function calendarsSheet(page: Page, pause = 1200) {
  await month(page);
  await button(page, "Calendars").click();
  await page.getByRole("dialog", { name: "Calendars" }).waitFor();
  await page.waitForTimeout(pause);
}

async function minimizeChat(page: Page) {
  await button(page, "Minimize chat").click();
  await page.waitForTimeout(800);
}

async function leaveForm(capture: Capture, pause = 800) {
  await capture.press("back");
  await capture.page.waitForTimeout(800);
  if (await button(capture.page, "Back to calendar").isVisible()) await button(capture.page, "Back to calendar").click();
  if (pause > 0) await capture.page.waitForTimeout(pause);
}

async function discardDraft(capture: Capture) {
  await leaveForm(capture, 0);
  await button(capture.page, "Discard event draft").click();
  await button(capture.page, "Discard it").click();
}

async function declineInvitation(capture: Capture) {
  const { page } = capture;
  await pick(page, 3);
  await openEvent(page, "Northpoint partner dinner");
  await button(page, "No").click();
  await page.getByRole("alertdialog").waitFor();
  await button(page, "Decline").click();
  await button(page, "Undo").waitFor();
  const release = await hold(page, oneEvent, "DELETE");
  await away(capture);
  return release;
}

async function approveInFlight(capture: Capture, id: string) {
  const { page, shot } = capture;
  await card(capture, proposed(id, "Planning block", { timeZone: zone }));
  const release = await hold(page, "**/api/approvals/*/resolve", "POST");
  await button(page, "Approve").click();
  await page.waitForTimeout(1500);
  await shot("approved: on its way to the agent");
  const firstBack = await samSignsIn(capture);
  return { release, firstBack };
}

/** A poster as an image of it, drawn in a page of its own. */
const poster = (page: Page, lines: readonly string[]) => drawPage(page, lines, "poster.png");

/** Each turn of Ask Alpha answered with what the phone gave with it. */
async function saysWhatItIsGiven({ page, world }: Capture) {
  await page.route("**/api/conversations/*/messages/stream", (route) => {
    const { text, metadata } = route.request().postDataJSON() as { text: string; metadata?: { observation?: Given } };
    world.ask.nextReplyChunks = [`Asked "${text}", I was given ${givenWords(world, metadata?.observation ?? {})}.`];
    return route.fallback();
  });
}

/** `words` asked over what shows, and the answer that says what came with them. */
async function askOver(page: Page, words: string) {
  if (!(await page.getByRole("textbox", { name: "Message Alpha" }).isVisible())) await converse(page);
  await page.getByRole("textbox", { name: "Message Alpha" }).fill(words);
  await button(page, "Send").click();
  await page.getByText(`Asked "${words}", I was given`).last().waitFor({ timeout: 30_000 });
  await page.waitForTimeout(800);
}

/** The event titled `title` deleted from its page by the menu's `item`, the Undo notice showing. */
async function deleted(page: Page, title: string, item = "Delete") {
  await openEvent(page, title);
  await act(page, item);
  await confirmDelete(page);
  await button(page, "Undo").waitFor();
  await page.waitForTimeout(600);
}

/** The day from today on which the clocks change, forward or back. */
const changeDay = (way: "forward" | "back") => Array.from({ length: 400 }, (_, index) => index + 1)
  .find((off) => (way === "forward" ? midnight(off).getTimezoneOffset() > midnight(off + 1).getTimezoneOffset() : midnight(off).getTimezoneOffset() < midnight(off + 1).getTimezoneOffset())) ?? 100;

/** A day as a date field holds it. */
const dateField = (off: number) => `${String(midnight(off).getFullYear())}-${String(midnight(off).getMonth() + 1).padStart(2, "0")}-${String(midnight(off).getDate()).padStart(2, "0")}`;

/** The form saved, and what it ended with given time to come back. */
async function save(page: Page) {
  await button(page, "Save event").click();
  await page.waitForTimeout(2500);
}

/** The event titled `title` opened and its form shown. */
async function edit(page: Page, title: string) {
  await openEvent(page, title);
  await act(page, "Edit event");
  await page.getByRole("textbox", { name: "Title" }).waitFor();
  await page.waitForTimeout(600);
}

/** Each Calendar action the agent knows, by the capability a turn declares it with. */
const offers: Readonly<Record<string, string>> = {
  "calendar.local-event.v1": "add an event to this phone's calendar", "calendar.create.v1": "add an event to the calendar you chose",
  "calendar.next-read.v1": "read your next event", "calendar.named-read.v1": "read an event you name", "device.named-target.v1": "change or delete the event you name",
  "calendar.agenda-read.v1": "read your agenda",
};

/** The Calendar actions each turn declares, as the agent's answer lists them: all that eliza's agent, which offers every capability it knows (agent-host device-actions/enrollment.vibe), has this device declare. */
async function offersItself(capture: Capture, device: "phone" | "browser") {
  const { page, shot, world } = capture;
  await page.route("**/api/conversations/*/messages/stream", (route) => {
    const declared = (route.request().headers()["x-eliza-device-capabilities"] ?? "").split(",").flatMap((name) => offers[name] ?? []);
    world.ask.nextReplyChunks = [declared.length === 0 ? "For your calendar, I am offered nothing here." : `For your calendar, I am offered: ${declared.join("; ")}.`];
    return route.fallback();
  });
  const offered = (operation: Proposed) => {
    const review = textReview(world.notes.owner, "offers", operation);
    review.proposal.state = "rejected";
    world.telephony.textReview = review;
  };
  offered({ type: "calendar_read_next" });
  await page.route("**/api/client-devices/capabilities", async (route) => {
    const response = await route.fetch();
    const answer = (await response.json()) as { deviceActions: { capabilities: string[] } };
    if (!answer.deviceActions.capabilities.includes("sms.send.v1")) answer.deviceActions.capabilities.push("calendar.agenda-read.v1");
    return route.fulfill({ response, json: answer });
  });
  if (device === "browser") await restart(capture);
  else await calendarOpen(capture);
  await converse(page);
  await said(page, "what can you do with my calendar?", "For your calendar, I am offered");
  await shot(device === "phone" ? "everything the agent asks for that this phone runs" : "in a browser, what the agent is offered");
}

/** Return from the conversation or workflow and check the result at its source. */
async function calendarAfterReview(capture: Capture) {
  const { page } = capture;
  if (await button(page, "Minimize chat").isVisible()) await minimizeChat(page);
  await capture.press("home");
  await page.locator("[data-alpha-home-layer]:not([inert])").first().waitFor();
  await calendarOpen(capture);
}

/** A workflow's step on this phone turned into a read of its calendar for two days, as eliza's workflow reads one, opened for my review and approved. */
async function rangeStep(capture: Capture, { maximumEvents, card: cardLabel, ended, seedPhone = false }: { readonly maximumEvents: number; readonly card: string; readonly ended: string; readonly seedPhone?: boolean }) {
  const { open, page, shot } = capture;
  if (seedPhone) await capture.onPhone(twoPhoneEvents);
  const range = { calendarIds: ["1"], start: utc(at(0, 0)), end: utc(at(2, 0)), timeZone: zone, maximumEvents };
  await servePhoneRead(capture, { type: "read_calendar_range", ...range }, { id: "preview", kind: "Read", operation: "calendar_range", range });
  await startStatementDeviceReview(capture, () => open("Workflows"));
  await page.getByRole("region", { name: "Review device action" }).locator("summary").click();
  await page.waitForTimeout(800);
  await shot(cardLabel);
  await button(page, "Approve device action").click();
  await button(page, "Approve device action").waitFor({ state: "detached" });
  await page.getByText("Waiting for your phone…").waitFor({ state: "detached", timeout: 12_000 });
  await page.waitForTimeout(1500);
  await shot(ended);
  await capture.onPhone((world, seeded) => {
    const reads = world.calendar.eventReads.filter((read) => read.startsWith("readWorkflowRange "));
    if (world.calendar.phoneSaves !== 0) throw new Error("A workflow read wrote to the phone calendar");
    if (seeded) {
      if (reads.length !== 1 || reads[0] !== "readWorkflowRange 1") throw new Error("The reviewed range did not read the chosen calendar exactly once");
    } else if (world.calendar.granted || reads.length) throw new Error("The denied range accessed the phone calendar");
  }, seedPhone);
  await calendarAfterReview(capture);
  if (seedPhone) {
    await row(page, "Piano lesson").waitFor();
    await day(page, 1);
    await openEvent(page, "Dentist");
    await shot("the next day's event remains in Calendar after the range review");
  } else {
    await row(page, "Deep work").waitFor();
    await capture.onPhone((world) => {
      if (world.calendar.granted) throw new Error("Opening Calendar after the denial changed the phone permission");
    });
    await shot("the agent's day remains available without phone access");
  }
}

export const calendar: AreaFlows = {
  area: "calendar",
  flows: [
    {
      id: "days",
      title: "See my days and move through them",
      stories: [
        'spec/app/calendar/index.md, "Story: See my days"',
        'spec/app/calendar/index.md, "Story: Move through the days"',
        'spec/app/calendar/index.md, "Story: See my agent\'s Google Calendar"',
        'spec/app/calendar/presentation.md, "Story: Read the presentation of times"',
      ],
      world(world) {
        world.calendar.events.push(agentEvent("Overnight shift", at(2, 21), at(3, 6), { location: "St. Mary's" }));
      },
      phone: morningPhone,
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await shot("today: the phone's school run among the agent's events");
        const timeline = page.getByRole("region", { name: "Calendar timeline" });
        const box = await timeline.boundingBox();
        if (box) {
          await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
          await page.mouse.wheel(0, 900);
          await shot("this evening, down to midnight");
        }
        await day(page, 1);
        await page.waitForTimeout(1500);
        await shot("tomorrow from the week strip");
        await pick(page, 2);
        await shot("a day whose event runs past midnight");
        await openEvent(page, "Overnight shift");
        await shot("an event across two dates");
        await button(page, "Back to calendar").click();
        await month(page);
        await shot("the month dialog");
        await button(page, "Next month").click();
        await shot("next month in the dialog");
        await button(page, "Close month").click();
        await pick(page, freeDay(world));
        await scroll(page, "Calendar timeline", -3000);
        await page.waitForTimeout(500);
        await shot("a free day, said free at the top");
        await button(page, "Today").click();
        await page.waitForTimeout(1500);
        await shot("back to today");
      },
    },
    {
      id: "midnight",
      title: "The date changes at midnight",
      stories: ['spec/app/calendar/index.md, "Story: Move through the days"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.clock.install({ time: at(0, 24) - 100_000 });
        await calendarOpen(capture);
        await scroll(page, "Calendar timeline", 3000);
        await shot("today, a minute before midnight");
        await page.clock.runFor(160_000);
        await page.waitForTimeout(2500);
        await shot("past midnight: Calendar moved to the new today");
        await pick(page, 4);
        await shot("another day open");
        await page.clock.fastForward("24:00:00");
        await page.waitForTimeout(2500);
        await shot("a midnight later, that day stays open");
      },
    },
    {
      id: "clock-change",
      title: "An event across the clocks changing",
      stories: ['spec/app/calendar/presentation.md, "Story: Read the presentation of times"'],
      world(world) {
        const off = clockChange();
        world.calendar.events.push(agentEvent("Night train", at(off, 22), at(off + 1, 7), { location: "Union Station" }));
      },
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await pick(page, clockChange());
        await scroll(page, "Calendar timeline", 3000);
        await shot("the night the clocks change");
        await openEvent(page, "Night train");
        await shot("its ends in different offsets: both shown");
      },
    },
    {
      id: "phone-limited",
      title: "The phone's read cut short",
      stories: ['spec/app/calendar/index.md, "Story: See my days"', 'spec/app/calendar/presentation.md, "Story: Read the presentation of times"'],
      phone: morningPhone,
      async run(capture) {
        const { page, shot, world } = capture;
        await limitPhoneCalendar(capture);
        await calendarOpen(capture);
        await shot("the phone cut its read short: shown as limited");
        await pick(page, freeDay(world));
        await scroll(page, "Calendar timeline", -3000);
        await page.waitForTimeout(500);
        await shot("an empty day not called free while the phone's read is limited");
      },
    },
    {
      id: "google-connection",
      title: "Google connected, disconnected and back, beside the phone's calendar",
      stories: ['spec/app/calendar/index.md, "Story: See my agent\'s Google Calendar"', 'spec/app/calendar/index.md, "Story: See my days"'],
      phone: morningPhone,
      world: (world) => { world.calendar.events.push(ownGoogle("Gallery talk", at(0, 9.5), at(0, 10.5), { location: "Minnesota Street Project" })); },
      async run(capture) {
        const { shot, world } = capture;
        await calendarOpen(capture);
        await shot("the agent's Google rows and the phone's together");
        const all = world.calendar.events;
        world.calendar.events = all.filter(({ provider }) => provider !== "google");
        await away(capture);
        await shot("Google disconnected: its rows gone at once, the phone's stay");
        world.calendar.events = all;
        await away(capture);
        await shot("Google connected again: the day read from it");
      },
    },
    {
      id: "wide",
      title: "Several days side by side, and the schedule",
      viewport: wide,
      stories: [
        'spec/app/calendar/index.md, "Story: Move through the days"',
        'spec/app/calendar/presentation.md, "Story: Read the presentation of times"',
        'spec/app/calendar/index.md, "Story: See my days"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await shot("days side by side on a wide screen");
        await page.locator("[data-alpha-calendar-day]").last().getByRole("button").first().click();
        await button(page, "Back to calendar").waitFor();
        await page.waitForTimeout(800);
        await shot("an event opened from the next day's column");
        await button(page, "Back to calendar").click();
        await page.waitForTimeout(800);
        await month(page);
        await shot("the month dialog with its layouts");
        await button(page, "Schedule").click();
        await page.getByRole("region", { name: "Schedule" }).waitFor();
        await shot("the schedule through next month");
        await row(page, "Northpoint partner dinner").click();
        await button(page, "Back to calendar").waitFor();
        await shot("an event opened from the schedule");
        await button(page, "Back to calendar").click();
        await month(page);
        await button(page, "Day").click();
        await page.waitForTimeout(1500);
        await shot("back to the days");
        await page.setViewportSize({ width: 390, height: 844 });
        await page.waitForTimeout(1500);
        await shot("the screen narrowed: one day again");
      },
    },
    {
      id: "search-and-hide",
      title: "Search my events, and hide a calendar",
      viewport: wide,
      stories: [
        'spec/app/calendar/index.md, "Story: Search my events and choose which calendars I see"',
        'spec/app/calendar/presentation.md, "Story: Hide what I do not want to see"',
        'spec/app/calendar/presentation.md, "Story: Know which calendar an event is on"',
      ],
      world(world) {
        const calendarId = "family01@group.calendar.google.com";
        world.calendar.listed = [{ provider: "google", side: "owner", calendarId, summary: "Family", primary: false }];
        world.calendar.events.push(ownGoogle("School concert", at(0, 9.5), at(0, 10.5), { calendarId }));
      },
      phone: morningPhone,
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await button(page, "Search events").click();
        await shot("search opened over the days");
        await page.getByRole("searchbox", { name: "Search events" }).fill("dinner");
        await page.waitForTimeout(1000);
        await shot("events matching dinner");
        await page.getByRole("searchbox", { name: "Search events" }).fill("zebra");
        await page.waitForTimeout(800);
        await shot("no matching events");
        await page.getByRole("searchbox", { name: "Search events" }).fill("dentist");
        await page.waitForTimeout(800);
        await page.getByRole("region", { name: "Search results" }).getByRole("button").first().click();
        await button(page, "Back to calendar").waitFor();
        await shot("a match opened");
        await button(page, "Back to calendar").click();
        await month(page);
        await button(page, "Calendars").click();
        await page.getByRole("dialog", { name: "Calendars" }).waitFor();
        await shot("the Calendars sheet");
        await page.getByRole("dialog", { name: "Calendars" }).getByRole("switch").first().click();
        await shot("one calendar hidden");
        await capture.press("back");
        await page.waitForTimeout(1000);
        await shot("the days without the hidden calendar");
        if (!standalone(page, "Calendar")) {
          await capture.press("home");
          await page.locator("[data-alpha-home-layer]:not([inert])").waitFor();
          await shot("Home's cards without the hidden calendar");
        }
        await restart(capture);
        await shot("after a restart the calendar stays hidden");
        await month(page);
        await button(page, "Calendars").click();
        await page.getByRole("dialog", { name: "Calendars" }).waitFor();
        await page.waitForTimeout(1000);
        await shot("the Calendars sheet keeps the choice after a restart");
      },
    },
    {
      id: "event",
      title: "Look at an event, who comes, and its place in Maps",
      stories: [
        'spec/app/calendar/index.md, "Story: Look at an event"',
        'spec/app/calendar/presentation.md, "Story: See who comes, in Alpha\'s words"',
        'spec/app/calendar/presentation.md, "Story: Know which calendar an event is on"',
      ],
      world(world) {
        const person = (displayName: string, responseStatus: string, organizer = false) =>
          ({ email: `${displayName.split(" ")[0]?.toLowerCase() ?? ""}@lumen.example`, displayName, responseStatus, self: false, organizer, optional: false });
        for (const event of world.calendar.events) if (event.title === "Northpoint partner dinner") event.htmlLink = "https://calendar.google.com/calendar/event?eid=northpoint";
        world.calendar.events.push(ownGoogle("Launch review", at(0, 9.5), at(0, 10.5), {
          description: "Walk through the launch page. Decide on the photographs before Friday.", conferenceLink: "https://meet.google.com/abc-defg-hij", htmlLink: "https://calendar.google.com/calendar/event?eid=launch",
          attendees: [person("Maya Chen", "accepted", true), person("Jordan Park", "accepted"), person("Lena Ruiz", "tentative"), person("Priya Nair", "declined"), person("Dad", "delegated")],
        }));
      },
      phone: morningPhone,
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await openEvent(page, "School run");
        await shot("an event of the phone's calendar");
        await button(page, "Open in Android Calendar").click();
        if (standalone(page, "Calendar")) {
          await awayAndBack(page, 1000);
          await button(page, "Open in Android Calendar").waitFor();
          await shot("Calendar refreshed the phone event after returning from Android Calendar");
        } else {
          await page.waitForTimeout(2000);
          await shot("Android Calendar opened from it: Alpha steps aside to Home");
          await button(page, "Back to calendar").waitFor({ timeout: 10_000 }).catch(() => capture.open("Calendar"));
          await page.waitForTimeout(2000);
          await shot("back in Calendar from Android Calendar, the event read again");
          await capture.press("back");
          await page.waitForTimeout(1500);
          await shot("Back from that event leaves Calendar for Home");
          await capture.open("Calendar");
          await page.waitForTimeout(2500);
          await shot("Calendar opened again: the event comes back, its action restored");
        }
        await button(page, "Back to calendar").click();
        await page.waitForTimeout(1500);
        await openEvent(page, "Launch review");
        await shot("an event with a video call, people and notes");
        const details = page.locator('[data-alpha-subview="calendar-detail"]');
        const box = await details.boundingBox();
        if (box) {
          await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
          await page.mouse.wheel(0, 700);
          await shot("the people and their replies: declined and delegated too");
        }
        await button(page, "Event actions").click();
        await shot("the event's actions");
        await closeEventMenu(page);
        await button(page, "Back to calendar").click();
        await openEvent(page, "Lunch · Priya");
        await shot("an event with a place");
        if (standalone(page, "Calendar")) {
          await button(page, /^Open .* in Maps$/).click();
          await page.waitForFunction(() => localStorage.getItem("alpha.calendar.maps.place")?.includes("Tartine") === true);
          await awayAndBack(page, 1000);
          await button(page, /^Open .* in Maps$/).waitFor();
          await shot("Calendar restored the open event after the Maps handoff");
          await button(page, /^Open .* in Maps$/).click();
          world.calendar.events = world.calendar.events.filter((event) => event.title !== "Lunch · Priya");
          await awayAndBack(page, 1000);
          await button(page, "Back to calendar").waitFor({ state: "hidden" });
          await shot("the removed event closed on returning from Maps");
        } else {
          await button(page, /^Open .* in Maps$/).click();
          await page.waitForTimeout(2500);
          await shot("its place in Maps");
          await capture.press("back");
          await page.waitForTimeout(2500);
          await shot("back on the event from Maps");
          await button(page, /^Open .* in Maps$/).click();
          await page.waitForTimeout(2000);
          world.calendar.events = world.calendar.events.filter((event) => event.title !== "Lunch · Priya");
          await capture.press("back");
          await page.waitForTimeout(3000);
          await shot("the event went while I was in Maps");
        }
        await pick(page, 3);
        await openEvent(page, "Northpoint partner dinner");
        await shot("a Google invitation, its page offered in Google Calendar");
      },
    },
    {
      id: "phone-access",
      title: "Let Calendar read my phone's calendar",
      stories: [
        'spec/app/calendar/index.md, "Story: Let Calendar read my phone\'s calendar"',
        'spec/app/calendar/writing.md, "Story: Know why Save is off"',
      ],
      phone: (world) => {
        const today = new Date();
        today.setHours(0, 0, 0, 0);
        world.calendar.phoneEvents.push({ id: "p1", calendarId: "local", title: "Piano lesson", begin: today.getTime() + 17.5 * 3_600_000, end: today.getTime() + 18.5 * 3_600_000, allDay: false, recurring: false });
      },
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await shot("the agent's calendar alone, no notice asking");
        await newEvent(page);
        await shot("New event asked Android, and the phone's calendar is offered");
        await page.getByRole("textbox", { name: "Title" }).fill("Swim");
        await button(page, "This phone's calendar").click();
        await shot("a new event for the phone's calendar");
        await button(page, "Back to calendar").click();
        await page.waitForTimeout(1500);
        await scroll(page, "Calendar timeline", 900);
        await page.waitForTimeout(500);
        await shot("only offered so far: the evening without the phone's events");
        await button(page, "Resume event draft").click();
        await button(page, "Save event").click();
        await page.waitForTimeout(3000);
        await shot("saved to the phone's calendar once Android said yes");
        await away(capture);
        await scroll(page, "Calendar timeline", 900);
        await page.waitForTimeout(500);
        await shot("left and back: the phone's piano lesson among the agent's evening");
        await capture.onPhone((world) => { world.calendar.granted = false; });
        await away(capture);
        await scroll(page, "Calendar timeline", 900);
        await page.waitForTimeout(500);
        await shot("access withdrawn in Android: the phone's rows are gone");
      },
    },
    {
      id: "phone-denied",
      title: "The phone's calendar refused",
      stories: [
        'spec/app/calendar/index.md, "Story: Let Calendar read my phone\'s calendar"',
        'spec/app/calendar/writing.md, "Story: Know why Save is off"',
        'spec/app/calendar/presentation.md, "Story: Know what to do when Calendar cannot read"',
      ],
      phone: (world) => {
        world.calendar.denies = true;
      },
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Piano");
        await button(page, "This phone's calendar").click();
        await shot("a new event for the phone's calendar, not yet asked");
        await button(page, "Save event").click();
        await page.getByText("No access").first().waitFor();
        await scroll(page, "Event details", -3000);
        await shot("Android said no: Save is off and Settings offered");
      },
    },
    {
      id: "not-connected",
      title: "Calendar with no account",
      stories: [
        'spec/app/calendar/index.md, "Story: See only my own account\'s calendar"',
        'spec/app/calendar/presentation.md, "Story: Know what to do when Calendar cannot read"',
        'spec/app/calendar/index.md, "Story: See my agent\'s Google Calendar"',
      ],
      device: "browser",
      world(world) {
        world.signedIn = false;
        world.inbox.google = undefined;
      },
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await shot("Not connected, with Settings");
        await month(page);
        await shot("the month dialog without an account");
        await button(page, "Close month").click();
        await button(page, "Open Calendar settings").click();
        await page.waitForTimeout(2000);
        await shot("Calendar's settings say Not connected");
      },
    },
    {
      id: "agent-down",
      title: "The agent can't be reached",
      stories: ['spec/app/calendar/presentation.md, "Story: Know what to do when Calendar cannot read"'],
      world(world) {
        world.calendar.down = true;
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await page.waitForTimeout(3000);
        await shot("the agent answers 503: the day stays blank");
        world.calendar.down = false;
        await away(capture, 800);
        await shot("the agent back: the day is read");
      },
    },
    {
      id: "read-failed",
      title: "Calendar couldn't read, a partial read, and Retry",
      stories: [
        'spec/app/calendar/presentation.md, "Story: Know what to do when Calendar cannot read"',
        'spec/app/calendar/index.md, "Story: See my days"',
        'spec/app/calendar/index.md, "Story: Keep what I see current"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await page.route("**/api/calendar/feed**", (route) => route.abort());
        await day(page, 1);
        await page.getByText("Couldn't load day").waitFor();
        await shot("the day couldn't be read, Retry offered");
        await page.unroute("**/api/calendar/feed**");
        world.calendar.feedState = "partial";
        await button(page, "Retry").click();
        await page.waitForTimeout(2500);
        await shot("Google gave only part of the day");
        world.calendar.feedState = "complete";
        await button(page, "Today").click();
        world.calendar.events.push(agentEvent("Call with the landlord", at(0, 18), at(0, 18.5)));
        await away(capture, 1000);
        await scroll(page, "Calendar timeline", 600);
        await shot("back in front, read again with the new event");
      },
    },
    {
      id: "current",
      title: "Keep what I see current",
      viewport: wide,
      stories: ['spec/app/calendar/index.md, "Story: Keep what I see current"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await button(page, "Search events").click();
        await page.getByRole("searchbox", { name: "Search events" }).fill("lunch");
        await page.waitForTimeout(800);
        await shot("searching for lunch");
        await away(capture);
        await shot("left and back: the search closed");
        await month(page);
        await shot("the month dialog open");
        await away(capture);
        await shot("left and back: the month dialog closed");
        world.calendar.events.push(agentEvent("Early call", at(0, 8), at(0, 8.5)));
        await shot("the agent's calendar gained an early call, not yet read");
        await row(page, "Early call").waitFor({ timeout: 75_000 });
        await shot("a minute later Calendar read again: the early call shows");
        if (standalone(page, "Calendar")) {
          world.calendar.events.push(agentEvent("Prep call", at(0, 9), at(0, 9.5)));
          await away(capture);
          await row(page, "Prep call").waitFor();
          await shot("a new event from the agent appears when Calendar returns to the foreground");
          return;
        }
        world.ask.nextReplyChunks = ["I've proposed a prep call at 9 today. It's waiting for your approval."];
        world.ask.nextActions = () => {
          world.calendar.approvals.push(proposed("approval-prep", "Prep call", { location: "", startAt: new Date(at(0, 9)).toISOString(), endAt: new Date(at(0, 9.5)).toISOString(), timeZone: zone }));
          return [{ action: "CALENDAR", data: { subaction: "create_event", approvalRequestId: "approval-prep" } }];
        };
        await converse(page);
        await said(page, "add a prep call at 9 today");
        await page.getByRole("button", { name: "Approve", exact: true }).last().click();
        await page.waitForTimeout(3000);
        await shot("approved in the chat over Calendar");
        await button(page, "Minimize chat").click();
        await page.waitForTimeout(1500);
        await shot("the committed change read in at once: the prep call shows");
      },
    },
    {
      id: "from-home",
      requiresLauncher: "Opens Calendar from the agenda card on Home.",
      title: "A tap on Home's agenda card opens Calendar",
      stories: ['spec/app/home/cards.md, "Story: Open my day from a card"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.waitForTimeout(2500);
        await shot("Home's agenda card");
        await agendaCard(page).click();
        await button(page, /^Choose date/).waitFor();
        await page.waitForTimeout(2000);
        await shot("Calendar opened on that day");
      },
    },
    {
      id: "from-home-later",
      requiresLauncher: "Checks the agenda card on Home after time advances.",
      title: "Open Calendar on a later day from Home",
      stories: ['spec/app/home/cards.md, "Story: Open my day from a card"'],
      world(world) {
        world.calendar.events = world.calendar.events.filter((event) => Date.parse(event.startAt) >= at(1, 0) || Date.parse(event.endAt) <= at(0, 0));
      },
      async run(capture) {
        const { page, shot } = capture;
        await page.waitForTimeout(2500);
        await shot("Home's card leads with tomorrow");
        await agendaCard(page).click();
        await button(page, /^Choose date/).waitFor();
        await page.waitForTimeout(2000);
        await shot("Calendar opened on today, not on tomorrow as tapped");
      },
    },
    {
      id: "write",
      title: "Write an event, set its time, and save it",
      stories: [
        'spec/app/calendar/editor.md, "Story: Write an event"',
        'spec/app/calendar/writing.md, "Story: Set an event\'s time with controls that never produce an impossible range"',
        'spec/app/calendar/writing.md, "Story: Know why Save is off"',
        'spec/app/calendar/writing.md, "Story: Be told what a write to the agent\'s calendar did"',
      ],
      phone: phoneCalendar,
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await shot("a new event's form");
        await page.getByRole("textbox", { name: "Location" }).fill("Corner cafe");
        await scroll(page, "Event details", -3000);
        await shot("Save is off without a title, no reason said");
        await page.getByRole("textbox", { name: "Title" }).fill("Coffee with Ana");
        for (let step = 0; step < 3; step += 1) await button(page, "Start later").click();
        await button(page, "End later").click();
        await shot("the start nudged and the end moved");
        for (let step = 0; step < 8; step += 1) if (await button(page, "End earlier").isEnabled()) await button(page, "End earlier").click();
        await shot("the shortest the event can be");
        const details = page.getByRole("region", { name: "Event details" });
        const box = await details.boundingBox();
        if (box) {
          await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
          await page.mouse.wheel(0, 900);
          await shot("the rest of the form");
        }
        await page.route("**/api/calendar/events", (route) => route.fulfill({ status: 400, json: { code: "CALENDAR_REQUEST_INVALID", error: "The event needs a title, a start, an end and an idempotency key." } }));
        await button(page, "Save event").click();
        await page.waitForTimeout(2500);
        await scroll(page, "Event details", -3000);
        await shot("the agent refused the save: the edits kept to save again, nothing says so");
        await page.unroute("**/api/calendar/events");
        await button(page, "Save event").click();
        await page.waitForTimeout(2500);
        await shot("saved again, to the agent's calendar, and read back");
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Away for the day");
        await page.getByRole("switch", { name: "All day" }).click();
        await shot("an all-day event");
        await button(page, "This phone's calendar").click();
        await button(page, "Weekly").click();
        await shot("a weekly all-day event on the phone's calendar");
        await button(page, "Save event").click();
        await page.waitForTimeout(2500);
        await shot("the all-day event among the days");
        await newEvent(page);
        await button(page, "Reminders").click();
        await page.getByRole("textbox", { name: "Title" }).fill("Water the plants");
        await shot("the form as a reminder");
        await button(page, "Discard calendar draft").click();
        await shot("discard asks first");
        await button(page, "Discard").click();
        await page.waitForTimeout(1000);
        await shot("the draft discarded");
      },
    },
    {
      id: "handoff",
      title: "Hand Android Calendar what Alpha cannot write",
      stories: ['spec/app/calendar/editor.md, "Story: Hand Android Calendar what Alpha cannot write"'],
      phone: phoneCalendar,
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Briefing");
        await button(page, "This phone's calendar").click();
        await page.getByRole("switch", { name: "Video link" }).click();
        await button(page, "10 min").click();
        await shot("a video link and an alert go to Android Calendar");
        await button(page, "Add people").click();
        await page.getByRole("textbox", { name: "Name or email" }).fill("maya@lumen.example");
        await shot("adding a guest");
        await button(page, "Open in Android Calendar").click();
        await page.waitForTimeout(2000);
        await shot("handed to Android Calendar, nothing written");
      },
    },
    {
      id: "doubt",
      title: "Never create an event twice",
      stories: ['spec/app/calendar/editor.md, "Story: Never create an event twice"'],
      phone: (world) => {
        world.calendar.granted = true;
        world.calendar.lost = true;
      },
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Walk");
        await button(page, "This phone's calendar").click();
        await button(page, "Save event").click();
        await button(page, "Check if events were saved").waitFor();
        await page.waitForTimeout(2000);
        await scroll(page, "Event details", -3000);
        await shot("Alpha can't tell whether the event was saved");
        await capture.onPhone((world) => { world.calendar.lost = false; });
        await button(page, "Check if events were saved").click();
        await page.waitForTimeout(2500);
        await shot("the receipts found it, saved once");
        if (await button(page, "Back to calendar").isVisible()) await button(page, "Back to calendar").click();
        await capture.onPhone((world) => { world.calendar.lost = true; });
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Run");
        await button(page, "This phone's calendar").click();
        await button(page, "Save event").click();
        await button(page, "Check if events were saved").waitFor();
        await capture.onPhone((world) => {
          world.calendar.lost = false;
          world.calendar.creations.clear();
          world.calendar.phoneEvents = world.calendar.phoneEvents.filter((event) => event.title !== "Run");
        });
        await button(page, "Check if events were saved").click();
        await page.waitForTimeout(2500);
        await scroll(page, "Event details", -3000);
        await shot("the receipts don't have it: Create new offered");
        if (await button(page, "Create a separate event").isVisible()) {
          await button(page, "Create a separate event").click();
          await page.waitForTimeout(2500);
          await shot("after Create new: the form stays, to be saved as a separate event");
        }
        if (await button(page, "Back to calendar").isVisible()) await button(page, "Back to calendar").click();
        await capture.onPhone((world) => { world.calendar.receiptsFail = true; });
        if (await button(page, "Resume event draft").isVisible()) await button(page, "Resume event draft").click();
        else await newEvent(page);
        await page.waitForTimeout(1500);
        if (await button(page, "Check if events were saved").isVisible()) await button(page, "Check if events were saved").click();
        await page.waitForTimeout(2500);
        await scroll(page, "Event details", -3000);
        await shot("Check with the receipts unreadable: Alpha won't create it yet");
      },
    },
    {
      id: "change-in-doubt",
      title: "Know what happened to a change in doubt",
      stories: [
        'spec/app/calendar/editor.md, "Story: Know what happened to a change in doubt"',
        'spec/app/calendar/writing.md, "Story: Change an event only where Alpha can do it exactly"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await openEvent(page, "Deep work");
        await act(page, "Edit event");
        await page.getByRole("textbox", { name: "Title" }).fill("Deep work: onboarding");
        await shot("editing an event of the agent's calendar");
        touched(world, "Deep work", { title: "Deep work (moved)", startAt: utc(at(0, 12)), endAt: utc(at(0, 13.5)) });
        await away(capture, 800);
        await capture.press("back");
        await button(page, "Resume event draft").click();
        await page.waitForTimeout(1500);
        await shot("the resumed draft after the event moved: mine or the saved one");
        await button(page, "Keep my changes").click();
        await page.waitForTimeout(1000);
        await shot("my changes kept over the moved event");
        await save(page);
        await shot("saved over the moved event");
        if (await button(page, "Back to calendar").isVisible()) await button(page, "Back to calendar").click();
        world.calendar.stalled = true;
        await openEvent(page, "Jordan · term sheet");
        await act(page, "Edit event");
        await page.getByRole("textbox", { name: "Title" }).fill("Jordan · signed term sheet");
        await button(page, "Save event").click();
        await page.waitForTimeout(2500);
        await shot("a change sent and never answered");
        world.calendar.stalled = false;
        await restart(capture);
        await scroll(page, "Calendar timeline", 400);
        await shot("after a restart the first read already let the doubt go");
        await page.locator('[data-alpha-subview="calendar-list"]').getByRole("button", { name: /Jordan/ }).first().click();
        await button(page, "Back to calendar").waitFor();
        await page.waitForTimeout(1500);
        await shot("the event opened after the restart: changed, no longer in doubt");
      },
    },
    {
      id: "edit-limits",
      title: "Change an event only where Alpha can do it exactly",
      stories: ['spec/app/calendar/writing.md, "Story: Change an event only where Alpha can do it exactly"'],
      world(world) {
        world.calendar.events.push(ownGoogle("Gallery talk", at(0, 14), at(0, 15)), ...[0, 7].map((off) => ownGoogle("Choir", at(off, 9), at(off, 10), { recurringEventId: "choir" })));
      },
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await openEvent(page, "Gallery talk");
        await button(page, "Event actions").click();
        await shot("a Google event of mine: Alpha's own Delete, no word of Google Calendar");
        await page.getByRole("menuitem", { name: "Delete", exact: true }).click();
        await confirmDelete(page);
        await button(page, "Undo").waitFor();
        await away(capture);
        await dismissUndo(page);
        await shot("deleted there, the agent refuses it for Google: what Alpha says");
        await page.waitForTimeout(6000);
        await pick(page, 2);
        await openEvent(page, "Standup");
        await button(page, "Event actions").click();
        await shot("a repeating event's actions");
        await page.getByRole("menuitem", { name: "Edit event", exact: true }).click();
        await page.waitForTimeout(1000);
        await shot("which occurrences the change applies to");
        await capture.press("back");
        await page.waitForTimeout(1000);
        await button(page, "Back to calendar").click();
        await page.waitForTimeout(1000);
        await button(page, "Today").click();
        await page.waitForTimeout(1500);
        await openEvent(page, "Choir");
        await act(page, "Edit event");
        await page.waitForTimeout(1000);
        await shot("a Google series: this and following and every event offered too");
        await capture.press("back");
        await page.waitForTimeout(1000);
        await button(page, "Back to calendar").click();
        await page.waitForTimeout(1000);
        await pick(page, 3);
        await openEvent(page, "Northpoint partner dinner");
        await button(page, "Event actions").click().catch(() => undefined);
        await shot("an invitation's menu: Edit, and no Delete beside its No");
      },
    },
    {
      id: "delete",
      title: "Delete an event, and undo it before it is sent",
      stories: [
        'spec/app/calendar/editor.md, "Story: Delete an event, or answer an invitation"',
        'spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await askDelete(capture, "Gym");
        await shot("Delete asks first");
        await button(page, "No").click();
        await shot("No keeps the event");
        await act(page, "Delete");
        await button(page, "Yes").click();
        await button(page, "Undo").waitFor();
        await shot("deleted, with Undo for ten seconds");
        await button(page, "Undo").click();
        await page.waitForTimeout(1000);
        await shot("Undo shows the event again");
        await openEvent(page, "Lunch · Priya");
        await act(page, "Delete");
        await confirmDelete(page);
        await button(page, "Undo").waitFor();
        await shot("Lunch deleted, with Undo");
        await away(capture);
        await shot("left Calendar and back: the deletion was sent, its Undo still shown");
        await page.route("**/api/calendar/events/**", (route) => (route.request().method() === "DELETE" ? route.fulfill({ status: 409, json: { code: "CALENDAR_TARGET_CHANGED" } }) : route.fallback()));
        await openEvent(page, "Jordan · term sheet");
        await act(page, "Delete");
        await confirmDelete(page);
        await page.waitForTimeout(13_000);
        await scroll(page, "Calendar timeline", 300);
        await shot("the agent refused the deletion: the event shown again");
        await page.unroute("**/api/calendar/events/**");
        await openEvent(page, "Gym");
        await act(page, "Delete");
        await button(page, "Yes").click();
        await page.waitForTimeout(15_000);
        await shot("the window ended, the deletion sent");
        await pick(page, 2);
        await openEvent(page, "Standup");
        await button(page, "Event actions").click();
        await shot("a repeating event's deletes");
        await page.getByRole("menuitem", { name: "Delete the series", exact: true }).click();
        await page.getByRole("alertdialog").waitFor();
        await shot("deleting the whole series asks first");
        await button(page, "Keep it").click();
      },
    },
    {
      id: "invite",
      title: "Answer an invitation, or decline it, where eliza's agent takes no answer for Google (plugin-calendar managed-provider.vibe)",
      stories: ['spec/app/calendar/editor.md, "Story: Delete an event, or answer an invitation"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await pick(page, 3);
        await shot("the invitation over the day");
        await openEvent(page, "Northpoint partner dinner");
        await shot("Going, Maybe or No");
        await button(page, "Maybe").click();
        await page.waitForTimeout(2500);
        await shot("Maybe tapped, which the agent refuses for Google: what Alpha says");
        await button(page, "Back to calendar").click();
        await away(capture);
        await openEvent(page, "Northpoint partner dinner");
        await button(page, "No").click();
        await page.getByRole("alertdialog").waitFor();
        await shot("Decline asks first");
        await button(page, "Decline").click();
        await page.waitForTimeout(1500);
        await shot("declined, with Undo");
        await page.waitForTimeout(15_000);
        await shot("the window over, the decline the agent refuses: what Alpha says");
      },
    },
    {
      id: "restart",
      title: "Keep my draft, and a deletion, through a restart",
      stories: [
        'spec/app/calendar/editor.md, "Story: Keep my draft through a restart"',
        'spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Dinner with Sam");
        await page.getByRole("textbox", { name: "Location" }).fill("Nopa");
        await away(capture, 1000);
        await shot("the draft set aside, offered back");
        await button(page, "Discard event draft").click();
        await shot("discarding the kept draft asks first");
        await button(page, "Keep it").click();
        await page.waitForTimeout(800);
        await restart(capture);
        await resumeDraft(page, "Dinner with Sam");
        if (await page.getByRole("textbox", { name: "Location" }).inputValue() !== "Nopa") throw new Error("The saved location was lost");
        await shot("after a restart the kept draft restores its title and location");
        await discardDraft(capture);
        await newEvent(page);
        if (await page.getByRole("textbox", { name: "Title" }).inputValue()) throw new Error("A discarded event returned");
        await shot("New event opens blank after the owner discards the draft");
        await capture.press("back");
        await page.waitForTimeout(1000);
        await shot("that blank form closed: no draft offered");
        await newEvent(page);
        const freed = await storageFull(page, "alpha.calendar.form.");
        await page.getByRole("textbox", { name: "Title" }).fill("Dinner with Sam and Ana");
        await page.waitForTimeout(1500);
        await scroll(page, "Event details", -3000);
        await shot("not saved on this phone, Retry offered");
        await button(page, "Retry").click();
        await page.waitForTimeout(1000);
        await shot("Retry while the phone is still full: still not saved");
        await freed();
        if (await button(page, "Retry").isVisible()) await button(page, "Retry").click();
        await page.waitForTimeout(1500);
        await shot("Retry kept the draft on the phone");
        await capture.press("back");
        await page.waitForTimeout(1000);
        await openEvent(page, "Gym");
        await act(page, "Delete");
        await confirmDelete(page);
        await button(page, "Undo").waitFor();
        await restart(capture);
        await shot("a deletion a restart paused");
        await button(page, "Keep it").click();
        await page.waitForTimeout(1000);
        await scroll(page, "Calendar timeline", 600);
        await shot("kept, not deleted");
      },
    },
    {
      id: "unreadable-draft",
      title: "A kept draft the phone cannot read",
      stories: ['spec/app/calendar/editor.md, "Story: Recover a draft the phone cannot read"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Half written");
        if (standalone(page, "Calendar")) await leaveForm(capture);
        else await capture.press("home");
        await page.waitForTimeout(1000);
        await page.evaluate(() => {
          for (const key of Object.keys(localStorage)) if (key.startsWith("alpha.calendar.form.")) localStorage.setItem(key, "{");
        });
        await restart(capture);
        await shot("the kept draft can't be read, and is kept as it is");
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Another draft");
        await shot("a new draft while the old one is unreadable");
        await button(page, "Back to calendar").click();
        if (await button(page, "Reset draft").isVisible()) {
          await button(page, "Reset draft").click();
          await page.waitForTimeout(1000);
          await shot("the unreadable draft reset");
        }
      },
    },
    {
      id: "accounts",
      title: "Each account's draft stays with that account",
      stories: [
        'spec/app/calendar/editor.md, "Story: Keep each account\'s draft with that account"',
        'spec/app/calendar/index.md, "Story: See only my own account\'s calendar"',
      ],
      phone: morningPhone,
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Pick up the dry cleaning");
        await away(capture, 1000);
        await shot("the owner's draft offered");
        world.signedIn = false;
        await capture.onPhone((phone) => { phone.signedIn = false; });
        await away(capture, 1500);
        await shot("signed out: no agent rows and no draft offered");
        world.signedIn = true;
        await capture.onPhone((phone) => { phone.signedIn = true; });
        await away(capture, 1000);
        await button(page, "Resume event draft").waitFor();
        await shot("signed in again, the owner's draft is offered back");
        const firstBack = await samSignsIn(capture);
        await away(capture);
        await row(page, "Sam's studio visit").waitFor();
        if (await button(page, "Resume event draft").isVisible()) throw new Error("Sam could resume another owner's draft");
        await shot("another owner signed in: no draft of the first, the phone's calendar stays");
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Sam's own plan");
        await capture.press("back");
        await page.waitForTimeout(1000);
        await shot("the other owner's own draft, set aside");
        await firstBack();
        await away(capture);
        await resumeDraft(page, "Pick up the dry cleaning");
        await shot("the first owner's draft restored without Sam's changes");
      },
    },
    {
      id: "reminders",
      title: "Reminders among my events, and reopening one",
      stories: [
        'spec/app/calendar/index.md, "Story: See reminders among my events"',
        'spec/app/calendar/reminderReopen.md, "Story: Review reopening the selected reminder without an alert"',
        'spec/app/calendar/editor.md, "Story: Write an event"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await startReminder(page, "Bring the blue notebook", "21:30");
        await button(page, "At start").click();
        await page.getByRole("textbox", { name: "Notes" }).fill("The first draft is inside.");
        await shot("a reminder written in Calendar");
        await button(page, "Save event").click();
        await page.waitForTimeout(2500);
        await scroll(page, "Calendar timeline", 1200);
        await page.waitForTimeout(500);
        await shot("the 9:30 PM reminder below the evening's gym");
        await row(page, "Bring the blue notebook").click();
        await page.waitForTimeout(1000);
        await shot("the reminder by itself");
        await button(page, "Complete reminder occurrence").click();
        await page.waitForTimeout(1500);
        await shot("the reminder completed");
        await button(page, "Reopen reminder").click();
        await page.getByRole("dialog").waitFor();
        await shot("reopening asks first, without an alert");
        await capture.press("back");
        await shot("the review called off");
        await page.waitForTimeout(5000);
        await button(page, "Reopen reminder").click();
        await button(page, "Reopen").click();
        await page.waitForTimeout(3000);
        await shot("reopened without an alert");
      },
    },
    {
      id: "agent-card",
      title: "Approve what the agent changes in Calendar",
      stories: [
        'spec/app/calendar/agent.md, "Story: Approve what the agent changes"',
        'spec/app/calendar/agent.md, "Story: Know what the agent\'s change did"',
        'spec/app/calendar/agent.md, "Story: Read where a Calendar request stands"',
      ],
      world(world) {
        const renewal = ownGoogle("Lease renewal", at(150, 10), at(150, 11));
        world.calendar.events.push(renewal);
        world.calendar.approvals.push(googleChange("approval-1", renewal, { startAt: utc(at(60, 10)), endAt: utc(at(60, 11)) }));
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await page.getByRole("region", { name: "Calendar change" }).waitFor();
        await shot("a move of an event months ahead Alpha can't check: Decline only");
        await button(page, "Decline").click();
        await page.waitForTimeout(1500);
        await shot("declined, nothing changed");
        world.calendar.approvals.push(proposed("approval-2", "Coffee with Ana"));
        await away(capture, 800);
        await page.getByRole("region", { name: "Calendar change" }).getByRole("button", { name: "Approve" }).waitFor();
        await shot("a new event waiting for me");
        await button(page, "Approve").click();
        await page.waitForTimeout(3000);
        await shot("done, and seen in the calendar");
        world.calendar.approvals.push({ ...proposed("approval-3", "Lens check"), expiresAt: new Date(Date.now() - hour).toISOString() });
        await away(capture, 800);
        await shot("an expired request, said to be one Alpha can't check");
      },
    },
    {
      id: "agent-revised",
      title: "A card whose event Google changed, and one that lapsed",
      stories: ['spec/app/calendar/agent.md, "Story: Approve what the agent changes"', 'spec/app/calendar/agent.md, "Story: Read where a Calendar request stands"'],
      async run(capture) {
        const { shot, world } = capture;
        await calendarOpen(capture);
        const talk = ownGoogle("Gallery talk", at(0, 14), at(0, 15));
        world.calendar.events.push(talk);
        const change = googleChange("approval-talk", talk, { startAt: utc(at(0, 17)), endAt: utc(at(0, 18)) });
        await card(capture, change);
        await shot("the agent asks to move the gallery talk");
        touched(world, "Gallery talk", { location: "Room 2" });
        await away(capture);
        await shot("Google changed the talk: the card shown again, updated");
        change.state = "expired";
        await away(capture);
        await shot("the request lapsed: the card is gone");
      },
    },
    {
      id: "agent-outcomes",
      title: "What the agent's change did: every ending",
      stories: ['spec/app/calendar/agent.md, "Story: Know what the agent\'s change did"', 'spec/app/calendar/agent.md, "Story: Approve what the agent changes"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        const endings = [
          { id: "refused", answer: "invalidated", feed: true, label: "the agent didn't make the change" },
          { id: "doubt", answer: "lost", feed: true, label: "the approval went unanswered: Alpha can't tell, won't send again" },
          { id: "missing", answer: "succeeded", feed: true, label: "sent, but Calendar could not find the change" },
          { id: "unchecked", answer: "succeeded", feed: false, label: "sent, but Calendar couldn't check it yet" },
        ] as const;
        for (const [index, ending] of endings.entries()) {
          const request = proposed(`approval-${ending.id}`, `Planning block ${String(index + 1)}`, { timeZone: zone });
          await card(capture, request);
          await resolveWith(page, request, ending.answer);
          if (!ending.feed) await page.route("**/api/calendar/feed**", (route) => route.abort());
          await button(page, "Approve").click();
          await page.waitForTimeout(3500);
          await shot(ending.label);
          await page.unroute("**/api/approvals/*/resolve");
          await page.unroute("**/api/calendar/feed**");
        }
      },
    },
    {
      id: "agent-ask",
      requiresLauncher: "Sends a calendar request from the launcher conversation.",
      title: "The agent reads my calendar and asks in Ask Alpha",
      stories: [
        'spec/app/calendar/agent.md, "Story: Let the agent read my calendar"',
        'spec/app/calendar/agent.md, "Story: Approve what the agent changes"',
        'spec/app/calendar/agent.md, "Story: Know what the agent\'s change did"',
      ],
      world(world) {
        world.ask.nextReplyChunks = ["Today you have Deep work at 11, lunch with Priya at 1, the design review at 3 and the gym at 7:30."];
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await page.waitForTimeout(2000);
        await ask(page, "What's on my calendar today?");
        await page.getByText("Today you have Deep work").waitFor({ timeout: 60_000 });
        await shot("the agent read the day");
        world.ask.nextReplyChunks = ["I've proposed camera setup for 9:00 tomorrow. It's waiting for your approval."];
        world.ask.nextActions = () => {
          world.calendar.approvals.push(proposed("approval-ask", "camera setup", { location: "", startAt: new Date(at(1, 9)).toISOString(), endAt: new Date(at(1, 9.5)).toISOString(), timeZone: "UTC" }));
          return [{ action: "CALENDAR", data: { subaction: "create_event", approvalRequestId: "approval-ask" } }];
        };
        await ask(page, "Put a 30 minute event called camera setup at 9 tomorrow.");
        await page.getByRole("region", { name: "Calendar change" }).waitFor({ timeout: 60_000 });
        await shot("the card under the reply that filed it");
        await button(page, "Approve").click();
        await page.getByText("Done, and seen in your calendar.").first().waitFor();
        await shot("approved in Ask Alpha");
        await calendarAfterReview(capture);
        await day(page, 1);
        await openEvent(page, "camera setup");
        if (world.calendar.events.filter((event) => event.title === "camera setup").length !== 1) {
          throw new Error("The approved event should appear exactly once");
        }
        await shot("the approved camera setup event in Calendar");
      },
    },
    {
      id: "assistant-open",
      requiresLauncher: "Asks the launcher conversation about the open event.",
      title: "Ask Alpha about the event I have open",
      stories: ['spec/app/calendar/index.md, "Story: Let the assistant act only on what I have open"'],
      world(world) {
        world.ask.nextReplyChunks = ["The design review is at 3 PM with Maya, Jordan, Sam and Lena."];
      },
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await openEvent(page, "Design review");
        await button(page, "Type").click();
        await page.getByRole("textbox", { name: "Message Alpha" }).waitFor();
        await shot("Ask Alpha over the open event");
        await ask(page, "Who is coming to this?");
        await page.getByText("The design review is at 3 PM").waitFor({ timeout: 60_000 });
        await shot("Alpha answered about the open event");
        await button(page, "Minimize chat").click();
        await button(page, "Back to calendar").click();
        await page.waitForTimeout(1000);
        capture.world.ask.nextReplyChunks = ["Today you have Deep work, lunch with Priya, the design review, the term sheet call and the gym."];
        await converse(page);
        await said(page, "what's on today?", "Today you have Deep work");
        await shot("asked over the plain day: the day is what Alpha is given");
        await button(page, "Minimize chat").click();
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Plan the offsite");
        capture.world.ask.nextReplyChunks = ["I can't see anything open right now."];
        if (await button(page, "Type").isVisible()) {
          await button(page, "Type").click();
          await ask(page, "what is this?");
          await page.getByText("I can't see anything open").waitFor({ timeout: 60_000 });
          await shot("asked with the form open: nothing of it is given");
        } else await shot("with the form open, Ask Alpha is not offered over it");
      },
    },
    {
      id: "link",
      title: "Link Google Calendar, see it synced, and pause it",
      viewport: wide,
      stories: [
        'spec/app/calendar/link.md, "Story: Link a Google calendar I can write to, and be told it is synced only when it is"',
        'spec/app/calendar/link.md, "Story: See whether my agent\'s Calendar reaches Google"',
        'spec/app/calendar/link.md, "Story: Disconnect Google from Calendar without leaving sync running"',
      ],
      world(world) {
        world.inbox.google = { email: "owner@alpha.test", connection: "google-owner", capabilities: ["google.basic_identity", "google.calendar.read"] };
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await calendarSettings(capture, 2000);
        await shot("Google Calendar: Finish setup");
        await button(page, "Link Google Calendar").click();
        await page.waitForTimeout(2500);
        await shot("read-only: allow changes to link it");
        world.inbox.google = { email: "owner@alpha.test", connection: "google-owner", capabilities: ["google.basic_identity", "google.calendar.read", "google.calendar.write"] };
        await button(page, "Back to Privacy").click();
        await button(page, "Calendar").click();
        await page.waitForTimeout(2500);
        await shot("Google Calendar: Connected");
        await button(page, "Check again").click();
        await page.waitForTimeout(3500);
        await shot("linked and synced");
        await button(page, "Pause sync").click();
        await page.waitForTimeout(2500);
        await shot("sync paused");
        const control = "**/api/calendar/sync-control";
        await page.route(control, async (route) => {
          await page.waitForTimeout(6000);
          return route.fallback();
        });
        await button(page, "Check again").click();
        await button(page, "Cancel").click();
        await shot("setup cancelled while it checks");
        await page.waitForTimeout(7000);
        await shot("setup stopped: nothing was linked");
        await page.unroute(control);
      },
    },
    {
      id: "link-unchecked",
      title: "Google Calendar couldn't be checked",
      viewport: wide,
      stories: ['spec/app/calendar/link.md, "Story: See whether my agent\'s Calendar reaches Google"'],
      phone: (world) => {
        world.mailLease.held = false;
      },
      async run(capture) {
        const { shot } = capture;
        await calendarOpen(capture);
        await calendarSettings(capture, 3000);
        await shot("Google Calendar: Couldn't check");
      },
    },
    {
      id: "agent-phone-actions",
      requiresLauncher: "Uses the launcher conversation and inspects pending actions in Settings.",
      title: "The agent proposes adding to and reading my phone's calendar, as eliza's agent proposes it: no card comes",
      stories: [
        'spec/app/calendar/actions.md, "Story: Let the agent change my phone\'s calendar only through my reviews"',
        'spec/app/calendar/sharing.md, "Story: Offer the agent only the Calendar actions this phone runs"',
      ],
      phone: phoneCalendar,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const fields = { title: "Haircut", description: "", location: "", start: utc(at(1, 9)), end: utc(at(1, 10)), timeZone: zone };
        await calendarOpen(capture);
        await converse(page);
        await asksFor(capture, "add a haircut tomorrow at 9 am to my phone's calendar", "Review the new event “Haircut” on your phone before it is saved.", "calendar-create", { type: "calendar_create_local", fields });
        await shot("a new event: the reply says to review it, and no card comes");
        await button(page, "Minimize chat").click();
        await away(capture);
        await day(page, 1);
        await scroll(page, "Calendar timeline", -3000);
        await page.waitForTimeout(500);
        await shot("tomorrow: no haircut, and no card in Calendar either");
        await converse(page);
        await asksFor(capture, "what's my next event on this phone?", "Review sharing your next event on your phone.", "calendar-next", { type: "calendar_read_next" });
        await shot("the next event: the reply says to review sharing it, and no card comes");
        await asksFor(capture, "delete the piano lesson from my phone", "Choose “piano lesson” in Calendar on your phone to review deleting it. Nothing has been deleted yet.", "calendar-delete", { type: "calendar_named", action: "delete", name: "piano lesson" });
        await shot("a deletion with no event open: the reply says to choose it, and no card comes");
        await onPhone((world) => { world.calendar.granted = false; world.calendar.denies = true; });
        await asksFor(capture, "add a swim tomorrow at 7 am", "Review the new event “swim” on your phone before it is saved.", "calendar-create-denied", { type: "calendar_create_local", fields: { ...fields, title: "swim", start: utc(at(1, 7)), end: utc(at(1, 8)) } });
        await shot("with Android's access withdrawn: the same reply, and no card comes");
        await activity(capture);
        await shot("Settings lists every one of them waiting, each only to decline");
        await page.getByRole("button", { name: /^Decline/ }).filter({ visible: true }).first().click();
        await page.waitForTimeout(2500);
        await shot("one declined there");
      },
    },
    {
      id: "agent-named",
      requiresLauncher: "Asks the launcher conversation to share and delete a named phone event.",
      title: "The agent proposes sharing an event I named, and deletes one only after I said yes",
      stories: [
        'spec/app/calendar/sharing.md, "Story: Be told plainly what the agent was shown of an event I named"',
        'spec/app/calendar/sharing.md, "Story: Delete only after I said yes"',
        'spec/app/calendar/actions.md, "Story: Let the agent change my phone\'s calendar only through my reviews"',
      ],
      phone: twoPhoneEvents,
      async run(capture) {
        const { page, shot, world } = capture;
        const shares = (name: string) => `Choose “${name}” in Calendar on your phone and share it to prepare the change. Nothing has changed yet.`;
        await calendarOpen(capture);
        await converse(page);
        await asksFor(capture, "move the piano lesson to 6 pm", shares("piano lesson"), "named-closed", { type: "calendar_named", action: "read", name: "piano lesson" });
        await shot("nothing open: the reply says to choose and share it, and no card comes");
        await button(page, "Minimize chat").click();
        await scroll(page, "Calendar timeline", 900);
        await openEvent(page, "Piano lesson");
        await page.waitForTimeout(1500);
        await converse(page);
        await asksFor(capture, "move the dentist on my phone to 11 am", shares("dentist"), "named-other", { type: "calendar_named", action: "read", name: "dentist" });
        await shot("another event open: the same reply, and no card comes");
        await asksFor(capture, "move the piano lesson to 6 pm", shares("piano lesson"), "named-open", { type: "calendar_named", action: "read", name: "piano lesson" });
        await shot("the open event named: the same reply, and no card comes");
        await button(page, "Minimize chat").click();
        await button(page, "Back to calendar").click();
        await converse(page);
        const closest = `Nothing was deleted. Your request didn't name one exact event; the closest match is “Gym”, ${new Intl.DateTimeFormat("en-US", { timeZone: zone, weekday: "long", month: "long", day: "numeric", hour: "numeric", minute: "2-digit" }).format(at(0, 19.5))}. Should I delete it?`;
        const asksFirst = async (words: string) => {
          says(world, closest);
          await said(page, words, closest);
          await page.waitForTimeout(3000);
        };
        await asksFirst("clear my last thing tonight");
        says(world, "Nothing was deleted. You turned down deleting “Gym”, so it stays on your calendar.");
        await said(page, "no, keep it", "You turned down deleting");
        await shot("of the agent's own calendar: asked first, and I said no");
        await asksFirst("actually, clear my last thing tonight");
        says(world, "The event was deleted.");
        world.calendar.events = world.calendar.events.filter((event) => event.title !== "Gym");
        await said(page, "yes", "The event was deleted.");
        await page.waitForTimeout(1500);
        await shot("asked again, and I said yes: deleted");
        await button(page, "Minimize chat").click();
        await page.waitForTimeout(1500);
        await scroll(page, "Calendar timeline", 900);
        await page.waitForTimeout(500);
        await shot("Calendar right after: whether the deleted event is gone");
        await away(capture);
        await scroll(page, "Calendar timeline", 900);
        await page.waitForTimeout(500);
        await shot("Calendar read again: the deleted event gone");
      },
    },
    {
      id: "agent-range",
      requiresLauncher: "Approves sharing the requested calendar range in Workflows.",
      title: "A reviewed workflow step reads my phone's calendars for a range",
      stories: [
        'spec/app/calendar/sharing.md, "Story: Let a reviewed step read my phone\'s calendars for the range I approved"',
        'spec/app/calendar/index.md, "Story: Let Calendar read my phone\'s calendar"',
      ],
      world: deviceNoteWorld,
      phone: deviceNoticesPhone,
      run: (capture) => rangeStep(capture, { maximumEvents: 5, card: "a range read, waiting for my review", ended: "approved: the whole range shared", seedPhone: true }),
    },
    {
      id: "agent-range-more",
      requiresLauncher: "Reviews an over-limit calendar range request in Workflows.",
      title: "A reviewed workflow step whose range holds more than it may read",
      stories: [
        'spec/app/calendar/sharing.md, "Story: Let a reviewed step read my phone\'s calendars for the range I approved"',
      ],
      world: deviceNoteWorld,
      phone: deviceNoticesPhone,
      run: (capture) => rangeStep(capture, { maximumEvents: 1, card: "a read of one event at most", ended: "more events than the step allows: nothing shared", seedPhone: true }),
    },
    {
      id: "agent-range-denied",
      requiresLauncher: "Reviews a calendar read denied by Android in Workflows.",
      title: "A reviewed workflow step whose range Android does not let Alpha read (CalendarPlugin.java readWorkflowRange)",
      stories: [
        'spec/app/calendar/sharing.md, "Story: Let a reviewed step read my phone\'s calendars for the range I approved"',
        'spec/app/calendar/index.md, "Story: Let Calendar read my phone\'s calendar"',
      ],
      world: deviceNoteWorld,
      phone: deviceNoticesPhone,
      async run(capture) {
        await capture.onPhone(() => {
          const native = (globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> } }).Capacitor;
          const ask = native.nativePromise.bind(native);
          native.nativePromise = (name, method, options) => (name === "ElizaCalendar" && method === "readWorkflowRange" ? Promise.resolve({ status: "permission-required" }) : ask(name, method, options));
        });
        await rangeStep(capture, { maximumEvents: 5, card: "a range read, Android's access not given", ended: "Android refused access: nothing read" });
      },
    },
    {
      id: "owners",
      title: "Another owner signs in: my events go, and what I had open closes",
      stories: ['spec/app/calendar/index.md, "Story: See only my own account\'s calendar"'],
      phone: morningPhone,
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await openEvent(page, "Design review");
        await shot("the first owner's event open");
        let firstBack = await samSignsIn(capture);
        await away(capture);
        await shot("Sam signed in: the event closed, only Sam's events and the phone's school run");
        await firstBack();
        await away(capture);
        await shot("the first owner back: their own events, nothing left open");
        const release = await hold(page, feed, "GET");
        await away(capture);
        firstBack = await samSignsIn(capture);
        await page.unroute(feed);
        await away(capture);
        await shot("Sam signed in while the first owner's read was still out");
        await release();
        await page.waitForTimeout(2500);
        await shot("the first owner's late answer came: refused, still only Sam's events");
        await firstBack();
        await away(capture);
        await openNewReminder(page, "Bring the blue notebook", "23:45");
        await shot("a reminder open");
        firstBack = await samSignsIn(capture);
        await away(capture);
        await shot("Sam signed in: the reminder closed");
        await firstBack();
      },
    },
    {
      id: "owners-wide",
      title: "Each owner's hidden calendars, and the Calendars sheet, for another owner",
      viewport: wide,
      stories: ['spec/app/calendar/index.md, "Story: See only my own account\'s calendar"'],
      phone: morningPhone,
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await calendarsSheet(page);
        await page.getByRole("dialog", { name: "Calendars" }).getByRole("switch").first().click();
        await shot("the first owner hides the agent's calendar, the sheet open");
        const firstBack = await samSignsIn(capture);
        await away(capture);
        await shot("Sam signed in: the sheet closed, nothing of Sam's hidden");
        await calendarsSheet(page);
        await shot("Sam's Calendars sheet: every calendar shown");
        await firstBack();
        await away(capture);
        await shot("the first owner back: the agent's calendar hidden again");
        await calendarsSheet(page);
        await shot("the first owner's Calendars sheet keeps their choice");
      },
    },
    {
      id: "assistant-closed",
      requiresLauncher: "Checks what the launcher conversation can see after Calendar closes.",
      title: "Ask Alpha is given nothing I closed, sent away, or another owner's",
      stories: ['spec/app/calendar/index.md, "Story: Let the assistant act only on what I have open"'],
      phone: phoneCalendar,
      async run(capture) {
        const { page, shot } = capture;
        await saysWhatItIsGiven(capture);
        await calendarOpen(capture);
        await openEvent(page, "Design review");
        await askOver(page, "over the open event");
        await shot("the open event given");
        await minimizeChat(page);
        await button(page, "Back to calendar").click();
        await page.waitForTimeout(1500);
        await askOver(page, "after closing it");
        await shot("the closed event no longer given, only the day");
        await minimizeChat(page);
        await openEvent(page, "Lunch · Priya");
        await button(page, /^Open .* in Maps$/).click();
        await page.waitForTimeout(3000);
        await askOver(page, "with its place in Maps");
        await shot("the event away in Maps not given");
        await minimizeChat(page);
        const release = await hold(page, feed, "GET");
        await capture.press("back");
        await page.waitForTimeout(2000);
        await shot("back from Maps, the event being read again");
        await askOver(page, "while it is read again");
        await shot("the event being read again not given");
        await minimizeChat(page);
        await release();
        await page.waitForTimeout(2500);
        await askOver(page, "once it was found");
        await shot("the event found again is given again");
        await minimizeChat(page);
        await capture.press("back");
        await page.waitForTimeout(800);
        if (await button(page, "Back to calendar").isVisible()) await button(page, "Back to calendar").click();
        await page.unroute(feed);
        if (!(await button(page, /^Choose date/).isVisible())) await calendarOpen(capture);
        await page.waitForTimeout(1000);
        await scroll(page, "Calendar timeline", 900);
        await openEvent(page, "Piano lesson");
        await page.waitForTimeout(1500);
        await askOver(page, "over the phone's event");
        await shot("the phone's event given at the revision the phone named");
        await minimizeChat(page);
        await button(page, "Open in Android Calendar").click();
        await page.waitForTimeout(1500);
        await askOver(page, "with it in Android Calendar");
        await shot("the event away in Android Calendar not given");
        await minimizeChat(page);
      },
    },
    {
      id: "assistant-covered",
      requiresLauncher: "Checks what the launcher conversation can see over Calendar forms.",
      title: "What Ask Alpha is given over a form, the month, a changed event and another owner",
      stories: ['spec/app/calendar/index.md, "Story: Let the assistant act only on what I have open"'],
      phone: phoneCalendar,
      async run(capture) {
        const { page, shot, world } = capture;
        await saysWhatItIsGiven(capture);
        await calendarOpen(capture);
        await newEvent(page);
        await page.waitForTimeout(1500);
        await askOver(page, "over a new event's form");
        await shot("a new event's form gives the phone's own calendar");
        await minimizeChat(page);
        await capture.press("back");
        await page.waitForTimeout(1000);
        await month(page);
        if (await button(page, "Open conversation").isVisible()) {
          await askOver(page, "over the month dialog");
          await shot("over the month dialog no day is given");
          await minimizeChat(page);
        } else await shot("over the month dialog Ask Alpha is not offered");
        await button(page, "Close month").click();
        await openNewReminder(page, "Bring the blue notebook", "23:45");
        await askOver(page, "over a reminder");
        await shot("over a reminder neither it nor the day is given");
        await minimizeChat(page);
        await button(page, "Back to calendar").click();
        await page.waitForTimeout(800);
        await scroll(page, "Calendar timeline", -3000);
        await openEvent(page, "Design review");
        touched(world, "Design review", { location: "Room 4" });
        await askOver(page, "before the change is read");
        await shot("the open event given at the version shown");
        world.ask.nextActions = () => {
          world.calendar.approvals.push(proposed("approval-read", "Coffee with Ana", { timeZone: zone }));
          return [{ action: "CALENDAR", data: { subaction: "create_event", approvalRequestId: "approval-read" } }];
        };
        await askOver(page, "add a coffee with Ana");
        world.ask.nextActions = () => [];
        await page.getByRole("button", { name: "Approve", exact: true }).last().click();
        await page.waitForTimeout(3500);
        await minimizeChat(page);
        await shot("the event still open, read again and shown changed");
        await askOver(page, "after a read showed it changed");
        await shot("over the event a read showed changed: what is given");
        await minimizeChat(page);
        const firstBack = await samSignsIn(capture);
        await away(capture);
        await askOver(page, "as another owner");
        await shot("another owner signed in: the first owner's event retired");
        await minimizeChat(page);
        await firstBack();
      },
    },
    {
      id: "assistant-busy",
      requiresLauncher: "Checks launcher conversation context during an unfinished calendar read or change.",
      title: "What Ask Alpha is given over a change's form, a day that could not be read, and a write under way",
      stories: ['spec/app/calendar/index.md, "Story: Let the assistant act only on what I have open"'],
      async run(capture) {
        const { page, shot } = capture;
        await saysWhatItIsGiven(capture);
        await calendarOpen(capture);
        await edit(page, "Design review");
        await askOver(page, "over the event's own form");
        await shot("the form over the open event: the event is not given");
        await minimizeChat(page);
        await capture.press("back");
        await page.waitForTimeout(800);
        await button(page, "Back to calendar").click();
        const read = await unread(page);
        await away(capture);
        await askOver(page, "over a day it could not read");
        await shot("a day that could not be read is not given");
        await minimizeChat(page);
        await read();
        await away(capture);
        await deleted(page, "Deep work");
        const release = await hold(page, oneEvent, "DELETE");
        await away(capture);
        await askOver(page, "while the deletion is sent");
        await shot("a write under way: the day is not given");
        await minimizeChat(page);
        await release();
      },
    },
    {
      id: "assistant-wide",
      requiresLauncher: "Checks the launcher conversation alongside a wide Calendar view.",
      title: "What Ask Alpha is given over search, and beside the delete review and the Calendars sheet",
      viewport: wide,
      stories: ['spec/app/calendar/index.md, "Story: Let the assistant act only on what I have open"'],
      async run(capture) {
        const { page, shot } = capture;
        await saysWhatItIsGiven(capture);
        await calendarOpen(capture);
        await button(page, "Search events").click();
        await page.getByRole("searchbox", { name: "Search events" }).fill("lunch");
        await page.waitForTimeout(800);
        await askOver(page, "over search");
        await shot("over search no day is given");
        await button(page, "Minimize chat").click();
        await away(capture);
        await month(page);
        await button(page, "Calendars").click();
        await page.getByRole("dialog", { name: "Calendars" }).waitFor();
        await page.waitForTimeout(1000);
        await shot("the Calendars sheet: Ask Alpha cannot be reached over it");
        await capture.press("back");
        await openEvent(page, "Design review");
        await act(page, "Delete");
        await page.getByRole("alertdialog").waitFor();
        await page.waitForTimeout(600);
        await shot("the delete review: Ask Alpha cannot be reached over it");
      },
    },
    {
      id: "people",
      title: "Every reply in words, and a page only where it is safe to follow",
      stories: ['spec/app/calendar/presentation.md, "Story: See who comes, in Alpha\'s words"'],
      world(world) {
        const person = (displayName: string, responseStatus: string | null, more: Record<string, unknown> = {}) =>
          ({ email: `${displayName.toLowerCase()}@lumen.example`, displayName, responseStatus, self: false, organizer: false, optional: false, ...more });
        const google = { provider: "google", calendarId: "primary", organizer: { self: true } } as const;
        world.calendar.events = [
          agentEvent("Quarterly review", at(0, 8), at(0, 9), { ...google, htmlLink: "https://calendar.google.com/calendar/event?eid=quarterly", attendees: [
            person("Organizer", "accepted", { organizer: true }), person("Accepted", "accepted"), person("Tentative", "tentative"), person("Declined", "declined"),
            person("Delegated", "delegated"), person("Unanswered", "needsAction"), person("Imported", "needs-action"), person("Unknown", "x-checking"), person("Silent", null),
          ] }),
          agentEvent("Plain http page", at(0, 10), at(0, 11), { ...google, htmlLink: "http://calendar.example/event" }),
          agentEvent("Page with credentials", at(0, 12), at(0, 13), { ...google, htmlLink: "https://owner:secret@calendar.example/event" }),
        ];
      },
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await openEvent(page, "Quarterly review");
        await shot("each reply in words, and Google's page offered");
        await button(page, "Back to calendar").click();
        await openEvent(page, "Plain http page");
        await shot("a page that is not HTTPS is not offered");
        await button(page, "Back to calendar").click();
        await openEvent(page, "Page with credentials");
        await shot("a page with credentials is not offered");
      },
    },
    {
      id: "write-change",
      title: "Change an event: a refusal, the occurrences, a change that waits",
      stories: [
        'spec/app/calendar/editor.md, "Story: Write an event"',
        'spec/app/calendar/editor.md, "Story: Know what happened to a change in doubt"',
        'spec/app/calendar/writing.md, "Story: Be told what a write to the agent\'s calendar did"',
        'spec/app/calendar/writing.md, "Story: Know why Save is off"',
      ],
      world: (world) => { world.calendar.events.push(ownGoogle("Gallery talk", at(0, 14), at(0, 15), { location: "Minnesota Street Project" })); },
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await edit(page, "Deep work");
        await page.getByRole("textbox", { name: "Title" }).fill("Deep work: onboarding");
        await answers(page, oneEvent, "PATCH", { code: "CALENDAR_TARGET_CHANGED" }, 409);
        await save(page);
        await shot("the agent refused: the event moved on, mine or the saved one");
        await page.unroute(oneEvent);
        await button(page, "Keep my changes").click();
        await page.waitForTimeout(800);
        await shot("my changes kept, to save again");
        await save(page);
        await shot("saved again and read back: the event renamed");
        await edit(page, "Gallery talk");
        await page.getByRole("textbox", { name: "Title" }).fill("Gallery talk with Priya");
        await googleFiles(capture);
        await save(page);
        await page.waitForTimeout(1500);
        await shot("the form closed onto the event, unchanged: nothing there says the change waits");
        await button(page, "Back to calendar").click();
        await page.waitForTimeout(1000);
        await shot("the change waits for my approval, on the agent's card");
        await page.unroute(oneEvent);
        await button(page, "Decline").click();
        await page.waitForTimeout(1500);
        await pick(page, 2);
        await edit(page, "Standup");
        await page.getByRole("textbox", { name: "Title" }).fill("Standup, shorter");
        await scroll(page, "Event details", -3000);
        await shot("no occurrences chosen: Save is off, and nothing says why");
        await button(page, "All events").click();
        await page.waitForTimeout(800);
        await shot("every event chosen: Save is on");
        await button(page, "This event").click();
        await save(page);
        await shot("one occurrence saved");
      },
    },
    {
      id: "scanned",
      requiresLauncher: "Starts in the Files scanner and reviews the suggested event in Calendar.",
      title: "A scan opens a new event already filled in",
      stories: ['spec/app/calendar/editor.md, "Story: Write an event"'],
      async run(capture) {
        const { page, shot } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        const press = async (name: string) => scanner.getByRole("button", { name, exact: true }).last().click();
        const scan = async (resume: boolean) => {
          await capture.press("home");
          await capture.open("Files");
          await button(page, "Files tools").click();
          await page.getByRole("menuitem", { name: "Scan document", exact: true }).first().click();
          if (resume) await scanner.getByRole("button", { name: "Resume draft" }).first().click();
          else {
            await page.locator('input[aria-label="Add page"]').setInputFiles(await poster(page, ["Dinner with Sam", "December 4, 2027", "7:00 PM to 9:00 PM", "Location: Nopa"]));
            await scanner.getByRole("button", { name: "Read text on page 1", exact: true }).click();
          }
          await scanner.getByRole("button", { name: "Suggest event" }).last().waitFor({ timeout: 70_000 });
          await press("Suggest event");
          await scanner.getByRole("button", { name: "Review in Calendar" }).waitFor({ timeout: 20_000 });
          await press("Review in Calendar");
          await button(page, /^Choose date/).or(button(page, "Save event")).first().waitFor();
        };
        await scan(false);
        await page.waitForTimeout(4000);
        await shot("Calendar's first opening since Alpha started: the scanned event is not in it");
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("A draft of my own");
        await capture.press("back");
        await page.waitForTimeout(800);
        await scan(true);
        await page.waitForTimeout(400);
        await shot("with a draft already kept, Calendar did not take the scan, and says so");
        await page.waitForTimeout(4000);
        await button(page, "Discard event draft").click();
        await button(page, "Discard it").click();
        await scan(true);
        await page.getByRole("textbox", { name: "Title" }).waitFor();
        await page.waitForTimeout(800);
        await shot("the scanned event in its form, nothing saved yet");
        await save(page);
        await shot("saved by me, and read back");
      },
    },
    {
      id: "write-reminder",
      title: "Change a reminder in Calendar, and move a completed one",
      stories: ['spec/app/calendar/editor.md, "Story: Write an event"', 'spec/app/calendar/index.md, "Story: See reminders among my events"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await startReminder(page, "Bring the blue notebook", "20:15");
        await save(page);
        const open = async () => {
          await scroll(page, "Calendar timeline", 1200);
          await page.waitForTimeout(500);
          await page.locator('[data-alpha-subview="calendar-list"]').getByRole("button", { name: /^Bring the blue notebook/ }).first().click();
          await page.waitForTimeout(1000);
        };
        await open();
        await act(page, "Edit event");
        await page.getByRole("textbox", { name: "Title" }).waitFor();
        await page.waitForTimeout(800);
        await expectCalendarStatus(page, "calendar-reminder-draft");
        await shot("the reminder's own form");
        await page.getByRole("textbox", { name: "Title" }).fill("Bring the blue notebook and pen");
        await save(page);
        await shot("the reminder saved with its new title");
        if (!(await button(page, "Complete reminder occurrence").isVisible())) await open();
        await button(page, "Complete reminder occurrence").click();
        await page.waitForTimeout(8000);
        await act(page, "Edit event");
        await page.getByLabel("Reminder time").waitFor();
        await page.getByLabel("Calendar date").fill(dateField(-1));
        await page.getByLabel("Reminder time").fill("12:00");
        await button(page, "Save event").click();
        await page.getByText("Time passed", { exact: true }).waitFor();
        await expectCalendarStatus(page, "calendar-reminder-draft");
        await shot("moved to a time already past: Time passed, nothing sent");
        await page.waitForTimeout(6000);
        await button(page, "Weekdays").click();
        await page.getByLabel("Calendar date").fill(dateField(Array.from({ length: 7 }, (_, index) => index + 1).find((off) => midnight(off).getDay() === 6) ?? 1));
        await button(page, "Save event").click();
        await page.getByText("Pick a weekday", { exact: true }).waitFor();
        await expectCalendarStatus(page, "calendar-reminder-draft");
        await shot("weekdays on a Saturday: Pick a weekday, nothing sent");
        await page.waitForTimeout(6000);
        await button(page, "Once").click();
        await page.getByLabel("Calendar date").fill(dateField(1));
        await page.getByLabel("Reminder time").fill("22:45");
        await button(page, "Save event").click();
        await page.getByRole("dialog").getByText("Reschedule?").waitFor();
        await expectCalendarStatus(page, null);
        await shot("moving a completed reminder asks to reschedule it");
        await page.getByRole("dialog").getByRole("button", { name: "Cancel" }).click();
        await page.waitForTimeout(1000);
        await expectCalendarStatus(page, "calendar-reminder-draft");
        await shot("called off: the draft stays as I wrote it");
        await button(page, "Save event").click();
        await page.getByRole("dialog").getByRole("button", { name: "Reschedule" }).click();
        await page.waitForTimeout(2500);
        await shot("rescheduled and open again at its new time");
      },
    },
    {
      id: "change-read",
      title: "A change in doubt, and the read that says what happened",
      stories: ['spec/app/calendar/editor.md, "Story: Know what happened to a change in doubt"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const unanswered = async (title: string, renamed: string) => {
          await edit(page, title);
          await page.getByRole("textbox", { name: "Title" }).fill(renamed);
          await page.route(oneEvent, (route) => (route.request().method() === "PATCH" ? route.abort() : route.fallback()));
          const read = await unread(page);
          await save(page);
          await scroll(page, "Event details", -3000);
          await page.waitForTimeout(1500);
          return async () => {
            await read();
            await page.unroute(oneEvent);
          };
        };
        await calendarOpen(capture);
        let answered = await unanswered("Deep work", "Deep work: onboarding");
        await shot("the change went unanswered and cannot be read back: what the form says");
        await answered();
        await away(capture);
        await scroll(page, "Event details", -3000);
        await shot("a read found the event unchanged: my edits still to save");
        await save(page);
        await shot("saved once, now");
        answered = await unanswered("Lunch · Priya", "Lunch, earlier");
        touched(world, "Lunch · Priya", { title: "Lunch · Priya and Sam" });
        await answered();
        await away(capture);
        await scroll(page, "Event details", -3000);
        await shot("a read found it moved on: mine or the saved one, and why Save is off");
        await button(page, "Use the saved event").click();
        await page.waitForTimeout(1200);
        await shot("the saved event taken");
        await leaveForm(capture);
        answered = await unanswered("Design review", "Design review, last one");
        world.calendar.events = world.calendar.events.filter((event) => event.title !== "Design review");
        await answered();
        await away(capture);
        await shot("a read found the event gone: the form closed");
        await row(page, "Deep work: onboarding").click({ timeout: 5000 }).catch(() => undefined);
        await page.waitForTimeout(1500);
        await shot("a tap on another event after that: whether it opens");
      },
    },
    {
      id: "change-unconfirmed",
      title: "A change the phone could not confirm, across a restart",
      stories: ['spec/app/calendar/editor.md, "Story: Know what happened to a change in doubt"', 'spec/app/calendar/editor.md, "Story: Keep my draft through a restart"'],
      phone: morningPhone,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await limitPhoneCalendar(capture);
        await calendarOpen(capture);
        await onPhone((world) => { world.calendar.lost = true; });
        await edit(page, "School run");
        await page.getByRole("textbox", { name: "Title" }).fill("School run, both of them");
        await save(page);
        await expectCalendarStatus(page, "calendar-event-changed");
        await shot("the phone could not confirm the change, and its read shows the event moved on");
        await restart(capture);
        await shot("restarted: the change is in doubt");
        await openEvent(page, "School run");
        await page.getByText("Unconfirmed", { exact: true }).waitFor();
        await shot("the event says Unconfirmed until a whole read");
        if (await button(page, "Event actions").isVisible()) throw new Error("Calendar offered another edit or delete over the held draft");
        await button(page, "Back to calendar").click();
        await resumeDraft(page, "School run, both of them");
        const title = page.getByRole("textbox", { name: "Title", exact: true });
        await button(page, "Keep my changes").waitFor();
        const conflict = page.getByRole("status").getByText("Event changed", { exact: true });
        if (await conflict.count() !== 1) throw new Error("Calendar must announce the event conflict once");
        if (!await conflict.evaluate((node) => node.clientWidth > 0 && node.scrollWidth <= node.clientWidth)) {
          throw new Error("Calendar's conflict notice overlaps its choices");
        }
        const timeFields = ["Start time", "End time"].map((name) => page.getByLabel(name, { exact: true }));
        for (const field of [title, ...timeFields]) {
          if (await field.isEnabled()) throw new Error("Calendar allowed editing before the conflict was resolved");
        }
        await expectCalendarStatus(page, "calendar-event-changed");
        await shot("the event changed, choose before editing");
        await button(page, "Keep my changes").click();
        await title.fill("School run, the twins");
        for (const field of timeFields) {
          if (!await field.isEnabled()) throw new Error("Calendar kept times disabled after resolving the conflict");
        }
        if (await button(page, "Save event").isEnabled()) throw new Error("Calendar offered to repeat an unconfirmed update");
        await shot("while in doubt an edit of it cannot be saved");
        await discardDraft(capture);
        await openEvent(page, "Deep work");
        await button(page, "Event actions").click();
        await shot("another event can still be changed and deleted");
        await closeEventMenu(page);
        await onPhone((world) => { world.calendar.truncated = false; });
        await button(page, "Back to calendar").click();
        await away(capture);
        await openEvent(page, "School run");
        await page.getByText("Unconfirmed", { exact: true }).waitFor({ state: "hidden" });
        await button(page, "Event actions").click();
        await page.getByRole("menuitem", { name: "Delete", exact: true }).waitFor();
        await shot("a whole read released the doubt");
      },
    },
    {
      id: "form-follows",
      title: "A form with no edits, when its event changes under it",
      stories: ['spec/app/calendar/editor.md, "Story: Know what happened to a change in doubt"'],
      world: (world) => { world.calendar.events.push(ownGoogle("Gallery talk", at(0, 14), at(0, 15))); },
      async run(capture) {
        const { page, shot, world } = capture;
        const task = standalone(page, "Calendar");
        if (task) {
          await page.clock.install({ time: at(0, 24) - 100_000 });
          await restart(capture);
        } else await calendarOpen(capture);
        await edit(page, "Gallery talk");
        await shot("the form as the event was, nothing edited");
        if (task) {
          touched(world, "Gallery talk", { title: "Gallery talk with Lena" });
          await page.clock.fastForward("02:00");
        } else {
          const talk = world.calendar.events.find((event) => event.title === "Gallery talk");
          world.ask.nextReplyChunks = ["I've asked for your approval before changing that calendar."];
          world.ask.nextActions = () => {
            if (talk) world.calendar.approvals.push(googleChange("approval-rename", talk, { title: "Gallery talk with Lena" }));
            return [{ action: "CALENDAR", data: { subaction: "update_event", approvalRequestId: "approval-rename" } }];
          };
          await page.route("**/api/approvals/*/resolve", (route) => {
            if (talk) talk.updatedAt = utc(Date.parse(talk.updatedAt) + 60_000);
            return route.fallback();
          });
          await converse(page);
          await said(page, "rename this to Gallery talk with Lena");
          await page.getByRole("button", { name: "Approve", exact: true }).last().click();
          await page.waitForTimeout(3500);
          await shot("approved in the chat over the form");
          await button(page, "Minimize chat").click();
        }
        await page.waitForTimeout(1500);
        await page.getByRole("textbox", { name: "Title", exact: true }).and(page.locator('[value="Gallery talk with Lena"]')).waitFor();
        await shot("the untouched form follows the event's new title");
        await capture.press("back");
        await page.waitForTimeout(1000);
        await shot("the event itself, renamed");
      },
    },
    {
      id: "restart-writing",
      title: "A restart while an event is being saved",
      stories: ['spec/app/calendar/editor.md, "Story: Keep my draft through a restart"', 'spec/app/calendar/editor.md, "Story: Never create an event twice"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Dinner with Sam");
        const release = await hold(page, "**/api/calendar/events", "POST");
        await save(page);
        await scroll(page, "Event details", -3000);
        await shot("the save on its way");
        await restart(capture);
        await shot("Alpha started again before the answer came");
        await resumeDraft(page, "Dinner with Sam");
        await page.getByText("Last event unconfirmed").waitFor();
        if (await button(page, "Save event").isEnabled()) throw new Error("Calendar offered to repeat an unconfirmed creation");
        await shot("the restored draft cannot be saved again until the last event is resolved");
        await page.waitForTimeout(600);
        await scroll(page, "Event details", -3000);
        await shot("Save stays off beside an event in doubt");
        if (await button(page, "Stop checking").isVisible()) {
          await button(page, "Stop checking").click();
          await page.waitForTimeout(1000);
          await shot("the doubt let go: Save is on");
        }
        await release().catch(() => undefined);
      },
    },
    {
      id: "draft-more",
      title: "Discard a kept draft, close a blank form, and resume an edit",
      stories: ['spec/app/calendar/editor.md, "Story: Keep my draft through a restart"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await capture.press("back");
        await page.waitForTimeout(1000);
        await shot("a form closed with nothing typed leaves no draft");
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Dinner with Sam");
        await capture.press("back");
        await page.waitForTimeout(1000);
        await button(page, "Resume event draft").click();
        await page.waitForTimeout(1000);
        await shot("the draft resumed as I typed it");
        await capture.press("back");
        await page.waitForTimeout(800);
        await button(page, "Discard event draft").click();
        await button(page, "Discard it").click();
        await page.waitForTimeout(1000);
        await shot("the draft discarded");
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Dinner with Ana");
        await page.waitForTimeout(600);
        await behind(page, true);
        await page.waitForTimeout(800);
        await behind(page, false);
        await page.waitForTimeout(1500);
        await shot("Alpha behind another app: the form closed, its draft offered back");
        await button(page, "Discard event draft").click();
        await button(page, "Discard it").waitFor();
        await away(capture);
        await shot("left with the discard still asking: it closed, the draft still offered");
        await button(page, "Discard event draft").click();
        await button(page, "Discard it").click();
        await page.waitForTimeout(800);
        await edit(page, "Deep work");
        await page.getByRole("textbox", { name: "Title" }).fill("Deep work: onboarding");
        await away(capture, 800);
        if (await button(page, "Back to calendar").isVisible()) await button(page, "Back to calendar").click();
        await page.waitForTimeout(1000);
        await shot("an event change set aside on leaving, offered back");
        await restart(capture);
        await shot("after a restart the event change is not offered back");
      },
    },
    {
      id: "draft-copy",
      title: "Another copy of my draft replaced it",
      stories: ['spec/app/calendar/editor.md, "Story: Keep my draft through a restart"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.context().addInitScript(() => { Reflect.deleteProperty(Navigator.prototype, "locks"); });
        const otherTitle = "Dinner, from the other copy";
        const elsewhere = async (mine: string) => {
          const other = await page.context().newPage();
          try {
            await other.goto(page.url(), { waitUntil: "domcontentloaded", timeout: 120_000 });
            const home = other.locator("[data-alpha-home-layer]:not([inert])");
            const days = button(other, /^Choose date/);
            for (let step = 0; step < 240 && !(await home.first().isVisible()) && !(await days.isVisible()); step += 1) {
              const skip = other.getByRole("button", { name: "Skip", exact: true });
              if (await skip.isVisible()) await skip.click().catch(() => undefined);
              await other.waitForTimeout(250);
            }
            if (!(await button(other, /^Choose date/).isVisible())) await home.getByRole("button", { name: "Calendar", exact: true }).first().click();
            await button(other, /^Choose date/).waitFor();
            await resumeDraft(other, mine);
            await other.getByRole("textbox", { name: "Title", exact: true }).fill(otherTitle);
            await page.getByText("Draft changed elsewhere").waitFor();
          } finally {
            await other.close();
          }
        };
        await restart(capture);
        await newEvent(page);
        const title = page.getByRole("textbox", { name: "Title", exact: true });
        await title.fill("Dinner with Sam");
        await elsewhere("Dinner with Sam");
        await scroll(page, "Event details", -3000);
        await shot("another copy of this draft replaced it");
        const free = await storageFull(page, "alpha.calendar.form.");
        await button(page, "Keep mine").click();
        await button(page, "Retry").waitFor();
        await shot("mine chosen: the phone says it is not saved");
        await free();
        await button(page, "Retry").click();
        await button(page, "Retry").waitFor({ state: "hidden" });
        await shot("Retry kept it");
        await leaveForm(capture);
        await resumeDraft(page, "Dinner with Sam");
        await shot("set aside and resumed: my draft was kept");
        await title.fill("Dinner with Sam and Ana");
        await elsewhere("Dinner with Sam and Ana");
        await button(page, "Use the other").click();
        await button(page, "Replace mine").waitFor();
        await shot("using the other asks first");
        await button(page, "Cancel").click();
        await button(page, "Replace mine").waitFor({ state: "hidden" });
        if (await title.inputValue() !== "Dinner with Sam and Ana") throw new Error("Cancel replaced my draft");
        await shot("called off: still to choose");
        await button(page, "Use the other").click();
        await button(page, "Replace mine").click();
        await page.getByText("Draft changed elsewhere").waitFor({ state: "hidden" });
        if (await title.inputValue() !== otherTitle) throw new Error("Replace mine lost the other draft");
        await shot("the other copy taken in place of mine");
      },
    },
    {
      id: "accounts-writing",
      title: "A draft of another account, while a write is under way",
      stories: ['spec/app/calendar/editor.md, "Story: Keep each account\'s draft with that account"', 'spec/app/calendar/writing.md, "Story: Know why Save is off"', 'spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("The first owner's plan");
        await capture.press("back");
        await page.waitForTimeout(800);
        await deleted(page, "Deep work");
        const firstBack = await samSignsIn(capture);
        const release = await hold(page, oneEvent, "DELETE");
        await away(capture);
        await page.getByText("Deleting…").waitFor();
        if (await button(page, "Resume event draft").isVisible() || await page.getByRole("textbox", { name: "Title", exact: true }).isVisible()) {
          throw new Error("Sam could inspect the previous owner's draft during a write");
        }
        await shot("the previous owner's draft is withheld while the write finishes");
        await release();
        await row(page, "Sam's studio visit").waitFor();
        if (await button(page, "Resume event draft").isVisible()) throw new Error("A draft leaked to Sam after the write");
        await shot("the write ended with Sam's own days");
        await firstBack();
        await away(capture);
        await resumeDraft(page, "The first owner's plan");
        await shot("only the original owner can restore the draft");
      },
    },
    {
      id: "edit-limits-more",
      title: "Events Alpha leaves to their own calendar's editor",
      stories: ['spec/app/calendar/writing.md, "Story: Change an event only where Alpha can do it exactly"'],
      world(world) {
        world.calendar.events = [
          ownGoogle("Nobody organizes", at(0, 11.5), at(0, 12.5), { organizer: null }),
          ownGoogle("Google invitation", at(0, 13), at(0, 14), { organizer: { self: false, displayName: "Maya Chen" }, attendees: [
            { email: "maya@lumen.example", displayName: "Maya Chen", responseStatus: "accepted", self: false, organizer: true, optional: false },
            { email: "owner@alpha.test", displayName: "You", responseStatus: "accepted", self: true, organizer: false, optional: false },
          ] }),
          ownGoogle("Weekly invitation", at(0, 14.5), at(0, 15.5), { organizer: { self: false, displayName: "Maya Chen" }, recurringEventId: "series-w", recurrence: ["RRULE:FREQ=WEEKLY"], attendees: [
            { email: "maya@lumen.example", displayName: "Maya Chen", responseStatus: "accepted", self: false, organizer: true, optional: false },
            { email: "owner@alpha.test", displayName: "You", responseStatus: "accepted", self: true, organizer: false, optional: false },
          ] }),
          ownGoogle("Team sync", at(0, 16), at(0, 17), { attendees: [{ email: null, displayName: "Guest without an email", responseStatus: "accepted", self: false, organizer: false, optional: false }] }),
        ];
        const back = changeDay("back");
        world.calendar.events.push(agentEvent("Night feeding", new Date(midnight(back)).setHours(1, 45, 0, 0), new Date(midnight(back)).setHours(1, 45, 0, 0) + 30 * 60_000));
      },
      phone: (world) => {
        const today = new Date();
        today.setHours(0, 0, 0, 0);
        world.calendar.granted = true;
        world.calendar.phoneEvents.push({ id: "p1", calendarId: "local", title: "Weekly piano", begin: today.getTime() + 18 * 3_600_000, end: today.getTime() + 19 * 3_600_000, allDay: false, recurring: true });
        world.calendar.phoneEvents.push({ id: "p2", calendarId: "local", title: "School holiday", begin: Date.UTC(today.getFullYear(), today.getMonth(), today.getDate()), end: Date.UTC(today.getFullYear(), today.getMonth(), today.getDate() + 1), allDay: true, recurring: false });
      },
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await openEvent(page, "Google invitation");
        await shot("an invitation of Google's: Alpha's own Going, Maybe and No, no word of Google Calendar");
        await button(page, "Back to calendar").click();
        await page.waitForTimeout(600);
        await openEvent(page, "Nobody organizes");
        await button(page, "Event actions").click();
        await shot("no known organizer: nothing to delete, only Edit");
        await closeEventMenu(page);
        await button(page, "Back to calendar").click();
        await scroll(page, "Calendar timeline", 900);
        await openEvent(page, "Weekly invitation");
        await shot("a repeating invitation: no Going or Maybe, only No");
        await button(page, "Back to calendar").click();
        await openEvent(page, "Weekly piano");
        await shot("a repeating event of the phone: edited in Android Calendar");
        await button(page, "Back to calendar").click();
        await page.getByRole("button", { name: "School holiday, All day" }).click();
        await button(page, "Back to calendar").waitFor();
        await shot("an all-day event of the phone: edited in Android Calendar");
        await button(page, "Back to calendar").click();
        await edit(page, "Team sync");
        await shot("a guest without an email: the form shows no guest to change");
        await button(page, "Add people").click();
        await page.getByRole("textbox", { name: "Name or email" }).fill("Maya Chen");
        await page.waitForTimeout(500);
        await shot("a new guest needs an email: No match");
        await page.getByRole("textbox", { name: "Name or email" }).fill("maya@lumen.example");
        await button(page, "Add maya@lumen.example").click();
        await page.waitForTimeout(500);
        await scroll(page, "Event details", -3000);
        await shot("a guest added to an event: Save is off");
        await scroll(page, "Event details", 3000);
        await page.waitForTimeout(500);
        await shot("with a guest it goes to Android Calendar");
        await discardDraft(capture);
        await page.waitForTimeout(800);
        await pick(page, changeDay("back"));
        await scroll(page, "Calendar timeline", -3000);
        await edit(page, "Night feeding");
        await shot("an event across the clocks going back keeps its time");
      },
    },
    {
      id: "save-loading",
      title: "Save waits for the phone's receipts",
      stories: ['spec/app/calendar/writing.md, "Story: Know why Save is off"'],
      phone: phoneCalendar,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Walk");
        await button(page, "This phone's calendar").click();
        await save(page);
        await onPhone((world) => { world.calendar.receiptsSilent = true; });
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Run");
        await page.waitForTimeout(600);
        await shot("Loading: the phone's receipts are being read");
      },
    },
    {
      id: "save-nowhere",
      title: "No calendar to take a new event",
      stories: ['spec/app/calendar/writing.md, "Story: Know why Save is off"'],
      device: "browser",
      world(world) {
        world.signedIn = false;
        world.inbox.google = undefined;
      },
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Call the plumber");
        await page.waitForTimeout(600);
        await shot("a browser without an account: Calendar unavailable, Save off");
      },
    },
    {
      id: "wall-time",
      title: "A time the clocks skip, and one they show twice",
      stories: ['spec/app/calendar/writing.md, "Story: Know why Save is off"', 'spec/app/calendar/writing.md, "Story: Set an event\'s time with controls that never produce an impossible range"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Flight home");
        await page.getByLabel("Calendar date").fill(dateField(changeDay("forward")));
        await page.getByLabel("Start time").fill("02:30");
        await page.waitForTimeout(600);
        await shot("a time the clocks skip is refused: choose another");
        await page.getByLabel("Start time").fill("04:00");
        await page.getByLabel("Calendar date").fill(dateField(changeDay("back")));
        await page.getByLabel("Start time").fill("01:30");
        await page.waitForTimeout(600);
        await shot("a time the clocks show twice is refused: choose another");
        await page.getByLabel("Start time").fill("05:00");
        await page.waitForTimeout(600);
        await shot("another time: Save is on");
      },
    },
    {
      id: "outcomes",
      title: "What a write to the agent's calendar did: created, answered, deleted",
      stories: ['spec/app/calendar/writing.md, "Story: Be told what a write to the agent\'s calendar did"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await newEvent(page);
        await page.getByRole("textbox", { name: "Title" }).fill("Coffee with Ana");
        const read = await unread(page);
        await save(page);
        await scroll(page, "Event details", -3000);
        await shot("created, but the read back failed: never called saved");
        await read();
        if (await button(page, "Stop checking").isVisible()) await button(page, "Stop checking").click();
        await button(page, "Check if events were saved").click();
        await page.waitForTimeout(2000);
        await scroll(page, "Event details", -3000);
        await shot("checked: the phone's receipts don't have it");
        await button(page, "Stop checking").click();
        await page.waitForTimeout(800);
        await shot("no longer checked: the draft still there");
        await capture.press("back");
        await button(page, "Discard event draft").click();
        await button(page, "Discard it").click();
        if (await button(page, "Retry").isVisible()) await button(page, "Retry").click();
        await page.waitForTimeout(2000);
        await edit(page, "Deep work");
        await page.getByRole("textbox", { name: "Title" }).fill("Deep work: onboarding");
        await answers(page, oneEvent, "PATCH", { event: {}, receipt: {} });
        await save(page);
        await scroll(page, "Event details", -3000);
        await shot("changed, but read back as it was: what the form says");
        await page.unroute(oneEvent);
        await capture.press("back");
        await page.waitForTimeout(800);
        if (await button(page, "Back to calendar").isVisible()) await button(page, "Back to calendar").click();
        if (await button(page, "Discard event draft").isVisible()) {
          await button(page, "Discard event draft").click();
          await button(page, "Discard it").click();
        }
        await pick(page, 3);
        await openEvent(page, "Northpoint partner dinner");
        await button(page, "Going").click();
        await page.waitForTimeout(2500);
        await shot("Going tapped, which the agent refuses for Google: what Alpha says");
        await button(page, "Back to calendar").click();
        await away(capture);
        await openEvent(page, "Northpoint partner dinner");
        await shot("read again: the invitation unanswered still");
        const unanswered = await unread(page);
        await button(page, "Going").click();
        await page.waitForTimeout(3000);
        await shot("Going tapped and refused where the day can't be read: Unconfirmed");
        await unanswered();
        await button(page, "Back to calendar").click();
        await button(page, "Today").click();
        await page.waitForTimeout(1500);
        await answers(page, oneEvent, "DELETE", { deleted: true, event: {}, receipt: {} });
        await deleted(page, "Lunch · Priya");
        await away(capture);
        if (await button(page, "Undo").isVisible()) await button(page, "Undo").click();
        await page.waitForTimeout(600);
        await shot("still there when read back: not deleted");
        await page.unroute(oneEvent);
        world.calendar.writes.length = 0;
      },
    },
    {
      id: "outcome-receipt",
      title: "A deletion the read back could not check",
      stories: ['spec/app/calendar/writing.md, "Story: Be told what a write to the agent\'s calendar did"', 'spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await deleted(page, "Deep work");
        const read = await unread(page);
        await away(capture);
        await shot("deleted by its receipt, though the day cannot be read");
        await read();
        await away(capture);
        await shot("the day read again: the event is gone");
      },
    },
    {
      id: "delete-sent",
      title: "When a deletion is sent: a newer one, leaving, and the window ending",
      stories: ['spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"'],
      async run(capture) {
        const { page, shot } = capture;
        await askDelete(capture, "Gym");
        await away(capture);
        await shot("left with the review open: closed, nothing sent");
        if (await button(page, "Back to calendar").isVisible()) await button(page, "Back to calendar").click();
        await deleted(page, "Gym");
        await page.waitForTimeout(1500);
        await deleted(page, "Lunch · Priya");
        await page.waitForTimeout(1000);
        await shot("a newer deletion sent the first, whose Undo still shows in place of the newest");
        const release = await hold(page, oneEvent, "DELETE");
        await away(capture);
        await shot("leaving sent it: Deleting, and whether an Undo still shows");
        if (await button(page, "Undo").isVisible()) {
          await button(page, "Undo").click();
          await page.waitForTimeout(1000);
          await shot("Undo of a deletion already sent takes nothing back");
        }
        await release();
        await page.waitForTimeout(3000);
        await shot("the deletion made, the event gone");
        const answer = await declineInvitation(capture);
        await shot("leaving sent the decline: Declining");
        await answer();
        await page.waitForTimeout(3000);
        if (await button(page, "Undo").isVisible()) await button(page, "Undo").click();
        await page.waitForTimeout(600);
        await openEvent(page, "Northpoint partner dinner");
        await shot("the agent refused the decline: the invitation shows again, unchanged");
      },
    },
    {
      id: "delete-window",
      title: "The Undo window ends",
      stories: ['spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await deleted(page, "Gym");
        await shot("the window open, Undo offered");
        await page.waitForTimeout(13_000);
        await shot("thirteen seconds later, the window over");
        await page.waitForTimeout(2000);
        if (await button(page, "Undo").isVisible()) {
          await button(page, "Undo").click();
          await page.waitForTimeout(800);
        }
        await scroll(page, "Calendar timeline", 900);
        await page.waitForTimeout(500);
        await shot("Undo of the deletion the window sent takes nothing back");
      },
    },
    {
      id: "delete-scaled",
      title: "A longer Undo window, as Android asks",
      stories: ['spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"'],
      phone: (world) => {
        world.settings.timeoutScalePercent = 400;
      },
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await deleted(page, "Deep work");
        await page.waitForTimeout(20_000);
        await shot("twenty seconds later the window is still open");
        await button(page, "Undo").click();
        await page.waitForTimeout(1500);
        await shot("Undo after twenty seconds shows the event again");
      },
    },
    {
      id: "delete-series",
      title: "Delete this and following, and a whole series",
      stories: ['spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"', 'spec/app/calendar/editor.md, "Story: Delete an event, or answer an invitation"'],
      async run(capture) {
        const { page, shot } = capture;
        const weekday = Array.from({ length: 7 }, (_, index) => index + 1).find((off) => ![0, 6].includes(midnight(off).getDay()) && ![0, 6].includes(midnight(off + 1).getDay())) ?? 1;
        await calendarOpen(capture);
        await pick(page, weekday);
        await openEvent(page, "Standup");
        await act(page, "Delete this and following");
        await page.getByRole("alertdialog").waitFor();
        await shot("deleting this and following asks first");
        await confirmDelete(page);
        await button(page, "Undo").waitFor();
        await pick(page, weekday + 1);
        await shot("the next day's occurrence hidden too, Undo offered");
        await button(page, "Undo").click();
        await page.waitForTimeout(1500);
        await shot("Undo shows the following occurrences again");
        await openEvent(page, "Standup");
        await act(page, "Delete the series");
        await confirmDelete(page);
        await button(page, "Undo").waitFor();
        await pick(page, weekday);
        await shot("the whole series hidden, the day before too");
      },
    },
    {
      id: "delete-following",
      title: "This and following deleted: its own day, the day after and the day before",
      stories: ['spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"'],
      phone: (world) => {
        world.settings.timeoutScalePercent = 1000;
      },
      async run(capture) {
        const { page, shot } = capture;
        const chosen = Array.from({ length: 7 }, (_, index) => index + 1).find((off) => [2, 3, 4].includes(midnight(off).getDay())) ?? 1;
        await calendarOpen(capture);
        await pick(page, chosen);
        await shot("the occurrence to delete from, on its own day");
        await deleted(page, "Standup", "Delete this and following");
        await shot("this and following deleted: its own day without it");
        await pick(page, chosen + 1);
        await shot("the day after, without it too");
        await pick(page, chosen - 1);
        await shot("the day before keeps its own, Undo still offered");
      },
    },
    {
      id: "decline-refused",
      title: "A decline the agent refuses, as eliza's agent at the pin does",
      stories: ['spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        const release = await declineInvitation(capture);
        await button(page, "Undo").waitFor({ state: "hidden" });
        await page.waitForTimeout(800);
        await shot("the decline on its way: Declining");
        await release();
        await page.waitForTimeout(800);
        await shot("the agent takes no answer for a Google invitation: not declined, and shown again");
        await page.waitForTimeout(8000);
        await openEvent(page, "Northpoint partner dinner");
        await shot("the invitation, unchanged");
      },
    },
    {
      id: "delete-refused",
      title: "A deletion refused: the event changed",
      stories: ['spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const told = async (label: string) => {
          await shot(label);
          await dismissUndo(page, () => shot(`${label}, once the spent Undo is tapped away`));
        };
        await calendarOpen(capture);
        await deleted(page, "Design review");
        touched(world, "Design review", { location: "Room 4" });
        await pick(page, 2);
        await button(page, "Today").click();
        await page.waitForTimeout(800);
        await away(capture);
        await told("a read showed it changed before it was sent: not deleted, and shown again");
        await page.waitForTimeout(4000);
        await answers(page, oneEvent, "DELETE", { code: "CALENDAR_TARGET_CHANGED" }, 409);
        await deleted(page, "Deep work");
        await away(capture);
        await told("the agent refused it: not deleted, and shown again");
      },
    },
    {
      id: "delete-unimplemented",
      title: "A deletion of the phone's event, where eliza's plugin has no inspection to ask",
      stories: ['spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"'],
      phone: morningPhone,
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await deleted(page, "School run");
        await away(capture);
        await dismissUndo(page);
        await shot("as on the phone at eliza's pin: the event of the phone couldn't be deleted");
      },
    },
    {
      id: "delete-restart",
      title: "A restart while a deletion is reviewed, and while one is being sent",
      stories: ['spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await openEvent(page, "Lunch · Priya");
        await act(page, "Delete");
        await page.getByRole("alertdialog").waitFor();
        await shot("the review open");
        await restart(capture);
        await shot("restarted: the review closed, nothing deleted");
        await deleted(page, "Deep work");
        const release = await hold(page, oneEvent, "DELETE");
        await away(capture, 1000);
        await page.getByText("Deleting…").waitFor();
        await shot("a deletion on its way");
        const read = await unread(page);
        await restart(capture);
        await shot("killed and started again before its answer, the day not read yet");
        await read();
        await page.unroute(oneEvent);
        await away(capture);
        await shot("a read that still has it unchanged: it stays hidden");
        touched(capture.world, "Deep work", { location: "Library" });
        await away(capture);
        await shot("a read that shows it changed shows it again");
        await release().catch(() => undefined);
      },
    },
    {
      id: "delete-paused",
      title: "A deletion a restart paused: sent, or dropped for another owner",
      stories: ['spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"'],
      phone: morningPhone,
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await deleted(page, "Deep work");
        await restart(capture);
        await page.getByText("Alpha restarted before deleting").waitFor();
        await page.getByRole("button", { name: "Delete", exact: true }).click();
        await page.waitForTimeout(3000);
        await shot("the paused deletion sent: the event gone");
        await deleted(page, "Lunch · Priya");
        await restart(capture);
        await page.getByText("Alpha restarted before deleting").waitFor();
        await shot("another deletion a restart paused");
        const firstBack = await samSignsIn(capture);
        await away(capture, 800);
        await page.getByText("was not deleted").first().waitFor({ timeout: 6000 }).catch(() => undefined);
        await shot("another owner signed in: dropped, and told it was not deleted");
        await firstBack();
        await away(capture);
        await shot("the first owner back: their event is still there");
      },
    },
    {
      id: "agent-status",
      title: "Where a Calendar request stands",
      stories: ['spec/app/calendar/agent.md, "Story: Read where a Calendar request stands"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const talk = ownGoogle("Gallery talk", at(0, 14), at(0, 15), { location: "Minnesota Street Project" });
        const renewal = ownGoogle("Lease renewal", at(150, 10), at(150, 11));
        world.calendar.events.push(talk, renewal);
        await calendarOpen(capture);
        await card(capture, googleChange("approval-change", talk, { title: "Gallery talk, later", startAt: utc(at(0, 17)), endAt: utc(at(0, 18)) }));
        await shot("a change checked whole: waiting for me");
        await button(page, "Decline").click();
        await page.waitForTimeout(1500);
        await shot("declined: nothing refreshes, nothing changed");
        await card(capture, googleChange("approval-far", renewal, { startAt: utc(at(150, 14)), endAt: utc(at(150, 15)) }));
        await shot("an event outside the days read, checked by a read of its own");
        await button(page, "Decline").click();
        await page.waitForTimeout(1500);
        await card(capture, googleChange("approval-gone", talk, { startAt: utc(at(0, 17)), endAt: utc(at(0, 18)) }));
        world.calendar.events = world.calendar.events.filter((event) => event !== talk);
        await away(capture);
        await shot("the event deleted in Google while its card waits: whether Approve is still offered");
        await button(page, "Decline").click();
        await page.waitForTimeout(1500);
        await card(capture, googleChange("approval-missing", talk, { startAt: utc(at(0, 17)), endAt: utc(at(0, 18)) }));
        await shot("the event deleted in Google before its card came: Approval unavailable");
        await button(page, "Decline").click();
        await page.waitForTimeout(1500);
        await card(capture, { ...proposed("approval-expiring", "Lens check", { timeZone: zone }), expiresAt: utc(Date.now() + 25_000) });
        await shot("a request about to expire, still to approve");
        await page.getByText("Expired", { exact: true }).waitFor({ timeout: 60_000 });
        await shot("expired while it showed: no Approve");
        await button(page, "Decline").click();
        await page.waitForTimeout(1500);
        const { release, firstBack } = await approveInFlight(capture, "approval-sending");
        await away(capture);
        await shot("another owner while it is sent: its request can't be found, Unavailable");
        await firstBack();
        await release();
        await page.waitForTimeout(3000);
        await shot("how the change sent for the first owner ended");
      },
    },
    {
      id: "agent-status-owner",
      title: "Another owner signs in while my approved change is on its way",
      stories: ['spec/app/calendar/agent.md, "Story: Read where a Calendar request stands"'],
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        const { release, firstBack } = await approveInFlight(capture, "approval-owner");
        await away(capture, 1000);
        await shot("another owner as Calendar comes forward: its request can't be found, Unavailable");
        await page.waitForTimeout(3000);
        await shot("a moment later: Alpha can't tell whether the change was made");
        await firstBack();
        await release();
        await away(capture);
        await shot("the first owner back: the same request to approve again");
      },
    },
    {
      id: "link-pause",
      title: "Pause sync before it is checked, when the pause fails, and after Google is disconnected",
      viewport: wide,
      stories: ['spec/app/calendar/link.md, "Story: Disconnect Google from Calendar without leaving sync running"'],
      world(world) {
        world.inbox.google = { email: "owner@alpha.test", connection: "google-owner", capabilities: ["google.basic_identity", "google.calendar.read", "google.calendar.write"] };
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await calendarSettings(capture, 2500);
        await button(page, "Check sync").click();
        await page.waitForTimeout(4000);
        await shot("linked and synced: the pause to be asked");
        await answers(page, "**/api/calendar/sync-control", "POST", { error: "busy" }, 503);
        await button(page, "Pause sync").click();
        await page.waitForTimeout(2500);
        await shot("the pause went unanswered: Alpha couldn't confirm it");
        await page.unroute("**/api/calendar/sync-control");
        await button(page, "Check again").click();
        await page.waitForTimeout(4000);
        const release = await hold(page, "**/api/calendar/sync-control", "POST");
        await button(page, "Pause sync").click();
        await page.waitForTimeout(800);
        await shot("pausing at the revision just reviewed");
        await release();
        await page.waitForTimeout(2500);
        await shot("the control answered paused: Sync is paused");
        await button(page, "Check again").click();
        await page.waitForTimeout(4000);
        world.inbox.google = undefined;
        await button(page, "Back to Privacy").click();
        await button(page, "Calendar").click();
        await page.waitForTimeout(2500);
        await shot(`Google disconnected elsewhere, the agent's sync ${world.calendar.control.paused ? "paused" : "still running"}`);
      },
    },
    {
      id: "agent-named-told",
      requiresLauncher: "Follows a chat reply into Calendar and then Agent activity in Settings.",
      title: "The reply followed: the named event opened in Calendar, where nothing offers to share it",
      stories: [
        'spec/app/calendar/sharing.md, "Story: Be told plainly what the agent was shown of an event I named"',
      ],
      phone: phoneCalendar,
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await converse(page);
        await asksFor(capture, "move the piano lesson to 6 pm", "Choose “piano lesson” in Calendar on your phone and share it to prepare the change. Nothing has changed yet.", "told-open", { type: "calendar_named", action: "read", name: "piano lesson" });
        await button(page, "Minimize chat").click();
        await scroll(page, "Calendar timeline", 900);
        await openEvent(page, "Piano lesson");
        await page.waitForTimeout(5000);
        await shot("the event opened as the reply asks: no card, nothing to share it with");
        await button(page, "Event actions").click();
        await page.waitForTimeout(600);
        await shot("its menu: nothing to share it with there either");
        await closeEventMenu(page);
        await converse(page);
        await page.waitForTimeout(3000);
        await shot("the conversation over the open event: still no card");
        await activity(capture);
        await shot("Settings lists the share waiting, only to decline");
      },
    },
    {
      id: "agent-named-change",
      requiresLauncher: "Reviews a proposed change to a named event in the launcher conversation.",
      title: "The agent proposes changing or deleting an event I named and have open: no card comes",
      stories: [
        'spec/app/calendar/sharing.md, "Story: Be told plainly what the agent was shown of an event I named"',
        'spec/app/calendar/actions.md, "Story: Let the agent change my phone\'s calendar only through my reviews"',
      ],
      phone: twoPhoneEvents,
      async run(capture) {
        const { page, shot } = capture;
        await calendarOpen(capture);
        await scroll(page, "Calendar timeline", 900);
        await openEvent(page, "Piano lesson");
        await page.waitForTimeout(1500);
        await converse(page);
        await asksFor(capture, "delete the dentist from my phone", "Choose “dentist” in Calendar on your phone to review deleting it. Nothing has been deleted yet.", "named-differs", { type: "calendar_named", action: "delete", name: "dentist" });
        await shot("a deletion of another event than the one open: no card comes");
        await asksFor(capture, "move the piano LESSON to the music school", "Choose “piano LESSON” in Calendar on your phone and share it to prepare the change. Nothing has changed yet.", "named-update", { type: "calendar_named", action: "read", name: "piano LESSON" });
        await shot("a change of the open event, shared first: no card comes, so no change follows");
        await asksFor(capture, "delete the piano lesson", "Choose “piano lesson” in Calendar on your phone to review deleting it. Nothing has been deleted yet.", "named-delete", { type: "calendar_named", action: "delete", name: "piano lesson" });
        await shot("a deletion of the open event: no card comes");
        await button(page, "Minimize chat").click();
        await page.waitForTimeout(1500);
        await shot("the open event, unchanged");
        await button(page, "Back to calendar").click();
        await away(capture);
        await scroll(page, "Calendar timeline", 900);
        await page.waitForTimeout(500);
        await shot("the days read again, the event unchanged among them");
      },
    },
    {
      id: "agent-open",
      requiresLauncher: "Carries an open event into the launcher conversation and checks Settings.",
      title: "The agent proposes reading or deleting the event I have open, and adding one where my form saves: no card comes",
      stories: [
        'spec/app/calendar/actions.md, "Story: Let the agent change my phone\'s calendar only through my reviews"',
      ],
      phone: phoneCalendar,
      async run(capture) {
        const { page, shot } = capture;
        type Selected = { readonly id: string; readonly revision: string; readonly accountId?: string; readonly sourceRevision?: string };
        let selected: Selected | undefined;
        await page.route("**/api/conversations/*/messages/stream", (route) => {
          selected = (route.request().postDataJSON() as { metadata?: { observation?: { selectedObject?: Selected } } }).metadata?.observation?.selectedObject;
          return route.fallback();
        });
        const target = () => ({ sourceId: selected?.accountId ?? "", sourceRevision: selected?.sourceRevision ?? "", eventId: selected?.id ?? "", revision: selected?.revision ?? "" });
        await calendarOpen(capture);
        await scroll(page, "Calendar timeline", 900);
        await openEvent(page, "Piano lesson");
        await page.waitForTimeout(1500);
        await converse(page);
        says(capture.world, "What would you like to know about it?");
        await said(page, "I have a question about this", "What would you like to know about it?");
        await asksFor(capture, "share the one I have open", "Share the selected event on your phone to continue. Nothing has changed yet.", "open-read", { type: "calendar_read_selected", target: target() });
        await shot("a read of the open event: the reply says to share it, and no card comes");
        await asksFor(capture, "delete it", "Review deleting the selected event on your phone. Nothing has been deleted yet.", "open-delete", { type: "calendar_delete", target: target() });
        await shot("a deletion of the open event: the reply says to review it, and no card comes");
        await button(page, "Minimize chat").click();
        await button(page, "Back to calendar").click();
        await page.waitForTimeout(800);
        await converse(page);
        await page.waitForTimeout(3000);
        await shot("the event closed: no card was there to go");
        await button(page, "Minimize chat").click();
        await newEvent(page);
        await page.waitForTimeout(1500);
        await converse(page);
        says(capture.world, "Which event would you like to add?");
        await said(page, "add an event here", "Which event would you like to add?");
        await asksFor(capture, "a recital today at 9 pm", "Review the new event “recital” on your phone before it is saved.", "open-create", {
          type: "calendar_create", source: { sourceId: selected?.id ?? "", sourceRevision: selected?.revision ?? "" },
          fields: { title: "recital", description: "", location: "", start: utc(at(0, 21)), end: utc(at(0, 22)), timeZone: zone },
        });
        await shot("an event for the calendar the form saves to: the reply says to review it, and no card comes");
        await activity(capture);
        await shot("Settings lists them waiting, only to decline");
      },
    },
    {
      id: "series-saved",
      title: "A change to the whole series, and to this and following, on the agent's own calendar, which keeps the following as a series of their own (plugin-calendar-client series/document.vibe saveScopedEdit)",
      stories: ['spec/app/calendar/editor.md, "Story: Write an event"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const weekdays = Array.from({ length: 14 }, (_, index) => index + 1).filter((off) => ![0, 6].includes(midnight(off).getDay()));
        const [first = 1, second = 2] = weekdays;
        await page.route(oneEvent, async (route) => {
          const request = route.request();
          const { recurrenceScope, title = "" } = request.method() === "PATCH" ? (request.postDataJSON() as { recurrenceScope?: string; title?: string }) : {};
          const id = decodeURIComponent(new URL(request.url()).pathname.split("/").at(-1) ?? "");
          const event = world.calendar.events.find((one) => one.id === id);
          if (event?.recurringEventId === null || event === undefined || (recurrenceScope !== "series" && recurrenceScope !== "this_and_following")) return route.fallback();
          const series = event.recurringEventId;
          const response = await route.fetch();
          const answer = (await response.json()) as { event: object };
          const split = `${series ?? ""}-from-${id}`;
          for (const one of world.calendar.events) {
            if (one.recurringEventId !== series || (recurrenceScope !== "series" && one.startAt < event.startAt)) continue;
            one.title = title;
            if (recurrenceScope === "this_and_following") Object.assign(one, { id: `${split}-${one.startAt}`, externalId: `${split}-${one.startAt}`, recurringEventId: split });
          }
          return route.fulfill({ response, json: { ...answer, event: { ...answer.event, id: event.id, recurringEventId: event.recurringEventId } } });
        });
        const saves = async (off: number, title: string, occurrences: string) => {
          await pick(page, off);
          await edit(page, title === "Standup, shorter" ? "Standup" : "Standup, shorter");
          await page.getByRole("textbox", { name: "Title" }).fill(title);
          await button(page, occurrences).click();
          await page.waitForTimeout(600);
          await shot(`${occurrences} chosen, to save`);
          await save(page);
          if (await button(page, "Back to calendar").isVisible()) await button(page, "Back to calendar").click();
          await page.waitForTimeout(1500);
        };
        await calendarOpen(capture);
        await saves(first, "Standup, shorter", "All events");
        await shot("the whole series saved: its own day");
        await pick(page, second);
        await shot("the whole series saved: another day shows it");
        await saves(second, "Standup, online", "This and following");
        await shot("this and following saved: its own day");
        await button(page, /^Choose date/).click({ force: true });
        await page.waitForTimeout(1500);
        await shot("the month tapped after it: whether it opens");
        await row(page, "Board prep").or(row(page, "1:1 · Maya")).first().click({ force: true });
        await page.waitForTimeout(1500);
        await shot("another event tapped after it: whether it opens");
        await away(capture);
        await shot("left and back: the same day");
        if (!(await button(page, /^Choose date/).isEnabled())) {
          await restart(capture);
          await shot("restarted: Calendar answers again");
        }
        await pick(page, weekdays[2] ?? 3);
        await shot("this and following saved: the day after shows it");
        await pick(page, first);
        await shot("this and following saved: the day before keeps its own");
      },
    },
    {
      id: "agent-series",
      title: "A Google series changed from the form: its card, and what the approval ends with (plugin-calendar managed-provider.vibe update)",
      stories: ['spec/app/calendar/agent.md, "Story: Read where a Calendar request stands"', 'spec/app/calendar/writing.md, "Story: Change an event only where Alpha can do it exactly"'],
      world(world) {
        world.calendar.events.push(...[0, 7].map((off) => ownGoogle("Choir", at(off, 9), at(off, 10), { recurringEventId: "choir" })));
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await googleFiles(capture);
        await calendarOpen(capture);
        const asks = async (title: string, occurrences: string) => {
          await edit(page, "Choir");
          await page.getByRole("textbox", { name: "Title" }).fill(title);
          await button(page, occurrences).click();
          await save(page);
          if (await button(page, "Back to calendar").isVisible()) await button(page, "Back to calendar").click();
          await page.getByRole("region", { name: "Calendar change" }).waitFor({ timeout: 20_000 });
          await page.waitForTimeout(800);
        };
        await asks("Choir, upstairs", "This and following");
        await shot("a card for this and the following occurrences");
        await button(page, "Decline").click();
        await page.waitForTimeout(1500);
        await asks("Choir, downstairs", "All events");
        await shot("a card for every event in the series");
        const request = world.calendar.approvals.at(-1);
        if (request) await resolveWith(page, request, "invalidated");
        await button(page, "Approve").click();
        await page.waitForTimeout(3500);
        await shot("approved, and refused: Google's calendar here changes one occurrence only");
      },
    },
    {
      id: "delete-lost",
      title: "A deletion whose answer never comes while Alpha runs",
      stories: ['spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"', 'spec/app/calendar/editor.md, "Story: Know what happened to a change in doubt"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await deleted(page, "Deep work");
        await page.route(oneEvent, async (route) => {
          if (route.request().method() !== "DELETE") return route.fallback();
          await route.fetch();
          return route.abort();
        });
        const kept = world.calendar.events;
        const read = await unread(page);
        await away(capture, 600);
        await dismissUndo(page);
        await shot("the connection dropped after the deletion was sent: what Alpha says");
        await page.waitForTimeout(7000);
        await shot("the day while it cannot be read");
        if (await row(page, "Deep work").isVisible()) {
          await row(page, "Deep work").click({ force: true });
          await page.waitForTimeout(1500);
          await shot("the event whose deletion may have been made, tapped: whether it opens");
          if (await button(page, "Back to calendar").isVisible()) await button(page, "Back to calendar").click();
        }
        await read();
        await away(capture);
        await shot(`the day read again: the event ${world.calendar.events.length < kept.length ? "gone" : "still there"}`);
      },
    },
    {
      id: "reminder-refused",
      title: "Leave a refused reminder edit, reopen the original, and add a reminder the agent does not answer",
      stories: ['spec/app/calendar/editor.md, "Story: Write an event"', 'spec/app/calendar/editor.md, "Story: Keep my draft through a restart"', 'spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"'],
      async run(capture) {
        const { page, shot } = capture;
        const items = "/api/alpha/reminders/items";
        const item = `**${items}/*`;
        const titleField = page.getByRole("textbox", { name: "Title", exact: true });
        const original = "Bring the blue notebook";
        const changed = "Bring the blue notebook and pen";
        const opened = async (title: string) => {
          await scroll(page, "Calendar timeline", 1200);
          await page.waitForTimeout(500);
          await page.locator('[data-alpha-subview="calendar-list"]').getByRole("button", { name: new RegExp(`^${title}`) }).first().click();
          await page.waitForTimeout(1000);
          await act(page, "Edit event");
          await titleField.waitFor();
          await page.waitForTimeout(800);
        };
        const returnToDay = async () => {
          await titleField.waitFor({ state: "hidden" });
          await button(page, "Back to calendar").click();
          await button(page, "New event").waitFor();
          if (await button(page, "Resume event draft").isVisible() || await button(page, "Discard event draft").isVisible()) {
            throw new Error("Calendar offered a reminder draft after Back");
          }
        };
        await calendarOpen(capture);
        await startReminder(page, original, "20:45");
        await button(page, "Discard calendar draft").waitFor();
        await shot("the new reminder before saving");
        await expectCalendarStatus(page, "calendar-new-reminder");
        await save(page);
        await opened(original);
        await titleField.fill(changed);
        await answers(page, item, "PATCH", { error: "reminder_revision_changed" }, 409);
        await Promise.all([
          page.waitForResponse((reply) => reply.status() === 409 && reply.request().method() === "PATCH" && new URL(reply.url()).pathname.includes(`${items}/`)),
          save(page),
        ]);
        await scroll(page, "Event details", -3000);
        await page.waitForTimeout(500);
        if (await titleField.inputValue() !== changed || !(await button(page, "Save event").isEnabled())) {
          throw new Error("The refused reminder edit was not kept for another save");
        }
        await expectCalendarStatus(page, "calendar-reminder-draft");
        await shot("the reminder changed elsewhere, the save refused: the form back, and what it says");
        await page.unroute(item);
        await capture.press("back");
        await page.waitForTimeout(1500);
        await shot("the form closed onto the reminder");
        await returnToDay();
        await shot("Back cleared the refused change");
        await opened(original);
        await expectCalendarStatus(page, "calendar-reminder-draft");
        if (await titleField.inputValue() !== original || await page.getByLabel("Reminder time").inputValue() !== "20:45") {
          throw new Error("Reopening the reminder did not restore the saved title and time");
        }
        if (await button(page, "Save event").isEnabled()) throw new Error("Calendar offered to save an untouched reminder");
        await shot("the original reminder reopened without the refused edit");
        await capture.press("back");
        await page.waitForTimeout(800);
        await returnToDay();
        await shot("closing an untouched reminder leaves no draft");
        await page.route(`**${items}`, (route) => route.request().method() === "POST" ? route.abort() : route.fallback());
        await startReminder(page, "Water the plants", "22:15");
        await Promise.all([
          page.waitForRequest((request) => request.method() === "POST" && new URL(request.url()).pathname.endsWith(items)),
          save(page),
        ]);
        await scroll(page, "Calendar timeline", 1200);
        await page.waitForTimeout(500);
        await shot("a new reminder the agent never answered: what Calendar shows");
      },
    },
    {
      id: "draft-gone",
      title: "A kept change whose event was deleted elsewhere",
      stories: ['spec/app/calendar/editor.md, "Story: Keep my draft through a restart"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await calendarOpen(capture);
        await edit(page, "Deep work");
        await page.getByRole("textbox", { name: "Title" }).fill("Deep work: onboarding");
        await leaveForm(capture);
        await shot("a change of an event set aside, offered back");
        world.calendar.events = world.calendar.events.filter((event) => event.title !== "Deep work");
        await away(capture);
        await page.waitForTimeout(1500);
        await shot("the event deleted elsewhere, read: whether its change is still offered");
        if (await button(page, "Resume event draft").isVisible()) {
          await button(page, "Resume event draft").click();
          await page.waitForTimeout(1500);
          await shot("resumed: the form over an event that is gone");
          if (await button(page, "Save event").isEnabled()) {
            await save(page);
            await scroll(page, "Event details", -3000);
            await shot("saved: what became of it");
          }
        }
      },
    },
    {
      id: "agent-offers",
      requiresLauncher: "Reads the Calendar capabilities sent with a conversation turn from the launcher.",
      title: "The Calendar actions this phone offers the agent",
      stories: ['spec/app/calendar/sharing.md, "Story: Offer the agent only the Calendar actions this phone runs"'],
      phone: phoneCalendar,
      async run(capture) {
        await offersItself(capture, "phone");
      },
    },
    {
      id: "agent-offers-browser",
      title: "The Calendar actions a browser offers the agent",
      stories: ['spec/app/calendar/sharing.md, "Story: Offer the agent only the Calendar actions this phone runs"'],
      device: "browser",
      async run(capture) {
        await offersItself(capture, "browser");
      },
    },
  ],
  unreachable: [
    {
      story: 'spec/app/calendar/index.md, "Story: Open Calendar on the day I tapped"',
      why: "Nothing tells Calendar the day tapped: the View machine's openOn event (gen/app__calendar.ts:79) is sent nowhere in src/, and Home's agenda card (src/home/Cards.tsx:90) sends only openCard with its kind, so Calendar always opens on today; captures/calendar/from-home-later shows a card for tomorrow opening on today",
    },
    {
      story: 'spec/app/calendar/sharing.md, "Story: Choose the calendars and see the answer before it is shared"',
      why: "The app never offers it: of the sharing machine, src/calendar/device-actions.vibe:11 imports only advertised, namedChangeAllowed, rangeAdmitted, rangeOutcome, said and shareOffered; checkOffered and availability are used nowhere in src/, calendarOperation (src/calendar/device-actions.vibe:20) has no calendar_availability, and no Calendar view lists calendars to tick for a Check",
    },
  ],
};
