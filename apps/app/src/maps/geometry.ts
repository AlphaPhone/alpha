// spec/app/maps/navigation.md, "A fix moves guidance only when it is precise, fresh and close: arrival within 25 meters, a turn passed within 40 meters or after two fixes beyond 60, the route left beyond 75"

/** A point in whole millionths of a degree, as every Maps machine keeps one. */
export interface Point {
  readonly lat: number;
  readonly lng: number;
}

/** A route's shape and the points where its steps begin, as the shell keeps them beside the machine's summary. */
export interface Shape {
  readonly line: readonly Point[];
  readonly turns: readonly Point[];
}

const earth = 6_371_000;
const farAway = 1_000_000;
/** Two runs of a route within this many meters of each other are the same road. */
const sameRoad = 1;
const radians = (micro: number) => (micro / 1e6) * (Math.PI / 180);

/** Wrap longitude in degrees into `[-180, 180]`, preserving `+180` and avoiding `-0`. @throws {never} */
export function normalizeLng(lng: number): number {
  if (!Number.isFinite(lng)) return 0;
  let wrapped = ((lng + 180) % 360 + 360) % 360 - 180;
  if (wrapped === -180 && lng > 0) wrapped = 180;
  return wrapped || 0;
}

/** Where `p` lies in meters east and north of `origin`, wrapping across the antimeridian. */
function local(origin: Point, p: Point): [number, number] {
  let dlng = p.lng - origin.lng;
  if (dlng > 180_000_000) dlng -= 360_000_000;
  else if (dlng < -180_000_000) dlng += 360_000_000;
  return [radians(dlng) * Math.cos(radians(origin.lat)) * earth, radians(p.lat - origin.lat) * earth];
}

/** The distance between two points, in whole meters. @throws {never} */
export function meters(a: Point, b: Point): number {
  const [x, y] = local(a, b);
  return Math.round(Math.hypot(x, y));
}

/** The distance from `p` to the segment `a`–`b`, how far along it the nearest point lies, and its length, in meters. */
function toSegment(p: Point, a: Point, b: Point): { away: number; along: number; length: number } {
  const [bx, by] = local(a, b);
  const [px, py] = local(a, p);
  const length = Math.hypot(bx, by);
  const t = length === 0 ? 0 : Math.max(0, Math.min(1, (px * bx + py * by) / (length * length)));
  return { away: Math.hypot(px - t * bx, py - t * by), along: t * length, length };
}

/** How many meters along `line`, at `from` or later, `p` stands: where the line runs over the same road twice, on the earlier run. */
function alongLine(p: Point, line: readonly Point[], from: number): number {
  let nearest = Number.POSITIVE_INFINITY;
  let found = from;
  let passed = 0;
  for (let at = 1; at < line.length; at++) {
    const start = line[at - 1];
    const end = line[at];
    if (start === undefined || end === undefined) continue;
    const { away, along, length } = toSegment(p, start, end);
    if (passed + along >= from && away < nearest - sameRoad) {
      nearest = away;
      found = passed + along;
    }
    passed += length;
  }
  return found;
}

/** The distance from `p` to the nearest point of `line`, in whole meters. @throws {never} */
export function toLine(p: Point, line: readonly Point[]): number {
  const first = line[0];
  if (first === undefined) return farAway;
  if (line.length === 1) return meters(p, first);
  let nearest = Number.POSITIVE_INFINITY;
  for (let at = 1; at < line.length; at++) {
    const start = line[at - 1];
    const end = line[at];
    if (start !== undefined && end !== undefined) nearest = Math.min(nearest, toSegment(p, start, end).away);
  }
  return Math.round(nearest);
}

/**
 * A fix measured against the step a session is on: the meters to the next turn, how far past the turn it stands
 * along the route, to the route and to its end. Each is a whole number of meters, as guidance.md's `Reading` holds.
 * @throws {never}
 */
export function measured(p: Point, shape: Shape, step: number): { toStep: number; beyond: number; toRoute: number; toEnd: number } {
  const end = shape.line.at(-1);
  if (end === undefined) return { toStep: farAway, beyond: 0, toRoute: farAway, toEnd: farAway };
  const prev = shape.turns[step - 1];
  const ahead = shape.turns[step] ?? end;
  const turnAt = alongLine(ahead, shape.line, prev === undefined ? 0 : alongLine(prev, shape.line, 0));
  const beyond = Math.max(0, Math.round(alongLine(p, shape.line, 0) - turnAt));
  return { toStep: meters(p, ahead), beyond, toRoute: toLine(p, shape.line), toEnd: meters(p, end) };
}

/** A route's length and time, and where each step begins and how far it runs. */
interface Course {
  readonly meters: number;
  readonly seconds: number;
  readonly turns: readonly { readonly at: Point; readonly meters: number }[];
}

/** What is left of a route from where the phone was last seen, with the turn `index` next: the meters to that turn, by the share of its leg still ahead, and the meters and seconds to the end. @throws {never} */
export function remainingOf(way: Course, index: number, here: Point | undefined): { readonly metersLeft: number; readonly secondsLeft: number; readonly toTurn: number } {
  const turn = way.turns[index];
  const prev = way.turns[index - 1];
  const leg = prev?.meters ?? 0;
  const away = here === undefined || turn === undefined ? undefined : meters(here, turn.at);
  const straight = prev === undefined || turn === undefined ? 0 : meters(prev.at, turn.at);
  const toTurn = away === undefined ? leg : prev === undefined ? away : straight === 0 ? leg : Math.min(leg, Math.round(leg * away / straight));
  const metersLeft = toTurn + (index === 0 ? way.meters : way.turns.slice(index).reduce((sum, step) => sum + step.meters, 0));
  return { metersLeft, secondsLeft: way.meters <= 0 ? way.seconds : Math.round(way.seconds * (metersLeft / way.meters)), toTurn };
}

/** `text` as a point when it reads `latitude, longitude` within the globe. @throws {never} */
export function pointIn(text: string): Point | undefined {
  const found = /^\s*([+-]?(?:\d+(?:\.\d+)?|\.\d+))\s*,\s*([+-]?(?:\d+(?:\.\d+)?|\.\d+))\s*$/.exec(text);
  if (!found) return undefined;
  const [lat, lng] = [Number(found[1]), Number(found[2])];
  if (!Number.isFinite(lat) || !Number.isFinite(lng) || Math.abs(lat) > 90 || Math.abs(lng) > 180) return undefined;
  return { lat: Math.round(lat * 1e6) || 0, lng: Math.round(lng * 1e6) || 0 };
}

/** A point as Cloud's coordinate, in degrees. @throws {never} */
export function coordinateOf(p: Point) {
  return { latitude: p.lat / 1e6, longitude: p.lng / 1e6 };
}

/** Cloud's coordinate as a point. @throws {never} */
export function pointOf(c: { readonly latitude: number; readonly longitude: number }): Point {
  const lat = Math.max(-90, Math.min(90, Number.isFinite(c.latitude) ? c.latitude : 0));
  const lng = normalizeLng(c.longitude);
  return { lat: Math.round(lat * 1e6) || 0, lng: Math.round(lng * 1e6) || 0 };
}

/** A point as degrees, as the map draws it. @throws {never} */
export function degreesOf(p: Point): { lat: number; lng: number } {
  return { lat: p.lat / 1e6, lng: p.lng / 1e6 };
}

/** Where a map first stands: a point in degrees and a zoom. */
export interface Opening {
  readonly at: { readonly lat: number; readonly lng: number };
  readonly zoom: number;
}

/** Where the camera settled: its centre in degrees and its whole zoom. */
interface Settled {
  readonly centre: { readonly lat: number; readonly lng: number };
  readonly zoom: number;
}

/** Default initial North America framing, slightly closer on raster tiles. */
const firstOpenings = { raster: { at: { lat: 45, lng: -98 }, zoom: 2 }, vector: { at: { lat: 45, lng: -98 }, zoom: 2.4 } } as const;

const mercatorLimit = 85.051129;
const toRadians = (degrees: number) => (Math.max(-mercatorLimit, Math.min(mercatorLimit, degrees)) * Math.PI) / 180;
const mercatorY = (lat: number) => Math.log(Math.tan(Math.PI / 4 + toRadians(lat) / 2));

/** Where a new map surface first stands: where the last one's camera settled, or North America when none has. @throws {never} */
export function openingOf(settled: Settled | undefined, kind: keyof typeof firstOpenings): Opening {
  return settled === undefined ? firstOpenings[kind] : { at: settled.centre, zoom: settled.zoom };
}

/** The raster tile MapLibre draws first at `opening`: the one under its middle, at the zoom a raster of `tileSize` covers it with. @throws {never} */
export function tileUnder(opening: Opening, raster: { readonly tileSize: number; readonly minZoom: number; readonly maxZoom: number }): { z: number; x: number; y: number } {
  const zoom = Math.max(raster.minZoom, Math.min(raster.maxZoom, opening.zoom));
  const z = Math.max(0, raster.minZoom, Math.min(raster.maxZoom, Math.round(zoom + Math.log2(512 / raster.tileSize))));
  const n = 2 ** z;
  const x = Math.min(n - 1, Math.floor(((normalizeLng(opening.at.lng) + 180) / 360) * n));
  const y = Math.min(n - 1, Math.max(0, Math.floor(((1 - mercatorY(opening.at.lat) / Math.PI) / 2) * n)));
  return { z, x, y };
}
