// spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"
import type { LocationErrorEvent, LocationPlugin, LocationResult } from "@elizaos/os-bridges";
import type { CloudClient } from "../../src/platform/cloud.vibe";
import { type Faked, plugin, rejection } from "./phone.ts";
import { type Route, readJsonBody } from "./routes.ts";

type Capabilities = Awaited<ReturnType<CloudClient["mapsCapabilities"]>>;
type CloudPlace = Awaited<ReturnType<CloudClient["mapsPlacesSearch"]>>["places"][number];
type CloudRoute = Awaited<ReturnType<CloudClient["mapsRoutes"]>>["routes"][number];

const attribution = "Map data from the test provider";
const tilePng = Uint8Array.from(
  atob("iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAYAAABccqhmAAACYUlEQVR42u3UIQEAAAjAMPpnRSDwUIAGTKzAxSOrB/gpRAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAMAARAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAMAARAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAMAAhAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAMAAAAMADAAwAMAAAAMADAAwAMAAAAMADAAwAMAAAAMADAAwAMAAAAMADAAwAMAAAAMADAAwAMAAAAMADAAwAMAAAAMADAAwAMAAAAMADAAwAMAAwAAAAwAMADAAwAAAAwAMADAAwAAAAwAMADAAwAAAAwAMADAAwAAAAwAMADAAwAAAAwAMADAAwAAAAwAMADAAwAAAAwAMADAAwAAAAwAMADAAwADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAAADAAwAMADAAIDLAsPWOSLCWR+EAAAAAElFTkSuQmCC"),
  (char) => char.charCodeAt(0),
);

/** A place as the fake Cloud Maps answers it, typed by eliza's own schema. */
export function cloudPlace(id: string, name: string, latitude: number, longitude: number, phone?: string, more: Pick<CloudPlace, "address" | "openingHours" | "website"> = {}): CloudPlace {
  return { providerId: "test-open", id, name, coordinate: { latitude, longitude }, attribution, fetchedAt: 1, ...(phone === undefined ? {} : { phone }), ...more };
}

/** A route of `steps` steps along a straight line from `from` to `to`, `meters` long. */
export function cloudRoute(id: string, from: CloudPlace["coordinate"], to: CloudPlace["coordinate"], meters: number, steps: number): CloudRoute {
  const at = (share: number) => ({ latitude: from.latitude + (to.latitude - from.latitude) * share, longitude: from.longitude + (to.longitude - from.longitude) * share });
  return {
    providerId: "test-open", id, from, to, mode: "drive", geometry: [from, to], distanceMeters: meters, durationSeconds: meters / 10,
    steps: Array.from({ length: steps }, (_, index) => ({
      instruction: index === 0 ? "Head north" : index === steps - 1 ? "Arrive" : "Turn left", coordinate: at(index / Math.max(1, steps - 1)), distanceMeters: meters / steps,
      maneuver: index === 0 ? "depart" : index === steps - 1 ? "arrive" : "left",
    })),
    attribution, fetchedAt: 1, traffic: "none",
  };
}

/** What the fake Cloud Maps holds and how it behaves; a journey changes it between steps. */
export interface MapsScene {
  reply?: Route;
  /** The coverage the account's deployment answers. */
  coverage: Capabilities;
  /** Every place a search can find, by the words of its name. */
  places: CloudPlace[];
  /** The routes a plan answers, in order. */
  routes: CloudRoute[];
  /** A directions reply may arrive after guidance ended. */
  routeAnswer?: Promise<void>;
  /** Searches answer 429 with this wait in seconds, once each, while it is set. */
  limited: number | undefined;
  /** What each Maps request asked, by its route, and the request key it carried. */
  readonly asked: { path: string; key: string | null; body: unknown }[];
  /** Where the fake phone is. */
  here: { latitude: number; longitude: number; accuracy: number } | undefined;
  /** Where the network says the phone is when GPS is absent. */
  network?: { latitude: number; longitude: number; accuracy: number };
  /** When set, a network location read waits for this answer. */
  networkAnswer?: Promise<void>;
  /** Whether Android currently grants Alpha location permission. */
  allowed: "granted" | "denied" | "prompt";
  permissionRead?: () => Promise<void>;
  watchAnswer?: () => Promise<void>;
  clearAnswer?: Promise<void>;
  /** When set, Android's location prompt stays open until it settles. */
  answer?: Promise<void>;
  /** How precisely Android lets Alpha locate the phone, once location is allowed. */
  precision: "precise" | "approximate";
  /** The page's listeners of the fake location plugin. */
  readonly listeners: Set<(result: LocationResult) => void>;
  /** The native watches the page started and has not cleared. */
  readonly watches: Set<string>;
  /** Alpha's screen-off guidance service: the session running with its notification, the arrival notices shown, and whether the owner opened Alpha from the notification. */
  readonly guidance: { session: string | undefined; title: string; text: string; arrivals: string[]; opened: boolean | string; failNextRead?: boolean; stop?: (reason: string) => void };
  /** Receipt for an arrival notification while the guidance service is still running. */
  arrivalAnswer?: Promise<void>;
  /** Tiles answer 429 with this wait in seconds, once each, while it is set. */
  tilesLimited: number | undefined;
  /** Tiles answer 402 insufficient_credits while true. */
  tilesInsufficientCredits?: boolean;
  tilesAllowanceUntil?: number;
  /** The max-age, in seconds, Cloud's tile answers name, as Google's do; none while 0. */
  tileMaxAge: number;
  tileAnswer?: Promise<void>;
  /** How many times the page read the coverage. */
  coverageReads: number;
  coverageAnswer?: Promise<void>;
  /** Tiles answer 503, naming a wait of a second, this many more times, as Cloud does while it prepares an account's tiles. */
  tilesUnavailable: number;
  /** The tiles the page fetched, as `z/x/y`. */
  readonly tiles: string[];
  /** The deployment describes and serves what eliza's own does (`cloud-worker` providers/maps.vibe, `describeMaps`), Google's or the open data's by its provider; a Google one draws its map when `coverage` has tiles. */
  credited?: boolean;
}

const operator = "Alpha Cloud";
/** What eliza's cloud names for each of its providers (`cloud-worker` providers/maps.vibe and maps-osm.vibe). */
const credits = {
  google: { attribution: "Google Maps", sources: { data: "Google Maps", search: "Google Places API", routing: "Google Routes API" }, by: "Google" },
  osm: { attribution: "© OpenStreetMap contributors (ODbL). Search: Nominatim. Routing: GraphHopper.", sources: { data: "OpenStreetMap", search: "Nominatim", routing: "GraphHopper" }, by: operator },
} as const;

/** What each of eliza's providers covers, whatever the deployment calls it. */
const world: [number, number, number, number] = [-180, -85.0511, 180, 85.0511];

/** The bus every transit route of Google's rides, whatever its ends, and what it says of it, as `transitOf` and `stepsOf` put Google's own answer. */
const bus = { line: "1", vehicle: "bus", headsign: "Saint Roman", departureStop: "Place d'Armes", arrivalStop: "Casino" } as const;
const ride = `Take the ${bus.vehicle} ${bus.line} toward ${bus.headsign} from ${bus.departureStop} to ${bus.arrivalStop}.`;

const onGoogle = ({ coverage }: MapsScene) => coverage.available && coverage.providerId.endsWith("google");
const servedBy = ({ coverage }: MapsScene) => (coverage.available ? coverage.providerId : "test-open");
const isTravel = (asked: unknown): asked is CloudRoute["mode"] => asked === "drive" || asked === "walk" || asked === "bicycle" || asked === "transit";
/** Whether the deployment draws a map of its own: of eliza's providers, Google's alone does. */
const drawsMap = (scene: MapsScene) => scene.credited !== true || onGoogle(scene);
/** A refusal of eliza's cloud (`cloud-worker` http/refusal.vibe) that no wait mends. */
const refusal = (status: number, error: string, errorDescription: string) => Response.json({ error, errorDescription, retryable: false }, { status });
const creditOf = (scene: MapsScene) => (scene.credited === true ? credits[onGoogle(scene) ? "google" : "osm"].attribution : attribution);

/** The coverage as eliza's cloud describes it: transit, its timetables, live traffic and, where `credited`, a map and place lookup come with Google alone. */
function described(scene: MapsScene): Capabilities {
  const { coverage, credited } = scene;
  if (!coverage.available) return coverage;
  const google = onGoogle(scene);
  const { sources, by } = credits[google ? "google" : "osm"];
  const { tiles, ...untiled } = coverage;
  const capabilities = google ? { ...coverage.capabilities, modes: ["drive", "walk", "bicycle", "transit"] as const, traffic: "live" as const, transit: "scheduled" as const } : coverage.capabilities;
  return {
    ...(credited === true ? untiled : coverage),
    capabilities: credited === true ? { ...capabilities, map: google && tiles !== undefined, placeLookup: google, distanceRank: true } : capabilities,
    ...(credited === true ? {
      ...(google && tiles !== undefined ? { tiles: { ...tiles, maxZoom: 22, attribution: "Map data © Google" } } : {}),
      attribution: creditOf(scene), sources, regions: [{ ...coverage.regions[0], bounds: world }],
      disclosure: {
        recipients: [{ role: "gateway", name: "Cloud maps", operator }, { role: "search", name: sources.search, operator: by }, { role: "routing", name: sources.routing, operator: by }],
        cloudRecords: "operation-and-result-code",
      },
    } : {}),
  };
}

/** The steps of `route` as Google's routes end in every way of travel: the whole way, then the arrival itself. */
function googleSteps(route: CloudRoute): CloudRoute["steps"] {
  const way = route.steps.slice(0, -1);
  const travelled = route.mode === "transit"
    ? [{ instruction: ride, coordinate: route.from, distanceMeters: route.distanceMeters, transit: bus }]
    : way.map((step) => ({ ...step, distanceMeters: Math.round(route.distanceMeters / way.length) }));
  return [...travelled, { instruction: "Arrive at your destination.", coordinate: route.to, distanceMeters: 0, maneuver: "arrive" }];
}

/** `route` planned in the way asked, as eliza's cloud answers it: Google times a drive by live traffic. */
function plannedRoute(scene: MapsScene, route: CloudRoute, mode: CloudRoute["mode"]): CloudRoute {
  const live = onGoogle(scene) && mode === "drive";
  const planned = { ...route, mode };
  return {
    ...planned, providerId: servedBy(scene), attribution: creditOf(scene), traffic: live ? "live" : "none", ...(live ? { staticDurationSeconds: route.durationSeconds } : {}),
    ...(onGoogle(scene) ? { steps: googleSteps(planned) } : {}),
  };
}

const weekdays = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"];
/** The cafe's hours as each provider gives them: OpenStreetMap's own tag, or Google's line for each day, joined (`placeOf`). */
const hours = { osm: "Mo-Su 07:30-19:00", google: weekdays.map((day) => `${day}: 7:30 AM – 7:00 PM`).join("; ") };

export const harbour = cloudPlace("test:harbour", "Harbour Cafe", 43.7312, 7.4211, "+377 93 15 00 00",
  { address: "6 Quai Antoine 1er, Monaco", openingHours: hours.osm, website: "https://harbour-cafe.example/" });
export const gallery = cloudPlace("test:gallery", "Harbour Gallery", 43.7333, 7.4167, undefined, { address: "11 Rue Grimaldi, Monaco" });

export function mapsScene(): MapsScene {
  return {
    coverage: {
      available: true, providerId: "test-open", connectionId: "conn_testtesttesttest01", revision: "1", attribution,
      sources: { data: "Test data", search: "Test search", routing: "Test routing" },
      disclosure: { recipients: [{ role: "search", name: "Test search", operator: "Test" }], cloudRecords: "operation-and-result-code" },
      regions: [{ id: "mc", name: "Monaco", bounds: [7.40, 43.70, 7.45, 43.76] }],
      capabilities: {
        map: false, search: true, placeDetails: true, geocode: true, reverseGeocode: true, placeLookup: true,
        modes: ["drive", "walk", "bicycle"], alternatives: true, traffic: "none", transit: "none", offline: { map: false, search: false, routing: false },
      },
    },
    places: [harbour, gallery],
    routes: [cloudRoute("default", { latitude: 43.7300, longitude: 7.4200 }, harbour.coordinate, 1900, 4)],
    limited: undefined,
    asked: [],
    here: { latitude: 43.7300, longitude: 7.4200, accuracy: 8 },
    allowed: "granted",
    precision: "precise",
    listeners: new Set(),
    watches: new Set(),
    guidance: { session: undefined, title: "", text: "", arrivals: [], opened: false },
    tilesLimited: undefined,
    tileMaxAge: 60,
    coverageReads: 0,
    tilesUnavailable: 0,
    tiles: [],
  };
}

/** The page's speech synthesis as a recorder: what it was asked to read aloud, in order, and how often it was cut off. */
export function speech(): { readonly spoken: string[]; cancels: number } {
  const heard = { spoken: [] as string[], cancels: 0 };
  class Utterance { constructor(readonly text: string) {} }
  Object.assign(globalThis, {
    SpeechSynthesisUtterance: Utterance,
    speechSynthesis: { speak: (said: Utterance) => { heard.spoken.push(said.text); }, cancel: () => { heard.cancels += 1; } },
  });
  return heard;
}

/** The fake phone moves to `latitude, longitude`, and its open watches report it. */
export function move(scene: MapsScene, latitude: number, longitude: number, accuracy = 8, timestamp = 0) {
  scene.here = { latitude, longitude, accuracy };
  for (const told of scene.listeners) told({ coords: { latitude, longitude, accuracy, timestamp }, cached: false });
}

async function asked(scene: MapsScene, request: Request, url: URL): Promise<unknown> {
  const body: unknown = request.method === "POST" ? await readJsonBody(request) : undefined;
  scene.asked.push({ path: url.pathname, key: request.headers.get("idempotency-key"), body });
  return body;
}

/** Cloud Maps as eliza's cloud answers it, raw JSON in eliza's own shapes: a place's phone, website and hours come with its details alone. */
export function mapsRoutes(scene: MapsScene, now: () => number): Route[] {
  const rateLimited = (wait: number) => Response.json(
    { error: "rate_limited", ...(wait > 0 ? { retryAt: now() + wait * 1000 } : {}) },
    { status: 429, ...(wait > 0 ? { headers: { "retry-after": new Date(now() + wait * 1000).toUTCString() } } : {}) },
  );
  return [
    (request, url) => scene.reply?.(request, url),
    (request, url) => {
      if (request.method !== "GET" || url.pathname !== "/api/v1/maps/capabilities") return;
      scene.coverageReads += 1;
      return scene.coverageAnswer?.then(() => Response.json(described(scene))) ?? Response.json(described(scene));
    },
    (request, url) => {
      if (request.method !== "POST" || url.pathname !== "/api/v1/maps/places/search") return;
      return asked(scene, request, url).then((body) => {
        if (scene.limited !== undefined) {
          const wait = scene.limited;
          scene.limited = undefined;
          return rateLimited(wait);
        }
        const query = typeof body === "object" && body !== null && "query" in body ? String(body.query).toLowerCase() : "";
        const providerId = servedBy(scene);
        return Response.json({ providerId, attribution: creditOf(scene), places: scene.places.filter((place) => place.name.toLowerCase().includes(query))
          .map(({ phone: _phone, website: _website, openingHours: _hours, ...place }) => ({ ...place, attribution: creditOf(scene), providerId })) });
      });
    },
    (request, url) => {
      if (request.method !== "POST" || url.pathname !== "/api/v1/maps/places/details") return;
      return asked(scene, request, url).then((body) => {
        const id = typeof body === "object" && body !== null && "id" in body ? String(body.id) : "";
        const providerId = servedBy(scene);
        const found = scene.places.find((place) => place.id === id);
        const openingHours = onGoogle(scene) && found?.openingHours === hours.osm ? hours.google : found?.openingHours;
        return Response.json({ providerId, attribution: creditOf(scene), place: found ? { ...found, openingHours, attribution: creditOf(scene), providerId } : null });
      });
    },
    (request, url) => {
      if (request.method !== "POST" || url.pathname !== "/api/v1/maps/routes") return;
      return asked(scene, request, url).then(async (body) => {
        if (scene.routeAnswer) await scene.routeAnswer;
        const mode = typeof body === "object" && body !== null && "mode" in body && isTravel(body.mode) ? body.mode : undefined;
        if (mode === "transit" && !onGoogle(scene)) return refusal(422, "unsupported_mode", "Unsupported mode.");
        return scene.routes.length === 0
          ? Response.json({ error: { code: "NoRoute", message: "no route" } }, { status: 422 })
          : Response.json({ providerId: servedBy(scene), attribution: creditOf(scene), routes: scene.routes.map((route) => plannedRoute(scene, route, mode ?? route.mode)) });
      });
    },
    (request, url) => {
      const tile = /^\/api\/v1\/maps\/tiles\/(\d+)\/(\d+)\/(\d+)$/.exec(url.pathname);
      if (request.method !== "GET" || tile === null) return;
      if (!drawsMap(scene)) return refusal(404, "capability_unavailable", "Capability unavailable.");
      scene.tiles.push(`${tile[1]}/${tile[2]}/${tile[3]}`);
      if (scene.tilesAllowanceUntil !== undefined && scene.tilesAllowanceUntil > now()) {
        return Response.json({ error: "allowance_exhausted", resetsAt: scene.tilesAllowanceUntil }, { status: 402 });
      }
      if (scene.tilesInsufficientCredits) {
        return Response.json({ error: "insufficient_credits", errorDescription: "Insufficient credits.", retryable: false }, { status: 402 });
      }
      if (scene.tilesUnavailable > 0) {
        scene.tilesUnavailable -= 1;
        return Response.json({ error: "service_unavailable", retryAt: now() + 1000 }, { status: 503, headers: { "retry-after": new Date(now() + 1000).toUTCString() } });
      }
      if (scene.tilesLimited !== undefined) {
        const wait = scene.tilesLimited;
        scene.tilesLimited = undefined;
        return rateLimited(wait);
      }
      const cacheControl = scene.tileMaxAge > 0 ? `private, max-age=${scene.tileMaxAge}` : "no-store";
      const answer = new Response(tilePng, { headers: { "content-type": "image/png", "cache-control": cacheControl } });
      return scene.tileAnswer?.then(() => answer) ?? answer;
    },
    (request, url) => {
      if (request.method !== "POST" || url.pathname !== "/api/v1/maps/tiles/viewport") return;
      return asked(scene, request, url).then(() => drawsMap(scene)
        ? Response.json({ providerId: servedBy(scene), copyright: scene.credited === true ? "Map data ©2026 Google" : "Map data ©2026 Test" })
        : refusal(404, "capability_unavailable", "Capability unavailable."));
    },
  ];
}

/** `ElizaLocation` of eliza's Android package: its permission, which Maps and Settings read, one watch per call, and the positions the scene moves to. */
export function elizaLocation(scene: MapsScene, now: () => number): Faked {
  return plugin<LocationPlugin, { locationChange: LocationResult; error: LocationErrorEvent }>((emit, onUnplug) => {
    const told = (result: LocationResult) => emit("locationChange", result);
    let next = 0;
    onUnplug?.(() => {
      scene.watches.clear();
      scene.listeners.delete(told);
    });
    return {
      checkPermissions: async () => {
        const answer = { location: scene.allowed, accuracy: scene.precision };
        if (scene.permissionRead) await scene.permissionRead();
        return answer;
      },
      requestPermissions: async () => {
        await scene.answer;
        if (scene.allowed === "prompt") scene.allowed = "granted";
        return { location: scene.allowed, accuracy: scene.precision };
      },
      getCurrentPosition: async (options) => {
        const rough = options?.accuracy === "low";
        if (rough && scene.networkAnswer !== undefined) await scene.networkAnswer;
        const found = rough ? scene.network : scene.here;
        if (!found || scene.allowed !== "granted") {
          emit("error", { code: "TIMEOUT", message: "Location request timed out" });
          throw rejection("TIMEOUT");
        }
        return { coords: { ...found, timestamp: now() }, cached: false };
      },
      watchPosition: async () => {
        if (scene.watchAnswer) await scene.watchAnswer();
        if (scene.allowed !== "granted") return Promise.reject(rejection("PERMISSION_DENIED"));
        const watchId = `w${++next}`;
        scene.watches.add(watchId);
        scene.listeners.add(told);
        const here = scene.here;
        if (here) void Promise.resolve().then(() => { if (scene.watches.has(watchId)) told({ coords: { ...here, timestamp: now() }, cached: false }); });
        return { watchId };
      },
      clearWatch: async ({ watchId }) => {
        if (scene.clearAnswer) await scene.clearAnswer;
        scene.watches.delete(watchId);
        if (scene.watches.size === 0) scene.listeners.delete(told);
      },
      removeAllListeners: () => {
        scene.watches.clear();
        scene.listeners.delete(told);
        return Promise.resolve();
      },
    };
  });
}

/** `AlphaMapsTransport` of Alpha's host: the foreground service that guides with the screen off, and its notification's Stop. */
export function alphaMapsTransport(scene: MapsScene): Faked {
  return (emit) => {
    const guidance = scene.guidance;
    guidance.stop = (reason) => {
      const session = guidance.session;
      guidance.session = undefined;
      if (session !== undefined) emit("navigationStopped", { sessionId: session, reason });
    };
    return {
      navigationAvailability: () => Promise.resolve({ background: true }),
      startNavigation: ({ sessionId, title, text }: { sessionId: string; title: string; text: string }) => {
        Object.assign(guidance, { session: sessionId, title, text });
        return Promise.resolve();
      },
      updateNavigation: ({ sessionId, title, text }: { sessionId: string; title: string; text: string }) => {
        const active = guidance.session === sessionId;
        if (active) Object.assign(guidance, { title, text });
        return Promise.resolve({ active });
      },
      navigationArrived: ({ text }: { text: string }) => {
        guidance.arrivals.push(text);
        return Promise.resolve(scene.arrivalAnswer).then(() => ({ shown: true }));
      },
      stopNavigation: ({ sessionId }: { sessionId: string }) => {
        const stopped = guidance.session === sessionId;
        if (stopped) guidance.session = undefined;
        return Promise.resolve({ stopped });
      },
      consumeNavigationOpen: () => {
        if (guidance.failNextRead) {
          guidance.failNextRead = false;
          return Promise.reject(rejection("UNAVAILABLE"));
        }
        const tapped = guidance.opened;
        guidance.opened = false;
        const sessionId = typeof tapped === "string" ? tapped : guidance.session;
        return Promise.resolve({ open: Boolean(tapped), sessionId });
      },
    };
  };
}
