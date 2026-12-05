import type { Locator, Page } from "playwright";
import type { AreaFlows, Capture, Flow, PhoneWorld } from "../flow.ts";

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

/** Settings → General, scrolled to the update rows. */
async function updateRows({ page, open }: Capture) {
  await open("Settings");
  await page.getByRole("button", { name: "General", exact: true }).click();
  await reveal(page, page.getByRole("button", { name: /^Check for updates|^Checking/ }));
}

/** The phone's channel offering Alpha 121 with its notes, signed as this phone's Alpha, while Android cannot say whether Alpha may install. */
function offeredUnsupported(world: PhoneWorld) {
  world.update.manifest = JSON.stringify({ schema: "alpha-update/v1", versionCode: 121, versionName: "1.121", variant: "launcher", signerSha256: "a".repeat(64), apkUrl: "https://releases.alphacompute.cc/alpha-121.apk", sha256: "b".repeat(64), sizeBytes: 4096, notes: "Fixes the clock." });
  world.update.digest = "c".repeat(64);
  world.update.permission = "unsupported";
}

/** The same offer while Android's updater is still starting. */
function offeredStarting(world: PhoneWorld) {
  world.update.manifest = JSON.stringify({ schema: "alpha-update/v1", versionCode: 121, versionName: "1.121", variant: "launcher", signerSha256: "a".repeat(64), apkUrl: "https://releases.alphacompute.cc/alpha-121.apk", sha256: "b".repeat(64), sizeBytes: 4096, notes: "Fixes the clock." });
  world.update.digest = "c".repeat(64);
  world.update.permission = "starting";
}

/** The same offer while Android's install permission is missing. */
function offeredRequired(world: PhoneWorld) {
  world.update.manifest = JSON.stringify({ schema: "alpha-update/v1", versionCode: 121, versionName: "1.121", variant: "launcher", signerSha256: "a".repeat(64), apkUrl: "https://releases.alphacompute.cc/alpha-121.apk", sha256: "b".repeat(64), sizeBytes: 4096, notes: "Fixes the clock." });
  world.update.digest = "c".repeat(64);
  world.update.permission = "permission-required";
}

/** The same offer while Android lets Alpha install on its own, whose first automatic install Android puts off. */
function offeredAutomatic(world: PhoneWorld) {
  world.update.manifest = JSON.stringify({ schema: "alpha-update/v1", versionCode: 121, versionName: "1.121", variant: "launcher", signerSha256: "a".repeat(64), apkUrl: "https://releases.alphacompute.cc/alpha-121.apk", sha256: "b".repeat(64), sizeBytes: 4096, notes: "Fixes the clock." });
  world.update.digest = "c".repeat(64);
  world.update.permission = "supported";
  world.update.installAnswer = "offer-unavailable";
}

/** The fake phone's own updater, as the page holds it. */
type Updater = { readonly alphaCapture: { readonly world: { readonly update: { readonly installs: readonly unknown[]; readonly answers: ReadonlyArray<{ readonly ready: boolean }> } } } };

/** Until Android's updater has been asked to install `count` times. */
const installsReach = (page: Page, count: number, timeout: number) =>
  page.waitForFunction((least) => (globalThis as unknown as Updater).alphaCapture.world.update.installs.length >= least, count, { timeout });

/** Until the page has answered Android's activation. */
const answered = (page: Page) => page.waitForFunction(() => (globalThis as unknown as Updater).alphaCapture.world.update.answers.length > 0, undefined, { timeout: 30_000 });

/** Android telling the page that update `id` is ready to activate, manual or hands-off. */
async function ready({ onPhone }: Capture, id: string, automatic = false) {
  await onPhone((world, argument) => {
    const { id: activation, automatic: handsOff } = argument as { id: string; automatic: boolean };
    world.update.state = { pending: true, phase: "preparing", activationId: activation, bridgeId: "b1", automatic: handsOff };
    (world.update as unknown as { tell: (event: string) => void }).tell("alphaUpdateReady");
  }, { id, automatic });
}

/** Android telling the page that update `id` settled with `outcome`, its updater idle. */
async function settled({ onPhone }: Capture, id: string, outcome: "installed" | "canceled" | "failed") {
  await onPhone((world, argument) => {
    const told = argument as { id: string; outcome: string };
    world.update.state = { activationId: told.id, bridgeId: "b1", outcome: told.outcome, resume: told.outcome === "canceled", idle: true };
    (world.update as unknown as { tell: (event: string) => void }).tell("alphaUpdateSettled");
  }, { id, outcome });
}

const installRow = (page: Page) => page.getByText(/^(Install update|Downloading update)$/).first();

/** Alpha started again, which reopens where it was left, and then the phone's Home button. */
async function reopened(capture: Capture) {
  await capture.page.reload();
  await capture.page.locator("[data-alpha-home-layer]").first().waitFor({ state: "attached" });
  await capture.press("home");
  await capture.home();
}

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

export const update: AreaFlows = {
  area: "update",
  flows: patient([
    {
      id: "no-update",
      title: "Updates: none offered, and a check that finds none",
      stories: [
        'spec/app/update/index.md, "Story: Settings rows"',
        'spec/app/update/index.md, "Story: Check for updates"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await updateRows(capture);
        await shot("General: updates with nothing offered");
        await page.getByRole("button", { name: "Check for updates" }).click();
        await shot("checked: no update");
      },
    },
    {
      id: "offer-needs-permission",
      title: "An update offered while Android's permission is missing",
      stories: [
        'spec/app/update/index.md, "Story: Read the update channel"',
        'spec/app/update/index.md, "Story: Allow automatic updates"',
        'spec/app/update/index.md, "Story: Settings rows"',
        'spec/app/update/index.md, "Story: Check for updates"',
      ],
      phone: (world) => {
        world.update.manifest = JSON.stringify({
          schema: "alpha-update/v1", versionCode: 121, versionName: "1.121", variant: "launcher", signerSha256: "a".repeat(64),
          apkUrl: "https://releases.alphacompute.cc/alpha-121.apk", sha256: "b".repeat(64), sizeBytes: 4096,
          notes: "Fixes the clock.\nCalendar shows week numbers.\nAsk Alpha answers faster on a slow connection, and the Inbox keeps its place when you come back to it.",
        });
        world.update.digest = "c".repeat(64);
        world.update.permission = "permission-required";
      },
      async run(capture) {
        const { page, shot } = capture;
        await updateRows(capture);
        await reveal(page, installRow(page));
        await shot("update 1.121 offered with its notes, permission required");
        await page.getByRole("button", { name: "Allow automatic updates" }).click();
        await shot("after Allow automatic updates opens Android's setting");
        await page.getByRole("button", { name: "Check for updates" }).click();
        await page.getByText("A compatible update is ready below.").waitFor();
        await reveal(page, page.getByText("A compatible update is ready below."));
        await shot("checked again: a compatible update is ready");
      },
    },
    {
      id: "install",
      title: "Install an update: downloading, then Android installs it",
      stories: [
        'spec/app/update/index.md, "Story: Install an update"',
        'spec/app/update/index.md, "Story: Settings rows"',
      ],
      phone: offeredUnsupported,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await updateRows(capture);
        await reveal(page, installRow(page));
        await shot("Install update offered");
        await onPhone((world) => {
          world.update.installHeld = new Promise<void>((resolve) => { Object.assign(world.update, { letGo: resolve }); });
        });
        await installRow(page).click();
        await page.getByText("Downloading update").first().waitFor();
        await shot("downloading the update");
        await onPhone((world) => { (world.update as unknown as { letGo: () => void }).letGo(); });
        await page.getByText("Android is installing the update.").waitFor();
        await shot("Android is installing the update");
      },
    },
    {
      id: "install-refused",
      title: "Install an update the channel no longer offers as it was, or withdrew",
      stories: ['spec/app/update/index.md, "Story: Install an update"'],
      phone: offeredUnsupported,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await updateRows(capture);
        await onPhone((world) => { world.update.installAnswer = "offer-unavailable"; });
        await installRow(page).click();
        await page.getByText("The update couldn’t start. Try again.").waitFor();
        await reveal(page, page.getByText("The update couldn’t start. Try again."));
        await shot("the channel no longer offers these bytes: the update couldn't start");
        await onPhone((world) => {
          world.update.installAnswer = "offer-withdrawn";
          world.update.manifest = undefined;
          world.update.digest = undefined;
        });
        await installRow(page).click();
        await page.getByText("The update is no longer offered.").waitFor();
        await reveal(page, page.getByText("The update is no longer offered."));
        await shot("the offer was withdrawn");
      },
    },
    {
      id: "install-without-permission",
      title: "Install update on an Android 11 that does not let Alpha install opens Android's page, and answers nothing (AlphaDevicePlugin.java, installUpdate)",
      stories: ['spec/app/update/index.md, "Story: Install an update"'],
      phone: offeredUnsupported,
      async run(capture) {
        const { page, shot } = capture;
        await updateRows(capture);
        await reveal(page, installRow(page));
        await shot("Install update offered, Android not letting Alpha install");
        await installRow(page).click();
        await page.getByText("Android is installing the update.").waitFor();
        await reveal(page, page.getByText("Android is installing the update."));
        await shot("Android's page opened, nothing installed: told Android is installing the update");
      },
    },
    {
      id: "failed-check",
      title: "A failed check keeps the offer; a withdrawn one removes it",
      stories: [
        'spec/app/update/index.md, "Story: Keep the offer that fits this phone"',
        'spec/app/update/index.md, "Story: Check for updates"',
        'spec/app/update/index.md, "Story: Allow automatic updates"',
      ],
      phone: offeredStarting,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await updateRows(capture);
        await reveal(page, installRow(page));
        await shot("offer kept while Android's updater is still starting");
        await onPhone((world) => { world.update.unreadable = true; });
        await page.getByRole("button", { name: "Check for updates" }).click();
        await page.getByText(/couldn’t check/i).waitFor();
        await reveal(page, page.getByText(/couldn’t check/i));
        await shot("the check failed, the offer stays");
        await onPhone((world) => {
          world.update.unreadable = false;
          world.update.manifest = undefined;
          world.update.digest = undefined;
        });
        await page.getByRole("button", { name: "Check for updates" }).click();
        await installRow(page).waitFor({ state: "detached" });
        await shot("the channel withdrew it: no update offered");
      },
    },
    {
      id: "broken-manifest",
      title: "The channel's manifest is broken, or never answers",
      stories: [
        'spec/app/update/index.md, "Story: Read the update channel"',
        'spec/app/update/index.md, "Story: Keep the offer that fits this phone"',
      ],
      phone: offeredRequired,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await updateRows(capture);
        await onPhone((world) => {
          world.update.manifest = JSON.stringify({
            schema: "alpha-update/v1", versionCode: 122, versionName: "1.122", variant: "launcher", signerSha256: "a".repeat(64),
            apkUrl: "http://releases.alphacompute.cc/alpha-122.apk", sha256: "b".repeat(64), sizeBytes: 4096,
          });
        });
        await page.getByRole("button", { name: "Check for updates" }).click();
        await page.getByText(/couldn’t check/i).waitFor();
        await reveal(page, page.getByText(/couldn’t check/i));
        await shot("a release over plain HTTP is refused, 1.121 still offered");
        await onPhone((world) => {
          world.update.manifest = JSON.stringify({
            schema: "alpha-update/v1", versionCode: 122, versionName: "1.122\u0007", variant: "launcher", signerSha256: "a".repeat(64),
            apkUrl: "https://releases.alphacompute.cc/alpha-122.apk", sha256: "b".repeat(64), sizeBytes: 4096, notes: "x".repeat(501),
          });
        });
        await page.getByRole("button", { name: "Check for updates" }).click();
        await page.getByText("A compatible update is ready below.").waitFor();
        await reveal(page, installRow(page));
        await shot("version 122 with a bad name and over-long notes: shown by number only");
        await onPhone((world) => { world.update.checkHeld = new Promise<void>(() => undefined); });
        await page.getByRole("button", { name: "Check for updates" }).click();
        await page.getByText("Checking").first().waitFor();
        await shot("checking, the channel does not answer");
        await page.getByText(/couldn’t check/i).waitFor({ timeout: 75_000 });
        await reveal(page, page.getByText(/couldn’t check/i));
        await shot("after a minute: the check gave up");
      },
    },
    {
      id: "restart-keeps-offer",
      title: "Start again where Alpha left off",
      stories: ['spec/app/update/index.md, "Story: Start again where Alpha left off"'],
      phone: offeredRequired,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await updateRows(capture);
        await reveal(page, installRow(page));
        await shot("offer before the restart");
        await reopened(capture);
        await onPhone((world) => { world.update.unreadable = true; });
        await updateRows(capture);
        await reveal(page, installRow(page));
        await shot("after the restart: the same offer, though the channel cannot be read");
      },
    },
    {
      id: "pending-at-open",
      title: "Open Alpha while an update is pending",
      from: "launch",
      stories: ['spec/app/update/page.md, "Story: Open Alpha while an update is pending"'],
      phone: (world) => {
        world.update.state = { pending: true, phase: "preparing", activationId: "a7", bridgeId: "b7", automatic: true };
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await page.getByText("Updating Alpha…").waitFor({ timeout: 180_000 });
        await shot("Alpha opens holding: Updating Alpha…");
        await onPhone((world) => { world.update.state = { activationId: "a7", bridgeId: "b7", outcome: "installed", idle: true }; });
        await page.getByText("Updating Alpha…").waitFor({ state: "detached" });
        await capture.home();
        await shot("the update installed: Home");
      },
    },
    {
      id: "unreadable-state",
      title: "Alpha holds while it cannot read the update",
      from: "launch",
      stories: ['spec/app/update/page.md, "Story: Open Alpha while an update is pending"'],
      phone: (world) => { world.update.stateUnreadable = true; },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await page.getByText("Updating Alpha…").waitFor({ timeout: 180_000 });
        await shot("holding while the update state cannot be read");
        await onPhone((world) => { world.update.stateUnreadable = false; });
        await page.getByText("Updating Alpha…").waitFor({ state: "detached" });
        await capture.home();
        await shot("readable again: Home");
      },
    },
    {
      id: "pending-while-open",
      title: "An update arrives while Settings is open, pauses, and settles",
      stories: [
        'spec/app/update/page.md, "Story: Save my work before Alpha updates"',
        'spec/app/update/page.md, "Story: Carry on after the update"',
      ],
      async run(capture) {
        const { page, shot, onPhone, open, press } = capture;
        await open("Settings");
        await shot("Settings before the update");
        await onPhone((world) => {
          world.update.state = { pending: true, phase: "preparing", activationId: "a1", bridgeId: "b1" };
          (world.update as unknown as { tell: (event: string) => void }).tell("alphaUpdateReady");
        });
        await page.getByText("Updating Alpha…").waitFor();
        await shot("Updating Alpha… over Settings");
        await press("back");
        await press("home");
        await shot("Back and Home take nothing while it is pending");
        await onPhone((world) => { world.update.state = { ...world.update.state, phase: "paused", canContinue: true }; });
        await page.getByRole("button", { name: "Continue update" }).waitFor();
        await shot("Android paused: Continue update");
        await page.getByRole("button", { name: "Continue update" }).click();
        await shot("after Continue update");
        await onPhone((world) => {
          world.update.state = { activationId: "a1", bridgeId: "b1", outcome: "canceled", resume: true, idle: true };
          (world.update as unknown as { tell: (event: string) => void }).tell("alphaUpdateSettled");
        });
        await page.getByText("Updating Alpha…").waitFor({ state: "detached" });
        await shot("cancelled: back on Settings as it was");
      },
    },
    {
      id: "automatic",
      title: "An update installs on its own while I leave the phone on Home",
      stories: ['spec/app/update/index.md, "Story: Install an update"'],
      phone: offeredAutomatic,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await shot("Home, untouched, with an update offered and allowed");
        await installsReach(page, 1, 120_000);
        await shot("Alpha started the update on its own; Android put it off");
        await onPhone((world) => { world.update.installAnswer = undefined; });
        await installsReach(page, 2, 150_000);
        await shot("a minute later Alpha tried again, still idle on Home");
        await ready(capture, "auto1", true);
        await page.getByText("Updating Alpha…").waitFor();
        await shot("Android took the update: Updating Alpha… over Home");
        await settled(capture, "auto1", "installed");
        await page.getByText("Updating Alpha…").waitFor({ state: "detached" });
        await shot("installed: Home again");
      },
    },
    {
      id: "save-note",
      title: "A note being written is saved before Alpha updates",
      stories: [
        'spec/app/update/page.md, "Story: Save my work before Alpha updates"',
        'spec/app/update/page.md, "Story: Carry on after the update"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await capture.open("Notes");
        await page.getByRole("button", { name: "New note" }).filter({ visible: true }).last().click();
        await page.getByLabel("Title").fill("Packing list");
        await page.getByLabel("Note", { exact: true }).click();
        await page.keyboard.type("Passport, charger, ");
        await shot("a note being typed, its field in focus");
        await ready(capture, "note1");
        await page.getByText("Updating Alpha…").waitFor();
        await answered(page);
        await shot("the note saved: Updating Alpha… over it");
        await settled(capture, "note1", "canceled");
        await page.getByText("Updating Alpha…").waitFor({ state: "detached" });
        await shot("the update did not happen: the note as it was");
      },
    },
    {
      id: "refused-while-recording",
      title: "A recording keeps Alpha from updating",
      phone: (world) => { world.notes.microphone = { grant: "granted", prompts: 0, settings: 0 }; },
      stories: [
        'spec/app/update/page.md, "Story: Save my work before Alpha updates"',
        'spec/app/update/page.md, "Story: Carry on after the update"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await capture.open("Notes");
        await page.getByRole("button", { name: "Record voice note" }).filter({ visible: true }).last().click();
        await page.getByRole("region", { name: "Voice recording" }).waitFor();
        await page.waitForTimeout(2000);
        await shot("recording a voice note");
        await ready(capture, "rec1");
        await page.getByText("Updating Alpha…").waitFor();
        await answered(page);
        await shot("an update asked during the recording: the page refuses");
        await settled(capture, "rec1", "failed");
        await page.getByText("Finish your changes, then try updating again.").waitFor();
        await shot("the update stopped: finish your changes first");
      },
    },
  ]),
};
