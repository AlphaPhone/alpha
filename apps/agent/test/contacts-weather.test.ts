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
  OpenMeteoWeatherBackend,
  WEATHER_LOOKUP_ACTION,
  type WeatherFetch,
  describeWmoWeatherCode,
  parseLocationQuery,
} from "../src/plugins/weather.ts";

const emptyRuntime = {} as Parameters<NonNullable<ReturnType<typeof createAlphaAppsPlugin>["plugin"]["actions"]>[number]["handler"]>[0];
const emptyMessage = { content: { text: "test" } } as Parameters<NonNullable<ReturnType<typeof createAlphaAppsPlugin>["plugin"]["actions"]>[number]["handler"]>[1];
const emptyState = {} as Parameters<NonNullable<ReturnType<typeof createAlphaAppsPlugin>["plugin"]["actions"]>[number]["handler"]>[2];

function actionOf(plugin: ReturnType<typeof createAlphaAppsPlugin>["plugin"], name: string) {
  const found = (plugin.actions ?? []).find((action) => action.name === name);
  if (found === undefined) throw new Error(`Missing action ${name}`);
  return found;
}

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

  it(`registers CONTACTS_SEARCH and WEATHER_LOOKUP in alpha-apps, spec, and host policies (spec/agent/index.md, "Story: Run Alpha's agent on the phone")`, async () => {
    const { plugin, signal } = createAlphaAppsPlugin({ environment: {} });
    try {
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
    } finally {
      await signal.dispose();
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

    const { plugin, signal } = createAlphaAppsPlugin({ contacts: fakeBackend, environment: {} });
    try {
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
    } finally {
      await signal.dispose();
    }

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
  });

  it(`resolves city and region weather via Open-Meteo and fails closed on missing location or network failure (spec/agent/index.md, "Story: Run Alpha's agent on the phone")`, async () => {
    expect(describeWmoWeatherCode(0)).toBe("Clear sky");
    expect(describeWmoWeatherCode(2)).toBe("Partly cloudy");
    expect(describeWmoWeatherCode(95)).toBe("Thunderstorm");
    expect(describeWmoWeatherCode(999)).toBe("Conditions unavailable");
    expect(parseLocationQuery("San Francisco, CA")).toEqual({ place: "San Francisco", regionHint: "CA" });
    expect(parseLocationQuery("SF")).toEqual({ place: "San Francisco" });

    const requestedUrls: string[] = [];
    let fetchMode: "ok" | "not_found" | "http_error" | "bad_json" | "network_error" = "ok";
    const fakeFetch: WeatherFetch = (url) => {
      requestedUrls.push(url);
      if (fetchMode === "network_error") {
        return Promise.reject(new Error("ECONNREFUSED"));
      }
      if (fetchMode === "http_error") {
        return Promise.resolve({ ok: false, status: 503, text: () => Promise.resolve("Service Unavailable") });
      }
      if (fetchMode === "bad_json") {
        return Promise.resolve({ ok: true, status: 200, text: () => Promise.resolve("{broken") });
      }
      if (url.startsWith("https://geocoding-api.open-meteo.com/v1/search")) {
        if (fetchMode === "not_found") {
          return Promise.resolve({ ok: true, status: 200, text: () => Promise.resolve(JSON.stringify({ results: [] })) });
        }
        if (url.includes("name=London")) {
          return Promise.resolve({
            ok: true,
            status: 200,
            text: () => Promise.resolve(JSON.stringify({
              results: [
                { name: "London", admin1: "England", country: "United Kingdom", country_code: "GB", latitude: 51.5085, longitude: -0.1257, population: 8961989 },
              ],
            })),
          });
        }
        return Promise.resolve({
          ok: true,
          status: 200,
          text: () => Promise.resolve(JSON.stringify({
            results: [
              { name: "San Francisco", admin1: "Central Visayas", country: "Philippines", country_code: "PH", latitude: 10.64, longitude: 124.37, population: 59000 },
              { name: "San Francisco", admin1: "California", country: "United States", country_code: "US", latitude: 37.7749, longitude: -122.4194, population: 864816 },
            ],
          })),
        });
      }
      return Promise.resolve({
        ok: true,
        status: 200,
        text: () => Promise.resolve(JSON.stringify({
          timezone: "America/Los_Angeles",
          current: {
            temperature_2m: 62.4,
            apparent_temperature: 60.1,
            relative_humidity_2m: 68,
            weather_code: 2,
            wind_speed_10m: 11.2,
          },
          daily: {
            time: ["2026-12-08", "2026-12-09"],
            weather_code: [2, 61],
            temperature_2m_max: [64.2, 59.8],
            temperature_2m_min: [50.7, 48.2],
            precipitation_probability_max: [10, 75],
          },
        })),
      });
    };

    const weatherBackend = new OpenMeteoWeatherBackend({ fetchImpl: fakeFetch });
    const { plugin, signal } = createAlphaAppsPlugin({ weather: weatherBackend, environment: {} });
    try {
      const weatherAction = actionOf(plugin, WEATHER_LOOKUP_ACTION);

      const sf = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, {
        parameters: { location: "San Francisco, CA", days: 2 },
      });
      expect(sf?.success).toBe(true);
      expect(sf?.text).toContain("San Francisco, California, United States");
      expect(sf?.text).toContain("62\u00b0F");
      expect(sf?.text).toContain("Partly cloudy");
      expect(sf?.text).toContain("Light rain");
      expect(requestedUrls.some((u) => u.includes("latitude=37.7749"))).toBe(true);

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

      fetchMode = "not_found";
      const unknown = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "AtlantisXYZ" } });
      expect(unknown?.success).toBe(false);
      expect((unknown?.data as { refusal?: string })?.refusal).toBe("LOCATION_NOT_FOUND");

      fetchMode = "http_error";
      const upstreamErr = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "San Francisco" } });
      expect(upstreamErr?.success).toBe(false);

      fetchMode = "bad_json";
      const badJson = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "San Francisco" } });
      expect(badJson?.success).toBe(false);

      fetchMode = "network_error";
      const offline = await weatherAction.handler(emptyRuntime, emptyMessage, emptyState, { parameters: { location: "San Francisco" } });
      expect(offline?.success).toBe(false);
      expect(offline?.text).toContain("Live weather is unavailable right now");
    } finally {
      await signal.dispose();
    }
  });
});
