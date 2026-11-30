// spec/cloud/rollout.md, "The API Worker serves only while its bundled profile matches the pinned digest, and otherwise asks the caller to retry"
declare const ALPHA_DEPLOYMENT_PROFILE: string;

/** The canonical profile embedded by the rendered Wrangler build. */
export const bundledProfile = typeof ALPHA_DEPLOYMENT_PROFILE === "string" ? ALPHA_DEPLOYMENT_PROFILE : undefined;

/** The reviewed deployment profile written beside the rendered pages. */
export const PROFILE_ASSET = "alpha-cloud/profile.json";

/** The part of the Worker's `ASSETS` binding browser return pages use. */
export interface AssetFetcher {
  fetch(request: Request): Promise<Response>;
}

/**
 * The retryable answer while the bundled profile fails verification, as eliza answers a Worker that is not ready.
 * @throws {never}
 */
export function profileUnavailable(): Response {
  return Response.json({ error: "service_unavailable" }, { status: 503, headers: { "Cache-Control": "no-store", "Retry-After": "30" } });
}
