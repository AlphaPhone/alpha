// spec/app/clock/world.md, "Story: Track times around the world"
import type { WorldCityRecord } from "@repo/launcher-records";
import { maxCities } from "../../gen/app__clock__world.ts";

/** One selectable world city in the World Clock catalog. */
export interface CityEntry {
  readonly id: number;
  readonly city: string;
  readonly region: string;
  readonly timeZone: string;
}

/** Live formatted reading for a world city at a given instant. */
export interface CityClockReading {
  readonly time: string;
  readonly period: string;
  readonly offsetLabel: string;
  readonly dayDelta: "Today" | "Tomorrow" | "Yesterday";
  readonly zoneAbbr: string;
  readonly isDaytime: boolean;
}

const RAW_CITIES: ReadonlyArray<readonly [number, string, string, string]> = [
  [1, "New York", "United States", "America/New_York"],
  [2, "Los Angeles", "United States", "America/Los_Angeles"],
  [3, "Chicago", "United States", "America/Chicago"],
  [4, "Denver", "United States", "America/Denver"],
  [5, "Phoenix", "United States", "America/Phoenix"],
  [6, "San Francisco", "United States", "America/Los_Angeles"],
  [7, "Seattle", "United States", "America/Los_Angeles"],
  [8, "Miami", "United States", "America/New_York"],
  [9, "Boston", "United States", "America/New_York"],
  [10, "Atlanta", "United States", "America/New_York"],
  [11, "Dallas", "United States", "America/Chicago"],
  [12, "Houston", "United States", "America/Chicago"],
  [13, "Anchorage", "United States", "America/Anchorage"],
  [14, "Honolulu", "United States", "Pacific/Honolulu"],
  [15, "Toronto", "Canada", "America/Toronto"],
  [16, "Vancouver", "Canada", "America/Vancouver"],
  [17, "Montreal", "Canada", "America/Toronto"],
  [18, "Calgary", "Canada", "America/Edmonton"],
  [19, "Halifax", "Canada", "America/Halifax"],
  [20, "St. John's", "Canada", "America/St_Johns"],
  [21, "Mexico City", "Mexico", "America/Mexico_City"],
  [22, "Monterrey", "Mexico", "America/Monterrey"],
  [23, "Tijuana", "Mexico", "America/Tijuana"],
  [24, "Guatemala City", "Guatemala", "America/Guatemala"],
  [25, "San Jose", "Costa Rica", "America/Costa_Rica"],
  [26, "Panama City", "Panama", "America/Panama"],
  [27, "Havana", "Cuba", "America/Havana"],
  [28, "Kingston", "Jamaica", "America/Jamaica"],
  [29, "San Juan", "Puerto Rico", "America/Puerto_Rico"],
  [30, "Bogota", "Colombia", "America/Bogota"],
  [31, "Lima", "Peru", "America/Lima"],
  [32, "Quito", "Ecuador", "America/Guayaquil"],
  [33, "Caracas", "Venezuela", "America/Caracas"],
  [34, "Santiago", "Chile", "America/Santiago"],
  [35, "Buenos Aires", "Argentina", "America/Argentina/Buenos_Aires"],
  [36, "Montevideo", "Uruguay", "America/Montevideo"],
  [37, "Sao Paulo", "Brazil", "America/Sao_Paulo"],
  [38, "Rio de Janeiro", "Brazil", "America/Sao_Paulo"],
  [39, "Reykjavik", "Iceland", "Atlantic/Reykjavik"],
  [129, "Ponta Delgada", "Portugal", "Atlantic/Azores"],
  [40, "London", "United Kingdom", "Europe/London"],
  [41, "Dublin", "Ireland", "Europe/Dublin"],
  [42, "Lisbon", "Portugal", "Europe/Lisbon"],
  [43, "Madrid", "Spain", "Europe/Madrid"],
  [44, "Barcelona", "Spain", "Europe/Madrid"],
  [45, "Paris", "France", "Europe/Paris"],
  [46, "Brussels", "Belgium", "Europe/Brussels"],
  [47, "Amsterdam", "Netherlands", "Europe/Amsterdam"],
  [48, "Berlin", "Germany", "Europe/Berlin"],
  [49, "Munich", "Germany", "Europe/Berlin"],
  [50, "Frankfurt", "Germany", "Europe/Berlin"],
  [51, "Zurich", "Switzerland", "Europe/Zurich"],
  [52, "Geneva", "Switzerland", "Europe/Zurich"],
  [53, "Vienna", "Austria", "Europe/Vienna"],
  [54, "Rome", "Italy", "Europe/Rome"],
  [55, "Milan", "Italy", "Europe/Rome"],
  [56, "Prague", "Czechia", "Europe/Prague"],
  [57, "Warsaw", "Poland", "Europe/Warsaw"],
  [58, "Budapest", "Hungary", "Europe/Budapest"],
  [59, "Copenhagen", "Denmark", "Europe/Copenhagen"],
  [60, "Oslo", "Norway", "Europe/Oslo"],
  [61, "Stockholm", "Sweden", "Europe/Stockholm"],
  [62, "Helsinki", "Finland", "Europe/Helsinki"],
  [63, "Tallinn", "Estonia", "Europe/Tallinn"],
  [64, "Riga", "Latvia", "Europe/Riga"],
  [65, "Vilnius", "Lithuania", "Europe/Vilnius"],
  [66, "Athens", "Greece", "Europe/Athens"],
  [67, "Bucharest", "Romania", "Europe/Bucharest"],
  [68, "Sofia", "Bulgaria", "Europe/Sofia"],
  [69, "Kyiv", "Ukraine", "Europe/Kyiv"],
  [70, "Istanbul", "Turkey", "Europe/Istanbul"],
  [71, "Moscow", "Russia", "Europe/Moscow"],
  [72, "Casablanca", "Morocco", "Africa/Casablanca"],
  [73, "Algiers", "Algeria", "Africa/Algiers"],
  [74, "Tunis", "Tunisia", "Africa/Tunis"],
  [75, "Cairo", "Egypt", "Africa/Cairo"],
  [76, "Lagos", "Nigeria", "Africa/Lagos"],
  [77, "Accra", "Ghana", "Africa/Accra"],
  [78, "Nairobi", "Kenya", "Africa/Nairobi"],
  [79, "Addis Ababa", "Ethiopia", "Africa/Addis_Ababa"],
  [80, "Johannesburg", "South Africa", "Africa/Johannesburg"],
  [81, "Cape Town", "South Africa", "Africa/Johannesburg"],
  [82, "Jerusalem", "Israel", "Asia/Jerusalem"],
  [83, "Tel Aviv", "Israel", "Asia/Jerusalem"],
  [84, "Beirut", "Lebanon", "Asia/Beirut"],
  [85, "Amman", "Jordan", "Asia/Amman"],
  [86, "Riyadh", "Saudi Arabia", "Asia/Riyadh"],
  [87, "Doha", "Qatar", "Asia/Qatar"],
  [88, "Kuwait City", "Kuwait", "Asia/Kuwait"],
  [89, "Dubai", "United Arab Emirates", "Asia/Dubai"],
  [90, "Muscat", "Oman", "Asia/Muscat"],
  [91, "Tehran", "Iran", "Asia/Tehran"],
  [130, "Kabul", "Afghanistan", "Asia/Kabul"],
  [92, "Tbilisi", "Georgia", "Asia/Tbilisi"],
  [93, "Baku", "Azerbaijan", "Asia/Baku"],
  [94, "Karachi", "Pakistan", "Asia/Karachi"],
  [95, "Lahore", "Pakistan", "Asia/Karachi"],
  [96, "Tashkent", "Uzbekistan", "Asia/Tashkent"],
  [97, "Almaty", "Kazakhstan", "Asia/Almaty"],
  [98, "Mumbai", "India", "Asia/Kolkata"],
  [99, "New Delhi", "India", "Asia/Kolkata"],
  [100, "Bengaluru", "India", "Asia/Kolkata"],
  [101, "Colombo", "Sri Lanka", "Asia/Colombo"],
  [102, "Kathmandu", "Nepal", "Asia/Kathmandu"],
  [103, "Dhaka", "Bangladesh", "Asia/Dhaka"],
  [104, "Yangon", "Myanmar", "Asia/Yangon"],
  [105, "Bangkok", "Thailand", "Asia/Bangkok"],
  [106, "Ho Chi Minh City", "Vietnam", "Asia/Ho_Chi_Minh"],
  [107, "Hanoi", "Vietnam", "Asia/Ho_Chi_Minh"],
  [108, "Jakarta", "Indonesia", "Asia/Jakarta"],
  [109, "Singapore", "Singapore", "Asia/Singapore"],
  [110, "Kuala Lumpur", "Malaysia", "Asia/Kuala_Lumpur"],
  [111, "Manila", "Philippines", "Asia/Manila"],
  [112, "Hong Kong", "China", "Asia/Hong_Kong"],
  [113, "Taipei", "Taiwan", "Asia/Taipei"],
  [114, "Shanghai", "China", "Asia/Shanghai"],
  [115, "Beijing", "China", "Asia/Shanghai"],
  [116, "Shenzhen", "China", "Asia/Shanghai"],
  [117, "Seoul", "South Korea", "Asia/Seoul"],
  [118, "Tokyo", "Japan", "Asia/Tokyo"],
  [119, "Osaka", "Japan", "Asia/Tokyo"],
  [120, "Perth", "Australia", "Australia/Perth"],
  [121, "Adelaide", "Australia", "Australia/Adelaide"],
  [131, "Darwin", "Australia", "Australia/Darwin"],
  [122, "Brisbane", "Australia", "Australia/Brisbane"],
  [123, "Sydney", "Australia", "Australia/Sydney"],
  [124, "Melbourne", "Australia", "Australia/Melbourne"],
  [125, "Auckland", "New Zealand", "Pacific/Auckland"],
  [126, "Wellington", "New Zealand", "Pacific/Auckland"],
  [127, "Suva", "Fiji", "Pacific/Fiji"],
  [128, "UTC", "Coordinated Universal Time", "UTC"],
];

/** Curated catalog of major IANA world cities in display order; each keeps its id forever, and a new city takes the next unused id. */
export const WORLD_CITIES: ReadonlyArray<CityEntry> = RAW_CITIES.map(([id, city, region, timeZone]) => ({ id, city, region, timeZone }));

const byId = new Map<number, CityEntry>(WORLD_CITIES.map((entry) => [entry.id, entry]));

/**
 * Look up a catalog city by its numeric spec id.
 * @throws {never}
 */
export function cityById(id: number): CityEntry | undefined {
  return byId.get(id);
}

// spec/app/clock/world.md, "Syncing from the resident agent admits only valid, unique, bounded city lists"
const byPlace = new Map<string, number>(WORLD_CITIES.map((entry) => [entry.timeZone + "|" + entry.city.toLowerCase(), entry.id]));

function knownCity(row: WorldCityRecord): number | undefined {
  return byPlace.get(row.timeZone + "|" + row.city.trim().toLowerCase());
}

/** @throws {never} */
export function sameCities(current: readonly number[], expected: readonly number[]): boolean {
  return current.length === expected.length && current.every((id, index) => id === expected[index]);
}

function pinned(rows: readonly WorldCityRecord[]): number[] {
  const ids = new Set<number>();
  for (const row of rows) {
    const id = knownCity(row);
    if (id !== undefined) ids.add(id);
  }
  return [...ids];
}

/** @throws {never} */
export function worldChanged(kept: readonly WorldCityRecord[], cities: readonly number[]): boolean {
  return !sameCities(cities, pinned(kept));
}

/** @throws {never} */
export function mergedCities(kept: readonly WorldCityRecord[], cities: readonly number[], incoming: readonly WorldCityRecord[]): number[] | undefined {
  if (incoming.length > maxCities) return undefined;
  const remote = pinned(incoming);
  const before = pinned(kept);
  if (sameCities(cities, before)) return remote;
  const next = cities.filter((id) => !before.includes(id) || remote.includes(id));
  for (const id of remote) if (!before.includes(id) && !next.includes(id)) next.push(id);
  return next.length + incoming.length - remote.length <= maxCities ? next : undefined;
}

/** @throws {never} */
export function wireCities(kept: readonly WorldCityRecord[], cities: readonly number[]): WorldCityRecord[] | undefined {
  const rows = new Map<number, WorldCityRecord>();
  for (const row of kept) {
    const id = knownCity(row);
    if (id !== undefined) {
      if (rows.has(id)) return undefined;
      rows.set(id, row);
    }
  }
  const requested: WorldCityRecord[] = [];
  for (const id of cities) {
    const entry = cityById(id);
    if (entry === undefined) return undefined;
    requested.push(rows.get(id) ?? { ...entry, id: "city-" + id, order: 0 });
  }
  const retained = new Set(cities);
  const next: WorldCityRecord[] = [];
  for (const row of kept) {
    const id = knownCity(row);
    if (id === undefined) next.push(row);
    else if (retained.has(id)) {
      const moved = requested.shift();
      if (moved !== undefined) next.push(moved);
    }
  }
  next.push(...requested);
  if (next.length > maxCities || new Set(next.map((row) => row.id)).size !== next.length) return undefined;
  return next.map((row, order) => ({ ...row, order }));
}

/** Filter catalog cities by city name, country/region, or timezone substring. */
export function searchCities(query: string): ReadonlyArray<CityEntry> {
  const needle = query.trim().toLowerCase();
  if (needle === "") return WORLD_CITIES;
  return WORLD_CITIES.filter((entry) =>
    entry.city.toLowerCase().includes(needle)
    || entry.region.toLowerCase().includes(needle)
    || entry.timeZone.toLowerCase().includes(needle));
}

/** Current host IANA time zone name. */
export function localTimeZone(): string {
  return Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC";
}

interface ZonedParts {
  readonly year: number;
  readonly month: number;
  readonly day: number;
  readonly hour: number;
  readonly minute: number;
}

const partsFormatters = new Map<string, Intl.DateTimeFormat>();
const cityTimeFormatters = new Map<string, Intl.DateTimeFormat>();
const zoneAbbrFormatters = new Map<string, Intl.DateTimeFormat>();

function getPartsFormatter(timeZone: string): Intl.DateTimeFormat {
  let fmt = partsFormatters.get(timeZone);
  if (!fmt) {
    fmt = new Intl.DateTimeFormat("en-CA", {
      timeZone,
      year: "numeric",
      month: "2-digit",
      day: "2-digit",
      hour: "2-digit",
      minute: "2-digit",
      hourCycle: "h23",
    });
    partsFormatters.set(timeZone, fmt);
  }
  return fmt;
}

function getCityTimeFormatter(timeZone: string, hour24: boolean): Intl.DateTimeFormat {
  const key = `${timeZone}|${hour24 ? "24" : "12"}`;
  let fmt = cityTimeFormatters.get(key);
  if (!fmt) {
    fmt = new Intl.DateTimeFormat(undefined, {
      timeZone,
      hour: hour24 ? "2-digit" : "numeric",
      minute: "2-digit",
      hour12: !hour24,
    });
    cityTimeFormatters.set(key, fmt);
  }
  return fmt;
}

function getZoneAbbrFormatter(timeZone: string): Intl.DateTimeFormat {
  let fmt = zoneAbbrFormatters.get(timeZone);
  if (!fmt) {
    fmt = new Intl.DateTimeFormat(undefined, { timeZone, timeZoneName: "short" });
    zoneAbbrFormatters.set(timeZone, fmt);
  }
  return fmt;
}

function zonedDateParts(date: Date, timeZone: string): ZonedParts {
  const parts = getPartsFormatter(timeZone).formatToParts(date);
  let year = 0;
  let month = 0;
  let day = 0;
  let hour = 0;
  let minute = 0;
  for (const part of parts) {
    if (part.type === "year") year = Number(part.value);
    else if (part.type === "month") month = Number(part.value);
    else if (part.type === "day") day = Number(part.value);
    else if (part.type === "hour") hour = Number(part.value) % 24;
    else if (part.type === "minute") minute = Number(part.value);
  }
  return { year, month, day, hour, minute };
}

function offsetMinutesFromParts(zoned: ZonedParts, roundedNowMs: number): number {
  const asUtc = Date.UTC(zoned.year, zoned.month - 1, zoned.day, zoned.hour, zoned.minute);
  return Math.round((asUtc - roundedNowMs) / 60_000);
}

function formatRelativeOffset(diffMinutes: number): string {
  if (diffMinutes === 0) return "0h";
  const sign = diffMinutes > 0 ? "+" : "−";
  const abs = Math.abs(diffMinutes);
  const hours = Math.floor(abs / 60);
  const mins = abs % 60;
  if (mins === 0) return `${sign}${hours}h`;
  return `${sign}${hours}h ${mins}m`;
}

/** Precomputed host-zone reference snapshot for formatting multiple world cities in one pass. */
export interface HostClockReference {
  readonly date: Date;
  readonly roundedNowMs: number;
  readonly localDay: number;
  readonly localOffsetMinutes: number;
}

/** Compute the host timezone reference once for a given instant so formatting many cities avoids redundant lookups. */
export function hostClockReference(nowMs: number, hostZone = localTimeZone()): HostClockReference {
  const date = new Date(nowMs);
  const roundedNowMs = Math.floor(nowMs / 60_000) * 60_000;
  const local = zonedDateParts(date, hostZone);
  return {
    date,
    roundedNowMs,
    localDay: Date.UTC(local.year, local.month - 1, local.day),
    localOffsetMinutes: offsetMinutesFromParts(local, roundedNowMs),
  };
}

/** Format a world city's live wall time, relative offset from local time, and day delta. */
export function formatCityClock(
  timeZone: string,
  nowMs: number,
  hour24: boolean,
  hostZone = localTimeZone(),
  hostRef?: HostClockReference,
): CityClockReading {
  const ref = hostRef ?? hostClockReference(nowMs, hostZone);
  const timeParts = getCityTimeFormatter(timeZone, hour24).formatToParts(ref.date);
  const period = timeParts.find((part) => part.type === "dayPeriod")?.value ?? "";
  const time = timeParts.filter((part) => part.type !== "dayPeriod").map((part) => part.value).join("").trim();
  const zoneParts = getZoneAbbrFormatter(timeZone).formatToParts(ref.date);
  const zoneAbbr = zoneParts.find((part) => part.type === "timeZoneName")?.value ?? timeZone;
  const target = zonedDateParts(ref.date, timeZone);
  const targetDay = Date.UTC(target.year, target.month - 1, target.day);
  const dayDelta = targetDay > ref.localDay ? "Tomorrow" : targetDay < ref.localDay ? "Yesterday" : "Today";
  const diffMinutes = offsetMinutesFromParts(target, ref.roundedNowMs) - ref.localOffsetMinutes;
  const isDaytime = target.hour >= 6 && target.hour < 19;
  return { time, period, offsetLabel: formatRelativeOffset(diffMinutes), dayDelta, zoneAbbr, isDaytime };
}
