import type { Locator, Page } from "playwright";
import type { JournalEntry } from "@elizaos/agent";
import { prepared } from "../../fakes/notes.ts";
import { alsoPending, textReview } from "../../fakes/text-review.ts";
import type { AreaFlows, Capture, Flow, Json } from "../flow.ts";
import { openChat, send } from "./assistant.ts";

/** Wheel the page under the pointer until `target` is fully on screen, as a person scrolls to it. */
async function reveal(page: Page, target: Locator) {
  await target.waitFor();
  await page.mouse.move(195, 500);
  for (let turn = 0; turn < 16; turn += 1) {
    const box = await target.boundingBox();
    if (box !== null && box.y >= 60 && box.y + box.height <= 780) return;
    await page.mouse.wheel(0, box === null || box.y > 400 ? 250 : -250);
    await page.waitForTimeout(150);
  }
}

/** The row of the page showing whose title begins `title`, as a person reads it. */
const row = (page: Page, title: string) => page.locator("section[aria-label='Settings'] [data-settings-page]:not([inert]):not([aria-hidden='true'])").last()
  .getByRole("button", { name: new RegExp(`^${title.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}`) }).first();

/** Open Settings from Home, then each page of `path` from its row. */
async function openSettings(capture: Capture, ...path: string[]) {
  await capture.open("Settings");
  for (const title of path) await tapRow(capture.page, title);
}

/** The switch of the page showing whose row is titled `title`, flipped as a tap on its row does. */
async function flip(page: Page, title: string) {
  const found = page.locator("section[aria-label='Settings'] [data-settings-page]:not([inert]):not([aria-hidden='true'])").last()
    .getByRole("switch", { name: new RegExp(`^${title}`) }).first();
  await reveal(page, found);
  await found.click();
}

/** The Back control of the page showing, as a browser has no Back button of its own. */
const back = (page: Page) => page.getByRole("button", { name: /^Back to / }).last().click();

async function tapRow(page: Page, title: string) {
  const found = row(page, title);
  await reveal(page, found);
  await found.click();
}

/** Scroll the page showing to its end, so the rows below the fold are seen too. */
async function toEnd(page: Page) {
  await page.mouse.move(195, 500);
  for (let turn = 0; turn < 6; turn += 1) await page.mouse.wheel(0, 400);
  await page.waitForTimeout(300);
}

/** Scroll the page showing to its top, where what it has to say of a change is said. */
async function toTop(page: Page) {
  await page.mouse.move(195, 500);
  for (let turn = 0; turn < 6; turn += 1) await page.mouse.wheel(0, -400);
  await page.waitForTimeout(300);
}

/** Opens the page with Alpha's developer tools,as `?tools=1` asks of a development build. */
async function withTools(capture: Capture) {
  await capture.page.goto(`${capture.page.url().split("?")[0] ?? ""}?tools=1`);
  await capture.home();
}

/** Alpha started again, which reopens where it was left, and then the phone's Home button. */
async function reopened(capture: Capture) {
  await capture.page.reload();
  await capture.page.locator("[data-alpha-home-layer]").first().waitFor({ state: "attached" });
  await capture.press("home");
  await capture.home();
}

/** Alpha leaves the front for another app, then comes back, as after the owner changed something in Android's own settings. */
async function away(page: Page) {
  for (const shown of ["hidden", "visible"] as const) {
    await page.evaluate((now) => {
      Object.defineProperty(document, "visibilityState", { configurable: true, get: () => now });
      document.dispatchEvent(new Event("visibilitychange"));
    }, shown);
    await page.waitForTimeout(2_000);
  }
}

/** How the fake phone answers one plugin call from now on: never, once it is told to answer otherwise, with Android's rejection code and the message the plugin gives with it, with an answer of its own, with its usual answer and these fields over it, or as usual again. */
export type Answer = "never" | "held" | "usual" | { readonly reject: string; readonly message?: string } | { readonly resolve: Json } | { readonly over: { readonly [key: string]: Json } };

/** In the page: each plugin call named in `said`, the JSON of `{ "ElizaSystem.openSettingsPage": answer }`, answered as it says, at Capacitor's native boundary where the fake phone stands. */
export function answering(said: string) {
  const answers = JSON.parse(said) as Record<string, Answer>;
  type Native = (name: string, method: string, options?: unknown) => Promise<unknown>;
  const page = globalThis as unknown as { Capacitor?: Record<string, unknown>; alphaCaptureAnswers?: Record<string, Answer>; alphaCaptureHeld?: Array<readonly [call: string, release: () => void]> };
  const waiting = (page.alphaCaptureHeld ??= []);
  if (page.alphaCaptureAnswers === undefined) {
    const held: Record<string, Answer> = {};
    page.alphaCaptureAnswers = held;
    const hook = (cap: Record<string, unknown>) => {
      if (cap.alphaCaptureHooked === true) return;
      let inner = cap.nativePromise as Native | undefined;
      const outer: Native = (name, method, options) => {
        const answer = held[`${name}.${method}`];
        const usual = () => (inner ?? (() => Promise.reject(new Error("unplugged"))))(name, method, options);
        if (answer === undefined || answer === "usual") return usual();
        if (answer === "never") return new Promise(() => undefined);
        if (answer === "held") return new Promise((resolve) => { waiting.push([`${name}.${method}`, () => { resolve(usual()); }]); });
        if ("reject" in answer) return Promise.reject(Object.assign(new Error(answer.message ?? answer.reject), { code: answer.reject }));
        if ("resolve" in answer) return Promise.resolve(structuredClone(answer.resolve));
        return usual().then((said) => ({ ...(said as object), ...answer.over }));
      };
      Object.defineProperty(cap, "nativePromise", { configurable: true, get: () => outer, set: (next: Native) => { inner = next; } });
      cap.alphaCaptureHooked = true;
    };
    if (page.Capacitor === undefined) {
      let cap: Record<string, unknown> | undefined;
      Object.defineProperty(page, "Capacitor", { configurable: true, get: () => cap, set: (next: Record<string, unknown>) => { cap = next; hook(next); } });
    } else hook(page.Capacitor);
  }
  Object.assign(page.alphaCaptureAnswers, answers);
  for (const [call, release] of waiting.splice(0)) {
    if (page.alphaCaptureAnswers[call] === "held") waiting.push([call, release]);
    else release();
  }
}

/** The fake phone answers `answers` so from now on. */
export const answer = ({ page }: Capture, answers: { readonly [call: string]: Answer }) => page.evaluate(answering, JSON.stringify(answers));

/** The phone itself does `method` of `plugin`, as Android stopping the agent's process does. */
const phoneDoes = ({ page }: Capture, plugin: string, method: string) => page.evaluate(([name, call]) => (globalThis as unknown as { Capacitor: { nativePromise: (name?: string, method?: string, options?: object) => Promise<unknown> } }).Capacitor.nativePromise(name, call, {}).catch(() => undefined), [plugin, method] as const);

/** Saves to the page's storage of keys beginning with one of `refused` fail from now on, as on a phone whose storage is full; an empty list lets every save through again. */
export const storageRefuses = (page: Page, refused: readonly string[]) => page.evaluate((prefixes) => {
  const held = globalThis as unknown as { alphaCaptureStorage?: PropertyDescriptor };
  held.alphaCaptureStorage ??= Object.getOwnPropertyDescriptor(Storage.prototype, "setItem");
  const kept = held.alphaCaptureStorage?.value as (this: Storage, key: string, value: string) => void;
  Object.defineProperty(Storage.prototype, "setItem", {
    configurable: true, writable: true,
    value: function setItem(this: Storage, key: string, value: string) {
      if (prefixes.some((prefix) => key.startsWith(prefix))) throw new DOMException("The phone's storage is full", "QuotaExceededError");
      kept.call(this, key, value);
    },
  });
}, refused);

/** The page showing in Settings, as a person sees it. */
const showing = (page: Page) => page.locator("section[aria-label='Settings'] [data-settings-page]:not([inert]):not([aria-hidden='true'])").last();

/** Each flow given time for a loaded machine: it opens at launch, waits up to ninety seconds for each control, then goes Home unless it begins at launch. */
const patient = (flows: readonly Flow[]): readonly Flow[] => flows.map((flow) => ({
  ...flow,
  from: "launch",
  async run(capture: Capture) {
    capture.page.setDefaultTimeout(90_000);
    if (flow.from !== "launch") await capture.home();
    await flow.run(capture);
  },
}));

export const settings: AreaFlows = {
  area: "settings",
  flows: patient([
    {
      id: "pages-phone",
      title: "Find a setting on a phone and come back",
      stories: ['spec/app/settings/index.md, "Story: Find a setting and come back"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await openSettings(capture);
        await shot("Settings, first page");
        await tapRow(page, "General");
        await shot("General");
        await toEnd(page);
        await shot("General, scrolled to its end");
        await tapRow(page, "Phone");
        await shot("Phone, on an Alpha image");
        await press("back");
        await page.waitForTimeout(600);
        await shot("Back: General where it was left, on the Phone row");
        await tapRow(page, "Display");
        await shot("Display");
        await press("back");
        await shot("Back: General again");
        await press("back");
        for (const title of ["Privacy", "Apps", "About"]) {
          await tapRow(page, title);
          await shot(title);
          if (title !== "About") {
            await toEnd(page);
            await shot(`${title}, scrolled to its end`);
          }
          await press("back");
        }
        await tapRow(page, "Apps");
        await tapRow(page, "Inbox");
        await shot("Apps: Inbox");
        await press("back");
        await tapRow(page, "Camera");
        await shot("Apps: Camera");
        await press("back");
        await press("back");
        await press("back");
        await shot("Back from the first page leaves Settings");
      },
    },
    {
      id: "pages-every",
      title: "Every page of Settings on a phone, each from its parent's row, and Back to it",
      stories: ['spec/app/settings/index.md, "Story: Find a setting and come back"'],
      async run(capture) {
        const { page, shot, press } = capture;
        const tree = {
          General: ["Carrier & SIM setup", "Display", "Notifications", "Sound", "Battery", "Network", "Phone"],
          Privacy: ["Permissions"],
          Apps: ["Inbox", "Workflows", "Calendar", "Camera", "Photos", "Maps", "Notes", "Passwords"],
          About: ["Agent activity", "Licenses"],
        };
        await openSettings(capture);
        await page.waitForTimeout(1200);
        await shot("the first page of Settings");
        for (const [parent, pages] of Object.entries(tree)) {
          await tapRow(page, parent);
          await page.waitForTimeout(1200);
          await shot(parent);
          for (const title of pages) {
            await tapRow(page, title);
            await page.waitForTimeout(1200);
            await shot(`${parent}: ${title}`);
            await press("back");
            await row(page, title).waitFor();
            await page.waitForTimeout(400);
          }
          await press("back");
          await row(page, parent).waitFor();
          await page.waitForTimeout(400);
        }
        await tapRow(page, "Privacy");
        await tapRow(page, "Permissions");
        await tapRow(page, "Notifications");
        await page.waitForTimeout(1200);
        await shot("Notifications opened from App permissions");
        await page.getByRole("button", { name: "Back to Privacy" }).click();
        await row(page, "Permissions").waitFor();
        await shot("Back from it: Privacy, its parent");
        await press("home");
        await withTools(capture);
        await openSettings(capture);
        await page.waitForTimeout(1200);
        await shot("the first page of a development build: Developer");
        await tapRow(page, "Developer");
        await page.waitForTimeout(800);
        await shot("Developer");
        await tapRow(page, "Problem log");
        await page.waitForTimeout(1200);
        await shot("Developer: Problem log");
      },
    },
    {
      id: "pages-browser",
      title: "Settings in a browser: what only a phone has is not offered",
      device: "browser",
      stories: [
        'spec/app/settings/index.md, "Story: Find a setting and come back"',
        'spec/app/settings/android.md, "Story: Change what only Android can change"',
        'spec/app/settings/carrier.md, "Story: Read what my carrier needs to activate a SIM"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture);
        await shot("browser Settings, first page");
        await tapRow(page, "General");
        await shot("browser General: no Wi-Fi, no reset");
        await tapRow(page, "Carrier & SIM setup");
        await shot("Carrier & SIM setup: only on an Android phone");
        await back(page);
        await tapRow(page, "Notifications");
        await shot("browser Notifications");
        await back(page);
        await back(page);
        await tapRow(page, "Privacy");
        await shot("browser Privacy");
        await tapRow(page, "Permissions");
        await shot("browser App permissions");
        await tapRow(page, "Notifications");
        await shot("Notifications opened from Privacy");
        await page.getByRole("button", { name: "Back to Privacy" }).click();
        await back(page);
        await tapRow(page, "Apps");
        await shot("browser Apps");
        await tapRow(page, "Passwords");
        await shot("browser Password manager");
        await back(page);
        await back(page);
        await tapRow(page, "General");
        await tapRow(page, "Display");
        await shot("browser Display");
        await back(page);
        await back(page);
        await tapRow(page, "About");
        await page.waitForTimeout(1_500);
        await shot("browser About: the version this build was made as");
        await tapRow(page, "Agent activity");
        await page.waitForTimeout(1_500);
        await shot("browser Agent activity");
        await back(page);
        await tapRow(page, "Licenses");
        await page.waitForTimeout(2_000);
        await shot("browser Licences");
      },
    },
    {
      id: "neighbours",
      title: "Reach what another area owns from Settings",
      stories: ['spec/app/settings/index.md, "Story: Reach what another area owns"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await openSettings(capture);
        await tapRow(page, "Account");
        await page.getByRole("dialog").waitFor();
        await shot("Account opens over Settings");
        await page.getByRole("button", { name: "Close Account" }).click();
        await tapRow(page, "Apps");
        await tapRow(page, "Inbox");
        await tapRow(page, "Google & email");
        await shot("Google & email opens Inbox");
        await press("home");
        await openSettings(capture, "Apps", "Calendar");
        await shot("Apps: Calendar, with its account");
        await press("back");
        await press("back");
        await tapRow(page, "About");
        await tapRow(page, "Agent activity");
        await shot("Agent activity with the conversations");
        await page.getByRole("button", { name: "New conversation" }).click();
        await shot("New conversation opens Ask Alpha");
      },
    },
    {
      id: "phone-facts",
      title: "See what the phone says",
      stories: ['spec/app/settings/facts.md, "Story: See what the phone says"'],
      phone: (world) => {
        world.maps.precision = "approximate";
        world.settings.facts = { ...world.settings.facts, batteryPercent: 47, charging: false, interruptionFilter: "priority" };
      },
      async run(capture) {
        const { page, shot, press } = capture;
        await openSettings(capture, "General");
        await shot("General: Wi-Fi, Bluetooth, mobile data as the phone says");
        await tapRow(page, "Sound");
        await shot("Sound: priority only, volumes as the phone reports them");
        await press("back");
        await tapRow(page, "Battery");
        await shot("Battery: 47%");
        await press("back");
        await press("back");
        await tapRow(page, "Privacy");
        await tapRow(page, "Permissions");
        await shot("App permissions as the phone says: location approximate");
        await press("back");
        await press("back");
        await tapRow(page, "About");
        await shot("About: versions");
      },
    },
    {
      id: "phone-no-answer",
      title: "The phone does not answer within ten seconds",
      stories: [
        'spec/app/settings/timed.md, "Story: Wait for an answer, but not for ever"',
        'spec/app/settings/facts.md, "Story: See what the phone says"',
      ],
      async run(capture) {
        const { page, shot, press, onPhone } = capture;
        await onPhone((world) => { world.settings.gate = new Promise(() => undefined); });
        await openSettings(capture);
        await page.waitForTimeout(1_500);
        await shot("Settings waiting for the phone");
        await page.waitForTimeout(9_500);
        await shot("Settings after the phone did not answer in ten seconds");
        await tapRow(page, "General");
        await shot("General after the phone did not answer");
        await onPhone((world) => { world.settings.gate = Promise.resolve(); });
        await press("home");
        await openSettings(capture, "General");
        await shot("opened again once the phone answers");
      },
    },
    {
      id: "home-role",
      title: "Make Alpha the Home app",
      stories: ['spec/app/settings/facts.md, "Story: Make Alpha the Home app"'],
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "General");
        await reveal(page, row(page, "Default apps"));
        await shot("General: the Home and Assistant roles");
        const setAsHome = row(page, "Set as Home");
        if (await setAsHome.waitFor({ timeout: 10_000 }).then(() => true, () => false)) {
          await setAsHome.click();
          await setAsHome.waitFor({ state: "detached" });
          await shot("Alpha is the Home app");
        }
      },
    },
    {
      id: "android-pages",
      title: "Change what only Android can change",
      stories: ['spec/app/settings/android.md, "Story: Change what only Android can change"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await openSettings(capture);
        await shot("Android settings on the first page");
        await tapRow(page, "General");
        await tapRow(page, "Wi-Fi");
        await shot("Wi-Fi handed to Android");
        await tapRow(page, "Mobile data");
        await shot("Mobile data: Android opened a nearby page");
        await tapRow(page, "Notifications");
        await shot("Notifications page");
        await toEnd(page);
        await shot("Notifications, its channels");
        await press("back");
        await press("back");
        await tapRow(page, "Privacy");
        await tapRow(page, "Permissions");
        await tapRow(page, "Camera");
        await shot("Camera permission handed to Android");
      },
    },
    {
      id: "network",
      title: "Join a nearby network",
      stories: [
        'spec/app/settings/network.md, "Story: Join a nearby network"',
        'spec/app/settings/network.md, "Story: See whether I am online"',
      ],
      async run(capture) {
        const { page, shot, press, onPhone } = capture;
        await openSettings(capture, "General", "Network");
        await page.getByRole("button", { name: /^home/ }).waitFor();
        await shot("Network: online, one network found");
        await page.getByRole("button", { name: /^home/ }).click();
        await shot("home chosen, asking for its password");
        await page.getByLabel("Password for home").fill("short");
        await shot("a password too short: Join held back");
        await page.getByLabel("Password for home").fill("correct horse");
        await page.getByRole("button", { name: "Join home" }).click();
        await shot("joined home");
        await press("back");
        await onPhone((world) => { world.settings.scanRefusal = "LOCATION_DISABLED"; });
        await tapRow(page, "Network");
        await page.getByText("Turn on Location to scan").waitFor();
        await shot("Location off: cannot scan");
        await onPhone((world) => { world.settings.scanRefusal = undefined; });
        await page.getByRole("button", { name: "Scan again" }).click();
        await page.getByRole("button", { name: /^home/ }).waitFor();
        await shot("scanned again");
      },
    },
    {
      id: "network-offline",
      title: "See whether I am online: offline and behind a portal",
      stories: ['spec/app/settings/network.md, "Story: See whether I am online"'],
      phone: (world) => {
        world.settings.connectivity = { online: false, validated: false, captivePortal: false, ssid: null };
        world.settings.networks = [];
      },
      async run(capture) {
        const { page, shot, press, onPhone } = capture;
        await openSettings(capture, "General", "Network");
        await page.waitForTimeout(1500);
        await shot("offline, no networks found");
        await press("back");
        await onPhone((world) => {
          world.settings.connectivity = { online: true, validated: false, captivePortal: true, ssid: "Cafe" };
          world.settings.networks = [{ ssid: "Cafe", bssid: "00:11:22:33:44:66", rssi: -70, frequency: 5180, capabilities: "[ESS]", secured: false, security: "open" }];
        });
        await tapRow(page, "Network");
        await page.waitForTimeout(1500);
        await shot("behind a captive portal");
      },
    },
    {
      id: "carrier",
      title: "Read what my carrier needs to activate a SIM",
      stories: ['spec/app/settings/carrier.md, "Story: Read what my carrier needs to activate a SIM"'],
      phone: (world) => { world.settings.carrier.eid = { status: "not-read" }; },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openSettings(capture, "General", "Carrier & SIM setup");
        await shot("Carrier & SIM setup, nothing read yet");
        await page.getByRole("button", { name: "Show identifiers" }).click();
        await page.getByRole("button", { name: /^IMEI 1/ }).waitFor();
        await shot("identifiers read: IMEI, SIM states, ICCID denied");
        await page.getByRole("button", { name: /^Read EID/ }).click();
        await shot("EID not read yet");
        await onPhone((world) => { world.settings.carrier.eid = { status: "available", value: "89049032000000000000000000000001" }; });
        await page.getByRole("button", { name: /^Read EID/ }).click();
        await reveal(page, page.getByText("89049032000000000000000000000001"));
        await shot("EID read: its value");
        await page.getByRole("button", { name: /^IMEI 1/ }).click();
        await shot("IMEI 1 copied");
        await toEnd(page);
        await shot("Carrier & SIM setup, the guidance below");
      },
    },
    {
      id: "licences",
      title: "Read the licences",
      stories: ['spec/app/settings/licences.md, "Story: Read the licences"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await openSettings(capture, "About", "Licenses");
        await page.getByLabel("Search components").waitFor();
        await shot("Licenses");
        await page.getByLabel("Search components").fill("mpl");
        await shot("searched for mpl");
        await page.getByLabel("Search components").fill("no component is called this");
        await shot("a search that finds nothing");
        await page.getByLabel("Search components").fill("react");
        const first = page.locator("[data-settings-page='Licenses'] button").filter({ hasText: /react/i }).first();
        await first.click();
        await shot("one licence");
        await press("back");
        await shot("Back: the same search");
      },
    },
    {
      id: "problem-log",
      title: "Read the problem log",
      stories: ['spec/app/settings/developer.md, "Story: Read the problem log"'],
      phone: (world) => {
        world.settings.crashes = [
          { at: Date.now() - 7_200_000, source: "uncaught", errorClass: "java.lang.IllegalStateException" },
          { at: Date.now() - 60_000, source: "renderer", kind: "render", errorClass: "TypeError" },
        ];
      },
      async run(capture) {
        const { page, shot } = capture;
        await withTools(capture);
        await openSettings(capture);
        await shot("development build: Developer and Refresh offered");
        await tapRow(page, "Developer");
        await shot("Developer");
        await tapRow(page, "Problem log");
        await shot("Problem log");
        await page.getByRole("button", { name: "Export" }).click();
        await shot("after Export");
        const clear = page.getByRole("button", { name: "Clear problem log" });
        if (await clear.isVisible()) {
          await clear.click();
          await shot("Clear asks first");
          await page.getByRole("button", { name: "Clear log" }).click();
          await clear.waitFor({ state: "detached" });
          await shot("the log is empty");
        }
      },
    },
    {
      id: "passwords",
      title: "Manage my saved passwords",
      stories: [
        'spec/app/settings/facts.md, "Story: Manage my saved passwords"',
        'spec/app/settings/android.md, "Story: Change what only Android can change"',
      ],
      phone: (world) => {
        world.settings.passwords.push(
          { id: "entry-47", revision: 4, label: "Example account", username: "owner", bindings: [{ kind: "web", facet: "https://example.test", display: "example.test" }], updatedAt: 1000 },
          { id: "entry-48", revision: 1, label: "A very long account name that will not fit on one line of the phone", username: "someone.with.a.long.address@example-company.test", bindings: [{ kind: "web", facet: "https://accounts.example-company.test", display: "accounts.example-company.test" }], updatedAt: 2000 },
        );
      },
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "Apps", "Passwords");
        await shot("Password manager, locked");
        await toEnd(page);
        await shot("Autofill and Proton Pass below");
        await tapRow(page, "Unlock");
        await page.getByText("Example account").first().waitFor();
        await shot("unlocked: saved passwords");
        await page.getByLabel("Search passwords").fill("example.test");
        await shot("searched example.test");
        await page.getByLabel("Search passwords").fill("nothing matches this");
        await shot("a search that finds nothing");
        await page.getByLabel("Search passwords").fill("");
        await page.getByRole("button", { name: "Options for Example account" }).click();
        await shot("a password's options");
        await page.getByRole("menuitem", { name: "Copy password" }).click();
        await shot("password copied");
        await page.getByRole("button", { name: "Options for Example account" }).click();
        await page.getByRole("menuitem", { name: "Delete password" }).click();
        await shot("delete asks first");
        await page.getByRole("button", { name: "Delete", exact: true }).click();
        await shot("password deleted");
        await page.getByRole("button", { name: "Add password" }).click();
        await shot("after Add password");
        await page.getByRole("button", { name: /^Proton Pass/ }).click();
        await shot("Proton Pass, not installed");
      },
    },
    {
      id: "agent-recovery",
      title: "Help the agent recover: archive what it kept and restart",
      stories: [
        'spec/app/settings/activity.md, "Story: Help the agent recover"',
        'spec/app/account/index.md, "Story: Restart after a failure that kept records"',
        'spec/app/account/records.md, "Story: Restart after a failure that kept records"',
        'spec/app/account/index.md, "Story: Have the agent running"',
      ],
      phone: (world) => { world.settings.recovery = { retained: 3, archived: 3, starts: 0, tokens: [] }; },
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "About", "Agent activity");
        await shot("Agent activity: the agent needs a restart");
        await page.getByRole("button", { name: "Restart Alpha" }).click();
        await page.getByRole("alertdialog").waitFor();
        await shot("Restart Alpha? archive 3 records");
        await page.getByRole("button", { name: "Cancel" }).click();
        await shot("cancelled: nothing archived");
        await page.getByRole("button", { name: "Restart Alpha" }).click();
        await page.getByRole("button", { name: "Archive and restart" }).click();
        await page.getByRole("alertdialog").waitFor({ state: "detached" });
        await shot("archived and restarted");
        await page.waitForTimeout(2000);
        await shot("the agent is running again");
      },
    },
    ...([["agent-recovery-partial", "answered unavailable", { resolve: { kind: "unavailable" } }, 2_000, "the phone answered the archive unavailable: restart the phone first"],
      ["agent-recovery-late", "not answered within thirty seconds", "never", 32_000, "the archive not answered in thirty seconds: restart the phone first"]] as const).map(([id, how, said, wait, label]): Flow => ({
      id,
      title: `An archive the phone could not confirm: ${how} (AgentPlugin.java archiveRecovery, recovery.vibe archive)`,
      stories: [
        'spec/app/settings/activity.md, "Story: Help the agent recover"',
        'spec/app/account/records.md, "Story: Restart after a failure that kept records"',
      ],
      phone: (world) => { world.settings.recovery = { retained: 3, archived: 3, starts: 0, tokens: [] }; },
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "About", "Agent activity");
        await answer(capture, { "ElizaAgent.archiveRecovery": said });
        await page.getByRole("button", { name: "Restart Alpha" }).click();
        await page.getByRole("button", { name: "Archive and restart" }).click();
        await page.waitForTimeout(wait);
        await shot(label);
      },
    })),
    {
      id: "agent-review-reopened",
      title: "Reopen Alpha during a review of kept records",
      stories: [
        'spec/app/account/records.md, "Story: Reopen Alpha during a review"',
        'spec/app/account/index.md, "Story: Reopen Alpha"',
      ],
      phone: (world) => { world.settings.recovery = { retained: 1, archived: 1, starts: 0, tokens: [] }; },
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "About", "Agent activity");
        await page.getByRole("button", { name: "Restart Alpha" }).click();
        await page.getByRole("alertdialog").waitFor();
        await shot("reviewing 1 record");
        await reopened(capture);
        await shot("Alpha reopened on Home");
        await openSettings(capture, "About", "Agent activity");
        await shot("Agent activity after reopening: the review is not open");
      },
    },
    {
      id: "agent-actions",
      title: "Answer for what the agent did on the phone",
      stories: ['spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone"'],
      world: (world) => {
        world.telephony.textReview = textReview(world.notes.owner, "draft-for-maya", { type: "sms_compose", query: "Maya", body: "Meet at the front door" });
      },
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "About", "Agent activity");
        await page.getByRole("button", { name: "Decline" }).waitFor();
        await reveal(page, page.getByRole("button", { name: "Decline" }));
        await shot("a phone action the agent proposed");
        await page.getByRole("button", { name: "Decline" }).click();
        await page.getByRole("button", { name: "Decline" }).waitFor({ state: "detached" });
        await shot("declined");
      },
    },
    {
      id: "appearance",
      title: "Choose how Alpha looks, at my size",
      stories: [
        'spec/app/settings/preferences.md, "Story: Choose how Alpha looks"',
        'spec/app/settings/preferences.md, "Story: Make the text larger or smaller"',
      ],
      async run(capture) {
        const { page, shot, press } = capture;
        await openSettings(capture, "General", "Display");
        await shot("Display");
        await page.getByRole("radio", { name: "Dark" }).click();
        await shot("Dark");
        await press("back");
        await shot("General in Dark");
        await tapRow(page, "Display");
        await page.getByRole("radio", { name: "System" }).click();
        await shot("System");
        await page.getByRole("radio", { name: "Light" }).click();
        await flip(page, "Legible text");
        await shot("Legible text on");
        for (const percent of [75, 115, 130, 150]) {
          await page.getByRole("button", { name: `${String(percent)} percent` }).click();
          await shot(`text at ${String(percent)} percent`);
        }
        await press("back");
        await shot("General at 150 percent");
        await press("home");
        await shot("Home at 150 percent");
      },
    },
    {
      id: "preferences-restart",
      title: "Keep my preferences through a restart",
      stories: [
        'spec/app/settings/preferences.md, "Story: Keep my preferences through a restart"',
        'spec/app/account/access.md, "Story: Keep the switches to their sign-in, across a restart and an erase"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "General", "Display");
        await page.getByRole("radio", { name: "Dark" }).click();
        await page.getByRole("button", { name: "130 percent" }).click();
        await shot("Dark at 130 percent before the restart");
        await page.getByRole("button", { name: "Back to General" }).click();
        await page.getByRole("button", { name: "Back to Settings" }).click();
        await tapRow(page, "Privacy");
        await flip(page, "Gmail changes");
        await shot("Gmail changes switched off before the restart");
        await reopened(capture);
        await shot("after the restart: Home, still Dark");
        await openSettings(capture, "Privacy");
        await reveal(page, page.getByRole("switch", { name: /^Gmail changes/ }));
        await shot("Privacy after the restart");
      },
    },
    {
      id: "ask-first",
      title: "Decide whether Alpha asks before it acts",
      stories: [
        'spec/app/settings/preferences.md, "Story: Decide whether Alpha asks before it acts"',
        'spec/app/account/access.md, "Story: Decide what the agent may change in Google"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openSettings(capture, "Privacy");
        await shot("Privacy");
        await toEnd(page);
        await shot("Privacy, what Alpha may share");
        await flip(page, "Ask before Alpha acts");
        await shot("Ask before Alpha acts on");
        await flip(page, "Browser page for Alpha");
        await flip(page, "Gmail changes");
        await shot("Browser page and Gmail changes off");
        await onPhone((world) => { world.settings.refusesConsent = true; });
        await flip(page, "Calendar changes");
        await page.waitForTimeout(1500);
        await shot("Calendar changes refused by the phone: not saved");
        await onPhone((world) => { world.settings.refusesConsent = false; world.settings.consentGate = new Promise(() => undefined); });
        await flip(page, "Gmail changes");
        await page.waitForTimeout(1_500);
        await shot("Gmail changes being saved");
        await page.waitForTimeout(10_500);
        await shot("the save not answered in ten seconds: read again");
      },
    },
    {
      id: "ask-first-unread",
      title: "Device preferences the phone could not read",
      stories: ['spec/app/settings/preferences.md, "Story: Decide whether Alpha asks before it acts"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.addInitScript(() => { if (sessionStorage.getItem("alpha-capture-broken") === null) { sessionStorage.setItem("alpha-capture-broken", "1"); localStorage.setItem("alpha.preferences", "{ not json"); } });
        await reopened(capture);
        await openSettings(capture, "Apps", "Inbox");
        await page.waitForTimeout(1_000);
        await shot("Apps: Inbox while the device preferences cannot be read: Load images off and held");
        await toEnd(page);
        await shot("Apps: Inbox, scrolled to its end");
        await capture.press("home");
        await openSettings(capture, "Privacy");
        await shot("the device preferences could not be read");
        await tapRow(page, "Recover device settings");
        await shot("Recover device settings? asks first");
        await storageRefuses(page, ["alpha.preferences"]);
        await page.getByRole("button", { name: "Recover", exact: true }).click();
        await page.waitForTimeout(1500);
        await shot("the recovery failed: still unread");
        await storageRefuses(page, []);
        await tapRow(page, "Recover device settings");
        await page.getByRole("button", { name: "Recover", exact: true }).click();
        await page.waitForTimeout(1500);
        await shot("recovered to a new phone's defaults");
      },
    },
    {
      id: "erase",
      title: "Erase all data",
      stories: [
        'spec/app/settings/reset.md, "Story: Erase all data"',
        'spec/app/account/session.md, "Story: Erase Alpha"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openSettings(capture, "General");
        const erase = row(page, "Erase all data");
        await reveal(page, erase);
        await shot("Erase all data offered");
        await erase.click();
        await page.waitForTimeout(1500);
        await shot("Android's review was cancelled: nothing erased");
        await onPhone((world) => { world.settings.reset = { status: "unavailable", message: "Reset is unavailable." }; });
        await erase.click();
        await page.waitForTimeout(1500);
        await reveal(page, page.getByText("Reset is not available right now. Nothing was erased"));
        await shot("erasing is unavailable on this phone: the notice");
        await onPhone((world) => { world.settings.reset = { status: "cancelled", message: "Nothing was reset." }; });
        await answer(capture, { "ElizaReset.review": "never" });
        await reveal(page, erase);
        await erase.click();
        await page.waitForTimeout(2_000);
        await shot("Android's review open: waiting for it");
        await page.waitForTimeout(61_000);
        await shot("the review given up after a minute");
      },
    },
    {
      id: "opened-directly",
      title: "A section opened directly, and Back to its parent",
      device: "browser",
      stories: ['spec/app/settings/index.md, "Story: Find a setting and come back"'],
      world(world) {
        world.signedIn = false;
        world.inbox.google = undefined;
      },
      async run(capture) {
        const { page, shot } = capture;
        await capture.open("Calendar");
        await page.getByRole("button", { name: "Open Calendar settings" }).first().waitFor();
        await page.waitForTimeout(1_500);
        await shot("Calendar not connected, with the Settings that opens its section");
        await page.getByRole("button", { name: "Open Calendar settings" }).first().click();
        await page.getByRole("button", { name: "Back to Apps" }).last().waitFor();
        await page.waitForTimeout(1_500);
        await shot("Calendar's settings opened directly from Calendar, at its top");
        await back(page);
        await shot("Back: Apps, its parent");
        await back(page);
        await shot("Back again: the first page of Settings");
      },
    },
    {
      id: "passwords-from-browser",
      title: "Password manager from the Browser's menu",
      device: "browser",
      stories: ['spec/app/settings/index.md, "Story: Find a setting and come back"'],
      async run(capture) {
        const { page, shot } = capture;
        await capture.open("Browser");
        await page.getByRole("button", { name: "Menu", exact: true }).first().click();
        await shot("the Browser menu: Passwords");
        await page.getByRole("button", { name: "Password manager" }).first().click();
        await page.getByRole("button", { name: "Back to Settings" }).last().waitFor();
        await shot("Password manager over Settings, opened from the Browser");
        await back(page);
        await shot("Back: the first page of Settings");
      },
    },
    {
      id: "neighbours-more",
      title: "Notification collection, the listener and Calendar backups",
      stories: ['spec/app/settings/index.md, "Story: Reach what another area owns"'],
      phone: (world) => {
        world.settings.listener = {
          status: { available: true, state: "LISTENING", label: "Listening", consented: true, listening: true, microphoneOpen: true },
          pauseReply: new Promise(() => undefined),
          openSettings: true,
        };
      },
      async run(capture) {
        const { page, shot, press } = capture;
        await withTools(capture);
        await openSettings(capture, "General", "Notifications");
        await reveal(page, page.getByText("Other apps", { exact: true }));
        await shot("Notifications: the notices area's collection of other apps, with its history");
        await press("home");
        await openSettings(capture, "Privacy");
        await reveal(page, row(page, "Listening settings"));
        await shot("Privacy on an Alpha image: the listener");
        await tapRow(page, "Listening settings");
        await page.waitForTimeout(1_000);
        await shot("Listening settings opened in the phone's own screen: Privacy as it was");
        await press("home");
        await openSettings(capture, "Developer");
        await reveal(page, row(page, "Calendar backups"));
        await shot("Developer: Calendar backups");
        await tapRow(page, "Calendar backups");
        await page.waitForTimeout(1_000);
        await shot("Calendar backups opened Calendar's day, with nothing of its backups");
      },
    },
    {
      id: "listener-unconfirmed",
      title: "The listener's own screen not opening, and a stop it did not confirm",
      stories: ['spec/app/settings/index.md, "Story: Reach what another area owns"'],
      phone: (world) => {
        world.settings.listener = {
          status: { available: true, state: "LISTENING", label: "Listening", consented: true, listening: true, microphoneOpen: true },
          pauseReply: new Promise(() => undefined),
          turnOffReply: Promise.resolve({ available: false }),
          openSettings: false,
        };
      },
      async run(capture) {
        const { page, shot, press } = capture;
        await answer(capture, { "ElizaSense.openSettings": "held" });
        await openSettings(capture, "Privacy");
        await tapRow(page, "Listening settings");
        await page.waitForTimeout(1_000);
        await shot("Listening settings: the phone asked to open its screen");
        await answer(capture, { "ElizaSense.openSettings": "usual" });
        await page.getByText("Listening settings are unavailable").waitFor();
        await reveal(page, page.getByText("Listening settings are unavailable"));
        await shot("the phone could not open it: Listening settings are unavailable");
        await flip(page, "Listening");
        await row(page, "Microphone may be on").waitFor();
        await reveal(page, row(page, "Microphone may be on"));
        await shot("a stop the listener did not confirm: Microphone may be on, on Privacy");
        await press("back");
        await row(page, "Microphone may be on").waitFor();
        await shot("Settings' first page: Microphone may be on");
        await tapRow(page, "Microphone may be on");
        await page.waitForTimeout(1_500);
        await shot("Microphone may be on tapped: Android's settings opened, the row still there");
      },
    },
    {
      id: "agent-asked-for-a-look",
      title: "Ask Alpha asked to turn on dark mode",
      stories: [
        'spec/app/settings/preferences.md, "Story: Choose how Alpha looks"',
        'spec/app/settings/index.md, "Story: Find a setting and come back"',
      ],
      async run(capture) {
        const { page, shot, press, world } = capture;
        world.ask.nextReplyChunks = ["The look is yours to choose. Here is Settings."];
        world.ask.nextActions = (metadata) => {
          const clientId = typeof metadata === "object" && metadata !== null && "viewClientId" in metadata && typeof metadata.viewClientId === "string" ? metadata.viewClientId : "";
          return [prepared(clientId, "settings", false)];
        };
        await openChat(page);
        await send(page, "Turn on dark mode");
        await page.getByText("The look is yours to choose.").filter({ visible: true }).first().waitFor();
        await row(page, "General").waitFor();
        await page.waitForTimeout(1_500);
        await shot("asked for dark mode, Ask Alpha opened Settings under its sheet, still Light");
        await press("back");
        await page.waitForTimeout(1_000);
        await shot("Ask Alpha lowered: Settings' first page, not Display, and nothing changed");
      },
    },
    {
      id: "text-size-unavailable",
      title: "A text size the phone does not know",
      stories: ['spec/app/settings/preferences.md, "Story: Make the text larger or smaller"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.addInitScript(() => { if (sessionStorage.getItem("alpha-capture-size") === null) { sessionStorage.setItem("alpha-capture-size", "1"); localStorage.setItem("alpha.textScale", "90"); } });
        await reopened(capture);
        await openSettings(capture, "General", "Display");
        await page.waitForTimeout(1_500);
        await shot("a size that is none of the five: the text size unavailable, none marked and no word of it");
        await page.getByRole("button", { name: "115 percent" }).click();
        await page.waitForTimeout(1_500);
        await shot("115 percent chosen: applied and marked");
      },
    },
    {
      id: "ask-first-recovery",
      title: "A save, a read and a recovery the phone never answers",
      stories: ['spec/app/settings/preferences.md, "Story: Decide whether Alpha asks before it acts"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openSettings(capture, "Privacy");
        await onPhone((world) => { world.settings.consentGate = new Promise((resolve) => { (globalThis as unknown as { alphaCaptureConsent: () => void }).alphaCaptureConsent = () => { resolve(undefined); }; }); });
        await flip(page, "Gmail changes");
        await page.waitForTimeout(12_000);
        await toTop(page);
        await shot("the save not answered in ten seconds: the device preferences read again, no word that it was not saved");
        await row(page, "Recover device settings").waitFor();
        await reveal(page, row(page, "Recover device settings"));
        await shot("the read not answered either: unread, Recover device settings offered");
        await tapRow(page, "Recover device settings");
        await page.getByRole("button", { name: "Recover", exact: true }).click();
        await page.waitForTimeout(1_500);
        await shot("a recovery under way: nothing else offered");
        await page.waitForTimeout(11_000);
        await toTop(page);
        await shot("the recovery not answered in ten seconds: given up and read again, no word that it did not recover");
        await page.evaluate(() => { (globalThis as unknown as { alphaCaptureConsent: () => void }).alphaCaptureConsent(); });
        await page.waitForTimeout(2_000);
        await shot("the phone answers at last: the device preferences read");
      },
    },
    {
      id: "problem-log-full",
      title: "A problem log with problems and saved data to recover: cleared, exported, unavailable, recovered",
      stories: ['spec/app/settings/developer.md, "Story: Read the problem log"'],
      phone: (world) => {
        world.settings.crashes = [
          { at: Date.now() - 7_200_000, source: "uncaught", errorClass: "java.lang.IllegalStateException" },
          { at: Date.now() - 3_600_000, source: "uncaught", errorClass: "TypeError" },
          { at: Date.now() - 60_000, source: "renderer", kind: "render", errorClass: "TypeError" },
        ];
      },
      async run(capture) {
        const { page, shot, press } = capture;
        await page.addInitScript(() => { if (sessionStorage.getItem("alpha-capture-broken") === null) { sessionStorage.setItem("alpha-capture-broken", "1"); localStorage.setItem("alpha.preferences", "{ not json"); } });
        await withTools(capture);
        await openSettings(capture, "Developer", "Problem log");
        const clear = page.getByRole("button", { name: "Clear problem log" });
        await clear.waitFor();
        await shot("three problems counted, none named, and saved data that needs recovery");
        await page.evaluate(() => {
          Object.defineProperty(navigator, "canShare", { configurable: true, value: () => true });
          Object.defineProperty(navigator, "share", { configurable: true, value: () => new Promise(() => undefined) });
        });
        await clear.click();
        await page.getByRole("button", { name: "Cancel" }).last().click();
        await page.waitForTimeout(800);
        await shot("backing out of Clear: nothing cleared");
        await answer(capture, { "ElizaSystem.clearCrashLog": "never" });
        await page.getByRole("button", { name: "Export" }).click();
        await clear.click();
        await page.getByRole("button", { name: "Clear log" }).click();
        await page.waitForTimeout(800);
        await shot("an export under way while the log is cleared");
        await clear.waitFor();
        await page.waitForTimeout(3_000);
        await shot("ten seconds without an answer: the clearing and the export given up, no word of either");
        await answer(capture, { "ElizaSystem.clearCrashLog": { reject: "failed" } });
        await clear.click();
        await page.getByRole("button", { name: "Clear log" }).click();
        await page.waitForTimeout(2_000);
        await shot("the phone could not clear it: read again, still three problems");
        await page.evaluate(() => { Object.defineProperty(navigator, "share", { configurable: true, value: () => Promise.reject(new Error("no app took it")) }); });
        await page.getByRole("button", { name: "Export" }).click();
        await page.waitForTimeout(1_500);
        await shot("an export that failed: no word of it");
        await page.evaluate(() => { Object.defineProperty(navigator, "share", { configurable: true, value: () => Promise.resolve() }); });
        await page.getByRole("button", { name: "Export" }).click();
        await page.waitForTimeout(1_500);
        await shot("an export Android's share sheet took: no word that it was shared");
        await answer(capture, { "ElizaSystem.clearCrashLog": "usual", "ElizaSystem.crashLog": { reject: "failed" } });
        await clear.click();
        await page.getByRole("button", { name: "Clear log" }).click();
        await page.getByRole("button", { name: /^Problem log unavailable/ }).waitFor();
        await shot("the read after the clearing failed: unavailable, after three problems were shown");
        await answer(capture, { "ElizaSystem.crashLog": "usual" });
        await page.getByRole("button", { name: /^Problem log unavailable/ }).click();
        await row(page, "Recover device settings").waitFor();
        await shot("Retry: no problems, the saved data still to recover");
        await tapRow(page, "Recover device settings");
        await page.waitForTimeout(1_500);
        await shot("Recover device settings tapped: handed over, nothing changes here");
        await press("back");
        await press("back");
        await tapRow(page, "Privacy");
        await page.waitForTimeout(1_000);
        await shot("Privacy: the device preferences recovered, no longer unread");
        await press("back");
        await tapRow(page, "Developer");
        await tapRow(page, "Problem log");
        await page.waitForTimeout(3_000);
        await shot("the log opened again: not read again, the recovered store still listed");
        await page.reload();
        await tapRow(page, "Developer");
        await tapRow(page, "Problem log");
        await clear.waitFor();
        await shot("after a restart the log is read: nothing left to recover");
      },
    },
    {
      id: "problem-log-waiting",
      title: "A problem log the phone never answers with",
      stories: ['spec/app/settings/developer.md, "Story: Read the problem log"'],
      async run(capture) {
        const { page, shot } = capture;
        await withTools(capture);
        await answer(capture, { "ElizaSystem.crashLog": "never" });
        await openSettings(capture, "Developer", "Problem log");
        await page.waitForTimeout(1_500);
        await shot("the log waiting for the phone");
        await page.getByRole("button", { name: /^Problem log unavailable/ }).waitFor();
        await shot("ten seconds without an answer: unavailable, Retry");
      },
    },
    {
      id: "agent-actions-unsettled",
      title: "Three actions the agent could not confirm, and what I say of them",
      stories: ['spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone"'],
      world: (world) => {
        const review = textReview(world.notes.owner, "whiteboard", { type: "camera_capture_photo", lens: "back" });
        alsoPending(review, "receipt", { type: "camera_capture_photo", lens: "front" });
        alsoPending(review, "label", { type: "camera_capture_photo" });
        for (const one of [review.proposal, ...review.others]) one.state = "reconciliation_required";
        world.telephony.textReview = review;
      },
      phone: (world) => {
        const journal = new Map<string, JournalEntry>();
        const left = [
          ["whiteboard", "b".repeat(64), { type: "camera_capture_photo", lens: "back" }, { tag: "Unknown" }],
          ["receipt", "1".padStart(64, "c"), { type: "camera_capture_photo", lens: "front" }, { tag: "Applied" }],
          ["label", "2".padStart(64, "c"), { type: "camera_capture_photo" }, { tag: "NoEffect", proof: "RefusedOnReadback" }],
        ] as const;
        for (const [id, digest, operation, result] of left) {
          journal.set(id, {
            proposalId: id, revision: 4, ownerId: world.notes.owner, agentId: world.notes.owner, origin: "https://device.alpha.invalid", installationId: world.notes.owner,
            enrollmentId: "this-phones-enrollment", digest, operationId: id, operation: JSON.stringify(operation),
            attempt: { phase: { tag: "Settled", result }, operationId: id, attemptId: 1, authority: "Approval", retired: false, calls: 1, uploads: 1 },
            evidence: {}, acknowledged: true, agentAttemptId: "device-attempt-1",
          });
        }
        (world.telephony as { enrollment?: { journal: Map<string, JournalEntry> } }).enrollment = { journal };
      },
      async run(capture) {
        const { page, shot, world } = capture;
        const review = world.telephony.textReview;
        if (review === undefined) throw new Error("no proposal in this world");
        await openSettings(capture, "About", "Agent activity");
        const happened = page.getByRole("button", { name: "Happened" });
        await happened.last().waitFor();
        await shot("three actions waiting to be settled: Happened or Didn't");
        await page.route("**/agent/api/client-devices/**/reconciliation", (route) => {
          const one = [review.proposal, ...review.others].find(({ id }) => route.request().url().includes(`/proposals/${id}/`));
          if (one === undefined) return route.continue();
          one.state = "done";
          return route.fulfill({ json: { digest: one.digest, proposal: { ...one, execution: { attemptId: "device-attempt-1" } } } });
        });
        await happened.first().click();
        await page.waitForTimeout(3_000);
        await shot("Happened, of one the phone itself cannot tell: the word is refused, nothing settled");
        await happened.nth(1).click();
        await page.waitForTimeout(3_000);
        await shot("Happened, of the second: recorded, the journal read again");
        await page.getByRole("button", { name: "Didn’t" }).last().click();
        await page.waitForTimeout(3_000);
        await shot("Didn't, of the third: recorded");
        await page.route("**/agent/api/client-devices/**/proposals*", () => undefined);
        await page.getByRole("button", { name: "Refresh phone actions" }).click();
        await page.waitForTimeout(1_000);
        await shot("the journal being read again: the last read still shown");
        await page.getByText(/^The actions could not be read/).waitFor();
        await shot("ten seconds without an answer: the last read kept, said so");
      },
    },
    {
      id: "facts-waiting",
      title: "Facts the phone has not said yet, and a read given up over an older answer",
      stories: [
        'spec/app/settings/facts.md, "Story: See what the phone says"',
        'spec/app/settings/timed.md, "Story: Wait for an answer, but not for ever"',
      ],
      async run(capture) {
        const { page, shot, press, onPhone } = capture;
        await withTools(capture);
        await onPhone((world) => { world.settings.gate = new Promise(() => undefined); });
        await openSettings(capture, "General");
        await page.waitForTimeout(800);
        await shot("General: Wi-Fi, Bluetooth and mobile data waiting for the phone");
        await onPhone((world) => { world.settings.gate = Promise.resolve(); });
        await press("back");
        await press("home");
        await openSettings(capture, "General");
        await page.waitForTimeout(1_500);
        await shot("the phone answered: the facts as it says");
        await onPhone((world) => {
          world.settings.gate = new Promise(() => undefined);
          world.settings.facts = { ...world.settings.facts, wifiEnabled: false, batteryPercent: 12 };
        });
        await page.getByRole("button", { name: "Refresh", exact: true }).last().click();
        await page.waitForTimeout(1_500);
        await shot("Refresh asked: the older answer stays while the phone is asked again");
        await page.waitForTimeout(10_000);
        await shot("the read given up after ten seconds: every row unavailable, the phone did not answer");
      },
    },
    {
      id: "home-role-waits",
      title: "Set as Home while Android's dialog is open, and given up",
      stories: ['spec/app/settings/facts.md, "Story: Make Alpha the Home app"'],
      async run(capture) {
        const { page, shot } = capture;
        await answer(capture, { "ElizaSystem.requestRole": "never" });
        await openSettings(capture, "General");
        const setAsHome = row(page, "Set as Home");
        await reveal(page, setAsHome);
        await setAsHome.click();
        await page.waitForTimeout(1_500);
        await shot("Set as Home: waiting for Android's dialog");
        await page.waitForTimeout(61_000);
        await reveal(page, row(page, "Set as Home"));
        await shot("a minute without an answer: Set as Home offered again");
      },
    },
    {
      id: "home-role-held",
      title: "Alpha already the Home app",
      stories: ['spec/app/settings/facts.md, "Story: Make Alpha the Home app"'],
      phone: (world) => {
        world.settings.roles = world.settings.roles.map((role) => (role.role === "home" ? { ...role, held: true, holders: ["ai.alphacompute.alphaphone"] } : role));
      },
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "General");
        await reveal(page, row(page, "Default apps"));
        await shot("Alpha holds the Home role: no Set as Home");
      },
    },
    {
      id: "home-role-none",
      title: "A phone with no Home role",
      stories: ['spec/app/settings/facts.md, "Story: Make Alpha the Home app"'],
      phone: (world) => {
        world.settings.roles = world.settings.roles.map((role) => ({ ...role, available: false, holders: [] }));
      },
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "General");
        await reveal(page, row(page, "Default apps"));
        await shot("no Home or Assistant role on this phone: nothing to set");
      },
    },
    {
      id: "passwords-visit",
      title: "Reveal, edit and lock my saved passwords",
      stories: ['spec/app/settings/facts.md, "Story: Manage my saved passwords"'],
      phone: (world) => {
        world.settings.passwords.push({ id: "entry-47", revision: 4, label: "Example account", username: "owner", bindings: [{ kind: "web", facet: "https://example.test", display: "example.test" }], updatedAt: 1000 });
      },
      async run(capture) {
        const { page, shot, press } = capture;
        await openSettings(capture, "Apps", "Passwords");
        await tapRow(page, "Unlock");
        await page.getByText("Example account").first().waitFor();
        await page.getByRole("button", { name: "Options for Example account" }).click();
        await page.getByRole("menuitem", { name: "Reveal password" }).click();
        await page.waitForTimeout(800);
        await shot("Reveal password: Android shows it");
        await page.getByRole("button", { name: /^Example account/ }).first().click();
        await page.waitForTimeout(1_500);
        await shot("the row opened in Android's editor and saved");
        await tapRow(page, "Lock");
        await page.waitForTimeout(1_000);
        await shot("Lock: the list hidden again");
        await tapRow(page, "Unlock");
        await page.getByText(/^(Example|Updated) account$/).first().waitFor();
        await press("back");
        await tapRow(page, "Passwords");
        await page.waitForTimeout(1_000);
        await shot("left and opened again: the list forgotten, locked");
        await tapRow(page, "Unlock");
        await page.getByText(/^(Example|Updated) account$/).first().waitFor();
        await page.waitForTimeout(62_000);
        await shot("the visit's minute over: locked again");
      },
    },
    {
      id: "passwords-vault",
      title: "A password vault that needs a screen lock, is unavailable, or is still checked (PasswordsPlugin.java status: reason no-screen-lock, or reject \"Saved passwords are unavailable\")",
      stories: ['spec/app/settings/facts.md, "Story: Manage my saved passwords"'],
      async run(capture) {
        const { page, shot, press } = capture;
        const visit = async (said: Answer, label: string) => {
          await answer(capture, { "ElizaPasswords.status": said });
          await openSettings(capture, "Apps", "Passwords");
          await page.waitForTimeout(1_500);
          await shot(label);
          await press("home");
        };
        await visit({ resolve: { available: false, reason: "no-screen-lock", locked: true, unlockRemainingMs: 0, unlockSeconds: 60, biometric: false, autofill: { supported: true, selected: "none" } } }, "no screen lock: Needs screen lock");
        await visit({ reject: "unavailable", message: "Saved passwords are unavailable" }, "the vault unavailable: the phone refused the status");
        await visit("never", "the vault not answering: Checking");
      },
    },
    {
      id: "android-refuses",
      title: "Android refuses a page, or never opens it",
      stories: ['spec/app/settings/android.md, "Story: Change what only Android can change"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await answer(capture, { "ElizaSystem.openSettingsPage": { reject: "unavailable" } });
        await openSettings(capture, "General");
        await tapRow(page, "Bluetooth");
        await page.waitForTimeout(1_500);
        await shot("Bluetooth: Android could not open its page");
        await answer(capture, { "ElizaSystem.openSettingsPage": "never" });
        await tapRow(page, "Airplane mode");
        await page.waitForTimeout(1_500);
        await shot("Airplane mode: Android asked, not answered yet");
        await page.waitForTimeout(10_000);
        await shot("no answer in ten seconds: given up, Try again");
        await answer(capture, { "ElizaSystem.openSettingsPage": "usual" });
        const again = page.getByRole("button", { name: "Try again" }).last();
        if (await again.isVisible()) {
          await again.click();
          await page.waitForTimeout(1_500);
          await shot("Try again: Android opened it");
        }
        await press("back");
        await tapRow(page, "General");
        await tapRow(page, "Notifications");
        await toEnd(page);
        await tapRow(page, "Workflow updates");
        await page.waitForTimeout(1_500);
        await shot("a channel's own page: Workflow updates opened in Android");
      },
    },
    {
      id: "carrier-fails",
      title: "A carrier read that fails, times out, or is forgotten",
      stories: ['spec/app/settings/carrier.md, "Story: Read what my carrier needs to activate a SIM"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await answer(capture, { "AlphaCarrierSetup.read": { reject: "unavailable" } });
        await openSettings(capture, "General", "Carrier & SIM setup");
        await page.getByRole("button", { name: "Show identifiers" }).click();
        await page.waitForTimeout(1_500);
        await shot("the read failed: Read unavailable");
        await answer(capture, { "AlphaCarrierSetup.read": "never" });
        await page.getByRole("button", { name: "Show identifiers" }).click();
        await page.waitForTimeout(11_000);
        await shot("no answer in ten seconds: Read unavailable");
        await answer(capture, { "AlphaCarrierSetup.read": { over: { canChooseSms: true } } });
        await page.getByRole("button", { name: "Show identifiers" }).click();
        await page.getByRole("button", { name: /^IMEI 1/ }).waitFor();
        await toEnd(page);
        await shot("read, with the Default SMS app offered");
        await press("back");
        await tapRow(page, "Carrier & SIM setup");
        await page.waitForTimeout(1_000);
        await shot("left and opened again: the values forgotten");
      },
    },
    {
      id: "problem-log-states",
      title: "A problem log that cannot be read, and saved data that needs recovery",
      stories: ['spec/app/settings/developer.md, "Story: Read the problem log"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await page.addInitScript(() => { if (sessionStorage.getItem("alpha-capture-broken") === null) { sessionStorage.setItem("alpha-capture-broken", "1"); localStorage.setItem("alpha.preferences", "{ not json"); } });
        await withTools(capture);
        await answer(capture, { "ElizaSystem.crashLog": { reject: "failed" } });
        await openSettings(capture, "Developer", "Problem log");
        await page.waitForTimeout(1_500);
        await shot("the problem log unavailable: Retry");
        await answer(capture, { "ElizaSystem.crashLog": "usual" });
        await page.getByRole("button", { name: /^Problem log unavailable/ }).click();
        await page.waitForTimeout(1_500);
        await shot("Retry: the log read, saved data that needs recovery listed");
        await answer(capture, { "ElizaSystem.crashLog": { reject: "failed" } });
        await press("back");
        await tapRow(page, "Problem log");
        await page.waitForTimeout(1_500);
        await shot("the log opened again while the phone refuses it: not read again, the last answer still shown");
        await answer(capture, { "ElizaSystem.crashLog": "usual", "AlphaDevice.shareText": "never" });
        await page.evaluate(() => {
          Object.defineProperty(navigator, "canShare", { configurable: true, value: () => true });
          Object.defineProperty(navigator, "share", { configurable: true, value: () => new Promise(() => undefined) });
        });
        await press("back");
        await tapRow(page, "Problem log");
        await page.waitForTimeout(1_500);
        const exportButton = page.getByRole("button", { name: "Export" });
        if (await exportButton.isVisible()) {
          await exportButton.click();
          await page.waitForTimeout(800);
          await shot("an export under way");
        }
        const recover = showing(page).getByRole("button", { name: /^Recover/ }).first();
        if (await recover.isVisible()) {
          await recover.click();
          await page.waitForTimeout(1_000);
          await shot("Recover device settings tapped: handed over, nothing changes here");
        }
      },
    },
    {
      id: "licences-states",
      title: "Licences that fail to load, take too long, or are none",
      stories: ['spec/app/settings/licences.md, "Story: Read the licences"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await page.route("**/licenses/third-party-notices.json", (route) => route.fulfill({ status: 404, body: "" }));
        await openSettings(capture, "About", "Licenses");
        await page.waitForTimeout(1_500);
        await shot("the licences could not be loaded: Unavailable");
        await page.unroute("**/licenses/third-party-notices.json");
        await page.route("**/licenses/third-party-notices.json", () => undefined);
        await press("back");
        await tapRow(page, "Licenses");
        await page.waitForTimeout(1_500);
        await shot("the licences loading");
        await page.waitForTimeout(10_000);
        await shot("ten seconds without them: Unavailable");
        await page.unroute("**/licenses/third-party-notices.json");
        await page.route("**/licenses/third-party-notices.json", (route) => route.fulfill({ json: [] }));
        await press("back");
        await tapRow(page, "Licenses");
        await page.waitForTimeout(1_500);
        await shot("a load that found none");
      },
    },
    {
      id: "network-joins",
      title: "Every way a join can end, and a scan given up",
      stories: ['spec/app/settings/network.md, "Story: Join a nearby network"'],
      async run(capture) {
        const { page, shot, press, onPhone } = capture;
        await openSettings(capture, "General", "Network");
        await page.getByRole("button", { name: /^home/ }).waitFor();
        for (const [said, label] of [["captivePortal", "needs a sign-in page"], ["savedNetwork", "already saved"], ["wrongPassword", "wrong password"], ["declined", "refused"], ["notConnected", "not connected"]] as const) {
          await onPhone((world, joined) => { world.settings.joinAnswer = joined as typeof world.settings.joinAnswer; }, said);
          await page.getByRole("button", { name: /^home/ }).click();
          await page.getByLabel("Password for home").fill("correct horse");
          await page.getByRole("button", { name: "Join home" }).click();
          await page.waitForTimeout(1_200);
          await shot(`a join that ended: ${label}`);
          await press("back");
          await tapRow(page, "Network");
          await page.getByRole("button", { name: /^home/ }).waitFor();
        }
        await answer(capture, { "ElizaWiFi.addNetworkWithApproval": "never" });
        await page.getByRole("button", { name: /^home/ }).click();
        await page.getByLabel("Password for home").fill("correct horse");
        await page.getByRole("button", { name: "Join home" }).click();
        await page.waitForTimeout(1_500);
        await shot("joining: Android's approval asked");
        await page.waitForTimeout(61_000);
        await shot("a minute without an answer: cannot tell");
        await press("back");
        await onPhone((world) => { world.settings.wifiScanGate = new Promise(() => undefined); });
        await tapRow(page, "Network");
        await page.waitForTimeout(1_500);
        await shot("scanning");
        await page.waitForTimeout(10_000);
        await shot("a scan given up after ten seconds");
      },
    },
    {
      id: "network-unknown",
      title: "Whether I am online, when the phone cannot say",
      stories: ['spec/app/settings/network.md, "Story: See whether I am online"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await answer(capture, { "ElizaWiFi.getConnectivity": { reject: "unavailable" } });
        await openSettings(capture, "General", "Network");
        await page.waitForTimeout(1_500);
        await shot("the connectivity read failed: Unknown");
        await answer(capture, { "ElizaWiFi.getConnectivity": "never" });
        await press("back");
        await tapRow(page, "Network");
        await page.waitForTimeout(11_000);
        await shot("no answer in ten seconds: Unknown");
      },
    },
    {
      id: "agent-states",
      title: "An agent that stopped, and starts again",
      stories: ['spec/app/settings/activity.md, "Story: Help the agent recover"'],
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "About", "Agent activity");
        await page.waitForTimeout(1_500);
        await shot("the agent running: nothing more to do for it");
        await phoneDoes(capture, "ElizaAgent", "stop");
        await page.getByRole("button", { name: "Try again" }).waitFor();
        await shot("the agent stopped: Try again");
        await page.getByRole("button", { name: "Try again" }).click();
        await page.getByRole("button", { name: "Try again" }).waitFor({ state: "detached" });
        await page.waitForTimeout(1_500);
        await shot("Try again: the agent running again");
      },
    },
    ...([
      ["agent-starting", "An agent still starting after Try again", { resolve: { available: true, epoch: 2, requestBodyLimit: 1_048_576, state: "starting" } }, "Try again: the agent starting"],
      ["agent-offline", "An agent that could not be started", { reject: "NotReady" }, "Try again failed: the agent offline"],
      ["agent-unpackaged", "A phone with no agent packaged", { resolve: { available: false, epoch: 2, requestBodyLimit: 1_048_576, state: "unavailable" } }, "Try again: no agent packaged on this phone"],
    ] as const).map(([id, title, started, label]): Flow => ({
      id,
      title,
      stories: ['spec/app/settings/activity.md, "Story: Help the agent recover"'],
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "About", "Agent activity");
        await phoneDoes(capture, "ElizaAgent", "stop");
        await page.getByRole("button", { name: "Try again" }).waitFor();
        await answer(capture, { "ElizaAgent.start": started });
        await page.getByRole("button", { name: "Try again" }).click();
        await page.waitForTimeout(2_000);
        await shot(label);
      },
    })),
    {
      id: "agent-actions-more",
      title: "A journal with nothing in it, one that cannot be read, and a word not confirmed",
      stories: ['spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone"'],
      world: (world) => {
        world.telephony.textReview = textReview(world.notes.owner, "draft-for-maya", { type: "sms_compose", query: "Maya", body: "Meet at the front door" });
      },
      async run(capture) {
        const { page, shot, press } = capture;
        const proposals = "**/agent/api/client-devices/**/proposals*";
        await openSettings(capture, "About", "Agent activity");
        await page.getByRole("button", { name: "Decline" }).waitFor();
        await page.route(proposals, (route) => route.fulfill({ status: 503, body: "" }));
        await page.getByRole("button", { name: "Refresh phone actions" }).click();
        await page.waitForTimeout(2_000);
        await reveal(page, page.getByText(/^The actions could not be read/));
        await shot("a read failed: the last read still shown");
        await page.unroute(proposals);
        await page.getByRole("button", { name: "Refresh phone actions" }).click();
        await page.getByRole("button", { name: "Decline" }).waitFor();
        await page.route("**/agent/api/client-devices/**/decision", (route) => route.fulfill({ status: 503, body: "" }));
        await page.getByRole("button", { name: "Decline" }).click();
        await page.waitForTimeout(2_500);
        await shot("Decline not confirmed by the agent");
        await page.route(proposals, (route) => (route.request().method() === "GET" ? route.fulfill({ json: { proposals: [] } }) : route.continue()));
        await press("back");
        await tapRow(page, "Agent activity");
        await page.waitForTimeout(2_000);
        await shot("the journal read: nothing the agent did");
      },
    },
    {
      id: "pages-stock-phone",
      title: "Settings on a phone that is not an Alpha image: no Phone, no Messages, no listener, Carrier still there",
      stories: [
        'spec/app/settings/index.md, "Story: Find a setting and come back"',
        'spec/app/settings/carrier.md, "Story: Read what my carrier needs to activate a SIM"',
      ],
      phone: (world) => { Object.assign(world, { image: false }); },
      async run(capture) {
        const { page, shot, press } = capture;
        await openSettings(capture);
        await page.waitForTimeout(1_200);
        await shot("the first page on a stock phone");
        await tapRow(page, "General");
        await page.waitForTimeout(800);
        await shot("General: no Phone row");
        await toEnd(page);
        await shot("General, scrolled to its end: Carrier & SIM setup still there");
        await tapRow(page, "Carrier & SIM setup");
        await page.waitForTimeout(1_200);
        await shot("Carrier & SIM setup on a stock phone");
        await press("back");
        await press("back");
        await tapRow(page, "Privacy");
        await toEnd(page);
        await shot("Privacy: no listener");
        await press("back");
        await tapRow(page, "Apps");
        await toEnd(page);
        await shot("Apps: no Messages");
      },
    },
    {
      id: "deep-page-restart",
      title: "A restart while Settings shows a deep page: Settings opens at its first page",
      stories: ['spec/app/settings/index.md, "Story: Find a setting and come back"'],
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "General", "Display");
        await page.waitForTimeout(800);
        await shot("Display, two pages deep");
        await reopened(capture);
        await openSettings(capture);
        await page.waitForTimeout(1_200);
        await shot("Settings opened after the restart: its first page, nothing remembered");
      },
    },
    {
      id: "facts-back-in-front",
      title: "Alpha back in front with Settings showing, after Wi-Fi and the battery changed in Android: the rows read again",
      stories: ['spec/app/settings/facts.md, "Story: See what the phone says"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openSettings(capture, "General");
        await page.waitForTimeout(1_500);
        await shot("General as the phone said it: Wi-Fi on");
        await onPhone((world) => { world.settings.facts = { ...world.settings.facts, wifiEnabled: false, mobileDataEnabled: true, batteryPercent: 31, charging: false }; });
        await away(page);
        await page.waitForTimeout(1_500);
        await shot("back in front: General read again, Wi-Fi off, mobile data on");
      },
    },
    {
      id: "problem-log-browser",
      title: "A development build in a browser: the Problem log, and Export saving the report as a file",
      device: "browser",
      stories: ['spec/app/settings/developer.md, "Story: Read the problem log"'],
      async run(capture) {
        const { page, shot } = capture;
        await withTools(capture);
        await openSettings(capture, "Developer");
        await page.waitForTimeout(800);
        await shot("browser Developer");
        await tapRow(page, "Problem log");
        await page.waitForTimeout(1_500);
        await shot("browser Problem log");
        const saved = page.waitForEvent("download", { timeout: 15_000 }).then((download) => download.suggestedFilename(), () => undefined);
        await page.getByRole("button", { name: "Export" }).click();
        const name = await saved;
        await page.waitForTimeout(1_000);
        await shot(name === undefined ? "Export: no file saved" : `Export saved ${name}`);
      },
    },
    {
      id: "problem-log-fifty",
      title: "A problem log at its fifty problems",
      stories: ['spec/app/settings/developer.md, "Story: Read the problem log"'],
      phone: (world) => {
        world.settings.crashes = Array.from({ length: 50 }, (_, at) => ({ at: Date.now() - (50 - at) * 600_000, source: "uncaught", errorClass: at % 2 === 0 ? "TypeError" : "java.lang.IllegalStateException" }));
      },
      async run(capture) {
        const { page, shot } = capture;
        await withTools(capture);
        await openSettings(capture, "Developer", "Problem log");
        await page.getByRole("button", { name: "Clear problem log" }).waitFor();
        await page.waitForTimeout(800);
        await shot("fifty problems counted");
      },
    },
    {
      id: "agent-actions-first-read",
      title: "The journal's first read, unanswered: a placeholder while it reads, then could not be read with nothing listed",
      stories: ['spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.route("**/agent/api/client-devices/**/proposals*", () => undefined);
        await openSettings(capture, "About", "Agent activity");
        await page.waitForTimeout(1_200);
        await shot("the journal being read for the first time: a placeholder, no actions yet");
        await page.getByText(/^The actions could not be read/).waitFor();
        await page.waitForTimeout(800);
        await shot("ten seconds without an answer: could not be read, nothing listed");
      },
    },
    {
      id: "appearance-system-dark",
      title: "System while the phone is dark: Alpha drawn dark, and light again when the phone turns light",
      stories: ['spec/app/settings/preferences.md, "Story: Choose how Alpha looks"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await page.emulateMedia({ colorScheme: "dark" });
        await openSettings(capture, "General", "Display");
        await page.getByRole("radio", { name: "System" }).click();
        await page.waitForTimeout(1_000);
        await shot("System on a dark phone: Display drawn dark");
        await press("back");
        await page.waitForTimeout(600);
        await shot("General on a dark phone");
        await page.emulateMedia({ colorScheme: "light" });
        await page.waitForTimeout(1_200);
        await shot("the phone turned light: General light again");
        await page.emulateMedia({ colorScheme: "dark" });
        await press("home");
        await page.waitForTimeout(1_200);
        await shot("Home on a dark phone, System chosen");
      },
    },
    {
      id: "appearance-not-kept",
      title: "An appearance or a text size the phone did not keep",
      stories: [
        'spec/app/settings/preferences.md, "Story: Choose how Alpha looks"',
        'spec/app/settings/preferences.md, "Story: Make the text larger or smaller"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await openSettings(capture, "General", "Display");
        await storageRefuses(page, ["alpha.appearance", "alpha.textScale"]);
        await page.getByRole("radio", { name: "Dark" }).click();
        await page.waitForTimeout(2_500);
        await shot("Dark could not be kept: taken back, not saved");
        await page.getByRole("button", { name: "130 percent" }).click();
        await page.waitForTimeout(2_000);
        await shot("130 percent the phone did not confirm: read again");
      },
    },
  ]),
};
