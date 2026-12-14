// spec/app/calendar/sharing.md, "The days the owner asked about are read from the calendars Calendar shows, with titles and times alone"; spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
import type { DeviceOperation } from "@elizaos/agent";
import type { AndroidCalendarEvent } from "@elizaos/os-bridges";
import type { Row } from "./shown.ts";
import { onDay } from "./shown.ts";
import { wallTimeSavable } from "../../gen/app__calendar__writing.ts";
import { civilDay, dayStart, localDate, localWallTime, minutesOf } from "./time.ts";

/** The agent's read of the days the owner asked about. */
export type DayRead = Extract<DeviceOperation, { readonly type: "calendar_read_day" }>;

/** The agent's read of the next event. */
export type NextRead = Extract<DeviceOperation, { readonly type: "calendar_read_next" }>;

/** The next event as the agent is told of it: an all-day one by its UTC dates, and whether it is already on. */
export interface NextShared extends SharedEvent {
  readonly timing: "ongoing" | "upcoming";
  readonly timeZone: string;
}

/** The agent's change to an event the owner pointed at. */
export type EventEdit = Extract<DeviceOperation, { readonly type: "calendar_edit_local" }>;

/** An event as the agent is told of it: its title and its times alone. */
export interface SharedEvent {
  readonly title: string;
  readonly start: string;
  readonly end: string;
  readonly allDay: boolean;
}

/** What of an event the agent may be told. */
export type Timed = Pick<Row, "title" | "begin" | "end" | "allDay">;

/** The times a changed event's form opens with. */
export interface Retimed {
  readonly begin: number;
  readonly end: number;
}

const mostShared = 200;
const mostCandidates = 5;

/** The civil day a `YYYY-MM-DD` date names. @throws {never} */
export function civilOf(date: string): number {
  const [year, month, day] = date.split("-").map(Number);
  return Math.round(Date.UTC(year ?? 1970, (month ?? 1) - 1, day ?? 1) / 86_400_000);
}

/** The minutes since midnight a 24-hour `HH:MM` clock names. @throws {never} */
function clockMinutes(clock: string): number {
  const [hour, minute] = clock.split(":").map(Number);
  return (hour ?? 0) * 60 + (minute ?? 0);
}

/** An instant as the agent's wire writes it; the epoch where the phone gave no real time. @throws {never} */
function instant(ms: number): string {
  return new Date(Number.isFinite(ms) ? ms : 0).toISOString();
}

/** `event` as the agent is told of it: its title, without what the wire refuses, and its times. @throws {never} */
export function sharedEvent({ title, begin, end, allDay }: Timed): SharedEvent {
  return { title: title.replaceAll("\0", "").slice(0, 1_000), start: instant(begin), end: instant(Math.max(begin, end)), allDay };
}

/** Whether an event from `begin` to `end` falls in the instants from `from` up to `to`; one without length when it begins there. @throws {never} */
function within(begin: number, end: number, from: number, to: number): boolean {
  return end === begin ? begin >= from && begin < to : begin < to && end > from;
}

/** A phone event as Calendar times it: an all-day date is the same date's midnight on this phone. @throws {never} */
export function phoneTimed(event: AndroidCalendarEvent): Timed {
  return {
    title: event.title ?? "", allDay: event.allDay,
    begin: event.allDay ? localDate(instant(event.begin)) : event.begin,
    end: event.allDay ? localDate(instant(event.end)) : event.end,
  };
}

/** The events that fall on the `days` civil days from `first`, in time order, at most 200, and whether those are all of them. @throws {never} */
export function eventsOn(events: ReadonlyArray<Timed>, first: number, days: number): { readonly events: SharedEvent[]; readonly all: boolean } {
  const from = dayStart(first);
  const to = dayStart(first + days);
  const found = events
    .filter((event) => Number.isFinite(event.begin) && Number.isFinite(event.end) && within(event.begin, event.end, from, to))
    .sort((left, right) => left.begin - right.begin || left.end - right.end || left.title.localeCompare(right.title));
  return { events: found.slice(0, mostShared).map(sharedEvent), all: found.length <= mostShared };
}

/**
 * The phone's event that is on now all day or starts soonest from `now` up to `until`: an all-day one from the start of its own
 * day, a timed one only from `now`, ties going to the shorter, then by title; `null` where there is none.
 * @throws {never}
 */
export function nextOf(events: ReadonlyArray<AndroidCalendarEvent>, now: number, until: number, timeZone: string): NextShared | null {
  const [next] = events
    .map((event) => ({ event, from: event.allDay ? localDate(instant(event.begin)) : event.begin, to: event.allDay ? localDate(instant(event.end)) : event.end }))
    .filter(({ event, from, to }) => Number.isFinite(from) && Number.isFinite(to) && from < until
      && (event.allDay ? to > from && to > dayStart(civilDay(now)) : from >= now && to >= from))
    .sort((left, right) => left.from - right.from || left.to - right.to || (left.event.title ?? "").localeCompare(right.event.title ?? ""));
  if (next === undefined) return null;
  const { title, start, end, allDay } = sharedEvent({ title: next.event.title ?? "", begin: next.event.begin, end: next.event.end, allDay: next.event.allDay });
  return { title, start, end, allDay, timing: allDay && next.from < now ? "ongoing" : "upcoming", timeZone };
}

/** Titles as a pointed-at event compares them: NFKC-normalized, trimmed, runs of spaces folded and case folded. @throws {never} */
function folded(text: string): string {
  return text.normalize("NFKC").trim().replace(/\s+/g, " ").toLocaleLowerCase();
}

/**
 * The events of `rows` the owner pointed at: on the day given, else on the first day from today that has any; starting at the clock
 * time given; and titled as given, exactly where any is, else holding the words.
 * @throws {never}
 */
export function pointedAt(rows: ReadonlyArray<Row>, asked: EventEdit["event"], today: number): ReadonlyArray<Row> {
  const day = asked.date === undefined ? undefined : civilOf(asked.date);
  const minutes = asked.time === undefined ? undefined : clockMinutes(asked.time);
  const upcoming = dayStart(today);
  const timed = rows.filter((row) => (day === undefined ? within(row.begin, row.end, upcoming, Number.MAX_SAFE_INTEGER) : onDay(row, day))
    && (minutes === undefined || (!row.allDay && minutesOf(row.begin) === minutes && (day === undefined || civilDay(row.begin) === day))));
  const name = asked.title === undefined ? undefined : folded(asked.title);
  const exact = name === undefined ? timed : timed.filter((row) => folded(row.title) === name);
  const titled = name === undefined || exact.length > 0 ? exact : timed.filter((row) => folded(row.title).includes(name));
  if (day !== undefined) return titled;
  const soonest = Math.min(...titled.map((row) => Math.max(today, civilDay(row.begin))));
  return titled.filter((row) => Math.max(today, civilDay(row.begin)) === soonest);
}

/** The events of `rows` titled exactly as `asked` names, on the day and at the start it gives, else on the first day from today that has any. @throws {never} */
export function namedExactly(rows: ReadonlyArray<Row>, asked: EventEdit["event"] & { readonly title: string }, today: number): ReadonlyArray<Row> {
  return pointedAt(rows, asked, today).filter((row) => folded(row.title) === folded(asked.title));
}

/** The first few of the events pointed at, as the agent is told of them. @throws {never} */
export function candidates(rows: ReadonlyArray<Row>): SharedEvent[] {
  return rows.slice(0, mostCandidates).map(sharedEvent);
}

/**
 * When `row` runs once `change` is made: on the new day at the new clock time, each kept where the owner gave none, for the new
 * length or else its own. An all-day event keeps whole days and moves only to a new day.
 * @throws {never}
 */
export function retimed(row: Pick<Row, "begin" | "end" | "allDay">, change: EventEdit["change"]): Retimed | undefined {
  const day = change.date === undefined ? civilDay(row.begin) : civilOf(change.date);
  if (row.allDay) {
    const begin = dayStart(day);
    return { begin, end: dayStart(day + Math.max(1, civilDay(row.end) - civilDay(row.begin))) };
  }
  const minutes = change.time === undefined ? minutesOf(row.begin) : clockMinutes(change.time);
  const start = localWallTime(day, Math.floor(minutes / 60), minutes % 60);
  if (!wallTimeSavable(start.kind)) return undefined;
  const begin = change.date === undefined && change.time === undefined ? row.begin : start.ms;
  const length = change.durationMinutes === undefined ? row.end - row.begin : change.durationMinutes * 60_000;
  const end = begin + length;
  const endClock = new Date(end);
  const finish = localWallTime(civilDay(end), endClock.getHours(), endClock.getMinutes());
  return length > 0 && wallTimeSavable(finish.kind) ? { begin, end } : undefined;
}
