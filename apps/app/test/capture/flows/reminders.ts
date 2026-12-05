import type { Page } from "playwright";
import type { RemindersScene } from "../../fakes/reminders.ts";
import type { Scene } from "../../fakes/scene.ts";
import type { AreaFlows, Capture } from "../flow.ts";
import { openChat, send } from "./assistant.ts";
import { addToHome } from "./clock.ts";

/** The local civil day `days` from today, as Reminders keeps a due date. */
function day(days: number): string {
  const at = new Date(Date.now() + days * 86_400_000);
  return `${String(at.getFullYear())}-${String(at.getMonth() + 1).padStart(2, "0")}-${String(at.getDate()).padStart(2, "0")}`;
}

/** The minute of the day `minutes` from now on the wall clock. */
const minuteFromNow = (minutes: number) => {
  const at = new Date(Date.now() + minutes * 60_000);
  return at.getHours() * 60 + at.getMinutes();
};

/** A reminder the agent holds, in the default list unless `fields` says otherwise. */
function held(world: Scene, id: string, title: string, fields: Partial<RemindersScene["items"][number]> = {}) {
  const item: RemindersScene["items"][number] = {
    id, listId: "default", title, notes: "", dueDate: null, dueMinute: null, alertMinutes: null, recurrence: "none", priority: "none",
    flagged: false, subtasks: [], completed: false, completedAtMs: null, snoozedUntilMs: null, notifiedAtMs: null, agentTaskId: null,
    revision: 1, createdAtMs: Date.now(), updatedAtMs: Date.now(), ...fields,
  };
  world.reminders.items.push(item);
  world.reminders.version += 1;
}

/** A list of the owner's own beside the default one. */
function list(world: Scene, id: string, name: string, color: RemindersScene["lists"][number]["color"], icon: RemindersScene["lists"][number]["icon"]) {
  world.reminders.lists.push({ id, name, color, icon, isDefault: false, order: world.reminders.lists.length, createdAtMs: 0, updatedAtMs: 0 });
}

/** A week of reminders across the smart views and two lists of the owner's own. */
function week(world: Scene) {
  list(world, "work", "Work", "violet", "work");
  list(world, "groceries", "Groceries", "green", "shopping");
  held(world, "r-report", "Send the quarterly report", { listId: "work", dueDate: day(-2), priority: "high", flagged: true, notes: "Numbers from finance first" });
  held(world, "r-standup", "Prepare standup notes", { listId: "work", dueDate: day(0), dueMinute: 23 * 60 + 30, recurrence: "weekdays", subtasks: [{ id: "s1", title: "Yesterday", done: true }, { id: "s2", title: "Blockers", done: false }] });
  held(world, "r-milk", "Oat milk", { listId: "groceries" });
  held(world, "r-bread", "Sourdough bread from the bakery on the corner of the long street", { listId: "groceries", dueDate: day(1), priority: "medium" });
  held(world, "r-dentist", "Call the dentist", { dueDate: day(4), flagged: true, agentTaskId: "task-dentist" });
  held(world, "r-plants", "Water the plants", { dueDate: day(0), recurrence: "daily" });
  held(world, "r-done", "Renew passport", { completed: true, completedAtMs: Date.now() - 86_400_000 });
}

const sync = 'spec/app/reminders/index.md, "Story: Sync with the resident agent and recover across restarts"' as const;

/** Reminders read again from the agent, as after a turn of Ask Alpha that ran the agent's REMINDERS_MANAGE action (packages/plugin-assistant/src/reminders.vibe, read by src/assistant/assistant.vibe:477): asked over Reminders, and back to it. */
async function refreshedFromChat({ page, world, press }: Capture, words = "What is on my list today?", reply = "You have a few reminders today.") {
  world.ask.nextReplyChunks = [reply];
  world.ask.nextActions = () => [{ action: "REMINDERS_MANAGE", data: { actionName: "REMINDERS_MANAGE" } }];
  await openChat(page);
  await send(page, words);
  await page.getByText(reply).first().waitFor({ timeout: 30_000 });
  await press("back");
  await page.getByRole("region", { name: "Smart lists" }).or(page.getByLabel("Quick add reminder")).first().waitFor();
  await page.waitForTimeout(2_000);
}

/** Reminders added to Home and opened from its tile, on its overview. */
async function openReminders({ page, open }: Capture) {
  await addToHome(page, ["Reminders"]);
  await open("Reminders");
  await page.getByRole("region", { name: "Smart lists" }).waitFor();
}

const tap = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" }).first().click();
/** The row of the reminder titled `title`, whose name runs on into its notes and due date. */
const row = (page: Page, title: string) => page.getByRole("button", { name: new RegExp(`^${title.replace(/[()]/g, "\\$&")}`) }).first().click();
const editor = (page: Page) => page.getByRole("dialog");
const undo = (page: Page) => page.getByRole("button", { name: "Undo", exact: true });
const banner = (page: Page) => page.getByRole("alertdialog", { name: /^Due reminder:/ });
/** The Sort and filter menu opened, and its item named `name` picked. */
async function sortBy(page: Page, name: string) {
  await tap(page, "Sort and filter");
  await page.getByRole("menuitem", { name }).click();
}

/** `option` chosen in the editor's select named `name`. */
async function choose(page: Page, name: string, option: string | RegExp) {
  await editor(page).getByRole("combobox", { name }).click();
  await page.getByRole("option", { name: option }).click();
}

export const reminders: AreaFlows = {
  area: "reminders",
  flows: [
    {
      id: "smart-views-and-lists",
      title: "Reminders: smart views, my lists, search, sort and filter",
      stories: ['spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists"'],
      world: week,
      async run(capture) {
        const { page, shot, press } = capture;
        await openReminders(capture);
        await shot("the overview: smart views with counts and my lists");
        for (const view of ["Today", "Scheduled", "All", "Flagged", "Overdue", "Completed"]) {
          await tap(page, new RegExp(`${view}$`));
          await shot(`the ${view} view`);
          if (view === "All") {
            await sortBy(page, "Sort by Title");
            await shot("All sorted by title");
            await sortBy(page, "High priority");
            await shot("All filtered to high priority");
            await sortBy(page, "All priorities");
            await sortBy(page, "Flagged only");
            await shot("All filtered to flagged only");
            await sortBy(page, "Show all items");
            await sortBy(page, "Sort by Due date");
          }
          await tap(page, "All lists");
        }
        await tap(page, /^Work/);
        await shot("the Work list");
        await tap(page, "Sort and filter");
        await shot("the sort and filter menu");
        await page.keyboard.press("Escape");
        await press("back");
        await shot("Back returns to the overview");
        await page.getByLabel("Search reminders").fill("milk");
        await shot("search finds one");
        await page.getByLabel("Search reminders").fill("zebra");
        await shot("search finds none");
        await page.getByLabel("Search reminders").fill("");
        await tap(page, "New list");
        await page.getByLabel("List name").fill("Errands");
        await shot("a new list");
        await tap(page, "Create list");
        await tap(page, /^Errands/);
        await shot("the new list, empty");
        await tap(page, "All lists");
        await tap(page, "Manage Errands");
        await page.getByRole("menuitem", { name: "Rename list" }).click();
        await page.getByLabel("List name").fill("Errands this week");
        await shot("renaming the list");
        await tap(page, "Save list");
        await tap(page, "Manage Groceries");
        await page.getByRole("menuitem", { name: "Delete list" }).click();
        await shot("deleting a list that holds reminders");
        await tap(page, "Move reminders to Reminders");
        await shot("the list gone, its reminders moved");
        await tap(page, /Today$/);
        await tap(page, "Complete Water the plants");
        await undo(page).waitFor();
        await tap(page, "All lists");
        await tap(page, "Manage Work");
        await shot("while an Undo is held, Delete list is held back");
        await page.keyboard.press("Escape");
        await undo(page).waitFor({ state: "detached", timeout: 15_000 });
        await tap(page, "Manage Work");
        await page.getByRole("menuitem", { name: "Delete list" }).click();
        await page.getByRole("button", { name: "Delete list and reminders" }).waitFor();
        await shot("deleting Work: move its reminders or delete them too");
        await tap(page, "Delete list and reminders");
        await shot("Work and its reminders deleted");
        await tap(page, /Completed$/);
        await tap(page, "Clear completed");
        await shot("clear completed asks first");
        await tap(page, "Clear");
        await shot("completed cleared");
        await press("back");
        await press("back");
        await shot("Home after leaving Reminders");
      },
    },
    {
      id: "items-and-undo",
      title: "Reminders: add, flag, move, complete and delete, with Undo",
      stories: ['spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"'],
      world: week,
      async run(capture) {
        const { page, shot } = capture;
        await openReminders(capture);
        await tap(page, /^Reminders\s?\d+$/);
        await page.getByLabel("Quick add reminder").fill("Book the car service");
        await page.getByRole("button", { name: "Tomorrow", exact: true }).first().click();
        await shot("quick add with Tomorrow");
        await page.getByLabel("Quick add reminder").press("Enter");
        await shot("added to the list");
        await tap(page, "Flag Book the car service");
        await shot("flagged");
        await row(page, "Book the car service");
        await choose(page, "Reminder list", "Work");
        await shot("moving it to Work");
        await tap(page, "Save");
        await editor(page).waitFor({ state: "detached" });
        await shot("moved out of this list");
        await tap(page, "Complete Water the plants");
        await undo(page).waitFor();
        await shot("a daily reminder completed: next day, Undo offered");
        await undo(page).click();
        await shot("Undo put it back on today");
        await row(page, "Call the dentist");
        await shot("a reminder made in chat, open");
        await editor(page).getByRole("button", { name: "Delete" }).click();
        await undo(page).waitFor();
        await shot("deleted, held for five seconds with Undo");
        await undo(page).click();
        await shot("Undo restored it");
        await tap(page, "Complete Call the dentist");
        await undo(page).waitFor();
        await shot("the dentist completed, Undo held for five seconds");
        await undo(page).waitFor({ state: "detached", timeout: 15_000 });
        await shot("the five seconds passed: completion kept");
        await tap(page, "All lists");
        await tap(page, /All$/);
        await tap(page, "Complete Oat milk");
        await undo(page).waitFor();
        await tap(page, "Complete Sourdough bread from the bakery on the corner of the long street");
        await shot("a second completion settles the first: Undo for the second only");
        await undo(page).waitFor({ state: "detached", timeout: 15_000 });
        await tap(page, "All lists");
        await tap(page, /Completed$/);
        await shot("both completions kept in Completed");
        await tap(page, "Reopen Oat milk");
        await shot("Oat milk reopened from Completed");
      },
    },
    {
      id: "editor",
      title: "The reminder editor: every field, a conflict, a draft across a restart",
      stories: ['spec/app/reminders/editor.md, "Story: Create and edit a reminder safely"'],
      world(world) {
        held(world, "r-trip", "Pack for the trip", { dueDate: day(3), notes: "Charger, passport" });
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await openReminders(capture);
        await tap(page, "New reminder");
        await shot("a new reminder, Save off until a title");
        const sheet = editor(page);
        await sheet.getByLabel("Title").fill("Renew the car insurance before it lapses at the end of the month");
        await sheet.getByLabel("Notes").fill("Compare two quotes first");
        await sheet.getByRole("switch", { name: "Due date" }).click();
        await sheet.getByRole("button", { name: "Next week" }).click();
        await sheet.getByRole("switch", { name: "Due time" }).click();
        await choose(page, "Repeat", "Monthly");
        await choose(page, "Alert timing", "1 hour before");
        await sheet.getByRole("button", { name: "High" }).click();
        await sheet.getByRole("switch", { name: "Flagged" }).click();
        await shot("dated, timed, monthly, high, flagged");
        for (const sub of ["Find the policy number", "Get a quote", "Pay"]) {
          await sheet.getByPlaceholder("Add subtask…").fill(sub);
          await sheet.getByRole("button", { name: "Add subtask" }).click();
        }
        await sheet.getByLabel("Toggle subtask Find the policy number").click();
        await sheet.getByRole("button", { name: "Remove subtask Pay" }).click();
        await sheet.getByPlaceholder("Add subtask…").scrollIntoViewIfNeeded();
        await shot("subtasks: one done, one removed");
        await sheet.getByRole("button", { name: "Save" }).click();
        await sheet.waitFor({ state: "detached" });
        await shot("saved on the overview");
        await tap(page, /Scheduled$/);
        await row(page, "Pack for the trip");
        await sheet.getByLabel("Title").fill("Pack for the trip: warm clothes");
        await shot("an unsaved edit");
        const trip = world.reminders.items.find((item) => item.id === "r-trip");
        if (trip !== undefined) Object.assign(trip, { title: "Pack for the trip (from chat)", revision: 2, updatedAtMs: Date.now() });
        world.reminders.version += 1;
        await page.reload();
        await sheet.waitFor();
        await shot("after a restart the draft is still open");
        await sheet.getByRole("button", { name: "Save" }).click();
        await page.getByText("This reminder changed elsewhere while you were editing it.").waitFor();
        await shot("changed elsewhere: keep mine or use saved");
        await tap(page, "Use saved reminder");
        await shot("the saved reminder taken");
        await capture.press("back");
        await sheet.waitFor({ state: "detached" });
        await shot("Back closed the editor");
      },
    },
    {
      id: "due-alerts",
      title: "Due reminders alert over any app: complete, snooze, dismiss, open",
      stories: ['spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"'],
      world(world) {
        held(world, "a-call", "Call Sam back", { dueDate: day(0), dueMinute: minuteFromNow(-3), alertMinutes: 0 });
        held(world, "a-pills", "Take the evening pills", { dueDate: day(0), dueMinute: minuteFromNow(-2), alertMinutes: 0, recurrence: "daily" });
        held(world, "a-bins", "Put the bins out", { dueDate: day(0), dueMinute: minuteFromNow(-1), alertMinutes: 0 });
        held(world, "a-later", "Book a table for Friday", { dueDate: day(0), dueMinute: minuteFromNow(30), alertMinutes: 0 });
      },
      async run(capture) {
        const { page, shot, open } = capture;
        await banner(page).waitFor({ timeout: 30_000 });
        await shot("a due reminder's banner over Home");
        await open("Notes");
        await shot("the banner stays over another app");
        await tap(page, "Complete");
        await shot("completed: the next due reminder rings");
        await tap(page, "10m");
        await shot("snoozed ten minutes: the next one rings");
        await banner(page).getByRole("button").first().click();
        await shot("the banner's title opens the reminder");
        await capture.press("back");
        await tap(page, "Dismiss reminder alert");
        await shot("dismissed: nothing rings early");
        await tap(page, /Today$/);
        await shot("Today: completed, snoozed and still-due reminders");
      },
    },
    {
      id: "alert-snooze-restart",
      title: "Snooze a due reminder for 10 minutes, an hour or tomorrow, across a restart",
      stories: ['spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"'],
      world(world) {
        held(world, "s-call", "Call the plumber", { dueDate: day(0), dueMinute: minuteFromNow(-3), alertMinutes: 0 });
        held(world, "s-form", "Sign the school form", { dueDate: day(0), dueMinute: minuteFromNow(-2), alertMinutes: 0 });
        held(world, "s-oven", "Turn the oven off", { dueDate: day(0), dueMinute: minuteFromNow(-1), alertMinutes: 0 });
      },
      async run(capture) {
        const { page, shot } = capture;
        await page.clock.install();
        await banner(page).waitFor({ timeout: 30_000 });
        await shot("three reminders due, the first rings");
        await tap(page, "1h");
        await banner(page).waitFor();
        await shot("snoozed an hour: the next one rings");
        await tap(page, "Tomorrow");
        await banner(page).waitFor();
        await shot("snoozed until tomorrow: the last one rings");
        await tap(page, "10m");
        await banner(page).waitFor({ state: "detached" });
        await shot("snoozed ten minutes: nothing rings");
        await page.reload();
        await page.locator("[data-alpha-home-layer]").first().waitFor({ timeout: 60_000 });
        await shot("after a restart nothing rings early");
        await page.clock.fastForward("10:30");
        await banner(page).waitFor({ timeout: 30_000 });
        await shot("ten minutes on, the snoozed reminder rings again");
      },
    },
    {
      id: "repeats",
      title: "Repeating reminders land on the next real date",
      stories: ['spec/app/reminders/recurrence.md, "Story: Repeat reminders cleanly across months and leap years"'],
      world(world) {
        held(world, "p-rent", "Pay rent (monthly, Jan 31)", { dueDate: "2027-01-31", recurrence: "monthly" });
        held(world, "p-leap", "Leap day party (yearly, Feb 29)", { dueDate: "2028-02-29", recurrence: "yearly" });
        held(world, "p-friday", "Timesheet (weekdays, a Friday)", { dueDate: "2027-01-29", recurrence: "weekdays" });
        held(world, "p-eve", "Lights off (daily, Dec 31)", { dueDate: "2026-12-31", recurrence: "daily" });
      },
      async run(capture) {
        const { page, shot } = capture;
        await openReminders(capture);
        await tap(page, /Scheduled$/);
        await shot("four repeating reminders before completing");
        for (const title of ["Pay rent (monthly, Jan 31)", "Leap day party (yearly, Feb 29)", "Timesheet (weekdays, a Friday)", "Lights off (daily, Dec 31)"]) {
          await tap(page, `Complete ${title}`);
          await undo(page).waitFor();
          await shot(`${title} completed`);
        }
      },
    },
    {
      id: "sync-and-restart",
      title: "Reminders stay in step with the agent, offline and across a restart",
      stories: ['spec/app/reminders/index.md, "Story: Sync with the resident agent and recover across restarts"'],
      world(world) {
        week(world);
        world.reminders.failStatus = 503;
      },
      async run(capture) {
        const { page, shot, world, press } = capture;
        await openReminders(capture);
        await page.getByRole("button", { name: "Retry" }).waitFor();
        await shot("the agent cannot be reached: Retry offered");
        world.reminders.failStatus = undefined;
        held(world, "r-chat", "Pick up the dry cleaning (from chat)", { dueDate: day(0), agentTaskId: "task-chat" });
        await tap(page, "Retry");
        await page.getByRole("button", { name: "Retry" }).waitFor({ state: "detached" });
        await shot("reached again, a reminder from chat counted");
        await tap(page, /Today$/);
        await tap(page, "Complete Pick up the dry cleaning (from chat)");
        await undo(page).waitFor();
        await shot("the chat reminder completed, Undo held");
        await page.reload();
        await page.getByRole("region", { name: "Smart lists" }).waitFor({ timeout: 60_000 });
        await shot("after a restart Alpha reopens on Reminders");
        await tap(page, /Completed$/);
        await shot("and the completion held over the restart settled");
        await press("back");
        held(world, "r-chat-2", "Return the library books (from chat)", { dueDate: day(0), agentTaskId: "task-chat-2" });
        world.ask.nextReplyChunks = ["I added Return the library books to your reminders for today."];
        world.ask.nextActions = () => [{ action: "REMINDERS_MANAGE", data: { actionName: "REMINDERS_MANAGE" } }];
        await openChat(page);
        await send(page, "Remind me to return the library books today");
        await page.getByText("I added Return the library books").first().waitFor({ timeout: 30_000 });
        await shot("asked Alpha in chat over Reminders");
        await press("back");
        await page.getByRole("region", { name: "Smart lists" }).waitFor();
        await tap(page, /Today$/);
        await page.getByText("Return the library books (from chat)").first().waitFor({ timeout: 30_000 });
        await shot("Reminders refreshed with the reminder made in chat");
      },
    },
    {
      id: "sync-states",
      title: "Reminders read again: one gone, one changed while a write waits, two deletes at once, a read and an Undo over a restart",
      stories: ['spec/app/reminders/index.md, "Story: Sync with the resident agent and recover across restarts"'],
      world: week,
      async run(capture) {
        const { page, shot, world, press } = capture;
        const answers: (() => void)[] = [];
        const items = "**/api/alpha/reminders/items/**";
        const list = "**/api/alpha/reminders";
        const holding = (pattern: string) => page.route(pattern, async (route) => {
          await new Promise<void>((done) => { answers.push(done); });
          await route.continue().catch(() => undefined);
        });
        const inChat = async (change: () => void, words: string, reply: string) => {
          change();
          world.reminders.version += 1;
          world.ask.nextReplyChunks = [reply];
          world.ask.nextActions = () => [{ action: "REMINDERS_MANAGE", data: { actionName: "REMINDERS_MANAGE" } }];
          await openChat(page);
          await send(page, words);
          await page.getByText(reply).first().waitFor({ timeout: 30_000 });
          await press("back");
          await page.waitForTimeout(2000);
        };
        await openReminders(capture);
        await tap(page, /Today$/);
        await shot("today, as the agent holds it");
        await inChat(() => { world.reminders.items = world.reminders.items.filter((one) => one.id !== "r-plants"); }, "Forget the plants", "I removed Water the plants.");
        await shot("a reminder the agent no longer holds, forgotten here too");
        await holding(items);
        await tap(page, "Unflag Send the quarterly report");
        await page.waitForTimeout(1200);
        await inChat(() => { held(world, "r-late", "Book the train (from chat)", { dueDate: day(0), agentTaskId: "task-late" }); }, "Remind me to book the train today", "I added Book the train.");
        await shot("a write still unanswered while the agent changed the reminders");
        await page.unroute(items);
        for (const answer of answers.splice(0)) answer();
        await page.getByText("Book the train (from chat)").filter({ visible: true }).first().waitFor({ timeout: 30_000 });
        await shot("the write answered: the agent's change read in once free");
        await tap(page, /^Back|^Reminders overview/).catch(() => undefined);
        if (!(await page.getByRole("region", { name: "Smart lists" }).isVisible())) await press("back");
        await page.getByRole("region", { name: "Smart lists" }).waitFor();
        await holding(list);
        await page.reload();
        await page.getByRole("region", { name: "Smart lists" }).waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1200);
        await shot("restarted with its read unanswered: the reminders kept, shown meanwhile");
        await page.unroute(list);
        for (const answer of answers.splice(0)) answer();
        await page.waitForTimeout(1500);
        await shot("the read answered");
        await tap(page, /All$/);
        for (const title of ["Prepare standup notes", "Oat milk"]) {
          await row(page, title);
          await editor(page).getByRole("button", { name: "Delete" }).click();
          await page.getByText(new RegExp(`^Deleted “${title}`)).first().waitFor();
        }
        await page.waitForTimeout(600);
        await shot("two quick deletes: the first gone, the second with its own Undo");
        await undo(page).click();
        await page.waitForTimeout(1500);
        await shot("Undo brought the second back, the first stays deleted");
        await page.waitForTimeout(6_000);
        const completed = Date.now();
        await page.clock.setFixedTime(completed);
        await tap(page, "Complete Call the dentist");
        await undo(page).waitFor();
        await shot("a completion held with Undo");
        const sent: string[] = [];
        page.on("request", (one) => { if (one.method() !== "GET" && one.url().includes("/api/alpha/reminders/items/r-dentist")) sent.push(one.url()); });
        await page.reload();
        await page.getByRole("region", { name: "Smart lists" }).waitFor({ timeout: 60_000 });
        for (const passed of [1_500, 3_000, 4_000]) {
          await page.clock.setFixedTime(completed + passed);
          await page.waitForTimeout(1200);
        }
        if (sent.length > 0) throw new Error("The hold ended before its time");
        await shot("restarted within the hold's five seconds, nothing yet sent: what is offered of its Undo");
        await page.clock.setFixedTime(completed + 6_000);
        await page.waitForTimeout(7_000);
        await tap(page, /Completed$/);
        await page.getByText("Call the dentist").filter({ visible: true }).first().waitFor();
        await shot("the hold over after the restart: the completion kept");
      },
    },
    {
      id: "owner-switch",
      title: "Another account signs in on this phone",
      stories: ['spec/app/reminders/index.md, "Story: Sync with the resident agent and recover across restarts"'],
      world: week,
      phone: (world) => {
        world.voice.startupSignIn = {
          status: ({ environment }) => {
            const user = sessionStorage.getItem("alpha-capture-user") ?? "user-1";
            return Promise.resolve({
              environment, methodsKnown: true, email: true, sms: false, google: false, googleMode: "browser",
              account: { signedIn: true, userId: user, organizationId: world.voice.organizationId, credentialId: `${world.voice.credentialId}${user === "user-1" ? "" : "-2"}`, keyExpiresAt: 4_102_444_800_000 },
            });
          },
        };
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await openReminders(capture);
        await tap(page, /Today$/);
        await tap(page, "Complete Water the plants");
        await undo(page).waitFor();
        await shot("the first account's reminders, a completion held");
        world.reminders.failStatus = 503;
        await page.evaluate(() => sessionStorage.setItem("alpha-capture-user", "user-2"));
        await page.reload();
        await page.getByRole("region", { name: "Smart lists" }).waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("another account signed in: the first account's lists and counts are still here");
        await tap(page, /Today$/);
        await page.waitForTimeout(1000);
        await shot("another account signed in: the first account's reminders are still here");
      },
    },
    {
      id: "offline-change",
      title: "A reminder added while Reminders says Offline — changes kept locally, and the agent read again",
      stories: [sync],
      world(world) {
        week(world);
        world.reminders.failStatus = 503;
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await openReminders(capture);
        await page.getByText("Offline — changes kept locally").waitFor();
        await tap(page, /^Reminders\s?\d+$/);
        await page.getByText("Offline — changes kept locally").waitFor();
        await shot("the agent cannot be reached: Offline — changes kept locally, Retry");
        await page.getByLabel("Quick add reminder").fill("Buy stamps");
        await page.getByLabel("Quick add reminder").press("Enter");
        await page.getByText("Buy stamps").first().waitFor();
        await page.waitForTimeout(3_000);
        await shot("Buy stamps added while offline, its write refused by the agent: what the banner says now");
        world.reminders.failStatus = undefined;
        await refreshedFromChat(capture);
        await shot("the agent read again: what is left of Buy stamps");
      },
    },
    {
      id: "write-refused",
      title: "A flag the agent refuses, and one whose answer is lost, with no restart",
      stories: [sync],
      world: week,
      async run(capture) {
        const { page, shot } = capture;
        const items = "**/api/alpha/reminders/items/**";
        await openReminders(capture);
        await tap(page, /Today$/);
        await page.route(items, (route) => route.fulfill({ status: 503, contentType: "application/json", body: JSON.stringify({ error: "reminders_unavailable" }) }));
        await tap(page, "Flag Water the plants");
        await page.waitForTimeout(3_000);
        await shot("the agent refused the flag (503): what Water the plants shows, and what is said");
        await page.unroute(items);
        await page.route(items, (route) => route.abort("connectionreset"));
        await tap(page, /^(Un)?[Ff]lag Prepare standup notes$/);
        await page.waitForTimeout(3_000);
        await shot("the answer to a flag lost on its way: what Prepare standup notes shows, and what is said");
        await page.unroute(items);
        await refreshedFromChat(capture);
        await tap(page, /Today$/);
        await page.waitForTimeout(1_000);
        await shot("the next read: the two flags the agent never took");
      },
    },
    {
      id: "delete-held-restart",
      title: "Alpha restarted while a deletion is held for Undo",
      stories: [sync],
      world: week,
      async run(capture) {
        const { page, shot } = capture;
        await openReminders(capture);
        await tap(page, /All$/);
        const deleted = Date.now();
        await page.clock.setFixedTime(deleted);
        await row(page, "Oat milk");
        await editor(page).getByRole("button", { name: "Delete" }).click();
        await undo(page).waitFor();
        await shot("Oat milk deleted, held five seconds with Undo");
        await page.reload();
        await page.getByRole("region", { name: "Smart lists" }).waitFor({ timeout: 60_000 });
        await page.clock.setFixedTime(deleted + 2_000);
        await page.waitForTimeout(1_500);
        await tap(page, /All$/);
        await page.waitForTimeout(800);
        await shot("restarted two seconds into the hold: whether Oat milk is back, gone or undoable");
        await page.clock.setFixedTime(deleted + 8_000);
        await page.waitForTimeout(6_000);
        await shot("the hold's five seconds over after the restart: what Oat milk became");
      },
    },
    {
      id: "hold-agent-change",
      title: "The agent changes the reminder an Undo is holding",
      stories: [sync],
      world: week,
      async run(capture) {
        const { page, shot, world } = capture;
        await openReminders(capture);
        await tap(page, /Today$/);
        const completed = Date.now();
        await page.clock.setFixedTime(completed);
        await tap(page, "Complete Water the plants");
        await undo(page).waitFor();
        await shot("Water the plants completed, Undo held");
        const plants = world.reminders.items.find((one) => one.id === "r-plants");
        if (plants === undefined) throw new Error("the agent holds no Water the plants");
        Object.assign(plants, { title: "Water the plants and the herbs", revision: plants.revision + 1, updatedAtMs: Date.now() });
        world.reminders.version += 1;
        await refreshedFromChat(capture, "Rename the plants reminder", "I renamed it to Water the plants and the herbs.");
        await tap(page, /Today$/);
        await page.waitForTimeout(800);
        await shot("the agent renamed it during the hold: what the held reminder shows, and Undo");
        await page.clock.setFixedTime(completed + 8_000);
        await page.waitForTimeout(6_000);
        await shot("the hold over: the agent's change and the completion");
      },
    },
    {
      id: "two-hundred",
      title: "More than two hundred reminders held by the agent",
      stories: [sync],
      world(world) {
        week(world);
        for (let at = 1; at <= 200; at += 1) held(world, `r-many-${String(at)}`, `Errand ${String(at)}`, { createdAtMs: Date.now() - at * 60_000 });
      },
      async run(capture) {
        const { page, shot } = capture;
        await openReminders(capture);
        await page.waitForTimeout(1_500);
        await shot("207 reminders from the agent: the counts");
        await tap(page, /^Reminders\s?\d+$/);
        await page.waitForTimeout(1_000);
        await shot("the default list, all of them kept");
        await page.getByLabel("Quick add reminder").fill("One more errand");
        await page.getByLabel("Quick add reminder").press("Enter");
        await page.getByText("Reminders holds 200 reminders. Delete one to add another.").waitFor();
        await shot("adding one more: Reminders holds 200 reminders. Delete one to add another.");
      },
    },
    {
      id: "write-at-restart",
      title: "A change still on its way when Alpha restarts",
      stories: ['spec/app/reminders/index.md, "Story: Sync with the resident agent and recover across restarts"'],
      world: week,
      async run(capture) {
        const { page, shot, world } = capture;
        await openReminders(capture);
        await tap(page, /Today$/);
        let writes = 0;
        await page.route("**/api/alpha/reminders/items/**", async (route) => {
          writes += 1;
          if (writes > 1) await route.continue();
        });
        await tap(page, "Flag Water the plants");
        await shot("a flag sent, the agent not yet answering");
        const read = page.waitForResponse((one) => one.request().method() === "GET" && new URL(one.url()).pathname.endsWith("/api/alpha/reminders"), { timeout: 120_000 });
        await page.reload();
        await page.getByRole("region", { name: "Smart lists" }).waitFor({ timeout: 60_000 });
        await shot("after a restart Reminders reopens with no change in flight");
        const held = ((await (await read).json()) as { items: { id: string; flagged: boolean }[] }).items.find((one) => one.id === "r-plants");
        if (held?.flagged !== false || world.reminders.items.find((one) => one.id === "r-plants")?.flagged !== false) throw new Error("The agent took the flag");
        await page.waitForTimeout(4000);
        if (writes !== 1) throw new Error("The flag was sent again");
        await tap(page, /Today$/);
        await shot("the agent's answer taken after the restart: what Water the plants shows, its flag never received");
        const flagged = page.getByRole("button", { name: "Unflag Water the plants", exact: true });
        await tap(page, /^(Un)?[Ff]lag Water the plants$/);
        await page.waitForTimeout(800);
        await shot(`${(await flagged.isVisible()) ? "flagged again" : "the flag taken off"}, the controls free`);
      },
    },
  ],
};
