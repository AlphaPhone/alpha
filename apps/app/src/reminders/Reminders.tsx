// spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists"; spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"
import type { ReminderItemRecord, ReminderListColor, ReminderListIcon, ReminderListRecord, RemindersSnapshot } from "@repo/launcher-records";
import {
  AppHeader,
  Button,
  Chip,
  ConfirmDialog,
  EmptyState,
  Input,
  ListGroup,
  ListRow,
  Menu,
  MenuContent,
  MenuItem,
  MenuTrigger,
  SearchField,
  StatusDot,
  cn,
  dockClearance,
  focusRing,
} from "@repo/ui";
import {
  Bell,
  Calendar,
  CalendarDays,
  Check,
  ChevronLeft,
  CircleCheck,
  Clock,
  Ellipsis,
  Flag,
  Inbox,
  ListChecks,
  Plus,
  Repeat,
  Search,
  SlidersHorizontal,
  Trash2,
} from "lucide-react";
import { Effect } from "effect";
import { memo, type ReactElement, type RefCallback, use, useCallback, useDeferredValue, useMemo, useRef, useState } from "react";
import { canOpenItem, canSelectCustomList, type DeleteMode, offersDeleteItem, offersToggleComplete, type Priority, type Reminders as RemindersState, selectCustomList, type SmartView, type SortKey } from "../../gen/app__reminders.ts";
import { Machine as RemindersMachine } from "../../gen/app__reminders.effect.vibe";
import { useMachine as useRemindersMachine } from "../../gen/app__reminders.react.ts";
import { useMachine as useEditorMachine } from "../../gen/app__reminders__editor.react.ts";
import { bindScreenControlVisit, bindScreenFill, claimScreenPress, isScreenTargetProtected, screenControlVisit, screenFullyVisible } from "../assistant/screen-dom.ts";
import { suiteScreenDestination, suiteScreenRowAt } from "../assistant/suite-web-screen.ts";
import type { Alpha, Resident, Shown } from "../runtime/ui.tsx";
import { useStore, useTimed } from "../runtime/ui.tsx";
import { AppBack, launcherFirstHeader, launcherInnerHeader, launcherTop } from "../shell/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { beginEditReminder, beginNewReminder } from "./editor.vibe";
import { DeleteListDialog, ListEditorDialog, type ListEditorReturn } from "./ListEditorDialog.tsx";
import { advanceDueDate, civilDayFromString, civilDayNumber, formatRelativeDue, quickDatePresets } from "./recurrence.ts";
import { ReminderEditorPage, reminderDraftLayer, savedReminderEditorMark } from "./ReminderEditorPage.tsx";
import {
  clearCompletedReminders,
  createReminderItem,
  createReminderList,
  deleteReminderItem,
  deleteReminderList,
  type ReminderBulkReview,
  type RemindersMachines,
  saveReminderDraft,
  saveReviewedReminderList,
  snoozeReminderItem,
  toggleReminderComplete,
  toggleReminderFlag,
  updateReminderList,
} from "./reminders.vibe";
import { RemindersNowShelf, RemindersShelf } from "./shelf.vibe";
import {
  computeSmartCounts,
  DEFAULT_LIST_ID,
  groupScheduledItems,
  isItemOverdue,
  listActiveCount,
  searchReminders,
  selectViewItems,
  sortReminders,
  specToPriority,
} from "./store.ts";
import { ListIcon, listColorBadgeClass, PriorityMark, REPEAT_LABELS } from "./visuals.tsx";

const SMART_META: readonly {
  readonly view: SmartView;
  readonly label: string;
}[] = [
  { view: "OverdueView", label: "Overdue" },
  { view: "TodayView", label: "Today" },
  { view: "ScheduledView", label: "Scheduled" },
  { view: "AllView", label: "All" },
  { view: "CompletedView", label: "Completed" },
];

const SORT_KEYS: readonly SortKey[] = ["SortDue", "SortPriority", "SortTitle", "SortCreated"];

const SORT_LABELS: Readonly<Record<SortKey, string>> = {
  SortDue: "Due date",
  SortPriority: "Priority",
  SortTitle: "Title",
  SortCreated: "Created",
};

const PRIORITY_FILTERS: readonly { readonly value: Priority; readonly label: string }[] = [
  { value: "NoPriority", label: "All priorities" },
  { value: "HighPriority", label: "High priority" },
  { value: "MediumPriority", label: "Medium priority" },
  { value: "LowPriority", label: "Low priority" },
];

function SmartGlyph({ view }: { readonly view: SmartView }) {
  switch (view) {
    case "TodayView":
      return <CalendarDays aria-hidden className="size-4.5" />;
    case "ScheduledView":
      return <Calendar aria-hidden className="size-4.5" />;
    case "AllView":
      return <Inbox aria-hidden className="size-4.5" />;
    case "OverdueView":
      return <Bell aria-hidden className="size-4.5" />;
    case "CompletedView":
      return <CircleCheck aria-hidden className="size-4.5" />;
  }
}

function smartTitle(view: SmartView): string {
  return SMART_META.find((entry) => entry.view === view)?.label ?? "Reminders";
}

type OpenReminderRow = (item: ReminderItemRecord, current?: () => boolean) => Promise<boolean>;

interface SavedReminderListVisit {
  readonly mark: string;
  readonly standalone: boolean;
  readonly source: { readonly kind: "list"; readonly quickAdd: "blank" | "absent" }
    | { readonly kind: "overview"; readonly draft: SearchDraft }
    | { readonly kind: "search"; readonly draft: SearchDraft };
  readonly current: (item: ReminderItemRecord, index: number, group: string, opened: boolean) => boolean;
}

type ReminderRowPosition = { readonly index: number; readonly group: string; readonly visit: SavedReminderListVisit };

const remindersLists = "reminders-lists";
const remindersItems = "reminders-items";
const remindersSearch = "reminders-search";
const savedReminderEditor = `[data-alpha-suite-layer='${reminderDraftLayer}'][data-alpha-saved-reminder]`;
const openingReminderRows = new WeakMap<HTMLButtonElement, () => Promise<boolean>>();

function captureReminderRow(button: HTMLButtonElement, item: ReminderItemRecord, { index, group, visit }: ReminderRowPosition, open: OpenReminderRow) {
  const { source } = visit;
  const layer = source.kind === "search" ? remindersSearch : source.kind === "overview" ? remindersLists : remindersItems;
  const row = button.closest("[data-alpha-suite-row]");
  const list = row?.closest<HTMLElement>(`[data-alpha-suite-layer='${layer}']`);
  const app = list?.closest("[data-alpha-view='Reminders']");
  const rows = source.kind === "overview" ? row?.closest("[data-reminders-overview-items]") : list;
  if (!row || !list || !app || !rows) return undefined;
  const quickAdd = list.querySelector<HTMLElement>("[data-alpha-reminders-quick-add]");
  const quickTitle = quickAdd?.querySelector<HTMLInputElement>('input[aria-label="Quick add reminder"]');
  const sourceReady = () => {
    if (source.kind === "search") return drawnReminderSearch(list, source.draft) !== undefined;
    if (source.kind === "overview" && !drawnReminderSearch(list, source.draft)?.panel.contains(rows)) return false;
    if (source.kind === "list" && source.quickAdd === "absent") return quickAdd === null;
    return quickAdd?.dataset.alphaRemindersQuickAdd === "ready" && quickTitle?.value === "" && list.contains(quickAdd);
  };
  const current = () => list.dataset.alphaRemindersRowVisit === visit.mark && row.contains(button) && !button.disabled
    && sourceReady() && visit.current(item, index, group, false)
    && suiteScreenRowAt(rows, row, index) && screenFullyVisible(button) && !isScreenTargetProtected(button);
  if (!current()) return undefined;
  let accepted = false;
  return {
    async open() {
      accepted = await open(item, current);
      return accepted;
    },
    arrived(editor = app.querySelector(savedReminderEditor)) {
      if (!accepted || list.isConnected || !editor?.matches(savedReminderEditor) || !app.contains(editor)
        || editor.getAttribute("data-alpha-saved-reminder") !== savedReminderEditorMark(item.id, item.revision)
        || !visit.current(item, index, group, true)) return false;
      const title = editor.querySelector<HTMLInputElement>('input[aria-label="Title"]');
      const notes = editor.querySelector<HTMLTextAreaElement>('textarea[aria-label="Notes"]');
      return title?.value === item.title && notes?.value === item.notes && screenFullyVisible(title) && screenFullyVisible(notes);
    },
  };
}

type ReminderRowHandlers = {
  readonly onToggleComplete: (id: string) => void;
  readonly onSnooze: (id: string, preset: "15m" | "1h" | "tomorrow") => void;
  readonly onToggleFlag: (id: string) => void;
  readonly onDelete: (id: string) => Promise<void>;
  readonly onEdit: OpenReminderRow;
};

type ReminderListItemProps = ReminderRowHandlers & {
  readonly listNames: ReadonlyMap<string, string>;
  readonly nowMs: number;
  readonly canCompleteItem: (item: ReminderItemRecord) => boolean;
  readonly canModifyItem: (item: ReminderItemRecord) => boolean;
  readonly canDeleteItem: (item: ReminderItemRecord) => boolean;
};

/** One reminder: drawn again only when it, its list's name, the time or what may be done with it change. */
const ReminderRow = memo(function ReminderRow({
  item,
  listName,
  showListBadge,
  nowMs,
  canComplete,
  canModify,
  canDelete,
  onToggleComplete,
  onSnooze,
  onToggleFlag,
  onDelete,
  onEdit,
  screen,
}: ReminderRowHandlers & {
  readonly item: ReminderItemRecord;
  readonly listName: string;
  readonly showListBadge: boolean;
  readonly nowMs: number;
  readonly canComplete: boolean;
  readonly canModify: boolean;
  readonly canDelete: boolean;
  readonly screen?: ReminderRowPosition;
}) {
  const overdue = isItemOverdue(item, nowMs);
  const dueText = formatRelativeDue(item.dueDate, item.dueMinute, nowMs, overdue);
  const snoozed = item.snoozedUntilMs !== null && item.snoozedUntilMs > nowMs;
  const action = screen !== undefined && screen.index < 999_999_999 ? screen : undefined;
  const mark = action?.visit.mark;
  const group = action?.group;
  const index = action?.index;
  const ownerVisit = useMemo(() => ({ item, mark, group, index }), [item, mark, group, index]);
  const bind: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || !action) return undefined;
    if (!action.visit.standalone) return bindScreenControlVisit(button, ownerVisit);
    return suiteScreenDestination(button, () => {
      const capture = captureReminderRow(button, item, action, onEdit);
      if (!capture) return undefined;
      openingReminderRows.set(button, () => capture.open());
      return (anchor) => capture.arrived(anchor);
    }, JSON.stringify([action.visit.mark, action.group, action.index, item.id, item.revision]), "local-draft");
  };

  return (
    <div className="flex items-start gap-2 px-2 py-2" data-alpha-suite-row={screen === undefined ? undefined : ""}>
      <button
        type="button"
        data-screen-withheld=""
        disabled={!canComplete}
        aria-label={item.completed ? `Reopen ${item.title}` : `Complete ${item.title}`}
        aria-pressed={item.completed}
        onClick={() => onToggleComplete(item.id)}
        className={cn(focusRing, "group inline-flex size-11 shrink-0 items-center justify-center rounded-full disabled:cursor-not-allowed disabled:opacity-50")}
      >
        <span
          className={cn(
            "flex size-6 items-center justify-center rounded-full border-2 transition-colors",
            item.completed
              ? "border-primary bg-primary text-primary-foreground"
              : overdue
                ? "border-destructive text-transparent group-hover:border-primary"
                : "border-muted-foreground text-transparent group-hover:border-primary",
          )}
        >
          <Check aria-hidden className="size-3.5" />
        </span>
      </button>

      <button
        type="button"
        ref={action === undefined ? undefined : bind}
        data-screen-label={action === undefined ? undefined : `Open reminder in position ${action.index + 1}`}
        data-alpha-suite-control={action === undefined ? undefined : reminderDraftLayer}
        data-screen-press-receipt={action === undefined ? undefined : ""}
        data-screen-fully-visible={action === undefined ? undefined : ""}
        onClick={({ currentTarget: button }) => {
          const thinOpen = openingReminderRows.get(button);
          if (thinOpen !== undefined) {
            openingReminderRows.delete(button);
            void thinOpen();
            return;
          }
          if (action && claimScreenPress(button, async () => {
            const capture = captureReminderRow(button, item, action, onEdit);
            if (!capture || !await capture.open()) return false;
            return () => capture.arrived();
          })) return;
          void onEdit(item);
        }}
        className={cn(focusRing, "flex min-h-11 min-w-0 flex-1 flex-col justify-center gap-1 rounded-md py-1 text-left")}
      >
        <span data-screen-withheld="" className="flex items-baseline gap-1.5">
          <PriorityMark priority={item.priority} />
          <span className={cn("truncate text-base font-medium", item.completed ? "text-muted-foreground line-through" : "text-foreground")}>
            {item.title}
          </span>
        </span>

        {item.notes ? (
          <span data-screen-withheld="" className="line-clamp-1 text-sm text-muted-foreground">{item.notes}</span>
        ) : null}

        <span data-screen-withheld="" className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-muted-foreground">
          {dueText ? (
            <span className={cn("inline-flex items-center gap-1 font-medium", overdue && "text-destructive")}>
              <CalendarDays aria-hidden className="size-3" />
              {dueText}
            </span>
          ) : null}
          {item.recurrence !== "none" ? (
            <span className="inline-flex items-center gap-1">
              <Repeat aria-hidden className="size-3" />
              {REPEAT_LABELS[item.recurrence]}
            </span>
          ) : null}
          {snoozed ? (
            <span className="inline-flex items-center gap-1 text-warn">
              <Clock aria-hidden className="size-3" />
              Snoozed
            </span>
          ) : null}
          {item.flagged ? (
            <span className="inline-flex items-center gap-1 font-medium text-warn">
              <Flag aria-hidden className="size-3" />
              Flagged
            </span>
          ) : null}
          {showListBadge ? (
            <span className="rounded-full bg-secondary px-2 py-0.5 text-secondary-foreground">{listName}</span>
          ) : null}
        </span>
      </button>

      <Menu>
        <MenuTrigger asChild>
          <Button
            type="button"
            variant="ghost"
            size="icon"
            data-screen-withheld=""
            aria-label={`More actions for ${item.title}`}
            onClick={(event) => event.stopPropagation()}
            className="size-11 shrink-0 text-muted-foreground"
          >
            <Ellipsis aria-hidden className="size-4.5" />
          </Button>
        </MenuTrigger>
        <MenuContent align="end" onClick={(event) => event.stopPropagation()}>
          <MenuItem disabled={!canModify || item.completed} onSelect={() => onSnooze(item.id, "15m")}>Snooze 15m</MenuItem>
          <MenuItem disabled={!canModify || item.completed} onSelect={() => onSnooze(item.id, "1h")}>Snooze 1h</MenuItem>
          <MenuItem disabled={!canModify || item.completed} onSelect={() => onSnooze(item.id, "tomorrow")}>Snooze until Tomorrow</MenuItem>
          <MenuItem disabled={!canModify} onSelect={() => onToggleFlag(item.id)}>{item.flagged ? "Unflag" : "Flag"}</MenuItem>
          <MenuItem destructive disabled={!canDelete} onSelect={() => { void onDelete(item.id); }}>Delete</MenuItem>
        </MenuContent>
      </Menu>
    </div>
  );
});

type QuickDraft = { readonly title: string; readonly preset: "default" | "today" | "tomorrow"; readonly revision: number; readonly edit: number };
type QuickAddContent = (blank: boolean) => ReactElement;
type QuickAdd = (children: QuickAddContent) => ReactElement;

function QuickAddBar({
  nowMs,
  defaultDate,
  canCreate,
  layer,
  hasTodayList,
  visit,
  onAdd,
  children,
}: {
  readonly nowMs: number;
  readonly defaultDate: string | null;
  readonly canCreate: boolean;
  readonly layer: ListEditorReturn["layer"];
  readonly hasTodayList: boolean;
  readonly visit?: Pick<ListEditorReturn, "marker" | "current"> & { readonly version: string };
  readonly onAdd: (title: string, dueDate: string | null) => Promise<boolean>;
  readonly children: QuickAddContent;
}) {
  const [draft, setDraft] = useState<QuickDraft>({ title: "", preset: "default", revision: 0, edit: 0 });
  const [submitting, setSubmitting] = useState(false);
  const submittingRef = useRef(false);
  const resolvedDue = draft.preset === "default" ? defaultDate : quickDatePresets(nowMs)[draft.preset];
  const active = canCreate && !submitting ? visit : undefined;
  const marker = active?.marker;
  const version = active?.version;
  const titleVisit = useMemo(() => ({ marker, version, edit: draft.edit }), [marker, version, draft.edit]);
  const dayVisit = useMemo(() => ({ draft, titleVisit }), [draft, titleVisit]);
  const change = (edit: Partial<Pick<QuickDraft, "title" | "preset">>) =>
    setDraft((previous) => ({ ...previous, ...edit, revision: previous.revision + 1, edit: previous.revision + 1 }));
  const bindDay: RefCallback<HTMLButtonElement> = (button) =>
    button ? bindScreenControlVisit(button, active ? dayVisit : false) : undefined;
  const bindTitle = (input: HTMLInputElement | null) => {
    if (input === null) return;
    const unbind = bindScreenControlVisit(input, active ? titleVisit : false);
    if (!active) return unbind;
    const unfill = bindScreenFill(input, (title) => {
      const list = input.closest<HTMLElement>(`[data-alpha-suite-layer='${layer}']`);
      if (list === null) return undefined;
      const rendered = (expected: QuickDraft) => list.isConnected && list.contains(input)
        && list.dataset.alphaSuiteReady === marker && active.current() && !submittingRef.current && screenControlVisit(input) === titleVisit
        && input.value === expected.title && input.dataset.alphaDraftRevision === String(expected.revision);
      const next = { ...draft, title, revision: draft.revision + 1 };
      return rendered(draft) ? {
        apply: () => setDraft(next),
        confirmed: () => rendered(next),
      } : undefined;
    });
    return () => { unfill(); unbind(); };
  };

  async function submit() {
    const trimmed = draft.title.trim();
    if (submittingRef.current || !canCreate || trimmed === "") return;
    submittingRef.current = true;
    setSubmitting(true);
    try {
      if (await onAdd(trimmed, resolvedDue)) {
        change({ title: "", preset: "default" });
      }
    } finally {
      submittingRef.current = false;
      setSubmitting(false);
    }
  }

  const blank = draft.title === "" && draft.preset === "default" && !submitting;
  const content = useMemo(() => children(blank), [children, blank]);
  return <>
    <div data-alpha-reminders-quick-add={blank ? "ready" : "draft"}
      data-alpha-suite-ready={active?.version}
      className="flex flex-col gap-2 rounded-tile border border-border bg-card p-3">
      <div className="flex items-center gap-2">
        <Input
          ref={bindTitle}
          aria-label="Quick add reminder"
          data-alpha-suite-control={active ? "" : undefined}
          data-alpha-draft-revision={draft.revision}
          data-screen-value-withheld=""
          disabled={!canCreate}
          value={draft.title}
          placeholder="New reminder…"
          onChange={(event) => change({ title: event.target.value })}
          onKeyDown={(event) => { if (event.key === "Enter") void submit(); }}
        />
        <Button type="button" size="sm" className="min-h-11" data-screen-observe-only="" disabled={!canCreate || submitting || draft.title.trim() === ""} onClick={() => { void submit(); }}>
          Add
        </Button>
      </div>
      <div className="flex flex-wrap items-center gap-1.5">
        <Chip ref={bindDay} data-screen-label={hasTodayList ? "Quick add today" : undefined} data-alpha-suite-control={active ? "" : undefined} disabled={!canCreate}
          pressed={draft.preset === "today"} onPressedChange={(on) => change({ preset: on ? "today" : "default" })}>Today</Chip>
        <Chip ref={bindDay} data-alpha-suite-control={active ? "" : undefined} disabled={!canCreate}
          pressed={draft.preset === "tomorrow"} onPressedChange={(on) => change({ preset: on ? "tomorrow" : "default" })}>Tomorrow</Chip>
      </div>
    </div>
    {content}
  </>;
}

interface ReminderItemsGroup {
  readonly key: string;
  readonly heading?: string;
  readonly withholdHeading?: boolean;
  readonly items: readonly ReminderItemRecord[];
  readonly start: number;
}

function detailGroups(items: readonly ReminderItemRecord[], view: RemindersState["view"], lists: readonly ReminderListRecord[], nowMs: number): readonly ReminderItemsGroup[] {
  let groups: readonly Omit<ReminderItemsGroup, "start">[] = [{ key: "list", items }];
  if (view.tag === "Smart" && view.view === "ScheduledView") {
    groups = groupScheduledItems(items, nowMs).map(({ key, label, items }) => ({ key, heading: label, items }));
  } else if (view.tag === "Smart" && view.view === "AllView") {
    groups = lists.map((list) => ({ key: list.id, heading: list.name, withholdHeading: !list.isDefault,
      items: items.filter((item) => item.listId === list.id) }));
  }
  let start = 0;
  return groups.filter((group) => group.items.length > 0).map((group) => {
    const positioned = { ...group, start };
    start += group.items.length;
    return positioned;
  });
}

function ReminderItemsCard({
  group,
  showListBadge,
  rowVisit,
  ...shared
}: ReminderListItemProps & {
  readonly group: ReminderItemsGroup;
  readonly showListBadge: boolean;
  readonly rowVisit?: SavedReminderListVisit;
}) {
  const { key, heading, withholdHeading, items, start } = group;
  return (
    <ListGroup heading={heading} withholdHeading={withholdHeading} data-reminders-overview-items={rowVisit?.source.kind === "overview" ? "" : undefined}>
      {items.map((item, index) => (
        <ReminderRow
          key={item.id}
          item={item}
          listName={shared.listNames.get(item.listId) ?? "Reminders"}
          showListBadge={showListBadge}
          nowMs={shared.nowMs}
          canComplete={shared.canCompleteItem(item)}
          canModify={shared.canModifyItem(item)}
          canDelete={shared.canDeleteItem(item)}
          onToggleComplete={shared.onToggleComplete}
          onSnooze={shared.onSnooze}
          onToggleFlag={shared.onToggleFlag}
          onDelete={shared.onDelete}
          onEdit={shared.onEdit}
          screen={rowVisit === undefined ? undefined : { index: start + index, group: key, visit: rowVisit }}
        />
      ))}
    </ListGroup>
  );
}

function RemindersOverview({
  counts,
  lists,
  activeGroup,
  rowVisit,
  snapshot,
  hiddenIds,
  quickAdd,
  canCreateList,
  canRenameList,
  canDeleteList,
  thinSmartList,
  thinCustomList,
  onOpenSmart,
  onOpenCustomList,
  onNewList,
  onRenameList,
  onDeleteList,
  ...shared
}: ReminderListItemProps & {
  readonly counts: Readonly<Record<SmartView, number>>;
  readonly lists: readonly ReminderListRecord[];
  readonly activeGroup: ReminderItemsGroup;
  readonly rowVisit?: SavedReminderListVisit;
  readonly snapshot: RemindersSnapshot;
  readonly hiddenIds: ReadonlySet<string>;
  readonly quickAdd: QuickAdd;
  readonly canCreateList: boolean;
  readonly canRenameList: (list: ReminderListRecord) => boolean;
  readonly canDeleteList: (list: ReminderListRecord) => boolean;
  readonly thinSmartList: (view: SmartView) => { readonly "data-alpha-suite-control": "reminders-items"; readonly "data-alpha-suite-ready": string } | undefined;
  readonly thinCustomList?: ReturnType<typeof overviewListBindings>;
  readonly onOpenSmart: (view: SmartView) => void;
  readonly onOpenCustomList: (list: ReminderListRecord) => void;
  readonly onNewList: () => void;
  readonly onRenameList: (list: ReminderListRecord) => void;
  readonly onDeleteList: (list: ReminderListRecord) => void;
}) {
  const visibleSmart = SMART_META.filter((tile) => counts[tile.view] > 0);
  const hasCustomLists = lists.some((list) => !list.isDefault);
  return (
    <div data-reminders-overview="" className="flex flex-col gap-3.5">
      {visibleSmart.length > 0 ? (
        <section aria-label="Smart lists" className="flex flex-wrap items-center gap-2">
          {visibleSmart.map((tile) => {
            const count = counts[tile.view];
            const overdue = tile.view === "OverdueView";
            return (
              <button
                key={tile.view}
                type="button"
                data-screen-label={tile.label}
                {...thinSmartList(tile.view)}
                onClick={() => onOpenSmart(tile.view)}
                className={cn(
                  focusRing,
                  "inline-flex min-h-10 items-center gap-2 rounded-full bg-secondary px-3.5 py-1.5 text-sm font-medium transition-colors duration-fast ease-standard active:bg-accent",
                  overdue ? "text-destructive" : "text-foreground",
                )}
              >
                <span>{tile.label}</span>
                <span className={cn("text-xs font-semibold tabular-nums", overdue ? "text-destructive" : "text-muted-foreground")}>{count}</span>
              </button>
            );
          })}
        </section>
      ) : null}

      {quickAdd((blank) => activeGroup.items.length > 0 ? (
        <ReminderItemsCard
          group={activeGroup}
          showListBadge={hasCustomLists}
          rowVisit={blank ? rowVisit : undefined}
          {...shared}
        />
      ) : (
        <EmptyState
          icon={<ListChecks aria-hidden />}
          title={counts.CompletedView > 0 ? "All clear" : "No reminders"}
        />
      ))}

      {hasCustomLists ? (
        <>
          <div className="flex items-center justify-between pt-1">
            <h2 className="text-sm font-semibold tracking-caps text-muted-foreground uppercase">Lists</h2>
            <Button type="button" variant="ghost" size="sm" className="min-h-11" data-alpha-suite-control="reminders-list-draft" disabled={!canCreateList} onClick={onNewList}>
              <Plus aria-hidden className="size-4.5" />
              New list
            </Button>
          </div>

          <ListGroup aria-label="Lists" data-alpha-reminders-lists={thinCustomList ? "" : undefined}>
            {lists.map((list, index) => {
              const count = listActiveCount(snapshot, hiddenIds, list.id);
              const open = thinCustomList?.(list, index);
              return (
                <div key={list.id} data-alpha-reminders-list={list.id} data-alpha-suite-row={thinCustomList ? "" : undefined} className="flex items-center">
                  <div className="min-w-0 flex-1">
                    <ListRow
                      title={list.name}
                      data-screen-label={open ? `Open list in position ${index + 1}` : list.name}
                      data-screen-value-withheld={open ? "" : undefined}
                      {...open}
                      leading={(
                        <span className={cn("flex size-8 items-center justify-center rounded-full", listColorBadgeClass(list.color))}>
                          <ListIcon icon={list.icon} />
                        </span>
                      )}
                      trailing={<span data-screen-value="" className="text-sm font-medium tabular-nums text-muted-foreground">{count}</span>}
                      onClick={() => onOpenCustomList(list)}
                    />
                  </div>
                  {!list.isDefault ? (
                    <div className="pr-2">
                      <Menu>
                        <MenuTrigger asChild>
                          <Button type="button" variant="ghost" size="icon" aria-label={`Manage ${list.name}`}>
                            <Ellipsis className="size-4.5" />
                          </Button>
                        </MenuTrigger>
                        <MenuContent>
                          <MenuItem disabled={!canRenameList(list)} onSelect={() => onRenameList(list)}>Rename list</MenuItem>
                          <MenuItem destructive disabled={!canDeleteList(list)} onSelect={() => onDeleteList(list)}>Delete list</MenuItem>
                        </MenuContent>
                      </Menu>
                    </div>
                  ) : null}
                </div>
              );
            })}
          </ListGroup>
        </>
      ) : (
        <div className="flex justify-end">
          <Button type="button" variant="ghost" size="sm" className="min-h-11 text-muted-foreground" data-alpha-suite-control="reminders-list-draft" disabled={!canCreateList} onClick={onNewList}>
            <Plus aria-hidden className="size-4.5" />
            New list
          </Button>
        </div>
      )}
    </div>
  );
}

function RemindersDetail({
  viewTag,
  smartView,
  activeList,
  groups,
  completedCount,
  quickAdd,
  canClearCompleted,
  canRenameActive,
  canDeleteActive,
  onClearCompleted,
  onRenameList,
  onDeleteList,
  rowVisit,
  ...shared
}: ReminderListItemProps & {
  readonly viewTag: "Smart" | "CustomList";
  readonly smartView: SmartView | null;
  readonly activeList: ReminderListRecord | undefined;
  readonly groups: readonly ReminderItemsGroup[];
  readonly completedCount: number;
  readonly quickAdd: QuickAdd;
  readonly canClearCompleted: boolean;
  readonly canRenameActive: boolean;
  readonly canDeleteActive: boolean;
  readonly onClearCompleted: () => void;
  readonly onRenameList: (list: ReminderListRecord) => void;
  readonly onDeleteList: (list: ReminderListRecord) => void;
  readonly rowVisit?: SavedReminderListVisit;
}) {
  const isCompletedView = viewTag === "Smart" && smartView === "CompletedView";
  const cards = (visit: SavedReminderListVisit | undefined) => groups.length === 0 ? (
    <EmptyState
      icon={smartView ? <SmartGlyph view={smartView} /> : <ListChecks aria-hidden />}
      title={isCompletedView ? "No completed" : "All clear"}
    />
  ) : (
    <>{groups.map((group) => (
      <ReminderItemsCard
        key={group.key}
        group={group}
        showListBadge={viewTag === "Smart" && smartView !== "AllView"}
        rowVisit={visit}
        {...shared}
      />
    ))}</>
  );
  return (
    <>
      {isCompletedView && completedCount > 0 ? (
        <div className="flex justify-end">
          <Button type="button" variant="secondary" size="sm" className="min-h-11" disabled={!canClearCompleted} onClick={onClearCompleted}>
            <Trash2 aria-hidden className="size-4.5" />
            Clear completed
          </Button>
        </div>
      ) : null}

      {isCompletedView ? cards(rowVisit) : quickAdd((blank) => cards(blank ? rowVisit : undefined))}

      {viewTag === "CustomList" && activeList && !activeList.isDefault ? (
        <div className="flex justify-end pt-1">
          <Menu>
            <MenuTrigger asChild>
              <Button type="button" variant="ghost" size="sm" className="min-h-11">
                <Ellipsis aria-hidden className="size-4.5" />
                List options
              </Button>
            </MenuTrigger>
            <MenuContent>
              <MenuItem disabled={!canRenameActive} onSelect={() => onRenameList(activeList)}>Rename list</MenuItem>
              <MenuItem destructive disabled={!canDeleteActive} onSelect={() => onDeleteList(activeList)}>Delete list</MenuItem>
            </MenuContent>
          </Menu>
        </div>
      ) : null}
    </>
  );
}

const sortFilterLayer = "reminders-sort-filter";
const sortFilterTitle = "Sort and filter";
const listMark = ({ owner, view, sort, filter }: Pick<RemindersState, "owner" | "view" | "sort" | "filter">) => JSON.stringify([owner, view, sort, filter]);
type ThinSortFilter = {
  readonly mark: string;
  readonly trigger: RefCallback<HTMLButtonElement>;
  readonly sort: (key: SortKey) => RefCallback<HTMLDivElement> | undefined;
  readonly completed: RefCallback<HTMLDivElement>;
  readonly priority: (key: Priority) => RefCallback<HTMLDivElement> | undefined;
};

function sortFilterOffer(mark: string, choices: {
  readonly sort: (key: SortKey) => string | undefined;
  readonly completed: string;
  readonly priority: (key: Priority) => string | undefined;
}): ThinSortFilter {
  const isMenu = (node: Element | null) => node?.getAttribute("data-alpha-suite-layer") === sortFilterLayer
    && node.getAttribute("data-alpha-suite-ready") === mark;
  const bind = (destination: "menu" | "list", expected: string): RefCallback<HTMLElement> => (element) => {
    if (!element) return undefined;
    return suiteScreenDestination(element, () => {
      const app = element.closest("[data-alpha-surface='app'][data-alpha-view='Reminders']");
      const listInFront = () => app?.querySelector<HTMLElement>("[data-alpha-suite-layer='reminders-items']");
      const list = listInFront();
      if (!list || list.dataset.alphaSuiteReady !== mark
        || (destination === "menu" ? !list.contains(element) : !isMenu(element.closest("[role='menu']")))) return undefined;
      return (anchor) => listInFront() === list && (destination === "menu"
        ? list.dataset.alphaSuiteReady === mark && isMenu(anchor)
        : anchor === list && list.dataset.alphaSuiteReady === expected);
    }, JSON.stringify([destination, mark, expected]));
  };
  const choice = (expected: string | undefined) => expected === undefined ? undefined : bind("list", expected);
  return {
    mark,
    trigger: bind("menu", mark),
    sort: (key) => choice(choices.sort(key)),
    completed: bind("list", choices.completed),
    priority: (key) => choice(choices.priority(key)),
  };
}

function SortFilterMenu({
  sort,
  showCompleted,
  priorityFilter,
  canClearCompleted,
  thinSortFilter,
  onSelectSort,
  onToggleCompleted,
  onSelectPriority,
  onClearCompleted,
}: {
  readonly sort: SortKey;
  readonly showCompleted: boolean;
  readonly priorityFilter: Priority;
  readonly canClearCompleted: boolean;
  readonly thinSortFilter?: ThinSortFilter;
  readonly onSelectSort: (key: SortKey) => void;
  readonly onToggleCompleted: () => void;
  readonly onSelectPriority: (priority: Priority) => void;
  readonly onClearCompleted: () => void;
}) {
  const choiceProps = (selected: boolean, ref: RefCallback<HTMLDivElement> | undefined) => ({
    ref,
    role: "menuitemradio" as const,
    "aria-checked": selected,
    "data-alpha-suite-control": ref !== undefined ? "reminders-items" : selected && thinSortFilter !== undefined ? "" : undefined,
    "data-screen-observe-only": selected ? "" : undefined,
  });
  return (
    <Menu>
      <MenuTrigger asChild>
        <Button ref={thinSortFilter?.trigger} type="button" variant="ghost" size="icon" aria-label={sortFilterTitle}
          data-alpha-suite-control={thinSortFilter === undefined ? undefined : sortFilterLayer}>
          <SlidersHorizontal />
        </Button>
      </MenuTrigger>
      <MenuContent aria-label={sortFilterTitle} data-alpha-suite-layer={thinSortFilter === undefined ? undefined : sortFilterLayer} data-alpha-suite-ready={thinSortFilter?.mark}>
        {SORT_KEYS.map((key) => {
          const selected = sort === key;
          return (
            <MenuItem key={key} {...choiceProps(selected, thinSortFilter?.sort(key))} onSelect={() => onSelectSort(key)}>
              <span className="flex-1">Sort by {SORT_LABELS[key]}</span>
              {selected ? <Check aria-hidden className="size-4 text-primary" /> : null}
            </MenuItem>
          );
        })}
        <MenuItem ref={thinSortFilter?.completed} data-alpha-suite-control={thinSortFilter === undefined ? undefined : "reminders-items"} onSelect={onToggleCompleted}>
          <span className="flex-1">{showCompleted ? "Hide completed" : "Show completed"}</span>
        </MenuItem>
        {PRIORITY_FILTERS.map(({ value, label }) => {
          const selected = priorityFilter === value;
          return (
            <MenuItem key={value} {...choiceProps(selected, thinSortFilter?.priority(value))} onSelect={() => onSelectPriority(value)}>
              <span className="flex-1">{label}</span>
              {selected ? <Check aria-hidden className="size-4 text-primary" /> : null}
            </MenuItem>
          );
        })}
        {canClearCompleted ? (
          <MenuItem destructive onSelect={onClearCompleted}>
            <Trash2 aria-hidden className="size-4.5" />
            Clear completed
          </MenuItem>
        ) : null}
      </MenuContent>
    </Menu>
  );
}

function RemindersHeader({
  alpha,
  drilledIn,
  searching,
  activeTitle,
  withholdTitle,
  canLeave,
  thinBack,
  canCreateItem,
  canClearCompleted,
  thinSortFilter,
  sort,
  showCompleted,
  priorityFilter,
  onLeave,
  onSelectSort,
  onToggleCompleted,
  onSelectPriority,
  onClearCompleted,
  onNewReminder,
}: {
  readonly alpha: Alpha;
  readonly drilledIn: boolean;
  readonly searching: boolean;
  readonly activeTitle: string;
  readonly withholdTitle: boolean;
  readonly canLeave: boolean;
  readonly thinBack?: string;
  readonly canCreateItem: boolean;
  readonly canClearCompleted: boolean;
  readonly thinSortFilter?: ThinSortFilter;
  readonly sort: SortKey;
  readonly showCompleted: boolean;
  readonly priorityFilter: Priority;
  readonly onLeave: () => void;
  readonly onSelectSort: (key: SortKey) => void;
  readonly onToggleCompleted: () => void;
  readonly onSelectPriority: (priority: Priority) => void;
  readonly onClearCompleted: () => void;
  readonly onNewReminder: () => void;
}) {
  const newReminder = (
    <Button type="button" variant="ghost" size="icon" aria-label="New reminder" data-alpha-suite-control={canCreateItem ? reminderDraftLayer : undefined} disabled={!canCreateItem} onClick={onNewReminder}>
      <Plus />
    </Button>
  );
  if (drilledIn && !searching) {
    return (
      <AppHeader
        detail
        title={activeTitle}
        withholdTitle={withholdTitle}
        className={cn("shrink-0", launcherInnerHeader)}
        leading={(
          <Button
            type="button"
            variant="ghost"
            size="icon"
            aria-label="Back"
            data-alpha-suite-control={thinBack === undefined ? undefined : "reminders-lists"}
            data-alpha-suite-ready={thinBack}
            className="rounded-lg"
            disabled={!canLeave}
            onClick={onLeave}
          >
            <ChevronLeft />
          </Button>
        )}
      >
        <SortFilterMenu
          sort={sort}
          showCompleted={showCompleted}
          priorityFilter={priorityFilter}
          canClearCompleted={canClearCompleted}
          thinSortFilter={thinSortFilter}
          onSelectSort={onSelectSort}
          onToggleCompleted={onToggleCompleted}
          onSelectPriority={onSelectPriority}
          onClearCompleted={onClearCompleted}
        />
        {newReminder}
      </AppHeader>
    );
  }
  return (
    <AppHeader
      title="Reminders"
      className={cn("shrink-0", launcherFirstHeader)}
      leading={<AppBack alpha={alpha} firstPage />}
    >
      {newReminder}
    </AppHeader>
  );
}

function RemindersModals({
  snapshot,
  hiddenIds,
  completedCount,
  listDialog,
  canSubmitList,
  listEditorReturn,
  deletingList,
  confirmClear,
  onCloseListDialog,
  onSubmitList,
  onCloseDeleteList,
  onDeleteList,
  onConfirmClear,
  onCancelClear,
}: {
  readonly snapshot: RemindersSnapshot;
  readonly hiddenIds: ReadonlySet<string>;
  readonly completedCount: number;
  readonly listDialog: { readonly open: boolean; readonly editing: ReminderListRecord | null };
  readonly canSubmitList: boolean;
  readonly listEditorReturn?: ListEditorReturn;
  readonly deletingList: ReminderListRecord | null;
  readonly confirmClear: boolean;
  readonly onCloseListDialog: () => void;
  readonly onSubmitList: (name: string, color: ReminderListColor, icon: ReminderListIcon) => Promise<boolean>;
  readonly onCloseDeleteList: () => void;
  readonly onDeleteList: (listId: string, mode: DeleteMode) => void;
  readonly onConfirmClear: () => void;
  readonly onCancelClear: () => void;
}) {
  return (
    <>
      {listDialog.open ? (
        <ListEditorDialog key={listDialog.editing?.id ?? "new"} open initial={listDialog.editing} canSubmit={canSubmitList} returnTo={listEditorReturn} onClose={onCloseListDialog} onSubmit={onSubmitList} />
      ) : null}
      <DeleteListDialog
        list={deletingList}
        itemCount={deletingList ? snapshot.items.filter((item) => item.listId === deletingList.id && !hiddenIds.has(item.id)).length : 0}
        onClose={onCloseDeleteList}
        onDelete={onDeleteList}
      />
      <ConfirmDialog screen="asks" open={confirmClear} title="Clear completed?" confirmLabel="Clear" destructive onConfirm={onConfirmClear} onCancel={onCancelClear}>
        {`${completedCount} ${completedCount === 1 ? "item" : "items"}`}
      </ConfirmDialog>
    </>
  );
}

/** The reminders the phone holds and the minute Reminders shows them at, each read from its shelf. */
function useRemindersShelves(runtime: Shown<Resident | RemindersMachines>["runtime"]) {
  const store = useMemo(() => runtime.runSync(Effect.map(RemindersShelf, (service) => service.store)), [runtime]);
  const nowShelf = useMemo(() => runtime.runSync(Effect.map(RemindersNowShelf, (service) => service.shelf)), [runtime]);
  return { store, storeView: useStore(store), nowShelf, nowMs: useStore(nowShelf) };
}

function buildRemindersThinOffers(
  state: NonNullable<ReturnType<typeof useRemindersMachine>["state"]>,
  can: ReturnType<typeof useRemindersMachine>["can"],
  readiness: string | undefined,
  sortableList: boolean,
  drilledIn: boolean,
  completedCriteria: NonNullable<ReturnType<typeof useRemindersMachine>["state"]>["filter"],
  toggleCompleted: { readonly type: "setFilter"; readonly criteria: NonNullable<ReturnType<typeof useRemindersMachine>["state"]>["filter"] },
  changePriority: (priority: Priority) => { readonly type: "setFilter"; readonly criteria: NonNullable<ReturnType<typeof useRemindersMachine>["state"]>["filter"] },
) {
  const thinSortFilter = readiness !== undefined && sortableList && can(toggleCompleted)
    ? sortFilterOffer(readiness, {
      sort: (sort) => can({ type: "setSort", sort }) ? listMark({ ...state, sort }) : undefined,
      completed: listMark({ ...state, filter: completedCriteria }),
      priority: (priority) => {
        const change = changePriority(priority);
        return can(change) ? listMark({ ...state, filter: change.criteria }) : undefined;
      },
    }) : undefined;
  const thinSmartList = (view: SmartView) => readiness !== undefined && !drilledIn && can({ type: "selectSmartView", view })
    ? { "data-alpha-suite-control": "reminders-items" as const, "data-alpha-suite-ready": listMark({ ...state, view: { tag: "Smart", view } }) } : undefined;
  return { thinSortFilter, thinSmartList };
}

type SearchDraft = { readonly query: string; readonly revision: number };

function drawnReminderSearch(root: Element, { query, revision }: SearchDraft) {
  const searching = query.trim() !== "";
  if (root.getAttribute("data-alpha-suite-layer") !== (searching ? remindersSearch : remindersLists)) return undefined;
  const panel = root.querySelector<HTMLElement>("[data-reminders-search-ready]");
  const input = panel?.querySelector<HTMLInputElement>('input[type="search"]') ?? null;
  if (!panel || panel.dataset.remindersSearchReady !== String(revision)
    || panel.querySelector(searching ? "[data-reminders-search-results]" : "[data-reminders-overview]") === null) return undefined;
  if (input === null) {
    if (searching || query !== "") return undefined;
  } else if (input.value !== query || input.dataset.alphaDraftRevision !== String(revision)) {
    return undefined;
  }
  return { panel, input };
}

function overviewListBindings(source: {
  readonly state: RemindersState;
  readonly storeView: ReturnType<typeof useRemindersShelves>["storeView"];
  readonly draft: SearchDraft;
}, current: (mark: string) => boolean) {
  const { state, storeView, draft } = source;
  const overview = listMark(state);
  return (list: ReminderListRecord, index: number) => {
    const listId = storeView.listSpecIds.get(list.id);
    if (listId === undefined || !canSelectCustomList(state, listId)) return undefined;
    const expected = listMark(selectCustomList(state, listId));
    const ref: RefCallback<HTMLButtonElement> = (button) => {
      if (!button) return undefined;
      return suiteScreenDestination(button, () => {
        const row = button.closest<HTMLElement>("[data-alpha-reminders-list]");
        const group = row?.closest("[data-alpha-reminders-lists]");
        const root = group?.closest<HTMLElement>(`[data-alpha-suite-layer='${remindersLists}']`);
        if (!row || !group || !root || root.dataset.alphaSuiteReady !== overview || row.dataset.alphaRemindersList !== list.id
          || !drawnReminderSearch(root, draft)?.panel.contains(group) || !suiteScreenRowAt(group, row, index)
          || storeView.snapshot.lists[index] !== list || !current(overview)) return undefined;
        return (anchor) => anchor === root && !row.isConnected && root.hasAttribute("data-alpha-reminders-row-visit") && current(expected);
      }, JSON.stringify([overview, storeView.snapshot.version, draft.revision, list.id, listId, index]));
    };
    return { ref, "data-alpha-suite-control": remindersItems, "data-alpha-suite-ready": expected };
  };
}

function overviewSearchBindings(source: SearchDraft, current: (searching: boolean) => boolean, change: (query: string) => void, visit: string) {
  const capture = (input: HTMLInputElement) => {
    const root = input.closest(`[data-alpha-suite-layer='${remindersLists}'],[data-alpha-suite-layer='${remindersSearch}']`);
    const panel = input.closest<HTMLElement>("[data-reminders-search-ready]");
    if (!root || !panel) return undefined;
    const drawn = (draft: SearchDraft) => {
      const mounted = drawnReminderSearch(root, draft);
      return mounted?.panel === panel && mounted.input === input && current(draft.query.trim() !== "");
    };
    if (!drawn(source)) return undefined;
    return { root, after: (query: string) => drawn({ query, revision: source.revision + 1 }) };
  };
  return {
    field: (input: HTMLInputElement | null) => {
      if (input === null) return undefined;
      return bindScreenFill(input, (query) => {
        const live = capture(input);
        return live === undefined ? undefined : {
          apply: () => change(query),
          confirmed: () => live.after(query),
          destinationLayer: query.trim() === "" ? remindersLists : remindersSearch,
          waitForReadback: true,
        };
      });
    },
    clear: (button: HTMLButtonElement | null) => {
      if (button === null || source.query === "") return undefined;
      return suiteScreenDestination(button, () => {
        const input = button.parentElement?.querySelector<HTMLInputElement>("input[type='search']");
        const live = input ? capture(input) : undefined;
        return live === undefined ? undefined : (anchor) => anchor === live.root && !button.isConnected && live.after("");
      }, JSON.stringify([visit, source.revision]), "local-draft");
    },
  };
}

function searchGroup(items: readonly ReminderItemRecord[]): ReminderItemsGroup {
  return { key: "search", start: 0, heading: `${items.length} ${items.length === 1 ? "match" : "matches"}`, withholdHeading: true, items };
}

function overviewGroup({ snapshot, hiddenIds }: ReturnType<typeof useRemindersShelves>["storeView"], nowMs: number): ReminderItemsGroup {
  const items = selectViewItems(snapshot.items, { kind: "smart", view: "AllView" }, { showCompleted: false, priority: "none" }, "SortDue", hiddenIds, nowMs);
  return { key: "overview", start: 0, items };
}

function savedReminderGroups({ view, sort, filter }: RemindersState, read: ReturnType<typeof useRemindersShelves>["storeView"],
  time: number, listId: ReminderListRecord["id"]): readonly ReminderItemsGroup[] {
  if (view.tag === "Overview") return [overviewGroup(read, time)];
  const source = view.tag === "Smart" ? { kind: "smart" as const, view: view.view } : { kind: "list" as const, listId };
  const items = selectViewItems(read.snapshot.items, source, { showCompleted: filter.showCompleted, priority: specToPriority(filter.priority) }, sort, read.hiddenIds, time);
  return detailGroups(items, view, read.snapshot.lists, time);
}

function RemindersSearchView({ standalone, results, rowVisit, ...shared }: ReminderListItemProps & {
  readonly standalone: boolean;
  readonly results: ReminderItemsGroup;
  readonly rowVisit?: SavedReminderListVisit;
}) {
  return (
    <div data-reminders-search-results="" data-screen-withheld={standalone && rowVisit === undefined ? "" : undefined} className="contents">
      {results.items.length > 0 ? (
        <ReminderItemsCard
          group={results}
          showListBadge
          rowVisit={rowVisit}
          {...shared}
        />
      ) : (
        <EmptyState icon={<Search aria-hidden />} title="No matches" />
      )}
    </div>
  );
}

function buildRemindersListEditorReturn({
  runtime, state, store, storeView, standalone, open, ordinaryList, listLayer, marker, editing,
}: {
  readonly runtime: Shown<Resident | RemindersMachines>["runtime"];
  readonly state: RemindersState;
  readonly store: ReturnType<typeof useRemindersShelves>["store"];
  readonly storeView: ReturnType<typeof useRemindersShelves>["storeView"];
  readonly standalone: boolean;
  readonly open: boolean;
  readonly ordinaryList: boolean;
  readonly listLayer: "reminders-items" | "reminders-lists";
  readonly marker: string;
  readonly editing: ReminderListRecord | null;
}): ListEditorReturn | undefined {
  if (!standalone || !open || !ordinaryList) return undefined;
  return {
    layer: listLayer,
    marker,
    current: () => {
      const live = runtime.runSync(Effect.flatMap(RemindersMachine, (machine) => machine.get()));
      return live.front && !live.searchOpen && live.selectedId === 0 && live.sync.ticket === state.sync.ticket
        && live.sync.status === state.sync.status && listMark(live) === marker && store.snapshot() === storeView;
    },
    ...(state.sync.status === "Loaded" && state.write.outcome !== "Sent" && state.undo.holding !== "Held"
      ? { save: (name: string, color: ReminderListColor, icon: ReminderListIcon, current: () => Promise<boolean>) =>
        runtime.runPromise(saveReviewedReminderList(editing, name, color, icon, async () => {
          if (!await current()) return false;
          const live = runtime.runSync(Effect.flatMap(RemindersMachine, (machine) => machine.get()));
          return live.owner === state.owner && live.front && !live.searchOpen && live.selectedId === 0 && listMark(live) === marker;
        })) }
      : {}),
  };
}

function canCompleteReminderItem(state: RemindersState, store: ReturnType<typeof useRemindersShelves>["store"], nowMs: number, item: ReminderItemRecord): boolean {
  const specId = store.specIdForItem(item.id);
  if (specId <= 0) return false;
  const recurring = !item.completed && item.recurrence !== "none" && item.dueDate !== null;
  const nextDueDate = recurring && item.dueDate !== null ? advanceDueDate(item.dueDate, item.recurrence) : item.dueDate;
  const nextDueDay = civilDayFromString(nextDueDate) ?? (civilDayFromString(item.dueDate) ?? civilDayNumber(nowMs)) + 1;
  return offersToggleComplete(state, specId, nextDueDay);
}

function canModifyReminderItem(state: RemindersState, store: ReturnType<typeof useRemindersShelves>["store"], item: ReminderItemRecord): boolean {
  return store.specIdForItem(item.id) > 0 && state.front && state.owner > 0 && state.sync.status === "Loaded" && state.write.outcome !== "Sent";
}

function canDeleteReminderItem(state: RemindersState, store: ReturnType<typeof useRemindersShelves>["store"], item: ReminderItemRecord): boolean {
  const id = store.specIdForItem(item.id);
  return id > 0 && offersDeleteItem(state, id);
}

function buildSavedReminderListVisit(input: {
  readonly runtime: Shown<Resident | RemindersMachines>["runtime"];
  readonly state: RemindersState;
  readonly store: ReturnType<typeof useRemindersShelves>["store"];
  readonly storeView: ReturnType<typeof useRemindersShelves>["storeView"];
  readonly nowShelf: ReturnType<typeof useRemindersShelves>["nowShelf"];
  readonly nowMs: number;
  readonly standalone: boolean;
  readonly marker: string;
  readonly readiness: string | undefined;
  readonly shownCustomList: boolean;
  readonly overviewDraft: SearchDraft | undefined;
  readonly retainedSearch: { readonly draft: SearchDraft; readonly mark: string } | undefined;
  readonly groups: readonly ReminderItemsGroup[];
  readonly activeListId: ReminderListRecord["id"];
}): SavedReminderListVisit | undefined {
  const { runtime, state, store, storeView, nowShelf, nowMs, standalone, marker, readiness, shownCustomList, overviewDraft, retainedSearch, groups, activeListId } = input;
  const activeView = state.view;
  if (retainedSearch === undefined && (readiness === undefined || (!shownCustomList && activeView.tag !== "Smart" && !overviewDraft))) return undefined;
  return {
    mark: JSON.stringify([marker, state.sync.ticket, storeView.snapshot.version, retainedSearch?.draft.revision ?? overviewDraft?.revision]),
    standalone,
    source: overviewDraft ? { kind: "overview", draft: overviewDraft } : retainedSearch === undefined ? {
      kind: "list", quickAdd: activeView.tag === "Smart" && activeView.view === "CompletedView" ? "absent" : "blank",
    } : { kind: "search", draft: retainedSearch.draft },
    current: (item, index, group, opened) => {
      const live = runtime.runSync(Effect.flatMap(RemindersMachine, (machine) => machine.get()));
      const current = store.snapshot();
      const itemId = store.specIdForItem(item.id);
      if (overviewDraft && (typeof current.source !== "object" || current.source.owner !== live.owner)) return false;
      if (!(live.front && live.searchOpen === (retainedSearch !== undefined) && live.sync.status === "Loaded"
        && live.sync.ticket === state.sync.ticket && live.write.outcome !== "Sent"
        && listMark(live) === marker && current.syncError === null && current.snapshot.version === storeView.snapshot.version
        && itemId > 0 && (live.selectedId === itemId || (!opened && canOpenItem(live, itemId))) && !current.hiddenIds.has(item.id)
        && store.findItem(item.id)?.revision === item.revision)) return false;
      const time = nowShelf.snapshot();
      const currentGroups = current === storeView && time === nowMs ? groups : retainedSearch === undefined ? savedReminderGroups(live, current, time, activeListId)
        : [searchGroup(sortReminders(searchReminders(current.snapshot.items, retainedSearch.draft.query, current.hiddenIds), live.sort))];
      const section = currentGroups.find(({ key }) => key === group);
      const row = section?.items[index - section.start];
      return row?.id === item.id && row.revision === item.revision;
    },
  };
}

function useBulkReview(state: RemindersState | undefined, snapshot: ReminderBulkReview["snapshot"]) {
  const [pending, setPending] = useState<(ReminderBulkReview & { readonly list: ReminderListRecord | null })>();
  const review = state?.front && pending?.owner === state.owner && pending.snapshot === snapshot ? pending : undefined;
  if (pending && !review) setPending(undefined);
  function request(list: ReminderListRecord | null) {
    if (state?.front) setPending({ list, owner: state.owner, snapshot });
  }
  return {
    review, deletingList: review?.list ?? null, confirmClear: review?.list === null,
    reviewDeletion: request, reviewClear: () => request(null), closeReview: () => setPending(undefined),
  };
}

/** Main Reminders screen: Smart Lists overview, Custom Lists, live search, quick add, sort/filter, and the editor page in their place while it is open. */
export function Reminders({ alpha, runtime }: Shown<Resident | RemindersMachines>) {
  const { state, can, send } = useTimed(runtime, useRemindersMachine);
  const editing = useEditorMachine(runtime, (editor) => editor?.open === true).state === true;
  const { store, storeView, nowShelf, nowMs } = useRemindersShelves(runtime);
  const standalone = use(StandaloneView) === "Reminders";
  const [searchDraft, setSearchDraft] = useState<SearchDraft>({ query: "", revision: 0 });
  const shownSearch = useDeferredValue(searchDraft);
  const [listDialog, setListDialog] = useState<
    { readonly open: false; readonly editing: null } | { readonly open: true; readonly editing: ReminderListRecord | null; readonly owner: number | null }
  >({ open: false, editing: null });
  const { snapshot, hiddenIds, syncError, source } = storeView;
  const { review, deletingList, confirmClear, reviewDeletion, reviewClear, closeReview } = useBulkReview(state, snapshot);
  const listNames = useMemo(() => new Map(snapshot.lists.map((list) => [list.id, list.name])), [snapshot.lists]);
  const counts = useMemo(() => computeSmartCounts(snapshot.items, hiddenIds, nowMs), [snapshot.items, hiddenIds, nowMs]);
  const searchingShown = shownSearch.query.trim() !== "";
  const sort = state?.sort;
  const searchMatches = useMemo(() => (searchingShown && sort !== undefined ? sortReminders(searchReminders(snapshot.items, shownSearch.query, hiddenIds), sort) : []), [searchingShown, sort, snapshot.items, shownSearch.query, hiddenIds]);
  const overview = useMemo(() => overviewGroup(storeView, nowMs), [storeView, nowMs]);
  const handleToggleComplete = useCallback((id: string) => { void runtime.runPromise(toggleReminderComplete(id, store.findItem(id)?.revision)); }, [runtime, store]);
  const openEditEditor: OpenReminderRow = useCallback((item, current) => runtime.runPromise(Effect.gen(function* () {
    const specId = store.specIdForItem(item.id);
    const desk = yield* RemindersMachine;
    const before = yield* desk.get();
    if (specId <= 0 || (current !== undefined && before.selectedId !== specId && !canOpenItem(before, specId))) return false;
    const opened = yield* beginEditReminder(item, current);
    if (!opened) return false;
    if (canOpenItem(before, specId)) {
      yield* Effect.ignore(desk.send({ type: "openItem", itemId: specId }, (live) => live.front
        && listMark(live) === listMark(before) && store.specIdForItem(item.id) === specId));
    }
    return true;
  })), [store, runtime]);

  if (!state) return (
    <section aria-label="Reminders" aria-busy className={cn("flex min-h-0 flex-1 flex-col", launcherTop)}>
      <AppHeader title="Reminders" className={cn("shrink-0", launcherFirstHeader)} leading={<AppBack alpha={alpha} firstPage />} />
    </section>
  );
  const activeView = state.view;
  const drilledIn = activeView.tag !== "Overview";
  const listLayer = drilledIn ? remindersItems : remindersLists;
  const todayStr = quickDatePresets(nowMs).today;
  const searching = searchDraft.query.trim() !== "";
  const changeSearch = (query: string) => {
    setSearchDraft(({ revision }) => ({ query, revision: revision + 1 }));
    void send({ type: "setSearchOpen", open: query.trim() !== "" });
  };
  const activeList = activeView.tag === "CustomList"
    ? snapshot.lists.find((list) => store.specIdForList(list.id) === activeView.listId) ?? snapshot.lists[0]
    : undefined;
  const activeListId = activeList?.id ?? DEFAULT_LIST_ID;
  const activeListSpecId = Math.max(1, store.specIdForList(activeListId));
  const activeTitle = searching
    ? "Search"
    : activeView.tag === "Smart"
      ? smartTitle(activeView.view)
      : activeList?.name ?? "Reminders";
  const completedCriteria = { ...state.filter, showCompleted: !state.filter.showCompleted };
  const toggleCompleted = { type: "setFilter", criteria: completedCriteria } as const;
  const changePriority = (priority: Priority) => ({ type: "setFilter", criteria: { ...state.filter, priority } } as const);
  const shownCustomList = activeView.tag === "CustomList" && activeList !== undefined && store.specIdForList(activeList.id) === activeView.listId;
  const sortableList = shownCustomList || (activeView.tag === "Smart" && activeView.view === "AllView");
  const ordinaryList = state.front && !state.searchOpen && !searching && !searchingShown && deletingList === null && !confirmClear;
  const marker = listMark(state);
  const readiness = ordinaryList && !listDialog.open ? marker : undefined;
  const listEditorReturn = buildRemindersListEditorReturn({
    runtime, state, store, storeView, standalone, open: listDialog.open, ordinaryList, listLayer, marker, editing: listDialog.editing,
  });
  const refreshing = standalone && state.sync.status === "Loading";
  const readyOrRefreshing = (state.sync.status === "Loaded" || refreshing) && syncError === null;
  const searchScoped = !drilledIn && state.front && readyOrRefreshing
    && !listDialog.open && deletingList === null && !confirmClear;
  const settledSearch = searchScoped && shownSearch === searchDraft && searching === state.searchOpen;
  const searchVisit = JSON.stringify([marker, snapshot.version]);
  const retainedSearch = settledSearch && searching ? { draft: shownSearch, mark: JSON.stringify([searchVisit, shownSearch.revision]) } : undefined;
  const overviewDraft = settledSearch && searchDraft.query === "" && state.write.outcome !== "Sent"
    && typeof source === "object" && source.owner === state.owner ? searchDraft : undefined;
  const currentView = (mark: string, open = false) => {
    const live = runtime.runSync(Effect.flatMap(RemindersMachine, (machine) => machine.get()));
    return live.front && live.searchOpen === open && live.selectedId === 0 && live.sync.status === "Loaded"
      && live.sync.ticket === state.sync.ticket && listMark(live) === mark && store.snapshot() === storeView;
  };
  const searchBindings = settledSearch && state.selectedId === 0
    ? overviewSearchBindings(searchDraft, (open) => currentView(marker, open), changeSearch, searchVisit) : undefined;
  const thinCustomList = standalone && searchBindings !== undefined && searchDraft.query === "" && state.write.outcome !== "Sent"
    ? overviewListBindings({ state, storeView, draft: searchDraft }, currentView) : undefined;
  const { thinSortFilter, thinSmartList } = buildRemindersThinOffers(
    state, can, readiness, sortableList, drilledIn, completedCriteria, toggleCompleted, changePriority,
  );

  const canCreateList = can({ type: "createList" });
  const canClearCompleted = can({ type: "clearCompleted" });
  const canCreateItem = can({ type: "createItem", spec: { listId: activeListSpecId, hasDue: false, dueDay: 0, hasDueTime: false, dueMinute: 0, repeat: "NoRepeat", priority: "NoPriority" } });
  const canRenameListRecord = (list: ReminderListRecord) => { const id = store.specIdForList(list.id); return id > 0 && can({ type: "renameList", listId: id }); };
  const canDeleteListRecord = (list: ReminderListRecord) => { const id = store.specIdForList(list.id); return !list.isDefault && id > 1 && can({ type: "deleteList", listId: id, mode: "ReassignToDefault" }); };
  const canCompleteItem = (item: ReminderItemRecord) => canCompleteReminderItem(state, store, nowMs, item);
  const canModifyItem = (item: ReminderItemRecord) => canModifyReminderItem(state, store, item);
  const canDeleteItem = (item: ReminderItemRecord) => canDeleteReminderItem(state, store, item);
  const runVoid = (work: Effect.Effect<unknown, unknown, Resident | RemindersMachines>) => { void runtime.runPromise(work); };
  const openSmart = (view: SmartView) => { if (can({ type: "selectSmartView", view })) void send({ type: "selectSmartView", view }); };
  const openCustomList = (list: ReminderListRecord) => { const id = store.specIdForList(list.id); if (id > 0 && can({ type: "selectCustomList", listId: id })) void send({ type: "selectCustomList", listId: id }); };
  const showLists = () => { if (can({ type: "showLists" })) void send({ type: "showLists" }); };
  const defaultQuickDue = activeView.tag === "Smart" && (activeView.view === "TodayView" || activeView.view === "ScheduledView") ? todayStr : null;
  const openNewEditor = () => { if (canCreateItem) runVoid(beginNewReminder(activeListId, { dueDate: defaultQuickDue })); };
  const handleSaveDraft = () => { runVoid(saveReminderDraft()); };
  const handleDeleteItem = (id: string): Promise<void> => runtime.runPromise(deleteReminderItem(id, store.findItem(id)?.revision)).then(() => undefined, () => undefined);
  const handleSnoozeItem = (id: string, preset: "15m" | "1h" | "tomorrow") => { runVoid(snoozeReminderItem(id, preset, store.findItem(id)?.revision)); };
  const handleToggleFlag = (id: string) => { runVoid(toggleReminderFlag(id, store.findItem(id)?.revision)); };
  const handleQuickAdd = (title: string, dueDate: string | null): Promise<boolean> =>
    runtime.runPromise(createReminderItem({ listId: activeListId, title, dueDate })).then((created) => created !== undefined, () => false);
  const quickReady = drilledIn
    ? (activeView.tag === "Smart" || shownCustomList) && readyOrRefreshing
    : searchBindings !== undefined && searchDraft.query === "";
  const quickAdd: QuickAdd = (children) => (
    <QuickAddBar key={state.owner} nowMs={nowMs} defaultDate={defaultQuickDue} canCreate={canCreateItem} layer={listLayer}
      hasTodayList={!drilledIn && counts.TodayView > 0}
      visit={quickReady && readiness !== undefined && state.owner > 0 ? {
        marker, version: JSON.stringify([snapshot.version, todayStr]), current: () => currentView(marker),
      } : undefined}
      onAdd={handleQuickAdd}>{children}</QuickAddBar>
  );
  const handleListSubmit = (name: string, color: ReminderListColor, icon: ReminderListIcon): Promise<boolean> =>
    runtime.runPromise(listDialog.editing ? updateReminderList(listDialog.editing.id, name, color, icon) : createReminderList(name, color, icon)).then((saved) => saved !== undefined, () => false);
  const openListDialog = (editingList: ReminderListRecord | null) => setListDialog({
    open: true, editing: editingList, owner: source === "cache" ? null : state.owner,
  });
  const sharedItemProps = { listNames, nowMs, canCompleteItem, canModifyItem, canDeleteItem, onToggleComplete: handleToggleComplete, onSnooze: handleSnoozeItem, onToggleFlag: handleToggleFlag, onDelete: handleDeleteItem, onEdit: openEditEditor };
  const results = searchGroup(searchMatches);
  const groups = retainedSearch !== undefined ? [results] : !drilledIn ? [overview]
    : !searchingShown ? savedReminderGroups(state, storeView, nowMs, activeListId) : [];
  const rowVisit = buildSavedReminderListVisit({
    runtime, state, store, storeView, nowShelf, nowMs, standalone, marker, readiness, shownCustomList, overviewDraft, retainedSearch, groups, activeListId,
  });
  const returnDraft = retainedSearch?.draft ?? overviewDraft;

  const content = editing ? (
    <ReminderEditorPage
      runtime={runtime}
      desk={state}
      storeView={storeView}
      standalone={standalone}
      returnLayer={!drilledIn && searching ? remindersSearch : listLayer}
      returnMark={retainedSearch?.mark ?? (rowVisit === undefined ? undefined : readiness)}
      returnDrawn={returnDraft === undefined ? undefined : (root) => drawnReminderSearch(root, returnDraft) !== undefined
        && (!overviewDraft || root.getAttribute("data-alpha-reminders-row-visit") === rowVisit?.mark)}
      canDelete={state.selectedId === 0 || offersDeleteItem(state, state.selectedId)}
      onSave={handleSaveDraft}
      onDelete={handleDeleteItem}
    />
  ) : (
    <>
      <section aria-label="Reminders" data-alpha-suite-layer={retainedSearch === undefined ? listLayer : remindersSearch}
        aria-busy={refreshing || undefined}
        data-alpha-suite-ready={retainedSearch?.mark ?? readiness} data-alpha-reminders-row-visit={rowVisit?.mark}
        className={cn("flex min-h-0 flex-1 flex-col", launcherTop)}>
        <RemindersHeader
          alpha={alpha}
          drilledIn={drilledIn}
          searching={searching}
          activeTitle={activeTitle}
          withholdTitle={standalone && activeView.tag === "CustomList"}
          canLeave={can({ type: "showLists" })}
          thinBack={readiness !== undefined && drilledIn ? listMark({ ...state, view: { tag: "Overview" } }) : undefined}
          canCreateItem={canCreateItem}
          canClearCompleted={state.view.tag === "Smart" && state.view.view === "CompletedView" && counts.CompletedView > 0 && canClearCompleted}
          thinSortFilter={thinSortFilter}
          sort={state.sort}
          showCompleted={state.filter.showCompleted}
          priorityFilter={state.filter.priority}
          onLeave={showLists}
          onSelectSort={(key) => { if (can({ type: "setSort", sort: key })) void send({ type: "setSort", sort: key }); }}
          onToggleCompleted={() => { if (can(toggleCompleted)) void send(toggleCompleted); }}
          onSelectPriority={(priority) => {
            const change = changePriority(priority);
            if (can(change)) void send(change);
          }}
          onClearCompleted={reviewClear}
          onNewReminder={openNewEditor}
        />

        <div data-reminders-search-ready={searchScoped ? shownSearch.revision : undefined} data-screen-scrollport={rowVisit !== undefined || thinCustomList !== undefined ? "" : undefined}
          className={cn("flex min-h-0 flex-1 touch-pan-y flex-col gap-3.5 overflow-y-auto px-4 pt-2", dockClearance)}>
          {(!drilledIn && snapshot.items.length > 0) || searching ? (
            <SearchField
              ref={searchBindings?.field}
              aria-label="Search reminders"
              data-alpha-suite-control={standalone && searchBindings !== undefined ? "" : undefined}
              data-alpha-suite-ready={standalone && searchBindings !== undefined ? searchVisit : undefined}
              data-alpha-draft-revision={searchScoped ? searchDraft.revision : undefined}
              data-screen-value-withheld=""
              placeholder="Search reminders"
              value={searchDraft.query}
              clearButtonProps={standalone && searchBindings !== undefined && searchDraft.query !== ""
                ? { ref: searchBindings.clear, "data-alpha-suite-control": remindersLists, "data-consequence": "none" } : undefined}
              onValueChange={changeSearch}
            />
          ) : null}

          {syncError ? (
            <div role="status" className="flex items-center gap-2 self-start rounded-full bg-secondary px-3 py-1.5 text-xs font-medium text-muted-foreground">
              <StatusDot status="warn" label={syncError} />
              <span>{syncError}</span>
            </div>
          ) : null}

          {searchingShown ? (
            <RemindersSearchView standalone={standalone} results={results} {...sharedItemProps}
              rowVisit={retainedSearch === undefined ? undefined : rowVisit} />
          ) : activeView.tag === "Overview" ? (
            <RemindersOverview
              counts={counts} lists={snapshot.lists} activeGroup={overview} rowVisit={rowVisit} snapshot={snapshot} hiddenIds={hiddenIds}
              quickAdd={quickAdd} canCreateList={canCreateList} canRenameList={canRenameListRecord} canDeleteList={canDeleteListRecord}
              thinSmartList={thinSmartList} thinCustomList={thinCustomList}
              onOpenSmart={openSmart} onOpenCustomList={openCustomList} onNewList={() => openListDialog(null)}
              onRenameList={(list) => openListDialog(list)} onDeleteList={reviewDeletion} {...sharedItemProps}
            />
          ) : (
            <RemindersDetail
              viewTag={activeView.tag} smartView={activeView.tag === "Smart" ? activeView.view : null} activeList={activeList}
              groups={groups} completedCount={counts.CompletedView} quickAdd={quickAdd} canClearCompleted={canClearCompleted}
              canRenameActive={activeList ? canRenameListRecord(activeList) : false}
              canDeleteActive={activeList ? canDeleteListRecord(activeList) : false}
              onClearCompleted={reviewClear}
              onRenameList={(list) => openListDialog(list)} onDeleteList={reviewDeletion} rowVisit={rowVisit} {...sharedItemProps}
            />
          )}
        </div>
      </section>

      <RemindersModals
        snapshot={snapshot}
        hiddenIds={hiddenIds}
        completedCount={counts.CompletedView}
        listDialog={listDialog}
        canSubmitList={listDialog.editing ? canRenameListRecord(listDialog.editing) : canCreateList}
        listEditorReturn={listEditorReturn}
        deletingList={deletingList}
        confirmClear={confirmClear}
        onCloseListDialog={() => setListDialog({ open: false, editing: null })}
        onSubmitList={handleListSubmit}
        onCloseDeleteList={closeReview}
        onDeleteList={(listId, mode) => { if (review?.list?.id === listId) runVoid(deleteReminderList(listId, mode, review)); }}
        onConfirmClear={() => {
          closeReview();
          if (review?.list === null) runVoid(clearCompletedReminders(review));
        }}
        onCancelClear={closeReview}
      />
    </>
  );
  const unverified = source === "cache" || (typeof source === "object" && source.owner !== state.owner)
    || (listDialog.open && listDialog.owner !== state.owner);
  return <div className="contents" data-screen-withheld-view={unverified ? "" : undefined}>{content}</div>;
}
