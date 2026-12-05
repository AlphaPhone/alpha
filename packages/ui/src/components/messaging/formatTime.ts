import { dateFormat } from "../../lib/format.ts";

const clockFormat = dateFormat({ hour: "2-digit", minute: "2-digit" });
const weekdayFormat = dateFormat({ weekday: "short" });
const monthDayFormat = dateFormat({ month: "short", day: "numeric" });
const monthDayYearFormat = dateFormat({ month: "short", day: "numeric", year: "numeric" });
const shortDateYearFormat = dateFormat({ month: "short", day: "numeric", year: "2-digit" });

function localDayStart(ms: number): number {
  const date = new Date(ms);
  return new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime();
}

function dayDiff(atMs: number, nowMs: number): number {
  const dayMs = 86_400_000;
  return Math.round((localDayStart(nowMs) - localDayStart(atMs)) / dayMs);
}

/** Formats a message clock timestamp (`HH:MM`). */
export function formatMessageClock(atMs: number): string {
  return Number.isFinite(atMs) && atMs > 0 ? clockFormat.format(atMs) : "";
}

/** Formats a chat list timestamp: `HH:MM` today, weekday within the past week, `Dec 2` this year, or short date with year. */
export function formatListTime(atMs: number, nowMs: number): string {
  if (!Number.isFinite(atMs) || atMs <= 0) return "";
  if (!Number.isFinite(nowMs) || nowMs <= 0) return clockFormat.format(atMs);
  const diff = dayDiff(atMs, nowMs);
  if (diff === 0) return clockFormat.format(atMs);
  if (diff > 0 && diff < 7) return weekdayFormat.format(atMs);
  if (new Date(atMs).getFullYear() === new Date(nowMs).getFullYear()) return monthDayFormat.format(atMs);
  return shortDateYearFormat.format(atMs);
}

/** Formats a timeline day divider pill (`Today`, `Yesterday`, `Dec 2`, or `Nov 14, 2023`). */
export function formatDateDivider(atMs: number, nowMs: number): string {
  if (!Number.isFinite(atMs) || atMs <= 0) return "";
  if (!Number.isFinite(nowMs) || nowMs <= 0) return monthDayFormat.format(atMs);
  const diff = dayDiff(atMs, nowMs);
  if (diff === 0) return "Today";
  if (diff === 1) return "Yesterday";
  if (new Date(atMs).getFullYear() === new Date(nowMs).getFullYear()) return monthDayFormat.format(atMs);
  return monthDayYearFormat.format(atMs);
}
