import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it } from "vitest";
import { page, userEvent } from "vitest/browser";
import { type MapCamera, MapView, type MapViewProps } from "../src/index.ts";
import "../styles.css";

interface Held {
  readonly z: number;
  readonly answer: (bytes: Uint8Array) => void;
}

/** Each zoom's tiles in one pure channel: the coarsest red, the coarse green, the sharp blue. */
const channels: Record<number, readonly [number, number, number]> = { 3: [255, 0, 0], 4: [0, 255, 0], 5: [0, 0, 255] };
const sharpZoom = 5;

async function solidTile([red, green, blue]: readonly [number, number, number]): Promise<Uint8Array> {
  const canvas = new OffscreenCanvas(512, 512);
  const drawing = canvas.getContext("2d");
  if (drawing === null) throw new Error("no 2D canvas");
  const pixels = new Uint8ClampedArray(512 * 512 * 4);
  for (let at = 0; at < pixels.length; at += 4) pixels.set([red, green, blue, 255], at);
  drawing.putImageData(new ImageData(pixels, 512, 512), 0, 0);
  return new Uint8Array(await (await canvas.convertToBlob({ type: "image/png" })).arrayBuffer());
}

/** The share of the map's pixels the sharp layer's blue covers, the coarse layers' red and green, and neither: bare land. */
async function shares(element: HTMLElement): Promise<{ bare: number; coarse: number; sharp: number }> {
  const shot = await page.screenshot({ element, save: false });
  const picture = new Image();
  picture.src = `data:image/png;base64,${shot}`;
  await picture.decode();
  const canvas = new OffscreenCanvas(picture.width, picture.height);
  const drawing = canvas.getContext("2d");
  if (drawing === null) throw new Error("no 2D canvas");
  drawing.drawImage(picture, 0, 0);
  const { data } = drawing.getImageData(0, 0, picture.width, picture.height);
  let bare = 0;
  let coarse = 0;
  let sharp = 0;
  for (let at = 0; at < data.length; at += 4) {
    const [r, g, b] = [data[at] ?? 0, data[at + 1] ?? 0, data[at + 2] ?? 0];
    if (b > 200 && r < 60 && g < 60) sharp += 1;
    else if ((r > 200 && g < 60 && b < 60) || (g > 200 && r < 60 && b < 60)) coarse += 1;
    else bare += 1;
  }
  const all = data.length / 4;
  return { bare: bare / all, coarse: coarse / all, sharp: sharp / all };
}

let unmount: (() => void) | undefined;
afterEach(() => unmount?.());

describe('Pan (spec/app/maps/credits.md, "Under the provider\'s map lies the same map one zoom coarser, so a part still loading shows coarser instead of blank")', () => {
  it("shows the coarse map while sharp tiles load", async ({ annotate }) => {
    const held: Held[] = [];
    const tile = (z: number) => new Promise<Uint8Array>((answer) => { held.push({ z, answer }); });
    const release = async (zooms: readonly number[]) => {
      const ready = held.filter((one) => zooms.includes(one.z));
      for (const one of ready) one.answer(await solidTile(channels[one.z] ?? [0, 0, 0]));
      held.splice(0, held.length, ...held.filter((one) => !ready.includes(one)));
      return ready.length;
    };
    const host = document.createElement("div");
    host.style.cssText = "width:412px;height:915px;position:relative";
    const sized = document.createElement("style");
    sized.textContent = "[role=application]{width:412px;height:915px}";
    document.head.append(sized);
    document.body.append(host);
    const root = createRoot(host);
    unmount = () => { act(() => root.unmount()); host.remove(); sized.remove(); };
    const props = (camera: MapCamera): MapViewProps => ({
      label: "Map", surface: 1, pins: [], camera, compass: () => false, zoomControls: false, className: "h-full rounded-none",
      opening: { at: { lat: 0, lng: 0 }, zoom: 4 },
      style: { kind: "raster", tileSize: 256, minZoom: 0, maxZoom: 10, coarseMaxZoom: 9, coarsestMaxZoom: 8, tile: (z) => tile(z) },
      onReady: () => undefined, onTrouble: () => undefined, onPin: () => undefined, onPress: () => undefined, onPressMove: () => undefined,
      onPressEnd: () => undefined, onSettled: () => undefined,
    });
    act(() => { root.render(createElement(MapView, props({ kind: "keep" }))); });

    await expect.poll(() => held.length, { timeout: 10_000 }).toBeGreaterThan(0);
    await expect.poll(async () => { await release([3, 4, 5]); return (await shares(host)).sharp; }, { timeout: 10_000 }).toBeGreaterThan(0.95);
    const floor = (await shares(host)).bare;

    act(() => { root.render(createElement(MapView, props({ kind: "centre", key: "east", at: { lat: 0, lng: 15 }, zoom: 4 }))); });
    await expect.poll(() => held.filter((one) => one.z === sharpZoom).length, { timeout: 10_000 }).toBeGreaterThan(0);
    const atOnce = await shares(host);
    const coarseAsked = await release([3, 4]);
    await expect.poll(async () => { await release([3, 4]); return (await shares(host)).bare; }, { timeout: 10_000 }).toBeLessThan(floor + 0.01);
    const coarseIn = await shares(host);
    const sharpOut = held.filter((one) => one.z === sharpZoom).length;
    await expect.poll(async () => { await release([3, 4, 5]); return (await shares(host)).sharp; }, { timeout: 10_000 }).toBeGreaterThan(0.95);

    act(() => { root.render(createElement(MapView, props({ kind: "centre", key: "far", at: { lat: 0, lng: 90 }, zoom: 4 }))); });
    await expect.poll(() => held.filter((one) => one.z === sharpZoom).length, { timeout: 10_000 }).toBeGreaterThan(0);
    const farAtOnce = await shares(host);
    const farCoarseAsked = await release([3, 4]);
    await expect.poll(async () => { await release([3, 4]); return (await shares(host)).bare; }, { timeout: 10_000 }).toBeLessThan(floor + 0.01);
    const farCoarseIn = await shares(host);
    const farSharpOut = held.filter((one) => one.z === sharpZoom).length;

    const percent = (share: number) => `${(share * 100).toFixed(1)}%`;
    await annotate(`a far pan, before any tile answered: bare ${percent(farAtOnce.bare - floor)}; once ${farCoarseAsked} coarse tiles answered with ${farSharpOut} sharp tiles still out: bare ${percent(farCoarseIn.bare - floor)}, coarse ${percent(farCoarseIn.coarse)}, sharp ${percent(farCoarseIn.sharp)}`);
    await annotate(`after the pan, before any tile answered: bare ${percent(atOnce.bare - floor)}, coarse ${percent(atOnce.coarse)}, sharp ${percent(atOnce.sharp)}; once ${coarseAsked} coarse tiles answered with ${sharpOut} sharp tiles still out: bare ${percent(coarseIn.bare - floor)}, coarse ${percent(coarseIn.coarse)}, sharp ${percent(coarseIn.sharp)}`);
    expect([atOnce.sharp < 0.95, coarseIn.bare < floor + 0.01, farAtOnce.bare > floor + 0.5, farCoarseIn.bare < floor + 0.01, farCoarseIn.sharp < 0.05]).toEqual([true, true, true, true, true]);
  });
});

describe('Moving map (spec/app/maps/credits.md, "By the owner\'s choice, the map asks ahead for the tiles it is about to show")', () => {
  it("asks a ring around the resting map, ahead east while it moves east, and a ring around it turned", async ({ annotate }) => {
    const asked: Array<{ z: number; x: number; y: number }> = [];
    let settledZoom = 4;
    const answer = solidTile(channels[5] ?? [0, 0, 255]);
    const host = document.createElement("div");
    host.style.cssText = "width:412px;height:915px;position:relative";
    const sized = document.createElement("style");
    sized.textContent = "[role=application]{width:412px;height:915px}";
    document.head.append(sized);
    document.body.append(host);
    const root = createRoot(host);
    unmount = () => { act(() => root.unmount()); host.remove(); sized.remove(); };
    const props = (camera: MapCamera): MapViewProps => ({
      label: "Map", surface: 1, pins: [], camera, compass: () => false, zoomControls: false, className: "h-full rounded-none",
      opening: { at: { lat: 0, lng: 0 }, zoom: 4 },
      style: {
        kind: "raster", tileSize: 256, minZoom: 0, maxZoom: 10, coarseMaxZoom: 9, coarsestMaxZoom: 8, tile: () => answer,
        ahead: { frames: 20, limit: 8, ring: 1, tile: (z, x, y) => { asked.push({ z, x, y }); } },
      },
      onReady: () => undefined, onTrouble: () => undefined, onPin: () => undefined, onPress: () => undefined, onPressMove: () => undefined,
      onPressEnd: () => undefined, onSettled: ({ zoom }) => { settledZoom = zoom; },
    });
    act(() => { root.render(createElement(MapView, props({ kind: "keep" }))); });
    await expect.poll(async () => (await shares(host)).sharp, { timeout: 10_000 }).toBeGreaterThan(0.95);
    await expect.poll(() => asked.length, { timeout: 10_000 }).toBeGreaterThan(0);
    const ring = asked.splice(0);
    const columns = (tiles: ReadonlyArray<{ x: number }>) => [...new Set(tiles.map((one) => one.x))].sort((a, b) => a - b);
    const startColumn = 2 ** sharpZoom / 2;
    act(() => { root.render(createElement(MapView, props({ kind: "follow", key: "east", at: { lat: 0, lng: 20 } }))); });
    await expect.poll(() => asked.length, { timeout: 10_000 }).toBeGreaterThan(0);
    const moving = asked.slice();
    await annotate(`asked around the resting map: ${ring.length} tiles, columns ${columns(ring).join(",")}; asked ahead while moving east: ${moving.length} tiles, columns ${columns(moving).join(",")} (the view began around column ${startColumn})`);
    const keys = [...ring, ...moving].map((one) => `${one.z}/${one.x}/${one.y}`);
    expect([ring.some((one) => one.x < startColumn - 1), ring.some((one) => one.x > startColumn), moving.every((one) => one.z >= sharpZoom - 1 && one.x >= startColumn), new Set(keys).size === keys.length]).toEqual([true, true, true, true]);

    await expect.poll(() => settledZoom, { timeout: 10_000 }).toBeGreaterThan(4);
    const beforeZoomOut = settledZoom;
    const canvas = host.querySelector("canvas");
    if (canvas === null) throw new Error("the map did not mount");
    const bounds = canvas.getBoundingClientRect();
    canvas.dispatchEvent(new WheelEvent("wheel", {
      bubbles: true, cancelable: true, deltaY: 4_000,
      clientX: bounds.left + bounds.width / 2, clientY: bounds.top + bounds.height / 2,
    }));
    await expect.poll(() => settledZoom, { timeout: 10_000 }).toBeLessThan(beforeZoomOut);

    let seen = -1;
    await expect.poll(() => { const still = seen === asked.length; seen = asked.length; return still; }, { timeout: 10_000, interval: 500 }).toBe(true);
    const beforeTurn = asked.length;
    canvas.focus();
    await userEvent.keyboard("{Shift>}{ArrowRight}{ArrowRight}{ArrowRight}{/Shift}");
    await expect.poll(() => asked.length, { timeout: 10_000 }).toBeGreaterThan(beforeTurn);
    const turned = asked.slice(beforeTurn);
    await annotate(`asked around the map turned 45 degrees at rest: ${turned.length} tiles`);
    expect(new Set(asked.map((one) => `${one.z}/${one.x}/${one.y}`)).size).toBe(asked.length);
  });
});
