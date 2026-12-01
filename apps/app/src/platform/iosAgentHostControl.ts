// spec/app/platform/index.md, "Story: Talk to the resident agent"
import { plugin as capacitorPlugin } from "./capacitor.ts";
import { getSharedIosElizaAgentHost } from "./iosAgentRuntime.ts";
import {
  loadIosAgentHostConfig,
  saveIosAgentHostConfig,
  type IosAgentHostConfig,
  type IosAgentHostMode,
} from "./iosAgentStores.ts";

/** Native iOS `ElizaAgent` remote-host pairing and proxy methods. */
export interface IosNativeAgentProxyPlugin {
  getHostConfig(): Promise<{ readonly mode?: string; readonly remoteUrl?: string; readonly hasToken?: boolean }>;
  setHostConfig(options: {
    readonly mode: IosAgentHostMode;
    readonly remoteUrl?: string;
    readonly token?: string;
  }): Promise<{ readonly mode?: string; readonly remoteUrl?: string; readonly hasToken?: boolean }>;
  testHostConnection(options: {
    readonly remoteUrl: string;
    readonly token?: string;
  }): Promise<{ readonly ok: boolean; readonly status: number; readonly latencyMs: number; readonly error?: string }>;
}

/** Snapshot displayed in Settings → AI Provider on iOS showing the unified ElizaOS runtime and host mode. */
export interface IosAgentOverview {
  readonly host: IosAgentHostConfig;
  readonly modelProvider: string;
  readonly modelAvailable: boolean;
  readonly modelEngine: string;
  readonly plugins: readonly string[];
  readonly actions: readonly string[];
  readonly providers: readonly string[];
}

function hasNativeAgentProxy(): boolean {
  const cap = (globalThis as { Capacitor?: { isNativePlatform?: () => boolean; PluginHeaders?: ReadonlyArray<{ readonly name?: string }> } }).Capacitor;
  if (!cap?.isNativePlatform?.()) return false;
  if (Array.isArray(cap.PluginHeaders)) {
    const headers: ReadonlyArray<{ readonly name?: string }> = cap.PluginHeaders;
    return headers.some((header) => header.name === "ElizaAgent");
  }
  return true;
}

function nativeAgentProxy(): IosNativeAgentProxyPlugin | undefined {
  if (!hasNativeAgentProxy()) return undefined;
  return capacitorPlugin<IosNativeAgentProxyPlugin>("ElizaAgent");
}

/** Read current iOS agent host pairing config, syncing from native Swift storage when available. */
export async function readIosAgentHostConfig(): Promise<IosAgentHostConfig> {
  const proxy = nativeAgentProxy();
  if (proxy) {
    try {
      const raw = await proxy.getHostConfig();
      return saveIosAgentHostConfig({
        mode: raw.mode === "remote" ? "remote" : "on-device",
        remoteUrl: typeof raw.remoteUrl === "string" ? raw.remoteUrl : "",
        hasToken: raw.hasToken === true,
      });
    } catch {
      return loadIosAgentHostConfig();
    }
  }
  return loadIosAgentHostConfig();
}

/** Persist and activate either `"on-device"` (`@elizaos/core` + Apple FoundationModels) or `"remote"` (real `apps/agent`). */
export async function updateIosAgentHostConfig(input: {
  readonly mode: IosAgentHostMode;
  readonly remoteUrl?: string;
  readonly token?: string;
}): Promise<IosAgentHostConfig> {
  const cleanedUrl = (input.remoteUrl ?? "").trim().replace(/\/+$/, "");
  const proxy = nativeAgentProxy();
  if (proxy) {
    try {
      const raw = await proxy.setHostConfig({
        mode: input.mode,
        remoteUrl: cleanedUrl,
        ...(input.token !== undefined ? { token: input.token } : {}),
      });
      return saveIosAgentHostConfig({
        mode: raw.mode === "remote" ? "remote" : "on-device",
        remoteUrl: typeof raw.remoteUrl === "string" ? raw.remoteUrl : cleanedUrl,
        hasToken: raw.hasToken === true,
      });
    } catch {
      return saveIosAgentHostConfig({
        mode: input.mode,
        remoteUrl: cleanedUrl,
        hasToken: Boolean(input.token && input.token.trim() !== ""),
      });
    }
  }
  return saveIosAgentHostConfig({
    mode: input.mode,
    remoteUrl: cleanedUrl,
    hasToken: Boolean(input.token && input.token.trim() !== ""),
  });
}

/** Verify reachability of a real remote `apps/agent` endpoint (`/api/health`). */
export async function testIosRemoteAgentHost(remoteUrl: string, token?: string): Promise<{
  readonly ok: boolean;
  readonly status: number;
  readonly latencyMs: number;
  readonly error?: string;
}> {
  const normalized = remoteUrl.trim().replace(/\/+$/, "");
  if (!/^https?:\/\/[^/\s]+/i.test(normalized)) {
    return { ok: false, status: 0, latencyMs: 0, error: "Enter a full http:// or https:// agent URL." };
  }
  const proxy = nativeAgentProxy();
  if (proxy) {
    try {
      return await proxy.testHostConnection({ remoteUrl: normalized, ...(token ? { token } : {}) });
    } catch (cause) {
      return { ok: false, status: 0, latencyMs: 0, error: cause instanceof Error ? cause.message : String(cause) };
    }
  }
  const started = Date.now();
  try {
    const headers: Record<string, string> = { Accept: "application/json" };
    if (token && token.trim() !== "") headers.Authorization = `Bearer ${token.trim()}`;
    const response = await fetch(`${normalized}/api/health`, { headers });
    return {
      ok: response.ok,
      status: response.status,
      latencyMs: Date.now() - started,
      ...(response.ok ? {} : { error: `Agent returned HTTP ${response.status}` }),
    };
  } catch (cause) {
    return {
      ok: false,
      status: 0,
      latencyMs: Date.now() - started,
      error: cause instanceof Error ? cause.message : String(cause),
    };
  }
}

/** Read a combined overview of the iOS unified ElizaOS runtime, registered model provider, and remote host pairing. */
export async function loadIosAgentOverview(): Promise<IosAgentOverview> {
  const [host, diag] = await Promise.all([
    readIosAgentHostConfig(),
    getSharedIosElizaAgentHost().diagnostics(),
  ]);
  return {
    host,
    modelProvider: diag.modelProvider,
    modelAvailable: diag.modelAvailable,
    modelEngine: diag.modelEngine,
    plugins: diag.plugins,
    actions: diag.actions,
    providers: diag.providers,
  };
}
