// spec/app/platform/index.md, "Story: See my saved change on the page I have open"
import fs from "node:fs";
import path from "node:path";
import { chromium } from "playwright";
import { expect, onTestFinished, test } from "vitest";
import { pnpmDev } from "./eliza/dev.ts";

interface HmrMessage {
  readonly type: string;
  readonly updates?: readonly { readonly path: string; readonly acceptedPath?: string }[];
}

/** The dev server's hot-update socket, opened as the page's own Vite client opens it, and every message it has sent since. */
async function hmrMessages(origin: string): Promise<{ readonly seen: HmrMessage[]; readonly close: () => void }> {
  const client = await (await fetch(new URL("/@vite/client", origin))).text();
  const token = /const wsToken = "([^"]+)"/.exec(client)?.[1] ?? "";
  const socket = new WebSocket(`${origin.replace(/^http/, "ws")}/?token=${token}`, "vite-hmr");
  const seen: HmrMessage[] = [];
  socket.addEventListener("message", (event: MessageEvent<string>) => seen.push(JSON.parse(event.data) as HmrMessage));
  await new Promise((opened) => socket.addEventListener("open", opened, { once: true }));
  return { seen, close: () => socket.close() };
}

test("A saved .vibe reaches the open page as a hot update that boots Alpha again in its place: no reload, the screen it showed and its focus kept, and the new Alpha answers Back (spec/app/platform/index.md, \"Story: See my saved change on the page I have open\"; spec/app/platform/index.md, \"Only the newest save's Alpha is drawn, once it is ready, and the one it replaces is let go after it\")", async () => {
  const reports = path.join(import.meta.dirname, "../android/build/reports");
  fs.mkdirSync(reports, { recursive: true });
  const directory = fs.mkdtempSync(path.join(reports, "hot-update-"));
  onTestFinished(() => fs.rmSync(directory, { recursive: true, force: true }));
  const report = path.join(directory, "index.html");
  fs.writeFileSync(report, "Before the Android build");
  const { origin, stop } = await pnpmDev({ ALPHA_FAKES: "1" });
  const browser = await chromium.launch();
  try {
    const hmr = await hmrMessages(origin);
    const page = await browser.newPage();
    page.setDefaultTimeout(300_000);
    const problems: string[] = [];
    page.on("pageerror", (error) => problems.push(error.message));
    const requests: string[] = [];
    page.on("request", (request) => requests.push(request.url().slice(origin.length)));
    await page.goto(origin);
    await page.locator("[data-home-tile='view:Notes']").click();
    const heading = await page.getByRole("heading", { level: 1, name: "Notes" }).elementHandle();
    const back = await page.getByRole("button", { name: "Back" }).first().elementHandle();
    await back?.focus();
    await page.evaluate(() => Object.assign(window, { notReloaded: true }));

    const shell = path.join(import.meta.dirname, "../src/shell/shell.vibe");
    const sent = hmr.seen.length;
    const asked = requests.length;
    fs.writeFileSync(report, "After the Android build");
    fs.writeFileSync(shell, fs.readFileSync(shell));
    const since = () => hmr.seen.slice(sent);
    await expect.poll(() => since().flatMap((message) => message.updates ?? []).map((update) => `${update.path} takes ${update.acceptedPath ?? ""}`), { timeout: 120_000 })
      .toContain("/src/main.tsx takes /src/boot.tsx");
    await expect.poll(() => requests.slice(asked).filter((request) => /^\/src\/boot\.tsx\?(.*&)?t=\d+/.test(request)), { timeout: 120_000 }).not.toEqual([]);
    await expect.poll(() => requests.slice(asked).some((request) => request.startsWith("/agent/")), { timeout: 120_000 }).toBe(true);
    expect({
      reloads: since().filter((message) => message.type === "full-reload"),
      kept: await page.evaluate(([shown, focused]) => ({
        notReloaded: "notReloaded" in window,
        heading: shown?.isConnected === true,
        focus: document.activeElement === focused,
      }), [heading, back] as const),
    }).toEqual({ reloads: [], kept: { notReloaded: true, heading: true, focus: true } });

    await back?.click();
    await page.locator("[data-home-tile='view:Notes']").waitFor();
    expect(problems).toEqual([]);
    hmr.close();
  } finally {
    await browser.close();
    stop();
  }
}, 600_000);
