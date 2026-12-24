// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { ClockAlarmRecord, ClockStopwatchRecord, ClockTimerRecord } from "@repo/launcher-records";
import { deviceTurnFor, readTurnContext, showsApp, turnNotes, type DeviceTurn } from "@elizaos/agent-host";
import { ChannelType } from "@elizaos/core";
import { Option, Schema } from "effect";
import { type StopwatchCommand, stopwatchElapsed } from "../../gen/agent.ts";
import {
  type AlphaAppsStore, addCivilDays, AlphaStoreCapacityError, ClockIdConflictError, ClockWorldConflictError, MAX_TIMER_DURATION_MS, isValidTimeZone, parseCivilDate, parseClockSyncPayload, parseSound, stopwatchOf, todayCivilDate,
} from "./store.ts";
import { DestructiveActionGate, askFirstConfirmedParam } from "./ask-first.ts";
import {
  type AgentAction, type AgentProvider, type AgentRoute, asRecord, readRawString, readString,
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

/** What else a listed region is called, beyond its two-letter country code. */
const REGION_NAMES: ReadonlyMap<string, readonly string[]> = new Map([
  ["United States", ["usa", "united states of america", "america"]],
  ["United Kingdom", ["great britain", "britain"]],
  ["Ireland", ["republic of ireland"]],
  ["Netherlands", ["holland"]],
  ["Turkey", ["türkiye", "turkiye", "tr"]],
  ["Russia", ["russian federation"]],
  ["Myanmar", ["burma", "mm"]],
  ["Vietnam", ["viet nam"]],
  ["Hong Kong", ["hong kong sar", "china"]],
  ["China", ["people's republic of china", "prc"]],
  ["South Korea", ["republic of korea"]],
]);

const countryNames = new Intl.DisplayNames(["en"], { type: "region" });

/** The state or province that a listed city's name may be followed by. */
const CITY_AREAS: ReadonlyMap<string, readonly string[]> = new Map([
  ["New York", ["new york", "ny"]],
  ["Los Angeles", ["california", "ca"]],
  ["Chicago", ["illinois", "il"]],
  ["Denver", ["colorado", "co"]],
  ["Phoenix", ["az"]],
  ["San Francisco", ["california", "ca"]],
  ["Seattle", ["washington", "wa"]],
  ["Miami", ["florida", "fl"]],
  ["Boston", ["massachusetts", "ma"]],
  ["Atlanta", ["georgia", "ga"]],
  ["Dallas", ["texas", "tx"]],
  ["Houston", ["texas", "tx"]],
  ["Anchorage", ["ak"]],
  ["Honolulu", ["hi"]],
  ["Toronto", ["ontario", "on"]],
  ["Vancouver", ["british columbia", "bc"]],
  ["Montreal", ["quebec", "qc"]],
  ["Calgary", ["alberta", "ab"]],
  ["Halifax", ["nova scotia", "ns"]],
  ["St. John's", ["newfoundland and labrador", "newfoundland", "nl"]],
  ["London", ["england"]],
  ["Perth", ["western australia", "wa"]],
  ["Adelaide", ["south australia", "sa"]],
  ["Darwin", ["northern territory", "nt"]],
  ["Brisbane", ["queensland", "qld"]],
  ["Sydney", ["new south wales", "nsw"]],
  ["Melbourne", ["victoria", "vic"]],
  ["Monterrey", ["nuevo leon", "nuevo león"]],
  ["Tijuana", ["baja california"]],
  ["Sao Paulo", ["sp"]],
  ["Rio de Janeiro", ["rj"]],
  ["Barcelona", ["catalonia"]],
  ["Munich", ["bavaria"]],
  ["Frankfurt", ["am main", "hesse"]],
  ["Milan", ["lombardy"]],
  ["Johannesburg", ["gauteng"]],
  ["Cape Town", ["western cape"]],
  ["Karachi", ["sindh"]],
  ["Lahore", ["punjab"]],
  ["Mumbai", ["maharashtra"]],
  ["Bengaluru", ["karnataka"]],
  ["Shenzhen", ["guangdong"]],
]);

function plainPlace(text: string): string {
  return text.toLowerCase().replace(/\./gu, "").replace(/\bthe\b/gu, " ").replace(/[\s,()/-]+/gu, " ").trim();
}

/** Whether what follows a city's name only says where that city is. */
function placesCity(entry: CityEntry, rest: string): boolean {
  const code = /^[a-z]{2}\b/u.exec(rest)?.[0];
  const country = code !== undefined && countryNames.of(code.toUpperCase()) === entry.region ? [code] : [];
  return ["city", entry.region, ...country, ...(entry.aliases ?? []), ...(REGION_NAMES.get(entry.region) ?? []), ...(CITY_AREAS.get(entry.city) ?? [])].map(plainPlace)
    .some((area) => rest === area || (rest.startsWith(`${area} `) && placesCity(entry, rest.slice(area.length + 1))));
}

function namesCity(entry: CityEntry, place: string): boolean {
  return [entry.city, ...(entry.aliases ?? [])].map(plainPlace)
    .some((name) => place === name || (place.startsWith(`${name} `) && placesCity(entry, place.slice(name.length + 1))));
}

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
  const partial = WORLD_CITIES.find((entry) => namesCity(entry, plainPlace(cleaned)))
    ?? WORLD_CITIES.find((entry) => entry.city.toLowerCase().startsWith(lower) || entry.region.toLowerCase() === lower);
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
function parseDaysMask(input: string | readonly string[]): { readonly mask: number } | { readonly unknown: readonly string[] } {
  const values = typeof input === "string" ? [input] : input;
  const unknown: string[] = [];
  let mask = 0;
  for (const name of values) {
    const bit = dayBits.get(name.trim().toLowerCase());
    if (bit === undefined) unknown.push(name);
    else mask |= bit;
  }
  return unknown.length > 0 ? { unknown } : { mask };
}

const unknownDays = (unknown: readonly string[]) =>
  ({ success: false, text: `Not a day of the week: ${unknown.join(", ")}. Name each repeat day, sunday to saturday, or weekdays, weekends or daily, or leave days out for an alarm that rings once.` });

// spec/app/clock/timers.md, "Story: Run multiple countdown timers"
const timerDuration = Schema.Int.check(Schema.isBetween({ minimum: 1_000, maximum: MAX_TIMER_DURATION_MS }));
const isTimerDuration = Schema.is(timerDuration);
const timerLabel = Schema.optionalKey(Schema.String);
const readTimerCreate = Schema.decodeUnknownOption(Schema.Struct({
  id: Schema.optionalKey(Schema.Trimmed.check(Schema.isNonEmpty())),
  durationMs: timerDuration,
  label: timerLabel,
  startImmediately: Schema.optionalKey(Schema.Boolean),
}), { onExcessProperty: "error" });
const readTimerPatch = Schema.decodeUnknownOption(Schema.Union([
  Schema.Struct({ action: Schema.Literals(["start", "pause", "resume", "reset", "dismiss"]), label: timerLabel }),
  Schema.Struct({ action: Schema.Literal("add_time"), addMs: Schema.Int.check(Schema.isGreaterThan(0)), label: timerLabel }),
  Schema.Struct({ label: Schema.String }),
]), { onExcessProperty: "error" });

const timerUnits = { durationMs: 1, addMs: 1, durationSeconds: 1000, addSeconds: 1000, hours: 3_600_000, minutes: 60_000, seconds: 1000 };

function parseTimerDurationMs(params: Record<string, unknown>, adding: boolean): number | undefined {
  const fields = Object.entries(timerUnits).filter(([key]) => Object.hasOwn(params, key));
  if (fields.length === 0) return adding ? 60_000 : undefined;
  let total = 0;
  for (const [key, factor] of fields) {
    const value = params[key];
    if (typeof value !== "number" || !Number.isSafeInteger(value) || value < 0) return undefined;
    if (fields.length > 1 && key !== "hours" && key !== "minutes" && key !== "seconds") return undefined;
    if (!adding && (key === "addMs" || key === "addSeconds")) return undefined;
    total += value * factor;
  }
  return total > 0 && Number.isSafeInteger(total) ? total : undefined;
}

/** A unique time may resolve an unmatched label. Only an unnamed request can fall back to the ringing alarm. */
function findAlarmTarget(alarms: readonly ClockAlarmRecord[], params: Partial<ClockAlarmRecord>, op: string): ClockAlarmRecord | undefined {
  const { id, hour, minute } = params;
  const single = (matches: readonly ClockAlarmRecord[]) => matches.length === 1 ? matches[0] : undefined;
  if (op === "update") return id === undefined ? single(alarms) : alarms.find((alarm) => alarm.id === id);
  const label = params.label?.trim();
  if (label === "" || (minute !== undefined && hour === undefined)) return undefined;
  const labelled = (name: string) => alarms.filter((alarm) => alarm.label.toLowerCase() === name.toLowerCase());
  const atTime = (alarm: ClockAlarmRecord) => hour === undefined || (alarm.hour === hour && alarm.minute === (minute ?? 0));
  if (id !== undefined) {
    const alarm = alarms.find((entry) => entry.id === id) ?? single(labelled(id));
    return alarm && atTime(alarm) && (label === undefined || alarm.label.toLowerCase() === label.toLowerCase()) ? alarm : undefined;
  }
  if (label !== undefined || hour !== undefined) {
    const named = label === undefined ? alarms : labelled(label);
    return single((named.length === 0 && hour !== undefined ? alarms : named).filter(atTime));
  }
  if (op === "snooze" || op === "dismiss") return single(alarms.filter((alarm) => alarm.phase === "ringing")) ?? single(alarms);
  return single(alarms);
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

function clockOperation(params: Record<string, unknown>): string | undefined {
  const action = readString(params, "action")?.toLowerCase();
  const op = readString(params, "op")?.toLowerCase();
  if (("action" in params && !action) || ("op" in params && !op) || (action && op && action !== op)) return undefined;
  return action ?? op;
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
  const day = asked === "today" ? today : asked === "tomorrow" ? addCivilDays(today, 1) : parseCivilDate(asked) !== undefined ? asked : undefined;
  if (day === undefined) return { success: false, text: `Name the day as today, tomorrow or YYYY-MM-DD, not "${asked}".` };
  const named = day === today ? `today, ${day}` : day === addCivilDays(today, 1) ? `tomorrow, ${day}` : day;
  const ringing = alarms.filter((alarm) => ringsOn(alarm, day, timeZone));
  const text = ringing.length === 0 ? `${now}\nNo alarm rings ${named}.` : `${now}\nAlarms that ring ${named}:\n${ringing.map((alarm) => alarmLine(alarm, timeZone)).join("\n")}`;
  return { success: true, text, data: { op: "list", day, alarms: ringing, readOnlyOperation: true } };
}

function restoreAlarms(store: AlphaAppsStore, timeZone: string, lastDeleted: LastDeleted) {
  if (lastDeleted.alarms.length === 0) return { success: false, text: "No alarm deleted here since the agent started is waiting to come back; set it again by its time." };
  try {
    const restored = store.createAlarms(lastDeleted.alarms.map((alarm) => ({
      hour: alarm.hour, minute: alarm.minute, daysMask: alarm.daysMask, label: alarm.label, sound: alarm.sound,
      vibrate: alarm.vibrate, enabled: alarm.enabled, snoozeMinutes: alarm.snoozeMinutes, timeZone,
    })));
    lastDeleted.alarms = [];
    const told = restored.map((alarm) => `${formatHourMinute(alarm.hour, alarm.minute)}${alarm.label ? ` "${alarm.label}"` : ""}${repeating(alarm)}${alarm.enabled ? nextRing(alarm, timeZone) : ", off as it was"}`);
    return { success: true, turnComplete: true, text: `Restored the deleted alarm${restored.length === 1 ? "" : "s"}: ${told.join("; ")}.`, data: { op: "restore", alarms: restored } };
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
  const action = clockOperation(params);
  const parsed = readAlarmTool({ ...params, action: action === "create" ? "set" : action });
  if (Option.isNone(parsed)) return { success: false, text: "Check the alarm action, target, time and settings." };
  const request = parsed.value;
  const op = request.action;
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
    return { success: left === 0, ...(left === 0 ? { turnComplete: true } : {}), text: left === 0 ? told : `${told} ${left} could not be deleted.`, data: { op, alarms: removed } };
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
  const noMatch = { success: false, text: "No single alarm matches: name it by its id from the Clock context." };
  const unchanged = { success: false, text: "No alarm setting would change." };
  if (op === "set" || op === "update") {
    const { hour, minute, label, sound, vibrate, enabled, snoozeMinutes, daysMask } = request;
    const days = request.days === undefined ? undefined : parseDaysMask(request.days);
    if (days !== undefined && "unknown" in days) return unknownDays(days.unknown);
    if (days !== undefined && daysMask !== undefined && days.mask !== daysMask) return { success: false, text: "The repeat days disagree." };
    const fields = { hour, minute, label: label?.trim(), sound, vibrate, enabled, snoozeMinutes, daysMask: days?.mask ?? daysMask };
    if (op === "update") {
      const target = findAlarmTarget(snapshot.alarms, request, op);
      if (target === undefined) return noMatch;
      const keys = Object.keys(fields) as (keyof typeof fields)[];
      if (keys.every((key) => fields[key] === undefined || fields[key] === target[key])) return unchanged;
      const updated = store.updateAlarm(target.id, { ...fields, timeZone });
      if (updated === undefined) return noMatch;
      return { success: true, turnComplete: true, text: `Updated alarm ${formatHourMinute(updated.hour, updated.minute)}${repeating(updated)}${nextRing(updated, timeZone)}.`, data: { op, alarm: updated } };
    }
    try {
      const created = store.createAlarm({ ...fields, hour: request.hour, minute: minute ?? 0, timeZone });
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
  const target = findAlarmTarget(snapshot.alarms, request, op);
  if (target === undefined) return noMatch;
  const quiet = (nothing: string) => {
    const text = `The ${formatHourMinute(target.hour, target.minute)}${target.label ? ` "${target.label}"` : ""} alarm ${nothing}.`;
    return { success: false, text, userFacingText: text, verifiedUserFacing: true };
  };
  if (op === "snooze" && target.phase !== "ringing") return quiet("is not ringing, so there is nothing to snooze");
  if (op === "dismiss" && target.phase !== "ringing" && target.phase !== "snoozed") return quiet("is not ringing or snoozed, so there is nothing to dismiss");
  if (op === "snooze") {
    const { snoozeMinutes, minutes } = request;
    if (snoozeMinutes !== undefined && minutes !== undefined && minutes !== snoozeMinutes) return { success: false, text: "The snooze lengths disagree." };
    const updated = store.snoozeAlarm(target.id, snoozeMinutes ?? minutes);
    if (updated === undefined) return noMatch;
    return { success: true, turnComplete: true, text: `Snoozed ${formatHourMinute(target.hour, target.minute)} alarm.`, data: { op, alarm: updated } };
  }
  if (op === "dismiss") {
    const updated = store.dismissAlarm(target.id, timeZone);
    if (updated === undefined) return noMatch;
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
    if (removed === undefined) return noMatch;
    lastDeleted.alarms = [removed];
    return { success: true, turnComplete: true, text: `Deleted ${formatHourMinute(target.hour, target.minute)} alarm; restore brings it back as it was.`, data: { op, alarm: removed } };
  }
  const enabled = request.enabled ?? !target.enabled;
  if (enabled === target.enabled) return unchanged;
  const updated = store.updateAlarm(target.id, { enabled, timeZone });
  if (updated === undefined) return noMatch;
  return { success: true, turnComplete: true, text: `Alarm ${formatHourMinute(target.hour, target.minute)} ${enabled ? "enabled" : "disabled"}.`, data: { op, alarm: updated } };
}

function handleClockTimer(
  store: AlphaAppsStore,
  params: Record<string, unknown>,
  message: ClockMessage,
  gate: DestructiveActionGate,
) {
  const op = clockOperation(params);
  const id = readString(params, "id");
  const hasDuration = Object.keys(timerUnits).some((key) => Object.hasOwn(params, key));
  if (!op || "status" in params || "remainingMs" in params || ("id" in params && !id) || ("label" in params && typeof params.label !== "string") ||
      (hasDuration && op !== "start" && op !== "create" && op !== "add_time")) {
    return { success: false, text: "Check the timer action, target and duration." };
  }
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
    return { success: left === 0, ...(left === 0 ? { turnComplete: true } : {}), text: left === 0 ? told : `${told} ${left} could not be cancelled.`, data: { op, timers: removed } };
  }
  if (op === "pause_all") {
    const running = snapshot.timers.filter((timer) => timer.status === "running");
    const paused = running.flatMap((timer) => store.updateTimer(timer.id, { action: "pause" }) ?? []);
    const left = running.length - paused.length;
    const told = running.length === 0 ? "No timer was running." : `Paused ${paused.length} timer${paused.length === 1 ? "" : "s"}.`;
    return { success: left === 0, ...(left === 0 ? { turnComplete: true } : {}), text: left === 0 ? told : `${told} ${left} could not be paused.`, data: { op, timers: paused } };
  }
  if (op === "start" && id !== undefined && !hasDuration) {
    const started = store.updateTimer(id, { action: "start" });
    if (started === undefined) return { success: false, text: "Only a ready timer can start. Resume a paused timer." };
    return { success: true, turnComplete: true, text: `Started ${formatDuration(started.remainingMs)} timer.`, data: { op, timer: started } };
  }
  if (op === "start" || op === "create") {
    const durationMs = parseTimerDurationMs(params, false);
    if (id !== undefined || !isTimerDuration(durationMs)) return { success: false, text: "A new timer needs a duration from 1 second to 24 hours and no existing timer ID." };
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
    if (removed === undefined) return { success: false, text: "That timer is no longer available." };
    return { success: true, turnComplete: true, text: `Cancelled timer${target.label ? ` (${target.label})` : ""}.`, data: { op: "cancel", timer: removed } };
  }
  if (op === "add_time") {
    const addMs = parseTimerDurationMs(params, true);
    if (addMs === undefined) return { success: false, text: "Specify a positive duration to add to the timer." };
    const updated = store.updateTimer(target.id, { action: "add_time", addMs });
    if (updated === undefined) return { success: false, text: "That timer could not be extended." };
    const amount = addMs % 1000 === 0 ? formatDuration(addMs) : `${addMs} ms`;
    return { success: true, turnComplete: true, text: `Added ${amount} to timer (${formatDuration(updated.remainingMs)} remaining).`, data: { op, timer: updated } };
  }
  const timerName = target.label ? `"${target.label}" timer` : "timer";
  if (op === "dismiss" && target.status !== "ringing") {
    return { success: false, text: `The ${timerName} is not ringing, so there is nothing to dismiss. Use cancel or reset to stop it.` };
  }
  if (op === "pause" && target.status !== "running") {
    return { success: false, text: `The ${timerName} is ${target.status}, so it cannot be paused.` };
  }
  if (op === "resume" && target.status !== "paused") {
    return { success: false, text: `The ${timerName} is ${target.status}, so it cannot be resumed.` };
  }
  const updated = store.updateTimer(target.id, { action: op });
  if (updated === undefined) return { success: false, text: `The ${timerName} could not be changed.` };
  return { success: true, turnComplete: true, text: `Timer ${op === "pause" ? "paused" : op === "resume" ? "resumed" : op === "reset" ? "reset" : "dismissed"}.`, data: { op, timer: updated } };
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
    return { success: true, turnComplete: true, text: `Removed ${match.city} from World Clock.`, data: { op, city: removed } };
  }
  if (op !== "add_city" && op !== "time_in") {
    return { success: false, text: `Unknown world clock action "${op}".` };
  }
  const city = readString(params, "city");
  const timeZone = readString(params, "timeZone");
  const listed = resolveWorldCity(query);
  const resolved = city !== undefined && timeZone !== undefined && /^(?!etc\/).+\//iu.test(timeZone) && isValidTimeZone(timeZone) && listed?.timeZone !== timeZone
    ? { city, region: "", timeZone }
    : listed;
  if (resolved === undefined) return { success: false, text: `Could not recognize city or time zone "${query}". Pass timeZone, the IANA zone of that city.` };
  if (op === "add_city") {
    try {
      const added = store.addWorldCity(resolved);
      return { success: true, turnComplete: true, text: `Added ${added.city} (${formatClockTime(nowMs, added.timeZone)}) to World Clock.`, data: { op, city: added } };
    } catch (error) {
      if (error instanceof AlphaStoreCapacityError) return { success: false, text: error.message };
      throw error;
    }
  }
  return { success: true, turnComplete: true, text: `It is ${formatClockTime(nowMs, resolved.timeZone)} in ${resolved.city}.`, data: { op: "time_in", city: resolved, formatted: formatClockTime(nowMs, resolved.timeZone), readOnlyOperation: true } };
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

function formatElapsed(ms: number): string {
  return formatDuration(Math.floor(ms / 1000) * 1000);
}

function stopwatchState(stopwatch: ClockStopwatchRecord, nowMs: number): string {
  if (stopwatch.status === "reset") return "reset to zero";
  return `${stopwatch.status} at ${formatElapsed(stopwatchElapsed(stopwatchOf(stopwatch), nowMs))}`;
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
    return { success: true, turnComplete: true, text: `Lap ${lap.number}: ${formatElapsed(lap.splitMs)}, at ${formatElapsed(lap.totalMs)}; the stopwatch is ${state}.`, data: { op, stopwatch } };
  }
  if (changed) return { success: true, turnComplete: true, text: `The stopwatch is now ${state}.`, data: { op, stopwatch } };
  const already = stopwatchLeaves[command].includes(stopwatch.status);
  return { success: already, ...(already ? { turnComplete: true } : {}), text: `The stopwatch is ${state}; ${op} changed nothing.`, data: { op, stopwatch } };
}

type ClockActionResult = NonNullable<Awaited<ReturnType<AgentAction["handler"]>>>;

type ClockParameters = NonNullable<AgentAction["parameters"]>;
type ClockMessage = Parameters<AgentAction["handler"]>[1];

/** The zone the phone was in when it sent this turn, else `launchZone`. */
export function clockTimeZone(message: ClockMessage, launchZone: string): string {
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

function directClockRequest(turn: DeviceTurn): string | undefined {
  if (turn.by.actorId !== turn.message.entityId || turn.observation?.sensitive) return undefined;
  const { source, channelType, attachments, inReplyTo, task } = turn.message.content;
  if (source !== "device" || attachments?.length || inReplyTo || task !== undefined ||
    (channelType !== undefined && channelType !== ChannelType.DM && channelType !== ChannelType.VOICE_DM)) return undefined;
  const text = turn.ownerText;
  if (text.length > 160 || /[\r\n]/u.test(text)) return undefined;
  return text.trim().toLowerCase().replace(/\s+/gu, " ");
}

function homeTimerNote(turn: DeviceTurn | undefined): string | undefined {
  if (turn?.observation?.view !== "home" || turn.ownerText !== turn.message.content.text) return undefined;
  const request = directClockRequest(turn);
  if (!request || !/\b(?:timer|countdown)\b/u.test(request) || !/\b(?:hours?|minutes?|seconds?|hrs?|mins?|secs?)\b/u.test(request)) return undefined;
  const { metadata } = turn.message.content;
  if (metadata && typeof metadata === "object" && ("pendingReviews" in metadata || "replyToMessageId" in metadata)) return undefined;
  const { screen, browserPage, reviewedEmail, useSelectedVoiceNoteTranscript } = readTurnContext(turn.message);
  if (screen?.layer !== undefined || browserPage || reviewedEmail || useSelectedVoiceNoteTranscript) return undefined;
  return "CLOCK_TIMER works directly on the current screen. An explicit request for a new timer takes one call with action=start, durationSeconds in seconds and the requested label if given. If Home is already visible, finishing there needs no navigation. A mention, negation or quotation alone does not authorize a start.";
}

/** Supply the wall time only for a direct, unambiguous one-time alarm. Clock chooses the date. */
function oneTimeAlarmNote(turn: DeviceTurn | undefined, launchZone: string): string | undefined {
  if (!turn) return undefined;
  const request = directClockRequest(turn);
  if (!request) return undefined;
  const time = request.replace(/^(?:please )?(?:(?:create|set) (?:an? )?(?:new )?alarm (?:for|at)|wake me (?:up )?at) /u, "");
  if (time === request) return undefined;
  const match = /^(0?[1-9]|1[0-2])(?::([0-5]\d))? ?([ap])\.?m\.?(?: today)?[.!]?$/u.exec(time);
  if (!match) return undefined;
  const hour = Number(match[1]) % 12 + (match[3] === "p" ? 12 : 0);
  const minute = Number(match[2] ?? 0);
  return `Use CLOCK_ALARM once now with action=set, hour=${hour}, minute=${minute}, no days. Clock chooses the next ${formatHourMinute(hour, minute)} in ${clockTimeZone(turn.message, launchZone)}, tomorrow if already passed. Skip clarification and report only the returned confirmation.`;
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
  const noted = (action: AgentAction, note: NonNullable<ReturnType<typeof turnNotes.get>>) => {
    turnNotes.set(action, note);
    return action;
  };
  return [
    noted(makeClockAction(
      "CLOCK_ALARM",
      ["SET_ALARM", "MANAGE_ALARM", "SNOOZE_ALARM", "DISMISS_ALARM"],
      "For a new alarm or wake-up use action=set once with the requested local hour and minute. A one-time alarm rings at the next occurrence. If today's explicit time has passed, keep AM or PM and let Clock schedule it tomorrow, even if the person said today. Clarify only genuinely ambiguous times. A reminder never stands in for an alarm. Setting an alarm needs no review and ends the turn. Report the returned next ring. list names when each alarm next rings; for a question about one day, list with day gives only the alarms that ring that day. restore brings back, as they were, the alarms the last delete or delete_all removed: it is the op for undoing a delete. disable_all turns every alarm off and keeps them: it is the op for turning off, silencing or disabling all alarms. delete_all deletes every alarm for good, only when the owner asks to delete, remove or clear all of them.",
      [
        { name: "action", description: "Op.", required: true, schema: { type: "string", enum: ["set", "update", "toggle", "snooze", "dismiss", "delete", "restore", "disable_all", "delete_all", "list"] } },
        { name: "hour", description: "Local hour, 0–23. Preserve the requested AM or PM.", required: false, schema: { type: "integer", minimum: 0, maximum: 23 } },
        { name: "minute", description: "Minute.", required: false, schema: { type: "integer", minimum: 0, maximum: 59 } },
        { name: "days", description: "Repeat days, each by name (monday), or weekdays, weekends, daily. Omit for one-time.", required: false, schema: { type: "array", items: { type: "string" } } },
        labelParameter(),
        { name: "enabled", description: "On/off.", required: false, schema: { type: "boolean" } },
        { name: "snoozeMinutes", description: "Snooze min.", required: false, schema: { type: "integer", minimum: 1, maximum: 60 } },
        { name: "day", description: "list: only alarms that ring this day: today, tomorrow or YYYY-MM-DD.", required: false, schema: { type: "string" } },
        idParameter(),
        askFirstConfirmedParam(),
      ],
      (params, message) => handleClockAlarm(store, clockTimeZone(message, launchZone), params, message, gate, lastDeleted),
    ), (runtime, message) => [
      oneTimeAlarmNote(deviceTurnFor(runtime, message), launchZone),
      ringingAlarmNote(store),
    ].filter(Boolean).join("\n") || undefined),
    noted(makeClockAction(
      "CLOCK_TIMER",
      ["START_TIMER", "SET_TIMER", "PAUSE_TIMER", "CANCEL_TIMER"],
      "Alpha Clock countdown timers. action:'start' with durationSeconds creates and starts a timer immediately with no review and ends the turn. Start by id only for a ready timer. Resume a paused timer. pause_all pauses running timers; cancel_all cancels all timers when explicitly asked. Use CLOCK_STOPWATCH for stopwatch.",
      [
        { name: "action", description: "Op.", required: true, schema: { type: "string", enum: ["start", "pause", "pause_all", "resume", "add_time", "reset", "cancel", "cancel_all", "dismiss", "list"] } },
        { name: "durationSeconds", description: "Use 1 to 86400 seconds to start. Adding time defaults to 60 seconds.", required: false, schema: { type: "integer", minimum: 1 } },
        labelParameter(),
        idParameter(),
        askFirstConfirmedParam(),
      ],
      (params, message) => handleClockTimer(store, params, message, gate),
    ), (runtime, message) => ringingTimerNote(store) ?? homeTimerNote(deviceTurnFor(runtime, message))),
    makeClockAction(
      "CLOCK_STOPWATCH",
      ["START_STOPWATCH", "STOP_STOPWATCH", "LAP_STOPWATCH", "RESET_STOPWATCH"],
      "Alpha Clock stopwatch, immediate with no review: start (or resume), stop (pause), lap, reset (stops and resets to zero in one call), status. A change ends the turn. Report only the returned state.",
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
        { name: "timeZone", description: "IANA zone of the city (e.g. Europe/London).", required: false, schema: { type: "string" } },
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

// spec/app/clock/alarms.md, "Alarms are bounded and keep valid wall times, repeat masks, snooze lengths, and ringing phases"
const alarmHour = Schema.Int.check(Schema.isBetween({ minimum: 0, maximum: 23 }));
const alarmMinute = Schema.Int.check(Schema.isBetween({ minimum: 0, maximum: 59 }));
const snoozeLength = Schema.Int.check(Schema.isBetween({ minimum: 1, maximum: 60 }));
const alarmFields = {
  daysMask: Schema.optionalKey(Schema.Int.check(Schema.isBetween({ minimum: 0, maximum: 127 }))),
  label: Schema.optionalKey(Schema.String),
  sound: Schema.optionalKey(Schema.declare((value): value is ClockAlarmRecord["sound"] => parseSound(value) !== undefined)),
  vibrate: Schema.optionalKey(Schema.Boolean),
  enabled: Schema.optionalKey(Schema.Boolean),
  snoozeMinutes: Schema.optionalKey(snoozeLength),
};
const alarmToolBase = { op: Schema.optionalKey(Schema.String), confirmed: Schema.optionalKey(Schema.Boolean) };
const alarmToolTime = { hour: Schema.optionalKey(alarmHour), minute: Schema.optionalKey(alarmMinute) };
const alarmToolId = Schema.optionalKey(Schema.Trimmed.check(Schema.isNonEmpty()));
const alarmToolLabel = Schema.optionalKey(Schema.String.check(Schema.isMaxLength(200)));
const alarmTarget = { ...alarmToolBase, ...alarmToolTime, id: alarmToolId, label: alarmToolLabel };
const alarmSettings = {
  ...alarmToolBase, ...alarmToolTime, ...alarmFields, label: alarmToolLabel,
  days: Schema.optionalKey(Schema.Union([Schema.String, Schema.Array(Schema.String)])),
};
const readAlarmTool = Schema.decodeUnknownOption(Schema.Union([
  Schema.Struct({ ...alarmSettings, action: Schema.Literal("set"), hour: alarmHour }),
  Schema.Struct({ ...alarmSettings, action: Schema.Literal("update"), id: alarmToolId }),
  Schema.Struct({ ...alarmTarget, action: Schema.Literal("toggle"), enabled: alarmFields.enabled }),
  Schema.Struct({ ...alarmTarget, action: Schema.Literal("snooze"), snoozeMinutes: alarmFields.snoozeMinutes, minutes: Schema.optionalKey(snoozeLength) }),
  Schema.Struct({ ...alarmTarget, action: Schema.Literal("dismiss") }),
  Schema.Struct({ ...alarmTarget, action: Schema.Literal("delete") }),
  Schema.Struct({ ...alarmToolBase, action: Schema.Literal("list"), day: Schema.optionalKey(Schema.Trimmed.check(Schema.isNonEmpty())) }),
  Schema.Struct({ ...alarmToolBase, action: Schema.Literal("disable_all") }),
  Schema.Struct({ ...alarmToolBase, action: Schema.Literal("delete_all") }),
  Schema.Struct({ ...alarmToolBase, action: Schema.Literal("restore") }),
]), { onExcessProperty: "error" });
const readAlarmCreate = Schema.decodeUnknownOption(Schema.Struct({
  ...alarmFields, id: Schema.optionalKey(Schema.Trimmed.check(Schema.isNonEmpty())), hour: alarmHour, minute: alarmMinute,
}), { onExcessProperty: "error" });
const readAlarmPatch = Schema.decodeUnknownOption(Schema.Struct({
  ...alarmFields, hour: Schema.optionalKey(alarmHour), minute: Schema.optionalKey(alarmMinute), missed: Schema.optionalKey(Schema.Boolean),
}), { onExcessProperty: "error" });
const readAlarmSnooze = Schema.decodeUnknownOption(Schema.Struct({
  minutes: Schema.optionalKey(snoozeLength), snoozeMinutes: Schema.optionalKey(snoozeLength),
}), { onExcessProperty: "error" });

function alarmOrNotFound(store: AlphaAppsStore, alarm: ClockAlarmRecord | undefined) {
  return alarm === undefined
    ? { status: 404, body: { error: "alarm_not_found" } }
    : { status: 200, body: { alarm, snapshot: store.getClock() } };
}

function clockWrite<T>(write: () => T) {
  try {
    return write();
  } catch (error) {
    if (error instanceof AlphaStoreCapacityError || error instanceof ClockIdConflictError || error instanceof ClockWorldConflictError) {
      return { status: 409, body: { error: error.code, message: error.message } };
    }
    throw error;
  }
}

function createdOrConflict<K extends string, T>(store: AlphaAppsStore, key: K, create: () => T) {
  return clockWrite(() => ({ status: 201, body: { [key]: create(), snapshot: store.getClock() } }));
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
        return clockWrite(() => ({ status: 200, body: store.syncClock(parsed) }));
      },
    },
    {
      method: "POST",
      path: "/api/alpha/clock/alarms",
      handler: (input) => {
        const parsed = readAlarmCreate(input.body);
        if (Option.isNone(parsed)) return { status: 400, body: { error: "invalid_alarm_time" } };
        return createdOrConflict(store, "alarm", () => store.createAlarm({ ...parsed.value, timeZone }));
      },
    },
    {
      method: "PATCH",
      path: "/api/alpha/clock/alarms/{id}",
      handler: (input) => {
        const id = input.parameters.get("id") ?? "";
        const parsed = readAlarmPatch(input.body);
        if (Option.isNone(parsed) || Object.keys(parsed.value).length === 0) {
          return { status: 400, body: { error: "invalid_alarm_patch" } };
        }
        return alarmOrNotFound(store, store.updateAlarm(id, { ...parsed.value, timeZone }));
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
        const parsed = readAlarmSnooze(input.body === undefined ? {} : input.body);
        if (Option.isNone(parsed) || (parsed.value.minutes !== undefined && parsed.value.snoozeMinutes !== undefined)) {
          return { status: 400, body: { error: "invalid_snooze_minutes" } };
        }
        return alarmOrNotFound(store, store.snoozeAlarm(input.parameters.get("id") ?? "", parsed.value.minutes ?? parsed.value.snoozeMinutes));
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
        const parsed = readTimerCreate(input.body);
        if (Option.isNone(parsed)) return { status: 400, body: { error: "invalid_timer_duration" } };
        return clockWrite(() => {
          const timer = store.createTimer(parsed.value);
          if (timer === undefined) return { status: 409, body: { error: "timer_limit_reached" } };
          return { status: 201, body: { timer, snapshot: store.getClock() } };
        });
      },
    },
    {
      method: "PATCH",
      path: "/api/alpha/clock/timers/{id}",
      handler: (input) => {
        const id = input.parameters.get("id") ?? "";
        const parsed = readTimerPatch(input.body);
        if (!id || id !== id.trim() || Option.isNone(parsed)) return { status: 400, body: { error: "invalid_timer_patch" } };
        const updated = store.updateTimer(id, parsed.value);
        if (updated === undefined) {
          return store.getClock().timers.some((timer) => timer.id === id)
            ? { status: 409, body: { error: "timer_state_conflict" } }
            : { status: 404, body: { error: "timer_not_found" } };
        }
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
