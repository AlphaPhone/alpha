import type { Locator, Page } from "playwright";
import type { AreaFlows, Capture, PhoneWorld } from "../flow.ts";
import { type Answer, answer, answering, storageRefuses } from "./settings.ts";
import { asLauncher, asksAlpha, textAsk, updateReady, updateSettled } from "./shell.ts";

const walk = 'spec/app/startup/access.md, "Story: Walk through each access in order"';
const allow = 'spec/app/startup/access.md, "Story: Allow, or go to Android\'s Settings"';
const ready = 'spec/app/startup/access.md, "Story: Be asked when Alpha is ready for it"';
const again = 'spec/app/startup/access.md, "Story: Look at access again"';
const allSet = 'spec/app/startup/access.md, "Story: Hear that all is set"';
const finished = 'spec/app/startup/finish.md, "Story: Hear that all is set"';
const named = 'spec/app/startup/steps.md, "Story: Know each access by name"';
const owner = 'spec/app/startup/actor.md, "Story: Only the owner answers for the phone"';
const where = 'spec/app/startup/index.md, "Story: Come up knowing where Alpha runs"';
const mock = 'spec/app/startup/index.md, "Story: Start in mock mode only in a test build"';
const surface = 'spec/app/startup/index.md, "Story: Show the surface that fits"';
const agent = 'spec/app/startup/index.md, "Story: Wait for the agent"';
const called = 'spec/app/startup/index.md, "Story: Be called up as the assistant"';
const listen = 'spec/app/startup/call.md, "Story: Listen only when I just asked for it"';
const oneHome = 'spec/app/startup/instance.md, "Story: Stay one Home"';
const journal = 'spec/app/startup/journal.md, "Story: Remember what went wrong"';
const wrong = 'spec/app/startup/recovery.md, "Story: See that something went wrong, and get out of it"';
const lost = 'spec/app/startup/recovery.md, "Story: Come back after the page is lost"';
const drafts = 'spec/app/startup/recovery.md, "Story: Keep my drafts through a rebuild"';

/** The button named `name` on the topmost layer that draws one. */
const tap = (page: Page, name: string) => page.getByRole("button", { name, exact: true }).last().click();

/** The walkthrough showing step `step`, which a cold first page can take a minute or two to reach. */
const atStep = (page: Page, step: number) => page.getByText(new RegExp(`^Step ${String(step)} of \\d+$`)).waitFor({ timeout: 180_000 });

/** Home, drawn and taking input. */
const onHome = (page: Page) => page.locator("[data-alpha-home-layer]:not([inert])").first().waitFor({ timeout: 180_000 });

/** Where the walkthrough stands: "Step 2 of 7". */
const place = (page: Page) => page.getByText(/^Step \d+ of \d+$/);

/** Skip the step shown, and wait until the walkthrough shows the next one or has ended. */
async function skipStep(page: Page) {
  const left = (await place(page).textContent()) ?? "";
  await tap(page, "Skip");
  await page.getByText(left, { exact: true }).waitFor({ state: "detached" });
  await place(page).or(page.locator("[data-alpha-home-layer]:not([inert])")).or(page.getByText("All set", { exact: true })).first().waitFor();
}

export async function throughToHome(page: Page, shot: Capture["shot"]) {
  const done = page.getByText("All set", { exact: true });
  const ready = page.locator("[data-alpha-home-layer]:not([inert])");
  await place(page).or(done).or(ready).first().waitFor({ timeout: 180_000 });
  while (await place(page).isVisible()) await skipStep(page);
  if (await done.isVisible()) await tap(page, "Done");
  await onHome(page);
  await shot("Home ready for its first request");
}

export const assistantLaunch = (world: PhoneWorld) => {
  world.launcher.assistant = sessionStorage.getItem("alpha-capture-assistant-closed") === null;
};

export async function assistantVisit(page: Page, shot: Capture["shot"], inspect: (ask: Locator) => Promise<void>) {
  const close = page.locator("[data-alpha-assistant-surface]").getByRole("button", { name: "Close" });
  await close.waitFor({ timeout: 240_000 });
  const ask = page.getByRole("textbox", { name: "Message Alpha" });
  await ask.waitFor();
  await inspect(ask);
  await close.click();
  await close.waitFor({ state: "hidden" });
  await page.evaluate(() => sessionStorage.setItem("alpha-capture-assistant-closed", "1"));
  await page.reload();
  await throughToHome(page, shot);
}

async function continueAllowed(page: Page, access: string, word: string, last = false) {
  const current = page.locator('[aria-current="step"]').filter({ has: page.getByText(access, { exact: true }) });
  await current.getByRole("status").getByText(word, { exact: true }).waitFor();
  if (last) await page.getByText("Ready to continue", { exact: true }).waitFor();
  await page.getByRole("button", { name: "Skip", exact: true }).waitFor({ state: "detached" });
  await tap(page, "Continue");
}

/** Skip steps until the walkthrough shows step `step`. */
async function skipTo(page: Page, step: number) {
  while (!(await page.getByText(new RegExp(`^Step ${String(step)} of \\d+$`)).isVisible())) await skipStep(page);
}

/** The fake phone answers `answers` so from Alpha's next start on, and Alpha starts again. */
async function startAnswering({ page }: Capture, answers: { readonly [call: string]: Answer }) {
  await page.addInitScript(answering, JSON.stringify(answers));
  await page.reload();
}

/** Saves of the walkthrough's progress fail from now on, as on a phone whose storage is full, or go through again. */
const savesFail = ({ page }: Capture, failing: boolean) => storageRefuses(page, failing ? ["alpha/app/startup/access"] : []);

const notificationsPromptGranted = (world: PhoneWorld) => {
  world.settings.permissionStates.notifications = "prompt";
  world.settings.permissionReplies.notifications = "granted";
};

const cameraPromptGranted = (world: PhoneWorld) => {
  world.settings.permissionStates.camera = "prompt";
  world.settings.permissionReplies.camera = "granted";
};

async function openDevProblemLog(capture: Capture, afterDeveloper?: () => Promise<void>) {
  const { page } = capture;
  await page.goto(`${page.url().split("?")[0] ?? ""}?tools=1`);
  await capture.home();
  await capture.open("Settings");
  await tap(page, "Developer");
  if (afterDeveloper !== undefined) await afterDeveloper();
  await tap(page, "Problem log");
  await page.getByRole("button", { name: "Clear problem log" }).waitFor();
}

async function clearProblemLog(page: Page, shot: Capture["shot"]) {
  await tap(page, "Clear problem log");
  await shot("clearing asks first");
  await tap(page, "Clear log");
  await page.getByRole("button", { name: "Clear problem log" }).waitFor({ state: "detached" });
  await shot("cleared: no problems");
}

async function openAccessReview(capture: Capture, cameraSettings = true) {
  const { page } = capture;
  await privacy(capture);
  await tap(page, "Review access setup");
  await page.getByRole("button", { name: "Done" }).waitFor();
  if (cameraSettings) await page.getByRole("button", { name: "Settings" }).nth(2).click();
}

async function askCameraHeld(capture: Capture) {
  await openAccessReview(capture);
  await answer(capture, { "AlphaDevice.requestAccessPermission": "held" });
  await capture.page.getByRole("button", { name: "Allow", exact: true }).first().click();
}

/** Alpha started again with the code its page has not loaded yet out of reach, so that it cannot start. */
async function breaks(page: Page) {
  const html = await (await page.request.get(page.url())).text();
  const loaded = new Set([...html.matchAll(/(?:src|href)="([^"]+\.js)"/g)].map((found) => found[1]));
  await page.route("**/assets/*.js", (route) => (loaded.has(new URL(route.request().url()).pathname) ? route.continue() : route.abort()));
  await page.reload();
  await page.getByText("Something went wrong").waitFor({ timeout: 60_000 });
}

/** Settings opened from Home, at its Privacy page. */
async function privacy({ open, page }: Capture) {
  await open("Settings");
  await tap(page, "Privacy");
  await page.getByRole("button", { name: "Review access setup" }).waitFor();
}

export const startup: AreaFlows = {
  area: "startup",
  flows: [
    {
      id: "access-walkthrough",
      title: "First launch: each access in order",
      from: "launch",
      stories: [walk, named],
      phone: (world) => {
        world.settings.permissionStates.camera = "prompt";
      },
      async run({ page, shot }) {
        await atStep(page, 1);
        while (await place(page).isVisible()) {
          await shot((await place(page).textContent()) ?? "a step");
          await skipStep(page);
        }
        await onHome(page);
        await shot("every step passed: Home");
      },
    },
    {
      id: "allow-or-settings",
      title: "Allow once, then Android's Settings",
      from: "launch",
      stories: [allow, walk, named, owner],
      phone: (world) => {
        world.settings.permissionStates.notifications = "prompt";
        world.settings.permissionReplies.notifications = "granted";
        world.settings.permissionStates.camera = "prompt";
        world.settings.permissionReplies.camera = "denied";
        world.maps.allowed = "granted";
        world.maps.precision = "approximate";
        world.settings.facts.locationEnabled = false;
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await atStep(page, 1);
        await shot("Notifications never asked: Allow");
        await page.getByRole("button", { name: "Continue", exact: true }).click({ force: true });
        await page.getByText("Allow first").waitFor();
        await shot("Continue before allowing: Allow first");
        await tap(page, "Allow");
        await continueAllowed(page, "Notifications", "Allowed");
        await atStep(page, 3);
        await shot("Notifications allowed, on to the camera");
        await tap(page, "Allow");
        await page.getByText("Still off").waitFor();
        await shot("Android said no: Still off, Settings offered");
        await onPhone((world) => { world.settings.permissionStates.camera = "granted"; });
        await tap(page, "Settings");
        await continueAllowed(page, "Camera", "Only while using");
        await atStep(page, 4);
        await shot("camera allowed on Android's page; location allowed but the phone's location off: Settings");
        await onPhone((world) => { world.settings.facts.locationEnabled = true; });
        await tap(page, "Settings");
        await continueAllowed(page, "Location", "Approximate · while using");
        await atStep(page, 5);
        await shot("location switched on in Android's Settings: Approximate, on to the calendar");
        await tap(page, "Allow");
        await continueAllowed(page, "Calendar", "Read & write", true);
        await onHome(page);
        await shot("last step passed: straight Home, no All set");
      },
    },
    {
      id: "access-stalls",
      title: "An access that cannot be checked, or never answers",
      from: "launch",
      stories: [allow, walk, named],
      phone: (world) => {
        world.settings.permissionStates.camera = "denied";
        world.maps.allowed = "prompt";
        world.maps.answer = new Promise(() => undefined);
        world.files.access = "unsupported";
      },
      async run({ page, shot, onPhone }) {
        await atStep(page, 1);
        await shot("notifications and camera need Android's Settings, files could not be checked");
        await skipTo(page, 4);
        await shot("location never asked");
        await tap(page, "Allow");
        await shot("Android's prompt open: Checking");
        await page.getByRole("button", { name: "Check", exact: true }).waitFor({ timeout: 40_000 });
        await shot("twenty seconds unanswered: Check and Skip");
        await skipTo(page, 7);
        await shot("files could not be checked: Try again");
        await onPhone((world) => { world.files.access = "granted"; });
        await tap(page, "Try again");
        await continueAllowed(page, "Files", "All files", true);
        await onHome(page);
        await shot("files read again and allowed: the last step passed, Home");
      },
    },
    {
      id: "asked-when-ready",
      title: "Sign in first, then the walkthrough",
      from: "launch",
      stories: [ready, walk],
      world(world) {
        world.signedIn = false;
      },
      phone: (world) => {
        world.signedIn = false;
        world.voice.startupSignIn = {
          startEmail: () => Promise.resolve({ request: 1, attempt: 1, verdict: "code-on-its-way", expiresAt: Math.floor(Date.now() / 1000) + 600, resendAt: Math.floor(Date.now() / 1000) + 30 }),
          verify: () => {
            world.signedIn = true;
            return Promise.resolve({ request: 1, attempt: 1, verdict: "signed-in-as", credentialId: world.voice.credentialId, google: "not-requested" });
          },
        };
      },
      async run({ page, shot, world }) {
        const email = page.getByRole("textbox", { name: "Email" });
        await email.waitFor({ timeout: 180_000 });
        await shot("signed out: sign-in, no walkthrough over it");
        await email.fill("owner@example.com");
        await tap(page, "Send code");
        const code = page.getByRole("textbox", { name: "Code" });
        await code.waitFor();
        await shot("code on its way, walkthrough still held");
        world.signedIn = true;
        await code.fill("123456");
        await tap(page, "Verify");
        await atStep(page, 1);
        await shot("signed in: the walkthrough begins");
        await throughToHome(page, shot);
      },
    },
    {
      id: "image-grants-ahead",
      title: "An Alpha image that allowed most accesses ahead",
      from: "launch",
      stories: [ready, walk],
      phone: (world) => {
        world.settings.permissionStates.notifications = "granted";
        world.settings.permissionStates.camera = "granted";
      },
      async run({ page, shot }) {
        await page.getByText("Read; add after review").waitFor({ timeout: 180_000 });
        await shot("everything the image allowed passed: only the calendar is asked");
        await tap(page, "Allow");
        await continueAllowed(page, "Calendar", "Read & write", true);
        await onHome(page);
        await shot("calendar allowed: Home");
      },
    },
    {
      id: "look-again",
      title: "Look at access again from Settings",
      stories: [again, owner, named],
      async run(capture) {
        const { page, shot } = capture;
        await privacy(capture);
        await shot("Privacy: Review access setup");
        await tap(page, "Review access setup");
        await page.getByRole("button", { name: "Done" }).waitFor();
        await shot("every access in review, each with Settings");
        await page.getByRole("button", { name: "Settings" }).nth(2).click();
        await page.waitForTimeout(1_000);
        await shot("the camera looked at: Allowed, Android's Settings offered");
        await tap(page, "Done");
        await page.getByRole("button", { name: "Review access setup" }).waitFor();
        await shot("Done: back on Privacy, setup untouched");
      },
    },
    {
      id: "where-on-phone",
      title: "Coming up on an Alpha phone",
      from: "launch",
      stories: [where, surface, agent],
      async run(capture) {
        const { page, shot } = capture;
        await atStep(page, 1);
        await page.waitForTimeout(2_000);
        await shot("first launch on an Alpha image: the walkthrough before Home");
        await capture.home();
        await shot("Home of an Alpha image: Phone, Messages and Contacts");
      },
    },
    {
      id: "where-in-browser",
      title: "Coming up in a browser",
      device: "browser",
      stories: [where, surface],
      async run({ shot }) {
        await shot("a plain page in a browser: no Phone, Messages or Contacts, no walkthrough");
      },
    },
    {
      id: "facts-unanswered",
      title: "A phone that will not say what it is",
      from: "launch",
      stories: [where, agent],
      phone: (world) => {
        Object.defineProperty(world.settings, "gate", { get: () => Promise.reject(new Error("the phone will not say")) });
      },
      async run(capture) {
        const { page, shot } = capture;
        await atStep(page, 1);
        await shot("the phone refused every fact it was asked: Alpha starts anyway, the walkthrough");
        await capture.home();
        await shot("Home after the phone refused its facts");
      },
    },
    {
      id: "facts-never-answered",
      title: "A phone that never says what it is",
      from: "launch",
      stories: [where],
      phone: (world) => {
        world.settings.gate = new Promise<void>((resolve) => {
          (globalThis as { answerStartupFacts?: () => void }).answerStartupFacts = resolve;
        });
      },
      async run({ page, shot }) {
        await page.waitForTimeout(3_000);
        await shot("the phone has not said what it is yet");
        await page.waitForTimeout(15_000);
        await shot("eighteen seconds without an answer");
        await page.waitForTimeout(20_000);
        await page.getByRole("status", { name: "Loading Alpha" }).first().waitFor();
        await shot("thirty-eight seconds, past the agent's thirty: still the mark alone");
        await page.evaluate(() => (globalThis as { answerStartupFacts?: () => void }).answerStartupFacts?.());
        await throughToHome(page, shot);
      },
    },
    {
      id: "not-the-launcher",
      title: "A phone where Alpha is not the launcher",
      stories: [surface, where],
      phone: (world) => {
        world.launcher.launcher = false;
        world.settings.launcher = false;
      },
      async run({ shot }) {
        await shot("Alpha as an ordinary app, not Android's Home");
      },
    },
    {
      id: "assistant-surface",
      title: "Called up as the assistant",
      from: "launch",
      stories: [surface, called, listen],
      phone: assistantLaunch,
      async run({ page, shot }) {
        await assistantVisit(page, shot, async (ask) => {
          await shot("the assistant alone, ready for text");
          await ask.fill("Plan tomorrow");
          await shot("the assistant draft before closing");
        });
      },
    },
    {
      id: "agent-unreachable",
      title: "Waiting for the agent, and it does not answer",
      from: "launch",
      stories: [agent, allSet, finished],
      world: (world) => {
        world.residentAvailable = false;
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await page.getByText("Alpha could not reach your assistant").waitFor({ timeout: 60_000 });
        await atStep(page, 1);
        await shot("agent unreachable on first launch: said over the walkthrough");
        while (await place(page).isVisible()) await skipStep(page);
        await page.getByText("All set", { exact: true }).waitFor();
        await page.getByText("Connection failed", { exact: true }).waitFor();
        await shot("the walkthrough finished with a connection failure");
        await tap(page, "Done");
        await onHome(page);
        await page.getByText("Alpha could not reach your assistant").waitFor();
        await shot("agent unreachable: said on Home, Try again");
        world.residentAvailable = true;
        await tap(page, "Try again");
        await page.getByText("Alpha could not reach your assistant").waitFor({ state: "detached", timeout: 30_000 });
        await shot("the agent answered: Home as usual");
      },
    },
    {
      id: "agent-silent",
      title: "An agent that never answers",
      from: "launch",
      stories: [agent],
      async run(capture) {
        const { page, shot } = capture;
        await page.route("**/agent/api/health", () => undefined);
        await page.reload();
        await page.waitForTimeout(1_500);
        await shot("the agent has not answered yet");
        await page.getByText("Alpha could not reach your assistant").waitFor({ timeout: 40_000 });
        await shot("no answer: counted unreachable, said over the walkthrough");
        await page.unroute("**/agent/api/health");
        await throughToHome(page, shot);
      },
    },
    {
      id: "mock-mode",
      title: "Mock mode in a test build, and leaving it",
      stories: [mock],
      async run(capture) {
        const { page, shot } = capture;
        await shot("started without asking for mock mode: no banner");
        const address = new URL(page.url());
        address.search = "?mock=1&fixtures=1";
        await page.goto(address.href);
        await capture.home();
        await shot("mock mode asked: its banner over Home");
        const exit = page.getByRole("button", { name: "Exit mock mode" });
        if (!(await exit.isVisible())) return;
        await capture.open("Settings");
        await shot("the banner stays over every screen");
        await exit.click();
        await shot("Exit mock mode: the banner is gone");
      },
    },
    {
      id: "one-home",
      title: "One Alpha, however often it is opened",
      stories: [oneHome],
      async run(capture) {
        const { page, shot } = capture;
        const address = page.url();
        await shot("Alpha open");
        await page.goto("about:blank");
        const other = await page.context().newPage();
        await other.goto(address, { timeout: 180_000 });
        await other.locator("[data-alpha-home-layer]:not([inert])").first().waitFor({ timeout: 180_000 });
        await page.goto(address);
        await page.getByText("Alpha is open in another window").waitFor();
        await shot("a second start: Alpha is open in another window");
        await other.close();
        await page.reload();
        await capture.home();
        await shot("the other closed: this start is Alpha's Home");
      },
    },
    {
      id: "part-stopped",
      title: "Something went wrong, and getting out of it",
      from: "launch",
      stories: [wrong, lost],
      async run(capture) {
        const { page, shot } = capture;
        await breaks(page);
        await shot("Alpha's code could not load: Something went wrong, Reload");
        if (await page.getByRole("button", { name: "Switch Home" }).count()) throw new Error("Switch Home offered without the role");
        await page.getByText("Diagnostics").click();
        await shot("Diagnostics: the kind of failure, version and platform only");
        await page.unroute("**/assets/*.js");
        await tap(page, "Reload");
        await capture.home();
        await shot("Reload: the page is rebuilt, Home again");
      },
    },
    {
      id: "drafts-kept",
      title: "What I typed survives a rebuild of the page",
      stories: [drafts, lost],
      async run(capture) {
        const { page, shot } = capture;
        await capture.open("Notes");
        await tap(page, "New note");
        await page.getByRole("textbox", { name: "Note" }).fill("Pack the spare charger");
        await shot("a note being written");
        await page.reload();
        await page.getByText("Pack the spare charger").first().waitFor({ timeout: 60_000 });
        await shot("after the page was rebuilt: back in Notes, the note kept");
      },
    },
    {
      id: "drafts-kept-reload",
      title: "What I typed survives the failure screen's Reload",
      stories: [drafts, lost, wrong],
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(90_000);
        await capture.open("Notes");
        await tap(page, "New note");
        await page.getByRole("textbox", { name: "Note" }).fill("Return the library books");
        await page.waitForTimeout(1_500);
        await shot("a note being written");
        await breaks(page);
        await shot("the page broke: Something went wrong, Reload");
        await page.unroute("**/assets/*.js");
        await tap(page, "Reload");
        await page.getByText("Return the library books").first().waitFor();
        await page.waitForTimeout(1_000);
        await shot("Reload: rebuilt at once, the note kept");
      },
    },
    {
      id: "problem-log",
      title: "What went wrong, remembered and cleared",
      stories: [journal],
      phone: (world) => {
        world.settings.crashes = [
          { at: Date.now() - 86_400_000, source: "uncaught", errorClass: "java.lang.IllegalStateException" },
          { at: Date.now() - 60_000, source: "renderer", kind: "render", errorClass: "TypeError" },
        ];
      },
      async run(capture) {
        const { page, shot } = capture;
        await capture.open("Settings");
        await page.getByRole("button", { name: "About" }).waitFor();
        await shot("Settings of a product build: no Developer page");
        const developer = page.getByRole("button", { name: "Developer", exact: true });
        if (!(await developer.isVisible())) return;
        await developer.click();
        await tap(page, "Problem log");
        await page.getByRole("button", { name: "Clear problem log" }).waitFor();
        await shot("the problem log: a crash and a failure to draw");
        await clearProblemLog(page, shot);
      },
    },
    {
      id: "problem-log-development",
      title: "A development build's problem log: Android's own log counted, and cleared",
      stories: [journal],
      phone: (world) => {
        const day = 86_400_000;
        if (sessionStorage.getItem("alpha-capture-cleared") === "1") return;
        world.settings.crashes = [
          { at: Date.now() - 40 * day, source: "uncaught", errorClass: "java.lang.IllegalStateException" },
          ...Array.from({ length: 54 }, (_, at) => (at % 2 === 0
            ? { at: Date.now() - (54 - at) * 3_600_000, source: "uncaught" as const, errorClass: "TypeError" }
            : { at: Date.now() - (54 - at) * 3_600_000, source: "renderer" as const, kind: "render" as const, errorClass: "TypeError" })),
        ];
      },
      async run(capture) {
        const { page, shot } = capture;
        await openDevProblemLog(capture, () => shot("a development build: Developer"));
        await shot("fifty-five problems Android kept, one forty days old: the bridge to its log keeps fifty, and fifty are counted");
        await clearProblemLog(page, shot);
        await page.evaluate(() => { sessionStorage.setItem("alpha-capture-cleared", "1"); });
        await page.reload();
        await page.getByRole("button", { name: "Developer", exact: true }).last().waitFor({ timeout: 90_000 });
        await tap(page, "Developer");
        await tap(page, "Problem log");
        await page.getByText("No problems").first().waitFor({ timeout: 90_000 });
        await shot("after a restart with Android's log empty: no problems counted");
      },
    },
    {
      id: "walk-restart",
      title: "Alpha restarted in the middle of the walkthrough",
      from: "launch",
      stories: [walk],
      phone: (world) => {
        world.settings.permissionStates.camera = "prompt";
      },
      async run(capture) {
        const { page, shot } = capture;
        await atStep(page, 1);
        await skipTo(page, 3);
        await shot("step 3, two steps passed");
        await page.reload();
        await atStep(page, 3);
        await shot("restarted: the saved progress kept, step 3 again");
        await throughToHome(page, shot);
      },
    },
    {
      id: "save-fails",
      title: "A step whose save failed, asked again after a restart",
      from: "launch",
      stories: [walk, allow],
      phone: notificationsPromptGranted,
      async run(capture) {
        const { page, shot } = capture;
        await atStep(page, 1);
        await savesFail(capture, true);
        await tap(page, "Allow");
        await page.waitForTimeout(2_000);
        await shot("Allow while the phone cannot save: Not saved, and no prompt");
        const skip = page.getByRole("button", { name: "Skip", exact: true }).last();
        if (await skip.isVisible()) {
          await skip.click();
          await page.waitForTimeout(1_500);
          await shot("Skip not saved: said so");
        }
        await savesFail(capture, false);
        await page.reload();
        await atStep(page, 1);
        await shot("restarted: the step whose save failed asked again");
        await throughToHome(page, shot);
      },
    },
    {
      id: "carried-over",
      title: "A stored walkthrough progress record carried over",
      from: "launch",
      stories: [walk],
      async run(capture) {
        const { page, shot } = capture;
        await atStep(page, 1);
        await page.addInitScript(() => {
          if (sessionStorage.getItem("alpha-capture-carried") !== null) return;
          sessionStorage.setItem("alpha-capture-carried", "1");
          for (const key of Object.keys(localStorage)) if (key.startsWith("alpha/app/startup/access")) localStorage.removeItem(key);
          localStorage.setItem("alpha:startup-permission-walkthrough:v1", JSON.stringify({ version: 4, status: "pending", step: 3, choices: ["continued", "skipped", "continued"] }));
        });
        await page.reload();
        await place(page).waitFor({ timeout: 180_000 });
        await shot("the stored walkthrough's three steps passed: on from step 4");
        await throughToHome(page, shot);
      },
    },
    {
      id: "image-step-unanswered",
      title: "An image step Android never answers",
      from: "launch",
      stories: [ready, walk],
      async run(capture) {
        const { page, shot } = capture;
        await startAnswering(capture, { "AlphaDevice.accessPermissionStatus": "held" });
        await page.waitForFunction(() => (globalThis as { alphaCaptureHeld?: (readonly [string, unknown])[] }).alphaCaptureHeld?.some(([call]) => call === "AlphaDevice.accessPermissionStatus") === true, undefined, { timeout: 180_000 });
        await page.waitForTimeout(3_000);
        await shot("the image's first step still being read");
        await place(page).waitFor({ timeout: 180_000 });
        await page.waitForTimeout(5_000);
        await shot("twenty-five seconds unanswered: still shown, with Skip");
        await tap(page, "Skip");
        await page.getByText(/^Step 1 of \d+$/).waitFor({ state: "detached" });
        await page.waitForTimeout(1_000);
        await shot("skipped: the startup mark alone while the next image step is read");
        await atStep(page, 3);
        await shot("twenty seconds later the camera's step, unanswered too: shown, with Skip");
        await answer(capture, { "AlphaDevice.accessPermissionStatus": "usual" });
        await throughToHome(page, shot);
      },
    },
    {
      id: "walk-covered",
      title: "The walkthrough waits under an update and Android's text Ask Alpha",
      from: "launch",
      stories: [ready],
      phone: asksAlpha,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await atStep(page, 1);
        await shot("the walkthrough, nothing over it");
        await onPhone(updateReady);
        await page.getByText("Updating Alpha…").waitFor();
        await place(page).waitFor({ state: "detached" });
        await shot("an update over it: the walkthrough waits");
        await onPhone(updateSettled);
        await atStep(page, 1);
        await shot("the update cancelled: the walkthrough where it was");
        await onPhone(textAsk);
        await place(page).waitFor({ state: "detached" });
        await page.getByRole("button", { name: "Close Ask Alpha" }).waitFor();
        await shot("Android's text Ask Alpha called up while the walkthrough waits");
        await capture.press("back");
        await page.getByRole("button", { name: "Close Ask Alpha" }).waitFor({ state: "detached" });
        await atStep(page, 1);
        await shot("Back: the walkthrough where it was");
        await throughToHome(page, shot);
      },
    },
    {
      id: "look-again-pending",
      title: "Done while Android's prompt is still open, and its answer after",
      stories: [again],
      phone: cameraPromptGranted,
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(90_000);
        await askCameraHeld(capture);
        await page.waitForTimeout(1_000);
        await shot("Allow tapped: Android's prompt open, the camera being asked");
        await tap(page, "Done");
        await page.getByRole("button", { name: "Review access setup" }).waitFor();
        await page.waitForTimeout(1_000);
        await shot("Done while the prompt is open: back on Privacy, the request left to finish");
        await answer(capture, { "AlphaDevice.requestAccessPermission": "usual" });
        await page.waitForTimeout(1_500);
        await shot("Android answered after the review was left: Privacy undisturbed");
        await tap(page, "Review access setup");
        await page.getByRole("button", { name: "Done" }).waitFor();
        await page.waitForTimeout(1_500);
        await shot("looked at again: the camera allowed");
      },
    },
    {
      id: "area-stopped",
      title: "An app that cannot be drawn",
      stories: [wrong],
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(90_000);
        await page.reload();
        await onHome(page);
        await page.route("**/assets/*.js", (route) => route.abort());
        await capture.open("Workflows");
        await page.getByText("This part of Alpha stopped").waitFor();
        await page.unroute("**/assets/*.js");
        await shot("a page that could not be drawn: a notice in it, not the Something went wrong screen");
        await tap(page, "Try again");
        await page.getByText("This part of Alpha stopped").waitFor({ state: "detached" });
        await page.getByRole("button", { name: "Filter workflows" }).waitFor();
        await shot("Try again: the page drawn");
      },
    },
    {
      id: "problem-log-old",
      title: "An old failure beside a newer one",
      stories: [journal],
      phone: (world) => {
        world.settings.crashes = [
          { at: Date.now() - 40 * 86_400_000, source: "uncaught", errorClass: "java.lang.IllegalStateException" },
          { at: Date.now() - 60_000, source: "renderer", kind: "render", errorClass: "TypeError" },
        ];
      },
      async run(capture) {
        capture.page.setDefaultTimeout(90_000);
        await openDevProblemLog(capture);
        await capture.shot("a failure forty days old dropped, one of a minute ago kept: counted, without its time or kind");
      },
    },
    {
      id: "look-again-allow",
      title: "Allow in a review, and Android's prompt after Done",
      stories: [again],
      phone: cameraPromptGranted,
      async run(capture) {
        const { page, shot } = capture;
        await openAccessReview(capture, false);
        await shot("the review: the camera never asked");
        await page.getByRole("button", { name: "Settings" }).nth(2).click();
        await page.getByRole("button", { name: "Allow", exact: true }).first().waitFor();
        await shot("the camera looked at: Allow");
        await page.getByRole("button", { name: "Allow", exact: true }).first().click();
        await page.waitForTimeout(1_000);
        await shot("Allow tapped: the camera Allowed while the review is still open");
        await tap(page, "Done");
        await page.waitForTimeout(1_500);
        await shot("Done: back on Privacy");
      },
    },
    {
      id: "failed-as-home",
      title: "Something went wrong while Alpha holds the Home role",
      from: "launch",
      stories: [wrong],
      phone: asLauncher,
      async run(capture) {
        const { page, shot } = capture;
        await breaks(page);
        const change = page.getByRole("button", { name: "Switch Home", exact: true });
        await change.waitFor();
        await capture.onPhone((world) => {
          if (world.settings.opened.length || world.settings.recoveryAttempts.length) throw new Error("Android settings opened without the owner's tap");
          world.settings.refuseRecovery = ["home", "default-apps", "system"];
        });
        await shot("Unable to start as Home, with Reload and Switch Home");
        await change.click();
        await page.getByText("Couldn't open Android's Home settings").waitFor();
        await capture.onPhone((world) => {
          if (world.settings.opened.length || world.settings.recoveryAttempts.join() !== "home,default-apps,system") throw new Error("Incorrect Home recovery fallback");
          world.settings.refuseRecovery = [];
        });
        await shot("Android refused all three destinations");
        await change.click();
        await page.waitForFunction(() => (globalThis as { alphaCapture?: { world: PhoneWorld } }).alphaCapture?.world.settings.opened.join() === "home");
        await page.getByText("Couldn't open Android's Home settings").waitFor({ state: "detached" });
        await capture.onPhone((world) => {
          if (world.settings.recoveryAttempts.join() !== "home,default-apps,system,home") throw new Error("Retry did not stop at the Home chooser");
          world.settings.roles = world.settings.roles.map((role) => role.role === "home" ? { ...role, held: false, holders: [] } : role);
        });
        await change.click();
        await change.waitFor({ state: "detached" });
        await capture.onPhone((world) => {
          if (world.settings.opened.join() !== "home") throw new Error("A stale Home offer opened settings");
        });
        await shot("Android changed the default Home and the stale Switch Home offer is gone");
        await page.unroute("**/assets/*.js");
        await tap(page, "Reload");
        await throughToHome(page, shot);
      },
    },
    {
      id: "access-not-confirmed",
      title: "My own Allow that Android refuses to read back: Couldn't confirm (AlphaDevicePlugin.java requestAccessPermission rejects 'Open and unlock Alpha before asking for access')",
      from: "launch",
      stories: [allow, walk],
      phone: notificationsPromptGranted,
      async run(capture) {
        const { page, shot } = capture;
        await atStep(page, 1);
        await answer(capture, { "AlphaDevice.requestAccessPermission": { reject: "Open and unlock Alpha before asking for access" } });
        await tap(page, "Allow");
        await page.getByText(/^Couldn.t confirm$/).waitFor();
        await shot("my Allow could not be read back: Couldn't confirm");
        await answer(capture, { "AlphaDevice.requestAccessPermission": "usual" });
        const again = page.getByRole("button", { name: /^(Try again|Allow|Check)$/ }).last();
        const offered = (await again.textContent()) ?? "";
        await again.click();
        await page.getByText(/^Couldn.t confirm$/).waitFor({ state: "detached" });
        await page.waitForTimeout(1_000);
        const notice = await page.getByText(/^(Still off|Allow first|Not saved)$/).first().textContent({ timeout: 2_000 }).catch(() => null);
        await shot(`${offered}: read again, ${notice === null ? "no notice" : `${notice} in place of Couldn't confirm`}`);
        await throughToHome(page, shot);
      },
    },
    {
      id: "look-again-signed-out",
      title: "Review access setup when the account cannot be read (settingsAccess.vibe:206-212)",
      stories: [again],
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(90_000);
        await privacy(capture);
        await page.route("**/api/v1/user", () => undefined);
        await tap(page, "Review access setup");
        await page.waitForTimeout(2_000);
        await shot("Review access setup tapped, the cloud not answering yet: Privacy as it was");
        await page.getByText("Alpha could not confirm your sign-in").waitFor({ timeout: 30_000 });
        await shot("ten seconds without the account: Alpha could not confirm your sign-in, Privacy stays");
        await page.getByText("Alpha could not confirm your sign-in").waitFor({ state: "detached", timeout: 30_000 });
        await page.unroute("**/api/v1/user");
        await page.route("**/api/v1/user", (route) => route.abort("internetdisconnected"));
        await tap(page, "Review access setup");
        await page.getByText("Alpha could not confirm your sign-in").waitFor({ timeout: 15_000 });
        await shot("tapped again while offline: said at once, no review");
      },
    },
    {
      id: "look-again-stalls",
      title: "A review whose Android prompt never answers: Check after twenty seconds",
      stories: [again],
      phone: cameraPromptGranted,
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(90_000);
        await askCameraHeld(capture);
        await page.waitForTimeout(1_500);
        await shot("Allow tapped in a review: Android's prompt open, the camera being asked");
        await page.getByRole("button", { name: "Check", exact: true }).waitFor({ timeout: 40_000 });
        await shot("twenty seconds unanswered: Check offered in the review");
        await answer(capture, { "AlphaDevice.requestAccessPermission": "usual" });
        await tap(page, "Check");
        await page.getByRole("button", { name: "Check", exact: true }).waitFor({ state: "detached" });
        await page.waitForTimeout(1_500);
        await shot("Check: the camera read again, allowed");
      },
    },
    {
      id: "look-again-refused",
      title: "A review where Android says no, and one whose save fails",
      stories: [again, allow],
      phone: (world) => {
        world.settings.permissionStates.notifications = "prompt";
        world.settings.permissionReplies.notifications = "granted";
        world.settings.permissionStates.camera = "prompt";
        world.settings.permissionReplies.camera = "denied";
      },
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(90_000);
        await openAccessReview(capture);
        await page.getByRole("button", { name: "Allow", exact: true }).first().click();
        await page.getByText("Still off").waitFor();
        await shot("Android said no to the camera in a review: Still off, Settings offered");
        await tap(page, "Done");
        await page.getByRole("button", { name: "Review access setup" }).waitFor();
        await savesFail(capture, true);
        await tap(page, "Review access setup");
        await page.getByRole("button", { name: "Done" }).waitFor();
        await page.getByRole("button", { name: "Settings" }).first().click();
        await page.getByRole("button", { name: "Allow", exact: true }).first().click();
        await page.getByText("Not saved").waitFor();
        await shot("Allow on notifications while the phone cannot save: Not saved, no prompt");
      },
    },
  ],
};
