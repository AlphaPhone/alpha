// spec/app/clock/alarms.md, "Story: Manage my alarms"; spec/app/clock/alarms.md, "Ask Alpha can review a saved alarm only while it is idle and its settings are loaded"; spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"
import { Banner, Button, Card, Checkbox, EmptyState, Menu, MenuContent, MenuItem, MenuTrigger, StatusDot, Switch, cn, focusRing } from "@repo/ui";
import { Effect, Exit, type ManagedRuntime } from "effect";
import { AlarmClock, Ellipsis, Pencil, Trash2 } from "lucide-react";
import { type RefObject, use } from "react";
import { Machine as ClockViewMachine } from "../../gen/app__clock.effect.vibe";
import { useMachine as useClockView } from "../../gen/app__clock.react.ts";
import { Machine as AlarmsMachine, savedAlarmReady, type Alarm } from "../../gen/app__clock__alarms.effect.vibe";
import { useMachine as useAlarms } from "../../gen/app__clock__alarms.react.ts";
import type { Machine as ToastsMachine } from "../../gen/app__notices__toasts.effect.vibe";
import { layerVisit } from "../assistant/screen-dom.ts";
import { suiteScreenDestination, suiteScreenRowAt } from "../assistant/suite-web-screen.ts";
import type { Said } from "../notices/index.vibe";
import { useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import { StandaloneView } from "../surface.ts";
import type { AlarmEditorOpening } from "./AlarmEditorSheet.tsx";
import { ackMissedAlarm, deleteAlarmWithUndo, dismissAlarm, nextUpcomingAlarm, shownSavedAlarm, snoozeAlarm, soleIdleAlarm, toggleAlarm } from "./alarms.vibe";
import { alarmMetaOf, soundLabel } from "./records.ts";
import { activeClockRecords } from "./shelf.vibe";
import type { ClockResident } from "./sync.vibe";
import { describeDaysMask, formatAlarmCountdown, formatAlarmTime } from "./time.ts";
import { useClockMeta, useClockMinute, useClockReading } from "./useClockStore.ts";

export interface AlarmsTabProps {
  /** Clock resident machines and toast service. */
  runtime: ManagedRuntime.ManagedRuntime<ClockResident | ClockViewMachine | ToastsMachine | Said, unknown>;
  /** The specific editor opening waiting to be drawn. */
  opening?: RefObject<AlarmEditorOpening | undefined>;
  /** Whether multi-select mode is active. */
  selecting?: boolean;
  /** Currently selected alarm IDs. */
  selectedIds?: ReadonlySet<number>;
  /** Toggle selection for an alarm ID. */
  onToggleSelect?: (alarmId: number) => void;
}

type AlarmEditClaim = { readonly receipt: AlarmEditorOpening; readonly readSource: () => boolean };
type OpenAlarmEditor = (alarmId: number, claim?: AlarmEditClaim) => void;

function alarmsInOrder(items: readonly Alarm[]): Alarm[] {
  return [...items].sort((a, b) => a.hour * 60 + a.minute - (b.hour * 60 + b.minute) || a.id - b.id);
}

function savedAlarmEdit(
  { runtime, opening }: AlarmsTabProps, alarm: Alarm, remoteId: string, row: number, singleton: boolean, offered: boolean, openEdit: OpenAlarmEditor,
) {
  const witness = shownSavedAlarm(alarm);
  const holdsAlarm = () => {
    const [state, records] = runtime.runSync(Effect.all([Effect.flatMap(AlarmsMachine, (machine) => machine.get()), activeClockRecords()]));
    const current = alarmsInOrder(state.items)[row];
    const stored = records.snapshot().alarms.get(alarm.id);
    return current?.id === alarm.id && current.phase === "Idle" && shownSavedAlarm(current) === witness &&
      singleton === (soleIdleAlarm(state.items) === current) && stored?.remoteId === remoteId && !stored.incomplete;
  };
  let claim: AlarmEditClaim | undefined;
  return {
    "data-alpha-suite-control": offered ? "clock-alarm-edit" : undefined,
    "data-screen-label": offered ? singleton ? "Edit alarm" : `Edit alarm in row ${row + 1}` : undefined,
    ref: (element: HTMLButtonElement | null) => {
      if (element === null || opening === undefined || !offered) return undefined;
      return suiteScreenDestination(element, () => {
        const tabs = element.closest("[data-alpha-suite-layer='clock-alarms']");
        const card = element.closest("[data-alpha-suite-row]");
        if (tabs === null || card === null) return undefined;
        const readSource = () => !element.disabled && card.contains(element) && suiteScreenRowAt(tabs, card, row) && holdsAlarm();
        if (!readSource()) return undefined;
        const receipt: AlarmEditorOpening = { alarm, remoteId };
        claim = { receipt, readSource };
        return (destination) => {
          const mounted = receipt.mounted;
          return receipt.accepted === true && opening.current === receipt && mounted !== undefined && mounted.root === destination &&
            layerVisit(destination) === mounted.visit && destination.getAttribute("data-alpha-suite-ready") === witness && holdsAlarm();
        };
      }, JSON.stringify([witness, remoteId, row, singleton]), "local-draft");
    },
    onClick: () => {
      const held = claim;
      claim = undefined;
      openEdit(alarm.id, held);
    },
  };
}

/** How long until `at` after `prefix`, drawn again only when the minutes it says change; nothing until the clock has ticked. */
function Countdown({ runtime, at, prefix }: AlarmsTabProps & { at: number; prefix: string }) {
  return useClockReading(runtime, (now) => (now > 0 ? `${prefix}${formatAlarmCountdown(at, now)}` : ""));
}

/** Alarms tab with next-alarm summary, missed-alarm notices, instant toggles, and editor triggers. */
export function AlarmsTab({ runtime, opening, selecting = false, selectedIds, onToggleSelect }: AlarmsTabProps) {
  const standalone = use(StandaloneView) === "Clock";
  const alarms = useTimed(runtime, useAlarms);
  const alarmsState = alarms.state;
  const view = useClockView(runtime);
  const meta = useClockMeta(runtime);
  const minuteNow = useClockMinute(runtime);

  const items = alarmsState?.items ?? [];
  const soleIdle = standalone ? soleIdleAlarm(items) : undefined;
  const sorted = alarmsInOrder(items);
  const upcoming = nextUpcomingAlarm(sorted);
  const upcomingDisplay = upcoming !== undefined ? formatAlarmTime(upcoming.alarm.hour, upcoming.alarm.minute, meta.hour24) : undefined;
  const missedAlarms = sorted.filter((item) => item.missed);

  const openEdit: OpenAlarmEditor = (alarmId, claim) => {
    const event = { type: "openSheet", sheet: { tag: "EditAlarm", alarmId } } as const;
    if (!view.can(event)) return;
    if (claim === undefined) {
      if (opening !== undefined) opening.current = undefined;
      void view.send(event);
      return;
    }
    if (opening === undefined) return;
    opening.current = claim.receipt;
    void runtime.runPromiseExit(Effect.flatMap(ClockViewMachine, (machine) => machine.send(event, (clock) =>
      opening.current === claim.receipt && clock.tab === "Alarms" && clock.sheet.tag === "NoSheet" && claim.readSource(),
    ))).then((result) => {
      if (opening.current !== claim.receipt) return;
      if (Exit.isSuccess(result)) claim.receipt.accepted = true;
      else opening.current = undefined;
    });
  };

  return (
    <section aria-label="Alarms" className="flex flex-col gap-3.5">
      {upcoming !== undefined && upcomingDisplay !== undefined ? (
        <div className="flex min-w-0 items-center gap-2">
          <span className="inline-flex items-center gap-1.5 rounded-full bg-secondary px-3 py-1.5 text-xs font-medium tabular-nums text-foreground">
            <AlarmClock aria-hidden className="size-3.5 text-primary" />
            {`${upcomingDisplay.time}${upcomingDisplay.period ? ` ${upcomingDisplay.period}` : ""}`}
            <Countdown runtime={runtime} at={upcoming.at} prefix=" · " />
          </span>
        </div>
      ) : null}

      {missedAlarms.map((item) => {
        const display = formatAlarmTime(item.hour, item.minute, meta.hour24);
        const label = alarmMetaOf(meta, item.id).label;
        const canAck = alarms.can({ type: "ackMissed", id: item.id });
        return (
          <Banner
            key={`missed-${item.id}`}
            variant="warn"
            action={
              <Button
                size="sm"
                variant="ghost"
                className="min-h-11"
                disabled={!canAck}
                onClick={() => void runtime.runPromise(ackMissedAlarm(item.id))}
              >
                Dismiss
              </Button>
            }
          >
            {`Missed alarm: ${display.time}${display.period ? ` ${display.period}` : ""}${label ? ` · ${label}` : ""}`}
          </Banner>
        );
      })}

      {sorted.length === 0 ? (
        <EmptyState icon={<AlarmClock aria-hidden />} title="No alarms" />
      ) : (
        <div className="flex flex-col gap-2.5">
          {sorted.map((item, row) => {
            const display = formatAlarmTime(item.hour, item.minute, meta.hour24);
            const record = alarmMetaOf(meta, item.id);
            const timeLabel = `${display.time}${display.period ? ` ${display.period}` : ""}`;
            const repeatText = item.daysMask === 0 ? (record.label === "" ? "Once" : "") : describeDaysMask(item.daysMask);
            const customSound = record.sound !== "radar" ? soundLabel(record.sound) : "";
            const detailParts = [record.label, repeatText, customSound].filter((part) => part !== "");
            const canEdit = view.can({ type: "openSheet", sheet: { tag: "EditAlarm", alarmId: item.id } });
            const canDelete = alarms.can({ type: "requestDelete", id: item.id, now: untimed });
            const canToggle = alarms.can({ type: "toggle", id: item.id, on: !item.enabled, fireAt: !item.enabled ? 1 : 0 });
            const canSnooze = alarms.can({ type: "snooze", id: item.id, now: untimed });
            const nextDismissFire = item.daysMask > 0 ? Math.max(minuteNow, item.fireAt, item.snoozeUntil, 1) + 31_536_000_000 : 0;
            const canDismiss = alarms.can({ type: "dismiss", id: item.id, nextFireAt: nextDismissFire, now: untimed });
            const checked = selectedIds?.has(item.id) ?? false;
            return (
              <Card key={item.id} data-alpha-alarm-revision={shownSavedAlarm(item)} data-alpha-suite-row={standalone ? "" : undefined}
                className="gap-3 rounded-tile border-0 bg-secondary px-4 py-3.5">
                <div className="flex items-center justify-between gap-3">
                  {selecting && (
                    <Checkbox
                      aria-label={`Select alarm ${timeLabel}${record.label ? ` ${record.label}` : ""}`}
                      checked={checked}
                      onCheckedChange={() => onToggleSelect?.(item.id)}
                    />
                  )}
                  <button
                    type="button"
                    aria-label={selecting ? `Toggle selection for alarm ${timeLabel}${record.label ? ` ${record.label}` : ""}` : `Edit alarm ${timeLabel}${record.label ? ` ${record.label}` : ""}`}
                    disabled={!selecting && !canEdit}
                    {...(selecting
                      ? { onClick: () => onToggleSelect?.(item.id) }
                      : savedAlarmEdit({ runtime, opening }, item, record.remoteId, row, soleIdle === item,
                        standalone && canEdit && savedAlarmReady(item.phase, !record.incomplete), openEdit))}
                    className={cn(
                      focusRing,
                      "flex min-h-11 min-w-0 flex-1 flex-col items-start justify-center gap-0.5 rounded-md text-left focus-visible:-outline-offset-focus disabled:cursor-not-allowed disabled:opacity-50",
                    )}
                  >
                    <div className="flex items-baseline gap-1.5">
                      <span className={cn("text-4xl font-light tracking-tight tabular-nums", item.enabled ? "text-foreground" : "text-muted-foreground")}>
                        {display.time}
                      </span>
                      {display.period && (
                        <span className="text-sm font-medium text-muted-foreground">{display.period}</span>
                      )}
                      {item.phase === "Ringing" && <StatusDot status="error" label="Ringing" />}
                      {item.phase === "Snoozed" && <StatusDot status="warn" label="Snoozed" />}
                    </div>
                    {detailParts.length > 0 ? (
                      <span className="truncate text-xs font-medium text-muted-foreground">{detailParts.join(" · ")}</span>
                    ) : null}
                    {item.phase === "Snoozed" && item.snoozeUntil > 0 && minuteNow > 0 && (
                      <span className="text-xs font-medium tabular-nums text-warn">
                        <Countdown runtime={runtime} at={item.snoozeUntil} prefix="Snoozed · " />
                      </span>
                    )}
                  </button>
                  {!selecting && (
                    <div className="flex items-center gap-1.5">
                      <Switch
                        aria-label={`Toggle alarm ${timeLabel}`}
                        checked={item.enabled}
                        disabled={!canToggle}
                        onCheckedChange={(checked) => void runtime.runPromise(toggleAlarm(item.id, checked))}
                      />
                      <Menu>
                        <MenuTrigger asChild>
                          <Button
                            variant="ghost"
                            size="icon"
                            aria-label={`Alarm options ${timeLabel}${record.label ? ` ${record.label}` : ""}`}
                          >
                            <Ellipsis aria-hidden className="size-4.5 text-muted-foreground" />
                          </Button>
                        </MenuTrigger>
                        <MenuContent className="min-w-44">
                          <MenuItem disabled={!canEdit} onSelect={() => openEdit(item.id)}>
                            <Pencil aria-hidden className="size-4.5" />
                            Edit
                          </MenuItem>
                          <MenuItem
                            destructive
                            disabled={!canDelete}
                            onSelect={() => void runtime.runPromise(deleteAlarmWithUndo(item.id))}
                          >
                            <Trash2 aria-hidden className="size-4.5" />
                            Delete
                          </MenuItem>
                        </MenuContent>
                      </Menu>
                    </div>
                  )}
                </div>

                {item.phase !== "Idle" && (
                  <div className="flex items-center gap-2 pt-0.5">
                    {item.phase === "Ringing" && (
                      <Button
                        variant="secondary"
                        size="sm"
                        className="min-h-11 rounded-full bg-background px-4"
                        disabled={!canSnooze}
                        onClick={() => void runtime.runPromise(snoozeAlarm(item.id))}
                      >
                        {`Snooze ${item.snoozeMinutes}m`}
                      </Button>
                    )}
                    <Button
                      variant="destructive"
                      size="sm"
                      className="min-h-11 rounded-full px-4"
                      disabled={!canDismiss}
                      onClick={() => void runtime.runPromise(dismissAlarm(item.id))}
                    >
                      Dismiss
                    </Button>
                  </div>
                )}
              </Card>
            );
          })}
        </div>
      )}
    </section>
  );
}
