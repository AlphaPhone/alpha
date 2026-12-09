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
const FAHRENHEIT_COUNTRIES = new Set(["US", "PR", "VI", "GU", "AS", "BS", "KY", "LR", "PW", "FM", "MH"]);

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

function toKmh(mph: number): number {
  return Math.round(mph * 1.60934);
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

function parseWeatherOrigin(raw: string): string {
  let parsed: URL;
  try {
    parsed = new URL(raw);
  } catch {
    throw new WeatherError("WEATHER_INVALID_URL", "ALPHA_WEATHER_BASE_URL must be an absolute URL.");
  }
  const loopback = parsed.protocol === "http:" && parsed.hostname === "127.0.0.1";
  if (parsed.protocol !== "https:" && !loopback) {
    throw new WeatherError("WEATHER_INVALID_URL", "ALPHA_WEATHER_BASE_URL must use HTTPS.");
  }
  return parsed.origin;
}

/**
 * Fail-closed client of an Open-Meteo-shaped weather service (`/v1/search` and `/v1/forecast`) at one origin
 * that holds any provider key itself, so no key and no direct call to Open-Meteo's free API leaves the phone.
 */
class OpenMeteoWeatherBackend implements WeatherBackend {
  private readonly origin: string;
  private readonly timeoutMs: number;

  constructor(options: { readonly baseUrl: string; readonly timeoutMs?: number }) {
    this.origin = parseWeatherOrigin(options.baseUrl);
    this.timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
  }

  private async fetchJson(path: string, params: URLSearchParams, signal?: AbortSignal): Promise<Record<string, unknown>> {
    const timeoutSignal = AbortSignal.timeout(this.timeoutMs);
    const requestSignal = signal ? AbortSignal.any([signal, timeoutSignal]) : timeoutSignal;
    try {
      const response = await fetch(`${this.origin}${path}?${params.toString()}`, {
        signal: requestSignal,
        headers: { Accept: "application/json" },
      });
      if (!response.ok) {
        throw new WeatherError("WEATHER_UPSTREAM_ERROR", `Weather service returned HTTP ${response.status}.`);
      }
      const text = await response.text();
      if (Buffer.byteLength(text, "utf8") > MAX_RESPONSE_BYTES) {
        throw new WeatherError("WEATHER_RESPONSE_TOO_LARGE", "Weather service response exceeded size limit.");
      }
      let decoded: unknown;
      try {
        decoded = JSON.parse(text);
      } catch {
        throw new WeatherError("WEATHER_INVALID_RESPONSE", "Weather service returned invalid JSON.");
      }
      return asRecord(decoded);
    } catch (error) {
      if (error instanceof WeatherError) throw error;
      if (error instanceof Error && (error.name === "AbortError" || error.name === "TimeoutError")) {
        throw new WeatherError("WEATHER_TIMEOUT", "Weather lookup timed out.");
      }
      throw new WeatherError("WEATHER_UNREACHABLE", "Live weather service could not be reached.");
    }
  }

  private async geocode(rawLocation: string, signal?: AbortSignal): Promise<GeocodeHit> {
    const parsed = parseLocationQuery(rawLocation);
    if (parsed.place === "") {
      throw new WeatherError("LOCATION_NOT_FOUND", "No location was provided.");
    }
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
    const best = selectBestGeocodeHit(hits, parsed.regionHint);
    if (best === undefined) {
      throw new WeatherError("LOCATION_NOT_FOUND", `No matching location found for ${JSON.stringify(rawLocation)}.`);
    }
    return best;
  }

  async lookup(query: WeatherLookupQuery, signal?: AbortSignal): Promise<WeatherReport> {
    let latitude: number;
    let longitude: number;
    let locationLabel: string;
    let countryCode = "";

    if (query.latitude !== undefined && query.longitude !== undefined) {
      latitude = query.latitude;
      longitude = query.longitude;
      locationLabel = query.location?.trim() || `${latitude.toFixed(2)}, ${longitude.toFixed(2)}`;
    } else if (query.location !== undefined && query.location.trim() !== "") {
      const hit = await this.geocode(query.location, signal);
      latitude = hit.latitude;
      longitude = hit.longitude;
      locationLabel = formatLocationLabel(hit);
      countryCode = hit.countryCode;
    } else {
      throw new WeatherError("INVALID_LOCATION", "A location name or coordinates are required.");
    }

    const params = new URLSearchParams({
      latitude: String(latitude),
      longitude: String(longitude),
      current: "temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m",
      daily: "weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max",
      temperature_unit: "fahrenheit",
      wind_speed_unit: "mph",
      timezone: "auto",
      forecast_days: String(Math.max(1, Math.min(Math.trunc(query.days), WEATHER_MAX_DAYS))),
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

    const preferredUnits: WeatherUnits = query.units
      ?? (countryCode === "" || FAHRENHEIT_COUNTRIES.has(countryCode) ? "fahrenheit" : "celsius");

    return {
      locationLabel,
      countryCode,
      latitude,
      longitude,
      timeZone: readString(body, "timezone") ?? "UTC",
      preferredUnits,
      current,
      daily,
    };
  }
}

/** Weather backend used when no weather service is configured: every lookup fails closed. */
class UnavailableWeatherBackend implements WeatherBackend {
  lookup(): Promise<WeatherReport> {
    return Promise.reject(new WeatherError("WEATHER_UNAVAILABLE", "Live weather is not configured on this device."));
  }
}

/** Select the weather backend: an injected one, the service at `ALPHA_WEATHER_BASE_URL`, or unavailable. */
export function selectWeatherBackend(options: WeatherBackendOptions = {}): WeatherBackend {
  if (options.backend !== undefined) return options.backend;
  const env = options.environment ?? process.env;
  const baseUrl = env.ALPHA_WEATHER_BASE_URL?.trim() ?? "";
  if (baseUrl === "") return new UnavailableWeatherBackend();
  try {
    return new OpenMeteoWeatherBackend({ baseUrl });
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
  if (report.daily.length === 0) return headline;
  const forecastBits = report.daily.map((day) => {
    const high = units === "celsius" ? `${day.highC}\u00b0C` : `${day.highF}\u00b0F`;
    const low = units === "celsius" ? `${day.lowC}\u00b0C` : `${day.lowF}\u00b0F`;
    const precip = day.precipitationProbabilityPercent === null ? "" : `, ${day.precipitationProbabilityPercent}% precip`;
    return `${day.date}: ${day.condition}, high ${high} / low ${low}${precip}`;
  });
  return `${headline} Forecast: ${forecastBits.join("; ")}.`;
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
