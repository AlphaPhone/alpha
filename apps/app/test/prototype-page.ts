import { pathToFileURL } from "node:url";
import { type Browser, chromium } from "playwright";
import { afterAll, beforeAll, expect, onTestFinished } from "vitest";

/** Share a browser within one suite and give each test a clean, paused phone page. */
export function prototypePages() {
  let browser: Browser;
  beforeAll(async () => { browser = await chromium.launch(); });
  afterAll(async () => { await browser?.close(); });

  return async (file: "apps.html" | "index.html", build: string, app = "") => {
    const page = await browser.newPage({ viewport: { width: 375, height: 812 } });
    const errors: string[] = [];
    page.on("pageerror", error => errors.push(error.message));
    onTestFinished(async () => {
      await page.close();
      expect(errors).toEqual([]);
    });
    await page.clock.install({ time: new Date("2026-01-01T00:00:00Z") });
    await page.clock.pauseAt(new Date("2026-01-01T01:00:00Z"));
    const url = pathToFileURL(import.meta.dirname + "/../../../prototype/" + file);
    url.searchParams.set("build", build);
    url.hash = app;
    await page.goto(url.href);
    return page;
  };
}
