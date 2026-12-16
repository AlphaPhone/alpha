import { EdgeResponse } from "./edge-platform.ts";

/** Exact path shape for `GET /api/v1/maps/tiles/{z}/{x}/{y}`. */
export const MAPS_TILE_PATH = /^\/api\/v1\/maps\/tiles\/\d{1,2}\/\d{1,7}\/\d{1,7}$/;

/** Maximum time a single maps tile request waits on upstream before returning a retryable 503. */
export const DEFAULT_MAPS_TILE_TIMEOUT_MS = 8_000;

const RETRY_AFTER_SECONDS = 1;

/** Whether the incoming request targets the maps raster tile proxy. @throws {never} */
export function isMapsTileRequest(method: string, pathname: string): boolean {
  return method === "GET" && MAPS_TILE_PATH.test(pathname);
}

/** Well-formed retryable 503 refusal matching `@elizaos/cloud` so the client retries automatically. @throws {never} */
export function mapsTileUnavailable(now = Date.now()): Response {
  return EdgeResponse.json(
    {
      error: "provider_unavailable",
      errorDescription: "Provider unavailable.",
      retryable: true,
      retryAt: now + RETRY_AFTER_SECONDS * 1000,
    },
    {
      status: 503,
      headers: {
        "Cache-Control": "no-store",
        "Retry-After": String(RETRY_AFTER_SECONDS),
      },
    },
  );
}

/**
 * Guard a maps tile proxy request with a per-request bounded timeout and error fallback:
 * 1. Holding an active timer inside this request's Cloudflare Workers IoContext prevents the
 *    runtime from canceling concurrent cold-start tile requests at 2500ms while they await
 *    `@elizaos/cloud-worker`'s shared `tileSession()` Deferred.
 * 2. Any genuine upstream hang, unhandled rejection, or 500 response resolves cleanly as a
 *    retryable `503` (`Retry-After: 1`, `Cache-Control: no-store`) instead of a `500` Worker hang.
 * @throws {never}
 */
export async function serveMapsTile(
  forward: () => Promise<Response>,
  timeoutMs = DEFAULT_MAPS_TILE_TIMEOUT_MS,
): Promise<Response> {
  const boundedMs = Math.max(1, Math.trunc(timeoutMs));
  const deadline = AbortSignal.timeout(boundedMs);
  let onTimeout: (() => void) | undefined;
  const upstreamPromise = Promise.resolve()
    .then(() => forward())
    .catch(() => mapsTileUnavailable());
  const timeoutPromise = new Promise<Response>((resolve) => {
    onTimeout = () => resolve(mapsTileUnavailable());
    if (deadline.aborted) {
      onTimeout();
      return;
    }
    deadline.addEventListener("abort", onTimeout, { once: true });
  });
  try {
    const response = await Promise.race([upstreamPromise, timeoutPromise]);
    if (response.status === 500) {
      return mapsTileUnavailable();
    }
    return response;
  } finally {
    if (onTimeout !== undefined) deadline.removeEventListener("abort", onTimeout);
  }
}
