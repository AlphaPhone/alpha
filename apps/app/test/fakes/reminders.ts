// spec/agent/index.md, "The page reaches exactly the routes its platform services call, and nothing else"
import type {
  AndroidReminderBoundOperation, AndroidReminderCancelInput, AndroidReminderRecord, AndroidReminderScheduleInput,
} from "@elizaos/os-bridges";
import type { ReminderItemRecord, ReminderListRecord, ReminderSubtaskRecord } from "@repo/launcher-records";
import type { Faked } from "./phone.ts";
import { type Route, readJsonBody } from "./routes.ts";

/** Fake agent notification row returned by `GET /api/notifications`. */
export interface FakeNotification {
  id: string;
  title: string;
  body: string;
  category: string;
  read: boolean;
  createdAt: number;
}

/** Mutable Reminders scene backing fake `/api/alpha/reminders/*` routes and `ElizaReminders` native plugin. */
export interface RemindersScene {
  version: number;
  updatedAtMs: number;
  lists: ReminderListRecord[];
  items: ReminderItemRecord[];
  deleted: Map<string, ReminderItemRecord>;
  notifications: FakeNotification[];
  scheduled: Map<string, AndroidReminderRecord>;
  pendingTap: { token: string; reminderId: string; occurrenceId: string } | null;
  notificationsEnabled: boolean;
  mirrorDatedItems?: boolean;
  nextId: number;
  failStatus: number | undefined;
  loseNextItemReply?: boolean;
}

/** Fresh Reminders scene seeded with the default `"Reminders"` list. */
export function remindersScene(): RemindersScene {
  return {
    version: 0,
    updatedAtMs: 0,
    lists: [{ id: "default", name: "Reminders", color: "accent", icon: "list", isDefault: true, order: 0, createdAtMs: 0, updatedAtMs: 0 }],
    items: [],
    deleted: new Map(),
    notifications: [],
    scheduled: new Map(),
    pendingTap: null,
    notificationsEnabled: true,
    nextId: 1,
    failStatus: undefined,
  };
}

const snapshotOf = (scene: RemindersScene) => ({
  version: scene.version,
  updatedAtMs: scene.updatedAtMs,
  lists: scene.lists,
  items: scene.items,
});

const civil = (at: Date) => `${at.getFullYear()}-${String(at.getMonth() + 1).padStart(2, "0")}-${String(at.getDate()).padStart(2, "0")}`;
const parts = (date: string) => date.split("-").map(Number) as [number, number, number];
const dueAt = (date: string, minute: number | null) => {
  const [year, month, day] = parts(date);
  return new Date(year, month - 1, day, 0, minute ?? 9 * 60).getTime();
};
const monthLength = (year: number, month: number) => new Date(year, month, 0).getDate();

const monthsOn = (year: number, month: number, day: number, span: number) => {
  const next = month + span > 12 ? { year: year + 1, month: month + span - 12 } : { year, month: month + span };
  return civil(new Date(next.year, next.month - 1, Math.min(day, monthLength(next.year, next.month))));
};

/** The date after `date` on which a reminder repeating `recurrence` is next due, as the agent's store steps it. */
function nextDate(date: string, recurrence: ReminderItemRecord["recurrence"]): string {
  const [year, month, day] = parts(date);
  const weekday = new Date(year, month - 1, day).getDay();
  switch (recurrence) {
    case "daily": return civil(new Date(year, month - 1, day + 1));
    case "weekdays": return civil(new Date(year, month - 1, day + (weekday === 5 ? 3 : weekday === 6 ? 2 : 1)));
    case "weekends": return civil(new Date(year, month - 1, day + (weekday === 6 ? 1 : weekday === 0 ? 6 : 6 - weekday)));
    case "weekly": return civil(new Date(year, month - 1, day + 7));
    case "biweekly": return civil(new Date(year, month - 1, day + 14));
    case "monthly": return monthsOn(year, month, day, 1);
    case "quarterly": return monthsOn(year, month, day, 3);
    case "halfyearly": return monthsOn(year, month, day, 6);
    case "yearly": return civil(new Date(year + 1, month - 1, Math.min(day, monthLength(year + 1, month))));
    case "none": return date;
  }
}

/** The agent's completion of `item` at `ts`: one landed occurrence, and a repeat moved to its first date whose alert is still to come. */
function completedByAgent(item: ReminderItemRecord, ts: number): ReminderItemRecord {
  const elapsedAt = ts + (item.alertMinutes ?? 0) * 60_000;
  const elapsedDay = civil(new Date(elapsedAt));
  let skippedDates = 0;
  let next = item.recurrence === "none" || item.dueDate === null ? null : nextDate(item.dueDate, item.recurrence);
  while (next !== null && (next < elapsedDay || (next === elapsedDay && dueAt(next, item.dueMinute) <= elapsedAt))) {
    next = nextDate(next, item.recurrence);
    skippedDates += 1;
  }
  const landed = item.dueDate === null ? {} : { history: [...(item.history ?? []),
    { revision: item.revision, dueAtMs: dueAt(item.dueDate, item.dueMinute), completedAtMs: ts, ...(next !== null && skippedDates > 0 ? { skippedDates } : {}) }].slice(-32) };
  const common = { ...item, ...landed, snoozedUntilMs: null, revision: item.revision + 1, updatedAtMs: ts };
  return next === null
    ? { ...common, completed: true, completedAtMs: ts }
    : { ...common, dueDate: next, subtasks: item.subtasks.map((row) => ({ ...row, done: false })), completed: false, completedAtMs: null, notifiedAtMs: null };
}

/** Fake agent routes serving `/api/alpha/reminders/*` and `/api/notifications*` over `scene`; Workflows serves `/api/scheduled-tasks`. */
export function remindersRoutes(scene: RemindersScene, now: () => number): Route[] {
  let completion: { before: ReminderItemRecord; after: ReminderItemRecord; version: number } | undefined;
  const errOf = () =>
    scene.failStatus === undefined ? undefined : Response.json({ error: "reminders_unavailable" }, { status: scene.failStatus });
  const commitItem = (index: number, updated: ReminderItemRecord, ts: number) => {
    scene.items[index] = updated;
    scene.version += 1;
    scene.updatedAtMs = ts;
    if (scene.loseNextItemReply) {
      scene.loseNextItemReply = false;
      return Response.json({ error: "reply_lost" }, { status: 503 });
    }
    return Response.json({ item: updated, snapshot: snapshotOf(scene) });
  };

  return [
    (request, url) => {
      if (url.pathname === "/api/alpha/reminders" && request.method === "GET") {
        return errOf() ?? Response.json(snapshotOf(scene));
      }
      if (url.pathname === "/api/notifications" && request.method === "GET") {
        return Response.json({ notifications: scene.notifications });
      }
      const readHit = /^\/api\/notifications\/([^/]+)\/read$/.exec(url.pathname);
      if (readHit !== null && request.method === "POST") {
        const id = decodeURIComponent(readHit[1] ?? "");
        const row = scene.notifications.find((n) => n.id === id);
        if (row === undefined) return Response.json({ error: "notification_not_found" }, { status: 404 });
        row.read = true;
        return Response.json({ notification: row });
      }
      return undefined;
    },
    (request, url) => {
      if (url.pathname === "/api/alpha/reminders/lists" && request.method === "POST") {
        const err = errOf();
        if (err !== undefined) return err;
        return readJsonBody(request).then((body) => {
          const ts = now();
          const list: ReminderListRecord = {
            id: typeof body.id === "string" && body.id !== "" ? body.id : `list-${scene.nextId++}`,
            name: typeof body.name === "string" ? body.name : "List",
            color: (typeof body.color === "string" ? body.color : "accent") as ReminderListRecord["color"],
            icon: (typeof body.icon === "string" ? body.icon : "list") as ReminderListRecord["icon"],
            isDefault: false,
            order: scene.lists.length,
            createdAtMs: ts,
            updatedAtMs: ts,
          };
          scene.lists = [...scene.lists, list];
          scene.version += 1;
          scene.updatedAtMs = ts;
          return Response.json({ list, snapshot: snapshotOf(scene) }, { status: 201 });
        });
      }
      const hit = /^\/api\/alpha\/reminders\/lists\/([^/]+)$/.exec(url.pathname);
      if (hit === null) return undefined;
      const err = errOf();
      if (err !== undefined) return err;
      const id = decodeURIComponent(hit[1] ?? "");
      const index = scene.lists.findIndex((entry) => entry.id === id);
      if (index < 0) return Response.json({ error: "reminder_list_not_found" }, { status: 404 });
      const existing = scene.lists[index];
      if (existing === undefined) return Response.json({ error: "reminder_list_not_found" }, { status: 404 });
      if (request.method === "PATCH") {
        return readJsonBody(request).then((body) => {
          const ts = now();
          const updated: ReminderListRecord = { ...existing, ...(body as Partial<ReminderListRecord>), id: existing.id, isDefault: existing.isDefault, updatedAtMs: ts };
          scene.lists[index] = updated;
          scene.version += 1;
          scene.updatedAtMs = ts;
          return Response.json({ list: updated, snapshot: snapshotOf(scene) });
        });
      }
      if (request.method === "DELETE") {
        if (existing.isDefault) return Response.json({ error: "reminder_list_not_found" }, { status: 404 });
        const mode = url.searchParams.get("mode") === "cascade" ? "cascade" : "reassign";
        scene.lists = scene.lists.filter((entry) => entry.id !== id).map((entry, idx) => ({ ...entry, order: idx }));
        scene.items = mode === "cascade"
          ? scene.items.filter((item) => item.listId !== id)
          : scene.items.map((item) => (item.listId === id ? { ...item, listId: "default", revision: item.revision + 1, updatedAtMs: now() } : item));
        scene.version += 1;
        scene.updatedAtMs = now();
        return Response.json({ list: existing, snapshot: snapshotOf(scene) });
      }
      return undefined;
    },
    (request, url) => {
      if (url.pathname === "/api/alpha/reminders/items" && request.method === "POST") {
        const err = errOf();
        if (err !== undefined) return err;
        return readJsonBody(request).then((body) => {
          const ts = now();
          const item: ReminderItemRecord = {
            id: typeof body.id === "string" && body.id !== "" ? body.id : `rem-${scene.nextId++}`,
            listId: typeof body.listId === "string" && scene.lists.some((l) => l.id === body.listId) ? body.listId : "default",
            title: typeof body.title === "string" ? body.title : "Reminder",
            notes: typeof body.notes === "string" ? body.notes : "",
            dueDate: typeof body.dueDate === "string" ? body.dueDate : null,
            dueMinute: typeof body.dueMinute === "number" ? body.dueMinute : null,
            alertMinutes: typeof body.alertMinutes === "number" ? body.alertMinutes : null,
            recurrence: (typeof body.recurrence === "string" ? body.recurrence : "none") as ReminderItemRecord["recurrence"],
            priority: (typeof body.priority === "string" ? body.priority : "none") as ReminderItemRecord["priority"],
            flagged: typeof body.flagged === "boolean" ? body.flagged : false,
            subtasks: Array.isArray(body.subtasks) ? (body.subtasks as ReminderSubtaskRecord[]) : [],
            completed: false,
            completedAtMs: null,
            snoozedUntilMs: null,
            notifiedAtMs: null,
            agentTaskId: typeof body.agentTaskId === "string" ? body.agentTaskId : null,
            revision: 1,
            createdAtMs: ts,
            updatedAtMs: ts,
          };
          const saved = scene.mirrorDatedItems && item.dueDate !== null ? { ...item, agentTaskId: `task-${item.id}`, revision: item.revision + 1 } : item;
          scene.items = [...scene.items.filter((entry) => entry.id !== saved.id), saved];
          scene.version += 1;
          scene.updatedAtMs = ts;
          return Response.json({ item: saved, snapshot: snapshotOf(scene) }, { status: 201 });
        });
      }
      const hit = /^\/api\/alpha\/reminders\/items\/([^/]+)(?:\/(complete|reopen|snooze|restore))?$/.exec(url.pathname);
      if (hit === null) return undefined;
      const err = errOf();
      if (err !== undefined) return err;
      const id = decodeURIComponent(hit[1] ?? "");
      const sub = hit[2];
      if (request.method === "POST" && sub === "restore") {
        return readJsonBody(request).then((body) => {
          const ts = now();
          const supplied = typeof body.item === "object" && body.item !== null ? (body.item as ReminderItemRecord) : undefined;
          const index = scene.items.findIndex((entry) => entry.id === id);
          const current = scene.items[index];
          if (current !== undefined) {
            const held = completion;
            if (held === undefined || held.after !== current || scene.version !== held.version || supplied?.id !== id
              || supplied.revision !== held.before.revision || ts < current.updatedAtMs || ts - current.updatedAtMs >= 5000) {
              return Response.json({ error: "reminder_completion_changed" }, { status: 409 });
            }
            completion = undefined;
            return commitItem(index, { ...held.before, revision: current.revision + 1, agentTaskId: current.agentTaskId, updatedAtMs: ts }, ts);
          }
          const deleted = scene.deleted.get(id);
          if (body.completionOnly !== undefined) return Response.json({ error: "reminder_completion_changed" }, { status: 409 });
          const prior = deleted !== undefined && supplied !== undefined && supplied.revision !== deleted.revision ? undefined : deleted ?? supplied;
          if (prior === undefined) return Response.json({ error: "reminder_not_found" }, { status: 404 });
          scene.deleted.delete(id);
          const restored: ReminderItemRecord = { ...prior, id, revision: prior.revision + 1, updatedAtMs: ts };
          scene.items = [...scene.items, restored];
          scene.version += 1;
          scene.updatedAtMs = ts;
          return Response.json({ item: restored, snapshot: snapshotOf(scene) });
        });
      }
      const index = scene.items.findIndex((entry) => entry.id === id);
      if (index < 0) return Response.json({ error: "reminder_not_found" }, { status: 404 });
      const existing = scene.items[index];
      if (existing === undefined) return Response.json({ error: "reminder_not_found" }, { status: 404 });
      if (request.method === "DELETE" && sub === undefined) {
        scene.deleted.set(id, existing);
        scene.items = scene.items.filter((entry) => entry.id !== id);
        scene.version += 1;
        scene.updatedAtMs = now();
        return Response.json({ item: existing, snapshot: snapshotOf(scene) });
      }
      if (request.method === "PATCH" && sub === undefined) {
        return readJsonBody(request).then((body) => {
          if (body.expectedRevision !== undefined && body.expectedRevision !== existing.revision) {
            return Response.json({ error: "reminder_revision_changed" }, { status: 409 });
          }
          const ts = now();
          const reschedule = body.rescheduleCompleted === true;
          if (reschedule && !existing.completed) return Response.json({ error: "reminder_revision_changed" }, { status: 409 });
          const reopened = reschedule ? { completed: false, completedAtMs: null, agentTaskId: null } : {};
          return commitItem(index, { ...existing, ...(body as Partial<ReminderItemRecord>), ...reopened, id: existing.id, revision: existing.revision + 1, updatedAtMs: ts }, ts);
        });
      }
      if (request.method === "POST" && sub === "complete") {
        const ts = now();
        if (existing.completed) return Response.json({ item: existing, nextItem: null, snapshot: snapshotOf(scene) });
        const updated = completedByAgent(existing, ts);
        const saved: ReminderItemRecord = { ...updated, subtasks: [...updated.subtasks] };
        scene.items[index] = saved;
        scene.version += 1;
        scene.updatedAtMs = ts;
        completion = { before: existing, after: saved, version: scene.version };
        return Response.json({ item: saved, nextItem: saved.completed ? null : saved, snapshot: snapshotOf(scene) });
      }
      if (request.method === "POST" && sub === "reopen") {
        return readJsonBody(request).then((body) => {
          const ts = now();
          if (body.expectedRevision !== undefined) {
            if (body.expectedRevision !== existing.revision || !existing.completed || existing.recurrence !== "none"
              || typeof body.dueDate !== "string" || typeof body.dueMinute !== "number") {
              return Response.json({ error: "reminder_revision_changed" }, { status: 409 });
            }
            return commitItem(index, { ...existing, completed: false, completedAtMs: null, dueDate: body.dueDate, dueMinute: body.dueMinute,
              alertMinutes: null, snoozedUntilMs: null, notifiedAtMs: null, revision: existing.revision + 1, updatedAtMs: ts }, ts);
          }
          return commitItem(index, { ...existing, completed: false, completedAtMs: null, revision: existing.revision + 1, updatedAtMs: ts }, ts);
        });
      }
      if (request.method === "POST" && sub === "snooze") {
        return readJsonBody(request).then((body) => {
          if (body.expectedRevision !== undefined && (body.expectedRevision !== existing.revision || existing.completed || existing.dueDate === null || existing.alertMinutes === null)) {
            return Response.json({ error: "reminder_revision_changed" }, { status: 409 });
          }
          const ts = now();
          const until = typeof body.untilMs === "number"
            ? body.untilMs
            : typeof body.snoozedUntilMs === "number"
              ? body.snoozedUntilMs
              : ts + (typeof body.minutes === "number" ? body.minutes : 10) * 60_000;
          return commitItem(index, { ...existing, snoozedUntilMs: until, notifiedAtMs: null, revision: existing.revision + 1, updatedAtMs: ts }, ts);
        });
      }
      return undefined;
    },
  ];
}

/** Fake `ElizaReminders` Capacitor plugin bound to `scene`. */
export function elizaReminders(scene: RemindersScene, now: () => number): Faked {
  return () => ({
    scheduleReminder: (raw: unknown) => {
      const input = raw as AndroidReminderScheduleInput;
      const ts = now();
      const occurrenceId = `${input.id}:${input.at}`;
      const record: AndroidReminderRecord = {
        id: input.id,
        title: input.title,
        body: input.body ?? "",
        occurrenceId,
        target: { sourceId: "reminders-store", sourceRevision: "1", reminderId: input.id, occurrenceId, revision: "1" },
        createdAt: ts,
        at: input.at,
        dueAt: input.dueAt ?? input.at,
        alertMinutes: input.alertMinutes ?? null,
        status: scene.notificationsEnabled ? "scheduled" : "permission-denied",
        mode: scene.notificationsEnabled ? "inexact" : "none",
        history: [],
      };
      scene.scheduled.set(input.id, record);
      return Promise.resolve({
        id: input.id,
        status: record.status,
        mode: record.mode,
        at: input.at,
        dueAt: record.dueAt,
        occurrenceId,
        target: record.target,
      });
    },
    cancelReminder: (raw: unknown) => {
      const input = raw as AndroidReminderCancelInput;
      const existed = scene.scheduled.delete(input.id);
      return Promise.resolve({ id: input.id, cancelled: existed });
    },
    listReminders: () => Promise.resolve({
      reminders: [...scene.scheduled.values()],
      notificationsEnabled: scene.notificationsEnabled,
    }),
    operateReminder: (raw: unknown) => {
      const { operation } = raw as AndroidReminderBoundOperation;
      if (operation.type !== "reminder_snooze") return Promise.resolve({ status: "unknown" });
      const { target } = operation;
      const previous = scene.scheduled.get(target.reminderId);
      if (previous === undefined || previous.undated || JSON.stringify(previous.target) !== JSON.stringify(target)) {
        return Promise.resolve({ status: "unknown" });
      }
      const at = now() + 600_000;
      const revision = String(Number(target.revision) + 1);
      scene.scheduled.set(previous.id, { ...previous, at, target: { ...target, revision }, status: "scheduled" });
      return Promise.resolve({
        status: "succeeded",
        result: { version: 1, kind: "reminder_snooze", sourceId: target.sourceId, reminderId: target.reminderId, occurrenceId: target.occurrenceId, revision, status: "scheduled", at, dueAt: previous.dueAt },
      });
    },
    pendingReminderTap: () => Promise.resolve(scene.pendingTap === null ? { pending: false } : { pending: true, ...scene.pendingTap }),
    consumeReminderTap: (raw: unknown) => {
      const token = (raw as { token?: string }).token;
      if (scene.pendingTap?.token === token) scene.pendingTap = null;
      return Promise.resolve();
    },
    removeAllListeners: () => Promise.resolve(),
  });
}
