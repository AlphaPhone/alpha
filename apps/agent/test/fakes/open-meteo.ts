// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import http from "node:http";
import type { AddressInfo } from "node:net";

/** One geocoding result as Open-Meteo's `/v1/search` lists it. */
export interface OpenMeteoPlace {
  readonly name: string;
  readonly admin1: string;
  readonly country: string;
  readonly country_code: string;
  readonly latitude: number;
  readonly longitude: number;
  readonly population: number;
}

/** A forecast as Open-Meteo's `/v1/forecast` returns it for the fields `WEATHER_LOOKUP` asks. */
export interface OpenMeteoForecast {
  readonly timezone: string;
  readonly current: Readonly<Record<string, number>>;
  readonly daily: Readonly<Record<string, readonly (string | number)[]>>;
}

/** What the next request answers instead of the emulated API. */
export type OpenMeteoFault = { readonly kind: "status"; readonly status: number } | { readonly kind: "body"; readonly body: string } | { readonly kind: "drop" };

/** Open-Meteo's geocoding and forecast APIs at one loopback origin, as a weather proxy holding the key serves them. */
export interface FakeOpenMeteo {
  readonly base: string;
  readonly requests: URL[];
  readonly faults: OpenMeteoFault[];
  stop(): Promise<void>;
}

const forecastDays = (count: number, forecast: OpenMeteoForecast) =>
  Object.fromEntries(Object.entries(forecast.daily).map(([key, values]) => [key, values.slice(0, count)]));

/** Start the fake: `places` answer name searches by exact name, `forecast` answers every coordinate. */
export async function startOpenMeteo(at: { readonly places: readonly OpenMeteoPlace[]; readonly forecast: OpenMeteoForecast }): Promise<FakeOpenMeteo> {
  const requests: URL[] = [];
  const faults: OpenMeteoFault[] = [];
  const server = http.createServer((request, response) => {
    const url = new URL(request.url ?? "/", "http://open-meteo");
    requests.push(url);
    const answer = (status: number, body: string) => response.writeHead(status, { "content-type": "application/json" }).end(body);
    const fault = faults.shift();
    if (fault?.kind === "drop") return request.socket.destroy();
    if (fault?.kind === "status") return answer(fault.status, JSON.stringify({ error: true, reason: "Service Unavailable" }));
    if (fault?.kind === "body") return answer(200, fault.body);
    if (request.method !== "GET") return answer(405, JSON.stringify({ error: true, reason: "Method not allowed" }));
    if (url.pathname === "/v1/search") {
      const name = url.searchParams.get("name") ?? "";
      const count = Number(url.searchParams.get("count") ?? "10");
      const results = at.places.filter((place) => place.name.toLowerCase() === name.toLowerCase()).slice(0, count);
      return answer(200, JSON.stringify(results.length === 0 ? { generationtime_ms: 0.1 } : { results, generationtime_ms: 0.1 }));
    }
    if (url.pathname === "/v1/forecast") {
      const latitude = Number(url.searchParams.get("latitude"));
      const longitude = Number(url.searchParams.get("longitude"));
      if (!Number.isFinite(latitude) || !Number.isFinite(longitude) || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) {
        return answer(400, JSON.stringify({ error: true, reason: "Latitude must be in range of -90 to 90°. Longitude must be in range of -180 to 180°." }));
      }
      const days = Number(url.searchParams.get("forecast_days") ?? "7");
      return answer(200, JSON.stringify({ latitude, longitude, timezone: at.forecast.timezone, current: at.forecast.current, daily: forecastDays(days, at.forecast) }));
    }
    return answer(404, JSON.stringify({ error: true, reason: "Not found" }));
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address() as AddressInfo;
  return {
    base: `http://127.0.0.1:${port}`,
    requests,
    faults,
    stop: () => new Promise<void>((resolve) => { server.closeAllConnections(); server.close(() => resolve()); }),
  };
}
