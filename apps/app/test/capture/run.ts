import { execFileSync } from "node:child_process";
import fs from "node:fs";
import { type IncomingMessage, type ServerResponse, createServer as createHttpServer, request } from "node:http";
import path from "node:path";
import { parseArgs } from "node:util";
import { type Browser, type BrowserContext, type ConsoleMessage, type Page, chromium } from "playwright";
import { type Plugin, build, createServer, createServerModuleRunner } from "vite";
import { loadSuiteRegistry } from "../../android/suite/generate-suite.ts";
import type * as SceneModule from "../fakes/scene.ts";
import type * as ServeModule from "../fakes/serve.ts";
import { type AreaFlows, type Capture, type Citation, type ControlAudit, type Flow, verifiedLauncherRoute, verifiedSignInPrivacy } from "./flow.ts";
import { areaOf, stories } from "./stories.ts";

process.env.ALPHA_FAKES = "1";
process.env.ELIZA_DEV_ALLOW_TEST_MOCKS = "1";

type Fakes = typeof ServeModule & typeof SceneModule;
type Served = ReturnType<Fakes["services"]>;

const app = path.resolve(import.meta.dirname, "../..");
const root = path.resolve(app, "../..");
const viewport = { width: 390, height: 844 };
const cookie = "alpha-capture";

const { values: flags } = parseArgs({
  options: {
    area: { type: "string" },
    flow: { type: "string" },
    out: { type: "string" },
    workers: { type: "string" },
    video: { type: "boolean", default: true },
    controls: { type: "boolean", default: false },
    walkthrough: { type: "boolean", default: false },
    plan: { type: "boolean", default: false },
    serve: { type: "boolean", default: false },
    local: { type: "boolean", default: false },
    json: { type: "boolean", default: false },
  },
  allowNegative: true,
});
if (flags.workers !== undefined && (!Number.isSafeInteger(Number(flags.workers)) || Number(flags.workers) < 1)) throw new Error("Use a positive whole number of workers");

/** One shot of a flow: the file, what it shows, and what the page said was wrong while it got there. */
interface Shot {
  readonly controls?: ControlAudit;
  readonly file: string;
  readonly label: string;
  readonly problems: readonly string[];
}

/** What one flow did, as it is kept beside its shots and read back for the report. */
interface Walked {
  readonly target?: AuditTarget;
  readonly area: string;
  readonly id: string;
  readonly title: string;
  readonly stories: readonly Citation[];
  readonly device: string;
  readonly shots: readonly Shot[];
  readonly video?: string;
  /** The size the video was filmed at: the page's own, in CSS pixels. A walk filmed before it was kept drew the page in the top left quarter of a frame twice that size. */
  readonly filmed?: { readonly width: number; readonly height: number };
  readonly failure?: string;
  readonly ms: number;
}

/** What an area declares, without the walks themselves: what the report, the coverage and a capture's client read. */
interface Declared {
  readonly area: string;
  readonly flows: readonly Pick<Flow, "id" | "title" | "stories">[];
  readonly unshown?: AreaFlows["unshown"];
  readonly unreachable?: AreaFlows["unreachable"];
}

/** One answer of the shared capture server, a line at a time: a flow walked, the walk's refusal, or its end. */
type Said = { readonly walked: Walked } | { readonly refused: string } | { readonly done: true };

/** Every story, the passed flows that show it, and the areas' stories no screen shows. */
interface Coverage {
  readonly total: number;
  readonly shown: number;
  readonly unshown: readonly { story: Citation; why: string }[];
  readonly unreachable: readonly { story: Citation; why: string }[];
  readonly missing: readonly Citation[];
  readonly byStory: Readonly<Record<Citation, readonly string[]>>;
}

const out = path.resolve(flags.out ?? path.join(root, "captures"));
type AuditTarget = ({ readonly mode: "launcher" } & Pick<Flow, "requiresLauncher" | "launcherRoute">) | { readonly mode: "overlay" } | { readonly mode: "app"; readonly view: string; readonly label: string };
const catalog = stories(root);
const known = new Set<string>(catalog);

/** What is wrong with an area's declarations: citations of no story, and two flows of one name. */
function wrongOf({ area, flows, unshown = [], unreachable = [] }: AreaFlows): readonly string[] {
  return [
    ...flows.filter((flow) => flow.requiresLauncher !== undefined && (!flow.requiresLauncher.trim() || flow.from === "overlay" || flow.from === "nowhere" || flow.page === "site" || flow.device === "browser" || (flags.controls && !suite.some((entry) => entry.id === area && entry.view))))
      .map((flow) => `${area}/${flow.id} needs a standalone app and a reason for walking only in the launcher`),
    ...flows.filter(({ requiresLauncher, launcherRoute: route }) => route !== undefined && (!requiresLauncher || !Array.isArray(route)
      || !route.length || route.some((view, at) => !view || view === route[at - 1]
        || (flags.controls && view !== "Home" && !suite.some((entry) => entry.view === view)))))
      .map((flow) => `${area}/${flow.id} needs an ordered route of known views and a reason for walking only in the launcher`),
    ...flows.flatMap((flow) => flow.stories.filter((story) => !known.has(story)).map((story) => `${area}/${flow.id} cites ${story}, which is no story of spec/`)),
    ...unshown.filter(({ story }) => !known.has(story)).map(({ story }) => `${area} leaves unshown ${story}, which is no story of spec/`),
    ...unreachable.filter(({ story }) => !known.has(story)).map(({ story }) => `${area} names unreachable ${story}, which is no story of spec/`),
    ...flows.filter((flow, at) => flows.findIndex((other) => other.id === flow.id) !== at).map((flow) => `${area} has two flows named ${flow.id}`),
  ];
}

/** Every area's walks, and each area whose file does not load or declares something wrong, with why. */
interface Loaded {
  readonly areas: readonly AreaFlows[];
  readonly broken: Readonly<Record<string, string>>;
}

/**
 * Every area's flows, each file loaded on its own in the order flows/index.ts lists them, so that one area's mistake
 * keeps no other area from walking.
 */
async function loaded(load: (file: string) => Promise<Record<string, unknown>>): Promise<Loaded> {
  const listed = /areas: readonly AreaFlows\[\] = \[([^\]]*)\]/.exec(fs.readFileSync(path.join(import.meta.dirname, "flows/index.ts"), "utf8"))?.[1] ?? "";
  const names = listed.split(",").map((name) => name.trim()).filter((name) => name !== "");
  const tried = await Promise.all(names.map(async (name) => {
    try {
      const area = (await load(`/test/capture/flows/${name}.ts`))[name] as AreaFlows;
      const wrong = wrongOf(area);
      return wrong.length === 0 ? { name, area } : { name, why: wrong.join("\n") };
    } catch (error) {
      return { name, why: (error instanceof Error ? error.message : String(error)).split("\n").slice(0, 4).join("\n") };
    }
  }));
  return {
    areas: tried.flatMap((one) => ("area" in one && one.area !== undefined ? [one.area] : [])),
    broken: Object.fromEntries(tried.flatMap((one) => ("why" in one && one.why !== undefined ? [[one.name, one.why]] : []))),
  };
}

/** What a capture asks to walk: some areas, named flows, or everything. */
interface Asked {
  readonly area?: string;
  readonly flow?: string;
}

const chosen = (all: readonly AreaFlows[], { area: areas, flow: selection }: Asked) => {
  const named = areas?.split(",");
  const ids = selection?.split(",");
  return all
    .filter(({ area }) => named === undefined || named.includes(area))
    .flatMap(({ area, flows }) => flows.filter((flow) => !ids || ids.includes(flow.id) || ids.includes(`${area}/${flow.id}`)).map((flow) => ({ area, flow })));
};

const declared = (all: readonly AreaFlows[]): readonly Declared[] =>
  all.map(({ area, flows, unshown, unreachable }) => ({ area, flows: flows.map(({ id, title, stories: cited }) => ({ id, title, stories: cited })), ...(unshown === undefined ? {} : { unshown }), ...(unreachable === undefined ? {} : { unreachable }) }));

/** `text` written to `file` whole, so that a capture running beside this one never reads it half written. */
function written(file: string, text: string) {
  fs.writeFileSync(`${file}.${String(process.pid)}`, text);
  fs.renameSync(`${file}.${String(process.pid)}`, file);
}

/** A function's source as an expression the page can evaluate, whether it was written as an arrow, a function or a method. */
const expression = (change: (...args: never[]) => unknown) => {
  const source = change.toString();
  return /^(?:async\s+)?(?:function\b|\(|[\w$]+\s*=>)/.test(source) ? source : source.replace(/^(async\s+)?/, "$1function ");
};

const slug = (text: string) => text.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "").slice(0, 60);

const builds = path.join(app, "node_modules/.capture-build", String(process.pid));
const types: Readonly<Record<string, string>> = { ".html": "text/html", ".js": "text/javascript", ".mjs": "text/javascript", ".css": "text/css", ".json": "application/json", ".svg": "image/svg+xml", ".png": "image/png", ".jpg": "image/jpeg", ".webp": "image/webp", ".wasm": "application/wasm", ".woff2": "font/woff2", ".gz": "application/gzip", ".traineddata": "application/octet-stream" };

/**
 * Alpha's page built as it ships, with the allowance a test build carries (`ELIZA_DEV_ALLOW_TEST_MOCKS=1`, which
 * lets it reach the fakes as the development server does): at `/` an Alpha image's, with the fake phone's plugins
 * bundled in first, and at `/browser/` a plain browser's.
 */
/** Each build of the page, oldest first: a page already open keeps finding its chunks in the build it was served from. */
const versions: string[] = [];

/** The newest change to what the page is built from, the fakes it bundles included, in ms. */
/** The newest change among the files `patterns` name, from the app's directory. */
function newest(patterns: readonly string[]): number {
  return Math.max(...patterns.flatMap((pattern) => fs.globSync(pattern, { cwd: app }).map((file) => fs.statSync(path.join(app, file)).mtimeMs)));
}

function changed(): number {
  return newest(["test/fakes/**/*", "src/**/*", "../../packages/ui/src/**/*"]);
}

async function built(): Promise<number> {
  const started = changed();
  const version = path.join(builds, String(versions.length));
  const phone: Plugin = { name: "alpha-capture-phone", transformIndexHtml: { order: "pre", handler: () => [{ tag: "script", attrs: { type: "module", src: "/test/fakes/page.ts" }, injectTo: "head-prepend" }] } };
  for (const [device, base, plugins] of [["phone", "/", [phone]], ["browser", "/browser/", []]] as const) {
    if (flags.controls && device === "browser") continue;
    await build({ configFile: path.join(app, "vite.config.ts"), root: app, base, logLevel: "warn", plugins: [...plugins], build: { outDir: path.join(version, device), emptyOutDir: true, rolldownOptions: { output: { strictExecutionOrder: true } } } });
  }
  versions.push(version);
  return started;
}

/** The file of a built page a request names, from the newest build that has it, or the newest page where none does. */
function servedFile(url: string): string {
  const where = decodeURIComponent(new URL(url, "http://capture").pathname);
  const [device, rest] = where.startsWith("/browser/") || where === "/browser" ? ["browser", where.slice("/browser".length)] : ["phone", where];
  const found = [...versions].reverse().map((version) => {
    const folder = path.join(version, device);
    const file = path.join(folder, path.normalize(rest));
    return file.startsWith(folder) && fs.existsSync(file) && fs.statSync(file).isFile() ? file : undefined;
  }).find((file) => file !== undefined);
  return found ?? path.join(versions.at(-1) ?? builds, device, "index.html");
}

/**
 * The capture's server: the built page, and before it the agent, cloud, Slack and Telegram of the journeys' fakes,
 * each capture page answered from a world of its own, named by its cookie. Vite stays in this process only to load
 * the fakes and the flows.
 */
async function serve(worlds: Map<string, Served>, cache: string, asked: { answer?: (path: string, incoming: IncomingMessage, outgoing: ServerResponse) => void }): Promise<{ origin: string; load: (file: string) => Promise<Record<string, unknown>>; current: () => Fakes; refreshed: () => Promise<void>; close: () => Promise<void> }> {
  let builtFrom = await built();
  const keyOf = (incoming: IncomingMessage) => decodeURIComponent(/(?:^|;\s*)alpha-capture=([^;]+)/.exec(incoming.headers.cookie ?? "")?.[1] ?? "");
  const external = fs.readdirSync(path.join(app, "node_modules/@elizaos")).map((name) => `@elizaos/${name}`);
  const server = await createServer({ configFile: path.join(app, "vite.config.ts"), root: app, cacheDir: path.join(app, "node_modules/.vite-capture", cache), logLevel: "error", appType: "custom", ssr: { external }, server: { middlewareMode: true, hmr: false, watch: { ignored: ["**/node_modules/**", "**/captures/**"] } } });
  const runner = createServerModuleRunner(server.environments.ssr, { hmr: false });
  const flowsChanged = () => newest(["test/capture/**/*"]);
  let loadedFrom = flowsChanged();
  /** Load the shared phone bridge before the service graph starts its concurrent module requests. */
  const load = async (): Promise<Fakes> => {
    await runner.import("/test/fakes/phone.ts");
    const served = await runner.import<typeof ServeModule>("/test/fakes/serve.ts");
    const scene = await runner.import<typeof SceneModule>("/test/fakes/scene.ts");
    return { ...served, ...scene };
  };
  let fakes = await load();
  let fallback = fakes.services(fakes.developed(fakes.scene()));
  let rebuilding: Promise<void> | undefined;
  const refreshed = () => (rebuilding ??= (async () => {
    const rebuild = changed() > builtFrom;
    if (!rebuild && flowsChanged() <= loadedFrom) return;
    if (rebuild) builtFrom = await built();
    loadedFrom = flowsChanged();
    server.moduleGraph.invalidateAll();
    runner.clearCache();
    fakes = await load();
    fallback = fakes.services(fakes.developed(fakes.scene()));
  })().finally(() => { rebuilding = undefined; }));
  const http = createHttpServer((incoming, outgoing) => {
    const url = incoming.url ?? "/";
    if (url.startsWith("/__capture")) {
      if (asked.answer === undefined) outgoing.writeHead(503).end();
      else asked.answer(url.slice("/__capture".length), incoming, outgoing);
      return;
    }
    const service = (["agent", "cloud"] as const).find((one) => url === `/${one}` || url.startsWith(`/${one}/`) || url.startsWith(`/${one}?`));
    if (service !== undefined) {
      incoming.url = url.slice(service.length + 1) || "/";
      void fakes.relay((worlds.get(keyOf(incoming)) ?? fallback)[service], incoming, outgoing);
      return;
    }
    const file = servedFile(url);
    const hashed = file.includes(`${path.sep}assets${path.sep}`);
    outgoing.writeHead(200, { "content-type": types[path.extname(file)] ?? "application/octet-stream", "cache-control": hashed ? "public, max-age=31536000, immutable" : "no-cache" });
    fs.createReadStream(file).pipe(outgoing);
  });
  await new Promise<void>((listening) => http.listen(0, "127.0.0.1", listening));
  const address = http.address();
  if (address === null || typeof address === "string") throw new Error("the capture's server has no port");
  return { origin: `http://127.0.0.1:${String(address.port)}`, load: (file) => runner.import(file), current: () => fakes, refreshed, close: async () => { http.close(); await runner.close(); await server.close(); fs.rmSync(builds, { recursive: true, force: true }); } };
}

/** The public site's own dev server, started only when a flow walks it. */
async function site(cache: string): Promise<{ origin: string; close: () => Promise<void> }> {
  const where = path.resolve(app, "../site");
  const server = await createServer({ configFile: path.join(where, "vite.config.ts"), root: where, cacheDir: path.join(app, "node_modules/.vite-capture", `site-${cache}`), logLevel: "error", server: { host: "127.0.0.1", port: 0, strictPort: false } });
  await server.listen();
  const address = server.httpServer?.address();
  if (address === null || address === undefined || typeof address === "string") throw new Error("the site's server has no port");
  return { origin: `http://127.0.0.1:${String(address.port)}`, close: () => server.close() };
}

async function settled(page: Page) {
  await page.evaluate(() => document.fonts.ready.then(() => undefined));
  await Promise.race([page.evaluate(() => Promise.all(document.getAnimations().map((one) => one.finished.catch(() => undefined))).then(() => undefined)), page.waitForTimeout(1200)]);
  await page.waitForTimeout(200);
}

async function overflow(page: Page): Promise<readonly string[]> {
  return page.evaluate(() => {
    const wide = document.documentElement.scrollWidth - window.innerWidth;
    const found = wide > 1 ? [`the page is ${String(wide)}px wider than the screen`] : [];
    const clipped = [...document.querySelectorAll<HTMLElement>("button, a, h1, h2, h3, p, span, label, input, textarea")]
      .filter((one) => {
        const box = one.getBoundingClientRect();
        if (box.width === 0 || box.height === 0 || getComputedStyle(one).visibility === "hidden") return false;
        const text = one.innerText?.trim() ?? "";
        return text !== "" && one.children.length === 0 && (box.right > window.innerWidth + 1 || box.left < -1) && box.top < window.innerHeight && box.bottom > 0 && one.closest("[data-scroll-x], [style*='overflow-x'], .overflow-x-auto, .overflow-x-scroll, .snap-x") === null;
      })
      .slice(0, 5)
      .map((one) => `"${(one.innerText ?? "").trim().slice(0, 40)}" runs off the screen`);
    return [...found, ...clipped];
  });
}

async function walk(browser: Browser, origins: { readonly app: string; readonly site?: string }, worlds: Map<string, Served>, fakes: Fakes, area: string, flow: Flow, filmed: boolean, target?: AuditTarget): Promise<Walked> {
  const started = Date.now();
  const key = `${target ? `controls/${target.mode}/` : ""}${area}/${flow.id}`;
  const folder = path.join(out, key);
  fs.rmSync(folder, { recursive: true, force: true });
  fs.mkdirSync(folder, { recursive: true });
  const world = fakes.developed(fakes.scene());
  flow.world?.(world);
  worlds.set(key, fakes.services(world));
  const device = flow.device ?? "phone";
  const origin = flow.page === "site" ? origins.site ?? "" : origins.app;
  const screen = flow.viewport ?? viewport;
  const context: BrowserContext = await browser.newContext({
    viewport: screen,
    deviceScaleFactor: 2,
    hasTouch: true,
    permissions: ["geolocation", "camera", "microphone", "clipboard-read", "clipboard-write"],
    geolocation: { latitude: 37.7749, longitude: -122.4194 },
    ...(filmed ? { recordVideo: { dir: path.join(folder, ".video"), size: screen } } : {}),
  });
  await context.addCookies([{ name: cookie, value: encodeURIComponent(key), url: origin }]);
  if (flow.phone !== undefined) await context.addInitScript(`globalThis.alphaCapturePrepare = ${expression(flow.phone)};`);
  const page = await context.newPage();
  page.setDefaultTimeout(20_000);
  const heard: string[] = [];
  page.on("pageerror", (error) => heard.push(`page error: ${error.message.split("\n")[0] ?? ""}`));
  page.on("console", (message: ConsoleMessage) => { if (message.type() === "error") heard.push(`console: ${message.text().slice(0, 200)}`); });
  page.on("response", (response) => { if (response.status() >= 500) heard.push(`${String(response.status())} from ${new URL(response.url()).pathname}`); });
  const shots: Shot[] = [];
  const capture: Capture = {
    page,
    world,
    async shot(label) {
      await settled(page);
      const file = `${String(shots.length + 1).padStart(2, "0")}-${slug(label)}.png`;
      await page.screenshot({ path: path.join(folder, file) });
      const controls = target && await page.evaluate(async () => {
        const host: typeof globalThis & { alphaCapture?: { auditControls: () => Promise<ControlAudit> } } = globalThis;
        return host.alphaCapture?.auditControls();
      });
      shots.push({ file, label, ...(controls ? { controls } : {}), problems: [...heard.splice(0), ...(await overflow(page))] });
    },
    async home() {
      if (target?.mode === "app") {
        await page.locator(`[data-alpha-surface="app"][data-alpha-view="${target.view}"]`).waitFor();
        return;
      }
      const reachable = page.locator("[data-alpha-home-layer]:not([inert])");
      const skip = page.getByRole("button", { name: "Skip", exact: true });
      const allSet = page.getByText("All set", { exact: true });
      const done = page.getByRole("button", { name: "Done", exact: true });
      for (let quiet = 0, step = 0; quiet < 3 && step < 120; step += 1) {
        if (await skip.isVisible()) {
          quiet = 0;
          await skip.click().catch(() => undefined);
        } else if (await allSet.isVisible() && await done.isVisible()) {
          quiet = 0;
          await done.click();
        } else quiet = (await reachable.count()) > 0 ? quiet + 1 : 0;
        await page.waitForTimeout(250);
      }
      await reachable.first().waitFor();
    },
    async open(name) {
      if (target?.mode === "app") {
        if (name !== target.view && name !== target.label) throw new Error("This journey leaves the standalone app");
        return capture.home();
      }
      const exact = page.locator("[data-alpha-home-layer]:not([inert])").getByRole("button", { name, exact: true });
      const badged = page.locator("[data-alpha-home-layer]:not([inert])").getByRole("button", { name: new RegExp(`^${name.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}\\b`) });
      await ((await exact.count()) > 0 ? exact : badged).first().click();
    },
    async press(button) {
      if (target?.mode === "app") {
        if (button === "home") throw new Error("This journey returns to the launcher");
        await page.locator('html[data-alpha-can-go-back="true"], [data-alpha-app-back]').first().waitFor({ state: "attached" });
      }
      await page.evaluate((one) => (globalThis as unknown as { alphaCapture: { pressButton: (b: string) => void } }).alphaCapture.pressButton(one), button);
    },
    async onPhone(change, argument = null) {
      await page.evaluate(`(${expression(change)})(globalThis.alphaCapture.world, ${JSON.stringify(argument)})`);
    },
  };
  let failure: string | undefined;
  try {
    const entry = flow.from === "overlay" ? "?surface=overlay" : target?.mode === "app" ? `?surface=app&view=${encodeURIComponent(target.view)}` : device === "browser" && flow.page !== "site" ? "browser/" : "";
    if (flow.from !== "nowhere") await page.goto(`${origin}/${entry}`, { waitUntil: "domcontentloaded", timeout: 300_000 });
    if (flow.page !== "site" && (flow.from ?? "home") === "home") await capture.home();
    await flow.run(capture);
  } catch (error) {
    failure = (error instanceof Error ? error.message : String(error)).split("\n").slice(0, 6).join("\n");
    await capture.shot("where it failed").catch(() => undefined);
  }
  const recording = page.video();
  await context.close();
  worlds.delete(key);
  let video: string | undefined;
  if (recording !== null) {
    video = "flow.webm";
    await recording.saveAs(path.join(folder, video));
    fs.rmSync(path.join(folder, ".video"), { recursive: true, force: true });
  }
  const walked: Walked = { area, id: flow.id, title: flow.title, stories: flow.stories, device, shots, ...(target ? { target } : {}), ...(video === undefined ? {} : { video, filmed: screen }), ...(failure === undefined ? {} : { failure }), ms: Date.now() - started };
  written(path.join(folder, "flow.json"), JSON.stringify(walked, null, 2));
  return walked;
}

function kept(all: readonly Declared[]): readonly Walked[] {
  const declared = new Set(all.flatMap(({ area, flows }) => flows.map((flow) => `${area}/${flow.id}`)));
  return fs.existsSync(out)
    ? fs
        .globSync("*/*/flow.json", { cwd: out })
        .flatMap((file) => {
          try {
            return [JSON.parse(fs.readFileSync(path.join(out, file), "utf8")) as Walked];
          } catch {
            return [];
          }
        })
        .filter((one) => declared.has(`${one.area}/${one.id}`))
    : [];
}

function covered(all: readonly Declared[], walked: readonly Walked[]): Coverage {
  const passed = walked.filter((one) => one.failure === undefined && one.shots.length > 0);
  const unshown = all.flatMap(({ unshown: some = [] }) => some);
  const unreachable = all.flatMap(({ unreachable: some = [] }) => some);
  const off = new Set([...unshown, ...unreachable].map(({ story }) => story));
  const byStory = Object.fromEntries(catalog.map((story) => [story, passed.filter((one) => one.stories.includes(story)).map((one) => `${one.area}/${one.id}`)])) as Record<Citation, string[]>;
  const missing = catalog.filter((story) => byStory[story].length === 0 && !off.has(story));
  return { total: catalog.length, shown: catalog.filter((story) => byStory[story].length > 0).length, unshown, unreachable, missing, byStory };
}

const escaped = (text: string) => text.replace(/[&<>"]/g, (one) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[one] ?? one);

function report(all: readonly Declared[], walked: readonly Walked[], coverage: Coverage) {
  const order = all.flatMap(({ area, flows }) => flows.map((flow) => `${area}/${flow.id}`));
  const areaOrder = all.map(({ area }) => area);
  const sorted = [...walked].sort((a, b) => order.indexOf(`${a.area}/${a.id}`) - order.indexOf(`${b.area}/${b.id}`));
  const problems = sorted.flatMap((one) => [...(one.failure === undefined ? [] : [`${one.area}/${one.id}: failed: ${one.failure}`]), ...one.shots.flatMap((shot) => shot.problems.map((problem) => `${one.area}/${one.id} ${shot.file}: ${problem}`))]);
  written(path.join(out, "manifest.json"), JSON.stringify({ coverage, problems, flows: sorted }, null, 2));
  const flowHtml = (one: Walked) => `<section id="${escaped(`${one.area}/${one.id}`)}" class="flow${one.failure === undefined ? "" : " failed"}">
<h3>${escaped(one.area)} / ${escaped(one.title)} <small>${escaped(one.device)} · ${String(one.shots.length)} shots · ${(one.ms / 1000).toFixed(1)}s</small></h3>
${one.failure === undefined ? "" : `<pre class="failure">${escaped(one.failure)}</pre>`}
<ul class="stories">${one.stories.map((story) => `<li>${escaped(story)}</li>`).join("")}</ul>
<div class="strip">${one.video === undefined ? "" : `<figure><video src="${escaped(`${one.area}/${one.id}/${one.video}`)}" controls preload="none" width="195"></video><figcaption>video</figcaption></figure>`}${one.shots.map((shot) => `<figure${shot.problems.length > 0 ? ' class="problem"' : ""}><a href="${escaped(`${one.area}/${one.id}/${shot.file}`)}"><img loading="lazy" src="${escaped(`${one.area}/${one.id}/${shot.file}`)}" width="195"></a><figcaption>${escaped(shot.label)}${shot.problems.map((problem) => `<br><b>${escaped(problem)}</b>`).join("")}</figcaption></figure>`).join("")}</div>
</section>`;
  const missingHtml = coverage.missing.map((story) => `<li>${escaped(story)}</li>`).join("");
  const unshownHtml = coverage.unshown.map(({ story, why }) => `<li>${escaped(story)}: ${escaped(why)}</li>`).join("");
  const unreachableHtml = coverage.unreachable.map(({ story, why }) => `<li>${escaped(story)}: ${escaped(why)}</li>`).join("");
  written(
    path.join(out, "index.html"),
    `<!doctype html><meta charset="utf-8"><title>Alpha captures</title>
<style>body{font:14px system-ui;margin:24px;background:#f6f6f6}h3 small{font-weight:400;color:#777}.flow{background:#fff;border-radius:12px;padding:12px 16px;margin:16px 0}.failed{outline:2px solid #d22}.strip{display:flex;gap:10px;overflow-x:auto}figure{margin:0;flex:none;width:195px}figcaption{font-size:12px;color:#444}.problem img{outline:3px solid #e80}.problem b{color:#b50;font-weight:500}.stories{color:#555;font-size:12px;margin:4px 0}pre.failure{color:#b00;white-space:pre-wrap}</style>
<h1>Alpha captures</h1>
<p>${String(coverage.shown)} of ${String(coverage.total)} stories shown by a passing flow · ${String(coverage.unshown.length)} with no screen · ${String(coverage.unreachable.length)} the app cannot reach · ${String(coverage.missing.length)} missing · ${String(sorted.length)} flows · ${String(sorted.reduce((sum, one) => sum + one.shots.length, 0))} shots · ${String(problems.length)} problems${fs.existsSync(path.join(out, "walkthrough.mp4")) ? ' · <a href="walkthrough.mp4">walkthrough video</a>' : ""}</p>
${fs.existsSync(path.join(out, "walkthrough")) ? `<p>Films by area: ${fs.readdirSync(path.join(out, "walkthrough")).filter((one) => one.endsWith(".mp4")).sort((a, b) => areaOrder.indexOf(a.replace(/\.mp4$/, "")) - areaOrder.indexOf(b.replace(/\.mp4$/, ""))).map((one) => `<a href="walkthrough/${escaped(one)}">${escaped(one.replace(/\.mp4$/, ""))}</a>`).join(" · ")}</p>` : ""}
${coverage.missing.length > 0 ? `<details open><summary>Stories no flow shows yet</summary><ul>${missingHtml}</ul></details>` : ""}
${coverage.unreachable.length > 0 ? `<details open><summary>Stories the app cannot reach (defects)</summary><ul>${unreachableHtml}</ul></details>` : ""}
${coverage.unshown.length > 0 ? `<details><summary>Stories with no screen</summary><ul>${unshownHtml}</ul></details>` : ""}
${problems.length > 0 ? `<details><summary>Problems the page reported</summary><ul>${problems.map((one) => `<li>${escaped(one)}</li>`).join("")}</ul></details>` : ""}
${sorted.map(flowHtml).join("\n")}`,
  );
}

/** Every passing flow's video after its title card, as one film per area under `walkthrough/`, and all of them in `walkthrough.mp4`. */
function walkthrough(all: readonly Declared[], walked: readonly Walked[]) {
  const order = all.flatMap(({ area, flows }) => flows.map((flow) => `${area}/${flow.id}`));
  const filmed = walked.filter((one) => one.video !== undefined && one.failure === undefined).sort((a, b) => order.indexOf(`${a.area}/${a.id}`) - order.indexOf(`${b.area}/${b.id}`));
  const films = path.join(out, "walkthrough");
  const parts = path.join(out, ".walkthrough");
  fs.mkdirSync(parts, { recursive: true });
  const fresh = (made: string, from: string) => fs.existsSync(made) && fs.statSync(made).mtimeMs > fs.statSync(from).mtimeMs;
  fs.mkdirSync(films, { recursive: true });
  const size = `${String(viewport.width * 2)}:${String(viewport.height * 2)}`;
  const encode = ["-c:v", "libx264", "-preset", "veryfast", "-crf", "26", "-pix_fmt", "yuv420p", "-r", "25", "-an"];
  const joined = (list: readonly string[], into: string) => {
    fs.writeFileSync(`${into}.txt`, list.map((file) => `file '${file}'`).join("\n"));
    execFileSync("ffmpeg", ["-y", "-loglevel", "error", "-f", "concat", "-safe", "0", "-i", `${into}.txt`, "-c", "copy", into]);
    fs.rmSync(`${into}.txt`);
  };
  const fit = `scale=${size}:force_original_aspect_ratio=decrease,pad=${size}:(ow-iw)/2:(oh-ih)/2:white`;
  const areaFilms = [...new Set(filmed.map((one) => one.area))].map((area) => {
    const clips = filmed.filter((one) => one.area === area).flatMap((one) => {
      const folder = path.join(out, one.area, one.id);
      const card = path.join(parts, `${one.area}--${one.id}-card.mp4`);
      const clip = path.join(parts, `${one.area}--${one.id}-clip.mp4`);
      if (!fresh(card, path.join(folder, "title.png"))) execFileSync("ffmpeg", ["-y", "-loglevel", "error", "-loop", "1", "-t", "2", "-i", path.join(folder, "title.png"), "-vf", fit, ...encode, card]);
      if (!fresh(clip, path.join(folder, one.video ?? ""))) execFileSync("ffmpeg", ["-y", "-loglevel", "error", "-i", path.join(folder, one.video ?? ""), "-vf", one.filmed === undefined ? `crop=iw/2:ih/2:0:0,${fit}` : fit, ...encode, clip]);
      return [card, clip];
    });
    const film = path.join(films, `${area}.mp4`);
    joined(clips, film);
    return film;
  });
  joined(areaFilms, path.join(out, "walkthrough.mp4"));
}

async function titled(browser: Browser, walked: readonly Walked[]) {
  const page = await browser.newPage({ viewport, deviceScaleFactor: 2 });
  for (const one of walked.filter((each) => each.video !== undefined && each.failure === undefined)) {
    const card = path.join(out, one.area, one.id, "title.png");
    if (fs.existsSync(card) && fs.statSync(card).mtimeMs > fs.statSync(path.join(out, one.area, one.id, "flow.json")).mtimeMs) continue;
    await page.setContent(`<body style="margin:0;height:100vh;display:flex;flex-direction:column;justify-content:center;padding:32px;box-sizing:border-box;font:16px system-ui;background:#0000f0;color:#fff"><div style="opacity:.7;text-transform:uppercase;letter-spacing:.08em">${escaped(one.area)}</div><h1 style="font-size:30px;margin:8px 0 20px">${escaped(one.title)}</h1>${one.stories.map((story) => `<div style="opacity:.85;margin:4px 0">${escaped(story.replace(/^.*"Story: (.*)"$/, "$1"))}</div>`).join("")}</body>`);
    await page.screenshot({ path: path.join(out, one.area, one.id, "title.png") });
  }
  await page.close();
}

/** A run of at most `size` jobs at once, across every walk asked of it, in the order they were asked. */
function slots(size: number) {
  let free = size;
  const waiting: (() => void)[] = [];
  return async <R>(job: () => Promise<R>): Promise<R> => {
    if (free === 0) await new Promise<void>((resume) => waiting.push(resume));
    else free -= 1;
    try {
      return await job();
    } finally {
      const next = waiting.shift();
      if (next === undefined) free += 1;
      else next();
    }
  };
}

const say = (line: string) => { if (!flags.json) process.stdout.write(`${line}\n`); };
const told = (walked: Walked) => say(`${walked.failure === undefined ? "✓" : "✗"} ${walked.area}/${walked.id} · ${String(walked.shots.length)} shots${walked.failure === undefined ? "" : `\n    ${walked.failure.replaceAll("\n", "\n    ")}`}`);
const shared = path.join(out, ".serve.json");

/** The walker: the app's server, the site's and one Chromium, which walks what it is asked, `size` pages at once; an error a flow leaves uncaught is told, and the walk goes on. */
async function walker(cache: string, size: number) {
  const stray = (error: unknown) => process.stderr.write(`a flow left an error no one caught: ${(error instanceof Error ? error.message : String(error)).split("\n")[0] ?? ""}\n`);
  const worlds = new Map<string, Served>();
  const asked: { answer?: (path: string, incoming: IncomingMessage, outgoing: ServerResponse) => void } = {};
  const { origin, load, current, refreshed, close } = await serve(worlds, cache, asked);
  const sited = flags.controls ? undefined : await site(cache);
  const browser = await chromium.launch({ args: ["--use-fake-ui-for-media-stream", "--use-fake-device-for-media-stream"] });
  process.on("unhandledRejection", stray).on("uncaughtException", stray);
  const run = slots(size);
  const areas = async () => { await refreshed(); return loaded(load); };
  return {
    origin,
    asked,
    areas,
    walk: async (asked: Asked, filmed: boolean, each: (walked: Walked) => void) => {
      const { areas: walkable, broken } = await areas();
      const blocked = Object.entries(broken).filter(([name]) => asked.area === undefined
        ? (flags.controls && !asked.flow) || asked.flow?.split(",").some((one) => one.startsWith(`${name}/`))
        : asked.area.split(",").includes(name));
      if (blocked.length > 0) throw new Error(blocked.map(([name, why]) => `${name}: ${why}`).join("\n"));
      const picked = chosen(walkable, asked);
      const tasks = flags.controls ? picked.flatMap(({ area, flow }) => {
        if (flow.page === "site" || flow.device === "browser" || flow.from === "nowhere") return [];
        const targets: AuditTarget[] = [flow.from === "overlay" ? { mode: "overlay" } : {
          mode: "launcher",
          ...(flow.requiresLauncher && { requiresLauncher: flow.requiresLauncher }),
          ...(flow.launcherRoute && { launcherRoute: flow.launcherRoute }),
        }];
        const standalone = suite.find((entry) => entry.id === area);
        if (standalone?.view && flow.from !== "overlay" && !flow.requiresLauncher) {
          targets.push({ mode: "app", view: standalone.view, label: standalone.label });
        }
        return targets.map((target) => ({ area, flow, target }));
      }) : picked.map((item) => ({ ...item, target: undefined }));
      return Promise.all(tasks.map(({ area, flow, target }) => run(async () => {
        const walked = await walk(browser, { app: origin, ...(sited && { site: sited.origin }) }, worlds, current(), area, flow, filmed, target);
        each(walked);
        return walked;
      })));
    },
    close: async () => {
      await browser.close();
      process.off("unhandledRejection", stray).off("uncaughtException", stray);
      await sited?.close();
      await close();
    },
  };
}

/** The shared walker as its file names it: its process, and its address once it serves. */
function announced(): { readonly pid: number; readonly origin?: string } | undefined {
  try {
    const named = JSON.parse(fs.readFileSync(shared, "utf8")) as { pid: number; origin?: string };
    process.kill(named.pid, 0);
    return named;
  } catch {
    return undefined;
  }
}

/** The shared walker's address, where one is serving or still starting: every capture beside it walks there, waiting for it to be ready. */
async function sharedWalker(): Promise<string | undefined> {
  if (flags.serve) return undefined;
  for (let named = announced(); named !== undefined; named = announced()) {
    if (named.origin !== undefined) return named.origin;
    await new Promise<void>((changed) => {
      const watcher = fs.watch(out, () => { watcher.close(); changed(); });
    });
  }
  return undefined;
}

/** What the shared walker answers at `where`, with no time limit, each line of a walk handed to `heard` as it comes. */
function asking(origin: string, where: string, body: string | undefined, heard: (said: Said) => void): Promise<string> {
  return new Promise((resolve, reject) => {
    const sent = request(new URL(where, origin), { method: body === undefined ? "GET" : "POST" }, (answer) => {
      let whole = "";
      let rest = "";
      answer.setEncoding("utf8");
      answer.on("data", (chunk: string) => {
        whole += chunk;
        rest += chunk;
        const lines = rest.split("\n");
        rest = lines.pop() ?? "";
        try {
          for (const line of lines.filter((one) => one !== "")) if (body !== undefined) heard(JSON.parse(line) as Said);
        } catch (error) {
          reject(error instanceof Error ? error : new Error(String(error)));
        }
      });
      answer.on("end", () => resolve(whole));
      answer.on("error", reject);
    });
    sent.on("error", reject);
    sent.end(body);
  });
}

async function askedOf(incoming: IncomingMessage): Promise<{ asked: Asked; filmed: boolean }> {
  let body = "";
  for await (const chunk of incoming) body += String(chunk);
  const given = JSON.parse(body) as { area?: string; flow?: string; video?: boolean };
  return { asked: { ...(given.area === undefined ? {} : { area: given.area }), ...(given.flow === undefined ? {} : { flow: given.flow }) }, filmed: given.video !== false };
}

const asked: Asked = { ...(flags.area === undefined ? {} : { area: flags.area }), ...(flags.flow === undefined ? {} : { flow: flags.flow }) };
const suite = flags.controls ? loadSuiteRegistry().apps.filter(({ surface }) => surface === "app") : [];
fs.mkdirSync(out, { recursive: true });
// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
if (flags.controls) {
  if (flags.plan || flags.serve || flags.walkthrough) throw new Error("Control inventory needs a fresh phone walk");
  const shape = await walker("controls", Number(flags.workers ?? 2));
  try {
    const walks = await shape.walk(asked, false, told);
    const launcherOnly = walks.flatMap(({ target, area, id }) => target?.mode === "launcher" && target.requiresLauncher
      ? [{ area, id, reason: target.requiresLauncher, route: target.launcherRoute }] : []);
    const flows = walks.map(({ target, area, id, failure, shots }) => {
      const steps = shots.map(({ controls }, index) => ({ step: index + 1, controls: controls ?? null }));
      const expected = suite.find((entry) => entry.id === area)?.view;
      const onSurface = (controls: ControlAudit) => target?.mode === "app"
        ? controls.surface === "app" && controls.view === target.view
        : target?.mode === "overlay" ? controls.surface === "overlay" : controls.surface === "integrated" || controls.surface === "launcher";
      const observed = steps.flatMap(({ controls }) => controls && onSurface(controls) && (!expected || controls.view === expected) ? [controls.status] : []);
      const reached = observed.includes("ok");
      const verifiedRoute = target?.mode === "launcher" && target.launcherRoute ? verifiedLauncherRoute(target.launcherRoute, steps) : undefined;
      const protectedOnly = observed.length > 0 && observed.every((status) => status === "protected");
      const missing = steps.filter(({ controls }) => !controls || !onSurface(controls) || controls.status === "unavailable").length;
      const verifiedOverlay = target?.mode === "overlay" && protectedOnly && steps.every(({ controls }) => controls && controls.counts.protected > 0);
      const verifiedSignIn = target?.mode === "launcher" && area === "account" && id.startsWith("sign-in-")
        && failure === undefined && !missing && protectedOnly && verifiedSignInPrivacy(steps);
      return { area, id, target: target?.mode, reached, verifiedRoute, protectedOnly, verifiedOverlay, verifiedSignIn, failed: failure !== undefined, missing, steps };
    });
    const unmatched = asked.flow?.split(",").filter((id) => !flows.some((one) => one.id === id || `${one.area}/${one.id}` === id)) ?? [];
    const requested = suite.filter(({ id }) => (!asked.area || asked.area.split(",").includes(id))
      && (!asked.flow || flows.some((one) => one.area === id)));
    const unseen = requested.filter(({ id }) => !flows.some((one) => one.target === "app" && one.area === id && one.reached));
    const protectedOnly = unseen.filter(({ id }) => flows.some((one) => one.target === "app" && one.area === id && one.protectedOnly)).map(({ id }) => id);
    const unvisited = unseen.map(({ id }) => id).filter((id) => !protectedOnly.includes(id));
    const report = path.join(out, "control-inventory.json");
    written(report, JSON.stringify({ flows, launcherOnly, protectedOnly, unvisited, unmatched }, null, 2));
    const privateSignIns = flows.filter((one) => one.verifiedSignIn).length;
    const incomplete = flows.filter((one) => one.failed || (one.target === "overlay" ? !one.verifiedOverlay : !(one.verifiedRoute ?? (one.reached || one.verifiedSignIn))) || one.missing > 0);
    const readings = flows.flatMap(({ steps }) => steps.flatMap(({ controls }) => controls ? [controls] : []));
    const missingControls = readings.flatMap((reading) => reading.gaps);
    const gaps = missingControls.length;
    const grouped = Map.groupBy(missingControls, (gap) => gap.kind === "absent" ? gap.reason : gap.kind);
    const gapsByReason = Object.fromEntries(Array.from(grouped, ([reason, entries]) => [reason, entries.length]));
    const namedOnly = readings.reduce((n, one) => n + one.namedOnly, 0);
    const summary = { out, report, walks: flows.length, incomplete: incomplete.length, readings: readings.length, gaps, gapsByReason, namedOnly, privateSignIns, launcherOnly, protectedOnly, unvisited, unmatched };
    process.stdout.write(flags.json ? `${JSON.stringify(summary)}\n` : `${readings.length} observations, ${gaps} missing or ambiguous controls, ${incomplete.length} incomplete walks, ${privateSignIns} verified private sign-ins, ${launcherOnly.length} launcher-only walks in ${report}\n`);
    if (!flows.length || incomplete.length || unvisited.length || unmatched.length) process.exitCode = 1;
  } finally {
    await shape.close();
  }
  process.exit(process.exitCode ?? 0);
}
let all: readonly Declared[];
const origin = await sharedWalker();
if (flags.serve) {
  written(shared, JSON.stringify({ pid: process.pid }));
  process.once("exit", () => { if (announced()?.pid === process.pid) fs.rmSync(shared, { force: true }); });
  const shape = await walker("serve", Number(flags.workers ?? 6));
  shape.asked.answer = (where, incoming, outgoing) => {
    if (where.startsWith("/flows")) {
      void shape.areas().then(({ areas, broken }) => outgoing.end(JSON.stringify({ areas: declared(areas), broken })), (error: unknown) => outgoing.writeHead(500).end(String(error)));
      return;
    }
    const line = (said: Said) => outgoing.write(`${JSON.stringify(said)}\n`);
    outgoing.writeHead(200, { "content-type": "application/x-ndjson" }).flushHeaders();
    void askedOf(incoming)
      .then(({ asked: wanted, filmed }) => shape.walk(wanted, filmed, (walked) => { told(walked); line({ walked }); }))
      .catch((error: unknown) => line({ refused: error instanceof Error ? error.message : String(error) }))
      .finally(() => { line({ done: true }); outgoing.end(); });
  };
  await shape.areas();
  written(shared, JSON.stringify({ origin: shape.origin, pid: process.pid }));
  say(`walking for every capture at ${shape.origin}, ${flags.workers ?? "6"} pages at once; stop with Ctrl-C`);
  await new Promise<void>((stop) => process.once("SIGINT", stop).once("SIGTERM", stop));
  if (fs.existsSync(shared) && (JSON.parse(fs.readFileSync(shared, "utf8")) as { pid: number }).pid === process.pid) fs.rmSync(shared);
  await shape.close();
  process.exit(0);
} else if (origin !== undefined) {
  const listed = JSON.parse(await asking(origin, "/__capture/flows", undefined, () => undefined)) as { areas: Declared[]; broken: Record<string, string> };
  all = listed.areas;
  for (const [name, why] of Object.entries(listed.broken)) process.stderr.write(`✗ ${name} does not load: ${why.replaceAll("\n", "\n    ")}\n`);
  if (!flags.plan) {
    say(`capturing on the shared walker at ${origin} into ${out}`);
    await asking(origin, "/__capture/walk", JSON.stringify({ ...asked, video: flags.video }), (said) => {
      if ("walked" in said) {
        told(said.walked);
        if (said.walked.failure !== undefined) process.exitCode = 1;
      } else if ("refused" in said) throw new Error(said.refused);
    });
  }
} else {
  if (!flags.plan && !flags.local) throw new Error("no shared walker serves captures: start one with `node test/capture/run.ts --serve`, or pass --local to build and walk in this process alone");
  const shape = flags.plan ? undefined : await walker(slug([...new Set([...(flags.area?.split(",") ?? []), ...(flags.flow === undefined ? [] : [flags.flow.split("/")[0] ?? ""])])].sort().join("-")) || "all", Number(flags.workers ?? 4));
  if (shape === undefined) {
    const planned = await createServer({ configFile: path.join(app, "vite.config.ts"), root: app, cacheDir: path.join(app, "node_modules/.vite-capture", "plan"), logLevel: "error", server: { middlewareMode: true } });
    const listed = await loaded((file) => planned.ssrLoadModule(file));
    all = declared(listed.areas);
    for (const [name, why] of Object.entries(listed.broken)) process.stderr.write(`✗ ${name} does not load: ${why.replaceAll("\n", "\n    ")}\n`);
    await planned.close();
  } else {
    const listed = await shape.areas();
    all = declared(listed.areas);
    for (const [name, why] of Object.entries(listed.broken)) process.stderr.write(`✗ ${name} does not load: ${why.replaceAll("\n", "\n    ")}\n`);
    say(`capturing from ${shape.origin} into ${out}`);
    const done = await shape.walk(asked, flags.video, told);
    if (done.some((one) => one.failure !== undefined)) process.exitCode = 1;
    await shape.close();
  }
}
if (flags.walkthrough) {
  const browser = await chromium.launch();
  await titled(browser, kept(all));
  await browser.close();
  walkthrough(all, kept(all));
}
const walked = kept(all);
const coverage = covered(all, walked);
const filed = new Set(walked.map(({ area, id }) => `${area}/${id}`));
const unwalked = all.flatMap(({ area, flows }) => flows.map(({ id }) => `${area}/${id}`)).filter((one) => !filed.has(one));
if (unwalked.length > 0) {
  process.stderr.write(`✗ ${String(unwalked.length)} declared flows have no capture that can be read: ${unwalked.join(", ")}\n`);
  process.exitCode = 1;
}
report(all, walked, coverage);
const byArea = Object.fromEntries([...new Set(catalog.map(areaOf))].map((area) => {
  const mine = catalog.filter((story) => areaOf(story) === area);
  return [area, { stories: mine.length, shown: mine.filter((story) => coverage.byStory[story].length > 0).length, missing: coverage.missing.filter((story) => areaOf(story) === area).length }];
}));
if (flags.json) process.stdout.write(`${JSON.stringify({ out, total: coverage.total, shown: coverage.shown, unshown: coverage.unshown.length, unreachable: coverage.unreachable.length, missing: coverage.missing, byArea }, null, 2)}\n`);
else {
  say(`${String(coverage.shown)} of ${String(coverage.total)} stories shown, ${String(coverage.unshown.length)} with no screen, ${String(coverage.unreachable.length)} the app cannot reach, ${String(coverage.missing.length)} missing`);
  for (const [area, one] of Object.entries(byArea)) if (one.missing > 0) say(`  ${area}: ${String(one.missing)} of ${String(one.stories)} missing`);
  say(`report: ${path.join(out, "index.html")}`);
}
