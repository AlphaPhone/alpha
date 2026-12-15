// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { AgentPlugin } from "@elizaos/agent-host";
import type { AgentAction } from "./types.ts";

interface MinimalZonedDateTime {
  readonly epochMilliseconds: number;
}

interface MinimalPlainDate {
  readonly year: number;
  readonly month: number;
  readonly day: number;
  add(duration: { readonly days?: number }): MinimalPlainDate;
  toZonedDateTime(timeZone: string | { readonly timeZone: string }): MinimalZonedDateTime;
}

interface MinimalTemporal {
  readonly PlainDate: {
    from(value: string): MinimalPlainDate;
  };
}

interface ZonedParts {
  readonly year: number;
  readonly month: number;
  readonly day: number;
  readonly wallUtc: number;
}

const ISO_DATE_PATTERN = /^(\d{4})-(\d{2})-(\d{2})$/u;
const MAX_CACHED_FORMATTERS = 64;
const DAY_MS = 86_400_000;
const HALF_DAY_MS = 43_200_000;
const SEARCH_WINDOW_MS = 18 * 3_600_000;

const formatterCache = new Map<string, Intl.DateTimeFormat>();
const configuredActions = new WeakSet<AgentAction>();

let activeWorkflowCalls = 0;
let installedTemporalShim: MinimalTemporal | undefined;

function getZonedFormatter(timeZone: string): Intl.DateTimeFormat {
  const cached = formatterCache.get(timeZone);
  if (cached !== undefined) return cached;
  const formatter = new Intl.DateTimeFormat("en-US", {
    timeZone,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  });
  if (formatterCache.size < MAX_CACHED_FORMATTERS) {
    formatterCache.set(timeZone, formatter);
  }
  return formatter;
}

function readZonedParts(formatter: Intl.DateTimeFormat, epochMs: number): ZonedParts {
  let year = 0;
  let month = 0;
  let day = 0;
  let hour = 0;
  let minute = 0;
  let second = 0;
  for (const part of formatter.formatToParts(epochMs)) {
    if (part.type === "year") year = Number(part.value);
    else if (part.type === "month") month = Number(part.value);
    else if (part.type === "day") day = Number(part.value);
    else if (part.type === "hour") hour = Number(part.value) % 24;
    else if (part.type === "minute") minute = Number(part.value);
    else if (part.type === "second") second = Number(part.value);
  }
  return {
    year,
    month,
    day,
    wallUtc: Date.UTC(year, month - 1, day, hour, minute, second),
  };
}

function compareCivilDate(
  actual: { readonly year: number; readonly month: number; readonly day: number },
  target: { readonly year: number; readonly month: number; readonly day: number },
): number {
  if (actual.year !== target.year) return actual.year - target.year;
  if (actual.month !== target.month) return actual.month - target.month;
  return actual.day - target.day;
}

/**
 * Compute the TC39 `GetStartOfDay` epoch millisecond instant for a civil date in an IANA time zone
 * using only `Intl.DateTimeFormat`, so Android Node builds compiled with
 * `--v8-disable-temporal-support` match `Temporal.PlainDate.from(day).toZonedDateTime(tz)`.
 */
function startOfCivilDayMs(year: number, month: number, day: number, timeZone: string): number {
  const formatter = getZonedFormatter(timeZone);
  const target = { year, month, day };
  const targetWallUtc = Date.UTC(year, month - 1, day, 0, 0, 0);
  const offsetAt = (ms: number): number => {
    const wholeSecond = Math.floor(ms / 1000) * 1000;
    return readZonedParts(formatter, wholeSecond).wallUtc - wholeSecond;
  };
  let earliestExact: number | undefined;
  for (const probe of [
    targetWallUtc - DAY_MS,
    targetWallUtc - HALF_DAY_MS,
    targetWallUtc,
    targetWallUtc + HALF_DAY_MS,
    targetWallUtc + DAY_MS,
  ]) {
    const candidate = targetWallUtc - offsetAt(probe);
    if (readZonedParts(formatter, candidate).wallUtc === targetWallUtc) {
      if (earliestExact === undefined || candidate < earliestExact) {
        earliestExact = candidate;
      }
    }
  }
  if (earliestExact !== undefined) return earliestExact;

  let lo = Math.floor((targetWallUtc - SEARCH_WINDOW_MS) / 1000);
  let hi = Math.ceil((targetWallUtc + SEARCH_WINDOW_MS) / 1000);
  while (lo < hi) {
    const mid = Math.floor((lo + hi) / 2);
    if (compareCivilDate(readZonedParts(formatter, mid * 1000), target) >= 0) {
      hi = mid;
    } else {
      lo = mid + 1;
    }
  }
  return lo * 1000;
}

function makePlainDate(year: number, month: number, day: number): MinimalPlainDate {
  return {
    year,
    month,
    day,
    add(duration: { readonly days?: number }): MinimalPlainDate {
      const days = duration?.days ?? 0;
      if (typeof days !== "number" || !Number.isSafeInteger(days)) {
        throw new RangeError("PlainDate.add expects an integer days offset");
      }
      const next = new Date(Date.UTC(year, month - 1, day + days));
      return makePlainDate(next.getUTCFullYear(), next.getUTCMonth() + 1, next.getUTCDate());
    },
    toZonedDateTime(arg: string | { readonly timeZone: string }): MinimalZonedDateTime {
      const timeZone = typeof arg === "string" ? arg : arg?.timeZone;
      if (typeof timeZone !== "string" || timeZone.trim() === "") {
        throw new RangeError("Invalid time zone");
      }
      return { epochMilliseconds: startOfCivilDayMs(year, month, day, timeZone) };
    },
  };
}

function parsePlainDate(raw: string): MinimalPlainDate {
  if (typeof raw !== "string") {
    throw new RangeError("PlainDate.from expects a YYYY-MM-DD string");
  }
  const match = ISO_DATE_PATTERN.exec(raw);
  if (match === null) {
    throw new RangeError(`Invalid PlainDate: ${raw}`);
  }
  const year = Number(match[1]);
  const month = Number(match[2]);
  const day = Number(match[3]);
  const check = new Date(Date.UTC(year, month - 1, day));
  if (check.getUTCFullYear() !== year || check.getUTCMonth() + 1 !== month || check.getUTCDate() !== day) {
    throw new RangeError(`Invalid calendar date: ${raw}`);
  }
  return makePlainDate(year, month, day);
}

const temporalPlainDateCompat: MinimalTemporal = {
  PlainDate: {
    from: parsePlainDate,
  },
};

function acquireWorkflowTemporalCompat(): boolean {
  const host = globalThis as { Temporal?: unknown };
  if (host.Temporal === undefined) {
    host.Temporal = temporalPlainDateCompat;
    installedTemporalShim = temporalPlainDateCompat;
    activeWorkflowCalls = 1;
    return true;
  }
  if (installedTemporalShim !== undefined && host.Temporal === installedTemporalShim) {
    activeWorkflowCalls += 1;
    return true;
  }
  return false;
}

function releaseWorkflowTemporalCompat(): void {
  activeWorkflowCalls = Math.max(0, activeWorkflowCalls - 1);
  if (activeWorkflowCalls === 0 && installedTemporalShim !== undefined) {
    const host = globalThis as { Temporal?: unknown };
    if (host.Temporal === installedTemporalShim) {
      delete host.Temporal;
    }
    installedTemporalShim = undefined;
  }
}

/**
 * Wraps the bundled `@elizaos/plugin-workflow` `WORKFLOW` action in place (preserving WeakMap
 * action bindings such as `showsApp` and `turnReadsFirst`) so `occurrencesOn()` works on Android
 * Node builds compiled with `--v8-disable-temporal-support`.
 *
 * When `globalThis.Temporal` is absent, installs a ref-counted minimal `Temporal.PlainDate`
 * shim backed by `Intl.DateTimeFormat` strictly for the duration of `WORKFLOW` execution and
 * removes it once no `WORKFLOW` calls remain in flight.
 *
 * @public main.vibe imports it by name in the generated host entry.
 */
export function withWorkflowScheduleCompat(plugin: AgentPlugin): AgentPlugin {
  const action = plugin.actions?.find(({ name }) => name === "WORKFLOW");
  if (action === undefined || configuredActions.has(action)) return plugin;
  configuredActions.add(action);
  const original = action.handler;
  action.handler = async (runtime, message, state, options, callback, responses) => {
    const acquired = acquireWorkflowTemporalCompat();
    try {
      return await original(runtime, message, state, options, callback, responses);
    } finally {
      if (acquired) {
        releaseWorkflowTemporalCompat();
      }
    }
  };
  return plugin;
}
