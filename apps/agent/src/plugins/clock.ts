// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { ClockAlarmRecord, ClockStopwatchRecord, ClockTimerRecord } from "@repo/launcher-records";
import { readTurnContext, showsApp, turnNotes } from "@elizaos/agent-host";
import { type StopwatchCommand, stopwatchElapsed } from "../../gen/agent.ts";
import {
  type AlphaAppsStore, addCivilDays, AlphaStoreCapacityError, DEFAULT_SNOOZE_MINUTES, isValidTimeZone, normalizeSound, parseClockSyncPayload, parseSound, stopwatchOf, todayCivilDate,
} from "./store.ts";
import { DestructiveActionGate, askFirstConfirmedParam } from "./ask-first.ts";
import {
  type AgentAction, type AgentProvider, type AgentRoute, asRecord, readBoolean, readNumber, readRawString, readString,
} from "./types.ts";

interface CityEntry {
  readonly city: string;
  readonly region: string;
  readonly timeZone: string;
  readonly aliases?: readonly string[];
}

const WORLD_CITIES: readonly CityEntry[] = [
  { city: "New York", region: "United States", timeZone: "America/New_York", aliases: ["nyc", "manhattan", "est", "edt", "dc", "washington", "washington dc"] },
  { city: "Los Angeles", region: "United States", timeZone: "America/Los_Angeles", aliases: ["la"] },
  { city: "Chicago", region: "United States", timeZone: "America/Chicago", aliases: ["cst", "cdt"] },
  { city: "Denver", region: "United States", timeZone: "America/Denver", aliases: ["mst", "mdt"] },
  { city: "Phoenix", region: "United States", timeZone: "America/Phoenix", aliases: ["arizona"] },
  { city: "San Francisco", region: "United States", timeZone: "America/Los_Angeles", aliases: ["sf", "bay area", "pst", "pdt"] },
  { city: "Seattle", region: "United States", timeZone: "America/Los_Angeles" },
  { city: "Miami", region: "United States", timeZone: "America/New_York" },
  { city: "Boston", region: "United States", timeZone: "America/New_York" },
  { city: "Atlanta", region: "United States", timeZone: "America/New_York" },
  { city: "Dallas", region: "United States", timeZone: "America/Chicago" },
  { city: "Houston", region: "United States", timeZone: "America/Chicago" },
  { city: "Anchorage", region: "United States", timeZone: "America/Anchorage", aliases: ["alaska"] },
  { city: "Honolulu", region: "United States", timeZone: "Pacific/Honolulu", aliases: ["hawaii"] },
  { city: "Toronto", region: "Canada", timeZone: "America/Toronto" },
  { city: "Vancouver", region: "Canada", timeZone: "America/Vancouver" },
  { city: "Montreal", region: "Canada", timeZone: "America/Toronto" },
  { city: "Calgary", region: "Canada", timeZone: "America/Edmonton" },
  { city: "Halifax", region: "Canada", timeZone: "America/Halifax" },
  { city: "St. John's", region: "Canada", timeZone: "America/St_Johns", aliases: ["st johns"] },
  { city: "Mexico City", region: "Mexico", timeZone: "America/Mexico_City", aliases: ["cdmx"] },
  { city: "Monterrey", region: "Mexico", timeZone: "America/Monterrey" },
  { city: "Tijuana", region: "Mexico", timeZone: "America/Tijuana" },
  { city: "Guatemala City", region: "Guatemala", timeZone: "America/Guatemala" },
  { city: "San Jose", region: "Costa Rica", timeZone: "America/Costa_Rica" },
  { city: "Panama City", region: "Panama", timeZone: "America/Panama" },
  { city: "Havana", region: "Cuba", timeZone: "America/Havana" },
  { city: "Kingston", region: "Jamaica", timeZone: "America/Jamaica" },
  { city: "San Juan", region: "Puerto Rico", timeZone: "America/Puerto_Rico" },
  { city: "Bogota", region: "Colombia", timeZone: "America/Bogota" },
  { city: "Lima", region: "Peru", timeZone: "America/Lima" },
  { city: "Quito", region: "Ecuador", timeZone: "America/Guayaquil" },
  { city: "Caracas", region: "Venezuela", timeZone: "America/Caracas" },
  { city: "Santiago", region: "Chile", timeZone: "America/Santiago" },
  { city: "Buenos Aires", region: "Argentina", timeZone: "America/Argentina/Buenos_Aires" },
  { city: "Montevideo", region: "Uruguay", timeZone: "America/Montevideo" },
  { city: "Sao Paulo", region: "Brazil", timeZone: "America/Sao_Paulo", aliases: ["sao paulo", "brazil"] },
  { city: "Rio de Janeiro", region: "Brazil", timeZone: "America/Sao_Paulo", aliases: ["rio"] },
  { city: "Reykjavik", region: "Iceland", timeZone: "Atlantic/Reykjavik" },
  { city: "Ponta Delgada", region: "Portugal", timeZone: "Atlantic/Azores", aliases: ["azores"] },
  { city: "London", region: "United Kingdom", timeZone: "Europe/London", aliases: ["uk", "gmt", "bst"] },
  { city: "Dublin", region: "Ireland", timeZone: "Europe/Dublin" },
  { city: "Lisbon", region: "Portugal", timeZone: "Europe/Lisbon" },
  { city: "Madrid", region: "Spain", timeZone: "Europe/Madrid" },
  { city: "Barcelona", region: "Spain", timeZone: "Europe/Madrid" },
  { city: "Paris", region: "France", timeZone: "Europe/Paris", aliases: ["cet", "cest"] },
  { city: "Brussels", region: "Belgium", timeZone: "Europe/Brussels" },
  { city: "Amsterdam", region: "Netherlands", timeZone: "Europe/Amsterdam" },
  { city: "Berlin", region: "Germany", timeZone: "Europe/Berlin" },
  { city: "Munich", region: "Germany", timeZone: "Europe/Berlin" },
  { city: "Frankfurt", region: "Germany", timeZone: "Europe/Berlin" },
  { city: "Zurich", region: "Switzerland", timeZone: "Europe/Zurich" },
  { city: "Geneva", region: "Switzerland", timeZone: "Europe/Zurich" },
  { city: "Vienna", region: "Austria", timeZone: "Europe/Vienna" },
  { city: "Rome", region: "Italy", timeZone: "Europe/Rome" },
  { city: "Milan", region: "Italy", timeZone: "Europe/Rome" },
  { city: "Prague", region: "Czechia", timeZone: "Europe/Prague", aliases: ["czech republic"] },
  { city: "Warsaw", region: "Poland", timeZone: "Europe/Warsaw" },
  { city: "Budapest", region: "Hungary", timeZone: "Europe/Budapest" },
  { city: "Copenhagen", region: "Denmark", timeZone: "Europe/Copenhagen" },
  { city: "Oslo", region: "Norway", timeZone: "Europe/Oslo" },
  { city: "Stockholm", region: "Sweden", timeZone: "Europe/Stockholm" },
  { city: "Helsinki", region: "Finland", timeZone: "Europe/Helsinki" },
  { city: "Tallinn", region: "Estonia", timeZone: "Europe/Tallinn" },
  { city: "Riga", region: "Latvia", timeZone: "Europe/Riga" },
  { city: "Vilnius", region: "Lithuania", timeZone: "Europe/Vilnius" },
  { city: "Athens", region: "Greece", timeZone: "Europe/Athens" },
  { city: "Bucharest", region: "Romania", timeZone: "Europe/Bucharest" },
  { city: "Sofia", region: "Bulgaria", timeZone: "Europe/Sofia" },
  { city: "Kyiv", region: "Ukraine", timeZone: "Europe/Kyiv", aliases: ["kiev"] },
  { city: "Istanbul", region: "Turkey", timeZone: "Europe/Istanbul" },
  { city: "Moscow", region: "Russia", timeZone: "Europe/Moscow" },
  { city: "Casablanca", region: "Morocco", timeZone: "Africa/Casablanca" },
  { city: "Algiers", region: "Algeria", timeZone: "Africa/Algiers" },
  { city: "Tunis", region: "Tunisia", timeZone: "Africa/Tunis" },
  { city: "Cairo", region: "Egypt", timeZone: "Africa/Cairo" },
  { city: "Lagos", region: "Nigeria", timeZone: "Africa/Lagos" },
  { city: "Accra", region: "Ghana", timeZone: "Africa/Accra" },
  { city: "Nairobi", region: "Kenya", timeZone: "Africa/Nairobi" },
  { city: "Addis Ababa", region: "Ethiopia", timeZone: "Africa/Addis_Ababa" },
  { city: "Johannesburg", region: "South Africa", timeZone: "Africa/Johannesburg" },
  { city: "Cape Town", region: "South Africa", timeZone: "Africa/Johannesburg" },
  { city: "Jerusalem", region: "Israel", timeZone: "Asia/Jerusalem" },
  { city: "Tel Aviv", region: "Israel", timeZone: "Asia/Jerusalem" },
  { city: "Beirut", region: "Lebanon", timeZone: "Asia/Beirut" },
  { city: "Amman", region: "Jordan", timeZone: "Asia/Amman" },
  { city: "Riyadh", region: "Saudi Arabia", timeZone: "Asia/Riyadh" },
  { city: "Doha", region: "Qatar", timeZone: "Asia/Qatar" },
  { city: "Kuwait City", region: "Kuwait", timeZone: "Asia/Kuwait" },
  { city: "Dubai", region: "United Arab Emirates", timeZone: "Asia/Dubai", aliases: ["uae"] },
  { city: "Muscat", region: "Oman", timeZone: "Asia/Muscat" },
  { city: "Tehran", region: "Iran", timeZone: "Asia/Tehran" },
  { city: "Kabul", region: "Afghanistan", timeZone: "Asia/Kabul" },
  { city: "Tbilisi", region: "Georgia", timeZone: "Asia/Tbilisi" },
  { city: "Baku", region: "Azerbaijan", timeZone: "Asia/Baku" },
  { city: "Karachi", region: "Pakistan", timeZone: "Asia/Karachi" },
  { city: "Lahore", region: "Pakistan", timeZone: "Asia/Karachi" },
  { city: "Tashkent", region: "Uzbekistan", timeZone: "Asia/Tashkent" },
  { city: "Almaty", region: "Kazakhstan", timeZone: "Asia/Almaty" },
  { city: "Mumbai", region: "India", timeZone: "Asia/Kolkata", aliases: ["india", "ist", "bombay"] },
  { city: "New Delhi", region: "India", timeZone: "Asia/Kolkata", aliases: ["delhi"] },
  { city: "Bengaluru", region: "India", timeZone: "Asia/Kolkata", aliases: ["bangalore"] },
  { city: "Colombo", region: "Sri Lanka", timeZone: "Asia/Colombo" },
  { city: "Kathmandu", region: "Nepal", timeZone: "Asia/Kathmandu" },
  { city: "Dhaka", region: "Bangladesh", timeZone: "Asia/Dhaka" },
  { city: "Yangon", region: "Myanmar", timeZone: "Asia/Yangon", aliases: ["rangoon"] },
  { city: "Bangkok", region: "Thailand", timeZone: "Asia/Bangkok" },
  { city: "Ho Chi Minh City", region: "Vietnam", timeZone: "Asia/Ho_Chi_Minh", aliases: ["saigon", "hcmc"] },
  { city: "Hanoi", region: "Vietnam", timeZone: "Asia/Ho_Chi_Minh" },
  { city: "Jakarta", region: "Indonesia", timeZone: "Asia/Jakarta" },
  { city: "Singapore", region: "Singapore", timeZone: "Asia/Singapore", aliases: ["sg"] },
  { city: "Kuala Lumpur", region: "Malaysia", timeZone: "Asia/Kuala_Lumpur", aliases: ["kl"] },
  { city: "Manila", region: "Philippines", timeZone: "Asia/Manila" },
  { city: "Hong Kong", region: "Hong Kong", timeZone: "Asia/Hong_Kong", aliases: ["hk"] },
  { city: "Taipei", region: "Taiwan", timeZone: "Asia/Taipei" },
  { city: "Shanghai", region: "China", timeZone: "Asia/Shanghai", aliases: ["china"] },
  { city: "Beijing", region: "China", timeZone: "Asia/Shanghai" },
  { city: "Shenzhen", region: "China", timeZone: "Asia/Shanghai" },
  { city: "Seoul", region: "South Korea", timeZone: "Asia/Seoul", aliases: ["korea", "kst"] },
  { city: "Tokyo", region: "Japan", timeZone: "Asia/Tokyo", aliases: ["japan", "jst"] },
  { city: "Osaka", region: "Japan", timeZone: "Asia/Tokyo" },
  { city: "Perth", region: "Australia", timeZone: "Australia/Perth" },
  { city: "Adelaide", region: "Australia", timeZone: "Australia/Adelaide" },
  { city: "Darwin", region: "Australia", timeZone: "Australia/Darwin" },
  { city: "Brisbane", region: "Australia", timeZone: "Australia/Brisbane" },
  { city: "Sydney", region: "Australia", timeZone: "Australia/Sydney" },
  { city: "Melbourne", region: "Australia", timeZone: "Australia/Melbourne" },
  { city: "Auckland", region: "New Zealand", timeZone: "Pacific/Auckland" },
  { city: "Wellington", region: "New Zealand", timeZone: "Pacific/Auckland" },
  { city: "Suva", region: "Fiji", timeZone: "Pacific/Fiji" },
  { city: "UTC", region: "Coordinated Universal Time", timeZone: "UTC", aliases: ["gmt", "universal"] },
];

/** Resolve a city name, alias, or IANA timezone identifier to a curated city entry. */
export function resolveWorldCity(query: string): { readonly city: string; readonly region: string; readonly timeZone: string } | undefined {
  const cleaned = query.trim();
  if (cleaned === "") return undefined;
  const lower = cleaned.toLowerCase();
  const exact = WORLD_CITIES.find((entry) =>
    entry.city.toLowerCase() === lower
    || entry.timeZone.toLowerCase() === lower
    || (entry.aliases?.some((alias) => alias === lower) ?? false));
  if (exact !== undefined) return { city: exact.city, region: exact.region, timeZone: exact.timeZone };
  const partial = WORLD_CITIES.find((entry) =>
    entry.city.toLowerCase().includes(lower)
    || lower.includes(entry.city.toLowerCase())
    || entry.region.toLowerCase() === lower);
  if (partial !== undefined) return { city: partial.city, region: partial.region, timeZone: partial.timeZone };
  if (isValidTimeZone(cleaned)) {
    const cityPart = cleaned.split("/").pop()?.replace(/_/g, " ") ?? cleaned;
    return { city: cityPart, region: cleaned, timeZone: cleaned };
  }
  return undefined;
}

/** Format an epoch timestamp in a given IANA time zone as a readable clock string. */
export function formatClockTime(nowMs: number, timeZone: string): string {
  try {
    return new Intl.DateTimeFormat("en-US", {
      timeZone, weekday: "short", month: "short", day: "numeric", hour: "numeric", minute: "2-digit", timeZoneName: "short",
    }).format(new Date(nowMs));
  } catch {
    return new Date(nowMs).toISOString();
  }
}

function formatHourMinute(hour: number, minute: number): string {
  const suffix = hour >= 12 ? "PM" : "AM";
  const displayHour = hour % 12 === 0 ? 12 : hour % 12;
  return `${displayHour}:${String(minute).padStart(2, "0")} ${suffix}`;
}

function formatDuration(ms: number): string {
  const remaining = Math.max(0, Math.ceil(ms / 1000));
  const parts: string[] = [];
  const hours = Math.trunc(remaining / 3600);
  const minutes = Math.trunc((remaining % 3600) / 60);
  const seconds = remaining % 60;
  if (hours > 0) parts.push(`${hours}h`, `${minutes}m`);
  else if (minutes > 0) parts.push(`${minutes}m`);
  if (seconds > 0 || parts.length === 0) parts.push(`${seconds}s`);
  return parts.join(" ");
}

const dayBits = new Map(Object.entries({
  sunday: 1, monday: 2, tuesday: 4, wednesday: 8, thursday: 16, friday: 32, saturday: 64,
  sun: 1, mon: 2, tue: 4, wed: 8, thu: 16, fri: 32, sat: 64,
  weekdays: 62, weekday: 62, weekends: 65, weekend: 65, daily: 127, everyday: 127, "every day": 127,
}));

const dayNames = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"] as const;

/** The days a mask repeats on, as the owner reads them: every day, weekdays, weekends, or each day named. */
function repeatDays(mask: number): string {
  if (mask === 127) return "every day";
  if (mask === 62) return "every weekday";
  if (mask === 65) return "every weekend";
  return `every ${dayNames.filter((_, day) => (mask & (1 << day)) !== 0).join(", ")}`;
}

/** The repeat days the model named, each by its name or as weekdays, weekends or daily, as a mask; any name that is no day is returned for it to correct. */
function parseDaysMask(input: unknown): { readonly mask: number } | { readonly unknown: readonly string[] } {
  if (typeof input === "number" && Number.isFinite(input)) return { mask: Math.max(0, Math.min(127, Math.trunc(input))) };
  const values: readonly unknown[] = Array.isArray(input) ? input : input === undefined || input === null ? [] : [input];
  const unknown: string[] = [];
  let mask = 0;
  for (const day of values) {
    const name = typeof day === "string" ? day : "non-text value";
    const bit = dayBits.get(name.trim().toLowerCase());
    if (bit === undefined) unknown.push(name);
    else mask |= bit;
  }
  return unknown.length > 0 ? { unknown } : { mask };
}

const unknownDays = (unknown: readonly string[]) =>
  ({ success: false, text: `Not a day of the week: ${unknown.join(", ")}. Name each repeat day, sunday to saturday, or weekdays, weekends or daily, or leave days out for an alarm that rings once.` });

function parseAlarmTime(params: Record<string, unknown>): { readonly hour: number; readonly minute: number } | undefined {
  const hourParam = readNumber(params, "hour");
  if (hourParam === undefined) return undefined;
  return { hour: Math.max(0, Math.min(23, Math.trunc(hourParam))), minute: Math.max(0, Math.min(59, Math.trunc(readNumber(params, "minute") ?? 0))) };
}

function parseTimerDurationMs(params: Record<string, unknown>): number | undefined {
  const directMs = readNumber(params, "durationMs");
  if (directMs !== undefined && directMs > 0) return directMs;
  const directSec = readNumber(params, "durationSeconds") ?? readNumber(params, "addSeconds");
  if (directSec !== undefined && directSec > 0) return directSec * 1000;
  const total = (readNumber(params, "hours") ?? 0) * 3600 + (readNumber(params, "minutes") ?? 0) * 60 + (readNumber(params, "seconds") ?? 0);
  return total > 0 ? total * 1000 : undefined;
}

/**
 * The one alarm the model named: by id, by label, or by its time; an update names it by id, since its label and time are the new ones.
 * An id that is no alarm's names the one alarm with that label, as when the model gives the label where the id is asked.
 * A label that names no single alarm leaves the time to name it. When neither names one, only the sole candidate is acted on:
 * for snooze and dismiss the only alarm ringing, and when the model named nothing at all, the only alarm. Nothing is guessed:
 * a ringing alarm never wins over the one named.
 */
function findAlarmTarget(alarms: readonly ClockAlarmRecord[], params: Record<string, unknown>, op: string): ClockAlarmRecord | undefined {
  const id = readString(params, "id");
  const labelled = (name: string) => {
    const matches = alarms.filter((entry) => entry.label.toLowerCase() === name.toLowerCase());
    return matches.length === 1 ? matches[0] : undefined;
  };
  if (id !== undefined) return alarms.find((entry) => entry.id === id) ?? (op === "update" ? undefined : labelled(id));
  if (op === "update") return alarms.length === 1 ? alarms[0] : undefined;
  const label = readString(params, "label");
  const byLabel = label === undefined ? undefined : labelled(label);
  if (byLabel !== undefined) return byLabel;
  const time = parseAlarmTime(params);
  const byTime = time === undefined ? [] : alarms.filter((entry) => entry.hour === time.hour && entry.minute === time.minute);
  if (byTime.length === 1) return byTime[0];
  const ringing = alarms.filter((entry) => entry.phase === "ringing");
  if ((op === "snooze" || op === "dismiss") && ringing.length === 1) return ringing[0];
  return label === undefined && time === undefined && alarms.length === 1 ? alarms[0] : undefined;
}

const liveTimer = (timer: ClockTimerRecord) => timer.status === "running" || timer.status === "paused" || timer.status === "ringing";

/**
 * The one timer the model named, by id or label; a label that names no single timer leaves the ringing check. When the model
 * named none, only the sole candidate: for dismiss the only timer ringing, else the only live one, as the Clock context lists them.
 */
function findTimerTarget(timers: readonly ClockTimerRecord[], params: Record<string, unknown>, op: string): ClockTimerRecord | undefined {
  const id = readString(params, "id");
  if (id !== undefined) return timers.find((entry) => entry.id === id);
  const label = readString(params, "label")?.toLowerCase();
  const byLabel = label === undefined ? [] : timers.filter((entry) => liveTimer(entry) && entry.label.toLowerCase() === label);
  if (byLabel.length === 1) return byLabel[0];
  const ringing = timers.filter((entry) => entry.status === "ringing");
  if (op === "dismiss" && ringing.length === 1) return ringing[0];
  const live = timers.filter(liveTimer);
  return label === undefined && live.length === 1 ? live[0] : undefined;
}

function inferAlarmOp(params: Record<string, unknown>): string {
  return readString(params, "action")?.toLowerCase() ?? readString(params, "op")?.toLowerCase() ?? "set";
}

function inferTimerOp(params: Record<string, unknown>): string {
  return readString(params, "action")?.toLowerCase() ?? readString(params, "op")?.toLowerCase() ?? "start";
}

function inferWorldOp(params: Record<string, unknown>): string {
  return readString(params, "action")?.toLowerCase() ?? readString(params, "op")?.toLowerCase() ?? "time_in";
}


/** One alarm as the model reads it: its time, label, repeat days, state, when it next rings, and its id. */
function alarmLine(alarm: ClockAlarmRecord, timeZone: string): string {
  return `${formatHourMinute(alarm.hour, alarm.minute)}${alarm.label ? ` "${alarm.label}"` : ""}${repeating(alarm)} ${alarm.enabled ? alarm.phase : "off"}${nextRing(alarm, timeZone)} [${alarm.id}]`;
}

/** The days an alarm repeats on, or nothing for one that rings once. */
function repeating(alarm: ClockAlarmRecord): string {
  return alarm.daysMask === 0 ? "" : `, ${repeatDays(alarm.daysMask)}`;
}

/** When an enabled alarm next rings, in the owner's zone, so a question about today or tomorrow is answered from it. */
function nextRing(alarm: ClockAlarmRecord, timeZone: string): string {
  return alarm.enabled && alarm.fireAtMs !== null ? `, next rings ${formatClockTime(alarm.fireAtMs, timeZone)}` : "";
}

/** Whether an enabled alarm rings on `day`, a civil date in the owner's zone: its next ring falls on it, or it repeats on that weekday after its next ring. */
function ringsOn(alarm: ClockAlarmRecord, day: string, timeZone: string): boolean {
  const next = alarm.snoozeUntilMs ?? alarm.fireAtMs;
  if (!alarm.enabled || next === null) return false;
  const nextDay = todayCivilDate(next, timeZone);
  return nextDay === day || (alarm.daysMask !== 0 && day > nextDay && (alarm.daysMask & (1 << new Date(`${day}T12:00:00Z`).getUTCDay())) !== 0);
}

/** The alarms the agent's last delete removed, so asking to undo it brings them back as they were; the next delete replaces them, and a restore or a restart forgets them. */
interface LastDeleted { alarms: readonly ClockAlarmRecord[] }

function listAlarms(store: AlphaAppsStore, timeZone: string, params: Record<string, unknown>) {
  const nowMs = store.now();
  const alarms = store.getClock().alarms;
  const now = `Now: ${formatClockTime(nowMs, timeZone)}.`;
  const asked = readString(params, "day")?.toLowerCase();
  if (asked === undefined) {
    const lines = alarms.map((alarm) => alarmLine(alarm, timeZone));
    return { success: true, text: lines.length === 0 ? "No alarms set." : `${now}\nAlarms:\n${lines.join("\n")}`, data: { op: "list", alarms, readOnlyOperation: true } };
  }
  const today = todayCivilDate(nowMs, timeZone);
  const day = asked === "today" ? today : asked === "tomorrow" ? addCivilDays(today, 1) : /^\d{4}-\d{2}-\d{2}$/.test(asked) ? asked : undefined;
  if (day === undefined) return { success: false, text: `Name the day as today, tomorrow or YYYY-MM-DD, not "${asked}".` };
  const named = day === today ? `today, ${day}` : day === addCivilDays(today, 1) ? `tomorrow, ${day}` : day;
  const ringing = alarms.filter((alarm) => ringsOn(alarm, day, timeZone));
  const text = ringing.length === 0 ? `${now}\nNo alarm rings ${named}.` : `${now}\nAlarms that ring ${named}:\n${ringing.map((alarm) => alarmLine(alarm, timeZone)).join("\n")}`;
  return { success: true, text, data: { op: "list", day, alarms: ringing, readOnlyOperation: true } };
}

function restoreAlarms(store: AlphaAppsStore, timeZone: string, lastDeleted: LastDeleted) {
  if (lastDeleted.alarms.length === 0) return { success: false, text: "No alarm deleted here since the agent started is waiting to come back; set it again by its time." };
  try {
    const restored = lastDeleted.alarms.map((alarm) => store.createAlarm({
      hour: alarm.hour, minute: alarm.minute, daysMask: alarm.daysMask, label: alarm.label, sound: alarm.sound,
      vibrate: alarm.vibrate, enabled: alarm.enabled, snoozeMinutes: alarm.snoozeMinutes, timeZone,
    }));
    lastDeleted.alarms = [];
    const told = restored.map((alarm) => `${formatHourMinute(alarm.hour, alarm.minute)}${alarm.label ? ` "${alarm.label}"` : ""}${repeating(alarm)}${alarm.enabled ? nextRing(alarm, timeZone) : ", off as it was"}`);
    return { success: true, text: `Restored the deleted alarm${restored.length === 1 ? "" : "s"}: ${told.join("; ")}.`, data: { op: "restore", alarms: restored } };
  } catch (error) {
    if (error instanceof AlphaStoreCapacityError) return { success: false, text: error.message };
    throw error;
  }
}

function handleClockAlarm(
  store: AlphaAppsStore,
  timeZone: string,
  params: Record<string, unknown>,
  message: ClockMessage,
  gate: DestructiveActionGate,
  lastDeleted: LastDeleted,
) {
  const op = inferAlarmOp(params);
  const snapshot = store.getClock();
  if (op === "list") return listAlarms(store, timeZone, params);
  if (op === "restore") return restoreAlarms(store, timeZone, lastDeleted);
  if (op === "delete_all") {
    if (snapshot.alarms.length > 0) {
      const targetIds = snapshot.alarms.map((alarm) => alarm.id).sort();
      const blocked = gate.requireConfirmation({
        message,
        params,
        action: "CLOCK_ALARM",
        op,
        targetKey: `delete_all:${targetIds.join(",")}`,
        summary: `deleting all ${snapshot.alarms.length} alarm${snapshot.alarms.length === 1 ? "" : "s"}`,
        nowMs: store.now(),
        targets: targetIds,
      });
      if (blocked !== undefined) return blocked;
    }
    const removed = snapshot.alarms.flatMap((alarm) => store.deleteAlarm(alarm.id) ?? []);
    if (removed.length > 0) lastDeleted.alarms = removed;
    const left = store.getClock().alarms.length;
    const told = removed.length === 0 ? "There were no alarms to delete." : `Deleted ${removed.length} alarm${removed.length === 1 ? "" : "s"}: ${removed.map((alarm) => formatHourMinute(alarm.hour, alarm.minute)).join(", ")}.`;
    return { success: left === 0, text: left === 0 ? told : `${told} ${left} could not be deleted.`, data: { op, alarms: removed } };
  }
  if (op === "disable_all") {
    const enabledAlarms = snapshot.alarms.filter((alarm) => alarm.enabled);
    if (enabledAlarms.length > 0) {
      const targetIds = enabledAlarms.map((alarm) => alarm.id).sort();
      const blocked = gate.requireConfirmation({
        message,
        params,
        action: "CLOCK_ALARM",
        op,
        targetKey: `disable_all:${targetIds.join(",")}`,
        summary: `turning off all ${enabledAlarms.length} enabled alarm${enabledAlarms.length === 1 ? "" : "s"}`,
        nowMs: store.now(),
        targets: targetIds,
      });
      if (blocked !== undefined) return blocked;
    }
    const turnedOff = enabledAlarms.flatMap((alarm) => store.updateAlarm(alarm.id, { enabled: false, timeZone }) ?? []);
    const left = store.getClock().alarms.filter((alarm) => alarm.enabled).length;
    const told = turnedOff.length === 0 ? "Every alarm was already off." : `Turned off ${turnedOff.length} alarm${turnedOff.length === 1 ? "" : "s"}: ${turnedOff.map((alarm) => formatHourMinute(alarm.hour, alarm.minute)).join(", ")}. They are kept, to turn on again.`;
    return { success: left === 0, ...(left === 0 ? { turnComplete: true } : {}), text: left === 0 ? told : `${told} ${left} could not be turned off.`, data: { op, alarms: turnedOff } };
  }
  if (op === "set" || op === "create") {
    const parsed = parseAlarmTime(params);
    if (parsed === undefined) return { success: false, text: "Please specify an alarm time (for example, 7:30 AM)." };
    const days = parseDaysMask(params.daysMask ?? params.days);
    if ("unknown" in days) return unknownDays(days.unknown);
    try {
      const created = store.createAlarm({
        hour: parsed.hour,
        minute: parsed.minute,
        daysMask: days.mask,
        label: readString(params, "label") ?? "",
        sound: normalizeSound(params.sound),
        vibrate: readBoolean(params, "vibrate") ?? true,
        enabled: readBoolean(params, "enabled") ?? true,
        snoozeMinutes: readNumber(params, "snoozeMinutes") ?? DEFAULT_SNOOZE_MINUTES,
        timeZone,
      });
      const text = `Alarm set for ${formatHourMinute(created.hour, created.minute)}${created.label ? ` (${created.label})` : ""}${repeating(created)}${created.enabled ? "" : ", turned off"}${nextRing(created, timeZone)}.`;
      const data = { op: "set", alarm: created };
      if (created.daysMask !== 0 || created.fireAtMs === null) return { success: true, turnComplete: true, text, data };
      const today = todayCivilDate(created.updatedAtMs, timeZone);
      const fireDay = todayCivilDate(created.fireAtMs, timeZone);
      const when = fireDay === today ? "today, " : fireDay === addCivilDays(today, 1) ? "tomorrow, " : "";
      const userFacingText = `Alarm set for ${when}${formatClockTime(created.fireAtMs, timeZone)}.`;
      return { success: true, turnComplete: true, text, userFacingText, verifiedUserFacing: true, data };
    } catch (error) {
      if (error instanceof AlphaStoreCapacityError) return { success: false, text: error.message };
      throw error;
    }
  }
  if (op !== "snooze" && op !== "dismiss" && op !== "delete" && op !== "toggle" && op !== "update") {
    return { success: false, text: `Unknown alarm action "${op}".` };
  }
  const target = findAlarmTarget(snapshot.alarms, params, op);
  if (target === undefined) return { success: false, text: "No single alarm matches: name it by its id from the Clock context." };
  const quiet = (nothing: string) => {
    const text = `The ${formatHourMinute(target.hour, target.minute)}${target.label ? ` "${target.label}"` : ""} alarm ${nothing}.`;
    return { success: false, text, userFacingText: text, verifiedUserFacing: true };
  };
  if (op === "snooze" && target.phase !== "ringing") return quiet("is not ringing, so there is nothing to snooze");
  if (op === "dismiss" && target.phase !== "ringing" && target.phase !== "snoozed") return quiet("is not ringing or snoozed, so there is nothing to dismiss");
  if (op === "snooze") {
    const updated = store.snoozeAlarm(target.id, readNumber(params, "snoozeMinutes") ?? readNumber(params, "minutes"));
    return { success: true, turnComplete: true, text: `Snoozed ${formatHourMinute(target.hour, target.minute)} alarm.`, data: { op, alarm: updated } };
  }
  if (op === "dismiss") {
    const updated = store.dismissAlarm(target.id, timeZone);
    return { success: true, turnComplete: true, text: `Dismissed ${formatHourMinute(target.hour, target.minute)} alarm.`, data: { op, alarm: updated } };
  }
  if (op === "delete") {
    const blocked = gate.requireConfirmation({
      message,
      params,
      action: "CLOCK_ALARM",
      op,
      targetKey: `delete:${target.id}`,
      summary: `deleting the ${formatHourMinute(target.hour, target.minute)}${target.label ? ` "${target.label}"` : ""} alarm`,
      nowMs: store.now(),
      targets: [target.id],
    });
    if (blocked !== undefined) return blocked;
    const removed = store.deleteAlarm(target.id);
    if (removed !== undefined) lastDeleted.alarms = [removed];
    return { success: true, text: `Deleted ${formatHourMinute(target.hour, target.minute)} alarm; restore brings it back as it was.`, data: { op, alarm: removed } };
  }
  if (op === "toggle") {
    const enabled = readBoolean(params, "enabled") ?? !target.enabled;
    const updated = store.updateAlarm(target.id, { enabled, timeZone });
    return { success: true, turnComplete: true, text: `Alarm ${formatHourMinute(target.hour, target.minute)} ${enabled ? "enabled" : "disabled"}.`, data: { op, alarm: updated } };
  }
  const parsedTime = parseAlarmTime(params);
  const named = params.daysMask ?? params.days;
  const days = named === undefined || named === null ? undefined : parseDaysMask(named);
  if (days !== undefined && "unknown" in days) return unknownDays(days.unknown);
  const updated = store.updateAlarm(target.id, {
    hour: parsedTime?.hour,
    minute: parsedTime?.minute,
    daysMask: days?.mask,
    label: readRawString(params, "label"),
    sound: params.sound === undefined ? undefined : normalizeSound(params.sound, target.sound),
    vibrate: readBoolean(params, "vibrate"),
    enabled: readBoolean(params, "enabled"),
    snoozeMinutes: readNumber(params, "snoozeMinutes"),
    timeZone,
  });
  return { success: true, turnComplete: true, text: `Updated alarm ${formatHourMinute(updated?.hour ?? target.hour, updated?.minute ?? target.minute)}${updated === undefined ? "" : `${repeating(updated)}${nextRing(updated, timeZone)}`}.`, data: { op: "update", alarm: updated } };
}

function handleClockTimer(
  store: AlphaAppsStore,
  params: Record<string, unknown>,
  message: ClockMessage,
  gate: DestructiveActionGate,
) {
  const op = inferTimerOp(params);
  const snapshot = store.getClock();
  if (op === "list") {
    const lines = snapshot.timers.map((t) => `${t.label || "Timer"}: ${formatDuration(t.remainingMs)} (${t.status}) [${t.id}]`);
    return { success: true, text: lines.length === 0 ? "No timers active." : `Timers:\n${lines.join("\n")}`, data: { op, timers: snapshot.timers, readOnlyOperation: true } };
  }
  if (op === "cancel_all") {
    if (snapshot.timers.length > 0) {
      const targetIds = snapshot.timers.map((timer) => timer.id).sort();
      const blocked = gate.requireConfirmation({
        message,
        params,
        action: "CLOCK_TIMER",
        op,
        targetKey: `cancel_all:${targetIds.join(",")}`,
        summary: `cancelling all ${snapshot.timers.length} timer${snapshot.timers.length === 1 ? "" : "s"}`,
        nowMs: store.now(),
        targets: targetIds,
      });
      if (blocked !== undefined) return blocked;
    }
    const removed = snapshot.timers.flatMap((timer) => store.deleteTimer(timer.id) ?? []);
    const left = store.getClock().timers.length;
    const told = removed.length === 0 ? "There were no timers to cancel." : `Cancelled ${removed.length} timer${removed.length === 1 ? "" : "s"}.`;
    return { success: left === 0, text: left === 0 ? told : `${told} ${left} could not be cancelled.`, data: { op, timers: removed } };
  }
  if (op === "pause_all") {
    const paused = snapshot.timers.filter((timer) => timer.status === "running").flatMap((timer) => store.updateTimer(timer.id, { action: "pause" }) ?? []);
    const left = store.getClock().timers.filter((timer) => timer.status === "running").length;
    const told = paused.length === 0 ? "No timer was running." : `Paused ${paused.length} timer${paused.length === 1 ? "" : "s"}.`;
    return { success: left === 0, ...(left === 0 ? { turnComplete: true } : {}), text: left === 0 ? told : `${told} ${left} could not be paused.`, data: { op, timers: paused } };
  }
  if (op === "start" || op === "create") {
    const durationMs = parseTimerDurationMs(params);
    if (durationMs === undefined) return { success: false, text: "A new timer needs its durationSeconds; to run a paused timer again, resume it." };
    const created = store.createTimer({ durationMs, label: readString(params, "label") ?? "", startImmediately: true });
    if (created === undefined) return { success: false, text: "Clock already holds as many timers as it can: cancel one first." };
    return { success: true, turnComplete: true, text: `Started ${formatDuration(created.durationMs)} timer${created.label ? ` for ${created.label}` : ""}.`, data: { op: "start", timer: created } };
  }
  if (op !== "cancel" && op !== "delete" && op !== "add_time" && op !== "pause" && op !== "resume" && op !== "reset" && op !== "dismiss") {
    return { success: false, text: `Unknown timer action "${op}".` };
  }
  const target = findTimerTarget(snapshot.timers, params, op);
  if (target === undefined) return { success: false, text: "No single timer matches: name it by its id from the Clock context." };
  if (op === "cancel" || op === "delete") {
    const blocked = gate.requireConfirmation({
      message,
      params,
      action: "CLOCK_TIMER",
      op: "cancel",
      targetKey: `cancel:${target.id}`,
      summary: `cancelling the ${target.label ? `"${target.label}" ` : ""}timer`,
      nowMs: store.now(),
      targets: [target.id],
    });
    if (blocked !== undefined) return blocked;
    const removed = store.deleteTimer(target.id);
    return { success: true, text: `Cancelled timer${target.label ? ` (${target.label})` : ""}.`, data: { op: "cancel", timer: removed } };
  }
  if (op === "add_time") {
    const durationGiven = params.addMs !== undefined || params.durationMs !== undefined || params.durationSeconds !== undefined
      || params.addSeconds !== undefined || params.hours !== undefined || params.minutes !== undefined || params.seconds !== undefined;
    const rawAddMs = readNumber(params, "addMs");
    const addMs = rawAddMs !== undefined ? (rawAddMs > 0 ? rawAddMs : undefined) : parseTimerDurationMs(params);
    if (durationGiven && addMs === undefined) {
      return { success: false, text: "Specify a positive duration to add to the timer." };
    }
    const deltaMs = addMs ?? 60_000;
    const updated = store.updateTimer(target.id, { action: "add_time", addMs: deltaMs });
    return { success: true, turnComplete: true, text: `Added ${formatDuration(deltaMs)} to timer (${formatDuration(updated?.remainingMs ?? target.remainingMs)} remaining).`, data: { op, timer: updated } };
  }
  const timerName = target.label ? `"${target.label}" timer` : "timer";
  if (op === "dismiss" && target.status !== "ringing") {
    return { success: false, text: `The ${timerName} is not ringing, so there is nothing to dismiss. Use cancel or reset to stop it.` };
  }
  if (op === "pause" && target.status !== "running") {
    return { success: false, text: `The ${timerName} is ${target.status}, so it cannot be paused.` };
  }
  if (op === "resume" && target.status !== "paused" && target.status !== "ready") {
    return { success: false, text: `The ${timerName} is ${target.status}, so it cannot be resumed.` };
  }
  const mapped: "pause" | "resume" | "reset" | "dismiss" = op === "pause" ? "pause" : op === "resume" ? "resume" : op === "reset" ? "reset" : "dismiss";
  const updated = store.updateTimer(target.id, { action: mapped });
  return { success: true, turnComplete: true, text: `Timer ${mapped === "pause" ? "paused" : mapped === "resume" ? "resumed" : mapped === "reset" ? "reset" : "dismissed"}.`, data: { op: mapped, timer: updated } };
}

function handleClockWorld(store: AlphaAppsStore, params: Record<string, unknown>) {
  const op = inferWorldOp(params);
  const nowMs = store.now();
  const snapshot = store.getClock();
  if (op === "list") {
    const lines = snapshot.world.map((c) => `${c.city} (${c.timeZone}): ${formatClockTime(nowMs, c.timeZone)} [${c.id}]`);
    return { success: true, text: lines.length === 0 ? "No pinned world cities." : `World clock:\n${lines.join("\n")}`, data: { op, world: snapshot.world, readOnlyOperation: true } };
  }
  const query = readString(params, "city") ?? readString(params, "timeZone") ?? readString(params, "query") ?? "";
  if (op === "remove_city") {
    const id = readString(params, "id");
    const lower = query.toLowerCase();
    const exactCity = id === undefined ? snapshot.world.find((c) => c.city.toLowerCase() === lower) : undefined;
    const directZone = id === undefined && exactCity === undefined && lower !== ""
      ? snapshot.world.filter((c) => c.timeZone.toLowerCase() === lower)
      : [];
    if (directZone.length > 1) {
      const choices = directZone.map((c) => `${c.city} [${c.id}]`).join(", ");
      return { success: false, text: `Multiple pinned world cities use "${query}": ${choices}. Specify city or id.` };
    }
    const resolved = id === undefined && exactCity === undefined && directZone.length === 0 ? resolveWorldCity(query) : undefined;
    const match = id !== undefined
      ? snapshot.world.find((c) => c.id === id)
      : exactCity
        ?? (directZone.length === 1 ? directZone[0] : undefined)
        ?? (resolved !== undefined ? snapshot.world.find((c) => c.city.toLowerCase() === resolved.city.toLowerCase()) : undefined);
    if (match === undefined) return { success: false, text: `World city "${query || id || ""}" is not pinned.` };
    const removed = store.removeWorldCity(match.id);
    return { success: true, text: `Removed ${match.city} from World Clock.`, data: { op, city: removed } };
  }
  if (op !== "add_city" && op !== "time_in") {
    return { success: false, text: `Unknown world clock action "${op}".` };
  }
  const resolved = resolveWorldCity(query);
  if (resolved === undefined) return { success: false, text: `Could not recognize city or time zone "${query}".` };
  if (op === "add_city") {
    try {
      const added = store.addWorldCity(resolved);
      return { success: true, text: `Added ${added.city} (${formatClockTime(nowMs, added.timeZone)}) to World Clock.`, data: { op, city: added } };
    } catch (error) {
      if (error instanceof AlphaStoreCapacityError) return { success: false, text: error.message };
      throw error;
    }
  }
  return { success: true, text: `It is ${formatClockTime(nowMs, resolved.timeZone)} in ${resolved.city}.`, data: { op: "time_in", city: resolved, formatted: formatClockTime(nowMs, resolved.timeZone), readOnlyOperation: true } };
}

const stopwatchCommands: ReadonlyMap<string, StopwatchCommand> = new Map([
  ["start", "StartStopwatch"], ["resume", "StartStopwatch"],
  ["stop", "StopStopwatch"], ["pause", "StopStopwatch"],
  ["lap", "LapStopwatch"],
  ["reset", "ResetStopwatch"],
]);

const stopwatchLeaves: Readonly<Record<StopwatchCommand, ReadonlyArray<ClockStopwatchRecord["status"]>>> = {
  StartStopwatch: ["running"],
  StopStopwatch: ["paused", "reset"],
  LapStopwatch: [],
  ResetStopwatch: ["reset"],
};

function stopwatchState(stopwatch: ClockStopwatchRecord, nowMs: number): string {
  if (stopwatch.status === "reset") return "reset to zero";
  const elapsed = formatDuration(Math.floor(stopwatchElapsed(stopwatchOf(stopwatch), nowMs) / 1000) * 1000);
  return `${stopwatch.status} at ${elapsed}`;
}

function handleClockStopwatch(store: AlphaAppsStore, params: Record<string, unknown>) {
  const op = (readString(params, "action") ?? "status").toLowerCase();
  if (op === "status") {
    const shown: ClockStopwatchRecord = store.getClock().stopwatch ?? { status: "reset", startedAtMs: null, accumulatedMs: 0, laps: [], revision: 0, updatedAtMs: 0 };
    return { success: true, text: `The stopwatch is ${stopwatchState(shown, store.now())}.`, data: { op, stopwatch: shown, readOnlyOperation: true } };
  }
  const command = stopwatchCommands.get(op);
  if (command === undefined) return { success: false, text: `Unknown stopwatch action "${op}".` };
  const { stopwatch, changed } = store.commandStopwatch(command);
  const nowMs = store.now();
  const state = stopwatchState(stopwatch, nowMs);
  const lap = stopwatch.laps.at(-1);
  if (changed && command === "LapStopwatch" && lap !== undefined) {
    return { success: true, turnComplete: true, text: `Lap ${lap.number}: ${formatDuration(lap.splitMs)}, at ${formatDuration(lap.totalMs)}; the stopwatch is ${state}.`, data: { op, stopwatch } };
  }
  if (changed) return { success: true, turnComplete: true, text: `The stopwatch is now ${state}.`, data: { op, stopwatch } };
  const already = stopwatchLeaves[command].includes(stopwatch.status);
  return { success: already, ...(already ? { turnComplete: true } : {}), text: `The stopwatch is ${state}; ${op} changed nothing.`, data: { op, stopwatch } };
}

type ClockActionResult = NonNullable<Awaited<ReturnType<AgentAction["handler"]>>>;

type ClockParameters = NonNullable<AgentAction["parameters"]>;
type ClockMessage = Parameters<AgentAction["handler"]>[1];

function clockTimeZone(message: ClockMessage, launchZone: string): string {
  const { observation, voiceUi } = readTurnContext(message);
  return [observation?.timeZone, voiceUi?.uiTimeZone].find((zone) => zone !== undefined && isValidTimeZone(zone)) ?? launchZone;
}

const idParameter = (): ClockParameters[number] =>
  ({ name: "id", description: "ID from a prior list call.", required: false, schema: { type: "string" } });
const labelParameter = (): ClockParameters[number] =>
  ({ name: "label", description: "Name if owner gave one.", required: false, schema: { type: "string" } });

function makeClockAction(
  name: string,
  similes: string[],
  description: string,
  parameters: ClockParameters,
  run: (params: Record<string, unknown>, message: ClockMessage) => ClockActionResult,
): AgentAction {
  const action: AgentAction = {
    name,
    similes,
    description,
    parameters,
    validate: () => Promise.resolve(true),
    handler: (_runtime, message, _state, options) => Promise.resolve(run(asRecord(asRecord(options).parameters ?? asRecord(options)), message)),
  };
  showsApp(action, "clock");
  return action;
}

/** What rings on the phone now, sent with each turn while an alarm rings, so snoozing or stopping "it" acts on that alarm. */
function ringingAlarmNote(store: AlphaAppsStore): string | undefined {
  const ringing = store.getClock().alarms.filter((alarm) => alarm.phase === "ringing");
  if (ringing.length === 0) return undefined;
  const named = ringing.map((alarm) => `the ${formatHourMinute(alarm.hour, alarm.minute)}${alarm.label ? ` "${alarm.label}"` : ""} alarm [${alarm.id}]`).join(" and ");
  return `Ringing on the phone right now: ${named}. A request to snooze, stop, dismiss or silence it, or the alarm, means ${ringing.length === 1 ? "this one" : "one of these"}: CLOCK_ALARM snooze or dismiss with its id.`;
}

/** What rings on the phone now, sent with each turn while a timer rings, so stopping "it" acts on that timer. */
function ringingTimerNote(store: AlphaAppsStore): string | undefined {
  const ringing = store.getClock().timers.filter((timer) => timer.status === "ringing");
  if (ringing.length === 0) return undefined;
  const named = ringing.map((timer) => `the ${timer.label ? `"${timer.label}" ` : ""}timer [${timer.id}], finished`).join(" and ");
  return `Ringing on the phone right now: ${named}. A request to stop, dismiss or silence it, or the timer, means ${ringing.length === 1 ? "this one" : "one of these"}: CLOCK_TIMER dismiss with its id.`;
}

/** Alpha Clock actions (`CLOCK_ALARM`, `CLOCK_TIMER`, `CLOCK_STOPWATCH`, `CLOCK_WORLD`) bound to the shared store. */
export function clockActions(store: AlphaAppsStore, launchZone: string, gate: DestructiveActionGate = new DestructiveActionGate()): AgentAction[] {
  const lastDeleted: LastDeleted = { alarms: [] };
  const noted = (action: AgentAction, note: () => string | undefined) => {
    turnNotes.set(action, note);
    return action;
  };
  return [
    noted(makeClockAction(
      "CLOCK_ALARM",
      ["SET_ALARM", "MANAGE_ALARM", "SNOOZE_ALARM", "DISMISS_ALARM"],
      "Alarms in Alpha Clock, which ring at a clock time. Being woken up is an alarm, and a reminder never stands in for an alarm. set makes a new alarm at once from the time the owner gave, with no review, and answers with when it next rings: tell the owner that time, and also show the Alarms view with VIEWS. list names when each alarm next rings; for a question about one day, list with day gives only the alarms that ring that day. restore brings back, as they were, the alarms the last delete or delete_all removed: it is the op for undoing a delete. disable_all turns every alarm off and keeps them: it is the op for turning off, silencing or disabling all alarms. delete_all deletes every alarm for good, only when the owner asks to delete, remove or clear all of them.",
      [
        { name: "action", description: "Op.", required: true, schema: { type: "string", enum: ["set", "update", "toggle", "snooze", "dismiss", "delete", "restore", "disable_all", "delete_all", "list"] } },
        { name: "hour", description: "24h hour.", required: false, schema: { type: "integer", minimum: 0, maximum: 23 } },
        { name: "minute", description: "Minute.", required: false, schema: { type: "integer", minimum: 0, maximum: 59 } },
        { name: "days", description: "Repeat days, each by name (monday), or weekdays, weekends, daily. Omit for one-time.", required: false, schema: { type: "array", items: { type: "string" } } },
        labelParameter(),
        { name: "enabled", description: "On/off.", required: false, schema: { type: "boolean" } },
        { name: "snoozeMinutes", description: "Snooze min.", required: false, schema: { type: "integer", minimum: 1 } },
        { name: "day", description: "list: only alarms that ring this day: today, tomorrow or YYYY-MM-DD.", required: false, schema: { type: "string" } },
        idParameter(),
        askFirstConfirmedParam(),
      ],
      (params, message) => handleClockAlarm(store, clockTimeZone(message, launchZone), params, message, gate, lastDeleted),
    ), () => ringingAlarmNote(store)),
    noted(makeClockAction(
      "CLOCK_TIMER",
      ["START_TIMER", "SET_TIMER", "PAUSE_TIMER", "CANCEL_TIMER"],
      "Alpha Clock countdown timers. start makes a new timer of the length the owner gave and runs it at once, with no review: also show the Timers view with VIEWS. pause_all pauses every running timer, for pausing all of them. cancel_all cancels every timer for good, only when the owner asks to cancel, delete or clear all of them. The stopwatch is no timer: CLOCK_STOPWATCH runs it.",
      [
        { name: "action", description: "Op.", required: true, schema: { type: "string", enum: ["start", "pause", "pause_all", "resume", "add_time", "reset", "cancel", "cancel_all", "dismiss", "list"] } },
        { name: "durationSeconds", description: "Sec (start/add_time).", required: false, schema: { type: "integer", minimum: 1 } },
        labelParameter(),
        idParameter(),
        askFirstConfirmedParam(),
      ],
      (params, message) => handleClockTimer(store, params, message, gate),
    ), () => ringingTimerNote(store)),
    makeClockAction(
      "CLOCK_STOPWATCH",
      ["START_STOPWATCH", "STOP_STOPWATCH", "LAP_STOPWATCH", "RESET_STOPWATCH"],
      "Alpha Clock's stopwatch, run at once with no review: start (resumes a paused one), stop (pauses), lap, reset, status. Also show the Stopwatch view with VIEWS. Tell the owner only the state this action reports.",
      [
        { name: "action", description: "Op.", required: true, schema: { type: "string", enum: ["start", "stop", "lap", "reset", "status"] } },
      ],
      (params) => handleClockStopwatch(store, params),
    ),
    makeClockAction(
      "CLOCK_WORLD",
      ["WORLD_CLOCK", "TIME_IN_CITY"],
      "Alpha Clock world times/cities.",
      [
        { name: "action", description: "Op.", required: true, schema: { type: "string", enum: ["time_in", "add_city", "remove_city", "list"] } },
        { name: "city", description: "City name.", required: false, schema: { type: "string" } },
        { name: "timeZone", description: "IANA zone if no city (e.g. Europe/London).", required: false, schema: { type: "string" } },
        idParameter(),
      ],
      (params) => handleClockWorld(store, params),
    ),
  ];
}

/** Alpha Clock context provider injecting current local time, ringing alerts, upcoming alarms, active timers, and world cities. */
export function clockProvider(store: AlphaAppsStore, launchZone: string): AgentProvider {
  return {
    name: "CLOCK_CONTEXT",
    description: "Current local time, ringing or upcoming alarms, active timers, the stopwatch, and pinned world clock cities.",
    dynamic: true,
    get: (_runtime, message) => {
      const timeZone = clockTimeZone(message, launchZone);
      const nowMs = store.now();
      const snapshot = store.getClock();
      const lines: string[] = [`# Alpha Clock (${timeZone})`, `Current local time: ${formatClockTime(nowMs, timeZone)}`];
      const ringingAlarms = snapshot.alarms.filter((a) => a.phase === "ringing");
      const ringingTimers = snapshot.timers.filter((t) => t.status === "ringing");
      if (ringingAlarms.length > 0 || ringingTimers.length > 0) {
        lines.push("## Ringing right now");
        for (const a of ringingAlarms) lines.push(`- Alarm [${a.id}] ${formatHourMinute(a.hour, a.minute)}${a.label ? ` "${a.label}"` : ""}`);
        for (const t of ringingTimers) lines.push(`- Timer [${t.id}] "${t.label || "Timer"}" finished`);
      }
      const upcoming = snapshot.alarms.filter((a) => a.enabled && a.fireAtMs !== null).sort((a, b) => (a.fireAtMs ?? 0) - (b.fireAtMs ?? 0));
      const nextAlarm = upcoming[0];
      if (snapshot.alarms.length > 0) {
        lines.push("Alarms:");
        for (const a of snapshot.alarms) lines.push(`- Alarm [${a.id}] ${formatHourMinute(a.hour, a.minute)}${a.label ? ` "${a.label}"` : ""} ${a.enabled ? a.phase : "off"}${nextRing(a, timeZone)}`);
      }
      if (nextAlarm !== undefined) {
        lines.push(`Next alarm: ${formatHourMinute(nextAlarm.hour, nextAlarm.minute)}${nextAlarm.label ? ` "${nextAlarm.label}"` : ""} (${nextAlarm.phase}) [${nextAlarm.id}]`);
      }
      const activeTimers = snapshot.timers.filter((t) => t.status === "running" || t.status === "paused");
      if (activeTimers.length > 0) {
        lines.push("Active timers:");
        for (const t of activeTimers) lines.push(`- [${t.id}] ${t.label || "Timer"}: ${formatDuration(t.remainingMs)} (${t.status})`);
      }
      if (snapshot.stopwatch !== undefined && snapshot.stopwatch.status !== "reset") {
        lines.push(`Stopwatch: ${stopwatchState(snapshot.stopwatch, nowMs)}${snapshot.stopwatch.laps.length > 0 ? `, ${snapshot.stopwatch.laps.length} laps` : ""}`);
      }
      if (snapshot.world.length > 0) {
        lines.push("Pinned world cities:");
        for (const c of snapshot.world) lines.push(`- ${c.city} (${c.timeZone}): ${formatClockTime(nowMs, c.timeZone)} [${c.id}]`);
      }
      return Promise.resolve({
        text: lines.join("\n"),
        values: {
          timeZone,
          ringingCount: ringingAlarms.length + ringingTimers.length,
          alarmCount: snapshot.alarms.length,
          activeTimerCount: activeTimers.length,
        },
        data: {
          version: snapshot.version,
          ringingAlarmIds: ringingAlarms.map((a) => a.id),
          ringingTimerIds: ringingTimers.map((t) => t.id),
          nextAlarmId: nextAlarm?.id ?? null,
        },
      });
    },
  };
}

function alarmOrNotFound(store: AlphaAppsStore, alarm: ClockAlarmRecord | undefined) {
  return alarm === undefined
    ? { status: 404, body: { error: "alarm_not_found" } }
    : { status: 200, body: { alarm, snapshot: store.getClock() } };
}

function createdOrConflict<K extends string, T>(store: AlphaAppsStore, key: K, create: () => T) {
  try {
    return { status: 201, body: { [key]: create(), snapshot: store.getClock() } };
  } catch (error) {
    if (error instanceof AlphaStoreCapacityError) return { status: 409, body: { error: error.code, message: error.message } };
    throw error;
  }
}

/** HTTP routes under `/api/alpha/clock` for bidirectional sync between Alpha Clock UI and the resident agent. */
export function clockRoutes(store: AlphaAppsStore, timeZone: string): AgentRoute[] {
  return [
    {
      method: "GET",
      path: "/api/alpha/clock",
      handler: () => ({ status: 200, body: store.getClock() }),
    },
    {
      method: "PUT",
      path: "/api/alpha/clock",
      handler: (input) => {
        const parsed = parseClockSyncPayload(input.body);
        if (parsed === undefined) return { status: 400, body: { error: "invalid_clock_snapshot" } };
        const snapshot = store.syncClock(parsed);
        return { status: 200, body: snapshot };
      },
    },
    {
      method: "POST",
      path: "/api/alpha/clock/alarms",
      handler: (input) => {
        const body = asRecord(input.body);
        const hour = readNumber(body, "hour");
        const minute = readNumber(body, "minute");
        if (hour === undefined || minute === undefined) return { status: 400, body: { error: "invalid_alarm_time" } };
        return createdOrConflict(store, "alarm", () => store.createAlarm({
          id: readString(body, "id"),
          hour,
          minute,
          daysMask: readNumber(body, "daysMask") ?? 0,
          label: readRawString(body, "label") ?? "",
          sound: normalizeSound(body.sound),
          vibrate: readBoolean(body, "vibrate") ?? true,
          enabled: readBoolean(body, "enabled") ?? true,
          snoozeMinutes: readNumber(body, "snoozeMinutes") ?? DEFAULT_SNOOZE_MINUTES,
          timeZone,
        }));
      },
    },
    {
      method: "PATCH",
      path: "/api/alpha/clock/alarms/{id}",
      handler: (input) => {
        const id = input.parameters.get("id") ?? "";
        const body = asRecord(input.body);
        const updated = store.updateAlarm(id, {
          hour: readNumber(body, "hour"),
          minute: readNumber(body, "minute"),
          daysMask: readNumber(body, "daysMask"),
          label: readRawString(body, "label"),
          sound: parseSound(body.sound),
          vibrate: readBoolean(body, "vibrate"),
          enabled: readBoolean(body, "enabled"),
          snoozeMinutes: readNumber(body, "snoozeMinutes"),
          missed: readBoolean(body, "missed"),
          timeZone,
        });
        return alarmOrNotFound(store, updated);
      },
    },
    {
      method: "DELETE",
      path: "/api/alpha/clock/alarms/{id}",
      handler: (input) => alarmOrNotFound(store, store.deleteAlarm(input.parameters.get("id") ?? "")),
    },
    {
      method: "POST",
      path: "/api/alpha/clock/alarms/{id}/snooze",
      handler: (input) => {
        const body = asRecord(input.body);
        return alarmOrNotFound(store, store.snoozeAlarm(input.parameters.get("id") ?? "", readNumber(body, "minutes") ?? readNumber(body, "snoozeMinutes")));
      },
    },
    {
      method: "POST",
      path: "/api/alpha/clock/alarms/{id}/dismiss",
      handler: (input) => alarmOrNotFound(store, store.dismissAlarm(input.parameters.get("id") ?? "", timeZone)),
    },
    {
      method: "POST",
      path: "/api/alpha/clock/timers",
      handler: (input) => {
        const body = asRecord(input.body);
        const durationMs = readNumber(body, "durationMs");
        if (durationMs === undefined || durationMs <= 0) return { status: 400, body: { error: "invalid_timer_duration" } };
        const timer = store.createTimer({
          id: readString(body, "id"),
          label: readRawString(body, "label") ?? "",
          durationMs,
          startImmediately: readBoolean(body, "startImmediately") ?? true,
        });
        if (timer === undefined) return { status: 409, body: { error: "timer_limit_reached" } };
        return { status: 201, body: { timer, snapshot: store.getClock() } };
      },
    },
    {
      method: "PATCH",
      path: "/api/alpha/clock/timers/{id}",
      handler: (input) => {
        const body = asRecord(input.body);
        const action = readString(body, "action") as "start" | "pause" | "resume" | "reset" | "dismiss" | "add_time" | undefined;
        const updated = store.updateTimer(input.parameters.get("id") ?? "", {
          action,
          addMs: readNumber(body, "addMs"),
          label: readRawString(body, "label"),
          status: readString(body, "status") as ClockTimerRecord["status"] | undefined,
          remainingMs: readNumber(body, "remainingMs"),
        });
        if (updated === undefined) return { status: 404, body: { error: "timer_not_found" } };
        return { status: 200, body: { timer: updated, snapshot: store.getClock() } };
      },
    },
    {
      method: "DELETE",
      path: "/api/alpha/clock/timers/{id}",
      handler: (input) => {
        const removed = store.deleteTimer(input.parameters.get("id") ?? "");
        if (removed === undefined) return { status: 404, body: { error: "timer_not_found" } };
        return { status: 200, body: { timer: removed, snapshot: store.getClock() } };
      },
    },
    {
      method: "POST",
      path: "/api/alpha/clock/world",
      handler: (input) => {
        const body = asRecord(input.body);
        const zone = readString(body, "timeZone");
        const city = readString(body, "city");
        const resolved = zone !== undefined && isValidTimeZone(zone)
          ? { city: city ?? zone.split("/").pop()?.replace(/_/g, " ") ?? zone, region: readRawString(body, "region") ?? "", timeZone: zone }
          : resolveWorldCity(city ?? readString(body, "query") ?? "");
        if (resolved === undefined) return { status: 400, body: { error: "invalid_world_city" } };
        return createdOrConflict(store, "city", () => store.addWorldCity({ id: readString(body, "id"), ...resolved }));
      },
    },
    {
      method: "DELETE",
      path: "/api/alpha/clock/world/{id}",
      handler: (input) => {
        const removed = store.removeWorldCity(input.parameters.get("id") ?? "");
        if (removed === undefined) return { status: 404, body: { error: "world_city_not_found" } };
        return { status: 200, body: { city: removed, snapshot: store.getClock() } };
      },
    },
  ];
}
