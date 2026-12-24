// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type {
  ClockAlarmPhase, ClockAlarmRecord, ClockSnapshot, ClockSound, ClockStopwatchRecord, ClockTimerRecord, ClockTimerStatus, WorldCityRecord,
  ReminderItemRecord, ReminderListColor, ReminderListIcon, ReminderListRecord, ReminderPriority,
  ReminderRecurrence, ReminderSubtaskRecord, RemindersSnapshot,
} from "@repo/launcher-records";
import type { ScheduledTaskView } from "@elizaos/agent-host";
import { computeNextCronRunAtMs, parseCronExpression } from "@elizaos/core";
import { randomUUID } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { isDeepStrictEqual } from "node:util";
import { type StopwatchCommand, canRestoreReminderCompletion, clockDeletions, clockRecordReplaced, nextDueDate, stopwatchCommanded } from "../../gen/agent.ts";
import { type Stopwatch, initial as resetStopwatch, validStopwatch } from "../../gen/app__clock__stopwatch.ts";
import { type CivilDate, type Repeat, validDate } from "../../gen/app__reminders__recurrence.ts";
import { maxTombstones, remembered } from "../../gen/kit__merge.ts";

/** Default list identifier always present in Reminders. */
export const DEFAULT_LIST_ID = "default";

/** Snooze length for an alarm whose owner picked none: `defaultSnooze` in spec/app/clock/alarms.md (ten minutes). */
export const DEFAULT_SNOOZE_MINUTES = 10;
const MAX_ALARMS = 64;
const MAX_TIMERS = 16;
export const MAX_TIMER_DURATION_MS = 86_400_000;
const MAX_WORLD_CITIES = 24;
const VALID_SOUNDS = new Set<ClockSound>(["radar", "chime", "pulse", "gentle", "classic"]);
const VALID_ALARM_PHASES = new Set<ClockAlarmPhase>(["idle", "ringing", "snoozed"]);
const VALID_TIMER_STATUSES = new Set<ClockTimerStatus>(["ready", "running", "paused", "ringing"]);
const VALID_LIST_COLORS = new Set<ReminderListColor>(["accent", "blue", "green", "amber", "rose", "violet"]);
const VALID_LIST_ICONS = new Set<ReminderListIcon>(["list", "home", "work", "shopping", "heart", "star", "bookmark", "bolt"]);
const VALID_RECURRENCES = new Set<ReminderRecurrence>(["none", "daily", "weekdays", "weekends", "weekly", "biweekly", "monthly", "quarterly", "halfyearly", "yearly"]);
const VALID_PRIORITIES = new Set<ReminderPriority>(["none", "low", "medium", "high"]);

/** Format a civil date as YYYY-MM-DD. */
export function formatCivilDate({ year, month, day }: CivilDate): string {
  return `${String(year).padStart(4, "0")}-${String(month).padStart(2, "0")}-${String(day).padStart(2, "0")}`;
}

/** Parse a YYYY-MM-DD string into a civil date the recurrence rules admit. */
export function parseCivilDate(date: string): CivilDate | undefined {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(date.trim());
  if (match === null) return undefined;
  const parsed = { year: Number(match[1]), month: Number(match[2]), day: Number(match[3]) };
  return validDate(parsed) ? parsed : undefined;
}

/** Today's civil date (YYYY-MM-DD) in the given IANA time zone. */
export function todayCivilDate(nowMs: number, timeZone: string): string {
  try {
    const parts = new Intl.DateTimeFormat("en-CA", { timeZone, year: "numeric", month: "2-digit", day: "2-digit" }).formatToParts(new Date(nowMs));
    const year = parts.find((p) => p.type === "year")?.value ?? "1970";
    const month = parts.find((p) => p.type === "month")?.value ?? "01";
    const day = parts.find((p) => p.type === "day")?.value ?? "01";
    return `${year}-${month}-${day}`;
  } catch {
    const d = new Date(nowMs);
    return formatCivilDate({ year: d.getUTCFullYear(), month: d.getUTCMonth() + 1, day: d.getUTCDate() });
  }
}

/** Add whole days to a civil date string. */
export function addCivilDays(date: string, delta: number): string {
  const parsed = parseCivilDate(date);
  if (parsed === undefined) return date;
  const shifted = new Date(Date.UTC(parsed.year, parsed.month - 1, parsed.day + delta));
  return formatCivilDate({ year: shifted.getUTCFullYear(), month: shifted.getUTCMonth() + 1, day: shifted.getUTCDate() });
}

const repeats: Readonly<Record<Exclude<ReminderRecurrence, "none">, Repeat>> = {
  daily: "Daily", weekdays: "Weekdays", weekends: "Weekends", weekly: "Weekly", biweekly: "Biweekly",
  monthly: "Monthly", quarterly: "Quarterly", halfyearly: "HalfYearly", yearly: "Yearly",
};

/** Advance a civil date by one recurrence step, as the phone does (spec/agent/index.md). */
export function advanceDueDate(dueDate: string, recurrence: ReminderRecurrence): string | null {
  const parsed = parseCivilDate(dueDate);
  if (recurrence === "none" || parsed === undefined) return null;
  return formatCivilDate(nextDueDate(parsed, new Date(Date.UTC(parsed.year, parsed.month - 1, parsed.day)).getUTCDay(), repeats[recurrence]));
}

type NewAlarm = {
  readonly id?: string;
  readonly hour: number;
  readonly minute: number;
  readonly daysMask?: number;
  readonly label?: string;
  readonly sound?: ClockSound;
  readonly vibrate?: boolean;
  readonly enabled?: boolean;
  readonly snoozeMinutes?: number;
  readonly timeZone: string;
};

type ClockSync = Partial<ClockSnapshot> & { readonly worldBaseVersion?: number };

export class ClockWorldConflictError extends Error {
  readonly code = "clock_world_conflict";
}

export class ClockIdConflictError extends Error {
  readonly code = "clock_id_conflict";
}

/** Error raised when a bounded Alpha store collection is at capacity. */
export class AlphaStoreCapacityError extends Error {
  readonly code = "capacity_exceeded";
  constructor(message: string) {
    super(message);
    this.name = "AlphaStoreCapacityError";
  }
}

/** Convert a civil date and optional minute-of-day into a UTC epoch millisecond timestamp in `timeZone`. */
export function civilToEpochMs(dueDate: string, dueMinute: number | null, timeZone: string): number | null {
  const parsed = parseCivilDate(dueDate);
  if (parsed === undefined) return null;
  const minuteOfDay = dueMinute === null ? 9 * 60 : Math.max(0, Math.min(1439, Math.trunc(dueMinute)));
  const hour = Math.floor(minuteOfDay / 60);
  const minute = minuteOfDay % 60;
  const targetUtc = Date.UTC(parsed.year, parsed.month - 1, parsed.day, hour, minute, 0, 0);
  try {
    const formatter = new Intl.DateTimeFormat("en-US", {
      timeZone, year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23",
    });
    const offsetAt = (instantMs: number): number => {
      const parts = formatter.formatToParts(new Date(instantMs));
      const read = (type: string) => Number(parts.find((p) => p.type === type)?.value ?? 0);
      const asLocal = Date.UTC(read("year"), read("month") - 1, read("day"), read("hour"), read("minute"), read("second"));
      return asLocal - instantMs;
    };
    const first = targetUtc - offsetAt(targetUtc);
    const secondOffset = offsetAt(first);
    const second = targetUtc - secondOffset;
    return offsetAt(second) === secondOffset ? second : Math.max(first, second);
  } catch {
    return targetUtc;
  }
}

/** A reminder's title as it is kept: trimmed, and at most 240 characters. */
export function reminderTitle(raw: string): string {
  return raw.trim().slice(0, 240).trimEnd();
}

const taskMirrorPrefix = "rem-task-";

/** Whether the reminder is one the owner asked for in chat, so its title and times come from its scheduled task. */
export function isTaskMirror(item: ReminderItemRecord): boolean {
  return item.id.startsWith(taskMirrorPrefix);
}

export type RepeatingTrigger = Extract<ScheduledTaskView["trigger"], { readonly kind: "cron" }>;

/** Whether the task's last occurrence is over; a repeating task rests here until its next one fires. */
export function isSettledTask({ status }: Pick<ScheduledTaskView, "status">): boolean {
  return status === "Completed" || status === "Skipped" || status === "Failed";
}

const scheduleDays: ReadonlyMap<string, ReminderRecurrence> = new Map([["0,1,2,3,4,5,6", "daily"], ["1,2,3,4,5", "weekdays"], ["0,6", "weekends"]]);

/** The repeat Reminders has for a schedule, or "none" when it has no name for it. */
function scheduleRecurrence(expression: string): ReminderRecurrence {
  const schedule = parseCronExpression(expression);
  if (schedule === null || schedule.minute.size !== 1 || schedule.hour.size !== 1 || schedule.dayOfMonthRestricted || schedule.month.size !== 12) return "none";
  return schedule.dayOfWeek.size === 1 ? "weekly" : scheduleDays.get([...schedule.dayOfWeek].sort().join()) ?? "none";
}

/** The occurrence a repeating reminder waits on: the one it has until that is `answered`, then the next. */
function repeatingDueMs({ expression, tz }: RepeatingTrigger, keptDueMs: number | null, answered: boolean, nowMs: number): number | null {
  if (keptDueMs === null) return computeNextCronRunAtMs(expression, nowMs, tz);
  if (answered) return computeNextCronRunAtMs(expression, Math.max(nowMs, keptDueMs), tz);
  return computeNextCronRunAtMs(expression, keptDueMs - 1, tz, keptDueMs + 1) ?? computeNextCronRunAtMs(expression, nowMs, tz);
}

/** The next repeat whose alert or unalerted due time has not elapsed in the device zone. */
function nextFutureOccurrence(item: ReminderItemRecord, now: number, timeZone: string): { readonly dueDate: string; readonly skippedDates: number } | undefined {
  if (item.dueDate === null) return undefined;
  const elapsedAt = now + (item.alertMinutes ?? 0) * 60_000;
  const elapsedDay = todayCivilDate(elapsedAt, timeZone);
  let date = item.dueDate;
  for (let skippedDates = 0; skippedDates < 40_000; skippedDates++) {
    const next = advanceDueDate(date, item.recurrence);
    if (next === null || next <= date) return undefined;
    if (next > elapsedDay || (next === elapsedDay && (civilToEpochMs(next, item.dueMinute, timeZone) ?? 0) > elapsedAt)) {
      return { dueDate: next, skippedDates };
    }
    date = next;
  }
  return undefined;
}

/** Compute the next epoch ms an alarm at `hour:minute` with `daysMask` (bit 0 = Sun .. bit 6 = Sat) will fire after `nowMs`. */
export function computeNextAlarmFireAtMs(hour: number, minute: number, daysMask: number, nowMs: number, timeZone: string): number {
  const today = todayCivilDate(nowMs, timeZone);
  const targetMinute = hour * 60 + minute;
  for (let offset = 0; offset <= 7; offset += 1) {
    const candidateDate = addCivilDays(today, offset);
    const parsed = parseCivilDate(candidateDate);
    if (parsed === undefined) continue;
    const dow = new Date(Date.UTC(parsed.year, parsed.month - 1, parsed.day)).getUTCDay();
    if (daysMask !== 0 && (daysMask & (1 << dow)) === 0) continue;
    const instant = civilToEpochMs(candidateDate, targetMinute, timeZone);
    if (instant !== null && instant > nowMs) return instant;
  }
  return nowMs + 86_400_000;
}

/** Validate an IANA time zone identifier. */
export function isValidTimeZone(zone: string): boolean {
  try {
    new Intl.DateTimeFormat("en-US", { timeZone: zone });
    return true;
  } catch {
    return false;
  }
}

function clampInt(value: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, Math.trunc(value)));
}

/** Parse a supported ClockSound or return undefined when unrecognized. */
export function parseSound(value: unknown): ClockSound | undefined {
  return typeof value === "string" && VALID_SOUNDS.has(value as ClockSound) ? (value as ClockSound) : undefined;
}

/** Normalize a sound identifier to a supported ClockSound. */
export function normalizeSound(value: unknown, fallback: ClockSound = "radar"): ClockSound {
  return parseSound(value) ?? fallback;
}

/** Normalize an alarm phase value. */
export function normalizeAlarmPhase(value: unknown, fallback: ClockAlarmPhase = "idle"): ClockAlarmPhase {
  return typeof value === "string" && VALID_ALARM_PHASES.has(value as ClockAlarmPhase) ? (value as ClockAlarmPhase) : fallback;
}

/** Normalize a timer status value. */
export function normalizeTimerStatus(value: unknown, fallback: ClockTimerStatus = "ready"): ClockTimerStatus {
  return typeof value === "string" && VALID_TIMER_STATUSES.has(value as ClockTimerStatus) ? (value as ClockTimerStatus) : fallback;
}

/** Parse a reminder list color or return undefined when unrecognized. */
export function parseListColor(value: unknown): ReminderListColor | undefined {
  return typeof value === "string" && VALID_LIST_COLORS.has(value as ReminderListColor) ? (value as ReminderListColor) : undefined;
}

/** Normalize a reminder list color value. */
export function normalizeListColor(value: unknown, fallback: ReminderListColor = "accent"): ReminderListColor {
  return parseListColor(value) ?? fallback;
}

/** Parse a reminder list icon or return undefined when unrecognized. */
export function parseListIcon(value: unknown): ReminderListIcon | undefined {
  return typeof value === "string" && VALID_LIST_ICONS.has(value as ReminderListIcon) ? (value as ReminderListIcon) : undefined;
}

/** Normalize a reminder list icon value. */
export function normalizeListIcon(value: unknown, fallback: ReminderListIcon = "list"): ReminderListIcon {
  return parseListIcon(value) ?? fallback;
}

/** Parse a recurrence value or return undefined when unrecognized. */
export function parseRecurrence(value: unknown): ReminderRecurrence | undefined {
  return typeof value === "string" && VALID_RECURRENCES.has(value as ReminderRecurrence) ? (value as ReminderRecurrence) : undefined;
}

/** Normalize a recurrence value. */
export function normalizeRecurrence(value: unknown, fallback: ReminderRecurrence = "none"): ReminderRecurrence {
  return parseRecurrence(value) ?? fallback;
}

/** Parse a priority value or return undefined when unrecognized. */
export function parsePriority(value: unknown): ReminderPriority | undefined {
  return typeof value === "string" && VALID_PRIORITIES.has(value as ReminderPriority) ? (value as ReminderPriority) : undefined;
}

/** Normalize a priority value. */
export function normalizePriority(value: unknown, fallback: ReminderPriority = "none"): ReminderPriority {
  return parsePriority(value) ?? fallback;
}

function isPlainRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function finiteOrNull(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) ? value : null;
}

function parseAlarmRecord(value: unknown): ClockAlarmRecord | undefined {
  if (!isPlainRecord(value)) return undefined;
  if (typeof value.id !== "string" || value.id.trim() === "") return undefined;
  if (!isWholeNumber(value.hour) || value.hour > 23 || !isWholeNumber(value.minute) || value.minute > 59) return undefined;
  if (!isWholeNumber(value.revision) || !isWholeNumber(value.updatedAtMs)) return undefined;
  const { daysMask = 0, vibrate = true, enabled = true, snoozeMinutes = DEFAULT_SNOOZE_MINUTES, missed = false,
    fireAtMs = null, snoozeUntilMs = null } = value;
  const phase = normalizeAlarmPhase(value.phase);
  if (!isWholeNumber(daysMask) || daysMask > 127 || !isWholeNumber(snoozeMinutes) || snoozeMinutes < 1 || snoozeMinutes > 60) return undefined;
  if (typeof vibrate !== "boolean" || typeof enabled !== "boolean" || typeof missed !== "boolean") return undefined;
  if ((value.phase !== undefined && phase !== value.phase) || (!enabled && phase !== "idle")) return undefined;
  if ((fireAtMs !== null && !isWholeNumber(fireAtMs)) || (snoozeUntilMs !== null && !isWholeNumber(snoozeUntilMs))) return undefined;
  if (phase === "snoozed" && (snoozeUntilMs === null || snoozeUntilMs === 0)) return undefined;
  return {
    id: value.id.trim(),
    hour: value.hour, minute: value.minute, daysMask,
    label: typeof value.label === "string" ? value.label.trim().slice(0, 200) : "",
    sound: normalizeSound(value.sound),
    vibrate, enabled, snoozeMinutes, phase, fireAtMs, snoozeUntilMs, missed,
    revision: value.revision,
    updatedAtMs: value.updatedAtMs,
  };
}

function parseTimerRecord(value: unknown): ClockTimerRecord | undefined {
  if (!isPlainRecord(value)) return undefined;
  if (typeof value.id !== "string" || value.id.trim() === "") return undefined;
  const { durationMs, revision, updatedAtMs, startedAtMs, endAtMs, ringStartedAtMs } = value;
  if (!isWholeNumber(durationMs) || durationMs < 1000 || durationMs > MAX_TIMER_DURATION_MS) return undefined;
  const status = normalizeTimerStatus(value.status);
  if (value.status !== undefined && status !== value.status) return undefined;
  const remainingMs = value.remainingMs === undefined && status === "ready" ? durationMs : value.remainingMs;
  if (!isWholeNumber(revision) || !isWholeNumber(updatedAtMs) || !isWholeNumber(remainingMs)) return undefined;
  if (status === "ready" && remainingMs !== durationMs) return undefined;
  if ((status === "ringing") !== (remainingMs === 0)) return undefined;
  if (status === "paused" && !Number.isSafeInteger(updatedAtMs + remainingMs)) return undefined;
  if (status === "running" && (!isWholeNumber(startedAtMs) || !isWholeNumber(endAtMs) || endAtMs <= startedAtMs)) return undefined;
  if (status === "ringing" && !isWholeNumber(ringStartedAtMs)) return undefined;
  return {
    id: value.id.trim(),
    label: typeof value.label === "string" ? value.label.trim().slice(0, 200) : "",
    durationMs, remainingMs, status,
    startedAtMs: status === "running" ? finiteOrNull(startedAtMs) : null,
    endAtMs: status === "running" ? finiteOrNull(endAtMs) : null,
    ringStartedAtMs: status === "ringing" ? finiteOrNull(ringStartedAtMs) : null,
    revision, updatedAtMs,
  };
}

const stopwatchStatusOf = { reset: "Reset", running: "Running", paused: "Paused" } as const;
const stopwatchWireStatusOf = { Reset: "reset", Running: "running", Paused: "paused" } as const;

/** The stopwatch a wire record holds, as Clock's stopwatch rules read it. */
export function stopwatchOf(record: ClockStopwatchRecord | undefined): Stopwatch {
  if (record === undefined) return resetStopwatch;
  return {
    status: stopwatchStatusOf[record.status],
    startedAt: record.startedAtMs ?? 0,
    accumulatedMs: record.accumulatedMs,
    laps: record.laps.map(({ number, totalMs, splitMs }) => ({ number, totalMs, splitMs })),
  };
}

function stopwatchRecord(stopwatch: Stopwatch, revision: number, updatedAtMs: number): ClockStopwatchRecord {
  return {
    status: stopwatchWireStatusOf[stopwatch.status],
    startedAtMs: stopwatch.status === "Running" ? stopwatch.startedAt : null,
    accumulatedMs: stopwatch.accumulatedMs,
    laps: stopwatch.laps,
    revision,
    updatedAtMs,
  };
}

function isWholeNumber(value: unknown): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= 0;
}

function parseStopwatchRecord(value: unknown): ClockStopwatchRecord | undefined {
  if (!isPlainRecord(value) || !Array.isArray(value.laps)) return undefined;
  if (value.status !== "reset" && value.status !== "running" && value.status !== "paused") return undefined;
  if (!isWholeNumber(value.accumulatedMs) || !isWholeNumber(value.revision) || !isWholeNumber(value.updatedAtMs)) return undefined;
  if (value.startedAtMs !== null && !isWholeNumber(value.startedAtMs)) return undefined;
  const laps = value.laps.flatMap((lap) => isPlainRecord(lap) && isWholeNumber(lap.number) && isWholeNumber(lap.totalMs) && isWholeNumber(lap.splitMs)
    ? [{ number: lap.number, totalMs: lap.totalMs, splitMs: lap.splitMs }]
    : []);
  if (laps.length !== value.laps.length) return undefined;
  const record: ClockStopwatchRecord = {
    status: value.status, startedAtMs: value.startedAtMs, accumulatedMs: value.accumulatedMs, laps, revision: value.revision, updatedAtMs: value.updatedAtMs,
  };
  return validStopwatch(stopwatchOf(record)) ? record : undefined;
}

function parseWorldCityRecord(value: unknown, order: number): WorldCityRecord | undefined {
  if (!isPlainRecord(value)) return undefined;
  if (typeof value.id !== "string" || value.id.trim() === "") return undefined;
  if (typeof value.city !== "string" || value.city.trim() === "") return undefined;
  if (typeof value.timeZone !== "string" || value.timeZone.trim() === "" || !isValidTimeZone(value.timeZone.trim())) return undefined;
  return {
    id: value.id.trim(),
    city: value.city.trim(),
    region: typeof value.region === "string" ? value.region.trim() : "",
    timeZone: value.timeZone.trim(),
    order,
  };
}

function parseReminderFallback(id: string, value: unknown, lists: readonly ReminderListRecord[], nowMs: number): ReminderItemRecord | undefined {
  if (!isPlainRecord(value)) return undefined;
  if (typeof value.id === "string" && value.id !== id) return undefined;
  if (typeof value.title !== "string" || value.title.trim() === "") return undefined;
  if (typeof value.revision !== "number" || !Number.isFinite(value.revision)) return undefined;
  const requestedList = typeof value.listId === "string" ? value.listId : DEFAULT_LIST_ID;
  const listId = lists.some((list) => list.id === requestedList) ? requestedList : DEFAULT_LIST_ID;
  const dueDate = typeof value.dueDate === "string" && parseCivilDate(value.dueDate) !== undefined ? value.dueDate.trim() : null;
  const dueMinute = dueDate === null || typeof value.dueMinute !== "number" || !Number.isFinite(value.dueMinute) ? null : clampInt(value.dueMinute, 0, 1439);
  const alertMinutes = dueDate === null || typeof value.alertMinutes !== "number" || !Number.isFinite(value.alertMinutes) ? null : clampInt(value.alertMinutes, 0, 1440);
  const subtasks: ReminderSubtaskRecord[] = Array.isArray(value.subtasks)
    ? value.subtasks.flatMap((entry, idx) =>
      isPlainRecord(entry) && typeof entry.title === "string" && entry.title.trim() !== ""
        ? [{ id: typeof entry.id === "string" && entry.id.trim() !== "" ? entry.id.trim() : `sub-${idx + 1}`, title: entry.title.trim(), done: Boolean(entry.done) }]
        : [])
    : [];
  return {
    id,
    listId,
    title: reminderTitle(value.title),
    notes: typeof value.notes === "string" ? value.notes.trim().slice(0, 2000) : "",
    dueDate,
    dueMinute,
    alertMinutes,
    recurrence: dueDate === null ? "none" : normalizeRecurrence(value.recurrence),
    priority: normalizePriority(value.priority),
    flagged: typeof value.flagged === "boolean" ? value.flagged : false,
    subtasks,
    completed: typeof value.completed === "boolean" ? value.completed : false,
    completedAtMs: finiteOrNull(value.completedAtMs),
    snoozedUntilMs: finiteOrNull(value.snoozedUntilMs),
    notifiedAtMs: finiteOrNull(value.notifiedAtMs),
    agentTaskId: typeof value.agentTaskId === "string" && value.agentTaskId.trim() !== "" ? value.agentTaskId : null,
    revision: value.revision,
    createdAtMs: typeof value.createdAtMs === "number" && Number.isFinite(value.createdAtMs) ? value.createdAtMs : nowMs,
    updatedAtMs: nowMs,
  };
}

function writeAtomic(file: string, data: unknown): void {
  const dir = path.dirname(file);
  fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
  const temp = `${file}.${process.pid}.${randomUUID()}.tmp`;
  fs.writeFileSync(temp, `${JSON.stringify(data, null, 2)}\n`, { mode: 0o600 });
  fs.renameSync(temp, file);
}

function parseJson(contents: string): unknown {
  try {
    return JSON.parse(contents);
  } catch (error) {
    if (!(error instanceof SyntaxError)) throw error;
    return undefined;
  }
}

/** The snapshot kept in `file`, or undefined when absent or moved aside after decoding fails. Other read errors propagate. */
function loadSnapshot<T>(file: string | undefined, decode: (raw: unknown) => T | undefined): T | undefined {
  if (file === undefined) return undefined;
  let contents: string;
  try {
    contents = fs.readFileSync(file, "utf8");
  } catch (error) {
    if (error instanceof Error && "code" in error && error.code === "ENOENT") return undefined;
    throw error;
  }
  const snapshot = decode(parseJson(contents));
  if (snapshot === undefined) fs.renameSync(file, `${file}.unreadable-${randomUUID()}`);
  return snapshot;
}

function mergeClockRows<T extends ClockTimerRecord | ClockAlarmRecord>(
  kept: readonly T[], incoming: readonly unknown[], read: (entry: unknown) => T | undefined, deleted: ReadonlySet<string>,
): T[] {
  const rows = new Map<string, T>();
  for (const row of kept) if (!deleted.has(row.id)) rows.set(row.id, row);
  for (const entry of incoming) {
    const row = read(entry);
    if (row === undefined || deleted.has(row.id)) continue;
    const current = rows.get(row.id);
    if (current === undefined || clockRecordReplaced(row, current)) rows.set(row.id, row);
  }
  return [...rows.values()];
}

function decodeClock(raw: unknown): ClockSnapshot | undefined {
  if (!isPlainRecord(raw) || !isWholeNumber(raw.version) || !isWholeNumber(raw.updatedAtMs) ||
      !Array.isArray(raw.alarms) || !Array.isArray(raw.timers)) return undefined;
  const deleted = (ids: unknown): string[] => Array.isArray(ids)
    ? ids.flatMap((id) => typeof id === "string" && id.trim() ? [id.trim()] : []) : [];
  const deletedAlarmIds = deleted(raw.deletedAlarmIds);
  const deletedTimerIds = deleted(raw.deletedTimerIds);
  const alarms = mergeClockRows([], raw.alarms, parseAlarmRecord, new Set(deletedAlarmIds));
  const timers = mergeClockRows([], raw.timers, parseTimerRecord, new Set(deletedTimerIds));
  const stopwatch = parseStopwatchRecord(raw.stopwatch);
  const world = Array.isArray(raw.world) ? raw.world.flatMap((item, index) => parseWorldCityRecord(item, index) ?? []) : [];
  return {
    version: raw.version, updatedAtMs: raw.updatedAtMs, alarms, timers, world,
    deletedAlarmIds: clockDeletions([], deletedAlarmIds), deletedTimerIds: clockDeletions([], deletedTimerIds),
    ...(stopwatch === undefined ? {} : { stopwatch }),
  };
}

function decodeReminders(raw: unknown, nowMs: number): RemindersSnapshot | undefined {
  if (!isPlainRecord(raw) || !Array.isArray(raw.items)) return undefined;
  const loaded = raw as unknown as RemindersSnapshot;
  return {
    ...loaded,
    items: loaded.items.map((item) => typeof item?.title === "string" ? { ...item, title: item.title.trimEnd() } : item),
    lists: ensureDefaultList(Array.isArray(loaded.lists) ? loaded.lists : [], nowMs),
    deletedAgentTaskIds: Array.isArray(loaded.deletedAgentTaskIds) ? loaded.deletedAgentTaskIds : [],
  };
}

function defaultList(nowMs: number): ReminderListRecord {
  return {
    id: DEFAULT_LIST_ID, name: "Reminders", color: "accent", icon: "list",
    isDefault: true, order: 0, createdAtMs: nowMs, updatedAtMs: nowMs,
  };
}

function ensureDefaultList(lists: readonly ReminderListRecord[], nowMs: number): ReminderListRecord[] {
  const hasDefault = lists.some((list) => list.id === DEFAULT_LIST_ID);
  const next = hasDefault ? [...lists] : [defaultList(nowMs), ...lists];
  return next.map((list, index) => ({ ...list, isDefault: list.id === DEFAULT_LIST_ID, order: index }));
}

function emptyClock(nowMs: number): ClockSnapshot {
  return { version: 0, updatedAtMs: nowMs, alarms: [], timers: [], world: [], deletedAlarmIds: [], deletedTimerIds: [] };
}

function emptyReminders(nowMs: number): RemindersSnapshot {
  return { version: 0, updatedAtMs: nowMs, lists: [defaultList(nowMs)], items: [], deletedAgentTaskIds: [] };
}

function appendTombstone(existing: readonly string[], id: string): string[] {
  // spec/kit/merge.md, "Story: Keep one copy of what both sides change"
  return remembered(existing.filter((entry) => entry !== id), [id]);
}

function emptyClockEntry(entry: unknown): boolean {
  return entry === null || (isPlainRecord(entry) && Object.keys(entry).length === 0);
}

/** Validate and normalize a `PUT /api/alpha/clock` body; returns undefined when malformed. */
export function parseClockSyncPayload(raw: unknown): ClockSync | undefined {
  if (!isPlainRecord(raw)) return undefined;
  let version: number | undefined;
  if (raw.version !== undefined) {
    if (!isWholeNumber(raw.version) || raw.version >= Number.MAX_SAFE_INTEGER) return undefined;
    version = raw.version;
  }
  let alarms: ClockAlarmRecord[] | undefined;
  if (raw.alarms !== undefined) {
    if (!Array.isArray(raw.alarms)) return undefined;
    alarms = [];
    for (const entry of raw.alarms) {
      if (emptyClockEntry(entry)) continue;
      const parsed = parseAlarmRecord(entry);
      if (parsed === undefined) return undefined;
      alarms.push(parsed);
    }
  }
  let timers: ClockTimerRecord[] | undefined;
  if (raw.timers !== undefined) {
    if (!Array.isArray(raw.timers)) return undefined;
    timers = [];
    for (const entry of raw.timers) {
      if (emptyClockEntry(entry)) continue;
      const parsed = parseTimerRecord(entry);
      if (parsed === undefined) return undefined;
      timers.push(parsed);
    }
  }
  const { worldBaseVersion } = raw;
  if (worldBaseVersion !== undefined && (!isWholeNumber(worldBaseVersion) || raw.world === undefined)) return undefined;
  let world: WorldCityRecord[] | undefined;
  if (raw.world !== undefined) {
    if (!Array.isArray(raw.world) || raw.world.length > MAX_WORLD_CITIES) return undefined;
    world = [];
    for (const entry of raw.world) {
      const parsed = parseWorldCityRecord(entry, world.length);
      if (parsed === undefined) {
        if (worldBaseVersion !== undefined) return undefined;
        world = undefined;
        break;
      }
      if (world.some((other) => other.id === parsed.id || (other.city.toLowerCase() === parsed.city.toLowerCase() &&
        other.timeZone.toLowerCase() === parsed.timeZone.toLowerCase()))) return undefined;
      world.push(parsed);
    }
  }
  let deletedAlarmIds: string[] | undefined;
  if (raw.deletedAlarmIds !== undefined) {
    if (!Array.isArray(raw.deletedAlarmIds) || raw.deletedAlarmIds.some((id) => typeof id !== "string" || id.trim() === "")) return undefined;
    deletedAlarmIds = raw.deletedAlarmIds as string[];
  }
  let deletedTimerIds: string[] | undefined;
  if (raw.deletedTimerIds !== undefined) {
    if (!Array.isArray(raw.deletedTimerIds) || raw.deletedTimerIds.some((id) => typeof id !== "string" || id.trim() === "")) return undefined;
    deletedTimerIds = raw.deletedTimerIds as string[];
  }
  const stopwatch = raw.stopwatch === undefined ? undefined : parseStopwatchRecord(raw.stopwatch);
  return { version, alarms, timers, world, worldBaseVersion, deletedAlarmIds, deletedTimerIds, ...(stopwatch === undefined ? {} : { stopwatch }) };
}

/** Persistent store for Alpha Clock and Reminders inside the resident agent's state directory. */
export class AlphaAppsStore {
  private readonly clockFile: string | undefined;
  private readonly remindersFile: string | undefined;
  private clock: ClockSnapshot;
  private reminders: RemindersSnapshot;
  private readonly deletedItems = new Map<string, ReminderItemRecord>();
  private completionUndo: { readonly key: string; readonly unversioned: boolean; readonly before: ReminderItemRecord; readonly after: ReminderItemRecord; readonly at: number } | undefined;
  private readonly clockFn: () => number;

  constructor(options: { readonly stateDirectory?: string; readonly now?: () => number } = {}) {
    this.clockFn = options.now ?? (() => Date.now());
    const nowMs = this.clockFn();
    const dir = options.stateDirectory?.trim() ? path.join(options.stateDirectory, "alpha-apps") : undefined;
    this.clockFile = dir === undefined ? undefined : path.join(dir, "clock.json");
    this.remindersFile = dir === undefined ? undefined : path.join(dir, "reminders.json");
    this.clock = loadSnapshot(this.clockFile, decodeClock) ?? emptyClock(nowMs);
    this.reminders = loadSnapshot(this.remindersFile, (raw) => decodeReminders(raw, nowMs)) ?? emptyReminders(nowMs);
  }

  now(): number {
    return this.clockFn();
  }

  private saveClock(next: ClockSnapshot): ClockSnapshot {
    if (this.clockFile !== undefined) writeAtomic(this.clockFile, next);
    this.clock = next;
    return next;
  }

  private saveReminders(next: RemindersSnapshot): RemindersSnapshot {
    if (this.remindersFile !== undefined) writeAtomic(this.remindersFile, next);
    this.reminders = next;
    this.completionUndo = undefined;
    return next;
  }

  /** Current Clock snapshot with live timer countdowns evaluated at `now()`. */
  getClock(): ClockSnapshot {
    return this.clockAt(this.now());
  }

  private clockAt(nowMs: number): ClockSnapshot {
    let changed = false;
    const timers = this.clock.timers.map((timer) => {
      if (timer.status !== "running" || timer.endAtMs === null) return timer;
      const remaining = Math.max(0, Math.min(timer.remainingMs, timer.endAtMs - nowMs));
      if (remaining === 0) {
        changed = true;
        return { ...timer, status: "ringing" as const, remainingMs: 0, startedAtMs: null, endAtMs: null, ringStartedAtMs: nowMs, revision: timer.revision + 1, updatedAtMs: nowMs };
      }
      return { ...timer, remainingMs: remaining };
    });
    if (changed) return this.saveClock({ ...this.clock, version: this.clock.version + 1, updatedAtMs: nowMs, timers });
    return { ...this.clock, timers };
  }

  /** Merge an incoming Clock snapshot using per-entity revision / updatedAt LWW and tombstones. */
  syncClock(incoming: ClockSync): ClockSnapshot {
    const cityConflict = incoming.worldBaseVersion === undefined
      ? incoming.world !== undefined && !isDeepStrictEqual(incoming.world, this.clock.world)
      : incoming.worldBaseVersion !== this.clock.version;
    if (cityConflict) {
      throw new ClockWorldConflictError("The city list may have changed. Refresh Clock and try again.");
    }
    const nowMs = this.now();
    const incomingDeletedAlarms = (incoming.deletedAlarmIds ?? []).map((id) => id.trim()).filter(Boolean);
    const incomingDeletedTimers = (incoming.deletedTimerIds ?? []).map((id) => id.trim()).filter(Boolean);
    const deletedAlarmIds = clockDeletions([...this.clock.deletedAlarmIds], incomingDeletedAlarms);
    const deletedTimerIds = clockDeletions([...this.clock.deletedTimerIds], incomingDeletedTimers);
    const deletedAlarms = new Set([...this.clock.deletedAlarmIds, ...incomingDeletedAlarms]);
    const deletedTimers = new Set([...this.clock.deletedTimerIds, ...incomingDeletedTimers]);
    const alarms = mergeClockRows(this.clock.alarms, incoming.alarms ?? [], parseAlarmRecord, deletedAlarms);
    const timers = mergeClockRows(this.clock.timers, incoming.timers ?? [], parseTimerRecord, deletedTimers);
    if (alarms.length > MAX_ALARMS || timers.length > MAX_TIMERS) {
      throw new AlphaStoreCapacityError("The combined Clock exceeds its alarm or timer limit.");
    }
    const world = incoming.world !== undefined
      ? incoming.world.reduce<WorldCityRecord[]>((acc, entry) => {
        if (acc.length >= MAX_WORLD_CITIES) return acc;
        const parsed = parseWorldCityRecord(entry, acc.length);
        if (parsed !== undefined) acc.push(parsed);
        return acc;
      }, [])
      : this.clock.world;
    const incomingVersion = typeof incoming.version === "number" && Number.isFinite(incoming.version) ? incoming.version : 0;
    const keptStopwatch = this.clock.stopwatch;
    const incomingStopwatch = incoming.stopwatch === undefined ? undefined : parseStopwatchRecord(incoming.stopwatch);
    const stopwatch = incomingStopwatch !== undefined && (keptStopwatch === undefined || clockRecordReplaced(incomingStopwatch, keptStopwatch))
      ? incomingStopwatch
      : keptStopwatch;
    return this.saveClock({
      version: Math.max(this.clock.version, incomingVersion) + 1,
      updatedAtMs: nowMs,
      alarms, timers,
      world,
      deletedAlarmIds,
      deletedTimerIds,
      ...(stopwatch === undefined ? {} : { stopwatch }),
    });
  }

  createAlarm(input: NewAlarm): ClockAlarmRecord {
    return this.createAlarms([input])[0];
  }

  createAlarms(inputs: readonly NewAlarm[]): readonly ClockAlarmRecord[] {
    if (inputs.length === 0) return [];
    if (this.clock.alarms.length + inputs.length > MAX_ALARMS) {
      throw new AlphaStoreCapacityError(`Maximum number of alarms reached (${MAX_ALARMS}).`);
    }
    const ids = new Set([...this.clock.deletedAlarmIds, ...this.clock.alarms.map((entry) => entry.id)]);
    const nowMs = this.now();
    const created = inputs.map((input): ClockAlarmRecord => {
      const hour = clampInt(input.hour, 0, 23);
      const minute = clampInt(input.minute, 0, 59);
      const daysMask = clampInt(input.daysMask ?? 0, 0, 127);
      const enabled = input.enabled ?? true;
      const alarmId = input.id?.trim() || `alarm-${randomUUID().slice(0, 8)}`;
      if (ids.has(alarmId)) throw new ClockIdConflictError("This alarm id has already been used.");
      ids.add(alarmId);
      return {
        id: alarmId,
        hour, minute, daysMask,
        label: (input.label ?? "").trim().slice(0, 200),
        sound: normalizeSound(input.sound),
        vibrate: input.vibrate ?? true,
        enabled,
        snoozeMinutes: clampInt(input.snoozeMinutes ?? DEFAULT_SNOOZE_MINUTES, 1, 60),
        phase: "idle",
        fireAtMs: enabled ? computeNextAlarmFireAtMs(hour, minute, daysMask, nowMs, input.timeZone) : null,
        snoozeUntilMs: null,
        missed: false,
        revision: 1,
        updatedAtMs: nowMs,
      };
    });
    const alarms = [...this.clock.alarms, ...created];
    this.saveClock({ ...this.clock, version: this.clock.version + 1, updatedAtMs: nowMs, alarms });
    return created;
  }

  private replaceAlarm(id: string, updated: ClockAlarmRecord, nowMs: number): ClockAlarmRecord {
    const alarms = this.clock.alarms.map((entry) => (entry.id === id ? updated : entry));
    this.saveClock({ ...this.clock, version: this.clock.version + 1, updatedAtMs: nowMs, alarms });
    return updated;
  }

  private stashReminder(id: string): { readonly existing: ReminderItemRecord; readonly nowMs: number } | undefined {
    const existing = this.reminders.items.find((entry) => entry.id === id);
    if (existing === undefined) return undefined;
    const nowMs = this.now();
    this.deletedItems.delete(id);
    this.deletedItems.set(id, existing);
    while (this.deletedItems.size > maxTombstones) {
      const oldest = this.deletedItems.keys().next().value;
      if (oldest === undefined) break;
      this.deletedItems.delete(oldest);
    }
    return { existing, nowMs };
  }

  updateAlarm(id: string, patch: {
    readonly hour?: number;
    readonly minute?: number;
    readonly daysMask?: number;
    readonly label?: string;
    readonly sound?: ClockSound;
    readonly vibrate?: boolean;
    readonly enabled?: boolean;
    readonly snoozeMinutes?: number;
    readonly phase?: ClockAlarmPhase;
    readonly fireAtMs?: number | null;
    readonly snoozeUntilMs?: number | null;
    readonly missed?: boolean;
    readonly timeZone: string;
  }): ClockAlarmRecord | undefined {
    const existing = this.clock.alarms.find((entry) => entry.id === id);
    if (existing === undefined) return undefined;
    const nowMs = this.now();
    const hour = patch.hour === undefined ? existing.hour : clampInt(patch.hour, 0, 23);
    const minute = patch.minute === undefined ? existing.minute : clampInt(patch.minute, 0, 59);
    const daysMask = patch.daysMask === undefined ? existing.daysMask : clampInt(patch.daysMask, 0, 127);
    const enabled = patch.enabled ?? existing.enabled;
    const phase = enabled ? normalizeAlarmPhase(patch.phase) : "idle";
    const fireAtMs = !enabled
      ? null
      : patch.fireAtMs !== undefined
        ? patch.fireAtMs
        : computeNextAlarmFireAtMs(hour, minute, daysMask, nowMs, patch.timeZone);
    const updated: ClockAlarmRecord = {
      ...existing,
      hour, minute, daysMask,
      label: patch.label === undefined ? existing.label : patch.label.trim().slice(0, 200),
      sound: patch.sound === undefined ? existing.sound : normalizeSound(patch.sound, existing.sound),
      vibrate: patch.vibrate ?? existing.vibrate,
      enabled,
      snoozeMinutes: patch.snoozeMinutes === undefined ? existing.snoozeMinutes : clampInt(patch.snoozeMinutes, 1, 60),
      phase,
      fireAtMs,
      snoozeUntilMs: phase === "snoozed" ? (patch.snoozeUntilMs ?? existing.snoozeUntilMs) : null,
      missed: patch.missed ?? false,
      revision: existing.revision + 1,
      updatedAtMs: nowMs,
    };
    return this.replaceAlarm(id, updated, nowMs);
  }

  snoozeAlarm(id: string, minutes?: number): ClockAlarmRecord | undefined {
    const existing = this.clock.alarms.find((entry) => entry.id === id);
    if (existing === undefined) return undefined;
    const nowMs = this.now();
    const snoozeMinutes = clampInt(minutes ?? existing.snoozeMinutes, 1, 60);
    const until = nowMs + snoozeMinutes * 60_000;
    return this.replaceAlarm(id, {
      ...existing, enabled: true, phase: "snoozed", snoozeUntilMs: until, fireAtMs: until, missed: false,
      revision: existing.revision + 1, updatedAtMs: nowMs,
    }, nowMs);
  }

  dismissAlarm(id: string, timeZone: string): ClockAlarmRecord | undefined {
    const existing = this.clock.alarms.find((entry) => entry.id === id);
    if (existing === undefined) return undefined;
    const nowMs = this.now();
    const repeating = existing.daysMask !== 0;
    return this.replaceAlarm(id, {
      ...existing,
      enabled: repeating ? existing.enabled : false,
      phase: "idle",
      snoozeUntilMs: null,
      missed: false,
      fireAtMs: repeating && existing.enabled ? computeNextAlarmFireAtMs(existing.hour, existing.minute, existing.daysMask, nowMs, timeZone) : null,
      revision: existing.revision + 1,
      updatedAtMs: nowMs,
    }, nowMs);
  }

  deleteAlarm(id: string): ClockAlarmRecord | undefined {
    const existing = this.clock.alarms.find((entry) => entry.id === id);
    if (existing === undefined) return undefined;
    const nowMs = this.now();
    const alarms = this.clock.alarms.filter((entry) => entry.id !== id);
    const deletedAlarmIds = appendTombstone(this.clock.deletedAlarmIds, id);
    this.saveClock({ ...this.clock, version: this.clock.version + 1, updatedAtMs: nowMs, alarms, deletedAlarmIds });
    return existing;
  }

  /**
   * Store a new timer, making room by forgetting the oldest finished (ready, not started) timers when Clock is full.
   * Returns undefined, storing nothing, when every place holds a running, paused or ringing timer.
   */
  createTimer(input: { readonly id?: string; readonly label?: string; readonly durationMs: number; readonly startImmediately?: boolean }): ClockTimerRecord | undefined {
    const nowMs = this.now();
    const { durationMs } = input;
    if (!isWholeNumber(durationMs) || durationMs < 1000 || durationMs > MAX_TIMER_DURATION_MS || !Number.isSafeInteger(nowMs + durationMs)) return undefined;
    const startNow = input.startImmediately ?? true;
    const timerId = input.id?.trim() || `timer-${randomUUID().slice(0, 8)}`;
    if (this.clock.deletedTimerIds.includes(timerId) || this.clock.timers.some((entry) => entry.id === timerId)) {
      throw new ClockIdConflictError("This timer id has already been used.");
    }
    const timer: ClockTimerRecord = {
      id: timerId,
      label: (input.label ?? "").trim().slice(0, 200),
      durationMs,
      remainingMs: durationMs,
      status: startNow ? "running" : "ready",
      startedAtMs: startNow ? nowMs : null,
      endAtMs: startNow ? nowMs + durationMs : null,
      ringStartedAtMs: null,
      revision: 1,
      updatedAtMs: nowMs,
    };
    const others = this.clock.timers;
    const finished = others.filter((entry) => entry.status === "ready").sort((a, b) => a.updatedAtMs - b.updatedAtMs);
    const pruned = new Set(finished.slice(0, Math.max(0, others.length + 1 - MAX_TIMERS)).map((entry) => entry.id));
    const kept = others.filter((entry) => !pruned.has(entry.id));
    if (kept.length + 1 > MAX_TIMERS) return undefined;
    const timers = [...kept, timer];
    const deletedTimerIds = [...pruned].reduce((ids, id) => appendTombstone(ids, id), [...this.clock.deletedTimerIds]);
    this.saveClock({ ...this.clock, version: this.clock.version + 1, updatedAtMs: nowMs, timers, deletedTimerIds });
    return timer;
  }

  updateTimer(id: string, patch: {
    readonly action?: "start" | "pause" | "resume" | "reset" | "dismiss" | "add_time";
    readonly addMs?: number;
    readonly label?: string;
  }): ClockTimerRecord | undefined {
    const nowMs = this.now();
    const existing = this.clockAt(nowMs).timers.find((entry) => entry.id === id);
    if (existing === undefined) return undefined;
    let next: ClockTimerRecord = { ...existing, label: patch.label === undefined ? existing.label : patch.label.trim().slice(0, 200) };
    if (patch.addMs !== undefined && patch.action !== "add_time") return undefined;
    switch (patch.action) {
      case "start":
      case "resume": {
        if (next.status !== (patch.action === "start" ? "ready" : "paused")) return undefined;
        const endAtMs = nowMs + next.remainingMs;
        if (!Number.isSafeInteger(endAtMs)) return undefined;
        next = { ...next, status: "running", startedAtMs: nowMs, endAtMs, ringStartedAtMs: null };
        break;
      }
      case "pause": {
        if (next.status !== "running" || next.endAtMs === null || next.endAtMs <= nowMs) return undefined;
        const remainingMs = Math.min(next.remainingMs, next.endAtMs - nowMs);
        next = { ...next, status: "paused", remainingMs, startedAtMs: null, endAtMs: null, ringStartedAtMs: null };
        break;
      }
      case "reset":
      case "dismiss":
        if (next.status === "ready" || (patch.action === "dismiss" && next.status !== "ringing")) return undefined;
        next = { ...next, status: "ready", remainingMs: next.durationMs, startedAtMs: null, endAtMs: null, ringStartedAtMs: null };
        break;
      case "add_time": {
        const delta = patch.addMs;
        if (next.status === "ready" || !isWholeNumber(delta) || delta === 0) return undefined;
        const remainingMs = next.remainingMs + delta;
        if (!Number.isSafeInteger(nowMs + remainingMs)) return undefined;
        if (next.status === "paused") {
          next = { ...next, remainingMs };
        } else {
          const endAtMs = (next.endAtMs ?? nowMs) + delta;
          if (!Number.isSafeInteger(endAtMs)) return undefined;
          next = { ...next, status: "running", remainingMs, startedAtMs: next.startedAtMs ?? nowMs, endAtMs, ringStartedAtMs: null };
        }
        break;
      }
      case undefined:
        if (patch.label === undefined) return undefined;
        break;
      default:
        return undefined;
    }
    const updated: ClockTimerRecord = { ...next, revision: existing.revision + 1, updatedAtMs: nowMs };
    const timers = this.clock.timers.map((entry) => (entry.id === id ? updated : entry));
    this.saveClock({ ...this.clock, version: this.clock.version + 1, updatedAtMs: nowMs, timers });
    return updated;
  }

  deleteTimer(id: string): ClockTimerRecord | undefined {
    const existing = this.clock.timers.find((entry) => entry.id === id);
    if (existing === undefined) return undefined;
    const nowMs = this.now();
    const timers = this.clock.timers.filter((entry) => entry.id !== id);
    const deletedTimerIds = appendTombstone(this.clock.deletedTimerIds, id);
    this.saveClock({ ...this.clock, version: this.clock.version + 1, updatedAtMs: nowMs, timers, deletedTimerIds });
    return existing;
  }

  /** Move the stopwatch by Clock's stopwatch rules; `changed` is false when its state did not allow `command`. */
  commandStopwatch(command: StopwatchCommand): { readonly stopwatch: ClockStopwatchRecord; readonly changed: boolean } {
    const nowMs = this.now();
    const kept = this.clock.stopwatch;
    const before = stopwatchOf(kept);
    const after = stopwatchCommanded(before, command, nowMs);
    if (JSON.stringify(after) === JSON.stringify(before)) return { stopwatch: kept ?? stopwatchRecord(before, 0, 0), changed: false };
    const stopwatch = stopwatchRecord(after, (kept?.revision ?? 0) + 1, nowMs);
    this.saveClock({ ...this.clock, version: this.clock.version + 1, updatedAtMs: nowMs, stopwatch });
    return { stopwatch, changed: true };
  }

  addWorldCity(input: { readonly id?: string; readonly city: string; readonly region?: string; readonly timeZone: string }): WorldCityRecord {
    const nowMs = this.now();
    const trimmedCity = input.city.trim();
    const trimmedZone = input.timeZone.trim();
    const existing = this.clock.world.find((entry) =>
      entry.city.toLowerCase() === trimmedCity.toLowerCase()
      && entry.timeZone.toLowerCase() === trimmedZone.toLowerCase());
    if (existing !== undefined) return existing;
    if (this.clock.world.length >= MAX_WORLD_CITIES) {
      throw new AlphaStoreCapacityError(`Maximum number of world cities reached (${MAX_WORLD_CITIES}).`);
    }
    const baseId = trimmedZone.toLowerCase().replace(/[^a-z0-9]+/g, "-");
    const citySlug = trimmedCity.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-+|-+$/g, "");
    const defaultId = this.clock.world.some((entry) => entry.id === baseId) && citySlug !== "" ? `${baseId}-${citySlug}` : baseId;
    const city: WorldCityRecord = {
      id: input.id?.trim() || defaultId,
      city: trimmedCity,
      region: (input.region ?? "").trim(),
      timeZone: trimmedZone,
      order: this.clock.world.length,
    };
    const world = [...this.clock.world, city].map((entry, idx) => ({ ...entry, order: idx }));
    this.saveClock({ ...this.clock, version: this.clock.version + 1, updatedAtMs: nowMs, world });
    return city;
  }

  removeWorldCity(id: string): WorldCityRecord | undefined {
    const existing = this.clock.world.find((entry) => entry.id === id)
      ?? this.clock.world.find((entry) => entry.timeZone.toLowerCase() === id.toLowerCase());
    if (existing === undefined) return undefined;
    const nowMs = this.now();
    const world = this.clock.world.filter((entry) => entry.id !== existing.id).map((entry, idx) => ({ ...entry, order: idx }));
    this.saveClock({ ...this.clock, version: this.clock.version + 1, updatedAtMs: nowMs, world });
    return existing;
  }

  /** Current Reminders snapshot. */
  getReminders(): RemindersSnapshot {
    return this.reminders;
  }

  createList(input: { readonly id?: string; readonly name: string; readonly color?: ReminderListColor; readonly icon?: ReminderListIcon }): ReminderListRecord {
    const nowMs = this.now();
    const list: ReminderListRecord = {
      id: input.id?.trim() || `list-${randomUUID().slice(0, 8)}`,
      name: input.name.trim().slice(0, 80),
      color: normalizeListColor(input.color),
      icon: normalizeListIcon(input.icon),
      isDefault: false,
      order: this.reminders.lists.length,
      createdAtMs: nowMs,
      updatedAtMs: nowMs,
    };
    const lists = ensureDefaultList([...this.reminders.lists.filter((entry) => entry.id !== list.id), list], nowMs);
    this.saveReminders({ ...this.reminders, version: this.reminders.version + 1, updatedAtMs: nowMs, lists });
    return list;
  }

  updateList(id: string, patch: { readonly name?: string; readonly color?: ReminderListColor; readonly icon?: ReminderListIcon }): ReminderListRecord | undefined {
    const existing = this.reminders.lists.find((entry) => entry.id === id);
    if (existing === undefined) return undefined;
    const nowMs = this.now();
    const updated: ReminderListRecord = {
      ...existing,
      name: patch.name === undefined ? existing.name : patch.name.trim().slice(0, 80) || existing.name,
      color: patch.color === undefined ? existing.color : normalizeListColor(patch.color, existing.color),
      icon: patch.icon === undefined ? existing.icon : normalizeListIcon(patch.icon, existing.icon),
      updatedAtMs: nowMs,
    };
    const lists = this.reminders.lists.map((entry) => (entry.id === id ? updated : entry));
    this.saveReminders({ ...this.reminders, version: this.reminders.version + 1, updatedAtMs: nowMs, lists });
    return updated;
  }

  deleteList(id: string, mode: "reassign" | "cascade" = "reassign"): ReminderListRecord | undefined {
    if (id === DEFAULT_LIST_ID) return undefined;
    const existing = this.reminders.lists.find((entry) => entry.id === id);
    if (existing === undefined) return undefined;
    const nowMs = this.now();
    const lists = ensureDefaultList(this.reminders.lists.filter((entry) => entry.id !== id), nowMs);
    let deletedAgentTaskIds = [...(this.reminders.deletedAgentTaskIds ?? [])];
    if (mode === "cascade") {
      for (const item of this.reminders.items) {
        if (item.listId === id && item.agentTaskId !== null) {
          deletedAgentTaskIds = appendTombstone(deletedAgentTaskIds, item.agentTaskId);
        }
      }
    }
    const items = mode === "cascade"
      ? this.reminders.items.filter((item) => item.listId !== id)
      : this.reminders.items.map((item) => (item.listId === id ? { ...item, listId: DEFAULT_LIST_ID, revision: item.revision + 1, updatedAtMs: nowMs } : item));
    this.saveReminders({ ...this.reminders, version: this.reminders.version + 1, updatedAtMs: nowMs, lists, items, deletedAgentTaskIds });
    return existing;
  }

  createItem(input: {
    readonly id?: string;
    readonly listId?: string;
    readonly title: string;
    readonly notes?: string;
    readonly dueDate?: string | null;
    readonly dueMinute?: number | null;
    readonly alertMinutes?: number | null;
    readonly recurrence?: ReminderRecurrence;
    readonly priority?: ReminderPriority;
    readonly flagged?: boolean;
    readonly subtasks?: readonly ReminderSubtaskRecord[];
    readonly agentTaskId?: string | null;
  }): ReminderItemRecord {
    const nowMs = this.now();
    const requestedList = input.listId?.trim() || DEFAULT_LIST_ID;
    const listId = this.reminders.lists.some((list) => list.id === requestedList) ? requestedList : DEFAULT_LIST_ID;
    const dueDate = input.dueDate && parseCivilDate(input.dueDate) !== undefined ? input.dueDate.trim() : null;
    const dueMinute = dueDate === null || input.dueMinute === null || input.dueMinute === undefined ? null : clampInt(input.dueMinute, 0, 1439);
    const id = input.id?.trim() || `rem-${randomUUID().slice(0, 8)}`;
    const replaced = this.reminders.items.find((row) => row.id === id) ?? this.deletedItems.get(id);
    const item: ReminderItemRecord = {
      id,
      listId,
      title: reminderTitle(input.title),
      notes: (input.notes ?? "").trim().slice(0, 2000),
      dueDate,
      dueMinute,
      alertMinutes: dueDate === null || input.alertMinutes === null || input.alertMinutes === undefined ? null : clampInt(input.alertMinutes, 0, 1440),
      recurrence: dueDate === null ? "none" : normalizeRecurrence(input.recurrence),
      priority: normalizePriority(input.priority),
      flagged: input.flagged ?? false,
      subtasks: (input.subtasks ?? []).map((sub, idx) => ({ id: sub.id || `sub-${idx + 1}`, title: sub.title.trim(), done: Boolean(sub.done) })),
      completed: false,
      completedAtMs: null,
      snoozedUntilMs: null,
      notifiedAtMs: null,
      agentTaskId: input.agentTaskId ?? null,
      revision: (replaced?.revision ?? 0) + 1,
      createdAtMs: nowMs,
      updatedAtMs: nowMs,
    };
    const items = [...this.reminders.items.filter((entry) => entry.id !== item.id), item];
    this.saveReminders({ ...this.reminders, version: this.reminders.version + 1, updatedAtMs: nowMs, items });
    this.deletedItems.delete(id);
    return item;
  }

  updateItem(id: string, patch: Partial<Omit<ReminderItemRecord, "id" | "createdAtMs">>): ReminderItemRecord | undefined {
    const existing = this.reminders.items.find((entry) => entry.id === id);
    if (existing === undefined) return undefined;
    const nowMs = this.now();
    const listId = patch.listId !== undefined && this.reminders.lists.some((list) => list.id === patch.listId) ? patch.listId : existing.listId;
    const dueDate = patch.dueDate === undefined ? existing.dueDate : patch.dueDate !== null && parseCivilDate(patch.dueDate) !== undefined ? patch.dueDate : null;
    const dueMinute = dueDate === null
      ? null
      : patch.dueMinute === undefined
        ? existing.dueMinute
        : patch.dueMinute === null
          ? null
          : clampInt(patch.dueMinute, 0, 1439);
    const completed = patch.completed ?? existing.completed;
    const updated: ReminderItemRecord = {
      ...existing,
      listId,
      title: patch.title === undefined ? existing.title : reminderTitle(patch.title) || existing.title,
      notes: patch.notes === undefined ? existing.notes : patch.notes.trim().slice(0, 2000),
      dueDate,
      dueMinute,
      alertMinutes: dueDate === null ? null : patch.alertMinutes === undefined ? existing.alertMinutes : patch.alertMinutes === null ? null : clampInt(patch.alertMinutes, 0, 1440),
      recurrence: dueDate === null ? "none" : patch.recurrence === undefined ? existing.recurrence : normalizeRecurrence(patch.recurrence, existing.recurrence),
      priority: patch.priority === undefined ? existing.priority : normalizePriority(patch.priority, existing.priority),
      flagged: patch.flagged ?? existing.flagged,
      subtasks: patch.subtasks ?? existing.subtasks,
      completed,
      completedAtMs: completed ? patch.completedAtMs ?? existing.completedAtMs ?? nowMs : null,
      snoozedUntilMs: patch.snoozedUntilMs === undefined ? existing.snoozedUntilMs : patch.snoozedUntilMs,
      notifiedAtMs: patch.notifiedAtMs === undefined ? existing.notifiedAtMs : patch.notifiedAtMs,
      agentTaskId: patch.agentTaskId === undefined ? existing.agentTaskId : patch.agentTaskId,
      revision: existing.revision + 1,
      updatedAtMs: nowMs,
    };
    let deletedAgentTaskIds = [...(this.reminders.deletedAgentTaskIds ?? [])];
    if (existing.agentTaskId !== null && patch.agentTaskId !== undefined && patch.agentTaskId !== existing.agentTaskId) {
      deletedAgentTaskIds = appendTombstone(deletedAgentTaskIds, existing.agentTaskId);
    }
    const items = this.reminders.items.map((entry) => (entry.id === id ? updated : entry));
    this.saveReminders({ ...this.reminders, version: this.reminders.version + 1, updatedAtMs: nowMs, items, deletedAgentTaskIds });
    return updated;
  }

  completeItem(id: string, timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone): { readonly item: ReminderItemRecord; readonly nextItem: ReminderItemRecord | null } | undefined {
    const existing = this.reminders.items.find((item) => item.id === id);
    if (existing === undefined) return undefined;
    if (existing.completed) return { item: existing, nextItem: null };
    const nowMs = this.now();
    const recurring = existing.recurrence !== "none" && existing.dueDate !== null;
    const next = recurring ? nextFutureOccurrence(existing, nowMs, timeZone) : undefined;
    if (recurring && next === undefined) return undefined;
    const dueAtMs = existing.dueDate === null ? null : civilToEpochMs(existing.dueDate, existing.dueMinute, timeZone);
    const elapsed = next !== undefined && next.skippedDates > 0 ? { skippedDates: next.skippedDates } : {};
    const history = dueAtMs === null ? {} : { history: [...(existing.history ?? []),
      { revision: existing.revision, dueAtMs, completedAtMs: nowMs, ...elapsed }].slice(-32) };
    if (next !== undefined) {
      const advanced: ReminderItemRecord = {
        ...existing,
        dueDate: next.dueDate,
        subtasks: existing.subtasks.map((sub) => ({ ...sub, done: false })),
        completed: false,
        completedAtMs: null,
        ...history,
        snoozedUntilMs: null,
        notifiedAtMs: null,
        revision: existing.revision + 1,
        updatedAtMs: nowMs,
      };
      const items = this.reminders.items.map((entry) => (entry.id === id ? advanced : entry));
      this.saveReminders({ ...this.reminders, version: this.reminders.version + 1, updatedAtMs: nowMs, items });
      return { item: advanced, nextItem: advanced };
    }
    const completed: ReminderItemRecord = {
      ...existing, ...history, completed: true, completedAtMs: nowMs, snoozedUntilMs: null,
      revision: existing.revision + 1, updatedAtMs: nowMs,
    };
    const items = this.reminders.items.map((entry) => (entry.id === id ? completed : entry));
    this.saveReminders({ ...this.reminders, version: this.reminders.version + 1, updatedAtMs: nowMs, items });
    return { item: completed, nextItem: null };
  }

  reopenItem(id: string): ReminderItemRecord | undefined {
    return this.updateItem(id, { completed: false, completedAtMs: null });
  }

  deleteItem(id: string): ReminderItemRecord | undefined {
    const stashed = this.stashReminder(id);
    if (stashed === undefined) return undefined;
    const { existing, nowMs } = stashed;
    const items = this.reminders.items.filter((entry) => entry.id !== id);
    const deletedAgentTaskIds = existing.agentTaskId === null
      ? (this.reminders.deletedAgentTaskIds ?? [])
      : appendTombstone(this.reminders.deletedAgentTaskIds ?? [], existing.agentTaskId);
    this.saveReminders({ ...this.reminders, version: this.reminders.version + 1, updatedAtMs: nowMs, items, deletedAgentTaskIds });
    return existing;
  }

  // spec/agent/index.md, "Standalone Reminders can undo only its exact confirmed completion within five seconds"
  offerCompletionUndo(before: ReminderItemRecord, completed: ReminderItemRecord, after: ReminderItemRecord, version: number, unversioned: boolean): string | undefined {
    const at = completed.updatedAtMs;
    if (before.completed || before.id !== completed.id || before.revision + 1 !== completed.revision ||
      this.reminders.version - version !== after.revision - completed.revision ||
      this.reminders.items.find((row) => row.id === before.id) !== after ||
      !isDeepStrictEqual(after, { ...completed, agentTaskId: after.agentTaskId, revision: after.revision, updatedAtMs: after.updatedAtMs }) ||
      !canRestoreReminderCompletion(after.revision, after.revision, true, this.now() - at)) return undefined;
    const key = randomUUID();
    this.completionUndo = { key, unversioned, before, after, at };
    return unversioned ? undefined : key;
  }

  restoreCompletion(id: string, expectedRevision: number, key: string): ReminderItemRecord | undefined {
    const held = this.completionUndo;
    const current = this.reminders.items.find((row) => row.id === id);
    const now = this.now();
    if (held !== undefined && (now < held.at || now - held.at >= 5000)) this.completionUndo = undefined;
    if (held === undefined || current === undefined ||
      !canRestoreReminderCompletion(expectedRevision, current.revision, held.key === key && held.after === current, now - held.at)) return undefined;
    const restored = { ...held.before, revision: current.revision + 1, agentTaskId: current.agentTaskId, updatedAtMs: now };
    const items = this.reminders.items.map((row) => row === current ? restored : row);
    this.saveReminders({ ...this.reminders, items, version: this.reminders.version + 1, updatedAtMs: now });
    return restored;
  }

  // spec/agent/index.md, "Standalone Reminders can undo only its exact confirmed completion within five seconds"
  restoreItem(id: string, fallback?: unknown): ReminderItemRecord | undefined {
    if (this.reminders.items.some((row) => row.id === id)) {
      const held = this.completionUndo;
      if (!held?.unversioned || held.before.id !== id || !isPlainRecord(fallback)) return undefined;
      const fields = ["id", "revision", "title", "notes", "listId", "dueDate", "dueMinute", "alertMinutes", "recurrence",
        "priority", "flagged", "completed", "subtasks"] as const;
      if (!fields.every((field) => isDeepStrictEqual(fallback[field], held.before[field]))) return undefined;
      return this.restoreCompletion(id, held.after.revision, held.key);
    }
    const nowMs = this.now();
    const stashed = this.deletedItems.get(id);
    if (stashed !== undefined && fallback !== undefined &&
      (!isPlainRecord(fallback) || fallback.revision !== stashed.revision)) return undefined;
    const prior = stashed ?? parseReminderFallback(id, fallback, this.reminders.lists, nowMs);
    if (prior === undefined) return undefined;
    const listId = this.reminders.lists.some((list) => list.id === prior.listId) ? prior.listId : DEFAULT_LIST_ID;
    const restored: ReminderItemRecord = { ...prior, id, listId, agentTaskId: null, revision: prior.revision + 1, updatedAtMs: nowMs };
    const items = [...this.reminders.items, restored];
    this.saveReminders({ ...this.reminders, version: this.reminders.version + 1, updatedAtMs: nowMs, items });
    this.deletedItems.delete(id);
    return restored;
  }

  /** Reconcile scheduled tasks created by `OWNER_REMINDERS` into the default Reminders list. */
  reconcileAgentTasks(tasks: readonly ScheduledTaskView[], timeZone: string): void {
    const nowMs = this.now();
    let changed = false;
    const items = [...this.reminders.items];
    const tombstoned = new Set(this.reminders.deletedAgentTaskIds ?? []);
    for (const task of tasks) {
      if (task.kind !== "personal-assistant.reminder") continue;
      const existingIdx = items.findIndex((item) => item.agentTaskId === task.taskId);
      const source = task.metadata["alphaReminderId"];
      if (typeof source === "string" && source !== "" && items[existingIdx]?.id !== source) continue;
      if (task.status === "Dismissed") {
        if (existingIdx >= 0) {
          items.splice(existingIdx, 1);
          changed = true;
        }
        continue;
      }
      if (existingIdx < 0 && tombstoned.has(task.taskId)) continue;
      const mirrored = items[existingIdx];
      const isTaskOwned = mirrored === undefined || isTaskMirror(mirrored);
      const schedule = isTaskOwned && task.trigger.kind === "cron" ? task.trigger : undefined;
      const completed = schedule === undefined && task.status === "Completed";
      const keptDueMs = mirrored === undefined || mirrored.dueDate === null ? null : civilToEpochMs(mirrored.dueDate, mirrored.dueMinute, timeZone);
      const dueMs = schedule !== undefined
        ? repeatingDueMs(schedule, keptDueMs, mirrored?.completed || (isSettledTask(task) && (task.firedAt ?? 0) >= (keptDueMs ?? 0)), nowMs)
        : task.trigger.kind === "once" ? Date.parse(task.trigger.atIso) : null;
      let dueDate: string | null = null;
      let dueMinute: number | null = null;
      if (dueMs !== null && dueMs === keptDueMs && mirrored !== undefined) {
        ({ dueDate, dueMinute } = mirrored);
      } else if (dueMs !== null && Number.isFinite(dueMs)) {
        dueDate = todayCivilDate(dueMs, timeZone);
        try {
          const parts = new Intl.DateTimeFormat("en-US", { timeZone, hour: "2-digit", minute: "2-digit", hourCycle: "h23" }).formatToParts(new Date(dueMs));
          dueMinute = (Number(parts.find((p) => p.type === "hour")?.value ?? 9) % 24) * 60 + Number(parts.find((p) => p.type === "minute")?.value ?? 0);
        } catch {
          dueMinute = 9 * 60;
        }
      }
      const metaTitle = typeof task.metadata["title"] === "string" ? task.metadata["title"] : "";
      const title = reminderTitle(task.promptInstructions) || reminderTitle(metaTitle);
      const recurrence = schedule === undefined || dueDate === null ? "none" : scheduleRecurrence(schedule.expression);
      if (existingIdx >= 0) {
        const current = mirrored;
        if (current !== undefined) {
          const nextTitle = isTaskOwned && title !== "" ? title : current.title;
          const nextDueDate = isTaskOwned && dueDate !== null ? dueDate : current.dueDate;
          const nextDueMinute = isTaskOwned && dueDate !== null ? dueMinute : current.dueMinute;
          const nextAlertMinutes = nextDueDate === null ? null : isTaskOwned && current.dueDate === null ? 0 : current.alertMinutes;
          const nextRecurrence = schedule === undefined ? current.recurrence : recurrence;
          const nextOccurrence = schedule !== undefined && dueMs !== keptDueMs;
          if (current.completed !== completed || current.title !== nextTitle || current.dueDate !== nextDueDate || current.dueMinute !== nextDueMinute || current.alertMinutes !== nextAlertMinutes || current.recurrence !== nextRecurrence) {
            items[existingIdx] = {
              ...current,
              title: nextTitle,
              dueDate: nextDueDate,
              dueMinute: nextDueMinute,
              alertMinutes: nextAlertMinutes,
              recurrence: nextRecurrence,
              ...(nextOccurrence ? { snoozedUntilMs: null, notifiedAtMs: null } : {}),
              completed,
              completedAtMs: completed ? (current.completedAtMs ?? nowMs) : null,
              revision: current.revision + 1,
              updatedAtMs: nowMs,
            };
            changed = true;
          }
        }
        continue;
      }
      const notes = typeof task.metadata["body"] === "string" ? task.metadata["body"].trim().slice(0, 2000) : "";
      const priority = normalizePriority(task.metadata["priority"]);
      items.push({
        id: `${taskMirrorPrefix}${task.taskId}`,
        listId: DEFAULT_LIST_ID,
        title: title || "Reminder",
        notes,
        dueDate,
        dueMinute,
        alertMinutes: dueDate !== null ? 0 : null,
        recurrence,
        priority,
        flagged: false,
        subtasks: [],
        completed,
        completedAtMs: completed ? nowMs : null,
        snoozedUntilMs: null,
        notifiedAtMs: null,
        agentTaskId: task.taskId,
        revision: 1,
        createdAtMs: nowMs,
        updatedAtMs: nowMs,
      });
      changed = true;
    }
    if (changed) this.saveReminders({ ...this.reminders, version: this.reminders.version + 1, updatedAtMs: nowMs, items });
  }
}
