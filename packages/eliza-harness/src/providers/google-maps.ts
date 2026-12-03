import type { IncomingHttpHeaders } from "node:http";

/** A point as Google's Places and Routes APIs name one. */
export interface LatLng { readonly latitude: number; readonly longitude: number }

/** A place the fake answers: its Places id, name, address, where it is, and the words a search for it may use. */
export interface SeededPlace {
  readonly id: string;
  readonly name: string;
  readonly address: string;
  readonly at: LatLng;
  readonly kinds: readonly string[];
  readonly phone?: string;
  readonly website?: string;
  readonly hours?: readonly string[];
}

/** A street address a geocode answers, the nearest one for a reverse lookup. */
export interface SeededAddress { readonly id: string; readonly formatted: string; readonly at: LatLng }

/** What the fake Google Maps Platform holds: the places a search finds and the addresses a geocode finds. */
export interface MapsSeed { readonly places: readonly SeededPlace[]; readonly addresses: readonly SeededAddress[] }

/** One answer of the fake, as the cloud's provider reads it off the wire. */
export interface MapsAnswer { readonly status: number; readonly type: string; readonly body: Uint8Array }

/** Where the QA phone stands: Washington, DC, as each Maps case of the QA matrix names it. */
export const qaHere: LatLng = { latitude: 38.9072, longitude: -77.0369 };

const coffee = ["coffee", "cafe", "café", "espresso"];

/** The places around `qaHere` a QA run's cloud finds: cafes, three Starbucks at different distances, and one address. */
export const qaMaps: MapsSeed = {
  places: [
    { id: "qa-farragut-coffee", name: "Farragut Coffee Bar", address: "1101 17th St NW, Washington, DC 20036, USA", at: { latitude: 38.9080, longitude: -77.0352 }, kinds: coffee, hours: ["Monday: 6:30 AM – 6:00 PM"] },
    { id: "qa-starbucks-16th-k", name: "Starbucks", address: "1600 K St NW, Washington, DC 20006, USA", at: { latitude: 38.9060, longitude: -77.0382 }, kinds: ["starbucks", ...coffee], phone: "+1 202-555-0141" },
    { id: "qa-scott-circle-espresso", name: "Scott Circle Espresso", address: "1500 Massachusetts Ave NW, Washington, DC 20005, USA", at: { latitude: 38.9083, longitude: -77.0331 }, kinds: coffee },
    { id: "qa-logan-cafe", name: "Logan Circle Cafe", address: "1324 P St NW, Washington, DC 20005, USA", at: { latitude: 38.9097, longitude: -77.0300 }, kinds: coffee },
    { id: "qa-starbucks-dupont", name: "Starbucks", address: "1501 Connecticut Ave NW, Washington, DC 20036, USA", at: { latitude: 38.9101, longitude: -77.0437 }, kinds: ["starbucks", ...coffee], phone: "+1 202-555-0177" },
    { id: "qa-starbucks-metro-center", name: "Starbucks", address: "1201 F St NW, Washington, DC 20004, USA", at: { latitude: 38.8977, longitude: -77.0285 }, kinds: ["starbucks", ...coffee] },
    { id: "qa-farragut-west-station", name: "Farragut West Station", address: "900 18th St NW, Washington, DC 20006, USA", at: { latitude: 38.9013, longitude: -77.0397 }, kinds: ["metro", "station", "subway"] },
  ],
  addresses: [{ id: "qa-address-1150-16th", formatted: "1150 16th St NW, Washington, DC 20036, USA", at: { latitude: 38.9071, longitude: -77.0368 } }],
};

const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==", "base64");
const tileSession = "qa-tile-session";
const speeds: Readonly<Record<string, number>> = { DRIVE: 9, WALK: 1.4, BICYCLE: 4.5, TWO_WHEELER: 9 };

function metersBetween(a: LatLng, b: LatLng): number {
  const radians = Math.PI / 180;
  const h = Math.sin((b.latitude - a.latitude) * radians / 2) ** 2 + Math.cos(a.latitude * radians) * Math.cos(b.latitude * radians) * Math.sin((b.longitude - a.longitude) * radians / 2) ** 2;
  return 2 * 6_371_000 * Math.asin(Math.min(1, Math.sqrt(h)));
}

function encodedPolyline(points: readonly LatLng[]): string {
  let text = "";
  let previous = [0, 0];
  for (const point of points) {
    const scaled = [Math.round(point.latitude * 1e5), Math.round(point.longitude * 1e5)];
    for (const delta of [scaled[0] - previous[0], scaled[1] - previous[1]]) {
      let value = delta < 0 ? ~(delta << 1) : delta << 1;
      while (value >= 0x20) {
        text += String.fromCharCode((0x20 | (value & 0x1f)) + 63);
        value >>= 5;
      }
      text += String.fromCharCode(value + 63);
    }
    previous = scaled;
  }
  return text;
}

const folded = (text: string) => text.toLowerCase().normalize("NFD").replace(/\p{Diacritic}/gu, "");
const matches = (query: string, place: SeededPlace) => {
  const asked = folded(query.trim());
  return [place.name, ...place.kinds].some((word) => asked.includes(folded(word))) || (asked.length >= 3 && folded(place.name).includes(asked));
};

const googlePlace = (place: SeededPlace) => ({
  id: place.id, displayName: { text: place.name, languageCode: "en" }, formattedAddress: place.address, location: place.at,
  ...(place.website === undefined ? {} : { websiteUri: place.website }),
  ...(place.phone === undefined ? {} : { internationalPhoneNumber: place.phone }),
  ...(place.hours === undefined ? {} : { regularOpeningHours: { weekdayDescriptions: place.hours } }),
});

const geocoded = (address: SeededAddress) => ({ place_id: address.id, formatted_address: address.formatted, geometry: { location: { lat: address.at.latitude, lng: address.at.longitude } } });

const record = (value: unknown): Record<string, unknown> => (typeof value === "object" && value !== null && !Array.isArray(value) ? value as Record<string, unknown> : {});
const latLngOf = (value: unknown): LatLng | undefined => {
  const point = record(value);
  return typeof point.latitude === "number" && typeof point.longitude === "number" ? { latitude: point.latitude, longitude: point.longitude } : undefined;
};

function json(status: number, body: unknown): MapsAnswer {
  return { status, type: "application/json", body: Buffer.from(JSON.stringify(body)) };
}

function searched(seed: MapsSeed, asked: Record<string, unknown>): MapsAnswer {
  const query = typeof asked.textQuery === "string" ? asked.textQuery : "";
  const center = latLngOf(record(record(asked.locationBias).circle).center);
  const found = seed.places.filter((place) => matches(query, place));
  const ranked = asked.rankPreference === "DISTANCE" && center !== undefined ? found.toSorted((a, b) => metersBetween(center, a.at) - metersBetween(center, b.at)) : found;
  const page = typeof asked.pageSize === "number" ? asked.pageSize : 20;
  return json(200, ranked.length === 0 ? {} : { places: ranked.slice(0, page).map(googlePlace) });
}

function nearby(seed: MapsSeed, asked: Record<string, unknown>): MapsAnswer {
  const circle = record(record(asked.locationRestriction).circle);
  const center = latLngOf(circle.center);
  const radius = typeof circle.radius === "number" ? circle.radius : 0;
  if (center === undefined) return json(400, { error: { code: 400, status: "INVALID_ARGUMENT" } });
  const within = seed.places.filter((place) => metersBetween(center, place.at) <= radius).toSorted((a, b) => metersBetween(center, a.at) - metersBetween(center, b.at));
  const count = typeof asked.maxResultCount === "number" ? asked.maxResultCount : 20;
  return json(200, within.length === 0 ? {} : { places: within.slice(0, count).map(googlePlace) });
}

function geocode(seed: MapsSeed, url: URL): MapsAnswer {
  const point = /^(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)$/.exec(url.searchParams.get("latlng") ?? "");
  if (point !== null) {
    const at = { latitude: Number(point[1]), longitude: Number(point[2]) };
    const nearest = seed.addresses.toSorted((a, b) => metersBetween(at, a.at) - metersBetween(at, b.at))[0];
    return json(200, nearest === undefined ? { status: "ZERO_RESULTS", results: [] } : { status: "OK", results: [geocoded(nearest)] });
  }
  const query = folded(url.searchParams.get("address") ?? "");
  const found = [
    ...seed.addresses.filter((address) => folded(address.formatted).includes(query)),
    ...seed.places.filter((place) => folded(place.address).includes(query) || folded(place.name).includes(query)).map((place) => ({ id: place.id, formatted: place.address, at: place.at })),
  ];
  return json(200, found.length === 0 ? { status: "ZERO_RESULTS", results: [] } : { status: "OK", results: found.map(geocoded) });
}

function routed(asked: Record<string, unknown>): MapsAnswer {
  const from = latLngOf(record(record(asked.origin).location).latLng);
  const to = latLngOf(record(record(asked.destination).location).latLng);
  const speed = speeds[typeof asked.travelMode === "string" ? asked.travelMode : "DRIVE"];
  if (from === undefined || to === undefined) return json(400, { error: { code: 400, status: "INVALID_ARGUMENT" } });
  if (speed === undefined) return json(200, {});
  const corner = { latitude: to.latitude, longitude: from.longitude };
  const legs = [metersBetween(from, corner), metersBetween(corner, to)].map(Math.round);
  const distanceMeters = legs[0] + legs[1];
  const northward = to.latitude >= from.latitude ? "north" : "south";
  const turn = (to.longitude >= from.longitude) === (to.latitude >= from.latitude) ? "RIGHT" : "LEFT";
  return json(200, {
    routes: [{
      distanceMeters, duration: `${Math.max(1, Math.round(distanceMeters / speed))}s`, staticDuration: `${Math.max(1, Math.round(distanceMeters / speed))}s`,
      polyline: { encodedPolyline: encodedPolyline([from, corner, to]) },
      legs: [{
        steps: [
          { distanceMeters: legs[0], startLocation: { latLng: from }, navigationInstruction: { maneuver: "DEPART", instructions: `Head ${northward} on 16th St NW` } },
          { distanceMeters: legs[1], startLocation: { latLng: corner }, navigationInstruction: { maneuver: `TURN_${turn}`, instructions: `Turn ${turn.toLowerCase()} onto K St NW` } },
        ],
      }],
    }],
  });
}

function parsed(body: string): Record<string, unknown> {
  try {
    return record(JSON.parse(body));
  } catch {
    return {};
  }
}

/**
 * Google Maps Platform as the local cloud's `google` Maps provider calls it, faked once at that network boundary:
 * Places text and nearby search and details, Geocoding, Routes and Map Tiles, under `/{host}.googleapis.com`, answering
 * from `seed` to whoever holds `key`.
 */
export function googleMapsFake(seed: MapsSeed, key: string) {
  return (method: string, url: URL, headers: IncomingHttpHeaders, body: string): MapsAnswer | undefined => {
    const route = `${method} ${url.pathname}`;
    const held = headers["x-goog-api-key"] ?? url.searchParams.get("key");
    const operation = (answer: () => MapsAnswer) => (held === key ? answer() : json(403, { error: { code: 403, status: "PERMISSION_DENIED" } }));
    if (route === "POST /places.googleapis.com/v1/places:searchText") return operation(() => searched(seed, parsed(body)));
    if (route === "POST /places.googleapis.com/v1/places:searchNearby") return operation(() => nearby(seed, parsed(body)));
    const detail = /^\/places\.googleapis\.com\/v1\/places\/([^/]+)$/.exec(url.pathname);
    if (method === "GET" && detail !== null) {
      return operation(() => {
        const place = seed.places.find((one) => one.id === decodeURIComponent(detail[1]));
        return place === undefined ? json(404, { error: { code: 404, status: "NOT_FOUND" } }) : json(200, googlePlace(place));
      });
    }
    if (route === "GET /maps.googleapis.com/maps/api/geocode/json") return operation(() => geocode(seed, url));
    if (route === "POST /routes.googleapis.com/directions/v2:computeRoutes") return operation(() => routed(parsed(body)));
    if (route === "POST /tile.googleapis.com/v1/createSession") {
      return operation(() => json(200, { session: tileSession, expiry: String(Math.floor(Date.now() / 1000) + 86_400), tileWidth: 256, tileHeight: 256, imageFormat: "png" }));
    }
    if (method === "GET" && /^\/tile\.googleapis\.com\/v1\/2dtiles\/\d+\/\d+\/\d+$/.test(url.pathname)) {
      return operation(() => (url.searchParams.get("session") === tileSession ? { status: 200, type: "image/png", body: png } : json(401, { error: { code: 401, status: "UNAUTHENTICATED" } })));
    }
    if (route === "GET /tile.googleapis.com/tile/v1/viewport") return operation(() => json(200, { copyright: "Map data ©2026 QA", maxZoomRects: [{ maxZoom: 21 }] }));
    return undefined;
  };
}
