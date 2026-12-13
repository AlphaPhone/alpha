// @vitest-environment happy-dom
import { readFileSync } from "node:fs";
import path from "node:path";
import { afterEach, expect, it, vi } from "vitest";
import { Machine as Tabs } from "../gen/app__browser.effect.vibe";
import { Machine as Camera, ready } from "../gen/app__camera.effect.vibe";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Notes } from "../gen/app__notes.effect.vibe";
import browser from "../src/browser/index.tsx";
import camera from "../src/camera/index.tsx";
import home from "../src/home/index.tsx";
import notes from "../src/notes/index.tsx";
import { closeAll, drawn, fill, layOutNativePage, only, open, press, underAct, until } from "./alpha.tsx";
import { clausesOf, seed, seededWorld, shaw, unmetOnPhone } from "./eliza/qa/fixture.ts";
import { unmetAfter } from "./eliza/qa/live.ts";
import { note } from "./fakes/notes.ts";

underAct();
afterEach(closeAll);

function fixture(id: string) {
  const area = id.split(".")[0];
  const file = path.resolve(import.meta.dirname, "../../../packages/cli/src/commands/qa/matrix", `${area}.json`);
  const cases = JSON.parse(readFileSync(file, "utf8")) as { id: string; fixture: string }[];
  const found = cases.find((one) => one.id === id);
  if (!found) throw new Error(id);
  return clausesOf(found.fixture);
}

// spec/app/phone/index.md, "Story: See my recent calls"
it("keeps today's outgoing call in Recents even just after midnight", () => {
  vi.useFakeTimers({ toFake: ["Date"] });
  try {
    vi.setSystemTime(new Date(2026, 11, 1, 0, 0, 10));
    const world = seededWorld();
    const outgoing = world.telephony.calls.find((call) => call.number === shaw.number && call.type === "outgoing");
    expect(outgoing).toMatchObject({ date: new Date(2026, 11, 1).getTime(), seconds: 10 });
  } finally {
    vi.useRealTimers();
  }
});

// spec/app/messages/index.md, "Story: Read a conversation"
it("requires the seeded conversation to still exist before opening its thread", () => {
  const world = seededWorld();
  const thread = fixture("messages.open-thread-shaw");
  expect(unmetOnPhone(world, thread)).toEqual([]);
  world.telephony.texts = world.telephony.texts.filter((text) => text.address !== shaw.number);
  expect(unmetOnPhone(world, thread)).toEqual([thread[0]]);
});

// spec/app/messages/index.md, "Story: Start a new message"
it("checks for a previous conversation even when the phone number is formatted", () => {
  const world = seededWorld();
  const empty = fixture("messages.new-to-number");
  expect(unmetOnPhone(world, empty)).toEqual([]);
  world.telephony.texts.push({ id: 100, address: "+1 (415) 961-1510", box: "inbox", thread: 7, body: "Old", read: true, date: world.now });
  expect(unmetOnPhone(world, empty)).toEqual([empty[0]]);
});

// spec/app/files/index.md, "Story: Browse my storage"
it("requires both internal and removable storage to match the files fixture", () => {
  const world = seededWorld();
  const files = fixture("notes-files.show-documents");
  expect(unmetOnPhone(world, files)).toEqual([]);
  const song = world.files.stored.findIndex((row) => row.path === "song.mp3");
  expect(song).toBeGreaterThanOrEqual(0);
  world.files.stored.splice(song, 1);
  expect(unmetOnPhone(world, files)).toEqual(["an SD card holds song.mp3"]);
});

// spec/app/browser/address.md, "Story: Watch a page load"
it("requires the previous Browser page to finish in the selected tab", async () => {
  const world = seededWorld();
  await seed(world, () => Promise.reject(new Error("No agent calls")), { setup: { browser: "wikipedia-google" }, fixture: "" });
  const url = "https://en.wikipedia.org/wiki/Felines";
  layOutNativePage(new DOMRect(0, 64, 412, 700));
  const { alpha } = await open(world, only("home", "view:Browser"));
  await until(alpha, home.runtime(alpha), Home, (s) => s.tiles.load.status === "Loaded");
  await press("Browser");
  await until(alpha, browser.runtime(alpha), Tabs, (s) => s.hydrated);
  const unmet = (id: string) => unmetAfter(alpha, world, "Browser", fixture(id), () => undefined);
  expect(await unmet("browser.summarize")).toContain("the Wikipedia page of the previous case has finished loading");
  await drawn(async () => {
    await press(/^Edit address/);
    await fill("Address", url);
    const form = document.querySelector<HTMLFormElement>("form[role=search]");
    if (!form) throw new Error("No Browser address form");
    form.requestSubmit();
  });
  await vi.waitFor(async () => expect(await unmet("browser.summarize")).toEqual([]));
  expect(await unmet("browser.see-screen")).toHaveLength(1);
  const page = [...world.browser.tabs.values()].find((tab) => tab.history[tab.at] === url);
  if (!page) throw new Error("No selected Wikipedia tab");
  page.loading = true;
  expect(await unmet("browser.summarize")).toHaveLength(1);
});

// spec/app/camera/index.md, "Story: Frame the shot"
it("checks the live flash and preview before the next Camera prompt", async () => {
  const world = seededWorld();
  const { alpha } = await open(world, only("home", "view:Camera", "notice"));
  await until(alpha, home.runtime(alpha), Home, (s) => s.tiles.load.status === "Loaded");
  await press("Camera");
  const runtime = camera.runtime(alpha);
  await until(alpha, runtime, Camera, ready);
  const beforeOff = () => unmetAfter(alpha, world, "Camera", fixture("camera-photos.flash-off"), () => undefined);
  expect(await beforeOff()).toHaveLength(1);
  await press("Flash on");
  await until(alpha, runtime, Camera, (s) => s.flash && !s.flashAuto);
  await vi.waitFor(() => expect(world.camera.flashes.at(-1)).toBe("on"));
  expect(await beforeOff()).toEqual([]);
  expect(await unmetAfter(alpha, world, "Camera", fixture("camera-photos.lens-back"), () => undefined)).toHaveLength(1);
  await press("Flash off");
  await until(alpha, runtime, Camera, (s) => !s.flash && !s.flashAuto);
  expect(await beforeOff()).toHaveLength(1);
  expect(world.camera.photos).toEqual([]);
});

// spec/app/notes/index.md, "The list holds the owner it shows, the notes and folders it last read with the store's revision, the folder it is narrowed to, and the folder numbers that are gone"
it("does not credit a note in the wrong folder as the fixture for a move", async () => {
  const world = seededWorld();
  world.notes.notes.push(note("qa-note", "test note", "A", world.now));
  const { alpha } = await open(world, only("home", "view:Notes", "notice"));
  await until(alpha, home.runtime(alpha), Home, (s) => s.tiles.load.status === "Loaded");
  await press("Notes");
  await until(alpha, notes.runtime(alpha), Notes, (s) => s.read.status === "Loaded");
  const unmet = (id: string) => unmetAfter(alpha, world, "Notes", fixture(id), () => undefined);
  expect(await unmet("notes-files.create-taco-note")).toEqual([]);
  expect(await unmet("notes-files.move-out-of-folder")).toHaveLength(1);
});
