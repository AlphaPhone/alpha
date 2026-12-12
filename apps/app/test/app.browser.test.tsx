import { Effect } from "effect";
import { afterEach, expect, it, vi } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as CameraMachine } from "../gen/app__camera.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { Machine as Workflows } from "../gen/app__workflows__list.effect.vibe";
import { at, first as firstScreen, mounts } from "../src/areas.ts";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import camera from "../src/camera/index.tsx";
import files from "../src/files/index.tsx";
import { single } from "../src/runtime/single.ts";
import { home } from "../src/shell/shell.vibe";
import { button, closeAll, coverLifted, later, only, open, seen, until } from "./alpha.tsx";
import { withBrowserDownload } from "./browser-download.ts";
import { scheduled as missedMorning } from "./fakes/digests.ts";
import { scene } from "./fakes/scene.ts";
import sample from "../src/sample/index.tsx";
import "../src/main.css";

afterEach(closeAll);

const withSample = [...mounts, at("view:Notes", () => import("../src/sample/index.tsx"))];
const trail = (): unknown => (JSON.parse(localStorage.getItem("alpha/app/shell/index@6") ?? "null") as { trail: unknown } | null)?.trail;

// spec/app/shell/index.md, "Story: Move between Home and the apps"
it("Move between Home and the apps, and find the same place after the page is opened again (spec/app/shell/index.md, \"Story: Move between Home and the apps\")", async () => {
  const world = scene();
  const { alpha, close } = await open(world, withSample);
  await coverLifted(alpha);
  // spec/app/shell/index.md, "Phone and Messages exist only on an Alpha image, and Contacts only where that image admits it"
  await expect.element(page.getByRole("button", { name: "Phone" })).not.toBeInTheDocument();
  // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card": Home, drawn through a layer with no box of its own, is described by its tiles.
  const shellPage = document.querySelector("[data-alpha-shell-page]");
  if (shellPage === null) throw new Error("Home has no shell page");
  const widgets = document.createElement("section");
  widgets.innerHTML = [
    '<div style="display: contents">Visible screen status <button type="button">Visible shortcut</button></div>',
    '<div style="display: contents; visibility: hidden">Hidden screen status <span style="display: contents" role="button" aria-label="Hidden shortcut"></span></div>',
  ].join("");
  shellPage.append(widgets);
  const summary = seeScreen(document);
  widgets.remove();
  const labels = summary?.controls.map(({ control }) => control.label);
  expect(labels).toEqual(expect.arrayContaining(["Notes", "Visible shortcut"]));
  expect(labels).not.toContain("Hidden shortcut");
  expect(summary?.text).toContain("Visible screen status");
  expect(summary?.text).not.toContain("Hidden screen status");
  await page.getByRole("button", { name: "Notes" }).click();
  await expect.element(page.getByRole("heading", { level: 1, name: "Notes" })).toBeVisible();
  await close();
  const reopened = await open(world, withSample);
  await coverLifted(reopened.alpha);
  await expect.element(page.getByRole("heading", { level: 1, name: "Notes" })).toBeVisible();
  // spec/app/shell/index.md, "Back closes one layer: Ask Alpha by a step, then the app on top"
  await page.getByRole("button", { name: "Back" }).click();
  await expect.element(page.getByRole("button", { name: "Notes" })).toBeVisible();
  expect(trail()).toEqual([]);
  expect([await single(), await single()]).toEqual([true, false]);
});

function savedBrowserRecords(records: readonly { id: string; url: string; title: string }[], marks: readonly { url: string; title: string }[] = []): Promise<void> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open("alpha.browser.documents.v1", 1);
    request.onupgradeneeded = () => { request.result.createObjectStore("documents"); };
    request.onerror = () => reject(new Error("Could not open the Browser fixture storage", { cause: request.error }));
    request.onsuccess = () => {
      const db = request.result;
      const write = db.transaction("documents", "readwrite");
      const store = write.objectStore("documents");
      const set = (key: string, value: unknown) => {
        if (value === undefined) store.delete(key);
        else store.put({ revision: "develop-fixture", raw: JSON.stringify({ version: 1, legacy: null, value: JSON.stringify(value) }) }, key);
      };
      set("alpha.browser.session.v1", records.length === 0 ? undefined : { tabs: records, cur: records.at(-1)?.id, history: records.map(({ url }) => url) });
      const addresses = marks.map(({ url }) => url);
      set("alpha.browser.bookmarks.v1", marks.length === 0 ? undefined : addresses);
      set("alpha.browser.bookmark-titles.v1", marks.length === 0 ? undefined : { addresses, titles: marks.map(({ title }) => title) });
      write.oncomplete = () => { db.close(); resolve(); };
      write.onabort = () => { db.close(); reject(new Error("Could not write the Browser fixture storage", { cause: write.error })); };
    };
  });
}

// spec/app/browser/address.md, "A browser frame can be shown for the latest request, with no secure mark"; spec/app/browser/index.md, "Story: Open, pick and close tabs"; spec/app/browser/index.md, "Story: Keep my tabs through a restart"; spec/app/browser/library.md, "Story: Keep bookmarks"
it("Keeps a browser frame while leaving and reopening Browser", async () => {
  const fixture = new URL("/test/fakes/browser-page.html", location.origin);
  expect((await fetch(fixture)).ok).toBe(true);
  const first = { id: "old-tab-a", title: "Saved first", url: new URL("?tab=first", fixture).href };
  const second = { id: "old-tab-b", title: "Saved second", url: new URL("?tab=second", fixture).href };
  const bookmark = { url: "https://archive.example/reference", title: "Saved reference" };
  await savedBrowserRecords([first, second], [bookmark]);
  try {
    const { alpha } = await open(scene(), [...only("home", "view:Browser", "assistant"), firstScreen("view:Files", files)]);
    await coverLifted(alpha);
    await page.getByRole("button", { name: "Browser", exact: true }).click();
    const link = page.getByRole("link", { name: "Open in browser" });
    await expect.element(link).toHaveAttribute("href", second.url);
    const website = link.element().parentElement?.querySelector("iframe");
    if (!website) throw new Error("The restored Browser page is missing");
    const library = async () => {
      await page.getByRole("button", { name: "Menu", exact: true }).click();
      await expect.element(page.getByRole("dialog", { name: "Browser menu" })).toBeVisible();
      expect(website.checkVisibility()).toBe(true);
      website.focus();
      expect(document.activeElement).not.toBe(website);
      await page.getByRole("button", { name: "Library, bookmarks and history" }).click();
    };
    await library();
    await expect.element(page.getByRole("button", { name: /^Saved reference/ })).toBeVisible();
    await page.getByRole("button", { name: "Remove bookmark Saved reference" }).click();
    await expect.element(page.getByRole("status", { name: "No bookmarks" })).toBeVisible();
    await page.getByRole("button", { name: "Back to page" }).click();
    await expect.element(link).toBeVisible();
    website.focus();
    expect(document.activeElement).toBe(website);
    await library();
    await expect.element(page.getByRole("status", { name: "No bookmarks" })).toBeVisible();
    await page.getByRole("button", { name: "Back to page" }).click();
    await page.getByRole("button", { name: /^Tabs\b/ }).click();
    const savedFirst = page.getByRole("button", { name: /^Saved first/ });
    await expect.element(savedFirst).toBeVisible();
    await savedFirst.click();
    await expect.element(link).toHaveAttribute("href", first.url);
    await page.getByRole("button", { name: /^Edit address\b/ }).click();
    const address = page.getByRole("textbox", { name: "Address" });
    await address.fill(fixture.href);
    await userEvent.keyboard("{Enter}");
    await expect.element(link).toHaveAttribute("href", fixture.href);
    const iframe = Array.from(document.querySelectorAll<HTMLIFrameElement>("iframe[title=Website]")).find((frame) => frame.src === fixture.href);
    if (!iframe) throw new Error("the browser frame is missing");
    await expect.poll(() => iframe.contentDocument).toBeNull();

    await alpha.runtime.runPromise(home());
    await expect.element(page.getByRole("button", { name: "Browser", exact: true })).toBeVisible();
    await expect.element(link).not.toBeInTheDocument();
    await page.getByRole("button", { name: "Browser", exact: true }).click();
    await expect.element(link).toBeVisible();
    expect(Array.from(document.querySelectorAll("iframe[title=Website]"))).toContain(iframe);
    await expect.element(page.getByRole("img", { name: "Secure connection" })).not.toBeInTheDocument();

    // spec/app/files/index.md, "Another area opens Files at Downloads: the Download folder of the main volume where the phone has one, else the Downloads category; the owner's own move to the top, a volume or a category ends that walk"
    const file = new File(["Saved from Browser."], `browser-${crypto.randomUUID()}.txt`, { type: "text/plain" });
    await withBrowserDownload(file, async () => {
      await page.getByRole("button", { name: "Menu", exact: true }).click();
      await page.getByRole("button", { name: "Library, bookmarks and history", exact: true }).click();
      await page.getByRole("button", { name: "Downloads", exact: true }).click();
      const openedFiles = page.getByRole("region", { name: "Files", exact: true });
      await expect.element(openedFiles.getByRole("heading", { name: "Download", exact: true })).toBeVisible();
      await expect.element(openedFiles.getByRole("button", { name: file.name, exact: true })).toBeVisible();
      await page.getByRole("button", { name: "Back", exact: true }).click();
      await expect.element(link).toBeVisible();
      expect(Array.from(document.querySelectorAll("iframe[title=Website]"))).toContain(iframe);
    });

    await page.getByRole("button", { name: /^Tabs\b/ }).click();
    await page.getByRole("button", { name: "Close current tab", exact: true }).click();
    await expect.poll(() => iframe.isConnected).toBe(false);
  } finally {
    await closeAll();
    await savedBrowserRecords([]);
  }
}, 120_000);

// spec/app/sample/index.md, "Story: See and dismiss reminders"
it("Moves reminder dismissal focus to Undo", async () => {
  const { alpha } = await open(scene(), [...only("home"), firstScreen("view:Notes", sample)]);
  await coverLifted(alpha);
  await page.getByRole("button", { name: "Notes" }).click();
  // spec/app/sample/index.md, "Undo within the five seconds puts the reminder back"
  await page.getByRole("button", { name: "Dismiss Water the plants" }).click();
  await expect.element(page.getByRole("button", { name: "Undo dismissing “Water the plants”" })).toHaveFocus();
});

// spec/app/shell/index.md, "Ask Alpha rises to typing, a sheet or the full screen"
it("Full Ask Alpha keeps focus off the Home it covers (spec/app/shell/index.md, \"Ask Alpha rises to typing, a sheet or the full screen\")", async () => {
  await page.viewport(844, 390);
  const nativeMatch = window.matchMedia.bind(window);
  const emulatedPointer = nativeMatch("(min-width: 900px)");
  const pointer = vi.spyOn(window, "matchMedia").mockImplementation((query) => query === "(pointer: coarse)" ? emulatedPointer : nativeMatch(query));

  try {
    const { alpha } = await open(scene(), only("home", "assistant"));
    await coverLifted(alpha);
    await expect.element(page.getByRole("button", { name: "Notes" })).toBeVisible();
    const note = button("Notes");
    expect(note).toBeDefined();

    await page.getByRole("button", { name: "Open conversation" }).click();
    await page.getByRole("button", { name: "Expand chat" }).click();
    await expect.element(page.getByRole("button", { name: "Shrink chat" })).toBeVisible();

    const shrink = button("Shrink chat");
    expect(shrink).toBeDefined();
    shrink?.focus();
    note?.focus();
    expect(document.activeElement).toBe(shrink);
    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card": the Home that Ask Alpha covers is still the view in front, described by its tiles.
    expect(seeScreen(document)?.controls.map(({ control }) => control.label)).toContain("Notes");

    await page.viewport(1024, 390);
    await expect.poll(() => {
      note?.focus();
      return document.activeElement === note;
    }).toBe(true);
  } finally {
    pointer.mockRestore();
  }
});


// spec/app/digests/schedules.md, "Story: Run a missed digest"
it("reviews only the newest missed morning digest and retires the offer once accepted", async () => {
  await page.viewport(390, 844);
  const world = scene();
  world.now = Date.now();
  missedMorning(world);
  const { alpha } = await open(world, only("home", "view:Workflows"));
  await coverLifted(alpha);
  await until(alpha, alpha.runtime, Workflows, (state) => state.owner > 0 && state.list.status === "Loaded");
  const action = (name: string) => page.getByRole("button", { name, exact: true });
  await action("Workflows").click();
  await action("Add to Workflows").click();
  await action("Scheduled digest").click();
  await page.getByRole("switch", { name: "Live checks" }).click();
  await expect.element(page.getByRole("list", { name: "Digest results" })).toBeVisible();
  await page.getByRole("list", { name: "Digest schedules" }).getByRole("button").click();
  const offer = action("Run missed digest");
  await expect.element(offer).toHaveAttribute("data-quint", "reviewRunNow");
  await offer.click();
  await expect.element(action("Cancel").getByText("Cancel")).toHaveAttribute("data-quint", "cancelRunNow");
  await action("Cancel").click();
  await expect.element(offer).toBeVisible();
  expect(world.workflows.admissions).toEqual([]);
  await offer.click();
  await expect.element(action("Run now").getByText("Run now")).toHaveAttribute("data-quint", "confirmRunNow");
  await action("Run now").click();
  await expect.poll(() => world.workflows.admissions.map((attempt) => attempt.version)).toEqual(["monthly-statement-v3"]);
  await expect.element(action("Run now")).not.toBeInTheDocument();
  await expect.element(offer).not.toBeInTheDocument();
});

// spec/app/digests/index.md, "Story: Receive results without losing or repeating one"; spec/app/digests/index.md, "Story: Keep digests to their owner and through a restart"
it("Checks for browser briefs only after the owner opts in", async () => {
  await page.viewport(390, 844);
  const world = scene();
  const hosted: NonNullable<typeof world.workflows.hosted> = { entries: [], reads: 0, acknowledgements: [] };
  world.workflows.hosted = hosted;
  const oldConsent = `alpha/workflows/digests/${encodeURIComponent(world.notes.owner)}/visible-checks`;
  localStorage.setItem(oldConsent, "on");
  const { alpha } = await open(world, only("home", "view:Workflows"));
  const home = () => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goHome" })));
  const listing = () => alpha.runtime.runPromise(Effect.flatMap(Workflows, (workflows) => workflows.get()));
  const scheduled = async () => {
    await page.getByRole("button", { name: "Workflows", exact: true }).click();
    await page.getByRole("button", { name: "Add to Workflows" }).click();
    await page.getByRole("button", { name: "Scheduled digest", exact: true }).click();
  };
  const toggle = () => page.getByRole("switch", { name: "Live checks" });

  await until(alpha, alpha.runtime, Workflows, (state) => state.owner > 0 && state.list.status === "Loaded");
  await later(alpha, 60_001);
  expect([hosted.reads, hosted.acknowledgements]).toEqual([0, []]);
  expect(localStorage.getItem(oldConsent)).toBe("on");

  await scheduled();
  await expect.element(page.getByText("No digests yet")).toBeVisible();
  await expect.element(toggle()).not.toBeChecked();
  await toggle().click();
  await expect.element(toggle()).toBeChecked();

  const at = "2026-11-24T07:00:00.000Z";
  hosted.entries.push({ cursor: 1, runId: "retained-brief-1", workflowId: "routine-1", workflowVersionId: "version-1",
    templateVersion: "morning", scheduledAt: at, startedAt: at, completedAt: at, source: {}, status: "finished",
    output: "The morning brief is ready.", error: null });
  await home();
  await expect.element(page.getByText("The morning brief is ready.")).toBeVisible();
  expect(hosted.acknowledgements).toEqual(["retained-brief-1"]);

  await scheduled();
  await expect.element(toggle()).toBeChecked();
  await toggle().click();
  await expect.element(toggle()).not.toBeChecked();
  await expect.element(page.getByRole("list", { name: "Digest results" })).toBeVisible();
  await home();
  const disabledReads = hosted.reads;
  await later(alpha, 60_001);
  expect(hosted.reads).toBe(disabledReads);

  await scheduled();
  await expect.element(page.getByRole("list", { name: "Digest results" })).toBeVisible();
  await toggle().click();
  await expect.element(toggle()).toBeChecked();
  await home();
  const oldOwner = (await listing()).owner;
  world.notes.ownerIdentity = "next-browser-owner";
  await seen(false);
  await seen(true);
  await until(alpha, alpha.runtime, Workflows, (state) => state.owner > oldOwner);
  await expect.element(page.getByText("The morning brief is ready.")).not.toBeInTheDocument();
  const switchedReads = hosted.reads;
  await later(alpha, 60_001);
  expect(hosted.reads).toBe(switchedReads);
  await scheduled();
  await expect.element(toggle()).not.toBeChecked();
}, 120_000);

// spec/app/shell/keyboard.md, "The canvas is landscape when the window is wider than its height without the keyboard; the launcher lays a portrait phone out at 412 points, and a canvas of 760 or more is wide"; spec/app/camera/index.md, "Story: Frame the shot"
it("Keeps Camera in portrait inside the desktop preview frame and switches to landscape on a landscape phone", async () => {
  await page.viewport(1280, 800);
  const { alpha } = await open(scene(), only("home", "view:Camera", "notice"));
  await coverLifted(alpha);
  await page.getByRole("button", { name: "Camera", exact: true }).click();
  await expect.poll(() => document.querySelector("[data-alpha-camera='capture']")).not.toBeNull();
  await Promise.all(document.getAnimations().map((animation) => animation.finished));
  const preview = document.querySelector<HTMLElement>("[data-alpha-desktop-preview]");
  const capture = document.querySelector<HTMLElement>("[data-alpha-camera='capture']");
  const shutter = button("Take photo");
  expect(preview).not.toBeNull();
  expect(shutter).toBeDefined();
  expect(document.documentElement.hasAttribute("data-alpha-landscape")).toBe(false);
  const frameBox = preview!.getBoundingClientRect();
  const captureBox = capture!.getBoundingClientRect();
  const shutterBox = shutter!.getBoundingClientRect();
  expect(captureBox.width).toBeGreaterThan(captureBox.height);
  expect(Math.abs((shutterBox.left + shutterBox.width / 2) - (frameBox.left + frameBox.width / 2))).toBeLessThanOrEqual(2);
  await closeAll();

  await page.viewport(915, 412);
  const phone = await open({ ...scene(), phone: true }, only("home", "view:Camera", "notice"));
  const cameraRuntime = camera.runtime(phone.alpha);
  await coverLifted(phone.alpha);
  await expect.poll(() => document.documentElement.hasAttribute("data-alpha-landscape")).toBe(true);
  await page.getByRole("button", { name: "Camera", exact: true }).click();
  await until(phone.alpha, cameraRuntime, CameraMachine, (state) => state.phase === "Ready");
  await Promise.all(document.getAnimations().map((animation) => animation.finished));
  const landscapeFrame = document.querySelector<HTMLElement>("main")!.getBoundingClientRect();
  const landscapeCapture = document.querySelector<HTMLElement>("[data-alpha-camera='capture']")!.getBoundingClientRect();
  const landscapeModes = document.querySelector<HTMLElement>("[data-alpha-camera='modes']")!.getBoundingClientRect();
  expect(landscapeCapture.height).toBeGreaterThan(landscapeCapture.width);
  expect(Math.abs(landscapeCapture.right - landscapeFrame.right)).toBeLessThanOrEqual(2);
  expect(landscapeModes.right).toBeLessThanOrEqual(landscapeCapture.left + 2);
});
