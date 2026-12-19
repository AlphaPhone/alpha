// spec/app/clock/world.md, "Story: Track times around the world"
import { Button, Card, Checkbox, EmptyState, ListGroup, ListRow, Menu, MenuContent, MenuItem, MenuTrigger, SearchField, Sheet, SheetContent, cn } from "@repo/ui";
import { Effect, Exit, type ManagedRuntime } from "effect";
import { ArrowDown, ArrowUp, Ellipsis, Globe, Moon, Sun, Trash2 } from "lucide-react";
import { type RefObject, use, useDeferredValue, useMemo, useRef, useState } from "react";
import { Machine as ClockViewMachine } from "../../gen/app__clock.effect.vibe";
import { useMachine as useClockView } from "../../gen/app__clock.react.ts";
import type { ClockView } from "../../gen/app__clock.ts";
import { Machine as WorldMachine } from "../../gen/app__clock__world.effect.vibe";
import { useMachine as useWorld } from "../../gen/app__clock__world.react.ts";
import { placedCity, removeCity, type Event as WorldClockEvent, type WorldClock } from "../../gen/app__clock__world.ts";
import { suiteScreenDestination, suiteScreenReview, suiteScreenRowAt } from "../assistant/suite-web-screen.ts";
import { bindScreenControlVisit, claimScreenPress, layerVisit, reportScreenPress, screenFullyVisible, seeScreen } from "../assistant/screen-dom.ts";
import { StandaloneView } from "../surface.ts";
import { type CityClockReading, type HostClockReference, WORLD_CITIES, cityById, formatCityClock, hostClockReference, localTimeZone, sameCities, searchCities } from "./cities.ts";
import type { ClockResident } from "./sync.vibe";
import { formatLocalHero } from "./time.ts";
import { useClockMeta, useClockMinute, useClockReading } from "./useClockStore.ts";

export interface WorldClockTabProps {
  /** Clock resident machines. */
  runtime: ManagedRuntime.ManagedRuntime<ClockResident | ClockViewMachine, unknown>;
  /** Shared ref to the World Clock section, used to anchor Add city receipts from the header. */
  worldRef?: RefObject<HTMLElement | null>;
  /** Shared ref tracking an in-flight Add city sheet opening. */
  openingRef?: RefObject<CityPickerOpening | undefined>;
  /** Whether multi-select mode is active. */
  selecting?: boolean;
  /** Currently selected city IDs. */
  selectedIds?: ReadonlySet<number>;
  /** Toggle selection for a city ID. */
  onToggleSelect?: (cityId: number) => void;
}

const noCities: ReadonlyArray<number> = [];
const secondOf = (now: number) => Math.floor(now / 1000) * 1000;
const dayTone = { day: "bg-warn/15 text-warn", night: "bg-info/15 text-info" } as const;
const openCityPicker = { type: "openSheet", sheet: { tag: "AddCity" } } as const;
const closeAddCity = { type: "closeSheet" } as const;
const cityMenuLayer = "clock-city-options";
const worldLayer = "clock-world";

function worldAnchor(pane: HTMLElement | null) {
  return pane?.closest(`[data-alpha-suite-layer='${worldLayer}']`);
}

function visibleWorld(doc: Document) {
  const screen = seeScreen(doc);
  return screen?.layer === undefined ? screen?.root?.querySelector(`[data-alpha-suite-layer='${worldLayer}']`) : undefined;
}

export type CityPickerOpening = {
  accepted?: ClockView;
  mounted?: { readonly sheet: HTMLDivElement; readonly visit: number };
};

/** Binds the top-right Add city button in Clock's header to World Clock's sheet-opening receipt. */
export function useAddCityTrigger(
  runtime: WorldClockTabProps["runtime"],
  worldRef: RefObject<HTMLElement | null>,
  openingRef: RefObject<CityPickerOpening | undefined>,
) {
  const world = useWorld(runtime);
  const view = useClockView(runtime);
  const standalone = use(StandaloneView) === "Clock";
  const cities = world.state?.cities ?? noCities;
  const canOpen = view.can(openCityPicker);
  const source = useMemo(() => ({ clock: view.state, cities }), [view.state, cities]);
  const preparedRef = useRef<(() => void) | undefined>(undefined);

  const bind = (button: HTMLButtonElement | null) => {
    if (!standalone || !button) return;
    return suiteScreenDestination(button, () => {
      const pane = worldRef.current;
      const tabs = worldAnchor(pane);
      const { clock } = source;
      if (!pane || !tabs || clock?.tab !== "World" || clock.sheet.tag !== "NoSheet" || clock.ringingAlarm || clock.ringingTimer) return undefined;
      const readClock = () => runtime.runSync(Effect.flatMap(ClockViewMachine, (machine) => machine.get()));
      const sameWorld = () => worldRef.current === pane && worldAnchor(pane) === tabs && tabs.contains(button)
        && sameCities(runtime.runSync(Effect.flatMap(WorldMachine, (machine) => machine.get())).cities, source.cities);
      const current = (live: ClockView) => live === clock && sameWorld() && !button.disabled && screenFullyVisible(button);
      if (!current(readClock())) return undefined;
      const opening: CityPickerOpening = {};
      preparedRef.current = () => {
        openingRef.current = opening;
        void runtime.runPromiseExit(Effect.flatMap(ClockViewMachine, (machine) => machine.send(openCityPicker, current))).then((result) => {
          if (Exit.isSuccess(result)) opening.accepted = result.value;
        });
      };
      return (sheet) => {
        if (openingRef.current !== opening || opening.accepted !== readClock() || opening.mounted?.sheet !== sheet
          || layerVisit(sheet) !== opening.mounted.visit || !sameWorld() || !screenFullyVisible(sheet)) return false;
        const search = sheet.querySelector<HTMLInputElement>("input[type='search'][aria-label='Search cities']");
        return search?.value === "" && screenFullyVisible(search) && sheet.querySelector("[data-alpha-clock-city-catalog]") !== null
          && sheet.querySelector("button[aria-label='Close add city'][data-alpha-suite-control='clock-world']") !== null;
      };
    }, source, "layout");
  };

  const open = () => {
    const press = preparedRef.current;
    preparedRef.current = undefined;
    openingRef.current = undefined;
    if (press) press();
    else if (canOpen) void view.send(openCityPicker);
  };

  return { bind, open, canOpen };
}
type CityResult = { readonly cityId: number; readonly index: number };
type CityResultPress = {
  readonly button: HTMLButtonElement;
  readonly current: (world: WorldClock) => boolean;
  readonly close: (clock: ClockView) => boolean;
  readonly arrived: (anchor: Element) => boolean;
};

/** The local time with its seconds: the only part of World Clock drawn every second. */
function LocalHero({ runtime, hour24 }: WorldClockTabProps & { hour24: boolean }) {
  const now = useClockReading(runtime, secondOf);
  const hostZone = localTimeZone();
  const hero = now > 0 ? formatLocalHero(now, hour24, hostZone) : undefined;
  return (
    <Card className="items-center gap-1 rounded-home-card border-0 bg-secondary py-7">
      <div className="flex items-baseline gap-2">
        <span className="text-4xl font-light tracking-tight tabular-nums text-foreground">{hero?.time ?? "--:--:--"}</span>
        {hero?.period && <span className="text-base font-medium text-muted-foreground">{hero.period}</span>}
      </div>
      <span className="text-xs font-medium text-muted-foreground">
        {hero ? `${hero.date} · ${hero.zone}` : hostZone}
      </span>
    </Card>
  );
}

/** What the clock reads in each time zone of `zones` at `minuteNow`, as World Clock shows it. */
function readingsIn(zones: Iterable<string>, minuteNow: number, hour24: boolean, hostZone: string, hostRef: HostClockReference | undefined) {
  const readings = new Map<string, CityClockReading>();
  if (minuteNow <= 0 || !hostRef) return readings;
  for (const zone of zones) if (!readings.has(zone)) readings.set(zone, formatCityClock(zone, minuteNow, hour24, hostZone, hostRef));
  return readings;
}

/** The Add city sheet: its search and the cities that match, each with its time now; a key typed redraws only this, and it unmounts on close so the search starts empty. */
function CityPicker({ runtime, cities, minuteNow, hour24, hostZone, hostRef, returnWorld, openingRef }: WorldClockTabProps & {
  readonly cities: ReadonlyArray<number>;
  readonly minuteNow: number;
  readonly hour24: boolean;
  readonly hostZone: string;
  readonly hostRef: HostClockReference | undefined;
  readonly returnWorld: RefObject<HTMLElement | null>;
  readonly openingRef: RefObject<CityPickerOpening | undefined>;
}) {
  const world = useWorld(runtime);
  const view = useClockView(runtime);
  const standalone = use(StandaloneView) === "Clock";
  const [query, setQuery] = useState("");
  const asked = useDeferredValue(query);
  const matches = useMemo(() => searchCities(asked), [asked]);
  const visit = useMemo(() => ({ query, cities, matches }), [query, cities, matches]);
  const sheetRef = useRef<HTMLDivElement>(null);
  const searchRef = useRef<HTMLInputElement>(null);
  const closeRef = useRef<HTMLButtonElement>(null);
  const guardedResultRef = useRef<CityResultPress | undefined>(undefined);
  const readings = useMemo(() => readingsIn(new Set(WORLD_CITIES.map((entry) => entry.timeZone)), minuteNow, hour24, hostZone, hostRef), [minuteNow, hour24, hostZone, hostRef]);
  const closeReady = query === asked && view.state?.tab === "World" && view.state.sheet.tag === "AddCity" && view.can(closeAddCity);
  const guardedCloseRef = useRef<((current: ClockView) => boolean) | undefined>(undefined);
  const bindSheet = (sheet: HTMLDivElement | null) => {
    sheetRef.current = sheet;
    const opening = openingRef.current;
    if (!sheet || !opening || opening.mounted) return;
    const visit = layerVisit(sheet);
    if (visit !== undefined) opening.mounted = { sheet, visit };
  };
  const closePicker = (button?: HTMLButtonElement) => {
    const receipt = !standalone && closeReady && button !== undefined ? captureClose(button) : undefined;
    const current = guardedCloseRef.current ?? receipt?.current;
    guardedCloseRef.current = undefined;
    if (!view.can(closeAddCity)) return;
    const moved = runtime.runPromiseExit(Effect.flatMap(ClockViewMachine, (machine) => machine.send(closeAddCity, current)));
    if (button === undefined || standalone) { void moved; return; }
    reportScreenPress(button, moved.then((result) => receipt !== undefined && Exit.isSuccess(result) && (() => {
      const tabs = visibleWorld(button.ownerDocument);
      return tabs != null && receipt.arrived(tabs);
    })));
  };
  function picker(button: HTMLButtonElement) {
    const sheet = sheetRef.current;
    const search = searchRef.current;
    const pane = returnWorld.current;
    const tabs = worldAnchor(pane);
    if (!sheet || !search || !pane || !tabs) return undefined;
    const read = () => runtime.runSync(Effect.flatMap(ClockViewMachine, (machine) => machine.get()));
    const current = (clock: ClockView) => clock.tab === "World" && clock.sheet.tag === "AddCity"
      && sheetRef.current === sheet && sheet.contains(button) && searchRef.current === search && search.value === visit.query
      && returnWorld.current === pane && tabs.contains(pane);
    const returned = (anchor: Element) => {
      const clock = read();
      return anchor === tabs && returnWorld.current === pane && tabs.contains(pane) && pane.getClientRects().length > 0
        && !sheet.isConnected && clock.tab === "World" && clock.sheet.tag === "NoSheet";
    };
    return { sheet, pane, read, current, returned };
  }
  function readWorld() {
    return runtime.runSync(Effect.flatMap(WorldMachine, (machine) => machine.get()));
  }
  function captureClose(button: HTMLButtonElement) {
    const source = picker(button);
    if (!source) return undefined;
    const current = (clock: ClockView) => source.current(clock) && sameCities(readWorld().cities, visit.cities);
    if (!current(source.read())) return undefined;
    return {
      current,
      arrived: (anchor: Element) => source.returned(anchor) && sameCities(readWorld().cities, visit.cities),
    };
  }
  function captureResult(button: HTMLButtonElement, { cityId, index }: CityResult): CityResultPress | undefined {
    const source = picker(button);
    if (!source || !closeReady || visit.matches[index]?.id !== cityId) return undefined;
    const current = (worldState: WorldClock) => source.current(source.read()) && !button.disabled
      && suiteScreenRowAt(source.sheet, button, index) && sameCities(worldState.cities, visit.cities);
    const appended = [...visit.cities, cityId];
    if (!current(readWorld())) return undefined;
    return {
      button,
      current,
      close: (clock) => source.current(clock) && sameCities(readWorld().cities, appended),
      arrived: (anchor) => source.returned(anchor) && sameCities(readWorld().cities, appended)
        && Boolean(source.pane.querySelector(`[data-alpha-clock-city='${cityId}']`)?.getClientRects().length),
    };
  }
  function addCity(button: HTMLButtonElement, result: CityResult) {
    const add = { type: "addCity", cityId: result.cityId } as const;
    const send = (receipt?: CityResultPress) => runtime.runPromiseExit(Effect.gen(function*() {
      const worldMachine = yield* WorldMachine;
      yield* worldMachine.send(add, receipt?.current);
      const clockMachine = yield* ClockViewMachine;
      yield* clockMachine.send(closeAddCity, receipt?.close);
    }));
    if (claimScreenPress(button, () => {
      const receipt = captureResult(button, result);
      if (!receipt) return Promise.resolve(false);
      return send(receipt).then((sent) => Exit.isSuccess(sent) && (() => {
        const tabs = visibleWorld(button.ownerDocument);
        return tabs != null && receipt.arrived(tabs);
      }));
    })) return;
    const receipt = guardedResultRef.current;
    guardedResultRef.current = undefined;
    if ((receipt === undefined || receipt.button === button) && world.can(add)) void send(receipt);
  }
  function bindResult(button: HTMLButtonElement | null, result: CityResult, enabled: boolean) {
    if (button === null) return undefined;
    if (!standalone) return bindScreenControlVisit(button, enabled ? visit : false);
    if (!enabled) return undefined;
    return suiteScreenDestination(button, () => {
      const receipt = captureResult(button, result);
      guardedResultRef.current = receipt;
      return receipt?.arrived;
    }, visit, "read");
  }
  const bindClose = (button: HTMLButtonElement | null) => {
    closeRef.current = button;
    if (button === null) return undefined;
    const release = standalone ? suiteScreenDestination(button, () => {
      const receipt = captureClose(button);
      guardedCloseRef.current = receipt?.current;
      return receipt?.arrived;
    }, visit) : bindScreenControlVisit(button, closeReady ? visit : false);
    return () => { release(); if (closeRef.current === button) closeRef.current = null; };
  };
  const bindClear = (button: HTMLButtonElement | null) => {
    if (button === null) return;
    return suiteScreenDestination(button, () => {
      const sheet = sheetRef.current;
      const search = searchRef.current;
      if (!sheet || !search || search.value !== query) return undefined;
      return (anchor) => anchor === sheet && searchRef.current === search && search.value === ""
        && sheet.querySelector("[data-alpha-clock-city-catalog]") !== null;
    }, query);
  };
  return (
    <Sheet open onOpenChange={(opened) => (opened ? undefined : closePicker(closeRef.current ?? undefined))}>
      <SheetContent ref={bindSheet} data-alpha-clock-sheet="" title="Add city" closeLabel="Close add city" data-alpha-suite-layer="clock-add-city" withAskAlpha
        onOpenAutoFocus={(event) => {
          const search = searchRef.current;
          if (!search) return;
          event.preventDefault();
          search.focus();
        }}
        closeButtonProps={{ ref: !standalone || closeReady ? bindClose : undefined,
          "data-alpha-suite-control": standalone && closeReady ? "clock-world" : undefined,
          "data-screen-press-receipt": standalone ? undefined : "" }}>
        <div className="flex flex-col gap-3 py-1">
          <SearchField ref={searchRef} aria-label="Search cities" placeholder="Search cities" data-alpha-suite-control="" value={query}
            onValueChange={(value) => { openingRef.current = undefined; setQuery(value); }}
            clearButtonProps={query !== "" && query === asked
              ? { ref: bindClear, "data-alpha-suite-control": "clock-add-city", "data-consequence": "none" } : undefined} />
          {matches.length === 0 ? (
            <p role="status" className="px-4 py-6 text-center text-sm text-muted-foreground">No matching cities</p>
          ) : (
            <ListGroup data-alpha-clock-city-catalog={asked === "" ? "" : undefined}>
              {matches.map((entry, index) => {
                const pinned = cities.includes(entry.id);
                const reading = readings.get(entry.timeZone);
                const canAdd = !pinned && world.can({ type: "addCity", cityId: entry.id });
                const enabled = closeReady && canAdd;
                const result = { cityId: entry.id, index };
                return (
                  <ListRow
                    key={entry.id}
                    ref={(button) => bindResult(button, result, enabled)}
                    data-alpha-suite-row=""
                    data-screen-fully-visible=""
                    data-alpha-suite-control={standalone && enabled ? "clock-world" : undefined}
                    data-screen-label={`Add city in result position ${index + 1}`}
                    data-consequence="none"
                    data-screen-press-receipt={standalone ? undefined : ""}
                    title={entry.city}
                    detail={`${entry.region} · ${reading ? reading.offsetLabel : entry.timeZone}`}
                    trailing={pinned ? "Added" : reading ? `${reading.time}${reading.period ? ` ${reading.period}` : ""}` : undefined}
                    disabled={!canAdd}
                    onClick={(event) => addCity(event.currentTarget, result)}
                  />
                );
              })}
            </ListGroup>
          )}
        </div>
      </SheetContent>
    </Sheet>
  );
}

type MoveCity = Extract<WorldClockEvent, { readonly type: "moveCity" }>;
type RemoveCity = Extract<WorldClockEvent, { readonly type: "removeCity" }>;
type CityChange = MoveCity | RemoveCity;
type CityMenuPress = {
  readonly item: HTMLDivElement;
  readonly visit: object;
  readonly guard: (world: WorldClock) => boolean;
  readonly arrived: (anchor: Element) => boolean;
};

function PinnedCityOptions({ runtime, city, index, cities, pane, up, down, remove }: WorldClockTabProps & {
  readonly city: string;
  readonly index: number;
  readonly cities: readonly number[];
  readonly pane: RefObject<HTMLElement | null>;
  readonly up: MoveCity | undefined;
  readonly down: MoveCity | undefined;
  readonly remove: RemoveCity | undefined;
}) {
  const standalone = use(StandaloneView) === "Clock";
  const [menu, setMenu] = useState<object>();
  const currentMenuRef = useRef<object | undefined>(undefined);
  const activeMenuRef = useRef<HTMLDivElement>(null);
  const pendingMoveRef = useRef<CityMenuPress | undefined>(undefined);
  const order = useMemo(() => ({ cities, index }), [cities, index]);
  const reviewVisit = useMemo(() => ({ menu, order }), [menu, order]);
  const onOpenChange = (open: boolean) => {
    currentMenuRef.current = open ? {} : undefined;
    setMenu(currentMenuRef.current);
  };
  const cardsOf = (root: HTMLElement) => Array.from(root.querySelectorAll<HTMLElement>("[data-alpha-clock-city]"));
  const readWorld = () => runtime.runSync(Effect.flatMap(WorldMachine, (machine) => machine.get()));
  const clockVisible = () => {
    const clock = runtime.runSync(Effect.flatMap(ClockViewMachine, (machine) => machine.get()));
    return clock.tab === "World" && clock.sheet.tag === "NoSheet";
  };
  function captureOpen(button: HTMLButtonElement) {
    const section = pane.current;
    const card = button.closest("[data-alpha-clock-city]");
    if (!section || !card || cardsOf(section)[index] !== card || !screenFullyVisible(card)
      || currentMenuRef.current !== undefined || !clockVisible() || !sameCities(readWorld().cities, order.cities)) return undefined;
    return (anchor: Element) => activeMenuRef.current === anchor && layerVisit(anchor) !== undefined && currentMenuRef.current !== undefined
      && pane.current === section && cardsOf(section)[index] === card && clockVisible() && sameCities(readWorld().cities, order.cities);
  }
  function bindTrigger(button: HTMLButtonElement | null) {
    if (!button) return undefined;
    return standalone ? suiteScreenDestination(button, () => captureOpen(button), order) : bindScreenControlVisit(button, order);
  }
  function captureChange(item: HTMLDivElement, change: CityChange): CityMenuPress | undefined {
    const section = pane.current;
    const root = activeMenuRef.current;
    const placed = worldAnchor(section);
    if (!section || !root || !placed || !menu || currentMenuRef.current !== menu || item.getAttribute("aria-disabled") === "true" || !screenFullyVisible(item)) return undefined;
    const visit = layerVisit(root);
    const cards = cardsOf(section);
    if (order.cities[index] !== change.cityId || cards.length !== order.cities.length
      || !cards.every((card, position) => card.dataset.alphaClockCity === String(order.cities[position]))) return undefined;
    const expected = change.type === "moveCity" ? placedCity([...order.cities], change.cityId, change.onto, change.behind)
      : removeCity({ cities: [...order.cities] }, change.cityId).cities;
    const expectedCards = expected.map((id) => cards[order.cities.indexOf(id)]);
    const guard = (world: WorldClock) => visit !== undefined && currentMenuRef.current === menu && activeMenuRef.current === root && layerVisit(root) === visit
      && root.contains(item) && screenFullyVisible(item) && pane.current === section && clockVisible() && sameCities(world.cities, order.cities);
    if (!guard(readWorld())) return undefined;
    return {
      item, visit: menu, guard,
      arrived: (anchor) => {
        if (anchor !== placed || (change.type === "moveCity" && currentMenuRef.current !== undefined) || root.isConnected || pane.current !== section
          || !clockVisible() || !sameCities(readWorld().cities, expected)) return false;
        const shown = cardsOf(section);
        if (expectedCards.length === 0) return shown.length === 0 && section.querySelector("[data-alpha-clock-no-cities]") !== null;
        return shown.length === expectedCards.length && shown.every((card, position) => card === expectedCards[position]);
      },
    };
  }
  async function sendChange(change: CityChange, receipt?: CityMenuPress) {
    const result = await runtime.runPromiseExit(Effect.flatMap(WorldMachine, (machine) => machine.send(change, receipt?.guard)));
    if (!Exit.isSuccess(result)) return false;
    if (change.type === "moveCity" && receipt !== undefined && currentMenuRef.current === receipt.visit) onOpenChange(false);
    return true;
  }
  function selectChange(event: Event, change: CityChange | undefined) {
    const item = event.target;
    if (!change || !(item instanceof HTMLDivElement)) return;
    if (claimScreenPress(item, () => {
      event.preventDefault();
      const receipt = captureChange(item, change);
      if (!receipt) return Promise.resolve(false);
      return sendChange(change, receipt).then((accepted) => accepted && {
        destination: "same-view" as const,
        confirmed: () => {
          const anchor = visibleWorld(item.ownerDocument);
          return anchor != null && receipt.arrived(anchor);
        },
      });
    })) return;
    const receipt = pendingMoveRef.current;
    pendingMoveRef.current = undefined;
    if (receipt === undefined) void sendChange(change);
    else if (receipt.item === item) {
      event.preventDefault();
      void sendChange(change, receipt);
    }
  }
  function bindRemove(item: HTMLDivElement | null) {
    if (!item || remove === undefined || menu === undefined) return undefined;
    if (!standalone) return bindScreenControlVisit(item, reviewVisit);
    return suiteScreenReview(item, reviewVisit, () => {
      const receipt = captureChange(item, remove);
      if (!receipt) return Promise.resolve(undefined);
      return Promise.resolve({
        title: "Remove World Clock city",
        detail: `Remove ${city} from World Clock.`,
        perform: async (isApproved: () => Promise<boolean>) => {
          if (!(await isApproved()) || !(await sendChange(remove, receipt))) return "refused";
          return receipt.arrived;
        },
      });
    });
  }

  function moveItem(label: "Move up" | "Move down", move: MoveCity | undefined) {
    return (
      <MenuItem disabled={move === undefined} data-consequence="none"
        data-alpha-suite-control={standalone && move ? worldLayer : undefined}
        data-screen-press-receipt={standalone ? undefined : ""}
        ref={(item) => {
          if (!item || !move) return undefined;
          return standalone ? suiteScreenDestination(item, () => {
            const receipt = captureChange(item, move);
            pendingMoveRef.current = receipt;
            return receipt?.arrived;
          }, menu, "read") : bindScreenControlVisit(item, menu ?? false);
        }}
        onSelect={(event) => selectChange(event, move)}>
        {label === "Move up" ? <ArrowUp aria-hidden className="size-4.5" /> : <ArrowDown aria-hidden className="size-4.5" />}
        {label}
      </MenuItem>
    );
  }
  return (
    <Menu open={menu !== undefined} onOpenChange={onOpenChange}>
      <MenuTrigger asChild>
        <Button variant="ghost" size="icon" aria-label={`${city} options`} ref={bindTrigger}
          data-screen-label={standalone ? `City options in position ${index + 1}` : undefined}
          data-alpha-suite-control={standalone ? cityMenuLayer : undefined}
          data-screen-press-receipt={standalone ? undefined : ""}
          onPointerDown={(event) => {
            const button = event.currentTarget;
            claimScreenPress(button, () => {
              const arrived = captureOpen(button);
              if (!arrived) {
                event.preventDefault();
                return Promise.resolve(false);
              }
              return Promise.resolve(() => {
                const anchor = activeMenuRef.current;
                return anchor !== null && seeScreen(button.ownerDocument)?.root === anchor && arrived(anchor);
              });
            });
          }}>
          <Ellipsis aria-hidden className="size-4.5 text-muted-foreground" />
        </Button>
      </MenuTrigger>
      <MenuContent ref={activeMenuRef} aria-label="City options" className="min-w-44" data-alpha-suite-layer={cityMenuLayer} data-alpha-suite-describe="">
        {moveItem("Move up", up)}
        {moveItem("Move down", down)}
        <MenuItem destructive disabled={remove === undefined} ref={bindRemove} data-consequence="destructive"
          data-alpha-suite-control={standalone && remove !== undefined ? "" : undefined}
          data-screen-observe-only={standalone ? "" : undefined} data-screen-press-receipt={standalone ? undefined : ""}
          onSelect={(event) => selectChange(event, remove)}>
          <Trash2 aria-hidden className="size-4.5" />
          Remove
        </MenuItem>
      </MenuContent>
    </Menu>
  );
}

/** World Clock tab with local hero clock, pinned city cards, reordering, and city picker sheet. */
export function WorldClockTab({
  runtime,
  worldRef: sharedWorldRef,
  openingRef: sharedOpeningRef,
  selecting = false,
  selectedIds,
  onToggleSelect,
}: WorldClockTabProps) {
  const world = useWorld(runtime);
  const view = useClockView(runtime);
  const meta = useClockMeta(runtime);
  const minuteNow = useClockMinute(runtime);
  const localWorldRef = useRef<HTMLElement>(null);
  const localOpeningRef = useRef<CityPickerOpening | undefined>(undefined);
  const worldRef = sharedWorldRef ?? localWorldRef;
  const openingRef = sharedOpeningRef ?? localOpeningRef;

  const hostZone = localTimeZone();
  const cities = world.state?.cities ?? noCities;
  const hostRef = useMemo(
    () => (minuteNow > 0 ? hostClockReference(minuteNow, hostZone) : undefined),
    [minuteNow, hostZone],
  );

  const pickerOpen = view.state?.sheet.tag === "AddCity";
  const pinnedReadings = useMemo(
    () => readingsIn(cities.flatMap((cityId) => cityById(cityId)?.timeZone ?? []), minuteNow, meta.hour24, hostZone, hostRef),
    [cities, minuteNow, meta.hour24, hostZone, hostRef],
  );

  return (
    <section ref={worldRef} aria-label="World Clock" className="flex flex-col gap-3.5">
      <LocalHero runtime={runtime} hour24={meta.hour24} />

      {cities.length === 0 ? (
        <EmptyState icon={<Globe aria-hidden />} title="No cities" data-alpha-clock-no-cities="" />
      ) : (
        <div className="flex flex-col gap-2.5">
          {cities.map((cityId, index) => {
            const entry = cityById(cityId);
            if (!entry) return null;
            const reading = pinnedReadings.get(entry.timeZone);
            const prevId = index > 0 ? cities[index - 1] : undefined;
            const nextId = index + 1 < cities.length ? cities[index + 1] : undefined;
            const moveUp = prevId === undefined ? undefined : { type: "moveCity", cityId, onto: prevId, behind: false } as const;
            const moveDown = nextId === undefined ? undefined : { type: "moveCity", cityId, onto: nextId, behind: true } as const;
            const remove = { type: "removeCity", cityId } as const;
            const daytime = reading?.isDaytime ?? true;
            const tone = daytime ? "day" : "night";
            const checked = selectedIds?.has(entry.id) ?? false;
            return (
              <Card key={entry.id} data-alpha-clock-city={entry.id} data-alpha-suite-row="" className="rounded-tile border-0 bg-secondary px-4 py-3">
                <div className="flex items-center justify-between gap-3">
                  <div className="flex min-w-0 flex-1 items-center gap-3">
                    {selecting && (
                      <Checkbox
                        aria-label={`Select ${entry.city}`}
                        checked={checked}
                        onCheckedChange={() => onToggleSelect?.(entry.id)}
                      />
                    )}
                    <span
                      aria-label={daytime ? "Daytime" : "Nighttime"}
                      className={cn("flex size-9 shrink-0 items-center justify-center rounded-full", dayTone[tone])}
                    >
                      {daytime ? <Sun aria-hidden className="size-4.5" /> : <Moon aria-hidden className="size-4.5" />}
                    </span>
                    <div className="flex min-w-0 flex-1 flex-col">
                      <span className="truncate text-base font-semibold text-foreground">{entry.city}</span>
                      <span className="text-xs tabular-nums text-muted-foreground">
                        {reading ? `${reading.dayDelta} · ${reading.offsetLabel} · ${reading.zoneAbbr}` : entry.region}
                      </span>
                    </div>
                  </div>
                  <div className="flex shrink-0 items-center gap-1">
                    <div className="flex items-baseline gap-1">
                      <span className="text-2xl font-light tracking-tight tabular-nums text-foreground">{reading?.time ?? "--:--"}</span>
                      {reading?.period && <span className="text-xs font-medium text-muted-foreground">{reading.period}</span>}
                    </div>
                    {!selecting && (
                      <PinnedCityOptions runtime={runtime} city={entry.city} index={index} cities={cities} pane={worldRef}
                        up={moveUp && world.can(moveUp) ? moveUp : undefined} down={moveDown && world.can(moveDown) ? moveDown : undefined}
                        remove={world.can(remove) ? remove : undefined} />
                    )}
                  </div>
                </div>
              </Card>
            );
          })}
        </div>
      )}

      {pickerOpen && (
        <CityPicker runtime={runtime} cities={cities} minuteNow={minuteNow} hour24={meta.hour24} hostZone={hostZone} hostRef={hostRef}
          returnWorld={worldRef} openingRef={openingRef} />
      )}
    </section>
  );
}
