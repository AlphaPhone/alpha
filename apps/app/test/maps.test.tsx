// @vitest-environment happy-dom
import { serializeMapsCard } from "@elizaos/plugin-maps-client";
import { Effect } from "effect";
import { act } from "react";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Reply } from "../gen/app__assistant__reply.effect.vibe";
import { Machine as Screen, type Maps as ScreenState } from "../gen/app__maps.effect.vibe";
import { alwaysTheConnectionKeepsItsRules, alwaysTheTripKeepsItsRules, canAnswerRoute, canLocationFix } from "../gen/app__maps.ts";
import { Machine as Credits } from "../gen/app__maps__credits.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { Machine as Canvas } from "../gen/app__shell__keyboard.effect.vibe";
import { Machine as Layers } from "../gen/app__shell__layers.effect.vibe";
import { listed as layerListed } from "../gen/app__shell__layers.ts";
import assistant from "../src/assistant/index.tsx";
import { screenShown } from "../src/assistant/screen-control.vibe";
import { Atlas } from "../src/maps/atlas.vibe";
import { mapsSelected, readSelected } from "../src/maps/agent.vibe";
import { coordinateOf, measured, meters, pointIn, pointOf, toLine } from "../src/maps/geometry.ts";
import { handToMaps } from "../src/maps/handoff.ts";
import maps from "../src/maps/index.tsx";
import { handedOver, tile, tileAhead } from "../src/maps/maps.vibe";
import { navigated } from "../src/maps/relay.vibe";
import type { Alpha } from "../src/runtime/area.tsx";
import { button, closeAll, drawn, fill, hardware, later, only, open, openOver, press, pressOnTop, seen, underAct, until } from "./alpha.tsx";
import { cloudPlace, cloudRoute, gallery, harbour, move, speech } from "./fakes/maps.ts";
import { alphaImage, scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";
import { submitTyped } from "./review-support.tsx";

underAct();
afterEach(closeAll);

const withMaps = only("home", "view:Maps");

/** Press Enter in the field whose accessible name is `name`. */
const enter = (name: string) => drawn(() => {
  const field = [...document.querySelectorAll("input")].find((found) => found.getAttribute("aria-label") === name);
  if (!field?.form) throw new Error(`no form around ${name}`);
  field.form.requestSubmit();
});

/** Open Maps from the shell, as Home's tile or the agent does. */
const showMaps = (alpha: Alpha) => drawn(() =>
  alpha.runtime.runPromise(Effect.ignore(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Maps" })))),
);

async function onMaps(world: ReturnType<typeof scene>) {
  const running = await open(world, withMaps);
  await showMaps(running.alpha);
  return { ...running, runtime: maps.runtime(running.alpha) };
}

async function typeMapSearch(text: string) {
  await drawn(() => { document.querySelector<HTMLInputElement>('input[aria-label="Search Maps"]')?.focus(); });
  await fill("Search Maps", text);
}

async function askFromHome(world: ReturnType<typeof scene>, prompt: string) {
  const { alpha } = await open(world, only("home", "assistant", "view:Maps"));
  const chat = assistant.runtime(alpha);
  await until(alpha, chat, Composer, (s) => s.slot === "Open");
  await until(alpha, chat, Conversation, (s) => s.ready);
  const composer = () => document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']");
  await drawn(() => vi.waitFor(() => expect(composer()).not.toBeNull()));
  if (composer()?.hidden) await press("Type");
  await submitTyped(alpha, chat, prompt);
  return { alpha, chat };
}

/** The places the results list shows, by name. */
const results = () => [...document.querySelectorAll("section[aria-label=Maps] button")].map((found) => found.getAttribute("aria-label")).filter((name) => name?.startsWith("Harbour"));

/** Open Maps on `world` and wait until its provider is installed (or `ready` holds). */
async function openMaps(world: ReturnType<typeof scene>, ready: boolean | ((s: ScreenState) => boolean) = true) {
  const running = await open(world, withMaps);
  await showMaps(running.alpha);
  await drawn(() => import("../src/maps/Maps.tsx"));
  const runtime = maps.runtime(running.alpha);
  if (typeof ready === "function") await until(running.alpha, runtime, Screen, ready);
  else if (ready) await until(running.alpha, runtime, Screen, (s) => s.link.provider !== 0);
  return { ...running, runtime };
}

async function openGoogleMaps(world: ReturnType<typeof scene>, { tiles, savedCount }: { tiles: boolean; savedCount?: number }) {
  if (!world.maps.coverage.available) throw new Error("expected available coverage");
  world.maps.coverage = {
    ...world.maps.coverage,
    providerId: "eliza-cloud-google",
    capabilities: { ...world.maps.coverage.capabilities, map: tiles },
    ...(tiles ? { tiles: { urlTemplate: "/api/v1/maps/tiles/{z}/{x}/{y}", mapType: "roadmap", minZoom: 0, maxZoom: 22, tileSize: 256, attribution: "Google" } } : {}),
  };
  return openMaps(world, (s) => s.link.google && (savedCount === undefined || s.saved.length === savedCount));
}

/** Focus Search Maps, submit `query`, and wait for search results or a dropped pin. */
async function searchFor(alpha: Alpha, runtime: ReturnType<typeof maps.runtime>, query: string, pin = false) {
  await typeMapSearch(query);
  await enter("Search Maps");
  await until(alpha, runtime, Screen, (s) => (pin ? s.place !== 0 : s.search.status === "Loaded"));
}

async function pickDirectionsOrigin(alpha: Alpha, runtime: ReturnType<typeof maps.runtime>, query: string, option: string) {
  await press("Directions");
  await fill("Starting point", query);
  await enter("Starting point");
  await until(alpha, runtime, Screen, (s) => s.origins.status === "Loaded" && s.originsFound === 1);
  await press(option);
}

async function startHarbourGuidance(world: ReturnType<typeof scene>, ready: (s: ScreenState) => boolean = (s) => s.trip.guidance === "Going") {
  const start = { latitude: 43.7300, longitude: 7.4200 };
  world.maps.routes = [cloudRoute("fast", start, harbour.coordinate, 600, 3)];
  const mounted = await openMaps(world);
  await searchFor(mounted.alpha, mounted.runtime, "harbour");
  await press("Harbour Cafe");
  await press("Directions");
  await until(mounted.alpha, mounted.runtime, Screen, (s) => s.trip.route !== 0);
  await press("Start");
  await until(mounted.alpha, mounted.runtime, Screen, ready);
  return mounted;
}

async function arriveAtHarbour(world: ReturnType<typeof scene>, alpha: Alpha, runtime: ReturnType<typeof maps.runtime>) {
  move(world.maps, harbour.coordinate.latitude, harbour.coordinate.longitude, 8, world.now);
  await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Arrived" && s.link.locator === "Nobody");
}

describe("Maps on a phone", () => {
  // spec/app/maps/navigation.md, "Story: Reroute"
  // spec/app/maps/index.md, "Story: Keep the trip's and the connection's rules"
  it("Keeps directions on screen while rerouting and refuses the old journey's late route", async () => {
    const world = { ...scene(), phone: true };
    const { alpha, runtime } = await startHarbourGuidance(world, (s) => s.trip.guidance === "Going" && s.link.locator === "Guide" && s.trip.service === "Running");
    const snapshot = async () => {
      const state = await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
      expect(alwaysTheTripKeepsItsRules(state)).toBe(true);
      expect(alwaysTheConnectionKeepsItsRules(state)).toBe(true);
      return state;
    };
    const previous = (await snapshot()).trip;
    const delayed = Promise.withResolvers<void>();
    onTestFinished(() => delayed.resolve());
    world.maps.routeAnswer = delayed.promise;
    const from = { latitude: 43.735, longitude: 7.415 };
    world.maps.routes = [cloudRoute("detour", from, harbour.coordinate, 950, 5)];
    move(world.maps, from.latitude, from.longitude, 8, world.now);
    await until(alpha, runtime, Screen, (s) => s.trip.rerouting);
    await vi.waitFor(() => expect(world.maps.asked.filter((r) => r.path.endsWith("/routes"))).toHaveLength(2));
    expect(document.body.textContent).toContain("Rerouting");
    const pending = (await snapshot()).trip;
    expect([pending.route, pending.turns, pending.journey]).toEqual([previous.route, previous.turns, previous.journey]);
    delayed.resolve();
    await until(alpha, runtime, Screen, (s) => !s.trip.rerouting && s.trip.route === pending.plan.ticket && s.trip.turns === 5);
    expect(document.body.textContent).not.toContain("Rerouting");
    const replacement = (await snapshot()).trip;
    expect(replacement.route).not.toBe(previous.route);
    const late = Promise.withResolvers<void>();
    onTestFinished(() => late.resolve());
    world.maps.routeAnswer = late.promise;
    move(world.maps, 43.724, 7.433, 8, world.now);
    await until(alpha, runtime, Screen, (s) => s.trip.rerouting);
    await vi.waitFor(() => expect(world.maps.asked.filter((r) => r.path.endsWith("/routes"))).toHaveLength(3));
    const stale = (await snapshot()).trip.plan.ticket;
    const cleanup = Promise.withResolvers<void>();
    onTestFinished(() => cleanup.resolve());
    world.maps.clearAnswer = cleanup.promise;
    await press("End navigation");
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Stopped");
    await vi.waitFor(() => expect(world.maps.guidance.session).toBeUndefined());
    world.maps.here = { ...from, accuracy: 8 };
    await press("Start");
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Going" && s.trip.journey > previous.journey);
    await vi.waitFor(() => expect(world.maps.watches.size).toBe(2));
    cleanup.resolve();
    await vi.waitFor(() => expect(world.maps.watches.size).toBe(1));
    late.resolve();
    await drawn(() => undefined);
    const restarted = await snapshot();
    expect(canAnswerRoute(restarted, stale, true, 5, 1)).toBe(false);
    expect(restarted.trip.route).toBe(replacement.route);
  });

  it.each(["completed reply", "card tap"])('Passes the directions to the nearest Starbucks to standalone Maps via %s (spec/app/maps/index.md, "Story: Let the agent help with Maps"; spec/app/assistant/index.md, "A complete reply may open one view, once, while the screen it was asked from still shows")', async (opensFrom) => {
    const world = { ...scene(), phone: true };
    const originalUrl = window.location.href;
    window.history.replaceState(null, "", "?surface=overlay");
    onTestFinished(() => {
      window.history.replaceState(null, "", originalUrl);
      vi.unstubAllGlobals();
    });
    const openAppIntent = vi.fn((_uri: string, _claimId: string, _payloadJson: string) => true);
    vi.stubGlobal("AlphaOverlayNative", {
      setTouchableRegions: () => undefined, setFocusable: () => undefined, dismiss: () => undefined, openAppIntent,
    });
    const place = { name: "Starbucks", provider: "eliza-cloud", providerPlaceId: "test:near-star", categories: ["coffee_shop"] };
    const coordinates = { latitude: 43.731, longitude: 7.421 };
    const destination = { ...place, coordinates };
    const reply = serializeMapsCard({
      kind: "handoff", handoffKind: "navigate", place: { ...place, ...coordinates },
      geoUri: "geo:43.731,7.421", appleMapsUri: "https://maps.apple.com/?daddr=43.731,7.421",
      webUri: "https://www.openstreetmap.org/directions?to=43.731%2C7.421",
    });
    const done = Promise.withResolvers<void>();
    world.ask.holdDoneAfterReady = done.promise;
    world.ask.nextReplyChunks = [reply];
    world.ask.nextReplyProvisional = true;
    if (opensFrom === "completed reply") {
      world.ask.nextActions = () => [{ action: "MAPS_NAVIGATION_START", data: { state: "handoff", destination, travelMode: "drive" } }];
    }
    const { alpha } = await openOver(fakeWorld(world), only("assistant"), { world, surface: { mode: "overlay" } });
    const chat = assistant.runtime(alpha);
    await until(alpha, chat, Composer, (s) => s.slot === "Open");
    await until(alpha, chat, Conversation, (s) => s.ready && s.observing && !s.context.sensitive);
    await drawn(() => vi.waitFor(() => expect(document.querySelector("textarea[aria-label='Message Alpha']")).not.toBeNull()));
    if (document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']")?.hidden) await press("Type");
    await fill("Message Alpha", "Give me directions to the nearest starbucks");
    await drawn(() => vi.waitFor(() => expect(button("Send")?.disabled).toBe(false)));
    await press("Send");
    try {
      await until(alpha, chat, Reply, (s) => !s.provisional && s.shown === reply.length);
      expect(openAppIntent).not.toHaveBeenCalled();
    } finally {
      done.resolve();
    }
    if (opensFrom === "card tap") {
      await until(alpha, chat, Conversation, (s) => s.turn.reply === "Complete");
      expect(openAppIntent).not.toHaveBeenCalled();
      await drawn(() => vi.waitFor(() => expect(button("Directions to Starbucks")).toBeDefined()));
      await press("Directions to Starbucks");
    }
    await drawn(() => vi.waitFor(() => expect(openAppIntent).toHaveBeenCalledTimes(1)));
    const opened = openAppIntent.mock.calls[0];
    if (opened === undefined) throw new Error("The native overlay did not open Maps.");
    const [uri, claimId, payloadJson] = opened;
    expect(uri).toBe("alpha://maps/");
    expect(JSON.parse(payloadJson)).toEqual({ view: "Maps", mapsDirections: { kind: "start", request: { destination, travelMode: "drive" } } });
    if (opensFrom === "completed reply") await until(alpha, chat, Conversation, (s) => s.opening.outcome === "Sent");
    await drawn(() => {
      window.dispatchEvent(new CustomEvent("alpha-action-result", { detail: { claimId, switched: true, resultJson: '{"mapsDirections":"awaiting-confirmation"}' } }));
    });
    if (opensFrom === "completed reply") await until(alpha, chat, Conversation, (s) => s.opening.outcome === "Confirmed");
    else expect(button("Directions to Starbucks")).toBeUndefined();
    expect(openAppIntent).toHaveBeenCalledTimes(1);
  });

  it.each(["completed reply", "card tap"])('Open directions to the nearest Starbucks via %s and start guidance in Maps (spec/app/maps/index.md, "Story: Let the agent help with Maps"; spec/app/maps/index.md, "Story: Navigate")', async (opensFrom) => {
    const world = { ...scene(), phone: true };
    const start = { latitude: 43.73, longitude: 7.42 };
    const farther = cloudPlace("test:far-star", "Starbucks", 43.738, 7.425);
    const nearest = cloudPlace("test:near-star", "Starbucks", 43.731, 7.421, undefined, { address: "Nearby branch, Monaco" });
    world.maps.places = [farther, nearest];
    world.maps.routes = [cloudRoute("starbucks", start, nearest.coordinate, 140, 3)];
    const destination = {
      name: nearest.name, provider: "eliza-cloud", providerPlaceId: nearest.id,
      formattedAddress: "Nearby branch, Monaco", categories: ["coffee_shop"],
    };
    const completed = Promise.withResolvers<void>();
    world.ask.holdDoneAfterReady = completed.promise;
    if (opensFrom === "completed reply") world.ask.nextActions = () => [{
      action: "MAPS_NAVIGATION_START",
      data: { state: "handoff", travelMode: "drive", destination: { ...destination, coordinates: nearest.coordinate } },
    }];
    const card = serializeMapsCard({
      kind: "handoff",
      handoffKind: "navigate",
      place: { ...destination, ...nearest.coordinate },
      geoUri: "geo:43.731,7.421",
      appleMapsUri: "https://maps.apple.com/?daddr=43.731,7.421",
      webUri: "https://www.openstreetmap.org/directions?to=43.731%2C7.421",
    });
    world.ask.nextReplyChunks = [card];
    world.ask.nextReplyProvisional = true;
    const { alpha, chat } = await askFromHome(world, "Give me directions to the nearest starbucks");
    const runtime = maps.runtime(alpha);
    try {
      await until(alpha, chat, Reply, (s) => !s.provisional && s.shown === card.length);
      expect(world.maps.asked).toEqual([]);
      expect(document.querySelector("section[aria-label=Maps]")).toBeNull();
    } finally {
      completed.resolve();
    }

    if (opensFrom === "card tap") {
      await until(alpha, chat, Reply, (s) => s.status === "Settled");
      await drawn(() => vi.waitFor(() => expect(button("Directions to Starbucks")).toBeDefined()));
      await press("Directions to Starbucks");
    }
    await until(alpha, runtime, Screen, (s) => s.directions && s.trip.route !== 0);
    expect(world.maps.asked.filter(({ path }) => path === "/api/v1/maps/places/search" || path === "/api/v1/maps/routes").map(({ body }) => body))
      .toEqual([{ from: start, to: nearest.coordinate, mode: "drive" }]);
    expect(world.maps.guidance.session).toBeUndefined();
    await drawn(() => import("../src/maps/Maps.tsx"));
    await press("Start");
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Going" && s.trip.service === "Running");
    expect(world.maps.guidance.session).toBe("alpha-maps-1");
  });

  it('Show the nearest Starbucks on the map from Home: the reply that shows a place brings Maps forward on it (spec/app/maps/index.md, "Story: Let the agent help with Maps"; spec/app/maps/index.md, "A map card in the conversation opens its place on the phone\'s map once Maps is on screen, never over navigation")', async () => {
    const world = { ...scene(), phone: true };
    const nearest = cloudPlace("test:near-star", "Starbucks", 43.731, 7.421, undefined, { address: "Nearby branch, Monaco" });
    world.maps.places = [nearest];
    const place = { name: nearest.name, provider: "eliza-cloud", providerPlaceId: nearest.id, formattedAddress: "Nearby branch, Monaco", categories: ["coffee_shop"] };
    world.ask.nextActions = () => [{ action: "MAPS_SELECT", data: { place: { ...place, coordinates: nearest.coordinate } } }];
    world.ask.nextReplyChunks = [serializeMapsCard({ kind: "place", place: { ...place, ...nearest.coordinate }, attribution: null })];
    const { alpha } = await askFromHome(world, "Show it on the map");
    await until(alpha, maps.runtime(alpha), Screen, (s) => s.place !== 0 && !s.trip.away && !s.directions);
    expect([(await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.get()))).trail.at(-1), world.maps.asked.filter(({ path }) => path === "/api/v1/maps/routes")])
      .toEqual(["Maps", []]);
  });

  it('A search near the owner with no location fix says so on its card and leaves the screen alone (spec/app/maps/index.md, "Story: Let the agent help with Maps"; spec/app/maps/index.md, "The agent\'s search shows its cards in the conversation and leaves the screen alone")', async () => {
    const world = { ...scene(), phone: true };
    const prompt = "I need your precise location to search near you for “coffee shop”. If the phone can't get a location fix, name a place and I'll search there.";
    world.ask.nextReplyChunks = [serializeMapsCard({ kind: "locate", intent: "place-near", prompt, query: "coffee shop" })];
    const { alpha, chat } = await askFromHome(world, "Find coffee shops near me");
    await until(alpha, chat, Reply, (s) => s.status === "Settled");
    const log = () => document.querySelector("section[aria-label='Ask Alpha'] [role=log]")?.textContent ?? "";
    await drawn(() => vi.waitFor(() => expect(log()).toContain(prompt)));
    expect([log().includes("“coffee shop” near you"), document.querySelector("section[aria-label=Maps]"), world.maps.asked]).toEqual([true, null, []]);
  });

  it("Refuses mismatched Cloud places before they reach the map or saved places (spec/app/maps/connection.md, \"Google's content is drawn only on Google's own map, whose only credit is the Google Maps badge\"; spec/app/maps/index.md, \"Only the newest search's answer is shown: results, none, or a failure\")", async () => {
    const world = scene();
    const { alpha, runtime } = await openMaps(world);
    const store = await runtime.runPromise(Atlas);
    const open = { providerId: harbour.providerId, attribution: harbour.attribution };
    const google = { providerId: "google", attribution: "Google Maps" };
    const replies = [
      { ...google, places: [{ ...harbour, ...google }] },
      { ...open, places: [harbour, { ...gallery, ...google }] },
      { ...open, places: [{ ...gallery, attribution: google.attribution }] },
      { ...open, providerId: "other-open", places: [harbour] },
    ];
    for (const [index, reply] of replies.entries()) {
      world.maps.reply = (_, url) => url.pathname === "/api/v1/maps/places/search" ? Response.json(reply) : undefined;
      const query = "harbour " + index;
      await typeMapSearch(query);
      await enter("Search Maps");
      await until(alpha, runtime, Screen, (s) => s.query === query && s.search.status === "Failed" && s.results === 0);
      expect(results()).toEqual([]);
      expect(store.snapshot().spots.size).toBe(0);
    }
    delete world.maps.reply;
    await searchFor(alpha, runtime, "harbour");
    expect(results()).toEqual(["Harbour Cafe", "Harbour Gallery"]);
  });

  it("Rejects details for a different place and a mixed set of alternatives (spec/app/maps/index.md, \"A place's details are read from its provider once it is on the card, and shown only while it still is\"; spec/app/maps/index.md, \"The provider's routes are listed in order, and choosing one shows it and sends no new request\")", async () => {
    const world = { ...scene(), phone: true };
    const direct = cloudRoute("fast", { latitude: 43.73, longitude: 7.42 }, harbour.coordinate, 400, 3);
    world.maps.routes = [direct];
    const { alpha, runtime } = await openMaps(world);
    await searchFor(alpha, runtime, "harbour");
    const store = await runtime.runPromise(Atlas);
    const before = store.snapshot().spots;
    const open = { providerId: harbour.providerId, attribution: harbour.attribution };
    world.maps.reply = (_, url) => url.pathname === "/api/v1/maps/places/details"
      ? Response.json({ ...open, place: { ...gallery, name: "Another place" } }) : undefined;
    await press("Harbour Cafe");
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && s.details.status === "Failed");
    expect(store.snapshot().spots).toEqual(before);
    expect(button("Directions")).toBeUndefined();
    await press("Close place");
    await until(alpha, runtime, Screen, (s) => s.place === 0 && s.results === 2);
    world.maps.reply = (_, url) => {
      if (url.pathname === "/api/v1/maps/routes") return Response.json({
        ...open, routes: [direct, { ...direct, id: "alternate", providerId: "google", attribution: "Google Maps" }],
      });
      return undefined;
    };
    await press("Harbour Cafe");
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && s.details.status === "Loaded");
    await press("Directions");
    await until(alpha, runtime, Screen, (s) => s.trip.plan.status === "Failed" && s.trip.route === 0);
    expect(store.snapshot().ways.size).toBe(0);
    delete world.maps.reply;
    await press("Walk");
    await until(alpha, runtime, Screen, (s) => s.trip.travel === "Walk" && s.trip.plan.status === "Loaded");
  });

  it("Rejects directions for another trip without losing the last usable route (spec/app/maps/index.md, \"The route's answer is the trip's, and a new route is put to the owner when the agent proposed it\"; spec/app/maps/navigation.md, \"A failed request keeps the route already shown\")", async () => {
    const world = { ...scene(), phone: true };
    const direct = cloudRoute("direct", { latitude: 43.73, longitude: 7.42 }, harbour.coordinate, 600, 3);
    const walking = { ...direct, mode: "walk" } as const;
    const { alpha, runtime } = await openMaps(world);
    const store = await runtime.runPromise(Atlas);
    const trip = async () => (await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).trip;
    function reply(routes: readonly (typeof direct)[]) {
      world.maps.reply = (_, url) => url.pathname === "/api/v1/maps/routes"
        ? Response.json({ providerId: direct.providerId, attribution: direct.attribution, routes }) : undefined;
    }
    await searchFor(alpha, runtime, "harbour");
    await press("Harbour Cafe");
    await until(alpha, runtime, Screen, (s) => s.details.status === "Loaded");
    reply([{ ...direct, to: gallery.coordinate }]);
    await press("Directions");
    await until(alpha, runtime, Screen, (s) => s.trip.plan.status === "Failed" && s.trip.route === 0);
    expect(store.snapshot().ways.size).toBe(0);
    reply([walking]);
    await press("Walk");
    await until(alpha, runtime, Screen, (s) => s.trip.travel === "Walk" && s.trip.plan.status === "Loaded");
    const shown = (await trip()).route;
    const original = store.way(shown, 0);
    expect(original?.turns).toHaveLength(3);
    for (const [travel, routes] of [
      ["Drive", [{ ...direct, from: gallery.coordinate }]],
      ["Walk", [direct]],
      ["Drive", [direct, { ...direct, id: "other", to: gallery.coordinate }]],
      ["Walk", [walking, { ...walking, id: "empty", steps: [] }]],
      ["Drive", [{ ...direct, distanceMeters: 0 }]],
      ["Walk", [{ ...walking, durationSeconds: 0 }]],
      ["Drive", [{ ...direct, geometry: [direct.from, direct.from] }]],
      ["Walk", [{ ...walking, steps: [] }]],
    ] as const) {
      reply(routes);
      await press(travel);
      await until(alpha, runtime, Screen, (s) => s.trip.travel === travel && s.trip.plan.status === "Failed");
      const failed = await trip();
      expect(failed.route).toBe(shown);
      expect(store.way(failed.plan.ticket, 0)).toBeUndefined();
      expect(store.way(shown, 0)).toBe(original);
    }
    delete world.maps.reply;
    await press("Drive");
    await until(alpha, runtime, Screen, (s) => s.trip.route !== shown && s.trip.plan.status === "Loaded");
    await press("Start");
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Going");
  });

  it("Search for a place, get directions and navigate (spec/app/maps/index.md, \"Story: Search for a place\"; spec/app/maps/index.md, \"Story: Get directions\"; spec/app/maps/index.md, \"Story: Navigate\")", async () => {
    const world = { ...scene(), phone: true };
    const mapsScreen = () => screenShown("maps", 1, false, true, false)?.description;
    const start = { latitude: 43.7300, longitude: 7.4200 };
    world.maps.routes = [cloudRoute("fast", start, harbour.coordinate, 400, 3), cloudRoute("scenic", start, harbour.coordinate, 500, 4)];
    // spec/app/maps/index.md, "Opening Maps, the network returning or Retry reads the coverage when no provider works, and leaves a working one alone"
    const { alpha, runtime } = await openMaps(world, (s) => s.link.provider !== 0 && s.link.offer.walk && !s.link.offer.transit);

    // spec/app/maps/connection.md, "Retry draws a broken map again on a new surface": this page has no WebGL, so MapLibre cannot draw
    await until(alpha, runtime, Screen, (s) => s.link.surface === "Broken");
    expect(document.querySelector("[role=application]")).not.toBeNull();
    await press("Retry map");
    await until(alpha, runtime, Screen, (s) => s.link.plane > 2 && s.link.surface === "Broken");

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works": the field's Search icon opens the search with the keyboard on its field
    await press("Search");
    await until(alpha, runtime, Screen, (s) => s.searching);
    expect(document.activeElement).toBe(document.querySelector("input[aria-label='Search Maps']"));

    // spec/app/maps/index.md, "Only the newest search's answer is shown: results, none, or a failure"
    await typeMapSearch("harbour");
    const typing = mapsScreen();
    expect(typing?.controls.find((control) => control.label === "Search Maps")).toMatchObject({ role: "field" });
    expect(JSON.stringify(typing)).not.toMatch(/harbour/i);
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.search.status === "Loaded" && s.results === 2);
    expect(results()).toEqual(["Harbour Cafe", "Harbour Gallery"]);
    expect(JSON.stringify(mapsScreen())).not.toMatch(/harbour|quai|grimaldi/i);
    const search = world.maps.asked.at(-1);
    expect([search?.path, (search?.body as { query?: string }).query, typeof search?.key]).toEqual(["/api/v1/maps/places/search", "harbour", "string"]);

    // spec/app/maps/index.md, "A result opens its place"
    await press("Harbour Cafe");
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && s.sheet === "Half");
    // spec/app/maps/index.md, "Story: Look at a place"
    expect(document.querySelector<HTMLInputElement>("input[aria-label='Search Maps']")?.value).toBe("harbour");

    // spec/app/assistant/context.md, "A turn names the place, route or search Maps shows as its selected object only while Maps is in front and nothing else is selected"
    const place = mapsScreen();
    expect(place?.controls.map((control) => control.label)).toContain("Directions");
    expect(JSON.stringify(place)).not.toMatch(/harbour|quai|monaco|377 93 15/i);

    // spec/app/maps/index.md, "A fix goes to whoever holds the location"
    await press("Directions");
    // spec/app/maps/navigation.md, "Story: Plan a route"
    await until(alpha, runtime, Screen, (s) => s.trip.route !== 0 && s.trip.origin === "MyLocation" && s.link.locator === "Nobody");
    expect(world.maps.asked.at(-1)?.body).toMatchObject({ from: start, to: harbour.coordinate, mode: "drive" });
    // spec/app/maps/index.md, "While Maps is in front the agent is told what it shows, a place, a route or a search, by a handle that names it on this phone only": a route from where the phone is is told as its destination alone
    const fromThePhone = await runtime.runPromise(mapsSelected());
    expect(fromThePhone?.kind).toBe("map-place");
    // spec/app/maps/index.md, "No place reaches the agent without the owner's approval of that place": the approved read of that route names its destination, never where the phone is
    const toldPlace = fromThePhone && await runtime.runPromise(readSelected({ type: "maps_read_selected", target: { kind: fromThePhone.kind, id: fromThePhone.id, revision: fromThePhone.revision } }, () => Promise.resolve(true)));
    expect(toldPlace).toMatchObject({ kind: "applied", result: { fields: { kind: "map-place", coordinate: harbour.coordinate } } });
    expect(JSON.stringify(toldPlace)).not.toContain("\"from\"");
    // spec/app/maps/index.md, "Maps opens without the disclosure, and the owner's tap for their location shows it"
    expect([button("Recenter"), Boolean(button("Use my location"))]).toEqual([undefined, true]);

    // spec/app/maps/index.md, "Directions are asked for a way of travelling the provider offers, and another way asks again from the same start"
    expect(button("Transit")?.getAttribute("aria-disabled")).toBe("true");
    await press("Walk");
    await until(alpha, runtime, Screen, (s) => s.trip.travel === "Walk" && s.trip.plan.status === "Loaded");
    expect(world.maps.asked.at(-1)?.body).toMatchObject({ mode: "walk" });

    // spec/app/maps/index.md, "The provider's routes are listed in order, and choosing one shows it and sends no new request"
    const route = mapsScreen();
    expect(route?.controls.map((control) => control.label)).toContain("Alternative 1");
    expect(JSON.stringify(route)).not.toMatch(/harbour|quai|head north|turn left|500 m/i);
    const asked = world.maps.asked.length;
    await press(/^Alternative 1, 1 min, /);
    await until(alpha, runtime, Screen, (s) => s.chosen === 1 && s.trip.turns === 4);
    expect(world.maps.asked.length).toBe(asked);

    // spec/app/maps/index.md, "Start guides along the route shown, with location allowed"
    await press("Start");
    // spec/app/maps/index.md, "Story: Keep the trip's and the connection's rules"
    const assertTripAndConnection = async () => {
      const state = await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
      expect(alwaysTheTripKeepsItsRules(state)).toBe(true);
      expect(alwaysTheConnectionKeepsItsRules(state)).toBe(true);
    };
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Going" && s.link.locator === "Guide");
    await assertTripAndConnection();

    // spec/app/maps/navigation.md, "A fix moves guidance only when it is precise, fresh and close: arrival within 25 meters, a turn passed within 40 meters or after two fixes beyond 60, the route left beyond 75"
    await arriveAtHarbour(world, alpha, runtime);
    await assertTripAndConnection();
    await until(alpha, runtime, Screen, () => world.maps.watches.size === 0);

    // spec/app/maps/index.md, "End stops guidance and its location and goes back to the directions"
    await press("End navigation");
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Stopped" && s.directions);

    // spec/app/maps/index.md, "Back leaves one mode: navigation to its directions, directions to the place, the place to the search, the search to the map"
    await hardware("back");
    await until(alpha, runtime, Screen, (s) => !s.directions && s.place !== 0);
    expect(Boolean(button("Recenter"))).toBe(true);
    await hardware("back");
    await until(alpha, runtime, Screen, (s) => s.place === 0 && s.searching && s.trip.route === 0);
    await hardware("back");
    await until(alpha, runtime, Screen, (s) => !s.searching && s.query === "" && s.recent[0] === "harbour");
    await press("Back");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
  });

  it("Keep guiding away from Maps (spec/app/maps/index.md, \"Story: Keep guiding away from Maps\"; spec/app/maps/navigation.md, \"Story: Keep guiding with the screen off\"; spec/app/maps/navigation.md, \"Story: Hear the next instruction\")", async () => {
    const heard = speech();
    const world = { ...scene(), phone: true };
    const start = { latitude: 43.7300, longitude: 7.4200 };
    world.maps.routes = [cloudRoute("fast", start, harbour.coordinate, 400, 3)];
    const { alpha, runtime } = await openMaps(world);
    await typeMapSearch("cafe");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.search.status === "Loaded" && s.results === 1);
    await press("Harbour Cafe");
    await press("Directions");
    await until(alpha, runtime, Screen, (s) => s.trip.route !== 0 && s.trip.plan.status === "Loaded");

    // spec/app/maps/index.md, "Start guides along the route shown, with location allowed"; spec/app/maps/index.md, "Android confirms or loses the service of this journey"
    await press("Start");
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Going" && s.trip.service === "Running" && s.following && s.trip.turn === 1);
    await expect.poll(() => [world.maps.guidance.session, world.maps.guidance.title, world.maps.guidance.text]).toEqual(["alpha-maps-1", "Navigating to Harbour Cafe", "Turn left"]);

    // spec/app/maps/index.md, "Guidance speaks the newest instruction with Maps on screen, once, and the instruction owed on coming back"; spec/app/maps/navigation.md, "An instruction is spoken for its turn and distance band: now within 50 meters, soon within 250, far beyond"
    const nextTurn = "In 80 meters, Turn left";
    await until(alpha, runtime, Screen, (s) => s.trip.speaking === 1);
    const spoken = [...heard.spoken];
    expect(spoken.filter((words) => words !== "Head north")).toEqual([nextTurn]);

    // spec/app/maps/index.md, "Guidance follows the phone until the owner moves the map, and Recenter follows it again": this page has no WebGL, so the owner's pan is told as the map tells it
    await act(async () => { await runtime.runPromise(Effect.ignore(Effect.flatMap(Screen, (screen) => screen.send({ type: "panMap" })))); });
    await until(alpha, runtime, Screen, (s) => !s.following);
    await press("Recenter");
    await until(alpha, runtime, Screen, (s) => s.following);

    // spec/app/maps/index.md, "Story: Keep guiding away from Maps": locking the phone is leaving
    await seen(false);
    await until(alpha, runtime, Screen, (s) => s.trip.away && s.trip.guidance === "Going");

    // spec/app/maps/navigation.md, "The next turn is spoken with Maps on screen, never while it is away, and the instruction owed is spoken on coming back"
    await until(alpha, runtime, Screen, (s) => s.trip.speaking === -1);
    expect(heard.spoken).toEqual(spoken);

    // spec/app/maps/index.md, "The notification of this journey opens Maps on its guidance, or stops it"
    world.maps.guidance.opened = true;
    await seen(true);
    await until(alpha, runtime, Screen, (s) => !s.trip.away && s.trip.guidance === "Going");
    await until(alpha, runtime, Screen, (s) => s.trip.speaking === 1);
    expect(heard.spoken).toEqual([...spoken, nextTurn]);
    await hardware("home");
    await until(alpha, runtime, Screen, (s) => s.trip.away && s.trip.service === "Running");
    world.maps.guidance.opened = "alpha-maps-99";
    await drawn(() => { window.dispatchEvent(new Event("alpha:maps-open")); });
    await vi.waitFor(() => expect(world.maps.guidance.opened).toBe(false));
    expect((await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).trip.away).toBe(true);
    world.maps.guidance.opened = true;
    world.maps.guidance.failNextRead = true;
    await drawn(() => { window.dispatchEvent(new Event("alpha:maps-open")); });
    await until(alpha, runtime, Screen, (s) => !s.trip.away && s.trip.guidance === "Going");
    expect(world.maps.guidance.opened).toBe(false);
    await seen(false);
    await until(alpha, runtime, Screen, (s) => s.trip.away);
    await drawn(() => { world.maps.guidance.stop?.("notification"); });
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Stopped" && s.guideNotice === "StoppedFromNotification" && s.link.locator === "Nobody");
    await seen(true);
    await until(alpha, runtime, Screen, (s) => !s.trip.away);
    expect(document.body.textContent).toContain("Navigation stopped");

    // spec/app/maps/index.md, "The owner is told why guidance ended when it was not by their own End": the service lost while away
    await press("Start");
    await until(alpha, runtime, Screen, (s) => s.trip.service === "Running" && s.guideNotice === "Quiet");
    await seen(false);
    await until(alpha, runtime, Screen, (s) => s.trip.away);
    await drawn(() => { world.maps.guidance.stop?.("task-removed"); });
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Stopped" && s.guideNotice === "PausedAway");
    await seen(true);
    await until(alpha, runtime, Screen, (s) => !s.trip.away);
    expect(document.body.textContent).toContain("Navigation paused");

    // spec/app/maps/index.md, "Arriving with Maps away is told once on the phone"
    await press("Start");
    await until(alpha, runtime, Screen, (s) => s.trip.service === "Running");
    await seen(false);
    await until(alpha, runtime, Screen, (s) => s.trip.away);
    const active = world.maps.guidance.session;
    expect(active).toBeDefined();
    const notice = Promise.withResolvers<void>();
    world.maps.arrivalAnswer = notice.promise;
    onTestFinished(() => notice.resolve());
    await arriveAtHarbour(world, alpha, runtime);
    await expect.poll(() => world.maps.guidance.arrivals).toEqual(["Arrived at Harbour Cafe."]);
    expect(world.maps.guidance.session).toBe(active);
    await drawn(() => notice.resolve());
    await expect.poll(() => world.maps.guidance.session).toBeUndefined();
    expect(world.maps.guidance.arrivals).toEqual(["Arrived at Harbour Cafe."]);
  });

  it('Stops the matching journey even if the arrival notice fails (spec/app/maps/index.md, "Arriving with Maps away is told once on the phone")', async () => {
    const world = { ...scene(), phone: true };
    const { alpha, runtime } = await startHarbourGuidance(world, (s) => s.trip.service === "Running");
    const notice = Promise.withResolvers<void>();
    onTestFinished(() => notice.resolve());
    world.maps.arrivalAnswer = notice.promise;
    await seen(false);
    await until(alpha, runtime, Screen, (s) => s.trip.away);
    await arriveAtHarbour(world, alpha, runtime);
    await expect.poll(() => world.maps.guidance.arrivals).toHaveLength(1);
    expect(world.maps.guidance.session).toBe("alpha-maps-1");
    await drawn(() => notice.reject(new Error("Notification unavailable")));
    await expect.poll(() => world.maps.guidance.session).toBeUndefined();
    expect(world.maps.guidance.arrivals).toHaveLength(1);
  });

  async function openPromptMapsWithHarbour() {
    const world = { ...scene(), phone: true };
    world.maps.allowed = "prompt";
    const why = "Maps uses your location for positioning and routing.";
    const now = (runtime: Awaited<ReturnType<typeof onMaps>>["runtime"]) => runtime.runPromise(Effect.flatMap(Screen, (machine) => machine.get()));
    const { alpha, runtime } = await onMaps(world);
    await until(alpha, runtime, Screen, (s) => s.link.known && s.link.provider !== 0);
    // spec/app/maps/index.md, "A query another app hands to Maps opens as a search, never over navigation"
    await drawn(() => { handToMaps("harbour"); });
    await until(alpha, runtime, Screen, (s) => s.search.status === "Loaded" && s.results === 2);
    return { world, alpha, runtime, why, now };
  }

  it("A handed search runs at once, and Recenter tells why before Android asks, then locates (spec/app/maps/index.md, \"Story: Use my location\")", async () => {
    const { world, alpha, runtime, why, now } = await openPromptMapsWithHarbour();
    expect(results()).toEqual(["Harbour Cafe", "Harbour Gallery"]);
    expect([(await now(runtime)).link.disclosed, document.body.textContent?.includes(why)]).toEqual([false, false]);

    // spec/app/maps/index.md, "Maps opens without the disclosure, and the owner's tap for their location shows it": Android is not asked yet
    await press("Recenter");
    await until(alpha, runtime, Screen, (s) => s.explaining);
    const shown = await now(runtime);
    expect([shown.link.location.asked, document.body.textContent?.includes(why)]).toEqual([false, true]);

    // spec/app/maps/index.md, "Continuing past the disclosure asks Android, once, and then locates"
    let answer = () => {};
    world.maps.answer = new Promise((settle) => { answer = settle; });
    await press("Continue");
    await until(alpha, runtime, Screen, (s) => s.link.prompting && s.owedLocate && !s.explaining);
    expect([Boolean(button("Recenter")), document.body.textContent?.includes(why)]).toEqual([true, false]);
    await drawn(() => { answer(); });
    await until(alpha, runtime, Screen, (s) => !s.link.prompting && s.link.session > shown.link.session && !s.owedLocate);
    expect(Boolean(button("Recenter"))).toBe(true);
  });

  it("A search handed over before Maps opens runs on the first open, on a later open and through another account (spec/app/maps/index.md, \"A query another app hands to Maps opens as a search, never over navigation\")", async () => {
    const world = { ...scene(), phone: true };
    const { alpha } = await open(world, withMaps);
    const runtime = maps.runtime(alpha);
    const searched = () => [results(), document.querySelector<HTMLInputElement>('input[aria-label="Search Maps"]')?.value];
    const handThenOpen = async () => {
      act(() => { handToMaps("harbour"); });
      await showMaps(alpha);
    };
    const leave = async () => {
      await hardware("back");
      await until(alpha, runtime, Screen, (s) => !s.searching);
      await hardware("back");
      await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
    };

    // spec/app/maps/index.md, "Another account hides every route, place and search of the last one, and ends its guidance": the first open reads the account after the query arrives, and the query waits through it
    await handThenOpen();
    await until(alpha, runtime, Screen, (s) => s.link.known && s.search.status === "Loaded" && s.results === 2);
    expect(searched()).toEqual([["Harbour Cafe", "Harbour Gallery"], "harbour"]);

    // spec/app/maps/index.md, "A query another app hands to Maps opens as a search, never over navigation": a later open takes the query once the machine is back on screen, though React first draws the last visit's state
    await leave();
    await handThenOpen();
    await until(alpha, runtime, Screen, (s) => s.search.status === "Loaded" && s.results === 2);
    expect(searched()).toEqual([["Harbour Cafe", "Harbour Gallery"], "harbour"]);

    // spec/app/maps/index.md, "Another account hides every route, place and search of the last one, and ends its guidance": signing out keeps the query unanswered, and signing in again sends it through the account's provider
    await leave();
    world.signedIn = false;
    await handThenOpen();
    await until(alpha, runtime, Screen, (s) => s.link.account === 0 && s.searching && s.query === "harbour" && s.waitingProvider);
    world.signedIn = true;
    await hardware("home");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
    await showMaps(alpha);
    await until(alpha, runtime, Screen, (s) => s.link.account !== 0 && s.search.status === "Loaded" && s.results === 2);
    expect(results()).toEqual(["Harbour Cafe", "Harbour Gallery"]);
  });

  it.each(["edits it", "chooses a pin"])('Retires a handed query when the owner %s before coverage arrives (spec/app/maps/index.md, "A query another app hands to Maps opens as a search, never over navigation")', async (action) => {
    const world = scene();
    const coverage = Promise.withResolvers<void>();
    onTestFinished(() => coverage.resolve());
    world.maps.coverageAnswer = coverage.promise;
    const { alpha, runtime } = await openMaps(world, (s) => s.link.known && s.link.coverage.status === "Loading");
    await drawn(() => runtime.runPromise(handedOver("harbour", 0)));
    await until(alpha, runtime, Screen, (s) => s.handedOver && s.waitingProvider);
    if (action === "chooses a pin") {
      await drawn(() => runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.send({ type: "menuPin", lat: 43_731_000, lng: 7_421_000 }))));
      await until(alpha, runtime, Screen, (s) => s.place !== 0 && !s.pinning);
      await drawn(() => coverage.resolve());
      await until(alpha, runtime, Screen, (s) => s.link.provider !== 0);
      await hardware("back");
      await until(alpha, runtime, Screen, (s) => s.searching && s.place === 0);
      await seen(false);
      await until(alpha, runtime, Screen, (s) => s.trip.away);
      await seen(true);
      await until(alpha, runtime, Screen, (s) => !s.trip.away);
      expect(world.maps.asked.filter(({ path }) => path === "/api/v1/maps/places/search")).toEqual([]);
    }
    await typeMapSearch("gallery");
    await until(alpha, runtime, Screen, (s) => s.pausing && s.typing === "gallery");
    await drawn(() => coverage.resolve());
    await until(alpha, runtime, Screen, (s) => s.link.provider !== 0);
    const typing = await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    expect([typing.handedOver, typing.waitingProvider, typing.query, typing.search.status]).toEqual([false, false, "", "Idle"]);
    await later(alpha, 350);
    await until(alpha, runtime, Screen, (s) => s.query === "gallery" && s.search.status === "Loaded");
    expect(results()).toEqual(["Harbour Gallery"]);
    const searches = world.maps.asked.filter(({ path }) => path === "/api/v1/maps/places/search");
    expect(searches).toHaveLength(1);
    expect(searches[0].body).toMatchObject({ query: "gallery" });
  });

  it("The location disclosure closes on Back, on leaving Maps and once Android allows location, and Recenter shows it again (spec/app/maps/index.md, \"Story: Use my location\")", async () => {
    const { alpha, runtime, why, now } = await openPromptMapsWithHarbour();
    const told = (grant: "Unasked" | "Granted") =>
      act(async () => { await runtime.runPromise(Effect.ignore(Effect.flatMap(Screen, (machine) => machine.send({ type: "observeLocation", grant })))); });
    const card = () => Boolean(document.body.textContent?.includes(why));

    // spec/app/maps/index.md, "Maps opens without the disclosure, and the owner's tap for their location shows it": Back closes it with the search
    await press("Recenter");
    await until(alpha, runtime, Screen, (s) => s.explaining);
    expect(card()).toBe(true);
    await hardware("back");
    await until(alpha, runtime, Screen, (s) => !s.searching);
    expect([(await now(runtime)).explaining, card()]).toEqual([false, false]);

    // spec/app/maps/index.md, "Maps opens without the disclosure, and the owner's tap for their location shows it": Leaving Maps closes it, so the next visit opens on the bare map with Recenter
    await press("Recenter");
    await until(alpha, runtime, Screen, (s) => s.explaining);
    await hardware("back");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
    await showMaps(alpha);
    await until(alpha, runtime, Screen, (s) => s.link.known && s.link.provider !== 0);
    expect([(await now(runtime)).explaining, card(), Boolean(button("Recenter"))]).toEqual([false, false, true]);

    // spec/app/maps/index.md, "Maps opens without the disclosure, and the owner's tap for their location shows it": An answer that leaves location unasked keeps it; one that allows location closes it
    await press("Recenter");
    await until(alpha, runtime, Screen, (s) => s.explaining);
    await told("Unasked");
    expect([(await now(runtime)).explaining, card()]).toEqual([true, true]);
    await told("Granted");
    await until(alpha, runtime, Screen, (s) => !s.explaining);
    expect([(await now(runtime)).link.disclosed, card()]).toEqual([false, false]);
  });

  it("Signed out, Maps asks Cloud nothing and says to sign in (spec/app/maps/index.md, \"Story: Connect through my cloud account\")", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, runtime } = await onMaps(world);
    // spec/app/maps/connection.md, "Signing in, out or to another account retires the provider and reads the new account's coverage"
    await until(alpha, runtime, Screen, (s) => s.link.account === 0 && s.link.basemap === "World");
    await later(alpha, 1000);
    expect(world.maps.asked).toEqual([]);

    // spec/app/maps/connection.md, "Signing in, out or to another account retires the provider and reads the new account's coverage": signing in later is seen when Maps comes back on screen
    world.signedIn = true;
    await hardware("back");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
    await showMaps(alpha);
    await until(alpha, runtime, Screen, (s) => s.link.known && s.link.account !== 0 && s.link.provider !== 0);
  });

  it('Recenter and the map credits yield while a raised sheet crowds a short keyboard viewport, and come back on a tall one (spec/app/maps/index.md, "Story: Search for a place"; spec/app/shell/keyboard.md, "Story: Type without the page turning sideways")', async () => {
    const { alpha, runtime } = await onMaps({ ...scene(), phone: true });
    const resizeViewport = (height: number) => drawn(() =>
      alpha.runtime.runPromise(Effect.ignore(Effect.flatMap(Canvas, (canvas) => canvas.send({ type: "resize", width: 412, height, visible: height })))),
    );
    const setSheet = (sheet: "Peek" | "Half") => drawn(() =>
      runtime.runPromise(Effect.ignore(Effect.flatMap(Screen, (m) => m.send({ type: "resize", sheet })))),
    );
    await until(alpha, runtime, Screen, (s) => s.link.provider !== 0);

    await resizeViewport(915);
    await press("Search");
    await until(alpha, runtime, Screen, (s) => s.searching && s.sheet === "Half");
    expect(button("Recenter")).toBeDefined();
    expect(document.body.textContent).toContain("OpenFreeMap");

    await resizeViewport(560);
    expect(button("Recenter")).toBeUndefined();
    expect(document.body.textContent).not.toContain("OpenFreeMap");

    await setSheet("Peek");
    await until(alpha, runtime, Screen, (s) => s.sheet === "Peek");
    expect(button("Recenter")).toBeDefined();
    expect(document.body.textContent).toContain("OpenFreeMap");

    await setSheet("Half");
    await resizeViewport(915);
    await until(alpha, runtime, Screen, (s) => s.sheet === "Half");
    expect(button("Recenter")).toBeDefined();
    expect(document.body.textContent).toContain("OpenFreeMap");
  });
});

describe("Maps in a browser", () => {
  it("Look at a place and keep it (spec/app/maps/index.md, \"Story: Look at a place\")", async () => {
    const world = scene();
    localStorage.setItem("alpha.maps.saved-places.v1", JSON.stringify({ version: 1, items: [
      { id: "a1", label: "Office", coordinate: { latitude: 43.7401, longitude: 7.4262 }, savedAt: 1 },
      { id: "a2", label: "Lunch", coordinate: { latitude: 43.7, longitude: 7.4 }, providerId: "eliza-cloud-google", providerPlaceId: "g1", savedAt: 2 },
    ] }));
    const first = await openMaps(world);
    const { runtime } = first;

    // spec/app/maps/index.md, "Saved places are kept on the phone, and are what survives a restart"
    await until(first.alpha, runtime, Screen, (s) => s.saved.length === 1 && s.saved[0]?.name === "Office");
    // spec/app/maps/connection.md, "The owner reads Alpha's location disclosure before Android asks"
    expect([Boolean(button("Recenter")), document.querySelector("[role=dialog][aria-label=Location]")]).toEqual([true, null]);

    // spec/app/maps/index.md, "Coordinates typed into Search drop a pin"; spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card"
    await typeMapSearch("43.73, 7.42");
    await enter("Search Maps");
    await until(first.alpha, runtime, Screen, (s) => s.place !== 0 && !s.pinning);
    expect(world.maps.asked).toEqual([]);
    expect([document.querySelector("h2")?.textContent, document.querySelector<HTMLInputElement>("input[aria-label='Search Maps']")?.value, Boolean(button("Rename place"))]).toEqual(["Dropped pin", "43.73, 7.42", true]);
    // spec/app/maps/index.md, "The card shares the place or the arrival time, opens its website, or opens it in the phone's maps app"
    const sharePanel = () => [...document.querySelectorAll("[role=dialog]")].find((one) => one.querySelector("h2")?.textContent === "Share");
    const panelRows = () => [...sharePanel()?.querySelectorAll("button") ?? []].map((one) => one.getAttribute("aria-label") ?? one.textContent);
    expect([document.body.textContent?.includes("Selected location"), Boolean(button("Share")), Boolean(button("Email")), Boolean(button("Copy link")), sharePanel()]).toEqual([true, true, false, false, undefined]);
    await press("Share");
    expect(panelRows()).toEqual(["Close share", "Email", "Share", "Copy link"]);
    // spec/app/maps/index.md, "Back leaves one mode: navigation to its directions, directions to the place, the place to the search, the search to the map": Back closes the panel first and keeps the place
    await hardware("back");
    await drawn(() => expect(sharePanel()).toBeUndefined());
    expect((await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).place).not.toBe(0);
    await press("Share");
    await pressOnTop("Copy link");
    await drawn(() => expect(sharePanel()).toBeUndefined());
    await expect.poll(() => navigator.clipboard.readText()).toBe("https://www.openstreetmap.org/?mlat=43.73&mlon=7.42#map=17/43.73/7.42");

    // spec/app/maps/index.md, "The place on the card is saved under a name, renamed under another, or forgotten"; spec/app/maps/index.md, "A saved list that cannot be read is never written over, and a change is told only once it reads back"
    await press("Save");
    await until(first.alpha, runtime, Screen, (s) => s.saved.length === 2 && s.notice === "PlaceSaved");
    expect(document.body.textContent).toContain("Saved");
    await press("Rename place");
    await fill("Place name", "Quay");
    await press("Apply place name");
    await until(first.alpha, runtime, Screen, (s) => s.saved.length === 2 && s.saved[1]?.name === "Quay" && s.notice === "PlaceRenamed");
    expect(document.body.textContent).toContain("Saved");
    // spec/app/maps/places.md, "A saved place keeps its name, its coordinates and the provider's identity of it, and nothing else"
    const stored = JSON.parse(localStorage.getItem("alpha/maps/saved@1") ?? "[]") as { name: string; spot: Record<string, unknown> }[];
    expect(stored.map((entry) => [entry.name, Object.keys(entry.spot).filter((key) => ["address", "phone", "website", "hours"].includes(key))])).toEqual([["Office", []], ["Quay", []]]);
    await first.close();

    // spec/app/maps/index.md, "Saved places are kept on the phone, and are what survives a restart"
    const second = await openGoogleMaps(world, { tiles: true, savedCount: 2 });
    const again = second.runtime;
    expect([Boolean(button("Quay")), Boolean(button("Office"))]).toEqual([true, true]);

    // spec/app/maps/index.md, "Saved places open from the map or the search"; spec/app/maps/index.md, "Story: Look at a place"
    await press("Quay");
    await until(second.alpha, again, Screen, (s) => s.place !== 0);
    const field = document.querySelector<HTMLInputElement>("input[aria-label='Search Maps']");
    expect([document.querySelector("h2")?.textContent, field?.value, field?.placeholder]).toEqual(["Quay", "", "Search"]);
    await hardware("back");
    await until(second.alpha, again, Screen, (s) => s.place === 0);

    // spec/app/maps/index.md, "The place on the card is saved under a name, renamed under another, or forgotten"
    await typeMapSearch("43.75, 7.43");
    await enter("Search Maps");
    await until(second.alpha, again, Screen, (s) => s.place !== 0 && !s.pinning);
    expect([document.querySelector("h2")?.textContent, Boolean(button("Rename place")), Boolean(button("Save")), Boolean(button("Share"))]).toEqual(["Dropped pin", true, true, true]);
    await hardware("back");
    await until(second.alpha, again, Screen, (s) => s.place === 0);

    // spec/app/maps/connection.md, "Google's content is drawn only on Google's own map, whose only credit is the Google Maps badge"; spec/app/maps/places.md, "At most 200 places are saved: a full list only renames"
    await typeMapSearch("gallery");
    await enter("Search Maps");
    await until(second.alpha, again, Screen, (s) => s.search.status === "Loaded");
    await press("Harbour Gallery");
    await until(second.alpha, again, Screen, (s) => s.place !== 0);
    expect([Boolean(button("Directions")), Boolean(button("Save")), Boolean(button("Share")), Boolean(button("Email")), Boolean(button("Copy link"))]).toEqual([true, false, false, false, false]);

    // spec/app/maps/credits.md, "The credits panel opens from the badge or the information button of a drawn surface": Back closes it first (this page has no WebGL, so the drawn surface is told as the map tells it)
    expect(button("Google Maps")).toBeUndefined();
    const { plane } = (await again.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).link;
    await drawn(() => again.runPromise(Effect.flatMap(Screen, (screen) => screen.send({ type: "reportMap", plane, ok: true }))));
    await until(second.alpha, again, Credits, (s) => s.plane === plane && s.drawn);
    await press("Google Maps");
    await until(second.alpha, again, Credits, (s) => s.infoOpen);
    expect(button("Google Maps")?.getAttribute("aria-expanded")).toBe("true");
    await press("Close map credits");
    await until(second.alpha, again, Credits, (s) => !s.infoOpen);
    await press("Google Maps");
    await until(second.alpha, again, Credits, (s) => s.infoOpen);
    await press("Google Maps");
    await until(second.alpha, again, Credits, (s) => !s.infoOpen);
    await press("Google Maps");
    await until(second.alpha, again, Credits, (s) => s.infoOpen);
    await hardware("back");
    await until(second.alpha, again, Credits, (s) => !s.infoOpen);
    await until(second.alpha, again, Screen, (s) => s.place !== 0);

    // spec/app/maps/index.md, "Story: Get directions": Google's map offers no coordinate prompt
    await press("Directions");
    await until(second.alpha, again, Screen, (s) => s.directions);
    await fill("Starting point", "Off");
    expect([document.querySelector("input[aria-label='Starting point']")?.getAttribute("placeholder"), Boolean(button("From Office"))]).toEqual(["My location", true]);
    const office = { latitude: 43.7401, longitude: 7.4262 };
    const route = cloudRoute("to-gallery", office, gallery.coordinate, 600, 3);
    world.maps.routes = [route];
    await press("From Office");
    await until(second.alpha, again, Screen, (s) => s.trip.route !== 0);
    const shared: ShareData[] = [];
    const previousShare = Object.getOwnPropertyDescriptor(navigator, "share");
    Object.defineProperty(navigator, "share", {
      configurable: true,
      value: (data: ShareData) => { shared.push(data); return Promise.resolve(); },
    });
    onTestFinished(() => {
      if (previousShare) Object.defineProperty(navigator, "share", previousShare);
      else Reflect.deleteProperty(navigator, "share");
    });
    await press("Share route");
    const arrival = new Date(world.now + route.durationSeconds * 1000).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
    await expect.poll(() => shared).toEqual([{ title: "Arrival time", text: `Arriving around ${arrival}` }]);

    const galleryTrip = await again.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    world.maps.routes = [cloudRoute("to-office", gallery.coordinate, office, 600, 3)];
    await press("Swap starting point and destination");
    await until(second.alpha, again, Screen, (s) => s.place === galleryTrip.startPlace && s.trip.route !== 0);
    await press("Share route");
    await expect.poll(() => shared[1]).toEqual({ title: "Office", text: `On my way to Office, arriving around ${arrival}` });
  });

  it("A dropped pin is named before it is saved, and a place found never offers Rename (spec/app/maps/index.md, \"Story: Look at a place\")", async () => {
    const world = scene();
    world.maps.routes = [cloudRoute("there", harbour.coordinate, { latitude: 43.73, longitude: 7.42 }, 300, 2)];
    const { alpha, runtime } = await onMaps(world);
    const now = () => runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    await until(alpha, runtime, Screen, (s) => s.link.provider !== 0);
    await typeMapSearch("43.73, 7.42");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && !s.pinning);
    const pin = (await now()).place;

    // spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card"
    await pickDirectionsOrigin(alpha, runtime, "cafe", "From Harbour Cafe");
    await until(alpha, runtime, Screen, (s) => s.trip.route !== 0 && s.startPlace !== 0);
    // spec/app/maps/index.md, "While Maps is in front the agent is told what it shows, a place, a route or a search, by a handle that names it on this phone only": a route from another place is told as a route
    const route = await runtime.runPromise(mapsSelected());
    expect(route?.kind).toBe("map-route");
    // spec/app/maps/index.md, "Approving hands the agent the place shown, as a read sent once under its question's number, or starts guidance on the route shown": the route from a place is read as that route
    world.maps.routes = [];
    await press("Walk");
    await until(alpha, runtime, Screen, (s) => s.trip.travel === "Walk" && s.trip.plan.status === "Failed");
    world.maps.routes = [cloudRoute("back", { latitude: 43.73, longitude: 7.42 }, harbour.coordinate, 300, 2)];
    const toldRoute = route && await runtime.runPromise(readSelected({ type: "maps_read_selected", target: { kind: route.kind, id: route.id, revision: route.revision } }, () => Promise.resolve(true)));
    expect(toldRoute).toMatchObject({ kind: "applied", result: { fields: { kind: "map-route", mode: "drive" } } });
    await press("Swap starting point and destination");
    await until(alpha, runtime, Screen, (s) => s.place !== pin && s.startPlace === pin && s.trip.route !== 0);
    await hardware("back");
    await hardware("back");
    await until(alpha, runtime, Screen, (s) => !s.directions && s.place !== 0 && s.place !== pin);
    expect([document.querySelector("h2")?.textContent, button("Rename place")]).toEqual(["Harbour Cafe", undefined]);

    // spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card"
    await hardware("back");
    await until(alpha, runtime, Screen, (s) => s.place === 0);
    await typeMapSearch("43.73, 7.42");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.place === pin && !s.pinning);
    await press("Rename place");
    expect(document.querySelector<HTMLInputElement>("input[aria-label='Place name']")?.value).toBe("Dropped pin");
    await fill("Place name", "Quay");
    await press("Apply place name");
    await until(alpha, runtime, Screen, (s) => s.notice === "PinNamed" && !s.renaming);
    expect([document.querySelector("h2")?.textContent, (await now()).saved, document.body.textContent?.includes("Name updated"), Boolean(button("Save"))])
      .toEqual(["Quay", [], true, true]);
    // spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card"
    await press("Directions");
    await until(alpha, runtime, Screen, (s) => s.directions);
    expect([(await now()).notice, document.body.textContent?.includes("Name updated")]).toEqual(["NoNotice", false]);
    await hardware("back");
    await until(alpha, runtime, Screen, (s) => !s.directions && s.place === pin);
    expect([document.querySelector("h2")?.textContent, document.body.textContent?.includes("Name updated")]).toEqual(["Quay", false]);
    await press("Save");
    await until(alpha, runtime, Screen, (s) => s.saved.length === 1 && s.saved[0]?.name === "Quay" && s.notice === "PlaceSaved");
    expect([document.querySelector("h2")?.textContent, document.body.textContent?.includes("Saved")]).toEqual(["Quay", true]);
  });

  it("A saved list Alpha cannot read is never written over (spec/app/maps/index.md, \"Story: Look at a place\")", async () => {
    const world = scene();
    localStorage.setItem("alpha/maps/saved@1", "{not json");
    // spec/app/maps/index.md, "A saved list that cannot be read is never written over, and a change is told only once it reads back"
    const { alpha, runtime } = await openMaps(world, (s) => s.link.provider !== 0 && !s.keepable);
    expect(document.body.textContent).toContain("Couldn't load saved places");
    await typeMapSearch("48.85, 2.35");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.place !== 0);
    expect([button("Save"), localStorage.getItem("alpha/maps/saved@1")]).toEqual([undefined, "{not json"]);

    // spec/app/maps/index.md, "A place outside every region the provider covers keeps its coordinates and says so"
    expect([document.body.textContent?.includes("Outside Test data coverage"), Boolean(button("Directions"))]).toEqual([true, true]);
  });

  it.each([
    ["+1 (415) 555-0100", "+14155550100", "Call +1 (415) 555-0100"],
    ["415-555-0100 ext. 23", "4155550100", "Call main number 4155550100"],
    ["415-555-0100;ext=23", "4155550100", "Call main number 4155550100"],
    ["415+5550100", "", ""],
    ["415-555-0100,23", "", ""],
    ["415-555-0100 or 555-0101", "", ""],
  ])('Hands only the main number to Phone for %s (spec/app/maps/index.md, "Story: Search for a place")', async (phone, expected, label) => {
    // spec/app/maps/index.md, "The card shares the place or the arrival time, opens its website, or opens it in the phone's maps app"
    const world = alphaImage();
    const cloudNumber = /^[+0-9() .-]{3,80}$/.test(phone);
    world.maps.places = [cloudNumber ? { ...harbour, phone } : harbour];
    const opened = vi.spyOn(globalThis, "open").mockReturnValue(null);
    onTestFinished(() => { opened.mockRestore(); });
    const { alpha, runtime } = await openMaps(world, (s) => s.link.provider !== 0 && s.dialer);
    await searchFor(alpha, runtime, "harbour");
    await press("Harbour Cafe");
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && s.details.status === "Loaded");
    const place = (await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).place;
    const store = runtime.runSync(Atlas);
    const spot = store.spot(place);
    if (spot === undefined) throw new Error("expected the selected place");
    if (!cloudNumber) await drawn(() => { store.numberOf({ ...spot, phone }); });
    expect(store.spot(place)?.phone).toBe(phone);
    expect(document.body.textContent).toContain(phone);
    expect(opened).not.toHaveBeenCalled();
    if (expected === "") {
      expect(button(/^Call /)).toBeUndefined();
      await act(async () => { await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.send({ type: "handOn", kind: "Call" }))); });
      await later(alpha, 10);
      expect(opened).not.toHaveBeenCalled();
      return;
    }
    await press(label);
    await drawn(() => vi.waitFor(() => expect(opened).toHaveBeenCalledTimes(1)));
    expect(opened).toHaveBeenCalledWith("tel:" + expected, "_blank", "noopener,noreferrer");
  });

  it("Search as I type, start from a place by its name and swap the ends (spec/app/maps/index.md, \"Story: Search for a place\"; spec/app/maps/index.md, \"Story: Get directions\")", async () => {
    const world = scene();
    world.maps.routes = [cloudRoute("there", harbour.coordinate, gallery.coordinate, 300, 2)];
    const { alpha, runtime } = await openMaps(world);

    // spec/app/maps/index.md, "Typing searches once the owner pauses for 350 milliseconds, and Enter searches at once"
    await typeMapSearch("gallery");
    await until(alpha, runtime, Screen, (s) => s.pausing);
    expect(world.maps.asked).toEqual([]);
    await later(alpha, 350);
    await until(alpha, runtime, Screen, (s) => s.search.status === "Loaded" && s.results === 1);
    const asked = world.maps.asked.length;
    await fill("Search Maps", "GALLERY");
    await enter("Search Maps");
    await later(alpha, 400);
    expect([world.maps.asked.length, (await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).recent]).toEqual([asked, ["gallery"]]);

    // spec/app/maps/index.md, "The card shares the place or the arrival time, opens its website, or opens it in the phone's maps app"
    await press("Harbour Gallery");
    await until(alpha, runtime, Screen, (s) => s.place !== 0);
    expect(button("Copy phone number")).toBeUndefined();

    // spec/app/maps/index.md, "A starting point can be a place found by its name, around the phone or the last start"
    await pickDirectionsOrigin(alpha, runtime, "cafe", "From Harbour Cafe");
    await until(alpha, runtime, Screen, (s) => s.trip.route !== 0 && s.startPlace !== 0 && s.trip.origin === "SomePlace");
    expect(world.maps.asked.at(-1)?.body).toMatchObject({ from: harbour.coordinate, to: gallery.coordinate });

    // spec/app/maps/index.md, "Swapping the ends keeps each end's place and plans the reverse route"
    const before = await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    world.maps.routes = [cloudRoute("back", gallery.coordinate, harbour.coordinate, 300, 2)];
    await press("Swap starting point and destination");
    await until(alpha, runtime, Screen, (s) => s.place === before.startPlace && s.startPlace === before.place && s.trip.route !== 0);
    expect(world.maps.asked.at(-1)?.body).toMatchObject({ from: gallery.coordinate, to: harbour.coordinate });
    expect(button("Copy phone number")).toBeUndefined();
    await hardware("back");
    await hardware("back");
    await until(alpha, runtime, Screen, (s) => !s.directions && s.place === before.startPlace);
    await press("Copy phone number");
    await until(alpha, runtime, Screen, (s) => s.copyNotice !== "Uncopied");
    expect(document.body.textContent).toMatch(/Number copied|Couldn't copy/);
  });

  it("Back off when Maps asks me to wait (spec/app/maps/connection.md, \"Story: Serve Maps through my cloud account\")", async () => {
    const world = { ...scene(), now: Date.now() };
    const { alpha, runtime } = await openMaps(world);

    // spec/app/maps/connection.md, "A wait Cloud names holds every Maps request back until it ends: a rate limit for at most a day, a spent allowance for at most 400 days, and any other wait one minute"; spec/app/maps/index.md, "Cloud's wait holds the screen's requests until it ends, and its end lets them go again"
    await later(alpha, Math.max(0, Date.now() - world.now));
    world.maps.limited = 120;
    await typeMapSearch("harbour");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.search.status === "Failed" && s.link.held >= 119 && s.link.held <= 121);
    expect(document.body.textContent).toMatch(/Limit reached · retry in [23]m/);
    const asked = world.maps.asked.length;
    await fill("Search Maps", "harbour cafe");
    await enter("Search Maps");
    await later(alpha, 1000);
    const held = await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    expect([world.maps.asked.length, held.query]).toEqual([asked, "harbour"]);

    await later(alpha, 122_000);
    await until(alpha, runtime, Screen, (s) => s.link.held === 0);
    await fill("Search Maps", "harbour");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.search.status === "Loaded" && s.results === 2);

    // spec/app/maps/connection.md, "A wait Cloud names holds every Maps request back until it ends: a rate limit for at most a day, a spent allowance for at most 400 days, and any other wait one minute": a wait that names no end holds a minute
    world.maps.limited = 0;
    await fill("Search Maps", "gallery");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.search.status === "Failed" && s.link.held === 60);
    await later(alpha, 60_000);
    await until(alpha, runtime, Screen, (s) => s.link.held === 0);

    // spec/app/maps/connection.md, "A wait Cloud names holds every Maps request back until it ends: a rate limit for at most a day, a spent allowance for at most 400 days, and any other wait one minute": a tile's rate limit fails that tile alone and holds nothing, and a search's wait refuses tiles without asking
    world.maps.tilesLimited = 90;
    const tried = (z: number) => act(() => runtime.runPromise(Effect.match(tile(z, 0, 0, new AbortController().signal), { onFailure: () => false, onSuccess: () => true })));
    expect(await tried(1)).toBe(false);
    const searches = world.maps.asked.length;
    await fill("Search Maps", "cafe");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.search.status !== "Loading");
    const free = await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    expect([free.link.held, world.maps.asked.length > searches]).toEqual([0, true]);
    world.maps.limited = 120;
    await fill("Search Maps", "harbour gallery");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.link.held >= 119);
    const tiles = world.maps.tiles.length;
    expect([await tried(2), world.maps.tiles.length]).toEqual([false, tiles]);
  });

  it('Handles antimeridian, empty-line, and coordinate edge cases in geometry (spec/app/maps/navigation.md, "A fix moves guidance only when it is precise, fresh and close: arrival within 25 meters, a turn passed within 40 meters or after two fixes beyond 60, the route left beyond 75")', () => {
    expect(pointIn("+43.73, +7.42")).toEqual({ lat: 43_730_000, lng: 7_420_000 });
    expect(pointIn(".5, -.5")).toEqual({ lat: 500_000, lng: -500_000 });
    expect(pointIn("-0, -0")).toEqual({ lat: 0, lng: 0 });
    expect(Object.is(pointIn("-0, -0")?.lat, -0)).toBe(false);

    const west = { lat: 0, lng: 179_999_000 };
    const east = { lat: 0, lng: -179_999_000 };
    expect(meters(west, east)).toBeLessThan(300);
    expect(toLine({ lat: 0, lng: 180_000_000 }, [west, east])).toBeLessThan(50);

    const empty = measured(west, { line: [], turns: [] }, 0);
    expect(Number.isFinite(empty.toRoute)).toBe(true);
    expect(empty.toEnd).toBeGreaterThan(25);
    expect(empty.beyond).toBe(0);

    const a = { lat: 43_730_000, lng: 7_420_000 };
    const turn = { lat: 43_731_000, lng: 7_420_000 };
    const b = { lat: 43_731_000, lng: 7_421_000 };
    const beforeTurn = measured({ lat: 43_730_500, lng: 7_420_000 }, { line: [a, turn, b], turns: [a, turn, b] }, 1);
    const pastTurn = measured({ lat: 43_731_000, lng: 7_420_800 }, { line: [a, turn, b], turns: [a, turn, b] }, 1);
    expect(beforeTurn).toMatchObject({ toStep: 56, beyond: 0 });
    expect(pastTurn.beyond).toBeGreaterThan(50);

    // spec/app/maps/navigation.md, "Each fix of this journey moves guidance on: past a turn, off the route, or arrived": out to a U-turn and back past the start, the turn ahead stays ahead on the way out
    const south = { lat: 43_728_000, lng: 7_420_000 };
    const outAndBack = { line: [a, turn, a, south, { lat: 43_728_000, lng: 7_425_000 }], turns: [a, turn, a, south] };
    const out = [43_730_100, 43_730_300, 43_730_500, 43_730_800].flatMap((lat) => [-40, 0, 40].map((side) => ({ lat, lng: 7_420_000 + side })));
    expect([1, 2, 3].map((step) => out.map((fix) => measured(fix, outAndBack, step).beyond))).toEqual([1, 2, 3].map(() => out.map(() => 0)));
    expect(measured({ lat: 43_729_000, lng: 7_420_000 }, outAndBack, 1).beyond).toBeGreaterThan(200);
    expect(measured({ lat: 43_728_000, lng: 7_421_000 }, outAndBack, 3).beyond).toBeGreaterThan(50);
  });

  it(`Isolates Atlas per runtime, clears details on leave, skips coordinate search debounce, and refuses Google without tiles (spec/app/maps/index.md, "A place's details are read from its provider once it is on the card, and shown only while it still is"; spec/app/maps/connection.md, "Google's content is drawn only on Google's own map, whose only credit is the Google Maps badge")`, async () => {
    const world = scene();
    const first = await openMaps(world);
    const { runtime } = first;

    await typeMapSearch("43.73, 7.42");
    await later(first.alpha, 450);
    expect(world.maps.asked).toEqual([]);
    expect((await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).recent).toEqual([]);

    await fill("Search Maps", "harbour");
    await enter("Search Maps");
    await until(first.alpha, runtime, Screen, (s) => s.search.status === "Loaded" && s.results === 2);
    await fill("Search Maps", "");
    await until(first.alpha, runtime, Screen, (s) => s.query === "" && s.results === 0);

    await fill("Search Maps", "cafe");
    await enter("Search Maps");
    await until(first.alpha, runtime, Screen, (s) => s.search.status === "Loaded" && s.results === 1);
    await press("Harbour Cafe");
    await until(first.alpha, runtime, Screen, (s) => s.place !== 0 && s.details.status === "Loaded");
    await press("Save");
    await until(first.alpha, runtime, Screen, (s) => s.saved.length === 1);
    expect(localStorage.getItem("alpha/maps/saved@1")).not.toContain("+377 93 15 00 00");

    const place = (await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).place;
    const store = await runtime.runPromise(Atlas);
    expect(store.spot(place)?.phone).toBe("+377 93 15 00 00");
    await seen(false);
    await until(first.alpha, runtime, Screen, (s) => s.trip.away);
    await later(first.alpha, 10);
    expect(store.spot(place)?.phone).toBeUndefined();
    await first.close();
    localStorage.clear();

    const second = await openGoogleMaps(world, { tiles: false });
    const secondStore = await second.runtime.runPromise(Atlas);
    expect(secondStore).not.toBe(store);
    expect(secondStore.spot(place)).toBeUndefined();
    expect(document.body.textContent).toContain("The Google map is missing.");
  });

  it('Takes a quiet fix on open that fails silently and clears one-shot GPS watches (spec/app/maps/index.md, "Opening Maps with location already allowed and nothing chosen takes one fix quietly, once a visit"; spec/app/maps/index.md, "A fix goes to whoever holds the location")', async () => {
    const world = { ...scene(), phone: true };
    world.maps.here = undefined;
    world.platform.network.failing = true;
    const first = await openMaps(world, false);
    await until(first.alpha, first.runtime, Screen, (s) => s.link.locator !== "Nobody");
    const locating = await first.runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    expect([locating.link.locator, locating.quiet]).toEqual(["Finder", true]);
    await later(first.alpha, 16_000);
    await until(first.alpha, first.runtime, Screen, (s) => s.link.locator === "Nobody");
    const timedOut = await first.runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    expect([timedOut.missedFix, world.maps.watches.size]).toEqual([false, 0]);

    const registering = Promise.withResolvers<void>();
    const registered = Promise.withResolvers<void>();
    onTestFinished(() => registered.resolve());
    world.maps.watchAnswer = () => {
      registering.resolve();
      return registered.promise;
    };
    await press("Recenter");
    await registering.promise;
    await hardware("home");
    await until(first.alpha, first.runtime, Screen, (s) => s.trip.away && s.link.locator === "Nobody");
    world.maps.here = { latitude: 37.778, longitude: -122.42, accuracy: 5 };
    await drawn(() => registered.resolve());
    expect(world.maps.watches.size).toBe(0);
    expect((await first.runtime.runPromise(Atlas)).snapshot().here).toBeUndefined();
    await first.close();

    const secondWorld = { ...scene(), phone: true };
    const second = await openMaps(secondWorld);
    await until(second.alpha, second.runtime, Screen, (s) => s.link.locator === "Nobody");
    expect(secondWorld.maps.watches.size).toBe(0);
  });

  it('Clear, repeat search and Back reject a late location fix (spec/app/maps/index.md, "A fix goes to whoever holds the location"; spec/app/maps/index.md, "Story: Search for a place")', async () => {
    const world = { ...scene(), phone: true };
    const here = world.maps.here;
    world.maps.here = undefined;
    world.platform.network.failing = true;

    const { alpha, runtime } = await openMaps(world, (s) => s.link.provider !== 0 && s.quiet);
    const current = () => runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    const retiredBy = async (action: () => Promise<unknown>) => {

      await expect.poll(() => world.maps.watches.size).toBe(1);

      const session = (await current()).link.session;

      await action();

      await expect.poll(() => world.maps.watches.size).toBe(0);

      const after = await current();
      expect([after.quiet, after.link.locator, canLocationFix(after, session, "Along")]).toEqual([false, "Nobody", false]);
    };

    await press("Search");

    await until(alpha, runtime, Screen, (s) => s.searching);

    await retiredBy(() => hardware("back"));

    expect((await current()).searching).toBe(false);
    world.maps.here = here;

    expect(document.activeElement?.getAttribute("aria-label")).not.toBe("Search Maps");
    await searchFor(alpha, runtime, "harbour");
    world.maps.here = undefined;

    const first = (await current()).search;

    await press("Recenter");

    await retiredBy(() => enter("Search Maps"));

    expect((await current()).search).toEqual(first);
    expect(results()).toEqual(["Harbour Cafe", "Harbour Gallery"]);

    await press("Recenter");

    await retiredBy(() => typeMapSearch(""));

    expect((await current()).query).toBe("");
    expect(world.maps.asked.filter(({ path }) => path === "/api/v1/maps/places/search")).toHaveLength(1);

    await hardware("back");

    await until(alpha, runtime, Screen, (s) => !s.searching);
    const pin = () => drawn(() => runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.send({ type: "menuPin", lat: 43_731_000, lng: 7_421_000 }))));

    await pin();

    await until(alpha, runtime, Screen, (s) => s.place !== 0);

    await press("Recenter");

    await retiredBy(() => hardware("back"));

    expect((await current()).place).toBe(0);

    await seen(false);

    await until(alpha, runtime, Screen, (s) => s.trip.away);

    await seen(true);

    await until(alpha, runtime, Screen, (s) => s.quiet);

    const opening = (await current()).link.session;

    await pin();

    await until(alpha, runtime, Screen, (s) => s.place !== 0);

    await press("Directions");

    await until(alpha, runtime, Screen, (s) => s.directions);

    const directions = await current();
    expect([directions.link.session, directions.quiet]).toEqual([opening, false]);

    await later(alpha, 16_000);

    await until(alpha, runtime, Screen, (s) => s.missedFix && s.link.locator === "Nobody");
    expect(world.maps.watches.size).toBe(0);
  });

  it('Never searches typed coordinates on pause, clears search results on empty input, and clears search text on Back (spec/app/maps/index.md, "Recent searches are the last five, newest first, each once"; spec/app/maps/index.md, "Typing searches once the owner pauses for 350 milliseconds, and Enter searches at once")', async () => {
    localStorage.setItem("alpha/maps/saved@1", JSON.stringify([{ name: "Office", spot: { name: "Office", at: pointOf(harbour.coordinate), providerId: "", id: "" } }]));
    const world = scene();
    const { alpha, runtime } = await openMaps(world);

    await typeMapSearch("43.73, 7.42");
    await later(alpha, 500);
    const afterCoords = await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    expect([world.maps.asked.filter((a) => a.path.includes("/places/search")).length, afterCoords.recent]).toEqual([0, []]);

    await searchFor(alpha, runtime, "harbour");
    await until(alpha, runtime, Screen, (s) => s.results === 2);
    await typeMapSearch("");
    await until(alpha, runtime, Screen, (s) => s.query === "" && s.results === 0);

    await typeMapSearch("harbour");
    await hardware("back");
    await until(alpha, runtime, Screen, (s) => !s.searching);
    expect(document.querySelector<HTMLInputElement>("input[aria-label='Search Maps']")?.value).toBe("");
    await press("Office");
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && !s.searching);
    expect(document.querySelector<HTMLInputElement>("input[aria-label='Search Maps']")?.value).toBe("");
  });

  it(`Shows Maps unavailable, distinct Cloud wait notices, and missing Google map notice (spec/app/maps/connection.md, "Only the newest read's answer is taken, while signed in, and a healthy answer installs the provider for that account"; spec/app/maps/connection.md, "A wait Cloud names holds every Maps request back until it ends: a rate limit for at most a day, a spent allowance for at most 400 days, and any other wait one minute"; spec/app/maps/connection.md, "Google's content is drawn only on Google's own map, whose only credit is the Google Maps badge")`, async () => {
    const unofferedWorld = scene();
    unofferedWorld.maps.coverage = { available: false };
    const first = await openMaps(unofferedWorld, false);
    await until(first.alpha, first.runtime, Screen, (s) => s.link.unoffered);
    expect(document.body.textContent).toContain("Maps unavailable");
    const reads = unofferedWorld.maps.coverageReads;
    await drawn(() => { window.dispatchEvent(new Event("online")); });
    await later(first.alpha, 100);
    expect(unofferedWorld.maps.coverageReads).toBe(reads);
    await typeMapSearch("harbour");
    await enter("Search Maps");
    await expect.poll(() => unofferedWorld.maps.coverageReads).toBe(reads + 1);
    await first.close();

    const googleWorld = scene();
    const second = await openGoogleMaps(googleWorld, { tiles: false });
    expect(button("Google Maps")).toBeUndefined();
    expect(document.body.textContent).toContain("The Google map is missing.");
    expect(document.querySelector("[role=application]")).toBeNull();

    const account = (await second.runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).link.account;
    await act(async () => {
      await second.runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.send({ type: "cloudWaits", wait: "Unnamed", seconds: 60, now: googleWorld.now, account })));
    });
    expect(document.body.textContent).toContain("Limit reached · retry later");
    await act(async () => {
      await second.runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.send({ type: "cloudWaits", wait: "AllowanceSpent", seconds: 86_400 * 3, now: googleWorld.now, account })));
    });
    expect(document.body.textContent).toContain("Maps limit reached · resets in 3d");
  });

  it('Keeps the active route while a replacement is pending, then rejects a late reroute after End (spec/app/maps/navigation.md, "Story: Reroute")', async () => {
    const world = { ...scene(), phone: true };
    const { alpha, runtime } = await startHarbourGuidance(world, (s) => s.trip.service === "Running");
    const trip = async () => (await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).trip;
    const atlas = runtime.runSync(Atlas);
    const asked = () => world.maps.asked.filter((entry) => entry.path === "/api/v1/maps/routes");
    const original = await trip();
    const first = Promise.withResolvers<void>();
    const late = Promise.withResolvers<void>();
    onTestFinished(() => { first.resolve(); late.resolve(); });
    world.maps.routeAnswer = first.promise;
    const from = { latitude: 43.74, longitude: 7.41 };
    world.maps.routes = [cloudRoute("detour", from, harbour.coordinate, 1800, 5)];
    move(world.maps, from.latitude, from.longitude, 8, world.now);
    await until(alpha, runtime, Screen, (s) => s.trip.rerouting);
    await vi.waitFor(() => expect(asked().at(-1)?.body).toMatchObject({ from, to: harbour.coordinate }));
    expect(await trip()).toMatchObject({ route: original.route, turns: 3, guidance: "Going" });
    expect(atlas.way(original.route, 0)?.meters).toBe(600);
    first.resolve();
    await until(alpha, runtime, Screen, (s) => !s.trip.rerouting && s.trip.route !== original.route);
    const replacement = await trip();
    expect(atlas.way(replacement.route, 0)?.meters).toBe(1800);
    world.maps.routeAnswer = late.promise;
    const before = asked().length;
    await drawn(async () => {
      expect(await runtime.runPromise(navigated({ kind: "reroute" }))).toEqual({ status: { state: "navigating" } });
    });
    await vi.waitFor(() => expect(asked()).toHaveLength(before + 1));
    const pending = (await trip()).plan.ticket;
    await press("End navigation");
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Stopped");
    late.resolve();
    await later(alpha, 100);
    expect(await trip()).toMatchObject({ guidance: "Stopped", rerouting: false, route: replacement.route });
    expect(atlas.way(pending, 0)).toBeUndefined();
  });

  it(`Shows imprecise notice on stale fix, updates remaining guidance distance, and offers Share arrival in Guidance (spec/app/maps/navigation.md, "A fix moves guidance only when it is precise, fresh and close: arrival within 25 meters, a turn passed within 40 meters or after two fixes beyond 60, the route left beyond 75"; spec/app/maps/navigation.md, "Something remains ahead while going, and nothing once guidance stops or arrives"; spec/app/maps/index.md, "The card shares the place or the arrival time, opens its website, or opens it in the phone's maps app")`, async () => {
    const world = { ...scene(), phone: true };
    const { alpha, runtime } = await startHarbourGuidance(world);
    expect(button("Share arrival")).toBeDefined();
    const route = world.maps.routes[0];
    const stepOne = route?.steps[1]?.coordinate;
    if (!route || !stepOne) throw new Error("missing route step");
    await press("Share arrival");
    const arrival = new Date(world.now + route.durationSeconds * 1000).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
    await expect.poll(() => navigator.clipboard.readText()).toBe(`On my way to ${harbour.name}, arriving around ${arrival}`);
    move(world.maps, stepOne.latitude, stepOne.longitude, 8, world.now);
    await until(alpha, runtime, Screen, (s) => s.trip.turn === 2);
    expect(document.body.textContent).toMatch(/(?:400 m|0\.2 mi)/);
    await press("Share arrival");
    const sooner = new Date(world.now + route.durationSeconds * 1000 * 2 / 3).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
    await expect.poll(() => navigator.clipboard.readText()).toBe(`On my way to ${harbour.name}, arriving around ${sooner}`);

    // spec/app/maps/navigation.md, "Story: Reroute"
    const plans = () => world.maps.asked.filter(({ path }) => path === "/api/v1/maps/routes");
    const original = plans().length;
    const reroute = () => drawn(async () => {
      expect(await runtime.runPromise(navigated({ kind: "reroute" }))).toEqual({ status: { state: "navigating" } });
    });
    await later(alpha, 60_000);
    move(world.maps, stepOne.latitude, stepOne.longitude, 8, world.now - 60_000);
    await until(alpha, runtime, Screen, (s) => s.imprecise);
    expect(document.body.textContent).toContain("Precise location needed");
    await reroute();
    await until(alpha, runtime, Screen, (s) => s.guideNotice === "RerouteKept" && s.trip.turn === 2);
    expect(plans()).toHaveLength(original);
    move(world.maps, stepOne.latitude, stepOne.longitude, 8, world.now);
    await until(alpha, runtime, Screen, (s) => !s.imprecise);
    world.maps.routes = [cloudRoute("replacement", coordinateOf(pointOf(stepOne)), harbour.coordinate, 500, 2)];
    await reroute();
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Going" && !s.trip.rerouting && plans().length > original);
    expect(plans().at(-1)?.body).toMatchObject({ from: coordinateOf(pointOf(stepOne)), to: harbour.coordinate });
    expect(plans()).toHaveLength(original + 1);

    // spec/app/maps/index.md, "The owner is told why guidance ended when it was not by their own End"
    await later(alpha, 60_000);
    await reroute();
    const current = () => runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    const kept = await current();
    expect(kept.guideNotice).toBe("RerouteKept");
    await hardware("back");
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Stopped");
    expect(await current()).toMatchObject({ directions: true, guideNotice: "Quiet", trip: { route: kept.trip.route } });
  });

  it("Keeps a previous provider’s saved card removable without sharing or routing it (spec/app/maps/places.md, \"A saved provider place is used only with the open-data provider that served it\"; spec/app/maps/index.md, \"Saved places open from the map or the search\")", async () => {
    localStorage.setItem("alpha/maps/saved@1", JSON.stringify([
      { name: "Former gallery", spot: { name: gallery.name, at: pointOf(gallery.coordinate), providerId: "former-open", id: gallery.id } },
      { name: "Former stop", spot: { name: "Former stop", at: pointOf(harbour.coordinate), providerId: "former-open" } },
      { name: "Office", spot: { name: "Office", at: pointOf(harbour.coordinate), providerId: "", id: "" } },
    ]));
    const world = scene();
    const { alpha, runtime } = await openMaps(world, (s) => s.link.provider !== 0 && s.keepable && s.saved.length > 0);
    expect((await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).saved).toHaveLength(3);
    await press("Former gallery");
    await until(alpha, runtime, Screen, (s) => s.restricted && s.place !== 0);
    expect(button("Remove from saved")).toBeDefined();
    expect([button("Rename place"), button("Share")]).toEqual([undefined, undefined]);
    expect(world.maps.asked.some((r) => r.path.endsWith("/details"))).toBe(false);
    expect(button("Directions")).toBeUndefined();
    await press("Remove from saved");
    await until(alpha, runtime, Screen, (s) => s.saved.length === 2 && s.notice === "PlaceRemoved");
    expect([button("Save"), button("Rename place"), button("Share")]).toEqual([undefined, undefined, undefined]);
    await press("Close place");
    await until(alpha, runtime, Screen, (s) => s.place === 0 && !s.restricted);
    // spec/app/maps/places.md, "A saved place keeps its name, its coordinates and the provider's identity of it, and nothing else"
    await press("Former stop");
    await until(alpha, runtime, Screen, (s) => s.restricted && s.place !== 0);
    expect(button("Directions")).toBeUndefined();
    await press("Close place");
    await press("Search");
    await until(alpha, runtime, Screen, (s) => s.searching);
    await press("Office");
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && !s.restricted);
    expect(button("Rename place")).toBeDefined();
    expect(button("Share")).toBeDefined();
  });

  it("Rechecks a saved card when its own provider arrives late (spec/app/maps/index.md, \"Saved places open from the map or the search\")", async () => {
    localStorage.setItem("alpha/maps/saved@1", JSON.stringify([
      { name: "Morning stop", spot: { name: harbour.name, at: pointOf(harbour.coordinate), providerId: harbour.providerId, id: harbour.id } },
    ]));
    const world = scene();
    const pending = Promise.withResolvers<void>();
    onTestFinished(() => pending.resolve());
    world.maps.coverageAnswer = pending.promise;
    const { alpha, runtime } = await openMaps(world, (s) => s.link.known && s.link.provider === 0 && s.saved.length === 1);
    await press("Search");
    await until(alpha, runtime, Screen, (s) => s.searching);
    await press("Morning stop");
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && s.restricted);
    expect(button("Share")).toBeUndefined();
    pending.resolve();
    await until(alpha, runtime, Screen, (s) => !s.restricted && s.details.status === "Loaded");
    expect(button("Share")).toBeDefined();
    expect(button("Rename place")).toBeDefined();
    expect(button("Directions")).toBeDefined();
  });

  it(`Strips provider details from saved storage, enforces the 200-place limit on imported places, forgets details on leave, and blocks cross-provider saved origins (spec/app/maps/places.md, "A saved place keeps its name, its coordinates and the provider's identity of it, and nothing else"; spec/app/maps/places.md, "A saved provider place is used only with the open-data provider that served it"; spec/app/maps/index.md, "A place's details are read from its provider once it is on the card, and shown only while it still is")`, async () => {
    const world = { ...scene(), phone: true };
    const first = await openMaps(world);
    await searchFor(first.alpha, first.runtime, "harbour");
    await press("Harbour Cafe");
    await until(first.alpha, first.runtime, Screen, (s) => s.place !== 0);
    const cafe = (await first.runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).place;
    await press("Save");
    await until(first.alpha, first.runtime, Screen, (s) => s.saved.length === 1);
    const rawSaved = localStorage.getItem("alpha/maps/saved@1") ?? "";
    expect(rawSaved).not.toContain("+377 93 15 00 00");
    expect(rawSaved).not.toContain("\"phone\"");

    await seen(false);
    await until(first.alpha, first.runtime, Screen, (s) => s.trip.away);
    expect((await first.runtime.runPromise(Atlas)).spot(cafe)?.phone).toBeUndefined();
    await first.close();
    await seen(true);

    const otherWorld = scene();
    otherWorld.maps.coverage = { ...otherWorld.maps.coverage, providerId: "other-open" } as typeof otherWorld.maps.coverage;
    const second = await openMaps(otherWorld);
    await until(second.alpha, second.runtime, Screen, (s) => s.saved.length === 1);
    await searchFor(second.alpha, second.runtime, "48.85, 2.35", true);
    await press("Directions");
    await fill("Starting point", "Harbour");
    expect(button("From Harbour Cafe")).toBeUndefined();
    await second.close();

    localStorage.clear();
    localStorage.setItem("alpha.maps.saved-places.v1", JSON.stringify({
      version: 1,
      items: Array.from({ length: 201 }, (_, index) => ({
        id: `p${index}`, label: `Place ${index}`, coordinate: { latitude: 43.7 + index * 0.0001, longitude: 7.4 }, savedAt: index + 1,
      })),
    }));
    const third = await openMaps(scene());
    await until(third.alpha, third.runtime, Screen, (s) => s.saved.length === 200 && s.keepable);
    await third.close();

    localStorage.clear();
    localStorage.setItem("alpha/maps/saved@1", JSON.stringify(
      Array.from({ length: 201 }, (_, index) => ({
        name: `Place ${index}`, spot: { name: `Place ${index}`, category: "", at: { lat: 43_700_000 + index, lng: 7_400_000 }, providerId: "", id: "", google: false },
      })),
    ));
    const fourth = await openMaps(scene());
    await until(fourth.alpha, fourth.runtime, Screen, (s) => !s.keepable);
  });

  it("A full saved list only renames (spec/app/maps/places.md, \"Story: Keep my saved places\")", async () => {
    const world = scene();
    const full = Array.from({ length: 200 }, (_, index) => ({ name: `Place ${index + 1}`, spot: { name: `Place ${index + 1}`, category: "", at: { lat: 43_000_000 + index, lng: 7_000_000 }, providerId: "", id: "", google: false } }));
    localStorage.setItem("alpha/maps/saved@1", JSON.stringify(full));
    const { alpha, runtime } = await onMaps(world);
    await until(alpha, runtime, Screen, (s) => s.link.provider !== 0 && s.saved.length === 200);
    // spec/app/maps/places.md, "At most 200 places are saved: a full list only renames"
    await typeMapSearch("43.5, 7.5");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && !s.pinning);
    expect([button("Save"), document.body.textContent?.includes("Saved places full")]).toEqual([undefined, true]);
    // spec/app/maps/places.md, "A saved place keeps its name, its coordinates and the provider's identity of it, and nothing else": a pin at a saved place's coordinates is that place
    await hardware("back");
    await fill("Search Maps", "43.000001, 7");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.place === s.saved[1]?.place);
    expect(Boolean(button("Rename place"))).toBe(true);
  });

  it("Be told why before Android asks for my location, and sent to Settings once I said no (spec/app/maps/index.md, \"Story: Use my location\"; spec/app/maps/connection.md, \"Story: Use my location\")", async () => {
    const world = { ...scene(), phone: true };
    world.maps.allowed = "prompt";
    const { alpha, runtime } = await onMaps(world);
    await until(alpha, runtime, Screen, (s) => s.link.provider !== 0);
    // spec/app/maps/index.md, "Maps opens without the disclosure, and the owner's tap for their location shows it"; spec/app/maps/index.md, "Continuing past the disclosure asks Android, once, and then locates"
    await press("Recenter");
    await until(alpha, runtime, Screen, (s) => s.explaining);
    expect(Boolean(button("Continue"))).toBe(true);
    world.maps.allowed = "denied";
    await press("Continue");
    await until(alpha, runtime, Screen, (s) => s.link.disclosed && !s.link.prompting && s.link.location.grant === "Denied");
    expect(world.maps.watches.size).toBe(0);
    // spec/app/maps/index.md, "Settings opens only once Android has said no"; spec/app/maps/index.md, ""Use my location" locates once when allowed, asks when it may, and otherwise opens Settings"
    expect(button("Location settings")).toBeUndefined();
    await press("My location");
    await until(alpha, runtime, Screen, () => world.settings.opened.includes("location"));
    expect(world.maps.watches.size).toBe(0);
  });

  it("\"Use my location\" gives up when no fix arrives, and the quiet fix on opening says nothing (spec/app/maps/index.md, \"Story: Use my location\"; spec/app/maps/connection.md, \"Story: Use my location\")", async () => {
    const world = { ...scene(), phone: true };
    world.maps.allowed = "granted"; world.maps.precision = "precise";
    world.maps.here = undefined;
    world.platform.network.failing = true;
    const { alpha, runtime } = await onMaps(world);
    // spec/app/maps/index.md, "Opening Maps with location already allowed and nothing chosen takes one fix quietly, once a visit"
    await until(alpha, runtime, Screen, (s) => s.link.provider !== 0 && s.quiet && s.quietDone);
    // spec/app/maps/connection.md, ""Use my location" gives up after 15 seconds without a fix"
    await later(alpha, 16_000);
    await until(alpha, runtime, Screen, (s) => !s.quiet && s.link.locator === "Nobody");
    expect([document.body.textContent?.includes("No location fix"), world.maps.watches.size]).toEqual([false, 0]);
    await press("Recenter");
    await until(alpha, runtime, Screen, (s) => s.link.locator === "Finder" && !s.quiet);
    await later(alpha, 16_000);
    await until(alpha, runtime, Screen, (s) => s.missedFix && s.link.locator === "Nobody");
    expect([document.body.textContent?.includes("No location fix"), world.maps.watches.size]).toEqual([true, 0]);
  });

  it("A secondary click drops a pin at once, never on the directions (spec/app/maps/index.md, \"Story: Look at a place\")", async () => {
    const world = scene();
    const { alpha, runtime } = await onMaps(world);
    await until(alpha, runtime, Screen, (s) => s.link.provider !== 0);
    const send = (event: { readonly type: "menuPin"; readonly lat: number; readonly lng: number }) => act(async () => { await runtime.runPromise(Effect.ignore(Effect.flatMap(Screen, (screen) => screen.send(event)))); });
    // spec/app/maps/index.md, "A secondary click, or a menu opened with no finger down, drops a pin there at once"
    await send({ type: "menuPin", lat: 43_731_000, lng: 7_421_000 });
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && !s.pinning);
    expect(document.body.textContent).toContain("Selected location");
    await press("Directions");
    await until(alpha, runtime, Screen, (s) => s.directions);
    const before = await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    await send({ type: "menuPin", lat: 43_732_000, lng: 7_422_000 });
    const after = await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    expect([after.place, after.directions]).toEqual([before.place, true]);
  });

  it("An empty saved list imports stored places once and keeps them (spec/app/maps/places.md, \"Story: Keep my saved places\")", async () => {
    const world = scene();
    const row = (label: string, latitude: number, longitude: number, providerId?: string, providerPlaceId?: string) => ({ label, coordinate: { latitude, longitude }, ...(providerId === undefined ? {} : { providerId, providerPlaceId }) });
    const items = [
      row(" Home ", 43.73, 7.42),
      row("Gallery", 37.795, -122.394, "eliza-cloud-google", "g1"),
      row("", 43.74, 7.43),
      row("Home again", 43.73, 7.42),
      row("Cafe", 43.731, 7.421, "osm", "n1"),
      ...Array.from({ length: 205 }, (_, index) => row(`Place ${index + 1}`, 44 + index / 1000, 7)),
    ];
    localStorage.setItem("alpha.maps.saved-places.v1", JSON.stringify({ version: 1, items }));
    const { alpha, runtime } = await onMaps(world);
    // spec/app/maps/places.md, "Imported saved places are normalized once per place under a name"; spec/app/maps/index.md, "An empty saved list imports stored places once, and keeps them"
    await until(alpha, runtime, Screen, (s) => s.saved.length === 200 && s.keepable);
    const state = await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    expect(state.saved.slice(0, 3).map((saved) => saved.name)).toEqual(["Home", "Cafe", "Place 1"]);
    await until(alpha, runtime, Screen, () => localStorage.getItem("alpha/maps/saved@1") !== null);
    const written = JSON.parse(localStorage.getItem("alpha/maps/saved@1") ?? "[]") as ReadonlyArray<{ name: string }>;
    expect([written.length, written[0]?.name, localStorage.getItem("alpha.maps.saved-places.v1") === JSON.stringify({ version: 1, items })]).toEqual([200, "Home", true]);
  });

  it("An unreadable imported list leaves the saved list empty and usable (spec/app/maps/places.md, \"Story: Keep my saved places\")", async () => {
    const world = scene();
    localStorage.setItem("alpha.maps.saved-places.v1", JSON.stringify({ version: 1, items: [{ label: "Home", coordinate: { latitude: "north" } }] }));
    const { alpha, runtime } = await onMaps(world);
    // spec/app/maps/places.md, "Imported saved places are normalized once per place under a name"
    await until(alpha, runtime, Screen, (s) => s.link.provider !== 0);
    await typeMapSearch("48.85, 2.35");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && !s.pinning);
    expect([Boolean(button("Save")), document.body.textContent?.includes("Couldn't load saved places")]).toEqual([true, false]);
  });

  it("Let the agent read the place I am looking at, only by the handle it was told and once I approved (spec/app/maps/index.md, \"Story: Let the agent help with Maps\")", async () => {
    const world = scene();
    const { alpha, runtime, close } = await onMaps(world);
    await until(alpha, runtime, Screen, (s) => s.link.provider !== 0);

    // spec/app/maps/index.md, "While Maps is in front the agent is told what it shows, a place, a route or a search, by a handle that names it on this phone only": a search alone is never readable
    await typeMapSearch("gallery");
    await enter("Search Maps");
    await until(alpha, runtime, Screen, (s) => s.search.status === "Loaded" && s.results === 1);
    expect(await runtime.runPromise(mapsSelected())).toBeUndefined();
    await press("Harbour Gallery");
    await until(alpha, runtime, Screen, (s) => s.place !== 0);
    const selected = await runtime.runPromise(mapsSelected());
    if (selected === undefined) throw new Error("Maps named no place to the agent");
    expect([selected.kind, /^maps_[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(selected.id), selected.id.includes("gallery")]).toEqual(["map-place", true, false]);
    const target = { kind: selected.kind, id: selected.id, revision: selected.revision };

    // spec/app/maps/index.md, "The agent may ask to read the place on the card, which is put to the owner once its last read has ended": a selection changed since, or a read the owner did not approve, is never read
    const stale = await runtime.runPromise(readSelected({ type: "maps_read_selected", target: { ...target, revision: String(Number(target.revision) + 1) } }, () => Promise.resolve(true)));
    const unapproved = await runtime.runPromise(readSelected({ type: "maps_read_selected", target }, () => Promise.resolve(false)));
    expect([stale, unapproved]).toEqual([{ kind: "refused", code: "DEVICE_NOT_DISPATCHED" }, { kind: "refused", code: "DEVICE_NOT_DISPATCHED" }]);
    expect((await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).asked).toBe(0);

    // spec/app/maps/index.md, "Approving hands the agent the place shown, as a read sent once under its question's number, or starts guidance on the route shown"; spec/app/maps/index.md, "The agent is told how its read ended: delivered, refused, or unknown when no answer can be trusted"
    const read = await runtime.runPromise(readSelected({ type: "maps_read_selected", target }, () => Promise.resolve(true)));
    expect(read).toMatchObject({ kind: "applied", result: { kind: "maps_read_selected", target, fields: { kind: "map-place", label: "Harbour Gallery" } } });
    const at = (read as { result: { fields: { coordinate: { latitude: number; longitude: number } } } }).result.fields.coordinate;
    expect([at.latitude, at.longitude].map((degrees) => Math.round(degrees * 1e4))).toEqual([437333, 74167]);
    await until(alpha, runtime, Screen, (s) => s.asked === 1 && s.telling.id === 1 && s.telling.outcome !== "Sent" && s.question === "NoQuestion");

    // spec/app/maps/index.md, "No place reaches the agent without the owner's approval of that place": outside Maps nothing is shown
    await hardware("home");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.at(-1) !== "Maps");
    expect(await runtime.runPromise(mapsSelected())).toBeUndefined();
    await close();

    // spec/app/maps/index.md, "Approving hands the agent the place shown, as a read sent once under its question's number, or starts guidance on the route shown": a place Google served is read too, with Google's credit
    const googleWorld = scene();
    const google = await openGoogleMaps(googleWorld, { tiles: true });
    await typeMapSearch("gallery");
    await enter("Search Maps");
    await until(google.alpha, google.runtime, Screen, (s) => s.search.status === "Loaded" && s.results === 1);
    await press("Harbour Gallery");
    await until(google.alpha, google.runtime, Screen, (s) => s.place !== 0);
    const googleSelected = await google.runtime.runPromise(mapsSelected());
    if (googleSelected === undefined) throw new Error("Google's Maps named no place to the agent");
    const googleTarget = { kind: googleSelected.kind, id: googleSelected.id, revision: googleSelected.revision };
    expect(await google.runtime.runPromise(readSelected({ type: "maps_read_selected", target: googleTarget }, () => Promise.resolve(true))))
      .toMatchObject({ kind: "applied", result: { target: googleTarget, fields: { kind: "map-place", providerId: "eliza-cloud-google", label: "Harbour Gallery" } } });
  });

  it("The agent shows a place and proposes a route from the phone, which only I start (spec/app/maps/index.md, \"Story: Let the agent help with Maps\")", async () => {
    const world = { ...scene(), phone: true };
    const start = { latitude: 43.7300, longitude: 7.4200 };
    world.maps.routes = [cloudRoute("fast", start, harbour.coordinate, 400, 3)];
    const { alpha, runtime } = await openMaps(world);
    await hardware("home");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.at(-1) !== "Maps");
    const cafe = { provider: "eliza-cloud", providerPlaceId: harbour.id, name: harbour.name, coordinates: harbour.coordinate, categories: [] };
    const asks = async (...request: Parameters<typeof navigated>) => {
      let answer: unknown;
      await drawn(async () => { answer = await runtime.runPromise(navigated(...request)); });
      return answer;
    };

    expect(await asks({ kind: "start", request: { destination: cafe, travelMode: "drive" } }, true))
      .toMatchObject({ failed: { code: "MAPS_DEVICE_UNAVAILABLE" } });
    expect(document.querySelector("section[aria-label=Maps]")).toBeNull();

    // spec/app/maps/index.md, "A map card in the conversation opens its place on the phone's map once Maps is on screen, never over navigation": asked from Home, the shell brings Maps forward first
    expect(await asks({ kind: "select", place: cafe })).toEqual({ status: { state: "selected", placeName: "Harbour Cafe" } });
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && !s.trip.away);
    expect((await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.get()))).trail.at(-1)).toBe("Maps");

    // spec/app/maps/index.md, "The agent may propose a route to a place from coordinates, another place or the phone, which is put to the owner when it arrives": the route is asked from the phone's own fix and waits for the owner's Start
    expect(await asks({ kind: "start", request: { destination: cafe, travelMode: "drive" } })).toEqual({ status: { state: "awaiting-confirmation", placeName: "Harbour Cafe", travelMode: "drive" } });
    await until(alpha, runtime, Screen, (s) => s.trip.route !== 0 && s.question === "StartTrip" && s.trip.guidance === "Stopped");
    expect(world.maps.asked.at(-1)?.body).toMatchObject({ from: start, to: harbour.coordinate, mode: "drive" });

    // spec/app/maps/index.md, "The agent may reroute the guidance the owner started, from a fix that can guide when the reroute is sent, or stop it": with no guidance the agent is told so
    expect(await asks({ kind: "stop" })).toEqual({ failed: { code: "MAPS_DEVICE_UNAVAILABLE", message: "No guidance is running to stop." } });

    // spec/app/maps/index.md, "A map card in the conversation opens its place on the phone's map once Maps is on screen, never over navigation"
    const current = () => runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    const preview = await current();
    const reopen = async () => {
      expect(await asks({ kind: "select", place: cafe })).toMatchObject({ status: { state: "selected" } });
      expect(await current()).toMatchObject({
        place: preview.place, directions: false, question: "NoQuestion", review: { showing: false },
        trip: { route: preview.trip.route }, chosen: preview.chosen,
      });
      expect(button("Directions")).toBeDefined();
    };
    await reopen();
    const delayed = Promise.withResolvers<void>();
    onTestFinished(() => delayed.resolve());
    world.maps.routeAnswer = delayed.promise;
    expect(await asks({ kind: "start", request: { destination: cafe, travelMode: "drive" } })).toMatchObject({ status: { state: "awaiting-confirmation" } });
    await until(alpha, runtime, Screen, (s) => s.trip.plan.status === "Loading");
    await reopen();
    await drawn(() => delayed.resolve());
    await later(alpha, 100);
    expect(await current()).toMatchObject({ directions: false, question: "NoQuestion", trip: { route: preview.trip.route, plan: { status: "Idle" } } });
  });

  it('Proposes a route from Home on cold Maps start and after permission is granted without prompting Android (spec/app/maps/index.md, "Story: Let the agent help with Maps")', async () => {
    const start = { latitude: 43.7300, longitude: 7.4200 };
    const cafe = { provider: "eliza-cloud", providerPlaceId: harbour.id, name: harbour.name, coordinates: harbour.coordinate, categories: [] };
    const askFrom = async (runtime: ReturnType<typeof maps.runtime>, operation: Parameters<typeof navigated>[0]) => {
      let answer: unknown;
      await drawn(async () => { answer = await runtime.runPromise(navigated(operation)); });
      return answer;
    };

    // spec/app/maps/index.md, "The agent may propose a route to a place from coordinates, another place or the phone, which is put to the owner when it arrives": cold start from Home observes already-granted location before proposing the route
    const coldWorld = { ...scene(), phone: true };
    coldWorld.maps.allowed = "granted";
    coldWorld.maps.precision = "precise";
    coldWorld.maps.routes = [cloudRoute("fast", start, harbour.coordinate, 400, 3)];
    const cold = await open(coldWorld, only("home", "view:Maps"));
    const coldRuntime = maps.runtime(cold.alpha);
    expect(await askFrom(coldRuntime, { kind: "start", request: { destination: cafe, travelMode: "drive" } })).toEqual({
      status: { state: "awaiting-confirmation", placeName: "Harbour Cafe", travelMode: "drive" },
    });
    await until(cold.alpha, coldRuntime, Screen, (s) => s.trip.route !== 0 && s.question === "StartTrip" && s.trip.guidance === "Stopped");
    expect((await coldRuntime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).link.location).toEqual({ grant: "Granted", asked: false });
    expect(coldWorld.maps.asked.at(-1)?.body).toMatchObject({ from: start, to: harbour.coordinate, mode: "drive" });
    const other = { ...cafe, providerPlaceId: gallery.id, name: gallery.name, coordinates: gallery.coordinate };
    const preview = await coldRuntime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    expect(await askFrom(coldRuntime, { kind: "start", request: { destination: other, travelMode: "drive" } })).toMatchObject({
      failed: { code: "MAPS_DEVICE_UNAVAILABLE" },
    });
    expect(await coldRuntime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).toMatchObject({
      place: preview.place, trip: { route: preview.trip.route }, question: "StartTrip", review: preview.review,
    });
    await cold.close();

    // spec/app/maps/index.md, "What Android reports about location is taken at once; guidance without it ends": re-entering Maps from Home after Android grants location observes it without prompting
    const laterWorld = { ...scene(), phone: true };
    laterWorld.maps.allowed = "denied";
    laterWorld.maps.routes = [cloudRoute("fast", start, harbour.coordinate, 400, 3)];
    const reopened = await openMaps(laterWorld);
    await hardware("home");
    await until(reopened.alpha, reopened.alpha.runtime, Shell, (s) => s.trail.at(-1) !== "Maps");
    laterWorld.maps.allowed = "granted";
    laterWorld.maps.precision = "precise";
    expect(await askFrom(reopened.runtime, { kind: "start", request: { destination: cafe, travelMode: "drive" } })).toEqual({
      status: { state: "awaiting-confirmation", placeName: "Harbour Cafe", travelMode: "drive" },
    });
    await until(reopened.alpha, reopened.runtime, Screen, (s) => s.trip.route !== 0 && s.question === "StartTrip" && s.trip.guidance === "Stopped");
    expect((await reopened.runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).link.location.asked).toBe(false);
    await reopened.close();

    const promptWorld = { ...scene(), phone: true };
    promptWorld.maps.allowed = "prompt";
    const unasked = await open(promptWorld, only("home", "view:Maps"));
    const unaskedRuntime = maps.runtime(unasked.alpha);
    expect(await askFrom(unaskedRuntime, { kind: "start", request: { destination: cafe, travelMode: "drive" } })).toEqual({
      status: { state: "awaiting-location", placeName: "Harbour Cafe" },
    });
    expect((await unaskedRuntime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).link.location).toEqual({ grant: "Unasked", asked: false });

    // spec/app/maps/index.md, "Another account hides every route, place and search of the last one, and ends its guidance": a permission read cannot carry the agent's destination across accounts
    const reading = Promise.withResolvers<void>();
    const permission = Promise.withResolvers<void>();
    onTestFinished(() => permission.resolve());
    promptWorld.maps.allowed = "granted";
    promptWorld.maps.permissionRead = () => {
      reading.resolve();
      return permission.promise;
    };
    await seen(false);
    await until(unasked.alpha, unaskedRuntime, Screen, (s) => s.trip.away);
    await seen(true);
    await reading.promise;
    const late = await askFrom(unaskedRuntime, { kind: "start", request: { destination: other, travelMode: "drive" } });
    expect(late).toEqual({ status: { state: "awaiting-location", placeName: other.name } });
    await hardware("home");
    await until(unasked.alpha, unaskedRuntime, Screen, (s) => s.trip.away);
    delete promptWorld.maps.permissionRead;
    promptWorld.maps.allowed = "prompt";
    promptWorld.signedIn = false;
    await until(unasked.alpha, unasked.alpha.runtime, Shell, (s) => s.trail.length === 0);
    await showMaps(unasked.alpha);
    await until(unasked.alpha, unaskedRuntime, Screen, (s) => s.link.account === 0 && !s.trip.away);
    await drawn(() => permission.resolve());
    expect(await unaskedRuntime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).toMatchObject({
      place: 0, question: "NoQuestion", link: { location: { grant: "Unasked" } },
    });
    await unasked.close();
  });

  it("A Calendar event hands Maps its place's words, and Back goes back to the event (spec/app/maps/index.md, \"Story: Come from a Calendar event\")", async () => {
    const world = scene();
    localStorage.setItem("alpha.maps.saved-places.v1", JSON.stringify({ version: 1, items: [
      { id: "s1", label: "Studio", coordinate: { latitude: 43.73, longitude: 7.42 }, savedAt: 1 },
    ] }));
    const { alpha } = await open(world, only("home", "view:Maps", "view:Calendar"));
    await showMaps(alpha);
    const runtime = maps.runtime(alpha);
    await until(alpha, runtime, Screen, (s) => s.link.provider !== 0 && s.saved.length === 1);
    const openEventSearch = async () => {
      await act(async () => { await runtime.runPromise(handedOver("harbour", 7)); });
      await until(alpha, runtime, Screen, (s) => s.searching && s.fromEvent === 7 && s.search.status === "Loaded" && s.results === 2);
    };
    // spec/app/maps/index.md, "Saved places open from the map or the search"
    await press("Studio");
    await until(alpha, runtime, Screen, (s) => s.place !== 0 && s.place === s.saved[0]?.place);
    await hardware("back");
    await until(alpha, runtime, Screen, (s) => s.place === 0 && !s.searching);
    // spec/app/maps/index.md, "A query another app hands to Maps opens as a search, never over navigation"
    await openEventSearch();
    // spec/app/maps/index.md, "Back leaves one mode: navigation to its directions, directions to the place, the place to the search, the search to the map"
    await hardware("back");
    await until(alpha, runtime, Screen, (s) => !s.searching && s.fromEvent === 0);
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.at(-1) === "Calendar");

    // spec/app/maps/index.md, "Back to the event opens the event Maps came from, once, and not while navigating"
    await showMaps(alpha);
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.at(-1) === "Maps");
    await openEventSearch();
    await press("Back to event");
    await until(alpha, runtime, Screen, (s) => s.fromEvent === 0);
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.at(-1) === "Calendar");
  });

  it(`Uses one current account's pending read-ahead on the first opening (spec/app/maps/connection.md, "Soon after Alpha starts, the account and the coverage are read ahead, and an opening within ten minutes takes them")`, async () => {
    const cold = { ...scene(), phone: true };
    const direct = await openMaps(cold);
    await later(direct.alpha, 4_000);
    expect(cold.maps.coverageReads).toBe(1);
    await closeAll();

    const world = { ...scene(), phone: true };
    const answer = Promise.withResolvers<void>();
    world.maps.coverageAnswer = answer.promise;
    const { alpha } = await open(world, withMaps);
    await later(alpha, 2_500);
    await vi.waitFor(() => expect(world.maps.coverageReads).toBe(1));
    await showMaps(alpha);
    await later(alpha, 610_000);
    expect(world.maps.coverageReads).toBe(1);
    answer.resolve();
    await until(alpha, maps.runtime(alpha), Screen, (s) => s.link.provider !== 0);
    expect(world.maps.coverageReads).toBe(1);
    await closeAll();

    const signedOut = { ...scene(), phone: true };
    const other = await open(signedOut, withMaps);
    await later(other.alpha, 2_500);
    await vi.waitFor(() => expect(signedOut.maps.coverageReads).toBe(1));
    signedOut.signedIn = false;
    const signedOutReads = signedOut.accountReads;
    await showMaps(other.alpha);
    await until(other.alpha, maps.runtime(other.alpha), Screen, (s) => s.link.known && s.link.account === 0);
    expect([signedOut.maps.tiles, signedOut.accountReads - signedOutReads, signedOut.maps.coverageReads]).toEqual([[], 0, 1]);
    await closeAll();

    const drawsRaster = (world: ReturnType<typeof scene>) => {
      if (!world.maps.coverage.available) throw new Error("expected available coverage");
      world.maps.coverage = {
        ...world.maps.coverage,
        capabilities: { ...world.maps.coverage.capabilities, map: true },
        tiles: { urlTemplate: "/api/v1/maps/tiles/{z}/{x}/{y}", mapType: "roadmap", minZoom: 0, maxZoom: 22, tileSize: 256, attribution: "Test" },
      };
    };
    const expiredOn = async (world: ReturnType<typeof scene>) => {
      drawsRaster(world);
      const running = await open(world, withMaps);
      await later(running.alpha, 2_500);
      await vi.waitFor(() => expect(world.maps.coverageReads).toBe(1));
      await later(running.alpha, 610_000);
      return { alpha: running.alpha, runtime: maps.runtime(running.alpha) };
    };
    const askedSince = (world: ReturnType<typeof scene>) => {
      const from = [world.accountReads, world.maps.coverageReads, world.maps.tiles.length];
      return () => [world.accountReads - from[0], world.maps.coverageReads - from[1], world.maps.tiles.length - from[2]];
    };

    const expired = { ...scene(), phone: true };
    const late = await expiredOn(expired);
    const lateAsked = askedSince(expired);
    const held = Promise.withResolvers<void>();
    expired.accountAnswer = held.promise;
    expired.maps.coverageAnswer = held.promise;
    expired.maps.tileAnswer = held.promise;
    await showMaps(late.alpha);
    await vi.waitFor(() => expect(lateAsked()).toEqual([1, 1, 1]));
    held.resolve();
    await until(late.alpha, late.runtime, Screen, (s) => s.link.provider !== 0 && s.link.basemap === "Cloud");
    expect([lateAsked(), expired.maps.tiles.at(-1)]).toEqual([[1, 1, 1], "3/1/2"]);
    await closeAll();

    // spec/app/maps/connection.md, "A wait Cloud names holds every Maps request back until it ends: a rate limit for at most a day, a spent allowance for at most 400 days, and any other wait one minute": a spent allowance named to the first tile asked at the opening holds Maps, and the next opening's first tile is refused without asking Cloud
    const spent = { ...scene(), phone: true };
    const broke = await expiredOn(spent);
    spent.maps.tilesAllowanceUntil = spent.now + 86_400_000;
    const firstAsked = askedSince(spent);
    await showMaps(broke.alpha);
    await until(broke.alpha, broke.runtime, Screen, (s) => s.link.coverage.status === "Failed" && s.link.wait === "AllowanceSpent" && s.link.held > 0);
    expect(firstAsked()).toEqual([1, 1, 1]);
    await hardware("home");
    await until(broke.alpha, broke.alpha.runtime, Shell, (s) => s.trail.length === 0);
    const againAsked = askedSince(spent);
    const failedRead = (await broke.runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).link.coverage.ticket;
    await showMaps(broke.alpha);
    await until(broke.alpha, broke.runtime, Screen, (s) => s.link.coverage.ticket > failedRead && s.link.coverage.status === "Failed" && s.link.provider === 0 && s.link.held > 0);
    expect(againAsked()).toEqual([1, 1, 0]);
  });

  it(`Keeps the world map usable when old Cloud tiles return 402, retries Google tiles, and keeps search available (spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"; spec/app/maps/connection.md, "Google's content is drawn only on Google's own map, whose only credit is the Google Maps badge")`, async () => {
    const world = { ...scene(), phone: true };
    if (!world.maps.coverage.available) throw new Error("expected available coverage");
    world.maps.coverage = {
      ...world.maps.coverage,
      providerId: "google",
      sources: { data: "Google Maps", search: "Google Maps", routing: "Google Maps" },
      capabilities: { ...world.maps.coverage.capabilities, map: true },
      tiles: { urlTemplate: "/api/v1/maps/tiles/{z}/{x}/{y}", mapType: "roadmap", minZoom: 0, maxZoom: 22, tileSize: 256, attribution: "Google" },
    };
    world.maps.tilesInsufficientCredits = true;
    const { alpha, runtime } = await openMaps(world, (s) => s.link.coverage.status === "Loaded" || s.link.coverage.status === "Failed");

    const failed = await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    expect([failed.link.coverage.status, failed.link.provider, failed.link.google, failed.link.basemap, failed.link.held, world.maps.tiles]).toEqual(["Failed", 0, false, "World", 0, ["3/1/2"]]);
    expect(document.querySelector("[role=application]")).not.toBeNull();

    world.maps.tilesInsufficientCredits = false;
    world.maps.tilesAllowanceUntil = world.now + 120_000;
    await press("Retry");
    await until(alpha, runtime, Screen, (s) => s.link.wait === "AllowanceSpent" && s.link.held > 0 && s.link.coverage.status === "Failed");
    const reads = world.maps.coverageReads;
    await later(alpha, 31_000);
    await vi.waitFor(() => expect(world.maps.coverageReads).toBeGreaterThan(reads));
    await until(alpha, runtime, Screen, (s) => s.link.coverage.status === "Failed");
    expect(world.maps.tiles).toEqual(["3/1/2", "3/1/2"]);

    await later(alpha, 90_000);
    await later(alpha, 31_000);
    await until(alpha, runtime, Screen, (s) => s.link.provider !== 0 && s.link.google && s.link.basemap === "Cloud");
    expect(world.maps.tiles).toEqual(["3/1/2", "3/1/2", "3/1/2"]);
    const cached = await runtime.runPromise(tile(3, 1, 2, new AbortController().signal));
    expect([cached.byteLength > 0, world.maps.tiles]).toEqual([true, ["3/1/2", "3/1/2", "3/1/2"]]);

    world.maps.tilesInsufficientCredits = true;
    await expect(runtime.runPromise(tile(1, 1, 0, new AbortController().signal))).rejects.toThrow();
    await searchFor(alpha, runtime, "harbour");
    expect(results()).toEqual(["Harbour Cafe", "Harbour Gallery"]);

    // spec/app/maps/connection.md, "A wait Cloud names holds every Maps request back until it ends: a rate limit for at most a day, a spent allowance for at most 400 days, and any other wait one minute": a rate-limited first tile still installs the cloud map and holds nothing
    const reopen = async () => {
      await hardware("home");
      await until(alpha, alpha.runtime, Shell, (s) => s.trail.length === 0);
      await showMaps(alpha);
    };
    world.maps.tilesInsufficientCredits = false;
    world.signedIn = false;
    await reopen();
    await until(alpha, runtime, Screen, (s) => s.link.account === 0);
    world.signedIn = true;
    world.maps.tilesLimited = 30;
    const probes = world.maps.tiles.length;
    await reopen();
    await until(alpha, runtime, Screen, (s) => s.link.provider !== 0 && s.link.basemap === "Cloud");
    const limited = await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()));
    expect([limited.link.held, limited.link.google, world.maps.tiles.length - probes]).toEqual([0, true, 1]);

    // spec/app/maps/connection.md, "A tile is kept only in memory, only as long as Cloud's answer to it allows, and is forgotten with the account": a tile is asked once while its max-age lasts and again after it, and a tile with no max-age every time
    const draw = (y: number) => runtime.runPromise(tile(5, 9, y, new AbortController().signal));
    const asked = world.maps.tiles.length;
    await draw(11);
    await draw(11);
    await later(alpha, 61_000);
    await draw(11);
    world.maps.tileMaxAge = 0;
    await draw(12);
    await draw(12);
    expect(world.maps.tiles.slice(asked)).toEqual(["5/9/11", "5/9/11", "5/9/12", "5/9/12"]);

    // spec/app/maps/connection.md, "A tile is asked of Cloud once at a time: another drawing of it waits on the same answer, and the read stops only when nothing waits on it": two drawings of one tile ask Cloud once, and a drawing no longer wanting it stops waiting at once
    const both = await Promise.all([draw(13), draw(13)]);
    expect([both.map((bytes) => bytes.byteLength > 0), world.maps.tiles.slice(asked).filter((key) => key === "5/9/13")]).toEqual([[true, true], ["5/9/13"]]);
    const gone = new AbortController();
    gone.abort();
    await expect(runtime.runPromise(tile(5, 9, 14, gone.signal))).rejects.toThrow();

    // spec/app/maps/connection.md, "A tile Cloud cannot answer yet is asked again once, when the short wait it names ends": a tile Cloud is preparing is drawn on the second ask, a second later
    world.maps.tilesUnavailable = 1;
    const warmFrom = world.maps.tiles.length;
    let warmed = 0;
    const warming = Promise.all([draw(30), draw(30)]).then((tiles) => { warmed = tiles.filter((bytes) => bytes.byteLength > 0).length; });
    await drawn(() => vi.waitFor(() => expect(world.maps.tiles.at(-1)).toBe("5/9/30")));
    await later(alpha, 500);
    expect(world.maps.tiles.slice(warmFrom)).toEqual(["5/9/30"]);
    await vi.waitFor(async () => { await later(alpha, 500); expect(warmed).toBe(2); }, { timeout: 10_000 });
    await warming;
    expect(world.maps.tiles.slice(warmFrom)).toEqual(["5/9/30", "5/9/30"]);

    world.maps.tilesUnavailable = 1;
    const leaving = new AbortController();
    const cancelled = runtime.runPromise(tile(5, 9, 31, leaving.signal)).then(() => true, () => false);
    await drawn(() => vi.waitFor(() => expect(world.maps.tiles.at(-1)).toBe("5/9/31")));
    await later(alpha, 500);
    leaving.abort();
    expect(await cancelled).toBe(false);
    await later(alpha, 1500);
    expect(world.maps.tiles.filter((key) => key === "5/9/31")).toEqual(["5/9/31"]);

    // spec/app/maps/credits.md, "By the owner's choice, the map asks ahead for the tiles it is about to show": a tile asked ahead is drawn from memory, once, without asking Cloud again
    const aheadFrom = world.maps.tiles.length;
    await runtime.runPromise(tileAhead(5, 9, 20));
    const drawnAhead = await draw(20);
    expect([drawnAhead.byteLength > 0, world.maps.tiles.slice(aheadFrom)]).toEqual([true, ["5/9/20"]]);
    await draw(20);
    expect(world.maps.tiles.slice(aheadFrom)).toEqual(["5/9/20", "5/9/20"]);

    // spec/app/maps/connection.md, "A tile is kept only in memory, only as long as Cloud's answer to it allows, and is forgotten with the account"
    const delayed = Promise.withResolvers<void>();
    world.maps.tileMaxAge = 60;
    world.maps.tileAnswer = delayed.promise;
    const previous = draw(15).then(() => true, () => false);
    try {
      await drawn(() => vi.waitFor(() => expect(world.maps.tiles.at(-1)).toBe("5/9/15")));
      world.signedIn = false;
      await reopen();
      await until(alpha, runtime, Screen, (s) => s.link.account === 0);
      world.signedIn = true;
      delete world.maps.tileAnswer;
      await reopen();
      await until(alpha, runtime, Screen, (s) => s.link.provider !== 0);
      expect((await draw(15)).byteLength).toBeGreaterThan(0);
    } finally {
      delayed.resolve();
    }
    expect([await previous, world.maps.tiles.filter((key) => key === "5/9/15")]).toEqual([false, ["5/9/15", "5/9/15"]]);
  });

  it(`Falls back to AlphaNetworkLocation after 4 seconds indoors and offsets the search bar by the safe top inset (spec/app/maps/connection.md, "Story: Use my location")`, async () => {
    const world = { ...scene(), phone: true };
    world.maps.allowed = "granted";
    world.maps.precision = "precise";
    world.maps.here = undefined;
    const { alpha, runtime } = await openMaps(world, (s) => s.link.provider !== 0 && s.link.location.grant === "Granted" && s.quiet);

    const searchBox = document.querySelector<HTMLInputElement>("input[aria-label='Search Maps']")?.closest("form");
    expect(searchBox?.className).toContain("var(--alpha-safe-top)");

    await later(alpha, 4_000);
    await until(alpha, runtime, Screen, (s) => !s.quiet && s.link.locator === "Nobody");
    const store = await runtime.runPromise(Atlas);
    expect([world.platform.network.asked.length, store.snapshot().here]).toEqual([1, { at: { lat: 51_500_000, lng: -120_000 }, accuracy: 40, approximate: true }]);
    expect(document.body.textContent).not.toContain("No location fix");
  });

  it(`Keeps waiting for GPS when neither the networks nor the phone has a rough position (spec/app/maps/connection.md, "Story: Use my location")`, async () => {
    const world = { ...scene(), phone: true };
    world.maps.allowed = "granted";
    world.maps.here = undefined;
    world.maps.network = undefined;
    world.platform.network.failing = true;
    const { alpha, runtime } = await openMaps(world, (s) => s.link.provider !== 0 && s.link.location.grant === "Granted" && s.quiet);

    await later(alpha, 4_000);
    await vi.waitFor(() => expect(world.platform.network.asked).toHaveLength(1));
    await later(alpha, 1_000);
    expect((await runtime.runPromise(Effect.flatMap(Screen, (screen) => screen.get()))).link.locator).toBe("Finder");
    move(world.maps, 43.73, 7.42, 8, world.now);
    await until(alpha, runtime, Screen, (s) => s.link.locator === "Nobody");
    expect((await runtime.runPromise(Atlas)).snapshot().here).toMatchObject({ at: { lat: 43_730_000, lng: 7_420_000 }, accuracy: 8 });
  });

  it(`Stops the foreground navigation service even when StartLocation immediately follows StopGuidance (spec/app/maps/index.md, "End stops guidance and its location and goes back to the directions")`, async () => {
    const world = { ...scene(), phone: true };
    const { alpha, runtime } = await startHarbourGuidance(world, (s) => s.trip.guidance === "Going" && s.trip.service === "Running");
    expect(world.maps.guidance.session).toBe("alpha-maps-1");

    world.maps.here = { latitude: 43.7310, longitude: 7.4205, accuracy: 8 };
    await act(async () => {
      await runtime.runPromise(Effect.gen(function* () {
        const screen = yield* Screen;
        yield* screen.send({ type: "endGuidance" });
        yield* screen.send({ type: "useMyLocation" });
      }));
    });
    await until(alpha, runtime, Screen, (s) => s.trip.guidance === "Stopped" && s.link.locator === "Nobody");
    await later(alpha, 50);

    expect(world.maps.guidance.session).toBeUndefined();
    expect(world.maps.watches.size).toBe(0);
  });

  it(`Offers all six quick-category search chips in the Kinds of place nav and searches Pharmacy on tap (spec/app/maps/index.md, "Story: Search for a place")`, async () => {
    const world = { ...scene(), phone: true };
    const { alpha, runtime } = await openMaps(world);

    await press("Search");
    await until(alpha, runtime, Screen, (s) => s.searching);

    const nav = document.querySelector<HTMLElement>("nav[aria-label='Kinds of place']");
    expect(nav).not.toBeNull();
    const chipNames = [...(nav?.querySelectorAll("button") ?? [])].map((btn) => btn.textContent?.trim());
    expect(chipNames).toEqual(["Coffee", "Food", "Gas", "Pharmacy", "Groceries", "Gym"]);

    await press("Pharmacy");
    await until(alpha, runtime, Screen, (s) => s.search.status === "Loaded");
    expect((world.maps.asked.at(-1)?.body as { query?: string } | undefined)?.query).toBe("pharmacy");
  });

  it(`Offers a Sign in action in the signed-out status pill and spaces attribution cleanly beside Recenter (spec/app/maps/connection.md, "Story: Serve Maps through my cloud account"; spec/app/maps/credits.md, "Story: See the map for what I am looking at")`, async () => {
    const world = { ...scene(), phone: true };
    world.signedIn = false;
    const { alpha } = await openMaps(world, (s) => s.link.known && s.link.account === 0);

    const statusCard = document.querySelector<HTMLElement>("[role=status][aria-label='Maps status']");
    expect(statusCard?.textContent).toContain("Sign in required");
    expect(statusCard?.className).toContain("shadow-float");
    expect(button("Sign in")).toBeDefined();

    const creditLink = [...document.querySelectorAll<HTMLAnchorElement>("section[aria-label=Maps] a")].find((link) => link.textContent === "OpenFreeMap");
    const creditPill = creditLink?.closest("span");
    const creditRow = creditPill?.parentElement;
    expect(creditPill?.textContent).toContain("OpenMapTiles");
    expect(creditPill?.textContent).toContain("OpenStreetMap");
    expect(creditPill?.className).toContain("[&_a]:no-underline");
    expect(creditRow?.className).toContain("right-21");

    await press("Sign in");
    await until(alpha, alpha.runtime, Layers, (state) => layerListed(state, "account"));
  });

  it(`Uses available indoor positions without delaying handed-over searches or app switches (spec/app/maps/index.md, "A query another app hands to Maps opens as a search, never over navigation"; spec/app/maps/connection.md, "Story: Use my location")`, async () => {
    const world = { ...scene(), phone: true };
    world.maps.allowed = "granted";
    world.maps.precision = "precise";
    world.maps.here = undefined;
    world.platform.network.lat = 37.329;
    world.platform.network.lng = -121.889;
    world.platform.network.accuracy = 45;
    const { alpha } = await open(world, withMaps);
    const runtime = maps.runtime(alpha);
    const { NetworkLocation } = await import("../src/platform/networkLocation.vibe");
    expect((await alpha.runtime.runPromise(Effect.flatMap(NetworkLocation, (net) => net.locate())))._tag).toBe("Some");
    act(() => { handToMaps("harbour"); });
    await showMaps(alpha);
    await until(alpha, runtime, Screen, (s) => s.searching && s.search.status === "Loaded" && s.results === 2);
    const search = world.maps.asked.find((entry) => entry.path === "/api/v1/maps/places/search");
    expect(search?.body).toEqual({ query: "harbour", limit: 10, near: { latitude: 37.329, longitude: -121.889 } });
    expect(world.platform.network.asked).toHaveLength(1);
    await closeAll();

    const slowWorld = { ...scene(), phone: true };
    slowWorld.maps.allowed = "granted";
    slowWorld.maps.precision = "precise";
    slowWorld.maps.here = undefined;
    const pending = Promise.withResolvers<void>();
    slowWorld.platform.network.answer = pending.promise;
    const slow = await open(slowWorld, withMaps);
    const slowRuntime = maps.runtime(slow.alpha);
    const lookup = slow.alpha.runtime.runPromise(Effect.flatMap(NetworkLocation, (net) => net.locate()));
    try {
      await vi.waitFor(() => expect(slowWorld.platform.network.asked).toHaveLength(1));
      act(() => { handToMaps("harbour"); });
      await showMaps(slow.alpha);
      await until(slow.alpha, slowRuntime, Screen, (s) => s.search.status === "Loaded" && s.results === 2);
      const fallbackSearch = slowWorld.maps.asked.find((entry) => entry.path === "/api/v1/maps/places/search");
      expect(fallbackSearch?.body).toEqual({ query: "harbour", limit: 10 });
      await hardware("home");
      await until(slow.alpha, slowRuntime, Screen, (s) => s.trip.away);
      slowWorld.maps.permissionRead = () => pending.promise;
      await showMaps(slow.alpha);
      await until(slow.alpha, slowRuntime, Screen, (s) => !s.trip.away);
      await hardware("home");
      await until(slow.alpha, slowRuntime, Screen, (s) => s.trip.away);
    } finally {
      pending.resolve();
    }
    await lookup;
    expect(slowWorld.maps.asked.filter((entry) => entry.path === "/api/v1/maps/places/search")).toHaveLength(1);
    expect((await slowRuntime.runPromise(Atlas)).snapshot().here).toBeUndefined();
    await closeAll();

    const cachedWorld = { ...scene(), phone: true };
    cachedWorld.maps.allowed = "granted";
    cachedWorld.maps.precision = "precise";
    cachedWorld.maps.here = undefined;
    const cached = await open(cachedWorld, withMaps);
    const cachedRuntime = maps.runtime(cached.alpha);
    expect((await cached.alpha.runtime.runPromise(Effect.flatMap(NetworkLocation, (net) => net.locate())))._tag).toBe("Some");
    await later(cached.alpha, 60_000);
    await showMaps(cached.alpha);
    await until(cached.alpha, cachedRuntime, Screen, (s) => s.link.provider !== 0 && s.quiet);
    await later(cached.alpha, 4_000);
    await until(cached.alpha, cachedRuntime, Screen, (s) => !s.quiet && s.link.locator === "Nobody");
    expect([cachedWorld.platform.network.asked.length, (await cachedRuntime.runPromise(Atlas)).snapshot().here]).toEqual([
      1,
      { at: { lat: 51_500_000, lng: -120_000 }, accuracy: 40, approximate: true },
    ]);
  });

  it(`Renders a non-interactive top status scrim behind Maps chrome in dark mode while keeping Search interactive (spec/app/maps/credits.md, "Story: See the map for what I am looking at"; spec/app/maps/connection.md, "Story: See the map")`, async () => {
    document.documentElement.classList.add("dark");
    document.documentElement.dataset.alphaTheme = "tokyo-night";
    onTestFinished(() => {
      document.documentElement.classList.remove("dark", "light");
      delete document.documentElement.dataset.alphaTheme;
    });
    const world = { ...scene(), phone: true };
    const { alpha, runtime } = await openMaps(world);

    const scrim = document.querySelector<HTMLElement>("section[aria-label=Maps] [data-maps-status-scrim]");
    const searchForm = document.querySelector<HTMLFormElement>("section[aria-label=Maps] form[role=search]");
    expect(scrim).not.toBeNull();
    expect(scrim?.getAttribute("aria-hidden")).toBe("true");
    expect(searchForm).not.toBeNull();
    expect(Boolean(scrim && searchForm && (scrim.compareDocumentPosition(searchForm) & Node.DOCUMENT_POSITION_FOLLOWING))).toBe(true);

    await searchFor(alpha, runtime, "harbour");
    expect(results()).toEqual(["Harbour Cafe", "Harbour Gallery"]);
  });
});
