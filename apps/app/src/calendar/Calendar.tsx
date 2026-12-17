// spec/app/calendar/index.md, "Story: See my days"; spec/app/calendar/index.md, "Story: Move through the days"; spec/app/calendar/index.md, "Story: Look at an event"; spec/app/calendar/index.md, "Story: Search my events and choose which calendars I see"; spec/app/calendar/editor.md, "Story: Write an event"; spec/app/calendar/agent.md, "Story: Approve what the agent changes"; spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"
import { displayWallTime } from "@elizaos/plugin-calendar-client";
import {
  type CalendarBlock, Button, CalendarAgendaRow, CalendarAnswer, CalendarAnswers, CalendarChip, CalendarDayChips, CalendarEventAction, CalendarEventBlock, CalendarEventMenu, CalendarEventPage,
  CalendarEventRow, CalendarEventRows, CalendarFieldRow, CalendarFormCard, CalendarFormDate, CalendarFormPage, CalendarFormRow, CalendarFormTitle, CalendarHeader, CalendarSwitch,
  CalendarHeaderAction, CalendarInvite, CalendarJoin, CalendarList, CalendarListHeading, CalendarMonthPanel, CalendarNotice, CalendarNoticeAction, CalendarNotesField,
  CalendarPerson, CalendarPickerField, type CalendarPickerFieldProps, CalendarSearchBar, CalendarPill, CalendarTimeline, CalendarTimeRow, type CalendarTimeRowProps, CalendarWeekStrip, ConfirmDialog, Label, ListGroup, ListRow, Sheet, SheetContent, Spinner, StatusDot, Switch,
  calendarHourHeight, cn, dockClearance, focusRing,
} from "@repo/ui";
import { Effect, Exit, type ManagedRuntime, Option, SubscriptionRef } from "effect";
import {
  Bell, Calendar as CalendarIcon, CalendarDays, ChevronRight, Layers, MapPin, Pencil, Plus, Repeat, Search, Settings, TextAlignStart, Trash2, Undo2, UserRound, Video, X,
} from "lucide-react";
import { type MouseEvent as ReactMouseEvent, type ReactNode, type RefCallback, type RefObject, memo, useCallback, useDeferredValue, useMemo, useRef, useState, useSyncExternalStore } from "react";
import * as View from "../../gen/app__calendar.ts";
import { useMachine as useView } from "../../gen/app__calendar.react.ts";
import type { Shell as ShellState } from "../../gen/app__shell.ts";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { type Canvas, daysFor } from "../../gen/app__shell__keyboard.ts";
import { useMachine as useCanvas } from "../../gen/app__shell__keyboard.react.ts";
import type * as Changes from "../../gen/app__calendar__agent.ts";
import { useMachine as useChanges } from "../../gen/app__calendar__agent.react.ts";
import * as Editor from "../../gen/app__calendar__editor.ts";
import * as Link from "../../gen/app__calendar__link.ts";
import { useMachine as useLink } from "../../gen/app__calendar__link.react.ts";
import { LinkCache, pauseShown, refreshAccount, setUp, writableDestination } from "./link.vibe";
import { isIOS } from "../platform/index.vibe";
import { shallow, useStore, useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import type { Alpha, Resident } from "../runtime/ui.tsx";
import { AppBack, launcherTop, useStandaloneAppSurface } from "../shell/ui.tsx";
import { useMachine as useEditor } from "../../gen/app__calendar__editor.react.ts";
import { useMachine as useHeld } from "../../gen/app__calendar__deletions.react.ts";
import type { Event as DeletionEvent } from "../../gen/app__calendar__deletions.ts";
import {
  type ReplyWord, calendarName, dayEmptiness, firstColumnDay, monthCells, replyWord, rowShown, showsOffsets, statusAction, timelineFirstHour, timelineLastHour,
} from "../../gen/app__calendar__presentation.ts";
import {
  type Occurrences as WritingOccurrences, type SaveBlock, deviceRoute, earlierStart, goingOffered, laterStart, longerEnd, managedDeleteOffered, managedScopeAllowed, maybeOffered,
  newEventTarget, offeredOn, saveBlock, shorterEnd, timingChangeAllowed, timingLocked, wallTimeSavable,
} from "../../gen/app__calendar__writing.ts";
import { type Deletions, type Reach, rowHidden, shortReview } from "../../gen/app__calendar__deletions.ts";
import { type RequestStatus, requestStatus } from "../../gen/app__calendar__agent.ts";
import { bindScreenControlVisit, claimScreenPress, isScreenTargetProtected, reportScreenPress, screenControlVisit, screenFullyVisible, seeScreen } from "../assistant/screen-dom.ts";
import { suiteScreenDestination, suiteScreenRowAt } from "../assistant/suite-web-screen.ts";
import { type Request, type RequestFields, type RequestsStore, reviewedTimes } from "./requests.ts";
import { Machine as CalendarMachine } from "../../gen/app__calendar.effect.vibe";
import { Machine as EditorMachine } from "../../gen/app__calendar__editor.effect.vibe";
import { type Calendared, openColumn } from "./calendar.vibe";
import { confirmDelete } from "./deletions.vibe";
import { type Fields, confirmCalendarReschedule, keepShownDraft, kept, readKept, resumeDraft, rowFields, saveCalendarReminder, saveEvent, startForm, takeOtherDraft, takeSaved, typed } from "./editor.vibe";
import { OwnerReady } from "./owner.vibe";
import { type Row, type ShownStore, daysOf, onDay, searchText, searchWords } from "./shown.ts";
import { EditPresentation, Requests, Shown, isolatedOwner } from "./stores.vibe";
import { type CalendarRow, calendarRowKey, datedReminders } from "./reminders.ts";
import { RemindersShelf } from "../reminders/shelf.vibe";
import { ReminderPage } from "./ReminderPage.tsx";
import { SourceNote } from "./SourceNote.tsx";
import { eventKey } from "./noteOrigin.vibe";
import { ReminderReview } from "./ReminderReview.tsx";
import { testMocks } from "../platform/index.vibe";
import { allows } from "../../gen/kit__permission.ts";
import { civilDay, dateOf, dayStart, localWallTime, minutesOf, monthStart, readWindow, shiftDays, wallDateTime, wallSpan, weekStart } from "./time.ts";
import { From } from "../runtime/index.vibe";

export interface CalendarProps {
  /** Provides Calendar's machines and scoped stores, `Calendared` of calendar.vibe. */
  runtime: ManagedRuntime.ManagedRuntime<Calendared | Resident, unknown>;
  /** Alpha, for the shell's Back in Calendar's own header. */
  alpha?: Alpha;
}

const hourMinute = new Intl.DateTimeFormat(undefined, { hour: "numeric", minute: "2-digit" });
const hourOnly = new Intl.DateTimeFormat(undefined, { hour: "numeric" });
const shortDateParts = { weekday: "short", month: "short", day: "numeric" } satisfies Intl.DateTimeFormatOptions;
const shortDate = new Intl.DateTimeFormat(undefined, shortDateParts);
const shortUtcDate = new Intl.DateTimeFormat(undefined, { ...shortDateParts, timeZone: "UTC" });
const monthDay = new Intl.DateTimeFormat(undefined, { month: "short", day: "numeric" });
const monthDayYear = new Intl.DateTimeFormat(undefined, { month: "short", day: "numeric", year: "numeric" });
const longDate = new Intl.DateTimeFormat(undefined, { weekday: "long", month: "long", day: "numeric" });
const fullDate = new Intl.DateTimeFormat(undefined, { weekday: "long", month: "long", day: "numeric", year: "numeric" });
const monthOnly = new Intl.DateTimeFormat(undefined, { month: "long" });
const monthYear = new Intl.DateTimeFormat(undefined, { month: "long", year: "numeric" });
const monthChoices = Array.from({ length: 12 }, (_, at) => ({ value: at, label: monthOnly.format(new Date(2000, at, 1)) }));
const narrowDay = new Intl.DateTimeFormat(undefined, { weekday: "narrow" });
const shortDay = new Intl.DateTimeFormat(undefined, { weekday: "short" });
const columnDate = new Intl.DateTimeFormat(undefined, { weekday: "short", day: "numeric" });
const cellLabel = new Intl.DateTimeFormat(undefined, { weekday: "long", month: "long", day: "numeric" });

const views: ReadonlyArray<{ layout: View.Layout; label: string }> = [
  { layout: "Timeline", label: "Day" },
  { layout: "Agenda", label: "Schedule" },
];

const changes: Readonly<Record<Changes.Change, string>> = { Create: "Add event", Update: "Change event", Delete: "Delete an event", Respond: "Answer an invitation" };
const replies: Readonly<Record<Changes.Reply, string>> = { NoReply: "", Going: "Going", Maybe: "Maybe", NotGoing: "Not going" };
const results: Partial<Record<Changes.Result, string>> = {
  Done: "Saved",
  NotFound: "Sent, not yet visible",
  Refused: "Couldn't apply change",
  InDoubt: "Change unconfirmed",
  Declined: "Declined",
  DeletedByReceipt: "Deleted",
  Unverified: "Sent, unverified",
};

const statuses: Readonly<Record<RequestStatus, string>> = {
  StatusUnavailable: "Unavailable", StatusExpired: "Expired", StatusAwaiting: "Waiting for you", StatusApprovalUnavailable: "Approval unavailable",
  StatusRetryable: "Retryable", StatusDeclined: "Declined", StatusClosed: "Closed", StatusNotConfirmed: "Not confirmed",
};

const occurrences: Readonly<Record<Request["occurrences"], string>> = {
  "": "", instance: "This occurrence only", this_and_following: "This and following occurrences", series: "Every event in the series",
};

const words: Readonly<Record<ReplyWord, string>> = {
  NoReplyWord: "", WordOrganizer: "Organizer", WordAwaiting: "Invited", WordGoing: "", WordMaybe: "Maybe",
  WordDeclined: "Declined", WordDelegated: "Delegated", WordInvited: "Invited",
};

const repeats: ReadonlyArray<{ repeat: NonNullable<Fields["repeat"]>; label: string }> = [
  { repeat: "NoRepeat", label: "Once" }, { repeat: "Daily", label: "Daily" }, { repeat: "Weekdays", label: "Weekdays" }, { repeat: "Weekly", label: "Weekly" },
];
const reminderRepeats: ReadonlyArray<{ repeat: NonNullable<Fields["reminderRepeat"]>; label: string }> = [
  { repeat: "none", label: "Once" }, { repeat: "daily", label: "Daily" }, { repeat: "weekdays", label: "Weekdays" }, { repeat: "weekly", label: "Weekly" },
];
const reminderAlerts = [{ minutes: null, label: "None" }, { minutes: 0, label: "At start" }, { minutes: 10, label: "10 min" }, { minutes: 60, label: "1 hour" }];

const alerts: ReadonlyArray<{ minutes: number | undefined; label: string }> = [
  { minutes: undefined, label: "None" }, { minutes: 0, label: "At start" }, { minutes: 10, label: "10 min" }, { minutes: 60, label: "1 hour" },
];

const saveOff: Readonly<Record<SaveBlock, string>> = {
  SaveAllowed: "", WaitLoading: "Loading…", WaitSaving: "Saving…", OtherAccount: "Wrong account",
  CheckEvent: "", AddTitle: "", NoCalendar: "Calendar unavailable", NoAccess: "",
};

const scopeWriting: Readonly<Record<Exclude<Editor.Scope, "Unchosen">, WritingOccurrences>> = {
  ThisOne: "ThisOccurrence", ThisAndFollowing: "FromThisOn", WholeSeries: "EntireSeries",
};

const hourMs = 3_600_000;
const insetFocus = cn(focusRing, "focus-visible:-outline-offset-focus");

/** Subscribe to the runtime-scoped `Shown` shelf. */
function useShown(runtime: CalendarProps["runtime"]): ShownStore {
  const store = useMemo(() => runtime.runSync(Shown), [runtime]);
  useStore(store);
  return store;
}

/** Subscribe to the runtime-scoped `LinkCache` UI snapshot. */
function useLinkCache(runtime: CalendarProps["runtime"]) {
  const cache = useMemo(() => runtime.runSync(LinkCache), [runtime]);
  const subscribe = useCallback((listener: () => void) => cache.subscribe(listener), [cache]);
  const snapshot = useCallback(() => cache.snapshot(), [cache]);
  return useSyncExternalStore(subscribe, snapshot, snapshot);
}

/** Subscribe to the runtime-scoped `Requests` shelf. */
function useRequests(runtime: CalendarProps["runtime"]): RequestsStore {
  const store = useMemo(() => runtime.runSync(Requests), [runtime]);
  useStore(store);
  return store;
}

/** The deletions under way that hide rows: each one's event and reach while it waits, is sent, or awaits its read. */
type Hiding = Pick<Deletions, "waiting" | "reach" | "sending" | "sendingReach" | "hiding" | "hidingReach">;

const selectHiding = (d: Deletions | undefined): Hiding | undefined => (d === undefined ? undefined
  : { waiting: d.waiting, reach: d.reach, sending: d.sending, sendingReach: d.sendingReach, hiding: d.hiding, hidingReach: d.hidingReach });

/** What the days read of the canvas: whether the agenda replaces the timeline, and the width and text size that set how many days fit. */
const selectLayout = (c: Canvas | undefined) => (c === undefined ? undefined : { agenda: c.agenda, canvasWidth: c.canvasWidth, textScale: c.textScale });
const assistantOf = (shell: ShellState | undefined) => shell?.assistant;

/** What the days read of the editor: whether its form covers them, whether a change waits for approval, and whether a new event can start on `day`. */
const coveringOn = (day: number) => (e: Editor.Editor | undefined) => (e === undefined ? undefined
  : { owner: e.owner, shown: e.shown, formKey: [e.owner, e.form, e.target, e.draftId].join("/"), filed: e.filed, starts: Editor.enabled(e, { type: "newEvent", day }) });

/** Resetting a slot the phone cannot read, as this build may: only a development build resets it. */
const slotReset = (): Editor.Event => ({ type: "resetSlot", development: testMocks() });

function resumableEvent(e: Editor.Editor) {
  return e.form === "NewEvent" && e.kept && !e.unreadable && e.confirming === "NoConfirm" && !e.unknownCreate
    && !Editor.inFlight(e) && Editor.canRestore(e, e.revision) && Editor.typable(Editor.restore(e, e.revision)) ? editorReady(e) : undefined;
}

/** What the draft banner draws, and each of its actions the editor allows now: none of what the owner types into the form. */
const draftsShown = (e: Editor.Editor | undefined) => (e === undefined ? undefined : {
  owner: e.owner, draftId: e.draftId, unreadable: e.unreadable, banner: e.banner, form: e.form, day: e.day, revision: e.revision,
  reset: Editor.enabled(e, slotReset()), restore: Editor.canRestore(e, e.revision), ready: resumableEvent(e),
  askDiscard: Editor.enabled(e, { type: "askDiscard" }), discard: Editor.enabled(e, { type: "discard" }), callOff: Editor.enabled(e, { type: "callOff" }),
});

/** What an open event can ask of the editor: Edit, a delete at each reach, and the answers Going and Maybe, and `all` of them. */
function eventAsks(row: Row) {
  const edit: Editor.Event = { type: "editEvent", id: row.id, revision: row.revision, day: civilDay(row.begin), repeats: row.recurring };
  const deleteAt = (scope: Editor.Scope): Editor.Event => ({ type: "deleteEvent", id: row.id, revision: row.revision, scope, repeating: row.recurring });
  const deletes: Readonly<Record<Reach, Editor.Event>> = { OneEvent: deleteAt("ThisOne"), FromThisOn: deleteAt("ThisAndFollowing"), WholeSeries: deleteAt("WholeSeries") };
  const respond = (going: boolean, offered: boolean): Editor.Event => ({ type: "respond", id: row.id, revision: row.revision, going, offered });
  const going = respond(true, goingOffered(row.answer, row.answerable));
  const maybe = respond(false, maybeOffered(row.answer, row.answerable));
  return { edit, deletes, going, maybe, all: [edit, deletes.OneEvent, deletes.FromThisOn, deletes.WholeSeries, going, maybe] };
}

/** Whether the editor holds the event `id` as unconfirmed, undefined while it has no state. */
const latchedOn = (id: Row["id"]) => (e: Editor.Editor | undefined) => e?.latched.includes(id);

/** Whether the editor allows each of `events` now, none while it has no state: a slice that changes only when one of the answers does. */
const enabledOf = (events: ReadonlyArray<Editor.Event>) => (e: Editor.Editor | undefined): ReadonlyArray<boolean> => events.map((event) => e !== undefined && Editor.enabled(e, event));

// spec/app/calendar/deletions.md, "A deletion hides its event, the series from this occurrence on, or the whole series, and only rows of the same source"
/** Whether a deletion waiting, being sent or awaiting its read hides a row, preserving its phase-specific reach. */
function hiddenBy(d: Hiding | undefined, shown: ShownStore): (row: Row) => boolean {
  const active = d === undefined ? [] : ([[d.waiting, d.reach], [d.sending, d.sendingReach], [d.hiding, d.hidingReach]] as const)
    .filter(([id]) => id !== 0).map(([id, reach]) => ({ id, reach, held: shown.lastSeen(id) }));
  return (row) => active.some(({ id, reach, held }) => (held
    ? rowHidden(reach, row.id === id, held.series !== "" && row.series === held.series, row.begin >= held.begin, row.source === held.source)
    : row.id === id));
}

/** A row with the first and last civil day it falls on, worked out once for every day that asks. */
interface OnDays {
  readonly row: CalendarRow;
  readonly first: number;
  readonly last: number;
}

const onDays = (row: CalendarRow): OnDays => ({ row, ...daysOf(row) });

/** The rows of `schedule` that fall on civil `day`. */
function rowsOn(schedule: ReadonlyArray<OnDays>, day: number): ReadonlyArray<CalendarRow> {
  return schedule.filter((one) => one.first <= day && day <= one.last).map((one) => one.row);
}

/** Whether anything of `schedule` falls on civil `day`. */
function busyOn(schedule: ReadonlyArray<OnDays>, day: number): boolean {
  return schedule.some((one) => one.first <= day && day <= one.last);
}

/** The window the schedule and search list: from the read window's start to the end of the month after next. */
function listWindowOf(anchor: number): { begin: number; end: number } {
  return { begin: readWindow(anchor).begin, end: dayStart(monthStart(anchor, 2)) };
}

const noRows: ReadonlyArray<Row> = [];

function eventOpening(row: Row, type: "openEvent" | "openFoundEvent" = "openEvent") {
  return { type, id: row.id, place: row.place !== "", video: row.video !== "", local: row.source === "Phone", web: row.link !== "" } as const;
}

// spec/app/calendar/index.md, "Opening an invitation over the days keeps the selected day and leaves the answer to the owner"
function invitationOpening(row: Row) {
  const { id, place, video, web } = eventOpening(row);
  return { type: "openInvitation", id, place, video, web } as const;
}

/** How a row of the days, the schedule or a search opens, as the view `s` allows it now. */
function openers(s: View.Calendar, send: (event: View.Event) => Promise<unknown>, runtime: CalendarProps["runtime"]) {
  const openRow = (row: CalendarRow): (() => void) | undefined => {
    if ("record" in row) {
      const event = { type: "openReminder", id: row.id } as const;
      return View.enabled(s, event) ? () => void send(event) : undefined;
    }
    const event = eventOpening(row, s.overlay === "Search" || s.layout === "Agenda" ? "openFoundEvent" : "openEvent");
    const day = civilDay(row.begin);
    if (View.enabled(s, event)) return () => void send(event);
    if (event.type === "openEvent" && View.enabled(s, { type: "pickDay", day })) return () => void send({ type: "pickDay", day }).then(() => send(event));
    return undefined;
  };
  const openColumnRow = (row: CalendarRow, day: number, columns: number) => {
    if ("record" in row || day === s.anchor) return openRow(row);
    const event = { ...eventOpening(row), type: "openColumnEvent", day, columns } as const;
    return View.enabled(s, event) ? () => void runtime.runPromise(openColumn(row.id, day, columns)) : undefined;
  };
  return { openRow, openColumnRow };
}

/** A time as the timeline's blocks give it: "9:30", without the part of the day. */
function clock(ms: number): string {
  return hourMinute.formatToParts(ms).filter((part) => part.type !== "dayPeriod").map((part) => part.value).join("").trim();
}

/** A civil day as Calendar names it: Today, Tomorrow, Yesterday, or its short date. */
function dayName(day: number, today: number): string {
  if (day === today) return "Today";
  if (day === today + 1) return "Tomorrow";
  if (day === today - 1) return "Yesterday";
  return shortDate.format(dateOf(day));
}

/** The local wall-clock hours into civil `day` for `ms`, immune to DST day-length shifts. */
function hoursInto(ms: number, day: number): number {
  const atDay = civilDay(ms);
  if (atDay < day) return 0;
  if (atDay > day) return 24;
  const at = new Date(ms);
  return at.getHours() + at.getMinutes() / 60 + at.getSeconds() / 3600;
}

const offset = (ms: number) => -new Date(ms).getTimezoneOffset();
const utc = (minutes: number) => `UTC${minutes < 0 ? "−" : "+"}${String(Math.floor(Math.abs(minutes) / 60)).padStart(2, "0")}:${String(Math.abs(minutes) % 60).padStart(2, "0")}`;

// spec/app/calendar/presentation.md, "An interval shows UTC offsets only when they differ at its ends, and its dates only when they differ"
/** An event's time as its page says it: its dates where they differ, and the UTC offsets where a clock change falls inside it. */
function interval(row: Row): string {
  const last = Math.max(row.begin, row.end - 1);
  const spans = civilDay(row.begin) !== civilDay(last);
  if (row.allDay) return spans ? `${monthDay.format(row.begin)} – ${monthDay.format(last)} · All day` : "All day";
  const zones = showsOffsets(offset(row.begin), offset(row.end)) ? [` (${utc(offset(row.begin))})`, ` (${utc(offset(row.end))})`] : ["", ""];
  if (spans) return `${monthDay.format(row.begin)} ${hourMinute.format(row.begin)}${zones[0]} – ${monthDay.format(last)} ${hourMinute.format(row.end)}${zones[1]}`;
  if (zones[0] !== "") return `${hourMinute.format(row.begin)}${zones[0]} – ${hourMinute.format(row.end)}${zones[1]}`;
  return hourMinute.formatRange(row.begin, row.end);
}

/** The time of a row in the schedule or search results. */
function listTime(row: CalendarRow): string {
  if (row.allDay) return "All day";
  if ("record" in row) return hourMinute.format(row.begin);
  const same = civilDay(row.begin) === civilDay(Math.max(row.begin, row.end - 1));
  return `${hourMinute.format(row.begin)} – ${same ? "" : `${monthDay.format(row.end)} `}${hourMinute.format(row.end)}`;
}

// spec/app/calendar/presentation.md, "The timeline runs from seven to midnight and grows to hold every event of the day"
/** The first and last hour the timeline of `day` draws: seven to eleven at night, earlier or later only for an event that needs it. */
function span(rows: ReadonlyArray<CalendarRow>, day: number): { first: number; last: number } {
  const timed = rows.filter((row) => !row.allDay);
  const startHour = (row: CalendarRow) => (civilDay(row.begin) < day ? 0 : new Date(row.begin).getHours());
  const endHour = (row: CalendarRow) => (civilDay(Math.max(row.begin, row.end - 1)) > day ? 24 : Math.ceil(hoursInto(row.end, day)));
  return { first: timelineFirstHour(Math.min(7, ...timed.map(startHour))), last: Math.min(24, timelineLastHour(Math.max(23, ...timed.map(endHour)))) };
}

/** Each timed event of `day` in its lane, side by side where events overlap, guarded against non-positive spans. */
function lanes(rows: ReadonlyArray<CalendarRow>, day: number): ReadonlyArray<{ row: CalendarRow; start: number; length: number; lane: number; lanes: number }> {
  const timed = rows.filter((row) => !row.allDay).map((row) => {
    const start = Math.min(23.75, Math.max(0, hoursInto(row.begin, day)));
    const rawEnd = Math.min(24, hoursInto(row.end, day));
    const fallback = row.end > row.begin ? (row.end - row.begin) / hourMs : 0.25;
    const length = rawEnd > start ? rawEnd - start : Math.min(24 - start, Math.max(0.25, fallback));
    return { row, start, length: Math.max(0.25, length) };
  }).sort((a, b) => a.start - b.start || b.length - a.length);
  const ends: number[] = [];
  const laneOf = timed.map(({ start, length }) => {
    const lane = ends.findIndex((end) => end <= start + 0.001);
    const at = lane === -1 ? ends.length : lane;
    ends[at] = start + length;
    return at;
  });
  return timed.map((one, at) => {
    const own = laneOf[at] ?? 0;
    const count = timed.reduce((most, other, index) => (index !== at && other.start < one.start + one.length && other.start + other.length > one.start
      ? Math.max(most, Math.max(laneOf[index] ?? 0, own) + 1) : most), 1);
    return { ...one, lane: own, lanes: count };
  });
}

/** A row's calendar color: the agent's own calendar in the accent, every other in the text color. */
function stripe(row: Row): "primary" | "foreground" {
  return row.source === "Google" && /(^|\/)primary$/.test(row.calendarId) ? "primary" : "foreground";
}

/** Up to two initials of a name or an address. */
function initials(name: string): string {
  const parts = name.replace(/@.*/, "").split(/[\s._-]+/).filter((part) => part !== "");
  return parts.slice(0, 2).map((part) => part[0]?.toUpperCase() ?? "").join("") || "?";
}

/** A local `HH:MM` of `ms`, and a local `YYYY-MM-DD`. */
function timeValue(ms: number): string {
  const at = new Date(ms);
  return `${String(at.getHours()).padStart(2, "0")}:${String(at.getMinutes()).padStart(2, "0")}`;
}
function dateValue(ms: number): string {
  const at = new Date(ms);
  return `${at.getFullYear()}-${String(at.getMonth() + 1).padStart(2, "0")}-${String(at.getDate()).padStart(2, "0")}`;
}

/** A length of time as the form says it: "1 h", "30 min", "1 h 15 min". */
function duration(ms: number): string {
  const minutes = Math.round(ms / 60_000);
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return [h ? `${h} h` : "", m ? `${m} min` : ""].filter((part) => part !== "").join(" ");
}

/** Axis hour entries for `[first..last]` formatted from DST-free reference wall hours, including 24:00 when needed. */
function axisHours(first: number, last: number): ReadonlyArray<{ hour: number; label: string }> {
  const cap = Math.min(last, 24);
  return Array.from({ length: cap - first + 1 }, (_, at) => first + at).map((hour) => ({
    hour,
    label: hourOnly.format(new Date(2000, 0, 1, hour % 24, 0)),
  }));
}

function drawnDay({ owner, anchor, today }: Pick<View.Calendar, "owner" | "anchor" | "today">): string {
  return JSON.stringify([owner, anchor, today]);
}

function drawnCalendar(state: Pick<View.Calendar, "owner" | "anchor" | "today" | "layout">): string {
  return JSON.stringify([drawnDay(state), state.layout]);
}

const calendarRoot = "[data-alpha-calendar-root]";
const calendarsLayer = "calendar-calendars";

function calendarsVisit(state: View.Calendar): string | undefined {
  if (!state.front || !View.uncovered(state) || state.open !== 0 || state.reminder !== 0
    || (state.owner === 0 && !allows(state.access))) return undefined;
  return JSON.stringify([drawnCalendar(state), state.wide, state.access, state.connected]);
}

function sameCalendarsVisit(runtime: CalendarProps["runtime"], root: Element, expected: string, overlay: View.Overlay) {
  const latest = runtime.runSync(Effect.flatMap(CalendarMachine, (machine) => machine.get()));
  return root.isConnected && root.getAttribute("data-alpha-suite-ready") === drawnCalendar(latest)
    && calendarsVisit(latest) === expected && latest.overlay === overlay;
}

function reportCalendarPress(button: HTMLButtonElement, moved: Promise<unknown>, arrived: ((anchor: Element) => boolean) | undefined) {
  if (arrived === undefined) { void moved; return; }
  reportScreenPress(button, moved.then(() => () => {
    const seen = seeScreen(button.ownerDocument);
    if (!seen?.root) return false;
    const anchor = seen.layer !== undefined || seen.root.matches(calendarRoot) ? seen.root : seen.root.querySelector(calendarRoot);
    return anchor !== null && arrived(anchor);
  }));
}

function calendarsOpener(runtime: CalendarProps["runtime"], state: View.Calendar, readDateButton: (() => HTMLButtonElement | null) | undefined,
  open: () => Promise<unknown>, month?: string) {
  const visit = calendarsVisit(state);
  const available = visit !== undefined && (month === undefined
    ? View.canOpenCalendars(state) : View.canCloseOverlay(state) && View.canOpenCalendars(View.closeOverlay(state)));
  const source = available ? JSON.stringify([visit, state.overlay, month]) : undefined;
  const destination = (button: HTMLButtonElement) => {
    const root = (readDateButton?.() ?? button).closest(calendarRoot);
    const origin = month === undefined ? root : button.closest("[data-alpha-calendar-month]");
    if (visit === undefined || !root || !origin?.contains(button) || !sameCalendarsVisit(runtime, root, visit, state.overlay)
      || (month !== undefined && origin.getAttribute("data-alpha-suite-ready") !== month)) return undefined;
    return (anchor: Element) => anchor !== origin && sameCalendarsVisit(runtime, root, visit, "CalendarsSheet")
      && anchor.matches(`[data-alpha-suite-layer="${calendarsLayer}"][data-state="open"]`);
  };
  const bind: RefCallback<HTMLButtonElement> = (button) => {
    if (!button) return;
    return suiteScreenDestination(button, () => destination(button), source);
  };
  return {
    key: source,
    ref: available ? bind : undefined,
    "data-alpha-suite-control": available ? calendarsLayer : undefined,
    "data-screen-press-receipt": available ? "" : undefined,
    onClick: ({ currentTarget }: ReactMouseEvent<HTMLButtonElement>) => {
      const arrived = available ? destination(currentTarget) : undefined;
      reportCalendarPress(currentTarget, open(), arrived);
    },
  };
}

type EventList = "Timeline" | "Agenda" | "Invitations" | { readonly query: string };

function partialPhoneRead(state: View.Calendar, shown: ShownStore): boolean {
  return allows(state.access) && (state.phoneLimited || shown.partial("Phone"));
}

function dayReadVisit(state: View.Calendar, list: EventList = "Timeline"): string | undefined {
  const invitation = list === "Invitations";
  const displayed = typeof list === "string"
    ? state.overlay === "NoOverlay" && (invitation ? state.connected && state.layout !== "Agenda" : state.layout === list)
    : state.overlay === "Search";
  if (!displayed || !state.front || state.covered || !View.uncovered(state) || state.open !== 0 || state.reminder !== 0 || state.writing) return undefined;
  if (allows(state.access) ? state.phoneDay !== state.anchor : !invitation) return undefined;
  if (state.connected && (list === "Timeline" || state.owner <= 0 || !View.eventWindowLoaded(state, false) || state.googleLimited)) return undefined;
  if (state.google.status === "Failed" || state.google.status === "Loading") return undefined;
  return JSON.stringify([drawnCalendar(state), state.overlay, state.wide, state.access, state.hidden, state.phone.ticket, state.phone.status,
    state.connected, state.google.ticket, state.google.status]);
}

const calendarEventLayer = "calendar-event-detail";
const calendarEventList = "[data-alpha-calendar-phone-read][data-screen-scrollport]";
const maxEventPosition = 999_999_999;

function openedEventVisit(state: View.Calendar, row: Row): string {
  return JSON.stringify([state.owner, row.source, row.id, row.revision, state.inspection.ticket]);
}

interface EventSource {
  readonly runtime: CalendarProps["runtime"];
  readonly shown: ShownStore;
  readonly visit: string;
  readonly revision: number;
  readonly standalone: boolean;
  readonly list: EventList;
}

function useEventSource(runtime: CalendarProps["runtime"], state: View.Calendar | undefined, list: EventList | undefined) {
  const shown = useShown(runtime);
  const revision = shown.snapshot();
  const standalone = useStandaloneAppSurface();
  const confirmed = useStore(useMemo(() => runtime.runSync(OwnerReady).confirmed, [runtime]));
  const visit = state && list && (!allows(state.access) || state.phone.status === "Loaded") && !partialPhoneRead(state, shown)
    && (!state.connected || (state.owner === confirmed && !shown.partial("Google"))) ? dayReadVisit(state, list) : undefined;
  return useMemo(() => visit === undefined || list === undefined ? undefined
    : { runtime, shown, visit, revision, standalone, list }, [runtime, shown, visit, revision, standalone, list]);
}

// spec/app/calendar/index.md, "Schedule and Search open an event in the loaded window without changing the selected day"; spec/app/calendar/index.md, "Opening an invitation over the days keeps the selected day and leaves the answer to the owner"
function captureEvent(source: EventSource, button: HTMLButtonElement, row: Row, position: number) {
  const { runtime, shown, visit, revision, list } = source;
  const root = button.closest(calendarRoot);
  const invitation = list === "Invitations";
  const rows = button.closest(invitation ? "[data-alpha-calendar-invites]" : calendarEventList);
  const card = button.closest("[data-alpha-suite-row]");
  if (!root || !rows || !card) return undefined;
  const input = root.querySelector<HTMLInputElement>("[role='search'] input");
  const confirmed = runtime.runSync(OwnerReady).confirmed;
  const opening = invitation ? invitationOpening(row) : eventOpening(row, list === "Timeline" ? "openEvent" : "openFoundEvent");
  const read = () => runtime.runSync(Effect.flatMap(CalendarMachine, (machine) => machine.get()));
  const guard = (live: View.Calendar) => dayReadVisit(live, list) === visit && !partialPhoneRead(live, shown)
    && (!live.connected || confirmed.get() === live.owner) && shown.snapshot() === revision && shown.find(row.id) === row
    && shown.visible(live.hidden, allows(live.access), live.connected).includes(row) && screenControlVisit(button) === source
    && root.getAttribute("data-alpha-suite-layer") === (typeof list === "string" ? "calendar-day" : "calendar-search")
    && (typeof list === "string" || (input !== null && root.contains(input) && input.value === list.query && !isScreenTargetProtected(input)))
    && rows.getAttribute(invitation ? "data-alpha-calendar-invites" : "data-alpha-calendar-phone-read") === visit && root.contains(rows) && !button.disabled
    && !isScreenTargetProtected(button) && card.contains(button) && suiteScreenRowAt(rows, card, position)
    && (!invitation || screenFullyVisible(button)) && View.enabled(live, opening);
  const before = read();
  if (!guard(before)) return undefined;
  const expected = View.step(before, opening).state;
  const ready = openedEventVisit(expected, row);
  let accepted = false;
  return {
    async open() {
      accepted = Exit.isSuccess(await runtime.runPromiseExit(Effect.flatMap(CalendarMachine, (machine) => machine.send(opening, guard))));
      return accepted;
    },
    arrived(detail: Element) {
      const after = read();
      const title = detail.querySelector("h1");
      return accepted && root.contains(detail) && detail.getAttribute("data-alpha-suite-layer") === calendarEventLayer
        && detail.getAttribute("data-alpha-suite-ready") === ready && openedEventVisit(after, row) === ready
        && after.front && !after.covered && View.uncovered(after) && after.detail === "Showing"
        && after.overlay === "NoOverlay" && drawnCalendar(after) === drawnCalendar(expected)
        && after.phone.ticket === before.phone.ticket && after.google.ticket === before.google.ticket
        && after.connected === before.connected && (!after.connected || confirmed.get() === after.owner)
        && after.open === row.id && shown.find(row.id) === row
        && (invitation ? !after.local && shown.snapshot() === revision && after.access === before.access && after.hidden === before.hidden
          : after.local && allows(after.access))
        && title !== null && title.textContent === (row.title || "Untitled event") && screenFullyVisible(title);
    },
    root,
  };
}

const eventPresses = new WeakMap<HTMLButtonElement, () => Promise<boolean>>();

function eventControl(
  source: EventSource, row: CalendarRow, position: number, ownerOpen: (() => void) | undefined,
): CalendarBlock["screen"] {
  if (!ownerOpen || "record" in row || position >= maxEventPosition) return undefined;
  const invitation = source.list === "Invitations";
  if (invitation ? row.source !== "Google" || row.answer !== "AnswerAwaited"
    : row.source !== "Phone" || row.recurring || row.answer !== "NotInvited") return undefined;
  return {
    label: `Open ${invitation ? "invitation" : "event"} in position ${position + 1}`,
    destination: calendarEventLayer,
    bind(button) {
      if (button === null) return undefined;
      const unbind = bindScreenControlVisit(button, source);
      if (!source.standalone) return unbind;
      const clear = suiteScreenDestination(button, () => {
        const capture = captureEvent(source, button, row, position);
        if (capture === undefined) return undefined;
        eventPresses.set(button, () => capture.open());
        return (anchor) => capture.arrived(anchor);
      }, source);
      return () => { unbind(); clear(); eventPresses.delete(button); };
    },
    press({ currentTarget: button }) {
      const thinOpen = eventPresses.get(button);
      if (thinOpen !== undefined) {
        eventPresses.delete(button);
        void thinOpen();
        return;
      }
      if (claimScreenPress(button, async () => {
        const capture = captureEvent(source, button, row, position);
        if (capture === undefined || !await capture.open()) return false;
        return () => {
          const front = seeScreen(button.ownerDocument)?.root;
          const detail = capture.root.querySelector(`[data-alpha-suite-layer="${calendarEventLayer}"]`);
          return front !== undefined && front.contains(capture.root) && detail !== null && capture.arrived(detail);
        };
      })) return;
      ownerOpen();
    },
  };
}

function bindSearchReset(button: HTMLButtonElement | null) {
  if (!button) return undefined;
  return suiteScreenDestination(button, () => {
    const layer = button.closest("[data-alpha-suite-layer='calendar-search']");
    const input = layer?.querySelector<HTMLInputElement>("[role='search'] input");
    if (!layer || !input) return undefined;
    return (arrived) => arrived === layer && !input.isConnected
      && layer.querySelector<HTMLInputElement>("[role='search'] input")?.value === "";
  });
}

function bindDrawnDay(element: HTMLButtonElement | null, { current, target, label }: {
  readonly current: string;
  readonly target: string;
  readonly label: string;
}) {
  if (!element) return undefined;
  return suiteScreenDestination(element, () => {
    const day = element.closest("[data-alpha-suite-layer='calendar-day']");
    const week = day?.querySelector("[data-alpha-calendar-week]");
    if (!day || !week || week.getAttribute("data-alpha-suite-ready") !== current) return undefined;
    return (shown) => shown === day && shown.querySelector("[data-alpha-calendar-week]") === week
      && week.getAttribute("data-alpha-suite-ready") === target
      && week.querySelector("[aria-current='date']")?.getAttribute("data-screen-label") === label;
  });
}

/** Calendar: the anchored day from the phone's calendar and the agent's, an event, its form, and the agent's card. */
export function Calendar({ runtime, alpha }: CalendarProps) {
  const view = useView(runtime);
  const s = view.state;
  const anchor = s?.anchor ?? 0;
  const today = s?.today ?? 0;
  const confirmed = useStore(useMemo(() => runtime.runSync(OwnerReady).confirmed, [runtime]));
  const form = useEditor(runtime, useMemo(() => coveringOn(anchor), [anchor]), shallow).state;
  const editor = form?.owner === confirmed && s?.owner === confirmed ? form : undefined;
  const hiding = useHeld(runtime, selectHiding, shallow).state;
  const shown = useShown(runtime);
  const layout = useCanvas(runtime, selectLayout, shallow).state;
  const [width, setWidth] = useState(0);
  const dateButtonRef = useRef<HTMLButtonElement>(null);
  const surface = useCallback((element: HTMLDivElement | null) => {
    if (!element) return;
    setWidth(element.clientWidth);
    if (typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(() => setWidth(element.clientWidth));
    observer.observe(element);
    return () => observer.disconnect();
  }, []);
  const restoreFocus = useCallback(() => dateButtonRef.current?.focus({ preventScroll: true }), []);
  const currentDay = s && drawnDay(s);
  const todayDay = s && drawnDay({ owner: s.owner, anchor: today, today });
  const todayButtonRef = useCallback((element: HTMLButtonElement | null) => {
    if (currentDay === undefined || todayDay === undefined) return;
    return bindDrawnDay(element, { current: currentDay, target: todayDay, label: fullDate.format(dateOf(today)) });
  }, [currentDay, todayDay, today]);
  const [searchRound, setSearchRound] = useState(0);
  const reminderRecords = useMemo(() => runtime.runSync(Effect.map(RemindersShelf, (found) => found.store)), [runtime]);
  const local = useStore(reminderRecords);
  const reminders = useMemo(() => datedReminders(local), [local]);
  const listed = s === undefined ? noRows : shown.visible(s.hidden, allows(s.access), s.connected);
  const visible = useMemo(() => {
    const deleted = hiddenBy(hiding, shown);
    return listed.filter((row) => !deleted(row));
  }, [listed, hiding, shown]);
  const schedule = useMemo(() => [...visible, ...reminders].map(onDays), [visible, reminders]);
  const invites = useMemo(() => {
    const upcoming = visible.filter((row) => row.answer === "AnswerAwaited" && row.end > dayStart(today));
    const ordered = [...upcoming].sort((a, b) => Number(onDay(b, anchor)) - Number(onDay(a, anchor)) || a.begin - b.begin);
    const seenSeries = new Set<string>();
    return ordered.filter((row) => {
      if (row.series === "") return true;
      const key = `${row.source}:${row.calendarId}:${row.series}`;
      if (seenSeries.has(key)) return false;
      seenSeries.add(key);
      return true;
    });
  }, [visible, today, anchor]);
  const openedReminder = reminders.find((row) => row.id === s?.reminder);
  const dayReminders = reminders.filter((row) => onDay(row, anchor)).length;
  const retryGuardRef = useRef<((latest: View.Calendar) => boolean) | undefined>(undefined);
  const busy = s?.front ? null : <section aria-label="Calendar" aria-busy className={cn("absolute inset-0 flex flex-col overflow-hidden leading-plain", launcherTop)}>
    <CalendarHeader title="Calendar" className="pr-2 pl-2" leading={alpha ? <AppBack alpha={alpha} firstPage className="size-13 [&_svg]:size-5.5" /> : null} />
    <div className="flex flex-1 items-center justify-center"><Spinner label="Opening Calendar" /></div>
  </section>;
  if (!s) return busy;
  const send = (event: View.Event) => () => void view.send(event);
  const open = s.open === 0 ? undefined : shown.find(s.open);
  const cut = s.connected && (s.googleLimited || shown.partial("Google"));
  const phoneCut = partialPhoneRead(s, shown);
  const free = dayEmptiness(!cut, phoneCut, View.empty(s)) === "DayFree";
  // spec/app/calendar/presentation.md, "Story: Know what to do when Calendar cannot read"
  const disconnected = s.owner === 0 && !shown.present() && statusAction(s.connected, false) === "OfferSettings"
    && visible.length === 0 && dayReminders === 0;
  const searching = s.overlay === "Search";
  const listing = searching || s.layout === "Agenda";
  const listWindow = listWindowOf(s.anchor);
  const largeAgenda = layout?.agenda ?? false;
  const month = s.overlay === "MonthDialog" || s.overlay === "LayoutMenu";
  const anchorDate = dateOf(s.anchor);
  const title = anchorDate.getFullYear() === dateOf(s.today).getFullYear() ? monthOnly.format(anchorDate) : monthYear.format(anchorDate);
  const room = Math.min(width, layout?.canvasWidth ?? width);
  const count = !listing && !largeAgenda && s.wide ? daysFor(room, layout?.textScale ?? 100) : 1;
  const pageCovered = open !== undefined || openedReminder !== undefined || editor?.shown === true;
  const thinDays = s.front && s.overlay === "NoOverlay" && !pageCovered && s.layout !== "Agenda";
  const returnDay = drawnCalendar(s);
  const { key: calendarsKey, ...calendarsControl } = calendarsOpener(runtime, s, undefined, () =>
    s.overlay === "CalendarsSheet" ? Promise.resolve() : view.send({ type: "openCalendars" }));
  const refresh = { type: "refresh" } as const;
  const retryVisit = thinDays && !largeAgenda && s.phone.status === "Failed" ? dayReadVisit(s) : undefined;
  const retryDay = () => {
    const current = retryGuardRef.current;
    retryGuardRef.current = undefined;
    void runtime.runPromiseExit(Effect.flatMap(CalendarMachine, (machine) => machine.send(refresh, current)));
  };
  const bindRetryDay: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || retryVisit === undefined) return undefined;
    return suiteScreenDestination(button, () => {
      const root = button.closest("[data-alpha-calendar-root]");
      const notice = button.closest("[role='status']");
      const timeline = root?.querySelector("[data-alpha-calendar-phone-read]");
      if (!root || !notice || !timeline) return undefined;
      const current = (latest: View.Calendar) => dayReadVisit(latest) === retryVisit && root.contains(button)
        && timeline.getAttribute("data-alpha-calendar-phone-read") === retryVisit;
      const read = () => runtime.runSync(Effect.flatMap(CalendarMachine, (machine) => machine.get()));
      const before = read();
      if (!current(before) || !View.canRefresh(before)) return undefined;
      const asked = View.refresh(before).state;
      const expected = dayReadVisit(View.phoneAnswered(asked, asked.phone.ticket, true, 0, false));
      if (expected === undefined) return undefined;
      retryGuardRef.current = current;
      return (arrived) => arrived === root && !notice.isConnected
        && root.querySelector("[data-alpha-calendar-phone-read]") === timeline
        && timeline.getAttribute("data-alpha-calendar-phone-read") === expected && dayReadVisit(read()) === expected;
    }, retryVisit, "read");
  };
  const page = (
    <div ref={surface} data-alpha-calendar-root="" hidden={!s.front} inert={!s.front} data-alpha-suite-ready={s.front ? returnDay : undefined}
      data-alpha-suite-layer={!s.front || month || pageCovered ? undefined : searching ? "calendar-search" : "calendar-day"}
      className={cn("absolute inset-0 flex-col overflow-hidden leading-plain", s.front ? "flex" : "hidden", launcherTop)}>
      <div className="relative shrink-0">
        <CalendarHeader inert={pageCovered} title={title} titleRef={dateButtonRef} titleLayer={month ? undefined : "calendar-date"} expanded={month} onTitle={month ? send({ type: "closeOverlay" }) : view.can({ type: "openMonth" }) ? send({ type: "openMonth" }) : undefined}
          className="pr-2 pl-2" leading={alpha ? <AppBack alpha={alpha} firstPage className="size-13 [&_svg]:size-5.5" /> : null}>
          {!month && view.can({ type: "goToday" }) ? (
            <CalendarHeaderAction aria-label="Today" ref={thinDays ? todayButtonRef : undefined}
              data-alpha-suite-control={thinDays ? "calendar-day" : undefined} onClick={send({ type: "goToday" })}>
              <CalendarDays aria-hidden />
            </CalendarHeaderAction>
          ) : null}
          {!month && s.wide && (searching || view.can({ type: "openSearch" })) ? (
            <CalendarHeaderAction aria-label={searching ? "Reset event search" : "Search events"} data-alpha-suite-control="calendar-search"
              data-consequence={searching ? "none" : undefined}
              ref={searching ? bindSearchReset : undefined} onClick={() => { setSearchRound(searchRound + 1); if (!searching) void view.send({ type: "openSearch" }); }}>
              <Search aria-hidden />
            </CalendarHeaderAction>
          ) : null}
          {!month && !s.wide && (s.owner > 0 || allows(s.access)) && (s.overlay === "CalendarsSheet" || view.can({ type: "openCalendars" })) ? (
            <CalendarHeaderAction key={calendarsKey} aria-label="Calendars" {...calendarsControl}><Layers aria-hidden /></CalendarHeaderAction>
          ) : null}
          {!month && editor?.starts ? <CalendarHeaderAction aria-label="New event" data-alpha-suite-control={newEventLayer} onClick={() => void runtime.runPromise(startForm({ type: "newEvent", day: s.anchor }, s.anchor))}><Plus aria-hidden /></CalendarHeaderAction> : null}
        </CalendarHeader>
      </div>
      <div data-alpha-subview="calendar-list" inert={month || pageCovered} className="relative flex min-h-0 flex-1 flex-col">
        {searching ? <Searching key={searchRound} runtime={runtime} rows={schedule} from={listWindow.begin} until={listWindow.end} disconnected={disconnected} /> : null}
        <Access runtime={runtime} />
        {dayReminders > 0 && s.owner === 0 && !shown.present() && view.can({ type: "openAccountSettings" }) ? (
          <button type="button" aria-label="Open Calendar settings" onClick={send({ type: "openAccountSettings" })}
            className="mb-2 ml-4 flex min-h-11 shrink-0 items-center gap-1.5 self-start rounded-full bg-secondary px-3.5 text-meta text-foreground">
            <Settings aria-hidden className="size-4.5" />Not connected
          </button>
        ) : null}
        {phoneCut ? <CalendarNotice tone="caution">Partial phone events</CalendarNotice> : null}
        {cut ? <CalendarNotice tone="caution">Partial Google events</CalendarNotice> : null}
        {s.phone.status === "Failed" || s.google.status === "Failed" ? (
          <CalendarNotice tone="caution" actions={view.can(refresh) ? (
            <CalendarNoticeAction aria-label="Retry" data-alpha-suite-control={retryVisit === undefined ? undefined : "calendar-day"}
              ref={retryVisit === undefined ? undefined : bindRetryDay} onClick={retryDay}><Undo2 aria-hidden />Retry</CalendarNoticeAction>
          ) : null}>
            Couldn't load day
          </CalendarNotice>
        ) : null}
        {editor?.filed ? <CalendarNotice>Awaiting approval</CalendarNotice> : null}
        <PausedDeletion runtime={runtime} />
        {editor ? <Drafts runtime={runtime} view={s} /> : null}
        <Proposal runtime={runtime} />
        <ShownDays runtime={runtime} schedule={schedule} invites={invites} count={count} largeAgenda={largeAgenda} disconnected={disconnected} free={free}
          dayReminders={dayReminders} month={month} thinDays={thinDays} />
      </div>
      {month ? <Month runtime={runtime} schedule={schedule} restoreFocus={restoreFocus} dateButton={dateButtonRef} /> : null}
      <Calendars runtime={runtime} dateButton={dateButtonRef} />
      {open === undefined ? null : <EventPage runtime={runtime} row={open} today={s.today} inert={editor?.shown === true} />}
      {openedReminder && alpha ? <ReminderPage alpha={alpha} runtime={runtime} row={openedReminder} inert={editor?.shown === true}
        returnDay={s.front && s.overlay === "NoOverlay" && !s.review && !editor?.shown ? returnDay : undefined} /> : null}
      {editor?.shown ? <Form key={editor.formKey} runtime={runtime} day={s.anchor} today={s.today} connected={s.connected} viewOwner={s.owner} /> : null}
      {s.front ? <DeleteReview runtime={runtime} /> : null}
    </div>
  );
  return <>{busy}{page}</>;
}

// spec/app/calendar/index.md, "Picking a day in the week strip or the month dialog shows that day's timeline"
/** The days under the header: the week strip, invitations, all-day events, and the timeline, the day's agenda or the schedule. Drawn again only when what they show changes, never for the form or a page over them. */
const ShownDays = memo(function ShownDays({ runtime, schedule, invites, count, largeAgenda, disconnected, free, dayReminders, month, thinDays }: CalendarProps & {
  schedule: ReadonlyArray<OnDays>;
  invites: ReadonlyArray<Row>;
  count: number;
  largeAgenda: boolean;
  disconnected: boolean;
  free: boolean;
  dayReminders: number;
  month: boolean;
  thinDays: boolean;
}) {
  const { state: s, send: sendView } = useView(runtime);
  const eventSource = useEventSource(runtime, s, s?.layout === "Agenda" ? "Agenda" : "Timeline");
  const invitations = useEventSource(runtime, s, thinDays && invites.length > 0 ? "Invitations" : undefined);
  const owner = s?.owner ?? 0;
  const anchor = s?.anchor ?? 0;
  const today = s?.today ?? 0;
  const weekDates = useMemo(() => {
    const current = drawnDay({ owner, anchor, today });
    const first = weekStart(anchor);
    return Array.from({ length: 7 }, (_, at) => {
      const day = first + at;
      const date = dateOf(day);
      const label = fullDate.format(date);
      const target = drawnDay({ owner, anchor: day, today });
      return {
        key: day, letter: narrowDay.format(date), date: date.getDate(), label: longDate.format(date), screenLabel: label,
        today: day === today, selected: day === anchor,
        bind: (element: HTMLButtonElement | null) => bindDrawnDay(element, { current, target, label }),
      };
    });
  }, [owner, anchor, today]);
  if (!s) return null;
  if (s.overlay === "Search") return null;
  const send = (event: View.Event) => () => void sendView(event);
  const { openRow, openColumnRow } = openers(s, sendView, runtime);
  if (s.layout === "Agenda") {
    const agendaFrom = dayStart(s.today);
    const listWindow = listWindowOf(s.anchor);
    return (
      <CalendarList aria-label="Schedule" data-alpha-calendar-layout={s.layout} data-alpha-suite-ready={drawnDay(s)}
        data-alpha-calendar-phone-read={eventSource?.visit} data-screen-scrollport=""
        className={dockClearance} range={`Through ${monthDayYear.format(listWindow.end - 1)}`}>
        <Days rows={schedule.filter(({ row }) => row.end > agendaFrom && row.begin < listWindow.end)} today={s.today} from={agendaFrom} open={openRow}
          source={eventSource} empty={disconnected ? "Not connected" : "No upcoming events"} />
      </CalendarList>
    );
  }
  const now = s.readAt > 0 ? hoursInto(s.readAt, s.today) : undefined;
  const week = weekDates.map(({ bind, screenLabel, ...date }) => {
    const event = { type: "pickDay", day: date.key } as const;
    const onPick = View.enabled(s, event) ? send(event) : undefined;
    const thin = thinDays ? { label: screenLabel, press: onPick ? { layer: "calendar-day", ref: bind } : undefined } : undefined;
    return { ...date, busy: busyOn(schedule, date.key), onPick, thin };
  });
  const block = (row: CalendarRow, day: number, placed: { start: number; length: number; lane: number; lanes: number }, columns = 1): CalendarBlock => ({
    key: calendarRowKey(row), title: row.title || "Untitled event", sub: "record" in row ? undefined : row.place || (row.video ? "Video call" : ""), time: clock(Math.max(row.begin, dayStart(day))),
    label: `${row.title || "Untitled event"}, ${clock(row.begin)}`, ...placed,
    tone: !("record" in row) && row.answer === "AnswerAwaited" ? "invite" : "plain", stripe: "record" in row ? "primary" : stripe(row), onOpen: openColumnRow(row, day, columns),
  });
  const dayEmpty = (text: string, offerSettings = false) => (
    <>
      <CalendarIcon aria-hidden className="size-7" />
      {text}
      {offerSettings && View.enabled(s, { type: "openAccountSettings" }) ? (
        <button type="button" aria-label="Open Calendar settings" onClick={send({ type: "openAccountSettings" })}
          className={cn(insetFocus, "mt-1.5 flex min-h-11 items-center gap-1.5 rounded-full bg-secondary px-4 text-sm leading-plain font-semibold text-foreground")}>
          <Settings aria-hidden className="size-4.5" />Settings
        </button>
      ) : null}
    </>
  );
  const rows = rowsOn(schedule, s.anchor);
  const columns = count > 1 ? Array.from({ length: count }, (_, at) => {
    const day = firstColumnDay(s.anchor, count) + at;
    return { day, rows: rowsOn(schedule, day) };
  }) : [];
  const allDay = (columns.length > 0 ? columns : [{ day: s.anchor, rows }]).flatMap(({ day, rows: listed }) =>
    listed.filter((row) => row.allDay).map((row) => ({ day, row })));
  const empty = s.anchor === s.today ? "Nothing scheduled today" : "Free all day";
  const visit = dayReadVisit(s);
  const timeline = () => {
    const spans = columns.length > 0 ? columns.map(({ day, rows: listed }) => span(listed, day)) : [span(rows, s.anchor)];
    const hours = axisHours(Math.min(...spans.map((one) => one.first)), Math.max(...spans.map((one) => one.last)));
    const firstHour = hours[0]?.hour ?? 7;
    const lastHour = hours.at(-1)?.hour ?? 23;
    return <CalendarTimeline hours={hours} data-alpha-calendar-phone-read={visit} data-screen-scrollport=""
      className={cn("pt-2", dockClearance)}
      blocks={columns.length > 0 ? [] : lanes(rows, s.anchor).map((placed, position) => {
        const drawn = block(placed.row, s.anchor, placed);
        const screen = thinDays && eventSource && eventControl(eventSource, placed.row, position, drawn.onOpen);
        return screen ? { ...drawn, screen } : drawn;
      })}
      now={s.anchor === s.today && columns.length === 0 ? now : undefined}
      empty={disconnected ? dayEmpty("Not connected", true)
        : columns.length > 0 ? (columns.every((one) => one.rows.length === 0) && free ? dayEmpty("Free on these days") : undefined)
        : free && dayReminders === 0 ? dayEmpty(empty) : undefined}
      columns={columns.length > 0 ? (
        <div data-alpha-calendar-days="" className="absolute inset-y-0 right-4 left-15 grid" style={{ gridTemplateColumns: `repeat(${columns.length}, minmax(0, 1fr))` }}>
          {columns.map(({ day, rows: listed }) => (
            <div key={day} data-alpha-calendar-day="" role="group" aria-label={longDate.format(dateOf(day))} aria-current={day === s.anchor ? "date" : undefined} className="relative border-l border-border">
              {lanes(listed, day).map((placed) => {
                const one = block(placed.row, day, placed, columns.length);
                return <ColumnBlock key={one.key} block={one} first={firstHour} />;
              })}
              {day === s.today && now !== undefined && now >= firstHour && now <= lastHour && <div aria-hidden className="pointer-events-none absolute inset-x-0 h-0.5 bg-primary" style={{ top: (now - firstHour) * calendarHourHeight + 8 }} />}
            </div>
          ))}
        </div>
      ) : null} />;
  };
  return (
    <>
      <CalendarWeekStrip days={week} data-alpha-calendar-layout={s.layout} data-alpha-suite-ready={drawnDay(s)} />
      {invites.length > 0 && !month ? (
        <div data-alpha-calendar-invites={invitations?.visit ?? ""} className="flex max-h-36 shrink-0 flex-col gap-2 overflow-y-auto overscroll-contain px-4 pb-2">
          {invites.map((row, position) => {
            const opening = invitationOpening(row);
            const onOpen = row.source === "Google" && View.enabled(s, opening) ? send(opening) : openRow(row);
            return <Invite key={row.id} runtime={runtime} row={row} today={s.today} onOpen={onOpen}
              screen={invitations && eventControl(invitations, row, position, onOpen)} />;
          })}
        </div>
      ) : null}
      {allDay.length > 0 && !largeAgenda ? (
        <div data-alpha-calendar-all-day="" className="flex max-h-33 shrink-0 gap-2.5 overflow-y-auto overscroll-contain pr-4 pb-2 pl-3">
          <span className="w-9.5 shrink-0 pt-3 text-right text-2xs leading-plain text-muted-foreground">All day</span>
          <div className="flex min-w-0 grow flex-col gap-1.5">
            {allDay.map(({ day, row }) => {
              const rowTitle = row.title || "Untitled event";
              const label = columns.length > 0 ? `${columnDate.format(dateOf(day))} · ${rowTitle}` : rowTitle;
              const openAllDay = openColumnRow(row, day, count);
              return <button key={`${calendarRowKey(row)}:${day}`} type="button" aria-label={`${label}, All day`} disabled={!openAllDay} onClick={openAllDay}
                className={cn(insetFocus, "min-h-11 rounded-md bg-secondary px-4 py-2.5 text-left text-sm font-semibold")}>{label}</button>;
            })}
          </div>
        </div>
      ) : null}
      {columns.length > 0 ? (
        <div aria-hidden className="grid shrink-0 pr-4 pb-1.5 pl-15 text-meta font-semibold text-muted-foreground" style={{ gridTemplateColumns: `repeat(${columns.length}, minmax(0, 1fr))` }}>
          {columns.map(({ day }) => <span key={day} className={day === s.anchor ? "truncate pl-2 text-foreground" : "truncate pl-2"}>{columnDate.format(dateOf(day))}</span>)}
        </div>
      ) : null}
      {largeAgenda ? (
        <CalendarList aria-label="Calendar agenda" className={dockClearance}>
          <CalendarListHeading>{dayName(s.anchor, s.today)}</CalendarListHeading>
          {disconnected ? <div className="flex flex-col items-center gap-1.5 text-center text-sm text-muted-foreground">{dayEmpty("Not connected", true)}</div> : null}
          {rows.length === 0 && !disconnected && free ? <p className="flex items-center gap-2 text-sm text-muted-foreground"><CalendarIcon aria-hidden className="size-4.5 shrink-0" />{empty}</p> : null}
          {[...rows].sort((a, b) => Number(b.allDay) - Number(a.allDay) || a.begin - b.begin).map((row) => {
            const time = row.allDay ? "All day" : hourMinute.format(Math.max(row.begin, dayStart(s.anchor)));
            const rowTitle = row.title || "Untitled event";
            const openAgenda = openRow(row);
            return <CalendarAgendaRow key={calendarRowKey(row)} aria-label={`${rowTitle}, ${time}`} time={time} title={rowTitle} where={"record" in row ? undefined : row.place} disabled={!openAgenda} onClick={openAgenda} />;
          })}
        </CalendarList>
      ) : timeline()}
    </>
  );
});

/** A block of one of several days side by side, without its start time. */
function ColumnBlock({ block, first }: { block: CalendarBlock; first: number }) {
  const lanesShown = Math.max(1, block.lanes);
  return <CalendarEventBlock block={block} first={first} aria-label={block.label} showTime={false} style={{ left: `${(block.lane * 100) / lanesShown}%`, width: `calc(${100 / lanesShown}% - 4px)` }} />;
}

/** Each day's heading and its events, from `from` on; `empty` where there are none. */
const Days = memo(function Days({ rows, today, from, open, empty, source }: {
  rows: ReadonlyArray<OnDays>;
  today: number;
  from: number;
  open: (row: CalendarRow) => (() => void) | undefined;
  empty: string;
  source: EventSource | undefined;
}) {
  const fromDay = civilDay(from);
  const days = new Map<number, { row: CalendarRow; position: number }[]>();
  for (const [position, { row, first }] of [...rows].sort((a, b) => a.row.begin - b.row.begin).entries()) {
    const day = Math.max(first, fromDay);
    const bucket = days.get(day);
    if (bucket) bucket.push({ row, position });
    else days.set(day, [{ row, position }]);
  }
  if (days.size === 0) {
    return <p className="flex items-center gap-2 text-sm leading-normal text-muted-foreground"><CalendarIcon aria-hidden className="size-4.5 shrink-0" />{empty}</p>;
  }
  return [...days].map(([day, listed]) => (
    <section key={day} className="[contain-intrinsic-size:auto_10rem] [content-visibility:auto] focus-within:[content-visibility:visible]">
      <CalendarListHeading>{day === today ? `Today · ${longDate.format(dateOf(day))}` : day === today + 1 ? `Tomorrow · ${longDate.format(dateOf(day))}` : longDate.format(dateOf(day))}</CalendarListHeading>
      {listed.map(({ row, position }) => {
        const onOpen = open(row);
        const screen = source && eventControl(source, row, position, onOpen);
        return <CalendarAgendaRow key={calendarRowKey(row)} time={listTime(row)} title={row.title || "Untitled event"}
          where={"record" in row ? undefined : row.place} disabled={!onOpen} onClick={screen?.press ?? onOpen} ref={screen?.bind}
          data-alpha-suite-row="" data-alpha-suite-control={screen?.destination} data-screen-label={screen?.label}
          data-screen-withheld={screen ? undefined : ""} data-screen-value-withheld="" data-screen-fully-visible={screen ? "" : undefined}
          data-screen-press-receipt={screen ? "" : undefined} />;
      })}
    </section>
  ));
});

// spec/app/calendar/writing.md, "An invitee answers Going or Maybe from the invitation; Decline stays the deletion's decline"
/** An invitation waiting over the days: decline it, or answer Going. */
function Invite({ runtime, row, today, onOpen, screen }: CalendarProps & { row: Row; today: number; onOpen?: () => void; screen?: CalendarBlock["screen"] }) {
  const going = useMemo<Editor.Event>(() => ({ type: "respond", id: row.id, revision: row.revision, going: true, offered: goingOffered(row.answer, row.answerable) }), [row.id, row.revision, row.answer, row.answerable]);
  const deleteOne = useMemo<Editor.Event>(() => ({ type: "deleteEvent", id: row.id, revision: row.revision, scope: "ThisOne", repeating: row.recurring }), [row.id, row.revision, row.recurring]);
  const editor = useEditor(runtime, useMemo(() => enabledOf([going, deleteOne]), [going, deleteOne]), shallow);
  const [accepts, deletes] = editor.state;
  const held = useHeld(runtime);
  const organizer = row.people.find((person) => person.organizer);
  // spec/app/calendar/deletions.md, "Delete asks first, over the open event: what goes, from which calendar, when, which occurrences, and that no guest is told": Decline opens the review over the event.
  const decline = { type: "askDelete", id: row.id, reach: "OneEvent", revision: row.revision } as const;
  const declinable = row.cancel === "DeclineInvitation" && row.editable && managedDeleteOffered(row.managed) && held.can(decline) && deletes;
  const onDecline = declinable && onOpen ? () => void held.send(decline).then(() => onOpen?.()) : undefined;
  return (
    <CalendarInvite screen={screen} initials={initials(organizer?.name ?? row.title)} title={row.title || "Untitled event"}
      when={`${dayName(civilDay(row.begin), today)} · ${row.allDay ? "All day" : hourMinute.format(row.begin)}`} onOpen={onOpen}
      onDecline={onDecline} onAccept={accepts ? () => void editor.send(going) : undefined} />
  );
}

// spec/app/calendar/index.md, "The layout menu and the month dialog open over the days, never over an open event, a form or a delete review"; spec/app/calendar/index.md, "Picking a day in the week strip or the month dialog shows that day's timeline"
/** The month dialog: a month's days to pick from, the layouts, and the calendars shown. */
const Month = memo(function Month({ runtime, schedule, restoreFocus, dateButton }: CalendarProps & {
  schedule: ReadonlyArray<OnDays>;
  restoreFocus: () => void;
  dateButton: RefObject<HTMLButtonElement | null>;
}) {
  const view = useView(runtime);
  const [shift, setShift] = useState(0);
  const s = view.state;
  const fromDay = s && drawnCalendar(s);
  const fromMonth = s && String(monthStart(s.anchor, shift));
  const fromOverlay = s?.overlay;
  const layoutChoices = useMemo(() => views.map((choice) => {
    const bind = (element: HTMLButtonElement | null) => {
      if (!element || fromDay === undefined || fromMonth === undefined) return;
      return suiteScreenDestination(element, () => {
        const panel = element.closest("[data-alpha-calendar-month]");
        const root = dateButton.current?.closest("[data-alpha-calendar-root]");
        const before = runtime.runSync(Effect.flatMap(CalendarMachine, (machine) => machine.get()));
        if (!panel || !root || !before.front || !before.wide || before.overlay !== fromOverlay || drawnCalendar(before) !== fromDay
          || root.getAttribute("data-alpha-suite-ready") !== fromDay || panel.getAttribute("data-alpha-suite-ready") !== fromMonth) return undefined;
        const choosing = before.overlay === "MonthDialog" ? View.openLayoutMenu(View.closeOverlay(before)) : before;
        if (!View.canChooseLayout(choosing, choice.layout)) return undefined;
        const expected = View.chooseLayout(choosing, choice.layout).state;
        return (arrived) => arrived === root && root.getAttribute("data-alpha-suite-ready") === drawnCalendar(expected)
          && root.querySelector(`[data-alpha-calendar-layout="${expected.layout}"]`)?.getAttribute("data-alpha-suite-ready") === drawnDay(expected);
      });
    };
    return { ...choice, bind };
  }), [dateButton, fromDay, fromMonth, fromOverlay, runtime]);
  if (!s) return null;
  const first = monthStart(s.anchor, shift);
  const following = monthStart(s.anchor, shift + 1);
  const firstDate = dateOf(first);
  const year = firstDate.getFullYear();
  const firstYear = Math.max(1, year - 50);
  const lastYear = Math.min(9999, year + 50);
  const lead = (firstDate.getDay() + 6) % 7;
  const cells = monthCells(following - first, lead);
  const monthMark = (day: number) => {
    const shownYear = dateOf(day).getFullYear();
    return shownYear >= 1 && shownYear <= 9999 ? String(day) : undefined;
  };
  const anchorDate = dateOf(s.anchor);
  const toMonth = (year: number, month: number) => setShift((year - anchorDate.getFullYear()) * 12 + month - anchorDate.getMonth());
  const canClose = view.can({ type: "closeOverlay" });
  const close = () => void view.send({ type: "closeOverlay" });
  const choose = (layout: View.Layout) => async () => {
    if (s.overlay === "MonthDialog") {
      await view.send({ type: "closeOverlay" });
      await view.send({ type: "openLayoutMenu" });
    }
    await view.send({ type: "chooseLayout", layout });
  };
  const calendars = async () => {
    if (!canClose) return;
    await view.send({ type: "closeOverlay" });
    await view.send({ type: "openCalendars" });
  };
  const { key: calendarsKey, ...calendarsControl } = calendarsOpener(runtime, s, () => dateButton.current, calendars, fromMonth);
  const selected = s.layout === "Columns" ? "Timeline" : s.layout;
  return (
    <CalendarMonthPanel wide={s.wide} month={firstDate.getMonth()} year={year} closeLayer="calendar-day"
      thinMonthStep={{ layer: "calendar-date", current: String(first), previous: monthMark(monthStart(s.anchor, shift - 1)), next: monthMark(following) }}
      months={monthChoices}
      years={Array.from({ length: lastYear - firstYear + 1 }, (_, at) => firstYear + at).map((option) => ({ value: option, label: String(option) }))}
      onMonth={(month) => toMonth(year, month)} onYear={(nextYear) => toMonth(nextYear, firstDate.getMonth())}
      onPrevious={() => setShift(shift - 1)} onNext={() => setShift(shift + 1)} onClose={close} onRestoreFocus={restoreFocus}
      days={Array.from({ length: cells }, (_, at) => first - lead + at).map((day) => {
        const date = dateOf(day);
        return {
          key: day, date: date.getDate(), label: cellLabel.format(date).replace(",", ""), outside: date.getMonth() !== firstDate.getMonth(),
          today: day === s.today, selected: day === s.anchor, busy: busyOn(schedule, day),
          onPick: view.can({ type: "pickDay", day }) ? () => void view.send({ type: "pickDay", day }) : day === s.anchor && canClose ? close : undefined,
        };
      })}>
      {s.wide ? (
        <div role="group" aria-label="Calendar view" className="mt-3 flex flex-wrap gap-2">
          {layoutChoices.map(({ layout, label, bind }) => {
            const chosen = selected === layout;
            const enabled = s.overlay === "LayoutMenu" ? view.can({ type: "chooseLayout", layout }) : canClose;
            const offer = s.front && !chosen && enabled;
            return <CalendarPill key={layout} pressed={chosen} disabled={!chosen && !enabled} ref={offer ? bind : undefined}
              data-alpha-suite-control={offer ? "calendar-day" : undefined} onClick={chosen ? undefined : () => void choose(layout)()}>{label}</CalendarPill>;
          })}
          {s.owner > 0 || allows(s.access) ? <CalendarPill key={calendarsKey} disabled={!canClose} {...calendarsControl}>Calendars</CalendarPill> : null}
        </div>
      ) : null}
    </CalendarMonthPanel>
  );
});

// spec/app/calendar/index.md, "A switch of the Calendars sheet hides or shows one calendar"
/** The Calendars sheet: each calendar with its switch. */
function Calendars({ runtime, dateButton }: CalendarProps & { dateButton: RefObject<HTMLButtonElement | null> }) {
  const view = useView(runtime);
  const assistant = useShell(runtime, assistantOf).state;
  const s = view.state;
  const closeButtonRef = useRef<HTMLButtonElement | null>(null);
  if (!s) return null;
  const visit = s.overlay === "CalendarsSheet" ? calendarsVisit(s) : undefined;
  const destination = (button: HTMLButtonElement) => {
    const sheet = button.closest(`[data-alpha-suite-layer="${calendarsLayer}"][data-state="open"]`);
    const root = dateButton.current?.closest(calendarRoot);
    if (visit === undefined || sheet === null || !root || !sameCalendarsVisit(runtime, root, visit, "CalendarsSheet")) return undefined;
    return (anchor: Element) => anchor === root && !sheet.isConnected && sameCalendarsVisit(runtime, root, visit, "NoOverlay");
  };
  const bind: RefCallback<HTMLButtonElement> = (button) => {
    closeButtonRef.current = button;
    if (!button) return;
    const release = suiteScreenDestination(button, () => destination(button), visit);
    return () => { release(); if (closeButtonRef.current === button) closeButtonRef.current = null; };
  };
  const close = () => {
    const button = closeButtonRef.current;
    const arrived = button === null ? undefined : destination(button);
    const moved = view.send({ type: "closeOverlay" });
    if (button === null) void moved;
    else reportCalendarPress(button, moved, arrived);
  };
  return (
    <Sheet open={s.overlay === "CalendarsSheet"} onOpenChange={(opened) => { if (!opened) close(); }}>
      <SheetContent title="Calendars" closeLabel="Close calendars"
        closeButtonProps={visit === undefined ? undefined : { ref: bind, "data-alpha-suite-control": "calendar-day", "data-screen-press-receipt": "" }}
        withAskAlpha={visit !== undefined && assistant !== undefined && assistant !== "Bar"}
        data-alpha-suite-layer={visit === undefined ? undefined : calendarsLayer}
        data-screen-withheld={visit === undefined ? "" : undefined} onCloseAutoFocus={(event) => {
          event.preventDefault();
          const dates = dateButton.current;
          if (dates === null || dates.ownerDocument.activeElement !== dates.ownerDocument.body) return;
          const trigger = s.wide ? dates : dates.closest(calendarRoot)?.querySelector<HTMLButtonElement>('button[aria-label="Calendars"]') ?? dates;
          trigger.focus({ preventScroll: true });
        }}>
        <div className="contents" data-screen-withheld="">
          <CalendarSwitches runtime={runtime} />
        </div>
      </SheetContent>
    </Sheet>
  );
}

/** Each calendar read, with the switch that hides or shows it: worked out only while the sheet is open. */
function CalendarSwitches({ runtime }: CalendarProps) {
  const view = useView(runtime);
  const shown = useShown(runtime);
  const s = view.state;
  if (!s) return null;
  const googleRows = shown.all("Google");
  const primaryRow = googleRows.find((row) => row.calendar === 0);
  const listed = shown.listedCalendars();
  const googleGroups = new Map<string, Array<{ readonly calendar: number; readonly label: string }>>();
  const seenGoogle = new Set<number>();
  const addGoogleCalendar = (calendar: number, label: string, email: string) => {
    if (calendar === 0 || seenGoogle.has(calendar)) return;
    seenGoogle.add(calendar);
    const groupKey = email.trim() || "Google";
    const group = googleGroups.get(groupKey) ?? [];
    group.push({ calendar, label });
    googleGroups.set(groupKey, group);
  };
  for (const entry of listed) {
    if (entry.provider === "eliza" || entry.grantId === "resident") continue;
    const email = entry.accountEmail?.trim() ?? "";
    const hasIdentity = entry.provider === "google" || (entry.grantId !== undefined && entry.grantId !== "") || email !== "";
    if (!hasIdentity) continue;
    const number = shown.calendarNumberFor("Google", entry.calendarId, entry.grantId, email || undefined, entry.provider);
    if (number !== 0) addGoogleCalendar(number, entry.summary?.trim() || entry.calendarId, email);
  }
  for (const row of googleRows) {
    if (row.calendar === 0) continue;
    addGoogleCalendar(row.calendar, row.calendarSummary?.trim() || shown.listedSummary(row.calendarId) || row.calendarId, row.accountEmail ?? "");
  }
  const hasElizaListed = listed.some((entry) => entry.provider === "eliza" || entry.grantId === "resident");
  const primaryCalendarId = primaryRow?.calendarId ?? listed.find((entry) => entry.provider === "eliza" || entry.grantId === "resident")?.calendarId ?? "";
  const phoneRows = allows(s.access) ? [...new Map(shown.all("Phone").map((row) => [row.calendar, row])).values()] : [];
  return (
    <>
      {primaryRow !== undefined || hasElizaListed ? (
        <ListGroup key={0}>
          <Label className="flex items-center justify-between px-4 py-2">
            {calendarName(shown.listedName(primaryCalendarId))}
            <Switch checked={rowShown(0, s.hidden)} disabled={!view.can({ type: "toggleCalendar", calendar: 0 })}
              onCheckedChange={() => void view.send({ type: "toggleCalendar", calendar: 0 })} />
          </Label>
        </ListGroup>
      ) : null}
      {[...googleGroups.entries()].map(([email, items]) => (
        <ListGroup key={`google:${email}`} heading={email}>
          {items.map((item) => (
            <Label key={item.calendar} className="flex items-center justify-between px-4 py-2">
              {item.label}
              <Switch checked={rowShown(item.calendar, s.hidden)} disabled={!view.can({ type: "toggleCalendar", calendar: item.calendar })}
                onCheckedChange={() => void view.send({ type: "toggleCalendar", calendar: item.calendar })} />
            </Label>
          ))}
        </ListGroup>
      ))}
      {phoneRows.length > 0 ? (
        <ListGroup key="phone" heading="On this phone">
          {phoneRows.map((row) => (
            <Label key={row.calendar} className="flex items-center justify-between px-4 py-2">
              {phoneRows.length === 1 && /^\d+$/.test(row.calendarId) ? "Phone calendar" : `Phone calendar ${row.calendarId}`}
              <Switch checked={rowShown(row.calendar, s.hidden)} disabled={!view.can({ type: "toggleCalendar", calendar: row.calendar })}
                onCheckedChange={() => void view.send({ type: "toggleCalendar", calendar: row.calendar })} />
            </Label>
          ))}
        </ListGroup>
      ) : null}
    </>
  );
}

// spec/app/calendar/index.md, "Story: Let Calendar read my phone's calendar"
function Access({ runtime }: CalendarProps) {
  const view = useView(runtime);
  const shown = useShown(runtime);
  if (!view.state || !shown.present()) return null;
  if (view.can({ type: "openSettings" })) {
    return (
      <CalendarNotice tone="caution" actions={<CalendarNoticeAction aria-label="Open Calendar settings" onClick={() => void view.send({ type: "openSettings" })}><Settings aria-hidden />Settings</CalendarNoticeAction>}>
        Calendar access needed
      </CalendarNotice>
    );
  }
  return null;
}

// spec/app/calendar/index.md, "Story: Look at an event"; spec/app/calendar/editor.md, "Story: Delete an event, or answer an invitation"; spec/app/calendar/deletions.md, "Delete asks first, over the open event: what goes, from which calendar, when, which occurrences, and that no guest is told"; spec/app/calendar/writing.md, "Guests, alerts and video rooms go to Android Calendar; zones, all-day and repeats use the direct save for a new event"
/** An open event over the days: its time, day and calendar, video call, place, people and notes, and what can be done with it. */
function EventPage({ runtime, row, today, inert }: CalendarProps & { row: Row; today: number; inert?: boolean }) {
  const view = useView(runtime);
  const asks = useMemo(() => eventAsks(row), [row]);
  const editor = useEditor(runtime, useMemo(() => {
    const permitted = enabledOf(asks.all);
    return (state: Editor.Editor | undefined) => [state?.owner, ...permitted(state)] as const;
  }, [asks]), shallow);
  const uncertain = useEditor(runtime, useMemo(() => latchedOn(row.id), [row.id])).state;
  const held = useHeld(runtime);
  const shown = useShown(runtime);
  const s = view.state;
  if (!s || uncertain === undefined || !held.state) return null;
  const closing = { type: "closeEvent" } as const;
  const close = () => void view.send(closing);
  const { edit, going, maybe } = asks;
  const [editorOwner, ...allowedActions] = editor.state;
  const allowed = (event: Editor.Event) => allowedActions[asks.all.indexOf(event)] === true;
  const deletable = row.editable && managedDeleteOffered(row.managed) && row.cancel !== "NoCancellation";
  const remove = (reach: Reach) => {
    const asked = { type: "askDelete", id: row.id, reach, revision: row.revision } as const;
    return deletable && held.can(asked) && allowed(asks.deletes[reach]) ? () => void held.send(asked) : undefined;
  };
  const one = remove("OneEvent");
  const following = row.recurring && row.source === "Google" ? remove("FromThisOn") : undefined;
  const series = row.recurring ? remove("WholeSeries") : undefined;
  const decline = row.cancel === "DeclineInvitation" ? one : undefined;
  const androidView = { type: "openInAndroidCalendar" } as const;
  const editingInAndroid = row.source === "Phone" && deviceRoute(true, false, false, false, row.allDay, false, row.recurring) !== "DirectSave";
  const editing = row.editable && !editingInAndroid && allowed(edit);
  const thinDetail = !inert && view.can(closing);
  const thinEdit = thinDetail && s.detail === "Showing" && editing && !row.recurring && editorOwner === s.owner;
  const deletes: ReadonlyArray<{ label: string; act: (() => void) | undefined }> = row.cancel === "DeclineInvitation" ? [] : [
    { label: row.recurring ? "Delete this one" : "Delete", act: one },
    { label: "Delete this and following", act: following },
    { label: "Delete the series", act: series },
  ];
  const menu = editing || deletes.some(({ act }) => act !== undefined);
  const organizer = row.people.find((person) => person.organizer);
  const invited = row.answer !== "NotInvited";
  const notices: ReactNode[] = [
    !row.editable ? "Read-only calendar" : null,
  ].filter((text) => text !== null).map((text) => <div key={text} className="mt-3 text-sm leading-plain text-muted-foreground">{text}</div>);
  return (
    <CalendarEventPage className={launcherTop} inert={inert} title={row.title || "Untitled event"} onBack={close}
      data-alpha-suite-layer={thinDetail ? calendarEventLayer : undefined}
      data-alpha-suite-ready={thinDetail ? openedEventVisit(s, row) : undefined}
      privateScreenDetails
      backLayer={thinDetail ? "calendar-day" : undefined} when={interval(row)} day={dayName(civilDay(row.begin), today)}
      source={row.source === "Phone" ? "Phone calendar" : calendarName(shown.calendarLabel(row.calendarId, row.grantId, row.accountEmail, row.calendarSummary))} repeat={row.repeat} dot={stripe(row)} notes={row.notes}
      actions={s.front && menu ? (
        <CalendarEventMenu thinLayer={thinEdit ? "calendar-event-actions" : undefined} items={[
          ...(editing ? [{ label: "Edit", name: "Edit event", thinDestination: thinEdit ? "calendar-edit-event" : undefined, onSelect: () => void runtime.runPromise(startForm(edit, civilDay(row.begin), row)) }] : []),
          ...deletes.flatMap(({ label, act }) => (act ? [{ label, onSelect: act }] : [])),
        ]} />
      ) : null}>
      <SourceNote runtime={runtime} account={s.owner} selection={row.id}
        target={row.source === "Phone" ? "PhoneEvent" : "AgentEvent"}
        record={row.source === "Phone" ? row.creationId : eventKey(row.calendarId, row.key)} />
      {s.detail === "Rereading" ? <div className="mt-3"><Spinner size="sm" /></div> : null}
      {uncertain ? <div role="status" className="mt-3 flex items-center gap-2 rounded-sm bg-secondary p-3 text-meta"><span aria-hidden className="size-2 rounded-full bg-warn" /><span className="flex-1">Unconfirmed</span></div> : null}
      {notices}
      {view.can({ type: "openInGoogle" }) ? <CalendarEventAction aria-label="Open in Google Calendar" onClick={() => void view.send({ type: "openInGoogle" })}><CalendarIcon aria-hidden />Open in Google Calendar</CalendarEventAction> : null}
      {!isIOS() && view.can(androidView) ? <CalendarEventAction aria-label="Open in Android Calendar" onClick={() => void view.send(androidView)}><CalendarIcon aria-hidden />Open in Android Calendar</CalendarEventAction> : null}
      {invited && (row.answerable || decline) ? (
        <CalendarAnswers initials={initials(organizer?.name ?? "")}>
          <CalendarAnswer chosen={row.answer === "AnsweredGoing" ? "going" : undefined} disabled={!allowed(going)} onClick={() => void editor.send(going)}>Going</CalendarAnswer>
          <CalendarAnswer chosen={row.answer === "AnsweredMaybe" ? "going" : undefined} disabled={!allowed(maybe)} onClick={() => void editor.send(maybe)}>Maybe</CalendarAnswer>
          <CalendarAnswer chosen={row.answer === "AnsweredDeclined" ? "declined" : undefined} disabled={!decline} onClick={decline}>No</CalendarAnswer>
        </CalendarAnswers>
      ) : null}
      <CalendarEventRows>
        {row.video ? (
          <CalendarEventRow icon={<Video />} text={row.video.replace(/^https:\/\//, "")}
            trailing={view.can({ type: "joinVideo" }) ? <CalendarJoin aria-label="Join video call" onClick={() => void view.send({ type: "joinVideo" })}>Join</CalendarJoin> : null} />
        ) : null}
        {row.place ? <CalendarEventRow icon={<MapPin />} text={row.place} openLabel={`Open ${row.place} in Maps`} onOpen={view.can({ type: "openPlace" }) ? () => void view.send({ type: "openPlace" }) : undefined} /> : null}
      </CalendarEventRows>
      {row.people.length > 0 ? (
        <div className="mt-3 flex flex-col">
          {(() => {
            const counts = new Map<string, number>();
            return row.people.map((person) => {
              const base = `${person.email || person.name}-${person.organizer}-${person.status}`;
              const seenCount = (counts.get(base) ?? 0) + 1;
              counts.set(base, seenCount);
              const key = seenCount === 1 ? base : `${base}#${seenCount}`;
              return <CalendarPerson key={key} initials={initials(person.name)} name={person.name} status={words[replyWord(person.organizer, person.status)]} />;
            });
          })()}
        </div>
      ) : null}
    </CalendarEventPage>
  );
}

const reaches: Readonly<Record<Reach, string>> = { OneEvent: "This event only", FromThisOn: "This and following events", WholeSeries: "Every event in the series" };

// spec/app/calendar/deletions.md, "Delete asks first, over the open event: what goes, from which calendar, when, which occurrences, and that no guest is told"; spec/app/calendar/deletions.md, "Confirming the review holds the deletion; a deletion still waiting is sent first, so the only Undo shown is the newest"
/** The review a deletion or a decline waits on: one event with no guests asks Yes or No, anything more names what goes, from where, when and which occurrences. */
function DeleteReview({ runtime }: CalendarProps) {
  const held = useHeld(runtime);
  const view = useView(runtime);
  const shown = useShown(runtime);
  const d = held.state;
  const row = d && d.asked !== 0 ? shown.find(d.asked) ?? shown.lastSeen(d.asked) : undefined;
  if (!d || !row) return null;
  const confirm = { type: "confirm", now: untimed } as const;
  const decline = row.cancel === "DeclineInvitation";
  const brief = shortReview(d.askedReach, row.people.length);
  const yes = () => { if (held.can(confirm)) void runtime.runPromise(confirmDelete(confirm)).then(() => view.send({ type: "closeEvent" })); };
  const no = () => { if (held.can({ type: "keepEvent" })) void held.send({ type: "keepEvent" }); };
  return (
    <ConfirmDialog screen={decline ? "reviewed" : "asks"} open title={decline ? "Decline invitation?" : "Delete event?"} destructive confirmLabel={brief ? "Yes" : decline ? "Decline" : "Delete"}
      cancelLabel={brief ? "No" : "Keep it"} onConfirm={yes} onCancel={no}>
      {(brief ? [row.title || "Untitled event", "Undo available for 10 seconds"] : [
        row.title || "Untitled event",
        row.source === "Google" ? "Your agent's calendar" : "This phone's calendar",
        interval(row),
        ...(row.recurring ? [reaches[d.askedReach]] : []),
        "No guest notification will be sent.",
      ]).map((line) => <span key={line} className="block">{line}</span>)}
    </ConfirmDialog>
  );
}

// spec/app/calendar/deletions.md, "A restart pauses a deletion still in its window; the owner sends it or keeps the event"
/** Inline recovery banner for a deletion paused across an app restart, and progress while sending; active Undo toasts flow through `notices/toasts.vibe`. */
function PausedDeletion({ runtime }: CalendarProps) {
  const held = useTimed(runtime, useHeld);
  const shown = useShown(runtime);
  const d = held.state;
  if (!d) return null;
  if (d.waiting === 0 || !d.paused) {
    if (d.sending !== 0) return <CalendarNotice>{shown.lastSeen(d.sending)?.cancel === "DeclineInvitation" ? "Declining…" : "Deleting…"}</CalendarNotice>;
    return null;
  }
  const title = shown.lastSeen(d.waiting)?.title || "the event";
  const undo: DeletionEvent | undefined = held.can({ type: "undo", now: untimed }) ? { type: "undo", now: untimed } : held.can({ type: "undoShown" }) ? { type: "undoShown" } : undefined;
  return (
    <CalendarNotice tone="caution" actions={<>
      {undo ? <CalendarNoticeAction onClick={() => void held.send(undo)}>Keep it</CalendarNoticeAction> : null}
      {held.can({ type: "sendPaused" }) ? <CalendarNoticeAction onClick={() => void held.send({ type: "sendPaused" })}>Delete</CalendarNoticeAction> : null}
    </>}>
      {`Alpha restarted before deleting ${title}.`}
    </CalendarNotice>
  );
}

// spec/app/calendar/index.md, "Search and the Calendars sheet open over the days, never over an open event"
/** Search over the days: a field under the header, and the events read whose title, place or notes hold every word typed. */
function Searching({ runtime, rows, from, until, disconnected }: CalendarProps & {
  rows: ReadonlyArray<OnDays>;
  from: number;
  until: number;
  disconnected: boolean;
}) {
  const { state: s, send } = useView(runtime);
  const [search, setSearch] = useState({ query: "" });
  const asked = useDeferredValue(search);
  const source = useEventSource(runtime, s, asked === search ? asked : undefined);
  const typed = useMemo(() => searchWords(asked.query), [asked]);
  const texts = useMemo(() => rows.filter(({ row }) => row.end > from && row.begin < until)
    .map((one) => ({ one, text: "record" in one.row ? `${one.row.title} ${one.row.record.notes}`.toLocaleLowerCase() : searchText(one.row) })), [rows, from, until]);
  const found = useMemo(() => texts.filter(({ text }) => typed.every((word) => text.includes(word))).map(({ one }) => one), [texts, typed]);
  const open = useMemo(() => (s === undefined ? undefined : openers(s, send, runtime).openRow), [s, send, runtime]);
  if (s === undefined || open === undefined) return null;
  return (
    <>
      <CalendarSearchBar aria-label="Search events" data-alpha-suite-control="" data-screen-value-withheld="" closeLayer="calendar-day"
        placeholder="Search events" autoFocus value={search.query} onChange={(event) => setSearch({ query: event.target.value })}
        onClose={() => void send({ type: "closeOverlay" })} />
      <CalendarList aria-label="Search results" data-alpha-calendar-phone-read={source?.visit} data-screen-scrollport=""
        className={dockClearance} range={`Searching ${monthDayYear.format(from)} – ${monthDayYear.format(until - 1)}`}>
        <Days rows={found} today={s.today} from={from} open={open} source={source} empty={disconnected ? "Not connected" : typed.length > 0 ? "No matching events" : "No events"} />
      </CalendarList>
    </>
  );
}

// spec/app/calendar/editor.md, "The owner restores the draft offered, read against the event as it now is, or discards it"
function resumeOrigin(view: View.Calendar) {
  return view.front && !view.covered && View.uncovered(view) && view.open === 0 && view.reminder === 0
    && (view.overlay === "NoOverlay" || view.overlay === "Search") ? JSON.stringify([drawnCalendar(view), view.overlay]) : undefined;
}

function ResumeEvent({ runtime, view, draft }: CalendarProps & { view: View.Calendar; draft: NonNullable<ReturnType<typeof draftsShown>> }) {
  const standalone = useStandaloneAppSurface();
  const { owner, draftId, revision, ready } = draft;
  const origin = resumeOrigin(view);
  const visit = useMemo(() => {
    if (ready === undefined || origin === undefined) return undefined;
    const fields = Option.getOrUndefined(runtime.runSync(readKept(owner)));
    return fields !== undefined && (fields.draftId ?? 0) === draftId && fields.calendar !== "Reminders" ? { fields, ready, origin } : undefined;
  }, [runtime, owner, draftId, ready, origin]);
  const capture = (button: HTMLButtonElement) => {
    const root = button.closest(calendarRoot);
    if (!root || !visit) return undefined;
    const readView = () => runtime.runSync(Effect.flatMap(CalendarMachine, (machine) => machine.get()));
    const readEditor = () => runtime.runSync(Effect.flatMap(EditorMachine, (machine) => machine.get()));
    const retained = () => JSON.stringify(Option.getOrUndefined(runtime.runSync(readKept(owner)))) === JSON.stringify(visit.fields);
    const day = drawnCalendar(view);
    const current = (e: Editor.Editor) => resumableEvent(e) === visit.ready && resumeOrigin(readView()) === visit.origin
      && root.getAttribute("data-alpha-suite-ready") === day && root.contains(button)
      && screenControlVisit(button) === visit && !isScreenTargetProtected(button) && screenFullyVisible(button) && retained();
    const before = readEditor();
    if (!current(before)) return undefined;
    const expected = editorReady(Editor.restore(before, revision));
    let accepted = false;
    return {
      async press() {
        accepted = await runtime.runPromise(resumeDraft(owner, draftId, revision, current));
        return accepted;
      },
      arrived: (form: Element) => {
        const calendar = readView();
        const after = readEditor();
        const title = form.querySelector<HTMLInputElement>("input[aria-label='Title']");
        return accepted && root.contains(form) && !button.isConnected && calendar.front && !calendar.covered && !calendar.review
          && drawnCalendar(calendar) === day && root.getAttribute("data-alpha-suite-ready") === day
          && calendar.form === "NewFormShown" && calendar.overlay === "NoOverlay"
          && runtime.runSync(OwnerReady).confirmed.get() === owner && after.shown && after.banner === "NoBanner" && after.kept
          && editorReady(after) === expected && form.getAttribute("data-alpha-suite-ready") === expected
          && title !== null && screenFullyVisible(title) && title.value === visit.fields.title && retained();
      },
    };
  };
  const pendingRef = useRef<ReturnType<typeof capture>>(undefined);
  const bind = (button: HTMLButtonElement | null) => {
    if (!button || draft.form !== "NewEvent") return;
    const release = bindScreenControlVisit(button, visit ?? false);
    if (!standalone || !visit) return release;
    const unbind = suiteScreenDestination(button, () => {
      pendingRef.current = capture(button);
      return pendingRef.current?.arrived;
    }, visit, "read");
    return () => { unbind(); release(); };
  };
  const press = ({ currentTarget: button }: ReactMouseEvent<HTMLButtonElement>) => {
    const requested = pendingRef.current;
    pendingRef.current = undefined;
    if (requested) { void requested.press(); return; }
    if (claimScreenPress(button, async () => {
      const active = capture(button);
      if (!active || !await active.press()) return false;
      return { destination: "same-view", confirmed: () => {
        const form = seeScreen(button.ownerDocument)?.root?.querySelector(`[data-alpha-suite-layer="${newEventLayer}"]`);
        return !!form && active.arrived(form);
      } };
    })) return;
    void runtime.runPromise(resumeDraft(owner, draftId, revision));
  };
  return <CalendarNoticeAction aria-label="Resume event draft" ref={bind} data-alpha-suite-control={standalone && visit ? newEventLayer : undefined}
    data-screen-press-receipt={!standalone && visit ? "" : undefined} onClick={press}><Pencil aria-hidden className="size-3.5" />Resume</CalendarNoticeAction>;
}

// spec/app/calendar/editor.md, "Story: Keep my draft through a restart"; spec/app/calendar/editor.md, "A slot the phone cannot read is kept and explained; only a development build resets it, and only as it was when the owner confirmed"
function Drafts({ runtime, view }: CalendarProps & { view: View.Calendar }) {
  const { state: d, send } = useEditor(runtime, draftsShown, shallow);
  if (d?.unreadable) {
    return (
      <CalendarNotice tone="caution" actions={d.reset ? <CalendarNoticeAction onClick={() => void send(slotReset())}>Reset draft</CalendarNoticeAction> : null}>
        Saved draft unreadable
      </CalendarNotice>
    );
  }
  if (!d || d.banner !== "Available") return null;
  return (
    <div role="status" className="mx-4 mb-2 flex shrink-0 items-center">
      <div className="inline-flex max-w-full flex-wrap items-center gap-0.5 rounded-full bg-secondary px-1.5 text-meta leading-plain">
        {d.restore ? <ResumeEvent runtime={runtime} view={view} draft={d} /> : null}
        {d.askDiscard ? <CalendarNoticeAction aria-label="Discard event draft" onClick={() => void send({ type: "askDiscard" })}><X aria-hidden /></CalendarNoticeAction> : null}
        {d.discard ? <CalendarNoticeAction onClick={() => void send({ type: "discard" })}>Discard it</CalendarNoticeAction> : null}
        {d.callOff ? <CalendarNoticeAction onClick={() => void send({ type: "callOff" })}>Keep it</CalendarNoticeAction> : null}
      </div>
    </div>
  );
}

/** Banners over the event form for storage failures, draft clashes, event conflicts, and doubtful creations. */
function FormBanners({ e, editor, onKeep, onReload, onTakeSaved, wallError, reminder }: {
  onKeep: (choice: "retryKeeping" | "keepMyDraft") => void;
  e: Editor.Editor; editor: ReturnType<typeof useEditor>; onReload: () => void; onTakeSaved: () => void; wallError: string; reminder: boolean;
}) {
  return (
    <>
      {wallError ? <CalendarNotice tone="caution" className="mx-6">{wallError}</CalendarNotice> : null}
      {e.banner === "Failed" ? (
        <CalendarNotice tone="caution" className="mx-6" actions={editor.can({ type: "retryKeeping" }) ? <CalendarNoticeAction onClick={() => onKeep("retryKeeping")}><Undo2 aria-hidden />Retry</CalendarNoticeAction> : null}>
          Not saved on this phone
        </CalendarNotice>
      ) : null}
      {e.banner === "Conflict" ? (
        <CalendarNotice className="mx-6" actions={<>
          {editor.can({ type: "keepMyDraft" }) ? <CalendarNoticeAction onClick={() => onKeep("keepMyDraft")}>Keep mine</CalendarNoticeAction> : null}
          {editor.can({ type: "askReplace" }) ? <CalendarNoticeAction onClick={() => void editor.send({ type: "askReplace" })}>Use the other</CalendarNoticeAction> : null}
          {editor.can({ type: "takeOtherDraft" }) ? <CalendarNoticeAction onClick={onReload}>Replace mine</CalendarNoticeAction> : null}
          {editor.can({ type: "callOff" }) ? <CalendarNoticeAction onClick={() => void editor.send({ type: "callOff" })}>Cancel</CalendarNoticeAction> : null}
        </>}>Draft changed elsewhere</CalendarNotice>
      ) : null}
      {Editor.canKeepMyChanges(e) ? (
        <CalendarNotice tone="caution" className="mx-6" actions={<>
          {editor.can({ type: "keepMyChanges" }) ? <CalendarNoticeAction onClick={() => void editor.send({ type: "keepMyChanges" })}>Keep my changes</CalendarNoticeAction> : null}
          {editor.can({ type: "takeSavedChanges" }) ? <CalendarNoticeAction onClick={onTakeSaved}>Use the saved event</CalendarNoticeAction> : null}
        </>}>Event changed</CalendarNotice>
      ) : null}
      {!reminder && e.form === "NewEvent" && e.receipts.status === "Failed" ? (
        <CalendarNotice tone="caution" className="mx-6" actions={editor.can({ type: "checkReceipts" }) ? <CalendarNoticeAction onClick={() => void editor.send({ type: "checkReceipts" })}><Undo2 aria-hidden />Check</CalendarNoticeAction> : null}>
          Couldn't verify existing events
        </CalendarNotice>
      ) : null}
      {!reminder && e.unknownCreate && e.form === "NewEvent" ? (
        <CalendarNotice tone="caution" className="mx-6" actions={<>
          {editor.can({ type: "checkReceipts" }) ? <CalendarNoticeAction aria-label="Check if events were saved" onClick={() => void editor.send({ type: "checkReceipts" })}><Undo2 aria-hidden />Check</CalendarNoticeAction> : null}
          {editor.can({ type: "createSeparately" }) ? <CalendarNoticeAction aria-label="Create a separate event" onClick={() => void editor.send({ type: "createSeparately" })}>Create new</CalendarNoticeAction> : null}
          {editor.can({ type: "letDoubtGo" }) ? <CalendarNoticeAction onClick={() => void editor.send({ type: "letDoubtGo" })}>Stop checking</CalendarNoticeAction> : null}
        </>}>Last event unconfirmed</CalendarNotice>
      ) : null}
    </>
  );
}

/** Warning text when a chosen local time does not exist or happens twice on a clock change. */
function wallMessage(kind: string): string {
  if (kind === "WallMissing") return "Invalid time (DST)";
  if (kind === "WallTwice") return "Ambiguous time (DST)";
  return "";
}

type LocalDraftChoice = { readonly select: () => void; readonly ref?: RefCallback<HTMLButtonElement> };
type DraftChoiceTarget = { readonly field: "calendar" } | { readonly field: "alert"; readonly minutes: Fields["alert"] };

interface FormOptionsProps {
  readonly fields: Fields;
  readonly e: Editor.Editor;
  readonly editor: ReturnType<typeof useEditor>;
  readonly reminder: boolean;
  readonly canEdit: boolean;
  readonly plain: Editor.Event;
  readonly choosesCalendar: boolean;
  readonly choosesRepeat: boolean;
  readonly choosesAlert: boolean;
  readonly offeredRepeats: typeof repeats;
  readonly offeredAlerts: typeof alerts;
  readonly repeatDraft?: RepeatDraft;
  readonly phoneChoice: LocalDraftChoice;
  readonly alertChoice: (minutes: Fields["alert"]) => LocalDraftChoice;
  readonly destinations: ReadonlyArray<{ readonly name: string; readonly value: NonNullable<Fields["calendar"]> }>;
  readonly destination: NonNullable<Fields["calendar"]>;
  readonly change: (next: Fields, edit: Editor.Event) => void;
  readonly withExtras: (next: Fields, fallback?: Editor.Event) => void;
  readonly picked: (next: Fields, fallback?: Editor.Event) => void;
}

function FormOptionsCard({
  fields, e, editor, reminder, canEdit, plain, choosesCalendar, choosesRepeat, choosesAlert, offeredRepeats, offeredAlerts,
  repeatDraft, phoneChoice, alertChoice, destinations, destination, change, withExtras, picked,
}: FormOptionsProps) {
  const reminderRepeat = fields.reminderRepeat ?? "none";
  const reminderAlert = fields.reminderAlert === undefined ? 0 : fields.reminderAlert;
  return (
    <CalendarFormCard className="gap-1 py-2 pr-3 pl-4">
      {choosesCalendar ? (
        <CalendarFormRow icon={<CalendarIcon />}>
          <div data-calendar-destinations="" className="flex min-w-0 flex-[1_1_0] flex-wrap gap-2">
            {destinations.map(({ name, value }) => (
              <CalendarChip key={value} label={name} chosen={destination === value} dot={value === "Phone" ? "foreground" : "primary"} disabled={!canEdit}
                data-calendar-destination={value} data-alpha-suite-control={value === "Phone" && phoneChoice.ref ? newEventLayer : undefined}
                ref={value === "Phone" ? phoneChoice.ref : undefined}
                onClick={() => {
                  if (reminder && value === "Reminders") return;
                  if (value === "Phone") return phoneChoice.select();
                  if (value !== "Agent") return withExtras({ ...fields, calendar: value });
                  const { alert: _alert, ...rest } = fields;
                  const nextFields: Fields = { ...rest, calendar: value, repeat: "NoRepeat", video: false };
                  const fallback: Editor.Event = e.repeats && editor.can({ type: "setRepeats", repeats: false })
                    ? { type: "setRepeats", repeats: false } : plain;
                  withExtras(nextFields, fallback);
                }} />
            ))}
          </div>
        </CalendarFormRow>
      ) : null}
      {choosesRepeat ? (
        <CalendarFormRow icon={<Repeat />}>
          <div role="group" aria-label="Repeat" className="flex min-w-0 flex-[1_1_0] flex-wrap gap-1.5">
            {reminder ? reminderRepeats.map(({ repeat, label }) => (
              <CalendarChip key={repeat} label={label} chosen={reminderRepeat === repeat} disabled={!canEdit}
                onClick={reminderRepeat === repeat ? undefined : () => change({ ...fields, reminderRepeat: repeat }, plain)} />
            )) : offeredRepeats.map(({ repeat, label }) => {
              const repeating = repeat !== "NoRepeat";
              const chosen = (fields.repeat ?? "NoRepeat") === repeat;
              const edit: Editor.Event = editor.can({ type: "setRepeats", repeats: repeating }) ? { type: "setRepeats", repeats: repeating } : plain;
              const thin = repeatDraft !== undefined && !chosen;
              return <CalendarChip key={repeat} label={destination === "Agent" && !repeating ? "No repeat" : label} chosen={chosen}
                data-calendar-repeat={repeatDraft === undefined ? undefined : repeat} data-alpha-suite-control={thin ? newEventLayer : undefined}
                ref={thin ? (button) => bindRepeat(button, repeatDraft, repeat, edit) : undefined} disabled={!canEdit}
                onClick={() => (repeating ? picked : withExtras)({ ...fields, repeat }, edit)} />;
            })}
          </div>
        </CalendarFormRow>
      ) : null}
      {choosesAlert ? (
        <CalendarFormRow icon={<Bell />}>
          <div role="group" aria-label="Alert" className="flex min-w-0 flex-[1_1_0] flex-wrap gap-1.5">
            {offeredAlerts.map(({ minutes, label }) => {
              const choice = alertChoice(minutes);
              return <CalendarChip key={label} label={label} chosen={minutes === fields.alert}
                data-alpha-suite-control={choice.ref ? newEventLayer : undefined} ref={choice.ref}
                disabled={!canEdit} onClick={choice.select} />;
            })}
          </div>
        </CalendarFormRow>
      ) : null}
      {reminder ? <CalendarFormRow icon={<Bell />}>
        <div className="flex min-w-0 flex-[1_1_0] flex-wrap gap-1.5">
          {reminderAlerts.map(({ minutes, label }) => <CalendarChip key={label} label={label} disabled={!canEdit}
            chosen={reminderAlert === minutes}
            onClick={reminderAlert === minutes ? undefined : () => change({ ...fields, reminderAlert: minutes }, plain)} />)}
        </div>
      </CalendarFormRow> : null}
    </CalendarFormCard>
  );
}

interface FormPeopleProps {
  readonly people: ReadonlyArray<string>;
  readonly picking: string | undefined;
  readonly canEdit: boolean;
  readonly typedEmail: string;
  readonly addable: boolean;
  readonly thin?: CalendarPickerFieldProps["thinDone"];
  readonly setPicking: (next: string | undefined) => void;
  readonly setPeople: (list: ReadonlyArray<string>) => void;
  readonly addTyped: () => void;
}

const peopleLayer = "calendar-event-people";

function FormPeopleCard({ people, picking, canEdit, typedEmail, addable, thin, setPicking, setPeople, addTyped }: FormPeopleProps) {
  return (
    <CalendarFormCard className="gap-1 py-2.5 pr-3 pl-4">
      <div className="flex min-h-9 flex-wrap items-center gap-3.5">
        <UserRound aria-hidden className="size-5.5 shrink-0 text-muted-foreground" />
        {people.map((person) => (
          <button key={person} type="button" aria-label={`Remove ${person}`} data-screen-withheld="" disabled={!canEdit} onClick={() => setPeople(people.filter((one) => one !== person))}
            className={cn(insetFocus, "flex min-h-13 max-w-full min-w-0 items-center gap-1.5 rounded-action bg-background py-0 pr-2.5 pl-1 text-sm font-semibold wrap-anywhere disabled:opacity-50")}>
            <span aria-hidden className="flex size-7 items-center justify-center rounded-full bg-accent text-2xs font-bold whitespace-nowrap">{initials(person)}</span>
            {person}
            <X aria-hidden className="size-3.5 text-muted-foreground" />
          </button>
        ))}
        {picking === undefined ? (
          <button type="button" aria-label="Add people" data-alpha-suite-control={thin ? peopleLayer : undefined} data-alpha-suite-ready={thin?.ready}
            disabled={!canEdit} onClick={() => setPicking("")}
            className={cn(insetFocus, "flex h-13 items-center gap-0.5 rounded-action bg-background px-2.5 disabled:opacity-50")}>
            <Plus aria-hidden className="size-4" /><UserRound aria-hidden className="size-4" />
          </button>
        ) : null}
      </div>
      {picking === undefined ? null : (
        <CalendarPickerField aria-label="Name or email" placeholder="Name or email" autoFocus value={picking} disabled={!canEdit}
          data-alpha-suite-control={thin ? "" : undefined} data-screen-value-withheld="" thinDone={thin}
          onChange={(input) => setPicking(input.target.value)}
          onKeyDown={(key) => { if (key.key === "Enter" && addable) { key.preventDefault(); addTyped(); } if (key.key === "Escape") setPicking(undefined); }}
          doneLabel="Done adding people" onDone={() => setPicking(undefined)} />
      )}
      {picking !== undefined && addable ? <button type="button" data-screen-withheld="" disabled={!canEdit} onClick={addTyped} className={cn(insetFocus, "min-h-13 px-1 py-2.5 text-left wrap-anywhere disabled:opacity-50")}>{`Add ${typedEmail}`}</button> : null}
      {picking !== undefined && typedEmail !== "" && !addable ? <div className="pt-3 pr-0 pb-1 pl-0.5 text-sm text-muted-foreground">No match</div> : null}
    </CalendarFormCard>
  );
}

/** Preserve whole calendar days for all-day events and elapsed time for timed events. */
function moveToDay(begin: number, end: number, wholeDays: boolean) {
  const startDay = civilDay(begin);
  const spanDays = wholeDays ? Math.max(0, civilDay(Math.max(begin, end - 1)) - startDay) + 1 : 0;
  return (target: number) => {
    const moved = wholeDays ? undefined : shiftDays(begin, target - startDay);
    const nextBegin = moved?.ms ?? dayStart(target);
    const nextEnd = wholeDays ? dayStart(target + spanDays) : nextBegin + (end - begin);
    const error = moved === undefined ? "" : civilDay(moved.ms) !== target ? wallMessage("WallMissing") : wallMessage(moved.kind);
    return { nextBegin, nextEnd, error, valid: moved !== undefined && wallTimeSavable(moved.kind) && error === "" };
  };
}

/** The days the form offers to start on, today and three weeks around the event's own day, each with the start and end the event would move to there. */
function dayChips(startDay: number, move: ReturnType<typeof moveToDay>, today: number) {
  const off = startDay - today;
  const firstChip = off === 0 ? 1 : off > 0 ? Math.max(1, off - 3) : off - 3;
  return [0, ...Array.from({ length: 21 }, (_, at) => firstChip + at).filter((at) => at !== 0)].map((at) => {
    const target = today + at;
    const date = dateOf(target);
    const { nextBegin, nextEnd, valid } = move(target);
    return { key: target, top: at === 0 ? "Today" : shortDay.format(date), date: date.getDate(), label: dayName(target, today), chosen: target === startDay, nextBegin, nextEnd, valid };
  });
}

const toDay = (value: string) => (/^\d{4}-\d{2}-\d{2}$/.test(value) ? civilDay(new Date(`${value}T12:00`).getTime()) : NaN);

const newEventLayer = "calendar-new-event";
const editEventLayer = "calendar-edit-event";
const editorReady = (state: Editor.Editor) => JSON.stringify([state.owner, state.draftId, state.form, state.target, state.revision, state.draft.edits, state.draft.base]);

type RepeatChoice = NonNullable<Fields["repeat"]>;
type RepeatDraft = {
  readonly runtime: CalendarProps["runtime"];
  readonly day: number;
  readonly ready: string;
  readonly chosen: RepeatChoice;
  readonly calendar: Fields["calendar"];
};

function bindRepeat(button: HTMLButtonElement | null, { runtime, day, ready, chosen, calendar }: RepeatDraft, repeat: RepeatChoice, edit: Editor.Event) {
  if (button === null) return undefined;
  const readEditor = () => runtime.runSync(Effect.flatMap(EditorMachine, (machine) => machine.get()));
  return suiteScreenDestination(button, () => {
    const form = button.closest(`[data-alpha-suite-layer='${newEventLayer}']`);
    const group = button.closest("[role='group'][aria-label='Repeat']");
    const before = readEditor();
    const shown = (value: RepeatChoice) => group?.querySelector("button[aria-pressed='true']")?.getAttribute("data-calendar-repeat") === value;
    const keptChoice = (value: RepeatChoice, destination: Fields["calendar"]) => {
      const saved = runtime.runSync(kept(day, before.owner));
      return saved.calendar === destination && (saved.repeat ?? "NoRepeat") === value;
    };
    if (!form || !group || !form.contains(group) || form.getAttribute("data-alpha-suite-ready") !== ready || !shown(chosen)
      || editorReady(before) !== ready || before.day !== day || before.extras || before.unreadable || before.banner !== "NoBanner"
      || !Editor.enabled(before, edit) || !keptChoice(chosen, calendar)) return undefined;
    const expected = editorReady(Editor.step(before, edit).state);
    return (arrived) => {
      if (arrived !== form || !form.contains(button) || button.getAttribute("aria-pressed") !== "true"
        || form.getAttribute("data-alpha-suite-ready") !== expected || !shown(repeat)) return false;
      const after = readEditor();
      return editorReady(after) === expected && after.day === day && after.kept && after.repeats === (repeat !== "NoRepeat")
        && keptChoice(repeat, repeat === "NoRepeat" ? calendar : "Phone");
    };
  }, JSON.stringify([ready, chosen, calendar]));
}

function drawnTiming(form: Element) {
  const startDate = form.querySelector<HTMLInputElement>("input[aria-label='Calendar date']");
  const startTime = form.querySelector<HTMLInputElement>("input[aria-label='Start time']");
  const endDate = form.querySelector<HTMLInputElement>("input[aria-label='End date']");
  const endTime = form.querySelector<HTMLInputElement>("input[aria-label='End time']");
  if (!startDate || !startTime || !endDate || !endTime) return undefined;
  return ({ begin, end }: Pick<Fields, "begin" | "end">) => [startDate, startTime, endDate, endTime].every((input) => form.contains(input))
    && startDate.value === dateValue(begin) && startTime.value === timeValue(begin)
    && endDate.value === dateValue(end) && endTime.value === timeValue(end);
}

type CalendarTimingStep = { readonly press: () => void; readonly thin?: CalendarTimeRowProps["thinEarlier"] };
type TimingEdit = Extract<Editor.Event, { type: "setTiming" }>;
type TimingDraft = {
  readonly layer: typeof newEventLayer | typeof editEventLayer;
  readonly runtime: CalendarProps["runtime"];
  readonly day: number;
  readonly ready: string;
  readonly fields: Pick<Fields, "begin" | "end">;
  readonly targetDay?: number;
};

function editableEventTiming(e: Editor.Editor, fields: Fields, owner: Editor.Editor["owner"], locked: boolean) {
  return fields.calendar !== "Reminders" && !fields.allDay && !locked && !e.extras && !e.unreadable
    && e.owner === owner && e.banner === "NoBanner";
}

function bindTimingStep(button: HTMLButtonElement | null, { layer, runtime, day, ready, fields, targetDay }: TimingDraft, edit: TimingEdit) {
  if (!button) return undefined;
  const readEditor = () => runtime.runSync(Effect.flatMap(EditorMachine, (machine) => machine.get()));
  return suiteScreenDestination(button, () => {
    const form = button.closest(`[data-alpha-suite-layer='${layer}']`);
    const drawn = form && drawnTiming(form);
    const before = readEditor();
    if (!form || !drawn || form.getAttribute("data-alpha-suite-ready") !== ready || !drawn(fields)
      || editorReady(before) !== ready || before.day !== day || before.allDay || before.extras || before.unreadable
      || (layer === editEventLayer ? before.form !== "EditEvent" || before.repeats : before.form !== "NewEvent")
      || before.banner !== "NoBanner" || !Editor.enabled(before, edit)) return undefined;
    if (targetDay !== undefined) {
      const moved = shiftDays(fields.begin, targetDay - civilDay(fields.begin));
      if (!wallTimeSavable(moved.kind) || moved.ms !== edit.start || civilDay(moved.ms) !== targetDay) return undefined;
    }
    const expected = editorReady(Editor.setTiming(before, edit.start, edit.end));
    return (arrived) => {
      if (arrived !== form || form.getAttribute("data-alpha-suite-ready") !== expected || !drawn({ begin: edit.start, end: edit.end })) return false;
      const after = readEditor();
      return editorReady(after) === expected && after.day === before.day && after.kept
        && after.start === edit.start && after.end === edit.end;
    };
  }, JSON.stringify([ready, fields.begin, fields.end, edit.start, edit.end, targetDay]));
}

function timingStep(edit: TimingEdit, press: () => void, draft?: TimingDraft): CalendarTimingStep {
  if (draft === undefined) return { press };
  return { press, thin: { layer: draft.layer, ref: (button) => bindTimingStep(button, draft, edit) } };
}

function FormTimingCard({
  fields, reminder, canEdit, thin, startDay, endDay, inclusiveEndDay, length, lengthMinutes, setWall, setWallError, retime, startAt, lasting,
}: {
  fields: Fields; reminder: boolean; canEdit: boolean; thin: boolean; startDay: number; endDay: number; inclusiveEndDay: number; length: number; lengthMinutes: number;
  setWall: (base: number, value: string, apply: (ms: number) => void) => void;
  setWallError: (message: string) => void;
  retime: (begin: number, end: number) => void;
  startAt: (minutes: number) => CalendarTimingStep | undefined;
  lasting: (minutes: number) => CalendarTimingStep | undefined;
}) {
  const showsTime = !fields.allDay || reminder;
  const earlier = showsTime ? startAt(earlierStart(minutesOf(fields.begin))) : undefined;
  const later = showsTime ? startAt(laterStart(minutesOf(fields.begin))) : undefined;
  const endEarlier = showsTime && !reminder ? lasting(shorterEnd(lengthMinutes)) : undefined;
  const endLater = showsTime && !reminder ? lasting(longerEnd(lengthMinutes)) : undefined;
  return (
    <CalendarFormCard className="py-1 pr-2 pl-4">
      {!showsTime ? null : (
        <>
          <CalendarTimeRow caption={reminder ? "Time" : "Start"} label={reminder ? "Reminder time" : "Start time"} value={timeValue(fields.begin)} disabled={!canEdit} thinField={thin}
            onChange={(value) => setWall(startDay, value, (begin) => retime(begin, begin + length))}
            earlierLabel="Start earlier" laterLabel="Start later" onEarlier={earlier?.press} onLater={later?.press}
            thinEarlier={earlier?.thin} thinLater={later?.thin} />
          {reminder ? null : (
            <CalendarTimeRow icon={null} caption={`End · ${duration(length)}`} label="End time" value={timeValue(fields.end)} disabled={!canEdit} thinField={thin}
              onChange={(value) => setWall(endDay, value, (end) => retime(fields.begin, end))}
              earlierLabel="End earlier" laterLabel="End later" onEarlier={endEarlier?.press} onLater={endLater?.press}
              thinEarlier={endEarlier?.thin} thinLater={endLater?.thin} />
          )}
        </>
      )}
      {reminder ? null : (
        <CalendarFormDate inset label="Ends on" aria-label="End date" data-alpha-suite-control={thin ? "" : undefined} disabled={!canEdit}
          value={dateValue(fields.allDay ? dayStart(inclusiveEndDay) : fields.end)}
          onChange={(input) => {
            const chosenDay = toDay(input.target.value);
            if (!Number.isFinite(chosenDay)) return;
            if (fields.allDay) {
              if (chosenDay >= startDay) retime(dayStart(startDay), dayStart(chosenDay + 1));
              return;
            }
            const moved = shiftDays(fields.end, chosenDay - endDay);
            if (!wallTimeSavable(moved.kind)) { setWallError(wallMessage(moved.kind)); return; }
            retime(fields.begin, moved.ms);
          }} />
      )}
    </CalendarFormCard>
  );
}

function buildCalendarLocalChoice({
  runtime, choice, fields, e, viewState, destination, phoneDraft, plain, phoneAvailable, extrasEdit, withExtras,
}: {
  readonly runtime: CalendarProps["runtime"];
  readonly choice: DraftChoiceTarget;
  readonly fields: Fields;
  readonly e: Editor.Editor;
  readonly viewState: View.Calendar | undefined;
  readonly destination: NonNullable<Fields["calendar"]>;
  readonly phoneDraft: string | undefined;
  readonly plain: Editor.Event;
  readonly phoneAvailable: (current: View.Calendar) => boolean;
  readonly extrasEdit: (next: Fields) => Editor.Event;
  readonly withExtras: (next: Fields, fallback?: Editor.Event, current?: (state: Editor.Editor) => boolean) => void;
}): LocalDraftChoice {
  const { field } = choice;
  const choosePhone = field === "calendar";
  const { alert: _alert, ...withoutAlert } = fields;
  const next: Fields = choosePhone ? { ...fields, calendar: "Phone" }
    : choice.minutes === undefined ? withoutAlert : { ...fields, calendar: destination, alert: choice.minutes };
  const sourceAlert = alerts.find(({ minutes }) => minutes === fields.alert)?.label;
  const eligible = choosePhone
    ? destination === "Agent" && viewState?.connected && !e.extras && fields.alert === undefined
    : fields.calendar === "Phone" && e.kept && e.extras === (fields.alert !== undefined)
      && fields.alert !== choice.minutes && sourceAlert !== undefined;
  const ready = eligible ? phoneDraft : undefined;
  const edit = extrasEdit(next);
  let guard: ((current: Editor.Editor) => boolean) | undefined;
  return {
    select: () => {
      const current = guard;
      guard = undefined;
      withExtras(next, plain, current);
    },
    ref: ready === undefined ? undefined : (button) => {
      if (button === null) return undefined;
      return suiteScreenDestination(button, () => {
        const form = button.closest(`[data-alpha-suite-layer='${newEventLayer}']`);
        const group = button.closest(choosePhone ? "[data-calendar-destinations]" : "[role='group'][aria-label='Alert']");
        const active = group?.querySelector("button[aria-pressed='true']");
        const shownSource = choosePhone ? active?.getAttribute("data-calendar-destination") === "Agent" : active?.textContent === sourceAlert;
        if (!form || !group || !shownSource) return undefined;
        const readEditor = () => runtime.runSync(Effect.flatMap(EditorMachine, (machine) => machine.get()));
        const readCalendar = () => runtime.runSync(Effect.flatMap(CalendarMachine, (machine) => machine.get()));
        const readDraft = () => runtime.runSync(kept(e.day, e.owner));
        const before = readEditor();
        const stored = readDraft();
        const phone = readCalendar().phone.ticket;
        const available = () => {
          const latest = readCalendar();
          return latest.phone.ticket === phone && phoneAvailable(latest) && (!choosePhone || latest.connected);
        };
        const retained = (draft: Fields) => {
          const { [field]: _changed, ...rest } = draft;
          return JSON.stringify(rest);
        };
        const current = (latest: Editor.Editor) => editorReady(latest) === ready && latest.day === e.day
          && latest.extras === e.extras && !latest.unreadable && latest.banner === "NoBanner" && form.contains(button) && available();
        if (form.getAttribute("data-alpha-suite-ready") !== ready || button.getAttribute("aria-pressed") !== "false"
          || !current(before) || !Editor.enabled(before, edit) || stored[field] !== fields[field]) return undefined;
        const projected = Editor.step(before, edit).state;
        const expected = editorReady(projected);
        guard = current;
        return (anchor) => {
          const after = readEditor();
          const saved = readDraft();
          return anchor === form && form.contains(button) && button.getAttribute("aria-pressed") === "true"
            && form.getAttribute("data-alpha-suite-ready") === expected && editorReady(after) === expected
            && after.kept && after.extras === projected.extras && available() && saved[field] === next[field] && retained(saved) === retained(stored);
        };
      }, ready);
    },
  };
}

// spec/app/calendar/editor.md, "When the phone cannot keep the draft, a banner says so and Retry keeps it again"; spec/app/calendar/editor.md, "When another copy replaced the kept draft, the owner keeps theirs or takes the other"
// spec/app/calendar/editor.md, "A read of the event releases the doubt; a form waiting on it then shows the event as it now is"
function useDraftFields(runtime: CalendarProps["runtime"], day: number, state: Editor.Editor | undefined, viewOwner: number, shown: ShownStore) {
  const [held, setHeld] = useState(() => ({
    fields: runtime.runSync(kept(day, state?.owner ?? 0, state?.draftId)),
    revision: state?.revision,
  }));
  const updated = state?.form === "EditEvent" && state.owner === viewOwner && state.draft.sync === "Kept"
    && state.revision !== held.revision ? shown.find(state.target) ?? shown.lastSeen(state.target) : undefined;
  const fields = updated && updated.revision === state?.revision ? rowFields(updated) : held.fields;
  const formRef = useRef<HTMLDivElement>(null);
  const revisionRef = useRef(0);
  const owner = state?.owner;
  const draftId = state?.form === "EditEvent" ? state.draftId : undefined;
  const bindForm = useCallback((element: HTMLDivElement | null) => {
    formRef.current = element;
    if (!element || owner === undefined || draftId === undefined) return;
    const { drawn } = runtime.runSync(EditPresentation);
    const receipt = { owner, draftId, mounted: () => formRef.current === element && element.isConnected, untouched: () => revisionRef.current === 0 };
    Effect.runSync(SubscriptionRef.set(drawn, receipt));
    return () => {
      formRef.current = null;
      Effect.runSync(SubscriptionRef.update(drawn, (held) => held === receipt ? undefined : held));
    };
  }, [runtime, owner, draftId]);
  const replace = (next: Fields) => {
    revisionRef.current += 1;
    setHeld({ fields: next, revision: state?.revision });
  };
  const onKeep = (choice: "retryKeeping" | "keepMyDraft") => {
    const form = formRef.current;
    if (!form || state?.owner !== viewOwner) return;
    const revision = revisionRef.current;
    void runtime.runPromise(keepShownDraft(choice, fields, state, () => form.isConnected && formRef.current === form && revisionRef.current === revision));
  };
  return { fields, setFields: replace, bindForm, formRef, onKeep };
}

  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
function calendarEditLayer(e: Editor.Editor, reminder: boolean, ownDraft: boolean, reminderDraft: boolean) {
  if (reminderDraft) return reminderDraftLayer;
  if (!ownDraft || !e.shown || e.draft.sync === "Saving" || e.confirming !== "NoConfirm") return undefined;
  if (reminder && e.form === "EditReminder") return reminderDraftLayer;
  return !reminder && Editor.canKeepMyChanges(e) ? "calendar-event-changed" : undefined;
}

// spec/app/calendar/editor.md, "Story: Write an event"; spec/app/calendar/editor.md, "Story: Hand Android Calendar what Alpha cannot write"; spec/app/calendar/editor.md, "Story: Never create an event twice"; spec/app/calendar/writing.md, "A missing or repeated wall time is refused, and nothing is saved"; spec/app/calendar/writing.md, "An existing event whose timing cannot be shown as a wall-clock span keeps its original time"
function Form({ runtime, day, today, connected, viewOwner }: CalendarProps & { day: number; today: number; connected: boolean; viewOwner: number }) {
  const editor = useEditor(runtime);
  const shown = useShown(runtime);
  const view = useView(runtime);
  const standalone = useStandaloneAppSurface();
  const { fields, setFields, bindForm, formRef: reminderFormRef, onKeep } = useDraftFields(runtime, day, editor.state, viewOwner, shown);
  const [picking, setPicking] = useState<string | undefined>(undefined);
  const [wallError, setWallError] = useState("");
  const saveButtonRef = useRef<HTMLElement | null>(null);
  const reminder = fields.calendar === "Reminders";
  const move = useMemo(() => moveToDay(fields.begin, fields.end, fields.allDay && !reminder), [fields.begin, fields.end, fields.allDay, reminder]);
  const chipDays = useMemo(() => dayChips(civilDay(fields.begin), move, today), [fields.begin, move, today]);
  const people = useMemo(() => fields.people.split(",").map((one) => one.trim()).filter((one) => one !== ""), [fields.people]);
  const e = editor.state;
  if (!e) return null;
  const saving = e.draft.sync === "Saving";
  const reviewingReschedule = e.confirming === "ConfirmReschedule";
  const discard = reminder && e.form === "NewEvent" && (e.confirming === "ConfirmDiscard" || editor.can({ type: "askDiscard" }));
  const ownDraft = standalone && view.state?.front === true && e.owner === viewOwner && !e.unreadable;
  const reminderDraft = ownDraft && discard;
  const statusLayer = calendarEditLayer(e, reminder, ownDraft, reminderDraft);
  const save = reminder ? { type: "saveReminder" } as const : { type: "save" } as const;
  const blank = fields.title.trim() === "";
  const plain: Editor.Event = { type: "editTitle", blank };
  const canEdit = editor.can(plain);
  const thinNew = e.form === "NewEvent" && !reminder && canEdit && editor.can({ type: "close" });
  const change = (next: Fields, edit: Editor.Event, current?: (state: Editor.Editor) => boolean) => {
    setFields(next);
    void runtime.runPromise(typed(next, edit, current));
  };
  const editingEvent = e.form === "EditEvent" && e.target > 0;
  const currentRow = editingEvent ? shown.find(e.target) : undefined;
  const editingRow = currentRow ?? (editingEvent ? shown.lastSeen(e.target) : undefined);
  const returnsToEvent = currentRow !== undefined && view.state?.open === currentRow.id;
  const returnsToCalendar = view.state?.open === 0 && view.state.reminder === 0 && view.state.overlay === "NoOverlay";
  const thinEdit = (returnsToEvent || returnsToCalendar) && e.owner === viewOwner && currentRow?.revision === e.revision
    && !e.repeats && !e.extras && !e.unreadable && e.banner === "NoBanner" && canEdit && editor.can({ type: "close" });
  const editorLayer = thinEdit ? editEventLayer : thinNew ? newEventLayer : undefined;
  const peopleScope = editorLayer === undefined ? undefined : { layer: editorLayer, ready: editorReady(e) };
  const thinDraft = peopleScope !== undefined && picking === undefined;
  const locked = editingRow !== undefined && timingLocked(editingRow.allDay, wallSpan(editingRow.begin, editingRow.end));
  const timing = (begin: number, end: number): TimingEdit => ({ type: "setTiming", start: begin, end });
  const retime = (begin: number, end: number) => {
    if (!Number.isFinite(begin) || !Number.isFinite(end) || end <= begin || !timingChangeAllowed(locked, true) || !editor.can(timing(begin, end))) return;
    setWallError("");
    const changedTime = fields.reminderDateOnly === true && timeValue(begin) !== timeValue(fields.begin);
    change({ ...fields, begin, end, ...(changedTime ? { reminderDateOnly: false } : {}) }, timing(begin, end));
  };
  const timingDraft: TimingDraft | undefined = thinDraft && editorLayer !== undefined && editableEventTiming(e, fields, viewOwner, locked)
    ? { layer: editorLayer, runtime, day: e.day, ready: editorReady(e), fields } : undefined;
  const length = fields.end - fields.begin;
  const lengthMinutes = Math.max(1, Math.round(length / 60_000));
  const startDay = civilDay(fields.begin);
  const endDay = civilDay(fields.end);
  const inclusiveEndDay = Math.max(startDay, civilDay(Math.max(fields.begin, fields.end - 1)));
  const moveStartTo = (targetDay: number) => {
    if (locked || !canEdit || !Number.isFinite(targetDay)) return;
    const { nextBegin, nextEnd, error } = move(targetDay);
    if (error) { setWallError(error); return; }
    retime(nextBegin, nextEnd);
  };
  const setWall = (base: number, value: string, apply: (ms: number) => void) => {
    if (locked || !canEdit) return;
    const [h, m] = value.split(":").map(Number);
    if (!Number.isFinite(h) || !Number.isFinite(m)) return;
    const resolved = localWallTime(base, h, m);
    if (!wallTimeSavable(resolved.kind)) { setWallError(wallMessage(resolved.kind)); return; }
    apply(resolved.ms);
  };
  // spec/app/calendar/writing.md, "Times are minutes of the day; the start stays within the day and nudges by fifteen minutes"; spec/app/calendar/writing.md, "The duration is at least one minute, and an end at or before the start is refused"
  const startAt = (minutes: number): CalendarTimingStep | undefined => {
    if (locked || !canEdit || minutes === minutesOf(fields.begin)) return undefined;
    const resolved = localWallTime(startDay, Math.floor(minutes / 60), minutes % 60);
    const valid = wallTimeSavable(resolved.kind);
    const edit = timing(resolved.ms, resolved.ms + length);
    const press = () => {
      if (!valid) { setWallError(wallMessage(resolved.kind)); return; }
      retime(edit.start, edit.end);
    };
    return timingStep(edit, press, valid && editor.can(edit) ? timingDraft : undefined);
  };
  const lasting = (minutes: number): CalendarTimingStep | undefined => {
    const edit = timing(fields.begin, fields.begin + minutes * 60_000);
    if (locked || edit.end <= edit.start || edit.end === fields.end || !editor.can(edit)) return undefined;
    const changesEnd = dateValue(edit.end) !== dateValue(fields.end) || timeValue(edit.end) !== timeValue(fields.end);
    return timingStep(edit, () => retime(edit.start, edit.end), changesEnd ? timingDraft : undefined);
  };
  // spec/app/calendar/writing.md, "The duration is at least one minute, and an end at or before the start is refused"
  const chips = chipDays.map(({ nextBegin, nextEnd, valid, ...chip }) => {
    const edit = timing(nextBegin, nextEnd);
    if (chip.chosen || locked || !canEdit || !editor.can(edit)) return chip;
    const draft = valid && timingDraft ? { ...timingDraft, targetDay: chip.key } : undefined;
    const { press, thin } = timingStep(edit, () => moveStartTo(chip.key), draft);
    return { ...chip, onPick: press, thin };
  });
  const extrasEdit = (next: Fields, fallback: Editor.Event = plain): Editor.Event => {
    const extras = next.people.trim() !== "" || next.video === true || next.alert !== undefined;
    return extras === e.extras ? fallback : { type: "setExtras", extras };
  };
  const withExtras = (next: Fields, fallback?: Editor.Event, current?: (state: Editor.Editor) => boolean) => {
    change(next, extrasEdit(next, fallback), current);
  };
  const setPeople = (list: ReadonlyArray<string>) => {
    withExtras({ ...fields, people: list.join(", ") });
  };
  const typedEmail = (picking ?? "").trim();
  const addable = /^[^\s@]+@[^\s@]+$/.test(typedEmail) && !people.some((one) => one.toLowerCase() === typedEmail.toLowerCase());
  const addTyped = () => {
    setPeople([...people, typedEmail]);
    setPicking(undefined);
  };
  const scopes: ReadonlyArray<{ scope: Exclude<Editor.Scope, "Unchosen">; label: string }> = [
    { scope: "ThisOne", label: "This event" },
    { scope: "ThisAndFollowing", label: "This and following" },
    { scope: "WholeSeries", label: "All events" },
  ];
  const otherAccount = viewOwner !== e.owner;
  const toPhone = !reminder && e.form === "NewEvent" && newEventTarget(connected, fields.calendar === "Phone") === "PhoneOwnCalendar";
  const noCalendar = toPhone && !shown.present();
  const noAccess = toPhone && shown.present() && view.state !== undefined && !View.phoneTakesASave(view.state);
  // spec/app/calendar/writing.md, "Save is off while loading, while saving, for another account, for an event that changed, without a title, with no calendar to take a new event, and for the phone's calendar once Android said no, in that order"
  const off_ = !reminder && !e.extras && (!editor.can(save) || noCalendar || noAccess)
    ? saveOff[saveBlock(e.form === "NewEvent" && e.receipts.status === "Loading", saving, otherAccount, Editor.canKeepMyChanges(e), !e.titled, noCalendar, noAccess)] : "";
  const choosesCalendar = reminder || e.form === "NewEvent";
  const editingPhone = e.form === "EditEvent" && editingRow?.source === "Phone";
  const destinations: { name: string; value: NonNullable<Fields["calendar"]> }[] = [{ name: "Reminders", value: "Reminders" }];
  if (e.form === "NewEvent" && connected) destinations.push({ name: calendarName(shown.listedName("")), value: "Agent" });
  if (e.form === "NewEvent" && shown.present()) destinations.push({ name: "This phone's calendar", value: "Phone" });
  const destination = fields.calendar ?? (connected ? "Agent" : "Phone");
  const phoneAvailable = (current: View.Calendar) => shown.present() && allows(current.access) && current.phone.status === "Loaded"
    && current.owner === e.owner && current.front && current.form === "NewFormShown"
    && !current.review && !current.writing;
  const phoneDraft = thinNew && thinDraft && peopleScope !== undefined && view.state !== undefined && phoneAvailable(view.state)
    && !otherAccount && !e.unreadable && e.banner === "NoBanner" && people.length === 0 && fields.video !== true
    && e.repeats === ((fields.repeat ?? "NoRepeat") !== "NoRepeat") ? peopleScope.ready : undefined;
  const localChoice = (choice: DraftChoiceTarget) => buildCalendarLocalChoice({
    runtime, choice, fields, e, viewState: view.state, destination, phoneDraft, plain, phoneAvailable, extrasEdit, withExtras,
  });
  const toggleAllDayEvent: Editor.Event = editor.can({ type: "setAllDay", allDay: !fields.allDay }) ? { type: "setAllDay", allDay: !fields.allDay } : plain;
  const onAgent = destination === "Agent";
  // spec/app/calendar/writing.md, "The form offers with the agent's calendar only what it holds, and keeps the calendar chosen": Video link, Repeat and Alert are offered on the phone's calendar and omitted on the agent's.
  const choosesOptions = !reminder && e.form === "NewEvent" && destinations.some(({ value }) => value === destination);
  const offersVideo = choosesOptions && (fields.video === true || offeredOn(onAgent, false, false, true));
  const offeredRepeats = repeats.filter(({ repeat }) => offeredOn(onAgent, repeat !== "NoRepeat", false, false));
  const offeredAlerts = alerts.filter(({ minutes }) => offeredOn(onAgent, false, minutes !== undefined, false));
  const choosesRepeat = reminder || (choosesOptions && (!onAgent || (fields.repeat ?? "NoRepeat") !== "NoRepeat"));
  const choosesAlert = choosesOptions && (!onAgent || fields.alert !== undefined);
  const chosenRepeat = fields.repeat ?? "NoRepeat";
  const repeatDraft = thinNew && thinDraft && peopleScope !== undefined && choosesRepeat && destination === "Phone" && !noAccess
    && !e.extras && people.length === 0 && fields.alert === undefined && fields.video !== true
    && !e.unreadable && e.banner === "NoBanner" && e.owner === viewOwner
    && offeredRepeats.some(({ repeat }) => repeat === chosenRepeat)
    ? { runtime, day: e.day, ready: peopleScope.ready, chosen: chosenRepeat, calendar: fields.calendar } : undefined;
  const picked = (next: Fields, fallback?: Editor.Event) => withExtras({ ...next, calendar: destination }, fallback);
  const close = () => (editor.can({ type: "close" }) ? void editor.send({ type: "close" }) : undefined);
  const submit = () => {
    if (!reminder) { void runtime.runPromise(saveEvent(toPhone)); return; }
    saveButtonRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    void runtime.runPromise(saveCalendarReminder());
  };
  const reloadFromStore = () => {
    void runtime.runPromise(takeOtherDraft(e)).then((other) => {
      if (other === undefined) { setWallError("Calendar couldn't use the other draft."); return; }
      setWallError("");
      setFields(other);
    });
  };
  const handleTakeSaved = () => {
    const saved = editingRow ? rowFields(editingRow) : fields;
    setWallError(""); setPicking(undefined); setFields(saved); void runtime.runPromise(takeSaved(saved));
  };
  const toggleAllDay = (allDay: boolean) => {
    setWallError("");
    const nextBegin = allDay ? dayStart(startDay) : wallDateTime(startDay, 9, 0);
    const nextEnd = allDay ? dayStart(inclusiveEndDay + 1) : wallDateTime(inclusiveEndDay, 10, 0);
    change({ ...fields, allDay, begin: nextBegin, end: Math.max(nextBegin + 60_000, nextEnd) }, toggleAllDayEvent);
  };
  return (
    <CalendarFormPage ref={bindForm} className={cn(launcherTop, reminder && "[&>[data-host-chrome]]:pr-2")} onBack={close} saving={saving}
      data-alpha-suite-layer={thinDraft ? editorLayer : peopleScope ? peopleLayer : statusLayer}
      data-alpha-suite-ready={peopleScope?.ready} data-alpha-suite-describe={statusLayer === undefined ? undefined : ""}
      backLayer={!thinDraft ? undefined : returnsToEvent ? "calendar-event-detail" : "calendar-day"}
      backLabel={returnsToEvent ? "Back to event" : undefined} thinSave={thinNew && thinDraft}
      onSave={(reminder || !e.extras) && !wallError && !noCalendar && !noAccess && (editor.can(save) || reviewingReschedule) ? submit : undefined}>
      {noAccess ? <CalendarNotice tone="caution" className="mx-6" actions={<CalendarNoticeAction aria-label="Open Calendar settings" onClick={() => void view.send({ type: "openSettings" })}><Settings aria-hidden />Settings</CalendarNoticeAction>}>No access</CalendarNotice> : null}
      {fields.noteOrigin !== undefined && e.extras && !reminder && <CalendarNotice>Saved without note link</CalendarNotice>}
      {reminder && e.form === "EditReminder" ? <ReminderReview open={reviewingReschedule} title="Reschedule?" action="Reschedule"
        onApprove={() => void runtime.runPromise(confirmCalendarReschedule())} onCancel={() => void editor.send({ type: "callOff" })}
        returnFocus={() => saveButtonRef.current} /> : null}
      {e.form === "EditEvent" && e.repeats ? <div role="group" aria-label="Save changes to" className="mx-6 my-1 flex flex-wrap items-center gap-2">
        <span className="text-meta text-muted-foreground">Save changes to</span>
        {scopes.map(({ scope, label }) => {
          const allowed = managedScopeAllowed(editingRow?.managed ?? false, scopeWriting[scope]) && !(editingRow?.source === "Phone" && scope === "ThisAndFollowing");
          return <CalendarChip key={scope} label={label} chosen={e.scope === scope} disabled={!allowed || (!editor.can({ type: "chooseScope", scope }) && e.scope !== scope)} className={e.scope === scope ? undefined : "bg-secondary"} onClick={allowed ? () => void editor.send({ type: "chooseScope", scope }) : undefined} />;
        })}
      </div> : null}
      <p role="status" aria-label="Calendar form draft status" className="mx-6 my-1 text-meta text-muted-foreground empty:my-0">{off_}</p>
      {discard ? <>
        <CalendarHeaderAction className="mx-4 my-1 size-11 text-muted-foreground" aria-label="Discard calendar draft" onClick={() => void editor.send({ type: "askDiscard" })}><Trash2 aria-hidden /></CalendarHeaderAction>
        <DiscardReminderDraft runtime={runtime} state={e} formRef={reminderFormRef} thin={reminderDraft}
          onDiscard={() => void editor.send({ type: "discard" })} onCancel={() => void editor.send({ type: "callOff" })} />
      </> : null}
      <FormBanners e={e} editor={editor} onKeep={onKeep} onReload={reloadFromStore} onTakeSaved={handleTakeSaved} wallError={wallError} reminder={reminder} />
      <CalendarFormTitle value={fields.title} data-alpha-suite-control={thinDraft ? "" : undefined} disabled={!editor.can({ type: "editTitle", blank: false })}
        onChange={(input) => change({ ...fields, title: input.target.value }, { type: "editTitle", blank: input.target.value.trim() === "" })} />
      {reminder && e.form === "NewEvent" ? <div aria-label="Selected event date" aria-live="polite" className="px-6 pt-2 text-sm text-muted-foreground">{fullDate.format(dateOf(startDay))}</div> : null}
      <CalendarFormDate label="Date" aria-label="Calendar date" data-alpha-suite-control={thinDraft ? "" : undefined} value={dateValue(fields.begin)} disabled={locked || !canEdit}
        onChange={(input) => moveStartTo(toDay(input.target.value))} />
      <CalendarDayChips days={chips} />
      {locked && editingRow ? <CalendarNotice className="mx-6">{`${interval(editingRow)} · Time locked (DST)`}</CalendarNotice> : null}
      <div className="flex flex-col gap-2.5 px-5 pt-3">
        {locked ? null : (
          <FormTimingCard fields={fields} reminder={reminder} canEdit={canEdit} thin={thinDraft} startDay={startDay} endDay={endDay} inclusiveEndDay={inclusiveEndDay}
            length={length} lengthMinutes={lengthMinutes} setWall={setWall} setWallError={setWallError} retime={retime} startAt={startAt} lasting={lasting} />
        )}
        {!reminder ? <>
        <CalendarFieldRow icon={<MapPin />} aria-label="Location" data-alpha-suite-control={thinDraft ? "" : undefined} placeholder="Location" value={fields.place} disabled={!canEdit}
          onChange={(input) => change({ ...fields, place: input.target.value }, plain)} />
        <CalendarFormCard className="h-14 flex-row items-center gap-3.5 pr-3 pl-4">
          <CalendarIcon aria-hidden className="size-5.5 shrink-0 text-muted-foreground" />
          <span className="grow text-body leading-plain">All day</span>
          <CalendarSwitch aria-label="All day" data-alpha-suite-control={thinNew && thinDraft ? "" : undefined} checked={fields.allDay} disabled={locked || editingPhone || !editor.can(toggleAllDayEvent)} onCheckedChange={toggleAllDay} />
        </CalendarFormCard>
        {offersVideo ? (
          <CalendarFormCard className="h-14 flex-row items-center gap-3.5 pr-3 pl-4">
            <Video aria-hidden className="size-5.5 shrink-0 text-muted-foreground" />
            <span className="grow text-body leading-plain">Video link</span>
            <CalendarSwitch aria-label="Video link" data-alpha-suite-control={thinNew && thinDraft && destination === "Phone" && !otherAccount ? "" : undefined}
              checked={fields.video === true} disabled={!canEdit} onCheckedChange={(video) => (video ? picked : withExtras)({ ...fields, video })} />
          </CalendarFormCard>
        ) : null}
        <FormPeopleCard people={people} picking={picking} canEdit={canEdit} typedEmail={typedEmail} addable={addable} thin={peopleScope}
          setPicking={setPicking} setPeople={setPeople} addTyped={addTyped} />
        </> : null}
        {choosesCalendar || choosesRepeat || choosesAlert ? (
          <FormOptionsCard fields={fields} e={e} editor={editor} reminder={reminder} canEdit={canEdit} plain={plain}
            choosesCalendar={choosesCalendar} choosesRepeat={choosesRepeat} choosesAlert={choosesAlert}
            offeredRepeats={offeredRepeats} offeredAlerts={offeredAlerts} repeatDraft={repeatDraft}
            phoneChoice={localChoice({ field: "calendar" })} alertChoice={(minutes) => localChoice({ field: "alert", minutes })}
            destinations={destinations} destination={destination} change={change} withExtras={withExtras} picked={picked} />
        ) : null}
        {!reminder && (fields.video || fields.alert !== undefined) ? <p className="text-sm text-muted-foreground">Opens in Android Calendar</p> : null}
        {!reminder && e.extras ? (
          <button type="button" aria-label="Open in Android Calendar" disabled={blank || !editor.can({ type: "handOff" })} onClick={() => void editor.send({ type: "handOff" })}
            className={cn(insetFocus, "flex min-h-13 items-center gap-2 rounded-lg bg-secondary px-4 py-3 text-left disabled:opacity-50")}>
            <CalendarIcon aria-hidden className="size-4.5" />Calendar<ChevronRight aria-hidden className="size-4 text-muted-foreground" />
          </button>
        ) : null}
        <CalendarNotesField icon={<TextAlignStart />} aria-label="Notes" data-alpha-suite-control={thinDraft ? "" : undefined} placeholder="Notes" value={fields.notes} disabled={!canEdit}
          onChange={(input) => change({ ...fields, notes: input.target.value }, plain)} />
      </div>
    </CalendarFormPage>
  );
}

const reminderDraftLayer = "calendar-reminder-draft";
const reminderDiscardLayer = "calendar-reminder-discard";
const discardReminderTitle = "Discard calendar draft?";
const cancelReminderDiscard = { type: "callOff" } as const;

// spec/app/calendar/editor.md, "Story: Keep my draft through a restart"
function DiscardReminderDraft({ runtime, state, formRef, thin, onDiscard, onCancel }: CalendarProps & {
  state: Editor.Editor; formRef: RefObject<HTMLDivElement | null>; thin: boolean; onDiscard: () => void; onCancel: () => void;
}) {
  const dialogRef = useRef<HTMLDivElement>(null);
  const open = state.confirming === "ConfirmDiscard";
  const bindCancel = (button: HTMLButtonElement | null) => {
    if (button === null) return;
    return suiteScreenDestination(button, () => {
      const dialog = dialogRef.current;
      const form = formRef.current;
      if (dialog === null || form === null || !dialog.contains(button) || !form.isConnected) return undefined;
      const readEditor = () => runtime.runSync(Effect.flatMap(EditorMachine, (machine) => machine.get()));
      const before = readEditor();
      if (JSON.stringify(before) !== JSON.stringify(state) || !Editor.enabled(before, cancelReminderDiscard)) return undefined;
      const expected = JSON.stringify(Editor.step(before, cancelReminderDiscard).state);
      const readDraft = () => Option.getOrUndefined(runtime.runSync(readKept(before.owner)));
      const draft = readDraft();
      if (draft?.calendar !== "Reminders") return undefined;
      const retained = JSON.stringify(draft);
      return (anchor) => anchor === form && formRef.current === form
        && (dialogRef.current === null || dialogRef.current === dialog) && seeScreen(form.ownerDocument)?.root !== dialog
        && JSON.stringify(readEditor()) === expected && JSON.stringify(readDraft()) === retained;
    }, editorReady(state), "local-draft");
  };
  return <ConfirmDialog {...(open && thin ? { screenReview: { layer: reminderDiscardLayer, title: discardReminderTitle,
    ref: dialogRef, cancel: { layer: reminderDraftLayer, ref: bindCancel } } } : { screen: "asks" as const })}
    open={open} title={discardReminderTitle} confirmLabel="Discard" destructive onConfirm={onDiscard} onCancel={onCancel} />;
}

/** The requested interval as the owner sees it before approving. */
function proposalTime(fields: RequestFields): string {
  const times = reviewedTimes(fields);
  if (times === undefined) return "No valid time";
  const { start, end } = times;
  const zoneLabel = fields.timeZone === "" ? "" : ` (${fields.timeZone})`;
  if (times.kind === "all-day") {
    const last = new Date(end).setUTCHours(0, 0, 0, 0) === end ? end - 1 : end;
    return `${shortUtcDate.formatRange(start, Math.max(start, last))} · All day${zoneLabel}`;
  }
  const { timeZone } = times;
  const dateTime = new Intl.DateTimeFormat(undefined, { ...shortDateParts, hour: "numeric", minute: "2-digit", timeZone });
  const startOffset = displayWallTime(fields.startAt, timeZone)?.offsetMinutes;
  const endOffset = displayWallTime(fields.endAt, timeZone)?.offsetMinutes;
  const range = startOffset !== undefined && endOffset !== undefined && showsOffsets(startOffset, endOffset)
    ? `${dateTime.format(start)} (${utc(startOffset)}) – ${dateTime.format(end)} (${utc(endOffset)})`
    : dateTime.formatRange(start, end);
  return `${range}${zoneLabel}`;
}

// spec/app/calendar/agent.md, "Only the owner approves, and approving sends the change once, under a new number"; spec/app/calendar/agent.md, "A card that leaves out a field its change would set can be declined, never approved"
/** The agent's change waiting for the owner, under way, or how it ended: over the days, and in Ask Alpha (sheet.tsx) with `className` placing it there and `bound` naming the one request it may show and decide. */
export function Proposal({ runtime, className = "mx-4 mb-2", request: bound }: CalendarProps & { className?: string; request?: string }) {
  const agent = useChanges(runtime);
  const shown = useShown(runtime);
  const reqStore = useRequests(runtime);
  const a = agent.state;
  if (!a) return null;
  const request = reqStore.find(a.filing);
  // spec/app/calendar/agent.md, "The card shows in Ask Alpha too, under the reply that filed its request, typed or spoken"
  if (bound !== undefined && request?.id !== bound) return null;
  if (a.stage === "Idle") {
    const label = results[a.result];
    if (label === undefined) return null;
    // spec/app/calendar/agent.md, "How a change ended shows until the owner dismisses it or the agent proposes the next; a restart keeps it"
    const dismiss = { type: "dismissResult" } as const;
    return (
      <CalendarNotice
        className={className}
        actions={agent.can(dismiss, "Owner") ? (
          <CalendarNoticeAction aria-label="Dismiss calendar notice" onClick={() => void agent.send(dismiss, From.owner)}>
            <X aria-hidden />
          </CalendarNoticeAction>
        ) : undefined}
      >
        {label}
      </CalendarNotice>
    );
  }
  const row = shown.find(a.id);
  const expired = reqStore.isExpired(a.filing);
  const reqState: Changes.RequestState = expired ? "RequestExpired" : (request?.state ?? "RequestFailed");
  const f = request?.fields;
  // spec/app/calendar/agent.md, "Only the owner approves, and approving sends the change once, under a new number": the decision names the request this card shows
  const [approve, decline] = [{ type: "approve", filing: a.filing } as const, { type: "decline", filing: a.filing } as const];
  return (
    <section aria-label="Calendar change" data-screen-withheld="" className={`${className} shrink-0 rounded-chip bg-secondary px-5 py-4.5 text-base leading-normal`}>
      <strong>{`${changes[a.change]}${a.reply === "NoReply" ? "" : `: ${replies[a.reply]}`}${a.updated ? " (updated)" : ""}`}</strong>
      <p className="text-meta text-muted-foreground">{statuses[requestStatus(request !== undefined, a.complete, reqState)]}</p>
      {row ? <p>{`${a.change === "Update" ? "Now: " : ""}${row.title || "Untitled event"} · ${shortDate.format(row.begin)} · ${interval(row)}`}</p> : null}
      {f ? (
        <dl>
          <dt className="sr-only">Title</dt><dd>{f.title || "Untitled event"}</dd>
          <dt className="sr-only">When</dt><dd>{proposalTime(f)}</dd>
          {f.location ? <><dt className="sr-only">Place</dt><dd>{f.location}</dd></> : null}
          <div><dt className="inline">Guests: </dt><dd className="inline">{f.attendees.length > 0 ? f.attendees.join(", ") : "No guests"}</dd></div>
          {f.description.trim() ? <><dt className="sr-only">Notes</dt><dd className="whitespace-pre-line">{f.description.trim()}</dd></> : null}
        </dl>
      ) : null}
      {/* spec/app/calendar/presentation.md, "The agent's calendar goes by the name the agent lists for it" */}
      {request ? <p className="text-meta text-muted-foreground">{request.calendarId === "" || request.calendarId === "primary"
        ? calendarName(shown.listedName(""))
        : shown.listedSummary(request.calendarId) || `Calendar ${request.calendarId}`}</p> : null}
      {request && occurrences[request.occurrences] ? <p className="text-meta">{occurrences[request.occurrences]}</p> : null}
      {request ? <p className="text-meta text-muted-foreground">{`Notify guests: ${request.notify ? "Yes" : "No"}`}</p> : null}
      {a.complete ? null : <p className="text-meta text-muted-foreground">Incomplete change</p>}
      {a.stage === "Sending" || a.stage === "ReadingBack" ? <Spinner size="sm" /> : null}
      <div className="mt-3 flex flex-wrap gap-2">
        {agent.can(decline, "Owner") ? <button type="button" className={cn(insetFocus, "min-h-11 rounded-full bg-background px-4 py-2 font-semibold")}
          data-story='spec/app/calendar/agent.md, "Story: Approve what the agent changes"' data-quint="decline"
          onClick={() => void agent.send(decline, From.owner)}>Decline</button> : null}
        {!expired && agent.can(approve, "Owner") ? <button type="button" className={cn(insetFocus, "min-h-11 rounded-full bg-alpha px-4 py-2 font-semibold text-alpha-foreground")}
          data-story='spec/app/calendar/agent.md, "Story: Approve what the agent changes"' data-quint="approve"
          onClick={() => void agent.send(approve, From.owner)}>Approve</button> : null}
      </div>
    </section>
  );
}

const said: Readonly<Record<Link.Said, string>> = {
  Quiet: "", ReadOnlyAccess: "Write access needed",
  NotConnected: "Not connected", Stopped: "Setup cancelled", NotReady: "Not ready",
  ControlChanged: "Sync changed", DestinationMissing: "Linked calendar missing",
  DestinationUnapproved: "Calendar not writable", WaitingForDispatch: "Earlier change pending",
  StillSyncing: "Syncing", ChoosePrimary: "Select a calendar in Google", ConflictHeld: "1 event conflict",
  ConflictMany: "Multiple conflicts", UnconfirmedReview: "Sync unconfirmed", UnconfirmedWrite: "Change unconfirmed",
  UnconfirmedLinks: "Links unconfirmed", UnsentReview: "Couldn't read sync", Linked: "Synced",
};

const rowWords: Readonly<Record<Link.GoogleRow, string>> = {
  RowConnected: "Connected", RowFinishSetup: "Finish setup", RowNotConnected: "Not connected", RowCouldNotCheck: "Couldn't check",
};

const rowDot: Readonly<Record<Link.GoogleRow, "ok" | "warn" | "off" | "error">> = {
  RowConnected: "ok", RowFinishSetup: "warn", RowNotConnected: "off", RowCouldNotCheck: "off",
};

const endings: Readonly<Record<Link.Outcome, string>> = {
  NoOutcome: "Google Calendar", Synced: "Synced", Syncing: "Syncing", NeedsGrant: "Finish setup", NotLinked: "Not linked", Unconfirmed: "Couldn't check",
};

// spec/app/calendar/link.md, "Story: See whether my agent's Calendar reaches Google"; spec/app/calendar/link.md, "Story: Link a Google calendar I can write to, and be told it is synced only when it is"; spec/app/calendar/link.md, "Story: Disconnect Google from Calendar without leaving sync running"
export function GoogleRow({ runtime }: CalendarProps) {
  const link = useLink(runtime);
  const view = useView(runtime);
  const cache = useLinkCache(runtime);
  const l = link.state;
  if (!l || !view.state || l.owner === 0 || isolatedOwner(l.owner) || l.owner !== view.state.owner) return null;
  const running = l.phase !== "Idle" && l.phase !== "Done";
  const row = Link.rowOf(l);
  const label = running ? "Checking…" : rowWords[row];
  const pickable = l.said === "ChoosePrimary" && link.can({ type: "start" })
    ? cache.candidates.filter((candidate) => writableDestination(candidate, cache.accounts))
    : [];
  const connectedEmails = cache.accounts.map((account) => account.email).filter((email) => email !== "");
  const canStart = link.can({ type: "start" });
  const canCancel = link.can({ type: "cancel" });
  const canPause = link.can({ type: "pauseAsked" }) && l.ending === "Synced";
  const needsSetup = row !== "RowConnected";
  const inlineCheckSync = !needsSetup && l.ending === "NoOutcome" && canStart && !canCancel && !canPause;
  const hasActions = (canStart && !inlineCheckSync) || canCancel || canPause;
  const canRetry = row === "RowCouldNotCheck" && !running && !canStart && !canCancel && !canPause;
  const startLabel = l.ending !== "NoOutcome" ? "Check again" : needsSetup ? "Link Google Calendar" : "Check sync";
  const startVariant = needsSetup && l.ending !== "Synced" ? "primary" : "secondary";
  const retry = () => {
    if (view.can({ type: "refresh" })) void view.send({ type: "refresh" });
    else void runtime.runPromise(refreshAccount());
  };
  const trailing = canRetry
    ? <Button size="sm" variant="secondary" onClick={retry}>Retry</Button>
    : inlineCheckSync
      ? <Button size="sm" variant="secondary" onClick={() => void runtime.runPromise(setUp(l.owner, cache))}>{startLabel}</Button>
      : undefined;
  return (
    <ListGroup heading="Google Calendar">
      <ListRow
        leading={<StatusDot status={running ? "busy" : rowDot[row]} label={label} />}
        title={label}
        detail={said[l.said] || (l.ending === "NoOutcome" ? undefined : endings[l.ending])}
        trailing={trailing}
      />
      {connectedEmails.length > 1 ? (
        <p className="px-4 text-sm text-muted-foreground">{`Connected accounts: ${connectedEmails.join(", ")}`}</p>
      ) : null}
      {pickable.length > 0 ? (
        <div role="group" aria-label="Choose Google calendar to sync" className="flex flex-col gap-1.5 px-3 py-2">
          {pickable.map((candidate) => {
            const email = candidate.accountEmail ?? "";
            const title = candidate.summary?.trim() || candidate.providerCalendarId;
            const key = `${candidate.connectorAccountId}:${candidate.grantId ?? ""}:${candidate.providerCalendarId}`;
            return (
              <Button key={key} size="sm" variant="outline" onClick={() => void runtime.runPromise(setUp(l.owner, cache, candidate))}>
                {email !== "" && !title.toLowerCase().includes(email.toLowerCase()) ? `Link ${title} (${email})` : `Link ${title}`}
              </Button>
            );
          })}
        </div>
      ) : null}
      {hasActions ? (
        <div className="flex flex-wrap gap-2 p-2">
          {canStart && !inlineCheckSync ? <Button size="sm" variant={startVariant} onClick={() => void runtime.runPromise(setUp(l.owner, cache))}>{startLabel}</Button> : null}
          {canCancel ? <Button size="sm" variant="secondary" onClick={() => void link.send({ type: "cancel" })}>Cancel</Button> : null}
          {canPause ? <Button size="sm" variant="secondary" onClick={() => void runtime.runPromise(pauseShown(l, cache))}>Pause sync</Button> : null}
        </div>
      ) : null}
      {l.pause === "PauseConfirmed" ? <p className="px-4 text-sm text-muted-foreground">Paused</p> : l.pause === "PauseUnknown" ? <p className="px-4 text-sm text-muted-foreground">Pause unconfirmed</p> : null}
    </ListGroup>
  );
}
