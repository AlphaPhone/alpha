// spec/app/assistant/reply.md, "A failed reply offers the fix the agent named, and a limit reached shows its live wait, never sending the message again"; spec/app/account/provider.md, "Story: See where my requests go"
import { Effect } from "effect";
import type * as KeyValueStore from "effect/persistence/KeyValueStore";
import { useSyncExternalStore } from "react";
import {
  AI_MODE_KEY,
  type Agent,
  LLM_MODE_KEY,
  LOCAL_MODEL_KEY,
  type LocalLlmCatalogSnapshot,
  type LocalLlmDownloadProgress,
  type LocalLlmModel,
  insufficientLocalModelRam,
  readLocalLlmCatalog,
  readStoredLlmMode,
  registered,
  subscribeLocalLlmProgress,
  subscribeSharedPreferences,
} from "../platform/index.vibe";

const LOCAL_LLM_PLUGIN = "AlphaLocalLlm";

const shortModelNames: Readonly<Record<string, string>> = {
  "gemma-4-e2b-it-q4": "Gemma 4 E2B",
  "qwen3.5-4b-q4": "Qwen 3.5 4B",
  "gemma-4-e4b-it-q2xl": "Gemma 4 E4B",
};

/** What Ask Alpha needs to know about an on-device chat model when a live reply fails with `ProviderIssue`. */
export type LocalModelReadiness =
  | { readonly kind: "ready" }
  | { readonly kind: "downloading"; readonly modelId: string; readonly modelName: string; readonly percent: number }
  | { readonly kind: "verifying"; readonly modelId: string; readonly modelName: string }
  | { readonly kind: "notDownloaded"; readonly modelId: string; readonly modelName: string; readonly metered: boolean }
  | { readonly kind: "insufficientMemory"; readonly modelId: string; readonly modelName: string }
  | { readonly kind: "downloadFailed"; readonly modelId: string; readonly modelName: string }
  | { readonly kind: "justInstalled"; readonly modelId: string; readonly modelName: string };

/** Minimal runtime surface needed to read the local LLM catalog and stored mode. */
export interface LocalModelReadinessRuntime {
  readonly runPromise: <A, E>(effect: Effect.Effect<A, E, KeyValueStore.KeyValueStore | Agent>) => Promise<A>;
}

const READY: LocalModelReadiness = { kind: "ready" };

function clampPercent(value: number | undefined): number {
  if (value === undefined || !Number.isFinite(value)) return 0;
  return Math.max(0, Math.min(100, Math.round(value)));
}

function localModelLabel(modelId: string, models: readonly LocalLlmModel[]): string {
  const trimmed = modelId.trim();
  const known = shortModelNames[trimmed.toLowerCase()];
  if (known !== undefined) return known;
  const matched = models.find((entry) => entry.id === trimmed);
  if (matched === undefined) return trimmed === "" ? "Local model" : trimmed;
  const clean = matched.name.replace(/\s*\([^)]*\)\s*/gu, "").replace(/\s+IT$/u, "").trim();
  return clean === "" ? matched.name : clean;
}

function sameReadiness(a: LocalModelReadiness, b: LocalModelReadiness): boolean {
  if (a.kind !== b.kind) return false;
  if (a.kind === "ready" || b.kind === "ready") return true;
  if (a.modelId !== b.modelId || a.modelName !== b.modelName) return false;
  if (a.kind === "downloading" && b.kind === "downloading") return a.percent === b.percent;
  if (a.kind === "notDownloaded" && b.kind === "notDownloaded") return a.metered === b.metered;
  return true;
}

/**
 * Classifies whether a live `ProviderIssue` in local mode is actually caused by the selected on-device model
 * needing more RAM, waiting for its download, or having just finished installing while the notice is open.
 */
export function localModelReadinessOf(
  catalog: LocalLlmCatalogSnapshot,
  watchedModelId?: string,
): LocalModelReadiness {
  if (catalog.status.mode !== "local") return READY;
  const activeId = catalog.status.activeModelId.trim();
  const activeModel = catalog.models.find((entry) => entry.id === activeId);
  const modelName = localModelLabel(activeId, catalog.models);

  if (insufficientLocalModelRam(catalog, activeId)) {
    return { kind: "insufficientMemory", modelId: activeId, modelName };
  }
  if (activeModel?.installPhase === "verifying") {
    return { kind: "verifying", modelId: activeId, modelName };
  }
  if (activeModel?.installPhase === "downloading" || (activeId !== "" && catalog.status.downloadingModelId === activeId)) {
    const percent = clampPercent(activeModel?.downloadProgress ?? catalog.status.downloadProgress);
    return { kind: "downloading", modelId: activeId, modelName, percent };
  }
  if (watchedModelId !== undefined && watchedModelId === activeId && (activeModel?.downloaded === true || catalog.status.loaded)) {
    return { kind: "justInstalled", modelId: activeId, modelName };
  }
  if (activeModel?.downloaded === true || catalog.status.loaded) {
    return READY;
  }
  if (catalog.status.nativeAvailable && activeModel !== undefined && !activeModel.downloaded) {
    if (activeModel.installPhase === "failed") {
      return { kind: "downloadFailed", modelId: activeId, modelName };
    }
    return { kind: "notDownloaded", modelId: activeId, modelName, metered: catalog.status.metered };
  }
  return READY;
}

/** Human-readable card title and detail when a local model explains a live `ProviderIssue`. */
export function localModelReadinessCopy(
  readiness: LocalModelReadiness,
): { readonly title: string; readonly detail: string } | undefined {
  switch (readiness.kind) {
    case "ready":
      return undefined;
    case "downloading":
      return {
        title: `Downloading ${readiness.modelName} (${readiness.percent}%)`,
        detail: "Local replies work once the download finishes",
      };
    case "verifying":
      return {
        title: `Verifying ${readiness.modelName}`,
        detail: "Almost ready for on-device replies",
      };
    case "notDownloaded":
      return {
        title: `${readiness.modelName} not downloaded yet`,
        detail: readiness.metered
          ? "Connect to Wi-Fi or download it in Settings"
          : "Download it in Settings to reply on this phone",
      };
    case "insufficientMemory":
      return {
        title: `${readiness.modelName} needs more RAM`,
        detail: "Choose a compatible model or another provider in Settings before sending again",
      };
    case "downloadFailed":
      return {
        title: `${readiness.modelName} download failed`,
        detail: "Retry the download in Settings to reply on this phone",
      };
    case "justInstalled":
      return {
        title: `${readiness.modelName} is ready`,
        detail: "Tap Try again to edit your message before sending",
      };
  }
}

interface ReadinessStore {
  readonly subscribe: (listener: () => void) => () => void;
  readonly snapshot: () => LocalModelReadiness;
}

const readinessStores = new WeakMap<LocalModelReadinessRuntime, ReadinessStore>();
const noopSubscribe = () => () => {};
const readySnapshot = () => READY;

function readRelevantCatalog() {
  return Effect.gen(function* () {
    if (!registered(LOCAL_LLM_PLUGIN)) {
      const storedMode = yield* readStoredLlmMode();
      if (storedMode !== "local") return undefined;
    }
    return yield* readLocalLlmCatalog();
  });
}

function readinessStoreFor(runtime: LocalModelReadinessRuntime): ReadinessStore {
  const existing = readinessStores.get(runtime);
  if (existing !== undefined) return existing;

  const listeners = new Set<() => void>();
  let readiness: LocalModelReadiness = READY;
  let catalog: LocalLlmCatalogSnapshot | undefined;
  let watchedModelId: string | undefined;
  let requestTicket = 0;
  let stopProgress: (() => void) | undefined;
  let stopPrefs: (() => void) | undefined;

  const publish = (next: LocalModelReadiness) => {
    if (sameReadiness(readiness, next)) return;
    readiness = next;
    for (const listener of listeners) listener();
  };

  const sync = () => {
    const ticket = ++requestTicket;
    void runtime.runPromise(readRelevantCatalog()).then(
      (nextCatalog) => {
        if (ticket !== requestTicket || listeners.size === 0) return;
        if (nextCatalog === undefined) {
          catalog = undefined;
          watchedModelId = undefined;
          publish(READY);
          return;
        }
        catalog = nextCatalog;
        const next = localModelReadinessOf(nextCatalog, watchedModelId);
        if (next.kind === "downloading" || next.kind === "verifying") {
          watchedModelId = next.modelId;
        } else if (next.kind === "insufficientMemory" || nextCatalog.status.mode !== "local") {
          watchedModelId = undefined;
        }
        publish(next);
      },
      () => {
        if (ticket !== requestTicket || listeners.size === 0 || readiness.kind === "insufficientMemory") return;
        publish(READY);
      },
    );
  };

  const onProgress = (event: LocalLlmDownloadProgress) => {
    if (catalog === undefined) {
      sync();
      return;
    }
    if (catalog.status.mode !== "local" || event.modelId !== catalog.status.activeModelId) return;
    if (insufficientLocalModelRam(catalog, event.modelId)) {
      if (event.phase !== "downloading" && event.phase !== "verifying") sync();
      return;
    }
    const modelName = localModelLabel(event.modelId, catalog.models);
    if (event.phase === "downloading") {
      watchedModelId = event.modelId;
      publish({ kind: "downloading", modelId: event.modelId, modelName, percent: clampPercent(event.percent) });
      return;
    }
    if (event.phase === "verifying") {
      watchedModelId = event.modelId;
      publish({ kind: "verifying", modelId: event.modelId, modelName });
      return;
    }
    if (event.phase === "installed") {
      watchedModelId = event.modelId;
      sync();
      return;
    }
    if (event.phase === "failed") {
      publish({ kind: "downloadFailed", modelId: event.modelId, modelName });
      sync();
      return;
    }
    publish({ kind: "notDownloaded", modelId: event.modelId, modelName, metered: catalog.status.metered });
    sync();
  };

  const start = () => {
    if (stopProgress === undefined) {
      stopProgress = subscribeLocalLlmProgress(onProgress);
    }
    if (stopPrefs === undefined) {
      stopPrefs = subscribeSharedPreferences((change) => {
        if (change.key === LLM_MODE_KEY || change.key === AI_MODE_KEY || change.key === LOCAL_MODEL_KEY) {
          sync();
        }
      });
    }
    sync();
  };

  const stop = () => {
    requestTicket += 1;
    stopProgress?.();
    stopProgress = undefined;
    stopPrefs?.();
    stopPrefs = undefined;
    catalog = undefined;
    watchedModelId = undefined;
    readiness = READY;
  };

  const store: ReadinessStore = {
    subscribe: (listener) => {
      listeners.add(listener);
      if (listeners.size === 1) start();
      return () => {
        listeners.delete(listener);
        if (listeners.size === 0) stop();
      };
    },
    snapshot: () => readiness,
  };
  readinessStores.set(runtime, store);
  return store;
}

/**
 * Live local-model readiness while a live `ProviderIssue` notice is on screen.
 * Subscribes only when `active` is true so normal replies and non-provider failures incur zero overhead.
 */
export function useLocalModelReadiness(
  runtime: LocalModelReadinessRuntime | undefined,
  active: boolean,
): LocalModelReadiness {
  const store = active && runtime !== undefined ? readinessStoreFor(runtime) : undefined;
  return useSyncExternalStore(
    store === undefined ? noopSubscribe : store.subscribe,
    store === undefined ? readySnapshot : store.snapshot,
    readySnapshot,
  );
}
