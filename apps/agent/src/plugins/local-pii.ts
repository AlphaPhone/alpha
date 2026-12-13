// spec/agent/index.md, "The agent swaps the owner's secrets and personal details out of what it sends the cloud"; spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
import type { AgentRoute } from "./types.ts";
import fs from "node:fs";
import path from "node:path";

export const LOCAL_PII_ROUTE_PATH = "/api/alpha/privacy/local-pii";
export const LOCAL_PII_ENABLED_SETTING = "ELIZA_LOCAL_PII_REDACTION_ENABLED";
export const PII_ENTITY_RECOGNIZER_SERVICE_NAME = "pii_entity_recognizer";
export const LOCAL_PII_CONTROL_LIMIT = 1024;

interface LocalPiiServiceHandle {
  readonly isEnabled?: () => boolean;
  readonly setEnabled?: (enabled: boolean) => Promise<unknown>;
  readonly setLocalPiiEnabled?: (enabled: boolean) => Promise<unknown>;
  readonly warmPii?: () => Promise<unknown>;
  readonly unloadPii?: () => Promise<unknown>;
}

export interface LocalPiiRuntimeLike {
  readonly setSetting?: (key: string, value: string | boolean | null) => void;
  readonly getService?: (name: string) => unknown;
  readonly getServiceLoadPromise?: (name: string) => Promise<unknown>;
}

export interface LocalPiiStatus {
  readonly enabled: boolean;
  readonly loaded: boolean;
  readonly available: boolean;
}

function readEnabledField(value: unknown): boolean | undefined {
  if (typeof value !== "object" || value === null) return undefined;
  const desc = Object.getOwnPropertyDescriptor(value, "enabled");
  return typeof desc?.value === "boolean" ? desc.value : undefined;
}

function asServiceHandle(value: unknown): LocalPiiServiceHandle | undefined {
  if (typeof value !== "object" || value === null) return undefined;
  const fn = (name: string): ((...args: unknown[]) => unknown) | undefined => {
    const member: unknown = Reflect.get(value, name);
    return typeof member === "function"
      ? (...args: unknown[]) => {
          const result: unknown = Reflect.apply(member, value, args);
          return result;
        }
      : undefined;
  };
  const isEnabledFn = fn("isEnabled");
  const setEnabledFn = fn("setEnabled");
  const setLocalPiiEnabledFn = fn("setLocalPiiEnabled");
  const warmPiiFn = fn("warmPii");
  const unloadPiiFn = fn("unloadPii");
  if (setEnabledFn === undefined && setLocalPiiEnabledFn === undefined && warmPiiFn === undefined && unloadPiiFn === undefined) {
    return undefined;
  }
  return {
    ...(isEnabledFn !== undefined ? { isEnabled: () => Boolean(isEnabledFn()) } : {}),
    ...(setEnabledFn !== undefined ? { setEnabled: (enabled: boolean) => Promise.resolve(setEnabledFn(enabled)) } : {}),
    ...(setLocalPiiEnabledFn !== undefined ? { setLocalPiiEnabled: (enabled: boolean) => Promise.resolve(setLocalPiiEnabledFn(enabled)) } : {}),
    ...(warmPiiFn !== undefined ? { warmPii: () => Promise.resolve(warmPiiFn()) } : {}),
    ...(unloadPiiFn !== undefined ? { unloadPii: () => Promise.resolve(unloadPiiFn()) } : {}),
  };
}

function readPersistedEnabled(stateFile: string | undefined): boolean | undefined {
  if (stateFile === undefined) return undefined;
  try {
    const raw = fs.readFileSync(stateFile, "utf8");
    return readEnabledField(JSON.parse(raw));
  } catch {
    return undefined;
  }
}

function writePersistedEnabled(stateFile: string | undefined, enabled: boolean): void {
  if (stateFile === undefined) return;
  try {
    fs.mkdirSync(path.dirname(stateFile), { recursive: true });
    const tmp = `${stateFile}.tmp`;
    fs.writeFileSync(tmp, `${JSON.stringify({ enabled })}\n`, "utf8");
    fs.renameSync(tmp, stateFile);
  } catch {
    return;
  }
}

async function resolveService(runtime: LocalPiiRuntimeLike | undefined): Promise<LocalPiiServiceHandle | undefined> {
  if (runtime === undefined) return undefined;
  const direct = asServiceHandle(runtime.getService?.(PII_ENTITY_RECOGNIZER_SERVICE_NAME));
  if (direct !== undefined) return direct;
  if (typeof runtime.getServiceLoadPromise === "function") {
    const waited = await runtime.getServiceLoadPromise(PII_ENTITY_RECOGNIZER_SERVICE_NAME).catch(() => undefined);
    const loaded = asServiceHandle(waited);
    if (loaded !== undefined) return loaded;
  }
  return asServiceHandle(runtime.getService?.("local-inference"));
}

/** Coordinates persisted local PII redaction state with Eliza's `pii_entity_recognizer` service. */
export class AlphaLocalPiiController {
  private readonly stateFile: string | undefined;
  private runtime: LocalPiiRuntimeLike | undefined;
  private enabled: boolean;
  private loaded = false;

  constructor(options: { readonly stateDirectory?: string; readonly runtime?: LocalPiiRuntimeLike; readonly defaultEnabled?: boolean } = {}) {
    this.stateFile = options.stateDirectory === undefined ? undefined : path.join(options.stateDirectory, "alpha-local-pii.json");
    this.runtime = options.runtime;
    this.enabled = readPersistedEnabled(this.stateFile) ?? (options.defaultEnabled ?? true);
  }

  attachRuntime(runtime: LocalPiiRuntimeLike | undefined): void {
    this.runtime = runtime;
    runtime?.setSetting?.(LOCAL_PII_ENABLED_SETTING, this.enabled ? "true" : "false");
  }

  async status(): Promise<LocalPiiStatus> {
    const service = await resolveService(this.runtime);
    const available = service !== undefined;
    const loaded = available && this.enabled && (typeof service.isEnabled === "function" ? Boolean(service.isEnabled()) : this.loaded);
    this.loaded = loaded;
    return { enabled: this.enabled, loaded, available };
  }

  async setEnabled(enabled: boolean): Promise<LocalPiiStatus> {
    this.enabled = enabled;
    writePersistedEnabled(this.stateFile, enabled);
    this.runtime?.setSetting?.(LOCAL_PII_ENABLED_SETTING, enabled ? "true" : "false");
    const service = await resolveService(this.runtime);
    if (service === undefined) {
      this.loaded = false;
      return { enabled, loaded: false, available: false };
    }
    if (typeof service.setEnabled === "function") {
      await service.setEnabled(enabled);
    } else if (typeof service.setLocalPiiEnabled === "function") {
      await service.setLocalPiiEnabled(enabled);
    } else if (enabled && typeof service.warmPii === "function") {
      await service.warmPii();
    } else if (!enabled && typeof service.unloadPii === "function") {
      await service.unloadPii();
    } else {
      this.loaded = false;
      return { enabled, loaded: false, available: false };
    }
    const confirmed = typeof service.isEnabled === "function" ? Boolean(service.isEnabled()) : enabled;
    this.loaded = enabled && confirmed;
    return { enabled, loaded: this.loaded, available: true };
  }
}

export function localPiiRoutes(controller: AlphaLocalPiiController): readonly AgentRoute[] {
  return [
    {
      method: "GET",
      path: LOCAL_PII_ROUTE_PATH,
      handler: async () => ({ status: 200, body: await controller.status() }),
    },
    {
      method: "POST",
      path: LOCAL_PII_ROUTE_PATH,
      maxBodyBytes: LOCAL_PII_CONTROL_LIMIT,
      handler: async ({ body }) => {
        const enabled = readEnabledField(body);
        if (enabled === undefined) {
          return { status: 400, body: { error: "INVALID_ENABLED" } };
        }
        const result = await controller.setEnabled(enabled);
        return { status: enabled && !result.loaded ? 503 : 200, body: result };
      },
    },
  ];
}
