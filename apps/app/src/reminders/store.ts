// spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists"
import type { ReminderItemRecord, ReminderListRecord, ReminderPriority, ReminderRecurrence, RemindersSnapshot } from "@repo/launcher-records";
import { type Clock, type ItemEntry, inSmartView, isOverdue, type Priority, type SmartView, smartCount, type SortKey } from "../../gen/app__reminders.ts";
import type { Repeat } from "../../gen/app__reminders__recurrence.ts";
import type { Shelf } from "../runtime/store.ts";
import { civilDayFromString, civilDayNumber, dueInstantMs, dueSortInstantMs, nextFutureOccurrence } from "./recurrence.ts";

function withReminderCompletion(item: ReminderItemRecord, completedAtMs: number, skippedDates = 0): ReminderItemRecord {
  const dueAtMs = dueInstantMs(item.dueDate, item.dueMinute);
  if (dueAtMs === null) return item;
  const record = { revision: item.revision, dueAtMs, completedAtMs, ...(skippedDates > 0 ? { skippedDates } : {}) };
  return { ...item, history: [...(item.history ?? []), record].slice(-32) };
}

/** Land one actual occurrence and advance a repeat to its next future alert. @throws {never} */
export function completeReminderOccurrence(item: ReminderItemRecord, now: number): ReminderItemRecord | undefined {
  if (item.completed) return undefined;
  const recurring = item.recurrence !== "none" && item.dueDate !== null;
  const next = recurring && item.dueDate !== null ? nextFutureOccurrence(item.dueDate, item.recurrence, item.dueMinute, item.alertMinutes, now) : undefined;
  if (recurring && next === undefined) return undefined;
  const updated = {
    ...withReminderCompletion(item, now, next?.skippedDates),
    snoozedUntilMs: null, revision: item.revision + 1, updatedAtMs: now,
  };
  if (next === undefined) return { ...updated, completed: true, completedAtMs: now };
  return { ...updated, dueDate: next.dueDate, subtasks: item.subtasks.map((row) => ({ ...row, done: false })), completedAtMs: null, notifiedAtMs: null };
}

/** Filter parameters applied to a reminder list view. */
export interface ReminderFilterState {
  readonly showCompleted: boolean;
  readonly flaggedOnly: boolean;
  readonly priority: ReminderPriority;
}

/** Chronological section bucket for the Scheduled smart view. */
export type ScheduledBucket = "Overdue" | "Today" | "Tomorrow" | "Upcoming";

/** Default Reminders list constant. */
export const DEFAULT_LIST_ID = "default";

/** Create the canonical default Reminders list record. @throws {never} */
export function createDefaultList(nowMs = 0): ReminderListRecord {
  return {
    id: DEFAULT_LIST_ID,
    name: "Reminders",
    color: "blue",
    icon: "list",
    isDefault: true,
    order: 0,
    createdAtMs: nowMs,
    updatedAtMs: nowMs,
  };
}

/** Create an initial empty snapshot containing only the default Reminders list. @throws {never} */
export function defaultSnapshot(nowMs = 0): RemindersSnapshot {
  return { version: 0, updatedAtMs: nowMs, lists: [createDefaultList(nowMs)], items: [] };
}

/** Convert wire priority to spec priority. @throws {never} */
export function priorityToSpec(priority: ReminderPriority): Priority {
  switch (priority) {
    case "low": return "LowPriority";
    case "medium": return "MediumPriority";
    case "high": return "HighPriority";
    default: return "NoPriority";
  }
}

/** Convert spec priority to wire priority. @throws {never} */
export function specToPriority(priority: Priority): ReminderPriority {
  switch (priority) {
    case "LowPriority": return "low";
    case "MediumPriority": return "medium";
    case "HighPriority": return "high";
    default: return "none";
  }
}

/** Convert wire recurrence to spec repeat. @throws {never} */
export function recurrenceToSpec(recurrence: ReminderRecurrence): Repeat {
  switch (recurrence) {
    case "daily": return "Daily";
    case "weekdays": return "Weekdays";
    case "weekly": return "Weekly";
    case "monthly": return "Monthly";
    case "yearly": return "Yearly";
    default: return "NoRepeat";
  }
}

const priorityRank: Readonly<Record<ReminderPriority, number>> = {
  high: 3,
  medium: 2,
  low: 1,
  none: 0,
};

/** The phone's clock at `nowMs`, as the smart lists read it: the civil day, the minute of that day and the instant. @throws {never} */
export function clockAt(nowMs: number): Clock {
  const at = new Date(nowMs);
  return { day: civilDayNumber(nowMs), minute: at.getHours() * 60 + at.getMinutes(), at: nowMs };
}

/** `item` as Reminders holds it, numbered `id` in the list numbered `listId`. @throws {never} */
export function itemEntryOf(item: ReminderItemRecord, { id, listId, nowMs }: { readonly id: number; readonly listId: number; readonly nowMs: number }): ItemEntry {
  const hasDue = item.dueDate !== null;
  const hasDueTime = hasDue && item.dueMinute !== null && item.dueMinute >= 0 && item.dueMinute < 1440;
  return {
    id,
    listId,
    hasDue,
    dueDay: hasDue ? (civilDayFromString(item.dueDate) ?? civilDayNumber(nowMs)) : 0,
    hasDueTime,
    dueMinute: hasDueTime ? (item.dueMinute ?? 0) : 0,
    repeat: hasDue ? recurrenceToSpec(item.recurrence) : "NoRepeat",
    priority: priorityToSpec(item.priority),
    flagged: item.flagged,
    completed: item.completed,
    snoozedUntil: item.snoozedUntilMs ?? 0,
    revision: Math.max(1, item.revision),
  };
}

const shownEntryOf = (item: ReminderItemRecord, nowMs: number): ItemEntry => itemEntryOf(item, { id: 0, listId: 1, nowMs });

/** Determine whether a reminder item is overdue at `nowMs`. @throws {never} */
export function isItemOverdue(item: ReminderItemRecord, nowMs: number): boolean {
  return isOverdue(shownEntryOf(item, nowMs), clockAt(nowMs));
}

/** Determine the Scheduled smart view bucket for an active dated reminder. */
export function scheduledBucketOf(item: ReminderItemRecord, nowMs: number): ScheduledBucket {
  if (isItemOverdue(item, nowMs)) return "Overdue";
  const today = civilDayNumber(nowMs);
  const dueDay = civilDayFromString(item.dueDate) ?? today;
  if (dueDay <= today) return "Today";
  if (dueDay === today + 1) return "Tomorrow";
  return "Upcoming";
}

/** Compute live counts for all six built-in smart lists. */
export function computeSmartCounts(items: readonly ReminderItemRecord[], hiddenIds: ReadonlySet<string>, nowMs: number): Readonly<Record<SmartView, number>> {
  const shown = items.filter((item) => !hiddenIds.has(item.id)).map((item) => shownEntryOf(item, nowMs));
  const clock = clockAt(nowMs);
  const count = (view: SmartView) => smartCount(shown, view, clock);
  return {
    TodayView: count("TodayView"),
    ScheduledView: count("ScheduledView"),
    AllView: count("AllView"),
    FlaggedView: count("FlaggedView"),
    OverdueView: count("OverdueView"),
    CompletedView: count("CompletedView"),
  };
}

/** Sort reminder items according to `sortKey`. */
export function sortReminders(items: readonly ReminderItemRecord[], sortKey: SortKey): ReminderItemRecord[] {
  const copy = [...items];
  copy.sort((a, b) => {
    if (a.completed !== b.completed) return a.completed ? 1 : -1;
    switch (sortKey) {
      case "SortDue": {
        const aDue = dueSortInstantMs(a.dueDate, a.dueMinute) ?? Number.MAX_SAFE_INTEGER;
        const bDue = dueSortInstantMs(b.dueDate, b.dueMinute) ?? Number.MAX_SAFE_INTEGER;
        if (aDue !== bDue) return aDue - bDue;
        return priorityRank[b.priority] - priorityRank[a.priority] || a.createdAtMs - b.createdAtMs;
      }
      case "SortPriority":
        return priorityRank[b.priority] - priorityRank[a.priority] || a.title.localeCompare(b.title);
      case "SortTitle":
        return a.title.localeCompare(b.title);
      case "SortCreated":
        return b.createdAtMs - a.createdAtMs;
    }
  });
  return copy;
}

/** Search across reminder title, notes, and subtask titles (case-insensitive substring match). */
export function searchReminders(items: readonly ReminderItemRecord[], query: string, hiddenIds: ReadonlySet<string>): ReminderItemRecord[] {
  const needle = query.trim().toLowerCase();
  if (!needle) return [];
  return items.filter((item) => {
    if (hiddenIds.has(item.id)) return false;
    if (item.title.toLowerCase().includes(needle)) return true;
    if (item.notes.toLowerCase().includes(needle)) return true;
    return item.subtasks.some((sub) => sub.title.toLowerCase().includes(needle));
  });
}

/** Select and sort items for a smart view or custom list with filters applied. */
export function selectViewItems(
  items: readonly ReminderItemRecord[],
  view: { readonly kind: "smart"; readonly view: SmartView } | { readonly kind: "list"; readonly listId: string },
  filter: ReminderFilterState,
  sortKey: SortKey,
  hiddenIds: ReadonlySet<string>,
  nowMs: number,
): ReminderItemRecord[] {
  const clock = clockAt(nowMs);
  const matching = items.filter((item) => {
    if (hiddenIds.has(item.id)) return false;
    if (view.kind === "smart") {
      const shownCompleted = view.view === "AllView" && item.completed && filter.showCompleted;
      if (!shownCompleted && !inSmartView(shownEntryOf(item, nowMs), view.view, clock)) return false;
    } else {
      if (item.listId !== view.listId) return false;
      if (item.completed && !filter.showCompleted) return false;
    }
    if (filter.flaggedOnly && !item.flagged) return false;
    if (filter.priority !== "none" && item.priority !== filter.priority) return false;
    return true;
  });
  return sortReminders(matching, sortKey);
}

/** External store state observed synchronously by React screens via `useSyncExternalStore`. */
export interface RemindersStoreView {
  readonly snapshot: RemindersSnapshot;
  readonly hiddenIds: ReadonlySet<string>;
  readonly syncError: string | null;
  readonly listSpecIds: ReadonlyMap<string, number>;
  readonly itemSpecIds: ReadonlyMap<string, number>;
}

/** Create an empty store view for a fresh Reminders runtime scope. @throws {never} */
export function emptyStoreView(): RemindersStoreView {
  return {
    snapshot: { version: 0, updatedAtMs: 0, lists: [createDefaultList(0)], items: [] },
    hiddenIds: new Set(),
    syncError: null,
    listSpecIds: new Map([[DEFAULT_LIST_ID, 1]]),
    itemSpecIds: new Map(),
  };
}

/** Assign stable positive spec IDs for every list and item in a snapshot. @throws {never} */
export function assignSpecIds(
  lists: readonly ReminderListRecord[],
  items: readonly ReminderItemRecord[],
  prevLists: ReadonlyMap<string, number>,
  prevItems: ReadonlyMap<string, number>,
  minNextListId = 2,
  minNextItemId = 1,
): { readonly listSpecIds: Map<string, number>; readonly itemSpecIds: Map<string, number>; readonly nextListId: number; readonly nextItemId: number } {
  const listSpecIds = new Map<string, number>([[DEFAULT_LIST_ID, 1]]);
  let nextList = Math.max(2, minNextListId);
  for (const existing of prevLists.values()) if (existing >= nextList) nextList = existing + 1;
  for (const list of lists) {
    if (list.isDefault || list.id === DEFAULT_LIST_ID) {
      listSpecIds.set(list.id, 1);
    } else {
      const prior = prevLists.get(list.id);
      if (prior !== undefined && prior > 1) listSpecIds.set(list.id, prior);
      else listSpecIds.set(list.id, nextList++);
    }
  }
  const itemSpecIds = new Map<string, number>();
  let nextItem = Math.max(1, minNextItemId);
  for (const existing of prevItems.values()) if (existing >= nextItem) nextItem = existing + 1;
  for (const item of items) {
    const prior = prevItems.get(item.id);
    if (prior !== undefined && prior >= 1) itemSpecIds.set(item.id, prior);
    else itemSpecIds.set(item.id, nextItem++);
  }
  return { listSpecIds, itemSpecIds, nextListId: nextList, nextItemId: nextItem };
}

/** Count active (non-completed, non-hidden) items belonging to `listId`. @throws {never} */
export function listActiveCount(snapshot: RemindersSnapshot, hiddenIds: ReadonlySet<string>, listId: string): number {
  let count = 0;
  for (const item of snapshot.items) {
    if (!item.completed && !hiddenIds.has(item.id) && item.listId === listId) count += 1;
  }
  return count;
}

/** Group scheduled items into Overdue, Today, Tomorrow, and Upcoming sections. @throws {never} */
export function groupScheduledItems(
  items: readonly ReminderItemRecord[],
  nowMs: number,
): readonly { readonly key: ScheduledBucket; readonly label: string; readonly items: ReminderItemRecord[] }[] {
  const order: readonly ScheduledBucket[] = ["Overdue", "Today", "Tomorrow", "Upcoming"];
  const map = new Map<ScheduledBucket, ReminderItemRecord[]>(order.map((bucket) => [bucket, []]));
  for (const item of items) {
    const bucket = map.get(scheduledBucketOf(item, nowMs));
    if (bucket !== undefined) bucket.push(item);
  }
  const groups: { readonly key: ScheduledBucket; readonly label: string; readonly items: ReminderItemRecord[] }[] = [];
  for (const key of order) {
    const entries = map.get(key) ?? [];
    if (entries.length > 0) groups.push({ key, label: key, items: entries });
  }
  return groups;
}

/** Ensure the default Reminders list is always present in any snapshot. @throws {never} */
export function normalizeSnapshot(snapshot: RemindersSnapshot): RemindersSnapshot {
  const hasDefault = snapshot.lists.some((list) => list.isDefault || list.id === DEFAULT_LIST_ID);
  const lists = hasDefault ? [...snapshot.lists] : [createDefaultList(snapshot.updatedAtMs), ...snapshot.lists];
  lists.sort((a, b) => (a.isDefault === b.isDefault ? a.order - b.order : a.isDefault ? -1 : 1));
  const validListIds = new Set(lists.map((list) => list.id));
  const defaultId = lists.find((list) => list.isDefault)?.id ?? DEFAULT_LIST_ID;
  const items = snapshot.items.map((item) => (validListIds.has(item.listId) ? item : { ...item, listId: defaultId }));
  return { ...snapshot, lists, items };
}

/** Scoped reactive API for Reminders data, backed by `runtime/shelf.vibe`. */
export interface RemindersStoreApi {
  /** @throws {never} */
  readonly snapshot: () => RemindersStoreView;
  /** @throws {never} */
  readonly subscribe: (listener: () => void) => () => void;
  /** @throws {never} */
  readonly reset: () => void;
  /** @throws {never} */
  readonly replace: (snapshot: RemindersSnapshot, syncError?: string | null, minNextListId?: number, minNextItemId?: number) => RemindersStoreView;
  /** @throws {never} */
  readonly replaceWithIds: (snapshot: RemindersSnapshot, listSpecIds: ReadonlyMap<string, number>, itemSpecIds: ReadonlyMap<string, number>, syncError?: string | null) => RemindersStoreView;
  /** @throws {never} */
  readonly setHidden: (hiddenIds: ReadonlySet<string>) => void;
  /** @throws {never} */
  readonly setSyncError: (syncError: string | null) => void;
  /** @throws {never} */
  readonly findItem: (id: string) => ReminderItemRecord | undefined;
  /** @throws {never} */
  readonly findItemBySpecId: (specId: number) => ReminderItemRecord | undefined;
  /** @throws {never} */
  readonly findList: (id: string) => ReminderListRecord | undefined;
  /** @throws {never} */
  readonly findListBySpecId: (specId: number) => ReminderListRecord | undefined;
  /** @throws {never} */
  readonly keepNumbers: (items: readonly (readonly [string, number])[], lists: readonly (readonly [string, number])[]) => void;
  /** @throws {never} */
  readonly numberItem: (id: string, specId: number) => void;
  /** @throws {never} */
  readonly numberList: (id: string, specId: number) => void;
  /** @throws {never} */
  readonly specIdForItem: (id: string) => number;
  /** @throws {never} */
  readonly specIdForList: (id: string) => number;
}

/** Wrap a scoped `Shelf<RemindersStoreView>` with typed Reminders lookup and update helpers. @throws {never} */
export function createRemindersStore(shelf: Shelf<RemindersStoreView>): RemindersStoreApi {
  return {
    snapshot: shelf.snapshot,
    subscribe: shelf.subscribe,
    reset(): void {
      shelf.reset();
    },
    replace(snapshot: RemindersSnapshot, syncError: string | null = null, minNextListId = 2, minNextItemId = 1): RemindersStoreView {
      const normalized = normalizeSnapshot(snapshot);
      const { listSpecIds, itemSpecIds, hiddenIds } = shelf.snapshot();
      const ids = assignSpecIds(normalized.lists, normalized.items, listSpecIds, itemSpecIds, minNextListId, minNextItemId);
      const next: RemindersStoreView = {
        snapshot: normalized,
        hiddenIds,
        syncError,
        listSpecIds: ids.listSpecIds,
        itemSpecIds: ids.itemSpecIds,
      };
      shelf.set(next);
      return next;
    },
    replaceWithIds(
      snapshot: RemindersSnapshot,
      listSpecIds: ReadonlyMap<string, number>,
      itemSpecIds: ReadonlyMap<string, number>,
      syncError: string | null = null,
    ): RemindersStoreView {
      const normalized = normalizeSnapshot(snapshot);
      const { hiddenIds } = shelf.snapshot();
      const next: RemindersStoreView = {
        snapshot: normalized,
        hiddenIds,
        syncError,
        listSpecIds: new Map(listSpecIds),
        itemSpecIds: new Map(itemSpecIds),
      };
      shelf.set(next);
      return next;
    },
    setHidden(hiddenIds: ReadonlySet<string>): void {
      shelf.set({ ...shelf.snapshot(), hiddenIds: new Set(hiddenIds) });
    },
    setSyncError(syncError: string | null): void {
      shelf.set({ ...shelf.snapshot(), syncError });
    },
    findItem(id: string): ReminderItemRecord | undefined {
      return shelf.snapshot().snapshot.items.find((item) => item.id === id);
    },
    findItemBySpecId(specId: number): ReminderItemRecord | undefined {
      const view = shelf.snapshot();
      for (const [id, num] of view.itemSpecIds) {
        if (num === specId) return view.snapshot.items.find((item) => item.id === id);
      }
      return undefined;
    },
    findList(id: string): ReminderListRecord | undefined {
      return shelf.snapshot().snapshot.lists.find((list) => list.id === id);
    },
    findListBySpecId(specId: number): ReminderListRecord | undefined {
      const view = shelf.snapshot();
      for (const [id, num] of view.listSpecIds) {
        if (num === specId) return view.snapshot.lists.find((list) => list.id === id);
      }
      return undefined;
    },
    keepNumbers(items: readonly (readonly [string, number])[], lists: readonly (readonly [string, number])[]): void {
      shelf.set({ ...shelf.snapshot(), itemSpecIds: new Map(items), listSpecIds: new Map([[DEFAULT_LIST_ID, 1], ...lists]) });
    },
    numberItem(id: string, specId: number): void {
      const view = shelf.snapshot();
      shelf.set({ ...view, itemSpecIds: new Map([...view.itemSpecIds, [id, specId]]) });
    },
    numberList(id: string, specId: number): void {
      const view = shelf.snapshot();
      shelf.set({ ...view, listSpecIds: new Map([...view.listSpecIds, [id, specId]]) });
    },
    specIdForItem(id: string): number {
      return shelf.snapshot().itemSpecIds.get(id) ?? 0;
    },
    specIdForList(id: string): number {
      return shelf.snapshot().listSpecIds.get(id) ?? 1;
    },
  };
}

