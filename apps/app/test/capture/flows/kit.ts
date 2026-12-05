import type { Page } from "playwright";
import type { Scene } from "../../fakes/scene.ts";
import type { AreaFlows, Flow } from "../flow.ts";
import { behind } from "./shell.ts";

/** The visible button named `name`. */
const button = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" }).filter({ visible: true }).first();

/** The words the agent holds for Enclave launch, on one line. */
const bodyOf = (world: Scene) => world.notes.notes.find((one) => one.id === "enclave")?.body.replaceAll("\n", " / ").slice(0, 60) ?? "gone";

/** Someone else's `words` saved to Enclave launch on the agent, as another of the owner's devices saving it does: the note's body replaced, its time and the notes' revision moved on. */
function savedElsewhere(world: Scene, words: string) {
  const enclave = world.notes.notes.find((one) => one.id === "enclave");
  if (enclave === undefined) throw new Error("the agent holds no Enclave launch");
  Object.assign(enclave, { body: `Confirm attestation flow\n${words}`, updatedAt: new Date().toISOString() });
  world.notes.revision += 1;
}

/** Maps opened, Recenter pressed and its explanation accepted, so Android is asked for location. */
async function askForLocation(page: Page) {
  await button(page, "Recenter").click();
  await button(page, "Continue").waitFor();
  await page.waitForTimeout(400);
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

export const kit: AreaFlows = {
  area: "kit",
  flows: ([
    {
      id: "location-permission",
      title: "Location asked once, then Android's Settings",
      stories: ['spec/kit/permission.md, "Story: Ask for access"'],
      phone: (world) => {
        world.maps.allowed = "denied";
      },
      async run({ page, shot, open, onPhone }) {
        await open("Maps");
        await page.waitForTimeout(2500);
        await shot("Maps without a position");
        await page.getByRole("button", { name: "Recenter" }).click();
        await page.getByRole("button", { name: "Continue" }).waitFor();
        await shot("Maps explains why it wants location");
        await page.getByRole("button", { name: "Continue" }).click();
        await page.waitForTimeout(1500);
        await shot("Android already said no: Alpha sends me to Settings");
        await page.getByRole("button", { name: "Recenter" }).click();
        await page.waitForTimeout(1500);
        await shot("Recenter again: still Settings, no second prompt");
        await behind(page, true);
        await onPhone((world) => {
          world.maps.allowed = "granted";
        });
        await page.waitForTimeout(800);
        await behind(page, false);
        await page.getByText("Location permission was not granted").waitFor({ state: "hidden", timeout: 15_000 }).catch(() => undefined);
        await page.waitForTimeout(2500);
        await shot("back from Android's Settings with location allowed");
        await behind(page, true);
        await onPhone((world) => {
          world.maps.allowed = "denied";
        });
        await page.waitForTimeout(800);
        await behind(page, false);
        await page.waitForTimeout(2500);
        await shot("back again with location taken away in Android's Settings");
      },
    },
    {
      id: "location-refused",
      title: "Location asked once, and refused at Android's prompt",
      stories: ['spec/kit/permission.md, "Story: Ask for access"'],
      phone: (world) => {
        world.maps.allowed = "prompt";
      },
      async run({ page, shot, open, onPhone }) {
        await open("Maps");
        await page.waitForTimeout(2500);
        await askForLocation(page);
        await onPhone((world) => {
          const held = globalThis as unknown as { captureRefuse: () => void };
          (world.maps as unknown as { answer: Promise<void> }).answer = new Promise((done) => { held.captureRefuse = done; });
        });
        await button(page, "Continue").click();
        await page.waitForTimeout(1500);
        await shot("Android's prompt is up: Maps waits for its answer");
        await onPhone((world) => {
          world.maps.allowed = "denied";
          (globalThis as unknown as { captureRefuse: () => void }).captureRefuse();
        });
        await page.waitForTimeout(2000);
        await shot("refused: what is lacking is changed in Android's Settings");
        await button(page, "Recenter").click();
        await page.waitForTimeout(1500);
        await shot("Recenter once refused: Android is not asked again");
      },
    },
    {
      id: "photos-limited",
      title: "Access limited to part, and what is left is for Android's Settings",
      stories: ['spec/kit/permission.md, "Story: Ask for access"'],
      phone: (world) => {
        world.photos.access = { scope: "denied", images: "denied", videos: "denied" };
      },
      async run({ page, shot, open, onPhone }) {
        await open("Photos");
        await page.waitForTimeout(2500);
        await shot("Photos before Android was asked");
        await onPhone((world) => {
          world.photos.access = { scope: "selected", images: "selected", videos: "denied" };
          world.photos.changed();
        });
        await button(page, "Choose items or allow all").waitFor();
        await shot("limited to the photos chosen: choose more, or allow all in Android's Settings");
        await onPhone((world) => {
          world.photos.access = { scope: "full", images: "full", videos: "full" };
          world.photos.changed();
        });
        await page.waitForTimeout(2000);
        await shot("Android now allows all: what it reports replaces what Alpha believed");
      },
    },
    {
      id: "location-granted",
      title: "Location asked, and Android grants it",
      stories: ['spec/kit/permission.md, "Story: Ask for access"'],
      phone: (world) => {
        world.maps.allowed = "prompt";
      },
      async run({ page, shot, open }) {
        await open("Maps");
        await page.waitForTimeout(2500);
        await shot("Maps before Android was asked");
        await askForLocation(page);
        await shot("Maps explains why it wants location");
        await button(page, "Continue").click();
        await page.waitForTimeout(2500);
        await shot("Android granted location: the phone's position on the map");
      },
    },
    {
      id: "location-approximate",
      title: "Android allows only an approximate location",
      stories: ['spec/kit/permission.md, "Story: Ask for access"'],
      phone: (world) => {
        world.maps.allowed = "prompt";
        world.maps.precision = "approximate";
      },
      async run({ page, shot, open }) {
        await open("Maps");
        await page.waitForTimeout(2500);
        await askForLocation(page);
        await button(page, "Continue").click();
        await page.waitForTimeout(2500);
        await shot("allowed only approximately: drawn like a precise position");
      },
    },
    {
      id: "attempt-unknown",
      title: "Alpha cannot tell whether an event was saved",
      stories: [
        'spec/kit/attempt.md, "Story: Do something outside, once"',
        'spec/app/calendar/editor.md, "Story: Never create an event twice"',
      ],
      phone: (world) => {
        world.calendar.granted = true;
        world.calendar.lost = true;
      },
      async run({ page, shot, open, onPhone }) {
        await open("Calendar");
        await button(page, /^Choose date/).waitFor();
        await page.waitForTimeout(2500);
        await button(page, "New event").click();
        await page.getByRole("textbox", { name: "Title" }).waitFor();
        await page.waitForTimeout(800);
        await page.getByRole("textbox", { name: "Title" }).fill("Walk");
        const phoneCalendar = page.getByRole("button", { name: "This phone's calendar", exact: true }).first();
        await phoneCalendar.scrollIntoViewIfNeeded();
        await phoneCalendar.click();
        await page.getByRole("button", { name: "Save event", exact: true }).first().click();
        await page.getByRole("button", { name: "Check if events were saved", exact: true }).first().waitFor({ timeout: 40_000 });
        await page.waitForTimeout(2000);
        const details = await page.getByRole("region", { name: "Event details" }).first().boundingBox();
        if (details !== null) {
          await page.mouse.move(details.x + details.width / 2, details.y + details.height / 2);
          await page.mouse.wheel(0, -3000);
        }
        await shot("the save went out and no answer came: Alpha cannot tell");
        await onPhone((world) => {
          world.calendar.lost = false;
        });
        await page.getByRole("button", { name: "Check if events were saved", exact: true }).first().click();
        await page.waitForTimeout(2500);
        await shot("read back: it was saved once, not sent again");
      },
    },
    {
      id: "draft-conflict",
      title: "A note changed elsewhere while I wrote: keep mine",
      stories: [
        'spec/kit/draft.md, "Story: Keep what I am writing"',
        'spec/app/notes/editor.md, "Story: Write a note"',
      ],
      async run({ page, shot, open, world }) {
        await open("Notes");
        await button(page, "Open Enclave launch").click();
        await page.getByLabel("Title").waitFor();
        await page.getByLabel("Note", { exact: true }).fill("Confirm attestation flow\nDry run Monday");
        await page.waitForTimeout(1500);
        await shot("writing: the draft kept as I type");
        savedElsewhere(world, "Priya moved the launch to the main hall");
        await page.getByLabel("Note", { exact: true }).fill("Confirm attestation flow\nDry run Monday at nine");
        await page.getByText("This note changed while you were writing.").first().waitFor();
        await shot("Priya's words saved elsewhere meanwhile: whose to keep");
        await button(page, "Keep mine").click();
        await page.waitForTimeout(1500);
        await shot(`kept mine over Priya's: the agent has "${bodyOf(world)}"`);
        savedElsewhere(world, "Priya: the dry run is on Wednesday now");
        await page.getByLabel("Note", { exact: true }).fill("Confirm attestation flow\nDry run Tuesday");
        await page.getByText("This note changed while you were writing.").first().waitFor();
        await shot("Priya's words saved elsewhere once more");
        await button(page, "Use saved note").click();
        await page.waitForTimeout(1500);
        await shot("used the saved note: Priya's words show, mine let go");
      },
    },
    {
      id: "draft-restart-saving",
      title: "Alpha restarted while a save of my note is on its way",
      stories: ['spec/kit/draft.md, "Story: Keep what I am writing"'],
      phone: (world) => {
        for (const [key, value] of JSON.parse(sessionStorage.getItem("capture.secrets") ?? "[]") as [string, string][]) world.secrets.set(key, value);
        addEventListener("pagehide", () => { sessionStorage.setItem("capture.secrets", JSON.stringify([...world.secrets])); });
      },
      async run({ page, shot, open, world }) {
        const note = page.getByLabel("Note", { exact: true });
        await open("Notes");
        await button(page, "Open Enclave launch").click();
        await page.getByLabel("Title").waitFor();
        world.notes.interactGate = new Promise(() => undefined);
        await note.fill("Confirm attestation flow\nDry run Monday at nine");
        await page.getByText("Saving…").first().waitFor({ timeout: 10_000 }).catch(() => undefined);
        await page.waitForTimeout(1500);
        await shot("a save on its way, the agent not answering yet");
        await page.reload({ waitUntil: "domcontentloaded" });
        world.notes.interactGate = undefined;
        await page.getByRole("button", { name: "Open conversation" }).or(page.getByRole("button", { name: "Type", exact: true })).first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(2500);
        await shot(`restarted with the save cut off: what Notes shows (the agent has "${bodyOf(world)}")`);
        const reopen = button(page, "Reopen");
        if (await reopen.isVisible()) {
          await reopen.click();
          await page.getByLabel("Title").waitFor();
          await page.waitForTimeout(1500);
          await shot("reopened: my words as I left them, not reported saved");
        }
      },
    },
    {
      id: "draft-saving",
      title: "Edits made while a save is on its way, a save that fails, and a restart before the agent has them",
      stories: ['spec/kit/draft.md, "Story: Keep what I am writing"'],
      phone: (world) => {
        for (const [key, value] of JSON.parse(sessionStorage.getItem("capture.secrets") ?? "[]") as [string, string][]) world.secrets.set(key, value);
        addEventListener("pagehide", () => { sessionStorage.setItem("capture.secrets", JSON.stringify([...world.secrets])); });
      },
      async run({ page, shot, open, world }) {
        const note = page.getByLabel("Note", { exact: true });
        const said = () => world.notes.notes.find((one) => one.title === "Enclave launch")?.body.replaceAll("\n", " / ").slice(0, 60) ?? "gone";
        await open("Notes");
        await button(page, "Open Enclave launch").click();
        await page.getByLabel("Title").waitFor();
        await note.fill("Confirm attestation flow");
        await page.waitForTimeout(3000);
        await shot("edited and saved");
        let release: () => void = () => undefined;
        world.notes.interactGate = new Promise((done) => { release = () => { done(); }; });
        await note.fill("Confirm attestation flow\nDry run Monday");
        await page.getByText("Saving…").first().waitFor({ timeout: 10_000 }).catch(() => undefined);
        await shot("a save on its way: Saving");
        await note.press("End");
        await page.keyboard.type(" at nine, in the small room");
        await page.waitForTimeout(2000);
        await shot("typed on while it is on its way: still saving, not reported saved");
        world.notes.interactGate = undefined;
        let refuse: () => void = () => undefined;
        const refused = new Promise<void>((done) => { refuse = () => { done(); }; });
        let refusing = false;
        const later = (body: string | null) => body?.includes("small room") === true;
        const next = page.waitForRequest((request) => request.url().includes("/agent/api/notes/interact") && later(request.postData()), { timeout: 60_000 });
        await page.route((url) => url.pathname === "/agent/api/notes/interact", async (route) => {
          if (later(route.request().postData())) await refused;
          else if (!refusing) return route.fallback();
          return route.fulfill({ status: 503, json: {} });
        });
        release();
        await next;
        await page.waitForTimeout(1000);
        await shot(`the first save landed, the words typed since still to save (the agent has: ${said()})`);
        refusing = true;
        refuse();
        await page.getByText("Couldn't save the note").first().waitFor({ timeout: 60_000 });
        await shot("the agent refuses the next save: the words stay");
        await page.reload({ waitUntil: "domcontentloaded" });
        await page.getByRole("button", { name: "Open conversation" }).or(page.getByRole("button", { name: "Type", exact: true })).first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(2000);
        await button(page, "Reopen").waitFor({ timeout: 60_000 });
        await shot("after a restart: the unsaved draft kept above the list");
        await button(page, "Reopen").click();
        await page.getByLabel("Title").waitFor();
        await page.waitForTimeout(1500);
        await shot("reopened: the words the agent never took are still there");
        await page.unrouteAll({ behavior: "ignoreErrors" });
        await button(page, "Try again").click();
        await page.getByText("Couldn't save the note").waitFor({ state: "hidden", timeout: 30_000 });
        await page.waitForTimeout(3000);
        await shot(`the agent takes them (it has: ${said()})`);
      },
    },
    {
      id: "review-changed",
      title: "A review whose subject changed is refused",
      stories: [
        'spec/kit/review.md, "Story: Confirm what was shown"',
        'spec/app/notices/collection.md, "Story: Manage collection in Settings"',
      ],
      async run({ page, shot, open, onPhone }) {
        await open("Settings");
        await page.getByRole("button", { name: /^General/ }).first().click();
        await page.waitForTimeout(800);
        await page.getByRole("button", { name: /^Notifications/ }).first().click();
        await page.waitForTimeout(1200);
        await page.getByRole("switch", { name: /Other apps/ }).click();
        await button(page, "Turn on").waitFor();
        await shot("review: read notifications from other apps?");
        await onPhone((world) => {
          world.settings.mirror = { ...world.settings.mirror, revision: `${world.settings.mirror.revision}-elsewhere` };
        });
        await button(page, "Turn on").click();
        await page.waitForTimeout(2000);
        await shot("the policy changed after it was shown: not turned on");
      },
    },
  ] satisfies Flow[]).map(steady),
};
