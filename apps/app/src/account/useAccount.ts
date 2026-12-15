// spec/app/account/index.md, "Story: Have the agent running"; spec/app/account/session.md, "Story: Hold the account signed in"; spec/app/account/provider.md, "Story: See where my requests go"
import { Effect, Exit, type Layer, type ManagedRuntime } from "effect";
import {
  AI_MODE_KEY,
  type AiMode,
  DEFAULT_LOCAL_MODEL_ID,
  LLM_MODE_KEY,
  LOCAL_MODEL_KEY,
  type LocalLlmCatalogSnapshot,
  type LocalLlmDownloadProgress,
  type LocalLlmDownloadResult,
  PINNED_LOCAL_MODELS,
  type VoiceMode,
  activateLocalModel,
  cancelLocalModelDownload,
  deleteLocalModel,
  downloadLocalModel,
  insufficientLocalModelRam,
  iosOnDeviceEngine,
  isIOS,
  readLocalLlmCatalog,
  registered,
  subscribeLocalLlmProgress,
  subscribeSharedPreferences,
  unloadLocalModel,
} from "../platform/index.vibe";
import { type Readable, type Resident, useStore } from "../runtime/ui.tsx";
import type { accountMachines } from "./account.vibe";
import {
  type AccountDetailsSnapshot,
  AccountShelf,
  emptyAccountDetailsSnapshot,
} from "./bridge.vibe";
import { AccountClock } from "./clock.vibe";

/** Runtime type available to every Account UI component. */
export type AccountRuntime = ManagedRuntime.ManagedRuntime<Layer.Success<typeof accountMachines> | Resident, unknown>;

type ResidentRuntime = ManagedRuntime.ManagedRuntime<Resident, unknown>;

/**
 * A store over the one `held` gives in `runtime`, reading `empty` until the runtime can give it: taken at once when the
 * runtime is built, otherwise as its first screen subscribes, so a cold runtime never throws while drawing.
 */
function attachedStore<T>(
  runtime: ResidentRuntime,
  held: Effect.Effect<Readable<T>, unknown, Resident>,
  empty: T,
): Readable<T> {
  const listeners = new Set<() => void>();
  let current = empty;
  let unsubscribeService: (() => void) | undefined;
  let connecting = false;

  const notify = () => {
    for (const listener of listeners) listener();
  };

  const attach = (service: Readable<T>) => {
    current = service.snapshot();
    unsubscribeService?.();
    unsubscribeService = service.subscribe(() => {
      current = service.snapshot();
      notify();
    });
    notify();
  };

  const syncService = runtime.runSyncExit(held);
  if (Exit.isSuccess(syncService)) {
    attach(syncService.value);
  }

  const ensureConnected = () => {
    if (unsubscribeService !== undefined || connecting) return;
    connecting = true;
    void runtime.runPromise(held).then(
      (service) => {
        connecting = false;
        attach(service);
      },
      () => {
        connecting = false;
      },
    );
  };

  return {
    subscribe: (listener) => {
      listeners.add(listener);
      ensureConnected();
      return () => {
        listeners.delete(listener);
      };
    },
    snapshot: () => current,
  };
}

/** The store `make` builds for `runtime`, built once per runtime. */
function heldFor<T>(stores: WeakMap<ResidentRuntime, Readable<T>>, runtime: ResidentRuntime, make: () => Readable<T>): Readable<T> {
  const known = stores.get(runtime);
  if (known !== undefined) return known;
  const made = make();
  stores.set(runtime, made);
  return made;
}

const clockStores = new WeakMap<ResidentRuntime, Readable<number>>();

/** What `read` makes of Alpha's time as Account last told its screens, drawn again only when that changes. */
export function useAccountTime<T>(runtime: ResidentRuntime, read: (now: number) => T): T {
  return useStore(heldFor(clockStores, runtime, () => attachedStore(runtime, AccountClock, 0)), read);
}

const shelfStores = new WeakMap<ResidentRuntime, Readable<AccountDetailsSnapshot>>();

/** Subscribes safely to non-machine display metadata held in AccountShelf without synchronous boot crashes. */
export function useAccountShelf(runtime: ResidentRuntime): AccountDetailsSnapshot {
  return useStore(heldFor(shelfStores, runtime, () => attachedStore(runtime, AccountShelf.use((service) => Effect.succeed(service)), emptyAccountDetailsSnapshot)));
}

/** Switches the persisted LLM execution mode (`local`, `cloud`, or `own-key`) via AccountShelf. */
export function setAccountAiMode(runtime: AccountRuntime, mode: AiMode, localModel?: string): Promise<boolean> {
  if (mode === "local" && !isIOS()) {
    const { catalog } = localLlmStoreFor(runtime).snapshot();
    if (insufficientLocalModelRam(catalog, localModel ?? catalog.status.activeModelId)) return Promise.resolve(false);
  }
  return runtime.runPromise(AccountShelf.use((service) => service.setAiMode(mode, localModel))).catch(() => false);
}

/** Switches the persisted independent Voice provider (`local` Paradee or `cloud` Alpha Cloud) via AccountShelf. */
export function setAccountVoiceMode(runtime: AccountRuntime, mode: VoiceMode): Promise<boolean> {
  // spec/app/voice/index.md, "The owner can agree to network speech, or withdraw, in Settings while no conversation runs"
  return runtime.runPromise(AccountShelf.use((service) => service.setVoiceMode(mode, true))).catch(() => false);
}

interface LocalLlmActions {
  readonly dismissNotice: () => void;
  readonly refresh: () => void;
  readonly download: (modelId: string, allowMetered?: boolean) => Promise<LocalLlmDownloadResult>;
  readonly cancelDownload: (modelId: string) => Promise<boolean>;
  readonly activate: (modelId: string) => Promise<boolean>;
  readonly unload: () => Promise<boolean>;
  readonly askDelete: (modelId: string) => void;
  readonly cancelDelete: () => void;
  readonly confirmDelete: () => Promise<boolean>;
}

interface LocalLlmStoreState {
  readonly catalog: LocalLlmCatalogSnapshot;
  readonly loading: boolean;
  readonly busyModelId: string | undefined;
  readonly notice: string | undefined;
  readonly meteredPromptModelId: string | undefined;
  readonly deletePromptModelId: string | undefined;
}

/** Reactive view and command handle for on-device GGUF model management. */
export interface LocalLlmController extends LocalLlmStoreState, LocalLlmActions {}

interface LocalLlmStore extends LocalLlmActions {
  readonly subscribe: (listener: () => void) => () => void;
  readonly snapshot: () => LocalLlmStoreState;
}

function defaultLocalLlmCatalog(): LocalLlmCatalogSnapshot {
  if (isIOS()) {
    return {
      status: {
        mode: "local",
        activeModelId: iosOnDeviceEngine(),
        loaded: true,
        nativeAvailable: false,
        totalRamMb: 0,
        freeDiskMb: 0,
        metered: false,
      },
      models: [],
    };
  }
  return {
    status: {
      mode: "cloud",
      activeModelId: DEFAULT_LOCAL_MODEL_ID,
      loaded: false,
      nativeAvailable: false,
      totalRamMb: 0,
      freeDiskMb: 0,
      metered: false,
    },
    models: PINNED_LOCAL_MODELS,
  };
}

const localLlmStores = new WeakMap<AccountRuntime, LocalLlmStore>();

function applyProgress(
  catalog: LocalLlmCatalogSnapshot,
  progress: LocalLlmDownloadProgress,
): LocalLlmCatalogSnapshot {
  const models = catalog.models.map((model) => {
    if (model.id !== progress.modelId) return model;
    const downloaded = progress.phase === "installed" ? true : model.downloaded;
    return {
      ...model,
      downloaded,
      installPhase: progress.phase,
      downloadProgress: progress.percent,
      ...(progress.error !== undefined ? { lastError: progress.error } : {}),
    };
  });
  const activeDownload = progress.phase === "downloading" || progress.phase === "verifying";
  return {
    status: {
      ...catalog.status,
      ...(activeDownload ? { downloadingModelId: progress.modelId, downloadProgress: progress.percent } : {}),
    },
    models,
  };
}

function localLlmStoreFor(runtime: AccountRuntime): LocalLlmStore {
  let held = localLlmStores.get(runtime);
  if (held !== undefined) return held;
  const listeners = new Set<() => void>();
  let state: LocalLlmStoreState = {
    catalog: defaultLocalLlmCatalog(),
    loading: !isIOS() && registered("AlphaLocalLlm"),
    busyModelId: undefined,
    notice: undefined,
    meteredPromptModelId: undefined,
    deletePromptModelId: undefined,
  };
  const ramNotice = "This model needs more RAM than this phone has.";
  let readTicket = 0;
  let stopProgress: (() => void) | undefined;
  let stopPrefs: (() => void) | undefined;

  const setState = (next: LocalLlmStoreState) => {
    state = next;
    for (const listener of listeners) listener();
  };

  const refresh = () => {
    const ticket = ++readTicket;
    setState({ ...state, loading: true });
    void runtime.runPromise(readLocalLlmCatalog()).then(
      (catalog) => {
        if (ticket !== readTicket) return;
        const pending = state.meteredPromptModelId;
        setState({
          ...state,
          catalog,
          loading: false,
          ...(pending && insufficientLocalModelRam(catalog, pending)
            ? { meteredPromptModelId: undefined, notice: ramNotice }
            : {}),
        });
      },
      () => {
        if (ticket === readTicket) setState({ ...state, loading: false });
      },
    );
  };

  const startListeners = () => {
    if (stopProgress === undefined) {
      stopProgress = subscribeLocalLlmProgress((progress) => {
        setState({
          ...state,
          catalog: applyProgress(state.catalog, progress),
          ...(progress.phase === "failed" && progress.error !== undefined ? { notice: progress.error } : {}),
        });
        if (progress.phase === "installed" || progress.phase === "failed" || progress.phase === "cancelled") {
          refresh();
        }
      });
    }
    if (stopPrefs === undefined) {
      stopPrefs = subscribeSharedPreferences((change) => {
        if (change.key === LLM_MODE_KEY || change.key === AI_MODE_KEY || change.key === LOCAL_MODEL_KEY) {
          refresh();
        }
      });
    }
  };

  const remove = async (modelId: string) => {
    setState({ ...state, busyModelId: modelId, notice: undefined });
    const ok = await runtime.runPromise(deleteLocalModel(modelId)).catch(() => false);
    setState({ ...state, busyModelId: undefined, notice: ok ? undefined : "Couldn’t confirm model deletion" });
    refresh();
    return ok;
  };

  const stopListeners = () => {
    stopProgress?.();
    stopProgress = undefined;
    stopPrefs?.();
    stopPrefs = undefined;
  };

  held = {
    subscribe: (listener) => {
      listeners.add(listener);
      if (listeners.size === 1) {
        startListeners();
        if (readTicket === 0 || (!isIOS() && registered("AlphaLocalLlm"))) refresh();
      }
      return () => {
        listeners.delete(listener);
        if (listeners.size === 0) {
          stopListeners();
        }
      };
    },
    snapshot: () => state,
    refresh,
    dismissNotice: () => setState({ ...state, notice: undefined, meteredPromptModelId: undefined }),
    download: async (modelId, allowMetered = false) => {
      if (insufficientLocalModelRam(state.catalog, modelId)) {
        setState({ ...state, notice: ramNotice, meteredPromptModelId: undefined });
        return { ok: false, meteredRequired: false, error: ramNotice };
      }
      setState({ ...state, busyModelId: modelId, notice: undefined, meteredPromptModelId: undefined });
      const result = await runtime.runPromise(downloadLocalModel(modelId, allowMetered)).catch(
        (): LocalLlmDownloadResult => ({ ok: false, meteredRequired: false, error: "Download failed to start." }),
      );
      if (result.meteredRequired && insufficientLocalModelRam(state.catalog, modelId)) {
        setState({ ...state, busyModelId: undefined, meteredPromptModelId: undefined, notice: ramNotice });
        return { ok: false, meteredRequired: false, error: ramNotice };
      }
      if (result.meteredRequired) {
        setState({
          ...state,
          busyModelId: undefined,
          meteredPromptModelId: modelId,
          notice: "Metered network · Wi-Fi recommended",
        });
      } else if (!result.ok) {
        setState({
          ...state,
          busyModelId: undefined,
          notice: result.error ?? "Couldn’t start download",
        });
      } else {
        setState({ ...state, busyModelId: undefined });
        refresh();
      }
      return result;
    },
    cancelDownload: async (modelId) => {
      setState({ ...state, busyModelId: modelId });
      const ok = await runtime.runPromise(cancelLocalModelDownload(modelId)).catch(() => false);
      setState({ ...state, busyModelId: undefined, notice: ok ? undefined : "Couldn’t confirm cancellation. Check the download status." });
      refresh();
      return ok;
    },
    activate: async (modelId) => {
      if (insufficientLocalModelRam(state.catalog, modelId)) {
        setState({ ...state, notice: ramNotice });
        return false;
      }
      setState({ ...state, busyModelId: modelId, notice: undefined });
      const ok = await runtime.runPromise(activateLocalModel(modelId)).catch(() => false);
      setState({
        ...state,
        busyModelId: undefined,
        ...(ok ? {} : { notice: "Couldn’t activate model" }),
      });
      refresh();
      return ok;
    },
    unload: async () => {
      setState({ ...state, busyModelId: state.catalog.status.activeModelId });
      const ok = await runtime.runPromise(unloadLocalModel()).catch(() => false);
      setState({ ...state, busyModelId: undefined });
      refresh();
      return ok;
    },
    askDelete: (modelId) => setState({ ...state, deletePromptModelId: modelId }),
    cancelDelete: () => setState({ ...state, deletePromptModelId: undefined }),
    confirmDelete: async () => {
      const modelId = state.deletePromptModelId;
      if (modelId === undefined) return false;
      setState({ ...state, deletePromptModelId: undefined });
      return remove(modelId);
    },
  };
  localLlmStores.set(runtime, held);
  return held;
}

/** Subscribes to the on-device GGUF model catalog and exposes download/activation actions without `useEffect`. */
export function useLocalLlmCatalog(runtime: AccountRuntime): LocalLlmController {
  const store = localLlmStoreFor(runtime);
  const state = useStore(store);
  return {
    catalog: state.catalog,
    loading: state.loading,
    busyModelId: state.busyModelId,
    notice: state.notice,
    meteredPromptModelId: state.meteredPromptModelId,
    deletePromptModelId: state.deletePromptModelId,
    dismissNotice: store.dismissNotice,
    refresh: store.refresh,
    download: store.download,
    cancelDownload: store.cancelDownload,
    activate: store.activate,
    unload: store.unload,
    askDelete: store.askDelete,
    cancelDelete: store.cancelDelete,
    confirmDelete: store.confirmDelete,
  };
}
