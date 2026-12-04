import type { Locator, Page } from "playwright";
import type { AreaFlows, Capture } from "../flow.ts";
import { lines } from "./phone.ts";

const telephony = 'spec/app/image/index.md, "Story: Keep the phone and messages on Alpha\'s phone"' as const;
const handedOver = 'spec/app/image/index.md, "Story: Let a handed-over phone update its launcher on its own"' as const;
const licences = 'spec/app/image/licences.md, "Story: Ship what Alpha is built from, with its licences"' as const;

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

/** The app named on Home opened from its tile, whose name may carry its badge after the app's own. */
const launch = (page: Page, app: string) =>
  page.locator("[data-alpha-home-layer]:not([inert])").getByRole("button", { name: new RegExp(`^${app}\\b`) }).first().click();

/** Settings → General → Phone, where the image's line and the apps that handle calls and texts are read. */
async function phoneDetails(page: Page) {
  await launch(page, "Settings");
  await page.getByRole("button", { name: "General", exact: true }).click();
  await page.getByRole("button", { name: "Phone", exact: true }).click();
  await page.getByText("Carrier", { exact: true }).first().waitFor();
}

/** Home's tiles, Phone's and Messages' among them on an image and absent elsewhere. */
async function tiles({ page, shot }: Capture, label: string) {
  await page.locator("[data-alpha-home-layer]:not([inert])").first().waitFor();
  await shot(label);
}

export const image: AreaFlows = {
  area: "image",
  flows: [
    {
      id: "own-phone-and-messages",
      title: "On Alpha's image: Phone, Messages and Contacts are Alpha's own",
      stories: [telephony],
      async run(capture) {
        const { page, shot, press } = capture;
        await tiles(capture, "Home on an Alpha image: Phone, Messages and Contacts");
        await launch(page, "Phone");
        await page.getByRole("tablist", { name: "Phone" }).waitFor();
        await shot("Phone is Alpha's own");
        await press("home");
        await launch(page, "Messages");
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await shot("Messages is Alpha's own");
        await press("home");
        await phoneDetails(page);
        await reveal(page, page.getByText(/^Calls/).first());
        await shot("Settings → Phone: Alpha handles calls and texts");
      },
    },
    {
      id: "browser-without-telephony",
      title: "Off the image: no Phone and no Messages",
      device: "browser",
      stories: [telephony],
      async run(capture) {
        await tiles(capture, "Home in a browser: no Phone, no Messages");
      },
    },
    {
      id: "handed-over-phone",
      title: "A handed-over phone: its identifiers, and updates with no unknown-apps prompt",
      stories: [handedOver],
      phone: (world) => {
        world.update.manifest = JSON.stringify({ schema: "alpha-update/v1", versionCode: 121, versionName: "1.121", variant: "launcher", signerSha256: "a".repeat(64), apkUrl: "https://releases.alphacompute.cc/alpha-121.apk", sha256: "b".repeat(64), sizeBytes: 4096, notes: "Fixes the clock." });
        world.update.digest = "c".repeat(64);
        world.update.permission = "supported";
        world.update.installAnswer = "offer-unavailable";
        world.settings.carrier.iccid = { status: "available", value: "89014103211118510720" };
        if (sessionStorage.getItem("alpha-capture-updated") === null) return;
        world.update.version = 121;
        world.update.state = { activationId: "u1", bridgeId: "b1", outcome: "installed", resume: true, idle: true };
      },
      async run(capture) {
        const { page, shot, press, onPhone } = capture;
        await phoneDetails(page);
        await reveal(page, page.getByText("IMEI", { exact: true }));
        await shot("Settings → Phone: without the identifiers, IMEI handed to Android's status screen");
        await press("home");
        await lines(capture, {
          phoneState: "granted", identifiers: true,
          lines: [{ subscriptionId: 1, slot: 0, displayName: "Carrier", carrierName: "Carrier", number: "+14155550199", countryIso: "us", networkType: "5g", roaming: false, signalLevel: 3, embedded: false, iccid: "89014103211118510720", imei: "356938035643809" }],
        });
        await phoneDetails(page);
        await reveal(page, page.getByText("356938035643809"));
        await shot("the privileged launcher reads the IMEI; the SIM serial it read is not shown");
        await press("home");
        await launch(page, "Settings");
        await page.getByRole("button", { name: "General", exact: true }).click();
        await reveal(page, page.getByText(/^(Install update|Downloading update)$/).first());
        await shot("an update offered, installed by Alpha itself: no unknown-apps prompt");
        await onPhone((world) => {
          world.update.installAnswer = undefined;
          world.update.installHeld = new Promise<void>((resolve) => { Object.assign(world.update, { letGo: resolve }); });
        });
        await page.getByText("Install update", { exact: true }).first().click();
        await page.getByText("Downloading update").first().waitFor();
        await shot("Install tapped: downloading, with nothing about unknown apps");
        await onPhone((world) => { (world.update as unknown as { letGo: () => void }).letGo(); });
        await page.getByText("Android is installing the update.").waitFor();
        await reveal(page, page.getByText("Android is installing the update."));
        await shot("Android is installing it, no permission asked for");
        await page.evaluate(() => sessionStorage.setItem("alpha-capture-updated", "1"));
        await page.reload({ waitUntil: "domcontentloaded", timeout: 180_000 });
        await page.locator("[data-alpha-home-layer]").first().waitFor({ state: "attached", timeout: 120_000 });
        await press("home");
        await capture.home();
        await launch(page, "Settings");
        await page.getByRole("button", { name: "General", exact: true }).click();
        await reveal(page, page.getByText(/^(Check for updates|Install update)$/).first());
        await shot("Alpha started again after the install");
        await press("home");
        await launch(page, "Settings");
        await page.getByRole("button", { name: "General", exact: true }).click();
        await page.getByRole("button", { name: "Carrier & SIM setup" }).click();
        await page.getByRole("button", { name: "Show identifiers" }).click();
        await reveal(page, page.getByText("89014103211118510720"));
        await shot("Carrier & SIM setup: the SIM serial, as ICCID, with the IMEI");
        await reveal(page, page.getByText("Default phone app", { exact: true }));
        await shot("Carrier & SIM setup: the default SMS and phone apps as AlphaCarrierSetupPlugin.java:80 reports them, with mobile data, roaming and the device");
      },
    },
    {
      id: "first-boot",
      title: "A handed-over phone's first boot: what the image granted, and the call history it did not",
      from: "launch",
      stories: [handedOver],
      phone: (world) => {
        world.settings.permissionStates.notifications = "granted";
        world.settings.permissionStates.camera = "granted";
        world.calendar.granted = true;
        world.telephony.callLog = "denied";
      },
      async run({ page, shot, press }) {
        await page.locator("[data-alpha-home-layer]:not([inert])").first().waitFor({ timeout: 180_000 });
        await page.waitForTimeout(5000);
        const asked = await page.evaluate(() => {
          const { world } = (globalThis as unknown as { alphaCapture: { world: { settings: { permissionRequests: string[] }; calendar: { asked: number } } } }).alphaCapture;
          return world.settings.permissionRequests.length + world.calendar.asked;
        });
        if (asked !== 0) throw new Error(`Android was asked ${String(asked)} times`);
        await shot("first boot: Home, every access passed and no Android dialog asked for");
        await launch(page, "Contacts");
        await page.getByRole("button", { name: "Ana Torres", exact: true }).first().waitFor();
        await shot("Contacts, granted at first boot, listed with nothing asked");
        await press("home");
        await launch(page, "Phone");
        await page.getByRole("tablist", { name: "Phone" }).waitFor();
        await page.getByRole("tab", { name: "Recents" }).click();
        await page.getByRole("button", { name: "Allow", exact: true }).waitFor();
        await shot("call history not granted: Off, behind the owner's own Allow");
        await press("home");
        await launch(page, "Settings");
        await page.getByRole("button", { name: /^Privacy/ }).first().click();
        await page.getByRole("button", { name: "Review access setup" }).click();
        await page.getByRole("button", { name: "Done" }).waitFor();
        await page.waitForTimeout(1500);
        await shot("the access review: each one granted, each revocable in Android's Settings");
      },
    },
    {
      id: "licences",
      title: "What Alpha ships, each part with its licence and flags",
      stories: [licences],
      async run(capture) {
        const { page, shot, press } = capture;
        await launch(page, "Settings");
        for (const title of ["About", "Licenses"]) await page.getByRole("button", { name: new RegExp(`^${title}`) }).first().click();
        const search = page.getByLabel("Search components");
        await search.waitFor();
        await shot("every part Alpha ships, with its licence");
        await search.fill("gpl");
        await shot("no part under the GPL");
        await search.fill("mpl");
        await shot("parts under the MPL, a weak copyleft");
        await page.getByRole("button", { name: /lightningcss/ }).first().click();
        await shot("an MPL part: its licence text and what it obliges");
        await press("back");
      },
    },
  ],
  unshown: [
    { story: 'spec/app/image/index.md, "Story: Stage Alpha into an image"', why: "Staging the launcher into a Cuttlefish or Pixel 10a product is `pnpm aosp` run on the build host against the AOSP tree; no screen of the page draws it." },
    { story: 'spec/app/image/index.md, "Story: Update an Alpha Pixel by cable, and get back"', why: "The cable update and its fallback to the installed build or to Google's stock image are run from the build host by eliza's operator over fastboot/adb, with the phone in its bootloader, where Alpha's page is not running." },
    { story: 'spec/app/image/index.md, "Story: Sign Alpha\'s releases with one key"', why: "Signing APKs and images with the one release key, and refusing a signer record with a rotation, happens on the release host; the page never sees a key or a signer record." },
  ],
};
