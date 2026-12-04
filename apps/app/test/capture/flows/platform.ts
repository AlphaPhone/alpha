import { createHash } from "node:crypto";
import type { Page } from "playwright";
import { publish } from "../../fakes/platform.ts";
import type { AreaFlows, Capture, Flow } from "../flow.ts";
import { control } from "./assistant.ts";
import { addToHome } from "./clock.ts";
import { away } from "./shell.ts";

const earlier = 'spec/app/platform/adoption.md, "Story: Keep what the earlier Alpha kept"' as const;

/** Home's own layer, as a person can reach it. */
const homeOf = (page: Page) => page.locator("[data-alpha-home-layer]:not([inert])");

/** `text` sent to Ask Alpha from its bar, and its answer given time to come. */
async function ask(page: Page, text: string) {
  const composer = page.getByRole("textbox", { name: "Message Alpha" });
  await composer.click();
  await composer.fill(text);
  await page.getByRole("button", { name: "Send" }).click();
  await page.waitForTimeout(3500);
}

/** A search typed into Maps. */
async function searchMaps(page: Page, words: string) {
  const search = page.getByRole("searchbox", { name: "Search Maps" }).or(page.getByRole("textbox", { name: "Search Maps" })).first();
  await search.click();
  await search.fill(words);
  await search.press("Enter");
  await page.waitForTimeout(2000);
}

/** Ask Alpha's sheet open and Talk moved onto the phone's own speech, whose live words come over the agent's feed: Cloud speech fails once, and Talk starts again on the phone. */
async function talkOnThisPhone(capture: Capture) {
  const { page } = capture;
  await control(page, "Open conversation").click();
  await control(page, "Message Alpha", "textbox").waitFor();
  await control(page, "Talk").click();
  await control(page, "Stop voice conversation").waitFor();
  await page.waitForTimeout(1500);
  await capture.onPhone((world) => {
    const voice = world.voice as unknown as { activeMicSession?: string; emitCloud?: (event: unknown) => void };
    voice.emitCloud?.({ type: "error", code: "network_timeout", sessionId: voice.activeMicSession });
  });
  await page.waitForTimeout(1500);
  await control(page, "Stop voice conversation").click();
  await page.waitForTimeout(1000);
  await control(page, "Talk").click();
  await control(page, "Stop voice conversation").waitFor();
}

/** The agent's feeds open on `topic` now. */
const feeds = ({ world }: Capture, topic: string) => [...world.platform.listening].filter((one) => one.topic === topic).length;

/** What the agent publishes on its voice feed for the capture `sessionId`: a turn of `phase`, with its words. */
function transcript(capture: Capture, sessionId: string, phase: string, extra: Record<string, unknown> = {}) {
  publish(capture.world.platform, "voice", {
    type: "agent_event", stream: "voice-transcript",
    payload: { type: "voice-transcript", sessionId, turnId: "spoken-now", phase, ...extra },
  });
}

/** `values` kept in the phone's storage, each under its key and gone where empty, as the next start of Alpha finds them, and Alpha started again. */
async function keepAndRestart({ page }: Capture, values: Readonly<Record<string, string>>) {
  await page.addInitScript(([once, kept]) => {
    if (sessionStorage.getItem("capture.kept") === once) return;
    sessionStorage.setItem("capture.kept", once);
    for (const [at, value] of Object.entries(kept)) {
      if (value === "") localStorage.removeItem(at);
      else localStorage.setItem(at, value);
    }
  }, [String(Date.now()), values] as const);
  await page.reload({ waitUntil: "domcontentloaded" });
  await page.getByRole("button", { name: "Open conversation" }).or(page.getByRole("button", { name: "Type", exact: true })).first().waitFor({ timeout: 60_000 });
  await page.waitForTimeout(2000);
}

/** What the page shows now, in a few words: Home, or the app's own heading. */
async function showing(page: Page): Promise<string> {
  if (await homeOf(page).first().isVisible()) return "Home";
  return (await page.getByRole("heading", { level: 1 }).filter({ visible: true }).first().textContent({ timeout: 3000 }).catch(() => "another screen")) ?? "another screen";
}

/** `flow`, begun only once Home has drawn Ask Alpha's bar, so that a slow first page is not taken for a missing control. */
const steady = (flow: Flow): Flow => ({
  ...flow,
  async run(capture) {
    capture.page.setDefaultTimeout(90_000);
    if (flow.from !== "launch") await capture.page.getByRole("button", { name: "Open conversation" }).waitFor({ timeout: 240_000 });
    await flow.run(capture);
  },
});

export const platform: AreaFlows = {
  area: "platform",
  flows: ([
    {
      id: "alpha-image",
      title: "An Alpha image: Phone, Messages and Contacts",
      stories: ['spec/app/platform/index.md, "Story: Reach the phone\'s native capabilities"'],
      async run({ page, shot, press }) {
        await shot("Home on an Alpha image");
        await page.locator('[data-home-tile="view:Phone"]').click();
        await page.waitForTimeout(1000);
        await shot("Phone, the image's own");
        await press("home");
        await page.locator('[data-home-tile="view:Contacts"]').click();
        await page.waitForTimeout(1000);
        await shot("Contacts, the image's own");
      },
    },
    {
      id: "stock-launcher",
      title: "Alpha on stock Android: no telephony",
      stories: ['spec/app/platform/index.md, "Story: Reach the phone\'s native capabilities"'],
      phone: (world) => {
        Object.assign(world, { image: false });
      },
      async run({ page, shot }) {
        await shot("Home on stock Android: no Phone, Messages or Contacts");
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        await page.getByRole("dialog", { name: "Apps" }).waitFor();
        await shot("Apps on stock Android");
      },
    },
    {
      id: "browser",
      title: "Alpha in a browser: what the phone's part leaves out",
      device: "browser",
      stories: ['spec/app/platform/index.md, "Story: Reach the phone\'s native capabilities"'],
      async run({ page, shot, open }) {
        await shot("Home in a browser");
        for (const app of ["Maps", "Settings"]) {
          await open(app);
          await page.waitForTimeout(1500);
          await shot(`${app} in a browser`);
          await page.getByRole("button", { name: "Back", exact: true }).first().click();
          await homeOf(page).first().waitFor();
        }
        await open("Camera");
        await page.waitForTimeout(1500);
        await shot("Camera in a browser");
      },
    },
    {
      id: "resident-agent",
      title: "Talk to the agent on the phone, and when it is down",
      stories: ['spec/app/platform/index.md, "Story: Talk to the resident agent"'],
      async run({ page, shot, world }) {
        await ask(page, "What is on my calendar today?");
        await shot("the resident agent answered");
        world.residentAvailable = false;
        await ask(page, "And tomorrow?");
        await shot("the agent cannot be reached: the question stays in the composer");
        world.residentAvailable = true;
        await page.waitForTimeout(4000);
        const retry = page.getByRole("button", { name: /Try again|Retry/ }).first();
        if (await retry.isVisible()) await retry.click();
        else await page.getByRole("button", { name: "Send" }).click();
        await page.waitForTimeout(3500);
        await shot("the agent back: the question answered");
        world.ask.nextDropsWith = { text: "Tomorrow starts with the 1:1 with Maya at ten.", untold: [] };
        world.ask.nextReplyChunks = ["Tomorrow starts with the 1:1 with Maya at ten."];
        await ask(page, "What is first tomorrow?");
        await shot("the reply's stream broke before its end: its stored answer shown once");
      },
    },
    {
      id: "resident-broken",
      title: "A request the phone never sent, one that broke, one too long, and one nobody answers",
      stories: ['spec/app/platform/index.md, "Story: Talk to the resident agent"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const turn = /\/agent\/api\/conversations\/[^/]+\/messages(\/stream)?$/;
        const composer = page.getByRole("textbox", { name: "Message Alpha" });
        const native = (method: string) => onPhone((_world, name) => {
          void (globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> } }).Capacitor.nativePromise("ElizaAgent", name as string, {});
        }, method);
        await ask(page, "What is on my calendar today?");
        await shot("the resident agent answered");
        await native("stop");
        await page.waitForTimeout(1500);
        await composer.fill("Book the table for eight");
        await page.waitForTimeout(1500);
        await shot("the phone's agent stopped: nothing can be sent, Send is off and the words stay mine");
        await native("start");
        await page.waitForTimeout(3000);
        await composer.fill("");
        await page.reload({ waitUntil: "domcontentloaded" });
        await capture.home();
        await page.route(turn, (route) => (route.request().method() === "POST" ? route.fulfill({ status: 429, json: { error: "busy" }, headers: { "retry-after": "30" } }) : route.fallback()));
        await ask(page, "Is the kettle on?");
        await page.waitForTimeout(2000);
        await shot("the agent turned it away with a wait of thirty seconds");
        await page.unroute(turn);
        await composer.fill("");
        const broken = async (said: string, token: string, label: string) => {
          await page.route(turn, (route) => {
            const request = route.request();
            if (request.method() !== "POST") return route.fallback();
            return request.url().endsWith("/stream")
              ? route.fulfill({ headers: { "content-type": "text/event-stream" }, body: `data: ${JSON.stringify({ type: "status", activity: "thinking" })}\n\ndata: ${JSON.stringify({ type: "token", text: token })}\n\n` })
              : route.abort("connectionreset");
          });
          await ask(page, said);
          await page.waitForTimeout(4000);
          await shot(label);
          await page.unroute(turn);
          await page.waitForTimeout(500);
        };
        await broken("Tell Maya I will be late", "I have told Maya you will be", "the stream broke after the answer began, and asking again failed: it may have reached the agent");
        const said = page.getByRole("button", { name: /Retry|Try again|Check for reply/ }).first();
        if (await said.isVisible()) {
          await said.click();
          await page.waitForTimeout(3000);
          await shot("what it offers after a broken request, taken");
        }
        await composer.fill("");
        await broken("Read me the whole report", "word ".repeat(430_000), "an answer past two mebibytes ends as broken");
        await composer.fill("");
        await page.route(turn, (route) => (route.request().method() === "POST" ? route.abort("connectionreset") : route.fallback()));
        await ask(page, "Is the heating fixed?");
        await page.getByRole("img", { name: "May not have arrived" }).last().waitFor({ timeout: 30_000 });
        await shot("no answer began at all: the outcome cannot be known");
        await page.unroute(turn);
        await page.getByRole("button", { name: "Check for reply" }).last().click();
        await page.waitForTimeout(4000);
        await shot("Check for reply: whether it reached the agent, as the agent's own history says");
      },
    },
    {
      id: "stop-withdraws",
      title: "A request stopped before the agent was heard of is withdrawn, and may still have reached it",
      stories: ['spec/app/platform/index.md, "Story: Talk to the resident agent"'],
      async run({ page, shot, world }) {
        world.ask.stalled = true;
        world.ask.noStatus = true;
        world.ask.nextReplyChunks = [];
        await ask(page, "Remind me at noon to call the bank");
        await shot("asked, and nothing heard of it yet: Stop offered");
        await control(page, "Stop reply").click();
        await page.getByRole("img", { name: /Cannot tell yet|May not have arrived/ }).last().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(800);
        await shot("stopped: withdrawn, and whether it reached the agent is not known, Check for reply offered");
      },
    },
    {
      id: "try-again",
      title: "Told how long to wait: Maps' limit reached",
      stories: ['spec/app/platform/index.md, "Story: Be told when to try again"'],
      world(world) {
        world.maps.limited = 6;
      },
      async run({ page, shot, open, world }) {
        await open("Maps");
        await page.waitForTimeout(1500);
        const searches = () => world.maps.asked.filter(({ path }) => path.endsWith("/places/search")).length;
        const over = async () => {
          await page.getByText(/request limit reached|used your Maps allowance/).first().waitFor({ state: "hidden", timeout: 150_000 });
          await page.waitForTimeout(500);
        };
        await searchMaps(page, "Harbour");
        await shot("refused with a wait of six seconds: told to try again in a minute");
        const during = searches();
        await searchMaps(page, "Harbour Cafe");
        await shot(`searched again a moment later (${String(searches() - during)} requests went out)`);
        await over();
        await searchMaps(page, "Harbour Gallery");
        await page.getByText("Harbour Gallery").first().waitFor({ timeout: 15_000 }).catch(() => undefined);
        await shot(`the wait over (${String(searches() - during)} requests went out): the search answered`);
        world.maps.limited = 0;
        await searchMaps(page, "Harbour");
        await shot("refused without naming a wait: a minute is told all the same");
        await over();
        world.maps.limited = 150;
        await searchMaps(page, "Cafe");
        await shot("refused with a wait of two and a half minutes: told three minutes");
      },
    },
    {
      id: "try-again-held",
      title: "Nothing is sent while Maps waits out the limit it was told",
      stories: ['spec/app/platform/index.md, "Story: Be told when to try again"'],
      world(world) {
        world.maps.limited = 600;
      },
      async run({ page, shot, open, world }) {
        await open("Maps");
        await page.waitForTimeout(1500);
        const searches = () => world.maps.asked.filter(({ path }) => path.endsWith("/places/search")).length;
        const waiting = page.getByText(/request limit reached/).first();
        await searchMaps(page, "Harbour");
        await waiting.waitFor({ timeout: 60_000 });
        await shot("refused with a wait of ten minutes: told so");
        const during = searches();
        await searchMaps(page, "Harbour Cafe");
        await waiting.waitFor();
        await shot(`searched again while it waits: the wait still said, ${String(searches() - during)} requests went out`);
      },
    },
    {
      id: "try-again-other",
      title: "Other refusals: an allowance spent, a wait of more than a day, and the cloud unavailable",
      stories: ['spec/app/platform/index.md, "Story: Be told when to try again"'],
      async run({ page, shot, open, press }) {
        const day = 86_400_000;
        const refusals = [
          [402, { error: "allowance_exhausted", resetsAt: Date.now() + 3 * day - 60_000 }, {}, "the allowance is spent: told it resets in 3 days"],
          [402, { error: "allowance_exhausted", resetsAt: Date.now() - day }, {}, "an allowance reset already past is not taken for a wait"],
          [429, { error: "rate_limited", retryAt: Date.now() + 2 * day }, {}, "a wait of two days is more than a refusal may carry"],
          [503, { error: "service_unavailable" }, { "retry-after": "30" }, "the cloud unavailable with a wait: not a limit, and told later"],
          [503, {}, {}, "the cloud unavailable without a wait"],
        ] as const;
        for (const [status, json, headers, label] of refusals) {
          await page.route("**/cloud/api/v1/maps/places/search", (route) => route.fulfill({ status, json, headers }), { times: 1 });
          await open("Maps");
          await page.waitForTimeout(1500);
          await searchMaps(page, "Harbour");
          await shot(label);
          await press("home");
          await homeOf(page).first().waitFor();
          await page.reload({ waitUntil: "domcontentloaded" });
          await page.getByRole("button", { name: "Open conversation" }).or(page.getByRole("button", { name: "Type", exact: true })).first().waitFor({ timeout: 60_000 });
          await press("home");
          await homeOf(page).first().waitFor();
        }
      },
    },
    {
      id: "signed-out",
      title: "Signed out: asked to sign in, not told the cloud is down",
      stories: ['spec/app/platform/index.md, "Story: Be told when I must sign in"'],
      from: "launch",
      phone: (world) => {
        world.signedIn = false;
      },
      world(world) {
        world.signedIn = false;
      },
      async run({ page, shot }) {
        await page.getByRole("button", { name: "Send code" }).waitFor({ timeout: 240_000 });
        await shot("signed out: Alpha asks to sign in");
      },
    },
    {
      id: "mail-lease",
      title: "One more sign-in for mail on an older phone",
      stories: ['spec/app/platform/index.md, "Story: Be told when I must sign in"'],
      phone: (world) => {
        world.mailLease.held = false;
      },
      async run({ page, shot, open }) {
        await open("Inbox");
        await page.waitForTimeout(2500);
        await shot("Inbox asks for one more sign-in for mail");
        const control = page.getByRole("button", { name: /Connect Eliza Cloud|Reconnect/ }).first();
        await control.click();
        await page.waitForTimeout(2500);
        await shot("signed in for mail: Inbox read again");
      },
    },
    {
      id: "offline",
      title: "Android says the phone is offline, then online",
      stories: ['spec/app/platform/index.md, "Story: Send while my phone has a network"'],
      phone: (world) => {
        world.settings.connectivity = { online: false, validated: false, captivePortal: false, ssid: "" };
      },
      async run({ page, shot, open, onPhone, world, press }) {
        await open("Maps");
        await page.getByRole("region", { name: "Maps" }).waitFor();
        await page.waitForTimeout(1500);
        const asked = world.maps.asked.length;
        await searchMaps(page, "harbour");
        await shot(`Maps offline: ${String(world.maps.asked.length - asked)} requests left the phone`);
        await onPhone((phone) => {
          phone.settings.connectivity = { online: true, validated: true, captivePortal: false, ssid: "home" };
        });
        await searchMaps(page, "harbour cafe");
        await page.getByText("Harbour Cafe", { exact: true }).first().waitFor({ timeout: 15_000 }).catch(() => undefined);
        await shot(`online again, Maps still open: ${String(world.maps.asked.length - asked)} requests went out`);
        await press("home");
        await open("Maps");
        await page.getByRole("region", { name: "Maps" }).waitFor();
        await page.waitForTimeout(1500);
        await searchMaps(page, "harbour");
        await page.getByText("Harbour Cafe", { exact: true }).first().waitFor({ timeout: 15_000 }).catch(() => undefined);
        await shot(`Maps opened again online: ${String(world.maps.asked.length - asked)} requests went out`);
        await onPhone((phone) => {
          phone.settings.connectivity = { online: false, validated: false, captivePortal: false, ssid: "" };
        });
        const before = world.maps.asked.length;
        await searchMaps(page, "gallery");
        await shot(`offline again with Maps open: ${String(world.maps.asked.length - before)} requests left the phone`);
      },
    },
    {
      id: "online-by-android",
      title: "The page thinks it is offline, Android says connected: the message goes out",
      stories: ['spec/app/platform/index.md, "Story: Send while my phone has a network"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.addInitScript(() => {
          Object.defineProperty(Navigator.prototype, "onLine", { configurable: true, get: () => false });
        });
        await page.reload({ waitUntil: "domcontentloaded" });
        await capture.home();
        if (await page.evaluate(() => navigator.onLine)) throw new Error("the page still believes it is online");
        await ask(page, "Remind me what is on today");
        await shot("the WebView says offline, Android says connected: sent and answered");
      },
    },
    {
      id: "network-location",
      title: "Roughly where the phone is, without GPS",
      stories: ['spec/app/platform/index.md, "Story: Know roughly where my phone is without GPS"'],
      phone: (world) => {
        world.maps.here = undefined;
        world.maps.network = { latitude: 43.7384, longitude: 7.4246, accuracy: 900 };
      },
      async run({ page, shot, open }) {
        await open("Maps");
        await page.getByRole("region", { name: "Maps" }).waitFor();
        await page.waitForTimeout(6000);
        await shot("Maps placed by the networks the phone sees, without GPS");
        const recenter = page.getByRole("button", { name: "Recenter" });
        if (await recenter.isVisible()) await recenter.click();
        await page.waitForTimeout(1500);
        await shot("Recenter on the network position");
      },
    },
    {
      id: "feed",
      title: "The agent's live feed on my screen: words heard so far, until I stop",
      stories: ['spec/app/platform/feed.md, "Story: Follow what my agent does on my screen"'],
      async run(capture) {
        const { page, shot } = capture;
        await talkOnThisPhone(capture);
        for (let wait = 0; wait < 120 && feeds(capture, "voice") === 0; wait += 1) await page.waitForTimeout(500);
        if (feeds(capture, "voice") === 0) throw new Error("Talk on the phone opened no feed of the agent's voice events");
        await shot("Talk on the phone: the agent's feed open, nothing heard yet");
        const session = await page.evaluate(() => (globalThis as unknown as { alphaCapture: { world: { voice: { activeMicSession?: string } } } }).alphaCapture.world.voice.activeMicSession ?? "");
        const interim = page.locator("[data-alpha-voice-interim]");
        transcript(capture, session, "speech-start");
        transcript(capture, session, "partial", { seq: 1, text: "Move my dentist" });
        await interim.filter({ hasText: "Move my dentist" }).waitFor();
        await shot("the feed's first words, live on my screen");
        transcript(capture, "an-earlier-capture", "partial", { seq: 2, text: "Words of another screen" });
        transcript(capture, session, "partial", { seq: 2, text: "Move my dentist to Friday morning" });
        await interim.filter({ hasText: "Friday morning" }).waitFor();
        await shot("more words; another capture's feed is not shown");
        await control(page, "Stop voice conversation").click();
        await interim.waitFor({ state: "hidden" });
        for (let wait = 0; wait < 20 && feeds(capture, "voice") > 0; wait += 1) await page.waitForTimeout(250);
        transcript(capture, session, "partial", { seq: 3, text: "After the end" });
        await page.waitForTimeout(800);
        await shot(`stopped: the feed ended (${String(feeds(capture, "voice"))} open), nothing more reaches the screen`);
      },
    },
    {
      id: "come-back",
      title: "Leave Alpha for another app and come back",
      stories: ['spec/app/platform/index.md, "Story: Come back to my phone where I left it"'],
      async run({ page, shot, open }) {
        await open("Calendar");
        await page.waitForTimeout(1500);
        await shot("Calendar before leaving");
        await away(page);
        await page.waitForTimeout(1000);
        await shot("back in Calendar, where I left it");
      },
    },
    {
      id: "restart",
      title: "What each screen kept is there after a restart",
      stories: [
        'spec/app/platform/index.md, "Story: Keep my phone\'s state across restarts"',
        'spec/app/platform/index.md, "Story: Come back to my phone where I left it"',
        'spec/kit/draft.md, "Story: Keep what I am writing"',
      ],
      async run(capture) {
        const { page, shot, open } = capture;
        await open("Notes");
        await page.getByRole("button", { name: "New note" }).click();
        await page.getByLabel("Title").fill("Weekend market");
        await page.getByLabel("Note", { exact: true }).fill("Oat milk, lemons, rye bread");
        await page.waitForTimeout(1500);
        await shot("a note being written");
        await page.reload({ waitUntil: "domcontentloaded" });
        await page.getByRole("button", { name: "Open conversation" }).first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("after the restart: the trail and the note kept");
        const key = await page.evaluate(() => Object.keys(localStorage).find((one) => /^alpha\/app\/shell\/index@\d+$/.test(one)) ?? "");
        if (key === "") throw new Error(`no kept shell state among ${await page.evaluate(() => Object.keys(localStorage).join(", "))}`);
        const kept = JSON.parse(await page.evaluate((at) => localStorage.getItem(at) ?? "{}", key)) as Record<string, unknown>;
        const row = page.getByRole("button", { name: /Weekend market/ }).first();
        if (await row.isVisible()) await row.click();
        await page.getByText("Oat milk, lemons, rye bread").or(page.locator("textarea, [contenteditable]").first()).first().waitFor();
        await page.waitForTimeout(1200);
        await shot("the note opened: every word kept");
        const set = (values: Record<string, unknown>) => JSON.stringify({ ...kept, ...values });
        const asides = () => page.evaluate((at) => Object.keys(localStorage).filter((one) => one.startsWith(`${at}.unreadable`)).length, key);
        await keepAndRestart(capture, { [key]: "", "alpha/app/shell/index@4": JSON.stringify(Object.fromEntries(Object.entries({ ...kept, trail: ["Files"] }).filter(([field]) => !/textAsk/i.test(field)))) });
        await shot(`the version before's state, its trail at Files: Alpha shows ${await showing(page)}`);
        await keepAndRestart(capture, { [key]: JSON.stringify({ trail: "not a trail" }), "alpha/app/shell/index@4": "" });
        await shot(`a value that is no state (${String(await asides())} set aside): afresh, Alpha shows ${await showing(page)}`);
        await keepAndRestart(capture, { [key]: JSON.stringify({ trail: 7 }), "alpha/app/shell/index@4": set({ trail: ["Files"] }) });
        await shot(`no state again, the version before's still kept (${String(await asides())} set aside): Alpha shows ${await showing(page)}`);
        const full = Object.fromEntries(["", ".2", ".3", ".4", ".5", ".6", ".7", ".8", ".9"].map((place) => [`${key}.unreadable${place}`, "held"]));
        await keepAndRestart(capture, { ...full, [key]: JSON.stringify({ trail: "full" }), "alpha/app/shell/index@4": "" });
        const stays = await page.evaluate((at) => localStorage.getItem(at) === JSON.stringify({ trail: "full" }), key);
        await shot(`every place for copies taken: the value ${stays ? "stays" : "is gone"}, Alpha runs in memory and shows ${await showing(page)}`);
      },
    },
    {
      id: "earlier-kept",
      title: "Preferences and places the earlier Alpha kept, carried over, and a value saved since",
      stories: ['spec/app/platform/adoption.md, "Story: Keep what the earlier Alpha kept"'],
      phone: () => {
        if (sessionStorage.getItem("capture.earlier") !== null) return;
        sessionStorage.setItem("capture.earlier", "given");
        for (const own of ["alpha.appearance", "alpha.preferences"]) localStorage.removeItem(own);
        localStorage.setItem("alpha.appearance.v1", "dark");
        localStorage.setItem("alpha.browser.device.v1", JSON.stringify({ askBeforeAgentActions: true, agentLocationEnabled: false, agentBrowserPageEnabled: false, autoLoadMailImages: false }));
        localStorage.setItem("alpha.maps.saved-places.v1", JSON.stringify({ version: 1, items: [
          { id: "a1", label: "Office", coordinate: { latitude: 43.7401, longitude: 7.4262 }, savedAt: 1 },
          { id: "a2", label: "Grandma", coordinate: { latitude: 43.7333, longitude: 7.4167 }, savedAt: 2 },
        ] }));
      },
      async run(capture) {
        const { page, shot, open, press } = capture;
        const display = async () => {
          await open("Settings");
          await page.getByRole("button", { name: /^General/ }).first().click();
          await page.getByRole("button", { name: /^Display/ }).first().click();
          await page.getByRole("group", { name: "Text size" }).waitFor();
          await page.waitForTimeout(800);
        };
        await shot("Home in the dark theme the earlier Alpha kept");
        await display();
        await shot("Display: Dark, as it was");
        await press("home");
        await homeOf(page).first().waitFor();
        await open("Settings");
        await page.getByRole("button", { name: /^Privacy/ }).first().click();
        await page.waitForTimeout(1500);
        await shot("Privacy: the shares the earlier Alpha had off are off");
        await press("home");
        await homeOf(page).first().waitFor();
        await open("Maps");
        await page.waitForTimeout(2500);
        const search = page.getByRole("searchbox", { name: "Search Maps" }).or(page.getByRole("textbox", { name: "Search Maps" })).first();
        await search.click();
        await page.waitForTimeout(1200);
        await shot("Maps: the places the earlier Alpha saved, Office and Grandma");
        await press("home");
        await homeOf(page).first().waitFor();
        await display();
        await page.getByRole("radio", { name: "Light" }).or(page.getByRole("button", { name: "Light", exact: true })).first().click();
        await page.waitForTimeout(1500);
        await shot("Light chosen since");
        await page.reload({ waitUntil: "domcontentloaded" });
        await page.getByRole("button", { name: "Open conversation" }).or(page.getByRole("button", { name: "Type", exact: true })).first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(2000);
        await press("home");
        await homeOf(page).first().waitFor();
        await shot("after a restart: what I saved since wins, Home is light");
      },
    },
    {
      id: "earlier-pending",
      title: "What the earlier Alpha kept in its connection plugin, on a phone that does not register it (MainActivity.java registers no AlphaConnectionPlugin)",
      stories: [earlier],
      world(world) {
        world.inbox.receipts.set("earlier-send-1", "succeeded");
      },
      phone: (world) => {
        const capacitor = (globalThis as unknown as { Capacitor: { PluginHeaders?: readonly { name: string }[] } }).Capacitor;
        let headers = capacitor.PluginHeaders;
        Object.defineProperty(capacitor, "PluginHeaders", { configurable: true, get: () => headers, set: (next: readonly { name: string }[]) => { headers = next.filter((one) => one.name !== "AlphaConnection"); } });
        const draftOwner = JSON.stringify(["production", "user-1", "org-1", "grant-1"]);
        world.platform.earlier.set(`inbox-drafts:v1:${draftOwner}`, JSON.stringify({ version: 1, id: "open-1", owner: draftOwner, to: ["jordan@northpoint.example"], subject: "Quarterly plan", body: "The draft that was open when Alpha updated.", mode: "compose" }));
      },
      async run(capture) {
        const { page, shot, open, press, world, onPhone } = capture;
        const identity = createHash("sha256").update(JSON.stringify(["https://device.alpha.invalid", world.notes.ownerIdentity, world.notes.owner])).digest("hex");
        const spec = { version: 1, name: "Morning note", description: "", trigger: { kind: "manual" }, steps: [{ id: "s1", kind: "Read", operation: "supplied_text", text: "Good morning" }] };
        await onPhone((phone, given) => {
          const [name = "", value = ""] = given as readonly string[];
          phone.platform.earlier.set(name, value);
        }, [`workflow-draft:v1:${identity}`, JSON.stringify({ format: 1, identity, spec })]);
        await page.reload({ waitUntil: "domcontentloaded" });
        await page.getByRole("button", { name: "Open conversation" }).or(page.getByRole("button", { name: "Type", exact: true })).first().waitFor({ timeout: 60_000 });
        await press("home");
        await homeOf(page).first().waitFor();
        await open("Workflows");
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.getByRole("button", { name: /^(More|Fewer) options$/ }).waitFor();
        const more = page.getByRole("button", { name: "More options" });
        if (await more.isVisible()) await more.click();
        await page.getByRole("button", { name: /^Steps/ }).click();
        await page.getByLabel("Name", { exact: true }).waitFor();
        await page.waitForTimeout(1500);
        await shot("the earlier Alpha's workflow draft, Morning note, never comes in: an empty builder");
        await press("home");
        await homeOf(page).first().waitFor();
        await open("Inbox");
        await page.waitForTimeout(3000);
        await page.getByRole("button", { name: /more folders$/i }).first().click();
        await page.waitForTimeout(800);
        await page.getByRole("menuitem", { name: /^Drafts/ }).or(page.getByRole("menuitemradio", { name: /^Drafts/ })).or(page.getByRole("button", { name: /^Drafts/ })).first().click();
        await page.waitForTimeout(2500);
        await shot("Inbox's Drafts after the update: the earlier draft Quarterly plan is not there");
      },
    },
    {
      id: "earlier-alpha",
      title: "The draft the earlier Alpha kept for Ask Alpha, on a phone that does not register its connection plugin",
      stories: [earlier],
      phone: (world) => {
        const capacitor = (globalThis as unknown as { Capacitor: { PluginHeaders?: readonly { name: string }[] } }).Capacitor;
        let headers = capacitor.PluginHeaders;
        Object.defineProperty(capacitor, "PluginHeaders", { configurable: true, get: () => headers, set: (next: readonly { name: string }[]) => { headers = next.filter((one) => one.name !== "AlphaConnection"); } });
        const binding = JSON.stringify(["https://device.alpha.invalid", "agent-owner", "agent-owner", null]);
        world.platform.earlier.set("assistant-draft:v1:039dd221f50d21fa406e39f3ab8c7de4be43a629d408fda760076a237af670b4", JSON.stringify({ version: 1, binding, revision: "r1", text: "Book the table for Friday at eight" }));
      },
      async run({ page, shot }) {
        await page.getByRole("button", { name: "Open conversation" }).click();
        await page.waitForTimeout(2000);
        await shot("Ask Alpha after the update: the earlier draft 'Book the table for Friday at eight' is not there");
      },
    },
    {
      id: "earlier-sms-draft",
      title: "The earlier Alpha's unsent texts, carried into Messages (AlphaMessagesComposerPort.java reads them)",
      stories: [earlier],
      phone: (world) => {
        const record = (binding: string, recipients: string, body: string) => JSON.stringify({ binding, recipients, body, origin: "owner", sim: "1", pictures: [], operation: null });
        world.platform.earlier.set("sms-draft:v1:new", record("sms-draft:v1:new", "+14155550188", "Are we still on for the hike?"));
        world.platform.earlier.set("sms-draft:v1:thread:1", record("sms-draft:v1:thread:1", "+14155550132", "Running ten minutes late, sorry"));
      },
      async run({ page, shot, open, press }) {
        await open("Messages");
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await page.waitForTimeout(1500);
        await shot("Messages after the update: the conversations");
        await page.getByRole("list", { name: "Conversations" }).getByRole("button", { name: "Maya Chen" }).click();
        await page.waitForTimeout(3000);
        await shot("Maya's conversation: the earlier Alpha's unsent text to her");
        await press("back");
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await page.getByRole("button", { name: "New message", exact: true }).first().click();
        await page.waitForTimeout(3000);
        await shot("New message: the earlier Alpha's unsent new text");
      },
    },
    {
      id: "earlier-slots-unread",
      title: "What no area of Alpha reads from the earlier store: the note being written, pending reminders, Calendar's sync and the Clock handoff",
      stories: [earlier],
      phone: (world) => {
        world.platform.earlier.set("notes-draft:v1:device", JSON.stringify({ version: 1, title: "Packing list", body: "Passport, charger, the blue scarf" }));
        world.platform.earlier.set("reminder-creations:v1:device", JSON.stringify({ version: 1, items: [{ id: "earlier-r1", title: "Renew the parking permit", dueDate: null }] }));
        world.platform.earlier.set("reminder-deletions:v1:device", JSON.stringify({ version: 1, ids: ["r-old"] }));
        world.platform.earlier.set("calendar-linked-sync:v1", JSON.stringify({ version: 1, pending: [{ id: "earlier-e1", title: "Dentist", start: "2026-12-02T09:00:00Z" }] }));
        world.platform.earlier.set("clock-handoff:v1:device", JSON.stringify({ version: 1, alarms: [{ id: "earlier-a1", hour: 6, minute: 45, label: "Gym" }] }));
      },
      async run({ page, shot, open, press }) {
        await open("Notes");
        await page.waitForTimeout(2500);
        await shot("Notes after the update: no Packing list being written");
        await press("home");
        await homeOf(page).first().waitFor();
        await addToHome(page, ["Reminders"]);
        await open("Reminders");
        await page.getByRole("region", { name: "Smart lists" }).waitFor();
        await page.getByLabel("Search reminders").fill("parking");
        await page.waitForTimeout(1500);
        await shot("Reminders after the update: Renew the parking permit not there");
      },
    },
    {
      id: "store-unreadable",
      title: "Alpha restarted on a phone whose store cannot be read at all",
      stories: ['spec/app/platform/index.md, "Story: Keep my phone\'s state across restarts"'],
      async run(capture) {
        const { page, shot, open } = capture;
        await open("Notes");
        await page.getByRole("button", { name: "New note" }).click();
        await page.getByLabel("Title").fill("Weekend market");
        await page.getByLabel("Note", { exact: true }).fill("Oat milk, lemons, rye bread");
        await page.waitForTimeout(1500);
        await shot("a note being written");
        await page.addInitScript(() => {
          Object.defineProperty(window, "localStorage", { configurable: true, get: () => { throw new DOMException("Access is denied for this document.", "SecurityError"); } });
        });
        await page.reload({ waitUntil: "domcontentloaded" });
        await page.getByRole("button", { name: "Open conversation" }).or(page.getByRole("button", { name: "Type", exact: true })).or(page.getByText("Something went wrong")).first().waitFor({ timeout: 90_000 });
        await page.waitForTimeout(2500);
        await shot(`the store refuses every read (SecurityError): Alpha opens in memory on ${await showing(page)}`);
        if (await homeOf(page).first().isVisible()) {
          await open("Notes");
          await page.waitForTimeout(2500);
          await shot("Notes: nothing Alpha kept shows");
        }
      },
    },
  ] satisfies Flow[]).map(steady),
  unshown: [
    {
      story: 'spec/app/platform/adoption.md, "Story: Keep what the earlier on-device agent stored"',
      why: "The earlier agent's store is brought in by Alpha's product plugin inside the on-device agent process, before the agent is ready; the page only ever talks to that agent, and the capture's agent is the fake one, which has no earlier store.",
    },
    {
      story: 'spec/app/platform/index.md, "Story: Ship only what this build allows"',
      why: "It is a property of how the page is built and signed (its Content-Security-Policy and whether test mocks are compiled in); the capture serves a build made with the app's test allowance so that its fakes can stand in, which is exactly the build this story keeps off a phone, so no screen of it shows the shipped build's limits.",
    },
  ],
};
