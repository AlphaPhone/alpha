import { describe, expect, it } from "vitest";
import { sha256Hex } from "../src/digest.ts";
import { isMapsTileRequest, serveMapsTile } from "../src/maps-tiles.ts";
import { alphaCloudWorker, type AlphaCloudBindings } from "../src/worker.vibe";
import candidateProfile from "../profile/candidate.example.json" with { type: "json" };

describe("maps tile proxy guard (spec/cloud/index.md, \"Alpha's own cloud offers inference, speech, maps, managed Google and billing, under Alpha's name, its entitlements for Alpha's package\")", () => {
  it("matches only GET /api/v1/maps/tiles/{z}/{x}/{y}", () => {
    expect(isMapsTileRequest("GET", "/api/v1/maps/tiles/2/1/0")).toBe(true);
    expect(isMapsTileRequest("GET", "/api/v1/maps/tiles/15/5251/12639")).toBe(true);
    expect(isMapsTileRequest("POST", "/api/v1/maps/tiles/2/1/0")).toBe(false);
    expect(isMapsTileRequest("GET", "/api/v1/maps/tiles/viewport")).toBe(false);
    expect(isMapsTileRequest("POST", "/api/v1/maps/tiles/viewport")).toBe(false);
  });

  it("passes through 200 tile responses untouched", async () => {
    const body = new Uint8Array([137, 80, 78, 71]);
    const response = await serveMapsTile(
      () => Promise.resolve(new Response(body, { status: 200, headers: { "Content-Type": "image/png", "Cache-Control": "public, max-age=3600" } })),
      500,
    );
    expect(response.status).toBe(200);
    expect(response.headers.get("Content-Type")).toBe("image/png");
    expect(new Uint8Array(await response.arrayBuffer())).toEqual(body);
  });

  it("returns retryable 503 with Retry-After when upstream hangs past the timeout", async () => {
    const neverResolves = new Promise<Response>(() => undefined);
    const response = await serveMapsTile(() => neverResolves, 20);
    expect(response.status).toBe(503);
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    expect(response.headers.get("Retry-After")).toBe("1");
    const payload = await response.json() as { error: string; retryable: boolean; retryAt: number };
    expect(payload.error).toBe("provider_unavailable");
    expect(payload.retryable).toBe(true);
    expect(typeof payload.retryAt).toBe("number");
  });

  it("returns retryable 503 when upstream rejects or returns 500", async () => {
    const rejected = await serveMapsTile(() => Promise.reject(new Error("Worker hung")), 500);
    expect(rejected.status).toBe(503);
    expect(rejected.headers.get("Retry-After")).toBe("1");

    const internalError = await serveMapsTile(() => Promise.resolve(new Response("boom", { status: 500 })), 500);
    expect(internalError.status).toBe(503);
    expect(internalError.headers.get("Retry-After")).toBe("1");

    const notFound = await serveMapsTile(() => Promise.resolve(new Response("missing", { status: 404 })), 500);
    expect(notFound.status).toBe(404);
  });

  it("guards GET /api/v1/maps/tiles/{z}/{x}/{y} inside alphaCloudWorker without breaking other routes", async () => {
    const profileText = JSON.stringify(candidateProfile);
    const env = {
      CLOUD_ENVIRONMENT: "staging",
      CLOUD_PROFILE_SHA256: sha256Hex(profileText),
      PUBLIC_API_ORIGIN: "https://api-staging.alphaphone.dev",
      WEB_ORIGIN: "https://cloud-staging.alphaphone.dev",
      CLOUD_IDENTITY_DIGEST: candidateProfile.environments.staging.databaseIdentity,
      ASSETS: { fetch: () => Promise.resolve(new Response(null, { status: 404 })) },
    } as unknown as AlphaCloudBindings;

    const worker = alphaCloudWorker(profileText, undefined, {
      tileTimeoutMs: 25,
      upstreamFetch: (request) => {
        const path = new URL(request.url).pathname;
        if (path === "/api/v1/maps/tiles/2/1/0") {
          return new Promise<Response>(() => undefined);
        }
        return Promise.resolve(Response.json({ ok: true, path }, { status: 200 }));
      },
    });

    const timedOut = await worker.fetch(new Request("https://api-staging.alphaphone.dev/api/v1/maps/tiles/2/1/0"), env);
    expect(timedOut.status).toBe(503);
    expect(timedOut.headers.get("Retry-After")).toBe("1");

    const healthyTile = await worker.fetch(new Request("https://api-staging.alphaphone.dev/api/v1/maps/tiles/3/1/2"), env);
    expect(healthyTile.status).toBe(200);
  });
});
