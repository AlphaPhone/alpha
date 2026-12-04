import fs from "node:fs";
import http, { type IncomingMessage, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import {
  CORS_HEADERS,
  FaultArmory,
  type FaultRule,
  type FaultRuleInput,
  type ParsedRequest,
  PayloadTooLargeError,
  RequestLog,
  SseHub,
  asBoolean,
  asNumber,
  asRecord,
  asString,
  parseRequest,
  saveJsonAtomic,
  sendJson,
} from "vibestack/emulate";

/** Startup configuration shared by standalone HTTP provider servers. */
export interface ProviderOptions {
  readonly port?: number;
  readonly stateFile?: string;
}

/** Running loopback HTTP+SSE provider server handle. */
export interface RunningProvider {
  readonly origin: string;
  readonly port: number;
  stop(): Promise<void>;
}

/** Shared context passed into provider route and control handlers. */
export interface ProviderContext<S> {
  getState(): S;
  setState(next: S): void;
  save(): void;
  readonly sse: SseHub;
  readonly faults: FaultArmory;
  readonly requests: RequestLog;
}

/** Provider server specification consumed by {@link createProviderServer}. */
export interface ProviderServerConfig<S> {
  readonly options?: ProviderOptions;
  readonly createInitial: () => S;
  readonly preflightHeaders?: (pathname: string) => string | undefined;
  readonly serializeState?: (state: S) => unknown;
  readonly defaultFaultBody?: (fault: FaultRule) => unknown;
  readonly onReset?: (params: Readonly<Record<string, unknown>>, ctx: ProviderContext<S>) => void;
  readonly onControl?: (
    req: ParsedRequest,
    res: ServerResponse,
    ctx: ProviderContext<S>,
  ) => Promise<boolean> | boolean;
  readonly onRequest: (
    req: ParsedRequest,
    res: ServerResponse,
    ctx: ProviderContext<S>,
  ) => Promise<void> | void;
}

function loadStateFile<S>(stateFile: string | undefined, createInitial: () => S): S {
  if (!stateFile) return createInitial();
  if (fs.existsSync(stateFile)) {
    const parsed: unknown = JSON.parse(fs.readFileSync(stateFile, "utf8"));
    if (asRecord(parsed) === undefined) throw new Error(`Invalid provider state file: ${stateFile}`);
    return parsed as S;
  }
  const initial = createInitial();
  saveJsonAtomic(stateFile, initial);
  return initial;
}

function faultRuleOf(rule: Readonly<Record<string, unknown>>): FaultRuleInput {
  return {
    method: asString(rule.method),
    path: asString(rule.path) ?? "*",
    status: asNumber(rule.status) ?? 503,
    retryAfter: asNumber(rule.retryAfter ?? rule.retry_after),
    body: rule.body,
    remaining: asNumber(rule.remaining ?? rule.count) ?? 1,
    stall: asBoolean(rule.stall),
  };
}

function armFaultsFromParams(params: Readonly<Record<string, unknown>>, faults: FaultArmory): void {
  if (asBoolean(params.clear) === true) {
    faults.clear();
    return;
  }
  const rules = Array.isArray(params.rules) ? params.rules : [params];
  for (const rule of rules.map(asRecord)) {
    if (rule) faults.arm(faultRuleOf(rule));
  }
}

function preflightAllowedHeaders<S>(config: ProviderServerConfig<S>, incoming: IncomingMessage): string | undefined {
  const pathname = new URL(incoming.url ?? "/", "http://localhost").pathname;
  const allowed = config.preflightHeaders?.(pathname) ?? incoming.headers["access-control-request-headers"];
  return typeof allowed === "string" && allowed.trim() !== "" ? allowed : undefined;
}

function sendFault(res: ServerResponse, fault: FaultRule, defaultBody?: (fault: FaultRule) => unknown): void {
  const status = fault.status ?? 503;
  const retry = fault.retryAfter === undefined ? undefined : { "retry-after": String(fault.retryAfter) };
  sendJson(res, status, fault.body ?? defaultBody?.(fault) ?? { ok: false, error: `http_${status}` }, retry);
}

async function handleSharedControl<S>(
  parsed: ParsedRequest,
  res: ServerResponse,
  config: ProviderServerConfig<S>,
  ctx: ProviderContext<S>,
): Promise<boolean> {
  if (parsed.pathname === "/__control/reset" && parsed.method === "POST") {
    ctx.setState(config.createInitial());
    ctx.faults.clear();
    ctx.requests.clear();
    config.onReset?.(parsed.params, ctx);
    ctx.save();
    sendJson(res, 200, { ok: true, reset: true });
    return true;
  }
  if (parsed.pathname === "/__control/requests" && parsed.method === "GET") {
    sendJson(res, 200, { ok: true, requests: ctx.requests.list(parsed.query.path) });
    return true;
  }
  if (parsed.pathname === "/__control/state" && parsed.method === "GET") {
    const snapshot = config.serializeState ? config.serializeState(ctx.getState()) : ctx.getState();
    sendJson(res, 200, { ok: true, state: snapshot });
    return true;
  }
  if (parsed.pathname === "/__control/fault" && parsed.method === "POST") {
    armFaultsFromParams(parsed.params, ctx.faults);
    sendJson(res, 200, { ok: true, armed: ctx.faults.list() });
    return true;
  }
  if (config.onControl) {
    return await config.onControl(parsed, res, ctx);
  }
  return false;
}

/** Create and start a loopback HTTP+SSE provider server with shared CORS, fault injection, request log, and `/__control/*` plane. */
export async function createProviderServer<S>(config: ProviderServerConfig<S>): Promise<RunningProvider> {
  const stateFile = config.options?.stateFile;
  let state = loadStateFile(stateFile, config.createInitial);
  const sse = new SseHub();
  const faults = new FaultArmory();
  const requests = new RequestLog();

  const ctx: ProviderContext<S> = {
    getState: () => state,
    setState: (next) => {
      state = next;
    },
    save: () => {
      if (stateFile) saveJsonAtomic(stateFile, state);
    },
    sse,
    faults,
    requests,
  };

  const server = http.createServer((incoming, outgoing) => {
    void (async () => {
      if ((incoming.method ?? "GET").toUpperCase() === "OPTIONS") {
        const allowed = preflightAllowedHeaders(config, incoming);
        outgoing.writeHead(204, allowed === undefined ? CORS_HEADERS : { ...CORS_HEADERS, "access-control-allow-headers": allowed });
        outgoing.end();
        return;
      }
      const parsed = await parseRequest(incoming);
      if (parsed.pathname.startsWith("/__control/")) {
        const handled = await handleSharedControl(parsed, outgoing, config, ctx);
        if (!handled) sendJson(outgoing, 404, { ok: false, error: "unknown_control_route" });
        return;
      }
      requests.record(parsed);
      const fault = faults.consume(parsed.method, parsed.pathname);
      if (fault?.stall) return;
      if (fault) {
        sendFault(outgoing, fault, config.defaultFaultBody);
        return;
      }
      await config.onRequest(parsed, outgoing, ctx);
    })().catch((cause: unknown) => {
      if (cause instanceof PayloadTooLargeError) {
        sendJson(outgoing, 413, { ok: false, error: "payload_too_large" });
        return;
      }
      sendJson(outgoing, 500, { ok: false, error: "internal_error", detail: String(cause) });
    });
  });

  const requestedPort = config.options?.port ?? 0;
  await new Promise<void>((resolve, reject) => {
    server.once("error", reject);
    server.listen(requestedPort, "127.0.0.1", () => {
      server.off("error", reject);
      resolve();
    });
  });
  const port = (server.address() as AddressInfo).port;
  const origin = `http://127.0.0.1:${port}`;
  return {
    origin,
    port,
    stop: async () => {
      sse.closeAll();
      await new Promise<void>((resolve) => {
        server.close(() => resolve());
        server.closeAllConnections();
      });
    },
  };
}
