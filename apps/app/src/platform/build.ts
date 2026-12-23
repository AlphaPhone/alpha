/** Whether this build was made with `ELIZA_DEV_ALLOW_TEST_MOCKS=1` (vite.config.ts exposes it to the page). @throws {never} */
export const allowsTestMocks = (): boolean => import.meta.env.ELIZA_DEV_ALLOW_TEST_MOCKS === "1";

/** Whether this runs under the development/test server or a build made with `ELIZA_DEV_ALLOW_TEST_MOCKS=1`. @throws {never} */
export const allowsTestOrigin = (): boolean => import.meta.env.DEV || allowsTestMocks();

/** The modes Vitest runs in: `test`, and `nightly` under the nightly profile (vibestack/testing/vitest.ts). */
const testModes: ReadonlySet<string> = new Set(["test", "nightly"]);

/** Whether this runs in the Vite browser dev server (not a Vitest test run, in either profile). @throws {never} */
export const isBrowserDevRuntime = (): boolean => import.meta.env.DEV && !testModes.has(import.meta.env.MODE);

/** Whether the page was opened with the explicit `?tools=1` query, which alone admits nothing (spec/app/platform/index.md). */
export const toolsAsked = (): boolean => new URLSearchParams(globalThis.location?.search ?? "").get("tools") === "1";

/** The version this build of Alpha was made as (vite.config.ts names it), or empty where the build names none. @throws {never} */
export function appVersion(): string {
  const named: unknown = import.meta.env.VITE_ALPHA_VERSION;
  return typeof named === "string" ? named : "";
}
