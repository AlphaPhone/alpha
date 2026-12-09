// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import http from "node:http";
import type { AddressInfo } from "node:net";

/** One geocoding entry as OpenStreetMap Nominatim's `/search?format=jsonv2&addressdetails=1` lists it. */
export interface NominatimPlace {
  readonly place_id: number;
  readonly lat: string;
  readonly lon: string;
  readonly name: string;
  readonly display_name: string;
  readonly importance: number;
  readonly address: Readonly<{
    readonly city?: string;
    readonly state?: string;
    readonly country: string;
    readonly country_code: string;
  }>;
}

/** One timeseries entry in MET Norway's Locationforecast 2.0 compact response. */
export interface MetTimeseriesEntry {
  readonly time: string;
  readonly data: {
    readonly instant: {
      readonly details: {
        readonly air_temperature: number;
        readonly relative_humidity?: number;
        readonly wind_speed?: number;
      };
    };
    readonly next_1_hours?: {
      readonly summary: { readonly symbol_code: string };
      readonly details?: { readonly precipitation_amount?: number; readonly probability_of_precipitation?: number };
    };
    readonly next_6_hours?: {
      readonly summary: { readonly symbol_code: string };
      readonly details?: { readonly precipitation_amount?: number; readonly probability_of_precipitation?: number };
    };
    readonly next_12_hours?: {
      readonly summary: { readonly symbol_code: string };
      readonly details?: { readonly probability_of_precipitation?: number };
    };
  };
}

/** Recorded HTTP request seen by the loopback MET Norway / Nominatim emulator. */
export interface RecordedMetRequest {
  readonly url: URL;
  readonly userAgent: string;
  readonly accept: string;
  readonly acceptLanguage: string;
}

/** What the next request answers instead of the emulated MET Norway / Nominatim API. */
export type MetWeatherFault =
  | { readonly kind: "status"; readonly status: number }
  | { readonly kind: "body"; readonly body: string }
  | { readonly kind: "oversized"; readonly bytes: number }
  | { readonly kind: "redirect"; readonly location: string }
  | { readonly kind: "drop" };

/** Loopback MET Norway Locationforecast 2.0 and OpenStreetMap Nominatim emulator. */
export interface FakeMetWeather {
  readonly base: string;
  readonly requests: RecordedMetRequest[];
  readonly faults: MetWeatherFault[];
  stop(): Promise<void>;
}

function matchesNominatimQuery(place: NominatimPlace, query: string): boolean {
  const cleaned = query.trim().toLowerCase();
  if (cleaned === "") return false;
  const tokens = cleaned
    .split(/[,\s]+/)
    .map((part) => part.trim())
    .filter((part) => part !== "");
  const haystack = [
    place.name,
    place.display_name,
    place.address.city ?? "",
    place.address.state ?? "",
    place.address.country,
    place.address.country_code,
  ]
    .join(" ")
    .toLowerCase();
  const aliasTokens: Readonly<Record<string, string>> = {
    ca: "california",
    ny: "new york",
    uk: "united kingdom",
    us: "united states",
    usa: "united states",
  };
  return tokens.every((token) => haystack.includes(token) || haystack.includes(aliasTokens[token] ?? token));
}

function isIdentifyingUserAgent(value: string): boolean {
  const trimmed = value.trim();
  if (trimmed.length < 8) return false;
  return !/^(?:node|undici|curl|wget|python|okhttp)/i.test(trimmed);
}

/** Start the loopback MET Norway + Nominatim network-boundary emulator. */
export async function startMetWeather(at: {
  readonly places: readonly NominatimPlace[];
  readonly timeseries: readonly MetTimeseriesEntry[];
  readonly updatedAt?: string;
}): Promise<FakeMetWeather> {
  const requests: RecordedMetRequest[] = [];
  const faults: MetWeatherFault[] = [];
  const server = http.createServer((request, response) => {
    const url = new URL(request.url ?? "/", "http://met-weather");
    const userAgent = typeof request.headers["user-agent"] === "string" ? request.headers["user-agent"] : "";
    const accept = typeof request.headers.accept === "string" ? request.headers.accept : "";
    const acceptLanguage = typeof request.headers["accept-language"] === "string" ? request.headers["accept-language"] : "";
    requests.push({ url, userAgent, accept, acceptLanguage });

    const answer = (status: number, body: string) =>
      response.writeHead(status, { "content-type": "application/json" }).end(body);

    const fault = faults.shift();
    if (fault?.kind === "drop") return request.socket.destroy();
    if (fault?.kind === "status") return answer(fault.status, JSON.stringify({ error: "Service Unavailable" }));
    if (fault?.kind === "body") return answer(200, fault.body);
    if (fault?.kind === "redirect") return response.writeHead(302, { location: fault.location }).end();
    if (fault?.kind === "oversized") {
      response.writeHead(200, { "content-type": "application/json" });
      const chunk = "a".repeat(16 * 1024);
      let remaining = fault.bytes;
      while (remaining > 0) {
        const piece = remaining >= chunk.length ? chunk : "a".repeat(remaining);
        response.write(piece);
        remaining -= piece.length;
      }
      response.end();
      return;
    }

    if (request.method !== "GET") return answer(405, JSON.stringify({ error: "Method not allowed" }));
    if (!isIdentifyingUserAgent(userAgent)) {
      return answer(403, JSON.stringify({ error: "Forbidden: identifying User-Agent header is required" }));
    }

    if (url.pathname === "/search") {
      const q = url.searchParams.get("q") ?? "";
      const limit = Math.max(1, Math.min(Number(url.searchParams.get("limit") ?? "8") || 8, 20));
      const matched = at.places.filter((place) => matchesNominatimQuery(place, q)).slice(0, limit);
      return answer(200, JSON.stringify(matched));
    }

    if (url.pathname === "/weatherapi/locationforecast/2.0/compact") {
      const latRaw = url.searchParams.get("lat");
      const lonRaw = url.searchParams.get("lon");
      const lat = latRaw === null ? Number.NaN : Number(latRaw);
      const lon = lonRaw === null ? Number.NaN : Number(lonRaw);
      if (!Number.isFinite(lat) || !Number.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) {
        return answer(422, JSON.stringify({ error: "Invalid lat/lon coordinates" }));
      }
      return answer(
        200,
        JSON.stringify({
          type: "Feature",
          geometry: { type: "Point", coordinates: [lon, lat, 0] },
          properties: {
            meta: {
              updated_at: at.updatedAt ?? "2026-12-09T12:00:00Z",
              units: {
                air_temperature: "celsius",
                relative_humidity: "%",
                wind_speed: "m/s",
                precipitation_amount: "mm",
              },
            },
            timeseries: at.timeseries,
          },
        }),
      );
    }

    return answer(404, JSON.stringify({ error: "Not found" }));
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address() as AddressInfo;
  return {
    base: `http://127.0.0.1:${port}`,
    requests,
    faults,
    stop: () =>
      new Promise<void>((resolve) => {
        server.closeAllConnections();
        server.close(() => resolve());
      }),
  };
}
