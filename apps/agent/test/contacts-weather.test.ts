import { readFileSync } from "node:fs";
import http from "node:http";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { allowedActions, alphaAppActions } from "../gen/agent.ts";
import {
  AndroidLoopbackContactsBackend,
  CONTACTS_SEARCH_ACTION,
  type ContactEntry,
  type ContactsBackend,
  ContactsError,
  canonicalPhoneDigits,
  resolveContacts,
  selectContactsBackend,
} from "../src/plugins/contacts.ts";
import { createAlphaAppsPlugin } from "../src/plugins/index.ts";
import {
  ALPHA_WEATHER_USER_AGENT,
  MET_NO_ATTRIBUTION,
  WEATHER_LOOKUP_ACTION,
  describeMetSymbolCode,
  describeWmoWeatherCode,
  parseLocationQuery,
} from "../src/plugins/weather.ts";
import { startMetWeather } from "./fakes/met-weather.ts";
import { startOpenMeteo } from "./fakes/open-meteo.ts";

const emptyRuntime = {} as Parameters<NonNullable<ReturnType<typeof createAlphaAppsPlugin>["plugin"]["actions"]>[number]["handler"]>[0];
const emptyMessage = { content: { text: "test" } } as Parameters<NonNullable<ReturnType<typeof createAlphaAppsPlugin>["plugin"]["actions"]>[number]["handler"]>[1];
const emptyState = {} as Parameters<NonNullable<ReturnType<typeof createAlphaAppsPlugin>["plugin"]["actions"]>[number]["handler"]>[2];

function actionOf(plugin: ReturnType<typeof createAlphaAppsPlugin>["plugin"], name: string) {
  const found = (plugin.actions ?? []).find((action) => action.name === name);
  if (found === undefined) throw new Error(`Missing action ${name}`);
  return found;
}

const openMeteoFixture = {
  places: [
    { name: "San Francisco", admin1: "Central Visayas", country: "Philippines", country_code: "PH", latitude: 10.64, longitude: 124.37, population: 59000 },
    { name: "San Francisco", admin1: "California", country: "United States", country_code: "US", latitude: 37.7749, longitude: -122.4194, population: 864816 },
    { name: "London", admin1: "England", country: "United Kingdom", country_code: "GB", latitude: 51.5085, longitude: -0.1257, population: 8961989 },
  ],
  forecast: {
    timezone: "America/Los_Angeles",
    current: { temperature_2m: 62.4, apparent_temperature: 60.1, relative_humidity_2m: 68, weather_code: 2, wind_speed_10m: 11.2 },
    daily: {
      time: ["2026-12-08", "2026-12-09"],
      weather_code: [2, 61],
      temperature_2m_max: [64.2, 59.8],
      temperature_2m_min: [50.7, 48.2],
      precipitation_probability_max: [10, 75],
    },
  },
} as const;

describe("resident agent CONTACTS_SEARCH and WEATHER_LOOKUP actions", () => {
  const servers: http.Server[] = [];

  afterEach(async () => {
    while (servers.length > 0) {
      const server = servers.pop();
      if (server !== undefined) {
        await new Promise<void>((resolve) => server.close(() => resolve()));
      }
    }
  });

  it(`registers CONTACTS_SEARCH and WEATHER_LOOKUP in alpha-apps, spec, and host policies (spec/agent/index.md, "Story: Run Alpha's agent on the phone")`, () => {
    const { plugin } = createAlphaAppsPlugin({ environment: {} });
    const names = (plugin.actions ?? []).map((action) => action.name);
    expect(names).toContain(CONTACTS_SEARCH_ACTION);
    expect(names).toContain(WEATHER_LOOKUP_ACTION);
    expect(alphaAppActions).toContain(CONTACTS_SEARCH_ACTION);
    expect(alphaAppActions).toContain(WEATHER_LOOKUP_ACTION);
    expect(allowedActions).toContain(CONTACTS_SEARCH_ACTION);
    expect(allowedActions).toContain(WEATHER_LOOKUP_ACTION);

    const policyPaths = [
      path.resolve(import.meta.dirname, "../host/policy.json"),
      path.resolve(import.meta.dirname, "../host/policy.macos.json"),
    ];
    for (const policyPath of policyPaths) {
      const raw = JSON.parse(readFileSync(policyPath, "utf8")) as Record<string, unknown>;
      const actionConfig = raw.actions as { readonly allowed: readonly string[] };
      expect(actionConfig.allowed).toContain(CONTACTS_SEARCH_ACTION);
      expect(actionConfig.allowed).toContain(WEATHER_LOOKUP_ACTION);
    }
  });

  it(`resolves single-match Shaw over Bradshaw, deduplicates canonical phones, and fails closed when unavailable (spec/agent/index.md, "Story: Run Alpha's agent on the phone")`, async () => {
    expect(canonicalPhoneDigits("+1 (415) 555-0199")).toBe("4155550199");
    expect(canonicalPhoneDigits("415-555-0199")).toBe("4155550199");

    const sampleContacts: ContactEntry[] = [
      {
        id: "sys-1",
        displayName: "Shaw Walters",
        phones: [
          { number: "+1 (415) 555-0199", label: "Mobile" },
          { number: "415-555-0199", label: "Work" },
        ],
        emails: [{ address: "shaw@example.com", label: "Work" }],
        company: "Eliza Research",
        jobTitle: "Founder",
        isFavorite: true,
      },
      {
        id: "sys-2",
        displayName: "Bradshaw Mills",
        phones: [{ number: "+1 (415) 555-0188", label: "Mobile" }],
        emails: [{ address: "bradshaw@example.com", label: "Work" }],
        company: "Mills Co",
        jobTitle: "Engineer",
        isFavorite: false,
      },
      {
        id: "sys-3",
        displayName: "Alex Chen",
        phones: [{ number: "+1 (212) 555-0101", label: "Mobile" }],
        emails: [],
        company: "Alpha Compute",
        jobTitle: "",
        isFavorite: false,
      },
      {
        id: "sys-4",
        displayName: "Alex Rivera",
        phones: [{ number: "+1 (212) 555-0102", label: "Work" }],
        emails: [{ address: "alex.r@example.com", label: "Work" }],
        company: "",
        jobTitle: "",
        isFavorite: false,
      },
    ];

    const shaw = resolveContacts(sampleContacts, "Shaw");
    expect(shaw.kind).toBe("exact");
    if (shaw.kind === "exact") {
      expect(shaw.contact.displayName).toBe("Shaw Walters");
      expect(shaw.contact.phones).toHaveLength(1);
    }

    const alex = resolveContacts(sampleContacts, "Alex");
    expect(alex.kind).toBe("ambiguous");
    if (alex.kind === "ambiguous") {
      expect(alex.contacts.map((c) => c.displayName)).toEqual(["Alex Chen", "Alex Rivera"]);
    }

    expect(resolveContacts(sampleContacts, "Alex", 1)).toMatchObject({ kind: "ambiguous", contacts: [{ displayName: "Alex Chen" }], truncated: true });
    for (const stranger of ["Suite 5 plumber", "bob2@example.com"]) expect(resolveContacts(sampleContacts, stranger).kind, stranger).toBe("none");
    expect(resolveContacts(sampleContacts, "555-0101")).toMatchObject({ kind: "exact", contact: { displayName: "Alex Chen" } });

    let mode: "ok" | "denied" = "ok";
    const fakeBackend: ContactsBackend = {
      kind: "custom",
      getStatus: () => Promise.resolve({ available: true, permissionGranted: mode === "ok" }),
      search: (query) => {
        if (mode === "denied") {
          return Promise.reject(new ContactsError(403, "PERMISSION_DENIED", "READ_CONTACTS permission is not granted."));
        }
        const lower = query.toLowerCase();
        return Promise.resolve(sampleContacts.filter((c) => c.displayName.toLowerCase().includes(lower)));
      },
    };

    const { plugin } = createAlphaAppsPlugin({ contacts: fakeBackend, environment: {} });
    const search = actionOf(plugin, CONTACTS_SEARCH_ACTION);
    const found = await search.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { query: "Shaw" } });
    expect(found?.success).toBe(true);
    expect(found?.text).toContain("Shaw Walters");
    expect(found?.text).not.toContain("Bradshaw");
    expect((found?.data as { resolution?: string })?.resolution).toBe("exact");

    const none = await search.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { query: "Zed" } });
    expect(none?.success).toBe(true);
    expect((none?.data as { resolution?: string })?.resolution).toBe("none");

    const missingQuery = await search.handler(emptyRuntime, emptyMessage, emptyState, { parameters: {} });
    expect(missingQuery?.success).toBe(false);

    const badLimit = await search.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { query: "Shaw", limit: 99 } });
    expect(badLimit?.success).toBe(false);

    mode = "denied";
    const denied = await search.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { query: "Shaw" } });
    expect(denied?.success).toBe(false);
    expect(denied?.text).toContain("Open Contacts to allow access");

    const unavailable = selectContactsBackend({ environment: {} });
    expect(unavailable.kind).toBe("unavailable");
    await expect(unavailable.search("Shaw", 10)).rejects.toMatchObject({ code: "CONTACTS_UNAVAILABLE" });
  });

  it(`talks to the authenticated Android loopback contacts bridge over 127.0.0.1 and rejects bad bridge config (spec/agent/index.md, "Story: Run Alpha's agent on the phone")`, async () => {
    const token = "a".repeat(64);
    let capturedAuth = "";
    let capturedOrigin: string | undefined;
    let capturedHost = "";
    let capturedPath = "";

    const server = http.createServer((req, res) => {
      capturedAuth = req.headers.authorization ?? "";
      capturedOrigin = req.headers.origin;
      capturedHost = req.headers.host ?? "";
      capturedPath = req.url ?? "";
      if (capturedAuth !== `Bearer ${token}`) {
        res.writeHead(401, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ ok: false, code: "UNAUTHORIZED", error: "Unauthorized" }));
        return;
      }
      if ((req.url ?? "").startsWith("/status")) {
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ ok: true, available: true, permissionGranted: true }));
        return;
      }
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({
        ok: true,
        query: "Shaw",
        contacts: [
          {
            id: "sys-7",
            displayName: "Shaw Walters",
            phones: [{ number: "+1 415 555 0199", label: "Mobile" }],
            emails: [{ address: "shaw@example.com", label: "Work" }],
            company: "Eliza Research",
            jobTitle: "Founder",
            isFavorite: true,
          },
        ],
      }));
    });
    servers.push(server);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", () => resolve()));
    const address = server.address();
    if (address === null || typeof address === "string") throw new Error("Expected TCP address");

    const backend = selectContactsBackend({
      environment: {
        ALPHA_CONTACTS_BRIDGE_URL: `http://127.0.0.1:${address.port}`,
        ALPHA_CONTACTS_BRIDGE_TOKEN: token,
      },
    });
    expect(backend.kind).toBe("android-loopback");
    const status = await backend.getStatus();
    expect(status).toEqual({ available: true, permissionGranted: true });
    const rows = await backend.search("Shaw", 10);
    expect(rows).toHaveLength(1);
    expect(rows[0]?.displayName).toBe("Shaw Walters");
    expect(capturedAuth).toBe(`Bearer ${token}`);
    expect(capturedOrigin).toBeUndefined();
    expect(capturedHost).toBe(`127.0.0.1:${address.port}`);
    expect(capturedPath).toBe("/search?q=Shaw&limit=10");

    expect(() => new AndroidLoopbackContactsBackend({ baseUrl: "https://example.com:8080", token })).toThrow(ContactsError);
    expect(() => new AndroidLoopbackContactsBackend({ baseUrl: `http://127.0.0.1:${address.port}`, token: "short" })).toThrow(ContactsError);

    for (const environment of [
      { ALPHA_CONTACTS_BRIDGE_URL: "not a url", ALPHA_CONTACTS_BRIDGE_TOKEN: token },
      { ALPHA_CONTACTS_BRIDGE_URL: `http://127.0.0.1:${address.port}`, ALPHA_CONTACTS_BRIDGE_TOKEN: "short" },
    ]) {
      expect(selectContactsBackend({ environment }).kind).toBe("unavailable");
      const { plugin } = createAlphaAppsPlugin({ environment });
      const search = await actionOf(plugin, CONTACTS_SEARCH_ACTION).handler(emptyRuntime, emptyMessage, emptyState, { parameters: { query: "Shaw" } });
      expect(search?.success).toBe(false);
    }
  });

  it(`checks the shared Open-Meteo emulator through WEATHER_LOOKUP (spec/agent/index.md, "Story: Run Alpha's agent on the phone")`, async ({ onTestFinished }) => {
    let origin = process.env.OPEN_METEO_BASE_URL;
    if (origin === undefined) {
      const local = await startOpenMeteo(openMeteoFixture);
      onTestFinished(() => local.stop());
      origin = local.base;
    }
    if (!URL.canParse(origin) || !/^http:\/\/127\.0\.0\.1:[1-9]\d{0,4}$/.test(origin)) {
      throw new Error("Use the loopback OPEN_METEO_BASE_URL printed by the shared emulator.");
    }
    const { plugin } = createAlphaAppsPlugin({
      environment: { ALPHA_WEATHER_BASE_URL: origin, MET_BASE_URL: origin, NOMINATIM_BASE_URL: origin },
    });
    const weather = actionOf(plugin, WEATHER_LOOKUP_ACTION);
    const forecast = await weather.handler(emptyRuntime, emptyMessage, emptyState, {
      parameters: { location: "San Francisco, CA", days: 2 },
    });
    expect(forecast).toMatchObject({
      success: true,
      data: {
        timeZone: "America/Los_Angeles",
        daily: [{ weatherCode: 2 }, { weatherCode: 61 }],
      },
    });
    expect(forecast?.text).toContain("San Francisco, California, United States");
    expect(forecast?.text).toContain("Light rain");
    const unknown = await weather.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "AtlantisXYZ" } });
    expect(unknown).toMatchObject({ success: false, data: { refusal: "LOCATION_NOT_FOUND" } });
  });

  it(`resolves city and region weather via configured Open-Meteo or commercial-safe MET Norway fallback and fails closed on misconfiguration, missing location, oversized response, or network failure (spec/agent/index.md, "Story: Run Alpha's agent on the phone")`, async () => {
    expect(describeWmoWeatherCode(0)).toBe("Clear sky");
    expect(describeWmoWeatherCode(2)).toBe("Partly cloudy");
    expect(describeWmoWeatherCode(95)).toBe("Thunderstorm");
    expect(describeWmoWeatherCode(999)).toBe("Conditions unavailable");
    expect(describeMetSymbolCode("clearsky_day")).toEqual({ weatherCode: 0, condition: "Clear sky" });
    expect(describeMetSymbolCode("partlycloudy_night")).toEqual({ weatherCode: 2, condition: "Partly cloudy" });
    expect(describeMetSymbolCode("lightrainshowers_polartwilight")).toEqual({ weatherCode: 80, condition: "Light rain showers" });
    expect(describeMetSymbolCode("lightssleetshowersandthunder_day")).toEqual({ weatherCode: 95, condition: "Light sleet showers and thunder" });
    expect(describeMetSymbolCode("unknown_symbol")).toEqual({ weatherCode: -1, condition: "Conditions unavailable" });
    expect(parseLocationQuery("San Francisco, CA")).toEqual({ place: "San Francisco", regionHint: "CA" });
    expect(parseLocationQuery("SF")).toEqual({ place: "San Francisco" });

    const openMeteo = await startOpenMeteo(openMeteoFixture);
    const metWeather = await startMetWeather({
      places: [
        {
          place_id: 1,
          lat: "10.6400123",
          lon: "124.3700456",
          name: "San Francisco",
          display_name: "San Francisco, Central Visayas, Philippines",
          importance: 0.45,
          address: { city: "San Francisco", state: "Central Visayas", country: "Philippines", country_code: "ph" },
        },
        {
          place_id: 2,
          lat: "37.7749295",
          lon: "-122.4194155",
          name: "San Francisco",
          display_name: "San Francisco, California, United States",
          importance: 0.82,
          address: { city: "San Francisco", state: "California", country: "United States", country_code: "us" },
        },
        {
          place_id: 3,
          lat: "51.5073219",
          lon: "-0.1276474",
          name: "London",
          display_name: "London, England, United Kingdom",
          importance: 0.91,
          address: { city: "London", state: "England", country: "United Kingdom", country_code: "gb" },
        },
      ],
      timeseries: [
        {
          time: "2026-12-09T12:00:00Z",
          data: {
            instant: { details: { air_temperature: 17.0, relative_humidity: 68, wind_speed: 5.0 } },
            next_1_hours: { summary: { symbol_code: "partlycloudy_day" }, details: { precipitation_amount: 0 } },
            next_6_hours: { summary: { symbol_code: "partlycloudy_day" }, details: { precipitation_amount: 0 } },
          },
        },
        {
          time: "2026-12-09T18:00:00Z",
          data: {
            instant: { details: { air_temperature: 11.0, relative_humidity: 74, wind_speed: 4.0 } },
            next_6_hours: { summary: { symbol_code: "fair_night" }, details: { precipitation_amount: 0 } },
          },
        },
        {
          time: "2026-12-10T06:00:00Z",
          data: {
            instant: { details: { air_temperature: 9.0, relative_humidity: 80, wind_speed: 6.0 } },
            next_6_hours: { summary: { symbol_code: "clearsky_night" }, details: { precipitation_amount: 0 } },
          },
        },
        {
          time: "2026-12-10T12:00:00Z",
          data: {
            instant: { details: { air_temperature: 15.0, relative_humidity: 84, wind_speed: 7.0 } },
            next_6_hours: { summary: { symbol_code: "lightrain_day" }, details: { precipitation_amount: 1.4 } },
          },
        },
      ],
    });

    try {
      const badEnvs: readonly Readonly<Record<string, string>>[] = [
        { ALPHA_WEATHER_BASE_URL: "http://example.com" },
        { ALPHA_WEATHER_BASE_URL: "not a url" },
        { ALPHA_WEATHER_BASE_URL: "https://user:pass@weather.example.com" },
        { MET_BASE_URL: "http://example.com" },
        { NOMINATIM_BASE_URL: "not a url" },
      ];
      for (const badEnv of badEnvs) {
        const misconfigured = createAlphaAppsPlugin({ environment: badEnv });
        const refused = await actionOf(misconfigured.plugin, WEATHER_LOOKUP_ACTION).handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "San Francisco" } });
        expect(refused?.success).toBe(false);
        expect((refused?.data as { refusal?: string })?.refusal).toBe("WEATHER_UNAVAILABLE");
      }
      expect(openMeteo.requests).toHaveLength(0);
      expect(metWeather.requests).toHaveLength(0);

      const fallback = createAlphaAppsPlugin({
        environment: {
          MET_BASE_URL: metWeather.base,
          NOMINATIM_BASE_URL: metWeather.base,
        },
      });
      const metAction = actionOf(fallback.plugin, WEATHER_LOOKUP_ACTION);

        const metSf = await metAction.handler(emptyRuntime, emptyMessage, emptyState, {
          parameters: { location: "San Francisco, CA", days: 2 },
        });
        expect(metSf?.success).toBe(true);
        expect(metSf?.text).toContain("San Francisco, California, United States (UTC-08:00)");
        expect(metSf?.text).toContain("63\u00b0F (17\u00b0C)");
        expect(metSf?.text).toContain("Partly cloudy");
        expect(metSf?.text).toContain("wind 11 mph (18 km/h)");
        expect(metSf?.text).toContain("2026-12-09: Mainly clear, high 63\u00b0F / low 48\u00b0F");
        expect(metSf?.text).toContain("2026-12-10: Light rain, high 59\u00b0F / low 59\u00b0F");
        expect(metSf?.text).toContain(MET_NO_ATTRIBUTION);
        expect((metSf?.data as { attribution?: string })?.attribution).toBe(MET_NO_ATTRIBUTION);
        expect(openMeteo.requests).toHaveLength(0);

        const metForecastReq = metWeather.requests.find((req) => req.url.pathname === "/weatherapi/locationforecast/2.0/compact");
        expect(metForecastReq?.userAgent).toBe(ALPHA_WEATHER_USER_AGENT);
        expect(metForecastReq?.url.searchParams.get("lat")).toBe("37.7749");
        expect(metForecastReq?.url.searchParams.get("lon")).toBe("-122.4194");

        const metGeoReq = metWeather.requests.find((req) => req.url.pathname === "/search");
        expect(metGeoReq?.userAgent).toBe(ALPHA_WEATHER_USER_AGENT);
        expect(metGeoReq?.acceptLanguage).toBe("en");

        const metLondon = await metAction.handler(emptyRuntime, emptyMessage, emptyState, {
          parameters: { location: "London, UK", days: 1 },
        });
        expect(metLondon?.success).toBe(true);
        expect(metLondon?.text).toContain("17\u00b0C (63\u00b0F)");

        const beforeCoordsGeoCount = metWeather.requests.filter((req) => req.url.pathname === "/search").length;
        const metCoords = await metAction.handler(emptyRuntime, emptyMessage, emptyState, {
          parameters: { latitude: 37.7749295, longitude: -122.4194155, units: "celsius", days: 1 },
        });
        expect(metCoords?.success).toBe(true);
        expect(metCoords?.text).toContain("17\u00b0C");
        expect(metWeather.requests.filter((req) => req.url.pathname === "/search").length).toBe(beforeCoordsGeoCount);

        const metUnknown = await metAction.handler(emptyRuntime, emptyMessage, emptyState, {
          parameters: { location: "AtlantisXYZ" },
        });
        expect(metUnknown?.success).toBe(false);
        expect((metUnknown?.data as { refusal?: string })?.refusal).toBe("LOCATION_NOT_FOUND");

        metWeather.faults.push({ kind: "status", status: 503 });
        const metUpstreamErr = await metAction.handler(emptyRuntime, emptyMessage, emptyState, {
          parameters: { latitude: 37.77, longitude: -122.42 },
        });
        expect(metUpstreamErr?.success).toBe(false);
        expect((metUpstreamErr?.data as { refusal?: string })?.refusal).toBe("WEATHER_UPSTREAM_ERROR");

        metWeather.faults.push({ kind: "body", body: "{broken" });
        const metBadJson = await metAction.handler(emptyRuntime, emptyMessage, emptyState, {
          parameters: { latitude: 37.77, longitude: -122.42 },
        });
        expect(metBadJson?.success).toBe(false);
        expect((metBadJson?.data as { refusal?: string })?.refusal).toBe("WEATHER_INVALID_RESPONSE");

        metWeather.faults.push({ kind: "oversized", bytes: 300 * 1024 });
        const metOversized = await metAction.handler(emptyRuntime, emptyMessage, emptyState, {
          parameters: { latitude: 37.77, longitude: -122.42 },
        });
        expect(metOversized?.success).toBe(false);
        expect((metOversized?.data as { refusal?: string })?.refusal).toBe("WEATHER_RESPONSE_TOO_LARGE");

        metWeather.faults.push({ kind: "redirect", location: `${metWeather.base}/weatherapi/locationforecast/2.0/compact?lat=37.77&lon=-122.42` });
        const metRedirected = await metAction.handler(emptyRuntime, emptyMessage, emptyState, {
          parameters: { latitude: 37.77, longitude: -122.42 },
        });
        expect(metRedirected?.success).toBe(false);
        expect(metRedirected?.text).toContain("Live weather is unavailable right now");

        metWeather.faults.push({ kind: "drop" });
        const metOffline = await metAction.handler(emptyRuntime, emptyMessage, emptyState, {
          parameters: { latitude: 37.77, longitude: -122.42 },
        });
        expect(metOffline?.success).toBe(false);
        expect(metOffline?.text).toContain("Live weather is unavailable right now");

      const metCountBeforeOpenMeteo = metWeather.requests.length;
      const { plugin } = createAlphaAppsPlugin({
        environment: {
          ALPHA_WEATHER_BASE_URL: openMeteo.base,
          MET_BASE_URL: metWeather.base,
          NOMINATIM_BASE_URL: metWeather.base,
        },
      });
      const weatherAction = actionOf(plugin, WEATHER_LOOKUP_ACTION);

        const sf = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, {
          parameters: { location: "San Francisco, CA", days: 2 },
        });
        expect(sf?.success).toBe(true);
        expect(sf?.text).toContain("San Francisco, California, United States");
        expect(sf?.text).toContain("62\u00b0F");
        expect(sf?.text).toContain("Partly cloudy");
        expect(sf?.text).toContain("Light rain");
        expect(openMeteo.requests.some((url) => url.pathname === "/v1/forecast" && url.searchParams.get("latitude") === "37.7749")).toBe(true);
        expect(metWeather.requests.length).toBe(metCountBeforeOpenMeteo);

        const london = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, {
          parameters: { location: "London, UK", days: 1 },
        });
        expect(london?.success).toBe(true);
        expect(london?.text).toContain("17\u00b0C (62\u00b0F)");

        const coords = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, {
          parameters: { latitude: 37.77, longitude: -122.42, units: "celsius", days: 1 },
        });
        expect(coords?.success).toBe(true);
        expect(coords?.text).toContain("17\u00b0C");

        const missing = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: {} });
        expect(missing?.success).toBe(false);

        const badCoords = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { latitude: 120, longitude: 0 } });
        expect(badCoords?.success).toBe(false);

        const badDays = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "San Francisco", days: 14 } });
        expect(badDays?.success).toBe(false);

        const badUnits = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "San Francisco", units: "kelvin" } });
        expect(badUnits?.success).toBe(false);

        const unknown = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "AtlantisXYZ" } });
        expect(unknown?.success).toBe(false);
        expect((unknown?.data as { refusal?: string })?.refusal).toBe("LOCATION_NOT_FOUND");

        openMeteo.faults.push({ kind: "status", status: 503 });
        const upstreamErr = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "San Francisco" } });
        expect(upstreamErr?.success).toBe(false);

        openMeteo.faults.push({ kind: "body", body: "{broken" });
        const badJson = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "San Francisco" } });
        expect(badJson?.success).toBe(false);

        openMeteo.faults.push({ kind: "body", body: "x".repeat(300 * 1024) });
        const oversized = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "San Francisco" } });
        expect(oversized?.success).toBe(false);
        expect((oversized?.data as { refusal?: string })?.refusal).toBe("WEATHER_RESPONSE_TOO_LARGE");

        openMeteo.faults.push({ kind: "drop" });
        const offline = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "San Francisco" } });
        expect(offline?.success).toBe(false);
        expect(offline?.text).toContain("Live weather is unavailable right now");
        expect(metWeather.requests.length).toBe(metCountBeforeOpenMeteo);
    } finally {
      await openMeteo.stop();
      await metWeather.stop();
    }
  });
});
