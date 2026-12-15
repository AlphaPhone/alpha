// spec/app/account/provider.md, "Story: See where my requests go"; spec/app/account/provider.md, "Story: Use my own key"; spec/app/account/provider.md, "Story: Choose Cloud or my key"
import { Banner, Button, Card, CardTitle, cn, ConfirmDialog, Input, Label, ListGroup, ListRow, Progress, StatusDot } from "@repo/ui";
import { Check, ChevronDown, ChevronRight, Cpu, HardDrive, Play, QrCode, Trash2, Volume2 } from "lucide-react";
import { Schema } from "effect";
import { type ReactNode, useMemo, useState, useSyncExternalStore } from "react";
import { shows, type Kind, type Mode, type Offer, type Trouble } from "../../gen/app__account__provider.ts";
import { useMachine as useProvider } from "../../gen/app__account__provider.react.ts";
import { Schemas as ProviderSchemas } from "../../gen/app__account__provider.effect.vibe";
import { useMachine as useSession } from "../../gen/app__account__session.react.ts";
import { useMachine as useSignIn } from "../../gen/app__account__signIn.react.ts";
import {
  getIosDirectLlmBridge,
  getIosDirectVoiceBridge,
  getIosLocalLlmBridge,
  getIosLocalVoiceBridge,
  hasIosDirectLlmBridge,
  hasIosDirectVoiceBridge,
  hasIosLocalVoiceBridge,
  hasIosQrScannerBridge,
  insufficientLocalModelRam,
  isIOS,
  loadIosAgentHostConfig,
  loadIosPairedMacName,
  nativeReadingAvailable,
  parseAlphaPairingUri,
  PINNED_LOCAL_MODELS,
  readIosAgentHostConfig,
  registered,
  saveIosPairedMacName,
  scanAlphaPairingQr,
  testIosRemoteAgentHost,
  updateIosAgentHostConfig,
  type AiMode,
  type ElizaDirectLlmConfig,
  type ElizaDirectLlmProvider,
  type ElizaDirectVoiceConfig,
  type ElizaDirectVoiceSaveOptions,
  type ElizaLocalLlmCatalogResponse,
  type ElizaLocalLlmModelEntry,
  type ElizaLocalLlmStatusResponse,
  type ElizaLocalVoiceDownloadProgressEvent,
  type ElizaLocalVoicePresetEntry,
  type ElizaLocalVoiceStatus,
  type IosAgentHostConfig,
  type LocalLlmModel,
} from "../platform/index.vibe";
import { untimed } from "../runtime/index.vibe";
import { useTimed } from "../runtime/ui.tsx";
import { AccountShelf } from "./bridge.vibe";
import {
  type AccountRuntime,
  type LocalLlmController,
  setAccountAiMode,
  setAccountVoiceMode,
  useAccountShelf,
  useLocalLlmCatalog,
} from "./useAccount.ts";

const troubleText: Partial<Record<Trouble, string>> = {
  KeyRefused: "API key refused",
  KeyUnchecked: "Couldn’t verify key",
  CheckWithdrawn: "Key check cancelled",
  NotUsed: "Couldn’t save key",
  NotSelected: "Couldn’t switch provider",
  NotRemoved: "Couldn’t remove key",
  Interrupted: "Provider change interrupted",
  Unconfirmed: "Rechecking provider…",
};

function offerDescription(offer: Offer): string {
  if (offer === "SaveText") return "Keep your current language model. If you select this key later, Cerebras receives your key, message, conversation and the context you allow.";
  const details = shows(offer);
  if (details.recipient === "AlphaCloud") return "Alpha Cloud receives your message, conversation and the context you allow.";
  if (details.recipient === "Cerebras") return "Cerebras receives your key, message, conversation and the context you allow.";
  if (details.recipient === "VoiceProvider") return "Save the checked Cartesia key on this phone. Saving it leaves your Voice setting unchanged and sends no audio or text to Cartesia.";
  return "No AI provider selected.";
}

function formatGigabytes(bytes: number): string {
  if (bytes <= 0) return "0 MB";
  const gb = bytes / (1024 * 1024 * 1024);
  if (gb >= 1) return `${gb.toFixed(2)} GB`;
  return `${Math.round(bytes / (1024 * 1024))} MB`;
}

function fitBadge(model: LocalLlmModel, blocked: boolean): { readonly status: "ok" | "warn" | "off"; readonly label: string } {
  if (blocked) return { status: "off", label: "Needs more RAM" };
  if (model.active) return { status: "ok", label: "Active" };
  if (model.installPhase === "downloading") return { status: "warn", label: `${model.downloadProgress ?? 0}%` };
  if (model.installPhase === "verifying") return { status: "warn", label: "Verifying" };
  if (model.downloaded) return { status: "ok", label: "Ready" };
  if (model.fit === "tight") return { status: "warn", label: "Tight RAM" };
  return { status: "ok", label: "Fits" };
}

interface IosLocalLlmStoreState {
  readonly catalog: ElizaLocalLlmCatalogResponse | undefined;
  readonly status: ElizaLocalLlmStatusResponse | undefined;
  readonly loading: boolean;
  readonly busyModelId: string | undefined;
  readonly notice: { readonly variant: "info" | "warn" | "destructive"; readonly text: string } | undefined;
}

const initialIosLocalLlmState: IosLocalLlmStoreState = {
  catalog: undefined,
  status: undefined,
  loading: false,
  busyModelId: undefined,
  notice: undefined,
};

/**
 * The subscribers of a store kept from a native bridge, and the bridge's progress listener held while any subscribe:
 * the first subscriber attaches it and hydrates, the last removes it and resets.
 */
function bridgeSubscription(
  listeners: Set<() => void>,
  attach: () => Promise<{ remove(): Promise<void> }> | undefined,
  hydrate: () => void,
  reset: () => void,
): (listener: () => void) => () => void {
  let hydrated = false;
  let progressHandle: { remove(): Promise<void> } | undefined;
  const attachListener = () => {
    if (progressHandle) return;
    void attach()?.then((handle) => {
      if (listeners.size === 0) {
        void handle.remove().catch(() => undefined);
      } else {
        progressHandle = handle;
      }
    }).catch(() => undefined);
  };
  const detachListener = () => {
    const handle = progressHandle;
    progressHandle = undefined;
    void handle?.remove().catch(() => undefined);
  };
  return (listener) => {
    listeners.add(listener);
    if (listeners.size === 1) {
      attachListener();
      if (!hydrated) {
        hydrated = true;
        hydrate();
      }
    }
    return () => {
      listeners.delete(listener);
      if (listeners.size === 0) {
        detachListener();
        hydrated = false;
        reset();
      }
    };
  };
}

function createIosLocalLlmStore() {
  const listeners = new Set<() => void>();
  let state: IosLocalLlmStoreState = initialIosLocalLlmState;

  const setState = (next: IosLocalLlmStoreState) => {
    state = next;
    for (const listener of listeners) listener();
  };

  const refresh = (notifyLoading = true) => {
    const bridge = getIosLocalLlmBridge();
    if (!bridge) return;
    if (notifyLoading) {
      setState({ ...state, loading: true });
    } else {
      state = { ...state, loading: true };
    }
    void Promise.all([
      bridge.getCatalog().catch(() => undefined),
      bridge.getStatus().catch(() => undefined),
    ]).then(([catalog, status]) => {
      if (listeners.size === 0) return;
      setState({
        ...state,
        ...(catalog !== undefined ? { catalog } : {}),
        ...(status !== undefined ? { status } : {}),
        loading: false,
      });
    });
  };

  const attachProgress = () => getIosLocalLlmBridge()?.addListener("downloadProgress", (raw) => {
    const modelId = typeof raw.modelId === "string" ? raw.modelId : "";
    if (!modelId) return;
    const downloadedBytes = typeof raw.downloadedBytes === "number" && Number.isFinite(raw.downloadedBytes) ? raw.downloadedBytes : 0;
    const totalBytes = typeof raw.totalBytes === "number" && Number.isFinite(raw.totalBytes) ? raw.totalBytes : 0;
    const rawProgress = typeof raw.progress === "number" && Number.isFinite(raw.progress) ? raw.progress : 0;
    const phase = typeof raw.phase === "string" ? raw.phase : "downloading";
    const errorText = typeof raw.error === "string" && raw.error.trim() !== "" ? raw.error : null;

    if (state.catalog) {
      const nextModels: ElizaLocalLlmModelEntry[] = state.catalog.models.map((model) => {
        if (model.id !== modelId) return model;
        const nextState: ElizaLocalLlmModelEntry["state"] = phase === "verifying"
          ? "verifying"
          : phase === "completed" || phase === "installed"
            ? "downloaded"
            : phase === "failed"
              ? "failed"
              : phase === "cancelled"
                ? "cancelled"
                : "downloading";
        return {
          ...model,
          state: nextState,
          downloadedBytes: totalBytes > 0 && nextState === "downloaded" ? totalBytes : downloadedBytes,
          progress: nextState === "downloaded" ? 1 : rawProgress,
          error: errorText,
        };
      });
      setState({
        ...state,
        catalog: { ...state.catalog, models: nextModels },
        ...(errorText ? { notice: { variant: "destructive", text: errorText } } : {}),
      });
    }
    if (phase === "completed" || phase === "installed" || phase === "failed" || phase === "cancelled") {
      refresh();
    }
  });

  return {
    subscribe: bridgeSubscription(listeners, attachProgress, () => refresh(false), () => {
      state = initialIosLocalLlmState;
    }),
    snapshot: (): IosLocalLlmStoreState => state,
    refresh,
    dismissNotice: (): void => {
      setState({ ...state, notice: undefined });
    },
    download: async (modelId: string): Promise<void> => {
      const bridge = getIosLocalLlmBridge();
      if (!bridge) return;
      setState({ ...state, busyModelId: modelId, notice: undefined });
      try {
        const res = await bridge.downloadModel({ modelId });
        if (!res.ok) {
          setState({
            ...state,
            busyModelId: undefined,
            notice: { variant: "destructive", text: res.error ?? "Couldn’t start model download." },
          });
          return;
        }
        setState({ ...state, busyModelId: undefined });
        refresh();
      } catch (cause) {
        setState({ ...state, busyModelId: undefined, notice: failureNotice(cause) });
      }
    },
    cancelDownload: async (modelId: string): Promise<void> => {
      const bridge = getIosLocalLlmBridge();
      if (!bridge) return;
      setState({ ...state, busyModelId: modelId, notice: undefined });
      try {
        await bridge.cancelDownload({ modelId });
      } finally {
        setState({ ...state, busyModelId: undefined });
        refresh();
      }
    },
    activate: async (modelId: string, displayName: string): Promise<boolean> => {
      const bridge = getIosLocalLlmBridge();
      if (!bridge) return false;
      setState({ ...state, busyModelId: modelId, notice: undefined });
      try {
        await bridge.activateModel({ modelId });
        setState({ ...state, busyModelId: undefined, notice: undefined });
        refresh();
        return true;
      } catch (cause) {
        setState({
          ...state,
          busyModelId: undefined,
          notice: { variant: "destructive", text: cause instanceof Error ? cause.message : `Couldn’t load ${displayName}.` },
        });
        refresh();
        return false;
      }
    },
    unload: async (): Promise<void> => {
      const bridge = getIosLocalLlmBridge();
      if (!bridge) return;
      const activeId = state.status?.activeModelId ?? state.catalog?.activeModelId ?? undefined;
      setState({ ...state, busyModelId: activeId, notice: undefined });
      try {
        await bridge.unloadModel({ role: "chat" });
        setState({ ...state, busyModelId: undefined, notice: undefined });
      } finally {
        refresh();
      }
    },
    unloadEmbedding: async (): Promise<void> => {
      const bridge = getIosLocalLlmBridge();
      if (!bridge) return;
      const activeEmbedId = state.status?.activeEmbeddingModelId ?? state.catalog?.activeEmbeddingModelId ?? undefined;
      setState({ ...state, busyModelId: activeEmbedId, notice: undefined });
      try {
        if (typeof bridge.unloadEmbedding === "function") {
          await bridge.unloadEmbedding();
        } else {
          await bridge.unloadModel({ role: "embedding" });
        }
        setState({ ...state, busyModelId: undefined, notice: undefined });
      } finally {
        refresh();
      }
    },
    deleteModel: async (modelId: string): Promise<void> => {
      const bridge = getIosLocalLlmBridge();
      if (!bridge) return;
      setState({ ...state, busyModelId: modelId, notice: undefined });
      try {
        await bridge.deleteModel({ modelId });
        setState({ ...state, busyModelId: undefined, notice: undefined });
      } catch (cause) {
        setState({ ...state, busyModelId: undefined, notice: failureNotice(cause) });
      } finally {
        refresh();
      }
    },
  };
}

const iosLocalLlmStore = createIosLocalLlmStore();

interface DirectLlmPreset {
  readonly id: ElizaDirectLlmProvider;
  readonly label: string;
  readonly baseUrl: string;
  readonly defaultModel: string;
  readonly suggestedModels: readonly string[];
  readonly keyPlaceholder: string;
}

const DIRECT_LLM_PRESETS: Readonly<Record<ElizaDirectLlmProvider, DirectLlmPreset>> = {
  cerebras: {
    id: "cerebras",
    label: "Cerebras",
    baseUrl: "https://api.cerebras.ai/v1",
    defaultModel: "qwen-3.8-27b",
    suggestedModels: ["qwen-3.8-27b", "inkling-2-small", "gemma-4-31b", "gpt-oss-120b"],
    keyPlaceholder: "csk-...",
  },
  openai: {
    id: "openai",
    label: "OpenAI",
    baseUrl: "https://api.openai.com/v1",
    defaultModel: "gpt-4o-mini",
    suggestedModels: ["gpt-4o-mini", "gpt-4o", "gpt-5-mini"],
    keyPlaceholder: "sk-...",
  },
  openrouter: {
    id: "openrouter",
    label: "OpenRouter",
    baseUrl: "https://openrouter.ai/api/v1",
    defaultModel: "openai/gpt-4o-mini",
    suggestedModels: ["openai/gpt-4o-mini", "anthropic/claude-sonnet-4.5"],
    keyPlaceholder: "sk-or-...",
  },
  anthropic: {
    id: "anthropic",
    label: "Anthropic",
    baseUrl: "https://api.anthropic.com/v1",
    defaultModel: "claude-sonnet-4-5",
    suggestedModels: ["claude-sonnet-4-5", "claude-haiku-4-5"],
    keyPlaceholder: "sk-ant-...",
  },
  custom: {
    id: "custom",
    label: "Custom",
    baseUrl: "",
    defaultModel: "",
    suggestedModels: [],
    keyPlaceholder: "API key",
  },
};

const DIRECT_LLM_PROVIDER_ORDER: readonly ElizaDirectLlmProvider[] = [
  "cerebras",
  "openai",
  "openrouter",
  "anthropic",
  "custom",
];

const DEFAULT_CARTESIA_MODEL_ID = "sonic-3.5";
const CARTESIA_MODEL_PRESETS: readonly string[] = ["sonic-3.5", "sonic-3.6", "sonic-3"];
const DEFAULT_CARTESIA_VOICE_ID = "db6b0ed5-d5d3-463d-ae85-518a07d3c2b4";

const DEFAULT_OPENAI_TTS_MODEL_ID = "gpt-4o-mini-tts";
const DEFAULT_OPENAI_TTS_VOICE_ID = "coral";
const OPENAI_TTS_VOICES: readonly string[] = ["coral", "marin", "alloy", "nova"];

const DEFAULT_LOCAL_NEURAL_VOICE_ID = "af_heart";
const DEFAULT_LOCAL_NEURAL_BUNDLE_MB = 161;
const LOCAL_NEURAL_VOICES: ReadonlyArray<{ readonly id: string; readonly label: string }> = [
  { id: "af_heart", label: "Heart" },
  { id: "af_bella", label: "Bella" },
  { id: "af_sarah", label: "Sarah" },
  { id: "af_sky", label: "Sky" },
  { id: "am_puck", label: "Puck" },
  { id: "am_michael", label: "Michael" },
  { id: "am_adam", label: "Adam" },
];

type IosVoiceEngineTab = "local_neural" | "apple" | "cartesia" | "openai";

const IOS_VOICE_SEGMENTS: ReadonlyArray<{ readonly id: IosVoiceEngineTab; readonly label: string }> = [
  { id: "local_neural", label: "Neural" },
  { id: "apple", label: "Apple" },
  { id: "cartesia", label: "Cartesia" },
  { id: "openai", label: "OpenAI" },
];

function shortLocalVoiceLabel(voiceId: string, voices?: ReadonlyArray<ElizaLocalVoicePresetEntry>): string {
  const lower = voiceId.trim().toLowerCase();
  const known = LOCAL_NEURAL_VOICES.find((voice) => voice.id === lower);
  if (known) return known.label;
  const fromStatus = voices?.find((voice) => voice.id.toLowerCase() === lower);
  if (fromStatus) {
    const stripped = fromStatus.label.replace(/\s*\([^)]*\)\s*/g, "").trim();
    if (stripped !== "") return stripped;
  }
  return "Heart";
}

interface DirectKeyNotice {
  readonly variant: "info" | "warn" | "destructive";
  readonly text: string;
}

/** What a native bridge call that threw tells the owner. */
function failureNotice(cause: unknown): DirectKeyNotice {
  return { variant: "destructive", text: cause instanceof Error ? cause.message : String(cause) };
}

interface DirectLlmTestResult {
  readonly ok: boolean;
  readonly latencyMs?: number;
  readonly models?: readonly string[];
  readonly error?: string;
}

interface IosDirectKeyStoreState {
  readonly llmConfig: ElizaDirectLlmConfig | undefined;
  readonly voiceConfig: ElizaDirectVoiceConfig | undefined;
  readonly llmLoading: boolean;
  readonly voiceLoading: boolean;
  readonly llmBusy: boolean;
  readonly testingLlm: boolean;
  readonly voiceBusy: boolean;
  readonly llmNotice: DirectKeyNotice | undefined;
  readonly voiceNotice: DirectKeyNotice | undefined;
  readonly lastTestResult: DirectLlmTestResult | undefined;
}

const initialIosDirectKeyState: IosDirectKeyStoreState = {
  llmConfig: undefined,
  voiceConfig: undefined,
  llmLoading: false,
  voiceLoading: false,
  llmBusy: false,
  testingLlm: false,
  voiceBusy: false,
  llmNotice: undefined,
  voiceNotice: undefined,
  lastTestResult: undefined,
};

function createIosDirectKeyStore() {
  const listeners = new Set<() => void>();
  const changedLlm = new Set<() => void>();
  let state: IosDirectKeyStoreState = initialIosDirectKeyState;
  let hydrated = false;

  const setState = (next: IosDirectKeyStoreState) => {
    const changed = state.llmConfig !== next.llmConfig;
    state = next;
    if (changed) for (const read of changedLlm) read();
    for (const listener of listeners) listener();
  };

  const llmSettled = (llmConfig: ElizaDirectLlmConfig): true => {
    setState({ ...state, llmBusy: false, llmConfig, llmNotice: undefined });
    return true;
  };
  const llmFailed = (cause: unknown): false => {
    setState({ ...state, llmBusy: false, llmNotice: failureNotice(cause) });
    return false;
  };

  const refresh = (notifyLoading = true) => {
    const llmBridge = getIosDirectLlmBridge();
    const voiceBridge = getIosDirectVoiceBridge();
    if (!llmBridge && !voiceBridge) return;
    const nextLoadingState: IosDirectKeyStoreState = {
      ...state,
      llmLoading: Boolean(llmBridge),
      voiceLoading: Boolean(voiceBridge),
    };
    if (notifyLoading) {
      setState(nextLoadingState);
    } else {
      state = nextLoadingState;
    }
    void Promise.all([
      llmBridge ? llmBridge.getConfig().catch(() => undefined) : Promise.resolve(undefined),
      voiceBridge ? voiceBridge.getVoiceConfig().catch(() => undefined) : Promise.resolve(undefined),
    ]).then(([llmConfig, voiceConfig]) => {
      if (listeners.size === 0) return;
      setState({
        ...state,
        ...(llmConfig !== undefined ? { llmConfig } : {}),
        ...(voiceConfig !== undefined ? { voiceConfig } : {}),
        llmLoading: false,
        voiceLoading: false,
      });
    });
  };

  return {
    subscribe: (listener: () => void): (() => void) => {
      listeners.add(listener);
      if (listeners.size === 1 && !hydrated) {
        hydrated = true;
        refresh(false);
      }
      return () => {
        listeners.delete(listener);
        if (listeners.size === 0) {
          hydrated = false;
          state = initialIosDirectKeyState;
        }
      };
    },
    observeLlm: (read: () => void) => {
      changedLlm.add(read);
      return () => { changedLlm.delete(read); };
    },
    snapshot: (): IosDirectKeyStoreState => state,
    refresh,
    dismissLlmNotice: (): void => {
      setState({ ...state, llmNotice: undefined });
    },
    dismissVoiceNotice: (): void => {
      setState({ ...state, voiceNotice: undefined });
    },
    saveLlmConfig: async (options: {
      readonly enabled?: boolean;
      readonly provider?: string;
      readonly baseUrl?: string;
      readonly model?: string;
      readonly apiKey?: string;
      readonly clearKey?: boolean;
    }): Promise<boolean> => {
      const bridge = getIosDirectLlmBridge();
      if (!bridge) return false;
      setState({ ...state, llmBusy: true, llmNotice: undefined });
      try {
        const res = await bridge.saveConfig(options);
        if (!res.ok) {
          setState({
            ...state,
            llmBusy: false,
            llmConfig: res.config,
            llmNotice: { variant: "destructive", text: res.error ?? "Couldn’t save API key." },
          });
          return false;
        }
        return llmSettled(res.config);
      } catch (cause) {
        return llmFailed(cause);
      }
    },
    clearLlmConfig: async (): Promise<boolean> => {
      const bridge = getIosDirectLlmBridge();
      if (!bridge) return false;
      setState({ ...state, llmBusy: true, llmNotice: undefined, lastTestResult: undefined });
      try {
        const res = await bridge.clearConfig();
        return llmSettled(res.config);
      } catch (cause) {
        return llmFailed(cause);
      }
    },
    testLlmConnection: async (options: {
      readonly provider?: string;
      readonly baseUrl?: string;
      readonly model?: string;
      readonly apiKey?: string;
    }): Promise<void> => {
      const bridge = getIosDirectLlmBridge();
      if (!bridge) return;
      setState({ ...state, testingLlm: true, llmNotice: undefined });
      try {
        const res = await bridge.testConnection(options);
        setState({
          ...state,
          testingLlm: false,
          lastTestResult: res,
          llmNotice: res.ok ? undefined : { variant: "destructive", text: res.error ?? "Connection test failed." },
        });
      } catch (cause) {
        const message = cause instanceof Error ? cause.message : String(cause);
        setState({
          ...state,
          testingLlm: false,
          lastTestResult: { ok: false, error: message },
          llmNotice: { variant: "destructive", text: message },
        });
      }
    },
    syncVoiceConfig: (voiceConfig: ElizaDirectVoiceConfig): void => {
      setState({ ...state, voiceConfig, voiceLoading: false });
    },
    saveVoiceConfig: async (options: ElizaDirectVoiceSaveOptions): Promise<boolean> => {
      const bridge = getIosDirectVoiceBridge();
      if (!bridge) return false;
      setState({ ...state, voiceBusy: true, voiceNotice: undefined });
      try {
        const res = await bridge.saveVoiceConfig(options);
        if (!res.ok) {
          setState({
            ...state,
            voiceBusy: false,
            voiceConfig: res.config,
            voiceNotice: { variant: "destructive", text: res.error ?? "Couldn’t save voice settings." },
          });
          return false;
        }
        setState({
          ...state,
          voiceBusy: false,
          voiceConfig: res.config,
          voiceNotice: undefined,
        });
        return true;
      } catch (cause) {
        setState({ ...state, voiceBusy: false, voiceNotice: failureNotice(cause) });
        return false;
      }
    },
  };
}

const iosDirectKeyStore = createIosDirectKeyStore();

/** Takes the voice settings a local voice reply carries, or reads them again where it carries none. */
function syncVoiceConfigFrom(reply: { readonly config?: Parameters<typeof iosDirectKeyStore.syncVoiceConfig>[0] }): void {
  if (reply.config) iosDirectKeyStore.syncVoiceConfig(reply.config);
  else iosDirectKeyStore.refresh(false);
}

interface IosLocalVoiceStoreState {
  readonly status: ElizaLocalVoiceStatus | undefined;
  readonly loading: boolean;
  readonly busy: boolean;
  readonly selectingVoiceId: string | undefined;
  readonly previewingVoiceId: string | undefined;
  readonly notice: DirectKeyNotice | undefined;
}

const initialIosLocalVoiceState: IosLocalVoiceStoreState = {
  status: undefined,
  loading: false,
  busy: false,
  selectingVoiceId: undefined,
  previewingVoiceId: undefined,
  notice: undefined,
};

function makeOptimisticLocalVoiceStatus(
  current: ElizaLocalVoiceStatus | undefined,
  voiceId: string,
): ElizaLocalVoiceStatus {
  if (current) {
    return { ...current, downloading: true, statusText: "Preparing neural voice pack…" };
  }
  return {
    available: true,
    installed: false,
    downloading: true,
    progress: 0,
    statusText: "Preparing neural voice pack…",
    activeEngine: "none",
    activeVoiceId: voiceId,
    voices: [],
    sileroVadInstalled: false,
    totalInstalledBytes: 0,
    bundleSizeBytes: DEFAULT_LOCAL_NEURAL_BUNDLE_MB * 1024 * 1024,
  };
}

function reduceLocalVoiceProgress(
  state: IosLocalVoiceStoreState,
  raw: ElizaLocalVoiceDownloadProgressEvent,
): { readonly nextState: IosLocalVoiceStoreState; readonly isTerminal: boolean } {
  const phase = typeof raw.phase === "string"
    ? raw.phase
    : typeof raw.state === "string"
      ? raw.state
      : "downloading";
  const progressVal = typeof raw.progress === "number" && Number.isFinite(raw.progress)
    ? Math.max(0, Math.min(1, raw.progress))
    : typeof raw.percent === "number" && Number.isFinite(raw.percent)
      ? Math.max(0, Math.min(1, raw.percent / 100))
      : (state.status?.progress ?? 0);
  const statusText = typeof raw.statusText === "string" && raw.statusText.trim() !== ""
    ? raw.statusText
    : (state.status?.statusText ?? "Downloading neural voice…");
  const errorText = typeof raw.error === "string" && raw.error.trim() !== "" ? raw.error : undefined;
  const isTerminal = phase === "completed" || phase === "cancelled" || phase === "failed";

  if (raw.status) {
    return {
      isTerminal,
      nextState: {
        ...state,
        status: raw.status,
        busy: false,
        ...(errorText ? { notice: { variant: "destructive", text: errorText } } : {}),
      },
    };
  }

  const baseStatus: ElizaLocalVoiceStatus = state.status ?? {
    available: true,
    installed: false,
    downloading: !isTerminal,
    progress: progressVal,
    statusText,
    activeEngine: phase === "completed" ? "kokoro" : "none",
    activeVoiceId: DEFAULT_LOCAL_NEURAL_VOICE_ID,
    voices: [],
    sileroVadInstalled: phase === "completed",
    totalInstalledBytes: 0,
    bundleSizeBytes: DEFAULT_LOCAL_NEURAL_BUNDLE_MB * 1024 * 1024,
  };
  return {
    isTerminal,
    nextState: {
      ...state,
      status: {
        ...baseStatus,
        installed: phase === "completed" ? true : baseStatus.installed,
        downloading: !isTerminal,
        progress: phase === "completed" ? 1 : progressVal,
        statusText,
      },
      ...(errorText ? { notice: { variant: "destructive", text: errorText } } : {}),
    },
  };
}

function createIosLocalVoiceStore() {
  const listeners = new Set<() => void>();
  let state: IosLocalVoiceStoreState = initialIosLocalVoiceState;

  const setState = (next: IosLocalVoiceStoreState) => {
    state = next;
    for (const listener of listeners) listener();
  };

  const refused = (
    res: { readonly status?: ElizaLocalVoiceStatus; readonly error?: string },
    settled: Partial<IosLocalVoiceStoreState>,
    fallback: string,
  ): false => {
    setState({ ...state, ...(res.status ? { status: res.status } : {}), ...settled, notice: { variant: "destructive", text: res.error ?? fallback } });
    return false;
  };

  const refresh = (notifyLoading = true) => {
    const bridge = getIosLocalVoiceBridge();
    if (!bridge) return;
    if (notifyLoading) {
      setState({ ...state, loading: true });
    } else {
      state = { ...state, loading: true };
    }
    void bridge.getLocalVoiceStatus().then((status) => {
      if (listeners.size === 0) return;
      setState({ ...state, status, loading: false });
    }, () => {
      if (listeners.size === 0) return;
      setState({ ...state, loading: false });
    });
  };

  const attachProgress = () => getIosLocalVoiceBridge()?.addListener("localVoiceDownloadProgress", (raw) => {
    if (raw.voiceConfig) {
      iosDirectKeyStore.syncVoiceConfig(raw.voiceConfig);
    }
    const { nextState, isTerminal } = reduceLocalVoiceProgress(state, raw);
    setState(nextState);
    if (isTerminal) {
      refresh(false);
      iosDirectKeyStore.refresh(false);
    }
  });

  return {
    subscribe: bridgeSubscription(listeners, attachProgress, () => refresh(false), () => {
      state = initialIosLocalVoiceState;
    }),
    snapshot: (): IosLocalVoiceStoreState => state,
    refresh,
    dismissNotice: (): void => {
      setState({ ...state, notice: undefined });
    },
    download: async (voiceId = DEFAULT_LOCAL_NEURAL_VOICE_ID): Promise<boolean> => {
      const bridge = getIosLocalVoiceBridge();
      if (!bridge) return false;
      setState({ ...state, status: makeOptimisticLocalVoiceStatus(state.status, voiceId), busy: true, notice: undefined });
      try {
        const res = await bridge.downloadLocalVoice({ voiceId });
        if (!res.ok) {
          return refused(res, { busy: false }, "Couldn’t start neural voice download.");
        }
        setState({
          ...state,
          ...(res.status ? { status: { ...res.status, downloading: !res.status.installed } } : {}),
          busy: false,
        });
        return true;
      } catch (cause) {
        setState({ ...state, busy: false, notice: failureNotice(cause) });
        refresh(false);
        return false;
      }
    },
    cancelDownload: async (): Promise<void> => {
      const bridge = getIosLocalVoiceBridge();
      if (!bridge) return;
      setState({ ...state, busy: true, notice: undefined });
      try {
        const res = await bridge.cancelLocalVoiceDownload();
        setState({ ...state, ...(res.status ? { status: res.status } : {}), busy: false });
      } catch (cause) {
        setState({ ...state, busy: false, notice: failureNotice(cause) });
      } finally {
        refresh(false);
      }
    },
    selectVoice: async (voiceId: string): Promise<boolean> => {
      const bridge = getIosLocalVoiceBridge();
      if (!bridge) return false;
      setState({ ...state, selectingVoiceId: voiceId, notice: undefined });
      try {
        const res = await bridge.selectLocalVoice({ voiceId });
        syncVoiceConfigFrom(res);
        if (!res.ok) {
          return refused(res, { selectingVoiceId: undefined }, "Couldn’t switch voice.");
        }
        setState({ ...state, ...(res.status ? { status: res.status } : {}), selectingVoiceId: undefined, notice: undefined });
        return true;
      } catch (cause) {
        setState({ ...state, selectingVoiceId: undefined, notice: failureNotice(cause) });
        return false;
      }
    },
    previewVoice: async (voiceId: string): Promise<boolean> => {
      const bridge = getIosLocalVoiceBridge();
      if (!bridge) return false;
      setState({ ...state, previewingVoiceId: voiceId, notice: undefined });
      try {
        const res = await bridge.previewLocalVoice({ voiceId });
        if (!res.ok) {
          return refused(res, { previewingVoiceId: undefined }, "Couldn’t preview voice.");
        }
        setState({ ...state, ...(res.status ? { status: res.status } : {}), previewingVoiceId: undefined, notice: undefined });
        return true;
      } catch (cause) {
        setState({ ...state, previewingVoiceId: undefined, notice: failureNotice(cause) });
        return false;
      }
    },
    deleteVoicePack: async (): Promise<boolean> => {
      const bridge = getIosLocalVoiceBridge();
      if (!bridge) return false;
      setState({ ...state, busy: true, notice: undefined });
      try {
        const res = await bridge.deleteLocalVoice();
        syncVoiceConfigFrom(res);
        if (!res.ok) {
          return refused(res, { busy: false }, "Couldn’t delete neural voice.");
        }
        setState({ ...state, ...(res.status ? { status: res.status } : {}), busy: false, notice: undefined });
        return true;
      } catch (cause) {
        setState({ ...state, busy: false, notice: failureNotice(cause) });
        return false;
      }
    },
  };
}

const iosLocalVoiceStore = createIosLocalVoiceStore();

interface IosHostStoreState {
  readonly host: IosAgentHostConfig;
  readonly pairedMacName: string;
}

function readLocalIosHostSnapshot(): IosHostStoreState {
  return {
    host: loadIosAgentHostConfig(),
    pairedMacName: loadIosPairedMacName(),
  };
}

function createIosHostStore() {
  const listeners = new Set<() => void>();
  let state: IosHostStoreState = {
    host: { mode: "on-device", remoteUrl: "", hasToken: false },
    pairedMacName: "",
  };
  let hydrated = false;

  const sameHostState = (a: IosHostStoreState, b: IosHostStoreState): boolean =>
    a.host.mode === b.host.mode
    && a.host.remoteUrl === b.host.remoteUrl
    && a.host.hasToken === b.host.hasToken
    && a.pairedMacName === b.pairedMacName;

  const setState = (next: IosHostStoreState) => {
    if (sameHostState(state, next)) return;
    state = next;
    for (const listener of listeners) listener();
  };

  const syncFromLocal = () => {
    const local = readLocalIosHostSnapshot();
    if (!sameHostState(state, local)) {
      state = local;
    }
  };

  const refresh = () => {
    if (!isIOS()) return;
    void readIosAgentHostConfig().then((host) => {
      if (listeners.size === 0) return;
      setState({ host, pairedMacName: loadIosPairedMacName() });
    }, () => undefined);
  };

  return {
    subscribe: (listener: () => void): (() => void) => {
      listeners.add(listener);
      if (listeners.size === 1) {
        syncFromLocal();
        if (!hydrated) {
          hydrated = true;
          refresh();
        }
      }
      return () => {
        listeners.delete(listener);
        if (listeners.size === 0) {
          hydrated = false;
        }
      };
    },
    snapshot: (): IosHostStoreState => {
      if (listeners.size === 0 && isIOS()) {
        syncFromLocal();
      }
      return state;
    },
    update: (host: IosAgentHostConfig, pairedMacName?: string): void => {
      const nextName = pairedMacName !== undefined ? pairedMacName : loadIosPairedMacName();
      if (pairedMacName !== undefined) {
        saveIosPairedMacName(pairedMacName);
      }
      setState({ host, pairedMacName: nextName });
    },
    disconnect: async (remoteUrl: string): Promise<IosAgentHostConfig> => {
      const saved = await updateIosAgentHostConfig({ mode: "on-device", remoteUrl });
      setState({ host: saved, pairedMacName: state.pairedMacName });
      return saved;
    },
  };
}

const iosHostStore = createIosHostStore();

// spec/app/assistant/context.md, "Story: Know when my words leave the phone"
/** Read Keychain again on each new session and provider change, never inheriting another session's snapshot. */
function promptDestination() {
  let recipient: string | undefined;
  return {
    snapshot: () => recipient,
    subscribe: (notify: () => void) => {
      let revision = 0;
      const read = () => {
        const ticket = ++revision;
        const bridge = getIosDirectLlmBridge();
        recipient = undefined;
        notify();
        if (!bridge) return;
        void bridge.getConfig().then((config) => {
          if (ticket !== revision || !config.enabled || !config.configured) return;
          const base = config.baseUrl.trim().replace(/\/+$/u, "");
          const preset = Object.values(DIRECT_LLM_PRESETS).find((entry) => entry.baseUrl !== "" && entry.baseUrl === base);
          recipient = preset?.label ?? "Custom provider";
          notify();
        }).catch(() => undefined);
      };
      const stop = iosDirectKeyStore.observeLlm(read);
      read();
      return () => {
        revision++;
        stop();
      };
    },
  };
}

/** The iOS agent routes to a paired host first, then Direct Key, then its local engines. */
export function IosPromptRecipient({ describe }: { describe: (recipient: string) => ReactNode }) {
  const current = useMemo(promptDestination, []);
  const recipient = useSyncExternalStore(current.subscribe, current.snapshot, current.snapshot);
  const { host } = useSyncExternalStore(iosHostStore.subscribe, iosHostStore.snapshot, iosHostStore.snapshot);
  if (host.mode === "remote" && host.remoteUrl !== "") return describe("Paired Mac");
  return recipient === undefined ? null : describe(recipient);
}

/** Active mode bucket displayed in the iOS AI control center. */
export type IosAiModeTab = "on-device" | "api-key" | "mac" | "cloud";

/** Live summary of the active iOS AI provider for Settings rows and headers. */
export interface IosLiveAiSummary {
  readonly mode: IosAiModeTab;
  readonly shortLabel: string;
  readonly headerLabel: string;
}

const IOS_PROVIDER_TITLES: Readonly<Record<ElizaDirectLlmProvider, string>> = {
  cerebras: "Cerebras",
  openai: "OpenAI",
  openrouter: "OpenRouter",
  anthropic: "Anthropic",
  custom: "Custom API",
};

/** Formats a local GGUF model id into a short human-readable display name. */
export function formatLocalModelName(
  modelId: string,
  models: ReadonlyArray<{ readonly id: string; readonly name: string }> = PINNED_LOCAL_MODELS,
): string {
  const trimmed = modelId.trim();
  const lower = trimmed.toLowerCase();
  if (lower.includes("gemma-4-e2b") || lower.includes("gemma4-e2b")) return "Gemma 4 E2B";
  if (lower.includes("qwen3.5-4b") || (lower.includes("qwen") && lower.includes("4b"))) return "Qwen 3.5 4B";
  if (lower.includes("gemma-4-e4b") || lower.includes("gemma4-e4b")) return "Gemma 4 E4B";
  if (lower.includes("bge-small") || lower.includes("bge")) return "BGE Small v1.5";
  const matched = models.find((model) => model.id === trimmed);
  if (!matched) return trimmed;
  return matched.name.replace(/\s*\([^)]*\)\s*/g, "").trim() || matched.name;
}

function formatGgufChatSubtitle(model: ElizaLocalLlmModelEntry): string {
  const size = formatGigabytes(model.sizeBytes);
  if (!model.eligible) {
    return `${size} · Needs ${formatGigabytes(model.minRamBytes)} RAM`;
  }
  const lower = model.id.toLowerCase();
  if (lower.includes("gemma-4-e2b") || lower.includes("gemma4-e2b")) return `${size} · Recommended`;
  if (lower.includes("qwen3.5-4b") || (lower.includes("qwen") && lower.includes("4b"))) return `${size} · Best tools`;
  if (lower.includes("gemma-4-e4b") || lower.includes("gemma4-e4b")) return `${size} · High capacity`;
  if (model.recommended) return `${size} · Recommended`;
  return size;
}

function formatDirectShortLabel(config: Pick<ElizaDirectLlmConfig, "provider" | "model">): string {
  const providerTitle = IOS_PROVIDER_TITLES[config.provider] ?? "API Key";
  const model = config.model.trim();
  return model !== "" ? `${providerTitle} · ${model}` : providerTitle;
}

function computeIosLiveAiSummary(options: {
  readonly hostMode: "on-device" | "remote";
  readonly pairedMacName: string;
  readonly directLlmConfig?: ElizaDirectLlmConfig;
  readonly cloudActive: boolean;
  readonly activeChatModelId: string | null;
  readonly models: readonly ElizaLocalLlmModelEntry[];
}): IosLiveAiSummary {
  if (options.hostMode === "remote") {
    const label = options.pairedMacName ? `Paired · ${options.pairedMacName}` : "Paired · AlphaMac";
    return { mode: "mac", shortLabel: label, headerLabel: label };
  }
  if (options.directLlmConfig?.enabled && options.directLlmConfig.configured) {
    const label = formatDirectShortLabel(options.directLlmConfig);
    return { mode: "api-key", shortLabel: label, headerLabel: label };
  }
  if (options.cloudActive) {
    return { mode: "cloud", shortLabel: "Alpha Cloud", headerLabel: "Alpha Cloud" };
  }
  const activeId = options.activeChatModelId?.trim() ?? "";
  if (activeId !== "") {
    const name = formatLocalModelName(activeId, options.models);
    return { mode: "on-device", shortLabel: name, headerLabel: `${name} · Local Metal` };
  }
  return { mode: "on-device", shortLabel: "Apple Intelligence", headerLabel: "Apple Intelligence · Built-in" };
}

const noopSubscribe = () => () => undefined;

function useProviderTurn(runtime: AccountRuntime) {
  const turn = runtime.cachedContext === undefined ? undefined : runtime.runSync(AccountShelf).replying;
  const replying = () => turn?.get()() ?? true;
  const busy = useSyncExternalStore(turn?.subscribe ?? noopSubscribe, replying, replying);
  const change = (apply: () => unknown, disabled = false) => ({
    disabled: disabled || busy,
    onClick: () => { if (!replying()) void apply(); },
  });
  return { busy, replying, change };
}

type ProviderTurn = ReturnType<typeof useProviderTurn>;

const emptyLocalLlmSnapshot = (): IosLocalLlmStoreState => initialIosLocalLlmState;
const emptyDirectKeySnapshot = (): IosDirectKeyStoreState => initialIosDirectKeyState;
const emptyHostState: IosHostStoreState = {
  host: { mode: "on-device", remoteUrl: "", hasToken: false },
  pairedMacName: "",
};
const emptyHostSnapshot = (): IosHostStoreState => emptyHostState;

/** Subscribes to live iOS AI engine state (safe no-op returning `undefined` off iOS). */
export function useIosLiveAiSummary(cloudActive = false): IosLiveAiSummary | undefined {
  const onIOS = isIOS();
  const localLlmState = useSyncExternalStore(
    onIOS ? iosLocalLlmStore.subscribe : noopSubscribe,
    onIOS ? iosLocalLlmStore.snapshot : emptyLocalLlmSnapshot,
    onIOS ? iosLocalLlmStore.snapshot : emptyLocalLlmSnapshot,
  );
  const directKeyState = useSyncExternalStore(
    onIOS ? iosDirectKeyStore.subscribe : noopSubscribe,
    onIOS ? iosDirectKeyStore.snapshot : emptyDirectKeySnapshot,
    onIOS ? iosDirectKeyStore.snapshot : emptyDirectKeySnapshot,
  );
  const hostState = useSyncExternalStore(
    onIOS ? iosHostStore.subscribe : noopSubscribe,
    onIOS ? iosHostStore.snapshot : emptyHostSnapshot,
    onIOS ? iosHostStore.snapshot : emptyHostSnapshot,
  );
  if (!onIOS) return undefined;
  const activeChatModelId = localLlmState.status !== undefined
    ? localLlmState.status.activeModelId
    : (localLlmState.catalog?.activeModelId ?? null);
  return computeIosLiveAiSummary({
    hostMode: hostState.host.mode,
    pairedMacName: hostState.pairedMacName,
    directLlmConfig: directKeyState.llmConfig,
    cloudActive,
    activeChatModelId,
    models: localLlmState.catalog?.models ?? [],
  });
}

const IOS_MODE_SEGMENTS: ReadonlyArray<{ readonly id: IosAiModeTab; readonly label: string }> = [
  { id: "on-device", label: "On-Device" },
  { id: "api-key", label: "API Key" },
  { id: "mac", label: "Mac" },
  { id: "cloud", label: "Cloud" },
];

/** Compact single-line model row used for both chat and embedding Metal GGUF models on iOS. */
function IOSCompactGgufRow({
  turn,
  model,
  title,
  subtitle,
  shortName,
  testId,
  isActive,
  isDownloaded,
  busy,
  engineAvailable,
  primaryDownload,
  onUse,
}: {
  readonly turn?: ProviderTurn;
  readonly model: ElizaLocalLlmModelEntry;
  readonly title: string;
  readonly subtitle: string;
  readonly shortName: string;
  readonly testId: string;
  readonly isActive: boolean;
  readonly isDownloaded: boolean;
  readonly busy: boolean;
  readonly engineAvailable: boolean;
  readonly primaryDownload: boolean;
  readonly onUse: () => void;
}) {
  const isDownloading = model.state === "downloading" || model.state === "verifying";
  const progressPct = Math.round((model.progress ?? (model.sizeBytes > 0 ? model.downloadedBytes / model.sizeBytes : 0)) * 100);
  const paused = model.state === "partial" || model.state === "cancelled";

  return (
    <div className="px-3.5 py-2" data-testid={testId}>
      <div className="flex items-center justify-between gap-3">
        <div className="min-w-0 flex-1">
          <p className="text-sm font-medium leading-snug text-foreground">{title}</p>
          <p className="mt-0.5 text-xs leading-snug text-muted-foreground">{subtitle}</p>
        </div>
        <div className="flex shrink-0 items-center gap-1.5">
          {isDownloading ? (
            <>
              <span className="text-xs font-medium text-muted-foreground">
                {model.state === "verifying" ? "Verifying" : `${progressPct}%`}
              </span>
              <Button
                size="sm"
                variant="secondary"
                className="h-8 px-2.5 text-xs"
                disabled={busy}
                onClick={() => { void iosLocalLlmStore.cancelDownload(model.id); }}
              >
                Cancel
              </Button>
            </>
          ) : !isDownloaded ? (
            <Button
              size="sm"
              variant={primaryDownload ? "primary" : "secondary"}
              className="h-8 px-3 text-xs"
              loading={busy}
              disabled={busy || !model.eligible}
              onClick={() => { void iosLocalLlmStore.download(model.id); }}
            >
              {paused ? "Resume" : "Download"}
            </Button>
          ) : (
            <>
              {isActive ? (
                <StatusDot status="ok" label="Active" showLabel className="text-xs font-medium" />
              ) : (
                <Button
                  size="sm"
                  variant="secondary"
                  className="h-8 px-3 text-xs"
                  loading={busy}
                  disabled={busy || !engineAvailable || turn?.busy}
                  onClick={() => { if (!turn?.replying()) onUse(); }}
                >
                  Use
                </Button>
              )}
              <Button
                size="icon"
                variant="ghost"
                aria-label={`Delete ${shortName}`}
                className="size-8 rounded-full text-muted-foreground hover:text-destructive [&_svg:not([class*='size-'])]:size-3.5"
                disabled={busy || (isActive && turn?.busy)}
                onClick={() => { if (!isActive || !turn?.replying()) void iosLocalLlmStore.deleteModel(model.id); }}
              >
                <Trash2 aria-hidden />
              </Button>
            </>
          )}
        </div>
      </div>
      {isDownloading ? (
        <div className="mt-2">
          <Progress
            aria-label={`Downloading ${shortName}`}
            value={model.state === "verifying" ? null : progressPct}
          />
        </div>
      ) : null}
      {model.error ? (
        <p className="mt-1 text-xs text-status-error">{model.error}</p>
      ) : null}
    </div>
  );
}

/** On-Device chat models (Apple Intelligence + Metal GGUF) and Memory Search embedding row on iOS. */
function IOSOnDevicePanel({
  turn,
  activeMode,
  localLlmState,
  directLlmEnabled,
  hostMode,
  remoteUrl,
  runtime,
  onActivatedOnDevice,
}: {
  readonly turn: ProviderTurn;
  readonly activeMode: IosAiModeTab;
  readonly localLlmState: IosLocalLlmStoreState;
  readonly directLlmEnabled: boolean;
  readonly hostMode: "on-device" | "remote";
  readonly remoteUrl: string;
  readonly runtime: AccountRuntime;
  readonly onActivatedOnDevice: () => void;
}) {
  const [switchingApple, setSwitchingApple] = useState(false);
  const catalog = localLlmState.catalog;
  const models = catalog?.models ?? [];
  const chatModels = models.filter((model) => model.role !== "embedding");
  const embeddingModels = models.filter((model) => model.role === "embedding");
  const activeChatModelId = localLlmState.status !== undefined
    ? localLlmState.status.activeModelId
    : (catalog?.activeModelId ?? null);
  const activeEmbeddingModelId = localLlmState.status !== undefined && "activeEmbeddingModelId" in localLlmState.status
    ? (localLlmState.status.activeEmbeddingModelId ?? null)
    : (catalog?.activeEmbeddingModelId ?? null);
  const engineAvailable = catalog?.engineAvailable ?? localLlmState.status?.engineAvailable ?? false;
  const ramGb = catalog && catalog.deviceRamBytes > 0 ? Math.round(catalog.deviceRamBytes / (1024 * 1024 * 1024)) : undefined;
  const freeDiskGb = catalog && catalog.freeDiskBytes > 0 ? Math.round(catalog.freeDiskBytes / (1024 * 1024 * 1024)) : undefined;
  const appleIntelligenceActive = activeMode === "on-device" && !activeChatModelId;

  const ensureOnDeviceRouting = async (modelLabel: string) => {
    if (directLlmEnabled) {
      await iosDirectKeyStore.saveLlmConfig({ enabled: false });
    }
    if (hostMode === "remote") {
      await iosHostStore.disconnect(remoteUrl);
    }
    await setAccountAiMode(runtime, "local", modelLabel);
    onActivatedOnDevice();
  };

  const handleUseAppleIntelligence = async () => {
    setSwitchingApple(true);
    try {
      if (activeChatModelId) {
        await iosLocalLlmStore.unload();
      }
      await ensureOnDeviceRouting("Apple Intelligence");
    } finally {
      setSwitchingApple(false);
    }
  };

  const handleUseGgufModel = async (model: ElizaLocalLlmModelEntry) => {
    const shortName = formatLocalModelName(model.id, models);
    const ok = await iosLocalLlmStore.activate(model.id, shortName);
    if (ok) {
      await ensureOnDeviceRouting(shortName);
    }
  };

  return (
    <div className="space-y-2.5" data-testid="ios-on-device-panel">
      {localLlmState.notice ? (
        <Banner
          variant={localLlmState.notice.variant}
          action={(
            <Button size="sm" variant="ghost" onClick={iosLocalLlmStore.dismissNotice}>
              Dismiss
            </Button>
          )}
        >
          {localLlmState.notice.text}
        </Banner>
      ) : null}

      <div className="space-y-1">
        <div className="flex items-center justify-between gap-2 px-1">
          <span className="text-xs font-medium text-muted-foreground">Chat Model</span>
          {ramGb && freeDiskGb ? (
            <span className="flex items-center gap-1 text-xs text-muted-foreground">
              <HardDrive aria-hidden className="size-3 shrink-0" />
              {ramGb} GB RAM · {freeDiskGb} GB free
            </span>
          ) : null}
        </div>
        <Card className="gap-0 divide-y divide-border overflow-hidden p-0">
          <div className="flex items-center justify-between gap-3 px-3.5 py-2" data-testid="ios-model-apple-intelligence">
            <div className="min-w-0 flex-1">
              <p className="text-sm font-medium leading-snug text-foreground">Apple Intelligence</p>
              <p className="mt-0.5 text-xs leading-snug text-muted-foreground">Built-in · 0 MB · Fast</p>
            </div>
            <div className="flex shrink-0 items-center gap-1.5">
              {appleIntelligenceActive ? (
                <StatusDot status="ok" label="Active" showLabel className="text-xs font-medium" />
              ) : (
                <Button
                  size="sm"
                  variant="secondary"
                  className="h-8 px-3 text-xs"
                  loading={switchingApple}
                  {...turn.change(handleUseAppleIntelligence, switchingApple || localLlmState.busyModelId !== undefined)}
                >
                  Use
                </Button>
              )}
            </div>
          </div>

          {chatModels.map((model) => {
            const shortName = formatLocalModelName(model.id, models);
            const isLoaded = activeChatModelId !== null
              ? activeChatModelId === model.id
              : (model.active || model.state === "active");
            const isDownloaded = model.state === "downloaded" || model.state === "active" || isLoaded;
            return (
              <IOSCompactGgufRow
                key={model.id}
                turn={turn}
                model={model}
                title={shortName}
                subtitle={formatGgufChatSubtitle(model)}
                shortName={shortName}
                testId={`ios-model-${model.id}`}
                isActive={activeMode === "on-device" && isLoaded}
                isDownloaded={isDownloaded}
                busy={localLlmState.busyModelId === model.id}
                engineAvailable={engineAvailable}
                primaryDownload={Boolean(model.recommended)}
                onUse={() => { void handleUseGgufModel(model); }}
              />
            );
          })}
        </Card>
      </div>

      {embeddingModels.length > 0 ? (
        <div className="space-y-1">
          <span className="block px-1 text-xs font-medium text-muted-foreground">Memory Search</span>
          <Card className="gap-0 divide-y divide-border overflow-hidden p-0">
            {embeddingModels.map((model) => {
              const shortName = formatLocalModelName(model.id, models);
              const size = formatGigabytes(model.sizeBytes);
              const isActive = activeEmbeddingModelId !== null
                ? activeEmbeddingModelId === model.id
                : (model.active || model.state === "active");
              const isDownloaded = model.state === "downloaded" || model.state === "active" || isActive;
              return (
                <IOSCompactGgufRow
                  key={model.id}
                  model={model}
                  title={`${shortName} · ${size}`}
                  subtitle={isActive ? "Active · 384-d vectors" : "Better offline photo & chat search"}
                  shortName={shortName}
                  testId={`ios-embed-${model.id}`}
                  isActive={isActive}
                  isDownloaded={isDownloaded}
                  busy={localLlmState.busyModelId === model.id}
                  engineAvailable={engineAvailable}
                  primaryDownload={false}
                  onUse={() => { void iosLocalLlmStore.activate(model.id, shortName); }}
                />
              );
            })}
          </Card>
        </div>
      ) : null}
    </div>
  );
}

/** Keychain-backed Direct API Key configuration panel on iOS. */
function IOSApiKeyPanel({
  turn,
  directKeyState,
  hostMode,
  remoteUrl,
  runtime,
  onActivatedApiKey,
}: {
  readonly turn: ProviderTurn;
  readonly directKeyState: IosDirectKeyStoreState;
  readonly hostMode: "on-device" | "remote";
  readonly remoteUrl: string;
  readonly runtime: AccountRuntime;
  readonly onActivatedApiKey: () => void;
}) {
  const [providerOverride, setProviderOverride] = useState<ElizaDirectLlmProvider | undefined>(undefined);
  const [baseUrlOverride, setBaseUrlOverride] = useState<string | undefined>(undefined);
  const [modelOverride, setModelOverride] = useState<string | undefined>(undefined);
  const [apiKeyInput, setApiKeyInput] = useState("");
  const [advancedOpen, setAdvancedOpen] = useState(false);

  const llmConfig = directKeyState.llmConfig;
  const effectiveProvider: ElizaDirectLlmProvider = providerOverride ?? llmConfig?.provider ?? "cerebras";
  const preset = DIRECT_LLM_PRESETS[effectiveProvider];
  const effectiveBaseUrl = baseUrlOverride ?? (llmConfig?.baseUrl ? llmConfig.baseUrl : preset.baseUrl);
  const effectiveModel = modelOverride ?? (llmConfig?.model ? llmConfig.model : preset.defaultModel);
  const configured = llmConfig?.configured ?? false;
  const busy = directKeyState.llmBusy || directKeyState.testingLlm;
  const showAdvanced = effectiveProvider === "custom" || advancedOpen;

  const selectProvider = (next: ElizaDirectLlmProvider) => {
    const nextPreset = DIRECT_LLM_PRESETS[next];
    setProviderOverride(next);
    setBaseUrlOverride(nextPreset.baseUrl);
    setModelOverride(nextPreset.defaultModel);
  };

  const handleSaveAndUse = async () => {
    const ok = await iosDirectKeyStore.saveLlmConfig({
      enabled: true,
      provider: effectiveProvider,
      baseUrl: effectiveBaseUrl.trim(),
      model: effectiveModel.trim(),
      ...(apiKeyInput.trim() ? { apiKey: apiKeyInput.trim() } : {}),
    });
    if (!ok) return;
    if (hostMode === "remote") {
      await iosHostStore.disconnect(remoteUrl);
    }
    await setAccountAiMode(runtime, "local", formatDirectShortLabel({ provider: effectiveProvider, model: effectiveModel }));
    setApiKeyInput("");
    setProviderOverride(undefined);
    setBaseUrlOverride(undefined);
    setModelOverride(undefined);
    onActivatedApiKey();
  };

  const handleTest = () => {
    void iosDirectKeyStore.testLlmConnection({
      provider: effectiveProvider,
      baseUrl: effectiveBaseUrl.trim(),
      model: effectiveModel.trim(),
      ...(apiKeyInput.trim() ? { apiKey: apiKeyInput.trim() } : {}),
    });
  };

  const handleClear = async () => {
    const ok = await iosDirectKeyStore.clearLlmConfig();
    if (!ok) return;
    setApiKeyInput("");
    setProviderOverride(undefined);
    setBaseUrlOverride(undefined);
    setModelOverride(undefined);
  };

  const canSave = !busy && (apiKeyInput.trim() !== "" || configured);
  const canTest = !busy && (apiKeyInput.trim() !== "" || configured);
  const bridgePresent = hasIosDirectLlmBridge();

  return (
    <Card className="gap-2.5 p-3" data-testid="ios-direct-llm-card">
      {directKeyState.llmNotice ? (
        <Banner
          variant={directKeyState.llmNotice.variant}
          action={(
            <Button size="sm" variant="ghost" onClick={iosDirectKeyStore.dismissLlmNotice}>
              Dismiss
            </Button>
          )}
        >
          {directKeyState.llmNotice.text}
        </Banner>
      ) : null}

      <div className="space-y-1.5">
        <span className="block text-xs font-medium text-muted-foreground">Provider</span>
        <div className="flex flex-wrap gap-1.5">
          {DIRECT_LLM_PROVIDER_ORDER.map((providerId) => {
            const item = DIRECT_LLM_PRESETS[providerId];
            return (
              <Button
                key={item.id}
                size="sm"
                className="h-8 px-2.5 text-xs"
                variant={effectiveProvider === item.id ? "primary" : "secondary"}
                disabled={busy}
                onClick={() => selectProvider(item.id)}
              >
                {item.label}
              </Button>
            );
          })}
        </div>
      </div>

      {preset.suggestedModels.length > 0 ? (
        <div className="space-y-1.5">
          <span className="block text-xs font-medium text-muted-foreground">Model</span>
          <div className="flex flex-wrap gap-1.5">
            {preset.suggestedModels.map((modelId) => (
              <Button
                key={modelId}
                size="sm"
                className="h-8 px-2.5 text-xs"
                variant={effectiveModel === modelId ? "primary" : "secondary"}
                disabled={busy}
                onClick={() => setModelOverride(modelId)}
              >
                {modelId}
              </Button>
            ))}
          </div>
        </div>
      ) : null}

      <div className="space-y-1.5">
        <div className="flex items-center justify-between gap-2">
          <Label htmlFor="ios-direct-llm-api-key" className="text-xs font-medium text-muted-foreground">
            API Key
          </Label>
          {configured && llmConfig?.maskedKey ? (
            <span className="truncate text-xs text-muted-foreground">
              Saved in Keychain: {llmConfig.maskedKey}
            </span>
          ) : null}
        </div>
        <Input
          id="ios-direct-llm-api-key"
          aria-label="Direct API Key"
          type="password"
          className="h-10 text-sm"
          placeholder={configured ? "Enter new key to replace" : preset.keyPlaceholder}
          value={apiKeyInput}
          onChange={(event) => setApiKeyInput(event.target.value)}
        />
      </div>

      <div className="flex flex-wrap items-center gap-2">
        <Button
          size="sm"
          className="h-9 px-4 text-xs"
          loading={directKeyState.llmBusy}
          {...turn.change(handleSaveAndUse, !bridgePresent || !canSave)}
        >
          Save &amp; Use
        </Button>
        {configured || apiKeyInput.trim() !== "" ? (
          <Button
            size="sm"
            variant="secondary"
            className="h-9 px-3.5 text-xs"
            loading={directKeyState.testingLlm}
            disabled={!bridgePresent || !canTest}
            onClick={handleTest}
          >
            Test
          </Button>
        ) : null}
        {configured ? (
          <Button
            size="sm"
            variant="ghost"
            className="h-9 px-3 text-xs text-muted-foreground"
            disabled={!bridgePresent || busy || (llmConfig?.enabled && turn.busy)}
            onClick={() => { if (!llmConfig?.enabled || !turn.replying()) void handleClear(); }}
          >
            Clear
          </Button>
        ) : null}
      </div>

      {directKeyState.lastTestResult ? (
        <p
          className={cn(
            "flex items-center gap-1.5 text-xs font-medium",
            directKeyState.lastTestResult.ok ? "text-status-ok" : "text-status-error",
          )}
          data-testid="ios-direct-llm-test-status"
        >
          {directKeyState.lastTestResult.ok ? (
            <>
              <Check aria-hidden className="size-3.5 shrink-0" />
              <span>
                Verified{typeof directKeyState.lastTestResult.latencyMs === "number" ? ` · ${directKeyState.lastTestResult.latencyMs} ms` : ""}
              </span>
            </>
          ) : (
            <span>{directKeyState.lastTestResult.error ?? "Connection test failed"}</span>
          )}
        </p>
      ) : null}

      <div className="border-t border-border pt-2">
        {effectiveProvider !== "custom" ? (
          <button
            type="button"
            aria-expanded={showAdvanced}
            className="flex items-center gap-1.5 text-xs font-medium text-muted-foreground hover:text-foreground"
            onClick={() => setAdvancedOpen((prev) => !prev)}
          >
            <ChevronDown aria-hidden className={cn("size-3.5 transition-transform duration-fast", showAdvanced && "rotate-180")} />
            <span>Advanced</span>
          </button>
        ) : null}

        {showAdvanced ? (
          <div className={cn("space-y-2", effectiveProvider !== "custom" && "mt-2.5")}>
            <div className="space-y-1">
              <Label htmlFor="ios-direct-llm-base-url" className="text-xs font-medium text-muted-foreground">
                Base URL
              </Label>
              <Input
                id="ios-direct-llm-base-url"
                aria-label="Direct API Base URL"
                className="h-10 text-sm"
                placeholder="https://api.example.com/v1"
                value={effectiveBaseUrl}
                onChange={(event) => setBaseUrlOverride(event.target.value)}
              />
            </div>
            <div className="space-y-1">
              <Label htmlFor="ios-direct-llm-model" className="text-xs font-medium text-muted-foreground">
                Model ID
              </Label>
              <Input
                id="ios-direct-llm-model"
                aria-label="Direct API Model ID"
                className="h-10 text-sm"
                placeholder={preset.defaultModel || "model-id"}
                value={effectiveModel}
                onChange={(event) => setModelOverride(event.target.value)}
              />
            </div>
          </div>
        ) : null}
      </div>
    </Card>
  );
}

/** AlphaMac LAN / Tailscale pairing panel on iOS. */
function IOSMacPanel({
  turn,
  hostState,
  onPairedChanged,
}: {
  readonly turn: ProviderTurn;
  readonly hostState: IosHostStoreState;
  readonly onPairedChanged: () => void;
}) {
  const [pairingLink, setPairingLink] = useState("");
  const [remoteUrlDraft, setRemoteUrlDraft] = useState<string | undefined>(undefined);
  const [remoteToken, setRemoteToken] = useState("");
  const [manualOpen, setManualOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<{ readonly variant: "info" | "warn" | "destructive"; readonly text: string } | undefined>(undefined);

  const hostMode = hostState.host.mode;
  const pairedMacName = hostState.pairedMacName;
  const effectiveRemoteUrl = remoteUrlDraft ?? hostState.host.remoteUrl;
  const hasSavedToken = hostState.host.hasToken;
  const qrScannerPresent = hasIosQrScannerBridge();

  const applyAndPairEndpoint = async (targetUrl: string, targetToken: string, targetName?: string) => {
    if (turn.replying()) return;
    const trimmedUrl = targetUrl.trim().replace(/\/+$/, "");
    if (!trimmedUrl) {
      setNotice({ variant: "warn", text: "Enter your AlphaMac URL to connect." });
      return;
    }
    setBusy(true);
    setNotice(undefined);
    try {
      const check = await testIosRemoteAgentHost(trimmedUrl, targetToken.trim() || undefined);
      if (!check.ok) {
        setNotice({ variant: "destructive", text: check.error ?? `Couldn’t reach ${trimmedUrl} (HTTP ${check.status}).` });
        return;
      }
      if (turn.replying()) return;
      const saved = await updateIosAgentHostConfig({
        mode: "remote",
        remoteUrl: trimmedUrl,
        ...(targetToken.trim() ? { token: targetToken.trim() } : {}),
      });
      const nextMacName = targetName?.trim() || pairedMacName || "AlphaMac";
      iosHostStore.update(saved, nextMacName);
      setRemoteUrlDraft(undefined);
      setRemoteToken("");
      setPairingLink("");
      onPairedChanged();
    } finally {
      setBusy(false);
    }
  };

  const applyPairingUri = async (rawUri: string) => {
    const parsed = parseAlphaPairingUri(rawUri);
    if (!parsed.ok) {
      setNotice({ variant: "warn", text: parsed.error });
      return;
    }
    await applyAndPairEndpoint(parsed.payload.url, parsed.payload.token, parsed.payload.name);
  };

  const handleScanQr = async () => {
    setBusy(true);
    setNotice(undefined);
    try {
      const scanned = await scanAlphaPairingQr();
      if (scanned.cancelled) return;
      if (!scanned.ok || !scanned.code) {
        setNotice({ variant: "warn", text: scanned.error ?? "Couldn’t scan QR code. Paste the link instead." });
        return;
      }
      await applyPairingUri(scanned.code);
    } finally {
      setBusy(false);
    }
  };

  const handleDisconnect = async () => {
    setBusy(true);
    setNotice(undefined);
    try {
      await iosHostStore.disconnect(effectiveRemoteUrl);
      onPairedChanged();
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card className="gap-3 p-3.5" data-testid="ios-mac-pairing-card">
      {notice ? (
        <Banner
          variant={notice.variant}
          action={<Button size="sm" variant="ghost" onClick={() => setNotice(undefined)}>Dismiss</Button>}
        >
          {notice.text}
        </Banner>
      ) : null}

      {hostMode === "remote" ? (
        <div className="flex items-center justify-between gap-2 rounded-lg bg-secondary px-3 py-2.5">
          <div className="min-w-0">
            <StatusDot status="ok" label={`Connected to ${pairedMacName || "AlphaMac"}`} showLabel className="text-sm font-medium" />
          </div>
          <Button
            size="sm"
            variant="ghost"
            className="h-8 px-2.5 text-xs"
            {...turn.change(handleDisconnect, busy)}
          >
            Disconnect
          </Button>
        </div>
      ) : (
        <p className="text-xs text-muted-foreground">
          Run Alpha through your Mac over LAN or Tailscale.
        </p>
      )}

      {qrScannerPresent ? (
        <Button
          className="h-11 w-full text-sm"
          variant="primary"
          {...turn.change(handleScanQr, busy)}
        >
          <QrCode aria-hidden className="size-4" />
          Scan QR Code
        </Button>
      ) : null}

      <div className="space-y-1.5">
        <Label htmlFor="ios-pairing-link" className="text-xs font-medium text-muted-foreground">
          Paste alpha-pair:// link
        </Label>
        <div className="flex items-center gap-2">
          <Input
            id="ios-pairing-link"
            aria-label="Paste alpha-pair:// link"
            className="h-10 min-w-0 flex-1 text-sm"
            placeholder="alpha-pair://v1?..."
            value={pairingLink}
            onChange={(event) => setPairingLink(event.target.value)}
          />
          <Button
            size="sm"
            variant="secondary"
            className="h-10 px-4 text-xs"
            loading={busy}
            {...turn.change(() => applyPairingUri(pairingLink), busy || pairingLink.trim() === "")}
          >
            Connect
          </Button>
        </div>
      </div>

      <div className="border-t border-border pt-2">
        <button
          type="button"
          aria-expanded={manualOpen}
          className="flex items-center gap-1.5 text-xs font-medium text-muted-foreground hover:text-foreground"
          onClick={() => setManualOpen((prev) => !prev)}
        >
          <ChevronDown aria-hidden className={cn("size-3.5 transition-transform duration-fast", manualOpen && "rotate-180")} />
          <span>Manual setup</span>
        </button>

        {manualOpen ? (
          <div className="mt-2.5 space-y-2">
            <div className="space-y-1">
              <Label htmlFor="ios-remote-agent-url" className="text-xs font-medium text-muted-foreground">
                Agent URL
              </Label>
              <Input
                id="ios-remote-agent-url"
                aria-label="Agent URL"
                className="h-10 text-sm"
                placeholder="http://macbook.local:3000"
                value={effectiveRemoteUrl}
                onChange={(event) => setRemoteUrlDraft(event.target.value)}
              />
            </div>
            <div className="space-y-1">
              <Label htmlFor="ios-remote-agent-token" className="text-xs font-medium text-muted-foreground">
                {hasSavedToken ? "Bearer token (saved)" : "Bearer token (optional)"}
              </Label>
              <Input
                id="ios-remote-agent-token"
                aria-label="Bearer token"
                type="password"
                className="h-10 text-sm"
                placeholder="Bearer token"
                value={remoteToken}
                onChange={(event) => setRemoteToken(event.target.value)}
              />
            </div>
            <Button
              size="sm"
              className="h-9 px-4 text-xs"
              loading={busy}
              {...turn.change(() => applyAndPairEndpoint(effectiveRemoteUrl, remoteToken), busy || effectiveRemoteUrl.trim() === "")}
            >
              Connect manually
            </Button>
          </div>
        ) : null}
      </div>
    </Card>
  );
}

/** Alpha Cloud mode panel on iOS. */
function IOSCloudPanel({
  turn,
  activeMode,
  signedInContact,
  directLlmEnabled,
  hostMode,
  remoteUrl,
  runtime,
  canUseCloud,
  onUseCloud,
  onActivatedCloud,
}: {
  readonly turn: ProviderTurn;
  readonly activeMode: IosAiModeTab;
  readonly signedInContact: string | undefined;
  readonly directLlmEnabled: boolean;
  readonly hostMode: "on-device" | "remote";
  readonly remoteUrl: string;
  readonly runtime: AccountRuntime;
  readonly canUseCloud: boolean;
  readonly onUseCloud: () => void;
  readonly onActivatedCloud: () => void;
}) {
  const [switching, setSwitching] = useState(false);
  const isCloudActive = activeMode === "cloud";

  const handleSwitchCloud = async () => {
    setSwitching(true);
    try {
      if (directLlmEnabled) {
        await iosDirectKeyStore.saveLlmConfig({ enabled: false });
      }
      if (hostMode === "remote") {
        await iosHostStore.disconnect(remoteUrl);
      }
      await setAccountAiMode(runtime, "cloud");
      if (canUseCloud) {
        onUseCloud();
      }
      onActivatedCloud();
    } finally {
      setSwitching(false);
    }
  };

  return (
    <Card className="gap-3 p-3.5" data-testid="ios-cloud-mode-card">
      <div className="flex items-center justify-between gap-2">
        <CardTitle className="text-base">Alpha Cloud</CardTitle>
        <StatusDot
          status={isCloudActive || signedInContact ? "ok" : "off"}
          label={isCloudActive ? "Active" : signedInContact ? "Signed in" : "Not signed in"}
          showLabel
          className="text-xs font-medium"
        />
      </div>
      <p className="text-xs leading-relaxed text-muted-foreground">
        {signedInContact
          ? `Signed in as ${signedInContact}. Managed cloud inference and sync.`
          : "Use managed cloud models and sync across devices. Sign in on the Account tab if needed."}
      </p>
      {!isCloudActive ? (
        <div>
          <Button
            size="sm"
            className="h-9 px-4 text-xs"
            loading={switching}
            {...turn.change(handleSwitchCloud, switching)}
          >
            Use Alpha Cloud
          </Button>
        </div>
      ) : null}
    </Card>
  );
}

/** On-device Kokoro-82M neural TTS + Silero VAD download, voice selection, preview, and delete controls. */
function IOSNeuralVoicePanel({
  localVoiceState,
  localInstalled,
  localDownloading,
  localVoiceBridgePresent,
  effectiveLocalVoiceId,
  bundleSizeMb,
  sileroVadReady,
}: {
  readonly localVoiceState: IosLocalVoiceStoreState;
  readonly localInstalled: boolean;
  readonly localDownloading: boolean;
  readonly localVoiceBridgePresent: boolean;
  readonly effectiveLocalVoiceId: string;
  readonly bundleSizeMb: number;
  readonly sileroVadReady: boolean;
}) {
  const localVoiceStatus = localVoiceState.status;
  const progressPct = Math.round((localVoiceStatus?.progress ?? 0) * 100);
  const localBusy = localVoiceState.busy
    || localVoiceState.selectingVoiceId !== undefined
    || localVoiceState.previewingVoiceId !== undefined;

  return (
    <div className="space-y-2.5" data-testid="ios-voice-neural-panel">
      {localDownloading ? (
        <div className="space-y-2" data-testid="ios-voice-neural-downloading">
          <div className="flex items-center justify-between gap-2">
            <span className="truncate text-xs font-medium text-foreground">
              {localVoiceStatus?.statusText || "Downloading Neural Voice…"}
            </span>
            <span className="shrink-0 text-xs font-medium text-muted-foreground">
              {progressPct}%
            </span>
          </div>
          <Progress aria-label="Downloading Neural Voice" value={progressPct} />
          <div className="flex items-center justify-between gap-2">
            <span className="text-xs text-muted-foreground">Offline · 24 kHz · Zero API key</span>
            <Button
              size="sm"
              variant="secondary"
              className="h-8 px-3 text-xs"
              disabled={localVoiceState.busy}
              onClick={() => { void iosLocalVoiceStore.cancelDownload(); }}
            >
              Cancel
            </Button>
          </div>
        </div>
      ) : !localInstalled ? (
        <div className="space-y-2.5" data-testid="ios-voice-neural-install">
          <div className="min-w-0">
            <p className="text-sm font-medium leading-snug text-foreground">
              Kokoro-82M + Silero VAD · {bundleSizeMb} MB
            </p>
            <p className="mt-0.5 text-xs leading-snug text-muted-foreground">
              Offline · 24 kHz · Zero API key
            </p>
          </div>
          <Button
            size="sm"
            variant="primary"
            className="h-9 w-full text-xs"
            loading={localVoiceState.busy}
            disabled={!localVoiceBridgePresent || localVoiceState.busy || localVoiceStatus?.available === false}
            onClick={() => { void iosLocalVoiceStore.download(effectiveLocalVoiceId); }}
          >
            Download Neural Voice
          </Button>
        </div>
      ) : (
        <div className="space-y-2.5" data-testid="ios-voice-neural-installed">
          <div className="flex items-center justify-between gap-2">
            <span className="text-xs font-medium text-muted-foreground">
              Kokoro-82M · 24 kHz
            </span>
            <StatusDot
              status="ok"
              label={sileroVadReady ? "Silero VAD" : "Offline"}
              showLabel
              className="text-xs font-medium text-muted-foreground"
            />
          </div>
          <div className="flex flex-wrap gap-1.5" role="group" aria-label="Neural voice">
            {LOCAL_NEURAL_VOICES.map((voice) => {
              const isSelected = effectiveLocalVoiceId.toLowerCase() === voice.id;
              return (
                <Button
                  key={voice.id}
                  size="sm"
                  className="h-8 px-3 text-xs"
                  variant={isSelected ? "primary" : "secondary"}
                  aria-pressed={isSelected}
                  loading={localVoiceState.selectingVoiceId === voice.id}
                  disabled={!localVoiceBridgePresent || localBusy}
                  onClick={() => { void iosLocalVoiceStore.selectVoice(voice.id); }}
                >
                  {voice.label}
                </Button>
              );
            })}
          </div>
          <div className="flex items-center justify-between gap-2 pt-0.5">
            <Button
              size="sm"
              variant="secondary"
              className="h-8 px-3 text-xs"
              loading={localVoiceState.previewingVoiceId !== undefined}
              disabled={!localVoiceBridgePresent || localBusy}
              onClick={() => { void iosLocalVoiceStore.previewVoice(effectiveLocalVoiceId); }}
            >
              <Play aria-hidden className="size-3.5" />
              Preview
            </Button>
            <Button
              size="icon"
              variant="ghost"
              aria-label="Delete Neural Voice"
              className="size-8 rounded-full text-muted-foreground hover:text-destructive [&_svg:not([class*='size-'])]:size-3.5"
              disabled={!localVoiceBridgePresent || localBusy}
              onClick={() => { void iosLocalVoiceStore.deleteVoicePack(); }}
            >
              <Trash2 aria-hidden />
            </Button>
          </div>
        </div>
      )}
    </div>
  );
}

/** Built-in wideband Apple AVSpeechSynthesizer status row with compact-tier guidance. */
function IOSAppleVoicePanel({
  voiceConfig,
}: {
  readonly voiceConfig: ElizaDirectVoiceConfig | undefined;
}) {
  const appleQuality = voiceConfig?.activeVoiceQuality;
  const appleQualityLabel = appleQuality === "premium"
    ? "Premium"
    : appleQuality === "enhanced"
      ? "Enhanced"
      : appleQuality === "compact"
        ? "Compact"
        : "Wideband";

  return (
    <div className="space-y-2" data-testid="ios-voice-apple-panel">
      <div className="flex items-center justify-between gap-2">
        <div className="min-w-0">
          <p className="text-sm font-medium leading-snug text-foreground">
            {voiceConfig?.appleVoiceName ? `Apple Voice · ${voiceConfig.appleVoiceName}` : "Apple Voice"}
          </p>
          <p className="mt-0.5 text-xs leading-snug text-muted-foreground">
            Wideband AVSpeechSynthesizer · Offline · 0 MB
          </p>
        </div>
        <StatusDot
          status={appleQuality === "compact" ? "warn" : "ok"}
          label={appleQualityLabel}
          showLabel
          className="shrink-0 text-xs font-medium text-muted-foreground"
        />
      </div>
      {appleQuality === "compact" ? (
        <p className="text-xs leading-relaxed text-muted-foreground" data-testid="ios-voice-apple-compact-tip">
          For richer offline speech, use Neural (Local) or install a Premium voice in iOS Settings → Accessibility → Spoken Content.
        </p>
      ) : null}
    </div>
  );
}

/** Keychain-backed Cartesia Sonic TTS settings form with collapsed Advanced voice ID. */
function IOSCartesiaVoicePanel({
  voiceConfig,
  cartesiaKeySaved,
  effectiveModelId,
  effectiveVoiceId,
  apiKeyInput,
  advancedOpen,
  busy,
  canSave,
  onApiKeyChange,
  onSelectModel,
  onToggleAdvanced,
  onVoiceIdChange,
  onSave,
  onClear,
}: {
  readonly voiceConfig: ElizaDirectVoiceConfig | undefined;
  readonly cartesiaKeySaved: boolean;
  readonly effectiveModelId: string;
  readonly effectiveVoiceId: string;
  readonly apiKeyInput: string;
  readonly advancedOpen: boolean;
  readonly busy: boolean;
  readonly canSave: boolean;
  readonly onApiKeyChange: (value: string) => void;
  readonly onSelectModel: (modelId: string) => void;
  readonly onToggleAdvanced: () => void;
  readonly onVoiceIdChange: (value: string) => void;
  readonly onSave: () => void;
  readonly onClear: () => void;
}) {
  const isDefaultVoice = effectiveVoiceId.trim() === "" || effectiveVoiceId.trim() === DEFAULT_CARTESIA_VOICE_ID;
  return (
    <div className="space-y-3" data-testid="ios-voice-cartesia-panel">
      <div className="space-y-1.5">
        <div className="flex items-center justify-between gap-2">
          <Label htmlFor="ios-direct-voice-api-key" className="text-xs font-medium text-muted-foreground">
            API Key
          </Label>
          {cartesiaKeySaved && voiceConfig?.maskedKey ? (
            <span className="truncate text-xs text-muted-foreground">
              Saved in Keychain: {voiceConfig.maskedKey}
            </span>
          ) : null}
        </div>
        <Input
          id="ios-direct-voice-api-key"
          aria-label="Cartesia API Key"
          type="password"
          className="h-10 text-sm"
          placeholder={cartesiaKeySaved ? "Enter new key to replace" : "sk_car_..."}
          value={apiKeyInput}
          onChange={(event) => onApiKeyChange(event.target.value)}
        />
      </div>

      <div className="space-y-1.5">
        <span className="block text-xs font-medium text-muted-foreground">Model</span>
        <div className="flex flex-wrap gap-1.5">
          {CARTESIA_MODEL_PRESETS.map((modelId) => (
            <Button
              key={modelId}
              size="sm"
              className="h-8 px-3 text-xs"
              variant={effectiveModelId === modelId ? "primary" : "secondary"}
              disabled={busy}
              onClick={() => onSelectModel(modelId)}
            >
              {modelId}
            </Button>
          ))}
        </div>
      </div>

      <div className="flex flex-wrap items-center gap-2">
        <Button size="sm" className="h-9 px-4 text-xs" loading={busy} disabled={!canSave} onClick={onSave}>
          Save
        </Button>
        {cartesiaKeySaved ? (
          <Button size="sm" variant="ghost" className="h-9 px-3 text-xs text-muted-foreground" disabled={busy} onClick={onClear}>
            Clear
          </Button>
        ) : null}
      </div>

      <div className="border-t border-border pt-2">
        <button
          type="button"
          aria-expanded={advancedOpen}
          className="flex items-center gap-1.5 text-xs font-medium text-muted-foreground hover:text-foreground"
          onClick={onToggleAdvanced}
        >
          <ChevronDown aria-hidden className={cn("size-3.5 transition-transform duration-fast", advancedOpen && "rotate-180")} />
          <span>Advanced · Voice: {isDefaultVoice ? "Alpha Default" : "Custom"}</span>
        </button>
        {advancedOpen ? (
          <div className="mt-2 space-y-1">
            <Label htmlFor="ios-direct-voice-id" className="text-xs font-medium text-muted-foreground">
              Custom Voice ID
            </Label>
            <Input
              id="ios-direct-voice-id"
              aria-label="Cartesia Voice ID"
              className="h-10 text-sm"
              placeholder={DEFAULT_CARTESIA_VOICE_ID}
              value={effectiveVoiceId}
              onChange={(event) => onVoiceIdChange(event.target.value)}
            />
          </div>
        ) : null}
      </div>
    </div>
  );
}

/** Keychain-backed OpenAI `gpt-4o-mini-tts` voice picker with optional LLM key reuse. */
function IOSOpenAiVoicePanel({
  voiceConfig,
  effectiveVoice,
  apiKeyInput,
  dedicatedKeySaved,
  llmFallbackSaved,
  showClear,
  busy,
  canSave,
  onSelectVoice,
  onApiKeyChange,
  onSave,
  onClear,
}: {
  readonly voiceConfig: ElizaDirectVoiceConfig | undefined;
  readonly effectiveVoice: string;
  readonly apiKeyInput: string;
  readonly dedicatedKeySaved: boolean;
  readonly llmFallbackSaved: boolean;
  readonly showClear: boolean;
  readonly busy: boolean;
  readonly canSave: boolean;
  readonly onSelectVoice: (voice: string) => void;
  readonly onApiKeyChange: (value: string) => void;
  readonly onSave: () => void;
  readonly onClear: () => void;
}) {
  return (
    <div className="space-y-3" data-testid="ios-voice-openai-panel">
      <div className="space-y-1.5">
        <span className="block text-xs font-medium text-muted-foreground">Voice</span>
        <div className="flex flex-wrap gap-1.5" role="group" aria-label="OpenAI voice">
          {OPENAI_TTS_VOICES.map((voice) => {
            const selected = effectiveVoice === voice;
            return (
              <Button
                key={voice}
                size="sm"
                className="h-8 px-3 text-xs"
                variant={selected ? "primary" : "secondary"}
                aria-pressed={selected}
                disabled={busy}
                onClick={() => onSelectVoice(voice)}
              >
                {voice}
              </Button>
            );
          })}
        </div>
      </div>

      <div className="space-y-1.5">
        <div className="flex items-center justify-between gap-2">
          <Label htmlFor="ios-direct-voice-openai-key" className="text-xs font-medium text-muted-foreground">
            API Key
          </Label>
          {dedicatedKeySaved && voiceConfig?.maskedKey ? (
            <span className="truncate text-xs text-muted-foreground">
              Saved in Keychain: {voiceConfig.maskedKey}
            </span>
          ) : llmFallbackSaved ? (
            <span className="truncate text-xs text-muted-foreground">
              Using saved OpenAI LLM key
            </span>
          ) : null}
        </div>
        <Input
          id="ios-direct-voice-openai-key"
          aria-label="OpenAI Voice API Key"
          type="password"
          className="h-10 text-sm"
          placeholder="Optional if OpenAI LLM key is saved"
          value={apiKeyInput}
          onChange={(event) => onApiKeyChange(event.target.value)}
        />
      </div>

      <div className="flex flex-wrap items-center gap-2">
        <Button size="sm" className="h-9 px-4 text-xs" loading={busy} disabled={!canSave} onClick={onSave}>
          Save
        </Button>
        {showClear ? (
          <Button size="sm" variant="ghost" className="h-9 px-3 text-xs text-muted-foreground" disabled={busy} onClick={onClear}>
            Clear
          </Button>
        ) : null}
      </div>
    </div>
  );
}

interface IosVoiceRowDerived {
  readonly localInstalled: boolean;
  readonly localDownloading: boolean;
  readonly activeEngine: IosVoiceEngineTab;
  readonly activeOpenAi: boolean;
  readonly effectiveLocalVoiceId: string;
  readonly bundleSizeMb: number;
  readonly sileroVadReady: boolean;
  readonly storedCartesiaModel: string;
  readonly storedCartesiaVoice: string;
  readonly storedOpenAiVoice: string;
  readonly cartesiaKeySaved: boolean;
  readonly openAiLlmFallbackSaved: boolean;
  readonly openAiDedicatedKeySaved: boolean;
  readonly openAiConfigured: boolean;
  readonly summarySubtitle: string;
  readonly summaryDotLabel: string;
}

function deriveIosVoiceRow(
  directKeyState: IosDirectKeyStoreState,
  localVoiceState: IosLocalVoiceStoreState,
): IosVoiceRowDerived {
  const voiceConfig = directKeyState.voiceConfig;
  const localVoiceStatus = localVoiceState.status;
  const localInstalled = Boolean(localVoiceStatus?.installed || voiceConfig?.localNeuralDownloaded);
  const localDownloading = Boolean(localVoiceStatus?.downloading);
  const resolvedProvider = voiceConfig?.provider;
  const activeNeural = resolvedProvider === "local_neural"
    || (localInstalled && voiceConfig?.preferredProvider === "local_neural");
  const activeCartesia = !activeNeural
    && Boolean(voiceConfig?.enabled && voiceConfig.configured && resolvedProvider === "cartesia");
  const activeOpenAi = !activeNeural && !activeCartesia && resolvedProvider === "openai";
  const activeEngine: IosVoiceEngineTab = activeNeural
    ? "local_neural"
    : activeCartesia
      ? "cartesia"
      : activeOpenAi
        ? "openai"
        : "apple";

  const effectiveLocalVoiceId = localVoiceStatus?.activeVoiceId
    || (resolvedProvider === "local_neural" && voiceConfig?.voiceId ? voiceConfig.voiceId : DEFAULT_LOCAL_NEURAL_VOICE_ID);
  const localVoiceShortName = shortLocalVoiceLabel(effectiveLocalVoiceId, localVoiceStatus?.voices);
  const localEngineTitle = localVoiceStatus?.activeEngine === "paradee" ? "Paradee Neural" : "Kokoro Neural";
  const bundleSizeMb = localVoiceStatus && localVoiceStatus.bundleSizeBytes > 0
    ? Math.floor(localVoiceStatus.bundleSizeBytes / (1024 * 1024))
    : DEFAULT_LOCAL_NEURAL_BUNDLE_MB;
  const sileroVadReady = Boolean(localVoiceStatus?.sileroVadInstalled || voiceConfig?.sileroVadActive);

  const storedCartesiaModel = voiceConfig?.modelId && voiceConfig.modelId.toLowerCase().startsWith("sonic")
    ? voiceConfig.modelId
    : DEFAULT_CARTESIA_MODEL_ID;
  const storedCartesiaVoice = voiceConfig?.provider === "cartesia" && voiceConfig.voiceId
    ? voiceConfig.voiceId
    : (voiceConfig?.voiceId && voiceConfig.voiceId.includes("-") ? voiceConfig.voiceId : DEFAULT_CARTESIA_VOICE_ID);
  const storedOpenAiVoice = voiceConfig?.openaiVoice
    || voiceConfig?.openAiVoiceId
    || (resolvedProvider === "openai" && voiceConfig?.voiceId ? voiceConfig.voiceId : DEFAULT_OPENAI_TTS_VOICE_ID);

  const hasMaskedKey = Boolean(voiceConfig?.maskedKey && voiceConfig.maskedKey.trim() !== "");
  const cartesiaKeySaved = Boolean(resolvedProvider === "cartesia" && voiceConfig?.configured)
    || Boolean(hasMaskedKey && !voiceConfig?.maskedKey.startsWith("sk-") && voiceConfig?.preferredProvider !== "openai");
  const openAiLlmFallbackSaved = Boolean(
    voiceConfig?.openAiFallbackKeyAvailable
    || (directKeyState.llmConfig?.configured && directKeyState.llmConfig.provider === "openai"),
  );
  const openAiDedicatedKeySaved = Boolean(resolvedProvider === "openai" && voiceConfig?.configured && hasMaskedKey)
    || Boolean(hasMaskedKey && voiceConfig?.maskedKey.startsWith("sk-"));
  const openAiConfigured = openAiDedicatedKeySaved || openAiLlmFallbackSaved;

  const summarySubtitle = activeNeural
    ? `${localEngineTitle} · ${localVoiceShortName}`
    : activeCartesia
      ? `Cartesia · ${storedCartesiaModel}`
      : activeOpenAi
        ? `OpenAI · ${storedOpenAiVoice}`
        : "Apple Voice";
  const summaryDotLabel = activeNeural
    ? "Neural"
    : activeCartesia
      ? "Cartesia"
      : activeOpenAi
        ? "OpenAI"
        : "Built-in";

  return {
    localInstalled,
    localDownloading,
    activeEngine,
    activeOpenAi,
    effectiveLocalVoiceId,
    bundleSizeMb,
    sileroVadReady,
    storedCartesiaModel,
    storedCartesiaVoice,
    storedOpenAiVoice,
    cartesiaKeySaved,
    openAiLlmFallbackSaved,
    openAiDedicatedKeySaved,
    openAiConfigured,
    summarySubtitle,
    summaryDotLabel,
  };
}

/** Compact collapsible 4-way Voice settings row (Neural, Apple, Cartesia, OpenAI) at the bottom of the iOS AI tab. */
function IOSCollapsibleVoiceRow({
  directKeyState,
  localVoiceState,
}: {
  readonly directKeyState: IosDirectKeyStoreState;
  readonly localVoiceState: IosLocalVoiceStoreState;
}) {
  const [expanded, setExpanded] = useState(false);
  const [selectedEngineOverride, setSelectedEngineOverride] = useState<IosVoiceEngineTab | undefined>(undefined);
  const [modelIdOverride, setModelIdOverride] = useState<string | undefined>(undefined);
  const [voiceIdOverride, setVoiceIdOverride] = useState<string | undefined>(undefined);
  const [apiKeyInput, setApiKeyInput] = useState("");
  const [openAiVoiceOverride, setOpenAiVoiceOverride] = useState<string | undefined>(undefined);
  const [openAiApiKeyInput, setOpenAiApiKeyInput] = useState("");
  const [advancedOpen, setAdvancedOpen] = useState(false);

  const voiceConfig = directKeyState.voiceConfig;
  const localVoiceBridgePresent = hasIosLocalVoiceBridge();
  const voiceBridgePresent = hasIosDirectVoiceBridge();
  const busy = directKeyState.voiceBusy;
  const derived = deriveIosVoiceRow(directKeyState, localVoiceState);
  const selectedEngine: IosVoiceEngineTab = selectedEngineOverride ?? derived.activeEngine;
  const effectiveCartesiaModelId = modelIdOverride ?? derived.storedCartesiaModel;
  const effectiveCartesiaVoiceId = voiceIdOverride ?? derived.storedCartesiaVoice;
  const effectiveOpenAiVoice = openAiVoiceOverride ?? derived.storedOpenAiVoice;

  const handleSelectEngine = async (engine: IosVoiceEngineTab) => {
    setSelectedEngineOverride(engine);
    if (engine === "local_neural" && derived.localInstalled && voiceBridgePresent && derived.activeEngine !== "local_neural") {
      await iosDirectKeyStore.saveVoiceConfig({
        enabled: false,
        provider: "local_neural",
        preferredProvider: "local_neural",
        voiceId: derived.effectiveLocalVoiceId,
      });
    } else if (engine === "apple" && voiceBridgePresent && (derived.activeEngine !== "apple" || voiceConfig?.enabled)) {
      await iosDirectKeyStore.saveVoiceConfig({ enabled: false, provider: "apple", preferredProvider: "apple" });
    } else if (engine === "cartesia" && voiceBridgePresent && derived.cartesiaKeySaved && derived.activeEngine !== "cartesia") {
      await iosDirectKeyStore.saveVoiceConfig({
        enabled: true,
        provider: "cartesia",
        preferredProvider: "cartesia",
        modelId: effectiveCartesiaModelId.trim() || DEFAULT_CARTESIA_MODEL_ID,
        voiceId: effectiveCartesiaVoiceId.trim() || DEFAULT_CARTESIA_VOICE_ID,
      });
    } else if (engine === "openai" && voiceBridgePresent && derived.openAiDedicatedKeySaved && derived.activeEngine !== "openai") {
      await iosDirectKeyStore.saveVoiceConfig({
        enabled: true,
        provider: "openai",
        preferredProvider: "openai",
        modelId: DEFAULT_OPENAI_TTS_MODEL_ID,
        voiceId: effectiveOpenAiVoice,
        openaiVoice: effectiveOpenAiVoice,
      });
    }
  };

  const handleSaveCartesia = async () => {
    const ok = await iosDirectKeyStore.saveVoiceConfig({
      enabled: true,
      provider: "cartesia",
      preferredProvider: "cartesia",
      modelId: effectiveCartesiaModelId.trim() || DEFAULT_CARTESIA_MODEL_ID,
      voiceId: effectiveCartesiaVoiceId.trim() || DEFAULT_CARTESIA_VOICE_ID,
      ...(apiKeyInput.trim() ? { apiKey: apiKeyInput.trim() } : {}),
    });
    if (!ok) return;
    setApiKeyInput("");
    setModelIdOverride(undefined);
    setVoiceIdOverride(undefined);
    setSelectedEngineOverride(undefined);
  };

  const handleClearCartesia = async () => {
    const ok = await iosDirectKeyStore.saveVoiceConfig({ enabled: false, clearKey: true, preferredProvider: "auto" });
    if (!ok) return;
    setApiKeyInput("");
    setModelIdOverride(undefined);
    setVoiceIdOverride(undefined);
    setSelectedEngineOverride(derived.localInstalled ? "local_neural" : "apple");
  };

  const handleSaveOpenAi = async () => {
    const ok = await iosDirectKeyStore.saveVoiceConfig({
      enabled: true,
      provider: "openai",
      preferredProvider: "openai",
      modelId: DEFAULT_OPENAI_TTS_MODEL_ID,
      voiceId: effectiveOpenAiVoice,
      openaiVoice: effectiveOpenAiVoice,
      ...(openAiApiKeyInput.trim() ? { apiKey: openAiApiKeyInput.trim() } : {}),
    });
    if (!ok) return;
    setOpenAiApiKeyInput("");
    setOpenAiVoiceOverride(undefined);
    setSelectedEngineOverride(undefined);
  };

  const handleClearOpenAi = async () => {
    const ok = await iosDirectKeyStore.saveVoiceConfig({ enabled: false, clearKey: true, preferredProvider: "auto" });
    if (!ok) return;
    setOpenAiApiKeyInput("");
    setOpenAiVoiceOverride(undefined);
    setSelectedEngineOverride(derived.localInstalled ? "local_neural" : "apple");
  };

  const canSaveCartesia = voiceBridgePresent && !busy && (apiKeyInput.trim() !== "" || derived.cartesiaKeySaved);
  const canSaveOpenAi = voiceBridgePresent && !busy && (openAiApiKeyInput.trim() !== "" || derived.openAiConfigured);
  const voiceNotice = localVoiceState.notice ?? directKeyState.voiceNotice;

  return (
    <Card className="gap-0 overflow-hidden p-0" data-testid="ios-direct-voice-card">
      <button
        type="button"
        aria-expanded={expanded}
        data-testid="ios-voice-toggle"
        className="flex min-h-12 w-full items-center justify-between gap-3 px-3.5 py-2 text-left transition-colors duration-fast ease-standard hover:bg-accent/50"
        onClick={() => setExpanded((prev) => !prev)}
      >
        <div className="flex min-w-0 items-center gap-2.5">
          <Volume2 aria-hidden className="size-4 shrink-0 text-muted-foreground" />
          <div className="min-w-0">
            <p className="text-sm font-medium leading-snug text-foreground">Voice</p>
            <p className="truncate text-xs leading-snug text-muted-foreground">{derived.summarySubtitle}</p>
          </div>
        </div>
        <div className="flex shrink-0 items-center gap-2">
          <StatusDot status="ok" label={derived.summaryDotLabel} showLabel className="text-xs font-medium text-muted-foreground" />
          {expanded
            ? <ChevronDown aria-hidden className="size-4 text-muted-foreground" />
            : <ChevronRight aria-hidden className="size-4 text-muted-foreground" />}
        </div>
      </button>

      {expanded ? (
        <div className="space-y-3 border-t border-border px-3.5 py-3" data-testid="ios-voice-panel">
          {voiceNotice ? (
            <Banner
              variant={voiceNotice.variant}
              action={(
                <Button
                  size="sm"
                  variant="ghost"
                  onClick={() => {
                    iosLocalVoiceStore.dismissNotice();
                    iosDirectKeyStore.dismissVoiceNotice();
                  }}
                >
                  Dismiss
                </Button>
              )}
            >
              {voiceNotice.text}
            </Banner>
          ) : null}

          <div
            role="group"
            aria-label="Voice engine"
            className="grid grid-cols-4 gap-1 rounded-segment bg-muted/60 p-1"
            data-testid="ios-voice-engine-picker"
          >
            {IOS_VOICE_SEGMENTS.map((segment) => {
              const selected = selectedEngine === segment.id;
              const disabled = (segment.id === "cartesia" || segment.id === "openai") && !voiceBridgePresent;
              return (
                <button
                  key={segment.id}
                  type="button"
                  aria-pressed={selected}
                  disabled={disabled}
                  className={cn(
                    "flex h-8 items-center justify-center rounded-segment-option px-1.5 text-xs font-semibold whitespace-nowrap transition-colors duration-fast ease-standard disabled:opacity-50",
                    selected
                      ? "bg-background text-foreground shadow-sm"
                      : "text-muted-foreground hover:text-foreground",
                  )}
                  onClick={() => { void handleSelectEngine(segment.id); }}
                >
                  {segment.label}
                </button>
              );
            })}
          </div>

          {selectedEngine === "local_neural" ? (
            <IOSNeuralVoicePanel
              localVoiceState={localVoiceState}
              localInstalled={derived.localInstalled}
              localDownloading={derived.localDownloading}
              localVoiceBridgePresent={localVoiceBridgePresent}
              effectiveLocalVoiceId={derived.effectiveLocalVoiceId}
              bundleSizeMb={derived.bundleSizeMb}
              sileroVadReady={derived.sileroVadReady}
            />
          ) : null}

          {selectedEngine === "apple" ? <IOSAppleVoicePanel voiceConfig={voiceConfig} /> : null}

          {selectedEngine === "cartesia" ? (
            <IOSCartesiaVoicePanel
              voiceConfig={voiceConfig}
              cartesiaKeySaved={derived.cartesiaKeySaved}
              effectiveModelId={effectiveCartesiaModelId}
              effectiveVoiceId={effectiveCartesiaVoiceId}
              apiKeyInput={apiKeyInput}
              advancedOpen={advancedOpen}
              busy={busy}
              canSave={canSaveCartesia}
              onApiKeyChange={setApiKeyInput}
              onSelectModel={setModelIdOverride}
              onToggleAdvanced={() => setAdvancedOpen((prev) => !prev)}
              onVoiceIdChange={setVoiceIdOverride}
              onSave={() => { void handleSaveCartesia(); }}
              onClear={() => { void handleClearCartesia(); }}
            />
          ) : null}

          {selectedEngine === "openai" ? (
            <IOSOpenAiVoicePanel
              voiceConfig={voiceConfig}
              effectiveVoice={effectiveOpenAiVoice}
              apiKeyInput={openAiApiKeyInput}
              dedicatedKeySaved={derived.openAiDedicatedKeySaved}
              llmFallbackSaved={derived.openAiLlmFallbackSaved}
              showClear={derived.activeOpenAi || derived.openAiDedicatedKeySaved}
              busy={busy}
              canSave={canSaveOpenAi}
              onSelectVoice={setOpenAiVoiceOverride}
              onApiKeyChange={setOpenAiApiKeyInput}
              onSave={() => { void handleSaveOpenAi(); }}
              onClear={() => { void handleClearOpenAi(); }}
            />
          ) : null}
        </div>
      ) : null}
    </Card>
  );
}

/** Dedicated cohesive iOS AI & Voice control center replacing stacked desktop/Android cards. */
function IOSProviderExperience({
  runtime,
  turn,
  aiMode,
  providerMode,
  signedInContact,
  providerError,
  providerChoiceOpen,
  providerOffer,
  canUseCloud,
  onUseCloud,
  onConfirmChoice,
  onDeclineChoice,
}: {
  readonly runtime: AccountRuntime;
  readonly turn: ProviderTurn;
  readonly aiMode: AiMode;
  readonly providerMode: Mode;
  readonly signedInContact: string | undefined;
  readonly providerError: string | undefined;
  readonly providerChoiceOpen: boolean;
  readonly providerOffer: Offer;
  readonly canUseCloud: boolean;
  readonly onUseCloud: () => void;
  readonly onConfirmChoice: (() => void) | undefined;
  readonly onDeclineChoice: () => void;
}) {
  const localLlmState = useSyncExternalStore(
    iosLocalLlmStore.subscribe,
    iosLocalLlmStore.snapshot,
    iosLocalLlmStore.snapshot,
  );
  const directKeyState = useSyncExternalStore(
    iosDirectKeyStore.subscribe,
    iosDirectKeyStore.snapshot,
    iosDirectKeyStore.snapshot,
  );
  const localVoiceState = useSyncExternalStore(
    iosLocalVoiceStore.subscribe,
    iosLocalVoiceStore.snapshot,
    iosLocalVoiceStore.snapshot,
  );
  const hostState = useSyncExternalStore(
    iosHostStore.subscribe,
    iosHostStore.snapshot,
    iosHostStore.snapshot,
  );
  const [manualMode, setManualMode] = useState<IosAiModeTab | undefined>(undefined);
  const [cloudChosen, setCloudChosen] = useState(false);

  const activeChatModelId = localLlmState.status !== undefined
    ? localLlmState.status.activeModelId
    : (localLlmState.catalog?.activeModelId ?? null);
  const cloudActive = aiMode === "cloud" && (providerMode === "CloudAi" || cloudChosen);
  const summary = computeIosLiveAiSummary({
    hostMode: hostState.host.mode,
    pairedMacName: hostState.pairedMacName,
    directLlmConfig: directKeyState.llmConfig,
    cloudActive,
    activeChatModelId,
    models: localLlmState.catalog?.models ?? [],
  });
  const selectedMode: IosAiModeTab = manualMode ?? summary.mode;
  const directLlmEnabled = Boolean(directKeyState.llmConfig?.enabled);

  return (
    <div className="space-y-2.5" data-testid="ios-provider-experience">
      {providerError ? <Banner variant="destructive">{providerError}</Banner> : null}

      <Card className="gap-2 p-2.5" data-testid="ios-ai-control-header">
        <div className="flex items-center gap-2 px-1" data-testid="ios-active-engine-banner">
          <StatusDot status="ok" label={summary.headerLabel} />
          <span className="truncate text-sm font-semibold text-foreground">{summary.headerLabel}</span>
        </div>
        <div
          role="group"
          aria-label="AI mode"
          className="grid grid-cols-4 gap-1 rounded-segment bg-muted/60 p-1"
          data-testid="ios-mode-picker"
        >
          {IOS_MODE_SEGMENTS.map((segment) => {
            const selected = selectedMode === segment.id;
            return (
              <button
                key={segment.id}
                type="button"
                aria-pressed={selected}
                className={cn(
                  "flex h-8 items-center justify-center rounded-segment-option px-1.5 text-xs font-semibold whitespace-nowrap transition-colors duration-fast ease-standard",
                  selected
                    ? "bg-background text-foreground shadow-sm"
                    : "text-muted-foreground hover:text-foreground",
                )}
                onClick={() => setManualMode(segment.id)}
              >
                {segment.label}
              </button>
            );
          })}
        </div>
      </Card>

      {selectedMode === "on-device" ? (
        <IOSOnDevicePanel
          turn={turn}
          activeMode={summary.mode}
          localLlmState={localLlmState}
          directLlmEnabled={directLlmEnabled}
          hostMode={hostState.host.mode}
          remoteUrl={hostState.host.remoteUrl}
          runtime={runtime}
          onActivatedOnDevice={() => {
            setCloudChosen(false);
            setManualMode(undefined);
          }}
        />
      ) : null}

      {selectedMode === "api-key" ? (
        <IOSApiKeyPanel
          turn={turn}
          directKeyState={directKeyState}
          hostMode={hostState.host.mode}
          remoteUrl={hostState.host.remoteUrl}
          runtime={runtime}
          onActivatedApiKey={() => {
            setCloudChosen(false);
            setManualMode(undefined);
          }}
        />
      ) : null}

      {selectedMode === "mac" ? (
        <IOSMacPanel
          turn={turn}
          hostState={hostState}
          onPairedChanged={() => {
            setCloudChosen(false);
            setManualMode(undefined);
          }}
        />
      ) : null}

      {selectedMode === "cloud" ? (
        <IOSCloudPanel
          turn={turn}
          activeMode={summary.mode}
          signedInContact={signedInContact}
          directLlmEnabled={directLlmEnabled}
          hostMode={hostState.host.mode}
          remoteUrl={hostState.host.remoteUrl}
          runtime={runtime}
          canUseCloud={canUseCloud}
          onUseCloud={onUseCloud}
          onActivatedCloud={() => {
            setCloudChosen(true);
            setManualMode(undefined);
          }}
        />
      ) : null}

      <IOSCollapsibleVoiceRow directKeyState={directKeyState} localVoiceState={localVoiceState} />

      <ConfirmDialog
        open={providerChoiceOpen}
        title="Switch to Alpha Cloud?"
        {...(onConfirmChoice ? { confirmLabel: "Confirm", onConfirm: onConfirmChoice } : { cancelLabel: "Cancel" })}
        onCancel={onDeclineChoice}
      >
        <p>{offerDescription(providerOffer)}</p>
      </ConfirmDialog>
    </div>
  );
}

/** Curated on-device GGUF model catalog and download/activation controls. */
function LocalModelsSection({
  runtime,
  localLlm,
  turn,
}: {
  readonly runtime: AccountRuntime;
  readonly localLlm: LocalLlmController;
  readonly turn: ProviderTurn;
}) {
  const { status: llmStatus, models } = localLlm.catalog;
  const deleteTarget = models.find((model) => model.id === localLlm.deletePromptModelId && model.downloaded);
  return (
    <>
      {localLlm.notice ? (
        <Banner
          variant={localLlm.meteredPromptModelId ? "warn" : "info"}
          action={(
            <div className="flex flex-wrap gap-2">
              {localLlm.meteredPromptModelId ? (
                <Button
                  size="sm"
                  variant="secondary"
                  onClick={() => {
                    const target = localLlm.meteredPromptModelId;
                    if (target) void localLlm.download(target, true);
                  }}
                >
                  Download on cellular
                </Button>
              ) : null}
              <Button size="sm" variant="ghost" onClick={localLlm.dismissNotice}>
                Dismiss
              </Button>
            </div>
          )}
        >
          {localLlm.notice}
        </Banner>
      ) : null}

      <ListGroup heading="On-device models">
        {llmStatus.totalRamMb > 0 ? (
          <div className="flex flex-wrap items-center justify-between gap-2 px-4 py-2 text-caption text-muted-foreground">
            <span className="flex items-center gap-1.5">
              <HardDrive aria-hidden className="size-3.5 shrink-0" />
              {(llmStatus.totalRamMb / 1024).toFixed(1)} GB RAM · {(llmStatus.freeDiskMb / 1024).toFixed(1)} GB free
            </span>
            {llmStatus.metered ? <StatusDot status="warn" label="Metered" showLabel /> : null}
          </div>
        ) : null}
        {models.map((model) => {
          const blocked = insufficientLocalModelRam(localLlm.catalog, model.id);
          const badge = fitBadge(model, blocked);
          const busy = localLlm.busyModelId === model.id;
          const downloading = model.installPhase === "downloading" || model.installPhase === "verifying";
          const detailParts = [
            formatGigabytes(model.sizeBytes),
            model.license,
            model.recommended && !blocked ? "Recommended" : model.role === "embedding" ? "Embeddings" : undefined,
            blocked ? undefined : model.fitReason,
          ].filter(Boolean);
          return (
            <div key={model.id} className="border-t border-border first:border-t-0">
              <ListRow
                title={model.name}
                detail={detailParts.join(" · ")}
                trailing={<StatusDot status={badge.status} label={badge.label} showLabel />}
              />
              {downloading ? (
                <div className="px-4 pb-2">
                  <Progress
                    aria-label={`Downloading ${model.name}`}
                    value={model.installPhase === "verifying" ? null : (model.downloadProgress ?? 0)}
                  />
                </div>
              ) : null}
              {model.lastError ? (
                <p className="px-4 pb-1 text-caption text-status-error">{model.lastError}</p>
              ) : null}
              <div className="flex flex-wrap gap-2 px-4 pb-3">
                {downloading ? (
                  <Button
                    size="sm"
                    variant="secondary"
                    disabled={busy}
                    onClick={() => { void localLlm.cancelDownload(model.id); }}
                  >
                    Cancel download
                  </Button>
                ) : !model.downloaded ? (
                  <Button
                    size="sm"
                    variant={model.recommended && !blocked ? "primary" : "secondary"}
                    loading={busy}
                    disabled={busy || blocked || localLlm.loading}
                    onClick={() => { void localLlm.download(model.id, false); }}
                  >
                    {model.installPhase === "partial" || model.installPhase === "cancelled" ? "Resume download" : "Download"}
                  </Button>
                ) : (
                  <>
                    {!model.active && model.role === "chat" ? (
                      <Button
                        size="sm"
                        loading={busy}
                        {...turn.change(() => {
                          void localLlm.activate(model.id).then((ok) => {
                            if (ok) void setAccountAiMode(runtime, "local", model.id);
                          });
                        }, busy || blocked || localLlm.loading)}
                      >
                        Activate
                      </Button>
                    ) : null}
                    {model.active ? (
                      <Button
                        size="sm"
                        variant="secondary"
                        loading={busy}
                        {...turn.change(localLlm.unload, busy)}
                      >
                        Unload
                      </Button>
                    ) : null}
                    <Button
                      size="sm"
                      variant="ghost"
                      disabled={busy || (model.active && turn.busy)}
                      onClick={() => { localLlm.askDelete(model.id); }}
                    >
                      Delete
                    </Button>
                  </>
                )}
              </div>
            </div>
          );
        })}
      </ListGroup>

      <ConfirmDialog screen="asks"
        open={deleteTarget !== undefined}
        title={deleteTarget ? `Delete ${deleteTarget.name}?` : "Delete model?"}
        destructive
        {...(deleteTarget?.active && turn.busy ? { cancelLabel: "Cancel" } : {
          confirmLabel: "Delete model",
          onConfirm: () => { if (!deleteTarget?.active || !turn.replying()) void localLlm.confirmDelete(); },
        })}
        onCancel={localLlm.cancelDelete}
      >
        {deleteTarget
          ? `Removes ${formatGigabytes(deleteTarget.sizeBytes)} from this phone.`
          : undefined}
      </ConfirmDialog>
    </>
  );
}

function VoiceModeCard({
  runtime,
  voiceMode,
  signedIn,
  canBeginSignIn,
  onBeginSignIn,
}: {
  readonly runtime: AccountRuntime;
  readonly voiceMode: "local" | "cloud";
  readonly signedIn: boolean;
  readonly canBeginSignIn: boolean;
  readonly onBeginSignIn: () => void;
}) {
  const localSpeechReady = nativeReadingAvailable();
  // spec/app/voice/index.md, "The owner can agree to network speech, or withdraw, in Settings while no conversation runs"
  const choice = runtime.cachedContext === undefined ? undefined : runtime.runSync(AccountShelf).voiceChoice;
  const busy = () => choice?.get()?.busy() ?? false;
  const locked = useSyncExternalStore(choice?.subscribe ?? noopSubscribe, busy, busy);
  const voiceCloudFallback = voiceMode === "cloud" && !signedIn;
  const voiceDotStatus: "ok" | "warn" = voiceCloudFallback ? "warn" : "ok";
  const voiceDotLabel = voiceMode === "local"
    ? "On-device"
    : voiceCloudFallback
      ? "On-device fallback"
      : "Alpha Cloud";
  return (
    <Card className="space-y-3 p-4" data-alpha-voice-selector="">
      <div className="flex items-center justify-between gap-2">
        <CardTitle>Voice</CardTitle>
        <StatusDot status={voiceDotStatus} label={voiceDotLabel} showLabel />
      </div>
      {locked ? <p className="text-caption text-muted-foreground">Finish Talk or dictation before changing voice.</p> : null}
      <div className="flex flex-wrap gap-2">
        <Button
          variant={voiceMode === "local" ? "primary" : "secondary"}
          size="sm"
          aria-label="Local voice: On-Device (Paradee)"
          aria-pressed={voiceMode === "local"}
          disabled={locked}
          onClick={() => { if (!busy()) void setAccountVoiceMode(runtime, "local"); }}
        >
          On-Device (Paradee)
        </Button>
        <Button
          variant={voiceMode === "cloud" ? "primary" : "secondary"}
          size="sm"
          aria-label="Cloud voice: Alpha Cloud"
          aria-pressed={voiceMode === "cloud"}
          disabled={locked}
          onClick={() => { if (!busy()) void setAccountVoiceMode(runtime, "cloud"); }}
        >
          Alpha Cloud
        </Button>
      </div>
      <div className="flex items-center justify-between gap-2 text-caption text-muted-foreground">
        <StatusDot
          status={localSpeechReady ? "ok" : "off"}
          label={localSpeechReady ? "Paradee TTS & STT ready" : "Paradee TTS & STT on phone"}
          showLabel
        />
        {voiceCloudFallback && canBeginSignIn ? (
          <Button size="sm" variant="secondary" onClick={onBeginSignIn}>
            Sign in
          </Button>
        ) : null}
      </div>
    </Card>
  );
}

const openTextEvent = { type: "openKeyForm", kind: "TextKey" } as const;
const openVoiceEvent = { type: "openKeyForm", kind: "VoiceKey" } as const;
const useCloudEvent = { type: "offer", what: "UseCloud", origin: "ByOwner" } as const;
const useOwnEvent = { type: "offer", what: "UseText", origin: "ByOwner" } as const;
const beginSignInEvent = { type: "begin", origin: "ByOwner" } as const;

function useAccountProvider(runtime: AccountRuntime) {
  return useTimed(runtime, useProvider);
}

function ProviderKeyForm({ provider }: { readonly provider: ReturnType<typeof useAccountProvider> }) {
  const [keyInput, setKeyInput] = useState("");
  const state = provider.state;
  if (!state?.form) return null;
  const enterKeyEvent = { type: "enterKey", key: Schema.decodeUnknownSync(ProviderSchemas.SecretKey)(keyInput) } as const;
  const canEnterKey = keyInput.trim() !== "" && provider.can(enterKeyEvent) &&
    (!registered("AlphaProviderKeys") || state.report.status === "Loaded");

  return (
    <Card className="space-y-3 p-4">
      <CardTitle>{state.kind === "VoiceKey" ? "Enter voice key" : "Enter Cerebras key"}</CardTitle>
      <form
        noValidate
        className="space-y-3"
        onSubmit={(event) => {
          event.preventDefault();
          if (!canEnterKey) return;
          setKeyInput("");
          void provider.send(enterKeyEvent);
        }}
      >
        <div className="space-y-1.5">
          {registered("AlphaProviderKeys") ? (
            <p className="text-sm text-muted-foreground">
              {state.kind === "VoiceKey" ? "Cartesia" : "Cerebras"} will receive this key to check it. You decide whether to save it after the check.
            </p>
          ) : null}
          <Label htmlFor="account-provider-key">
            {state.kind === "VoiceKey" ? "Voice API key" : "Cerebras API key"}
          </Label>
          <Input
            id="account-provider-key"
            type="password"
            autoComplete="off"
            autoCapitalize="none"
            spellCheck={false}
            disabled={state.work === "CheckingKey"}
            placeholder={state.kind === "VoiceKey" ? "sk_car_..." : "csk-..."}
            value={keyInput}
            onChange={(event) => setKeyInput(event.target.value)}
          />
        </div>
        <div className="flex flex-wrap gap-2">
          <Button
            type="submit"
            loading={state.work === "CheckingKey"}
            disabled={!canEnterKey}
          >
            Check key
          </Button>
          {state.work === "CheckingKey" ? (
            <Button variant="secondary" onClick={() => { void provider.send({ type: "withdrawKey" }); }}>
              Back
            </Button>
          ) : (
            <Button variant="secondary" onClick={() => { void provider.send({ type: "closeKeyForm" }); }}>
              Cancel
            </Button>
          )}
        </div>
      </form>
    </Card>
  );
}

/** Independent Language Model and Voice provider switchers, local GGUF catalog, and API key management UI. */
export function ProviderView({ runtime }: { readonly runtime: AccountRuntime }) {
  const provider = useAccountProvider(runtime);
  const turn = useProviderTurn(runtime);
  const session = useTimed(runtime, useSession);
  const signIn = useTimed(runtime, useSignIn);
  const shelf = useAccountShelf(runtime);
  const localLlm = useLocalLlmCatalog(runtime);
  const state = provider.state;
  if (!state) return null;

  const currentError = troubleText[state.trouble];
  const choose = (busy: boolean) => ({ type: "choose", busy, origin: "ByOwner", now: untimed } as const);
  const confirmChoice = provider.can(choose(turn.busy)) ? () => { void provider.send(choose(turn.replying())); } : undefined;
  const remove = (kind: Kind, busy: boolean) => ({ type: "removeKey", kind, busy, origin: "ByOwner", now: untimed } as const);

  if (isIOS()) {
    const signedInContact = shelf.identity?.email || shelf.identity?.phone || shelf.identity?.userId || undefined;
    return (
      <IOSProviderExperience
        runtime={runtime}
        turn={turn}
        aiMode={shelf.aiMode}
        providerMode={state.mode}
        signedInContact={signedInContact}
        providerError={currentError}
        providerChoiceOpen={state.choice.showing}
        providerOffer={state.offer}
        canUseCloud={state.mode !== "CloudAi" && provider.can(useCloudEvent)}
        onUseCloud={() => { void provider.send(useCloudEvent); }}
        onConfirmChoice={confirmChoice}
        onDeclineChoice={() => { void provider.send({ type: "decline" }); }}
      />
    );
  }

  const signedIn = session.state !== undefined && session.state.account > 0 && session.state.known;
  const aiMode = shelf.aiMode;
  const voiceMode = shelf.voiceMode;

  const llmNeedsSignIn = aiMode === "cloud" && !signedIn;
  const selectedNeedsRam = insufficientLocalModelRam(localLlm.catalog, shelf.localModel);
  const unknown = registered("AlphaProviderKeys") && state.report.status !== "Loaded";
  const checking = state.report.status === "Loading";
  const pendingLabel = checking ? "Checking…" : "Unconfirmed";
  const directEngine = aiMode === "own-key";
  const saveOnly = { type: "saveOnly", directEngine } as const;
  const missingTextKey = directEngine && !state.text && !shelf.otherTextKey;
  const llmDotStatus: "ok" | "warn" = unknown || llmNeedsSignIn || missingTextKey || (aiMode === "local" && selectedNeedsRam) ? "warn" : "ok";
  const llmDotLabel = unknown ? pendingLabel : missingTextKey ? "Key needed" : aiMode === "local"
    ? selectedNeedsRam ? "Needs more RAM" : "On-device"
    : aiMode === "own-key"
      ? shelf.otherTextKey ? "Another provider" : "Own key selected"
      : llmNeedsSignIn
        ? "Sign in needed"
        : "Alpha Cloud";

  return (
    <div className="space-y-3">
      {currentError ? <Banner variant="destructive">{currentError}</Banner> : null}

      {unknown && !checking ? (
        <Banner
          variant="info"
          action={<Button size="sm" variant="secondary" disabled={!provider.can({ type: "askReport" })} onClick={() => { void provider.send({ type: "askReport" }); }}>Refresh provider</Button>}
        >
          Could not confirm which provider and keys are saved.
        </Banner>
      ) : null}
      <Card className="space-y-3 p-4" data-alpha-llm-selector="">
        <div className="flex items-center justify-between gap-2">
          <CardTitle>Language Model</CardTitle>
          <StatusDot status={llmDotStatus} label={llmDotLabel} showLabel />
        </div>
        {aiMode === "local" ? (
          <p className="flex items-center gap-1.5 text-sm text-muted-foreground">
            <Cpu aria-hidden className="size-4 shrink-0" />
            <span className="truncate">{formatLocalModelName(shelf.localModel, localLlm.catalog.models)}</span>
          </p>
        ) : null}
        <div className="flex flex-wrap gap-2">
          <Button
            variant={aiMode === "local" ? "primary" : "secondary"}
            size="sm"
            aria-pressed={aiMode === "local"}
            {...turn.change(
              () => setAccountAiMode(runtime, "local", shelf.localModel).then(() => { localLlm.refresh(); }),
              state.work !== "Resting" || state.choice.showing || selectedNeedsRam || (localLlm.loading && registered("AlphaLocalLlm")),
            )}
          >
            On-Device (Gemma 4)
          </Button>
          <Button
            variant={aiMode === "cloud" ? "primary" : "secondary"}
            size="sm"
            aria-pressed={aiMode === "cloud"}
            {...turn.change(
              () => provider.send(useCloudEvent),
              !provider.can(useCloudEvent) || (aiMode === "cloud" && state.mode === "CloudAi"),
            )}
          >
            Alpha Cloud
          </Button>
          <Button
            variant={aiMode === "own-key" ? "primary" : "secondary"}
            size="sm"
            aria-pressed={aiMode === "own-key"}
            disabled={unknown || shelf.otherTextKey || (state.text
              ? turn.busy || !provider.can(useOwnEvent) || (aiMode === "own-key" && state.mode === "OwnKey")
              : !provider.can(openTextEvent))}
            onClick={() => {
              if (state.text) {
                if (!turn.replying() && provider.can(useOwnEvent)) void provider.send(useOwnEvent);
              } else if (provider.can(openTextEvent)) {
                void provider.send(openTextEvent);
              }
            }}
          >
            Own API Key
          </Button>
        </div>
        {llmNeedsSignIn && signIn.can(beginSignInEvent) ? (
          <div className="flex items-center justify-between gap-2 pt-1">
            <span className="text-caption text-muted-foreground">Sign in for Alpha Cloud</span>
            <Button size="sm" variant="secondary" onClick={() => { void signIn.send(beginSignInEvent); }}>
              Sign in
            </Button>
          </div>
        ) : null}
      </Card>

      <VoiceModeCard
        runtime={runtime}
        voiceMode={voiceMode}
        signedIn={signedIn}
        canBeginSignIn={signIn.can(beginSignInEvent)}
        onBeginSignIn={() => { void signIn.send(beginSignInEvent); }}
      />

      <LocalModelsSection runtime={runtime} localLlm={localLlm} turn={turn} />

      <ListGroup heading="Saved keys">
        <ListRow
          title="Cerebras text key"
          trailing={<StatusDot status={unknown ? "warn" : state.text ? "ok" : "off"} label={unknown ? pendingLabel : shelf.otherTextKey ? "Another provider" : state.text ? "Saved" : "None"} showLabel />}
        />
        <div className="flex flex-wrap gap-2 px-4 py-2">
          <Button
            variant="secondary"
            size="sm"
            disabled={unknown || shelf.otherTextKey || !provider.can(openTextEvent)}
            onClick={() => { void provider.send(openTextEvent); }}
          >
            {!unknown && state.text ? "Replace" : "Add key"}
          </Button>
          {!unknown && state.text ? (
            <Button
              variant="ghost"
              size="sm"
              disabled={!provider.can(remove("TextKey", turn.busy))}
              onClick={() => { void provider.send(remove("TextKey", turn.replying())); }}
            >
              Remove
            </Button>
          ) : null}
        </div>

        <ListRow
          title="Voice key"
          trailing={<StatusDot status={unknown ? "warn" : state.voice ? "ok" : "off"} label={unknown ? pendingLabel : shelf.otherVoiceKey ? "Another provider" : state.voice ? "Saved" : "None"} showLabel />}
        />
        <div className="flex flex-wrap gap-2 px-4 py-2">
          <Button
            variant="secondary"
            size="sm"
            disabled={unknown || shelf.otherVoiceKey || !provider.can(openVoiceEvent)}
            onClick={() => { void provider.send(openVoiceEvent); }}
          >
            {!unknown && state.voice ? "Replace" : "Add key"}
          </Button>
          {!unknown && state.voice ? (
            <Button
              variant="ghost"
              size="sm"
              disabled={!provider.can(remove("VoiceKey", turn.busy))}
              onClick={() => { void provider.send(remove("VoiceKey", turn.replying())); }}
            >
              Remove
            </Button>
          ) : null}
        </div>
      </ListGroup>

      {state.form ? <ProviderKeyForm key={state.kind} provider={provider} /> : null}

      {state.work === "Waiting" ? (
        <Banner
          variant="info"
          action={<Button size="sm" variant="secondary" onClick={() => { void provider.send({ type: "stopWaiting" }); }}>Cancel</Button>}
        >
          Applying provider change…
        </Banner>
      ) : null}

      <ConfirmDialog
        open={state.choice.showing}
        title={state.offer === "UseCloud" ? "Switch to Alpha Cloud?" : state.offer === "UseVoice" ? "Save voice key?" : state.offer === "SaveText" ? "Save Cerebras key without switching?" : "Use your Cerebras key?"}
        {...(confirmChoice ? {
          confirmLabel: state.offer === "UseVoice" ? "Save voice key" : state.offer === "SaveText" ? "Save key" : "Confirm",
          onConfirm: confirmChoice,
        } : { cancelLabel: "Cancel" })}
        onCancel={() => { void provider.send({ type: "decline" }); }}
      >
        <div className="space-y-2">
          <p>{offerDescription(state.offer)}</p>
          {provider.can(saveOnly) ? (
            <Button size="sm" variant="secondary" onClick={() => { void provider.send(saveOnly); }}>
              Save without switching
            </Button>
          ) : null}
        </div>
      </ConfirmDialog>
    </div>
  );
}
