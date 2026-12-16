import type { AgentEvents, AgentRequest, AgentStatus, AgentStreamRequest, ElizaAgentPlugin, ElizaCloudPlugin, NativeCloudRequest, ElizaSecureStorePlugin, ElizaSecureStoreResult } from "@elizaos/os-bridges";
import { deviceRoutes } from "@elizaos/cloud";
import type { PlatformScene } from "./platform.ts";
import type { RecoveryScene } from "./settings.ts";
import type { Answering } from "./routes.ts";
import type { InjectedPort, PortMessage } from "../../src/platform/portReply.ts";

/**
 * A plugin as its Java or Kotlin answers the page: each method of eliza's definition `P`. The phone is faked once, at
 * the boundary Capacitor's own runtime calls on a native platform (`plugIn`), with eliza's plugins behind it by their
 * names, arguments, answers, rejections and events (`.eliza/packages/os/android`, typed by
 * `.eliza/packages/os-bridges/src/bridges/definitions`): Alpha's phone layers, eliza's clients and Capacitor run on it unchanged.
 */
export type Native<P> = { [Method in Exclude<keyof P, "addListener">]: P[Method] };

/** Send the page's listeners an event of a plugin, as `notifyListeners` does. */
export type Emit<Events> = <Name extends keyof Events & string>(event: Name, data: Events[Name]) => void;

/** One plugin of the fake phone: its methods, given the way to emit its events and optional unplug teardown hook. */
export type Faked = (emit: (event: string, data: unknown) => void, onUnplug?: (cleanup: () => void) => void) => object;

/** The fake of a plugin whose definition is `P` and whose events are `Events`: it does not compile once eliza changes either. */
export const plugin = <P, Events = Record<never, never>>(make: (emit: Emit<Events>, onUnplug?: (cleanup: () => void) => void) => Native<P>): Faked => (emit, onUnplug) => make(emit, onUnplug);

/** eliza's wallet-key calls as a phone without native wallet keys answers them: unavailable, so no fake ever holds key material. */
export const unavailableWalletKeys: Pick<ElizaAgentPlugin, "revealWalletPrivateKey" | "importWalletPrivateKey"> = {
  revealWalletPrivateKey: () => Promise.resolve({ kind: "unavailable" }),
  importWalletPrivateKey: () => Promise.resolve({ kind: "unavailable" }),
};

/** The phone's review of a recap's Phone Messages as a phone without one answers it: unavailable, and nothing is granted. */
export const unavailableMessagesReview: Pick<ElizaAgentPlugin, "reviewScheduledMessages"> = {
  reviewScheduledMessages: () => Promise.resolve({ kind: "unavailable" }),
};

/** What a plugin rejects a call with: Android's `call.reject(message, code)`. */
export function rejection(message: string, code = message) {
  return Object.assign(new Error(message), { code });
}

/** A plugin call's answer, worked out at once as Capacitor's bridge does: what `work` throws, the call rejects with. */
export const answered = <T>(work: () => T) => new Promise<T>((resolve) => resolve(work()));

const base64 = (bytes: Uint8Array) => btoa(Array.from(bytes, (one) => String.fromCharCode(one)).join(""));

/** A six-second tone, packed as the phone's voicemail audio reply. */
export function voicemailTone(options: Readonly<Record<string, unknown>>) {
  const rate = 8_000;
  const length = rate * 6;
  const bytes = new Uint8Array(44 + length);
  const view = new DataView(bytes.buffer);
  const word = (at: number, text: string) => {
    for (let index = 0; index < text.length; index += 1) bytes[at + index] = text.charCodeAt(index);
  };
  word(0, "RIFF");
  view.setUint32(4, 36 + length, true);
  word(8, "WAVEfmt ");
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true);
  view.setUint16(22, 1, true);
  view.setUint32(24, rate, true);
  view.setUint32(28, rate, true);
  view.setUint16(32, 1, true);
  view.setUint16(34, 8, true);
  word(36, "data");
  view.setUint32(40, length, true);
  for (let at = 0; at < length; at += 1) bytes[44 + at] = 128 + Math.round(40 * Math.sin((2 * Math.PI * 440 * at) / rate));
  let binary = "";
  for (const one of bytes) binary += String.fromCharCode(one);
  return Promise.resolve({ id: options.id, mimeType: "audio/wav", size: bytes.length, data: btoa(binary) });
}

/**
 * `AgentPlugin.java`, the `ElizaAgent` plugin: `request` answers `{ status, data }`, where data is the JSON of the
 * agent's body, null for none, or its text; `requestStream` answers `{ id }`, then emits a head and each chunk as
 * `streamData` and one `streamEnd`; `abort` ends either. It relays a path under `/api/`, a JSON object and the headers
 * its channel admits; `subscribeEvents` answers `{ id }`, then emits each event the agent publishes on the topic as
 * `agentEvent`, until `unsubscribeEvents`. `start` and `stop` answer the status the host had before it took them, and
 * report the change on `status` after, as `AgentService` only starts its service or queues the stop; a start reports
 * starting, then running, under a newer epoch.
 */
export function elizaAgent(agent: Answering, platform: Pick<PlatformScene, "abortFails" | "agentCredentialMissing" | "unlisted" | "messagesReview">, recovery?: RecoveryScene): Faked {
  return plugin<ElizaAgentPlugin, AgentEvents>((emit, onUnplug) => {
    const calls = new Map<string, AbortController>();
    let state: "running" | "starting" | "stopped" | "failed" = recovery === undefined ? "running" : "failed";
    let epoch = 1;
    const requestBodyLimit = 1_048_576;
    onUnplug?.(() => {
      for (const call of calls.values()) call.abort();
      calls.clear();
    });
    const status = (): AgentStatus => platform.agentCredentialMissing
      ? { available: true, epoch, requestBodyLimit, state: "failed", failure: "credential" }
      : state === "failed"
      ? { available: true, epoch, requestBodyLimit, state, failure: "storage" }
      : { available: true, epoch, requestBodyLimit, state };
    const set = (next: "running" | "stopped", bumpEpoch = false): Promise<AgentStatus> => {
      state = next;
      if (bumpEpoch) epoch += 1;
      const now = status();
      emit("status", now);
      return Promise.resolve(now);
    };
    function asked({ method, path, body, headers }: AgentRequest, id: string) {
      if (status().state !== "running") throw rejection("NotReady");
      if (typeof method !== "string" || typeof path !== "string" || !path.startsWith("/api/") || platform.unlisted.has(path.split("?")[0] ?? "")) throw rejection("RouteRefused");
      if (id === "" || calls.has(id)) throw rejection("IdInUse");
      const serialized = body === undefined ? undefined : JSON.stringify(body);
      if (serialized !== undefined && new TextEncoder().encode(serialized).length > requestBodyLimit) throw rejection("BodyTooLarge");
      const gone = new AbortController();
      calls.set(id, gone);
      return new Request(new URL(path, "http://agent.phone"), { method, signal: gone.signal, headers: { ...headers, ...(serialized === undefined ? {} : { "content-type": "application/json" }) }, ...(serialized === undefined ? {} : { body: serialized }) });
    }
    async function listen(id: string, request: Request) {
      let index = 0;
      try {
        if (request.signal.aborted) return;
        const response = await agent(request).catch(() => undefined);
        if (request.signal.aborted) return;
        const reader = response?.body?.pipeThrough(new TextDecoderStream()).getReader();
        request.signal.addEventListener("abort", () => void reader?.cancel(), { once: true });
        if (request.signal.aborted) void reader?.cancel();
        let held = "";
        for (let read = await reader?.read().catch(() => undefined); read && !read.done; read = await reader?.read().catch(() => undefined)) {
          if (request.signal.aborted) break;
          const parts = (held + read.value).split("\n\n");
          held = parts.pop() ?? "";
          for (const part of parts) {
            if (!part.startsWith("data: ")) continue;
            try {
              emit("agentEvent", { id, kind: "event", index: index++, event: JSON.parse(part.slice(6)) as Record<string, unknown> });
            } catch {
              continue;
            }
          }
        }
      } catch {
        return;
      } finally {
        if (calls.delete(id)) emit("agentEvent", { id, kind: "end" });
      }
    }
    async function pump(id: string, request: Request) {
      let index = 0;
      try {
        const response = await agent(request);
        emit("streamData", { id, kind: "head", index: index++, status: response.status, headers: Object.fromEntries(response.headers) });
        const reader = response.body?.getReader();
        request.signal.addEventListener("abort", () => void reader?.cancel(), { once: true });
        if (request.signal.aborted) void reader?.cancel();
        for (let read = await reader?.read(); read && !read.done; read = await reader?.read()) emit("streamData", { id, kind: "chunk", index: index++, dataBase64: base64(read.value) });
        emit("streamEnd", { id, kind: calls.has(id) ? "end" : "aborted" });
      } catch {
        emit("streamEnd", { id, kind: calls.has(id) ? "error" : "aborted" });
      } finally {
        calls.delete(id);
      }
    }
    const aborted = ({ id }: { id: string }) => {
      const call = calls.get(id);
      calls.delete(id);
      call?.abort();
      if (platform.abortFails) return Promise.reject(rejection("AbortFailed"));
      return Promise.resolve({ aborted: call !== undefined });
    };
    return {
      getStatus: () => Promise.resolve(status()),
      start: () => {
        if (recovery !== undefined) recovery.starts += 1;
        const before = status();
        state = "starting";
        epoch += 1;
        void Promise.resolve().then(() => { emit("status", status()); return set("running"); });
        return Promise.resolve(before);
      },
      stop: () => {
        const before = status();
        void set("stopped");
        return Promise.resolve(before);
      },
      restart: () => set("running", true),
      async request(options: AgentRequest) {
        const id = options.id ?? crypto.randomUUID();
        try {
          const response = await agent(asked(options, id));
          const text = await response.text();
          let data: unknown = null;
          if (text !== "") try { data = JSON.parse(text) as unknown; } catch { data = text; }
          return { status: response.status, data };
        } catch (cause) {
          throw cause instanceof Error && "code" in cause ? cause : rejection("Broken");
        } finally {
          calls.delete(id);
        }
      },
      requestStream(options: AgentStreamRequest) {
        try {
          void pump(options.id, asked(options, options.id));
          return Promise.resolve({ id: options.id });
        } catch (cause) {
          return Promise.reject(cause instanceof Error ? cause : rejection("Broken"));
        }
      },
      abort: aborted,
      subscribeEvents({ id, topic, clientId }) {
        try {
          void listen(id, asked({ method: "GET", path: `/api/events?topic=${topic}${clientId === undefined ? "" : `&clientId=${clientId}`}` }, id));
          return Promise.resolve({ id });
        } catch (cause) {
          return Promise.reject(cause instanceof Error ? cause : rejection("Broken"));
        }
      },
      unsubscribeEvents: aborted,
      ...unavailableWalletKeys,
      reviewScheduledMessages: (selection) => {
        platform.messagesReview.asked.push({ ...selection });
        return Promise.resolve({ kind: platform.messagesReview.answer });
      },
      reviewRecovery: () => Promise.resolve(recovery !== undefined && state === "failed"
        ? { kind: "reviewable", reviewToken: "1.check", retainedCount: recovery.retained }
        : { kind: "unavailable" }),
      archiveRecovery: async ({ reviewToken }) => {
        if (recovery === undefined || state !== "failed" || reviewToken !== "1.check") return { kind: "unavailable" };
        recovery.tokens.push(reviewToken);
        await set("stopped");
        return { kind: "archived", archivedCount: recovery.archived };
      },
    };
  });
}

/** The phone's mail lease as eliza's sign-in keeps it: whether it holds one, how the owner answers the browser sign-in for one, how many of those sign-ins the phone started, and how many mail or calendar requests it held back for want of the lease; and whether it holds the account session from signing in again, held unless `session` is `false`. */
export interface MailLeaseScene { held: boolean; answer: "SignsIn" | "Cancels"; asked: number; heldBack: number; session?: boolean }

/** Whether eliza's cloud client lists `method` and the path of `target` under `auth`: `Mail`, sent only with the device lease, or `Session`, only with the account session. */
function listedAs(auth: "Mail" | "Session", method: string, target: string): boolean {
  const pieces = new URL(target, "http://cloud.phone").pathname.slice(1).split("/");
  return deviceRoutes.some((route) => route.auth === auth && route.method.toUpperCase() === method && route.path.length === pieces.length
    && route.path.every((piece, at) => piece.tag === "Param" || piece.text === pieces[at]));
}

/**
 * `ElizaCloudPlugin.java`, the `ElizaCloud` plugin: `request` sends one listed route under the credential it alone
 * holds, the device lease on a mail or calendar route, Google's connect among them, and the device key on other routes. It answers the status, the
 * headers a page may read and the body in base64; what it will not send it rejects with one of eliza's `CloudFailure`
 * codes, `mail-lease-upgrade-required` for a mail or calendar route on a phone signed in without a lease, and
 * `reauth-required` for a session route on a phone without the account session.
 */
export function elizaCloud(cloud: Answering, signedIn: () => boolean, lease: MailLeaseScene, credential: () => string, opened?: (url: string) => void, billing?: () => boolean): Faked {
  return plugin<ElizaCloudPlugin>(() => ({
    async request({ method, target, headers, body, expectedCredentialId, expectedSessionCredentialId }: NativeCloudRequest) {
      if (!target.startsWith("/api/")) throw rejection("not-listed");
      if (!signedIn()) throw rejection("sign-in-required");
      const mail = listedAs("Mail", method, target);
      if (lease.session === false && listedAs("Session", method, target)) throw rejection("reauth-required");
      if (expectedCredentialId !== undefined && (expectedCredentialId !== credential() || mail)) throw rejection("sign-in-required");
      if (expectedSessionCredentialId !== undefined && (expectedSessionCredentialId !== credential() || !billing?.())) {
        return { status: 428, body: "" };
      }
      if (mail && !lease.held) {
        lease.heldBack += 1;
        throw rejection("mail-lease-upgrade-required");
      }
      const bearer = mail ? "mail-lease" : expectedSessionCredentialId === undefined ? "device-key" : "billing-session";
      const response = await cloud(new Request(new URL(target, "http://cloud.phone"), { method, headers: { ...headers, authorization: `Bearer ${bearer}`, ...(body === undefined ? {} : { "content-type": "application/json" }) }, body })).catch(() => { throw rejection("network"); });
      const found = { etag: response.headers.get("etag"), contentType: response.headers.get("content-type"), retryAfter: response.headers.get("retry-after"), cacheControl: response.headers.get("cache-control") };
      return { status: response.status, body: base64(new Uint8Array(await response.arrayBuffer())), ...Object.fromEntries(Object.entries(found).filter(([, value]) => value !== null)) };
    },
    readGrant: () => Promise.reject(rejection("grant-unknown")),
    cancel: () => Promise.resolve({ cancelled: false }),
    openExternal: ({ url }) => { opened?.(url); return Promise.resolve({ opened: true }); },
  }));
}

/**
 * `SecureStorePlugin.kt`, the `ElizaSecureStore` plugin: every call resolves, and says in `ok`, `error` and `outcome`
 * how it went. The fake grants the slots the host's policy opens to the page.
 */
export function elizaSecureStore(secrets: Map<string, string>, permits: (key: string) => boolean, wait?: (key: string) => Promise<void> | undefined): Faked {
  const denied: ElizaSecureStoreResult = { ok: false, error: "denied", outcome: "Refused" };
  return plugin<ElizaSecureStorePlugin>(() => ({
    get: ({ key }) => Promise.resolve(!permits(key) ? { ok: false, error: "denied" } : secrets.has(key) ? { ok: true, value: secrets.get(key)! } : { ok: false, error: "not_found" }),
    set({ key, value }) {
      if (!permits(key)) return Promise.resolve(denied);
      secrets.set(key, value);
      return Promise.resolve({ ok: true, outcome: "Written" });
    },
    remove({ key }) {
      if (!permits(key)) return Promise.resolve(denied);
      secrets.delete(key);
      return Promise.resolve({ ok: true, outcome: "Removed" });
    },
    async compareAndExchange({ key, expected, value }) {
      if (!permits(key)) return denied;
      const held = wait?.(key);
      if (held) await held;
      if ((secrets.get(key) ?? null) !== expected) return { ok: false, error: "conflict", outcome: "Conflict" };
      if (value === null) secrets.delete(key);
      else secrets.set(key, value);
      return { ok: true, outcome: value === null ? "Removed" : "Written" };
    },
    status: () => Promise.resolve({ ok: true, available: true, backend: "android_keystore", accessibility: "credential_encrypted_device_only", synchronized: false, accessGroup: "app_only" }),
  }));
}

type NativeMethods = Record<string, (options: unknown) => unknown>;

function importedSmsSlot(input: unknown, fields: number): string {
  if (typeof input === "object" && input !== null && Object.keys(input).length === fields && "threadId" in input) {
    const { threadId } = input;
    if (threadId === null) return "sms-draft:v1:new";
    if (typeof threadId === "string" && /^thread:[1-9][0-9]{0,18}$/.test(threadId)) return `sms-draft:v1:${threadId}`;
  }
  throw rejection("Invalid saved Messages draft", "invalid");
}

/**
 * A port as the Android shell injects it with `addWebMessageListener`: the page's `postMessage` reaches `receive`, and
 * each `answer` reaches the page's listeners as a plain `{ data }` object, never a `MessageEvent`.
 */
export function injectedPort(receive: (data: string) => void) {
  const listeners = new Set<(message: PortMessage) => void>();
  const port: InjectedPort = {
    postMessage: receive,
    addEventListener: (_type, listener) => { listeners.add(listener); },
    removeEventListener: (_type, listener) => { listeners.delete(listener); },
  };
  const answer = (payload: object) => {
    const message = { data: JSON.stringify(payload) };
    for (const hear of [...listeners]) hear(message);
  };
  return { port, answer };
}

function importedSmsDrafts(stored: NativeMethods | undefined) {
  const { port, answer: reply } = injectedPort((data) => { void receive(data); });
  async function receive(data: string) {
    let message: unknown;
    try { message = JSON.parse(data); } catch { return; }
    if (typeof message !== "object" || message === null || !("requestId" in message) || typeof message.requestId !== "string") return;
    const { requestId, ...input } = message as { requestId: string; kind?: unknown; threadId?: unknown; expected?: unknown };
    const { kind, ...fields } = input;
    try {
      if (kind === "read") {
        const slot = importedSmsSlot(fields, 1);
        const result = await Promise.resolve(stored?.secureRead?.({ slot }) ?? { value: null });
        reply({ requestId, result });
        return;
      }
      const slot = importedSmsSlot(fields, 2);
      const expected = fields.expected;
      if (kind !== "retire" || typeof expected !== "string" || expected.length === 0 || expected.length > 8 * 1024 * 1024) {
        throw rejection("Invalid saved Messages draft", "invalid");
      }
      const retired = await stored?.secureCompareExchange?.({ slot, expectedValue: expected, value: null });
      const status = typeof retired === "object" && retired !== null && "status" in retired && retired.status === "saved" ? "removed" : "conflict";
      reply({ requestId, result: { status } });
    } catch (reason) {
      const invalid = typeof reason === "object" && reason !== null && "code" in reason && reason.code === "invalid";
      reply({ requestId, error: { code: invalid ? "invalid" : "unavailable", message: "Saved Messages draft refused" } });
    }
  }
  return port;
}

export interface UnavailableListener { readonly plugin: string; readonly event: string; readonly reason: "not-dispatched" | "rejected" }

type Hear = (data: unknown, error?: { message: string }) => void;
interface PluginHeader { readonly name: string; methods: { name: string; rtype?: string }[] }
interface Capacitor {
  PluginHeaders?: PluginHeader[];
  nativePromise?: (plugin: string, method: string, options: unknown) => Promise<unknown>;
  nativeCallback?: (plugin: string, method: string, options: { eventName?: string; callbackId?: string }, heard?: Hear) => string | null;
}

const registeredHeaders = new WeakMap<Capacitor, Map<string, PluginHeader>>();
const listenerCleanup = [{ name: "removeListener" }];

function holdHeaders(capacitor: Capacitor, plugins: Readonly<Record<string, NativeMethods>>): () => void {
  const previous = capacitor.PluginHeaders;
  const previousMethods = new Map(previous?.map((header) => [header.name, header.methods]));
  const known = registeredHeaders.get(capacitor) ?? new Map(previous?.map((header) => [header.name, header]));
  registeredHeaders.set(capacitor, known);
  for (const header of known.values()) header.methods = listenerCleanup;
  capacitor.PluginHeaders = Object.entries(plugins).map(([name, methods]) => {
    const header = known.get(name) ?? { name, methods: [] };
    header.methods = [...Object.keys(methods).map((method) => ({ name: method, rtype: "promise" })), { name: "addListener" }, { name: "removeListener" }];
    known.set(name, header);
    return header;
  });
  return () => {
    for (const header of known.values()) header.methods = previousMethods.get(header.name) ?? listenerCleanup;
    if (previous === undefined) delete capacitor.PluginHeaders;
    else capacitor.PluginHeaders = previous;
  };
}

let nextListenerId = 0;
let currentHearing = new Map<string, Map<string, Hear>>();

/** Number of active Capacitor listeners currently registered for `plugin` and `event`. */
export function listenerCount(name: string, event: string): number {
  return currentHearing.get(`${name} ${event}`)?.size ?? 0;
}

/**
 * Make the page a phone's: Android's bridge object, which is how Capacitor tells the platform, and on `Capacitor` the
 * header of each plugin of `plugins` and the two calls its runtime makes of the native side. The returned function
 * takes them off again.
 * @throws {never}
 */
export function plugIn(plugins: Readonly<Record<string, Faked>>, unavailable?: UnavailableListener): () => void {
  const page = globalThis as { Capacitor?: Capacitor; androidBridge?: object };
  const capacitor = (page.Capacitor ??= {});
  const previousBridge = page.androidBridge;
  const previousPromise = capacitor.nativePromise;
  const previousCallback = capacitor.nativeCallback;
  const hearing = new Map<string, Map<string, Hear>>();
  const cleanups: (() => void)[] = [];
  const previousHearing = currentHearing;
  currentHearing = hearing;
  const heard = (name: string, event: string) => hearing.get(`${name} ${event}`) ?? hearing.set(`${name} ${event}`, new Map()).get(`${name} ${event}`)!;
  const made = Object.fromEntries(Object.entries(plugins).map(([name, make]) => [
    name,
    make(
      (event, data) => { for (const hear of [...heard(name, event).values()]) hear(data); },
      (cleanup) => { cleanups.push(cleanup); },
    ) as NativeMethods,
  ]));
  const web = typeof window === "undefined" ? undefined : window as Window & { alphaImportedSmsDrafts?: ReturnType<typeof importedSmsDrafts> };
  const imported = made.ElizaTelephony === undefined || made.AlphaImportedMessagesDraft !== undefined
    ? undefined : importedSmsDrafts(made.AlphaConnection);
  if (web && imported) web.alphaImportedSmsDrafts = imported;
  page.androidBridge = {};
  const releaseHeaders = holdHeaders(capacitor, made);
  capacitor.nativePromise = (name, method, options) => Promise.resolve().then(() => {
    const call = made[name]?.[method];
    if (call === undefined) throw rejection(`${name}.${method} is not implemented`, "UNIMPLEMENTED");
    return call(options ?? {});
  });
  capacitor.nativeCallback = (name, method, options, hear) => {
    const id = options.callbackId ?? String(++nextListenerId);
    if (method === "addListener" && name === unavailable?.plugin && options.eventName === unavailable.event) {
      if (unavailable.reason === "not-dispatched") return null;
      void Promise.resolve().then(() => hear?.(null, { message: "Native listener unavailable" }));
      return id;
    }
    if (method === "addListener" && hear) heard(name, options.eventName ?? "").set(id, hear);
    if (method === "removeListener") heard(name, options.eventName ?? "").delete(id);
    return id;
  };
  return () => {
    for (const cleanup of cleanups.splice(0)) cleanup();
    hearing.clear();
    currentHearing = previousHearing;
    if (web && web.alphaImportedSmsDrafts === imported) delete web.alphaImportedSmsDrafts;
    if (previousBridge === undefined) delete page.androidBridge;
    else page.androidBridge = previousBridge;
    releaseHeaders();
    if (previousPromise === undefined) delete capacitor.nativePromise;
    else capacitor.nativePromise = previousPromise;
    if (previousCallback === undefined) capacitor.nativeCallback = () => "";
    else capacitor.nativeCallback = previousCallback;
  };
}

/** Android hands Back to a ready standalone task or a page with a step to take. */
export function pressButton(button: "back" | "home") {
  const back = button === "back" && (document.documentElement.dataset.alphaCanGoBack === "true" || document.querySelector("[data-alpha-app-back]"));
  window.dispatchEvent(new Event(back ? "alpha-back" : "launcher-home"));
}
