// spec/app/account/provider.md, "Story: See where my requests go"; spec/app/account/provider.md, "Story: Use my own key"; spec/app/account/provider.md, "Story: Choose Cloud or my key"
import { Banner, Button, Card, CardTitle, ConfirmDialog, Input, Label, ListGroup, ListRow, Progress, StatusDot } from "@repo/ui";
import { Cpu, HardDrive, QrCode } from "lucide-react";
import { useState, useSyncExternalStore } from "react";
import { shows, type Offer, type Trouble } from "../../gen/app__account__provider.ts";
import { useMachine as useProvider } from "../../gen/app__account__provider.react.ts";
import {
  getIosLocalLlmBridge,
  hasIosLocalLlmBridge,
  hasIosQrScannerBridge,
  iosOnDeviceEngine,
  isIOS,
  loadIosAgentHostConfig,
  loadIosAgentOverview,
  loadIosPairedMacName,
  parseAlphaPairingUri,
  saveIosPairedMacName,
  scanAlphaPairingQr,
  testIosRemoteAgentHost,
  updateIosAgentHostConfig,
  type ElizaLocalLlmCatalogResponse,
  type ElizaLocalLlmModelEntry,
  type ElizaLocalLlmStatusResponse,
  type IosAgentOverview,
  type LocalLlmModel,
} from "../platform/index.vibe";
import { untimed } from "../runtime/index.vibe";
import {
  type AccountRuntime,
  type LocalLlmController,
  setAccountAiMode,
  useAccountShelf,
  useAccountTimed,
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
  const details = shows(offer);
  if (details.recipient === "AlphaCloud") return "Sends requests to Alpha Cloud.";
  if (details.recipient === "Cerebras") return "Sends requests directly to Cerebras with your key.";
  if (details.recipient === "VoiceProvider") return "Sends voice audio with your voice key.";
  return "No AI provider selected.";
}

function formatGigabytes(bytes: number): string {
  if (bytes <= 0) return "0 MB";
  const gb = bytes / (1024 * 1024 * 1024);
  if (gb >= 1) return `${gb.toFixed(2)} GB`;
  return `${Math.round(bytes / (1024 * 1024))} MB`;
}

function fitBadge(model: LocalLlmModel): { readonly status: "ok" | "warn" | "off"; readonly label: string } {
  if (model.active) return { status: "ok", label: model.role === "embedding" ? "Active Embedding" : "Active Chat" };
  if (model.installPhase === "downloading") return { status: "warn", label: `${model.downloadProgress ?? 0}%` };
  if (model.installPhase === "verifying") return { status: "warn", label: "Verifying" };
  if (model.downloaded) return { status: "ok", label: "Ready" };
  if (model.fit === "insufficient") return { status: "off", label: "Needs more RAM" };
  if (model.fit === "tight") return { status: "warn", label: "Tight RAM" };
  return { status: "ok", label: "Fits" };
}

/** Single model row inside the desktop/Android on-device model catalog. */
function LocalModelRow({
  model,
  runtime,
  localLlm,
}: {
  readonly model: LocalLlmModel;
  readonly runtime: AccountRuntime;
  readonly localLlm: LocalLlmController;
}) {
  const badge = fitBadge(model);
  const busy = localLlm.busyModelId === model.id;
  const downloading = model.installPhase === "downloading" || model.installPhase === "verifying";
  const detailParts = [
    formatGigabytes(model.sizeBytes),
    model.role === "embedding" ? "384-d" : undefined,
    model.license,
    model.recommended ? "Recommended" : model.role === "embedding" ? "Runs alongside chat" : undefined,
    model.fitReason,
  ].filter(Boolean);
  return (
    <div className="border-t border-border first:border-t-0">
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
            variant={model.recommended ? "primary" : "secondary"}
            loading={busy}
            disabled={busy || model.fit === "insufficient"}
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
                disabled={busy}
                onClick={() => {
                  void localLlm.activate(model.id).then((ok) => {
                    if (ok) void setAccountAiMode(runtime, "local", model.id);
                  });
                }}
              >
                Activate
              </Button>
            ) : null}
            {model.active ? (
              <Button
                size="sm"
                variant="secondary"
                loading={busy}
                disabled={busy}
                onClick={() => { void localLlm.unload(); }}
              >
                Unload
              </Button>
            ) : null}
            <Button
              size="sm"
              variant="ghost"
              disabled={busy}
              onClick={() => { void localLlm.remove(model.id); }}
            >
              Delete
            </Button>
          </>
        )}
      </div>
    </div>
  );
}

/** Curated on-device GGUF model catalog split into Chat Models and Embeddings. */
function LocalModelsSection({
  runtime,
  localLlm,
}: {
  readonly runtime: AccountRuntime;
  readonly localLlm: LocalLlmController;
}) {
  const { status: llmStatus, models } = localLlm.catalog;
  const chatModels = models.filter((model) => model.role !== "embedding");
  const embeddingModels = models.filter((model) => model.role === "embedding");
  return (
    <div className="space-y-3">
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

      <ListGroup heading="On-Device Chat Models">
        {llmStatus.totalRamMb > 0 ? (
          <div className="flex flex-wrap items-center justify-between gap-2 px-4 py-2 text-caption text-muted-foreground">
            <span className="flex items-center gap-1.5">
              <HardDrive aria-hidden className="size-3.5 shrink-0" />
              {(llmStatus.totalRamMb / 1024).toFixed(1)} GB RAM · {(llmStatus.freeDiskMb / 1024).toFixed(1)} GB free
            </span>
            {llmStatus.metered ? <StatusDot status="warn" label="Metered" showLabel /> : null}
          </div>
        ) : null}
        {chatModels.map((model) => (
          <LocalModelRow key={model.id} model={model} runtime={runtime} localLlm={localLlm} />
        ))}
      </ListGroup>

      {embeddingModels.length > 0 ? (
        <ListGroup heading="On-Device Embeddings">
          <p className="px-4 py-2 text-caption text-muted-foreground">
            Runs alongside your active chat model (67 MB, 384-d) for Photo Graph and Memory Graph semantic search.
          </p>
          {embeddingModels.map((model) => (
            <LocalModelRow key={model.id} model={model} runtime={runtime} localLlm={localLlm} />
          ))}
        </ListGroup>
      ) : null}
    </div>
  );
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

function createIosLocalLlmStore() {
  const listeners = new Set<() => void>();
  let state: IosLocalLlmStoreState = initialIosLocalLlmState;
  let hydrated = false;
  let progressHandle: { remove(): Promise<void> } | undefined;

  const setState = (next: IosLocalLlmStoreState) => {
    state = next;
    for (const listener of listeners) listener();
  };

  const refresh = () => {
    const bridge = getIosLocalLlmBridge();
    if (!bridge) return;
    setState({ ...state, loading: true });
    void Promise.all([
      bridge.getCatalog().catch(() => undefined),
      bridge.getStatus().catch(() => undefined),
    ]).then(([catalog, status]) => {
      setState({
        ...state,
        ...(catalog ? { catalog } : {}),
        ...(status ? { status } : {}),
        loading: false,
      });
    });
  };

  const attachListener = () => {
    const bridge = getIosLocalLlmBridge();
    if (!bridge || progressHandle) return;
    void bridge.addListener("downloadProgress", (raw) => {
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
    }).then((handle) => {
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

  return {
    subscribe: (listener: () => void): (() => void) => {
      listeners.add(listener);
      if (listeners.size === 1) {
        attachListener();
        if (!hydrated) {
          hydrated = true;
          refresh();
        }
      }
      return () => {
        listeners.delete(listener);
        if (listeners.size === 0) {
          detachListener();
        }
      };
    },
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
        setState({
          ...state,
          busyModelId: undefined,
          notice: { variant: "destructive", text: cause instanceof Error ? cause.message : String(cause) },
        });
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
    activate: async (modelId: string, displayName: string, role: "chat" | "embedding" = "chat"): Promise<void> => {
      const bridge = getIosLocalLlmBridge();
      if (!bridge) return;
      setState({ ...state, busyModelId: modelId, notice: undefined });
      try {
        await bridge.activateModel({ modelId });
        setState({
          ...state,
          busyModelId: undefined,
          notice: {
            variant: "info",
            text: role === "embedding"
              ? `Activated ${displayName} (384-d) alongside your active chat model.`
              : `Activated ${displayName} on-device.`,
          },
        });
        refresh();
      } catch (cause) {
        setState({
          ...state,
          busyModelId: undefined,
          notice: { variant: "destructive", text: cause instanceof Error ? cause.message : `Couldn’t load ${displayName}.` },
        });
        refresh();
      }
    },
    unload: async (): Promise<void> => {
      const bridge = getIosLocalLlmBridge();
      if (!bridge) return;
      const activeId = state.status?.activeModelId ?? state.catalog?.activeModelId ?? undefined;
      setState({ ...state, busyModelId: activeId, notice: undefined });
      try {
        await bridge.unloadModel({ role: "chat" });
        setState({
          ...state,
          busyModelId: undefined,
          notice: { variant: "info", text: "Unloaded chat GGUF model. Alpha now uses Apple Intelligence on-device." },
        });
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
        setState({
          ...state,
          busyModelId: undefined,
          notice: { variant: "info", text: "Unloaded embedding model. Photo Graph and Memory Graph now use Apple NLEmbedding." },
        });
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
        setState({
          ...state,
          busyModelId: undefined,
          notice: { variant: "info", text: "Deleted local GGUF model files." },
        });
      } catch (cause) {
        setState({
          ...state,
          busyModelId: undefined,
          notice: { variant: "destructive", text: cause instanceof Error ? cause.message : String(cause) },
        });
      } finally {
        refresh();
      }
    },
  };
}

const iosLocalLlmStore = createIosLocalLlmStore();

function iosLocalModelStatusBadge(
  model: ElizaLocalLlmModelEntry,
  isActive: boolean,
  isEmbedding: boolean,
): { readonly status: "ok" | "warn" | "off"; readonly label: string } {
  if (isActive) return { status: "ok", label: isEmbedding ? "Active Embedding" : "Active Chat" };
  if (model.state === "loading") return { status: "warn", label: "Loading" };
  if (model.state === "downloading") {
    const pct = Math.round((model.progress ?? (model.sizeBytes > 0 ? model.downloadedBytes / model.sizeBytes : 0)) * 100);
    return { status: "warn", label: `Downloading ${pct}%` };
  }
  if (model.state === "verifying") return { status: "warn", label: "Verifying" };
  if (model.state === "downloaded") return { status: "ok", label: "Downloaded" };
  if (!model.eligible) return { status: "off", label: "Needs more RAM" };
  if (model.state === "partial" || model.state === "cancelled") return { status: "warn", label: "Paused" };
  return { status: "off", label: "Not Downloaded" };
}

/** Single model row inside the native iOS `ElizaLocalLlm` chat or embedding catalog group. */
function IOSLocalGgufModelRow({
  model,
  isActive,
  isEmbedding,
  busy,
  engineAvailable,
  onModelChanged,
}: {
  readonly model: ElizaLocalLlmModelEntry;
  readonly isActive: boolean;
  readonly isEmbedding: boolean;
  readonly busy: boolean;
  readonly engineAvailable: boolean;
  readonly onModelChanged: () => void;
}) {
  const badge = iosLocalModelStatusBadge(model, isActive, isEmbedding);
  const isDownloading = model.state === "downloading" || model.state === "verifying";
  const isDownloaded = model.state === "downloaded" || model.state === "active" || isActive;
  const progressPct = Math.round((model.progress ?? (model.sizeBytes > 0 ? model.downloadedBytes / model.sizeBytes : 0)) * 100);
  const detailParts = [
    formatGigabytes(model.sizeBytes),
    isEmbedding ? "384-d" : undefined,
    model.eligible ? "RAM OK" : `Needs ${formatGigabytes(model.minRamBytes)} RAM`,
    isEmbedding ? "Runs alongside chat" : model.recommended ? "Recommended" : undefined,
    model.description,
  ].filter(Boolean);
  return (
    <div className="border-t border-border first:border-t-0">
      <ListRow
        title={model.name}
        detail={detailParts.join(" · ")}
        trailing={<StatusDot status={badge.status} label={badge.label} showLabel />}
      />
      {isDownloading ? (
        <div className="px-4 pb-2">
          <Progress
            aria-label={`Downloading ${model.name}`}
            value={model.state === "verifying" ? null : progressPct}
          />
        </div>
      ) : null}
      {model.error ? (
        <p className="px-4 pb-1 text-caption text-status-error">{model.error}</p>
      ) : null}
      <div className="flex flex-wrap gap-2 px-4 pb-3">
        {isDownloading ? (
          <Button
            size="sm"
            variant="secondary"
            disabled={busy}
            onClick={() => { void iosLocalLlmStore.cancelDownload(model.id); }}
          >
            Cancel
          </Button>
        ) : !isDownloaded ? (
          <Button
            size="sm"
            variant={model.recommended ? "primary" : "secondary"}
            loading={busy}
            disabled={busy || !model.eligible}
            onClick={() => { void iosLocalLlmStore.download(model.id); }}
          >
            {model.state === "partial" || model.state === "cancelled" ? "Resume Download" : "Download"}
          </Button>
        ) : (
          <>
            {!isActive ? (
              <Button
                size="sm"
                loading={busy}
                disabled={busy || !engineAvailable}
                onClick={() => {
                  void iosLocalLlmStore.activate(model.id, model.name, isEmbedding ? "embedding" : "chat").then(onModelChanged);
                }}
              >
                {isEmbedding ? "Use Embeddings" : "Use Model"}
              </Button>
            ) : null}
            {isActive ? (
              <Button
                size="sm"
                variant="secondary"
                loading={busy}
                disabled={busy}
                onClick={() => {
                  const action = isEmbedding ? iosLocalLlmStore.unloadEmbedding() : iosLocalLlmStore.unload();
                  void action.then(onModelChanged);
                }}
              >
                Unload
              </Button>
            ) : null}
            <Button
              size="sm"
              variant="ghost"
              disabled={busy}
              onClick={() => {
                void iosLocalLlmStore.deleteModel(model.id).then(onModelChanged);
              }}
            >
              Delete
            </Button>
          </>
        )}
      </div>
    </div>
  );
}

/** Native iOS on-device GGUF model manager backed by `ElizaLocalLlm` (Metal `llama.cpp`). */
function IOSLocalGgufSection({ onModelChanged }: { readonly onModelChanged: () => void }) {
  const storeState = useSyncExternalStore(
    iosLocalLlmStore.subscribe,
    iosLocalLlmStore.snapshot,
    iosLocalLlmStore.snapshot,
  );
  const catalog = storeState.catalog;
  const models = catalog?.models ?? [];
  const chatModels = models.filter((model) => model.role !== "embedding");
  const embeddingModels = models.filter((model) => model.role === "embedding");
  const activeChatModelId = storeState.status?.activeModelId ?? catalog?.activeModelId ?? null;
  const activeEmbeddingModelId = storeState.status?.activeEmbeddingModelId ?? catalog?.activeEmbeddingModelId ?? null;
  const ramGb = catalog && catalog.deviceRamBytes > 0 ? (catalog.deviceRamBytes / (1024 * 1024 * 1024)).toFixed(1) : undefined;
  const freeDiskGb = catalog && catalog.freeDiskBytes > 0 ? (catalog.freeDiskBytes / (1024 * 1024 * 1024)).toFixed(1) : undefined;
  const engineAvailable = catalog?.engineAvailable ?? storeState.status?.engineAvailable ?? false;

  return (
    <div className="space-y-3">
      {storeState.notice ? (
        <Banner
          variant={storeState.notice.variant}
          action={(
            <Button size="sm" variant="ghost" onClick={iosLocalLlmStore.dismissNotice}>
              Dismiss
            </Button>
          )}
        >
          {storeState.notice.text}
        </Banner>
      ) : null}

      <ListGroup heading="On-Device Chat Models">
        <div className="space-y-1 px-4 py-2 text-caption text-muted-foreground">
          <p>
            When no chat GGUF model is active, Alpha automatically uses Apple Intelligence on-device (0 MB download).
          </p>
          {ramGb && freeDiskGb ? (
            <p className="flex items-center gap-1.5">
              <HardDrive aria-hidden className="size-3.5 shrink-0" />
              <span>
                {ramGb} GB RAM · {freeDiskGb} GB free
                {engineAvailable ? " · Apple Metal ready" : " · Engine unavailable"}
              </span>
            </p>
          ) : null}
        </div>
        {chatModels.length === 0 ? (
          <ListRow
            title={storeState.loading ? "Loading local model catalog…" : "No GGUF chat models reported"}
            detail="Tap Inspect runtime or reopen this screen to refresh."
            trailing={<StatusDot status="off" label={storeState.loading ? "Loading" : "Empty"} showLabel />}
          />
        ) : (
          chatModels.map((model) => {
            const isActive = activeChatModelId !== null
              ? activeChatModelId === model.id
              : (model.active || model.state === "active");
            return (
              <IOSLocalGgufModelRow
                key={model.id}
                model={model}
                isActive={isActive}
                isEmbedding={false}
                busy={storeState.busyModelId === model.id}
                engineAvailable={engineAvailable}
                onModelChanged={onModelChanged}
              />
            );
          })
        )}
      </ListGroup>

      {embeddingModels.length > 0 ? (
        <ListGroup heading="On-Device Embeddings">
          <div className="space-y-1 px-4 py-2 text-caption text-muted-foreground">
            <p>
              Runs alongside your active chat model (67 MB, 384-d) for Photo Graph and Memory Graph semantic search.
            </p>
            {activeEmbeddingModelId ? (
              <p>
                Active alongside {activeChatModelId ? "your local chat model" : "Apple Intelligence"} · 384-d Metal vectors enabled.
              </p>
            ) : null}
          </div>
          {embeddingModels.map((model) => {
            const isActive = activeEmbeddingModelId !== null
              ? activeEmbeddingModelId === model.id
              : (model.active || model.state === "active");
            return (
              <IOSLocalGgufModelRow
                key={model.id}
                model={model}
                isActive={isActive}
                isEmbedding
                busy={storeState.busyModelId === model.id}
                engineAvailable={engineAvailable}
                onModelChanged={onModelChanged}
              />
            );
          })}
        </ListGroup>
      ) : null}
    </div>
  );
}

/** Unified iOS ElizaOS Core runtime status, on-device GGUF models, Apple FoundationModels, and AlphaMac pairing controls. */
function IOSOnDeviceIntelligenceSection() {
  const engine = iosOnDeviceEngine();
  const initialHost = loadIosAgentHostConfig();
  const localLlmState = useSyncExternalStore(
    iosLocalLlmStore.subscribe,
    iosLocalLlmStore.snapshot,
    iosLocalLlmStore.snapshot,
  );
  const [hostMode, setHostMode] = useState(initialHost.mode);
  const [remoteUrl, setRemoteUrl] = useState(initialHost.remoteUrl);
  const [remoteToken, setRemoteToken] = useState("");
  const [pairedMacName, setPairedMacName] = useState(loadIosPairedMacName);
  const [pairingLink, setPairingLink] = useState("");
  const [hasSavedToken, setHasSavedToken] = useState(initialHost.hasToken);
  const [overview, setOverview] = useState<IosAgentOverview | undefined>(undefined);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<{ readonly variant: "info" | "warn" | "destructive"; readonly text: string } | undefined>(undefined);

  const localLlmBridgePresent = hasIosLocalLlmBridge();
  const qrScannerPresent = hasIosQrScannerBridge();
  const activeEmbeddingId = localLlmState.status?.activeEmbeddingModelId ?? localLlmState.catalog?.activeEmbeddingModelId ?? null;

  const refreshDiagnostics = async () => {
    setBusy(true);
    try {
      const next = await loadIosAgentOverview();
      setOverview(next);
      setHostMode(next.host.mode);
      setRemoteUrl(next.host.remoteUrl);
      setHasSavedToken(next.host.hasToken);
    } finally {
      setBusy(false);
    }
  };

  const applyAndPairEndpoint = async (targetUrl: string, targetToken: string, targetName?: string) => {
    const trimmedUrl = targetUrl.trim().replace(/\/+$/, "");
    if (!trimmedUrl) {
      setNotice({ variant: "warn", text: "Enter your Alpha Agent URL (for example http://macbook.local:3000 or https://agent.example.com)." });
      return;
    }
    setBusy(true);
    setNotice(undefined);
    try {
      const check = await testIosRemoteAgentHost(trimmedUrl, targetToken.trim() || undefined);
      if (!check.ok) {
        setNotice({ variant: "destructive", text: check.error ?? `Could not reach ${trimmedUrl} (HTTP ${check.status}).` });
        return;
      }
      const saved = await updateIosAgentHostConfig({
        mode: "remote",
        remoteUrl: trimmedUrl,
        ...(targetToken.trim() ? { token: targetToken.trim() } : {}),
      });
      if (targetName && targetName.trim() !== "") {
        saveIosPairedMacName(targetName.trim());
        setPairedMacName(targetName.trim());
      }
      setHostMode(saved.mode);
      setRemoteUrl(saved.remoteUrl);
      setHasSavedToken(saved.hasToken);
      setRemoteToken("");
      const macLabel = targetName?.trim() || pairedMacName || "AlphaMac";
      setNotice({
        variant: "info",
        text: `Paired with ${macLabel} (${check.latencyMs} ms). All apps now route to ${saved.remoteUrl}.`,
      });
    } finally {
      setBusy(false);
    }
  };

  const pairRemoteHost = async () => {
    await applyAndPairEndpoint(remoteUrl, remoteToken, pairedMacName || undefined);
  };

  const applyPairingUri = async (rawUri: string) => {
    const parsed = parseAlphaPairingUri(rawUri);
    if (!parsed.ok) {
      setNotice({ variant: "warn", text: parsed.error });
      return;
    }
    setRemoteUrl(parsed.payload.url);
    setRemoteToken(parsed.payload.token);
    setPairedMacName(parsed.payload.name);
    setPairingLink("");
    await applyAndPairEndpoint(parsed.payload.url, parsed.payload.token, parsed.payload.name);
  };

  const handleScanQr = async () => {
    setBusy(true);
    setNotice(undefined);
    try {
      const scanned = await scanAlphaPairingQr();
      if (scanned.cancelled) return;
      if (!scanned.ok || !scanned.code) {
        setNotice({ variant: "warn", text: scanned.error ?? "Couldn’t scan QR code. Paste the alpha-pair:// link instead." });
        return;
      }
      await applyPairingUri(scanned.code);
    } finally {
      setBusy(false);
    }
  };

  const switchToOnDeviceHost = async () => {
    setBusy(true);
    setNotice(undefined);
    try {
      const saved = await updateIosAgentHostConfig({ mode: "on-device", remoteUrl });
      setHostMode(saved.mode);
      setNotice({ variant: "info", text: "Switched back to On-Device ElizaOS Core." });
    } finally {
      setBusy(false);
    }
  };

  const pluginSummary = overview
    ? `${overview.plugins.length} plugins · ${overview.actions.length} actions · ${overview.providers.length} providers`
    : "alpha-views · alpha-notes · alpha-clock · alpha-reminders · alpha-photo-memory · alpha-safari-copilot";
  const remoteRowTitle = pairedMacName ? `Paired Mac: ${pairedMacName}` : "Paired AlphaMac (Remote)";

  return (
    <div className="space-y-3">
      {notice ? <Banner variant={notice.variant}>{notice.text}</Banner> : null}

      <ListGroup heading="Unified ElizaOS Agent (iOS)">
        <ListRow
          title={hostMode === "remote" ? remoteRowTitle : "ElizaOS Core Runtime (On-Device)"}
          detail={hostMode === "remote" ? remoteUrl : pluginSummary}
          trailing={<StatusDot status="ok" label={hostMode === "remote" ? "Paired" : "Active"} showLabel />}
        />
        <ListRow
          title={overview?.modelEngine ?? engine}
          detail={activeEmbeddingId
            ? "Registered as TEXT_SMALL & TEXT_LARGE inside @elizaos/core + BGE Small EN v1.5 (384-d)"
            : "Registered as TEXT_SMALL & TEXT_LARGE inside @elizaos/core + Apple NLEmbedding"}
          trailing={<StatusDot status="ok" label="Model Provider" showLabel />}
        />
        <ListRow
          title="Apple Vision Photo Graph & Safari Co-Pilot"
          detail={activeEmbeddingId
            ? "Native iOS SQLite FTS5 + BGE Small EN v1.5 (384-d) + Safari Web Extension"
            : "Native iOS SQLite FTS5 + NLEmbedding vectors + Safari Web Extension"}
          trailing={<StatusDot status="ok" label="Active" showLabel />}
        />
        <div className="flex flex-wrap gap-2 px-4 py-2">
          <Button size="sm" variant="secondary" loading={busy} onClick={() => { void refreshDiagnostics(); }}>
            Inspect runtime
          </Button>
          {hostMode === "remote" ? (
            <Button size="sm" variant="ghost" disabled={busy} onClick={() => { void switchToOnDeviceHost(); }}>
              Use On-Device ElizaOS
            </Button>
          ) : null}
        </div>
      </ListGroup>

      {localLlmBridgePresent ? (
        <IOSLocalGgufSection onModelChanged={() => { void refreshDiagnostics(); }} />
      ) : null}

      <Card className="space-y-3 p-4">
        <div className="flex items-center justify-between gap-2">
          <CardTitle>Pair with AlphaMac</CardTitle>
          <StatusDot status={hostMode === "remote" ? "ok" : "off"} label={hostMode === "remote" ? "Connected" : "Optional"} showLabel />
        </div>
        <p className="text-caption text-muted-foreground">
          Scan the QR code in AlphaMac or paste its alpha-pair:// link to pair over LAN or Tailscale, while keeping Photo Graph, Safari Co-Pilot, and Voice native on-device.
        </p>
        {hostMode === "remote" && remoteUrl ? (
          <Banner variant="info">
            Connected to {pairedMacName || "AlphaMac"} at {remoteUrl}
          </Banner>
        ) : null}
        <div className="space-y-2">
          {qrScannerPresent ? (
            <Button size="sm" variant="primary" disabled={busy} onClick={() => { void handleScanQr(); }}>
              <QrCode aria-hidden className="mr-1.5 size-4" />
              Scan QR Code
            </Button>
          ) : null}
          <Label htmlFor="ios-pairing-link">Paste alpha-pair:// link</Label>
          <div className="flex flex-wrap gap-2">
            <Input
              id="ios-pairing-link"
              placeholder="alpha-pair://v1?url=http://100.64.x.x:3000&token=...&name=MacBook"
              value={pairingLink}
              onChange={(event) => setPairingLink(event.target.value)}
            />
            <Button
              size="sm"
              variant="secondary"
              loading={busy}
              disabled={busy || pairingLink.trim() === ""}
              onClick={() => { void applyPairingUri(pairingLink); }}
            >
              Pair via Link
            </Button>
          </div>
          <Label htmlFor="ios-remote-agent-url">Agent URL</Label>
          <Input
            id="ios-remote-agent-url"
            placeholder="http://macbook.local:3000 or https://agent.example.com"
            value={remoteUrl}
            onChange={(event) => setRemoteUrl(event.target.value)}
          />
          <Label htmlFor="ios-remote-agent-token">
            {hasSavedToken ? "Access token (saved in iOS native storage — leave blank to keep)" : "Access token (optional)"}
          </Label>
          <Input
            id="ios-remote-agent-token"
            type="password"
            placeholder="Bearer token"
            value={remoteToken}
            onChange={(event) => setRemoteToken(event.target.value)}
          />
        </div>
        <div className="flex flex-wrap gap-2">
          <Button size="sm" loading={busy} disabled={busy || remoteUrl.trim() === ""} onClick={() => { void pairRemoteHost(); }}>
            Test &amp; Pair Agent
          </Button>
          {hostMode === "remote" ? (
            <Button size="sm" variant="secondary" disabled={busy} onClick={() => { void switchToOnDeviceHost(); }}>
              Disconnect (Stay On-Device)
            </Button>
          ) : null}
        </div>
      </Card>
    </div>
  );
}

/** AI execution mode switcher (On-Device / Alpha Cloud / Own Key), local catalog, and API key management UI. */
export function ProviderView({ runtime }: { readonly runtime: AccountRuntime }) {
  const provider = useAccountTimed(runtime, useProvider);
  const shelf = useAccountShelf(runtime);
  const localLlm = useLocalLlmCatalog(runtime);
  const [keyInput, setKeyInput] = useState("");
  const state = provider.state;
  if (!state) return null;

  const currentError = troubleText[state.trouble];
  const openTextEvent = { type: "openKeyForm", kind: "TextKey" } as const;
  const openVoiceEvent = { type: "openKeyForm", kind: "VoiceKey" } as const;
  const useCloudEvent = { type: "offer", what: "UseCloud", origin: "ByOwner" } as const;
  const useOwnEvent = { type: "offer", what: "UseText", origin: "ByOwner" } as const;
  const removeTextEvent = { type: "removeKey", kind: "TextKey", busy: false, origin: "ByOwner", now: untimed } as const;
  const removeVoiceEvent = { type: "removeKey", kind: "VoiceKey", busy: false, origin: "ByOwner", now: untimed } as const;

  const onIOS = isIOS();
  const activeLocalModelLabel = onIOS ? iosOnDeviceEngine() : shelf.localModel;
  const aiMode = shelf.aiMode;
  const activeDotLabel = aiMode === "local"
    ? "On-device"
    : aiMode === "own-key"
      ? "Own key"
      : "Alpha Cloud";

  return (
    <div className="space-y-3">
      {currentError ? <Banner variant="destructive">{currentError}</Banner> : null}

      <Card className="space-y-3 p-4">
        <div className="flex items-center justify-between gap-2">
          <CardTitle>AI Mode</CardTitle>
          <StatusDot status="ok" label={activeDotLabel} showLabel />
        </div>
        {aiMode === "local" ? (
          <p className="flex items-center gap-1.5 text-sm text-muted-foreground">
            <Cpu aria-hidden className="size-4 shrink-0" />
            <span className="truncate">{activeLocalModelLabel}</span>
          </p>
        ) : null}
        <div className="flex flex-wrap gap-2">
          <Button
            variant={aiMode === "local" ? "primary" : "secondary"}
            size="sm"
            onClick={() => {
              void setAccountAiMode(runtime, "local", onIOS ? activeLocalModelLabel : shelf.localModel).then(() => { localLlm.refresh(); });
            }}
          >
            On-Device (No Sign-In)
          </Button>
          <Button
            variant={aiMode === "cloud" ? "primary" : "secondary"}
            size="sm"
            onClick={() => {
              void setAccountAiMode(runtime, "cloud").then(() => { localLlm.refresh(); });
              if (provider.can(useCloudEvent)) void provider.send(useCloudEvent);
            }}
          >
            Alpha Cloud
          </Button>
          <Button
            variant={aiMode === "own-key" ? "primary" : "secondary"}
            size="sm"
            onClick={() => {
              if (state.text) {
                void setAccountAiMode(runtime, "own-key").then(() => { localLlm.refresh(); });
                if (provider.can(useOwnEvent)) void provider.send(useOwnEvent);
              } else if (provider.can(openTextEvent)) {
                setKeyInput("");
                void provider.send(openTextEvent);
              }
            }}
          >
            Own API Key
          </Button>
        </div>
      </Card>

      {onIOS ? <IOSOnDeviceIntelligenceSection /> : <LocalModelsSection runtime={runtime} localLlm={localLlm} />}

      <ListGroup heading="Saved keys">
        <ListRow
          title="Cerebras text key"
          trailing={<StatusDot status={state.text ? "ok" : "off"} label={state.text ? "Saved" : "None"} showLabel />}
        />
        <div className="flex flex-wrap gap-2 px-4 py-2">
          <Button
            variant="secondary"
            size="sm"
            disabled={!provider.can(openTextEvent)}
            onClick={() => { setKeyInput(""); void provider.send(openTextEvent); }}
          >
            {state.text ? "Replace" : "Add key"}
          </Button>
          {state.text ? (
            <Button
              variant="ghost"
              size="sm"
              disabled={!provider.can(removeTextEvent)}
              onClick={() => { void provider.send(removeTextEvent); }}
            >
              Remove
            </Button>
          ) : null}
        </div>

        <ListRow
          title="Voice key"
          trailing={<StatusDot status={state.voice ? "ok" : "off"} label={state.voice ? "Saved" : "None"} showLabel />}
        />
        <div className="flex flex-wrap gap-2 px-4 py-2">
          <Button
            variant="secondary"
            size="sm"
            disabled={!provider.can(openVoiceEvent)}
            onClick={() => { setKeyInput(""); void provider.send(openVoiceEvent); }}
          >
            {state.voice ? "Replace" : "Add key"}
          </Button>
          {state.voice ? (
            <Button
              variant="ghost"
              size="sm"
              disabled={!provider.can(removeVoiceEvent)}
              onClick={() => { void provider.send(removeVoiceEvent); }}
            >
              Remove
            </Button>
          ) : null}
        </div>
      </ListGroup>

      {state.form ? (
        <Card className="space-y-3 p-4">
          <CardTitle>{state.kind === "VoiceKey" ? "Enter voice key" : "Enter Cerebras key"}</CardTitle>
          <div className="space-y-1.5">
            <Label htmlFor="account-provider-key">
              {state.kind === "VoiceKey" ? "Voice API key" : "Cerebras API key"}
            </Label>
            <Input
              id="account-provider-key"
              type="password"
              placeholder={state.kind === "VoiceKey" ? "vk-..." : "csk-..."}
              value={keyInput}
              onChange={(event) => setKeyInput(event.target.value)}
            />
          </div>
          <div className="flex flex-wrap gap-2">
            <Button
              loading={state.work === "CheckingKey"}
              disabled={keyInput.trim() === "" || !provider.can({ type: "enterKey", key: keyInput })}
              onClick={() => {
                const value = keyInput;
                setKeyInput("");
                void provider.send({ type: "enterKey", key: value });
              }}
            >
              Check key
            </Button>
            {state.work === "CheckingKey" ? (
              <Button variant="secondary" onClick={() => { void provider.send({ type: "withdrawKey" }); }}>
                Back
              </Button>
            ) : (
              <Button variant="secondary" onClick={() => { setKeyInput(""); void provider.send({ type: "closeKeyForm" }); }}>
                Cancel
              </Button>
            )}
          </div>
        </Card>
      ) : null}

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
        title={state.offer === "UseCloud" ? "Switch to Alpha Cloud?" : state.offer === "UseVoice" ? "Save voice key?" : state.offer === "SaveText" ? "Save Cerebras key beside Cloud?" : "Use your Cerebras key?"}
        confirmLabel={state.offer === "UseVoice" ? "Save voice key" : state.offer === "SaveText" ? "Save key" : "Confirm"}
        onConfirm={() => { void provider.send({ type: "choose", busy: false, origin: "ByOwner", now: untimed }); }}
        onCancel={() => { void provider.send({ type: "decline" }); }}
      >
        <div className="space-y-2">
          <p>{offerDescription(state.offer)}</p>
          {provider.can({ type: "saveOnly" }) ? (
            <Button size="sm" variant="secondary" onClick={() => { void provider.send({ type: "saveOnly" }); }}>
              Save without switching from Cloud
            </Button>
          ) : null}
        </div>
      </ConfirmDialog>
    </div>
  );
}
