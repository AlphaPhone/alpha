// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import {
  type CommonLoopbackFault,
  answerJson,
  applyCommonLoopbackFault,
  startLoopbackHttpServer,
} from "./loopback-http.ts";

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
export type OpenMeteoFault = CommonLoopbackFault;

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
  const server = await startLoopbackHttpServer((request, response) => {
    const url = new URL(request.url ?? "/", "http://open-meteo");
    requests.push(url);
    const fault = faults.shift();
    if (applyCommonLoopbackFault(request, response, fault, JSON.stringify({ error: true, reason: "Service Unavailable" }))) return;
    if (request.method !== "GET") return answerJson(response, 405, JSON.stringify({ error: true, reason: "Method not allowed" }));
    if (url.pathname === "/v1/search") {
      const name = url.searchParams.get("name") ?? "";
      const count = Number(url.searchParams.get("count") ?? "10");
      const results = at.places.filter((place) => place.name.toLowerCase() === name.toLowerCase()).slice(0, count);
      return answerJson(response, 200, JSON.stringify(results.length === 0 ? { generationtime_ms: 0.1 } : { results, generationtime_ms: 0.1 }));
    }
    if (url.pathname === "/v1/forecast") {
      const latitude = Number(url.searchParams.get("latitude"));
      const longitude = Number(url.searchParams.get("longitude"));
      if (!Number.isFinite(latitude) || !Number.isFinite(longitude) || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) {
        return answerJson(response, 400, JSON.stringify({ error: true, reason: "Latitude must be in range of -90 to 90°. Longitude must be in range of -180 to 180°." }));
      }
      const days = Number(url.searchParams.get("forecast_days") ?? "7");
      return answerJson(response, 200, JSON.stringify({ latitude, longitude, timezone: at.forecast.timezone, current: at.forecast.current, daily: forecastDays(days, at.forecast) }));
    }
    return answerJson(response, 404, JSON.stringify({ error: true, reason: "Not found" }));
  });
  return { base: server.base, requests, faults, stop: () => server.stop() };
}
