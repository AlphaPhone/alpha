import { type ChildProcess, spawn } from "node:child_process";
import { randomBytes, randomUUID } from "node:crypto";
import fs from "node:fs";
import { createServer } from "node:http";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import { json } from "node:stream/consumers";
import { DateTime, Effect, Schema } from "effect";
import type { RuntimeJsonBridge, RuntimeStatus, RuntimeStreamFrame } from "@elizaos/agent";
import { type Cloud, type DeviceKey, packagedWorkflowWorker, said, scratch, startCloud } from "@repo/eliza-harness";
import { createServer as createViteServer } from "vite";

/** The owner every journey of the pack signs in. */
const owner = "owner@alpha.test";

/** The run's one local cloud with one signed-in, funded owner, and a directory of the run for each agent it starts. */
export async function startRun() {
  const state = scratch();
  const cloud = await startCloud(state, [owner], 1_000_000);
  const key = cloud.owners.get(owner)!;
  const place = (name: string) => {
    const directory = path.join(state, name);
    fs.mkdirSync(directory, { recursive: true, mode: 0o700 });
    return directory;
  };
  return { cloud, key, place, stop: async () => { await cloud.stop(); fs.rmSync(state, { recursive: true, force: true }); } };
}

/** Whether something answers at each origin. */
export const answering = (origins: readonly string[]) => Promise.all(origins.map((origin) => fetch(origin).then(() => true, () => false)));

/** The bytes at `url` for the holder of `token`, as base64. */
export const bytesAt = async (url: string, token: string) =>
  Buffer.from(await (await fetch(url, { headers: { authorization: `Bearer ${token}` } })).arrayBuffer()).toString("base64");

/**
 * A dev server over eliza's agent and cloud as `pnpm dev` starts it: its configuration is a file, so a restart makes the
 * plugin afresh. It keeps its state in a directory of the run until `forget`; `leftovers` are the state directories of
 * runs that keep none, and `processes` the origins its agent and cloud answer at.
 */
export async function startDevServer() {
  const place = scratch();
  const temporary = path.join(place, "tmp");
  fs.mkdirSync(temporary);
  fs.symlinkSync(path.join(import.meta.dirname, "../node_modules"), path.join(place, "node_modules"), "dir");
  const configFile = path.join(place, "vite.config.mjs");
  fs.writeFileSync(configFile, 'import { eliza } from "@repo/eliza-harness";\nexport default { plugins: [eliza()] };\n');
  const before = { ALPHA_ELIZA_STATE: process.env.ALPHA_ELIZA_STATE, TMPDIR: process.env.TMPDIR };
  const restore = () => {
    for (const [name, value] of Object.entries(before)) {
      if (value === undefined) delete process.env[name];
      else process.env[name] = value;
    }
    fs.rmSync(place, { recursive: true, force: true });
  };
  process.env.ALPHA_ELIZA_STATE = path.join(place, "kept");
  process.env.TMPDIR = temporary;
  try {
    const server = await createViteServer({ configFile, root: place, logLevel: "silent", server: { host: "127.0.0.1", port: 0 } });
    await server.listen();
    return {
      server,
      url: () => server.resolvedUrls?.local[0] ?? "",
      processes: () => ["/agent", "/cloud"].map((route) => String((server.config.server.proxy?.[route] as { target: string }).target)),
      forget: () => { delete process.env.ALPHA_ELIZA_STATE; },
      leftovers: () => fs.readdirSync(temporary).filter((name) => name.startsWith("alpha-eliza-")),
      stop: async () => { await server.close(); restore(); },
    };
  } catch (cause) {
    restore();
    throw cause;
  }
}

/** The pack `pnpm --filter @repo/agent build` wrote: eliza's bundle and the three files eliza's agent service reads. */
const pack = path.join(import.meta.dirname, "../dist");
const read = (file: string) => JSON.parse(fs.readFileSync(path.join(pack, "host", file), "utf8")) as Record<string, unknown>;

/** A route as the host file lists it. */
export interface Listed {
  readonly method: string;
  readonly path: string;
  readonly stream?: boolean;
}

/** A grouped route table entry as `host.json` stores renderer routes. */
export interface ListedGroup {
  readonly prefixes: readonly string[];
  readonly id: string;
  readonly routes: readonly Listed[];
}

/** The policy the build wrote beside the bundle. */
export const policy = () => read("policy.json") as { actions: { allowed: string[]; refused: Record<string, string> }; plugins: { load: string[]; product?: string } };

/** The host file the build wrote, as eliza's agent service reads it. */
export const hostFile = () => read("host.json") as {
  privacy: { secretSwap: boolean; piiSwap: boolean };
  google: { gmailChanges: boolean; calendarEdits: boolean; driveChanges: boolean };
  retention?: { days: number; maxRowsPerRoom: number; intervalMinutes: number };
  views: { id: string; label: string; path: string; aliases?: string[] }[];
};

/** The raw route table from `host.json`, flat or grouped, as `defineRoutes` accepts it. */
export const routeTable = (channel: "routes" | "nativeRoutes" = "routes") =>
  read("host.json")[channel] as Listed[] | ListedGroup[];

/** Flatten a flat or grouped route table into its individual routes. */
export const flattenListed = (table: readonly Listed[] | readonly ListedGroup[]): Listed[] => {
  if (table.length === 0) return [];
  const first = table[0];
  if (first !== undefined && "routes" in first) {
    return (table as readonly ListedGroup[]).flatMap((group) => group.routes);
  }
  return [...(table as readonly Listed[])];
};

/** The routes the host file admits for the page. */
export const listed = (channel: "routes" | "nativeRoutes" = "routes"): Listed[] =>
  flattenListed(routeTable(channel));

/** The bundle's manifest as the build wrote it. */
export const manifest = () => JSON.parse(fs.readFileSync(path.join(pack, "bundle/manifest.json"), "utf8")) as {
  plugins: string[]; productPlugin?: string; packages: { name: string }[]; localInference: boolean; workflowWorkerSha256?: string; actions: { name: string }[];
};

/**
 * The workflow worker artifact the bundle pinned, as the phone stages it beside the bundle and names it in the launch
 * (`spec/agent/index.md`, "The launch names the pack's pinned workflow worker").
 */
export function pinnedWorker() {
  return packagedWorkflowWorker();
}

/** Read a separate restored pack, then read it again with an undeclared dependency in the selected worker. */
export async function readWorkerWithExtra(runtimeDir: string) {
  const copy = fs.mkdtempSync(path.join(fs.realpathSync(os.tmpdir()), "alpha-worker-extra-"));
  try {
    const relative = path.relative(pack, runtimeDir);
    const generation = path.join(copy, relative);
    fs.mkdirSync(path.dirname(generation), { recursive: true });
    fs.copyFileSync(path.join(path.dirname(runtimeDir), "manifest.json"), path.join(path.dirname(generation), "manifest.json"));
    fs.cpSync(runtimeDir, generation, { recursive: true });
    const verified = await packagedWorkflowWorker(copy);
    fs.writeFileSync(path.join(verified.runtimeDir, "unlisted-dependency.js"), "export default 0");
    return await packagedWorkflowWorker(copy);
  } finally {
    fs.rmSync(copy, { force: true, recursive: true });
  }
}

/**
 * The launch document eliza's agent service writes from the pack's host files for a signed-in owner
 * (`spec/os/agentService/config.md`, "The launch carries the active key's account"), against the run's own cloud: its
 * origin and the model it offers stand where a hosted deployment's would. `extra` adds the keys the phone adds: the pinned workflow worker, unless a journey names another.
 */
export async function launchFor(cloud: Cloud, key: DeviceKey, state: string, extra?: Record<string, unknown>) {
  const file = path.join(state, "launch.json");
  const host = read("host.json");
  const policy = read("policy.json") as { actions: { allowed: string[] }; plugins: { load: string[] } };
  const { data } = await said<{ data: { id: string }[] }>(`${cloud.local}/api/v1/models`, { headers: { authorization: `Bearer ${key.token}` } });
  const offered = data[0]?.id ?? "";
  const model = { ...(host.model as object), cloudBaseUrl: cloud.api, smallModel: offered, largeModel: offered, imageModel: offered };
  fs.writeFileSync(file, JSON.stringify({
    schema: 1, character: read("character.json"), policy: { actions: { allowed: policy.actions.allowed }, plugins: policy.plugins }, model,
    account: { userId: key.accountId, organizationId: key.organizationId }, embeddings: host.embeddings, persistMemory: host.persistMemory,
    callerRole: host.callerRole, hostContextRevision: host.hostContextRevision, views: host.views, privacy: host.privacy, google: host.google,
    ...(host.retention === undefined ? {} : { retention: host.retention }),
    ...(extra ?? { workflowWorker: await pinnedWorker() }),
  }), { mode: 0o600 });
  return file;
}

/** A fresh 32-byte task storage key, as eliza's TaskKeyCustody releases one for a signed-in launch. */
export const taskStorageKey = () => randomBytes(32).toString("base64");

/** The native vault's loopback boundary, with one synthetic secret and no retained prompt text. */
export async function startVaultBridge() {
  const token = randomBytes(32).toString("base64url");
  const secret = "evergreen";
  const replacement = "vaultreference";
  const decode = Schema.decodeUnknownSync(Schema.Union([
    Schema.Struct({ text: Schema.String }),
    Schema.Struct({ texts: Schema.Array(Schema.String) }),
  ]));
  const redact = (text: string) => ({
    ok: true, redacted: text.replaceAll(secret, replacement), replacementCount: text.split(secret).length - 1,
  });
  let requests = 0;
  const server = createServer(async (request, response) => {
    if (request.method !== "POST" || request.url !== "/redact" || request.headers.authorization !== `Bearer ${token}`) {
      response.writeHead(403).end();
      return;
    }
    try {
      const body = decode(await json(request));
      requests += 1;
      const result = "text" in body ? redact(body.text) : { ok: true, results: body.texts.map(redact) };
      response.writeHead(200, { "content-type": "application/json", connection: "close" })
        .end(JSON.stringify(result));
    } catch {
      response.writeHead(400).end();
    }
  });
  await new Promise<void>((resolve, reject) => server.once("error", reject).listen(0, "127.0.0.1", resolve));
  const address = server.address();
  if (address === null || typeof address === "string") throw new Error("Vault test bridge did not listen on a loopback port");
  return {
    secret, replacement, requests: () => requests,
    environment: { ALPHA_PASSWORDS_BRIDGE_URL: `http://127.0.0.1:${address.port}`, ALPHA_PASSWORDS_BRIDGE_TOKEN: token },
    stop: () => new Promise<void>((resolve, reject) => server.close((error) => error ? reject(error) : resolve())),
  };
}

/** The signed-in phone's local Gmail read broker, with synthetic mailbox data. */
export async function startInboxBroker(zone: string) {
  const day = DateTime.startOf(DateTime.makeZonedUnsafe(Date.now(), { timeZone: zone }), "day");
  const date = DateTime.formatIsoDate(day);
  const start = DateTime.toEpochMillis(day) / 1000;
  const end = DateTime.toEpochMillis(DateTime.startOf(DateTime.add(day, { days: 1 }), "day")) / 1000;
  const token = randomBytes(48).toString("base64url");
  const email = "owner@example.test";
  const grantId = "local-gmail-grant";
  const queries: string[] = [];
  const message = (id: string, from: string, subject: string, snippet: string, timestamp: number, labels: string[]) => ({
    id, threadId: `thread-${id}`, from, to: [email], cc: [], subject, snippet, labels, isUnread: labels.includes("UNREAD"),
    receivedAt: new Date(timestamp * 1000).toISOString(), metadata: { historyId: "1" },
  });
  const mail = [
    message("today", "Camilla <camilla@example.test>", "Review tomorrow", "Could you confirm the agenda by tomorrow?", start, ["INBOX", "IMPORTANT"]),
    message("permit", "Robin <robin@example.test>", "Permit", "Submit the form by Monday.", start - 60, ["INBOX", "IMPORTANT"]),
    message("previous", "Morgan <morgan@example.test>", "Yesterday's note", "Older mail", start - 1, ["INBOX"]),
    message("sent", email, "An outgoing email", "Sent by the owner", start, ["SENT"]),
    message("draft", email, "A private draft", "Unsent", start, ["DRAFT"]),
  ];
  const incomingQuery = `-in:sent -in:drafts after:${start} before:${end}`;
  const importantQuery = "in:inbox is:important";
  const importantToday = `${importantQuery} after:${start - 1} before:`;
  const recapQuery = `after:${start - 1} before:${start + 1} -in:drafts`;
  const server = createServer((request, response) => {
    const url = new URL(request.url ?? "/", "http://127.0.0.1");
    const google = "/__owner-gmail/api/v1/eliza/google";
    const json = (status: number, body: unknown) => response.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(body));
    if (request.headers.authorization !== `Bearer ${token}` || request.method !== "GET" || url.searchParams.get("side") !== "owner") {
      json(403, { reason: "not-authorized" });
      return;
    }
    if (url.pathname === `${google}/accounts`) {
      json(200, [{ configured: true, connected: true, reason: "connected", identity: { email }, grantedCapabilities: ["google.basic_identity", "google.gmail.triage"], connectionId: grantId }]);
      return;
    }
    if (url.pathname !== `${google}/gmail/search` || url.searchParams.get("grantId") !== grantId) {
      json(404, { reason: "not-brokered" });
      return;
    }
    const query = url.searchParams.get("query") ?? "";
    queries.push(query);
    const messages = query === recapQuery ? mail : query === incomingQuery
      ? mail.filter((item) => Date.parse(item.receivedAt) >= start * 1000 && Date.parse(item.receivedAt) < end * 1000 && !item.labels.includes("SENT") && !item.labels.includes("DRAFT"))
      : mail.filter((item) => item.labels.includes("IMPORTANT") &&
        (query === importantQuery || (query.startsWith(importantToday) && Date.parse(item.receivedAt) >= start * 1000)));
    json(200, { messages, syncedAt: new Date().toISOString(), nextPageToken: null, mailboxHistoryId: "1", supportsSpamTrash: true });
  });
  await new Promise<void>((resolve, reject) => server.once("error", reject).listen(0, "127.0.0.1", resolve));
  const address = server.address();
  if (address === null || typeof address === "string") throw new Error("Gmail test broker did not listen on a loopback port");
  return {
    date, queries, incomingQuery, importantQuery, importantToday,
    recap: { query: recapQuery, startAt: new Date(start * 1000).toISOString(), endAt: new Date(start * 1000 + 1).toISOString() },
    environment: { ELIZA_MANAGED_GMAIL_READ_BROKER: `http://127.0.0.1:${address.port}/__owner-gmail`, ELIZA_MANAGED_GMAIL_READ_BROKER_TOKEN: token },
    stop: () => new Promise<void>((resolve, reject) => server.close((error) => error ? reject(error) : resolve())),
  };
}

/** One agent process of the pack, as the phone runs it: the launch token it was given, and how it ended. */
export interface Running {
  readonly token: string;
  readonly socket: string;
  readonly exited: Promise<number | null>;
  stop(): Promise<number | null>;
}

interface TestNetwork {
  readonly preload?: string;
  readonly environment?: Readonly<Record<string, string>>;
}

/**
 * Start `agent.mjs serve` exactly as eliza's agent service does: a cleared environment, one launch frame on stdin
 * with a fresh token, the device key as the credential, and the account's task storage key when one is given.
 * The run supplies its local cloud certificate and can route provider requests to a local test service.
 */
export function startPhoneAgent(launch: string, state: string, cloud: Cloud, key: DeviceKey, storageKey?: string, network?: TestNetwork): Running {
  const home = path.join(state, "agent");
  fs.mkdirSync(home, { recursive: true, mode: 0o700 });
  const socket = path.join(state, "agent.sock");
  const token = randomBytes(32).toString("base64url");
  const child: ChildProcess = spawn(process.execPath, [...(network?.preload === undefined ? [] : ["--import", network.preload]), path.join(pack, "bundle/agent.mjs"), "serve", "--launch", launch, "--state", home, "--socket", socket], {
    env: { PATH: process.env.PATH, HOME: home, TMPDIR: home, NODE_EXTRA_CA_CERTS: cloud.caFile, ...network?.environment },
    stdio: ["pipe", "ignore", "ignore"],
  });
  const exited = new Promise<number | null>((done) => child.once("close", (code) => done(code)));
  child.stdin?.end(`${JSON.stringify({ version: 1, token, epoch: Date.now(), credential: { version: 1, value: key.token }, ...(storageKey === undefined ? {} : { storageKey }) })}\n`);
  return { token, socket, exited, stop: () => { child.kill("SIGTERM"); return exited; } };
}

/** One exchange over the agent's socket: one JSON frame each way per connection, a stream as frames until it completes. */
function exchange(socket: string, frame: object, onLine: (line: Record<string, unknown>) => boolean): Promise<void> {
  return new Promise((done, fail) => {
    const connection = net.createConnection(socket);
    let pending = "";
    connection.setEncoding("utf8");
    connection.on("connect", () => connection.write(`${JSON.stringify(frame)}\n`));
    connection.on("data", (text: string) => {
      pending += text;
      for (let end = pending.indexOf("\n"); end >= 0; end = pending.indexOf("\n")) {
        const line = JSON.parse(pending.slice(0, end)) as Record<string, unknown>;
        pending = pending.slice(end + 1);
        if (onLine(line)) { connection.end(); return done(); }
      }
    });
    connection.on("error", fail);
    connection.on("close", () => fail(new Error("the agent closed the socket before it answered")));
  });
}

const payload = (running: Running, method: string, route: string, body: unknown) => ({
  path: route, method, headers: { authorization: `Bearer ${running.token}`, "content-type": "application/json" },
  ...(body === undefined ? {} : { body: JSON.stringify(body) }),
});

/** The status and body text of one buffered call, as the phone's plugin relays it. */
export async function call(running: Running, method: string, route: string, body?: unknown) {
  let answer = { status: 0, body: "" };
  await exchange(running.socket, { id: randomUUID(), method: "http_request", payload: payload(running, method, route, body) }, (line) => {
    const result = line.result as { status: number; body: string } | undefined;
    answer = result === undefined ? { status: 0, body: String(line.error) } : { status: result.status, body: result.body };
    return true;
  });
  return answer;
}

/** The frames of one streamed call, as eliza's client reads them from a bridge. */
async function* streamed(running: Running, route: string, body: unknown): AsyncIterable<RuntimeStreamFrame> {
  const frames: RuntimeStreamFrame[] = [];
  await exchange(running.socket, { id: randomUUID(), method: "http_request_stream", payload: payload(running, "POST", route, body) }, (line) => {
    if (line.stream === "response") frames.push({ kind: "head", status: line.status as number, headers: line.headers as Record<string, string> });
    else if (line.stream === "chunk") frames.push({ kind: "chunk", data: Buffer.from(line.dataBase64 as string, "base64") });
    else frames.push({ kind: line.error === undefined && line.stream === "complete" ? "end" : "error" });
    return line.stream !== "response" && line.stream !== "chunk";
  });
  yield* frames;
}

/** eliza's bridge to the agent over its socket, as the phone's `ElizaAgent` plugin is one: it adds this launch's token to each call. */
export function socketBridge(running: Running): RuntimeJsonBridge {
  const status = async (): Promise<RuntimeStatus> => {
    const health = await call(running, "GET", "/api/health").catch(() => ({ status: 0, body: "" }));
    return { available: true, state: health.status === 200 ? "running" : "starting" };
  };
  return {
    status, start: status, restart: status,
    request: async (input) => {
      const answer = await call(running, input.method, input.path, input.body);
      return { status: answer.status, data: answer.body === "" ? null : JSON.parse(answer.body) as unknown };
    },
    requestStream: (input) => streamed(running, input.path, input.body),
  };
}

/** Until the agent's health says ready, within `within` milliseconds, or why it never will. */
export async function ready(running: Running, within = 120_000) {
  const deadline = Date.now() + within;
  let ended: number | null | undefined;
  void running.exited.then((code) => { ended = code; });
  for (;;) {
    if (ended !== undefined) throw new Error(`the agent exited with ${ended} before it was ready`);
    if ((await call(running, "GET", "/api/health").catch(() => ({ status: 0 }))).status === 200) return;
    if (Date.now() > deadline) throw new Error("the agent was not ready in time");
    await Effect.runPromise(Effect.sleep("100 millis"));
  }
}
