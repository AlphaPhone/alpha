// spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
import { Button, focusRing } from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import { Bell, Check, Clock, X } from "lucide-react";
import { useSyncExternalStore } from "react";
import type * as BrowserAlerts from "../../gen/app__notices__browserAlerts.effect.vibe";
import { useMachine as useBrowserAlerts } from "../../gen/app__notices__browserAlerts.react.ts";
import type * as Alerts from "../../gen/app__reminders__alerts.effect.vibe";
import { useMachine as useAlertsMachine } from "../../gen/app__reminders__alerts.react.ts";
import { native } from "../platform/index.vibe";
import { useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import { Time } from "../runtime/index.vibe";
import { snoozeAlertFromBanner } from "./alerts.vibe";
import { formatRelativeDue, snoozeTargetMs } from "./recurrence.ts";
import { AlertBannerShelf, RemindersNowShelf } from "./shelf.vibe";

/** Floating due-reminder notification banner with one-tap Complete, Snooze (10m / 1h / Tomorrow) and Dismiss actions. */
export function AlertBanner({
  runtime,
  onOpenItem,
}: {
  readonly runtime: ManagedRuntime.ManagedRuntime<Alerts.Machine | AlertBannerShelf | BrowserAlerts.Machine | RemindersNowShelf | Time, unknown>;
  readonly onOpenItem?: (itemId: string) => void;
}) {
  const { state, can, send } = useTimed(runtime, useAlertsMachine);
  const bannerShelf = runtime.runSync(Effect.map(AlertBannerShelf, (service) => service.shelf));
  const nowShelf = runtime.runSync(Effect.map(RemindersNowShelf, (service) => service.shelf));
  const banner = useSyncExternalStore(bannerShelf.subscribe, bannerShelf.snapshot);
  const nowMs = useSyncExternalStore(nowShelf.subscribe, nowShelf.snapshot);
  const liveNow = runtime.runSync(Time.use((time) => time.latest()));
  const browserAlerts = useBrowserAlerts(runtime).state;
  if (!state || state.bannerId === 0 || banner === undefined || (!native() && browserAlerts?.status === "Disabled")) return null;
  const { item, specId, revision } = banner;
  const displayNow = liveNow > 0 ? liveNow : nowMs > 0 ? nowMs : item.updatedAtMs;
  const dueText = formatRelativeDue(item.dueDate, item.dueMinute, displayNow, false);
  const completeEvent = { type: "completeFromBanner" as const, id: specId, expectedRevision: revision };
  const dismissEvent = { type: "dismissFromBanner" as const, id: specId, expectedRevision: revision };
  const canSnooze10 = can({ type: "snoozeFromBanner", id: specId, expectedRevision: revision, until: snoozeTargetMs(displayNow, "10m"), now: untimed });
  const canSnooze60 = can({ type: "snoozeFromBanner", id: specId, expectedRevision: revision, until: snoozeTargetMs(displayNow, "1h"), now: untimed });
  const canSnoozeTomorrow = can({ type: "snoozeFromBanner", id: specId, expectedRevision: revision, until: snoozeTargetMs(displayNow, "tomorrow"), now: untimed });

  return (
    <div
      role="alertdialog"
      aria-label={`Due reminder: ${item.title}`}
      className="fixed inset-x-4 bottom-[calc(max(min(var(--alpha-dock-overlap,5.75rem),--spacing(28)),var(--alpha-safe-bottom))+--spacing(3))] z-alert mx-auto flex max-w-md flex-col gap-3 rounded-home-card border border-border bg-card p-4 text-card-foreground shadow-sheet in-data-[alpha-covered]:bottom-[calc(var(--alpha-safe-bottom)+--spacing(3))] in-data-[alpha-native-keyboard=true]:bottom-[calc(var(--alpha-safe-bottom)+--spacing(3))]"
    >
      <div className="flex items-center gap-3">
        <span className="flex size-10 shrink-0 items-center justify-center rounded-full bg-alpha text-alpha-foreground">
          <Bell aria-hidden className="size-4.5" />
        </span>
        <div className="min-w-0 flex-1">
          <button
            type="button"
            className={`${focusRing} block min-h-11 w-full truncate rounded-md text-left text-base font-semibold text-foreground`}
            onClick={() => onOpenItem?.(item.id)}
          >
            {item.title}
          </button>
          {dueText ? <p className="-mt-1.5 text-xs font-medium text-muted-foreground">{dueText}</p> : null}
        </div>
        <Button
          type="button"
          variant="ghost"
          size="icon"
          aria-label="Dismiss reminder alert"
          disabled={!can(dismissEvent)}
          onClick={() => void send(dismissEvent)}
        >
          <X />
        </Button>
      </div>
      <div className="flex flex-wrap items-center gap-2">
        <Button
          type="button"
          size="sm"
          className="min-h-11 rounded-full px-4"
          disabled={!can(completeEvent)}
          onClick={() => void send(completeEvent)}
        >
          <Check aria-hidden className="size-4.5" />
          Complete
        </Button>
        <Button
          type="button"
          variant="secondary"
          size="sm"
          className="min-h-11 rounded-full px-3.5 tabular-nums"
          disabled={!canSnooze10}
          onClick={() => void runtime.runPromise(snoozeAlertFromBanner(specId, revision, "10m"))}
        >
          <Clock aria-hidden className="size-3.5" />
          10m
        </Button>
        <Button
          type="button"
          variant="secondary"
          size="sm"
          className="min-h-11 rounded-full px-3.5 tabular-nums"
          disabled={!canSnooze60}
          onClick={() => void runtime.runPromise(snoozeAlertFromBanner(specId, revision, "1h"))}
        >
          1h
        </Button>
        <Button
          type="button"
          variant="secondary"
          size="sm"
          className="min-h-11 rounded-full px-3.5"
          disabled={!canSnoozeTomorrow}
          onClick={() => void runtime.runPromise(snoozeAlertFromBanner(specId, revision, "tomorrow"))}
        >
          Tomorrow
        </Button>
      </div>
    </div>
  );
}
