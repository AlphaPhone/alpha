import type { ServerResponse } from "node:http";
import {
  type EmulatorOptions,
  FaultArmory,
  type FaultRule,
  type ParsedRequest,
  type RecordedRequest,
  type RequestLog,
  type SseHub,
  asBoolean,
  asNumber,
  asRecord,
  asString,
  asStringArray,
  bearerToken,
  createEmulatorServer,
  escapeHtml,
  ownGet,
  paginateSlice,
  pruneRecordCap,
  randomToken,
  sendBytes,
  sendHtml,
  sendJson,
  sendRedirect,
  verifyPkceS256,
} from "vibestack/emulate";

export {
  FaultArmory,
  type FaultRule,
  type ParsedRequest,
  type RecordedRequest,
  asBoolean,
  asNumber,
  asRecord,
  asString,
  asStringArray,
  bearerToken,
  escapeHtml,
  ownGet,
  paginateSlice,
  pruneRecordCap,
  randomToken,
  sendBytes,
  sendHtml,
  sendJson,
  sendRedirect,
  verifyPkceS256,
};

/** Startup configuration shared by standalone HTTP provider servers. */
export type ProviderOptions = Pick<EmulatorOptions, "port" | "stateFile" | "maxBodyBytes">;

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

/** Create and start a loopback HTTP+SSE provider server backed directly by `vibestack/emulate`. */
export async function createProviderServer<S>(config: ProviderServerConfig<S>): Promise<RunningProvider> {
  const running = await createEmulatorServer<S>({
    options: config.options,
    createInitial: () => config.createInitial(),
    preflightHeaders: config.preflightHeaders,
    serializeState: config.serializeState,
    defaultFaultBody: config.defaultFaultBody,
    onReset: config.onReset ? (params, ctx) => config.onReset?.(params, ctx) : undefined,
    onControl: config.onControl ? ((onControl) => (req, res, ctx) => onControl(req, res, ctx))(config.onControl) : undefined,
    onRequest: (req, res, ctx) => config.onRequest(req, res, ctx),
  });
  return { origin: running.origin, port: running.port, stop: () => running.stop() };
}
