(() => {
const P = window.AlphaProto;
const { ui } = P;
const { esc, fmtTime, fmtStopwatch } = ui;

const ALARM_SOUNDS = [
  { id: "radar", label: "Radar" },
  { id: "chime", label: "Chime" },
  { id: "pulse", label: "Pulse" },
  { id: "gentle", label: "Gentle" },
  { id: "classic", label: "Classic" },
];
const TIMER_PRESETS = [
  { label: "1m", sec: 60 },
  { label: "3m", sec: 180 },
  { label: "5m", sec: 300 },
  { label: "10m", sec: 600 },
  { label: "15m", sec: 900 },
  { label: "30m", sec: 1800 },
];
const SNOOZE_OPTIONS = P.nativeSuite ? [5, 10, 15, 20, 30] : [1, 5, 9, 10, 15, 20, 30, 45, 60];
const alarmChoices = new Map([
  ["snoozeMin", { id: "clk-ed-snooze", title: "Snooze duration", options: SNOOZE_OPTIONS.map(id => ({ id, label: `${id}m` })) }],
]);
if (!P.nativeSuite) alarmChoices.set("sound", { id: "clk-ed-sound", title: "Alarm sound", options: ALARM_SOUNDS });
const ALARM_DAYS = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
const WORLD_CATALOG = [
  { id: "nyc", city: "New York", region: "United States", offsetHrs: 3, abbr: "EST", dayDelta: "Today" },
  { id: "lon", city: "London", region: "United Kingdom", offsetHrs: 8, abbr: "GMT", dayDelta: "Today" },
  { id: "ber", city: "Berlin", region: "Germany", offsetHrs: 9, abbr: "CET", dayDelta: "Today" },
  { id: "tok", city: "Tokyo", region: "Japan", offsetHrs: 17, abbr: "JST", dayDelta: "Tomorrow" },
  { id: "syd", city: "Sydney", region: "Australia", offsetHrs: 19, abbr: "AEDT", dayDelta: "Tomorrow" },
  { id: "sin", city: "Singapore", region: "Singapore", offsetHrs: 16, abbr: "SGT", dayDelta: "Tomorrow" },
  { id: "sao", city: "Sao Paulo", region: "Brazil", offsetHrs: 5, abbr: "BRT", dayDelta: "Today" },
];

const REM_COLORS = [
  { id: "accent", label: "Accent" },
  { id: "blue", label: "Blue" },
  { id: "green", label: "Green" },
  { id: "amber", label: "Amber" },
  { id: "rose", label: "Rose" },
  { id: "violet", label: "Violet" },
];
const REM_ICONS = [
  { id: "list", label: "List", icon: "list" },
  { id: "home", label: "Home", icon: "calendarDays" },
  { id: "work", label: "Work", icon: "workflows" },
  { id: "shopping", label: "Shopping", icon: "ticket" },
  { id: "personal", label: "Personal", icon: "contacts" },
  { id: "star", label: "Star", icon: "star" },
  { id: "bookmark", label: "Bookmark", icon: "bookmark" },
  { id: "quick", label: "Quick", icon: "zap" },
];

function initialClockState() {
  return {
    tab: P.nativeSuite ? "Alarms" : "World",
    nowSec: 9 * 3600 + 48 * 60 + 12, // 09:48:12
    deliveryWarning: "", // "" | "exact"
    cityPicker: null,
    cityMenuId: null,
    cities: [
      { id: "nyc", city: "New York", region: "United States", offsetHrs: 3, abbr: "EST", dayDelta: "Today" },
      { id: "lon", city: "London", region: "United Kingdom", offsetHrs: 8, abbr: "GMT", dayDelta: "Today" },
      { id: "tok", city: "Tokyo", region: "Japan", offsetHrs: 17, abbr: "JST", dayDelta: "Tomorrow" },
    ],
    alarmMenu: null,
    alarmRevision: 0,
    alarmEditor: null, // null | { id, hour, minute, ampm, days[], label, sound, snoozeMin, vibrate }
    missedAlarms: [], // [{ id, time, label }]
    mutedAlertId: null,
    alarms: [
      { id: "al-1", hour: 6, minute: 30, ampm: "AM", days: [1, 2, 3, 4, 5], label: "Wake up", sound: "radar", snoozeMin: 10, vibrate: true, enabled: true, status: "Idle", snoozeUntilSec: 0 },
      { id: "al-2", hour: 8, minute: 0, ampm: "AM", days: [1, 3, 5], label: "Morning brief", sound: "chime", snoozeMin: 10, vibrate: true, enabled: true, status: "Idle", snoozeUntilSec: 0 },
      { id: "al-3", hour: 9, minute: 30, ampm: "AM", days: [], label: "Take vitamins", sound: "gentle", snoozeMin: 10, vibrate: false, enabled: false, status: "Idle", snoozeUntilSec: 0 },
    ],
    newTimerPage: null, // null | { h, m, s, label }
    timers: [
      { id: "tm-1", label: "Pour-over coffee", totalSec: 240, remainSec: 240, status: "Ready" },
      { id: "tm-2", label: "Stretch break", totalSec: 900, remainSec: 900, status: "Ready" },
    ],
    stopwatch: {
      running: false,
      elapsedMs: 0,
      lapStartMs: 0,
      laps: [], // [{ num, splitMs, totalMs }]
    },
  };
}

function initialRemindersState() {
  const rem = {
    owner: "alex@alphacompute.ai",
    view: "Overview", // "Overview" | "Smart:Today" | "Smart:Scheduled" | "Smart:All" | "Smart:Overdue" | "Smart:Flagged" | "Smart:Completed" | "List:<id>"
    searchQuery: "",
    sortBy: "due", // "due" | "priority" | "title" | "created"
    sortDescending: false,
    filterPriority: "all", // "all" | "high" | "medium" | "low"
    showCompleted: false,
    sortMenuOpen: false,
    quickTitle: "",
    quickDay: "none",
    manageListId: null,
    listDialog: null, // null | { id, name, color, icon }
    deleteListId: null,
    editor: null, // null | { id, title, notes, hasDate, date, hasTime, time, repeat, alert, listId, priority, flagged, subpage, conflict }
    syncError: "",
    dueAlertId: null,
    agentProposal: {
      id: "rem-prop-1",
      status: "Waiting", // "Waiting" | "Accepted" | "Declined"
      title: "Renew passport before March trip",
      dueLabel: "Fri, Dec 11 · 9:00 AM",
      listName: "Personal",
      priority: "High",
    },
    lists: [
      { id: "default", name: "Reminders", color: "accent", icon: "list", isDefault: true },
      { id: "work", name: "Work", color: "blue", icon: "work", isDefault: false },
      { id: "groceries", name: "Groceries", color: "green", icon: "shopping", isDefault: false },
      { id: "personal", name: "Personal", color: "violet", icon: "personal", isDefault: false },
    ],
    items: [
      { id: "r-1", title: "Send EVT2 battery report", notes: "Include overnight thermal curve CSV.", listId: "work", dueDate: "2026-12-09", dueTime: "09:00", overdue: true, repeat: "None", alert: "At due time", priority: "High", flagged: true, done: false, snoozed: false, createdOrder: 1 },
      { id: "r-2", title: "Review Q1 hardware BOM", notes: "Check camera module pricing.", listId: "work", dueDate: "2026-12-09", dueTime: "15:00", overdue: false, repeat: "Weekly", alert: "15 minutes before", priority: "Medium", flagged: false, done: false, snoozed: false, createdOrder: 2 },
      { id: "r-3", title: "Pick up dry cleaning", notes: "Ticket #418", listId: "personal", dueDate: "2026-12-09", dueTime: "18:00", overdue: false, repeat: "None", alert: "At due time", priority: "None", flagged: false, done: false, snoozed: false, createdOrder: 3 },
      { id: "r-4", title: "Oat milk & espresso beans", notes: "", listId: "groceries", dueDate: "2026-12-10", dueTime: "", overdue: false, repeat: "None", alert: "No alert", priority: "Low", flagged: false, done: false, snoozed: false, createdOrder: 4 },
      { id: "r-5", title: "Submit expense report", notes: "Tokyo travel receipts", listId: "work", dueDate: "2026-12-08", dueTime: "17:00", overdue: false, repeat: "Monthly", alert: "At due time", priority: "Medium", flagged: false, done: true, snoozed: false, createdOrder: 5 },
    ],
  };
  if (P.nativeSuite) {
    rem.items.forEach(item => { item.revision = 1; });
    const expense = rem.items.find(r => r.id === "r-5");
    expense.repeat = "None";
    expense.history = [{ due: "2026-12-08T17:00", completed: "2026-12-08T17:11", skipped: 0 }];
  }
  return rem;
}

// spec/app/calendar/index.md, "Story: See reminders among my events"
function confirmedReminders(S) {
  return S.account.signedIn && S.account.email === S.rem.owner && S.account.profileStatus === "ready"
    && S.account.signIn.step === "Closed" && S.account.records.agentState === "Ready"
    && !["loading", "offline", "signed-out"].includes(S.scenario) && !S.rem.syncError;
}

function nextRevision(S, item) {
  return confirmedReminders(S) && (!item || item.revision) ? (item?.revision || 0) + 1 : 0;
}

function reminderNow(S) {
  return Date.UTC(2026, 11, 9) + S.clk.nowSec * 1000;
}

function stamp(ms) {
  return new Date(ms).toISOString().slice(0, 16);
}

function dueStamp(item) {
  return item.dueDate && item.dueDate + "T" + (item.dueTime || "09:00");
}

function updateReminder(S, item, changes) {
  Object.assign(item, changes, { revision: nextRevision(S, item) });
  if (S.cal?.selectedReminderId === item.id && S.cal.selectedReminderOwner === S.account.records) {
    S.cal.selectedReminderRevision = item.revision;
  }
}

// spec/app/reminders/index.md, "Completing a reminder holds a five-second Undo snapshot and advances a repeating reminder to its next due day"
function nextOccurrence(due, repeat) {
  const date = new Date(due + "Z");
  const months = { Monthly: 1, "Every 3 months": 3, "Every 6 months": 6, Yearly: 12 }[repeat];
  if (months) {
    const day = date.getUTCDate();
    date.setUTCMonth(date.getUTCMonth() + months + 1, 0);
    date.setUTCDate(Math.min(day, date.getUTCDate()));
  } else {
    date.setUTCDate(date.getUTCDate() + (repeat === "Weekly" ? 7 : repeat === "Biweekly" ? 14 : 1));
    if (repeat === "Weekdays" || repeat === "Weekends") {
      while ([0, 6].includes(date.getUTCDay()) !== (repeat === "Weekends")) date.setUTCDate(date.getUTCDate() + 1);
    }
  }
  return stamp(date);
}

function toggleReminder(S, item, ctx) {
  if (item.done) {
    updateReminder(S, item, { done: false, snoozed: false, snoozedUntil: null });
    ctx.showToast("Reminder reopened");
    return;
  }
  const original = { ...item, history: item.history || [], snoozedUntil: item.snoozedUntil || null };
  const now = reminderNow(S);
  const due = dueStamp(item);
  const next = { done: true, overdue: false, snoozed: false, snoozedUntil: null, history: [...original.history] };
  if (due) {
    let skipped = 0;
    if (item.repeat !== "None") {
      const lead = item.alert === "1 hour before" ? 60 : parseInt(item.alert, 10) || 0;
      let following = nextOccurrence(due, item.repeat);
      while (Date.parse(following + "Z") - lead * 60000 <= now) {
        following = nextOccurrence(following, item.repeat);
        skipped++;
      }
      next.dueDate = following.slice(0, 10);
      next.done = false;
    }
    next.history = [...original.history, { due, completed: stamp(now), skipped }].slice(-32);
  }
  updateReminder(S, item, next);
  const revision = item.revision;
  const account = S.account.records;
  ctx.showToast(`Completed "${item.title}"`, "Undo", () => {
    if (account === S.account.records && S.rem.items.includes(item) && item.revision === revision && item.history === next.history) {
      updateReminder(S, item, original);
    }
  });
}

function snoozeReminder(S, item, duration) {
  const now = reminderNow(S);
  const until = duration === "Tomorrow" ? Date.UTC(2026, 11, 10, 9) : now + (duration === "1h" ? 60 : 10) * 60000;
  updateReminder(S, item, { snoozed: true, snoozedUntil: stamp(until), overdue: false });
}

if (P.nativeSuite) P.datedReminders = { confirmedReminders, reminderNow, stamp, dueStamp, toggleReminder, snoozeReminder, updateReminder };

function fmtClockHms(totalSec) {
  const s = ((totalSec % 86400) + 86400) % 86400;
  const h24 = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const sec = s % 60;
  const ampm = h24 >= 12 ? "PM" : "AM";
  const h12 = h24 % 12 || 12;
  return { hms: `${h12}:${String(m).padStart(2, "0")}:${String(sec).padStart(2, "0")}`, hm: `${h12}:${String(m).padStart(2, "0")}`, ampm, isDay: h24 >= 6 && h24 < 18 };
}

function fmtAlarmTime(a) {
  return `${a.hour}:${String(a.minute).padStart(2, "0")} ${a.ampm}`;
}

function fmtAlarmDays(days) {
  if (!days || days.length === 0) return "One-time";
  if (days.length === 7) return "Every day";
  const key = [...days].sort().join(",");
  if (key === "1,2,3,4,5") return "Weekdays";
  if (key === "0,6") return "Weekends";
  return [...days].sort().map((d) => ALARM_DAYS[d].slice(0, 3)).join(", ");
}

function alarmCountdown(a, nowSec) {
  if (a.status === "Snoozed") return `in ${Math.ceil((a.snoozeUntilSec - nowSec) / 60)}m`;
  let h24 = a.hour % 12;
  if (a.ampm === "PM") h24 += 12;
  const target = h24 * 3600 + a.minute * 60;
  const cur = nowSec % 86400;
  const diff = target > cur ? target - cur : 86400 - cur + target;
  const hrs = Math.floor(diff / 3600);
  const mins = Math.floor((diff % 3600) / 60);
  return hrs > 0 ? `in ${hrs}h ${mins}m` : `in ${Math.max(1, mins)}m`;
}

function activeTimerForHome(clk) {
  return clk.timers.find((t) => t.status === "Ringing") || clk.timers.find((t) => t.status === "Running") || null;
}

function renderTimerRingSvg(remainSec, totalSec, ringing) {
  const r = 26;
  const circ = 2 * Math.PI * r;
  const pct = totalSec > 0 ? Math.max(0, Math.min(1, remainSec / totalSec)) : 0;
  const offset = circ * (1 - pct);
  return `<div class="clk-timer-ring-wrap" role="progressbar" aria-valuenow="${Math.round(pct * 100)}" aria-valuemin="0" aria-valuemax="100">
    <svg viewBox="0 0 64 64" aria-hidden="true">
      <circle cx="32" cy="32" r="${r}" fill="none" stroke="var(--accent)" stroke-width="5"/>
      <circle cx="32" cy="32" r="${r}" fill="none" stroke="${ringing ? "var(--destructive)" : "var(--alpha)"}" stroke-width="5" stroke-linecap="round" stroke-dasharray="${circ.toFixed(1)}" stroke-dashoffset="${offset.toFixed(1)}"/>
    </svg>
    <span style="position:absolute;font-size:var(--text-xs);font-weight:700" class="tabular">${ringing ? "0:00" : esc(fmtTime(remainSec))}</span>
  </div>`;
}

/* ============================================================================
   Clock Views
   ============================================================================ */
function clockControl(item, row, slot = row?.index) {
  return {
    "data-id": item.id, "data-clock-row": P.nativeSuite && row?.label ? slot : undefined, ...ui.native(row?.label),
    "data-story": 'spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"',
    "data-quint": "screenStepAllowed",
  };
}

function cityResults(clk) {
  if (!clk.cityPicker) return [];
  const query = clk.cityPicker.query.trim().toLowerCase();
  const pinned = clk.cities;
  return WORLD_CATALOG.filter(c => c.city.toLowerCase().includes(query) || c.region.toLowerCase().includes(query))
    .map((item, index) => {
      const added = pinned.some(c => c.id === item.id);
      if (added || pinned.length >= 24) return { item, index, added };
      return {
        item, index, action: "clk-city-add", label: "Add city in result position " + (index + 1),
        arrived: after => after?.title === "World Clock" && !clk.cityPicker && clk.cities.length === pinned.length + 1 &&
          pinned.every((city, i) => clk.cities[i] === city) && clk.cities.at(-1).id === item.id &&
          after.controls.some(c => c.clockRow?.item === clk.cities.at(-1) && c.clockRow.index === pinned.length),
      };
    });
}

function renderWorldTab(clk) {
  const local = fmtClockHms(clk.nowSec);
  const rows = clk.cityPicker ? [] : clockRows(clk);
  return `<div class="prod-stack" data-proto-id="clk-world-tab">
    <div class="clk-hero" data-proto-id="clk-local-hero">
      <div class="prod-row" style="align-items:baseline;justify-content:center">
        <span class="clk-hero-time">${esc(local.hms)}</span>
        <span class="prod-muted" style="font-size:var(--text-lg);font-weight:var(--weight-semibold)">${local.ampm}</span>
      </div>
      <div class="prod-muted">Wed, Dec 9 · PST</div>
    </div>

    <div class="prod-row-between">
      <h2 class="list-heading" style="padding-left:0.25rem">World cities</h2>
      ${ui.button({ label: "Add city", size: "sm", icon: "plus", variant: "secondary", act: "clk-city-sheet-open", attrs: ui.native("Add city"), id: "clk-add-city-btn" })}
    </div>

    ${clk.cities.length === 0 ? ui.emptyState({
      id: "clk-world-empty",
      icon: "clock",
      title: "No cities",
      detail: "Add a city to track another time zone.",
      action: P.nativeSuite ? "" : ui.button({ label: "Add city", size: "sm", icon: "plus", act: "clk-city-sheet-open", id: "clk-world-empty-add" }),
    }) : ui.listGroup({
      id: "clk-cities-list",
      rows: clk.cities.map((c, idx) => {
        const ct = fmtClockHms(clk.nowSec + c.offsetHrs * 3600);
        const sign = c.offsetHrs >= 0 ? "+" : "";
        return `<div data-proto-id="clk-city-wrap-${esc(c.id)}">
          ${ui.listRow({
            id: `clk-city-${c.id}`,
            title: esc(c.city),
            detail: `${c.dayDelta} · ${sign}${c.offsetHrs}h · ${c.abbr}`,
            leading: `<span class="list-row-icon">${ui.icon(ct.isDay ? "sun" : "moon", "ico-sm")}</span>`,
            trailing: `<div class="prod-row">
              <strong class="tabular" style="font-size:var(--text-lg);font-weight:var(--weight-medium)">${esc(ct.hm)} <span class="prod-meta">${ct.ampm}</span></strong>
              ${ui.iconBtn({ icon: "more", ariaLabel: `${c.city} options`, act: "clk-city-menu", attrs: clockControl(c, rows[idx]), id: `clk-city-menu-${c.id}` })}
            </div>`,
          })}
          ${clk.cityMenuId === c.id ? `<div class="prod-wrap" style="padding:0 1rem 0.625rem" data-proto-id="clk-city-actions-${esc(c.id)}"${P.nativeSuite ? ' role="menu" aria-label="City options" data-native-title="City options"' : ""}>
            ${idx > 0 ? ui.button({ label: "Move up", size: "sm", variant: "secondary", act: "clk-city-move", attrs: { "data-id": c.id, "data-dir": "-1" }, id: `clk-city-up-${c.id}` }) : ""}
            ${idx < clk.cities.length - 1 ? ui.button({ label: "Move down", size: "sm", variant: "secondary", act: "clk-city-move", attrs: { "data-id": c.id, "data-dir": "1" }, id: `clk-city-down-${c.id}` }) : ""}
            ${ui.button({ label: "Remove", size: "sm", variant: "destructive", act: "clk-city-rm", attrs: { "data-id": c.id }, id: `clk-city-rm-${c.id}` })}
          </div>` : ""}
        </div>`;
      }),
    })}
  </div>`;
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
function clockRows(clk) {
  if (!P.nativeSuite || clk.alarmEditor || clk.newTimerPage || ringingAlert(clk)) return [];
  if (clk.tab === "World") {
    if (clk.cityPicker) return cityResults(clk);
    if (clk.cityMenuId) return [];
    const pinned = clk.cities;
    return pinned.map((item, index) => ({
      item, index, action: "clk-city-menu", label: "City options in position " + (index + 1),
      arrived: after => after?.title === "City options" && clk.cityMenuId === item.id && clk.cities === pinned &&
        after.page.dataset.protoId === "clk-city-actions-" + item.id,
    }));
  }
  const menu = clk.alarmMenu;
  if (menu) {
    const { item, index } = menu;
    return clk.tab === "Alarms" && item.status === "Idle" && clk.alarms[index] === item
      ? [{ item, index, menu, action: "clk-alarm-edit", label: "Edit" }] : [];
  }
  if (clk.tab === "Alarms") return clk.alarms.slice(0, 64).map((item, index) => {
    if (item.status !== "Idle") return { item, index };
    const suffix = clk.alarms.length === 1 ? "" : " in row " + (index + 1);
    return {
      item, index, action: "clk-alarm-edit", label: "Edit alarm" + suffix,
      options: { item, index, action: "clk-alarm-menu", label: "Alarm options" + suffix },
    };
  });
  if (clk.tab !== "Timers") return [];
  const running = clk.timers.filter(t => t.status === "Running").length;
  const paused = clk.timers.filter(t => t.status === "Paused").length;
  return clk.timers.slice(0, 16).map((item, index) => {
    const pause = item.status === "Running";
    if ((!pause && item.status !== "Paused") || item.remainSec <= 0) return { item, index };
    const verb = pause ? "Pause" : "Resume";
    return {
      item, index, action: pause ? "clk-timer-pause" : "clk-timer-start",
      label: (pause ? running : paused) === 1 ? verb : verb + " timer in row " + (index + 1),
      endpoint: pause ? clk.nowSec + item.remainSec : item.remainSec,
    };
  });
}
P.clockRows = clockRows;

function renderAlarmsTab(clk) {
  const next = clk.alarms.find((a) => a.enabled && a.status !== "Ringing");
  const rows = clockRows(clk);
  const menu = clk.alarmMenu;
  return `<div class="prod-stack" data-proto-id="clk-alarms-tab">
    <div class="prod-row-between">
      ${next ? `<span class="prod-pill alpha" data-proto-id="clk-next-alarm-pill">${esc(fmtAlarmTime(next))} · ${esc(alarmCountdown(next, clk.nowSec))}</span>` : `<span class="prod-meta">No upcoming alarms</span>`}
      ${ui.button({ label: P.nativeSuite ? "New alarm" : "Add alarm", size: "sm", icon: "plus", act: "clk-alarm-new", attrs: ui.native("New alarm"), id: "clk-add-alarm-btn" })}
    </div>

    ${clk.missedAlarms.map((m) => ui.banner({
      id: `clk-missed-${m.id}`,
      variant: "warn",
      text: `Missed alarm: ${esc(m.time)} · ${esc(m.label)}`,
      action: ui.button({ label: "Dismiss", size: "sm", variant: "secondary", act: "clk-missed-dismiss", attrs: { "data-id": m.id }, id: `clk-missed-dis-${m.id}` }),
    })).join("")}

    ${clk.alarms.length === 0 ? ui.emptyState({
      id: "clk-alarms-empty",
      icon: "alarm",
      title: "No alarms",
      detail: "Add an alarm to wake up or stay on schedule.",
      action: P.nativeSuite ? "" : ui.button({ label: "Add alarm", size: "sm", icon: "plus", act: "clk-alarm-new", id: "clk-alarms-empty-add" }),
    }) : ui.listGroup({
      id: "clk-alarms-list",
      rows: clk.alarms.map((a, index) => `<div data-proto-id="clk-alarm-wrap-${esc(a.id)}">
        <div class="list-row" style="align-items:center">
          <button type="button" class="list-row-body" style="text-align:left" data-act="clk-alarm-edit" data-id="${esc(a.id)}" data-proto-id="clk-alarm-open-${esc(a.id)}"
            data-story='spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"' data-quint="screenStepAllowed"
            ${!menu && rows[index]?.label ? `data-native-control="${rows[index].label}" data-clock-row="${index}"` : ""}>
            <span class="clk-alarm-time">${esc(fmtAlarmTime(a))}</span>
            <span class="list-row-sub">${esc(a.label || "Alarm")} · ${esc(fmtAlarmDays(a.days))}</span>
            ${a.status === "Ringing" ? `<span style="margin-top:0.25rem">${ui.statusDot({ status: "error", label: "Ringing" })}</span>` : ""}
            ${a.status === "Snoozed" ? `<span style="margin-top:0.25rem">${ui.statusDot({ status: "warn", label: `Snoozed · ${alarmCountdown(a, clk.nowSec)}` })}</span>` : ""}
          </button>
          <div class="list-row-end">
            ${ui.switchEl({ checked: a.enabled, ariaLabel: `Toggle ${a.label || fmtAlarmTime(a)}`, act: "clk-alarm-toggle", attrs: { "data-id": a.id }, id: `clk-alarm-sw-${a.id}` })}
            ${ui.iconBtn({ icon: "more", ariaLabel: "Alarm options", act: "clk-alarm-menu", attrs: clockControl(a, rows[index]?.options), id: `clk-alarm-menu-${a.id}` })}
          </div>
        </div>
        ${a.status === "Ringing" || a.status === "Snoozed" ? `<div class="prod-row" style="padding:0 1rem 0.625rem">
          ${a.status === "Ringing" ? ui.button({ label: `Snooze ${a.snoozeMin}m`, size: "sm", variant: "secondary", act: "clk-alarm-snooze", attrs: { "data-id": a.id }, id: `clk-al-snooze-${a.id}` }) : ""}
          ${ui.button({ label: "Dismiss", size: "sm", variant: "destructive", act: "clk-alarm-dismiss", attrs: { "data-id": a.id }, id: `clk-al-dismiss-${a.id}` })}
        </div>` : ""}
        ${menu?.item.id === a.id ? `<div class="prod-row" style="padding:0 1rem 0.625rem" data-proto-id="clk-al-actions-${esc(a.id)}"${P.nativeSuite ? ' role="menu" aria-label="Alarm options" data-native-title="Alarm options"' : ""}>
          ${ui.button({ label: "Edit", size: "sm", variant: "secondary", act: "clk-alarm-edit", attrs: clockControl(a, rows[0], 0), id: `clk-al-edit-${a.id}` })}
          ${ui.button({ label: "Delete", size: "sm", variant: "destructive", act: "clk-alarm-delete", attrs: { "data-id": a.id }, id: `clk-al-del-${a.id}` })}
        </div>` : ""}
      </div>`),
    })}
  </div>`;
}

function canCreateTimer(clk, totalSec) {
  return clk.timers.length < 16 && totalSec >= 1 && totalSec <= 86400;
}

function createTimer(clk, totalSec, label) {
  if (!canCreateTimer(clk, totalSec)) return false;
  clk.timers = [{ id: `tm-${Date.now()}`, label, totalSec, remainSec: totalSec, status: "Running" }, ...clk.timers];
  return true;
}

const timerControl = {
  "data-story": 'spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"',
  "data-quint": "screenStepAllowed",
};

function newTimerButton() {
  return ui.iconBtn({
    icon: "plus", variant: "primary", ariaLabel: "New timer", act: "clk-timer-new-open",
    attrs: { ...timerControl, ...ui.native("New timer") }, id: "clk-timer-new-btn",
  });
}

function renderTimersTab(clk) {
  const rows = clockRows(clk);
  return `<div class="prod-stack" data-proto-id="clk-timers-tab">
    <div class="prod-row-between">
      <div class="prod-wrap" style="flex:1" data-proto-id="clk-timer-presets">
        ${TIMER_PRESETS.map((p) => ui.chip({
          label: p.label,
          act: "clk-timer-preset",
          attrs: { "data-sec": String(p.sec), "data-label": `${p.label} timer`, disabled: !canCreateTimer(clk, p.sec), ...ui.native(p.label) },
          id: `clk-preset-${p.label}`,
        })).join("")}
      </div>
      ${P.nativeSuite ? newTimerButton() : ""}
    </div>

    ${clk.timers.length === 0 ? ui.emptyState({
      id: "clk-timers-empty",
      icon: "timer",
      title: "No timers",
      detail: "Pick a quick preset or create a custom countdown.",
    }) : clk.timers.map((t, index) => {
      const dot = t.status === "Ringing" ? "error" : t.status === "Running" ? "busy" : t.status === "Paused" ? "warn" : "idle";
      const toggle = {
        "data-id": t.id, "data-clock-row": rows[index]?.index, ...ui.native(rows[index]?.label),
        "data-story": 'spec/app/clock/timers.md, "Story: Run multiple countdown timers"', "data-quint": t.status === "Running" ? "pause" : "resume",
      };
      return `<div class="clk-timer-card" data-proto-id="clk-timer-${esc(t.id)}">
        <div class="prod-row-between">
          <div class="prod-row" style="gap:0.75rem">
            ${renderTimerRingSvg(t.remainSec, t.totalSec, t.status === "Ringing")}
            <div>
              <div style="font-weight:var(--weight-semibold)">${esc(t.label || "Timer")}</div>
              <div class="prod-meta">${t.status === "Ringing" ? "Time's up" : `Total ${esc(fmtTime(t.totalSec))}`}</div>
              <div style="margin-top:0.25rem">${ui.statusDot({ status: dot, label: t.status })}</div>
            </div>
          </div>
          ${ui.iconBtn({ icon: "trash", ariaLabel: `Delete ${t.label}`, act: "clk-timer-delete", attrs: { "data-id": t.id }, id: `clk-tm-del-${t.id}` })}
        </div>
        <div class="prod-row">
          ${t.status === "Ready" ? ui.button({ label: "Start", size: "sm", icon: "play", act: "clk-timer-start", attrs: { "data-id": t.id }, id: `clk-tm-start-${t.id}`, full: true }) : ""}
          ${t.status === "Running" ? [
            ui.button({ label: "Pause", size: "sm", variant: "secondary", icon: "pause", act: "clk-timer-pause", attrs: toggle, id: `clk-tm-pause-${t.id}`, full: true }),
            ui.button({ label: "+1:00", size: "sm", variant: "secondary", act: "clk-timer-plus1", attrs: { "data-id": t.id }, id: `clk-tm-p1-${t.id}` }),
            ui.button({ label: "Reset", size: "sm", variant: "ghost", act: "clk-timer-reset", attrs: { "data-id": t.id }, id: `clk-tm-rst-${t.id}` }),
          ].join("") : ""}
          ${t.status === "Paused" ? [
            ui.button({ label: "Resume", size: "sm", icon: "play", act: "clk-timer-start", attrs: toggle, id: `clk-tm-resume-${t.id}`, full: true }),
            ui.button({ label: "+1:00", size: "sm", variant: "secondary", act: "clk-timer-plus1", attrs: { "data-id": t.id }, id: `clk-tm-p1-${t.id}` }),
            ui.button({ label: "Reset", size: "sm", variant: "ghost", act: "clk-timer-reset", attrs: { "data-id": t.id }, id: `clk-tm-rst-${t.id}` }),
          ].join("") : ""}
          ${t.status === "Ringing" ? [
            ui.button({ label: "Stop", size: "sm", variant: "destructive", act: "clk-timer-stop", attrs: { "data-id": t.id }, id: `clk-tm-stop-${t.id}`, full: true }),
            ui.button({ label: "+1:00", size: "sm", variant: "secondary", act: "clk-timer-plus1", attrs: { "data-id": t.id }, id: `clk-tm-p1-${t.id}` }),
          ].join("") : ""}
        </div>
      </div>`;
    }).join("")}
  </div>`;
}

function renderStopwatchTab(clk) {
  const sw = clk.stopwatch;
  const currentSplit = sw.elapsedMs - sw.lapStartMs;
  const fastest = sw.laps.length >= 2 ? Math.min(...sw.laps.map((l) => l.splitMs)) : -1;
  const slowest = sw.laps.length >= 2 ? Math.max(...sw.laps.map((l) => l.splitMs)) : -1;
  return `<div class="prod-stack" data-proto-id="clk-stopwatch-tab">
    <div class="clk-stopwatch-readout" data-proto-id="clk-sw-readout">
      <div class="clk-stopwatch-time">${esc(fmtStopwatch(sw.elapsedMs))}</div>
      ${sw.laps.length > 0 ? `<div class="prod-meta tabular">Lap ${sw.laps.length + 1} · ${esc(fmtStopwatch(currentSplit))}</div>` : `<div class="prod-meta">Ready</div>`}
    </div>

    <div class="prod-row" data-proto-id="clk-sw-controls">
      ${sw.running
        ? ui.button({ label: "Lap", variant: "secondary", act: "clk-sw-lap", disabled: P.nativeSuite && sw.laps.length >= 200, attrs: ui.native("Lap"), id: "clk-sw-lap", full: true })
        : ui.button({ label: "Reset", variant: "secondary", act: "clk-sw-reset", disabled: sw.elapsedMs === 0, id: "clk-sw-reset", full: true })}
      ${sw.running
        ? ui.button({ label: "Pause", variant: "destructive", act: "clk-sw-toggle", attrs: ui.native("Pause"), id: "clk-sw-pause", full: true })
        : ui.button({ label: sw.elapsedMs > 0 ? "Resume" : "Start", variant: "primary", act: "clk-sw-toggle", attrs: ui.native(sw.elapsedMs > 0 ? "Resume" : "Start"), id: "clk-sw-start", full: true })}
    </div>

    ${sw.laps.length > 0 ? `<table class="clk-laps-table" data-proto-id="clk-sw-laps">
      <thead><tr><th>Lap</th><th>Split</th><th>Total</th></tr></thead>
      <tbody>
        ${sw.laps.map((l) => {
          const isFast = fastest >= 0 && l.splitMs === fastest;
          const isSlow = slowest >= 0 && l.splitMs === slowest && slowest !== fastest;
          const cls = isFast ? "prod-ok" : isSlow ? "prod-danger" : "";
          const suffix = isFast ? " · Fastest" : isSlow ? " · Slowest" : "";
          return `<tr class="${cls}"><td>Lap ${l.num}${suffix}</td><td>${esc(fmtStopwatch(l.splitMs))}</td><td>${esc(fmtStopwatch(l.totalMs))}</td></tr>`;
        }).join("")}
      </tbody>
    </table>` : ""}
  </div>`;
}

function renderAlarmChoice(ed, field) {
  const { id, title, options } = alarmChoices.get(field);
  const selected = options.find(option => option.id === ed[field]);
  return ui.listRow({
    id, title, trailing: `${esc(selected.label)} ${ui.icon("chevronDown", "ico-sm")}`, act: "clk-ed-choice-open",
    attrs: {
      "data-field": field, "aria-haspopup": "dialog",
      ...(P.nativeSuite ? ui.native(title) : {
        role: "combobox", "aria-label": title, "aria-expanded": String(ed.picker === field),
        "data-screen-choice": id + "-picker", "data-change": "clk-ed-choice", value: selected.label,
        "data-story": 'spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"', "data-quint": "screenStepAllowed",
      }),
    },
  });
}

function renderAlarmPicker(ed) {
  const { id, title, options } = alarmChoices.get(ed.picker);
  return ui.sheet({
    id: id + "-picker", title,
    closeAct: "clk-ed-choice-close", scrimAct: "clk-ed-choice-close",
    closeAttrs: P.nativeSuite ? { ...ui.native("Close snooze duration"), "data-native-title": title } : {},
    body: `<div class="screen-scroll no-dock-pad" data-proto-id="${id}-options"${P.nativeSuite ? "" : ` role="listbox" aria-label="${title} options" data-choice-options`}>
      ${options.map(option => {
        const selected = ed[ed.picker] === option.id;
        return ui.listRow({
          id: `${id}-${option.id}`, title: esc(option.label), selected, act: "clk-ed-choice-pick",
          attrs: P.nativeSuite
            ? { ...ui.native(option.label), value: option.label, "aria-pressed": String(selected) }
            : { role: "option", value: option.label, "aria-selected": String(selected), "data-choice-return": id },
          trailing: selected ? ui.icon("check", "ico-sm") : "",
        });
      }).join("")}
    </div>`,
  });
}

function editAlarm(change) {
  return ({ clk }, el) => {
    if (!clk.alarmEditor) return;
    clk.alarmRevision++;
    change(clk.alarmEditor, el);
  };
}

function chooseAlarmOption(ed, field, label) {
  const matches = alarmChoices.get(field)?.options.filter(option => option.label.toLowerCase() === label.trim().toLowerCase());
  if (!ed || matches?.length !== 1) return;
  ed[field] = matches[0].id;
  delete ed.picker;
}

function renderAlarmEditorSheet(clk) {
  const ed = clk.alarmEditor;
  const editor = ui.sheet({
    id: "clk-alarm-editor",
    title: ed.id ? "Edit alarm" : "New alarm",
    description: ed.enabled === false ? "This alarm will stay off." : `Rings ${alarmCountdown(ed, clk.nowSec)}`,
    closeAct: "clk-alarm-ed-cancel",
    closeAttrs: ui.native(ed.id ? "Close Edit alarm" : "Close New alarm", true),
    scrimAct: "clk-alarm-ed-cancel",
    body: `<div class="prod-stack"${P.nativeSuite ? ` data-native-title="${ed.id ? "Edit alarm" : "New alarm"}"` : ""} style="padding:0">
      <div class="clk-stepper" data-proto-id="clk-ed-stepper">
        <div class="clk-step-col">
          ${ui.iconBtn({ icon: "chevronUp", ariaLabel: "Increase hour", act: "clk-ed-step", attrs: { "data-part": "hour", "data-delta": "1", ...ui.native("Increase hour") }, id: "clk-ed-h-up" })}
          <span class="clk-step-val">${ed.hour}</span>
          ${ui.iconBtn({ icon: "chevronDown", ariaLabel: "Decrease hour", act: "clk-ed-step", attrs: { "data-part": "hour", "data-delta": "-1", ...ui.native("Decrease hour") }, id: "clk-ed-h-dn" })}
        </div>
        <span class="clk-step-val" style="min-width:auto">:</span>
        <div class="clk-step-col">
          ${ui.iconBtn({ icon: "chevronUp", ariaLabel: "Increase minute", act: "clk-ed-step", attrs: { "data-part": "minute", "data-delta": P.nativeSuite ? "1" : "5", ...ui.native("Increase minute") }, id: "clk-ed-m-up" })}
          <span class="clk-step-val">${String(ed.minute).padStart(2, "0")}</span>
          ${ui.iconBtn({ icon: "chevronDown", ariaLabel: "Decrease minute", act: "clk-ed-step", attrs: { "data-part": "minute", "data-delta": P.nativeSuite ? "-1" : "-5", ...ui.native("Decrease minute") }, id: "clk-ed-m-dn" })}
        </div>
        ${ui.button({ label: ed.ampm, variant: "secondary", size: "sm", act: "clk-ed-ampm", attrs: ui.native(ed.ampm), id: "clk-ed-ampm" })}
      </div>

      <div class="clk-day-grid" data-proto-id="clk-ed-days">
        ${ALARM_DAYS.map((day, idx) => {
          const checked = ed.days.includes(idx);
          const label = `Repeat on ${day}`;
          const toggle = P.nativeSuite ? ` role="switch" aria-checked="${checked}" aria-label="${label}" data-native-control="${label}"` : "";
          return `<button type="button" class="clk-day-chip${checked ? " active" : ""}" data-act="clk-ed-day" data-day="${idx}" data-proto-id="clk-ed-day-${idx}"${toggle}>${day[0]}</button>`;
        }).join("")}
      </div>
      <div class="prod-wrap" data-proto-id="clk-ed-day-presets">
        ${[["Weekdays", "1,2,3,4,5"], ["Weekends", "0,6"], ["Every day", "0,1,2,3,4,5,6"], ["One-time", ""]].map(([label, val]) => ui.chip({
          label,
          active: [...ed.days].sort().join(",") === val,
          act: "clk-ed-day-preset",
          attrs: { "data-days": val, ...ui.native(label) },
          id: `clk-ed-dp-${label.toLowerCase().replace(/\s+/g, "-")}`,
        })).join("")}
      </div>

      <div class="prod-field-group">
        <label class="prod-field-label" for="clk-ed-label">Alarm label</label>
        <input id="clk-ed-label" maxlength="200" class="field" placeholder="Alarm label" value="${esc(ed.label)}" data-input="clk-alarm-ed" data-field="label" data-proto-id="clk-ed-label"${P.nativeSuite ? ' data-native-control="Alarm label"' : ""}>
      </div>

      <div class="prod-row-between">
        ${P.nativeSuite ? `<div class="prod-field-group" style="flex:1">
          <label class="prod-field-label" for="clk-ed-sound">Sound</label>
          <select id="clk-ed-sound" class="field" data-change="clk-alarm-ed" data-field="sound" data-proto-id="clk-ed-sound">
            ${ed.sound === "silent" ? '<option value="silent" selected>Silent</option>' : ""}
            ${ALARM_SOUNDS.map((s) => `<option value="${s.id}"${ed.sound === s.id ? " selected" : ""}>${esc(s.label)}</option>`).join("")}
          </select>
        </div>` : renderAlarmChoice(ed, "sound")}
        ${P.nativeSuite
          ? ed.sound === "silent" ? "" : ui.iconBtn({ icon: "volumeX", ariaLabel: "Mute alarm sound", act: "clk-ed-mute", attrs: ui.native("Mute alarm sound"), id: "clk-ed-mute" })
          : ui.button({ label: "Preview", size: "sm", variant: "secondary", icon: "volume", act: "toast-msg", attrs: { "data-text": `Playing ${ed.sound} sound` }, id: "clk-ed-preview" })}
      </div>

      ${renderAlarmChoice(ed, "snoozeMin")}

      <div class="prod-row-between">
        <span style="font-weight:var(--weight-medium)">Vibrate</span>
        ${ui.switchEl({ checked: ed.vibrate, ariaLabel: "Vibrate", act: "clk-ed-vibrate", attrs: ui.native("Vibrate"), id: "clk-ed-vibrate" })}
      </div>
    </div>`,
    actions: [
      ui.button({ label: "Cancel", variant: "secondary", act: "clk-alarm-ed-cancel", attrs: ui.native("Cancel", true), id: "clk-ed-cancel" }),
      ed.id ? ui.button({ label: "Delete", variant: "destructive", act: "clk-alarm-delete", attrs: { "data-id": ed.id }, id: "clk-ed-delete" }) : "",
      ui.button({ label: "Save", act: "clk-alarm-ed-save", id: "clk-ed-save" }),
    ].join(""),
  });
  return ed.picker ? `<div inert>${editor}</div>${renderAlarmPicker(ed)}` : editor;
}

const timerUnits = [
  { key: "h", label: "Hours", limit: 24, seconds: 3600, nativeStep: 1 },
  { key: "m", label: "Minutes", limit: 60, seconds: 60, nativeStep: 1 },
  { key: "s", label: "Seconds", limit: 60, seconds: 1, nativeStep: 5 },
];

function timerValue(draft, { key, limit }) {
  const value = Number.parseInt(draft[key], 10);
  return Number.isFinite(value) ? Math.min(limit - 1, Math.max(0, value)) : 0;
}

function timerSeconds(draft) {
  return timerUnits.reduce((total, unit) => total + timerValue(draft, unit) * unit.seconds, 0);
}

function timerStep(draft, unit, direction) {
  const delta = direction === "Increase" ? 1 : -1;
  const current = timerValue(draft, unit);
  if (P.nativeSuite) return (current + unit.limit + delta * unit.nativeStep) % unit.limit;
  const next = current + delta;
  return next >= 0 && next < unit.limit ? String(next) : undefined;
}

function timerControls(draft) {
  return timerUnits.map(unit => {
    const { key, label } = unit;
    const id = `clk-nt-${key}`;
    const button = (direction) => {
      const name = `${direction} ${P.nativeSuite ? label : label.toLowerCase()}`;
      const props = {
        ariaLabel: name, act: "clk-nt-step", id: `${id}-${direction}`,
        attrs: { ...timerControl, "data-part": key, "data-direction": direction, ...ui.native(name) },
        disabled: timerStep(draft, unit, direction) === undefined,
      };
      const increase = direction === "Increase";
      return P.nativeSuite ? ui.iconBtn({ ...props, icon: increase ? "chevronUp" : "chevronDown" })
        : ui.button({ ...props, label: "", variant: "secondary", icon: increase ? "plus" : "minus", full: true });
    };
    return `<div ${P.nativeSuite ? 'class="clk-step-col"' : 'class="prod-field-group" style="flex:1;min-width:0;text-align:center"'}>
      ${P.nativeSuite ? `<span class="prod-field-label">${label}</span>` : `<label class="prod-field-label" for="${id}">${label}</label>`}
      ${button("Increase")}
      ${P.nativeSuite ? `<span class="clk-step-val" data-proto-id="${id}">${String(draft[key]).padStart(2, "0")}</span>`
        : `<input id="${id}" aria-label="${label}" inputmode="numeric" class="field tabular" style="text-align:center" value="${esc(draft[key])}" data-input="clk-nt" data-field="${key}" data-proto-id="${id}"
          data-story='spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"' data-quint="screenStepAllowed">`}
      ${button("Decrease")}
    </div>`;
  }).join("");
}

function renderNewTimerPage(clk) {
  const nt = clk.newTimerPage;
  const totalSec = timerSeconds(nt);
  return `<div class="view-layer" data-alpha-view="Clock" data-proto-id="view-clock-new-timer"${P.nativeSuite ? ' data-native-title="New timer"' : ""}>
    ${ui.header({
      title: "New timer",
      detail: true,
      back: true,
      backAct: "clk-timer-new-close",
      backLabel: "Back to timers",
      backAttrs: { ...timerControl, ...ui.native("Back to timers") },
      id: "clk-nt-header",
      actions: ui.button({
        label: "Start", size: "sm", act: "clk-timer-new-start", disabled: !canCreateTimer(clk, totalSec), id: "clk-nt-start",
        attrs: { ...timerControl, "data-consequence": "outward", "data-duration": fmtTime(totalSec) },
      }),
    })}
    <div class="screen-scroll">
      <div class="prod-stack">
        <div class="prod-row" style="gap:0.75rem">
          ${timerControls(nt)}
        </div>
        <div class="prod-field-group">
          ${P.nativeSuite ? '<label class="prod-field-label" for="clk-nt-label">Timer label</label>' : ""}
          <input id="clk-nt-label" class="field" aria-label="Timer label" value="${esc(nt.label)}" data-input="clk-nt" data-field="label" data-proto-id="clk-nt-label"
            data-story='spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"' data-quint="screenStepAllowed"
            ${P.nativeSuite ? 'placeholder="Timer label" data-native-control="Timer label"' : 'placeholder="Label" maxlength="120"'}>
        </div>
      </div>
    </div>
  </div>`;
}

function renderClockView(S) {
  const clk = S.clk;
  if (clk.newTimerPage) return renderNewTimerPage(clk);
  const results = cityResults(clk);

  return `<div class="view-layer" data-alpha-view="Clock" data-proto-id="view-clock"${P.nativeSuite ? ` data-native-title="${clk.tab === "World" ? "World Clock" : esc(clk.tab)}"` : ""}>
    ${ui.header({ title: "Clock", view: "Clock", id: "clk-header", actions: !P.nativeSuite && clk.tab === "Timers" ? newTimerButton() : "" })}
    <div style="padding:0 1rem 0.5rem">
      ${ui.tabs({
        id: "clk-tabs",
        active: clk.tab,
        act: "clk-tab",
        attrKey: "tab",
        ariaLabel: "Clock sections",
        items: ["World", "Alarms", "Timers", "Stopwatch"].map(label => [label, label, "", ui.native(label)]),
      })}
    </div>
    <div class="screen-scroll" data-proto-id="clk-scroll">
      ${clk.deliveryWarning === "exact" ? `<div class="prod-stack" style="margin-bottom:0.75rem">${ui.banner({
        id: "clk-delivery-warn",
        variant: "warn",
        text: "Exact alarms off — allow exact alarms in settings.",
        action: ui.button({
          label: "Open alarm settings",
          size: "sm",
          variant: "secondary",
          act: "clk-fix-delivery",
          id: "clk-fix-delivery",
        }),
      })}</div>` : ""}
      ${S.scenario === "loading" ? ui.loadingSkeleton({ rows: 3, id: "clk-loading" }) : ""}
      ${S.scenario !== "loading" && clk.tab === "World" ? renderWorldTab(clk) : ""}
      ${S.scenario !== "loading" && clk.tab === "Alarms" ? renderAlarmsTab(clk) : ""}
      ${S.scenario !== "loading" && clk.tab === "Timers" ? renderTimersTab(clk) : ""}
      ${S.scenario !== "loading" && clk.tab === "Stopwatch" ? renderStopwatchTab(clk) : ""}
    </div>

    ${clk.cityPicker ? ui.sheet({
      id: "clk-add-city-sheet",
      title: "Add city",
      closeAct: "clk-city-sheet-close",
      closeAttrs: ui.native("Close add city"),
      scrimAct: "clk-city-sheet-close",
      body: `<div class="prod-stack"${P.nativeSuite ? ' data-native-title="Add city"' : ""} style="padding:0">
        <input class="field" placeholder="Search cities" value="${esc(clk.cityPicker.query)}" data-input="clk-city-search" data-proto-id="clk-city-search" aria-label="Search cities"${P.nativeSuite ? ' data-native-control="Search cities"' : ""}>
        ${P.nativeSuite && clk.cityPicker.query ? ui.button({ label: "Clear search", variant: "secondary", act: "clk-city-clear", attrs: ui.native("Clear search") }) : ""}
        ${results.length === 0 ? ui.emptyState({ icon: "search", title: "No matching cities", id: "clk-city-nomatch" }) : ui.listGroup({
          id: "clk-city-catalog",
          rows: results.map(row => {
            const { item: c, added, action } = row;
            const ct = fmtClockHms(clk.nowSec + c.offsetHrs * 3600);
            return ui.listRow({
              id: `clk-cat-${c.id}`,
              title: esc(c.city),
              detail: `${c.region} · ${c.abbr} · ${ct.hm} ${ct.ampm}`,
              trailing: added ? `<span class="prod-meta">Added</span>` : ui.icon("plus", "ico-sm"),
              act: action,
              attrs: clockControl(c, row),
              disabled: !action,
            });
          }),
        })}
      </div>`,
    }) : ""}

    ${clk.alarmEditor ? renderAlarmEditorSheet(clk) : ""}
  </div>`;
}

// spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
function ringingAlert(clk) {
  return clk.alarms.find(a => a.status === "Ringing") || clk.timers.find(t => t.status === "Ringing");
}

function syncMute(clk) {
  if (clk.mutedAlertId && ringingAlert(clk)?.id !== clk.mutedAlertId) clk.mutedAlertId = null;
}

function renderClockAlertOverlay(S) {
  const clk = S.clk;
  const alert = ringingAlert(clk);
  if (!alert) return "";
  const alarm = clk.alarms.includes(alert);
  const muted = clk.mutedAlertId === alert.id;
  const native = P.nativeSuite;
  const kind = alarm ? "alarm" : "timer";
  const story = alarm
    ? 'spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"'
    : 'spec/app/clock/timers.md, "Story: Run multiple countdown timers"';
  const attrs = { "data-id": alert.id, "data-story": story };
  const dismiss = ui.button({
    label: native || alarm ? "Dismiss" : "Stop",
    variant: native ? "primary" : "destructive", size: "lg", full: true,
    act: alarm ? "clk-alarm-dismiss" : "clk-timer-stop",
    attrs: { ...attrs, "data-quint": "dismiss" }, id: alarm ? "clk-alert-dismiss" : "clk-alert-stop",
  });
  const extend = ui.button({
    label: alarm ? (native ? "Snooze" : `Snooze ${alert.snoozeMin}m`) : (native ? "+1 min" : "+1:00"),
    variant: "secondary", size: "lg", full: true,
    act: alarm ? "clk-alarm-snooze" : "clk-timer-plus1",
    attrs: { ...attrs, "data-quint": alarm ? "snooze" : "addTime" }, id: alarm ? "clk-alert-snooze" : "clk-alert-plus1",
  });
  const mute = {
    act: "clk-ring-mute", id: "clk-alert-mute", variant: "secondary", disabled: muted,
    attrs: { "data-id": alert.id, "data-story": 'spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"', "data-quint": "muteAlert" },
  };
  const time = alarm ? fmtAlarmTime(alert) : native ? fmtTime(alert.totalSec).padStart(5, "0") : "0:00";
  const title = alert.label.trim() || (alarm ? "Alarm" : native ? "Timer finished" : "Timer");
  const dialog = `role="alertdialog" aria-modal="true" aria-label="Ringing ${kind}" data-proto-id="clock-alert-overlay"`;

  if (native) {
    return `<div class="clk-alert-overlay clk-native-alert" ${dialog} data-screen-withheld>
      <div class="clk-alert-content">
        <div class="clk-alert-scroll" tabindex="0" data-keep-scroll data-proto-id="clk-alert-scroll-${esc(alert.id)}">
          ${ui.icon("bell", "clk-alert-bell")}
          <div class="clk-alert-clock" dir="ltr">${esc(time)}</div>
          <div class="clk-alert-title" dir="auto">${esc(title)}</div>
        </div>
        <div class="clk-alert-actions">
          ${dismiss}${extend}${ui.button({ ...mute, label: muted ? "Muted" : "Mute", size: "lg", full: true })}
        </div>
      </div>
    </div>`;
  }

  return `<div class="clk-alert-overlay" ${dialog}>
    <div class="prod-stack" style="align-items:center">
      <span class="prod-pill danger">Ringing ${kind}</span>
      <div class="clk-alert-clock">${esc(time)}</div>
      <div style="font-size:var(--text-xl);font-weight:var(--weight-medium)">${esc(title)}${alarm ? "" : " · Time's up"}</div>
    </div>
    <div class="prod-stack" style="width:100%;max-width:20rem">
      <div class="prod-row" style="justify-content:center">
        ${ui.iconBtn({ ...mute, icon: muted ? "volumeX" : "volume", ariaLabel: muted ? "Muted" : `Mute ${kind} sound` })}
      </div>
      ${extend}${dismiss}
    </div>
  </div>`;
}

// spec/app/clock/alarms.md, "Editing an alarm replaces its wall settings, clears ringing or snooze state, and bumps its revision"
function changeAlarm(clk, alarm, changes) {
  const next = { ...alarm, status: "Idle", snoozeUntilSec: 0, ...changes };
  clk.alarms = clk.alarms.map(a => a === alarm ? next : a);
  syncMute(clk);
}

function currentAlarmDraft(clk, ctx) {
  const draft = clk.alarmEditor;
  if (!draft || draft.picker) return false;
  if (!draft.id || clk.alarms.includes(draft.original)) return true;
  ctx.showToast("Clock couldn't change this alarm. Check the saved alarm and try again.");
  return false;
}

function resetTimer(clk, timer) {
  timer.remainSec = timer.totalSec;
  timer.status = "Ready";
  syncMute(clk);
}

/* ============================================================================
   Reminders Views & Overlay
   ============================================================================ */
function priorityMark(p) {
  if (p === "High") return `<span class="rem-priority high">!!!</span>`;
  if (p === "Medium") return `<span class="rem-priority">!!</span>`;
  if (p === "Low") return `<span class="rem-priority">!</span>`;
  return "";
}

function listIconName(iconId) {
  return (REM_ICONS.find((i) => i.id === iconId) || REM_ICONS[0]).icon;
}

function renderReminderRow(rem, item, showListPill, position) {
  const list = rem.lists.find((l) => l.id === item.listId);
  return `<div class="rem-row-wrap" data-proto-id="rem-row-${esc(item.id)}">
    <button type="button" class="rem-check-btn${item.done ? " checked" : ""}${item.overdue && !item.done ? " overdue" : ""}" data-act="rem-toggle-done" data-id="${esc(item.id)}" aria-label="${item.done ? "Reopen" : "Complete"} ${esc(item.title)}" data-proto-id="rem-chk-${esc(item.id)}" data-screen-withheld>
      ${item.done ? ui.icon("check", "ico-xs") : ""}
    </button>
    <button type="button" class="rem-row-main" data-act="rem-open-editor" data-id="${esc(item.id)}" data-proto-id="rem-open-${esc(item.id)}"
      ${position && position <= 200 ? `data-screen-label="Open reminder in position ${position}"` : "data-screen-withheld"}>
      <div class="${item.done ? "rem-row-done" : ""}" style="font-size:var(--text-md);font-weight:var(--weight-medium)">
        ${priorityMark(item.priority)}${esc(item.title)}
      </div>
      ${item.notes ? `<div class="prod-meta truncate">${esc(item.notes)}</div>` : ""}
      <div class="prod-wrap" style="gap:0.375rem;margin-top:0.125rem">
        ${item.dueDate ? `<span class="prod-pill${item.overdue && !item.done ? " danger" : ""}">${esc(item.dueDate === "2026-12-09" ? "Today" : item.dueDate === "2026-12-10" ? "Tomorrow" : item.dueDate)}${item.dueTime ? ` · ${esc(item.dueTime)}` : ""}</span>` : ""}
        ${item.repeat !== "None" ? `<span class="prod-pill">${esc(item.repeat)}</span>` : ""}
        ${item.snoozed ? `<span class="prod-pill warn">Snoozed</span>` : ""}
        ${item.flagged ? `<span class="prod-pill alpha">Flagged</span>` : ""}
        ${showListPill && list ? `<span class="prod-pill">${esc(list.name)}</span>` : ""}
      </div>
    </button>
  </div>`;
}

const datePresets = [["Today", "2026-12-09"], ["Tomorrow", "2026-12-10"], ["Next week", "2026-12-16"]];
const timePresets = P.nativeSuite
  ? [["9:00 AM", "09:00"], ["12:00 PM", "12:00"], ["3:00 PM", "15:00"], ["6:00 PM", "18:00"]]
  : [["Morning (9 AM)", "09:00"], ["Afternoon (1 PM)", "13:00"], ["Evening (6 PM)", "18:00"]];

function enableReminderDate(ed) {
  Object.assign(ed, { hasDate: true, date: datePresets[0][1], alert: "At due time" });
}

function reminderScheduleField(ed, field) {
  const date = field === "date";
  const enabled = date ? ed.hasDate : ed.hasTime;
  if (P.nativeSuite && !enabled) return "";
  const presets = date ? datePresets : timePresets;
  const input = enabled ? `<input type="${field}" class="field" value="${esc(ed[field])}" data-${P.nativeSuite ? "change" : "input"}="rem-ed" data-field="${field}" data-proto-id="rem-ed-${field}-input" aria-label="Due ${field}">` : "";
  const group = P.nativeSuite ? "" : ` role="group" aria-label="Quick ${field} presets"`;
  const story = {
    "data-story": 'spec/app/reminders/editor.md, "Story: Create and edit a reminder safely"',
    "data-quint": date ? (enabled ? "setDueDay" : "toggleDueDate") : (enabled ? "setDueMinute" : "toggleDueTime"),
  };
  const chips = `<div class="prod-wrap"${group}>${presets.map(([label, value]) =>
    ui.chip({
      label, active: enabled && ed[field] === value, act: "rem-ed-preset",
      id: !P.nativeSuite && "rem-ed-" + label.split(" (")[0].toLowerCase().replaceAll(" ", "-"),
      attrs: { "data-field": field, "data-val": value, ...(P.nativeSuite ? ed[field] !== value && ui.native(label) : story) },
    })).join("")}</div>`;
  return P.nativeSuite ? input + chips : chips + input;
}

function renderReminderEditorPage(rem) {
  const ed = rem.editor;
  if (ed.subpage) {
    const choices = ed.subpage === "Repeat"
      ? [P.nativeSuite ? "Never" : "None", "Daily", "Weekdays", "Weekends", "Weekly", "Biweekly", "Monthly",
          ...(P.nativeSuite ? ["Every 3 months", "Every 6 months"] : []), "Yearly"]
      : ed.subpage === "Alert"
        ? ["No alert", "At due time", "5 minutes before", "15 minutes before", "30 minutes before", "1 hour before"]
        : ed.subpage === "Priority"
          ? ["None", "Low", "Medium", "High"]
          : rem.lists.map((l) => l.id);
    const field = ed.subpage === "Repeat" ? "repeat" : ed.subpage === "Alert" ? "alert" : ed.subpage === "Priority" ? "priority" : "listId";
    return `<div class="view-layer" data-alpha-view="Reminders" data-proto-id="view-rem-editor-sub"${P.nativeSuite ? ` data-native-title="${esc(ed.subpage)}"` : ""}>
      ${ui.header({ title: ed.subpage, detail: true, back: true, backAct: "rem-ed-sub-close", backAttrs: ui.native("Back"), id: "rem-ed-sub-header" })}
      <div class="screen-scroll">
        <div class="prod-stack">
          ${ui.listGroup({
            id: "rem-ed-sub-list",
            rows: choices.map((c, index) => {
              const list = field === "listId";
              const label = list ? rem.lists[index].name : c;
              const value = field === "repeat" && c === "Never" ? "None" : c;
              return ui.listRow({
                id: `rem-sub-${String(c).toLowerCase().replace(/\s+/g, "-")}`,
                title: esc(label),
                trailing: ed[field] === value ? ui.icon("check", "ico-sm") : "",
                act: "rem-ed-pick-sub",
                attrs: { "data-field": field, "data-val": value, ...ui.native(list ? "Select list in position " + (index + 1) : c, list) },
              });
            }),
          })}
        </div>
      </div>
    </div>`;
  }

  const listObj = rem.lists.find((l) => l.id === ed.listId) || rem.lists[0];
  return `<div class="view-layer" data-alpha-view="Reminders" data-proto-id="view-rem-editor"${P.nativeSuite ? ` data-native-title="${ed.id ? "Edit reminder" : "New reminder"}"` : ""}>
    ${ui.header({
      title: ed.id ? "Edit reminder" : "New reminder",
      detail: true,
      back: true,
      backAct: "rem-ed-close",
      backAttrs: ui.native("Back", true),
      id: "rem-ed-header",
      actions: ui.button({ label: "Save", size: "sm", act: "rem-ed-save", disabled: !ed.title.trim(), id: "rem-ed-save" }),
    })}
    <div class="screen-scroll">
      <div class="prod-stack">
        ${ed.conflict ? ui.banner({
          id: "rem-ed-conflict",
          variant: "warn",
          text: "Updated elsewhere",
          action: `<div class="prod-row">
            ${ui.button({ label: "Keep mine", size: "sm", act: "rem-ed-resolve", attrs: { "data-how": "mine" }, id: "rem-ed-keep" })}
            ${ui.button({ label: "Use saved", size: "sm", variant: "secondary", act: "rem-ed-resolve", attrs: { "data-how": "saved" }, id: "rem-ed-saved" })}
          </div>`,
        }) : ""}

        <div class="prod-field-group">
          <label class="prod-field-label" for="rem-ed-title">Title</label>
          <input id="rem-ed-title" class="field" placeholder="Reminder title" value="${esc(ed.title)}" data-input="rem-ed" data-field="title"${P.nativeSuite ? ' data-native-control="Title"' : ""} data-proto-id="rem-ed-title">
        </div>
        <div class="prod-field-group">
          <label class="prod-field-label" for="rem-ed-notes">Notes</label>
          <textarea id="rem-ed-notes" class="field" placeholder="Notes" data-input="rem-ed" data-field="notes"${P.nativeSuite ? ' data-native-control="Notes"' : ""} data-proto-id="rem-ed-notes">${esc(ed.notes)}</textarea>
        </div>

        <div class="prod-inline-panel" data-proto-id="rem-ed-schedule">
          <div class="prod-row-between">
            <span style="font-weight:var(--weight-medium)">Date</span>
            ${ui.switchEl({ checked: ed.hasDate, ariaLabel: "Date", act: "rem-ed-toggle", attrs: { "data-field": "hasDate", ...ui.native("Date", true) }, id: "rem-ed-date-sw" })}
          </div>
          ${reminderScheduleField(ed, "date")}
          <div class="prod-row-between">
            <span style="font-weight:var(--weight-medium)">Time</span>
            ${ui.switchEl({ checked: ed.hasTime, ariaLabel: "Time", act: "rem-ed-toggle", attrs: { "data-field": "hasTime", ...ui.native("Time", true) }, id: "rem-ed-time-sw" })}
          </div>
          ${reminderScheduleField(ed, "time")}
          <div class="prod-row-between">
            <span style="font-weight:var(--weight-medium)">Flagged</span>
            ${ui.switchEl({ checked: ed.flagged, ariaLabel: "Flagged", act: "rem-ed-toggle", attrs: { "data-field": "flagged" }, id: "rem-ed-flag-sw" })}
          </div>
        </div>

        ${ui.listGroup({
          id: "rem-ed-options",
          rows: [
            ed.hasDate ? ui.listRow({ title: "Repeat", trailing: `${P.nativeSuite && ed.repeat === "None" ? "Never" : esc(ed.repeat)}${ui.icon("chevronRight", "ico-sm")}`, act: "rem-ed-sub", attrs: { "data-sub": "Repeat", ...ui.native("Repeat") }, id: "rem-ed-opt-repeat" }) : "",
            ed.hasDate ? ui.listRow({ title: "Alert", trailing: `${esc(ed.alert)}${ui.icon("chevronRight", "ico-sm")}`, act: "rem-ed-sub", attrs: { "data-sub": "Alert", ...ui.native("Alert") }, id: "rem-ed-opt-alert" }) : "",
            ui.listRow({ title: "List", trailing: `${esc(listObj.name)}${ui.icon("chevronRight", "ico-sm")}`, act: "rem-ed-sub", attrs: { "data-sub": "List", ...ui.native("List") }, id: "rem-ed-opt-list" }),
            ui.listRow({ title: "Priority", trailing: `${esc(ed.priority)}${ui.icon("chevronRight", "ico-sm")}`, act: "rem-ed-sub", attrs: { "data-sub": "Priority", ...ui.native("Priority") }, id: "rem-ed-opt-priority" }),
          ],
        })}

        ${ed.id ? ui.button({ label: "Delete reminder", variant: "destructive", icon: "trash", act: "rem-delete", attrs: { "data-id": ed.id }, id: "rem-ed-delete", full: true }) : ""}
      </div>
    </div>
  </div>`;
}

function renderRemindersView(S) {
  const rem = S.rem;
  if (rem.editor) return renderReminderEditorPage(rem);

  const activeItems = rem.items.filter((i) => !i.done);
  const completedItems = rem.items.filter((i) => i.done);
  const uncovered = !rem.listDialog && !rem.deleteListId && !rem.manageListId && !rem.dueAlertId;
  const current = !P.nativeSuite && confirmedReminders(S) && uncovered;
  const blankQuickAdd = rem.quickTitle === "" && rem.quickDay === "none";
  const reminderRows = (items, showList, available) => items.map((item, index) =>
    renderReminderRow(rem, item, showList, current && available && index + 1));

  if (rem.view === "Overview") {
    const q = rem.searchQuery.trim().toLowerCase();
    const searchHits = q ? rem.items.filter((i) => i.title.toLowerCase().includes(q) || i.notes.toLowerCase().includes(q)) : [];
    const hasCustomLists = rem.lists.some((l) => !l.isDefault);
    const listAvailable = uncovered && !rem.syncError && !rem.searchQuery && blankQuickAdd;
    const newList = ui.button({ label: "New list", size: "sm", variant: "ghost", icon: "plus", act: "rem-list-new",
      attrs: ui.native(listAvailable && "New list"), id: "rem-new-list-btn" });
    const smarts = [
      { id: "Smart:Overdue", label: "Overdue", count: activeItems.filter((i) => i.overdue).length, overdue: true },
      { id: "Smart:Today", label: "Today", count: activeItems.filter((i) => i.dueDate === "2026-12-09").length, overdue: false },
      { id: "Smart:Scheduled", label: "Scheduled", count: activeItems.filter((i) => Boolean(i.dueDate)).length, overdue: false },
      { id: "Smart:All", label: "All", count: activeItems.length, overdue: false },
      { id: "Smart:Completed", label: "Completed", count: completedItems.length, overdue: false },
    ].filter((t) => t.count > 0);
    const sortedActive = [...activeItems].sort((a, b) =>
      (a.dueDate || "9999").localeCompare(b.dueDate || "9999") || (a.dueTime || "99").localeCompare(b.dueTime || "99")
    );

    return `<div class="view-layer" data-alpha-view="Reminders" data-proto-id="view-reminders"${P.nativeSuite ? ` data-native-title="${q ? "Search reminders" : "Reminders"}"` : ""}>
      ${ui.header({
        title: "Reminders",
        view: "Reminders",
        id: "rem-header",
        actions: ui.iconBtn({ icon: "plus", ariaLabel: "New reminder", act: "rem-new-editor", attrs: ui.native("New reminder"), id: "rem-new-btn" }),
      })}
      ${rem.items.length > 0 || q ? `<div class="search-wrap" data-proto-id="rem-search-wrap">
        <span class="search-ico">${ui.icon("search", "ico-sm")}</span>
        <input class="search-input" placeholder="Search reminders" value="${esc(rem.searchQuery)}" data-input="rem-search" data-proto-id="rem-search-input" aria-label="Search reminders"${P.nativeSuite ? ' data-native-control="Search reminders"' : ""}>
        ${P.nativeSuite && rem.searchQuery ? ui.iconBtn({ ariaLabel: "Clear", act: "rem-clear-search", icon: "x", attrs: ui.native("Clear") }) : ""}
      </div>` : ""}
      <div class="screen-scroll" data-proto-id="rem-scroll">
        <div class="prod-stack">
          ${rem.syncError ? ui.alert({ variant: "warn", text: esc(rem.syncError), id: "rem-sync-err" }) : ""}
          ${S.scenario === "loading" ? ui.loadingSkeleton({ rows: 4, id: "rem-loading" }) : ""}

          ${S.scenario !== "loading" && q ? (searchHits.length === 0
            ? ui.emptyState({ icon: "search", title: "No matches", detail: `No reminders match "${rem.searchQuery}".`, id: "rem-search-empty" })
            : ui.listGroup({
              id: "rem-search-results",
              heading: `${searchHits.length} ${searchHits.length === 1 ? "match" : "matches"}`,
              rows: reminderRows(searchHits, hasCustomLists, q !== ""),
            })) : ""}

          ${S.scenario !== "loading" && !q ? `
            ${rem.agentProposal && rem.agentProposal.status === "Waiting" ? `<div class="decision-card" data-proto-id="rem-agent-proposal" data-screen-withheld>
              <div class="decision-body">
                <div class="prod-row-between">
                  <span class="decision-title">Alpha proposed reminder</span>
                  ${ui.statusDot({ status: "warn", label: "Review" })}
                </div>
                <div class="decision-detail">${esc(rem.agentProposal.title)}
${esc(rem.agentProposal.dueLabel)} · ${esc(rem.agentProposal.listName)} · ${esc(rem.agentProposal.priority)} priority</div>
              </div>
              <div class="decision-footer">
                <button type="button" class="decision-decline-btn" data-act="rem-prop-decline" data-proto-id="rem-prop-decline">Decline</button>
                ${ui.button({ label: "Add reminder", size: "sm", act: "rem-prop-accept", id: "rem-prop-accept" })}
              </div>
            </div>` : ""}

            ${smarts.length > 0 ? `<div class="prod-wrap" role="region" aria-label="Smart lists" data-proto-id="rem-smart-grid">
              ${smarts.map((t) => `<button type="button" class="chip" style="${t.overdue ? "color:var(--destructive)" : ""}" data-act="rem-open-view" data-screen-label="${esc(t.label)}" data-view="${esc(t.id)}"${P.nativeSuite ? ` data-native-control="${esc(t.label)}"` : ""} data-proto-id="rem-smart-${t.label.toLowerCase()}">
                <span>${esc(t.label)}</span>
                <span class="tabular" style="opacity:0.75">${t.count}</span>
              </button>`).join("")}
            </div>` : ""}

            <div class="prod-inline-panel" data-proto-id="rem-quick-add">
              <div class="prod-row">
                <input class="field" placeholder="New reminder…" value="${esc(rem.quickTitle)}" data-input="rem-quick" data-enter="rem-quick-submit" data-proto-id="rem-quick-input" aria-label="${P.nativeSuite ? "New reminder..." : "Quick add reminder"}">
                ${ui.button({ label: "Add", size: "sm", act: "rem-quick-submit", attrs: { "data-screen-observe-only": "" }, disabled: !rem.quickTitle.trim(), id: "rem-quick-submit" })}
              </div>
              <div class="prod-row">
                ${["Today", "Tomorrow"].map(label => {
                  const day = label.toLowerCase();
                  return ui.chip({ label, active: rem.quickDay === day, act: "rem-quick-day",
                    attrs: { "data-day": day, "data-screen-label": smarts.some(t => t.label === label) ? "Quick add " + day : label }, id: "rem-qday-" + day });
                }).join("")}
              </div>
            </div>

            ${sortedActive.length === 0 ? ui.emptyState({
              id: "rem-overview-empty",
              icon: "checkCircle",
              title: completedItems.length > 0 ? "All clear" : "No reminders",
            }) : ui.listGroup({
              id: "rem-overview-list",
              rows: reminderRows(sortedActive, hasCustomLists, rem.searchQuery === "" && blankQuickAdd),
            })}

            ${hasCustomLists ? `<div class="prod-row-between" style="padding-top:0.25rem">
              <h2 class="list-heading" style="padding-left:0.25rem">Lists</h2>
              ${newList}
            </div>

            ${ui.listGroup({
              id: "rem-my-lists",
              rows: rem.lists.map((l, index) => {
                const cnt = activeItems.filter((i) => i.listId === l.id).length;
                return `<div data-proto-id="rem-list-wrap-${esc(l.id)}">
                  <div style="display:flex;align-items:center">
                    <div style="min-width:0;flex:1">
                      ${ui.listRow({
                        id: `rem-list-${l.id}`,
                        title: esc(l.name),
                        leading: `<span class="rem-list-badge rem-color-${esc(l.color)}">${ui.icon(listIconName(l.icon), "ico-sm")}</span>`,
                        trailing: `<span class="tabular prod-meta">${cnt}</span>`,
                        act: "rem-open-view",
                        attrs: { "data-view": `List:${l.id}`, ...ui.native(listAvailable && (l.isDefault ? "Reminders" : `Open list in position ${index + 1}`)) },
                      })}
                    </div>
                    ${!l.isDefault ? `<div style="padding-right:0.5rem">${ui.iconBtn({ icon: "more", ariaLabel: `Manage ${l.name}`, act: "rem-list-manage", attrs: { "data-id": l.id }, id: `rem-list-mng-${l.id}` })}</div>` : ""}
                  </div>
                  ${rem.manageListId === l.id ? `<div class="prod-row" style="padding:0 1rem 0.625rem" data-proto-id="rem-list-mng-bar-${esc(l.id)}">
                    ${ui.button({ label: "Rename list", size: "sm", variant: "secondary", act: "rem-list-edit", attrs: { "data-id": l.id }, id: `rem-list-ren-${l.id}` })}
                    ${ui.button({ label: "Delete list", size: "sm", variant: "destructive", act: "rem-list-del-ask", attrs: { "data-id": l.id }, id: `rem-list-del-${l.id}` })}
                  </div>` : ""}
                </div>`;
              }),
            })}` : `<div class="prod-row" style="justify-content:flex-end">
              ${newList}
            </div>`}
          ` : ""}
        </div>
      </div>
      ${renderReminderDialogs(rem)}
    </div>`;
  }

  // Detail Smart/List view
  const isCompletedView = rem.view === "Smart:Completed";
  const isListView = rem.view.startsWith("List:");
  const listId = isListView ? rem.view.slice(5) : null;
  const listObj = listId ? rem.lists.find((l) => l.id === listId) : null;
  const title = isListView ? (listObj?.name || "List") : rem.view.slice(6);
  const canOpen = !rem.sortMenuOpen && (isListView ? !!listObj : rem.view.startsWith("Smart:")) && (isCompletedView || blankQuickAdd);
  const reverseSort = rem.sortDescending ? "Sort ascending" : "Sort descending";
  const canShowCompleted = P.nativeSuite ? isListView || rem.view === "Smart:All" : !isCompletedView;
  const completedLabel = P.nativeSuite && rem.showCompleted ? "Hide completed" : "Show completed";

  let rows = rem.items.filter((i) => {
    if (isCompletedView) return i.done;
    if (i.done && (!rem.showCompleted || !canShowCompleted)) return false;
    if (rem.view === "Smart:Today") return i.dueDate === "2026-12-09";
    if (rem.view === "Smart:Scheduled") return Boolean(i.dueDate);
    if (rem.view === "Smart:Overdue") return i.overdue && !i.done;
    if (rem.view === "Smart:Flagged") return i.flagged;
    if (isListView) return i.listId === listId;
    return true;
  });
  if (rem.filterPriority !== "all") {
    rows = rows.filter((i) => i.priority.toLowerCase() === rem.filterPriority);
  }
  const prioRank = { High: 3, Medium: 2, Low: 1, None: 0 };
  rows = [...rows].sort((a, b) => {
    if (rem.sortBy === "priority") return (P.nativeSuite ? 1 : -1) * (prioRank[a.priority] - prioRank[b.priority]);
    if (rem.sortBy === "title") return a.title.localeCompare(b.title);
    if (rem.sortBy === "created") return a.createdOrder - b.createdOrder;
    return (a.dueDate || "9999").localeCompare(b.dueDate || "9999") || (a.dueTime || "99").localeCompare(b.dueTime || "99");
  });

  if (P.nativeSuite && rem.sortDescending) rows.reverse();

  return `<div class="view-layer" data-alpha-view="Reminders" data-proto-id="view-reminders-detail"${P.nativeSuite ? ` data-native-title="${rem.sortMenuOpen ? "Sort and filter" : "Reminders"}"` : ""}>
    ${ui.header({
      title,
      detail: true,
      back: true,
      backAct: "rem-back-overview",
      backAttrs: !rem.sortMenuOpen && ui.native("Back", true),
      id: "rem-detail-header",
      actions: [
        ui.iconBtn({ icon: "sliders", ariaLabel: "Sort and filter", act: "rem-sort-toggle", attrs: !rem.sortMenuOpen && ui.native("Sort and filter"), id: "rem-sort-btn" }),
        !isCompletedView ? ui.iconBtn({ icon: "plus", ariaLabel: "New reminder", act: "rem-new-editor", attrs: !rem.sortMenuOpen && ui.native("New reminder"), id: "rem-detail-add" }) : "",
      ].join(""),
    })}
    <div class="screen-scroll" data-proto-id="rem-detail-scroll">
      <div class="prod-stack">
        ${rem.sortMenuOpen ? `<div class="prod-inline-panel" data-proto-id="rem-sort-panel">
          <div class="prod-field-label">Sort by</div>
          <div class="prod-wrap">
            ${[["due", "Due date"], ["priority", "Priority"], ["title", "Title"], ["created", "Created"]].map(([key, label]) => {
              const active = rem.sortBy === key;
              const chip = ui.chip({ label, active, act: "rem-set-sort", attrs: { "data-sort": key, ...ui.native(label) }, id: "rem-sort-" + key });
              if (!P.nativeSuite || !active) return chip;
              return `<div class="prod-row">${chip}${ui.iconBtn({
                icon: rem.sortDescending ? "arrowDown" : "arrowUp", ariaLabel: reverseSort, act: "rem-set-sort",
                attrs: { "data-sort": key, ...ui.native(reverseSort) }, id: "rem-reverse-sort",
              })}</div>`;
            }).join("")}
          </div>
          <div class="prod-field-label">Priority filter</div>
          <div class="prod-wrap">
            ${[["all", "All priorities"], ["high", "High"], ["medium", "Medium"], ["low", "Low"]].map(([k, lbl]) => ui.chip({
              label: P.nativeSuite && k !== "all" ? lbl + " priority" : lbl,
              active: rem.filterPriority === k,
              act: "rem-set-prio",
              attrs: { "data-prio": k, ...ui.native(k === "all" ? lbl : lbl + " priority") },
              id: `rem-fprio-${k}`,
            })).join("")}
          </div>
          ${canShowCompleted ? `<div class="prod-row-between">
            <span style="font-size:var(--text-sm)">${completedLabel}</span>
            ${ui.switchEl({ checked: rem.showCompleted, ariaLabel: completedLabel, act: "rem-toggle-show-done", attrs: ui.native(completedLabel), id: "rem-show-done-sw" })}
          </div>` : ""}
        </div>` : ""}

        ${!isCompletedView ? `<div class="prod-inline-panel" data-proto-id="rem-quick-add">
          <div class="prod-row">
            <input class="field" placeholder="New reminder…" value="${esc(rem.quickTitle)}" data-input="rem-quick" data-enter="rem-quick-submit" data-proto-id="rem-quick-input" aria-label="${P.nativeSuite ? "New reminder..." : "Quick add reminder"}"${P.nativeSuite && !rem.sortMenuOpen ? ' data-native-control="New reminder..."' : ""}>
            ${ui.button({ label: "Add", size: "sm", act: "rem-quick-submit", attrs: { "data-screen-observe-only": "" }, disabled: !rem.quickTitle.trim(), id: "rem-quick-submit" })}
          </div>
          <div class="prod-row">
            ${["Today", "Tomorrow"].map(label => {
              const day = label.toLowerCase();
              return ui.chip({ label, active: rem.quickDay === day, act: "rem-quick-day",
                attrs: { "data-day": day, ...(!rem.sortMenuOpen && ui.native(label, true)) }, id: "rem-qday-" + day });
            }).join("")}
          </div>
        </div>` : ""}

        ${isCompletedView && rows.length > 0 ? `<div class="prod-row" style="justify-content:flex-end">
          ${ui.button({ label: "Clear completed", size: "sm", variant: "destructive", act: "rem-clear-completed", id: "rem-clear-done-btn" })}
        </div>` : ""}

        ${rows.length === 0 ? ui.emptyState({
          id: "rem-detail-empty",
          icon: "checkCircle",
          title: isCompletedView ? "No completed" : "All clear",
          detail: isCompletedView ? "Completed reminders appear here." : "Nothing left on this list.",
        }) : ui.listGroup({
          id: "rem-detail-list",
          rows: reminderRows(rows, !isListView, canOpen),
        })}
      </div>
    </div>
    ${renderReminderDialogs(rem)}
  </div>`;
}

let nextListVisit = 0;
function editListDraft(rem, patch) {
  if (rem.listDialog) rem.listDialog = { ...rem.listDialog, ...patch };
}

function renderReminderDialogs(rem) {
  let html = "";
  if (rem.listDialog) {
    const ld = rem.listDialog;
    const native = P.nativeSuite && !ld.id && rem.view === "Overview" && !rem.searchQuery.trim() && !rem.sortMenuOpen && !rem.syncError;
    html += ui.dialog({
      id: "rem-list-dialog",
      title: ld.id ? "Edit list" : "New list",
      scrimAct: "rem-list-dialog-close",
      body: `<div class="prod-stack" style="padding:0"${native ? ' data-native-title="New list"' : ""}>
        <div class="prod-row" style="justify-content:center">
          <span class="rem-list-badge rem-color-${esc(ld.color)}" style="width:3rem;height:3rem">${ui.icon(listIconName(ld.icon), "ico-md")}</span>
          ${native ? ui.iconBtn({ icon: "x", ariaLabel: "Close list editor", act: "rem-list-dialog-close", attrs: ui.native("Close list editor", true), id: "rem-ld-close" }) : ""}
        </div>
        <input class="field" placeholder="List name" value="${esc(ld.name)}" data-input="rem-list-name" data-proto-id="rem-ld-name" aria-label="List name"${native ? ' data-native-control="List name" data-native-review="true"' : ""}>
        <div class="prod-wrap" data-proto-id="rem-ld-colors">
          ${REM_COLORS.map((c) => ui.chip({
            label: c.label,
            active: ld.color === c.id,
            act: "rem-ld-color",
            attrs: { "data-color": c.id, ...ui.native(native && c.label) },
            id: `rem-ld-col-${c.id}`,
          })).join("")}
        </div>
        <div class="prod-wrap" data-proto-id="rem-ld-icons">
          ${REM_ICONS.map((ic) => ui.chip({
            label: ic.label,
            icon: ic.icon,
            active: ld.icon === ic.id,
            act: "rem-ld-icon",
            attrs: { "data-icon": ic.id, ...ui.native(native && ic.label) },
            id: `rem-ld-ico-${ic.id}`,
          })).join("")}
        </div>
      </div>`,
      actions: [
        ui.button({ label: "Cancel", variant: "secondary", act: "rem-list-dialog-close", attrs: ui.native(native && "Cancel", true), id: "rem-ld-cancel" }),
        ui.button({ label: ld.id ? "Save list" : "Create list", act: "rem-list-dialog-save", disabled: !ld.name.trim(), id: "rem-ld-save" }),
      ].join(""),
    });
  }
  if (rem.deleteListId) {
    const target = rem.lists.find((l) => l.id === rem.deleteListId);
    const count = rem.items.filter((i) => i.listId === rem.deleteListId).length;
    if (target) {
      html += ui.dialog({
        id: "rem-del-list-dialog",
        title: `Delete "${target.name}"?`,
        description: count > 0 ? `This list has ${count} reminder(s). Choose what to do with them.` : "This empty list will be removed.",
        scrimAct: "rem-list-del-cancel",
        body: count > 0 ? `<div class="prod-stack" style="padding:0">
          ${ui.button({ label: "Move reminders to Reminders", variant: "secondary", act: "rem-list-del-confirm", attrs: { "data-mode": "reassign" }, id: "rem-del-reassign", full: true })}
          ${ui.button({ label: "Delete list and reminders", variant: "destructive", act: "rem-list-del-confirm", attrs: { "data-mode": "cascade" }, id: "rem-del-cascade", full: true })}
        </div>` : "",
        actions: count > 0
          ? ui.button({ label: "Cancel", variant: "ghost", act: "rem-list-del-cancel", id: "rem-del-cancel" })
          : [
            ui.button({ label: "Cancel", variant: "secondary", act: "rem-list-del-cancel", id: "rem-del-cancel" }),
            ui.button({ label: "Delete list", variant: "destructive", act: "rem-list-del-confirm", attrs: { "data-mode": "cascade" }, id: "rem-del-empty-ok" }),
          ].join(""),
      });
    }
  }
  return html;
}

function renderReminderAlertOverlay(S) {
  const id = S.rem.dueAlertId;
  if (!id) return "";
  const item = S.rem.items.find((i) => i.id === id);
  if (!item) return "";
  return `<div class="rem-alert-banner" role="alertdialog" aria-label="Due reminder" data-proto-id="reminder-alert-overlay">
    <div class="prod-row-between">
      <div class="prod-row" style="min-width:0;flex:1">
        <span class="list-row-icon" style="color:var(--alpha)">${ui.icon("bell", "ico-sm")}</span>
        <button type="button" style="text-align:left;min-width:0;flex:1" data-act="rem-alert-open" data-id="${esc(item.id)}" data-proto-id="rem-alert-title">
          <div style="font-weight:var(--weight-semibold);font-size:var(--text-sm)" class="truncate">${esc(item.title)}</div>
          <div class="prod-meta">Due now · Reminders</div>
        </button>
      </div>
      ${ui.iconBtn({ icon: "x", ariaLabel: "Dismiss reminder alert", act: "rem-alert-dismiss", id: "rem-alert-dismiss" })}
    </div>
    <div class="prod-wrap">
      ${ui.button({ label: "Done", size: "sm", icon: "check", act: "rem-alert-done", attrs: { "data-id": item.id }, id: "rem-alert-done" })}
      ${ui.button({ label: "10m", size: "sm", variant: "secondary", act: "rem-alert-snooze", attrs: { "data-id": item.id, "data-dur": "10m" }, id: "rem-alert-s10" })}
      ${ui.button({ label: "1h", size: "sm", variant: "secondary", act: "rem-alert-snooze", attrs: { "data-id": item.id, "data-dur": "1h" }, id: "rem-alert-s1h" })}
      ${ui.button({ label: "Tomorrow", size: "sm", variant: "secondary", act: "rem-alert-snooze", attrs: { "data-id": item.id, "data-dur": "Tomorrow" }, id: "rem-alert-stom" })}
      ${ui.button({ label: "Open", size: "sm", variant: "ghost", act: "rem-alert-open", attrs: { "data-id": item.id }, id: "rem-alert-open" })}
    </div>
  </div>`;
}

P.registerDomain("clock-reminders", {
  state: () => ({
    clk: initialClockState(),
    rem: initialRemindersState(),
  }),

  views: {
    Clock: (S) => renderClockView(S),
    Reminders: (S) => renderRemindersView(S),
  },

  slots: {
    "home/card:TimerCard": (S) => {
      if (S.scenario === "empty") return "";
      const active = activeTimerForHome(S.clk);
      if (!active) return "";
      const ringing = active.status === "Ringing";
      const time = ringing ? "Time's up" : ui.fmtTime(active.remainSec);
      const detail = active.label || "Timer";
      const progress = ringing || active.totalSec <= 0
        ? null
        : Math.max(0, Math.min(1, (active.totalSec - active.remainSec) / active.totalSec));
      const iconHtml = progress === null
        ? ui.icon("timer", "home-card-ico")
        : ui.homeClockRing(progress, ui.icon("timer", "home-card-ico"));
      const body = `<span class="home-card-text home-card-line-row">
        <span class="home-card-line-title tabular${ringing ? " warn" : ""}">${esc(time)}</span>
        <span class="home-card-line-detail">${esc(detail)}</span>
      </span>`;
      return ui.homeCard({
        iconLabel: "Clock",
        iconHtml,
        act: "clk-open-timers",
        attrs: { "aria-label": `Clock timer: ${detail} ${time}` },
        id: "home-card-timer",
        body,
      });
    },
    "home/card:AlarmCard": (S) => {
      if (S.scenario === "empty") return "";
      // Strict spec mutual exclusion: AlarmCard MUST be hidden whenever TimerCard is active!
      if (activeTimerForHome(S.clk)) return "";
      const next = S.clk.alarms.find((a) => a.enabled);
      if (!next) return "";
      const time = fmtAlarmTime(next);
      const detail = [next.label || "", alarmCountdown(next, S.clk.nowSec)].filter(Boolean).join(" · ") || "Alarm";
      const body = `<span class="home-card-text home-card-line-row">
        <span class="home-card-line-title tabular">${esc(time)}</span>
        <span class="home-card-line-detail">${esc(detail)}</span>
      </span>`;
      return ui.homeCard({
        iconLabel: "Clock",
        iconHtml: ui.icon("alarm", "home-card-ico"),
        act: "clk-open-alarms",
        attrs: { "aria-label": `Clock alarm: ${time}` },
        id: "home-card-alarm",
        body,
      });
    },
  },

  overlays: (S) => {
    const top = renderReminderAlertOverlay(S);
    const modal = renderClockAlertOverlay(S);
    if (!top && !modal) return null;
    return { top, modal };
  },

  actions: {
    /* Clock navigation & tabs */
    "clk-tab": ({ clk }, el) => {
      clk.tab = el.dataset.tab || "World";
      clk.alarmMenu = null;
      clk.cityMenuId = null;
      clk.cityPicker = null;
    },
    "clk-open-timers": (S, _el, ctx) => { S.clk.tab = "Timers"; ctx.navTo("Clock"); },
    "clk-open-alarms": (S, _el, ctx) => { S.clk.tab = "Alarms"; ctx.navTo("Clock"); },
    "clk-fix-delivery": (S, _el, ctx) => { S.clk.deliveryWarning = ""; ctx.showToast("Alarm alerts enabled"); },

    /* World Clock */
    "clk-city-sheet-open": ({ clk }) => { clk.cityMenuId = null; clk.cityPicker = { query: "" }; },
    "clk-city-clear": ({ clk }) => { if (clk.cityPicker) clk.cityPicker = { query: "" }; },
    "clk-city-sheet-close": ({ clk }) => { clk.cityPicker = null; },
    "clk-city-add": (S, el, ctx) => {
      const row = cityResults(S.clk).find(r => r.item.id === el.dataset.id && r.action);
      if (!row || S.clk.tab !== "World") return;
      S.clk.cities = [...S.clk.cities, { ...row.item }];
      S.clk.cityPicker = null;
      ctx.showToast(`Added ${row.item.city}`);
    },
    "clk-city-menu": (S, el) => { S.clk.cityMenuId = S.clk.cityMenuId === el.dataset.id ? null : el.dataset.id; },
    "clk-city-move": (S, el) => {
      const idx = S.clk.cities.findIndex((c) => c.id === el.dataset.id);
      const next = idx + Number(el.dataset.dir || 0);
      if (idx >= 0 && next >= 0 && next < S.clk.cities.length) {
        const copy = [...S.clk.cities];
        [copy[idx], copy[next]] = [copy[next], copy[idx]];
        S.clk.cities = copy;
        S.clk.cityMenuId = null;
      }
    },
    "clk-city-rm": (S, el, ctx) => {
      const target = S.clk.cities.find((c) => c.id === el.dataset.id);
      S.clk.cities = S.clk.cities.filter((c) => c.id !== el.dataset.id);
      S.clk.cityMenuId = null;
      if (target) ctx.showToast(`Removed ${target.city}`);
    },

    /* Alarms */
    "clk-alarm-toggle": (S, el) => {
      const a = S.clk.alarms.find((x) => x.id === el.dataset.id);
      if (a) changeAlarm(S.clk, a, { enabled: !a.enabled });
    },
    "clk-alarm-menu": ({ clk }, el) => {
      const index = clk.alarms.findIndex(a => a.id === el.dataset.id);
      clk.alarmMenu = index < 0 || clk.alarmMenu?.item.id === el.dataset.id ? null : { item: clk.alarms[index], index };
    },
    "clk-alarm-new": (S) => {
      S.clk.alarmMenu = null;
      S.clk.alarmRevision++;
      S.clk.alarmEditor = { id: null, hour: 7, minute: P.nativeSuite ? 0 : 30, ampm: "AM", days: P.nativeSuite ? [] : [1, 2, 3, 4, 5], label: "", sound: "radar", snoozeMin: 10, vibrate: true };
    },
    "clk-alarm-edit": (S, el) => {
      const a = S.clk.alarms.find((x) => x.id === el.dataset.id);
      if (!a) return;
      S.clk.alarmMenu = null;
      S.clk.alarmRevision++;
      S.clk.alarmEditor = { ...a, days: [...a.days], status: "Idle", original: a };
    },
    "clk-alarm-ed-cancel": (S) => { S.clk.alarmEditor = null; },
    "clk-ed-step": editAlarm((ed, el) => {
      const d = Number(el.dataset.delta || 1);
      if (el.dataset.part === "hour") {
        if (P.nativeSuite && ((ed.hour === 11 && d === 1) || (ed.hour === 12 && d === -1))) {
          ed.ampm = ed.ampm === "AM" ? "PM" : "AM";
        }
        ed.hour = ((ed.hour - 1 + d + 12) % 12) + 1;
      } else ed.minute = (ed.minute + d + 60) % 60;
    }),
    "clk-ed-ampm": editAlarm(ed => { ed.ampm = ed.ampm === "AM" ? "PM" : "AM"; }),
    "clk-ed-day": editAlarm((ed, el) => {
      const d = Number(el.dataset.day);
      ed.days = ed.days.includes(d) ? ed.days.filter((x) => x !== d) : [...ed.days, d].sort();
    }),
    "clk-ed-day-preset": editAlarm((ed, el) => {
      ed.days = el.dataset.days ? el.dataset.days.split(",").map(Number) : [];
    }),
    "clk-ed-mute": editAlarm(ed => { ed.sound = "silent"; }),
    "clk-ed-choice-open": (S, el) => {
      const ed = S.clk.alarmEditor;
      if (ed && !ed.picker && alarmChoices.has(el.dataset.field)) ed.picker = el.dataset.field;
    },
    "clk-ed-choice-close": (S) => { delete S.clk.alarmEditor?.picker; },
    "clk-ed-choice-pick": editAlarm((ed, el) => chooseAlarmOption(ed, ed.picker, el.value)),
    "clk-ed-vibrate": editAlarm(ed => { ed.vibrate = !ed.vibrate; }),
    "clk-alarm-ed-save": (S, _el, ctx) => {
      if (!currentAlarmDraft(S.clk, ctx)) return;
      const { original, ...ed } = S.clk.alarmEditor;
      const rec = { ...ed, id: ed.id || `al-${Date.now()}`, snoozeMin: Number(ed.snoozeMin) || 10, enabled: original?.enabled ?? true, status: "Idle", snoozeUntilSec: 0 };
      if (original) changeAlarm(S.clk, original, rec);
      else S.clk.alarms = [...S.clk.alarms, rec];
      S.clk.alarmEditor = null;
      ctx.showToast(!rec.enabled ? "Alarm saved and still off" : ed.id ? "Alarm updated" : "Alarm saved");
    },
    "clk-alarm-delete": (S, el, ctx) => {
      const snap = S.clk.alarms.find((a) => a.id === el.dataset.id);
      if (S.clk.alarmEditor && (!currentAlarmDraft(S.clk, ctx) || S.clk.alarmEditor.original !== snap)) return;
      if (!snap) return;
      S.clk.alarms = S.clk.alarms.filter((a) => a.id !== snap.id);
      syncMute(S.clk);
      S.clk.alarmEditor = null;
      S.clk.alarmMenu = null;
      ctx.showToast(`Deleted ${fmtAlarmTime(snap)}`, "Undo", () => { S.clk.alarms = [...S.clk.alarms, snap]; });
    },
    "clk-alarm-snooze": (S, el, ctx) => {
      const a = S.clk.alarms.find((x) => x.id === el.dataset.id);
      if (!a?.enabled || a.status !== "Ringing") return;
      changeAlarm(S.clk, a, { status: "Snoozed", snoozeUntilSec: S.clk.nowSec + a.snoozeMin * 60 });
      ctx.showToast(`Snoozed for ${a.snoozeMin} minutes`);
    },
    "clk-alarm-dismiss": (S, el, ctx) => {
      const a = S.clk.alarms.find((x) => x.id === el.dataset.id);
      if (!a?.enabled || (a.status !== "Ringing" && a.status !== "Snoozed")) return;
      changeAlarm(S.clk, a, { enabled: a.days.length > 0 });
      ctx.showToast("Alarm dismissed");
    },
    "clk-ring-mute": (S, el) => {
      const alert = ringingAlert(S.clk);
      if (alert && alert.id === el.dataset.id) S.clk.mutedAlertId = alert.id;
    },
    "clk-missed-dismiss": (S, el) => { S.clk.missedAlarms = S.clk.missedAlarms.filter((m) => m.id !== el.dataset.id); },

    /* Timers */
    "clk-timer-preset": (S, el, ctx) => {
      const label = el.dataset.label || "Timer";
      if (createTimer(S.clk, Number(el.dataset.sec), label)) ctx.showToast(`Started ${label}`);
    },
    "clk-timer-new-open": (S) => {
      S.clk.newTimerPage = P.nativeSuite ? { h: 0, m: 5, s: 0, label: "", ...S.clk.timerDraft } : { h: "0", m: "5", s: "0", label: "" };
    },
    "clk-timer-new-close": (S) => {
      if (P.nativeSuite) S.clk.timerDraft = S.clk.newTimerPage;
      S.clk.newTimerPage = null;
    },
    "clk-nt-step": (S, el) => {
      const unit = timerUnits.find(item => item.key === el.dataset.part);
      const draft = S.clk.newTimerPage;
      if (!draft || !unit) return;
      const next = timerStep(draft, unit, el.dataset.direction);
      if (next !== undefined) S.clk.newTimerPage = { ...draft, [unit.key]: next };
    },
    "clk-timer-new-start": (S, _el, ctx) => {
      const nt = S.clk.newTimerPage;
      if (!nt) return;
      const total = timerSeconds(nt);
      if (!createTimer(S.clk, total, nt.label.trim() || `${fmtTime(total)} timer`)) return;
      if (P.nativeSuite) S.clk.timerDraft = { ...nt, label: "" };
      S.clk.newTimerPage = null;
      ctx.showToast("Timer started");
    },
    "clk-timer-start": (S, el) => {
      const t = S.clk.timers.find((x) => x.id === el.dataset.id);
      if (t?.status === "Ready" || t?.status === "Paused") t.status = "Running";
    },
    "clk-timer-pause": (S, el) => {
      const t = S.clk.timers.find((x) => x.id === el.dataset.id);
      if (t?.status === "Running") t.status = "Paused";
    },
    "clk-timer-reset": (S, el) => {
      const t = S.clk.timers.find((x) => x.id === el.dataset.id);
      if (t && t.status !== "Ready") resetTimer(S.clk, t);
    },
    // spec/app/clock/timers.md, "Adding time extends a running or paused timer and restarts a ringing timer"
    "clk-timer-plus1": (S, el) => {
      const t = S.clk.timers.find((x) => x.id === el.dataset.id);
      if (!t || t.status === "Ready") return;
      t.remainSec += 60;
      if (t.status === "Ringing") {
        t.status = "Running";
        syncMute(S.clk);
      }
    },
    "clk-timer-stop": (S, el, ctx) => {
      const t = S.clk.timers.find((x) => x.id === el.dataset.id);
      if (t?.status !== "Ringing") return;
      resetTimer(S.clk, t);
      ctx.showToast(P.nativeSuite ? "Timer dismissed" : "Timer stopped");
    },
    "clk-timer-delete": (S, el, ctx) => {
      S.clk.timers = S.clk.timers.filter((x) => x.id !== el.dataset.id);
      syncMute(S.clk);
      ctx.showToast("Timer deleted");
    },

    /* Stopwatch */
    "clk-sw-toggle": (S) => { S.clk.stopwatch.running = !S.clk.stopwatch.running; },
    "clk-sw-lap": (S) => {
      const sw = S.clk.stopwatch;
      const splitMs = sw.elapsedMs - sw.lapStartMs;
      sw.laps = [{ num: sw.laps.length + 1, splitMs, totalMs: sw.elapsedMs }, ...sw.laps];
      sw.lapStartMs = sw.elapsedMs;
    },
    "clk-sw-reset": (S) => { S.clk.stopwatch = { running: false, elapsedMs: 0, lapStartMs: 0, laps: [] }; },

    /* Reminders */
    "rem-open-view": (S, el) => {
      S.rem.view = el.dataset.view || "Overview";
      S.rem.sortMenuOpen = false;
      S.rem.manageListId = null;
      if (!P.nativeSuite) S.rem.quickTitle = "";
      S.rem.quickDay = "none";
    },
    "rem-clear-search": (S) => { S.rem.searchQuery = ""; },
    "rem-back-overview": (S) => {
      S.rem.view = "Overview";
      S.rem.sortMenuOpen = false;
      S.rem.quickTitle = "";
      S.rem.quickDay = "none";
    },
    "rem-sort-toggle": (S) => { S.rem.sortMenuOpen = !S.rem.sortMenuOpen; },
    "rem-set-sort": (S, el) => {
      const key = el.dataset.sort || "due";
      if (P.nativeSuite) {
        S.rem.sortDescending = key === S.rem.sortBy ? !S.rem.sortDescending : key === "created" || key === "priority";
        S.rem.sortMenuOpen = false;
      }
      S.rem.sortBy = key;
    },
    "rem-set-prio": (S, el) => {
      S.rem.filterPriority = el.dataset.prio || "all";
      if (P.nativeSuite) S.rem.sortMenuOpen = false;
    },
    "rem-toggle-show-done": (S) => {
      S.rem.showCompleted = !S.rem.showCompleted;
      if (P.nativeSuite) S.rem.sortMenuOpen = false;
    },
    "rem-quick-day": (S, el) => { S.rem.quickDay = S.rem.quickDay === el.dataset.day ? "none" : el.dataset.day; },
    "rem-quick-submit": (S, _el, ctx) => {
      const title = S.rem.quickTitle.trim();
      if (!title) return;
      const listId = S.rem.view.startsWith("List:") ? S.rem.view.slice(5) : "default";
      const defaultToday = ["Smart:Today", "Smart:Scheduled"].includes(S.rem.view) || (P.nativeSuite && S.rem.view === "Smart:Overdue");
      const dueDate = S.rem.quickDay === "tomorrow" ? "2026-12-10" : S.rem.quickDay === "today" || defaultToday ? "2026-12-09" : "";
      S.rem.items = [{
        ...(P.nativeSuite && { revision: nextRevision(S) }),
        id: `r-${Date.now()}`, title, notes: "", listId, dueDate, dueTime: "", overdue: false,
        repeat: "None", alert: dueDate ? "At due time" : "No alert", priority: "None",
        flagged: S.rem.view === "Smart:Flagged", done: false, snoozed: false, createdOrder: S.rem.items.length + 1,
      }, ...S.rem.items];
      S.rem.quickTitle = "";
      S.rem.quickDay = "none";
      ctx.showToast(`Added "${title}"`);
    },
    "rem-toggle-done": (S, el, ctx) => {
      const item = S.rem.items.find((i) => i.id === el.dataset.id);
      if (!item) return;
      if (P.nativeSuite) return toggleReminder(S, item, ctx);
      const prev = { ...item };
      if (!item.done && item.repeat !== "None") {
        item.dueDate = "2026-12-16";
        item.overdue = false;
        ctx.showToast(`Completed "${item.title}" · Next due Dec 16`, "Undo", () => { Object.assign(item, prev); });
      } else {
        item.done = !item.done;
        if (item.done) item.overdue = false;
        ctx.showToast(item.done ? `Completed "${item.title}"` : `Reopened "${item.title}"`, "Undo", () => { Object.assign(item, prev); });
      }
    },
    "rem-clear-completed": (S, _el, ctx) => {
      ctx.openConfirm({
        id: "rem-clear-confirm",
        title: "Clear completed?",
        description: "All completed reminders will be permanently removed.",
        confirmLabel: "Clear",
        danger: true,
        onConfirm: () => {
          S.rem.items = S.rem.items.filter((i) => !i.done);
          ctx.showToast("Cleared completed reminders");
        },
      });
      return false;
    },
    "rem-new-editor": (S) => {
      const listId = S.rem.view.startsWith("List:") ? S.rem.view.slice(5) : "default";
      const hasDate = ["Smart:Today", "Smart:Scheduled"].includes(S.rem.view) || (P.nativeSuite && S.rem.view === "Smart:Overdue");
      S.rem.editor = {
        id: null, title: "", notes: "", hasDate, date: "2026-12-09", hasTime: false, time: "09:00",
        repeat: "None", alert: hasDate ? "At due time" : "No alert", listId, priority: "None", flagged: false, subpage: null, conflict: false,
      };
    },
    "rem-open-editor": (S, el) => {
      const item = S.rem.items.find((i) => i.id === el.dataset.id);
      if (!item) return;
      S.rem.editor = {
        id: item.id, title: item.title, notes: item.notes, hasDate: Boolean(item.dueDate), date: item.dueDate || "2026-12-09",
        hasTime: Boolean(item.dueTime), time: item.dueTime || "09:00", repeat: item.repeat, alert: item.alert,
        listId: item.listId, priority: item.priority, flagged: item.flagged, subpage: null, conflict: false,
      };
    },
    "rem-ed-close": (S) => { S.rem.editor = null; },
    "rem-ed-toggle": (S, el) => {
      const ed = S.rem.editor;
      if (!ed) return;
      const field = el.dataset.field;
      ed[field] = !ed[field];
      if (field === "hasDate" && !ed.hasDate) {
        Object.assign(ed, { hasTime: false, repeat: "None", alert: "No alert" });
      } else if (field === "hasDate" || (field === "hasTime" && ed.hasTime && !ed.hasDate)) {
        enableReminderDate(ed);
      }
      if (field === "hasTime" && ed.hasTime) ed.time = timePresets[0][1];
    },
    "rem-ed-preset": (S, el) => {
      const ed = S.rem.editor;
      const { field, val } = el.dataset;
      if (!ed || ed.subpage || S.view !== "Reminders") return;
      const presets = field === "date" ? datePresets : field === "time" ? timePresets : [];
      if (!presets.some(([, value]) => value === val)) return;
      if (P.nativeSuite && (!ed.hasDate || (field === "time" && !ed.hasTime))) return;
      if (!ed.hasDate) enableReminderDate(ed);
      if (!P.nativeSuite && field === "date" && ed.alert === "No alert") ed.alert = "At due time";
      if (field === "time") ed.hasTime = true;
      ed[field] = val;
    },
    "rem-ed-sub": (S, el) => { if (S.rem.editor) S.rem.editor.subpage = el.dataset.sub; },
    "rem-ed-sub-close": (S) => { if (S.rem.editor) S.rem.editor.subpage = null; },
    "rem-ed-pick-sub": (S, el) => {
      if (S.rem.editor) {
        S.rem.editor[el.dataset.field] = el.dataset.val;
        S.rem.editor.subpage = null;
      }
    },
    "rem-ed-resolve": (S, el, ctx) => {
      if (S.rem.editor) S.rem.editor.conflict = false;
      ctx.showToast(el.dataset.how === "mine" ? "Kept your edits" : "Loaded saved reminder");
    },
    "rem-ed-save": (S, _el, ctx) => {
      const ed = S.rem.editor;
      if (!ed || !ed.title.trim()) return;
      const rec = {
        ...(P.nativeSuite && { revision: nextRevision(S, S.rem.items.find(i => i.id === ed.id)), snoozedUntil: null }),
        id: ed.id || `r-${Date.now()}`, title: ed.title.trim(), notes: ed.notes.trim(), listId: ed.listId,
        dueDate: ed.hasDate ? ed.date : "", dueTime: ed.hasDate && ed.hasTime ? ed.time : "",
        overdue: false, repeat: ed.repeat, alert: ed.alert, priority: ed.priority, flagged: ed.flagged,
        done: false, snoozed: false, createdOrder: S.rem.items.length + 1,
      };
      if (ed.id) S.rem.items = S.rem.items.map((i) => (i.id === ed.id ? { ...i, ...rec } : i));
      else S.rem.items = [rec, ...S.rem.items];
      S.rem.editor = null;
      ctx.showToast(ed.id ? "Reminder updated" : "Reminder saved");
    },
    "rem-delete": (S, el, ctx) => {
      const snap = S.rem.items.find((i) => i.id === el.dataset.id);
      if (!snap) return;
      S.rem.items = S.rem.items.filter((i) => i.id !== snap.id);
      S.rem.editor = null;
      ctx.showToast(`Deleted "${snap.title}"`, "Undo", () => { S.rem.items = [snap, ...S.rem.items]; });
    },
    "rem-list-manage": (S, el) => { S.rem.manageListId = S.rem.manageListId === el.dataset.id ? null : el.dataset.id; },
    "rem-list-new": (S) => { S.rem.listDialog = { id: null, name: "", color: "blue", icon: "list", visit: ++nextListVisit }; },
    "rem-list-edit": (S, el) => {
      const l = S.rem.lists.find((x) => x.id === el.dataset.id);
      if (l) { S.rem.listDialog = { id: l.id, name: l.name, color: l.color, icon: l.icon }; S.rem.manageListId = null; }
    },
    "rem-list-dialog-close": (S) => { S.rem.listDialog = null; },
    "rem-ld-color": (S, el) => editListDraft(S.rem, { color: el.dataset.color }),
    "rem-ld-icon": (S, el) => editListDraft(S.rem, { icon: el.dataset.icon }),
    "rem-list-dialog-save": (S, _el, ctx) => {
      const ld = S.rem.listDialog;
      if (!ld || !ld.name.trim()) return;
      if (ld.id) {
        S.rem.lists = S.rem.lists.map((l) => (l.id === ld.id ? { ...l, name: ld.name.trim(), color: ld.color, icon: ld.icon } : l));
      } else {
        S.rem.lists = [...S.rem.lists, { id: `list-${Date.now()}`, name: ld.name.trim(), color: ld.color, icon: ld.icon, isDefault: false }];
      }
      S.rem.listDialog = null;
      ctx.showToast(ld.id ? "List updated" : "List created");
    },
    "rem-list-del-ask": (S, el) => { S.rem.deleteListId = el.dataset.id; S.rem.manageListId = null; },
    "rem-list-del-cancel": (S) => { S.rem.deleteListId = null; },
    "rem-list-del-confirm": (S, el, ctx) => {
      const id = S.rem.deleteListId;
      if (!id) return;
      if (el.dataset.mode === "reassign") {
        S.rem.items = S.rem.items.map((i) => (i.listId === id ? { ...i, listId: "default" } : i));
      } else {
        S.rem.items = S.rem.items.filter((i) => i.listId !== id);
      }
      S.rem.lists = S.rem.lists.filter((l) => l.id !== id);
      S.rem.deleteListId = null;
      ctx.showToast("List deleted");
    },
    "rem-prop-accept": (S, _el, ctx) => {
      const p = S.rem.agentProposal;
      p.status = "Accepted";
      S.rem.items = [{
        ...(P.nativeSuite && { revision: nextRevision(S) }),
        id: `r-ag-${Date.now()}`, title: p.title, notes: "Proposed by Alpha", listId: "personal",
        dueDate: "2026-12-11", dueTime: "09:00", overdue: false, repeat: "None", alert: "At due time",
        priority: p.priority, flagged: false, done: false, snoozed: false, createdOrder: S.rem.items.length + 1,
      }, ...S.rem.items];
      ctx.showToast("Added proposed reminder");
    },
    "rem-prop-decline": (S, _el, ctx) => { S.rem.agentProposal.status = "Declined"; ctx.showToast("Declined proposal"); },
    "rem-alert-dismiss": (S) => { S.rem.dueAlertId = null; },
    "rem-alert-done": (S, el, ctx) => {
      const item = S.rem.items.find((i) => i.id === el.dataset.id);
      if (P.nativeSuite) {
        S.rem.dueAlertId = null;
        if (item && !item.done) toggleReminder(S, item, ctx);
        return;
      }
      if (item) { item.done = true; item.overdue = false; }
      S.rem.dueAlertId = null;
      ctx.showToast("Reminder completed", "Undo", () => { if (item) { item.done = false; item.overdue = true; } });
    },
    "rem-alert-snooze": (S, el, ctx) => {
      const item = S.rem.items.find((i) => i.id === el.dataset.id);
      if (P.nativeSuite && item) snoozeReminder(S, item, el.dataset.dur);
      else if (item) { item.snoozed = true; item.overdue = false; }
      S.rem.dueAlertId = null;
      ctx.showToast(`Snoozed ${el.dataset.dur}`);
    },
    "rem-alert-open": (S, el, ctx) => {
      const item = S.rem.items.find((i) => i.id === el.dataset.id);
      S.rem.dueAlertId = null;
      if (item) {
        S.rem.editor = {
          id: item.id, title: item.title, notes: item.notes, hasDate: Boolean(item.dueDate), date: item.dueDate || "2026-12-09",
          hasTime: Boolean(item.dueTime), time: item.dueTime || "09:00", repeat: item.repeat, alert: item.alert,
          listId: item.listId, priority: item.priority, flagged: item.flagged, subpage: null, conflict: false,
        };
      }
      ctx.navTo("Reminders");
    },
  },

  inputs: {
    "clk-city-search": ({ clk }, el) => { if (clk.cityPicker) clk.cityPicker = { query: el.value }; },
    "clk-alarm-ed": editAlarm((ed, el) => { ed.label = el.value; }),
    "clk-nt": (S, el) => {
      const draft = S.clk.newTimerPage;
      const key = el.dataset.field;
      if (draft && Object.hasOwn(draft, key)) S.clk.newTimerPage = { ...draft, [key]: el.value };
    },
    "rem-search": (S, el) => { S.rem.searchQuery = el.value; },
    "rem-quick": (S, el) => { S.rem.quickTitle = el.value; },
    "rem-ed": (S, el) => { if (S.rem.editor) S.rem.editor[el.dataset.field] = el.value; },
    "rem-list-name": (S, el) => editListDraft(S.rem, { name: el.value }),
  },

  changes: {
    "clk-alarm-ed": editAlarm((ed, el) => { ed.sound = el.value; }),
    "clk-ed-choice": editAlarm((ed, el) => {
      if (!ed.picker) chooseAlarmOption(ed, el.dataset.field, el.value);
    }),
    "rem-ed": (S, el) => { if (S.rem.editor) S.rem.editor[el.dataset.field] = el.value; },
  },

  tick: (S) => {
    let dirty = false;
    S.clk.nowSec++;
    if (S.view === "Clock" && S.clk.tab === "World") dirty = true;
    for (const a of S.clk.alarms) {
      if (!a.enabled || a.status !== "Snoozed") continue;
      const left = a.snoozeUntilSec - S.clk.nowSec;
      if (left <= 0) changeAlarm(S.clk, a, { status: "Ringing" });
      if (left <= 0 || left % 60 === 0) dirty = true;
    }
    for (const t of S.clk.timers) {
      if (t.status === "Running") {
        t.remainSec = Math.max(0, t.remainSec - 1);
        if (t.remainSec === 0) {
          t.status = "Ringing";
          syncMute(S.clk);
        }
        dirty = true;
      }
    }
    if (S.clk.stopwatch.running) {
      S.clk.stopwatch.elapsedMs += 1000;
      dirty = true;
    }
    return dirty;
  },

  scenarios: {
    happy: (S) => { S.clk = initialClockState(); S.rem = initialRemindersState(); },
    empty: (S) => {
      S.clk = initialClockState();
      S.clk.cities = [];
      S.clk.alarms = [];
      S.clk.timers = [];
      S.rem = initialRemindersState();
      S.rem.lists = [{ id: "default", name: "Reminders", color: "accent", icon: "list", isDefault: true }];
      S.rem.items = [];
      S.rem.agentProposal = null;
    },
    offline: (S) => {
      S.clk = initialClockState();
      S.clk.deliveryWarning = "exact";
      S.rem = initialRemindersState();
      S.rem.syncError = "Offline — reminder sync paused";
    },
    ringing: (S) => {
      S.clk = initialClockState();
      S.clk.tab = "Alarms";
      if (S.clk.alarms[0]) S.clk.alarms[0].status = "Ringing";
    },
    "reminder-alert": (S) => {
      S.rem = initialRemindersState();
      S.rem.dueAlertId = "r-1";
    },
    "*": (S) => {
      S.clk.mutedAlertId = null;
      for (const a of S.clk.alarms) if (a.status === "Ringing") changeAlarm(S.clk, a, {});
      for (const t of S.clk.timers) if (t.status === "Ringing") resetTimer(S.clk, t);
      S.rem.dueAlertId = null;
      S.rem.syncError = "";
      S.clk.deliveryWarning = "";
    },
  },

  onNavigate: (S, nextView, opts) => {
    if (P.nativeSuite) {
      S.clk.alarmMenu = null;
      S.clk.cityMenuId = null;
    }
    if (nextView === "Clock" && opts && opts.tab) S.clk.tab = opts.tab;
    if (S.clk.tab !== "World") S.clk.cityPicker = null;
  },

  onBack: (S) => {
    // Block Back while a ringing alarm/timer alert is active
    if (S.clk.alarms.some((a) => a.status === "Ringing") || S.clk.timers.some((t) => t.status === "Ringing")) return true;
    if (S.rem.dueAlertId) { S.rem.dueAlertId = null; return true; }
    if (S.view === "Clock") {
      if (S.clk.alarmMenu) { S.clk.alarmMenu = null; return true; }
      if (S.clk.alarmEditor?.picker) { delete S.clk.alarmEditor.picker; return true; }
      if (S.clk.alarmEditor) { S.clk.alarmEditor = null; return true; }
      if (S.clk.cityPicker) { S.clk.cityPicker = null; return true; }
      if (S.clk.cityMenuId) { S.clk.cityMenuId = null; return true; }
      if (S.clk.newTimerPage) {
        if (P.nativeSuite) S.clk.timerDraft = S.clk.newTimerPage;
        S.clk.newTimerPage = null;
        return true;
      }
    }
    if (S.view === "Reminders") {
      if (S.rem.deleteListId) { S.rem.deleteListId = null; return true; }
      if (S.rem.listDialog) { S.rem.listDialog = null; return true; }
      if (S.rem.editor) {
        if (S.rem.editor.subpage) { S.rem.editor.subpage = null; return true; }
        S.rem.editor = null;
        return true;
      }
      if (P.nativeSuite && S.rem.sortMenuOpen) { S.rem.sortMenuOpen = false; return true; }
      if (S.rem.view !== "Overview") {
        S.rem.quickTitle = "";
        S.rem.quickDay = "none";
        S.rem.view = "Overview";
        return true;
      }
    }
    return false;
  },
});
})();
