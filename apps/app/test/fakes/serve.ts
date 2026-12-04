import { type IncomingMessage, type ServerResponse } from "node:http";
import { Readable } from "node:stream";
import type { ReadableStream as NodeStream } from "node:stream/web";
import type { Plugin, ViteDevServer } from "vite";
import type { Answering } from "./routes.ts";
import { seedReferenceWeek } from "./calendar.ts";
import { soldPlans } from "./cloud.ts";
import { developedRecording } from "./notes.ts";
import { type Scene, scene, services } from "./scene.ts";

/** One request of the dev server answered by `answer`, streamed back as it comes. */
export async function relay(answer: Answering, incoming: IncomingMessage, outgoing: ServerResponse) {
  const abort = new AbortController();
  incoming.on("close", () => { if (!incoming.complete) abort.abort(); });
  outgoing.on("close", () => { if (!outgoing.writableEnded) abort.abort(); });
  try {
    const body = incoming.method === "GET" || incoming.method === "HEAD" ? undefined : (Readable.toWeb(incoming) as ReadableStream<Uint8Array>);
    const headers = Object.entries(incoming.headers).flatMap(([name, value]) => (Array.isArray(value) ? value : [value ?? ""]).map((one): [string, string] => [name, one]));
    const response = await answer(new Request(new URL(incoming.url ?? "/", "http://fake"), { method: incoming.method, headers, body, signal: abort.signal, duplex: "half" } as RequestInit));
    if (outgoing.destroyed || outgoing.writableEnded) return;
    outgoing.writeHead(response.status, Object.fromEntries(response.headers)).flushHeaders();
    if (!response.body) return void outgoing.end();
    const sent = Readable.fromWeb(response.body as NodeStream<Uint8Array>);
    outgoing.on("close", () => sent.destroy());
    sent.pipe(outgoing);
  } catch {
    if (!outgoing.headersSent && !outgoing.destroyed) outgoing.writeHead(502, { "content-type": "application/json" }).end(JSON.stringify({ error: "fake_relay_failed" }));
  }
}

/**
 * What the dev server shows beyond the journeys' empty world, as develop's browser fixture does: the agent's calendar
 * holds develop's reference week, "Design review" at 3:00 PM today among it, "Design sync" keeps its recording, as
 * the fake phone's dev page holds it (`developedRecording`), so it plays as v119's did, its cloud sells eliza's plans, and its clock reads wall time instead of epoch 0.
 * Where a journey still holds a fake's default to another answer, it answers as eliza's agent and cloud do.
 */
export function developed(world: Scene): Scene {
  Object.defineProperty(world, "now", {
    get: () => Date.now(),
    set: () => {},
    enumerable: true,
    configurable: true,
  });
  world.plans = soldPlans;
  world.calendar.managedGoogle = true;
  world.maps.credited = true;
  world.ask.forksBefore = true;
  seedReferenceWeek(world.calendar, Date.now());
  const sync = world.notes.notes.find((note) => note.id === developedRecording.noteId);
  const { audioId, durationMs } = developedRecording;
  if (sync?.format?.kind === "voice") sync.format = { ...sync.format, data: { ...sync.format.data, recordingId: audioId, audio: { audioId, durationMs } } };
  return world;
}

/** The page's first script: the fake phone's plugins, which reach the dev server's /agent and /cloud as an Alpha image's native code would. */
const phoned = [{ tag: "script", attrs: { type: "module", src: "/test/fakes/page.ts" }, injectTo: "head-prepend" as const }];

/**
 * The fake phone over whatever agent and cloud the dev server answers, eliza's own included: `ALPHA_PHONE=1 pnpm dev`
 * shows Alpha as an Alpha image draws it, Phone, Messages and Contacts on Home among the rest, with eliza's agent and
 * cloud behind it. `apply: "serve"` keeps it out of every build.
 */
export function fakePhone(): Plugin {
  return { name: "alpha-fake-phone", apply: "serve", transformIndexHtml: () => phoned };
}

/**
 * The fake agent and cloud at the dev server's /agent and /cloud, from the routes the journeys use, so that `pnpm dev`
 * and the explore stage run with no agent; `apply: "serve"` keeps it out of every build. With `real` the agent is the one at that address.
 * With `phone` the page reaches them through the fake phone's plugins, as on an Alpha image.
 */
export function fakes(real?: string, phone = false): Plugin {
  const { agent, cloud } = services(developed(scene()));
  function attach(server: Pick<ViteDevServer, "middlewares">) {
    if (real === undefined) server.middlewares.use("/agent", (incoming, outgoing) => void relay(agent, incoming, outgoing));
    server.middlewares.use("/cloud", (incoming, outgoing) => void relay(cloud, incoming, outgoing));
  }
  return {
    name: "alpha-fakes",
    apply: "serve",
    transformIndexHtml: () => (phone ? [{ tag: "script", attrs: { type: "module", src: "/test/fakes/page.ts" }, injectTo: "head-prepend" }] : []),
    configureServer: attach,
    configurePreviewServer: attach,
    config: () => (real === undefined ? {} : { server: { proxy: { "/agent": { target: real, rewrite: (path: string) => path.slice("/agent".length) } } } }),
  };
}
