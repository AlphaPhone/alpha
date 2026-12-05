import { crc32, deflateSync } from "node:zlib";
import type { Page } from "playwright";
import { account } from "../../fakes/cloud.ts";
import { cloudPlace, cloudRoute, gallery, harbour } from "../../fakes/maps.ts";
import type { Scene } from "../../fakes/scene.ts";
import { alsoPending, textReview } from "../../fakes/text-review.ts";
import type { AreaFlows, Capture, Json, PhoneWorld } from "../flow.ts";

const start = { latitude: 43.73, longitude: 7.42 };

/** A button of the page by its whole name. */
const button = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" }).first();

/** A place listed in Maps' sheet, by the name its row shows. */
const listed = (page: Page, name: string) => page.getByText(name, { exact: true }).first();

/** Maps' search field. */
const field = (page: Page) => page.locator('input[aria-label="Search Maps"]');

/** The map drawn, or told as one that cannot be: its credits, or Retry, are offered only then. A map that is neither within half a minute is left as it is. */
async function mapSettled(page: Page) {
  await button(page, "Map credits").or(button(page, "Google Maps")).or(button(page, "Retry map")).first().waitFor({ timeout: 30_000 }).catch(() => undefined);
  await page.waitForTimeout(1500);
}

/** Maps opened from Home, once its provider answered and its map settled. */
async function openMaps({ open, page }: Capture) {
  page.setDefaultTimeout(90_000);
  await open("Maps");
  await page.getByRole("region", { name: "Maps" }).waitFor();
  await mapSettled(page);
}

/** `query` typed into Search and sent with Enter. */
async function search(page: Page, query: string) {
  await field(page).click();
  await field(page).fill(query);
  await field(page).press("Enter");
}

/** Harbour Cafe found and open on its card. */
async function cafe(page: Page) {
  await search(page, "harbour");
  await listed(page, "Harbour Cafe").click();
  await page.getByRole("heading", { name: "Harbour Cafe" }).waitFor();
}

/** The phone moves to `[latitude, longitude, accuracy, age in ms]`, and its watches hear it. */
function moved(world: PhoneWorld, argument: Json) {
  const [latitude, longitude, accuracy, age] = argument as [number, number, number, number];
  world.maps.here = { latitude, longitude, accuracy };
  for (const told of world.maps.listeners) told({ coords: { latitude, longitude, accuracy, timestamp: Date.now() - age }, cached: false });
}

/** The one route from the phone to Harbour Cafe, of three turns: Alpha asks for no alternatives, so eliza's cloud answers one (`cloud-worker` providers/maps.vibe, `computeAlternativeRoutes`, and maps-osm.vibe, `count`). */
function oneRoute(world: Capture["world"]) {
  world.maps.routes = [cloudRoute("fast", start, harbour.coordinate, 600, 3)];
}

/** The same way as `oneRoute`, in `minutes`, as a walk or a ride of it takes. */
function inMinutes(world: Capture["world"], minutes: number) {
  world.maps.routes = [{ ...cloudRoute("slower", start, harbour.coordinate, 600, 3), durationSeconds: minutes * 60 }];
}

/** A refusal of eliza's cloud, as `refusalBody` of `cloud-worker` http/refusal.vibe puts it. */
function refusal(status: number, error: string, errorDescription: string, more: { readonly resetsAt?: number } = {}) {
  return { status, json: { error, errorDescription, retryable: status === 429 || status === 503, ...more } };
}

/** Cloud's answer while the provider behind Maps does not answer it. */
const unavailable = refusal(503, "provider_unavailable", "Provider unavailable.");

/** How many routes Cloud was asked for so far. */
const routesAsked = (world: Scene) => world.maps.asked.filter(({ path }) => path === "/api/v1/maps/routes").length;

/** Cloud's next search answered with a wait of two minutes, which a search for a starting point meets. */
async function waitNamed({ page, world }: Capture) {
  world.maps.limited = 120;
  const origin = page.locator('input[aria-label="Starting point"]');
  await origin.fill("gallery");
  await origin.press("Enter");
  await page.getByText(/Maps request limit reached/).first().waitFor();
  await page.waitForTimeout(800);
}

/** Coordinates typed into Search, which drop a pin on its card. */
async function pinned(page: Page) {
  await search(page, "43.7401, 7.4262");
  await page.getByRole("heading", { name: "Dropped pin" }).waitFor();
  await page.waitForTimeout(800);
}

/** On Harbour Cafe's directions, with Start offered. */
async function directions(page: Page) {
  await cafe(page);
  await button(page, "Directions").click();
  await button(page, "Start").waitFor();
}

/** The map's own surface, under the sheets. */
async function mapBox(page: Page) {
  const box = await page.getByRole("region", { name: "Maps" }).boundingBox();
  if (box === null) throw new Error("Maps is not drawn");
  return box;
}

/** Two fingers on the map turn it by `degrees`, as a touchscreen sends them. */
async function twist(page: Page, degrees: number) {
  const box = await mapBox(page);
  const [x, y] = [box.x + box.width / 2, box.y + box.height * 0.3];
  const fingers = (turn: number) => [0, Math.PI].map((side, id) => ({ x: x + 70 * Math.cos(side + turn), y: y + 70 * Math.sin(side + turn), id }));
  const touch = await page.context().newCDPSession(page);
  await touch.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: fingers(0) });
  for (let step = 1; step <= 10; step += 1) await touch.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: fingers(degrees * Math.PI / 180 * step / 10) });
  await touch.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
  await touch.detach();
  await page.waitForTimeout(1500);
}

/** Two fingers side by side drag up the map by `pixels`, which tilts it, as a touchscreen sends them. */
async function tilt(page: Page, pixels: number) {
  const box = await mapBox(page);
  const [x, y] = [box.x + box.width / 2, box.y + box.height * 0.5];
  const fingers = (up: number) => [-50, 50].map((apart, id) => ({ x: x + apart, y: y - up, id }));
  const touch = await page.context().newCDPSession(page);
  await touch.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: fingers(0) });
  for (let step = 1; step <= 10; step += 1) await touch.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: fingers(pixels * step / 10) });
  await touch.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
  await touch.detach();
  await page.waitForTimeout(1500);
}

/** The page is hidden or shown again, as Android's WebView tells it when the phone locks or another app covers Alpha, and back. */
async function hidden(page: Page, now: boolean) {
  await page.evaluate((away) => {
    Object.defineProperty(document, "visibilityState", { configurable: true, get: () => (away ? "hidden" : "visible") });
    document.dispatchEvent(new Event("visibilitychange"));
  }, now);
  await page.waitForTimeout(1500);
}

/** The owner taps guidance's ongoing notification: the phone keeps that it was tapped, and its host tells the page. */
function notificationTapped(world: PhoneWorld) {
  world.maps.guidance.opened = true;
  window.dispatchEvent(new Event("alpha:maps-open"));
}

/** The phone's Home forgets a tap on the notification that was not yet read, as Alpha's activity does for Android's Home intent (`MainActivity.java`, `captureNavigationOpen`). */
function homePressed(world: PhoneWorld) {
  world.maps.guidance.opened = false;
}

/** Throws unless the phone's guidance service, and its notification, run exactly as `argument` says. */
function servicing(world: PhoneWorld, argument: Json) {
  if ((world.maps.guidance.session !== undefined) !== argument) throw new Error(`The guidance service is ${String(world.maps.guidance.session)}`);
}

/** Android's WebView has no share sheet of its own (`navigator.share`), so what Maps shares is copied; here it is pasted where the owner can read it. */
async function pasted(page: Page) {
  const open = button(page, "Type");
  await (await open.isVisible() ? open : button(page, "Open conversation")).click();
  const box = page.getByRole("textbox", { name: /Message Alpha|Ask Alpha/ }).first();
  await box.click();
  await page.keyboard.press("ControlOrMeta+v");
  await page.waitForTimeout(1200);
}

/** The conversation, opened over what is showing, with `words` sent in it. */
async function say(page: Page, words: string) {
  const open = button(page, "Open conversation");
  if (await open.isVisible()) await open.click();
  const box = page.getByRole("textbox", { name: /Message Alpha|Ask Alpha/ }).first();
  await box.waitFor();
  await page.waitForTimeout(1500);
  await box.click();
  await box.fill(words);
  await box.press("Enter");
}

/**
 * The agent's next turn asks to read the place or route Maps told it of, as eliza grounds `maps_read_selected` on the turn's own observation. It is
 * bound to no message, as eliza leaves every operation of its surfaces family on a turn that asks no direct request of it (`agent-host/src/device-actions/proposal/family.vibe`).
 */
function readAsked(world: Scene) {
  const review = textReview(world.notes.owner, "settled-before", { type: "camera_capture_photo" });
  review.proposal.state = "done";
  review.proposal.expiresAt = new Date(Date.now() + 3_600_000).toISOString();
  review.extraCapabilities.push("maps.selected-read.v1");
  world.telephony.textReview = review;
  world.ask.nextReplyChunks = ["I can look at what Maps shows, if you let me."];
  world.ask.nextActions = (metadata) => {
    const seen = /"selectedObject":(\{[^}]*\})/.exec(JSON.stringify(metadata))?.[1];
    if (seen === undefined) throw new Error(`Maps told the agent of nothing: ${JSON.stringify(metadata)}`);
    const { kind, id, revision } = JSON.parse(seen) as { kind: "map-place" | "map-route"; id: string; revision: string };
    alsoPending(review, "maps-read", { type: "maps_read_selected", target: { kind, id, revision } });
    return [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: "maps-read", state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
  };
}

/** The agent asked, over what Maps shows, to read it: its review stands in the conversation. */
async function askedToRead(page: Page) {
  await say(page, "What am I looking at?");
  await page.getByText("I can look at what Maps shows, if you let me.").first().waitFor({ timeout: 60_000 });
  await page.waitForTimeout(2500);
}

/** The attribution of eliza's open provider (`osmAttribution`, `cloud-worker` providers/maps-osm.vibe). */
const osmCredit = "© OpenStreetMap contributors (ODbL). Search: Nominatim. Routing: GraphHopper.";

/** A place as a card of eliza's Maps plugin names it (`cardPlace`, plugin-maps/src/plugin.vibe). */
const carded = (place: typeof harbour) => ({ name: place.name, latitude: place.coordinate.latitude, longitude: place.coordinate.longitude, provider: "osm", providerPlaceId: place.id, formattedAddress: place.address, categories: [] });

/** The agent's next reply: `words`, then the Maps card its action put under them. */
function repliesWith(world: Scene, words: string, card: Json) {
  world.ask.nextReplyChunks = [`${words}\n\n[MAPSCARD]\n${JSON.stringify(card)}\n[/MAPSCARD]`];
}

/** Places for "harbour", as the agent's reply shows them. */
function placesCard(world: Scene) {
  repliesWith(world, "Here are two places by the harbour.", { kind: "places", query: "harbour", places: [carded(harbour), carded(gallery)] as Json, nextCursor: null, attribution: osmCredit });
}

/** Cloud answers `path` after `ms`, as a slow network does. */
async function slow(page: Page, path: string, ms: number) {
  await page.route(`**${path}`, async (route) => {
    await page.waitForTimeout(ms);
    await route.continue().catch(() => undefined);
  });
}

/** Cloud never answers what is asked of `path` while it is held, and answers what is asked afterwards. */
async function stuck(page: Page, path: string) {
  let held = false;
  await page.route(`**${path}`, async (route) => {
    if (held) return;
    await route.continue().catch(() => undefined);
  });
  return { hold: (now: boolean) => { held = now; } };
}

/** A 256-pixel PNG tile of a light grid, so a raster map visibly draws and moves, tinted from warm at zoom 0 to cool at zoom 22 so a shot tells the zoom it was drawn at. */
function gridTile(zoom: number) {
  const side = 256;
  const cool = Math.min(1, Math.max(0, zoom / 22));
  const ground = [244 - 48 * cool, 228 - 6 * cool, 200 + 44 * cool];
  const pixel = (x: number, y: number) => (x % 64 === 0 || y % 64 === 0 ? ground.map((channel) => channel - 44) : ground);
  const rows = Buffer.from(Array.from({ length: side }, (_, y) => [0, ...Array.from({ length: side }, (_, x) => pixel(x, y)).flat()]).flat());
  const chunk = (type: string, data: Buffer) => {
    const body = Buffer.concat([Buffer.from(type, "ascii"), data]);
    const size = Buffer.alloc(4);
    size.writeUInt32BE(data.length);
    const check = Buffer.alloc(4);
    check.writeUInt32BE(crc32(body));
    return Buffer.concat([size, body, check]);
  };
  const header = Buffer.alloc(13);
  header.writeUInt32BE(side, 0);
  header.writeUInt32BE(side, 4);
  header.set([8, 2, 0, 0, 0], 8);
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk("IHDR", header), chunk("IDAT", deflateSync(rows)), chunk("IEND", Buffer.alloc(0))]);
}

/** Cloud's tiles answered as images a map can draw, where the fake answers bytes no image decodes; each zoom asked is added to the set returned. */
async function drawableTiles(page: Page) {
  const zooms = new Set<number>();
  const tiles = new Map<number, Buffer>();
  await page.route(/\/api\/v1\/maps\/tiles\/\d+\/\d+\/\d+$/, (route) => {
    const zoom = Number(/tiles\/(\d+)\//.exec(route.request().url())?.[1] ?? 0);
    zooms.add(zoom);
    const tile = tiles.get(zoom) ?? gridTile(zoom);
    tiles.set(zoom, tile);
    return route.fulfill({ body: tile, contentType: "image/png" });
  });
  return zooms;
}

/** Google behind Cloud, whose map is the account's own: the one provider of eliza's that has tiles (`describeMaps`, `cloud-worker` providers/maps.vibe), which the fake fills in. */
function onGoogle(world: Capture["world"]) {
  if (!world.maps.coverage.available) return;
  world.maps.coverage = {
    ...world.maps.coverage, providerId: "google",
    tiles: { urlTemplate: "/api/v1/maps/tiles/{z}/{x}/{y}", mapType: "roadmap", minZoom: 0, maxZoom: 22, tileSize: 256, attribution: "Map data © Google" },
  };
}

export const maps: AreaFlows = {
  area: "maps",
  flows: [
    {
      id: "map",
      title: "The map, its credits and its modes",
      stories: [
        'spec/app/maps/connection.md, "Story: See the map"',
        'spec/app/maps/credits.md, "Story: See the map for what I am looking at"',
        'spec/app/maps/credits.md, "Story: Show the right copyright for the map I am looking at"',
        'spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"',
        'spec/app/maps/index.md, "Story: Move between the screen\'s modes"',
      ],
      async run(capture) {
        const { page, shot, press } = capture;
        await openMaps(capture);
        await shot("the map on opening");
        if (await button(page, "Retry map").isVisible()) {
          await button(page, "Retry map").click();
          await shot("the map drawn again after Retry");
        }
        const credits = button(page, "Map credits");
        if (await credits.isVisible()) {
          await credits.click();
          await shot("map credits open");
          await press("back");
        }
        const map = page.getByRole("region", { name: "Maps" });
        const box = await map.boundingBox();
        if (box !== null) {
          await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
          await page.mouse.wheel(0, -1200);
          await page.waitForTimeout(1200);
          await shot("the map zoomed in by the wheel");
        }
        await twist(page, 50);
        await shot("the map turned: the compass shows");
        await button(page, "Turn map north up").click();
        await page.waitForTimeout(1200);
        await shot("north up again: no compass");
        await field(page).click();
        await shot("search open over the map");
        await cafe(page);
        await shot("a place on its card");
        await button(page, "Directions").click();
        await button(page, "Start").waitFor();
        await shot("directions");
        await press("back");
        await shot("Back: the place again");
        await press("back");
        await shot("Back: the search again");
        await press("back");
        await shot("Back: the bare map");
      },
    },
    {
      id: "search",
      title: "Search for a place: as I type, in flight, none found, failed, recent",
      stories: ['spec/app/maps/index.md, "Story: Search for a place"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await page.clock.install();
        await openMaps(capture);
        await field(page).click();
        const now = await page.evaluate(() => Date.now());
        await page.clock.pauseAt(now + 15_000);
        await field(page).fill("gall");
        await shot("typing, before the pause");
        await page.clock.resume();
        await field(page).fill("gallery");
        await button(page, "Harbour Gallery").waitFor();
        await shot("one result after a pause");
        await slow(page, "/api/v1/maps/places/search", 5000);
        await field(page).fill("harbour");
        await field(page).press("Enter");
        await page.waitForTimeout(1200);
        await shot("a search in flight");
        await button(page, "Harbour Cafe").waitFor({ timeout: 15_000 });
        await page.unroute("**/api/v1/maps/places/search");
        await shot("two results after Enter");
        await field(page).fill("zanzibar");
        await field(page).press("Enter");
        await page.waitForTimeout(1500);
        await shot("a search that finds nothing");
        await page.route("**/api/v1/maps/places/search", (route) => route.fulfill(unavailable));
        await field(page).fill("museum");
        await field(page).press("Enter");
        await page.waitForTimeout(2000);
        await shot("a search that failed");
        await page.unroute("**/api/v1/maps/places/search");
        await field(page).fill("");
        await page.waitForTimeout(800);
        await shot("recent searches");
        await button(page, "Clear recent searches").click();
        await page.waitForTimeout(800);
        await shot("recent searches cleared");
        await press("back");
        await page.waitForTimeout(800);
        const box = await mapBox(page);
        await page.mouse.click(box.x + box.width / 2, box.y + box.height * 0.3, { button: "right" });
        await page.getByRole("heading", { name: "Dropped pin" }).waitFor();
        await shot("a secondary click drops a pin");
      },
    },
    {
      id: "place",
      title: "Look at a place: details, share, save, rename, forget",
      stories: [
        'spec/app/maps/index.md, "Story: Look at a place"',
        'spec/app/maps/places.md, "Story: Keep my saved places"',
        'spec/app/maps/places.md, "Story: Keep only what identifies a saved place"',
      ],
      async run(capture) {
        const { page, shot, press } = capture;
        await openMaps(capture);
        await cafe(page);
        await page.waitForTimeout(1000);
        await shot("Harbour Cafe with its details");
        const sheet = button(page, "Resize place sheet");
        if (await sheet.isVisible()) {
          await sheet.click();
          await shot("the place sheet raised");
        }
        if (await button(page, "Copy phone number").isVisible()) {
          await button(page, "Copy phone number").click();
          await shot("number copied");
        }
        await button(page, "Share").click();
        await shot("the share panel");
        await press("back");
        await button(page, "Save").click();
        await page.getByText("Place saved on this device.").waitFor();
        await shot("place saved");
        await button(page, "Close place").click();
        await press("back");
        await page.waitForTimeout(800);
        await shot("the saved place as a chip on the map");
        await listed(page, "Harbour Cafe").click();
        await shot("the saved place opened from its chip");
        await button(page, "Rename place").click();
        await page.locator('input[aria-label="Place name"]').fill("Morning coffee");
        await shot("renaming the saved place");
        await button(page, "Apply place name").click();
        await page.waitForTimeout(800);
        await shot("renamed");
        await button(page, "Remove from saved").click();
        await page.waitForTimeout(800);
        await shot("forgotten");
        await button(page, "Close place").click();
        if (!(await field(page).isVisible())) await openMaps(capture);
        await search(page, "43.7401, 7.4262");
        await page.getByRole("heading", { name: "Dropped pin" }).waitFor();
        await shot("coordinates drop a pin");
        await button(page, "Rename place").click();
        await page.locator('input[aria-label="Place name"]').fill("Quay");
        await button(page, "Apply place name").click();
        await shot("the pin named, not yet saved");
        await button(page, "Save").click();
        await page.waitForTimeout(800);
        await shot("the named pin saved");
        await button(page, "Close place").click();
        if (!(await field(page).isVisible())) await openMaps(capture);
        await search(page, "86.5, 2.2945");
        await page.getByRole("heading", { name: "Dropped pin" }).waitFor();
        await shot("a pin outside the provider's coverage");
        await button(page, "Open in another app").click();
        await page.waitForTimeout(800);
        await shot("handed to another maps app");
      },
    },
    {
      id: "place-details",
      title: "A place's details on their way, and a number that cannot be copied",
      stories: ['spec/app/maps/index.md, "Story: Look at a place"'],
      phone: (world) => {
        world.settings.refusesCopy = true;
      },
      async run(capture) {
        const { page, shot } = capture;
        const details = await stuck(page, "/api/v1/maps/places/details");
        await openMaps(capture);
        details.hold(true);
        await search(page, "harbour");
        await listed(page, "Harbour Cafe").click();
        await page.getByRole("heading", { name: "Harbour Cafe" }).waitFor();
        await page.waitForTimeout(600);
        await shot("the place before its details arrive");
        await button(page, "Close place").click();
        await listed(page, "Harbour Gallery").click();
        await page.waitForTimeout(600);
        await shot("another place: the first one's details dropped");
        details.hold(false);
        await button(page, "Close place").click();
        await listed(page, "Harbour Cafe").click();
        await button(page, "Directions").waitFor();
        await button(page, "Copy phone number").click();
        await page.waitForTimeout(600);
        await shot("Android refused the copy: the page clipboard took the number");
      },
    },
    {
      id: "saved-full",
      title: "Saved places: a full list, and one Alpha cannot read",
      stories: ['spec/app/maps/places.md, "Story: Keep my saved places"', 'spec/app/maps/index.md, "Story: Look at a place"'],
      phone: () => {
        localStorage.setItem("alpha/maps/saved@1", JSON.stringify(Array.from({ length: 200 }, (_, index) => ({
          name: index === 0 ? "A saved place with a very long name that goes on past the edge of the chip" : `Place ${String(index + 1)}`,
          spot: { name: `Place ${String(index + 1)}`, category: "", at: { lat: 43_731_000 + index * 100, lng: 7_421_000 }, providerId: "", id: "", google: false },
        }))));
      },
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await shot("two hundred saved places as chips");
        await search(page, "43.5, 7.5");
        await page.getByRole("heading", { name: "Dropped pin" }).waitFor();
        await shot("a full list offers no Save");
      },
    },
    {
      id: "saved-unreadable",
      title: "A saved list Alpha cannot read is never written over",
      stories: ['spec/app/maps/places.md, "Story: Keep my saved places"'],
      phone: () => {
        localStorage.setItem("alpha/maps/saved@1", "{not json");
      },
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await shot("saved places could not be read");
        await search(page, "43.7401, 7.4262");
        await page.getByRole("heading", { name: "Dropped pin" }).waitFor();
        await shot("a pin with no Save");
      },
    },
    {
      id: "saved-previous",
      title: "A phone updated from the previous Alpha keeps its places",
      stories: ['spec/app/maps/places.md, "Story: Keep my saved places"', 'spec/app/maps/places.md, "Story: Keep only what identifies a saved place"'],
      phone: () => {
        localStorage.setItem("alpha.maps.saved-places.v1", JSON.stringify({ version: 1, items: [
          { id: "a1", label: " Office ", coordinate: { latitude: 43.7401, longitude: 7.4262 }, savedAt: 1 },
          { id: "a2", label: "Gym", coordinate: { latitude: 43.735, longitude: 7.418 }, savedAt: 2 },
          { id: "a3", label: "Lunch", coordinate: { latitude: 43.7, longitude: 7.4 }, providerId: "eliza-cloud-google", providerPlaceId: "g1", savedAt: 3 },
        ] }));
      },
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await shot("the previous Alpha's places on the map");
        await listed(page, "Office").click();
        await shot("a kept place opened");
      },
    },
    {
      id: "directions",
      title: "Get directions: ways of travelling, routes, a start by name, swap",
      stories: [
        'spec/app/maps/index.md, "Story: Get directions"',
        'spec/app/maps/navigation.md, "Story: Plan a route"',
      ],
      world: oneRoute,
      async run(capture) {
        const { page, shot, press } = capture;
        await openMaps(capture);
        await directions(page);
        await shot("directions from my location");
        inMinutes(capture.world, 8);
        await button(page, "Walk").click();
        await page.waitForTimeout(1000);
        await shot("walking directions");
        inMinutes(capture.world, 3);
        await button(page, "Bike").click();
        await page.waitForTimeout(1000);
        await shot("cycling directions");
        const sheet = button(page, "Resize directions sheet");
        if (await sheet.isVisible()) {
          await sheet.click();
          await shot("the directions sheet raised");
          await sheet.click();
        }
        const origin = page.locator('input[aria-label="Starting point"]');
        await origin.fill("zanzibar");
        await origin.press("Enter");
        await page.waitForTimeout(1500);
        await shot("no starting point found");
        await origin.fill("43.7333, 7.4167");
        await origin.press("Enter");
        await page.waitForTimeout(1500);
        await shot("a start from typed coordinates");
        if (!(await origin.isVisible())) await press("back");
        await page.locator('input[aria-label="Starting point"]').fill("gallery");
        await page.locator('input[aria-label="Starting point"]').press("Enter");
        await button(page, "From Harbour Gallery").waitFor();
        await shot("a starting point found by name");
        await button(page, "From Harbour Gallery").click();
        await page.waitForTimeout(1000);
        await shot("directions from Harbour Gallery");
        await button(page, "Swap starting point and destination").click();
        await page.waitForTimeout(1000);
        await shot("the ends swapped");
        capture.world.maps.routes = [];
        await button(page, "Drive").click();
        await page.waitForTimeout(1500);
        await shot("no route found keeps the route shown");
      },
    },
    {
      id: "directions-start",
      title: "Directions from typed coordinates, a saved place, and the arrival time shared",
      stories: ['spec/app/maps/index.md, "Story: Get directions"'],
      phone: () => {
        localStorage.setItem("alpha/maps/saved@1", JSON.stringify([{ name: "Gallery", spot: { name: "Harbour Gallery", category: "", at: { lat: 43_733_300, lng: 7_416_700 }, providerId: "test-open", id: "test:gallery", google: false } }]));
      },
      world: oneRoute,
      async run(capture) {
        const { page, shot, press, world } = capture;
        const origin = page.locator('input[aria-label="Starting point"]');
        await page.evaluate(() => { Object.defineProperty(navigator, "share", { configurable: true, value: undefined }); });
        await openMaps(capture);
        await cafe(page);
        await slow(page, "/api/v1/maps/routes", 5000);
        await button(page, "Directions").click();
        await page.waitForTimeout(2000);
        await shot("the route from my location being planned");
        await button(page, "Start").and(page.locator(":enabled")).waitFor({ timeout: 30_000 });
        await page.unroute("**/api/v1/maps/routes");
        await shot("the route from my location");
        world.maps.routes = [cloudRoute("typed", { latitude: 43.7333, longitude: 7.4167 }, harbour.coordinate, 2600, 5)];
        await origin.fill("43.7333, 7.4167");
        await origin.press("Enter");
        await page.waitForTimeout(2000);
        await shot("the route from the coordinates I typed");
        for (let pull = 0; pull < 3; pull += 1) {
          await page.mouse.move(195, 300);
          await page.mouse.down();
          await page.mouse.move(195, 225, { steps: 6 });
          await page.mouse.up();
        }
        await page.waitForTimeout(1500);
        await shot("its line from those coordinates, once the map is pulled out from under the sheet");
        await press("back");
        await page.waitForTimeout(1000);
        await button(page, "Directions").click();
        await page.waitForTimeout(1500);
        await shot("the directions opened again: the route kept, its start told as My location");
        await page.route("**/api/v1/maps/places/search", () => undefined);
        await origin.fill("gallery");
        await origin.press("Enter");
        await page.waitForTimeout(1500);
        await shot("a starting point being found, the saved place offered");
        world.maps.routes = [cloudRoute("gallery", { latitude: 43.7333, longitude: 7.4167 }, harbour.coordinate, 1900, 4)];
        await button(page, "From Gallery").click();
        await page.waitForTimeout(2000);
        await shot("directions from a saved place");
        await button(page, "Share route").click();
        await page.waitForTimeout(1000);
        await shot("Share pressed on the directions: the arrival time copied, nothing told");
        await pasted(page);
        await shot("what Share copied, pasted: the arrival time");
      },
    },
    {
      id: "directions-no-location",
      title: "Directions with location refused: from a place or coordinates",
      stories: ['spec/app/maps/index.md, "Story: Get directions"'],
      phone: (world) => {
        world.maps.allowed = "denied";
      },
      world: oneRoute,
      async run(capture) {
        const { page, shot } = capture;
        const origin = page.locator('input[aria-label="Starting point"]');
        await openMaps(capture);
        await cafe(page);
        await button(page, "Directions").click();
        await page.waitForTimeout(2000);
        await shot("no start yet: choose a starting point");
        await origin.fill("gallery");
        await origin.press("Enter");
        await button(page, "From Harbour Gallery").click();
        await page.waitForTimeout(2000);
        await shot("a route from Harbour Gallery");
        await button(page, "Swap starting point and destination").click();
        await page.waitForTimeout(2000);
        await shot("the ends swapped, each place kept");
      },
    },
    {
      id: "directions-asked",
      title: "Directions with location not yet asked, details unread, and a start that failed",
      stories: ['spec/app/maps/index.md, "Story: Get directions"'],
      phone: (world) => {
        world.maps.allowed = "prompt";
      },
      world: oneRoute,
      async run(capture) {
        const { page, shot } = capture;
        const origin = page.locator('input[aria-label="Starting point"]');
        await openMaps(capture);
        await page.route("**/api/v1/maps/places/details", (route) => route.fulfill(unavailable));
        await search(page, "harbour");
        await listed(page, "Harbour Cafe").click();
        await page.getByRole("heading", { name: "Harbour Cafe" }).waitFor();
        await page.waitForTimeout(2500);
        await shot("details that could not be read: no Directions on the card");
        await page.unroute("**/api/v1/maps/places/details");
        await button(page, "Close place").click();
        await listed(page, "Harbour Cafe").click();
        await button(page, "Directions").click();
        await page.waitForTimeout(2000);
        await shot("location not yet asked: no route, the ways of travelling listed");
        await page.route("**/api/v1/maps/places/search", (route) => route.fulfill(unavailable));
        await origin.fill("gallery");
        await origin.press("Enter");
        await page.waitForTimeout(2000);
        await shot("the search for a start failed: nothing told");
        await page.unroute("**/api/v1/maps/places/search");
        await button(page, "Use my location").click();
        await page.waitForTimeout(1000);
        await shot("Use my location on the directions: why, before Android asks");
        await button(page, "Continue").click();
        await page.waitForTimeout(4000);
        await shot("allowed: the route from my location");
        await button(page, "Transit").click({ force: true });
        await page.waitForTimeout(1000);
        await shot("Transit, which the provider does not offer, pressed: nothing");
        await button(page, /^Steps|Steps/).or(page.getByText("Steps", { exact: true })).first().click();
        await page.waitForTimeout(600);
        await shot("the route's steps open");
      },
    },
    {
      id: "directions-no-fix",
      title: "Directions with no location fix, and on Google's map",
      stories: ['spec/app/maps/index.md, "Story: Get directions"'],
      world(world) {
        oneRoute(world);
        onGoogle(world);
      },
      phone: (world) => {
        world.maps.here = undefined;
      },
      async run(capture) {
        const { page, shot } = capture;
        const origin = page.locator('input[aria-label="Starting point"]');
        await drawableTiles(page);
        await openMaps(capture);
        await page.waitForTimeout(16_000);
        await cafe(page);
        await button(page, "Directions").click();
        await page.waitForTimeout(1500);
        await shot("my location being found for the route");
        await page.waitForTimeout(17_000);
        await shot("no fix in fifteen seconds");
        await origin.fill("43.7333, 7.4167");
        await origin.press("Enter");
        await page.waitForTimeout(2500);
        await shot("coordinates typed on Google's map: no route from them");
        await origin.fill("gallery");
        await origin.press("Enter");
        await button(page, "From Harbour Gallery").click();
        await page.waitForTimeout(2500);
        await shot("a route from Harbour Gallery on Google's map");
      },
    },
    {
      id: "directions-refused",
      title: "Android's prompt refused when asked from the directions",
      stories: ['spec/app/maps/index.md, "Story: Get directions"', 'spec/app/maps/index.md, "Story: Use my location"'],
      phone: (world) => {
        const page = globalThis as unknown as { mapsAnswer?: () => void };
        world.maps.allowed = "prompt";
        world.maps.answer = new Promise((resolve) => { page.mapsAnswer = resolve; });
      },
      world: oneRoute,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openMaps(capture);
        await cafe(page);
        await button(page, "Directions").click();
        await button(page, "Use my location").click();
        await button(page, "Continue").click();
        await page.waitForTimeout(1000);
        await shot("Android's prompt open over the directions");
        await onPhone((world) => {
          world.maps.allowed = "denied";
          (globalThis as unknown as { mapsAnswer?: () => void }).mapsAnswer?.();
        });
        await page.waitForTimeout(2500);
        await shot("refused at Android's prompt: what the directions say");
        await button(page, "Use my location").click();
        await page.waitForTimeout(1500);
        await shot("Use my location pressed again: Android's Settings asked for, the directions as they were");
        await onPhone((world) => {
          if (world.settings.opened.length !== 1) throw new Error(`Android's Settings opened ${String(world.settings.opened.length)} times`);
        });
        await capture.press("back");
        await page.waitForTimeout(1000);
        await shot("back on the place: the refusal told nowhere before the map");
      },
    },
    {
      id: "directions-google",
      title: "A drive timed by live traffic, guided, and a bus",
      stories: ['spec/app/maps/index.md, "Story: Get directions"', 'spec/app/maps/navigation.md, "Story: Plan a route"'],
      world(world) {
        oneRoute(world);
        onGoogle(world);
      },
      async run(capture) {
        const { page, shot } = capture;
        await drawableTiles(page);
        await openMaps(capture);
        await directions(page);
        await page.waitForTimeout(1500);
        await shot("a drive with live traffic: its length alone, every way of travelling offered");
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await page.waitForTimeout(1500);
        await shot("guidance with live traffic: no no-live-traffic on its bar");
        await button(page, "End navigation").click();
        await button(page, "Start").waitFor();
        inMinutes(capture.world, 11);
        await button(page, "Transit").click();
        await page.waitForTimeout(1500);
        await shot("Transit pressed: the bus planned");
        await page.getByText("Steps", { exact: true }).first().click();
        await button(page, "Resize directions sheet").click();
        await page.waitForTimeout(1000);
        await shot("the bus's steps: the line, its stops and the arrival");
      },
    },
    {
      id: "directions-wait",
      title: "Directions and guidance while Cloud's wait holds Maps",
      stories: ['spec/app/maps/index.md, "Story: Get directions"', 'spec/app/maps/navigation.md, "Story: Reroute"', 'spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"'],
      world: oneRoute,
      async run(capture) {
        const { page, shot, onPhone, world } = capture;
        await openMaps(capture);
        await directions(page);
        await waitNamed(capture);
        await shot("the limit told on the directions, the route kept");
        const before = routesAsked(world);
        await button(page, "Walk").click({ force: true });
        await page.waitForTimeout(1500);
        await shot("another way pressed while the wait holds: not asked, still the drive");
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await page.waitForTimeout(1500);
        await shot("guidance while the wait holds: the limit told over it");
        await onPhone(moved, [43.73138, 7.42, 8, 0]);
        await page.waitForTimeout(3000);
        await shot("off the route while the wait holds: the reroute failed without asking, the old route kept");
        if (routesAsked(world) !== before) throw new Error("A route was asked for during the wait");
      },
    },
    {
      id: "directions-wait-fix",
      title: "A fix that arrives while Cloud's wait holds Maps",
      stories: ['spec/app/maps/index.md, "Story: Get directions"', 'spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"'],
      phone: (world) => {
        world.maps.here = undefined;
      },
      world: oneRoute,
      async run(capture) {
        const { page, shot, onPhone, world } = capture;
        await openMaps(capture);
        await page.waitForTimeout(16_000);
        await cafe(page);
        await button(page, "Directions").click();
        await page.waitForTimeout(17_000);
        await waitNamed(capture);
        await onPhone(moved, [start.latitude, start.longitude, 8, 0]);
        await button(page, "Use my location").click();
        await page.waitForTimeout(3000);
        await shot("the fix arrived while the wait holds: the route failed without asking");
        if (routesAsked(world) !== 0) throw new Error("A route was asked for during the wait");
      },
    },
    {
      id: "no-route",
      title: "Directions with no route",
      stories: ['spec/app/maps/navigation.md, "Story: Plan a route"'],
      world(world) {
        world.maps.routes = [];
      },
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await cafe(page);
        await button(page, "Directions").click();
        await page.waitForTimeout(2000);
        await shot("no route to the place");
      },
    },
    {
      id: "navigate",
      title: "Navigate: turns, a stale fix, Recenter, arrival, End",
      stories: [
        'spec/app/maps/index.md, "Story: Navigate"',
        'spec/app/maps/navigation.md, "Story: Navigate"',
        'spec/app/maps/navigation.md, "Story: Hear the next instruction"',
        'spec/app/maps/index.md, "Story: Keep the trip\'s and the connection\'s rules"',
      ],
      world: oneRoute,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openMaps(capture);
        await directions(page);
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await shot("guidance started: head north");
        const [first, second] = [1 / 3, 2 / 3].map((share) => [start.latitude + (harbour.coordinate.latitude - start.latitude) * share, start.longitude + (harbour.coordinate.longitude - start.longitude) * share]);
        await onPhone(moved, [...(first ?? []), 8, 0]);
        await page.waitForTimeout(1000);
        await shot("past the first turn");
        await onPhone(moved, [...(first ?? []), 8, 60_000]);
        await page.waitForTimeout(1000);
        await shot("a stale fix: guidance needs a precise location");
        const map = page.getByRole("region", { name: "Maps" });
        const box = await map.boundingBox();
        if (box !== null) {
          await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
          await page.mouse.down();
          await page.mouse.move(box.x + box.width / 2 - 120, box.y + box.height / 2 - 80, { steps: 8 });
          await page.mouse.up();
          await shot("the map moved off the phone, Recenter offered");
        }
        await button(page, "Recenter").click({ position: { x: 28, y: 4 }, force: true });
        await page.waitForTimeout(1200);
        await shot("Recenter, tapped on its visible edge: following the phone again");
        await onPhone(moved, [...(second ?? []), 8, 0]);
        await page.waitForTimeout(1000);
        await shot("the last turn ahead");
        await onPhone(moved, [harbour.coordinate.latitude, harbour.coordinate.longitude, 8, 0]);
        await page.waitForTimeout(1500);
        await shot("arrived at Harbour Cafe");
        await button(page, "End navigation").click();
        await page.waitForTimeout(800);
        await shot("End: back on the directions");
      },
    },
    {
      id: "reroute",
      title: "Reroute when I leave the route",
      stories: ['spec/app/maps/navigation.md, "Story: Reroute"'],
      world: oneRoute,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openMaps(capture);
        await directions(page);
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        let answered = () => {};
        const answer = new Promise<void>((resolve) => { answered = resolve; });
        await page.route("**/api/v1/maps/routes", async (route) => {
          await answer;
          await route.continue().catch(() => undefined);
        });
        const off = { latitude: 43.73138, longitude: 7.42 };
        capture.world.maps.routes = [cloudRoute("rerouted", off, harbour.coordinate, 2100, 4)];
        await onPhone(moved, [43.73137, 7.42001, 8, 0]);
        await page.waitForTimeout(600);
        await onPhone(moved, [off.latitude, off.longitude, 8, 0]);
        await page.waitForTimeout(1800);
        await shot("off the route: rerouting, the old route's line kept");
        answered();
        await page.getByText("Finding a new route").waitFor({ state: "detached", timeout: 30_000 });
        await page.waitForTimeout(800);
        await shot("the new route from where I am");
      },
    },
    {
      id: "reroute-refused",
      title: "A reroute that fails, and one asked by a navigation I ended",
      stories: ['spec/app/maps/navigation.md, "Story: Reroute"', 'spec/app/maps/index.md, "Story: Navigate"'],
      world: oneRoute,
      async run(capture) {
        const { page, shot, onPhone, world } = capture;
        const astray = [43.73138, 7.42, 8, 0];
        await openMaps(capture);
        await directions(page);
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        world.maps.routes = [];
        await onPhone(moved, astray);
        await page.waitForTimeout(3000);
        await shot("the reroute failed: the old route kept, guidance goes on");
        await button(page, "End navigation").click();
        await onPhone(moved, [start.latitude, start.longitude, 8, 0]);
        await page.waitForTimeout(800);
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        world.maps.routes = [cloudRoute("late", { latitude: 43.73138, longitude: 7.42 }, harbour.coordinate, 5200, 4)];
        await slow(page, "/api/v1/maps/routes", 8000);
        await onPhone(moved, astray);
        await page.getByText("Finding a new route").waitFor({ timeout: 15_000 });
        await shot("a reroute on its way");
        await button(page, "End navigation").click();
        await page.waitForTimeout(800);
        await shot("ended while it was on its way: the old route on the directions");
        await onPhone(moved, [start.latitude, start.longitude, 8, 0]);
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await page.waitForTimeout(12_000);
        await shot("a new navigation, the late reroute refused: still the old route");
        await button(page, "End navigation").click();
        await page.waitForTimeout(800);
        await shot("the directions still hold the old route");
      },
    },
    {
      id: "away",
      title: "Keep guiding away from Maps, and the notification",
      stories: [
        'spec/app/maps/index.md, "Story: Keep guiding away from Maps"',
        'spec/app/maps/navigation.md, "Story: Keep guiding with the screen off"',
      ],
      world: oneRoute,
      async run(capture) {
        const { page, shot, press, open, onPhone } = capture;
        await openMaps(capture);
        await directions(page);
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await press("home");
        await page.waitForTimeout(1000);
        await shot("Home while Maps guides");
        await open("Maps");
        await button(page, "End navigation").waitFor();
        await shot("back in Maps, still guiding, the map not yet drawn where I am");
        await page.waitForTimeout(6000);
        await shot("back in Maps, the map on my way again");
        await press("home");
        await page.waitForTimeout(1500);
        await onPhone((world) => { world.maps.guidance.stop?.("notification"); });
        await open("Maps");
        await page.waitForTimeout(1000);
        await shot("stopped from the notification");
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await press("home");
        await page.waitForTimeout(1500);
        await onPhone((world) => { world.maps.guidance.stop?.("task-removed"); });
        await open("Maps");
        await page.waitForTimeout(1000);
        await shot("paused while in the background: the notice runs under the sheet");
        await button(page, "Resize directions sheet").click();
        await button(page, "Resize directions sheet").click();
        await page.waitForTimeout(800);
        await shot("paused, the sheet at its lowest: the notice still cut off by it");
        await button(page, "Resize directions sheet").click();
        await page.waitForTimeout(800);
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await press("home");
        await onPhone(moved, [harbour.coordinate.latitude, harbour.coordinate.longitude, 8, 0]);
        await page.waitForTimeout(1000);
        await open("Maps");
        await page.waitForTimeout(1000);
        await page.waitForTimeout(7000);
        await shot("arrived while away");
        await onPhone(servicing, false);
      },
    },
    {
      id: "away-notification",
      title: "Guidance through the lock, another app, its notification and its end",
      stories: [
        'spec/app/maps/index.md, "Story: Keep guiding away from Maps"',
        'spec/app/maps/navigation.md, "Story: Keep guiding with the screen off"',
      ],
      world: oneRoute,
      async run(capture) {
        const { page, shot, press, open, onPhone } = capture;
        const guided = async () => {
          await button(page, "Start").click();
          await button(page, "End navigation").waitFor();
          await page.waitForTimeout(1000);
        };
        const share = (part: number): Json => [start.latitude + (harbour.coordinate.latitude - start.latitude) * part, start.longitude + (harbour.coordinate.longitude - start.longitude) * part, 8, 0];
        await openMaps(capture);
        await directions(page);
        await guided();
        await onPhone(servicing, true);
        await shot("guiding, before the phone locks");
        await hidden(page, true);
        await onPhone(moved, share(1 / 3));
        await page.waitForTimeout(1500);
        await onPhone(servicing, true);
        await hidden(page, false);
        await shot("unlocked after moving on: guidance went on past the first turn");
        await press("home");
        await page.waitForTimeout(1000);
        await shot("Home while the notification shows outside the page");
        await onPhone(notificationTapped);
        await button(page, "End navigation").waitFor();
        await page.waitForTimeout(1000);
        await shot("the notification tapped: Maps on its guidance");
        await press("home");
        await page.waitForTimeout(800);
        await onPhone((world) => { world.maps.guidance.opened = true; });
        await hidden(page, true);
        await hidden(page, false);
        await button(page, "End navigation").waitFor();
        await page.waitForTimeout(4000);
        await shot("tapped over another app: Alpha comes back on Maps");
        await press("home");
        await page.waitForTimeout(800);
        await button(page, "Open conversation").click();
        await button(page, "Expand chat").click();
        await page.waitForTimeout(800);
        await onPhone(notificationTapped);
        await page.waitForTimeout(1500);
        await shot("tapped under Ask Alpha in full: nothing opens");
        await button(page, "Shrink chat").click();
        await button(page, "Minimize chat").click();
        await page.waitForTimeout(1500);
        await shot("Ask Alpha put away: the tap was used up, still Home");
        await open("Maps");
        await button(page, "End navigation").waitFor();
        await onPhone((world) => { world.maps.guidance.stop?.("task-removed"); });
        await page.waitForTimeout(4000);
        await shot("the service lost with Maps on screen: guidance goes on");
        await press("home");
        await page.waitForTimeout(1000);
        await open("Maps");
        await page.waitForTimeout(1000);
        await shot("left without the service: paused");
        await onPhone(moved, [start.latitude, start.longitude, 8, 0]);
        await guided();
        await shot("Start resumed: the notice cleared");
        await page.evaluate(() => { Object.defineProperty(navigator, "share", { configurable: true, value: undefined }); });
        await button(page, "Share arrival").click();
        await page.waitForTimeout(800);
        await shot("Share on the guidance bar: nothing told");
        await button(page, "End navigation").click();
        await page.waitForTimeout(800);
        await onPhone(servicing, false);
        await press("home");
        await page.waitForTimeout(1000);
        await shot("ended and Home: nothing kept running");
        await onPhone(notificationTapped);
        await page.waitForTimeout(1500);
        await shot("a notification of the ended journey tapped");
      },
    },
    {
      id: "away-told",
      title: "What Maps told me clears, and guidance ends when my location goes",
      stories: [
        'spec/app/maps/index.md, "Story: Keep guiding away from Maps"',
        'spec/app/maps/navigation.md, "Story: Keep guiding with the screen off"',
      ],
      world: oneRoute,
      async run(capture) {
        const { page, shot, press, open, onPhone } = capture;
        const guided = async () => {
          await button(page, "Start").and(page.locator(":enabled")).waitFor();
          await button(page, "Start").click();
          await button(page, "End navigation").waitFor();
          await page.waitForTimeout(1000);
        };
        const stopped = async () => {
          await guided();
          await onPhone((world) => { world.maps.guidance.stop?.("notification"); });
          await page.getByText("Navigation stopped from the notification.").waitFor();
        };
        await openMaps(capture);
        await directions(page);
        await stopped();
        await shot("stopped from the notification with Maps on screen");
        await press("back");
        await page.waitForTimeout(1000);
        await shot("Back to the place: what was told is cleared");
        await button(page, "Directions").click();
        await stopped();
        await press("back");
        await button(page, "Close place").click();
        await listed(page, "Harbour Gallery").click();
        await page.getByRole("heading", { name: "Harbour Gallery" }).waitFor();
        await page.waitForTimeout(800);
        await shot("another place on the card: nothing told of the last journey");
        await button(page, "Close place").click();
        await listed(page, "Harbour Cafe").click();
        await button(page, "Directions").click();
        await guided();
        await onPhone((world) => { world.maps.guidance.opened = true; });
        await press("home");
        await onPhone(homePressed);
        await page.waitForTimeout(1500);
        await hidden(page, true);
        await hidden(page, false);
        await page.waitForTimeout(1000);
        await shot("a tap not yet read, cleared by going Home: still Home");
        await open("Maps");
        await button(page, "End navigation").waitFor();
        await hidden(page, true);
        await onPhone((world) => { world.maps.allowed = "denied"; });
        await hidden(page, false);
        await page.waitForTimeout(3000);
        await shot("location taken away in Settings meanwhile: guidance ended");
        await onPhone(servicing, false);
      },
    },
    {
      id: "away-launcher",
      title: "Guidance and its notices where Alpha is the launcher",
      stories: ['spec/app/maps/index.md, "Story: Keep guiding away from Maps"', 'spec/app/maps/index.md, "Story: Get directions"'],
      world: oneRoute,
      phone: (world) => {
        world.settings.roles = world.settings.roles.map((role) => role.role === "home" ? { ...role, held: true, holders: ["ai.alphacompute.alphaphone"] } : role);
      },
      async run(capture) {
        const { page, shot, press, open, onPhone } = capture;
        await openMaps(capture);
        await directions(page);
        await shot("directions on the launcher");
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await page.waitForTimeout(1500);
        await shot("guidance on the launcher");
        await press("home");
        await page.waitForTimeout(1500);
        await onPhone((world) => { world.maps.guidance.stop?.("task-removed"); });
        await open("Maps");
        await page.waitForTimeout(4000);
        await shot("paused, on the launcher");
      },
    },
    {
      id: "away-restart",
      title: "Alpha started again by a tap on its notification",
      stories: [
        'spec/app/maps/index.md, "Story: Keep guiding away from Maps"',
        'spec/app/maps/navigation.md, "Story: Keep guiding with the screen off"',
      ],
      from: "launch",
      world: oneRoute,
      phone: (world) => {
        if (sessionStorage.getItem("alpha-capture-tapped") !== null) world.maps.guidance.opened = true;
      },
      async run(capture) {
        const { page, shot, press, home, onPhone } = capture;
        page.setDefaultTimeout(90_000);
        await home();
        await openMaps(capture);
        await directions(page);
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await press("home");
        await page.waitForTimeout(1500);
        await shot("Home while Maps guides, before Alpha's process ends");
        await page.evaluate(() => { sessionStorage.setItem("alpha-capture-tapped", "1"); });
        await page.reload();
        await page.locator("[data-alpha-home-layer]").first().waitFor({ state: "attached" });
        await page.waitForTimeout(8000);
        await shot("Alpha started by the tap: no guidance left, so nothing opens");
        await onPhone(servicing, false);
      },
    },
    {
      id: "left",
      title: "Leaving Maps with a search, a route or a start on its way",
      stories: ['spec/app/maps/index.md, "Story: Keep guiding away from Maps"'],
      world: oneRoute,
      async run(capture) {
        const { page, shot, press, open } = capture;
        const away = async () => {
          await press("home");
          await page.waitForTimeout(1200);
          await open("Maps");
          await page.waitForTimeout(3000);
        };
        const origin = page.locator('input[aria-label="Starting point"]');
        const searches = await stuck(page, "/api/v1/maps/places/search");
        const details = await stuck(page, "/api/v1/maps/places/details");
        const routes = await stuck(page, "/api/v1/maps/routes");
        await openMaps(capture);
        searches.hold(true);
        await search(page, "harbour");
        await page.waitForTimeout(1500);
        await shot("a search on its way as I leave");
        searches.hold(false);
        await away();
        await shot("back in Maps: the search asked again");
        await away();
        await shot("the results kept through another leaving: each address gone");
        details.hold(true);
        await listed(page, "Harbour Cafe").click();
        await page.getByRole("heading", { name: "Harbour Cafe" }).waitFor();
        await page.waitForTimeout(1000);
        await shot("a place's details on their way: no Directions yet");
        details.hold(false);
        await away();
        await shot("back on the place: its details, withdrawn by leaving, read again");
        if (!(await button(page, "Directions").isVisible())) {
          await button(page, "Close place").click();
          await page.waitForTimeout(800);
          await shot("the results after leaving: each address gone");
          await listed(page, "Harbour Cafe").click();
        }
        routes.hold(true);
        await button(page, "Directions").click();
        await page.waitForTimeout(2500);
        await shot("a route on its way as I leave");
        routes.hold(false);
        await away();
        await shot("back on the directions: the route withdrawn");
        searches.hold(true);
        await origin.fill("gallery");
        await origin.press("Enter");
        await page.waitForTimeout(1500);
        await shot("a starting place on its way as I leave");
        searches.hold(false);
        await away();
        await shot("back on the directions: the starting place withdrawn");
      },
    },
    {
      id: "left-prompt",
      title: "Leaving Maps with its location disclosure or Android's prompt open",
      stories: ['spec/app/maps/index.md, "Story: Keep guiding away from Maps"', 'spec/app/maps/connection.md, "Story: Use my location"'],
      phone: (world) => {
        const page = globalThis as unknown as { mapsAnswer?: () => void };
        world.maps.allowed = "prompt";
        world.maps.answer = new Promise((resolve) => { page.mapsAnswer = resolve; });
      },
      async run(capture) {
        const { page, shot, press, open, onPhone } = capture;
        await openMaps(capture);
        await button(page, "Recenter").click();
        await button(page, "Continue").waitFor();
        await shot("the location disclosure as I leave");
        await press("home");
        await page.waitForTimeout(1000);
        await open("Maps");
        await page.waitForTimeout(3000);
        await shot("back in Maps: the disclosure closed unread");
        await button(page, "Recenter").click();
        await button(page, "Continue").click();
        await page.waitForTimeout(1000);
        await shot("Android's prompt open as I leave");
        await hidden(page, true);
        await onPhone(() => { (globalThis as unknown as { mapsAnswer?: () => void }).mapsAnswer?.(); });
        await page.waitForTimeout(1000);
        await hidden(page, false);
        await page.waitForTimeout(5000);
        await shot("allowed while Maps was away: my location found on coming back");
      },
    },
    {
      id: "waiting-location",
      title: "Guidance waiting for a location, and speech held by a coarse one",
      stories: ['spec/app/maps/index.md, "Story: Keep guiding away from Maps"', 'spec/app/maps/index.md, "Story: Navigate"'],
      phone: (world) => {
        world.maps.here = undefined;
      },
      world: oneRoute,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const origin = page.locator('input[aria-label="Starting point"]');
        await openMaps(capture);
        await cafe(page);
        await button(page, "Directions").click();
        await origin.fill("gallery");
        await origin.press("Enter");
        await button(page, "From Harbour Gallery").click();
        await button(page, "Start").and(page.locator(":enabled")).waitFor({ timeout: 30_000 });
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await page.waitForTimeout(800);
        await shot("no fix yet: waiting for my location");
        await onPhone(moved, [start.latitude, start.longitude, 8, 0]);
        await page.waitForTimeout(1200);
        await shot("the first fix: guidance follows");
        await onPhone(moved, [start.latitude, start.longitude, 200, 0]);
        await page.waitForTimeout(1200);
        await shot("a coarse fix: the sentence cut short on the bar");
      },
    },
    {
      id: "location-prompt",
      title: "Use my location: told why, then Android asks",
      stories: ['spec/app/maps/index.md, "Story: Use my location"', 'spec/app/maps/connection.md, "Story: Use my location"'],
      phone: (world) => {
        world.maps.allowed = "prompt";
      },
      async run(capture) {
        const { page, shot, press } = capture;
        await openMaps(capture);
        await shot("the map with location not yet asked");
        await button(page, "Recenter").click();
        await shot("why Maps uses my location");
        await press("back");
        await shot("Back from the disclosure");
        if (!(await button(page, "Recenter").isVisible())) await openMaps(capture);
        await button(page, "Recenter").click();
        await page.getByRole("button", { name: "Continue" }).click();
        await page.waitForTimeout(1500);
        await shot("allowed: the map on my location");
      },
    },
    {
      id: "location-denied",
      title: "Use my location: refused, then Settings",
      stories: ['spec/app/maps/index.md, "Story: Use my location"', 'spec/app/maps/connection.md, "Story: Use my location"'],
      phone: (world) => {
        world.maps.allowed = "denied";
      },
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await button(page, "Recenter").click();
        await page.waitForTimeout(800);
        await shot("location refused");
        if (await button(page, "Continue").isVisible()) {
          await button(page, "Continue").click();
          await page.waitForTimeout(800);
          await shot("location refused after the disclosure");
        }
        if (await button(page, "Location settings").isVisible()) {
          await button(page, "Location settings").click();
          await page.waitForTimeout(800);
          await shot("Settings opened for location");
        }
      },
    },
    {
      id: "location-no-fix",
      title: "Use my location with no fix, and an approximate one",
      stories: ['spec/app/maps/index.md, "Story: Use my location"', 'spec/app/maps/connection.md, "Story: Use my location"'],
      phone: (world) => {
        world.maps.here = undefined;
        world.maps.precision = "approximate";
      },
      world: oneRoute,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openMaps(capture);
        await page.waitForTimeout(16_000);
        await button(page, "Recenter").click();
        await shot("locating");
        await page.waitForTimeout(16_000);
        await shot("no location fix arrived");
        await onPhone(moved, [start.latitude, start.longitude, 900, 0]);
        await button(page, "Recenter").click();
        await page.waitForTimeout(1500);
        await shot("an approximate location");
        await directions(page);
        await button(page, "Start").click();
        await page.waitForTimeout(1500);
        await shot("guidance with an approximate location");
      },
    },
    {
      id: "location-asking",
      title: "Android's location prompt still open",
      stories: ['spec/app/maps/connection.md, "Story: Use my location"'],
      phone: (world) => {
        world.maps.allowed = "prompt";
        world.maps.answer = new Promise(() => undefined);
      },
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await button(page, "Recenter").click();
        await button(page, "Continue").click();
        await page.waitForTimeout(1000);
        await shot("waiting on Android's prompt");
      },
    },
    {
      id: "signed-out",
      title: "Maps signed out of Alpha Cloud",
      stories: ['spec/app/maps/index.md, "Story: Connect through my cloud account"', 'spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"'],
      device: "browser",
      world(world) {
        world.signedIn = false;
      },
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await shot("sign in to use Maps");
        await search(page, "harbour");
        await page.waitForTimeout(1500);
        await shot("a search waiting for an account");
        await pinned(page);
        await shot("signed out: a pin's card, no Directions");
      },
    },
    {
      id: "unavailable",
      title: "Maps not offered by this deployment",
      stories: ['spec/app/maps/index.md, "Story: Connect through my cloud account"', 'spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"'],
      world(world) {
        world.maps.coverage = { available: false };
      },
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await shot("Maps unavailable");
        await search(page, "harbour");
        await page.waitForTimeout(1500);
        await shot("a search with Maps unavailable");
        await pinned(page);
        await shot("Maps unavailable: a pin's card, no Directions");
      },
    },
    {
      id: "coverage-failed",
      title: "Maps coverage could not be read, then Retry",
      stories: ['spec/app/maps/index.md, "Story: Connect through my cloud account"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.route("**/api/v1/maps/capabilities", (route) => route.fulfill(unavailable));
        await openMaps(capture);
        await page.waitForTimeout(1500);
        await shot("coverage read failed");
        await page.unroute("**/api/v1/maps/capabilities");
        const retry = page.getByRole("button", { name: "Retry", exact: true });
        if (await retry.isVisible()) {
          await retry.click();
          await page.waitForTimeout(1500);
          await shot("Retry read the coverage");
        }
      },
    },
    {
      id: "pin-no-provider",
      title: "A pin's card while the coverage could not be read",
      stories: ['spec/app/maps/index.md, "Story: Get directions"', 'spec/app/maps/index.md, "Story: Connect through my cloud account"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.route("**/api/v1/maps/capabilities", (route) => route.fulfill(unavailable));
        await openMaps(capture);
        await page.waitForTimeout(1500);
        await pinned(page);
        await shot("coverage not read: a pin's card, no Directions");
      },
    },
    {
      id: "google",
      title: "Google's map, its badge and its places",
      stories: ['spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"', 'spec/app/maps/credits.md, "Story: Show the right copyright for the map I am looking at"'],
      world: onGoogle,
      async run(capture) {
        const { page, shot } = capture;
        await drawableTiles(page);
        await openMaps(capture);
        await shot("Google's map");
        if (await button(page, "Google Maps").isVisible()) {
          await button(page, "Google Maps").click();
          await shot("the Google Maps credits");
        }
        await cafe(page);
        await shot("a Google place: no Save or Share");
      },
    },
    {
      id: "rate-limited",
      title: "Back off when Maps asks me to wait",
      stories: ['spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"', 'spec/app/maps/index.md, "Story: Connect through my cloud account"'],
      world(world) {
        world.maps.limited = 120;
      },
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await search(page, "harbour");
        await page.waitForTimeout(1500);
        await shot("request limit reached");
      },
    },
    {
      id: "map-broken",
      title: "A map that could not be drawn, and Retry",
      stories: ['spec/app/maps/connection.md, "Story: See the map"', 'spec/app/maps/credits.md, "Story: See the map for what I am looking at"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.route("https://tiles.openfreemap.org/styles/**", (route) => route.abort("failed"));
        await openMaps(capture);
        await button(page, "Retry map").waitFor({ timeout: 20_000 });
        await shot("map rendering unavailable, Retry offered");
        await button(page, "Retry map").click();
        await page.waitForTimeout(6000);
        await shot("Retry failed: still unavailable");
        await page.unroute("https://tiles.openfreemap.org/styles/**");
        let answer = () => {};
        const styled = new Promise<void>((resolve) => { answer = resolve; });
        await page.route("https://tiles.openfreemap.org/styles/**", async (route) => {
          await styled;
          await route.continue().catch(() => undefined);
        });
        await button(page, "Retry map").click();
        await page.waitForTimeout(1500);
        await shot("Retry drawing the map: no Map credits until it is drawn");
        answer();
        await page.waitForTimeout(8000);
        await shot("Retry drew the map");
      },
    },
    {
      id: "map-late",
      title: "An old map's failure after I left, and a map broken while guiding",
      stories: ['spec/app/maps/connection.md, "Story: See the map"', 'spec/app/maps/credits.md, "Story: See the map for what I am looking at"', 'spec/app/maps/index.md, "Story: Connect through my cloud account"'],
      world: oneRoute,
      async run(capture) {
        const { page, shot, press, open } = capture;
        const sheet = "https://tiles.openfreemap.org/styles/**";
        let fail = () => {};
        const failing = new Promise<void>((resolve) => { fail = resolve; });
        let left = false;
        await page.route(sheet, async (route) => {
          if (left) return route.continue().catch(() => undefined);
          await failing;
          return route.abort("failed").catch(() => undefined);
        });
        await openMaps(capture);
        await page.waitForTimeout(3000);
        await shot("the map still drawing");
        await press("home");
        await page.waitForTimeout(1000);
        left = true;
        await open("Maps");
        await page.waitForTimeout(1500);
        fail();
        await page.waitForTimeout(8000);
        await shot("come back on a new map: the old one's failure told nothing");
      },
    },
    {
      id: "map-broken-guiding",
      title: "A map that cannot be drawn while Maps guides",
      stories: ['spec/app/maps/connection.md, "Story: See the map"', 'spec/app/maps/index.md, "Story: Connect through my cloud account"'],
      world: oneRoute,
      async run(capture) {
        const { page, shot } = capture;
        const sheet = "https://tiles.openfreemap.org/styles/**";
        let broken = true;
        await page.route(sheet, (route) => broken ? route.abort("failed") : route.continue());
        await openMaps(capture);
        await button(page, "Retry map").waitFor();
        await directions(page);
        await shot("directions over a broken map");
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await page.waitForTimeout(1500);
        await shot("guiding over a broken map");
        broken = false;
        await button(page, "Retry map").click();
        await page.waitForTimeout(8000);
        await shot("Retry drew the map under guidance");
      },
    },
    {
      id: "map-broken-search",
      title: "A map that cannot be drawn under a search and under a place's card",
      stories: ['spec/app/maps/connection.md, "Story: See the map"', 'spec/app/maps/index.md, "Story: Connect through my cloud account"'],
      async run(capture) {
        const { page, shot } = capture;
        const sheet = "https://tiles.openfreemap.org/styles/**";
        let broken = true;
        await page.route(sheet, (route) => broken ? route.abort("failed") : route.continue());
        await openMaps(capture);
        await button(page, "Retry map").waitFor();
        await field(page).click();
        await page.waitForTimeout(1000);
        await shot("the search open over a broken map: the notice and Retry");
        await search(page, "harbour");
        await listed(page, "Harbour Cafe").waitFor();
        await page.waitForTimeout(800);
        await shot("results over a broken map");
        await listed(page, "Harbour Cafe").click();
        await button(page, "Directions").waitFor();
        await page.waitForTimeout(800);
        await shot("a place's card over a broken map: the notice and Retry");
        broken = false;
        await button(page, "Retry map").click();
        await mapSettled(page);
        await page.waitForTimeout(6000);
        await shot("Retry drew the map under the card");
      },
    },
    {
      id: "map-tiles",
      title: "Tiles refused where I moved the map, asked again when they are next in view",
      stories: ['spec/app/maps/credits.md, "Story: See the map for what I am looking at"'],
      world: onGoogle,
      async run(capture) {
        const { page, shot } = capture;
        const refused = new Set<string>();
        let refusing = false;
        await drawableTiles(page);
        await page.route(/\/api\/v1\/maps\/tiles\/\d+\/\d+\/\d+$/, (route) => {
          if (!refusing) return route.fallback();
          refused.add(route.request().url());
          return route.fulfill(unavailable);
        });
        await openMaps(capture);
        await page.waitForTimeout(3000);
        await shot("the account's map drawn");
        const box = await mapBox(page);
        const touch = await page.context().newCDPSession(page);
        const drag = async (to: -1 | 1, pulls = 4) => {
          for (let pull = 0; pull < pulls; pull += 1) {
            const finger = (step: number) => [{ x: box.x + box.width / 2 + to * (step * 20 - 120), y: box.y + box.height * 0.3 }];
            await touch.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: finger(0) });
            for (let step = 1; step <= 12; step += 1) {
              await touch.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: finger(step) });
              await page.waitForTimeout(16);
            }
            await touch.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
            await page.waitForTimeout(600);
          }
          await page.waitForTimeout(3000);
        };
        refusing = true;
        await drag(-1, 1);
        await shot("one move where every tile is refused: the rest of the map in place, no Retry");
        await drag(-1, 3);
        await shot("moved all the way where every tile is refused");
        if (refused.size === 0) throw new Error("No tile was asked for where the map moved");
        refusing = false;
        await page.waitForTimeout(4000);
        await shot("the provider back, the same view");
        await drag(1);
        await shot("moved back: the map there as it was drawn");
        const again = page.waitForResponse((response) => refused.has(response.url()) && response.ok(), { timeout: 30_000 });
        await drag(-1);
        await again;
        await page.waitForTimeout(2000);
        await shot("in view again: the refused tiles asked again and drawn");
      },
    },
    {
      id: "map-camera",
      title: "Tiles that fail, the map tilted, and credits closed by leaving",
      stories: ['spec/app/maps/credits.md, "Story: See the map for what I am looking at"', 'spec/app/maps/connection.md, "Story: See the map"'],
      world: oneRoute,
      async run(capture) {
        const { page, shot, press, open, onPhone } = capture;
        const tiles = "https://tiles.openfreemap.org/planet/**";
        await openMaps(capture);
        await page.waitForTimeout(4000);
        await tilt(page, 110);
        await shot("the map tilted: the compass shows");
        await button(page, "Turn map north up").click();
        await page.waitForTimeout(1200);
        await shot("north up and flat again");
        await button(page, "Map credits").click();
        await page.waitForTimeout(800);
        await press("home");
        await page.waitForTimeout(1000);
        await open("Maps");
        await page.waitForTimeout(4000);
        await shot("come back on a new map: the credits panel closed");
        await page.route(tiles, (route) => route.fulfill({ status: 500, body: "" }));
        const box = await mapBox(page);
        await page.mouse.move(box.x + box.width / 2, box.y + box.height * 0.4);
        await page.mouse.wheel(0, 900);
        await page.waitForTimeout(4000);
        await shot("zoomed out while the provider refuses tiles: drawn from those already held, no Retry");
        await page.unroute(tiles);
        await button(page, "Recenter").click();
        await page.waitForTimeout(4000);
        await shot("back on my location, drawn");
        await search(page, "harbour");
        await listed(page, "Harbour Gallery").waitFor();
        await page.waitForTimeout(3000);
        await shot("the results' pins fitted under the sheet: none in view");
        for (let grab = 0; grab < 2; grab += 1) {
          await page.getByRole("button", { name: /^(Raise|Show half|Lower) (of )?the search$/ }).first().click();
          await page.waitForTimeout(1200);
        }
        await shot("the search sheet lowered: the pins under it");
        await page.getByRole("button", { name: /^(Raise|Show half) the search$/ }).first().click();
        await page.waitForTimeout(1200);
        await listed(page, "Harbour Cafe").click();
        await button(page, "Directions").click();
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await page.waitForTimeout(3000);
        await shot("guidance owns the camera at street zoom");
        await twist(page, 50);
        await shot("the map turned in guidance: it still follows, no compass");
        await onPhone(moved, [43.7304, 7.4204, 8, 0]);
        await page.waitForTimeout(1500);
        await shot("the phone moved on, the turned map following it");
        await page.mouse.move(box.x + box.width * 0.5, box.y + box.height * 0.45);
        await page.mouse.down();
        await page.mouse.move(box.x + box.width * 0.5 - 60, box.y + box.height * 0.45 - 40, { steps: 8 });
        await page.mouse.up();
        await page.waitForTimeout(1500);
        await shot("the turned map moved off the phone: following stopped, the compass shows");
        await button(page, "End navigation").click();
        await page.waitForTimeout(3000);
        await shot("guidance left: north up again");
      },
    },
    {
      id: "cloud-map",
      title: "The account's own map and the copyright for the area shown",
      stories: [
        'spec/app/maps/credits.md, "Story: Show the right copyright for the map I am looking at"',
        'spec/app/maps/credits.md, "Story: See the map for what I am looking at"',
        'spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"',
      ],
      world: onGoogle,
      async run(capture) {
        const { page, shot, press } = capture;
        await drawableTiles(page);
        let asked = 0;
        await page.route("**/api/v1/maps/tiles/viewport", (route) => {
          asked += 1;
          return route.fulfill({ json: { providerId: "google", copyright: asked === 1 ? "Map data ©2026 Google" : "Map data ©2026 GeoBasis-DE/BKG (©2009), Google, Inst. Geogr. Nacional" } });
        });
        await openMaps(capture);
        await page.waitForTimeout(2000);
        await shot("the account's own map");
        await button(page, "Google Maps").click();
        await page.waitForTimeout(800);
        await shot("credits: the copyright for Monaco");
        await press("back");
        const box = await mapBox(page);
        await page.mouse.move(box.x + box.width / 2, box.y + box.height * 0.3);
        await page.mouse.wheel(0, 2400);
        await page.waitForTimeout(3000);
        await button(page, "Google Maps").click();
        await page.waitForTimeout(800);
        await shot("zoomed out past Monaco: the copyright for the new view");
      },
    },
    {
      id: "map-zooms",
      title: "The map zoomed as far in as its provider goes, and as far out as the screen allows",
      stories: ['spec/app/maps/credits.md, "Story: See the map for what I am looking at"'],
      world: onGoogle,
      async run(capture) {
        const { page, shot } = capture;
        const zooms = await drawableTiles(page);
        await openMaps(capture);
        await page.waitForTimeout(2000);
        const box = await mapBox(page);
        await page.mouse.move(box.x + box.width / 2, box.y + box.height * 0.4);
        const turned = async (wheel: number, times: number) => {
          zooms.clear();
          for (let turn = 0; turn < times; turn += 1) {
            await page.mouse.wheel(0, wheel);
            await page.waitForTimeout(200);
          }
          await page.waitForTimeout(2500);
          return [...zooms];
        };
        const deepest = await turned(-1200, 40);
        if (deepest.some((zoom) => zoom > 22) || !deepest.includes(22)) throw new Error(`Zoomed in, the map asked for tiles of zoom ${deepest.join(", ")}`);
        await shot("zoom 22, Google's greatest: its tiles tinted cool");
        const further = await turned(-1200, 10);
        if (further.some((zoom) => zoom > 22)) throw new Error(`Past Google's greatest zoom, the map asked for tiles of zoom ${further.join(", ")}`);
        await shot("zoomed in further: held at zoom 22, the same view");
        const least = Math.min(...await turned(1200, 120));
        if (least > 3) throw new Error(`Zoomed out, the map went no wider than tiles of zoom ${String(least)}`);
        await shot("zoomed all the way out: the world's whole height on the screen, warm tiles, above Google's least zoom");
        const wider = await turned(1200, 20);
        if (wider.some((zoom) => zoom < least)) throw new Error(`Past the widest view, the map asked for tiles of zoom ${wider.join(", ")}`);
        await shot("zoomed out further: held there, the same view");
      },
    },
    {
      id: "wait-ends",
      title: "A short wait ends, and the held search goes out",
      stories: ['spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"', 'spec/app/maps/index.md, "Story: Connect through my cloud account"'],
      world(world) {
        world.maps.limited = 8;
      },
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await search(page, "harbour");
        await page.waitForTimeout(1500);
        await shot("asked to wait eight seconds: told a minute");
        await field(page).fill("gallery");
        await field(page).press("Enter");
        await page.waitForTimeout(800);
        await shot("another search during the wait");
        await page.waitForTimeout(9000);
        await shot("the wait over: the held search failed");
      },
    },
    {
      id: "allowance",
      title: "The Maps allowance spent for this period",
      stories: ['spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"', 'spec/app/maps/index.md, "Story: Connect through my cloud account"'],
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await page.route("**/api/v1/maps/places/search", (route) => route.fulfill(refusal(402, "allowance_exhausted", "Allowance exhausted.", { resetsAt: Date.now() + 3 * 86_400_000 })));
        await search(page, "harbour");
        await page.waitForTimeout(1500);
        await shot("allowance spent: resets in days");
      },
    },
    {
      id: "offline",
      title: "The network goes and comes back while Maps guides",
      stories: ['spec/app/maps/index.md, "Story: Connect through my cloud account"', 'spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"'],
      world: oneRoute,
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await directions(page);
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await page.context().setOffline(true);
        await page.waitForTimeout(2000);
        await shot("guiding with no network");
        await page.context().setOffline(false);
        await page.waitForTimeout(2500);
        await shot("the network back: guidance left alone");
      },
    },
    {
      id: "account-change",
      title: "Signed out mid-trip: the trip, search and place retired",
      stories: ['spec/app/maps/index.md, "Story: Connect through my cloud account"', 'spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"'],
      world: oneRoute,
      async run(capture) {
        const { page, shot, press, open } = capture;
        await openMaps(capture);
        await directions(page);
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await shot("guiding while signed in");
        capture.world.signedIn = false;
        await press("home");
        await page.waitForTimeout(1500);
        await open("Maps");
        await page.waitForTimeout(3000);
        await shot("back in Maps after the account went");
      },
    },
    {
      id: "account-other",
      title: "Another account signed in mid-trip: its own coverage and a new map",
      stories: ['spec/app/maps/connection.md, "Story: See the map"', 'spec/app/maps/index.md, "Story: Connect through my cloud account"'],
      world: oneRoute,
      async run(capture) {
        const { page, shot, press, open } = capture;
        let read = 0;
        page.on("request", (request) => { if (request.url().endsWith("/api/v1/maps/capabilities")) read += 1; });
        await openMaps(capture);
        await directions(page);
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        await press("home");
        await page.waitForTimeout(1500);
        const before = read;
        await page.route("**/api/v1/user", (route) => route.fulfill({ json: { success: true, data: { ...account, id: "user-2", email: "sam@alpha.test", name: "Sam" } } }));
        await open("Maps");
        await page.getByText("The Maps account changed. Navigation ended.").waitFor();
        await mapSettled(page);
        await page.waitForTimeout(6000);
        await shot("Sam signed in: a new map, nothing of the last account's trip, search or place");
        if (read === before) throw new Error("Sam's own coverage was not read");
        await search(page, "harbour");
        await listed(page, "Harbour Cafe").waitFor();
        await page.waitForTimeout(800);
        await shot("Sam's own search answered");
      },
    },
    {
      id: "from-calendar",
      title: "Come from a Calendar event, and go back to it",
      stories: ['spec/app/maps/index.md, "Story: Come from a Calendar event"'],
      world(world) {
        world.maps.places.push(cloudPlace("test:tartine", "Tartine, Guerrero St", 43.7322, 7.4189, undefined, { address: "600 Guerrero St" }));
      },
      async run(capture) {
        const { page, shot, open } = capture;
        await open("Calendar");
        await page.getByRole("button", { name: /Lunch · Priya/ }).first().click();
        await shot("the event with its place");
        await button(page, "Open Tartine, Guerrero St in Maps").click();
        await page.getByRole("region", { name: "Maps" }).waitFor();
        await page.waitForTimeout(1500);
        await shot("Maps searched the event's place");
        if (await listed(page, "Tartine, Guerrero St").isVisible()) {
          await listed(page, "Tartine, Guerrero St").click();
          await shot("the event's place on its card");
        }
        await capture.press("back");
        await page.waitForTimeout(1000);
        await shot("back on the event");
      },
    },
    {
      id: "agent",
      title: "The agent's Maps cards in the conversation",
      stories: ['spec/app/maps/index.md, "Story: Let the agent help with Maps"'],
      world: placesCard,
      async run(capture) {
        const { page, shot } = capture;
        const ask = page.getByRole("textbox", { name: /Message Alpha|Ask Alpha/ }).first();
        await ask.click();
        await ask.fill("Find me a cafe by the harbour");
        await ask.press("Enter");
        await page.getByText("Here are two places by the harbour.").waitFor({ timeout: 30_000 });
        await page.waitForTimeout(1000);
        await shot("the agent's places card");
        await page.getByRole("button", { name: /harbour/i }).last().click();
        await page.getByRole("region", { name: "Maps" }).waitFor();
        await page.waitForTimeout(1500);
        await shot("the card opened its search in Maps");
        await listed(page, "Harbour Gallery").click();
        await shot("the place the agent may be told of");
      },
    },
    {
      id: "agent-locate",
      title: "The agent's locate cards: near me, and where directions start",
      stories: ['spec/app/maps/index.md, "Story: Let the agent help with Maps"'],
      world: oneRoute,
      async run(capture) {
        const { page, shot, world, press } = capture;
        const near = "I need your precise location to search near you for “gallery”. If the phone can't get a location fix, name a place or area to search near instead, such as “gallery near the Ferry Building”.";
        const from = "I need your precise location to start the route to Harbour Cafe.";
        repliesWith(world, near, { kind: "locate", intent: "place-near", prompt: near, query: "gallery" });
        await say(page, "Is there a gallery near me?");
        await page.getByText("I need your precise location to search near you").first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("the agent's card for a search near me");
        await page.getByText("“gallery” near you").first().click();
        await page.getByRole("region", { name: "Maps" }).waitFor();
        await page.waitForTimeout(4000);
        await shot("the near-me card tapped: its search in Maps");
        await press("home");
        repliesWith(world, from, { kind: "locate", intent: "route-origin", prompt: from, destination: carded(harbour) as Json, travelMode: "drive" });
        await say(page, "Take me to Harbour Cafe");
        await page.getByText(from).first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("the agent's card for directions from my location");
        await page.getByText("Directions to Harbour Cafe").first().click();
        await page.getByRole("region", { name: "Maps" }).waitFor();
        await page.waitForTimeout(4000);
        await shot("the directions card tapped: what Maps opens");
      },
    },
    {
      id: "agent-handoff",
      title: "The agent's hand-off cards: directions, and a place shared",
      stories: ['spec/app/maps/index.md, "Story: Let the agent help with Maps"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const { latitude, longitude } = harbour.coordinate;
        const label = encodeURIComponent(harbour.name);
        const at = `${String(latitude)},${String(longitude)}`;
        const link = (handoffKind: "share" | "navigate", appleMapsUri: string, webUri: string, more: { readonly [key: string]: Json }): Json => ({ kind: "handoff", handoffKind, place: carded(harbour) as Json, geoUri: `geo:${at}?q=${at}(${label})`, appleMapsUri, webUri, ...more });
        repliesWith(world, `Here are directions to Harbour Cafe. Open them in your maps app to navigate.\n${osmCredit}`,
          link("navigate", `https://maps.apple.com/?daddr=${at}&dirflg=d`, `https://www.openstreetmap.org/directions?to=${String(latitude)}%2C${String(longitude)}`, {}));
        await say(page, "Start directions to Harbour Cafe");
        await page.getByText("Here are directions to Harbour Cafe.").first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("the agent's directions as a link, told as text");
        repliesWith(world, `Shared Harbour Cafe: geo:${at}?q=${at}(${label})`,
          link("share", `https://maps.apple.com/?ll=${at}&q=${label}`, `https://www.openstreetmap.org/?mlat=${String(latitude)}&mlon=${String(longitude)}#map=17/${String(latitude)}/${String(longitude)}`, { sharedAt: new Date().toISOString() }));
        await say(page, "Yes, share the location of Harbour Cafe.");
        await page.getByText("Shared Harbour Cafe:").first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("the agent's location link, told as text");
        await page.getByText("Location link for Harbour Cafe").first().click();
        await page.waitForTimeout(4000);
        await shot("the location link's card tapped: what Maps opens");
      },
    },
    {
      id: "agent-read",
      title: "The agent asks to read the place on the card: no question is put to me",
      stories: ['spec/app/maps/index.md, "Story: Let the agent help with Maps"'],
      world: readAsked,
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await cafe(page);
        await page.waitForTimeout(1500);
        await askedToRead(page);
        await shot("the agent asked to read the place on the card: no question to approve or refuse");
        await button(page, "Minimize chat").click();
        await page.waitForTimeout(1000);
        await shot("Maps itself: the card alone, no question on it");
      },
    },
    {
      id: "agent-read-declined",
      title: "The agent's read of the place, declined in Agent activity",
      stories: ['spec/app/maps/index.md, "Story: Let the agent help with Maps"'],
      world: readAsked,
      async run(capture) {
        const { page, shot, world, press, open } = capture;
        await openMaps(capture);
        await cafe(page);
        await page.waitForTimeout(1500);
        await askedToRead(page);
        await button(page, "Minimize chat").click();
        await press("home");
        await open("Settings");
        await button(page, "About").click();
        await button(page, /Agent activity/).click();
        await page.waitForTimeout(2500);
        await shot("Agent activity: the read of my place waits, with Decline and no Approve");
        await button(page, /^Decline/).click();
        await page.waitForTimeout(2500);
        await shot("declined there: nothing shared");
        const { rejections, receipts } = world.telephony.textReview ?? { rejections: [], receipts: [] };
        if (rejections.length !== 1 || receipts.length !== 0) throw new Error("The read was not refused");
      },
    },
    {
      id: "agent-read-changed",
      title: "The place on the card changes before I approve the agent's read",
      stories: ['spec/app/maps/index.md, "Story: Let the agent help with Maps"'],
      world: readAsked,
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await cafe(page);
        await page.waitForTimeout(1500);
        await askedToRead(page);
        await button(page, "Minimize chat").click();
        await button(page, "Close place").click();
        await listed(page, "Harbour Gallery").click();
        await page.getByRole("heading", { name: "Harbour Gallery" }).waitFor();
        await button(page, "Open conversation").click();
        await page.waitForTimeout(2500);
        await shot("another place on the card since: the agent's read never put to me");
      },
    },
    {
      id: "agent-read-route",
      title: "The agent asks to read the route I am guided along",
      stories: ['spec/app/maps/index.md, "Story: Let the agent help with Maps"'],
      world(world) {
        oneRoute(world);
        readAsked(world);
      },
      async run(capture) {
        const { page, shot } = capture;
        await openMaps(capture);
        await directions(page);
        await askedToRead(page);
        await shot("the agent asked to read the route shown: no question to approve or refuse");
      },
    },
    {
      id: "agent-route",
      title: "The agent's route in the conversation, and its place card over navigation",
      stories: ['spec/app/maps/index.md, "Story: Let the agent help with Maps"'],
      world: oneRoute,
      async run(capture) {
        const { page, shot, world } = capture;
        repliesWith(world, "Here is the way.", { kind: "route", origin: carded(gallery) as Json, destination: carded(harbour) as Json, travelMode: "drive", distanceMeters: 1900, durationSeconds: 420, warnings: ["No live traffic."], alternatives: [{ distanceMeters: 1900, durationSeconds: 420, recommended: true }], attribution: osmCredit });
        await say(page, "How do I get from the gallery to the cafe?");
        await page.getByText("Here is the way.").waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("the agent's route: told in the conversation, no approval asked");
        await page.getByText("Route to Harbour Cafe").first().click();
        await page.waitForTimeout(2500);
        await shot("the route card tapped");
        const minimize = button(page, "Minimize chat");
        if (await minimize.isVisible()) await minimize.click();
        if (!(await page.getByRole("region", { name: "Maps" }).isVisible())) await openMaps(capture);
        await page.waitForTimeout(1000);
        await shot("Maps itself: no route proposed there");
        await directions(page);
        await button(page, "Start").click();
        await button(page, "End navigation").waitFor();
        placesCard(world);
        await say(page, "Find me a cafe by the harbour");
        await page.getByText("Here are two places by the harbour.").first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("a places card in the conversation over navigation");
        await page.getByText("Places for “harbour”").first().click();
        await page.waitForTimeout(2500);
        await shot("the card tapped: navigation is never replaced");
      },
    },
  ],
  unreachable: [
    {
      story: 'spec/app/maps/index.md, "Story: Come from a Calendar event"',
      why: "Calendar leaves the event's place under alpha.calendar.maps.place (apps/app/src/calendar/calendar.vibe:180) and opens Maps, but nothing in apps/app/src/maps reads that key: enteredFromEvent (apps/app/src/maps/maps.vibe:779) has no caller, so Maps opens bare, the event's place never reaches its card and Back to event (apps/app/src/maps/Maps.tsx:414, :662) is never drawn.",
    },
  ],
};
