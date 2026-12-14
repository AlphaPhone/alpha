// spec/agent/index.md, "The agent swaps the owner's secrets and personal details out of what it sends the cloud"; spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
import type { AgentRoute } from "./types.ts";
import fs from "node:fs";
import path from "node:path";

export const LOCAL_PII_ROUTE_PATH = "/api/alpha/privacy/local-pii";
export const LOCAL_PII_ENABLED_SETTING = "ELIZA_LOCAL_PII_REDACTION_ENABLED";
export const PII_ENTITY_RECOGNIZER_SERVICE_NAME = "pii_entity_recognizer";
export const LOCAL_PII_CONTROL_LIMIT = 1024;

interface LocalPiiServiceHandle {
  isEnabled(): boolean;
  isLoaded?: () => boolean;
  setEnabled(enabled: boolean): Promise<unknown>;
}

export interface LocalPiiRuntimeLike {
  readonly setSetting?: (key: string, value: string | boolean | null) => void;
  readonly getService?: (name: string) => unknown;
  readonly hasService?: (name: string) => boolean;
  readonly getServiceLoadPromise?: (name: string) => Promise<unknown>;
  readonly getModel?: (modelType: string) => unknown;
  readonly getModelRegistrations?: () => readonly {
    modelType: string;
    provider: string;
    metadata?: { local?: boolean; displayModel?: string };
  }[];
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

function isRecognizer(value: unknown): value is LocalPiiServiceHandle {
  return typeof value === "object" && value !== null
    && "isEnabled" in value && typeof value.isEnabled === "function"
    && "setEnabled" in value && typeof value.setEnabled === "function";
}

function localDetector(runtime: LocalPiiRuntimeLike): string | undefined {
  const registrations = runtime.getModelRegistrations?.().filter(row => row.modelType === "PII_SCRUB");
  if (registrations?.length !== 1) return undefined;
  const [model] = registrations;
  return model.provider === "eliza-local-inference" && model.metadata?.local === true
    ? model.metadata.displayModel : undefined;
}

async function verifyDetector(runtime: LocalPiiRuntimeLike, model: string): Promise<boolean> {
  const scrub = runtime.getModel?.("PII_SCRUB");
  if (typeof scrub !== "function" || localDetector(runtime) !== model) return false;
  const rulesetVersion = "alpha-local-readiness";
  const result: unknown = await Reflect.apply(scrub, undefined, [
    runtime, { text: "Ready", candidateSpans: [], rulesetVersion },
  ]);
  return typeof result === "object" && result !== null
    && "modelId" in result && result.modelId === model
    && "rulesetVersion" in result && result.rulesetVersion === rulesetVersion
    && "verdicts" in result && Array.isArray(result.verdicts);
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

function writePersistedEnabled(stateFile: string | undefined, enabled: boolean): boolean {
  if (stateFile === undefined) return true;
  try {
    fs.mkdirSync(path.dirname(stateFile), { recursive: true });
    const tmp = `${stateFile}.tmp`;
    fs.writeFileSync(tmp, `${JSON.stringify({ enabled })}\n`, "utf8");
    fs.renameSync(tmp, stateFile);
    return true;
  } catch {
    return false;
  }
}

/** Coordinates persisted local PII redaction state with Eliza's `pii_entity_recognizer` service. */
export class AlphaLocalPiiController {
  private readonly stateFile: string | undefined;
  private readonly pending = new WeakMap<LocalPiiRuntimeLike, Promise<LocalPiiStatus>>();
  private runtime: LocalPiiRuntimeLike | undefined;
  private enabled: boolean;
  private chosen: boolean;
  private persisted: boolean;
  private revision = 0;
  private ready?: { service: LocalPiiServiceHandle; model: string };

  constructor(options: { readonly stateDirectory?: string; readonly runtime?: LocalPiiRuntimeLike; readonly defaultEnabled?: boolean; readonly pendingChoice?: boolean } = {}) {
    this.stateFile = options.stateDirectory === undefined ? undefined : path.join(options.stateDirectory, "alpha-local-pii.json");
    this.runtime = options.runtime;
    const saved = readPersistedEnabled(this.stateFile);
    const choice = options.pendingChoice ?? saved;
    this.persisted = choice === undefined || choice === saved || writePersistedEnabled(this.stateFile, choice);
    this.enabled = choice ?? (options.defaultEnabled ?? true);
    this.chosen = choice !== undefined;
  }

  async attachRuntime(runtime: LocalPiiRuntimeLike | undefined): Promise<void> {
    this.runtime = runtime;
    this.revision++;
    this.ready = undefined;
    if (this.chosen) await this.applyChoice(this.enabled, true);
  }

  private unavailable(): LocalPiiStatus {
    return { enabled: this.enabled, loaded: false, available: false };
  }

  async status(): Promise<LocalPiiStatus> {
    const runtime = this.runtime;
    if (!runtime) return this.unavailable();
    const revision = this.revision;
    const last = await this.pending.get(runtime);
    if (!this.persisted || revision !== this.revision || last?.available === false) return this.unavailable();
    try {
      const key = PII_ENTITY_RECOGNIZER_SERVICE_NAME;
      const service = runtime.getService?.(key);
      if (!this.enabled && service == null && runtime.hasService?.(key) === false) {
        return { enabled: false, loaded: false, available: true };
      }
      if (!isRecognizer(service)) return this.unavailable();
      const model = this.enabled ? localDetector(runtime) : undefined;
      const serviceLoaded = typeof service.isLoaded === "function" ? service.isLoaded() === true : service.isEnabled() === true;
      const loaded = this.enabled && this.ready?.service === service
        && this.ready.model === model && service.isEnabled() === true && serviceLoaded;
      return { enabled: this.enabled, loaded, available: this.enabled ? !!model : service.isEnabled() === false };
    } catch {
      return this.unavailable();
    }
  }

  async setEnabled(enabled: boolean): Promise<LocalPiiStatus> {
    const saved = writePersistedEnabled(this.stateFile, enabled);
    if (!saved && enabled) return this.unavailable();
    this.persisted = saved;
    this.enabled = enabled;
    this.chosen = true;
    const result = await this.applyChoice(enabled);
    return saved ? result : this.unavailable();
  }

  private applyChoice(enabled: boolean, startup = false): Promise<LocalPiiStatus> {
    const runtime = this.runtime;
    const revision = ++this.revision;
    this.ready = undefined;
    if (!runtime) return Promise.resolve(this.unavailable());
    const current = () => revision === this.revision;
    const key = PII_ENTITY_RECOGNIZER_SERVICE_NAME;
    const disabled = { enabled: false, loaded: false, available: true };
    const apply = async (): Promise<LocalPiiStatus> => {
      if (!current()) return this.unavailable();
      const service = runtime.getService?.(key) ?? await runtime.getServiceLoadPromise?.(key).catch(() => undefined);
      if (!current()) return this.unavailable();
      if (service == null && runtime.hasService?.(key) === false) {
        if (enabled) return this.unavailable();
        runtime.setSetting?.(LOCAL_PII_ENABLED_SETTING, "false");
        return disabled;
      }
      if (!isRecognizer(service)) return this.unavailable();
      const registered = () => this.runtime === runtime && runtime.getService?.(key) === service;
      const sameService = () => current() && registered();
      if (!sameService()) return this.unavailable();
      const model = enabled ? localDetector(runtime) : undefined;
      if (enabled && !model) {
        if (service.isEnabled()) await service.setEnabled(false);
        return this.unavailable();
      }
      let confirmed = false;
      try {
        if (!startup || enabled || service.isEnabled() !== false) await service.setEnabled(enabled);
        const serviceLoaded = typeof service.isLoaded === "function" ? service.isLoaded() === true : service.isEnabled() === true;
        if (!sameService() || service.isEnabled() !== enabled || (enabled && !serviceLoaded)) return this.unavailable();
        if (model && (!await verifyDetector(runtime, model) || !sameService() || !service.isEnabled()
          || localDetector(runtime) !== model)) return this.unavailable();
        runtime.setSetting?.(LOCAL_PII_ENABLED_SETTING, enabled ? "true" : "false");
        if (model) this.ready = { service, model };
        confirmed = true;
        return { enabled, loaded: enabled, available: true };
      } finally {
        if (enabled && !confirmed && this.enabled && registered()) await service.setEnabled(false);
      }
    };
    const task = (this.pending.get(runtime) ?? Promise.resolve()).then(apply).catch(() => this.unavailable());
    this.pending.set(runtime, task);
    return task;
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
        return { status: result.available && result.enabled === enabled && result.loaded === enabled ? 200 : 503, body: result };
      },
    },
  ];
}
