(() => {
const P = window.AlphaProto;
const { ui } = P;
const { esc } = ui;

const TODAY = "2026-12-09"; // Wed Dec 9
const DAYS_21 = [
  { iso: "2026-12-06", dow: "Sun", num: 6, label: "Sun, Dec 6" },
  { iso: "2026-12-07", dow: "Mon", num: 7, label: "Mon, Dec 7" },
  { iso: "2026-12-08", dow: "Tue", num: 8, label: "Tue, Dec 8" },
  { iso: "2026-12-09", dow: "Wed", num: 9, label: "Wed, Dec 9" },
  { iso: "2026-12-10", dow: "Thu", num: 10, label: "Thu, Dec 10" },
  { iso: "2026-12-11", dow: "Fri", num: 11, label: "Fri, Dec 11" },
  { iso: "2026-12-12", dow: "Sat", num: 12, label: "Sat, Dec 12" },
  { iso: "2026-12-13", dow: "Sun", num: 13, label: "Sun, Dec 13" },
  { iso: "2026-12-14", dow: "Mon", num: 14, label: "Mon, Dec 14" },
  { iso: "2026-12-15", dow: "Tue", num: 15, label: "Tue, Dec 15" },
  { iso: "2026-12-16", dow: "Wed", num: 16, label: "Wed, Dec 16" },
  { iso: "2026-12-17", dow: "Thu", num: 17, label: "Thu, Dec 17" },
  { iso: "2026-12-18", dow: "Fri", num: 18, label: "Fri, Dec 18" },
  { iso: "2026-12-19", dow: "Sat", num: 19, label: "Sat, Dec 19" },
  { iso: "2026-12-20", dow: "Sun", num: 20, label: "Sun, Dec 20" },
  { iso: "2026-12-21", dow: "Mon", num: 21, label: "Mon, Dec 21" },
  { iso: "2026-12-22", dow: "Tue", num: 22, label: "Tue, Dec 22" },
  { iso: "2026-12-23", dow: "Wed", num: 23, label: "Wed, Dec 23" },
];

const WEEK_DAYS = DAYS_21.slice(0, 7);

function initialCalendarState() {
  return {
    layout: "Timeline", // "Timeline" | "Agenda"
    anchorDay: TODAY,
    monthOffset: 0, // 0 = Dec 2026, -1 = Nov 2026, +1 = Jan 2027
    monthDialogOpen: false,
    calendarsSheetOpen: false,
    searchOpen: false,
    searchQuery: "",
    searchOwner: null,
    selectedEventId: null,
    selectedReminderId: null,
    eventMenuOpen: false,
    reminderReview: null, // null | { kind: "Reopen" | "Reschedule", id }
    form: null, // null | draft object
    quickDrafts: new WeakMap(),
    quick: null,
    drafts: new WeakMap(),
    localOwner: {},
    pausedDeletion: null, // null | { id, title }
    accessDenied: false,
    partialPhone: false,
    loadFailed: false,
    rereading: false,
    googleLink: {
      status: "Connected", // "Connected" | "NotConnected" | "Paused" | "Checking" | "Choosing"
      account: "alex@company.com",
      syncedCalendar: "Work",
      candidates: ["Work", "Team Releases", "Personal"],
      notice: "",
    },
    calendars: [
      { id: "agent:alpha", name: "Alpha", group: "agent", account: "Resident agent", visible: true, readOnly: false },
      { id: "google:work", name: "Work", group: "google", account: "alex@company.com", visible: true, readOnly: false },
      { id: "google:holidays", name: "US Holidays", group: "google", account: "alex@company.com", visible: true, readOnly: true },
      { id: "phone:local", name: "Phone calendar", group: "phone", local: true, account: "This device", visible: true, readOnly: false },
    ],
    events: [
      {
        id: "ev-allday",
        title: "Alpha OS v0.5 Code Freeze",
        day: TODAY,
        allDay: true,
        startMin: 0,
        endMin: 1440,
        calendarId: "google:work",
        origin: "Google",
        location: "",
        videoLink: "",
        notes: "Release branch cut at 6:00 PM PT.",
        repeat: "Once",
        alert: "None",
        rsvp: "Going",
        awaitingAnswer: false,
        readOnly: false,
        unconfirmed: false,
        sourceNoteId: null,
        attendees: [],
      },
      {
        id: "ev-standup",
        title: "Hardware Standup",
        day: TODAY,
        allDay: false,
        startMin: 600, // 10:00 AM
        endMin: 630, // 10:30 AM
        calendarId: "google:work",
        origin: "Google",
        location: "Lab 3B, Palo Alto",
        videoLink: "meet.alpha.local/hw-standup",
        notes: "Bring EVT2 power rail measurements and camera ISP logs.",
        repeat: "Weekdays",
        alert: "10 min",
        rsvp: "Going",
        awaitingAnswer: false,
        readOnly: false,
        unconfirmed: false,
        sourceNoteId: "note-1",
        attendees: [
          { name: "Maya Lin", initials: "ML", role: "Organizer" },
          { name: "Sam Rivera", initials: "SR", role: "Going" },
          { name: "Devon Park", initials: "DP", role: "Maybe" },
        ],
      },
      {
        id: "ev-sync",
        title: "Design Review",
        day: TODAY,
        allDay: false,
        startMin: 615, // 10:15 AM (overlaps standup to show overlap lanes!)
        endMin: 675, // 11:15 AM
        calendarId: "agent:alpha",
        origin: "Alpha",
        location: "Studio Room 2",
        videoLink: "meet.alpha.local/design-rev",
        notes: "Walk through Calendar Timeline & Digest cards.",
        repeat: "Weekly",
        alert: "10 min",
        rsvp: "Going",
        awaitingAnswer: false,
        readOnly: false,
        unconfirmed: false,
        sourceNoteId: null,
        attendees: [
          { name: "Jordan Kim", initials: "JK", role: "Organizer" },
          { name: "Priya Nair", initials: "PN", role: "Invited" },
        ],
      },
      {
        id: "ev-invite",
        title: "Q1 Firmware Demo",
        day: TODAY,
        allDay: false,
        startMin: 840, // 2:00 PM
        endMin: 900, // 3:00 PM
        calendarId: "google:work",
        origin: "Google",
        location: "Main Auditorium",
        videoLink: "meet.alpha.local/q1-demo",
        notes: "Live walk-through of resident agent workflows.",
        repeat: "Once",
        alert: "10 min",
        rsvp: "Invited",
        awaitingAnswer: true,
        readOnly: false,
        unconfirmed: false,
        sourceNoteId: null,
        attendees: [
          { name: "Elena Vance", initials: "EV", role: "Organizer" },
          { name: "You", initials: "YO", role: "Invited" },
          { name: "Marcus Chen", initials: "MC", role: "Going" },
        ],
      },
      {
        id: "ev-dentist",
        title: "Dentist Checkup",
        day: TODAY,
        allDay: false,
        startMin: 990, // 4:30 PM
        endMin: 1050, // 5:30 PM
        calendarId: "phone:local",
        origin: "Phone",
        location: "420 Castro St, Mountain View",
        videoLink: "",
        notes: "Bring updated insurance card.",
        repeat: "Once",
        alert: "1 hour",
        rsvp: "Going",
        awaitingAnswer: false,
        readOnly: false,
        unconfirmed: false,
        sourceNoteId: null,
        attendees: [],
      },
      {
        id: "ev-tom-1",
        title: "Vendor Supply Review",
        day: "2026-12-10",
        allDay: false,
        startMin: 660, // 11:00 AM
        endMin: 720,
        calendarId: "google:work",
        origin: "Google",
        location: "Conference Room A",
        videoLink: "meet.alpha.local/supply",
        notes: "Confirm display glass lead times.",
        repeat: "Once",
        alert: "10 min",
        rsvp: "Going",
        awaitingAnswer: false,
        readOnly: false,
        unconfirmed: false,
        sourceNoteId: null,
        attendees: [{ name: "Maya Lin", initials: "ML", role: "Organizer" }],
      },
      {
        id: "ev-fri-1",
        title: "Team Lunch",
        day: "2026-12-11",
        allDay: false,
        startMin: 750, // 12:30 PM
        endMin: 810,
        calendarId: "phone:local",
        origin: "Phone",
        location: "Oren's Hummus",
        videoLink: "",
        notes: "Celebrate milestone sign-off.",
        repeat: "Once",
        alert: "At start",
        rsvp: "Going",
        awaitingAnswer: false,
        readOnly: false,
        unconfirmed: false,
        sourceNoteId: null,
        attendees: [],
      },
    ],
    calReminders: P.nativeSuite ? [] : [
      {
        id: "cal-rem-1",
        title: "Send EVT2 battery report",
        day: TODAY,
        dueMin: 540, // 9:00 AM (overdue at 9:48 AM!)
        overdue: true,
        done: false,
        snoozed: false,
        alert: "At start",
        notes: "Attach CSV from overnight thermal test.",
        history: ["Completed Mon, Dec 7 at 9:12 AM"],
      },
      {
        id: "cal-rem-2",
        title: "Pick up dry cleaning",
        day: TODAY,
        dueMin: 1080, // 6:00 PM
        overdue: false,
        done: false,
        snoozed: false,
        alert: "10 min",
        notes: "Ticket #418",
        history: [],
      },
    ],
    // assistant/calendar review proposal
    proposal: {
      id: "cal-prop-1",
      kind: "Change event", // "Add event" | "Change event" | "Delete an event" | "Answer an invitation"
      status: "Waiting", // "Waiting" | "Saved" | "Declined" | "Expired" | "Unavailable"
      nowSummary: "Design Review · Wed, Dec 9 · 10:15 AM – 11:15 AM",
      title: "Design Review",
      when: "Wed, Dec 9 · 1:00 PM – 2:00 PM PST",
      place: "Studio Room 2",
      guests: "Jordan Kim, Priya Nair",
      notes: "Moved to avoid overlap with Hardware Standup.",
      calendarName: "Alpha",
      scope: "This event",
      notifyGuests: false,
      incomplete: false,
      dismissed: false,
    },
    availability: null,
  };
}

function fmtMin(m) {
  const clamped = ((m % 1440) + 1440) % 1440;
  const h24 = Math.floor(clamped / 60);
  const min = clamped % 60;
  const ampm = h24 >= 12 ? "PM" : "AM";
  const h12 = h24 % 12 || 12;
  return `${h12}:${String(min).padStart(2, "0")} ${ampm}`;
}

function fmtHour(h) {
  if (h === 0) return "12 AM";
  if (h < 12) return `${h} AM`;
  if (h === 12) return "12 PM";
  return `${h - 12} PM`;
}

function dayMeta(iso) {
  return DAYS_21.find((d) => d.iso === iso) || { iso, dow: "Wed", num: 9, label: iso };
}

function dayHeading(iso) {
  const m = dayMeta(iso);
  if (iso === TODAY) return `Today · ${m.label}`;
  if (iso === "2026-12-10") return `Tomorrow · ${m.label}`;
  return m.label;
}

function calendarDay(iso, days) {
  const date = new Date(iso + "T00:00:00Z");
  date.setUTCDate(date.getUTCDate() + days);
  return date.toISOString().slice(0, 10);
}

function calendarStrip(first, count) {
  return Array.from({ length: count }, (_, offset) => {
    const iso = calendarDay(first, offset);
    const date = new Date(iso + "T00:00:00Z");
    return { iso, num: date.getUTCDate(), dow: date.toLocaleDateString("en-US", { weekday: "short", timeZone: "UTC" }) };
  });
}

function nativeStep(f, which, delta) {
  if (f.allDay || ![15, -15].includes(delta)) return null;
  const overnight = f.endMin >= 1440;
  if (which === "start") {
    const next = f.startMin + delta;
    if (!overnight && (next < 0 || next > 1410)) return null;
    const offset = Math.floor(next / 1440);
    return { day: calendarDay(f.day, offset), startMin: next - offset * 1440, endMin: f.endMin + delta - offset * 1440 };
  }
  if (which !== "end" || (delta > 0 ? !overnight && f.endMin >= 1425 : f.endMin <= f.startMin + 15)) return null;
  return { endMin: Math.max(f.startMin + 15, f.endMin + delta) };
}

function monthTitle(offset) {
  if (P.nativeSuite) return new Date(Date.UTC(2026, 11 + offset, 1)).toLocaleDateString("en-US", {
    timeZone: "UTC", month: "long", year: "numeric",
  });
  if (offset === -1) return "November 2026";
  if (offset === 1) return "January 2027";
  return "December";
}

function visibleEvents(cal) {
  const visibleIds = new Set(cal.calendars.filter((c) => c.visible).map((c) => c.id));
  return cal.events.filter((e) => visibleIds.has(e.calendarId));
}

// spec/app/calendar/index.md, "An event opens from the rows shown, with what it offers"
function ordinaryPhoneEvent(event) {
  return event.origin === "Phone" && event.repeat === "Once" && !event.awaitingAnswer && !event.unconfirmed;
}

function eventLabel(position) {
  return `Open event in position ${position}`;
}

function eventRowsReady(cal) {
  return !cal.loadFailed && !cal.rereading && !cal.partialPhone && !cal.accessDenied && !cal.pausedDeletion;
}

function eventAttrs(cal, event, position) {
  const attrs = { "data-id": event.id };
  if (!P.nativeSuite || !ordinaryPhoneEvent(event) || position > 999_999_999 || !eventRowsReady(cal) || cal.remindersIncomplete) return attrs;
  return { ...attrs, ...ui.native(eventLabel(position)), "data-event-position": position,
    ...actionAttrs('spec/app/calendar/index.md, "Story: Look at an event"', cal.searchOpen || cal.layout === "Agenda" ? "openFoundEvent" : "openEvent") };
}

P.captureEvent = (S, el) => {
  const cal = S.cal;
  const owner = P.reviewOwner(S);
  const position = Number(el.dataset.eventPosition);
  const page = el.closest(".view-layer");
  const list = el.closest(".screen-scroll");
  const matches = cal.events.filter(event => event.id === el.dataset.id);
  if (!P.nativeSuite || !owner || matches.length !== 1 || !page || !list || !Number.isInteger(position) ||
      position < 1 || position > 999_999_999 || el.dataset.nativeControl !== eventLabel(position)) return;
  const [event] = matches;
  const { anchorDay, monthOffset, layout, searchOpen, searchQuery, searchOwner, events } = cal;
  const record = JSON.stringify(event);
  const same = () => P.nativeSuite && S.view === "Calendar" && S.cal === cal && owner() && !S.confirmDialog &&
    !cal.form && !cal.quick && !cal.availability && !cal.selectedReminderId && !cal.reminderReview && !cal.eventMenuOpen &&
    !cal.monthDialogOpen && !cal.calendarsSheetOpen && eventRowsReady(cal) && P.datedReminders.confirmedReminders(S) &&
    cal.anchorDay === anchorDay && cal.monthOffset === monthOffset &&
    cal.layout === layout && cal.searchOpen === searchOpen && cal.searchQuery === searchQuery && cal.searchOwner === searchOwner &&
    cal.events === events && visibleEvents(cal).includes(event) && ordinaryPhoneEvent(event) && JSON.stringify(event) === record;
  const current = () => {
    if (!same() || cal.selectedEventId || !el.isConnected || el.disabled || el.dataset.id !== event.id ||
        page.dataset.protoId !== (searchOpen ? "view-calendar-search" : "view-calendar") || !page.contains(list) ||
        (searchOpen && page.querySelector('[data-input="cal-search"]')?.value !== searchQuery) ||
        list.querySelectorAll('[data-act="cal-open-event"],[data-act="cal-open-reminder"]')[position - 1] !== el) return false;
    const box = el.getBoundingClientRect();
    const clip = list.getBoundingClientRect();
    return box.height > 0 && box.width > 0 && box.top >= clip.top && box.bottom <= clip.bottom && box.left >= clip.left && box.right <= clip.right;
  };
  if (!current()) return;
  return {
    current,
    arrived: after => same() && !page.isConnected && cal.selectedEventId === event.id && after?.title === "Event details" &&
      after.page.dataset.protoId === "view-calendar-event" && after.page.dataset.id === event.id &&
      after.page.querySelector('[data-proto-id="cal-event-header"] h1')?.textContent === event.title &&
      after.controls.some(control => control.label === "Close event" && !control.disabled && control.el.dataset.act === "cal-close-detail"),
  };
};

// spec/app/calendar/index.md, "Story: See reminders among my events"
const reminderStory = 'spec/app/calendar/index.md, "Story: See reminders among my events"';
const dayStory = 'spec/app/calendar/index.md, "Story: Move through the days"';
const reopenStory = 'spec/app/calendar/reminderReopen.md, "Story: Review reopening the selected reminder without an alert"';
const reminderEditor = 'spec/app/calendar/editor.md, "Story: Write an event"';

function actionAttrs(story, action) {
  return P.nativeSuite ? { "data-story": story, "data-quint": action } : {};
}

function calendarRead(S) {
  const cal = S.cal;
  if (!P.nativeSuite) return cal;
  const { confirmedReminders, reminderNow, stamp, dueStamp } = P.datedReminders;
  const incomplete = !confirmedReminders(S);
  const now = stamp(reminderNow(S));
  const offset = S.view === "Home" ? 0 : cal.monthOffset;
  const from = new Date(Date.UTC(2026, 10 + offset, 1)).toISOString().slice(0, 10);
  const until = new Date(Date.UTC(2026, 13 + offset, 1)).toISOString().slice(0, 10);
  const rows = incomplete ? [] : S.rem.items.filter(r => r.revision > 0 && r.dueDate >= from && r.dueDate < until).map(r => {
    const due = dueStamp(r);
    const snoozed = !r.done && r.snoozedUntil > now;
    const overdue = !r.done && !snoozed && (r.dueTime ? due < now : r.dueDate < now.slice(0, 10));
    return {
      id: r.id, revision: r.revision, day: r.dueDate, dueMin: Number(due.slice(11, 13)) * 60 + Number(due.slice(14)),
      title: r.title, done: r.done, overdue, snoozedUntil: snoozed ? r.snoozedUntil : null,
      alert: r.alert, repeat: r.repeat, history: r.history || [],
    };
  });
  return { ...cal, calReminders: rows, remindersIncomplete: incomplete };
}

function emptyNotice(cal) {
  if (!P.nativeSuite) return "";
  if (cal.remindersIncomplete) return cal.accessDenied && cal.googleLink.status !== "Connected" ? "Not connected" : "Reminders unavailable";
  if (cal.partialPhone || cal.calendars.some(c => !c.visible)) return "Some events may be missing";
  return "";
}

function reminderDate(value) {
  return dayMeta(value.slice(0, 10)).label + " · " + fmtMin(Number(value.slice(11, 13)) * 60 + Number(value.slice(14)));
}

function reminderStatus(rem) {
  return rem.done ? "Completed" : rem.snoozedUntil ? "Snoozed" : rem.overdue ? "Overdue" : "Scheduled";
}

function reminderRow(r, search) {
  return ui.listRow({
    id: `cal-${search ? "sr" : "ag"}-rem-${r.id}`,
    title: esc(r.title),
    detail: (search ? dayMeta(r.day).label + " · " : "") + (P.nativeSuite
      ? `${reminderStatus(r)} · ${fmtMin(r.dueMin)} · Reminders`
      : `${r.overdue ? "Overdue · " : ""}Due ${fmtMin(r.dueMin)} · Reminders`),
    leading: `<span class="list-row-icon" style="color:var(${r.overdue ? "--destructive" : "--warn"})">${ui.icon("bell", "ico-sm")}</span>`,
    trailing: ui.icon("chevronRight", "ico-sm"),
    act: "cal-open-reminder",
    attrs: { "data-id": r.id, "data-revision": r.revision, ...actionAttrs(reminderStory, "openReminder") },
  });
}

function layoutOverlaps(items) {
  const sorted = [...items].sort((a, b) => a.startMin - b.startMin || a.endMin - b.endMin);
  const cols = [];
  const placed = sorted.map((ev) => {
    let col = 0;
    while (cols[col] !== undefined && cols[col] > ev.startMin) col++;
    cols[col] = ev.endMin;
    return { ev, col };
  });
  return placed.map((p) => {
    const overlapping = placed.filter((o) => o.ev.startMin < p.ev.endMin && o.ev.endMin > p.ev.startMin);
    const totalCols = Math.max(1, ...overlapping.map((o) => o.col + 1));
    return { ...p, totalCols };
  });
}

function renderTimeline(cal) {
  const day = cal.anchorDay;
  const evs = visibleEvents(cal).filter((e) => e.day === day);
  const allDay = evs.filter((e) => e.allDay);
  const timed = evs.filter((e) => !e.allDay);
  const rems = cal.calReminders.filter((r) => r.day === day && (P.nativeSuite || !r.done));

  const combined = [
    ...timed.map((e) => ({
      id: e.id,
      event: e,
      kind: "event",
      title: e.title,
      startMin: e.startMin,
      endMin: Math.max(e.startMin + 30, e.endMin),
      sub: e.location || fmtMin(e.startMin),
      cls: e.origin === "Phone" ? "phone" : e.origin === "Google" ? "google" : "",
    })),
    ...rems.map((r) => ({
      id: r.id,
      kind: "reminder",
      title: r.title,
      revision: r.revision,
      startMin: r.dueMin,
      endMin: r.dueMin + (P.nativeSuite ? 50 : 30),
      sub: P.nativeSuite ? `${reminderStatus(r)} · ${fmtMin(r.dueMin)}` : r.overdue ? `Overdue · ${fmtMin(r.dueMin)}` : `Due ${fmtMin(r.dueMin)}`,
      cls: r.overdue ? "overdue" : "reminder",
    })),
  ];

  const startHour = Math.min(7, ...combined.map((i) => Math.floor(i.startMin / 60)));
  const endHour = Math.max(23, ...combined.map((i) => Math.ceil(i.endMin / 60)));
  const hours = [];
  for (let h = startHour; h < endHour; h++) hours.push(h);
  const pxPerHour = 80;
  const totalHeight = hours.length * pxPerHour;
  const placed = layoutOverlaps(combined);
  const nowMin = 9 * 60 + 48; // 9:48 AM
  const nowTop = ((nowMin - startHour * 60) / 60) * pxPerHour;

  return `${allDay.length ? `<div class="cal-allday-strip" data-keep-scroll data-proto-id="cal-allday-strip">
      <span class="prod-meta">All day</span>
      ${allDay.map((e, index) => `<button type="button" class="cal-allday-pill" data-act="cal-open-event"${ui.attrStr(eventAttrs(cal, e, index + 1))} data-proto-id="cal-allday-${esc(e.id)}">${esc(e.title)}</button>`).join("")}
    </div>` : ""}
    ${combined.length === 0 && allDay.length === 0 ? `<div class="prod-stack" style="padding-top:1rem">${ui.emptyState({
      id: "cal-day-empty",
      icon: "calendarDays",
      title: emptyNotice(cal) || (day === TODAY ? "Nothing scheduled today" : "Free all day"),
      detail: emptyNotice(cal) ? "" : "Tap + to add an event or reminder.",
      action: cal.canStart ? ui.button({ label: "New event", size: "sm", icon: "plus", act: "cal-new-form", id: "cal-day-empty-add" }) : "",
    })}</div>` : ""}
    <div class="cal-timeline" data-proto-id="cal-timeline">
      <div class="cal-hours-col">
        ${hours.map((h) => `<div class="cal-hour-label">${esc(fmtHour(h))}</div>`).join("")}
      </div>
      <div class="cal-grid-col" style="height:${totalHeight}px">
        ${hours.map((hour) => {
          if (!cal.canStart || hour >= 24 || (!P.nativeSuite && !eventRowsReady(cal))
            || combined.some((event) => event.startMin < (hour + 1) * 60 && event.endMin > hour * 60)) {
            return '<div class="cal-hour-line"></div>';
          }
          const label = "New event at " + (P.nativeSuite ? `${String(hour).padStart(2, "0")}:00` : fmtHour(hour));
          return `<button type="button" class="cal-hour-line" aria-label="${label}" data-native-control="${label}" data-act="cal-new-form"
            data-story='spec/app/calendar/editor.md, "Story: Write an event"' data-quint="newEvent"
            data-hour="${hour}" data-day="${day}" data-proto-id="cal-hour-${hour}"></button>`;
        }).join("")}
        ${day === TODAY ? `<div class="cal-now-line" style="top:${nowTop.toFixed(1)}px" aria-label="Current time 9:48 AM"></div>` : ""}
        ${placed.map(({ ev, col, totalCols }, index) => {
          const top = ((ev.startMin - startHour * 60) / 60) * pxPerHour;
          const durMin = ev.endMin - ev.startMin;
          const height = Math.max(38, (durMin / 60) * pxPerHour - 2);
          const compact = durMin <= 30 ? " compact" : "";
          const widthPct = 100 / totalCols;
          const leftPct = col * widthPct;
          const label = P.nativeSuite && ev.kind === "reminder"
            ? `${ev.title} · Reminder · ${ev.sub}`
            : `${ev.title} · ${fmtMin(ev.startMin)} – ${fmtMin(ev.endMin)} · ${ev.sub}`;
          const act = ev.kind === "reminder" ? "cal-open-reminder" : "cal-open-event";
          const attrs = ev.kind === "event" ? eventAttrs(cal, ev.event, allDay.length + index + 1)
            : { "data-id": ev.id, "data-revision": ev.revision, ...actionAttrs(reminderStory, "openReminder") };
          return `<button type="button" class="cal-event-block ${ev.cls}${compact}" aria-label="${esc(label)}" data-act="${act}"${ui.attrStr(attrs)} data-proto-id="cal-block-${esc(ev.id)}" style="top:${top.toFixed(1)}px;height:${height.toFixed(1)}px;left:calc(${leftPct.toFixed(2)}% + 2px);width:calc(${widthPct.toFixed(2)}% - 4px)">
            <span class="cal-event-title">${esc(ev.title)}</span>
            <span class="cal-event-sub">${esc(ev.sub)}</span>
          </button>`;
        }).join("")}
      </div>
    </div>`;
}

function renderAgenda(cal) {
  const last = new Date(Date.UTC(2026, 13, 0));
  const through = P.nativeSuite ? last.toLocaleDateString("en-US", { timeZone: "UTC", dateStyle: "medium" }) : "Dec 23, 2026";
  const inRange = day => day >= TODAY && (!P.nativeSuite || day <= last.toISOString().slice(0, 10));
  const evs = visibleEvents(cal).filter(e => inRange(e.day));
  const rems = cal.calReminders.filter(r => (P.nativeSuite || !r.done) && inRange(r.day));
  const byDay = new Map();
  for (const e of evs) {
    if (!byDay.has(e.day)) byDay.set(e.day, []);
    byDay.get(e.day).push({ kind: "event", sort: e.allDay ? -1 : e.startMin, item: e });
  }
  for (const r of rems) {
    if (!byDay.has(r.day)) byDay.set(r.day, []);
    byDay.get(r.day).push({ kind: "reminder", sort: r.dueMin, item: r });
  }
  const days = [...byDay.keys()].sort();
  if (days.length === 0) {
    return `<div class="prod-stack" style="padding-top:1rem">${ui.emptyState({
      id: "cal-agenda-empty",
      icon: "calendar",
      title: emptyNotice(cal) || "No upcoming events",
      detail: `Through ${through}`,
      action: cal.canStart ? ui.button({ label: "New event", size: "sm", icon: "plus", act: "cal-new-form", id: "cal-agenda-empty-add" }) : "",
    })}</div>`;
  }
  let position = 0;
  return `<div class="prod-stack" style="padding-top:0.5rem" data-proto-id="cal-agenda-list">
    ${days.map((d) => {
      const entries = byDay.get(d).sort((a, b) => a.sort - b.sort);
      return ui.listGroup({
        id: `cal-agenda-day-${d}`,
        heading: dayHeading(d),
        rows: entries.map((entry) => {
          position++;
          if (entry.kind === "reminder") return reminderRow(entry.item, false);
          const e = entry.item;
          const when = e.allDay ? "All day" : `${fmtMin(e.startMin)} – ${fmtMin(e.endMin)}`;
          return ui.listRow({
            id: `cal-ag-ev-${e.id}`,
            title: esc(e.title),
            detail: `${when}${e.location ? ` · ${e.location}` : ""} · ${e.origin}`,
            leading: `<span class="list-row-icon">${ui.icon("calendar", "ico-sm")}</span>`,
            trailing: e.awaitingAnswer ? `<span class="prod-pill warn">Invited</span>` : ui.icon("chevronRight", "ico-sm"),
            act: "cal-open-event",
            attrs: eventAttrs(cal, e, position),
          });
        }),
      });
    }).join("")}
    <p class="prod-muted" style="text-align:center;padding:0.5rem 0">Through ${through}</p>
  </div>`;
}

function renderEventDetail(cal, ev) {
  const calendar = cal.calendars.find((c) => c.id === ev.calendarId);
  const when = ev.allDay ? `${dayMeta(ev.day).label} · All day` : `${dayMeta(ev.day).label} · ${fmtMin(ev.startMin)} – ${fmtMin(ev.endMin)}`;
  const isRecurring = ev.repeat && ev.repeat !== "Once";

  return `<div class="view-layer" data-alpha-view="Calendar" data-proto-id="view-calendar-event" data-id="${esc(ev.id)}" data-native-title="Event details">
    ${ui.header({
      title: ev.title,
      detail: true,
      back: true,
      backAct: "cal-close-detail",
      backLabel: P.nativeSuite ? "Close event" : "Back",
      backAttrs: !cal.eventMenuOpen && ui.native("Close event"),
      id: "cal-event-header",
      actions: (P.nativeSuite && cal.canStart && !ev.readOnly && !cal.eventMenuOpen ? ui.iconBtn({
        icon: "pencil", ariaLabel: "Edit event", act: "cal-edit-event",
        attrs: { "data-id": ev.id, ...ui.native(ordinaryPhoneEvent(ev) && "Edit event") }, id: "cal-edit-event",
      }) : "") + ui.iconBtn({ icon: "more", ariaLabel: "Event options", act: "cal-event-menu-toggle", id: "cal-event-menu-btn" }),
    })}
    <div class="screen-scroll">
      <div class="prod-stack">
        ${cal.eventMenuOpen ? `<div class="prod-menu-box" data-proto-id="cal-event-menu">
          ${cal.canStart && !ev.readOnly ? ui.listRow({ title: "Edit", leading: ui.icon("pencil", "ico-sm"), act: "cal-edit-event", attrs: { "data-id": ev.id }, id: "cal-menu-edit" }) : ""}
          ${!ev.readOnly && !isRecurring ? ui.listRow({ title: "Delete", leading: ui.icon("trash", "ico-sm"), act: "cal-delete-ask", attrs: { "data-id": ev.id, "data-scope": "single" }, id: "cal-menu-delete" }) : ""}
          ${!ev.readOnly && isRecurring ? [
            ui.listRow({ title: "Delete this one", leading: ui.icon("trash", "ico-sm"), act: "cal-delete-ask", attrs: { "data-id": ev.id, "data-scope": "This event" }, id: "cal-menu-del-one" }),
            ui.listRow({ title: "Delete this and following", leading: ui.icon("trash", "ico-sm"), act: "cal-delete-ask", attrs: { "data-id": ev.id, "data-scope": "This and following" }, id: "cal-menu-del-follow" }),
            ui.listRow({ title: "Delete the series", leading: ui.icon("trash", "ico-sm"), act: "cal-delete-ask", attrs: { "data-id": ev.id, "data-scope": "The series" }, id: "cal-menu-del-series" }),
          ].join("") : ""}
        </div>` : ""}

        ${ev.readOnly ? ui.alert({ variant: "info", text: "Read-only calendar", id: "cal-ev-readonly" }) : ""}
        ${ev.unconfirmed ? ui.alert({ variant: "warn", text: "Unconfirmed — last change has not been verified yet.", id: "cal-ev-unconfirmed" }) : ""}
        ${cal.rereading ? `<div class="prod-row prod-muted" data-proto-id="cal-ev-rereading"><span class="spinner"></span>Rereading event…</div>` : ""}

        ${ui.listGroup({
          id: "cal-ev-facts",
          rows: [
            ui.listRow({ title: esc(when), detail: isRecurring ? `Repeats ${ev.repeat}` : "Does not repeat", leading: ui.icon("clock", "ico-sm"), id: "cal-ev-when" }),
            ui.listRow({ title: esc(calendar ? calendar.name : ev.origin), detail: esc(calendar ? calendar.account : ev.origin), leading: ui.icon("calendar", "ico-sm"), id: "cal-ev-origin" }),
            ev.location ? ui.listRow({
              title: esc(ev.location),
              detail: `Open ${ev.location} in Maps`,
              leading: ui.icon("maps", "ico-sm"),
              trailing: ui.icon("chevronRight", "ico-sm"),
              act: "cal-open-maps",
              attrs: { "data-place": ev.location, "data-screen-label": "Open location in Maps" },
              id: "cal-ev-location",
            }) : "",
            ev.videoLink ? ui.listRow({
              title: "Join video call",
              detail: esc(ev.videoLink),
              leading: ui.icon("video", "ico-sm"),
              trailing: ui.button({ label: "Join", size: "sm", act: "cal-join-video", attrs: { "data-link": ev.videoLink }, id: "cal-ev-join" }),
              id: "cal-ev-video",
            }) : "",
            ev.sourceNoteId ? ui.listRow({
              title: "From note",
              detail: "Open linked note",
              leading: ui.icon("notes", "ico-sm"),
              trailing: ui.icon("chevronRight", "ico-sm"),
              act: "cal-open-source-note",
              attrs: { "data-note": ev.sourceNoteId },
              id: "cal-ev-from-note",
            }) : "",
            ev.alert && ev.alert !== "None" ? ui.listRow({ title: `Alert ${ev.alert === "At start" ? "at start" : `${ev.alert} before`}`, leading: ui.icon("bell", "ico-sm"), id: "cal-ev-alert" }) : "",
          ].filter(Boolean),
        })}

        ${ev.attendees.length > 0 ? `<div class="prod-inline-panel" data-proto-id="cal-ev-rsvp" data-screen-withheld>
          <div class="prod-row-between">
            <strong style="font-size:var(--text-sm)">Your reply</strong>
            <span class="prod-meta">${esc(ev.rsvp)}</span>
          </div>
          <div class="prod-row">
            ${["Going", "Maybe", "No"].map((opt) => ui.chip({
              label: opt,
              active: ev.rsvp === opt,
              act: "cal-rsvp",
              attrs: { "data-id": ev.id, "data-rsvp": opt },
              id: `cal-rsvp-${opt.toLowerCase()}`,
            })).join("")}
          </div>
        </div>` : ""}

        ${ev.attendees.length > 0 ? `<section class="list-section" data-proto-id="cal-ev-people">
          <h2 class="list-heading">People (${ev.attendees.length})</h2>
          <div class="prod-inline-panel">
            ${ev.attendees.map((p, idx) => `<div class="cal-person-row" data-proto-id="cal-person-${idx}">
              <span class="cal-person-badge">${esc(p.initials)}</span>
              <span style="flex:1;min-width:0;font-size:var(--text-sm)">${esc(p.name)}</span>
              <span class="prod-meta">${esc(p.role)}</span>
            </div>`).join("")}
          </div>
        </section>` : ""}

        ${ev.notes ? ui.card({ title: "Notes", body: `<p class="prod-muted" style="margin:0;color:var(--foreground)">${esc(ev.notes)}</p>`, id: "cal-ev-notes" }) : ""}

        <div class="prod-wrap" data-proto-id="cal-ev-external">
          ${ev.origin === "Google"
            ? ui.button({ label: "Open in Google Calendar", variant: "secondary", size: "sm", icon: "external", act: "toast-msg", attrs: { "data-text": "Opened in Google Calendar" }, id: "cal-open-google" })
            : ui.button({ label: "Open in Android Calendar", variant: "secondary", size: "sm", icon: "external", act: "toast-msg", attrs: { "data-text": "Opened in Android Calendar" }, id: "cal-open-android" })}
        </div>
      </div>
    </div>
  </div>`;
}

// spec/app/calendar/editor.md, "A private quick reminder is sent once, then checked by its own identity"
const quickAlerts = ["At due time", "10 minutes before", "30 minutes before", "1 hour before"];
const quickRepeats = ["None", "Daily", "Weekly", "Monthly"];
const quickZone = "America/Los_Angeles";
function quickOwner(S) {
  return P.nativeSuite && P.datedReminders.confirmedReminders(S) && draftOwner(S) === S.account.records
    ? S.account.records : null;
}

function validAlert(S, due, alert) {
  const time = Date.parse(due + "Z");
  const lead = alert === "1 hour before" ? 60 : parseInt(alert, 10) || 0;
  if (!Number.isFinite(time) || P.datedReminders.stamp(time) !== due ||
      time - lead * 60000 <= P.datedReminders.reminderNow(S)) return false;
  // The prototype phone is set to Pacific time. Reject both missing and repeated wall minutes.
  const clock = new Intl.DateTimeFormat("en-US", { timeZone: quickZone, hourCycle: "h23",
    year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit" });
  return [7, 8].filter(offset => {
    const fields = Object.fromEntries(clock.formatToParts(time + offset * 3600000).map(p => [p.type, p.value]));
    return `${fields.year}-${fields.month}-${fields.day}T${fields.hour}:${fields.minute}` === due;
  }).length === 1;
}

function currentQuick(S, el) {
  const q = S.cal.quick;
  if (!q || S.view !== "Calendar" || document.hidden || S.cal.form || S.cal.availability ||
      !q.current() || q.owner !== quickOwner(S) || q.visit !== Number(el.dataset.visit) ||
      S.cal.quickDrafts.get(q.owner) !== q.kept) return;
  return q;
}

function quickBack(cal) {
  const q = cal.quick;
  if (q?.discard) q.discard = false;
  else if (q?.review) q.review = false;
  else cal.quick = null;
  if (cal.quick) q.visit = ++reminderAttempt;
}

function quickEdit(S, el, patch) {
  const q = currentQuick(S, el);
  if (!q || q.discard || q.review || q.fields.pending) return;
  q.error = "";
  q.fields = q.kept = { ...q.fields, ...patch };
  S.cal.quickDrafts.set(q.owner, q.kept);
}

function quickAction(S, el, ctx) {
  const q = currentQuick(S, el);
  if (!q) return;
  const cal = S.cal;
  const f = q.fields;
  const op = el.dataset.op;
  if (op === "back") return quickBack(cal);
  if (op === "discard" && q.kept && !q.review && !q.discard) {
    q.discard = true;
    q.visit = ++reminderAttempt;
    return;
  }
  if (q.discard) {
    if (op === "remove") {
      cal.quickDrafts.delete(q.owner);
      cal.quick = null;
    }
    return;
  }
  if (!q.review && !f.pending) {
    if (op === "repeat") return quickEdit(S, el, { repeat: quickRepeats[(quickRepeats.indexOf(f.repeat) + 1) % quickRepeats.length] });
    if (op === "lead") return quickEdit(S, el, { alert: quickAlerts[(quickAlerts.indexOf(f.alert) + 1) % quickAlerts.length] });
  }
  if (!q.kept || op !== (f.pending ? "check" : q.review ? "create" : "review")) return;
  if (!f.pending && (!f.title.trim() || f.title.trim() !== f.title || f.title.length > 240 ||
      !validAlert(S, f.dueDate + "T" + f.dueTime, f.alert))) {
    q.error = "Check the title, date and future alert.";
    q.review = false;
    return;
  }
  q.visit = ++reminderAttempt;
  if (op === "review") {
    q.review = true;
    return;
  }
  if (op === "create") {
    q.review = false;
    q.fields = q.kept = { ...f, pending: true };
    cal.quickDrafts.set(q.owner, q.kept);
    if (!S.rem.items.some(row => row.id === f.id) && S.scenario !== "calendar-reminder-missing") {
      S.rem.items.unshift({ ...f, notes: "", listId: "default", priority: "None", flagged: false, done: false,
        overdue: false, snoozed: false, createdOrder: S.rem.items.length + 1, revision: 1 });
    }
    if (["calendar-reminder-lost", "calendar-reminder-missing"].includes(S.scenario)) {
      q.error = "Couldn’t verify this reminder. Check again or open Reminders.";
      return;
    }
  }
  const rows = S.rem.items.filter(row => row.id === f.id);
  const saved = rows[0];
  if (rows.length !== 1 || saved.revision !== 1 || saved.done || saved.notes || saved.listId !== "default" ||
      ["title", "dueDate", "dueTime", "repeat", "alert"].some(key => saved[key] !== f[key])) {
    q.error = "Couldn’t verify this reminder. Check again or open Reminders.";
    return;
  }
  cal.quickDrafts.delete(q.owner);
  cal.quick = null;
  ctx.showToast("Reminder saved.");
}

function renderQuick(q) {
  const f = q.fields;
  const title = q.discard ? "Discard reminder draft?" : f.pending ? "Check pending reminder"
    : q.review ? "Review reminder" : "New reminder";
  const button = (op, label, variant = "secondary", attrs = {}) => ui.button({
    label, variant, full: true, act: "cal-quick", id: "cal-quick-" + op, disabled: op === "review" && !q.kept,
    attrs: { "data-visit": q.visit, "data-op": op, ...attrs },
  });
  const field = (key, label, type) => `<div class="prod-field-group">
    <label class="prod-field-label" for="quick-${key}">${label}</label>
    <input id="quick-${key}" class="field" type="${type}" maxlength="240" data-input="cal-quick-field"
      data-field="${key}" data-visit="${q.visit}" data-proto-id="cal-quick-${key}" value="${esc(f[key])}">
  </div>`;
  const repeat = f.repeat === "None" ? "Once" : f.repeat;
  return `<div class="view-layer" data-alpha-view="Calendar" data-screen-withheld data-proto-id="cal-quick-page">
    ${ui.header({ title, detail: true, id: "cal-quick-header" })}
    <div class="screen-scroll"><div class="prod-stack">
      ${q.discard ? `
        <p>${f.pending ? "The reminder may already be saved. Discard removes only this phone draft." : "This removes the draft kept on this phone."}</p>
        ${button("remove", "Discard draft", "destructive", actionAttrs(reminderEditor, "discard"))}` : `
        <p class="prod-field-label">Default Reminders list · ${quickZone}</p>
        ${f.pending || q.review ? ui.listGroup({ id: "cal-quick-summary", rows: [
          ui.listRow({ title: esc(f.title), detail: esc(f.dueDate + " · " + f.dueTime) }),
          ui.listRow({ title: repeat, detail: f.alert }),
        ] }) : `
          ${field("title", "Title", "text")}
          ${field("dueDate", "Date", "date")}
          ${field("dueTime", "Time", "time")}
          ${button("repeat", "Repeat · " + repeat)}
          ${button("lead", "Alert · " + f.alert)}
          <p class="prod-field-label">Add notes later in Reminders.</p>`}
        ${f.pending ? `<p>Check looks for this reminder without sending again.</p>${button("check", "Check in Reminders", "primary")}`
          : q.review ? button("create", "Create reminder", "primary", actionAttrs(reminderEditor, "saveReminder"))
          : button("review", "Review reminder", "primary")}
        ${q.kept && !q.review ? button("discard", "Discard draft", "ghost", actionAttrs(reminderEditor, "askDiscard")) : ""}`}
      ${q.error ? ui.alert({ text: q.error, variant: "warn", id: "cal-quick-error" }) : ""}
      ${button("back", q.review || q.discard ? "Cancel" : "Back to calendar")}
    </div></div>
  </div>`;
}

function clearReminder(cal) {
  cal.selectedReminderId = null;
  cal.selectedReminderRevision = null;
  cal.selectedReminderOwner = null;
  cal.reminderReview = null;
}

function selectedReminder(S, id) {
  const cal = S.cal;
  if (S.view !== "Calendar" || cal.selectedReminderId !== id || cal.selectedReminderOwner !== S.account.records ||
    !P.datedReminders.confirmedReminders(S) || cal.form || cal.selectedEventId || cal.searchOpen || cal.availability) return;
  return S.rem.items.find(r => r.id === id && r.revision > 0 && r.revision === cal.selectedReminderRevision);
}

// spec/app/calendar/reminderReopen.md, "Story: Review reopening the selected reminder without an alert"
let reminderAttempt = 0;
function reviewReminder(S, id, kind) {
  if (!P.nativeSuite) {
    S.cal.reminderReview = { kind, id };
    return;
  }
  const item = selectedReminder(S, id);
  if (!item || S.cal.reminderReview || S.cal.quick || (kind === "Complete" ? item.done : !item.done || item.repeat !== "None")) return;
  const { reminderNow, dueStamp, stamp } = P.datedReminders;
  const now = reminderNow(S);
  const original = dueStamp(item);
  const due = kind !== "Reopen" ? original
    : Date.parse(original + "Z") > now ? original : stamp(Math.ceil(now / 60000 + 1) * 60000);
  S.cal.reminderReview = { kind, id, revision: item.revision, original, due, editing: kind === "Reschedule", attempt: ++reminderAttempt };
}

// spec/app/calendar/editor.md, "Moving a completed reminder keeps its edited draft on screen until the owner approves rescheduling"
function cancelReminderReview(cal) {
  if (P.nativeSuite && cal.reminderReview?.kind === "Undo") return clearReminder(cal);
  if (P.nativeSuite && cal.reminderReview?.kind === "Reschedule" && !cal.reminderReview.editing) {
    cal.reminderReview.editing = true;
    cal.reminderReview.attempt = ++reminderAttempt;
  } else cal.reminderReview = null;
}

// spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
function completionPage(review, rem) {
  const undo = review.kind === "Undo";
  const story = 'spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"';
  const attrs = { "data-id": rem.id, "data-attempt": review.attempt };
  return `<div class="view-layer" data-alpha-view="Calendar" data-proto-id="view-calendar-reminder" data-screen-withheld>
    ${ui.header({ title: undo ? "Reminder completed" : "Complete this reminder?", detail: true, id: "cal-complete-header" })}
    <div class="screen-scroll"><div class="prod-stack" data-proto-id="cal-completion-review">
      ${ui.listGroup({ rows: [
        ui.listRow({ title: esc(rem.title), detail: "Original due time · " + reminderDate(review.original) }),
        ui.listRow({ title: "Phone time", detail: quickZone }),
      ] })}
      ${rem.repeat !== "None" ? "<p>Only this occurrence is completed. The next reminder stays active.</p>" : ""}
      ${ui.button({ label: undo ? "Undo completion" : "Mark complete", act: "cal-rem-confirm", full: true,
        attrs: { ...attrs, ...(!undo ? actionAttrs(story, "toggleComplete") : {}) }, id: "cal-complete-confirm" })}
      ${ui.button({ label: undo ? "Done" : "Cancel", act: "cal-rem-review-cancel",
        variant: "secondary", full: true, id: "cal-complete-close" })}
    </div></div>
  </div>`;
}

function confirmReminder(S, el, ctx) {
  const review = S.cal.reminderReview;
  if (!P.nativeSuite || !review || review.id !== el.dataset.id || review.attempt !== Number(el.dataset.attempt)) return;
  const { reminderNow, dueStamp, updateReminder } = P.datedReminders;
  const item = selectedReminder(S, review.id);
  if (review.kind === "Complete" || review.kind === "Undo") {
    if (!item || item.revision !== review.revision || document.hidden) return;
    if (review.kind === "Undo") {
      const elapsed = Date.now() - review.started;
      if (elapsed >= 0 && elapsed < 5000) review.undo();
      clearReminder(S.cal);
      return;
    }
    if (item.done || review.original !== dueStamp(item)) return;
    let undo;
    P.datedReminders.toggleReminder(S, item, { showToast: (_text, _label, restore) => { undo = restore; } });
    const held = { ...review, kind: "Undo", revision: item.revision, undo, started: Date.now(), attempt: ++reminderAttempt };
    S.cal.reminderReview = held;
    setTimeout(() => {
      if (S.cal.reminderReview === held) {
        clearReminder(S.cal);
        ctx.render();
      }
    }, 5000);
    return;
  }
  const reopen = review.kind === "Reopen";
  const due = Date.parse(review.due + "Z");
  if (!item || review.revision !== item.revision || review.original !== dueStamp(item) ||
    !item.done || item.repeat !== "None" || !Number.isFinite(due) ||
    (!reopen && (review.original === review.due || !validAlert(S, review.due, item.alert))) ||
    P.datedReminders.stamp(due) !== review.due || due <= reminderNow(S)) {
    if (!review.editing) cancelReminderReview(S.cal);
    ctx.showToast("Review this reminder again");
    return;
  }
  if (review.editing) {
    review.editing = false;
    review.attempt = ++reminderAttempt;
    return;
  }
  S.cal.reminderReview = null;
  updateReminder(S, item, {
    dueDate: review.due.slice(0, 10), dueTime: review.due.slice(11),
    done: false, overdue: false, alert: reopen ? "No alert" : item.alert, snoozed: false, snoozedUntil: null,
  });
  if (!reopen) clearReminder(S.cal);
  ctx.showToast(reopen ? "Reminder reopened" : "Rescheduled");
}

function renderReminderDetail(cal, rem) {
  const review = cal.reminderReview;
  if (P.nativeSuite && (review?.kind === "Complete" || review?.kind === "Undo")) return completionPage(review, rem);
  const alertCaption = P.nativeSuite ? rem.alert : rem.alert === "None" ? "No alert" : rem.alert === "At start" ? "Alert at start" : `Alert ${rem.alert} before`;
  return `<div class="view-layer" data-alpha-view="Calendar" data-proto-id="view-calendar-reminder"${P.nativeSuite ? ' data-native-title="Reminder"' : ""}>
    ${ui.header({
      title: rem.title,
      detail: true,
      back: true,
      backAct: "cal-close-detail",
      backLabel: P.nativeSuite ? "Back to calendar" : "Back",
      backAttrs: !review && { ...ui.native("Back to calendar"), ...actionAttrs(reminderStory, "closeReminder") },
      id: "cal-rem-header",
      actions: P.nativeSuite ? "" : ui.iconBtn({ icon: "trash", ariaLabel: "Delete reminder", act: "cal-rem-delete", attrs: { "data-id": rem.id }, id: "cal-rem-delete-btn" }),
    })}
    <div class="screen-scroll">
      <div class="prod-stack">
        ${ui.listGroup({
          id: "cal-rem-info",
          rows: [
            ui.listRow({ title: `Due ${dayMeta(rem.day).label} · ${fmtMin(rem.dueMin)}`, detail: reminderStatus(rem), leading: ui.icon("bell", "ico-sm"), id: "cal-rem-due" }),
            ui.listRow({ title: "Reminders", detail: esc(alertCaption), leading: ui.icon("reminders", "ico-sm"), id: "cal-rem-source" }),
            rem.snoozedUntil ? ui.listRow({ title: "Snoozed until", detail: reminderDate(rem.snoozedUntil), id: "cal-rem-until" }) : "",
            rem.repeat && rem.repeat !== "None" ? ui.listRow({ title: "Repeat", detail: esc(rem.repeat) }) : "",
          ],
        })}

        <div class="prod-row" data-proto-id="cal-rem-actions">
          ${P.nativeSuite && rem.done && rem.repeat !== "None" ? "" : rem.done
            ? ui.button({ label: "Reopen", variant: "primary", act: "cal-rem-ask-reopen", attrs: { "data-id": rem.id, ...actionAttrs(reopenStory, "offer") }, id: "cal-rem-reopen", full: true })
            : ui.button({ label: P.nativeSuite ? "Complete reminder" : "Done", variant: "primary", icon: "check", act: "cal-rem-done", attrs: { "data-id": rem.id }, id: "cal-rem-done", full: true })}
          ${!rem.done && rem.alert !== "No alert" ? ui.button({ label: "10 min", variant: "secondary", icon: "clock", act: "cal-rem-snooze", attrs: { "data-id": rem.id, ...actionAttrs('spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"', "snoozeFromCalendar") }, id: "cal-rem-snooze" }) : ""}
          ${P.nativeSuite && (!rem.done || rem.repeat !== "None") ? "" : ui.button({ label: "Reschedule", variant: "secondary", act: "cal-rem-ask-reschedule", attrs: { "data-id": rem.id }, id: "cal-rem-reschedule" })}
        </div>

        ${rem.notes ? ui.card({ title: "Notes", body: `<p style="margin:0;font-size:var(--text-sm)">${esc(rem.notes)}</p>`, id: "cal-rem-notes" }) : ""}

        ${rem.history.length ? ui.listGroup({
          id: "cal-rem-history",
          heading: "Completion history",
          rows: rem.history.map((h, i) => ui.listRow({
            title: P.nativeSuite ? "Completed " + reminderDate(h.completed) : esc(h),
            detail: P.nativeSuite ? "Due " + reminderDate(h.due) + (h.skipped ? " · Skipped dates " + h.skipped : "") : "",
            leading: ui.icon("checkCircle", "ico-sm"), id: `cal-rem-hist-${i}`,
          })),
        }) : ""}
      </div>
    </div>
    ${cal.reminderReview ? (P.nativeSuite ? "<div data-screen-withheld>" : "") + ui.sheet({
      id: "cal-rem-review-sheet",
      title: review.editing ? "Reschedule" : review.kind === "Reopen" ? "Reopen?" : "Reschedule?",
      body: review.editing ? `<label class="prod-field-label">Due
        <input class="field" type="datetime-local" data-input="cal-rem-time" data-proto-id="cal-rem-time"
          data-attempt="${review.attempt}" value="${esc(review.due)}">
      </label>` : "",
      description: review.editing ? rem.title : P.nativeSuite
        ? `${rem.title} · ${reminderDate(review.due)} · ${review.kind === "Reopen" ? "No alert" : rem.alert}`
        : cal.reminderReview.kind === "Reopen"
        ? "Reopening puts this reminder back on today's schedule."
        : "Move this reminder to tomorrow at 9:00 AM.",
      closeAct: "cal-rem-review-cancel",
      scrimAct: "cal-rem-review-cancel",
      actions: P.nativeSuite ? [
        ui.button({ label: "Cancel", variant: "secondary", act: "cal-rem-review-cancel", id: "cal-rem-cancel",
          attrs: review.kind === "Reopen" && actionAttrs(reopenStory, "cancel") }),
        ui.button({ label: review.editing ? "Review" : review.kind, variant: "primary", act: "cal-rem-confirm",
          attrs: { "data-id": rem.id, "data-attempt": review.attempt,
            ...review.kind === "Reopen" ? actionAttrs(reopenStory, "confirm")
              : actionAttrs(reminderEditor, review.editing ? "askReschedule" : "reschedule") },
          id: "cal-rem-confirm" }),
      ].join("") : cal.reminderReview.kind === "Reopen"
        ? [
          ui.button({ label: "No alert", variant: "secondary", act: "cal-rem-confirm-reopen", attrs: { "data-id": rem.id, "data-alert": "None" }, id: "cal-rem-reopen-noalert" }),
          ui.button({ label: "Reopen", variant: "primary", act: "cal-rem-confirm-reopen", attrs: { "data-id": rem.id, "data-alert": "At start" }, id: "cal-rem-reopen-confirm" }),
        ].join("")
        : [
          ui.button({ label: "Cancel", variant: "secondary", act: "cal-rem-review-cancel", id: "cal-rem-resched-cancel" }),
          ui.button({ label: "Reschedule", variant: "primary", act: "cal-rem-confirm-reschedule", attrs: { "data-id": rem.id }, id: "cal-rem-resched-confirm" }),
        ].join(""),
    }) + (P.nativeSuite ? "</div>" : "") : ""}
  </div>`;
}

let nextDraft = 0;

function draftOwner(S) {
  return P.reviewOwner(S) && (S.account.signedIn ? S.account.records : S.cal.localOwner);
}

function closeSearch(cal) {
  cal.searchOpen = false;
  cal.searchQuery = "";
  cal.searchOwner = null;
}

function startForm(S, fields, edits = 0) {
  const cal = S.cal;
  const owner = draftOwner(S);
  if (!owner || cal.form || cal.quick || cal.drafts.has(owner) || S.confirmDialog) return false;
  if (!P.nativeSuite || !fields.editingId || fields.editingId !== cal.selectedEventId) closeSearch(cal);
  cal.form = { ...fields, owner, draftId: ++nextDraft, edits };
  return true;
}

function changeForm(S, patch) {
  const f = S.cal.form;
  if (!f || f.owner !== draftOwner(S) || S.confirmDialog ||
      Object.entries(patch).every(([key, value]) => f[key] === value)) return;
  Object.assign(f, patch);
  f.edits++;
}

function keepForm(cal) {
  const f = cal.form;
  if (f?.edits) cal.drafts.set(f.owner, f);
  cal.form = null;
}

function offeredDraft(S, el) {
  const cal = S.cal;
  const draft = cal.drafts.get(draftOwner(S));
  if (S.view !== "Calendar" || S.confirmDialog || cal.form || cal.monthDialogOpen || cal.calendarsSheetOpen ||
      cal.selectedEventId || cal.selectedReminderId || cal.availability || !el.isConnected ||
      !draft || el.dataset.draft !== draft.draftId + ":" + draft.edits) return;
  return draft;
}

function newEventDraft(draft) {
  return !draft.editingId && draft.destination !== "reminders";
}

P.captureCalendarResume = (S, el) => {
  const draft = offeredDraft(S, el);
  if (!draft || !newEventDraft(draft)) return;
  const currentOwner = P.reviewOwner(S);
  const { title, edits } = draft;
  const { anchorDay } = S.cal;
  return page => currentOwner() && S.view === "Calendar" && S.cal.anchorDay === anchorDay && !S.cal.searchOpen &&
    S.cal.form === draft && draft.edits === edits && draft.owner === draftOwner(S) && !S.cal.drafts.has(draft.owner) &&
    page?.querySelector("#cal-f-title")?.value === title;
};

function draftBanner(cal) {
  const draft = cal.savedDraft;
  if (!draft) return "";
  const key = draft.draftId + ":" + draft.edits;
  const resume = "Resume event draft";
  return ui.banner({
    id: "cal-draft-banner",
    text: "Unsaved " + (draft.editingId ? "event change" : "event") + " from " + esc(dayMeta(draft.day).label),
    action: ui.button({ label: "Resume", ariaLabel: resume, size: "sm", act: "cal-draft-resume", id: "cal-draft-resume",
      attrs: { "data-draft": key, ...actionAttrs(reminderEditor, "restore"),
        ...(newEventDraft(draft) ? ui.native(resume) : { "data-screen-withheld": "" }) } }) +
      ui.iconBtn({ icon: "x", ariaLabel: "Discard event draft", act: "cal-draft-discard", id: "cal-draft-discard",
        attrs: { "data-draft": key, "data-screen-withheld": "", ...actionAttrs(reminderEditor, "askDiscard") } }),
  });
}

function askDiscard(S, el, ctx) {
  const cal = S.cal;
  const open = el.dataset.act === "cal-form-discard";
  const draft = open ? cal.form : offeredDraft(S, el);
  if (S.confirmDialog || !draft?.edits || draft.owner !== draftOwner(S) || (open && draft.editingId)) return;
  const currentOwner = P.reviewOwner(S);
  const edits = draft.edits;
  ctx.openConfirm({
    id: "cal-discard-confirm",
    title: "Discard calendar draft?",
    confirmLabel: "Discard",
    danger: true,
    confirmAttrs: actionAttrs(reminderEditor, "discard"),
    onConfirm: () => {
      if (S.view !== "Calendar" || S.cal !== cal || !currentOwner() || draft.owner !== draftOwner(S) || draft.edits !== edits) return;
      if (open && cal.form === draft) cal.form = null;
      if (!open && cal.drafts.get(draft.owner) === draft) cal.drafts.delete(draft.owner);
    },
  });
  return false;
}

function eventForm(ev) {
  return {
    original: JSON.stringify(ev),
    editingId: ev.id,
    editingRecurring: ev.repeat !== "Once",
    title: ev.title,
    day: ev.day,
    allDay: ev.allDay,
    startMin: ev.startMin,
    endMin: ev.endMin,
    location: ev.location,
    destination: ev.calendarId,
    videoLink: Boolean(ev.videoLink),
    personInput: "",
    people: ev.attendees.map((a) => a.name),
    repeat: ev.repeat,
    alert: ev.alert,
    saveScope: "This event",
    notes: ev.notes,
    error: "",
  };
}

function renderFormPage(cal) {
  const f = cal.form;
  const dates = P.nativeSuite ? calendarStrip(f.day < TODAY ? f.day : TODAY, 14) : DAYS_21;
  function step(icon, which, delta, label, launcherLabel, id) {
    const enabled = !P.nativeSuite || Boolean(nativeStep(f, which, delta));
    return ui.iconBtn({
      icon, ariaLabel: P.nativeSuite ? label : launcherLabel, act: "cal-form-nudge", id, disabled: !enabled,
      attrs: { "data-which": which, "data-delta": String(delta), ...(enabled && ui.native(label)) },
    });
  }
  const isPhoneExtras = f.destination === "phone:local" && (f.videoLink || f.people.length > 0 || f.alert !== "None");
  return `<div class="view-layer" data-alpha-view="Calendar" data-proto-id="view-calendar-form"${P.nativeSuite ? ` data-native-title="${f.editingId ? "Edit event" : "New event"}"` : ""}>
    ${ui.header({
      title: f.editingId ? "Edit event" : "New event",
      detail: true,
      back: true,
      backAct: "cal-form-back",
      backLabel: "Back to calendar",
      backAttrs: ui.native("Back to calendar"),
      id: "cal-form-header",
      actions: (P.nativeSuite ? ui.button({ label: "Cancel", size: "sm", variant: "ghost", act: "cal-form-cancel",
        attrs: ui.native("Cancel", true), id: "cal-form-cancel" }) : "") + ui.button({
        label: isPhoneExtras ? "Opens in Android Calendar" : "Save",
        size: "sm",
        attrs: f.destination === "reminders" && actionAttrs(reminderEditor, "saveReminder"),
        act: "cal-form-save",
        disabled: !f.title.trim(),
        id: "cal-form-save",
      }),
    })}
    <div class="screen-scroll">
      <div class="prod-stack">
        ${f.error ? ui.alert({ variant: "destructive", text: esc(f.error), id: "cal-form-error" }) : ""}

        <div class="prod-field-group">
          <label class="prod-field-label" for="cal-f-title">Title</label>
          <input id="cal-f-title" class="field" placeholder="Event or reminder title" value="${esc(f.title)}" data-input="cal-form" data-field="title"${P.nativeSuite ? ' data-native-control="Title"' : ""} data-proto-id="cal-form-title">
        </div>

        <div class="prod-field-group">
          <span class="prod-field-label">Date</span>
          <div class="cal-day-chips" data-keep-scroll data-proto-id="cal-form-day-chips">
            ${dates.map((d) => ui.chip({
              label: `${d.dow} ${d.num}`,
              active: f.day === d.iso,
              act: "cal-form-day",
              attrs: { "data-day": d.iso, ...ui.native(f.day !== d.iso && "Choose date " + d.iso) },
              id: `cal-fday-${d.iso}`,
            })).join("")}
          </div>
        </div>

        <div class="prod-inline-panel" data-proto-id="cal-form-time-panel">
          <div class="prod-row-between">
            <span style="font-weight:var(--weight-medium)">All day</span>
            ${ui.switchEl({ checked: f.allDay, ariaLabel: "All day", act: "cal-form-toggle", attrs: { "data-field": "allDay", ...ui.native("All day") }, id: "cal-form-allday" })}
          </div>
          ${!f.allDay ? `<div class="prod-row-between">
            <span class="prod-meta">Start</span>
            <div class="prod-row">
              ${step("minus", "start", -15, "Earlier start", "Earlier 15 minutes", "cal-start-minus")}
              <strong class="tabular" data-proto-id="cal-start-readout">${esc(fmtMin(f.startMin))}</strong>
              ${step("plus", "start", 15, "Later start", "Later 15 minutes", "cal-start-plus")}
            </div>
          </div>
          <div class="prod-row-between">
            <span class="prod-meta">End</span>
            <div class="prod-row">
              ${step("minus", "end", -15, "Shorter duration", "Shorter 15 minutes", "cal-end-minus")}
              <strong class="tabular" data-proto-id="cal-end-readout">${esc(fmtMin(f.endMin))}${P.nativeSuite && f.endMin >= 1440 ? " · " + calendarDay(f.day, Math.floor(f.endMin / 1440)) : ""}</strong>
              ${step("plus", "end", 15, "Longer duration", "Longer 15 minutes", "cal-end-plus")}
            </div>
          </div>` : ""}
        </div>

        <div class="prod-field-group">
          <label class="prod-field-label" for="cal-f-loc">Location</label>
          <input id="cal-f-loc" class="field" placeholder="Add location" value="${esc(f.location)}" data-input="cal-form" data-field="location"${P.nativeSuite ? ' data-native-control="Location"' : ""} data-proto-id="cal-form-location">
        </div>

        <div class="prod-field-group">
          <span class="prod-field-label">Calendar</span>
          <div class="prod-wrap" data-proto-id="cal-form-dest">
            ${[
              ...(P.nativeSuite ? [] : [["reminders", "Reminders"]]),
              ["agent:alpha", "Alpha"],
              ["google:work", "Work (Google)"],
              ["phone:local", "This phone's calendar"],
            ].map(([id, label], index) => ui.chip({
              label,
              active: f.destination === id,
              act: "cal-form-set",
              attrs: { "data-field": "destination", "data-val": id,
                ...ui.native(!f.editingId && id !== "reminders" && id !== f.destination && "Select calendar in position " + (index + 1), true) },
              id: `cal-dest-${id.replace(":", "-")}`,
            })).join("")}
          </div>
        </div>

        ${f.destination !== "reminders" ? `<div class="prod-inline-panel" data-proto-id="cal-form-extras">
          <div class="prod-row-between">
            <span style="font-weight:var(--weight-medium)">Video link</span>
            ${ui.switchEl({ checked: f.videoLink, ariaLabel: "Video link", act: "cal-form-toggle", attrs: { "data-field": "videoLink" }, id: "cal-form-video" })}
          </div>
          <div class="prod-field-group">
            <label class="prod-field-label" for="cal-f-person">People</label>
            <div class="prod-row">
              <input id="cal-f-person" class="field" placeholder="Name or email" value="${esc(f.personInput)}" data-input="cal-form" data-field="personInput" data-enter="cal-form-add-person" data-proto-id="cal-form-person-input">
              ${ui.button({ label: "Add", size: "sm", variant: "secondary", act: "cal-form-add-person", id: "cal-form-add-person" })}
            </div>
            ${f.people.length ? `<div class="prod-wrap">${f.people.map((p, i) => ui.chip({
              label: p,
              clearAct: "cal-form-rm-person",
              clearAttrs: { "data-idx": String(i) },
              id: `cal-form-person-${i}`,
            })).join("")}</div>` : ""}
          </div>
        </div>` : ""}

        <div class="prod-field-group">
          <span class="prod-field-label">Repeat</span>
          <div class="prod-wrap" data-proto-id="cal-form-repeat">
            ${["Once", "Daily", "Weekdays", "Weekly"].map((opt) => ui.chip({
              label: opt,
              active: f.repeat === opt,
              act: "cal-form-set",
              attrs: { "data-field": "repeat", "data-val": opt },
              id: `cal-rep-${opt.toLowerCase()}`,
            })).join("")}
          </div>
        </div>

        <div class="prod-field-group">
          <span class="prod-field-label">Alert</span>
          <div class="prod-wrap" data-proto-id="cal-form-alert">
            ${["None", "At start", "10 min", "1 hour"].map((opt) => ui.chip({
              label: opt,
              active: f.alert === opt,
              act: "cal-form-set",
              attrs: { "data-field": "alert", "data-val": opt },
              id: `cal-alrt-${opt.toLowerCase().replace(/\s+/g, "-")}`,
            })).join("")}
          </div>
        </div>

        ${f.editingId && f.editingRecurring ? `<div class="prod-field-group">
          <span class="prod-field-label">Save changes to</span>
          <div class="prod-wrap" data-proto-id="cal-form-scope">
            ${["This event", "This and following", "All events"].map((opt) => ui.chip({
              label: opt,
              active: f.saveScope === opt,
              act: "cal-form-set",
              attrs: { "data-field": "saveScope", "data-val": opt },
              id: `cal-scope-${opt.toLowerCase().replace(/\s+/g, "-")}`,
            })).join("")}
          </div>
        </div>` : ""}

        <div class="prod-field-group">
          <label class="prod-field-label" for="cal-f-notes">Notes</label>
          <textarea id="cal-f-notes" class="field" placeholder="Notes" data-input="cal-form" data-field="notes"${P.nativeSuite ? ' data-native-control="Notes"' : ""} data-proto-id="cal-form-notes">${esc(f.notes)}</textarea>
        </div>

        ${f.edits ? `<div class="prod-row">
          ${ui.button({ label: "Save draft", variant: "secondary", act: "cal-form-back", id: "cal-form-keep-draft", full: true })}
          ${!f.editingId ? ui.iconBtn({ icon: "trash", ariaLabel: "Discard calendar draft", act: "cal-form-discard",
            attrs: { "data-screen-withheld": "", ...actionAttrs(reminderEditor, "askDiscard") }, id: "cal-form-discard-btn" }) : ""}
        </div>` : ""}
      </div>
    </div>
  </div>`;
}

function renderMonthDialog(cal) {
  const days = [];
  const month = 11 + (P.nativeSuite ? cal.monthOffset : 0);
  const day = d => new Date(Date.UTC(2026, month, d));
  for (let i = day(1).getUTCDay(); i > 0; i--) days.push({ num: day(1 - i).getUTCDate(), muted: true, iso: "" });
  const evDays = new Set([...visibleEvents(cal), ...(P.nativeSuite ? cal.calReminders : [])].map(e => e.day));
  for (let d = 1; d <= new Date(Date.UTC(2026, month + 1, 0)).getUTCDate(); d++) {
    const iso = day(d).toISOString().slice(0, 10);
    days.push({ num: d, muted: false, iso, has: evDays.has(iso) });
  }
  return ui.dialog({
    id: "cal-month-dialog",
    title: monthTitle(cal.monthOffset),
    scrimAct: "cal-month-close",
    body: `<div class="prod-row-between"${P.nativeSuite ? ' data-native-title="Month picker"' : ""}>
        <div class="prod-row">
          ${ui.iconBtn({ icon: "chevronLeft", ariaLabel: P.nativeSuite ? "Previous" : "Previous month", act: "cal-month-shift", attrs: { "data-delta": "-1", ...ui.native("Previous") }, id: "cal-month-prev" })}
          ${ui.iconBtn({ icon: "chevronRight", ariaLabel: P.nativeSuite ? "Next" : "Next month", act: "cal-month-shift", attrs: { "data-delta": "1", ...ui.native("Next") }, id: "cal-month-next" })}
        </div>
        ${ui.tabs({
          id: "cal-layout-tabs",
          active: cal.layout,
          act: "cal-set-layout",
          attrKey: "layout",
          ariaLabel: "Calendar view",
          items: [["Timeline", "Day", "", ui.native("Day")], ["Agenda", "Schedule", "", ui.native("Schedule")]],
        })}
      </div>
      <div class="cal-month-grid" data-proto-id="cal-month-grid">
        ${["S", "M", "T", "W", "T", "F", "S"].map((w) => `<span class="prod-meta">${w}</span>`).join("")}
        ${days.map((d, idx) => `<button type="button" class="cal-month-cell${d.muted ? " muted" : ""}${d.iso === TODAY ? " today" : ""}${d.iso === cal.anchorDay ? " selected" : ""}"${d.iso ? ` data-act="cal-pick-day" data-day="${d.iso}"` : ' data-act="noop"'}${P.nativeSuite && d.iso && d.iso !== cal.anchorDay ? ` data-native-control="Choose day ${d.num}"` : ""} data-proto-id="cal-mcell-${idx}">
          <span>${d.num}</span>
          <span class="cal-day-dot${d.has ? " has" : ""}"></span>
        </button>`).join("")}
      </div>`,
    actions: [
      P.nativeSuite ? ui.button({ label: "Search events", act: "cal-search-open", attrs: ui.native("Search events") }) : "",
      P.nativeSuite ? ui.button({ label: "Today", act: "cal-jump-today", attrs: ui.native("Today") }) : "",
      ui.button({ label: "Close", variant: "secondary", act: "cal-month-close", attrs: ui.native("Close month picker"), id: "cal-month-close-btn" }),
    ].join(""),
  });
}

function renderCalendarsSheet(cal) {
  const agentCals = cal.calendars.filter((c) => c.group === "agent");
  const googleCals = cal.calendars.filter((c) => c.group === "google");
  const phoneCals = cal.calendars.filter((c) => c.group === "phone");
  const gl = cal.googleLink;

  const calRow = (c) => ui.listRow({
    id: `cal-vis-${c.id.replace(":", "-")}`,
    title: esc(c.name),
    detail: c.readOnly ? `${c.account} · Read-only` : c.account,
    trailing: ui.switchEl({
      checked: c.visible,
      ariaLabel: `Toggle ${c.name}`,
      act: "cal-toggle-cal",
      attrs: { "data-id": c.id },
      id: `cal-vis-sw-${c.id.replace(":", "-")}`,
    }),
  });

  return ui.sheet({
    id: "cal-calendars-sheet",
    title: "Calendars",
    closeAct: "cal-sheets-close",
    scrimAct: "cal-sheets-close",
    body: `<div class="prod-stack" style="padding:0">
      ${ui.listGroup({ id: "cal-grp-agent", heading: "Agent calendar", rows: agentCals.map(calRow) })}
      ${ui.listGroup({ id: "cal-grp-google", heading: gl.account, rows: googleCals.map(calRow) })}
      ${ui.listGroup({ id: "cal-grp-phone", heading: "On this phone", rows: phoneCals.map(calRow) })}
      <div class="prod-inline-panel" data-proto-id="cal-google-link-card">
        <div class="prod-row-between">
          <div>
            <strong style="font-size:var(--text-sm)">Google Calendar sync</strong>
            <div class="prod-meta">${esc(gl.status === "Connected" ? `Connected · ${gl.syncedCalendar}` : gl.status === "Paused" ? "Sync paused" : gl.status === "Choosing" ? "Choose Google calendar to sync" : "Not connected")}</div>
          </div>
          ${ui.statusDot({ status: gl.status === "Connected" ? "ok" : gl.status === "Paused" ? "warn" : "idle", label: gl.status })}
        </div>
        ${gl.notice ? `<p class="prod-meta" style="margin:0">${esc(gl.notice)}</p>` : ""}
        ${gl.status === "Choosing" ? `<div class="prod-wrap">${gl.candidates.map((cand) => ui.chip({
          label: cand,
          active: gl.syncedCalendar === cand,
          act: "cal-google-pick",
          attrs: { "data-cal": cand },
          id: `cal-gcand-${cand.toLowerCase().replace(/\s+/g, "-")}`,
        })).join("")}</div>` : ""}
        <div class="prod-wrap">
          ${gl.status === "NotConnected"
            ? ui.button({ label: "Link Google Calendar", size: "sm", act: "cal-google-action", attrs: { "data-op": "link" }, id: "cal-google-link-btn" })
            : gl.status === "Paused"
              ? ui.button({ label: "Resume sync", size: "sm", act: "cal-google-action", attrs: { "data-op": "resume" }, id: "cal-google-resume-btn" })
              : ui.button({ label: "Pause sync", size: "sm", variant: "secondary", act: "cal-google-action", attrs: { "data-op": "pause" }, id: "cal-google-pause-btn" })}
          ${gl.status === "Connected" ? ui.button({ label: "Change calendar", size: "sm", variant: "ghost", act: "cal-google-action", attrs: { "data-op": "choose" }, id: "cal-google-choose-btn" }) : ""}
          ${ui.button({ label: "Check again", size: "sm", variant: "ghost", act: "cal-google-action", attrs: { "data-op": "check" }, id: "cal-google-check-btn" })}
        </div>
      </div>
    </div>`,
    actions: ui.button({ label: "Close calendars", variant: "secondary", act: "cal-sheets-close", id: "cal-calendars-done" }),
  });
}

function renderSearchOverlay(cal) {
  const q = cal.searchQuery.trim().toLowerCase();
  const matches = q
    ? visibleEvents(cal).filter((e) => e.title.toLowerCase().includes(q) || e.location.toLowerCase().includes(q) || e.notes.toLowerCase().includes(q))
    : visibleEvents(cal);
  if (P.nativeSuite && q) {
    matches.push(...cal.calReminders.filter(r => r.title.toLowerCase().includes(q)));
    matches.sort((a, b) => a.day.localeCompare(b.day) || (a.dueMin ?? a.startMin) - (b.dueMin ?? b.startMin));
  }
  return `<div class="view-layer" data-alpha-view="Calendar" data-proto-id="view-calendar-search"${P.nativeSuite ? ' data-native-title="Search events"' : ""}>
    ${ui.header({
      title: "Search events",
      detail: true,
      back: true,
      backAct: "cal-search-close",
      backLabel: "Close search",
      backAttrs: ui.native("Close search"),
      actions: [
        P.nativeSuite ? ui.iconBtn({ icon: "calendar", ariaLabel: "Open month picker", act: "cal-month-open", attrs: ui.native("Open month picker") }) : "",
        P.nativeSuite && cal.anchorDay !== TODAY ? ui.iconBtn({ icon: "calendarDays", ariaLabel: "Today", act: "cal-jump-today", attrs: ui.native("Today") }) : "",
        ui.iconBtn({ icon: "search", ariaLabel: "Reset event search", act: "cal-search-reset", attrs: ui.native("Reset event search"), id: "cal-search-reset" }),
        cal.canStart ? ui.iconBtn({ icon: "plus", ariaLabel: "New event", act: "cal-new-form", attrs: ui.native("New event") }) : "",
      ].join(""),
      id: "cal-search-header",
    })}
    <div class="search-wrap" data-proto-id="cal-search-wrap">
      <span class="search-ico">${ui.icon("search", "ico-sm")}</span>
      <input class="search-input" placeholder="Search events" value="${esc(cal.searchQuery)}" data-input="cal-search"${P.nativeSuite ? ' data-native-control="Search events"' : ""} data-proto-id="cal-search-input" aria-label="Search events">
    </div>
    ${draftBanner(cal)}
    <div class="screen-scroll" data-proto-id="cal-search-scroll">
      <div class="prod-stack">
        ${P.nativeSuite ? "" : '<p class="prod-meta" style="margin:0;padding-left:0.25rem">Searching Dec 2 – Dec 23</p>'}
        ${P.nativeSuite && !q ? ui.emptyState({ icon: "search", title: "Search by title, location, or notes" })
          : matches.length === 0 ? ui.emptyState({ icon: "search",
            title: emptyNotice(cal) || (P.nativeSuite ? "No matching events or reminders" : "No matching events"),
            detail: P.nativeSuite ? "" : "Try another title or location.", id: "cal-search-empty" }) : ui.listGroup({
          id: "cal-search-results",
          rows: matches.map((e, index) => e.dueMin !== undefined ? reminderRow(e, true) : ui.listRow({
            id: `cal-sr-${e.id}`,
            title: esc(e.title),
            detail: `${dayMeta(e.day).label} · ${e.allDay ? "All day" : fmtMin(e.startMin)} · ${e.origin}`,
            leading: ui.icon("calendar", "ico-sm"),
            act: "cal-open-event",
            attrs: eventAttrs(cal, e, index + 1),
          })),
        })}
      </div>
    </div>
  </div>`;
}

function canOpenInvitation(S, inv) {
  const cal = S.cal;
  return S.account.signedIn && P.reviewOwner(S) && inv.origin === "Google" && inv.awaitingAnswer
    && cal.layout !== "Agenda" && cal.googleLink.status === "Connected" && !cal.monthDialogOpen
    && !cal.loadFailed && !cal.partialPhone && !cal.rereading;
}

function renderCalendarView(S) {
  if (P.nativeSuite && S.cal.searchOpen && !S.cal.searchOwner?.()) {
    S.cal.selectedEventId = null;
    closeSearch(S.cal);
  }
  const owner = draftOwner(S);
  const quick = quickOwner(S);
  if (S.cal.quick && (!S.cal.quick.current() || S.cal.quick.owner !== quick)) S.cal.quick = null;
  if (S.cal.quick) return renderQuick(S.cal.quick);
  const keptQuick = S.cal.quickDrafts.get(quick);
  const savedDraft = S.cal.drafts.get(owner);
  const cal = { ...calendarRead(S), savedDraft, canStart: Boolean(owner && !savedDraft && !S.cal.form) };
  if (owner && cal.form?.owner === owner) return renderFormPage(cal);
  if (cal.selectedEventId) {
    const ev = cal.events.find((e) => e.id === cal.selectedEventId);
    if (ev) return renderEventDetail(cal, ev);
  }
  if (cal.searchOpen) return renderSearchOverlay(cal);
  if (cal.selectedReminderId) {
    const rem = cal.calReminders.find(r => r.id === cal.selectedReminderId && (!P.nativeSuite ||
      r.revision === cal.selectedReminderRevision && S.account.records === cal.selectedReminderOwner));
    if (rem) return renderReminderDetail(cal, rem);
  }

  const invites = cal.layout === "Agenda" ? [] : (() => {
    const upcoming = visibleEvents(cal).filter((e) => e.awaitingAnswer);
    const ordered = [...upcoming].sort((a, b) => Number(b.day === cal.anchorDay) - Number(a.day === cal.anchorDay) || a.day.localeCompare(b.day) || a.startMin - b.startMin);
    const seenSeries = new Set();
    return ordered.filter((e) => {
      if (!e.series) return true;
      if (seenSeries.has(e.series)) return false;
      seenSeries.add(e.series);
      return true;
    });
  })();
  const evDays = new Set([...visibleEvents(cal), ...(P.nativeSuite ? cal.calReminders : [])].map(e => e.day));
  const weekday = new Date(cal.anchorDay + "T00:00:00Z").getUTCDay() || 7;
  const week = P.nativeSuite ? calendarStrip(calendarDay(cal.anchorDay, 1 - weekday), 7) : WEEK_DAYS;
  const shiftWeek = (days, label, icon) => {
    if (!P.nativeSuite) return "";
    const day = calendarDay(cal.anchorDay, days);
    const supported = /^[0-9]{4}-/.test(day) && !day.startsWith("0000");
    return ui.iconBtn({
      icon, ariaLabel: label, act: "cal-pick-day", disabled: !supported,
      attrs: { "data-day": day, ...ui.native(supported && label), ...actionAttrs(dayStory, "pickDay") },
      id: days < 0 ? "cal-previous-week" : "cal-next-week",
    });
  };

  return `<div class="view-layer" data-alpha-view="Calendar" data-proto-id="view-calendar"${P.nativeSuite ? ` data-native-title="${cal.layout === "Timeline" ? "Calendar day" : "Calendar schedule"}"` : ""}>
    ${ui.header({
      title: monthTitle(cal.monthOffset),
      view: "Calendar",
      id: "cal-header",
      titleControl: `<button type="button" class="cal-month-btn" data-act="cal-month-open"${P.nativeSuite ? ' data-native-control="Open month picker"' : ""} data-proto-id="cal-month-trigger" aria-label="Open month picker">${esc(monthTitle(cal.monthOffset))}${ui.icon("chevronDown", "ico-sm")}</button>`,
      actions: [
        cal.anchorDay !== TODAY ? ui.iconBtn({ icon: "calendarDays", ariaLabel: P.nativeSuite ? "Today" : "Jump to today", act: "cal-jump-today", attrs: ui.native("Today"), id: "cal-today-btn" }) : "",
        ui.iconBtn({ icon: "search", ariaLabel: "Search events", act: "cal-search-open", attrs: ui.native("Search events"), id: "cal-search-btn" }),
        ui.iconBtn({ icon: "layers", ariaLabel: "Calendars", act: "cal-calendars-open", id: "cal-layers-btn" }),
        cal.canStart ? ui.iconBtn({ icon: "plus", ariaLabel: "New event", act: "cal-new-form", attrs: ui.native("New event"), id: "cal-add-btn" }) : "",
      ].join(""),
    })}

    ${cal.layout === "Timeline" ? `<div class="cal-week-strip" data-proto-id="cal-week-strip">
      ${shiftWeek(-7, "Previous week", "chevronLeft")}
      ${week.map((d) => `<button type="button" class="cal-day-btn${d.iso === TODAY ? " today" : ""}${d.iso === cal.anchorDay ? " selected" : ""}" data-act="cal-pick-day" data-day="${d.iso}"${P.nativeSuite && d.iso !== cal.anchorDay ? ` data-native-control="Choose date ${d.iso}"` : ""} data-proto-id="cal-wday-${d.iso}">
        <span class="cal-dow">${esc(d.dow)}</span>
        <span class="cal-num">${d.num}</span>
        <span class="cal-day-dot${evDays.has(d.iso) ? " has" : ""}"></span>
      </button>`).join("")}
      ${shiftWeek(7, "Next week", "chevronRight")}
    </div>` : ""}

    ${draftBanner(cal)}
    ${quick ? ui.button({
      label: S.scenario === "calendar-reminder-unreadable" ? "Reminder draft unavailable"
        : keptQuick?.pending ? "Check pending reminder" : keptQuick ? "Resume reminder draft" : "Add reminder",
      variant: "ghost", full: true, act: "cal-quick-open", id: "cal-quick-open", attrs: { "data-screen-withheld": "" },
    }) : ""}
    <div class="screen-scroll" data-proto-id="cal-scroll">
      <div class="prod-stack" style="padding-top:0.5rem">
        ${cal.accessDenied ? ui.banner({
          id: "cal-access-banner",
          variant: "warn",
          text: "Calendar access needed to show events from this phone.",
          action: ui.button({ label: "Settings", size: "sm", variant: "secondary", act: "cal-grant-access", id: "cal-access-settings" }),
        }) : ""}
        ${cal.remindersIncomplete && S.scenario !== "loading" && visibleEvents(cal).some(e => e.day === cal.anchorDay)
          ? ui.alert({ variant: "warn", text: "Reminders unavailable", id: "cal-rem-unavailable" }) : ""}
        ${cal.partialPhone ? ui.alert({ variant: "warn", text: "Partial phone events — some local calendars could not be read.", id: "cal-partial-alert" }) : ""}
        ${cal.loadFailed ? ui.banner({
          id: "cal-load-failed",
          variant: "destructive",
          text: "Couldn't load day",
          action: ui.button({ label: "Retry", size: "sm", variant: "secondary", act: "cal-retry-load", id: "cal-retry-btn" }),
        }) : ""}
        ${cal.pausedDeletion ? ui.banner({
          id: "cal-paused-del",
          variant: "warn",
          text: `Alpha restarted before deleting ${esc(cal.pausedDeletion.title)}.`,
          action: `<div class="prod-row">
            ${ui.button({ label: "Keep it", size: "sm", variant: "secondary", act: "cal-paused-keep", id: "cal-paused-keep" })}
            ${ui.button({ label: "Delete", size: "sm", variant: "destructive", act: "cal-paused-confirm", id: "cal-paused-confirm" })}
          </div>`,
        }) : ""}

        ${S.scenario === "loading" ? ui.loadingSkeleton({ rows: 4, id: "cal-loading" }) : ""}

        ${S.scenario !== "loading" && invites.length > 0 ? `<div class="prod-stack" style="padding:0;max-height:9rem;overflow-y:auto;overscroll-behavior:contain" data-proto-id="cal-invites-strip">
          ${invites.map((inv, index) => `<div class="cal-invite-card" data-proto-id="cal-inv-${esc(inv.id)}">
            <button type="button" class="prod-row-between" data-act="cal-open-invitation" data-id="${esc(inv.id)}"
              data-story='spec/app/calendar/index.md, "Story: Look at an event"' data-quint="openInvitation"
              data-screen-label="Open invitation in position ${index + 1}"${canOpenInvitation(S, inv) ? "" : " disabled data-screen-withheld"}>
              <span>
                <span style="font-weight:var(--weight-semibold);font-size:var(--text-sm)">${esc(inv.title)}</span>
                <span class="prod-meta">Invitation · ${esc(fmtMin(inv.startMin))} – ${esc(fmtMin(inv.endMin))}</span>
              </span>
              <span class="prod-pill warn">Awaiting reply</span>
            </button>
            <div class="prod-row" data-screen-withheld>
              ${ui.button({ label: "Accept", size: "sm", act: "cal-rsvp", attrs: { "data-id": inv.id, "data-rsvp": "Going" }, id: `cal-inv-accept-${inv.id}` })}
              ${ui.button({ label: "Decline", size: "sm", variant: "secondary", act: "cal-rsvp", attrs: { "data-id": inv.id, "data-rsvp": "No" }, id: `cal-inv-decline-${inv.id}` })}
            </div>
          </div>`).join("")}
        </div>` : ""}
      </div>

      ${S.scenario !== "loading" && !cal.loadFailed
        ? (cal.layout === "Timeline" ? renderTimeline(cal) : renderAgenda(cal))
        : ""}
    </div>

    ${cal.monthDialogOpen ? renderMonthDialog(cal) : ""}
    ${cal.calendarsSheetOpen ? renderCalendarsSheet(cal) : ""}
  </div>`;
}

function askedHere(S, item) {
  const chat = S.assistant.conversations.find((c) => c.id === S.assistant.conversationId);
  const last = chat?.messages.findLast((m) => m.role === "user");
  return Boolean(last && item?.request === last && !last.edited && item.currentOwner?.());
}

function calendarMove(S, text, ctx) {
  const match = /^(?:move|change)\s+(?:the\s+)?(.+?)(?:\s+today)?\s+to\s+(?:be\s+at\s+)?(1[0-2]|[1-9])(?::([0-5]\d))?\s*(am|pm)[.!]?$/i.exec(text.trim());
  if (!match) return;
  const target = match[1].replace(/^"|"$/g, "").toLowerCase();
  const time = /^(1[0-2]|[1-9])(?::([0-5]\d))?\s*(am|pm)(?:\s+calendar)?\s+event$/.exec(target);
  const minutes = (h, m, period) => (Number(h) % 12 + (period.toLowerCase() === "pm" ? 12 : 0)) * 60 + Number(m || 0);
  const cal = S.cal;
  if (cal.selectedReminderId) return { text: "Go back to Calendar first." };
  const rows = cal.events.filter((e) => e.day === TODAY && (!time || (!e.allDay && e.startMin === minutes(...time.slice(1)))));
  const exact = rows.filter((e) => e.title.toLowerCase() === target);
  const found = time ? rows : exact.length ? exact : rows.filter((e) => e.title.toLowerCase().includes(target));
  if (!time && !found.length && !/\b(calendar|event|meeting)\b/i.test(target) && !match[1].includes('"')) return;
  if (cal.accessDenied) return { text: "Calendar needs access to read your events." };
  if (cal.loadFailed || cal.partialPhone) return { text: "I couldn’t check all of today’s events." };
  if (cal.form || cal.drafts.has(draftOwner(S)) || cal.pausedDeletion) return { text: "Finish the open Calendar draft first." };
  if (!found.length) return { text: "I couldn’t find a matching event today." };
  if (found.length > 1) return { text: "Which event did you mean? " + found.slice(0, 5).map((e) => e.title + " at " + fmtMin(e.startMin)).join(", ") };
  const ev = found[0];
  if (ev.readOnly || ev.allDay || ev.unconfirmed || (ev.origin === "Phone" && ev.repeat !== "Once")) {
    return { text: "Calendar can’t change the time of this event." };
  }
  const startMin = minutes(...match.slice(2));
  if (!startForm(S, { ...eventForm(ev), startMin, endMin: startMin + ev.endMin - ev.startMin }, 1)) {
    return { text: "Finish the open Calendar draft first." };
  }
  S.assistantDetent = "Bar";
  ctx.navTo("Calendar");
  return {};
}

function renderAssistantCalendarSlot(S) {
  const p = S.cal.proposal;
  if (!p || p.dismissed || !askedHere(S, p)) return "";
  if (p.status !== "Waiting") {
    return `<div class="alert" role="status" data-proto-id="asst-cal-settled">
      <span class="alert-ico ${p.status === "Saved" ? "ok" : "info"}">${ui.icon(p.status === "Saved" ? "checkCircle" : "info")}</span>
      <div class="alert-body"><strong>${esc(p.status === "Saved" ? "Saved" : p.status)}</strong> · ${esc(p.title)} (${esc(p.when)})</div>
      ${ui.iconBtn({ icon: "x", ariaLabel: "Dismiss calendar result", act: "cal-prop-dismiss", id: "asst-cal-dismiss" })}
    </div>`;
  }
  return `<div class="decision-card" data-proto-id="asst-cal-proposal">
    <div class="decision-body">
      <div class="prod-row-between">
        <span class="decision-title">${esc(p.kind)}</span>
        ${ui.statusDot({ status: "warn", label: "Waiting for you" })}
      </div>
      <div class="decision-detail">Now: ${esc(p.nowSummary)}
Title: ${esc(p.title)}
When: ${esc(p.when)}
Place: ${esc(p.place)}
Guests: ${esc(p.guests || "No guests")}
Calendar: ${esc(p.calendarName)} · ${esc(p.scope)}
Notify guests: ${p.notifyGuests ? "Yes" : "No"}</div>
    </div>
    <div class="decision-footer">
      <button type="button" class="decision-decline-btn" data-act="cal-prop-decline" data-proto-id="asst-cal-decline"
        data-story='spec/app/calendar/agent.md, "Story: Approve what the agent changes"' data-quint="decline">Decline</button>
      ${ui.button({ label: "Approve", size: "sm", act: "cal-prop-approve", disabled: p.incomplete, id: "asst-cal-approve",
        attrs: { "data-story": 'spec/app/calendar/agent.md, "Story: Approve what the agent changes"', "data-quint": "approve" } })}
    </div>
  </div>`;
}

const availabilityStory = 'spec/app/calendar/sharing.md, "Story: Choose the calendars and see the answer before it is shared"';
let nextAvailability = 0;

function availabilityWindow(text) {
  const ask = /^(?:(?:when )?am i free|(?:(?:can you |please )?(?:check|show) |what(?:'s| is) )?(?:my )?(?:calendar )?availability)(?: (?:for )?(.*?))?[.?!]?$/.exec(text);
  if (!ask) return;
  const range = ask[1] || "this afternoon";
  if (range === "this afternoon") return { start: 720, end: 1020 };
  if (range === "today") return { start: 0, end: 1440 };
  const clock = (value) => {
    const m = /^(1[0-2]|[1-9])(?::([0-5]\d))?\s*(am|pm)$/.exec(value);
    return m ? (Number(m[1]) % 12 + (m[3] === "pm" ? 12 : 0)) * 60 + Number(m[2] || 0) : NaN;
  };
  const times = /^(?:today )?from (.+) to (.+)$/.exec(range);
  if (!times) return null;
  const start = clock(times[1]), end = clock(times[2]);
  return start < end ? { start, end } : null;
}

function availabilityVisible(S) {
  return (S.view === "Home" || S.view === "Calendar") && !document.hidden && P.askAlphaDrawn(S)
    && S.assistant.composerMode === "ready" && !S.shadeOpen && !S.drawerOpen && !S.sharePanel && !S.confirmDialog
    && !S.passwords?.open && !S.approvals?.open && !S.approvals?.emergencyOpen && !S.account.sheetOpen
    && !S.assistant.attachedPhoto && !S.assistant.mailShareDialog && !S.assistant.attachmentSheet.open
    && (!P.nativeSuite || !S.cal.selectedReminderId) && S.account.signedIn && S.account.profileStatus === "ready" && S.account.signIn.step === "Closed";
}

function offeredCalendars(cal) {
  return cal.calendars.filter((c) => c.group === "phone" || c.group === "google")
    .map((c) => ({ id: c.id, name: c.name, account: c.account, local: c.group === "phone" && c.local === true }));
}

function closeAvailability(S) {
  const av = S.cal.availability;
  if (!av) return;
  document.removeEventListener("visibilitychange", av.hide);
  S.cal.availability = null;
}

function openAvailability(S, ctx, chat, request, range, overlay = false) {
  closeAvailability(S);
  const hide = () => { if (document.hidden) { closeAvailability(S); ctx.render(); } };
  const offered = offeredCalendars(S.cal);
  const ready = offered.length > 0 && offered.length <= 64 && new Set(offered.map((c) => c.id)).size === offered.length;
  S.cal.availability = {
    id: String(++nextAvailability), view: S.view, currentOwner: P.reviewOwner(S), chat, request, range, overlay, hide,
    offered, selected: [], step: ready ? "Choosing" : "Unavailable", answer: null,
  };
  document.addEventListener("visibilitychange", hide);
}

function activeAvailability(S) {
  const av = S.cal.availability;
  if (!av) return null;
  const shown = av.overlay ? S.assistantDetent === "Bar" : ["Sheet", "Full"].includes(S.assistantDetent);
  const chat = S.assistant.conversations.find((c) => c.id === S.assistant.conversationId);
  if (shown && av.view === S.view && av.chat === chat && askedHere(S, av) && availabilityVisible(S)) return av;
  closeAvailability(S);
  return null;
}

function availabilityCheckable(av) {
  return av.selected.length >= 1 && av.selected.length <= 16 && new Set(av.selected).size === av.selected.length
    && av.selected.every((id) => av.offered.some((c) => c.id === id));
}

function intervalLabel(start, end) {
  return `${fmtMin(start)} – ${fmtMin(end)}${end === 1440 ? " the next day" : ""}`;
}

function rangeLabel(av) {
  return `${dayMeta(TODAY).label}, 2026 · ${intervalLabel(av.range.start, av.range.end)} · America/Los_Angeles (UTC−08:00)`;
}

function availabilityAnswer(cal, av) {
  if (!availabilityCheckable(av) || cal.accessDenied || cal.loadFailed || cal.partialPhone || cal.rereading
    || JSON.stringify(offeredCalendars(cal)) !== JSON.stringify(av.offered)
    || av.offered.some((c) => av.selected.includes(c.id) && !c.local)) return null;
  const busy = [];
  let ignored = 0;
  for (const event of cal.events) {
    if (!av.selected.includes(event.calendarId) || event.rsvp === "No" || event.cancelled) continue;
    if (event.repeat !== "Once" || event.unconfirmed) return null;
    if (event.day !== TODAY) continue;
    const from = event.allDay ? 0 : event.startMin, to = event.allDay ? 1440 : event.endMin;
    if (!Number.isInteger(from) || !Number.isInteger(to) || from < 0 || to > 1440 || to < from) return null;
    const start = Math.max(from, av.range.start), end = Math.min(to, av.range.end);
    if (start >= end) continue;
    if (busy.length + ignored >= 200) return null;
    if (event.availability === "free") { ignored++; continue; }
    const flags = (event.allDay ? " · All day" : "") + (event.availability === "tentative" ? " · Tentative" : "");
    busy.push({ start, end, flags });
  }
  busy.sort((a, b) => a.start - b.start || a.end - b.end || a.flags.localeCompare(b.flags));
  const count = av.selected.length;
  return [
    `${busy.length ? "Busy" : "Free"} · ${count} ${count === 1 ? "calendar" : "calendars"}`,
    rangeLabel(av),
    ...busy.map((slot) => intervalLabel(slot.start, slot.end) + slot.flags),
    `Transparent events ignored · ${ignored}`,
  ].join("\n");
}

function availabilityAttrs(av, action) {
  return { "data-review": av.id, "data-story": availabilityStory, "data-quint": action };
}

function renderAvailabilityBody(av, prefix) {
  if (av.step === "Unavailable") return ui.alert({
    variant: "warn", id: `${prefix}-unknown`,
    text: "Availability is unknown. The calendars changed or their data may be out of date. Nothing was shared.",
  });
  if (av.step === "Answered") {
    return `<div class="decision-detail" style="white-space:pre-line" data-proto-id="${prefix}-answered">${esc(av.answer)}</div>`;
  }
  const count = av.selected.length;
  return `<div class="prod-stack" style="padding:0" data-proto-id="${prefix}-choosing">
    <p class="prod-meta" style="margin:0">${esc(rangeLabel(av))}</p>
    <p class="prod-meta" style="margin:0">${count} of 16 selected. Names and event titles stay on your phone.</p>
    ${ui.listGroup({
      id: `${prefix}-cal-list`,
      rows: av.offered.map((c) => {
        const checked = av.selected.includes(c.id);
        return ui.listRow({
          id: `${prefix}-pick-${c.id.replace(":", "-")}`,
          title: esc(c.name),
          detail: esc(c.account) + (c.local ? "" : " · Synced"),
          leading: `<span class="note-checkbox${checked ? " checked" : ""}">${checked ? ui.icon("check", "ico-xs") : ""}</span>`,
          act: "cal-avail-toggle", disabled: !checked && count >= 16,
          attrs: { ...availabilityAttrs(av, "tick"), "data-id": c.id, role: "checkbox", "aria-checked": String(checked) },
        });
      }),
    })}
  </div>`;
}

function availabilityButtons(av, prefix) {
  const size = av.overlay ? "md" : "sm";
  const cancel = ui.button({
    label: "Cancel", size, variant: "secondary", act: "cal-avail-cancel",
    attrs: availabilityAttrs(av, "close"), id: `${prefix}-cancel`,
  });
  if (av.step === "Unavailable") return cancel;
  const checking = av.step === "Choosing";
  const action = checking ? "check" : "share";
  return cancel + ui.button({
    label: checking ? "Check" : "Share", size, act: `cal-avail-${action}`, disabled: checking && !availabilityCheckable(av),
    attrs: availabilityAttrs(av, action), id: `${prefix}-${action}`,
  });
}

function renderAssistantAvailabilitySlot(S) {
  const av = activeAvailability(S);
  if (!av || av.overlay) return "";
  return `<div class="decision-card" data-screen-withheld data-proto-id="asst-avail-card">
    <div class="decision-body">
      <span class="decision-title">${av.step === "Answered" ? "Share availability with Alpha?" : "Check availability"}</span>
      ${renderAvailabilityBody(av, "asst-avail")}
    </div>
    <div class="decision-footer">${availabilityButtons(av, "asst-avail")}</div>
  </div>`;
}

function renderAvailabilityOverlay(S) {
  const av = activeAvailability(S);
  if (!av?.overlay) return null;
  return {
    modal: `<div data-screen-withheld>${ui.sheet({
      id: "cal-avail-overlay", aboveDock: false,
      title: av.step === "Answered" ? "Share availability with Alpha?" : "Check availability",
      closeAct: "cal-avail-cancel", closeAttrs: availabilityAttrs(av, "close"), scrimAct: "cal-avail-cancel",
      body: renderAvailabilityBody(av, "ov-avail"),
      actions: availabilityButtons(av, "ov-avail"),
    })}</div>`,
  };
}

function renderAgendaHomeCard(S) {
  const cal = calendarRead(S);
  if (S.scenario === "empty") return "";
  const overdueRems = cal.calReminders.filter((r) => r.overdue && !r.done);
  const nextEvent = visibleEvents(cal)
    .filter((e) => !e.allDay && e.day === TODAY && e.endMin > 588)
    .sort((a, b) => a.startMin - b.startMin)[0];

  if (overdueRems.length > 0) {
    const lead = overdueRems[0];
    const body = `<span class="home-card-text">
        <span class="home-agenda-title">${esc(lead.title)}</span>
      </span>
      <span class="home-card-text home-agenda-meta-row">
        <span class="home-agenda-when overdue">Due ${esc(fmtMin(lead.dueMin))}</span>
      </span>
      ${nextEvent ? `<span class="home-card-text">
        <span class="home-agenda-next">Next: ${esc(nextEvent.title)} ${esc(fmtMin(nextEvent.startMin))}${nextEvent.origin ? ` · ${esc(nextEvent.origin)}` : ""}</span>
      </span>` : ""}`;
    return ui.homeCard({
      variant: "agenda",
      iconLabel: `${overdueRems.length} overdue`,
      iconHtml: ui.icon("bell", "home-card-ico"),
      count: overdueRems.length > 1 ? overdueRems.length : 0,
      act: "nav",
      attrs: { "data-view": "Calendar" },
      id: "home-card-agenda",
      body,
    });
  }

  if (!nextEvent) return "";
  const aside = S.scenario === "offline" ? "Not up to date" : nextEvent.origin;
  const dayIcon = `<span class="home-agenda-day">
    <span class="home-agenda-weekday">Wed</span>
    <span class="home-agenda-num">9</span>
  </span>`;
  const body = `<span class="home-card-text">
      <span class="home-agenda-title">${esc(nextEvent.title)}</span>
    </span>
    <span class="home-card-text home-agenda-meta-row">
      <span class="home-agenda-when">${esc(fmtMin(nextEvent.startMin))} – ${esc(fmtMin(nextEvent.endMin))}</span>
      ${aside ? `<span class="home-agenda-aside">${esc(aside)}</span>` : ""}
    </span>`;
  return ui.homeCard({
    variant: "agenda",
    iconLabel: "Wed 9",
    iconHtml: dayIcon,
    act: "nav",
    attrs: { "data-view": "Calendar" },
    id: "home-card-agenda",
    body,
  });
}

P.registerDomain("calendar", {
  state: () => ({ cal: initialCalendarState() }),

  views: {
    Calendar: (S) => renderCalendarView(S),
  },

  slots: {
    "assistant/calendar": (S) => renderAssistantCalendarSlot(S),
    "assistant/availability": (S) => renderAssistantAvailabilitySlot(S),
    "home/card:AgendaCard": (S) => renderAgendaHomeCard(S),
  },

  overlays: (S) => renderAvailabilityOverlay(S),

  actions: {
    "cal-month-open": (S) => {
      if (P.nativeSuite) closeSearch(S.cal);
      S.cal.monthDialogOpen = true;
    },
    "cal-month-close": (S) => { S.cal.monthDialogOpen = false; },
    "cal-month-shift": (S, el) => {
      if (P.nativeSuite) {
        const offset = S.cal.monthOffset + Number(el.dataset.delta);
        const last = new Date(Date.UTC(2026, 12 + offset, 0)).getUTCDate();
        const day = Math.min(last, Number(S.cal.anchorDay.slice(-2)));
        S.cal.anchorDay = new Date(Date.UTC(2026, 11 + offset, day)).toISOString().slice(0, 10);
        S.cal.monthOffset = offset;
        return;
      }
      S.cal.monthOffset = Math.max(-1, Math.min(1, S.cal.monthOffset + Number(el.dataset.delta || 0)));
    },
    "cal-set-layout": (S, el) => {
      if (P.nativeSuite && el.dataset.layout === "Agenda" && S.cal.layout !== "Agenda") {
        S.cal.anchorDay = TODAY;
        S.cal.monthOffset = 0;
      }
      S.cal.layout = el.dataset.layout || "Timeline";
      S.cal.monthDialogOpen = false;
    },
    "cal-pick-day": (S, el) => {
      S.cal.anchorDay = el.dataset.day || TODAY;
      if (P.nativeSuite) {
        const date = new Date(S.cal.anchorDay + "T00:00:00Z");
        S.cal.monthOffset = (date.getUTCFullYear() - 2026) * 12 + date.getUTCMonth() - 11;
      }
      S.cal.monthDialogOpen = false;
    },
    "cal-jump-today": (S) => {
      S.cal.anchorDay = TODAY;
      if (P.nativeSuite) { S.cal.monthDialogOpen = false; S.cal.monthOffset = 0; }
    },
    "cal-search-open": (S) => {
      if (P.nativeSuite) { S.cal.monthDialogOpen = false; S.cal.searchQuery = ""; S.cal.searchOwner = P.reviewOwner(S); }
      S.cal.searchOpen = true;
    },
    "cal-search-reset": (S) => { S.cal.searchQuery = ""; },
    "cal-search-close": (S) => closeSearch(S.cal),
    "cal-calendars-open": (S) => { S.cal.calendarsSheetOpen = true; },
    "cal-sheets-close": (S) => { S.cal.calendarsSheetOpen = false; S.cal.monthDialogOpen = false; },
    "cal-toggle-cal": (S, el) => {
      const c = S.cal.calendars.find((x) => x.id === el.dataset.id);
      if (c) c.visible = !c.visible;
    },
    "cal-google-action": (S, el, ctx) => {
      const op = el.dataset.op;
      const gl = S.cal.googleLink;
      if (op === "link") { gl.status = "Choosing"; gl.notice = "Choose which Google calendar syncs with Alpha."; }
      else if (op === "pause") { gl.status = "Paused"; gl.notice = "Sync paused. Events already loaded remain visible."; ctx.showToast("Google Calendar sync paused"); }
      else if (op === "resume") { gl.status = "Connected"; gl.notice = ""; ctx.showToast("Google Calendar sync resumed"); }
      else if (op === "choose") { gl.status = "Choosing"; gl.notice = ""; }
      else if (op === "check") { gl.notice = "Checked just now · up to date"; ctx.showToast("Google Calendar up to date"); }
    },
    "cal-google-pick": (S, el, ctx) => {
      S.cal.googleLink.syncedCalendar = el.dataset.cal || "Work";
      S.cal.googleLink.status = "Connected";
      S.cal.googleLink.notice = `Syncing ${S.cal.googleLink.syncedCalendar}`;
      ctx.showToast(`Synced ${S.cal.googleLink.syncedCalendar}`);
    },
    "cal-open-invitation": (S, el) => {
      const cal = S.cal;
      if (visibleEvents(cal).some(e => e.id === el.dataset.id && canOpenInvitation(S, e))) cal.selectedEventId = el.dataset.id;
    },
    "cal-open-event": (S, el) => {
      S.cal.selectedEventId = el.dataset.id;
      S.cal.selectedReminderId = null;
      if (!P.nativeSuite) S.cal.searchOpen = false;
      S.cal.eventMenuOpen = false;
    },
    "cal-open-reminder": (S, el) => {
      if (P.nativeSuite) {
        const cal = calendarRead(S);
        const row = cal.calReminders.find(r => r.id === el.dataset.id && r.revision === Number(el.dataset.revision));
        if (S.view !== "Calendar" || !row || cal.selectedReminderId || cal.selectedEventId || cal.form || cal.monthDialogOpen || cal.availability) return;
        S.cal.selectedReminderRevision = row.revision;
        S.cal.selectedReminderOwner = S.account.records;
        closeSearch(S.cal);
      }
      S.cal.selectedReminderId = el.dataset.id;
      S.cal.selectedEventId = null;
      S.cal.reminderReview = null;
    },
    "cal-close-detail": (S) => {
      if (P.nativeSuite && S.cal.reminderReview) return;
      S.cal.selectedEventId = null;
      clearReminder(S.cal);
      S.cal.eventMenuOpen = false;
    },
    "cal-event-menu-toggle": (S) => { S.cal.eventMenuOpen = !S.cal.eventMenuOpen; },
    "cal-open-maps": (S, el, ctx) => {
      ctx.showToast(`Opening ${el.dataset.place} in Maps`);
      ctx.navTo("Maps");
    },
    "cal-join-video": (S, el, ctx) => {
      ctx.showToast(`Joining ${el.dataset.link}`);
    },
    "cal-open-source-note": (S, el, ctx) => {
      ctx.navTo("Notes", { openNoteId: el.dataset.note });
    },
    "cal-rsvp": (S, el, ctx) => {
      const ev = S.cal.events.find((e) => e.id === el.dataset.id);
      if (!ev) return;
      const next = el.dataset.rsvp;
      if (next === "No") {
        ctx.openConfirm({
          id: "cal-decline-confirm",
          title: "Decline invitation?",
          description: `${ev.title} (${fmtMin(ev.startMin)} – ${fmtMin(ev.endMin)}). No guest notification will be sent.`,
          cancelLabel: "Keep it",
          confirmLabel: "Decline",
          danger: true,
          onConfirm: () => {
            ev.rsvp = "No";
            ev.awaitingAnswer = false;
            ctx.showToast(`Declined ${ev.title}`);
          },
        });
        return false;
      }
      ev.rsvp = next;
      ev.awaitingAnswer = false;
      ctx.showToast(`Replied ${next}`);
    },
    "cal-delete-ask": (S, el, ctx) => {
      const ev = S.cal.events.find((e) => e.id === el.dataset.id);
      if (!ev) return;
      S.cal.eventMenuOpen = false;
      const scope = el.dataset.scope || "single";
      const guestless = ev.attendees.length === 0 && scope === "single";
      ctx.openConfirm({
        id: "cal-delete-confirm",
        title: "Delete event?",
        description: guestless
          ? `${ev.title}. Undo available for 10 seconds.`
          : `${ev.title} · ${ev.origin}${scope !== "single" ? ` · ${scope}` : ""}. No guest notification will be sent.`,
        cancelLabel: guestless ? "No" : "Keep it",
        confirmLabel: guestless ? "Yes" : "Delete",
        danger: true,
        onConfirm: () => {
          const snapshot = { ...ev };
          S.cal.events = S.cal.events.filter((x) => x.id !== ev.id);
          S.cal.selectedEventId = null;
          ctx.showToast(`Deleted "${snapshot.title}"`, guestless ? "Undo" : null, guestless ? () => {
            S.cal.events = [...S.cal.events, snapshot];
          } : null);
        },
      });
      return false;
    },
    "cal-rem-done": (S, el, ctx) => {
      if (P.nativeSuite) {
        const item = selectedReminder(S, el.dataset.id);
        if (item && !item.done && !S.cal.reminderReview) reviewReminder(S, item.id, "Complete");
        return;
      }
      const r = S.cal.calReminders.find((x) => x.id === el.dataset.id);
      if (!r) return;
      r.done = true;
      r.overdue = false;
      r.history = [`Completed Today at 9:48 AM`, ...r.history];
      ctx.showToast(`Completed "${r.title}"`, "Undo", () => { r.done = false; r.overdue = true; });
    },
    "cal-rem-snooze": (S, el, ctx) => {
      if (P.nativeSuite) {
        const item = selectedReminder(S, el.dataset.id);
        if (!item || item.done || item.alert === "No alert" || S.cal.reminderReview) return;
        P.datedReminders.snoozeReminder(S, item, "10m");
        ctx.showToast("Snoozed 10 min");
        return;
      }
      const r = S.cal.calReminders.find((x) => x.id === el.dataset.id);
      if (!r) return;
      r.dueMin += 10;
      r.snoozed = true;
      r.overdue = false;
      ctx.showToast("Snoozed 10 min");
    },
    "cal-rem-ask-reopen": (S, el) => reviewReminder(S, el.dataset.id, "Reopen"),
    "cal-rem-ask-reschedule": (S, el) => reviewReminder(S, el.dataset.id, "Reschedule"),
    "cal-rem-confirm": confirmReminder,
    "cal-rem-review-cancel": (S) => cancelReminderReview(S.cal),
    "cal-rem-confirm-reopen": (S, el, ctx) => {
      if (P.nativeSuite) return;
      const r = S.cal.calReminders.find((x) => x.id === el.dataset.id);
      if (r) {
        r.done = false;
        r.alert = el.dataset.alert || "At start";
      }
      S.cal.reminderReview = null;
      ctx.showToast("Reminder reopened");
    },
    "cal-rem-confirm-reschedule": (S, el, ctx) => {
      if (P.nativeSuite) return;
      const r = S.cal.calReminders.find((x) => x.id === el.dataset.id);
      if (r) {
        r.day = "2026-12-10";
        r.dueMin = 540;
        r.overdue = false;
      }
      S.cal.reminderReview = null;
      ctx.showToast("Rescheduled to Tomorrow 9:00 AM");
    },
    "cal-rem-delete": (S, el, ctx) => {
      if (P.nativeSuite) return;
      const r = P.nativeSuite ? selectedReminder(S, el.dataset.id) : S.cal.calReminders.find(x => x.id === el.dataset.id);
      if (!r || S.cal.reminderReview) return;
      const revision = r.revision;
      ctx.openConfirm({
        id: "cal-rem-del-confirm",
        title: "Delete reminder?",
        description: r.title,
        confirmLabel: "Delete",
        danger: true,
        onConfirm: () => {
          if (P.nativeSuite) {
            if (r !== selectedReminder(S, r.id) || r.revision !== revision) return;
            S.rem.items = S.rem.items.filter(item => item !== r);
          } else S.cal.calReminders = S.cal.calReminders.filter(x => x.id !== r.id);
          clearReminder(S.cal);
          ctx.showToast("Deleted reminder");
        },
      });
      return false;
    },
    "cal-quick-open": (S, el, ctx) => {
      const cal = S.cal;
      const owner = quickOwner(S);
      if (!owner || S.view !== "Calendar" || cal.form || cal.quick || cal.searchOpen || cal.selectedEventId ||
          cal.selectedReminderId || cal.availability || cal.monthDialogOpen || cal.calendarsSheetOpen) return;
      if (S.scenario === "calendar-reminder-unreadable") return ctx.showToast("This draft couldn’t be read. Nothing was replaced.");
      const kept = cal.quickDrafts.get(owner);
      const visit = ++reminderAttempt;
      const fields = kept || { id: "r-cal-" + visit, title: "", dueDate: cal.anchorDay, dueTime: "09:00",
        alert: quickAlerts[0], repeat: quickRepeats[0] };
      cal.quick = { owner, current: P.reviewOwner(S), visit, fields, kept, review: false, discard: false, error: "" };
    },
    "cal-quick": quickAction,
    "cal-new-form": (S, el) => {
      if (el.dataset.hour !== undefined && (el.dataset.day !== S.cal.anchorDay || !el.isConnected)) return;
      const startMin = Number(el.dataset.hour ?? 11) * 60;
      startForm(S, {
        editingId: null,
        editingRecurring: false,
        title: "",
        day: S.cal.anchorDay,
        allDay: false,
        startMin,
        endMin: startMin + 60,
        location: "",
        destination: "agent:alpha",
        videoLink: false,
        personInput: "",
        people: [],
        repeat: "Once",
        alert: "10 min",
        saveScope: "This event",
        notes: "",
        error: "",
      });
    },
    "cal-edit-event": (S, el) => {
      const ev = S.cal.events.find((e) => e.id === el.dataset.id);
      if (!ev) return;
      S.cal.eventMenuOpen = false;
      if (!ev.readOnly && S.cal.selectedEventId === ev.id) startForm(S, eventForm(ev));
    },
    "cal-form-back": (S) => { if (!S.confirmDialog) keepForm(S.cal); },
    "cal-form-cancel": (S) => {
      if (P.nativeSuite && !S.confirmDialog && S.cal.form?.owner === draftOwner(S)) S.cal.form = null;
    },
    "cal-draft-resume": (S, el) => {
      const draft = offeredDraft(S, el);
      if (!draft) return;
      closeSearch(S.cal);
      S.cal.drafts.delete(draft.owner);
      S.cal.form = draft;
    },
    "cal-form-discard": askDiscard,
    "cal-draft-discard": askDiscard,
    "cal-form-day": (S, el) => changeForm(S, { day: el.dataset.day }),
    "cal-form-toggle": (S, el) => changeForm(S, { [el.dataset.field]: !S.cal.form?.[el.dataset.field] }),
    "cal-form-set": (S, el) => changeForm(S, { [el.dataset.field]: el.dataset.val }),
    "cal-form-nudge": (S, el) => {
      const f = S.cal.form;
      if (!f) return;
      const delta = Number(el.dataset.delta || 15);
      if (P.nativeSuite) {
        const next = nativeStep(f, el.dataset.which, delta);
        if (next) changeForm(S, next);
        return;
      }
      if (el.dataset.which === "start") {
        const startMin = Math.max(0, Math.min(1380, f.startMin + delta));
        changeForm(S, { startMin, endMin: f.endMin <= startMin ? Math.min(1425, startMin + 30) : f.endMin });
      } else {
        changeForm(S, { endMin: Math.max(f.startMin + 15, Math.min(1425, f.endMin + delta)) });
      }
    },
    "cal-form-add-person": (S) => {
      const f = S.cal.form;
      if (!f || !f.personInput.trim()) return;
      changeForm(S, { people: [...f.people, f.personInput.trim()], personInput: "" });
    },
    "cal-form-rm-person": (S, el) => {
      const f = S.cal.form;
      if (!f) return;
      const idx = Number(el.dataset.idx);
      changeForm(S, { people: f.people.filter((_, i) => i !== idx) });
    },
    "cal-form-save": (S, _el, ctx) => {
      const f = S.cal.form;
      if (!f || !f.title.trim() || f.owner !== draftOwner(S) || S.confirmDialog) return;
      const original = f.editingId && S.cal.events.find((e) => e.id === f.editingId);
      if (f.editingId && (!original || original.readOnly || JSON.stringify(original) !== f.original)) {
        f.error = "This event changed. Close the draft and open it again.";
        return;
      }
      if (f.destination === "reminders") {
        if (P.nativeSuite) return;
        S.cal.calReminders = [
          ...S.cal.calReminders,
          { id: `cal-rem-${Date.now()}`, title: f.title.trim(), day: f.day, dueMin: f.startMin, overdue: false, done: false, snoozed: false, alert: f.alert, notes: f.notes, history: [] },
        ];
        S.cal.form = null;
        ctx.showToast("Reminder added");
        return;
      }
      const origin = f.destination === "phone:local" ? "Phone" : f.destination === "google:work" ? "Google" : "Alpha";
      const record = {
        id: f.editingId || `ev-${Date.now()}`,
        title: f.title.trim(),
        day: f.day,
        allDay: f.allDay,
        startMin: f.startMin,
        endMin: f.endMin,
        calendarId: f.destination,
        origin,
        location: f.location.trim(),
        videoLink: f.videoLink ? original?.videoLink || "meet.alpha.local/new" : "",
        notes: f.notes.trim(),
        repeat: f.repeat,
        alert: f.alert,
        rsvp: original?.rsvp ?? "Going",
        awaitingAnswer: original?.awaitingAnswer ?? false,
        readOnly: false,
        unconfirmed: original?.unconfirmed ?? false,
        sourceNoteId: original?.sourceNoteId ?? null,
        attendees: f.people.map((name) => original?.attendees.find((a) => a.name === name) ??
          { name, initials: name.slice(0, 2).toUpperCase(), role: "Invited" }),
      };
      if (f.editingId) {
        S.cal.events = S.cal.events.map((e) => (e.id === f.editingId ? record : e));
      } else {
        S.cal.events = [...S.cal.events, record];
      }
      S.cal.anchorDay = record.day;
      S.cal.form = null;
      ctx.showToast(f.editingId ? "Event updated" : "Event saved");
    },
    "cal-paused-keep": (S, _el, ctx) => { S.cal.pausedDeletion = null; ctx.showToast("Kept event"); },
    "cal-paused-confirm": (S, _el, ctx) => {
      const p = S.cal.pausedDeletion;
      if (p) S.cal.events = S.cal.events.filter((e) => e.id !== p.id);
      S.cal.pausedDeletion = null;
      ctx.showToast("Event deleted");
    },
    "cal-grant-access": (S, _el, ctx) => { S.cal.accessDenied = false; ctx.showToast("Calendar access enabled"); },
    "cal-retry-load": (S, _el, ctx) => { S.cal.loadFailed = false; ctx.showToast("Reloaded day"); },
    "cal-prop-approve": (S, _el, ctx) => {
      const p = S.cal.proposal;
      if (!askedHere(S, p) || p.dismissed || p.incomplete || p.status !== "Waiting") return;
      const ev = S.cal.events.find((e) => e.id === "ev-sync");
      if (!ev || ev.readOnly || JSON.stringify(ev) !== p.original) {
        p.status = "Unavailable";
        return;
      }
      ev.startMin = 780;
      ev.endMin = 840;
      p.status = "Saved";
      ctx.showToast("Calendar change saved");
    },
    "cal-prop-decline": (S, _el, ctx) => {
      const p = S.cal.proposal;
      if (!askedHere(S, p) || p.dismissed || p.status !== "Waiting") return;
      p.status = "Declined";
      ctx.showToast("Calendar change declined");
    },
    "cal-prop-dismiss": (S) => { S.cal.proposal.dismissed = true; },
    "cal-avail-toggle": (S, el) => {
      const av = activeAvailability(S);
      if (!av || av.id !== el.dataset.review || av.step !== "Choosing") return;
      const id = el.dataset.id;
      if (!av.offered.some((c) => c.id === id)) return;
      if (av.selected.includes(id)) av.selected = av.selected.filter((x) => x !== id);
      else if (av.selected.length < 16) av.selected.push(id);
    },
    "cal-avail-check": (S, el) => {
      const av = activeAvailability(S);
      if (!av || av.id !== el.dataset.review || av.step !== "Choosing" || !availabilityCheckable(av)) return;
      av.answer = availabilityAnswer(S.cal, av);
      av.step = av.answer ? "Answered" : "Unavailable";
    },
    "cal-avail-share": (S, el, ctx) => {
      const av = activeAvailability(S);
      if (!av || av.id !== el.dataset.review || av.step !== "Answered" || !av.answer) return;
      if (availabilityAnswer(S.cal, av) !== av.answer) {
        av.step = "Unavailable";
        av.answer = null;
        return;
      }
      closeAvailability(S);
      av.chat.messages.push({ id: `availability-${av.id}`, role: "assistant", text: av.answer, time: "Now" });
      if (av.overlay) S.assistantDetent = "Sheet";
      ctx.showToast("Availability shared");
    },
    "cal-avail-cancel": (S, el) => {
      if (el.dataset.review === S.cal.availability?.id || el.dataset.protoId === "cal-avail-overlay-scrim") closeAvailability(S);
    },
  },

  inputs: {
    "cal-quick-field": (S, el) => {
      const key = el.dataset.field;
      if (["title", "dueDate", "dueTime"].includes(key)) quickEdit(S, el, { [key]: el.value });
    },
    "cal-rem-time": (S, el) => {
      const review = S.cal.reminderReview;
      if (review?.kind === "Reschedule" && review.editing && review.attempt === Number(el.dataset.attempt)) {
        review.due = el.value;
      }
      return false;
    },
    "cal-search": (S, el) => { S.cal.searchQuery = el.value; },
    "cal-form": (S, el) => {
      changeForm(S, { [el.dataset.field]: el.value });
    },
  },

  scenarios: {
    happy: (S) => { S.cal = initialCalendarState(); },
    empty: (S) => {
      S.cal = initialCalendarState();
      S.cal.events = [];
      S.cal.calReminders = [];
    },
    offline: (S) => {
      S.cal = initialCalendarState();
      S.cal.partialPhone = true;
      S.cal.googleLink.status = "Paused";
      S.cal.googleLink.notice = "Offline — showing cached events";
    },
    "signed-out": (S) => {
      S.cal = initialCalendarState();
      S.cal.googleLink.status = "NotConnected";
      S.cal.accessDenied = true;
    },
    availability: (S, ctx) => {
      S.cal = initialCalendarState();
      S.assistantDetent = "Bar";
      const chat = S.assistant.conversations.find((c) => c.id === S.assistant.conversationId);
      const request = { id: "availability-request", role: "user", text: "Am I free this afternoon?", time: "Now" };
      chat.messages.push(request);
      openAvailability(S, ctx, chat, request, availabilityWindow(request.text.toLowerCase()), true);
    },
    "deletions-undo": (S) => {
      S.cal = initialCalendarState();
      S.cal.pausedDeletion = { id: "ev-dentist", title: "Dentist Checkup" };
    },
    "*": (S) => {
      keepForm(S.cal);
      closeSearch(S.cal);
      closeAvailability(S);
      if (P.nativeSuite) {
        S.cal.quick = null;
        clearReminder(S.cal);
      }
      S.cal.loadFailed = false;
      S.cal.accessDenied = false;
      S.cal.partialPhone = false;
    },
  },

  reply: (S, text, ctx) => {
    if (P.nativeSuite && S.view === "Calendar" && (S.cal.quick || S.cal.reminderReview)) return;
    const t = text.toLowerCase();
    const chat = S.assistant.conversations.find((c) => c.id === S.assistant.conversationId);
    const request = chat?.messages.at(-1);
    if (request?.role !== "user" || request.text !== text || request.quote || request.attachments || S.assistant.composerMode === "sensitive") return;
    if (P.nativeSuite) {
      const move = calendarMove(S, text, ctx);
      if (move) return move;
    }
    const range = availabilityWindow(t);
    if (range !== undefined) {
      if (!range) return { text: "Ask for a time range today, such as 1 PM to 2 PM." };
      if (!availabilityVisible(S)) return { text: "Ask from Home or Calendar while Alpha is visible." };
      if (S.cal.accessDenied || S.cal.loadFailed || S.cal.partialPhone || S.scenario === "loading") {
        return { text: "I couldn’t verify your calendars. Nothing was shared." };
      }
      openAvailability(S, ctx, chat, request, range);
      return { text: "Choose which calendars to check." };
    }
    if (!P.nativeSuite && /^(move|change) (the )?design review( today)? to 1(:00)? ?pm[.!]?$/.test(t)) {
      const event = S.cal.events.find((e) => e.id === "ev-sync");
      if (!event || event.readOnly || event.startMin !== 615 || event.endMin !== 675) return { text: "Check the event in Calendar first." };
      const currentOwner = P.reviewOwner(S);
      if (!currentOwner) return { text: "Wait until Alpha finishes checking your account." };
      S.cal.proposal.currentOwner = currentOwner;
      S.cal.proposal.request = request;
      S.cal.proposal.original = JSON.stringify(event);
      S.cal.proposal.status = "Waiting";
      S.cal.proposal.dismissed = false;
      return { text: "I prepared a calendar change for your review:", slot: "assistant/calendar" };
    }
    return undefined;
  },

  onNavigate: (S, view) => {
    if (S.confirmDialog?.id === "cal-discard-confirm") S.confirmDialog = null;
    if (view !== "Calendar") {
      keepForm(S.cal);
      closeSearch(S.cal);
      S.cal.monthDialogOpen = false;
      S.cal.calendarsSheetOpen = false;
    }
    closeAvailability(S);
    if (P.nativeSuite && view !== "Calendar") {
      S.cal.quick = null;
      clearReminder(S.cal);
    }
  },

  onBack: (S) => {
    const cal = S.cal;
    if (cal.availability) { closeAvailability(S); return true; }
    if (S.view !== "Calendar") return false;
    if (cal.quick) { quickBack(cal); return true; }
    if (cal.reminderReview) { cancelReminderReview(cal); return true; }
    if (cal.monthDialogOpen) { cal.monthDialogOpen = false; return true; }
    if (cal.calendarsSheetOpen) { cal.calendarsSheetOpen = false; return true; }
    if (cal.form) { keepForm(cal); return true; }
    if (cal.selectedEventId || cal.selectedReminderId) {
      cal.selectedEventId = null;
      clearReminder(cal);
      cal.eventMenuOpen = false;
      return true;
    }
    if (cal.searchOpen) { closeSearch(cal); return true; }
    return false;
  },
});
})();
