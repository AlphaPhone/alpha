// @vitest-environment happy-dom
// spec/app/voice/route.md, "Story: Choose where speech is processed"; spec/app/account/provider.md, "Story: See where my requests go"
import { Effect, Layer, ManagedRuntime } from "effect";
import * as KeyValueStore from "effect/persistence/KeyValueStore";
import { afterEach, describe, expect, it } from "vitest";
import {
  AI_MODE_KEY,
  LLM_MODE_KEY,
  VOICE_MODE_KEY,
  VoiceBridge,
  cancelLocalModelDownload,
  phoneVoiceBridge,
  readStoredLlmMode,
  readStoredVoiceMode,
  setVoiceMode,
  sharedStore,
  subscribeSharedPreferences,
  writeStoredLlmMode,
} from "../src/platform/index.vibe";
import { plugIn } from "./fakes/phone.ts";

const cleanups: Array<() => void> = [];

function installPhonePlugins(options: {
  readonly signedIn: boolean;
  readonly withNativePrefs: boolean;
  readonly initialPrefs?: ReadonlyArray<readonly [string, string]>;
  readonly beforeRead?: (key: string) => Promise<void> | undefined;
  readonly onWarm?: () => void;
}): { readonly prefs: Map<string, string> } {
  const prefs = new Map<string, string>(options.initialPrefs ?? []);
  const defs: Parameters<typeof plugIn>[0] = {
    ElizaSignIn: () => ({
      status: ({ environment }: { readonly environment: string }) => Promise.resolve({
        environment,
        methodsKnown: true,
        email: true,
        sms: true,
        google: true,
        googleMode: "browser",
        account: options.signedIn
          ? { signedIn: true, userId: "u-1", organizationId: "o-1", credentialId: "cred-cloud-1", keyExpiresAt: 4_102_444_800_000 }
          : { signedIn: false },
      }),
    }),
    AlphaVoiceCloud: () => ({
      localSpeechStatus: () => Promise.resolve({ ready: true, ttsReady: true }),
      liveCaptureStatus: () => Promise.resolve({ available: true, nativeTransport: true }),
      warmSpeechOutput: () => Promise.resolve({}),
    }),
    ElizaCloudSpeech: () => ({
      prewarmCloudSpeech: () => {
        options.onWarm?.();
        return Promise.resolve({});
      },
      cloudStreamTiming: () => Promise.resolve({}),
    }),
    ...(options.withNativePrefs ? {
      AlphaPreferences: (emit) => ({
        get: async ({ key }: { readonly key: string }) => {
          const reply = { found: prefs.has(key), value: prefs.get(key) ?? null };
          await options.beforeRead?.(key);
          return reply;
        },
        set: (args: { readonly key: string; readonly value: string }) => {
          prefs.set(args.key, args.value);
          emit("changed", { key: args.key, value: args.value });
          return Promise.resolve({ ok: true });
        },
        remove: (args: { readonly key: string }) => {
          prefs.delete(args.key);
          emit("changed", { key: args.key, value: null });
          return Promise.resolve({ ok: true });
        },
        snapshot: () => Promise.resolve({ values: Object.fromEntries(prefs.entries()) }),
      }),
    } : {}),
  };
  const unplug = plugIn(defs);
  cleanups.push(unplug);
  return { prefs };
}

afterEach(() => {
  for (const cleanup of cleanups.splice(0)) cleanup();
  localStorage.clear();
});

// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
it("confirms a model download cancellation only when the phone accepts that exact request", async () => {
  const modelId = "gemma-4-e2b-it-q4";
  let response: unknown;
  cleanups.push(plugIn({
    AlphaLocalLlm: () => ({
      cancelDownload: ({ modelId: requested }: { readonly modelId: string }) => {
        expect(requested).toBe(modelId);
        return Promise.resolve(response);
      },
    }),
  }));
  for (response of [undefined, { ok: false, modelId }, { ok: "true", modelId }, { ok: true }, { ok: true, modelId: "other" },
    { ok: true, modelId, cancelled: false }, { ok: true, modelId, cancelled: "true" }]) {
    expect(await Effect.runPromise(cancelLocalModelDownload(modelId))).toBe(false);
  }
  for (response of [{ ok: true, modelId }, { ok: true, modelId, cancelled: true }]) {
    expect(await Effect.runPromise(cancelLocalModelDownload(modelId))).toBe(true);
  }
});

const readVoiceAccount = Effect.flatMap(VoiceBridge, (v) => v.account());

// spec/app/voice/index.md, "The speech pipeline warms on startup, foreground return and account readiness without opening the microphone"
it.each(["voice mode", "account"])("retires a delayed speech preference read after the %s changes", async (change) => {
  const entered = Promise.withResolvers<void>();
  const release = Promise.withResolvers<void>();
  let held = false;
  let warms = 0;
  installPhonePlugins({
    signedIn: true,
    withNativePrefs: true,
    initialPrefs: [[VOICE_MODE_KEY, "cloud"]],
    beforeRead: (key) => {
      if (held || key !== VOICE_MODE_KEY) return;
      held = true;
      entered.resolve();
      return release.promise;
    },
    onWarm: () => { warms += 1; },
  });
  const runtime = ManagedRuntime.make(Layer.mergeAll(sharedStore(KeyValueStore.layerMemory), phoneVoiceBridge));
  try {
    const bridge = await runtime.runPromise(VoiceBridge);
    const warming = runtime.runPromise(bridge.prewarm(true));
    await entered.promise;
    if (change === "voice mode") await runtime.runPromise(setVoiceMode("local"));
    else await runtime.runPromise(bridge.forgetAccount());
    release.resolve();
    await warming;
    expect((await runtime.runPromise(readVoiceAccount)).kind).toBe(change === "voice mode" ? "signedOut" : "signedIn");
    expect(warms).toBe(0);
    if (change === "voice mode") await runtime.runPromise(setVoiceMode("cloud"));
    await runtime.runPromise(bridge.prewarm(true));
    await runtime.runPromise(Effect.yieldNow);
    expect(warms).toBe(1);
  } finally {
    release.resolve();
    await runtime.dispose();
  }
});

describe('Independent LLM and Voice local/cloud mode matrix across integrated and multi-app modes (spec/app/voice/route.md, "Story: Choose where speech is processed"; spec/app/account/provider.md, "Story: See where my requests go")', () => {
  // spec/app/voice/route.md, "Story: Choose where speech is processed"
  // spec/app/account/provider.md, "Story: See where my requests go"
  it.each([
    { surface: "integrated", withNativePrefs: false },
    { surface: "multi-app", withNativePrefs: true },
  ])("evaluates all 4 (llmMode, voiceMode) combinations independently in $surface mode", async ({ withNativePrefs }) => {
    installPhonePlugins({ signedIn: true, withNativePrefs });
    const runtime = ManagedRuntime.make(Layer.mergeAll(sharedStore(KeyValueStore.layerMemory), phoneVoiceBridge));
    const observed: { key: string | null; value: string | null }[] = [];
    const unsub = subscribeSharedPreferences((change) => { observed.push(change); });

    try {
      const matrix = [
        { llm: "local" as const, voice: "local" as const, expectedVoiceAccount: "signedOut" as const },
        { llm: "local" as const, voice: "cloud" as const, expectedVoiceAccount: "signedIn" as const },
        { llm: "cloud" as const, voice: "local" as const, expectedVoiceAccount: "signedOut" as const },
        { llm: "cloud" as const, voice: "cloud" as const, expectedVoiceAccount: "signedIn" as const },
      ];

      for (const combo of matrix) {
        await runtime.runPromise(writeStoredLlmMode(combo.llm));
        await runtime.runPromise(setVoiceMode(combo.voice));

        const readLlm = await runtime.runPromise(readStoredLlmMode());
        const readVoice = await runtime.runPromise(readStoredVoiceMode());
        const voiceAccount = await runtime.runPromise(readVoiceAccount);

        expect(readLlm).toBe(combo.llm);
        expect(readVoice).toBe(combo.voice);
        expect(voiceAccount.kind).toBe(combo.expectedVoiceAccount);
      }

      expect(observed.some((entry) => entry.key === LLM_MODE_KEY)).toBe(true);
      expect(observed.some((entry) => entry.key === VOICE_MODE_KEY)).toBe(true);
    } finally {
      unsub();
      await runtime.dispose();
    }
  });

  // spec/app/voice/route.md, "The owner's own key with a voice is used first, then Cloud when signed in and not limited, otherwise this phone"
  it("falls back to on-device Paradee voice when voiceMode=cloud while signed out, and honors stored alpha.aiMode fallback", async () => {
    installPhonePlugins({
      signedIn: false,
      withNativePrefs: true,
      initialPrefs: [[AI_MODE_KEY, "local"]],
    });
    const runtime = ManagedRuntime.make(Layer.mergeAll(sharedStore(KeyValueStore.layerMemory), phoneVoiceBridge));
    try {
      expect(await runtime.runPromise(readStoredLlmMode())).toBe("local");
      expect(await runtime.runPromise(readStoredVoiceMode())).toBe("local");
      expect((await runtime.runPromise(readVoiceAccount)).kind).toBe("signedOut");

      await runtime.runPromise(setVoiceMode("cloud"));
      expect(await runtime.runPromise(readStoredLlmMode())).toBe("local");
      expect(await runtime.runPromise(readStoredVoiceMode())).toBe("cloud");
      expect((await runtime.runPromise(readVoiceAccount)).kind).toBe("signedOut");
    } finally {
      await runtime.dispose();
    }
  });
});
