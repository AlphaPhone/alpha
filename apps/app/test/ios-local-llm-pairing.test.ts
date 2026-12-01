// spec/app/platform/index.md, "Story: Talk to the resident agent"
import { describe, expect, it } from "vitest";
import {
  IosClockStore,
  IosConversationStore,
  IosElizaAgentHost,
  IosNotesStore,
  IosRemindersStore,
  formatDirectLlmEngineLabel,
  loadIosPairedMacName,
  localStreamFrames,
  parseAlphaPairingUri,
  saveIosPairedMacName,
  type AppleFoundationModelPlugin,
  type ElizaDirectLlmConfig,
  type ElizaDirectLlmPlugin,
  type ElizaLocalLlmPlugin,
  type ElizaLocalLlmStatusResponse,
} from "../src/platform/index.vibe";

function createFakeFoundationModel(calls: string[]): AppleFoundationModelPlugin {
  const listeners = new Map<string, Set<(payload: Record<string, unknown>) => void>>();
  return {
    isAvailable: () => Promise.resolve({
      available: true,
      engine: "Apple FoundationModels (On-Device)",
      modelId: "apple-foundation-models",
    }),
    generate: (options) => {
      calls.push(`afm.generate:${options.prompt}`);
      return Promise.resolve({
        text: "Fallback reply from Alpha on-device.",
        engine: "Apple FoundationModels (On-Device)",
        available: true,
        finishReason: "stop",
      });
    },
    generateStream: (options) => {
      calls.push(`afm.stream:${options.prompt}`);
      const emit = (event: string, payload: Record<string, unknown>) => {
        for (const fn of listeners.get(event) ?? []) fn(payload);
      };
      emit("streamDelta", { id: options.id, delta: "Apple ", text: "Apple " });
      emit("streamDelta", { id: options.id, delta: "Intelligence reply.", text: "Apple Intelligence reply." });
      emit("streamDone", { id: options.id, text: "Apple Intelligence reply.", available: true, finishReason: "stop" });
      return Promise.resolve({ id: options.id, started: true });
    },
    abort: () => Promise.resolve({ aborted: true }),
    embed: () => {
      calls.push("afm.embed");
      return Promise.resolve({ vector: [0.1, 0.2, 0.3] });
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

function createFakeLocalLlm(options: {
  readonly status: ElizaLocalLlmStatusResponse;
  readonly calls: string[];
  readonly capturedSystems?: string[];
  readonly abortedStreamIds?: string[];
  readonly emitError?: boolean;
  readonly hangUntilAbort?: { onStart?: (streamId: string) => void };
  readonly toolCallsOnFirstStep?: ReadonlyArray<Record<string, unknown>>;
  readonly embedVector?: readonly number[];
}): ElizaLocalLlmPlugin {
  const listeners = new Map<string, Set<(payload: Record<string, unknown>) => void>>();
  const emit = (event: string, payload: Record<string, unknown>) => {
    for (const fn of listeners.get(event) ?? []) fn(payload);
  };
  let stepCount = 0;
  return {
    getCatalog: () => Promise.resolve({
      models: [
        {
          id: "qwen3.5-4b-q4",
          name: "Qwen 3.5 4B (Q4_K_M)",
          family: "qwen35",
          role: "chat",
          sizeBytes: 2_740_937_888,
          minRamBytes: 6_144 * 1024 * 1024,
          eligible: true,
          state: options.status.activeModelId === "qwen3.5-4b-q4" ? "active" : "not_downloaded",
          downloadedBytes: options.status.activeModelId === "qwen3.5-4b-q4" ? 2_740_937_888 : 0,
          active: options.status.activeModelId === "qwen3.5-4b-q4",
          description: "Compact Qwen 3.5 4B model.",
        },
      ],
      deviceRamBytes: 8 * 1024 * 1024 * 1024,
      freeDiskBytes: 32 * 1024 * 1024 * 1024,
      engineAvailable: options.status.engineAvailable,
      activeModelId: options.status.activeModelId,
    }),
    getStatus: () => Promise.resolve(options.status),
    downloadModel: () => Promise.resolve({ ok: true, started: true }),
    cancelDownload: () => Promise.resolve({ ok: true, cancelled: true }),
    activateModel: ({ modelId }) => Promise.resolve({ ok: true, modelId, state: "ready" }),
    unloadModel: () => Promise.resolve({ ok: true }),
    deleteModel: () => Promise.resolve({ ok: true }),
    generateStream: (req) => {
      stepCount += 1;
      options.calls.push(`gguf.stream:${req.streamId}`);
      if (req.systemPrompt) options.capturedSystems?.push(req.systemPrompt);
      if (options.hangUntilAbort) {
        emit("streamDelta", { streamId: req.streamId, delta: "Metal partial ", text: "Metal partial " });
        options.hangUntilAbort.onStart?.(req.streamId);
        return Promise.resolve({ streamId: req.streamId, started: true });
      }
      if (options.emitError) {
        emit("streamError", { streamId: req.streamId, error: "Metal context lost" });
        return Promise.resolve({ streamId: req.streamId, started: true });
      }
      if (stepCount === 1 && options.toolCallsOnFirstStep && options.toolCallsOnFirstStep.length > 0) {
        emit("streamDone", {
          streamId: req.streamId,
          modelId: options.status.activeModelId ?? "qwen3.5-4b-q4",
          text: "",
          toolCalls: options.toolCallsOnFirstStep,
          finishReason: "tool_calls",
          aborted: false,
        });
        return Promise.resolve({ streamId: req.streamId, started: true });
      }
      emit("streamDelta", { streamId: req.streamId, delta: "Qwen ", text: "Qwen " });
      emit("streamDelta", { streamId: req.streamId, delta: "on Metal.", text: "Qwen on Metal." });
      emit("streamDone", {
        streamId: req.streamId,
        modelId: options.status.activeModelId ?? "qwen3.5-4b-q4",
        text: "Qwen on Metal.",
        toolCalls: [],
        finishReason: "stop",
        aborted: false,
      });
      return Promise.resolve({ streamId: req.streamId, started: true });
    },
    abort: ({ streamId }) => {
      options.abortedStreamIds?.push(streamId);
      return Promise.resolve({ aborted: true });
    },
    embed: () => {
      options.calls.push("gguf.embed");
      return Promise.resolve({ vector: options.embedVector ?? [0.5, 0.5] });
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

describe("iOS Local GGUF routing and Apple FoundationModels fallback", () => {
  it("routes generation, tool execution, streaming, and dynamic system prompt through ElizaLocalLlm when an active GGUF model is loaded", async () => {
    const calls: string[] = [];
    const capturedSystems: string[] = [];
    const localLlm = createFakeLocalLlm({
      status: {
        engineAvailable: true,
        activeModelId: "qwen3.5-4b-q4",
        state: "ready",
        loadingProgress: 1,
        error: null,
      },
      calls,
      capturedSystems,
      toolCallsOnFirstStep: [
        {
          id: "call_local_1",
          name: "CLOCK_STATE",
          argumentsJSON: "{}",
          arguments: {},
        },
      ],
    });
    const host = new IosElizaAgentHost({
      foundationModel: createFakeFoundationModel(calls),
      localLlm,
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const diag = await host.diagnostics();
    expect(diag.modelProvider).toBe("eliza-local-llm");
    expect(diag.modelAvailable).toBe(true);
    expect(diag.modelEngine).toBe("Local GGUF (qwen3.5-4b-q4)");

    const chunks: string[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-gguf/messages/stream",
        body: { text: "What time is it?" },
      },
      (chunk) => chunks.push(chunk),
    );

    expect(calls.some((entry) => entry.startsWith("gguf.stream:"))).toBe(true);
    expect(calls.some((entry) => entry.startsWith("afm."))).toBe(false);
    expect(capturedSystems[0]).not.toContain("Qwen 3.5 4B");
    expect(capturedSystems[0]).not.toContain("Apple FoundationModels");

    await host.request({
      method: "POST",
      path: "/api/conversations/conv-gguf-model/messages",
      body: { text: "What model are you using?" },
    });
    expect(capturedSystems[capturedSystems.length - 1]).toContain("Qwen 3.5 4B (Local Metal GGUF)");
    expect(capturedSystems[capturedSystems.length - 1]).not.toContain("Apple FoundationModels");

    const events = chunks
      .map((line) => line.replace(/^data:\s*/, "").trim())
      .filter(Boolean)
      .map((json) => JSON.parse(json) as Record<string, unknown>);
    expect(events.some((e) => e.type === "token" && e.text === "Qwen ")).toBe(true);
    expect(events.some((e) => e.type === "token" && e.text === "on Metal.")).toBe(true);
    const done = events.find((e) => e.type === "done") as {
      readonly fullText: string;
      readonly actionResults: ReadonlyArray<{ readonly action: string; readonly data: { readonly toolCallId: string } }>;
    };
    expect(done.fullText).toBe("Qwen on Metal.");
    expect(done.actionResults).toHaveLength(1);
    expect(done.actionResults[0]?.action).toBe("CLOCK_STATE");
    expect(done.actionResults[0]?.data.toolCallId).toBe("call_local_1");

    const catalogRes = await host.request({ method: "GET", path: "/api/alpha/local-llm/catalog" });
    expect((catalogRes.data as { readonly activeModelId: string }).activeModelId).toBe("qwen3.5-4b-q4");
  });

  it("prefers ElizaLocalLlm.embed (bge-small-en-v1.5) over AppleFoundationModel.embed with clean fallback", async () => {
    const callsBoth: string[] = [];
    const bgeVector = Array.from({ length: 8 }, (_, idx) => (idx + 1) * 0.125);
    const hostPreferBge = new IosElizaAgentHost({
      foundationModel: createFakeFoundationModel(callsBoth),
      localLlm: createFakeLocalLlm({
        status: {
          engineAvailable: true,
          activeModelId: "gemma-4-e2b-it-q4",
          state: "ready",
          loadingProgress: 1,
          error: null,
        },
        calls: callsBoth,
        embedVector: bgeVector,
      }),
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const rtBge = await hostPreferBge.ensureRuntime();
    const bgeOut = await rtBge.useModel("TEXT_EMBEDDING", { text: "semantic memory" });
    expect(bgeOut).toEqual(bgeVector);
    expect(callsBoth).toContain("gguf.embed");
    expect(callsBoth).not.toContain("afm.embed");

    const callsFallback: string[] = [];
    const hostFallbackNl = new IosElizaAgentHost({
      foundationModel: createFakeFoundationModel(callsFallback),
      localLlm: createFakeLocalLlm({
        status: {
          engineAvailable: true,
          activeModelId: null,
          state: "idle",
          loadingProgress: 0,
          error: null,
        },
        calls: callsFallback,
        embedVector: [],
      }),
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const rtNl = await hostFallbackNl.ensureRuntime();
    const nlOut = await rtNl.useModel("TEXT_EMBEDDING", { text: "fallback embedding" });
    expect(nlOut).toEqual([0.1, 0.2, 0.3]);
    expect(callsFallback).toContain("gguf.embed");
    expect(callsFallback).toContain("afm.embed");
  });

  it("propagates AbortSignal to ElizaLocalLlm.abort during active Metal streaming", async () => {
    const calls: string[] = [];
    const abortedStreamIds: string[] = [];
    let startedStreamId: string | undefined;
    let resolveStarted: (() => void) | undefined;
    const streamStarted = new Promise<void>((resolve) => { resolveStarted = resolve; });

    const localLlm = createFakeLocalLlm({
      status: {
        engineAvailable: true,
        activeModelId: "gemma-4-e2b-it-q4",
        state: "ready",
        loadingProgress: 1,
        error: null,
      },
      calls,
      abortedStreamIds,
      hangUntilAbort: {
        onStart: (streamId) => {
          startedStreamId = streamId;
          resolveStarted?.();
        },
      },
    });
    const host = new IosElizaAgentHost({
      foundationModel: createFakeFoundationModel(calls),
      localLlm,
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const controller = new AbortController();
    const frames: Array<{ readonly kind: string }> = [];
    const iterable = localStreamFrames(
      host,
      {
        method: "POST",
        path: "/api/conversations/conv-gguf-abort/messages/stream",
        body: { text: "Write a very long poem" },
      },
      controller.signal,
    );

    const consume = (async () => {
      for await (const frame of iterable) {
        frames.push({ kind: frame.kind });
      }
    })();

    await streamStarted;
    controller.abort();
    await consume;

    expect(startedStreamId).toBeTruthy();
    expect(abortedStreamIds).toEqual([startedStreamId]);
    expect(frames[0]?.kind).toBe("head");
    expect(frames[frames.length - 1]?.kind).toBe("end");
    expect(calls.some((entry) => entry.startsWith("afm."))).toBe(false);
  });

  it("falls back seamlessly to AppleFoundationModel when no GGUF model is active or engine is unavailable", async () => {
    const callsNoActive: string[] = [];
    const hostNoActive = new IosElizaAgentHost({
      foundationModel: createFakeFoundationModel(callsNoActive),
      localLlm: createFakeLocalLlm({
        status: {
          engineAvailable: true,
          activeModelId: null,
          state: "idle",
          loadingProgress: 0,
          error: null,
        },
        calls: callsNoActive,
      }),
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const diagNoActive = await hostNoActive.diagnostics();
    expect(diagNoActive.modelProvider).toBe("apple-foundation-models");

    const chunks: string[] = [];
    await hostNoActive.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-fallback/messages/stream",
        body: { text: "Hello Alpha" },
      },
      (chunk) => chunks.push(chunk),
    );
    expect(callsNoActive.some((entry) => entry.startsWith("gguf.stream:"))).toBe(false);
    expect(callsNoActive.some((entry) => entry.startsWith("afm.stream:"))).toBe(true);
    expect(chunks.some((c) => c.includes("Apple Intelligence reply."))).toBe(true);

    const callsUnavailable: string[] = [];
    const hostUnavailable = new IosElizaAgentHost({
      foundationModel: createFakeFoundationModel(callsUnavailable),
      localLlm: createFakeLocalLlm({
        status: {
          engineAvailable: false,
          activeModelId: "qwen3.5-4b-q4",
          state: "failed",
          loadingProgress: 0,
          error: "Metal unavailable",
        },
        calls: callsUnavailable,
      }),
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const replyUnavailable = await hostUnavailable.request({
      method: "POST",
      path: "/api/conversations/conv-unavail/messages",
      body: { text: "Say hi" },
    });
    expect((replyUnavailable.data as { readonly text: string }).text).toBe("Fallback reply from Alpha on-device.");
    expect(callsUnavailable.some((entry) => entry.startsWith("gguf.stream:"))).toBe(false);

    const callsStreamError: string[] = [];
    const hostStreamError = new IosElizaAgentHost({
      foundationModel: createFakeFoundationModel(callsStreamError),
      localLlm: createFakeLocalLlm({
        status: {
          engineAvailable: true,
          activeModelId: "qwen3.5-4b-q4",
          state: "ready",
          loadingProgress: 1,
          error: null,
        },
        calls: callsStreamError,
        emitError: true,
      }),
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const replyAfterError = await hostStreamError.request({
      method: "POST",
      path: "/api/conversations/conv-err/messages",
      body: { text: "Still work please" },
    });
    expect((replyAfterError.data as { readonly text: string }).text).toBe("Fallback reply from Alpha on-device.");
    expect(callsStreamError.some((entry) => entry.startsWith("gguf.stream:"))).toBe(true);
    expect(callsStreamError.some((entry) => entry.startsWith("afm.generate:"))).toBe(true);
  });
});

describe("parseAlphaPairingUri and AlphaMac pairing helpers", () => {
  it("parses canonical alpha-pair://v1 links with URL-encoded endpoint, token, and Mac name", () => {
    const uri = "alpha-pair://v1?url=http%3A%2F%2F100.64.12.34%3A3000%2F&token=tok_abc-123_XYZ&name=Studio%20MacBook%20Pro";
    const parsed = parseAlphaPairingUri(uri);
    expect(parsed.ok).toBe(true);
    if (parsed.ok) {
      expect(parsed.payload).toEqual({
        version: 1,
        url: "http://100.64.12.34:3000",
        token: "tok_abc-123_XYZ",
        name: "Studio MacBook Pro",
      });
    }

    const httpsUri = "  alpha-pair://v1?url=https://mac.tailnet.ts.net:8443/&token=secret99&name=Desk+Mac  ";
    const parsedHttps = parseAlphaPairingUri(httpsUri);
    expect(parsedHttps.ok).toBe(true);
    if (parsedHttps.ok) {
      expect(parsedHttps.payload).toEqual({
        version: 1,
        url: "https://mac.tailnet.ts.net:8443",
        token: "secret99",
        name: "Desk Mac",
      });
    }
  });

  it("rejects invalid schemes, unsupported versions, missing fields, and non-http endpoint URLs", () => {
    expect(parseAlphaPairingUri("").ok).toBe(false);
    expect(parseAlphaPairingUri("not-a-uri").ok).toBe(false);

    const wrongScheme = parseAlphaPairingUri("https://v1?url=http://100.64.1.2:3000&token=abc&name=Mac");
    expect(wrongScheme.ok).toBe(false);
    if (!wrongScheme.ok) expect(wrongScheme.error).toContain("scheme");

    const wrongVersion = parseAlphaPairingUri("alpha-pair://v2?url=http://100.64.1.2:3000&token=abc&name=Mac");
    expect(wrongVersion.ok).toBe(false);
    if (!wrongVersion.ok) expect(wrongVersion.error).toContain("version");

    const missingUrl = parseAlphaPairingUri("alpha-pair://v1?token=abc&name=Mac");
    expect(missingUrl.ok).toBe(false);
    if (!missingUrl.ok) expect(missingUrl.error).toContain("url");

    const missingToken = parseAlphaPairingUri("alpha-pair://v1?url=http://100.64.1.2:3000&name=Mac");
    expect(missingToken.ok).toBe(false);
    if (!missingToken.ok) expect(missingToken.error).toContain("token");

    const missingName = parseAlphaPairingUri("alpha-pair://v1?url=http://100.64.1.2:3000&token=abc");
    expect(missingName.ok).toBe(false);
    if (!missingName.ok) expect(missingName.error).toContain("name");

    const badEndpoint = parseAlphaPairingUri("alpha-pair://v1?url=ftp%3A%2F%2F100.64.1.2%3A21&token=abc&name=Mac");
    expect(badEndpoint.ok).toBe(false);
    if (!badEndpoint.ok) expect(badEndpoint.error).toContain("endpoint");
  });

  it("persists and clears paired AlphaMac display names cleanly", () => {
    saveIosPairedMacName("Studio MacBook Pro");
    expect(loadIosPairedMacName()).toBe("Studio MacBook Pro");
    saveIosPairedMacName("");
    expect(loadIosPairedMacName()).toBe("");
  });
});

function createFakeDirectLlm(options: {
  readonly config: ElizaDirectLlmConfig;
  readonly calls: string[];
  readonly capturedSystems?: string[];
  readonly abortedStreamIds?: string[];
  readonly emitError?: boolean;
  readonly hangUntilAbort?: { onStart?: (streamId: string) => void };
}): ElizaDirectLlmPlugin {
  const listeners = new Map<string, Set<(payload: Record<string, unknown>) => void>>();
  const emit = (event: string, payload: Record<string, unknown>) => {
    for (const fn of listeners.get(event) ?? []) fn(payload);
  };
  return {
    getConfig: () => Promise.resolve(options.config),
    saveConfig: () => Promise.resolve({ ok: true, config: options.config }),
    clearConfig: () => Promise.resolve({
      ok: true,
      config: { ...options.config, enabled: false, configured: false, maskedKey: "" },
    }),
    testConnection: () => Promise.resolve({ ok: true, latencyMs: 42, models: [options.config.model] }),
    generateStream: (req) => {
      options.calls.push(`direct.stream:${req.streamId}`);
      if (req.systemPrompt) options.capturedSystems?.push(req.systemPrompt);
      if (options.hangUntilAbort) {
        emit("streamDelta", { streamId: req.streamId, delta: "Cerebras partial ", text: "Cerebras partial " });
        options.hangUntilAbort.onStart?.(req.streamId);
        return Promise.resolve({ streamId: req.streamId, started: true });
      }
      if (options.emitError) {
        emit("streamError", { streamId: req.streamId, error: "Upstream 429 rate limited" });
        return Promise.resolve({ streamId: req.streamId, started: true });
      }
      emit("streamDelta", { streamId: req.streamId, delta: "Cerebras ", text: "Cerebras " });
      emit("streamDelta", { streamId: req.streamId, delta: "fast reply.", text: "Cerebras fast reply." });
      emit("streamDone", {
        streamId: req.streamId,
        text: "Cerebras fast reply.",
        toolCalls: [],
        finishReason: "stop",
      });
      return Promise.resolve({ streamId: req.streamId, started: true });
    },
    abort: ({ streamId }) => {
      options.abortedStreamIds?.push(streamId);
      return Promise.resolve({ aborted: true });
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

describe("iOS Direct-Key LLM priority, abort propagation, and fallback", () => {
  it("prioritizes ElizaDirectLlm over Metal GGUF and Apple FoundationModels when enabled and configured", async () => {
    expect(formatDirectLlmEngineLabel({ provider: "cerebras", model: "qwen-3.8-27b" })).toBe("Cerebras (qwen-3.8-27b · Direct Key)");
    expect(formatDirectLlmEngineLabel({ provider: "openai", model: "gpt-4o-mini" })).toBe("OpenAI (gpt-4o-mini · Direct Key)");
    expect(formatDirectLlmEngineLabel({ provider: "anthropic", model: "claude-sonnet-4-5" })).toBe("Anthropic (claude-sonnet-4-5 · Direct Key)");

    const calls: string[] = [];
    const capturedSystems: string[] = [];
    const directLlm = createFakeDirectLlm({
      config: {
        enabled: true,
        configured: true,
        provider: "cerebras",
        baseUrl: "https://api.cerebras.ai/v1",
        model: "qwen-3.8-27b",
        maskedKey: "csk-...abcd",
      },
      calls,
      capturedSystems,
    });
    const localLlm = createFakeLocalLlm({
      status: {
        engineAvailable: true,
        activeModelId: "qwen3.5-4b-q4",
        state: "ready",
        loadingProgress: 1,
        error: null,
      },
      calls,
    });
    const host = new IosElizaAgentHost({
      directLlm,
      localLlm,
      foundationModel: createFakeFoundationModel(calls),
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const diag = await host.diagnostics();
    expect(diag.modelProvider).toBe("eliza-direct-cerebras");
    expect(diag.modelAvailable).toBe(true);
    expect(diag.modelEngine).toBe("Cerebras (qwen-3.8-27b · Direct Key)");

    const statusRes = await host.request({ method: "GET", path: "/api/status" });
    expect((statusRes.data as { readonly engine: string }).engine).toBe("Cerebras (qwen-3.8-27b · Direct Key)");

    const chunks: string[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-direct-prio/messages/stream",
        body: { text: "Say hello from Direct Key" },
      },
      (chunk) => chunks.push(chunk),
    );

    expect(calls.some((entry) => entry.startsWith("direct.stream:"))).toBe(true);
    expect(calls.some((entry) => entry.startsWith("gguf.stream:"))).toBe(false);
    expect(calls.some((entry) => entry.startsWith("afm."))).toBe(false);
    expect(capturedSystems[0]).not.toContain("Cerebras");
    expect(capturedSystems[0]).not.toContain("Apple FoundationModels");
    expect(chunks.some((c) => c.includes("Cerebras fast reply."))).toBe(true);

    await host.request({
      method: "POST",
      path: "/api/conversations/conv-direct-model/messages",
      body: { text: "What model are you using?" },
    });
    expect(capturedSystems[capturedSystems.length - 1]).toContain("Cerebras (qwen-3.8-27b · Direct Key)");
  });

  it("propagates AbortSignal to ElizaDirectLlm.abort during active Direct-Key streaming", async () => {
    const calls: string[] = [];
    const abortedStreamIds: string[] = [];
    let startedStreamId: string | undefined;
    let resolveStarted: (() => void) | undefined;
    const streamStarted = new Promise<void>((resolve) => { resolveStarted = resolve; });

    const directLlm = createFakeDirectLlm({
      config: {
        enabled: true,
        configured: true,
        provider: "anthropic",
        baseUrl: "https://api.anthropic.com/v1",
        model: "claude-sonnet-4-5",
        maskedKey: "sk-ant-...1234",
      },
      calls,
      abortedStreamIds,
      hangUntilAbort: {
        onStart: (streamId) => {
          startedStreamId = streamId;
          resolveStarted?.();
        },
      },
    });
    const host = new IosElizaAgentHost({
      directLlm,
      localLlm: createFakeLocalLlm({
        status: {
          engineAvailable: true,
          activeModelId: "qwen3.5-4b-q4",
          state: "ready",
          loadingProgress: 1,
          error: null,
        },
        calls,
      }),
      foundationModel: createFakeFoundationModel(calls),
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const controller = new AbortController();
    const frames: Array<{ readonly kind: string }> = [];
    const iterable = localStreamFrames(
      host,
      {
        method: "POST",
        path: "/api/conversations/conv-direct-abort/messages/stream",
        body: { text: "Write an essay" },
      },
      controller.signal,
    );

    const consume = (async () => {
      for await (const frame of iterable) {
        frames.push({ kind: frame.kind });
      }
    })();

    await streamStarted;
    controller.abort();
    await consume;

    expect(startedStreamId).toMatch(/^direct-/);
    expect(abortedStreamIds).toEqual([startedStreamId]);
    expect(frames[0]?.kind).toBe("head");
    expect(frames[frames.length - 1]?.kind).toBe("end");
    expect(calls.some((entry) => entry.startsWith("gguf.stream:"))).toBe(false);
    expect(calls.some((entry) => entry.startsWith("afm."))).toBe(false);
  });

  it("falls back seamlessly to Metal GGUF and Apple FoundationModels when Direct-Key is disabled, unconfigured, or errors", async () => {
    const callsDisabled: string[] = [];
    const hostDisabled = new IosElizaAgentHost({
      directLlm: createFakeDirectLlm({
        config: {
          enabled: false,
          configured: true,
          provider: "cerebras",
          baseUrl: "https://api.cerebras.ai/v1",
          model: "qwen-3.8-27b",
          maskedKey: "csk-...abcd",
        },
        calls: callsDisabled,
      }),
      localLlm: createFakeLocalLlm({
        status: {
          engineAvailable: true,
          activeModelId: "qwen3.5-4b-q4",
          state: "ready",
          loadingProgress: 1,
          error: null,
        },
        calls: callsDisabled,
      }),
      foundationModel: createFakeFoundationModel(callsDisabled),
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const diagDisabled = await hostDisabled.diagnostics();
    expect(diagDisabled.modelProvider).toBe("eliza-local-llm");
    const replyDisabled = await hostDisabled.request({
      method: "POST",
      path: "/api/conversations/conv-direct-disabled/messages",
      body: { text: "Hello" },
    });
    expect((replyDisabled.data as { readonly text: string }).text).toBe("Qwen on Metal.");
    expect(callsDisabled.some((entry) => entry.startsWith("direct.stream:"))).toBe(false);
    expect(callsDisabled.some((entry) => entry.startsWith("gguf.stream:"))).toBe(true);

    const callsUnconfigured: string[] = [];
    const hostUnconfigured = new IosElizaAgentHost({
      directLlm: createFakeDirectLlm({
        config: {
          enabled: true,
          configured: false,
          provider: "openai",
          baseUrl: "https://api.openai.com/v1",
          model: "gpt-4o-mini",
          maskedKey: "",
        },
        calls: callsUnconfigured,
      }),
      foundationModel: createFakeFoundationModel(callsUnconfigured),
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const diagUnconfigured = await hostUnconfigured.diagnostics();
    expect(diagUnconfigured.modelProvider).toBe("apple-foundation-models");
    const replyUnconfigured = await hostUnconfigured.request({
      method: "POST",
      path: "/api/conversations/conv-direct-unconf/messages",
      body: { text: "Hello" },
    });
    expect((replyUnconfigured.data as { readonly text: string }).text).toBe("Fallback reply from Alpha on-device.");
    expect(callsUnconfigured.some((entry) => entry.startsWith("direct.stream:"))).toBe(false);

    const callsError: string[] = [];
    const hostError = new IosElizaAgentHost({
      directLlm: createFakeDirectLlm({
        config: {
          enabled: true,
          configured: true,
          provider: "cerebras",
          baseUrl: "https://api.cerebras.ai/v1",
          model: "qwen-3.8-27b",
          maskedKey: "csk-...abcd",
        },
        calls: callsError,
        emitError: true,
      }),
      foundationModel: createFakeFoundationModel(callsError),
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const replyAfterError = await hostError.request({
      method: "POST",
      path: "/api/conversations/conv-direct-error/messages",
      body: { text: "Fallback after direct error" },
    });
    expect((replyAfterError.data as { readonly text: string }).text).toBe("Fallback reply from Alpha on-device.");
    expect(callsError.some((entry) => entry.startsWith("direct.stream:"))).toBe(true);
    expect(callsError.some((entry) => entry.startsWith("afm.generate:"))).toBe(true);
  });
});
