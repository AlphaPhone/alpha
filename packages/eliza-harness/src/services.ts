import { type ChildProcess, execFileSync, spawn } from "node:child_process";
import { createHash, randomBytes, randomInt } from "node:crypto";
import fs from "node:fs";
import http, { type ServerResponse } from "node:http";
import https from "node:https";
import { type AddressInfo, createServer } from "node:net";
import os from "node:os";
import path from "node:path";
import { pipeline } from "node:stream";
import { Effect, Schema } from "effect";
import { PayloadTooLargeError } from "vibestack/emulate";
import {
  type RunningAlphaVoiceGateway,
  startAlphaVoiceGateway,
  tunnelUpgradeToUpstream,
} from "./alpha-voice-gateway.ts";
import { prepared } from "./checkout.ts";
import { DevTrajectoryStore, isDevTrajectoriesEnabled, withDevTrajectoryPolicy } from "./dev-trajectories.ts";
import { builtPack } from "./pack.ts";
import {
  DEFAULT_CARTESIA_VOICE_ID,
  type RunningCartesiaVoiceProvider,
  startCartesiaVoiceProvider,
} from "./providers/cartesia-voice.ts";
import { type GmailSeed, googleGmailFake } from "./providers/google-gmail.ts";
import { googleMapsFake, type MapsSeed } from "./providers/google-maps.ts";
import {
  type RealModel,
  type Reply,
  paymentKey,
  plans,
  readBoundedBytes,
  scriptedModel,
  startProvider,
} from "./providers/provider-routes.ts";

export type { RealModel, Reply };

/** The loopback broker endpoint and 64-character bearer token that forwards owner mail reads under a fresh device lease. */
export interface MailBroker {
  readonly url: string;
  readonly token: string;
}

/** The key a signed-in device holds: what the phone's native code keeps, hands the agent at launch, and adds to each request the page makes of the cloud. */
export interface DeviceKey {
  readonly token: string;
  readonly accountId: string;
  readonly organizationId: string;
  /** The code the cloud mailed this owner, which signed them in. */
  readonly mailed: string;
  /** The device-lease refresh token minted during mobile sign-in, when the cloud issued one. */
  readonly leaseRefresh?: string;
  /** The local mail-read broker bound to this owner's device lease, when available. */
  readonly mailBroker?: MailBroker;
}

/**
 * Real speech for the local cloud's relay, in place of none: the key of Cartesia, which eliza's hosted cloud speaks
 * through, kept in this process and handed only to the cloud command's environment, never to a file or the page.
 */
export interface RealSpeech {
  readonly key: string;
}

/**
 * Deterministic loopback Cartesia voice emulator for offline speech QA and tests: serves HTTP synthesis/transcription
 * and RFC 6455 WebSocket STT/TTS streams without network access or API keys.
 */
export interface EmulatedSpeech {
  readonly emulated: true;
  readonly transcripts?: readonly string[];
}

/** Speech backend wired into a local cloud instance: either live Cartesia credentials or the local loopback emulator. */
export type SpeechConfig = RealSpeech | EmulatedSpeech;

function isEmulatedSpeech(speech: SpeechConfig): speech is EmulatedSpeech {
  return "emulated" in speech && speech.emulated === true;
}

/**
 * The hosted cloud's speech settings (apps/cloud/profile/candidate.example.json) with the voice and model eliza's own
 * Cartesia client speaks in (`CartesiaSpeech.VOICE`), so Talk in the browser is heard and spoken as on the phone.
 */
const speechSettings = {
  provider: "cartesia",
  baseUrl: "https://api.cartesia.ai",
  realtimeUrl: "wss://api.cartesia.ai",
  apiKeyEnv: "CARTESIA_API_KEY",
  tts: { defaultVoiceId: DEFAULT_CARTESIA_VOICE_ID, defaultModelId: "sonic-3.6", voiceIds: [DEFAULT_CARTESIA_VOICE_ID], modelIds: ["sonic-3.6"], microsPerCharacter: 30 },
  stt: { languageCodes: ["en", "en-US"], microsPerSecond: 100 },
} as const;

/**
 * The local eliza cloud: eliza's own cloud command (`elizaos-cloud serve`) over a database of this run, with its
 * staging mailbox, an operator who funds each owner, and, where a real deployment has a model provider and a payment
 * provider, a scripted model or a real one, and a read-only catalog of the two plans.
 */
export interface Cloud {
  /** The https origin the agent calls, and the certificate authority it must trust for it: an agent takes no other kind of origin. */
  readonly api: string;
  readonly caFile: string;
  /** The cloud's own listener, plain HTTP on loopback: what the page's proxy and the journeys call. */
  readonly local: string;
  /** The one model it offers, as its profile and an agent's launch name it: the real model's own id, so the agent asks it as it would on the phone. */
  readonly model: string;
  /** Where the scripted model is told what to say and asked what it heard (`/operator/model`, `/operator/asked`). */
  readonly provider: string;
  /** Private chat endpoint of a keyless loopback model, used only for resident inference. */
  readonly localInference?: string;
  /** Bearer key for the loopback provider, available only to opted-in local probes. */
  readonly trajectoryToken?: () => string;
  /** Origin of the loopback Cartesia voice emulator when `startCloud` was started with emulated speech. */
  readonly speech?: string;
  /** Each owner the cloud was started with, by email: signed in by the mailed code, with a device key, and funded. */
  readonly owners: ReadonlyMap<string, DeviceKey>;
  /** The current mail-lease access of the owner `email`, from the mail broker's own rotation, so a refresh is never spent twice. */
  mailAccess(email: string): Promise<string>;
  stop(): Promise<void>;
}

/** The resident agent, as one Node process: its loopback origin and the bearer token of this launch. */
export interface Agent {
  readonly origin: string;
  readonly token: string;
  stop(): Promise<void>;
}

const node = process.execPath;
const base64url = (bytes: Buffer) => bytes.toString("base64url");
/** Alpha as the cloud's staging registry knows it: the client a device signs in as. */
const client = { clientId: "ai.alphacompute.alphaphone", displayName: "Alpha", androidPackage: "ai.alphacompute.alphaphone", certFingerprints: [Array.from({ length: 32 }, () => "AA").join(":")] };

/** A directory only this user reads, as the agent demands of its state. */
function owned(directory: string) {
  fs.mkdirSync(directory, { recursive: true, mode: 0o700 });
  return directory;
}

const recordedLaunchAccount = Schema.decodeUnknownSync(Schema.fromJsonString(Schema.Struct({
  account: Schema.Struct({ userId: Schema.String, organizationId: Schema.String }),
})));

/** Private state and custody for one developer account. An unscoped store belongs to its recorded owner. */
export function keptAgentState(state: string, account: Pick<DeviceKey, "accountId" | "organizationId">) {
  const scope = createHash("sha256").update(JSON.stringify([account.accountId, account.organizationId])).digest("hex");
  const directory = owned(path.join(state, ".alpha-custody", scope));
  const launchRecord = path.join(state, "launch.json");
  const recorded = fs.existsSync(launchRecord) ? recordedLaunchAccount(fs.readFileSync(launchRecord, "utf8")).account : undefined;
  const original = recorded?.userId === account.accountId && recorded.organizationId === account.organizationId;
  const home = owned(path.join(original ? state : directory, "agent"));
  const target = path.join(directory, "storage.key");
  if (!fs.existsSync(target)) {
    if (fs.existsSync(path.join(home, "wallet", "keys.sealed"))) {
      throw new Error("This development wallet needs its original storage key. Restore its private custody directory or choose a fresh development state directory.");
    }
    const staged = path.join(directory, `${base64url(randomBytes(16))}.key`);
    fs.writeFileSync(staged, randomBytes(32), { mode: 0o600, flag: "wx", flush: true });
    try {
      fs.linkSync(staged, target);
    } catch (cause) {
      if (!(cause instanceof Error && "code" in cause && cause.code === "EEXIST")) throw cause;
    } finally {
      fs.unlinkSync(staged);
    }
  }
  const held = fs.readFileSync(target);
  if (held.length !== 32) throw new Error("The development storage key is damaged. Restore its original private custody directory.");
  return { home, launch: path.join(directory, "launch.json"), storageKey: base64url(held) };
}

/** A fresh state directory, for one run. */
export const scratch = () => fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), "alpha-eliza-")));

const children = new Set<ChildProcess>();
process.once("exit", () => { for (const child of children) child.kill("SIGKILL"); });

const MAX_LOG_CHARS = 65_536;
const STARTUP_DEADLINE_MS = 120_000;

function appendRing(existing: string, chunk: string): string {
  const combined = existing + chunk;
  return combined.length > MAX_LOG_CHARS ? combined.slice(combined.length - MAX_LOG_CHARS) : combined;
}

function waitForClose(child: ChildProcess): Effect.Effect<void> {
  return Effect.callback<void>((resume) => {
    if (child.exitCode !== null || child.signalCode !== null) {
      resume(Effect.void);
      return;
    }
    const onClose = () => resume(Effect.void);
    child.once("close", onClose);
    return Effect.sync(() => { child.off("close", onClose); });
  });
}

function ended(child: ChildProcess): Promise<void> {
  children.delete(child);
  if (child.exitCode !== null || child.signalCode !== null) return Promise.resolve();
  child.kill("SIGTERM");
  return Effect.runPromise(
    Effect.race(
      waitForClose(child),
      Effect.sleep(5_000).pipe(
        Effect.andThen(Effect.sync(() => {
          if (child.exitCode === null && child.signalCode === null) child.kill("SIGKILL");
        })),
        Effect.andThen(Effect.race(waitForClose(child), Effect.sleep(2_000))),
      ),
    ),
  );
}

async function freePort() {
  const server = createServer();
  await new Promise<void>((done) => server.listen(0, "127.0.0.1", done));
  const { port } = server.address() as AddressInfo;
  await new Promise((done) => server.close(done));
  return port;
}

const listening = (server: http.Server) => new Promise<number>((done) => server.listen(0, "127.0.0.1", () => done((server.address() as AddressInfo).port)));

interface Answer { readonly status: number; readonly text: string; readonly location?: string }

/** One exchange over node:http, and not fetch: a journey's page replaces fetch with its own, which keeps to the page's origin. */
function exchange(url: string, init: { method?: string; headers?: Record<string, string>; body?: unknown; within?: number } = {}): Promise<Answer> {
  return new Promise((done, fail) => {
    const body = init.body === undefined ? undefined : JSON.stringify(init.body);
    const request = http.request(url, { method: init.method ?? (body === undefined ? "GET" : "POST"), timeout: init.within, headers: { ...(body === undefined ? {} : { "content-type": "application/json" }), ...init.headers } }, (response) => {
      let text = "";
      const location = typeof response.headers.location === "string" ? response.headers.location : undefined;
      response.setEncoding("utf8").on("data", (part: string) => { text += part; }).on("end", () => done({ status: response.statusCode ?? 0, text, ...(location === undefined ? {} : { location }) }));
    });
    if (init.within !== undefined) request.on("timeout", () => request.destroy(new Error("no answer in time")));
    request.on("error", fail).end(body);
  });
}

export async function said<A>(url: string, init?: Parameters<typeof exchange>[1]): Promise<A> {
  const answer = await exchange(url, init);
  if (answer.status < 200 || answer.status >= 300) throw new Error(`${url} answered ${answer.status} ${answer.text}`);
  return (answer.text === "" ? undefined : JSON.parse(answer.text)) as A;
}

/** An https listener in front of `upstream`, under a certificate made for this run: the agent calls its cloud only over https. */
async function startFront(state: string, upstream: URL) {
  const [config, keyFile, caFile] = ["leaf.cnf", "leaf.key", "leaf.pem"].map((name) => path.join(state, name)) as [string, string, string];
  fs.writeFileSync(config, [
    "[req]", "prompt = no", "distinguished_name = subject", "x509_extensions = ext", "[subject]", "CN = localhost",
    "[ext]", "basicConstraints = critical, CA:TRUE", "keyUsage = critical, digitalSignature, keyCertSign",
    "extendedKeyUsage = serverAuth", "subjectAltName = DNS:localhost, IP:127.0.0.1", "",
  ].join("\n"));
  execFileSync("openssl", ["req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-days", "30", "-config", config, "-keyout", keyFile, "-out", caFile], { stdio: "ignore" });
  const front = https.createServer({ key: fs.readFileSync(keyFile), cert: fs.readFileSync(caFile) }, (incoming, outgoing) => {
    const forwarded = http.request(upstream, { method: incoming.method, path: incoming.url, headers: { ...incoming.headers, host: upstream.host } }, (answer) => {
      outgoing.writeHead(answer.statusCode ?? 502, answer.headers);
      answer.pipe(outgoing);
    });
    forwarded.on("error", () => (outgoing.headersSent ? outgoing.destroy() : outgoing.writeHead(502).end()));
    outgoing.on("close", () => forwarded.destroy());
    incoming.pipe(forwarded);
  });
  front.on("upgrade", (incoming, socket, head) => {
    tunnelUpgradeToUpstream(incoming, socket, head, upstream);
  });
  const api = `https://localhost:${await listening(front)}`;
  return { api, caFile, stop: () => new Promise<void>((done) => { front.close(() => done()); front.closeAllConnections(); }) };
}

/** eliza's cloud command with `args`, from the pinned checkout's build: what it printed, and when it ended. */
function cloudCommand(secrets: string, args: readonly string[], keys: Readonly<Record<string, string>> = {}) {
  const child = spawn(node, ["--no-warnings", `--env-file=${secrets}`, "dist/src/main.js", ...args], { cwd: prepared().cloud, env: { PATH: process.env.PATH, TZ: "UTC", ...keys }, stdio: ["ignore", "pipe", "pipe"] });
  children.add(child);
  let output = "";
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding("utf8").on("data", (text: string) => { output = appendRing(output, text); });
  const exited = new Promise<number | null>((done) => child.once("close", (code) => { children.delete(child); done(code); }));
  return { child, exited, output: () => output };
}

/** Wait for a spawned child service to answer 200 at `url`, or fail promptly if it exits or is killed by a signal. */
export async function awaitChildService(
  child: ChildProcess,
  url: string,
  label: string,
  output: () => string,
  agentEpoch?: number,
): Promise<void> {
  child.once("close", () => children.delete(child));
  const health = agentEpoch === undefined ? undefined : Schema.decodeUnknownOption(Schema.fromJsonString(Schema.Struct({
    ready: Schema.Literal(true), runtime: Schema.Literal("ok"), agentState: Schema.Literal("running"), epoch: Schema.Literal(agentEpoch),
  })));
  const deadline = Date.now() + STARTUP_DEADLINE_MS;
  while (Date.now() < deadline) {
    const answer = await exchange(url, { within: 2_000 }).catch(() => undefined);
    if (child.exitCode !== null || child.signalCode !== null) {
      throw new Error(`${label} stopped with ${child.signalCode ?? child.exitCode}: ${output()}`);
    }
    if (answer?.status === 200) {
      if (health && health(answer.text)._tag === "None") throw new Error("GET /api/health returned HTTP 200 without the expected agent launch");
      return;
    }
    await Effect.runPromise(Effect.sleep(100));
  }
  throw new Error(`${url} did not answer 200 within ${STARTUP_DEADLINE_MS}ms`);
}

async function served(secrets: string, args: readonly string[], origin: string, keys: Readonly<Record<string, string>> = {}) {
  const running = cloudCommand(secrets, ["serve", ...args], keys);
  try {
    await awaitChildService(running.child, `${origin}/api/public/service`, "the cloud", running.output);
    return running.child;
  } catch (cause) {
    await ended(running.child);
    throw cause;
  }
}

const challenged = () => {
  const verifier = base64url(randomBytes(32));
  return { verifier, challenge: base64url(createHash("sha256").update(verifier, "ascii").digest()) };
};

/**
 * Sign `email` in by the code the cloud mails, and pair a device, as the phone's native code does: the code from the
 * staging mailbox, then a device grant redeemed and acknowledged. The whole of sign-in, with no one to type the code.
 */
async function signIn(local: string, email: string, signInReturn: string): Promise<DeviceKey> {
  const call = <A>(route: string, body?: unknown, credential?: string) => said<A>(`${local}${route}`, { body, headers: credential === undefined ? {} : { authorization: `Bearer ${credential}` } });
  const first = challenged();
  await call("/api/v1/auth/email/code/send", { email, clientId: client.clientId, codeChallenge: first.challenge, codeChallengeMethod: "S256" });
  const mailed = /\b(\d{6})\b/.exec((await call<{ text: string }>(`/api/test/inbox/${encodeURIComponent(email)}`)).text)?.[1] ?? "";
  const signed = await call<{ accessToken: string; organizationId: string; user: { id: string } }>("/api/v1/auth/email/code/verify", { email, code: mailed, clientId: client.clientId, codeVerifier: first.verifier });
  const binding = { clientId: client.clientId, environment: "staging", redirectUri: signInReturn };
  const second = challenged();
  const state = base64url(randomBytes(32));
  const connected = await call<{ code: string }>("/api/v1/app-auth/connect", { ...binding, flow: "mobile_pkce", state, codeChallenge: second.challenge, codeChallengeMethod: "S256" }, signed.accessToken);
  const redeemed = { ...binding, code: connected.code, state, codeVerifier: second.verifier };
  const minted = await call<{ credentialId: string; secret: string; lease?: { refresh: string; refreshExpiresIn: number } }>("/api/v1/app-auth/mobile/token", { ...redeemed, grantType: "authorization_code" });
  await call("/api/v1/app-auth/mobile/ack", { ...redeemed, credentialId: minted.credentialId, secret: minted.secret });
  return {
    token: minted.secret, accountId: signed.user.id, organizationId: signed.organizationId, mailed,
    ...(minted.lease === undefined ? {} : { leaseRefresh: minted.lease.refresh }),
  };
}

/**
 * Complete the managed Google browser OAuth handshake against the local cloud and fake Google provider for `email`, as the
 * phone does: on a mail lease's access token, which the cloud asks of mail routes in place of the device key. Returns
 * the key with the lease's rotated refresh.
 */
async function connectGoogle(local: string, key: DeviceKey, email: string): Promise<DeviceKey> {
  if (key.leaseRefresh === undefined) throw new Error(`the cloud offered ${email} no mail lease, which connecting Google needs`);
  const lease = await said<{ access: string; refresh: string }>(`${local}/api/v1/app-auth/mobile/lease`, { method: "POST", headers: { authorization: `Bearer ${key.leaseRefresh}` } });
  const initiated = await said<{ authUrl: string }>(`${local}/api/v1/eliza/google/connect/initiate`, {
    body: { capabilities: ["google.gmail.triage", "google.gmail.send", "google.gmail.manage", "google.gmail.drafts"] },
    headers: { authorization: `Bearer ${lease.access}` },
  });
  const consent = await exchange(initiated.authUrl, { headers: { "x-qa-google-email": email } });
  if (consent.status !== 302 || consent.location === undefined) throw new Error(`fake Google consent for ${email} answered ${consent.status} ${consent.text}`);
  const callback = new URL(consent.location);
  const finished = await exchange(`${local}${callback.pathname}${callback.search}`);
  if (finished.status < 200 || finished.status >= 300) throw new Error(`Google OAuth callback for ${email} answered ${finished.status} ${finished.text}`);
  return { ...key, leaseRefresh: lease.refresh };
}

interface LeaseState {
  refresh: string;
  access?: string;
  expiresAt: number;
  rotating?: Promise<string>;
}

/**
 * Loopback broker mirroring Android's `GoogleBroker` (`/__owner-gmail`) plus a `/cloud` mail-lease proxy for the page:
 * rotates each owner's device lease serially on demand so mail routes never present a device key or an expired lease.
 */
async function startMailBroker(local: string, owners: Map<string, DeviceKey>) {
  const byToken = new Map<string, LeaseState>();
  const tokensByEmail = new Map<string, string>();
  for (const [email, key] of owners) {
    if (key.leaseRefresh === undefined) continue;
    const brokerToken = base64url(randomBytes(48));
    byToken.set(brokerToken, { refresh: key.leaseRefresh, expiresAt: 0 });
    tokensByEmail.set(email, brokerToken);
  }
  if (byToken.size === 0) return { access: (email: string) => Promise.reject(new Error(`no mail lease for ${email}`)), stop: () => Promise.resolve() };
  const upstream = new URL(local);
  const freshLease = (state: LeaseState): Promise<string> => {
    if (state.access !== undefined && Date.now() < state.expiresAt - 120_000) return Promise.resolve(state.access);
    if (state.rotating !== undefined) return state.rotating;
    state.rotating = said<{ access: string; accessExpiresIn: number; refresh: string }>(`${local}/api/v1/app-auth/mobile/lease`, {
      method: "POST",
      headers: { authorization: `Bearer ${state.refresh}` },
    }).then((rotated) => {
      state.refresh = rotated.refresh;
      state.access = rotated.access;
      state.expiresAt = Date.now() + rotated.accessExpiresIn * 1000;
      return rotated.access;
    }).finally(() => {
      state.rotating = undefined;
    });
    return state.rotating;
  };
  const replyJson = (outgoing: ServerResponse, status: number, data: unknown) =>
    void outgoing.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(data));
  const server = http.createServer((incoming, outgoing) => void (async () => {
    const auth = incoming.headers.authorization ?? "";
    const matched = /^Bearer (\S+)$/.exec(auth);
    const state = matched === null ? undefined : byToken.get(matched[1] ?? "");
    if (state === undefined) return replyJson(outgoing, 401, { reason: "not-authorized" });
    const url = new URL(incoming.url ?? "/", "http://broker");
    const method = incoming.method ?? "GET";
    let targetPath: string | undefined;
    if (method === "GET" && url.pathname.startsWith("/__owner-gmail/api/v1/eliza/google/")) {
      targetPath = `${url.pathname.slice("/__owner-gmail".length)}${url.search}`;
    } else if (url.pathname.startsWith("/cloud/api/")) {
      targetPath = `${url.pathname.slice("/cloud".length)}${url.search}`;
    } else {
      return replyJson(outgoing, 403, { reason: "not-brokered" });
    }
    const lease = await freshLease(state);
    const rawBody = await readBoundedBytes(incoming);
    const body = rawBody.byteLength === 0 ? undefined : rawBody;
    const headers: Record<string, string> = {
      authorization: `Bearer ${lease}`,
      accept: typeof incoming.headers.accept === "string" ? incoming.headers.accept : "application/json",
      ...(typeof incoming.headers["content-type"] === "string" ? { "content-type": incoming.headers["content-type"] } : {}),
      ...(body === undefined ? {} : { "content-length": String(body.byteLength) }),
    };
    const forwarded = http.request(upstream, { method, path: targetPath, headers }, (answer) => {
      const contentType = answer.headers["content-type"];
      outgoing.writeHead(answer.statusCode ?? 502, { ...(contentType === undefined ? {} : { "content-type": contentType }) });
      pipeline(answer, outgoing, () => undefined);
    });
    forwarded.on("error", () => {
      if (outgoing.destroyed) return;
      if (outgoing.headersSent) return void outgoing.destroy();
      replyJson(outgoing, 502, { reason: "cloud-unreachable" });
    });
    outgoing.on("close", () => forwarded.destroy());
    forwarded.end(body);
  })().catch((cause: unknown) => {
    if (outgoing.destroyed || outgoing.headersSent) return;
    if (cause instanceof PayloadTooLargeError) {
      replyJson(outgoing, 413, { reason: "payload-too-large" });
      return;
    }
    replyJson(outgoing, 502, { reason: "cloud-unreachable" });
  }));
  const origin = `http://127.0.0.1:${await listening(server)}`;
  for (const [email, brokerToken] of tokensByEmail) {
    const held = owners.get(email);
    if (held !== undefined) owners.set(email, { ...held, mailBroker: { url: `${origin}/__owner-gmail`, token: brokerToken } });
  }
  const access = (email: string) => {
    const state = byToken.get(tokensByEmail.get(email) ?? "");
    return state === undefined ? Promise.reject(new Error(`no mail lease for ${email}`)) : freshLease(state);
  };
  return { access, stop: () => new Promise<void>((done) => { server.close(() => done()); server.closeAllConnections(); }) };
}

/**
 * Start eliza's cloud over `state` with each of `emails` signed in, paired and given `credits`, except those of
 * `freeEmails`, left on the free plan with no credits and given the operator's complimentary compute, so their agent
 * still talks as the owner's phone does while each paid service draws on what their plan funds. Maps is funded as the
 * rendered Alpha Cloud profile funds it (spec/cloud/rollout.md, "The rendered Alpha Cloud profile includes Maps with
 * every valid plan"). The operator's command needs the database to itself, so every owner of a run is made before
 * the cloud serves that run: the cloud serves once to sign them in, stops, is funded, and serves again at the same address.
 */
export async function startCloud(
  state: string,
  emails: readonly string[],
  credits: number,
  real?: RealModel,
  speech?: SpeechConfig,
  maps?: MapsSeed,
  gmail?: GmailSeed,
  gmailEmails?: readonly string[],
  freeEmails: readonly string[] = [],
): Promise<Cloud> {
  const home = owned(path.join(state, "cloud"));
  const fixture = (name: string) => fs.readFileSync(path.join(prepared().cloud, "test/fixtures", name), "utf8");
  const file = (name: string, text: string) => { fs.writeFileSync(path.join(home, name), text, { mode: 0o600 }); return path.join(home, name); };
  const model = real?.model ?? scriptedModel;
  const providerKey = base64url(randomBytes(24));
  const mapsKey = base64url(randomBytes(24));
  const googleSecret = base64url(randomBytes(24));
  const trajectories = isDevTrajectoriesEnabled(process.env)
    ? new DevTrajectoryStore({ persistPath: path.join(home, "trajectories.jsonl") })
    : undefined;
  const provider = await startProvider(
    providerKey,
    real,
    maps === undefined ? undefined : googleMapsFake(maps, mapsKey),
    gmail === undefined ? undefined : googleGmailFake(gmail, googleSecret),
    undefined,
    trajectories,
  );
  let voiceEmulator: RunningCartesiaVoiceProvider | undefined;
  try {
    if (speech !== undefined && isEmulatedSpeech(speech)) {
      voiceEmulator = await startCartesiaVoiceProvider({ defaultTranscripts: speech.transcripts });
    }
  } catch (cause) {
    await provider.stop();
    throw cause;
  }
  const activeSpeechProfile = speech === undefined
    ? undefined
    : voiceEmulator !== undefined
      ? { ...speechSettings, baseUrl: voiceEmulator.origin, realtimeUrl: voiceEmulator.wsOrigin }
      : speechSettings;
  const profile = JSON.parse(fixture("profile.json")) as { environments: { staging: { web: string } & Record<string, unknown> } };
  const { web } = profile.environments.staging;
  profile.environments.staging = {
    ...profile.environments.staging,
    capabilities: [
      "inference", "billing",
      ...(activeSpeechProfile === undefined ? [] : ["speech"]),
      ...(maps === undefined ? [] : ["maps"]),
      ...(gmail === undefined ? [] : ["managedGoogle"]),
    ],
    ...(maps === undefined ? {} : { maps: { provider: "google", baseUrl: `${provider.origin}/maps/{host}.googleapis.com`, apiKeyEnv: "MAPS_API_KEY", coverage: "global", datasetRevision: "qa", funding: "included" } }),
    ...(gmail === undefined ? {} : {
      google: {
        clientId: "qa-google-client",
        serverClientId: "qa-google-server-client",
        clientSecretEnv: "GOOGLE_CLIENT_SECRET",
        nativeSignIn: true,
        accountsUrl: `${provider.origin}/google/accounts`,
        tokenUrl: `${provider.origin}/google/token`,
        revokeUrl: `${provider.origin}/google/revoke`,
        jwksUrl: `${provider.origin}/google/jwks`,
        apiUrl: `${provider.origin}/google`,
        issuers: ["https://accounts.google.com"],
      },
    }),
    ...(activeSpeechProfile === undefined ? {} : { speech: activeSpeechProfile }),
    billing: {
      apiUrl: `${provider.origin}/stripe`, secretKeyEnv: "STRIPE_SECRET_KEY", webhookSecretEnv: "STRIPE_WEBHOOK_SECRET", publishableKey: "pk_test_local",
      plans: Object.fromEntries(Object.entries(plans).map(([plan, { priceId, productId }]) => [plan, { priceId, productId }])),
    },
    inference: { providers: [{ id: "scripted", baseUrl: `${provider.origin}/v1`, apiKeyEnv: "CLOUD_UPSTREAM_KEY" }], models: [{ id: model, provider: "scripted", upstreamModel: model, vision: real === undefined, defaultMaxTokens: real?.defaultMaxTokens ?? 1024 }] },
  };
  const signInReturn = `${web}/alphaphone/auth/callback`;
  const seed = { clients: [{ ...client, signInReturn, billingReturn: `${web}/alphaphone/billing/return` }], prices: [{ modelId: model, inputPer1K: 150, outputPer1K: 600 }] };
  const secrets = file("secrets.env", `${fixture("secrets.env")}\nCLOUD_UPSTREAM_KEY=${providerKey}\nSTRIPE_SECRET_KEY=${paymentKey}\nSTRIPE_WEBHOOK_SECRET=whsec_local\nMAPS_API_KEY=${mapsKey}\nGOOGLE_CLIENT_SECRET=${googleSecret}\n`);
  const deployment = ["--profile", file("profile.json", JSON.stringify(profile)), "--environment", "staging", "--store", `pglite:${path.join(home, "cloud.pglite")}`];
  const port = await freePort();
  const local = `http://127.0.0.1:${port}`;
  const at = [...deployment, "--port", String(port), "--host", "127.0.0.1"];
  const owners = new Map<string, DeviceKey>();
  let running: ChildProcess | undefined;
  let broker: Awaited<ReturnType<typeof startMailBroker>> | undefined;
  let voiceGateway: RunningAlphaVoiceGateway | undefined;
  const keys: Readonly<Record<string, string>> = speech === undefined
    ? {}
    : voiceEmulator !== undefined
      ? { [speechSettings.apiKeyEnv]: voiceEmulator.apiKey }
      : { [speechSettings.apiKeyEnv]: (speech as RealSpeech).key };
  try {
    const first = await served(secrets, [...at, "--seed", file("seed.json", JSON.stringify(seed))], local, keys);
    try {
      for (const email of emails) {
        const signed = await signIn(local, email, signInReturn);
        owners.set(email, gmail !== undefined && (gmailEmails === undefined || gmailEmails.includes(email)) ? await connectGoogle(local, signed, email) : signed);
      }
    } finally {
      await ended(first);
    }
    for (const [email, key] of owners) {
      const free = freeEmails.includes(email);
      const funded = cloudCommand(secrets, free
        ? ["grants", "complimentary-compute", "--user", key.accountId, ...deployment]
        : ["credits", "add", "--organization", key.organizationId, "--amount", String(credits), "--request", `grant-${email}`, ...deployment], keys);
      if (await funded.exited !== 0) throw new Error(`the operator could not ${free ? "grant compute to" : "fund"} ${email}: ${funded.output()}`);
    }
    running = await served(secrets, at, local, keys);
    const active = running;
    broker = await startMailBroker(local, owners);
    const activeBroker = broker;
    const speechGateway = activeSpeechProfile === undefined
      ? undefined
      : {
          baseUrl: activeSpeechProfile.baseUrl,
          realtimeUrl: activeSpeechProfile.realtimeUrl,
          apiKey: keys[speechSettings.apiKeyEnv] ?? "",
          defaultVoiceId: activeSpeechProfile.tts.defaultVoiceId,
          voiceIds: activeSpeechProfile.tts.voiceIds,
          ttsModelId: activeSpeechProfile.tts.defaultModelId,
          sttLanguage: activeSpeechProfile.stt.languageCodes[0] ?? "en",
        };
    voiceGateway = await startAlphaVoiceGateway({
      upstream: new URL(local),
      inferenceBaseUrl: `${provider.origin}/v1`,
      inferenceApiKey: providerKey,
      model,
      ...(speechGateway === undefined ? {} : { speech: speechGateway }),
      owners,
    });
    const activeGateway = voiceGateway;
    const front = await startFront(home, new URL(activeGateway.origin));
    const activeVoice = voiceEmulator;
    return {
      api: front.api,
      caFile: front.caFile,
      local: activeGateway.origin,
      model,
      provider: provider.origin,
      ...(provider.localInference && { localInference: provider.localInference }),
      ...(trajectories === undefined ? {} : { trajectoryToken: () => providerKey }),
      ...(activeVoice === undefined ? {} : { speech: activeVoice.origin }),
      owners,
      mailAccess: activeBroker.access,
      stop: async () => {
        await front.stop();
        await activeGateway.stop();
        await activeBroker.stop();
        await ended(active);
        if (activeVoice !== undefined) await activeVoice.stop();
        await provider.stop();
      },
    };
  } catch (cause) {
    if (voiceGateway !== undefined) await voiceGateway.stop();
    if (broker !== undefined) await broker.stop();
    if (running !== undefined) await ended(running);
    if (voiceEmulator !== undefined) await voiceEmulator.stop();
    await provider.stop();
    throw cause;
  }
}

/** The character of the agent of `email`: its system prompt names its owner, which is also how the local cloud's model tells one journey's agent from another's. */
export const characterOf = (email: string) => ({ name: "Alpha", system: `You are Alpha, the phone agent of ${email}.` });

export const DECISION_CHILD_ENV_KEYS = [
  "ALPHA_DECISION_PROVIDER",
  "ALPHA_DECISION_MODEL",
  "CLOUDFLARE_CLEF_MODEL",
  "DECISION_MODEL_TIMEOUT_MS",
  "ALPHA_DECISION_TIMEOUT_MS",
  "CLOUDFLARE_ACCOUNT_ID",
  "CLOUDFLARE_API_TOKEN",
  "CLOUDFLARE_AUTH_TOKEN",
  "CLOUDFLARE_AI_GATEWAY_URL",
  "CLOUDFLARE_API_BASE_URL",
  "CLOUDFLARE_AI_BASE_URL",
  "TYPESAFE_API_KEY",
  "JEV_API_KEY",
  "TYPESAFE_API_BASE_URL",
  "TYPESAFE_BASE_URL",
  "TYPESAFE_JEV_MODEL",
  "TYPESAFE_ALLOW_BETA_IMAGES",
] as const;

export interface DevAgentOptions {
  readonly contactsFixture?: { readonly url: string; readonly token: string };
  /** Only opt in when the active agent pack explicitly bundles `@elizaos/plugin-trajectory-logger`. Defaults to false so `ALPHA_DEV_TRAJECTORIES=1` never breaks agent boot. */
  readonly includeTrajectoryPlugin?: boolean;
  readonly decisionProvider?: string;
  readonly decisionEnv?: Readonly<Record<string, string | undefined>>;
}

export function collectDecisionChildEnv(
  sourceEnv: Readonly<Record<string, string | undefined>> = process.env,
  devOptions?: DevAgentOptions,
): Record<string, string> {
  const collected: Record<string, string> = {};
  for (const key of DECISION_CHILD_ENV_KEYS) {
    const raw = devOptions?.decisionEnv?.[key] ?? sourceEnv[key];
    if (typeof raw === "string" && raw.trim().length > 0) {
      collected[key] = raw;
    }
  }
  if (devOptions?.decisionProvider !== undefined && devOptions.decisionProvider.trim().length > 0) {
    collected.ALPHA_DECISION_PROVIDER = devOptions.decisionProvider;
  }
  const provider = collected.ALPHA_DECISION_PROVIDER?.trim().toLowerCase();
  const clef = provider
    ? ["clef", "clef-2", "clef-flash", "clef-omni", "cloudflare"].includes(provider)
    : Boolean(collected.ALPHA_DECISION_MODEL ?? collected.CLOUDFLARE_CLEF_MODEL);
  const jev = provider ? ["jev", "typesafe", "typesafe-ai"].includes(provider) : !clef && Boolean(collected.TYPESAFE_JEV_MODEL);
  for (const key of Object.keys(collected)) {
    if ((!clef && key.startsWith("CLOUDFLARE_")) || (!jev && (key.startsWith("TYPESAFE_") || key === "JEV_API_KEY"))) {
      delete collected[key];
    }
  }
  if (collected.CLOUDFLARE_API_TOKEN) delete collected.CLOUDFLARE_AUTH_TOKEN;
  if (collected.TYPESAFE_API_KEY) delete collected.JEV_API_KEY;
  return collected;
}

/**
 * Start the agent pack the phone ships (`pnpm --filter @repo/agent build`) as the owner's, over `state`, with `key` as
 * its cloud credential: its bundle, the plugins and modules its policy loads, the actions it allows, the workflow
 * worker it pins, the phone's privacy settings and host context revision, so an enrolled device is offered and shown its proposals as on
 * the phone, and the views the phone declares, so the agent can show its apps; `persist` keeps its conversations in `state`.
 * `network` is a module Node imports first, which routes a provider's hosts to its local fake (`slackNetwork`).
 */
export async function startAgent(state: string, cloud: Cloud, key: DeviceKey, character: { name: string; system: string },
  persist: boolean, browserNotesSpeech?: string, timeZone?: string, network?: string, devOptions?: DevAgentOptions,
): Promise<Agent> {
  const pack = await builtPack();
  const { home, launch, storageKey } = persist ? keptAgentState(state, key) : {
    home: owned(path.join(state, "agent")), launch: path.join(state, "launch.json"), storageKey: base64url(randomBytes(32)),
  };
  const effectivePolicy = withDevTrajectoryPolicy(
    pack.policy as Record<string, unknown>,
    process.env.NODE_ENV !== "production" && devOptions?.includeTrajectoryPlugin === true,
  );
  const decisionChildEnv = collectDecisionChildEnv(process.env, devOptions);
  const envAdditions: Record<string, string> = {
    ALPHA_AI_MODE: cloud.localInference ? "local" : "cloud",
    ...(devOptions?.contactsFixture === undefined ? {} : {
      ALPHA_CONTACTS_BRIDGE_URL: devOptions.contactsFixture.url,
      ALPHA_CONTACTS_BRIDGE_TOKEN: devOptions.contactsFixture.token,
    }),
    ...(cloud.localInference && { ALPHA_LOCAL_LLM_URL: cloud.localInference }),
    ...(browserNotesSpeech === undefined ? {} : { ALPHA_BROWSER_NOTES_SPEECH_SOCKET: browserNotesSpeech }),
    ...(devOptions?.decisionProvider === undefined ? {} : { ALPHA_DECISION_PROVIDER: devOptions.decisionProvider }),
  };
  fs.writeFileSync(launch, JSON.stringify({
    schema: 1,
    character,
    policy: effectivePolicy,
    workflowWorker: pack.workflowWorker,
    privacy: pack.privacy,
    model: { backend: "cloud", cloudBaseUrl: cloud.api, smallModel: cloud.model, largeModel: cloud.model, imageModel: cloud.model },
    account: { userId: key.accountId, organizationId: key.organizationId },
    embeddings: "none", persistMemory: persist, callerRole: "owner",
    environment: envAdditions,
    ...(timeZone === undefined ? {} : { timeZone }),
    ...(pack.hostContextRevision === undefined ? {} : { hostContextRevision: pack.hostContextRevision }),
    ...(pack.views === undefined ? {} : { views: pack.views }),
  }), { mode: 0o600 });
  const token = base64url(randomBytes(32));
  const port = await freePort();
  const child = spawn(node, [...(network === undefined ? [] : ["--import", network]), pack.bundle, "serve", "--launch", launch, "--state", home, "--http", `127.0.0.1:${port}`], {
    env: {
      PATH: process.env.PATH,
      HOME: home,
      TMPDIR: home,
      TZ: timeZone ?? "UTC",
      NODE_EXTRA_CA_CERTS: cloud.caFile,
      ...decisionChildEnv,
      ...(key.mailBroker === undefined ? {} : {
        ELIZA_MANAGED_GMAIL_READ_BROKER: key.mailBroker.url,
        ELIZA_MANAGED_GMAIL_READ_BROKER_TOKEN: key.mailBroker.token,
      }),
    },
    stdio: ["pipe", "ignore", "pipe"],
  });
  children.add(child);
  let errors = "";
  child.stderr.setEncoding("utf8").on("data", (text: string) => { errors = appendRing(errors, text); });
  const epoch = randomInt(1, 2 ** 48);
  child.stdin.end(`${JSON.stringify({ version: 1, token, epoch, credential: { version: 1, value: key.token }, storageKey })}\n`);
  const origin = `http://127.0.0.1:${port}`;
  try {
    await awaitChildService(child, `${origin}/api/health`, "the agent", () => errors, epoch);
  } catch (cause) {
    await ended(child);
    throw cause;
  }
  return { origin, token, stop: () => ended(child) };
}

/** The owner the dev server signs in, and what the operator grants: enough for a day of talking to the local cloud's model. */
const owner = { email: "owner@alpha.test", credits: 50_000_000 };

/**
 * The cloud and the agent a dev server runs against: one signed-in, funded owner, whose model is the scripted one or
 * `real`, and whose agent is the pack's with the phone's own character, so a real model is given the phone's system
 * prompt. Their state is a directory of this run, gone with it, so nothing piles up between runs; `keep` names a
 * directory to keep both in instead, so a restart over it signs the same owner in again and reopens the agent's store.
 * The agent runs in the owner's time zone, the dev server's own, as the phone's does (its launch and its process
 * clock), so "6 PM" is the owner's 6 PM; the journeys' agents keep UTC.
 */
export async function startEliza(
  keep?: string,
  real?: RealModel,
  speech?: SpeechConfig,
  devOptions?: DevAgentOptions,
) {
  const { character } = await builtPack();
  const state = keep === undefined ? scratch() : owned(path.join(keep, "harness"));
  let cloud: Cloud | undefined;
  try {
    cloud = await startCloud(state, [owner.email], owner.credits, real, speech);
    const key = cloud.owners.get(owner.email);
    if (key === undefined) throw new Error(`missing device key for ${owner.email}`);
    const socket = process.env.ALPHA_LOCAL_SPEECH_SOCKET;
    const browserNotesSpeech = socket === undefined || !path.isAbsolute(socket) ? undefined : socket;
    const agent = await startAgent(keep ?? state, cloud, key, character, keep !== undefined, browserNotesSpeech, Intl.DateTimeFormat().resolvedOptions().timeZone, undefined, devOptions);
    const activeCloud = cloud;
    const trajectoriesEnabled = activeCloud.trajectoryToken !== undefined;
    return {
      cloud: activeCloud,
      agent,
      key,
      ...(trajectoriesEnabled ? { trajectories: `${activeCloud.provider}/api/trajectories` } : {}),
      stop: async () => { await agent.stop(); await activeCloud.stop(); if (keep === undefined) fs.rmSync(state, { recursive: true, force: true }); },
    };
  } catch (cause) {
    await cloud?.stop();
    if (keep === undefined) fs.rmSync(state, { recursive: true, force: true });
    throw cause;
  }
}
