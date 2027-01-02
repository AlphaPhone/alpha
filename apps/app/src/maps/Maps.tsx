// spec/app/maps/index.md, "Story: Move between the screen's modes"; spec/app/maps/index.md, "Story: Search for a place"; spec/app/maps/index.md, "Story: Look at a place"; spec/app/maps/index.md, "Story: Get directions"; spec/app/maps/index.md, "Story: Navigate"; spec/app/maps/index.md, "Story: Use my location"; spec/app/maps/index.md, "Story: Let the agent help with Maps"; spec/app/maps/credits.md, "Story: See the map for what I am looking at"
import { Alert, cn, dockClearance, focusRing, glideBack, holdGlide, Input, type MapCamera, MapsChip, MapsPillButton, MapsPlaceRow, MapsRoundButton, MapsSearchBar, MapsSheet, mapsSheetLimit, MapsStatusCard, type MapStyle, MapView, type MapViewProps, Spinner, Toast, ToastRegion, useGlide } from "@repo/ui";
import { Effect, Exit } from "effect";
import { ArrowUpDown, Bike, Bus, Car, Check, ChevronLeft, Clock, Coffee, Dumbbell, ExternalLink, Footprints, Fuel, Globe, Info, Link, LocateFixed, Lock, type LucideIcon, Mail, MapPin, Navigation, Phone, RotateCw, Search, Share2, ShoppingCart, SquarePlus, Star, Utensils, X } from "lucide-react";
import { type CSSProperties, type PointerEvent, type ReactNode, type RefCallback, use, useCallback, useId, useMemo, useRef, useState, useSyncExternalStore } from "react";
import { openAccount } from "../account/profile.vibe";
import { bindScreenControlVisit, bindScreenFill, claimScreenPress, isScreenTargetProtected, layerVisit, mapsCreditsLayer, reportScreenPress, screenControlVisit, screenFieldEdit, screenFullyVisible, seeScreen } from "../assistant/screen-dom.ts";
import { sheetAtRest, suiteScreenDestination, suiteScreenRowAt } from "../assistant/suite-web-screen.ts";
import { Time } from "../runtime/index.vibe";
import { type Resident, shallow, type Shown } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import { AppBack, SharePanel } from "../shell/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { useMachine as useScreen } from "../../gen/app__maps.react.ts";
import { answering, canChooseRoute, canContinueDisclosure, canPickResult, canResize, canSearch, canUseMyLocation, chooseRoute as chooseRouteState, followsThePhone, goBack as backState, googleShown, mode, panPixels, pickResult as pickResultState, resize as resizeState, retryMap as retryMapState, saysOutsideCoverage, search as searchState } from "../../gen/app__maps.ts";
import type { CopyNotice, GuideNotice, Maps as State, SavedNotice, Sheet } from "../../gen/app__maps.ts";
import { Machine as ScreenMachine } from "../../gen/app__maps.effect.vibe";
import { useMachine as useCredits } from "../../gen/app__maps__credits.react.ts";
import { aheadLimit, breaksThePlane, cameraAim, coarserMaxZoom, coarsestMaxZoom, compassShown, framesAhead, fitPadding, followZoom, northUpAfterGuidance, placeZoom, resultsMaxZoom, ringAhead, routeMaxZoom } from "../../gen/app__maps__credits.ts";
import { Machine as CreditsMachine } from "../../gen/app__maps__credits.effect.vibe";
import { badgeOnly, holding, needsSettings, working } from "../../gen/app__maps__connection.ts";
import { offers } from "../../gen/app__maps__navigation.ts";
import type { Travel } from "../../gen/app__maps__navigation.ts";
import { allows } from "../../gen/kit__permission.ts";
import { hasRoom } from "../../gen/app__maps__places.ts";
import { useMachine as useCanvas } from "../../gen/app__shell__keyboard.react.ts";
import type { Canvas } from "../../gen/app__shell__keyboard.ts";
import { Atlas, type AtlasStore, type Coverage, type Seen, type Spot, type Way } from "./atlas.vibe";
import { degreesOf, normalizeLng, openingOf, pointIn, pointOf } from "./geometry.ts";
import { placeNumber } from "./handoff.ts";
import googleMaps from "./google-maps-attribution.svg";
import { liftOver } from "./lift.ts";
import { coverageOf, recenterShown, savedChoice, settled, tile, tileAhead } from "./maps.vibe";

const ways: ReadonlyArray<{ travel: Travel; label: string; icon: LucideIcon }> = [
  { travel: "Drive", label: "Drive", icon: Car }, { travel: "Transit", label: "Transit", icon: Bus }, { travel: "Walk", label: "Walk", icon: Footprints }, { travel: "Bicycle", label: "Bike", icon: Bike },
];

/** The kinds of place the search sheet offers before anything is typed, each searched for by its words. */
const kindsOfPlace = [
  { label: "Coffee", query: "coffee", icon: Coffee }, { label: "Food", query: "food", icon: Utensils }, { label: "Gas", query: "gas station", icon: Fuel },
  { label: "Pharmacy", query: "pharmacy", icon: SquarePlus }, { label: "Groceries", query: "groceries", icon: ShoppingCart }, { label: "Gym", query: "gym", icon: Dumbbell },
] as const satisfies ReadonlyArray<{ label: string; query: string; icon: LucideIcon }>;

const peekHeight = 250;
const searchHalfHeight = 520;
const sheetLimits: Record<Sheet, string> = {
  Peek: `min(${peekHeight}px, ${mapsSheetLimit} / 2)`,
  Half: `calc(${mapsSheetLimit} * 3 / 4)`,
  Full: mapsSheetLimit,
};
const searchHeights = { ...sheetLimits, Half: `min(${searchHalfHeight}px, ${sheetLimits.Half})` };
const sheetOrder: readonly Sheet[] = ["Peek", "Half", "Full"];
/** The highest the floating Recenter and map credits rise: clear of the status bar, search bar and chips beneath it. */
const floatCeiling = "calc(100% - var(--alpha-safe-top, 0px) - 176px)";
/** Vertical room needed above a raised sheet so floating controls stay clear of `floatCeiling` under Android insets and IME resize. */
const minFloatingClearance = 239;
/** Whether an open sheet reaches into `floatCeiling` at `visibleHeight`, requiring floating controls to yield. */
const sheetCrowdsFloating = (now: ReturnType<typeof mode>, sheet: Sheet, numericFloat: number, visibleHeight: number) =>
  (now === "Search" || now === "Place" || now === "Directions")
  && (sheet === "Full" || visibleHeight - numericFloat < minFloatingClearance);

/** The open map drawn where no provider is working, and outside the provider's coverage. */
const worldStyle = "https://tiles.openfreemap.org/styles/bright";
const worldDarkStyle = "https://tiles.openfreemap.org/styles/dark";

const notices: Record<SavedNotice, string> = {
  NoNotice: "",
  PlaceSaved: "Saved",
  PlaceRenamed: "Renamed",
  PlaceRemoved: "Removed",
  NotKept: "Couldn't update saved",
  PinNamed: "Name updated",
};

const told: Record<GuideNotice, string> = {
  Quiet: "",
  StoppedFromNotification: "Navigation stopped",
  PausedAway: "Navigation paused",
  AccountChanged: "Account changed",
  RerouteKept: "Keeping route",
};

const copies: Record<CopyNotice, string> = { Uncopied: "", NumberCopied: "Number copied", CopyFailed: "Couldn't copy" };

/** The recent search `typed` is, in any case, or `typed` itself. */
const recentOf = (recent: readonly string[], typed: string) => recent.find((query) => query.toLowerCase() === typed.toLowerCase()) ?? typed;

function searchEdit(state: State, text: string) {
  const trimmed = text.trim();
  if (!trimmed) return { type: "search", query: "", chars: 0 } as const;
  const query = pointIn(trimmed) === undefined ? recentOf(state.recent, trimmed) : "";
  return { type: "typeQuery", query, chars: query.length, now: untimed } as const;
}

/** Formats a duration in minutes, or hours and minutes past the hour. */
const minutes = (seconds: number) => {
  const whole = Math.max(1, Math.round(seconds / 60));
  return whole < 60 ? `${whole} min` : `${Math.floor(whole / 60)} h ${whole % 60} min`;
};
/** Formats a distance: feet and miles in the United States, else 5 m steps below 100 m, 10 m below 1 km, then 0.1 km. */
const phoneLocale = Intl.DateTimeFormat().resolvedOptions().locale;
const distance = (length: number, locale = phoneLocale) => {
  if (/^en-US\b/i.test(locale)) {
    const feet = length / 0.3048;
    return feet < 1000 ? `${Math.round(feet / 10) * 10} ft` : `${(length / 1609.344).toFixed(1)} mi`;
  }
  if (length < 100) return `${Math.max(0, Math.round(length / 5) * 5)} m`;
  return length < 1000 ? `${Math.round(length / 10) * 10} m` : `${(length / 1000).toFixed(1)} km`;
};
/** How far apart two points are along the earth, in meters. */
const apart = (a: { lat: number; lng: number }, b: { lat: number; lng: number }) => {
  const r = Math.PI / 180;
  const h = Math.sin(((a.lat - b.lat) * r) / 2) ** 2 + Math.cos(a.lat * r) * Math.cos(b.lat * r) * Math.sin(((a.lng - b.lng) * r) / 2) ** 2;
  return 2 * 6_371_000 * Math.asin(Math.sqrt(h));
};

/** How a place is named on screen: a dropped pin, named by its coordinates, is "Selected location". */
const shown = (name: string) => (pointIn(name) === undefined ? name : "Selected location");

/** The name the owner gave the pin on the card before saving it, or none. */
const pinNameOf = (state: State) => (state.place !== 0 && state.place === state.pin ? state.pinName : "");

/** A place's title: a pin not yet saved is the name the owner gave it, else "Dropped pin". */
const titleOf = (spot: Spot, kept: Kept | undefined, state: State) =>
  kept === undefined && pinNameOf(state) !== "" ? pinNameOf(state) : kept === undefined && spot.id === "" && pointIn(spot.name) !== undefined ? "Dropped pin" : shown(kept?.name ?? spot.name);

/** What Maps reads of the canvas: whether the launcher frames it, and how tall it shows above the keyboard. */
const canvasOf = (canvas: Canvas | undefined) => ({ launcher: canvas?.launcher ?? false, visible: canvas?.visible ?? Number.POSITIVE_INFINITY });

/** What the owner last typed into the search field, and the query Maps held when they typed it. */
interface Field { readonly text: string; readonly query: string }
/** The search field's text: the owner's, unless Maps has since searched something else, such as a query another app handed over. */
const fieldText = (field: Field, query: string) =>
  query === field.query || query === "" || query === field.text.trim() ? field.text : query;

const degreeLines = new WeakMap<Way, ReadonlyArray<ReturnType<typeof degreesOf>>>();
/** A route's line in degrees, made once per route, so the map redraws the line only when the route changes. */
function lineOf(way: Way): ReadonlyArray<ReturnType<typeof degreesOf>> {
  const known = degreeLines.get(way);
  if (known !== undefined) return known;
  const line = way.line.map(degreesOf);
  degreeLines.set(way, line);
  return line;
}

const worldMap: MapStyle = { kind: "vector", url: worldStyle, darkUrl: worldDarkStyle };

/** 24px stroke icon of each manoeuvre a provider names; a step with none goes straight on. */
const manoeuvres: Record<string, string> = {
  depart: "M12 20V4M6 10l6-6 6 6", continue: "M12 20V4M6 10l6-6 6 6",
  "slight-left": "M15 21v-7L8 7M8 13V7h6", left: "M18 21v-8a3 3 0 0 0-3-3H5M9 6l-4 4 4 4", "sharp-left": "M17 21V8L7 18M7 12v6h6",
  "slight-right": "M9 21v-7l7-7M16 13V7h-6", right: "M6 21v-8a3 3 0 0 1 3-3h10M15 6l4 4-4 4", "sharp-right": "M7 21V8l10 10M17 12v6h-6",
  "keep-left": "M15 21v-6c0-2-1-3-3-5L8 6M8 11V6h5", "keep-right": "M9 21v-6c0-2 1-3 3-5l4-4M16 11V6h-5",
  "u-turn": "M8 21V9a4 4 0 0 1 8 0v5M13 11l3 3 3-3", roundabout: "M12 21v-5M12 16a4 4 0 1 1 4-4M16 12V6M13 9l3-3 3 3",
  arrive: "M20 10c0 6-8 11-8 11S4 16 4 10a8 8 0 1 1 16 0zM15 10a3 3 0 1 1-6 0a3 3 0 1 1 6 0z",
};

/** The icon of a navigation manoeuvre. */
function Manoeuvre({ maneuver, className }: { maneuver: string | undefined; className: string }) {
  return (
    <svg aria-hidden viewBox="0 0 24 24" className={cn("shrink-0 fill-none stroke-current stroke-2", className)} strokeLinecap="round" strokeLinejoin="round">
      <path d={manoeuvres[maneuver ?? "continue"] ?? manoeuvres.continue} />
    </svg>
  );
}

/** The status card clears the search field or the route controls above it. */
const statusTop: Record<string, string> = {
  Browse: "top-[calc(var(--alpha-safe-top)+--spacing(32.5))] in-data-[alpha-launcher]:top-[calc(max(--spacing(11),var(--alpha-safe-top))+--spacing(32.5))]",
  Search: "top-[calc(var(--alpha-safe-top)+--spacing(21.5))] in-data-[alpha-launcher]:top-[calc(max(--spacing(11),var(--alpha-safe-top))+--spacing(21.5))]",
  Place: "top-[calc(var(--alpha-safe-top)+--spacing(21))] in-data-[alpha-launcher]:top-[calc(max(--spacing(11),var(--alpha-safe-top))+--spacing(21))]",
  Directions: "top-[calc(var(--alpha-safe-top)+--spacing(58))] in-data-[alpha-launcher]:top-[calc(max(--spacing(11),var(--alpha-safe-top))+--spacing(47))]",
  Navigating: "top-[calc(var(--alpha-safe-top)+--spacing(47))] in-data-[alpha-launcher]:top-[calc(max(--spacing(11),var(--alpha-safe-top))+--spacing(47))]",
};

// spec/app/maps/connection.md, "A wait Cloud names holds every Maps request back until it ends: a rate limit for at most a day, a spent allowance for at most 400 days, and any other wait one minute"
/** What the owner reads while Cloud's wait holds Maps: Alpha's sentence around Cloud's number. */
function waitNotice(wait: State["link"]["wait"], held: number): string {
  if (wait === "AllowanceSpent") {
    const days = Math.max(1, Math.ceil(held / 86_400));
    return `Maps limit reached · resets in ${days}d`;
  }
  if (wait === "RateLimited") {
    const minutes = Math.max(1, Math.ceil(held / 60));
    return `Limit reached · retry in ${minutes}m`;
  }
  return "Limit reached · retry later";
}

// spec/app/maps/index.md, "The card shares the place or the arrival time, opens its website, or opens it in the phone's maps app"
/** The line under a place's name: its provider's most specific category, or what kind of place of the phone it is, or none. */
function subtitleOf(spot: Spot, saved: boolean): string | undefined {
  if (saved) return "Saved";
  if (spot.category !== "") return spot.category;
  if (spot.providerId === "" && spot.id === "") return "Selected location";
  return undefined;
}

// spec/app/maps/credits.md, "The camera goes to what the owner picked, on every map"
/** Where the camera goes for `state`, named so the map applies each aim once. */
function cameraOf(state: State, seen: Seen, store: AtlasStore, following: boolean, recentered: number, bottom: number, launcher: boolean): MapCamera {
  const now = mode(state);
  if (now === "Navigating" && !following) return { kind: "keep" };
  const way = now === "Directions" || now === "Navigating" ? store.way(state.trip.route, state.chosen) : undefined;
  const spot = store.spot(state.place);
  const results = state.place === 0 && state.search.status === "Loaded" ? seen.results.slice(0, state.results) : [];
  const aim = cameraAim(following, way !== undefined, true, spot !== undefined, true, true, results.length);
  if (aim === "FollowPhone" && seen.here !== undefined) return { kind: "follow", key: `here:${seen.here.at.lat}:${seen.here.at.lng}:${recentered}`, at: degreesOf(seen.here.at) };
  if (aim === "FitRoute" && way !== undefined) return { kind: "fit", key: `route:${state.trip.route}:${state.chosen}`, points: lineOf(way), maxZoom: routeMaxZoom, bottom };
  if (aim === "CenterOnPlace" && spot !== undefined) return { kind: "centre", key: `place:${state.place}`, at: degreesOf(spot.at), zoom: placeZoom, lift: liftOver(bottom, launcher) };
  if (aim === "FitResults") {
    const points = results.flatMap((place) => store.spot(place)?.at ?? []).map(degreesOf);
    return { kind: "fit", key: `results:${state.search.ticket}`, points, maxZoom: resultsMaxZoom, bottom };
  }
  if (aim === "KeepCamera" && way === undefined && spot === undefined && seen.here !== undefined && seen.showings > 0) {
    return { kind: "centre", key: `me:${seen.showings}`, at: degreesOf(seen.here.at), zoom: placeZoom };
  }
  return northUpAfterGuidance(state.trip.journey > 0, following) ? { kind: "northUp", key: `north:${state.trip.journey}` } : { kind: "keep" };
}

type Screen = ReturnType<typeof useScreen>;
/** A saved place with what the atlas knows of it. */
interface Kept { place: number; name: string; spot: Spot; pick: ReturnType<typeof savedChoice> }

/** Sends `event` when the screen takes it. */
const offer = (screen: Screen, event: Parameters<Screen["send"]>[0]) => (screen.can(event) ? () => void screen.send(event) : undefined);

type SheetResizeFrame =
  | { readonly layer: "maps-place" | "maps-search"; readonly runtime: MapsRuntime; readonly state: State }
  | { readonly layer: "maps-directions"; readonly mount: DirectionsMount };

/** Shared accessible drag-and-tap handle for Maps sheets. */
function SheetGrabber({ screen, sheet, label, resizeFrame }: {
  screen: Screen; sheet: Sheet; label: string; resizeFrame?: SheetResizeFrame | undefined;
}) {
  const { can, send } = screen;
  const dragRef = useRef<{ readonly began: number; readonly from: number } | undefined>(undefined);
  const nextSheet = sheetOrder[(sheetOrder.indexOf(sheet) + 1) % sheetOrder.length] ?? "Half";
  const canStep = can({ type: "resize", sheet: nextSheet });
  const resizeTo = (target: Sheet) => {
    if (can({ type: "resize", sheet: target })) void send({ type: "resize", sheet: target });
  };
  const sheetOf = (event: PointerEvent<HTMLButtonElement>) => event.currentTarget.closest("section");
  const follow = (event: PointerEvent<HTMLButtonElement>) => {
    const drag = dragRef.current;
    const sheet = sheetOf(event);
    if (drag !== undefined && sheet !== null) sheet.style.translate = `0 ${drag.from + event.clientY - drag.began}px`;
  };
  const letGo = (event: PointerEvent<HTMLButtonElement>) => {
    const sheet = sheetOf(event);
    if (sheet !== null) glideBack(sheet);
  };
  const endDrag = (event: PointerEvent<HTMLButtonElement>) => {
    const drag = dragRef.current;
    dragRef.current = undefined;
    if (drag === undefined) return;
    letGo(event);
    const delta = event.clientY - drag.began;
    const idx = sheetOrder.indexOf(sheet);
    const higher = sheetOrder[idx + 1];
    const lower = sheetOrder[idx - 1];
    if (delta < -28 && higher !== undefined) resizeTo(higher);
    else if (delta > 28 && lower !== undefined) resizeTo(lower);
  };
  return (
    <button
      type="button"
      aria-label={label}
      disabled={!canStep}
      data-alpha-suite-control={canStep ? resizeFrame?.layer : undefined}
      ref={canStep && resizeFrame !== undefined
        ? (button) => bindSheetResize(button, resizeFrame, nextSheet, () => dragRef.current === undefined) : undefined}
      onClick={() => resizeTo(nextSheet)}
      onPointerDown={(event) => {
        const sheet = sheetOf(event);
        dragRef.current = { began: event.clientY, from: sheet === null ? 0 : holdGlide(sheet) };
        try { event.currentTarget.setPointerCapture(event.pointerId); } catch { return; }
      }}
      onPointerMove={follow}
      onPointerUp={endDrag}
      onPointerCancel={(event) => { dragRef.current = undefined; letGo(event); }}
      onLostPointerCapture={(event) => { dragRef.current = undefined; letGo(event); }}
      className={cn(focusRing, "flex min-h-11 w-full shrink-0 touch-none items-center justify-center rounded-t-sheet")}
    >
      <span aria-hidden className="h-1 w-10 rounded-full bg-muted-foreground/40" />
    </button>
  );
}

/** A control floating over the map above the sheet, gliding with it when the sheet moves. */
function Floating({ at, className, style, children }: { at: number; className: string; style: CSSProperties; children: ReactNode }) {
  return <div ref={useGlide(at)} className={className} style={style}>{children}</div>;
}

function savedPlaces(state: State, store: AtlasStore) {
  const saved: Kept[] = state.saved.flatMap((entry) => {
    const found = store.spot(entry.place);
    return found === undefined ? [] : [{ ...entry, spot: found, pick: savedChoice(state, store, entry.place, found) }];
  });
  return { saved, kept: saved.find((entry) => entry.place === state.place) };
}

/** The pins on the map: the results shown while searching, else the place open, if any. */
function pinsOf(store: AtlasStore, seen: Seen, searching: boolean, results: number, place: number) {
  const shownPins = searching ? seen.results.slice(0, results) : place !== 0 ? [place] : [];
  return shownPins.flatMap((one) => {
    const found = store.spot(one);
    return found === undefined ? [] : [{ key: String(one), label: found.name, chosen: one === place, at: degreesOf(found.at) }];
  });
}

type MapsRuntime = Shown<ScreenMachine | CreditsMachine | Atlas | Resident>["runtime"];

// spec/app/maps/credits.md, "Under the provider's map lies the same map one zoom coarser, so a part still loading shows coarser instead of blank"; spec/app/maps/credits.md, "Under both lies the map two zooms coarser, reaching further past the view for a long drag or a zoom out"; spec/app/maps/credits.md, "By the owner's choice, the map asks ahead for the tiles it is about to show"
/** What Maps hands its map, each kept the same value while Maps renders for anything else, such as a key typed into Search. */
function useMapInputs(runtime: MapsRuntime, { state, can, send }: Screen, store: AtlasStore, seen: Seen) {
  const searching = state !== undefined && mode(state) === "Search";
  const results = state?.results ?? 0;
  const place = state?.place ?? 0;
  const coverage = state === undefined ? undefined : coverageOf(state, store);
  const tiles = coverage?.available ? coverage.tiles : undefined;
  const basemap = state?.link.basemap;
  const style = useMemo<MapStyle>(
    () => basemap === "Cloud" && tiles !== undefined
      ? { kind: "raster", tileSize: tiles.tileSize, minZoom: tiles.minZoom, maxZoom: tiles.maxZoom, coarseMaxZoom: coarserMaxZoom(tiles.minZoom, tiles.maxZoom), coarsestMaxZoom: coarsestMaxZoom(tiles.minZoom, tiles.maxZoom), tile: (z, x, y, signal) => runtime.runPromise(tile(z, x, y, signal)),
          ahead: { frames: framesAhead, limit: aheadLimit, ring: ringAhead, tile: (z, x, y) => void runtime.runPromise(tileAhead(z, x, y)) } }
      : worldMap,
    [basemap, tiles, runtime],
  );
  const here = useMemo(() => seen.here === undefined ? undefined : degreesOf(seen.here.at), [seen.here]);
  const opening = useMemo(
    () => (seen.view === undefined && here !== undefined ? { at: here, zoom: placeZoom } : openingOf(seen.view, style.kind)),
    [seen.view, here, style.kind],
  );
  const pins = useMemo(() => pinsOf(store, seen, searching, results, place), [store, seen, searching, results, place]);
  const following = state !== undefined && followsThePhone(state) && seen.here !== undefined;
  const compass = useCallback((bearing: number, pitch: number) => compassShown(bearing, pitch, following), [following]);
  const mapEvents = useMemo(() => {
    const sent = (event: Parameters<typeof send>[0]) => { if (can(event)) void send(event); };
    const lift = () => sent({ type: "liftPress" });
    return {
      onReady: (plane) => sent({ type: "reportMap", plane, ok: true }),
      onTrouble: (plane, trouble) => {
        if (breaksThePlane(trouble.styleLoaded, trouble.tileError, trouble.cancelled)) sent({ type: "reportMap", plane, ok: false });
      },
      onPin: (key) => sent({ type: "pickResult", place: Number(key) }),
      onPress: (at) => sent({ type: "pressMap", lat: Math.round(at.lat * 1e6), lng: Math.round(normalizeLng(at.lng) * 1e6), now: untimed }),
      onPressMove: (pixels) => { if (pixels > panPixels) lift(); },
      onPressEnd: lift,
      onSettled: (view) => void runtime.runPromise(settled(view)),
      onDragged: () => sent({ type: "panMap" }),
      onMenu: (at) => sent({ type: "menuPin", lat: Math.round(at.lat * 1e6), lng: Math.round(normalizeLng(at.lng) * 1e6) }),
    } satisfies Partial<MapViewProps>;
  }, [runtime, can, send]);
  return { pins, here, following, compass, mapEvents, style, opening, coverage, tiles };
}

function mapsFloatLayout(now: ReturnType<typeof mode>, state: State, spot: Spot | undefined, alternativeCount: number) {
  const cardHeight = now === "Place"
    ? (state.sheet === "Full" ? mapsSheetLimit : state.sheet === "Peek" ? peekHeight : (spot?.phone === undefined ? 400 : 452))
    : now === "Directions"
      ? (state.sheet === "Full" ? mapsSheetLimit : state.sheet === "Peek" ? peekHeight : 300 + 50 * alternativeCount)
      : 0;
  const numericFloat = now === "Search" ? (state.sheet === "Peek" ? peekHeight : searchHalfHeight) : typeof cardHeight === "number" && cardHeight > 0 ? cardHeight : 110;
  return { cardHeight, numericFloat, floatBottom: numericFloat + 14 };
}

function spotInsideCoverage(spot: Spot | undefined, coverage: Coverage | undefined): boolean {
  return spot === undefined || !coverage?.available || coverage.regions.some(({ bounds: [west, south, east, north] }) => {
    const at = degreesOf(spot.at);
    const lng = normalizeLng(at.lng);
    return lng >= west && lng <= east && at.lat >= south && at.lat <= north;
  });
}

/**
 * Maps: the map with its credits, the search and its results, a place's card, its directions and guidance along them,
 * the saved places and the agent's questions. Each control is offered exactly when its event is.
 * @model spec/app/maps/index.md
 */
export function Maps({ runtime, alpha }: Shown<ScreenMachine | CreditsMachine | Atlas | Resident>) {
  const screen = useScreen(runtime);
  const credits = useCredits(runtime);
  const standalone = use(StandaloneView) === "Maps";
  const store = runtime.runSync(Atlas);
  const seen = useSyncExternalStore(store.subscribe, store.snapshot, store.snapshot);
  const [field, setField] = useState<Field>({ text: "", query: "" });
  const [recentered, setRecentered] = useState(0);
  const { launcher, visible } = useCanvas(alpha.runtime, canvasOf, shallow).state;
  const { state, can, send } = screen;
  const recenterRef = useRef<(() => void) | undefined>(undefined);
  const recenter = useRecenterSource(standalone ? state : undefined, credits.state, seen, field);
  const searchOwner = useMemo(() => ({ account: state?.link.account, session: state?.link.session }), [state?.link.account, state?.link.session]);
  const setTyped = (text: string) => setField({ text, query: state?.query ?? "" });
  const { pins, here, following, compass, mapEvents, style, opening, coverage, tiles } = useMapInputs(runtime, screen, store, seen);
  if (screen.cause) return <Alert variant="destructive" className="m-4">Couldn't open Maps</Alert>;
  const info = credits.state;
  if (!state || !info) return null;
  const typed = fieldText(field, state.query);
  const now = mode(state);
  const spot: Spot | undefined = store.spot(state.place);
  const way = store.way(state.trip.route, state.chosen);
  const googleMapMissing = state.link.google && tiles === undefined;
  const { saved, kept } = savedPlaces(state, store);
  const submit = () => {
    const at = pointIn(typed);
    if (at !== undefined && can({ type: "pinAt", lat: at.lat, lng: at.lng })) return void send({ type: "pinAt", lat: at.lat, lng: at.lng });
    const query = recentOf(state.recent, typed.trim());
    if (can({ type: "search", query, chars: query.length })) void send({ type: "search", query, chars: query.length });
  };
  const typing = (text: string) => {
    setTyped(text);
    const event = searchEdit(state, text);
    if (can(event)) void send(event);
  };
  // spec/app/maps/index.md, "Story: Search for a place"
  const clear = () => typing("");
  // spec/app/maps/index.md, "Story: Search for a place": the field's Clear on a place leaves it for an empty search
  const clearPlace = () => {
    setTyped("");
    void send({ type: "goBack" }).then(() => send({ type: "search", query: "", chars: 0 }));
  };
  const alternatives = seen.ways.get(state.trip.route) ?? [];
  const { cardHeight, numericFloat, floatBottom } = mapsFloatLayout(now, state, spot, alternatives.length);
  const goBack = offer(screen, { type: "goBack" });
  const back = info.infoOpen && credits.can({ type: "closeInfo" })
    ? () => void credits.send({ type: "closeInfo" })
    : goBack;
  const opened = offer(screen, { type: "openSearch" });
  const openSearch = opened && (() => { setTyped(""); opened(); });
  const leave = back && (() => { if (now === "Search") setTyped(""); back(); });
  const placeName = spot === undefined ? "" : titleOf(spot, kept, state);
  const inside = spotInsideCoverage(spot, coverage);
  const retryMap = offer(screen, { type: "retryMap" });
  const refused = now === "Browse" && needsSettings(state.link);
  const myLocation = offer(screen, { type: "useMyLocation" });
  const needsLocationOwner = !allows(state.link.location);
  // spec/app/maps/index.md, "Maps opens without the disclosure, and the owner's tap for their location shows it": Recenter stays whenever Maps is neither guiding nor showing directions, and does nothing while Maps is locating or Android's prompt is open
  const locate = () => {
    const requested = recenterRef.current;
    recenterRef.current = undefined;
    if (requested) requested();
    else myLocation?.();
  };
  const disclosing = can({ type: "continueDisclosure" }) && now !== "Navigating";
  const thinRetry = standalone && retryMap && !googleMapMissing && !info.infoOpen && ordinaryBrowse(state);
  const searchRuntime = !info.infoOpen && ordinarySearch(state) ? runtime : undefined;
  const thinClear = standalone && searchRuntime && typed !== ""
    ? { layer: "maps-search" as const, ref: (button: HTMLButtonElement | null) => bindClearSearch(button, runtime, state, typed) } : undefined;
  const placeReturnLayer = disclosing || info.infoOpen || holding(state.link) || state.waitingProvider
    || state.question !== "NoQuestion" || state.explaining || state.fromEvent !== 0
    ? undefined : state.searching ? "maps-search" : "maps-browse";
  const placeVisit = spot === undefined || (placeReturnLayer === undefined && !(now === "Place" && info.infoOpen)) ? undefined : mapPlaceVisit(state);
  const placeExit = standalone && placeReturnLayer && placeVisit && ordinaryPlaceResize(state)
    ? { layer: placeReturnLayer, ref: (button: HTMLButtonElement | null) => bindPlaceExit(button, runtime, state) } as const : undefined;
  const directionsOnScreen = now === "Directions" && placeVisit !== undefined;
  const settledDirections = directionsOnScreen && state.trip.plan.status !== "Loading";
  const guidanceOnScreen = standalone && placeReturnLayer !== undefined && way !== undefined && !state.trip.away && !state.handedOver && !state.link.prompting
    && ((state.trip.guidance === "Going" && state.link.locator === "Guide") || (state.trip.guidance === "Arrived" && state.link.locator === "Nobody"));
  const backToPlace = directionsOnScreen && goBack !== undefined && mode(backState(state).state) === "Place" ? placeVisit : undefined;
  const hideFloatingForSheet = sheetCrowdsFloating(now, state.sheet, numericFloat, visible);
  const backToEvent = (now === "Browse" || now === "Search" || now === "Place") && can({ type: "returnToEvent" });
  const showSaved = now === "Browse" && saved.length > 0;
  const retryConnect = state.link.coverage.status === "Failed" && !holding(state.link) && can({ type: "connect" });
  const signedOut = state.link.known && state.link.account === 0;
  // spec/app/maps/index.md, "Story: Use my location": every state Maps reports stands in one card under the search field.
  const said: string[] = [
    ...(disclosing ? ["Maps uses your location for positioning and routing. Your agent isn't told your location."] : []),
    ...(state.link.unoffered ? ["Maps unavailable"] : []),
    ...(retryMap ? ["Map render failed"] : []),
    ...(refused ? ["Location permission needed"] : []),
    ...(state.link.coverage.status === "Failed" && !holding(state.link) ? ["Maps unreachable"] : []),
    ...(holding(state.link) ? [waitNotice(state.link.wait, state.link.held)] : []),
    ...(signedOut ? ["Sign in required"] : []),
    ...(state.missedFix ? ["No location fix"] : []),
    ...(!state.keepable ? ["Couldn't load saved places"] : []),
    ...(now === "Place" && coverage?.available && saysOutsideCoverage(state, inside) ? [`Outside ${coverage.sources.data} coverage`] : []),
    ...(now === "Search" && state.search.status === "Failed" && !holding(state.link) ? ["Search failed"] : []),
    ...(state.guideNotice === "Quiet" ? [] : [told[state.guideNotice]]),
    ...(state.notice === "NoNotice" ? [] : [notices[state.notice]]),
  ];
  const statusActions: ReactNode[] = [
    disclosing && <MapsPillButton key="continue" className="text-sm font-normal" onClick={() => void send({ type: "continueDisclosure" })}>Continue</MapsPillButton>,
    signedOut && <MapsPillButton key="signIn" className="text-sm font-normal" onClick={() => void alpha.runtime.runPromise(openAccount("Inbox"))}>Sign in</MapsPillButton>,
    (retryMap || refused) && myLocation && <MapsPillButton key="here" className="text-sm font-normal" data-screen-withheld={needsLocationOwner ? "" : undefined} onClick={myLocation}>My location</MapsPillButton>,
    retryMap && <MapsPillButton key="map" tone="fill" aria-label="Retry map" data-alpha-suite-control={thinRetry ? "maps-browse" : undefined}
      ref={thinRetry ? (button) => bindMapRetry(button, runtime, state) : undefined}
      className="gap-1.5 px-3 text-sm font-normal [&_svg]:size-4.5" onClick={retryMap}><RotateCw aria-hidden />Retry</MapsPillButton>,
    retryConnect && <MapsPillButton key="connect" tone="fill" className="gap-1.5 px-3 text-sm font-normal [&_svg]:size-4.5" onClick={() => void send({ type: "connect" })}><RotateCw aria-hidden />Retry</MapsPillButton>,
  ].filter(Boolean);
  const compactSignInCard = signedOut && !disclosing && said.length === 1 && statusActions.length === 1;
  const clockNow = runtime.runSync(Effect.flatMap(Time, (t) => t.latest()));
  return (
    <section aria-label="Maps" data-alpha-subview="maps" data-alpha-suite-layer={directionsOnScreen ? "maps-directions" : !disclosing ? now === "Browse" ? "maps-browse" : now === "Search" ? "maps-search" : undefined : undefined}
      data-alpha-suite-describe={directionsOnScreen ? "" : undefined} data-alpha-maps-place-visit={directionsOnScreen ? placeVisit : undefined} className="relative isolate flex flex-1 flex-col overflow-clip">
      {googleMapMissing ? (
        <div role="status" className="absolute inset-0 grid place-items-center bg-background p-6 text-center text-sm text-muted-foreground">
          The Google map is missing.
        </div>
      ) : (
        <>
          <MapView
            className="absolute inset-0 h-full rounded-none"
            zoomControls={false}
            followZoom={followZoom}
            fitPadding={fitPadding}
            opening={opening}
            compassBottom={now === "Navigating" ? 198 : floatBottom + 60}
            label={spot === undefined ? "Map" : `Map of ${placeName}`}
            surface={state.link.plane}
            style={style}
            pins={pins}
            here={here}
            line={(now === "Directions" || now === "Navigating") && way !== undefined ? lineOf(way) : undefined}
            camera={cameraOf(state, seen, store, following, recentered, floatBottom, launcher)}
            compass={compass}
            {...mapEvents}
          />
          <div
            aria-hidden
            data-maps-status-scrim=""
            className="pointer-events-none absolute inset-x-0 top-0 z-10 h-[calc(var(--alpha-safe-top)+--spacing(7))] bg-linear-to-b from-background/90 from-55% via-background/50 via-78% to-transparent"
          />
        </>
      )}

      {(now === "Browse" || now === "Search" || now === "Place") && (
        <MapsSearchBar
          className="absolute inset-x-3 top-[calc(var(--alpha-safe-top)+--spacing(2))] z-10 in-data-[alpha-launcher]:top-[calc(max(--spacing(11),var(--alpha-safe-top))+--spacing(2))]"
          leading={now === "Browse" && <AppBack alpha={alpha} standaloneHide />}
          lead={now === "Browse" ? "search" : "back"}
          onLead={now === "Browse" ? openSearch : leave}
          thinLead={!standalone ? undefined : now === "Browse" && openSearch
            ? { layer: "maps-search", ref: (button) => bindOpenSearch(button, runtime, state) }
            : now === "Search" ? { layer: "maps-browse" } : placeExit}
          aria-label="Search Maps"
          data-screen-value-withheld=""
          data-alpha-suite-control={now === "Search" || (now === "Browse" && openSearch && !info.infoOpen && !disclosing) ? "" : undefined}
          placeholder="Search"
          maxLength={300}
          // spec/app/maps/index.md, "Story: Look at a place": a place's field holds the query or stays empty under "Search", never the place's name, which the card's title carries
          value={now === "Place" || now === "Search" ? typed : ""}
          readOnly={now === "Place"}
          ref={(input) => {
            if (!input) return;
            const release = bindScreenControlVisit(input, searchOwner);
            const unbind = now === "Browse" ? bindBrowseSearch(input, runtime, state, setTyped) : undefined;
            return () => { unbind?.(); release(); };
          }}
          onFocus={openSearch}
          onChange={(event) => typing(event.target.value)}
          onSubmit={submit}
          onClear={typed === "" ? undefined : now === "Search" ? clear : now === "Place" && back ? clearPlace : undefined}
          thinClear={thinClear}
        />
      )}
      {(now === "Directions" || now === "Navigating") && (
        <div data-host-chrome="" className={cn("absolute top-[var(--alpha-safe-top)] left-3 z-10 in-data-[alpha-launcher]:hidden [&_button]:size-11", now === "Navigating" && "[&_button]:rounded-full [&_button]:bg-background")}><AppBack alpha={alpha} /></div>
      )}

      {(backToEvent || showSaved) && (
        <div className="pointer-events-none absolute inset-x-0 top-[calc(var(--alpha-safe-top)+--spacing(17.5))] z-10 flex items-start gap-2 px-3 in-data-[alpha-launcher]:top-[calc(max(--spacing(11),var(--alpha-safe-top))+--spacing(17.5))]">
          {backToEvent && (
            <button type="button" aria-label="Back to event" onClick={() => void send({ type: "returnToEvent" })}
              className={cn(focusRing, "pointer-events-auto flex h-10 shrink-0 items-center gap-1 rounded-full bg-background pr-3.5 pl-2 text-sm font-semibold shadow-float ring-1 ring-border active:bg-accent dark:shadow-float-dark [&_svg]:size-4.5")}>
              <ChevronLeft aria-hidden />Event
            </button>
          )}
          {showSaved && (
            <nav data-screen-withheld="" aria-label="Saved places" className="pointer-events-auto flex min-w-0 flex-1 touch-pan-x gap-2 overflow-x-auto pb-2.5 [scrollbar-width:none]">
              {saved.map((entry) => (
                <MapsChip key={entry.place} label={shown(entry.name)} icon={<MapPin />} disabled={!can(entry.pick)} onClick={offer(screen, entry.pick)} />
              ))}
            </nav>
          )}
        </div>
      )}

      {now === "Directions" && spot !== undefined && <DirectionsCard key={`${state.link.account}:${state.place}:${state.startPlace}`} screen={screen} state={state} seen={seen} store={store} spot={spot} kept={kept} saved={saved} back={back} locate={myLocation} onScreen={settledDirections} backVisit={backToPlace} />}
      {now === "Navigating" && spot !== undefined && (
        <>
          <GuidanceHeader state={state} seen={seen} spot={spot} kept={kept} way={way} onScreen={guidanceOnScreen} />
          <GuidanceFooter screen={screen} state={state} seen={seen} way={way} clockNow={clockNow} />
        </>
      )}

      {said.length > 0 && (
        <MapsStatusCard role={disclosing ? "dialog" : "status"} aria-label={disclosing ? "Location" : "Maps status"} data-screen-withheld-view={disclosing ? "" : undefined}
          className={cn(
            "absolute inset-x-5 max-h-[calc(100%-240px)] overflow-y-auto shadow-float dark:shadow-float-dark",
            compactSignInCard && "flex-row items-center justify-between gap-3 py-2.5 pr-2.5 pl-4 [&>div]:mt-0",
            disclosing ? "z-dialog" : "z-10",
            statusTop[now],
          )}
          text={said.map((line, index) => <span key={line} className={cn("block", index > 0 && "mt-1.5")}>{line}</span>)}
          actions={statusActions.length > 0 ? statusActions : undefined} />
      )}

      {now !== "Navigating" && now !== "Directions" && !hideFloatingForSheet && (
        <Floating at={floatBottom} className="absolute right-4 z-10 flex" style={{ bottom: `min(${floatBottom}px, ${floatCeiling})` }}>
          <MapsRoundButton tone="float" size="md" aria-label="Recenter" data-screen-withheld={needsLocationOwner ? "" : undefined}
            data-screen-fully-visible={recenter ? "" : undefined} data-alpha-suite-control={recenter?.layer}
            ref={recenter ? (button) => bindRecenter(button, runtime, store, recenter, (request) => { recenterRef.current = request; }) : undefined}
            onClick={locate}><LocateFixed /></MapsRoundButton>
        </Floating>
      )}
      {now === "Navigating" && can({ type: "recenter" }) && (
        <MapsRoundButton tone="night" size="xl" aria-label="Recenter" className="absolute right-4 bottom-34 z-10" onClick={() => { setRecentered((n) => n + 1); void send({ type: "recenter" }); }}><LocateFixed /></MapsRoundButton>
      )}
      {now !== "Navigating" && !hideFloatingForSheet && (
        <MapCreditsBar runtime={runtime} state={state} credits={credits} info={info} style={style} coverage={coverage} floatBottom={floatBottom} standalone={standalone} />
      )}

      {state.copyNotice !== "Uncopied" && <ToastRegion><Toast>{copies[state.copyNotice]}</Toast></ToastRegion>}

      {now === "Search" && <SearchSheet screen={screen} state={state} seen={seen} store={store} saved={saved} height={searchHeights[state.sheet]}
        onRecent={setTyped} typed={typed} runtime={searchRuntime} standalone={standalone} />}
      {now === "Place" && spot !== undefined && <PlaceSheet key={`${state.link.account}:${state.place}`}
        screen={screen} state={state} spot={spot} kept={kept} height={cardHeight} back={back} outside={saysOutsideCoverage(state, inside)}
        returnLayer={placeReturnLayer} visit={placeVisit} thinRuntime={standalone ? runtime : undefined} exit={placeExit?.ref} />}
      {now === "Directions" && <DirectionsSheet screen={screen} state={state} store={store} way={way} alternatives={alternatives} height={cardHeight} onScreen={settledDirections} thinRuntime={standalone ? runtime : undefined} />}
    </section>
  );
}

/** Floating map attribution badge and credits disclosure dialog. */
function MapCreditsBar({ runtime, state, credits, info, style, coverage, floatBottom, standalone }: {
  runtime: MapsRuntime; state: State; credits: ReturnType<typeof useCredits>; info: NonNullable<ReturnType<typeof useCredits>["state"]>;
  style: MapStyle; coverage: Coverage | undefined; floatBottom: number; standalone: boolean;
}) {
  const creditsPanelId = useId();
  const drawn = info.drawn && info.plane === state.link.plane && state.link.surface === "Drawn";
  const infoShown = drawn && !badgeOnly(state.link) && coverage?.available === true;
  const source = infoShown ? mapCreditsSource(state, standalone) : undefined;
  const creditsLayer = source !== undefined && info.infoOpen ? mapsCreditsLayer : undefined;
  const thinCredits = standalone ? source : undefined;
  const launcherCredits = !standalone && source !== undefined;
  const visit = useMemo(() => ({ source: source?.visit, open: info.infoOpen }), [source?.visit, info.infoOpen]);
  const toggleCredits = (button: HTMLButtonElement) => {
    const open = info.infoOpen;
    const destination = launcherCredits ? mapCreditsDestination(button, runtime, source, open) : undefined;
    if (launcherCredits && !destination && claimScreenPress(button, () => Promise.resolve(false))) return;
    const moved = credits.send({ type: open ? "closeInfo" : "openInfo" });
    if (!launcherCredits) { void moved; return; }
    reportScreenPress(button, moved.then((result) => destination !== undefined && Exit.isSuccess(result) && (() => {
      const screen = seeScreen(button.ownerDocument);
      if (screen?.root === undefined) return false;
      const anchor = open ? screen.root.querySelector(`[data-alpha-suite-layer="${source.layer}"]`) : screen.root;
      return anchor !== null && destination(anchor);
    })));
  };
  return (
    <Floating at={floatBottom} className="pointer-events-none absolute right-21 left-4 z-10 flex items-center gap-2 text-xs leading-tight text-muted-foreground" style={{ bottom: `min(${floatBottom}px, ${floatCeiling})` }}>
      {badgeOnly(state.link)
        ? drawn && (credits.can({ type: "openInfo" }) || info.infoOpen) && (
          <button
            type="button"
            aria-label="Google Maps"
            aria-expanded={info.infoOpen}
            aria-controls={info.infoOpen ? creditsPanelId : undefined}
            className={cn(focusRing, "pointer-events-auto inline-flex min-h-11 items-center rounded-full bg-background/90 px-3 shadow-sm")}
            onClick={() => void credits.send({ type: info.infoOpen ? "closeInfo" : "openInfo" })}
          >
            <img src={googleMaps} alt="Google Maps" width={98} height={18} className="dark:invert" />
          </button>
        )
        : (
          <span data-screen-withheld="" className="pointer-events-auto min-w-0 max-w-full rounded-xl bg-background/90 px-2.5 py-1.5 wrap-anywhere shadow-credit ring-1 ring-border/60 backdrop-blur-sm dark:shadow-credit-dark [&_a]:font-medium [&_a]:text-foreground/80 [&_a]:no-underline [&_a]:hover:underline [&_a]:focus-visible:underline">
            {style.kind === "raster"
              ? coverage?.available ? coverage.attribution : null
              : <><a href="https://openfreemap.org/" target="_blank" rel="noopener noreferrer">OpenFreeMap</a> · <a href="https://www.openmaptiles.org/" target="_blank" rel="noopener noreferrer">© OpenMapTiles</a> · <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener noreferrer">© OpenStreetMap</a>{coverage?.available && coverage.attribution !== "" && ` · ${coverage.attribution}`}</>}
          </span>
        )}
      {infoShown && (credits.can({ type: "openInfo" }) || info.infoOpen) && (
        <div data-alpha-suite-layer={creditsLayer} data-alpha-suite-describe={creditsLayer === undefined ? undefined : ""}
          className="pointer-events-auto relative -order-1 shrink-0">
          <MapsRoundButton tone="float" size="md" aria-label="Map credits" aria-expanded={info.infoOpen}
            data-screen-withheld={mode(state) === "Place" && source === undefined ? "" : undefined}
            data-screen-fully-visible={source?.layer === "maps-place" ? "" : undefined}
            aria-controls={info.infoOpen ? creditsPanelId : undefined}
            data-alpha-suite-control={thinCredits ? info.infoOpen ? thinCredits.layer : mapsCreditsLayer : undefined}
            data-screen-press-receipt={launcherCredits ? "" : undefined}
            ref={thinCredits ? (button) => bindMapCredits(button, runtime, thinCredits, info.infoOpen)
              : launcherCredits ? (button) => button ? bindScreenControlVisit(button, visit) : undefined : undefined}
            onClick={(event) => toggleCredits(event.currentTarget)}><Info className="size-5" /></MapsRoundButton>
          {info.infoOpen && (
            <div id={creditsPanelId} role="dialog" aria-label="Map credits" data-screen-withheld={creditsLayer === undefined ? undefined : ""}
              className="absolute bottom-[calc(100%+10px)] left-0 z-dialog grid max-h-60 w-[min(300px,calc(100vw-32px))] gap-2.5 overflow-y-auto rounded-xl bg-background px-4 py-3.5 text-sm leading-snug wrap-anywhere text-foreground shadow-float ring-1 ring-border dark:shadow-float-dark">
              <p className="flex items-center gap-2"><Lock aria-hidden className="size-4 shrink-0" />Routes share selected points</p>
              <p>{`${coverage.disclosure.recipients.map((r) => `${r.name} (${r.operator})`).join(", ")} receive searches and route points through Alpha Cloud, which keeps only the kind of each request and its result.`}</p>
              {info.copyrightShown && <p className="text-xs text-muted-foreground">{info.copyright}</p>}
            </div>
          )}
        </div>
      )}
      {drawn && badgeOnly(state.link) && info.infoOpen && (
        <div
          id={creditsPanelId}
          role="dialog"
          aria-label="Map credits"
          className="pointer-events-auto absolute bottom-[calc(100%+8px)] left-0 z-dialog grid max-h-56 w-[min(272px,calc(100vw-32px))] gap-2 overflow-y-auto rounded-xl bg-background/95 px-3.5 py-3 text-xs leading-snug wrap-anywhere text-foreground shadow-float ring-1 ring-border backdrop-blur-sm dark:shadow-float-dark"
        >
          <div className="flex items-start justify-between gap-2">
            <p className="min-w-0 text-muted-foreground">{info.copyrightShown ? info.copyright : coverage?.available ? coverage.attribution : ""}</p>
            <button
              type="button"
              aria-label="Close map credits"
              onClick={() => void credits.send({ type: "closeInfo" })}
              className={cn(focusRing, "-mt-1 -mr-1 inline-flex size-7 shrink-0 items-center justify-center rounded-full text-muted-foreground hover:bg-muted/70 hover:text-foreground")}
            >
              <X aria-hidden className="size-3.5" />
            </button>
          </div>
          {coverage?.available && <p className="flex items-center gap-1.5 text-muted-foreground"><Lock aria-hidden className="size-3.5 shrink-0" />Routes share selected points</p>}
        </div>
      )}
    </Floating>
  );
}

function ordinaryMaps(state: State, location: "idle" | "idle-or-quiet" = "idle"): boolean {
  const quietFix = location === "idle-or-quiet" && state.link.locator === "Finder" && state.quiet;
  return state.link.known && (state.link.locator === "Nobody" || quietFix) && !holding(state.link)
    && !canContinueDisclosure(state) && !state.explaining && !state.handedOver && state.fromEvent === 0 && state.question === "NoQuestion";
}

function ordinarySearch(state: State): boolean {
  return ordinaryMaps(state, state.query === "" ? "idle-or-quiet" : "idle") && canSearch(state, "", 0);
}

function ordinaryBrowse(state: State): boolean {
  return ordinaryMaps(state) && mode(state) === "Browse" && state.link.coverage.status !== "Loading";
}

function ordinaryPlaceResize(state: State): boolean {
  return ordinaryMaps(state, "idle-or-quiet") && mode(state) === "Place" && !state.renaming && !state.waitingProvider;
}

const mapSurfaceVisit = ({ link }: State) => JSON.stringify([link.account, link.basemap, link.coverage.ticket, link.coverage.status, link.plane]);

function readMapScreen(runtime: MapsRuntime) {
  return runtime.runSync(Effect.all([
    Effect.flatMap(ScreenMachine, (machine) => machine.get()), Effect.flatMap(CreditsMachine, (machine) => machine.get()),
  ]));
}

// spec/app/maps/connection.md, "Retry draws a broken map again on a new surface"
function bindMapRetry(button: HTMLButtonElement | null, runtime: MapsRuntime, state: State) {
  if (button === null) return undefined;
  const visit = mapSurfaceVisit(state);
  return suiteScreenDestination(button, () => {
    const root = button.closest("[data-alpha-suite-layer='maps-browse']");
    const map = root?.querySelector('[role="application"][aria-label="Map"]');
    const [before, info] = readMapScreen(runtime);
    if (!root || !map || info.infoOpen || !ordinaryBrowse(before) || before.link.surface !== "Broken"
      || mapSurfaceVisit(before) !== visit) return undefined;
    const expected = mapSurfaceVisit(retryMapState(before).state);
    const oldCanvas = map.querySelector("canvas.maplibregl-canvas");
    return (anchor) => {
      const [after, credits] = readMapScreen(runtime);
      const canvas = map.querySelector<HTMLCanvasElement>("canvas.maplibregl-canvas");
      return anchor === root && root.contains(map) && !button.isConnected && !credits.infoOpen
        && ordinaryBrowse(after) && mapSurfaceVisit(after) === expected && after.link.surface === "Drawn"
        && !oldCanvas?.isConnected && canvas !== null && canvas !== oldCanvas
        && canvas.width > 0 && canvas.height > 0 && canvas.getClientRects().length > 0;
    };
  }, visit, "read");
}

const searchVisit = (state: State) => JSON.stringify([state.link.account, state.search.ticket, state.search.status, state.types, state.sheet]);
const mapSearchVisit = (state: State) => JSON.stringify([mapSurfaceVisit(state), state.search.ticket, state.types, state.sheet]);
const mapPlaceVisit = (state: State) => JSON.stringify([state.link.account, state.place, state.details.ticket]);

// spec/app/maps/index.md, "Story: Search for a place"
function bindBrowseSearch(input: HTMLInputElement, runtime: MapsRuntime, state: State, setTyped: (text: string) => void) {
  if (input === input.ownerDocument.activeElement) input.blur();
  return bindScreenFill(input, (text) => {
    const root = input.closest<HTMLElement>("[data-alpha-suite-layer='maps-browse']");
    if (!root || text.length > input.maxLength || /[\p{Cc}\p{Cs}\u2028\u2029]/u.test(text)) return undefined;
    const visit = layerVisit(root);
    const owner = screenControlVisit(input);
    const edit = screenFieldEdit(input);
    const current = () => root.isConnected && root.contains(input) && !input.readOnly && !input.disabled
      && !isScreenTargetProtected(input) && screenFieldEdit(input) === edit && screenControlVisit(input) === owner && !root.querySelector("[role='dialog']");
    const [before, info] = readMapScreen(runtime);
    if (visit === undefined || info.infoOpen || mode(before) !== "Browse" || searchVisit(before) !== searchVisit(state)
      || !current() || input.value !== "" || !screenFullyVisible(input)) return undefined;
    const event = searchEdit(before, text);
    const unchanged = () => current() && input.value === "" && (layerVisit(root) === visit || layerVisit(root) === visit + 1);
    let accepted = false;
    return {
      destinationLayer: "maps-search", waitForReadback: true,
      apply: () => {
        setTyped("");
        void runtime.runPromiseExit(Effect.flatMap(ScreenMachine, (machine) => Effect.flatMap(
          machine.send({ type: "openSearch" }, (live) => live === before && unchanged()),
          (opened) => machine.send(event, (live) => live === opened.state && unchanged()),
        ))).then((result) => {
          if (!Exit.isSuccess(result) || !unchanged()) return;
          accepted = true;
          setTyped(text);
        });
      },
      confirmed: () => {
        const sheet = root.querySelector<HTMLElement>("section[aria-label='Search results']");
        if (!accepted || !current() || layerVisit(root) !== visit + 1 || input.value !== text || !sheet || !sheetAtRest(root, sheet)) return false;
        const [after, credits] = readMapScreen(runtime);
        return !credits.infoOpen && mode(after) === "Search" && after.link.account === before.link.account && after.sheet === "Half"
          && after.types === before.types + Number(event.type === "typeQuery")
          && (event.type === "typeQuery" ? after.typing === event.query : after.query === "");
      },
    };
  });
}

// spec/app/maps/index.md, "Story: Search for a place"
function bindOpenSearch(button: HTMLButtonElement | null, runtime: MapsRuntime, state: State) {
  if (button === null) return undefined;
  const source = searchVisit(state);
  return suiteScreenDestination(button, () => {
    const root = button.closest<HTMLElement>("[data-alpha-suite-layer='maps-browse']");
    const input = button.form?.querySelector<HTMLInputElement>("input[type='search']");
    const [before, info] = readMapScreen(runtime);
    if (!root || !input || !root.contains(input) || info.infoOpen || mode(before) !== "Browse" || searchVisit(before) !== source) return undefined;
    return (anchor) => {
      const pane = root.querySelector<HTMLElement>("section[aria-label='Search results']");
      const [after, credits] = readMapScreen(runtime);
      return anchor === root && root.contains(input) && input.value === "" && !credits.infoOpen
        && mode(after) === "Search" && after.sheet === "Half" && after.link.account === before.link.account
        && after.search.ticket === before.search.ticket && pane !== null && sheetAtRest(root, pane);
    };
  }, source, "layout");
}

type MapSurfaceSource = { readonly layer: "maps-browse" | "maps-search"; readonly visit: string };
type MapCreditsSource = MapSurfaceSource | { readonly layer: "maps-place"; readonly visit: string };

function mapCreditsSource(state: State, standalone: boolean): MapCreditsSource | undefined {
  if (ordinaryBrowse(state)) return { layer: "maps-browse", visit: mapSurfaceVisit(state) };
  if (ordinaryPlaceResize(state) && !state.restricted) return { layer: "maps-place", visit: placeResizeVisit(state) };
  if (!standalone || !ordinarySearch(state)) return undefined;
  return { layer: "maps-search", visit: mapSearchVisit(state) };
}

// spec/app/maps/credits.md, "The credits panel opens from the badge or the information button of a drawn surface"
function bindMapCredits(button: HTMLButtonElement | null, runtime: MapsRuntime, source: MapCreditsSource, open: boolean) {
  if (button === null) return undefined;
  return suiteScreenDestination(button, () => mapCreditsDestination(button, runtime, source, open), `${source.visit}/${open}`);
}

function mapCreditsDestination(button: HTMLButtonElement, runtime: MapsRuntime, source: MapCreditsSource, open: boolean) {
  const place = source.layer === "maps-place";
  const root = button.closest<HTMLElement>(place ? "section[aria-label='Maps']" : `[data-alpha-suite-layer='${source.layer}']`);
  const holder = button.parentElement;
  const canvas = root?.querySelector("canvas.maplibregl-canvas");
  if (!root || !holder || !canvas) return undefined;
  const card = place ? root.querySelector<HTMLElement>(":scope > section[aria-label='Place details']") : null;
  const search = source.layer === "maps-search";
  const field = search ? root.querySelector<HTMLInputElement>("input[type='search']") : null;
  const sheet = search ? root.querySelector("[aria-label='Search results']") : null;
  const query = field?.value;
  const panel = () => holder.querySelector("[role='dialog'][aria-label='Map credits']");
  const before = panel();
  const current = (shown: boolean) => {
    const [map, credits] = readMapScreen(runtime);
    const body = panel();
    const currentSource = mapCreditsSource(map, search);
    return currentSource?.layer === source.layer && currentSource.visit === source.visit && map.link.surface === "Drawn"
      && (!place || (card !== null && card.dataset.alphaMapsPlaceVisit === mapPlaceVisit(map) && sheetAtRest(root, card)
        && (shown || (card.dataset.alphaSuiteLayer === "maps-place" && visiblePlaceClose(card)))))
      && (!search || (field !== null && sheet !== null && root.contains(field) && root.contains(sheet) && field.value === query))
      && credits.drawn && credits.plane === map.link.plane && credits.infoOpen === shown
      && button.getAttribute("aria-expanded") === String(shown) && (shown
        ? body !== null && button.getAttribute("aria-controls") === body.id
        : body === null && !button.hasAttribute("aria-controls"));
  };
  if (!current(open)) return undefined;
  return (anchor: Element) => root.contains(canvas) && holder.contains(button) && current(!open)
    && (open ? anchor === (card ?? root) && !before?.isConnected : anchor === holder && (panel()?.getClientRects().length ?? 0) > 0);
}

function visiblePlaceClose(card: Element): boolean {
  const close = card.querySelector<HTMLButtonElement>("button[aria-label='Close place'][data-alpha-suite-control]");
  return close !== null && !close.disabled && !isScreenTargetProtected(close) && screenFullyVisible(close);
}

function bindClearSearch(button: HTMLButtonElement | null, runtime: Shown<ScreenMachine | CreditsMachine | Atlas | Resident>["runtime"], state: State, typed: string) {
  if (button === null) return undefined;
  const current = () => readMapScreen(runtime);
  return suiteScreenDestination(button, () => {
    const root = button.closest("[data-alpha-suite-layer='maps-search']");
    const input = button.closest("form")?.querySelector<HTMLInputElement>("input[type='search']");
    const sheet = root?.querySelector("[aria-label='Search results']");
    const [before, info] = current();
    if (!root || !input || !sheet || input.value !== typed || !root.contains(input) || info.infoOpen
      || !ordinarySearch(before) || searchVisit(before) !== searchVisit(state) || before.query !== state.query) return undefined;
    const expected = searchState(before, "", 0).state;
    return (anchor) => {
      if (anchor !== root || button.isConnected || !root.contains(input) || input.value !== "" || !root.contains(sheet)
        || !sheet.querySelector("[aria-label='Kinds of place']")) return false;
      const [after, credits] = current();
      return !credits.infoOpen && ordinarySearch(after) && searchVisit(after) === searchVisit(expected)
        && after.query === "" && after.results === 0 && !after.waitingProvider && !after.pausing;
    };
  }, searchVisit(state));
}

function settledSearch(state: State) {
  return ordinarySearch(state) && working(state.link) && !state.pausing && !state.waitingProvider
    && !state.pressing && !state.pinning;
}

function placeKindVisit(state: State) {
  return settledSearch(state) && state.query === "" && state.search.status === "Idle" ? mapSearchVisit(state) : undefined;
}

type RecenterSource = MapSurfaceSource & Pick<Seen, "view" | "showings" | "here"> & { readonly session: number };

function recenterVisit(state: State) {
  if (state.link.locator !== "Nobody" || !canUseMyLocation(state) || !allows(state.link.location) || state.link.surface !== "Drawn"
    || state.pressing || state.pinning || state.pausing || state.waitingProvider || state.owedLocate || state.results !== 0
    || (!ordinaryBrowse(state) && (state.sheet !== "Peek" || placeKindVisit(state) === undefined))) return undefined;
  return JSON.stringify([mode(state), mapSearchVisit(state), state.link.location.grant]);
}

function useRecenterSource(state: State | undefined, credits: ReturnType<typeof useCredits>["state"], seen: Seen, field: Field) {
  const visit = state && credits?.drawn && !credits.infoOpen && credits.plane === state.link.plane
    && (!state.searching || fieldText(field, state.query) === "") ? recenterVisit(state) : undefined;
  const layer = state?.searching ? "maps-search" : "maps-browse";
  const session = state?.link.session;
  const { view, showings, here } = seen;
  return useMemo<RecenterSource | undefined>(() => visit === undefined || session === undefined ? undefined
    : { layer, visit, session, view, showings, here }, [layer, visit, session, view, showings, here]);
}

function visibleMapCentre(canvas: HTMLCanvasElement) {
  const box = canvas.getBoundingClientRect();
  const x = box.left + box.width / 2;
  const y = box.top + box.height / 2;
  return canvas.width > 0 && canvas.height > 0 && canvas.ownerDocument.elementFromPoint(x, y) === canvas ? { x, y } : undefined;
}

// spec/app/maps/index.md, "Story: Use my location"
function bindRecenter(button: HTMLButtonElement | null, runtime: MapsRuntime, store: AtlasStore, source: RecenterSource,
  prepare: (request: () => void) => void) {
  if (!button) return undefined;
  const unbind = bindScreenControlVisit(button, source);
  const clear = suiteScreenDestination(button, () => {
    const root = button.closest(`[data-alpha-suite-layer='${source.layer}']`);
    const map = root?.querySelector('[role="application"][aria-label="Map"]');
    const canvas = map?.querySelector<HTMLCanvasElement>("canvas.maplibregl-canvas");
    const input = root?.querySelector<HTMLInputElement>("input[type='search']");
    const sheet = root?.querySelector("[aria-label='Search results']");
    if (!root || !map || !canvas || !input) return undefined;
    const mounted = () => button.ownerDocument.visibilityState === "visible" && root.contains(button)
      && !button.disabled && screenFullyVisible(button) && !isScreenTargetProtected(button)
      && root.getAttribute("data-alpha-suite-layer") === source.layer && root.contains(map) && map.contains(canvas)
      && root.querySelector("[role='dialog']") === null && root.contains(input) && input.value === ""
      && (source.layer === "maps-search" ? !!sheet && root.contains(sheet) : sheet === null);
    const current = (state: State) => {
      const seen = store.snapshot();
      return recenterVisit(state) === source.visit && state.link.session === source.session && screenControlVisit(button) === source
        && seen.view === source.view && seen.showings === source.showings && seen.here === source.here
        && mounted() && visibleMapCentre(canvas) !== undefined;
    };
    const [before, info] = readMapScreen(runtime);
    if (info.infoOpen || !info.drawn || info.plane !== before.link.plane || !current(before)) return undefined;
    let session: number | undefined;
    prepare(() => {
      void runtime.runPromiseExit(recenterShown(current)).then((result) => {
        if (Exit.isSuccess(result)) session = result.value;
      });
    });
    return (anchor) => {
      if (session === undefined || anchor !== root || !mounted()) return false;
      const [after, credits] = readMapScreen(runtime);
      const { view, showings, here } = store.snapshot();
      if (after.link.session !== session || after.missedFix || recenterVisit(after) !== source.visit
        || credits.infoOpen || !credits.drawn || credits.plane !== after.link.plane
        || showings !== source.showings + 1 || !here || here === source.here || !view || view === source.view || view.zoom !== placeZoom) return false;
      const centre = visibleMapCentre(canvas);
      const at = pointOf({ latitude: view.centre.lat, longitude: view.centre.lng });
      const dot = map.querySelector("[role='img'][aria-label='Your location']");
      if (!centre || !dot || !screenFullyVisible(dot) || here.at.lat !== at.lat || here.at.lng !== at.lng) return false;
      const box = dot.getBoundingClientRect();
      return Math.hypot(centre.x - box.left - box.width / 2, centre.y - box.top - box.height / 2) <= 1;
    };
  }, source, "read");
  return () => { clear(); unbind(); };
}

function bindPlaceKind(button: HTMLButtonElement | null, runtime: MapsRuntime, visit: string, query: (typeof kindsOfPlace)[number]["query"]) {
  if (button === null) return undefined;
  return suiteScreenDestination(button, () => {
    const root = button.closest("[data-alpha-suite-layer='maps-search']");
    const input = root?.querySelector<HTMLInputElement>("input[type='search']");
    const sheet = button.closest("[aria-label='Search results']");
    const [before, info] = readMapScreen(runtime);
    if (!root || !input || !sheet || !root.contains(sheet) || input.value !== "" || info.infoOpen
      || placeKindVisit(before) !== visit || !canSearch(before, query, query.length)) return undefined;
    const expected = mapSearchVisit(searchState(before, query, query.length).state);
    return (anchor) => {
      if (anchor !== root || button.isConnected || !root.contains(input) || input.value !== query || !root.contains(sheet)) return false;
      const [after, credits] = readMapScreen(runtime);
      return !credits.infoOpen && settledSearch(after) && mapSearchVisit(after) === expected && answering(after, query);
    };
  }, visit, "layout");
}

type ResultList = {
  readonly runtime: MapsRuntime; readonly store: AtlasStore; readonly visit: string;
  readonly typed: string; readonly results: Seen["results"]; readonly standalone: boolean;
};
type ResultRow = { readonly place: number; readonly spot: Spot; readonly index: number };

function resultVisit(state: State, typed: string, store: AtlasStore, results: Seen["results"]) {
  const query = typed.trim();
  if (!settledSearch(state) || state.search.status !== "Loaded" || query === "" || pointIn(query) !== undefined
    || recentOf(state.recent, query) !== state.query || state.results !== results.length
    || results.length === 0 || results.length > 10 || new Set(results).size !== results.length) return undefined;
  const coverage = coverageOf(state, store);
  return coverage?.available && results.every((place) => {
    const spot = store.spot(place);
    return spot !== undefined && spot.providerId === coverage.providerId && spot.id !== "" && canPickResult(state, place);
  }) ? mapSearchVisit(state) : undefined;
}

// spec/app/maps/index.md, "A result opens its place"
function captureResult(button: HTMLButtonElement, source: ResultList & ResultRow) {
  const { runtime, store, visit, typed, results, place, spot, index } = source;
  const root = button.closest<HTMLElement>("[data-alpha-suite-layer='maps-search']");
  const input = root?.querySelector<HTMLInputElement>("input[type='search']");
  const sheet = button.closest("[aria-label='Search results']");
  if (!root || !input || !sheet) return undefined;
  const current = (state: State) => root.contains(input) && root.contains(sheet) && input.value === typed
    && sheet.contains(button) && !button.disabled && !isScreenTargetProtected(button) && suiteScreenRowAt(sheet, button, index)
    && (source.standalone || screenControlVisit(button) === source)
    && store.snapshot().results === results && results[index] === place && store.spot(place) === spot
    && resultVisit(state, typed, store, results) === visit && root.querySelector("[role='dialog']") === null;
  const [before, info] = readMapScreen(runtime);
  if (info.infoOpen || !current(before)) return undefined;
  const expected = pickResultState(before, place);
  let accepted = false;
  return {
    root,
    async open() {
      const result = await runtime.runPromiseExit(Effect.flatMap(ScreenMachine, (machine) => machine.send({ type: "pickResult", place }, current)));
      accepted = Exit.isSuccess(result);
      return accepted;
    },
    arrived(anchor: Element) {
      if (!accepted || sheet.isConnected || !root.contains(anchor) || !(anchor instanceof HTMLElement) || !sheetAtRest(root, anchor)) return false;
      const back = anchor.querySelector<HTMLButtonElement>("button[aria-label='Close place'][data-alpha-suite-control='maps-search']");
      const [after, credits] = readMapScreen(runtime);
      const currentSpot = store.spot(place);
      return !credits.infoOpen && ordinaryPlaceResize(after) && !after.restricted && after.place === expected.place
        && after.review.revision === expected.review.revision && mapSearchVisit(after) === mapSearchVisit(expected)
        && store.snapshot().results === results && currentSpot?.providerId === spot.providerId && currentSpot.id === spot.id
        && anchor.getAttribute("data-alpha-maps-place-visit") === mapPlaceVisit(after)
        && back !== null && !back.disabled && !isScreenTargetProtected(back) && screenFullyVisible(back);
    },
  };
}

function bindResult(button: HTMLButtonElement | null, source: ResultList & ResultRow, prepare: (press: () => void) => void) {
  if (button === null) return undefined;
  if (!source.standalone) return bindScreenControlVisit(button, source);
  return suiteScreenDestination(button, () => {
    const capture = captureResult(button, source);
    if (!capture) return undefined;
    prepare(() => { void capture.open(); });
    return (anchor) => capture.arrived(anchor);
  }, source, "read");
}

function SearchResult({ screen, here, list, place, spot, index }: ResultRow & {
  screen: Screen; here: Seen["here"]; list: ResultList | undefined;
}) {
  const source = useMemo(() => list && { ...list, place, spot, index }, [list, place, spot, index]);
  const preparedRef = useRef<(() => void) | undefined>(undefined);
  const pick = { type: "pickResult", place } as const;
  return (
    <MapsPlaceRow aria-label={spot.name} name={shown(spot.name)} icon={<MapPin />} disabled={!screen.can(pick)}
      detail={[here === undefined ? "" : distance(apart(degreesOf(here.at), degreesOf(spot.at))), spot.address ?? "Selected location"].filter(Boolean).join(" · ")}
      data-story='spec/app/maps/index.md, "Story: Search for a place"' data-quint="pickResult"
      data-screen-withheld={source ? undefined : ""} data-screen-value-withheld="" data-screen-fully-visible={source ? "" : undefined}
      data-alpha-suite-row={source ? "" : undefined} data-alpha-suite-control={source?.standalone ? "maps-place" : undefined}
      data-screen-press-receipt={source && !source.standalone ? "" : undefined}
      data-screen-label={source ? `Open result in position ${index + 1}` : undefined}
      ref={source ? (button) => bindResult(button, source, (press) => { preparedRef.current = press; }) : undefined}
      onClick={(event) => {
        const press = event.isTrusted ? undefined : preparedRef.current;
        preparedRef.current = undefined;
        if (press) return press();
        const button = event.currentTarget;
        if (claimScreenPress(button, async () => {
          if (!source || source.standalone) return false;
          const capture = captureResult(button, source);
          if (!capture || !await capture.open()) return false;
          return { destination: "same-view", confirmed: () => {
            const front = seeScreen(button.ownerDocument)?.root;
            const card = capture.root.querySelector("[data-alpha-suite-layer='maps-place']");
            return front !== undefined && front.contains(capture.root) && card !== null && capture.arrived(card);
          } };
        })) return;
        void screen.send(pick);
      }} />
  );
}

/** The search sheet: the recent searches and saved places before typing, then the places found. */
function SearchSheet({ screen, state, seen, store, saved, height, onRecent, typed, runtime, standalone }: {
  screen: Screen; state: State; seen: Seen; store: AtlasStore; saved: Kept[]; height: number | string;
  onRecent: (query: string) => void; typed: string; runtime: MapsRuntime | undefined; standalone: boolean;
}) {
  const { can, send } = screen;
  const thinRuntime = standalone ? runtime : undefined;
  const visit = thinRuntime && typed === "" ? placeKindVisit(state) : undefined;
  const loaded = runtime ? resultVisit(state, typed, store, seen.results) : undefined;
  const list = useMemo(() => runtime && loaded !== undefined
    ? { runtime, store, visit: loaded, typed, results: seen.results, standalone } : undefined,
  [runtime, store, loaded, typed, seen.results, standalone]);
  const nextSheet = sheetOrder[(sheetOrder.indexOf(state.sheet) + 1) % sheetOrder.length] ?? "Half";
  const grabLabel = nextSheet === "Full" ? "Raise the search" : nextSheet === "Half" ? "Show half the search" : "Lower the search";
  return (
    <MapsSheet aria-label="Search results" height={height} className="z-sheet" data-alpha-suite-ready={thinRuntime === undefined ? undefined : state.sheet}>
      <SheetGrabber screen={screen} sheet={state.sheet} label={grabLabel}
        resizeFrame={thinRuntime === undefined ? undefined : { layer: "maps-search", runtime: thinRuntime, state }} />
      <div data-screen-scrollport={visit || list ? "" : undefined} className={cn("min-h-0 flex-1 touch-pan-y overflow-y-auto", dockClearance)}>
        {state.search.status === "Loading" && <Spinner className="mx-5 my-2" label="Searching" />}
        {state.query === "" && (
          <nav aria-label="Kinds of place" className="flex flex-wrap gap-2 px-5 pt-1 pb-3.5">
            {kindsOfPlace.map(({ label, query, icon: Icon }) => (
              <MapsChip key={query} tone="fill" label={label} icon={<Icon />} disabled={!can({ type: "search", query, chars: query.length })}
                data-story='spec/app/maps/index.md, "Story: Search for a place"' data-quint="search"
                data-screen-fully-visible={visit === undefined ? undefined : ""} data-alpha-suite-control={visit === undefined ? undefined : "maps-search"}
                ref={thinRuntime && visit !== undefined ? (button) => bindPlaceKind(button, thinRuntime, visit, query) : undefined}
                onClick={() => { onRecent(query); void send({ type: "search", query, chars: query.length }); }} />
            ))}
          </nav>
        )}
        {state.query === "" && state.recent.length > 0 && (
          <div>
            <div className="flex items-center justify-between pr-3 pl-5">
              <span className="text-meta font-semibold text-muted-foreground">Recent</span>
              {can({ type: "clearRecent" }) && <button type="button" aria-label="Clear recent searches" data-consequence="destructive" className={cn(focusRing, "min-h-12 rounded-md px-2 text-sm font-semibold text-primary")} onClick={() => void send({ type: "clearRecent" })}>Clear</button>}
            </div>
            {state.recent.map((query) => (
              <button key={query} type="button" data-screen-withheld="" aria-label={`Search ${query}`} disabled={!can({ type: "search", query, chars: query.length })}
                className={cn(focusRing, "flex min-h-12 w-full items-center gap-3.5 px-5 py-1 text-left active:bg-accent")}
                onClick={() => { onRecent(query); void send({ type: "search", query, chars: query.length }); }}>
                <Clock aria-hidden className="size-5 shrink-0 text-muted-foreground" /><span className="truncate text-md">{query}</span>
              </button>
            ))}
          </div>
        )}
        {state.query === "" && saved.map((entry) => (
          <MapsPlaceRow key={entry.place} data-screen-withheld="" aria-label={entry.name} name={shown(entry.name)} icon={<MapPin />}
            disabled={!can(entry.pick)} onClick={() => void send(entry.pick)} />
        ))}
        {seen.results.slice(0, state.results).map((place, index) => {
          const spot = store.spot(place);
          return spot && <SearchResult key={place} screen={screen} here={seen.here} list={list} place={place} spot={spot} index={index} />;
        })}
        {state.search.status === "Loaded" && state.results === 0 && (
          <div role="status" className="flex flex-col items-center gap-2.5 px-5 pt-4.5 pb-1.5 text-muted-foreground">
            <Search aria-hidden className="size-7" /><span className="text-base">No places</span>
          </div>
        )}
      </div>
    </MapsSheet>
  );
}

/** The share panel's rows over a place: Email, the phone's share sheet, Copy link. */
const sharedFromThePanel = [
  { kind: "EmailPlace", label: "Email", Icon: Mail },
  { kind: "SharePlace", label: "Share", Icon: Share2 },
  { kind: "CopyLink", label: "Copy link", Icon: Link },
] as const;

function bindPlaceNavigation(button: HTMLButtonElement | null, source: "maps-place" | "maps-directions", destination: "maps-place" | "maps-directions", visit: string | undefined) {
  if (button === null || visit === undefined) return undefined;
  return suiteScreenDestination(button, () => {
    const from = button.closest("[data-alpha-suite-layer]");
    if (from?.getAttribute("data-alpha-suite-layer") !== source || from.getAttribute("data-alpha-maps-place-visit") !== visit) return undefined;
    const root = from.closest<HTMLElement>("section[aria-label='Maps']");
    return (anchor) => anchor.getAttribute("data-alpha-suite-layer") === destination
      && anchor.getAttribute("data-alpha-maps-place-visit") === visit
      && (destination !== "maps-place" || (root !== null && anchor instanceof HTMLElement
        && sheetAtRest(root, anchor) && visiblePlaceClose(anchor)));
  }, JSON.stringify([source, visit]), destination === "maps-place" ? "layout" : undefined);
}

const cardVisit = (state: State) => JSON.stringify([placeResizeVisit(state), state.link.session, state.searching, state.search.ticket]);

// spec/app/maps/index.md, "Story: Look at a place"
function bindPlaceExit(button: HTMLButtonElement | null, runtime: MapsRuntime, state: State) {
  if (!button) return;
  const visit = cardVisit(state);
  return suiteScreenDestination(button, () => {
    const root = button.closest<HTMLElement>("section[aria-label='Maps']");
    const card = root?.querySelector<HTMLElement>("section[data-alpha-suite-layer='maps-place']");
    const [before, info] = readMapScreen(runtime);
    if (!root || !card || info.infoOpen || !ordinaryPlaceResize(before) || cardVisit(before) !== visit
      || card.dataset.alphaMapsPlaceVisit !== mapPlaceVisit(before) || !visiblePlaceClose(card) || !sheetAtRest(root, card)) return undefined;
    const expected = backState(before).state;
    return (anchor) => {
      const [after, credits] = readMapScreen(runtime);
      return anchor === root && !card.isConnected && !credits.infoOpen && mode(after) === mode(expected)
        && mapSurfaceVisit(after) === mapSurfaceVisit(expected) && searchVisit(after) === searchVisit(expected);
    };
  }, visit);
}

/** A place's card: its name and kind, Directions, Save, Share and the like, its address and number. */
function PlaceSheet({ screen, state, spot, kept, height, back, outside, returnLayer, visit, thinRuntime, exit }: {
  screen: Screen; state: State; spot: Spot; kept: Kept | undefined; height: number | string; back: (() => void) | undefined;
  outside: boolean; returnLayer: "maps-search" | "maps-browse" | undefined; visit: string | undefined; thinRuntime?: MapsRuntime | undefined;
  exit: RefCallback<HTMLButtonElement> | undefined;
}) {
  const [draft, setDraft] = useState({ name: "", revision: 0 });
  const setName = (name: string) => setDraft((previous) => ({ name, revision: previous.revision + 1 }));
  const [sharing, setSharing] = useState(0);
  const shareOpenerRef = useRef<HTMLButtonElement | null>(null);
  const shareCloseRef = useRef<HTMLButtonElement | null>(null);
  const { can, send } = screen;
  const shareTo = sharedFromThePanel.filter(({ kind }) => can({ type: "handOn", kind })).map(({ label, Icon, kind }) => ({ label, Icon, choose: () => { setSharing(0); void send({ type: "handOn", kind }); } }));
  // spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card": Save keeps the pin under the name the owner gave it
  const saveName = kept?.name ?? (pinNameOf(state) || spot.name);
  const applied = draft.name.trim() || (kept === undefined ? titleOf(spot, kept, state) : saveName);
  const apply = kept === undefined ? { type: "namePin", name: applied } as const : { type: "namePlace", name: applied } as const;
  const subtitle = subtitleOf(spot, kept !== undefined);
  const number = placeNumber(spot.phone);
  const editingName = state.renaming && can(apply);
  const sharingPlace = sharing === state.place && shareTo.length > 0;
  const shareVisit = exit && shareTo.length > 0 ? cardVisit(state) : undefined;
  const shareDialog = () => shareCloseRef.current?.closest("[role='dialog'][data-alpha-suite-layer='maps-share'][data-state='open']");
  const bindShare = (closing: boolean) => (button: HTMLButtonElement | null) => {
    (closing ? shareCloseRef : shareOpenerRef).current = button;
    if (!button || !thinRuntime || !shareVisit || sharingPlace !== closing) return;
    return suiteScreenDestination(button, () => {
      const trigger = shareOpenerRef.current;
      const card = trigger?.closest<HTMLElement>("section[aria-label='Place details']");
      const root = card?.parentElement;
      const dialog = shareDialog();
      if (!trigger || !card || !root || (closing ? !dialog?.contains(button) : dialog || trigger !== button)) return undefined;
      const samePlace = () => {
        const [live, info] = readMapScreen(thinRuntime);
        return !info.infoOpen && ordinaryPlaceResize(live) && cardVisit(live) === shareVisit
          && !live.restricted && !googleShown(live) && shareOpenerRef.current === trigger && card.contains(trigger)
          && sheetAtRest(root, card);
      };
      if (!samePlace()) return undefined;
      return (anchor) => samePlace() && (closing
        ? !dialog?.isConnected && anchor === card && visiblePlaceClose(card) && screenFullyVisible(trigger)
        : anchor === shareDialog() && shareCloseRef.current !== null && screenFullyVisible(shareCloseRef.current));
    }, shareVisit);
  };
  const placeLayer = returnLayer === undefined || sharingPlace || (state.renaming && !editingName) ? undefined
    : editingName ? "maps-place-name" : "maps-place";
  const directionsVisit = placeLayer === "maps-place" ? visit : undefined;
  const resizeReady = (place: State) => thinRuntime !== undefined && ordinaryPlaceResize(place) ? place.sheet : "";
  const placeReady = placeLayer === "maps-place" ? resizeReady(state) : "";
  const resizeFrame: SheetResizeFrame | undefined = thinRuntime !== undefined && placeReady !== ""
    ? { layer: "maps-place", runtime: thinRuntime, state } : undefined;
  return (
    <MapsSheet aria-label="Place details" height={height} growTo={editingName ? mapsSheetLimit : sheetLimits[state.sheet]} className="z-sheet"
      data-alpha-suite-layer={placeLayer} data-alpha-suite-ready={placeLayer === undefined ? undefined : placeReady}
      data-alpha-draft-revision={placeLayer === "maps-place-name" ? draft.revision : undefined} data-alpha-maps-place-visit={sharingPlace || state.renaming ? undefined : visit}>
      <SheetGrabber screen={screen} sheet={state.sheet} label="Resize place sheet" resizeFrame={resizeFrame} />
      <div className={cn("min-h-0 flex-1 touch-pan-y overflow-y-auto px-5", dockClearance)}>
        <div className="flex items-start gap-2">
          <div className="min-w-0 flex-1">
            <h2 data-screen-withheld="" className="font-display text-3xl font-light break-words">{titleOf(spot, kept, state)}</h2>
            {can({ type: "startRenaming" }) && <button type="button" aria-label="Rename place" data-alpha-suite-control={placeLayer === "maps-place" ? "maps-place-name" : undefined}
              data-alpha-suite-ready={placeLayer === "maps-place" ? "" : undefined} className={cn(focusRing, "min-h-12 rounded-md px-3 text-primary")} onClick={() => { setName(kept === undefined ? titleOf(spot, kept, state) : saveName); void send({ type: "startRenaming" }); }}>Rename</button>}
            <div data-screen-withheld="" className="mt-1.5 text-sm text-muted-foreground">{subtitle ?? "Place"}</div>
            {spot.hours !== undefined && <div data-screen-withheld="" className="mt-1 text-sm"><span className="font-semibold">Hours</span><span className="text-muted-foreground">{` · ${spot.hours}`}</span></div>}
          </div>
          <MapsRoundButton tone="fill" size="sm" aria-label="Close place" ref={exit} data-alpha-suite-control={placeLayer === "maps-place" ? returnLayer : undefined} className="-mt-0.5 -mr-1.5" disabled={!back} onClick={back}><X className="size-4.5" /></MapsRoundButton>
        </div>
        <div className="mt-5 flex items-center gap-2">
          {can({ type: "openDirections" }) && <MapsPillButton className="flex-1" aria-label="Directions"
            ref={(button) => bindPlaceNavigation(button, "maps-place", "maps-directions", directionsVisit)}
            data-alpha-suite-control={directionsVisit === undefined ? undefined : "maps-directions"} onClick={() => void send({ type: "openDirections" })}><Car aria-hidden className="size-5.5" />Directions</MapsPillButton>}
          {kept === undefined
            ? can({ type: "namePlace", name: saveName }) && <MapsRoundButton aria-label="Save" aria-pressed={false} onClick={() => void send({ type: "namePlace", name: saveName })}><Star /></MapsRoundButton>
            : can({ type: "forgetPlace" }) && <MapsRoundButton aria-label="Remove from saved" aria-pressed data-consequence="destructive" className="text-primary" onClick={() => void send({ type: "forgetPlace" })}><Star className="fill-current" /></MapsRoundButton>}
          {shareTo.length > 0 && <MapsRoundButton aria-label="Share" ref={bindShare(false)}
            data-alpha-suite-control={shareVisit && !sharingPlace ? "maps-share" : undefined}
            data-consequence={shareVisit ? "none" : undefined} onClick={() => setSharing(state.place)}><Share2 /></MapsRoundButton>}
          {spot.website !== undefined && can({ type: "handOn", kind: "Website" }) && <MapsRoundButton aria-label="Website" data-consequence="outward" onClick={() => void send({ type: "handOn", kind: "Website" })}><Globe /></MapsRoundButton>}
          {outside && can({ type: "handOn", kind: "MapsApp" }) && <MapsRoundButton aria-label="Open in another app" data-consequence="outward" onClick={() => void send({ type: "handOn", kind: "MapsApp" })}><ExternalLink /></MapsRoundButton>}
        </div>
        <div data-screen-withheld="" className="mt-5 flex items-center gap-2.5 text-sm text-muted-foreground"><MapPin aria-hidden className="size-4.5 shrink-0" />{spot.address ?? "Selected location"}</div>
        {spot.phone !== undefined && (
          <div className="mt-1 flex min-h-12 items-center gap-2.5 text-sm text-muted-foreground">
            <Phone aria-hidden className="size-4.5 shrink-0" /><span data-screen-withheld="" className="min-w-0 flex-1 wrap-anywhere text-foreground">{spot.phone}</span>
            {number !== undefined && can({ type: "handOn", kind: "Call" }) && <button type="button" aria-label={number.mainOnly ? `Call main number ${number.digits}` : `Call ${spot.phone}`} data-screen-withheld="" className={cn(focusRing, "min-h-12 rounded-md px-3 font-semibold text-primary")} onClick={() => void send({ type: "handOn", kind: "Call" })}>{number.mainOnly ? "Call main number" : "Call"}</button>}
            {can({ type: "handOn", kind: "CopyNumber" }) && <button type="button" aria-label="Copy phone number" data-consequence="outward" className={cn(focusRing, "min-h-12 rounded-md px-3 font-semibold text-primary")} onClick={() => void send({ type: "handOn", kind: "CopyNumber" })}>Copy</button>}
          </div>
        )}
        {editingName && (
          <form className="mt-3.5 flex items-center gap-2" onSubmit={(event) => { event.preventDefault(); void send(apply); setName(""); }}>
            <Input aria-label="Place name" data-screen-value-withheld="" data-alpha-suite-control={placeLayer === "maps-place-name" ? "" : undefined}
              placeholder={saveName} maxLength={300} value={draft.name} onChange={(event) => setName(event.target.value)}
              className="h-11 min-w-0 flex-1 rounded-full border-0 bg-secondary px-3.5" />
            <MapsPillButton tone="fill" size="md" type="submit" aria-label="Apply place name">Done</MapsPillButton>
            {can({ type: "goBack" }) && <MapsPillButton tone="fill" size="md" type="button"
              data-alpha-suite-control={placeLayer === "maps-place-name" ? "maps-place" : undefined}
              data-alpha-suite-ready={placeLayer === "maps-place-name" ? resizeReady(backState(state).state) : undefined}
              onClick={() => { setName(""); void send({ type: "goBack" }); }}>Cancel</MapsPillButton>}
          </form>
        )}
        {!hasRoom(state.saved, state.place) && !googleShown(state) && kept === undefined && <p className="mt-2 text-sm text-muted-foreground">Saved places full</p>}
      </div>
      <SharePanel open={sharingPlace} close={() => setSharing(0)} destinations={shareTo}
        {...(shareVisit && sharingPlace && { screenClose: { layer: "maps-share", returnLayer: "maps-place", bind: bindShare(true) } })} />
    </MapsSheet>
  );
}

/** The card over the top of the map in directions: where from, where to, and how to travel. */
function DirectionsCard({ screen, state, seen, store, spot, kept, saved, back, locate, onScreen, backVisit }: { screen: Screen; state: State; seen: Seen; store: AtlasStore; spot: Spot; kept: Kept | undefined; saved: Kept[]; back: (() => void) | undefined; locate: (() => void) | undefined; onScreen: boolean; backVisit: string | undefined }) {
  const [draft, setDraft] = useState({ text: "", revision: 0 });
  const { text: start, revision } = draft;
  const setStart = (text: string) => setDraft((previous) => ({ text, revision: previous.revision + 1 }));
  const { can, send } = screen;
  const startAt = pointIn(start);
  const canSearchOrigin = can({ type: "findOrigin", query: "start" });
  const canPlanCoords = can({ type: "planFrom", origin: "Coordinates", lat: 0, lng: 0 });
  const canLocate = locate !== undefined;
  const startFrom = () => {
    if (startAt !== undefined && can({ type: "planFrom", origin: "Coordinates", lat: startAt.lat, lng: startAt.lng })) {
      return void send({ type: "planFrom", origin: "Coordinates", lat: startAt.lat, lng: startAt.lng });
    }
    if (startAt === undefined && can({ type: "findOrigin", query: start.trim() })) void send({ type: "findOrigin", query: start.trim() });
  };
  const starts = state.originsFound > 0 ? seen.origins.slice(0, state.originsFound).flatMap((place) => {
    const found = store.spot(place);
    return found === undefined || place === state.place ? [] : [{ place, name: found.name, spot: found }];
  }) : [];
  const allowedSaved = saved.filter((entry) => !entry.pick.restricted);
  const typed = start.trim().toLowerCase();
  const options = (typed === "" && starts.length === 0 ? [] : [...starts, ...allowedSaved.filter((entry) => entry.place !== state.place && !starts.some((found) => found.place === entry.place) && entry.name.toLowerCase().includes(typed))])
    .filter((entry) => entry.place !== state.startPlace);
  const from = state.startPlace === 0 ? undefined : store.spot(state.startPlace);
  const swappable = can({ type: "swapEnds", lat: spot.at.lat, lng: spot.at.lng });
  return (
    <div data-host-chrome="" className="absolute inset-x-3 top-[calc(var(--alpha-safe-top)+--spacing(13))] z-10 rounded-group bg-background pt-1.5 pr-3 pb-3 pl-1 shadow-float ring-1 ring-border motion-safe:animate-drop dark:shadow-float-dark in-data-[alpha-launcher]:top-[calc(max(--spacing(11),var(--alpha-safe-top))+--spacing(2))]">
      <div className="flex items-center gap-1">
        <MapsRoundButton tone="plain" size="sm" aria-label="Back to place" disabled={!back} onClick={back}
          ref={(button) => bindPlaceNavigation(button, "maps-directions", "maps-place", backVisit)}
          data-alpha-suite-control={backVisit === undefined ? undefined : "maps-place"}><ChevronLeft /></MapsRoundButton>
        <div className="flex min-w-0 flex-1 flex-col gap-0.5">
          {(canSearchOrigin || canPlanCoords || canLocate) && (
            <form className="flex items-center gap-1.5 rounded-lg px-1 focus-within:ring-2 focus-within:ring-ring" onSubmit={(event) => { event.preventDefault(); startFrom(); }}>
              <Input aria-label="Starting point" data-screen-value-withheld="" maxLength={300} value={start} disabled={!canSearchOrigin && !canPlanCoords}
                data-alpha-suite-control={onScreen && (canSearchOrigin || canPlanCoords) ? "" : undefined}
                data-alpha-draft-revision={onScreen ? revision : undefined} onChange={(event) => setStart(event.target.value)}
                placeholder={from === undefined ? "My location" : shown(from.name)}
                className="h-11.5 min-w-0 flex-1 rounded-none border-0 bg-transparent px-0.5 text-body placeholder:text-foreground focus-visible:outline-none" />
              {locate && <MapsRoundButton tone="plain" size="sm" aria-label="Use my location" data-screen-withheld={allows(state.link.location) ? undefined : ""} onClick={locate}><LocateFixed /></MapsRoundButton>}
            </form>
          )}
          <div data-screen-withheld="" className="flex h-8 items-center gap-3 text-md font-semibold"><MapPin aria-hidden className="size-4.5 text-primary" /><span className="truncate">{titleOf(spot, kept, state)}</span></div>
        </div>
        <MapsRoundButton tone="plain" aria-label="Swap starting point and destination" aria-disabled={!swappable} className="size-12 aria-disabled:pointer-events-auto aria-disabled:opacity-40"
          onClick={swappable ? () => void send({ type: "swapEnds", lat: spot.at.lat, lng: spot.at.lng }) : undefined}><ArrowUpDown /></MapsRoundButton>
      </div>
      {state.origins.status === "Loading" && <Spinner className="mt-2 ml-2" label="Finding the starting point" />}
      {state.origins.status === "Loaded" && state.originsFound === 0 && <p className="mt-2 ml-2 text-sm text-muted-foreground">No origin found</p>}
      {options.map((entry) => can({ type: "startFrom", place: entry.place, lat: entry.spot.at.lat, lng: entry.spot.at.lng }) && (
        <MapsPlaceRow key={entry.place} data-screen-withheld="" className="px-2" aria-label={`From ${entry.name}`} name={shown(entry.name)} icon={<MapPin />} onClick={() => { setStart(""); void send({ type: "startFrom", place: entry.place, lat: entry.spot.at.lat, lng: entry.spot.at.lng }); }} />
      ))}
      <div role="group" aria-label="Travel mode" className="mt-2 ml-2 flex flex-wrap gap-1.5">
        {ways.map(({ travel, label, icon: Icon }) => {
          const on = state.trip.travel === travel;
          const offered = on || (offers(state.link.offer, travel) && can({ type: "chooseTravel", travel }));
          return (
            <MapsPillButton key={travel} size="sm" tone={on ? "accent" : "fill"} className="min-w-max flex-1 gap-1.25" aria-label={label} aria-pressed={on} aria-disabled={!offered}
              onClick={on || !offered ? undefined : () => void send({ type: "chooseTravel", travel })}>
              <Icon aria-hidden />{label}
            </MapsPillButton>
          );
        })}
      </div>
      {can({ type: "returnToEvent" }) && (
        <MapsPillButton tone="fill" size="sm" aria-label="Back to event" className="mt-2 ml-2 gap-1 pr-3.5 pl-2 text-sm" onClick={() => void send({ type: "returnToEvent" })}><ChevronLeft aria-hidden />Event</MapsPillButton>
      )}
    </div>
  );
}

type RouteChoice = Extract<Parameters<Screen["send"]>[0], { type: "chooseRoute" }>;
type DirectionsMount = { runtime: MapsRuntime; state: State; store: AtlasStore; routes: readonly Way[] };

function ordinaryDirections(state: State): boolean {
  return ordinaryMaps(state) && mode(state) === "Directions" && state.trip.plan.status === "Loaded"
    && state.trip.route > 0 && state.origins.status !== "Loading";
}

function currentDirections({ runtime, store, routes }: DirectionsMount): State | undefined {
  const [state, credits] = readMapScreen(runtime);
  return !credits.infoOpen && ordinaryDirections(state) && store.snapshot().ways.get(state.trip.route) === routes ? state : undefined;
}

const directionsVisit = (state: State) => JSON.stringify([
  mapSurfaceVisit(state), state.place, state.details.ticket, state.sheet, state.trip.plan.ticket, state.trip.route,
  state.origins.ticket, state.alternatives, state.chosen, state.trip.turns, state.trip.turn, state.trip.speaking, state.review.revision,
]);

// spec/app/maps/index.md, "The provider's routes are listed in order, and choosing one shows it and sends no new request"
function bindRouteChoice(button: HTMLButtonElement | null, mount: DirectionsMount & { choice: RouteChoice }) {
  if (button === null) return undefined;
  const { index, turns } = mount.choice;
  const visit = directionsVisit(mount.state);
  return suiteScreenDestination(button, () => {
    const root = button.closest("[data-alpha-suite-layer='maps-directions']");
    const sheet = button.closest("[aria-label='Directions']");
    const group = button.closest("fieldset[aria-label='Routes']");
    if (!root || !sheet || !group || !root.contains(sheet) || !sheet.contains(group)) return undefined;
    const buttons = [...group.querySelectorAll("button[aria-pressed]")];
    const pressed = (chosen: number) => buttons.every((option, at) => option.getAttribute("aria-pressed") === String(at === chosen));
    const before = currentDirections(mount);
    if (before === undefined || directionsVisit(before) !== visit || !canChooseRoute(before, index, turns)
      || buttons.length !== mount.routes.length || buttons[index] !== button || !pressed(before.chosen)) return undefined;
    const expected = directionsVisit(chooseRouteState(before, index, turns));
    return (anchor) => {
      const after = currentDirections(mount);
      const currentButtons = group.querySelectorAll("button[aria-pressed]");
      return anchor === root && root.contains(sheet) && sheet.contains(group)
        && currentButtons.length === buttons.length && buttons.every((option, at) => currentButtons[at] === option)
        && after !== undefined && directionsVisit(after) === expected && pressed(index);
    };
  }, visit);
}

function currentSheetResize(frame: SheetResizeFrame): State | undefined {
  if (frame.layer === "maps-directions") return currentDirections(frame.mount);
  const [state, credits] = readMapScreen(frame.runtime);
  const ready = frame.layer === "maps-search" ? ordinarySearch(state) && state.query === frame.state.query : ordinaryPlaceResize(state);
  return ready && !credits.infoOpen ? state : undefined;
}

const placeResizeVisit = (state: State) => JSON.stringify([
  mapSurfaceVisit(state), state.place, state.details.ticket, state.details.status, state.startPlace, state.trip.route, state.sheet, state.review.revision,
]);

// spec/app/maps/index.md, "The sheet can be raised or lowered in search, on a place and on directions"
function bindSheetResize(button: HTMLButtonElement | null, frame: SheetResizeFrame, target: Sheet, idle: () => boolean) {
  if (button === null) return undefined;
  const place = frame.layer === "maps-place";
  const search = frame.layer === "maps-search";
  const visitOf = search ? searchVisit : place ? placeResizeVisit : directionsVisit;
  const visit = visitOf(frame.layer === "maps-directions" ? frame.mount.state : frame.state);
  const label = search ? "Search results" : place ? "Place details" : "Directions";
  const dimension = search ? "height" : "minHeight";
  return suiteScreenDestination(button, () => {
    const pane = button.closest("section");
    const root = pane?.offsetParent;
    if (pane === null || !(root instanceof HTMLElement)) return undefined;
    const anchor = place ? pane : root;
    if (anchor.getAttribute("data-alpha-suite-layer") !== frame.layer || pane.getAttribute("aria-label") !== label) return undefined;
    const bounds = root.getBoundingClientRect();
    const laidOut = () => {
      const map = root.getBoundingClientRect();
      return idle() && map.width === bounds.width && map.height === bounds.height && sheetAtRest(root, pane);
    };
    const before = currentSheetResize(frame);
    const size = pane.style[dimension];
    const height = pane.getBoundingClientRect().height;
    if (before === undefined || visitOf(before) !== visit || !canResize(before, target)
      || pane.getAttribute("data-alpha-suite-ready") !== before.sheet || size === "" || !laidOut()) return undefined;
    const expected = visitOf(resizeState(before, target));
    return (latest) => {
      const after = currentSheetResize(frame);
      const drawn = pane.getBoundingClientRect().height;
      if (!(target === "Peek" ? drawn < height : drawn > height)) return false;
      return latest === anchor && pane.contains(button) && after !== undefined && visitOf(after) === expected
        && pane.getAttribute("data-alpha-suite-ready") === target && pane.style[dimension] !== "" && pane.style[dimension] !== size && laidOut();
    };
  }, visit, "layout");
}

/** The directions sheet: the route's time and length, the routes to choose from, Start and its steps. */
function DirectionsSheet({ screen, state, store, way, alternatives, height, onScreen, thinRuntime }: {
  screen: Screen; state: State; store: AtlasStore; way: Way | undefined; alternatives: readonly Way[];
  height: number | string; onScreen: boolean; thinRuntime?: MapsRuntime | undefined;
}) {
  const { can, send } = screen;
  const from = state.startPlace === 0 ? undefined : store.spot(state.startPlace);
  const settledRoute = onScreen && state.trip.plan.status === "Loaded";
  const thin = settledRoute && thinRuntime !== undefined && ordinaryDirections(state)
    ? { runtime: thinRuntime, state, store, routes: alternatives } : undefined;
  return (
    <MapsSheet aria-label="Directions" height={height} growTo={sheetLimits[state.sheet]} className="z-sheet" data-alpha-suite-ready={thin === undefined ? undefined : state.sheet}>
      <SheetGrabber screen={screen} sheet={state.sheet} label="Resize directions sheet"
        resizeFrame={thin === undefined ? undefined : { layer: "maps-directions", mount: thin }} />
      <div className={cn("min-h-0 flex-1 touch-pan-y overflow-y-auto px-5", dockClearance)}>
        <div role={way === undefined ? "status" : undefined} className="flex items-baseline gap-3">
          <span data-screen-withheld={way ? "" : undefined} className="font-display text-figure font-light">{way !== undefined ? minutes(way.seconds) : state.trip.plan.status === "Loading" ? "Planning…" : "No route"}</span>
          {way !== undefined && <span data-screen-withheld="" className="text-base text-muted-foreground">{`${distance(way.meters)}${way.traffic === "live" ? "" : " · no live traffic"}`}</span>}
        </div>
        <div data-screen-withheld={way ? "" : undefined} className="mt-2 text-sm text-muted-foreground">{way === undefined ? "Choose a starting point" : `${from === undefined ? "" : `From ${shown(from.name)} · `}${way.turns[0]?.instruction ?? ""}`}</div>
        {alternatives.length > 0 && (
          <fieldset aria-label="Routes" className="mt-3.5 flex min-w-0 flex-col gap-1.5">
            {alternatives.map((option, index) => {
              const on = index === state.chosen;
              const label = index === 0 ? "Recommended" : `Alternative ${index}`;
              const choice = { type: "chooseRoute", index, turns: option.turns.length } as const;
              const offered = !on && can(choice);
              const thinChoice = offered ? thin : undefined;
              const routeKey = `${state.trip.route}:${option.seconds}:${option.meters}:${option.turns[0]?.instruction ?? ""}:${option.line.length}`;
              return (
                <MapsPillButton key={routeKey} size="md" tone={on ? "accent" : "fill"} className="justify-between" aria-pressed={on}
                  data-screen-label={label} aria-label={`${label}, ${minutes(option.seconds)}, ${distance(option.meters)}`}
                  data-alpha-suite-control={thinChoice === undefined ? undefined : "maps-directions"}
                  ref={thinChoice === undefined ? undefined : (button) => bindRouteChoice(button, { ...thinChoice, choice })}
                  disabled={!on && !offered} onClick={offered ? () => void send(choice) : undefined}>
                  <span>{label}</span><span data-screen-withheld="">{`${minutes(option.seconds)} · ${distance(option.meters)}`}</span>
                </MapsPillButton>
              );
            })}
          </fieldset>
        )}
        <div className="mt-5 flex shrink-0 gap-2">
          <MapsPillButton size="xl" className="flex-1" disabled={!can({ type: "startGuidance" })} data-consequence="outward" onClick={() => void send({ type: "startGuidance" })}><Navigation aria-hidden className="fill-current" />Start</MapsPillButton>
          {can({ type: "handOn", kind: "EtaShare" }) && <MapsRoundButton size="2xl" aria-label="Share route" onClick={() => void send({ type: "handOn", kind: "EtaShare" })}><Share2 /></MapsRoundButton>}
        </div>
        {way !== undefined && way.turns.length > 0 && (
          <details className="mt-3.5 shrink-0">
            <summary data-alpha-suite-control={settledRoute ? "" : undefined}
              className={cn(focusRing, "min-h-12 cursor-pointer content-center rounded-md text-base font-semibold")}>Steps</summary>
            <ol data-screen-withheld="">
              {way.turns.map((step) => (
                <li key={`${state.trip.route}:${state.chosen}:${step.at.lat}:${step.at.lng}:${step.meters}:${step.instruction}`} className="flex justify-between gap-3 border-t border-border py-3 text-sm"><span className="min-w-0">{step.instruction}</span><span className="shrink-0 text-muted-foreground">{distance(step.meters)}</span></li>
              ))}
            </ol>
          </details>
        )}
      </div>
    </MapsSheet>
  );
}

/** Remaining route meters and seconds from the current turn onward. */
function remainingMetrics(way: Way, turnIndex: number): { readonly metersLeft: number; readonly secondsLeft: number; readonly toTurn: number } {
  const rest = way.turns.slice(turnIndex);
  const current = rest[0];
  const metersLeft = turnIndex === 0 ? way.meters : rest.reduce((sum, step) => sum + step.meters, 0);
  const secondsLeft = turnIndex === 0 || way.meters <= 0 ? way.seconds : Math.round(way.seconds * (metersLeft / way.meters));
  return { metersLeft, secondsLeft, toTurn: current?.meters ?? 0 };
}

/** Guidance top bar: the next turn in Alpha blue and the upcoming turn pill. */
function GuidanceHeader({ state, seen, spot, kept, way, onScreen }: { state: State; seen: Seen; spot: Spot; kept: Kept | undefined; way: Way | undefined; onScreen: boolean }) {
  const turn = way?.turns[state.trip.turn];
  const after = way?.turns[state.trip.turn + 1];
  const arrived = state.trip.guidance === "Arrived";
  const imprecise = state.imprecise || (seen.here?.approximate ?? false);
  const precise = seen.here !== undefined && !imprecise && !state.trip.rerouting;
  const remaining = way === undefined ? undefined : remainingMetrics(way, state.trip.turn);
  return (
    <>
      <div data-host-chrome="" data-screen-withheld="" role="status"
        data-alpha-suite-layer={onScreen ? arrived ? "maps-arrived" : "maps-guidance" : undefined} data-alpha-suite-describe={onScreen ? "notice" : undefined}
        className="absolute inset-x-3 top-[calc(var(--alpha-safe-top)+--spacing(12.5))] z-dialog flex items-center gap-4 rounded-sheet bg-alpha px-5 py-4.5 text-alpha-foreground shadow-banner motion-safe:animate-drop in-data-[alpha-launcher]:top-[calc(max(--spacing(11),var(--alpha-safe-top))+--spacing(12.5))]">
        {arrived ? <Check aria-hidden className="size-13 shrink-0" /> : <Manoeuvre maneuver={turn?.maneuver} className="size-13" />}
        <div className="min-w-0">
          <div className="font-display text-figure-lg font-light">{arrived ? "Arrived" : precise && remaining !== undefined ? distance(remaining.toTurn) : state.trip.rerouting ? "Rerouting…" : "Locating…"}</div>
          <div className="mt-1 truncate text-lead font-semibold">
            {arrived ? titleOf(spot, kept, state) : seen.here === undefined ? "Locating…" : imprecise ? "Precise location needed" : state.trip.rerouting ? "Rerouting…" : turn?.instruction ?? ""}
          </div>
        </div>
      </div>
      {!arrived && after !== undefined && (
        <div data-screen-withheld="" className="absolute top-[calc(var(--alpha-safe-top)+--spacing(39.5))] left-7 z-10 flex h-10 items-center gap-2 rounded-b-lg bg-alpha-deep px-3.5 text-sm font-semibold text-alpha-foreground motion-safe:animate-drop in-data-[alpha-launcher]:top-[calc(max(--spacing(11),var(--alpha-safe-top))+--spacing(39.5))]">
          Then<Manoeuvre maneuver={after.maneuver} className="size-5" /><span className="max-w-55 truncate">{after.instruction}</span>
        </div>
      )}
    </>
  );
}

/** Guidance footer: End navigation and live remaining ETA/distance above the dock. */
function GuidanceFooter({ screen, state, way, clockNow }: { screen: Screen; state: State; seen?: Seen; way: Way | undefined; clockNow: number }) {
  const { can, send } = screen;
  const arrived = state.trip.guidance === "Arrived";
  const remaining = way === undefined ? undefined : remainingMetrics(way, state.trip.turn);
  return (
    <>
      {/* eslint-disable-next-line better-tailwindcss/no-unknown-classes -- Guidance stays dark in both themes; `dark` is the design system's theme class. */}
      <div data-host-chrome="bottom" className="dark absolute inset-x-3 bottom-[calc(var(--alpha-dock-overlap,5.75rem)+--spacing(2))] z-sheet grid grid-cols-[56px_minmax(0,1fr)_56px] items-center gap-3 rounded-bar bg-secondary p-2.5 text-secondary-foreground motion-safe:animate-rise">
        <MapsRoundButton tone="nightFill" size="2xl" aria-label="End navigation" disabled={!can({ type: "endGuidance" })} onClick={() => void send({ type: "endGuidance" })}><X /></MapsRoundButton>
        <div data-screen-withheld="" className="min-w-0 text-center">
          <div className="font-display text-figure-sm font-light">{arrived ? "Arrived" : remaining === undefined ? "" : minutes(remaining.secondsLeft)}</div>
          {arrived
            ? <div className="mt-0.75 text-meta leading-tight text-muted-foreground">Destination reached</div>
            : remaining !== undefined && way !== undefined && <div role="status" aria-label="Remaining distance and time" className="mt-0.5 text-meta leading-tight text-foreground/70">{`${distance(remaining.metersLeft)} · arrive ${new Date(clockNow + remaining.secondsLeft * 1000).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })}${way.traffic === "live" ? "" : " · no live traffic"}`}</div>}
        </div>
        {can({ type: "handOn", kind: "EtaShare" }) && <MapsRoundButton tone="nightFill" size="2xl" aria-label="Share arrival" onClick={() => void send({ type: "handOn", kind: "EtaShare" })}><Share2 /></MapsRoundButton>}
      </div>
    </>
  );
}
