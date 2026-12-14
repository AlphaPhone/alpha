// spec/app/platform/index.md, "Story: See my saved change on the page I have open"
import fs from "node:fs";
import path from "node:path";
import { chromium, type Page, type WebSocket } from "playwright";
import { expect, onTestFinished, test } from "vitest";
import { pnpmDev } from "./eliza/dev.ts";

interface HmrMessage {
  readonly type: string;
  readonly err?: { readonly message?: string };
  readonly updates?: readonly { readonly path: string; readonly acceptedPath?: string }[];
}

function observeHmr(page: Page, origin: string) {
  const connected = new Set<WebSocket>();
  const seen: HmrMessage[] = [];
  page.on("websocket", (socket) => {
    if (!socket.url().startsWith(`${origin.replace(/^http/, "ws")}/?token=`)) return;
    socket.on("framereceived", ({ payload }) => {
      const message = JSON.parse(payload.toString()) as HmrMessage;
      if (message.type === "connected") connected.add(socket);
      seen.push(message);
    });
    socket.on("close", () => {
      if (connected.delete(socket)) seen.push({ type: "disconnected" });
    });
  });
  return { seen, ready: () => connected.size === 1 };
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
    const page = await browser.newPage();
    const hmr = observeHmr(page, origin);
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
    const deadline = Date.now() + 120_000;
    await expect.poll(hmr.ready, { timeout: 120_000 }).toBe(true);
    const sent = hmr.seen.length;
    const asked = requests.length;
    fs.writeFileSync(report, "After the Android build");
    fs.writeFileSync(shell, fs.readFileSync(shell), { flag: "r+" });
    const since = () => hmr.seen.slice(sent);
    await expect.poll(() => since().flatMap((message) =>
      message.updates?.map((update) => `${update.path} takes ${update.acceptedPath ?? ""}`) ??
        [message.err?.message ? `${message.type}: ${message.err.message}` : message.type]
    ), { timeout: Math.max(1, deadline - Date.now()) }).toContain("/src/main.tsx takes /src/boot.tsx");
    const boot = () => requests.slice(asked).findIndex((request) => /^\/src\/boot\.tsx\?(.*&)?t=\d+/.test(request));
    await expect.poll(boot, { timeout: 120_000 }).toBeGreaterThanOrEqual(0);
    await expect.poll(() => requests.slice(asked + boot() + 1).some((request) => request.startsWith("/agent/")), { timeout: 120_000 }).toBe(true);
    expect({
      reloads: since().filter((message) => message.type === "full-reload"),
      errors: since().filter((message) => message.type === "error").map((message) => message.err?.message),
      kept: await page.evaluate(([shown, focused]) => ({
        notReloaded: "notReloaded" in window,
        heading: shown?.isConnected === true,
        focus: document.activeElement === focused,
      }), [heading, back] as const),
    }).toEqual({ reloads: [], errors: [], kept: { notReloaded: true, heading: true, focus: true } });

    await back?.click();
    await page.locator("[data-home-tile='view:Notes']").waitFor();
    expect(problems).toEqual([]);
  } finally {
    await browser.close();
    stop();
  }
}, 600_000);
