// spec/app/platform/index.md, "Story: Talk to the resident agent"
import { TurnController } from "@elizaos/agent";
import { Effect } from "effect";
import {
  Agent,
  IosClockStore,
  IosConversationStore,
  IosNotesStore,
  IosRemindersStore,
  type AppleFoundationModelPlugin,
  type ElizaDirectLlmConfig,
  type ElizaDirectLlmPlugin,
  type ElizaLocalLlmStatusResponse,
  type ElizaNativeStorePlugin,
} from "../../src/platform/index.vibe";
import { iosAgentFor, localStreamFrames } from "../../src/platform/iosAgent.vibe";
import { type IosElizaAgentHost } from "../../src/platform/iosAgentRuntime.ts";

export function iosTurnController(host: IosElizaAgentHost): Promise<TurnController> {
  return Effect.runPromise(Effect.provide(Effect.map(Agent, ({ runtime }) => new TurnController(runtime)), iosAgentFor(host)));
}

/** One payload a native iOS bridge posts to the page through a Capacitor listener. */
export type NativePayload = Record<string, unknown>;

/** The listener table of a Capacitor plugin: what the page added, and the native side posting an event to it. */
export function nativeListeners(): {
  readonly emit: (event: string, payload: NativePayload) => void;
  readonly addListener: (eventName: string, listener: (payload: NativePayload) => void) => Promise<{ remove(): Promise<void> }>;
} {
  const listeners = new Map<string, Set<(payload: NativePayload) => void>>();
  return {
    emit: (event, payload) => {
      for (const fn of listeners.get(event) ?? []) fn(payload);
    },
    addListener: (eventName, listener) => {
      const set = listeners.get(eventName) ?? new Set();
      set.add(listener);
      listeners.set(eventName, set);
      return Promise.resolve({
        remove: () => {
          set.delete(listener);
          return Promise.resolve();
        },
      });
    },
  };
}

/** Empty notes, clock, reminders and conversation stores for a fresh iOS agent host. */
export function freshIosStores(): {
  readonly notes: IosNotesStore;
  readonly clock: IosClockStore;
  readonly reminders: IosRemindersStore;
  readonly conversations: IosConversationStore;
} {
  return {
    notes: new IosNotesStore(),
    clock: new IosClockStore(),
    reminders: new IosRemindersStore(),
    conversations: new IosConversationStore(),
  };
}

/** The JSON events of an SSE stream the iOS host wrote, one per `data:` chunk. */
export function sseEvents(chunks: readonly string[]): Record<string, unknown>[] {
  return chunks
    .map((line) => line.replace(/^data:\s*/, "").trim())
    .filter(Boolean)
    .map((json) => JSON.parse(json) as Record<string, unknown>);
}

/** A loaded local GGUF model's status, as the native `ElizaLocalLlm.getStatus()` reports it. */
export function readyLocalModel(activeModelId: string): ElizaLocalLlmStatusResponse {
  return { engineAvailable: true, activeModelId, state: "ready", loadingProgress: 1, error: null };
}

/** The native `ElizaNativeStore` SQLite bridge over an in-memory table, recording each write. */
export function fakeNativeStore(initial: Record<string, string> = {}): {
  readonly bridge: ElizaNativeStorePlugin;
  readonly data: Map<string, string>;
  readonly sets: Array<{ readonly key: string; readonly value: string }>;
} {
  const data = new Map<string, string>(Object.entries(initial));
  const sets: Array<{ readonly key: string; readonly value: string }> = [];
  const bridge: ElizaNativeStorePlugin = {
    get: ({ key }) => Promise.resolve({ value: data.get(key) ?? null }),
    set: ({ key, value }) => {
      data.set(key, value);
      sets.push({ key, value });
      return Promise.resolve({ ok: true });
    },
    remove: ({ key }) => {
      data.delete(key);
      return Promise.resolve({ ok: true });
    },
  };
  return { bridge, data, sets };
}

/** The engine an Apple FoundationModels bridge names in each reply. */
export const foundationEngine = "Apple FoundationModels (On-Device)";

/** An Apple FoundationModels bridge that answers through `generateWithTools`; plain generation and streaming stay unused unless given. */
export function toolCallingFoundation(
  parts: Pick<AppleFoundationModelPlugin, "generateWithTools"> & Partial<AppleFoundationModelPlugin>,
): AppleFoundationModelPlugin {
  return {
    isAvailable: () => Promise.resolve({ available: true, engine: foundationEngine, modelId: "apple-foundation-models" }),
    generate: () => Promise.resolve({ text: "unused", engine: foundationEngine, available: true, finishReason: "stop" }),
    generateStream: () => Promise.resolve({ id: "unused", started: false }),
    abort: () => Promise.resolve({ aborted: true }),
    embed: () => Promise.resolve({ vector: [0.1, 0.2] }),
    addListener: () => Promise.resolve({ remove: () => Promise.resolve() }),
    ...parts,
  };
}

/** One `generateWithTools` answer from the Apple FoundationModels bridge. */
export function foundationAnswer(
  text: string,
  finishReason: string,
  toolCalls: ReadonlyArray<{ readonly id?: string; readonly name: string; readonly argumentsJSON: string }> = [],
): ReturnType<NonNullable<AppleFoundationModelPlugin["generateWithTools"]>> {
  return Promise.resolve({ text, toolCalls, engine: foundationEngine, available: true, finishReason });
}

/** One plain `generate` answer from the Apple FoundationModels bridge. */
export function foundationText(text: string, finishReason = "stop"): ReturnType<AppleFoundationModelPlugin["generate"]> {
  return Promise.resolve({ text, engine: foundationEngine, available: true, finishReason });
}

/** Read the iOS host's local stream frames for one message until the native stream has started, then abort; the kinds of frame read. */
export async function framesAbortedOnceStarted(
  host: IosElizaAgentHost,
  path: string,
  text: string,
  started: Promise<void>,
): Promise<ReadonlyArray<{ readonly kind: string }>> {
  const controller = new AbortController();
  const frames: Array<{ readonly kind: string }> = [];
  const consume = (async () => {
    for await (const frame of localStreamFrames(host, { method: "POST", path, body: { text } }, controller.signal)) {
      frames.push({ kind: frame.kind });
    }
  })();
  await started;
  controller.abort();
  await consume;
  return frames;
}

/** A native stream's start as a fake bridge reports it: the started stream's id, and a promise kept once it starts. */
export function nativeStreamStart(): {
  readonly started: Promise<void>;
  readonly onStart: (streamId: string) => void;
  readonly streamId: () => string | undefined;
} {
  let startedId: string | undefined;
  let resolveStarted: (() => void) | undefined;
  const started = new Promise<void>((resolve) => { resolveStarted = resolve; });
  return {
    started,
    onStart: (streamId) => {
      startedId = streamId;
      resolveStarted?.();
    },
    streamId: () => startedId,
  };
}

/** The text of each `token` event of an iOS host stream, in order. */
export function streamedTokens(events: readonly Record<string, unknown>[]): string[] {
  return events.filter((e) => e.type === "token").map((e) => String(e.text));
}

/** The `done` event of an iOS host stream, read as the shape the test expects of it. */
export function doneEvent<T>(events: readonly Record<string, unknown>[]): T {
  return events.find((e) => e.type === "done") as T;
}

/** What `generateWithTools` was asked of the Apple FoundationModels bridge. */
export type FoundationToolRequest = Parameters<NonNullable<AppleFoundationModelPlugin["generateWithTools"]>>[0];

/** What a Direct-Key stream asked of the `ElizaDirectLlm` bridge, apart from its stream id. */
export type DirectStreamRequest = Omit<Parameters<ElizaDirectLlmPlugin["generateStream"]>[0], "streamId">;

/** An `ElizaDirectLlm` bridge holding `config` in its Keychain, streaming through `parts`. */
export function directKeyBridge(
  config: ElizaDirectLlmConfig,
  latencyMs: number,
  parts: Pick<ElizaDirectLlmPlugin, "generateStream" | "addListener"> & Partial<ElizaDirectLlmPlugin>,
): ElizaDirectLlmPlugin {
  return {
    getConfig: () => Promise.resolve(config),
    saveConfig: () => Promise.resolve({ ok: true, config }),
    clearConfig: () => Promise.resolve({ ok: true, config: { ...config, enabled: false, configured: false, maskedKey: "" } }),
    testConnection: () => Promise.resolve({ ok: true, latencyMs, models: [config.model] }),
    abort: () => Promise.resolve({ aborted: true }),
    ...parts,
  };
}

/** The `done` event's reply and the action results it carries, each result's data read as `D`. */
export interface StreamDone<D = unknown> {
  readonly fullText: string;
  readonly actionResults: ReadonlyArray<{ readonly action: string; readonly data: D }>;
}
