// spec/app/notices/collection.md, "Story: Let Alpha see my notifications"; spec/app/notices/collection.md, "Story: Act on another app's notification"; spec/app/notices/collection.md, "Story: See and dismiss Alpha's own notices"; spec/app/notices/index.md, "Story: Ask Alpha about a notice"
import { Banner, Button, ConfirmDialog, EmptyState, ListGroup, ListRow, Sheet, SheetContent, StatusDot, Switch } from "@repo/ui";
import { Effect, Layer, type ManagedRuntime } from "effect";
import { Bell, Lock, MessageSquare, Pause, Play, Trash2, X } from "lucide-react";
import { useMemo } from "react";
import type { Machine as NoticesMachine } from "../../gen/app__notices.effect.vibe";
import { useMachine as useNotices } from "../../gen/app__notices.react.ts";
import type { Machine as CollectionMachine } from "../../gen/app__notices__collection.effect.vibe";
import { useMachine as useCollection } from "../../gen/app__notices__collection.react.ts";
import { active } from "../../gen/app__notices__collection.ts";
import type { Machine as PostingMachine } from "../../gen/app__notices__posting.effect.vibe";
import * as Layers from "../../gen/app__shell__layers.effect.vibe";
import { useMachine as useLayers } from "../../gen/app__shell__layers.react.ts";
import { top } from "../../gen/app__shell__layers.ts";
import { type Resident, type Shown, area, useStore, useTimed } from "../runtime/ui.tsx";
import { contained, type Time } from "../runtime/index.vibe";
import {
  ShadeShelf,
  askAboutShadeRow,
  clearAllShadeRows,
  clearShadeHistory,
  dismissOwnRow,
  dismissShadeRow,
  openListenerSettings,
  openShadeRow,
  pauseCollection,
  setCollectionConsent,
} from "./collection.vibe";
import { NoticeDesk, closeNoticeQuestion, confirmNoticeQuestion } from "./notices.vibe";
import { From } from "../runtime/index.vibe";

/** Shell layer id for the notification shade overlay. */
export const shadeLayerId = "notice-shade";

/** Open the notification shade overlay in the shell layer stack. */
export const openShade = Effect.flatMap(Layers.Machine, (layers) =>
  contained(layers.send({ type: "openLayer", id: shadeLayerId, kind: "SheetLayer", covers: true }), "opening notification shade"),
);

/** Close the notification shade overlay from the shell layer stack. */
export const closeShade = Effect.flatMap(Layers.Machine, (layers) =>
  contained(layers.send({ type: "closeLayer", id: shadeLayerId }), "closing notification shade"),
);

export type ShadeRuntime = ManagedRuntime.ManagedRuntime<
  CollectionMachine | ShadeShelf | NoticesMachine | NoticeDesk | PostingMachine | Layers.Machine | Time,
  unknown
>;

/** Notification shade overlay and "Ask Alpha about this notice" review dialog. */
export function ShadeView({ runtime, open: forceOpen }: { runtime: ShadeRuntime; open?: boolean }) {
  const layers = useLayers(runtime).state;
  const col = useTimed(runtime, useCollection);
  const taps = useTimed(runtime, useNotices);
  const shelf = useMemo(() => runtime.runSync(Effect.flatMap(ShadeShelf, (found) => Effect.succeed(found))), [runtime]);
  const desk = useMemo(() => runtime.runSync(Effect.flatMap(NoticeDesk, (found) => Effect.succeed(found))), [runtime]);
  const shadeSnap = useStore(shelf);
  const tapSnap = useStore(desk);

  const isOpen = forceOpen ?? (layers !== undefined && top(layers).id === shadeLayerId);
  const colState = col.state;
  const tapState = taps.state;
  const excerpt = tapSnap.currentExcerpt;
  const showingQuestion = excerpt !== undefined && colState !== undefined && tapState?.review.showing &&
    tapState.excerpt.status === "Loaded" && tapState.excerpt.ticket === excerpt.ticket &&
    tapState.waiting.token === excerpt.token && desk.available(excerpt.token, colState);

  const questionDialog = showingQuestion ? (
    <ConfirmDialog screen="withheld"
      open
      title="Ask Alpha about this notice"
      confirmLabel="Ask Alpha"
      onConfirm={() => void runtime.runPromise(confirmNoticeQuestion(From.owner, excerpt))}
      onCancel={() => void runtime.runPromise(closeNoticeQuestion(From.owner, excerpt))}
    >
      <div className="flex flex-col gap-1 text-sm" data-alpha-notice-excerpt="">
        <p className="font-semibold">{excerpt.appLabel}</p>
        <p>{excerpt.title}</p>
        {excerpt.text ? <p className="text-muted-foreground">{excerpt.text}</p> : null}
      </div>
    </ConfirmDialog>
  ) : null;

  if (!isOpen || !colState) return questionDialog;

  const isActive = active(colState);
  const owner = colState.owner;
  const canConsentOn = owner > 0;
  const canToggleExtras = owner > 0 && colState.on;

  return (
    <>
      {questionDialog}
      <Sheet open onOpenChange={(next) => { if (!next) void runtime.runPromise(closeShade); }}>
        <SheetContent
          title="Notifications"
          data-alpha-notice-shade=""
        >
          <div className="flex flex-col gap-4 py-2">
            <div className="flex items-center justify-between gap-2 px-1">
              <StatusDot
                status={colState.locked ? "warn" : isActive ? "ok" : "off"}
                label={colState.locked ? "Locked" : isActive ? "Active" : "Off"}
                showLabel
              />
              <div className="flex flex-wrap gap-2">
                {colState.on ? (
                  <Button
                    variant="secondary"
                    size="sm"
                    onClick={() => void runtime.runPromise(pauseCollection(!colState.paused, From.owner))}
                  >
                    {colState.paused ? <Play aria-hidden className="size-3.5" /> : <Pause aria-hidden className="size-3.5" />}
                    {colState.paused ? "Resume" : "Pause"}
                  </Button>
                ) : null}
                {colState.access.grant !== "Granted" ? (
                  <Button
                    variant="secondary"
                    size="sm"
                    onClick={() => void runtime.runPromise(openListenerSettings(From.owner))}
                  >
                    Notification access
                  </Button>
                ) : null}
              </div>
            </div>

            {colState.locked ? (
              <Banner variant="info">
                <span className="flex items-center gap-2">
                  <Lock aria-hidden className="size-4 shrink-0" />
                  Unlock to view notifications
                </span>
              </Banner>
            ) : null}

            <ListGroup>
              <ListRow
                title="Collect notifications"
                trailing={
                  <Switch
                    aria-label="Collect notifications"
                    checked={colState.on}
                    disabled={!canConsentOn}
                    onCheckedChange={(checked) => {
                      void runtime.runPromise(setCollectionConsent(checked, checked && colState.preview, checked && colState.keep, owner, From.owner));
                    }}
                  />
                }
              />
              <ListRow
                title="Previews"
                trailing={
                  <Switch
                    aria-label="Show notification previews"
                    checked={colState.preview}
                    disabled={!canToggleExtras}
                    onCheckedChange={(checked) => {
                      void runtime.runPromise(setCollectionConsent(colState.on, checked, colState.keep, owner, From.owner));
                    }}
                  />
                }
              />
              <ListRow
                title="History"
                trailing={
                  <Switch
                    aria-label="Keep recent history"
                    checked={colState.keep}
                    disabled={!canToggleExtras}
                    onCheckedChange={(checked) => {
                      void runtime.runPromise(setCollectionConsent(colState.on, colState.preview, checked, owner, From.owner));
                    }}
                  />
                }
              />
            </ListGroup>

            {colState.own > 0 && !colState.locked ? (
              <ListGroup heading="Alpha">
                {shadeSnap.ownRows.map((row) => (
                  <ListRow
                    key={`own-${row.id}`}
                    title={row.title}
                    detail={row.text}
                    trailing={
                      <Button
                        variant="ghost"
                        size="icon"
                        aria-label={`Dismiss ${row.title}`}
                        onClick={() => void runtime.runPromise(dismissOwnRow(row, From.owner))}
                      >
                        <X className="size-4" />
                      </Button>
                    }
                  />
                ))}
              </ListGroup>
            ) : null}

            {colState.rows > 0 && !colState.locked && shadeSnap.ticket === colState.listing.ticket ? (
              <div className="flex flex-col gap-2">
                <div className="flex items-center justify-between px-1">
                  <span className="text-xs font-semibold text-muted-foreground">Other apps</span>
                  <Button
                    variant="ghost"
                    size="sm"
                    onClick={() => void runtime.runPromise(clearAllShadeRows(shadeSnap.ticket, From.owner))}
                  >
                    Clear all
                  </Button>
                </div>
                <ListGroup>
                  {shadeSnap.rows.map((row) => (
                    <ListRow
                      key={row.id}
                      title={`${row.appLabel}: ${row.title}`}
                      detail={colState.previews && !row.secret ? row.text : undefined}
                      trailing={
                        <div className="flex items-center gap-1">
                          {row.owned && !row.secret ? (
                            <Button
                              variant="ghost"
                              size="sm"
                              aria-label={`Open ${row.title}`}
                              onClick={() => void runtime.runPromise(openShadeRow(row, From.owner))}
                            >
                              Open
                            </Button>
                          ) : null}
                          {!row.secret ? (
                            <Button
                              variant="ghost"
                              size="icon"
                              aria-label={`Ask Alpha about ${row.title}`}
                              onClick={() => void runtime.runPromise(askAboutShadeRow(row, owner))}
                            >
                              <MessageSquare className="size-4" />
                            </Button>
                          ) : null}
                          {row.clearable ? (
                            <Button
                              variant="ghost"
                              size="icon"
                              aria-label={`Dismiss ${row.title}`}
                              onClick={() => void runtime.runPromise(dismissShadeRow(row, From.owner))}
                            >
                              <X className="size-4" />
                            </Button>
                          ) : null}
                        </div>
                      }
                    />
                  ))}
                </ListGroup>
              </div>
            ) : !colState.locked && colState.own === 0 ? (
              <EmptyState icon={<Bell className="size-6" />} title="No notifications" />
            ) : null}

            {colState.kept > 0 && !colState.locked ? (
              <div className="flex flex-col gap-2">
                <div className="flex items-center justify-between px-1">
                  <span className="text-xs font-semibold text-muted-foreground">History ({colState.kept})</span>
                  <Button
                    variant="ghost"
                    size="sm"
                    onClick={() => void runtime.runPromise(clearShadeHistory(From.owner))}
                  >
                    <Trash2 className="size-3.5" />
                    Clear history
                  </Button>
                </div>
                <ListGroup>
                  {shadeSnap.history.map((item) => (
                    <ListRow key={`hist-${item.ticket}-${item.id}`} title={item.title} detail={item.appLabel} />
                  ))}
                </ListGroup>
              </div>
            ) : null}
          </div>
        </SheetContent>
      </Sheet>
    </>
  );
}

function ShadeOverlay({ runtime }: Shown<Resident>) {
  return <ShadeView runtime={runtime} />;
}

/** Notification shade overlay, mounted at `overlay` in areas.ts. */
export default area(Layer.empty, ShadeOverlay);
