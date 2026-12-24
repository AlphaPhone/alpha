import * as maplibregl from "maplibre-gl";
import "maplibre-gl/dist/maplibre-gl.css";
import type { GeoJSONSource, Map as MapLibre, StyleSpecification } from "maplibre-gl";
import mapWorkerUrl from "maplibre-gl/dist/maplibre-gl-worker.mjs?worker&url";
import { Minus, Plus } from "lucide-react";
import { memo, type ReactNode, useCallback, useRef, useState, useSyncExternalStore } from "react";
import { cn, focusRing } from "../lib/cn.ts";
import { Button } from "./Button.tsx";

/** A point of the map in degrees. */
export interface MapPoint {
  lat: number;
  lng: number;
}

/** A pin of the map: a place it shows. */
export interface MapPin {
  key: string;
  at: MapPoint;
  /** What the pin stands for, read by assistive technology and as its button's name. */
  label: string;
  chosen?: boolean;
}

/** Where the camera goes, named by `key`: a camera is applied once, when its key is new. */
export type MapCamera =
  | { kind: "keep" }
  | { kind: "follow"; key: string; at: MapPoint }
  | { kind: "centre"; key: string; at: MapPoint; zoom: number; lift?: number }
  | { kind: "fit"; key: string; points: readonly MapPoint[]; maxZoom: number; bottom?: number }
  | { kind: "northUp"; key: string };

/** What the map draws: a vector style by its address (with an optional dark-theme style address), or the provider's raster tiles, fetched by `tile`, over the same tiles one zoom coarser up to `coarseMaxZoom` and two zooms coarser up to `coarsestMaxZoom`. */
export type MapStyle =
  | { kind: "vector"; url: string; darkUrl?: string }
  | {
      kind: "raster";
      tileSize: 256 | 512;
      minZoom: number;
      maxZoom: number;
      coarseMaxZoom: number;
      coarsestMaxZoom: number;
      /** How many frames ahead a moving map asks for the tiles it is about to show, at most how many new ones a frame, and how many tiles deep a ring around a resting map; none when absent. */
      ahead?: { readonly frames: number; readonly limit: number; readonly ring: number; readonly tile: (z: number, x: number, y: number) => void };
      tile: (z: number, x: number, y: number, signal: AbortSignal) => Promise<Uint8Array>;
    };

/** A view of the map: its bounds in degrees, the camera's centre and its whole zoom. */
export interface MapBounds {
  north: number;
  south: number;
  east: number;
  west: number;
  centre: MapPoint;
  zoom: number;
}

/** What went wrong while drawing: whether the style had loaded, whether it was a tile's error, and whether it was a cancelled request. */
export interface MapTrouble {
  styleLoaded: boolean;
  tileError: boolean;
  cancelled: boolean;
}

export interface MapViewProps {
  /** What the map shows, for assistive technology. */
  label: string;
  /** The surface drawn: a new number builds a new map. */
  surface: number;
  style: MapStyle;
  pins: readonly MapPin[];
  /** Where the phone is. */
  here?: MapPoint;
  /** The route, as points of the map. */
  line?: readonly MapPoint[];
  camera: MapCamera;
  /** Whether the compass shows for the map's bearing and pitch, in whole degrees. */
  compass: (bearing: number, pitch: number) => boolean;
  /** Whether MapLibre draws the map, which needs WebGL and the network; stories show the frame alone. */
  drawn?: boolean;
  /** Whether to show zoom buttons alongside the compass. */
  zoomControls?: boolean;
  /** Where the camera first stands, before any `camera` moves it; the whole world from above Africa unless given. */
  opening?: { at: MapPoint; zoom: number };
  /** How far the compass stands from the foot of the map, in pixels, when it stands over the map's corner rather than with the zoom buttons. */
  compassBottom?: number;
  onReady: (surface: number) => void;
  onTrouble: (surface: number, trouble: MapTrouble) => void;
  onPin: (key: string) => void;
  /** One finger, or the primary button, went down on the map, here. */
  onPress: (at: MapPoint) => void;
  /** The press moved this many pixels from where it went down. */
  onPressMove: (pixels: number) => void;
  /** The press ended: lifted, a second finger, or the menu that follows a held finger. */
  onPressEnd: () => void;
  /** The secondary button asked for a pin here (desktop right click, without a long press in progress). */
  onMenu?: (at: MapPoint) => void;
  /** The closest zoom `follow` keeps (sixteen unless told). */
  followZoom?: number;
  /** Padding around a fitted route, in pixels (forty-eight unless told). */
  fitPadding?: number;
  /** The camera came to rest on this view. */
  onSettled: (view: MapBounds) => void;
  /** The owner began to drag the map. */
  onDragged?: () => void;
  /** What sits over the map: its credits and its controls. */
  children?: ReactNode;
  className?: string;
}

let protocols = 0;

/** A point in Web Mercator units (0 to 1 across the world). */
interface MercatorPoint {
  readonly x: number;
  readonly y: number;
}

/** What the map shows: the ground under its four screen corners, a convex outline however it is turned or tilted, at a fractional zoom. */
interface MercatorView {
  readonly outline: readonly MercatorPoint[];
  readonly zoom: number;
}

type RasterZooms = { readonly tileSize: number; readonly minZoom: number; readonly maxZoom: number };

type Tile = { readonly z: number; readonly x: number; readonly y: number };

function sharpZoomOf(zoom: number, raster: RasterZooms): number {
  return Math.max(0, raster.minZoom, Math.min(raster.maxZoom, Math.round(zoom + Math.log2(512 / raster.tileSize))));
}

function centreOf(outline: readonly MercatorPoint[]): MercatorPoint {
  return { x: outline.reduce((sum, point) => sum + point.x, 0) / outline.length, y: outline.reduce((sum, point) => sum + point.y, 0) / outline.length };
}

/** Whether the square cell `column`, `row` of a grid `n` cells across the world overlaps the convex `outline`. */
function cellMeets(outline: readonly MercatorPoint[], column: number, row: number, n: number): boolean {
  const cell = [{ x: column / n, y: row / n }, { x: (column + 1) / n, y: row / n }, { x: (column + 1) / n, y: (row + 1) / n }, { x: column / n, y: (row + 1) / n }];
  const edges = outline.map((point, at) => {
    const next = outline[(at + 1) % outline.length] ?? point;
    return { x: point.y - next.y, y: next.x - point.x };
  });
  return [{ x: 1, y: 0 }, { x: 0, y: 1 }, ...edges].every((axis) => {
    const along = (points: readonly MercatorPoint[]) => points.map((point) => point.x * axis.x + point.y * axis.y);
    const a = along(outline);
    const b = along(cell);
    return Math.max(...a) >= Math.min(...b) && Math.max(...b) >= Math.min(...a);
  });
}

/** The cells of a grid `n` across the world that the convex `outline` overlaps, keyed by unwrapped column and row, at most one world wide. */
function cellsUnder(outline: readonly MercatorPoint[], n: number): Map<string, { column: number; row: number }> {
  const xs = outline.map((point) => point.x);
  const ys = outline.map((point) => point.y);
  const cells = new Map<string, { column: number; row: number }>();
  const firstColumn = Math.floor(Math.min(...xs) * n);
  const lastColumn = Math.min(firstColumn + n - 1, Math.floor(Math.max(...xs) * n));
  for (let row = Math.max(0, Math.floor(Math.min(...ys) * n)); row <= Math.min(n - 1, Math.floor(Math.max(...ys) * n)); row++) {
    for (let column = firstColumn; column <= lastColumn; column++) if (cellMeets(outline, column, row, n)) cells.set(`${column}/${row}`, { column, row });
  }
  return cells;
}

/** The tiles of `z` at `cells`, wrapped around the world, each once, nearest `centre` first. */
function nearestFirst(cells: Iterable<{ column: number; row: number }>, z: number, centre: MercatorPoint): Tile[] {
  const n = 2 ** z;
  const found = new Map<string, Tile & { far: number }>();
  for (const { column, row } of cells) {
    const x = ((column % n) + n) % n;
    const far = Math.hypot((column + 0.5) / n - centre.x, (row + 0.5) / n - centre.y);
    const known = found.get(`${x}/${row}`);
    if (known === undefined || far < known.far) found.set(`${x}/${row}`, { z, x, y: row, far });
  }
  return [...found.values()].sort((a, b) => a.far - b.far).map(({ z: tz, x, y }) => ({ z: tz, x, y }));
}

/**
 * The sharp tiles of the view `now` will reach after moving `frames` more times as it moved from `before`, which `now`
 * does not already show: a drag or fling shifts it, by at most its own width and height so it meets the view, and a zoom out widens it. Nearest the view first.
 */
function tilesAhead(before: MercatorView, now: MercatorView, frames: number, raster: RasterZooms): Tile[] {
  const from = centreOf(before.outline);
  const centre = centreOf(now.outline);
  const xs = now.outline.map((point) => point.x);
  const ys = now.outline.map((point) => point.y);
  const travel = { x: (centre.x - from.x) * frames, y: (centre.y - from.y) * frames };
  const reach = Math.min(1, (Math.max(...xs) - Math.min(...xs)) / Math.abs(travel.x || 1), (Math.max(...ys) - Math.min(...ys)) / Math.abs(travel.y || 1));
  const dx = travel.x * reach;
  const dy = travel.y * reach;
  const dz = Math.min(0, (now.zoom - before.zoom) * frames);
  if (dx === 0 && dy === 0 && dz === 0) return [];
  const zoom = Math.max(raster.minZoom, Math.min(raster.maxZoom, now.zoom + dz));
  const grow = 2 ** Math.max(0, now.zoom - zoom);
  const ahead = now.outline.map((point) => ({ x: centre.x + (point.x - centre.x) * grow + dx, y: centre.y + (point.y - centre.y) * grow + dy }));
  const z = sharpZoomOf(zoom, raster);
  const n = 2 ** z;
  const shown = z === sharpZoomOf(now.zoom, raster) ? cellsUnder(now.outline, n) : new Map();
  return nearestFirst([...cellsUnder(ahead, n)].filter(([key]) => !shown.has(key)).map(([, cell]) => cell), z, centre);
}

/**
 * The sharp tiles `ring` tiles deep around those the view `now` shows, nearest the view first: the ground a drag from
 * rest reaches first, whichever way it goes and however the view is turned or tilted.
 */
function ringAround(now: MercatorView, ring: number, raster: RasterZooms): Tile[] {
  const z = sharpZoomOf(now.zoom, raster);
  const n = 2 ** z;
  const shown = cellsUnder(now.outline, n);
  const around: Array<{ column: number; row: number }> = [];
  for (const { column, row } of shown.values()) {
    for (let dy = -ring; dy <= ring; dy++) {
      for (let dx = -ring; dx <= ring; dx++) {
        if (row + dy >= 0 && row + dy < n && !shown.has(`${column + dx}/${row + dy}`)) around.push({ column: column + dx, row: row + dy });
      }
    }
  }
  return nearestFirst(around, z, centreOf(now.outline));
}

/** How long a sharp tile takes to show over the coarser one beneath it, in milliseconds. */
const sharpFade = 100;

function styleOf(style: MapStyle, protocol: string, land: string, dark: boolean): string | StyleSpecification {
  if (style.kind === "vector") return dark && style.darkUrl ? style.darkUrl : style.url;
  const tiles = [`${protocol}://tiles/{z}/{x}/{y}`];
  return {
    version: 8,
    sources: {
      coarsest: { type: "raster", tiles, tileSize: style.tileSize * 4, minzoom: style.minZoom, maxzoom: style.coarsestMaxZoom },
      coarse: { type: "raster", tiles, tileSize: style.tileSize * 2, minzoom: style.minZoom, maxzoom: style.coarseMaxZoom },
      cloud: { type: "raster", tiles, tileSize: style.tileSize, minzoom: style.minZoom, maxzoom: style.maxZoom },
    },
    layers: [
      { id: "land", type: "background", paint: { "background-color": land } },
      { id: "coarsest-raster", type: "raster", source: "coarsest", paint: { "raster-fade-duration": 0 } },
      { id: "coarse-raster", type: "raster", source: "coarse", paint: { "raster-fade-duration": 0 } },
      { id: "cloud-raster", type: "raster", source: "cloud", paint: { "raster-fade-duration": sharpFade } },
    ],
  };
}

const lineOf = (points: readonly MapPoint[] | undefined) => ({
  type: "Feature" as const,
  properties: {},
  geometry: { type: "LineString" as const, coordinates: (points ?? []).map((p) => [p.lng, p.lat]) },
});

/** The least height of map a fit keeps visible above an open sheet. */
const visibleBandAboveSheet = 120;

const reducedMotion = () =>
  typeof window !== "undefined" && window.matchMedia?.("(prefers-reduced-motion: reduce)").matches === true;

/** Whether the active document surface is dark, matching the design system's `.dark` / `.light` / system-preference rule. */
function isDarkSurface(root: HTMLElement | null): boolean {
  if (!root) return false;
  if (root.classList.contains("dark")) return true;
  if (root.classList.contains("light")) return false;
  if (root.style.colorScheme === "dark") return true;
  if (root.style.colorScheme === "light") return false;
  return typeof window !== "undefined" && window.matchMedia?.("(prefers-color-scheme: dark)").matches === true;
}

const readDarkSurface = () => typeof document !== "undefined" && isDarkSurface(document.documentElement);

function subscribeDarkSurface(onChange: () => void): () => void {
  if (typeof document === "undefined") return () => undefined;
  const observer = typeof MutationObserver === "undefined" ? undefined : new MutationObserver(onChange);
  observer?.observe(document.documentElement, { attributes: true, attributeFilter: ["class", "style", "data-theme", "data-alpha-theme"] });
  const media = typeof window !== "undefined" && typeof window.matchMedia === "function"
    ? window.matchMedia("(prefers-color-scheme: dark)")
    : undefined;
  media?.addEventListener?.("change", onChange);
  if (typeof window !== "undefined") window.addEventListener("alpha-theme-change", onChange);
  return () => {
    observer?.disconnect();
    media?.removeEventListener?.("change", onChange);
    if (typeof window !== "undefined") window.removeEventListener("alpha-theme-change", onChange);
  };
}

const hexByte = (value: number) => value.toString(16).padStart(2, "0");

/** Invert only HSL lightness (`L -> 1 - L`, preserving hue and saturation) of a `#rrggbb` color so a WebGL canvas under `invert(1) hue-rotate(180deg)` renders the intended dark-surface color without rotating chromatic hues. */
export function invertHexColor(color: string): string {
  const match = /^#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(color.trim());
  if (!match) return color;
  const r = Number.parseInt(match[1] ?? "00", 16);
  const g = Number.parseInt(match[2] ?? "00", 16);
  const b = Number.parseInt(match[3] ?? "00", 16);
  const shift = 255 - (Math.max(r, g, b) + Math.min(r, g, b));
  return `#${hexByte(r + shift)}${hexByte(g + shift)}${hexByte(b + shift)}`;
}

/** Dark-mode filter applied only to `.maplibregl-canvas` when drawing light roadmap raster tiles on a dark surface, keeping DOM markers and controls untouched. */
const rasterDarkCanvasClass = "[&_.maplibregl-canvas]:[filter:invert(1)_hue-rotate(180deg)_brightness(0.95)_contrast(0.9)]";

function resolveCssColor(node: HTMLElement, token: string): string {
  const raw = getComputedStyle(node).getPropertyValue(token).trim();
  if (!raw || typeof document === "undefined") return raw || "currentColor";
  const canvas = document.createElement("canvas");
  canvas.width = 1;
  canvas.height = 1;
  const ctx = canvas.getContext("2d");
  if (!ctx) return raw;
  ctx.clearRect(0, 0, 1, 1);
  ctx.fillStyle = raw;
  ctx.fillRect(0, 0, 1, 1);
  const data = ctx.getImageData(0, 0, 1, 1).data;
  if (!data[3]) return raw;
  return `#${hexByte(data[0] ?? 0)}${hexByte(data[1] ?? 0)}${hexByte(data[2] ?? 0)}`;
}

const pinDotClass = (chosen: boolean) =>
  chosen
    ? "block size-5.5 rounded-full border-2 border-alpha-foreground bg-map shadow-sm dark:border-foreground dark:bg-primary"
    : "block size-5.5 rounded-full border-3 border-map bg-alpha-foreground shadow-sm dark:border-primary dark:bg-background";

function pinElement(pin: MapPin, onClick: () => void): { button: HTMLButtonElement; dot: HTMLSpanElement } {
  const button = document.createElement("button");
  button.type = "button";
  button.setAttribute("aria-label", pin.label);
  button.className = "flex size-11 cursor-pointer items-center justify-center rounded-full p-0 focus-visible:outline-solid focus-visible:outline-focus focus-visible:outline-offset-focus focus-visible:outline-ring";
  const dot = document.createElement("span");
  dot.setAttribute("aria-hidden", "true");
  dot.className = pinDotClass(pin.chosen === true);
  button.append(dot);
  button.addEventListener("click", onClick);
  return { button, dot };
}

/** The map accent, `--primary` in dark themes and `--map` in light themes, resolved to a MapLibre-safe hex color. */
const mapAccent = (node: HTMLElement) => {
  const styles = getComputedStyle(node);
  if (isDarkSurface(node.ownerDocument.documentElement)) {
    const primary = styles.getPropertyValue("--primary").trim();
    if (primary) return resolveCssColor(node, "--primary");
  }
  const raw = styles.getPropertyValue("--map").trim();
  return resolveCssColor(node, raw ? "--map" : "--primary");
};

/** The map canvas background, `--muted`, resolved to a MapLibre-safe hex color. */
const mapLand = (node: HTMLElement) => {
  const raw = getComputedStyle(node).getPropertyValue("--muted").trim();
  return raw ? resolveCssColor(node, "--muted") : "transparent";
};

/** Where the phone is: a dot in the map accent with a high-contrast halo in both light and dark themes. */
function puck(): HTMLElement {
  const element = document.createElement("span");
  element.setAttribute("role", "img");
  element.setAttribute("aria-label", "Your location");
  element.className = "pointer-events-none relative block size-7";
  const spot = document.createElement("span");
  spot.className = "absolute top-1.25 left-1.25 size-4.5 rounded-full border-3 border-alpha-foreground bg-map shadow-sm dark:border-foreground dark:bg-primary";
  element.append(spot);
  return element;
}

interface PinEntry {
  marker: maplibregl.Marker;
  button: HTMLButtonElement;
  dot: HTMLSpanElement;
  chosen: boolean;
  lat: number;
  lng: number;
  label: string;
}

interface Painted {
  readonly markers: Map<string, PinEntry>;
  here: maplibregl.Marker | undefined;
  pins: string;
  spot: string;
  line: MapViewProps["line"] | null;
  route: string;
  camera: string;
  from?: MapViewProps;
}

const unpainted = (): Painted => ({ markers: new Map(), here: undefined, pins: "", spot: "", line: null, route: "", camera: "" });

/** Bring `map` to what `props` shows: only the pins, position, route or camera that changed. */
function paint(map: MapLibre, painted: Painted, props: MapViewProps, onPin: (key: string) => void): void {
  painted.from = props;
  const pins = JSON.stringify(props.pins.map((pin) => [pin.key, pin.at, pin.label, pin.chosen === true]));
  if (pins !== painted.pins) {
    const keep = new Set(props.pins.map((pin) => pin.key));
    for (const [key, entry] of painted.markers) {
      if (!keep.has(key)) {
        entry.marker.remove();
        painted.markers.delete(key);
      }
    }
    for (const pin of props.pins) {
      const chosen = pin.chosen === true;
      const existing = painted.markers.get(pin.key);
      if (existing) {
        if (existing.lat !== pin.at.lat || existing.lng !== pin.at.lng) {
          existing.marker.setLngLat([pin.at.lng, pin.at.lat]);
          existing.lat = pin.at.lat;
          existing.lng = pin.at.lng;
        }
        if (existing.label !== pin.label) {
          existing.button.setAttribute("aria-label", pin.label);
          existing.label = pin.label;
        }
        if (existing.chosen !== chosen) {
          existing.dot.className = pinDotClass(chosen);
          existing.chosen = chosen;
        }
      } else {
        const { button, dot: dotEl } = pinElement(pin, () => onPin(pin.key));
        const marker = new maplibregl.Marker({ element: button }).setLngLat([pin.at.lng, pin.at.lat]).addTo(map);
        painted.markers.set(pin.key, { marker, button, dot: dotEl, chosen, lat: pin.at.lat, lng: pin.at.lng, label: pin.label });
      }
    }
    painted.pins = pins;
  }
  const spot = JSON.stringify(props.here ?? null);
  if (spot !== painted.spot) {
    painted.here?.remove();
    painted.here = props.here === undefined ? undefined
      : new maplibregl.Marker({ element: puck() }).setLngLat([props.here.lng, props.here.lat]).addTo(map);
    painted.spot = spot;
  }
  if (props.line !== painted.line) {
    painted.line = props.line;
    const route = JSON.stringify(props.line ?? []);
    if (route !== painted.route) {
      void map.getSource<GeoJSONSource>("route")?.setData(lineOf(props.line));
      painted.route = route;
    }
  }
  const camera = props.camera;
  if (camera.kind === "keep" || camera.key === painted.camera) return;
  painted.camera = camera.key;
  const motion = (ms: number) => (reducedMotion() ? 0 : ms);
  if (camera.kind === "follow") map.easeTo({ center: [camera.at.lng, camera.at.lat], zoom: Math.max(map.getZoom(), props.followZoom ?? 16), duration: motion(500) });
  else if (camera.kind === "centre") map.easeTo({ center: [camera.at.lng, camera.at.lat], zoom: camera.zoom, offset: [0, -(camera.lift ?? 0)], duration: 0 });
  else if (camera.kind === "northUp") map.easeTo({ bearing: 0, pitch: 0, duration: motion(350) });
  else if (camera.points.length > 0) {
    const bounds = camera.points.reduce((b, p) => b.extend([p.lng, p.lat]), new maplibregl.LngLatBounds());
    const pad = props.fitPadding ?? 48;
    const height = map.getContainer().clientHeight;
    const maxBottom = height > 0 ? Math.max(pad, height - pad - visibleBandAboveSheet) : pad;
    const padding = camera.bottom === undefined
      ? pad
      : { top: pad, left: pad, right: pad, bottom: Math.min(maxBottom, Math.max(pad, camera.bottom)) };
    map.fitBounds(bounds, { padding, maxZoom: camera.maxZoom, duration: motion(350) });
  }
}

/** The pixels between two points of the screen. */
const apart = (a: { x: number; y: number }, b: { x: number; y: number }) => Math.round(Math.hypot(a.x - b.x, a.y - b.y));

/** Whether two cameras are one aim: `paint` goes where a camera says once per kind and key, and keeps still for `keep`. */
const sameAim = (before: MapCamera, after: MapCamera) =>
  before.kind === "keep" || after.kind === "keep" ? before.kind === after.kind : before.kind === after.kind && before.key === after.key;

/** Whether a render with `after` would draw what `before` drew: every prop the same, and the camera the same aim. */
function drawsTheSame(before: MapViewProps, after: MapViewProps): boolean {
  const names = Object.keys(after) as (keyof MapViewProps)[];
  return names.length === Object.keys(before).length
    && names.every((name) => name === "camera" ? sameAim(before.camera, after.camera) : Object.is(before[name], after[name]));
}

/**
 * A map drawn by MapLibre: a vector style or the provider's raster tiles, each tile fetched by `style.tile` and cancelled
 * once out of view, at the provider's tile size, so a high-density screen draws sharp tiles. It pans, pinches, turns and
 * tilts; it shows pins, the phone and a route, goes where `camera` says once per key, and reports its presses. It decides
 * nothing: whether a trouble breaks the map, whether the compass shows and what a press does are its owner's.
 */
interface CameraCarry {
  readonly surface: number;
  readonly center: [number, number];
  readonly zoom: number;
  readonly bearing: number;
  readonly pitch: number;
  readonly cameraKey: string;
}

export const MapView = memo(function MapView(props: MapViewProps) {
  const { label, surface, style, drawn = true, zoomControls = true, compassBottom, children, className } = props;
  const latestRef = useRef(props);
  const [map, setMap] = useState<MapLibre>();
  const [turn, setTurn] = useState({ bearing: 0, pitch: 0 });
  const paintedRef = useRef<Painted>(unpainted());
  const cameraCarryRef = useRef<CameraCarry | undefined>(undefined);
  const dark = useSyncExternalStore(subscribeDarkSurface, readDarkSurface, () => false);
  const styleKey = style.kind === "raster"
    ? `${style.tileSize}/${style.minZoom}/${style.maxZoom}/${style.coarseMaxZoom}/${style.coarsestMaxZoom}`
    : (dark && style.darkUrl ? style.darkUrl : style.url);

  const mount = useCallback((node: HTMLDivElement | null) => {
    if (!node || !drawn) return;
    const protocol = `alphamap${++protocols}`;
    const chosen = latestRef.current.style;
    const opening = latestRef.current.opening;
    const initialCamera = latestRef.current.camera;
    const carried = cameraCarryRef.current?.surface === surface ? cameraCarryRef.current : undefined;
    cameraCarryRef.current = undefined;
    const directCamera = carried === undefined
      ? initialCamera.kind === "centre" && (initialCamera.lift ?? 0) === 0
        ? { center: [initialCamera.at.lng, initialCamera.at.lat] as [number, number], zoom: initialCamera.zoom, key: initialCamera.key }
        : initialCamera.kind === "follow"
          ? { center: [initialCamera.at.lng, initialCamera.at.lat] as [number, number], zoom: Math.max(opening?.zoom ?? 1.5, latestRef.current.followZoom ?? 16), key: initialCamera.key }
          : undefined
      : undefined;
    const darkSurface = isDarkSurface(node.ownerDocument.documentElement);
    const canvasLand = () => {
      const color = mapLand(node);
      return chosen.kind === "raster" && isDarkSurface(node.ownerDocument.documentElement) ? invertHexColor(color) : color;
    };
    const canvasAccent = () => {
      const color = mapAccent(node);
      return chosen.kind === "raster" && isDarkSurface(node.ownerDocument.documentElement) ? invertHexColor(color) : color;
    };
    if (chosen.kind === "raster") {
      maplibregl.addProtocol(protocol, async (params, abort) => {
        const address = /:\/\/tiles\/(\d{1,2})\/(\d{1,7})\/(\d{1,7})$/.exec(params.url);
        if (!address) throw new Error("This is not a map tile.");
        const current = latestRef.current.style;
        if (current.kind !== "raster") throw new Error("Map style changed.");
        const asked = current.tile(Number(address[1]), Number(address[2]), Number(address[3]), abort.signal);
        const bytes = await asked.catch((failure: unknown) => { throw abort.signal.aborted ? new DOMException("The map tile is no longer needed.", "AbortError") : failure; });
        if (abort.signal.aborted) throw new DOMException("The map tile is no longer needed.", "AbortError");
        return { data: bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer };
      });
    }
    let instance: MapLibre;
    let styleLoaded = false;
    try {
      maplibregl.setWorkerUrl(mapWorkerUrl);
      maplibregl.setWorkerCount(1);
      maplibregl.config.MAX_PARALLEL_IMAGE_REQUESTS_PER_FRAME = maplibregl.config.MAX_PARALLEL_IMAGE_REQUESTS;
      instance = new maplibregl.Map({
        container: node, style: styleOf(chosen, protocol, canvasLand(), darkSurface), attributionControl: false, cancelPendingTileRequestsWhileZooming: false,
        center: carried !== undefined ? carried.center : directCamera !== undefined ? directCamera.center : opening === undefined ? [0, 20] : [opening.at.lng, opening.at.lat],
        zoom: carried !== undefined ? carried.zoom : directCamera !== undefined ? directCamera.zoom : opening?.zoom ?? 1.5,
        ...(carried !== undefined ? { bearing: carried.bearing, pitch: carried.pitch } : {}),
        ...(chosen.kind === "raster" ? { minZoom: chosen.minZoom, maxZoom: chosen.maxZoom } : {}),
      });
    } catch {
      if (chosen.kind === "raster") maplibregl.removeProtocol(protocol);
      latestRef.current.onTrouble(surface, { styleLoaded: false, tileError: false, cancelled: false });
      return;
    }
    const pin = (key: string) => latestRef.current.onPin(key);
    let themeObserver: MutationObserver | undefined;
    const syncPaint = () => {
      if (instance.getLayer("route-line")) instance.setPaintProperty("route-line", "line-color", canvasAccent());
      if (instance.getLayer("land")) instance.setPaintProperty("land", "background-color", canvasLand());
    };
    instance.once("style.load", () => {
      styleLoaded = true;
      instance.addSource("route", { type: "geojson", data: lineOf([]) });
      instance.addLayer({ id: "route-line", type: "line", source: "route", paint: { "line-width": 6, "line-color": canvasAccent() } });
      if (typeof MutationObserver !== "undefined") {
        themeObserver = new MutationObserver(syncPaint);
        themeObserver.observe(node.ownerDocument.documentElement, { attributes: true, attributeFilter: ["class", "style", "data-theme", "data-alpha-theme"] });
      }
      window.addEventListener("alpha-theme-change", syncPaint);
      paintedRef.current = unpainted();
      if (carried !== undefined) paintedRef.current.camera = carried.cameraKey;
      else if (directCamera !== undefined) paintedRef.current.camera = directCamera.key;
      paint(instance, paintedRef.current, latestRef.current, pin);
      setMap(instance);
    });
    instance.once("load", () => latestRef.current.onReady(surface));
    instance.on("error", (event) => {
      const cause: unknown = event.error;
      latestRef.current.onTrouble(surface, {
        styleLoaded,
        tileError: "tile" in event || "sourceId" in event,
        cancelled: typeof cause === "object" && cause !== null && "name" in cause && cause.name === "AbortError",
      });
    });
    let down: { x: number; y: number } | undefined;
    const press = (at: maplibregl.LngLat, point: { x: number; y: number }) => {
      down = point;
      latestRef.current.onPress({ lat: at.lat, lng: at.lng });
    };
    const end = () => {
      if (down === undefined) return;
      down = undefined;
      latestRef.current.onPressEnd();
    };
    const moved = (point: { x: number; y: number }) => {
      if (down !== undefined) latestRef.current.onPressMove(apart(down, point));
    };
    instance.on("touchstart", (event) => (event.originalEvent.touches.length === 1 ? press(event.lngLat, event.point) : end()));
    instance.on("touchmove", (event) => moved(event.point));
    instance.on("touchend", end);
    instance.on("touchcancel", end);
    instance.on("mousedown", (event) => { if (event.originalEvent.button === 0) press(event.lngLat, event.point); });
    instance.on("mousemove", (event) => moved(event.point));
    instance.on("mouseup", end);
    instance.on("contextmenu", (event) => {
      event.originalEvent.preventDefault();
      if (down !== undefined) return end();
      latestRef.current.onMenu?.({ lat: event.lngLat.lat, lng: event.lngLat.lng });
    });
    window.addEventListener("mouseup", end);
    instance.on("dragstart", () => latestRef.current.onDragged?.());
    let lastView: MercatorView | undefined;
    const askedAhead = new Set<string>();
    const viewNow = (): MercatorView => {
      const container = instance.getContainer();
      const corners: ReadonlyArray<[number, number]> = [[0, 0], [container.clientWidth, 0], [container.clientWidth, container.clientHeight], [0, container.clientHeight]];
      return { outline: corners.map((corner) => maplibregl.MercatorCoordinate.fromLngLat(instance.unproject(corner))), zoom: instance.getZoom() };
    };
    const askAhead = (moving: boolean) => {
      const current = latestRef.current.style;
      if (current.kind !== "raster" || current.ahead === undefined) return;
      const now = viewNow();
      const before = lastView;
      lastView = moving ? now : undefined;
      const tiles = moving ? (before === undefined ? [] : tilesAhead(before, now, current.ahead.frames, current)) : ringAround(now, current.ahead.ring, current);
      let room = moving ? current.ahead.limit : Infinity;
      for (const { z, x, y } of tiles) {
        const key = `${z}/${x}/${y}`;
        if (room === 0) return;
        if (askedAhead.has(key)) continue;
        askedAhead.add(key);
        room -= 1;
        current.ahead.tile(z, x, y);
      }
    };
    instance.on("move", () => askAhead(true));
    instance.on("idle", () => askAhead(false));
    instance.on("moveend", () => {
      lastView = undefined;
      const bounds = instance.getBounds();
      const centre = instance.getCenter().wrap();
      latestRef.current.onSettled({ north: bounds.getNorth(), south: bounds.getSouth(), east: bounds.getEast(), west: bounds.getWest(), centre: { lat: centre.lat, lng: centre.lng }, zoom: Math.round(instance.getZoom()) });
    });
    const turned = () => {
      const bearing = Math.trunc(instance.getBearing());
      const pitch = Math.trunc(instance.getPitch());
      setTurn((prev) => (prev.bearing === bearing && prev.pitch === pitch ? prev : { bearing, pitch }));
    };
    instance.on("rotate", turned);
    instance.on("pitch", turned);
    turned();
    return () => {
      if (styleLoaded) {
        const centre = instance.getCenter().wrap();
        cameraCarryRef.current = {
          surface,
          center: [centre.lng, centre.lat],
          zoom: instance.getZoom(),
          bearing: instance.getBearing(),
          pitch: instance.getPitch(),
          cameraKey: paintedRef.current.camera,
        };
      }
      window.removeEventListener("mouseup", end);
      window.removeEventListener("alpha-theme-change", syncPaint);
      themeObserver?.disconnect();
      for (const entry of paintedRef.current.markers.values()) entry.marker.remove();
      paintedRef.current.markers.clear();
      paintedRef.current.here?.remove();
      instance.remove();
      if (chosen.kind === "raster") maplibregl.removeProtocol(protocol);
      setMap(undefined);
    };
  }, [drawn, surface]);

  const repaint = (node: HTMLSpanElement | null) => {
    latestRef.current = props;
    if (node && map && paintedRef.current.from !== props) paint(map, paintedRef.current, props, (key) => latestRef.current.onPin(key));
  };

  const northUp = () => {
    map?.easeTo({ bearing: 0, pitch: 0, duration: reducedMotion() ? 0 : 300 });
    map?.getCanvas().focus({ preventScroll: true });
  };

  const compass = map && props.compass(turn.bearing, turn.pitch) && (
    <button type="button" aria-label="Turn map north up" onClick={northUp}
      className={cn(focusRing, "flex size-12 items-center justify-center rounded-full bg-background text-foreground shadow-float ring-1 ring-border active:bg-accent dark:shadow-float-dark")}>
      <svg aria-hidden viewBox="0 0 24 24" className="size-5.5 fill-none stroke-current stroke-2" style={{ transform: `rotate(${-turn.bearing}deg)` }}><path d="M12 3l6 18-6-4-6 4z" strokeLinejoin="round" /></svg>
    </button>
  );

  const rasterDark = style.kind === "raster" && dark;

  return (
    <div className={cn("relative h-72 w-full overflow-hidden rounded-lg bg-muted", className)}>
      <span ref={repaint} hidden />
      <div
        key={styleKey}
        ref={mount}
        role="application"
        aria-label={label}
        data-alpha-own-gesture=""
        data-screen-withheld=""
        data-map-theme={dark ? "dark" : "light"}
        data-map-raster-dark={rasterDark ? "true" : undefined}
        className={cn("size-full", rasterDark && rasterDarkCanvasClass)}
      />
      {map && zoomControls && (
        <div className="absolute top-2 right-2 z-10 flex flex-col gap-1">
          <Button size="icon" variant="outline" aria-label="Zoom in" onClick={() => map.zoomIn(reducedMotion() ? { duration: 0 } : undefined)}><Plus aria-hidden /></Button>
          <Button size="icon" variant="outline" aria-label="Zoom out" onClick={() => map.zoomOut(reducedMotion() ? { duration: 0 } : undefined)}><Minus aria-hidden /></Button>
          {compassBottom === undefined && compass}
        </div>
      )}
      {map && (!zoomControls || compassBottom !== undefined) && compass && (
        <div className="absolute right-4.5 z-10" style={{ bottom: compassBottom === undefined ? undefined : `min(${compassBottom}px, calc(100% - 116px))`, top: compassBottom === undefined ? 8 : undefined }}>{compass}</div>
      )}
      {children}
    </div>
  );
}, drawsTheSame);
