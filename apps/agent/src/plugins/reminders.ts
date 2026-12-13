// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { ReminderItemRecord, ReminderSubtaskRecord } from "@repo/launcher-records";
import { randomUUID } from "node:crypto";
import { reminderAttemptPattern, reminderDueToday, statedReminderMinute, taskSteps } from "../../gen/agent.ts";
import { type ScheduledTasksApi, type VerbRequest, readTurnContext, scheduledTasksServiceType, showsApp } from "@elizaos/agent-host";
import { extractUserText, incomingMessagePersistenceSnapshot, unwrapUserMessageText, type Memory } from "@elizaos/core";
import { windowWordsOf, wordsGiveAClock, zoneNamedIn } from "@elizaos/plugin-calendar-client";
import {
  type AlphaAppsStore, DEFAULT_LIST_ID, addCivilDays, civilToEpochMs, normalizeListColor,
  normalizeListIcon, normalizePriority, normalizeRecurrence, parseCivilDate, parseListColor,
  parseListIcon, parsePriority, parseRecurrence, todayCivilDate,
} from "./store.ts";
import { DestructiveActionGate, askFirstConfirmedParam } from "./ask-first.ts";
import {
  type AgentAction, type AgentProvider, type AgentRoute, type AgentRuntimeLike,
  type NotificationServiceLike,
  asRecord, readBoolean, readNumber, readRawString, readString,
} from "./types.ts";

function scheduledTasksOf(runtime: AgentRuntimeLike | undefined): ScheduledTasksApi | undefined {
  const service = runtime?.getService(scheduledTasksServiceType) as unknown;
  return service !== null && typeof service === "object" && "list" in service && "create" in service
    ? (service as ScheduledTasksApi)
    : undefined;
}

function notificationsOf(runtime: AgentRuntimeLike | undefined): NotificationServiceLike | undefined {
  const service = runtime?.getService("notification") as unknown;
  return service !== null && typeof service === "object" && "notify" in service
    ? (service as NotificationServiceLike)
    : undefined;
}

async function reconcileScheduledTasks(store: AlphaAppsStore, runtime: AgentRuntimeLike | undefined, timeZone: string): Promise<void> {
  const tasksApi = scheduledTasksOf(runtime);
  if (tasksApi === undefined) return;
  try {
    const rows = await tasksApi.list({ ownerVisibleOnly: true });
    store.reconcileAgentTasks(rows, timeZone);
  } catch {
    return;
  }
}

function dueInstant(item: ReminderItemRecord | undefined, timeZone: string): number | null {
  return item === undefined || item.dueDate === null ? null : civilToEpochMs(item.dueDate, item.dueMinute, timeZone);
}

const unkeyed = { tag: "Unkeyed" } as const;

/** Whether a reminder's change took effect: its task now follows it, so the next reconcile keeps what was done. */
interface Followed {
  readonly item: ReminderItemRecord | undefined;
  readonly followed: boolean;
}

async function answered(tasksApi: ScheduledTasksApi, taskId: string, request: VerbRequest, restsAt: string): Promise<"applied" | "gone" | "refused"> {
  try {
    const result = await tasksApi.applyVerb(taskId, request, unkeyed);
    if (result.kind === "applied") return "applied";
    if (result.kind === "notFound") return "gone";
    const task = await tasksApi.get(taskId);
    if (task === undefined || task.status === "Dismissed") return "gone";
    return task.status === restsAt ? "applied" : "refused";
  } catch {
    return "refused";
  }
}

async function makeTask(store: AlphaAppsStore, tasksApi: ScheduledTasksApi, item: ReminderItemRecord, fireAtMs: number): Promise<ReminderItemRecord> {
  try {
    const created = await tasksApi.create({
      kind: "personal-assistant.reminder",
      ownerVisible: true,
      promptInstructions: item.title,
      trigger: { kind: "once", atIso: new Date(fireAtMs).toISOString() },
      metadata: { title: item.title, body: item.notes, alphaReminderId: item.id, listId: item.listId, priority: item.priority },
    });
    return store.updateItem(item.id, { agentTaskId: created.task.taskId }) ?? item;
  } catch {
    return store.updateItem(item.id, { agentTaskId: null }) ?? item;
  }
}

/** Bring the reminder's scheduled task in line with what was done to it, from `before` to `after` (undefined once deleted). */
async function followTask(
  store: AlphaAppsStore, runtime: AgentRuntimeLike | undefined, before: ReminderItemRecord | undefined, after: ReminderItemRecord | undefined, timeZone: string,
  schedule = true,
): Promise<Followed> {
  const tasksApi = scheduledTasksOf(runtime);
  const taskId = after?.agentTaskId ?? before?.agentTaskId ?? null;
  if (tasksApi === undefined) return { item: after, followed: true };
  const fireAtMs = schedule ? dueInstant(after, timeZone) : null;
  const steps = taskSteps(after !== undefined, fireAtMs !== null, after?.completed ?? false, before?.completed ?? false,
    before !== undefined && fireAtMs !== dueInstant(before, timeZone), taskId !== null);
  for (const step of steps) {
    if (step === "MakeTask" && after !== undefined && fireAtMs !== null) return { item: await makeTask(store, tasksApi, after, fireAtMs), followed: true };
    if (taskId === null) break;
    if (step === "DismissTask") {
      const detached = after === undefined ? undefined : store.updateItem(after.id, { agentTaskId: null }) ?? after;
      if ((await answered(tasksApi, taskId, { kind: "verb", verb: { tag: "Dismiss" } }, "Dismissed")) === "refused") {
        return { item: after === undefined ? undefined : store.updateItem(after.id, { agentTaskId: taskId }) ?? after, followed: false };
      }
      return { item: detached, followed: true };
    }
    if (step === "CompleteTask") {
      return { item: after, followed: (await answered(tasksApi, taskId, { kind: "verb", verb: { tag: "Complete" } }, "Completed")) !== "refused" };
    }
    const request: VerbRequest = step === "ReopenTask"
      ? { kind: "verb", verb: { tag: "Reopen" } }
      : { kind: "edit", edit: { trigger: { kind: "once", atIso: new Date(fireAtMs ?? 0).toISOString() } } };
    const answer = await answered(tasksApi, taskId, request, "Scheduled");
    if (answer !== "applied" && after !== undefined && fireAtMs !== null) {
      const detached = store.updateItem(after.id, { agentTaskId: null }) ?? after;
      if (answer === "refused" && (await answered(tasksApi, taskId, { kind: "verb", verb: { tag: "Dismiss" } }, "Dismissed")) === "refused") {
        return { item: store.updateItem(after.id, { agentTaskId: taskId }) ?? after, followed: false };
      }
      return { item: await makeTask(store, tasksApi, detached, fireAtMs), followed: true };
    }
  }
  return { item: after, followed: true };
}

/** Drop the completed task before reopening a reminder without an alert. */
async function detachCompletedTask(store: AlphaAppsStore, runtime: AgentRuntimeLike | undefined, before: ReminderItemRecord, timeZone: string): Promise<Followed> {
  if (before.agentTaskId === null) return { item: before, followed: true };
  if (scheduledTasksOf(runtime) === undefined) return { item: before, followed: false };
  return followTask(store, runtime, before, before, timeZone, false);
}

async function snoozeMirroredTask(runtime: AgentRuntimeLike | undefined, agentTaskId: string | null, untilMs: number): Promise<void> {
  if (agentTaskId === null) return;
  const tasksApi = scheduledTasksOf(runtime);
  if (tasksApi === undefined) return;
  await answered(tasksApi, agentTaskId, { kind: "verb", verb: { tag: "SnoozeUntil", until: untilMs } }, "Scheduled");
}

async function notifyReminder(runtime: AgentRuntimeLike | undefined, title: string, body: string, itemId: string): Promise<void> {
  const notifier = notificationsOf(runtime);
  if (notifier === undefined) return;
  try {
    await notifier.notify({
      title, body, category: "reminder", source: "alpha-apps", groupKey: `alpha-reminder:${itemId}`,
      data: { reminderId: itemId },
    });
  } catch {
    return;
  }
}

const weekdayNumbers = new Map(Object.entries({
  sunday: 0, monday: 1, tuesday: 2, wednesday: 3, thursday: 4, friday: 5, saturday: 6,
  sun: 0, mon: 1, tue: 2, tues: 2, wed: 3, thu: 4, thur: 4, thurs: 4, fri: 5, sat: 6,
}));

const monthNumbers = new Map(Object.entries({
  january: 1, february: 2, march: 3, april: 4, may: 5, june: 6, july: 7, august: 8, september: 9, october: 10, november: 11, december: 12,
  jan: 1, feb: 2, mar: 3, apr: 4, jun: 6, jul: 7, aug: 8, sep: 9, sept: 9, oct: 10, nov: 11, dec: 12,
}));

const weekdayNames = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"] as const;

function weekdayOf(date: string): number {
  const parsed = parseCivilDate(date);
  return parsed === undefined ? 0 : new Date(Date.UTC(parsed.year, parsed.month - 1, parsed.day)).getUTCDay();
}

/** The civil date of `month` and `day` in `year`, or of the first year from `today`'s on that has it ahead when no year is given. */
function monthDay(month: number | undefined, day: number, year: number | undefined, today: string): string | undefined {
  if (month === undefined) return undefined;
  const dated = (inYear: number) => `${String(inYear).padStart(4, "0")}-${String(month).padStart(2, "0")}-${String(day).padStart(2, "0")}`;
  if (year !== undefined) return parseCivilDate(dated(year)) === undefined ? undefined : dated(year);
  const thisYear = Number(today.slice(0, 4));
  return [thisYear, thisYear + 1, thisYear + 2, thisYear + 3, thisYear + 4].map(dated).find((date) => parseCivilDate(date) !== undefined && date >= today);
}

/**
 * The civil date the model named, in the owner's zone: YYYY-MM-DD or an instant that starts with one, today, tonight,
 * tomorrow, next week, a weekday (the next such day, today included; with next, never today), or a month and day with
 * or without a year (the next such date). Undefined for anything else, which no date is guessed from.
 */
function readDueDate(raw: string, nowMs: number, timeZone: string): string | undefined {
  const today = todayCivilDate(nowMs, timeZone);
  const said = raw.trim().toLowerCase().replace(/^(?:on|this|coming)\s+/u, "").replace(/[.,]/gu, " ").replace(/\s+/gu, " ").trim();
  if (said === "today" || said === "tonight") return today;
  if (said === "tomorrow") return addCivilDays(today, 1);
  if (said === "next week") return addCivilDays(today, 7);
  if (parseCivilDate(said) !== undefined) return said;
  if (/^\d{4}-\d{2}-\d{2}t/u.test(said)) {
    const instant = Date.parse(raw.trim());
    return Number.isFinite(instant) ? todayCivilDate(instant, timeZone) : undefined;
  }
  const weekday = /^(next )?([a-z]+)$/u.exec(said);
  const dayNumber = weekday === null ? undefined : weekdayNumbers.get(weekday[2] ?? "");
  if (weekday !== null && dayNumber !== undefined) {
    const ahead = (dayNumber - weekdayOf(today) + 7) % 7;
    return addCivilDays(today, ahead === 0 && weekday[1] !== undefined ? 7 : ahead);
  }
  const named = /^([a-z]+) (\d{1,2})(?:st|nd|rd|th)?(?: (\d{4}))?$/u.exec(said) ?? undefined;
  if (named !== undefined) return monthDay(monthNumbers.get(named[1] ?? ""), Number(named[2]), named[3] === undefined ? undefined : Number(named[3]), today);
  const dayFirst = /^(\d{1,2})(?:st|nd|rd|th)?(?: of)? ([a-z]+)(?: (\d{4}))?$/u.exec(said) ?? undefined;
  if (dayFirst !== undefined) return monthDay(monthNumbers.get(dayFirst[2] ?? ""), Number(dayFirst[1]), dayFirst[3] === undefined ? undefined : Number(dayFirst[3]), today);
  return undefined;
}

function extractIsoDueMinute(raw: string, timeZone: string): number | undefined {
  if (!/[T ]\d{1,2}:\d{2}/.test(raw)) return undefined;
  const parsed = Date.parse(raw);
  if (!Number.isFinite(parsed)) return undefined;
  try {
    const parts = new Intl.DateTimeFormat("en-US", {
      timeZone, hourCycle: "h23", hour: "2-digit", minute: "2-digit",
    }).formatToParts(new Date(parsed));
    const hour = Number(parts.find((part) => part.type === "hour")?.value);
    const minute = Number(parts.find((part) => part.type === "minute")?.value);
    if (!Number.isFinite(hour) || !Number.isFinite(minute)) return undefined;
    return (hour % 24) * 60 + minute;
  } catch {
    return undefined;
  }
}

function parseDueDateParam(params: Record<string, unknown>, nowMs: number, timeZone: string): string | null | undefined {
  if (params.dueDate === null) return null;
  const raw = readString(params, "dueDate") ?? readString(params, "due");
  return raw === undefined ? undefined : readDueDate(raw, nowMs, timeZone);
}

/** What a call gave as its due date when that is no date this reads, so the call is refused and nothing is saved without its date. */
function unreadDueDate(params: Record<string, unknown>, nowMs: number, timeZone: string): string | undefined {
  const raw = readString(params, "dueDate") ?? readString(params, "due");
  return raw === undefined || readDueDate(raw, nowMs, timeZone) !== undefined ? undefined : raw;
}

const unreadDate = (unread: string) =>
  ({ success: false, text: `"${unread}" is not a date this can read, so nothing was saved. Give dueDate as YYYY-MM-DD, today, tomorrow, a weekday name, or a month and day.` });

/** The day a time given with no date falls on: today while that time is still ahead, else tomorrow. */
function nextDayAt(dueMinute: number, nowMs: number, timeZone: string): string {
  const today = todayCivilDate(nowMs, timeZone);
  return (civilToEpochMs(today, dueMinute, timeZone) ?? 0) > nowMs ? today : addCivilDays(today, 1);
}

function parseDueMinuteParam(params: Record<string, unknown>, timeZone?: string): number | null | undefined {
  const timeStr = readString(params, "dueTime") ?? readString(params, "time");
  if (timeStr !== undefined) {
    const match = /^(\d{1,2})(?::(\d{2}))?\s*(am|pm)?$/i.exec(timeStr);
    if (match === null) return undefined;
    let hour = Number(match[1]);
    const minute = match[2] !== undefined ? Number(match[2]) : 0;
    const meridiem = match[3]?.toLowerCase();
    if (meridiem !== undefined && (hour < 1 || hour > 12)) return undefined;
    if (meridiem === "pm" && hour < 12) hour += 12;
    if (meridiem === "am" && hour === 12) hour = 0;
    if (hour > 23 || minute > 59) return undefined;
    return hour * 60 + minute;
  }
  if (params.dueTime === null || params.dueMinute === null) return null;
  const num = readNumber(params, "dueMinute");
  if (num !== undefined) return Math.max(0, Math.min(1439, Math.trunc(num)));
  const rawDate = readString(params, "dueDate") ?? readString(params, "due");
  if (rawDate !== undefined && timeZone !== undefined) return extractIsoDueMinute(rawDate, timeZone);
  return undefined;
}

function groundedDueMinute(message: Memory, title: string, proposed: number | null | undefined): number | null | undefined {
  if (typeof proposed !== "number" || wordsGiveAClock(title)) return proposed;
  const stored = incomingMessagePersistenceSnapshot(message);
  const words = stored === undefined ? extractUserText(unwrapUserMessageText(message)) : unwrapUserMessageText(stored);
  if (zoneNamedIn(words).kind !== "none") return proposed;
  const timing = windowWordsOf(words);
  const [statement] = timing.starts;
  const clock = timing.read && timing.starts.length === 1 && timing.ends.length === 0 && statement?.clocks.length === 1 ? statement.clocks[0] : undefined;
  return statedReminderMinute(proposed, clock === undefined ? { tag: "NoReminderClock" } : { tag: "ExactReminderClock", hour: clock.hour, minute: clock.minute });
}

function availableListNames(store: AlphaAppsStore): string {
  return store.getReminders().lists.map((list) => `"${list.name}"`).join(", ");
}

function validateDueParams(params: Record<string, unknown>, dueDate: string | null | undefined, dueMinute: number | null | undefined, effectiveDueDate: string | null): string | undefined {
  const dateProvided = (params.dueDate !== undefined && params.dueDate !== null) || (params.due !== undefined && params.due !== null);
  if (dateProvided && dueDate === undefined) {
    return "Could not understand dueDate. Pass YYYY-MM-DD, today, tomorrow, or an ISO date.";
  }
  const timeProvided = (params.dueMinute !== undefined && params.dueMinute !== null)
    || (params.dueTime !== undefined && params.dueTime !== null)
    || (params.time !== undefined && params.time !== null);
  if (timeProvided && dueMinute === undefined) {
    return "Could not understand due time. Pass dueMinute (0-1439) or HH:MM.";
  }
  if (dueMinute !== undefined && dueMinute !== null && effectiveDueDate === null) {
    return "A reminder with a due time also needs a dueDate (YYYY-MM-DD, today, or tomorrow).";
  }
  return undefined;
}

function parseSubtasksParam(value: unknown): ReminderSubtaskRecord[] | undefined {
  if (!Array.isArray(value)) return undefined;
  const result: ReminderSubtaskRecord[] = [];
  for (let i = 0; i < value.length; i += 1) {
    const entry: unknown = value[i];
    if (typeof entry === "string" && entry.trim() !== "") {
      result.push({ id: `sub-${randomUUID().slice(0, 8)}`, title: entry.trim(), done: false });
    } else if (typeof entry === "object" && entry !== null) {
      const rec = asRecord(entry);
      const title = readString(rec, "title");
      if (title !== undefined) {
        result.push({ id: readString(rec, "id") ?? `sub-${randomUUID().slice(0, 8)}`, title, done: readBoolean(rec, "done") ?? false });
      }
    }
  }
  return result;
}

function findListId(store: AlphaAppsStore, params: Record<string, unknown>): string | undefined {
  const snapshot = store.getReminders();
  const explicitId = readString(params, "listId");
  if (explicitId !== undefined) return snapshot.lists.find((list) => list.id === explicitId)?.id;
  const listName = readString(params, "listName") ?? readString(params, "list");
  if (listName !== undefined) {
    const lower = listName.toLowerCase();
    return snapshot.lists.find((list) => list.id.toLowerCase() === lower || list.name.toLowerCase() === lower)?.id;
  }
  return undefined;
}

function resolveListId(store: AlphaAppsStore, params: Record<string, unknown>): string {
  return findListId(store, params) ?? DEFAULT_LIST_ID;
}

function taskAnswer(store: AlphaAppsStore, { item, followed }: Followed) {
  return followed ? { status: 200, body: { item, snapshot: store.getReminders() } } : { status: 409, body: { error: "scheduled_task_kept" } };
}

/** The revision a request says it reviewed: undefined when it names none, null when what it names is no revision. */
function expectedRevisionOf(body: Record<string, unknown>): number | null | undefined {
  if (body.expectedRevision === undefined) return undefined;
  const revision = readNumber(body, "expectedRevision");
  return revision !== undefined && Number.isSafeInteger(revision) && revision >= 1 ? revision : null;
}

function itemNamed(store: AlphaAppsStore, id: string | undefined): ReminderItemRecord | undefined {
  return store.getReminders().items.find((item) => item.id === id);
}

async function deleteListFollowingTasks(store: AlphaAppsStore, runtime: AgentRuntimeLike | undefined, listId: string, mode: "cascade" | "reassign", timeZone: string) {
  if (mode === "cascade" && listId !== DEFAULT_LIST_ID) {
    for (const item of store.getReminders().items.filter((entry) => entry.listId === listId)) {
      if (!(await followTask(store, runtime, item, undefined, timeZone)).followed) return { removed: undefined, followed: false };
    }
  }
  return { removed: store.deleteList(listId, mode), followed: true };
}

type ReminderTargetResult =
  | { readonly kind: "found"; readonly item: ReminderItemRecord }
  | { readonly kind: "ambiguous"; readonly query: string; readonly matches: readonly ReminderItemRecord[] }
  | { readonly kind: "missing" };

const itemOps = ["complete", "reopen", "snooze", "flag", "move", "delete", "add_subtask", "toggle_subtask", "update"] as const;

/** An op of REMINDERS_MANAGE that acts on one existing reminder. */
type ItemOp = (typeof itemOps)[number];

function isItemOp(op: string): op is ItemOp {
  return itemOps.some((itemOp) => itemOp === op);
}

function findReminderTarget(store: AlphaAppsStore, params: Record<string, unknown>, op: ItemOp): ReminderTargetResult {
  const { items } = store.getReminders();
  const id = readString(params, "id") ?? readString(params, "itemId");
  if (id !== undefined) {
    const found = items.find((item) => item.id === id);
    return found !== undefined ? { kind: "found", item: found } : { kind: "missing" };
  }
  const rawTitle = readString(params, "title") ?? readString(params, "query");
  if (rawTitle === undefined) return { kind: "missing" };
  const lower = rawTitle.toLowerCase();
  const exact = items.filter((item) => item.title.toLowerCase() === lower);
  const matching = exact.length > 0 ? exact : items.filter((item) => item.title.toLowerCase().includes(lower));
  const preferred = matching.filter((item) => item.completed === (op === "reopen"));
  const matches = preferred.length > 0 ? preferred : matching;
  if (matches.length > 1) return { kind: "ambiguous", query: rawTitle, matches };
  const [item] = matches;
  return item === undefined ? { kind: "missing" } : { kind: "found", item };
}

function isItemOverdue(item: ReminderItemRecord, nowMs: number, timeZone: string): boolean {
  if (item.completed || item.dueDate === null) return false;
  const today = todayCivilDate(nowMs, timeZone);
  if (item.dueDate < today) return true;
  if (item.dueDate > today || item.dueMinute === null) return false;
  const dueMs = civilToEpochMs(item.dueDate, item.dueMinute, timeZone);
  return dueMs !== null && dueMs < nowMs;
}

function formatDueSummary(item: ReminderItemRecord, nowMs: number, timeZone: string): string {
  const state = item.completed ? "completed" : isItemOverdue(item, nowMs, timeZone) ? "overdue" : "pending";
  if (item.dueDate === null) return ` (${state}, no due time)`;
  const day = `${weekdayNames[weekdayOf(item.dueDate)] ?? ""} ${item.dueDate}`;
  if (item.dueMinute === null) return ` due ${day} (${timeZone}; ${state})`;
  const hour = Math.floor(item.dueMinute / 60);
  const minute = item.dueMinute % 60;
  const suffix = hour >= 12 ? "PM" : "AM";
  const displayHour = hour % 12 === 0 ? 12 : hour % 12;
  return ` due ${day} ${displayHour}:${String(minute).padStart(2, "0")} ${suffix} (${timeZone}; ${state})`;
}

function queryReminders(store: AlphaAppsStore, params: Record<string, unknown>, timeZone: string): readonly ReminderItemRecord[] {
  const snapshot = store.getReminders();
  const nowMs = store.now();
  const today = todayCivilDate(nowMs, timeZone);
  const view = (readString(params, "view") ?? readString(params, "filter") ?? "all").toLowerCase();
  const search = readString(params, "query")?.toLowerCase();
  const listName = readString(params, "listId") ?? readString(params, "list") ?? readString(params, "listName");
  const matchedList = listName === undefined
    ? undefined
    : snapshot.lists.find((l) => l.id === listName || l.name.toLowerCase() === listName.toLowerCase());
  if (listName !== undefined && matchedList === undefined) return [];
  return snapshot.items.filter((item) => {
    if (matchedList !== undefined && item.listId !== matchedList.id) return false;
    if (search !== undefined && !item.title.toLowerCase().includes(search) && !item.notes.toLowerCase().includes(search)) return false;
    if (view === "completed") return item.completed;
    if (item.completed) return false;
    if (view === "overdue") return isItemOverdue(item, nowMs, timeZone);
    if (view === "today") return reminderDueToday(item.dueDate ?? "", today);
    if (view === "scheduled") return item.dueDate !== null;
    if (view === "flagged") return item.flagged;
    return true;
  });
}

async function handleListOp(
  store: AlphaAppsStore,
  runtime: AgentRuntimeLike | undefined,
  timeZone: string,
  op: string,
  params: Record<string, unknown>,
  message: Memory,
  gate: DestructiveActionGate,
) {
  if (op === "create_list") {
    const name = readString(params, "name") ?? readString(params, "listName") ?? readString(params, "title");
    if (name === undefined) return { success: false, text: "Please provide a name for the new reminder list." };
    const list = store.createList({ name, color: normalizeListColor(params.color), icon: normalizeListIcon(params.icon) });
    return { success: true, text: `Created list "${list.name}".`, data: { op, list } };
  }
  const targetId = findListId(store, params);
  if (targetId === undefined) return { success: false, text: "Reminder list not found." };
  if (op === "rename_list") {
    const name = readString(params, "newName") ?? readString(params, "name");
    if (name === undefined) return { success: false, text: "Please provide the new list name." };
    const updated = store.updateList(targetId, { name, color: parseListColor(params.color), icon: parseListIcon(params.icon) });
    if (updated === undefined) return { success: false, text: "Reminder list not found." };
    return { success: true, text: `Renamed list to "${updated.name}".`, data: { op, list: updated } };
  }
  const mode = readString(params, "mode") === "cascade" ? "cascade" : "reassign";
  if (targetId !== DEFAULT_LIST_ID) {
    const targetList = store.getReminders().lists.find((list) => list.id === targetId);
    const blocked = gate.requireConfirmation({
      message,
      params,
      action: "REMINDERS_MANAGE",
      op,
      targetKey: `delete_list:${targetId}:${mode}`,
      summary: `deleting the reminder list "${targetList?.name ?? targetId}"`,
      nowMs: store.now(),
      targets: { listId: targetId, mode },
    });
    if (blocked !== undefined) return blocked;
  }
  const { removed, followed } = await deleteListFollowingTasks(store, runtime, targetId, mode, timeZone);
  if (!followed) return { success: false, text: "A reminder in that list kept its scheduled task, so the list was not deleted." };
  if (removed === undefined) return { success: false, text: "Cannot delete that reminder list." };
  return { success: true, text: `Deleted list "${removed.name}".`, data: { op, list: removed } };
}

const readOps = new Set(["list", "query"]);

/** An applied effect receipt, in eliza's receipt contract, for the reminder or list a write changed. */
function appliedReceipt(op: string, resource: { readonly kind: string; readonly id: string; readonly version?: string }, atMs: number) {
  const at = new Date(atMs).toISOString();
  return {
    receiptId: `alpha-reminders-receipt-v1:${op}:${resource.id}:${resource.version ?? ""}:${atMs}`,
    operation: `alpha.reminder.${op}`,
    resource,
    artifacts: [],
    idempotency: { key: null, replayed: false },
    observedAt: at,
    outcome: "applied" as const,
    commit: { kind: "durable" as const, id: resource.id, committedAt: at },
  };
}

function withReceipt<R extends { readonly success: boolean; readonly data?: unknown }>(result: R, atMs: number) {
  const data = asRecord(result.data);
  const op = readString(data, "op");
  if (!result.success || op === undefined || readOps.has(op)) return result;
  const item = asRecord(data.item);
  const list = asRecord(data.list);
  const itemId = readString(item, "id");
  const listId = readString(list, "id");
  const resource = itemId !== undefined
    ? { kind: "alpha.reminder", id: itemId, version: String(readNumber(item, "revision") ?? 0) }
    : listId !== undefined ? { kind: "alpha.reminder-list", id: listId } : undefined;
  return resource === undefined ? result : { ...result, effectReceipts: [appliedReceipt(op, resource, atMs)] };
}

async function handleRemindersManage(
  store: AlphaAppsStore, runtime: AgentRuntimeLike | undefined, timeZone: string,
  params: Record<string, unknown>, message: Memory, gate: DestructiveActionGate,
) {
  await reconcileScheduledTasks(store, runtime, timeZone);
  const op = (readString(params, "op") ?? readString(params, "action") ?? "list").toLowerCase();
  if (op === "create_list" || op === "rename_list" || op === "delete_list") return handleListOp(store, runtime, timeZone, op, params, message, gate);
  if (op === "list" || op === "query") {
    const listFilter = readString(params, "listId") ?? readString(params, "list") ?? readString(params, "listName");
    if (listFilter !== undefined && findListId(store, params) === undefined) {
      return {
        success: false,
        text: `Reminder list "${listFilter}" not found. Available lists: ${availableListNames(store)}.`,
        data: { op, items: [], lists: store.getReminders().lists, readOnlyOperation: true },
      };
    }
    const items = queryReminders(store, params, timeZone);
    const nowMs = store.now();
    const lines = items.map((item) => `- ${item.title}${formatDueSummary(item, nowMs, timeZone)}${item.flagged ? " [flagged]" : ""}${item.priority !== "none" ? ` [${item.priority}]` : ""} (${item.id})`);
    return { success: true, text: lines.length === 0 ? "No matching reminders." : `Reminders:\n${lines.join("\n")}`, data: { op, items, lists: store.getReminders().lists, readOnlyOperation: true } };
  }
  if (op === "create") {
    const title = readString(params, "title");
    if (title === undefined) return { success: false, text: "A reminder needs a title, and the owner gave none, so nothing was saved. Show the New Reminder view with VIEWS for the owner to fill in, and never make a title up." };
    const hasListParam = params.listId !== undefined || params.listName !== undefined || params.list !== undefined;
    const listId = hasListParam ? findListId(store, params) : resolveListId(store, params);
    if (hasListParam && listId === undefined) {
      return { success: false, text: `Reminder list not found. Available lists: ${availableListNames(store)}.` };
    }
    const unread = unreadDueDate(params, store.now(), timeZone);
    if (unread !== undefined) return unreadDate(unread);
    const dueMinute = groundedDueMinute(message, title, parseDueMinuteParam(params, timeZone));
    const dueDate = parseDueDateParam(params, store.now(), timeZone) ?? (typeof dueMinute === "number" ? nextDayAt(dueMinute, store.now(), timeZone) : null);
    const dueError = validateDueParams(params, dueDate, dueMinute, dueDate);
    if (dueError !== undefined) return { success: false, text: dueError };
    const alertMinutes = dueDate === null
      ? null
      : params.alertMinutes === null
        ? null
        : (readNumber(params, "alertMinutes") ?? 0);
    const created = store.createItem({
      listId: listId ?? DEFAULT_LIST_ID,
      title,
      notes: readRawString(params, "notes") ?? "",
      dueDate,
      dueMinute: dueMinute ?? null,
      alertMinutes,
      recurrence: normalizeRecurrence(params.recurrence),
      priority: normalizePriority(params.priority),
      flagged: readBoolean(params, "flagged") ?? false,
      subtasks: parseSubtasksParam(params.subtasks) ?? [],
    });
    const mirrored = (await followTask(store, runtime, undefined, created, timeZone)).item ?? created;
    return { success: true, turnComplete: true, text: `Added reminder "${mirrored.title}"${formatDueSummary(mirrored, store.now(), timeZone)}.`, data: { op, item: mirrored } };
  }
  if (!isItemOp(op)) {
    return { success: false, text: `Unknown reminders action "${op}".` };
  }
  const targetResult = findReminderTarget(store, params, op);
  if (targetResult.kind === "missing") return { success: false, text: "No matching reminder found." };
  if (targetResult.kind === "ambiguous") {
    const choices = targetResult.matches.slice(0, 5).map((item) => `"${item.title}" (${item.id})`).join(", ");
    return { success: false, text: `Multiple reminders match "${targetResult.query}": ${choices}. Specify the reminder id.` };
  }
  const target = targetResult.item;
  if (op === "complete") {
    const completed = store.completeItem(target.id, timeZone);
    if (completed === undefined) return { success: false, text: "Reminder not found." };
    const { item = completed.item, followed } = await followTask(store, runtime, target, completed.item, timeZone);
    if (!followed) return { success: false, text: `"${target.title}" kept its scheduled task, so it will not stay completed.`, data: { op, item } };
    const nextItem = completed.nextItem === null ? null : item;
    return {
      success: true,
      turnComplete: true,
      text: nextItem === null ? `Completed "${target.title}".` : `Completed "${target.title}" and scheduled next occurrence on ${nextItem.dueDate}.`,
      data: { op, item, nextItem },
    };
  }
  if (op === "reopen") {
    const reopenedItem = store.reopenItem(target.id);
    if (reopenedItem === undefined) return { success: false, text: "Reminder not found." };
    const { item: reopened, followed } = await followTask(store, runtime, target, reopenedItem, timeZone);
    if (!followed) return { success: false, text: `"${target.title}" kept its completed scheduled task, so it will not stay reopened.`, data: { op, item: reopened } };
    return { success: true, turnComplete: true, text: `Reopened "${target.title}".`, data: { op, item: reopened } };
  }
  if (op === "snooze") {
    const snoozed = store.snoozeItem(target.id, { minutes: readNumber(params, "minutes") ?? 10, untilMs: readNumber(params, "untilMs") });
    if (snoozed !== undefined) {
      if (snoozed.snoozedUntilMs !== null) {
        await snoozeMirroredTask(runtime, snoozed.agentTaskId, snoozed.snoozedUntilMs);
      }
      await notifyReminder(runtime, `Snoozed: ${snoozed.title}`, "Reminder snoozed.", snoozed.id);
    }
    return { success: true, turnComplete: true, text: `Snoozed "${target.title}".`, data: { op, item: snoozed } };
  }
  if (op === "flag") {
    const flagged = readBoolean(params, "flagged") ?? !target.flagged;
    const updated = store.updateItem(target.id, { flagged });
    return { success: true, turnComplete: true, text: `${flagged ? "Flagged" : "Unflagged"} "${target.title}".`, data: { op, item: updated } };
  }
  if (op === "move") {
    const listId = findListId(store, params);
    if (listId === undefined) return { success: false, text: `Reminder list not found. Available lists: ${availableListNames(store)}.` };
    const destination = store.getReminders().lists.find((list) => list.id === listId);
    const updated = store.updateItem(target.id, { listId });
    return { success: true, turnComplete: true, text: `Moved "${target.title}" to "${destination?.name ?? listId}".`, data: { op, item: updated } };
  }
  if (op === "delete") {
    const blocked = gate.requireConfirmation({
      message,
      params,
      action: "REMINDERS_MANAGE",
      op,
      targetKey: `delete:${target.id}`,
      summary: `deleting the reminder "${target.title}"`,
      nowMs: store.now(),
      targets: [target.id],
    });
    if (blocked !== undefined) return blocked;
    if (!(await followTask(store, runtime, target, undefined, timeZone)).followed) {
      return { success: false, text: `"${target.title}" kept its scheduled task, so it was not deleted.`, data: { op, item: target } };
    }
    const removed = store.deleteItem(target.id);
    return { success: true, text: `Deleted reminder "${target.title}".`, data: { op, item: removed } };
  }
  if (op === "add_subtask") {
    const subTitle = readString(params, "subtaskTitle") ?? readString(params, "subtask");
    if (subTitle === undefined) return { success: false, text: "Please specify a subtask title." };
    const subtasks = [...target.subtasks, { id: `sub-${randomUUID().slice(0, 8)}`, title: subTitle, done: false }];
    const updated = store.updateItem(target.id, { subtasks });
    return { success: true, text: `Added subtask "${subTitle}" to "${target.title}".`, data: { op, item: updated } };
  }
  if (op === "toggle_subtask") {
    const subId = readString(params, "subtaskId");
    const rawSubTitle = readString(params, "subtaskTitle") ?? readString(params, "subtask");
    const subTitle = rawSubTitle?.toLowerCase();
    if (subId === undefined && subTitle === undefined) return { success: false, text: "Please specify a subtask to toggle." };
    const matches = subId !== undefined
      ? target.subtasks.filter((sub) => sub.id === subId)
      : (() => {
        const exact = target.subtasks.filter((sub) => sub.title.toLowerCase() === subTitle);
        return exact.length > 0 ? exact : target.subtasks.filter((sub) => sub.title.toLowerCase().includes(subTitle ?? ""));
      })();
    if (matches.length === 0) return { success: false, text: "No matching subtask found." };
    if (matches.length > 1) {
      const choices = matches.slice(0, 5).map((sub) => `"${sub.title}" (${sub.id})`).join(", ");
      return { success: false, text: `Multiple subtasks match "${rawSubTitle ?? subId ?? ""}": ${choices}. Specify subtaskId.` };
    }
    const chosen = matches[0];
    const subtasks = target.subtasks.map((sub) => (sub.id === chosen.id ? { ...sub, done: !sub.done } : sub));
    const updated = store.updateItem(target.id, { subtasks });
    return { success: true, text: `Updated subtask "${chosen.title}" on "${target.title}".`, data: { op, item: updated } };
  }
  const hasListParam = params.listId !== undefined || params.listName !== undefined || params.list !== undefined;
  const targetListId = hasListParam ? findListId(store, params) : undefined;
  if (hasListParam && targetListId === undefined) return { success: false, text: `Reminder list not found. Available lists: ${availableListNames(store)}.` };
  const unread = unreadDueDate(params, store.now(), timeZone);
  if (unread !== undefined) return unreadDate(unread);
  const dueMinute = groundedDueMinute(message, readString(params, "newTitle") ?? target.title, parseDueMinuteParam(params, timeZone));
  const named = parseDueDateParam(params, store.now(), timeZone);
  const dueDate = named === undefined && target.dueDate === null && typeof dueMinute === "number" ? nextDayAt(dueMinute, store.now(), timeZone) : named;
  const nextDueDate = dueDate === undefined ? target.dueDate : dueDate;
  const dueError = validateDueParams(params, dueDate, dueMinute, nextDueDate);
  if (dueError !== undefined) return { success: false, text: dueError };
  const explicitAlertMinutes = params.alertMinutes === null ? null : readNumber(params, "alertMinutes");
  const alertMinutes = explicitAlertMinutes !== undefined
    ? explicitAlertMinutes
    : target.dueDate === null && nextDueDate !== null && target.alertMinutes === null
      ? 0
      : undefined;
  const recurrence = params.recurrence === undefined ? undefined : normalizeRecurrence(params.recurrence, target.recurrence);
  const timingChanged = (dueDate !== undefined && dueDate !== target.dueDate)
    || (dueMinute !== undefined && dueMinute !== target.dueMinute)
    || (alertMinutes !== undefined && alertMinutes !== target.alertMinutes)
    || (recurrence !== undefined && recurrence !== target.recurrence);
  const updated = store.updateItem(target.id, {
    title: readString(params, "newTitle"),
    notes: readRawString(params, "notes"),
    dueDate,
    dueMinute,
    alertMinutes,
    recurrence,
    ...(timingChanged ? { snoozedUntilMs: null, notifiedAtMs: null } : {}),
    priority: params.priority === undefined ? undefined : normalizePriority(params.priority, target.priority),
    flagged: readBoolean(params, "flagged"),
    listId: targetListId,
    subtasks: parseSubtasksParam(params.subtasks),
  });
  if (updated === undefined) return { success: false, text: "Reminder not found." };
  const { item: mirrored, followed } = await followTask(store, runtime, target, updated, timeZone);
  if (!followed) return { success: false, text: `"${target.title}" kept its scheduled task at the old time.`, data: { op, item: mirrored } };
  return { success: true, text: `Updated reminder "${mirrored?.title ?? target.title}".`, data: { op, item: mirrored } };
}

/** Alpha Reminders umbrella action (`REMINDERS_MANAGE`) bound to the shared store and runtime services. */
export function remindersAction(
  store: AlphaAppsStore,
  timeZone: string,
  gate: DestructiveActionGate = new DestructiveActionGate(),
): AgentAction {
  const action: AgentAction = {
    name: "REMINDERS_MANAGE",
    similes: ["MANAGE_REMINDERS", "ALPHA_REMINDERS", "REMINDER_LISTS"],
    description: "Primary tool for all reminders, to-dos, and task lists in the Alpha Reminders app (due reminders fire on time, custom lists, subtasks, flags, priorities, smart views). Prefer REMINDERS_MANAGE over OWNER_TODOS or OWNER_REMINDERS unless explicitly asked for follow-up escalation nudges or quiet hours. create saves the reminder at once from the title and time the owner gave, with no review, and answers with the day and time it is due: tell the owner those. When the owner asks for a new reminder and gives no title, show the New Reminder view with VIEWS instead of create. list with view=today answers what is due today.",
    parameters: [
      {
        name: "op", description: "Op.", required: true,
        schema: { type: "string", enum: ["list", "query", "create", "update", "complete", "reopen", "snooze", "flag", "move", "delete", "add_subtask", "toggle_subtask", "create_list", "rename_list", "delete_list"] },
      },
      { name: "title", description: "Title (create/target).", required: false, schema: { type: "string" } },
      { name: "id", description: "ID from a prior list call.", required: false, schema: { type: "string" } },
      { name: "newTitle", description: "New title (update).", required: false, schema: { type: "string" } },
      { name: "notes", description: "Notes.", required: false, schema: { type: "string" } },
      { name: "dueDate", description: "Due day, owner zone: YYYY-MM-DD, today, tomorrow, a weekday name (thursday), or month and day (december 10). Omit if no day was named so a dueTime uses the next occurrence.", required: false, schema: { type: "string" } },
      { name: "dueTime", description: "Owner's exact local clock time in 24-hour HH:MM (e.g. 17:00 for 5pm). Preferred over dueMinute. Without dueDate, uses the next occurrence.", required: false, schema: { type: "string" } },
      { name: "dueMinute", description: "Legacy local clock time as minutes since midnight (0-1439); prefer dueTime (HH:MM).", required: false, schema: { type: "integer", minimum: 0, maximum: 1439 } },
      { name: "alertMinutes", description: "Minutes before due to alert (0=at due, default 0 for dated; null=no alert).", required: false, schema: { anyOf: [{ type: "integer", minimum: 0, maximum: 1440 }, { type: "null" }] } },
      { name: "recurrence", description: "Repeat.", required: false, schema: { type: "string", enum: ["none", "daily", "weekdays", "weekends", "weekly", "biweekly", "monthly", "quarterly", "halfyearly", "yearly"] } },
      { name: "priority", description: "Priority.", required: false, schema: { type: "string", enum: ["none", "low", "medium", "high"] } },
      { name: "flagged", description: "Flagged.", required: false, schema: { type: "boolean" } },
      { name: "listName", description: "List name (create/list/move/rename_list/delete_list).", required: false, schema: { type: "string" } },
      { name: "listId", description: "List ID from a prior list call.", required: false, schema: { type: "string" } },
      { name: "name", description: "New name (create_list/rename_list).", required: false, schema: { type: "string" } },
      { name: "mode", description: "Delete list mode: reassign items to Reminders or cascade delete.", required: false, schema: { type: "string", enum: ["reassign", "cascade"] } },
      { name: "view", description: "Filter view. Today lists open reminders dated today. Use overdue for earlier reminders whose due time passed.", required: false, schema: { type: "string", enum: ["all", "today", "scheduled", "flagged", "overdue", "completed"] } },
      { name: "query", description: "Search text.", required: false, schema: { type: "string" } },
      { name: "minutes", description: "Snooze min.", required: false, schema: { type: "integer", minimum: 1 } },
      { name: "subtasks", description: "Subtask titles (create/update).", required: false, schema: { type: "array", items: { type: "string" } } },
      { name: "subtaskTitle", description: "Subtask (add/toggle).", required: false, schema: { type: "string" } },
      { name: "subtaskId", description: "Subtask ID (toggle_subtask).", required: false, schema: { type: "string" } },
      askFirstConfirmedParam(),
    ],
    validate: () => Promise.resolve(true),
    handler: async (runtime, message, _state, options) => {
      const params = asRecord(asRecord(options).parameters ?? asRecord(options));
      return withReceipt(await handleRemindersManage(store, runtime, timeZone, params, message, gate), store.now());
    },
  };
  showsApp(action, "reminders");
  return action;
}

/** Alpha Reminders context provider injecting overdue, today, flagged, custom list counts, and selected reminder context. */
export function remindersProvider(store: AlphaAppsStore, timeZone: string): AgentProvider {
  return {
    name: "ALPHA_REMINDERS_SUMMARY",
    description: "Overdue and due-today reminders, flagged items, custom reminder lists, and currently selected reminder context.",
    dynamic: true,
    get: async (runtime, message) => {
      await reconcileScheduledTasks(store, runtime, timeZone);
      const nowMs = store.now();
      const today = todayCivilDate(nowMs, timeZone);
      const snapshot = store.getReminders();
      const open = snapshot.items.filter((item) => !item.completed);
      const overdue = open.filter((item) => isItemOverdue(item, nowMs, timeZone));
      const dueToday = open.filter((item) => item.dueDate === today && !isItemOverdue(item, nowMs, timeZone));
      const flagged = open.filter((item) => item.flagged);
      const lines: string[] = [
        "# Alpha Reminders",
        `Open: ${open.length} | Overdue: ${overdue.length} | Due today: ${dueToday.length} | Flagged: ${flagged.length}`,
      ];
      if (overdue.length > 0) {
        lines.push("## Overdue");
        for (const item of overdue.slice(0, 8)) lines.push(`- [${item.id}] ${item.title}${formatDueSummary(item, nowMs, timeZone)}`);
      }
      if (dueToday.length > 0) {
        lines.push("## Due today");
        for (const item of dueToday.slice(0, 8)) lines.push(`- [${item.id}] ${item.title}${formatDueSummary(item, nowMs, timeZone)}`);
      }
      const later = open.filter((item) => !overdue.includes(item) && !dueToday.includes(item));
      if (later.length > 0) {
        lines.push("## Other open reminders");
        for (const item of later.slice(0, 8)) lines.push(`- [${item.id}] ${item.title}${formatDueSummary(item, nowMs, timeZone)}`);
      }
      lines.push("## Lists");
      for (const list of snapshot.lists) {
        const count = open.filter((item) => item.listId === list.id).length;
        lines.push(`- ${list.name} [${list.id}]: ${count} open`);
      }
      const turn = readTurnContext(message);
      const selected = asRecord(asRecord(turn?.observation).selectedObject);
      const selectedId = readString(selected, "id");
      const selectedItem = selectedId === undefined ? undefined : snapshot.items.find((item) => item.id === selectedId);
      if (selectedItem !== undefined) {
        lines.push(`Selected reminder: [${selectedItem.id}] ${selectedItem.title}${formatDueSummary(selectedItem, nowMs, timeZone)}`);
      }
      return {
        text: lines.join("\n"),
        values: {
          openCount: open.length,
          overdueCount: overdue.length,
          dueTodayCount: dueToday.length,
          flaggedCount: flagged.length,
          listCount: snapshot.lists.length,
        },
        data: {
          version: snapshot.version,
          overdueIds: overdue.slice(0, 8).map((item) => item.id),
          dueTodayIds: dueToday.slice(0, 8).map((item) => item.id),
          selectedId: selectedItem?.id ?? null,
        },
      };
    },
  };
}

function completeReminderRoute(store: AlphaAppsStore, runtime: AgentRuntimeLike | undefined, timeZone: string): AgentRoute {
  return {
    method: "POST",
    path: "/api/alpha/reminders/items/{id}/complete",
    handler: async (input) => {
      const id = input.parameters.get("id") ?? "";
      const before = itemNamed(store, id);
      const expectedRevision = expectedRevisionOf(asRecord(input.body));
      if (expectedRevision === null) return { status: 400, body: { error: "invalid_reminder_revision" } };
      if (expectedRevision !== undefined) {
        if (before === undefined) return { status: 404, body: { error: "reminder_not_found" } };
        if (before.revision !== expectedRevision || before.completed) return { status: 409, body: { error: "reminder_revision_changed" } };
      }
      const result = store.completeItem(id, timeZone);
      if (result === undefined) return { status: 404, body: { error: "reminder_not_found" } };
      const followed = await followTask(store, runtime, before, result.item, timeZone);
      if (!followed.followed) return taskAnswer(store, followed);
      return { status: 200, body: { item: followed.item, nextItem: result.nextItem === null ? null : followed.item, snapshot: store.getReminders() } };
    },
  };
}

/** HTTP routes under `/api/alpha/reminders` for bidirectional sync between Alpha Reminders UI and the resident agent. */
export function remindersRoutes(store: AlphaAppsStore, runtime: AgentRuntimeLike | undefined, timeZone: string): AgentRoute[] {
  const deleteAttempt = { key: "idempotencyKey", accepts: { kind: "pattern", pattern: reminderAttemptPattern } } as const;
  return [
    {
      method: "GET",
      path: "/api/alpha/reminders",
      handler: async () => {
        await reconcileScheduledTasks(store, runtime, timeZone);
        return { status: 200, body: store.getReminders() };
      },
    },
    {
      method: "POST",
      path: "/api/alpha/reminders/lists",
      handler: (input) => {
        const body = asRecord(input.body);
        const name = readString(body, "name");
        if (name === undefined) return { status: 400, body: { error: "invalid_list_name" } };
        const list = store.createList({
          id: readString(body, "id"),
          name,
          color: normalizeListColor(body.color),
          icon: normalizeListIcon(body.icon),
        });
        return { status: 201, body: { list, snapshot: store.getReminders() } };
      },
    },
    {
      method: "PATCH",
      path: "/api/alpha/reminders/lists/{id}",
      handler: (input) => {
        const body = asRecord(input.body);
        const updated = store.updateList(input.parameters.get("id") ?? "", {
          name: readString(body, "name"),
          color: parseListColor(body.color),
          icon: parseListIcon(body.icon),
        });
        if (updated === undefined) return { status: 404, body: { error: "reminder_list_not_found" } };
        return { status: 200, body: { list: updated, snapshot: store.getReminders() } };
      },
    },
    {
      method: "DELETE",
      path: "/api/alpha/reminders/lists/{id}",
      query: [{ key: "mode", accepts: { kind: "pattern", pattern: "reassign|cascade" } }, deleteAttempt],
      handler: async (input) => {
        const mode = input.query.get("mode") === "cascade" || readString(asRecord(input.body), "mode") === "cascade" ? "cascade" : "reassign";
        const { removed, followed } = await deleteListFollowingTasks(store, runtime, input.parameters.get("id") ?? "", mode, timeZone);
        if (!followed) return { status: 409, body: { error: "scheduled_task_kept" } };
        if (removed === undefined) return { status: 404, body: { error: "reminder_list_not_found" } };
        return { status: 200, body: { list: removed, snapshot: store.getReminders() } };
      },
    },
    {
      method: "POST",
      path: "/api/alpha/reminders/items",
      handler: async (input) => {
        const body = asRecord(input.body);
        const title = readString(body, "title");
        if (title === undefined) return { status: 400, body: { error: "invalid_reminder_title" } };
        const id = readString(body, "id");
        if (body.createOnly === true && id !== undefined) {
          const snapshot = store.getReminders();
          const existing = snapshot.items.find((item) => item.id === id);
          if (existing !== undefined) return { status: 200, body: { item: existing, snapshot } };
        }
        const created = store.createItem({
          id,
          listId: readString(body, "listId"),
          title,
          notes: readRawString(body, "notes") ?? "",
          dueDate: parseDueDateParam(body, store.now(), timeZone) ?? null,
          dueMinute: parseDueMinuteParam(body) ?? null,
          alertMinutes: body.alertMinutes === null ? null : readNumber(body, "alertMinutes") ?? null,
          recurrence: normalizeRecurrence(body.recurrence),
          priority: normalizePriority(body.priority),
          flagged: readBoolean(body, "flagged") ?? false,
          subtasks: parseSubtasksParam(body.subtasks) ?? [],
          agentTaskId: readString(body, "agentTaskId") ?? null,
        });
        const { item } = await followTask(store, runtime, undefined, created, timeZone);
        return { status: 201, body: { item, snapshot: store.getReminders() } };
      },
    },
    {
      method: "PATCH",
      path: "/api/alpha/reminders/items/{id}",
      handler: async (input) => {
        const body = asRecord(input.body);
        const id = input.parameters.get("id") ?? "";
        let before = itemNamed(store, id);
        const expectedRevision = expectedRevisionOf(body);
        if (expectedRevision === null) return { status: 400, body: { error: "invalid_reminder_revision" } };
        if (expectedRevision !== undefined) {
          if (before === undefined) return { status: 404, body: { error: "reminder_not_found" } };
          if (before.revision !== expectedRevision) return { status: 409, body: { error: "reminder_revision_changed" } };
        }
        const dueDate = parseDueDateParam(body, store.now(), timeZone);
        const dueMinute = parseDueMinuteParam(body);
        const alertMinutes = body.alertMinutes === null ? null : readNumber(body, "alertMinutes");
        const recurrence = parseRecurrence(body.recurrence);
        const reschedule = body.rescheduleCompleted === true;
        const changedTiming = before !== undefined && ((dueDate !== undefined && dueDate !== before.dueDate)
          || (dueMinute !== undefined && dueMinute !== before.dueMinute) || (alertMinutes !== undefined && alertMinutes !== before.alertMinutes)
          || (recurrence !== undefined && recurrence !== before.recurrence));
        if (!reschedule && expectedRevision !== undefined && before?.completed && changedTiming) {
          return { status: 409, body: { error: "reminder_reschedule_needs_review" } };
        }
        if (reschedule) {
          if (before === undefined || !before.completed || before.dueDate === null || expectedRevision === undefined || !changedTiming) {
            return { status: 409, body: { error: "reminder_revision_changed" } };
          }
          const dueAt = dueDate && dueMinute !== undefined ? civilToEpochMs(dueDate, dueMinute, timeZone) : null;
          if (!dueAt || alertMinutes === undefined || (alertMinutes ?? 0) < 0 || recurrence === undefined || dueAt - (alertMinutes ?? 0) * 60_000 <= store.now()) {
            return { status: 400, body: { error: "invalid_reminder_reschedule" } };
          }
          if (recurrence === "weekdays" && [0, 6].includes(new Date(`${dueDate}T00:00Z`).getUTCDay())) {
            return { status: 400, body: { error: "invalid_reminder_reschedule" } };
          }
          if (alertMinutes === null) {
            const detached = await detachCompletedTask(store, runtime, before, timeZone);
            if (!detached.followed) return taskAnswer(store, detached);
            before = itemNamed(store, id);
            if (before === undefined || before.revision !== detached.item?.revision || !before.completed) {
              return { status: 409, body: { error: "reminder_revision_changed" } };
            }
          }
        }
        const updated = store.updateItem(id, {
          listId: readString(body, "listId"),
          title: readString(body, "title"),
          notes: readRawString(body, "notes"),
          dueDate,
          dueMinute,
          alertMinutes,
          recurrence,
          priority: parsePriority(body.priority),
          flagged: readBoolean(body, "flagged"),
          subtasks: parseSubtasksParam(body.subtasks),
          completed: reschedule ? false : readBoolean(body, "completed"),
          completedAtMs: reschedule ? null : undefined,
          snoozedUntilMs: reschedule || body.snoozedUntilMs === null || (changedTiming && body.snoozedUntilMs === undefined) ? null : readNumber(body, "snoozedUntilMs"),
          notifiedAtMs: reschedule || body.notifiedAtMs === null || (changedTiming && body.notifiedAtMs === undefined) ? null : readNumber(body, "notifiedAtMs"),
        });
        if (updated === undefined) return { status: 404, body: { error: "reminder_not_found" } };
        return taskAnswer(store, await followTask(store, runtime, before, updated, timeZone, !reschedule || alertMinutes !== null));
      },
    },
    {
      method: "DELETE",
      path: "/api/alpha/reminders/items/{id}",
      query: [deleteAttempt],
      handler: async (input) => {
        const target = itemNamed(store, input.parameters.get("id"));
        if (target === undefined) return { status: 404, body: { error: "reminder_not_found" } };
        if (!(await followTask(store, runtime, target, undefined, timeZone)).followed) return taskAnswer(store, { item: target, followed: false });
        return { status: 200, body: { item: store.deleteItem(target.id), snapshot: store.getReminders() } };
      },
    },
    completeReminderRoute(store, runtime, timeZone),
    {
      method: "POST",
      path: "/api/alpha/reminders/items/{id}/reopen",
      handler: async (input) => {
        const id = input.parameters.get("id") ?? "";
        const before = itemNamed(store, id);
        const body = asRecord(input.body);
        const expectedRevision = readNumber(body, "expectedRevision");
        if (body.expectedRevision !== undefined) {
          const dueDate = parseDueDateParam(body, store.now(), timeZone);
          const dueMinute = parseDueMinuteParam(body);
          if (expectedRevision === undefined || !Number.isSafeInteger(expectedRevision) || expectedRevision < 1 || !dueDate || dueMinute === undefined || dueMinute === null) {
            return { status: 400, body: { error: "invalid_reminder_reopen" } };
          }
          if (before === undefined) return { status: 404, body: { error: "reminder_not_found" } };
          if (before.revision !== expectedRevision || !before.completed || before.recurrence !== "none" || before.dueDate === null) {
            return { status: 409, body: { error: "reminder_revision_changed" } };
          }
          const detached = await detachCompletedTask(store, runtime, before, timeZone);
          if (!detached.followed) return taskAnswer(store, detached);
          const current = itemNamed(store, id);
          if (current === undefined || current.revision !== detached.item?.revision || !current.completed) {
            return { status: 409, body: { error: "reminder_revision_changed" } };
          }
          const item = store.updateItem(id, { completed: false, completedAtMs: null, dueDate, dueMinute, alertMinutes: null, snoozedUntilMs: null, notifiedAtMs: null });
          return taskAnswer(store, { item, followed: true });
        }
        const item = store.reopenItem(id);
        if (item === undefined) return { status: 404, body: { error: "reminder_not_found" } };
        return taskAnswer(store, await followTask(store, runtime, before, item, timeZone));
      },
    },
    {
      method: "POST",
      path: "/api/alpha/reminders/items/{id}/snooze",
      handler: async (input) => {
        const body = asRecord(input.body);
        const id = input.parameters.get("id") ?? "";
        const expectedRevision = expectedRevisionOf(body);
        if (expectedRevision === null) return { status: 400, body: { error: "invalid_reminder_revision" } };
        if (expectedRevision !== undefined) {
          const reviewed = store.getReminders().items.find((item) => item.id === id);
          if (!reviewed) return { status: 404, body: { error: "reminder_not_found" } };
          if (reviewed.revision !== expectedRevision || reviewed.completed || reviewed.dueDate === null || reviewed.alertMinutes === null) {
            return { status: 409, body: { error: "reminder_revision_changed" } };
          }
        }
        const item = store.snoozeItem(id, {
          minutes: readNumber(body, "minutes"),
          untilMs: readNumber(body, "untilMs") ?? readNumber(body, "snoozedUntilMs"),
        });
        if (item === undefined) return { status: 404, body: { error: "reminder_not_found" } };
        if (item.snoozedUntilMs !== null) {
          await snoozeMirroredTask(runtime, item.agentTaskId, item.snoozedUntilMs);
        }
        await notifyReminder(runtime, `Snoozed: ${item.title}`, "Reminder snoozed.", item.id);
        return { status: 200, body: { item, snapshot: store.getReminders() } };
      },
    },
    {
      method: "POST",
      path: "/api/alpha/reminders/items/{id}/restore",
      handler: async (input) => {
        const id = input.parameters.get("id") ?? "";
        const body = asRecord(input.body);
        const rawItem = asRecord(body.item);
        if (rawItem.id !== undefined && (typeof rawItem.id !== "string" || rawItem.id.trim() !== id)) {
          return { status: 400, body: { error: "invalid_reminder_item" } };
        }
        const before = itemNamed(store, id);
        const restored = store.restoreItem(id, body.item);
        if (restored === undefined) return { status: 404, body: { error: "reminder_not_found" } };
        return taskAnswer(store, before === undefined
          ? await followTask(store, runtime, undefined, store.updateItem(restored.id, { agentTaskId: null }), timeZone)
          : await followTask(store, runtime, before, restored, timeZone));
      },
    },
  ];
}
