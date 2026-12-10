// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { type AgentAction, asRecord, readNumber, readString } from "./types.ts";

/** Eliza action name for looking up live current weather and short-term forecast. */
export const WEATHER_LOOKUP_ACTION = "WEATHER_LOOKUP";

/** Default and maximum forecast day horizon supported by `WEATHER_LOOKUP`. */
export const WEATHER_DEFAULT_DAYS = 3;
export const WEATHER_MAX_DAYS = 7;

const WEATHER_CONTEXTS = ["general"];
const DEFAULT_TIMEOUT_MS = 8_000;
const MAX_RESPONSE_BYTES = 256 * 1024;
const DEFAULT_MET_ORIGIN = "https://api.met.no";
const DEFAULT_NOMINATIM_ORIGIN = "https://nominatim.openstreetmap.org";
const FAHRENHEIT_COUNTRIES = new Set(["US", "PR", "VI", "GU", "AS", "BS", "KY", "LR", "PW", "FM", "MH"]);

/** Identifying User-Agent sent to MET Norway and OpenStreetMap Nominatim: the one Alpha's Maps sends to OpenStreetMap (`AndroidMapsTileLoader.USER_AGENT`). */
export const ALPHA_WEATHER_USER_AGENT = "AlphaMaps/1.0 (+https://alphacompute.ai)";

/** Credit MET Norway's CC BY 4.0 forecast and OpenStreetMap's ODbL geocoding require with their data. */
export const MET_NO_ATTRIBUTION = "Weather data from MET Norway (CC BY 4.0); places \u00a9 OpenStreetMap contributors (ODbL).";
const HOUR_MS = 3_600_000;

const CITY_ALIASES: Readonly<Record<string, string>> = {
  sf: "San Francisco",
  nyc: "New York",
  la: "Los Angeles",
  dc: "Washington",
};

const REGION_ABBREVIATIONS: Readonly<Record<string, string>> = {
  al: "alabama",
  ak: "alaska",
  az: "arizona",
  ar: "arkansas",
  ca: "california",
  co: "colorado",
  ct: "connecticut",
  de: "delaware",
  dc: "district of columbia",
  fl: "florida",
  ga: "georgia",
  hi: "hawaii",
  id: "idaho",
  il: "illinois",
  in: "indiana",
  ia: "iowa",
  ks: "kansas",
  ky: "kentucky",
  la: "louisiana",
  me: "maine",
  md: "maryland",
  ma: "massachusetts",
  mi: "michigan",
  mn: "minnesota",
  ms: "mississippi",
  mo: "missouri",
  mt: "montana",
  ne: "nebraska",
  nv: "nevada",
  nh: "new hampshire",
  nj: "new jersey",
  nm: "new mexico",
  ny: "new york",
  nc: "north carolina",
  nd: "north dakota",
  oh: "ohio",
  ok: "oklahoma",
  or: "oregon",
  pa: "pennsylvania",
  ri: "rhode island",
  sc: "south carolina",
  sd: "south dakota",
  tn: "tennessee",
  tx: "texas",
  ut: "utah",
  vt: "vermont",
  va: "virginia",
  wa: "washington",
  wv: "west virginia",
  wi: "wisconsin",
  wy: "wyoming",
  uk: "united kingdom",
  us: "united states",
  usa: "united states",
};

const WMO_WEATHER_DESCRIPTIONS: Readonly<Record<number, string>> = {
  0: "Clear sky",
  1: "Mainly clear",
  2: "Partly cloudy",
  3: "Overcast",
  45: "Fog",
  48: "Depositing rime fog",
  51: "Light drizzle",
  53: "Moderate drizzle",
  55: "Dense drizzle",
  56: "Light freezing drizzle",
  57: "Dense freezing drizzle",
  61: "Light rain",
  63: "Moderate rain",
  65: "Heavy rain",
  66: "Light freezing rain",
  67: "Heavy freezing rain",
  71: "Light snow",
  73: "Moderate snow",
  75: "Heavy snow",
  77: "Snow grains",
  80: "Light rain showers",
  81: "Moderate rain showers",
  82: "Heavy rain showers",
  85: "Light snow showers",
  86: "Heavy snow showers",
  95: "Thunderstorm",
  96: "Thunderstorm with slight hail",
  99: "Thunderstorm with heavy hail",
};

interface MetSymbolMapping {
  readonly weatherCode: number;
  readonly condition: string;
  readonly severity: number;
}

const MET_SYMBOL_MAPPINGS: Readonly<Record<string, MetSymbolMapping>> = {
  clearsky: { weatherCode: 0, condition: "Clear sky", severity: 1 },
  fair: { weatherCode: 1, condition: "Mainly clear", severity: 2 },
  partlycloudy: { weatherCode: 2, condition: "Partly cloudy", severity: 3 },
  cloudy: { weatherCode: 3, condition: "Overcast", severity: 4 },
  fog: { weatherCode: 45, condition: "Fog", severity: 5 },
  lightrainshowers: { weatherCode: 80, condition: "Light rain showers", severity: 6 },
  lightrain: { weatherCode: 61, condition: "Light rain", severity: 7 },
  rainshowers: { weatherCode: 81, condition: "Moderate rain showers", severity: 8 },
  rain: { weatherCode: 63, condition: "Moderate rain", severity: 9 },
  heavyrainshowers: { weatherCode: 82, condition: "Heavy rain showers", severity: 10 },
  heavyrain: { weatherCode: 65, condition: "Heavy rain", severity: 11 },
  lightsleetshowers: { weatherCode: 80, condition: "Light sleet showers", severity: 12 },
  lightsleet: { weatherCode: 66, condition: "Light sleet", severity: 13 },
  sleetshowers: { weatherCode: 81, condition: "Sleet showers", severity: 14 },
  sleet: { weatherCode: 66, condition: "Sleet", severity: 15 },
  heavysleetshowers: { weatherCode: 82, condition: "Heavy sleet showers", severity: 16 },
  heavysleet: { weatherCode: 67, condition: "Heavy sleet", severity: 17 },
  lightsnowshowers: { weatherCode: 85, condition: "Light snow showers", severity: 18 },
  lightsnow: { weatherCode: 71, condition: "Light snow", severity: 19 },
  snowshowers: { weatherCode: 85, condition: "Snow showers", severity: 20 },
  snow: { weatherCode: 73, condition: "Moderate snow", severity: 21 },
  heavysnowshowers: { weatherCode: 86, condition: "Heavy snow showers", severity: 22 },
  heavysnow: { weatherCode: 75, condition: "Heavy snow", severity: 23 },
  lightrainshowersandthunder: { weatherCode: 95, condition: "Light rain showers and thunder", severity: 24 },
  lightrainandthunder: { weatherCode: 95, condition: "Light rain and thunder", severity: 25 },
  rainshowersandthunder: { weatherCode: 95, condition: "Rain showers and thunder", severity: 26 },
  rainandthunder: { weatherCode: 95, condition: "Rain and thunder", severity: 27 },
  heavyrainshowersandthunder: { weatherCode: 95, condition: "Heavy rain showers and thunder", severity: 28 },
  heavyrainandthunder: { weatherCode: 95, condition: "Heavy rain and thunder", severity: 29 },
  lightssleetshowersandthunder: { weatherCode: 95, condition: "Light sleet showers and thunder", severity: 30 },
  lightsleetshowersandthunder: { weatherCode: 95, condition: "Light sleet showers and thunder", severity: 30 },
  lightsleetandthunder: { weatherCode: 95, condition: "Light sleet and thunder", severity: 31 },
  sleetshowersandthunder: { weatherCode: 95, condition: "Sleet showers and thunder", severity: 32 },
  sleetandthunder: { weatherCode: 95, condition: "Sleet and thunder", severity: 33 },
  heavysleetshowersandthunder: { weatherCode: 95, condition: "Heavy sleet showers and thunder", severity: 34 },
  heavysleetandthunder: { weatherCode: 95, condition: "Heavy sleet and thunder", severity: 35 },
  lightssnowshowersandthunder: { weatherCode: 95, condition: "Light snow showers and thunder", severity: 36 },
  lightsnowshowersandthunder: { weatherCode: 95, condition: "Light snow showers and thunder", severity: 36 },
  lightsnowandthunder: { weatherCode: 95, condition: "Light snow and thunder", severity: 37 },
  snowshowersandthunder: { weatherCode: 95, condition: "Snow showers and thunder", severity: 38 },
  snowandthunder: { weatherCode: 95, condition: "Snow and thunder", severity: 39 },
  heavysnowshowersandthunder: { weatherCode: 95, condition: "Heavy snow showers and thunder", severity: 40 },
  heavysnowandthunder: { weatherCode: 95, condition: "Heavy snow and thunder", severity: 41 },
};

/** Temperature unit selection for weather reports. */
export type WeatherUnits = "fahrenheit" | "celsius";

/** Current conditions snapshot returned by `WeatherBackend`. */
export interface WeatherCurrent {
  readonly temperatureF: number;
  readonly temperatureC: number;
  readonly feelsLikeF: number;
  readonly feelsLikeC: number;
  readonly humidityPercent: number | null;
  readonly windMph: number | null;
  readonly windKmh: number | null;
  readonly weatherCode: number;
  readonly condition: string;
}

/** One daily forecast entry returned by `WeatherBackend`. */
export interface WeatherDayForecast {
  readonly date: string;
  readonly highF: number;
  readonly highC: number;
  readonly lowF: number;
  readonly lowC: number;
  readonly precipitationProbabilityPercent: number | null;
  readonly weatherCode: number;
  readonly condition: string;
}

/** Complete weather report returned by `WeatherBackend`. */
export interface WeatherReport {
  readonly locationLabel: string;
  readonly countryCode: string;
  readonly latitude: number;
  readonly longitude: number;
  readonly timeZone: string;
  readonly preferredUnits: WeatherUnits;
  readonly current: WeatherCurrent;
  readonly daily: readonly WeatherDayForecast[];
  readonly attribution: string | null;
}

/** Input query accepted by `WeatherBackend.lookup`. */
export interface WeatherLookupQuery {
  readonly location?: string;
  readonly latitude?: number;
  readonly longitude?: number;
  readonly days: number;
  readonly units?: WeatherUnits;
}

/** Typed fail-closed error raised by weather lookups. */
export class WeatherError extends Error {
  readonly code: string;

  constructor(code: string, message: string) {
    super(message);
    this.name = "WeatherError";
    this.code = code;
  }
}

/** Live weather lookup backend contract. */
export interface WeatherBackend {
  lookup(query: WeatherLookupQuery, signal?: AbortSignal): Promise<WeatherReport>;
}

/** Map a WMO weather interpretation code to a concise human-readable description. */
export function describeWmoWeatherCode(code: number): string {
  return WMO_WEATHER_DESCRIPTIONS[Math.trunc(code)] ?? "Conditions unavailable";
}

/** Map a MET Norway Locationforecast 2.0 symbol code to a WMO code and human-readable condition. */
export function describeMetSymbolCode(symbolCode: string): { readonly weatherCode: number; readonly condition: string } {
  const base = symbolCode.trim().toLowerCase().replace(/_(?:day|night|polartwilight)$/, "");
  const mapped = MET_SYMBOL_MAPPINGS[base];
  if (mapped === undefined) {
    return { weatherCode: -1, condition: "Conditions unavailable" };
  }
  return { weatherCode: mapped.weatherCode, condition: mapped.condition };
}

function metSymbolSeverity(symbolCode: string): number {
  const base = symbolCode.trim().toLowerCase().replace(/_(?:day|night|polartwilight)$/, "");
  return MET_SYMBOL_MAPPINGS[base]?.severity ?? 0;
}

/** Parse a place query such as `"San Francisco, CA"` into a geocodable place name and optional region hint. */
export function parseLocationQuery(raw: string): { readonly place: string; readonly regionHint?: string } {
  const cleaned = raw.trim().replace(/\s+/g, " ");
  const alias = CITY_ALIASES[cleaned.toLowerCase()];
  if (alias !== undefined) return { place: alias };
  const comma = cleaned.indexOf(",");
  if (comma < 0) return { place: cleaned };
  const place = cleaned.slice(0, comma).trim();
  const hint = cleaned.slice(comma + 1).trim();
  const aliasedPlace = CITY_ALIASES[place.toLowerCase()] ?? place;
  return hint === "" ? { place: aliasedPlace } : { place: aliasedPlace, regionHint: hint };
}

function toCelsius(fahrenheit: number): number {
  return Math.round(((fahrenheit - 32) * 5) / 9);
}

function toFahrenheit(celsius: number): number {
  return Math.round((celsius * 9) / 5 + 32);
}

function toKmh(mph: number): number {
  return Math.round(mph * 1.60934);
}

function msToMph(metersPerSecond: number): number {
  return Math.round(metersPerSecond * 2.23694);
}

function msToKmh(metersPerSecond: number): number {
  return Math.round(metersPerSecond * 3.6);
}

function computeFeelsLikeCelsius(tempC: number, humidityPercent: number | undefined, windMs: number | undefined): number {
  const tempF = (tempC * 9) / 5 + 32;
  if (windMs !== undefined && tempF <= 50) {
    const windMph = windMs * 2.23694;
    if (windMph >= 3) {
      const windPower = windMph ** 0.16;
      const chillF = 35.74 + 0.6215 * tempF - 35.75 * windPower + 0.4275 * tempF * windPower;
      return ((chillF - 32) * 5) / 9;
    }
  }
  if (humidityPercent !== undefined && tempF >= 80 && humidityPercent >= 40) {
    const t = tempF;
    const rh = humidityPercent;
    const heatIndexF =
      -42.379
      + 2.04901523 * t
      + 10.14333127 * rh
      - 0.22475541 * t * rh
      - 0.00683783 * t * t
      - 0.05481717 * rh * rh
      + 0.00122874 * t * t * rh
      + 0.00085282 * t * rh * rh
      - 0.00000199 * t * t * rh * rh;
    return ((heatIndexF - 32) * 5) / 9;
  }
  return tempC;
}

function formatMetCoordinate(value: number): string {
  const rounded = Math.round(value * 10_000) / 10_000;
  return String(Object.is(rounded, -0) ? 0 : rounded);
}

interface GeocodeHit {
  readonly name: string;
  readonly admin1: string;
  readonly country: string;
  readonly countryCode: string;
  readonly latitude: number;
  readonly longitude: number;
  readonly population: number;
}

function matchesRegionHint(hit: GeocodeHit, regionHint: string): boolean {
  const tokens = regionHint
    .toLowerCase()
    .split(/[,\s]+/)
    .map((part) => part.trim())
    .filter((part) => part !== "");
  if (tokens.length === 0) return false;
  const admin = hit.admin1.toLowerCase();
  const country = hit.country.toLowerCase();
  const code = hit.countryCode.toLowerCase();
  const fullHint = regionHint.toLowerCase();
  const expandedFull = REGION_ABBREVIATIONS[fullHint] ?? fullHint;
  if (admin === expandedFull || country === expandedFull || code === fullHint) return true;
  return tokens.every((token) => {
    const expanded = REGION_ABBREVIATIONS[token] ?? token;
    return admin.includes(expanded) || country.includes(expanded) || code === token;
  });
}

function selectBestGeocodeHit(hits: readonly GeocodeHit[], regionHint: string | undefined): GeocodeHit | undefined {
  if (hits.length === 0) return undefined;
  if (regionHint !== undefined) {
    const matching = hits.filter((hit) => matchesRegionHint(hit, regionHint));
    if (matching.length > 0) {
      return matching.slice().sort((a, b) => b.population - a.population)[0];
    }
  }
  return hits[0];
}

function formatLocationLabel(hit: GeocodeHit): string {
  const parts = [hit.name];
  if (hit.admin1 !== "" && hit.admin1.toLowerCase() !== hit.name.toLowerCase()) {
    parts.push(hit.admin1);
  }
  if (hit.country !== "") {
    parts.push(hit.country);
  }
  return parts.join(", ");
}

/** Options for selecting the weather backend. */
export interface WeatherBackendOptions {
  readonly backend?: WeatherBackend;
  readonly environment?: Readonly<Record<string, string | undefined>>;
}

function parseWeatherOrigin(raw: string, envName = "ALPHA_WEATHER_BASE_URL"): string {
  let parsed: URL;
  try {
    parsed = new URL(raw);
  } catch {
    throw new WeatherError("WEATHER_INVALID_URL", `${envName} must be an absolute URL.`);
  }
  if (parsed.username !== "" || parsed.password !== "") {
    throw new WeatherError("WEATHER_INVALID_URL", `${envName} must not embed credentials.`);
  }
  const loopback = parsed.protocol === "http:" && parsed.hostname === "127.0.0.1";
  if (parsed.protocol !== "https:" && !loopback) {
    throw new WeatherError("WEATHER_INVALID_URL", `${envName} must use HTTPS.`);
  }
  return parsed.origin;
}

async function readBoundedText(response: Response, maxBytes: number): Promise<string> {
  const declaredLength = response.headers.get("content-length");
  if (declaredLength !== null) {
    const parsedLength = Number(declaredLength);
    if (Number.isFinite(parsedLength) && parsedLength > maxBytes) {
      await response.body?.cancel().catch(() => undefined);
      throw new WeatherError("WEATHER_RESPONSE_TOO_LARGE", "Weather service response exceeded size limit.");
    }
  }
  if (response.body === null) return "";
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let totalBytes = 0;
  try {
    for (;;) {
      const next = await reader.read();
      if (next.done) break;
      const value: unknown = next.value;
      if (!(value instanceof Uint8Array) || value.byteLength === 0) continue;
      totalBytes += value.byteLength;
      if (totalBytes > maxBytes) {
        await reader.cancel().catch(() => undefined);
        throw new WeatherError("WEATHER_RESPONSE_TOO_LARGE", "Weather service response exceeded size limit.");
      }
      chunks.push(value);
    }
  } finally {
    reader.releaseLock();
  }
  return Buffer.concat(chunks, totalBytes).toString("utf8");
}

async function fetchBoundedJson(
  url: string,
  headers: Readonly<Record<string, string>>,
  timeoutMs: number,
  signal?: AbortSignal,
): Promise<unknown> {
  const timeoutSignal = AbortSignal.timeout(timeoutMs);
  const requestSignal = signal ? AbortSignal.any([signal, timeoutSignal]) : timeoutSignal;
  try {
    const response = await fetch(url, {
      signal: requestSignal,
      headers,
      redirect: "error",
    });
    if (!response.ok) {
      await response.body?.cancel().catch(() => undefined);
      throw new WeatherError("WEATHER_UPSTREAM_ERROR", `Weather service returned HTTP ${response.status}.`);
    }
    const text = await readBoundedText(response, MAX_RESPONSE_BYTES);
    try {
      return JSON.parse(text) as unknown;
    } catch {
      throw new WeatherError("WEATHER_INVALID_RESPONSE", "Weather service returned invalid JSON.");
    }
  } catch (error) {
    if (error instanceof WeatherError) throw error;
    if (error instanceof Error && (error.name === "AbortError" || error.name === "TimeoutError")) {
      throw new WeatherError("WEATHER_TIMEOUT", "Weather lookup timed out.");
    }
    throw new WeatherError("WEATHER_UNREACHABLE", "Live weather service could not be reached.");
  }
}

function requireBestGeocodeHit(hits: readonly GeocodeHit[], regionHint: string | undefined, rawLocation: string): GeocodeHit {
  const best = selectBestGeocodeHit(hits, regionHint);
  if (best === undefined) {
    throw new WeatherError("LOCATION_NOT_FOUND", `No matching location found for ${JSON.stringify(rawLocation)}.`);
  }
  return best;
}

interface ResolvedWeatherLocation {
  readonly latitude: number;
  readonly longitude: number;
  readonly locationLabel: string;
  readonly countryCode: string;
}

interface WeatherForecastPayload {
  readonly timeZone: string;
  readonly current: WeatherCurrent;
  readonly daily: readonly WeatherDayForecast[];
  readonly attribution: string | null;
}

abstract class GeocodingWeatherBackend implements WeatherBackend {
  protected abstract searchGeocodeHits(
    parsed: ReturnType<typeof parseLocationQuery>,
    signal?: AbortSignal,
  ): Promise<readonly GeocodeHit[]>;

  protected abstract fetchForecast(
    latitude: number,
    longitude: number,
    maxDays: number,
    signal?: AbortSignal,
  ): Promise<WeatherForecastPayload>;

  private async geocode(rawLocation: string, signal?: AbortSignal): Promise<GeocodeHit> {
    const parsed = parseLocationQuery(rawLocation);
    if (parsed.place === "") {
      throw new WeatherError("LOCATION_NOT_FOUND", "No location was provided.");
    }
    const hits = await this.searchGeocodeHits(parsed, signal);
    return requireBestGeocodeHit(hits, parsed.regionHint, rawLocation);
  }

  async lookup(query: WeatherLookupQuery, signal?: AbortSignal): Promise<WeatherReport> {
    let resolved: ResolvedWeatherLocation;
    if (query.latitude !== undefined && query.longitude !== undefined) {
      resolved = {
        latitude: query.latitude,
        longitude: query.longitude,
        locationLabel: query.location?.trim() || `${query.latitude.toFixed(2)}, ${query.longitude.toFixed(2)}`,
        countryCode: "",
      };
    } else if (query.location !== undefined && query.location.trim() !== "") {
      const hit = await this.geocode(query.location, signal);
      resolved = {
        latitude: hit.latitude,
        longitude: hit.longitude,
        locationLabel: formatLocationLabel(hit),
        countryCode: hit.countryCode,
      };
    } else {
      throw new WeatherError("INVALID_LOCATION", "A location name or coordinates are required.");
    }
    const maxDays = Math.max(1, Math.min(Math.trunc(query.days), WEATHER_MAX_DAYS));
    const forecast = await this.fetchForecast(resolved.latitude, resolved.longitude, maxDays, signal);
    const preferredUnits: WeatherUnits = query.units
      ?? (resolved.countryCode === "" || FAHRENHEIT_COUNTRIES.has(resolved.countryCode) ? "fahrenheit" : "celsius");
    return {
      ...resolved,
      timeZone: forecast.timeZone,
      preferredUnits,
      current: forecast.current,
      daily: forecast.daily,
      attribution: forecast.attribution,
    };
  }
}

/**
 * Fail-closed client of an Open-Meteo-shaped weather service (`/v1/search` and `/v1/forecast`) at one origin
 * that holds any provider key itself, so no key and no direct call to Open-Meteo's free API leaves the phone.
 */
class OpenMeteoWeatherBackend extends GeocodingWeatherBackend {
  private readonly origin: string;
  private readonly timeoutMs: number;

  constructor(options: { readonly baseUrl: string; readonly timeoutMs?: number }) {
    super();
    this.origin = parseWeatherOrigin(options.baseUrl, "ALPHA_WEATHER_BASE_URL");
    this.timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
  }

  private async fetchJson(path: string, params: URLSearchParams, signal?: AbortSignal): Promise<Record<string, unknown>> {
    const decoded = await fetchBoundedJson(
      `${this.origin}${path}?${params.toString()}`,
      { Accept: "application/json" },
      this.timeoutMs,
      signal,
    );
    return asRecord(decoded);
  }

  protected async searchGeocodeHits(
    parsed: ReturnType<typeof parseLocationQuery>,
    signal?: AbortSignal,
  ): Promise<readonly GeocodeHit[]> {
    const params = new URLSearchParams({
      name: parsed.place,
      count: "8",
      language: "en",
      format: "json",
    });
    const body = await this.fetchJson("/v1/search", params, signal);
    const rawResults = Array.isArray(body.results) ? body.results : [];
    const hits: GeocodeHit[] = [];
    for (const item of rawResults) {
      const rec = asRecord(item);
      const name = readString(rec, "name");
      const latitude = readNumber(rec, "latitude");
      const longitude = readNumber(rec, "longitude");
      if (name === undefined || latitude === undefined || longitude === undefined) continue;
      hits.push({
        name,
        admin1: readString(rec, "admin1") ?? "",
        country: readString(rec, "country") ?? "",
        countryCode: (readString(rec, "country_code") ?? "").toUpperCase(),
        latitude,
        longitude,
        population: readNumber(rec, "population") ?? 0,
      });
    }
    return hits;
  }

  protected async fetchForecast(
    latitude: number,
    longitude: number,
    maxDays: number,
    signal?: AbortSignal,
  ): Promise<WeatherForecastPayload> {
    const params = new URLSearchParams({
      latitude: String(latitude),
      longitude: String(longitude),
      current: "temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m",
      daily: "weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max",
      temperature_unit: "fahrenheit",
      wind_speed_unit: "mph",
      timezone: "auto",
      forecast_days: String(maxDays),
    });
    const body = await this.fetchJson("/v1/forecast", params, signal);
    const currentObj = asRecord(body.current);
    const tempF = readNumber(currentObj, "temperature_2m");
    const weatherCode = readNumber(currentObj, "weather_code");
    if (tempF === undefined || weatherCode === undefined) {
      throw new WeatherError("WEATHER_INVALID_RESPONSE", "Weather forecast response was missing current conditions.");
    }
    const feelsF = readNumber(currentObj, "apparent_temperature") ?? tempF;
    const humidity = readNumber(currentObj, "relative_humidity_2m");
    const windMph = readNumber(currentObj, "wind_speed_10m");
    const current: WeatherCurrent = {
      temperatureF: Math.round(tempF),
      temperatureC: toCelsius(tempF),
      feelsLikeF: Math.round(feelsF),
      feelsLikeC: toCelsius(feelsF),
      humidityPercent: humidity === undefined ? null : Math.round(humidity),
      windMph: windMph === undefined ? null : Math.round(windMph),
      windKmh: windMph === undefined ? null : toKmh(windMph),
      weatherCode: Math.trunc(weatherCode),
      condition: describeWmoWeatherCode(weatherCode),
    };

    const dailyObj = asRecord(body.daily);
    const dates: readonly unknown[] = Array.isArray(dailyObj.time) ? dailyObj.time : [];
    const highs: readonly unknown[] = Array.isArray(dailyObj.temperature_2m_max) ? dailyObj.temperature_2m_max : [];
    const lows: readonly unknown[] = Array.isArray(dailyObj.temperature_2m_min) ? dailyObj.temperature_2m_min : [];
    const codes: readonly unknown[] = Array.isArray(dailyObj.weather_code) ? dailyObj.weather_code : [];
    const precips: readonly unknown[] = Array.isArray(dailyObj.precipitation_probability_max) ? dailyObj.precipitation_probability_max : [];
    const daily: WeatherDayForecast[] = [];
    for (let i = 0; i < dates.length; i++) {
      const dateRaw = dates[i];
      const highRaw = highs[i];
      const lowRaw = lows[i];
      const codeRaw = codes[i];
      const date = typeof dateRaw === "string" ? dateRaw : "";
      const highF = typeof highRaw === "number" && Number.isFinite(highRaw) ? highRaw : undefined;
      const lowF = typeof lowRaw === "number" && Number.isFinite(lowRaw) ? lowRaw : undefined;
      const code = typeof codeRaw === "number" && Number.isFinite(codeRaw) ? codeRaw : undefined;
      if (date === "" || highF === undefined || lowF === undefined || code === undefined) continue;
      const precipRaw = precips[i];
      const precip = typeof precipRaw === "number" && Number.isFinite(precipRaw) ? Math.round(precipRaw) : null;
      daily.push({
        date,
        highF: Math.round(highF),
        highC: toCelsius(highF),
        lowF: Math.round(lowF),
        lowC: toCelsius(lowF),
        precipitationProbabilityPercent: precip,
        weatherCode: Math.trunc(code),
        condition: describeWmoWeatherCode(code),
      });
    }

    return {
      timeZone: readString(body, "timezone") ?? "UTC",
      current,
      daily,
      attribution: null,
    };
  }
}

function extractMetPeriod(
  data: Record<string, unknown>,
  key: "next_1_hours" | "next_6_hours" | "next_12_hours",
): { readonly symbolCode?: string; readonly precipitationProbability?: number } {
  const period = asRecord(data[key]);
  const summary = asRecord(period.summary);
  const details = asRecord(period.details);
  return {
    symbolCode: readString(summary, "symbol_code"),
    precipitationProbability: readNumber(details, "probability_of_precipitation"),
  };
}

function readEntrySymbolCode(data: Record<string, unknown>, preference: readonly ("next_1_hours" | "next_6_hours" | "next_12_hours")[]): string {
  for (const key of preference) {
    const symbolCode = extractMetPeriod(data, key).symbolCode;
    if (symbolCode !== undefined) return symbolCode;
  }
  return "";
}

function readEntryPrecipProbability(data: Record<string, unknown>): number | undefined {
  for (const key of ["next_6_hours", "next_1_hours", "next_12_hours"] as const) {
    const prob = extractMetPeriod(data, key).precipitationProbability;
    if (prob !== undefined) return prob;
  }
  return undefined;
}

function formatUtcOffset(offsetHours: number): string {
  if (offsetHours === 0) return "UTC";
  const sign = offsetHours < 0 ? "-" : "+";
  return `UTC${sign}${String(Math.abs(offsetHours)).padStart(2, "0")}:00`;
}

function parseFiniteCoord(rec: Record<string, unknown>, key: string): number | undefined {
  const numeric = readNumber(rec, key);
  if (numeric !== undefined) return numeric;
  const text = readString(rec, key);
  if (text === undefined) return undefined;
  const parsed = Number(text);
  return Number.isFinite(parsed) ? parsed : undefined;
}

/**
 * Commercial-safe, keyless live weather backend powered by MET Norway Locationforecast 2.0
 * (CC BY 4.0 / NLOD 2.0) and OpenStreetMap Nominatim place geocoding.
 */
class MetNoWeatherBackend extends GeocodingWeatherBackend {
  private readonly forecastOrigin: string;
  private readonly geocodeOrigin: string;
  private readonly timeoutMs: number;

  constructor(options: { readonly forecastBaseUrl?: string; readonly geocodeBaseUrl?: string; readonly timeoutMs?: number } = {}) {
    super();
    this.forecastOrigin = parseWeatherOrigin(options.forecastBaseUrl ?? DEFAULT_MET_ORIGIN, "MET_BASE_URL");
    this.geocodeOrigin = parseWeatherOrigin(options.geocodeBaseUrl ?? DEFAULT_NOMINATIM_ORIGIN, "NOMINATIM_BASE_URL");
    this.timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
  }

  protected async searchGeocodeHits(
    parsed: ReturnType<typeof parseLocationQuery>,
    signal?: AbortSignal,
  ): Promise<readonly GeocodeHit[]> {
    const queryText = parsed.regionHint === undefined ? parsed.place : `${parsed.place}, ${parsed.regionHint}`;
    const params = new URLSearchParams({
      format: "jsonv2",
      addressdetails: "1",
      limit: "8",
      q: queryText,
    });
    const decoded = await fetchBoundedJson(
      `${this.geocodeOrigin}/search?${params.toString()}`,
      {
        Accept: "application/json",
        "Accept-Language": "en",
        "User-Agent": ALPHA_WEATHER_USER_AGENT,
      },
      this.timeoutMs,
      signal,
    );
    if (!Array.isArray(decoded)) {
      throw new WeatherError("WEATHER_INVALID_RESPONSE", "Geocoding service returned an unexpected payload.");
    }
    const hits: GeocodeHit[] = [];
    for (const item of decoded) {
      const rec = asRecord(item);
      const latitude = parseFiniteCoord(rec, "lat");
      const longitude = parseFiniteCoord(rec, "lon");
      if (latitude === undefined || longitude === undefined) continue;
      if (latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180) continue;
      const address = asRecord(rec.address);
      const displayName = readString(rec, "display_name") ?? "";
      const firstSegment = displayName.split(",")[0]?.trim() ?? "";
      const name =
        readString(rec, "name")
        ?? readString(address, "city")
        ?? readString(address, "town")
        ?? readString(address, "village")
        ?? firstSegment;
      if (name === "") continue;
      const admin1 = readString(address, "state") ?? readString(address, "region") ?? readString(address, "county") ?? "";
      const country = readString(address, "country") ?? "";
      const countryCode = (readString(address, "country_code") ?? "").toUpperCase();
      const importance = readNumber(rec, "importance") ?? 0;
      hits.push({
        name,
        admin1,
        country,
        countryCode,
        latitude,
        longitude,
        population: Math.round(importance * 1_000_000),
      });
    }
    return hits;
  }

  protected async fetchForecast(
    latitude: number,
    longitude: number,
    maxDays: number,
    signal?: AbortSignal,
  ): Promise<WeatherForecastPayload> {
    const params = new URLSearchParams({
      lat: formatMetCoordinate(latitude),
      lon: formatMetCoordinate(longitude),
    });
    const decoded = await fetchBoundedJson(
      `${this.forecastOrigin}/weatherapi/locationforecast/2.0/compact?${params.toString()}`,
      {
        Accept: "application/json",
        "User-Agent": ALPHA_WEATHER_USER_AGENT,
      },
      this.timeoutMs,
      signal,
    );
    const body = asRecord(decoded);
    const properties = asRecord(body.properties);
    const rawSeries = Array.isArray(properties.timeseries) ? properties.timeseries : [];

    const offsetHours = Math.round(longitude / 15);
    interface ParsedEntry {
      readonly date: string;
      readonly localHour: number;
      readonly tempC: number;
      readonly humidity: number | undefined;
      readonly windMs: number | undefined;
      readonly currentSymbol: string;
      readonly dailySymbol: string;
      readonly precipProb: number | undefined;
    }

    const entries: ParsedEntry[] = [];
    for (const item of rawSeries) {
      const rec = asRecord(item);
      const timeRaw = readString(rec, "time") ?? "";
      if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(timeRaw)) continue;
      const data = asRecord(rec.data);
      const instant = asRecord(data.instant);
      const details = asRecord(instant.details);
      const tempC = readNumber(details, "air_temperature");
      if (tempC === undefined) continue;
      const localTime = new Date(Date.parse(timeRaw) + offsetHours * HOUR_MS);
      if (Number.isNaN(localTime.getTime())) continue;
      entries.push({
        date: localTime.toISOString().slice(0, 10),
        localHour: localTime.getUTCHours(),
        tempC,
        humidity: readNumber(details, "relative_humidity"),
        windMs: readNumber(details, "wind_speed"),
        currentSymbol: readEntrySymbolCode(data, ["next_1_hours", "next_6_hours", "next_12_hours"]),
        dailySymbol: readEntrySymbolCode(data, ["next_6_hours", "next_12_hours", "next_1_hours"]),
        precipProb: readEntryPrecipProbability(data),
      });
    }

    const first = entries[0];
    if (first === undefined) {
      throw new WeatherError("WEATHER_INVALID_RESPONSE", "Weather forecast response was missing current conditions.");
    }

    const feelsC = computeFeelsLikeCelsius(first.tempC, first.humidity, first.windMs);
    const currentSymbol = describeMetSymbolCode(first.currentSymbol);
    const current: WeatherCurrent = {
      temperatureF: toFahrenheit(first.tempC),
      temperatureC: Math.round(first.tempC),
      feelsLikeF: toFahrenheit(feelsC),
      feelsLikeC: Math.round(feelsC),
      humidityPercent: first.humidity === undefined ? null : Math.round(first.humidity),
      windMph: first.windMs === undefined ? null : msToMph(first.windMs),
      windKmh: first.windMs === undefined ? null : msToKmh(first.windMs),
      weatherCode: currentSymbol.weatherCode,
      condition: currentSymbol.condition,
    };

    const dayBuckets = new Map<string, ParsedEntry[]>();
    for (const entry of entries) {
      let bucket = dayBuckets.get(entry.date);
      if (bucket === undefined) {
        if (dayBuckets.size >= maxDays) continue;
        bucket = [];
        dayBuckets.set(entry.date, bucket);
      }
      bucket.push(entry);
    }

    const daily: WeatherDayForecast[] = [];
    for (const [date, bucket] of dayBuckets) {
      const firstDayEntry = bucket[0];
      if (firstDayEntry === undefined) continue;
      let highC = firstDayEntry.tempC;
      let lowC = firstDayEntry.tempC;
      let bestSymbol = "";
      let bestSeverity = -1;
      let bestMiddayDist = 25;
      let maxPrecipProb: number | null = null;
      for (const item of bucket) {
        if (item.tempC > highC) highC = item.tempC;
        if (item.tempC < lowC) lowC = item.tempC;
        if (item.precipProb !== undefined) {
          const roundedProb = Math.round(item.precipProb);
          maxPrecipProb = maxPrecipProb === null ? roundedProb : Math.max(maxPrecipProb, roundedProb);
        }
        const sym = item.dailySymbol || item.currentSymbol;
        if (sym === "") continue;
        const severity = metSymbolSeverity(sym);
        const middayDist = Math.abs(item.localHour - 12);
        const isPrecip = severity >= 6;
        const bestIsPrecip = bestSeverity >= 6;
        if (
          bestSymbol === ""
          || (isPrecip && (!bestIsPrecip || severity > bestSeverity))
          || (!isPrecip && !bestIsPrecip && middayDist < bestMiddayDist)
        ) {
          bestSymbol = sym;
          bestSeverity = severity;
          bestMiddayDist = middayDist;
        }
      }
      const mapped = describeMetSymbolCode(bestSymbol);
      daily.push({
        date,
        highF: toFahrenheit(highC),
        highC: Math.round(highC),
        lowF: toFahrenheit(lowC),
        lowC: Math.round(lowC),
        precipitationProbabilityPercent: maxPrecipProb,
        weatherCode: mapped.weatherCode,
        condition: mapped.condition,
      });
    }

    return {
      timeZone: formatUtcOffset(offsetHours),
      current,
      daily,
      attribution: MET_NO_ATTRIBUTION,
    };
  }
}

/** Weather backend used when a weather service configuration is invalid: every lookup fails closed. */
class UnavailableWeatherBackend implements WeatherBackend {
  lookup(): Promise<WeatherReport> {
    return Promise.reject(new WeatherError("WEATHER_UNAVAILABLE", "Live weather is not configured on this device."));
  }
}

/** Select the weather backend: injected, `ALPHA_WEATHER_BASE_URL`, or commercial-safe MET Norway + Nominatim fallback. */
export function selectWeatherBackend(options: WeatherBackendOptions = {}): WeatherBackend {
  if (options.backend !== undefined) return options.backend;
  const env = options.environment ?? process.env;
  const baseUrl = env.ALPHA_WEATHER_BASE_URL?.trim() ?? "";
  if (baseUrl !== "") {
    try {
      return new OpenMeteoWeatherBackend({ baseUrl });
    } catch (error) {
      if (error instanceof WeatherError) return new UnavailableWeatherBackend();
      throw error;
    }
  }
  const metBaseUrl = env.MET_BASE_URL?.trim();
  const nominatimBaseUrl = env.NOMINATIM_BASE_URL?.trim();
  try {
    return new MetNoWeatherBackend({
      forecastBaseUrl: metBaseUrl === undefined || metBaseUrl === "" ? DEFAULT_MET_ORIGIN : metBaseUrl,
      geocodeBaseUrl: nominatimBaseUrl === undefined || nominatimBaseUrl === "" ? DEFAULT_NOMINATIM_ORIGIN : nominatimBaseUrl,
    });
  } catch (error) {
    if (error instanceof WeatherError) return new UnavailableWeatherBackend();
    throw error;
  }
}

function refusal(text: string, code: string) {
  return {
    success: false as const,
    text,
    userFacingText: text,
    verifiedUserFacing: true,
    data: { refusal: code },
  };
}

function formatTemp(f: number, c: number, units: WeatherUnits): string {
  return units === "celsius" ? `${c}\u00b0C (${f}\u00b0F)` : `${f}\u00b0F (${c}\u00b0C)`;
}

function formatReport(report: WeatherReport): string {
  const units = report.preferredUnits;
  const cur = report.current;
  const parts: string[] = [
    `Weather for ${report.locationLabel} (${report.timeZone}):`,
    `Currently ${formatTemp(cur.temperatureF, cur.temperatureC, units)}, ${cur.condition}, feels like ${formatTemp(cur.feelsLikeF, cur.feelsLikeC, units)}`,
  ];
  if (cur.humidityPercent !== null) parts.push(`humidity ${cur.humidityPercent}%`);
  if (cur.windMph !== null && cur.windKmh !== null) {
    parts.push(units === "celsius" ? `wind ${cur.windKmh} km/h (${cur.windMph} mph)` : `wind ${cur.windMph} mph (${cur.windKmh} km/h)`);
  }
  const headline = `${parts[0]} ${parts.slice(1).join(", ")}.`;
  const credit = report.attribution === null ? "" : ` ${report.attribution}`;
  if (report.daily.length === 0) return `${headline}${credit}`;
  const forecastBits = report.daily.map((day) => {
    const high = units === "celsius" ? `${day.highC}\u00b0C` : `${day.highF}\u00b0F`;
    const low = units === "celsius" ? `${day.lowC}\u00b0C` : `${day.lowF}\u00b0F`;
    const precip = day.precipitationProbabilityPercent === null ? "" : `, ${day.precipitationProbabilityPercent}% precip`;
    return `${day.date}: ${day.condition}, high ${high} / low ${low}${precip}`;
  });
  return `${headline} Forecast: ${forecastBits.join("; ")}.${credit}`;
}

function validateDays(raw: number | undefined): number | undefined {
  if (raw === undefined) return WEATHER_DEFAULT_DAYS;
  if (!Number.isInteger(raw) || raw < 1 || raw > WEATHER_MAX_DAYS) return undefined;
  return raw;
}

function parseUnits(raw: string | undefined): WeatherUnits | undefined | "invalid" {
  if (raw === undefined) return undefined;
  const lower = raw.toLowerCase();
  if (lower === "f" || lower === "fahrenheit" || lower === "imperial") return "fahrenheit";
  if (lower === "c" || lower === "celsius" || lower === "metric") return "celsius";
  return "invalid";
}

/** Create the read-only `WEATHER_LOOKUP` action backed by `backend`. */
export function weatherActions(backend: WeatherBackend): readonly AgentAction[] {
  const lookupWeather: AgentAction = {
    name: WEATHER_LOOKUP_ACTION,
    similes: ["GET_WEATHER", "CHECK_WEATHER", "WEATHER_FORECAST", "CURRENT_WEATHER"],
    contexts: WEATHER_CONTEXTS,
    description: "Look up live current weather and multi-day forecast for a city, place name, postal code, or coordinates; read-only. If the person asks for weather at their current location without naming a city, call MAPS_WHERE_AM_I first to determine their city and then call WEATHER_LOOKUP.",
    parameters: [
      {
        name: "location",
        description: "City, neighborhood, or place name (for example \"San Francisco\", \"San Francisco, CA\", or \"London, UK\"). Required unless latitude and longitude are given.",
        required: false,
        schema: { type: "string" },
      },
      {
        name: "latitude",
        description: "Optional latitude (-90 to 90) when coordinates are already known.",
        required: false,
        schema: { type: "number" },
      },
      {
        name: "longitude",
        description: "Optional longitude (-180 to 180) when coordinates are already known.",
        required: false,
        schema: { type: "number" },
      },
      {
        name: "days",
        description: `Number of forecast days including today (1-${WEATHER_MAX_DAYS}, default ${WEATHER_DEFAULT_DAYS}).`,
        required: false,
        schema: { type: "number" },
      },
      {
        name: "units",
        description: "Optional temperature unit preference: \"fahrenheit\" or \"celsius\".",
        required: false,
        schema: { type: "string" },
      },
    ],
    validate: () => Promise.resolve(true),
    handler: async (_runtime, _message, _state, options) => {
      const params = asRecord(options?.parameters);
      const location = readString(params, "location");
      const latitude = readNumber(params, "latitude");
      const longitude = readNumber(params, "longitude");
      const hasCoords = latitude !== undefined || longitude !== undefined;
      if (hasCoords) {
        if (latitude === undefined || longitude === undefined || latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180) {
          return refusal("Provide valid latitude (-90 to 90) and longitude (-180 to 180) coordinates.", "INVALID_ARGUMENT");
        }
      } else if (location === undefined) {
        return refusal("Say which city or place you want the weather for.", "INVALID_ARGUMENT");
      }
      const days = validateDays(readNumber(params, "days"));
      if (days === undefined) {
        return refusal(`Forecast days must be an integer between 1 and ${WEATHER_MAX_DAYS}.`, "INVALID_ARGUMENT");
      }
      const units = parseUnits(readString(params, "units"));
      if (units === "invalid") {
        return refusal("Temperature units must be \"fahrenheit\" or \"celsius\".", "INVALID_ARGUMENT");
      }
      try {
        const report = await backend.lookup({
          location,
          latitude,
          longitude,
          days,
          units,
        });
        return {
          success: true as const,
          text: formatReport(report),
          data: { ...report },
        };
      } catch (error) {
        if (error instanceof WeatherError) {
          if (error.code === "LOCATION_NOT_FOUND") {
            return refusal(
              `I could not find weather data for ${JSON.stringify(location ?? "")}. Check the city or place name and try again.`,
              "LOCATION_NOT_FOUND",
            );
          }
          if (error.code === "WEATHER_UNAVAILABLE") {
            return refusal("Live weather is not available on this phone.", "WEATHER_UNAVAILABLE");
          }
          if (error.code === "WEATHER_TIMEOUT") {
            return refusal("The weather lookup timed out. Try again shortly.", "WEATHER_TIMEOUT");
          }
          return refusal("Live weather is unavailable right now. Check your network connection and try again.", error.code);
        }
        return refusal("Live weather is unavailable right now. Check your network connection and try again.", "WEATHER_UNREACHABLE");
      }
    },
  };

  return [lookupWeather];
}
